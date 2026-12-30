# Design note: Vim's Ctrl keys in insert mode

In insert mode Eclipse types, not Neovim, so that content assist, auto-indent, templates, linked
rename and IME keep working (docs/ARCHITECTURE.md). Neovim learns the typed text only at `Esc`,
when the plug-in replays it (`util/InsertReplay`) and pushes the document. Without more, every
`Ctrl` key would stay Eclipse's in insert mode: `Ctrl+W` would close the editor, and in Java
`Ctrl+O` would open Quick Outline, instead of Vim's *delete word* and *one normal command*.

So each letter has a separate choice for insert mode (section 1). A letter claimed there becomes a
*sync point*: the plug-in hands Eclipse's typed text to Neovim's still-open insert, then sends the
key, and Neovim does the work (section 2). The re-typing does not trigger the user's insert
mappings (section 3), and only the changed lines are pushed (section 4). Keys after which Neovim
waits for another key make Neovim drive the insert until it has that key (section 5); a few keys
map to Eclipse commands instead (section 6).

## 1. A Normal and an Insert choice per letter

*Window → Preferences → Neovim → Ctrl Keys* has one row per letter with two boxes, each with Vim's
meaning beside it, and *Select All* / *Deselect All* per column:

```
Ctrl+W  [ ] window commands: splits  [x] delete word before the cursor
```

The 26 rows are one column: two halves side by side measured 950 px, wider than the Preferences
dialog's page area.

- **Normal** is the preference `ctrlKeyNormal.<letter>`, the letter's Normal column (`util/VimCtrlKeys`
  has the defaults).
- **Insert** is `ctrlKeyInsert.<letter>`. Defaults on Windows and Linux: every letter with a Vim
  insert meaning except A, C and V, that is **W U R O T D K Q N P X Y E G H I J M** (delete word,
  delete to the insert's start, insert a register, one normal command, indent, unindent, digraph,
  insert literally, completion and its `Ctrl-X` modes, the character above and below, the undo
  break, Backspace, Tab, Enter). A, C and V stay Eclipse's (select all, copy, paste: known from
  every program, and Vim's meanings for C and V have `Esc` and `Ctrl-Q`), and so do the letters
  with no Vim insert meaning: S, Z, F, B, L (`util/VimCtrlKeys.INSERT_BY_DEFAULT` says what each
  choice costs).
- **macOS**: every letter with a Vim insert meaning, since Eclipse's own shortcuts use Cmd there.
  That includes `Ctrl+A`, `Ctrl+E` and `Ctrl+K`, although macOS text fields use them for line
  start, line end and delete to line end: in the editor they are Vim's.

### Which letters are active

The Vim key contexts are on in every mode while the editor has the focus; only the set of letters
changes. In insert and replace mode the Insert letters are active, whether Eclipse types or Neovim
drives the insert; in any other mode the Normal letters (`util/KeyContextRule.column`). A mode
switch toggles only the letters whose two choices differ, in one `deferUpdates` batch
(`editor/VimKeyContexts.apply`): 0.3 ms, against 5 to 9 ms for 23 contexts toggled one by one.

An insert *Neovim drives* (after a block-visual `I`, `A` or `c`, while recording a macro, or begun in
a plug-in's focused floating window such as a picker's prompt; Neovim reads every key) uses the Insert letters too. Neovim is in insert mode there, so a key means its
insert meaning; with the Normal letters, `Ctrl+W` ticked for insert only would close the editor in a
block-visual `I`. The editor re-checks the contexts after each key, since a key can make the insert
Neovim-driven without a mode change.

### The contexts lag the mode

The contexts follow the mode a moment after the keys. A letter ticked for Normal only, typed right
after `i`, can still come through the normal-mode binding; as a sync point it would do Vim's delete
word (`i` then `Ctrl+W` fast), though `Ctrl+W` is Eclipse's in insert mode. `KeyRouter.routeBound`
hands such a key to Eclipse: the editor switches the contexts at once and runs the command Eclipse
binds to the key (`IBindingService.getPerfectMatch`, `IHandlerService.executeCommand`). Tests:
`KeyRouterTest.aBoundKeyEclipseOwnsInInsertMode…`, UI
`aNormalModeBindingStillOnInInsertModeRunsEclipsesCommand`.

## 2. The sync point

A claimed `Ctrl` key in an insert Eclipse types, and `Esc` (below):

