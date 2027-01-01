// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.Test;

/**
 * What {@link EditorAttachManager} answers about the editor Neovim is attached to, and what it does there. The
 * commands and messages ask it instead of holding the editor's controller, so each answer must be right for the
 * attached editor, for another one, and while Neovim is attached to none.
 */
class AttachedEditorEndToEndTest extends EndToEndTestBase {

    private final EditorAttachManager manager = EditorAttachManager.getInstance();

    @Test
    void onlyTheEditorInFrontIsAttached() throws Exception {
        ITextEditor second = openOtherFile();

        assertSame(second, manager.attachedEditor());
        assertTrue(manager.isAttachedTo(second));
        assertTrue(manager.isNeovimModeOn(second));
        assertFalse(manager.isAttachedTo(editor), "open, but not the one Neovim has");
        assertFalse(manager.isNeovimModeOn(editor));
        assertFalse(manager.isAttachedTo(null), "no text editor in front, as with an image");

        assertFalse(manager.toggleNeovimMode(editor), "not that one's to switch");
        assertTrue(manager.isNeovimModeOn(second), "nor is the attached one switched in its place");
        assertFalse(manager.showMessage(editor, "for test.txt", false), "the caller shows it elsewhere");
    }

    @Test
    void itActsInTheAttachedEditor() {
        assertTrue(manager.toggleNeovimMode(editor));
        assertFalse(manager.isNeovimModeOn(editor), "Eclipse mode");
        assertTrue(manager.isAttachedTo(editor), "attached all the same");
        assertTrue(manager.toggleNeovimMode(editor));
        assertTrue(manager.isNeovimModeOn(editor));
        settle();

        assertTrue(manager.sendKey("x"));
        expectText("lpha\nbeta\ngamma\n");
        assertTrue(manager.showMessage(editor, "for test.txt", false));
    }

    @Test
    void afterADetachThereIsNone() {
        manager.detach();

        assertNull(manager.attachedEditor());
        assertFalse(manager.isAttachedTo(editor));
        assertFalse(manager.isNeovimModeOn(editor));
        assertFalse(manager.toggleNeovimMode(editor));
        assertFalse(manager.sendKey("x"));
        assertFalse(manager.showMessage(editor, "for nobody", true));
        settle();
        assertEquals("alpha\nbeta\ngamma\n", document.get());
    }
}
