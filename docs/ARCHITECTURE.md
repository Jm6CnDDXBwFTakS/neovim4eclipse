# Architecture

What the plug-in does and why. For the Eclipse and Neovim concepts it is built on (bundles,
`plugin.xml`, editors, key bindings, msgpack-rpc, `nvim_input`, buffer events), read
[LEARNING.md](LEARNING.md) first; [GLOSSARY.md](GLOSSARY.md) says which words are Eclipse's and which
Neovim's (an editor tab is no tab page).

## Goals

- Use **real Neovim** for modal editing (not a Java reimplementation of Vim).
- Keep Eclipse IDE services available on the same buffer (save, build, content assist).
- Remain understandable for a single maintainer: small surface, explicit threading, few singletons.

## Runtime components

```text
┌─────────────────────────── Eclipse UI thread ───────────────────────────┐
│  StyledText ──VerifyKeyListener──► KeyInterceptor                       │
│       ▲                              │ inputAsync (queue only)            │
│       │ setSelection / caret / text  │                                    │
│  BufferSynchronizer / Controller ◄───┼── listeners (mode, cursor, visual) │
└──────────────────────────────────────┼──────────────────────────────────┘
                                       ▼
┌──────────────────────── input executor (single thread) ─────────────────┐
│  NeovimSession.input / command                                          │
│       nvim_input / executeCommand / get_mode / get_cursor / execute_lua │
└──────────────────────────────────────┬──────────────────────────────────┘
                                       ▼
┌──────────────────── nvim --embed (core/rpc client) ─────────────────────┐
│  one buffer per document ◄── nvim_buf_set_lines / lines_event           │
│  ui_attach(TERMINAL) for input processing                               │
└─────────────────────────────────────────────────────────────────────────┘
```

