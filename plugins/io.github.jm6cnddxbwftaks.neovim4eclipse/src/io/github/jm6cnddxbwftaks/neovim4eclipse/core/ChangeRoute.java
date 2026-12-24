// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import java.util.function.BooleanSupplier;

/**
 * Who gets a change of Neovim's to a document's buffer: the editor that shows the document, if it is the
 * attached one, else the document itself ({@code sync/UnattachedDocumentSync}).
 *
 * <p><b>An editor that lets go meanwhile.</b> The change is read on the reader thread, and the user may
 * switch editors on the UI thread at any moment. An editor lets go in two steps, in this order: the
 * document takes over, then the editor stops listening. So a change can be on its way to an editor that
 * no longer listens, and nobody would get it. Example: {@code dd} and at once another editor: the line
 * went in Neovim, stayed in Eclipse, and the next push put it back in Neovim. Therefore, when nobody
 * heard a change, the route is asked for once more: with the document in charge by now, it gets the
 * change. (An editor that heard it as it closed passes it on itself,
 * {@code BufferSynchronizer.handOverTo}.)
 *
 * <p>Nobody hears a change in one more case, and there it is meant to be lost: the attached editor does
 * not follow Neovim yet, since its text is about to be written into the buffer
 * ({@code sync/DocumentPush}). The second answer is the editor's again then.
 */
final class ChangeRoute {

    private ChangeRoute() {
    }

    /**
     * Gives one change to the attached editor or to its document, never to both. Reader thread.
     *
     * @param isTheEditors whether the buffer's changes are the attached editor's now; asked again if it
     *                     did not hear the change
     * @param tellEditor   gives it the change, and returns whether anybody was listening
     * @param tellDocument gives the document the change
     */
    static void deliver(BooleanSupplier isTheEditors, BooleanSupplier tellEditor, Runnable tellDocument) {
        if (isTheEditors.getAsBoolean() && (tellEditor.getAsBoolean() || isTheEditors.getAsBoolean())) {
            return;
        }
        tellDocument.run();
    }
}
