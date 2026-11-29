# Design

## Context

- 解析与切分内核已落地（`rag-core/parsing`、`rag-core/chunking`、`rag-core/ingest`），但**无任何入口触发**：`doc_chunk` 恒为空。
- `rag-mq` 已具备 RocketMQ 事务消息生产端（`TxMessageProducer`）与拉模式消费基类（`BaseMessageConsumer`）；`rag-web` 已有 `DocumentIndexConsumer`（写 ES + 向量），但**没有生产者向它投递分片事件**。
- 鉴权侧：`application.yml` 有 `mcp.gateway-auth.enabled/token` 配置项，但**没有任何代码消费它**；`rag-core/auth/Visibility` 已定义可见范围模型，但无解析器。
- 表结构已就位且**不打算改动**：`doc_info` / `doc_chunk` / `tx_log` / `acl_group` / `acl_user_group` / `ingest_task` 均已建好（V1~V5）。
- README §2.5.1 与 §3.1 的写入流程把「解析」画在消息投递**之前**（上传时同步解析）；而 §5 V1.1 又把「文档写入异步解析切分」列为 V1.1。两处口径不一致，本变更需要收口。

## Goals / Non-Goals

**Goals**

- 给出一条可端到端跑通的链路：上传 → 校验 → 落权威源 → 事务消息 → 异步解析 → 切分 → 落 `doc_chunk` → 投递索引事件 → 写 ES/向量；
- 把鉴权做成**入口的前置闸门**，而不是各接口各写一遍；
- 复用既有 `ingestExecutor` 隔离与内容寻址幂等，不另起炉灶。

**Non-Goals**

- 不引入 Qdrant `VectorIndex` 适配器与 `/retrieve` 接口（向量写入沿用 `DocumentIndexConsumer` 的既有可插拔缝）；
- 不做 OCR、Embedding 调用、上传级去重（理由见 proposal「明确不在本变更范围」）；
- 不改表结构、不新增列。

## Decisions

### D1：上传接口只做「校验 + 落库 + 投递」，解析全部异步

**选择**：上传请求完成鉴权与文件校验后，在同一事务内写 `doc_info(PENDING, version+1)` 与 `tx_log(COMMITTED)`，投递事务消息后立即返回 202；解析与切分全部由消费端在 `ingestExecutor` 上执行。

**否决方案 A：上传时同步解析（README §2.5.1 现行画法）**
上传请求线程会被大文件解析占住——一个 50MB PDF 的解析可能长达数十秒，直接击穿 Tomcat 线程池；且与刚完成的「解析在 `ingestExecutor` 独立池执行」（README §7.2 第 3 项）精神冲突：把重活挪到后台线程池，却又在请求线程里同步做一遍同样的重活。

**否决方案 B：解析在消费端、但 `content_hash` 仍要求上传时可得**
`content_hash` 是**清洗后正文**的指纹（README §2.1），上传时正文尚未产生。为它提前解析等于回到方案 A。

**代价**：上传时无法立刻判定「内容是否重复」。缓解见 D3。

### D2：`doc_info.content_hash` 在解析前用占位值，解析成功后回填

上传时正文未知，`content_hash` 列却是 `NOT NULL`。本变更以固定占位值（64 个 `0`）表示「尚未解析」，解析成功后由既有 `IngestRepository.markActive` 回填正文指纹。

**为何不新增「原始文件哈希」列**：那会让一个列承载两种语义（文件级 vs 正文级），后续查重逻辑必然混淆；且改表结构与本变更「不新增列」的边界冲突。文件级去重应在后续变更中以独立维度落地（proposal 已列为范围外）。

**占位值的副作用**：`idx_doc_info_content_hash` 上会出现大量相同的占位值。查重查询必须限定 `status='ACTIVE'`，否则会把「未解析」误判为「重复」。此约束写入任务与测试。

### D3：内容级去重在解析后判定，靠内容寻址保证不重复产分片

解析成功后得到正文指纹 → 查同租户下是否存在相同指纹的 `ACTIVE` 文档 → 若存在，则该文档视为重复上传，其分片由内容寻址标识自然与既有分片重合（`chunk_id = UUIDv5(doc_id + content_hash + occurrence_no)`），**不会产生第二份可召回内容**。

**局限**：由于 `doc_id` 不同，重复上传会得到不同的 `chunk_id`，因此仍会产生一份「新文档的副本分片」。彻底解决需引入「内容级文档身份」（同一 `doc_id` 复用），属后续变更。本变更保证的是**不产生重复解析与重复索引项**，而非「重复上传不落库」。

