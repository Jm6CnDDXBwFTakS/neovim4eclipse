// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.testing;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.swt.SWT;

import io.github.jm6cnddxbwftaks.neovim4eclipse.core.ClipboardPort;

/**
 * A clipboard that only the test sees: text in memory, instead of the computer's clipboard. As there,
 * the primary selection ({@code "*}) is separate on Linux and the same clipboard elsewhere.
 */
public final class MemoryClipboard implements ClipboardPort {

    private final Map<Selection, String> texts = new ConcurrentHashMap<>(); // the RPC thread copies too

    @Override
    public void copy(Selection selection, String text) {
        if (text != null) {
            texts.put(onThisSystem(selection), text);
        }
    }

    @Override
    public Optional<String> paste(Selection selection) {
        return Optional.ofNullable(texts.get(onThisSystem(selection)));
    }

    @Override
    public Selection onThisSystem(Selection selection) {
        return "gtk".equals(SWT.getPlatform()) ? selection : Selection.CLIPBOARD;
    }
}
