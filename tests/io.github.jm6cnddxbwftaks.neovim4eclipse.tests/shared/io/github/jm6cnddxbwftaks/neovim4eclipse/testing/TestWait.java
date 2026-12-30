// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * How long a test waits for something it expects to happen, the same for every test module.
 *
 * <p>Why one value: a test that waits for Neovim, a thread or the event loop does not know how busy
 * the machine is. On a loaded CI runner an answer that usually takes 50 ms can take seconds, and a
 * test with its own short limit (2 s here, 5 s there) failed although nothing was wrong. One generous
 * limit, used by every wait, removes that guesswork. It costs nothing when the test passes: a wait
 * returns as soon as its condition holds, so the limit is only reached when something is broken.
 *
 * <p>Why a system property: to give a slow machine (or a run pinned to one core, see
 * CONTRIBUTING.md, "Tests on a loaded machine") more time without changing code, or a fast one less,
 * so that a hang fails sooner:
 *
 * <pre>
 * ./mvnw verify -Pui -Dtest.wait.seconds=60
 * </pre>
 *
 * The test POMs pass {@value #PROPERTY} on to the test JVM, as they do {@code nvim.path}. Every test
 * module compiles this file: it lives in the UI test fragment's {@code shared/} folder, which the
 * fragment lists in its build.properties ({@code source..}) and tests/unit, tests/text and tests/swt
 * add as a test source in their POMs.
 *
 * <p>Not for the opposite check, "nothing else happened": waiting the full limit there would make
 * every passing run slow. Those tests ask Neovim a question instead and check once the answer is
 * back, because Neovim sends its notifications in order before that answer (see
 * {@code NeovimBarrier} in tests/unit).
 */
public final class TestWait {

    /** The system property: whole seconds, for example {@code -Dtest.wait.seconds=60}. */
    public static final String PROPERTY = "test.wait.seconds";

    /** The limit when the property is not set: long enough for a loaded two-core CI runner. */
    public static final int DEFAULT_SECONDS = 15;

    private TestWait() {
    }

    /** The limit in milliseconds, for loops that compare against {@code System.currentTimeMillis()}. */
    public static long millis() {
        return seconds(System.getProperty(PROPERTY)) * 1000L;
    }

    /**
     * How long a test Neovim waits for the rest of a mapping ({@code 'timeoutlen'}, in
     * milliseconds): twice {@link #millis()}, longer than any test waits for anything, so that no
     * test can come to depend on the wait running out (one that did would time out first), while a
     * key typed after a loaded machine's pause still completes the mapping. Example: {@code y} then
     * {@code s} of vim-surround's {@code ys}, more than Neovim's default second apart, would run
     * Neovim's own {@code y}. The reasons in full: {@code EndToEndTestBase.waitForTheRestOfAMapping}.
     */
    public static long mappingMillis() {
        return 2 * millis();
    }

    /** The limit as a {@link Duration}, for APIs that take one. */
    public static Duration duration() {
        return Duration.ofMillis(millis());
    }

    /**
     * What {@link #until} waits for. It may throw while the answer is not there yet (Neovim busy,
     * a file not written yet): that counts as "not yet", and the wait goes on.
     */
    @FunctionalInterface
    public interface Condition {
        boolean holds() throws Exception;
    }

    /**
     * Waits until {@code condition} holds, checking it every 25 ms, at most {@link #millis()}.
     * Example: {@code TestWait.until("the file moved", () -> Files.exists(moved), () -> "on disk: "
     * + list(folder))}.
     *
     * @param what  what is waited for, in the failure's message ("timed out waiting for ...")
     * @param state what the test sees instead, added to the failure's message; read only then
     * @throws AssertionError when the limit passes first, naming the condition's last exception, if
     *         its last check threw one
     */
    public static void until(String what, Condition condition, Supplier<String> state)
            throws InterruptedException {
        until(what, condition, state, millis());
    }

    /** {@link #until} with a limit of {@code limitMillis}, for {@code TestWaitTest}'s time-out. */
    static void until(String what, Condition condition, Supplier<String> state, long limitMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + limitMillis;
        while (true) {
            Exception thrown = null;
            try {
                if (condition.holds()) {
                    return;
                }
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                thrown = e; // not yet: see Condition
            }
            if (System.currentTimeMillis() >= deadline) {
                AssertionError timedOut = new AssertionError("timed out waiting for " + what + "; "
                        + state.get() + (thrown == null ? "" : "; its last check threw " + thrown));
                if (thrown != null) {
                    timedOut.initCause(thrown);
                }
                throw timedOut;
            }
            Thread.sleep(25);
        }
    }

    /**
     * Waits until {@code done} is counted down, at most {@link #millis()}. Example: {@code TestWait.await(holding,
     * "the build to hold the workspace")}.
     *
     * @throws AssertionError when the limit passes first, naming {@code what}
     */
    public static void await(CountDownLatch done, String what) throws InterruptedException {
        if (!done.await(millis(), TimeUnit.MILLISECONDS)) {
            throw new AssertionError("timed out waiting for " + what);
        }
    }

    /**
     * Waits until {@code thread} has ended, at most {@link #millis()}.
     *
     * @throws AssertionError when it still runs then, naming it
     */
    public static void join(Thread thread) throws InterruptedException {
        if (!thread.join(duration())) {
            throw new AssertionError("timed out waiting for the thread " + thread.getName() + " to end");
        }
    }

    /**
     * What {@code future} gives, waiting for it at most {@link #millis()}.
     *
     * @throws ExecutionException what the future's work threw, as {@link Future#get()} does
     * @throws AssertionError when the limit passes first
     */
    public static <T> T get(Future<T> future) throws InterruptedException, ExecutionException {
        try {
            return future.get(millis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("timed out waiting for a result", e);
        }
    }

    /** What a process printed (standard output, with standard error if it was redirected there) and its exit code. */
    public record Ran(int exit, String output) {
    }

    /**
     * Waits until {@code process} has ended, at most {@link #millis()}, reading its output meanwhile (a process
     * whose output nobody reads can stop when the pipe is full). Example: {@code TestWait.ran(new
     * ProcessBuilder("git", "status").redirectErrorStream(true).start(), UTF_8).exit()}.
     *
     * @throws AssertionError when it still runs then; it is ended by force first
     * @throws IOException when its output could not be read
     * @throws InterruptedException when this thread is interrupted meanwhile; the process is ended by force first
     */
    public static Ran ran(Process process, Charset charset) throws IOException, InterruptedException {
        CompletableFuture<byte[]> read = CompletableFuture.supplyAsync(() -> {
            try {
                return process.getInputStream().readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        boolean ended;
        try {
            ended = process.waitFor(millis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            process.destroyForcibly(); // no process outlives the test that started it
            throw e;
        }
        if (!ended) {
            process.destroyForcibly();
            throw new AssertionError("timed out waiting for the process " + process.info().command().orElse("") + " to end");
        }
        try {
            return new Ran(process.exitValue(), new String(get(read), charset));
        } catch (ExecutionException e) {
            throw e.getCause() instanceof UncheckedIOException unread ? unread.getCause() : new IOException(e.getCause());
        }
    }

    /**
     * Keeps the calling thread here until {@code release} is counted down or the thread is interrupted, with
     * no limit: for the work a test runs on purpose to keep a thread busy (Neovim's input thread, as a slow
     * plug-in would). A limit would let the thread go on in the middle of a slow run, and the test would then
     * check a thread that is no longer busy. The test counts {@code release} down in a {@code finally}, or
     * closing what owns the thread interrupts it. Example: {@code session.runAsync("a long piece of work",
     * () -> TestWait.hold(busy))}. The one shared wait without a limit; the few others say why on their line
     * ({@code BoundedWaitsTest}).
     */
    public static void hold(CountDownLatch release) {
        try {
            release.await(); // waits: no limit, see above
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Parses the property's text. Unset means the default: Maven passes an undefined
     * {@code ${test.wait.seconds}} on as that literal text, as "null" or as nothing, depending on the
     * plug-in (as for {@code nvim.path} in {@code TestNeovim}).
     *
     * @throws IllegalArgumentException for text that is not a positive whole number, so a typo such
     *         as {@code -Dtest.wait.seconds=30s} stops the run instead of silently using 15
     */
    static long seconds(String text) {
        if (text == null || text.isBlank() || text.equals("null") || text.startsWith("${")) {
            return DEFAULT_SECONDS;
        }
        try {
            long seconds = Long.parseLong(text.trim());
            if (seconds > 0) {
                return seconds;
            }
        } catch (NumberFormatException e) {
            // reported below with the property's name
        }
        throw new IllegalArgumentException(PROPERTY + " must be a positive number of seconds, not '" + text + "'");
    }
}
