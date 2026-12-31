# Keyboard: who gets which key

Every key press in an attached editor goes either to Neovim or to Eclipse. This page explains the
rules, and why three `Ctrl` keys stay with Eclipse unless you change them. For the mechanism (key
bindings, contexts, the order in which Eclipse looks at a key) see
[LEARNING.md](LEARNING.md), part 1.6.

## The rules

| Situation | Keys go to |
|-----------|------------|
| Normal, visual and operator-pending mode | Neovim, except the `Ctrl` keys left to Eclipse (below) |
| Insert mode (in replace mode, `R`, Neovim gets every key) | Eclipse, which types the text; `Esc` hands control back to Neovim. The `Ctrl` letters ticked for insert mode (`Ctrl+W`, `Ctrl+U`, ...) go to Neovim after the typed text (below) |
| Insert mode started from blockwise visual (`Ctrl+V` then `I`, `A`, `c`), or while recording a macro | Neovim, so it sees every key; the `Ctrl` letters ticked for insert mode too, also ones Eclipse binds (the Java editor's `Ctrl+O`) |
| The rest of an insert after a completion key (`Ctrl-N`, `Ctrl-P`, `Ctrl-X ...`) that an Insert-mode mapping takes (a completion plug-in's, as nvim-cmp's or blink.cmp's) | Neovim, to `Esc`, so the plug-in's menu follows the typing and its match lands before the next letter; the `Ctrl` letters ticked for insert mode too, as while recording (docs/USER_GUIDE.md, "Completion") |
| Keys typed within milliseconds of entering insert mode, or of a `Ctrl` key Neovim handles there, before Eclipse has Neovim's text | Neovim, so nothing is lost, Eclipse's Paste among them too; then Eclipse types again |
| The key after `Ctrl-R`, `Ctrl-V`, `Ctrl-Q`, `Ctrl-K`, `Ctrl-G` or `Ctrl-\` (keys after which Neovim waits for another), and any typed before Neovim has it | Neovim; then Eclipse types again |
| `:`, `/`, `?` in normal mode | Neovim, which opens its command line and draws it itself (ui2) over the editor's last row; the editor's text keeps the keyboard and every key goes to Neovim. Eclipse's Paste goes into Neovim's line (`nvim_paste`); Copy, Cut and Select All do nothing while it is open (`editor/CommandLineEditHandlers`) |
| `ZZ`, `ZQ`, `ZR`, and the file and tab commands (`:w`, `:wa`, `:q`, `:bd`, `:e`, `:tabn`, ... see docs/USER_GUIDE.md, "Command line") | Eclipse's save, Save All, close, open and tab switching; `ZR`, *Restart Neovim* |
| `gd`, `Ctrl-]`, `K`, `grn`, `gra`, `grr`, `gri`, `grt`, `gO`, `gt`, `gT` in normal mode (`gra` in visual mode too) | Neovim first, which hands them to Eclipse (below) |
| The left mouse button in normal and visual mode | Neovim's own mouse (`nvim_input_mouse`); Ctrl/Cmd+click, the right and middle buttons stay Eclipse's (docs/USER_GUIDE.md, "Mouse") |
| The left button and vertical wheel on a plug-in's floating window | Neovim, at that window's cell, also in a prompt's insert; not in an insert Eclipse types. With Ctrl or Cmd held they do nothing, nor do the right and middle buttons (docs/USER_GUIDE.md, "Floating windows") |
| The mouse wheel and touchpad in normal and visual mode | Neovim, which scrolls its window by the lines (or, sideways and with Shift, the columns, when word wrap is off) the system reports and drags the cursor, as `Ctrl-E` and `zl`; the editor follows. With Ctrl, Alt or Cmd held, and in insert mode: Eclipse (docs/USER_GUIDE.md, "The editor's size, scrolling and word wrap") |
| Eclipse mode (the Neovim toolbar button, the logo) | Eclipse, always |

## `Ctrl` keys

Eclipse looks at a `Ctrl` key before the editor does, so a letter only reaches Neovim if the plug-in
claims it. *Window → Preferences → Neovim → Ctrl Keys* has two check boxes per letter, each with
Vim's meaning beside it: **Normal** (normal and visual mode, and the `:` line) and **Insert** (insert
and replace mode, below). Ticked letters go to Neovim there, cleared ones keep their Eclipse shortcut.
On the `:` line a ticked `Ctrl+V` is Neovim's (insert the next key literally); `Shift+Insert`, or
`Ctrl+V` with its Normal box cleared, is Eclipse's Paste, which pastes into the line. Changes apply
at once.

In normal mode, by default every letter goes to Neovim **except these two**, on every system:

| Key | Eclipse (Windows, Linux) | Vim | Why it stays with Eclipse |
|-----|--------------------------|-----|---------------------------|
| `Ctrl+S` | Save | nothing in normal mode | Saving with the usual shortcut matters more than a key Vim does not use. |
| `Ctrl+Z` | Undo | suspend Neovim | Suspending makes no sense for an embedded Neovim, and Vim's undo is `u`. Eclipse's undo also undoes Neovim's changes, because they are applied to the Eclipse document, and the result is pushed back to Neovim. |

**`Ctrl+W`** goes to Neovim, though Eclipse closes the editor with it on Windows and Linux: it starts
Vim's window commands, which work on Eclipse's editors, each Vim window being an editor and each split
an editor stack (docs/USER_GUIDE.md, "Splits"; docs/design/SPLITS.md). `Ctrl+W s` and `v` split, `Ctrl+W h/j/k/l`
move, `Ctrl+W +` sizes, `Ctrl+W o` is `:only`; `Ctrl+W q`, `Ctrl+W Ctrl+Q` and `Ctrl+W c` close the
editor (as `:q` and `:close` do; in a floating window you entered, they and `:wincmd q` close that
window, as in Neovim); `Ctrl+W T` moves the editor out of its split, as a tab. Your own mappings of these keys win.
Eclipse's *Close* is still `Ctrl+F4` (and `Cmd+W` on macOS), the tab's close button, or `:q`; clear
the Normal box of `Ctrl+W` to give it back its Eclipse meaning (`:wincmd l` and `:split` work either
way).

Tick any of them to send it to Neovim instead.

**In a plug-in's floating window** that has Neovim's cursor (a picker's prompt), every
letter is Neovim's, whatever these boxes say, as while Neovim completes (`util/KeyContextRule`).
Why: the window has the keys, and an Eclipse command would act on the document behind it. Example:
`Ctrl+F` in Telescope's prompt is Telescope's, where it would open Find/Replace. The contexts are
applied again when the floats change (the key that opens a picker comes before its window), so
the boxes count again as soon as the window closes. A page editor (`:help`, `:messages`) does the
same for a window over it (`NeovimPageEditor.floatKeys`), every letter but `Ctrl+W`, which is
already the page's.

**"Keybinding conflicts occurred" in the Error Log.** Eclipse warns about this when a Java editor opens:
`Ctrl+I`, `Ctrl+O` and `Ctrl+T` have bindings of the Java editor (Correct Indentation, Quick Outline,
Quick Type Hierarchy) and of the plug-in, in contexts where neither is the parent of the other, so
Eclipse picks no command. The key then reaches the editor widget, and the plug-in sends it to Neovim
as usual: `Ctrl+O` still jumps back. The warning is harmless. Clearing a letter's check box removes
its conflict and gives the key back to Java.

### `Ctrl` with punctuation: `Ctrl-^`, `Ctrl-]` and the others

Vim names five more `Ctrl` keys after punctuation: `Ctrl-^`, `Ctrl-]`, `Ctrl-\`, `Ctrl-_` and
`Ctrl-@`. They are not in the preferences: they go to Neovim in normal and visual mode (in insert
mode Eclipse types, as for every key), unless an Eclipse key binding takes one first, as for any key. In ASCII each is the
punctuation's code minus 0x40 (`^` is 0x5E, `Ctrl-^` is 0x1E), and systems report them either as that
code or as the punctuation with `Ctrl` held; `util/KeyMapping` reads both, from one table.

| Key | Typed as (US keyboard) | Does |
|-----|------------------------|------|
| `Ctrl-^` | `Ctrl+Shift+6`, or `Ctrl+6` as in Vim's GUIs | edits the alternate file: toggles between two files' editors, the window moving along as for `Ctrl-O` |
| `Ctrl-]` | `Ctrl+]` | Open Declaration, as `gd` (below): Vim's tag jump, and the plug-in has no tags file |
| `Ctrl-\`, `Ctrl-_`, `Ctrl-@` | `Ctrl+\`, `Ctrl+Shift+-`, `Ctrl+Shift+2` | Neovim's meaning (`Ctrl-\ Ctrl-N`: normal mode) |

`Ctrl-[` is `Esc` (ASCII 27), as in Vim. On Windows, `Ctrl+Alt` is AltGr, which types `\` and `]` on
many keyboards, so a key with both is typed, not read as one of these.

### macOS

The bindings use the physical **Control** key on macOS, while Eclipse's shortcuts use **Command**
(`Cmd+S` saves, `Cmd+W` closes). So on a Mac all `Ctrl` letters can safely go to Neovim;
`Control+S` and `Control+Z` stay unticked, as elsewhere. A letter left to Eclipse there usually has
no Eclipse binding, and then does nothing.

`Cmd` keys never reach Neovim (`util/KeyMapping`). One that Eclipse has no binding for (say `Cmd+U`)
is left to Eclipse and does nothing; it used to reach Neovim as the bare letter, so `Cmd+U` undid
a change and `Cmd+P` put a register.

On Linux SWT reports the **Super** (Windows logo) key as `Cmd`, and the text widget would type the
letter of a Super chord the desktop does not take: `Super+U` put a `u` in the file. So outside macOS
the editor drops such a key: it is neither typed nor sent (`KeyMapping.dropsKey`). It is not sent as
Neovim's `<D-u>` either: unmapped, Neovim types that as the text `<D-u>` in insert mode and takes it
as `u` (undo) in normal mode.

### Characters that take two key presses: emoji

SWT's key event has room for one UTF-16 unit, and a character above `U+FFFF` is two: 😀 comes as two
key presses, `D83D` and `DE00`, and so do some Chinese and Japanese characters (𠮷). `KeyRouter`
holds the first half and sends both as one key (`util/CharacterHalves`); sent one by one, Neovim
read `??`, and `r` wrote a `?` and then opened a search. Half a character is never sent: any other
key drops the half that waits. `q:` and the pages (`:messages`, `:help`) join them the same way. The
second half goes where the first went, to Neovim or into the text Eclipse types, also when Neovim
reports another mode between the two. (Were the editor to run other work between them, a plug-in
that ends the insert right then would take half a character; SWT sends both without a pause.)

### Insert mode

In insert mode Eclipse types, so content assist, auto-indent and templates keep working, and the
`Ctrl` letters not ticked for insert mode keep their Eclipse meaning: `Ctrl+Space` for content
assist, `Ctrl+V` to paste (on Windows and Linux), and so on.

By default these ten go to Neovim in insert mode on Windows and Linux:

| Key | Vim | Eclipse shortcut it replaces there |
|-----|-----|------------------------------------|
| `Ctrl+W` | delete the word before the cursor | Close editor |
| `Ctrl+U` | delete back to where the insert began | — |
| `Ctrl+R` | insert a register (`Ctrl+R "`, `Ctrl+R a`, `Ctrl+R =`) | Run to Line, while debugging |
| `Ctrl+O` | one normal-mode command, then back to insert | Java: Quick Outline |
| `Ctrl+T` | indent the line | Java: Quick Type Hierarchy |
| `Ctrl+D` | unindent the line | Delete Line |
| `Ctrl+K` | enter a digraph (`Ctrl+K e :` types `ë`) | Find Next |
| `Ctrl+Q` | insert the next key literally (`Ctrl+V` stays Paste) | Last Edit Location |
| `Ctrl+N`, `Ctrl+P` | complete the word, with Neovim's list of matches (below) | New, Print |

