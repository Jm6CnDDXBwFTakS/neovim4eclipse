// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.rpc.RpcChannel;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.ExpectedLog;
import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;

/**
 * Closing a connection to a process that never reads its input, as a hung Neovim does, while
 * another thread is stuck writing a large request into the full pipe. Closing must neither wait
 * for that writer's lock nor flush into the pipe before the process is gone ({@link BoundedSend}).
 *
 * <p>The process is a second JVM that only sleeps ({@link Sleeper}): portable, and certain never
 * to read. No Neovim is needed.
 */
class NeovimConnectionCloseTest {

    /** The child process: sleeps and never reads its stdin. */
    public static final class Sleeper {
        public static void main(String[] args) throws InterruptedException {
            Thread.sleep(TimeUnit.MINUTES.toMillis(5)); // waits: a Neovim that hangs, in a process of its own
        }
    }

    /**
     * The child process: closes its output, as a Neovim that exits by itself closes its channel
     * before its last steps (removing its swap files), then takes a moment and exits with its own
     * code.
     */
    public static final class LateExit {
        public static final int CODE = 7;

        public static void main(String[] args) throws InterruptedException {
            System.out.close();
            Thread.sleep(200); // waits: its last steps, in a process of its own (the test is timeoutReliant)
            System.exit(CODE);
        }
    }

    /** The child process: closes its output, as {@code :detach} closes Eclipse's channel, and runs on. */
    public static final class RunsOn {
        public static void main(String[] args) throws InterruptedException {
            System.out.close();
            Thread.sleep(TimeUnit.MINUTES.toMillis(5)); // waits: a Neovim that runs on, in a process of its own
        }
    }

    private Process process;

    @AfterEach
    void endTheProcess() {
        if (process != null) {
            process.destroyForcibly();
        }
    }

    private static String javaProgram() {
        return ProcessHandle.current().info().command().orElse("java");
    }

    @Test
    void closingWhileAWriteIsStuckInTheFullPipeReturnsAndEndsTheProcess() throws Exception {
        process = new ProcessBuilder(javaProgram(), "-cp", System.getProperty("java.class.path"),
                Sleeper.class.getName()).start();
        NeovimConnection connection = NeovimConnection.over(process, "sleeper");

        // Far more than a pipe holds (64 KiB on Linux): the write blocks, holding the write lock.
        CompletableFuture<Object> stuck = BoundedSend.start("test-stuck-writer",
                () -> connection.api().execLua("return 0", List.of("x".repeat(8 * 1024 * 1024))));
        Thread writer = waitForWriterInRpcWrite();

        try (ExpectedLog log = ExpectedLog.of(NeovimConnection.class)) {
            assertTimeoutPreemptively(TestWait.duration(), () -> {
                connection.requestQuit(); // cannot write :qa!: gives up after its bound
                connection.close(); // ends the process first, which breaks the pipe
            });
            log.assertLogged(Level.WARNING, "Could not send :qa! within");
        }

        assertFalse(process.isAlive());
        // The stuck write failed once the pipe broke, and its thread ended.
        ExecutionException failed = assertThrows(ExecutionException.class,
                () -> stuck.get(TestWait.millis(), TimeUnit.MILLISECONDS));
        assertInstanceOf(RuntimeException.class, failed.getCause());
        writer.join(TestWait.millis());
        assertFalse(writer.isAlive(), "the writer ended");
    }

    /**
     * A shutdown that finds the channel already closed (Eclipse's Restart after a {@code :restart}
     * past the {@code :} line, whose notice comes as Neovim exits) waits for the process as after
     * {@code :qa!}, rather than ending it mid-exit. Tagged: the child must exit within
     * {@code QUIT_TIMEOUT_MS}, which a very loaded machine may miss.
     */
    @Test
    @Tag("timeoutReliant")
    void aShutdownAfterTheChannelClosedLetsTheProcessFinishItsExit() throws Exception {
        process = new ProcessBuilder(javaProgram(), "-cp", System.getProperty("java.class.path"),
                LateExit.class.getName()).start();
        try (ExpectedLog log = ExpectedLog.of(RpcChannel.class)) { // the end comes before Eclipse closes
            NeovimConnection connection = NeovimConnection.over(process, "late exit");
            TestWait.until("the channel to close", () -> !connection.isAlive(), () -> "still open");

            connection.requestQuit();
            connection.close();
            log.assertLogged(Level.WARNING, "Neovim exited unexpectedly");
        }

        assertEquals(LateExit.CODE, process.exitValue(), "the process exited by itself, not ended by close()");
    }

