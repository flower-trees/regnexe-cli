package org.salt.regnexe.cli.tools;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.jline.terminal.Terminal;
import org.jline.utils.NonBlocking;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.salt.jlangchain.ai.chat.strategy.AiChatActuator;
import org.salt.jlangchain.ai.common.param.AiChatInput;
import org.salt.jlangchain.ai.common.param.AiChatOutput;
import org.salt.jlangchain.core.llm.BaseChatModel;
import org.salt.jlangchain.core.message.AIMessage;
import org.salt.jlangchain.core.message.ToolMessage;
import org.salt.jlangchain.core.skill.SkillConfig;
import org.salt.regnexe.agent.core.RegnexeAgent;
import org.salt.regnexe.agent.core.RegnexeAgentBuilder;
import org.salt.regnexe.agent.core.common.enums.TaskStatus;
import org.salt.regnexe.cli.config.RexConfig;
import org.salt.regnexe.cli.ui.CliTheme;
import org.salt.regnexe.cli.ui.ColorMode;
import org.salt.regnexe.cli.ui.TerminalCliRenderer;
import org.salt.regnexe.cli.ui.ThemeConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit4.SpringRunner;
import static org.junit.Assert.*;

@RunWith(SpringRunner.class)
@SpringBootTest(classes = ToolOutputBudgetTest.Config.class)
public class AuthorizationEofTaskTest {
    @Autowired
    private RegnexeAgentBuilder builder;
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private static final class Model extends BaseChatModel {
        int calls;
        @Override
        public AIMessage invoke(Object input) {
            calls++;
            if (calls == 1) {
                return AIMessage.builder().content("{\"selectedCapabilityIds\":[\"target\"],\"narrative\":\"local task\"}").build();
            }
            if (calls != 2) throw new AssertionError("No model request allowed after authorization EOF");
            var function = new AiChatOutput.ToolCall.Function();
            function.setName("bash");
            function.setArguments("{\"command\":\"touch should-not-exist\"}");
            var call = new AiChatOutput.ToolCall();
            call.setId("local-call");
            call.setType("function");
            call.setFunction(function);
            return ToolMessage.builder().role("assistant").content("").toolCalls(List.of(call)).build();
        }
        @Override public BaseChatModel copy() { return this; }
        @Override public BaseChatModel withJsonMode() { return this; }
        @Override public void otherInformation(AiChatInput input) {}
        @Override public Class<? extends AiChatActuator> getActuator() { throw new AssertionError("No network"); }
    }

    @Test
    public void eofPausesActualTaskBeforeShellOrFurtherModelCalls() throws Exception {
        var model = new Model();
        var output = new StringWriter();
        var writer = new PrintWriter(output);
        try (var input = NonBlocking.nonBlocking("eof", new StringReader(""))) {
            var terminal = (Terminal) Proxy.newProxyInstance(Terminal.class.getClassLoader(),
                    new Class<?>[]{Terminal.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "reader" -> input;
                        case "writer" -> writer;
                        default -> null;
                    });
            var renderer = new TerminalCliRenderer(terminal,
                    new ThemeConfig(CliTheme.MINIMAL, ColorMode.NEVER, false, true, false));
            var ref = new AtomicReference<RegnexeAgent>();
            var bash = BashTool.bash(new WorkspaceContext(List.of(temporary.getRoot().toPath())),
                    new RexConfig.ToolsConfig.BashConfig(), terminal, renderer, () -> ref.get().pause());
            var agent = builder.withLlmProvider(spec -> model).withMaxRounds(1).withTool(bash)
                    .withSkill(SkillConfig.builder().name("target").description("test").systemPrompt("local").build()).build();
            ref.set(agent);
            var result = agent.executeSkill("target", "perform local task", "eof-session", null);
            assertEquals(TaskStatus.PAUSED, result.getStatus());
            assertEquals(2, model.calls);
            assertFalse(Files.exists(temporary.getRoot().toPath().resolve("should-not-exist")));
            assertTrue(output.toString().contains("Authorization input unavailable"));
        }
    }
}