1. **Re-type** the text Eclipse typed since the insert began (or since the last sync point) into
   Neovim's still-open insert (section 3: no user mapping or abbreviation fires on text that was
   already typed). Then, if Eclipse's caret is inside that text's last line, move Neovim's cursor
   back over the rest inside the insert (below, "The closing bracket").
2. **Push the changed lines** to Neovim (section 4).
3. **Put Neovim's cursor** at Eclipse's caret.
4. **Send the key.** Neovim does the work: `Ctrl-W` deletes the word exactly as Vim does, `.` later
   repeats the whole insert, `Ctrl-U` still knows where the insert began, one `u` undoes it.
5. **Resume.** Neovim's change comes back as a buffer event and is applied to the document;
   `InsertTracker` starts over from there (new base, new "before" text), and Eclipse types again once
   it has the text, through the same handshake as entering insert mode
   (`StateSync.isEclipseTypingReady`). For a long document the handshake is lighter (section 4).
   A key typed in that gap (about 1 ms) goes to Neovim, and Eclipse types the next one (section 5).

Steps 1 to 4 take about 1 ms.

**In the code.** `KeyRouter` (the key binding's `routeBound`, or the editor's key listener with the
Insert filter) asks `InsertTracker.consumeSyncPoint` for a `util/InsertReplay.SyncPoint` and pauses
Eclipse's typing on the UI thread (`StateSync.pauseEclipseTyping`); `KeyInput.syncInsertThenInput`
does steps 1 to 5 on the input thread. The cursor is published after the key's buffer events and
before the handshake's sync, so the caret lands on Neovim's cursor before Eclipse types again
(cursor reports are dropped while Eclipse types).

Tests: `KeyRouterTest`, `KeyInputTest`, `InsertReplayTest` (unit), and the UI tests
`EditorEndToEndTest.ctrlWWhileEclipseTypes…` (`.` repeats the whole insert), `ctrlUWhileEclipseTypes…`
(only this insert's text) and `ctrlRWhileEclipseTypes…` (Neovim drives until it has the register).

### Esc is a sync point

`Esc` takes the same route, with `<Esc>` as its key (`KeyInput.leaveInsertMode`, which calls the
same `handOverTypedText` for steps 1 to 3). So Neovim does all of `Esc` itself, as in a terminal:
it repeats the insert for a count, runs `InsertLeave`, and puts its cursor one character left. A
count's copies come back as buffer events, as any change of Neovim's does. Example: `3i`, `hi`
typed in Eclipse, `Esc`: Neovim gets `hi` and then `<Esc>`, and the document gets `hihihi`, the
caret on the last `i`. `3A;` gives `;;;`; `2o` and `2O` open the copy's line with Neovim's own
`'autoindent'`. One `u` undoes it all, and `.` repeats it with the count.

The push comes before `<Esc>`: Eclipse's text (its auto-indent, its closing bracket) is the
insert's; only the copies are Neovim's. Text that is not one plain insertion is not re-typed: the
push makes the document right, and the count has no typed text to copy (`3o` still opens two more
empty lines, as Vim's `3o<Esc>` does).

The editor's view goes to Neovim last, once Neovim has handled the `<Esc>` (docs/design/VIEWPORT.md,
D6): its `show` drags a cursor outside the view into it, and before the `<Esc>` that would be the
insert's cursor, where Neovim's Esc would then put the copies. `<Esc>` is sent even when a step
before it failed, or Neovim would stay in insert mode with Eclipse's typing paused.

Tests: `NeovimSessionIntegrationTest.aCountedInsertIsRepeatedByNeovimsEsc`, `aCountedAppend…`,
`countedOpenLines…`, `aCountedInsertWithNothingReTyped…`; UI
`EditorEndToEndTest.aCountedInsertTypedByEclipseIsRepeatedAtEsc`.

### The closing bracket: matching mini.pairs

Eclipse closes a bracket as you type its opening one: `(` gives `()`, the caret between them. The
re-typed text is then `hi()`, with the caret before the `)`. Neovim's cursor is moved back over the
`)` with `<C-g>U<Left>` (`:help i_CTRL-G_U`, `LuaScripts.BACK_OVER`), a move that stays inside the
insert. This is done this way specifically to match mini.pairs as closely as is reasonable:
mini.pairs closes a bracket in Neovim with the same move, so Neovim's insert holds the same keys,
and a count and `.` repeat the same text. Example: `3i`, `hi(` typed in Eclipse (which adds the
`)`), `Esc`: `hi(hi(hi()))`, the cursor on the last `(`, as mini.pairs gives in a terminal Neovim.
A plain `<Left>` would drop the count and split the undo in two (Neovim 0.13: `.` repeats the
whole insert with the move, `:help ins-repeat`, but `3ihi<Left>x<Esc>` gives `hxi` once).
`MiniIntegrationTest.aCountedInsertWithEclipsesClosingBracketMatchesMiniPairs` compares the two
with the pinned mini.nvim, so a release of it that changes its own result fails there.

The move is counted in characters as Neovim counts them (`strchars`, a combining accent with its
letter), and only within the typed text's last line. Where it stops matching mini.pairs:

- **The caret on another line** than the typed text's end (Java's `{`, Enter, and the `}` Eclipse
  put on the line after): no move. Neovim's cursor is put on the caret, and a count's copies go
  there. mini.pairs leaves the insert there (`<C-o>O`), which drops the count.
