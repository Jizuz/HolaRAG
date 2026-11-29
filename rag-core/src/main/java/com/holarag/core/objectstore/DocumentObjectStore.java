package com.holarag.core.objectstore;

import java.io.InputStream;

/**
 * 原始文档对象存储。
 *
 * <p><b>为什么必须外置</b>：上传请求结束后字节就没了，消费端却还要解析它。
 * 存在进程内或本地磁盘都不行——多实例部署时消费端未必是接收请求的那个实例。
 * 因此原始文件落对象存储，MySQL 只维护 {@code object_key}（README §1.2）。
 */
public interface DocumentObjectStore {

    /**
     * 保存原始文件。
     *
     * @param docId      文档 ID
     * @param fileName   原始文件名
     * @param content    内容流（<b>由调用方关闭</b>）
     * @param size       内容字节数
     * @param contentType 内容类型（可为 null）
     * @return object key（写入 {@code doc_info.object_key}）
     */
    String put(String docId, String fileName, InputStream content, long size, String contentType);

    /**
     * 打开对象内容流（调用方负责关闭）。
     *
     * @param objectKey 对象键
     */
    InputStream open(String objectKey);

    /**
     * 删除对象（尽力而为：失败只记日志，不影响主流程）。
     *
     * @param objectKey 对象键
     */
    void delete(String objectKey);

    /**
     * 对象是否存在。
     *
     * @param objectKey 对象键
     */
    boolean exists(String objectKey);
}
