package org.salt.regnexe.cli.event;

import java.util.List;
import java.util.ArrayList;
import org.salt.regnexe.cli.config.RexConfig;
import org.junit.Test;
import org.salt.jlangchain.ai.common.param.AiTokenUsage;
import org.salt.jlangchain.core.agent.AgentTokenUsageEvent;
import org.salt.regnexe.agent.core.event.AgentEvent;
import org.salt.regnexe.agent.core.event.EventType;
import org.salt.regnexe.cli.observe.OtlpSpanExporter;
import org.salt.regnexe.cli.observe.SpanData;
import static org.junit.Assert.*;

public class SummaryTraceTest {
    private static final class Exporter extends OtlpSpanExporter {
        final List<SpanData> spans = new ArrayList<>();
        Exporter() { super(new RexConfig.OpikConfig()); }
        @Override public void export(SpanData span) { spans.add(span); }
    }

    @Test
    public void exportsIndependentSummaryWithUsageOnce() {
        var exporter = new Exporter();
        var model = new OpikEventListener.ModelRef("deepseek", "local-test");
        var listener = new OpikEventListener(exporter, () -> "session", () -> "session", 10000, model, model, model);
        listener.onEvent(AgentEvent.of("task", 1, EventType.AGENT_STARTED, "goal").inSpan("root", null));
        listener.onEvent(AgentEvent.of("task", 1, EventType.SUMMARY_LLM_RESPONDED, "old history").inSpan("summary", "root"));
        listener.onEvent(AgentEvent.of("task", 1, EventType.SUMMARY_LLM_COMPLETED,
                "{\"output\":\"notes\",\"usage_available\":true,\"error_type\":null}").inSpan("summary", null));
        var usage = AiTokenUsage.empty();
        usage.setPromptTokens(100);
        usage.setCompletionTokens(20);
        listener.onEvent(AgentEvent.ofTokenUsage("task", 1,
                AgentTokenUsageEvent.builder().taskId("summary").deltaUsage(usage).build()).inSpan("summary", null));
        assertEquals(2, exporter.spans.size());
        List<SpanData> summaries = exporter.spans.stream().filter(s -> s.getName().equals("llm:summary")).toList();
        assertEquals(1, summaries.size());
        assertEquals("root", summaries.get(0).getParentSpanId());
        assertEquals("notes", summaries.get(0).getAttributes().get("gen_ai.completion"));
        assertEquals(100L, summaries.get(0).getAttributes().get("gen_ai.usage.input_tokens"));
    }

    @Test
    public void missingUsageIsExportedWithoutInventingZeroTokenCounts() {
        var exporter = new Exporter();
        var model = new OpikEventListener.ModelRef("deepseek", "local-test");
        var listener = new OpikEventListener(exporter, () -> "session", () -> "session", 10000, model, model, model);
        listener.onEvent(AgentEvent.of("task", 1, EventType.AGENT_STARTED, "goal").inSpan("root", null));
        listener.onEvent(AgentEvent.of("task", 1, EventType.SUMMARY_LLM_RESPONDED, "history").inSpan("summary", "root"));
        listener.onEvent(AgentEvent.of("task", 1, EventType.SUMMARY_LLM_COMPLETED,
                "{\"output\":null,\"usage_available\":false,\"error_type\":\"IOException\"}").inSpan("summary", null));
        assertEquals(2, exporter.spans.size());
        var summary = exporter.spans.stream().filter(s -> s.getName().equals("llm:summary")).findFirst().orElseThrow();
        assertEquals(false, summary.getAttributes().get("metadata.usage_available"));
        assertFalse(summary.getAttributes().containsKey("gen_ai.usage.input_tokens"));
    }
    @Test
    public void summaryDoesNotCloseOrReplaceAnExecuteCallUnderTheSameParent() {
        var exporter = new Exporter();
        var model = new OpikEventListener.ModelRef("deepseek", "local-test");
        var listener = new OpikEventListener(exporter, () -> "session", () -> "session", 10000, model, model, model);
        listener.onEvent(AgentEvent.of("task", 1, EventType.AGENT_STARTED, "goal").inSpan("root", null));
        listener.onEvent(AgentEvent.of("task", 1, EventType.LLM_RESPONDED, "execute").inSpan("execute-call", "phase"));
        listener.onEvent(AgentEvent.of("task", 1, EventType.SUMMARY_LLM_RESPONDED, "history").inSpan("summary", "phase"));
        assertEquals(1, exporter.spans.size());
        listener.onEvent(AgentEvent.of("task", 1, EventType.SUMMARY_LLM_COMPLETED,
                "{\"output\":null,\"usage_available\":false,\"error_type\":null}").inSpan("summary", null));
        assertEquals(2, exporter.spans.size());
        assertFalse(exporter.spans.stream().anyMatch(s -> s.getName().equals("llm:execute")));
    }

    @Test
    public void exportsAdoptedAndRejectedCompactionDecisionsWithoutCreatingModelCalls() {
        var exporter = new Exporter();
        var listener = new OpikEventListener(exporter, () -> "session", () -> "session", 2000,
                null, null, null);
        listener.onEvent(AgentEvent.of("task", 1, EventType.AGENT_STARTED, "goal").inSpan("run", null));
        for (boolean adopted : List.of(true, false)) {
            String details = "{\"before_tokens\":9000,\"after_tokens\":4500,\"selected_steps\":6,"
                    + "\"remaining_steps\":4,\"adopted\":" + adopted
                    + ",\"reason\":\"" + (adopted ? "ADOPTED" : "NO_REDUCTION") + "\"}";
            listener.onEvent(AgentEvent.of("task", 1, EventType.CONTEXT_COMPACTED, details)
                    .inSpan("compaction-" + adopted, "phase"));
        }
        var spans = exporter.spans.stream().filter(s -> s.getName().equals("context:compaction")).toList();
        assertEquals(2, spans.size());
        assertEquals("phase", spans.get(0).getParentSpanId());
        assertEquals(9000, spans.get(0).getAttributes().get("metadata.before_tokens_estimate"));
        assertEquals(4500, spans.get(0).getAttributes().get("metadata.after_tokens_estimate"));
        assertEquals(true, spans.get(0).getAttributes().get("metadata.adopted"));
        assertEquals(false, spans.get(1).getAttributes().get("metadata.adopted"));
        assertEquals("NO_REDUCTION", spans.get(1).getAttributes().get("metadata.reason"));
        assertFalse(exporter.spans.stream().anyMatch(s -> s.getName().startsWith("llm:")));
    }

}