**When the session ends.** A session lives as long as both Neovim's process and its channel to
Eclipse (`NeovimConnection.isAlive`): an attach after either ends starts a new Neovim. The two
can end apart. Neovim exits (`:qa!` past the `:` line, a crash, a kill): the channel ends with it.
Or the channel closes and Neovim runs on: `:detach` and `:connect`, run past the `:` line (a `<Cmd>`
mapping, `vim.cmd`), close the UI's channel and keep the server for a terminal to attach to later.
Here nothing could reach that server, so when the channel ends without Eclipse closing it, the
connection ends the process too (`RpcChannel.onUnexpectedEnd`): one check where every route to a
closed channel ends, whichever command closed it. Then it starts a new Neovim for the editors, as
after a `:restart` past the `:` line (`NeovimConnection.onRanOn`, the session's restart handler,
`Activator.restartAfter`): the editor in front would otherwise stay on the ended Neovim, its keys
typed into the file as Eclipse's. The same holds when the reader itself fails while Neovim runs
(output that is not MessagePack, such as a plug-in's `io.write` to stdout): the channel has ended,
and Neovim is replaced. A Neovim that exited (a crash, a kill) is replaced the same way. The new one
says in a line that it is new, except after a `:restart` (`NeovimLeftNotice.sayReplaced`): the editors
look as before, but the undo history is gone. One that keeps crashing is not restarted in a loop: a new one is started only after a Neovim that
took a key or a click (`NeovimSession.tookInput`); after any other, none starts until *Restart
Neovim*, and a dialog says why (`editor/NeovimLeftNotice`). The other way round,
a `silent detach!` in the user's `init.lua` would keep Neovim running once Eclipse's channel
closes, after Eclipse was killed say: once the configuration has run, the plug-in sets the channel back to `detach = false`
(`nvim_chan_set`), so that Neovim exits with it. A Neovim that exits by itself closes its channel
before its last steps (removing its swap files), so the connection waits a moment for the exit
before it ends the process.

`:restart` past the `:` line is the third case: Neovim starts a new server, then quits with `:qall`,
and would attach its UIs to the new one. Eclipse's channel is to the old Neovim, so the new server
would run on unseen. `core/lua/setup.lua` ends it at `VimLeavePre` (one of the old Neovim's job
channels, running its program with `--embed`; the restart starts it before the `:qall`) and tells
Eclipse, which then runs *Restart Neovim* without asking (`Activator.restartAfter`): the editors
follow a new Neovim. The quit net leaves the `:qall` of a restart alone (`v:exitreason`), so no
editor closes.

**Only after a Neovim that took the user's input** does either case start a new one without asking
(`NeovimSession.tookInput`, set once Neovim took a key or a click, `KeyInput.type` and
`KeyInput.mouse`, and `NeovimSession.gridMouse` for a click on a page, a float or the command-line
window). A Neovim that left before any was told to by code that runs without a key, such as an
`init.lua` autocommand that runs `:detach` at `FileType`. (One at `VimEnter` ends Neovim before its
start is over: a failed start, with its own notice, tried again only at the next attach.) The next Neovim would run that code too and leave as
well, and Eclipse would start one after another for as long as it ran. Instead `restartAfter`
detaches the editors, which keep their text, stops the session, and says why in a dialog
(`editor/NeovimLeftNotice`). It also holds Neovim (`Activator.held`): `getOrCreateSession`, the
one place every start passes, then starts none (`util/NeovimHeldException`, taken quietly by an
editor's attach) until *Restart Neovim* or *Get Neovim*'s restart clears it. Holding at the start
rather than on each route to it matters: closing the dialog activates the window, whose listener
attaches the editor in front, and a hold on that route alone would leave the next one open. The
decision is one check where every automatic restart passes, on a fact the ended session holds: a
key that ran the command counts, a mapping's too, so a `:restart` the user typed or mapped
restarts as before.

## Key design decisions

### 1. Neovim owns the buffer (except while typing)

In normal, visual and operator-pending mode every key goes to Neovim and is swallowed; Neovim mutates
its buffer and Eclipse applies `nvim_buf_lines_event` as minimal edits (`LineRangeEdit`). Neovim
reports whole lines, but the edit is trimmed to the characters that change: Eclipse features that
track positions need that. In a linked rename (Alt+Shift+R), `ciw` on the name must arrive as
"replace the name"; "replace the line" would end the rename. An event without a changedtick is
dropped (`NotificationBridge.onBufLines`): it is `'inccommand'`'s preview of `:s`, which changes the
screen and not the buffer, and Neovim sends nothing when the preview ends, so applied it would stay
in Eclipse's document after Esc.

In **insert mode Eclipse inserts the characters itself** (no flicker, content assist and IME
keep working); in replace mode (`R`) Neovim does. On `Esc` the document is pushed to Neovim (`BufferSynchronizer.pushDocumentToNeovim`)
and *then* `<Esc>` is sent. A push replaces only the lines that differ (`LuaScripts.SET_LINES_MARKED`), so it adds no
undo step when nothing changed and keeps the marks of untouched lines, also of those between two changed
places (Eclipse's Rename; `LuaScripts.SET_DIFFERING`). A few keys (`p P x X s ~ . u <C-r>`) and every `:` command are followed by
a full re-sync instead of trusting line events alone (`NvimKeys.isBufferMutating`).

Changes **Eclipse makes by itself outside insert mode** (a format, a refactoring, Organize Imports,
Eclipse's undo, a revert or `:e!`), and in an insert Neovim types (a paste with the mouse while a
macro is recorded), are pushed too (`BufferSynchronizer.pushLocalChanges`): a document
listener queues one push on the input thread, coalescing a burst of edits, and ignores the changes the
plug-in itself applies from Neovim. Without it, Neovim's next edit would be applied at stale line
numbers. What Neovim changes by itself around that push is dropped or applied by its place before or
after Neovim's answer to the push ("Neovim's changes around a push" below).
After the push Neovim's cursor is moved to Eclipse's caret, or to the start of Eclipse's selection:
Eclipse's undo selects the line it brings back, and inserting that line above Neovim's cursor would
otherwise leave the cursor one line too low. Neovim reports that lower line too, and the caret must not
follow the report before it is read, or the wrong line would be sent back: so from before the push
until the cursor is placed, `CaretSync.pushThenPlaceCursor` holds Neovim's cursor reports back.
The other way round, a caret move in the middle of Eclipse's change is not sent
(`CaretSync.leaveCursorToPushDuring`): the widget moves the caret along with its text, to a line number
that Neovim's text does not have yet. Example: three lines added above a caret on line 2. "Line 5" put
Neovim's cursor on line 5 of the old text, whose place in the document is line 8, and the caret went
there. The push places the cursor. A move Eclipse makes after its change (its undo's selection) is sent;
it is queued behind the push.
In visual mode both ends of Neovim's selection go to Eclipse's (`CursorPort.followSelection`,
`LuaScripts.FOLLOW_SELECTION`): with the cursor alone, *Move Lines* on a `Vj` left the other end on its old line
number, and `d` deleted another line than the marked ones. The cursor stays at the end the caret is at. If
Eclipse marks nothing, or the selection was a block, visual mode ends.
The comparison after a save (`checkAfterSaveAsync`) leaves a change that waits for this push to it: an
undo back to the saved text makes the editor clean, as a save does, so the comparison is queued first,
and it places no cursor.

**While Eclipse types in insert mode, Neovim's cursor reports are dropped** (`CaretSync.onNeovimCursor`).
Neovim's lines lack the typed text until `Esc`, so a caret move sent to Neovim comes back clamped to
its old line (`CursorMovedI`). After `O` above a class's `}`, a method signature and Enter, the caret
jumped from column 5 of JDT's new indented line to column 1, the length of Neovim's `}` there. No key
reaches Neovim while Eclipse types, so such a report is only that echo; in a Neovim-driven insert
(macro, block insert) the reports apply as usual.

Eclipse can also change the document **in reaction to a change applied from Neovim**: in a linked
rename, `x` on the name is copied to every other occurrence, inside the same `IDocument.replace`.
`BufferSynchronizer` counts the document changes while it applies one; more than one means Neovim
is behind, so the result is pushed, and Neovim's full-text syncs are skipped until then (they would
undo the copies). That push runs as soon as the key is handled, before Neovim takes the next one and
before Eclipse types in an insert the key began or was typed in (`BufferPort.runBeforeNextKey`,
`KeyInput.finishKey`): Neovim reports whole lines, so a second `x` on `foo = foo`, typed at once, came
with the copy missing and took it back, which ended the rename.

Until the push Neovim's line lacks the copies, and `util/LinkedCopies` keeps them for two uses:

- *Neovim's cursor column* counts its own line: after `ciw` on the second name it is 6, where Eclipse's
  line is ` = ;`. The column is moved past the copies (`CaretSync.findNeovimColumnsWith`); taken as it
  was, the new name was typed after the `;`.
- *One key can change the line several times*, with no moment for a push in between: `Ctrl-W`, which
  Neovim carries out letter by letter, `.` repeating a `ciw`, a mapping to `ciwbar<Esc>`. Each time
  Neovim's new line is compared with its line before, and only the difference goes into the document,
  past the copies (`LinkedCopies.neovimChanged`). A change that reaches into text a copy replaced has no
  place there: Neovim's line is then taken as it is, and the rename ends.

The **first push into a new buffer** loads the file and is not an undo step (`LuaScripts.LOAD_WITHOUT_UNDO`,
Vim's `:help clear-undo`), so `u` right after opening a file does nothing, as in Vim.

### 2. Ordered async input

`VerifyKeyListener` must return quickly. Keys are enqueued on a **single-thread executor** so sequences like `ciw` stay ordered without blocking SWT.

### 3. Visual selection

When mode is `v` / `V` / Ctrl-V, after each key the state snapshot reads `getpos('v')` and `getpos('.')`. Characterwise and linewise
selections are mapped onto `StyledText.setSelection`; a blockwise selection is painted as an overlay (see "Blockwise visual").

**The mouse is Neovim's too** (normal and visual mode). `editor/NeovimMouse` puts a display filter in front of
the editor widget and swallows the left button's press, drag, release and double-click event (`event.type =
SWT.None`), so the widget neither moves its caret nor selects. Each becomes a `core/MouseInput` (the document
line and byte column of the character under the pointer, Shift and Alt as `S`/`A`), which the session hands to
`KeyInput.mouse`: `LuaScripts.MOUSE` finds the character on Neovim's screen with `screenpos()` and calls
`nvim_input_mouse`, then the state is read as after a key. Neovim does the rest: one click moves the cursor, two
select a word (from a bracket, up to its match), three the line (`V`), four a block, a drag selects, Shift+click
extends, `'mouse'`, `'mousetime'` and `<2-LeftMouse>` mappings apply, and a click while recording is recorded.

- *A click off Neovim's screen.* Neovim's window shows what the editor shows (section 9), so a clicked character
  is normally on its screen. It is not when Neovim's window is scrolled further than Eclipse can scroll
  (near the end of the document: `Ctrl-E` on the last lines), or for a moment while a scroll is on its
  way. The script then scrolls Neovim's window for a press; for a drag in visual
  mode it moves the cursor there (which extends the selection, as the drag would; scrolling first would lose the
  drag's start); a first drag goes to the nearest edge of Neovim's screen. Measured: about 0.2 ms per event, the state
  read included.
- *Drags are merged.* Mouse moves can come faster than Neovim answers; `util/LatestValue` keeps only the newest
  drag until the input thread sends it, and a release still comes after it.
- *Stays Eclipse's:* insert and replace mode and Eclipse mode (all of the mouse), Ctrl+click and Cmd+click
  (hyperlinks; on macOS also the context menu), the right and middle buttons, moves without a button (hovers).
- *Dropped:* an event while Neovim waits for the rest of a command (`f`, `r`): Neovim would not run the script
  until then.
- With `'mouse'` empty (or without `n`/`v`) a press only moves the cursor, as before the mouse was forwarded.

### 4. UI chrome

- **Mode status**: `ModeStatusContribution` in Eclipse's status bar; Neovim's status line under the
  text (`StatusLineRow`).
- **Caret**: block vs thin via SWT `Caret` size (`CursorStyleController`); Eclipse's own width comes back when Neovim leaves the editor.
- **Ex / search**: Neovim draws its own command line, prompts, pager and messages (its ui2, in
  floating windows), and the editor copies their cells onto its command line row, under the status
  line, like any float's (see
  "Command line" and "Messages and output" below). No widget takes the keyboard from the editor's
  text: every key goes on to Neovim, which edits the line itself.

### 5. Auto-attach

`EditorAttachManager` + `EarlyStartup` register `IPartListener2` so opening/activating a text editor attaches Neovim, once it is the page's active editor: Neovim follows the editor Eclipse makes active. An editor that only opens is left alone, such as the new half of Eclipse's *Toggle Split Editor* on macOS, where the first half stays active. One controller is active at a time (switching editors detaches/reattaches).

The manager keeps that controller (`NeovimEditorController`) to itself. Code that needs the attached editor asks the
manager, which makes the checks in one place (is there one, is it still open, is it this editor's):
`attachedEditor()`, `isAttachedTo(editor)`, `isNeovimModeOn(editor)`, and, to act there, `sendKey(key)`,
`toggleNeovimMode(editor)` and `showMessage(editor, ...)`. These three return `false` if there is no attached editor, the
last two also if it is another one. Example:
`HostCommands.showMessage` then uses Eclipse's status line instead. A command that needs something else of the editor gets
a method there, not the controller: it is closed at each switch, and code that kept one would act on an editor the
user has left.

### 6. One Neovim buffer per document

`EditorAttachManager` keeps a `DocumentBuffer` per open `IDocument` (two editors on one file share
it) in a `core/EditorBuffers` (the bookkeeping, unit-tested without Eclipse) and passes it to the controller, whose attach push (`sync/DocumentPush`) calls
`NeovimSession.showBuffer` first. If that fails, the document is not pushed (it would overwrite the
buffer Neovim is in, another file's), but the editor listens for Neovim's changes again. No later push of
the editor's goes to another file's buffer either (`BufferPort.isOtherDocumentAttached`): if Neovim did not even
make a buffer for the document, it gets the text when the user leaves the editor and comes back. Buffers are
listed, named after the file path, without a swap file or filetype detection, and `buftype=acwrite`:
Neovim never writes them itself; a write (`:w`, `:update`, `:bufdo update`, `vim.cmd.write()`) runs their
`BufWriteCmd` hook (`core/lua/document_buffer.lua`: a module the session sends once, whose
`setup(buf)` `LuaScripts.DOCUMENT_BUFFER` calls for each editor's buffer), which sends the
`eclipse_write` request with `v:cmdarg`
(`++p`) and waits: `EditorAttachManager.saveForNeovim` saves the document on the UI thread (waiting at
most 30 s) and answers `[error, message]` (`core/DocumentWrite`); the hook echoes the message, Vim's
`"a.txt" 12L, 140B written` (`util/WrittenMessage`), which Neovim does not give for an `acwrite` buffer.
The hook compares the written name with the editor's file (`b:neovim4eclipse_file`, not the buffer's
name, which `:saveas` and `:file` change): another name is a copy (`:w other.txt`, request kind
`"copy"` with the full path), which `editor/OtherFileWrites` writes in the editor's encoding, through
the workspace inside a project, never over unsaved changes in another editor, never without `!` over a
file behind one of Eclipse's own links, which Neovim cannot see (`editor/WritePlace`), and without touching
the editor or `'modified'`. Only Eclipse can tell that such a link leads to the editor's own file: that "copy" is
a save (`OtherFileWrites.isOwnByAnotherName`). Some lines (`:5,10w part.txt`, `FileWriteCmd`) and appends (`:w >> log.txt`,
`FileAppendCmd`) send the lines between the marks `'[` and `']` (kinds `"lines"`, `"append"`; the text
cut by `util/TextLines`); both are refused for the editor's own file, saved only whole. `:saveas new.txt`
renames the buffer, then writes it under the new name: kind `"saveas"`, which `OtherFileWrites.saveAs`
carries out as Eclipse's Save As without the dialog (the document provider saves to the new input,
then `replaceInputKeepingBuffer` moves the editor, keeping the Neovim buffer). A `BufFilePost` check
puts the old name back after a rename Neovim made by itself (a script's `:file`, a plug-in's
`nvim_buf_set_name()`) or a refused `:saveas` (which had swapped names with a buffer of the new name, a quickfix
entry's, say: that one gets its name back too). A `:file new.txt` on a `:` line in an editor's own
document buffer (typed, a `:` mapping, a macro) never renames the buffer: `LuaScripts.HOST_COMMANDS`
hands it to Eclipse (elsewhere, in a float or a plug-in's buffer, it stays Neovim's) (`util/HostCommand` kind
`RENAME`), and `editor/FileRenames` runs Eclipse's resource Rename or Move refactoring on the file
(what is allowed: `util/FileRename`); Eclipse moves the editor along, and
`EditorAttachManager.onInputChanged` keeps its buffer under the new name. The resource refactoring
changes nothing inside a file, so a Java file is refused (its class would keep the old name) and
left to JDT's Rename (`grn`). Writes and renames under another
name also leave an empty, unloaded buffer of that name (Vim's alternate file); the hook wipes it once
the command is over, or an editor opened on that file later could not give its buffer that name.
`:wq`, `:x` and `:exit` (and `ZZ`) in an editor are Neovim's write, `:w` or `:update`, then Eclipse's
`:q` (`LuaScripts.HOST_COMMANDS`' `write_quit`): so the write is the one `:w` is, with its checks
(E13, the copy, an untitled editor saved as the file, `++p`), and the editor closes only when the
hook recorded the write (`document_buffer.lua`'s `writes`), never because no error was raised (under
`:silent!` a failed write raises nothing). A failed `:wq!` keeps the editor, as Neovim keeps its
window. `:wa` stays Eclipse's command (`util/HostCommand`): it saves editors that have no buffer. Before
it, and before `:wqa` and `:xa`, Neovim writes the changed files that have no editor
(`host_commands.lua`, `write_own`): Eclipse has no text of theirs to save. The same list (`own_changed`)
decides whether Neovim may end or be left without a word. `:qa` is refused while it is not empty (E162), and `:qa!` drops those
changes, since Neovim runs on and a later `:wa` would write them. Before *Restart Neovim* and before Eclipse
closes (`editor/NeovimExit`, an `IWorkbenchListener`), Eclipse asks Neovim for the names at that moment,
waiting in the event loop for at most two seconds, and the question names them (`util/ChangedWithoutEditor`).
Eclipse calls the listener for an exit and for a restart alike and does not say which; the question says
*Restart Eclipse* when the call came through `IWorkbench.restart` (`NeovimExit.restarts`).
No answer is not taken for "none": the question then says that it could not be checked, so a stuck Neovim
keeps nobody from closing Eclipse. A file whose read was refused (a
pipe) is not written either: its buffer is `'readonly'`, which stops every other write command too. An error fails the write as a real failed write does
(`nvim_echo` with `err = true`, which works like `:echoerr`): Neovim shows it, `vim.cmd('w | q')` stops before
quitting, and `:bufdo update` stops at that buffer, which stays `'modified'`. `'modified'` follows Eclipse's
dirty flag: `EditorAttachManager` listens to each editor's `PROP_DIRTY` and calls
`NeovimSession.setModifiedAsync` (`LuaScripts.SET_MODIFIED`), and every push of Eclipse's text sets it
again (writing lines marks a buffer modified, though a revert is not dirty). So `:update` writes exactly
the files Eclipse would save, skips the others, and `:ls` shows `+` for unsaved ones. The same script sets
`'fileformat'` to how the document's lines end; `:set ff=dos` has Eclipse convert them
(`eclipse_file_format`, `sync/LineDelimiters.convert`; docs/PLATFORM.md, "Line endings"). Only the attached buffer's cursor reports reach Eclipse.

Neovim can change any of those buffers (`:bufdo %s/old/new/g`), and Eclipse can change a document
whose editor is in the background (a rename refactoring). Every document with a buffer therefore has a
`sync/UnattachedDocumentSync`, kept by `EditorAttachManager`, that carries changes both ways while the
document is not attached: `NeovimSession` routes the line events of a document buffer that is not
attached to that document's listener (`core/DocumentBufferPort`), which applies them with `asyncExec`
(the RPC thread must not wait, or `:bufdo`'s `BufEnter`s would queue up behind the changes); and each
change Eclipse makes to the document is pushed to its buffer (`setDocumentBufferLines`, which drops the
echo of its own write). While the document is attached, `BufferSynchronizer` does the pushing. As the
editor lets go, it hands over (`BufferSynchronizer.handOverTo`): it says what Neovim has of Eclipse's
changes, and passes on a change of Neovim's that was still on its way (`dd`, then at once another
editor). A change that nobody heard, since the editor stopped listening right after it was chosen, goes
to the document as well (`core/ChangeRoute`). And a push of the editor's that comes to run after it
closed is made by the document's sync in its place (`UnattachedDocumentSync.pushNow`), so before the
keys queued behind it. Example: Eclipse adds a line, `x`, another editor, all in one go: typed on the
text without that line, the `x` would report its changed line under an old number, over another line of
the document. On detach, one push leaves the buffer equal to the document, and records the document's modification
stamp in its `DocumentBuffer`. Any line event Neovim sends for the buffer clears it; an attach whose
document still has that stamp skips its push (`DocumentPush`), so switching back to an unchanged
editor reads neither the whole document nor the whole buffer. Both sides changing the same document at once
is applied in arrival order, each change of Neovim's to the lines it was made to, as in the attached
editor (`util/UnpushedEdits`; "Neovim's changes around a push" below). Example: a refactoring puts an
`import` on top of a background file just as a plug-in's timer changes Neovim's line 3, which is the
document's line 4 by then. Three things are special here:

- A change that comes while a push is on its way is not dropped: one from before Neovim's answer is of the
  text before the push (`UnattachedDocumentSync.Write`), and finds its lines by the record of that text.
- A change without a place (it reaches into lines Eclipse edited) is dropped, and so is every later one until
  Neovim has Eclipse's text from the push that follows: a dropped change leaves Neovim's line numbers
  unknown. That push is queued only while the document has no editor in front, since the attach and the
  detach push anyway, and one from here would run amid an insert (`pushSoon`). An attach that Neovim does
  not answer in time pushes nothing. The editor's synchronizer then takes Neovim's lines as unknown until a
  push of its own (`BufferSynchronizer.pushNotMade`).
- A push is waited for as long as Neovim is busy ("Threading rules"). One that a plug-in's handler holds up by
  waiting itself (`vim.wait()`) is given up after five seconds, and may still arrive, later, and over what Neovim
  changed since.
  Each keeps a record of its own (`lateWrites`), so Neovim's line numbers count again from the late answer
  on. Example: a plug-in waits for six seconds on each push and then changes line 1 itself. Its change goes
  in. Dropped, it would be pushed out of Neovim, and the plug-in would start again, without end.
- The editor hands its own record over as it lets go (`BufferSynchronizer.close`), and a document that
  takes a renamed file's place gets the old document's (`moveTo`). A push made in a closed editor's place
  (`pushNow`) does not trust that record: at `Esc` Neovim has got the typed lines already, as keys.

`tests/text` `BackgroundRaceTest` plays thousands of random orders of the three threads and checks that no line
is lost that neither side took out. A Neovim change that does not fit the document at all is logged.
A push writes over a change Neovim made after the push had read the document. The document gets that change,
and Neovim gets it back with a second push (`UnattachedDocumentSync.pushAgain`). One follows also when a push
was given up, since the first still arrives, later. Example: a refactoring and
a plug-in's timer change two lines of a background file within a few milliseconds.

Eclipse can also give an open editor a new input itself, and with it a new `IDocument`: a rename or
move of its file (`AbstractTextEditor`'s `elementMoved` calls `setInput`), File › Save As, or an
editor reused for another file. The text editor fires `PROP_INPUT`, which `EditorAttachManager`
hears on the text editor itself (a multi-page editor's page moves to the renamed file on its own,
while the multi-page editor keeps its input), and `onInputChanged` binds the editor to its new
document (`rebind`): the old document's controller and syncs stop, and the editor is attached again
if it was attached. When the editor moved with its file (the old file is gone, or the new input
came during a Save As: `editor/SaveAsWatch`, an execution listener on the Save As command, or
`util/SaveAsFrames`, which finds the editor's `doSaveAs` or `performSaveAs` on the call stack, for
the Save As paths without the command, such as the prompt for a file deleted while open) and every clone sharing the document moved too, the Neovim buffer moves to
the new document and is renamed after the new file (`NeovimSession.renameBufferAsync`,
`LuaScripts.RENAME_DOCUMENT_BUFFER`): its number, undo history and marks stay. The new name is
recorded in `DocumentBuffer` at once, so a Neovim started by Restart Neovim makes the buffer under
it.

A new Neovim has no buffers, so after its first attach every other document that had one gets one again,
in no window (`EditorAttachManager.openInBackground`, `UnattachedDocumentSync.open`): the buffer first,
then the document's text as it is at that moment, unsaved changes included. (Except where the user's
config already changed that file as Neovim started: its editor takes that change once it is shown, as for
any file Neovim changed before it had an editor.) The rule: after an attach,
each document with a buffer in the plug-in has one in the Neovim that runs. Without it Neovim takes such a
file for one no editor shows (`project_files.lua`), reads it from disk and writes it itself: `:cfdo
%s/foo/BAR/ | update` after a restart wrote the file of a background editor without its unsaved changes,
and the editor did not show the substitution.

An editor reused for another file gives its buffer up instead, as that file's text must not get
the old one's undo history; that holds for a file with the same text too (two empty files), which
is why "moved" is not read from the text. The plug-in's own input changes (a new file's first `:w`, `:saveas`)
keep the buffer through `replaceInputKeepingBuffer`. In both, the sync of a document in the background
moves to the new document (`UnattachedDocumentSync.moveTo`) and passes on what is still on its way to the
old one. Example: Neovim is busy, and the user types `x` in `a.txt`, goes to another editor and renames
`a.txt`: the `x` reaches the renamed file's document. A change that comes between the editor's new input
and `onInputChanged` is kept until then (`UnattachedDocumentSync.hold`).

A `BufEnter` autocmd reports buffer switches. Neovim's switch to another open document's buffer is
followed: its editor is activated and attached, keeping Neovim's cursor. When several editors show
that document, the first one opened is chosen. Commands such as `:bufdo`, `:argdo` and `:cdo` enter
every buffer in turn; `DocumentBuffers` remembers the buffer entered last, and a queued follow-up for a
buffer Neovim has left again is skipped, so Eclipse activates only the editor Vim ends in instead of
flicking through all of them. A switch to a file that has no editor (`gf`, `'A`, `:b 3`
of a closed file, a quickfix entry) opens that file's editor (`editor/ProjectFileEditors`: a
project's file as a workspace file, any other by its location, as *File › Open File...* does) and is
followed the same way; a switch to any other buffer (`:help`, a scratch buffer) is undone
(`returnToAttachedBufferAsync`), except in a plug-in's float with the cursor, as a picker's prompt
(`LuaScripts.WINDOWS`' `entered_float`, sent with the `BufEnter` report: a plug-in's float
entered outside an insert, or in one begun in a float or in `q:`, showing no document or project file), where
Neovim is left, so that the insert the picker starts begins there. A float entered in the middle of an
insert Eclipse types is left again, and the insert goes on in the document. Neovim would end it on
leaving a prompt buffer, and the letters typed next would be commands (`WINDOWS`'
`insert_goes_on`). Leaving the editor moves Neovim
out of the float, which stays open unless its plug-in closes it on `BufLeave`, as in a terminal
(`WINDOWS`' `move_out_of_float`). The leave comes from the two places every leave passes:
`editor/LineOnFocusLoss` as the keyboard goes to another part (also because its editor closed, so an
open `:` line does not take the next editor's keys), the float read as it goes, and the
click handler before a click in the text, `NeovimEditorController.abandonLineAndFloat`. An insert
begun in the float ends first, in the float, in a call of its own (`DocumentBuffers.leavingFloat`,
`end_float_insert`), since an insert that has only auto-indented removes the white space at the
cursor of the window it ends in, and from the editor's window that would be the document's line.
`:stopinsert` takes effect only after its call, and not always before Neovim reads the next one, so
the second call waits until `nvim_get_mode` reports the insert over
(`DocumentBuffers.awaitInsertEnded`). That first call is told the route and its arguments
(`LuaScripts.FLOAT_EXITS`), and ends the insert
only where the second will leave the float, by the same rule (`WINDOWS`' `leaves`): a background
editor closing leaves a picker's prompt in its insert, and one whose document a float shows ends
that float's insert. It also ends an insert waiting to go on after `Ctrl-O` (`i<C-o>v`), which
Neovim reports as Visual, Select or command-line mode. A first call that fails is logged, and the
second is sent all the same. Two ways out have no first call: a plug-in's own move out of its float,
and the start's end (`close_start_floats`, sent as `LuaScripts.CLOSE_START_FLOAT`, not in
`FLOAT_EXITS`). A plug-in that moves Neovim out of its own float leaves its insert going on, as in a
terminal, until one of five ends it from the window Neovim is in (`stop_insert_in_place`): leaving
for another part of Eclipse while the session still sees Neovim in that float (`LineOnFocusLoss`
names it; a click in the text names none, and ends nothing then), the next show, closing the editor
Neovim is in (`leave`), the plug-in opening a window on a file that Eclipse takes over as a split or
tab (`take_file_window`, a picker's split action), or the start's end, once Neovim is out of every
float. That last also ends an insert in a start float it closes or leaves, in the window it leaves
Neovim in (the attached editor's, when Eclipse names one). The cursor waits on the next character
that is not white space, or the next empty line, until the insert is over, so that the line keeps
its indentation; a document of only white space, with no empty line, has no such place, and its line
loses that white space in Neovim's buffer. Whether Eclipse's document keeps the loss depends on the
route, as measured on Linux. Switching to another file's editor, one already open, ended the insert
in that editor's window: Neovim's buffer lost the white space, got it back right after (the editor's
attach, as far as measured), and Eclipse's document never changed. In a file opened just then, the
buffer was still empty when the insert ended. A plug-in's `:split` of the file Neovim is in left the
loss in Eclipse's document. The insert ends in the window Neovim is in when the call is over, not
where the stop was asked: a call that moves Neovim on after a stop asks again from there (`leave`,
`close_start_floats`), each window is guarded once per insert and buffer, and each window's cursor
is put back while it shows the same buffer (USER_GUIDE.md, "Floating windows"). Other routes
(focusing a page, say) end nothing then. Eclipse mode closes the float Neovim is in (`leave_float`),
since its keys are gone, and so does closing the editor, since `WINDOWS`' `close` leaves its tab's
float before closing the tab quietly. Then the window Neovim enters next decides as usual. Keys go only to a window Eclipse draws, checked in one
place for every route: each redraw that ends with Neovim's cursor on a grid the editor does not
draw (`Grids.unseenCursor`, a known set allowed: any window of Neovim's layout, which Eclipse
shows as an editor or page or the command-line window, Neovim's own floats, and the floats
drawn) asks Neovim, once for each grid and window, to close the plug-in's float it is in (`NeovimSession`,
`LuaScripts.CLOSE_UNDRAWN_FLOAT`). Neovim decides from its own state (`WINDOWS`' `close_undrawn`):
a plug-in's float that is hidden (`hide`), or past `Grids`' limits
(the window the session saw is the one), is closed with a message, never by force (one Neovim refuses to close, as for unsaved changes it
would discard, stays, and the message says so); anything else,
such as a float not placed yet, is left. Keys typed
before that redraw reaches Eclipse still go to the float. When
a document's last editor closes, its buffer is unloaded and unlisted, as by Vim's `:bd`, not wiped
(`closeBufferAsync`, `LuaScripts.CLOSE_DOCUMENT_BUFFER`), and the file's next editor gets the same
buffer back, with its number and marks (`LuaScripts.CREATE_DOCUMENT_BUFFER`;
docs/design/BUFFER_NUMBERS.md).
A buffer Neovim changed while no editor showed its file (`:cfdo %s/foo/BAR/`) holds text that is on no
disk, so the first push goes the other way: the document takes that text and is dirty
(`NeovimSession.takeChangedText`, `DocumentPush`). Not when the document is dirty too, or the file may
have changed since Neovim read it (`project_files.lua`, `as_read`): Eclipse's text stays, and in the second
case `u` brings Neovim's back.

**Project files Neovim reaches by itself (docs/design/BUFFER_NUMBERS.md, 2.3).** Neovim reading a
file runs filetype detection and the user's `FileType` setup (a language server may start), which
the plug-in's buffers never do. So it reads no file of an open project itself: `editor/ProjectFolders`
sends the open projects' folders and linked folders (at the first attach, and again when projects
or links come or go), and `LuaScripts.PROJECT_FILES` gives every buffer inside one, found by
comparing resolved paths on `BufNew` (and on `BufAdd` for a buffer `BufNew` did not check:
`:vimgrep` makes its matches' buffers without it), a buffer-local `BufReadCmd` that reads only the
text (with `'swapfile'` off, so a stale swap file cannot stop it at E325). `:vimgrep`'s search
reads through the same read: from `QuickFixCmdPre` to `QuickFixCmdPost` a global `BufReadCmd`
(the search's buffers get no `BufNew`, and Neovim opens a file before any other event) reads each
file it searches, skips one whose read may never end (a pipe, a link to `/dev/fd/<n>`: Neovim
opened it and waited forever), and lets `:read`'s `FileReadPre` and `FileReadPost` run, so that
Neovim's gzip plug-in still decodes a compressed file for the search; its first match stays loaded
from that read. The search makes no swap files (`QuickFixCmdPre` turns the global
`'swapfile'` off until `QuickFixCmdPost`): where one could not be made (E303), Neovim stopped at a
prompt for every file searched. `eclipse_buf_enter` carries such a
buffer's file as its fourth value, for Eclipse to open; a background job finds and refreshes the
workspace file (a refresh waits while a build runs), then the editor opens on the UI thread. `:e` and
the other commands that name a file refresh it the same way, but wait for it, in the event loop
(`WorkspaceRefresh.onUi`), since the command ends when the file is open. A command that changes a file (`:w` to a new
or another file, `:saveas`, `:file`) runs with the whole workspace held (`WorkspaceRefresh.holdOnUi`), so what it
checked is still so as it writes. The UI thread takes the workspace only when it is free, never waiting for it, and never
keeps it across the event loop: a second command that runs in that loop would wait for it for ever. The
folders are walked and sent by one job, so the walks never run on the thread of a change and never
overtake each other. Every document's buffer, in a project or not, has a `BufUnload` and a `BufReadCmd` of its own
(`core/lua/document_buffer.lua`): a script's `:edit!` gets its text and marks back at once instead of
the file from disk, so the cursor keeps its line, and Eclipse attaches the buffer again with the
whole buffer sent first, so a change Neovim made meanwhile reaches the document (`eclipse_reload`,
`NeovimSession` "re-attach after a reload"). A buffer loaded empty later (after a plug-in's
`:bunload`) is filled from the document (`reloadDocumentAsync`).

**A window per editor (docs/design/WINDOWS.md).** Each editor has its
own Neovim window, alone in a hidden tabpage (`'showtabline'` 0), so that it keeps its own cursor,
scroll position, folds and jump history between editor switches, and two editors on one file have a
cursor each. `EditorAttachManager` keeps a `core/EditorWindow` token per editor part, as it keeps a
`DocumentBuffer` per document, and the attach push (`DocumentPush`) shows it;
`NeovimSession.showWindow(buffer, window, folder)` opens the window at first use
(`nvim_open_tabpage` without entering it, its jump history cleared, `:lcd` to the folder once) and
enters it afterwards; `closeWindowAsync` closes it, and `travelWindow` swaps two editors' windows for
`Ctrl-O` across files. `core/EditorWindows` is the bookkeeping (which token holds which window id),
`DocumentBuffers` the Neovim side, through the Lua module `LuaScripts.WINDOWS`, which does to windows
that are not current what it does with autocommands off. Cursor reports, `BufEnter`, `WinScrolled`,
the wrap `OptionSet` and the state snapshot carry the window id, and only the attached window's count
(`DocumentBuffers.isAttached(winid, bufnr)`). When Neovim jumps into another open document,
`EditorAttachManager.followNeovimInto` queues the travel (`travelWindowAsync`) before attaching
that document's editor: the editors swap windows, and the editor jumped into, if it had none yet,
takes the window. The folder (`EclipseFileCommands.windowFolder`, the project root) is set when
the window opens, not on every attach; an untitled document's window keeps the folder it copies
from the editor attached before, or gets the home folder. Without a token (`showBuffer`) a
document is shown in the *home window*, the one Neovim starts with, which only tests use now. A
window closed in Neovim by itself sends `eclipse_window_closed` (`WinClosed`) and is opened again
at its editor's next show; closing an editor closes its window (`closeWindowAsync`) before its
buffer may be unloaded. Vim's window commands: `:close` and `:tabclose` are host commands that close
the editor (`util/HostCommand`, `QUIT`); Vim's splits are Eclipse editors in stacks of their own
(`:split`, the `Ctrl-W` keys, `:only`: `LuaScripts.WINDOW_COMMANDS` sends them through the host
commands' `translate` hook as `:Eclipse window`, and `editor/EditorSplits` does them to the editor
area; [design/SPLITS.md](design/SPLITS.md)); the tab commands are refused through the `refuse`
hook; a `WinNew` safety
net turns a plug-in's window on a file into an Eclipse split or editor tab (a picker's `Ctrl-V`:
`take_file_window`, by the route of `:vsplit file`), and closes any other window that is not the
plug-in's, floating or special, and the quickfix,
location list and preview windows, which Eclipse cannot show (the quickfix and location list
windows are then shown the Eclipse way, section 8); floating windows are left alone, one that
opens with the focus (a picker's prompt) too: drawn with the cursor, or, where the editor
does not draw it (hidden, past the limits), closed by the one check above (`close_undrawn`), since
its keys would go to a window nobody sees. One the
user's config leaves the focus in at start (lazy.nvim's installer) is left before the home buffer
goes into it (`LuaScripts.LEAVE_START_FLOAT`). Until Neovim has started, each editor shown
brings the plug-ins' floats of other tab pages into its own (`WINDOWS`' `bring_start_floats`,
from `M.show`): a float belongs to one tab page, and the installer opened in the home window's
before any editor was there; with what Neovim drew of it before the session listened kept
(`core/EarlyIncoming`), it is drawn over the editor with its progress. Keys typed while Neovim starts go where a terminal
sends them, as long as the editor draws that window, by one rule (`CLOSE_START_FLOAT`, `WINDOWS`' `close_start_floats`): a config's init may still run when
the session is ready (lazy.nvim installs in rounds, waiting with `vim.wait`, and has `VimEnter`
enter its window again), the keys the user types then wait in Neovim's input, which Neovim reads
only once its start is over, and at `UIEnter`, after every `VimEnter` and before any key is read,
a float in the tab page of the window Eclipse has attached (asked of Eclipse then,
`eclipse_attached_window`, answered on the reader thread) and not hidden keeps the keyboard, the one
the config left the focus in being entered again. One the editor does not draw is closed, with a
message, and Neovim goes to the attached window. At once when Neovim has entered; with no editor
shown yet, the first one brings the float along and enters it. So Neovim can be in a float during
an attach, and every step of the attach push names the document's buffer and window instead of
using the current ones (`SET_INDENTATION`, `RELOAD_DOCUMENT_BUFFER`, `GO_TO_LAST_POSITION`). In a floating
window, `:q` and `:close` are left to Neovim (`neovim_owns`, the host commands' one rule for
which command Neovim carries out where it runs, asked by the `:` line, `ZZ`/`ZQ` and the `Ctrl-W` keys).

**The focus and the attached document.** Two things that used to be one: the *focused window*,
Neovim's current window, and the *attached document*, the text editor whose buffer and caret
Neovim mirrors. What a terminal Neovim shows for the current window, whichever it is, follows the
focus: the mode, the recording register, the status line and messages, command output, the `:`
line, the command-line window, floating windows (ui2's and the popup menu among them), and the host commands and
IDE actions a key asks for. `core/FocusRouter` hears these once for the session and hands each to
the one `core/FocusTarget` that has the focus (`NeovimSession.focus`); a text editor's controller
takes it when it attaches and gives it up when it closes. The document's own events (cursor,
selection, folds, wrap, top line, search, highlights, buffer lines) stay with the attached editor,
filtered by window and buffer as above. While a text editor has the focus the two are the same
editor, as before. A page's window (opened by `NeovimSession.openPageWindow`, quietly, with a page's options and
Neovim's own IDE keys: design/WINDOWS.md, "Pages' windows") can take the focus without the
document (`NeovimSession.focusPageAsync`, `DocumentBuffers.focusPage`): Neovim enters that
window, its `BufEnter` is known as the focus moving (not undone; every `BufEnter` case is
`util/EnterDecision`, and a file Neovim puts in a page's window goes to its own editor while the
page gets its buffer back), its cursor reports are no caret's, and the
caret's calls (`setCursor`, `getCursor`) name the attached window instead of Neovim's current one.
`focusAttachedAsync`, an editor shown, or the page window's close give the focus back.
A `BufEnter` in a window Eclipse does not show sends Neovim back to the editor's window unless,
asked of Neovim when the return happens, Neovim is by then in another window that is a plug-in's
float the editor draws, or in the command-line window (`LuaScripts.STAYS_AFTER_ENTER`,
`DocumentBuffers.returnFromEnter`). The command-line window is a split Neovim enters, whose
`BufEnter` comes before `CmdwinEnter` marks it as that window, so it is reported as any window. A plug-in
that sets a buffer into a window it does not enter (`nvim_win_set_buf` on a preview float, as
snacks.nvim's picker does with the open file) fires `BufEnter` there only for the moment of the
call, while Neovim stays in the picker's input, and taking it from there would close the picker.
Anywhere else (the window named, a plain window of another tab page) Neovim goes back as before.
Neovim's autocommand window (`win_gettype()` `autocmd`), which it opens hidden only while it runs
something on a buffer no window of the current tab page shows (`bufload()`, `nvim_buf_call()`,
autocommands for a hidden buffer), is never reported: the return Eclipse sent for it would arrive
after the move that followed and undo it (harpoon's jump, `bufload()` then
`nvim_set_current_buf()`, stayed in the editor jumped from).
A host command carries the buffer it ran in (`HostCommand.buffer`, the fifth value of
`eclipse_command`), and `EditorAttachManager.editorFor` is the one place that decides which editor it
acts on, on the UI thread right before it acts (`core/EditorBuffers.ranIn`): the editor with the focus
when it shows that buffer, else an open editor that does. So `:e b.txt`, `:q!` from a mapping closes
b.txt, though Eclipse has not followed Neovim there yet; by the focus alone it closed the old file and
threw its changes away. When no open editor shows the buffer (a closed file's, a help page's, a
plug-in's), a command that closes, saves, reverts or renames its file (`HostCommand.actsOnItsFile`) is
refused, and any other is the focused editor's, or, when a command before it closed that, the one's in
front now (`:q!`, `:e b.txt`). A buffer named after `:bd` is made a number in Neovim when the command
runs (`host_commands.lua`, `tell`): Eclipse, asking later, got the buffer Neovim had gone to since for `%`.
A name that is no buffer's, or more than one's, refuses the whole command there (E94). On Windows a
backslash separates folders and escapes, so a name with one is a buffer's only when each backslash is
one of the name's separators or one Neovim's `fnameescape()` writes there, or when it is the path of
its file with every backslash a separator (`buffer_written`): read as a pattern, `a[1]\'s.txt` was
`a1's.txt`. `ZZ` and `ZQ` are the host commands `:x` and `:q!`, and `ZR` is `:restart` (`RESTART`:
*Restart Neovim*; Neovim's own would quit and leave a Neovim no editor follows).

A `:` line that opens or switches editors (`:e name`, `:enew`, splits, `:tabnext`) waits in Neovim until
Eclipse has carried it out and Neovim is in the editor in front (`LuaScripts.HOST_COMMANDS`, "The wait";
`editor/CommandAnswers`): what was typed ahead, or follows in a mapping or a macro, is the new file's, as
in Vim. The wait is a `vim.wait`, in which Neovim holds typed keys and goes on answering Eclipse; in a
`vim.rpcrequest` it would not answer the `nvim_get_mode` that follows every key, and the two would wait
for each other. Only a `:` line waits: a script Eclipse sends must not, since the answer is queued on the
input thread that waits for the script. Without an answer in time, at `Ctrl-C`, and when Eclipse has
something in front that Neovim does not drive (a form page), the keys typed ahead are dropped; a
command never carried out (Neovim mode switched off, the focus gone to another editor before it
arrived) ends the wait with an error that says so (`util/WaitAnswer.NOT_CARRIED_OUT`), so the dropped
keys are explained. A command whose work throws a `RuntimeException` ends with its error like any other
(`HostCommand.failed`, the trace in the log; `HostCommands.carryOut`). Not covered: `<Cmd>`, the `Ctrl-W` keys, `gt` (they go on at once), a line inside `:normal` whose answer never
comes, and Neovim moving itself into a file no editor shows (`gf`, `:b closed.txt`), where what is typed
ahead is lost when the editor attaches with the file's text.

A host command carries the window it ran in (`HostCommand.origin`, the fourth value of
`eclipse_command`), and `util/CommandOrigin` is the one rule for whose it is: a page with the
focus takes only its own window's commands, a text editor every command not from a page's window,
and one without an origin goes to the focus as before. So a `:q` typed in a page and read after a
click back into the code is dropped instead of closing the code. What a page does with a command
from its own window is `util/PageCommands`: `:q` closes the page, `:split` makes a second view of
it, `:e file` opens the file in the code's tab group, `:wa` is done as from the code, `:restart`
is *Restart Neovim* (no code editor needed: one Neovim serves them all), `:wq` is refused with
Vim's E382. A page's window is drawn from its grid (`NeovimSession.drawPageWindow`,
`util/Grids.pagesIfChanged`, one snapshot per page to the page grid listeners, its clicks through
`pageMouseAsync` on that grid); a page in a tabpage that is not current gets no redraws from
Neovim and keeps its last cells, so it changes only while it has the focus. The overlays a text
editor shows (floats, ui2's line among them, and the `q:` panel) take any SWT `Canvas` as
their host, sized by its line height (`OverlayFrame.lineHeight`: a `StyledText` line or a page's
grid row) and placed on the cells of `util/CellMetrics` (`GridCanvas.metrics`: the font's columns
as its text layout puts them, `editor/TextColumns`), so a page shows them over itself, Neovim's command line included. The split size
commands count characters with the same measure (`OverlayFrame.cells`). ([GLOSSARY.md](GLOSSARY.md) has the words.)

### 7. Eclipse is Neovim's clipboard provider

Neovim reads and writes the system clipboard only through a *provider*, the `copy` and `paste`
functions in `g:clipboard`. Unless the user's config sets `g:clipboard`, `LuaScripts.SETUP` installs one
whose copy sends the `eclipse_clipboard_copy` notification and whose paste is the
`eclipse_clipboard_paste` *request*: Neovim waits for its answer. `core/ClipboardRegisters` maps `"+`
to the clipboard and `"*` to the primary selection, joins and splits lines, and remembers what Neovim
copied so that it pastes back with its type (lines, characters, block). It remembers one copy for each
clipboard the system has (`ClipboardPort.onThisSystem`): one on Windows and macOS, where a block copied to
`"+` is a block in `"*p` too, two on Linux. `editor/ClipboardBridge`
reads and writes SWT's `Clipboard` on the UI thread. Everything in the plug-in that copies or pastes,
dialogs included, reaches it through `core/SystemClipboard`, where the tests put a clipboard in memory.

A paste is the one place where Neovim waits for Eclipse, and the answer needs the UI thread. So the
request runs on the RPC thread and waits for the UI thread at most 2 s; after that it answers "nothing
to paste". Without the bound, a UI thread that waits for Neovim and a Neovim that waits for the UI
thread would wait for each other forever.

The `TextYankPost` hook still copies every other yank to the clipboard (`eclipse_yank`), except yanks
into `"+`/`"*` (the provider already wrote them) and all yanks when `'clipboard'` contains `unnamed`
(then every yank goes to the provider). One writer per yank: two would race, and a linewise yank
could come back charwise.

Notifications and requests both reach `NotificationBridge` (`notification`, `request`, the two
methods of `core/rpc/Incoming`) through `NeovimConnection.setIncoming`, which pick the handler by
name. `core/rpc/RpcChannel` delivers them on its reader thread, in arrival order, and answers
each request exactly once.

### 8. Eclipse's problems are Neovim diagnostics

Eclipse finds the problems (compiler, builders, language servers); Neovim moves between them. Each
document with a buffer has a `sync/DiagnosticsSync` that reads its editor's annotation model, keeps
the annotations that are problems (`editor/ProblemAnnotations`: subtypes of the platform's error,
warning and info types), converts their offsets to lines and UTF-8 byte columns
(`util/DiagnosticPositions`), and sends the list with `setDiagnosticsAsync`;
`LuaScripts.SET_DIAGNOSTICS` puts it in the namespace `neovim4eclipse` with `vim.diagnostic.set`.
Neovim's own `]d` / `[d` then work, and the plug-in maps no key. Changes are debounced (300 ms) and
an unchanged list is not sent again: Neovim's diagnostics move with edits by themselves (extmarks).
`SETUP` makes the namespace draw nothing (Eclipse draws the problems) and, unless the user's config
has one, sets `vim.diagnostic`'s `on_jump` hook to echo the message after a jump, which ui2 shows like any message. Design and decisions: [design/DIAGNOSTICS.md](design/DIAGNOSTICS.md).

The workspace's problems and tasks become Neovim's *quickfix list* on request. `:Eproblems` and
`:Etasks` are user commands of `LuaScripts.QUICKFIX` that only send `eclipse_quickfix`;
`editor/QuickfixLists` reads the markers in a job (`findMarkers`, milliseconds for thousands) and,
on the UI thread, the open editors' annotation models (their problems, with columns, as
`DiagnosticsSync` reads them), then `util/QuickfixEntries` filters, sorts and flattens them, and
`setQuickfixAsync` runs `SET_QUICKFIX`, which reuses the list of that kind in the stack (found by
its `context`, never its title) and updates it with `setqflist()`'s action `'u'`, keeping the
entry the user is on. Neovim walks the list itself (`]q`, `:cnext`); a jump into a closed file
opens its editor through the project-files hook (section 6). While the list is current it follows
changes (marker deltas, a document's buffer coming or going, `DiagnosticsSync`'s sends), debounced
500 ms; Neovim has no event for a change of the current list, so the job asks first
(`QUICKFIX_CURRENT`). `:copen` reaches Eclipse through the `WinNew` safety net of section 6, which
calls the quickfix module to show the Problems or Tasks view (`eclipse_show_view`) or the list's
`:clist`.

### 8b. File paths: one rule on both sides

The same file reaches the plug-in in many spellings: `C:\WS\a.txt` and `c:/ws/A.TXT` on Windows,
`/var/...` and `/private/var/...` on macOS (and any case there), a Windows junction or 8.3 short name,
`..`. So paths are compared by one rule: absolute, links resolved (`realpath`; a file not there yet,
its nearest existing folder's, so a new folder under a link such as macOS's `/home` resolves too),
`/` separators, `.` and `..` resolved, lower case where file names ignore case (Windows, macOS).
Neovim's side is `LuaScripts.PATHS` (module `neovim4eclipse.paths`, run first; used by
`PROJECT_FILES`, `HOST_COMMANDS`, `DOCUMENT_BUFFER_MODULE`, `LEAVE_FOLDER`, and the specs' `t.same_file`),
Eclipse's `util/FilePaths` (`:file name`, shortened names). Both take the platform as
a parameter and pass one table of cases, `tests/unit/src/test/resources/path-cases.tsv`
(`paths_spec.lua`, `FilePathsTest`), so the Windows and macOS rules run on Linux and CI, and the two
sides cannot disagree. A path's workspace file has one lookup, `NewFiles.workspaceFileAt` (as given,
then with links resolved; Eclipse's own lookup resolves symbolic links and Windows case and short
names, the retry covers junctions; last, each project or linked-folder location Neovim was told
about, compared by the rule and looked up under its recorded spelling, for a location Eclipse
recorded through a junction and a path that is the real one). Found the hard way: before this, four Lua copies and two Java
lookups each had part of the rule, and each platform's fix landed in one of them.

### 9. Neovim's window is the editor's size and scroll position

Each editor has its own Neovim window (section 6, "A window per editor"); "Neovim's window" here is
the attached editor's, the current one. The UI has one grid, the attached editor's size: only the
current tab's window is resized at once, and an editor's window becomes current at its attach,
which sends the size. Its top line, `'wrap'` and saved `'linebreak'` values stay in the window
between switches; Neovim's top lines are ignored while an attach places Neovim's cursor, so the
editor does not scroll to the window's remembered view and back.

The plug-in draws nothing of Neovim's screen, but Neovim's screen commands (`H`, `L`, `Ctrl-D`,
`'scrolloff'`) count its rows, so they must be the editor's. `editor/ViewportFollower` measures the
attached editor's text area in cells (width over the font's advance, from its columns as the text
layout puts them, `editor/TextColumns`, the one measure of a cell that the floats and the status row
use too, `util/CellMetrics`; height over the line height) on every resize and paint, and sends a changed size with `setEditorSizeAsync`. The
session asks `LuaScripts.VIEWPORT_OVERHEAD` what Neovim draws besides the window (status line rows,
number and sign columns, the user's own settings), adds it (`util/ViewportSize`), and calls
`nvim_ui_try_resize`; an `OptionSet` on such an option (`:set number`) makes it resize again. With
no editor attached the last size stays. The same follower keeps `'wrap'` and Eclipse's word wrap
one setting (`SET_WRAP` one way, the `eclipse_wrap` notification the other, neither echoed), with
`'linebreak'` while wrapping.

Neovim decides where its window is scrolled, and the editor follows. The `CursorMoved` report
(`eclipse_cursor`) carries `line('w0')`, which Neovim has already updated then, and a `WinScrolled`
autocmd sends `eclipse_topline` for scrolls that leave the cursor (`Ctrl-E`, `zt`, a resize).
`NotificationBridge` passes the top line on *before* the cursor of the same report, so the
controller's UI queue scrolls the editor (`ITextViewer.setTopIndex`, in document lines, a fold's
caption where Neovim's top line is hidden) and then places the caret, which is then on screen and
causes no reveal of its own. The other way round is `LuaScripts.SET_TOPLINE` (`winrestview`, which
keeps the cursor visible): on attach; and at Esc, after Eclipse scrolled alone while it typed, in
mode `show` (a cursor outside the view is dragged in), as a last step once Neovim has handled the
`<Esc>` (`KeyInput`'s leave-insert view hook), so that only a Normal-mode cursor is dragged; and only
if the editor no longer showed its caret (`ViewportFollower.caretInView`), else in mode `keep`, so that
a count's copies below the view keep Neovim's cursor on the last and Neovim scrolls to it. While Esc is handled, Neovim's cursors and
top lines are ignored: the re-typing of the typed text runs in Neovim's old view, and its cursor would make Eclipse
reveal the old caret. When the editor scrolls by itself in normal or
visual mode (scroll bar, a reveal), the follower sees a top line other than the one last agreed at
the next paint and sends it with `scrollToAsync` (newest only); the same script then drags the
cursor into the view as `Ctrl-E` does. The vertical wheel does not scroll the editor at all in
those modes: `editor/NeovimWheel`, a display filter, swallows it and sends its lines
(`util/WheelScroll`, SWT's `count`) with `scrollLinesAsync` (added up) to `LuaScripts.SCROLL_LINES`,
which steps the top line as `Ctrl-E` does, but no further than the editor can follow (the text's end at the
bottom; the last such top line comes with the lines, `editor/TopLines`); the editor then follows Neovim's top line. A top line from Neovim becomes the agreed one once
applied, so it is not sent back. With word wrap off, Neovim's `leftcol` rides the same reports and
is applied the same way, as a horizontal pixel (`CellMetrics.x`), before the caret; the editor's own
sideways scroll goes back with its top line, and the sideways wheel and Shift+wheel go to
`LuaScripts.SCROLL_COLUMNS`. Where Eclipse stops short of Neovim's column (its longest line's end),
its column is offered once (`SET_LEFTCOL`'s `fit`), which Neovim takes only if its cursor still
shows there. Design and decisions: [design/VIEWPORT.md](design/VIEWPORT.md).

### 10. Page editors: windows of the editing Neovim

Some of what Neovim shows has no Eclipse editor behind it: the `:messages` history, a
`:checkhealth` report, the help pages. A page editor shows each, an Eclipse editor in the editor
area with the code, as Vim shows them in a window of their own. Each is a window of the editing
Neovim itself, the one behind the code, on a buffer of its kind: the messages buffer the plug-in
fills, or the buffer Neovim made for the report or the help page. One Neovim, so registers,
search history, colors, mappings and the user's own help pages are the code's: `y` in a page and
`p` in the code just work, and `Ctrl-]` in help follows the user's plug-ins' pages, as in a
terminal.

```text
:messages ── msg_history_show ──▶ ViewText ──▶ PAGE_TEXT fills neovim4eclipse://messages ──▶ page window
:help, :checkhealth ── WinNew net takes the window ──▶ eclipse_view_page(kind, buf, line) ──▶ PageBuffer ──▶ show_page: page window
page window ── its grid (ext_multigrid) ──▶ util/Grids ──▶ GridSnapshot ──▶ editor/WindowPane
the page editor ── keys, mouse, size ──▶ NeovimSession (the editing Neovim's input thread) ──▶ the page window
```

- **What reaches it**, in the editing session's view-content listeners
  (`NeovimSession.addViewContentListener`, which `Activator` points at `editor/NeovimPageOpener`;
  `util/ViewContent`, sealed: `ViewText` or `PageBuffer`): `:messages`, from its own UI event
  (`msg_history_show`, see "Messages and output"), and the buffers the `WinNew` net of
  `LuaScripts.WINDOWS` takes from their windows. A `:checkhealth` report, however it opens (a new
  tab, a split with `:vert`, a focused float with `vim.g.health`'s style `'float'`), passes that one
  net while its checks may still run: Neovim runs them after the command and adds each one's lines
  as it ends, so the page editor shows the report filling; a help window (`:help`, `:helpgrep`, `:cnext` through
  its list, `:vert` or `:tab help`, a plug-in's `vim.cmd.help`) passes it with `'buftype'` `help` set.
  The net keeps the buffer (`'bufhidden'` hide: a float's would be wiped; a report also unlisted, so
  `:ls` and `:bnext` never meet it, and renamed `health://<number>`, since Neovim's next
  `:checkhealth` wipes whatever is named `health://`, which would close the page's window), goes
  back to the window it came from, closes the new window, and sends `eclipse_view_page(kind, buf, line)`: the kind, the buffer, the line the cursor
  was on. `NotificationBridge` passes on the kinds `help` and `checkhealth` only, with a buffer and
  a line of 1 or more (`util/PageBuffer`).
- **The report is matched** by the marks Neovim gives it from the start (`WINDOWS`'
  `is_health_report`): a `nofile` buffer named `health://`, with no filetype while the checks run and
  `checkhealth` once they end; so a file the user set to that filetype is never taken. The net
  goes back to the window the report was opened from before it closes the report's window: the
  window last left (a `WinLeave` autocmd keeps it; by `WinNew` Neovim is already in the new one),
  kept per new window, since a check scheduled for an earlier window may be the one that finds it:
  closed while current, its tab would hand Neovim to the next tab, another editor's.
- **The page window** (`WINDOWS.open_page`, `show_page`): one Eclipse editor, one Neovim window,
  alone in a hidden tabpage as an editor's is, opened quietly with a page's options, and the IDE
  keys (`gd`, `K`, the `gr*` keys) Neovim's again in its buffer. A second command of a kind shows
  in the kind's editor used last: the messages buffer is filled again; a new help page or report
  goes into the same window (`show_page` changes its buffer, the topic's line at the top as `:help`
  puts it). An old report is wiped once no window shows it; old help pages stay, as in Vim, for
  `Ctrl-T` and `Ctrl-O`.
- **One check for what a page shows** (`WINDOWS`' `page_ok`), passed by every way into a page
  window (`open_page`, `show_page`, `follow_page`, the net's hand-over): a help page is a `'buftype'`
  `help` buffer, a report `is_health_report`'s scratch buffer, and never a document's buffer (marked
  `b:neovim4eclipse_file`, with its hooks on: `WINDOWS.is_document`; a closed editor's buffer keeps
  the mark but not the hooks, so its help is a page again). `:help` or `Ctrl-]` on a help file open
  in an editor reuses the document's buffer and makes it read-only help; as a page it would take the
  page's `q`, keys and write hooks into the code's editor, and left as help Eclipse's edits would
  fail in Neovim and the texts drift apart. So it is never a page: the window closes, the buffer
  gets its document's settings back (`acwrite`, changeable, listed, and its own `'tabstop'` and
  `'iskeyword'`, which `:help` sets to help's; `SET_INDENTATION` and `core/lua/document_buffer.lua` keep them),
  again once the command is over (on the `Ctrl-]` route Neovim sets help's `'iskeyword'` after
  `BufEnter`), and a message says the help is open in its editor. `:help` reads nothing from disk
  for a loaded buffer: the document's text, undo history and marks stay.
- **Help follows help**: in a help page's window, `Ctrl-]`, `:help` typed there, `Ctrl-T` and
  `:cnext` through a `:helpgrep` list put another help buffer in the same window, as in Vim's help
  window, with no new window for the net. `SETUP`'s `BufEnter` asks `WINDOWS.follow_page`, which
  makes it the page's buffer (only a `buftype=help` buffer, only in a help page's window), and
  tells Eclipse in `eclipse_buf_enter` (`DocumentBuffers.onEntered`, which records it). Any other
  buffer in a page window is put back (`util/EnterDecision`, `restore_page`), and a file goes to an
  editor of its own: `gf` in help opens the file beside the code.
- **Nothing here writes a file**: the messages buffer is `nofile`; a report is `nofile` too; a help
  file is a real file, `'readonly'` and `'nomodifiable'`, but `:w!` or `:w x` would still write it.
  So every page buffer gets the same write hooks (`PAGE_TEXT`'s own for messages, `page_buffer` in
  `WINDOWS` for the others): `BufWriteCmd`, `FileWriteCmd` and `FileAppendCmd` answer Vim's E382
  and write nothing. Two deliberate commands still work, as they skip those hooks by design:
  `:noautocmd w x` and `:w !cmd`. `q` closes the page editor (`:Eclipse quit`), unless the user
  mapped `q` for the buffer. The keyboard was in the pane, which the close disposes, and Eclipse
  brings an editor to the front without always moving the keyboard there; a later step of the close
  takes it away again (Eclipse's `CleanupAddon` moving the code's stack when the page's empty stack
  goes: on GTK with a FocusOut, on macOS with no event at all). So `editor/KeyboardHandBack` watches
  from the close until the user's next click (not the next key: keys typed fast after `:q` come
  before that move; a left click `NeovimMouse` swallows for Neovim, which no later display filter
  sees, its controller reports through `KeyboardHandBack.userClicked`), one watch per window: after
  the close, after each FocusOut, and after each change to a model element's children
  (`UIEvents.ElementContainer.TOPIC_CHILDREN`, which the stack's removal and the unwrapping of a
  sash left with one child are; the check runs in an `asyncExec`, after the renderer has moved the
  controls), if the window is active and the keyboard is in no control, or in one of Eclipse's
  layout controls, it gives it to the active part. A layout control
  (`KeyboardHandBack.isLayoutControl`) takes no keys: the workbench window's shell, or a plain
  composite in it owned by a stack, a sash, the editor area, a placeholder, a perspective or the
  window (its client composite). Under a window manager GTK hands the keyboard to the editor area's
  composite after the move, as seen after Restart Neovim from the help editor. A stack's tab folder
  and toolbar take keys and do not count. It never picks a part itself, and never takes the keyboard
  from a part's control, a toolbar field such as Quick Access, or a dialog.
- **The pane** (`editor/WindowPane`): it draws the page window's grid (`NeovimSession.drawPageWindow`);
  when it gets the keyboard the page takes the focus (`focusPageAsync`, Neovim's screen sized to
  the page with `setEditorSizeAsync`), and the focus events come to it (`core/FocusTarget`). Below
  its text the pane draws one row, as Neovim lays out its screen: the window's status line, the
  screen's (grid 1's) row below the page's window with its colors (`util/Grids.pageStatusIfChanged`).
  Under it the command line's row (`NeovimSession.commandLineRows`: 1, or 0 with a user's
  `'cmdheight'` 0), where ui2's line is drawn,
  as in code; the status row is a child of the canvas, placed above that row (`placeRows`), and the
  page window gets the canvas's rows less those two (`sendSize`). No widget
  takes the keyboard from the page's canvas, so every key is Neovim's and Neovim edits the line
  itself. Messages, output and floats are drawn over the canvas; the mode goes
  to Eclipse's status bar through one item for all page editors of a status bar
  (`editor/PageStatus`, id `PAGE_ID`), made by the first, fed by the one with the focus, removed by
  the last. Keys go through `util/KeyMapping`, the mouse through `editor/GridMouse` (shared with the
  `q:` panel), the size through `util/ScreenInput.cells`. `GridCanvas.Look` gives it the text font
  and the colors of the editor the content came from until Neovim's own arrive.
- **The attached text editor** stays attached meanwhile; while it does not have the focus its own
  size does not reach Neovim (its viewport's `sendSize`), and activated again without the focus it
  takes the focus back (`NeovimEditorController.takeFocusBack`, which sends its size again),
  decided on the router's target, which the UI thread itself sets. Every way back to the attached
  window (`DocumentBuffers.returnToAttached`: the attached document closed under the page, Neovim
  gone elsewhere by itself) enters the focused page's window again, and a page window Neovim closed
  by itself closes its editor (`NeovimSession.addPageClosedListener`). Entering the page gives its
  window the attached window's folder (`FOCUS_WINDOW`), so `:e b.txt` typed there means the code's
  `b.txt`. While a page has the focus, a host command from a floating window entered from it (a
  picker's) is dropped: its origin is not the page's window (`util/CommandOrigin`).
- **Commands typed in a page** are decided by `util/PageCommands` and carried out by
  `editor/PageCommandsRun`: `:split` opens a second editor of the kind (`NeovimPageInput.another`)
  with a window of its own on the same buffer (`WINDOWS.open_page_like`), window commands run with
  the page as their origin (`EditorSplits.Origin`), so `Ctrl-W k` from a page below the code
  reaches the code's editor, file commands as from the attached text editor. Ctrl+W itself would
  be Eclipse's Close Editor on Linux and Windows (M1+W in the window's context, dispatched before
  the canvas sees the key), so while the canvas has the keyboard the editor activates a key context
  of its own (`NeovimPageEditor.KEY_CONTEXT_ID`, a child of the window's context, so its binding
  wins), where Ctrl+W runs the plug-in's Ctrl-W command; `SendKeyHandler` sends it to the page
  editor when it is the active part.
- **The page editor** (`editor/NeovimPageEditor`, `plugin.xml`: `org.eclipse.ui.editors`, offered
  for no file; opened on anything but its own input it refuses) is an Eclipse editor that is no
  text editor, around its `WindowPane`: the editor gives it a parent, shows its title, and turns on
  the key context. One kind per editor (`util/PageKind`, `editor/NeovimPageInput`, equal by kind),
  so a second `:help` reuses the help editor. The plug-in attaches no Neovim to it
  (`EditorAttachManager.textEditorOf` is `null`), as to any editor that is no text editor, so going
  back to the code needs nothing. Restart Neovim closes every page editor
  (`NeovimPageEditor.closeEditingPages`): their windows were the old Neovim's.
- **Where it opens** (`editor/NeovimPageOpener`, the rule in `util/PagePlacement`): the kind's
  editor used last, or any open one; else a tab in another page editor's stack; else a new stack
  below the editor the content came from (`EditorSplits.intoNewStack`, the same model steps as
  `:split`). It takes the keyboard.
- **Not restored**: its input is never saved (`NeovimPageInput.getPersistable` is `null`), but
  Eclipse keeps its tab in the saved layout and brings it back as a placeholder that shows nothing
  (Linux, macOS, Windows). `NeovimPageEditor.closeLeftovers`, at the start
  (`EditorAttachManager.installWorkbenchListeners`), hides every model part tagged with the editor's
  id, the tag a placeholder keeps when its own id is Eclipse's empty-tab id. One place every start
  passes, so it holds after a crash too.
- **Not a `Ctrl-O` stop**: Eclipse records a Back entry for every editor activation; without a
  location of its own an editor's entry is `null`, which says nothing. So the page editor gives one
  (`NeovimPageEditor.PageLocation`, one entry per editor), and `util/HistorySteps` passes over the
  entries whose input is a `NeovimPageInput`, as over the plug-in's own (`NavigationHistorySteps`).
- **An editor on a help file** (a plug-in's repository with its `doc/myplugin.txt`): a help buffer
  of that name that no window shows is wiped first, so the document gets the file's name
  (`CREATE_DOCUMENT_BUFFER`); while the help editor shows that page, the document's buffer stays
  unnamed instead, as for any special buffer.
- **`:checkhealth neovim4eclipse`** (`core/HealthCheck`, `LuaScripts.HEALTH_CHECK`): `:checkhealth`
  finds checks only among runtime files, so a stub `lua/neovim4eclipse/health.lua` is written at
  every start into `<plug-in folder>/runtime`, which is appended to the editing Neovim's
  `'runtimepath'`; the check itself is sent from Java and put in `package.loaded`, where `require`
  finds it first. The folder also holds the plug-in's help page, `doc/neovim4eclipse.txt`, and its
  `doc/tags`, written by Java beside it (`core/PluginHelp`), so `:help neovim4eclipse` finds it;
  nothing else, so it adds no script that runs by itself. A folder whose name holds a comma is
  refused (`HealthCheck.fitsRuntimepath`): `'runtimepath'` would split it into two entries, the
  second relative. Which Eclipse it names (`util/EclipseDescription`, from `editor/RunningEclipse`; the
  problem report uses the same) is the release where the bundle `org.eclipse.platform` is, else the
  program built on Eclipse ("DBeaver 26.3.1, built on Eclipse"), and always four parts' versions, which
  any such program has.
- **What runs**: `:checkhealth` runs in the editing Neovim, with the user's plug-ins' checks, and
  blocks it while it runs (under a second for a small config), as in a terminal. A help page runs
  what Neovim runs for help there: the user's `ftplugin/help.*` and `FileType help` autocommands,
  a treesitter parser for a code block's language. That is the user's own config, which their
  terminal Neovim runs on the same pages.

## Threading rules

| Thread | Allowed |
|--------|---------|
| SWT UI | Widget updates, `VerifyKeyListener`, the command-line box, all `IDocument` edits and reads (a push from the input thread takes its snapshot of the text with `syncExec`) |
| input executor | All blocking `await(...)` RPC |
| RPC reader (`RpcChannel`, one per session) | Completing the futures; dispatch to listeners; schedule UI work with `Display.asyncExec`; answer Neovim's requests (a clipboard paste waits for the UI thread at most 2 s, a save at most 30 s) |

Never call `await` on the UI thread for key handling.

While Neovim waits for the rest of a command (`r`, `f`, `Ctrl-W`) it answers only `nvim_get_mode` and
`nvim_input`, so an `await` on the input thread would hold the key that ends the wait, for the RPC limit
of 5 s. So queued work is held then, in the one method it all passes through (`NeovimSession.submit`),
and runs in order once the wait ends. Example: `f`, a turn of the wheel, `x`: the cursor goes to the
`x` at once, and the scroll follows. A new `*Async` method that uses `submit` needs no check of its own.

- **What goes past it** (`submitPastHeld`): the keys, one of which ends the wait; closing the
  command-line window, whose keys end it too; and the mouse, leaving a float and a caret the user
  moved, which are dropped in that state: held, they would act on what the next key began. (The caret
  waits when an editor's attach is held: the click was into that editor.) A paste into the `:` line goes
  past it too, and does ask Neovim: held, an Enter typed after it would run the line without the pasted
  text (`NeovimSession.pasteAsync`).
- **The end of a wait** is usually a key, which finishes the command in the window it was typed in, as in
  Neovim; the held work runs right after it. A wait can also end alone: the first key of a mapping waits
  `'timeoutlen'`. So the first work held also sends a request nobody waits for
  (`NeovimSession.askForWake`); Neovim answers it when the wait is over, and the answer releases the work.
- **What is no such wait:** an operator (`d`, waiting for its motion), `getchar()`, `confirm()`,
  `input()` and `vim.wait()`. Neovim answers requests in all of them, and nothing is held.
- **Document work** (`NeovimSession.runAsync`: an editor's detach and attach, a push) is marked among the
  held work. An Eclipse change that waits for its push makes Neovim's line numbers stale, so Neovim's
  change is dropped then and the push restores it (`isHoldingDocumentWork`). In the attached editor a
  macro's change is not, nor any after Neovim mode was off and on: they find their lines beside
  Eclipse's edit ("Neovim's changes around a push"). Other held work, such as a scroll, drops nothing.

**The waits without a limit** (`core/BusyWait`) are those on the input thread for work whose place in the order
counts. Neovim carries out every request it was sent, however late, so giving such work up after 5 s does
harm:

- **Reading the mode**, in front of queued work and around each key. Example: a `:` command formats the file for
  twelve seconds, and meanwhile a refactoring changes it in Eclipse. The push may read the document only once
  Neovim's change is in it. Read before, it would write the text without that change.
- **Writing Eclipse's text** (`NeovimSession.awaitWrite`). Given up, the write still arrives, and takes out of
  Neovim what Neovim added in the meantime. The document keeps it, and `dd` then deletes another line on each
  side.
- **Showing a document's buffer** (`DocumentBuffers.show`, `returnToAttached`). The keys behind it are meant for
  the new window: they would change the file Neovim was still in.

Only on that thread: the first read of the mode, as Neovim starts, is on the UI thread, and has the usual limit.
Two cases, told apart by asking `nvim_get_mode`, which Neovim answers unless it is busy:

- **Neovim is busy** (a plug-in's `TabNew` handler works for six seconds): no answer at all. The input thread
  waits on, and the keys with it. One key goes past them: a `<C-c>` (`Ctrl+C`, where it is Neovim's)
  interrupts what Neovim does, such as a `git` run by a handler that never ends. Pressed when the wait
  has gone on for 5 s it is sent at once; one pressed before that waits in the queue, and is sent as soon as
  Neovim is found busy, after 10 s (`BusyWait.pressed`). One that ends an insert Eclipse types is sent once more in
  its place, behind the typed text. *Restart Neovim* ends the wait in any case.
  Known limit: a plug-in that asks for a key over and over without letting Neovim run (`getchar(0)` and
  `vim.uv.sleep()` in a loop) looks busy too, so the key it asks for waits for it. `Ctrl-C` ends that; with
  `:sleep` in the loop Neovim answers, and the key comes.
  A buffer or window being made is there all the same, as it is after a handler's error, so the show goes on
  (`CREATE_DOCUMENT_BUFFER`; `opened_despite_error` in `windows/init.lua`), also when the handler put another file
  into the window first: the show puts the editor's back. When no window is left (a handler that closes every new
  tab page), the show fails, and Neovim goes to its empty home buffer: the user looks at the new editor, and keys must
  not change the previous file (`DocumentBuffers.goHomeAfter`).
- **A handler waits** (`vim.wait()`, `getchar()`): the mode is answered, the show or the write is not. The
  handler may need a key, so the wait gives up (`LateAnswerException`). For a write that is a failed push, and
  the next one writes everything. A show is done again. Once the call is over, Neovim is brought to
  what the user is in then (`EditorAttachManager.showAgain`): the editor, attached anew, or the page or
  other editor they went to meanwhile. At most four times in a row (`MOST_LATE_SHOWS`). The buffer or
  window that call made is taken by the next show (`DocumentBuffers.creating`, `opening`), or closed if
  the editor is gone. Keys typed ahead of the file (`:e b.txt<CR>ihello` in one go), which Neovim
  holds, are dropped after a show given up (`answerCommandAsync`). Other keys typed during such a wait of more than 5 s still go to the handler or to the
  previous file: the plug-in cannot tell `vim.wait()` from `getchar()`.

Two bounded exceptions on the UI thread, each waiting on purpose:

- **Starting the editing Neovim.** The first editor's attach, and the next one after Neovim quit
  or was restarted, starts Neovim on the UI thread (`Activator.getOrCreateSession`, from
  `EditorAttachManager.attach`): the hash of the dedicated Neovim's files, the process, the
  handshake, the user's `init.lua` and the plug-in's setup scripts. Measured without an
  `init.lua`: about 0.2 s on Linux, 0.5 s on macOS, 0.5 to 0.6 s on Windows for the first start;
  0.05 to 0.3 s for a restart. The steps after the hash are bounded by the connection's limits:
  5 s for each request while opening, 10 s for the user's `init.lua` (`NeovimConnection`), then
  the RPC limit for each setup script. The hash has no limit of its own: it reads the dedicated
  Neovim's files once, so its time grows only with their size and the disk (the figures above
  include it). It blocks on purpose: while the UI
  thread waits, the keys typed meanwhile wait in the system's queue and reach Neovim in order once
  the editor is attached (`dd` typed while Neovim starts deletes a line). Keys typed before that,
  while Eclipse is still opening the editor, are Eclipse's own, as before any attach. A start in
  the background would leave the editor to Eclipse's own editing meanwhile, and a progress dialog
  would take the keys itself. Meanwhile the cursor is busy (`util/BusyStart`). A message in the
  status bar cannot be shown: GTK and Cocoa paint only from the event loop, which the start blocks
  (only Windows paints on `Display.update()`), and running the loop would deliver the keys.
- **Before a project delete or close**, `editor/ProjectFolderExit` waits at most 1 s for Neovim
  to leave the project's folder (see "Working folder" above).

`BufferSynchronizer`, `UnattachedDocumentSync` and `CaretSync` hand work to the UI thread through `core/UiExecutor`, not
`Display` directly: the editor passes `editor/SwtUiExecutor`, tests pass `UiExecutor.IMMEDIATE`
or a fake that holds the work back (for example, to close the editor while a Neovim change waits).
`SwtUiExecutor` finds the display without ever making one (`editor/LiveDisplay`): the workbench's
(on the UI thread, that thread's own), and none once Eclipse has disposed it at exit, when work
handed over is dropped. `Display.getDefault()` would make a new display there, on the thread that stops
the plug-in, which macOS refuses. So nothing in the plug-in calls `Display.getDefault()`
(`DisplayLookupTest` fails on one). Work for the UI thread goes through `SwtUiExecutor.INSTANCE`, the
display itself (to keep for a `timerExec`, say) comes from `SwtUiExecutor.display()`, and
`ClipboardBridge`, tested without a workbench, uses `LiveDisplay` with the workbench's display handed
in. On the UI thread `Display.getCurrent()` or a widget's `getDisplay()` is fine too: neither makes a
display. Only `SwtUiExecutor` asks the workbench for its display
(`PlatformUI.getWorkbench().getDisplay()`): that returns the display also once it is disposed, so each
caller would have to check; `SwtUiExecutor` checks once. `DisplayLookupTest` checks both rules.

## Dependency stack

- **msgpack-core** (MessagePack), under the plug-in's own msgpack-rpc client in `core/rpc`
  (`docs/design/RPC_CLIENT.md` tells how it replaced neovim-java, Jackson and SLF4J). The only
  third-party jar the plug-in embeds.

Jars live under `plugins/.../lib/` and on `Bundle-ClassPath`. They are copied there by the build
(version-less names); their versions are defined only in the root `pom.xml`.


## Normal-mode movement and search

Keys are forwarded to Neovim with {@code nvim_input} on an ordered input thread.
Counts and multi-key sequences rely on Neovim typeahead across sequential RPCs.

| Category | Examples |
|----------|----------|
| Character | `h j k l` |
| Word | `w W e E b B` |
| Line | `0 ^ $` |
| File | `gg G` |
| Find on line | `f F t T` + char; `;` `,` repeat |
| Match | `%` |
| Search | `/` `?` command line → `/pat<CR>`; then `n` `N` |
| Word under cursor | `*` `#` |
| Viewport | `H M L` `Ctrl-d` `Ctrl-u` (when mapped as keys) |

The search options (`hlsearch`, `incsearch`, `ignorecase`, `smartcase`, `wrapscan`, `magic`) are
the user's: `init.lua` and Neovim's defaults set them, as in a terminal; the plug-in sets none.

The matches Neovim highlights are painted in the editor too: `LuaScripts.SEARCH` finds them in the
window's visible lines at each redraw of it (a decoration provider's `on_win`) and sends
`eclipse_search` when they change; `SearchPort` hands them to the attached editor, whose
`editor/SearchHighlighter` merges a background into the viewer's text presentation, so the syntax
colors stay. Neovim's own highlights from the user's config, the flash after a yank and window
matches (`:match`), take the same way (`LuaScripts.HIGHLIGHTS`, `eclipse_highlights`,
`editor/NeovimHighlighter`), in their Neovim group's colors. Each report carries its window, and
the session passes on only the attached window's (`DocumentBuffers.isAttached`); one editor is
attached at a time, and its highlighter repaints its ranges away when it hands over. So with two
editors on one file (`:vsplit`), each paints only its own window's flash and matches
(`NeovimHighlightsEndToEndTest`). Design:
[SEARCH_HIGHLIGHTING.md](design/SEARCH_HIGHLIGHTING.md).


## Status bar items

`ModeStatusContribution` shows the mode when the `statusMode` preference asks for it
(`util/StatusItem`), and `ECLIPSE` while Neovim mode is off: `editor/StatusBarLabels` owns the
label and sizes it to the mode's widest text as drawn. `util/ModeLabels` is one table of every
Neovim mode string with its label (`V-REPLACE`), its tooltip in Vim's wording
(`-- VREPLACE --`) and its group, which picks the color. The item goes after
Eclipse's (`ModeStatusContribution.addTo`): a bar too narrow cuts its last item first, and in DBeaver's
SQL editor, whose bar holds more than a text editor's, that was DBeaver's own while the mode came
first. Neovim's own `-- INSERT --` on ui2's line is `'showmode'`'s, which the plug-in leaves to
`init.lua` (`core/lua/setup.lua`). Design and the mode table:
[design/STATUS_BAR.md](design/STATUS_BAR.md). A preference change reaches the item through
`Activator.applyStatusItems` and redraws via `EditorAttachManager.refreshStatusLine`,
the pages' own item (`editor/PageStatus`) too.

The pending command (`showcmd`), the message text, the error flash and Neovim's `'statusline'`
left the status bar in 0.3.0: Neovim shows the first three on its own line (ui2, "Messages and
output"), and the status line is drawn under each editor's text ("The status line in the
editor"). Their preferences (`statusShowcmd`, `flashOnError`, `statusStatusline`,
`statusStatuslineWidth`, `statusMaxWidthPercent`) were removed with them: Eclipse keeps a stored
value of a key no code asks for, unread, so a user's old setting does nothing and fails nothing
(`SettingsNamesTest.REMOVED` keeps the code from reading one again).

## The status line in the editor

Each code editor draws its Neovim window's status line in a row under its text
(`editor/StatusLineRow`), as Neovim lays out its screen and as a page editor's pane does.

- **Every editor, not only the attached one:** only the editor with the keyboard has a controller,
  and the attach manager closes it when another editor is attached. So the rows live in
  `editor/StatusRows`, one per text widget for the widget's lifetime: the next controller of the
  same editor takes the row that is there, and every row hears the lines Neovim sends for every
  window. Example: `notes.txt` and `ideas.txt` side by side, the keyboard in `notes.txt`; `ideas.txt`
  keeps its line, in `StatusLineNC`, and its text does not move a row when the keyboard comes
  back. A closed window's line is sent as one of no rows, and a window that travelled away
  leaves its editor's token without an id: the row draws nothing, and its margin stays (only the
  rows below decide it, next item). Detach Neovim, a form page and a failed
  attach take the editor's row away (`StatusRows.release`), as Neovim leaves that editor. When
  the plug-in stops Neovim, or a crash ends it, its window ids mean nothing any more: the rows go, and each editor gets one again at its next attach. A restart keeps the attached
  editor's row and its last line until the new Neovim sends one, and the others go; the row takes
  the new Neovim's rows below, which it reported while it started, so with the same config
  nothing moves (`RestartNeovimEndToEndTest`, at every leftover height). Eclipse's Toggle Split Editor gives one editor two
  text widgets on one window, so both halves show that window's line.

- **Where:** the `StyledText`'s bottom margin, as high as the rows below Neovim's window
  (`util/BottomRows`: the status line's, 1 with `'laststatus'` 2 or 3, 0 with 0 or 1, since an
  editor's window is alone in its tabpage; and the command line's, 1, or 0 with a user's
  `'cmdheight'` 0), with a `GridCanvas` over the status row as the widget's child, drawn once a
  line has come. The rows are one value the session has from Neovim's options, never from the
  lines: `STATUS_LINE` sends `eclipse_status_rows` while it installs (before its answer, so before
  any editor is laid out) and at each `:set laststatus` that changes it, ui2 its overlay
  (`LuaScripts.UI2`). So the editor's first size, sent at the attach before any line, already
  leaves out what Neovim has below its window, and no line that comes or goes changes a size.
  Before, the editor learned of the status row from the line, a few milliseconds after its size,
  and Neovim's screen was resized twice for one attach, one editor switch with `'laststatus'` 3 or
  one `:set laststatus`; a float opened in between (a picker typed at once) was laid out a row off
  (`BottomRowsEndToEndTest` checks the agreement and counts the resizes). With `'laststatus'` 3 a
  background editor's window has no line in Neovim; its row is kept, empty, so its text does not
  move when it comes to the front. A page's pane keeps the same rows (`WindowPane.rowsBelow`).
  `'laststatus'` is not among the options that make `viewport.lua` resize on its own: the margin
  change sends the editor's new size, measured with the new overhead. A margin is not text: Eclipse draws and scrolls no
  text into it, and another editor's composite (rulers, overview ruler) is not touched.
  `ViewportFollower.cells` counts rows without the margin, so Neovim's window is exactly the rows
  shown and its status line is the row under them; `VIEWPORT_OVERHEAD` already counts that row in
  the screen's size. The widget's own margin is kept and restored at detach.
- **What:** `LuaScripts.STATUS_LINE`'s `line(win)`, `nvim_eval_statusline` with `winid`,
  `maxwidth` the window's width and `highlights`, turned into cells and the groups' colors
  (`nvim_get_hl` with `link = false`), read by `util/StatusLines` into a one-row `GridSnapshot`.
  The `'laststatus'` rule is Neovim's: 0 none, 1 only with another window in the tabpage (so none
  for an editor's window alone), 2 always, 3 the current window's only.
- **Why evaluated, not the screen's row (as the pages):** each editor's window is alone in a
  hidden tabpage, and Neovim redraws only the current tabpage. The screen (grid 1) holds the
  focused editor's line only, and a background editor's would stay in the colors of the window
  with the cursor. Evaluated for a window that is not current, Neovim uses `StatusLineNC`; the script
  sets `g:statusline_winid` and `g:actual_curwin` around the call (Neovim's drawing sets them, the
  call does not), by which a `'statusline'` expression that reads them chooses its inactive
  sections. lualine reads neither when its line is evaluated: it writes each window's line as
  finished text (its own refresh reads `g:actual_curwin`, which it sets itself), for the current
  tabpage only, so a background editor shows the line lualine last wrote for its window. One
  source for every editor also keeps them drawn alike.
- **Which is newer:** each evaluation takes the next number of one counter, sent with the line, and
  `core/StatusTracker` drops a window's line not newer than its last, whichever thread brings it
  last; the row draws the window's newest line when it paints (`editor/StatusRows`). The comment
  in `core/lua/statusline.lua` ("Which line is newer") says why.
- **When:** the current window's line with each key's `STATE_SNAPSHOT` (its first argument `"1"`);
  every window's as `eclipse_status_lines` on `WinEnter` (the window left turns `StatusLineNC`),
  `BufEnter`, `BufWritePost`, `BufFilePost`, `ColorScheme`, `VimResized`, `WinResized`,
  `DirChanged`, `FileType`, `DiagnosticChanged`, and `OptionSet` of `modified`, `laststatus` or
  `statusline`, scheduled once per moment; on each attach (`NeovimSession.refreshStatusLinesAsync`);
  and when an editor's width in columns changes.
- **Width:** every tabpage shares Neovim's one screen, sized to the focused editor, so a background
  editor's window is as wide as that editor, not its own. Each row reports its editor's columns
  (`NeovimSession.setStatusLineWidthAsync`, Lua `set_width`), and every window's line is fitted to its editor's; to the window's own width
  until the editor reported.
- **Colors:** a group that leaves a color unset (`%#Identifier#`, a text color only) takes it from
  `StatusLine` or `StatusLineNC`, as Neovim draws it over the status line.
- **A modeline's line is not evaluated:** with `'modelineexpr'` on a modeline can set
  `'statusline'`, which Neovim then evaluates in its sandbox; `nvim_eval_statusline` cannot know
  where its string came from, so such a line (`last_set_sid` -1) is replaced by the default. `core/StatusTracker` passes a window's line
  on only when it changed, to every editor's listener; each row keeps its own window's.

## Neovim's line numbers

`'number'` and `'relativenumber'` are shown by a ruler column of the plug-in's own beside the text
(`editor/LineNumberColumn`). Neovim says how each window is set, never the numbers.

- **The rules:** Eclipse's own line number column and its preference are read, never changed or
  hidden. An editor has our column exactly when its window has `'relativenumber'` on, or `'number'` on
  while Eclipse's numbers are off. One that has no window for a moment (`Ctrl-O` into another file takes
  it along) keeps what it had until its next one. Our column is the ruler's last, beside the text: when
  another comes after it (folding turned on, say), it is added again. What stands beside a line is what Neovim would put there
  (`util/LineNumbers`).
- **Why a column of our own:** the other two ways were to turn Eclipse's preference on and off, which
  is one setting for every editor and the user's, or to subclass JFace's `LineNumberRulerColumn`. That
  one moves its old picture when the text scrolls and draws only the lines that came into view:
  right for a line's number, which never changes, wrong for a distance, which changes for every line.
  Ours draws all visible lines each time.
- **Which Neovim options:** `'number'`, `'relativenumber'`, `'numberwidth'`, and `'cursorline'` with
  `'cursorlineopt'` for `CursorLineNr`. Not `'statuscolumn'`, `'signcolumn'` or `'foldcolumn'`: these are
  drawn by Neovim from its own signs and folds, which Eclipse's ruler shows with its own
  annotations, and a picture of them would take clicks nobody handles.
- **The way:** `LuaScripts.LINE_NUMBERS` (`core/lua/line_numbers.lua`) sends every window's options and
  the four groups' colors as `eclipse_line_numbers`, once as it starts and after an `OptionSet`,
  `ColorScheme` or a window event, the whole state each time, and at `SafeState` if something changed
  without one of these (`autocmd InsertEnter * set nornu`, `:hi LineNr`); the session keeps the last one
  (`NeovimSession.lineNumbers`). A key that moves the cursor sends nothing: the distances count from
  the editor's caret, which is also right while Eclipse types an insert and Neovim's cursor waits. Only in a visual
  selection is the caret not always on the cursor's line, and there Neovim's own is taken
  (`VisualSelection.cursorLine1Based`, `LineNumberColumns.visualCursor`). When Eclipse changes that
  selection itself (Move Lines), Neovim's follows it, and the line comes with that
  (`NeovimSession.addFollowedSelectionListener`).
- **Which editors:** `editor/LineNumberColumns` lists every editor Neovim has shown, the background ones
  too (they have no controller, as with the status rows), and decides each anew whenever something
  changed: the state from Neovim, Eclipse's preference, an attach. The attach is announced behind the
  document's push (`NeovimSession.announceLineNumbersAsync`), since a new window's options can arrive
  before Java knows the window's id.
- **Lines:** the widget's, so a closed fold is one. The empty line Eclipse shows after a file's final
  newline has no number, as Neovim has no such line (`FinalNewlines.neovimLineCount`). Nothing is drawn
  beside the rows kept under the text (`util/BottomRows`). A click is passed on to the ruler, so
  a double-click or the ruler's menu works on the line clicked, as in Eclipse's own columns.
- **Neovim's width:** its window has the number column too, and `viewport.lua` already adds what
  stands beside the text (`textoff`) to the size it asks for, so both have as many columns of text.
- **Colors:** a group's, or Eclipse's preference for line numbers where the group has none. Neovim's
  built-in gray counts as none (the comment in `line_numbers.lua` says why).

## Messages and output

Neovim shows its messages itself. `LuaScripts.UI2` turns on Neovim's **ui2** (`vim._core.ui2`, a
Lua UI that ships with Neovim 0.12, experimental), which draws the command line and every message
into floating windows of its own, and the editor copies their cells as it does any float's
("Neovim's windows drawn from their grids"). The plug-in reads no `msg_show` event, routes
nothing, and keeps no message state of its own (`core/StatusTracker` holds only the windows' status
lines, the recording register and the pages' content).

Why the UI is still attached with `ext_cmdline` and `ext_messages` (`NeovimConnection.TERMINAL_UI`),
though nothing is drawn from those events: Neovim attaches the UI before it reads the user's
`init.lua`, and ui2 starts only after that. An error in between, with no UI taking messages, would
make Neovim wait at a "Press ENTER" prompt nobody sees, and the start would time out. Once ui2 is on,
its Lua UI takes these events and Eclipse's UI gets none. `ext_popupmenu` stays off, so Neovim draws
its popup menu itself ("Command line", "Completion: Neovim completes and draws its popup menu").

ui2 has four windows, each a float with its own buffer, whose `'filetype'` names it:

| Window | Shows | Example |
| --- | --- | --- |
| `cmd` | the command line being typed, and short messages after a command | `:e src/`, `3 lines yanked`, `E486: Pattern not found: x` |
| `msg` | messages while a line is typed, or ones ui2 shows apart from the line | a timer's `:echo` while `:` is open |
| `pager` | `g<` (the last command's output again) and long output; entered, so the cursor is in it | `:ls`, then `g<` |
| `dialog` | prompts that wait for an answer | `confirm()`, `:s/a/b/c`'s question, `input()` |

What the plug-in adds, all in `LuaScripts.UI2`, the one place it talks to ui2:

- **`'cmdheight'` 1**, set after ui2 is on. ui2 leaves it 0 and grows it while a `:` line is open;
  the window above then shrinks a row, and with the cursor on its last row Neovim moves the
  cursor. At 1 nothing moves: Neovim's screen is one row taller than the
  editor's window (decision 9, [design/VIEWPORT.md](design/VIEWPORT.md)), and ui2's line lives in
  that row, which the editor keeps under its status line (`editor/StatusLineRow`). A user's 2 or
  more is kept, in `init.lua` or by `:set`, and the editor keeps that many rows (`rows`, the sixth
  value of `eclipse_ui2_windows`; `util/BottomRows`); a height ui2 sets itself while a line is
  open fires no autocommand and is not sent.
- **A user's `'cmdheight'` 0** (`init.lua`, or `:set ch=0` later, through `OptionSet`, or a 0 set
  without autocommands, seen at the next `SafeState`) is kept as a
  wish: Neovim goes back to 1, for the reason above, and Eclipse is told (`overlay`, the fifth value
  of `eclipse_ui2_windows`; `NeovimSession.commandLineRows` 0). The editor then keeps no row for the
  line (`StatusLineRow`, `WindowPane.rowsBelow`): one more text row, Neovim's window one row
  taller, and the screen's last row is not on screen. ui2's line window reaches that row, so it is
  drawn a row higher, on the status line's row at the editor's bottom edge, with what Neovim
  stacks on it (ui2's prompt and pager windows, the popup menu of a line being typed), so that none
  overlaps it; ui2's message window ends above the status line and stays (`util/Grids.ui2Windows`).
  The line is drawn only while the cursor is in it, a line being typed; between lines it would
  cover the status line with the last line typed. Messages, which would stay on that hidden row, go
  to ui2's `msg` window (`ui2.cfg.msg.targets.default`, the target of messages the config sent
  nowhere by kind), only when it is ui2's default `'cmd'`, and back when the row returns: a config
  that chose `'msg'` keeps it. Output of more than one line,
  errors aside, still goes to the line meanwhile (`msg_show` is wrapped for it): ui2 expands the
  line upward until the next key, and `Grids` draws the line while it has more than one row, so
  `:ls` stays readable as in Neovim with 0 instead of fading with the message window's timer. The floats lie over the status
  row (`FloatingWindows.keepUnder`), as Neovim draws a float over a status line. Why not pass 0
  through: ui2 grows the option to 1 while a line is open, the window shrinks, and the text moves
  (the bullet above); drawing over the status row is Neovim's own picture with 0, without the
  move.
- **The mode on the line** (`-- INSERT --`, as `'showmode'` says) waits two seconds after an error of
  the plug-in's on that line, as ui2 makes it wait after Neovim's own, so that the error can be
  read. With a `'cmdheight'` of 0 ui2 is given no mode: the line has no row for it, and in output of
  several lines it would take the last one's place.
- **Each window as wide as the screen.** ui2 opens them 10,000 cells wide and lets Neovim clip
  them; a multigrid UI is sent the full width, past the editor's limit on a float's cells.
- **The windows' ids** go to Eclipse (`eclipse_ui2_windows`) at start and whenever ui2 makes one
  again; `util/Grids.ui2Windows` draws those always ("Neovim's windows drawn from their grids").
  The ids come after the redraw that made the window (ui2 makes its line's window anew when
  expanded output goes), and until then the new window is an ordinary float; so when they arrive
  between redraws the session sends the floats again at once (`NeovimSession`'s `onUi2Windows`).
  Example: with `'cmdheight'` 0, `:ls` and a key; without this, the collapsed line's window
  stayed over the status line until the next redraw.
- **ui2's own buffers left to it** (`ui2.bufs`): `SETUP`'s `BufEnter` sends Eclipse nothing for
  one, so entering the pager is not undone (`util/EnterDecision`), and `WINDOWS`' safety net never
  closes a window that shows one, also with the cursor in it. The buffer, not the window: a file
  opened in the pager (`gf`, `:e`) is announced like any other, and Eclipse sends Neovim back to
  the editor, as from any window it does not show (`util/EnterDecision`), so the file is never
  edited in a window Eclipse never heard of.
- **Windows ui2 made before the plug-in's script ran** (a user's `init.lua` that turns ui2 on) are
  fitted too, since no `FileType` comes for them.
- **A line inside a line** (`<C-r>=` on a `:` line): the types are kept as a stack, so when the
  inner one ends Eclipse hears the outer one's again, and Paste and the input method stay on it.
- **`:messages`** goes to its page editor, not to ui2's pager: ui2's history handler is wrapped, and
  the history is sent as `eclipse_messages`, each entry as `{kind, text}`, which `StatusTracker` makes
  a `util/ViewText` (errors marked `ErrorMsg`, warnings `WarningMsg`) for the page (decision 10).
  `g<` reaches the same handler with its `prev_cmd` flag and keeps ui2's pager.
- **The type of each command line** as it opens and closes (`eclipse_cmdline`: `:`, `/`, `?`, then
  `""`), for what the editor does while a line is open ("Command line"). While a search is typed,
  the editor follows its window's `win_viewport` only: each redraw brings one for ui2's windows too.

**The plug-in's own messages** (E37 from `:e` with changes, a refused write, `HostCommands.showError`)
go through Neovim too: `NeovimSession.echoAsync` runs `LuaScripts.ECHO`, `nvim_echo` with history, so
ui2 shows them like Neovim's own and `:messages` keeps them.

With ui2 Neovim never waits at a "Press ENTER" or "-- More --" prompt. Messages that come at any
time (a timer's, an autocommand's, one echoed later with `vim.schedule`, as the message `]d` echoes
after its jump) are drawn when they come.

**Why the cells, not a line of Eclipse's own.** Before 0.3.0 the plug-in drew the line itself, in
an SWT `Text` fed by `cmdline_show` events, with a message line and an output popup fed by
`msg_show`: each prompt, each kind of message, each way output grows, and each input method's way of
editing a text field was a case of its own to get right, and still differed from Neovim (no `:s///c`
prompt, no pager). ui2 is Neovim's own answer to all of them, and the editor already drew floats
from their grids, so copying ui2's cells makes the line exactly Neovim's for the cost of drawing a few
more floats. What it costs: the line is no text field, so macOS's press-and-hold accent menu does
not open there, and the input method needs the filter described under "Command line".

**No switch back.** There is no setting for the old `:` box and message line. The dedicated Neovim
is pinned to one release (docs/UPGRADING.md, "Neovim"), so ui2, experimental as it is, changes only
when the plug-in moves to a new Neovim, and each such move must pass the specs that pin every ui2
behavior the plug-in relies on (`tests/unit/src/test/lua/ui2_spec.lua`) and
`NeovimUi2IntegrationTest`, with a real UI attached, before it ships. A second, old path would need
its own tests and would drift. A Neovim of the user's own (`-Dneovim4eclipse.nvim`) without ui2
shows no command line; the session logs ui2's error.

**noice.nvim** refuses to draw the command line and the messages beside a UI that draws them
itself: it switches those views off with two lines at start (one for `ext_cmdline`, one for
`ext_messages`; the plug-in leaves `ext_popupmenu` off), and those stay filtered out of the
start-up warning ("Command line", start-up). The rest of it keeps running: its notifications and
its popup menu are floating windows of its own, drawn as any plug-in's (`NoiceIntegrationTest`,
with the real plug-in).

## Command line

Neovim draws its command line itself: ui2's `cmd` window, on the editor's command line row under
the status line ("Messages and output"). The editor's `StyledText` keeps the keyboard while the line is open, and every key goes
on to Neovim as in normal mode, so Neovim's history, completion, registers, mappings and
abbreviations all apply, and nothing in Eclipse edits a text of its own.

- **Keys** go to Neovim in its notation (`util/KeyMapping`), through the session's input thread, in
  order with every other key. The `Ctrl` letters ticked in the **Normal** column of the Ctrl Keys
  page go to the line (`<C-r>`, `<C-u>`, `<C-w>`), as in normal mode (`util/KeyContextRule.Column`).
- **Eclipse's commands** run before any widget sees a key: Cmd+V (or Shift+Insert) is Eclipse's
  Paste, whose editor handler would paste into the document. While a line is open,
  `editor/CommandLineEditHandlers` activates handlers for Paste, Copy, Cut and Select All in the
  editor site's handler service; their expression ranks as depending on the focus control, above the
  editor's own handlers, so they win. Paste sends the clipboard's text as `nvim_paste` into Neovim's
  line; the other three do nothing (the line's text is Neovim's; `<C-r>` is the Vim way to put a
  register into it).
- **Opening and closing** follow Neovim: whoever opens a line (`:` or `/` typed, a mapping, a count,
  `:` in visual mode, an operator's `d/`, `input()`, `confirm()`), `LuaScripts.UI2` reports it
  (`eclipse_cmdline`), and the controller turns the edit handlers and the input method on
  (`NeovimEditorController.onCmdlineType`). Neovim mode turned off sends `<C-c>` to a line still open.
- **The input method** (Japanese, Chinese, Korean) would compose into the `StyledText`, the widget
  with the keyboard, and so into the document. `editor/LineInputMethod` takes the widget's
  `ImeComposition` events first, with a display filter, while a line is open (a filter runs before
  any listener, and an event whose type it clears goes no further). The same filter is on whenever
  the keys are Neovim's and not Eclipse's (`LineComposition.composesInNeovim`: everywhere but in an
  insert Eclipse types): in Normal mode in the text, the widget composed into the document too,
  each step went into Neovim's buffer and undo history, and `u` brought the composing text back as
  text. There the commit goes to Neovim as typed keys (`r` then か replaces a character), and the
  box stands at the editor's caret, which is on Neovim's cursor (`NeovimEditorController.compositionCell`).
  On the line the composing text is drawn in
  a small box at the line's cursor (`FloatingWindows.cursorCell`, from Neovim's cursor in ui2's
  grid), the editor's `Caret` is moved there while composing and put back when the composition ends
  (every system opens the candidate list at the widget's caret, whatever `COMPOSITION_OFFSET`
  answers; in a plug-in's float, where Eclipse's caret is hidden and the widget has none,
  `CursorStyleController.composing` gives it a thin stand-in for the composition, under the
  composing text's box (which goes back over Neovim's windows each time they are drawn, since
  under Wayland SWT raises a window it restacks over every other child: `LineInputMethod.windowsDrawn`);
  and put back there at each repaint while composing, since StyledText
  moves its caret to the text whenever the text is redrawn meanwhile: new highlights, a scroll;
  not a move of the caret offset alone on Windows, which repaints nothing), macOS's selection request is answered (SWT 3.128's Cocoa side throws without one), and
  at the commit the committed text goes to Neovim's line as a paste. The filter clears the event's
  type but leaves `doit` true: on macOS a refused commit tells Cocoa no key input happened, and
  Cocoa then sends the Enter that ended the composition, which would run the line. Every system also delivers a commit as key presses (on macOS with
  Enter's key code, which would run the line), so a second filter drops the presses that repeat a
  commit (on macOS without refusing them, too: SWT leaves out the presses after a refused one, and the plug-in,
  still waiting for them, took the user's own next key for one). The decisions are `util/LineComposition`, plain and unit-tested:

  ```
  changed("k", 0)    composing "k"    send nothing
  changed("可", 0)   composing "可"
  changed("可", 1)   composing ""     send "可"
  key '可'                             dropped: already sent
  key 'x'                              kept: an ordinary key
  ```

  The line or float it is composed for closing, or its insert ending (a plug-in's `stopinsert`), ends a
  composition too. An input method that commits its text then does so late on Linux, where it runs in a process of
  its own: the word would be commands in Normal mode, so one commit of just that word, with nothing composed since,
  is dropped (`LineComposition.abandon`). A new word is for where Neovim is as it begins, asked of the session then
  (`LineInputMethod.composed`): the report that the insert is over may still be on its way, and the word would end
  with an insert it was never in. A commit asks again, so that a word whose insert is over is not sent. One that is
  sent into an insert goes to Neovim in one input, as a terminal sends it: letter by letter, the insert could end inside
  the word, and the rest was commands (`NeovimEditorController.commitComposition`). `q:` and the pages still send it
  letter by letter: there a word comes as key presses on Linux and Windows, and `GridInputMethod` sends it so on macOS. What the
  session does not know yet stays: while a user's slow `InsertLeavePre` handler runs, Neovim is still in the
  insert, and a word begun then ends with it.

  A click or the focus leaving ends a composition, unsent. On Linux the input method ends it
  itself; one set to commit then (IBus's "commit" mode, usual for Korean) has its text sent, since GTK
  delivers that commit before the click and like any other. On Windows SWT commits it when the focus leaves (its `IME.WM_KILLFOCUS`, before
  `FocusOut`, the focus already elsewhere), and the plug-in drops that commit
  (`LineComposition.commitIsAnEnd`): sent, it was Neovim's input, so `r`, composing `か`, then
  Alt+Tab replaced the character. SWT also hands a click in the text to the input method,
  which kept its candidate list open; so the plug-in cancels the composition there with Win32's
  `ImmNotifyIME(..., CPS_CANCEL, ...)` (cancel, never complete: nothing composed reaches the line).
  On macOS the input method never ends it, so Cocoa's `discardMarkedText` is called, and then an
  empty composing text is set on the widget's view (`[view setMarkedText:@"" selectedRange:{0,
  0}]`), whose event the filter takes: `discardMarkedText` ends the composition for the input
  method alone, and SWT's `IME` kept its text and where it began (offset 0, the filter's usual answer to
  `COMPOSITION_SELECTION`), so the next commit to reach the text widget deleted that many characters
  at the start of the file. The empty text is set only while SWT still holds the composition: it would
  otherwise count as a new one, and replace the user's selection with nothing. Eclipse mode
  chosen with the tool bar's button is neither a click in the text nor a loss of the focus, so there
  the plug-in ends it on Linux too, with GTK's `gtk_im_context_reset`. SWT has a call for none of
  them: all go through SWT's internal classes, by reflection, guarded, each looked up before the first
  is called: a later SWT without them only leaves the composition open.

  macOS asks the filter's two questions, where a point is in the text and what is selected, for *Look
  Up* (Ctrl+Cmd+D) too, with nothing composed. While text is selected in the text (Visual mode), the
  text widget answers them itself, as in Eclipse mode; "nothing selected" left Look Up without a word
  (`LineInputMethod.askedAboutTheSelection`). A composition begun then is held at the selection, and
  the filter keeps it from the document like any other.

  A composition has one owner: when the keys change hands (Eclipse mode chosen in Normal mode or
  left again, an insert Eclipse types that ends by itself, Neovim detached, another editor activated) it
  ends, and the other side gets nothing of it. In an insert Eclipse types, Eclipse mode changes
  nothing: the keys are Eclipse's before and after, and the composition goes on.

  In an insert, a composition is the widget's only once Eclipse may type there. Until the editor has
  Neovim's text, at the insert's beginning and after a `Ctrl-W`, a letter typed goes to Neovim
  (`KeyRouter`), and so does a word composed: in the widget it would be replaced by that text when it
  arrives. If the word is still being composed then, the insert stays Neovim's until it is committed
  (`KeyInput.keepWhileComposing`, asked in `StateSync.letEclipseTypeIn`, where every turn of Eclipse's
  begins); its commit hands the insert back, as any key typed in that gap does. So an insert that begins
  while something is composed in Normal mode does not end it: the word goes into the insert.

  A composition also ends with the line or the float it was composed for (`LineComposition.Place`, told to
  `LineInputMethod.follow` at each of Neovim's reports). Normal mode is Neovim's too, so nothing
  changes hands there; left alone, the text stayed drawn where the line had been, and its commit went
  out as Normal-mode keys. A line or a float that opens ends nothing: the first keys after `:` are often
  composed before Neovim has reported its line.

  SWT remembers where a composition stands in the text
  (`IME.getCompositionOffset()`), and each of its events means "replace the part from there", also
  one that comes after the end: on Linux the input method runs in a process of its own and answers
  later, and on GTK the place outlives an emptied composition, up to the next key.
  - *From Neovim to Eclipse:* the filter told SWT the document's start, so an event let through
    would replace the text there. `editor/CompositionLeftover` keeps them from the widget until SWT
    holds no place any more. It is the widget's, not the controller's, which goes each time another
    editor is activated.
  - *From Eclipse to Neovim:* the composing text is in the document. `LineInputMethod` takes it out
    at once and keeps what follows from the widget. `か` would stay behind otherwise, and the rest of
    the word reach Neovim as commands. The same goes for each hand-over of typed text, at the end of an
    insert and at a `Ctrl` key that is Neovim's (`LineInputMethod.beforeHandOver`, in
    `NeovimEditorController.consumeSyncPoint`, which every hand-over goes through): Neovim would record
    `か` for `.` and in its undo history, and `u` would bring it back.

  `StyledText` draws the composition's underline from SWT's `IME` object, not from the events, so also
  while they are kept from it, and it keeps each line as laid out until something changes it. A line laid
  out meanwhile has the user's own characters underlined where SWT holds the composition (after `か` left
  the document, the letter that followed it). While something is composed it is left so; at the event that
  says it is over, `editor/CompositionUnderline` has the lines laid out again, once.

  Where the composing text stands, `editor/ComposingText` counts itself. SWT moves the place when text
  before it changes, but too far, by the caret's distance inside the composition
  (`StyledText.handleTextChanged`), and Neovim's plug-ins change text from timers: a "last changed"
  stamp on line 1, and the next step of the composition replaced the letters after it. The first event
  has the place right; from there every change of the text is counted, and SWT's place is put right
  before each event. If the composing text itself was changed (`Ctrl+Backspace`,
  which an input method may let through), its place is not known: nothing is taken out, and the next
  event puts its text at the caret and replaces nothing. An editor attached in the middle of a word
  takes text and place from SWT (`ComposingText.adopt`).

  The command-line window and the page editors have the keyboard themselves, on a canvas, and there the
  committed text is typed into Neovim. On Linux and Windows the plug-in does not show what is still composed. On macOS SWT keeps the keys of a
  composition from a canvas only if it has an `IME` object, and the key press that brings the commit carries
  the key that ended it (Enter, for か): without more, the Enter ran the line. `editor/GridInputMethod`
  gives the canvas that object, types the commit from it, and ends a composition at a click anywhere in Eclipse, when the focus
  leaves, or when the line, float or insert it is composed for is gone (`LineComposition.Place.goneAt`, as in the editor). Linux and Windows need none of it. With that object the plug-in also learns what is composed, and
  draws it at Neovim's cursor in the same box as on the `:` line (`editor/ComposingBox`). The canvas gets a
  `Caret` that is never visible, put at that cursor meanwhile: macOS opens the candidate list under the caret, and
  in the corner of the screen when the canvas has none.

  macOS's press-and-hold accent menu needs a text field and does not
  open on the drawn line; dead keys (Option+E, E) are ordinary key presses and work. SWT's side is
  checked with synthetic events on each system (`LineInputMethodTest`; on macOS also through Cocoa's
  own `setMarkedText:selectedRange:` and `insertText:` on the widget's view, as an input method calls
  them); the whole
  way is, with a real input method (`InputMethodEndToEndTest`: IBus in a session of its own, the
  Microsoft IME and Apple's on the desktop; CONTRIBUTING.md, "The input method tests"). On macOS a person
  checks what no test does, Look Up and a dead key among it (docs/MANUAL_CHECKS.md, `ime-keys`).
- **Candidates** for Tab are Neovim's own popup menu (the UI is attached without `ext_popupmenu`),
  drawn by Neovim into a grid of its own, which the editor draws as a float over the text above the
  line ("Neovim's windows drawn from their grids").
- **Search preview:** while a `/` or `?` line is open, `win_viewport` carries Neovim's `'incsearch'`
  match (no `CursorMoved` fires then); the session dispatches it as the cursor, so the caret and view
  follow the match, and Esc or Enter then set the real cursor through the state read after that key.
- **`q:`** (the command-line window) is drawn over the bottom of the editor from its grid: see
  "Neovim's windows drawn from their grids" below.
- **Ex mode** (`1q:`, `:exmode`) is a command-line window too, but runs each line itself
  (`nvim_exec2`, `vim.cmd`, and `ex_docmd` to learn whether a block is complete), so no
  `CmdlineLeave` fires for it. `LuaScripts.EX_MODE`
  (`core/lua/ex_mode/`) passes each line through the same gate as the `:` line's, in two files: an
  adapter (`neovim.lua`), the one place that knows Neovim's Ex mode inside, which turns Ex mode off
  on a Neovim whose code it does not know (a fingerprint of it), and the policy (`init.lua`): the
  gate, a `WinEnter` guard that ends Ex mode when Neovim's window leaves it, and Ex mode opened
  again after an Eclipse command. After a jump of Neovim's own (`:b`), the show of the editor
  Eclipse brings to the front (`windows/init.lua`) leaves Neovim in Ex mode's window, so Ex mode
  stays open. That editor draws the window from the start and gives it the keyboard
  (`NeovimEditorController.start`), since Neovim reported it to the editor left; what its attach
  sends for Neovim's current window (word wrap, the lines shown) finds Ex mode's there and is sent
  again once that closes. Where Eclipse has no editor for the file (`:exe "e nosuch.txt"`), the
  attached one, which draws the window still, is shown again and Ex mode stays open too. A show for
  any other reason (Detach, then Attach Neovim) ends Ex mode: one value, `takeNeovimCursor`, tells
  the editor and Neovim which it is. Each file's comments list its rules.
- **Working folder:** the controller sets the window's folder (`:lcd`, silently) to the editor's project
  root, or the file's folder outside a project, so that `:e` completion and `:!` start there.
  A relative `:e`, `:w` or `:wq` name is then relative to that folder, as in Neovim: `HOST_COMMANDS`
  hands Eclipse the full path (`expandcmd()`, `fnamemodify(':p')`), and `util/EditPath` is only the
  fallback for a name that arrives relative.
  Neovim's process then works in that folder, and Windows refuses to delete a folder a process works
  in. So before Eclipse deletes or closes a project, `editor/ProjectFolderExit` (a workspace listener
  for `PRE_DELETE` and `PRE_CLOSE`) has Neovim move every working folder inside it, global, tab page's,
  window's and buffer's (`:bcd`, Neovim 0.13, hidden buffers too: shown again, one would enter its
  folder), to the folder's parent (`LuaScripts.LEAVE_FOLDER`), and waits for the answer at most
  1 s, on whatever thread deletes the project, the UI thread included: the delete must not start
  before Neovim has moved, and the bound keeps a busy Neovim (one waiting for the character after `f`,
  say) from hanging Eclipse. Past it, the delete goes on and may fail on Windows, as before. The
  request goes straight to Neovim, not through the input thread, whose work can itself wait for the
  UI thread.
  A project's rename is announced by the same `PRE_DELETE`, so Neovim leaves then too (Windows does not
  rename a folder a process works in either). The `POST_CHANGE` that says the old name is gone names the new
  one, and each working folder that was moved goes back to its place below that; one the user changed
  since stays. Not into a name with a `$`, which `chdir()` would expand. A project moved to another place on
  disk under its old name sends no `PRE_DELETE`, so Neovim neither leaves the old place nor follows.
- **Host commands are parsed by Neovim** (`LuaScripts.HOST_COMMANDS`): Enter on a `:` line goes to Neovim
  like any key. Just before the line runs, a `CmdlineLeave` autocommand parses it with
  `nvim_parse_cmd()` (not `CmdlineLeavePre`: a typed Enter fires that before it expands an abbreviation,
  so with `cnoreabbrev Q q` it has `:Q` where `:q` runs). The autocommand is made before `init.lua` is read
  (`NvimExecutable.FIRST_HOOKS`): an error in one `CmdlineLeave` handler makes Neovim skip those after it and
  still run the line. One gate decides it: a command Eclipse carries out (`:q`, `:wq`, `:e`, `:tabn`
  ..., the table in `util/HostCommand`) runs only alone on its line. A line with no line break that
  the parser reads as one such command (`:tabn 3`, and `:terminal make | tee log`, whose `|` is the
  command's) is replaced with `setcmdline()` by `:Eclipse ++run {the line, in hex}`, a user command
  that decides it when it runs, carries it out (the full name, the `!` and the arguments as data,
  never a second line to be parsed, the way a hand-typed `:Eclipse[!] {full name} {args}` goes),
  which sends `eclipse_command`, and puts the typed line back in the history. Example: `:tabn 3`
  is carried out as `tabnext` with `3`. Any other line is split by its text alone at every `|`, line break and carriage return (after
  which `:help` runs the rest), and
  when a part may be Eclipse's, the whole line is refused (`:w | q`, `:echo 1 | tabn 2`); else
  Neovim runs it as typed, by its own rules. The split is stricter than Vim's reading (a `|` in a
  string or a pattern splits too), never looser, so no rule of Vim's command line (a `|` given to
  a shell, kept by `:g` or `:normal`, a line break the parser and the run read differently) can
  hide a command for Eclipse; the parser is trusted only to find one, never to clear a line
  (`:let x = 1 | q` parses as one `:let`, and is refused). The cases are a table in
  `host_commands_spec.lua`. Since this happens on Neovim's command line, a mapping's `:q<CR>`, a macro,
  `:normal` and `@:` go the same way. What each command Eclipse carries out becomes on each route,
  these and the ones below that Neovim runs itself, is a table in `command_routes_spec.lua`.
  Replacing the line rather than cancelling it (`v:event.abort`) keeps
  `@:` working: a cancelled line is no "last command line" (E30), as an experiment on Neovim 0.12 showed.
  The rules the Lua side checks (what each command may have after it, the largest count) and
  what it must know of each command (`HostCommand.Flag`: whether Neovim waits for it, whether it
  takes a file name or a `+cmd`, whether it acts on the buffer shown, which write `:wq` and `:x`
  are) are `util/HostCommand`'s table, sent as the script's argument (`rulesForNeovim`); the Lua
  side keeps no list of its own, so a command added there is handled alike on both sides. A command Eclipse still refuses (a
  hand-written `:Eclipse quit foo`) is answered with Neovim's error for it (`HostCommand.refusal`,
  `E488: Trailing characters: foo`), which ends Neovim's wait at once, or is shown.
- **Safety nets** for what Neovim runs itself (`<Cmd>bd`, `vim.cmd.quit()`, `:bufdo bd`, a command
  that `:windo`, `:g` or `:exe` runs, such as `:exe "q"`): `BufDelete` / `BufWipeout` on a document
  buffer and a quit send `eclipse_buffer_closed`, and `EditorAttachManager` closes the editor
  showing that buffer (asking about changes). A quit is told only once Neovim has carried it out:
  `QuitPre` notes the plain windows showing the buffer (no floating or side window), before
  Neovim decides, and `WinClosed` (one of them closed) or `VimLeavePre` (Neovim ends) sends the
  notice. When Neovim next waits for a key in normal mode (`SafeState`), a noted window that went
  without a `WinClosed` is told of too, and every other note is dropped. A window the plug-in closes
  itself has its note dropped first (`forget_quit`), and the notice names the window, so that of two
  editors on one file the one that quit closes. So a quit Neovim refuses (`<Cmd>qa` with a changed
  buffer, E162) leaves the editor open. They cannot stop Neovim: on
  its last window a quit still ends it. Ignored while the session closes (its `:qa!` fires
  `VimLeavePre` too) and for a buffer no editor shows (a closed file's kept buffer). The buffer
  number is turned into its document, and the window into its editor's, as the notice is read, on the RPC reader thread
  (`DocumentBuffers.onClosed`), and the editor is found by that document, not by the number: a
  show queued before the notice may find a wiped buffer gone and make it anew under another
  number before the UI thread gets to the notice (a plug-in's `:bwipeout 5` just as that editor is
  activated). Neovim sends the notice during the wipe, before any later answer, so the show
  cannot have changed the number yet. A `:noautocmd bwipeout` sends no notice; there the editor
  stays, and its next show makes the buffer anew (`DocumentBuffers.show`).
- The notification becomes a `util/HostCommand` (`NotificationBridge`), reaches the editor with
  the focus (`core/FocusRouter`, `FocusTarget.onHostCommand`), is turned into IDE calls by `util/HostCommandRunner`
  (`:wqa` saves all, then closes all only if every save worked; an editor's `:wq` never comes:
  Neovim writes it, then sends `:q`) and carried out by `editor/HostCommands`.
  `editor/NewFiles` handles files that do not exist yet: `:e new.txt` opens an empty editor, picked by
  the file's name, and a write creates the file through the document provider instead of Eclipse's
  save, which would open Save As (see [NEW_FILE.md](design/NEW_FILE.md)). The editor is opened by location
  even inside a project, because a text editor refuses to show a workspace file that does not exist;
  after the first write it is switched to the workspace file, keeping its Neovim buffer
  (`EditorAttachManager.replaceInputKeepingBuffer`, `core/EditorBuffers.move`).
- **Too old a Neovim:** `NeovimConnection.checkVersion` asks `vim.version()` before attaching and
  refuses anything below `util/NeovimVersion.MINIMUM` (`core/UnsupportedNeovimException`, shown by the
  "Neovim not started" notice). One minimum instead of per-feature checks, raised readily
  (docs/UPGRADING.md, "Neovim").
- **Start-up and the user's configuration:** under `--embed` Neovim runs `init.lua` only after
  `nvim_ui_attach`. An error there is a message event that arrives before Eclipse listens, and
  Neovim goes on (with `ext_messages` there is no hit-enter prompt to wait at; ui2 is turned on
  only after the config ran).
  `NeovimConnection.waitForStartup` therefore waits for an idle answer and keeps the errors
  (`:messages`) for a one-time warning
  (`editor/StartupErrorNotice`, `util/StartupErrorReport`). noice.nvim's two
  "can't work when the GUI has ext_cmdline enabled" lines (for `ext_cmdline` and `ext_messages`)
  are left out of it (`StartupErrorReport.withoutKnownNotices`, those exact sentences only) and
  logged: noice switches off its command line and message views, the rest of it runs, and Eclipse
  works, so they are no error to fix.
- **Output:** a command runs in Neovim as typed, so the history, macros and `@:` see it, listings
  such as `:ls` too. What it prints Neovim shows itself, in ui2's windows (see "Messages and
  output"). The plug-in redirects nothing itself, so a user's own `:redir` works as in Vim.
  (`core/CommandRunner` still types whole lines for `commandAsync`, waiting until Neovim is idle, at most
  60 s, before refreshing Eclipse.)


### Neovim's windows drawn from their grids

Neovim draws each window into a grid of its own (`ext_multigrid`, `core/NeovimConnection.TERMINAL_UI`,
with `rgb` for 24-bit highlight colors). The editors show their documents themselves; the plug-in
draws the grids of the windows that have no document behind them: the command-line window (`q:`),
the floating windows, the one with the focus with Neovim's cursor (below, "Floating windows"), and
Neovim's own floats, ui2's command line, messages, pager and prompts and the popup menu, drawn
always, with the cursor in them too (below, "Always drawn").

```
Neovim  ── redraw: grid_line, grid_scroll, win_pos, hl_attr_define, flush ──▶  RPC reader thread
  CmdwinEnter ── eclipse_cmdwin(win, type) ──▶ NotificationBridge
                                                ├─ util/GridEvent   parse the batch
                                                └─ NeovimSession.EventSink
                                                     util/Grids     every grid's cells; at flush the
                                                                    command-line window's, if changed
                                                     ── util/CommandWindowView (immutable) ──▶ listeners
NeovimEditorController ── UI thread ──▶ editor/NeovimWindowPanel (OverlayFrame over the bottom rows)
                                          └─ editor/GridCanvas   cells, colors, cursor
keys in the panel ── NeovimSession.inputAsync ──▶ Neovim (every mode; Eclipse never types there)
left button, wheel ── GridCanvas.cellAt ── commandWindowMouseAsync ── nvim_input_mouse(grid) ──▶ Neovim
focus elsewhere ── closeCommandWindowAsync ── <C-\><C-N> twice, then cmdwin.close() ──▶ Neovim (nothing runs)
```

- **Whose cells are kept** (`util/Grids.wantsLines`): the drawn window's grid's, and a new grid's
  until its window is known: Neovim sends a grid's `win_pos` at the end of a redraw, after its lines.
  An editor's window's lines are then left out unread (`GridEvent.fromRedraw`), not even parsed.
- **Its mode stays in the panel:** while the window is open, `NeovimEditorController.onModeChanged`
  hands Neovim's mode only to the panel's cursor (a block, a bar in insert mode); the editor keeps
  its caret and never types. The cursor and buffer reports are already filtered by window.
- **Neovim stays in it:** the window is a split Neovim enters, and its first `BufEnter` comes before
  `CmdwinEnter` marks it, so `LuaScripts.SETUP` reports it as any window's; the session's way back
  to the editor's window asks Neovim first and leaves it in the command-line window
  (`LuaScripts.STAYS_AFTER_ENTER`). Later `BufEnter`s in it are not reported.
- **Closed by its type** (`NeovimSession.closeCommandWindowAsync`, `LuaScripts.CLOSE_COMMAND_WINDOW_KEYS`):
  `Ctrl-\ Ctrl-N` twice ends whatever is half typed (a command such as `r` or `d`, a `:` line
  typed in the window, Insert or Visual mode; in Normal mode it does nothing), then
  `neovim4eclipse.cmdwin`'s `close()` closes the window that `win_gettype()` calls `command`,
  wherever the cursor is (a window like any other, which a plug-in can leave; `Ctrl-W`'s window
  commands are Eclipse's there, `core/lua/window_commands.lua`, as in any window), with its
  buffer, its line dropped. Keys, not a Lua call: while Neovim waits for a command's next key it
  answers no call. Not `<C-c>`: in that window `Ctrl-C` goes back to the command line with the
  line under the cursor.
- **Where it lies:** over the editor's bottom rows, as high as the window (`'cmdwinheight'`), and
  ending on the top of the command line's rows, which the editor keeps at its bottom
  (`util/BottomRows`, the user's `'cmdheight'`): `NeovimWindowPanel.bottom`. As in a terminal, the
  window opens above the command line, so what Neovim shows there meanwhile (the last command, a
  message, `-- INSERT --` in the window) stays whole; the panel covers the editor's status line (with
  `'cmdheight'` 1 or more).
  With `'cmdheight'` 0 the editor keeps no row for the line, and ui2 draws it, when it opens, over
  the editor's last row (`util/Grids`, lifted): the panel ends above that row too, so that a
  one-row line covers none of the window's rows. Its own status line (`[Command Line]` in a
  terminal) is not drawn.
- **Under Neovim's floats:** as a terminal draws a float over the command-line window, the floats
  lie over the panel, and the panel over the status line's row (`FloatingWindows.keepUnder`, in
  that order; `NeovimWindowPanel.lieUnder`, which both hosts call, also restacks when the panel
  is made, since SWT adds a new child below the others; the panel is moved only then, as moving a control on
  macOS drops the keyboard focus it holds). A click or the wheel that falls through a window
  taking no mouse (a notification) stops on the panel and does nothing, rather than reaching the
  text the panel covers, which would close the window. A `:` line typed in the window that wraps, a message of several lines (ui2's line
  grows upward) or a plug-in's window cover the panel's bottom rows while they show; the keys stay
  with the panel, as a float takes no focus.
- **It stays there when the text scrolls:** `StyledText` moves its children along with the text (the
  wheel over the code during an insert, the scroll bar), so the panel is put back at each paint, as
  the floats are.
- **Its own floats go by the panel:** the popup menu of a word completed in the window, or a
  plug-in's float at its cursor, is placed as many rows and columns from the panel's first cell as
  it is from the window's in Neovim (`FloatWindow.commandWindow`, `FloatPlacement.placeOver`). By
  Neovim's rows it lay one or two too high, since the panel ends on the command line, where Neovim
  has the window's status line and the editor a part of a row more; a list under the window's first
  line then covered the line being typed. Which floats these are, Neovim says: the grid a float
  hangs on (`anchor_grid` of `win_float_pos`) is the window's, or that of a float that hangs on it
  (a list's scroll bar and documentation go with the list; `Grids.hangsOn`). The list is
  drawn however it opened, by `Ctrl-N`, `Tab` or a config (`vim.fn.complete()`): in an editor it is
  left out while Eclipse types the insert (`Grids.eclipseTypes`), but while this window is open every
  key is Neovim's, in it and in a plug-in's float over it. Not followed: a float a plug-in places by the screen
  (`relative = 'editor'`, as nvim-cmp computes its list's place, and Neovim's box with a
  candidate's documentation), which keeps Neovim's rows; Neovim does not say that it belongs to the
  window, and moving every float would take a notification elsewhere from its place.
- **The screen keeps its size** while it is open: `NeovimSession.resizeGrid` waits (`gridPending`),
  since Neovim's editor window is shorter by the window's rows and the overhead would count them.
- **`Ctrl-F` on the `:` line:** Neovim closes its line and opens the window; the panel takes the
  keyboard at `eclipse_cmdwin` (sent at `CmdwinEnter`). A `:` typed in the window opens ui2's line
  as anywhere; when that line ends, the controller gives the keyboard back to the panel
  (`onCmdlineType`).
- **The mouse** (left button and wheel, every mode): `GridCanvas.cellAt` turns a point into the
  window's cell, and `NeovimSession.commandWindowMouseAsync` sends it with `nvim_input_mouse` on the
  window's own grid (`util/Grids.drawnGrid`, kept with each drawn view). Neovim counts double
  clicks and drags itself, as for a terminal; a drag is sent only when it reaches another cell. The
  right and middle buttons do nothing there. A click can reach Neovim after the window closed (an
  Enter typed just before it is handled first); it names a grid no window has, and Neovim drops it,
  since a new window always gets a new grid number (`NeovimSessionIntegrationTest`,
  `aClickOnTheGridOfAClosedCommandLineWindowDoesNothing`). The editor's mouse is another path
  (`LuaScripts.MOUSE` maps a document position to Neovim's screen, grid 0), since Eclipse draws the
  editor's text.
- **Colors:** a highlight's own colors where it sets them, the editor's text and background where it
  leaves them to the default (`util/GridSnapshot.colors`); `'background'` follows the editor's
  (`LuaScripts.SET_BACKGROUND`, sent at the start and at each theme switch).

**Floating windows** (a plug-in's panel of key hints, a note opened in the background, a
picker's prompt the cursor is in) take the same road, with a list of windows instead of one:

```
Neovim  ── redraw: grid_line ..., win_float_pos(grid, win, ..., zindex, compindex, screen_row, screen_col) ──▶
  NotificationBridge ── util/GridEvent.WinPos ──▶ NeovimSession.EventSink
      util/Grids.floatsIfChanged   at flush: every float, the cursor's with the cursor, lowest first (zindex, then compindex)
      ── List<util/FloatWindow> (immutable: cells, row and column over the editor's window) ──▶ listeners
NeovimEditorController ── UI thread ──▶ editor/FloatingWindows
                                          ├─ util/FloatPlacement   cells to pixels, edges
                                          └─ one editor/GridCanvas per window (SWT.NO_FOCUS), a child of the text
```

- **Which floats** (`util/Grids.floatsIfChanged`): every float, once the session's start is done
  (`NeovimSession.floatingWindowsDrawn`; before, `Grids.drawFloats(false)` leaves plug-ins' floats'
  lines unread). The one with the focus, whose grid the cursor is on,
  is drawn with Neovim's cursor (`FloatWindow.focused`): a block, a bar in Insert and Replace mode
  (`FloatingWindows.setInsertMode`, from the controller's mode, as the command-line window's panel
  does), redrawn as the cursor moves. Meanwhile the editor's caret is hidden
  (`CursorStyleController.setHidden`: the caret is taken off the `StyledText` and put back, since
  `StyledText` makes an invisible caret visible again at each scroll), so that one cursor shows
  where the keys go; ui2's windows, which have the cursor while a `:` line is typed, leave it shown.
  Leaving the editor moves Neovim out of it (above, section on `BufEnter`: `move_out_of_float`); one the editor does
  not draw (hidden, past the limits) is closed by the one check
  (`Grids.unseenCursor`, `WINDOWS`' `close_undrawn`), however Neovim got into it.
  Keys are never sent to a canvas (`SWT.NO_FOCUS`): they go to the editor, and from there to
  Neovim, which puts them in the window that has its cursor.
- **What a huge window costs**: `GridCells` makes its arrays at `grid_resize`, before anyone knows
  whose grid it is, so past `GridCells.MAX_HELD_CELLS` a grid holds only its size.
- **How many** (`Grids.MAX_FLOATS` floats and `MAX_FLOAT_CELLS` cells at most, in
  all; their numbers in docs/USER_GUIDE.md, "Floating windows", which `GridsTest` holds to them), taken Neovim's own first (ui2's, the popup menu), then the cursor's (the window the keys go
  to), then highest in the stack first (`zindex`, then `compindex`, as they are drawn), each one if it still fits; the rest are left out, and that
  is logged once. Neovim does not shrink a float a plug-in asks for (200 by 60 on a screen of 80 by
  24 comes as 200 by 60), and each changed redraw copies a drawn float's cells for the UI thread.
  One budget for all of them bounds that work, its memory and the number of canvases with one
  check; the cells are counted before they are copied. `GridCanvas.paint` also draws only the
  cells its size shows, and a word at a time (`GridSnapshot.runEnd`: plain characters with one
  highlight), since on macOS each single character drawn costs SWT a text layout of its own. A word
  drawn at once follows the font's own widths, not the cells', so this is done only in a font whose
  characters are all as wide as the cells (`TextColumns.even`) and for a word that measures as wide
  as its cells (a font can draw `fi` as one narrower sign); otherwise each character is drawn at its
  column.
  On macOS a character that is not plain ASCII is drawn through a text layout, kept until
  the paint ends, on the font's own baseline (`GridCanvas.BaselineText`): `GC.drawString` would put an emoji or
  a Thai letter, which come from another font, a few pixels too low.
- **Not see-through** (`Grids.dimsOnly`): a canvas covers the text, so `'winblend'` (the
  `blend` of `hl_attr_define`, in `GridEvent.HlAttr`) cannot be drawn. A blended float with text
  is drawn solid; one with every cell blank and blended is there only to dim the text below
  (a backdrop a plug-in lays under its own window) and is left out, since drawn it would hide the editor
  behind a block of its color, unless it has the cursor: the keys go to it, so it is drawn (left
  out, `unseenCursor` would close it). Neovim's own (ui2's, the popup menu) are always drawn.
- **Where** (`util/FloatPlacement`): one rule, but for the floats of the `q:` window ("Its own floats go by the panel", above). Neovim sends the screen cell it worked out for the
  float's top left (`screen_row`, `screen_col`: the anchor's corner, the window or float it hangs
  on and the cursor are settled in them); it is counted from the first cell of the editor's
  window and multiplied by Eclipse's cell. A float that reaches the window's last row or column
  sits on the editor's edge, since the editor's height is seldom a whole number of rows (unless
  it begins at the first row or column: it stays there, or the editor's text would show in the
  strip before it); one that would stick out is moved back in; one larger than the editor is
  cut off by the text widget.
  ui2's windows and the `:` line's list (`FloatWindow.fromBottom`) are counted from the bottom
  edge instead, as the status line and the command line under the text are: a message right
  above the status line stays right above it, with no strip of text between.
  Not mapped through the text: where Eclipse's rows differ from Neovim's (a code mining, another
  wrap point), a float anchored to a text position can sit a row off.
- **The editor's window** (`Grids.host`) is the one layout window on screen: each editor's is
  alone in its tab page, and Neovim hides the others (`win_hide`). Not found through the cursor:
  Neovim reports the cursor's grid only when it changes. Its place comes once, in the redraws
  right after `nvim_ui_attach`, before the session listens; `core/EarlyIncoming` keeps every
  notification of that time (the highlight definitions, the windows' places and sizes, their
  lines) and hands them on first, so a float the configuration opened meanwhile (lazy.nvim's
  installer) is drawn too.
- **On the editor's own screen**: a float's place is a cell of Neovim's screen, which is the
  editor's size (the viewport, section 9), so a float meant for the bottom lands at the editor's.
- **Always drawn** (`Grids.alwaysDrawn`): ui2's four windows (`Grids.ui2Windows`, the ids
  `LuaScripts.UI2` sends) and Neovim's popup menu, the one float without a window (win -1), in which
  the `:` line's Tab list and insert-mode completion show. Without them there is no command line to
  see, so they are drawn from the start, and with the cursor in them (the typed line, the
  pager after `g<`), which the focused-float rule above would leave out. They hang from the bottom of
  Neovim's screen, below the editor's window and its status line; the editor draws those rows too
  (`editor/StatusLineRow`, `WindowPane`), so its host counts them (`Grids.rowsBelow`, added to
  `FloatWindow.hostRows`), the line lies on the editor's last row, the command line's, and the
  popup menu hangs above it while a `:` line is open and stays by the text in insert mode. It is left out while Eclipse types an insert (`Grids.eclipseTypes`): Neovim's
  cursor is not where the user types then, so a list a config opens by itself would hang in the
  wrong place; a `Ctrl-N` is typed by Neovim, and drawn. In the command-line window it is always
  drawn, by the panel ("Its own floats go by the panel", above).
- **No focus; the mouse goes to Neovim** (`editor/FloatingWindows`, `editor/GridMouse`): the left
  and middle buttons and the wheel, both ways, on a float are `nvim_input_mouse` on its grid
  (`FloatWindow.mouseGrid`, -1 for `mouse = false`, the popup menu, and ui2's windows unless the
  cursor is already in one, as Neovim enters a window on a click on its grid even when it is not
  focusable; `NeovimSession.floatMouseAsync`). A plug-in's float with `mouse = false` is not there
  for the mouse (`FloatWindow.mouseFallsThrough`): the event goes to the highest window under it that
  takes one, else to the text (`NeovimMouse.fromFloat`, `NeovimWheel.notch`, and
  `NeovimWheel.sidewaysNotch` for the sideways wheel and Shift+wheel, as `util/WheelScroll.throughFloat` decides) or the page's grid,
  or nowhere over the open `q:` panel (above, "Under Neovim's floats"), and
  the press decides where, so its drag and release follow. All of it under the gate of a click in the text
  (`NeovimEditorController.neovimHandlesMouse`), not in an insert Eclipse types, and only while the
  editor has the keyboard; or the open `q:` window, then in every mode `'mouse'` enables, since its keys are all Neovim's. Ctrl+click and Cmd+click are left out, as in the text (`<C-LeftMouse>`
  toggles a multicursor in Neovim 0.13, `:help mcursor-mouse`). `'mouse'` is honored before the send, for floats, `q:` and pages in one place
  (`NeovimSession.gridMouse`, `util/MouseOption`): `nvim_get_mode` is answered even while Neovim
  waits for a key, and the option is a copy `LuaScripts.WINDOWS` reports at each change and looks
  at again at each mode change and at every `SafeState`, as Neovim is about to wait for a key:
  `OptionSet` does not fire for a `:noautocmd set mouse=`, nor for one inside another autocommand
  that is not `++nested` (a plug-in's config run on lazy.nvim's `VeryLazy`). `SafeState` does not
  fire while an operator is pending, during completion or in Terminal mode, where such a value
  stands until the next mode change. Not read at the click: Neovim holds an option read while it
  waits for a key (after `f` or `r`). Not dropped in `vim.on_key`: that runs after mappings, and dropping
  the first key of a mapping's right-hand side would run the rest as commands on the text. Unlike a click in the text it leaves nothing, so a picker stays; a click into
  a second float from a prompt's insert stays there (`entered_float`), and so does one on a float over
  `q:` from an insert in that window (`S.insert_float` names the float or the command-line window an
  insert began in): the insert goes on in the float, as in a terminal. Decided in Neovim, at the
  click: Eclipse's copy of the mode is behind when the click comes right after the `i`, and a float
  entered then and left again would take the insert into the document's window. Where Neovim enters an
  editor's or a page's window all the same (a clicked float that shows a file, a plug-in closing `q:` or its
  floats), one guard in Neovim ends an insert begun in `q:` or in a float over it and closes `q:` (`windows/floats.lua`: at
  `WinEnter`, and at `SafeState` for the ways in that fire none, such as `q:` closed while Neovim is in it;
  not at a prompt, since a line of Ex mode asks from the document's window),
  so that keys typed for it do not go on into a document. Over Ex mode (`1q:`) such a click ends Ex mode, by its
  own guard (`ex_mode/init.lua`, rule 3). A click after the window closed names
  a grid no window has, and Neovim drops it, as for the command-line window. While the cursor is
  in such a float every Ctrl letter is Neovim's (`util/KeyContextRule.toNeovim`); the contexts are
  applied again at each change of the floats (`showFloats`; a page editor: `floatKeys`). Among themselves in Neovim's
  drawing order: by `zindex`, then by `compindex`, the exact order Neovim draws them in. Windows
  of the same `zindex` need the second: Telescope (through plenary) draws each frame as a window
  of its own, at its content's `zindex`, opened after the content, and Neovim draws the content
  over it; ordered by the windows' numbers, the frames' blank insides hid the list, the prompt
  and the preview. Cleared in Eclipse mode and shown again in Neovim mode. `FloatingWindows.cursorCell` tells
  the input method where Neovim's cursor is in ui2's line ("Command line").
- **Placed again at each paint of the editor**, not only at a resize: `StyledText` moves its
  children along when the text scrolls, and a float that does not hang on text must stay put; a
  scroll repaints, as a font change does. Only a canvas that is
  somewhere else is moved, and the order is set only when it changed, so a paint causes
  no further paint.
- **A newly attached editor** asks the session for the floats as last reported
  (`NeovimSession.floatingWindows`): the report for its tab page may have come before it listened.

## Macros

Neovim records and plays macros natively; the plugin only has to make sure Neovim *receives everything as
keys* and to keep the editor in step with playback.

- **Recording state:** `STATE_SNAPSHOT` returns `reg_recording()`; `NeovimSession` fires a recording
  listener on change and the controller shows `rec @a` after the mode in the status bar (`ModeLabels.text`).
- **Insert while recording:** `isNeovimDrivenInsert()` is also set when `isRecording()`, so every key goes to
  Neovim and the recording is complete. (When *not* recording, Eclipse types and the text is re-typed at Esc
  for `.`; re-typed keys would also be recorded, but only exact keystrokes make a faithful macro.)
- **`:` commands:** `commandAsync` types `:<cmd><CR>` instead of calling `nvim_command`, which Neovim
  would neither record nor remember for `@:`.
- **Playback (`@x`):** `@` is a pending-character command (see "Pending commands"). The next key starts the
  playback: the buffer's line events are held back (`core/HeldPlaybacks`), and Neovim is asked at once for the
  whole buffer (`KeyInput.Playback.askForResult`), which it answers when it is idle. The answer is applied as
  one minimal edit. The held events are summed up into one range of lines (`core/HeldChanges`), for the case
  that Eclipse edited the document while the macro played: the whole text lacks that edit, the range goes in
  beside it.

  *A command for Eclipse gets the changes first* (`HeldPlaybacks.release`): `ddZZ` in a macro saves and closes
  before the macro is over, so before a write, a host command or an IDE action the session gives the document
  the events held so far, one by one and all of them, and goes on holding what comes next. Both are queued for
  the UI thread from the reader thread, in Neovim's order.

  *Only that answer ends the hold*: a line event handled before it is in the lines, one after it is not, and
  either is counted in lines that include all the changes before it. Released without the ones before it, an
  event lands on the wrong line of a document that lacks the macro's changes. So it makes no difference how a macro ends:
  - It stops to wait for a key (`ddf`): the key lets Neovim answer.
  - It ends in a mapping's first key (`dd<Space>`): `'timeoutlen'` ends the wait, and the editor has the
    change without a key.
  - It runs longer than keys wait for it (`KeyInput.MACRO_TIMEOUT`, 60 s): the changes stay held until it ends.
  - It pauses by itself (`:sleep`, a command that waits) and the user switches editors meanwhile: the switch
    reaches Neovim in the pause, and the rest of the macro runs in the other editor's window. Preventing it
    would mean holding every switch back until Neovim is idle, so the user guide says it instead.
  - The user switches editors meanwhile: the result goes to the document of the buffer the macro began in, as
    its line events would (`NeovimSession.deliverPlayback`). If Eclipse changed that document and Neovim
    lacks the change, the macro's is dropped there and Eclipse's text pushed: the macro may have played for
    seconds, and can be run again.
- **Arguments vs prompts:** outside insert mode every key goes to Neovim, which alone decides what it
  means: `:` `/` `?` open a command line or are the argument of the command before them (`f:`, `r/`,
  `d/foo`); `q` starts or stops a recording or is part of `gqq`; `Z` starts `ZZ` or is the argument of
  `fZ`. A command line is Neovim's, drawn by Neovim (ui2), and the recording
  state comes from Neovim (`reg_recording()` in the snapshot). `ZZ` and `ZQ` are Neovim mappings to
  the plug-in's `:x` (Neovim's write, then Eclipse's `:q`) and Eclipse's `:q!` (host commands), never
  Neovim's own, which would quit the embedded Neovim. Nothing on the UI thread guesses this from the keys typed so far (`KeyRouter` once did, with
  a `util/KeyGrammar`, because the `:` box of that time was its own and had to open before Neovim saw the key, and the
  guesses went wrong); see [design/KEY_ROUTING.md](design/KEY_ROUTING.md). Example: `qaihello<Esc>q`
  typed at full speed records the insert, because the `i` reaches Neovim before Eclipse can take
  over the typing, so Neovim types the insert and records it (next section).

## Handing typing over to Eclipse

Entering insert mode is followed by a full buffer sync from Neovim (`KeyInput`, decided by `util/ModeTransition`), which the editor applies
asynchronously on the UI thread. Text Eclipse typed before that sync landed would be overwritten by it. So
Eclipse types only once the sync has been applied: the sync's `BufferChange` carries an `afterApply` action,
run by `BufferSynchronizer` after applying it, which sets `NeovimSession.isEclipseTypingReady()`. Only a
sync read in this insert counts: `StateSync` counts each start and end of insert mode (and each pause at a
sync point), and a sync lets Eclipse type only if the count has not moved since it was read. Example: a sync
read in normal mode after a `:` command, applied only once `i` has been read, holds the text from before
the insert; had it let Eclipse type the next key, the insert's own sync, applied after that key, would have
taken it out again, in Eclipse and then, at Esc, in Neovim. Nor does Eclipse type while the editor still
finishes the insert before (`NeovimSession.setInsertEnding`): until the typed text is known to be in Neovim, the
caret follows no cursor report, and once Eclipse types it follows none either. Example: a mapping to `<Esc>A`.
Its two inserts follow each other at once, and let type too early, Eclipse put all the text where the caret was
before the `A`. A key that
arrives in insert mode before then makes the insert Neovim-driven for now (`driveInsertFromNeovim`):
Neovim types it, in order, and the keys after it, since mixing the two could let Neovim's update for
an earlier key overwrite a later one typed by Eclipse. Once Neovim has them all (no key queued for it),
the same handshake hands typing back to Eclipse (`KeyInput.handBackToEclipse`); it is called off when
the editor applies the sync if a key was queued meanwhile, and the next key tries again. `KeyRouter.route`
asks for the mode once per key: the report of an insert arrives on another thread, and a key that was a
Normal-mode key at one check and Eclipse's to type at the next would skip this rule. An insert from
blockwise visual, in replace mode (`R`, `gR`: a letter goes over the one there, and Backspace brings that
back, which only Neovim remembers), while recording, or begun in a plug-in's focused floating window (a picker's
prompt, whose buffer is no document) stays Neovim's to Esc, or until leaving the editor moves
Neovim out of the float. No insert runs with Neovim 0.13's multiple cursors (`:help multicursor`,
not supported): `setup.lua` clears them in `InsertEnter`, the one place every insert passes,
since Neovim repeats an insert at the other cursors only in its own buffer, live or at Esc (a
count, `R`), and Eclipse's text would then differ from it. Normal-mode commands at the cursors are
Neovim's own changes, which the editor follows as any other. The rest of an insert after a completion key (`Ctrl-N`, `Ctrl-P`,
`Ctrl-X ...`) that an Insert-mode mapping takes stays Neovim's too (`KeyInput.mappedInInsert`, asked with
`LuaScripts.INSERT_KEY_MAPPED` right before the key is sent): a completion plug-in may put its match
in after the key's answer (nvim-cmp about 150 ms later), and with Eclipse typing again by then its
cursor report was dropped and the next letters landed inside the word. Only those keys are asked
about, because Neovim maps none of them itself but does map other insert `Ctrl` keys (`Ctrl-W` to
`<C-G>u<C-W>`); a Lua spec fails if a release starts to map one. Where an insert begins is told by
Neovim's mode report itself (`eclipse_mode`'s second value), not by window events: the plug-in
switches windows quietly in places, and pickers start their insert after the key that opened them
was answered (Telescope with `nvim_feedkeys("A")`, others from a `vim.schedule` callback), so only
the report sees it (`KeyInput.onModeReport`, `FloatInsertIntegrationTest`). The report comes at each
`ModeChanged` and again at every `SafeState`, even with the mode unchanged: `ModeChanged` does not fire
for a mode changed inside another autocommand that is not `++nested`, and an `nvim_get_mode` answer can
catch such a passing mode, so the mode an answer brings stands only until Neovim next waits for a key
(but `SafeState` does not fire while an operator is pending, during completion or in Terminal mode;
`StateSync`, "A report beats an answer"; the listeners hear a repeat only when they last heard
another mode). A mode that only passes by in the middle of an insert is not reported: a plug-in's
`:normal! zz` from a timer goes from `i` to `n` with a `ModeChanged` and back with none, and Eclipse, told
of that `n`, gave the next letter to Neovim, which lacked the ones before it. An insert that really ends
fires `InsertLeavePre` first, a `:normal` does not (`core/lua/setup.lua` counts them). That event also
tells of the end (`eclipse_insert_ending`), before an `InsertLeave` handler can ask for a password, and where
Neovim fires no `ModeChanged` for it. Keys sent before Neovim even reports insert mode
simply reach Neovim in order and are inserted there. (People rarely type that fast; `EditorEndToEndTest`
does.)

**Eclipse's Paste is typing too**, though no key: until Eclipse types, it goes to Neovim, between the keys before
and after it. Example: `i`, `Ctrl+V` and `z` typed fast. Pasted into the document at once, the text was unknown to
Neovim, whose line had only the `z`; Esc wrote Eclipse's line over that one, and the `z` was lost. `editor/EarlyPaste`
hears `StyledText`'s `Verify` event, which every paste sends before it changes the text, and
`KeyInput.takesPaste` decides. The paste is queued among the keys (`KeyInput.pasteQueued`), and Neovim inserts it
(`nvim_paste`, so `.` repeats it; if a plug-in's own `vim.paste` fails, `nvim_put`: `LuaScripts.PASTE_IN_INSERT`). If a
plug-in has ended the insert by then, or Neovim itself ends before the text is in, the text goes back to Eclipse, which
pastes it at the caret. `core/PendingPastes` holds it until then: until the document gets a line of Neovim's with the text
in it, or Neovim answers. Until Neovim has inserted it the document lacks the text, as it lacks a
letter typed then, and so does a save in that moment. In every other case Eclipse pastes at once and pushes the change, as for any change of its own:
in Normal mode, also with a key still on its way (held back, it would come behind keys typed after it), in an insert
Neovim owns or completes in, and while an Esc or a `Ctrl` key hands over the typed text. Any other change Eclipse
makes in an insert it may not type in yet is pushed too, and makes the insert Neovim-driven for now, as a key does
(`NeovimEditorController.beforeEclipsesChange`).

When a plug-in ends the insert (`stopinsert`, a fed `<Esc>`), no Esc hands the typed text over, so Neovim asks for
it. `InsertLeavePre` is the first event of an insert's end; an autocommand on it sends the request
`eclipse_typed_text` (`core/lua/insert_end.lua`) and waits for the answer: the document's lines and the caret
(`core/TypedText`). Neovim writes them and only then goes on. So everything after it, the user's `InsertLeave` handlers,
the plug-in's next command, `u`, works on the text the user sees, as in a Neovim that typed it itself. The rules:

- **Before any handler.** The autocommand is made by `--cmd`, before `init.lua` is read
  (`NvimExecutable.FIRST_HOOKS`), since Neovim runs an event's autocommands in the order they were made.
- **Only for an insert Eclipse may have typed**: one in which Neovim has waited for a key. A macro's inserts never
  do, and ten thousand of them must not wait for ten thousand answers. Their end is a notification,
  `eclipse_insert_ending`.
- **`'modified'` is Eclipse's dirty flag**, sent with the text: the file can have been saved in the middle of the insert.
- **Never at the user's own Esc.** That Esc hands the text over itself, and Neovim's question is answered at once,
  without the UI thread (`NeovimEditorController.takeTypedText`).
- **One step on the UI thread.** The text is read, and Eclipse stops typing, in the same `syncExec`: a letter
  typed after it goes to Neovim, behind the end. Neovim waits for Eclipse here, never the other way round.
- **The cursor goes to Eclipse's caret, unless the plug-in moved it right before the end.**
  `core/lua/typed_caret.lua` keeps a mark where Eclipse's caret was last placed, and compares the cursor with it. A
  line put in above moves cursor and mark alike, which is no move. A selection made in the insert places it too.
- **A click right before the end counts if nothing was typed.** With text typed, the caret comes with it, and a move
  still on its way is out of date. With nothing typed no caret comes, so the click is what Eclipse has to say.
- **Text is never lost.** If Neovim cannot write the text, or did not ask (`'eventignore'`), the editor pushes it as
  it hears of the end, before the keys that follow (`BufferSynchronizer.pushTypedText`). That push waits for
  `SafeState`, so what a handler changed is in the document first; 2 s at most for a handler that waits for a key,
  and as long as any request (`Rpc.TIMEOUT_SEC`) while keys it fed are not all taken.

A prompt a plug-in opens in the middle of an insert (`input()` from a timer) ends no insert, but gets the keys:
`setup.lua` looks at such a mode again a moment later, when a `:normal!` is over and a prompt is not.

Known limit: code that moves the cursor before the insert has ended meets Neovim's text from before the insert. After
"AB", Enter, Neovim lacks the line break, so `nvim_win_set_cursor(0, { 3, 0 })` right before a `stopinsert` goes to
the line that is line 4 by then. (After the `stopinsert`, in a `vim.schedule`, line 3 is line 3.)

## Dot-repeat of text typed in insert mode

Eclipse types in insert mode, so Neovim's redo buffer would only hold the entry command (`A`) and `.` would
repeat an empty insert, and a count (`3A;`) would have nothing to copy. So Esc is a *sync point*, the
route a `Ctrl` key in the middle of the insert takes too (next section, and
docs/design/INSERT_CTRL_KEYS.md, section 2), with `<Esc>` as its key. At Esc `KeyRouter` asks the
controller for the sync point:

1. `InsertTracker` (an `IDocumentListener`) keeps the text of the lines the insert touches, from before its
   *first* change, and that change's offset. At that moment the text equals Neovim's buffer. It keeps only
   that window of whole lines, widened by each later change with lines no change touched, so a long
   document is never copied whole on the UI thread. Which changes start it is decided by
   `util/InsertReplay.tracksChange`: typing in insert mode only, not Neovim's own changes, replace mode or
   a Neovim-driven insert. And it starts only while Neovim has the text
   (`NeovimEditorController.isTrackableInsertChange`): not while the whole document is on its way
   (`DocumentPush.isUnderWay`), nor after an edit of Eclipse's that Neovim does not have yet
   (`BufferSynchronizer.neovimHasEclipsesEdits`). Text typed then goes with the changed lines (step 3);
   only `.` and a count do not know it. Example: Neovim mode switched off and on in an insert.
2. `util/InsertReplay.syncPoint` checks that the window's text now is its text before plus one plain
   insertion at that offset, and splits the inserted text into small chunks of raw text (any line break
   as Enter and then `0 Ctrl-D`, `InsertReplay.ENTER`, which deletes Neovim's own indent of the new
   line, so that a count's copies and `.` get the indent Eclipse typed, not Neovim's on top of it);
   the plan's lines are then moved down to the window's place in the document. If
   Eclipse's caret is inside the typed text's last line (after Eclipse closed a bracket), the plan also
   holds the text from the caret to the end, to move back over (`InsertReplay.backOver`).
3. `NeovimSession.leaveInsertModeAsync(sync, key)` first stops Eclipse's typing, on the UI thread
   (`StateSync.pauseEclipseTyping`): the mode is insert until Neovim reports Normal, and a key typed
   meanwhile (the `:` of a fast `<Esc>:w`) must go to Neovim behind the Esc, not into the document. From
   that moment, not only once the input thread starts, the editor ignores Neovim's cursor reports and
   top lines (`KeyInput.handOver`, `isLeavingInsertMode`): until then they are of Neovim's old text and
   view. Then, on the input thread, `KeyInput.leaveInsertMode` moves Neovim's cursor to the insertion
   point, types the text with `nvim_feedkeys(text, 'n')` (raw text, no mapping or abbreviation applied;
   each chunk followed by a cheap request, which Neovim only answers after consuming the keys), moves
   back over the text after the caret with `<C-g>U<Left>` (`LuaScripts.BACK_OVER`), pushes the lines
   changed since the insert began (`util/ChangedLines`, `BufferSynchronizer.pushChangedLinesToNeovim`,
   not the whole document) of Eclipse's document (authoritative: it may differ in auto-indent or bracket
   completion), and puts Neovim's cursor on the caret. The document is the one the text was typed in:
   the push is for the buffer `Esc` was pressed in (`NeovimSession.handingOver`), and the view sent below
   is of that editor, since another editor may be attached by the time a busy Neovim gets to it (no view is
   sent once that editor was left).
   Before the push Neovim must have taken the re-typed text, since text that comes after it is there
   twice (`KeyInput.awaitTextTaken`). The cursor move at the start runs `CursorMovedI` handlers, and an
   answer to a request does not say that they ended: one in `vim.wait()` or `:sleep` lets Neovim answer in
   its middle and takes the text only as it ends. So the push waits until Neovim is about to wait for a key
   (`SafeState`), as `Ctrl-C` does ([design/INSERT_CTRL_KEYS.md](design/INSERT_CTRL_KEYS.md)); in an idle
   Neovim that is about a millisecond. One that blocks Neovim (a loop, `system()`) lets it answer nothing. For
   both it is asked again, for 25 seconds. A handler that takes longer still doubles the text.
   Once Neovim has no fed text left (`state('m')` is empty) it waits two seconds at most, since a handler that
   asks for a key itself (`getchar()`) lets no `SafeState` come; whether text is left is asked every second.
   Keys that do nothing are fed behind the text (`core/lua/typed_keys.lua`): while a `vim.on_key` holds the last
   letter, some of them are still left, so the push waits for the letter too.
4. While re-typing and pushing, Neovim's own buffer events are suppressed (`suppressBufferEvents`) because
   the document already contains the text, also when its editor has let go of it meanwhile
   (`NeovimSession.isTypedText`). Then they are on again, and `<Esc>` is sent: Neovim does all
   of Esc itself, as in a terminal. A count's copies (`3ihi` gives `hihihi`, `2o` two lines with
   Neovim's own indent) reach the document as buffer events; Neovim's cursor goes one character left.
   Only then is the editor's view sent: it may drag the cursor into the view (only if the editor no
   longer showed its caret, D6), and before the Esc it would have dragged the insert's cursor, so the
   copies would have gone there. The editor takes
   Neovim's final cursor once the Esc is handled. `<Esc>` is sent even when a step before it failed,
   or Neovim would stay in insert mode with Eclipse's typing paused.
5. Each chunk goes through `core/lua/typed_keys.lua`, which types it only into an open insert. The text is
   whatever Eclipse typed (a paste from a web page, say), and in Normal mode it would be commands: a pasted
   `:!cmd` and a line break would run. The mode alone does not say it: it is still `i` right after a plug-in's
   `stopinsert`, and while Neovim waits for an answer in `InsertLeavePre`. So Neovim gets no letter in advance:
   it gets keys that do nothing, marks, one for each letter and as many to spare. As it reads a mark
   (`vim.on_key`), the next letter is put in front, only if an insert is open then, and else thrown away. So it
   is when Neovim is in another buffer than the editor's: in a prompt a plug-in has entered meanwhile
   (`'buftype'` "prompt"), a line break would hand the plug-in the line as the user's answer. All other keys are
   the user's or a plug-in's, and stay. A handler that takes keys for itself (`getchar()`, which `vim.on_key`
   does not hear) takes marks, not letters, and the spare ones make up for them. Keys that mean something only
   together, the `<C-g>U<Left>` of a move back, or Enter and its `0 Ctrl-D`, have one mark together, so that
   they are not cut in half when it takes one or two: a lone `<C-g>` would take the user's Esc. A plug-in that
   asks with `inputsave()` and `input()` or `confirm()` puts the waiting marks aside, and Neovim waits for a key
   with that text still to come; its marks still bring it then. A plug-in that gives the text back only after
   that (`inputrestore()` in a timer) does so too late to say whose insert is open, so it is thrown away. If a
   timer or autocommand of the user's config ended the insert meanwhile, the push still makes the text right,
   and `.` misses it. At a `Ctrl` key's sync point the mode is asked again before the key, which is not sent
   then.

An insert a plug-in ends (`stopinsert`) has no sync point: it is over before anything could be typed into it, and
Neovim has the text as written lines ("When a plug-in ends the insert", above). No API sets the redo buffer, but
every command run fills it. So `core/lua/dot_repeat.lua` runs the same command again with the text, `ciwAB<Esc>`,
in a hidden buffer of its own, with no autocommand running and the registers and the clipboard as before. Which
command it was, its mappings resolved, Neovim tells in its `CmdAtom` event (`:help CmdAtom`). Safe because:

- only commands on a list are run, those that begin an insert and do nothing else: never `c:call Pay()<CR>` or a
  mapping's function, which would then have run twice. A search is run (`c/word<CR>`, `cgn`), in the hidden buffer
  and without its pattern going into the history. The text it runs on is the one the command deleted, from its
  register, with the rest of the line and the next line behind it, so it finds the match again;
- the text is typed only where a trial without it was in Insert mode; elsewhere it would be commands;
- it is done only with Neovim at rest in Normal mode, and nothing changed since the insert: `.` then belongs to
  that change (a mapping's `<Esc>x`, or a plug-in's scheduled `normal! x`, seen from `b:changedtick`). A formatter
  that changes the buffer that soon therefore leaves `.` without the text too; one that answers later does not;
- it is given up as the next insert begins. Every command on the list begins one, so the text never goes to a later
  command's `.`.

A Visual change (`viwc`) is run like the others: Neovim repeats its keys (`:help visual-repeat`), where Vim repeats
the size of what was selected. A selection made with a search, `gv` or the mouse has no keys that could be repeated,
and Neovim falls back to the size; that would be the size of the hidden buffer's text, so these are not on the list.

Neovim gathers the keys of `cgn` only if somebody listened for `CmdAtom` as its `gn` began. So `dot_repeat.lua`
listens, with a function that does nothing, while a `c` waits for its motion, and otherwise only from an insert's end to
its `CmdAtom`. Not all the time, because of two bugs of Neovim 0.13.0 that any `CmdAtom`
autocommand brings out: a command that wipes the buffer it began in (`:q` in the command-line window) reads freed
memory and can crash Neovim, and files closed with `:bdelete` are missing from `:oldfiles`
([neovim#43437](https://github.com/neovim/neovim/issues/43437)). When the short listening can go:
[UPGRADING.md](UPGRADING.md#neovim).

One trace is left: after a command with `f`, `F`, `t` or `T` (`cfx`), a `CmdAtom` handler of the user's hears of the two
hidden runs as well. Neovim reports those although `normal!` ran them, and only after `:noautocmd` is over.

What is not on the list stays as it was, `.` repeats the command without the text: those selections, `"_cgn` with no
other match near (the deleted one is in no register), an operator's motion made by a plug-in (`c%` with matchit), a rare motion (`c<Space>`, `cvw`), a
count of 10,000 or more, `"+c` (the clipboard would see the hidden buffer's text), an insert whose first letters or a
`Ctrl` key went to Neovim, and an insert a plug-in began by itself (a scheduled `startinsert` has no `CmdAtom`).

The move back over the text after the caret is done with `<C-g>U<Left>` (`:help i_CTRL-G_U`)
specifically to match mini.pairs as closely as is reasonable: mini.pairs closes a bracket with the same
move, which stays inside the insert, so a count and `.` repeat it. Example: `3i`, `hi(` typed in Eclipse
(which adds the `)`), Esc: `hi(hi(hi()))`, the cursor on the last `(`, as with mini.pairs in a terminal
Neovim. It stops matching where the caret is on another line than the typed text's end (Java's `{`,
Enter, Eclipse's `}` on the line after): there is no move, and a count's copies go at the caret, where
mini.pairs leaves the insert (`<C-o>O`) and drops the count. Eclipse's arrow keys inside the typed text's
last line become the same move, since Neovim never sees Eclipse's arrow keys: a count and `.` repeat
it. Neovim's own `<Left>` would differ there: `.` repeats it with the insert (`:help ins-repeat`),
but it drops the count and splits the undo; a caret moved out
of the typed text on its own line (Home, End, a click) gets no move, and the copies go there. Details:
docs/design/INSERT_CTRL_KEYS.md, section 2, "The closing bracket".

Any edit that is not one plain insertion yields nothing to re-type: the push makes the document right,
and `.` and a count know no typed text (`3o` still opens two more empty lines, as Vim's `3o<Esc>`). The user's insert-mode
mappings and abbreviations stay: with `nvim_feedkeys`' `n` flag, a mapping such as `jk` to Esc cannot end
the re-typing early, nor an abbreviation change it, so they need not be cleared at startup (and the
text need not go through `nvim_input` in key notation, `<` as `<lt>`).

### Sync points: a `Ctrl` key in the middle of the insert

A `Ctrl` letter ticked for insert mode (`Ctrl-W`, `Ctrl-U`, ...) does the same hand-over without
leaving insert mode (docs/design/INSERT_CTRL_KEYS.md, section 2). It arrives through the letter's key
binding (`SendKeyHandler`, then `KeyRouter.routeBound`) or, where Eclipse has no binding for it,
through `KeyInterceptor` (`KeyRouter.route` and the insert filter).

1. On the UI thread, `InsertTracker.consumeSyncPoint` builds `util/InsertReplay.SyncPoint`: the text
   typed since the insert began (or since the last sync point) and the caret. Eclipse stops typing at
   once (`StateSync.pauseEclipseTyping`), so a key that follows goes to Neovim, after this one.
2. On the input thread, `KeyInput.syncInsertThenInput` re-types the text into Neovim's open insert
   (no `<Esc>`), pushes the document, puts Neovim's cursor at the caret and sends the editor's view,
   with buffer events suppressed and cursor reports dropped (`isLeavingInsertMode`) meanwhile.
3. Then the key: Neovim's own `<C-w>` deletes the word, and its change reaches the document as a buffer
   event. While Neovim is still in insert mode, a full sync follows, after which Eclipse types again:
   the handshake of an insert's start. `InsertTracker` starts over, so at Esc only the text typed since
   is re-typed, and `.` repeats the whole insert.
4. A key after which Neovim waits for another (`Ctrl-R`, `Ctrl-V`, `Ctrl-K`) leaves Neovim answering
   no request: Neovim drives the insert, as after a block-visual `I`, until it has that key and is
   in plain insert mode again. Then the handshake of step 3 hands typing back to Eclipse
   (`KeyInput.handBackToEclipse`), unless a key was still on its way to Neovim: it would arrive
   while Eclipse types. So the hand-back waits for the last queued key. A key that leaves the
   insert while Neovim waits (a mapping to `<Esc>d`, mode `no`) has ended the insert: nothing is
   marked Neovim-driven then, or the next insert would start as Neovim's.

`Ctrl-X` `Ctrl-O` is not a sync point: it runs Eclipse's Content Assist (`KeyRouter.Completion`,
run by the controller), and Eclipse goes on typing the insert. `Ctrl-C` ends the insert by the
route `Esc` takes (the typed text handed over, then the key), with Neovim's own `<C-c>` as the
key: it ends the insert as Neovim's `Ctrl-C` does in a terminal (as `Esc` does, with a count's
copies and `InsertLeave`; Vim's drops both), and a user's `<C-c>` mapping applies. The `<C-c>` waits for the user's autocommands the
hand-over started, and the callbacks they queued (a request, then in a plain insert an
`eclipse_safe_state` notice at the next `SafeState`), so that it does not interrupt one of them
(docs/design/INSERT_CTRL_KEYS.md, section 6). `Ctrl-N`, `Ctrl-P` and `Ctrl-X` with another
letter are sync points that start Neovim's completion (the next section).

### Completion: Neovim completes and draws its popup menu

In insert mode `Ctrl-N`, `Ctrl-P` and the `Ctrl-X` modes are Neovim's own completion
(`:help ins-completion`), always (`NeovimSession.completesInNeovim`), with Neovim's popup menu drawn
at the word.

**The keys.** `KeyRouter` sends the key as a sync point (`NeovimSession.completeInNeovimAsync`), so
Neovim has the text Eclipse typed, and from that key on Neovim types the insert
(`KeyInput.completionQueued`). Why Neovim must type: the next key steers the completion (`Ctrl-N`
for the next match, `Ctrl-Y` to accept, `Ctrl-E` to cancel) or ends it, and only Neovim can tell
which. It is the hand-back of step 4 above with another condition: `KeyInput.mayHandBack` waits
until Neovim's mode is no longer a completing one (`ic`, `ix`; `VimModes.isCompleting`), instead of
until Neovim stops waiting. Example: `al`, `Ctrl-N` (`alpha`, mode `ic`), `Ctrl-N` (`alphabet`),
`(`: Neovim inserts the bracket, its mode is `i`, and the usual handshake lets Eclipse type the
next key. The cost: Eclipse's typing helpers do not see that one character.

- **The mode, not the list, says that Neovim completes.** With one match or none, and with a
  `'completeopt'` without `menu`, Neovim shows no list but still completes until the next key. So
  the hand-back reads the mode after each key (`nvim_get_mode`), on the input thread.
- **Every `Ctrl` letter is Neovim's meanwhile** (`KeyContextRule.toNeovim`): a user may have
  cleared `Ctrl-Y` and `Ctrl-E` for insert mode, and Eclipse would then run Redo and Quick Switch
  Editor. The state is
  counted from the moment the key is routed on the UI thread (`KeyInput.takesEveryCtrlLetter`), since the
  key contexts must be right before the next key is pressed, which can be before Neovim has the first.
  It holds in an insert Neovim owns too (below), read from Neovim's mode at each key: a mapped
  `Ctrl-N` that opens Neovim's own list, or `Ctrl-N` while recording, gives mode `ic`, and
  `Ctrl-Y` must accept there as well. A plug-in's own menu leaves the mode `i`: the page decides.
- **`Ctrl-X` stays in Java** until its second key (`KeyRouter.ctrlXPending`): `Ctrl-O` is Content
  Assist; another letter is sent together with it, as `<C-x><C-l>`. Sent at once, Neovim would be
  in its `Ctrl-X` mode, and Content Assist would have to wait for a hand-back.
- **An insert Neovim owns** (recording a macro, a block-visual `I`, the rest of one after a
  completion key a mapping took) is left alone: the list is
  drawn, but the plug-in sends no key of its own, which would land in the macro. `Ctrl-O`'s one
  command (mode `niI`, also from a mapping that runs `<C-o>`) does not end such an insert
  (`KeyInput.insertGoesOn`): Neovim is back in it once the command ends. Only `niI` itself: a
  command that passes through another mode (`<C-o>dw` gives `no`, `<C-o>:` gives `c`) ends it as
  before, since Neovim reports no sign there that an insert waits to go on. Recording, a block
  `I` and a float take it up again on the way back to insert mode (`ModeTransition`); the rest of
  an insert after a mapped completion key goes back to Eclipse.
- **A change Eclipse makes by itself meanwhile** (a paste with the mouse, an accepted content-assist
  proposal) is pushed to Neovim as outside insert mode (`BufferSynchronizer.pushLocalChanges`, whose
  gate includes `isCompleting`, and `isNeovimDrivenInsert` for any insert Neovim types: recording a
  macro, after a completion key a mapping took). It is not typing, so no `Esc` would hand it over, and the text
  Neovim sends at the completion's end would take it away again. The push also ends the
  completion: Neovim's completion remembers the line as it was, and the next `Ctrl-N` or `Ctrl-E`
  would put that line back without the change.
- **A click into the text, or the editor losing the focus,** ends the completion with the text kept
  (`KeyInput.endCompletion`: `CTRL-X CTRL-Z`, sent only after the mode was read on the input
  thread, since in Normal mode `Ctrl-X` subtracts from a number).

**The list is Neovim's popup menu.** The UI is attached without `ext_popupmenu`
(`NeovimConnection.TERMINAL_UI`), so Neovim draws the list itself, into a grid of its own: a float
with no window (win -1), placed by Neovim at the word, in the colorscheme's `Pmenu` groups, with
its scrollbar, `'pumheight'` and `'completeopt'` as in a terminal (`'pumblend'` not: the editor
draws no window see-through). The editor draws it
as Neovim's other floats ("Neovim's windows drawn from their grids", "Always drawn"), so its place
is Neovim's cell, mapped as any float's: where Eclipse's rows differ from Neovim's (a code mining,
another wrap point) it can sit a row off. It is drawn only in an insert Neovim types
(`Grids.eclipseTypes`): a list opened behind an insert Eclipse types (a config that completes as
text arrives, at the plug-in's own re-typing) would hang where the user is not typing.

The window Neovim opens beside the list for a match's documentation (`'completeopt'` `popup`) is a
float with a window, drawn as plug-ins' floats are.

`vim.g.neovim4eclipse_completion_menu`, which once turned the plug-in's own list off for Eclipse's
Word Completion, was removed in 0.3.0 (README, "Settings", Removed). The paths it chose are still
there, unreachable (`NeovimSession.completesInNeovim` is always true): `KeyRouter`'s Word
Completion branch and the `complete.n`/`complete.p` contexts of `plugin.xml`.

**Three `Ctrl-X` completions are refused in Neovim itself** (`LuaScripts.CTRL_X_GUARD`):
`Ctrl-X Ctrl-V` and its other name `Ctrl-X Ctrl-Q` complete the text before the cursor as a Vim
command line, and that expands `` `...` `` by running it in the shell; the text is the file's.
`Ctrl-X Ctrl-O` calls `'omnifunc'`, which for some file types evaluates the buffer. A `vim.on_key`
function drops the key (also when it comes with Shift or another modifier) when `complete_info()`
says `Ctrl-X` was just pressed, and feeds `Ctrl-Z` in its place, which ends the `Ctrl-X` and
changes no text. Not in the command-line window of `:` commands, whose lines are the user's own
commands and where Neovim maps `Tab` to `Ctrl-X Ctrl-V`. It is the one place every key passes,
typed, sent by the plug-in, mapped or run from a register, so no route to Neovim needs a check of
its own (`KeyRouter` keeps the key from starting a completion only to spare the round trip).

**No file's modeline applies** (`LuaScripts.NO_MODELINES` turns `'modeline'` off at start, for
every buffer). A modeline may set global options, and some change what a completion does: with
`` ` `` and the space added to `'isfname'`, `Ctrl-X Ctrl-F` takes a line's `` `...` `` for a file
name, and completing a file name runs that in the shell. Off as an option, not per read: Neovim
reads file text on many routes (the plug-in's own reads, an archive's listing, a help page), and
the option is where all of them end.

**Neovim's readers of URLs and archives never load** (`util/NvimExecutable.READERS_OFF`, set by
the `--cmd` Neovim is started with, before any config): netrw, the `http://` reader, `zip.lua`,
`tar.vim` and the directory browser `dir.lua` each check an "already loaded" variable in their
first lines, and so does `zipPlugin.vim`, the zip reader before `zip.lua`, an optional package
since Neovim 0.13 (`:packadd old-zip`) that a config may load. With them, `gf` on a URL in a file's text made a network request to the host the file
names, and the fetched text got filetype plug-ins; their buffers are no files, so no Eclipse editor
could show them anyway.
A `file://` link, which netrw used to read, is turned into its path instead and that path edited
(`project_files.lua`, a `BufReadCmd` for `file://*` in any case, and `file_url_path`), so it takes every check
a typed path does (a typed `:e` of one, which Eclipse runs, reads it the same way in
`host_commands`' `expand`). The link's own buffer is unloaded and unlisted, not wiped, since a
quickfix list may hold its number. A link naming a host is a UNC path on Windows, as `gf` on
`\\server\share\x` is, and refused elsewhere, where `//server/x` would be a local path; the check
is on the decoded path (`file:////server`, `%2F`), so decoding cannot make one up.

**A buffer named `term://...` starts no program** (`LuaScripts.NO_TERMINAL_URLS`): Neovim's
defaults read such a name by running it in a terminal, so `gf` on `term://./build.sh` in a file's
text would run the repository's script. It is no plug-in with an "already loaded" variable; the
autocommand itself is removed at start. `:terminal` does not use it (and a typed one never reaches
Neovim: see the next paragraph).

**`:terminal` opens Eclipse's Terminal** (`util/EclipseTerminal`, `editor/EclipseTerminals`). A
terminal buffer has no Eclipse editor, so its program ran out of sight. A typed `:terminal` is a
host command (`HostCommand.Kind.TERMINAL`): Neovim's command line hands it to Eclipse before it
runs, so nothing starts in Neovim. Eclipse runs the Terminal's *Open local terminal* command by its
id, which opens a shell in the active editor's file's folder; no bundle of the Terminal is needed,
which matters because it was renamed in 2025-09 (`org.eclipse.tm.terminal.*` before,
`org.eclipse.terminal.*` after; 2025-09 has both, and the new id is tried first). A command after
`:terminal` is not run (the command opens a shell only), and a message says so. A terminal started
where the `:` line is not read (`<Cmd>`, `:execute`, Lua, a plug-in) has already started when
Neovim's `TermOpen` fires: `LuaScripts.TERMINALS` names it in a message and leaves it running, so
no program is stopped part way. One in a plug-in's floating window that is shown (fzf-lua's list,
fzf in a terminal float) gets no message, since the editor draws it (within `util/Grids`' limits,
which only the session knows: past them such a float is not drawn and gets none either; one
Neovim is in is closed with `close_undrawn`'s message): the windows module's own test
for such a float (`focused_float`), on the window showing the buffer as the terminal opens, and
not `hide`. A hidden float, or `nvim_buf_call`'s autocommand window, gets the message. Decided as
the terminal opens: one a plug-in later moves out of its float, or hides, gets no message then.

**`Ctrl-X Ctrl-O` is Eclipse's content assist wherever Eclipse gets the insert back.** In an
insert Eclipse types, `KeyRouter` keeps the `Ctrl-X` until the next key and runs content assist for
`Ctrl-O`. While Neovim completes it does the same (`KeyRouter.whileCompleting`): the completion is
ended with its text kept (`NeovimSession.endCompletionThenAsync`), Eclipse types again, and only
then content assist opens, since a proposal accepted while Neovim still typed would be an edit its
completion does not know of. In an insert Neovim types to its end (a recorded one) the keys go to
Neovim, where the guard drops the `Ctrl-O`: a proposal would be missing from the recording.

## Blockwise visual

- **Geometry:** Neovim's. In blockwise mode `STATE_SNAPSHOT` adds `getregionpos(getpos('v'), getpos('.'),
  { type = mode(), eol = true })` (Neovim 0.10): for each line, the first and last byte the block covers,
  with tabs, wide characters, combining marks and `$` worked out the way Neovim's own `d`, `y`, `I` act
  on them. `util/BlockSelection` only turns those bytes into the line's characters (a character partly
  inside is included whole; a line too short to reach the block is left out). Example: `Ctrl-V`, `j`,
  `l` from the start of `abc` and `def` arrives as `{1, 1, 2, 2, 1, 2}` (line, first, last byte).
  5000 lines take about 3 ms in Neovim. Neovim's answer replaces cell arithmetic in Java from the two
  corners, `curswant` and `'tabstop'`, which would have to redo Neovim's rules for tabs, wide characters and `$`.
- **Display:** SWT's block selection is pixel based, so the native selection is cleared and the rectangle
  is painted as an overlay by `editor/BlockOverlay` (visible lines only).
- **Tab width:** `NeovimEditorController` sets Neovim's `tabstop` to the editor's tab width on attach, so
  the rectangle Neovim measures is the one the editor shows.
- **Keys:** the workbench dispatches key bindings *before* widget key listeners, so `Ctrl-V` etc. would never
  reach `KeyInterceptor`. A context (`io.github.jm6cnddxbwftaks.neovim4eclipse.context.normal`) is activated
  workbench-wide while Neovim owns the editor's keys **and** its text widget (or `:` box) has focus, and
  deactivated in Eclipse mode and on focus loss (`util/KeyContextRule`). Below it is one context per letter
  (`...context.ctrl.a` ... `...ctrl.z`), each holding that letter's binding to `SendKeyHandler`; `VimKeyContexts`
  activates only the letters the *Ctrl Keys* preference page sends to Neovim in the current mode: its
  Insert choices in insert and replace mode, its Normal choices otherwise, switching only the
  difference at a mode change, in one batch. `KeyInterceptor` also leaves
  Ctrl letters given to Eclipse alone, for keys Eclipse has no binding for. Bindings use
  Eclipse's platform-neutral modifiers per platform (`M1` = Ctrl on Windows/Linux, `M4` = Control on macOS).
  `KeyContextDiagnostics` logs which command the workbench resolves for Ctrl-V, a moment after the
  contexts turn on; `util/CtrlVResolution` warns only when Ctrl-V should reach Neovim and does not
  (not when the editor lost focus before the check ran, nor where Ctrl-V goes to Eclipse by choice).
  **One parameterless command per key** (`...commands.ctrl.v`, `...ctrl.r`, ...; see `util/VimCtrlKeys`):
  a single command with a `key` parameter was tried first, but the parameter arrived as `null` on Linux.
  `PluginXmlConsistencyTest` checks that every letter has a context, a command, a handler and win32/gtk/cocoa
  bindings.
- **`I` / `A` / `c` from block mode:** Vim repeats the typed text on all lines at Esc, but only if Neovim saw
  the typing. `NeovimSession.isNeovimDrivenInsert()` is set when insert is entered from block visual;
  `KeyInterceptor` then forwards every key to Neovim, and a full re-sync follows the Esc.

## Pending commands (do not break this)

After `f F t T r`, the first `g` of `gg`, `z`, `m`, `'`, `Ctrl-W` and similar, Neovim is **blocked** waiting
for one more character. While blocked it answers only `nvim_get_mode` and `nvim_input`; every other API
call is deferred. The session therefore reads the mode first and returns immediately if `isBlocking()`.
Calling any other API (cursor, buffer, Lua) at that point would wait for a reply that can only come after
the next key, which is queued behind the same call, so each such command would cost the full RPC timeout.

Per-key cost is `nvim_input` + `nvim_get_mode` + one Lua snapshot (`LuaScripts.STATE_SNAPSHOT`) for
mode/cursor/visual selection. Keys slower than 250 ms are logged as warnings with their duration.
The mode published is the snapshot's own (`nvim_get_mode()` inside it), not the one `nvim_get_mode`
returned before: Neovim answers the snapshot only after the keys sent before it, so it cannot be
older than they are. (Publishing the earlier one after `:w` showed `-- COMMAND --` in normal mode.)

## Text synchronization details

- `core` publishes `BufferChange(firstLine, lastLine, newLines)`: lines `[first, last)` are replaced.
  `lastLine == -1` means "whole buffer".
- `util/LineRangeEdit` turns that into one `(offset, length, text)` replacement for an Eclipse
  document. It handles pure insertion (`first == last`), deletion, joins, and EOF edge cases, and is
  covered by randomized tests against a line-list model. A line that stays keeps its own line ending (until
  Neovim puts a carriage return into the text, `sync/OwnLineBreaks`), and no
  edit begins or ends between the two characters of a CRLF: a JFace document miscounts its lines after half
  a line break, so the next line events land on the wrong line (`MixedLineBreaksTest`).
- `util/TextDiff` makes full re-syncs a minimal local edit rather than `IDocument.set()`, so
  annotations, folding and the caret survive.
- **Undo steps:** the changes of one Neovim command are one step in Eclipse's undo history
  (`sync/UndoSteps`): the first opens a compound change, and it is closed when the session says Neovim has
  handled the key (`BufferPort.addInputHandledListener`, fired after every piece of input-thread work, once
  Neovim's change notifications for it have been applied). So one Ctrl+Z undoes `J` (two line changes).
  Eclipse closes steps itself only on keystrokes in the widget, which Neovim's keys never reach; a step
  left open after Ctrl+Z kept a stale modification stamp, and the next Ctrl+Z back to the saved text left
  the editor marked as changed.
- **Final newline:** `text = join(lines) + (final newline ? delimiter : "")`. The flag is decided at the
  document's first push to Neovim and remembered per document (`sync/FinalNewlines`), like Vim's `'eol'`,
  so a file keeps (or lacks) its final newline exactly as it had it. It cannot be read from the text at
  each edit: after `o` on the last line of `"a"`, the text `"a\n"` is `["a", ""]` without a final
  newline, not `["a"]` with one (class comment on `util/LineTextUtil`). Later pushes send it that way too.
  An empty text decides nothing: after Ctrl+A and Delete the flag stays, so the lines `u` brings back end with
  the final newline again. The same after `ggdG`. An insert into the empty text begins with it: the
  full sync at the insert's start makes the document `"\n"`, one empty line in Neovim, and whatever is entered (a
  key, Paste, a bracket Eclipse closes) goes before that line break. If the document is still at that state when the
  insert ends (its modification stamp), nothing was entered, and the line break is undone
  (`BufferSynchronizer.insertEnded`): the file is empty and unchanged again after `i` and `Esc`, as in Vim. It stays
  if the file was saved meanwhile, and if the editor was left before the insert ended: the file is marked as
  changed then, and Ctrl+Z empties it. Outside an insert the empty text stays empty (`x`, `~`). Text that Eclipse pastes into it in normal mode decides anew, by whether it ends with a line
  break; if Neovim's `u` empties the text again, the flag is as before. An undo of an Eclipse edit that took the final
  newline brings it back. Eclipse's Ctrl+Z
  goes back to an earlier state of the document (its modification stamp), one that had it. Neovim's `u` brings only
  lines, so the lines the text had before that edit are kept, and the same lines again end as they did; a `Ctrl-R`
  after it keeps the final newline, as in Vim. Not where only the last line break was deleted: the lines are the
  same with it and without it, so `x` and `u` leave it deleted, and Ctrl+Z alone brings it back.
  With a final newline, Eclipse shows one line more than Neovim has, an empty one after it
  (`FinalNewlines.neovimLineCount`). A caret Eclipse puts there (a click below the text, `Ctrl+End`)
  becomes Neovim's cursor at the end of its last line (`editor/DocumentPositions.offsetToCursor`, used
  wherever an Eclipse position becomes Neovim's cursor), since Neovim refuses a cursor on a line it
  does not have; and text typed there is re-typed at Esc as Enter and the text after that line's end,
  less a line break the text ends with, which takes the final newline's place
  (`InsertReplay.Plan.typedOnANewLineAfter`, `InsertTracker`). `offsetToCursor` is the only offset-to-position conversion the editor can call.
  Behind them, `NeovimSession.setCursor` has a safety net for a position computed some other way:
  when Neovim refuses a line past its last one, the cursor goes to the end of the last line (only a
  refusal costs the extra calls).
- **Line breaks inside a Neovim line:** Neovim keeps a carriage return inside a line (`Ctrl-V Ctrl-M`,
  `:s/x/\=nr2char(13)/`, a put of a register holding one); Eclipse's document takes it as a line
  break. So `"\ra"` is one line in Neovim and two in Eclipse, and every line below it would be
  numbered differently on each side: Neovim's next `dd` would delete the wrong line in Eclipse. The
  change is applied as Eclipse splits it (the `\r` stays in the document until Neovim's next whole text
  makes it the file's own line break, `sync/OwnLineBreaks`), and Neovim then splits its line the same way (`LuaScripts.SPLIT_LINE_BREAKS`), so both count
  the same lines. Neovim does it, not a push of Eclipse's lines, because Neovim knows its cursor: it
  goes onto the part it was in, where the caret is. The split is queued behind the keys already sent;
  it is one step in Neovim between two keys, so it needs no pause in an insert. Until it runs,
  `sync/SplitLines` turns Neovim's line numbers into the document's, so each earlier key's line event
  still lands on the right lines. Example: `qa i Ctrl-V Ctrl-M b Esc q`, where Neovim types the whole
  insert. A handshake that lets Eclipse type (an insert's start, a hand-back after `Ctrl-R`) waits for
  the split, so Eclipse types at the right caret. The split's own line event changes no character of
  the document (the `\r` stays, not the delimiter), and the line delimiter for Neovim's new lines is
  the file's own, whatever the `\r` makes of a line (`sync/LineDelimiters`). A `\r` at the very end of a
  Neovim line, before a `\n`, splits nothing: Eclipse reads the two as that line's `\r\n`. Neovim's line
  keeps it until the next push, and that is no drift to report (`sync/TextRepairs.asEclipseReads`). A NUL
  byte is no such case: Neovim stores it as `\n` inside a line, but its API sends it to an RPC client as `\0`, an ordinary
  character in Eclipse, and turns a pushed `\0` back into a NUL.
- **A push's echo is dropped:** Neovim sends every change as line events, Eclipse's own pushes too.
  The document has those lines already, and an echo applied again is not always harmless: one that
  removes lines removes them twice (Eclipse's Delete Line in an insert, then Esc, deleted the next
  line too). So every push brackets its change with two `eclipse_echo` notifications
  (`LuaScripts.SET_LINES_MARKED` for the attached buffer, `SET_DOCUMENT_LINES` for the others), and
  the session drops the line events between them.
- **Neovim's changes around a push:** a plug-in may change the buffer just before a whole push writes
  it, or just after. Both arrive while the push is on its way, and need the opposite treatment
  (`BufferSynchronizer.awaitedWrite`):
  - *Before the write:* dropped. Its line numbers are from before Eclipse's change, and the write puts
    Eclipse's lines in its place, so both sides are equal. The plug-in's edit is lost, on both; a
    difference the push then finds is no drift, and is not reported.
  - *After the write:* applied. It was made to the lines the document has. Example: a formatter that
    runs on `TextChanged` answers Eclipse's undo, or the text of a file just opened. Dropped, as it
    was once, it left Neovim's text different from Eclipse's until the next push took it out.

  Either way Eclipse may have edited the document again by then, and Neovim, which gets that edit with
  the next push, still counts lines without it. Example: two undos in a row, the second one bringing
  back a line above the one the plug-in edits; or `dd` typed just before Eclipse's change, whose line
  event arrives after it. Applied by its own numbers, `dd` on the second line would delete the line
  above it. So `util/UnpushedEdits` records which lines Eclipse's unpushed edits left alone, at the
  start and at the end, and how many lines they added: a change above them keeps its numbers, one
  below them is moved by that many lines, and one that reaches into the lines Eclipse edited, from
  the first such line to the last, is dropped, since the push that follows writes Eclipse's. Neovim's
  whole text, which the session sends after many keys (`x`, `p`, `r`, a macro, as an insert begins),
  is not applied either while the record holds an edit: applied, it took Eclipse's edit out of the
  document before the push had read it. The key's own line events have brought its change by then.
  A macro's line events are held back until it ends (`HeldPlaybacks`), so its whole text
  brings them along as one change of the lines from the first to the last it touched
  (`BufferChange.asLines`), which is moved or dropped by the same rule. Dropped, when Eclipse edited one
  of those lines, the macro is lost on both sides and can be run again. The record is cleared where a
  push reads the document, and put back if that push fails (`UnpushedEdits.take`, `putBack`). A push
  that was given up may still reach Neovim later, so if it added or removed lines, Neovim's numbers
  below them could be the old ones or the new ones: a change there is dropped, and queues the push
  again. Example: a line put on top, a push that was given up, and `dd` on the third line: applied by
  either number it could delete the line above or below that one. The cursor lines Neovim reports
  meanwhile are moved the same way (`CaretSync.findNeovimLinesWith`); on a line without a place the
  caret stays, and a push is asked for. The push places Neovim's cursor at the caret. What Eclipse
  types in insert mode is recorded too, though it reaches Neovim only at `Esc`. Not recorded:
  the copies a linked rename makes of a change of Neovim's, which move no lines (its next keys are on
  the name too).

  One mark tells which: Neovim's answer to the write. Neovim sends its answers and its line events on
  one channel in the order they happen, and `RpcChannel` handles them one at a time, so what it runs
  at the answer (`RpcChannel.request(Runnable, ...)`, `BufferPort.setBufferLines`' `written`) runs
  after every change from before the write and before every later one. A `thenRun` on the answer's
  future would not do: it is added after the request is sent, when the answer and more may have come.
  While Neovim's cursor is still to be placed after a push, such a change leaves the caret on its text
  (`CaretSync.beforeNeovimChange`): the caret is what says where the cursor belongs. If the change
  came between the caret's reading and the cursor's placing, the cursor is placed again, at most three
  times in all (`DocumentPush.CURSOR_PLACINGS`): a line put above the caret would otherwise leave
  Neovim's cursor on the line above, and `dd` would delete that one.

  *Before the document's text is in the buffer at all*, nothing Neovim changes there is applied
  (`DocumentBuffer.isLoaded`). Example: a plug-in wiped the buffer, and Neovim mode was switched off and
  on: Neovim makes an empty one, and another plug-in puts its header for new files there before the text
  comes.

  Two pushes at `Esc` and at a sync point are different. One of only a part (`setBufferRegion`, in a
  document of more than 20,000 lines) drops nothing, since it does not write the lines around it. And
  around every push there, from the re-typing of the insert to the cursor's placing, the session drops
  all line events (`StateSync.setSuppressBufferEvents`), so a plug-in's answer in that moment is
  missing in Eclipse: at a `Ctrl` key's sync point until the full sync that follows, at `Esc` until the
  next push, which takes it out of Neovim and reports the difference.
- **Repairs are reported:** a push of a document of up to 20,000 lines compares Neovim's whole
  buffer with it and writes every difference (`ChangedLines.COMPARE_WHOLE_UP_TO_LINES`), so a drift
  between the two copies, whatever caused it, lasts only until the next `Esc` or Eclipse change. A
  drift still matters meanwhile: a Neovim command runs on its own copy, and `yy` then `p` can paste a
  line Eclipse never showed. So a push that finds a line no recorded change explains (one of the
  lines `util/ChangedLines` counts as unchanged since the buffer last equaled the document) reports
  it (`sync/TextRepairs`): the document's first repair as a WARNING in the Error Log, with no text
  of the file and not its name (`util/RepairReport`: which way, where, when, what kind of file, the
  versions), and the editor's status bar tells the user once per Neovim session to check the last
  change; later repairs of the same document at `FINE`. Example: Eclipse typed in line 1, Neovim's
  line 3 differs: a repair; only line 1 differs: an ordinary push.

  A drift is resolved either way, whichever comes first. A push writes Eclipse's lines into Neovim:
  at `Esc` and at a sync point, after Eclipse's own changes, after each save, and when an editor
  comes back to a document that did not change meanwhile (the last two up to
  `ChangedLines.CHECK_WHOLE_UP_TO_LINES`, 100,000 lines); these are checked and reported. A read of
  Neovim's whole buffer writes Neovim's lines into the document: at the start of an insert and after
  a `:` command (`StateSync.syncBuffer`). It is not checked: the read is also how some of Neovim's
  own changes arrive (a macro's replay, a script's `:edit!`), so a line it brings that no change
  explains is no drift there. Not checked either: the push at attach to a changed document, which
  carries what changed while Neovim was not followed. The UI
  tests fail on a repair, and also compare every open document with its buffer when a test ends
  (CONTRIBUTING.md, "Test helpers and fakes").
- **Paste, counts and `.`** are ordinary keys sent to Neovim; there is no Java-side emulation. Linewise
  paste arrives as a pure line insertion, which `LineRangeEdit` handles.
- **Columns:** Neovim cursor/visual columns are UTF-8 byte offsets. `editor/DocumentPositions` converts
  them with `util/Utf8Columns` in both directions.
- **Indentation:** buffers have no filetype, so `util/Indentation` decides the indent options per
  document (tabs or spaces and width detected from its lines, `cindent` for brace languages by file
  extension) and `NeovimSession.setIndentation` applies them at attach, together with `'tabstop'`.
- **Folding:** the widget of an editor with folding (the Java editor folds imports) leaves collapsed
  lines out, so a `StyledText` offset is not a document offset. `editor/WidgetOffsets` converts every
  caret and selection offset (`ITextViewerExtension5`).
- **Folds are mirrored** ([design/FOLDING.md](design/FOLDING.md)). `editor/FoldMirror` sends the
  viewer's projection annotations to Neovim as manual folds (`util/FoldRegions` decides which and in
  what order; `LuaScripts.FOLDS` makes them, with an extmark per fold to name it), after the
  document push, and again after every annotation change that did not come from Neovim. After each
  key the state snapshot lists the outermost closed folds, which the mirror collapses and expands in
  Eclipse (with a no-echo flag), before the caret moves (a fold changed with no key, by a plug-in's
  timer, is read the same way after the redraw that shows it: the fold module's decoration
  provider sends `eclipse_folds_changed`, and the session reads the snapshot): the session reports folds before the cursor,
  and both go through one UI queue. A cursor inside a closed fold puts the caret on the fold's
  caption line without unfolding (`StyledTextCaret` asks `FoldMirror.captionOffset`), and a visual
  selection's later end there to the start of the line after the fold (`FoldMirror.afterFoldOffset`),
  so Eclipse's selection covers the fold's lines as Neovim's does; an offset hidden by anything else
  is unfolded as before. Editors that cannot fold get an empty list with `folding` false, which
  sets `'nofoldenable'`; one that folds but has no fold yet gets an empty list with `folding` true. `vim.g.neovim4eclipse_folds = 0`, read once at start
  (`FoldsPort.foldsEnabled`), turns all of it off.

**Folding: the workarounds, and why.** Each of these looks odd on its own; each fixed a bug found by
hand or by an experiment ([design/FOLDING.md](design/FOLDING.md)). Keep them unless the
reason is gone.

| Workaround | Where | Why (and the test that holds it) |
|------------|-------|----------------------------------|
| Folds are created open, outer first, then the collapsed ones closed inner first, each on a *handle line* | `LuaScripts.FOLDS` (`set`, `handle_line`) | `:fold` makes a closed fold, and a range over a closed fold grows to cover it; `:foldclose` closes the innermost open fold on each line of its range (X3, X11, X13). `folds_spec.lua` |
| Regions that cross another's border are dropped | `util/FoldRegions.forNeovim` | Neovim widens such a fold to contain the other (X14), hiding lines Eclipse shows. `FoldRegionsTest` |
| Old folds are deleted with `:noautocmd normal! zE` | `LuaScripts.FOLDS` (`delete_all_folds`) | A plain `:normal` in insert mode passes through normal mode and fires `ModeChanged`, for the user's autocommands too; the plug-in once took insert mode as ended on it, and typed text went missing. `foldmethod=expr` and back does not work in insert mode (expression folds are not recomputed there). `folds_spec.lua` |
| `zf` `zF` `zd` `zD` `zE` are caught twice in mirrored buffers: by mappings of the two keys, and by a key watcher (`vim.on_key`) that drops the key when it is typed while Neovim's own pending command is `z` and sends the command as the mapping does | `LuaScripts.FOLDS` (`folds/keys.lua`: `fold_key` decides for both routes; `map_hand_keys`, `pending`, `hand_command`) | Mappings of the two keys time out after `'timeoutlen'` (1000 ms by default, or the user's); a slowly typed `zE` was Neovim's and deleted every fold. `z` alone is not mapped, so the user's `z` mappings and a menu of `z` keys (which-key) work. `NeovimFoldsIntegrationTest` (`aSlowZEGoesToEclipseToo`, `aFoldKeyAfterNeovimsOwnPendingZ...`), `fold_keys_spec.lua` |
| `'showcmd'` is kept on (turned on again when turned off) | `LuaScripts.FOLDS` (`OptionSet`), `LuaScripts.SETUP` | The key watcher reads Neovim's pending command through it; without it a slow `zE` would get through. `fold_keys_spec.lua` |
| `:fold` is caught through a hook in `HOST_COMMANDS` | `LuaScripts.HOST_COMMANDS` (`translate`, its function form) | A built-in command cannot be mapped. Neovim runs the hook's function instead, which sends the range to Eclipse. `fold_keys_spec.lua` |
| Fold commands only name lines; Eclipse adds or removes a `HandFold`, and only that class is ever deleted | `editor/FoldMirror.handCommand`, `util/HandFolds` | A fold Neovim made would be gone at Eclipse's next list, and deleting one of the editor's folds would be undone by its next reconcile. `HandFoldsTest`, `FoldMirrorTest`, `FoldingEndToEndTest.zfMakesAFoldInBothAndZdDeletesItButNotTheEditorsOwn` |
| A resend during `zn` keeps Neovim's own states | `LuaScripts.FOLDS` (`states_kept`) | Eclipse shows every fold open during `zn`, so its states would make `zi` restore nothing. `folds_spec.lua` |
| Every send keeps Neovim's state for the folds Eclipse has not changed since a report showed them the same on both sides, read by the fold's index in the list before | `editor/FoldMirror` (`agreed`), `LuaScripts.FOLDS` (`set`, `states_kept`), `util/FoldRegions.agreedAfter`, `FoldRegions.Kept` | A `zc` typed as Eclipse reconciles: its report names the list before and is dropped, and the reconcile's list, with Eclipse's state, opened the fold again. By index, since a reconcile may end a fold on another line than Neovim's mark. `FoldMirrorTest`, `folds_spec.lua`, `NeovimFoldsIntegrationTest`, `FoldingEndToEndTest.aZcTypedAsEclipseReconcilesStaysClosed` |
| A fold's mark names the fold that starts on its first line; whether it is closed, and where it ends, is asked of Neovim | `LuaScripts.FOLDS` (`closed_marks`, used by `closed`, `reopen` and `states_kept`) | The mark's end does not follow every edit: `dd` on a fold's last line shrinks the fold while the mark keeps that line's old place, and a check of both ends took the fold as open, so its `zc` closed it in Neovim only. The end still tells apart folds that start on one line (nearest end). `folds_spec.lua`, `FoldingEndToEndTest.zcOnAFoldWhoseLastLineWasDeletedCollapsesItInEclipse` |
| The folds go again, with Eclipse's states, after every push of Eclipse's lines that changes the buffer | `core/NeovimSession` (`setAttachedLines` fires `FoldsPort.addLinesPushedListener` on `"changed"`, `splitLineBreaks` and the reloads after a plug-in's `:edit!` or `:bunload` too), `editor/NeovimEditorController` (`onLinesPushed`), `editor/FoldMirror` (`afterPush`) | `nvim_buf_set_lines` moves Neovim's folds and marks its own way at a fold's edge (a replaced last line shrinks the fold, a replaced first line moves the mark), and the editor may send no new folds after the edit. Eclipse's states, since Neovim's would be read through the moved marks; a report is dropped while that send is held (insert mode). `FoldMirrorTest.aSendAfterAPush*`, `NeovimFoldsIntegrationTest.aPushThatChangesTheBufferIsHeardAndAnEqualOneIsNot`, `NeovimFoldsIntegrationTest.aReloadAfterAnUnloadIsHeardForTheEditorsBufferOnly`, `FoldingEndToEndTest.aFoldWhoseFirstOrLastLineEclipseReplacedStaysTheSameInNeovim`, `JavaEditorEndToEndTest.aMethodWhoseClosingLineEclipseReplacedKeepsItsFoldInNeovim`, `FoldingEndToEndTest.aPluginsEditBangKeepsTheFoldsInNeovim` (with `folds/mirror.lua`'s `BufUnload` hook, which drops the list number a reload leaves behind) |
| A report leaves alone a fold Eclipse changed since Neovim last heard it | `editor/FoldMirror` (`told`) | A ruler click's send waits for the UI turn; a key's report queued ahead of it named the fold as before and expanded it again. `FoldMirrorTest.aReportDoesNotUndoACollapseNeovimHasNotHeardYet` |
| Fold sends wait while Eclipse types in insert mode | `editor/FoldMirror` (`hold`, `resume`) | Neovim lacks the typed lines until `Esc`; folds sent then landed on the wrong lines. `JavaEditorEndToEndTest.aMethodTypedInInsertModeStaysAndBecomesAFold` |
| Neovim's cursor reports are dropped while Eclipse types | `editor/CaretSync.onNeovimCursor` | The caret sent to Neovim came back clamped to Neovim's old line (`CursorMovedI`). `CaretSyncTest`, `JavaEditorEndToEndTest.enterAfterABrace...` |
| Neovim's fold changes are applied as from Neovim | `NeovimEditorController.onFolds` (`CaretSync.runAsFromNeovim`) | Collapsing makes the widget move its caret below the fold; that move reached Neovim as the user's. `JavaEditorEndToEndTest.zcInTheBodyOfAMethodWithJavadocAndZoReopensIt` |
| The session reports folds before the cursor | `core/StateSync.publishState` | Both go through one UI queue: the folds must be applied before the caret lands. `StateSyncTest` |
| A caret offset still hidden after unfolding rebuilds Eclipse's hidden ranges | `editor/WidgetOffsets.toWidgetRevealing` (`ProjectionViewer.reinitializeProjection`) | JFace keeps text inserted where a hidden range starts hidden, even when the fold moves past it: `O` above a folded header comment whose `/*` line is hidden left the new line hidden and the caret on the caption. `WidgetOffsetsTest`, `JavaEditorEndToEndTest.oAboveAFoldedHeaderCommentTypesOnTheNewLine` |
| A collapse Eclipse ignored is tried again through its paint gate, then undone in Neovim for that fold alone | `editor/FoldMirror.applyNeovimState` (`collapseThroughThePaintGate`, `stillExpanded`), `editor/FoldPaintGate`, `LuaScripts.REOPEN_FOLDS` (`reopen`) | The Generic Editor collapses a fold only once its ruler has painted it over more than one line (Eclipse bug 85874's workaround, against folds of one line; LSP4E's language-server folds too), and the ruler paints only the folds on the screen: `zM` left the folds below it open, and a `zc` typed as Eclipse made a fold was refused now and then. `FoldPaintGate` paints each refused fold of two or more lines once on an image, which opens the gate; a fold still refused fired its change event inside the apply, taken as Neovim's own, so Neovim is told to open it, that fold alone (a resend of every fold would also reset the folds hidden in a closed one, design/FOLDING.md, 3.2). `FoldPaintGateTest`, `FoldMirrorTest.aFoldBehindAPaintGateCollapsesWithoutAReopen`, `FoldMirrorTest.aCollapseEclipseIgnoresIsReopenedInNeovimAlone`, `folds_spec.lua`, `FoldingEndToEndTest.zMInTheGenericEditorCollapsesEveryFold` |
| Not worked around: a `//` line typed above a folded `//` header | (Eclipse) | JDT's reconcile grows the collapsed header fold over the new comment line, hiding the line being typed; plain Eclipse does the same. |
| Not worked around: the caret is sometimes not drawn after a fold change | (Eclipse) | SWT's own behavior, also without the plug-in; noted in docs/USER_GUIDE.md, "Folding". |

## Where logic lives (and how it is tested)

| Concern | Class | Tests |
|---------|-------|-------|
| SWT event to Neovim key | `util/KeyMapping` | `KeyMappingTest` |
| An emoji's two key presses as one key | `util/CharacterHalves`, in `core/KeyRouter` (the editor), `editor/NeovimWindowPanel` (`q:`) and `editor/WindowPane` (pages) | `CharacterHalvesTest`, `KeyRouterTest` |
| Which key goes to Neovim or Eclipse | `core/KeyRouter` (SWT glue: `editor/KeyInterceptor`) | `KeyRouterTest` |
| The mouse in normal and visual mode | `editor/NeovimMouse` (which events, the character under the pointer), `core/MouseInput`, `util/LatestValue` (drags merged), `KeyInput.mouse`, `LuaScripts.MOUSE` (Neovim's screen cell) | `tests/swt` `NeovimMouseTest`, `MouseInputTest`, `LatestValueTest`, `KeyInputTest`, `NeovimSessionIntegrationTest` (real Neovim: click off its screen, word, line, drag, Shift+click, `'mouse'` off), UI `MouseEndToEndTest`, `EditorEndToEndTest` |
| Mode strings | `util/VimModes` | `VimModesTest` |
| Folding: which regions, the state diff | `util/FoldRegions`, `LuaScripts.FOLDS` / `SET_FOLDS` / `REOPEN_FOLDS`, the snapshot's fold element (`StateSnapshot.closedFolds`), `core/FoldsPort` | `FoldRegionsTest`, `folds_spec.lua`, `StateSnapshotTest`, `StateSyncTest`, `NeovimFoldsIntegrationTest` |
| Folding: Eclipse's annotations, the caption line | `editor/FoldMirror`, `editor/FoldPaintGate`, `StyledTextCaret.setFoldPlaces`, `NeovimEditorController.sendFolds` | `tests/swt` `FoldMirrorTest`, `FoldPaintGateTest`, UI `FoldingEndToEndTest` (test editor `TestFoldingEditor`), `JavaEditorEndToEndTest` (`-PuiHeavyJava`) |
| `:terminal` | `util/HostCommand` (`TERMINAL`), `util/EclipseTerminal` (which command id, the messages), `editor/EclipseTerminals` (runs it), `LuaScripts.TERMINALS` (a terminal started another way) | `EclipseTerminalTest`, `HostCommandRunnerTest`, `terminal_spec.lua`, UI `TerminalEndToEndTest` (no Terminal), manual card `tm-open` |
| Host `:` commands (`:w`, `:qa`, `:e`, `:tabn`, ...) | `LuaScripts.HOST_COMMANDS` (Neovim parses and hands over), `util/HostCommand` (which commands, by full name), `util/HostCommandRunner` (which IDE calls, through its `Ide` interface), `editor/HostCommands` (Eclipse's save, close, open, tabs), `editor/NewFiles` (`:e` of a new file, and the write that creates it) | `HostCommandTest`, `HostCommandRunnerTest` (fake `Ide`), `host_commands_spec.lua`, `command_routes_spec.lua` (every command through every route: typed, mapping, macro, `@:`, `:normal`, `<Cmd>`, `:execute`, Lua), `NeovimSessionIntegrationTest` (typed, mapping, macro, `@:`, arguments), `WrittenMessageTest`, UI `HostCommandsTest` (one real path per operation), `NewFileEndToEndTest` |
| Indent style per document | `util/Indentation` | `IndentationTest`, `NeovimSessionIntegrationTest`, `EditorEndToEndTest` |
| Tab arithmetic, `:e` / `:wq` file names | `util/TabNavigation`, `LuaScripts.HOST_COMMANDS` (Neovim expands the name), `util/EditPath` (fallback) | `TabNavigationTest`, `host_commands_spec.lua`, `EditPathTest` |
| The command-line window (`q:`) drawn from its grid, and where it lies | `util/GridEvent`, `util/Grids`, `util/GridSnapshot`, `util/CommandWindowView`, `editor/GridCanvas`, `editor/TextColumns`, `editor/NeovimWindowPanel`, `editor/GridInputMethod`, `editor/ComposingBox` (an input method in it) | `GridInputMethodTest`, `GridEventTest`, `GridsTest`, `FloatPlacementTest` (a completion's list by the panel), `GridSnapshotTest` (what is drawn as one word), `NotificationBridgeTest`, `NeovimSessionIntegrationTest` (real Neovim: drawn, Enter runs the line, closed in insert mode runs nothing), `tests/swt` `GridCanvasTest` (pixels: colors, cursor, text wider than its cell, a word's letters in their columns), `NeovimWindowPanelTest` (keys, focus, its bottom on the command line's top for each `'cmdheight'`, floats shown over it leave it the keyboard, a completion's list on its cells), `OverlayOverPageTest` (over a page: where it ends, floats over it), UI `CommandWindowEndToEndTest` (also a wrapped `:` line and a window opened before `q:` lie over it, a completion's list under the line typed) |
| Floating windows, drawn over the text (the focused one with Neovim's cursor, the editor's caret hidden) | `util/GridEvent` (`WinPos`), `util/Grids` (`floatsIfChanged`, `host`, `dimsOnly`), `util/FloatWindow`, `util/FloatPlacement`, `core/EarlyIncoming` (what Neovim drew before the session listened), `editor/FloatingWindows`, `editor/GridCanvas`, `editor/CursorStyleController` (`setHidden`) | `GridEventTest`, `GridsTest`, `FloatPlacementTest` (the text's margins too), `NeovimSessionIntegrationTest` (real Neovim: reported, moves with its text, gone when closed), `tests/swt` `FloatingWindowsTest` (place, inside the text's margins, from Neovim's leftcol where the editor stopped short of it, order, over the `q:` panel and a click through a window stopping on it, no focus, the cursor's shape, dispose) and `CursorStyleControllerTest` (the caret hidden and back), UI `PickersEndToEndTest` (Telescope, pinned: drawn, the letters in its prompt, Enter, leaving; `find_files` with the system's lister and `live_grep` with the `rg` on `PATH`: Enter and `Ctrl-V` open the file), UI `SnacksPickerEndToEndTest` and `SnacksPickerIntegrationTest` (snacks.nvim, pinned: its `lines` picker with its defaults, the letters, Enter, leaving, Eclipse mode; `files` with `rg`), UI `FzfLuaEndToEndTest` (fzf-lua, pinned, with the fzf on `PATH`: a terminal float drawn, the letters to fzf, Enter, `Ctrl-V`, leaving) and `FzfLuaIntegrationTest` (the same without a workbench: the letters, Enter, Eclipse mode), `FloatInsertIntegrationTest` (Telescope's keys routed) and `NeovimWindowsIntegrationTest` (lazy.nvim's window, its backdrop left out, its installer drawn as Neovim starts), `EarlyIncomingTest`, UI `FloatingWindowsEndToEndTest` (a prompt drawn with the cursor, the caret hidden, the wheel, the sideways wheel through a float without the mouse, a box under the caret scrolled sideways, also where the editor stopped short of Neovim's leftcol), `PickersEndToEndTest` also clicks on the results (synthetic, and a real click through the system: `RealInput`) and Ctrl letters in the prompt, UI `RealMouseEndToEndTest` (real clicks in the text: the caret lands, the editor keeps the keyboard, Ctrl+click stays Eclipse's, Cmd+click on macOS; there only with the Accessibility permission), gallery picture `float` |
| Neovim's completion (`Ctrl-N`, `Ctrl-P`, `Ctrl-X` modes): the keys, the hand-back, the list | `core/KeyRouter` (`completeInNeovim`, `afterCtrlX`, `whileCompleting`), `LuaScripts.CTRL_X_GUARD` and `NO_MODELINES` (`ctrl_x_guard_spec.lua`), `core/KeyInput` (`isCompleting`, `takesEveryCtrlLetter`, `insertGoesOn`, `mappedInInsert`, `syncInsertThenComplete`, `endCompletion`), `LuaScripts.INSERT_KEY_MAPPED`, `util/VimModes.isCompleting`, `util/KeyContextRule.toNeovim`; the list is Neovim's popup menu, drawn as a float (`util/Grids.alwaysDrawn`, `eclipseTypes`) | `KeyRouterTest`, `KeyInputTest`, `KeyContextRuleTest`, `VimModesTest`, `GridsTest`, `NotificationBridgeTest`, `NeovimCompletionIntegrationTest`, `CompletionPluginsIntegrationTest` and UI `CompletionPluginsEndToEndTest` (blink.cmp and nvim-cmp, pinned: a mapped `Ctrl-N` leaves the insert to Neovim, the menu drawn and narrowed, `Ctrl-E`, `Ctrl-Y`, the caret, the next insert Eclipse's) |
| A plug-in that works on text: an operator waiting for a motion and a character, a prompt, `.` through a plug-in's mapping, a sync point's key that a mapping waits after | `core/KeyInput` (`inputKey`, `syncInsertThenInput`: Neovim answers no request while it waits), `core/KeyRouter` | `SurroundIntegrationTest` (vim-surround and vim-repeat, pinned: `ysiw"` and `.`, `cs` and `.`, `ds`, Visual `S`, a tag typed at its prompt, `yss`, `Ctrl-G s` in an insert Eclipse types) and UI `SurroundEndToEndTest` (`ysiw"` and `.`, `cs`, the tag, `Ctrl-G s` with the caret and the hand-back after it; it restarts Neovim after each test); `MiniIntegrationTest` and UI `MiniEndToEndTest` (mini.nvim, pinned: mini.pairs closes and deletes pairs in a recorded insert and is never asked in one Eclipse types; mini.ai's own `cia`, `diq`, `daf` over two lines, which Neovim lacks) |
| A plug-in that waits for the buffer of its own split to end: vim-fugitive's commit message, which git commits once the buffer is deleted | `LuaScripts.WINDOWS` (`windows/net.lua`, `take_file_window`: the split on a file handed to Eclipse keeps its buffer, `'bufhidden'` hide), `LuaScripts.CREATE_DOCUMENT_BUFFER` (the new editor reuses the buffer by its name), `LuaScripts.CLOSE_DOCUMENT_BUFFER` (its `BufDelete`, from the unlisting, as the editor closes) | `windows_spec.lua` (a file window handed over keeps its buffer, no `BufDelete`, whatever its `'bufhidden'`; a document's `'bufhidden'` left as it was), `document_buffer_spec.lua` (closing a document fires `BufDelete` once), UI `FugitiveEndToEndTest` (vim-fugitive, pinned, on a repository the test makes: `:Gwrite` saves through Eclipse and stages, `:Gread`, `:Git commit -m`, `:Git commit`'s message editor commits after `:wq` and not after `:q!`, `:Git blame` and `:Git log` open as editors; it restarts Neovim after each test) |
| A plug-in that jumps to a file it loaded itself: harpoon's list of files | `LuaScripts.SETUP` (`setup.lua`: no `BufEnter` report from Neovim's autocommand window, where `bufload()` runs), `editor/EditorAttachManager` (`followNeovimIntoFile`: the file entered opens its editor) | `setup_spec.lua` (no report from `bufload()` or a `BufEnter` inside `nvim_buf_call()`, one for the jump), UI `HarpoonEndToEndTest` (harpoon and plenary, pinned: `add()` keeps the path from the project's root (on Windows the whole path, as plenary gives it), a jump opens the file's editor at its kept line or brings an open one to the front, the menu drawn with Enter, `q` and a line deleted and written, a `:vsplit` jump; its list file deleted before and after each test, which restarts Neovim) |
| A file manager's float that changes files on disk: a renamed line moves the file once written | `LuaScripts.WINDOWS` (`entered_float`: Neovim stays in the float), the `BufEnter` follow-up (`editor/EditorAttachManager`'s `followNeovimIntoFile` with `editor/ProjectFileEditors`: a file entered opens its editor; any other buffer in the editor's window is undone, `returnToAttachedBufferAsync`) | `OilIntegrationTest` (oil.nvim, pinned: its float with the keyboard, `cf.` renames a line, `:w` reaches oil, its confirmation takes `y`, the file moved with its text, no program started) and UI `OilEndToEndTest` (Enter opens the file's editor; an editor on the file moved ends on the new name; one with unsaved changes keeps them under the old name, and the new name's editor shows them unsaved too; Eclipse's *File Not Accessible*, *Save As* and replace dialogs save them there again, after a move or a delete; a saved file deleted loses its editor, Eclipse asking nothing; it restarts Neovim after each test) |
| A file tree in its own float mode: Enter on a file opens its editor, the float goes | the same as a file manager's float: `LuaScripts.WINDOWS` (`entered_float`), `editor/EditorAttachManager`'s `followNeovimIntoFile`; its default split holds no file and is closed (`windows/net.lua`) | UI `FileTreesEndToEndTest` (nvim-tree, and neo-tree with nui and plenary, pinned, git off: the float drawn with the keyboard, Enter opens the file's editor and no window shows the tree, `q` closes it, no program started, also by the time its editors closed; `:NvimTreeOpen` and `:Neotree dir=.` typed on the `:` line open it on the project's folder; it restarts Neovim after each test), `windows_spec.lua` (a split a plug-in opens on what is no file is closed) |
| Neovim's command line, prompts, pager and messages drawn by ui2: turning it on, the windows' ids, `'cmdheight'`, `:messages` to its page | `LuaScripts.UI2`, `core/NotificationBridge` (`eclipse_ui2_windows`, `eclipse_cmdline`, `eclipse_messages`), `util/Grids` (`ui2Windows`, `alwaysDrawn`, `rowsBelow`), `NeovimSession.echoAsync` | `ui2_spec.lua`, `GridsTest`, `NotificationBridgeTest`, `NeovimUi2IntegrationTest` (a real UI attached: the typed line, the pager), `NeovimSessionIntegrationTest` (typing, history, Tab, prompts, search preview, `q:`, `:lcd`) |
| Eclipse's Paste, Copy, Cut and Select All while a line is open; an input method on the line | `editor/CommandLineEditHandlers`, `editor/LineInputMethod`, `editor/ComposingBox`, `editor/ComposingText`, `editor/CompositionLeftover`, `editor/CompositionUnderline`, `util/LineComposition`, `editor/FloatingWindows.cursorCell` | `LineCompositionTest`, `tests/swt` `LineInputMethodTest` (synthetic `ImeComposition` events); a real input method: `InputMethodEndToEndTest`, and on macOS docs/MANUAL_CHECKS.md, `ime-keys` |
| Eclipse's Paste among keys typed fast, before Eclipse types | `editor/EarlyPaste`, `KeyInput.takesPaste` and `pasteQueued`, `core/PendingPastes` (given back or in Neovim, once), `LuaScripts.PASTE_IN_INSERT` | `KeyInputTest`, `PendingPastesTest`, `paste_spec.lua`, `tests/swt` `EarlyPasteTest`, UI `EditorEndToEndTest` (with the computer's clipboard too) |
| File paths compared by one rule | `LuaScripts.PATHS` (module `neovim4eclipse.paths`), `util/FilePaths`, `NewFiles.workspaceFileAt` (the one workspace lookup) | `paths_spec.lua` and `FilePathsTest` (both run `tests/unit/src/test/resources/path-cases.tsv` on the Linux, macOS and Windows rules), `EditPathTest`, `t.same_file` in every spec, UI `FilePathsEndToEndTest` (`:e` and `:wq!` through a link; `:e` by the real path into a folder linked through a link), `ProjectFilesEndToEndTest` (a linked folder made and removed while running) |
| `gd`/`K`/`gr*`/`gO`/`gt`/`gT` handed to Eclipse | `core/IdeKeys` (the one table: keys, actions, how each command is found), `core/IdeAction`, `LuaScripts.IDE_KEYS` (the mappings, from the table), `IdeKeys.pick` (the one loop, over the port `IdeKeys.Editor`; `dryRun` for tests), `editor/IdeActions` (`EclipseEditor`, the port's Eclipse side), `editor/HyperlinkProbe` (links for `gd` and `grt`) | `IdeKeysTest`, `setup_spec.lua`, `NeovimSessionIntegrationTest`, `EditorEndToEndTest`, `IdeKeysEndToEndTest`, `JavaEditorEndToEndTest` (heavyJava: Java's commands, `gri`, `grt`) |
| `Ctrl-O`/`Ctrl-I` past Neovim's jumps: Back past the plug-in's own switches, Forward that retraces | `util/HistorySteps` (decisions), `util/LocalFiles` (which places count as gone), `editor/NavigationHistorySteps` (Eclipse glue), the trail of `Ctrl-O` steps in `LuaScripts.SETUP` | `HistoryStepsTest`, `LocalFilesTest`, `setup_spec.lua`, `EditorEndToEndTest` |
| Eclipse's problems as Neovim diagnostics (`]d`, `[d`) | `util/DiagnosticPositions` (offsets to lines and byte columns), `util/Diagnostic` (severity, Lua arguments), `sync/DiagnosticsSync` (annotation model to session, through `core/DiagnosticsPort`), `editor/ProblemAnnotations` (which annotations are problems), `LuaScripts.SET_DIAGNOSTICS` and `SETUP` (namespace, `on_jump` echo), `LuaScripts.PROBLEMS` (the opt-out `vim.g.neovim4eclipse_problems`, and the message `]d` gives then) | `DiagnosticPositionsTest`, `DiagnosticTest`, `tests/text` `DiagnosticsSyncTest` (real `AnnotationModel`: debounce, unchanged lists, close), `diagnostics_spec.lua` (real Neovim: `]d` with a count, Ctrl-O, the echo, the opt-out), `NeovimProblemsIntegrationTest` (the opt-out read at start), UI `DiagnosticsEndToEndTest` (a problem marker, `]d`, its message) |
| The workspace's problems and tasks in the quickfix list (`:Eproblems`, `:Etasks`, `:copen`) | `util/QuickfixEntries` (severity filter, task tags, order, Lua arguments), `editor/QuickfixLists` (markers and open editors, the job, the listener, the views), `core/QuickfixPort`, `LuaScripts.QUICKFIX`, `SET_QUICKFIX`, `QUICKFIX_CURRENT`, the `WinNew` net of `LuaScripts.WINDOWS` | `QuickfixEntriesTest`, `NotificationBridgeTest`, `NeovimQuickfixIntegrationTest` (held while Neovim waits for a key), `quickfix_spec.lua` (the commands, reuse, `'u'`, the column fix-up, `:copen`), UI `QuickfixEndToEndTest` (jumps, a closed file's column, updates, `:copen`, `:Etasks`) |
| Attach push: buffer switch, indent options, push, listening, cursor; failures; Neovim's cursor reports ignored until its cursor is placed | `sync/DocumentPush` (session through `DocumentPush.Neovim`, document through `DocumentPush.Mirror` = `BufferSynchronizer`, caret through `DocumentPush.Caret` = `CaretSync`) | `tests/text` `DocumentPushTest` (fakes: order, each failure path), `CaretSyncTest`, UI `RestartNeovimEndToEndTest` (no scroll) |
| A document that is not attached and its buffer in step (`:bufdo`, refactorings) | `sync/UnattachedDocumentSync` (session seen through `core/DocumentBufferPort`) | `tests/text` `UnattachedDocumentSyncTest` (fake port: both directions, coalescing, attach and detach, a change that no longer fits), `BackgroundRaceTest` (both sides at once, random orders), `NeovimBufferIntegrationTest` (routing, echo), UI `EditorEndToEndTest` (`:bufdo` over three files) |
| Document and buffer in step | `sync/BufferSynchronizer` (session seen through `core/BufferPort`, UI thread through `core/UiExecutor`) | `tests/text` `BufferSynchronizerTest` (fake port, real `Document`: edit bursts, edits during a push, linked-mode mirrors, echoes, close mid-event) |
| Visual `v`/`V` selection: corner order, inclusive end, caret end | `util/VisualSelectionGeometry` (applied by `editor/VisualSelectionView` through `EditorCaret` and `BlockHighlight`) | `VisualSelectionGeometryTest`, `tests/text` `VisualSelectionViewTest` (`FakeCaret`, fake highlight) |
| Blockwise overlay painting | `editor/BlockOverlay` (the editor's `BlockHighlight`) | `tests/swt` `BlockOverlayTest` (paints into an image) |
| Caret and Neovim cursor in step | `editor/CaretSync` (caret seen through `editor/EditorCaret`, on the widget `StyledTextCaret`, which also sends the widget's selection event so the status bar position and Mark Occurrences follow) | `tests/text` `CaretSyncTest` (in-memory `FakeCaret`), `tests/swt` `StyledTextCaretTest` |
| Test text with caret and selection markers | `tests/text` helper `VimText` (`"al\|pha"`, `«selected»`, `VimText.SAMPLE`) | `VimTextTest`; used by `CaretSyncTest`, `DocumentPositionsTest` |
| Line/range/diff conversion | `util/LineTextUtil`, `LineRangeEdit`, `TextDiff` | matching `*Test` classes |
| RPC notification parsing | `core/NotificationBridge` | `NotificationBridgeTest` |
| Process and RPC stack | `core/NeovimConnection` | `NeovimSessionIntegrationTest` (needs nvim) |
| Command line that starts Neovim, with `vim.g.neovim4eclipse` for the user's config | `util/NvimExecutable` | `NvimExecutableTest`, `NeovimSessionIntegrationTest` |
| Which Neovim runs: the dedicated one if its files match the pinned tree hash, or one named program | `util/NvimExecutable`, `util/PluginNeovim.verified`, `util/InstallTree` | `NvimExecutableTest`, `PluginNeovimTest`, `InstallTreeTest`; CI's `releng/UpdateNeovimDownloads.java install` |
| Per-key state snapshot | `core/StateSnapshot` | `StateSnapshotTest` |
| A block's lines as document characters | `util/BlockSelection` | `BlockSelectionTest`, `NeovimSessionIntegrationTest` (needs nvim) |
| Key-input pipeline: pending keys, re-typing at Esc and sync points, macro playback, host `:` on Enter | `core/KeyInput` (Neovim seen through `KeyInput.Neovim`; state through `StateSync`) | `KeyInputTest` (scripted fake Neovim: request order, suppressed events), `NeovimSessionIntegrationTest` (needs nvim) |
| Re-sync and who types the insert, after each key | `util/ModeTransition` | `ModeTransitionTest` |
| One buffer per document | `core/DocumentBuffers` | `NeovimBufferIntegrationTest` (needs nvim) |
| A window per editor: which token holds which window, the travel swap | `core/EditorWindows`, `core/EditorWindow`; Neovim side `core/DocumentBuffers`, `LuaScripts.WINDOWS` | `EditorWindowsTest`, `windows_spec.lua`, `NeovimWindowsIntegrationTest` (needs nvim) |
| Status bar parts, messages and output, macro recording | `core/StatusTracker` | `StatusTrackerTest` |
| `'number'` and `'relativenumber'` beside the text | `LuaScripts.LINE_NUMBERS` (`core/lua/line_numbers.lua`: the options and colors), `util/LineNumbers` (what stands beside a line, the width), `editor/LineNumberColumns` (which editor has a column), `editor/LineNumberColumn` (draws it) | `line_numbers_spec.lua`, `LineNumbersTest`, `tests/swt` `LineNumberColumnsTest`, UI `LineNumbersEndToEndTest` |
| A status line plug-in's `'statusline'` drawn under the editor | `LuaScripts.STATUS_LINE` (`core/lua/statusline.lua`: evaluated per window, sent when `'statusline'` changes), `util/StatusLines` (the cells), `core/StatusTracker` (a line older by Neovim's number than the one drawn is dropped), `editor/StatusRows` (draws a window's newest line when it paints), `editor/StatusLineRow` (the row) | `LualineIntegrationTest` and UI `LualineEndToEndTest` (lualine, pinned: its mode names following the mode, the file's name, `[+]` once the document changed; the UI test restarts Neovim after each test) |
| The status bar's labels: mode texts, widths, the cap, which parts show | `util/ModeLabels`, `util/StatusBarWidths`, `util/StatusItem`, `editor/StatusBarLabels`, `editor/ModeStatusContribution` | `ModeLabelsTest`, `StatusBarWidthsTest`, `StatusItemTest`, `tests/swt` `StatusBarLabelsTest`, `state_snapshot_spec.lua`, UI `StatusBarEndToEndTest` |
| Ordered RPC thread | `core/InputThread` | `InputThreadTest` |
| Waiting for a busy Neovim, and the `<C-c>` that gets past it | `core/BusyWait`, `core/Rpc` | `BusyWaitTest`, `RpcTest`, `NeovimBufferIntegrationTest`, UI `SlowPluginEndToEndTest` |
| Typed `:` commands and searches, `:normal!` | `core/CommandRunner` (Neovim seen through `CommandRunner.Neovim`) | `CommandRunnerTest` (fake: order of calls, timeout) |
| Whether a change of Neovim's goes to the attached editor or to its document, also as the editor lets go | `core/ChangeRoute` | `ChangeRouteTest` |
| A macro's line events, held back until Neovim answers with the lines, and which lines they changed | `core/HeldPlaybacks`, `core/HeldChanges` | `HeldPlaybacksTest`, `HeldChangesTest` |
| Eclipse's caret in an insert it types; whether a plug-in that ends the insert moved the cursor | `core/TypedCaret` (Neovim seen through `TypedCaret.Neovim`), `core/lua/typed_caret.lua` | `TypedCaretTest`, `typed_caret_spec.lua`, `EditorEndToEndTest` |
| Typed text given to Neovim as keys, read by an open insert only | `core/lua/typed_keys.lua` | `type_text_spec.lua`, `KeyInputTest` |
| `.` after an insert a plug-in ended | `core/lua/dot_repeat.lua`, `util/InsertReplay.Plan.keys` | `dot_repeat_spec.lua`, `InsertReplayTest`, `EditorEndToEndTest` |
| The typed text, given to Neovim as a plug-in ends an insert | `core/TypedText`, `core/lua/insert_end.lua`, `sync/BufferSynchronizer.takeTypedText` | `insert_end_spec.lua`, `setup_spec.lua`, `BufferSynchronizerTest`, `NeovimSessionIntegrationTest`, `EditorEndToEndTest` |
| Mode, cursor and typing state; reading it from Neovim and publishing it | `core/StateSync` (Neovim seen through `StateSync.Neovim`, listeners through `StateSync.Listeners`) | `StateSyncTest` (fake: blocked gate, unattached buffer, visual selection, when Eclipse may type, suppressed events) |
| Session listeners (mode, buffer change, cursor, selection, IDE action) | `core/SessionEvents` (on `core/ListenerList`) | `SessionEventsTest`, `ListenerListTest` |
| Session facade | `core/NeovimSession` | `NeovimSessionIntegrationTest` (needs nvim) |
| What an editor's parts take back when Neovim leaves it: listeners, overlays, syncs, so that no closed controller piles up in memory | `editor/CleanupList` (run by `NeovimEditorController.close`, newest first, each step on its own) | `tests/swt` `CleanupListTest`; UI `LeftoverObjectsEndToEndTest` (counts the plug-in's objects) |
| Overlay colors | `util/OverlayColors` | `OverlayColorsTest` |
| Ctrl-key ids and defaults | `util/VimCtrlKeys` | `VimCtrlKeysTest`, `PluginXmlConsistencyTest` |
| Eclipse glue | `editor/*`, `prefs/*` | `tests/swt` for widgets and the preference pages' bodies (`OverlayFrameTest`, `BlockOverlayTest`, `WidgetOffsetsTest`, `FloatingWindowsTest`, `CtrlKeysPageTest`); UI test fragment `tests/...neovim4eclipse.tests` for the workbench (`VimKeyContextsTest`, `MenuVisibilityTest`, ...) |
| Whole plug-in in a real editor | all of the above | `EditorEndToEndTest` (needs nvim and a display) |

When adding behavior, prefer putting the decision in a pure `util` class and leaving the Eclipse class
as thin glue; that is what makes it testable here.
