# Manual checks before a release

Most of what the plug-in does is checked by its tests ([CONTRIBUTING.md](../CONTRIBUTING.md), "Build
and test"). This file lists what is left: the few checks that need a person, because they depend on
something a test cannot fake (a real download, macOS's Gatekeeper, macOS's input method), or on eyes (the gallery of dialogs, for the overall look), or because they *are* the release (the full
test runs on each platform, the install from the update site). Each is a *card* with an id, such as `gn-download`.

**Why so few.** A check stays here only while no test can do it. When a card can become a test, it
should: a test runs on every change and on every platform, a card only when someone has the time.
For 0.2.1, tests replaced 49 of the 60 cards its list once had. When you add a feature that needs a look
by hand, add a card here in the same commit, with the source files it depends on.

## How to run them

`releng/tools/checks/ManualChecks.java` reads this file. Run it from the repository's root with a
JDK of release 22 or newer, as the Release tool (it is several source files, which `java` runs
without a build only from that release on; the plug-in itself stays on 21):

```bash
java releng/tools/checks/ManualChecks.java due              # the cards this release needs, and why
java releng/tools/checks/ManualChecks.java why sl-layout    # the files and commits that make a card due
java releng/tools/checks/ManualChecks.java setup            # make the test project and folders
java releng/tools/checks/ManualChecks.java launch gn-download   # prepare the folders, start Eclipse for a card with the plug-in just built
java releng/tools/checks/ManualChecks.java list             # every card
java releng/tools/checks/ManualChecks.java json             # the cards as JSON, for a page that keeps ticks
```

The tool runs `git` (for `due`) and starts your Eclipse (for `launch`). Like every tool under
`releng/tools`, it runs on Linux, macOS, and in Git Bash on Windows; from cmd or PowerShell it stops
at once (CONTRIBUTING.md, "Developer tools: where they run"). On
Windows, open Git Bash (Git for Windows), which has `git` on `PATH`, and paste this block from the
repository's root, after changing the first line to where your Eclipse is (the setting lasts as
long as that window). It builds the update site ZIP `launch` installs, makes the folders, and
starts Eclipse for a card:

```sh windows
export ECLIPSE='C:\path\to\eclipse\eclipse.exe'    # the Eclipse program itself, not its folder
./mvnw verify -DskipTests
java releng/tools/checks/ManualChecks.java setup
java releng/tools/checks/ManualChecks.java launch gn-download
```

On Linux and macOS `export ECLIPSE=/path/to/eclipse` names an Eclipse the tool does not find by
itself (see below).

- **`due`** lists the cards whose source files changed since the last release tag (`v*`), and the
  cards marked `always`. A card about the input method does not come up in a release that did
  not touch its code. A POM, manifest or feature whose only change is the version number (each
  release branch starts by setting it) counts for no card. Nor does a Java or Lua file whose code
  is the same, changed only in its comments or white space (`checks/CodeOnly` decides, from a walk
  of the whole file, so a `//` inside a string stays code): a reworded comment gives a card nothing
  new to find. `--since <ref>` compares with another commit; `--all` lists every card.
- **`why <card>`** lists each changed file that makes the card due, how many lines it added and
  removed, and the commits since the tag that touched it. A card due only because a file it names
  changed in a part the card cannot see (a log level in a class it lists for another reason) can
  then be marked not needed, with that reason, where the release's ticks are kept; the tool keeps
  no list of skipped cards, so `due` shows the same on every machine.
- **`setup`** creates the folders under `~/var/n4e-checks` (`--root <folder>` for another place): a
  project `n4e-alpha` to import into Eclipse (with `notes.txt`, `float-prompt.lua` for
  `fl-prompt`, and `wide.txt` for `sl-sideways`), the workspaces `ws1` and `ws2`,
  and `xdg`, a plug-in folder of the checks' own. It leaves what is there and adds only what is
  missing; `launch` runs it too (but not a `new` launch), so a folder made before a card needed a
  new file gets it. `float-prompt.lua`, `blink.lua` and `wide.txt` are the tool's own and are
  written every time, and `ideas.txt` is removed every time, since `sp-restart` makes it new.
- **`launch <card>`** starts *the checks' Eclipse* with the plug-in just built (see below), in
  the state the card's **Launch** line names:
  - `fresh`: `XDG_DATA_HOME` pointing to an *empty* `xdg` folder, so the plug-in sees no dedicated
    Neovim, as on a new machine. It asks before emptying the folder.
  - `checks`: the same `xdg` folder as it is (after a `fresh` card installed Neovim there).
  - `normal`: your own plug-in folder and Neovim, workspace `ws1`.
  - `new`: not the checks' Eclipse but a copy of yours (`--eclipse`, else `ECLIPSE`, as for the
    checks' Eclipse) made a new user's Eclipse (card `mp-setup`), as `InstallCheck` makes its
    copy: the plug-in uninstalled with p2's director, the keys, certificates and hosts you told p2
    to trust and the licenses you accepted left out, its configuration-scope preferences (your *Network Connections* among them),
    `dropins/` and the plug-in's `-Dneovim4eclipse.*` settings removed. Each launch makes the copy
    anew under `mp-eclipse`, with an empty plug-in folder `xdg-mp` and an empty workspace `ws-mp`;
    it asks before emptying the three. Your Eclipse is never changed and must lie outside the root,
    and keep to itself, as for the checks' Eclipse (below).
    The copy starts only when p2 and its `bundles.info` show no plug-in and it has the Marketplace
    client. `--proxy` sets the copy's *Network Connections* to `Proxy.java` (`--proxy-port <port>`
    for another port than 3128).
  - `none`: no Eclipse (a command to run, or something to look at).

  `XDG_DATA_HOME` moves Neovim's own data folder too, so Neovim plug-ins installed by a plugin
  manager are missing in an Eclipse started `fresh` or `checks`. Your real dedicated Neovim is not
  touched.

### The checks' Eclipse

Build the version under test first: `./mvnw verify -DskipTests` makes the update site ZIP
(`releng/io.github.jm6cnddxbwftaks.neovim4eclipse.updatesite/target/neovim4eclipse-<version>-SNAPSHOT.zip`).
`launch` then installs it for you, into a copy of your Eclipse, never into your Eclipse itself:

