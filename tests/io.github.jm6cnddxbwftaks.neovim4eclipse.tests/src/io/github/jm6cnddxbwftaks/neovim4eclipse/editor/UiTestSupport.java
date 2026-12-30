// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.ErrorDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.NeovimSession;

/**
 * Helpers for tests that run on the SWT UI thread inside a workbench.
 *
 * <p>A UI test cannot simply sleep: the events it is waiting for (Neovim's answers, applied with
 * {@code Display.asyncExec}) are only processed while the UI thread runs the event loop. So waiting
 * means spinning {@link Display#readAndDispatch()} until a condition holds.
 */
final class UiTestSupport {

    private UiTestSupport() {
    }

    /** How often {@link #watchForErrorDialogs} looks for an error dialog. */
    private static final int ERROR_DIALOG_CHECK_MS = 200;

    /** Whether {@link #watchForErrorDialogs} is on. UI thread only, as are the fields below. */
    private static boolean watchingErrorDialogs;

    /**
     * Which watch is the current one: each start counts up, and a timer of an earlier watch stops
     * at its next run. A flag alone would not do: a test that starts within 200 ms of the last one's
     * end turns it on again before the old timer runs, and both timers would then go on.
     */
    private static int errorDialogWatch;

    /** How many {@code closeModalDialogsWhile} watches are on: they close every modal dialog themselves. */
    private static int dialogWatches;

    /** The error dialog the watch closed and no wait has reported yet: "title: text", or {@code null}. */
    private static String closedErrorDialog;

    /**
     * Closes an error dialog that opens during a test and makes the test's next wait fail with its
     * title and text. Without this, such a dialog stalls the whole run: a dialog runs its own event
     * loop, so the test waits inside it and never times out. Example: when a background job of
     * Eclipse throws a {@code StackOverflowError} (seen in the Java tests on one core: JDT's
     * {@code CoreASTProvider.getAST} recursing), Eclipse asks "Internal Error ... Do you want to exit
     * the workbench?", and the run hung until someone answered.
     *
     * <p>A timer ({@code Display.timerExec}) does the looking, because timers also run inside a
     * dialog's event loop. Closing the dialog is its Cancel, so the workbench is never exited (Yes
     * would exit it). Error dialogs only: Eclipse's internal-error question, {@link ErrorDialog}, and
     * a {@link MessageDialog} with the error icon. A dialog a test opens on purpose is left alone, and
     * {@code closeModalDialogsWhile} closes every dialog itself while it watches.
     */
    static void watchForErrorDialogs() {
        if (watchingErrorDialogs) {
            return;
        }
        watchingErrorDialogs = true;
        int watch = ++errorDialogWatch;
        Display display = Display.getCurrent();
        display.timerExec(ERROR_DIALOG_CHECK_MS, new Runnable() {
            @Override
            public void run() {
                if (!watchingErrorDialogs || watch != errorDialogWatch || display.isDisposed()) {
                    return;
                }
                if (dialogWatches == 0) {
                    for (Shell shell : display.getShells()) {
                        if (!shell.isDisposed() && shell.isVisible() && isErrorDialog(shell)) {
                            String seen = "'" + shell.getText() + "': " + textsOf(shell);
                            closedErrorDialog = closedErrorDialog == null ? seen : closedErrorDialog + "; then " + seen;
                            shell.close();
                        }
                    }
                }
                display.timerExec(ERROR_DIALOG_CHECK_MS, this);
            }
        });
    }

    /** Stops {@link #watchForErrorDialogs}, and returns what it closed and no wait reported, or {@code null}. */
    static String stopWatchingForErrorDialogs() {
        watchingErrorDialogs = false;
        return takeClosedErrorDialog();
    }

    /**
     * A watch that handles every modal dialog itself has started ({@code closeModalDialogsWhile},
     * {@code OilEndToEndTest}'s answers): the error-dialog watch keeps out of its way until
     * {@code ended} runs.
     */
    static Runnable dialogWatchStarted() {
        dialogWatches++;
        return () -> dialogWatches--;
    }

    /** What {@link #watchForErrorDialogs} closed since the last check, or {@code null}; clears it. */
    static String takeClosedErrorDialog() {
        String closed = closedErrorDialog;
        closedErrorDialog = null;
        return closed;
    }

