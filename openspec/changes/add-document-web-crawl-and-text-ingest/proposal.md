# Proposal

## Why

旧的知识库管理接口（mcp-servers 的 `POST /rag/admin/doc/crawl` 与 `POST /rag/admin/doc/add`）
随 RAG 引擎迁移到 HolaRAG 时被删除，而 HolaRAG 侧至今**只有文件上传**一个写入口。

结果是两类内容进不来：

1. **网页内容**：运维/客服看到的业务页面、内部 Wiki，得先手工存成文件再走上传
   ——多一步操作、多一次拷贝，还要自己起文件名；
2. **粘贴文本**：会议纪要、临时公告这类「已经以文字形式存在」的内容，
   只能先落成文件再上传。

这两条写入口的**安全底座其实已经就位**：`SsrfGuard` / `WebCrawler`（协议白名单、
内网地址拦截、响应体与超时上限、连接固定到已校验 IP）、`UploadGuard`（大小与类型校验）、
以及「`doc_info` + `tx_log` 同事务 → RocketMQ 事务消息 → 解析切分索引」的入库链路
都已实现并在线上跑着。**缺的只是一个把它们接起来的 HTTP 入口**——不做这一步，
这些能力就是躺在代码里没人用得上的半成品。

## What Changes

- **新增 `POST /api/v1/documents/crawl`（网页抓取入库）**：传入 URL，
  抓取并提取正文，以 Markdown 形态入库，走既有解析 → 切分 → 索引链路；
- **新增 `POST /api/v1/documents/text`（粘贴文本入库）**：传入标题与正文，
  以 Markdown 形态入库，走同一条链路；
- **抽出共享的「写入闸门」`DocumentIngestWriter`**：可见范围判定 → 租户写入配额 →
  落对象存储 → `doc_info` 与 `tx_log` 同事务 → 事务消息投递。
  文件上传路径改为复用它，**三条写入口共用一道闸门**，不再各自复制一份鉴权与事务逻辑；
- **抓取正文以 Markdown 落对象存储**（而非存原始 HTML）：正文提取已在抓取侧完成，
  存原始 HTML 会让解析端重复提取一遍，还把脚本与样式带进切分；
- **`WebCrawler` 增加页面标题提取**：抓取返回标题与正文，管理列表可直接展示；
- **抓取并发有上界**：抓取占用请求线程且最长可达超时上限，用独立舱壁限制并发，
  避免抓取洪峰打满 Web 容器线程池；
- **写入入口的授权口径与文件上传一致**（业务域在可见范围内即可），
  管理面的写操作另需 `kb:{业务域}:write`——本变更不改变既有授权语义。

> **无破坏性变更**：既有 `/api/v1/documents`（上传 / 状态查询）与
> `/api/v1/admin/documents/*`（管理面）路径与返回结构均不变。

## Capabilities

### New Capabilities

- `document-web-crawl-ingest`: 网页抓取入库的 HTTP 契约——入口参数、鉴权与可见范围、
  抓取安全约束的引用、入库语义与错误语义。
- `document-text-ingest`: 粘贴文本入库的 HTTP 契约——入口参数、标题与大小约束、
  入库语义与错误语义。

### Modified Capabilities

无。`ingest-security` 已有的抓取安全要求（协议白名单 / 禁止内网 / 资源上限）
在本变更中**首次有了真实的调用方**，但要求本身不变。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-web/ingest` | `DocumentIngestWriter`（共享写入闸门）、网页抓取与粘贴文本两个服务 |
| `rag-web/ingest` | `DocumentUploadController` 的两个新端点（与上传同控制器） |
| `rag-core/parsing` | `WebCrawler.fetchPage`（标题 + 正文）、`WebContentExtractor.extractTitle` |

**改动代码**

- `rag-web/ingest/DocumentUploadService`：改为复用 `DocumentIngestWriter`（行为不变）；
- `rag-web/config/IngestConfig`：装配新 Bean；
- `rag-web/src/main/resources/application.yml`：抓取舱壁参数；
- `README.md`：§2.1 补两条写入口、§7.1 补抓取入口的安全边界说明。

**依赖与数据**

- 不引入新三方库；不新增表、不新增列；
- 抓取与粘贴的入库产物同样落在 `doc_info` / `doc_chunk`，与文件上传同表同链路。

**明确不在本变更范围**

1. **批量抓取、定时抓取、站点订阅**——属于调度与抓取治理，另起变更；
2. **网页内容的版本对比与增量更新**——一次抓取即一份新文档，不做差异合并；
3. **文档版本历史与回滚**——README §7.5 第 3 项；
4. **内容去重策略的调整**——沿用既有文档级内容指纹去重。
