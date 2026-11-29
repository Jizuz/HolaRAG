package com.holarag.web.ingest;

/**
 * 待处理文档补偿扫描。
 *
 * <p>抽出接口让定时任务只依赖「扫描」这一行为，便于用替身验证互斥语义
 * （任务实现需要真实数据库，测试不需要）。
 */
public interface PendingCompensationScan {

    /**
     * 执行一次扫描。
     */
    CompensationReport scan();
}
