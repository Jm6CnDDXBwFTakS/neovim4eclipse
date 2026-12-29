// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.editor;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.eclipse.e4.ui.model.application.ui.MElementContainer;
import org.eclipse.e4.ui.model.application.ui.MGenericTile;
import org.eclipse.e4.ui.model.application.ui.MUIElement;
import org.eclipse.e4.ui.model.application.ui.advanced.MArea;
import org.eclipse.e4.ui.model.application.ui.basic.MCompositePart;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.basic.MPartStack;
import org.eclipse.e4.ui.model.application.ui.basic.MStackElement;
import org.eclipse.e4.ui.workbench.IPresentationEngine;
import org.eclipse.e4.ui.workbench.modeling.EModelService;
import org.eclipse.e4.ui.workbench.modeling.EPartService;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.handlers.IHandlerService;
import org.eclipse.ui.texteditor.ITextEditor;

import io.github.jm6cnddxbwftaks.neovim4eclipse.util.CellMetrics;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TabNavigation;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WindowCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.WindowLayout;

/**
 * Vim's windows as Eclipse editors: {@code :split} puts an editor into a new editor stack beside
 * the current one, {@code Ctrl-W l} activates the editor to the right, {@code :only} gathers every
 * editor into one stack again (docs/design/SPLITS.md). Neovim decides what a command means
 * ({@link WindowCommand}); this class does it to Eclipse's editor area.
 *
 * <h2>Background: the editor area as a model</h2>
 * Since Eclipse 4 the workbench is described by an application model ({@code EditorTabs} has the
 * basics). The editor area is an {@link MArea}, a sash container: its children are laid out side
 * by side or one above the other ({@link MGenericTile#isHorizontal()}), each child an editor stack
 * ({@link MPartStack}, a row of tabs) or another sash container. Dragging an editor's tab to the
 * edge of the area makes a new stack there; Eclipse's {@link EModelService} does the same in code:
 * {@code insert(newStack, beside, EModelService.RIGHT_OF, 0.5f)} puts a stack beside another,
 * {@code move(part, stack)} moves an editor into it. Each child's share of the space is its
 * {@code containerData}, a weight such as {@code "5000"}: set them, and the sashes move. An emptied
 * stack removes itself, so closing a split's last editor gives its space back.
 *
 * <p>So the area is a tree of rows and columns, as Vim's windows are, and each stack's selected
 * editor is one window. {@link WindowLayout} answers the questions on that tree (which window is to
 * the right, what the new sizes are); this class draws the tree from the model ({@link Picture})
 * and applies the answer.
 *
 * <p><b>Eclipse's own split halves</b> (<i>Window &gt; Editor &gt; Toggle Split Editor</i>, when the
 * hidden preference gives it back to Eclipse, or from a workspace that had them): the stack shows a
 * composite part with the two halves in a sash container of its own. They are windows here too, so
 * {@code Ctrl-W j}, {@code Ctrl-W +} and {@code :only} work on them; {@code Ctrl-W x} and
 * {@code Ctrl-W r}, which move editors between stacks, do not.
 *
 * <p>UI thread only.
 */
final class EditorSplits {

    private static final Logger LOG = Logger.getLogger(EditorSplits.class.getName());

    /** Window &gt; Editor &gt; Clone: a second editor on the same file, with the caret and scroll copied. */
    static final String CLONE_COMMAND = "org.eclipse.ui.window.newEditor";

    /**
     * The tag Eclipse gives its editor stacks ({@code PartStackUtil.EDITOR_STACK_TAG}, internal):
     * a stack made here gets it too, so Eclipse treats it as one of its own (tab style, the rule
     * that keeps the last editor stack).
     */
    static final String EDITOR_STACK_TAG = "EditorStack";

    /** The editor active before the current one, for {@code Ctrl-W p}; weak, so a closed one goes. */
    private static WeakReference<IEditorPart> previous = new WeakReference<>(null);
    private static WeakReference<IEditorPart> last = new WeakReference<>(null);

    private EditorSplits() {
    }

    /**
     * An editor became the active one ({@code EditorAttachManager}'s part listener), so the one
     * before it is {@code Ctrl-W p}'s.
     */
    static void activated(IEditorPart part) {
        if (part != null && part != last.get()) {
            previous = last;
            last = new WeakReference<>(part);
        }
    }

    /**
     * An editor opened ({@code EditorAttachManager}'s part listener). When it is the new one of
     * Eclipse's split halves, however they were made (Toggle Split Editor through this plug-in's
     * handler or Eclipse's own, another plug-in setting the split tag), the active editor gets the
     * keyboard focus once Eclipse is done, unless a view has it
     * ({@link EclipseFileCommands#focusActiveEditor}). On macOS the first half stays active and the
     * new one only opens, which leaves the focus on no control: a click was needed before typing.
     * Joining the halves keeps the focus on macOS, so only an opened half needs this.
     */
    static void opened(IEditorPart part) {
        Display display = Display.getCurrent();
        if (part == null || display == null) {
            return;
        }
        IWorkbenchPage page = part.getSite().getPage();
        // Asked once Eclipse is done: the splitter add-on puts the half in place as it opens.
        display.asyncExec(() -> {
            if (isHalf(part)) {
                EclipseFileCommands.focusActiveEditor(page);
            }
        });
    }

