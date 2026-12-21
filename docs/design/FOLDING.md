# Design note: folding with `zo`, `zc` and the other `z` commands

Eclipse's folds are mirrored into Neovim as manual folds, so Vim's `z` commands work on them and the
two sides always show the same folds open and closed. The Neovim results below were checked with
Neovim 0.12.6, the minimum version, on Linux (arm64), except where the X5 table marks a cell 0.12.4.
The experiments first ran on Neovim 0.12.4 on Windows 11; none of the results repeated on 0.12.6
differs.
The Eclipse results of section 2 were checked with `org.eclipse.jface.text` 3.31.100 and
`org.eclipse.jdt.ui` 3.39.0, and again on the oldest supported Eclipse, 2024-12 (3.26.0 and
3.33.200), and on 2026-12 (3.32.0 and 3.40.0): section 7 lists what was checked there.

[VIEWPORT.md](VIEWPORT.md) builds on this: the viewport counts screen rows, and only with Eclipse's
folds in Neovim is a closed fold one row on both sides.

## Summary

Eclipse folds code in editors built on a `ProjectionViewer`. The Java editor folds imports,
comments, methods and inner types; the Generic Editor folds by indentation, or what its language
server reports.
Without the mirror Neovim knows nothing about these folds:

- **The `z` commands do nothing to them.** `zc` reaches Neovim, which has no folds, and answers
  "E490: No fold found".
- **Moving into folded code unfolds it.** `editor/WidgetOffsets.toWidgetRevealing` expands the
  region (it is called by `StyledTextCaret` for every caret and selection move), because Neovim's
  cursor has no other way to stand there. So a method collapsed with the mouse opens again as soon
  as `j` reaches it.
- **A user's `'foldmethod'` applies, unseen.** An `init.lua` with `set foldmethod=indent` makes
  Neovim close folds in the plug-in's buffers that Eclipse does not show. `j` then jumps over lines
  that are on screen.

**Design:** mirror Eclipse's folds into Neovim.

- **Eclipse decides where the folds are:** its regions become manual folds in Neovim's window.
- **Open and closed state syncs both ways.** A fold that Neovim opens or closes is expanded or
  collapsed in Eclipse. A fold that Eclipse opens or closes (the ruler, `Ctrl`+`Numpad` keys, Open
  Declaration) is opened or closed in Neovim.
- **Neovim then does the Vim part itself:** `zo` `zO` `zc` `zC` `za` `zA` `zv` `zx` `zX` `zm` `zM`
  `zr` `zR` `zn` `zN` `zi` `zj` `zk` `[z` `]z`, with counts. `j` and `k` step over a closed fold,
  and the user's `'foldopen'` decides which commands open one.

The plug-in reimplements none of these commands. It only copies regions one way and the
open/closed state both ways.

With one Neovim window per editor ([WINDOWS.md](WINDOWS.md)), manual folds are kept per buffer in a
window (X10), so this needs nothing extra: an editor's closed folds stay in its own window between
switches, two editors on one file have their own, and the send on attach finds them already there.

## 1. Behavior

- **Editors that can fold** (a `ProjectionViewer` with projection on: the Java editor, the Generic
  Editor) have their fold regions mirrored. Each `z` command acts on Eclipse's folds as Vim's acts
  on its own, and the two always show the same folds open and closed.
- **Region comments come for free.** Like C#'s `#region`, the Java editor can fold between two
  comments, `// region` and `// endregion` by default (*Java › Editor › Folding*, custom folding
  regions: Eclipse 2025-06, 4.36, or later, and off by default; section 7). A language server can report such regions too
  (TypeScript's `//#region`). Eclipse turns them into ordinary projection annotations, so the mirror
  copies them like any other fold. Unlike a fold made with `zf` (next points), such a fold is kept
  in the file, and Eclipse makes it again whenever the file is opened.
- **A closed fold shows its caption line in Eclipse,** which is not always the first line: Java
  shows a method's signature, not the Javadoc above it (section 3.3). Neovim's cursor anywhere in a
  closed fold puts Eclipse's caret on that caption line.
- **`'foldopen'` is the user's,** and the plug-in does not set it. Out of the box this is Vim's
  behavior: `j` steps over a closed fold, and a search into one opens it. `set foldopen=all` in
  `init.lua` gives Eclipse's behavior, where any move into folded code opens it. docs/USER_GUIDE.md and
  `docs/KEYBOARD.md` say so.
- **`zf`, `zF` and `:fold` make a fold in Eclipse too; `zd`, `zD` and `zE` delete only such
  folds** (how and why: 3.5, "Folds by hand"). A fold made by hand is collapsed, and lasts until
  `zd`, until its lines are deleted, or until the editor closes (it is not saved, as Vim keeps
  manual folds only with `:mkview`). A fold the editor made (a method, a class, a region) is never
  deleted: its next reconcile would bring it back. `zf` on one line makes no fold: Eclipse
  cannot collapse a fold of one line (its caption line stays). What Neovim says in each case is the user
  guide's ("Folding"), word for word as `util/HandFolds` writes it. Neovim (and Vim) have no
  `:folddelete`: folds are deleted with `zd`, `zD` and `zE` only, and `:foldd` is `:folddoopen`,
  which opens folds and stays Neovim's. In editors that cannot fold these commands keep Neovim's
  meaning, but folding is off there (next point).
- **Editors that cannot fold** (the plain Text Editor; any editor with folding turned off) get
  `'nofoldenable'` in Neovim's window while they are shown. Neovim then never hides lines that
  Eclipse shows, whatever the user's `'foldmethod'`. `z` commands give Neovim's usual errors.
- **On by default, with an opt-out in `init.lua`:** `vim.g.neovim4eclipse_folds = 0` (or `false`).
  As with `vim.g.neovim4eclipse_ide_keys`, there is no Eclipse preference. With the opt-out, the
  plug-in leaves Neovim's folding alone, and moving into folded code unfolds it in Eclipse.
- **The opt-out costs nothing.** The setting is read once per Neovim session, after `init.lua` has
  run, and when it is off none of the fold code runs (section 3.6). The cost is that changing
  `g:neovim4eclipse_folds` in a running Neovim does nothing until Neovim is restarted (Window ›
  Preferences › Neovim, or restarting Eclipse). The README's Settings say so.
- **Flat variable names:** `neovim4eclipse_folds` beside `neovim4eclipse_ide_keys`, not one table
  `vim.g.neovim4eclipse = { folds = … }`. Why:
  - `vim.g.neovim4eclipse.folds = 0` silently does nothing: reading `vim.g.x` returns a *copy* of
    the table, so the assignment changes the copy. Users would have to assign the whole table, and
    two config files doing so would overwrite each other.
  - Flat names are Vim's convention and work from Vimscript too (`let g:neovim4eclipse_folds = 0`);
    the prefix is the namespace.
  - The usual Lua answer, `require('neovim4eclipse').setup({ folds = false })`, needs a Lua module
    on Neovim's runtimepath *when `init.lua` runs*. The plug-in's Lua only arrives over RPC after
    Neovim has started, so the module would have to be installed and added with `--cmd "set
    rtp+=…"` at launch. A `setup()` that only writes these variables could be added later without
    breaking anyone.

## 2. Background, with the experiments

### Eclipse

A `ProjectionViewer` hides collapsed regions from its widget; `WidgetOffsets` converts between
widget and document offsets. Each region is a `ProjectionAnnotation` in the viewer's
`ProjectionAnnotationModel`, at a `Position` that covers whole lines. Several things change that
model:

- the editor's folding structure provider, after each reconcile;
- the user, through the folding ruler and the Expand/Collapse commands
  (`org.eclipse.ui.edit.text.folding.*`);
- `exposeModelRange`, when Eclipse reveals a hidden offset.

`IAnnotationModelListener` (or `IAnnotationModelListenerExtension`, whose events list what was added,
removed and changed) hears all of them. Collapsing or expanding counts as a change. Each annotation
keeps its own collapsed flag, also when an outer one is collapsed around it.

**The caption line.** A plain `Position` shows its first line when collapsed. A position that
implements `IProjectionPosition` decides itself which line stays visible:
`computeCaptionOffset(document)` gives it. JDT's fold positions do this
(`DefaultJavaFoldingStructureProvider$JavaElementPosition` and `$CommentPosition`, checked with
`javap`). A Javadoc comment is a fold of its own, a `CommentPosition` whose caption is its first
line with text: collapsed, it hides its `/**` line above the caption and the rest below. For a
method with Javadoc and no annotation, the method's region started at its signature, its caption
(checked on 2024-12 and 2026-12). The code relies on neither: `FoldMirror` asks each position for
its caption.

### Neovim 0.12.6

Manual folds are made with `:{first},{last}fold`, opened and closed with `:foldopen`/`:foldclose`
(with a line range), and read with `foldclosed()`/`foldclosedend()`. The experiment scripts (not in
the repository) attach with the plug-in's UI options and send keys with `nvim_input`, as the
plug-in does. Lines are 1-based.

- **X1, edits through `nvim_buf_set_lines`** (the plug-in's way) move the folds. Two lines inserted
  above a fold at 3–5 moved it to 5–7. One line inside it replaced by two made it 5–8. Replacing the
  whole fold and the line after it by one line left a one-line fold (5–5): the fold is gone in
  Eclipse then, and the next resend (after the reconcile) replaces it. Not the same way as Eclipse
  at a fold's edge, though: a line replaced at its end (one line by one) shrinks the fold (3-8
  becomes 3-7), and one replaced at its start moves the fold's mark to the next line; Eclipse's
  positions keep 3-8. So the folds go again after every push that changes the buffer (3.4).
- **X2, a full reload** as `LOAD_WITHOUT_UNDO` does it (`'undolevels'` -1, all lines replaced, same
  count) kept the fold. A reload is followed by a resend anyway (3.1).
- **X3, nested folds.** A `:fold` makes a *closed* fold, and a range on a closed fold is extended to
  the whole fold (`:help fold-behavior`). So `:2,10fold` then `:2,4fold` made the *same* fold twice
  (levels 2 on lines 2–10), not an inner one. Creating each fold open (`:2,10fold`, `:2foldopen`,
  then `:2,4fold`, `:2foldopen`) gave the right levels (`0222122211`). Then, with folds 2–10, 2–4
  and 6–8 open:
  - `zc` on line 2 closed the innermost fold there (2–4); a second `zc` closed 2–10;
  - with 2–4 and 2–10 both closed, `foldclosed()` reports only 2–10; `zo` then opens 2–10 and
    2–4 shows closed again: Neovim remembers an inner fold's state, but does not tell it while an
    outer fold is closed around it.
- **X4, `zn` and `zi`.** `zn` turns `'foldenable'` off (no closed folds reported); `zi` brings the
  same closed folds back.
- **X5, `'foldopen'`.** Lines 3–5 closed, the cursor on line 2, default `'foldopen'`
  (`block,hor,mark,percent,quickfix,search,tag,undo`). Cells marked 0.12.4 were checked only there:

  | Keys | Default | `foldopen=all` |
  |---|---|---|
  | `j` (onto the fold) | the cursor stands on the fold (line 3), which stays closed | opens |
  | `jj` (one batch) | line 6, closed | line 6, closed (0.12.4): only where the batch ends counts |
  | `k` from line 6 | line 3, closed | (not tried) |
  | `3G` | stays closed (`jump` is not in the default) | opens (0.12.4) |
  | `/d` (match inside) | opens, `search` (0.12.4) | opens |

  The `all` check runs in Neovim's main loop when no keys are pending, so `feedkeys(…, 'x')`, which
  skips the loop, never shows it. Tests must send keys the way the plug-in does. A key in a mapping
  does not use `'foldopen'` (`:help 'foldopen'`). For the plug-in's own mappings that does not
  matter: `gd` ends in Eclipse, which reveals the target, and that reaches Neovim as a state change
  (section 3.2).
- **X6, two-line folds.** With `'foldminlines'` 0, a fold of 3–5 (and of two lines) is closed and
  hidden. Neovim's default 1 would show a two-line fold open, and Eclipse folds two-line regions.
- **X7, `dd` and `u`.** `dd` on a closed fold deleted its three lines and the fold; `u` brought the
  lines back but not the fold. In Eclipse the annotation goes with the text, and the reconcile after
  the undo makes it again, expanded (checked with JDT on 2024-12 and 2026-12). So after `u` the
  fold is back in both, open, one reconcile later.
- **X8, speed.** Creating 200 folds in a 5000-line buffer took 0.4 ms; reading the closed ones 0.7 ms
  (both including the round trip).
- **X9, rows.** With 25 rows and a closed fold over lines 3–40, `line('w$')` was 62 and `L` went to
  62: a closed fold is one screen row. This is what [VIEWPORT.md](VIEWPORT.md) relies on.
- **X10, buffer switch.** Switching the window to another buffer (`nvim_win_set_buf`) and back kept
  the fold, its state and `'foldmethod'=manual` of the first buffer.
- **X11, closing by range.** Folds 2–10 and 2–4, both open. `:2,4foldclose` closed only 2–4.
  `:2,10foldclose` closed both (`zo` on line 6 then opened 2–10 and left 2–4 closed). `:5,10foldclose`
  (lines of the outer fold only) closed only 2–10. So a range closes the innermost open fold on each
  of its lines, and one line outside every open inner fold closes exactly the fold wanted.
- **X12, a redraw trigger** (section 3.2): a decoration provider's `on_win`, reading every fold's
  `foldclosed()`, run in Neovim's own terminal UI (redraws need a UI). A fold closed by a
  `vim.defer_fn` timer, with no key, was seen at the next redraw, as a `zc` was. Reading took
  0.07 ms per redraw for 200 folds and 0.25 ms for 2,000 (mean; at most 1 ms), on Neovim 0.12.7.
  `on_win` runs only for windows Neovim draws: an editor's window that is not on the current tab
  page is not drawn, so a timer's change there would wait until it is.
- **X13, closing over a closed inner fold.** `:{l}foldclose` on a line inside a *closed* inner fold
  closes the fold around it. So a handle line (3.1) only has to avoid *open* inner folds.
- **X14, crossing folds.** Two folds that overlap without nesting (2–6, then 4–9) do not stay so:
  Neovim widens the second to 2–9. `util/FoldRegions` drops a region that crosses the border of one
  before it.
- **A user's global `foldmethod=indent`** applies to a buffer the plug-in creates. With a 4-space
  `'shiftwidth'`, which `util/Indentation` sets, the body of `class A {…}` was a closed fold at
  level 1.

## 3. Design

### 3.1 Eclipse to Neovim: regions and state

- **What is sent:** every annotation's line range `[first, last]`, 1-based, plus its collapsed
  flag. Ranges of fewer than two lines, duplicate ranges and ranges that cross the border of an
  earlier one (X14) are dropped. The list is sorted by first line, then by length with the longest
  first, so that outer folds come before the folds inside them (also when they start on the same
  line). `util/FoldRegions` decides all of this.
- **When:**
  - at attach: `NeovimEditorController.sendFolds` runs right after `DocumentPush.start`, on the UI
    thread. `setFoldsAsync` is queued on the same input thread as the push, so the folds arrive
    after the lines and the indent options. `DocumentPush` itself has no fold code. This covers
    attach, switching Neovim mode back on, and Neovim entering another editor's buffer (each attach
    makes a new controller);
  - after any change to the annotation model that did not come from Neovim (section 3.2), or to
    projection (`IProjectionListener`: folding turned on or off).

  Changes are coalesced: one send per UI-thread turn (`asyncExec`), since a reconcile changes
  many annotations at once. Sends are held while Eclipse types in insert mode (section 3.4).
