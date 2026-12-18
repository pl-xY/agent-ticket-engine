package com.agentticket.agent.recovery;

/**
 * 模拟进程在"工具已产生副作用、但 step 还未标记成功"的瞬间崩溃。
 *
 * <p>它不会被 {@code AgentExecutor} 当作普通失败处理：catch 到它时 run 保持
 * RUNNING，step 保持 RUNNING，正好覆盖恢复协议要处理的那个窗口期。
 *
 * <p>真实演示"进程直接消失"时用 {@code Runtime.halt}，但测试里用本异常，
 * 因为 halt 会杀掉测试 JVM。
 */
public class SimulatedCrashException extends RuntimeException {

    public SimulatedCrashException(String message) {
        super(message);
    }
}