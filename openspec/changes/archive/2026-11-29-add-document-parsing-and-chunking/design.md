                                                                                                                                                                                                                                                                                                                                                                                                                 # Design

## Context

本变更补齐入库链路上缺失的中间环节。现状（经代码勘察确认）：

- `rag-core` 现有包：`keyword`（ES BM25）、`vector`（向量抽象）、`retrieval`（双路编排）、`reconcile`（对账）、`chunk`（回表模型 `ChunkRecord`）、`auth`（可见范围 `Visibility`）。
- **无任何 `Chunker` / 解析器实现**：`doc_chunk` 表恒为空，`/retrieve` 无数据可召回。
- `init-mysql-schema` 与 `adopt-es-bm25-and-springboot-runtime` 两个变更已完成但未归档，其能力尚未进入 `openspec/specs/`。

三项已核实的外部事实，直接决定了选型：

| 事实 | 影响 |
|---|---|
| **`spring-ai-document-reader-*` 在 Maven 中央仓库不存在**（metadata 为空，1.1.0-M3 返回 404） | README §2.1「基于 Spring AI Alibaba DocumentLoader 做扩展」**无法照搬**，必须换解析层 |
| mcp-servers 用 `langchain4j-document-parser-apache-pdfbox` + `jsoup`，且**文档类型仅按扩展名判定** | 提供了形态参考，但其判定方式正是 README §7.1 列为缺口的项（魔数校验缺失） |
| 本地 `~/.m2` 仅缓存 `jsoup` 与 `jackson`；Tika / PDFBox / POI 需联网下载 | 构建需联网；jsoup 可离线 |

## Goals / Non-Goals

**Goals**

- 文档 → 正文 → 带权限元数据的分片，形成可写入 `doc_chunk` 的完整产物；
- 解析与切分的扩展点与既有风格一致（接口 + 注册表 + 可测试的缝）；
- 补齐 README §7.1 的两项入库安全缺口（上传校验、SSRF 防护）；
- 解析失败有权威语义，不产生空分片污染索引。

**Non-Goals**

- 不实现条款 / FAQ / 代码 AST / 表格专项分块（README §5 将前三者列入 V1.1，代码 AST 未排期）；
- 不接入 OCR 引擎（§2.1 的「PDF 内置 OCR 兜底」需要独立的原生依赖与部署物，超出本变更）；
- 不实现 Embedding 调用与向量写入（§2.3.1 属另一条链路）；
- 不改动 `doc_info` / `doc_chunk` 表结构与既有索引。

## Decisions

### D1：解析层用 Tika，不走 Spring AI DocumentReader

`DocumentParser` 接口之下用 **Apache Tika** 实现多格式统一解析。

- **否决方案 A：Spring AI `DocumentReader`**——已核实 `spring-ai-document-reader-tika` / `-pdfbox` / `-bshtml` / `-markdown` 在中央仓库**完全不存在**（metadata 为空）。README 的这条表述来自 Spring AI 早期规划，实际不可用。
- **否决方案 B：langchain4j PDFBox（mcp-servers 的做法）**——只覆盖 PDF，Word/Excel 需再引入 POI；且 langchain4j 的 `Document` 模型与本项目既有的 `Chunk`/`DocumentRaw` 模型不同构，会引入第二套文档抽象。
- **选定理由**：Tika 一个依赖覆盖 PDF/Word/Excel/HTML/纯文本，解析结果统一为纯文本 + 元数据，与 `Chunker` 的输入模型天然契合；且 Tika 可单独配置单格式解析器，避免大包加载。

**代价**：Tika 引入约 20MB 依赖体；首次构建需联网下载。

### D2：解析器抽象与注册表，沿用 KeywordIndex 的既有形态

```java
public interface DocumentParser {
    ParsedDocument parse(DocumentSource source, ParseContext context);
    boolean supports(String docType);
}
```

`DocumentParserRegistry` 按文档类型路由；无匹配时**拒绝**（不按纯文本兜底——纯文本兜底会让二进制文件产生乱码分片）。

- 与 `KeywordIndex`（接口 + `EsClientAdapter` 缝）形态一致：抽象层面向业务，实现层面向外部库，且**外部调用点可被替换为测试替身**。

### D3：网页抓取用 jsoup，与 mcp-servers 对齐

`WebCrawler` 负责抓取与正文提取（`jsoup` 选择器剔除导航栏/广告/页脚），产出 Markdown 形态正文。

