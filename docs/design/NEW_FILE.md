# Design note: `:e newfile` opens an empty editor that `:w` creates

## Summary

In Vim, `:e new.txt` for a file that does not exist opens an empty buffer named `new.txt` and shows
`"new.txt" [New]`. Nothing is created on disk until `:w`. The plug-in does the same with Eclipse
editors (`editor/NewFiles`):

- **`:e` opens an Eclipse editor on the missing file, by its location** (a
  `FileStoreEditorInput`), also inside a project. It opens empty, with Neovim attached, and nothing
  is written (sections 2 and 3).
- **`:w` (and `:wq`, `:x`, `ZZ`, `:wa`) creates the file.** Eclipse would otherwise ask Save As,
  because it treats a missing file like a deleted one (section 4).
- **The editor is chosen by the file's name.** Eclipse's default lookup picks the system's external
  editor for a missing file, which would launch Notepad or a similar program.
- **The first write switches the editor to the workspace file** when the file is inside a project,
  so later saves and project features go through the workspace.

The experiments (section 2) used Neovim 0.12.4 on Windows 11, and the plug-in's UI test runtime.

## 1. Behavior

- **Where a name points.** As in Neovim, a relative name, `./` and `../` included, is relative to
  the window's folder, which the plug-in sets to the project root (`:lcd`, see WINDOWS.md, "Working
  folder per window"), or to the file's folder for a file outside any project. Neovim expands the
  name before Eclipse sees it (`LuaScripts.HOST_COMMANDS`: `expandcmd()`, then `fnamemodify(':p')`),
  so `%:h/name` is the file beside the current one, `~` is the home folder, and a new file goes
  where the name points. `util/EditPath` applies the same rule to a name that arrives relative
  anyway. Rejected: searching the current file's folder first and then the project root, with `./`
  meaning the current file's folder only. That search came from a time when Neovim's working folder
  was wherever Eclipse had started; with `:lcd` it made `:e name` and `:w name` mean different files.
- **`:e name` of a file that does not exist** opens an empty editor for it. The status line shows
  `"name" [New]`, as Vim does, with the name as Neovim shows one in its messages (`EditPath.shown`), whatever was typed:
  relative to the window's folder inside it (`"sub/new.txt" [New]`; `sub\new.txt` on Windows), else
  with `~` for the home directory, else in full. A path that is a folder gives `"name" is a directory`.
- **`../` is not limited to the project.** Eclipse opens files anywhere, as outside files without
  project features.
- **Nothing is on disk until a write.** Closing the editor without writing (`:q!`, `ZQ`, the tab's
  close button) leaves nothing behind.
- **`:w`, `:wq`, `:x`, `ZZ` and `:wa` create the file** and then save as usual. As in Vim, `:w` and
  `:wq` write even when nothing was typed (an empty file), while `:x` and `ZZ` write only when there
  are changes.
- **After the write that creates the file,** the status line shows Vim's message, with the file
  name: `"new.txt" [New] 1L, 6B written` (lines and bytes of what was written, in the file's
  encoding; `util/WrittenMessage`). Vim counts a last line without a line break as a line too.
- **`Ctrl+S` and File › Save keep Eclipse's Save As dialog.** The plug-in does not take over
  Eclipse's save command.
- **A missing folder** (`:e sub/new.txt`):
  - `:e` opens the empty editor as for any new file;
  - `:w` fails with Vim's message, plus a hint:
    `E212: Can't open file for writing: no such file or directory (:w ++p creates it)`;
  - `:w ++p` creates the missing folders, then the file, as in Neovim (`:help ++p`). So do
    `:wq ++p` and `:x ++p`. `ZZ` has no `++p`: it shows the same error and keeps the editor open.
- **A failed write keeps `ZZ` and `:wq` from closing**, as in Vim, so `ZZ` on a new file in a
  missing folder shows E212 and keeps the text. This holds for existing files too (a read-only file).
- **Untitled editors** (File › New › Untitled Text File) have no file; their window's folder is
  chosen as WINDOWS.md, "Working folder per window", says, and a relative `:e` name is relative to
  it. A relative name that reaches Eclipse with no folder known gives `Can't find file "name"`.
  `:w` without a name in an untitled editor keeps Eclipse's Save As: only an editor opened by
  location on a local file counts as a new file.
