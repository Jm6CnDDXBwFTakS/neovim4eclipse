// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.HashSet;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.text.IDocument;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.editors.text.ILocationProvider;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.SaveAsFrames;

/**
 * Lets the right file buffer go when an editor opened by location closes, when the plug-in gives it the
 * workspace file instead, or at a Save As ({@link SaveAsBuffers}).
 *
 * <p><b>What Eclipse gets wrong.</b> A <i>file buffer</i> holds an open file's document, and a count of who
 * uses it. Eclipse keeps the buffers under a key that {@code FileBuffers.normalizeLocation} computes, once
 * when an editor connects and again when it disconnects. For a file in a project the key is the workspace
 * path ({@code /proj/new.txt}) only while the workspace knows the file, else the location
 * ({@code /ws/proj/new.txt}). An editor on a new file ({@code :e new.txt}, {@link NewFiles}) connects under
 * the location. Once the file exists, its disconnect looks under the workspace path instead:
 * <ul>
 *   <li><b>Another editor's buffer is there</b>, when the file was opened from the project too. That one loses
 *       a user, so its editor is left without a document, and saving it fails with an internal error. Example:
 *       {@code :e new.txt}; {@code git pull} brings a {@code new.txt}; open it in the Project Explorer; close
 *       the first editor.</li>
 *   <li><b>Nothing is there.</b> The new file's own buffer then stays, with its text, until Eclipse exits. The
 *       next {@code :e new.txt}, after the file was deleted, showed that old text in a clean editor.</li>
 * </ul>
 *
 * <p><b>What this does about it.</b> Right before the disconnect it uses the other buffer once more itself,
 * so that Eclipse's wrong disconnect takes back that use and no one else's. Right after, it asks for the key
 * again, which tells what Eclipse did: if it is the workspace path, the editor's own buffer is still there and is
 * disconnected by the location as it is ({@code LocationKind.LOCATION}); if it is the location, Eclipse let
 * go of the right one. Asked after, not before, since a Save As can itself make the file, or the file can go while
 * its dialog is open. Two editors on one document
 * that close together (<i>Close All</i>) are one disconnect to Eclipse, so they are one here too
 * ({@link #PENDING}).
 *
 * <p>UI thread only.
 */
final class FileBufferRelease {

    private static final Logger LOG = Logger.getLogger(FileBufferRelease.class.getName());
    private static final Runnable NOTHING = () -> { };

    /** A provider's document. Both are compared as objects: neither class defines {@code equals}. */
    private record Shown(IDocumentProvider provider, IDocument document) {
    }

    /** The documents whose release has begun and not yet run: from {@link #before} to its answer's run. */
    private static final Set<Shown> PENDING = new HashSet<>();

    private FileBufferRelease() {
    }

    /**
     * Call right before Eclipse disconnects {@code editor} from its document: before the editor is disposed,
     * or given another input.
     *
     * @return to run once Eclipse has done so. Two editors may share the document (<i>Window &gt; Editor &gt;
     *         Clone</i>); while the other one is open Eclipse disconnects nothing, which this sees by the
     *         document still being there, and it only takes back its own use. It must be run, always.
     */
    static Runnable before(ITextEditor editor) {
        return before(editor, null);
    }

    /**
     * {@link #before(ITextEditor)} in a Save As that has just written its file.
     *
     * @param written the buffer it was written through. When only the write uses it, it is no other editor's,
     *                so it is not used once more: Eclipse drops it right after. It must, when the file did not
     *                exist before: the buffer's status stays "does not exist", and kept alive it would become
     *                the saved editor's, which then shows that message instead of the text. Asked by its
     *                uses, not its status: another editor's buffer can have a bad one too (a derived file's
     *                has a warning once something is typed). And only in {@link SaveAsFrames#inWrite}, where
     *                Eclipse uses the buffer for the write: an editor saved under its own name writes its own
     *                buffer, which has one use as well, the editor's.
     */
    static Runnable before(ITextEditor editor, IFileBuffer written) {
        IDocumentProvider provider = editor.getDocumentProvider();
        IEditorInput input = editor.getEditorInput();
        IDocument document = provider == null || input == null ? null : provider.getDocument(input);
        if (document == null || input.getAdapter(IFile.class) != null) {
            return NOTHING; // a workspace file's key is its path, always
        }
        // The location as Eclipse's document provider asks for it, so the very same key.
        ILocationProvider locations = input.getAdapter(ILocationProvider.class);
        IPath path = locations == null ? null : locations.getPath(input);
        if (path == null) {
            return NOTHING;
        }
        IPath location = path.makeAbsolute();
        IPath keyNow = FileBuffers.normalizeLocation(location);
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        ITextFileBuffer own = manager.getTextFileBuffer(location, LocationKind.LOCATION);
        if (own == null || own.getDocument() != document) {
            return NOTHING; // not a buffer under the location
        }
        Shown shown = new Shown(provider, document);
        if (PENDING.contains(shown)) {
            return NOTHING; // a clone closing in the same go: Eclipse disconnects once for both
        }
        ITextFileBuffer there = keyNow.equals(location) ? null
                : manager.getTextFileBuffer(keyNow, LocationKind.IFILE);
        boolean onlyForTheWrite = there != null && there == written && !written.isShared()
                && SaveAsFrames.inWrite();
        boolean othersToo = there != null && !onlyForTheWrite;
        if (othersToo) {
            try {
                manager.connect(keyNow, LocationKind.IFILE, null); // it is there already: only counted
            } catch (CoreException e) {
                LOG.log(Level.WARNING, "Could not keep the file buffer of " + keyNow, e);
                return NOTHING;
            }
        }
        PENDING.add(shown);
        return () -> {
            PENDING.remove(shown);
            boolean left = provider.getDocument(input) != document;
            boolean underWorkspacePath = !FileBuffers.normalizeLocation(location).equals(location);
            if (left && underWorkspacePath) {
                if (manager.getTextFileBuffer(location, LocationKind.LOCATION) == own) {
                    disconnect(manager, location, LocationKind.LOCATION);
                }
            } else if (othersToo) {
                disconnect(manager, keyNow, LocationKind.IFILE); // Eclipse did not take this use back
            }
        };
    }

    private static void disconnect(ITextFileBufferManager manager, IPath key, LocationKind kind) {
        try {
            manager.disconnect(key, kind, null);
        } catch (CoreException e) {
            LOG.log(Level.FINE, "Could not release the file buffer of " + key, e);
        }
    }
}
