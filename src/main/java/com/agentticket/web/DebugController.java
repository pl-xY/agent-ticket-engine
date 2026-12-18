package com.agentticket.web;

import com.agentticket.agent.recovery.AgentRecoveryService;
import com.agentticket.agent.recovery.FaultInjectionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 仅用于演示和测试的故障注入/恢复入口。
 *
 * <p>注意：
 * <ul>
 *   <li>{@code /internal/**} 不在身份拦截器范围内，部署到公网前必须关闭；</li>
 *   <li>{@code /crash} 会真的 halt JVM，默认关闭，只有显式开启
 *       {@code app.debug.crash-enabled=true} 才能用。</li>
 * </ul>
 */
@RestController
@RequestMapping("/internal/debug")
public class DebugController {

    private final FaultInjectionService faultInjection;
    private final AgentRecoveryService recoveryService;

    @Value("${app.debug.crash-enabled:false}")
    private boolean crashEnabled;

    public DebugController(FaultInjectionService faultInjection,
                           AgentRecoveryService recoveryService) {
        this.faultInjection = faultInjection;
        this.recoveryService = recoveryService;
    }

    /** 让下一次工具执行成功后模拟崩溃（不杀进程，供自动化测试使用）。 */
    @PostMapping("/faults/crash-after-tool")
    public Map<String, Object> armCrashAfterTool() {
        faultInjection.arm();
        return Map.of("armed", true);
    }

    @PostMapping("/faults/disarm")
    public Map<String, Object> disarm() {
        faultInjection.disarm();
        return Map.of("armed", false);
    }

    /**
     * 手动触发恢复，演示时不用等 5 分钟的调度器窗口。
     */
    @PostMapping("/recover/{runId}")
    public Map<String, Object> recover(@PathVariable long runId) {
        AgentRecoveryService.RecoveryOutcome outcome = recoveryService.recover(runId);
        return Map.of("runId", runId, "outcome", outcome.name());
    }

    /**
     * 真正杀掉进程，用来手工演示"数据库已提交、step 还没更新"的场景。
     */
    @PostMapping("/crash")
    public Map<String, Object> crash() {
        if (!crashEnabled) {
            throw new IllegalStateException(
                    "Crash endpoint disabled. Set app.debug.crash-enabled=true to enable.");
        }
        Runtime.getRuntime().halt(137);
        return Map.of("crashed", true);
    }
}