- **How:** `LuaScripts.SET_FOLDS`, queued through the session's `setFoldsAsync`. It must not block
  the UI thread, and it must keep its order among the keys already queued. It acts on the buffer
  in the editor's window only (arguments: the buffer number, the list's number, the number of the
  list before, then per fold its lines, its state and, when Neovim keeps its own state for it, its
  index in the list before, 3.2; skipped, returning nothing,
  if the window shows another buffer, as with `q:` open, and then sent again at the next report,
  3.2) and calls the fold module's `set` (section 4); it returns `"set"`, or `"kept"` when a state
  Neovim kept differs from Eclipse's, and the session then publishes the state as after a key. It
  is only ever sent when
  folding is on (section 3.6), so it does not check the opt-out itself. `set`:
  1. Sets window-local `foldmethod=manual`, `foldenable`, `foldminlines=0` (X6), then deletes the
     old folds with `:noautocmd normal! zE` (section 6: a plain `:normal` breaks insert mode).
  2. Creates each fold **open**, outer first: `:{first},{last}fold` then `:{first}foldopen` (X3: a
     fold is created closed, and a range over a closed fold would grow to the whole fold).
  3. Closes the collapsed ones, **inner first** (from the end of the list), so that an outer fold
     closed last hides inner ones already closed, as Eclipse shows them. Each with
     `:{l}foldclose` on one *handle line* `l`: the first line of the fold that no open fold inside
     it covers, because `:foldclose` closes one level, the innermost open fold, on each line of its
     range (X11); closed inner folds do not matter (X13). Example: a collapsed class on lines 1–20
     whose lines 1–8 are an open method is closed on line 9. The handle lines are worked out in Lua,
     not in `FoldRegions`: a kept fold, and every fold during `zn`, takes Neovim's own state (3.2),
     which only Neovim knows, and a handle line depends on which inner folds are open, so one
     place serves both cases. When open inner folds cover every line of a collapsed one (rare: an outer fold made only
     of open inner ones), the first line is used, the innermost of them closes instead, and the next
     snapshot makes Eclipse agree. The alternative, moving the cursor to each fold and running `zc`
     innermost first, needs a command per fold plus saving the cursor, for the same result.
  4. Puts one extmark per fold, in the namespace `neovim4eclipse_folds`, from the fold's first line
     to its last (`end_row`). Its id is the fold's index in the list Eclipse sent plus one (extmark
     ids start at 1), so Neovim can name a fold to Eclipse, and both stay valid while edits move
     lines (X1). A mark names the fold that starts on its first line: the fold's state and end are
     read from Neovim (`closed_marks`), because the mark's end does not follow every edit (`dd` on
     a fold's last line shrinks the fold, while the mark keeps that line's old place). The end
     tells apart two folds that start on one line (X3): the closed one is the mark whose end is
     nearest the closed fold's.
  5. Keeps the cursor and view (`winsaveview`/`winrestview`).
  6. Sets `b:neovim4eclipse_folds` (the buffer is mirrored) and the buffer-local mappings of
     section 3.5.

  The `folding` argument says whether the editor can fold: an editor that folds but has no fold
  yet (a plain text in the Generic Editor) sends an empty list with `folding` true and is mirrored
  with no fold, so its `zf` makes the editor's first fold. With `folding` false (the editor cannot
  fold) `set` sets window-local `nofoldenable`, clears the marks and `b:neovim4eclipse_folds`, and
  removes the mappings. A send that changes the closed folds is told back by the redraw trigger
  (3.2) and read once more: that read brings Neovim's cursor, which a fold collapsed around it
  moved (`:3,5fold` with the cursor on line 4), and any fold `set` could not close as asked, back
  to Eclipse. All options are set window-local
  (`:setlocal`), so other windows and the user's global values are untouched.

### 3.2 Neovim to Eclipse: state

