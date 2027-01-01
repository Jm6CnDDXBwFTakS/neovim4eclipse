// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.CursorPos;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.DocumentBuffer;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.LateAnswerException;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.Indentation;

/**
 * Makes Neovim show an editor's document: when the editor attaches, and when Neovim mode is switched
 * back on (Eclipse may have changed the text meanwhile). The steps, in this order:
 *
 * <ol>
 *   <li>Ignore Neovim's cursor reports (on the UI thread, now; "The caret stays put meanwhile").</li>
 *   <li>On the session's input thread, after every key already queued, and, while Neovim waits for
 *       the rest of a command, after the key that finishes it ({@code NeovimSession.runAttachSetup}):
 *     <ol>
 *       <li>attach the document's own buffer and window, and enter them, unless a plug-in's float
 *           the editor draws keeps the keyboard as Neovim's start ends: every step below names
 *           that buffer or window, and none uses the current one. If this fails, stop: there is no
 *           buffer of the document to push into;</li>
 *       <li>set the tab width and indent options (a failure is only logged: Neovim then indents
 *           with its defaults);</li>
 *       <li>size Neovim's screen for the editor, measured on the document's window ({@link Neovim#fitScreen}),
 *           so that placing the cursor below scrolls Neovim's window for the editor's rows (a
 *           failure is only logged);</li>
 *       <li>push the document, unless neither it nor the buffer changed since the editor was
 *           detached (its modification stamp, {@code DocumentBuffer.isInSyncAt}): an editor
 *           switch then reads neither the whole document nor the whole buffer;</li>
 *       <li>apply Neovim's changes to the document from now on, if they were not before ("Neovim's
 *           changes meanwhile");</li>
 *       <li>put Neovim's cursor where the caret is, or, when Neovim itself jumped into this file
 *           ({@code Ctrl-O}, a mark like {@code 'A}), move the caret to Neovim's cursor instead.
 *           A file opened again, whose buffer was kept from its closed editor, puts Neovim's cursor
 *           where it was left ({@code '"}, as Vim's {@code :e} does) and the caret follows it
 *           (docs/design/BUFFER_NUMBERS.md).</li>
 *     </ol></li>
 * </ol>
 *
 * <p><b>Neovim's changes meanwhile.</b> An editor just attached applies none until the push wrote the
 * document's lines: Neovim's buffer may be empty or behind, and a change of it says nothing about the
 * document's lines. Those made after the write are applied, so that a plug-in's answer to the new text
 * is not lost ({@link BufferSynchronizer}, "A push and Neovim's changes around it"). An editor that
 * followed Neovim already goes on doing so: Neovim mode was off and on again, and the synchronizer has
 * recorded what Eclipse changed meanwhile. The push may be long in coming, since it is held while Neovim
 * waits for a key. Example: a macro {@code jddf} waits for the character of {@code f}; the user, taking
 * the editor for stuck, switches Neovim mode off and on and types it. The macro's {@code dd} comes before
 * the push, which would put the line back if the document had not got the change. One exception: a
 * plug-in wiped the buffer meanwhile, and showing it makes a new, empty one. What Neovim changes there
 * before the push is not applied, as for an editor just attached ({@code DocumentBuffer.isLoaded}).
 *
 * <p><b>The caret stays put meanwhile.</b> When the caret is to be kept, Neovim's cursor reports
 * are ignored from the start until Neovim's cursor is placed ({@link Caret}). A buffer Neovim has
 * just made has its cursor on line 1, and switching to it reports that line before step 6 moves
 * the cursor to the caret. Followed, the report sent the caret to line 1 and step 6 back, and
 * Eclipse, scrolling as little as it can to show the caret again, left the caret's line at the
 * bottom of the editor. Example: a restart of Neovim with the caret on line 150 of 300, lines 140
 * to 160 on screen; afterward the screen showed 129 to 150. The reports are taken again in every
 * case, failures included, or the caret would stop following Neovim.
 *
 * <p><b>A plug-in that waits.</b> A plug-in's event handler can wait in the middle of step 1
 * ({@code vim.wait}, a question to the user), for something only a later key brings, so the push does
 * not wait it out ({@link LateAnswerException}). Once the handler is over, the editor is shown again
 * ({@link Again}), from the caret's place then. Without that, Neovim would stay in the previous
 * editor's window, and the keys would go there, until the user left the editor and came back.
 *
 * <p>Whatever fails, Neovim's changes are applied afterward: an editor that did not listen would
 * silently not show what Neovim does, until it is attached again.
 *
 * <p>Neovim and the document are reached through the small {@link Neovim} and {@link Mirror}
 * interfaces, so {@code DocumentPushTest} checks the order and the failure paths with fakes.
 */
public final class DocumentPush {

    private static final Logger LOG = Logger.getLogger(DocumentPush.class.getName());

    /**
     * How often at most Neovim's cursor is placed at the caret after a push. Once, and again after a
     * change of Neovim's that came meanwhile; the limit is for a plug-in that answers every placing
     * with another change (on {@code CursorMoved}), which would keep the keys waiting for ever.
     */
    public static final int CURSOR_PLACINGS = 3;