- **The copy.** Your Eclipse (`--eclipse <program>`, else the `ECLIPSE` environment variable, else the
  first of the usual places that has one: `eclipse` on `PATH`, `/opt/eclipse/current/eclipse` and
  the other folders in `/opt/eclipse`, the Eclipse Installer's `~/eclipse/<package>/eclipse/`,
  `/Applications/Eclipse*.app`, `C:\eclipse\eclipse.exe`, `%USERPROFILE%\bin\eclipse\current`;
  `common/EclipseCopy.defaultEclipse` lists
  them all) is
  copied to `~/var/n4e-checks/eclipse/` the first time. Its `plugins/` and `features/` are hard links
  to yours (the same bytes under a second name), so the copy takes a few hundred MB at most, not the 1 GB or
  more of a whole Eclipse, and a few seconds. Most of what is copied is what lies outside those
  two folders, such as a Node.js that a plug-in unpacked into the Eclipse (about 200 MB), and
  `configuration/`, which Eclipse writes to (without its OSGi cache, which the copy rebuilds).
  On another disk than your Eclipse, the files are copied instead. The folder copied must be an
  Eclipse (an `eclipse.ini` and `plugins/`): if `eclipse` on `PATH` is a script that starts one,
  name the real program with `--eclipse`. It must also keep to itself, or the copy's installs
  would land in yours: its p2 data and configuration inside it, and a p2 profile that *roams*
  (p2 then moves the profile's install folder to wherever the copy runs); `eclipse.ini`, and a
  macOS app's `Info.plist` (read only in the plain XML form Eclipse ships), may move no area out
  of it, and its `-startup` jar lies inside it. Every package from
  eclipse.org does; an Eclipse Installer install with its shared bundle pool under `~/.p2`, or
  one the director made without `-roaming`, is refused (`common/EclipseCopy.notSelfContained`).
  An Eclipse at another place (another `--eclipse`) replaces the copy, after a question.
- **The install.** p2's *director*, Eclipse's installer without a window, installs the newest ZIP
  into the copy, replacing the build it had: the same as *Help → Install New Software → Add… →
  Archive…*, in about two seconds. `--zip <file>` names another ZIP. A ZIP already installed (the
  same SHA-256) is not installed again. `launch` warns when a file in `plugins/` or `features/`,
  committed or not, changed after the ZIP was built. Then it reads the copy's `bundles.info` (the
  list of bundles Eclipse starts) and requires exactly one build of the plug-in there: once, an
  old build's line stayed behind when p2 replaced it, and every start then loaded it beside the
  new one ("Another singleton bundle selected" in the Error Log). If it finds more or none, it
  offers to make the copy anew (`--yes` does), and stops if the new copy is no better. If your
  Eclipse itself starts more than one build, it stops at once and deletes nothing.
- **While a checks' Eclipse runs,** `launch` changes nothing it uses: it will not install into
  the copy, empty `xdg` for a `fresh` card (its Neovim may run from there), or start a second
  Eclipse in the same workspace. Close it first. (`launch` finds it by the lock Eclipse keeps in
  each workspace under `~/var/n4e-checks`.)
- **`--own-eclipse`** starts your Eclipse as it is, with whatever plug-in you installed in it.
- **To start over,** delete `~/var/n4e-checks/eclipse` and `~/var/n4e-checks/eclipse-copy.properties`.
  Deleting the hard links leaves your Eclipse's files alone.

After `setup`, import `n4e-alpha` once in each workspace you use: *File → Import → General →
Existing Projects into Workspace*, root `~/var/n4e-checks/projects`.

## The format

Each card is a `###` heading with its id in backticks and its title, three lines of facts, the
steps, and the expected result:

- **On:** the platforms (`linux`, `macos`, `windows`), or `any` for a check done once on any
  machine.
- **Launch:** `fresh`, `checks`, `normal`, `new` or `none` (see above).
- **Areas:** the files the card depends on, as globs. A path without a leading `/` is inside the
  plug-in's source package (`plugins/io.github.jm6cnddxbwftaks.neovim4eclipse/src/io/github/jm6cnddxbwftaks/neovim4eclipse/`),
  so `util/NeovimDownload.java` is that class; `/pom.xml` is the root POM. `**` matches any number
  of folders, `*` anything within one name. `always` makes the card due in every release.
  `ManualChecksTest` (in `tests/unit`) fails if a glob matches no file, so a rename cannot quietly
  take a card out of `due`.
- **Expect:** starts the expected result, after the steps.

A step's own result goes right under it, on a line that starts with `⇒`, so you check it while the
step is in front of you. **Expect:** then says "each step's result, after its ⇒", or holds what
belongs to no single step (the gallery's list of pictures, a command's result).

