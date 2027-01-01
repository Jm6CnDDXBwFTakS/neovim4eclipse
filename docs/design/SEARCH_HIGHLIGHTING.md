# Search highlighting

Neovim highlights the matches of the last search (`'hlsearch'`), and every match of a search while
it is typed (`'incsearch'`). The editor shows the same: each match gets a background color behind
its text, and a box around the match under the caret, which Neovim marks with its `CurSearch`
group.
`:noh` takes them away until the next search.

## What is shown

- **After a search** (`/`, `?`, `*`, `#`, `n`, `:s`): every match of register `/` in the lines the
  editor shows, while `v:hlsearch` is 1. That is, while `'hlsearch'` is on and no `:nohlsearch`
  came after the search.
- **While a search is typed**, with `'incsearch'` on: the matches of what is typed so far, without a
  search offset (`/foo/e` shows `foo`). After `?`, and in `:s?a?b?`, an escaped `\?` is a plain
  `?`, as Neovim reads it (`?what\?` shows `what?`, not `wha` and an optional `t`); after `/`,
  `\/` is already a plain `/` to the regexp. A delimiter inside a `[]` collection does not end
  the pattern (`/[/]x` shows `/x`), as Neovim's `skip_anyof` reads it, with `'magic'`, `\v` and
  `\V` deciding whether `[` or `\[` begins one. Before the first character, the last search's, which
  Neovim still shows. The same for the pattern of a `:s`, `:g`, `:v`, `:smagic`
  or `:snomagic` line (`:%s/foo/bar` shows `foo`). A range with a pattern of its own
  (`:/x/s/y/`) is not read; the last search shows instead.
- **Nothing** otherwise, and in Eclipse mode. Back in Neovim mode, the matches come back.

The plug-in follows the user's options and `:noh`, and adds no preference of its own. It sets none
of the search options: `'hlsearch'` and `'incsearch'` are on by Neovim's defaults, and `init.lua`
decides; `:set nohlsearch` in Neovim turns the highlights off.

### Turning it off

`vim.g.neovim4eclipse_search_highlight = 0` in `init.lua` stops Neovim reporting matches, as the other
features' `vim.g` switches do. It is read once when Neovim starts.

## How it works

```
Neovim redraws its window ──on_win──▶ vim.schedule ──▶ M.update(win)
   (a search, :noh, a key typed in /, an edit, a scroll)   │ matches in w0..w$
                                                           ▼
                      eclipse_search(buf, ranges, win)  (only when they changed)
                                                           │
NotificationBridge ─▶ NeovimSession (attached window only) ─▶ SearchPort listener
                                                           │
NeovimEditorController ─UI thread─▶ SearchHighlighter.show ─▶ invalidateTextPresentation
                                                           │
                       the viewer rebuilds the presentation; applyTextPresentation adds backgrounds
```

### In Neovim: `LuaScripts.SEARCH`

- **When.** A decoration provider's `on_win` runs at every redraw of a window. A redraw is exactly
  when the highlights may have changed: a new pattern, `:noh`, a typed character, an edit, a
  scroll. `on_win` must not change anything, so it only schedules the work, once per batch:
  twenty `Ctrl-E` give twenty `on_win` calls and one computation. It does so for the current window
  only, the one whose matches are computed. Scheduled work wakes Neovim, and Neovim then redraws
  what it thinks needs it: with `'cmdheight'` 2 or more and `'laststatus'` 0 or 1, after a message,
  Neovim 0.13.0 redraws its own command-line window every time. Answering that one too would
  schedule, redraw and schedule again without end (`NeovimAtRestIntegrationTest`). Once after the
  current window has become another one, any window's redraw counts: Neovim need not redraw the
  window it goes back to (`:noh` in a float with the keyboard, then the float closed).
- **Only the visible lines.** `matchbufline(buf, pattern, top, bottom)` takes 0.1 to 0.2 ms over
  60 lines, whatever the file's size. The whole buffer takes 2.5 ms at 2,000 lines, 8 ms at 10,000
  and 114 ms at 100,000 (Neovim 0.12.6, headless and with a UI attached).