| `Ctrl+X` | Vim's other completions (`Ctrl+X Ctrl+L` whole lines, `Ctrl+X Ctrl+F` file names; below) | Cut |
| `Ctrl+Y`, `Ctrl+E` | insert the character above, below the cursor; with the list open: keep the match, take it back | Redo, Quick Switch Editor |
| `Ctrl+G` | `Ctrl+G u` starts a new undo step; `Ctrl+G j`, `Ctrl+G k` move a line | Java: Find Declarations in Workspace |
| `Ctrl+H` | Backspace | Search |
| `Ctrl+I` | Tab | Correct Indentation |
| `Ctrl+J`, `Ctrl+M` | Enter | Incremental Find, Maximize |

`Ctrl+A`, `Ctrl+C` and `Ctrl+V` stay Eclipse's (select all, copy, paste): every program has them
there, and Vim's meanings for two of them have other keys (`Esc` for `Ctrl+C`; `Ctrl+Q` for
`Ctrl+V`). So do the letters that mean nothing in Vim's insert mode: `Ctrl+S`, `Ctrl+Z`, `Ctrl+F`
(save, undo, find), `Ctrl+B` and `Ctrl+L`. Each box can be ticked or cleared on the *Ctrl Keys*
page. On macOS, where Eclipse's shortcuts use Command, every letter with a Vim insert-mode meaning
goes to Neovim, `Ctrl+A`, `Ctrl+C` and `Ctrl+V` included.

