package org.salt.regnexe.cli.tools;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.salt.jlangchain.rag.tools.Tool;
import static org.junit.Assert.*;

public class FileToolsPaginationTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private Tool reader(String text) throws Exception {
        Files.writeString(temporary.getRoot().toPath().resolve("output.txt"), text);
        return FileTools.readFile(new WorkspaceContext(List.of(temporary.getRoot().toPath())));
    }

    private String body(String output) {
        return output.substring(output.indexOf("─".repeat(40) + "\n") + 41);
    }

    @Test
    public void unicodeCharacterPagesReconstructOriginalWithoutSplittingSurrogates() throws Exception {
        String text = "a中😀\n".repeat(1200);
        Tool tool = reader(text);
        StringBuilder reconstructed = new StringBuilder();
        int total = text.codePointCount(0, text.length());
        for (int offset = 0; offset < total; offset += 173) {
            String page = String.valueOf(tool.getFunc().apply(Map.of("path", "output.txt",
                    "char_offset", offset, "char_limit", 173)));
            reconstructed.append(body(page));
            int next = Math.min(total, offset + 173);
            assertTrue(page.contains(next < total ? "next char_offset=" + next : "end of file"));
        }
        assertEquals(text, reconstructed.toString());
    }

    @Test
    public void lineModeFallsBackToCharacterPageAtStartOfOversizedLine() throws Exception {
        String text = "prefix😀\n" + "中".repeat(9000) + "\nsuffix";
        Tool tool = reader(text);
        String page = String.valueOf(tool.getFunc().apply(Map.of("path", "output.txt", "offset", 2)));
        assertEquals("中".repeat(2000), body(page));
        assertTrue(page.contains("next char_offset=2008"));
        String next = String.valueOf(tool.getFunc().apply(Map.of("path", "output.txt", "char_offset", 2008)));
        assertEquals("中".repeat(2000), body(next));
    }

    @Test
    public void normalLinePaginationAndOutOfRangeOffsetsRemainUsable() throws Exception {
        Tool tool = reader("one\ntwo\nthree");
        String page = String.valueOf(tool.getFunc().apply(Map.of("path", "output.txt", "offset", 2, "limit", 1)));
        assertTrue(page.contains("   2  two"));
        assertTrue(page.contains("use offset=3"));
        String end = String.valueOf(tool.getFunc().apply(Map.of("path", "output.txt", "char_offset", Integer.MAX_VALUE)));
        assertEquals("", body(end));
        assertTrue(end.contains("end of file"));
    }
}