- **Which lines are visible.** The window's own (`w0` to `w$`) and the editor's, which Eclipse
  reports whenever its view changes (a scroll, a resize: `SearchHighlighter.setViewListener`,
  `SearchPort.setSearchViewAsync`, `LuaScripts.SEARCH_VIEW`); both ranges are searched. The
  viewport feature keeps the two the same, but they differ when Eclipse scrolled alone in
  insert mode, when Neovim does not know Eclipse's folds (`vim.g.neovim4eclipse_folds = 0`), and by
  a last line the editor shows only in part. Two ranges apart (Eclipse scrolled alone, far from
  Neovim's window) are searched one by one, not with every line between them.
- **Across lines.** `matchbufline()` matches within one line. A pattern that can span lines (`\n`,
  `\_x`) is found with a `searchpos()` walk inside `nvim_win_call`: the start, then the end
  (`'e'` flag), then the view is put back as it was. Each next match is looked for after the end of
  the last one, as Neovim's hlsearch goes on (with `'cpoptions'` `c`, the default): on lines `a`,
  `b`, `c` the pattern `a\nb\|b\nc` paints `a`-`b` only, and on `foo foo`, `bar` the pattern
  `foo\_.\{-}bar` paints one match, without a second scan from the inner `foo`. A match that
  begins at a line break (`b\|\n.` on `ab`, `cd`: the break and `c`) is one Neovim's search puts on
  the line's last character, and so skips from there; the walk looks for it with the pattern tied
  to that spot (`\%1l\%3c` before it, in a group). The walk starts a screen above the top, so a
  match that begins above the view and ends in it is found, and it stops after `'redrawtime'`
  (2 s by default), as Neovim's own highlighting does: `foo\_.*bar` makes each end search scan
  towards the end of the file.
  The walk ends with `winrestview()`, which makes Neovim redraw the window, and a redraw asks for
  the matches again. So the next update takes the walk's answer instead of walking again, if
  nothing changed meanwhile (the text, the lines, the pattern, the cursor, the Visual area); it
  causes no redraw, and Neovim rests. An answer is taken once: any later redraw walks afresh.
  Without that, `/foo\nbar` kept a processor core busy while its matches were shown.
- **Only changes are sent.** Each window's last list is kept, as text. `n`, which moves the cursor
  between the same matches, sends nothing: the editor decides the current match from the caret.
  With matches, the buffer's change count (`changedtick`) is part of the list: after an edit the
  editor may have dropped a match the edit touched (see "Following the text"), and gets them all
  again even where none moved. Example: `:s/a/b/g` on `a foo a` changes the whole line in the
  editor, which drops `foo`, though `foo` is where it was.
  Entering a window or a buffer forgets the window's list, so an editor switched to gets its
  matches at the next redraw. `M.resend()` sends them in any case, after an attach's push (a
  re-attach to the same window enters nothing) and when an editor is back in Neovim mode
  (`SearchPort.resendSearchAsync`, `LuaScripts.SEARCH_RESEND`). It is scheduled too: called
  inside the RPC request, the search state it reads is not the one the window shows.
- **Units.** Each match is four numbers: start line (1-based), start byte column (0-based), end
  line, end byte column (exclusive). A match of no width (`^`) is left out: there is nothing to
  paint.

### Upper and lower case

`matchbufline()` and `searchpos()` follow `'ignorecase'` but not `'smartcase'`, so the pattern
gets an explicit `\c` or `\C`, in the order Neovim's own search decides:

1. a `\c` or `\C` in the pattern wins;
2. `'noignorecase'` means exact case;
3. `'smartcase'` and an upper-case letter means exact case, except for a search made with `*`,
   `#`, `g*` or `g#`, which Vim never makes smart. Which letters count is Vim's
   `pat_has_uppercase`: not one after a backslash (`\S` is a class), nor the one after `\_` or
   `\%` (`\_S`, `\%V`); an accented capital (`É`) counts;
4. otherwise, any case.

