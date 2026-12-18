// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

/**
 * No Neovim is started, because the last one left Eclipse ({@code :restart}, {@code :detach} or
 * {@code :connect}) before it took a key or a click, and the next would most likely do the same:
 * code that runs without a key told it to, such as an {@code init.lua} that runs {@code :detach} at
 * {@code FileType}. {@code Activator.getOrCreateSession} throws it, the one place every start
 * passes, until <i>Neovim → Restart Neovim...</i> lifts the hold. An editor's attach takes it
 * quietly, without the "Neovim not started" notice: the "Neovim left Eclipse" dialog has said
 * why already ({@code editor/NeovimLeftNotice}).
 */
public final class NeovimHeldException extends NeovimExceptionBase {

    private static final long serialVersionUID = 1L;

    /** The text the Attach command shows; the dialog says the same at more length. */
    public static final String MESSAGE = "Neovim left Eclipse when it started, so no new one is "
            + "started until Neovim > Restart Neovim...";

    public NeovimHeldException() {
        super(MESSAGE);
    }
}