    /** Whether an editor is one of Eclipse's split halves: inside a composite part, in its stack. */
    private static boolean isHalf(IEditorPart part) {
        MPart model = part.getSite().getService(MPart.class);
        for (MUIElement at = model == null ? null : parentOf(model); at != null && !(at instanceof MPartStack);
                at = parentOf(at)) {
            if (at instanceof MCompositePart) {
                return true;
            }
        }
        return false;
    }

    /**
     * Carries out {@code command}, typed in {@code editor}. A command that cannot be carried out
     * says why, shown by Neovim (ui2) as Vim shows an error.
     */
    static void run(ITextEditor editor, WindowCommand command) {
        run(Origin.of(editor), command);
    }

    /**
     * The editor a window command was typed in, as the commands need it: a text editor
     * ({@link #of}), or a page editor shown from a window of the editing Neovim, which has no
     * text but is an editor of the layout all the same ({@code :new} beside it, {@code Ctrl-W l}
     * from it, its stack sized). Every call is on the UI thread.
     */
    interface Origin {
        /** The editor's part in the layout (a multi-page editor's, for its text page). */
        IEditorPart part();

        /** Shows Vim's error for a command that could not be carried out, where the user typed it. */
        void error(String message);

        /** The cursor in display pixels, whose row or column {@code Ctrl-W h j k l} keep. */
        Point cursor();

        /** The widget the editor shows its text or grid in, whose line and character sizes {@code Ctrl-W +} counts in. */
        Canvas canvas();

        /** {@code :new}: a new untitled editor, in this editor's project. */
        void newUntitled();

        /** The folder a relative file name is taken from ({@code :vsplit b.txt}). */
        Path folder();

        /** {@code :tabclose} of this editor's own tab. */
        void closeSelf(boolean force);

        /** A text editor as the origin: its part, its messages, its caret, its project. */
        static Origin of(ITextEditor editor) {
            return new Origin() {
                @Override public IEditorPart part() { return EditorAttachManager.getInstance().workbenchPartOf(editor); }
                @Override public void error(String message) { HostCommands.showError(editor, message); }
                @Override public Point cursor() { return caretOnScreen(editor); }
                @Override public Canvas canvas() { return (StyledText) editor.getAdapter(Control.class); }
                @Override public void newUntitled() { EclipseFileCommands.newUntitled(editor); }
                @Override public Path folder() { return EclipseFileCommands.windowFolder(editor); }
                @Override public void closeSelf(boolean force) { EclipseFileCommands.close(editor, force); }
                @Override public String toString() { return String.valueOf(editor); }
            };
        }
    }

