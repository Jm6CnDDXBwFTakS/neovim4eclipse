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
 * {@link #TABLE} alone on its line, replaces the line with {@code :Eclipse ++run {the line, in hex}},
 * a user command that decides it when it runs and sends {@code eclipse_command} to Eclipse with
 * Neovim's full name, the {@code !} and the arguments ({@code LuaScripts.HOST_COMMANDS}); a
 * hand-typed {@code :Eclipse[!] {name} {args}} sends the same. Example: {@code :tabn 3} is sent as
 * {@code tabnext} with {@code 3}, and {@link #of} turns that into {@code TAB_NEXT}, count 3. Because it happens on Neovim's command line, it works the same for a
 * typed line, a mapping's {@code :q<CR>}, a macro and {@code :normal}, and {@code @:} repeats it.
 *
 * <table>
 *   <caption>Host commands (Neovim's full names)</caption>
 *   <tr><th>Command</th><th>Kind</th><th>Eclipse action</th></tr>
 *   <tr><td>{@code wall}</td><td>{@link Kind#WRITE_ALL}</td><td>File &gt; Save All</td></tr>
 *   <tr><td>{@code quit}, {@code close}, {@code tabclose}, {@code bdelete}, {@code bwipeout}, {@code bunload}</td><td>{@link Kind#QUIT}</td><td>close the editor</td></tr>
 *   <tr><td>{@code bdelete 3}, {@code bdelete other.txt}, {@code %bdelete}</td><td>{@link Kind#BUFFER_DELETE}</td><td>close those buffers' editors</td></tr>
 *   <tr><td>{@code qall}, {@code quitall}</td><td>{@link Kind#QUIT_ALL}</td><td>close all editors</td></tr>
 *   <tr><td>{@code wq}, {@code xit}, {@code exit}</td><td>{@link Kind#WRITE_QUIT}</td><td>in an editor, Neovim
 *       writes (its {@code :w} or {@code :update}, through the write hook) and Eclipse then closes the
 *       editor ({@code QUIT}); only a page's or a buffer no editor shows reaches Eclipse as this</td></tr>
 *   <tr><td>{@code wqall}, {@code xall}</td><td>{@link Kind#WRITE_QUIT_ALL}</td><td>save all, close all</td></tr>
 *   <tr><td>{@code edit file}, {@code edit!}</td><td>{@link Kind#EDIT}</td><td>open a file; revert</td></tr>
 *   <tr><td>{@code enew}, {@code enew!}</td><td>{@link Kind#NEW_UNTITLED}</td><td>File &gt; New &gt; Untitled Text File</td></tr>
 *   <tr><td>{@code file name}</td><td>{@link Kind#RENAME}</td><td>rename or move the editor's file within its project
 *       (Eclipse's Rename or Move); {@code :file} alone stays Neovim's</td></tr>
 *   <tr><td>{@code tabnext}, {@code tabprevious}, ...</td><td>{@code TAB_*}</td><td>switch editor tabs</td></tr>
 *   <tr><td>{@code terminal [cmd]}</td><td>{@link Kind#TERMINAL}</td><td>open Eclipse's Terminal view with a shell ({@link EclipseTerminal})</td></tr>
 *   <tr><td>{@code restart} (and the key {@code ZR})</td><td>{@link Kind#RESTART}</td><td><i>Neovim &gt; Restart Neovim...</i>, which asks first</td></tr>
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
        /**
         * {@code :wq}, {@code :x}, {@code :exit} of a buffer no editor's document is: a page's
         * ({@code util/PageCommands}), or one no editor shows (refused). In an editor Neovim writes,
         * then sends {@code QUIT} ({@code LuaScripts.HOST_COMMANDS}' {@code write_quit}).
         */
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
        TERMINAL,
        /**
         * {@code :restart}, {@code :restart!}, and the key {@code ZR} (Neovim 0.13, {@code :help ZR}):
         * <i>Neovim &gt; Restart Neovim...</i>, which asks first. Neovim's own restart quits this
         * Neovim and starts a new server that only a UI handling its {@code restart} event follows;
         * the plug-in starts its Neovims itself, so the editors would lose theirs, and the new one
         * would run on with nothing attached ({@code :help :restart}: "a dangling process"). The
         * plug-in's restart keeps what Neovim's does (the text of each editor, unsaved changes
         * included; ShaDa's registers and marks). What may follow it ({@code :restart +cmd},
         * {@code :restart echo 1}, the {@code !} that skips the check for changes) is not run: the
         * question says what a restart keeps.
         */
        RESTART
    }

    /**
     * What a command may have after its name for Eclipse to take it; anything else is left to
     * Neovim, which runs or reports it. Neovim's side checks the same rule before rewriting a line
     * ({@link #rulesForNeovim()}: this table is the one place the rules are written), so a command
     * Eclipse would refuse is never taken from Neovim. One that comes anyway (a hand-written
     * {@code :Eclipse}) is refused with Neovim's error ({@link #refusal}).
     */
    public enum Arguments {
        /** Nothing: {@code :q foo} stays Neovim's (E488). */
        NONE,
        /** Any arguments: {@code :w ++p}, {@code :e file}. */
        ANY,
        /**
         * At most one number, up to {@link HostCommand#COUNT_MAX}: {@code :tabn 3}; a count in front
         * ({@code :3tabn}) is turned into it. A larger one ({@code :tabn 1234567}) stays Neovim's,
         * which says E475, as for any tab that is not there.
         */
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

    /**
     * What else the Lua side must know of a command ({@link #rulesForNeovim}), each a word after its
     * rule there ({@code edit=any,waits,file,cmd}).
     */
    public enum Flag {
        /**
         * Neovim waits until Eclipse has carried the command out, because it opens or switches
         * editors and the keys typed after it are for the editor it leads to
         * ({@code LuaScripts.HOST_COMMANDS}, "The wait"): {@code :e b.txt}, {@code :tabn}.
         */
        WAITS,
        /** Takes a file name, which the Lua side expands once and makes a full path: {@code :e}, {@code :wq}, {@code :file}. */
        FILE,
        /** Takes a {@code +cmd} before its name, which Neovim runs itself: {@code :e +10 a.txt}. */
        CMD,
        /**
         * Acts on the buffer shown, so in a side window (a float) with no buffer named, where that is
         * the float's own, it is Neovim's ({@code neovim_owns}): {@code :bd}, {@code :wq}, {@code :x}.
         */
        ON_BUFFER,
        /** In an editor, Neovim's {@code :write} then {@code :q} ({@code write_quit}): {@code :wq}. */
        WRITE,
        /** In an editor, Neovim's {@code :update} then {@code :q}: {@code :x}, {@code :exit}. */
        UPDATE;

        /** The word the Lua side reads ({@code "waits"}, {@code "on_buffer"}, ...). */
        String luaName() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** One row of {@link #TABLE}. */
    record Entry(Kind kind, Arguments arguments, java.util.Set<Flag> flags) {

        Entry(Kind kind, Arguments arguments, Flag... flags) {
            this(kind, arguments, flags.length == 0 ? java.util.Set.of()
                    : java.util.Collections.unmodifiableSet(java.util.EnumSet.copyOf(List.of(flags))));
        }

        boolean waits() {
            return flags.contains(Flag.WAITS);
        }

        /** {@code :wq}: it writes even an unchanged buffer ({@link Flag#WRITE}); {@code :x} does not. */
        boolean writesUnchanged() {
            return flags.contains(Flag.WRITE);
        }
    }

    /**
     * The error for a name that is no command of the table: {@code E492}, as Neovim says of an
     * unknown command. The Lua side writes the same for a hand-typed {@code :Eclipse} it refuses
     * before Eclipse is asked; {@code LuaScriptsTest} checks that the two agree.
     */
    public static final String NOT_AN_ECLIPSE_COMMAND = "E492: Not an Eclipse command: ";

    /**
     * The error shown for a command whose work in Eclipse threw (a bug, or a resource Eclipse could
     * not reach): the exception's message, its first line only, so that it fits the message area,
     * or its class's name when it has none. The whole trace goes to the plug-in's log. Example:
     * {@code neovim4eclipse: Eclipse failed to carry out the command: NullPointerException (see the
     * Error Log)}.
     */
    public static String failed(Throwable thrown) {
        String message = thrown.getMessage();
        String what = message == null || message.isBlank() ? thrown.getClass().getSimpleName()
                : message.strip().lines().findFirst().orElse("");
        return "neovim4eclipse: Eclipse failed to carry out the command: " + what + " (see the Error Log)";
    }

    /** The largest count a {@link Arguments#COUNT} command takes: no editor has more tabs. */
    public static final int COUNT_MAX = 999_999;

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
     * typo); the caller then answers Neovim with {@link #refusal}.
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
     * Neovim's error for {@code :Eclipse name args} that {@link #of} refuses, as Neovim words the
     * same mistake in its own commands; {@code null} when {@link #of} takes it. Examples:
     * {@code :Eclipse quit foo} gives {@code E488: Trailing characters: foo} (as {@code :q foo}),
     * {@code :Eclipse tabnext 1234567} {@code E475: Invalid argument: 1234567} (as
     * {@code :tabn 1234567}), {@code :Eclipse file} {@code E471: Argument required}.
     */
    public static String refusal(String name, boolean bang, List<String> args) {
        if (of(name, bang, args) != null) {
            return null;
        }
        Entry entry = name == null ? null : TABLE.get(name);
        String words = args == null ? "" : String.join(" ", args);
        if (entry == null) {
            return NOT_AN_ECLIPSE_COMMAND + name;
        }
        return switch (entry.arguments()) {
            case NONE -> "E488: Trailing characters: " + words;
            case NAME -> "E471: Argument required";
            default -> "E475: Invalid argument: " + words; // a count, or window words Eclipse does not know
        };
    }

    /**
     * The rules for {@code LuaScripts.HOST_COMMANDS}, which checks them before it hands a line to
     * Eclipse, as one string of words (script arguments are strings), sorted: for each command by
     * Neovim's full name {@code name=rule}, then its {@link Flag}s, each after a comma; then
     * {@code @count=}{@link #COUNT_MAX} and {@code @window_waits=} the window commands Neovim waits
     * for ({@link WindowCommand#WAITED}). Example: {@code "bdelete=buffers,on_buffer
     * edit=any,waits,file,cmd quit=none tabnext=count,waits wq=any,file,on_buffer,write ...
     * @count=999999 @window_waits=focus,split,tab,tabonly,totab"}. The Lua side keeps no list of its
     * own: what it checks and what Eclipse checks are one table.
     */
    public static String rulesForNeovim() {
        StringBuilder rules = new StringBuilder();
        new TreeMap<>(TABLE).forEach((name, entry) -> rules.append(rules.isEmpty() ? "" : " ")
                .append(name).append('=').append(entry.arguments().luaName())
                .append(entry.flags().stream().sorted().map(flag -> "," + flag.luaName()).reduce("", String::concat)));
        rules.append(" @count=").append(COUNT_MAX);
        rules.append(" @window_waits=").append(String.join(",", new java.util.TreeSet<>(WindowCommand.WAITED)));
        return rules.toString();
    }

    /**
     * The file of {@code :e file}, or "" for {@code :e} alone (reload). The {@code ++opt} words are
     * left out: Eclipse picks the encoding, and reads every line ending ({@code :e ++ff=unix a.txt} opens a.txt).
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
            case COUNT -> args.isEmpty() || (args.size() == 1 && isCount(args.get(0)));
        };
    }

    /**
     * Whether {@code word} is a count {@link Arguments#COUNT} takes: digits only, at most
     * {@link #COUNT_MAX}, leading zeros allowed ({@code 007} is 7), as the Lua side reads it
     * ({@code tonumber}).
     */
    private static boolean isCount(String word) {
        if (!word.matches("\\d+")) {
            return false;
        }
        String digits = word.replaceFirst("^0+(?=\\d)", "");
        return digits.length() <= String.valueOf(COUNT_MAX).length() && Integer.parseInt(digits) <= COUNT_MAX;
    }

    private static Map<String, Entry> buildTable() {
        Map<String, Entry> table = new LinkedHashMap<>();
        table.put("wall", new Entry(Kind.WRITE_ALL, Arguments.NONE));
        table.put("quit", new Entry(Kind.QUIT, Arguments.NONE));
        // The editor is the window, and its tab (docs/design/WINDOWS.md): closing it closes the editor.
        table.put("close", new Entry(Kind.QUIT, Arguments.NONE));
        table.put("tabclose", new Entry(Kind.QUIT, Arguments.NONE));
        // Without a buffer they close this editor (QUIT); with buffers, those editors (BUFFER_DELETE).
        table.put("bdelete", new Entry(Kind.QUIT, Arguments.BUFFERS, Flag.ON_BUFFER));
        table.put("bwipeout", new Entry(Kind.QUIT, Arguments.BUFFERS, Flag.ON_BUFFER));
        table.put("bunload", new Entry(Kind.QUIT, Arguments.BUFFERS, Flag.ON_BUFFER));
        table.put("qall", new Entry(Kind.QUIT_ALL, Arguments.NONE));
        table.put("quitall", new Entry(Kind.QUIT_ALL, Arguments.NONE));
        table.put("wq", new Entry(Kind.WRITE_QUIT, Arguments.ANY, Flag.FILE, Flag.ON_BUFFER, Flag.WRITE));
        table.put("xit", new Entry(Kind.WRITE_QUIT, Arguments.ANY, Flag.FILE, Flag.ON_BUFFER, Flag.UPDATE));
        table.put("exit", new Entry(Kind.WRITE_QUIT, Arguments.ANY, Flag.FILE, Flag.ON_BUFFER, Flag.UPDATE));
        table.put("wqall", new Entry(Kind.WRITE_QUIT_ALL, Arguments.NONE));
        table.put("xall", new Entry(Kind.WRITE_QUIT_ALL, Arguments.NONE));
        table.put("edit", new Entry(Kind.EDIT, Arguments.ANY, Flag.WAITS, Flag.FILE, Flag.CMD));
        table.put("enew", new Entry(Kind.NEW_UNTITLED, Arguments.NONE, Flag.WAITS));
        table.put("file", new Entry(Kind.RENAME, Arguments.NAME, Flag.FILE));
        table.put("tabnext", new Entry(Kind.TAB_NEXT, Arguments.COUNT, Flag.WAITS));
        table.put("tabprevious", new Entry(Kind.TAB_PREVIOUS, Arguments.COUNT, Flag.WAITS));
        table.put("tabNext", new Entry(Kind.TAB_PREVIOUS, Arguments.COUNT, Flag.WAITS));
        table.put("tabfirst", new Entry(Kind.TAB_FIRST, Arguments.NONE, Flag.WAITS));
        table.put("tabrewind", new Entry(Kind.TAB_FIRST, Arguments.NONE, Flag.WAITS));
        table.put("tablast", new Entry(Kind.TAB_LAST, Arguments.NONE, Flag.WAITS));
        table.put("window", new Entry(Kind.WINDOW, Arguments.ANY));
        // Its arguments are a command line (:terminal make -j4), kept only for the message.
        table.put("terminal", new Entry(Kind.TERMINAL, Arguments.ANY));
        // Any arguments: a :restart +cmd left to Neovim would restart it as Kind.RESTART says.
        table.put("restart", new Entry(Kind.RESTART, Arguments.ANY));
        return Map.copyOf(table);
    }
}
