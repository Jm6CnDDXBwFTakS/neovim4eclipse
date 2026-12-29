// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.editors.text.TextEditor;
import org.eclipse.ui.part.MultiPageEditorPart;

/**
 * A stand-in for a multi-page editor such as the Maven POM editor: a text page (Source) and a
 * page without text (Overview). Registered for {@code *.mpage} files in {@code fragment.xml}, so
 * only the UI tests open it. The editor tab is this part, while the plug-in drives the text page
 * inside it ({@code EditorAttachManager.textEditorOf}); tab commands must use the tab.
 *
 * <p>A file whose name starts with {@code overview} opens on the Overview page, as the plug-in
 * manifest editor opens {@code plugin.xml} on the form page it showed last. One whose name starts
 * with {@code failsave} never saves, and shows nothing.
 */
public class TestMultiPageEditor extends MultiPageEditorPart {

    private TextEditor source;
    private boolean overviewChanged;

    @Override
    protected void createPages() {
        try {
            source = new TextEditor();
            setPageText(addPage(source, getEditorInput()), "Source");
        } catch (PartInitException e) {
            throw new IllegalStateException(e);
        }
        Composite overview = new Composite(getContainer(), SWT.NONE);
        new Label(overview, SWT.NONE).setText("A page without text");
        setPageText(addPage(overview), "Overview");
        setPartName(getEditorInput().getName());
        if (getEditorInput().getName().startsWith("overview")) {
            setActivePage(1); // createPartControl selects page 0 only when no page is selected yet
        }
    }

    /** Shows the Overview page, as a click on its tab would ({@code setActivePage} is protected). */
    public void showOverview() {
        setActivePage(1);
    }

    /** A change on the Overview page, which the text page does not hold (a manifest's form has such). */
    public void changeOverview() {
        overviewChanged = true;
        firePropertyChange(PROP_DIRTY);
    }

    @Override
    public boolean isDirty() {
        return overviewChanged || super.isDirty();
    }

    @Override
    public void doSave(IProgressMonitor monitor) {
        if (getEditorInput().getName().startsWith("failsave")) {
            return; // as the plug-in manifest editor, whose failed save only the Error Log shows
        }
        source.doSave(monitor);
        overviewChanged = false;
        firePropertyChange(PROP_DIRTY);
    }

    @Override
    public void doSaveAs() {
        // not needed by the tests
    }

    @Override
    public boolean isSaveAsAllowed() {
        return false;
    }
}