    /** Fails the test if {@link #watchForErrorDialogs} closed an error dialog since the last check. */
    static void failOnErrorDialog() {
        String closed = takeClosedErrorDialog();
        if (closed != null) {
            fail("An error dialog opened and was closed (not answered): " + closed
                    + ". See the test Eclipse's .metadata/.log for the error.");
        }
    }

    /**
     * Whether {@code shell} is modal (a dialog that blocks its parent or the application while
     * open: any of SWT's three modal styles). Example: JFace's {@code MessageDialog} and
     * {@code SaveAsDialog}, never the workbench window.
     */
    static boolean isModal(Shell shell) {
        return (shell.getStyle() & (SWT.APPLICATION_MODAL | SWT.PRIMARY_MODAL | SWT.SYSTEM_MODAL)) != 0;
    }

    private static boolean isErrorDialog(Shell shell) {
        if (!isModal(shell)) {
            return false;
        }
        Object window = shell.getData();
        if (window instanceof ErrorDialog) {
            return true;
        }
        // The IDE's InternalErrorDialog is internal (org.eclipse.ui.internal.ide.dialogs): known by name.
        for (Class<?> type = window == null ? null : window.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().endsWith(".InternalErrorDialog")) {
                return true;
            }
        }
        return window instanceof MessageDialog dialog && dialog.getImage() != null
                && dialog.getImage() == shell.getDisplay().getSystemImage(SWT.ICON_ERROR);
    }

    /** The texts of {@code parent}'s labels, for a failure message. */
    static String textsOf(Composite parent) {
        StringBuilder texts = new StringBuilder();
        for (Control child : parent.getChildren()) {
            String text = child instanceof Label label ? label.getText()
                    : child instanceof Link link ? link.getText() : null;
            if (text != null && !text.isBlank()) {
                texts.append(texts.isEmpty() ? "" : " ").append(text.replace('\n', ' ').strip());
            }
            if (child instanceof Composite composite) {
                String inner = textsOf(composite);
                if (!inner.isEmpty()) {
                    texts.append(texts.isEmpty() ? "" : " ").append(inner);
                }
            }
        }
        return texts.toString();
    }

    /** Runs the event loop until {@code condition} holds; fails after {@code timeoutMs}. */
    static void waitUntil(String what, long timeoutMs, BooleanSupplier condition) {
        waitUntil(what, timeoutMs, condition, () -> "");
    }

    /**
     * As {@link #waitUntil(String, long, BooleanSupplier)}, adding {@code actual} to the failure
     * message. A timeout also writes what the screen and the threads looked like
     * ({@link FailureEvidence}), and the message says where.
     */
    static void waitUntil(String what, long timeoutMs, BooleanSupplier condition,
            java.util.function.Supplier<String> actual) {
        if (!waitUntilOrGiveUp(timeoutMs, condition)) {
            fail("Timed out after " + timeoutMs + " ms waiting for: " + what + actual.get() + FailureEvidence.record(what));
        }
    }

    /**
     * As {@link #waitUntil(String, long, BooleanSupplier)}, but returns {@code false} after
     * {@code timeoutMs} instead of failing: for a step that goes on when the wait is not met (the
     * Java tests' wait for Eclipse's background jobs as cleanup; {@link RealInput}'s probe and its
     * wait for the pointer, which decide from the outcome). An error dialog still fails the test.
     */
    static boolean waitUntilOrGiveUp(long timeoutMs, BooleanSupplier condition) {
        Display display = Display.getCurrent();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean()) {
            failOnErrorDialog();
            if (System.currentTimeMillis() > deadline) {
                return false;
            }
            if (!display.readAndDispatch()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail("interrupted");
                }
            }
        }
        return true;
    }

    /** How many empty event-loop turns in a row count as "the UI thread has nothing left to do". */
    private static final int QUIET_TURNS = 3;

    /**
     * How many trips in a row must find nothing for {@link #settle} to end. Two: work Neovim
     * scheduled while answering the first ({@code vim.schedule}) comes before the second's answer.
     */
    private static final int SETTLE_QUIET_TRIPS = 2;

    /** Empty event-loop turns in a row that end one of {@link #settle}'s trips; nothing sleeps. */
    private static final int SETTLE_QUIET_TURNS = 2;

    /**
     * Waits until everything queued on the session before this call is done and the UI thread has
     * applied what it produced. Use it instead of a fixed {@link #spin} after keys or a document push.
     *
     * <p>How it knows: it makes trips until {@value #SETTLE_QUIET_TRIPS} in a row ran nothing on the
     * UI thread. One trip is:
     * <ol>
     *   <li>A no-op queued on the session's input thread. That thread runs one task at a time in
     *       order, and a key's task returns only after Neovim answered the requests that follow the
     *       key ({@code nvim_get_mode}, and the state read when Neovim is not waiting for more). So
     *       when the no-op runs, Neovim has handled every earlier key.</li>
     *   <li>One request to Neovim that changes nothing, whose answer comes after everything Neovim
     *       sent before it (buffer lines, mode).</li>
     *   <li>The event loop until it has been empty for {@value #SETTLE_QUIET_TURNS} turns in a row:
     *       those notifications reach the editor with {@code Display.asyncExec}.</li>
     * </ol>
     *
     * <p>Why more than one trip: work on the UI thread can queue more for the input thread. Example:
     * Eclipse activates a file's editor and posts the attach; the attach runs in this event loop and
     * queues the document's first push. Only a further trip waits for that push. Answers replace a
     * fixed sleep, so a fast machine does not wait and a slow one is not cut short.
     *
     * <p>Example: {@code type(widget, "ggVj"); settle(session);} then the selection is on the widget.
     * Safe while Neovim waits for more keys (after {@code g}): the no-op sends nothing to Neovim, and
     * Neovim answers {@code nvim_get_mode} without taking it as input.
     */
    static void settle(NeovimSession session, long timeoutMs) {
        Display display = Display.getCurrent();
        long deadline = System.currentTimeMillis() + timeoutMs;
        for (int quietTrips = 0; quietTrips < SETTLE_QUIET_TRIPS;) {
            // The queue's own barrier: queued work is held while Neovim waits for a key.
            boolean ran = pumpUntilDone("the session to finish the work queued before",
                    io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.queuedWorkDone(session), timeoutMs);
            ran |= pumpUntilDone("Neovim's answer",
                    io.github.jm6cnddxbwftaks.neovim4eclipse.core.SessionProbe.roundTrip(session), timeoutMs);
            for (int empty = 0; empty < SETTLE_QUIET_TURNS;) {
                failOnErrorDialog();
                if (System.currentTimeMillis() > deadline) {
                    fail("Timed out after " + timeoutMs + " ms waiting for the UI thread to become idle");
                }
                if (display.readAndDispatch()) {
                    ran = true;
                    empty = 0;
                } else {
                    empty++;
                }
            }
            quietTrips = ran ? 0 : quietTrips + 1;
        }
    }

    /**
     * Runs the event loop until {@code future} is done. It waits on the future itself between events
     * instead of sleeping, so it returns within a millisecond of the answer. A future that failed
     * counts as done: a closed session answers nothing more, and waiting on would only time out.
     * Example: {@code pumpUntilDone("Neovim's answer", SessionProbe.roundTrip(session), TIMEOUT_MS)}.
     *
     * @return whether the event loop ran anything meanwhile
     */
    private static boolean pumpUntilDone(String what, java.util.concurrent.Future<?> future, long timeoutMs) {
        Display display = Display.getCurrent();
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean ran = false;
        while (!future.isDone()) {
            failOnErrorDialog();
            if (System.currentTimeMillis() > deadline) {
                fail("Timed out after " + timeoutMs + " ms waiting for: " + what + FailureEvidence.record(what));
            }
            if (display.readAndDispatch()) {
                ran = true;
            } else {
                try {
                    future.get(1, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    // Not answered yet: the display gets another turn.
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail("interrupted");
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException e) {
                    return ran;
                }
            }
        }
        return ran;
    }

    /**
     * Runs the event loop until it has been empty for {@value #QUIET_TURNS} turns in a row: the work
     * queued for the UI thread ({@code Display.asyncExec}), and what that work queued in turn, has
     * run. Use it instead of a fixed {@link #spin} after a step on the UI thread that leaves work
     * queued but no outcome to wait for (a dialog opened without blocking). It waits as long as the
     * work takes, not a fixed time, so a slow machine does not cut it short.
     *
     * <p>What it cannot see: work that is not queued yet. Neovim's answers arrive on another thread
     * and are queued only once they come, so for Neovim use {@link #settle}; the X server's events
     * come when the server sends them, so for those wait for an outcome with {@link #waitUntil}.
     *
     * <p>Example: {@code dialog.open(); runUntilIdle(TIMEOUT_MS);} then what opening the dialog
     * queued has run.
     */
    static void runUntilIdle(long timeoutMs) {
        Display display = Display.getCurrent();
        long deadline = System.currentTimeMillis() + timeoutMs;
        int quiet = 0;
        while (quiet < QUIET_TURNS) {
            failOnErrorDialog();
            if (System.currentTimeMillis() > deadline) {
                fail("Timed out after " + timeoutMs + " ms waiting for the UI thread to become idle");
            }
            if (display.readAndDispatch()) {
                quiet = 0;
            } else {
                quiet++;
                try {
                    Thread.sleep(5); // let an RPC thread post work it has just received
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail("interrupted");
                }
            }
        }
    }

    /** How often {@link #requireKeyboardFocus} asks again while the focus has not arrived. */
    private static final long FOCUS_RETRY_MS = 250;

    /**
     * Makes {@code control}'s window the active one, gives {@code control} the keyboard focus, and
     * waits until SWT reports that it has it. Fails with "lost keyboard focus" and who has the focus
     * instead (see {@link #focusReport}) if it never arrives.
     *
     * <p>Why a test needs this: behavior that depends on focus (the Vim key context is active only
     * while the editor's text widget has focus; the {@code :} box closes when it loses focus) breaks
     * when the test window is not the active window. That happens on a real desktop while the
     * developer works in another window, and on {@code xvfb-run}, which has no window manager: when
     * a shell that had the X input focus closes (a dialog, a popup), nobody hands the focus back to
     * the workbench window. Then {@code Control.setFocus()} only remembers the control for when its
     * shell is activated again, and {@code isFocusControl()} stays {@code false}, because SWT counts
     * the focus only inside the active shell.
     *
     * <p>{@code Shell.forceActive()} asks for the activation even against the window manager's
     * focus-stealing rules (on X11 without a window manager it sets the input focus directly). The
     * request is asynchronous, so it is repeated every {@value #FOCUS_RETRY_MS} ms until it arrives.
     *
     * <p>Example: {@code requireKeyboardFocus(widget, TIMEOUT_MS);} before a step whose result
     * depends on the editor having focus.
     */
    static void requireKeyboardFocus(Control control, long timeoutMs) {
        focus(control, timeoutMs, true);
    }

    /**
     * Like {@link #requireKeyboardFocus}, but never takes the front from another program: while no
     * window of the test Eclipse is active (the developer works in another program), it only gives
     * {@code control} the focus inside its window, for when that window is active again, and
     * returns. For the gallery ({@code SearchGalleryTest}), whose pictures do not need the focus
     * (except the page editors', for which it takes the front once: {@code takeTheView}):
     * {@code Shell.forceActive()} would bring the test Eclipse to the front about once a second
     * while the developer works elsewhere (on macOS it activates the whole program).
     *
     * <p>Example: the developer clicks into a browser as the test Eclipse opens; the editor gets
     * the focus inside the workbench window, which stays behind the browser, and the test goes on.
     */
    static void focusWithoutTakingTheFront(Control control, long timeoutMs) {
        focus(control, timeoutMs, false);
    }

    private static void focus(Control control, long timeoutMs, boolean takeTheFront) {
        Display display = control.getDisplay();
        Shell shell = control.getShell();
        long deadline = System.currentTimeMillis() + timeoutMs;
        long nextRequest = 0;
        while (!control.isFocusControl()) {
            failOnErrorDialog();
            long now = System.currentTimeMillis();
            if (now > deadline) {
                fail("Timed out after " + timeoutMs + " ms: " + describe(control) + " lost keyboard focus and did not get it back; "
                        + focusReport(control));
            }
            if (now >= nextRequest) {
                if (!takeTheFront && display.getActiveShell() == null) {
                    control.forceFocus(); // inside its window only: no window is activated
                    return;
                }
                if (display.getActiveShell() != shell) {
                    shell.forceActive();
                }
                control.forceFocus();
                nextRequest = now + FOCUS_RETRY_MS;
            }
            if (!display.readAndDispatch()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    fail("interrupted");
                }
            }
        }
    }

    /**
     * Where the keyboard focus is, for a failure message. Example: {@code "active shell: none (the
     * test's window is 'Eclipse'); focus control: none"}, which means the test's window is not the
     * active window.
     */
    static String focusReport(Control expected) {
        Display display = Display.getCurrent(); // not expected.getDisplay(): it throws once expected is disposed
        Shell active = display.getActiveShell();
        Shell own = expected.isDisposed() ? null : expected.getShell();
        String shell = active == null ? "none" : active == own ? "the test's window" : "'" + active.getText() + "'";
        String ownTitle = own == null ? "disposed" : "'" + own.getText() + "'";
        return "active shell: " + shell + " (the test's window is " + ownTitle + "); focus control: "
                + describe(display.getFocusControl());
    }

    private static String describe(Control control) {
        return control == null ? "none" : control.isDisposed() ? "a disposed control" : control.getClass().getSimpleName();
    }

    /**
     * Runs the event loop for {@code millis}: a fixed wait, so only for the Marketplace pictures
     * ({@code ScreenshotCaptureTest}, {@code DemoRecordingTest}), where a paint must reach the X
     * server's screen before it is read and nothing reports that it has. A test waits for an outcome
     * ({@link #waitUntil}), for Neovim ({@link #settle}) or for the UI thread ({@link #runUntilIdle})
     * instead (AGENTS.md, "Rules the code depends on").
     */
    static void spin(long millis) {
        long end = System.currentTimeMillis() + millis;
        waitUntil("time to pass", millis + 5000, () -> System.currentTimeMillis() >= end);
    }

    /**
     * Sends one key press to the widget as if typed. {@code notifyListeners(SWT.KeyDown)} goes through
     * the widget's own key handling, verify-key listeners (the plug-in's KeyInterceptor) included.
     * Without a modifier, the workbench's key bindings take no part; for M1 keys see {@link #m1Key}.
     */
    static void type(StyledText widget, char character) {
        Event event = new Event();
        event.character = character;
        event.keyCode = Character.isLetter(character) ? Character.toLowerCase(character) : character;
        event.stateMask = Character.isUpperCase(character) ? SWT.SHIFT : 0;
        event.doit = true; // as for a real key press; a new Event defaults to false (key ignored)
        widget.notifyListeners(SWT.KeyDown, event);
    }

    /** Types each character of {@code keys}. */
    static void type(StyledText widget, String keys) {
        for (char c : keys.toCharArray()) {
            type(widget, c);
        }
    }

    /**
     * Sends M1 plus a letter key, such as M1+Z (Undo): Ctrl, or Command on macOS. Like
     * {@link #type(StyledText, char)}, without the operating system, so no permission is needed; the
     * workbench's key bindings still see it, because {@code notifyListeners} runs the display's
     * filters first, and Eclipse's key-binding dispatcher is one. The character is what the system
     * reports for the chord: the letter with Command, its control character with Ctrl (Ctrl+Z is 26).
     */
    static void m1Key(StyledText widget, char letter) {
        boolean mac = org.eclipse.jface.util.Util.isMac();
        Event event = new Event();
        event.keyCode = letter;
        event.character = mac ? letter : (char) (letter - 'a' + 1);
        event.stateMask = mac ? SWT.COMMAND : SWT.CTRL;
        event.doit = true;
        widget.notifyListeners(SWT.KeyDown, event);
    }

    /**
     * Sends Ctrl plus a letter key, Ctrl on macOS too (unlike {@link #m1Key}): the plug-in binds its
     * Vim Ctrl keys to Ctrl everywhere (M4 on macOS). As for {@link #m1Key}, the workbench's key
     * bindings see it; where none is active, the editor's key listener does.
     */
    static void ctrlKey(StyledText widget, char letter) {
        Event event = new Event();
        event.keyCode = letter;
        event.character = (char) (letter - 'a' + 1);
        event.stateMask = SWT.CTRL;
        event.doit = true;
        widget.notifyListeners(SWT.KeyDown, event);
    }

    /** Sends Escape. */
    static void escape(StyledText widget) {
        Event event = new Event();
        event.character = SWT.ESC;
        event.keyCode = SWT.ESC;
        event.doit = true;
        widget.notifyListeners(SWT.KeyDown, event);
    }

    /**
     * Presses the button labeled {@code label} in each modal dialog that opens over {@code owner} (the
     * same question may come twice), from inside that dialog's own event loop (a timer keeps running
     * there), and sets {@code pressed}. After the test's wait ({@code TestWait}) it closes any such dialog
     * without that button, so that the command that opened it returns. The returned runnable stops the
     * looking: call it in a {@code finally}.
     */
    static Runnable pressInDialogs(Shell owner, String label, boolean[] pressed) {
        Display display = owner.getDisplay();
        long deadline = System.currentTimeMillis() + EndToEndTestBase.TIMEOUT_MS;
        boolean[] stopped = { false };
        Runnable look = new Runnable() {
            @Override
            public void run() {
                if (stopped[0]) {
                    return;
                }
                for (Shell shell : display.getShells()) {
                    if (shell != owner && shell.isVisible() && isModal(shell)) {
                        Button button = buttonLabeled(shell, label);
                        if (button != null) {
                            pressed[0] = true;
                            button.notifyListeners(SWT.Selection, new Event());
                        } else if (System.currentTimeMillis() > deadline) {
                            shell.close();
                        }
                    }
                }
                display.timerExec(50, this);
            }
        };
        display.timerExec(50, look);
        return () -> stopped[0] = true;
    }

    private static Button buttonLabeled(Composite parent, String label) {
        for (Control child : parent.getChildren()) {
            if (child instanceof Button b && label.equals(b.getText())) {
                return b;
            }
            if (child instanceof Composite c) {
                Button found = buttonLabeled(c, label);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * A job that holds the workspace as a build does ({@code buildRule()}: the root), from
     * {@code holding} until {@code release}.
     */
    static Job holdTheWorkspace(CountDownLatch holding, CountDownLatch release) {
        return holdTheWorkspace(holding, release, () -> { });
    }

    /**
     * How many threads wait for the workspace now in {@code WorkspaceRefresh}: inside {@code IJobManager.beginRule},
     * with a frame of that class on their stack. Read from the threads, since Eclipse tells nobody who waits for a
     * rule. Two when a mapping's second command waits in the event loop of the first one's wait.
     */
    static long waitersForTheWorkspace() {
        return Thread.getAllStackTraces().values().stream().filter(frames ->
                Stream.of(frames).anyMatch(frame -> frame.getMethodName().equals("beginRule"))
                        && Stream.of(frames).anyMatch(UiTestSupport::inWorkspaceRefresh))
                .count();
    }

    private static boolean inWorkspaceRefresh(StackTraceElement frame) {
        return frame.getClassName().startsWith(WorkspaceRefresh.class.getName());
    }

    /**
     * Whether the UI thread goes on while the plug-in waits for the workspace: called from a timer on the UI thread,
     * whether the timer runs in the event loop of {@code WorkspaceRefresh}'s wait (a frame of it below) and outside
     * {@code IJobManager.beginRule}. A wait for a rule on the UI thread itself ({@code runInUI}) still lets a few
     * events through, about four a second, a timer's among them, so that the timer ran is not enough. And the wait
     * seen by {@link #waitersForTheWorkspace} may be another thread's (a lookup's {@code WorkspaceRefresh.now}): the
     * frame shows that the command under test is the one waiting.
     */
    static boolean theUiGoesOnDuringTheWait() {
        StackTraceElement[] frames = Thread.currentThread().getStackTrace();
        return Stream.of(frames).anyMatch(UiTestSupport::inWorkspaceRefresh)
                && Stream.of(frames).noneMatch(frame -> frame.getMethodName().equals("beginRule"));
    }

    /** Runs the event loop until the job of {@link #holdTheWorkspace} holds it ({@code holding} counted down). */
    static void waitForTheHold(CountDownLatch holding) {
        waitUntil("the job to hold the workspace", EndToEndTestBase.TIMEOUT_MS, () -> holding.getCount() == 0);
    }

    /** {@link #releaseOnceWaitedFor(Job, CountDownLatch, int, Runnable)} once one command waits. */
    static Release releaseOnceWaitedFor(Job build, CountDownLatch release, Runnable meanwhile) {
        return releaseOnceWaitedFor(build, release, 1, meanwhile);
    }

    /**
     * What {@link #releaseOnceWaitedFor} saw, read on the UI thread after the build: whether the commands waited, the
     * most threads it saw waiting at once, and what {@code meanwhile} threw. A test asks {@link #check} before its own
     * checks: the "UI went on" one, say, would fail next, and name the wrong cause.
     */
    static final class Release {
        private final int waiters;
        private boolean waited;
        private long most;
        private Throwable failure;

        private Release(int waiters) {
            this.waiters = waiters;
        }

        /**
         * Fails when {@code meanwhile} did, with its message and with it as the cause, or when the commands did not
         * all wait: "only 1 of 2 commands waited for the build" (which then ended by its own limit).
         */
        void check() {
            if (failure != null) {
                fail("during the wait for the build: " + failure.getMessage(), failure);
            }
            if (!waited) {
                fail("only " + most + " of " + waiters + " commands waited for the build");
            }
        }
    }

    /**
     * Ends {@code build}'s hold ({@code release}) once {@code waiters} threads of the plug-in wait for the workspace
     * ({@link #waitersForTheWorkspace}), right after {@code meanwhile}, which runs then, during the wait. Decided by
     * what the threads show, not by a time: a timer on the UI thread looks every 10 ms, since the wait runs an
     * event loop of its own, inside the command, where the test's own code does not run (a timer does). It stops
     * looking when the job has ended. Example: 2 for a mapping of two commands that both wait, so that the second
     * surely waits inside the first one's wait, as the test means it to.
     *
     * <p>When {@code meanwhile} throws, the hold ends too, and {@link Release#check} reports it. Thrown on from here
     * it would end in the command's event loop and not reach the test, which would only see that the build went on to
     * its limit.
     */
    static Release releaseOnceWaitedFor(Job build, CountDownLatch release, int waiters, Runnable meanwhile) {
        Display display = Display.getCurrent();
        Release seen = new Release(waiters);
        display.timerExec(10, new Runnable() {
            @Override
            public void run() {
                long now = waitersForTheWorkspace();
                seen.most = Math.max(seen.most, now);
                if (now >= waiters) {
                    seen.waited = true;
                    try {
                        meanwhile.run();
                    } catch (RuntimeException | Error e) { // an Error too: a failed assertion is one
                        seen.failure = e;
                    } finally {
                        release.countDown();
                    }
                } else if (build.getState() != Job.NONE) {
                    display.timerExec(10, this);
                }
            }
        });
        return seen;
    }

    /**
     * Ends the hold of {@link #holdTheWorkspace} and runs the event loop until its job has ended, at most
     * {@link EndToEndTestBase#TIMEOUT_MS}, for a test's {@code finally}. A job that does not end is no
     * failure here, nor is an error dialog (unlike in {@link #waitUntilOrGiveUp}), so that a test's own failure is the
     * one reported; the job's own wait ends by its time limit anyway.
     */
    static void endTheHold(Job build, CountDownLatch release) {
        release.countDown();
        Display display = Display.getCurrent();
        long deadline = System.currentTimeMillis() + EndToEndTestBase.TIMEOUT_MS;
        while (build.getState() != Job.NONE && System.currentTimeMillis() < deadline) {
            if (!display.readAndDispatch()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** What a job does to files, as a {@code git pull} does. */
    @FunctionalInterface
    interface FileChange {
        void make() throws Exception;
    }

    /** The same, and {@code last} is done in the job before it ends; a failure of it is the job's. */
    static Job holdTheWorkspace(CountDownLatch holding, CountDownLatch release, FileChange last) {
        Job build = Job.create("test: hold the workspace as a build does", monitor -> {
            holding.countDown();
            try {
                release.await(EndToEndTestBase.TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                last.make();
            } catch (Exception e) {
                return Status.error("the change at the end of the job", e);
            }
            return Status.OK_STATUS;
        });
        build.setRule(ResourcesPlugin.getWorkspace().getRoot());
        return build;
    }
}
