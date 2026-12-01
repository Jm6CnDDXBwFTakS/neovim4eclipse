// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * An ex command that Eclipse, not Neovim, carries out, as Neovim parsed it.
 *
 * <p>Neovim's buffers are not the files on disk; the IDE owns files, editors and tabs. So commands
 * about those are carried out by Eclipse. Everything else ({@code :%s/a/b/g}) stays Neovim's.
 *
 * <h2>Who parses: Neovim</h2>
 * The plug-in no longer reads what was typed after {@code :}. When a command line is about to run,
 * Neovim's {@code CmdlineLeavePre} autocommand parses it with {@code nvim_parse_cmd()} (so
 * abbreviations, {@code !}, ranges and {@code |} are Neovim's own rules) and, for a command in
 * {@link #TABLE}, replaces the line with {@code :Eclipse[!] {name} {args}}, a user command that
 * sends {@code eclipse_command} to Eclipse ({@code LuaScripts.HOST_COMMANDS}). Example:
 * {@code :tabn 3} runs as {@code :Eclipse tabnext 3}, and {@link #of} turns that into
 * {@code TAB_NEXT}, count 3. Because it happens on Neovim's command line, it works the same for a
 * typed line, a mapping's {@code :q<CR>}, a macro and {@code :normal}, and {@code @:} repeats it.
 *
 * <table>
 *   <caption>Host commands (Neovim's full names)</caption>
 *   <tr><th>Command</th><th>Kind</th><th>Eclipse action</th></tr>
 *   <tr><td>{@code wall}</td><td>{@link Kind#WRITE_ALL}</td><td>File &gt; Save All</td></tr>
 *   <tr><td>{@code quit}, {@code close}, {@code tabclose}, {@code bdelete}, {@code bwipeout}, {@code bunload}</td><td>{@link Kind#QUIT}</td><td>close the editor</td></tr>
 *   <tr><td>{@code bdelete 3}, {@code bdelete other.txt}, {@code %bdelete}</td><td>{@link Kind#BUFFER_DELETE}</td><td>close those buffers' editors</td></tr>
 *   <tr><td>{@code qall}, {@code quitall}</td><td>{@link Kind#QUIT_ALL}</td><td>close all editors</td></tr>
 *   <tr><td>{@code wq}, {@code xit}, {@code exit}</td><td>{@link Kind#WRITE_QUIT}</td><td>save and close; with a
 *       name ({@code :wq other.txt}), write a copy there and close</td></tr>
 *   <tr><td>{@code wqall}, {@code xall}</td><td>{@link Kind#WRITE_QUIT_ALL}</td><td>save all, close all</td></tr>
 *   <tr><td>{@code edit file}, {@code edit!}</td><td>{@link Kind#EDIT}</td><td>open a file; revert</td></tr>
 *   <tr><td>{@code enew}, {@code enew!}</td><td>{@link Kind#NEW_UNTITLED}</td><td>File &gt; New &gt; Untitled Text File</td></tr>
 *   <tr><td>{@code file name}</td><td>{@link Kind#RENAME}</td><td>rename or move the editor's file within its project
 *       (Eclipse's Rename or Move); {@code :file} alone stays Neovim's</td></tr>
 *   <tr><td>{@code tabnext}, {@code tabprevious}, ...</td><td>{@code TAB_*}</td><td>switch editor tabs</td></tr>
 *   <tr><td>{@code terminal [cmd]}</td><td>{@link Kind#TERMINAL}</td><td>open Eclipse's Terminal view with a shell ({@link EclipseTerminal})</td></tr>
 *   <tr><td>{@code window ...} (from {@code :split}, {@code :only}, {@code Ctrl-W l}, ...)</td><td>{@link Kind#WINDOW}</td><td>split, move between and size the editors ({@link WindowCommand})</td></tr>
 * </table>
 *
 * <p>Writes ({@code :w}, {@code :update}) are not in the table: Neovim runs them, and its write
 * hook asks Eclipse to save ({@code core/DocumentWrite}, the {@code BufWriteCmd} of
 * {@code LuaScripts.DOCUMENT_BUFFER_MODULE}), so they behave as Neovim's own in every respect: {@code :update}
 * skips an unchanged file, {@code :w !cmd} pipes the text to a command, {@code :w other.txt} and {@code :5,10w part.txt} write to
 * another file.
 *
 * <p>What does not come here, and stays Neovim's: a command with a range it does not take
 * ({@code :5,10w}), arguments it does not take ({@code :q foo}, which Neovim reports), a command
 * {@code :bufdo}, {@code :windo}, {@code :g} or {@code :exe} runs, and {@code <Cmd>} or Lua
 * ({@code vim.cmd.quit()}). Neovim's autocommands for buffers being deleted then tell Eclipse.
 * A typed line with one of these commands beside another ({@code :echo 1 | q}) is refused whole
 * ({@code LuaScripts.HOST_COMMANDS}, the gate).
 *
 * @param kind            what Eclipse does
 * @param force           whether the command had {@code !}
 * @param args            the arguments, as Neovim split them: {@code :e my\ file.txt} gives
 *                        {@code [my file.txt]}; for {@link Kind#BUFFER_DELETE} buffer numbers (Neovim has made
 *                        each name a number, {@link BufferRefs})
 * @param writesUnchanged whether the command writes even when nothing changed, as Vim's
 *                        {@code :wq} does; {@code :x} and {@code :exit} write only changes. Only a new file's editor uses it (an untouched one still creates
 *                        the empty file), since Eclipse saves only modified editors
 * @param origin          the Neovim window the command ran in ({@link #from});
 *                        {@link #NO_WINDOW} when Neovim did not say. A command belongs to the part
 *                        shown from that window: {@code :q} typed in a page closes the page, not
 *                        the code editor behind it ({@code core/FocusRouter})
 * @param buffer          the buffer Neovim was in when the command ran ({@link #in});
 *                        {@link #NO_BUFFER} when Neovim did not say. The command acts on that
 *                        file's editor: {@code :q!} sent right after {@code :e b.txt} closes b.txt,
 *                        also while Eclipse's focus is still in a.txt
 *                        ({@code core/EditorBuffers.ranIn})
 * @param answerTo        the id Neovim waits for an answer to until this is carried out
 *                        ({@code :e new.txt}), 0 when it does not wait; its error then
 *                        goes back with the answer, so that the command fails with it, as Vim's
 *                        does, and a mapping stops there
 */
public record HostCommand(Kind kind, boolean force, List<String> args, boolean writesUnchanged, int origin,
        int buffer, int answerTo) {

    /** {@link #origin()} when Neovim did not say where the command ran. Window ids are 1000 and up. */
    public static final int NO_WINDOW = -1;

    /** {@link #buffer()} when Neovim did not say. Buffer numbers are 1 and up. */
    public static final int NO_BUFFER = -1;

    public enum Kind {
        /** {@code :wa}: save every modified editor. */
        WRITE_ALL,
        /**
         * {@code :q}, and the buffer commands {@code :bd}, {@code :bw}, {@code :bun} without a buffer.
         * In Vim these remove the buffer from view; here each buffer is an Eclipse editor, so they
         * close it. Left to Neovim, they would delete the buffer and put an empty one in its place,
         * whose (empty) text the editor would then show.
         *
         * <p>Also {@code :clo[se]} and {@code :tabc[lose]}: each editor is a Neovim window alone in
         * its tabpage (docs/design/WINDOWS.md), and in Vim closing the window closes the view; here
         * the editor is the view. Left to Neovim, the editor would lose its window, and a new one
         * would be opened at once. Vim's {@code :close} keeps a changed buffer hidden; Eclipse
         * cannot keep unsaved changes without an editor, so it asks, as for {@code :q}, and
         * {@code :close!} discards them.
         */
        QUIT,
        /**
         * {@code :bd 3}, {@code :bd other.txt}, {@code :3,5bw}, {@code :%bd}: close the editors of
         * the buffers, whose numbers are the arguments ({@link #args()}). Neovim has made each name a
         * number ({@link BufferRefs}; a unique part of the name is enough). Its range is turned into the
         * listed buffers it covers before it gets here, so {@code :%bd} names every listed buffer.
         */
        BUFFER_DELETE,
        /** {@code :qa}: close every editor. */
        QUIT_ALL,
        /** {@code :wq}, {@code :x}, {@code :exit}. */
        WRITE_QUIT,
        /** {@code :wqa}, {@code :xa}: save every editor, then close them all. */
        WRITE_QUIT_ALL,
        /** {@code :e [file]}, {@code :e!}: open a file, or reload/revert the current one. */
        EDIT,
        /**
         * {@code :file name}: renames the editor's file, or moves it to another folder of its project,
         * with Eclipse's refactoring (Edit &gt; Undo takes it back), and the editor follows. Not Vim's
         * meaning, which only renames the buffer and leaves the file: in an IDE a file is renamed in
         * place. {@code :file} alone (the file's info) stays Neovim's ({@link Arguments#NAME}).
         */
        RENAME,
        /**
         * {@code :enew}, {@code :enew!}: a new untitled editor (<i>File &gt; New &gt; Untitled Text
         * File</i>). Vim's {@code :enew} puts an empty buffer in the window; here an editor is the
         * window, so a new editor opens and the old one stays, which is why {@code !} (discard the
         * current buffer's changes) changes nothing. Left to Neovim, the empty buffer would have no
         * editor, and Neovim would be sent straight back to the editor's file.
         */
        NEW_UNTITLED,
        /** {@code :tabn [N]}: next tab, or tab N (1-based). */
        TAB_NEXT,
        /** {@code :tabp [N]}, {@code :tabN [N]}: previous tab, or N tabs back. */
        TAB_PREVIOUS,
        /** {@code :tabfirst}, {@code :tabrewind}. */
        TAB_FIRST,
        /** {@code :tablast}. */
        TAB_LAST,
        /**
         * Vim's window commands ({@code :split}, {@code :vsplit}, {@code :new}, {@code :only},
         * {@code :resize}, {@code :wincmd}, the {@code Ctrl-W} keys), where each window is an editor
         * and each split an editor stack (docs/design/SPLITS.md). Neovim sends them as
         * {@code :Eclipse window} with words it has worked out ({@link WindowCommand}): no Vim
         * command has that name, so a typed line never arrives as one by mistake.
         */
        WINDOW,
        /**
         * {@code :terminal [cmd]}: opens Eclipse's Terminal view with a shell in the file's folder
         * ({@link EclipseTerminal}). Left to Neovim, the terminal would start its program in a
         * buffer Eclipse has no view for, so the program ran out of sight. The command after it
         * ({@code :terminal make}) is not run anywhere, and a message says so; it is kept in
         * {@link #args()} for that message. Caught here, on the {@code :} line, it never starts in
         * Neovim; a terminal started another way ({@code <Cmd>}, Lua, a plug-in's
         * {@code jobstart({term = true})}) does, and {@code LuaScripts.TERMINALS} tells about it.
         */
        TERMINAL
    }

    /**
     * What a command may have after its name for Eclipse to take it; anything else is left to
     * Neovim, which runs or reports it. Neovim's side checks the same rule before rewriting a line
     * ({@link #rulesForNeovim()}), so a command Eclipse would refuse is never taken from Neovim.
     */
    public enum Arguments {
        /** Nothing: {@code :q foo} stays Neovim's (E488). */
        NONE,
        /** Any arguments: {@code :w ++p}, {@code :e file}. */
        ANY,
        /** At most one number: {@code :tabn 3}; a count in front ({@code :3tabn}) is turned into it. */
        COUNT,
        /** Buffer numbers or names as typed, which Neovim makes numbers; a range ({@code :3,5bd}, {@code :%bd}) is turned into the buffers it covers. */
        BUFFERS,
        /** A name, at least one word ({@code :file a b} is the one name "a b", as Vim reads it); none stays Neovim's. */
        NAME;

        /** The name the Lua side compares with ({@code "none"}, {@code "count"}, ...). */
        public String luaName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** One row of {@link #TABLE}. */
    record Entry(Kind kind, Arguments arguments, boolean writesUnchanged) {
    }

    /**
     * Every command Eclipse handles, by Neovim's full name ({@code nvim_parse_cmd()}'s {@code cmd}):
     * {@code :wa} arrives as {@code wall}, {@code :x} as {@code xit}, {@code :tabN} as
     * {@code tabNext}. No abbreviations are listed: Neovim has already expanded them.
     */
    static final Map<String, Entry> TABLE = buildTable();

    public HostCommand {
        args = args == null ? List.of() : List.copyOf(args);
    }

    /**
     * The command Neovim sent ({@code :Eclipse[!] name args}), or {@code null} if Eclipse does not
     * handle {@code name} with these arguments (a mapping of {@code :Eclipse} by hand, say, with a
     * typo); the caller then shows an error.
     *
     * @param name Neovim's full command name, e.g. {@code quit}
     * @param bang whether it had {@code !}
     * @param args its arguments, as Neovim split them
     */
    public static HostCommand of(String name, boolean bang, List<String> args) {
        Entry entry = name == null ? null : TABLE.get(name);
        List<String> list = args == null ? List.of() : args;
        if (entry == null || !accepts(entry.arguments(), list)) {
            return null;
        }
        Kind kind = entry.kind() == Kind.QUIT && !list.isEmpty() ? Kind.BUFFER_DELETE : entry.kind();
        if (kind == Kind.WINDOW && WindowCommand.parse(list) == null) {
            return null; // :Eclipse window typed by hand, with words Eclipse does not know
        }
        return new HostCommand(kind, bang, list, entry.writesUnchanged(), NO_WINDOW, NO_BUFFER, 0);
    }

    /**
     * This command as run in Neovim window {@code win} (its id, from {@code eclipse_command}).
     * Example: {@code HostCommand.of("quit", false, List.of()).from(1003)} is {@code :q} typed in
     * window 1003.
     */
    public HostCommand from(int win) {
        return new HostCommand(kind, force, args, writesUnchanged, win, buffer, answerTo);
    }

    /** This command as run in Neovim buffer {@code bufnr} ({@link #buffer}). */
    public HostCommand in(int bufnr) {
        return new HostCommand(kind, force, args, writesUnchanged, origin, bufnr, answerTo);
    }

    /** This command as one Neovim waits for an answer to ({@link #answerTo}). */
    public HostCommand awaited(int id) {
        return new HostCommand(kind, force, args, writesUnchanged, origin, buffer, id);
    }

    /** Whether Neovim waits until this is carried out. */
    public boolean waited() {
        return answerTo > 0;
    }

    /**
     * Whether this closes, saves, reverts or renames the one file it ran in, and so may act on no
     * other: {@code :q}, {@code :bd}, {@code :wq}, {@code :e!}, {@code :file name}; not {@code :e b.txt},
     * {@code :wa} or {@code :tabn}. Example: Neovim is in {@code closed.txt} ({@code :b closed.txt}),
     * whose editor Eclipse is still opening, and {@code :q!} comes: it is not for the editor still in
     * front.
     */
    public boolean actsOnItsFile() {
        return switch (kind) {
            case QUIT, WRITE_QUIT, RENAME -> true;
            case EDIT -> file().isEmpty();
            default -> false;
        };
    }

    /**
     * The rule for each command, by Neovim's full name, for {@code LuaScripts.HOST_COMMANDS}, as one
     * string of {@code name=rule} words (script arguments are strings):
     * {@code "bdelete=buffers edit=any quit=none tabnext=count ..."}, sorted.
     */
    public static String rulesForNeovim() {
        StringBuilder rules = new StringBuilder();
        new TreeMap<>(TABLE).forEach((name, entry) -> rules.append(rules.isEmpty() ? "" : " ")
                .append(name).append('=').append(entry.arguments().luaName()));
        return rules.toString();
    }

    /**
     * Whether a write may create the missing folders of a new file: {@code :wq ++p}, {@code :x ++p},
     * as in Neovim ({@code :help ++p}). Any other argument is ignored. ({@code :w ++p} is Neovim's
     * write, which passes {@code ++p} to Eclipse itself; see {@code core/DocumentWrite}.)
     */
    public boolean createFolders() {
        return kind == Kind.WRITE_QUIT && args.contains("++p");
    }

    /**
     * The file of {@code :wq other.txt} or {@code :x other.txt}, which write a copy there before
     * closing, as in Vim; "" when the command names none ({@code :wq}, {@code :wq ++p}). The
     * {@code ++opt} words are left out. Example: {@code :wq ++p sub/a.txt} gives {@code sub/a.txt}.
     */
    public String writeTarget() {
        if (kind != Kind.WRITE_QUIT) {
            return "";
        }
        return String.join(" ", args.stream().filter(word -> !word.startsWith("++")).toList());
    }

    /**
     * The file of {@code :e file}, or "" for {@code :e} alone (reload). The {@code ++opt} words are
     * left out: Eclipse picks the encoding and line ends ({@code :e ++ff=unix a.txt} opens a.txt).
     * Neovim runs a {@code +cmd} itself, and never sends it ({@code LuaScripts.HOST_COMMANDS}).
     */
    public String file() {
        return String.join(" ", args.stream().filter(word -> !word.startsWith("++")).toList());
    }

    /** The window command of a {@link Kind#WINDOW}, or {@code null} for any other kind. */
    public WindowCommand window() {
        return kind == Kind.WINDOW ? WindowCommand.parse(args) : null;
    }

    /** The tab count ({@code :tabn 3}): the number, or 0 when there is none. */
    public int count() {
        return args.isEmpty() ? 0 : Integer.parseInt(args.get(0));
    }

    private static boolean accepts(Arguments rule, List<String> args) {
        return switch (rule) {
            case NONE -> args.isEmpty();
            case ANY, BUFFERS -> true;
            case NAME -> !args.isEmpty();
            case COUNT -> args.isEmpty() || (args.size() == 1 && args.get(0).matches("\\d{1,6}"));
        };
    }

    private static Map<String, Entry> buildTable() {
        Map<String, Entry> table = new LinkedHashMap<>();
        table.put("wall", new Entry(Kind.WRITE_ALL, Arguments.NONE, false));
        table.put("quit", new Entry(Kind.QUIT, Arguments.NONE, false));
        // The editor is the window, and its tab (docs/design/WINDOWS.md): closing it closes the editor.
        table.put("close", new Entry(Kind.QUIT, Arguments.NONE, false));
        table.put("tabclose", new Entry(Kind.QUIT, Arguments.NONE, false));
        // Without a buffer they close this editor (QUIT); with buffers, those editors (BUFFER_DELETE).
        table.put("bdelete", new Entry(Kind.QUIT, Arguments.BUFFERS, false));
        table.put("bwipeout", new Entry(Kind.QUIT, Arguments.BUFFERS, false));
        table.put("bunload", new Entry(Kind.QUIT, Arguments.BUFFERS, false));
        table.put("qall", new Entry(Kind.QUIT_ALL, Arguments.NONE, false));
        table.put("quitall", new Entry(Kind.QUIT_ALL, Arguments.NONE, false));
        table.put("wq", new Entry(Kind.WRITE_QUIT, Arguments.ANY, true));
        table.put("xit", new Entry(Kind.WRITE_QUIT, Arguments.ANY, false));
        table.put("exit", new Entry(Kind.WRITE_QUIT, Arguments.ANY, false));
        table.put("wqall", new Entry(Kind.WRITE_QUIT_ALL, Arguments.NONE, false));
        table.put("xall", new Entry(Kind.WRITE_QUIT_ALL, Arguments.NONE, false));
        table.put("edit", new Entry(Kind.EDIT, Arguments.ANY, false));
        table.put("enew", new Entry(Kind.NEW_UNTITLED, Arguments.NONE, false));
        table.put("file", new Entry(Kind.RENAME, Arguments.NAME, false));
        table.put("tabnext", new Entry(Kind.TAB_NEXT, Arguments.COUNT, false));
        table.put("tabprevious", new Entry(Kind.TAB_PREVIOUS, Arguments.COUNT, false));
        table.put("tabNext", new Entry(Kind.TAB_PREVIOUS, Arguments.COUNT, false));
        table.put("tabfirst", new Entry(Kind.TAB_FIRST, Arguments.NONE, false));
        table.put("tabrewind", new Entry(Kind.TAB_FIRST, Arguments.NONE, false));
        table.put("tablast", new Entry(Kind.TAB_LAST, Arguments.NONE, false));
        table.put("window", new Entry(Kind.WINDOW, Arguments.ANY, false));
        // Its arguments are a command line (:terminal make -j4), kept only for the message.
        table.put("terminal", new Entry(Kind.TERMINAL, Arguments.ANY, false));
        return Map.copyOf(table);
    }
}
