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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.RepositoryFiles;

/**
 * Every wait in the Java tests ends: it waits for a state with {@code TestWait}'s limit, or says on its own line why
 * it has none.
 *
 * <p><b>Why.</b> A test that waits without a limit for something that never comes ({@code process.waitFor()},
 * {@code thread.join()}, {@code latch.await()}, a {@code Display.sleep()} nothing wakes) does not fail: it hangs the
 * whole run, on CI until the job's own time limit, with no word of which test it was. And a test that sleeps for a
 * fixed time either waits longer than it needs or, on a loaded machine, not long enough (CONTRIBUTING.md, "Tests on a
 * loaded machine"). The waits that do it right are few and shared: {@code TestWait.until}, {@code await},
 * {@code join}, {@code get} and {@code ran} (the test modules' {@code shared/}), {@code EventLoop.until} on the UI
 * thread ({@code shared-swt/}), and the UI tests' {@code UiTestSupport.waitUntil} and {@code settle}.
 *
 * <p><b>How.</b> Over every Java source under {@code tests/} (git's list, {@link RepositoryFiles}), with comments,
 * strings and text blocks blanked out first (a program a test writes for a child process, or Lua it sends Neovim,
 * may sleep as it likes), these are refused:
 * <ul>
 * <li>a call with no limit that can block: {@code join()}, {@code waitFor()}, {@code await()} (but
 * {@code ProcessorProbe.await()}, which has one), {@code wait()} and their uninterruptible kinds, and
 * {@code join(0)}, {@code wait(0)} and their {@code (0, 0)}, which wait for ever too;</li>
 * <li>{@code get()} or {@code join()} on a name the same file declares as a future, or right after a call whose name
 * ends in {@code Async}; {@code take()}, {@code put(...)} and {@code acquire()} on a name declared as a blocking
 * queue or a semaphore;</li>
 * <li>{@code Thread.sleep}, {@code TimeUnit.X.sleep}, {@code LockSupport.park} and {@code Display.sleep()}, outside
 * the files of the shared waits ({@link #WAIT_HELPERS}).</li>
 * </ul>
 * A line that holds {@code // waits: <why>} is accepted: the few waits that must have no limit, or must sleep, say
 * why there (example: {@code TestWait.hold}, which keeps Neovim's input thread busy until the test lets it go). The
 * checks read names, not types: a future that a method of another file returns, called {@code answer.get()} here, is
 * not seen, nor is one declared with {@code var}, and {@code document.get()} is not refused. Nor does the check see
 * a read of a process's output on the test's thread ({@code readAllBytes()}): {@code TestWait.ran} is the way.
 */
class BoundedWaitsTest {

