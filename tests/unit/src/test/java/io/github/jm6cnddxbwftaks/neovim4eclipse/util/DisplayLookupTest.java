// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.RepositoryFiles;

/**
 * Nothing in the plug-in makes an SWT display: no source of it calls {@code Display.getDefault()};
 * and the workbench's display is looked up in one place only, {@code editor/SwtUiExecutor}.
 *
 * <p><b>Why.</b> {@code Display.getDefault()} returns the default display and <em>creates</em> one
 * when there is none, which is the case once Eclipse has disposed its own at exit. A call then, on a
 * thread that is not the UI thread, made a second display: macOS refuses that off its main thread and
 * logged "Invalid thread access" at every exit (see {@code editor/LiveDisplay}). The plug-in uses
 * lookups that never make one instead: {@code SwtUiExecutor.INSTANCE} to hand work to the UI thread,
 * {@code SwtUiExecutor.display()} for the display itself, a widget's own {@code getDisplay()}, or
 * {@code Display.getCurrent()} on the UI thread.
 *
 * <p><b>Why one place for the workbench's display.</b> {@code PlatformUI.getWorkbench().getDisplay()}
 * makes nothing, but it returns the display also once Eclipse has disposed it: a caller then has to
 * check, and one that forgot threw at exit. {@code SwtUiExecutor} checks once ({@code LiveDisplay}),
 * so the rule "work for a display that is gone is dropped" holds for every caller.
 *
 * <p><b>How.</b> Two checks over every Java source under {@code plugins/} (git's list,
 * {@link RepositoryFiles}), comments left out, so that the docs may still name the call they warn
 * about. Example: {@code // not Display.getDefault()} passes; {@code Display.getDefault().asyncExec(r)},
 * {@code Display::getDefault} and a static import of it fail, with file and line. Likewise
 * {@code shell.getDisplay()} passes, while {@code PlatformUI.getWorkbench().getDisplay()} or
 * {@code SwtUiExecutor.workbenchDisplay()} outside {@code SwtUiExecutor} fails. The checks read
 * names, not types: a widget named {@code workbenchShell} would fail too (rename it), and a
 * workbench named {@code wb} would pass. Tests may call any of these: a test owns its display.
 */
class DisplayLookupTest {

    /**
     * The call or a method reference to it, with any spacing (line breaks too), or a static import
     * of it (or of all of {@code Display}'s static members).
     */
    private static final Pattern CALL = Pattern.compile(
            "\\bDisplay\\s*(?:\\.|::)\\s*getDefault\\b|import\\s+static\\s+org\\.eclipse\\.swt\\.widgets\\.Display\\s*\\.\\s*(?:getDefault|\\*)");

    /**
     * The workbench's display asked of the workbench: {@code PlatformUI.getWorkbench().getDisplay()},
     * {@code workbench.getDisplay()} (any name with "workbench" in it). A widget's own
     * {@code getDisplay()} ({@code shell.getDisplay()}) is not this: a widget's display is never
     * disposed while the widget lives. Also a method reference ({@code IWorkbench::getDisplay}), and
     * a call of {@code SwtUiExecutor.workbenchDisplay()}, which hands out the same possibly disposed
     * display (its method reference, passed to {@code LiveDisplay.find}, is fine).
     */
    private static final Pattern WORKBENCH_DISPLAY = Pattern.compile(
            "(?i)\\b\\w*workbench\\w*\\s*(?:\\(\\s*\\))?\\s*(?:\\.|::)\\s*getDisplay\\b"
                    + "|(?<!::)\\s*\\bworkbenchDisplay\\s*\\(");

    /** The one source that may ask the workbench for its display. */
    private static final String THE_LOOKUP = "/editor/SwtUiExecutor.java";

    @Test
    void noPlugInSourceCallsDisplayGetDefault() throws IOException {
        Path root = repoRoot();
        List<String> calls = new ArrayList<>();
        for (String file : sources(root)) {
            calls.addAll(callsIn(file, withoutComments(Files.readString(root.resolve(file), StandardCharsets.UTF_8)), CALL));
        }
        assertEquals(List.of(), calls, "Display.getDefault() makes a display when there is none:"
                + " use SwtUiExecutor (editor/LiveDisplay says why)");
    }

    @Test
    void onlySwtUiExecutorAsksTheWorkbenchForItsDisplay() throws IOException {
        Path root = repoRoot();
        List<String> calls = new ArrayList<>();
        for (String file : sources(root)) {
            if (!file.endsWith(THE_LOOKUP)) {
                calls.addAll(callsIn(file, withoutComments(Files.readString(root.resolve(file), StandardCharsets.UTF_8)),
                        WORKBENCH_DISPLAY));
            }
        }
        assertEquals(List.of(), calls, "the workbench's display may be disposed: use SwtUiExecutor.INSTANCE"
                + " or SwtUiExecutor.display(), which check");
    }