    /**
     * A process that closed its output and runs on ({@code :detach} past the {@code :} line) is
     * ended, and {@code onRanOn}'s handler (the session's restart) runs once.
     */
    @Test
    void aProcessThatRanOnIsEndedAndItsHandlerRunsOnce() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        try (ExpectedLog channelLog = ExpectedLog.of(RpcChannel.class); // "Neovim exited unexpectedly"
                ExpectedLog log = ExpectedLog.of(NeovimConnection.class)) {
            Set<Thread> before = readers();
            process = start(RunsOn.class);
            NeovimConnection connection = NeovimConnection.over(process, "runs on");
            connection.onRanOn(runs::incrementAndGet); // read only after the wait for an exit
            endOfReader(before);
            assertFalse(process.isAlive(), "the process was ended");
            assertEquals(1, runs.get(), "the handler ran once");
            log.assertLogged(Level.WARNING, "ran on");
        }
    }

    /**
     * A process that ended (a crash, a kill) runs {@code onRanOn}'s handler too, once: the editor in
     * front would otherwise stay on it. Whether a new Neovim follows is {@code Activator.restartAfter}'s
     * decision, which starts none after one that took no input, so that one that keeps crashing
     * is not started again and again.
     */
    @Test
    void aProcessThatEndedRunsTheHandlerOnce() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        try (ExpectedLog channelLog = ExpectedLog.of(RpcChannel.class)) { // "Neovim exited unexpectedly"
            Set<Thread> before = readers();
            process = start(Sleeper.class);
            NeovimConnection connection = NeovimConnection.over(process, "killed");
            connection.onRanOn(runs::incrementAndGet);
            process.destroyForcibly(); // as a crash: the output ends because the process did
            endOfReader(before);
            assertEquals(1, runs.get(), "the handler ran once");
        }
    }

    private static Process start(Class<?> main) throws Exception {
        return new ProcessBuilder(javaProgram(), "-cp", System.getProperty("java.class.path"), main.getName())
                .start();
    }

    /** The channels' reader threads alive now. */
    private static Set<Thread> readers() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(t -> t.getName().equals("neovim4eclipse-rpc")).collect(Collectors.toSet());
    }

    /**
     * Waits until the reader thread started since {@code before} has ended, with everything it runs at the end.
     * {@code NeovimConnection.over} has started it, so one that is not there any more has ended already: on one
     * processor core it may get its turn before this thread looks for it.
     */
    private static void endOfReader(Set<Thread> before) throws Exception {
        Set<Thread> ours = readers();
        ours.removeAll(before);
        if (ours.isEmpty()) {
            return;
        }
        assertEquals(1, ours.size(), "this test's reader thread");
        Thread reader = ours.iterator().next();
        reader.join(TestWait.millis());
        assertFalse(reader.isAlive(), "the reader ended");
    }

    /** The stuck writer's thread, once it is inside the channel's write (where it then stays). */
    private static Thread waitForWriterInRpcWrite() throws Exception {
        Thread[] writer = { null };
        TestWait.until("the writer to reach RpcChannel.write", () -> {
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.getName().equals("test-stuck-writer") && Arrays.stream(t.getStackTrace())
                        .anyMatch(f -> f.getClassName().endsWith("RpcChannel") && f.getMethodName().equals("write"))) {
                    writer[0] = t;
                    return true;
                }
            }
            return false;
        }, () -> "it never did");
        return writer[0];
    }
}