    /** The files of the shared waits, which may sleep between their looks at the condition. */
    static final Set<String> WAIT_HELPERS = Set.of(
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/TestWait.java",
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared-swt/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/EventLoop.java",
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/io/github/jm6cnddxbwftaks/neovim4eclipse/editor/UiTestSupport.java");

    /** What a line says to keep a wait without a limit. */
    static final String WAITS = "// waits:";

    /** A call with no argument that blocks until something happens; {@code ProcessorProbe.await()} has its own limit. */
    private static final Pattern NO_LIMIT = Pattern.compile(
            "(?<!ProcessorProbe)(?<!\\s)\\s*\\.\\s*(?:join|waitFor|wait|await|awaitUninterruptibly|acquireUninterruptibly)\\s*\\(\\s*\\)"
                    + "|(?:\\.\\s*|(?<![\\w.$]))(?:join|wait)\\s*\\(\\s*0[lL]?\\s*(?:,\\s*0\\s*)?\\)"
                    + "|(?<![\\w.$])wait\\s*\\(\\s*\\)");

    /** A sleep, which only the shared waits may do. */
    private static final Pattern SLEEP = Pattern.compile(
            "\\bThread\\s*\\.\\s*sleep\\s*\\(|\\bTimeUnit\\s*\\.\\s*\\w+\\s*\\.\\s*sleep\\s*\\(|\\bLockSupport\\s*\\.\\s*park\\w*\\s*\\("
                    + "|\\.\\s*sleep\\s*\\(\\s*\\)");

    /**
     * A future's {@code get()} or {@code join()} right after a call such as {@code luaAsync(...)}, and a method
     * reference to a blocking call of a type that has one ({@code CompletableFuture::join}, {@code Thread::join}).
     */
    private static final Pattern ASYNC_GET = Pattern.compile(
            "\\w+Async\\s*\\((?:[^()]|\\([^()]*\\))*\\)\\s*\\.\\s*(?:get|join)\\s*\\(\\s*\\)"
                    + "|\\b(?:\\w*Future|FutureTask|Thread|Process|Job|CountDownLatch)\\s*::\\s*(?:get|join|waitFor|await)\\b");

    /** A declaration of a future (field, local, parameter): its name. */
    private static final Pattern FUTURE_NAME = Pattern.compile(
            "\\b(?:\\w*Future|FutureTask)\\s*(?:<(?:[^<>;=]|<(?:[^<>;=]|<[^<>;=]*>)*>)*>)?\\s+(\\w+)\\s*[=;,)]");

    /** A declaration of a blocking queue or a semaphore: its name. */
    private static final Pattern BLOCKING_NAME = Pattern.compile(
            "\\b(?:\\w*Blocking(?:Queue|Deque)|SynchronousQueue|LinkedTransferQueue|TransferQueue|Semaphore)"
                    + "\\s*(?:<(?:[^<>;=]|<[^<>;=]*>)*>)?\\s+(\\w+)\\s*[=;,)]");

    @Test
    void everyWaitInTheTestsHasALimitOrSaysWhyNot() throws IOException {
        Path root = repoRoot();
        List<String> found = new ArrayList<>();
        for (String file : testSources(root)) {
            found.addAll(waitsIn(file, Files.readString(root.resolve(file), StandardCharsets.UTF_8)));
        }
        assertEquals(List.of(), found, "a wait without a limit hangs the run when what it waits for never comes, and a"
                + " sleep guesses at the machine's speed: wait for a state with TestWait (until, await, join, get, ran),"
                + " EventLoop.until on the UI thread or UiTestSupport.waitUntil; a wait that must have no limit says why"
                + " on its line, after " + WAITS + " (BoundedWaitsTest)");
    }

    /** The waits of one source that are refused, as {@code file:line: text}. */
    static List<String> waitsIn(String file, String source) {
        String code = codeOnly(source);
        String[] lines = source.split("\n", -1);
        List<Pattern> patterns = new ArrayList<>(List.of(NO_LIMIT, ASYNC_GET));
        if (!WAIT_HELPERS.contains(file)) {
            patterns.add(SLEEP);
        }
        Set<String> futures = names(code, FUTURE_NAME);
        if (!futures.isEmpty()) {
            String any = String.join("|", futures);
            patterns.add(Pattern.compile("\\b(?:" + any + ")\\s*(?:\\.\\s*(?:get|join)\\s*\\(\\s*\\)|::\\s*(?:get|join)\\b)"));
        }
        Set<String> blocking = names(code, BLOCKING_NAME);
        if (!blocking.isEmpty()) {
            String any = String.join("|", blocking);
            patterns.add(Pattern.compile("\\b(?:" + any + ")\\s*\\.\\s*(?:take\\s*\\(\\s*\\)|acquire\\s*\\(\\s*\\)|put\\s*\\()"));
        }
        Map<Integer, String> found = new TreeMap<>(); // by line, each line once
        for (Pattern pattern : patterns) {
            Matcher m = pattern.matcher(code);
            while (m.find()) {
                int start = m.start() + (code.substring(m.start(), m.end()).length()
                        - code.substring(m.start(), m.end()).stripLeading().length());
                int line = 1 + (int) code.substring(0, start).chars().filter(c -> c == '\n').count();
                String text = lines[line - 1];
                if (!text.contains(WAITS)) {
                    found.put(line, file + ":" + line + ": " + text.strip());
                }
            }
        }
        return List.copyOf(found.values());
    }

    private static Set<String> names(String code, Pattern declaration) {
        Set<String> names = new LinkedHashSet<>();
        Matcher m = declaration.matcher(code);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    /**
     * {@code source} with its comments left out and the text of its strings, characters and text blocks blanked, line
     * breaks kept, so that line numbers still match the file. Example: {@code "Thread.sleep(5)"} becomes {@code ""}.
     */
    static String codeOnly(String source) {
        String code = DisplayLookupTest.withoutComments(source);
        StringBuilder out = new StringBuilder(code.length());
        int i = 0;
        int n = code.length();
        while (i < n) {
            char c = code.charAt(i);
            if (code.startsWith("\"\"\"", i)) {
                out.append("\"\"\"");
                int j = i + 3;
                while (j < n && !code.startsWith("\"\"\"", j)) {
                    if (code.charAt(j) == '\n') {
                        out.append('\n');
                    }
                    j += code.charAt(j) == '\\' && j + 1 < n && code.charAt(j + 1) != '\n' ? 2 : 1; // \" ends nothing
                }
                out.append("\"\"\"");
                i = Math.min(n, j + 3);
            } else if (c == '"' || c == '\'') {
                out.append(c);
                i++;
                while (i < n && code.charAt(i) != c && code.charAt(i) != '\n') {
                    i += code.charAt(i) == '\\' ? 2 : 1;
                }
                if (i < n && code.charAt(i) == c) {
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

    @Test
    void everySpellingOfAWaitWithoutALimitIsFound() {
        String source = """
                p.waitFor();
                new ProcessBuilder("git").start()
                        .waitFor();
                thread.join();
                latch.await();
                lock.wait();
                wait();
                job.join(); done.awaitUninterruptibly();
                thread.join(0);
                wait(0);
                thread.join(0, 0);
                lock.wait(0L, 0);
                """;
        assertEquals(List.of("F:1", "F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10", "F:11", "F:12"),
                lineNumbers(waitsIn("F", source)), "join(0), wait(0) and their (0, 0) wait for ever too");
    }

    @Test
    void aWaitWithALimitIsNot() {
        String source = """
                p.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS);
                thread.join(TestWait.duration());
                latch.await(5, TimeUnit.SECONDS);
                future.get(TestWait.millis(), TimeUnit.MILLISECONDS);
                ProcessorProbe.await();
                ProcessorProbe
                        .await();
                String.join(", ", words);
                document.get();
                value.get();
                waitForAttach(editor, "a.txt");
                """;
        assertEquals(List.of(), waitsIn("F", source));
    }

    @Test
    void aFuturesGetIsFoundByItsDeclaredName() {
        String source = """
                CompletableFuture<Map<String, List<Object>>> answer = new CompletableFuture<>();
                Future<?> run, other;
                answer.get();
                answer.join();
                run.get();
                Stream.of(answer).map(CompletableFuture::join);
                requests.forEach(answer::get);
                s.luaAsync("return 1", x -> { }).get();
                answer.getNow(null);
                answer.get(TestWait.millis(), TimeUnit.MILLISECONDS);
                """;
        assertEquals(List.of("F:3", "F:4", "F:5", "F:6", "F:7", "F:8"), lineNumbers(waitsIn("F", source)),
                "a future's name, a method reference to a future's join or get, and a get right after an *Async call");
    }

    @Test
    void aQueueOrASemaphoreIsFoundByItsDeclaredName() {
        String source = """
                BlockingQueue<String> lines = new LinkedBlockingQueue<>();
                Semaphore permits = new Semaphore(1);
                lines.take();
                lines.put("x");
                permits.acquire();
                lines.poll(1, TimeUnit.SECONDS);
                edits.take();
                """;
        assertEquals(List.of("F:3", "F:4", "F:5"), lineNumbers(waitsIn("F", source)),
                "edits is no blocking queue here (UnpushedEdits.take() does not wait)");
    }

    @Test
    void sleepsAreFoundOutsideTheSharedWaits() {
        String source = """
                Thread.sleep(25);
                TimeUnit.MILLISECONDS.sleep(5);
                LockSupport.parkNanos(1000);
                display.sleep();
                Display.getDefault()
                        .sleep();
                """;
        assertEquals(List.of("F:1", "F:2", "F:3", "F:4", "F:6"), lineNumbers(waitsIn("F", source)));
        assertEquals(List.of(), waitsIn(WAIT_HELPERS.iterator().next(), source), "the shared waits may sleep");
    }

    @Test
    void aLineThatSaysWhyIsAcceptedAndStringsCommentsAndTextBlocksAreNotRead() {
        String q = "\"\"\""; // a text block's quotes, written so that this file stays one Java source
        String source = "release.await(); // waits: the test lets it go in a finally\n"
                + "// thread.join(); in a comment\n"
                + "/* Thread.sleep(5) */ String s = \"Thread.sleep(5); p.waitFor();\";\n"
                + "String program = " + q + "\n    Thread.sleep(30_000);\n    " + q + "; p.waitFor();\n"
                + "char c = '\\''; p.waitFor();\n"
                + "String quoted = " + q + "\n    \\" + q + " Thread.sleep(5);\n    " + q + "; p.waitFor();\n";
        assertEquals(List.of("F:6", "F:7", "F:10"), lineNumbers(waitsIn("F", source)),
                "code after a text block, after an escaped quote, and after a text block holding \\\"\"\" is read");
    }

    /** The Java sources of the tests, relative to {@code root}. */
    private static List<String> testSources(Path root) throws IOException {
        List<String> sources = RepositoryFiles.list(root).stream()
                .filter(f -> f.startsWith("tests/") && f.endsWith(".java") && !f.contains("/target/"))
                .toList();
        assertTrue(sources.size() > 100, "the tests' sources were not found under " + root);
        assertTrue(sources.containsAll(WAIT_HELPERS), "a shared wait moved: " + WAIT_HELPERS);
        return sources;
    }

    private static List<String> lineNumbers(List<String> found) {
        return found.stream().map(c -> c.substring(0, c.indexOf(": "))).toList();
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