- **A file that was deleted while its editor was open** is recreated by `:w`. That matches Vim, and
  falls out of the design: nothing is kept about which editors are new; the rule is "the editor's
  file does not exist", not "the editor was opened as new". The file gets the editor's text, also
  when nothing was changed in it (`:!mv % %.bak`, then `:w`), and before Eclipse has noticed that
  the file is gone.

## 2. The experiments

**Opening and saving.** A throwaway UI test opened editors on missing files in the test runtime,
typed `ihello<Esc>`, ran `:w`, and recorded each step:

| Step | Workspace file | File outside the workspace |
|---|---|---|
| Default editor, `IDE.getEditorDescriptor(file)` / `getEditorDescriptorForFileStore` | `systemExternalEditor` | `systemExternalEditor` |
| Default editor for the same name when the file exists | `DefaultTextEditor` | `DefaultTextEditor` |
| Default editor by name only, `IDE.getEditorDescriptor("new.txt", true, false)` | `DefaultTextEditor` | (same call) |
| Open with the Text Editor | document empty, not dirty, Neovim attaches; **on screen "File ... does not exist."** (below) | opens, empty, Neovim attaches |
| The folder is missing too (`sub/new.txt`) | opens the same way | not tried |
| Close without saving | nothing on disk | not tried |
| `:w` (Eclipse's `doSave`) | **Save As dialog**; no file | **the test hung** in the save |

- **The external editor.** `IDE.openEditor(page, file, true)` on a missing file hung in Windows'
  `ShellExecuteEx`, opening the missing file with the system's program.
- **A workspace file that does not exist cannot be shown.** For a file editor input,
  `TextFileDocumentProvider.getStatus` reports "File ... does not exist." on purpose (its comment:
  "we don't open an empty document for an non-existent IFile"), and the editor puts that message,
  as a read-only page, in front of its text: keys and `:w` do nothing. The document and the hidden
  text widget look fine, so a UI test that sends keys straight to the widget passes anyway; a UI
  test must check that the editor shows its text and has the keyboard focus. This is why every new
  file is opened by location.
- **Save As.** `AbstractTextEditor.doSave` asks the document provider whether the input is deleted.
  A file that does not exist counts as deleted, so the editor runs Save As instead of saving.
- **The outside file's save** hung in Windows' native Save As dialog (thread dump:
  `FileDialog.open` from `AbstractDecoratedTextEditor.performSaveAs`). The workspace file's Save
  As is an SWT dialog, which the test's dialog closer could close; a native one it cannot. So
  `Ctrl+S` on a new outside file shows the native Save As, and no UI test may call Eclipse's own
  save on a missing outside file: it would hang instead of failing.

**Creating the file.** A second experiment tried two ways to create the file on `:w`: (a) save
through the document provider, (b) create an empty file, then Eclipse's save:

| Step | Result |
|---|---|
| `findFilesForLocationURI` for a missing file, and for one in a missing folder | a workspace handle (`L/e2e/missing.txt`, `L/e2e/nosub/missing.txt`), `exists()` false |
| (a), workspace file with text | file created with the text, editor clean, no dialog |
| (a), untouched new editor | nothing written: the provider skips a clean document |
| (a), workspace file in a missing folder | folder **and** file created, no dialog |
| (a), outside file with text | file created, editor clean, no dialog |
| (b), workspace file | "Update conflict" dialog, not saved; "File Changed" on the next activation |
| (b), outside file | "Update conflict", not saved |

So (a) is the way, and the `++p` check must run before it, since it creates workspace folders on
its own.

**The lost first key.** Typing `ihello` at once in a new editor opened as a workspace file gave
`ello`, also after waiting one second; in an existing empty workspace file and in a new outside
file all keys arrived. The cause is the text editor's one-time `Validator`, a `VerifyListener`
that runs `validateEditorInputState()` on the first typed change and drops the key if the check
fails or changes the document or input on the way; for a missing workspace file it does. It only
shows when Eclipse types the text: keys typed before insert mode reached Eclipse go to Neovim and
are never lost, which is why typing `ihello` in one go in a test may not reproduce it. Opened by
location, a new file never meets it, so no workaround is needed
(`NewFileEndToEndTest.theFirstKeyTypedInANewWorkspaceFileIsKept` guards it).

## 3. Opening (`:e`)

`EclipseFileCommands.edit`, for a name whose file does not exist, calls `NewFiles.open`:

1. **Where:** the full path Neovim expanded (section 1); `EditPath.resolve` for a name that
   arrives relative, against the window's folder (`EclipseFileCommands.windowFolder`).
2. **Not a directory:** a path that exists as a folder gives the "is a directory" error.
3. **Which editor:** `IDE.getEditorDescriptor(fileName, true, false)`, by name only, never the
   default lookup on the missing file itself (section 2). `NewFiles.internalOr` replaces it with
   the Text Editor (`org.eclipse.ui.DefaultTextEditor`) when it is `null`, not internal
   (`isInternal()`), external (`isOpenExternal()`), in place (an OLE document on Windows,
   `isOpenInPlace()`), or for a content type that is not text. So `:e notes.unknownext` opens in
   the Text Editor, never an external program. (An existing workspace file goes by every content
   type the workspace gives it, its project's own content types included: a cloned project can map
   a name to the image type, which the Web Browser editor shows, scripts and all.)
4. **Which input:** always a `FileStoreEditorInput` (section 2); for a dangling link, one on the
   link's target (item 7). `NewFiles.workspaceFileAt` finds
   the project from the location wherever the code needs it (`missingFileOf`, the project root for
   `:e` lookups).
5. **Encoding:** an editor opened by location would use the workspace default, so it takes the
   encoding the file will have in its project or folder (`IFile.getCharset()`, which answers for a
   missing file too). Example: in an ISO-8859-1 project, `é` is written as one byte, not two. The text or
   the type of the file can name another one, and Eclipse reads the written file in that: so right before
   the first write the editor takes the encoding `IFile.getCharsetFor` gives for its text
   (`NewFiles.useEncodingOfTheText`). Example: in the same project, a `new.xml` whose first line says
   `encoding="UTF-8"` is written in UTF-8. Another one than the folder's, chosen with *Edit → Set
   Encoding*, stays. A write that fails (the text names an unknown encoding, or one that lacks a
   character) leaves the editor with the folder's, so that the next `:w` goes by the text as it is then.
6. **Message:** `"name" [New]` in the status line, through the same channel as other host command
   messages (`HostCommands`), after the plug-in attaches.
7. **A dangling symbolic link:** a link whose target does not exist counts as missing
   (`Files.exists` follows links), so it opens as a new file, as in Vim, with the target named in
   the `[New]` message. Its write would create the target, wherever the link points, so `:w`
   refuses it and `:w!` writes there (`editor/DanglingLinks`). `:wq` refuses it too and keeps the
   editor open, `:wq!` writes through it and closes (its write is Neovim's `:w!`).
   `:wa` leaves such an editor unsaved and `:wa!` writes it, as `:w!` does. The refusal of `:w`
   is the answer Neovim reports for the write (`NewFiles.write`), so it is the error the message
   line ends on. The same goes for a copy onto one, Neovim's own `:w other.txt` (`editor/OtherFileWrites`,
   since Neovim's E13 check follows the link and lets it pass) and `:wq other.txt` alike.

   **The editor is opened on the link's target, not on the link** (`editor/DanglingLinkInput`, a
   `FileStoreEditorInput` on `DanglingLinks.finalTarget`, named after the link). Why: on Windows,
   Eclipse's local file system looks a file up with `FindFirstFile`, which finds the link itself
   instead of following it, so it reports the link as an existing file, and a refresh lists it in
   the workspace as an existing `IFile`. A text editor on the link then reads it, through the
   workspace file or through the location, the read fails, and the editor shows Eclipse's "File
   not found: ...\notes.local." page in front of its text. On Linux and macOS Eclipse's file system
   follows the link (`stat`), so it counts as missing there and the editor on the link worked. The
   missing target reads as missing on every system. The plug-in itself still knows the file by
   the link: the Neovim buffer's name, the `!` rule, and the workspace file the first write switches
   to (section 4, step 4), which then reads the written target through the link. Every decision
   about such a link is made from the file system (`DanglingLinks`, `Files.exists`), never from
   `IFile.exists()`: `NewFiles.missingFileOf` counts a listed workspace file that is a dangling
   link as missing, and `ProjectFileEditors` opens no editor for one (a quickfix entry or a buffer
   Neovim moves into), so Neovim keeps the buffer as for any missing file.
   `NewFileEndToEndTest.aLinkToAMissingFileThatTheWorkspaceListsStillOpensAsANewFile` makes the
   Windows state on Linux: the workspace file is created as a plain file and replaced by the link
   behind Eclipse's back.
8. **Eclipse's own links** (*Link to file in the file system*, or a linked folder; kept in `.project`)
   are not on the disk: `/ws/proj/out.txt` does not exist, while Eclipse reads and writes
   `/home/you/notes/x.txt`. So whether a file is there is asked at the place Eclipse writes
   (`editor/WritePlace`), never at the name: `:e out.txt` opens an existing `x.txt` as the project's
   file, and `:w out.txt` over it is refused without `!` (E13), which Neovim cannot do. A linked file whose
   target is missing goes by item 7: the editor opens on the target, the `[New]` message names it, and only
   `!` writes there. A new file in a linked *folder* needs no `!`, as in a folder that is a symbolic link.
   Its editor too opens on the real place: under its name in the project the write would make a real
   folder there, which Eclipse hides behind the link.
   Neovim's own `++p` makes the folder of the *name* before the plug-in is asked, so for `:w ++p` of
   `ext/sub/a.txt` a real `ext/sub` in the project's folder, which Eclipse hides behind the link. Once Eclipse
   has written or refused the file, those folders go again (`WritePlace.removeHiddenFolders`): only under a
   linked folder's name, only empty ones, and only where no symbolic link or junction is part of the way.
   A file named by its real place is no link: the user named the place that is written. The other way
   round, `:w out.txt` in the editor of `out.txt` itself is a save: Neovim has the buffer under the real
   name, `x.txt`, and takes `out.txt` for another file, but Eclipse finds the editor's own file there
   (`OtherFileWrites.isOwnByAnotherName`). `:sav out.txt` there is refused, since there is nothing to move.
   A link to a device or a pipe is not written, with `!` too: Eclipse reads a file before it writes it, and
   that read may never end. Nor is a link by a path variable this Eclipse does not have: Eclipse would write
   it without an error, to nowhere.
9. **A name that leads elsewhere at the first write** than when the editor was opened: the link of item 7
   or 8 was deleted or changed, or the name became an Eclipse link (a `git pull` that changes `.project`,
   `:!rm notes.local`). The editor's input still names the old place, but Vim writes a buffer where its
   *name* leads at the time of the `:w`. So the two are compared before the write
   (`NewFiles.leadsElsewhere`; a link's target as it was at the start, since a link can have been put there too), and `NewFiles.writeWhereTheNameLeadsNow` decides by one check, whether the
   name is a link now:
   - No link: the name is a plain file's, and the editor is saved as that file and moves there
     (`OtherFileWrites.saveAs`), by the usual rules: a file that is there needs `!`, a missing folder `++p`.
   - A link: refused, with `!` too, and the message names the new place. The user saw the old one and gave
     the `!` for it. One of two editors on the document, which cannot move, is refused in the same way.

   Without this the save wrote the old target without the `!` it takes, or opened Eclipse's Save As dialog
   when a file was at the name; and a name that had become a link lost the text from view: it went into
   a file hidden behind the link, and the editor then loaded the link's.
   A plain new file's name that became a *symbolic* link is written as in Vim: `:w` asks or refuses, `:w!`
   follows the link.
10. **The place changes while the write waits.** A build or a `git pull` holds the workspace, and the write waits for
   it. A file or a link made at the name meanwhile would be written over, or through, without the `!` it takes. So the
   decision is made again once the write has the workspace, which it then keeps until the text is written
   (`WorkspaceRefresh.holdOnUi`). The check looks only at where the path ends (`WritePlace.movedSince`): another
   place than before is refused, with `!` too, since the user gave it for the place there was. The same for `:w other.txt`
   and `:saveas` (`OtherFileWrites`), which also look again for unsaved changes in an editor of the target.

## 4. Writing (`:w`, `:wq`, `:x`, `ZZ`, `:wa`)

**Where the writes come from.** `:w` and `:update` are Neovim's own writes: the buffer's
`BufWriteCmd` (`core/lua/document_buffer.lua`, `core/DocumentWrite`) asks Eclipse to save
(`EditorAttachManager.saveOnUi`, then `EclipseFileCommands.save`), always as a write even of an
unchanged editor, since Neovim asks only for `:w` or for `:update` of a modified buffer. `:w ++p`
reaches Eclipse in the write request. `:wq`, `:x`, `:exit` and `ZZ` (which is `:x`) are Neovim's
`:w` or `:update` (`:x` and `:exit` write only a changed buffer), so they take the same route, `++p`
included, and the editor then closes only when the write went through
(`core/lua/host_commands.lua`, `write_quit`). `:wa` (`saveAll`) ends in the same `NewFiles.save`.

**The rule, with no state kept:** before saving an editor, `NewFiles.missingFileOf` checks whether
its file exists on disk. The disk is asked, never the workspace (`IFile.exists()`), which learns of a file
that another program moved or deleted only at its next refresh: until then Eclipse's save of an unchanged editor
wrote nothing, and `:w` said "written". A dangling link is missing too. If the file exists, Eclipse saves the
editor as `Ctrl+S` would, with one exception (`EclipseFileCommands.saveOwn`): when another program changed the file
since Eclipse read it, Eclipse's save of an unchanged editor again writes nothing, so the editor is marked as changed
first. `:w` then brings Eclipse's question (*Update Conflict*), as for a changed editor and as Vim asks, and `:w!`
writes without one. On macOS, Eclipse's native file library keeps a file's time in whole seconds, and Eclipse tells
a change on disk by that time alone, so a change another program makes within the same second as Eclipse's last write
or refresh of the file is not seen: `:w` of an unchanged editor then says "written" and leaves the other program's
text, as Eclipse's own `Ctrl+S` does. If the file is missing, `NewFiles.save`:

1. **Folder check, first:** if the parent folder is missing, then without `++p` show the E212
   message and stop. This comes before the save, because saving through the provider creates
   missing workspace folders on its own (section 2). With `++p`, create the folders on disk
   (`Files.createDirectories`). Then the workspace is told of a folder it does not know, made here or by
   another program (`:!mkdir docs`): `WorkspaceRefresh`.
2. **The editor's text is saved through the document provider** (`EclipseFileCommands.writeText`). This is what
   `AbstractTextEditor.performSave` does, without its "deleted file means Save As" step:
   `provider.aboutToChange(input)`, `provider.saveDocument(monitor, input, document, true)`,
   `provider.changed(input)`. It creates the file, writes the text and leaves the editor clean,
   with no dialog. The workspace file is then refreshed, since an editor opened by location writes
   to disk without telling the workspace.
3. **An unchanged editor:** the provider writes nothing for a clean document, so for `:w` and `:wq` its file
   buffer is marked as changed first (`ITextFileBuffer.setDirty`). One rule for both kinds of unchanged editor: a new
   one gives an empty file, and one whose file was moved away gives the file its text back. (Creating an
   empty file for every unchanged editor, and reading it, emptied the second kind.) `:x` and `ZZ` write only changed
   editors, as in Vim, so they create nothing. "Written" is said only once the file is on disk.
4. **The switch to the workspace file.** For a file inside a project, the first write switches the
   editor to the workspace file (`IReusableEditor.setInput`), as Eclipse's File › Open File does
   for a file in a project (`IDE.openEditorOnFileStore`). Why: every later save of an editor opened
   by location would bypass the workspace (a stale Project Explorer, no build), and project
   features (problem markers, a Java editor's code assist) need a workspace file. Eclipse reads the
   file into a new document; `EditorAttachManager.replaceInputKeepingBuffer` moves the Neovim
   buffer to it (`EditorBuffers.move`) and attaches again, so Neovim keeps the buffer's number,
   undo history and marks; Eclipse's own undo history starts over. The text is the same, so nothing
   is sent to Neovim. The switch is skipped (logged) when another editor shows the same document
   (*Window › Editor › Clone* before the first `:w`) or the editor cannot take a new input.
5. **Releasing the new file's own file buffer** (`editor/FileBufferRelease`). Eclipse files a
   buffer under a key from `FileBuffers.normalizeLocation`: the location (`/ws/proj/new.txt`) while
   the file does not exist, its workspace path (`/proj/new.txt`) once it does. The editor connected
   under the location; once the file exists, its disconnect looks under the workspace path. Either
   nothing is there, and the new file's buffer stays connected, with its text, until Eclipse exits:
   write `new.txt`, delete it in Eclipse, `:e new.txt` again, and the clean new editor shows the old
   text. Or another editor's buffer is there, because another program made the file (`git pull`) and
   the user opened it from the project too: that editor loses its document, and its next save fails.
   So right before Eclipse disconnects, the plug-in uses such a buffer once more itself, which is
   the use Eclipse then takes back; right after, it asks for the key again, and if it is the workspace
   path it disconnects the new file's own buffer by the location without normalizing
   (`LocationKind.LOCATION`). This runs at the switch above, when any
   text editor closes (`IPartListener2.partClosed` comes before the editor is disposed), and in
   every Save As (`SaveAsBuffers`), which *Save*, *Save All* and the save at a close are too while the
   file does not exist. A Save As announces nothing itself, but it writes through the new file's own file
   buffer, and Eclipse tells when that one is written, before it lets go of the old one. (A buffer Eclipse
   made only for that write is not used once more: it keeps the status "does not exist", which the
   saved editor would then show instead of the text. When the write fails, Eclipse forgets to give
   back the use it took of the buffer, and the plug-in does it.) *File › Save As* is guarded before it
   runs too, for one that writes nothing: under the file's own name, without unsaved changes, for a file
   that two open projects contain (a module inside its parent project). Not covered: just that Save As
   without the command (another plug-in's, or from Eclipse's question about a deleted file), or with the
   file coming back while the dialog is open. With two editors on the document
   (*Clone*) only the last one's close disconnects it.
6. **Message:** `"name" [New] 1L, 6B written`: the document's line count and the bytes written
   in the file's encoding (`WrittenMessage`).

**`:wa` when a new file cannot be written:** Eclipse's Save All would offer Save As for it, so the
new files are written first, and when one fails the other modified editors are saved one by one
instead, and `:wa` reports failure.

## 5. Tests

- **`tests/unit`:** `EditPathTest` (relative names, `./`, `../`, `~`, absolute paths);
  `WrittenMessageTest` (lines, bytes, a missing final line break, non-ASCII text);
  `host_commands_spec.lua` (`:wq ++p name` passes `++p` and the name as one, a failed `:wq!` or `ZZ`
  keeps the editor, also under `:silent!`).
- **UI tests, `NewFileEndToEndTest`** (real Text Editor): `:e` of a missing file opens an empty
  editor that shows its text and has the focus, and `:w` creates it
  (`editOfAMissingFileOpensAnEmptyEditorAndWriteCreatesIt`); the first write switches to the
  workspace file and keeps Neovim's buffer and undo; written, deleted and opened again, the file is
  empty; the first key typed is kept; `:w` on an untouched editor creates an empty file; quitting
  without writing leaves nothing; the `[New]` message names the file short after `:lcd` in another
  case; a missing folder needs `++p`, inside and outside the workspace; an outside file is created
  by `:w`; the written message counts bytes in the file's encoding (`é` in an ISO-8859-1 project is
  `1B`, and one byte on disk); an unknown extension opens in the Text Editor; closing the new file's
  editor leaves the project's editor on the same file its document, and no file buffer behind, also
  with a clone; `:wq` and `ZZ` create
  the file and close; `:x` on an untouched editor closes without creating one; a file moved away
  under its editor gets the editor's text back with `:w`, changed or not; after another program's
  change `:w` asks and `:w!` writes; `:wa` creates new
  files and saves the others; `./` is the project root and `%:h` the file's folder; a link to a
  missing file, symbolic or Eclipse's own, opens as a new file and needs `!` for `:w`, `:wa` and `:wq`, also while the
  workspace lists it as an existing file (as Windows does), and `:w!` then shows the text in the
  workspace file. `DanglingLinksTest` (`tests/text`) checks the link rule and the target a write
  creates (relative, a chain of links, a loop) on real links.
  `CommandBoxEndToEndTest.anUntitledFileFindsNamesInTheFolderOfTheEditorBeforeIt` covers the
  untitled case.

  Every UI test that opens a missing file runs `closeModalDialogsWhile`, so an SWT dialog shows up
  as a failure instead of a hang. No test may call Eclipse's own save on a missing outside file:
  the test cannot close its native Save As (section 2).