A code block whose info string names platforms after the language (```` ```sh linux macos ````)
is shown on those platforms only.

## Gallery

### `gl-gallery` The gallery's pictures look right

- **On:** linux, macos, windows
- **Launch:** none
- **Areas:** dialogs/**, prefs/NeovimStatusSection.java, prefs/NeovimPage.java, prefs/NeovimPreferencePage.java, prefs/GetNeovim.java, prefs/PageLayout.java, util/GetNeovimText.java, util/StartFailureReport.java, util/OldNeovimProgram.java, util/NvimProbe.java, util/HeadedMessage.java, util/LabelText.java, editor/StartFailureNotice.java, editor/OldNeovimProgramNotice.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/ChecksGalleryTest.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/GalleryCamera.java, /pom.xml

The gallery draws the dialogs and preference-page notes that used to be checked by opening each
one by hand (`ChecksGalleryTest`, CONTRIBUTING.md, "Build and test"). Pictures are not stored or
compared: fonts, the operating system and SWT change pixels all the time, and a stored picture
could only be refreshed on its own platform. So a person looks, and only when `due` lists this card.

```sh linux
xvfb-run -a -s "-screen 0 1600x1000x24" ./mvnw verify -Pgallery -Dnvim.path=/path/to/nvim
```

```sh macos
./mvnw verify -Pgallery -Dnvim.path=/path/to/nvim
```

```powershell windows
.\mvnw.cmd verify -Pgallery "-Dnvim.path=C:\path\to\nvim.exe"
```

1. On Linux, `xvfb-run` is optional: on a desktop session the command runs without it. On every
   system the windows draw themselves into the pictures, so other windows may cover them; leave
   the test Eclipse in front, though, so the pictures show its windows active, as users see them.
   In PowerShell keep the quotes around `-Dnvim.path=...`: it splits an unquoted argument that
   starts with `-` at its first dot, so Maven would get `-Dnvim` and `.path=...` apart.
2. Open `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/target/gallery/index.html` in a
   browser and look at each picture against the text under it.
   ⇒ Each picture matches its caption (the list below).

**Expect:** every picture matches what its caption says to look for: the Get Neovim dialog at a
fresh start and with changed files, the done note with and without `-Dneovim4eclipse.nvim`, the
"Neovim not started" notice and the page note for each refused value, the old-preference note, the
leftovers note. The wording reads right, no stray `&` or markup, rows a little apart. (Text cut
off, over a window's edge or on top of other text fails the tests already: `DialogLayoutTest` and
`NeovimPageTest` in `tests/swt` check every one of these dialogs with `LayoutCheck`.) (On macOS with *Show
borders* on and a Java built for macOS 26 or later, such as Homebrew's, a frame around the page's
links is expected; Eclipse.app's own Java shows none, nor does any Java with the setting off.)

## Get Neovim

### `gn-download` Download installs, checks and attaches

- **On:** linux, macos, windows
- **Launch:** fresh
- **Areas:** util/PluginNeovim.java, util/ProcessorProbe.java, prefs/GetNeovim*.java, prefs/EclipseProxies.java, prefs/ExternalBrowser.java, editor/GetNeovimHandler.java

The dialog's part of Get Neovim, as a user meets it. The download's part is a test:
`NeovimDownloadLiveTest` (tag `network`, in `LikeCi --download`, which a release runs on each platform)
downloads the pinned release's archive from GitHub with the plug-in's own code, installs it and
runs it, and the installer is tested with archives of the tests' own (`NeovimInstallerTest`). So
a new Neovim release (the data file), or a change to the download or the installer, does not make
this card due; the dialog, its links and the menu do.

1. Launch for this card. Get Neovim opens by itself (its wording: the gallery). Cancel it; import
   `n4e-alpha` and open `notes.txt`.
   ⇒ After the cancel, no second dialog, and the editor keeps Eclipse's keys.
2. *Neovim → Get Neovim...* → **Download**.
   ⇒ Progress, then done. SHA-256 *Copy* works; the GitHub and VirusTotal links open in the
   browser. The editor attaches (or the note offers *Restart Neovim*).
3. Open the *Neovim* menu, then *Window → Preferences → Neovim*.
   ⇒ *Get Neovim...* has left the menu. The page says the dedicated Neovim is found and checked,
   with *Reinstall…*.

**Expect:** each step's result, after its ⇒.

### `gn-gatekeeper` macOS runs it without the quarantine prompt

- **On:** macos
- **Launch:** fresh
- **Areas:** util/NeovimDownload.java, util/NeovimInstaller.java, util/ArchiveExtractor.java

macOS marks a downloaded file as quarantined, and Gatekeeper then asks before running it; the
plug-in's own download must not leave that mark on Neovim. `NeovimDownloadLiveTest` checks it on
macOS in a test JVM; this card checks it in Eclipse's own app, which may mark what it writes. Which
Neovim release is pinned does not change the mark, so a new one does not make the card due.

1. Launch for this card. Get Neovim opens by itself: **Download**. Then import `n4e-alpha` and
   open `notes.txt`, so that Neovim starts.
   ⇒ No "cannot be opened" dialog. (The launch empties the plug-in's folder, so the Neovim
   checked is this card's own download: one an earlier release's run left there would pass
   without the changed code running.)
2. Run the command below (`mx` in place of `ma` on an Intel Mac).
   ⇒ `xattr` lists no `com.apple.quarantine`.

```sh macos
xattr -l ~/var/n4e-checks/xdg/neovim4eclipse-plugin/neovim/ma/bin/nvim
```

**Expect:** each step's result, after its ⇒.

## Search highlighting

### `sh-colors` Search matches readable in a light and a dark theme

- **On:** any
- **Launch:** none
- **Areas:** editor/SearchHighlighter.java, editor/NeovimHighlighter.java, editor/JumpLabelPainter.java, editor/SearchColors.java, editor/ThemeColorSource.java, util/OverlayColors.java, editor/GridCanvas.java, editor/NeovimPage*.java, editor/WindowPane.java, util/ViewText.java, core/HealthCheck.java, editor/NeovimWindowPanel.java, editor/FloatingWindows.java, util/FloatPlacement.java, util/GridSnapshot.java, /plugins/io.github.jm6cnddxbwftaks.neovim4eclipse/css/**, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/SearchGalleryTest.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/PairsPage.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/GalleryCamera.java

Whether a color reads well is for a person to judge; the painting itself is tested
(`SearchHighlighterTest`, `SearchHighlightingEndToEndTest`). The gallery takes the pictures in two
test Eclipses, one started in the light theme and one in Eclipse's dark theme, as a user's Eclipse
starts after choosing Dark (`SearchGalleryTest`).

```sh linux
xvfb-run -a -s "-screen 0 1600x1000x24" ./mvnw verify -Pgallery -Dnvim.path=/path/to/nvim
```

```sh macos
./mvnw verify -Pgallery -Dnvim.path=/path/to/nvim
```

```powershell windows
.\mvnw.cmd verify -Pgallery "-Dnvim.path=C:\path\to\nvim.exe"
```

Three of the pictures show real Neovim plug-ins: which-key's panel of key hints after `z` and
after `g`, and flash's jump labels. The repository holds no plug-in; they are taken from the
pinned copies ([UPGRADING.md](UPGRADING.md), "The plug-ins the tests run"), so fetch those first,
from the repository's root (on Windows in Git Bash):

```sh linux macos windows
java releng/tools/plugins/TestPlugins.java fetch
```

A plug-in that is not fetched leaves its pictures out, and the page says so.

which-key draws icons from a Nerd Font. The gallery's Eclipse keeps its data in a folder of its
own (`/tmp/neovim4eclipse-pictures`; on Windows `neovim4eclipse-pictures` in the Public folder). On
Linux it does not see the fonts of your account, so copy an icon font, such as
`SymbolsNerdFontMono-Regular.ttf`, into `/tmp/neovim4eclipse-pictures/neovim-home/data/fonts/`
before the run, or install it for the system. On macOS it sees your account's fonts, but the
system's fallback reaches only the newer icons (U+F0000 and up): with *Symbols Nerd Font* installed
and the default text font, a mix of icons and boxes is the expected picture (the older icons,
U+E000 to U+F8FF, come only from the text font). On Windows install it for the system (not
checked). Without it the icons are boxes, which is what a user without the font sees, and the rest
of the picture is still to be judged.

1. Open `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/target/gallery/search.html` in a
   browser.
   ⇒ Each of the fourteen pictures is there in the light and the dark theme, side by side; one whose
   plug-in is not fetched says what it needs.
2. Look at each pair against the text above it.
   ⇒ In both themes every match stands out from the editor's background, its text (syntax colors
   included, in the Java editor) stays readable, and the match under the caret is told apart from
   the others without hiding its text. In the picture of Neovim's own highlights, the flash and the
   `:match` read in both themes, in Neovim's colors. In the picture of the command-line window,
   its history reads in both themes, on the editor's own background. In the picture of the floating
   windows, the panel lies on the bottom of the text, right above the status line, and the note
   above it, both readable in both
   themes, with the editor's text showing around them. In the picture of Neovim's popup menu, the
   list hangs under the word being completed, inside its border, every entry reads, and the selected one stands out
   in both themes. In the two pictures of the page editors, the text reads on the editor's
   background in both themes, the error of `:messages` in Neovim's error color and the WARNING of
   `:checkhealth` in its warning color. In the two pictures of which-key, its panel
   lies right above the status line from the left edge on, its lines read in both themes, and no
   icon is cut off at the cell after it.

   On macOS the block caret inverts the cell under it: SWT's Cocoa `Canvas` draws a `Caret` as a
   white rectangle in the Difference blend mode, the same in Eclipse's own editors. On the dark
   theme's amber the caret's cell turns light blue, and a gray comment letter on it stays gray, as
   on the `f` of the current match in the dark Java picture. That cell is the caret, not the
   match: judge the match by its other letters.

**Expect:** each step's result, after its ⇒.

## Splits

### `sp-restart` Split stacks take dragged tabs and come back after a restart

- **On:** any
- **Launch:** normal
- **Areas:** editor/EditorSplits.java, editor/SplitEditorHandler.java

What the splits do is tested (`SplitsEndToEndTest`, `WindowLayoutTest`), and so is that a stack
the plug-in makes has the tags and the tab style of Eclipse's own editor stacks. A drag with the
mouse, and Eclipse's restore of the stacks at the next start, need a person and a restart.

1. Open `n4e-alpha`'s `notes.txt`, type `:vsplit` and Enter, then `:split ideas.txt` and Enter.
   ⇒ Three editors on screen: a second `notes.txt` on the left with `ideas.txt` (a new file, `[New]`)
   above it, the first `notes.txt` on the right; Neovim's cursor is in `ideas.txt`. (Do not save
   it: each launch removes `ideas.txt`, so that it is new on every run, step 3's too.)
2. Drag the `ideas.txt` tab onto the tabs of the right-hand stack, then back onto the tabs of the
   lower left stack.
   ⇒ Each drop moves the tab there, as between Eclipse's own stacks; `ideas.txt` ends up where it was.
3. *File › Exit*, then start the checks' Eclipse again the same way.
   ⇒ The stacks are back, with their editors (`ideas.txt` too, if Eclipse keeps a new file's
   editor; it was never saved). A click into each puts Neovim's cursor there, and `:wincmd l` and
   `:wincmd h` move between the left and the right stacks.
4. Type `:only` and Enter.
   ⇒ One stack, holding every editor as a tab; none was closed.

**Expect:** each step's result, after its ⇒.

## Terminal

### `tm-open` `:terminal` opens Eclipse's Terminal

- **On:** any
- **Launch:** checks
- **Areas:** util/EclipseTerminal.java, editor/EclipseTerminals.java, util/HostCommand.java

Which of the Terminal's two command ids is run, the messages, and that a typed `:terminal` starts
nothing in Neovim are tested (`EclipseTerminalTest`, `terminal_spec.lua`), and so is the message of
an Eclipse without the Terminal (`TerminalEndToEndTest`). The test Eclipse has no Terminal, so
that the command opens one needs an Eclipse that has it, such as the *Eclipse IDE for Eclipse
Committers* package (2025-09 and later: the new command id).

1. Open `n4e-alpha`'s `notes.txt`, type `:terminal` and Enter.
   ⇒ Eclipse's *Terminal* view opens with a shell whose folder is the one `notes.txt` is in
   (`pwd` there shows it); the editor shows no message.
2. Click back into `notes.txt`, type `:terminal make` and Enter.
   ⇒ A second shell opens in the same folder. Neovim's line, at the editor's bottom, says
   `terminal: opened Eclipse's Terminal in …; "make" was not run, type it there`, and `make` did not
   run in either shell.
3. Close the Terminal view, then type `:ls!` and Enter in `notes.txt`.
   ⇒ No `term://` buffer is listed: nothing was started in Neovim.

If you have an Eclipse of 2025-06 or older with the TM Terminal (the old command id), step 1 there
too.

**Expect:** each step's result, after its ⇒.

## Page editors (`:help`, `:messages`, `:checkhealth`)

### `pg-restart` No page editor after a restart

- **On:** any
- **Launch:** checks
- **Areas:** editor/NeovimPageEditor.java, editor/NeovimPageInput.java, editor/EditorAttachManager.java, editor/KeyboardHandBack.java

A page editor is never brought back: its window was in the Neovim that ended with Eclipse. Eclipse still keeps its
tab in the saved layout, which the plug-in closes at the start (`NeovimPageEditor.closeLeftovers`).
The tests' Eclipse saves its layout differently from yours, so only a real restart shows it.

1. Open `n4e-alpha`'s `notes.txt`, type `:help`, Enter; then click `notes.txt` and type
   `:messages`, Enter.
   ⇒ *Neovim: help* and *Neovim: messages* below `notes.txt`, as two tabs.
2. *File › Exit*, then start the same Eclipse again (run this card's `launch` again).
   ⇒ `notes.txt` is back, attached to Neovim; no *Neovim: help* or *Neovim: messages* tab and no
   empty tab, not even for a moment.

**Expect:** each step's result, after its ⇒. If an empty tab shows for a moment at the start, note
it: closing the page editors at Eclipse's exit as well would avoid it.

## Floating windows that take the keyboard

### `fl-prompt` A floating prompt across an app switch and with an input method

- **On:** linux, macos, windows
- **Launch:** checks
- **Areas:** core/lua/windows/floats.lua, editor/FloatingWindows.java, editor/LineInputMethod.java, editor/ComposingText.java, editor/CompositionLeftover.java, editor/CompositionUnderline.java, util/LineComposition.java, editor/EditorKeyContext.java, util/KeyContextRule.java, editor/GridCanvas.java, editor/CursorStyleController.java, editor/LineOnFocusLoss.java, util/Grids.java, util/FloatWindow.java, util/FloatPlacement.java, util/EnterDecision.java

Pickers are tested at pinned commits: Telescope, snacks.nvim and fzf-lua (`PickersEndToEndTest`,
`SnacksPicker*Test`, `FzfLua*Test`; fzf-lua only where `fzf` is on `PATH`, `live_grep` and snacks'
`files` only where `rg` is), with typing, Enter, every Ctrl letter in the prompt, the wheel, clicks
and real clicks (`RealMouseEndToEndTest`; on macOS only with the Accessibility permission). The
completion menus are tested (`CompletionPluginsEndToEndTest`), and which-key is in `sh-colors`'
pictures.

Left for a person: a prompt that stays open across a switch to another application, and, on macOS,
an input method composing in it (on Linux and Windows `InputMethodEndToEndTest` does that: there
leave out step 3, and step 4 shows `abcd`). Its files are the code those two depend on: the floats' Lua, focus
loss, the input method on the line, the floats' drawing and placement. The rest of the plug-in's
Lua, `LuaScripts.java` and `NeovimSession.java` are not among them: they change in nearly every
release, and the tests above cover what they do for a float (typing, Enter, the mode it reports). `float-prompt.lua`, which `ManualChecks.java setup` puts in `n4e-alpha`,
opens a floating prompt as a picker does, with no plug-in. Add a Japanese input method first, as
for `ime-compose` (only on macOS). The `checks` launch reads your own Neovim config, so a mapping of yours on
insert-mode `<CR>` or `<Esc>` changes steps 3 and 4.

1. In `n4e-alpha`'s `notes.txt`, type `:source float-prompt.lua` and <kbd>Enter</kbd>.
   ⇒ A box with a rounded border and the title *Float prompt* is drawn over the top of the
   editor; its `> ` prompt has Neovim's cursor, in insert mode, and the editor's caret is hidden.
2. Type `abc`, switch to another application, then click back on Eclipse's title bar (not in the
   editor).
   ⇒ The prompt is still open with `> abc` and the cursor after it, and typing `d` adds to it.
3. Switch to Japanese input and type `kyou`, press <kbd>Space</kbd> to convert (choose 今日 if
   another candidate is offered) and <kbd>Enter</kbd> to keep it.
   ⇒ The composing text and the candidate list appear at the prompt's cursor, not elsewhere on
   the screen; nothing reaches `notes.txt`, and the prompt shows `> abcd今日` once, still open.
4. Switch back to direct (ABC) input and press <kbd>Enter</kbd>.
   ⇒ The prompt closes, the message line shows `float prompt: abcd今日`, and `notes.txt` is as it
   was.

**Expect:** each step's result, after its ⇒.

## Starting Neovim

### `st-busy` The busy cursor while Neovim starts

- **On:** any
- **Launch:** checks
- **Areas:** util/BusyStart.java, editor/EditorAttachManager.java

That the start runs inside the busy cursor, on the same thread, is tested (`BusyStartTest`), and
every UI test's attach goes through it. Whether each system shows the cursor while the UI thread
waits is only seen on screen. The start is short (0.2 to 0.6 s), so keep the pointer over the
editor and watch it.

1. In `n4e-alpha`'s `notes.txt`, choose *Neovim → Restart Neovim...*, answer *Restart*, and type
   `dd` at once.
   ⇒ While Neovim starts, the pointer over Eclipse is the busy cursor; then it is the usual one
   again, and the line under the cursor is deleted.

**Expect:** each step's result, after its ⇒.

## Input method on Neovim's `:` line

Only on macOS: on Linux and Windows `InputMethodEndToEndTest` takes these steps with a real input
method (IBus with Anthy under X11, the Microsoft IME), and LikeCi runs it (CONTRIBUTING.md, "The
input method tests").

### `ime-quick` The input method, a quick once-over

- **On:** macos
- **Launch:** normal
- **Areas:** editor/FloatingWindows.java, editor/StatusLineRow.java, util/FloatPlacement.java, editor/CursorStyleController.java

One case of each kind, for a change around the input method (floats, the rows under the editor,
the caret). Skip it when `ime-compose` and `ime-keys` are due: they hold all of its steps. Add a
Japanese input method first, as for `ime-compose`.

1. In `n4e-alpha`'s `notes.txt`, `:` `echo "`, switch to Japanese, type `kyou`, press
   <kbd>Space</kbd> (choose 今日 if another candidate is offered) and <kbd>Enter</kbd>; switch to
   direct input, type `"` and <kbd>Enter</kbd>.
   ⇒ The candidate list opens at the line's cursor; the <kbd>Enter</kbd> that keeps 今日 does not
   run the line, the last one does, and the line shows `今日` once.
2. `:` `abc`, Japanese, type `ka`, press <kbd>Esc</kbd> (twice if the input method needs it).
   ⇒ The composition is gone and the line stays open on `:abc`. In direct input, one more
   <kbd>Esc</kbd> closes it.
3. `:source float-prompt.lua` and <kbd>Enter</kbd> (see `fl-prompt`); Japanese, `kyou`,
   <kbd>Space</kbd>, <kbd>Enter</kbd>; direct input, <kbd>Enter</kbd>.
   ⇒ The candidate list opens at the prompt's cursor, the prompt shows `> 今日` once, and the
   message line `float prompt: 今日`; `notes.txt` is unchanged.
4. `:source blink.lua` and <kbd>Enter</kbd> (see `ime-compose` step 5); `:` `echo "`, Japanese,
   `kyou`, <kbd>Space</kbd>, and watch for a few seconds; <kbd>Esc</kbd> until the line closes
   (the input method may take the first ones), direct input, `:source blink.lua` again.
   ⇒ While the words blink, the list stays at the line's cursor, and the second `:source
   blink.lua` stops the blinking.

**Expect:** each step's result, after its ⇒.

### `ime-compose` Japanese typed on the `:` line, and in Normal mode, reaches Neovim once

- **On:** macos
- **Launch:** normal
- **Areas:** editor/LineInputMethod.java, editor/ComposingText.java, editor/CompositionLeftover.java, editor/CompositionUnderline.java, util/LineComposition.java, /pom.xml

The input method's events come from the system itself. The decisions behind them are tested
(`LineCompositionTest`), and the SWT side with synthetic events (`LineInputMethodTest`). Add a
Japanese input method first: *Japanese – Romaji* in *System Settings → Keyboard → Input Sources*.

1. In `n4e-alpha`'s `notes.txt`, in Neovim mode, type `:`, switch to Japanese input and type
   `konnichiwa`.
   ⇒ Neovim's line opens on the editor's last row, under the status line. The text being composed
   shows underlined at the line's cursor, and the document's text does not change.
2. Press <kbd>Enter</kbd> to keep the text.
   ⇒ The line shows `:こんにちわ`: each kana once, no `kkk`, nothing doubled, and the line has not
   run.
3. Switch back to direct (ABC) input and press <kbd>Esc</kbd>.
   ⇒ The line closes; `notes.txt` is as it was.
4. `:` `echo "`, switch to Japanese, type `kyou`, press <kbd>Space</kbd> to convert (choose 今日
   if another candidate is offered), <kbd>Enter</kbd> to keep it, switch to direct input, type `"`
   and <kbd>Enter</kbd>.
   ⇒ After <kbd>Space</kbd> the candidate list opens at the line's cursor, not elsewhere on the
   screen. The <kbd>Enter</kbd> that keeps 今日 does not run the line; the last one does, and
   Neovim's line shows `今日`.
5. Type `:source blink.lua` and <kbd>Enter</kbd> (a file `ManualChecks.java setup` puts in
   `n4e-alpha`; it highlights the words `alp...` every half second and redraws, so that the text
   is redrawn while you compose, as a timer that redraws would). Then `:` `echo "`, switch to
   Japanese, type `kyou` and press <kbd>Space</kbd>, and watch the list for a few seconds; then
   <kbd>Esc</kbd> until the line closes (the input method may take the first ones), switch to direct
   input, and `:source blink.lua` again.
   ⇒ While the words blink, the candidate list stays at the line's cursor, and does not stay
   over the text. The
   second `:source blink.lua` stops the blinking, with no highlight left.
6. <kbd>Esc</kbd> to close any line and save `notes.txt` (`:w`). In Normal mode, with the cursor on
   a letter, switch to Japanese, type `kyou`, press <kbd>Space</kbd>, then <kbd>Enter</kbd> to keep
   it; switch to direct input and press `u`.
   ⇒ The text being composed shows at the cursor, the candidate list opens there, and the
   document's text does not change at any point. After <kbd>Enter</kbd> the editor's title shows
   no unsaved mark (`*`), and the cursor has not moved (the Enter that kept the text is the input
   method's). `u` changes nothing: Neovim says it is already at the oldest change.
7. Still in Normal mode: `r`, switch to Japanese, type `ka`, <kbd>Enter</kbd>; switch to direct
   input, `u`.
   ⇒ After <kbd>Enter</kbd> the letter under the cursor is `か`, and the cursor stays on it. `u`
   brings the letter back, and nothing else changes.
8. On `notes.txt`'s first line, in direct input: `viw` on `alpaca`, keep the mouse pointer over the
   word, and press <kbd>Ctrl+Cmd+D</kbd> (*Look Up*).
   ⇒ Its window shows `alpaca` (the first time, macOS may ask about privacy and dictionaries
   instead: answer, and press the keys again). <kbd>Esc</kbd> closes it, and the text is as it was.
9. In direct input, press <kbd>Cmd+Shift+F2</kbd> (Eclipse mode) and click in the middle of `alpaca`.
   Switch to Japanese, type `kyou` without <kbd>Enter</kbd>, and press the tool bar's Neovim button
   (Neovim mode).
   ⇒ The text being composed goes, and none of `alpaca`'s letters is underlined.

**Expect:** each step's result, after its ⇒.

### `ime-keys` Esc, a click, leaving Eclipse and Paste while composing

- **On:** macos
- **Launch:** normal
- **Areas:** editor/LineInputMethod.java, editor/ComposingText.java, editor/CompositionLeftover.java, editor/CompositionUnderline.java, util/LineComposition.java, editor/CommandLineEditHandlers.java, editor/LineOnFocusLoss.java, /pom.xml

1. `:` `abc`, switch to Japanese, type `ka`, press <kbd>Esc</kbd> (twice if the input method
   needs it to drop the text).
   ⇒ The composition is gone and the line stays open on `:abc`. In direct input, one more
   <kbd>Esc</kbd> closes the line.
2. `:` `abc`, Japanese, type `ka`, then click in the editor's text.
   ⇒ The click abandons the line, as any click in the text does: the line closes with its `:abc`
   and the composing `か`, and the cursor lands at the click. `か` reaches neither the line nor
   `notes.txt`; switch to direct input and type `:`: the new line is empty, no `か` comes back.
   The input method's candidate list, if one opened, closes with the first click. (Ending the
   composition is the plug-in's call to Cocoa's `discardMarkedText`.)
   Then <kbd>Esc</kbd>, do it again up to the click, then switch to direct input,
   press <kbd>Cmd+Shift+F2</kbd> (Eclipse mode: the next key goes to the text itself) and type
   `x`.
   ⇒ `x` appears at the caret, and `notes.txt`'s first line still begins `alphabet` (a
   composition left behind in SWT would delete that many characters there). <kbd>Cmd+Z</kbd>
   takes the `x` out, <kbd>Cmd+Shift+F2</kbd> goes back to Neovim.
