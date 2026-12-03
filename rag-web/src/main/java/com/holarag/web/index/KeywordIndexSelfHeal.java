package com.holarag.web.index;

import com.holarag.core.keyword.EsIndexManager;
import com.holarag.core.keyword.KeywordIndexRebuilder;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 关键词索引自愈（启动时一次）。
 *
 * <p><b>为什么需要</b>：过滤字段若被建成 {@code text}，分词后匹配不上，
 * 关键词召回会<b>恒为空</b>——而接口照常返回 200、模式照常显示 {@code KEYWORD_ONLY}，
 * 没有任何告警指向真正的原因（老索引 / 手工建的索引都会踩到）。
 *
 * <p>ES 是派生索引（权威源在 MySQL），因此 mapping 不符时可以直接
 * <b>重建索引并从权威源回填</b>；重建只在启动时做一次，
 * 且只在检测到不符时发生。
 */
@Component
public class KeywordIndexSelfHeal {

    private static final Logger log = LoggerFactory.getLogger(KeywordIndexSelfHeal.class);

    private final EsIndexManager esIndexManager;
    private final KeywordIndexRebuilder rebuilder;

    public KeywordIndexSelfHeal(EsIndexManager esIndexManager, KeywordIndexRebuilder rebuilder) {
        this.esIndexManager = esIndexManager;
        this.rebuilder = rebuilder;
    }

    /**
     * 启动即校验 mapping；不符则重建并回填。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void healOnStartup() {
        EsIndexManager.MappingCheck check = esIndexManager.ensureIndexWithMappingCheck();
        if (check.matched()) {
            log.info("[IndexSelfHeal] 索引 mapping 校验通过，无需重建");
            return;
        }
        log.warn("[IndexSelfHeal] 索引 mapping 与过滤语义不符 fields={} —— 重建并从权威源回填",
                check.mismatchedFields());
        rebuilder.rebuildAll();
    }
}