- **Two triggers, kept swappable.** Neovim has no event for "a fold opened or closed": no
  autocommand, and no UI event without `ext_multigrid`. So the plug-in must look for itself, after
  every key and after a redraw (below), and *when* it looks is hidden behind the fold module's
  `watch(fn)` and `poll(win)`. `poll` returns
  the list of outermost closed ids (below) and calls every `watch` function only when the list
  differs from the last one for that window and buffer. Everything after it (the Java listener,
  the diff, the mirror) does not know what the trigger was. Should Neovim add an event (a
  `FoldChanged` autocommand, say), only these triggers change. The first watcher fires the
  autocommand `User Neovim4EclipseFolds` (with `data = { buf = 3, closed = { 0, 2 } }`), so a
  user's config can react to fold changes too:

  ```lua
  vim.api.nvim_create_autocmd('User', {
    pattern = 'Neovim4EclipseFolds',
    callback = function(ev) print(vim.inspect(ev.data.closed)) end,   -- e.g. { 0, 3 }
  })
  ```

  No `vim.g` setting picks the trigger: a cheaper trigger would only miss changes, and each one is
  a code path to test.
- **The trigger: after every key.** `STATE_SNAPSHOT` calls `poll`. Its 13th element (index 12,
  added at the end, as `StateSnapshot` requires; `StateSnapshot.FOLDS`) depends on its second
  argument, `"1"` or `"0"`, like the statusline flag. With `"1"` the element holds the indexes of
  the **outermost** closed folds: for each line `l` where `foldclosed(l) == l`, the mark that
  starts on `l` (of several, the one whose end is nearest `foldclosedend(l)`). It is
  empty when there are no marks or
  `'foldenable'` is off, so `zn` opens everything in Eclipse too. With folding off the argument is
  `"0"`, and the element is an empty list that nothing reads. The session turns it into a
  `core/FoldState` event (buffer, list number and closed indexes).
- **Each list has a number, and a report names it.** `FoldMirror` numbers every list it sends
  (unique across editors), `set` keeps the number in `b:neovim4eclipse_folds_list`, and the
  snapshot's 16th element (index 15, `StateSnapshot.FOLDS_LIST`) is the current buffer's, -1 for
  none. The mirror drops a report about another list than its last: its indexes point into that
  list. Example: Eclipse reconciles and sends a list without the fold at index 1 while a key's
  report about the old list is on its way; applied to the new list, its index 1 would collapse
  another fold. The next key's report, about the new list, is applied. The number is read from
  Neovim at the check, so a send that Neovim skipped (another buffer in the window) cannot make a
  report look newer than it is.
- **A fold Eclipse has not changed keeps Neovim's state.** Every send marks each fold whose
  annotations a report about the newest list showed the same on both sides, and that Eclipse has
  not collapsed or expanded since (`FoldMirror.agreed`, by annotation identity, so a fold moved by
  typing is the same fold); `set` keeps Neovim's state for those, read as after `zn` from the fold
  each was in the list before, by its index (the fold's mark, which moves with the text): a fold
  Eclipse now ends on another line than Neovim's (a reconcile that counts its lines differently)
  keeps its state too, and so does one whose last line was deleted. When the buffer has
  another list than the one before (Neovim skipped that one), the indexes say nothing about its
  marks, and a fold over the same lines is used instead (a closed one by Neovim's own lines,
  `foldclosedend`, not its mark's, which a deleted last line leaves behind). A fold Eclipse changed (the ruler,
  Collapse All), a new fold, every fold of a mirror's first send (except during `zn`, below), and a fold the report
  could not show agree take Eclipse's state: one inside a closed fold, whose state Neovim cannot
  see, or a collapse Eclipse refused. A fold sent with Eclipse's state stays Eclipse's until the
  next report, so a collapse then an expand in Eclipse, with no key between, ends expanded. The
  other way round, a report leaves alone a fold Eclipse collapsed or expanded since Neovim last
  heard its state (`FoldMirror.told`): that change's send is on its way (scheduled for the UI
  turn, or held while Eclipse types), and a report read before Neovim got it would undo it.
  Example: a click on the ruler collapses a method while a key's report, naming it open, waits in
  the UI queue ahead of the send. When a kept state differs from Eclipse's, `SET_FOLDS` returns
  `"kept"` and the session publishes the state, so Eclipse follows without a key. Why: a
  `zc` typed as Eclipse reconciles lands before the reconcile's list, which names the fold open;
  the `zc`'s report names the list before and is dropped, and with Eclipse's states the list would
  open the fold again in Neovim, the `zc` lost on both sides (probed: reconcile and `zc` in one UI
  turn). The cost: reading the states opens Neovim's closed folds level by level, about 1 ms per
  1,000 open folds more than a plain send, and 3 ms per 1,000 with all closed (measured headless:
  4,020 folds over 20,000 lines, 5.8 against 11.2 ms open, 6.1 against 17.8 ms after `zM`).
- **A list Neovim skipped is sent again.** `SET_FOLDS` skips a list when
  the editor's window shows another buffer, and says so (it returns `"set"` or `"kept"` only when it
  set the folds; the session runs the mirror's `skipped` callback otherwise). Neovim then keeps the list
  before, and every report names that one: dropped, Eclipse would stop following `zc` and `zo`.
  So the first report about an older list, while the newest was skipped, has the mirror send
  again, once; a report about an older list after a send that was not skipped is only one read
  before the newest landed, and sends nothing. Reports come only from the attached editor's
  window, so by then Neovim shows the buffer again. Like every send, the resend keeps Neovim's
  state for the folds Eclipse has not changed (above): those are the user's, set while their
  reports were dropped, while a fold Eclipse collapsed with `q:` open takes Eclipse's. Example: `3dd` then `q:` in the Generic Editor, whose reconcile comes a moment later, while
  `q:` is open; once `q:` is closed, `zc` on a method sends again from its report, the method
  stays closed in Neovim, and Eclipse collapses it. With Eclipse's states, the resend would have
  undone that `zc`. Probed: a fold change while `q:` was open left Eclipse deaf to `zc` until
  Eclipse's next send.
- **Inner folds are "unknown", not "open"** (X3). Neovim can only report what is on screen. Inside
  a closed fold, `foldclosed(l)` returns the *outer* fold's first line for every line `l`, whatever
  the inner folds' state; `foldlevel(l)` gives depth, not state; and no function returns the
  open/closed state of a fold that is hidden. The only way to find out would be to open the outer
  fold (`zo`, then `zc` again), which changes the view, moves the cursor and is seen by the user's
  autocommands. Treating them as "open" instead would be wrong in a common case: `zM` closes a
  class and its methods, Eclipse would then expand every method, and after `zo` on the class all
  methods would show open, though both sides had them closed. So an id inside a closed fold is not
  in the list whatever its state, the diff (`util/FoldRegions.stateChange`) leaves annotations
  inside a reported closed fold as they are, and Eclipse keeps their state. When the outer fold
  opens, the next snapshot reports the inner ones as Neovim has them. Example: methods 2–4 and 6–8
  inside a class 1–10; `zM` closes all three; the snapshot lists only the class; Eclipse collapses
  the class and leaves the methods' flags alone; `zo` on the class lists the two methods, which
  Eclipse shows collapsed.
- **Applied on the UI thread, before the cursor:** compare with the last list; collapse or expand
  only the annotations whose state differs. This must happen *before* the cursor is applied, so
  that the caret lands on visible text. The session reports the closed folds before the cursor
  (`StateSync.publishState`), and both listeners hop to the UI thread through the same queue, so
  the editor applies the folds first. Reported after it, a caret placed in a fold that `zo` had just
  opened, while it was still collapsed in Eclipse, would go to its caption line and stay.
- **No echo:** these changes are made with a flag set, so that the annotation listener does not
  send them back. They are also made inside `CaretSync.runAsFromNeovim` (section 6). A change
  Eclipse makes for another reason, such as revealing Open Declaration's target, still goes to
  Neovim.
- **Eclipse may ignore a collapse; it is tried again through the paint gate, then Neovim follows,
  for that fold alone.** The Generic Editor's fold annotation (`IndentFoldingStrategy.FoldingAnnotation`)
  overrides `markCollapsed()` to do nothing until the ruler has painted it over more than one line,
  a workaround for Eclipse bug 85874 kept since the editor's first folding; its comment says it is
  there to keep folds that span one line from being drawn. LSP4E's language-server folds do the same
  (section 7). The ruler paints only the folds that overlap the screen, so two cases were refused: a
  fold closed before the ruler's first paint after Eclipse made it, at opening or at a reconcile that
  made it anew (a race: 3 or 4 of 8 `zc`s typed the moment the file opened, in a probe), and a fold
  no part of which has been on the screen since Eclipse made it (`zM` in a long file, always: 0 to 8
  of 60 folds collapsed).
  - **The paint gate.** `FoldMirror.applyNeovimState` reads back each annotation it collapsed; the
    ones still expanded go to `editor/FoldPaintGate`, which paints each fold of two or more document
    lines once, through the public `ProjectionAnnotation.paint`, on an image two font lines tall
    that is then thrown away, and the mirror collapses them again, still inside the apply. That is
    what the ruler would do for a fold of two lines, so the gate opens; a fold of one line, the case
    the workaround is for, stays refused. Probed on 2024-12 and 2026-12: `zM` collapsed all 60 folds
    in both, and none of 8 `zc`s typed at opening was refused; a fold stays collapsible after it, as
    after a real paint. It costs about 0.2 ms a fold, only for the folds Eclipse refused.
  - **Still refused: Neovim follows.** `ProjectionAnnotationModel.collapse` fires its change event
    even when the annotation ignores it, but inside the apply, where the mirror takes it as Neovim's
    own (no echo); so without more Neovim would show the fold closed and Eclipse open. The indexes
    of the folds still expanded after the retry go to `LuaScripts.REOPEN_FOLDS`, which opens those
    folds in Neovim, one level each, where each is still an outermost closed fold. The folds inside
    keep their state, so `zM` then `zo` shows the inner folds closed, as in Vim; a resend of every
    fold with Eclipse's states would have opened them (Eclipse keeps an inner fold's own state under
    a closed one, here open). The reopen names its list's number too, and does nothing in a buffer
    that has another list by then. The session then reads the state as after a key
    (`STATE_SNAPSHOT`): a closed fold the reopen shows is collapsed in Eclipse at once (or, ignored
    too, reopened in turn, one level a round), not at the next key, which would otherwise act on a
    fold Eclipse shows open (`dd` on it deleting the whole fold); and the cursor comes with it, so a
    caret Eclipse moved out of a fold it collapsed goes back to the fold's caption line (3.3). A
    reopen on its way is not asked for again: each key typed before it lands reports the fold still
    closed, and a second reopen queued then could undo a `zc` that Eclipse took. An index is free
    again when its reopen is over, whether it ran, was skipped (the editor's window showed another
    buffer, as with `q:` open) or failed: the session runs a callback on every one of those paths,
    so a dropped reopen never blocks a later one. A new list also frees every index. While Eclipse
    types, the folds Neovim has may lag the text, so the reopen waits for the end of insert mode
    (`resume`, 3.4), unless a whole send was held, which carries Eclipse's states anyway.
  - **Cures not taken.** Painting the ruler at once and trying again does not work on Linux:
    neither `Control.update()` (with a `redraw` of the viewer and its children before it) nor the
    ruler column's `redraw()` paints before it returns, so the fold was still unpainted at the retry
    (tried in `FoldingEndToEndTest`); waiting for the ruler's next paint frees only the folds on the
    screen (14 of 60 in the probe). Setting the annotation's private `visible` field by reflection
    depends on an internal class that may change in any release, and would open the gate for folds
    of one line too. Only collapses are read back: no editor is known to ignore an expand.
