# Tasks

> 实施遵循 **TDD 红绿**：每组先写红用例（确认失败），再写实现（确认转绿）。
> 单元测试不依赖外部服务；涉及 MySQL 的集成测试沿用既有约定
> （`HOLA_RAG_MYSQL_URL`，不可用时 `assumeTrue` 跳过）。

## 1. 共享写入闸门（rag-web/ingest）

- [x] 1.1 **【红】** 编写 `DocumentIngestWriterTest`：许可阶段可见范围不通过即拒绝且不写数据；
  配额在许可阶段消耗一次；落库阶段文档与 `tx_log` 同事务落库；落库失败时已存对象被清理；
  许可中的租户与文档租户不一致时拒绝（验证：先红）
- [x] 1.2 实现 `DocumentIngestWriter`（`permit` + `store` 两段闸门，含可见范围判定、
  租户配额、落对象存储、`doc_info`+`tx_log` 同事务、事务消息投递）（验证：1.1 用例转绿）
- [x] 1.3 **【红】** 改写上传路径用例：上传行为经闸门后与改动前完全一致
  （类型/大小校验顺序、文档与 `tx_log` 同事务、对象存储落盘、配额超限 429）（验证：先红）
- [x] 1.4 将 `DocumentUploadService` 改为复用 `DocumentIngestWriter`（对外行为不变）（验证：1.3 用例转绿且既有上传用例全绿）

## 2. 网页抓取入库

- [x] 2.1 **【红】** 编写 `WebCrawlerTitleTest`（或扩展既有爬虫测试）：抓取返回页面标题与正文；
  无 `<title>` 时标题为空；既有 `fetch` 行为不变（验证：先红）
- [x] 2.2 实现 `WebContentExtractor.extractTitle` 与 `WebCrawler.fetchPage`（`fetch` 改为薄封装）（验证：2.1 用例转绿）
- [x] 2.3 **【红】** 编写 `DocumentWebCrawlServiceTest`：可见范围不通过时不发起任何网络访问；
  抓取成功后正文以 Markdown 落对象存储并入库（`doc_info` + `tx_log` 同事务）；
  标题按「请求 > 网页 > URL」取值；抓取失败/正文为空不产生任何数据（验证：先红）
- [x] 2.4 实现 `DocumentWebCrawlService`（permit → 抓取 → store）（验证：2.3 用例转绿）
- [x] 2.5 **【红】** 编写抓取舱壁用例：并发抓取数达上限时新请求被拒且不排队（验证：先红）
- [x] 2.6 为抓取服务加独立舱壁实例 `webCrawl`（默认并发 4），超限抛限流异常（验证：2.5 用例转绿）

## 3. 粘贴文本入库

- [x] 3.1 **【红】** 编写 `DocumentTextIngestServiceTest`：正文为空被拒且无数据；
  正文超限被拒且无数据；标题为空被拒；成功时正文以 Markdown 落对象存储并入库（验证：先红）
- [x] 3.2 实现 `DocumentTextIngestService`（permit → 大小与非空校验 → store）（验证：3.1 用例转绿）

## 4. HTTP 层

- [x] 4.1 **【红】** 编写 `DocumentIngestControllerTest`（MockMvc）：抓取与粘贴缺身份返回 401；
  抓取越权返回 403；粘贴正文为空返回 400；正文超限返回 413；抓取超限返回 413；
  抓取失败返回 502；正文为空返回 422；舱壁满返回 429；成功返回 202 且含 docId/status/version（验证：先红）
- [x] 4.2 实现 `POST /api/v1/documents/crawl` 与 `POST /api/v1/documents/text` 两个端点
  与请求模型，错误体不含堆栈与内部细节（验证：4.1 用例转绿）

## 5. 装配与文档

- [x] 5.1 装配新 Bean（抓取服务、粘贴服务、写入闸门）与舱壁参数（`application.yml`），
  验证应用可启动、两个新端点可路由（验证：`/api/v1/documents/crawl` 在带身份头时可达）
- [x] 5.2 更新 `README.md`：§2.1 补两条写入口与授权口径、§7.1 补抓取入口的安全边界与并发上限（验证：README 与实现一致）
- [x] 5.3 全量回归：`mvn test` 全绿（验证：全部模块测试通过，openspec validate 通过）


## 实施过程中的额外修复（先于本变更存在，但阻塞了「应用可启动」的验证）

- [x] 6.1 `resilience4j.bulkhead.bulkhead-aspect-order` 不是合法属性（bulkhead 没有切面），
  属性绑定失败导致**应用根本无法启动**——删除该配置项（验证：属性绑定不再报错）
- [x] 6.2 RocketMQ 5.x `SimpleConsumer` 在 `build()` 时校验 `awaitDuration`，
  未设置直接抛「awaitDuration has not been set yet」——补 `setAwaitDuration(5s)`（验证：消费者构建通过）
- [x] 6.3 本机 broker 广告的是过期 IP（192.168.1.75，当前主机 192.168.1.78），
  代理无法路由到 broker → 消费者启动失败。**属环境问题**，需重建 `rmqbroker` 容器并设置
  正确的 `brokerIP1`；本次改动未触碰该容器（验证：装配测试改用「起入库链路这一段」的上下文，
  绕开对活 broker 的依赖）

## 未完成项（环境阻塞，非代码阻塞）

- 端到端的「应用启动 + 真实抓取入库」验证：需先修复 `rmqbroker` 的广告 IP 与补建
  `hola_rag_doc_change` / `hola_rag_chunk_index` 主题（见 6.3）。
  本次以装配测试 + MockMvc + 集成测试三层覆盖等价语义。