3. `:` `abc`, Japanese, type `ka`, switch to another application and back to Eclipse.
   ⇒ The line stays open and has not run (another application taking the keyboard keeps it). The
   composition ended unsent: in direct input, type `d` and the line shows `:abcd`. <kbd>Esc</kbd>
   to close the line. Do it again up to the switch back, then <kbd>Esc</kbd> to close the line, switch to
   direct input, <kbd>Cmd+Shift+F2</kbd> and type `x`.
   ⇒ As in step 2: `x` at the caret, the first line still begins `alphabet`; <kbd>Cmd+Z</kbd>,
   <kbd>Cmd+Shift+F2</kbd>.
   Then in Normal mode, on `notes.txt`'s first line: `r`, Japanese, type `ka`, switch to another
   application and back.
   ⇒ Nothing changed: in direct input, type `x` and it replaces the character under the cursor
   (`r` still waited); `u` undoes it.
4. Copy `src` to the clipboard. <kbd>Esc</kbd> to close any line; `:`, Japanese, type `kaka`,
   <kbd>Enter</kbd> to keep it, then Eclipse's Paste (<kbd>Cmd+V</kbd>, or *Edit › Paste* chosen
   with the mouse or the arrow keys: with Japanese input on, the input method takes the menu's
   letter <kbd>P</kbd>).
   <kbd>Ctrl+V</kbd> is not Eclipse's Paste here: on the line it is Neovim's, and shows `^V`.
   ⇒ The line is `:かかsrc`; `notes.txt` is unchanged.
