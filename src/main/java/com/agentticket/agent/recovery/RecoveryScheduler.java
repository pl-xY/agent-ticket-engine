package com.agentticket.agent.recovery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * 定时恢复扫描。
 *
 * <p>用 {@code app.recovery.enabled=false} 可以关闭（测试里会关掉，改为手动调用
 * {@link AgentRecoveryService#recover(long)}，避免调度器干扰断言）。
 */
@Component
@ConditionalOnProperty(prefix = "app.recovery", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class RecoveryScheduler {

    private static final Logger log = LoggerFactory.getLogger(RecoveryScheduler.class);

    private final AgentRecoveryService recoveryService;

    public RecoveryScheduler(AgentRecoveryService recoveryService) {
        this.recoveryService = recoveryService;
    }

    @Scheduled(fixedDelay = 30_000L, initialDelay = 60_000L)
    public void scan() {
        // 只处理 5 分钟前的 run，避免把正在正常执行的 run 当作崩溃接管
        AgentRecoveryService.RecoveryReport report =
                recoveryService.recoverStale(Instant.now().minusSeconds(300));
        if (report.scanned() > 0) {
            log.info("Recovery scan: scanned={} resumed={} skipped={} manual={}",
                    report.scanned(), report.resumed(), report.skipped(), report.manual());
        }
    }
}