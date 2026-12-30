// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/**
 * How {@link TestWait} reads {@code -Dtest.wait.seconds} (unset means 15, a typo stops the run), and
 * how {@link TestWait#until} and the other waits end. (Their time-outs are not run here: each would take the
 * whole limit.)
 */
class TestWaitTest {

    @Test
    void unsetMeansTheDefault() {
        assertEquals(TestWait.DEFAULT_SECONDS, TestWait.seconds(null));
        assertEquals(TestWait.DEFAULT_SECONDS, TestWait.seconds(""));
        assertEquals(TestWait.DEFAULT_SECONDS, TestWait.seconds("null"), "how some Maven plug-ins pass an unset property");
        assertEquals(TestWait.DEFAULT_SECONDS, TestWait.seconds("${test.wait.seconds}"), "an undefined ${...} passed on as text");
    }

    @Test
    void aNumberIsSeconds() {
        assertEquals(60, TestWait.seconds("60"));
        assertEquals(5, TestWait.seconds(" 5 "));
    }

    @Test
    void anythingElseIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> TestWait.seconds("30s"));
        assertThrows(IllegalArgumentException.class, () -> TestWait.seconds("0"));
        assertThrows(IllegalArgumentException.class, () -> TestWait.seconds("-1"));
    }

    @Test
    void untilReturnsOnceTheConditionHoldsAndAnExceptionMeansNotYet() throws Exception {
        AtomicInteger checks = new AtomicInteger();
        TestWait.until("the third check", () -> {
            if (checks.incrementAndGet() < 3) {
                throw new IllegalStateException("not answered yet");
            }
            return true;
        }, () -> "checked " + checks);
        assertEquals(3, checks.get());
    }

    @Test
    void untilSaysWhatItWaitedForAndWhatItSaw() {
        AssertionError e = assertThrows(AssertionError.class,
                () -> TestWait.until("a moved file", () -> false, () -> "on disk: a.txt", 0));
        assertEquals("timed out waiting for a moved file; on disk: a.txt", e.getMessage());
    }

    @Test
    void untilNamesTheLastExceptionOfAConditionThatKeptThrowing() {
        AssertionError e = assertThrows(AssertionError.class, () -> TestWait.until("an answer", () -> {
            throw new IllegalStateException("Neovim is gone");
        }, () -> "no answer", 0));
        assertEquals("timed out waiting for an answer; no answer; its last check threw"
                + " java.lang.IllegalStateException: Neovim is gone", e.getMessage());
    }

    @Test
    void theWaitsForALatchAThreadAndAFutureEndWithThem() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Thread thread = new Thread(done::countDown, "counts down");
        thread.start();
        TestWait.await(done, "the count down");
        TestWait.join(thread);
        assertFalse(thread.isAlive());
        assertEquals("answer", TestWait.get(CompletableFuture.supplyAsync(() -> "answer")));
        ExecutionException failed = assertThrows(ExecutionException.class,
                () -> TestWait.get(CompletableFuture.failedFuture(new IllegalStateException("no answer"))));
        assertEquals("no answer", failed.getCause().getMessage());
    }

    @Test
    void ranGivesWhatTheProcessPrintedAndItsExitCode() throws Exception {
        String java = ProcessHandle.current().info().command().orElseThrow();
        TestWait.Ran ran = TestWait.ran(new ProcessBuilder(java, "-version").redirectErrorStream(true).start(),
                StandardCharsets.UTF_8);
        assertEquals(0, ran.exit(), ran.output());
        assertTrue(ran.output().contains("version"), ran.output());
    }

    @Test
    void holdKeepsTheThreadUntilReleasedOrInterrupted() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread held = new Thread(() -> TestWait.hold(release), "held");
        Thread interruptedOne = new Thread(() -> {
            TestWait.hold(new CountDownLatch(1));
            interrupted.set(Thread.currentThread().isInterrupted());
        }, "interrupted");
        held.start();
        interruptedOne.start();
        TestWait.until("both held", () -> held.getState() == Thread.State.WAITING
                && interruptedOne.getState() == Thread.State.WAITING, () -> held.getState() + ", " + interruptedOne.getState());
        release.countDown();
        interruptedOne.interrupt();
        TestWait.join(held);
        TestWait.join(interruptedOne);
        assertTrue(interrupted.get(), "the interrupt is kept for the code after the hold");
    }
}