5. <kbd>Esc</kbd>; in ABC input, `:` `echo "` <kbd>Option+E</kbd> <kbd>E</kbd> `"`
   <kbd>Enter</kbd>.
   ⇒ Neovim's line shows `é` once. (Holding <kbd>E</kbd> on the line opens no accent menu: the
   README's Known limitations say so.)
6. In Normal mode, on a letter in the middle of `notes.txt`'s second line, Japanese, type `ka`, then
   press the tool bar's Neovim button (Eclipse mode). Type `ki`, <kbd>Enter</kbd>.
   ⇒ `か` is gone after the button; `き` shows in the text while composing and stays, once, at the
   cursor. The file's first line is as it was.
   Then type `ku` and press the button again (Neovim mode).
   ⇒ `く` leaves the text at once. `き` and everything else stay. In direct input, `:e!` and
   <kbd>Enter</kbd> bring the saved text back.

**Expect:** each step's result, after its ⇒.

## Status line and command line

### `sl-pictures` The status rows and a box scrolled sideways, in pictures

- **On:** linux, macos, windows
- **Launch:** none
- **Areas:** editor/StatusLineRow.java, editor/StatusRows.java, util/StatusLines.java, core/lua/statusline.lua, core/lua/ui2.lua, core/lua/windows/floats.lua, core/lua/viewport.lua, editor/ViewportFollower.java, util/Grids.java, editor/FloatingWindows.java, util/FloatPlacement.java, util/FloatWindow.java, editor/GridCanvas.java, util/CellMetrics.java, editor/TextColumns.java, util/ColumnStarts.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/StatusGalleryTest.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/PairsPage.java, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/**/GalleryCamera.java