- **A second trigger, redraw: fold changes without a key.** A plug-in's timer, a scheduled
  callback or a language server's answer can open or close a fold while no key is typed; the
  per-key snapshot would show it only at the next key, and a ruler collapse with `V` typed in the
  same moment left Eclipse selecting lines 1-2 while Neovim's selection had grown to the fold's
  end, 1-5 (probed on 2024-12 and 2026-12). A fold change always redraws the window, so the fold
  module registers a decoration provider (`nvim_set_decoration_provider`): its `on_win`, which runs
  for each window Neovim draws, only notes that the current window, showing a mirrored buffer, was
  drawn (it may change nothing while Neovim draws), and its `on_end` schedules one `poll` of that
  window for after the redraw (`poll_after_redraw`). When `poll` finds a list other than the last
  one, Neovim sends `eclipse_folds_changed` with the buffer's number. The notice carries no state:
  `NeovimSession` queues `StateSync.syncAfterFoldsNotice` on its input thread, which reads the state
  as after a key (`STATE_SNAPSHOT`: the folds, then the cursor and selection that moved with them),
  held while Neovim waits for the rest of a command, and reads nothing if that command's key has
  published the folds by then.
  A redraw that changed no fold, or a change a key's snapshot already reported, finds the same list
  (`poll` keeps the last one per window and buffer) and sends nothing. A key's own change usually
  reaches the trigger first (Neovim redraws as soon as it has handled the key, before the session's
  snapshot request is handled), so the notice and then the key's snapshot both carry it. Neovim
  numbers its notices, and each snapshot says the number of the last notice sent before Neovim read
  it (`StateSnapshot.FOLD_NOTICES`). `StateSync` drops the read a notice asks for when a snapshot
  it published says that number or a later one: that snapshot holds the change. Neovim's count,
  read with the folds, decides, not when a message arrived in Eclipse; a burst of notices costs one
  read. Example: `zc`, its notice 4, then the key's snapshot, which says 4: the notice's read is
  dropped. Reading costs about
  0.07 ms per redraw for 200 folds (X12); a file of 4,000 folds took about 3-4 ms, which with
  `'cursorline'` (every key redraws the window) comes on top of each key. Only the current window is watched: it is the one the
  snapshot reads. A fold a timer changes in another editor's window takes Eclipse's state when
  that editor is next attached (its folds are sent again).
- **`zn`, then a resend from Eclipse:** while `'foldenable'` is off, a resend (after a reconcile,
  say) does not take Eclipse's open/closed states. Eclipse shows every fold expanded while `zn` is
  in effect (it shows what Neovim asked), so its states would mark them all open, and `zi` would
  then bring back nothing. So `set` first reads the states Neovim keeps: it turns folding on for the
  length of the call (nothing is redrawn inside one call), opens the outermost closed folds level by
  level, noting each range, and then uses those states for the folds whose range is unchanged; new
  folds take Eclipse's. `'nofoldenable'` is set again at the end, and `zi` restores the user's
  closed folds. During `zn` Eclipse must show every fold expanded, as Neovim does, so a fold it
  sends collapsed makes `set` report back (as for a kept state that differs), and the read that
  follows expands it in Eclipse. One check, where `set` keeps `zn`, for every route: a new fold
  made with `:fold` (3.5), which Neovim closes all the same, for `zi`; a ruler click, whose
  collapse Neovim does not keep. Probed: without the report, Eclipse hid the fold's lines while
  Neovim showed them.

### 3.3 The cursor in a closed fold

- **Neovim to Eclipse:** if the cursor's line is in a closed fold that Eclipse also shows closed,
  the caret goes to the start of that fold's caption line, without revealing. The caption line
  comes from `IProjectionPosition.computeCaptionOffset`, or is the first line for a plain
  `Position`. `StyledTextCaret` asks `FoldMirror.captionOffset` before `toWidgetRevealing`; only
  offsets hidden by something else (a fold Neovim has open) are revealed. Neovim opens a fold
  before its cursor stands inside it in an open state, so that case means the two disagree for a
  moment: reveal. Letting Eclipse reveal every time would leave Neovim's fold closed while Eclipse
  shows it open.
- **Eclipse to Neovim:** a click on a closed method's signature line puts Neovim's cursor on that
  line, inside the closed fold. Neovim treats that as standing on the fold, so `j` goes past it and
  `zo` opens it with the cursor on the signature.
