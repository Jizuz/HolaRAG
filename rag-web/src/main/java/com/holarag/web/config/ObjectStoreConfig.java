package com.holarag.web.config;

import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.objectstore.LocalFileDocumentObjectStore;
import com.holarag.core.objectstore.MinioDocumentObjectStore;

import io.minio.MinioClient;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/**
 * 对象存储装配。
 *
 * <p>默认走 MinIO（多实例共享）；{@code object-store.type=local} 供本地开发与测试使用
 * ——<b>多实例部署下本地存储不可用</b>，消费端未必能读到上传端写入的目录。
 */
@Configuration
@EnableConfigurationProperties(ObjectStoreProperties.class)
public class ObjectStoreConfig {

    /**
     * 对象存储实现。
     */
    @Bean
    public DocumentObjectStore documentObjectStore(ObjectStoreProperties properties) {
        if ("local".equalsIgnoreCase(properties.getType())) {
            return new LocalFileDocumentObjectStore(Path.of(properties.getLocalRoot()));
        }
        MinioClient client = MinioClient.builder()
                .endpoint(properties.getEndpoint())
                .credentials(properties.getAccessKey(), properties.getSecretKey())
                .build();
        MinioDocumentObjectStore store =
                new MinioDocumentObjectStore(client, properties.getBucket());
        store.ensureBucket();
        return store;
    }
}
