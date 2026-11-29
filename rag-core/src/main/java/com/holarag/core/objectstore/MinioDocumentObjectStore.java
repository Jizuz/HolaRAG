package com.holarag.core.objectstore;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.StatObjectArgs;

import java.io.InputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MinIO 实现（README §1.2 指定的对象存储）。
 *
 * <p>对象键形如 {@code {docId}/{fileName}}——按文档分桶，避免不同文档的文件名互相覆盖。
 */
public class MinioDocumentObjectStore implements DocumentObjectStore {

    private static final Logger log = LoggerFactory.getLogger(MinioDocumentObjectStore.class);

    private final MinioClient client;
    private final String bucket;

    public MinioDocumentObjectStore(MinioClient client, String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    /**
     * 确保 bucket 存在（不存在则创建）。
     */
    public void ensureBucket() {
        try {
            boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
            if (!exists) {
                client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                log.info("[ObjectStore] 创建 bucket bucket={}", bucket);
            }
        } catch (Exception e) {
            throw new ObjectStoreException("初始化 bucket 失败: " + bucket, e);
        }
    }

    @Override
    public String put(String docId, String fileName, InputStream content, long size, String contentType) {
        String objectKey = objectKey(docId, fileName);
        try {
            PutObjectArgs.Builder builder = PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(content, size, -1);
            if (contentType != null && !contentType.isBlank()) {
                builder.contentType(contentType);
            }
            client.putObject(builder.build());
            return objectKey;
        } catch (Exception e) {
            throw new ObjectStoreException("对象存储写入失败: " + objectKey, e);
        }
    }

    @Override
    public InputStream open(String objectKey) {
        try {
            return client.getObject(GetObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (Exception e) {
            throw new ObjectStoreException("对象存储读取失败: " + objectKey, e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            client.removeObject(RemoveObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
        } catch (Exception e) {
            // 尽力而为：清理失败不应掩盖主流程的异常
            log.warn("[ObjectStore] 对象删除失败 objectKey={}: {}", objectKey, e.getMessage());
        }
    }

    @Override
    public boolean exists(String objectKey) {
        try {
            client.statObject(StatObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .build());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 对象键：{@code {docId}/{fileName}}，文件名中的路径分隔符被替换，避免越权写入。
     */
    private static String objectKey(String docId, String fileName) {
        String safeName = fileName == null || fileName.isBlank()
                ? "document"
                : fileName.replace('\\', '_').replace('/', '_');
        return docId + "/" + safeName;
    }
}