**`Ctrl+C` while Neovim is busy.** Where `Ctrl+C` is Neovim's, it also interrupts a command or a plug-in that
does not end, as in a terminal: at once if Neovim has been busy for five seconds, else within ten seconds.
Keys typed before it still run afterward. Where it is Eclipse's (Copy), or if a plug-in does not let itself be
interrupted, *Neovim → Restart Neovim...* ends it.

**The Eclipse commands these keys had, while you type.** They are all still there in normal mode
when the letter's Normal box is cleared. In insert mode each has another key or a place in the
menus; the menu keys (`Alt+E`, then `T`) are Windows' and Linux's, as Eclipse's English menus have
them.

| Instead of | Other key | In the menus |
|---|---|---|
| `Ctrl+X` Cut | `Shift+Delete` | *Edit → Cut*: `Alt+E`, `T` |
| `Ctrl+Y` Redo (Windows; on Linux Eclipse's Redo was never `Ctrl+Y`) | `Ctrl+Shift+Z`: Eclipse's own key on Linux, and bound by the plug-in on Windows while Neovim owns the keys | *Edit → Redo*: `Alt+E`, `R` |
| `Ctrl+E` Quick Switch Editor | `Ctrl+F6` Next Editor, `Ctrl+Shift+E` Switch to Editor | *Window → Navigation* |
| `Ctrl+H` Search | — | *Search → Search...*: `Alt+A`, `A` |
| `Ctrl+J` Incremental Find | `Esc`, then `/`, which searches as you type | *Edit → Incremental Find Next* |
| `Ctrl+M` Maximize | double-click the editor's tab | *Window → Appearance* |
| `Ctrl+D` Delete Line | `Esc`, then `dd` | — |
| `Ctrl+I` Correct Indentation (Java) | `Esc`, then `==` | *Source → Correct Indentation*: `Alt+S`, `I` |
| `Ctrl+G` Declarations in Workspace (Java) | `Esc`, then `gd` for the declaration | *Search → Declarations → Workspace*: `Alt+A`, `L`, `W` |

Copy and Paste keep `Ctrl+C` and `Ctrl+V` (`Alt+E`, `C` and `Alt+E`, `P` in the menus).

To have one of them back while typing, clear that letter's Insert box.

**How it works: the sync point.** Neovim has not seen what Eclipse typed, so such a key first hands
it over: the typed text is re-typed into Neovim's open insert, the document is pushed, Neovim's
cursor goes to the caret, and then the key is sent. Neovim does the work, exactly as Vim: after
`foo bar`, `Ctrl+W` deletes `bar`; `Ctrl+U` deletes only what this insert typed; `.` later repeats
the whole insert, `Ctrl+W` included. Eclipse then types on. This takes about a millisecond; a key
typed in that moment goes to Neovim, as at the start of an insert, and Eclipse types the next one.

After `Ctrl+R`, `Ctrl+V`, `Ctrl+Q`, `Ctrl+K` (digraph), `Ctrl+G` and `Ctrl+\` Neovim waits for one
more key (a register name, a digraph's letters, a character code), so that key goes to Neovim.
Once Neovim has it, Eclipse types again, with content assist and the like: `Ctrl+R a` inserts
register `a`, and the next letter is Eclipse's. `.` still repeats the whole insert.
After `Ctrl+O`, Neovim runs one normal-mode command, and Eclipse types again when the insert goes on.

**Completion.** `Ctrl+N` and `Ctrl+P` (ticked by default) are Vim's own completion, done by
Neovim, with its list drawn under the word
([Completion](USER_GUIDE.md#completion-ctrl-n-ctrl-p)). The key is a sync point, and Neovim then
types until the completion has ended:

| Key | Does |
|-----|------|
| `Ctrl+N`, `Ctrl+P` | Completes the word before the cursor from the open files; pressed again, the next or previous match. |
| `Ctrl+Y`, `Ctrl+E`, while Neovim completes | Keep the match; take the completion back. Every `Ctrl` letter is Neovim's then, ticked or not. |
| any other character, while Neovim completes | Ends the completion and is typed by Neovim; the next key is Eclipse's again. |
| `Ctrl+X` and another `Ctrl` letter | Vim's other completions (`Ctrl+L` whole lines, `Ctrl+F` file names, `Ctrl+N` this file's words). `Ctrl+X` is ticked by default. `Ctrl+X Ctrl+O` is Eclipse's Content Assist, also while the list is open; not in an insert Neovim types to its end (recording, after a completion plug-in's key), where it is dropped. `Ctrl+X Ctrl+V` (a Vim command; it could run programs named in the text) is refused. |
| `Ctrl+X` `Ctrl+O` | Eclipse's *Content Assist* (`Ctrl+Space`), in place of Vim's omni completion. `Ctrl+X` then a plain key while Eclipse types: that key, as usual. While the list is open the two go to Neovim together, where `Ctrl+X` `s` is spelling and `Ctrl+X` `Tab` is `Ctrl+X Ctrl+I`. |
| `Ctrl+C` | Ends the insert as Neovim's `Ctrl-C` in a terminal: as `Esc` does, with a count's copies and `InsertLeave`, and `.` repeats it; your `<C-c>` mapping applies. |

Before 0.3.0, `vim.g.neovim4eclipse_completion_menu = 0` gave these keys to Eclipse's *Word
Completion* (`Alt+/`); the switch was removed, and they are always Neovim's completion. Eclipse's
Word Completion stays on `Alt+/`.

## Other keys

- `Esc` always reaches Neovim, including in insert mode, where it first hands Eclipse's typing to
  Neovim so that `.` can repeat it. When Eclipse takes `Esc` first (to leave linked editing, as in a
  Java rename or a template, or to close the completion popup), the same `Esc` still ends insert mode,
  as in Vim, where `Esc` closes the completion menu and leaves insert mode at once.
- `Enter` that accepts a rename you began in normal mode (`Alt+Shift+R`, then `ea` and a suffix, or
  `ciw` and a new name) also ends insert mode: the insert was only for the new name, as Vim's `ciw`
  ends with the change. A template inserted while you type (content assist's `fore`) keeps insert
  mode after its `Enter`, which puts the caret where the typing goes on (`util/LinkedEditInsert`).
- Any other key with an Eclipse key binding is taken by Eclipse first, in every mode: function keys
  such as `F3` (Open Declaration) and most `Ctrl+Shift+...` and `Alt+Shift+...` shortcuts.
- The `z` fold commands (`zo`, `zc`, `zM`, ...) are Neovim's like any normal-mode key. In an editor
  that folds they act on Eclipse's folds, which are mirrored into Neovim. There `zf`, `zF`, `zd`,
  `zD`, `zE` and `:fold` go to Eclipse, which holds the folds: `zf` makes a fold in Eclipse (and so
  in Neovim), and `zd`, `zD` and `zE` delete only such folds (docs/USER_GUIDE.md, "Folding"). The
  keys are caught by buffer-local mappings of the two keys, and, when they are typed too slowly for
  a mapping, by a key watcher that drops the second key while Neovim's pending command is `z` and
  does what the mapping does (docs/design/FOLDING.md, 3.5); `:fold` is caught when its line runs,
  like the host commands. In an editor that cannot fold they are Neovim's own.
- Keys Eclipse has no binding for reach Neovim in normal and visual mode: `Alt+letter` as `<A-x>`
  (`Alt+Shift+A` as `<A-A>`, `Alt+1` as `<A-1>`, `Alt+<` as `<A-lt>`), `Ctrl` with a character that
  is no Vim Ctrl key as `<C-2>` or `<C-lt>`, arrows, `Home`, `End`, unbound function keys as `<F5>`
  and so on. On macOS, an Option key that types a character (`Option+A` is `å`) types it.

## Keys Neovim hands to Eclipse: `gd`, `Ctrl-]`, `K`, `gr*`, `gO`, `gt`, `gT`, `ZZ`, `ZQ`, `ZR`

Some normal-mode keys mean something only the IDE can do. The plug-in maps them in Neovim to a small
Lua function that sends an `eclipse_action` notification back to Eclipse (`core/IdeAction`), so Neovim
still handles counts, the `g` prefix and arguments (`fZ` finds a `Z`; it is not the start of `ZZ`).
`ZZ` and `ZQ` send the host commands `:x` and `:q!` instead, which act on the file Neovim is in, and
`ZR` sends `:restart`:

| Key | Eclipse runs |
|-----|--------------|
| `gd` | the command bound to `F3` in this editor (Open Declaration in the Java editor); in an editor without one (the plain Text Editor), or where that command cannot run (another plug-in may bind `F3` for every text editor), Neovim's own `gd` (the word's first use). The Generic Editor binds `F3` to Open Hyperlink, which is also how Language Server files go to a definition; there `gd` does what `F3` does where the editor knows a definition under the cursor, and is Neovim's own `gd` elsewhere. In short: `gd` goes to a definition when Eclipse knows one, else it is Vim's `gd`, so a plain `.txt` file behaves the same in the Text Editor and the Generic Editor. URLs and file paths are not followed by `gd` in either; that is `Ctrl`+click |
| `Ctrl-]` | the same as `gd` (Vim's jump to the tag under the cursor; Neovim's language-server setup sends it to the definition too) |
| `K` | Show Tooltip Description (`F2`): the hover information |
| `grn` | Rename: the command bound to `Alt+Shift+R` in this editor (Java's Rename refactoring) |
| `gra` | Quick Fix (`Ctrl+1`), in every text editor; in visual mode (`v`, `V`) on the selection, so Quick Assists such as *Extract Local Variable* work on it. The selection Eclipse shows is Neovim's, as `'selection'` makes it: with `exclusive`, the character under the cursor at the end is left out |
| `grr` | References: the command bound to `Ctrl+Shift+G` (Java's References in Workspace; the Generic Editor's Find References for Language Server files) |
| `gri` | Open Implementation (Java) |
| `grt` | Open Declared Type (Java): the type of the variable or expression under the cursor, as `Ctrl`+click offers it |
| `gO` | Quick Outline (Java's `Ctrl+O`, which is Neovim's `Ctrl-O` here) |
| `gt`, `{N}gt` | next editor tab, or tab N |
| `gT`, `{N}gT` | previous editor tab, or N tabs back |
| `Ctrl-O`, `Ctrl-I` | Neovim's own while its jump history has an older (newer) entry; at its end, Eclipse's Back (`Alt+Left`) or Forward (`Alt+Right`), with the count. Each editor is a Neovim window with its own jump history, and switching editors in Eclipse (a tab click, `Ctrl+F6`, `F3`) is no Neovim jump, so `Ctrl-O` after a tab click goes back through Eclipse's history instead of doing nothing. Back steps over the switches the plug-in made itself for Neovim's jumps (those are in Neovim's history already), and `Ctrl-I` retraces `Ctrl-O` (`editor/NavigationHistorySteps`, [design/WINDOWS.md](design/WINDOWS.md), E2). As Eclipse's Back does, they can reopen an editor you closed (`:bd`); Neovim alone would not. A place whose file was deleted since is stepped over: Eclipse's Back would open an error page there. Not where `init.lua` maps the key itself |
| `ZZ` | save the editor if it has changes, then close it (Vim's `:x`); a failed save keeps it open. In a floating window that shows no file, Neovim's own |
| `ZQ` | close the editor without saving (Vim's `:q!`). In a floating window, Neovim's own: it closes that window |
| `ZR` | *Neovim → Restart Neovim...*, which asks first (Neovim 0.13's `:restart`, whose own restart would leave the editors without a Neovim). In a floating window too: there is one Neovim |

`grn`, `gra`, `grr`, `gri`, `grt` and `gO` are Neovim's own defaults for a language server
(`:help grn`); here Eclipse is that server, so they run its commands. Where the editor has no such
command (Rename in a plain text file) a message on Neovim's line says so:
`grn: Rename is not available in this editor`. `grx` (run a code lens) has no Eclipse counterpart
and stays Neovim's. Which Eclipse command each key runs, and how it is found, is one table in the
code (`core/IdeKeys`), which also makes Neovim's mappings.

These mappings are made after your `init.lua` runs, so they replace your own mappings of those keys,
except `Ctrl-O` and `Ctrl-I`: those keep yours, and that is also how to turn their fallback off,
for Vim's exact "nothing at the end of the history":

```lua
vim.keymap.set('n', '<C-o>', '<C-o>')
vim.keymap.set('n', '<C-i>', '<C-i>')
```

A count larger than the jump history (`5<C-o>` with two older jumps) does nothing, as in Neovim;
only with no older jump at all does `Ctrl-O` go to Eclipse. Whether Neovim gets `Ctrl+O` and
`Ctrl+I` at all is the *Ctrl Keys* preference (above); cleared, they are Eclipse's own keys and
none of this applies.
To keep Neovim's meaning instead, put this in `init.lua`:

```lua
vim.g.neovim4eclipse_ide_keys = 0   -- or false
```

`ZZ`, `ZQ` and the `Ctrl-O` / `Ctrl-I` fallback stay either way: Neovim's own would quit the embedded Neovim, which every
editor shares.

## Where this lives in the code

- `util/VimCtrlKeys`: the letters, their defaults (`ECLIPSE_BY_DEFAULT`), and what each does in Vim.
- `prefs/CtrlKeysPage`: the check boxes (`CtrlKeysPreferencePage` gives it the plug-in's store).
- `core/lua/setup.lua` and `core/lua/ide_keys.lua` (`LuaScripts.SETUP`, `IDE_KEYS`) and `editor/IdeActions`: the keys handed to Eclipse.
- `editor/VimKeyContexts`: activates the contexts of the letters sent to Neovim.
- `editor/EditorKeyContext`: when they are active: while the editor's text has
  the keyboard and Neovim owns the keys. A page editor taking the keyboard turns every editor's
  contexts off before its own Ctrl+W context goes on: SWT may report the page's focus-in before the
  text's focus-out, and two active Ctrl+W bindings are a conflict Eclipse resolves by running
  neither.
- `core/KeyRouter`: decides who handles every other key (unit-tested in `KeyRouterTest`);
  `editor/KeyInterceptor` is the SWT listener that feeds it.
