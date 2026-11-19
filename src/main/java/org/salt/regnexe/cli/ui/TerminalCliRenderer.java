package org.salt.regnexe.cli.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jline.terminal.Attributes;
import org.jline.terminal.Terminal;
import org.salt.regnexe.cli.config.RexConfig;
import org.salt.regnexe.cli.session.SessionContext;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TerminalCliRenderer implements CliRenderer {

    private static final int MAX_TOOL_RESULT_LINES = 20;
    private static final int MAX_LINE_CHARS = 200;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Tools that already print their own dedicated preview (bashCommand/filePreview/editPreview)
    // before this call's TOOL_CALLED line renders — showing their args here too is pure
    // duplication. mcp_tool:* calls are excluded separately below (mcpToolPreview covers all of
    // them). Tools with no dedicated preview (read_file, list_files, search_files, a skill/
    // sub-agent's own direct invocation) still show their args here — it's the only place they
    // appear.
    private static final Set<String> HAS_DEDICATED_PREVIEW = Set.of("bash", "write_file", "edit_file", "write_todos");

    // CapabilityExecutor's event text is a flat, human-readable string by design (AgentEvent has
    // no structured per-tool-call fields), so these are parsed by convention rather than a real
    // schema — see formatToolCallLabel()/formatToolResult() in CapabilityExecutor for the producer
    // side. BashTool is the only producer of the "Exit: N" shape today.
    private static final Pattern BASH_EXIT_HEADER = Pattern.compile("\\AExit: (-?\\d+)\\n(─+\\n)?");

    private final Terminal terminal;
    private final PrintWriter out;
    private final ThemeConfig theme;
    private boolean thinkingLineActive = false;
    // Session UUID + tool key, retained across agent rebuilds but never shared across sessions
    // or persisted to disk. A renderer without a selected session cannot remember approvals.
    private record ApprovalKey(String sessionId, String toolKey) {}
    private final Set<ApprovalKey> alwaysAllowed = ConcurrentHashMap.newKeySet();
    private volatile String approvalSessionId;
    private java.util.function.BiFunction<String, String, ConfirmChoice> confirmationHandler;

    public void setConfirmationHandler(java.util.function.BiFunction<String, String, ConfirmChoice> handler) {
        this.confirmationHandler = handler;
    }

    public TerminalCliRenderer(Terminal terminal, ThemeConfig theme) {
        this(terminal, theme, terminal.writer());
    }

    public TerminalCliRenderer(Terminal terminal, ThemeConfig theme, PrintWriter out) {
        this.terminal = terminal;
        this.out = out;
        this.theme = theme;
    }

    @Override
    public void startup(String version, SessionContext ctx, RexConfig config, String missingApiKeyEnv) {
        if (theme.theme() == CliTheme.CODEX) {
            out.printf("rex %s  %s  %s/%s%n",
                    version, ctx.getSessionName(), config.getModel().getVendor(), config.effectiveModel());
            List<Path> roots = ctx.getWorkspace().getRoots();
            if (roots.size() == 1) {
                out.printf("cwd %s%n", roots.get(0));
            } else {
                out.println("roots");
                roots.forEach(r -> out.printf("  %s%n", r));
            }
            if (missingApiKeyEnv != null) warning("No API key - set " + missingApiKeyEnv + " or api_key in ~/.rex/config.yml");
            out.println();
            out.flush();
            return;
        }

        out.printf("rex v%s  (type /help for commands, /exit to quit)%n", version);
        out.printf("Model: %s/%s%n", config.getModel().getVendor(), config.effectiveModel());
        if (missingApiKeyEnv != null) warning("No API key - set " + missingApiKeyEnv + " or api_key in ~/.rex/config.yml");
        ctx.getWorkspace().getRoots().forEach(r -> out.printf("Workspace: %s%n", r));
        out.printf("Session: %s%n%n", ctx.getSessionName());
        out.flush();
    }

    @Override
    public String prompt(SessionContext ctx) {
        if (theme.theme() == CliTheme.CODEX) {
            return cyan(theme.icons() ? "› " : "> ");
        }
        return cyan("rex> ");
    }

    @Override
    public void assistantMessage(String text) {
        if (text != null && !text.isBlank()) {
            for (String line : text.split("\n", -1)) {
                if (theme.colorEnabled() && line.matches("^#{1,6} .+")) out.println(Ansi.BLUE + line + Ansi.RESET);
                else out.println(theme.colorEnabled() ? line.replaceAll("`([^`]+)`", Ansi.CYAN + "`$1`" + Ansi.RESET) : line);
            }
            out.println();
        }
        out.flush();
    }

    @Override
    public void sessionHistory(SessionContext ctx, List<org.salt.jlangchain.core.history.HistoryInfos> turns) {
        for (var turn : turns) {
            if (turn.getMessages() == null) continue;
            if (turn.getType() == org.salt.jlangchain.core.history.HistoryInfos.Type.SUMMARY
                    || turn.getType() == org.salt.jlangchain.core.history.HistoryInfos.Type.TASK_SUMMARY) {
                out.println(dim("Earlier conversation summary"));
            }
            for (var message : turn.getMessages()) {
                String content = message.getContent();
                if (content == null || content.isBlank()) continue;
                if ("human".equals(message.getRole()) || "user".equals(message.getRole())) {
                    out.println();
                    out.println(prompt(ctx) + content);
                    out.println();
                } else if ("tool".equals(message.getRole())) {
                    toolResult(content);
                } else {
                    assistantMessage(content);
                }
            }
        }
        out.flush();
    }

    @Override
    public void thinking() {
        out.print(theme.theme() == CliTheme.CODEX
                ? (theme.icons() ? "⟳ thinking" : "thinking")
                : "  ⟳ Thinking...");
        out.flush();
        thinkingLineActive = true;
    }

    @Override
    public void ready() {
        if (thinkingLineActive) {
            out.print("\r" + " ".repeat(24) + "\r");
        }
        out.println(theme.theme() == CliTheme.CODEX
                ? (theme.icons() ? "✓ ready" : "ready")
                : "  ✓ Ready");
        out.flush();
        thinkingLineActive = false;
    }

    @Override
    public void executing() {
        clearThinkingLine();
        out.println(theme.theme() == CliTheme.CODEX
                ? (theme.icons() ? "⟳ executing" : "executing")
                : "  ⟳ Executing...");
        out.flush();
    }

    @Override
    public void toolCalled(String text) {
        clearThinkingLine();
        ToolCallParts parts = parseToolCall(text);
        StringBuilder display = new StringBuilder(parts.display());
        if (parts.scope() != null) display.append(' ').append(parts.scope());
        if (parts.showArgs()) display.append(' ').append(parts.args());
        if (theme.theme() == CliTheme.CODEX) {
            out.println();
            out.println("┌ " + display);
        } else {
            // The one separator in this whole render path: marks the boundary between two
            // different tool calls. Everything inside one call (▶ → preview/confirm → ◀) prints
            // with no separators of its own — see toolResult()/bashCommand()/etc. Dimmed so it
            // reads as structure, not content — stays visually distinct from the ▶/◀ lines even
            // with zero indentation separating them.
            out.println("  " + dim("─".repeat(44)));
            out.println("  ▶ " + display);
        }
        out.flush();
    }

    @Override
    public void toolResult(String text) {
        String observation = stripResultLabel(text);
        Matcher bashMatch = BASH_EXIT_HEADER.matcher(observation);
        String statusLine;
        String body;
        if (bashMatch.find()) {
            int exitCode = Integer.parseInt(bashMatch.group(1));
            statusLine = (exitCode == 0 ? green("✓") : red("✗")) + " exit " + exitCode;
            body = observation.substring(bashMatch.end());
        } else if (observation.startsWith("Error")) {
            statusLine = red("✗") + " error";
            body = observation;
        } else {
            String trimmed = observation.strip();
            int nl = trimmed.indexOf('\n');
            statusLine = truncateLine(nl < 0 ? trimmed : trimmed.substring(0, nl));
            body = nl < 0 ? "" : trimmed.substring(nl + 1);
        }

        String marker = theme.theme() == CliTheme.CODEX ? "└ " : "  ◀ ";
        String indent = theme.theme() == CliTheme.CODEX ? "│ " : "    ";
        out.println(marker + statusLine);
        printToolResultBody(body, indent);
        out.flush();
    }

    @Override
    public void todosUpdated(String json) {
        List<TodoEntry> items = parseTodoEntries(json);
        if (items.isEmpty()) return;
        if (theme.theme() == CliTheme.CODEX) {
            out.println("│ Todos:");
            for (TodoEntry item : items) {
                out.println("│ " + todoMarker(item.status()) + " " + item.content());
            }
        } else {
            out.println("  Todos:");
            for (TodoEntry item : items) {
                out.println("    " + todoMarker(item.status()) + " " + item.content());
            }
        }
        out.flush();
    }

    @Override
    public void bashCommand(String command) {
        if (theme.theme() == CliTheme.CODEX) {
            out.println("│ $ " + command);
        } else {
            out.println("  $ " + command);
        }
        out.flush();
    }

    @Override
    public void filePreview(String path, String content, boolean isNew) {
        String[] lines = content.split("\n", -1);
        int preview = Math.min(lines.length, 20);
        String header = path + (isNew ? "  (new file)" : "  (overwrites existing)");
        if (theme.theme() == CliTheme.CODEX) {
            out.println("│ " + header);
            for (int i = 0; i < preview; i++) {
                out.printf("│ %4d  %s%n", i + 1, truncateLine(lines[i]));
            }
            if (lines.length > preview) {
                out.println("│ ... (" + (lines.length - preview) + " more lines)");
            }
        } else {
            out.println("  Write file: " + header);
            for (int i = 0; i < preview; i++) {
                out.printf("  %4d  %s%n", i + 1, truncateLine(lines[i]));
            }
            if (lines.length > preview) {
                out.printf("  ... (%d more lines)%n", lines.length - preview);
            }
        }
        out.flush();
    }

    @Override
    public void editPreview(String path, String oldString, String newString) {
        if (theme.theme() == CliTheme.CODEX) {
            out.println("│ " + path);
            for (String line : oldString.split("\n", -1)) {
                out.println("│ " + red("- " + truncateLine(line)));
            }
            for (String line : newString.split("\n", -1)) {
                out.println("│ " + green("+ " + truncateLine(line)));
            }
        } else {
            out.println("  Edit file: " + path);
            for (String line : oldString.split("\n", -1)) {
                out.println("  " + red("- " + truncateLine(line)));
            }
            for (String line : newString.split("\n", -1)) {
                out.println("  " + green("+ " + truncateLine(line)));
            }
        }
        out.flush();
    }

    @Override
    public void mcpToolPreview(String server, String tool, Object args) {
        String argsJson;
        try {
            argsJson = MAPPER.writeValueAsString(args);
        } catch (Exception e) {
            argsJson = String.valueOf(args);
        }
        if (theme.theme() == CliTheme.CODEX) {
            out.println("│ " + server + "_" + tool + " " + argsJson);
        } else {
            // No "MCP call: X" header here — toolCalled() already printed server_tool on the ▶
            // line right above this.
            out.println("  " + argsJson);
        }
        out.flush();
    }

    @Override
    public void setApprovalSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("Approval session ID must not be blank");
        }
        approvalSessionId = sessionId;
    }

    @Override
    public ConfirmChoice confirm(String verb, String rememberKey) {
        // Capture before asking so an in-flight response cannot grant a different session.
        String sessionId = approvalSessionId;
        ApprovalKey key = sessionId != null && rememberKey != null
                ? new ApprovalKey(sessionId, rememberKey) : null;
        if (key != null && alwaysAllowed.contains(key)) {
            return ConfirmChoice.YES;
        }
        ConfirmChoice choice = confirmationHandler != null
                ? confirmationHandler.apply(verb, rememberKey)
                : theme.theme() != CliTheme.CODEX ? confirmLine(verb) : confirmMenu(verb);
        if (choice == ConfirmChoice.ALWAYS && key != null) {
            alwaysAllowed.add(key);
        }
        return choice;
    }

    private ConfirmChoice confirmMenu(String verb) {
        Attributes original = terminal.enterRawMode();
        try {
            return confirmMenuRaw(verb);
        } finally {
            terminal.setAttributes(original);
        }
    }

    private ConfirmChoice confirmMenuRaw(String verb) {
        ConfirmChoice[] choices = {ConfirmChoice.NO, ConfirmChoice.YES, ConfirmChoice.ALWAYS, ConfirmChoice.PAUSE};
        String[] labels = {"no", "yes", "always (this session)", "pause"};
        int selected = 0;
        out.println("│ " + verb + "?");
        renderChoices(labels, selected);
        while (true) {
            int ch = readChar();
            if (ch == -1) {
                clearChoices(labels.length);
                return unavailableApprovalInput();
            }
            if (ch == '\n' || ch == '\r') {
                clearChoices(labels.length);
                out.println("│ " + labels[selected]);
                out.flush();
                return choices[selected];
            }
            if (ch == 3) {
                clearChoices(labels.length);
                out.println("│ pause");
                out.flush();
                return ConfirmChoice.PAUSE;
            }
            if (ch == 27) {
                int next1 = readChar();
                int next2 = next1 == -1 ? -1 : readChar();
                if (next1 == -1 || next2 == -1) {
                    clearChoices(labels.length);
                    return unavailableApprovalInput();
                }
                if (next1 == '[' && next2 == 'A') {
                    selected = (selected + choices.length - 1) % choices.length;
                    renderChoices(labels, selected);
                    continue;
                }
                if (next1 == '[' && next2 == 'B') {
                    selected = (selected + 1) % choices.length;
                    renderChoices(labels, selected);
                    continue;
                }
                clearChoices(labels.length);
                out.println("│ no");
                out.flush();
                return ConfirmChoice.NO;
            }
            char c = Character.toLowerCase((char) ch);
            if (c == 'y') {
                clearChoices(labels.length);
                out.println("│ yes");
                out.flush();
                return ConfirmChoice.YES;
            }
            if (c == 'n') {
                clearChoices(labels.length);
                out.println("│ no");
                out.flush();
                return ConfirmChoice.NO;
            }
            if (c == 'a') {
                clearChoices(labels.length);
                out.println("│ always (this session)");
                out.flush();
                return ConfirmChoice.ALWAYS;
            }
            if (c == 'p') {
                clearChoices(labels.length);
                out.println("│ pause");
                out.flush();
                return ConfirmChoice.PAUSE;
            }
        }
    }

    @Override
    public void tokenSummary(String json) {
        if (theme.theme() == CliTheme.CODEX) {
            out.println(dim(formatTokenSummary(json, false)));
        } else {
            out.println("  " + "─".repeat(44));
            out.println("  " + formatTokenSummary(json, true));
            out.println();
        }
        out.flush();
    }

    @Override
    public void interruptPausing() {
        out.println();
        out.println(theme.theme() == CliTheme.CODEX ? yellow("pausing current task") : "  Interrupt received. Pausing current task...");
        out.flush();
    }

    @Override
    public void secondInterrupt() {
        out.println();
        out.println(theme.theme() == CliTheme.CODEX ? red("second interrupt, exiting") : "  Second interrupt received. Exiting.");
        out.flush();
    }

    @Override
    public void paused(String sessionName) {
        if (theme.theme() == CliTheme.CODEX) {
            out.println();
            out.printf("%s%n", yellow("paused"));
        } else {
            out.println();
            out.printf("  Task paused.%n");
        }
        out.flush();
    }

    @Override
    public void warning(String message) {
        out.println(theme.theme() == CliTheme.CODEX ? yellow("warn: " + message) : "[warn] " + message);
        out.flush();
    }

    @Override
    public void error(String message) {
        out.println(theme.theme() == CliTheme.CODEX ? red("error: " + message) : "  [error] " + message);
        out.flush();
    }

    @Override
    public void goodbye() {
        out.println(theme.theme() == CliTheme.CODEX ? "bye" : "Goodbye!");
        out.flush();
    }

    private void clearThinkingLine() {
        if (thinkingLineActive) {
            out.print("\r" + " ".repeat(24) + "\r");
            out.flush();
            thinkingLineActive = false;
        }
    }

    private ConfirmChoice confirmLine(String verb) {
        String label = Character.toUpperCase(verb.charAt(0)) + verb.substring(1);
        out.print("  " + label + "? [y/N/pause/always (this session)] ");
        out.flush();
        // No trailing println() here — the terminal's own echo of the user's Enter keypress
        // already advances to a new line (confirmLine runs in cooked mode, unlike the arrow-key
        // confirmMenu variant); adding another would reopen the gap toolResult() is meant to close.
        String line = readLine();
        if (line == null) return unavailableApprovalInput();
        String answer = line.trim().toLowerCase();
        if (answer.equals("y") || answer.equals("yes")) return ConfirmChoice.YES;
        if (answer.equals("a") || answer.equals("always")) return ConfirmChoice.ALWAYS;
        if (answer.equals("pause") || answer.equals("/pause") || answer.equals("p")) return ConfirmChoice.PAUSE;
        return ConfirmChoice.NO;
    }

    private void renderChoices(String[] labels, int selected) {
        out.print("\r");
        for (int i = 0; i < labels.length; i++) {
            out.print("│ " + (i == selected ? "> " : "  ") + labels[i]);
            out.print("\n");
        }
        out.print("\033[" + labels.length + "A");
        out.flush();
    }

    private void clearChoices(int lines) {
        out.print("\r");
        for (int i = 0; i < lines; i++) {
            out.print("\033[2K");
            if (i < lines - 1) out.print("\033[1B");
        }
        out.print("\033[" + Math.max(0, lines - 1) + "A");
        out.print("\r");
        out.flush();
    }

    private String readLine() {
        StringBuilder sb = new StringBuilder();
        int ch;
        while ((ch = readChar()) != -1 && ch != '\n' && ch != '\r') {
            sb.append((char) ch);
        }
        return ch == -1 ? null : sb.toString();
    }

    private ConfirmChoice unavailableApprovalInput() {
        out.println("Authorization input unavailable; pausing task.");
        out.flush();
        return ConfirmChoice.PAUSE;
    }

    private int readChar() {
        try {
            return terminal.reader().read();
        } catch (IOException e) {
            return -1;
        }
    }

    private String formatTokenSummary(String json, boolean verbose) {
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode total = root.path("total");
            long prompt = total.path("prompt_tokens").asLong();
            long completion = total.path("completion_tokens").asLong();
            long cached = total.path("cached_tokens").asLong();
            long toolCalls = total.path("tool_calls").asLong();
            long elapsedMs = root.path("elapsed_ms").asLong();
            long llmMs = root.path("llm_ms").asLong();

            String completeness = root.path("usage_complete").asBoolean(true) ? ""
                    : " · partial usage (" + root.path("missing_usage_calls").asInt() + " summary calls unavailable)";
            if (verbose) {
                String cachePart = cached > 0 ? String.format(" · cache hit %d", cached) : "";
                return String.format("Tokens: %d in -> %d out%s · tools %d · %.1fs (LLM %.1fs)",
                        prompt, completion, cachePart, toolCalls, elapsedMs / 1000.0, llmMs / 1000.0) + completeness;
            }
            String cachePart = cached > 0 ? String.format(" · cache %d", cached) : "";
            return String.format("tokens %d -> %d%s · tools %d · %.1fs · llm %.1fs",
                    prompt, completion, cachePart, toolCalls, elapsedMs / 1000.0, llmMs / 1000.0) + completeness;
        } catch (Exception e) {
            return json;
        }
    }

    /**
     * One TOOL_CALLED event's text, broken into its pieces. The producer format is
     * {@code "[<scope>] <type>:<name> <args-json>"} (scope/type both optional) — see
     * CapabilityExecutor.labelToolCall(). {@code showArgs} is false when this tool already prints
     * its own dedicated preview (bash command, file write/edit diff, MCP call args), so the args
     * aren't shown twice.
     */
    private record ToolCallParts(String scope, String display, String args, boolean showArgs) {}

    private ToolCallParts parseToolCall(String text) {
        String t = text == null ? "" : text.trim();
        String scope = null;
        if (t.startsWith("[")) {
            int end = t.indexOf(']');
            if (end > 0) {
                scope = t.substring(0, end + 1);
                t = t.substring(end + 1).trim();
            }
        }
        int space = t.indexOf(' ');
        String typeAndName = space > 0 ? t.substring(0, space) : t;
        String args = space > 0 ? t.substring(space + 1).trim() : "";
        boolean isMcpTool = typeAndName.startsWith("mcp_tool:");
        String bareName = isMcpTool ? typeAndName.substring("mcp_tool:".length()) : typeAndName;
        String display = isMcpTool ? bareName : typeAndName;
        boolean showArgs = !args.isBlank() && !isMcpTool && !HAS_DEDICATED_PREVIEW.contains(bareName);
        return new ToolCallParts(scope, display, args, showArgs);
    }

    /**
     * Drops the "[&lt;scope&gt;] &lt;type&gt;:&lt;name&gt; -&gt; " label CapabilityExecutor
     * prepends to every TOOL_RESULT event (formatToolResult()) — toolCalled() just printed the
     * same scope/type/name, so repeating it here is pure duplication. The label itself never
     * contains " -> " (only the observation that follows might, in principle), so splitting on the
     * first occurrence is safe for the real producer format even though it's a string convention,
     * not a real schema.
     */
    private String stripResultLabel(String text) {
        if (text == null) return "";
        int idx = text.indexOf(" -> ");
        return idx >= 0 ? text.substring(idx + 4) : text;
    }

    private void printToolResultBody(String body, String indent) {
        if (body == null) return;
        String trimmed = body.strip();
        if (trimmed.isEmpty()) return;
        String[] lines = trimmed.split("\n", -1);
        int shown = Math.min(lines.length, MAX_TOOL_RESULT_LINES);
        for (int i = 0; i < shown; i++) {
            out.println(indent + truncateLine(lines[i]));
        }
        if (lines.length > shown) {
            out.println(indent + "... (" + (lines.length - shown) + " more lines)");
        }
    }

    private String truncateLine(String line) {
        return line.length() <= MAX_LINE_CHARS ? line : line.substring(0, MAX_LINE_CHARS) + "…";
    }

    private record TodoEntry(String content, String status) {}

    private List<TodoEntry> parseTodoEntries(String json) {
        List<TodoEntry> result = new ArrayList<>();
        try {
            JsonNode arr = MAPPER.readTree(json);
            if (arr.isArray()) {
                for (JsonNode node : arr) {
                    result.add(new TodoEntry(node.path("content").asText(""), node.path("status").asText("")));
                }
            }
        } catch (Exception ignored) {
            // Malformed/empty todo JSON — show nothing rather than a parse error for a
            // purely-informational checklist.
        }
        return result;
    }

    private String todoMarker(String status) {
        String s = status == null ? "" : status.toUpperCase();
        return switch (s) {
            case "COMPLETED" -> green("☑");
            case "IN_PROGRESS" -> yellow("◐");
            default -> "☐";
        };
    }

    private String simplifyToolText(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.startsWith("mcp_tool:bash")) return "bash";
        if (t.startsWith("mcp_tool:")) {
            int space = t.indexOf(' ');
            return space > 0 ? t.substring("mcp_tool:".length(), space) : t.substring("mcp_tool:".length());
        }
        return t;
    }

    private String cyan(String text) { return theme.colorEnabled() ? Ansi.CYAN + text + Ansi.RESET : text; }

    private String dim(String text) {
        return theme.colorEnabled() ? Ansi.DIM + text + Ansi.RESET : text;
    }

    private String yellow(String text) {
        return theme.colorEnabled() ? Ansi.YELLOW + text + Ansi.RESET : text;
    }

    private String red(String text) {
        return theme.colorEnabled() ? Ansi.RED + text + Ansi.RESET : text;
    }

    private String green(String text) {
        return theme.colorEnabled() ? Ansi.GREEN + text + Ansi.RESET : text;
    }
}
