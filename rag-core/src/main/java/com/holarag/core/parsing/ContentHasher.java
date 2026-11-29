package com.holarag.core.parsing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 内容指纹计算（SHA-256）。
 *
 * <p>用于两级指纹：文档级（判断整篇内容是否变化）与分片级（判断单个分片是否变化）。
 * 指纹基于**清洗后**正文计算，因此同一段内容以 Markdown 与纯文本两种形态提交
 * 会得到相同指纹——否则换个格式重传就会被当作新文档（README §2.1）。
 */
public class ContentHasher {

    private final ContentCleaner cleaner = new ContentCleaner();

    /**
     * 计算内容指纹。
     *
     * @param content 正文（调用方应传入清洗后的内容）
     * @return 64 位十六进制 SHA-256
     */
    public String hash(String content) {
        // 基于标准化后的正文计算：同一内容的不同格式形态（Markdown / 纯文本）
        // 必须得到相同指纹，否则换个格式重传就会被当作新文档
        String text = cleaner.normalize(content);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，不可能走到这里
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
