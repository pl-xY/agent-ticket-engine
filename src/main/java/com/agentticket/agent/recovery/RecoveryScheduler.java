package com.agentticket.agent.recovery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;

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

    @Value("${app.recovery.stale-step-threshold-seconds:300}")
    private long staleSeconds;

    @Scheduled(fixedDelayString = "${app.recovery.scan-interval-seconds:30}",
            timeUnit = TimeUnit.SECONDS, initialDelay = 60)
    public void scan() {
        // 只处理 超过无进展阈值的 run，避免把正在正常执行的 run 当作崩溃接管
        AgentRecoveryService.RecoveryReport report =
                recoveryService.recoverStale(Instant.now().minusSeconds(staleSeconds));
        if (report.scanned() > 0) {
            log.info("Recovery scan: scanned={} resumed={} skipped={} manual={}",
                    report.scanned(), report.resumed(), report.skipped(), report.manual());
        }
    }
}