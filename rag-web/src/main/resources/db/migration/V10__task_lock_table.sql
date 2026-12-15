-- ============================================================
-- 定时任务互斥锁表（shedlock）
-- 对应 OpenSpec 变更 add-embedding-failover（顺带修复既有缺口）
--
-- 为什么现在补：
--   `JdbcTaskLock`（多实例互斥锁）依赖这张表，但**建表脚本从未落地**——
--   结果是所有依赖它的定时任务在 tryLock 时抛「表不存在」，
--   被 catch 住后**静默返回 false**（"本次跳过"），任务一次也没真正执行过。
--   受害的既有任务：PENDING 补偿扫描（§2.5.1 第三道兜底）。
--   新增任务：通道级向量索引回填（备用索引的兜底补齐）。
--
--   这类故障最阴险的地方在于**它不报错**：日志只有一行 ERROR，
--   功能表现为「兜底机制一直没生效」，很容易被误判成「本来就没有数据要补」。
--
-- 表结构与 JdbcTaskLock 的 SQL 严格对应：
--   name          锁名（主键；ON DUPLICATE KEY UPDATE 依赖它）
--   locked_until  锁过期时间（超过即视为失效，可被其他实例接管）
--   locked_at     本次持有时刻（用于区分「抢占成功」与「命中已有锁」）
--
-- 兼容性：只新增表，既有数据与行为不受影响。
-- ============================================================

CREATE TABLE IF NOT EXISTS shedlock (
    name         VARCHAR(64)  NOT NULL COMMENT '任务名（锁粒度）',
    locked_until TIMESTAMP(3) NOT NULL COMMENT '锁过期时间，超过即失效可被接管',
    locked_at    TIMESTAMP(3) NOT NULL COMMENT '本次持有时刻',

    PRIMARY KEY (name)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4
  COMMENT = '定时任务互斥锁（多实例部署时同一时刻只允许一个实例执行）';
