package com.holarag.web.ingest;

import java.util.List;

/**
 * 补偿扫描结果。
 *
 * @param scanned           扫描到的滞留文档数
 * @param republished       重新投递的文档数
 * @param manualIntervention 需人工介入的文档数（事务未提交，文档不该处于 PENDING）
 * @param alertedDocIds     需人工介入的文档 ID
 */
public record CompensationReport(int scanned,
                                 int republished,
                                 int manualIntervention,
                                 List<String> alertedDocIds) {
}