### D4：鉴权做成 Servlet 过滤器 + 独立的身份解析器，权限只从数据库来

三层：

1. `GatewayAuthFilter`（`OncePerRequestFilter`）：校验 `X-MCP-Token`；配置为空且启用 → **fail-safe 全拒**；校验 `X-User-Id` 存在性；把身份放进 request attribute。
2. `GatewayIdentityResolver`（`rag-core/auth`）：由 `userId` 查 `acl_user_group` / `acl_group`，产出既有 `Visibility`。
3. 业务侧只消费 `Visibility`，**不自己解析 scope 字符串拼权限**。

**为何不把 scope 字符串直接当权限**：scope 是功能授权（`kb:hr:read` 表达「能读 hr 域」），数据可见范围是行级授权（哪些文档对该用户可见）。两者粒度不同，混用会让「有 hr 域读权限」等价于「能读 hr 域全部文档」，构成越权（README §7.1 权限模型）。

**租户从授权映射得出**：`acl_user_group.tenant_id` 是权威来源。调用方指定租户时，若不属于其映射内的租户 → 拒绝；若映射跨多租户且请求未限定 → 拒绝（不自行挑一个）。

**为何不复用 mcp-servers 的实现**：mcp-servers 与 DubheHub 不在本仓库内，无法直接复用代码；本变更按 README §7.1.1 已定稿的契约**同构实现**，保证令牌传递语义一致（同一套头、同一套 fail-safe 规则）。

### D5：上传校验复用既有 `UploadGuard`，不重写类型判定

`UploadGuard` 已实现「大小上限 + 扩展名白名单 + 魔数确认 + 声明与实测不符拒绝」。上传接口直接调用它，不另写一套类型判定——两套判定规则必然漂移，而类型判定是安全边界，漂移即等于漏洞。

### D6：流水线分两段投递，两个主题、两个消费组

```
上传接口 ──事务消息──▶ 主题: hola_rag_doc_change ──▶ 消费组: hola-rag-parse-group
                                                          （解析→切分→落 doc_chunk）
                                                                    │
                                                                    ▼ 普通消息
                                                    主题: hola_rag_chunk_index ──▶ 消费组: hola-rag-index-group
                                                                                      （写 ES + 向量）
```

**为何分两个主题**：文档级事件与分片级事件的载荷形状完全不同；共用主题会让两个消费组互相「偷」对方形状的消息（同一消费组内消息是负载均衡的，不同消费组各拿一份）。两个主题 + 两个消费组是 RocketMQ 里表达两段流水线的标准做法。

**为何索引事件用普通消息而非事务消息**：事务消息不支持批量与延时；分片索引事件是「尽力投递 + 幂等」，普通消息配合 `mq_idempotent` 幂等键即可。分片已落库且 `vector_indexed=0`，投递失败可安全重投。

### D7：解析任务在消费端投递到 `ingestExecutor`，消费线程只做「投递」

消费线程收到事件后**不直接解析**，而是把解析任务提交到 `ingestExecutor` 后立即确认消息。理由：

- 解析是分钟级的重操作，占着 MQ 消费线程会让不可见时长到期前无法完成，触发无谓重投；
- `ingestExecutor` 队列满时抛 `RejectedExecutionException` → **消息不确认** → 交由 Broker 重投，符合 README §7.2「队列满后消息重回 MQ 延迟重投」。

**代价**：消息在「已投递到执行器但尚未处理完」时被确认，若此时进程崩溃，任务会丢。缓解：解析成功后 `doc_info.status` 置 `ACTIVE`、失败置 `PARSE_FAILED`，未推进的文档由 PENDING 补偿扫描捞回（`ingest_task` 已有对应状态机）。

### D8：旧版本分片失效在「新版本分片落库后」立即执行，且权威源与索引侧都要做

先在权威源把旧版本分片置 `DELETED`，再从 ES 与向量库删除。顺序不可反：先删索引再改状态，中途崩溃会留下「状态 ACTIVE 但索引已删」的空洞，表现为**搜不到**（而非报错），极难排查。

**权威源置 DELETED 与索引侧删除不是同一事务**：索引侧删除失败时，权威源已是 DELETED，检索回表会过滤掉（`doc_chunk.status='ACTIVE'` 过滤），因此**不会返回已失效内容**；索引侧的残留由对账任务（V1.2 `reconcile_report`）兜底清理。

### D9：授权组补齐作用域列，可见范围完全由数据推导