Vim keeps "made with `*`" with the pattern, so it holds for `n`, and after `:w` or a search
cancelled with `Esc`. The plug-in follows the pattern the same way: `vim.on_key` notes register
`/` before a `*` or `#` in normal mode, and when the register changed once the key ran, its new
value is the star's pattern. "Once the key ran" is the next key, or, when none follows, work
scheduled with `vim.schedule`, whichever comes first: keys that arrive together (a macro's, a
mapping's) all run before any scheduled work, so in `*:noh<CR>/Foo<CR>` the check must not wait for
it. The highlighted pattern is a star's while it equals that value. A
`*` that is the argument of another command (`"*p`, `f*`, `r*`) changes no register and counts
for nothing. Left over: a search typed to the very pattern `*` made (`/\<Foo\>` after `*` on
`Foo`) still counts as the star's. A spike compared the rules with Neovim's own `searchcount()` in
seven cases (`/Foo`, `/foo`, `*`, `n` after `*`, `:s`, `#`, `noignorecase`); all agreed.

### Magic

`matchbufline()` reads every pattern with `'magic'` on, whatever the option says (probed on
Neovim 0.12.6: with `nomagic`, `a.b` still finds `axb`), while Neovim's search reads it with the
magic in effect. So the pattern also gets an explicit `\m` or `\M`: off while `:snomagic` is typed,
on for `:smagic`, else as `'magic'` is; a `\v` or `\V` in the pattern still wins, as in Neovim.
Example: with `:sno/a.b` typed on `axb a.b`, `\Ma.b` paints only the literal `a.b`. The last search
(register `/`) is read with `'magic'` as it is now: Neovim remembers the magic a `:snomagic` used
for its pattern, and no function tells it, so after `:sno/a.b/x/` the highlights show `.` as any
character.

### In Eclipse: behind the text

`editor/SearchHighlighter` turns the byte columns into document offsets
(`DocumentPositions.byteColToOffset`) and paints through JFace's own mechanism: it is an
`ITextPresentationListener` on the editor's viewer. The viewer builds what the widget shows (the
syntax colors) as a `TextPresentation` and lets such listeners add to it. The highlighter merges a
background into the ranges the matches cover (`TextPresentation.mergeStyleRange`, which keeps the
foreground and the font). When the matches change, `invalidateTextPresentation` has the viewer
build that region again. Eclipse's highlighted annotations (Mark Occurrences set to "Highlighted")
work the same way.

Rejected: painting rectangles in a `PaintListener`, as `BlockOverlay` does for `Ctrl-V`. That runs
after the text is drawn, so the match color would cover the text, or need transparency that dims
the syntax colors. A `LineBackgroundListener` colors whole lines only.

The presentation is in document offsets, and the viewer maps it to the widget, so folded code needs
nothing: a match inside a closed fold is not shown. The selection is drawn over the backgrounds.

### Following the text

Between two reports from Neovim the matches follow the text. An edit made on Eclipse's side
reaches Neovim later (in insert mode Eclipse types itself, and Neovim gets the lines at `Esc`;
Format or a Quick Fix changes the document directly), so Neovim sends nothing new meanwhile. A
prenotified document listener, told of each change before the viewer repaints it, moves the
matches after the change by its length and drops one the change touches, as an editor keeps its
markers. Example: `foo` at 10 to 13, `xx` typed at 2: the match is now 12 to 15. The match under
the caret keeps its box where it moved (or loses it when dropped), and is worked out again from the
caret afterward, on the UI thread: the listener runs before the widget has the change, and on the
thread that changed the document.

While Eclipse types, Neovim may still send matches (a view report after a scroll asks for them),
but of its older lines, whose columns would land on the wrong characters; the editor ignores
them, as it ignores Neovim's cursor then. When the insert ends, the editor asks for the matches
again if it ignored any (`resendSearchAsync`, queued after the `Esc` push); an insert without a
search costs nothing more. A match that typing dropped needs no request: the `Esc` push changes
the buffer, and its matches are sent with the new change count.

The match under the caret is the one whose range holds the caret's document offset (from its
start, up to its end). After `n` Neovim's cursor is on a match's first character, so that match is
the current one. While a search is typed, Neovim's cursor sits just after the match it jumped to
(`'incsearch'`), so then the match that ends at the caret is the current one too. It keeps the same background as the others and gets a box: a one-pixel rectangle
around each visual row's part of it (a wrapped line has several), drawn by a `PaintListener` after
the text, at its place in the
widget (`modelOffset2WidgetOffset`, so a match in a closed fold has none). A caret move repaints
only the old and the new box.

Rejected: a stronger background for it, the match color moved toward the text color. In a light
theme that is a darker shade under dark text, which reads well; in Eclipse's dark theme it is a
light gray, and the gray of a Java comment on it could not be read (the gallery's dark pictures,
`SearchGalleryTest`, showed it). Each syntax color is the theme's, so no background is safe under
every one; a box does not sit under the text at all.

### Colors

