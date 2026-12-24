// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

/**
 * Text synchronization between an {@link org.eclipse.jface.text.IDocument} and the Neovim buffer.
 *
 * <p>Attach pushes Eclipse to Neovim once ({@link io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DocumentPush}:
 * the steps and their order, and what happens when one fails); afterward Neovim to Eclipse arrives as
 * {@code nvim_buf_lines_event} line ranges. The platform-neutral algorithms live in
 * {@code io.github.jm6cnddxbwftaks.neovim4eclipse.util} ({@code LineRangeEdit}, {@code TextDiff},
 * {@code LineTextUtil}) where they are unit tested; see
 * {@link io.github.jm6cnddxbwftaks.neovim4eclipse.sync.BufferSynchronizer} for the Eclipse glue.
 *
 * <p>That is for the attached document. Every other document with a buffer is kept in step by an
 * {@link io.github.jm6cnddxbwftaks.neovim4eclipse.sync.UnattachedDocumentSync}, both ways, so that
 * {@code :bufdo} reaches every open file and a refactoring reaches every buffer. Both ask
 * {@link io.github.jm6cnddxbwftaks.neovim4eclipse.sync.FinalNewlines} whether a document's last line
 * break is a final newline, which its text alone cannot tell. Both find the lines a change of Neovim's belongs
 * to beside Eclipse's own edits with {@code util/UnpushedEdits}, told of each edit by {@code EditedLines}.
 *
 * <p>A push that finds Neovim's buffer different in a line no recorded change explains has repaired
 * a drift between the two copies; {@link io.github.jm6cnddxbwftaks.neovim4eclipse.sync.TextRepairs}
 * reports it, for the tests, which fail on it.
 *
 * <p>Not text but about it: {@link io.github.jm6cnddxbwftaks.neovim4eclipse.sync.DiagnosticsSync}
 * sends the problems of each document with a buffer (its editor's annotation model) to Neovim as
 * diagnostics, for Neovim's {@code ]d} and {@code [d}.
 */
package io.github.jm6cnddxbwftaks.neovim4eclipse.sync;
