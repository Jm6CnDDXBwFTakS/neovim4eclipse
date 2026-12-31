# Changelog

What changed in each release of Neovim for Eclipse, newest first, for people who install it. The
format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/): each release has a section,
and inside it the groups *Added*, *Changed*, *Deprecated*, *Removed*, *Fixed* and *Security*, as
needed. Version numbers follow [Semantic Versioning](https://semver.org/spec/v2.0.0.html); before
1.0.0, a minor version (0.2.0) may change behavior.

New entries go under **Unreleased** with the change that makes them. A release renames that heading
to the version and date, and the release workflow publishes that section as the release notes: it
stops if the section is missing (see CONTRIBUTING.md, "Releasing").

## [Unreleased]

### Added

- `:set ff=unix` and `:set ff=dos` convert the file's line endings, `:set ff?` says which it has, and so does a
  status line that shows it. Before, the option said `unix` for every file, and setting it did nothing.
  `:w ++ff=dos`, `:w ++ff=dos other.txt` and `:saveas ++ff=dos new.txt` write those line endings.
- A file with both kinds of line endings (CRLF and LF) shows a message when you open it, with how many lines
  have each and how to make them one kind. The plug-in never converts a file by itself.

### Changed

- The key that switches between Neovim and Eclipse mode is `Ctrl+Shift+F2` (`Cmd+Shift+F2` on macOS),
  and no longer `Ctrl+Shift+M`. In the Java editor `Ctrl+Shift+M` is Eclipse's *Add Import*, which ran
  instead. To have the old key back in the other editors, bind *Neovim: Toggle Neovim / Eclipse Mode* to
  it under *Preferences → General → Keys*; a key you chose there yourself stays.
- When Neovim ends by itself (a crash), a new one starts for the editors at once, and a line says so.
  The editor in front stayed without Neovim: `dd` was typed into the file as two letters, no message
  came, and *Neovim → Attach Neovim* did nothing. If Neovim ended before you typed or clicked anything,
  none is started, and a dialog says so, so that a Neovim that always crashes is not started again and
  again.
- For contributors: the tests no longer use the computer's clipboard, so a run on macOS or Windows
  leaves what you copied alone. The few tests about the real one run in CI, on Linux, and with
  `LikeCi --clipboard` (CONTRIBUTING.md, "The clipboard in tests").
- For contributors: `LikeCi` without options now runs what `--all` ran, and `--ci-only` runs only CI's
  test groups, as `LikeCi` without options did. `--all` is gone, and Maven's profile `-Pall` is now
  `-PbeforePush`: other switches add tests that neither name covered (`--download`, `--clipboard`).
- For contributors: `LikeCi` also types Japanese through a real input method: on Linux in a session of
  its own, where IBus, Anthy and a few more programs are installed, on Windows with the Microsoft IME
  and on macOS with Apple's input method where Japanese is installed, on your desktop, for about ten
  seconds and under a minute (CONTRIBUTING.md, "The input method tests"). One short manual check of the
  input method is left, `ime-keys`, for macOS.
- For contributors: a Maven profile that does not exist (`-Pall`, a misspelled `-Pintegraton`) stops the
  build. Maven only warned, and the build passed without that profile's tests.

### Fixed

- An emoji typed or inserted in one go (a key of your keyboard layout, say) reaches Neovim as one character: on
  the `:` line, in a plug-in's prompt, in `q:`, in a page such as `:messages`, and after a command such as `r`
  or `f`. It arrived as `??`; after `r` the file got a `?`, and a search opened. Some Chinese and Japanese
  characters (𠮷) had the same fault.
- On macOS, a click in the text or a switch to another window or application while an input method's
  text (Japanese, Chinese, Korean) was being composed on Neovim's `:` line no longer deletes the first
  characters of the file when typing goes on. Example: `:abc`, Japanese, `kyou` (今日), a click in
  the text, then typing: the file's first two characters were gone, as many as had been composed.
- An input method (Japanese, Chinese, Korean) used in Normal mode no longer types into the file. Its
  composing text went into the document and into Neovim's undo history, the file was marked changed,
  and `u` brought the composing text back as text. Now it is shown at the cursor, and only what you
  commit reaches Neovim, as typed keys: after `r` or `f`, a committed `か` is the character they wait
  for. A click in the text while composing moves the cursor there and drops what was being composed.
  The same goes for Replace mode and an insert recorded into a macro; an insert Eclipse types
  composes into the text as before.
- Once an input method's composition is over, it leaves no underline on the file's own letters. When the
  file's first line was drawn anew while you composed on Neovim's `:` line (new search highlights, say), its
  first letters were underlined, as many as were composed, and could stay so.
- On macOS, an input method works in Neovim's command-line window (`q:`) and in the page editors
  (`:help`, `:messages`). The Enter that keeps the composed text ran the line instead, and the text was
  lost. Example: `q:`, `i`, Japanese, `ka`, Enter. What you are composing is shown there at the cursor, as
  on the `:` line, and the list of candidates opens under it instead of in the corner of the screen.
- Korean typed on Neovim's `:` line: a new syllable stands behind the one before it. Example: 한글. Until the
  next key, its ㄱ was drawn over the 한.
- On macOS, the first key after an input method's committed text is no longer lost when it repeats the
  text's second character. Example: on the `:` line, Pinyin, `ls` and Enter, the keyboard switched to
  English, `s`: the line stayed `:ls`. In Normal mode the same key was lost as a command.
- On Windows, switching to another application while composing no longer sends the composition to
  Neovim. The Microsoft IME commits it as the window loses the focus: on the command line `:abc`
  became `:abcか`, and in Normal mode it ran as keys. Now it is dropped, as on macOS and, unless the
  input method is set to commit then, on Linux.
- A Neovim plug-in that changes the text above while an input method composes in an insert (a "last
  changed" stamp from a timer, say) no longer costs you the letters after the composition: its next
  step replaced them. The same after a key that deletes what is being composed and that the input method
  lets through (`Ctrl+Backspace`, `Ctrl+U`, *Undo*, on Linux): going on composing replaced the
  letters after it, and could join the next line to this one.
- A word composed right after a `Ctrl` key of Neovim's in an insert (`Ctrl-W`, then Japanese at once) is no
  longer lost, nor put at the end of the line, when Neovim is slow to answer the key (a plug-in that works on
  `CursorMovedI`, say). A word being composed as an insert begins goes into the insert.
- When Neovim ends an insert, or gets a `Ctrl` key in one (`Ctrl-O`, `Ctrl-W`), while an input method
  composes in it, `.` and `u` no longer know the text that was only being composed: `u` brought it back
  as text. The composition ends there; `Ctrl-W` deletes the word before it.
- A word still being composed when a Neovim plug-in ends the insert, or when the `:` line or float it was for closes, no
  longer runs as commands in Normal mode: on Linux, where some input methods (Korean ones, say) commit it a moment
  later, and in Replace mode with every input method, at the `Enter` meant for the word. Nor is a word cut in two
  in the text or a plug-in's prompt over it: its first letters typed, the rest run as commands.
- Changing between Neovim mode and Eclipse mode while an input method is composing no longer damages the
  file. On Linux, after Eclipse mode was chosen the next key replaced the file's first characters, also
  when another editor was activated in between, and detaching Neovim deleted the first one. The other
  way round, `か` composed in Eclipse mode stayed in the file and the rest of the word was lost, as when
  Neovim ended the insert by itself or was attached to the editor at that moment. Now what is being composed is dropped (an input method on Linux
  that is set to commit then still has its text typed). In an insert Eclipse types it goes on.
- A change a Neovim plug-in makes in answer to one of Eclipse's (a formatter or a "last changed" stamp
  that runs on `TextChanged`, after Eclipse's *Undo*, say), or to a file being opened, now reaches
  Eclipse. It was missing there, and Eclipse's next change took it out of Neovim too.
- A command typed just before Eclipse changes the text by itself (`dd`, then at once *Undo* in the
  Edit menu) changes the line it was typed on. When Eclipse's change added or removed lines above, it
  changed another line.
- In a linked rename (Alt+Shift+R), `ciw` on a name that stands behind another one on its line now
  types the new name in its place. In `foo = foo;`, `ciw` on the second name typed it after the `;`.
- Keys typed quickly in a linked rename (`xx`, `~~`), and one key that changes the name several times
  (`Ctrl-W`, `.` after a `ciw`, a mapping), change every occurrence on the line. The second change took
  the first one back from the other names and ended the rename.
- A change Eclipse makes right after a key (`x`, `p`, `r`, `u` and others, or a key that begins an
  insert), within about a millisecond, or while a macro (`@q`) plays is no longer lost. Example: a
  format or a refactoring that ends just as you type. A macro's own changes stay too, unless Eclipse
  changed a line between the first and the last one the macro changed, or changed the file and you
  switched to another editor before the macro ended: then it can be run again.
- The changes of a macro that ends with the first key of a mapping (`dd<Space>`, with a mapping
  `<Space>w`) are shown once Neovim stops waiting for the mapping's next key. They came only with your
  next key, and a change Eclipse or a Neovim plug-in made before it could take them out or land on
  another line.
- A change made just before a switch to another editor (`dd`, then at once `Ctrl-F6`), or by a macro
  that ends during one, stays, also when you go back and forth between two editors while Neovim is
  busy. If it came at a bad moment, the old text came back. If Eclipse had also
  just changed the text by itself, the change could go over another line.
- Neovim mode switched off and on while a macro waits for a key no longer loses what the macro did.
- The changes of a macro that runs longer than a minute all come when it ends. The ones made after the
  first minute landed on the wrong lines.
- A change Eclipse makes (a refactoring, a paste) while a Neovim command works for more than ten seconds
  no longer undoes what the command changed, in Neovim only: the next `dd` could then delete one line in
  Eclipse and another in Neovim. Keys typed near the end of such a wait are no longer lost.
- When Eclipse's own change could not be sent to Neovim (a plug-in held it up), the
  next `dd` or other change no longer lands on the wrong line. Below lines that Eclipse added or
  removed it does nothing, and Eclipse's text is sent again.
- Text typed just before `Esc` and a switch to another editor stays right when Neovim is busy (a slow
  plug-in). A key typed after the `Esc` (`x`) could change the other file, or put a piece of it into the
  first one, and `u` in the first file could bring up the other file's text. Of several lines typed, the
  last ones could come twice. With one file open in two editors, the `x` could change a line the other
  editor showed.
- Text typed before `Esc` no longer comes twice when a Neovim plug-in does something slow each time the
  cursor moves in insert mode: when it waits for an answer (from a language server, say), even for a
  moment, when it keeps Neovim busy for more than five seconds, or when it holds back a letter. Longer
  than 25 seconds, it still can.
- A key typed just before a switch to another editor (`x`, then at once `Ctrl-F6`) keeps its change when
  the file is renamed or moved while Neovim is still busy. The change was lost.
- A change Neovim makes to a file in the background (a plug-in's timer) while Eclipse changes that file
  too, within a few milliseconds, stays in Neovim. Eclipse had it, but Neovim lost it.
- When Eclipse adds or removes lines in a file in the background (a refactoring, *Organize Imports*) and
  Neovim changes that file within the same few milliseconds, Neovim's change goes to the right line. It
  replaced another line, in the file and in Neovim. The same held for a file you had just left with text
  Neovim did not have yet. If both change the same lines, Eclipse's stay.
- A Neovim plug-in that runs a Normal-mode command by itself while you type (smooth scrolling, a timer's
  `:normal! zz`) no longer costs you the next letters, and `.` repeats all you typed.
- When a Neovim plug-in ends your insert by itself (`stopinsert`), Neovim has the text you typed before anything
  else happens. The plug-in's `InsertLeave` handlers (a formatter, say), what it does next and your next key all
  work on the text you see, and `.` repeats what you typed. Before, that text was lost.
- Text you typed or pasted can no longer run as commands when a Neovim plug-in ends your insert (`stopinsert`) in
  the same moment as you press Esc or a `Ctrl` key. A pasted `:!command` and its line break could. Nor can it
  answer a plug-in's prompt window that opens at that moment.
- When a Neovim plug-in opens a prompt window while you insert, your insert goes on in the file. The letters you
  typed next were commands: `CD` deleted the rest of a line.
- Text that a Neovim plug-in marked as unsaved in a prompt window of its own is kept, in a hidden buffer, when Eclipse
  closes that window or the editor under it. So are a floating file list's changes (oil.nvim) when the editor closes.
- A question a plug-in asks on Neovim's command line while you insert, or in an `InsertLeave` handler (`input()`, for a
  password, say), gets your keys. The first of them, or all, went into the file. Typed text the plug-in puts aside
  meanwhile and gives back only later, from a timer, no longer runs as commands.
- Text typed very fast after `i`, `o` or another key that starts an insert can no longer lose letters. If
  Neovim's answer to that key came at just the wrong moment, only one letter of the word was left.
- Eclipse's Paste pressed very fast after `i` or another key that starts an insert no longer loses text: the pasted
  text, or the letters typed right after it.
- Text with Windows line endings pasted on the `:` line no longer brings a `^M` along.
- A macro that saves or closes (`ddZZ`, `dd:wq`, `dd:q`) no longer loses the change it made before. Eclipse
  saved the text from before the macro, and closed the editor without asking.
- A file keeps its own line endings (CRLF or LF) when you empty it, or put a `^M` at the end of its first line.
  After `ggdG`, then `u`, `p` or typing, its lines came back with your computer's: on Windows a file with LF got
  CRLF, and Git showed every line as changed.
- In a file with both kinds of line endings (CRLF and LF), an edit no longer lands on the wrong line, and
  lines you did not change keep their line ending (until you put a `^M` into the text). `i`, `Esc` and then `4Gdd` could delete line 3 in Eclipse
  and line 4 in Neovim.
- `:w` after the file was moved, renamed or deleted outside the editor (`:!mv % %.bak`) writes the
  editor's text again. Outside a project it wrote an empty file and emptied the editor; in a project it
  said "written", wrote nothing, and the editor closed.
- `:w` after another program changed the file asks before it overwrites that change, and `:w!`
  overwrites it. In an editor without changes of its own, both said "written" and wrote nothing.
- `:e`, `:split` and `:tabedit` of a file made outside Eclipse (`git pull`, `:!touch src/New.java`) open
  the project's file, as `gf` does. It opened as a file without a project, and a second editor on it
  could lose its text and fail to save. A write or `:file` into a folder made outside Eclipse (`:!mkdir
  docs`) works at once too, no longer E212.
- Closing an editor or a page with its tab's x while a `:` line is open cancels the line. The keys typed
  in the next editor went into that line.
- `:cfdo %s/old/new/` followed by `:wa` (or `:wqa`, `:xa`) writes the files that have no editor open.
  Their changes were lost without a message. An editor opened on such a file before that shows the
  change, unsaved.
- `:wqa` keeps everything open, with E162, when an editor's save failed without a message, as the
  plug-in manifest editor's can. That editor closed, and its changes were lost.
- `R` and `gR` write over the text however slowly you type. After a short pause the letters were
  inserted. `Backspace`, a count and `.` work as in Vim. Neovim types there, so content assist and
  automatic brackets do not.
- After an Eclipse command on a visual selection (*Move Lines*, *Shift Right*, *Undo*), `d` and the other
  commands act on the lines Eclipse marks. They took other lines. A block selection ends.
- `:e out.txt` of a file the project links to (*Link to file in the file system*) opens the linked file.
  It came up as `[New]`, and with a missing target the editor showed only "File not found".
- `:e` of a new file in a linked folder, then `:w`, makes the file in the folder the link names. It was
  written into a hidden folder inside the project, and the editor then showed an empty file.
- `:w! out.txt` over a linked file that is open in another editor is refused (E139), also by a second
  link to the same file. `:e` of a link to a device or a pipe says that it is not a file,
  and so does a write there, with `!` too: Eclipse could hang. A write to a link whose path variable is not
  defined is refused as well: it said "written", and the text was nowhere.
- `:w out.txt` in the editor of `out.txt` itself saves it when `out.txt` is one of Eclipse's links. It was
  refused as if another file were there (E13, or E139 with `!`). So do `:up`, `:wq` and `:x`.
- When a link to a missing file is deleted after `:e` and before the first `:w` (by a `git pull`, say),
  `:w` writes the plain file of that name, with `!` if one is there. If the name leads to another place by
  then, `:w` is refused and names that place. It wrote the link's old target and reported E212, or opened
  Eclipse's Save As dialog.
- When the name of a new file becomes one of Eclipse's links before the first `:w`, the write is refused.
  The text went into a hidden file in the project, and the editor showed the link's file instead.
- `:w ++p` of a file in a linked folder no longer leaves empty folders in the project.
- Keys typed in an editor just opened wait for it when a Neovim plug-in works for more than five seconds
  as it opens (on `TabNew`, `BufEnter` and the like). They changed the previous file, out of sight, until
  you left the editor and came back. `Ctrl+C`, where you gave it to Neovim, interrupts the plug-in. If the
  plug-in waits instead (for an answer, or for a key), the editor works once that is over; keys typed
  during a wait of more than five seconds can still go to the previous file, except those typed right
  after `:e name` in one go, which are dropped.
- Opening a file no longer jumps back to the previous editor ("Tabpage was closed immediately") when a
  Neovim plug-in waits, even for a moment, as a window or tab page opens (`TabNew`, `WinNew`).
- An error in a Neovim plug-in's handler for `BufNew`, `TabNew`, `WinNew` or `BufWinEnter` no longer keeps
  an opened file from Neovim, with the keys going to the previous file; the error is shown. The same for a
  handler that puts another file into the new window. When a handler closes every new tab page, so that Neovim cannot
  show the file, keys typed in its editor no longer change the previous file.
- `:saveas!` that Eclipse refuses no longer takes a file out of Neovim's lists. A file added with `:badd`, or one of the
  quickfix list's, was gone after it (`:cfirst`: "E92: Buffer 2 not found").
- Eclipse asks once about unsaved changes when a Neovim plug-in wipes a file's buffer (`:bwipeout!`).
  After *Cancel* the same question came again.
- After *Restart Neovim*, or when a new Neovim takes the place of one that crashed, a command over many
  files (`:cfdo %s/old/new/ | update`) changes the text of the open editors you have not been to since,
  too. It changed their files on disk instead, without the editor's unsaved changes, and the editor did
  not show it.
- A file changed by `:cfdo` that no editor shows no longer loses its change without a word. Until `:wa`
  writes it, `:qa` closes nothing and names the file (`:qa!` drops the change), *Restart Neovim* names it
  in its question, and closing Eclipse asks first.
- Neovim's "modified" flag of a file opened with unsaved changes was, rarely, not set, so that `:update`
  did not save it.
- Neovim mode switched off and on in the middle of an insert no longer doubles the text typed so far. In a
  file of more than 20,000 lines the doubled text stayed in Neovim, and the next change put it into the file.
- The first `:w` of a new file in a project uses the encoding the file's text or type names (an XML file's
  `encoding="UTF-8"`, `.properties`), not always the project's. Eclipse read an `é` back as another
  character, and the next save lost it.
- After a project is renamed, Neovim works in its new folder. `:w copy.txt` in an open editor wrote into the
  folder above it, outside every project, and `:e src/b.txt` opened an empty new file there.
- On a `:help` or `:messages` page, a `:` line you had begun is drawn again when you come back from another
  program. Neovim still had it and took your next keys into it, but nothing was shown.
- The mouse wheel stops at the end of the file where the editor stops. In a file that fits the window one
  notch down moved the caret, so that `dd` deleted another line, and after scrolling on past the end the first
  notches back up did nothing. The last lines no longer stay hidden under the status line.
- A click on the line of a collapsed method or other fold puts the caret on the letter you clicked, so `*`,
  `K` and `gd` act on that word. It went to the start of the line, and still does where the fold begins above
  the line you see (a method with `@Override`).
- One Eclipse change in several places (*Rename*, *Format*, *Replace All*) keeps your marks and the jump list's
  places on the lines in between. They were gone, and still go when there are more than 1,000 such places, or
  when they are more than 20,000 lines (or about 1 MB of text) apart.
- A text Eclipse only shows (an old revision from a file's history, the source of a class in a library) can no longer
  be changed from Neovim: `dd` answers E21, as Vim does for its help pages. The line went from the view, and
  `:w` said "written" though nothing was stored. `:w` now says that there is no file, and `:w name` writes a copy.
- `:w notes.txt` in an untitled editor can be tried again after it failed (a letter the project's encoding does
  not have, for example). Every later try answered E139, "File is loaded in another buffer", until Eclipse exited.
- `Ctrl-W f`, `:sfind` and `:tabfind` on a `file://` link open the file it names, as `gf` does. They opened an
  empty new file with the link as its name. Any other link (`https://`) is now "Can't find file in path".
- `:w name`, in an editor that has a file, over a file that is in the quickfix list keeps the list's entry: `:cnext` still goes there. It said
  E92, "Buffer not found", since the write had wiped that file's buffer. The same for a list or `:badd` on the
  same line as the write, before or after it: `:w! b.txt | vimgrep /x/j *.txt`, `:badd b.txt | w! b.txt`.
- Closing the editor of a new file (`:e new.txt`), or saving it with *Save As*, `Ctrl+S` or *Save All*, leaves
  another editor on that file alone. If another program had made the file in the meantime and you opened it from
  the project too, the second editor lost its document, and saving it failed. The first editor's text also no
  longer comes back at a later `:e new.txt`, after the file was deleted.
- A *Save As* that failed, for a character the file's encoding does not have, say, no longer leaves that text
  behind. The file it was to replace opened with it, not with its own, until Eclipse was restarted. The
  same for a file that another kind of editor has open: it opened with that text after that editor was closed.
- `:tabn $`, `:tabn +2`, `:tabn -` and the same in front (`:$tabn`) go to that editor tab. They did nothing.
  `:tabn #` and `:0tabn` say that they are refused.
- `:e! %`, or `:e!` with the file's own name, reverts the editor as `:e!` does, and without the `!` it is refused
  while there are changes (E37). Both did nothing, without a message.
- `:%bd`, `:bd 3` and `:bd name` close every editor of a file that is open more than once, as after a
  `:split`. One of them stayed open. Eclipse asks about the file's changes once.
- `gf`, a mark or a quickfix entry into a file the desktop has a program for (often a `.py` or `.sh`) opens it in the
  Text Editor, as `:e` does. Nothing happened, without a message.
- `:w copy.properties` makes a copy that Eclipse reads as it was written. Eclipse picks the encoding by the type of
  file, and a copy of a UTF-8 file showed `ü` as two wrong characters. The same for a copy over an existing
  file (`:w! other.txt`). A copy in plain ASCII no longer gets an encoding setting, which it does not need.
- On Windows and macOS, a block copied with `Ctrl-V` and `y` pastes as a block with `"*p` too. It came back as
  whole lines; `p` and `"+p` were right.
- After *Select All* and *Delete*, `u` brings back the line break at the file's end too. Text typed in place of the old
  one, in an insert begun after the deletion, gets one, as after `ggdG`. The file was saved without it.
- A file emptied and saved is no longer marked as changed by `i` and `Esc`, `x` or `~`. They put a line break into it.
- Undo after a text without a last line break was pasted over the whole file gives the file back as it was. With `u` it
  lost its own last line break. With Ctrl+Z Neovim took it for one more, empty line, and `Gdd` deleted that
  one, not the last line of the text; the same when only the last line break was deleted.
- `:file name` no longer makes Eclipse stutter for as long as a build runs: the rename waits in the background,
  and Eclipse shows that, with *Cancel*. A change made meanwhile, by a mapping say, stops the rename, as unsaved
  changes do.

### Security

- `:w out.txt` no longer overwrites a file outside the project without `!` when `out.txt` is one of
  Eclipse's own links (*Link to file in the file system*, or a file in a linked folder). Neovim sees no
  file at that name, so it gave no E13. If the link's target does not exist, the write needs `!` too, and
  the message names the place, as for a symbolic link. A cloned project can bring such links along in its
  `.project` file.
- `:w new.txt`, `:saveas` and the first `:w` of a new file look once more, right before they write, at where the name
  leads. While they waited for a build or a `git pull`, a file or a link could appear at the name, and the text went
  over that file, or through the link over one outside the project, without `!`.

## [0.4.2] - 2026-12-23

### Changed

- The *Get Neovim...* button (on the preference page and in the "Neovim not started" notice) no
  longer names a version, like the menu entry: the dialog it opens still says which Neovim it
  installs.
- The *Get Neovim* dialog says in full sentences what *Download* and *Install from File...* will do,
  and that github.com redirects the download to `release-assets.githubusercontent.com`. Its link to
  the archive reads "Get ... in your browser", since there the browser downloads, not Eclipse.
- Dialog wording: every dialog that offers a Neovim of your own calls it "unchecked and
  unsupported", as the preference page does; *Neovim not started* and *Link Not Opened* give the
  cause under *Why*, as *Get Neovim* does; the note about the removed program preference, the
  welcome's *Settings* and what *Detach Neovim* answers are clearer.
- For contributors: `LikeCi --all` runs the unit tests beside the other test modules on a machine
  with four processors or more, and the Lua tests start several Neovims at once in every run. The
  same tests run; the tests that measure time still run alone (CONTRIBUTING.md, "What runs at the
  same time").

### Fixed

- After Eclipse's *Undo* brought back a line above Neovim's cursor, or an Eclipse command inserted
  lines right at the cursor, Neovim's cursor could be left one line too low, so that the next command
  (`dd`) changed the wrong line.
- The command-line window (`q:`) no longer covers the top half of Neovim's command line: what
  Neovim shows there while the window is open (the last command, a message, `-- INSERT --`) stays
  whole. The window now ends on the command line's rows, as many as `'cmdheight'` (one with
  `'cmdheight'` 0, where the line opens over the editor's last row), and it stays there when you
  scroll the text above it.
- In the command-line window (`q:`), a `:` line that wraps, a message of several lines and a
  plug-in's window now show whole, over the window's bottom rows, as in a terminal. They
  were hidden under the window, a `:` line or message all but its last row. A click or the wheel on
  a plug-in's window there goes to that window.
- In the command-line window (`q:`), the list of a completion (`Tab`, `Ctrl-N`) lies right at the
  word being typed. It showed only after quick typing, one or two rows too high and mostly under the
  window. A list a config opens by itself (`vim.fn.complete()`) shows there too.
- A plug-in closing the command-line window (`q:`) while you type in it no longer leaves Neovim in
  Insert mode in the file, where your next letters went.
- On macOS, Neovim's command line, status line, floating windows and page editors are drawn faster: a
  word at a time instead of a character at a time. While they were on screen, a key could take a
  quarter of a second or more.
- In a font with ligatures, signs such as `!=` can now join in those places, on Linux too, since
  words are drawn whole.
- Typing no longer stops for 5 seconds or more when something else happens while a command is half
  typed. Example: `f`, a turn of the mouse wheel, then the character to find, which was taken 5
  seconds late. The scroll bar, a theme change, a renamed file, a changed project folder and a closed
  editor could do the same. What Eclipse asks of Neovim meanwhile now waits until the command is
  complete.
- `q:` followed at once by a key that waits for another (`q:"`, from a mapping or typed while Neovim
  was busy) no longer stops for 15 seconds and leaves the command-line window.

## [0.4.1] - 2026-12-20

### Added

- *Neovim → Report a Problem...* has a check box, *Include recent warnings*, ticked at each opening.
  The warnings are the only part of the report that can name or quote a file you work on; untick it
  to leave them out. The text above the report now says so.

### Changed

- For contributors: the test that downloads the pinned Neovim from GitHub (`NeovimDownloadLiveTest`)
  is no longer in `-Pall` and `LikeCi --all`, which run often. `LikeCi --download` runs it, as a
  release does once on each platform (`-Pnetwork` runs it alone). `Release.java check` warns when
  its `tests` setting leaves `--download` out, and refuses one that runs no tests. The download test
  fails, rather than being skipped, on a system Neovim has no release for.

### Fixed

- The problem report and the Error Log's repair messages gave a file's extension as whatever follows
  the last dot of its name, which can be a part of the name (`Offer Dr. Smith`). They now show it only
  when it looks like an extension.

## [0.4.0] - 2026-12-19

### Added

- `gf` on a `file://` link (`file:///home/you/notes%20old.txt`), and `:e` of one, opens the file it
  names in its Eclipse editor, as `gf` on its path does; before, it left an empty buffer named
  after the link. A link that names a machine (`file://server/share/x`) opens only on Windows, as
  the network path `\\server\share\x`.

### Changed

- `:vimgrep` reads the files it searches as `gf` reads a project file: they get no filetype (so no
  language server starts on its first match), and no `BufReadPre` or `BufReadPost` runs for them.
  `:read`'s `FileReadPre` and `FileReadPost` do, so compressed files (`.gz`, `.xz`...) are still
  searched as text.
- *Get Neovim* installs Neovim 0.13.0, which is also the oldest the plug-in runs (it was 0.12.7).
  After updating the plug-in, Eclipse offers *Get Neovim* at its next start.
- What Neovim 0.13 changes, the plug-in follows:
  - `Ctrl+C`, where it ends an insert, ends it as `Esc` does, as Neovim 0.13's `Ctrl-C` does in a
    terminal: `3ihi` and `Ctrl+C` leave `hihihi`, and `InsertLeave` runs. Before, it left one `hi`.
  - Ex mode is `1q:` or `:exmode`, a command-line window drawn as `q:`'s is: Enter runs a line and
    leaves the window open, `:vi` closes it. `gQ` no longer enters Ex mode, and the status bar's
    `EX` label is gone. Its lines go through the same rules as the `:` line's: `:e`, `:wa`, `:tabn`,
    `:q`, `:qa!` are carried out by Eclipse (Neovim 0.13 runs Ex mode's lines itself, and left alone
    `:qa!` there would end the embedded Neovim), a line or block with one among other commands is
    refused, and after `:e` or `:tabn` Ex mode opens again in the editor Eclipse brings to the
    front. Ex mode is on only with Neovim 0.13.0, the Neovim the plug-in was checked against;
    with another one, `1q:` says it is off (User Guide, "Command line").
  - The `:checkhealth` page opens at once and fills in as the checks finish.
  - Neovim 0.13's multiple cursors (`Q`, `zq`) are not supported: they are not drawn, and an
    insert clears them as it begins, so what you type lands at the main cursor only, in the editor
    and in Neovim alike. Normal-mode commands still act at every cursor (User Guide, "Multiple
    cursors").
  - `ZR` and `:restart`, new in Neovim 0.13, run *Neovim → Restart Neovim...*, which asks
    first: Neovim's own restart would leave every editor without a Neovim. A `:restart` run from
    a mapping or a plug-in quits Neovim anyway: the plug-in then starts a new one for the editors,
    and ends the Neovim the restart started, which would have run on unseen. In a help, messages
    or health page with no code editor open, `:restart` and `ZR` restart Neovim too, rather than
    saying "No code editor to run this from".
  - `:detach` and `:connect` are refused on the `:` line: they would leave the editors without a
    Neovim. One run from a mapping or a plug-in leaves Neovim running in the background and
    closes its connection to Eclipse: the plug-in then ends that Neovim and starts a new one for
    the editors at once, as after a `:restart` run that way. Before, the editors stayed on it and
    every key was lost until *Restart Neovim*. A `silent detach!` in `init.lua` no longer keeps
    Neovim running after an Eclipse that ended without closing it.
  - A Neovim that leaves Eclipse (`:restart`, `:detach` or `:connect`) before it took a key or
    a click is not replaced at once: code that runs without a key, such as an `init.lua`
    autocommand that detaches at `FileType`, told it to, and every new Neovim would leave the same
    way. A dialog says so, and
    the editors work without Neovim until *Neovim → Restart Neovim...*.
  - A buffer's own folder (`:bcd`, new in Neovim 0.13) inside a project is left, as the other
    working folders are, before Eclipse deletes or closes that project: on Windows the delete would
    fail.
  - Neovim 0.13's old zip reader, which a config can bring back with `:packadd old-zip`, stays off
    with the other readers of archives and URLs: `gf` on an archive unpacks nothing.
  - Neovim 0.13 changes the User Guide notes: Enter after a message cut short (`[+x]`) no longer
    opens ui2's pager unless `'messagesopt'` names a key (`pager:<CR>`); an insert's own arrow keys
    are repeated by `.` but drop the count, while Eclipse's, re-typed for Neovim, keep it;
    `'scrolloffpad'` is not honored, as an Eclipse editor cannot scroll past its last line; `z=`,
    `:tselect`, `:recover` and `:browse oldfiles` pick through `vim.ui.select()`, so a picker
    plug-in's window shows them; `:lcd!`, `:tcd!` and `:bcd!` drop a folder.
  - Settings in your `init.lua` that Neovim 0.13 renames: ui2's `msg.target` is `msg.targets`, and
    `vim.hl.on_yank` is `vim.hl.hl_op` (`:help news`).
- On Windows with Neovim 0.13, harpoon keeps a file by its whole path rather than its path from the
  project's root, as in a terminal: Neovim 0.13 names files with `/` there, which plenary does not
  shorten (User Guide, "Splits").
- For contributors: `ManualChecks.java due` counts a Java or Lua file changed only in its
  comments or white space for no manual check, and `ManualChecks.java why <card>` lists the files
  and commits that make a card due, so a card those cannot affect can be marked not needed.
- For contributors: a test tagged `network` (`NeovimDownloadLiveTest`, in `-Pall`) downloads the
  pinned Neovim from GitHub with Get Neovim's own code, installs and runs it. The manual check
  `gn-download` keeps the dialog's part, so a new Neovim release no longer makes it due.
- For contributors: the gallery (`-Pgallery`) draws the status rows of two editors side by side and
  a box under the caret in an editor scrolled sideways, light and dark (`status.html`), for the new
  manual check `sl-pictures`. `sl-layout` and `sl-sideways` keep only what a picture cannot show:
  another application taking the keyboard, and a real touchpad's sideways scroll.

### Fixed

- `:vimgrep` (and `:grep` where `'grepprg'` is `internal`) over a folder holding a pipe, or a link
  to `/dev/fd/<n>` (one a cloned repository can hold), no longer waits forever: it skips such a
  file and searches the rest, as `gf` and `:b` do.
- `gf` or `:b` into a link beside a `doc/tags` file (which looks like a help page, so Neovim read it
  itself) no longer waits forever when the link leads to a pipe or `/proc/self/pagemap`: it is
  refused as such a file is elsewhere.

## [0.3.11] - 2026-12-11

### Changed

- Each release is now also installed into Eclipse 2026-12 (4.42) before it is published, the newest
  Eclipse it is tested with.
- `zf`, `zF` and `:fold` make a fold in editors that fold (the Java editor, the Generic Editor),
  in Eclipse and Neovim alike, collapsed; before, they were refused. `zd`, `zD` and `zE` delete
  such folds, and leave the ones the editor made, saying so. A fold made this way lasts until
  `zd`, until its lines are deleted, or until the editor closes. Also in a file with no fold yet
  (a `.txt` in the Generic Editor). Your own `'operatorfunc'` is kept (not a lambda set with
  `let &opfunc = {...}`). After `zn`, `zf` turns folding back on and `:fold` leaves it off, as in
  Vim.

- A fold a plug-in opens or closes by itself in Neovim (a timer, a language server's answer)
  now opens or closes in Eclipse at once; before, Eclipse followed at your next key. A visual
  selection that grew over a fold collapsed in Eclipse at that moment follows at once too.

### Fixed

- Folding in the Generic Editor, where `.txt` files open since Eclipse 4.36: `zc` right after
  opening a file sometimes closed the fold in Neovim only, and `zM` left the folds below the screen
  closed in Neovim but open in Eclipse. Eclipse collapses a fold there only once it has drawn it;
  the plug-in now draws such a fold once, out of sight, and `zc` and `zM` collapse every fold in
  both. A fold Eclipse still leaves open opens in Neovim too, and only that fold, so the folds
  inside a closed one keep their state.
- `zc` or `zo` typed while Eclipse updated its folds (after an edit) could be undone in Neovim, and
  after folds changed while `q:` was open Eclipse stopped following `zc` and `zo` until its next
  change. Neovim now keeps its own state for every fold Eclipse has not collapsed or expanded
  itself, and Eclipse follows it.
- A fold collapsed or expanded in Eclipse (a click on the ruler) could be undone at once by a fold
  report from Neovim that was already on its way.
- After `dd` on a fold's last line, `zc` on that fold closed it in Neovim only: Eclipse stayed
  expanded until its folds changed (seen in the Generic Editor, whose folds move with the text).
- A line Eclipse changed at a fold's first or last line (Find/Replace, a quick fix) moved the fold
  in Neovim: Neovim hid one line less than Eclipse, or `zc` on it closed the fold in Neovim only.
  The folds now go to Neovim again after such a change.
- A plug-in's `:edit!` (one that reloads files after a `git checkout`) removed every fold in
  Neovim while Eclipse kept them; `zc` and `zo` then did nothing. The folds now go to Neovim again
  after the reload.
- `V` onto a closed fold highlighted only the lines above it in Eclipse, while Neovim selected the
  whole fold, and an Eclipse command on the selection (Toggle Comment, Copy, Shift Right) left the
  fold's lines out. Eclipse's selection now holds the same lines as Neovim's, the fold still closed;
  its caret shows at the start of the line after the fold.

## [0.3.10] - 2026-12-08

### Changed

- `Ctrl+C`, when ticked to end an insert (the default on macOS), is now Neovim's own `Ctrl-C` after
  the typed text is handed over, not an `Esc`: as in a terminal it runs no `InsertLeave`, a mapping
  of `<C-c>` in your `init.lua` applies, and unlike `Esc` it makes no copies for a count. It goes
  once Neovim has run the autocommands and callbacks that handing the typed text over started
  (your `CursorMovedI` and `TextChangedI` handlers), so it does not interrupt them.

### Fixed

- A counted insert typed in Eclipse is repeated: `3A;` then Esc gives `;;;`, `3ihi` gives `hihihi`,
  `2o` and `2O` open their lines with Neovim's own indent, and `.` repeats it with the count. Neovim
  now handles the Esc itself, after the typed text is handed over, as it does for a `Ctrl` key in
  the middle of an insert. A bracket Eclipse closes is handed over as mini.pairs types it, to match
  mini.pairs as closely as is reasonable: `3i`, `hi(`, Esc gives `hi(hi(hi()))` (USER_GUIDE,
  "Repeating inserted text with `.`").
- A line break typed in Eclipse keeps Eclipse's indent when `.` or a count repeats the insert. It
  was indented again by Neovim's `'autoindent'` each time: `3A`, Enter, `bar` after an indented line
  gave each copy more indent than the last.

## [0.3.9] - 2026-12-07

### Added

- File trees in their own float mode are documented and tested, with git off: nvim-tree.lua
  (`view = { float = { enable = true } }`) and neo-tree.nvim (`window = { position = 'float' }`)
  are drawn over the editor with the keyboard, and Enter on a file opens its editor (USER_GUIDE,
  "Floating windows"). Their default split on the side is still closed, as any split that holds
  no file.

### Fixed

- *Get Neovim* and *Install from File…* on Windows no longer fail now and then with "Cannot unpack
  into" a `.unpacking` folder. Windows refuses to rename a folder while a virus scanner reads the
  files just written in it; the rename is now tried again for a few seconds.

## [0.3.8] - 2026-12-05

### Changed

- For contributors: `ManualChecks.java launch mp-setup` starts the manual check `mp-setup` on a
  copy of your Eclipse made a new user's Eclipse, as `InstallCheck` makes its copy (the plug-in
  uninstalled, p2's trusted keys and hosts and accepted licenses, the configuration-scope preferences and `dropins/` left out), with an empty
  plug-in folder and workspace of its own; `--proxy` (or `--proxy-port <port>`) sets the copy's
  *Network Connections* to `Proxy.java` before it starts. No Eclipse to download and unpack for the card any more.
- For contributors: `ManualChecks.java launch` and `InstallCheck.java` refuse to copy an Eclipse
  whose copy would install into it: one whose p2 profile does not roam, or that names its p2 data
  or configuration outside itself (an Eclipse Installer install with a shared bundle pool). Every
  package from eclipse.org may still be copied. A symbolic link that leads out of the Eclipse is
  copied as what it points to, so no copy writes through it.
- For contributors: `ManualChecks.java launch` checks that the checks' Eclipse starts exactly one
  build of the plug-in, and offers to make the copy anew when an earlier install left an old
  build's line in its `bundles.info` (which made every start log "Another singleton bundle
  selected").

### Fixed

- *Copy Link* on a link in Get Neovim and on the preference page (macOS's context menu on a link)
  copies the link's address. It copied the link's place in the list (`1`), or for the page's *Using
  a Neovim of your own* the link's words.
- The preference page's list of entries the plug-in no longer uses in its Neovim folder names the
  folder once and each entry by name under it. A full path a line did not fit the page and wrapped;
  on Windows it broke at the indent, leaving an empty line and the path at the left edge.
- If the note on an old "Neovim program" preference fails to open, Get Neovim's offer still opens
  at that start; the failure is a warning in the Error Log.
- On macOS, quitting Eclipse no longer logs an error ("Invalid thread access") in the Error Log: the
  plug-in's clean-up at exit, and anything Neovim reports while Eclipse closes, no longer tries to
  reach Eclipse's window system after it is gone.

## [0.3.7] - 2026-12-04

### Changed

- *Get Neovim* installs Neovim 0.12.7, which is also the oldest the plug-in runs (it was 0.12.6).
  After updating the plug-in, Eclipse offers *Get Neovim* at its next start.
- The plug-in no longer turns off `g:rmd_dynamic_fenced_languages`: Neovim 0.12.7 fixes the
  R Markdown chunk header that ran a shell command (Vim advisory GHSA-x2w5-pj55-7hpc), so Neovim
  guesses each chunk's language again, as in a terminal. A plug-in that brings its own, older
  `syntax/rmd.vim` (R-Vim-runtime, say) should be updated, or set the variable to `false` yourself.

### Fixed

- Leaving a plug-in's floating window (a picker's prompt) during an insert that had only
  auto-indented, by a click in the text or another part, could on a busy machine end that insert
  in the editor instead, removing the white space of a line of only white space at the editor's
  cursor. The insert now ends in the float before Neovim leaves it.

## [0.3.6] - 2026-12-03

### Added

- With word wrap off, the editor scrolls sideways where Neovim's window does: `zl`, `zh`, `zs`,
  `ze`, a jump to a far column, `'sidescroll'` and `'sidescrolloff'` now show. The sideways wheel and
  Shift+wheel scroll Neovim's window sideways in normal and visual mode, also over a floating window
  that lets the mouse through (which-key's panel), and the scroll bar drags
  the cursor into the columns it shows. A box a plug-in puts under the cursor, which landed a few
  columns off (or above the line) in an editor scrolled sideways, depending on how the cursor got
  there, now stands under the caret, also near the end of a long line, where the editor cannot
  scroll as far as Neovim's window.

### Fixed

- Floating windows (a completion list, a hover box, a picker) lined up 2 pixels left of the text's
  characters: they were placed from the editor's edge, not from the margin where its text begins.
  They now stand on the text's columns.
- A picker or another floating window opened right after an editor opens is laid out for the
  editor's real height. Neovim's screen was one row taller for a few milliseconds, until the status
  line under the editor appeared, and a picker opened then moved its list a row when Neovim shrank,
  so a quick click could pick the entry next to the one you meant. The same no longer happens with
  `'laststatus'` 0 or 1 when an editor opens, with 3 when another editor comes to the front, or at a
  `:set laststatus`: the rows under the text now follow Neovim's options, not the status line's
  arrival. With `'laststatus'` 3 an editor in the background keeps its status row, empty, so its
  text no longer moves when it comes back to the front.
- `:tabn` with a count of seven digits or more (`:tabn 1234567`) says E475, as Neovim does for a tab
  that is not there. Eclipse dropped it without a word, and the keys typed after it with it. A
  hand-written `:Eclipse` with arguments Eclipse does not take shows Neovim's error for them too.
- `'cmdheight'` 2 or more is honored: the editor keeps that many rows under the status line, as
  Neovim does in a terminal, also when it is set without autocommands (`:noautocmd set ch=2`). It kept one, so Neovim's line covered the status line, and a
  `'cmdheight'` set in `init.lua` was set back to 1.
- On macOS, floating windows, the status line and a click in a page or a float line up with the
  text's columns. Their cells were rounded to whole points (Menlo 12, the default font there, is
  about 7.22 wide), so a hover at column 80 sat about 18 points left of its text, and a click on a far
  column could pick the cell beside it. The columns are now measured where the editor's own text
  layout puts them, so a float stays on its column far out on a long line and in an editor scrolled
  sideways. `80 Ctrl-W |` makes a split exactly 80 of the text's
  columns wide there, and `10 Ctrl-W >` steps by ten of them; they counted rounded cells, about 77.
- `:wq`, `:x`, `:exit` and `ZZ` write as `:w` does, through Neovim's write, so they give the same
  messages and refusals as `:w` (Neovim's E13 for an existing file without `!`, its E139). The editor
  still closes only once the write went through, also after a failed `:wq!`.
- A `:` command that fails inside Eclipse (an error the plug-in did not expect) shows the failure on
  the command line row, and its details in the Error Log. Nothing was shown.
- A `:` command that Eclipse never carried out (you clicked into another editor before it arrived,
  or switched Neovim mode off) says so with an error. It ended without a word, and the keys typed
  after it were dropped unexplained.
- `:sb` reads a buffer's name as `:bd` does, so the two mean the same buffer: `:sb a[1].txt` opens
  `a[1].txt` beside the editor, not `a1.txt`, which Neovim's pattern reading of the name found.
- With `'cmdheight'` 2 and `'laststatus'` 0, a page editor (`:help`, `:messages`) no longer shows
  the command line's first row as its status line.
- `ZZ`, or another mapping of several keys, typed first after Eclipse changed the text or moved the
  caret itself (a quick fix, an undo from the menu) works at once. The second key waited 5 seconds,
  and by then Neovim had given up on the mapping and run its own keys.
- An escaped space at the end of a file name is kept: `:wq! note\ ` wrote over `note`, and `:e`,
  `:split` and `:file` used `note` too. A space there that is not escaped is dropped, as in Vim.
- On Windows, which has no file whose name ends in a tab, `:wq! note\<Tab>` (the tab typed with Ctrl-V)
  is refused, and so are `:x` with changes to write, `:e`, `:split` and `:file`. They took `note` for
  it: `:wq!` and `:x!` wrote over that file.
- What you type ahead after a `:` line that opens or switches editors (`:e name`, `:enew`, a split, a
  tab command), or have after it in a mapping or a macro, goes into the file it opens. Neovim went on
  in the old file while Eclipse opened the editor: `:e new.txt`, `ihello`, `:w` typed quickly changed
  and saved the old file. A command Eclipse refuses (`:e` of a folder) stops a mapping or a macro, as in
  Vim. If Eclipse does not answer for 8 seconds, the keys typed ahead are dropped.
- `ZZ` and `ZQ` act on the file Neovim is in, and in a floating window on that window. `ZQ` in a hover,
  in the command-line window or right after `:b closed.txt` closed the editor with the focus and threw
  its changes away.
- A command acts on the file Neovim is in. `:e b.txt` and then `:q!`, typed quickly or in a mapping,
  closed the file you came from and threw its changes away, and `:e!` reverted it. Where no open editor
  shows what Neovim is in (right after `:b closed.txt` or `:help`), `:q`, `:wq`, `:x`, `:bd`, `:e!` and
  `:file name` do nothing but say so; `:help` and then `:q!` closed the editor behind the help page.
  After `:q!`, an `:e name` typed at once opens the file; it did nothing.
- `:bd`, `:bw` and `:bun` read a name with an escaped space as one name. `:bd! a\ file.txt`, with no such
  file open, closed `my file.txt` and threw its changes away: each word was looked up by itself. When a
  name is no buffer's, or more than one's, nothing is closed (`:bd! my file.txt`, the space not escaped,
  closed what the second word was part of). A backslash in a name is part of it: `:bd! Main.java\\`, for
  a file whose name ends in one, closed `Main.java`, and so did `:bd! {Main,x}.java`, for a file of that
  name. On Windows `:bd! a[1]\'s.txt`, as `<Tab>` writes `a[1]'s.txt`, closed `a1's.txt`; a name
  with a backslash there is a whole name or path, and part of a path needs a `/` (`:bd ub/x`);
  another case of it may need one too. A number before a name (`:bd 3 nosuch`) is checked with it; its buffer was deleted at once. `:bd! $` closed the last buffer's editor.
- `:bd! %` closes the file it ran in. Followed quickly by a move to another file, it closed that one.
- `:bd`, `:bw`, `:bun`, `:wq`, `:x` and `:exit` in a floating window (a hover, a plug-in's panel) act on
  the window's own buffer, as `:q` did already. They closed or saved the editor behind it, and `:bd!`
  threw its changes away. With a buffer named (`:bd 3`), or where the window shows a file, they
  are for that file's editor, and refused when none is open.
- `:w other.txt`, `:wq other.txt`, writing some lines and appending refuse a character the file's
  encoding cannot hold, naming it and its line (E513). They wrote `?` in its place without a word, and
  `:wq!` then closed the editor that had the good text.
- `:tabclose 0`, `+0`, `-0` and the same of `:tabonly` are refused, as in Neovim (E475). `:tabclose! +0`
  closed the next tab and threw its changes away.
- A `:` line that a mapping or a macro ends with Esc, which runs it (`nnoremap <Space>q :q<Esc>`), is
  handled as one ended with Enter. Neovim ran such a `:q` or `:e` itself before.

### Security

- Neovim no longer reads what is not a regular file when you go to it with `gf`, `:b`, a quickfix entry
  or a picker's preview: a pipe, a device (`/dev/zero`), or a link to one, as a cloned repository can
  hold. Such a read has no end, and Neovim hung. A typed `:e` refused them already.

## [0.3.5] - 2026-11-30

### Added

- For contributors: the Neovim for Eclipse Prompt, `releng/tools/shell/n4e-shell` (zsh) and
  `n4e-shell.bash` (bash, and Git Bash on Windows), opens your own shell set up for the developer
  tools: a JDK of release 22 or newer first on `PATH`, the checkout as the folder, a cyan
  `(neovim4eclipse)` before your prompt, and `n4e-` commands that run a tool from anywhere
  (`n4e-mc due`, `n4e-likeci`, `n4e-mvn`). The tools also find your Eclipse in more places when
  `ECLIPSE` is not set (`/opt/eclipse/current`, `%USERPROFILE%\bin\eclipse\current` on Windows,
  the Eclipse Installer's folders, `/Applications/Eclipse*.app`).
- `Tab` after `:Eclipse ` completes the command's name (`:Eclipse tabl<Tab>` gives `tablast`).

### Changed

- The search options `'hlsearch'`, `'incsearch'`, `'ignorecase'`, `'smartcase'`, `'wrapscan'` and
  `'magic'` are yours: the plug-in no longer sets them at start, over what your `init.lua` set. With
  no setting of yours, Neovim's defaults apply, as in a terminal: searches match case exactly
  (`'noignorecase'`); add `vim.o.ignorecase = true` and `vim.o.smartcase = true` for the old
  behavior.

- A command Eclipse carries out (`:q`, `:e`, `:tabn`, `:vsplit` ...) runs only alone on its `:`
  line. A line with such a command beside another, joined by `|` or a line break (`:w | q`, `:cd
  sub | e x.txt`, `:echo 1 | tabn 2`), typed or from a mapping (`:w<Bar>bd<CR>`), is refused with an error, and nothing of it runs: type the
  commands on lines of their own, or `:wq` for `:w | q`. Before, the plug-in split such a line into
  its commands, and some lines it split otherwise than Vim does (a `|` in a shell command or a
  comment, a line break after `:g`) left a `q` to Neovim, which on its last window ended Neovim. A
  line of Neovim's commands alone runs as typed (`:s/a/b/ | update`), and so do a `|` that is part
  of a command (`:terminal make | tee log`, a `\|` in a file name). Where the line's text only looks
  like a command for Eclipse (`:echo "a | q"`), it is refused too. An error of a command Eclipse
  carries out is shown after Neovim's `Lua :command callback: `.

### Fixed

- `:w` no longer writes over another file after a change of Neovim's folder. With a name Neovim shows
  relative (after `:saveas other.txt`, or in an editor opened again), `:lcd` to another folder made
  the editor's own `:w`, `:wa` or `:update` a copy to the file of that name there, replacing one that
  was there without asking, and left the editor unsaved; `:wq! %` and `:x! %` wrote there too, and
  `:e %` went there. In such a state the name as shown is the editor's file: a full path writes the
  one in the folder.
- A file whose name begins with `~` (`~x`) is that file, as in Neovim: `:e ~x`, `:sp ~x`, `:wq ~x`
  and `:x ~x` used a path by your home folder instead (`/home/youx`), and `:file ~x`, which renames
  the file, was refused for it. On Linux and macOS a write refuses such a name (`:w ~x`, `:sav ~x`),
  which Neovim takes for absolute there and gives no folder with, and takes `./~x`; it went to
  Eclipse's own folder before. On Windows it goes to the folder's file, as before. On Linux and macOS
  a name with an escaped `~` was expanded too (`:e \~root`, for a file named `~root`). `~/x` and
  `~user/x` mean the home folder, as before.
- A quit that Neovim runs itself and refuses (`<Cmd>qa`, `:exe "wqa"` or `vim.cmd.qall()` with a
  buffer not yet written: E162, E141) no longer closes the editor: Eclipse is told of such a quit
  only once Neovim has closed the window or ends.
- With two editors on one file, a quit that Neovim runs itself (`<Cmd>q`) closes the editor it was
  typed in, not the first one opened.
- Closing the hidden window Neovim started in (`:exe "1tabclose"`, a plug-in's `nvim_win_close`)
  no longer lets a later `:q` in the last editor end the embedded Neovim: the window opens again at
  once.
- A file name with an escaped line break in it (a cloned repository's file, completed into `:file`
  in a buffer that is no editor's file) no longer runs what follows the line break as a command.
- `:w !cmd | ...` and `:r !cmd | ...` give the rest of the line to the shell, as Vim does, when
  nothing after the `|` looks like a command for Eclipse (then the line is refused); before, the
  shell got the plug-in's own text after the `|`.
- A `:` line that a mapping or a macro ran (`nnoremap <Space>w :w<CR>`, `@a`) no longer takes your
  last typed line out of the `:` history.
- `:e` of a file another editor has open keeps the line as typed in the history, not `buffer 2`.
- `:wincmd q` and `:wincmd c` in a floating window close the window, as `Ctrl-W q` does, not the
  editor.
- A hover or diagnostic float keeps its own `'breakindent'`, and no longer shows the message that
  `'linebreak'` stays as it is while word wrap is on.
- Shift+Tab reaches Neovim as `<S-Tab>`, so it goes back in the `:` line's completion and in a
  completion plug-in's list. In Normal mode it no longer acts as Tab (`Ctrl-I`, jump forward):
  unmapped, it does nothing, as in a terminal.
- A click on the right half of an emoji, a flag, or a letter written with a separate accent puts
  the cursor on it, not on the character after it. On macOS a click after such an accented letter
  no longer lands one character too early. With word wrap, a click on the text of a later row of
  the file's last line lands there, not on its first row, and a click beside a wrapped row lands on
  that row's first or last character, as Neovim has it in a terminal, not on the line's start or
  end. A click on right-to-left text (Hebrew, Arabic) is on the letter clicked, not its neighbor,
  and a drag down out of the editor keeps the column the pointer is at.
- Search highlights follow `'magic'`: while `:snomagic` is typed, or with `set nomagic`, a `.` in
  the pattern is highlighted as a plain dot, as Neovim finds it.
- With `'selection'` set to `exclusive`, the selection Eclipse shows (and that `gra` acts on) leaves
  out the character under the cursor at its end, as Neovim's does.
- `:keepalt e name`, `:keepjumps e name` and the like keep their modifier when another editor has
  the file open.
- `` :e `cmd` `` runs `cmd` once, not twice.
- While a `:s`, `:g` or `:v` line with a modifier in front is typed (`:silent %s/foo`,
  `:keeppatterns s/foo`), its pattern is highlighted, as in Neovim, not the last search.
- A search pattern that names the regexp engine (`/\%#=1foo`) is highlighted; before, it showed no
  highlights.
- A file reached through a link inside a project folder that changes the depth (`deep` pointing to
  `a/b`), or a project recorded through a Windows junction and reached by the real path, is found as
  the right workspace file; before, a wrong one could be named (`app/deep/x.txt`), in `[New]` and
  `:file` messages too, and a `:w ++p` could make folders in the wrong place.

## [0.3.4] - 2026-11-28

### Added

- `:file name` renames the editor's file, or moves it to another folder of its project
  (`:file docs/notes.txt`), with Eclipse's Rename or Move; the editor follows, keeping Neovim's undo
  history and marks, and *Edit › Undo* in the Project Explorer takes it back. Vim only renames the
  buffer; before, the plug-in undid it. A Java file is left to Eclipse's Java Rename (`grn` on the
  class name), which renames its class and references too.

### Changed

- The README no longer says `:e` does not expand wildcards: it has expanded them as Vim does
  (`:e *.txt` opens the one match, several are E77) since the plug-in reads `:e` names as Neovim
  does.
- For contributors: CI's Linux jobs run on a pinned Ubuntu, `<ci.ubuntu>` in the root `pom.xml`,
  instead of `ubuntu-latest`, so a new Ubuntu comes as a commit of its own:
  `releng/tools/runner/UbuntuUpgrade.java` shows the releases GitHub offers and moves the pin. The
  Build prints the runner's fonts and text libraries, and `LikeCi.java --text-stack` prints the same
  on a Debian or Ubuntu machine, to compare.
- For contributors: the manual check `fl-real-plugins`, which needed pickers and which-key in your
  own Neovim config, is now `fl-prompt`: a floating prompt that `ManualChecks.java setup` puts in
  `n4e-alpha` (`float-prompt.lua`) stands in for a picker's, for the two things only a person
  sees, an app switch and an input method in it. The rest is covered by tests and the `sh-colors`
  pictures.
- For contributors: a short manual check, `ime-quick`, takes one case of each kind from the input
  method cards (a conversion on the `:` line, Esc while composing, a floating prompt, a redraw
  while composing). It comes up for a change around the input method (floats, the rows under the
  editor, the caret); `ime-compose` and `ime-keys` come up for the input method's own code and an
  SWT upgrade.

### Fixed

- Windows: a click in the text while composing on the `:` line (or in a plug-in's floating window)
  now closes the Microsoft IME's list of candidates along with the line. Before, the list stayed
  open until a second click. What was being composed is still dropped, as before: it reaches
  neither the line nor the file.
- An input method's list of candidates opens at the cursor in a plug-in's floating window (a
  picker's prompt), as on the `:` line. Before, it opened where the editor's caret had been, or
  elsewhere on the screen: the systems place the list at the editor's caret, which is hidden while
  a float has the keys. The list also comes back to the cursor, there and on the `:` line, when
  the text is redrawn while you compose (highlights changing, a scroll); before, it stayed at the
  text's caret.
- `:Eclipse edit a b.txt` typed by hand or in a mapping (and `:Eclipse wq`, `:Eclipse xit`,
  `:Eclipse exit` with a name) reads the name as `:e` does: one name, spaces as typed, and a `+cmd`
  only before the name (`:Eclipse edit a.txt +10` is the file `a.txt +10`). Before, each word was a
  file of its own, and the name Eclipse got was wrong.

## [0.3.3] - 2026-11-27

### Added

- The user guide says how some IDE-like plug-ins behave in Eclipse, as best effort: oil.nvim's
  float (*Floating windows*), vim-fugitive and harpoon (*Splits*).

### Changed

- The README says which Neovim plug-ins work and which are best effort (*Known limitations*,
  item 7): plug-ins that work on text, floating windows such as key hints and notifications,
  Neovim's popup menu and jump labels work; plug-ins that bring an IDE of their own (pickers, file
  managers, git interfaces, completion menus) may work, and some are tested, but they are not
  supported, since Eclipse already does their job.
- A plug-in's floating window that takes the keyboard (a picker's prompt, hover
  documentation entered with a second `K`, with Neovim's own `K`) stays open and is drawn with Neovim's cursor in it, a
  bar in Insert mode; your keys go to it, and the editor's caret is hidden meanwhile. Clicking
  away (another editor or view, its text) moves Neovim out of it, as in a terminal: Telescope
  closes itself, fzf-lua's list stays drawn. Eclipse mode closes it. Before, such a
  window was closed at once with a message. A window that has the keyboard while Neovim is still
  starting (lazy.nvim's installer, while it installs missing plug-ins) is drawn over the editor,
  with its progress, and keeps the keyboard when the start is over, as in a terminal, so the keys
  typed meanwhile go to it. An input method composes at such a window's cursor and no longer
  writes into the file. One the editor cannot draw (past the limits in
  the user guide's *Floating windows*), or that its plug-in hides, is closed with a message.
  Floating windows at the same level are stacked as Neovim draws them, so a plug-in that frames
  its window with a window of its own (Telescope) shows the list, prompt and preview inside.
- Clicks and the wheel on a plug-in's floating window now go to Neovim, as in a terminal: a click
  on Telescope's results selects the row, a double click opens it, and the wheel scrolls the
  window under the pointer. Before, they did nothing. Neovim's `'mouse'` decides in which modes,
  there and in the `q:` window and page editors, as in a terminal. The middle button and the
  sideways wheel go to Neovim there too, ui2's pager takes clicks once entered, and a click on a
  float with `mouse = false` reaches what lies under it.
- While a plug-in's floating window has the keyboard, every `Ctrl` letter goes to Neovim, whatever
  the *Ctrl Keys* page says. Before, a letter left to Eclipse ran its command on the document
  behind the window (`Ctrl+A` selected the file, `Ctrl+F` opened Find/Replace).
- A plug-in's own split or tab page on a file, such as `Ctrl+V`, `Ctrl+X` or `Ctrl+T` in a picker,
  opens the file in an Eclipse split or editor tab, at the plug-in's cursor. Before, the window
  was closed with a message and the file did not open.
- On Linux and macOS, a device, or a link to one, no longer opens in an editor: `:e` and `:split`
  say it is not a file, and a jump (`gf`, a picker's Enter) stays where it was. Before, Eclipse
  tried to read all of it, so `/dev/zero` stalled it until its memory ran out. On Linux the same
  goes for files under `/proc` and `/sys`, some of which have no end. `:e` and `:split` refuse a
  pipe too, where Eclipse would wait for a writer. On Windows they refuse its device names (`NUL`,
  `CON`, `COM1` and the like), which opened a blank editor whose save could go to the device.
- `Ctrl+click` and the wheel with `Ctrl` held now do nothing in the `q:` window and page editors, as
  on a floating window. Before, `Ctrl+click` there was Vim's tag jump, which reads a `tags` file a
  cloned repository may hold.

### Fixed

- Closing the help, messages or checkhealth editor with `q` or `:q`, or by Restart Neovim, left the
  keyboard nowhere useful (no control, or the editor area itself): the editor you came from was in
  front again, but the next key went nowhere until a click. The keyboard now goes back to the part
  Eclipse brings to the front, usually that editor.
- A plug-in that loads a file no editor shows and then puts it in the window (harpoon's jump:
  `bufload()`, then `nvim_set_current_buf()`) left the editor where it was: Neovim loads the file in
  a hidden window of its own, and Eclipse, told of that window, sent Neovim back after the jump.
  Neovim's hidden window is no longer reported, and the file's editor opens.
- vim-fugitive's `:Git commit` without `-m` made no commit: its message editor opened, but git had
  already ended, so the message typed and saved there was lost. A plug-in's split on a file that
  opens as an Eclipse editor now keeps its buffer, which the editor takes over, so a plug-in that
  waits for that buffer to end hears of it only when the editor closes: after `:wq`, git commits
  the message.
- A status line a plug-in writes a moment after a key, such as lualine's mode, could stay at its old
  text under the editor until the next key (`NORMAL` after `i`): the key's own reading of the line,
  older, could be drawn after the new one. Neovim now numbers each line it evaluates, and an older
  line never replaces a newer one, whichever arrives last.
- The user guide no longer says that lualine shows its inactive sections in an editor without the
  keyboard: lualine updates only the line of the editor that has it, so the others keep the line
  lualine wrote while they had it.
- The README no longer says that noice.nvim turns itself off inside Eclipse: it switches off only
  its command line and message views, and its notifications and completion menu keep working, as
  floating windows.
- A completion plug-in's `Ctrl-N`, such as nvim-cmp's, no longer leaves the caret before the word
  it completed, so that the next letters landed inside it (`al`, `Ctrl-N`, `p` gave `alppha`). A
  completion key (`Ctrl-N`, `Ctrl-P`, `Ctrl-X`) that a plug-in or your config maps in Insert mode
  now hands Neovim the rest of the insert: the plug-in's menu follows your typing, and its Enter and
  `Tab` work as it defines them.
- While Neovim's own completion list is open in an insert Neovim types to its end (`Ctrl-N` while
  recording a macro), `Ctrl-Y` accepts and `Ctrl-E` cancels even where the *Ctrl Keys* page gave
  them back to Eclipse. Before, Eclipse ran Redo or Quick Switch Editor.
- A change Eclipse makes by itself, such as a paste with the mouse, in an insert that Neovim types
  (while recording a macro, or after a completion plug-in's key) now reaches Neovim. Before, Neovim
  never had it: the two texts differed, and the next edit Neovim made on that line put the line back
  without it.
- Leaving the editor while a picker that runs its own autocommands, such as snacks.nvim's, has the
  keyboard no longer leaves Eclipse in Insert mode while Neovim is in Normal mode. A mode a plug-in
  changes inside one of its autocommands, which Neovim announces to no one, now reaches Eclipse as
  Neovim waits for the next key.
- `'mouse'` set with `:noautocmd`, or by a plug-in's config inside an autocommand (lazy.nvim's
  `VeryLazy`), now counts for the next click on a floating window, the command-line window or a
  page, not only after the next mode change.
- A picker whose preview shows the file you are in, such as snacks.nvim's `lines` picker, no
  longer closes as it opens: setting the file into its preview window no longer sends Neovim back
  to the editor's window, out of the picker's input.
- A plug-in's terminal in a floating window, such as fzf-lua's list, no longer brings the message
  `terminal: "/usr/bin/sh" is running hidden`: the editor draws that window. A terminal in a split
  or a hidden floating window still gets it.
- Switching editors in the middle of a command (after `r` or `f`) no longer stalls the keyboard for
  five seconds and leaves the new editor's text unsent. As in Neovim, the next key finishes the
  command in the editor it was typed in, and the keys after it go to the new editor.
- A floating window that is there only to dim the text below it (every cell blank and
  see-through, `'winblend'`), such as the backdrop lazy.nvim lays under its own window with
  LazyVim's colors, was drawn as a solid block over the whole editor. It is now left out, and the
  window above it is drawn over the text.
- Eclipse could stay in Insert mode while Neovim had gone back to Normal mode, when Neovim's answer
  about its mode arrived just after its report that the mode had changed.
- A plug-in's floating window of a huge size (5000 by 5000 cells) no longer takes hundreds of
  megabytes of Eclipse's memory before the limit on what is drawn applies.
- A floating window a configuration opened while Neovim was starting, before Eclipse's session
  listened, was never drawn: Eclipse dropped what Neovim drew then, and Neovim does not send a
  window's size again. Everything Neovim sends then is now kept and handed on.

### Removed

- `vim.g.neovim4eclipse_floating_windows`: plug-ins' floating windows are always drawn, as a
  terminal shows them, and one that takes the keyboard keeps it until you leave the editor. A
  value still set in `init.lua` is not read, and nothing fails.
- `vim.g.neovim4eclipse_viewport`: Neovim's window always follows the editor (its size, scrolling
  with the wheel, word wrap), as Neovim follows a terminal's size; no GUI of Neovim's keeps a
  screen of its own beside its window. A value still set in `init.lua` is not read, and nothing
  fails.

## [0.3.2] - 2026-11-21

### Changed

- The README starts with installing and the first five minutes, and names *Get Neovim*'s two
  ways side by side: *Download*, or *Install from File…* with the official archive you download
  yourself (checked against its pinned SHA-256). Running a Neovim of your own
  (`-Dneovim4eclipse.nvim`) is described further down, with its details in the user guide's new
  section [A Neovim of your own](docs/USER_GUIDE.md#a-neovim-of-your-own).

## [0.3.1] - 2026-11-21

### Fixed

- With `'cmdheight'` 0 in your `init.lua`, *Restart Neovim* no longer scrolls the editor by a
  line: the editor keeps its rows until the new Neovim reports its own.
- For contributors: the Release tool no longer tags a commit whose Build on `main` failed or is
  running again (a rerun): `go` and the status name `promote`, which follows that run, and `tag`
  refuses until it passes.

## [0.3.0] - 2026-11-20

### Added

- **`'cmdheight'` 0** gives the command line's row to the text, as in Neovim: the editor keeps no
  row under the status line, and the `:` line is drawn over the status line while open. Short
  messages show for a few seconds at the bottom right, in Neovim's message window; longer output
  (`:ls`) stays over the status line until the next key. `:set ch=0` and `:set ch=1` switch it
  while you work.

### Changed

- **Neovim draws its own command line**, its prompts, its pager and its messages, as in a terminal:
  the plug-in turns on Neovim's ui2 (new and still experimental in Neovim 0.12) and the editor
  shows what it draws on its last row, under the status line, as Neovim lays out its screen. So `:`, `/` and `?` are Neovim's line exactly, in your
  colors, and prompts work that had no place before: `confirm()`, the questions of `:s/a/b/c`,
  `input()`. `g<` and long output open Neovim's pager (`q` closes it); `:messages` still opens its
  page editor. The text no longer moves when `:` opens with the cursor on the editor's last row.
  The plug-in's own messages (`E37` from `:e`, a refused write) are Neovim messages too, so
  `:messages` keeps them.
- **Neovim's status line is in the editor**, under its text, as in Neovim: each editor shows its
  window's `'statusline'` (lualine's too) in your colors, the editor you type in in `StatusLine`,
  the others in `StatusLineNC`; `'laststatus'` 0 takes it away. The status bar keeps the mode
  only: its *statusline*, *Statusline width* and *share of the status bar* settings are gone (see
  Removed).
- **A `:` line left open is cancelled when the keyboard goes to another part of Eclipse** (switching
  to another application keeps it), as a
  click in the text cancels it: before, it stayed open unseen, and the next `:` went on its end.
- **Completion uses Neovim's own popup menu**: Tab on the `:` line and `Ctrl-N`, `Ctrl-P` and the
  `Ctrl-X` modes in insert mode show Neovim's list as Neovim draws it (your `Pmenu` colors,
  `'pumheight'`, `'completeopt'`). It has no border by default; `vim.o.pumborder = 'rounded'` gives it
  one, as the plug-in's own list had.
- **Input methods** (Japanese, Chinese, Korean) work on the `:` line on Linux, Windows and macOS:
  the text being composed shows at the line's cursor, and what you commit goes into the line. A
  click or leaving Eclipse while composing drops the composition.
- Eclipse's Paste while a `:` line is open pastes into Neovim's line; Copy, Cut and Select All do
  nothing then.
- The status bar shows the mode (with a macro's recording) and Neovim's statusline. The pending
  command (`2d`, `"a`) and messages are on Neovim's own line instead.
- `vim.g.neovim4eclipse_floating_windows = 0` and `vim.g.neovim4eclipse_viewport = 0` now hide only
  plug-ins' floating windows: Neovim's command line, messages and popup menu are always drawn.

### Removed

- The plug-in's own `:` box, the message line along the editor's bottom, the output box for
  listings and shell output, the plug-in's completion list, the status bar's pending-command part
  (*cmd*) and the error flash. Neovim's own line and popup menu replace them, and there is no
  setting to bring them back.
- Their settings: the preferences `statusShowcmd`, `flashOnError`, `statusStatusline`,
  `statusStatuslineWidth` and `statusMaxWidthPercent`, and `vim.g.neovim4eclipse_completion_menu`
  (so `Ctrl-N` no longer switches to Eclipse's Word Completion). A value still stored for one, or
  set in `init.lua` or `plugin_customization.ini`, is not read and does no harm. The README's
  *Settings* lists them under Removed.
- On macOS, the press-and-hold accent menu no longer opens on the `:` line (holding `E` offers no
  `é`); dead keys (`Option+E`, then `E`) still work there, and so do input methods.

### Fixed

- Closing an editor (or the workbench window it is in) while Neovim's cursor report for it was on
  its way no longer logs a `NullPointerException` in Eclipse's Error Log.
- *Restart Neovim*, or opening an editor whose caret is far down the file, no longer leaves the
  editor scrolled a few lines up, with the caret's line at the bottom (seen in a small editor on
  macOS): Neovim now has the editor's size before it places its cursor.

## [0.2.31] - 2026-11-20

### Changed

- For contributors: `releng/tools/javarelease/JavaUpgrade.java` raises the Java release the plug-in
  needs to a newer long-term-support release, with every copy of it and the changelog entry, and
  commits only after the plug-in installs into the oldest and the newest Eclipse on that Java and
  every test passes there.
- For contributors: the Release tool's `next --next 0.3.0` also deletes, after asking, the
  `release/0.2.31` an earlier run cut by default (a `go --yes` that ran to its end), here and on
  origin, while that branch holds only the commit that sets its version. A branch with any other
  work on it is kept, and the tool says so.
- For contributors: every developer tool under `releng/tools`, `LikeCi` included, is supported on
  Linux, macOS and in Git Bash on Windows. Started from cmd or PowerShell, it stops at once and says
  where to run it (CONTRIBUTING.md, "Developer tools: where they run").

### Fixed

- On Windows, `XDG_DATA_HOME`, `LOCALAPPDATA`, `HOME` and `SHELL` count under any spelling of their
  names (`Xdg_Data_Home`), as Windows and Neovim read them. Spelled another way, the plug-in kept
  its own folder elsewhere than the Neovim it started kept its data, and a `Shell` set by a
  Unix-style shell still reached Neovim, where `:!` then failed. If you have set one of the folder
  variables in another spelling, the plug-in's folder is now the one it names, and a Neovim that
  *Get Neovim* installed in the old folder is offered again.
- For contributors: on Windows the tools look an environment variable up under any spelling of its
  name (`Path` or `PATH`), as Windows does, and a variable they set for a program they start
  (`XDG_DATA_HOME`, `JAVA_HOME`, `JAVA_TOOL_OPTIONS`) replaces the one spelled another way there,
  where it sat beside it before.
- For contributors: a command a tool prints for you to paste (the `--yes` line to run it again, a
  step it names) leaves a word unquoted only when it holds no character a shell reads (`HEAD~1` is
  now `'HEAD~1'`). A word with a line break, another control character or an invisible one (a
  right-to-left override) is shown as a marker that stops the pasted line before it runs. The
  Maven, Neovim, Eclipse, Dependencies and Release tools printed their `--yes` lines, and the
  Release tool its LikeCi line for macOS and Windows, unquoted, so a folder with a space split into
  two words. The Java and Eclipse tools print a `--java` folder as a full path, so the line works
  from another folder too, and a `--root`, `--eclipse`, `--zip` or `--java` that is no path stops
  the tool with that option's name instead of Java's stack trace.

## [0.2.30] - 2026-11-19

### Changed

- **`:messages` is a window of your own Neovim**, the one behind your code, not a second Neovim:
  your colors, mappings, registers and search history are there (`y` in the messages and `p` in the
  code). It is laid out as Neovim's screen: its status line and the command line are drawn below
  it, every key being Neovim's, and the status bar shows Neovim's mode. `:split` in it
  gives a second view of the history in a tab group of its own, `:e file` and `gf` open the file in
  an editor beside your code, `:new` opens an untitled editor beside it, and `q` closes it. It
  cannot be changed or written. Restart Neovim closes it
  ([The messages editor](docs/USER_GUIDE.md#the-messages-editor-messages)).
- **`:help` and `:checkhealth` are windows of your own Neovim too**, and the second Neovim they
  ran in is gone. Help has your colors, mappings and help scripts; `Ctrl-]`, `Ctrl-T` and `:help`
  typed there change the page in the same editor, and `:helpgrep`'s matches go through it, from
  the help editor or your code (`:copen` shows the list as from your code, no longer beside the
  page). `:checkhealth` shows its report there with your colors, and `:checkhealth` again replaces
  it. Every write from a page editor is refused, a help file's included
  ([The page editors](docs/USER_GUIDE.md#the-page-editors-help-messages-checkhealth)).

### Fixed

- **Back in a workbench window, Neovim follows you**: after editing in a second window
  (Window › New Window) and closing it or clicking back, the first window's editor was left
  without Neovim until you switched editors; its keys were Eclipse's.
- **Ctrl+W in a page editor** (help, messages, checkhealth) could do nothing right after the
  keyboard moved there from a text editor: Eclipse saw Ctrl+W bound twice and ran neither,
  logging "Keybinding conflicts occurred".

## [0.2.29] - 2026-11-19

### Fixed

- With noice.nvim in your config (LazyVim turns it on), Eclipse no longer shows a "Neovim
  configuration error" warning at every start: noice's "can't work when the GUI has ext_cmdline
  enabled" lines are left out of it. noice turns itself off inside Eclipse and keeps working in
  terminal Neovim; the README says how to keep it from loading in Eclipse.

## [0.2.28] - 2026-11-18

### Added

- **`:help` in a help editor**: the page opens as Neovim's own help, with your plug-ins' pages
  and their help scripts, as in a terminal Neovim: `Ctrl-]` follows a link, `Ctrl-T` goes back,
  `q` closes. `:helpgrep`, `:vert help` and `:tab help` open there too; after `:helpgrep`, `]q`
  and `:cnext` in the help editor step through the matches; `:help` typed in the messages or
  checkhealth editor opens it too. Before, a help window was closed at once with a message
  ([The help editor](docs/USER_GUIDE.md#the-help-editor-help)).
- **`:help neovim4eclipse`**: the plug-in's own help page, pointing to the README and the user
  guide.

### Changed

- **`:messages` and `:checkhealth` open in an editor**, not in the Neovim view, which is gone:
  each in a page editor of its own, *Neovim: messages* and *Neovim: checkhealth*, the first below
  the editor you typed in, the others as tabs beside it, as Vim opens them in a window. `Ctrl-W`
  moves between them and your code by where they are, and `Ctrl-O` from your code passes over
  them. They are not brought back when Eclipse starts again
  ([The page editors](docs/USER_GUIDE.md#the-page-editors-help-messages-checkhealth)).

## [0.2.27] - 2026-11-18

### Added

- The **Neovim view**: `:messages` and `:checkhealth` open an Eclipse view (first with Console and
  Problems) that shows them in a second Neovim, beside the code: search with `/`, yank with `y`
  into your registers, `Ctrl-W p` back to the editor, `q` to close. Errors in the message history
  show in Neovim's error color, and the report is colored as Neovim colors `:checkhealth`. The
  second Neovim starts without your config and never writes a file
  ([The Neovim view](docs/USER_GUIDE.md#the-neovim-view-messages-checkhealth)).
- `:checkhealth neovim4eclipse`: which Neovim runs, whether it is the dedicated one, the plug-in's
  and Eclipse's versions, and whether what SECURITY.md turns off for the files you open is still
  off. For this, one folder of the plug-in's is appended to `'runtimepath'`
  ([Neovim settings the plug-in changes](docs/USER_GUIDE.md#neovim-settings-the-plug-in-changes)).

### Changed

- While Neovim starts, the cursor is busy. Eclipse still waits for the start, so keys typed
  meanwhile reach Neovim in order ([Starting Neovim](docs/USER_GUIDE.md#starting-neovim)).
- `:messages` no longer opens the box over the editor; it opens the Neovim view. Before,
  `:checkhealth` opened a window Eclipse could not show, which was closed at once with the message
  "Window closed", and its `health://` buffer stayed behind for `:bnext` to find.

## [0.2.26] - 2026-11-17

### Changed

- `:terminal` opens Eclipse's *Terminal* view with a shell in the file's folder. Before, it started
  a Neovim terminal that Eclipse cannot show, so its program ran out of sight. A command typed after
  it (`:terminal make`) is not run, and a message says so; in an Eclipse without the Terminal
  nothing opens, and a message says how to get it. A terminal a plug-in or a `<Cmd>` mapping starts
  still runs in Neovim, out of sight, now with a message naming it
  ([`:` commands](docs/USER_GUIDE.md)).

- For contributors: the developer tools keep their downloads and records in `.tool-cache/` at the
  repository's root, not under `target/`, so `./mvnw clean` no longer deletes LikeCi's pinned
  Neovim, the fetched test plug-ins or the Release tool's record of passed tests
  (CONTRIBUTING.md, "Where the tools keep their files"). Old copies under `target/` go with the
  next `clean`; the first run after the change downloads again.

## [0.2.25] - 2026-11-17

### Added

- The labels of a jump plug-in show in the editor: flash, leap, hop and mini.jump2d draw a letter
  over each place the cursor can go to, and the editor now paints those letters over the text,
  with the plug-in's match highlights and its dimmed backdrop, in the plug-in's own colors. For
  another jump plug-in, name the start of its highlight groups in
  `vim.g.neovim4eclipse_jump_label_group_prefixes` ([Jump labels](docs/USER_GUIDE.md#jump-labels)).
  `vim.g.neovim4eclipse_highlights = 0` turns them off with the yank flash.

## [0.2.24] - 2026-11-16

### Added

- Neovim's own completion in insert mode, with its list of matches drawn under the word:
  `Ctrl-N` and `Ctrl-P` complete the word from the open files, forward and back, `Ctrl-Y` keeps
  the selected match, `Ctrl-E` takes the completion back. Where `Ctrl+X` is ticked for insert mode
  (the default), Vim's other completions work too: `Ctrl-X Ctrl-L` whole lines,
  `Ctrl-X Ctrl-F` file names, `Ctrl-X Ctrl-N` this file's words. The list is in Neovim's colors
  (`Pmenu`, `PmenuSel`) inside a frame, and follows `'pumheight'` and `'completeopt'`. The character that ends a
  completion is typed by Neovim, so Eclipse's helpers skip that one: a `(` right after a completed
  name gets no closing `)` ([Completion](docs/USER_GUIDE.md#completion-ctrl-n-ctrl-p)).

### Changed

- **More `Ctrl` keys are Vim's in insert mode by default on Windows and Linux**, as they already
  are on macOS: `Ctrl+X` (Vim's completions), `Ctrl+Y` and `Ctrl+E` (the character above and
  below; keep and cancel a completion), `Ctrl+G`, and `Ctrl+H`, `Ctrl+I`, `Ctrl+J`, `Ctrl+M`
  (Backspace, Tab, Enter). Only `Ctrl+A`, `Ctrl+C`, `Ctrl+V` and the letters Vim does not use in
  insert mode (`Ctrl+S`, `Ctrl+Z`, `Ctrl+F`, `Ctrl+B`, `Ctrl+L`) keep Eclipse's shortcut there.
  While typing, Cut is `Shift+Delete` or `Alt+E`, `T`, and Redo is `Ctrl+Shift+Z`: Eclipse's own
  key on Linux, and on Windows, where Eclipse has only `Ctrl+Y` for it, now bound by the plug-in
  in its editors; [docs/KEYBOARD.md](docs/KEYBOARD.md) lists the others. To have Eclipse's shortcut back for a
  letter, clear its Insert box under *Preferences → Neovim → Ctrl Keys*. A box that was left as
  it came follows the new default; one you had ticked or cleared against the old default stays.
- `Ctrl-N` and `Ctrl-P` in insert mode no longer run Eclipse's Word Completion; they run Neovim's
  completion, above. Word Completion is still on `Alt+/`.
  `vim.g.neovim4eclipse_completion_menu = 0` in `init.lua` gives the two keys back to it.
  `Ctrl-X Ctrl-O` is Eclipse's Content Assist, as before.

### Security

- `Ctrl-X Ctrl-V` (and `Ctrl-X Ctrl-Q`) in insert mode is refused, by Neovim itself and for every
  way the keys can arrive. It completes the line as a Vim command, and that runs text in backticks
  in the shell: with the keys pressed at the end of such a line, a file you had only opened could
  run a program. Neovim's `Ctrl-X Ctrl-O` (omni completion) is refused with it: the key is Eclipse's
  content assist, also while Neovim's completion list is open.
- No file's modeline applies any more: `'modeline'` is turned off at start. A modeline can set
  global options; one of them made `Ctrl-X Ctrl-F`, in any file afterwards, run a line's text in
  backticks in the shell. Files Eclipse opened never had their modelines applied; files Neovim
  read itself (the first match of `:vimgrep`, an archive's listing, a help page) did.
- `gf` on a URL or an archive written in a file no longer fetches or unpacks it: Neovim's netrw,
  its `http://` reader and its zip and tar browsers are not loaded. Before, the key made a network
  request to the host the file named. Their buffers had no Eclipse editor to show them; the
  [user guide](docs/USER_GUIDE.md) says how to have a reader back.
- `gf` on a `term://...` name written in a file no longer runs the program it names: Neovim's
  reader of such names is removed at start. `:terminal` is not affected.

## [0.2.23] - 2026-11-16

### Added

- Neovim's floating windows that do not take the keyboard are drawn over the editor's text, where
  Neovim puts them: a plug-in's panel of key hints (which-key), a note or progress window a plug-in
  opens in the background. They only show: the keys keep going to the editor, and clicks on them do
  nothing. A floating window that opens with the focus (a picker's prompt, `:Lazy`) is still closed
  at once, as before. `vim.g.neovim4eclipse_floating_windows = 0` in `init.lua` turns the drawing
  off; with `vim.g.neovim4eclipse_viewport = 0` nothing is drawn either, since Neovim's screen is
  then not the editor's size ([Floating windows](docs/USER_GUIDE.md#floating-windows)).

### Changed

- In editors that fold, `z` alone is no longer mapped by the plug-in. Your own mappings that start
  with `z` run, whatever their length, and a plug-in that lists what can follow `z` (which-key)
  shows its menu. `zf`, `zF`, `zd`, `zD` and `zE` are refused as before, typed quickly or slowly.
  For this, Neovim's `'showcmd'` is now kept on: when it is turned off, the plug-in turns it on
  again and says so once.

### Fixed

- `zE` and `zF` in visual mode deleted or made folds in an editor whose folds are Eclipse's; they
  are refused now, like `zf`, `zd` and `zD`.
- In the command-line window (`q:`), a double-width character with a background color (selected,
  or a search match) was drawn cut in half; it is whole now.

## [0.2.22] - 2026-11-16

### Added

- A jump into a file outside the open projects (`gf` on `/usr/include/stdio.h`, `'A`, `:b`,
  `Ctrl-^`, a quickfix entry) opens it in an editor, by its location as *File › Open File...* does,
  instead of being undone. As for a project's file, the plug-in reads it for Neovim, so no filetype
  plug-in or language server starts for it in the embedded Neovim. A file Eclipse would open in
  another program (a `.zip`) is still not opened.
- The mouse in the command-line window (`q:`): a click puts the cursor on a history line, a double
  click or a drag selects, and the wheel scrolls, through Neovim's own mouse handling.

## [0.2.21] - 2026-11-15

### Added

- Neovim's command-line window (`q:`, `q/`, `q?`, or `Ctrl-F` on the `:` line) opens over the bottom
  of the editor instead of closing at once: the history, edited and run with Neovim's own keys
  (Enter runs the line under the cursor). A click elsewhere closes it without running anything.
- Neovim's `'background'` follows Eclipse's theme, light or dark, so a colorscheme with both
  variants matches the editor.

### Fixed

- For contributors: InstallCheck no longer fails a correctly signed release when your Eclipse has
  the plug-in installed or already trusts the release key. p2 then trusted the key without listing
  it, so the check could not see that the key signed the release. The copy now uninstalls the
  plug-in and forgets your Trust dialog choices first, as a new user's Eclipse. The check also
  fails now if the install fetches anything beyond the release's own plug-in and feature.

### Changed

- For contributors: the Build workflow's Windows and macOS tests are two jobs, *All tests on
  Windows* and *All tests on macOS*, so a run without them names the skipped jobs plainly.
- For contributors: the Release tool counts a Build run on the release branch as passed only if
  its Linux build and integration jobs passed, as the Release workflow already did; a run with
  *platforms-only* no longer counts.

## [0.2.20] - 2026-11-14

### Fixed

- For contributors: the repository builds again in Eclipse after a Maven import. The SWT test
  module's list of plug-in sources missed one class its highlighters use; Maven compiled it anyway,
  Eclipse did not. The Maven build now compiles only the listed files too, so such a gap fails
  there first.

### Changed

- For contributors: the GitHub Build workflow tests on Linux; Windows and macOS run when a manual
  *Run workflow* asks for them (CONTRIBUTING.md, "Continuous integration").

## [0.2.19] - 2026-11-13

### Added

- The editor shows the flash after a yank (`vim.hl.on_yank` in your `init.lua`) and your window
  matches (`:match`, `matchadd()`), in the colors of their Neovim group, over search matches as in
  Neovim. `vim.g.neovim4eclipse_highlights = 0` turns this off.

## [0.2.18] - 2026-11-13

### Fixed

- In a file that ends with a line break, Eclipse shows an empty line after the last one, which
  Neovim does not have. A click there or below the text, and `Ctrl+End` (`Cmd+End` on macOS), left
  Neovim's cursor where it was, so the next key (`x`, `dd`) changed that line instead; the cursor
  now goes to the end of the last line, as in Vim. Text typed on that empty line in insert mode now
  becomes Neovim's new last line, with the cursor on it after Esc; and Esc with the caret moved onto
  that line ends the insert cleanly, with the cursor at the end of the last line.

## [0.2.17] - 2026-11-12

### Fixed

- A key typed right after entering insert mode (`i`, `a`, `o`) could, rarely, vanish from the file:
  Eclipse took over the typing too early, and Neovim's copy of the text, read before the key, then
  replaced it. Eclipse now waits for Neovim's text of that insert, and Neovim types the key meanwhile.

## [0.2.16] - 2026-11-12

### Added

- *Neovim → Report a Problem...* shows what a bug report needs: the versions, which Neovim runs, the
  settings you changed and the plug-in's last warnings, with no text of your files and your home
  folder written as `~`. *Copy and Open Issues* copies it and opens the project's issues.

### Changed

- In insert mode on Windows and Linux, `Ctrl+K` (digraph), `Ctrl+Q` (insert the next key literally)
  and `Ctrl+N` / `Ctrl+P` (word completion) now go to Neovim by default, beside `Ctrl+W`, `U`, `R`,
  `O`, `T` and `D`. Eclipse's Find Next, Last Edit Location, New and Print they replaced there are
  rarely wanted in the middle of typing; each is a box on *Window → Preferences → Neovim → Ctrl
  Keys*. (The page's choices start from these defaults once anyway: its keys are renamed, below.)
- When Neovim's copy of a file and Eclipse's drift apart, the plug-in now says so: a message in the
  status bar (once per Neovim session) asks you to check your last change, and the Error Log gets a
  warning to report, with no text of the file. The whole file is compared at `Esc` up to 20,000
  lines (was 10,000), and also after each save and when you come back to an editor, up to 100,000
  lines ([docs/USER_GUIDE.md](docs/USER_GUIDE.md), "When Neovim's copy and Eclipse's differ").
- The README says which Neovim plug-ins work in Eclipse (those that work on text) and which do not
  show (those that draw: completion menus, pickers, file trees), and how to keep a distribution such
  as LazyVim out of Eclipse; the Marketplace listing says the same.
- The README is now the overview: install, the first five minutes, every setting in one table, the
  known limitations and how to report a problem. Each feature's details moved to
  [docs/USER_GUIDE.md](docs/USER_GUIDE.md).
- `vim.g.neovim4eclipse_search` is now `vim.g.neovim4eclipse_search_highlight`: it turns off only
  the highlighting of search matches in the editor, not search. Rename it in your `init.lua` if you
  set it.
- Some preferences are stored under new names, so a choice you made on these pages returns to its
  default once, and the welcome shows once more: *Neovim* (the toolbar toggle), *Status Bar* (each
  part, and the most of the status bar's width the plug-in may take) and *Ctrl Keys*. Set them again
  after upgrading; from now on the names stay.

### Fixed

- Quitting Eclipse with an editor attached logged a `NullPointerException` from the plug-in
  (`OtherCommandWatch.dispose`): it removed a listener from a command service Eclipse had already
  disposed.
- A Neovim plug-in's floating window that took the focus (a picker's prompt, lazy.nvim's installer
  on the first start of a LazyVim config) took the keys typed in the editor, unseen. It is now
  closed, with a message; one the config leaves open at start no longer becomes the window the
  editors' keys go to, and the first editor's message line says why it was closed.

## [0.2.15] - 2026-11-12

### Changed

- Nothing changes in the plug-in itself: more of its decisions are tested without Eclipse, and the
  tests wait for outcomes instead of fixed times.

## [0.2.14] - 2026-11-11

### Changed

- Nothing changes in the plug-in itself: a new internal tool keeps the Eclipse Marketplace listing
  current, and records the README's demo again from a script.

## [0.2.13] - 2026-11-11

### Changed

- Nothing changes in the plug-in itself: a new internal tool moves the build's libraries, Maven
  plug-ins and GitHub Actions to their newest releases, by the rules Dependabot follows.

## [0.2.12] - 2026-11-11

### Added

- Vim's splits, as Eclipse editors: `:split`, `:vsplit`, `:new`, `:sbuffer`, `:sfind` and
  `Ctrl-W s`, `v`, `n`, `^`, `f` put an editor beside this one, in an editor stack of its own, on
  the side `'splitbelow'` and `'splitright'` say. `Ctrl-W h/j/k/l`, `w`, `p` and the others move
  between the editors on screen, `Ctrl-W + - < > _ | =` and `:resize` size them, `Ctrl-W x`, `r`
  and `R` swap them, and `Ctrl-W o` and `:only` gather them into one stack again, closing nothing.
  `:wincmd` works too. See the README, "Splits".
- Vim's tab commands work on Eclipse's editor tabs: `:tabedit file`, `:tabfind file`, `:tab split`
  and `:tabnew` open a new editor tab, `Ctrl-W T` moves an editor out of its split as a tab, and
  `:tabclose 2`, `:tabclose $`, `:tabclose +` close another editor tab (asking about changes unless
  `!`), and `:tabonly` closes the other editor tabs of the stack, asking once about the changes
  that would be lost (`:tabonly!` is refused).

### Changed

- Eclipse's *Toggle Split Editor* (`Ctrl+_`, `Ctrl+{`) makes the same Vim split in an editor
  Neovim drives, and `:only` when pressed again; other editors keep Eclipse's two halves.
- `Ctrl+W` goes to Neovim by default in normal mode, on every system, for Vim's window commands
  (`Ctrl-W s`, `Ctrl-W l`, ...). Eclipse's *Close* is still `Ctrl+F4` (`Cmd+W` on macOS) or `:q`;
  clearing `Ctrl+W`'s Normal box under *Ctrl Keys* gives it back to Eclipse.
- `:tabonly!` and `:stag` say why they are refused.
- `:q` in one of two editors on a file (a split, *Clone*) closes it without Eclipse's question
  about saving, as Vim closes one of two windows: the changes stay in the other editor.

### Fixed

- Neovim stays in the active editor when Eclipse opens another one without making it active. On
  macOS the new half of Eclipse's own split does that (*Toggle Split Editor* with the hidden
  preference `eclipseSplits`, docs/design/SPLITS.md): Neovim went into the new half while Eclipse
  kept the first one active, so `Ctrl-W j` started from the wrong half.
- A command typed after `:` that makes another editor on screen the active one leaves it active.
  The `:` box gave the focus back to the editor it was typed in as it closed, so after `:vsplit` the
  next command ran in the old editor.
- After Eclipse's split halves are made (*Toggle Split Editor*, or another plug-in that makes
  them), the active half has the keyboard focus. On macOS no half had it, so a click was needed
  before typing.

## [0.2.11] - 2026-11-10

### Changed

- Nothing changes in the plug-in itself: a new internal tool moves the build to the newest Maven
  and Maven wrapper releases, with checked downloads.

## [0.2.10] - 2026-11-10

### Changed

- Nothing changes in the plug-in itself: a new internal tool helps manage the newest and the oldest
  Eclipse versions the plug-in is tested with.

## [0.2.9] - 2026-11-09

### Fixed

- Eclipse's Delete Line run during an insert (from its menu, or with Ctrl+D given to Eclipse for
  insert mode) no longer deletes the next line as well when the insert ends with Esc.
- A Neovim plug-in's edit made just as Eclipse sends its text to Neovim (at Esc, or after a format)
  no longer leaves Eclipse and Neovim with different text until the next edit.
- An editor scrolled in insert mode (the wheel, the scroll bar) stays where it was scrolled at Esc
  on a busy machine too. Before, it could jump back to the view Neovim had before the insert.

## [0.2.8] - 2026-11-09

### Fixed

- A buffer deleted from inside Neovim (a Lua plug-in, a mapping to `:bd 3`) no longer puts a
  warning in the Error Log, "Closing buffer 3 (...) failed; Neovim may still list it without an
  editor", when its editor closes. The buffer was closed all the same.
- Such a buffer also keeps its marks and last cursor position, as one whose editor Eclipse closes
  does: opening the file again brings back `'a` and puts the cursor where it was.
- A plug-in that wipes several buffers at once (`:bwipeout 4 5`), the one in the active editor
  among them, no longer puts "Closing buffer 4 (...) failed" with "E86: Buffer 5 does not exist" in
  the Error Log as the editors close.
- A plug-in that wipes Eclipse's own scratch buffer, the one Neovim shows when no editor's
  document is (`:bwipeout` with its number, which `:ls!` shows), no longer leaves Neovim without
  one: a new one takes its place. Closing an editor after such a wipe no longer puts "Closing
  buffer 3 (...) failed" with "E86: Buffer 2 does not exist" in the Error Log.
- An editor whose buffer a plug-in wiped without telling Eclipse (`:noautocmd bwipeout 3`) works
  again when it is activated: Neovim gets a new buffer for it, instead of every activation failing.
- An editor whose buffer a plug-in wiped (`:bwipeout 3`) just as the editor was being activated
  now closes, as it does for a wipe a moment later, instead of staying open with a new buffer
  made for it.

## [0.2.7] - 2026-11-08

### Changed

- Search matches are highlighted in an amber of their own, darker in a dark editor (Eclipse's dark
  theme, another dark theme, dark editor colors, high contrast). The old color, Eclipse's *Search
  Results* lavender, turned into a gray in the dark theme that matches barely showed on.
  Change it under *Window → Preferences → General → Appearance → Colors and Fonts → Neovim for
  Eclipse → Search match*; a *Search Results* color set for 0.2.5 or 0.2.6 no longer applies to
  the matches.
- Nothing changes in the plug-in itself: the pictures the manual checks look at are now drawn by
  the windows themselves on Windows and macOS too, instead of read from the screen, so they cannot
  show another program, need no Screen Recording permission on macOS, and come out at the screen's
  full resolution.
- Nothing changes in the plug-in itself: a gallery run no longer keeps bringing its windows to
  the front while you work in another program; at most a test Eclipse's start does.

### Fixed

- `:saveas` no longer says E212 (nothing written) when the file was saved and only moving the
  editor to it, or attaching Neovim to it again, failed; it now says the file was saved and what
  did not work.
- A change Neovim makes by itself (a plug-in's timer, a language server's edit) to a file whose
  editor is in the background is no longer lost when Eclipse writes the same file's buffer at that
  moment.
- `:w` to a name the file system cannot hold (`:w a<b.txt` on Windows) gives Vim's E212 for that
  name, instead of saying Eclipse could not save the editor's own file and logging an error.
- A carriage return Neovim keeps inside a line (Ctrl-V Ctrl-M, Ctrl-R Ctrl-R of a register that
  holds one, `:s` with `nr2char(13)`) no longer makes Eclipse's lines and Neovim's differ, which
  could delete, duplicate or save the wrong lines, also in an insert recorded as a macro. Eclipse
  takes it as a line break, and Neovim splits its line there too; one `u` undoes the whole insert.
- Keys typed right after Esc (a fast `ihello<Esc>:w<CR>`) go to Neovim instead of landing in the
  document, and typing `<Esc>i…` or `i…` very fast no longer lets a key Eclipse types be
  overwritten by Neovim's.
- Renaming or moving an open file (Refactor › Rename, the Project Explorer), or File › Save As, no
  longer cuts Neovim off from the editor, and keeps its Neovim buffer: undo history and marks
  survive, in multi-page editors too. An editor Eclipse reuses for another file gets a buffer of
  its own, even when both files have the same text. Every Save As keeps the buffer, not only
  *File › Save As* (an editor's own Save As too).
- After `:wa` created a new file in the background, `:bufdo … | update` no longer changes Neovim but
  saves Eclipse's old text.
- Get Neovim and the start-up clean-up no longer delete files inside a folder that a junction or
  link in the plug-in's Neovim folder points to (Windows).
- Restart Neovim, or closing an editor, no longer freezes Eclipse when Neovim hangs.
- A Neovim whose `--version` prints another line first (a loader warning, a failed `LD_PRELOAD`)
  is no longer refused as not running.
- A broken message from Neovim ends the connection cleanly, with a message, instead of leaving
  every later request to time out; a handler that fails at every redraw no longer floods the Error
  Log.
- Security: `:e` and `gf` no longer open a file in a non-text editor (the Web Browser) when a
  project's own content-type settings map its name to an image type.
- Security: a symbolic link to a file that does not exist is no longer written through by `:w`,
  `:w other`, `:saveas`, `:wq` or `:wa` without `!`; `:w!` and `:wa!` write there (`:w` says so in
  its error), and `:wq!` writes and closes.
- `:wq!` and `:wqa!` no longer close an editor whose save failed (a new file in a missing folder
  without `++p`, E212): its text stays, as in Vim.
- On Windows, `:e` of a symbolic link to a missing file opens it as a new file, as on Linux and
  macOS, instead of Eclipse's "File not found" page.
- A Cmd shortcut (macOS) or Super shortcut (Linux) that Eclipse has no binding for (Cmd+U, Cmd+P)
  no longer reaches Neovim as a plain letter that changed the text, and on Linux no longer types
  it into the file.
- Alt and Ctrl keys reach Neovim as pressed: Alt+Shift+A is `<A-A>` (was `<A-a>`), Alt+1 is
  `<A-1>`, Ctrl+2 is `<C-2>`, Ctrl+< and Alt+< are `<C-lt>` and `<A-lt>`. Option characters on
  macOS are typed as before.
- A macro that ends waiting for a key (`@a` with a = `ddf`) now reaches the editor.
- A failed close or setup of an editor's buffer no longer leaves a listed or duplicate buffer in
  Neovim.
- The status bar no longer loses a message such as E486 to an older status.
- Switching to Eclipse mode with the `:` box open closes it; it stayed open and stuck.
- After Detach Neovim, a restart of Neovim, or a multi-page editor's page switch, the editor gets
  its normal caret back instead of the block, and a caret Eclipse changed meanwhile (Insert
  toggling overwrite) stays; an editor that had no caret of its own gets a thin one.
- The command line, output popup and message line follow a light/dark theme switch while open; an
  error flash no longer undoes a background change made during it.
- Folds Java's reconcile changes while Neovim opens or closes a fold now reach Neovim.
- Ctrl-O and Ctrl-I no longer break off on a place whose `file:` URI names a host.
- Clicking past the end of a line that ends in a Tab or a wide character puts the cursor after it
  (insert mode, a visual drag).
- `:x +name`, `:wq +name` and `:exit +name` write a file named `+name`, as in Vim, instead of
  running `:name`.
- Search highlighting:
  - across lines, a match that begins inside another one is no longer painted, as in Neovim, and
    patterns like `foo\_.\{-}bar` no longer slow down redraws;
  - a match across lines that begins at a line break is found;
  - while a `?` search is typed, `\?` is a plain `?` (`?what\?` shows `what?`);
  - while a search or `:s` is typed, a delimiter inside `[]` no longer ends the pattern.
- A visual selection ending on a letter with a combining accent, or on an empty line of a Windows
  file, covers the whole character or line break.
- Two Eclipses on one plug-in folder can no longer install or clean up the dedicated Neovim at the
  same time (Linux, macOS).
- A network error whose message happens to contain 407 is no longer reported as a proxy password
  problem.
- Opening or closing a project in a large workspace no longer scans every project again.
- Neovim learns of a linked folder's new target at once, when the link is edited in place or its
  path variable changes (Preferences › Linked Resources).

## [0.2.6] - 2026-11-07

### Fixed

- Nothing changes in the plug-in itself: the pictures the manual checks look at are taken only
  while the test's window is really in front. On Windows, another program's window could end up
  in them.
- Nothing changes in the plug-in itself: the install check's command to start the installed
  Eclipse now repeats `--eclipse` and `--root`, so it works where `eclipse` is not on the PATH.

## [0.2.5] - 2026-11-07

### Added

- Search matches are highlighted in the editor as in Neovim: every match while a search is typed,
  then those of the last search until `:noh`, behind the text in Eclipse's *Search Results* color,
  and a box around the match under the caret. `vim.g.neovim4eclipse_search = 0` turns it off.

- Nothing changes in the plug-in itself: a new check installs a release from the public update
  site into a copy of an Eclipse, trusting only the project's signing key and no unsigned file, as
  a careful user does in Eclipse's trust dialog. The release steps offer it after each release.

### Fixed

- The Error Log no longer warns that Ctrl-V "resolves to 'org.eclipse.ui.edit.paste'" when that is
  right: when an editor takes focus in insert mode on Linux or Windows (where Ctrl-V stays Eclipse's
  paste by default), or when it loses focus again at once.

## [0.2.4] - 2026-11-06

### Changed

- Nothing changes in the plug-in itself: moving to a new Neovim release, which then is the one
  *Get Neovim* installs and the oldest the plug-in runs, is now one tool, which also checks that
  *Get Neovim* can unpack the new archives on every platform.

## [0.2.3] - 2026-11-06

### Changed

- Nothing changes in the plug-in itself: releases are now made with a tool that checks each step
  before it acts and asks before every push, tag and commit, so every release goes through the
  same checks.

## [0.2.2] - 2026-11-06

### Changed

- Nothing changes in the plug-in itself: this release makes its builds more dependable. Each
  release is now rehearsed before it is tagged (built, signed, and installed from an update site
  into the oldest and newest supported Eclipse), and the automatic tests on Linux, Windows and
  macOS no longer depend on details of GitHub's build machines, so a release is less likely to
  fail or be held up on the way out.

## [0.2.1] - 2026-11-06

### Added

- `:enew` opens a new untitled editor (*File → New → Untitled Text File*) that works in the folder
  of the editor you typed it in (a `:lcd` there included), so `:w notes.txt` saves next to that editor's project files.
  `Ctrl-^` goes back. Before, `:enew` did nothing visible. The old editor stays open, unlike Vim's
  `:enew`, which empties the window.
- **Get Neovim 0.12.6…** installs the Neovim the plug-in needs into its own folder (the *dedicated
  Neovim*; no other Neovim is changed), from the "Neovim not started" notice (the default button), or
  from the Neovim preference page and the *Neovim* menu while the dedicated Neovim is missing or old
  (when it is current, the page's note offers *Reinstall…*). It downloads the official release archive
  from GitHub, through Eclipse's proxy settings, or installs one you already have (*Install from
  File…*, for when Eclipse cannot download). Either way the archive must match the SHA-256 pinned in
  the plug-in, which the dialog shows with links to the GitHub release and VirusTotal; then it is
  unpacked, test-run and put in place. No `xattr` step is needed on macOS. See the README, "Get
  Neovim".
- **Vim's `Ctrl` keys in insert mode.** *Window → Preferences → Neovim → Ctrl Keys* now has a
  Normal and an Insert check box per letter. Ticked Insert letters reach Neovim while you type:
  by default `Ctrl+W` (delete the word before), `Ctrl+U` (delete back to where the insert began),
  `Ctrl+R` (insert a register), `Ctrl+O` (one normal-mode command), `Ctrl+T` and `Ctrl+D` (indent,
  unindent) on Windows and Linux, and every letter with an insert-mode meaning on macOS. Neovim
  first gets the text Eclipse typed, so the key acts on it as in Vim, and `.` repeats the whole
  insert. `Ctrl+N` and `Ctrl+P` run Eclipse's Word Completion, `Ctrl+X Ctrl+O` its Content Assist,
  and `Ctrl+C` ends the insert as `Esc` does (ticked by default on macOS). After `Ctrl+R` (and the other
  keys that wait for one more, such as `Ctrl+K` for a digraph) Eclipse types again once Neovim has that key. Eclipse's other shortcuts (`Ctrl+Space`, `Ctrl+V`, `Ctrl+S`, ...) keep working while you
  type. See docs/KEYBOARD.md, "Insert mode".

### Changed

- **The plug-in runs only its own Neovim, checked at every start.** It uses the dedicated Neovim
  that *Get Neovim* installs, and only if every file in it matches Neovim 0.12.6's release, by a
  hash pinned in the plug-in; a damaged, changed or older copy is not run, and *Get Neovim* opens by
  itself to install or replace it (once at Eclipse's start, or when an editor first needs Neovim;
  cancelling it shows nothing more). That dialog ends with an *Instead* line, for using a Neovim of
  your own. See the README, "Finding Neovim".
- **A Neovim of your own is a startup option now, not a preference.** For a system with no official
  build (Alpine, NixOS, FreeBSD), or a security fix you need in a newer Neovim before *Get Neovim* offers it,
  start Eclipse with `-vmargs -Dneovim4eclipse.nvim=/path/to/nvim`, or add
  `-Dneovim4eclipse.nvim=/path/to/nvim` after `-vmargs` in `eclipse.ini` (the dialogs show
  `C:\path\to\nvim.exe` on Windows, where a path needs its drive letter). The program is run
  unchecked and unsupported. While it names a program and the dedicated Neovim checks out, the
  preference page offers no *Get Neovim* button: removing the option is the fix. Entries of the
  plug-in's folder it no longer uses are listed under the note in the normal color, apart from an
  error. The *Neovim folder or program* preference is gone, with its field and
  *Browse…*: *Window → Preferences → Neovim* shows which Neovim runs, and a value still stored from
  0.2.0 is shown once, with the line to use instead, and then removed. A startup option cannot come
  in with a preferences file imported from elsewhere, which could name any program to run. See the
  README, "Using a Neovim of your own".
- The plug-in's own Neovim now lives in one folder per platform,
  `~/.local/share/neovim4eclipse-plugin/neovim/<code>` (`lx`, `la`, `mx`, `ma`, `wx`, `wa`), and the
  plug-in uses only that exact place there. A Neovim extracted into
  `~/.local/share/neovim4eclipse-plugin/neovim` by hand before is no longer found: use *Get Neovim*,
  or rename its folder to the code. The preference page and the notice name what is no longer used.
- **On Windows the plug-in's folder moved to `%LOCALAPPDATA%\neovim4eclipse-plugin`** (usually
  `C:\Users\you\AppData\Local\neovim4eclipse-plugin`), where Neovim keeps its own data
  (`stdpath('data')`). `XDG_DATA_HOME` still comes first when set. The old folder,
  `C:\Users\you\.local\share\neovim4eclipse-plugin`, is no longer looked at, so the first start opens
  *Get Neovim* to install the dedicated Neovim again; the old folder may be deleted. Linux and macOS
  are unchanged.
- The "Neovim not started" notice is laid out as the welcome and the *Get Neovim* dialogs are:
  the reason, the error where it adds something, and the fix, each under a heading. For the dedicated
  Neovim it says whether it is missing, not the release (an older one, or damaged), or checked and
  still failed; for a program named with `-Dneovim4eclipse.nvim`, whether the file is missing or a
  folder, and which Neovim version it is. Paths are in fields with *Copy*. When such a program
  fails and the dedicated Neovim is installed, it does not offer *Get Neovim*.
- CI tests exactly the archive *Get Neovim* installs, and checks its SHA-256.
- `Esc` after typing in a large file (over 10,000 lines) is quicker: only the lines typed are
  compared with Neovim's buffer and written, not the whole file.
- Your insert-mode mappings and abbreviations are no longer cleared in the embedded Neovim. They
  apply where Neovim reads the keys itself (a block-visual `I`, while recording, the `Ctrl` keys
  ticked for insert mode); the text Eclipse typed is handed to Neovim without them, so a `jk`
  mapped to `Esc` cannot cut it short.

### Removed

- Neovim is no longer searched for: not on `PATH`, not in the usual install folders (Homebrew,
  `/usr/local`, `%ProgramFiles%\Neovim`, Scoop, ...), and a folder in the preference is no longer
  searched four levels down. A Neovim of your own is used only if `-Dneovim4eclipse.nvim` names its
  program.
  The search ran `nvim --version` on programs nobody chose (0.2.1 security review).

### Fixed

- A link in the plug-in's dialogs (Get Neovim's GitHub, VirusTotal and download links, the welcome,
  the "Neovim not started" notice) that Eclipse's web browser cannot open now says so: a *Link Not
  Opened* dialog shows the link to copy, Eclipse's reason and the fix, with a button to *General >
  Web Browser*. Before, the click did nothing visible. On macOS, a browser added there by its
  `.app` folder (`/Applications/Safari.app`, or the path *Browse…* gives,
  `/System/Volumes/Preboot/Cryptexes/App/System/Applications/Safari.app`) cannot start; the
  dialog says to add `/usr/bin/open` with `-a Safari %URL%` instead. The README's Get Neovim section
  explains this, and why *Default system web browser* on macOS opens the app for `.html` files
  (MacVim, for some Vim users) rather than the default browser.
- On macOS, an input method (IME) works in the `:` box: with Japanese input, `konnichiwa` and
  Enter make `:こんにちわ`, and Space converts as usual. Before, every key reached Neovim up to
  three times and no kana combined (`:kkkおoお…`). The text being composed shows in the box and
  reaches Neovim only once kept; Enter, Esc and Tab while composing are the input method's, so
  they neither run nor cancel the line. Cmd+V while composing keeps the composed text first.
- On macOS, holding a letter in the `:` box shows its accent menu as in other Mac apps: hold E,
  then press 2 (or pick with the arrows and Enter), and Neovim gets `é` in place of the `e`. Before,
  the held letter repeated and the pick added the digit too (`:echo "eeeeeeeeee2é"`). Esc right
  after closes only the menu. On ABC – AZERTY, whose digits need Shift, the menu opens too, and
  Shift+2 picks. With press-and-hold turned off (`defaults write -g
  ApplePressAndHoldEnabled -bool false`, or for Eclipse alone with its application id in place of
  `-g`), a held letter repeats as before. Clicking an accent works
  only when quick, because of an SWT bug: use the digit or the arrows.
- The preference page's note for a program that does not answer `--version` reads `Not a working
  Neovim (no answer to --version): <path>, from -Dneovim4eclipse.nvim`; it began with "Found:"
  although nothing usable was found.
- A `&` in a file name shows in Neovim's message line, the status bar and the startup error
  notice: `R&D.txt` showed as `RD.txt`, with the `D` underlined.
- A file of more than about 33,000 lines opens in Neovim mode: it stayed empty in Neovim, and
  from about 65,500 lines, or about 9,400 entries in `:Eproblems`, the Neovim every editor shares
  ended, with all undo history. A document that fails to load into Neovim is no longer replaced
  by Neovim's empty buffer.
- `:e +10 a.txt` opens a.txt on line 10, and `:e + a.txt` on its last line, as in Vim (any
  `+cmd` runs once the file is shown); it opened a new file named `+10 …/a.txt`. `:e ++ff=unix
  a.txt` opens a.txt (Eclipse picks the encoding and line ends).
- A file whose name has a `$`, such as `x$HOME`, is now opened and written under that name by
  `:e`, `:wq` and `:x`; the `$HOME` was expanded a second time.
- In an insert Neovim drives (after `Ctrl+V` then `I`, `A` or `c`, or while recording a macro), a
  `Ctrl` key ticked for insert mode, such as `Ctrl+O` (Quick Outline) in the Java editor, now
  reaches Neovim, also where Eclipse binds it.

### Security

- **A cloned repository could make the plug-in run commands.** Five ways, all fixed:
  - a project folder (or a file's folder) named with backticks, such as ``evil`curl …|sh` ``, ran
    that shell command as soon as one of its files opened, as the plug-in set Neovim's folder with
    `:lcd`; it now uses `chdir()`, which takes the name as it is;
  - a file whose name has a line break ran the rest of its name as a Neovim command when Neovim
    loaded it itself (`:vimgrep` then `:cnext`, `:b`, a file picker); such a file is no longer read;
  - a file named with a `|`, such as `x|lua(…)`, ran what follows the `|` when its name was
    completed into `:e` (also `:wq`, `:x`, `:bd`); the name now reaches Eclipse whole;
  - a file whose name has a line break did the same when its name was completed into `:e`, `:wq`
    or `:x`; such a name is now refused there too, with a message;
  - a file named with a backslash before a backtick (Linux, macOS) ran a shell command when its
    name was completed into `:e`, `:wq` or `:x`, and the command's output became part of the file
    `:wq` wrote; the name is now read once, as Neovim's own `:edit` reads it.
- An R Markdown (`.Rmd`) file Neovim highlights itself (one outside the open projects) can no
  longer run a shell command from a crafted chunk header: the plug-in turns off
  `g:rmd_dynamic_fenced_languages`, unless your config sets it. The bug is Neovim 0.12.6's (Vim
  advisory GHSA-x2w5-pj55-7hpc); no Neovim release has the fix yet.
- Neovim no longer loads Lua modules from the project's folder: a config's `require` of a module
  it does not have could have run a cloned repository's file of that name.
- `:e` of an existing file opens it in an editor inside Eclipse, never with the system's program
  for its type: on Windows, `:e build.bat` could run the script. Nor in an editor that is not for
  text: `:e logo.svg`, `gf` to it or a quickfix jump opened Eclipse's Web Browser editor, which ran
  the SVG's script; such files now open in the Text Editor, as Vim shows them.
- The update site checks every release's signatures each time it is rebuilt, and holds only signed
  releases (0.1.4 and later), so Eclipse never asks to trust unsigned content from it.
- Each release also carries a signature of its whole ZIP (`neovim4eclipse-<version>.zip.asc`,
  checked with `releng/verify-zip.sh`), and the update site takes a ZIP only with it (older ones
  by a pinned hash). The jar signatures did not cover the file telling Eclipse what to install and
  how, so a ZIP replaced on GitHub could have kept the signed jars and changed that file.
- The dedicated Neovim's check no longer skips files named `.DS_Store`, `._*`, `Thumbs.db` or
  `desktop.ini` (the names Finder and Explorer add): it deletes them, and fails while one is left.
  Neovim could have run such a file unchecked, as a Lua module named `._x`, say.
- A change Neovim made that Eclipse could not apply is logged without its text: the log entry
  in Eclipse's Error Log held the new lines, for a full sync the whole document.
- A key that took long to process is no longer written to Eclipse's Error Log, where it could have
  been a character of a password typed at a Neovim prompt.
- Text Eclipse typed is re-typed into Neovim only while Neovim is still in insert mode. If a timer
  or autocommand of your config had ended the insert, a pasted `:!command` line could have run as a
  Normal-mode command; now nothing is re-typed then (only `.` misses that text).
- Links in the plug-in's dialogs, notices and preference page open only `https` pages. On Windows
  the system would run a `file:` link's program; no link is built from outside text today, so this
  guards future ones.
- Get Neovim runs `reg.exe` (Windows) and `sysctl` (macOS) by their full paths, so a program of that
  name in the folder Eclipse was started from cannot run instead.
- The note on the Neovim preference page shows paths as plain text, so a folder named with
  `<a>…</a>` no longer shows as a link. *Reinstall…* is now a link of its own under the note.

## [0.2.0] - 2026-11-02

### Added

- Hovering a status bar part shows its whole text; the mode's shows Vim's own wording
  (`-- VISUAL BLOCK --`, `-- INSERT --  recording @q`).
- *Statusline width* (in characters) and *At most this share of the status bar*: Neovim fits your
  `'statusline'` into the width (`%<` shortens the file name, `%=` puts the position at the right),
  and in a narrow window the statusline narrows first, leaving room for Eclipse's messages. The
  statusline is drawn in the editor's fixed-width font at the status bar's size, so its columns line
  up whatever the editor's text size.

- Neovim's language-server keys run Eclipse's commands: `grn` Rename, `gra` Quick Fix (also on a
  visual selection), `grr` References, `gri` Open Implementation, `grt` Open Declared Type, `gO`
  Quick Outline. Where an editor has no such command, the message line says so.
  `vim.g.neovim4eclipse_ide_keys = 0` gives them back to Neovim, as it does `gd` and `K`.
- `:Eproblems` puts the workspace's problems in Neovim's quickfix list, and `:Etasks` the tasks with
  your tags (`vim.g.neovim4eclipse_task_tags = 'JM6,FIXME'` in `init.lua`); both go to the first
  entry (`!`: they do not). `:Eproblems warning` leaves out infos, `:Eproblems error` warnings too.
  Neovim's `]q`, `[q`, `:cnext` and `:cc` walk the list, opening a closed file's editor; the list
  follows builds and edits while it is the current one, and `:copen` shows the Problems or Tasks
  view. See the README, "The quickfix list".
- Each editor has a Neovim window of its own (in a hidden tabpage), which keeps its cursor, column,
  scroll position, folds, window-local options, jump history, location list and `:lcd` while you
  work in other editors. Two editors on one file (*Window → Editor → Clone*) now have a cursor each
  and share the text and undo history, as two Vim windows on one buffer. `Ctrl-O` into another
  file takes the window along, so the jump history stays one chain. See the README, "Known
  limitations".
- A jump into a project's file that has no editor open (`gf`, `'A`, `:b 3` of a closed file,
  `Ctrl-^`, a quickfix entry) opens the file's editor, with the caret where Neovim's cursor went, and
  `Ctrl-O` comes back. Neovim does not read such a file itself, so your filetype plug-ins and
  `FileType` autocommands (and a language server started from one) do not run for it, as for every
  file Eclipse opens. Jumps to other files are still undone.
- `Ctrl-^` (`Ctrl+Shift+6`, or `Ctrl+6`) edits the alternate file, toggling between two files'
  editors; it reached Neovim as `^` or not at all. `Ctrl-]` runs Open Declaration, as `gd` does.
  `Ctrl-\`, `Ctrl-_` and `Ctrl-@` reach Neovim too.
- Each entry of the *Neovim* menu has an underlined letter, so `Alt+V` then a letter runs it on
  Linux and Windows: *Neo<u>v</u>im Mode*, *<u>A</u>ttach Neovim*, *<u>R</u>estart Neovim...*,
  *<u>W</u>elcome...*, *Prefere<u>n</u>ces...* (N, as Eclipse's own *Window → Preferences*).

### Changed

- `Esc` in insert mode is about 5 to 9 ms faster (measured on Linux): the editor switches its `Ctrl`
  key bindings back on in one batch instead of one at a time.
- The welcome dialog is laid out: a short opening, then *Enable, Disable*, *Eclipse Actions* and
  *Settings*, each a bold heading with its text beside it, then where to find it again. Before, it
  was one block of text whose dashed points wrapped back under their dashes. *Restart Neovim*'s
  question is laid out the same way (*Lost*, *Kept*) and says first that it reloads your
  `init.lua`. Menu paths (*Preferences › Neovim*) no longer break across lines in the welcome or
  in the update note.
- The *Neovim* menu's underlined letter is V (*Neo<u>v</u>im*, `Alt+V` on Linux and Windows), not
  N: N is *Navigate*'s, and with two menus on N, `Alt+N` only moved between them.
- The status bar's mode reads as lualine and most Neovim statuslines name it: `NORMAL`, `INSERT`,
  `VISUAL`, `V-LINE`, `V-BLOCK`, `S-LINE`, `O-PENDING`, `V-REPLACE`, not Vim's `-- INSERT --`. After
  `Ctrl-O` it says where you go back to, as Vim does: `(INSERT)` in Insert mode, `(S) V-BLOCK` in
  Select mode. A recording shows as `INSERT rec @q`. The label takes less of the bar: at most 11
  characters, 18 while recording.
- *Preferences → Neovim* groups its settings in two boxes, *Neovim program* (the folder, which
  Neovim it finds, and the help) and *Workbench* (the check boxes); *Preferences → Neovim → Status
  Bar* spaces its rows further apart.
- The status bar shows the mode, the pending command and the statusline as separate, left-aligned
  labels sized in characters, instead of one centered 420-pixel label.
- Closing a file's last editor keeps its Neovim buffer, as Vim's `:bd` does: the buffer number
  stays the same when the file is opened again (`:ls`, `:b 3`), and so do its marks; the caret goes
  where you left it. `:ls!` lists closed files with `u`. Before, the buffer was wiped and the file
  got a new number.
- `:close`, `:tabclose` and, when Ctrl+W goes to Neovim, `Ctrl+W q` and `Ctrl+W c` close the
  editor as `:q` does (Eclipse asks about changes; `:close!` discards them). `:split`, `:vsplit`,
  `:new`, `:tabnew`, `:tabonly` and `Ctrl+W s` / `v` are refused with a message naming Eclipse's
  split editor and *Clone*; a window a plug-in opens beside an editor's is closed again, and so are
  the preview window (`:pedit`). The quickfix and location list windows cannot be shown either:
  `:copen` and `:cwindow` show the Problems or Tasks view for Eclipse's lists (below), and any
  other list's `:clist` in the output popup. `:tabclose 2`
  is refused. In a floating window you entered, `:q`, `:close` and `Ctrl+W q` / `c` close that
  window, not the editor.
- `Ctrl-O` and `Ctrl-I` fall back to Eclipse's Back and Forward (`Alt+Left`, `Alt+Right`) when
  the editor's own jump history has nothing further, so `Ctrl-O` after switching editors with a tab
  click goes back to the editor before. Your own `init.lua` mapping of either key is kept.
- The folder Neovim works in (`:lcd`) is set once per editor, when its window opens, instead of on
  every editor switch, so a `:lcd` you type stays with that editor. An untitled document gets the
  root of the project selected in the Project Explorer or Package Explorer (right-click a project,
  *New → Untitled Text File*, and `:w c.txt` saves it there), else the folder of the editor active
  before it, or your home folder; `'autochdir'` is honored.

- Neovim's `'showtabline'` is 0, set after your config: each editor is getting a Neovim window
  of its own, in a hidden tabpage, and a tab line would take a row from the editor. See the README,
  "Neovim settings the plug-in changes".
- Neovim's window is now the size of the editor's text area, so `H`, `M`, `L` and `Ctrl-D` work on
  the lines the editor shows (before, on a fixed screen of 40 lines nobody saw). Resizing the
  window, the part or the font resizes it too. `vim.g.neovim4eclipse_viewport = 0` in `init.lua`
  keeps the old fixed screen. See the README, "The editor's size, scrolling and word wrap".
- Eclipse's word wrap (`Alt+Shift+Y`, on macOS `Cmd+Option+Y`) and Neovim's `'wrap'` are one setting: changing either changes
  the other, and Eclipse's preference decides when an editor opens. While wrap is on, `'linebreak'`
  stays on, so that lines wrap at the same words in both.
- The editor scrolls where Neovim's window scrolls (`Ctrl-E`, `Ctrl-D`, `zz`, `zt`, a jump,
  `'scrolloff'`), so `H` and `L` go to lines on the screen also after a jump or a resize (before,
  shrinking the window could make `L` land below the editor's last line).
- The mouse wheel and the touchpad scroll Neovim's window in normal and visual mode, by the lines
  your system reports, and drag the caret into the view as `Ctrl-E` does in Vim (before, the editor
  scrolled alone and the caret could stay off the screen). The scroll bar does the same. In insert
  mode Eclipse scrolls alone and the caret stays; at `Esc` the view is kept, and a caret scrolled
  off the screen is dragged into it.
- The FINE log line "Mode → …" is written when the mode changes, not again for every key typed on
  the command line.
- `:e name` opens the file Neovim's `:e` would: relative to the editor's project folder (its
  window's `:lcd`), like `:w name`, `./name` included. Before, it looked beside the current file
  first, and `./name` meant that folder. Neovim now expands the name, so `:e %:h/name` (beside the
  current file) and `:e #` work.
- `:e name` of a file that already has an editor is now Neovim's own `:edit`: the window moves to
  that editor, as with `:b` and `Ctrl-^`, so `:e #` toggles between two editors and `Ctrl-O` goes
  back, as in one Vim window. Before, a second `:e #` found no alternate file (E499). A file without
  an editor still opens through Eclipse.

### Fixed

- The `:Eproblems` and `:Etasks` lists stay current when Neovim is briefly too busy to answer
  (more than 5 s): the update asks again, up to three times, and only then writes a warning to the
  Error Log. Before, it gave up at once with "Could not fill the quickfix list", and the list stayed
  out of date until the next problem changed.
- In Ex mode (`gQ`), a click in the editor no longer hides the `:` box while Neovim keeps the line
  open, which left you typing blind. The box stays, with the focus, and the click no longer moves
  the line's cursor to its start (`echo`, a click, then ` 1` ran `:ho 1ec`).
- A jump into a file whose editor has several pages (`:cnext` into `plugin.xml`, which the plug-in
  manifest editor opens on the form page it showed last, such as *Extensions*) now turns the editor
  to the file's text page, and Neovim follows in. Before, Eclipse showed the form page and Neovim
  went back, so the next keys (`:cnext`) went to the form.
- `Ctrl-O` and `Ctrl-I` step over a place whose file was deleted since (its project deleted, say),
  instead of opening an error page in a new tab ("Unable to create part"), as Eclipse's own Back
  does there. Eclipse still writes its error to the Error Log.
- Opening a file right after an editor was closed or minimized no longer leaves it out of Neovim
  (`Could not switch Neovim to the document's buffer`, `E36: Not enough room` in the error log).
  The closing editor measured no rows, and Neovim's screen became too small to open the next
  editor's window; Neovim now keeps at least two rows of text, and an editor with no room at all
  (closing, or minimized) leaves Neovim's screen as it is. Found by a UI test on macOS.
- On Windows, a file in a linked folder (or a project) whose location goes through a junction is
  found by its real path too (`gf`, `:e`), however Eclipse recorded the location. Found with a
  link made in code: `gf` onto the file's real path opened no editor, and Neovim read the file
  itself. A link made with *New → Folder* was found already.
- `:vimgrep` into files with no editor opens their editors: its first match's, and the next one's
  with `:cnext` and `]q`. Before, only files Neovim already had a buffer for opened (any system;
  reported on macOS). Its `(1 of 2): ...` line now shows in the opened editor's message line,
  instead of an output popup that closed at once (the line saying which file `:vimgrep` was
  searching came with it); with no match, `E480` shows alone in the message line. The output
  `:make` and `:grep` print before their first match still shows in the popup. `:vimgrep`'s search
  makes no swap files: where one could not be made (E303, seen on Windows with long paths), Neovim
  stopped at a prompt for each file searched, and Eclipse looked stuck with an empty list.
- `:w a.txt` in an untitled editor (*File → New → Untitled Text File*) saves it as `a.txt`, and the
  editor shows `a.txt` from then on, as Vim names a buffer without a file after the file it writes.
  Before, it wrote a copy and the editor stayed untitled and unsaved. `:wq a.txt` and `:x a.txt`
  likewise, and then close without asking about the untitled document's changes.
- Typing a substitution in the `:` box (`:%s/a/X/g`) no longer changes the editor's text before
  Enter. Neovim's live preview (`'inccommand'`) reached Eclipse's document as real edits, marking it
  unsaved, and Esc left the previewed text there while Neovim's buffer went back, so a save could
  write text you never accepted. The preview is no longer shown in the editor; Enter makes the change.
- The status bar names Virtual Replace (`V-REPLACE`, was `-- REPLACE --`), one command after
  `Ctrl-O` in Insert mode (`(INSERT)`, was `-- NORMAL --`), Ex mode and the `-- More --` prompt, which
  showed raw codes such as `-- RM --`.
- File names are compared by one rule everywhere, on Windows and macOS too: in another case where
  the system ignores case, with `\` or `/`, through a link, a Windows junction or an 8.3 short
  name. So `:e` of an open file spelled another way goes to its editor, `:wq! name` of the editor's
  own file under another spelling saves it instead of copying onto it, a shortened file name in a
  message ignores the folder's case on macOS, and deleting a project moves a Neovim window out of
  it when the window works there through a Windows junction.
- A plug-in's or script's `:edit!` in Neovim (one that reloads files after a `git checkout`, say)
  no longer replaces an open file's text, unsaved changes included, with the file on disk, and no
  longer stops Neovim's changes from reaching the editor. The text, marks and cursor line stay as
  they were, and keys typed at that moment are kept. (A typed `:e!` already reverted the editor in
  Eclipse.)
- `Ctrl-I` now comes back through the same places `Ctrl-O` went. After a few `:e #` between two
  files, `Ctrl-O` went back about nine times and `Ctrl-I` forward about three: Eclipse's Back
  repeated every editor switch Neovim's jumps had made, and the first jump forward into the other
  file deleted Eclipse's Forward. Back now steps over those switches.
- `Ctrl-O` or `Ctrl-I` held down between two editors no longer goes back and forth for ever. Each
  move of a Neovim window to another editor left a stray jump in the other editor's window, so
  there was always one more jump, and Eclipse's Back found the other editor again.
- Enter that accepts a rename (`Alt+Shift+R`) begun in normal mode now ends insert mode too, as
  Esc already did, with the cursor on the name's first letter. Neovim stayed in insert mode, and so
  did the next editor you switched to.
- In a Java file whose header comment is folded with its `/*` line hidden, `O` on line 1 left the
  new line hidden, so the caret went to the comment's first line of text. The new line is now
  shown and the comment stays folded.

## [0.1.9] - 2026-10-28

### Added

- *Neovim → Restart Neovim...* stops Neovim and starts a new one, after asking: for a change to
  `init.lua` without restarting Eclipse, or a Neovim that is stuck. The editors' text is kept,
  and registers, marks and history come back from Neovim's ShaDa file; the undo history and what
  you set by hand (`:set`, `:map`) are lost.
- Neovim's `]d` and `[d` (and `]D`, `[D`) move between the errors, warnings and infos Eclipse shows
  in the file, with counts, in macros and in the jumplist; the message line then shows the
  problem's message. Eclipse's problems are Neovim diagnostics of the file's buffer, so your own
  diagnostics (nvim-lint) work alongside them. `vim.g.neovim4eclipse_problems = 0` in `init.lua`
  turns it off; `]d` then says so rather than "No more valid diagnostics". See the README, "Problems".
- Folding with Vim's `z` commands: in the Java editor (and other editors that fold), `zo`, `zc`,
  `za`, `zM`, `zR`, `zj`, `zk` and the rest open and close Eclipse's folds, `j` steps over a closed
  fold, and a fold collapsed in Eclipse is closed in Neovim too. `vim.g.neovim4eclipse_folds = 0` in
  `init.lua` turns it off. See the README, "Folding".
- `:w other.txt` writes a copy of the file, as in Vim, instead of being refused. The editor stays on
  its own file and keeps its unsaved changes; `:w!` overwrites an existing file, and `++p` creates
  missing folders. A copy over a file that another Eclipse editor has open with unsaved changes is
  refused.
- `:5,10w part.txt` writes those lines to another file, and `:w >> log.txt` (or `:5,10w >> log.txt`)
  adds them to the end of one, as in Vim. Both stay refused for the editor's own file, which Eclipse
  saves only whole.
- `:wq other.txt` and `:x other.txt` write the copy, then close the editor, as in Vim. Before, they
  ignored the name and saved the editor's own file. The copy goes where `:w other.txt` puts it: a
  relative name is relative to the project folder.
- `:saveas new.txt` saves the file as `new.txt` and moves the editor there, like *File → Save As*
  without the dialog. Neovim's undo history comes along; the old file stays as it was.

### Changed

- The *Neovim* menu has *Attach Neovim* again, and *Preferences...* is now last, below
  *Welcome...*, as in Eclipse's *Window* menu. *Attach* no longer opens a dialog when it works, and
  has no key any more (it was `Ctrl+Shift+N`; bind one in *General → Keys* if you miss it). In
  Quick Access the commands are now *Neovim: Attach Neovim* and *Neovim: Detach Neovim*, as in the
  menu.
- Moving into folded code no longer opens it unless your `'foldopen'` says so (Vim's default: a
  search opens a fold, `j` and `G` do not). `set foldopen=all` brings back the old behavior. The
  caret on a closed Java method stands on its signature.
- A `'foldmethod'` set in your `init.lua` no longer hides lines in Neovim that Eclipse shows: editors
  that cannot fold turn Neovim's folding off in their window.

### Fixed

- The toolbar button now always greys out after *Detach* (and enables again on *Attach*). It could
  stay clickable until you clicked elsewhere or switched editors, because Eclipse re-reads a toolbar
  button's enablement only when asked to, and the plug-in did not ask.
- Attaching Neovim to an editor whose caret is down in the file, when the file gets a new Neovim
  buffer (after *Restart Neovim...*, for example), no longer scrolls the caret's line to the bottom
  of the editor. The caret went to line 1 and back, following the new buffer's cursor.
- In insert mode, Enter after a `{` (which Eclipse answers with the closing brace and an indented
  line) could leave the caret at the start of the new line instead of after its indentation, when
  the line was opened with `O` or `o`.
- The plug-in no longer sets `'timeoutlen'` to 400 ms, over the value in your `init.lua`. With so
  short a wait, a pause between `[` and `d` ran Vim's older `[d` (E388: Couldn't find definition)
  instead of going to a problem. Neovim's default (1000 ms) or your own setting now applies.
- After `:w !cmd`, "Press any key to continue" shows once, in the `:` box, where Neovim asks for the
  key, instead of a second time at the bottom of the output above it.
- `:saveas other.txt` (and `:file other.txt` followed by `:w`) no longer saves the changes over the
  original file while Neovim calls the buffer by the new name. `:file other.txt` is now undone, since
  the editor's file stays the same.

## [0.1.8] - 2026-10-27

The plug-in itself is unchanged from 0.1.7; this release is for people who build it from source.

### Fixed

- The source repository imports into Eclipse again (*File → Import → Maven → Existing Maven
  Projects*). Since 0.1.7 the import stopped with "Resource '/shared' does not exist": the UI tests
  listed a folder outside their project, which Eclipse's plug-in tooling cannot resolve. A new test
  checks that every project keeps its folders inside it.

## [0.1.7] - 2026-10-27

### Changed

- A listing that fits on one line (`:set ts?`, `:ls` with one buffer, the file info of a typed `:b`)
  shows on the message line, as on Neovim's own screen, instead of opening the output box. Longer
  listings still open it.
- Output that comes while you type elsewhere in Eclipse (a view, a dialog, another editor), such as
  a timer's or an autocommand's, opens the output box without taking the keyboard from there. Like
  a message, it then closes with your next key or click in the editor. Output for the editor you
  type in takes the keyboard at once, as before.

### Fixed

- On a slow or busy machine, a `:` command that opens another editor (`:e new.txt`) no longer ends
  with "Type :qa and press <Enter> to exit Nvim" in place of its own message: the new editor taking
  the focus is no longer taken for a click away from the `:` box.
- A typed `:w | q` no longer quits the embedded Neovim (and with it every editor's Neovim) after a
  successful save, nor closes the editor without asking after a failed one: each command of a `|`
  chain goes to Eclipse like the first, so the editor closes as for `:q`, asking about unsaved
  changes. The same holds for `:w | bd`, `:echo 1 | q` and the other Eclipse commands.
- With a `'shortmess'` without `F` in your Neovim config (common in configs carried over from Vim),
  switching editors no longer shows Neovim's file info (`"a.txt" 3 lines --33%--`). Switching away
  and back no longer opens the output popup either, which took the keyboard focus, so that `jdd`
  after Eclipse's Undo deleted the wrong line. The plug-in adds `F` only while it switches; README,
  "Neovim settings the plug-in changes".
- Neovim's file info for an open file (`Ctrl-G`, `:file`, and with a `'shortmess'` without `F` a
  typed `:b`) no longer says `[Not edited]`: the plug-in names its buffers as `:e` does.
- The message of a command that moves Neovim into another open file, such as the file info of a
  typed `:b` without `F` in `'shortmess'`, now shows in that file's editor. It went to the editor
  being left, and was lost with it.

## [0.1.7] - 2026-10-26

### Added

- Every message Neovim gives now reaches the editor, whatever printed it: a mapping, a timer, an
  autocommand, a plug-in in your `init.lua`, a macro. Before, only the messages of keys and `:`
  commands were shown.

### Changed

- `:w` and `:update` are Neovim's own writes, which ask Eclipse to save: they show Vim's message
  (`"A.java" 12L, 340B written`), `:update` skips files without unsaved changes, `:w !cmd` pipes the text
  to a command as in Neovim (before, it saved the file), and `:w other.txt` is refused instead of
  saving the current file under its own name.
- `:w`, `:q`, `:e`, `:tabn` and the other commands Eclipse carries out are now read by Neovim, so they
  work from a mapping (`<leader>q` → `:q<CR>` closes the editor instead of quitting Neovim's window),
  a macro, `:normal` and `@:`, and are written exactly as in Neovim. A range of buffers works
  (`:3,5bd`), a count before a tab command (`:2tabn`), and a command after `|` still runs
  (`:w | echo "saved"`). New: `:Eclipse quit`, `:Eclipse! edit file` ... run them by Neovim's full name,
  for your own mappings.
- Neovim's `'modified'` now follows Eclipse's unsaved-changes marker: `:ls` shows `+` for exactly the
  files Eclipse would save, and `:bufdo update` writes those (before, a file saved with Ctrl+S still
  counted as changed, and one opened with unsaved changes did not).
- A buffer Neovim deletes by itself (a Lua plug-in, `<Cmd>bd<CR>`, `:bufdo bd`) now closes its editor,
  as `:bd` does, instead of leaving the editor on a buffer Neovim no longer has.
- A save that Eclipse cannot do, asked for by Neovim (`:wall`, `:bufdo update`, a mapping's `:w`),
  now fails the command, as a failed write does in Neovim: `:bufdo update` stops at that file instead of
  going on, and `:w | q` in a mapping no longer goes on to close the editor. The error is shown as
  Neovim gives it, with its `Error in BufWriteCmd Autocommands` line, in the output box.
- Messages are placed as Vim places them: one line on the message line (now also one-line `:echo`,
  `:pwd`, `:lua print()`), anything longer in the output box (two errors at once, a Lua error with its
  traceback), and listings and shell output (`:ls`, `:set ts?`, `:!make`) in the output box as before.
  Shell output that keeps coming is added to the open box.
- Listings from the `:` box (`:ls`, `:marks`, `:set ts?` ...) are typed into Neovim like every other
  command, so they are in the history, `@:` repeats them and a macro being recorded contains them.
- Commands from the `:` box are kept in Neovim's history as you typed them, without a `silent` in
  front.
- The `:`, `/` and `?` box is now Neovim's own command line, shown in the editor: every key goes to
  Neovim. Up and Down browse Neovim's history (the same as in a terminal, kept between sessions), Tab
  completes as your `'wildmode'` says, `Ctrl-R` inserts a register, and your command-line mappings and
  abbreviations work. The box also shows prompts (`input()`, `confirm()`), and opens for every command
  line Neovim opens, `:'<,'>` from visual mode included.
- While you type a search, the editor follows Neovim's match (`'incsearch'`); Esc goes back.
- In the `:` box the `Ctrl` letters ticked under *Preferences → Neovim → Ctrl Keys* go to Neovim's line
  (`Ctrl-U`, `Ctrl-N`, `Ctrl-P`, `Ctrl-R`), instead of running Eclipse shortcuts on the editor behind it.
- Switching to another application or input method (Super+Space for Japanese input) while the `:`
  box is open keeps the line; only a click elsewhere in Eclipse cancels it.
- The mouse in normal and visual mode is Neovim's: a double click selects a word, a triple click the
  line (`V`), dragging selects in visual mode, and Shift+click extends the selection, so `d`, `y` and
  `>` act on what you selected. Before, the editor made a selection of its own that Neovim did not
  know about, and `x` after dragging deleted one character. Ctrl/Cmd+click, the right and middle
  buttons, and the mouse in insert mode stay Eclipse's.
- `ZZ` and `ZQ` are now mappings in Neovim, so Neovim reads them as it reads any key: `fZ` typed
  quickly finds a `Z` instead of waiting for a second one, and `ZZ` in a macro saves and
  closes the editor. Every key outside insert mode now goes straight to Neovim; the plug-in no
  longer guesses Vim's grammar to decide.
- `:e` file names complete from the editor's project folder: Neovim's window now works there (`:lcd`).
  `:e` still looks next to the current file first.
- `q:` (Neovim's command-line window, which Eclipse cannot show) now closes at once with a message
  instead of leaving Neovim in a window you cannot see.
- The `Ctrl-V` block's highlight is now measured by Neovim itself, so it always covers exactly what
  Neovim's block commands act on, also for characters whose screen width the plug-in had to guess
  (emoji, rarer wide characters, your `'ambiwidth'`).

### Fixed

- `o` on the last line of a file without a final newline showed two new empty lines in Eclipse
  (and saved them), though Neovim had one and its motions could not reach the second. The empty
  line it adds now also stays a line after Esc, as in Vim: `Go` goes to it.
- Ctrl+Z back to the saved text after a Neovim edit (`yyp`, `dd`) left the file marked as changed,
  from the second time on. Ctrl+Z now undoes one Neovim command at a time (all of a `J` at once).
- After `:w` (or another `:` command Eclipse runs), the status bar could stay on `-- COMMAND --`
  in normal mode until the next key.

## [0.1.6] - 2026-10-26

### Changed

- **Neovim 0.12.6 or newer is required** (was 0.9). The plug-in now lets newer Neovim features do
  work it would otherwise imitate, and will raise this minimum again when a release helps that or
  fixes a security issue. If your system's Neovim is older, extract the release archive from
  <https://github.com/neovim/neovim/releases> anywhere and set its `bin/nvim` in
  *Window → Preferences → Neovim*.

### Added

- *Window → Preferences → Neovim* takes a folder that holds Neovim: its install folder (the one with
  `bin/nvim`), or a folder with release archives extracted into it, up to four levels down (so also
  as Windows Explorer's *Extract All* leaves them), with a *Browse...* button, and shows which Neovim
  it finds and its version. Left blank (the new default), it looks in the plug-in's own Neovim
  folder first, `~/.local/share/neovim4eclipse-plugin/neovim` (`$XDG_DATA_HOME/...` when set; `~`
  is `HOME`, on Windows `%USERPROFILE%` when `HOME` is not set), then on `PATH`, then in the usual
  install folders, now also Neovim's own `/opt` folders and per-user Windows installs. Several
  Neovims side by side in one folder: the newest that runs is used. An absolute path to `nvim` set
  before keeps working. Under the field's note, a line says what the field takes and links to
  [Finding Neovim](https://github.com/Jm6CnDDXBwFTakS/neovim4eclipse/blob/main/docs/USER_GUIDE.md#finding-neovim) in the user guide;
  when nothing is found, the note says whether the default folders or the value entered came up
  empty, and how to go on. A note about a Neovim that would not start is shown in the theme's error
  color, with an error mark on the field.
- A Neovim older than the minimum is refused at start, with a message naming its version and the
  one needed, instead of failing later in unclear ways.

### Removed

- The Neovim preference no longer takes a command name such as `nvim` (the old default) or a
  relative path: a value must be an absolute path, to a folder or to the program, and anything else
  stops Neovim from starting with an error saying so. To use the `nvim` on `PATH`, leave the field
  blank. The old default was never saved, so an untouched preference is blank already.
- The home folder itself and `/snap` are no longer among the usual install folders searched on
  macOS and Linux; `~/bin/nvim` still is.

## [0.1.5] - 2026-10-25

### Added

- A welcome note the first time Neovim starts in an editor: how to turn it off and on, where the
  preferences are (including which `Ctrl` keys go to Neovim), and a link to the documentation.
  *Neovim → Welcome...* shows it again. After an update to a new minor version, a short note links
  to this change log instead. Both can be turned off on *Window → Preferences → Neovim*.

### Changed

- The toolbar button that toggles Neovim and Eclipse mode shows the project's logo instead of the
  text *NVIM* (sharp on 200% screens too). The preference that hides it is now named *Show the
  Neovim button on the main toolbar*.
- The toolbar button shows the active editor's mode: pressed with the color logo in Neovim mode,
  raised with a grey logo in Eclipse mode (macOS barely shows a pressed button), and greyed out
  while the editor in front has no Neovim attached. Its tooltip names the mode and the key that
  toggles it; greyed out, it says why: not a text editor (an image, a form page), or a text editor
  that `Ctrl+Shift+N` would attach Neovim to. In the *Neovim* menu the entry is now a checkbox,
  *Neovim Mode*.

### Fixed

- *Neovim: Attach to Active Editor* (`Ctrl+Shift+N`) on an editor without text (an image, a
  manifest's Overview page) says that Neovim works only in text editors, instead of seeming to do
  nothing.
- `g??` (ROT13 the current line) works: the second `?` no longer opens the backward-search box
  instead of finishing the command, and a quickly typed `g?` no longer can either. `g?` with a
  search motion (`g?/x`) and `?` after `g?` in visual mode still open the box.
- `:` after `di"`, `yi'`, ``di` ``, `vi"` (any quote naming a text object), after `gqq`, or after
  `<C-w>q` opens the command-line box again; it went to Neovim's own, invisible command line. The
  `q` of `gqq` and `<C-w>q` no longer counts as the start of a macro recording. `[/` and `]/` (to
  a comment's start or end) no longer open the search box when typed quickly, and neither does a `:`
  typed right after `o`, `s` or another key that starts an insert.
- A command line opened in Neovim rather than by `:`, `/` or `?` typed in the editor now opens the
  command-line box, with what Neovim has typed so far: a mapping from your `init.lua` such as
  `vim.keymap.set('n', ';', ':')` or `vim.keymap.set('n', '<Space>s', ':%s/')`, a count before `:`
  (`2:`), `!` with a motion. Before,
  Neovim waited in its own command line, which Eclipse does not show. A search opened this way inside
  an operator (`d/` from a mapping) keeps the operator.
- An error in your Neovim configuration (`init.lua`) no longer stops Neovim from starting with
  "Neovim not started: TimeoutException": Neovim waited at a "Press ENTER" prompt Eclipse does not
  show. Neovim now starts with what the configuration set up before the error, and a warning shows
  the error.
- A command whose only output is its status message (`:%s` printing "7 substitutions on 4 lines") no
  longer also opens the output popup; the message line shows the message, as for errors.

## [0.1.4] - 2026-10-24

The signed release: Eclipse now names who signed the plug-in.

### Security

- Releases are signed with the project's PGP key (fingerprint
  `A91F 53D8 931B 7FD0 D146  8618 6CC9 E446 147B 063C`). Eclipse names the key when it asks you to
  trust the plug-in, instead of warning about *unsigned content*, and it refuses a jar that was
  changed after signing. Once installed, the plug-in vouches for its own key, so updates install
  without asking. README, "Install", has the steps.

## [0.1.3] - 2026-10-21

The update site release: install once from a URL, and *Check for Updates* finds what comes next.

### Added

- A permanent update site, <https://jm6cnddxbwftaks.github.io/neovim4eclipse/>: add it once in
  *Install New Software*, and *Check for Updates* finds every later release. The ZIPs on the
  Releases page still work.
- `:bd 3` and `:bd other.txt` (and `:bw`, `:bun`) close the editor of that buffer, and `:%bd` closes
  all editors. Before, they went to Neovim, which could empty the editor of that file.

### Changed

- *Install New Software → Details* now says what the plug-in needs before you install it: Neovim
  0.9 or newer, installed separately, and Eclipse 2024-12 (4.34) or newer on Java 21.

## [0.1.2] - 2026-10-21

A bug-fix release.

### Fixed

- `:bd` (and `:bw`, `:bun`) closes the editor, as `:q` does. It used to empty the editor and
  mark it modified.
- The cursor position in Eclipse's status bar (`11 : 2 : 179`) follows Neovim's cursor. It used to
  stay where Eclipse last saw a key or click; Mark Occurrences and the Outline view's linking now
  follow too.

## [0.1.1] - 2026-10-21

A bug-fix release.

### Fixed

- `:e new.txt` for a file that does not exist yet inside a project now opens an empty editor you can
  type in. Before, Eclipse showed "File ... does not exist." in place of the text, so keys and `:w`
  did nothing (files outside the workspace were not affected). After the first `:w` the editor
  becomes an ordinary editor on the project's file, and Neovim keeps the buffer's undo history.

## [0.1.0] - 2026-10-20

The first release. Neovim for Eclipse embeds a real Neovim (`nvim --embed`) in Eclipse text editors:
Neovim does the editing, Eclipse keeps the files, the rendering and its own tools.

### Added

- Normal, visual and operator-pending mode run in Neovim: motions, text objects, operators, counts,
  registers, marks, undo, and your own `init.lua`.
- `vim.g.neovim4eclipse` is set before your config runs, so `init.lua` can leave out what does not
  belong in Eclipse (`if vim.g.neovim4eclipse then ... end`).
- Insert and replace mode type in Eclipse, so content assist and input methods (IME) keep working;
  `.` repeats the inserted text as in Vim. One `Esc` leaves insert mode also when Eclipse takes it
  first, to leave linked editing (a Java rename, a template's fields) or close the completion popup.
- Each open document has its own Neovim buffer, with its own undo history and marks. Jumps into
  another open file (`Ctrl-O`, `'A`, `:b`) activate its editor; changes made with `:bufdo` and
  `:argdo` reach the other editors.
- File and tab commands go to Eclipse: `:w`, `:wa`, `:q`, `:qa`, `:wq`, `:x`, `:xa`, `ZZ`, `ZQ`,
  `:e file`, `:e!`, `:tabn`, `:tabp`, `gt`, `gT`. `gd` opens the declaration and `K` shows hover
  information through the editor's own commands; where Eclipse knows no definition (a plain text
  file, in the Text Editor or the Generic Editor), `gd` is Vim's own.
- `:e newfile` opens an empty editor next to the current file, and `:w` creates the file (with Vim's
  `"new.txt" [New] 1L, 6B written`); `:w ++p` also creates missing folders. A failed write keeps
  `ZZ` and `:wq` from closing the editor.
- An inline command line for `:`, `/` and `?`, with separate histories. In `:`, Tab and Shift+Tab
  complete as in Neovim (following `'wildmode'`), with the candidates listed above the box; `:e`
  completes file names next to the current file, then in its project. A name starting with `./` or
  `../` is looked for, and completed, from the current file's folder only.
- Vim's mode, pending command, recording register and more in the Eclipse status bar, chosen in
  *Preferences → Neovim → Status Bar*.
- Neovim's messages and errors in a line along the bottom of the editor, errors in the error color,
  until the next key. *Preferences → Neovim → Flash the editor on errors* (off by default) adds a brief
  flash, like Vim's `'visualbell'`.
- Macros (`q`, `@`), including insert mode while recording.
- Blockwise visual mode (`Ctrl-V`), with `I`, `A`, `c`, `$` and a rectangle drawn in screen columns.
- Eclipse as Neovim's clipboard provider: `"+` and `"*` use the system clipboard, with no external
  tool needed.
- Indentation options (tabs or spaces, width) read from each document, so `o`, `O` and `>>` indent
  like the file.
- Preferences: the Neovim executable, the toolbar toggle, whether the *Neovim* menu is in the menu
  bar, and which `Ctrl` keys go to Neovim.
- `-Dneovim4eclipse.logLevel=FINE` (or any other `java.util.logging` level) prints the plug-in's
  details to the console, one line each; see the README, "If `Ctrl-V` does nothing".