- **Visual mode** over a closed fold: Neovim's selection includes the whole fold, and Eclipse's
  covers the same document lines, so that an Eclipse command on it (Toggle Comment, Copy, Shift
  Right) acts on the lines a Vim operator would. Selecting into a fold does not reveal it:
  - **The later end** inside a closed fold goes to the start of the line after the fold
    (`FoldMirror.afterFoldOffset`; the document's end when the fold is its last line). Example: `V`
    on line 4, then `jj` onto a closed method on lines 6-8: Neovim selects lines 4-8, and so does
    Eclipse, the fold still collapsed. Eclipse's caret, at that end, shows at the start of line 9:
    where Eclipse's own Shift+Down over a folded line puts it too. When that line is itself hidden,
    the first line of the next closed fold (a Javadoc's `/**` line, or an annotation above a
    method's signature), the end goes to that fold's caption; the viewer maps the selection back to
    the document so that it still ends before the hidden line (probed on 2024-12 and 2026-12: lines
    4-8, not 4-9). When neither place can be shown, the end goes to the fold's caption start, which
    leaves the fold out of the selection but does not unfold it.
  - **The earlier end** goes to the caption line's start, as the caret does. The viewer maps a
    selection starting there back to the start of the hidden lines above the caption, so `V` on a
    closed Javadoc fold (lines 9-11, caption 10) or on an annotated method (16-19, caption 17) gives
    Eclipse lines 9-11 and 16-19, as Neovim.
  - Rejected: the later end at the caption line's end highlights the folded line but leaves its
    hidden lines out (Toggle Comment acted on lines 4-6 of 4-8); both ends at the caption's start
    show the lines above the fold alone.
  A block (`Ctrl-V`) over a closed fold: `BlockOverlay` gets a range for every line of it and draws
  only the shown ones, the caption line; the caret goes to the caption line, as above.

### 3.4 Edits and insert mode

- **Edits from Neovim** (`dd` on a closed fold deletes all its lines) reach the document as one
  edit. Eclipse drops or shrinks the annotations, and the next reconcile resends the regions.
- **Typing in insert mode** happens in Eclipse, where annotation positions follow the text. On
  `Esc` the text reaches Neovim through `nvim_buf_set_lines` (only the lines that differ,
  `LuaScripts.SET_LINES_MARKED`), which moves Neovim's folds, but not always as Eclipse moves its
  own (X1).
- **The folds go again after every push that changes the buffer.** Every push of Eclipse's lines
  into the editor's buffer passes `NeovimSession.setAttachedLines`; when `SET_LINES_MARKED`
  answers `"changed"`, the session tells the editor (`FoldsPort.addLinesPushedListener`), and
  `FoldMirror.afterPush` sends the folds again. Why: a line Eclipse replaced at a fold's edge (a
  quick fix on a method's closing line, Find/Replace on a heading) moved Neovim's fold its own way
  (Eclipse's 4-7, Neovim's 4-6: the two hid other lines; or the fold's mark on the next line, so a
  `zc` there was not reported), and the editor may send no new folds after the edit (the Generic
  Editor's folds move with the text, JDT's stay when the regions do). That send carries Eclipse's
  states, none kept: Neovim's would be read through the marks the push moved. Eclipse's are
  current, since every report from before the push reached the UI thread first, and a report read
  after it names the list this send replaces and is dropped; while the send is held (a push at a
  sync point in insert mode, `Ctrl-W`), Neovim keeps the old list until `Esc`, so a report is
  dropped while a send after a push is held (`heldAfterPush`). A line split as Eclipse splits it
  (`splitLineBreaks`, a `\r` inside a line) counts as a push, and so does a reload of the buffer
  (`NeovimSession.reloaded`): a plug-in's `:edit!` keeps the text but deletes every manual fold in
  the window and moves the fold marks past the buffer's end (probed: a method collapsed in Eclipse
  showed open in Neovim, and `zc` found no fold); its `:bunload` and a later read kept the folds in
  the probe, and sends them again anyway. The unload also drops the buffer's list number
  (`folds/mirror.lua`, a `BufUnload` hook): a key that ran `:edit!` reads its report after the reload, with
  no fold closed, and it named the list Eclipse has, so Eclipse opened its collapsed folds; now it
  names none and is dropped, and a `set` into a buffer without a list keeps nothing. A buffer
  reloaded while another editor is in front gets no send then; each attach makes a new
  `FoldMirror`, whose first send keeps nothing (outside `zn`, where only the dropped number keeps
  `set` from the moved marks), so its folds come back with Eclipse's states. The costs: one send per changing
  push (about 1-3 ms per 1,000 folds); until a report agrees again a send keeps nothing (3.2),
  so a `zc` typed as Eclipse reconciles right after the push may open again; a send already
  waiting when the push came (a reconcile's) is the one after the push, so a `zc` reported between
  that send's scheduling and the push is dropped with its list (the fold stays open in both); and
  a `Ctrl-O zc` after a sync point's push is dropped and undone at `Esc`. Neovim's states for folds
  inside a closed fold, which no report shows, are Eclipse's after such a send (as after any
  send that keeps nothing). A push that changes nothing sends nothing. Tests: `FoldMirrorTest.aSendAfterAPush*`,
  `NeovimFoldsIntegrationTest.aPushThatChangesTheBufferIsHeardAndAnEqualOneIsNot`,
  `NeovimFoldsIntegrationTest.aReloadAfterAnUnloadIsHeardForTheEditorsBufferOnly`,
  `FoldingEndToEndTest.aPluginsEditBangKeepsTheFoldsInNeovim`,
  `FoldingEndToEndTest.aFoldCollapsedInAnEditorReloadedBehindAnotherStaysCollapsed`,
  `FoldingEndToEndTest.aFoldWhoseFirstOrLastLineEclipseReplacedStaysTheSameInNeovim`,
  `JavaEditorEndToEndTest.aMethodWhoseClosingLineEclipseReplacedKeepsItsFoldInNeovim`.
- **Fold sends wait while Eclipse types.** Typing a new method in insert mode (`{`, Enter) makes
  JDT's reconcile add a fold. Neovim does not have the typed lines until `Esc`, so a fold sent then
  would land on the wrong lines. `FoldMirror` holds sends while `NeovimSession.isTypingMode()`
  (`hold`) and sends at the end of insert mode, after the push (`resume`). Test:
  `JavaEditorEndToEndTest.aMethodTypedInInsertModeStaysAndBecomesAFold`.
- **Undo** (X7): `u` restores the lines, not the fold; the reconcile brings it back in both, open.
  This is Neovim's own behavior for manual folds, and users will notice it, so the user guide mentions it.
  Closing it again after the undo would need the plug-in to remember deleted closed folds and match
  them to restored lines; not worth the state.
- **The extmark ids** become stale only when the list is resent, and resending replaces them all.

### 3.5 The user's own folding

- **The user's `'foldmethod'` is replaced** by `manual`, window-local, only while a mirrored buffer
  is shown. An editor that cannot fold gets `nofoldenable`. With the opt-out, nothing is touched.
- **Folds by hand: Neovim names the lines, Eclipse decides.** In a mirrored buffer Neovim makes
  and deletes no fold itself: `zf{motion}`, `{Visual}zf`, `zF`, `:{range}fold`, `zd`, `zD` and
  `zE`, in normal and visual mode, only send `eclipse_fold_command(buf, kind, first, last, first_text, last_text)` (kinds
  `zf`, `zd`, `zD`, `zE` at the cursor's line, `vzd`, `vzD` over a selection; a closed fold at either
  end counts whole). The editor's fold mirror decides over the annotations it holds, in the pure
  class `util/HandFolds`, and applies the decision: `zf` adds a `FoldMirror.HandFold` (a
  `ProjectionAnnotation` subclass), collapsed, grown as Vim grows a fold so that it crosses none
  (`zf2j` on line 6 with a fold on 3-7 makes 3-8, as Neovim does); `zd` deletes the fold at the
  cursor (the outermost closed one there, else the innermost) when it is a hand fold, `zD` the hand
  folds in it; in visual mode they walk the selected lines as Vim does, taking the fold at each line
  and going on after its end; `zE` deletes every hand fold. In visual mode each of them leaves
  visual mode with the cursor where the selection starts, as Neovim's own do (`11G6|Vkzf` ends on
  line 10, column 6; `10GVjzf` on line 10, column 1; a block at its left screen column; a start in
  a closed fold on the fold's first line), and keeps the selection for `gv`, before the rest of a
  macro runs. Only the class decides what may be deleted, checked again where the annotation
  is removed: a fold the editor made is never deleted, whatever its lines. A message, when there is
  one (as an error: no fold, `HandFolds.NO_FOLD`; a fold the editor made, `ECLIPSE_FOLD`; lines
  Eclipse changed meanwhile, `TEXT_CHANGED`; as a note: hand folds deleted beside the editor's,
  `ECLIPSE_FOLDS_STAY`; one line, `ONE_LINE`), shows in Neovim's line
  (`NeovimSession.echoAsync`). The change reaches Neovim as any change of the annotations does (a
  send), and the redraw trigger (3.2) brings Neovim's cursor on the new closed fold back to
  Eclipse's caret. Each command carries its first and last line's text as Neovim read them;
  Eclipse does nothing, and says so (`TEXT_CHANGED`), when its
  own text there differs (`HandFolds.stale`). Only those two lines are compared: Eclipse inserting
  a line above a run of equal lines (blank lines, `}` and a blank) is not seen, and the fold lands
  a line off; no text changes, and `zd` deletes it. Why: Eclipse may change the text (a format on save,
  a refactoring) after Neovim read the lines and before Neovim has the change, and the line
  numbers would then name other lines; the texts are what both sides hold, compared where the
  command is applied. `zd` and `zD` in normal mode where Neovim's copy of the folds has none at the
  cursor (`foldlevel('.')` 0, with `'foldenable'` on: under `zn` it is 0 everywhere, and Eclipse
  decides) are Neovim's own: its `E490` comes at once, changes nothing (there is
  no fold), and stops a macro or `:normal` as in Vim, which Eclipse's answer, coming after the
  command, could not. Why Eclipse decides: a fold Neovim made would be gone at Eclipse's next list,
  and one Eclipse never heard of could not be collapsed with the ruler. During `zn`, as in Vim,
  `zf` and `zF` turn folding back on at the key, before their lines are read (`'foldenable'`,
  `:h zf`): `5Gzfj` with 3-8 closed before `zn` takes in that fold (3-9), and `zf<Esc>` leaves
  folding on. `{Visual}zf` turns it on too and takes the selected lines as they are, as Vim's does.
  The new fold and the folds closed before `zn` show closed; `:fold` leaves folding
  off, as Vim's does, and its fold shows open in both until `zi` (3.2, "`zn`, then a resend"). The
  delete commands leave it off too. The keys reach Neovim in
  two ways (section 6 says why two), and each command is tested in the contexts where Neovim's
  state differs, in two tables, one per way, with the same rules (section 5, "The fold commands in every
  context"):
  - *Typed together*: buffer-local mappings of the two keys. `zf` in normal mode is an operator
    (`g@`, with `'operatorfunc'` reading `'[` and `']`), so its motion, count and text object are
    Neovim's own. A user's `'operatorfunc'` is put back once the operator ran, or at the next
    `SafeState` outside the command line (SafeState comes on the command line of `zf/pat` too,
    with the operator still pending) after a `zf` given up (`zf<Esc>`), only over the plug-in's own and never failing
    the fold (Neovim's own `zf` leaves the option alone, and a mapping may set it once and map
    `g@`); an empty one is not, so that `.` repeats the fold. A funcref to a lambda
    (`let &opfunc = {t -> ...}`) cannot be set again once replaced, and is not.
  - *Typed apart*: after `'timeoutlen'` the mapping is given up and `z` is Neovim's own pending
    command. A key watcher (`vim.on_key`) looks at each typed key: one of those keys, in normal or
    visual mode (also the one command `Ctrl-O` gives insert mode, mode `niI`), in a mirrored buffer,
    while Neovim's pending command is `z`, is dropped (the watcher returns `''`), an `<Esc>` is
    fed to the head of the typeahead, not remapped, to end the `z` (twice in visual mode, to leave
    it as `zf` does), and the command is sent as the mapping sends it, with the lines read before
    the `<Esc>`. `zf` in normal mode starts the operator after the `<Esc>`, with the pending count
    (after `Ctrl-O`, with another `Ctrl-O` in front, since the `<Esc>` ended that one command). At
    the head, so that a key typed right behind the dropped one is not taken as the argument of
    `z`. What is pending is read as `'showcmd'` shows it (`nvim_eval_statusline('%S')`), with any
    count and without a register before it (a count before the register and one after it
    multiply, as in Vim): `z`, `3z`, `"a2z` and `2"az` are a pending `z`, `2"a3z` one with a
    count of 6; `"z` is a register waiting for its command.
  - `:fold` cannot be mapped: LuaScripts.HOST_COMMANDS' `translate` hook gives Neovim a function to
    run instead of it, which sends the command's range (no range: the cursor's line, as in Vim).
    A `:fold` line is caught wherever it comes from: typed, a mapping's `:fold<CR>`, a macro,
    `:normal`, `feedkeys`. `:fold` inside another command (`:g/^def/.,/^$/fold`, `:windo`),
    `vim.cmd.fold()` from a plug-in, `:normal! zf` and a user's mapping to
    Neovim's own `zf` (`nnoremap <leader>f zf`) make a fold in Neovim alone, which Eclipse never
    shows.
  - `.` after `zf` repeats the fold (unless a user's own `'operatorfunc'` was put back: `.` then
    runs the user's operator over `zf`'s motion), not the change before it: `zf` is Neovim's `g@` operator,
    which `.` always repeats, while Vim's own `zf` is left out of `.`. Neovim offers no way to keep
    the change before it.

  `z` alone is not mapped (it was through 0.2.22, reading the next key with `getcharstr()`): the
  user's mappings that start with `z` run, whatever their length, a plug-in that lists what can
  follow `z` (which-key) shows its menu, and Neovim shows the pending `z` itself (`'showcmd'`, on
  its own line since 0.3.0, as in a terminal) until the next key. `'showcmd'` is kept
  on (an `OptionSet` autocommand turns it on again, and the watcher itself does at a typed `z`,
  for the ways of turning it off that fire no `OptionSet`): without it the watcher would see nothing.
  While `z` is Neovim's own pending command, Neovim answers no request, as after `g` or `"`; what
  Eclipse sends meanwhile (folds, problems, the dirty flag) waits for the next key
  (`NeovimSession.submit`).
  Neovim keeps that text only while a UI is attached, so the watcher is tested through a session
  (`NeovimFoldsIntegrationTest`), not in `fold_keys_spec.lua`.
