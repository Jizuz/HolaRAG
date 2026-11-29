# Tasks

> 实施遵循 **TDD 红绿**：每组先写失败用例并确认红，再写实现转绿。
> 每组自带该组所需的测试与文档，验证方式写在任务描述里。

## 1. 依赖保护实例

- [x] 1.1 引入 `resilience4j-spring-boot3` 与 `spring-boot-starter-aop`，按 README §7.2 在 `application.yml` 落地各依赖实例（`embedding`/`qdrant`/`keyword`/`mysql`/`retrieve`/`ingest` 各自独立）（验证：依赖解析成功；配置项可绑定）
- [x] 1.2 **【红】** 编写 `DependencyResilienceTest`：熔断打开后该依赖的调用被快速拒绝（不等待超时）；超时在上限内返回；重试只对可重试异常生效（验证：先红）
- [x] 1.3 在适配器上挂各依赖实例的注解：`HttpEmbeddingProvider`（embedding）、`QdrantVectorIndex`（qdrant）、`EsKeywordIndex`（keyword）、`JdbcChunkRepository`（mysql）——**熔断/超时挂在适配器而非编排层**，避免一路故障连带停掉另一路（验证：1.2 用例转绿）
- [x] 1.4 入库侧挂舱壁：入库任务的并发数受 `ingest` 舱壁限制，超限快速拒绝（任务重回队列延迟重投）（验证：单测覆盖超限快速失败）

## 2. 全链路预算与部分结果

- [x] 2.1 **【红】** 编写 `RetrievalBudgetTest`：预算耗尽时返回**已召回的部分结果**并标注降级，**不返回空、不编造**；预算不足时不再发起新的外部调用（验证：先红）
- [x] 2.2 实现检索截止时间：逐阶段检查剩余预算，耗尽即返回部分结果（验证：2.1 用例转绿）

## 3. 向量合法性与请求边界

- [x] 3.1 **【红】** 编写 `VectorValidatorTest`：维度不符 / 含 NaN 或 Inf / 全零 / 模长异常 均判定为不合法；正常向量判定为合法（验证：先红）
- [x] 3.2 实现 `VectorValidator`，并在**写入侧**（不合法则丢弃 + 告警 + 不写 Qdrant + 不标 `vector_indexed=1`）与**查询侧**（不合法则跳过向量通路 + 标注降级）接入（验证：3.1 用例转绿）
- [x] 3.3 **【红】** 编写 `EsKeywordIndexTenantGuardTest`：过滤条件缺少 `tenant_id` → 拒绝执行（不向 ES 发起宽查询）；带租户条件 → 正常执行（验证：先红）
- [x] 3.4 实现 ES 强制租户条件（**不补默认租户**——默认租户猜错就是越权）（验证：3.3 用例转绿）
- [x] 3.5 **【红】** 编写 `RequestBoundaryTest`：query 超长被截断并记录；返回正文字符累计超上限时停止累加并记录（验证：先红）
- [x] 3.6 实现请求边界保护（放在服务层，任何调用方都受同一套约束）（验证：3.5 用例转绿）

## 4. 装配与文档

- [x] 4.1 装配 AOP 与各实例（`@EnableAspectJAutoProxy` 或 starter 自动装配）、校验各实例参数可绑定（验证：应用可启动；注解确实生效——用超时替身验证）
- [x] 4.2 更新 README §7.2：补录已落地的保护项（熔断/超时/重试/舱壁实例、800ms 预算、向量校验、请求边界、ES 租户强制），并标注尚未落地的项（限流、补偿扫描）（验证：README 与实现一致）