A color of the plug-in's own, *Search match*: a `colorDefinition` in `plugin.xml`, which Eclipse
lists under *Window → Preferences → General → Appearance → Colors and Fonts → Neovim for Eclipse*,
where users change it, as they change JDT's or Git's colors. Its default is an amber, 255,214,102,
as Vim users know `'hlsearch'`. Eclipse's dark theme gets a darker amber, 110,88,24, from a
stylesheet the plug-in adds to that theme (`css/e4-dark_neovim4eclipse.css`, the
`org.eclipse.e4.ui.css.swt.theme` extension, an optional dependency: an Eclipse without CSS themes
ignores it), as JDT gives its syntax colors a dark default.

A dark editor can come without Eclipse's dark theme: another dark theme, your own dark editor
colors on the light theme, or a high-contrast system setting. So where the registry holds one of the
two defaults, the editor's background picks between them (`OverlayColors.searchMatch`): a dark
background gets the dark amber, a light one the light amber. A color you picked yourself stays,
unless it is exactly one of the defaults, which the registry cannot tell apart.
`SearchMatchColorFilesTest` checks that `plugin.xml`, the stylesheet and `OverlayColors` agree on
both values, and that the stylesheet's selector names the color.

`editor/SearchColors` takes the color from a `SearchColors.Source`: in Eclipse
`editor/ThemeColorSource`, which reads the current theme's color registry and listens to the theme
manager (a change of the color or of the theme); in `tests/swt` a source of the test's own. It hops
to the UI thread, as either change may come on another. The
editor's own colors are watched on the widget, at each paint: they change through the Text Editors
preferences, but some editors set them straight on the widget (a TextMate theme in the Generic
Editor), and the widget repaints after either; a paint with other colors than last time schedules
new highlight colors. While Eclipse shuts down there may be no workbench to ask; the highlights then
take the default for the background.

Until 0.2.6 the matches took Eclipse's *Search Results* annotation color. That made a change of the
color recolor Eclipse's own search marks too, and its lavender default became a gray in the dark
theme that matches barely showed on (the gallery's dark pictures).

The box is the match color moved halfway toward the editor's text color
(`util/OverlayColors.searchBox`): darker in a light theme, lighter in a dark one, so it shows on
the match's background in both.
Neovim's `Search` and `CurSearch` groups are not used: their colors suit Neovim's screen, not the
editor's theme.

## The yank flash and window matches

Two more kinds of highlight users set up in their `init.lua` reach the editor the same way:

- **The flash after a yank.** `vim.hl.hl_op`, which a user's `TextYankPost` autocommand calls
  (kickstart.nvim has one), puts an extmark in the namespace `nvim.hl.events` over the yanked text,
  group `IncSearch` unless the user names another, priority 200, and removes it after its timeout
  (150 ms by default). A `TextPutPost` autocommand that calls it flashes a put the same way.
  Neovim never flashes on its own.
- **Window matches** (`getmatches()`): `:match`, `:2match`, `matchadd()` with a pattern,
  `matchaddpos()` with positions. Example: `:match Error /\s\+$/` marks trailing white space. A
  pattern is found with `matchbufline()` after `\C` and `\m`, since a match ignores
  `'ignorecase'` (which `matchbufline()` follows) and `'magic'`. Only a leading `\%#=1`, which picks the
  regexp engine, stays in front of them: Neovim takes it nowhere else (E1281).
- **Not matchparen** (group `MatchParen`), on by default: Eclipse's code editors mark the matching
  bracket themselves, and two marks would clash.

**Colors: the group's own.** Unlike search matches, which have a color of the plug-in's own, these
are the user's: the group's colors, its links followed (`nvim_get_hl` with `link = false`). The
background always; the text color too when the group sets one, as Neovim pairs them. Example: the
default `IncSearch` under a dark Eclipse theme (the plug-in sets `'background'` to `dark` there) is
a light yellow (`#FCE094`) with dark text (`#07080D`); under that theme's light syntax colors the
background alone could not be read, with its own text color it can, and a flash is gone after
150 ms anyway. Under a light theme the same group is a dark olive with light text. A group with a background alone (a `:match` group the
user defines, `Mine guibg=#112233`) keeps the editor's syntax colors. A group without a 24-bit
background (`ErrorMsg`, which sets only a text color, or a colorscheme for terminals only) is not
shown. The colors are read at each update, not kept: `:highlight Mine guibg=#445566` after the
`:match` changes no colorscheme, but redraws, and the new color goes out as a change. A group with
`reverse` (retrobox's `Error`, desert's `ErrorMsg`) is sent with its two colors exchanged, as Neovim draws it; a
color it does not set comes from `Normal`.

**In Neovim: `LuaScripts.HIGHLIGHTS`**, beside `LuaScripts.SEARCH` and built the same way: a
decoration provider's `on_win` schedules the work for the current window (a flash's extmark comes and
goes with a redraw, `:match` redraws); the window's visible lines and the editor's are looked at (`SEARCH_VIEW` and
`SEARCH_RESEND` reach both modules); a change is sent, with the buffer's change count when there
are highlights. Sent: `eclipse_highlights(buf, ranges, win, labels)` (the labels: "Jump labels" below), six numbers per highlight, lowest
priority first: the range as a search match's, the background and the text color (`-1` for none).
A flash over whole lines ends at the end of its last line, not at the start of the next one, which
for the file's last line would be a line the document does not have.

