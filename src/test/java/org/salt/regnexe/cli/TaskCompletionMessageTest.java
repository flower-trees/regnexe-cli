package org.salt.regnexe.cli;

import org.junit.Test;
import org.salt.regnexe.agent.core.common.enums.TaskStatus;
import org.salt.regnexe.agent.core.task.AgentResult;
import org.salt.regnexe.agent.core.task.state.TaskExecutionState;
import static org.junit.Assert.*;

public class TaskCompletionMessageTest {
    @Test
    public void modelBudgetLimitIsShownWithItsActualReason() {
        var state = new TaskExecutionState();
        state.setTerminationReason("MODEL_CALL_LIMIT");
        var result = AgentResult.builder().status(TaskStatus.TIMEOUT).state(state).build();
        String message = CliMain.taskCompletionMessage(result);
        assertTrue(message.contains("status=TIMEOUT"));
        assertTrue(message.contains("reason=MODEL_CALL_LIMIT"));
        assertTrue(message.contains("model call limit reached"));
    }

    @Test
    public void resultWithoutStateKeepsNormalStatusMessage() {
        var result = AgentResult.builder().status(TaskStatus.FINISHED).build();
        assertEquals("[task complete] status=FINISHED", CliMain.taskCompletionMessage(result));
    }
}