- **`:fold`** (with its abbreviations and ranges): a built-in command cannot be mapped, but every
  `:` line already passes through `HOST_COMMANDS`' `CmdlineLeavePre`, which parses it with
  `nvim_parse_cmd`. The catch is a hook, not a rule in the Java table of host commands: that table
  lists the commands Eclipse carries out by name, and `:fold` is caught only in mirrored buffers,
  which only Lua knows. So `HOST_COMMANDS` offers
  `package.loaded['neovim4eclipse.host_commands'].translate(name, fn)`, and the fold module registers
  `fold` there (so `FOLDS` runs after `HOST_COMMANDS`). In a buffer with `b:neovim4eclipse_folds`
  `fn` returns a function (the form `{ run = fn }`), which Neovim runs instead of the command: it
  sends the range to Eclipse as `zf` does. Like every line the gate takes, `:fold` must stand alone
  on its line: `:10,12fold | let x = 1` is refused whole, and `x` is not set. Elsewhere (an editor
  that cannot fold, or the opt-out) `fn` returns nothing and Neovim runs its own command. Like the
  other host commands this works for typed lines, mappings' `:fold<CR>`, macros and `:normal`, not
  for `vim.cmd.fold()` from Lua. Catching that too (the snapshot spotting folds that are not
  Eclipse's and resending Eclipse's set) would let the stray fold flash first and cost code for a
  rare case.
- `:foldopen`, `:foldclose`, `:folddoopen` and `:folddoclosed` stay Neovim's: they open, close or
  use folds and need nothing special. `'foldclose'` should work too, but is not tested.

### 3.6 The opt-out, read once

- **When:** `LuaScripts.FOLDS` is one script for both the module and the opt-out. The session runs
  it once while it starts, right after `LuaScripts.SETUP` (so after `init.lua`). It reads
  `vim.g.neovim4eclipse_folds` and, when folding is on, installs the fold module; it returns whether
  folding is on. Session start already runs off the UI thread and already waits for Neovim, so this
  adds no wait anywhere else. The answer is kept in a final field, `FoldsPort.foldsEnabled()`
  (implemented by `NeovimSession`). `0` and `false` (`v:false`) mean off, as for
  `neovim4eclipse_ide_keys`; anything else, including not set, means on.
- **What off skips, all of it:**
  - the controller creates no `FoldMirror`, so no annotation-model or projection listener is added
    and nothing is sent at attach, on a reconcile or on a buffer switch;
  - `SET_FOLDS` is never sent, so no window option, fold, extmark, buffer variable or mapping is
    set, and editors that cannot fold do not get `nofoldenable` either;
  - the snapshot's fold flag is `"0"`, so Neovim reads no fold state after a key;
  - with no fold module, the `:fold` hook is never registered: `:fold` is Neovim's;
  - `StyledTextCaret` reveals every hidden offset, since there is no caption lookup.

  What remains is one flag test per key on each side.
- **Why not check the variable in Lua each time:** that kept a Neovim call per fold change and an
  Eclipse listener per editor even when the user had said no. Reading it once is cheaper and also
  makes the behavior stable for the life of the session. The cost (a change needs a Neovim restart)
  is the same as for `neovim4eclipse_ide_keys`, whose mappings are also made once at start.

## 4. Implementation, by layer

1. **`util/FoldRegions`** (pure, `tests/unit`):
   - from `(firstLine, lastLine, collapsed)` triples to the sorted, filtered list of section 3.1
     (`forNeovim`: filtering, merging, sorting; crossing regions dropped, X14);
   - from the snapshot's closed ids, the previous ones and the nesting to "collapse these, expand
     those", leaving folds inside a closed one alone (`stateChange`, 3.2).
2. **`core`**:
   - `LuaScripts.FOLDS`: the opt-out and the module `package.loaded['neovim4eclipse.folds']`, with
     `set` (3.1, including the handle lines and the `zn` states), `closed`, `reopen`, `watch` and
     `poll` (3.2), the redraw trigger (`poll_after_redraw`, its decoration provider and the
     notice `eclipse_folds_changed`, 3.2), the fold keys' mappings and key watcher and the `:fold`
     hook, which send `eclipse_fold_command` (3.5);
   - `LuaScripts.SET_FOLDS`, which calls `set` with the list's number, the list before and each
     kept fold's index in it, and
     returns `"set"`, or `"kept"` when a kept state differs from Eclipse's; `LuaScripts.REOPEN_FOLDS`,
     which calls `reopen`; the snapshot's second argument, elements 12 and 15,
     `StateSnapshot.FOLDS` and `FOLDS_LIST`;
   - the `translate` hook in `LuaScripts.HOST_COMMANDS`, whose function form runs `:fold`'s
     replacement in Neovim;
   - `util/HandFolds` (pure, `tests/unit`): what a fold command does over the folds the editor
     holds (3.5);
   - the port `core/FoldsPort` (`foldsEnabled`, `setFoldsAsync`, `reopenFoldsAsync`,
     `add/removeFoldStateListener`, `add/removeFoldCommandListener` for the fold commands), as
     `DiagnosticsPort` is for problems, implemented by
     `NeovimSession`; the event `core/FoldState`, published through `SessionEvents` by `StateSync`
     after a key, after a reopen, after a send whose kept state differs from Eclipse's, and after
     the redraw trigger's notice (`NotificationBridge` to `NeovimSession.EventSink.onFoldsChanged`),
     which read the state as a key does.

   Delete `plugins/.../target/classes` after changing a script (AGENTS.md, Pitfalls).
3. **`editor/FoldMirror`** (SWT and JFace only, `tests/swt`):
   - holds the viewer's `ProjectionAnnotationModel`, the list last sent, and the id-to-annotation
     map;
   - listens to the annotation model and to `IProjectionListener` (folding turned on or off);
   - applies Neovim's state with the no-echo flag;
   - holds sends while Eclipse types (`hold`, `resume`, 3.4);
   - reads back each fold it collapsed and has Neovim reopen the ones Eclipse ignored, through a
     `Reopener` (3.2), keeping the indexes whose reopen is on its way (`reopening`) and those held
     while Eclipse types (`heldReopens`);
   - marks the folds that keep Neovim's state, those Eclipse has not changed since the last report
     it applied (`agreed`, 3.2), with their index in the list before;
   - leaves alone, in a report, a fold Eclipse changed since Neovim last heard it (`told`, 3.2);
   - sends a list Neovim skipped again, once, at the first report about an older list
     (`skippedList`, 3.2);
   - answers "caption offset of the closed fold at this document offset, or -1"
     (`captionOffset`), and the start of the line after that fold (`afterFoldOffset`, for a
     selection's later end), for the caret code;
   - tries a collapse Eclipse refused once more through `FoldPaintGate` (3.2).

   It has no session types: it gets a `Sender` that sends the folds with their list's number (and
   hears when Neovim skipped them) and a `Reopener` that reopens them, and the controller filters
   `FoldState` by buffer, so `tests/swt` compiles it with only `core/UiExecutor`. The
   `ProjectionViewer` comes from `viewerOf(editor)`, as `WidgetOffsets` gets its viewer.
