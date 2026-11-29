package com.holarag.core.objectstore;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 本地文件系统实现。
 *
 * <p><b>仅适用于单实例部署与本地开发/测试</b>：多实例时消费端未必能读到
 * 上传端写入的目录。生产环境应使用 {@link MinioDocumentObjectStore}。
 */
public class LocalFileDocumentObjectStore implements DocumentObjectStore {

    private final Path root;

    public LocalFileDocumentObjectStore(Path root) {
        this.root = root.toAbsolutePath();
    }

    @Override
    public String put(String docId, String fileName, InputStream content, long size, String contentType) {
        String objectKey = docId + "/"
                + (fileName == null || fileName.isBlank()
                ? "document"
                : fileName.replace('\\', '_').replace('/', '_'));
        try {
            Path target = resolve(objectKey);
            Files.createDirectories(target.getParent());
            try (OutputStream out = Files.newOutputStream(target)) {
                content.transferTo(out);
            }
            return objectKey;
        } catch (IOException e) {
            throw new ObjectStoreException("本地对象写入失败: " + objectKey, e);
        }
    }

    @Override
    public InputStream open(String objectKey) {
        try {
            return Files.newInputStream(resolve(objectKey));
        } catch (IOException e) {
            throw new ObjectStoreException("本地对象读取失败: " + objectKey, e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            Files.deleteIfExists(resolve(objectKey));
        } catch (IOException e) {
            // 尽力而为
        }
    }

    @Override
    public boolean exists(String objectKey) {
        return Files.exists(resolve(objectKey));
    }

    /**
     * 解析对象键到实际路径，并阻断路径穿越。
     */
    private Path resolve(String objectKey) {
        Path resolved = root.resolve(objectKey).normalize();
        if (!resolved.startsWith(root)) {
            throw new ObjectStoreException("非法对象键: " + objectKey, null);
        }
        return resolved;
    }
}
