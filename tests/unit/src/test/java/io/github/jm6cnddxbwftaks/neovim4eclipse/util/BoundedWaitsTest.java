// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.RepositoryFiles;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WaitFinder.WaitKind;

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
 * <p><b>How.</b> {@link WaitFinder} reads every Java source under {@code tests/} (git's list, {@link RepositoryFiles})
 * with javac, together with the plug-in's own sources, so that the types are known: a program a test writes for a child
 * process, or Lua it sends Neovim, is a string, and may sleep as it likes, and {@code get()} on a {@code Map} is no
 * wait. These are refused:
 * <ul>
 * <li>a call with no limit that can block: {@code thread.join()}, {@code process.waitFor()}, {@code latch.await()},
 * {@code future.get()}, {@code queue.take()}, the end of a {@code try (var pool = ...)}, and {@code join(0)} and
 * {@code wait(0)}, which wait for ever too, also as a method reference ({@code CompletableFuture::join});</li>
 * <li>a sleep ({@code Thread.sleep}, {@code TimeUnit.X.sleep}, {@code LockSupport.park}, {@code Display.sleep()})
 * outside the files of the shared waits ({@link #WAIT_HELPERS}).</li>
 * </ul>
 * A call whose name stands on a line that holds {@code // waits: <why>} is accepted: the few waits that must have no
 * limit, or must sleep, say why there (example: {@code TestWait.hold}, which keeps Neovim's input thread busy until
 * the test lets it go). What the check cannot see is listed at {@link WaitFinder}, "Not seen".
 */
class BoundedWaitsTest {

    /** The files of the shared waits, which may sleep between their looks at the condition. */
    static final Set<String> WAIT_HELPERS = Set.of(
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/TestWait.java",
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared-swt/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/EventLoop.java",
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/io/github/jm6cnddxbwftaks/neovim4eclipse/editor/UiTestSupport.java");

    /** What a line says to keep a wait without a limit. */
    static final String WAITS = "// waits:";

    /**
     * The packages of the test snippets below, and the values they use, on the line of their first statement:
     * {@code job}, {@code display} and {@code document} are Eclipse's, whose types javac does not know here.
     */
    private static final String SNIPPET = "import java.util.*; import java.util.concurrent.*; import java.util.function.*;"
            + " import java.util.stream.*; import java.util.concurrent.locks.*; import org.eclipse.core.runtime.jobs.Job;"
            + " import org.eclipse.jface.text.IDocument; import org.eclipse.swt.widgets.Display; class F { void m(Process p,"
            + " Thread thread, CountDownLatch latch, Condition done, Object lock, ExecutorService pool, Job job, Display"
            + " display, IDocument document) throws Exception { ";

    /**
     * About four seconds, most of them javac's: it works out the types of all the tests and of the plug-in.
     */
    @Test
    void everyWaitInTheTestsHasALimitOrSaysWhyNot() throws IOException {
        Path root = repoRoot();
        Map<String, String> sources = new LinkedHashMap<>();
        for (String file : javaSources(root)) {
            sources.put(file, Files.readString(root.resolve(file), StandardCharsets.UTF_8));
        }
        assertEquals(List.of(), waitsIn(sources), "a wait without a limit hangs the run when what it waits for never"
                + " comes, and a sleep guesses at the machine's speed: wait for a state with TestWait (until, await,"
                + " join, get, ran), EventLoop.until on the UI thread or UiTestSupport.waitUntil; a wait that must"
                + " have no limit says why on its line, after " + WAITS + "; if it is no wait but Eclipse's own get()"
                + " or close(), declare the variable with its type instead of var (WaitFinder)");
    }

    /**
     * The refused waits of {@code sources} (file name to text), as {@code file:line: text}. The plug-in's own sources
     * are there for their types alone: its waits are the plug-in's matter.
     */
    private static List<String> waitsIn(Map<String, String> sources) {
        return WaitFinder.find(sources).stream()
                .filter(w -> !w.file().startsWith("plugins/"))
                .filter(w -> w.kind() != WaitKind.SLEEP || !WAIT_HELPERS.contains(w.file()))
                .filter(w -> !w.text().contains(WAITS))
                .map(w -> w.file() + ":" + w.line() + ": " + w.text())
                .distinct()
                .toList();
    }

    private static List<String> waitsIn(String file, String source) {
        return waitsIn(Map.of(file, source));
    }

    /** The refused waits of {@code statements} as the body of a method; line 1 is the first statement's. */
    private static List<String> waitsInStatements(String file, String statements) {
        return waitsIn(file, SNIPPET + statements + "\n} }\n");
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
                done.awaitUninterruptibly();
                thread.join(0);
                wait(0);
                thread.join(0, 0);
                lock.wait(0L, 0);
                """;
        assertEquals(List.of("F:1", "F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10", "F:11", "F:12"),
                lineNumbers(waitsInStatements("F", source)), "join(0), wait(0) and their (0, 0) wait for ever too");
    }

    @Test
    void aWaitWithALimitIsNot() {
        String source = """
                p.waitFor(5, TimeUnit.SECONDS);
                thread.join(java.time.Duration.ofSeconds(5));
                latch.await(5, TimeUnit.SECONDS);
                pool.submit(() -> 1).get(5, TimeUnit.SECONDS);
                thread.join(1);
                lock.wait(5);
                new CompletableFuture<String>().getNow(null);
                new LinkedBlockingQueue<String>().poll(1, TimeUnit.SECONDS);
                """;
        assertEquals(List.of(), waitsInStatements("F", source));
    }

    @Test
    void theSameNameOnAnotherTypeIsNoWait() {
        String source = """
                Supplier<String> answer = () -> "x";
                answer.get();
                Map.of("a", "b").get("a");
                String.join(", ", List.of("a"));
                Stream.of(answer).map(Supplier::get);
                class Probe { static void await() { } void take() { } void sleep() { } void close() { } }
                Probe.await(); new Probe().take(); new Probe().sleep(); new Probe().close();
                """;
        assertEquals(List.of(), waitsInStatements("F", source));
    }

    @Test
    void aFutureIsFoundWhereverItComesFrom() {
        String source = """
                CompletableFuture<Map<String, List<Object>>> answer = new CompletableFuture<>();
                var made = answer.thenApply(x -> x);
                answer.get(); // comment
                answer.join();
                made.get();
                pool.submit(() -> 1).get();
                p.onExit().get();
                CompletableFuture.allOf(answer, made).get();
                List.of(answer).get(0).get();
                new Object() { Future<String> later() { return null; } }.later().get();
                Stream.of(answer).map(CompletableFuture::join);
                List.of(1).forEach(x -> { Supplier<Object> s = answer::join; });
                """;
        assertEquals(List.of("F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10", "F:11", "F:12"),
                lineNumbers(waitsInStatements("F", source)));
    }

    @Test
    void aFutureFromAnotherFileIsFound() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("plugins/Session.java", """
                class Session { java.util.concurrent.CompletableFuture<String> mode() { return null; } }
                """);
        sources.put("tests/SessionTest.java", """
                class SessionTest {
                    void m(Session session) throws Exception {
                        session.mode().get();
                    }
                }
                """);
        assertEquals(List.of("tests/SessionTest.java:3"), lineNumbers(waitsIn(sources)));
    }

    @Test
    void queuesPermitsAndPoolsAreFoundByTheirTypes() {
        String source = """
                LinkedBlockingDeque<String> lines = new LinkedBlockingDeque<>();
                Semaphore permits = new Semaphore(1);
                lines.take();
                lines.put("x");
                permits.acquire(2);
                List.of("a").forEach(x -> { Callable<String> c = lines::takeFirst; });
                try (var own = Executors.newCachedThreadPool()) { own.submit(() -> 1); }
                try (pool) { pool.submit(() -> 1); }
                pool.close();
                pool.invokeAll(List.of(() -> 1));
                lines.add("x");
                """;
        assertEquals(List.of("F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10"),
                lineNumbers(waitsInStatements("F", source)), "a pool's close() waits for its work");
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
                Stream.of(5L).forEach(x -> { Callable<Object> c = () -> { Thread.sleep(x); return null; }; });
                """;
        assertEquals(List.of("F:1", "F:2", "F:3", "F:4", "F:6", "F:7"), lineNumbers(waitsInStatements("F", source)));
        assertEquals(List.of(), waitsInStatements(WAIT_HELPERS.iterator().next(), source), "the shared waits may sleep");
        assertEquals(1, waitsInStatements(WAIT_HELPERS.iterator().next(), "latch.await();").size(),
                "but not wait without a limit");
    }

    @Test
    void aStaticallyImportedSleepIsFound() {
        String source = """
                import static java.lang.Thread.sleep;
                import static java.util.concurrent.TimeUnit.SECONDS;
                import static java.util.concurrent.locks.LockSupport.*;
                class F {
                    void m() throws Exception {
                        sleep(5);
                        SECONDS.sleep(5);
                        parkNanos(5);
                    }
                }
                """;
        assertEquals(List.of("F:6", "F:7", "F:8"), lineNumbers(waitsIn("F", source)));
    }

    /** Eclipse's own types are unknown here, so the name decides (see {@link WaitFinder}). */
    @Test
    void theWaitsOfEclipsesTypesAreFoundByName() {
        String source = """
                job.join();
                job.join(0, null);
                Job.getJobManager().join(this, null);
                job.join(5000, null);
                document.get();
                Stream.of(job).forEach(Job::join);
                job.wait(0);
                """;
        assertEquals(List.of("F:1", "F:2", "F:3", "F:6", "F:7"), lineNumbers(waitsInStatements("F", source)));
    }

    /** What stands beside or inside a call of an unknown type is still judged by its own. */
    @Test
    void theTypesAreKnownBesideEclipses() {
        String source = """
                display.asyncExec(() -> pool.submit(() -> 1).get());
                document.addDocumentListener(event -> { latch.await(); });
                display.asyncExec(latch::await);
                Future<IDocument> later = null; later.get();
                var made = pool.submit(() -> document); made.get();
                class Page extends Display { Future<String> f; void n() throws Exception { f.get(); } }
                """;
        assertEquals(List.of("F:1", "F:2", "F:3", "F:4", "F:5", "F:6"), lineNumbers(waitsInStatements("F", source)));
    }

    /** An argument of an Eclipse type can leave a call without a type for javac; it is refused unless surely no wait. */
    @Test
    void aFutureMadeFromEclipsesTypesIsFound() {
        String source = """
                CompletableFuture.supplyAsync(() -> document.get(), Display.getDefault()::asyncExec).get();
                var task = new FutureTask<>(document::get); task.get();
                pool.submit(document::get).get();
                CompletableFuture.completedFuture(job).get();
                Map<Job, Future<String>> byJob = Map.of(); byJob.get(job).get();
                List<Future<Job>> later = List.of(); for (var f : later) f.get();
                CompletableFuture.supplyAsync(document::get).thenApply(x -> x).get();
                try (var own = Executors.newFixedThreadPool(job.hashCode())) { }
                pool.invokeAll(List.of(document::get));
                display.asyncExec(pool.submit(document::get)::get);
                var queue = new LinkedBlockingQueue<>(List.of(document)); job.listen(queue::put);
                """;
        assertEquals(List.of("F:1", "F:2", "F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10",
                "F:11"), lineNumbers(waitsInStatements("F", source)));
    }

    @Test
    void whatCannotBeAFutureIsNoWaitBesideEclipsesTypes() {
        String source = """
                class Page { IDocument documentOf(Job of) { return null; } void n() { documentOf(job.next()).get(); } }
                display.getProvider().getDocument(job.next()).get();
                new Object() { Supplier<String> name(Job of) { return null; } }.name(job.next()).get();
                job.wait(5);
                new org.eclipse.swt.widgets.Shell(display).close();
                new java.util.concurrent.atomic.AtomicReference<>(document).get();
                for (org.eclipse.swt.widgets.Shell shell : display.getShells()) { shell.close(); }
                """;
        assertEquals(List.of(), waitsInStatements("F", source));
    }

    @Test
    void aLineThatSaysWhyIsAcceptedAndStringsCommentsAndTextBlocksAreNotRead() {
        String q = "\"\"\""; // a text block's quotes, written so that this file stays one Java source
        String source = "latch.await(); // waits: the test lets it go in a finally\n"
                + "// thread.join(); in a comment\n"
                + "/* Thread.sleep(5) */ String s = \"Thread.sleep(5); p.waitFor();\";\n"
                + "String program = " + q + "\n    Thread.sleep(30_000);\n    " + q + "; p.waitFor();\n";
        assertEquals(List.of("F:6"), lineNumbers(waitsInStatements("F", source)), "code after a text block is read");
    }

    @Test
    void twoPathsThatDifferOnlyInASpaceStayApart() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("a b/X.java", "class X { void m(Process p) throws Exception { p.waitFor(); } }");
        sources.put("a_b/X.java", "\nclass Y { void m(Process p) throws Exception { p.waitFor(); } }");
        assertEquals(List.of("a b/X.java:1", "a_b/X.java:2"), lineNumbers(waitsIn(sources)));
    }

    @Test
    void aSourceJavacCannotReadWhollyFailsTheCheck() {
        assertFails("F:1", () -> waitsInStatements("F", "p.waitFor(;"));
        assertFails("javac does not find org.example.Missing", () -> waitsIn("F", "import org.example.Missing; class F { }"));
        Map<String, String> twice = new LinkedHashMap<>();
        twice.put("a/X.java", "class X { }");
        twice.put("b/X.java", "class X { }");
        assertFails("b/X.java: the class X is in another source too", () -> waitsIn(twice));
    }

    private static void assertFails(String message, Runnable check) {
        AssertionError failure = assertThrows(AssertionError.class, check::run);
        assertTrue(failure.getMessage().contains(message), failure.getMessage());
    }

    /** The Java sources of the tests and of the plug-in, relative to {@code root}. */
    private static List<String> javaSources(Path root) throws IOException {
        List<String> sources = RepositoryFiles.list(root).stream()
                .filter(f -> (f.startsWith("tests/") || f.startsWith("plugins/")) && f.endsWith(".java")
                        && !f.contains("/target/"))
                .toList();
        assertTrue(sources.size() > 100, "the sources were not found under " + root);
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