    /**
     * Carries out {@code command}, typed in {@code origin}. A command that cannot be carried out
     * says why where it was typed, as Vim shows an error.
     */
    static void run(Origin origin, WindowCommand command) {
        if (command == null) {
            origin.error("window: not a window command");
            return;
        }
        IEditorPart part = origin.part();
        LOG.fine(() -> "Window command " + command + " typed in " + origin + " (part " + part + ")");
        try {
            switch (command.action()) {
                case SPLIT -> split(origin, part, command);
                case ONLY -> only(part);
                case FOCUS -> focus(origin, part, command);
                case SIZE -> size(origin, part, command);
                case EXCHANGE -> exchange(origin, part, command.count());
                case ROTATE -> rotate(origin, part, command.key() == 'r', command.count());
                case TAB -> tab(origin, part, command);
                case TO_TAB -> toTab(origin, part);
                case TAB_CLOSE -> tabClose(origin, part, command);
                case TAB_ONLY -> tabOnly(origin, part, command);
                case TAB_GO -> EditorTabs.go(part, origin::error, command.key(), command.count());
            }
        } catch (IllegalStateException e) {
            origin.error(e.getMessage()); // Vim's own error (E443)
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Window command " + command + " failed", e);
            origin.error("Window command failed: "
                    + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    /** Whether the editor area shows more than one editor: a split, of either kind. */
    static boolean isSplit(IEditorPart part) {
        Picture picture = Picture.of(part);
        return picture != null && WindowLayout.windows(picture.root).size() > 1;
    }

    // ---- :split, :vsplit, :new, :sbuffer, Ctrl-W s, v, n, ^, f ----

    /**
     * Opens the split's editor (a clone of this one, another file, or an untitled one) and moves it
     * into a new stack on the given side of this editor's stack, as dragging its tab there would.
     * Vim's new window takes half of the current one: so does the new stack. The new editor is the
     * active one, and Neovim attaches to it, with a window of its own.
     */
    private static void split(Origin origin, IEditorPart from, WindowCommand command) {
        IWorkbenchPage page = from.getSite().getPage();
        MPart fromPart = from.getSite().getService(MPart.class);
        MPartStack fromStack = stackOf(fromPart);
        EModelService models = from.getSite().getService(EModelService.class);
        if (fromStack == null || models == null) {
            origin.error("Cannot split: this editor is not in an editor stack");
            return;
        }
        MStackElement fromTab = fromStack.getSelectedElement(); // the editor, or Eclipse's halves around it
        IEditorPart opened = openFor(origin, from, command);
        if (opened == null || opened == from) {
            return; // not opened: the reason is shown already
        }
        intoNewStack(from, fromStack, fromTab, opened, side(command.where()));
        page.activate(opened);
        opened.setFocus();
    }

    /**
     * Moves {@code opened}, an editor just opened in {@code from}'s stack, into a new stack on
     * {@code side} of that stack ({@link EModelService#BELOW} and its like), taking half of it, as
     * dragging its tab there would. {@code fromTab} stays in front in the old stack. Returns whether
     * it moved: not when {@code from} is in no editor stack. Used by {@link #split} and by the page
     * editors, which open below the code as Vim's {@code :help} does.
     */
    static boolean intoNewStack(IEditorPart from, IEditorPart opened, int side) {
        MPart fromPart = from.getSite().getService(MPart.class);
        MPartStack fromStack = stackOf(fromPart);
        if (fromStack == null) {
            return false;
        }
        // The tab that holds from: not the stack's selected one, which opening the new editor in
        // this stack made the new editor (split() takes it before opening instead).
        intoNewStack(from, fromStack, tabOf(fromStack, fromPart), opened, side);
        return true;
    }

    /** The child of {@code stack} that holds {@code element} (itself, or Eclipse's halves around it), or {@code null}. */
    private static MStackElement tabOf(MPartStack stack, MUIElement element) {
        MUIElement at = element;
        while (at != null && (Object) at.getParent() != stack) {
            at = at.getParent();
        }
        return at instanceof MStackElement tab ? tab : null;
    }

    private static void intoNewStack(IEditorPart from, MPartStack fromStack, MStackElement fromTab, IEditorPart opened,
            int side) {
        EModelService models = from.getSite().getService(EModelService.class);
        MPart openedPart = opened.getSite().getService(MPart.class);
        Shell shell = from.getSite().getShell();
        shell.setRedraw(false); // one redraw for the new stack, not one per step
        try {
            MPartStack stack = models.createModelElement(MPartStack.class);
            stack.getTags().add(EDITOR_STACK_TAG);
            models.insert(stack, fromStack, side, 0.5f);
            models.move(openedPart, stack);
            stack.setSelectedElement(openedPart);
            if (fromTab != null && fromStack.getChildren().contains(fromTab)) {
                fromStack.setSelectedElement(fromTab); // the editor split from stays in front in its stack
            }
        } finally {
            shell.setRedraw(true);
        }
    }

    /**
     * Moves {@code opened} into the stack {@code anchor} is in, as a tab in front, unless it is
     * there already. Returns whether {@code anchor} is in a stack. Example: {@code :messages} while
     * the help editor is open joins it in its stack below the code.
     */
    static boolean intoStackOf(IEditorPart anchor, IEditorPart opened) {
        MPartStack stack = stackOf(anchor.getSite().getService(MPart.class));
        MPart openedPart = opened.getSite().getService(MPart.class);
        EModelService models = anchor.getSite().getService(EModelService.class);
        if (stack == null || openedPart == null || models == null) {
            return false;
        }
        if (stackOf(openedPart) != stack) {
            models.move(openedPart, stack);
        }
        stack.setSelectedElement(openedPart);
        return true;
    }

    /** {@link EModelService}'s side for a split's {@link WindowCommand.Where}. */
    static int side(WindowCommand.Where where) {
        return switch (where) {
            case ABOVE -> EModelService.ABOVE;
            case BELOW -> EModelService.BELOW;
            case LEFT -> EModelService.LEFT_OF;
            case RIGHT -> EModelService.RIGHT_OF;
        };
    }

    /**
     * The new editor of a split, or {@code null} with the reason shown. It opens in this editor's
     * stack, and {@link #split} then moves it.
     *
     * <ul>
     *   <li>The same file: <i>Window &gt; Editor &gt; Clone</i>, which copies the caret and the
     *       scroll position, as Vim's new window starts where the old one is. Neovim then takes the
     *       caret as the cursor of the clone's own window (two windows on one buffer).</li>
     *   <li>Another file: a new editor even when one has it open already (Eclipse's
     *       {@code MATCH_NONE}), since a Vim window of its own is what was asked for. A file that
     *       does not exist opens as a new one, saved by the first {@code :w}, as for {@code :e}.</li>
     *   <li>{@code :new}: a new untitled editor, as {@code :enew} opens.</li>
     * </ul>
     */
    private static IEditorPart openFor(Origin origin, IEditorPart from, WindowCommand command) {
        IWorkbenchPage page = from.getSite().getPage();
        switch (command.target()) {
            case SAME -> {
                try {
                    from.getSite().getService(IHandlerService.class).executeCommand(CLONE_COMMAND, null);
                } catch (Exception e) {
                    LOG.log(Level.WARNING, "Clone failed", e);
                    origin.error("Cannot split: Window > Editor > Clone failed");
                    return null;
                }
            }
            case NEW -> origin.newUntitled();
            case FILE -> {
                // Usually a full path already: Neovim expanded the name as its own :split would.
                Path home = Path.of(System.getProperty("user.home"));
                Path folder = origin.folder();
                Path file = EditPath.resolve(command.file(), home, folder);
                if (file == null) {
                    origin.error("Can't find file \"" + command.file() + "\"");
                    return null;
                }
                String shown = EditPath.shown(file, home, folder);
                // First: Java calls a Windows device missing, which would open it as a new file.
                String refused = WritePlace.whyNotOpened(file, shown);
                if (refused != null) {
                    origin.error(refused);
                    return null;
                }
                // A link to a missing file is missing too, as for :e.
                if (!WritePlace.of(file).exists()) {
                    return NewFiles.open(page, file, shown, IWorkbenchPage.MATCH_NONE);
                }
                return EclipseFileCommands.open(page, file, IWorkbenchPage.MATCH_NONE);
            }
        }
        return page.getActiveEditor();
    }

    // ---- :tabedit, :tabnew, :tab split, Ctrl-W T, :tabclose 2 ----

    /**
     * Vim's tab pages are Eclipse's editor tabs here: {@code :tabedit b.txt} opens b.txt as a new
     * editor tab of this stack, as {@link #openFor} opens a split's editor (a new one even when an
     * editor has the file open, as a tab page of its own would show it), and leaves it there.
     */
    private static void tab(Origin origin, IEditorPart from, WindowCommand command) {
        IEditorPart opened = openFor(origin, from, command);
        if (opened != null && opened != from) {
            activate(from.getSite().getPage(), opened);
        }
    }

    /**
     * Vim's {@code Ctrl-W T}, which moves a window into a tab page of its own: this editor leaves
     * its split, as a tab of the first other stack on screen (top left), and stays the active one.
     * Alone on screen it is a tab already, and nothing changes.
     */
    private static void toTab(Origin origin, IEditorPart part) {
        Picture picture = Picture.of(part);
        if (picture == null || picture.current < 0) {
            return;
        }
        MPartStack own = picture.stackOf(picture.current);
        if (own == null) {
            origin.error("Eclipse's split halves cannot move to another stack");
            return;
        }
        MPartStack target = null;
        for (WindowLayout.Window window : WindowLayout.windows(picture.root)) {
            MPartStack stack = picture.stackOf(window.id());
            if (stack != null && stack != own) {
                target = stack;
                break;
            }
        }
        if (target == null) {
            return;
        }
        EModelService models = part.getSite().getService(EModelService.class);
        moveTabs(part, models, List.of(own), List.of(target));
        activate(part.getSite().getPage(), part);
    }

    /**
     * {@code :tabclose 2}, {@code :tabclose $}, {@code :tabclose +}: closes that editor tab of this
     * stack, counted as {@code :tabnext} counts them ({@link TabNavigation#closeTarget}). Eclipse
     * asks about its changes, unless {@code !} or an editor that stays open shows the same
     * document ({@link EclipseFileCommands#isKeptByAnotherEditor}; this editor's own tab goes
     * through {@link EclipseFileCommands#close}).
     */
    private static void tabClose(Origin origin, IEditorPart part, WindowCommand command) {
        MPartStack stack = stackOf(part.getSite().getService(MPart.class));
        if (stack == null) {
            return;
        }
        List<MPart> tabs = EditorTabs.visibleParts(stack);
        int index = tabs.indexOf(stack.getSelectedElement());
        int target = TabNavigation.closeTarget(command.key(), command.count(), index, tabs.size());
        if (target < 0) {
            origin.error("E16: Invalid range");
            return;
        }
        if (target == index) {
            origin.closeSelf(command.force());
            return;
        }
        IWorkbenchPage page = part.getSite().getPage();
        List<IEditorPart> closing = madeEditorsOf(page, partsOf(part, tabs.get(target)));
        if (closing.isEmpty()) {
            if (!isUnmade(tabs.get(target))) {
                origin.error("Cannot close that tab: it is not an editor");
                return;
            }
            closeUnmade(part, List.of(tabs.get(target)));
            return;
        }
        closeAsking(page, closing, command.force());
    }

    /**
     * Closes {@code closing} (the editors of one tab or several), asking once about the changes
     * that would be lost, unless {@code force}; an editor whose document an editor that stays open
     * shows too closes without a question ({@link EclipseFileCommands#isKeptByAnotherEditor}).
     */
    private static void closeAsking(IWorkbenchPage page, List<IEditorPart> closing, boolean force) {
        List<IEditorReference> unasked = new ArrayList<>();
        List<IEditorReference> asked = new ArrayList<>();
        for (IEditorPart other : closing) {
            boolean kept = force || EclipseFileCommands.isKeptByAnotherEditor(page, other, closing);
            (kept ? unasked : asked).add((IEditorReference) page.getReference(other));
        }
        if (!unasked.isEmpty()) {
            page.closeEditors(unasked.toArray(IEditorReference[]::new), false);
        }
        if (!asked.isEmpty()) {
            page.closeEditors(asked.toArray(IEditorReference[]::new), true); // one question for all
        }
    }

    /**
     * {@code :tabonly}, {@code :tabonly 2}: the other editor tabs of this stack close, as Eclipse's
     * <i>Close Others</i> closes them, and the one named stays, in front. Splits in other stacks
     * stay: Vim's tab pages are the editor tabs of one stack here.
     *
     * <p><b>Nothing is lost without a question.</b> Vim keeps the buffers of the tab pages
     * {@code :tabonly} closes ({@code 'hidden'}); Eclipse cannot keep unsaved changes without an
     * editor, so it asks about them, once for all, as when several editors close together
     * ({@code IWorkbenchPage.closeEditors}). It does not ask about a plain text editor whose
     * document an editor that stays open shows too (a clone of the tab that stays, a split): the
     * changes stay there. Two clones that both close keep nothing, so they are asked about
     * ({@link EclipseFileCommands#isKeptByAnotherEditor}). {@code :tabonly!}, which would discard
     * them all at once, is refused in Neovim.
     */
    private static void tabOnly(Origin origin, IEditorPart part, WindowCommand command) {
        MPartStack stack = stackOf(part.getSite().getService(MPart.class));
        if (stack == null) {
            return;
        }
        List<MPart> tabs = EditorTabs.visibleParts(stack);
        int index = tabs.indexOf(stack.getSelectedElement());
        int keep = command.key() == '.' ? index
                : TabNavigation.closeTarget(command.key(), command.count(), index, tabs.size());
        if (keep < 0) {
            origin.error("E16: Invalid range");
            return;
        }
        IWorkbenchPage page = part.getSite().getPage();
        List<IEditorPart> closing = new ArrayList<>();
        List<MPart> unmade = new ArrayList<>();
        for (int i = 0; i < tabs.size(); i++) {
            if (i != keep) {
                List<IEditorPart> editors = madeEditorsOf(page, partsOf(part, tabs.get(i))); // both halves too
                if (!editors.isEmpty()) {
                    closing.addAll(editors);
                } else if (isUnmade(tabs.get(i))) {
                    unmade.add(tabs.get(i));
                } // else a part that is not an editor (another plug-in's): it stays, unasked about
            }
        }
        // Taken before the close: with :tabonly 2 this editor closes too, and its site's services go.
        EPartService parts = part.getSite().getService(EPartService.class);
        MPart keeper = keep == index ? null : partsOf(part, tabs.get(keep)).get(0);
        closeUnmade(part, unmade);
        closeAsking(page, closing, false);
        if (keep == index) {
            activate(page, part); // this editor, also when it is one of Eclipse's halves
        } else {
            parts.activate(keeper, true); // made now if it never was
            if (page.getActiveEditor() != null) {
                page.getActiveEditor().setFocus();
            }
        }
    }

    /** A tab's editor parts: the tab itself, or for Eclipse's split halves the halves. */
    private static List<MPart> partsOf(IEditorPart part, MPart tab) {
        EModelService models = part.getSite().getService(EModelService.class);
        return models.findElements(tab, null, MPart.class, null).stream()
                .filter(p -> !(p instanceof MCompositePart)).toList();
    }

    /**
     * Whether a tab's part was never made: Eclipse makes it when the tab is first shown, and until
     * then it has no object behind it. A part with one that is no Eclipse editor (a plug-in's own
     * part in the editor area) is not taken away unasked: it may hold changes of its own.
     */
    private static boolean isUnmade(MPart tab) {
        return tab.getObject() == null;
    }

    /**
     * Closes tabs whose editors Eclipse has not made yet (Eclipse makes an editor when its tab is
     * first shown; a workspace restored at the start has many such tabs). Such an editor holds no
     * changes, so there is nothing to ask about, and making it only to close it would cost what
     * opening it does (a Java editor's parsing): its model part is taken away instead
     * ({@code EPartService.hidePart}), which Eclipse's workbench page follows.
     */
    private static void closeUnmade(IEditorPart part, List<MPart> tabs) {
        EPartService parts = part.getSite().getService(EPartService.class);
        for (MPart tab : tabs) {
            parts.hidePart(tab, true);
        }
    }

    /**
     * The editors, among those Eclipse has made, whose model parts are {@code parts}: one for a tab,
     * two for a tab holding Eclipse's split halves.
     */
    private static List<IEditorPart> madeEditorsOf(IWorkbenchPage page, List<MPart> parts) {
        List<IEditorPart> found = new ArrayList<>();
        for (IEditorReference reference : page.getEditorReferences()) {
            IEditorPart editor = reference.getEditor(false);
            if (editor != null && parts.contains(editor.getSite().getService(MPart.class))) {
                found.add(editor);
            }
        }
        return found;
    }

    // ---- :only, Ctrl-W o ----

    /**
     * Vim's {@code :only}: this editor alone on screen. Nothing is closed, since an Eclipse editor
     * may hold changes no Vim window would lose: the other stacks' editors become tabs of this
     * editor's stack (their emptied stacks go away), and Eclipse's split halves are joined again.
     */
    static void only(IEditorPart part) {
        MPart current = part.getSite().getService(MPart.class);
        MPartStack keep = stackOf(current);
        EModelService models = part.getSite().getService(EModelService.class);
        MArea area = areaOf(current);
        if (keep == null || models == null || area == null) {
            return;
        }
        Shell shell = part.getSite().getShell();
        shell.setRedraw(false);
        try {
            MStackElement tab = keep.getSelectedElement();
            for (MPartStack stack : models.findElements(area, null, MPartStack.class, null)) {
                if (stack != keep) {
                    for (MStackElement element : List.copyOf(stack.getChildren())) {
                        models.move(element, keep);
                    }
                }
            }
            for (MPart split : models.findElements(area, null, MPart.class, null)) {
                // Eclipse's Toggle Split Editor turned off, as its own handler does it: by the tags.
                split.getTags().remove(IPresentationEngine.SPLIT_HORIZONTAL);
                split.getTags().remove(IPresentationEngine.SPLIT_VERTICAL);
            }
            if (tab != null && keep.getChildren().contains(tab)) {
                keep.setSelectedElement(tab);
            }
        } finally {
            shell.setRedraw(true);
        }
        // Joining the halves may have closed the active one.
        EclipseFileCommands.focusActiveEditor(part.getSite().getPage());
    }

    // ---- Ctrl-W h j k l w W t b p ----

    private static void focus(Origin origin, IEditorPart part, WindowCommand command) {
        focusFrom(part, command.key(), command.count(), origin.cursor());
    }

    /**
     * {@code Ctrl-W key} from {@code part}, which may be a page editor ({@code NeovimPageEditor}:
     * its window is alone in its tabpage, as a code editor's is): the same rule as from a code
     * editor ({@link WindowLayout#focus}), with {@code caret}, in display pixels, as the point
     * whose row or column {@code h j k l} keep. Example: {@code Ctrl-W k} from the help editor
     * below the code goes to the code's editor.
     */
    static void focusFrom(IEditorPart part, char key, int count, Point caret) {
        Picture picture = Picture.of(part);
        if (picture == null || picture.current < 0) {
            return;
        }
        IEditorPart before = previous.get();
        int previousId = before == null ? -1 : picture.idOf(before);
        int target = WindowLayout.focus(picture.root, picture.current, previousId, key, count, caret.x, caret.y);
        // Each step, for a report when Ctrl-W goes elsewhere than expected (the UI tests show it).
        LOG.fine(() -> "Ctrl-W " + key + " from window " + picture.current + " " + picture.editors
                + " in " + picture.root + ", caret " + caret + ": window " + target);
        if (target != picture.current) {
            IEditorPart next = picture.editors.get(target);
            part.getSite().getPage().activate(next);
            next.setFocus();
        }
    }

    /** The caret's place in display pixels, which {@code Ctrl-W l} keeps the row of. */
    private static Point caretOnScreen(ITextEditor editor) {
        StyledText text = (StyledText) editor.getAdapter(Control.class);
        if (text == null || text.isDisposed()) {
            return new Point(0, 0);
        }
        Point at = text.getLocationAtOffset(text.getCaretOffset());
        return text.toDisplay(at.x, at.y + text.getLineHeight() / 2);
    }

    // ---- Ctrl-W = + - < > _ |, :resize ----

    private static void size(Origin origin, IEditorPart part, WindowCommand command) {
        Picture picture = Picture.of(part);
        Canvas text = origin.canvas();
        if (picture == null || picture.current < 0 || text == null || text.isDisposed()) {
            return;
        }
        Rectangle area = text.getClientArea();
        // A page's grid cells, not its canvas's own font; a text editor's text font, its columns measured.
        CellMetrics cells = OverlayFrame.cells(text);
        // Neovim's columns are counted inside a text widget's margins (ViewportFollower.cells).
        int margins = text instanceof StyledText styled ? styled.getLeftMargin() + styled.getRightMargin() : 0;
        WindowLayout.Metrics metrics = new WindowLayout.Metrics(cells, area.height, area.width - margins);
        boolean heights = "+-_".indexOf(command.key()) >= 0;
        // A window keeps one line (or character) of text, with its tab row and rulers around it.
        WindowLayout.Rect window = picture.boundsOf(picture.current);
        int minimum = heights ? cells.lineHeight() + Math.max(0, window.height() - area.height)
                : cells.holding(1) + margins + Math.max(0, window.width() - area.width);
        for (WindowLayout.Sizes sizes : WindowLayout.resize(picture.root, picture.current, command.key(),
                command.count(), metrics, minimum)) {
            List<MUIElement> children = picture.groupChildren.get(sizes.group());
            WindowLayout.Group group = (WindowLayout.Group) WindowLayout.find(picture.root, sizes.group());
            int[] before = group.children().stream()
                    .mapToInt(n -> group.sideBySide() ? n.bounds().width() : n.bounds().height()).toArray();
            int[] weights = WindowLayout.weights(sizes.sizes(), before,
                    children.stream().mapToInt(EditorSplits::weightOf).toArray());
            for (int i = 0; i < children.size(); i++) {
                children.get(i).setContainerData(String.valueOf(weights[i]));
            }
        }
    }

    /** An element's weight in its sash container ({@code containerData}), or -1 when it has none. */
    private static int weightOf(MUIElement element) {
        try {
            return element.getContainerData() == null ? -1 : Integer.parseInt(element.getContainerData().trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ---- Ctrl-W x, r, R ----

    /**
     * Vim's {@code Ctrl-W x}: this editor and the next one in its row or column change places; the
     * cursor stays where it was on screen, so the other editor is then the active one, as in Vim.
     */
    private static void exchange(Origin origin, IEditorPart part, int count) {
        Picture picture = Picture.of(part);
        if (picture == null || picture.current < 0) {
            return;
        }
        int other = WindowLayout.exchangeWith(picture.root, picture.current, count);
        if (other < 0) {
            return; // nothing to swap with, as in Vim
        }
        MPartStack here = picture.stackOf(picture.current);
        MPartStack there = picture.stackOf(other);
        if (here == null || there == null) {
            origin.error("Eclipse's split halves cannot change places");
            return;
        }
        EModelService models = part.getSite().getService(EModelService.class);
        moveTabs(part, models, List.of(here, there), List.of(there, here));
        activate(part.getSite().getPage(), picture.editors.get(other));
    }

    /** Vim's {@code Ctrl-W r} and {@code R}: the editors of this row or column move one place on. */
    private static void rotate(Origin origin, IEditorPart part, boolean down, int count) {
        Picture picture = Picture.of(part);
        if (picture == null || picture.current < 0) {
            return;
        }
        List<Integer> order = WindowLayout.rotated(picture.root, picture.current, down, count);
        if (order.isEmpty()) {
            return;
        }
        // Position i of the row gets the editor of window order[i].
        List<MPartStack> places = new ArrayList<>();
        List<MPartStack> from = new ArrayList<>();
        WindowLayout.Group parent = WindowLayout.parentOf(picture.root, picture.current);
        for (int i = 0; i < order.size(); i++) {
            MPartStack place = picture.stackOf(((WindowLayout.Window) parent.children().get(i)).id());
            MPartStack source = picture.stackOf(order.get(i));
            if (place == null || source == null) {
                origin.error("Eclipse's split halves cannot change places");
                return;
            }
            places.add(place);
            from.add(source);
        }
        EModelService models = part.getSite().getService(EModelService.class);
        moveTabs(part, models, from, places);
        activate(part.getSite().getPage(), part); // the cursor stays with its window, as in Vim
    }

    /**
     * Moves the front tab of each stack in {@code from} to the stack at the same place in
     * {@code to}, where it becomes the front tab. All tabs are taken first, so a stack can give
     * its tab and get another in the same step.
     */
    private static void moveTabs(IEditorPart part, EModelService models, List<MPartStack> from, List<MPartStack> to) {
        List<MStackElement> tabs = from.stream().map(MPartStack::getSelectedElement).toList();
        Shell shell = part.getSite().getShell();
        shell.setRedraw(false);
        try {
            for (int i = 0; i < tabs.size(); i++) {
                if (tabs.get(i) != null && from.get(i) != to.get(i)) {
                    models.move(tabs.get(i), to.get(i));
                }
            }
            for (int i = 0; i < tabs.size(); i++) {
                if (tabs.get(i) != null) {
                    to.get(i).setSelectedElement(tabs.get(i));
                }
            }
        } finally {
            shell.setRedraw(true);
        }
    }

    private static void activate(IWorkbenchPage page, IEditorPart editor) {
        page.activate(editor);
        editor.setFocus();
    }

    // ---- The model ----

    /** The editor stack an editor is in: its parent, or the stack around Eclipse's split halves. */
    static MPartStack stackOf(MUIElement element) {
        for (MUIElement at = element; at != null; at = parentOf(at)) {
            if (at instanceof MPartStack stack) {
                return stack;
            }
        }
        return null;
    }

    /** The editor area an editor is in, or {@code null} (an editor dragged out of it). */
    static MArea areaOf(MUIElement element) {
        for (MUIElement at = element; at != null; at = parentOf(at)) {
            if (at instanceof MArea area) {
                return area;
            }
        }
        return null;
    }

    /** The element's container; for a shared element shown through a placeholder, the placeholder's. */
    private static MUIElement parentOf(MUIElement element) {
        if (element.getParent() != null) {
            return element.getParent();
        }
        return element.getCurSharedRef() == null ? null : element.getCurSharedRef().getParent();
    }

    /** Where a part is on screen, in display pixels; {@code null} when it is not drawn. Tests report it too. */
    static WindowLayout.Rect onScreen(MPart part) {
        if (!(part.getWidget() instanceof Control control) || control.isDisposed() || !control.isVisible()) {
            return null;
        }
        Rectangle r = control.getParent() == null ? control.getBounds()
                : control.getDisplay().map(control.getParent(), null, control.getBounds());
        return r.width <= 0 || r.height <= 0 ? null : new WindowLayout.Rect(r.x, r.y, r.width, r.height);
    }

    /**
     * The editor area drawn as a {@link WindowLayout} tree, with each node's model element: what
     * the area shows now (each stack's front editor, the visible children of each sash container).
     */
    private static final class Picture {
        WindowLayout.Node root;
        /** The node id of the current editor, -1 if it is not on screen. */
        int current = -1;
        /** The editor of each window node. */
        final Map<Integer, IEditorPart> editors = new HashMap<>();
        /** The element whose {@code containerData} is each node's weight: a stack, a half, a sash container. */
        final Map<Integer, MUIElement> weighted = new HashMap<>();
        /** For each group node, its children's weighted elements, in order. */
        final Map<Integer, List<MUIElement>> groupChildren = new HashMap<>();
        private final Map<MPart, IEditorPart> partsToEditors = new IdentityHashMap<>();
        private int nextId;

        /** The picture of the editor area {@code part} is in, or {@code null} when it is in none. */
        static Picture of(IEditorPart part) {
            MPart current = part.getSite().getService(MPart.class);
            MArea area = current == null ? null : areaOf(current);
            if (area == null) {
                return null;
            }
            Picture picture = new Picture();
            for (IEditorReference reference : part.getSite().getPage().getEditorReferences()) {
                IEditorPart editor = reference.getEditor(false); // an editor never shown has no widgets
                MPart model = editor == null ? null : editor.getSite().getService(MPart.class);
                if (model != null) {
                    picture.partsToEditors.put(model, editor);
                }
            }
            picture.root = picture.node(area, area);
            if (picture.root == null) {
                return null;
            }
            picture.current = picture.idOf(part);
            return picture;
        }

        /** The node of {@code element}, whose weight is {@code weightedAs}'s; {@code null} if nothing shows. */
        private WindowLayout.Node node(MUIElement element, MUIElement weightedAs) {
            if (!element.isToBeRendered() || !element.isVisible()) {
                return null;
            }
            if (element instanceof MPartStack stack) {
                MStackElement front = stack.getSelectedElement();
                return front == null ? null : node(front, stack);
            }
            if (element instanceof MPart part && !(element instanceof MCompositePart)) {
                IEditorPart editor = partsToEditors.get(part);
                WindowLayout.Rect bounds = onScreen(part);
                if (editor == null || bounds == null) {
                    return null; // a view in the editor area, or an editor not drawn
                }
                int id = nextId++;
                editors.put(id, editor);
                weighted.put(id, weightedAs);
                return new WindowLayout.Window(id, bounds);
            }
            if (element instanceof MElementContainer<?> container) {
                int id = nextId++;
                List<WindowLayout.Node> children = new ArrayList<>();
                List<MUIElement> childElements = new ArrayList<>();
                for (MUIElement child : container.getChildren()) {
                    WindowLayout.Node node = node(child, child);
                    if (node != null) {
                        children.add(node);
                        childElements.add(child);
                    }
                }
                if (children.isEmpty()) {
                    return null;
                }
                boolean sideBySide = container instanceof MGenericTile<?> tile && tile.isHorizontal();
                weighted.put(id, weightedAs);
                groupChildren.put(id, childElements);
                return new WindowLayout.Group(id, sideBySide, children);
            }
            return null;
        }

        int idOf(IEditorPart editor) {
            for (Map.Entry<Integer, IEditorPart> entry : editors.entrySet()) {
                if (entry.getValue() == editor) {
                    return entry.getKey();
                }
            }
            return -1;
        }

        WindowLayout.Rect boundsOf(int window) {
            return WindowLayout.find(root, window).bounds();
        }

        /** The stack of a window that is a stack's front editor; {@code null} for one of Eclipse's halves. */
        MPartStack stackOf(int window) {
            return weighted.get(window) instanceof MPartStack stack ? stack : null;
        }
    }
}