**In Eclipse: `editor/NeovimHighlighter`**, a second presentation listener beside
`SearchHighlighter`, merging the background and, where set, the text color. The highlights are
merged lowest priority first, so the last lies on top (the flash, 200, over a match, 10). The viewer
calls its presentation listeners in the order they were added, and the editor adds this one after
the search highlighter, so both lie over a search match, as in Neovim, where `'hlsearch'` has the
lowest priority. Between two reports they follow Eclipse's edits with the search matches'
arithmetic (`SearchRegions.follow`), are ignored while Eclipse types and asked for again at `Esc`,
cleared in Eclipse mode and asked for again in Neovim mode, all as for search matches.

`vim.g.neovim4eclipse_highlights = 0` in `init.lua` turns them off, read once at start.

## Jump labels

A jump plug-in (flash, leap, hop, mini.jump2d) lets the user reach any place on the screen in two
or three keys: after its key it draws a letter over each place the cursor could go to, and the
letter typed next takes it there. In Neovim those letters are extmarks with *overlay virtual
text* (`:help nvim_buf_set_extmark()`, `virt_text_pos = 'overlay'`): text drawn over the character
at the mark, the buffer unchanged. Beside them the plug-in sets ordinary highlight marks: one over
each match, and a *backdrop* that gives all other text a dim color. The editor is Eclipse's, so
without help none of this shows, and the plug-in waits for a key the user cannot choose.

