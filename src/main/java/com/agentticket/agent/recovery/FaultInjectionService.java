package com.agentticket.agent.recovery;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 故障注入开关。
 *
 * <p>只影响"下一次工具执行成功后是否模拟崩溃"，并且 consume 后自动复位，
 * 避免测试之间互相污染。
 */
@Component
public class FaultInjectionService {

    private final AtomicBoolean crashAfterNextTool = new AtomicBoolean(false);

    public void arm() {
        crashAfterNextTool.set(true);
    }

    public void disarm() {
        crashAfterNextTool.set(false);
    }

    public boolean isArmed() {
        return crashAfterNextTool.get();
    }

    /** 一次性消费：返回 true 后自动复位。 */
    public boolean consumeCrash() {
        return crashAfterNextTool.compareAndSet(true, false);
    }
}