What the rows show and where are tested: the line itself (`status_line_spec.lua`,
`StatusLinesTest`), the row and its margin (`StatusLineRowTest`, `StatusRowsTest`), both editors
side by side, a message under the status line, `'cmdheight'` 0 with the `:` line, its Tab list,
output and one key taking it away (`StatusBarEndToEndTest`; a page editor's in
`MessagesPageEndToEndTest`), where ui2's windows lie (`FloatPlacementTest`, `GridsTest`), and a box
under the cursor in an editor scrolled sideways (`FloatingWindowsEndToEndTest`, with the test
font). How the rows look beside Eclipse's own editor frame, and whether the box sits under the
caret with the system's own fonts, need a person. The gallery draws both, in a light and a dark
test Eclipse (`StatusGalleryTest`), so a person looks at pictures instead of setting the editors
up by hand. Per platform, since the fonts and the editor frame are the platform's.
`editor/NeovimEditorController.java`, which makes the rows, is not among its files: it changes in
most releases, and the tests above cover what it does for the rows.

```sh linux
xvfb-run -a -s "-screen 0 1600x1000x24" ./mvnw verify -Pgallery -Dnvim.path=/path/to/nvim
```

```sh macos
./mvnw verify -Pgallery -Dnvim.path=/path/to/nvim
```

```powershell windows
.\mvnw.cmd verify -Pgallery "-Dnvim.path=C:\path\to\nvim.exe"
```

1. Open `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/target/gallery/status.html` in a
   browser.
   ⇒ Each of the four pictures is there in the light and the dark theme, side by side.
2. Look at each pair against the text above it.
   ⇒ Each editor's status line names its own file and reaches its editor's right edge, the ruler
   at the end, with an empty row under it, and nothing of Eclipse's frame (tabs, scroll bars,
   rulers) covers a row or is covered. The active editor's line is in Neovim's `StatusLine`
   colors, the other's in the dimmer `StatusLineNC`. In the enlarged picture around the caret, the
   box's left edge is right under the marked cell (the caret's character: red, or teal or cyan
   where the picture has the block caret over it), not a character to its left or right, nor above
   the line (where cells were once rounded to whole pixels, on macOS it sat 18 points short at
   column 80; where they were counted from one average width, 2 points off at column 249; columns
   now come from the text's own layout, `editor/TextColumns`).

**Expect:** each step's result, after its ⇒.

### `sl-layout` An open `:` line kept when another application takes the keyboard

- **On:** linux, macos, windows
- **Launch:** normal
- **Areas:** editor/LineOnFocusLoss.java

An open `:` line is abandoned when an Eclipse view takes the keyboard, and kept when Eclipse's
window loses it (`LineOnFocusLossTest`, `FloatingWindowsEndToEndTest`). Another application
taking the keyboard is the system's to report, which a test cannot cause, so it needs a person.
The one decision is `editor/LineOnFocusLoss`'s (Eclipse has no active window after the keyboard
left); drawing the line is ui2's and tested (`StatusBarEndToEndTest`), so ui2's files are not
among this card's. How the rows look is card `sl-pictures`.

