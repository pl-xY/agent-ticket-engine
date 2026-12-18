package com.agentticket.domain.agent;

import com.agentticket.common.enums.StepStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class StepRecoveryDecisionTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "SUCCEEDED, REUSE_RESULT",
            "SKIPPED,   SKIP",
            "PENDING,   RETRY_SAFE",
            "FAILED,    RETRY_SAFE",
            "RUNNING,   RECONCILE",
            "UNKNOWN,   MANUAL_INTERVENTION"
    })
    void shouldMapStepStatusToDecision(StepStatus status, StepRecoveryDecision expected) {
        assertThat(StepRecoveryDecision.decide(status)).isEqualTo(expected);
    }

    @Test
    void onlyManualInterventionBlocksAutomation() {
        assertThat(StepRecoveryDecision.MANUAL_INTERVENTION.canProceedAutomatically()).isFalse();
        assertThat(StepRecoveryDecision.RECONCILE.canProceedAutomatically()).isTrue();
        assertThat(StepRecoveryDecision.RETRY_SAFE.canProceedAutomatically()).isTrue();
    }

    @Test
    void runningMustNeverBeRetriedDirectly() {
        // 这是整个恢复协议最重要的一条：RUNNING 必须先对账，不能直接重跑，
        // 否则 Tool 已经产生的业务副作用会被重复执行。
        assertThat(StepRecoveryDecision.decide(StepStatus.RUNNING))
                .isEqualTo(StepRecoveryDecision.RECONCILE)
                .isNotEqualTo(StepRecoveryDecision.RETRY_SAFE);
    }
}