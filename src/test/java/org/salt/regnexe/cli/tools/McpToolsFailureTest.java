package org.salt.regnexe.cli.tools;

import java.lang.reflect.Proxy;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.salt.jlangchain.rag.tools.mcp.McpClient;
import org.salt.jlangchain.rag.tools.mcp.tool.ToolDesc;
import org.salt.jlangchain.rag.tools.mcp.tool.ToolResult;
import org.salt.regnexe.cli.ui.CliRenderer;
import org.salt.regnexe.cli.ui.ConfirmChoice;
import static org.junit.Assert.*;

public class McpToolsFailureTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private static final class Client extends McpClient {
        Client(String emptyConfig) { super(emptyConfig); }
        @Override
        public Map<String, List<ToolDesc>> listAllTools() {
            var descriptor = new ToolDesc();
            descriptor.setName("search");
            return Map.of("server", List.of(descriptor));
        }
        @Override
        public ToolResult callTool(String server, String tool, Map<String, Object> args) {
            throw new RuntimeException("Tool call failed: Authorization: secret",
                    new SocketTimeoutException("https://host/?api_key=secret"));
        }
    }

    @Test
    public void cliShowsRootCategoryWithoutLeakingExceptionMessages() throws Exception {
        var config = temporary.newFile("mcp.json").toPath();
        Files.writeString(config, "{\"mcpServers\":{}}");
        var client = new Client(config.toString());
        try {
            var renderer = (CliRenderer) Proxy.newProxyInstance(CliRenderer.class.getClassLoader(),
                    new Class<?>[]{CliRenderer.class}, (proxy, method, args) ->
                            method.getName().equals("confirm") ? ConfirmChoice.YES : null);
            var tool = McpTools.forServer(client, "server", "server", renderer, null).get(0);
            String result = String.valueOf(tool.getFunc().apply(Map.of("query", "local")));
            assertEquals("Error calling MCP tool 'server_search': request timed out", result);
            assertFalse(result.contains("secret"));
            assertFalse(result.contains("api_key"));
        } finally {
            client.destroy();
        }
    }
}