- **Arrow keys** that moved Eclipse's caret back inside the typed text, on its last line, become
  the same move, which a count and `.` repeat; Neovim never sees Eclipse's arrow keys. Neovim's
  own arrow keys differ: `.` repeats them with the insert (`:help ins-repeat`), but they drop the
  count.
- **The caret moved out of the typed text on its own line** (Home, End, a click): no move, and a
  count's copies go at the caret, where Vim would drop the count. Example: `3i`, `hi`, Home, `Esc`
  puts `hihi` at the start of the line.

## 3. Re-typing without the user's insert mappings

Re-typed text would trigger the user's insert mappings and abbreviations if it were typed as keys
(`nvim_input`): with `inoremap jk <Esc>`, re-typed `jk` would end the insert half way. So the
re-typing, at a sync point and at `Esc`, is `nvim_feedkeys(text, "n", true)`, which does not remap.
It goes through `core/lua/typed_keys.lua`, which gives Neovim one letter at a time, only into an
open insert, and throws away what comes once a plug-in has ended it, so the text does not run as
Normal-mode commands, or once a plug-in has entered another buffer, whose prompt a line break would
answer. The mode is asked again before the `Ctrl` key: if the insert ended meanwhile, the key is
not sent.

This is why the start-up script does not run `imapclear` and `iabclear`: the user's insert mappings
and abbreviations stay, and so do Neovim's own defaults (`Ctrl-W` and `Ctrl-U` start a new undo
step).

`InsertReplay` chunks raw text, not key notation: feedkeys does not read `<lt>`; a tab stays a tab.
A line break is Enter (`\r`) and then `0 Ctrl-D` (`:help i_0_CTRL-D`, `InsertReplay.ENTER`), which
deletes the indent Neovim gave the new line; the indent Eclipse typed follows as text. Neovim records
these keys for a count and `.`, and each copy types them again with Neovim's own indent options: with
Enter alone, Neovim's `'autoindent'` and Eclipse's indent added up, and each copy was indented
further. Example: `3A`, Enter (Eclipse indents 4) and `bar` after `    foo` gave `bar` at 4, 8 and 12
columns; now at 4 each time (`NeovimSessionIntegrationTest.aCountedInsertWithALineBreakKeeps…`).