4. **`NeovimEditorController`**: when `foldsEnabled()`, creates the mirror at attach (its
   reopener is `reopenFoldsAsync` for the editor's buffer), sends the
   folds after the push (`sendFolds`) and disposes the mirror at detach. It routes the fold-state
   listener to the mirror (`onFolds`, inside `CaretSync.runAsFromNeovim`), then the caret, and hands
   the caption lookup to `StyledTextCaret`. When folding is off, none of this is created.

## 5. Tests

- **`tests/unit`**:
  - `FoldRegionsTest`: sorting (same start line: longer first), nesting, ranges under two lines,
    duplicates, crossing regions (X14), the state diff, "unknown" inner folds under a closed
    one, and the folds a report shows the same on both sides (`agreedAfter`);
  - `StateSnapshotTest`: the fold element, and a short list giving no closed folds.
- **Lua, in `tests/unit/src/test/lua/`** (headless Neovim, no Java session; one spec per file of the
  module: `folds_spec.lua` the mirror, `fold_redraw_spec.lua` the redraw trigger, `fold_keys_spec.lua`
  the fold keys and the table of contexts; `folds_helpers.lua` what they share):
  - `set` makes the right levels for nested folds and folds sharing a first line (X3), closes
    exactly the collapsed ones, inner and outer, on their handle lines (an open inner fold at the
    start, at the end, covering everything), and keeps the cursor and view;
  - an editor that cannot fold (`folding` false) gets `nofoldenable` and its marks, variable and
    mappings cleared; one that folds but has no fold yet is mirrored, and its `zf` goes to Eclipse;
  - a global `foldmethod=indent` is replaced, window-local;
  - the old folds are deleted without leaving insert mode (`:noautocmd normal! zE`);
  - `watch` calls back, and fires `User Neovim4EclipseFolds`, only when the closed list changes
    (two keys that change nothing: no call);
  - `zn`, a resend, then `zi`: the same folds closed as before (3.2); a fold sent collapsed during
    `zn` is told back, a new one closed for `zi`; after `zn`, `zf`, `zF` and `{Visual}zf` turn folding on,
    `:fold`, `zd` and `zE` do not (also through the key watcher, `NeovimFoldsIntegrationTest`;
    in Eclipse, `FoldingEndToEndTest`);
  - the redraw trigger (`poll_after_redraw`, called as its scheduled callback runs: headless Neovim
    draws nothing): a fold closed without a key is told once, with the buffer and no state; a
    change a key's snapshot reported is not told again; a buffer whose folds are not mirrored
    tells nothing, nor does a first poll with nothing closed (3.2). `NotificationBridgeTest`: the
    notice reaches the session as a bare request; `StateSyncTest`: a notice a later snapshot covers
    is not read again, one that arrived while the snapshot was out is;
  - `REOPEN_FOLDS` opens only the listed folds, one level (after `zM` the methods in a reopened
    class stay closed; listed together with a fold inside it, still one level), leaves a listed
    fold alone that is open, inside a closed fold or unknown, does nothing during `zn`, for
    another buffer or into a list the buffer no longer has, and leaves insert mode alone (3.2);
  - the snapshot's list number: the last list set, -1 with none or with folding turned off;
  - `SET_FOLDS` returns `"set"` when it set the folds and nothing when it skipped them; a method
    closed in Neovim and kept stays closed (`"kept"`), also when Eclipse now ends it a line
    earlier or its last line was deleted (read by index), a new fold takes Eclipse's
    state, and a fold not kept takes Eclipse's;
    with another list in the buffer than the one before, a kept state is matched by lines, a closed
    fold by Neovim's own lines (the right one after `dd` on its last line, with two folds sharing
    its first line); during
    `zn` a kept state is not reported as differing;
  - the snapshot's element: outermost closed ids only; empty with `zn`; the same ids back with `zi`;
    the right id when two folds start on one line, also after the inner one's last line was
    deleted (their ends far apart: section 7); a fold whose last line was deleted is named when closed, and reopened;
  - **The fold commands in every context**: one table, `CONTEXTS`, of the hand-fold commands
    (`zf`, `zF`, `zd`, `zD`, `zE`, `:fold`, normal and visual) in each context where Neovim's state
    differs (plain, a macro, `:normal`, `Ctrl-O` in insert mode, `zn`, a closed fold, a search
    motion, a user's `'operatorfunc'`, an editor with no fold yet, one that cannot fold; not every
    pair, each pair that takes another path through the code), every row
    checked against the same five rules: exactly the commands listed reach Eclipse, and no command
    for it to run; Neovim's folds stay as they were; Neovim is in the mode the keys leave it in
    (insert mode after `Ctrl-O`); the user's `'operatorfunc'` is theirs as soon as the keys are done
    (a macro has no `SafeState` between its keys); E490 at once, before any `SafeState`, only where
    Neovim's copy shows no fold, in normal mode with folding on. Rows marked `gap` pin the documented limits: there Neovim's folds must change.
    `NeovimFoldsIntegrationTest.everyFoldKeyAfterAPendingZInEveryContextKeepsTheRules` checks the
    keys typed apart (the key watcher needs a UI) over the contexts that route sees (no macro or
    `:normal`: the watcher acts only on typed keys), with the same rules except the parts only
    the spec can see: no command for Eclipse to run, and `'operatorfunc'` back and E490 given
    before any `SafeState` (typed keys always end in one). A case found later goes
    into a table, as a row: the tables are the list of what was thought of, and a review checks
    them, not the code paths. The other `zf`/`zd` specs check what a row cannot: the cursor after
    a visual key, `gv`, a macro's later keys, `.`, `:fold` beside another command;
  - `HandFoldsTest` (`tests/unit`): `zf` grows over a fold it would cross and makes none of one
    line; `zd` takes the outermost closed fold, else the innermost, and deletes only a hand fold;
    `zD`, `{Visual}zd` (one level), `{Visual}zD`, `zE` and their messages; `FoldMirrorTest`
    (`tests/swt`): `zf` adds a collapsed `HandFold` that is sent, `zd` and `zE` remove only hand
    folds, a hand fold whose lines are deleted is no longer sent;
- **`tests/unit -Pintegration`, `HandFoldsVimIntegrationTest`**: Vim as the reference for
  `HandFolds.decide`. 3,000 random cases (ten fixed seeds, so a failure repeats; about 2,800
  compared), each a nested set of hand folds, opened one by one as `set` opens them, all open or one
  or two closed (apart, or one inside the other), and one command (`:fold`, `zd`, `zD`, `zE`,
  `{Visual}zd`, `{Visual}zD`) run in Neovim's own code: the folds Neovim has after it, and whether
  it gave E490, must be what `decide` leaves. It answers "does this match Vim?" for the cases no one
  listed (a fold grown over several it crosses, the fold `zd` takes beside a closed one, a visual
  walk over nested folds). Left out, as deliberate differences: two folds over the same lines
  (Neovim nests them; Eclipse shows them as one fold, which `zd` deletes whole); and folds that
  follow `'foldlevel'` after a change of it (`zR`, `zr`, `zm`, `:set foldlevel`), where Neovim's
  delete walk does not reset the depth it counts from one fold to the next, so that a visual `zd`
  over several folds may take an outer one (two folds side by side inside a third: the outer one for
  the second; fold.c, `deleteFold`). Eclipse's own folds and folds of one line are left to
  `HandFoldsTest`;
- **`tests/unit -Pintegration`, `NeovimFoldsIntegrationTest`**: real Neovim through the session,
  keys sent with `nvim_input` (only what needs the session or `nvim_input`'s main-loop behavior):
  - `zc`, `zo`, `za`, `zM`, `zR` change the snapshot's closed list;
  - folds for a buffer the window does not show are reported skipped, and Neovim keeps its list;
  - a kept state that differs from Eclipse's is heard at once, with the new list's number, and no
    report contradicts Eclipse's state when one agrees; a fold closed without a key is heard once,
    and so is a key's fold change (the notice and the key's snapshot read it once);
  - a reopen opens one level, the closed folds it shows are heard (with the list's number) before
    its callback runs, and a reopen into another list or for a buffer Neovim does not have changes
    nothing and still runs the callback;
  - a push that changes the buffer is heard, an equal one is not; a reload after a plug-in's
    `:bunload` is heard for the editor's buffer only, and the unload took the list number;
  - `j` steps over a closed fold; `/` into one opens it; `foldopen=all` makes `j` open it (X5);
  - edits above a fold move it; the folds survive a buffer switch;
  - a slowly typed `zE` goes to Eclipse (`aSlowZEGoesToEclipseToo`); a fold key after Neovim's own
    pending `z` is sent with its count and lines, in visual mode and after `Ctrl-O` too (`zf`
    starting its operator there, no `g@` typed as text); and a pending `z` shows in the status
    bar (`aPendingZIsShownInTheStatusBar`);
  - the opt-out: `foldsEnabled()` is false for `0`, `false` and `v:false` and true when unset; with
    it off, a buffer with a global `foldmethod=indent` keeps the user's folds, and the snapshot's
    fold element is empty.
- **`tests/swt`**: `FoldMirrorTest` on a `ProjectionViewer` as in `WidgetOffsetsTest`: the regions
  sent, a collapse from Eclipse's side sent again and Neovim's state not echoed, a collapse Eclipse
  ignores reopened in Neovim by its index alone; a report about an older list dropped, and a list
  Neovim skipped sent again, once (not after a send that was not skipped, nor for a skip of a list
  a newer one replaced), a fold collapsed in Eclipse meanwhile taking Eclipse's state; the folds
  that keep Neovim's state: none at a mirror's first send, those Eclipse has not changed since the
  last report, not one Eclipse collapsed (nor collapsed and expanded again), not a new one, not
  one inside a reported closed fold nor a refused collapse, and a state from Neovim agreed once
  applied; each kept fold named by its index in the list before; a report not undoing a collapse
  Neovim has not heard yet (sent held while Eclipse typed); none kept in a send after a push, also
  one held while Eclipse typed (a report dropped while it is held), and kept again once a report
  agrees; asked for once while on its way, and again once
  over even with no report (a dropped reopen); an older list's reopen not freeing the new list's;
  at resume when Eclipse typed, not while it types again, and not at all when a whole send was
  held (3.2); folds inside a closed one keeping Eclipse's state, the caption lookup (the outermost collapsed fold gives the
  caption) and the line after a fold, projection turned off and on, the caret going to the caption
  without unfolding, a selection whose later end is in a closed fold running to the line after it,
  also when that line is hidden in the next fold or the fold ends the document (3.3), and a fold
  behind a paint gate collapsing without a reopen (3.2). `FoldPaintGateTest`: a fold of two lines
  opened, one of one line still refused.