**发现**：`V2__auth_audit.sql` 建的 `acl_group` 只有 `group_id` / `group_name` / `tenant_id`，**没有「组 → 业务域 / 权限标签」的映射**。后果是 README §7.1 要求的「查 `acl_user_group` 求交集」**没有可交集的对象**——服务端只能得到「用户属于哪些组」，得不到「这些组管哪些业务域与标签」；权限标签要么硬编码在代码里（README 明令禁止），要么退化为空集（等于把标签这层从模型里抹掉）。

**选择**：新增迁移 `V6__acl_group_scope_columns.sql`，为 `acl_group` 增加 `biz_domain`（单值，与 `doc_chunk.biz_domain` 词表一致）与 `permission_tag`（JSON 数组，组内 AND、组间 OR）两列。

**为何不用 scope 头承载标签**：scope 是**功能授权**（`kb:hr:read` 表示「能读 hr 域」），数据可见范围是**行级授权**（哪些文档对该用户可见）。两者粒度不同；把 scope 当数据权限，等价于「有 hr 域读权限 ⇒ 能读 hr 域全部文档」，是越权。scope 只用于**收窄**（与组作用域求交集），不用于扩大。

**兼容性**：两列均可空，既有行不受影响；空值按「空集」处理——既有组不会凭空获得可见范围，需显式补齐业务域才生效。这与「权限默认收敛」的方向一致。

### D10：权限字段在上传时声明，在流水线中随分片落库

`doc_info.permission_tag` / `acl_group` 由上传请求声明（这些是**文档的权限属性**，不是调用者的权限）；调用者的可见范围只用于「能否往这个业务域写」这一项校验。流水线落分片时从 `doc_info` 读取并原样复制到 `doc_chunk`（既有 `Chunk` 模型已带这些字段，框架统一注入）。

**为何不让分片自己再算一遍权限**：权限字段必须由写入链路单点维护（README §2.9 硬性约束 2），两处各自计算必然漂移。

## Risks / Trade-offs

- **[上传请求不返回解析结果，调用方需轮询状态]** → 上传响应即返回 `docId`，配套提供状态查询接口；状态语义（`PENDING`/`PARSING`/`ACTIVE`/`PARSE_FAILED`）与失败原因均可查。
- **[「上传即返回」改变了 README §2.5.1 的流程图语义]** → 本变更同步更新 §2.5.1 与 §3.1，明确「解析发生在消费端」。
- **[进程崩溃可能丢已确认但未执行的解析任务]** → 文档停留在 `PENDING`/`PARSING`，由补偿扫描捞回；解析本身幂等，重跑不产生重复分片。
- **[占位 `content_hash` 可能被误当作真实指纹参与查重]** → 查重查询一律限定 `status='ACTIVE'`；单测覆盖「未解析文档不参与去重判定」。
- **[重复上传同一文件仍会产生第二份文档与副本分片]** → 已在 D3 记录为已知局限，文件级去重属后续变更；本变更保证不产生重复解析与重复索引项。
- **[索引事件与分片落库不在同一事务，存在「已落库但事件未投出」的窗口]** → 分片保持 `vector_indexed=0`，事件重投幂等（内容寻址标识），窗口可自愈。
- **[鉴权过滤器作用于全部 HTTP 路径，若误配路径规则会挡住探针]** → 过滤器路径白名单显式配置，探针路径默认放行；配置缺失时 fail-safe 只针对受保护路径。

## Migration Plan

1. **鉴权基座**：`GatewayAuthProperties` + `GatewayAuthFilter` + `GatewayIdentityResolver` + ACL 查询，上线前配置 `MCP_GATEWAY_TOKEN` 与 `MCP_GATEWAY_AUTH_ENABLED`；未配置 token 时全拒（安全默认，但会导致上传接口不可用——这是刻意的 fail-safe，部署清单必须写明）。
2. **上传接口**：新增 `POST /api/v1/documents` 与 `GET /api/v1/documents/{docId}`；先以小流量验证「落库 + 事件 + 解析 + 分片」全链路。
3. **流水线**：消费组 `hola-rag-parse-group` 与主题 `hola_rag_chunk_index` 按配置启用；`hola-rag-index-group` 承接分片索引事件。
4. **回滚**：本变更不新增表、不改既有接口与消费组，关闭上传路径与新消费组即可回退；已产生的 `doc_chunk` 行与既有索引记录不受影响。

**部署注意**：`MCP_GATEWAY_TOKEN` 未配置时上传接口全拒——这是 fail-safe 的预期表现，不是故障；部署检查单必须显式包含该项。