1. Open `n4e-alpha`'s `notes.txt`, type `:echo "abc` (no <kbd>Enter</kbd>), switch to another
   application, switch back to Eclipse.
   ⇒ The line is still open, `:echo "abc`. <kbd>Esc</kbd> closes it.

**Expect:** each step's result, after its ⇒.

### `sl-sideways` The sideways scroll of a touchpad or a mouse, in an editor scrolled sideways

- **On:** linux, macos, windows
- **Launch:** normal
- **Areas:** editor/ViewportFollower.java, editor/GridMouse.java, editor/NeovimWheel.java, util/WheelScroll.java, util/ViewportSize.java, core/lua/viewport.lua, editor/FloatingWindows.java, util/FloatWindow.java

Tested: the sideways wheel through a float that takes no mouse (`FloatingWindowsEndToEndTest`,
`NeovimWheelTest`, with synthetic events). A real touchpad's or mouse's sideways scroll (what each
system reports is not measured everywhere) needs a person. A box under the caret in an editor
scrolled sideways is card `sl-pictures`. Kept apart from it so that a change to the wheel does not
make the pictures due, nor the other way round; the floats' wheel (`editor/FloatingWindows`,
`util/FloatWindow.mouseFallsThrough`) serves both, so it is in both. `editor/NeovimEditorController.java`, which hands
the wheel to Neovim, is not among its files: it changes in most releases, and the tests above
cover its part.