    /** The session calls the push makes. All but {@link #queue} block, on the input thread. */
    public interface Neovim {
        /** Runs {@code work} on the session's input thread, after everything queued before. */
        void queue(Runnable work);

        /**
         * Attaches the document's buffer and window and enters them; Neovim stays in a plug-in's
         * float only when one the editor draws keeps the keyboard as Neovim's start ends, and in Ex
         * mode's window only after a jump.
         *
         * @param jumped Neovim itself went to this file, as {@link DocumentPush#start}'s
         *               {@code takeNeovimCursor} says: Ex mode then stays open
         */
        void showDocumentBuffer(boolean jumped) throws Exception;

        /** Sets Neovim's {@code 'tabstop'} and indent options for the document's buffer. */
        void setIndentation(int tabWidth, Indentation indentation) throws Exception;

        /**
         * Sizes Neovim's screen for the editor, measured on the document's window, also with Neovim
         * in a float ({@code LuaScripts.WINDOWS}' {@code editor_window}): done before the cursor is placed, so that Neovim scrolls its window for the
         * editor's rows, not for an earlier screen's. Nothing by default.
         */
        default void fitScreen() throws Exception {
        }

        /** Moves Neovim's cursor; {@code col0} is a 0-based UTF-8 byte column. */
        void setCursor(int line1, int col0) throws Exception;

        /** Reads Neovim's mode and cursor and passes them on, so the caret follows Neovim's cursor. */
        void takeCursorFromNeovim();

        /**
         * After the push into a buffer kept from a closed editor of the file, puts Neovim's cursor
         * where it was left ({@code '"}), and returns whether it did; {@code false} for any other
         * buffer.
         */
        default boolean goToLastPosition() throws Exception {
            return false;
        }

        /**
         * The text Neovim gave the file before this editor showed it, which the document takes first
         * ({@code NeovimSession.takeChangedText}); {@code null} normally. Example: {@code :cfdo
         * %s/foo/BAR/} changed the file while it had no editor.
         */
        default List<String> takeChangedText() {
            return null;
        }

        /**
         * Whether the document's buffer is known to equal the document at modification stamp
         * {@code stamp} ({@code DocumentBuffer.isInSyncAt}): then the push is skipped.
         */
        default boolean bufferInSyncAt(long stamp) {
            return false;
        }
    }

    /** The editor's caret: {@code editor/CaretSync}. Both on the thread that calls them, any thread. */
    public interface Caret {
        /** Ignores Neovim's cursor reports from now on (the caret keeps its place). */
        void ignoreNeovimCursor();

        /** Takes Neovim's cursor reports again. */
        void followNeovimCursor();

        /**
         * The caret's position now, if a change of Neovim's went into the document since
         * {@link #ignoreNeovimCursor()} or the last call: the position read before may then be of
         * another line.
         * Example: a plug-in that puts a header line above the text as the file opens. {@code null}
         * if there was none. Input thread; waits for the UI thread.
         */
        default CursorPos afterNeovimChange() {
            return null;
        }
    }

    /** The document side: {@link BufferSynchronizer} in the editor. */
    public interface Mirror {
        /**
         * Whether the editor has closed or moved on since the push was queued: it then has no text
         * to push, and Neovim need not visit its buffer. Example: a switch to B and back to A while
         * Neovim waits for the rest of a command, so that B's attach runs after B was left.
         */
        default boolean isClosed() {
            return false;
        }

        /** Gives the document {@code lines}, Neovim's text of a file it changed before any editor showed it. */
        default void takeNeovimText(List<String> lines) {
        }

        /**
         * Makes Neovim's buffer equal to the document, and applies Neovim's changes made after that
         * to the document.
         */
        void pushDocumentToNeovim();

        /**
         * Compares the document, unchanged since its last push, with Neovim's buffer, and repairs
         * and reports any difference (up to a size: {@code ChangedLines.CHECK_WHOLE_UP_TO_LINES}).
         */
        void checkDocumentAgainstNeovim();

        /** Applies Neovim's changes to the document from now on; nothing if it does already. */
        void startRemoteListening();

        /**
         * This push could not be made, so what Neovim has of the document is not known: follow Neovim, but
         * take no change of its as one of the document's lines until a push of the mirror's own.
         */
        default void pushNotMade() {
            startRemoteListening();
        }

        /**
         * The document's modification stamp now, or {@code DocumentBuffer.NO_STAMP} if it has none
         * (then the push is never skipped). Called on the input thread, where the push runs; read on
         * the UI thread, as the push reads the document's lines.
         */
        default long documentStamp() {
            return DocumentBuffer.NO_STAMP;
        }
    }

    /**
     * Shows once more, whichever editor the user is in by then, since the call that is over may leave
     * Neovim in the window from before it. Any thread; must not wait.
     */
    @FunctionalInterface
    public interface Again {
        /** @param takeNeovimCursor as the first push was started with ({@link DocumentPush#start}) */
        void start(boolean takeNeovimCursor);
    }

