package com.agentticket.domain.agent;

import com.agentticket.common.enums.RunStatus;
import com.agentticket.common.exception.IllegalStateTransitionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentRunStateMachineTest {

    @ParameterizedTest(name = "{0} --{1}--> {2}")
    @CsvSource({
            "PENDING,          START,          RUNNING",
            "PENDING,          CANCEL,         CANCELLED",
            "RUNNING,          WAIT_APPROVAL,  WAITING_APPROVAL",
            "RUNNING,          SUCCEED,        SUCCEEDED",
            "RUNNING,          FAIL,           FAILED",
            "RUNNING,          CANCEL,         CANCELLED",
            "WAITING_APPROVAL, APPROVE,        RUNNING",
            "WAITING_APPROVAL, REJECT,         FAILED",
            "WAITING_APPROVAL, CANCEL,         CANCELLED"
    })
    void shouldTransitToExpectedStatus(RunStatus from, AgentRunStateMachine.RunAction action, RunStatus expected) {
        assertThat(AgentRunStateMachine.transit(from, action)).isEqualTo(expected);
    }

    @Test
    void shouldRejectIllegalTransition() {
        assertThatThrownBy(() -> AgentRunStateMachine.transit(RunStatus.SUCCEEDED, AgentRunStateMachine.RunAction.START))
                .isInstanceOf(IllegalStateTransitionException.class);

        assertThatThrownBy(() -> AgentRunStateMachine.transit(RunStatus.PENDING, AgentRunStateMachine.RunAction.SUCCEED))
                .isInstanceOf(IllegalStateTransitionException.class);
    }

    @Test
    void onlyRunningRunNeedsRecovery() {
        assertThat(RunStatus.RUNNING.needsRecovery()).isTrue();
        assertThat(RunStatus.WAITING_APPROVAL.needsRecovery()).isFalse();
        assertThat(RunStatus.SUCCEEDED.isTerminal()).isTrue();
    }
}