# Tasks

> 实施遵循 **TDD 红绿**：每组先写失败用例并确认红，再写实现转绿。
> 每组自带该组所需的测试与文档，验证方式写在任务描述里。

## 1. 网关身份鉴权基座

- [x] 1.1 **【红】** 编写 `GatewayAuthFilterTest`：网关凭证缺失 / 与配置不一致 → 拒绝；**启用校验但未配置凭证 → 全量拒绝**（fail-safe）；凭证通过但身份头缺失 → 拒绝；凭证与身份齐备 → 放行且身份可被下游读取（验证：先红，用例因实现不存在而失败）
- [x] 1.2 实现 `GatewayAuthProperties` 与 `GatewayAuthFilter`（Servlet 过滤器）：只采信网关注入的身份头，**业务参数中的自称身份不被采信**；错误响应只含错误码与公开说明，不含堆栈、类名与凭证明文；受保护路径白名单显式配置（验证：1.1 用例转绿）
- [x] 1.3 **【红】** 编写 `GatewayIdentityResolverTest`：用户无任何有效授权映射 → 可见范围为空；用户属于多个授权组 → 业务域/权限标签/授权组取**并集**；映射跨多个租户且请求未限定租户 → 拒绝；调用方指定的租户不属于该用户 → 拒绝；客户端传入的权限标签不扩大可见范围（验证：先红）
- [x] 1.4 实现 `AclRepository` 与 `GatewayIdentityResolver`：租户取自 `acl_user_group.tenant_id`（权威来源，**不采信调用方指定**），产出既有 `Visibility`（验证：1.3 用例转绿）
- [x] 1.5 补齐授权组作用域列：新增迁移 `V6__acl_group_scope_columns.sql`，为 `acl_group` 增加 `biz_domain` 与 `permission_tag`（均可空，既有行不受影响）——`acl_group` 此前无「组 → 业务域/标签」映射，导致可见范围无法从数据推导（验证：迁移可应用；`acl_group` 结构含两列且既有行不受影响）

## 2. 文档上传接口

- [x] 2.1 **【红】** 编写 `DocumentUploadControllerTest`（MockMvc 独立装配，不启 Spring 上下文）：鉴权失败 → 401 且**未产生任何文档记录**；文件超限 → 拒绝且无副作用；扩展名与内容特征不符 → 拒绝且无副作用；声明的业务域超出调用方可见范围 → 403；合法上传 → 202 且响应含 `docId`/状态/版本号（验证：先红）
- [x] 2.2 实现 `DocumentUploadService`：复用既有 `UploadGuard` 做大小/扩展名/魔数/伪装校验（**不另写一套类型判定**）→ 在**同一事务**内写 `doc_info(status=PENDING, version+1)` 与 `tx_log(status=COMMITTED)` → 事务提交后投递 RocketMQ 事务消息；事务回滚则不投递且权威源无残留（验证：2.1 用例转绿；集成测试断言 `doc_info` 与 `tx_log` 同生共死）
- [x] 2.3 实现 `DocumentUploadController`：`POST /api/v1/documents`（multipart）与 `GET /api/v1/documents/{docId}`；错误映射 401/403/400/413/415，响应体不含堆栈与内部标识；状态查询返回 `PENDING`/`PARSING`/`ACTIVE`/`PARSE_FAILED` 与失败原因（验证：2.1 用例转绿；补充状态查询用例）

## 3. 事件驱动的异步入库流水线

- [x] 3.1 **【红】** 编写 `DocumentChangeConsumerTest`：消费到可解析的文档变更事件 → 该版本分片落 `doc_chunk` 且 `vector_indexed=0`、`version` 为事件版本；同一事件重复投递 → 分片数量与内容不变；另一实例消费同一事件 → 不产生重复分片；文档解析失败 → 无分片且失败状态与原因被记录（验证：先红）
- [x] 3.2 实现 `DocumentChangeConsumer`：收到事件后把解析任务投递到 `ingestExecutor` 并立即确认消息；执行器队列满 → 抛回异常使消息**不被确认**（交由 Broker 重投）；解析复用既有 `DocumentIngestService`（验证：3.1 用例转绿）
- [x] 3.3 **【红】** 编写 `ChunkVersionInvalidationTest`：新版本分片落库后，同文档旧版本分片置 `DELETED`；失效分片从关键词索引与向量索引一并移除；索引侧移除失败时权威源状态仍为 `DELETED` 且失败被记录（**不得以「已失效」为由跳过索引侧清理**）（验证：先红）
- [x] 3.4 实现旧版本分片失效：**先在权威源置 `DELETED`、再删索引**（顺序不可反——先删索引再改状态会留下「状态 ACTIVE 但索引已删」的空洞，表现为搜不到而非报错）（验证：3.3 用例转绿）
- [x] 3.5 实现分片索引事件投递：落库后为每条分片投递普通消息到主题 `hola_rag_chunk_index`（带幂等键），由既有 `DocumentIndexConsumer` 承接写 ES 与向量；投递失败时该分片保持 `vector_indexed=0` 且消息可重投（验证：3.1 用例断言 `vector_indexed=0`；新增投递失败用例）
- [x] 3.6 实现内容级去重判定：解析成功后按正文指纹查同租户 `ACTIVE` 文档；**查重查询一律限定 `status='ACTIVE'`**，使解析前的占位指纹不参与判定（验证：单测覆盖「未解析文档不参与去重判定」）

## 4. 装配、端到端与文档

- [x] 4.1 装配 Spring Bean 与配置项：`GatewayAuthConfig`、`IngestPipelineConfig`、`application.yml` 的 `mcp.gateway-auth` 细粒度配置、`rag.ingest` 的索引主题与受保护路径白名单（验证：应用可启动；探针与健康检查路径不被鉴权拦截）
- [x] 4.2 端到端集成测试：上传 → 事务消息 → 消费 → 解析 → 切分 → 落库 → 索引事件贯通；同一事件重复投递后分片与索引项均不重复（验证：集成测试全绿）
- [x] 4.3 更新 README：§2.5.1 与 §3.1 的写入流程改为「上传即返回、解析在消费端异步执行」；§7.1.1 补录鉴权实现说明与 fail-safe 部署注意；§5 V1.0 清单第 7/9/12 项状态；§7.1 补齐方案表中鉴权项的实现状态（验证：README 与实现一致）

## Workflow follow-up

- **上传级去重**（同一文件重复上传不产生第二份文档）需引入「原始文件字节哈希」这一独立维度，**不与 `doc_info.content_hash`（正文指纹）混用**；应在后续变更中以新增列或独立表落地，本变更只保证不产生重复解析与重复索引项。
- **`POST /retrieve` HTTP 接口**与 **Qdrant `VectorIndex` 适配器**属另一条链路：解析切分已就绪但无召回入口，分片以 `vector_indexed=0` 落库等待向量写入。
- **OCR 引擎接入**属后续变更：扫描件仍按 `PARSE_FAILED`（原因「待 OCR」）处理，接入后该状态被直接消费。
- **PENDING 补偿扫描**（捞回崩溃丢失的解析任务）依赖 `ingest_task` 状态机，属 V1.2 运维能力；本变更已保证解析任务幂等，补偿捞回后重跑不产生重复分片。
