// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Waiting for Neovim's answers. Every Neovim API call ({@code core/rpc/NeovimApi}) returns a {@link CompletableFuture}; waiting
 * for it blocks the calling thread, so these helpers are for the session's input thread (and tests),
 * never the SWT UI thread.
 */
final class Rpc {

    private static final Logger LOG = Logger.getLogger(Rpc.class.getName());

    /** Upper bound for any single RPC round trip. */
    static final long TIMEOUT_SEC = 5;

    /** A Vim error message ({@code E94: No matching buffer}) inside a longer RPC error text. */
    private static final Pattern VIM_ERROR = Pattern.compile("E\\d+: .*");

    private Rpc() {
    }

    /** Waits up to {@link #TIMEOUT_SEC} for the answer. */
    static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(TIMEOUT_SEC, TimeUnit.SECONDS);
    }

    /**
     * Waits for the answer as long as Neovim is busy, however long that is, and gives up only when
     * Neovim answers {@code question} but not {@code call}. For a call that the keys behind it rely on:
     * given up while Neovim is busy, they would be sent all the same, and act on what the call had not
     * changed yet. Example: a plug-in's {@code TabNew} handler works for six seconds as Eclipse
     * opens b.txt's window; the {@code x} typed in b.txt waits for that, and does not delete a
     * character in a.txt, where Neovim still was after five.
     *
     * <p>A Neovim that never answers again holds the input thread here, and the keys with it. Only a
     * {@code <C-c>}, which can interrupt what Neovim does, is sent past it
     * ({@code NeovimSession.inputAsync}); <i>Restart Neovim</i> ends the wait in any case, as the
     * connection's end fails every open call.
     *
     * @param question asks Neovim something it answers even while it waits for a key
     *                 ({@code nvim_get_mode}). Neovim answers in order, so once it answers this, the
     *                 answer to a call that is over has come too
     * @param limitMs  how long to wait for either before looking at the other
     * @throws LateAnswerException if Neovim is not busy, and the call waits for something else
     */
    static <T> T awaitWhileBusy(CompletableFuture<T> call, Supplier<? extends CompletableFuture<?>> question,
            long limitMs) throws Exception {
        while (true) {
            try {
                return call.get(limitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                if (!answers(question.get(), limitMs)) {
                    LOG.info("Neovim is busy; waiting on for its answer");
                } else if (!call.isDone()) {
                    throw new LateAnswerException(call);
                }
            }
        }
    }

    private static boolean answers(CompletableFuture<?> question, long limitMs) throws Exception {
        try {
            question.get(limitMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    /**
     * Neovim's message for a failed call, without the Java wrapping around it. A failed
     * {@code :b 99} arrives as an {@code ExecutionException} whose innermost cause says, among other
     * things, {@code E94: No matching buffer}; this returns just that part, or the innermost message
     * when it contains no Vim error.
     */
    static String errorMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage() == null ? cause.toString() : cause.getMessage();
        Matcher vimError = VIM_ERROR.matcher(message);
        return vimError.find() ? vimError.group() : message;
    }
}
