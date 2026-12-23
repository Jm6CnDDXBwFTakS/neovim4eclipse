// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort;
import io.github.jm6cnddxbwftaks.neovim4eclipse.core.SystemClipboard;

/**
 * Gives every SWT and UI test an empty {@link MemoryClipboard} of its own, so that a run neither
 * reads nor changes what the developer copied. A test tagged {@value #SYSTEM_CLIPBOARD} gets the
 * plug-in's own port instead, the computer's clipboard (CONTRIBUTING.md, "The clipboard in tests").
 *
 * <p>JUnit applies it to every test class by itself: {@code META-INF/services} beside this folder names
 * it, and {@code junit-platform.properties} there turns that on. No class can forget it.
 */
public final class ClipboardForEachTest implements BeforeAllCallback, BeforeEachCallback, AfterEachCallback {

    /** The tag of a test that uses the computer's clipboard; the poms leave it out by default. */
    public static final String SYSTEM_CLIPBOARD = "systemClipboard";

    /**
     * What the plug-in itself uses: the port {@code Activator} set (in the test Eclipse, loading this
     * class starts the plug-in, as this is a fragment of it), and nothing in {@code tests/swt}, which
     * has no Activator.
     */
    private static final ClipboardPort OWN = SystemClipboard.INSTANCE.inUse();

    @Override
    public void beforeAll(ExtensionContext context) {
        SystemClipboard.INSTANCE.use(new MemoryClipboard()); // for a class's @BeforeAll
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        SystemClipboard.INSTANCE.use(context.getTags().contains(SYSTEM_CLIPBOARD) ? OWN : new MemoryClipboard());
    }

    /** A copy that arrives after its test has ended must not reach the computer's clipboard either. */
    @Override
    public void afterEach(ExtensionContext context) {
        SystemClipboard.INSTANCE.use(new MemoryClipboard());
    }
}
