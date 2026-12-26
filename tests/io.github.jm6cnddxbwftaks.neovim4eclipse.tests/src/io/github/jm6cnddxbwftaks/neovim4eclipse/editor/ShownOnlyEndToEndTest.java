// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.type;
import static io.github.jm6cnddxbwftaks.neovim4eclipse.editor.UiTestSupport.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IStorage;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.IPersistableElement;
import org.eclipse.ui.IStorageEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;

/** An editor on a text that is no file, such as an old revision from a file's history. */
class ShownOnlyEndToEndTest extends EndToEndTestBase {

    private record Revision(String text) implements IStorage {
        @Override public InputStream getContents() {
            return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
        }

        @Override public IPath getFullPath() {
            return null;
        }

        @Override public String getName() {
            return "revision.txt";
        }

        @Override public boolean isReadOnly() {
            return true;
        }

        @Override public <A> A getAdapter(Class<A> type) {
            return null;
        }
    }

    private record Input(Revision revision) implements IStorageEditorInput {
        @Override public IStorage getStorage() {
            return revision;
        }

        @Override public boolean exists() {
            return true;
        }

        @Override public ImageDescriptor getImageDescriptor() {
            return null;
        }

        @Override public String getName() {
            return "revision.txt";
        }

        @Override public IPersistableElement getPersistable() {
            return null;
        }

        @Override public String getToolTipText() {
            return "revision.txt";
        }

        @Override public <A> A getAdapter(Class<A> type) {
            return null;
        }
    }

    @Test
    void neovimNeitherChangesNorSavesIt() throws Exception {
        ITextEditor shown = (ITextEditor) page().openEditor(new Input(new Revision("one\ntwo\n")), TEXT_EDITOR);
        try {
            waitForAttach(shown, "the revision");
            settle();
            type(widgetOf(shown), "dd");
            expectShown("E21");
            assertEquals("one\ntwo\n", documentOf(shown).get());
            assertFalse(shown.isDirty());
            runCommandLine(widgetOf(shown), "w");
            expectShown("Eclipse only shows revision.txt");
            runCommandLine(widgetOf(shown), "wq");
            settle();
            assertSame(shown, page().findEditor(shown.getEditorInput()), ":wq leaves it open: its write failed");
            runCommandLine(widgetOf(shown), "q");
            waitUntil(":q closes it", TIMEOUT_MS, () -> page().findEditor(shown.getEditorInput()) == null);
        } finally {
            page().closeEditor(shown, false); // the base class closes only the project's editor
        }
    }
}