**Which marks.** `HIGHLIGHTS` reads the extmarks of every namespace on the visible lines and keeps
those whose highlight group's name starts with a known prefix. By group and not by namespace,
because a namespace need not have a name (leap's has none). The built-in prefixes are
`util/JumpLabels.BUILT_IN_PREFIXES`, an unmodifiable list and the one place that names the
plug-ins; the session passes it to the script as its argument, so the Lua code holds no copy. The
user's own prefixes come from `vim.g.neovim4eclipse_jump_label_group_prefixes`, read once at
start; the script puts them after the built-in ones and changes neither list, so a setting can add
a plug-in and cannot take one away. An entry that is no non-empty string is left out with a
warning.

**What is sent.** A highlight of such a group goes into `ranges` with the others; for these groups
a text color alone is enough, and the background is then `-1` (the backdrop). The labels are a
fourth argument: `eclipse_highlights(buf, ranges, win, labels)`, one entry per piece of overlay
text, `{ line, byte column, cells, text, background, text color, bold }`. `cells` is how far after
the mark's column the piece starts, for a label made of several pieces in different groups.
Virtual text at the end of a line or inline is no label and is not sent. The plug-in waits for
its key in `getcharstr()`, where Neovim still redraws and runs scheduled work, so the marks are
reported while it waits, and their going is reported when it is done.

**In Eclipse.** `util/JumpLabels.parse` reads the labels and trusts nothing in them: the number of
labels and a label's length are limited, colors are checked, control characters are removed.
`NeovimHighlighter` merges a text-color-only range as a `StyleRange` that sets only the
foreground, over Eclipse's syntax colors; when the next report has none, the presentation is
built again and the syntax colors are back. `editor/JumpLabelPainter` is a paint listener on the
`StyledText`: for each label it fills the cell of the character at that line and byte column with
the label's background and draws the letter there. The place is worked out at each paint from
the document, so a label whose line is gone, or that lies in a closed fold, is simply not drawn
(a column past the line's end is the line's end, where flash labels a match that ends a line);
nothing is kept that an edit could make stale.

**Limits.** A cell is as wide as the font's average character: exact in a monospaced font, a
little off in a proportional one. Only the label's colors and bold are taken from its group. Only
the window Neovim's cursor is in is looked at, as for the other highlights: a plug-in that labels
several windows at once (flash's `multi_window`) shows its labels in the editor that has the
focus. Overlay text placed at a window column instead of at its mark (`virt_text_win_col`) is not
a label over a character and is left out.

**The real plug-ins in the tests.** `jump_plugins_spec.lua` and `JumpLabelsEndToEndTest` run the
plug-ins themselves, since what breaks this is a plug-in renaming a group or drawing its labels
another way. The repository holds none of them: `releng/test-plugins.properties` pins each to a
commit and to the SHA-256 of that commit's archive, and `java releng/tools/plugins/TestPlugins.java
fetch` (run by `LikeCi`) downloads, checks and unpacks them into `.tool-cache/test-plugins/`. A test
whose plug-in is not there is skipped with the reason ([UPGRADING.md](../UPGRADING.md), "The
plug-ins the tests run").

## Not done

- **No marks in the overview ruler.** Eclipse's own Find overlay (2024-12 and 2026-09) marks none
  either; ruler marks come only from Mark Occurrences and the Search view. They would need every
  match in the file, which costs 8 ms at 10,000 lines and 114 ms at 100,000 at each change.
- **Other highlights:** other plug-ins' extmarks (LSP document highlights, vim-illuminate), and
  matchparen (see above).
- **`'inccommand'`'s live preview of `:s`** is not shown, as before.
- **The magic of the last search** is not known (see "Magic"): after a `:snomagic` has run, its
  pattern is highlighted with `'magic'` as it is now.

## Tests

- `tests/unit/src/test/lua/search_spec.lua`: which pattern (`/`, `?`, `:s`, `:g`, the last search
  before anything is typed), magic (`:snomagic`, `:smagic`, `'nomagic'`), smartcase and `*` (kept after `:w` and a cancelled search, not set by
  `f*`, not given to a search in the same batch of keys), Vim's capitals, offsets, byte columns,
  matches across lines (one beginning above the view too), only the visible lines and the
  editor's reported ones (two ranges apart searched apart, a match between them sent once), only
  changes sent, sent again after an edit, resend.
- `NotificationBridgeTest.searchMatchesComeInGroupsOfFour`: the payload.
- `SearchHighlighterTest` (`tests/swt`): on a real source viewer, the backgrounds in the widget's
  style ranges, the box around the current match (painted into an image, one per wrapped row),
  matches following Eclipse's edits, the view reports, clear and dispose.
- `SearchRegionsTest` (`tests/text`, no display): byte columns to document offsets, a match across
  lines, past the document or empty, the current match (while a search is typed too), and each
  case of the matches moving with an edit (`editor/SearchRegions`).
- `OverlayColorsTest.theSearchBoxMovesTowardTheText`.
- `SearchHighlightingEndToEndTest`: a search, `n`, `:noh`, Eclipse mode and back, another editor
  and back, Detach and Attach, typing in insert mode with a scroll to another match before `Esc`
  (Neovim's older columns not painted), in a real editor.
- `tests/unit/src/test/lua/highlights_spec.lua`: the flash with its colors and gone again, a
  line-wise flash ending at its last line's end (the file's last line too), `:match` in exact case,
  `matchaddpos()`, matchparen and groups without a background left out, the priority order, only
  changes sent, the editor's own lines, new colors for a group, `SEARCH_RESEND` and `SEARCH_VIEW`.
- `NotificationBridgeTest.highlightsComeInGroupsOfSix`, `SearchRegionsTest.followMovesWhatARegionCarriesWithIt`.
- `NeovimHighlighterTest` (`tests/swt`): both colors or the background alone, the last on top and
  over a search match, following an edit, clear and dispose.
- `NeovimHighlightsEndToEndTest`: a `:match` and a yank flash painted and taken away, in a real
  editor.
- The manual check `sh-colors`: the gallery's pictures (`SearchGalleryTest`, `-Pgallery`) in a
  light and a dark theme, plain text and the Java editor, and one of Neovim's own highlights (a
  yank flash and a `:match` in Neovim's default colors) over the search matches in the Java editor.
