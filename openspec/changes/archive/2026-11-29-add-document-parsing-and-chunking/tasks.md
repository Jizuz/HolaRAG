# Tasks

> 实施遵循 **TDD 红绿**：每组先写失败用例并确认红，再写实现转绿。
> 外部依赖（Tika / jsoup）需联网下载，构建前先确认网络可达。

## 1. 依赖与工程骨架

- [x] 1.1 引入解析依赖：`tika-core` + `tika-parsers-standard-package` + `jsoup`（版本集中声明于根 pom）（验证：`mvn -B dependency:tree` 确认三者已解析且无版本冲突）
- [x] 1.2 建立 `rag-core/parsing` 与 `rag-core/chunking` 包，定义 `DocumentSource` / `ParsedDocument` / `ParseContext` / `Chunk` / `ChunkerContext` 模型（验证：编译通过且模型字段覆盖 README §2.2 要求的元数据）
- [x] 1.3 编写模型层单测：分片元数据齐备性检查、缺权限字段的拒绝判定（验证：先红后绿）

## 2. 文档解析层

- [x] 2.1 **【红】** 编写 `DocumentParserRegistryTest`：按类型路由命中、无匹配时拒绝而非兜底（验证：用例先失败——实现尚不存在）
- [x] 2.2 实现 `DocumentParser` 接口与 `DocumentParserRegistry`（验证：2.1 用例转绿）
- [x] 2.3 **【红】** 编写 `TikaDocumentParserTest`：PDF / Word / Excel / Markdown / 纯文本各自解析出正文；未知类型报错；清洗后正文为空视为失败（验证：先红）
- [x] 2.4 实现基于 Tika 的文件解析器与正文清洗（空白标准化、控制字符过滤、页眉页脚去除）（验证：2.3 用例转绿；页眉页脚去除用例验证首尾重复内容被剔除且正文主体不变）
- [x] 2.5 **【红】** 编写 `ContentHasherTest`：相同正文同指纹、不同正文异指纹、Markdown 与纯文本形态同正文同指纹（验证：先红）
- [x] 2.6 实现文档级内容哈希（SHA-256，清洗后正文）（验证：2.5 用例转绿）
- [x] 2.7 **【红】** 编写 `WebCrawlerTest`（对真实可达测试页或本地夹具）：正文提取、剔除导航栏与页脚、输出 Markdown 形态（验证：先红）
- [x] 2.8 实现 `WebCrawler`（jsoup 选择器剔除导航/广告/页脚，输出 Markdown）（验证：2.7 用例转绿）
- [x] 2.9 解析失败语义：置 `doc_info.status=PARSE_FAILED` 与 `status_reason`，**不写任何分片**（验证：集成测试断言失败后 `doc_chunk` 无该文档行、状态与原因已记录）

## 3. 入库安全

- [x] 3.1 **【红】** 编写 `UploadGuardTest`：超限文件拒绝、扩展名不在白名单拒绝、**扩展名伪装但内容不符拒绝**、无扩展名但内容合法受理（验证：先红）
- [x] 3.2 实现上传校验（大小上限、扩展名白名单、Tika Detector 魔数确认）（验证：3.1 用例转绿；伪装用例确认按内容特征判定）
- [x] 3.3 **【红】** 编写 `SsrfGuardTest`：非受允许协议拒绝、内网 IP 拒绝、云元数据地址拒绝、重定向至内网拒绝、域名解析到内网拒绝、响应体超限与超时终止（验证：先红）
- [x] 3.4 实现 SSRF 防护：协议白名单、**解析全部 A 记录**并逐一校验 IP、重定向后重新校验、校验通过的 IP 直接用于连接（验证：3.3 用例转绿）
- [x] 3.5 抓取资源上限：响应体大小上限、超时上限、重定向次数上限（验证：3.3 中相应用例通过）

## 4. 分块框架