1. Open `n4e-alpha`'s `wide.txt`: its first line is 100 characters (`ManualChecks.java setup`
   writes it at every launch). With the editor narrower than that line, type `90|`, so the
   editor is scrolled sideways. In Normal mode,
   scroll sideways a few notches each way with the touchpad, a mouse's sideways wheel, or
   Shift+wheel, over the text. Then
   `:lua vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), false, {relative = 'cursor', row = 1, col = 0, width = 6, height = 1, border = 'single', focusable = false})`
   <kbd>Enter</kbd>: a small empty box opens under the caret, and the caret stays in the text. The
   box never takes the cursor (`focusable = false`, and opened without entering it), so a click on
   it goes to the text behind it. Scroll sideways the same way with the pointer over the box.
   ⇒ Both times the text scrolls sideways, a few columns per notch, and the caret stays in view
   (Neovim drags it along, as with `zl`); the box does not swallow the scroll. `:fclose!` closes
   the box (a plain `:fclose` closes one of ui2's own windows, which lie above it).

**Expect:** each step's result, after its ⇒.

## Marketplace

### `mp-setup` First-time setup from the Marketplace, direct and behind a proxy

- **On:** linux, macos, windows
- **Launch:** new
- **Areas:** /features/io.github.jm6cnddxbwftaks.neovim4eclipse.feature/feature.xml, /releng/io.github.jm6cnddxbwftaks.neovim4eclipse.updatesite/category.xml, /releng/marketplace/listing.txt, prefs/GetNeovim*.java, prefs/EclipseProxies.java, util/ProxyChoice.java, util/NeovimDownload.java

What a new user does, from end to end: install from the Marketplace into a new Eclipse, let Get
Neovim install Neovim, open a file. Twice, once with a direct connection and once through an HTTP
proxy, since a proxy is where installs and downloads go wrong at work. The pieces are tested
apart (`InstallCheck` installs from the update site, `NeovimDownloadProxyTest` takes the download
through a proxy); this card is the only place they run in one go, with Eclipse's own Marketplace
client, as a user meets them. It needs the listing live on the Marketplace. (The proxy tool is
not among its files: its own test, `ProxyTest`, covers it, and a change to it alone is no reason
to install from the Marketplace again.)

The Eclipse is a new user's: a copy of yours (`ECLIPSE`, or `--eclipse <program>`), of any
version the plug-in supports. `launch` makes the copy anew
each time and makes it what a new user has, as `InstallCheck` makes its copy: the plug-in
uninstalled, the keys and hosts you told p2 to trust and the licenses you accepted left out (so the
install shows the license page and the Trust dialogs), the
preferences of its configuration area (your *Network Connections*, the plug-in's record of its
welcome note) and `dropins/` emptied (`links/` removed), the plug-in's own `-Dneovim4eclipse.*` settings left out of
`eclipse.ini`, and a plug-in folder and a workspace of its own, emptied first, so the plug-in
finds no Neovim, as on a new machine. Your other installed plug-ins stay; none of them is part of
the install. It needs the Marketplace client (*Eclipse IDE for Java Developers* and the other
packages from eclipse.org have it) and refuses a copy without it, or one that still has the
plug-in after the uninstall. An
Eclipse that does not keep to itself (one the Eclipse Installer made with its shared bundle pool
under `~/.p2`, say) is refused too, as for every copy: the uninstall would reach yours. The launch for the first run, direct (on Windows in Git Bash, as every tool):

```sh
java releng/tools/checks/ManualChecks.java launch mp-setup
```

For the second run, through a proxy, start the proxy in a window of its own (it prints a line for
each connection), then the same launch with `--proxy`, which sets the copy's *Window → Preferences
→ General → Network Connections* to *Manual*, HTTP and HTTPS through `127.0.0.1:3128`:

```sh
java releng/tools/checks/Proxy.java
```

If port 3128 is taken (the proxy says so), start it with `--port <number>` and launch with
`--proxy-port <number>` in place of `--proxy`.

1. Launch for this card (above).
   ⇒ Eclipse starts; nothing about Neovim yet.
2. *Help → Eclipse Marketplace…*, search for `Neovim`, and *Install* on **Neovim for Eclipse**;
   confirm, accept the license (EPL-2.0), *Finish*.
   ⇒ The license page shows the EPL-2.0. Eclipse asks to trust the host
   `https://jm6cnddxbwftaks.github.io` (an older Eclipse may not ask this), then the PGP key
   *Neovim for Eclipse releases*, fingerprint
   `A91F 53D8 931B 7FD0 D146 8618 6CC9 E446 147B 063C` (README, *Install*); after *Trust
   Selected*, it asks to restart. No question about *unsigned content*.
3. Restart.
   ⇒ *Get Neovim* opens by itself, its *Why* line saying the dedicated Neovim is missing.
4. **Download**.
   ⇒ Progress, then done.
5. *File → New → Project… → General → Project*, then a file `a.txt` in it, and open it.
   ⇒ Neovim attaches: the mode in the status bar, the welcome note. `ihello`, Esc, `:w` saves
   the file.
6. Behind a proxy: close Eclipse, start the proxy (above), and launch again with
   `java releng/tools/checks/ManualChecks.java launch mp-setup --proxy`. Look at *Window →
   Preferences → General → Network Connections*, then steps 2 to 5 again.
   ⇒ The dialog shows *Active Provider* **Manual** and `127.0.0.1`, port `3128` (or the one
   `--proxy-port` gave), for HTTP and
   HTTPS. Then the same results as before. The proxy's lines include
   `CONNECT marketplace.eclipse.org:443` (the Marketplace client),
   `CONNECT jm6cnddxbwftaks.github.io:443` (the update site), and `CONNECT github.com:443` and
   `CONNECT release-assets.githubusercontent.com:443` (Get Neovim's download): all of them took
   the proxy.

**Expect:** each step's result, after its ⇒, on each platform.

## Developer tools

### `tl-prompt` The Neovim for Eclipse Prompt in your own shell

- **On:** linux, macos, windows
- **Launch:** none
- **Areas:** /releng/tools/shell/**, /releng/tools/common/EclipseCopy.java

The finder's rule, the commands' names and the docs' table of them, and both launchers' start-up (your startup files first,
the JDK first on `PATH`, the mark, the checkout) are tested, with a home folder of the test's own
(`ToolShellTest`). What only you see is the prompt in your own terminal, with your own startup
files and prompt theme. From the repository's root, start the one for your shell (on Linux either):

```sh linux macos
releng/tools/shell/n4e-shell
```

```sh linux windows
releng/tools/shell/n4e-shell.bash
```

1. Start the prompt.
   ⇒ Your own prompt, theme and aliases, with a cyan `(neovim4eclipse)` in front. Above it,
   *Neovim for Eclipse Prompt* lists the checkout (branch and commit) and a `JAVA_HOME` of release
   22 or newer, and the folder is the checkout.
2. `cd ~`, then `n4e-mc due`, then `pwd`.
   ⇒ The cards due are listed (the tool ran from the checkout), and `pwd` is still your home.
3. Type `exit`, then open a new terminal window and press the Up arrow a few times.
   ⇒ The commands you typed in the prompt are in its history: they went to your usual history
   file. (The shell you started the prompt from keeps its own history until it exits.)

**Expect:** each step's result, after its ⇒.

## Release

These follow [CONTRIBUTING.md](../CONTRIBUTING.md), "Releasing"; each is done once, on any machine
that has the platform.

### `rl-tests-linux` Every test on Linux

- **On:** any
- **Launch:** none
- **Areas:** always

```sh
java releng/tools/release/Release.java check
```

**Expect:** every module passes, on the commit that will be released (the Release tool's `check`
runs `LikeCi.java --download --clipboard` and records the commit for `promote`). A `warning:` line about
`--download` or `--clipboard` means the download test, or on macOS and Windows the tests of the
computer's clipboard, did not run: a `local.properties` changed the `tests` setting.
The line `LikeCi: the input method tests did not run` must not be there: those tests stand for the
`ime-*` cards on Linux. It names the programs to install. (On Windows they run in `rl-tests-windows`.)

### `rl-tests-macos` Every test on macOS

- **On:** any
- **Launch:** none
- **Areas:** always

```sh
java releng/tools/ci/LikeCi.java --download --clipboard
```

**Expect:** every module passes, on the commit `check` printed. Copy nothing while it runs, here or
in a virtual machine that shares its clipboard: `--clipboard` adds the tests that use the computer's
own (CONTRIBUTING.md, "The clipboard in tests"). Without the Accessibility
permission the tests that send real keys and clicks are skipped; card `rl-real-input-macos` runs
them.

### `rl-real-input-macos` Real keys and clicks on macOS

- **On:** macos
- **Launch:** none
- **Areas:** editor/NeovimPage*.java, editor/WindowPane.java, editor/PageCommandsRun.java, editor/SendKeyHandler.java, editor/GridMouse.java, editor/NeovimMouse.java, editor/FloatingWindows.java, /plugins/io.github.jm6cnddxbwftaks.neovim4eclipse/plugin.xml, /tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/io/github/jm6cnddxbwftaks/neovim4eclipse/editor/RealInput.java

The tests that send keys and clicks through the system (a real Ctrl+W in a page editor, a real
click on a picker's list and in the text, Cmd+click) run on macOS only where the app running them
has the Accessibility permission, which lets that app control the whole Mac; so they are run with
it for a release, and it is turned off again (CONTRIBUTING.md, "Real keys and clicks on macOS").
After `rl-tests-macos`, which installs the pinned Neovim these use.

1. In *System Settings → Privacy & Security → Accessibility* (*Device Control and Data Access* on
   newer macOS), turn on the app you run the tests from (Terminal, iTerm2, your IDE).
   ⇒ The app is listed, switched on.
2. In that app, from the repository's root, run the commands below; leave the Mac alone while
   they run (about a minute).
   ⇒ `BUILD SUCCESS`, and the `grep` prints nothing: no test was skipped for the permission. If it
   prints a file, restart the app and run them again.
3. Turn the app's permission off again.
   ⇒ The switch is off.

```sh macos
./mvnw verify -Pui -Dnvim.path="$(ls -d "$PWD"/.tool-cache/like-ci/nvim-macos-*/bin/nvim)" \
  -Dtest='RealMouseEndToEndTest,PickersEndToEndTest,NeovimPagesEndToEndTest' \
  -Dsurefire.failIfNoSpecifiedTests=false -DfailIfNoTests=false
grep -l "Accessibility not granted" tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/target/surefire-reports/*.xml
```

**Expect:** each step's result, after its ⇒.

### `rl-tests-windows` Every test on Windows

- **On:** any
- **Launch:** none
- **Areas:** always

In Git Bash:

```sh
java releng/tools/ci/LikeCi.java --download --clipboard
```

**Expect:** every module passes, on the commit `check` printed. Copy nothing while it runs, as in
`rl-tests-macos`, and do not run the two at the same time where they share a clipboard. Leave the
keyboard and the mouse alone when LikeCi says the input method tests press real keys (about ten
seconds). `InputMethodEndToEndTest` must not be in the list of skips: those tests stand for the
`ime-*` cards on Windows, and they skip only where Japanese is not installed.

### `rl-tests-windows-1core` Every test on Windows, on one core

- **On:** any
- **Launch:** none
- **Areas:** always

A loaded machine shows timing bugs a fast one hides (CONTRIBUTING.md, "Tests on a loaded
machine"); right before the release.

In Git Bash, pin that shell to core 0, then run LikeCi from it, telling each JVM it has one core
(CONTRIBUTING.md, "Tests on a loaded machine", says why both). Open a new Git Bash afterward to
use every core again:

```sh
powershell -Command "(Get-Process -Id $(cat /proc/$$/winpid)).ProcessorAffinity = 1"
JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=1 java releng/tools/ci/LikeCi.java
```

**Expect:** every module passes.

### `rl-publish` Release installable

- **On:** any
- **Launch:** none
- **Areas:** always

1. Run `java releng/tools/checks/InstallCheck.java` (the Release tool offers it last, after
   `next`). It installs the release from the update site into a fresh copy of your Eclipse,
   trusting only the release key, and offers to start that Eclipse; say yes.
   ⇒ The install passes, and the Eclipse starts.
2. In that Eclipse, let Get Neovim install Neovim, then open a text file.
   ⇒ Get Neovim opens at the first start, and the file attaches after it (Neovim's mode in the
   status bar).

**Expect:** each step's result, after its ⇒.
