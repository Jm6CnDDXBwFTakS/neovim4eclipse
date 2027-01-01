// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.e4.ui.model.application.ui.MElementContainer;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.workbench.modeling.EPartService;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPartSite;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TabNavigation;

/**
 * Vim's tab commands ({@code gt}, {@code gT}, {@code :tabn}, {@code :tabp}, {@code :tabfirst},
 * {@code :tablast}) applied to the tabs of the editor area.
 *
 * <p><b>Background: the E4 model.</b> Since Eclipse 4, the workbench window is described by an
 * application model: an editor is an {@link MPart}, and a row of editor tabs is an
 * {@link MPartStack}, the {@link MElementContainer} that is its parent (Eclipse's two split halves are
 * inside one part, which is the tab: {@link EditorSplits#stackOf}). The children of that stack
 * are in the order the tabs are shown (including tabs the user dragged around), which is the order
 * Vim counts in. The model part of an editor is a service of its site
 * ({@code site.getService(MPart.class)}), and {@link EPartService} activates another part.
 *
 * <p>Only the tabs next to the current editor count: with a split editor area, {@code gt} stays
 * within the current half. The arithmetic is in {@link TabNavigation}. UI thread only.
 */
final class EditorTabs {

    private static final Logger LOG = Logger.getLogger(EditorTabs.class.getName());

    private EditorTabs() {
    }

    /**
     * Activates the tab that {@code action} with {@code count} leads to. When the tabs cannot be
     * found, says so in the status line: the command was taken from Neovim, so silence would look
     * like a key that does nothing.
     *
     * @return {@code false} if the tabs could not be found (nothing changed)
     */
    static boolean go(ITextEditor editor, TabNavigation.Action action, int count) {
        // A multi-page editor (e.g. the POM editor) is the tab; the attached text editor is a page in it.
        return go(EditorAttachManager.getInstance().workbenchPartOf(editor), message -> HostCommands.showError(editor, message),
                action, count);
    }

    /**
     * The same from any editor's tab {@code tab}, a page editor's too ({@code gt} in the messages
     * page), with {@code error} showing a failure where the command was typed.
     */
    static boolean go(IEditorPart tab, Consumer<String> error, TabNavigation.Action action, int count) {
        return go(tab, error, "Tab command " + action, (index, size) -> TabNavigation.target(action, index, size, count));
    }

    /**
     * {@code :tabnext $}, {@code :tabnext +2}: the tab named as after {@code :tabclose}
     * ({@link TabNavigation#closeTarget}), without wrapping; {@code E16} when there is none, as Vim.
     */
    static boolean go(IEditorPart tab, Consumer<String> error, char key, int count) {
        return go(tab, error, "Tab command to " + key + count, (index, size) -> {
            int target = TabNavigation.closeTarget(key, count, index, size);
            if (target < 0) {
                error.accept("E16: Invalid range");
            }
            return target;
        });
    }

    /** Activates the tab {@code targetOf} (this tab's index, the number of tabs) names; none when negative. */
    private static boolean go(IEditorPart tab, Consumer<String> error, String what, IntBinaryOperator targetOf) {
        try {
            IWorkbenchPartSite site = tab.getSite();
            MPart current = site.getService(MPart.class);
            EPartService partService = site.getService(EPartService.class);
            // Not simply the part's parent: for one of Eclipse's split halves (Toggle Split Editor) that
            // is the tab, which holds the two halves, and gt went back and forth between them.
            MPartStack stack = EditorSplits.stackOf(current);
            if (stack == null || partService == null) {
                LOG.fine("No E4 model for the editor's tab; tab command ignored");
                error.accept("Cannot switch tabs from this editor");
                return false;
            }
            List<MPart> tabs = visibleParts(stack);
            int index = tabs.indexOf(stack.getSelectedElement());
            int target = targetOf.applyAsInt(index, tabs.size());
            if (target >= 0 && target != index) {
                // Of two halves the first: Eclipse does not say which one was used last.
                partService.activate(EditorSplits.partsOf(tab, tabs.get(target)).get(0), true);
            }
            return true;
        } catch (Exception e) {
            LOG.log(Level.WARNING, what + " failed", e);
            error.accept("Switching tabs failed: " + e.getMessage());
            return false;
        }
    }

    /** The parts of a tab stack that have a tab: rendered and visible, in tab order. */
    static List<MPart> visibleParts(MElementContainer<? extends MUIElement> stack) {
        List<MPart> parts = new ArrayList<>();
        for (MUIElement child : stack.getChildren()) {
            if (child instanceof MPart part && part.isToBeRendered() && part.isVisible()) {
                parts.add(part);
            }
        }
        return parts;
    }
}