- [x] 4.1 **【红】** 编写 `ChunkerRegistryTest`：按类型命中专用策略、未匹配使用兜底策略不中断、策略名随分片落库（验证：先红）
- [x] 4.2 实现 `Chunker` 接口与 `ChunkerRegistry`（验证：4.1 用例转绿）
- [x] 4.3 **【红】** 编写 `MarkdownStructureChunkerTest`：多级标题注入 `heading_path`、并列二级标题路径不同、无标题文档仍能切分且路径为空（验证：先红）
- [x] 4.4 实现 `MarkdownStructureChunker`（标题栈维护层级路径）（验证：4.3 用例转绿）
- [x] 4.5 **【红】** 编写 `RecursiveCharacterChunkerTest`：超长正文切多片且不超最大长度、短正文只出一片、相邻片有重叠、**拼接可还原原文不丢内容**（验证：先红）
- [x] 4.6 实现 `RecursiveCharacterChunker`（最大长度 + 重叠；最小分片长度不足时并入前一片）（验证：4.5 用例转绿）
- [x] 4.7 分片内容哈希与标识派生：`content_hash = SHA-256(正文)`；`chunk_id = UUIDv5(doc_id + ":" + content_hash + ":" + occurrence_no)`，**`occurrence_no` 按内容哈希分组统计**（验证：先红后绿）
- [x] 4.8 **【红】** 编写标识派生用例：重复解析产出相同标识、**同文档两段相同内容产出不同标识**（防覆盖丢失）、内容变更导致标识变更（验证：先红）
- [x] 4.9 实现标识派生（验证：4.8 用例转绿）

## 5. 落库与衔接

- [x] 5.1 切分产物落 `doc_chunk`：写入 `chunk_strategy`/`doc_type`/`heading_path`/`tenant_id`/`biz_domain`/`permission_tag`/`acl_group`/`content_hash`/`occurrence_no`/`version`，`vector_indexed=0`（验证：集成测试断言字段落库正确）
- [x] 5.2 缺 `tenant_id` 或 `acl_group` 的分片拒绝入库并记录原因（验证：集成测试断言被拒分片未落库）
- [x] 5.3 解析任务在 `ingestExecutor` 独立线程池执行，不与 `retrieveExecutor` 共用（验证：代码核查线程池隔离，且大文件解析期间 `/retrieve` P99 不退化）
- [x] 5.4 解析流式化 + 单文档页数/单元格上限，超限按失败处理并记录（验证：大文件解析被上限拦截且不耗尽内存）

## 6. 文档同步

- [x] 6.1 更新 README §2.1：解析实现说明（Tika + jsoup）、输入源与格式支持、失败语义、OCR 边界说明（验证：README 与实现一致）
- [x] 6.2 更新 README §2.2：`Chunker`/`ChunkerRegistry` 实现说明、V1.0 两种内置策略与后续策略排期（验证：README 与实现一致）
- [x] 6.3 更新 README §5 V1.0 清单第 2/3/12 项状态与 §7.1 上传安全、SSRF 防护的实现说明（验证：README 与实现一致）
- [x] 6.4 更新 README 依赖基线表，登记 Tika 与 jsoup 版本（验证：README 与 pom 一致）

## Workflow follow-up

- 条款 / FAQ / 表格专项分块与代码 AST 分块属后续变更（README §5 将前三者排在 V1.1）；届时只需新增 `Chunker` 实现并注册，不改动本变更的抽象。
- OCR 引擎接入属后续变更：当前扫描件标记 `PARSE_FAILED`（原因「无文本层，待 OCR」），接入后该状态被直接消费，本变更逻辑无需改动。
- Embedding 调用与向量写入属后续变更（README §2.3.1）：切分产物已带 `vector_indexed=0` 标记，写向量后置 1 即可。
- `init-mysql-schema` 与 `adopt-es-bm25-and-springboot-runtime` 归档前，确认其 `event-delivery-storage` 与本变更不重复定义 `tx_log` 语义。

