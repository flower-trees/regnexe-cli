package org.salt.regnexe.cli.tools;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.jline.terminal.Terminal;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.salt.regnexe.cli.config.RexConfig;
import org.salt.regnexe.cli.ui.CliRenderer;
import static org.junit.Assert.*;

public class BashToolTimeoutTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void defaultAndExplicitIntegerTimeouts() {
        assertEquals(30, BashTool.timeoutSeconds(Map.of()));
        assertEquals(1, BashTool.timeoutSeconds(Map.of("timeout_seconds", 1)));
        assertEquals(180, BashTool.timeoutSeconds(Map.of("timeout_seconds", 180L)));
        assertEquals(120, BashTool.timeoutSeconds(Map.of("timeout_seconds", new BigDecimal("120"))));
    }

    @Test
    public void rejectsInvalidValuesInsteadOfTruncatingOrFallingBack() {
        for (Object value : List.of(0, -1, 181, 1.5, "120", true, Long.MAX_VALUE, Double.NaN)) {
            assertThrows(IllegalArgumentException.class,
                    () -> BashTool.timeoutSeconds(Map.of("timeout_seconds", value)));
        }
        var args = new HashMap<String, Object>();
        args.put("timeout_seconds", null);
        assertThrows(IllegalArgumentException.class, () -> BashTool.timeoutSeconds(args));
    }

    @Test(timeout = 5000)
    public void toolAppliesDeadlineAndRejectsInvalidTimeoutBeforeRendering() {
        var rendered = new AtomicInteger();
        var writer = new PrintWriter(new StringWriter());
        var terminal = (Terminal) Proxy.newProxyInstance(Terminal.class.getClassLoader(),
                new Class<?>[]{Terminal.class}, (proxy, method, args) -> writer);
        var renderer = (CliRenderer) Proxy.newProxyInstance(CliRenderer.class.getClassLoader(),
                new Class<?>[]{CliRenderer.class}, (proxy, method, args) -> {
                    rendered.incrementAndGet();
                    return null;
                });
        var config = new RexConfig.ToolsConfig.BashConfig();
        config.setRequireConfirmation(false);
        var tool = BashTool.bash(new WorkspaceContext(List.of(temporary.getRoot().toPath())),
                config, terminal, renderer, () -> {});
        String invalid = String.valueOf(tool.getFunc().apply(Map.of("command", "touch should-not-exist", "timeout_seconds", 181)));
        assertTrue(invalid, invalid.startsWith("Error: timeout_seconds"));
        assertEquals(0, rendered.get());
        assertFalse(temporary.getRoot().toPath().resolve("should-not-exist").toFile().exists());
        String result = String.valueOf(tool.getFunc().apply(Map.of("command", "printf started; sleep 20", "timeout_seconds", 1)));
        assertTrue(result, result.startsWith("Error: timed out"));
        assertTrue(result, result.contains("started"));
    }
}
