// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.Objects;
import java.util.Optional;

/**
 * The one way from the plug-in to the system clipboard: everything that copies or pastes text calls
 * {@link #INSTANCE}, which passes the call to the {@link ClipboardPort} set with {@link #use}.
 * {@code Activator} sets the real one, {@code editor/ClipboardBridge}, before anything can copy.
 *
 * <p><b>Why.</b> The system clipboard belongs to the whole computer. A test that uses it fails when
 * someone copies something else meanwhile, and it takes away what they had copied; most UI tests
 * would, since every yank and {@code dd} in Neovim is copied. With one place to change, the tests put a
 * clipboard in memory there ({@code testing/ClipboardForEachTest}), and only the few tests tagged
 * {@code systemClipboard} use the real one (CONTRIBUTING.md, "The clipboard in tests").
 *
 * <p>The port is looked up at each call, so a session that was given {@link #INSTANCE} at its start
 * follows a later {@link #use}. Example: {@code SystemClipboard.INSTANCE.copy(Selection.CLIPBOARD, "text")}.
 *
 * <p>{@code ClipboardLookupTest} checks that no other code makes an SWT {@code Clipboard}.
 */
public final class SystemClipboard implements ClipboardPort {

    public static final SystemClipboard INSTANCE = new SystemClipboard();

    private volatile ClipboardPort port = ClipboardPort.NONE;

    private SystemClipboard() {
    }

    /** Sends every copy and paste from now on to {@code port}. */
    public void use(ClipboardPort port) {
        this.port = Objects.requireNonNull(port);
    }

    /** The port in use, to put back after another one (tests). */
    public ClipboardPort inUse() {
        return port;
    }

    @Override
    public Selection onThisSystem(Selection selection) {
        return port.onThisSystem(selection);
    }

    @Override
    public void copy(Selection selection, String text) {
        port.copy(selection, text);
    }

    @Override
    public Optional<String> paste(Selection selection) {
        return port.paste(selection);
    }
}
