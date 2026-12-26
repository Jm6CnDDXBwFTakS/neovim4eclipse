// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.IFileBuffer;
import org.eclipse.core.filebuffers.IFileBufferListener;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.SaveAsFrames;

/**
 * Sees to it that a Save As lets the right file buffer go ({@link FileBufferRelease}), whatever started it:
 * <i>File &gt; Save As</i>; Save, Save All or the save at a close, which Eclipse turns into a Save As while
 * the file does not exist; its question about a deleted file; another plug-in.
 *
 * <p><b>Why a file buffer listener.</b> Nothing announces a Save As as such: not the editor, not its document
 * provider, and only one of its ways is a command. But each of them writes the text through the new file's
 * file buffer, and only then gives the editor its new input, which is where Eclipse lets go of the old
 * buffer. Eclipse tells of the write at once, on the same call stack:
 * <pre>
 * performSaveAs
 *   the dialog
 *   provider.saveDocument: writes the new file's buffer   -> dirtyStateChanged to "not modified", here
 *   setInput: disconnects the old file's buffer           -> what must be guarded
 * </pre>
 * So this one place covers them all, and it looks at the files after the dialog and the write, not before:
 * another program may make or delete one while the dialog is open. Not {@code bufferCreated}: there is no new
 * buffer when another kind of editor has the new name open.
 *
 * <p><b>A Save As that writes nothing.</b> Under the file's own name, without unsaved changes, for a file two
 * open projects contain (a module inside its parent project): Eclipse cannot tell which project is meant, so
 * the editor stays on the location, and its clean buffer is not written. It is let go and taken again all the
 * same. So <i>File &gt; Save As</i>, which is a command, is guarded before it runs too ({@link #beforeCommand}).
 * Not covered, in just that case:
 * <ul>
 *   <li>a Save As without the command: another plug-in's, or the one Eclipse's question about a deleted file
 *       starts, while the workspace does not know yet that the file is gone;</li>
 *   <li>a file that was gone when the command began and comes back while its dialog is open.</li>
 * </ul>
 *
 * <p><b>A save that fails.</b> Eclipse connects a buffer for the new file, writes it and disconnects it, but not
 * when the write throws: a character the file's encoding does not have, a full disk. The buffer then stays until
 * Eclipse exits, with the text that could not be saved. The file opened later shows that text, not its own;
 * {@code :saveas} to it is refused (E139); and a second try beside another editor on the name shows "Resource ...
 * does not exist". So the use Eclipse's write took is given back here when it failed, as {@link OtherFileWrites}
 * does for {@code :w} and {@code :saveas}. One use, not the buffer: another kind of editor may have the file open
 * (it shows the failed text until it is closed or reverted, since Eclipse writes through its document).
 *
 * <p>{@link SaveAsWatch} asks another question, whether an input that was set comes from a Save As.
 */
final class SaveAsBuffers implements IFileBufferListener {

    private static final Logger LOG = Logger.getLogger(SaveAsBuffers.class.getName());

    /** How long a release waits before it looks again whether the Save As is over. */
    private static final int AGAIN_MS = 100;

    /** What {@link FileBufferRelease#before} gave for the Save As running now, or the last one, not run yet. */
    private final List<Runnable> releases = new ArrayList<>();

    /** Whether {@link #releaseOnceSaved} is queued. */
    private boolean queued;

    /** The buffer Eclipse made for the last write of a Save As, or {@code null}. */
    private IFileBuffer madeForTheWrite;

    private SaveAsBuffers() {
    }

    /** Starts listening, for as long as Eclipse runs. Once. */
    static SaveAsBuffers install() {
        SaveAsBuffers buffers = new SaveAsBuffers();
        FileBuffers.getTextFileBufferManager().addFileBufferListener(buffers);
        return buffers;
    }

    /**
     * Right before the command <i>File &gt; Save As</i> runs, for one that writes nothing (see the class comment).
     * One that writes looks again then ({@link #dirtyStateChanged}); one that is canceled, or does not run at
     * all, only gives back what was held here. Nothing may be thrown: it would stop the command.
     */
    void beforeCommand() {
        safely(() -> guard(null));
    }

    /** Also called for every ordinary save, on any thread. */
    @Override
    public void dirtyStateChanged(IFileBuffer written, boolean isDirty) {
        if (isDirty || !inSaveAs()) {
            return;
        }
        if (written == madeForTheWrite) { // not another file, saved by an event during the write
            madeForTheWrite = null;
        }
        guard(written);
    }

