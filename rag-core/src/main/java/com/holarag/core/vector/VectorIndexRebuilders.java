package com.holarag.core.vector;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 通道级重建器集合：按通道标识取重建器。
 *
 * <p>为什么要包一层：Spring 注入 {@code Map<String, T>} / {@code List<T>} 时，
 * 解析的是「容器里所有 T 类型的 bean」，而不是某个返回集合的 bean——
 * 直接用集合类型会拿到空集合。用一个明确的类型承载才不踩这个坑。
 */
public class VectorIndexRebuilders {

    private final Map<String, VectorIndexRebuilder> byChannel;

    public VectorIndexRebuilders(List<VectorIndexRebuilder> rebuilders) {
        Map<String, VectorIndexRebuilder> map = new LinkedHashMap<>();
        if (rebuilders != null) {
            for (VectorIndexRebuilder rebuilder : rebuilders) {
                map.put(rebuilder.channelId(), rebuilder);
            }
        }
        this.byChannel = Map.copyOf(map);
    }

    /**
     * 取某通道的重建器。
     *
     * @param channelId 通道标识
     * @return 重建器；该通道不存在时返回 null
     */
    public VectorIndexRebuilder forChannel(String channelId) {
        return byChannel.get(channelId);
    }

    /**
     * 全部重建器。
     */
    public Collection<VectorIndexRebuilder> all() {
        return byChannel.values();
    }

    /**
     * 已有重建器的通道标识。
     */
    public Set<String> channelIds() {
        return byChannel.keySet();
    }
}