- **理由**：jsoup 已在本地 m2 缓存、与 mcp-servers 同款（1.18.1），减少依赖面；HTML 正文提取无需 Tika（网页路径单独处理）。
- **与 Tika 的分工**：Tika 负责**文件**格式；jsoup 负责**网页**。二者不重叠。

### D4：分块框架按 §2.2 定稿，V1.0 只做两种策略

`Chunker` 接口与 `ChunkerRegistry` 按 §2.2 实现；V1.0 内置：

| 策略 | 适用 | 关键点 |
|---|---|---|
| `MarkdownStructureChunker` | Markdown | 识别标题层级，注入父级 `heading_path` |
| `RecursiveCharacterChunker` | 通用叙事文本 | 最大长度 + 重叠切分，兜底 |

- **为何不全做 6 种**：README §5 把「专项分块：表格、条款、FAQ」明确排在 **V1.1**；代码 AST 分块未排期。一次性做 6 种会引入大量难以验证的边缘情况（表格跨页合并、条款层级歧义、AST 语言覆盖），且 V1.0 的验收口径只要 Markdown + 兜底。
- **兜底必须存在**：任何未被专用策略覆盖的类型（含解析失败后重试、格式误判）都落到递归字符策略，不会因缺策略而中断。

### D5：Markdown 章节路径以标题栈维护

`MarkdownStructureChunker` 维护一个标题栈（层级 → 标题文本），切分时取当前栈拼成 `heading_path`。

- **理由**：标题路径是分片定位到原文位置的唯一线索，也是 §2.4 回表返回给用户的字段；用栈而非逐段回溯，复杂度与正文长度线性而非平方。
- **约定**：路径以 `/` 连接层级；无标题时为空串（不报错）。

### D6：分片标识内容寻址，复用既有 UUIDv5 规则

`chunk_id = UUIDv5(namespace, doc_id + ":" + content_hash + ":" + occurrence_no)`，`occurrence_no` 为同一文档内相同 `content_hash` 的出现序号。

- **理由**：README §2.3.2 已定稿该规则；本变更只需保证**实现与规则一致**。
- **关键约束**：`occurrence_no` 必须在切分完成后按 `content_hash` 分组统计，**SHALL NOT** 用分片序号代替——否则同文档内两段相同内容会碰撞、其中一个分片被覆盖丢失。这正是我在实现 `TxLogRecord` 时踩过的拼写/语义类问题的同类陷阱。
- **幂等收益**：重复解析产出相同 `chunk_id`，重试不会产生重复分片。

### D7：分片哈希基于分片正文，与文档哈希同算法

`content_hash = SHA-256(分片正文 UTF-8)`。

- **理由**：文档级与分片级指纹语义一致，便于统一「重复入库判定」。README §2.1 已定义两级指纹。

### D8：解析失败的权威语义落在 doc_info，不写分片

解析失败 → `doc_info.status=PARSE_FAILED` + `status_reason` 记录原因；`doc_chunk` 不写任何行。

- **理由**：README §2.1 已明确「不得写入空 chunk」。空分片会进入 ES 与向量库，被检索召回后返回空内容——比「查不到」更糟。
- **与 §2.5.1 事务消息的关系**：本地事务（写 `doc_info` + `tx_log`）在**解析成功之后**才发生；解析本身在事务外，失败则不产生事件。

### D9：上传类型判定用「扩展名 + 魔数」双校验

先按扩展名初筛（快速拒绝明显不支持的类型），再用文件头魔数确认实际类型。

- **理由**：README §7.1 明确要求「扩展名白名单 + 魔数校验」。仅凭扩展名可被 `.pdf` 改名的任意文件绕过。
- **实现**：Tika 提供 `Detector` 能力，可直接给出检测类型，避免自行维护魔数表。

### D10：SSRF 防护在「解析后、连接前」双层校验

对每个目标 URL：**先解析主机名得到 IP，校验 IP 是否属于内网/回环/链路本地/元数据地址，再发起连接**；重定向后**重新校验**。

- **理由**：只校验字面 IP 不够——`http://internal.corp/` 这类域名解析到内网地址即可绕过。重定向同理：外网域名 302 到 `http://169.254.169.254/` 是经典绕过手法。
- **DNS rebinding**：解析与连接之间存在时间差，攻击者可让两次解析返回不同 IP。缓解：校验通过的 IP 直接用于连接（不重新解析），并对 Host 头保持一致。
- **依赖选择**：用 `InetAddress.getAllByName()` 解析全部地址并逐一校验——只校验第一个地址会被多 A 记录绕过。

### D11：解析在独立线程池执行，与在线检索隔离

