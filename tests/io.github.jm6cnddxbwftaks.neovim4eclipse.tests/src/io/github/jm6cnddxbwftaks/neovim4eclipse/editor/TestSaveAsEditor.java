// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.editors.text.TextEditor;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.IDocumentProvider;

/**
 * A text editor whose Save As asks nothing: registered for {@code *.saveas} files in
 * {@code fragment.xml}, for the test of File &gt; Save As keeping the Neovim buffer. Eclipse's own
 * {@code performSaveAs} opens a dialog for the new name; this one takes {@link #target} and does
 * what Eclipse's does after the dialog: the document provider saves the text to the new input, and
 * the editor is given that input. Run through the Save As command, as from the File menu, so that
 * the command's listeners (the plug-in's {@code SaveAsWatch}) hear it as they would.
 */
public class TestSaveAsEditor extends TextEditor {

    /** Its id in {@code fragment.xml}. */
    static final String ID = "io.github.jm6cnddxbwftaks.neovim4eclipse.tests.saveAsEditor";

    /**
     * Run where Eclipse's own Save As shows its dialog, so before anything is written. An
     * {@code OperationCanceledException} from it is the dialog's Cancel.
     */
    static volatile Runnable dialog = () -> { };

    /** Run once the text is saved, before the editor is given the new input. */
    static volatile Runnable saved = () -> { };

    /** The file the next Save As writes. Set by the test before it runs the command. */
    static volatile IFile target;

    /** The input for {@link #target}, or another kind of input on it that a test sets. */
    static volatile IEditorInput input;

    /** Whether the document provider fails when the plug-in asks for it to release a file buffer. */
    static volatile boolean providerFails;

    /** As another plug-in's editor may: only for {@code FileBufferRelease}, so that Eclipse's own close works. */
    @Override
    public IDocumentProvider getDocumentProvider() {
        if (providerFails && StackWalker.getInstance().walk(frames -> frames
                .anyMatch(f -> f.getClassName().equals(FileBufferRelease.class.getName())))) {
            throw new IllegalStateException("the test's document provider fails");
        }
        return super.getDocumentProvider();
    }

    /** Stops Eclipse asking "File Changed" when this editor is activated and another program changed its file. */
    void askNothingAboutChanges() {
        enableSanityChecking(false);
    }

    @Override
    protected void performSaveAs(IProgressMonitor monitor) {
        try {
            dialog.run();
        } catch (OperationCanceledException e) {
            return; // its Cancel button
        }
        IEditorInput newInput = input != null ? input : new FileEditorInput(target);
        IDocumentProvider provider = getDocumentProvider();
        try {
            provider.aboutToChange(newInput);
            provider.saveDocument(monitor, newInput, provider.getDocument(getEditorInput()), true);
        } catch (CoreException e) {
            throw new IllegalStateException("Save As to " + target + " failed", e);
        } finally {
            provider.changed(newInput);
        }
        saved.run();
        setInput(newInput);
    }
}