    @Test
    void theWorkbenchLookupIsFoundAndAWidgetsIsNot() {
        String source = """
                Display d = PlatformUI.getWorkbench().getDisplay();
                workbench.getDisplay().asyncExec(r);
                IWorkbench wb = PlatformUI.getWorkbench(); wb.getDisplay();
                shell.getDisplay().asyncExec(r);
                widget.getDisplay();
                windows.map(IWorkbench::getDisplay);
                SwtUiExecutor.workbenchDisplay().asyncExec(r);
                new ClipboardBridge(SwtUiExecutor::workbenchDisplay);
                """;

        assertEquals(List.of("F:1", "F:2", "F:6", "F:7"), lineNumbers(callsIn("F", source, WORKBENCH_DISPLAY)),
                "a variable named otherwise (wb) is not caught: the pattern reads names, not types");
    }

    /** The plug-in's Java sources, relative to {@code root}. */
    private static List<String> sources(Path root) throws IOException {
        List<String> sources = RepositoryFiles.list(root).stream()
                .filter(f -> f.startsWith("plugins/") && f.endsWith(".java") && !f.contains("/target/"))
                .toList();
        assertTrue(!sources.isEmpty(), "no plug-in source found under " + root);
        assertTrue(sources.stream().anyMatch(f -> f.endsWith(THE_LOOKUP)), "the lookup moved: " + THE_LOOKUP);
        return sources;
    }

    @Test
    void commentsAreLeftOutAndLinesKept() {
        String source = """
                /** Not {@code Display.getDefault()}: it makes a display. */
                int a; // Display.getDefault() here too
                /* a block
                   Display.getDefault() */ Display.getDefault().asyncExec(r);
                String s = "// not a comment"; Display.getDefault();
                """;

        assertEquals(List.of("F:4", "F:5"), lineNumbers(callsIn("F", withoutComments(source), CALL)),
                "code after a block comment, and after a // inside a string, is read; comments are not");
    }

    @Test
    void everySpellingOfTheCallIsFound() {
        String q = "\"\"\""; // a text block's quotes, written so that this file stays one Java source
        String source = "Supplier<Display> s = Display::getDefault;\n"
                + "Display\n    .getDefault().asyncExec(r);\n"
                + "import static org.eclipse.swt.widgets.Display.getDefault;\n"
                + "import static org.eclipse.swt.widgets.Display.*;\n"
                + "String tags = " + q + "\n    /*tag*\n    " + q + "; Display.getDefault();\n";

        assertEquals(List.of("F:1", "F:2", "F:4", "F:5", "F:8"), lineNumbers(callsIn("F", withoutComments(source), CALL)),
                "a method reference, a call over two lines, static imports, and code after a text block"
                        + " holding /* are found");
    }

    @Test
    void anEscapedQuoteEndsNoTextBlock() {
        String q = "\"\"\"";
        String source = "String s = " + q + "\n  a \\" + q + " b /* c\n  " + q + ";\n"
                + "Display.getDefault();\n"
                + "// */\n";

        assertEquals(List.of("F:4"), lineNumbers(callsIn("F", withoutComments(source), CALL)),
                "the block ends at its own quotes, not at \\\"\"\", so the /* in it starts no comment");
    }

    /** {@code file:line: text} for each match of {@code pattern} in {@code code} (comments already left out). */
    private static List<String> callsIn(String file, String code, Pattern pattern) {
        List<String> calls = new ArrayList<>();
        Matcher m = pattern.matcher(code);
        while (m.find()) {
            int line = 1 + (int) code.substring(0, m.start()).chars().filter(c -> c == '\n').count();
            int from = code.lastIndexOf('\n', m.start()) + 1;
            int to = code.indexOf('\n', m.start());
            calls.add(file + ":" + line + ": " + code.substring(from, to < 0 ? code.length() : to).strip());
        }
        return calls;
    }

    private static List<String> lineNumbers(List<String> calls) {
        return calls.stream().map(c -> c.substring(0, c.indexOf(": "))).toList();
    }

    /**
     * {@code source} with its comments replaced by nothing but their line breaks, so that line
     * numbers still match the file. String and character literals and text blocks are kept as they
     * are: a {@code //} or {@code /*} inside one starts no comment (example: {@code core/PluginHelp}'s
     * help tags hold {@code /*neovim4eclipse*} in a text block).
     */
    static String withoutComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            char next = i + 1 < n ? source.charAt(i + 1) : '\0';
            if (c == '/' && next == '/') {
                while (i < n && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && next == '*') {
                i += 2;
                while (i < n && !(source.charAt(i) == '*' && i + 1 < n && source.charAt(i + 1) == '/')) {
                    if (source.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i += 2;
            } else if (source.startsWith("\"\"\"", i)) {
                int end = i + 3;
                while (end < n && !source.startsWith("\"\"\"", end)) {
                    end += source.charAt(end) == '\\' && end + 1 < n ? 2 : 1; // \""" ends no text block
                }
                end = Math.min(n, end + 3);
                out.append(source, i, end);
                i = end;
            } else if (c == '"' || c == '\'') {
                out.append(c);
                i++;
                while (i < n && source.charAt(i) != c && source.charAt(i) != '\n') {
                    if (source.charAt(i) == '\\' && i + 1 < n) {
                        out.append(source.charAt(i++));
                    }
                    out.append(source.charAt(i++));
                }
                if (i < n && source.charAt(i) == c) {
                    out.append(c);
                    i++;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static Path repoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("AGENTS.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("AGENTS.md not found above " + System.getProperty("user.dir"));
        }
        return dir;
    }
}