    private final Neovim nvim;
    private final Mirror mirror;
    private final Caret caret;
    private final Again again;
    /** The pushes asked for ({@link #start}) that have not ended. */
    private final AtomicInteger underWay = new AtomicInteger();

    public DocumentPush(Neovim nvim, Mirror mirror, Caret caret, Again again) {
        this.nvim = nvim;
        this.mirror = mirror;
        this.caret = caret;
        this.again = again;
    }

    /**
     * Whether a push was asked for and has not ended. It may bring any text typed until then, or not: which,
     * is known once it has ended and by {@link BufferSynchronizer#neovimHasEclipsesEdits}. Any thread.
     */
    public boolean isUnderWay() {
        return underWay.get() > 0;
    }

    /**
     * Starts the push; returns at once (UI thread). The tab width and indentation are read by the
     * caller on the UI thread, where the widget and document may be read.
     *
     * @param line1            the caret's 1-based line, for Neovim's cursor
     * @param col0             the caret's 0-based UTF-8 byte column
     * @param takeNeovimCursor {@code true} when Neovim jumped into this file: the caret follows Neovim
     *                         instead, and {@code line1}/{@code col0} are ignored
     */
    public void start(int tabWidth, Indentation indentation, int line1, int col0, boolean takeNeovimCursor) {
        if (!takeNeovimCursor) {
            caret.ignoreNeovimCursor(); // see the class comment, "The caret stays put meanwhile"
        }
        underWay.incrementAndGet();
        try {
            nvim.queue(() -> {
                try {
                    run(tabWidth, indentation, line1, col0, takeNeovimCursor);
                } finally {
                    underWay.decrementAndGet();
                    if (!takeNeovimCursor) {
                        caret.followNeovimCursor();
                    }
                }
            });
        } catch (RuntimeException e) {
            underWay.decrementAndGet();
            LOG.log(Level.WARNING, "Document push could not be scheduled", e);
            mirror.pushNotMade();
            if (!takeNeovimCursor) {
                caret.followNeovimCursor();
            }
        }
    }

    /** The input-thread part (see the class comment). */
    private void run(int tabWidth, Indentation indentation, int line1, int col0, boolean takeNeovimCursor) {
        if (mirror.isClosed()) {
            LOG.fine("The editor was left before its push ran: nothing to show");
            return;
        }
        try {
            nvim.showDocumentBuffer(takeNeovimCursor);
        } catch (LateAnswerException e) {
            LOG.log(Level.WARNING, "A Neovim plug-in waits while the document is shown; it is shown again after that", e);
            mirror.pushNotMade();
            e.whenAnswered(() -> again.start(takeNeovimCursor));
            return;
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Could not switch Neovim to the document's buffer; the document was not pushed", e);
            mirror.pushNotMade();
            return;
        }
        try {
            // Tabs as wide as in the editor (block selections are measured in screen columns), and
            // new lines indented like the code around them.
            nvim.setIndentation(tabWidth, indentation);
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not set Neovim's tab and indent options", e);
        }
        try {
            nvim.fitScreen();
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not size Neovim's screen for the editor", e);
        }
        List<String> changed = nvim.takeChangedText();
        if (changed != null) {
            mirror.takeNeovimText(changed); // before the push, which would put the disk's text over it
        }
        try {
            // The stamp now, where the push would read the document: one read when start() was
            // called would miss an Eclipse change made while this waited in the queue.
            if (nvim.bufferInSyncAt(mirror.documentStamp())) {
                // Neither side changed since the editor was detached, as far as the plug-in knows
                // (see DocumentBuffer.syncedStamp): a whole comparison should find nothing to send,
                // and a difference it finds is a drift, repaired and reported.
                LOG.fine("Document unchanged since its last push: compared, not pushed again");
                mirror.checkDocumentAgainstNeovim();
            } else {
                mirror.pushDocumentToNeovim();
            }
        } finally {
            mirror.startRemoteListening();
        }
        if (takeNeovimCursor) {
            nvim.takeCursorFromNeovim();
            return;
        }
        try {
            if (nvim.goToLastPosition()) {
                caret.followNeovimCursor(); // the caret goes where Neovim's cursor is now
                nvim.takeCursorFromNeovim();
                return;
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Could not put Neovim's cursor where the reopened file was left", e);
        }
        try {
            CursorPos moved = caret.afterNeovimChange();
            CursorPos pos = moved != null ? moved : new CursorPos(line1, col0);
            for (int placing = 0; pos != null && placing < CURSOR_PLACINGS; placing++) {
                nvim.setCursor(pos.line1Based(), pos.col0Based());
                LOG.log(Level.FINE, "Preserved cursor at {0}", pos);
                pos = caret.afterNeovimChange(); // one that came between the caret's reading and the placing
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Failed to set Neovim cursor after push", e);
        }
    }
}
