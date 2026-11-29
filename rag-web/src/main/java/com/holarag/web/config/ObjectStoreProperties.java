package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对象存储配置（README §1.2）。
 */
@ConfigurationProperties(prefix = "object-store")
public class ObjectStoreProperties {

    /** 存储类型：{@code minio}（生产，多实例共享）/ {@code local}（本地开发与测试）。 */
    private String type = "minio";

    /** MinIO 端点。 */
    private String endpoint = "http://127.0.0.1:9000";

    /** MinIO 访问密钥。 */
    private String accessKey = "minioadmin";

    /** MinIO 密钥。 */
    private String secretKey = "minioadmin";

    /** 存放原始文档的 bucket。 */
    private String bucket = "hola-rag";

    /** 本地存储根目录（{@code type=local} 时生效）。 */
    private String localRoot = "/var/lib/hola-rag/objects";

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public void setAccessKey(String accessKey) {
        this.accessKey = accessKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public String getLocalRoot() {
        return localRoot;
    }

    public void setLocalRoot(String localRoot) {
        this.localRoot = localRoot;
    }
}
