// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Keeps {@code plugin.xml} in step with {@link VimCtrlKeys}. A missing handler or binding fails
 * silently at runtime (the key simply does nothing), so it is checked here instead.
 */
class PluginXmlConsistencyTest {

    private static Document load() throws Exception {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null) {
            File candidate = new File(dir, "plugins/io.github.jm6cnddxbwftaks.neovim4eclipse/plugin.xml");
            if (candidate.isFile()) {
                return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(candidate);
            }
            dir = dir.getParentFile();
        }
        throw new IllegalStateException("plugin.xml not found above " + System.getProperty("user.dir"));
    }

    /** The plug-in's folder, found the same way as {@link #load()}. */
    private static File pluginDir() {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null) {
            File candidate = new File(dir, "plugins/io.github.jm6cnddxbwftaks.neovim4eclipse");
            if (new File(candidate, "plugin.xml").isFile()) {
                return candidate;
            }
            dir = dir.getParentFile();
        }
        throw new IllegalStateException("plug-in folder not found above " + System.getProperty("user.dir"));
    }

    private static Element extension(Document doc, String point) {
        NodeList list = doc.getElementsByTagName("extension");
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            if (point.equals(e.getAttribute("point"))) {
                return e;
            }
        }
        throw new AssertionError("no extension point " + point);
    }

    private static Set<String> attributes(Element extension, String tag, String attribute) {
        Set<String> values = new HashSet<>();
        NodeList list = extension.getElementsByTagName(tag);
        for (int i = 0; i < list.getLength(); i++) {
            values.add(((Element) list.item(i)).getAttribute(attribute));
        }
        return values;
    }

    /**
     * Get Neovim has one name everywhere: the menu entry (here) and the buttons
     * ({@link GetNeovimText#LABEL}, on the preference page and the "Neovim not started" notice), so
     * the docs can name it once. Neither carries a version; the confirmation names it.
     */
    @Test
    void theMenuNamesGetNeovimAsTheButtonsDo() throws Exception {
        NodeList commands = extension(load(), "org.eclipse.ui.menus").getElementsByTagName("command");
        Set<String> labels = new HashSet<>();
        for (int i = 0; i < commands.getLength(); i++) {
            Element c = (Element) commands.item(i);
            if (c.getAttribute("commandId").endsWith(".commands.getNeovim")) {
                labels.add(c.getAttribute("label"));
            }
        }
        assertEquals(Set.of(GetNeovimText.LABEL), labels);
    }

    @Test
    void theWelcomeNamesTheToggleKeyThatPluginXmlBinds() throws Exception {
        assertEquals(Set.of(WelcomeNote.DEFAULT_TOGGLE_SEQUENCE), keySequencesOf(WelcomeNote.TOGGLE_COMMAND_ID),
                "WelcomeNote.DEFAULT_TOGGLE_SEQUENCE must be the toggle's binding in plugin.xml");
    }

    /** The toggle button's tooltip names the command, not a key, because plugin.xml binds none. */
    @Test
    void attachHasNoKeyBindingInPluginXml() throws Exception {
        assertEquals(Set.of(), keySequencesOf(ToggleButtonState.ATTACH_COMMAND_ID),
                "attach has no default key (ToggleNeovimModeHandler passes no default sequence)");
    }

    /**
     * Redo has Ctrl+Shift+Z on Windows while Neovim owns the keys, as Eclipse itself has it on
     * Linux: Eclipse's Windows key for Redo, Ctrl+Y, is Vim's in insert mode by default. Only on
     * Windows (the other systems have the key from Eclipse) and only in the plug-in's context
     * (Eclipse's keys elsewhere stay as they are).
     */
    @Test
    void redoIsBoundToCtrlShiftZOnWindowsOnlyInTheNeovimContext() throws Exception {
        NodeList list = extension(load(), "org.eclipse.ui.bindings").getElementsByTagName("key");
        int found = 0;
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            if ("org.eclipse.ui.edit.redo".equals(e.getAttribute("commandId"))) {
                found++;
                assertEquals("M1+M2+Z", e.getAttribute("sequence"));
                assertEquals("win32", e.getAttribute("platform"));
                assertEquals(VimCtrlKeys.NORMAL_CONTEXT_ID, e.getAttribute("contextId"));
            }
        }
        assertEquals(1, found);
        assertFalse(VimCtrlKeys.inInsertByDefault('z', false), "Ctrl+Z itself stays Eclipse's Undo");
        assertTrue(VimCtrlKeys.inInsertByDefault('y', false), "the reason for the binding");
    }

    private static Set<String> keySequencesOf(String commandId) throws Exception {
        NodeList list = extension(load(), "org.eclipse.ui.bindings").getElementsByTagName("key");
        Set<String> sequences = new HashSet<>();
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            if (commandId.equals(e.getAttribute("commandId"))) {
                sequences.add(e.getAttribute("sequence"));
            }
        }
        return sequences;
    }

    /**
     * The toggle button's two icons, which the handler sets in code (plugin.xml names only the
     * first), exist in both sizes; plugin.xml's icon is the color one.
     */
    @Test
    void theToggleButtonsIconsExistInBothSizes() throws Exception {
        File plugin = pluginDir();
        for (String icon : new String[] { ToggleButtonState.ICON_ON, ToggleButtonState.ICON_OFF }) {
            assertIcon(new File(plugin, icon), 16);
            assertIcon(new File(plugin, icon.replaceFirst("\\.png$", "@2x.png")), 32);
        }
        NodeList all = load().getElementsByTagName("command");
        Set<String> toggleIcons = new HashSet<>();
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            if (WelcomeNote.TOGGLE_COMMAND_ID.equals(e.getAttribute("commandId")) && !e.getAttribute("icon").isEmpty()) {
                toggleIcons.add(e.getAttribute("icon"));
            }
        }
        assertEquals(Set.of(ToggleButtonState.ICON_ON), toggleIcons);
    }

    /**
     * Every {@code icon="..."} in plugin.xml names a 16x16 PNG that exists, has a 32x32 {@code @2x}
     * twin for 200% screens, and lies in a folder that build.properties packages. A missing file or
     * folder fails silently at runtime: the button just shows no picture once installed.
     */
    @Test
    void everyIconExistsInBothSizesAndIsPackaged() throws Exception {
        File plugin = pluginDir();
        String binIncludes = Files.readString(new File(plugin, "build.properties").toPath());
        NodeList all = load().getElementsByTagName("*");
        int icons = 0;
        for (int i = 0; i < all.getLength(); i++) {
            String icon = ((Element) all.item(i)).getAttribute("icon");
            if (icon.isEmpty()) {
                continue;
            }
            icons++;
            assertIcon(new File(plugin, icon), 16);
            assertIcon(new File(plugin, icon.replaceFirst("\\.png$", "@2x.png")), 32);
            String folder = icon.substring(0, icon.indexOf('/') + 1);
            assertTrue(binIncludes.contains(folder), "build.properties bin.includes lacks " + folder);
        }
        assertTrue(icons > 0, "no icon= in plugin.xml (the toolbar button has one)");
    }

    private static void assertIcon(File file, int size) throws Exception {
        assertTrue(file.isFile(), "missing " + file);
        BufferedImage image = ImageIO.read(file);
        assertEquals(size + "x" + size, image.getWidth() + "x" + image.getHeight(), file.getName());
        assertTrue(image.getColorModel().hasAlpha(), file.getName() + " has no transparency");
    }

    @Test
    void everyCtrlKeyHasACommand() throws Exception {
        Set<String> commands = attributes(extension(load(), "org.eclipse.ui.commands"), "command", "id");
        for (char letter : VimCtrlKeys.LETTERS.toCharArray()) {
            assertTrue(commands.contains(VimCtrlKeys.commandId(letter)), "missing command for Ctrl-" + letter);
        }
    }

    @Test
    void everyCtrlKeyCommandHasTheSendKeyHandler() throws Exception {
        Map<String, String> handlers = new HashMap<>();
        NodeList list = extension(load(), "org.eclipse.ui.handlers").getElementsByTagName("handler");
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            handlers.put(e.getAttribute("commandId"), e.getAttribute("class"));
        }
        for (char letter : VimCtrlKeys.LETTERS.toCharArray()) {
            assertEquals("io.github.jm6cnddxbwftaks.neovim4eclipse.editor.SendKeyHandler",
                    handlers.get(VimCtrlKeys.commandId(letter)), "handler for Ctrl-" + letter);
        }
    }

    @Test
    void everyCtrlKeyIsBoundOnWindowsLinuxAndMacInItsOwnContext() throws Exception {
        NodeList list = extension(load(), "org.eclipse.ui.bindings").getElementsByTagName("key");
        Map<String, String> sequences = new HashMap<>(); // "commandId|platform" -> sequence
        Map<String, String> inThePages = new HashMap<>(); // platform -> sequence, in the page editors' context
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            String commandId = e.getAttribute("commandId");
            if (VimCtrlKeys.isCtrlKeyCommand(commandId)) {
                char letter = commandId.charAt(commandId.length() - 1);
                if (PAGE_CONTEXT.equals(e.getAttribute("contextId"))) {
                    // The one other context: Ctrl-W in a page editor, over Eclipse's Close Editor.
                    assertEquals('w', letter, "only Ctrl-W is bound in the page editors: " + commandId);
                    inThePages.put(e.getAttribute("platform"), e.getAttribute("sequence"));
                    continue;
                }
                assertEquals(VimCtrlKeys.contextId(letter), e.getAttribute("contextId"), "context of " + commandId);
                sequences.put(e.getAttribute("commandId") + "|" + e.getAttribute("platform"), e.getAttribute("sequence"));
            }
        }
        for (char letter : VimCtrlKeys.LETTERS.toCharArray()) {
            String id = VimCtrlKeys.commandId(letter);
            String upper = String.valueOf(Character.toUpperCase(letter));
            assertEquals("M1+" + upper, sequences.get(id + "|win32"), "win32 Ctrl-" + letter);
            assertEquals("M1+" + upper, sequences.get(id + "|gtk"), "gtk Ctrl-" + letter);
            // On macOS M1 is Command (Paste etc. must keep working); the Control key is M4.
            assertEquals("M4+" + upper, sequences.get(id + "|cocoa"), "cocoa Ctrl-" + letter);
        }
        assertEquals(Map.of("win32", "M1+W", "gtk", "M1+W", "cocoa", "M4+W"), inThePages, "Ctrl-W in the page editors");
    }

    /** {@code editor/NeovimPageEditor.KEY_CONTEXT_ID}: the page editors' key context. */
    private static final String PAGE_CONTEXT = "io.github.jm6cnddxbwftaks.neovim4eclipse.context.page";

    /**
     * Parameterized key bindings did not deliver their parameter on Linux (see VimCtrlKeys), so no
     * key binding has one. The only command parameter is the toggle's {@code showsIcon}, which the
     * toolbar button passes (a menu item, not a key binding) so that the handler can tell the
     * button from the menu entry.
     */
    /** Insert-mode Ctrl-N and Ctrl-P with Neovim's list turned off: Eclipse's Word Completion, bound directly, each in its own context. */
    @Test
    void everyCompletionLetterIsBoundToWordCompletionInItsOwnContext() throws Exception {
        Set<String> contexts = attributes(extension(load(), "org.eclipse.ui.contexts"), "context", "id");
        NodeList list = extension(load(), "org.eclipse.ui.bindings").getElementsByTagName("key");
        for (char letter : VimCtrlKeys.COMPLETION_LETTERS.toCharArray()) {
            String context = VimCtrlKeys.completionContextId(letter);
            assertTrue(contexts.contains(context), "context " + context);
            Map<String, String> sequences = new HashMap<>(); // platform -> sequence
            for (int i = 0; i < list.getLength(); i++) {
                Element e = (Element) list.item(i);
                if (context.equals(e.getAttribute("contextId"))) {
                    assertEquals(VimCtrlKeys.WORD_COMPLETION_COMMAND_ID, e.getAttribute("commandId"));
                    sequences.put(e.getAttribute("platform"), e.getAttribute("sequence"));
                }
            }
            String key = String.valueOf(Character.toUpperCase(letter));
            assertEquals(Map.of("win32", "M1+" + key, "gtk", "M1+" + key, "cocoa", "M4+" + key), sequences,
                    "Ctrl, the physical Control key on macOS, as for the other Vim Ctrl keys");
        }
    }

    @Test
    void noKeyBindingHasACommandParameter() throws Exception {
        Document doc = load();
        assertEquals(0, extension(doc, "org.eclipse.ui.bindings").getElementsByTagName("parameter").getLength());
        NodeList declared = doc.getElementsByTagName("commandParameter");
        assertEquals(1, declared.getLength());
        assertEquals("io.github.jm6cnddxbwftaks.neovim4eclipse.commands.toggleMode.showsIcon",
                ((Element) declared.item(0)).getAttribute("id"));
    }

    @Test
    void theNeovimContextIsDefinedUnderTheTextEditorScope() throws Exception {
        NodeList list = extension(load(), "org.eclipse.ui.contexts").getElementsByTagName("context");
        boolean found = false;
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            if ("io.github.jm6cnddxbwftaks.neovim4eclipse.context.normal".equals(e.getAttribute("id"))) {
                found = true;
                assertEquals("org.eclipse.ui.textEditorScope", e.getAttribute("parentId"));
            }
        }
        assertTrue(found);
        assertFalse(attributes(extension(load(), "org.eclipse.ui.bindings"), "key", "contextId").isEmpty());
    }

    /**
     * A {@code visibleWhen} test of a property no tester declares is never true: the menu or button
     * would vanish for good, with only a log entry to say why. The menu and the toolbar button each
     * have one ({@code showMenu}, {@code showToggleButton}), and the menu's Get Neovim entry its own
     * ({@code offerGetNeovim}).
     */
    @Test
    void everyVisibleWhenPropertyIsDeclaredByThePropertyTester() throws Exception {
        Document doc = load();
        Element tester = (Element) extension(doc, "org.eclipse.core.expressions.propertyTesters")
                .getElementsByTagName("propertyTester").item(0);
        Set<String> declared = new HashSet<>();
        for (String property : tester.getAttribute("properties").split(",")) {
            declared.add(tester.getAttribute("namespace") + "." + property.strip());
        }
        Set<String> used = attributes(extension(doc, "org.eclipse.ui.menus"), "test", "property");
        assertEquals(Set.of("io.github.jm6cnddxbwftaks.neovim4eclipse.showMenu",
                "io.github.jm6cnddxbwftaks.neovim4eclipse.showToggleButton",
                "io.github.jm6cnddxbwftaks.neovim4eclipse.offerGetNeovim"), used);
        assertTrue(declared.containsAll(used), "declared: " + declared + ", used: " + used);
    }

    @Test
    void everyCtrlKeyHasItsOwnContextUnderTheNeovimContext() throws Exception {
        Map<String, String> parents = new HashMap<>();
        NodeList list = extension(load(), "org.eclipse.ui.contexts").getElementsByTagName("context");
        for (int i = 0; i < list.getLength(); i++) {
            Element e = (Element) list.item(i);
            parents.put(e.getAttribute("id"), e.getAttribute("parentId"));
        }
        for (char letter : VimCtrlKeys.LETTERS.toCharArray()) {
            assertEquals(VimCtrlKeys.NORMAL_CONTEXT_ID, parents.get(VimCtrlKeys.contextId(letter)), "context of Ctrl-" + letter);
        }
    }

    /**
     * The page editor ({@code editor/NeovimPageEditor}) is offered for no file: no extension, file
     * name or content type, so Eclipse never opens a file with it unless asked through Open With,
     * where it refuses. And no view is left of the Neovim view it replaced.
     */
    @Test
    void thePageEditorIsOfferedForNoFileAndNoNeovimViewIsLeft() throws Exception {
        Element extension = extension(load(), "org.eclipse.ui.editors");
        Element editor = null;
        NodeList editors = extension.getElementsByTagName("editor");
        for (int i = 0; i < editors.getLength(); i++) {
            Element e = (Element) editors.item(i);
            if ("io.github.jm6cnddxbwftaks.neovim4eclipse.editors.page".equals(e.getAttribute("id"))) {
                editor = e;
            }
        }
        assertNotNull(editor, "the page editor in plugin.xml");
        assertEquals("io.github.jm6cnddxbwftaks.neovim4eclipse.editor.NeovimPageEditor", editor.getAttribute("class"));
        for (String offered : new String[] { "extensions", "filenames", "default" }) {
            assertEquals("", editor.getAttribute(offered), offered);
        }
        assertEquals(0, editor.getElementsByTagName("contentTypeBinding").getLength());
        NodeList views = load().getElementsByTagName("view");
        for (int i = 0; i < views.getLength(); i++) {
            assertFalse(((Element) views.item(i)).getAttribute("id").endsWith(".views.neovim"), "the Neovim view is gone");
        }
    }
}