    /**
     * Sees to the file buffer of every open text editor until the Save As is over.
     *
     * @param written the buffer it has just written, or {@code null} before it began
     */
    private void guard(IFileBuffer written) {
        // Those of an earlier Save As in the same go (Save All) tell what was true then: the files may have
        // come or gone since, in the next one's dialog.
        release();
        if (!queued) {
            queued = true;
            SwtUiExecutor.INSTANCE.asyncExec(this::releaseOnceSaved);
        }
        // Which editor is being saved is not said. Asked of each: one that stays on its document
        // is only held for a moment, and most have a workspace file and are passed over at once.
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                for (IEditorReference reference : page.getEditorReferences()) {
                    IEditorPart part = reference.getEditor(false);
                    if (part != null) {
                        safely(() -> EditorAttachManager.getInstance().textEditorsOf(part)
                                .forEach(editor -> releases.add(FileBufferRelease.before(editor, written))));
                    }
                }
            }
        }
    }

    /** Whether this thread is the UI thread, and in a Save As. */
    private static boolean inSaveAs() {
        return SwtUiExecutor.INSTANCE.isUiThread() && SaveAsFrames.onStack();
    }

    /** Also called for every file that opens, on any thread. */
    @Override
    public void bufferCreated(IFileBuffer buffer) {
        // Only in the write itself: the next buffer made in this Save As is the one the editor is given, and a
        // later save of that one which fails must not take the editor's document.
        if (inSaveAs() && SaveAsFrames.inWrite()) {
            madeForTheWrite = buffer;
        }
    }

    /**
     * A write failed; see the class comment. Only in {@link SaveAsFrames#inWrite}, where Eclipse has used the
     * buffer once more and forgets it: a save of the editor's own buffer that fails has taken no use.
     */
    @Override
    public void stateChangeFailed(IFileBuffer failed) {
        if (inSaveAs() && SaveAsFrames.inWrite()) {
            boolean made = failed == madeForTheWrite;
            madeForTheWrite = null;
            // Not at once: Eclipse is still in the write, which throws right after this. An Eclipse that no longer
            // forgets its use must not cost an editor its document. A buffer made for the write is then gone; one
            // that was there before is only released while it has a second use, the other editor's beside the
            // forgotten one. The price: when that editor closes before this runs, the text stays.
            SwtUiExecutor.INSTANCE.asyncExec(() -> safely(() -> {
                if (made || failed.isShared()) {
                    disconnect(failed);
                }
            }));
        }
    }

    /** Takes back one use of {@code buffer}, if it is still there: under its path, or its file store (outside the workspace). */
    private static void disconnect(IFileBuffer buffer) {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        IPath location = buffer.getLocation();
        try {
            if (location != null && manager.getFileBuffer(location, LocationKind.LOCATION) == buffer) {
                manager.disconnect(location, LocationKind.LOCATION, null); // its key as it is, a workspace path too
            } else if (manager.getFileStoreFileBuffer(buffer.getFileStore()) == buffer) {
                manager.disconnectFileStore(buffer.getFileStore(), null);
            }
        } catch (CoreException e) {
            LOG.log(Level.FINE, "Could not release the file buffer of a failed Save As, " + location, e);
        }
    }

    /**
     * Releases once the Save As is over. Queued work can run inside it: Eclipse handles events while a save
     * waits for a build, and in its message about a failed one. By a timer then, not queued again at once,
     * which would keep that inner loop busy.
     */
    private void releaseOnceSaved() {
        if (SaveAsFrames.onStack()) {
            SwtUiExecutor.INSTANCE.timerExec(AGAIN_MS, this::releaseOnceSaved);
        } else {
            queued = false;
            release();
        }
    }

    private void release() {
        List<Runnable> now = List.copyOf(releases);
        releases.clear();
        now.forEach(SaveAsBuffers::safely);
    }

    /** One editor's failure (a plug-in's document provider) must not keep the others' buffers held. */
    private static void safely(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Could not guard or release an editor's file buffer in a Save As", e);
        }
    }

    // The rest of the listener: nothing to do.

    @Override
    public void bufferDisposed(IFileBuffer buffer) { }

    @Override
    public void bufferContentAboutToBeReplaced(IFileBuffer buffer) { }

    @Override
    public void bufferContentReplaced(IFileBuffer buffer) { }

    @Override
    public void stateChanging(IFileBuffer buffer) { }

    @Override
    public void stateValidationChanged(IFileBuffer buffer, boolean isStateValidated) { }

    @Override
    public void underlyingFileMoved(IFileBuffer buffer, IPath path) { }

    @Override
    public void underlyingFileDeleted(IFileBuffer buffer) { }
}