- **UI test, `-Pui`, `FoldingEndToEndTest`**, with a test editor that folds without Java tooling:
  `TestFoldingEditor` in the test fragment, for `*.fold` files, whose brace blocks are its folds.
  It covers `zc` (and `j` stepping over the fold), `zo`, a fold collapsed in Eclipse (through
  `org.eclipse.ui.edit.text.folding.collapse`) closing in Neovim, `zM` then `zo` showing the
  methods as they were, `Ctrl-E` stepping the top line over a closed fold, a fold a timer closed
  collapsing in Eclipse with no key and a selection that grew when a fold arrived reaching Eclipse
  with no key (the redraw trigger, 3.2), `zf` making a fold collapsed in both with the caret on it,
  `zd` deleting it and refusing the editor's own with its message
  and making no fold, an editor that cannot fold turning Neovim's folding off, and `zM` in a long
  `.txt` file in the Generic Editor collapsing both folds in both, the one far below the screen
  through its paint gate (3.2), `V` onto a closed fold selecting its lines in Eclipse, the fold
  still collapsed (3.3), and folds Eclipse changes while
  `q:` is open reaching Neovim once it is closed (`zc` then followed), and `zc` typed in the same
  UI turn as a reconcile staying closed in both, and `zc` on a Generic Editor fold whose last line
  was deleted (`dd`) collapsing it in Eclipse, and a plug-in's `:edit!` keeping the folds and their
  states in Neovim (`aPluginsEditBangKeepsTheFoldsInNeovim`), also behind another editor
  (`aFoldCollapsedInAnEditorReloadedBehindAnotherStaysCollapsed`). There is no UI
  test of the opt-out: the UI tests share one Neovim, started without it;
  `NeovimFoldsIntegrationTest` covers it.
- **`-PuiHeavyJava`, `JavaEditorEndToEndTest`:** `zMAndZRFoldAndUnfoldEverything`,
  `zcOnAMethodWithJavadocPutsTheCaretOnItsSignature`,
  `zcInTheBodyOfAMethodWithJavadocAndZoReopensIt`, `aMethodTypedInInsertModeStaysAndBecomesAFold`,
  `oAboveAFoldedHeaderCommentTypesOnTheNewLine`,
  `aMethodWhoseClosingLineEclipseReplacedKeepsItsFoldInNeovim`; and for `'foldopen'`,
  `movingIntoFoldedImportsLeavesThemFoldedWithTheCaretOnTheirCaption` (`4G` into closed imports;
  `jump` is not in the default) and `withFoldopenAllMovingIntoFoldedImportsUnfoldsThem`.

All waits use `TestWait`; "nothing more arrived" uses `NeovimBarrier.pass`. Nothing here needs
`timeoutReliant`.

## 6. Bugs found by hand, and their fixes

Each of these was found by trying the feature; docs/ARCHITECTURE.md, "Folding: the workarounds,
and why", lists them all with the code and the test that holds each.

- **Mappings of `zf`, `zd`, `zE` are not enough.** Neovim waits only `'timeoutlen'` (1000 ms by
  default, or the user's) for a mapping's second key; typed more slowly, `zE` was Neovim's own and
  deleted every fold, after which `zc` said `E490: No fold found`. Test:
  `NeovimFoldsIntegrationTest.aSlowZEGoesToEclipseToo`, which failed with the two-key mappings alone.
  The first cure was a mapping of `z` alone that read the next key itself, without a time limit.
  It held, but it took `z` away from everything else: a user's mapping of `z` and two more keys
  never ran, and which-key, which leaves a key alone that is mapped already, showed no menu for
  `z`. Two simpler cures do not work: a mapping of `z` that hands a lone `z` on to a listener
  (which-key takes the buffer's `z` for a finished mapping, feeds it again and stops itself with
  "Recursion detected"), and the two-key mappings alone with which-key doing the waiting (its
  trigger is not always installed, and then `z` is Neovim's again). The key watcher of 3.5 asks
  Neovim what is pending at the moment the key arrives, so it depends on no timing and on no
  other plug-in.
- **Old folds are deleted with `:noautocmd normal! zE`.** Folds can be sent while Neovim is in
  insert mode, and a plain `:normal! zE` passes through normal mode and fires `ModeChanged`: the
  plug-in took insert mode as ended and a typed method went missing. Switching to
  `foldmethod=expr` and back, to avoid `:normal`, does not work in insert mode: Neovim does not
  recompute expression folds there. This, with the held sends of 3.4, is tested by
  `JavaEditorEndToEndTest.aMethodTypedInInsertModeStaysAndBecomesAFold`, which failed before the
  fix.
- **Collapsing moves the caret.** `zc` in a method's body collapsed it in Eclipse, whose widget moved
  its caret below the fold, and that move reached Neovim as the user's. Neovim's fold changes are
  applied inside `CaretSync.runAsFromNeovim`
  (`JavaEditorEndToEndTest.zcInTheBodyOfAMethodWithJavadocAndZoReopensIt`).
- **The Generic Editor ignored collapses** (3.2), found when testing with Eclipse 4.36 (2025-06)
  and newer, where `.txt` files open in it: `zc` right after opening a file sometimes left the fold
  closed in Neovim and open in Eclipse. Now the fold opens again in Neovim. A first cure resent every
  fold with Eclipse's states, which also opened the folds hidden inside a closed one (`zM`, then
  `zo` showed them open); `REOPEN_FOLDS` opens only the ignored folds.
  `FoldMirrorTest.aCollapseEclipseIgnoresIsReopenedInNeovimAlone`
  and the end-to-end `zM` test (then expecting the far fold open in both) failed before the fix.
  Since, a refused fold is first painted out of sight and collapsed again (`FoldPaintGate`, 3.2),
  so the reopen is left for a fold still refused.
- **Folds before the cursor** (3.2): the session reports folds before the cursor, so a caret is not
  placed in a fold Eclipse still shows collapsed.
- **An Eclipse caret glitch, left alone:** now and then, right after a fold opens or closes, the
  caret is not drawn until it moves (normal mode, Linux, XFCE on X11). It happens the same with
  `Ctrl+Numpad` in Eclipse mode and in an Eclipse without the plug-in, so it is SWT's or the
  platform's (likely the caret's blink state across the viewer's redraw). Hiding and showing the
  caret after each fold change was rejected: it would only cover Neovim mode. The user guide notes it ("Folding").

## 7. Checked on the supported Eclipses, and not checked

Checked on Eclipse 2024-12 (`jface.text` 3.26.0, `jdt.ui` 3.33.200), the oldest supported, and
2026-12 (3.32.0, 3.40.0), Java editor, Neovim 0.12.7:

- **The projection API and JDT's positions:** every Java fold is a `JavaElementPosition` or a
  `CommentPosition`, both `IProjectionPosition`s with a caption; collapsing a method (lines 13-20)
  hid exactly its 7 lines below the caption, and Neovim showed the same levels and closed folds.
  2026-12 also folds the top-level class, which 2024-12 does not (one level more everywhere).
- **X7, undo:** after `dd` on a closed method and `u`, JDT made the region again expanded, and
  Neovim had it open (section 2).
- **`VisualSelectionView` and `BlockOverlay` over a closed fold** (3.3): `v`, `V` and `Ctrl-V`
  onto and past a closed method left it collapsed in both; the block overlay drew without an
  error. `V` onto the fold selects its lines in Eclipse too, since a selection's later end goes to
  the line after the fold; Toggle Comment, Copy and Shift Right then act on the same lines as Neovim
  (3.3). Javadoc folds and annotated methods hide their first line under the caption: a selection
  starting or ending at their caption still takes in, or stops before, those hidden lines.
- **Custom folding regions** (section 1): added in Eclipse 2025-06 (4.36), off by default. Turned
  on in 2026-12, `// region` ... `// endregion` became `CommentPosition` annotations, at class level
  and inside a method, and reached Neovim at the right levels. 2024-12 has none.
- **Speed** of a send in a real editor: 2,000 methods (6,008 lines, 2,000 folds) were in Neovim
  380 ms after the editor opened, and the send after an edit took 25-38 ms, with nothing logged;
  a send waits at most 5 s (`Rpc.TIMEOUT_SEC`). Headless: recreating every fold takes 0.4 ms for
  200 (X8) and 5.8 ms for 4,020; reading Neovim's states for the folds it keeps (3.2) adds up to
  12 ms for 4,020 all closed.
- **The redraw trigger, X12** (3.2): cheap enough, and it sees a timer's fold change (section 2).
  Built: a fold a `vim.defer_fn` timer closed collapsed in Eclipse with no key, and a selection
  that grew when a fold arrived reached Eclipse (2024-12; `FoldingEndToEndTest`).
- **The Generic Editor's language-server folds** (2026-12 only, LSP4E 0.20.1, which is not in the
  Eclipse SDK; a test language server folding between braces, no TM4E): folds that arrived 2 s
  after the file opened reached Neovim within 50 ms of Eclipse; a collapsed fold stayed collapsed
  in both through a line typed into another fold (the edit moved that fold's end; the reconcile
  found every fold where the edit had moved it, so LSP4E kept its annotations and nothing was
  sent); twelve braced blocks typed in one insert gave 15
  folds, the same in both 0.7 s after `Esc`, from two sends. LSP4E's fold annotation ignores a
  collapse until the ruler has painted it, as the Generic Editor's own does (`FoldMirror`, "Folds
  Eclipse refuses"): a `zc` typed in the moment between the folds' arrival and that paint did
  nothing in one run of six, and the fold opened again in Neovim, the same in both. Its gate is
  the same, so the paint gate (3.2) applies to it as well; that was probed with the Generic
  Editor's own folds only.

Not checked:

- **Two folds that start on one line and whose ends moved by more than half the lines between
  them**: the closed one is taken to be the mark whose end is nearest the closed fold's, which is
  then the other one. A headless probe made it happen (the inner fold closed, its last line
  deleted, read as the outer); `v:foldlevel` in a `'foldtext'` would tell them apart, and is not
  built, since JDT made no such pair in the probes: on 2024-12 only an anonymous class with more
  members gave two folds on one line, and on 2026-12 none did.

**Folds the user creates** (`zf` making a `ProjectionAnnotation`, 3.5): probed before they were
built, a hand-added `ProjectionAnnotation` survived the reconciles of the Java editor (2024-12 and
2026-12), the Generic Editor and LSP4E, mirrored to Neovim, collapsed with `zc`, moved with edits,
and was gone once its lines were deleted.
