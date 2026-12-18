package com.agentticket.domain.ticket;

import com.agentticket.common.enums.TicketAction;
import com.agentticket.common.enums.TicketStatus;
import com.agentticket.common.exception.IllegalStateTransitionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketStateMachineTest {

    @ParameterizedTest(name = "{0} --{1}--> {2}")
    @CsvSource({
            "PENDING,    ASSIGN,  PROCESSING",
            "PENDING,    CANCEL,  CLOSED",
            "PROCESSING, RESOLVE, RESOLVED",
            "PROCESSING, RETURN,  PENDING",
            "PROCESSING, CANCEL,  CLOSED",
            "RESOLVED,   CLOSE,   CLOSED",
            "RESOLVED,   REOPEN,  PROCESSING",
            "CLOSED,     REOPEN,  PROCESSING"
    })
    void shouldTransitToExpectedStatus(TicketStatus from, TicketAction action, TicketStatus expected) {
        assertThat(TicketStateMachine.transit(from, action)).isEqualTo(expected);
    }

    @Test
    void shouldRejectIllegalTransition() {
        assertThatThrownBy(() -> TicketStateMachine.transit(TicketStatus.PENDING, TicketAction.RESOLVE))
                .isInstanceOf(IllegalStateTransitionException.class);

        assertThatThrownBy(() -> TicketStateMachine.transit(TicketStatus.CLOSED, TicketAction.CLOSE))
                .isInstanceOf(IllegalStateTransitionException.class);
    }

    @Test
    void shouldNotAllowWritingToTerminalTicket() {
        assertThatThrownBy(() -> TicketStateMachine.assertActionable(TicketStatus.CLOSED))
                .isInstanceOf(IllegalStateTransitionException.class);

        TicketStateMachine.assertActionable(TicketStatus.PENDING);
        TicketStateMachine.assertActionable(TicketStatus.PROCESSING);
    }

    @Test
    void canTransitShouldMatchTransitTable() {
        assertThat(TicketStateMachine.canTransit(TicketStatus.PENDING, TicketAction.ASSIGN)).isTrue();
        assertThat(TicketStateMachine.canTransit(TicketStatus.PENDING, TicketAction.CLOSE)).isFalse();
        assertThat(TicketStateMachine.canTransit(null, TicketAction.ASSIGN)).isFalse();
    }
}