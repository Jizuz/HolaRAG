package com.holarag.web;

import org.slf4j.MDC;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 把实例标识注入日志上下文（MDC）。
 *
 * <p>多实例部署时，各实例的日志必须可区分来源，否则线上排查无从下手。
 */
@Component
public class MdcInstanceIdInjector {

    /**
     * 应用就绪后写入实例标识。
     *
     * <p>放在 {@code ApplicationReadyEvent} 而非构造期：此时日志系统已完成初始化，
     * 写入 MDC 才会真正生效。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void apply() {
        MDC.put(HolaRagApplication.MDC_INSTANCE_ID, HolaRagApplication.instanceId());
    }
}