**Known limit:** `Ctrl-D` sets the indent of the whole line, so with `'noautoindent'` an Enter in
the middle of a line also deletes the leading spaces of the text it moves down, in a count's copies
and in `.`. Example: `foo  baz` (two spaces), the caret after `foo`, `2i`, Enter, `x`, `Esc` gives
the lines `x` and `xbaz` where Vim gives `x` and `x  baz`. The first insert is right (the push).
With `'autoindent'` (Neovim's default) Vim's own Enter deletes those spaces too, so the result is
Vim's. Plain Enter for that line break would bring back the double indent with `'autoindent'`, and
`Ctrl-U` instead of `0 Ctrl-D` joins the line with the one above when there is no indent to delete
(`foo  baz` became `fooxx  baz`); both were tried.

Checked in `NeovimSessionIntegrationTest`: with `inoremap jk <Esc>` and `iabbrev teh the`, the
re-typed ` teh jk` stays as typed, `.` repeats it so, and `teh ` typed in Neovim itself still
expands; a user's `inoremap <C-u> <C-u>U` applies to a sync point's key.

## 4. Pushing only the changed lines

At `Esc` and at a sync point the document goes to Neovim. Reading Neovim's whole buffer to diff it
costs 0.3 ms at 1k lines, 3 ms at 10k and 19 to 22 ms at 100k, so long documents push only the
lines that changed.

`util/ChangedLines` keeps two numbers: the lines at the start and at the end of the document that
no change has touched since Neovim's buffer last equaled it. Counted from their own end, they stay
true whatever later edits do elsewhere, so each change only lowers them (`BufferSynchronizer`
records every change, Neovim's applied ones too: that only widens the range).
`BufferSynchronizer.pushChangedLinesToNeovim` reads that range and clears it in one step on the UI
thread, then `NeovimSession.setBufferRegion` has one script (`LuaScripts.SET_LINES_MARKED`) read the
same range of Neovim's buffer, counted from its end, and replace the lines that differ, nothing when
they are equal; a range that is not in the buffer is not written, and the whole document is pushed.

The whole document is pushed instead when the last line may have changed (its final line break may
have come or gone), before the first push, after a failed push, and when a Neovim change did not
reach the document (not listening, an error, a skipped full sync): then the lines could differ
anywhere.

**Documents up to `ChangedLines.COMPARE_WHOLE_UP_TO_LINES` (20,000 lines, raised from 10,000 after
measuring) are compared whole**, at about 0.32 ms per 1,000 lines: the whole comparison is also a safety net, since whatever differed, anywhere, is
repaired at the next `Esc`. A repair is no longer silent: when the comparison finds a line no
recorded change explains (`ChangedLines.Known.firstUnexplained`: one outside the two unchanged
counts), `sync/TextRepairs` reports it: a WARNING in the Error Log for the document's first,
`FINE` after; the UI tests fail on either.
Only longer documents push the changed lines. The same limit chooses the
handshake after a sync point's key (section 2, step 5): a full sync for a short document; for a long
one only a marker change (`BufferChange.marker`) that lets Eclipse type once the key's own line
events are applied, without reading Neovim's whole buffer per `Ctrl` key.

**The risk is a silent divergence**, and the fall-backs above are for it. One remains, in long
documents: a change Neovim makes by itself outside the typed lines while the typed text is re-typed
(an autocommand of the user's on `InsertCharPre`, say) is not seen by the push, and stays until a
whole-document push. Re-typing happens at the typed place, so such an autocommand would have to
edit far from the cursor.

## 5. Keys Neovim waits after, and the hand-back to Eclipse

After `Ctrl-R`, `Ctrl-K`, `Ctrl-V`, `Ctrl-Q`, `Ctrl-G` and `Ctrl-\` Neovim is blocked waiting for
the next key and answers only `nvim_get_mode` and `nvim_input` (an `exec_lua` barrier hangs). So
the insert is Neovim-driven from there, as after a block-visual `I` or while recording: every
following key goes to Neovim.

Once Neovim has the key it waited for and is in plain insert mode again (`Ctrl-R a` inserted
register `a`; `Ctrl-K e:` made `ë`), typing goes back to Eclipse with the insert-start handshake
(section 2, step 5): a full sync, and Eclipse types once the editor applied it, so content assist
works again. `.` still repeats the whole insert: Neovim's insert never ended. Only such an insert is
handed back; a block-visual `I` or a recording stays Neovim's until `Esc`.

**Keys in flight.** Keys typed meanwhile go to Neovim in order, and one queued after the sync was
read would land among Eclipse's typing. So `KeyInput` counts queued keys against taken ones: the
hand-back starts only when none waits, and the editor calls it off on applying the sync if one was
queued since (the next key retries). Tests: `KeyInputTest` (`onceNeovimHasTheKeyItWaitedFor…`, the
queue cases), UI `ctrlRWhileEclipseTypesInsertsARegisterThenEclipseTypesAgain`.

The insert-start handshake makes the same check. Keys can wait behind the key that enters insert
mode: `ihello<Esc>ibye` typed fast sends the second `i` and `bye` to Neovim, queued behind the
leave, and the mode change ends the Neovim-driven insert they were sent in (`ibye` typed fast in
Normal mode is the same: the keys are routed before Neovim reports the insert). If any key waits
when the editor applies the insert's sync, Eclipse does not type yet: the insert becomes
Neovim-driven, and the last waiting key hands it back (`KeyInput.noKeyWaitsAfter`;
`KeyInputTest.anInsertEnteredWhileKeysWait…`, `NeovimSessionIntegrationTest.anInsertEnteredWhileKeysWait…`).

The same hand-back covers a key typed in the millisecond before Eclipse has Neovim's text, at an
insert's start or after a sync point (`KeyRouter` → `driveInsertFromNeovim`): it goes to Neovim, and
Eclipse types the next one, rather than Neovim typing the rest of the insert
(`KeyInputTest.aKeyTypedBeforeEclipseMayType…`; block-visual and recording inserts are not handed
back, `anInsertFromBlockwiseVisual…`, `anInsertWhileRecording…`).

## 6. Ctrl-O, Ctrl-C, and the completion keys

- **`Ctrl-O`**: Neovim goes to `niI`, runs one normal command, and comes back to insert; the
  insert-start sync hands typing back to Eclipse.
- **`Ctrl-C`**: offered, off by default (copy) except on macOS. When ticked, `KeyRouter` ends the
  insert by the route `Esc` takes (the typed text handed over, so `.` repeats it), with Neovim's own `<C-c>` as
  the key instead of `<Esc>`. So it is Neovim's `Ctrl-C` as in a terminal: since Neovim 0.13 it
  ends the insert as `Esc` does, with a count's copies (`3ihi`, Ctrl-C leaves `hihihi`) and
  `InsertLeave`, where Vim's (`:help i_CTRL-C`) and Neovim's before drop both; `.` repeats with
  the count. A user's `<C-c>` mapping applies, as in a terminal. Probed on Neovim 0.12:
  `nvim_input('<C-c>')` leaves insert mode, fires `ModeChanged` (the editor's insert ends on it),
  and prints nothing. As in Vim, it also interrupts what Neovim is running then, where that
  code checks for an interrupt (a `system()` call). So `KeyInput` sends it only once Neovim is
  about to wait for a key after the hand-over (`awaitIdleBeforeCtrlC`; no fixed wait): the
  hand-over's cursor move starts `CursorMovedI` after Neovim answered the move, and a `<C-c>` sent
  at once interrupted a user's busy handler there instead of ending the insert. Probed on Neovim
  0.12.7, with a handler the move started:

  | Handler | `<C-c>` at once | after a request's answer | after `SafeState` |
  |---|---|---|---|
  | Vimscript loop, `system()` | handler cut short ("Keyboard interrupt"), count's copies made | handler ends, one copy | same |
  | `:sleep`, `vim.wait()` | handler cut short, or the key used up; insert stays open | the same: answered at once, mid-handler | handler ends, one copy |
  | a timer or `vim.schedule` callback it queued, with `:sleep`, `vim.wait()` | callback cut short, or the key used up; insert stays open | the same: answered before the callback runs | callback ends, one copy |
  | `vim.defer_fn` (50 ms) | runs after the insert ended | same | same: `SafeState` comes before the timer |
  | `input()`, `confirm()` | the prompt is cancelled | same | not waited for (mode `c`, `r?`): cancelled at once |
  | `getchar()` | the handler gets the key | same | after the waits run out (below): `SafeState` waits for a key |

  A request alone covers the first row: Neovim answers it after such a handler. `:sleep` and
  `vim.wait()` handle queued work themselves, so Neovim answers in the middle of them; a queued
  callback has not started when Neovim answers. So in a plain insert (`i`, `R`, `Rv`)
  `LuaScripts.SAFE_STATE_NOTICE` always arranges one `eclipse_safe_state` notice at the next
  `SafeState`, and the `<C-c>` waits for it, up to a request's time (5 s, after the 5 s the answer
  may take), then goes all the same. When Neovim was idle the notice follows the answer within
  about a millisecond (`i`, `3i`, `R`, `3R`, `gR`, with and without a UI), so it is arranged
  whether or not `state()` shows a handler running: a queued callback shows none (the third
  row). Not waited for: work set to run later (`vim.defer_fn`), which runs once the
  insert has ended; and nothing when `'eventignore'` ignores `SafeState`, where the notice would
  never come and every `<C-c>` would wait out the 5 s (Neovim's own rule decides: a test
  autocommand is fired alone in its group, so `all,-SafeState` still waits). Nor is a handler's
  prompt waited for: in `input()` or `confirm()` Neovim's mode is no longer the insert's (`i`,
  `R`, `Rv`), and the `<C-c>` goes at once and cancels it, as in a terminal. Nor a completion
  (`ic`, `Rc`): Neovim sends no `SafeState` while one is active. A `getchar()` cannot be
  told from a `:sleep` (mode `i`, `x` in `state()`, `nvim_get_mode().blocking` false, with or
  without a UI attached), so it gets the `<C-c>` only after the wait runs out. The text stays the
  same in Eclipse and Neovim in every case: the editor follows the mode Neovim reports.

  The hand-over itself waits for the same notice, at `Esc` and every `Ctrl` key, between the re-typing and
  the push (`KeyInput.awaitTextTaken`): text that a handler holds up until after the push would be there
  twice. It waits up to five times 5 s, asking every second, while the text is still in Neovim's typeahead
  (`state('m')` is not empty; a key that does nothing, fed behind the text, keeps it so until the last letter is in the
  buffer). Once it is not, a handler may still run (`TextChangedI`), and the push and the key would come in
  its middle, so the notice is waited for then too, but 2 s at most. That limit is for a handler that calls
  `getchar()` at every cursor move: Neovim never comes to wait for a key itself, and each `Esc` takes those
  2 s (`<C-c>` 5 s more, and a handler that waits before its `getchar()` that wait and up to 1 s more). A terminal has no such wait, but there the handler takes the user's next key.
- **`Ctrl-N` / `Ctrl-P`**: Neovim's own completion, with its list drawn at the word
  (docs/ARCHITECTURE.md, "Completion: Neovim completes and draws its popup menu"). On by default on every system.
  - The key is a sync point (`KeyRouter.completeInNeovim`), after which Neovim types the insert
    until its mode is no longer a completing one (`ic`, `ix`); the section 5 hand-back then
    returns typing to Eclipse (`KeyInput.mayHandBack`). The character that ends a completion is
    therefore typed by Neovim, and Eclipse's typing helpers skip it.
  - Why Eclipse does not type that character: the key is decided on the UI thread at once
    (`KeyInterceptor.verifyKey` sets `event.doit`), and cannot wait for Neovim to end the
    completion first. Letting Eclipse type it immediately, with Neovim told to stop behind it,
    needs the completed word to be in the document already; a key typed before that would land
    in the wrong place. It is the rule of section 5: a key typed before Eclipse has Neovim's text
    goes to Neovim.
  - While Neovim completes, every `Ctrl` letter's context is on (`KeyContextRule.toNeovim`), so
    `Ctrl-Y` and `Ctrl-E` reach Neovim though the Ctrl Keys page gives them to Eclipse.
  - `Ctrl-X` is a one-key prefix in `KeyRouter`: `Ctrl-O` then runs Eclipse's Content Assist,
    another `Ctrl` letter is sent to Neovim with it (`<C-x><C-l>`), any other key is handled as
    usual. A pending `Ctrl-X` ends at any command other than the plug-in's own key commands
    (`editor/OtherCommandWatch`).
- **No switch to Eclipse's Word Completion** since 0.3.0. Before, `vim.g.neovim4eclipse_completion_menu = 0`
  turned the plug-in's own list off and made `Ctrl-N` / `Ctrl-P` run *Word Completion* (Alt+/).
  Neovim now draws its popup menu itself (the UI is attached without `ext_popupmenu`), so there is
  no list of the plug-in's to turn off; the variable was removed in 0.3.0
  (`NeovimSession.completesInNeovim` is always true).
- Tests: `KeyRouterTest`, `KeyInputTest`, `KeyContextRuleTest`, `PluginXmlConsistencyTest`,
  `NeovimCompletionIntegrationTest`, UI `CompletionMenuEndToEndTest` (the list, the keys, the
  hand-back), `ctrlCEndsAnInsertAsVimsCtrlC`, and `ctrlXCtrlOWhileEclipseTypesRunsContentAssist`
  (the text editor has no proposals, so it checks that the command runs).

## 7. Measurements

| What | Cost |
|---|---|
| Sync point (re-type, changed line, cursor, key) | about 1 ms |
| Pushing the whole document instead | 3 ms at 10k lines, 22 ms at 100k |
| Switching 23 letter contexts | 5 to 9 ms one by one; 0.3 ms batched |

Modes after each key: `Ctrl-O` gives `niI`; `Ctrl-N` and `Ctrl-P` give `ic` (Neovim's popup, not
drawn); `Ctrl-X` gives `ix`; `Ctrl-C` and `Ctrl-@` leave insert. `Ctrl-R`, `K`, `V`, `Q`, `G`, `\`
leave Neovim blocking.
