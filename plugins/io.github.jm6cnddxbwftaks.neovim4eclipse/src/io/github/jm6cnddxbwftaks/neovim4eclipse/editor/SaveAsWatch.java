// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.commands.IExecutionListenerWithChecks;
import org.eclipse.core.commands.NotEnabledException;
import org.eclipse.core.commands.NotHandledException;
import org.eclipse.core.commands.common.NotDefinedException;
import org.eclipse.ui.IWorkbenchCommandConstants;
import org.eclipse.ui.commands.ICommandService;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.SaveAsFrames;

/**
 * Tells whether a Save As is running, so that the editor input it sets can be told from other new
 * inputs ({@code EditorAttachManager.rebind}). Two signals, either one enough: Eclipse's
 * <em>File &gt; Save As</em> command runs, or the input is set inside an editor's
 * {@code doSaveAs} or {@code performSaveAs} ({@code util/SaveAsFrames}). The second covers the
 * Save As paths without the command: the prompt for a file deleted while open, Save of a deleted
 * file, an editor's own Save As action, another plug-in calling {@code doSaveAs}.
 *
 * <p>Why: after Save As the editor shows a new document for the new file, with the same text, and
 * the old file is still there. An editor Eclipse reuses for another file ("reuse editors", search
 * results) looks the same from the editor: a new document, the old file still there, and, for two
 * empty files or two copies, the same text. Only Save As moves the Neovim buffer (its undo
 * history) to the new file. The command's handler calls the editor's {@code doSaveAs}, which sets
 * the new input before the command ends; every other path goes through {@code performSaveAs} or
 * {@code doSaveAs} as well, and sets the input before it returns. Example: Save As of
 * {@code a.txt} as {@code b.txt}: {@code u} in {@code b.txt} undoes what was typed in {@code a.txt};
 * {@code b.txt} opened in a reused editor of an empty {@code a.txt} gets a buffer of its own.
 *
 * <p>Every way the command can end counts, a disabled or undefined one too: Eclipse says "before
 * execute" for those as well, and only a listener "with checks" hears that they did not run.
 *
 * <p>Commands run on the UI thread, and so does {@link #running}'s reader (the editor's
 * {@code PROP_INPUT} listener).
 */
final class SaveAsWatch implements IExecutionListenerWithChecks {

    private final Runnable before;
    private boolean running;

    /** @param before run when the command is about to run, before its dialog */
    SaveAsWatch(Runnable before) {
        this.before = before;
    }

    /**
     * Starts watching {@code commands}, the workbench's command service; {@code null} watches nothing.
     *
     * @param before see the constructor
     */
    static SaveAsWatch install(ICommandService commands, Runnable before) {
        SaveAsWatch watch = new SaveAsWatch(before);
        if (commands != null) {
            commands.addExecutionListener(watch);
        }
        return watch;
    }

    /**
     * Whether Save As is running now: an input set now is the file saved under its new name. Read
     * in the editor's {@code PROP_INPUT} listener, which runs inside the Save As (see the class
     * comment), on the UI thread.
     */
    boolean running() {
        return running || SaveAsFrames.onStack();
    }

    @Override
    public void preExecute(String commandId, ExecutionEvent event) {
        if (IWorkbenchCommandConstants.FILE_SAVE_AS.equals(commandId)) {
            running = true;
            before.run();
        }
    }

    @Override
    public void postExecuteSuccess(String commandId, Object returnValue) {
        ended(commandId);
    }

    @Override
    public void postExecuteFailure(String commandId, ExecutionException exception) {
        ended(commandId);
    }

    @Override
    public void notHandled(String commandId, NotHandledException exception) {
        ended(commandId);
    }

    @Override
    public void notEnabled(String commandId, NotEnabledException exception) {
        ended(commandId);
    }

    @Override
    public void notDefined(String commandId, NotDefinedException exception) {
        ended(commandId);
    }

    private void ended(String commandId) {
        if (IWorkbenchCommandConstants.FILE_SAVE_AS.equals(commandId)) {
            running = false;
        }
    }
}