解析属重 CPU/内存操作（PDFBox 解析、Excel 展开），与 `retrieveExecutor` 共用线程池会拖垮在线检索。

- **理由**：README §7.2 已定「`retrieveExecutor` 与 `ingestExecutor` 物理隔离」，本变更的解析任务落在 `ingestExecutor`。
- **流式与上限**：Tika 解析走流式；单文档设最大页数 / 最大单元格数上限，超限即失败并记录，不允许无限膨胀。

### D12：OCR 不在本变更，但 PDF 无文本层有明确出路

PDF 无文本层（扫描件）时，解析产出空白正文 → 按 §2.1「解析产出空白正文视为失败」处理，标记 `PARSE_FAILED`，原因标注为「无文本层，待 OCR」。

- **理由**：README §2.1 写「PDF（内置 OCR 兜底）」，但 OCR 需要独立的原生引擎（Tesseract/PaddleOCR）与部署物，不是一个 Maven 依赖能解决的。把它塞进本变更会显著放大运维面。
- **出路明确**：标记为待 OCR 是**可运营的状态**（人工队列），而非静默失败。后续接入 OCR 引擎时，该状态直接被消费，不需要改本变更的任何逻辑。

### D13：与既有变更的衔接

| 衔接点 | 处理 |
|---|---|
| `chunk_id` 派生规则 | 已在 §2.3.2 定稿，本变更**实现**它，不改规则 |
| `ChunkRecord`（回表模型） | 已存在于 `rag-core/chunk`，本变更的切分产物在写库后可直接映射为它 |
| `Visibility`（可见范围） | 已存在于 `rag-core/auth`，切分产物需携带 `tenant_id`/`permission_tag`/`acl_group` 以便回表时做权限校验 |
| `doc_chunk` 表结构 | 无需变更：所需字段（`chunk_strategy`/`doc_type`/`heading_path`/`content_hash`/`occurrence_no`）均已就位 |
| `init-mysql-schema` / `adopt-es-bm25-and-springboot-runtime` | 尚未归档，归档时需确认 `event-delivery-storage` 与本变更不重复定义 `tx_log` 语义 |

## Risks / Trade-offs

- **[Tika 解析大文件耗尽内存]** → 流式解析 + 单文档页数/单元格上限；解析任务在 `ingestExecutor` 独立线程池执行，不占在线检索线程。
- **[首次构建需联网下载 Tika]** → 本地 m2 未缓存；构建前须确认网络可达。jsoup 已缓存，网页抓取链路不受影响。
- **[魔数校验误判合法文件]** → 判定以 Tika Detector 为准而非自维护魔数表；扩展名与检测类型不一致时以检测结果为准并记录告警，避免用户困惑。
- **[IP 校验存在 DNS rebinding 时间差]** → 校验通过的 IP 直接用于连接、不重新解析，并保持 Host 头一致；无法完全消除的残余风险记录在案。
- **[Markdown 标题层级异常（跳级、重复）]** → 标题栈按出现顺序维护，跳级时补空层级；不报错但记录告警，避免因个别畸形标题导致整篇解析失败。
- **[切分器产生大量微小分片]** → 设置最小分片长度，低于阈值的尾部分片与前一片合并；避免索引碎片化。
- **[同文档重复内容被覆盖]** → `occurrence_no` 按内容哈希分组统计，非分片序号；单测覆盖「同文档两段相同内容」场景。
- **[Tika 解析结果与分块策略不匹配（HTML 转出的 Markdown 标题层级异常）]** → 网页路径产出 Markdown 时显式规范标题层级；解析产物标注来源类型，供分块策略选择。

## Migration Plan

1. **依赖与骨架**：引入 Tika 与 jsoup；建立 `rag-core/parsing` 与 `rag-core/chunking` 包与抽象接口；
2. **解析层**：实现解析器抽象、注册表、文件解析器（Tika）、网页抓取器（jsoup）、正文清洗；
3. **安全层**：上传大小/类型/魔数校验、SSRF 防护；
4. **切分层**：实现 `Chunker` 抽象、注册表、Markdown 结构感知与递归字符兜底两种策略、分片标识派生；
5. **落库衔接**：切分产物按 `doc_info`/`doc_chunk` 既有字段落库，缺失权限字段的分片拒绝入库；
6. **文档同步**：README §2.1 / §2.2 / §5 / §7.1 更新。

**回滚策略**：本变更为新增包与新增能力，不改动既有表结构与既有代码路径；回滚等价于移除新增包，数据库无残留（不新增表、不新增列）。

