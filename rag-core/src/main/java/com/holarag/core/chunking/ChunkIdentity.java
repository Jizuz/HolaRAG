package com.holarag.core.chunking;

import com.holarag.core.parsing.ContentHasher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 分片标识派生（内容寻址）。
 *
 * <p><b>规则</b>（README §2.3.2）：
 * <pre>chunk_id = UUIDv5(namespace, doc_id + ":" + content_hash + ":" + occurrence_no)</pre>
 *
 * <p><b>为什么必须带 {@code occurrence_no}</b>：同一文档内可能存在两段内容完全相同的
 * 文本（如重复的页眉、空行块）。若标识只由 {@code doc_id + content_hash} 派生，
 * 两者会碰撞——<b>其中一个分片被覆盖丢失</b>，该段内容永远召不回来。
 * {@code occurrence_no} 为同文档内相同内容哈希的出现序号，按<b>内容哈希分组</b>统计
 * （而非按分片序号），才能既区分重复内容、又不因无关分片的增删而漂移。
 *
 * <p>内容寻址还带来幂等：同一文档重复解析产出相同标识，重试不会产生重复分片。
 */
public class ChunkIdentity {

    /** UUIDv5 命名空间（固定值，保证跨进程、跨版本一致）。 */
    private static final UUID NAMESPACE = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");

    /** 标识各部分的连接符。 */
    private static final String SEPARATOR = ":";

    private final ContentHasher hasher = new ContentHasher();

    /**
     * 计算分片内容哈希。
     */
    public String hashContent(String content) {
        return hasher.hash(content);
    }

    /**
     * 派生分片标识。
     *
     * @param docId         文档 ID
     * @param contentHash   分片内容哈希
     * @param occurrenceNo  同文档内相同内容哈希的出现序号（从 0 开始）
     * @return UUID 字符串
     */
    public String derive(String docId, String contentHash, int occurrenceNo) {
        String name = docId + SEPARATOR + contentHash + SEPARATOR + occurrenceNo;
        return uuidV5(NAMESPACE, name).toString();
    }

    /**
     * 计算 UUIDv5（SHA-1 变体）。
     *
     * <p>JDK 的 {@code UUID#nameUUIDFromBytes} 是 <b>v3（MD5）</b>，与 README §2.3.2
     * 约定的 v5 不一致，故此处自行实现：{@code SHA-1(namespaceBytes || nameBytes)}，
     * 再写入 version(5) 与 variant 位。
     */
    private static UUID uuidV5(UUID namespace, String name) {
        MessageDigest sha1;
        try {
            sha1 = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 不可用", e);
        }
        sha1.update(toBytes(namespace));
        sha1.update(name.getBytes(StandardCharsets.UTF_8));
        byte[] hash = sha1.digest();

        // version 5
        hash[6] = (byte) ((hash[6] & 0x0F) | 0x50);
        // variant: RFC 4122
        hash[8] = (byte) ((hash[8] & 0x3F) | 0x80);

        long msb = 0L;
        long lsb = 0L;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (hash[i] & 0xFF);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (hash[i] & 0xFF);
        }
        return new UUID(msb, lsb);
    }

    /**
     * UUID 的 16 字节大端表示。
     */
    private static byte[] toBytes(UUID uuid) {
        byte[] bytes = new byte[16];
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (msb >>> (8 * (7 - i)));
            bytes[8 + i] = (byte) (lsb >>> (8 * (7 - i)));
        }
        return bytes;
    }

    /**
     * 按内容哈希分组统计出现序号。
     *
     * @param contentHashes 按分片顺序排列的内容哈希列表
     * @return 与入参等长的出现序号列表
     */
    public List<Integer> assignOccurrenceNumbers(List<String> contentHashes) {
        List<Integer> occurrences = new ArrayList<>(contentHashes.size());
        Map<String, Integer> counters = new HashMap<>();
        for (String hash : contentHashes) {
            int index = counters.merge(hash, 1, Integer::sum) - 1;
            occurrences.add(index);
        }
        return occurrences;
    }
}
