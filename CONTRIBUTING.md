# Contributing

Thank you for helping. This page says how to build, test and change the plug-in. To understand how
it works, read [docs/LEARNING.md](docs/LEARNING.md) (Eclipse and Neovim concepts) and
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) (the design) first.

## Set up

- **JDK 21** or newer.
- **Neovim 0.13.0**, the oldest supported version and the one CI tests, for the integration and
  end-to-end tests. Without `-Dnvim.path` the tests use what the plug-in uses without its startup
  option `-Dneovim4eclipse.nvim`: the dedicated Neovim, `~/.local/share/neovim4eclipse-plugin/neovim/<code>/bin/nvim`
  (Windows: `%LOCALAPPDATA%\neovim4eclipse-plugin\neovim\<code>`; *Get Neovim* puts
  it there, docs/USER_GUIDE.md, "Get Neovim"), and only if its files match the pinned release. Nothing else is
  searched. `-Dnvim.path=...` (the absolute path of the program, not a folder) picks another; the UI
  tests pass it on to the test Eclipse as `-Dneovim4eclipse.nvim` (the `nvim-path` profile in their
  `pom.xml`), so it is set before the plug-in starts, as for a user's Eclipse started with it. A newer
  Neovim works too, but only the version above is what CI checks. Tests that find none are skipped, not failed:
  check the "Skipped" count.
- **Eclipse IDE for Eclipse Committers** (it includes PDE, the plug-in development tools), 2024-12 or
  newer, if you want to run the plug-in from the IDE.
- No Maven installation is needed: `./mvnw` (`mvnw.cmd` on Windows) downloads the pinned version.

## Build and test

**Before a push, run `java releng/tools/ci/LikeCi.java`** (from the repository's root). It runs the
tests the way the *Build* workflow on GitHub does: it installs the pinned Neovim under `.tool-cache/like-ci/`
with CI's own command (downloaded once, kept while its files match the pin), fetches the pinned
Neovim plug-ins the tests run (`releng/test-plugins.properties`; without a network they
are left out and those tests skipped), runs the tests with it (on Linux under `xvfb-run`, as CI), and
lists what each module skipped. A failure that only CI would show shows up here first, a change
that does not compile included. It runs CI's test groups and three that CI leaves out: the Java editor
tests and those that measure time (`-PbeforePush`, "Running the tests before a push" below), and
those that type through a real input method ("[The input method tests](#the-input-method-tests)"); on a
machine with four processors or more the unit tests run beside the other modules
("[What runs at the same time](#what-runs-at-the-same-time)"). `--ci-only` runs CI's groups alone,
with CI's own Maven commands. `--download` adds the test that downloads the pinned Neovim from GitHub:
only right before a release ("The download test", below). `--clipboard` adds the few tests that use the computer's own
clipboard, on macOS and Windows ("[The clipboard in tests](#the-clipboard-in-tests)"). `--clean`, alone or with the others, first deletes the build
output, as a runner starts from an empty checkout: use it after a changed method signature or `static final String`, whose
unchanged callers would otherwise keep the old code. Not while a runtime Eclipse started from the
IDE is open, since `clean` deletes the `lib/*.jar` it uses.
`LikeCiTest` keeps the commands of `--ci-only` equal to the workflow's. On Windows run it, as every
tool, from Git Bash ("Developer tools: where they run").

<a id="like-ci-on-ubuntu"></a>
**Like CI, on Ubuntu.** The Linux jobs run on GitHub's Ubuntu runner of the release `<ci.ubuntu>`
pins in the root `pom.xml`. The UI tests measure drawn text, so a test can pass on one machine and
fail on the runner for a font alone. The closest copy of the runner is an Ubuntu **Server** VM of
that release (Server, not Desktop, which installs many fonts the runner lacks), with `xvfb` and the
fonts the runner has, running `LikeCi --ci-only`. To compare a machine with the runner,
`java releng/tools/ci/LikeCi.java --text-stack` prints the fonts and text libraries the Build's
step *Runner's text stack* prints (Debian and Ubuntu only); put the two side by side. What stays
different: the processor (the runner's is x86_64; the VM's may not be), the runner's speed, and
package updates between GitHub's weekly image rebuild and the VM's own. When CI moves to another
Ubuntu (docs/UPGRADING.md, *GitHub Actions and the runner*), the VM moves too.

```bash
java releng/tools/ci/LikeCi.java                # before a push: CI's test groups and those it leaves out, run as CI runs them
java releng/tools/ci/LikeCi.java --clean        # the same from an empty build
java releng/tools/ci/LikeCi.java --ci-only      # only the test groups CI runs
java releng/tools/ci/LikeCi.java --clipboard    # also the tests that use this computer's clipboard (macOS, Windows)
java releng/tools/ci/LikeCi.java --download --clipboard   # right before a release: also Get Neovim's real download from GitHub
java releng/tools/ci/LikeCi.java --text-stack   # this machine's fonts and text libraries, as the Build prints the runner's
./mvnw verify                                   # plug-in, unit/text/SWT tests, update-site ZIP
./mvnw verify -Pui -Dnvim.path=...              # ... and the UI tests (opens an Eclipse window)
./mvnw verify -PuiHeavyJava -Dnvim.path=...     # only the UI tests that need Java tooling (slow)
xvfb-run -a -s "-screen 0 1600x1000x24" ./mvnw verify -Pscreenshots   # retake the listing screenshots
xvfb-run -a ./mvnw verify -Pgallery -Dnvim.path=/usr/bin/nvim   # draw the dialogs and search highlights the manual checks look at (target/gallery)
./mvnw verify -DskipTests                       # build only
./mvnw test -f tests/unit/pom.xml               # fast unit tests, no Eclipse or Neovim
./mvnw test -f tests/text/pom.xml               # text-model tests (IDocument), no workbench or display
./mvnw test -f tests/swt/pom.xml                # SWT widget tests: a display, but no workbench
./mvnw test -f tests/unit/pom.xml -Pintegration -Dnvim.path=...   # against a real Neovim
./mvnw verify -Pui -Dnvim.path=... -Dtest.wait.seconds=60   # any of these with more time per wait (default 15)
xvfb-run -a ./mvnw verify -PtimeoutReliant -Dnvim.path=...   # only the tests that depend on the machine's speed
xvfb-run -a ./mvnw verify -PbeforePush -Dnvim.path=...   # the groups LikeCi runs, but the input method's, in one Maven run (see below)
releng/input-method-session.sh ./mvnw verify -PinputMethod -pl '!tests/unit,!tests/text,!tests/swt' -Dnvim.path=...   # Linux: only the input method tests
./mvnw verify -PinputMethod -pl '!tests/unit,!tests/text,!tests/swt' -Dnvim.path=...   # Windows, macOS: the same, on your desktop (keyboard and mouse alone for ~10 s; macOS under a minute)
taskset -c 0,1 ./mvnw verify -Pui               # any of these on two cores, as a CI runner (Linux; Windows and macOS below)
```

**An unknown profile fails.** `-P` with a name that neither the modules being built, their parent
POMs nor your `settings.xml` have stops the build at its start ("The requested profile doesn't
exist: ..."), by a rule in the root `pom.xml`. Maven alone only warns and leaves the profile's tests
out, so a misspelled `-Pintegraton` would pass without running them.

**Downloads during a build.** `.mvn/maven.config` (it can hold no comments, so the reason is here)
raises Maven's retries of a failed artifact download from 3 to 5
(`aether.transport.http.retryHandler.count`): one dropped connection to Maven Central should not
fail a build, locally or on a CI runner. The workflows retry the Maven wrapper's own download of
Maven, and `UpdateNeovimDownloads.java install` retries Neovim's.

**Running the tests before a push.** `-PbeforePush` runs in one build what `LikeCi` runs: the unit, text, SWT and UI tests as
`-Pui` does, the integration tests (`-Pintegration`), the Java editor tests (`-PuiHeavyJava`, so the
test Eclipse gets the Java development tools), and the `timeoutReliant` ones. The screenshots
and the gallery stay out, since they are not tests (the screenshots take the Marketplace images),
the download test and the input method tests have runs of their own (the next two paragraphs), and those that use the computer's clipboard
need `-PsystemClipboard` beside it ("[The clipboard in tests](#the-clipboard-in-tests)"). Listing the profiles instead
(`-Pui,uiHeavyJava,timeoutReliant`) does not add them up: each one sets which tags run, and the last
one wins. Pass `-Dnvim.path` as for `-Pintegration`. It is the slowest run (a large first download
for the Java tools), so use it before a push, not for every commit. One
coverage report per module covers all the groups it ran (`tests/unit/target/site/jacoco-beforePush`).

**The download test, right before a release.** The one test tagged `network`
(`NeovimDownloadLiveTest`) has Get Neovim's code download the pinned Neovim from GitHub (the size
`util/neovim-downloads.properties` gives), install it and run it: only the archive the data file
pins, checked before it runs. Its answer changes only with the pin or with that code, so it is not
in `-PbeforePush`, which runs often: every run would fetch the same archive again. A release runs it once
on each system, with `LikeCi --download --clipboard`: `Release.java check` does on its machine, and prints
that command for the other two. Alone, for example after a change to `util/NeovimDownload`:
`./mvnw test -f tests/unit/pom.xml -Pnetwork`. Behind a proxy, set
`JAVA_TOOL_OPTIONS='-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>'`, which reaches the test's
own JVM. Every other run tests the same code without GitHub: the download against a local server
and a proxy, the installer with archives of the tests' own.

<a id="the-input-method-tests"></a>
**The input method tests.** `InputMethodEndToEndTest`, tagged `inputMethod`, types Japanese as a
person does: `kyou`, Space until the list of candidates opens, Enter. It checks that the list opens at
the cursor of Neovim's `:` line (or of a float's prompt), that the word arrives once, and what Esc, a
click, Paste, another application and a change of the text do meanwhile; and in Normal mode, that the
file and its undo history stay as they were, that `r` takes the committed character, and that switching
between Eclipse mode and Neovim mode, activating another editor or detaching Neovim while composing
leaves the file as it was. Before it, a person checked
that before a release; the card `ime-keys` ([docs/MANUAL_CHECKS.md](docs/MANUAL_CHECKS.md)) has the
few steps macOS leaves to one. The steps are
the same on each system; how a key is pressed and where the candidate list is found is each
system's `InputMethodDriver` (`IbusDriver`, `MicrosoftImeDriver`, `MacInputMethodDriver`), so a test
reaches the keyboard only through it.

On Linux, `releng/input-method-session.sh` runs a command in a small desktop session made for it: a screen
(Xvfb), a message bus (D-Bus), a window manager (metacity) and an input method (IBus with Anthy),
with a home folder of their own, so the tests neither type on your screen nor teach your own input
method a word. Outside that session the tests fail at once. They need, on Debian or Ubuntu:

```bash
sudo apt-get install procps xvfb xauth dbus-daemon metacity ibus ibus-gtk3 ibus-anthy xdotool python3-gi gir1.2-gtk-3.0
```

`LikeCi` runs them after the other tests (about 12 s), in a Maven run of their own: the session's window
manager would change what every other UI test sees, and CI has none. Where a program is missing,
LikeCi goes on and says at the end "the input method tests did not run" and why.
GitHub's runner does not have these programs, so CI does not run them. Not covered: Wayland, where GTK
reaches the input method another way.

On Windows they type on your own desktop, in Eclipse's test window, with the Microsoft IME: add
*Japanese* in *Settings → Time & language → Language & region* (without it they skip, and LikeCi's
list of skips says why). Windows has no session of its own to give them, so they keep these rules,
in `MicrosoftImeDriver` (SWT's public API where it has one, Win32 through JNA, which Eclipse ships, for
the rest): a key goes out only while the test's window is Windows' foreground window,
a click only while that window is also the one under the pointer, checked before each one
(`SendInput` gives a key to the window in front and a click to the one under the pointer), and a key
pressed is always let go; after each test, also a failed one, the keyboard layout and the
input method's state are put back as the run found them, with that window in front; no language, layout or setting of Windows is added or changed. They take
about ten seconds; leave the keyboard and the mouse alone meanwhile (LikeCi says when they start).
The Microsoft IME learns the words they commit (今日 and the like), as from your own typing; its
settings clear that history. By hand:

```powershell
.\mvnw.cmd verify -PinputMethod -pl '!tests/unit,!tests/text,!tests/swt' "-Dnvim.path=$(Resolve-Path .tool-cache\like-ci\nvim-win*\bin\nvim.exe)"
```

On macOS they use Apple's own Japanese input method: add *Japanese – Romaji* in *System Settings →
Keyboard → Input Sources* (without it they skip, as on Windows). They need no Accessibility permission,
unlike the [real keys and clicks](#real-keys-and-clicks-on-macos): the keys and clicks go into the test
Eclipse's own event queue, where Cocoa hands them to the input method, so no other program can get one,
and the pointer does not move. What does reach further is the input source, which macOS switches for the
whole Mac: leave the keyboard alone for the minute they take. Each test puts back the one the run found, also
a failed one; a run you kill in the middle can leave another one on, and the menu bar's input menu switches
it back. The input method learns the words they keep, as on Windows.
By hand:

```bash
./mvnw verify -PinputMethod -pl '!tests/unit,!tests/text,!tests/swt' -Dnvim.path="$(ls -d "$PWD"/.tool-cache/like-ci/nvim-macos-*/bin/nvim)"
```

The UI tests in `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests` run only with `-Pui`. They
start an Eclipse workbench, which opens a window for about 15 seconds, so a plain `./mvnw verify`
leaves them out (it still compiles them). On a headless Linux machine run
`xvfb-run -a ./mvnw verify -Pui`, which keeps the window on a virtual display. CI always runs them on
Linux, and on Windows and macOS when a *Run workflow* asks (the *Build* workflow's `windows` and
`macos` jobs, "Continuous integration" below), but run `-Pui` yourself before you push a change to
the editor, the session or the end-to-end behavior: CI only shows a failure after the push.

The Java-editor checks (Format, Rename, Organize Imports, a save action, a template, `gd`/`K` as
Open Declaration and the Javadoc hover, folded imports) need the Java development tools in the
test Eclipse, which the normal UI run leaves out to stay fast. They are in `JavaEditorEndToEndTest`,
tagged `heavyJava`. `LikeCi` runs them (`-PbeforePush`), and `./mvnw verify -PuiHeavyJava` runs
only them; both add the `org.eclipse.jdt` feature to the test Eclipse (a large first download, a
slower start). `-Pui` leaves them out, and so does CI. Run them after changing
how Eclipse's own edits reach Neovim (`sync/`, `DocumentPush`, `CaretSync`) or the `gd`/`K` key
lookup. The fragment uses JDT only through IDs (editor, commands, natures, preferences), so it
does not depend on JDT and still starts without it.

`ScreenshotCaptureTest`, tagged `screenshots`, is not a check: it takes the Marketplace screenshots
(`docs/design/MARKETPLACE.md`, *Images*). Only `-Pscreenshots` runs it; `-Pui` leaves it out.

`ChecksGalleryTest`, tagged `gallery`, is not a check either: it draws the dialogs and the
preference page's Neovim notes that the [manual checks](docs/MANUAL_CHECKS.md) before a release look at (the Get Neovim
dialog at a fresh start, the "Neovim not started" notice for each value `-Dneovim4eclipse.nvim`
refuses, the old-preference note, ...) into `target/gallery/*.png`, with an `index.html` that puts
each picture under its topic and says what to look for. Looking at the pictures replaces opening
each dialog by hand. Several pictures show folders (the dedicated Neovim's, a refused
program's), so the profile keeps the plug-in's data and the test's own files under `pictures.home`
(`/tmp/neovim4eclipse-pictures`; on Windows `C:\Users\Public\neovim4eclipse-pictures`;
`-Dpictures.home=...` for another) instead of `target/`, which usually sits in your home folder: a
picture then shows no account name and can be sent on. `gallery/PicturesFolder` refuses that folder
if it is a link, or another account's when it is outside your home folder (inside it, no other
account can have made it, and on Windows an elevated run's files belong to Administrators). `SearchGalleryTest`, in the same profile, pictures the search highlights in a
text file and the Java editor into `search.html` (and, from the pinned plug-ins, a real plug-in's
floating windows and jump labels: [docs/MANUAL_CHECKS.md](docs/MANUAL_CHECKS.md), card `sh-colors`); the profile then starts a second test Eclipse
with Eclipse's dark theme (`-cssTheme org.eclipse.e4.ui.css.theme.e4_dark`, as a user's Eclipse
starts after choosing Dark), which takes those pictures again, so the page shows each in both
themes. `StatusGalleryTest` does the same for the status rows of two editors side by side, a
box under the caret in an editor scrolled sideways and Neovim's line numbers, into `status.html` (card `sl-pictures`). The profile adds the Java development tools and the theme plug-in to the test Eclipse. Whether any text is cut off, overlaps or hangs over a window's edge is not left
to the eyes: `DialogLayoutTest` and `NeovimPageTest` (both `tests/swt`) check the
same dialogs and notes with `LayoutCheck` (the fragment's `shared-swt/` folder) on every run. Only `-Pgallery` runs it (`-Pui` and `-PbeforePush` leave it out); take it on each
platform, since each draws its own fonts and spacing. The windows draw themselves into the
pictures (`gallery/GalleryCamera`; nothing is read from the screen), so another program's window
cannot end up in one. The run asks for the front itself only once per theme, right before the
two page editors' pictures (`:messages`, `:checkhealth`): a page editor is drawn only once it has
the focus, which needs its program in front (`SearchGalleryTest.takeTheView`). Otherwise it never
does: `-Pgallery` skips the unit, text and SWT tests (whose windows would), the camera activates a
window only while the test Eclipse is already in front, and the search pictures take the editor's
keyboard focus only then (`UiTestSupport.focusWithoutTakingTheFront`). A test Eclipse may still come forward as it starts
(on macOS the light one did, for about a second; the dark one and the dialogs did not). Pictures taken while you
work elsewhere show the windows inactive (a plain default button, no caret): leave the run in
front for a gallery to keep. With *Show borders* on (*System
Settings → Accessibility → Display*), expect a frame around the links in the preference page's group:
the look follows the macOS SDK the test's Java was built with, and for a Java built for macOS 26 or
later (Homebrew's openjdk) AppKit draws that setting's outline around a link (a text view inside a
scroll view, in SWT). Eclipse.app's own Java, built for an older SDK, shows no frame with the same
setting, and with *Show borders* off neither Java does (checked with *Increase contrast* on, which only darkens the frame); SWT itself
does nothing for these settings on macOS.

**Which module a test belongs in.** Put a test in the cheapest module that can run it:

1. `tests/unit` when the code is in `util` or `core` (no Eclipse at all).
   - **Lua that runs inside Neovim** (`core/LuaScripts` and the files in `core/lua/`: which `:`
     commands Eclipse carries out, the write hook, the yank hook, leaving a folder) is tested in Lua, in
     `tests/unit/src/test/lua/*_spec.lua`, inside a headless Neovim without the Java session:
     what a script sends to Eclipse is recorded instead of sent, and keys typed with
     `nvim_feedkeys(keys, 'xt')` are done when the call returns, so nothing waits.
     `LuaScriptsInNeovimTest` runs each Lua test in a Neovim of its own, under `-Pintegration`
     (it needs a real Neovim). `src/test/lua/harness.lua` explains the helpers and the one limit:
     a test cannot show that something stays open. Example:
     `t.type(':wa<CR>'); t.eq({ { 'wall', false, {} } }, t.sent('eclipse_command'))`.
     After each test's own checks the harness checks one rule more: a document buffer Neovim
     unloaded is loaded again only with Eclipse's text, through its `BufReadCmd` hook (a load under
     `'eventignore'` reads the file from disk and loses unsaved changes). It runs after every test,
     so a route that breaks it fails wherever it shows up; `t.loads_unchecked(why)` leaves it out of
     a test that breaks it on purpose. Every command Eclipse carries out (`:Eclipse window` aside,
     which no route of Neovim's runs) goes through every route to Neovim (typed, a mapping, a macro,
     `@:`, `:normal`, a `<Cmd>` mapping, `:execute`, Lua) in `command_routes_spec.lua`, one test per
     cell: a command added to `util/HostCommand` needs its row there, or a test fails.
     Test the Java side of the same case (what the plug-in does with the notification) without
     Neovim, and keep one test through the real session only for the connection between the two.
2. `tests/text` when the code uses `IDocument`, `Document` or `DocumentEvent` but no SWT widget and
   no workbench. Example: `BufferSynchronizer` applies Neovim's line changes to a real `Document`;
   its test needs the text model, not an editor. The class must also be listed in the compiler
   includes of `tests/text/pom.xml`.
3. `tests/swt` when the code works on SWT widgets (a `StyledText`, painting, folded-code offsets)
   but not on the workbench (no `ITextEditor`, `IWorkbenchPage`, the plug-in's preference store).
   A preference page's body belongs here too, on an in-memory `PreferenceStore` (`NeovimPageTest`;
   `prefs/package-info`, "Two classes per page"). These tests create
   their own `Display` and `Shell` (`new Shell(Display.getDefault())`), so they run as plain JUnit,
   without starting Eclipse; they still need a display (`xvfb-run` on a headless machine). Example:
   `BlockOverlayTest` paints the overlay into an image and checks the pixels. A class that also
   needs Neovim or the editor can still go here once those are behind a small interface:
   `LineInputMethodTest` drives the real input-method filters with synthetic `ImeComposition`
   events and a fake for Neovim's line (a paste callback). List the class in
   the compiler includes of `tests/swt/pom.xml`.
4. The UI tests only for what really needs the workbench: editors and their commands, the
   Preferences dialog Eclipse opens (`OpenPreferencesHandlerTest`), menus, key bindings, and the
   end-to-end tests with Neovim.

The compiler keeps 1 to 3 honest: each module has only the jars its tier may use (none, the text
model, SWT and JFace), so a class that starts using more no longer compiles there.

### Continuous integration

GitHub Actions ([.github/workflows](.github/workflows)) runs the same commands:

- **Build** runs on every push and pull request to `main`, and on demand on any branch (*Actions*
  tab › *Build* › *Run workflow*; at a release, the run on `main` is the test run, see
  "Releasing"). It runs `./mvnw verify -Pui` (the UI tests under `xvfb-run`) and the integration
  tests against the pinned Neovim on Linux, and attaches the installable ZIP to the run:
  `neovim4eclipse-<version>.zip`, ready for *Install New Software › Add › Archive* without
  unpacking. Windows and macOS (the `windows` and `macos`
  jobs) run only when a *Run workflow* ticks them: their runners cost 2x and 10x Linux's minutes
  and can wait long for a machine, and `LikeCi --download --clipboard` runs on all three systems before a
  release.
  Ticking *platforms-only* as well runs just those, for a commit whose Linux jobs already ran
  (with neither system ticked, the run fails at once):

  ```bash
  gh workflow run build.yml --ref main -f windows=true -f macos=true -f platforms-only=true
  ```
- **Release** runs when a tag such as `v0.1.0` is pushed, and stops at once unless the tagged
  commit is on `main`. It runs the Build workflow itself (a reusable workflow, so with the same
  Neovim and all the same tests) for that version (the tag's `0.1.0` replaces the committed
  `0.1.0-SNAPSHOT`), and only when that passes publishes a GitHub Release with
  `neovim4eclipse-0.1.0.zip` attached and rebuilds the update site.

#### When CI fails

A test job that fails keeps what it left behind as an artifact of the run, so that a failure that
happens only now and then can be looked at afterwards: `failure-linux-ui-attempt-1`,
`failure-linux-integration-attempt-1`, `failure-Windows-attempt-1`, `failure-macOS-attempt-1` (a
rerun of the failed job keeps its own, `-attempt-2`). Each holds:

- the test reports (`target/surefire-reports/` of every test module);
- the test Eclipse's own log (`tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/target/work/data/.metadata/.log`),
  where Eclipse puts an error it caught itself, such as one in a menu's `visibleWhen`, which no
  test output shows;
- the UI tests' timeout reports (`target/failure-evidence/`): when a wait runs out
  (`UiTestSupport.waitUntil`), `editor/FailureEvidence` writes a picture of each of the test
  Eclipse's windows as the screen showed them, and a text with every window and which one had the
  focus, every thread's whole stack and the end of Eclipse's log. The failure message names the
  files. A run on your own machine writes them too, under the same `target/` folder; a window of
  another program lying over the test Eclipse's is in its picture, so look before sharing one.

The artifacts are kept 14 days. The repository is public, so anyone signed in to GitHub can
download them meanwhile, as anyone can read the job's log; they hold what the runner's test
Eclipse showed, nothing of yours. Download one, or delete it early (the run's page has a trash
icon beside each artifact, too):

```bash
gh run download <run-id> -n failure-linux-ui-attempt-1
gh api repos/Jm6CnDDXBwFTakS/neovim4eclipse/actions/runs/<run-id>/artifacts --jq '.artifacts[] | "\(.id) \(.name)"'
gh api -X DELETE repos/Jm6CnDDXBwFTakS/neovim4eclipse/actions/artifacts/<artifact-id>
```

### Your Neovim config and the UI tests

Every test runs in folders of its own under its module's `target/`, so it reads nothing of yours
(your `init.lua` or `init.vim`, its plug-ins, your saved registers and marks, your dedicated Neovim)
and writes nothing outside `target/`. A personal setting or a file on your machine then cannot make
a test pass there and fail on another machine, a CI runner above all, which has none of them. The
UI test Eclipse (`tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/pom.xml`) and every module
surefire runs (the root `pom.xml`) get these variables, and Neovim inherits them:

- `NVIM_APPNAME=neovim4eclipse-plugin/tests`: Neovim looks for its config under that name instead
  of `nvim`, where there is nothing. A name may contain a slash: it is a relative path. (The unit
  and integration tests also start Neovim with `--clean`; the UI tests start it as the plug-in does
  for real use, with no flags.)
- `XDG_CONFIG_HOME`, `XDG_STATE_HOME`, `XDG_CACHE_HOME`: under `target/neovim-home/`, so Neovim's
  swap files, logs and shada stay there. The whole test Eclipse sees them, not only Neovim: on Linux,
  GTK and font caches land there too, which only costs a little start-up time.
- `XDG_DATA_HOME`, also under `target/neovim-home/`: the plug-in's own folder follows Neovim's data
  home (`util/PluginFolders`, on every system), so the tests see a plug-in folder with no dedicated
  Neovim, as a CI runner does, and the plug-in's clean-up at each Neovim start touches nothing of
  yours. A test about the dedicated Neovim puts one there itself (`prefs/DedicatedNeovim`, a copy of
  the `-Dnvim.path` release) and checks both cases, installed and missing.
- `LC_MESSAGES=C`: Neovim's messages in English, which tests compare, whatever your language.

So the test runs that start Neovim need `-Dnvim.path=/path/to/bin/nvim` (the program of a Neovim
release folder; `LikeCi` passes the pinned release): an enforcer rule stops `-Pui`, `-Pintegration`,
`-PbeforePush` and the other such profiles without it, and a path with no Neovim fails the tests rather
than skipping them. `TestIsolationTest` and `TestIsolationUiTest` fail if the isolation is lost;
`NeovimHomeEndToEndTest` checks it from inside Neovim. A test about how the plug-in behaves with a
given setting sets it in the test itself (for example `session.commandAsync("set shortmess-=F")`),
so it runs the same everywhere. To try the plug-in with your own config, run it from Eclipse (see
"Run it from Eclipse").

The picker tests that need a program are the one exception on purpose: fzf and ripgrep are not
pinned, so the fzf-lua tests run the `fzf` on your `PATH`, and the Telescope `live_grep` and
snacks.nvim `files` tests the `rg` there, each skipped without one (docs/UPGRADING.md, "The
plug-ins the tests run"). The variables those programs read their options from are taken out of
their Neovim.

Earlier builds left a test data folder in your real one: `~/.local/share/neovim4eclipse-plugin/tests`
(on Windows `%LOCALAPPDATA%\neovim4eclipse-plugin\tests-data`), and before that
`neovim4eclipse-tests` next to `nvim`; such folders are safe to delete.

### Test helpers and fakes

No mocking framework is used; tests use real JFace objects and small hand-written fakes:

- `VimText` (`tests/text`): a real `Document` from marked text. `VimText.parse("al|pha")` puts the caret
  before `pha`, `«beta»` selects `beta`, and `VimText.SAMPLE` holds tabs, multi-byte characters and
  an empty line.
- `FakeCaret` (`tests/text`): an in-memory caret and selection with `assertCaretPosition(line, col)` and
  `assertSelectionRange(start, length)`.
- `UiTestSupport` (UI tests): `waitUntil(what, timeout, condition)` runs the event loop until a
  condition holds, and `settle(session, timeout)` waits until the session has handled everything
  queued so far and the UI thread has applied the result. Use these, not fixed sleeps: a sleep is
  either too short on a slow CI machine or wasted time on a fast one. `requireKeyboardFocus(control,
  timeout)` activates the control's window, gives the control the focus and waits until SWT reports
  it, or fails with "lost keyboard focus" and where the focus is (`focusReport`). Call it before a
  step whose result depends on focus (the Vim key context, the `:` box). Why it is needed: SWT
  counts focus only inside the active window, and `xvfb-run` has no window manager, so when a
  dialog or shell that a test opened closes, no window is active any more and `setFocus()` alone
  does nothing visible. On a desktop, typing in another window while the UI tests run does the same.
  `KeyboardFocus` (`tests/swt`) is the same helper for the SWT tests: `NeovimWindowPanelTest` uses
  it so that a `q:` panel closed by focus loss fails with "lost keyboard focus", not "Widget is disposed".
  To check where code under test left the focus, ask `KeyboardFocus.afterActivation(shell, timeout)`
  instead of `isFocusControl()`: on a desktop the window manager can take the activation from the
  test's window mid-test (the focus is then nowhere), and the window, activated again, gives the
  focus back to the control that had it. When the code under test moves the focus on as soon as a
  control gets it, give it with
  `KeyboardFocus.give(control, done, what, timeout)` and wait for its focus event in `done`: the
  control may never be seen holding the focus, so `require` would time out.
- `EndToEndTestBase` (UI tests): the setup of the end-to-end tests (`test.txt` open and attached,
  Neovim in normal mode) and their helpers: `expectText`, `openFile`, `waitForAttach`, `runCommand`
  (an Eclipse command by ID, for what a key binding would run), `runInBox` (a `:` command typed
  into the box; it fails with "lost keyboard focus" if the box closed before Enter), `statusLineTexts` (the window's status line, where Eclipse-side errors appear).
  `SessionProbe` runs Lua in Neovim, for what the editor cannot show (the buffer list).
  Every test it runs is also a text check: a push that repairs a difference between Eclipse's
  document and Neovim's buffer (`sync/TextRepairs`) fails the test, and right after the test's own
  code every open document is compared with its buffer (`TextCheck`), in normal mode: a test left
  in insert mode gets an `Esc` first. Why: the push at `Esc` used to repair a drift silently, so a
  bug that made the two copies differ passed every test that did not look at the line it hit. A
  test whose texts may rightly differ when it ends (Neovim mode switched off, say) says so with
  `@TextMayDiffer("why")`; a repair still fails it.
- `LiveObjects` (UI tests): how many objects of each of the plug-in's classes are in use, from Java's own class
  histogram. `LeftoverObjectsEndToEndTest` does a thing once, counts, does it several times more and counts again:
  a class whose number rose with it keeps its objects. If it fails, look for a listener nobody removes, in the
  smallest class it names; a class that may grow for a good reason goes on its list, with the reason.
- `TestWait` (`tests/io...tests/shared`, used by every test module): how long a test waits for something it
  expects, 15 s unless `-Dtest.wait.seconds=N` says otherwise. Every wait uses it (`TestWait.millis()`,
  or `EndToEndTestBase.TIMEOUT_MS` in the UI tests), never a number of its own; see
  [Tests on a loaded machine](#tests-on-a-loaded-machine). Its waits: `until` (a condition),
  `await` (a latch), `join` (a thread), `get` (a future), `ran` (a process and its output), and
  `hold`, the one without a limit, for work that keeps a thread busy on purpose. `EventLoop.until`
  (`tests/io...tests/shared-swt`, for `tests/swt` and the UI tests) runs the event loop until a
  condition holds, with the same limit.
- `ExpectedLog` (`tests/io...tests/shared`, used by every test module): for a test that makes the
  code fail on purpose. `try (ExpectedLog log = ExpectedLog.of(DocumentPush.class)) { ... }` keeps
  that class's log records off the console while the block runs, and
  `log.assertLogged(Level.SEVERE, "Could not switch")` checks the failure was reported. Without it
  such a test prints a warning and a stack trace into every build's output, where a real problem
  then goes unnoticed. Everything else still logs to the console.
- Fakes of the session's ports (`KeyRouter.Neovim`, `BufferPort`, `CursorPort`, `CommandRunner.Neovim`, `StateSync.Neovim`, `KeyInput.Neovim`) and `UiExecutor`
  (`IMMEDIATE`, or one that holds work back) are defined next to the tests that use them.

### Tests on a loaded machine

A test that waits for Neovim, a thread or the event loop must pass on a busy machine too: a CI
runner has two cores and shares them, and there an answer that usually takes 50 ms can take seconds.
Most tests that failed only under load failed in one of these ways, all fixed in the test, not by
waiting longer:

- **Checking before Neovim finished.** `nvim_input` only queues keys, so a check right after it can
  run before Neovim read them. Wait for the result (`waitUntil`, `expectText`), or for a value that
  only the last queued command sets (the `:redir` test waits for `g:mine`, set by `:redir END`).
- **Waiting for a state the test passes through.** The triple-click test waited for "beta selected",
  which the second click already does (charwise); it now waits for linewise visual mode, which only
  the third click gives.
- **Reading output that arrives in pieces.** Shell output reaches the popup a part at a time; the
  test waits for the whole of it (several lines), not for the first part.
- **Neovim settings that count real time.** `'mousetime'` (500 ms) decides whether two clicks are a
  double click; on a loaded machine two clicks sent at once can arrive further apart. The mouse
  tests set it to 10 s for themselves. `'timeoutlen'` (1 s) is how long Neovim waits for the rest
  of a mapping before it runs its own keys: a test that types `Z`, lets Neovim finish, then types
  `Z` again can be slower than that, and Neovim's own `ZZ` then quits the Neovim every later test
  uses. The end-to-end tests set it to twice the `TestWait` limit before each test
  (`EndToEndTestBase`), so no test can come to depend on it running out.
- **A clock in the code under test.** When the code itself measures time (Get Neovim gives up a
  download after 60 s without a byte), let it take the clock as a parameter and give the test a
  fake one that moves only when the test says. `NeovimDownloadTest` moves its clock a full stall
  ahead once the server's first bytes are in, so "after 3 of 10 bytes" holds however slow the
  connection is; with a real 300 ms stall it once failed "after 0 of 10 bytes" on Windows. The same
  idea, in its simplest form: pass the time as a value (`NeovimInstaller.deleteReplaced(..., now)`).

**Checking that something did not happen** needs care too: "sleep 200 ms, then check nothing
arrived" passes on a loaded machine even when the bug is there, because the stray event comes later.
The integration tests use `NeovimBarrier.pass(session)` instead: it first waits for the session's
input thread to send what the `*Async` calls before it queued, then makes one request that Neovim
answers only after the keys and calls before it, with every notification they caused sent and
handled before the answer (see that class for why the order holds). After it, what has not arrived
will not. The first step matters: an `*Async` call only queues its work, and a request the test
sends itself would otherwise overtake it.

**Tests that cannot help depending on the machine** are tagged `timeoutReliant`: a test that measures
time (`pendingCommandsDoNotStallTheInputThread` compares how long keys take) fails on a busy machine
with nothing wrong. The name says why: such a test relies on a time limit of its own (here, at
most 4 s more than plain keys), which the machine's speed decides, not only on the `TestWait` limit
every test has for an outcome that never comes. `-Pui` and `-Pintegration`, and so CI, leave them out; `-PtimeoutReliant` runs
only them, in `tests/unit` (with a real Neovim, so pass `-Dnvim.path` as for `-Pintegration`) and in
the UI tests (none tagged yet). Tag a test only when no rewrite helps: first look for the cause in
the list above, move the decision into a class with a unit test, or check a state instead of a
duration. Each tagged test says in its comment what checks the same thing without a clock. Run them
before a release (see [Releasing](#releasing)), on a quiet machine.

If they should ever run in CI, the plan is a checkbox on the *Build* workflow's manual run (an
`inputs:` entry under `workflow_dispatch` that adds `-PtimeoutReliant` steps), not every push, so a
busy runner cannot block a merge. It is not set up.

<a id="what-runs-at-the-same-time"></a>
**What runs at the same time.** Two things do, to keep the full run short; everything else runs one
after another, so a test needs no thought for what runs beside it:

- **The Lua specs, in every run.** `LuaScriptsInNeovimTest` starts one Neovim per test, over a
  thousand, and runs as many at once as half the processors. A spec must therefore keep its files in
  its own Neovim's temporary folder (`vim.fn.tempname()`), as they all do. No other test class runs
  meanwhile.
- **The unit module beside the others, in `LikeCi` without `--ci-only`,** with four processors or
  more. LikeCi starts two Maven runs: every module but `tests/unit`, and `tests/unit` alone, whose output goes to
  `.tool-cache/like-ci/beside-1.log` and is printed once both have ended. The `timeoutReliant` tests
  run after them, with nothing beside, and then the input method tests, alone too. That works because the unit module opens no window and uses no
  clipboard; a test that needs either belongs in `tests/swt` or the UI tests. With fewer processors,
  or pinned to fewer as below, LikeCi runs `./mvnw verify -PbeforePush`, one module after another.

CI, `LikeCi --ci-only` and a Maven command of your own run the modules one after another.

Every wait has the same limit, `TestWait` (15 s). A passing test returns as soon as its condition
holds, so the limit only matters when something is broken. To give a slow machine more time, or a
fast one less so that a hang fails sooner, pass `-Dtest.wait.seconds=N` to any test command above.

The same limit holds everywhere a test waits, so that no wait gives up before the others:

- **The Lua specs.** `t.wait_for` waits as long as `TestWait` (`LuaScriptsInNeovimTest` passes the
  limit to the harness in `$TEST_WAIT_MS`), not a limit of its own; it had 5 s, a third of the rest.
- **Guards against a hang.** A read that could block forever is bounded by `TestWait` too
  (`RpcChannelTest.receive`), not by a shorter `@Timeout` of the class: with 10 s around waits of
  15 s, the guard ran out first. And no wait in a Java test may last for ever: a test that waited
  with no limit (`process.waitFor()`, `thread.join()`, `latch.await()`, a `Display.sleep()` that
  nothing wakes) did not fail when what it waited for never came, it hung the run, on CI until the
  job's own limit, with no word of which test. The waits with a limit are few and shared:
  `TestWait.until`, `await`, `join`, `get` and `ran` (a process, its output read meanwhile), and
  `EventLoop.until` on the UI thread (`tests/io...tests/shared-swt`), beside the UI tests'
  `waitUntil` and `settle`. Better still, a test waits for a state the code reports and sleeps for
  none: the tests that hold the workspace as a build does end the hold once the plug-in waits for it,
  read from the threads (`UiTestSupport.releaseOnceWaitedFor`), not after a time. `BoundedWaitsTest`
  (`tests/unit`) refuses the rest in every test source: a blocking call with no limit, and a sleep
  outside those shared waits. It judges a call by the type it is made on, as javac works it out
  (`WaitFinder`): `pool.submit(work).get()` is refused, `map.get(key)` is not. `tests/unit` does not
  have Eclipse's types, so for those the name decides (`job.join()`, `display.sleep()`). The few
  waits that must have no limit or must sleep say why on their line, after `// waits:`. Example:
  `TestWait.hold`, the work that keeps Neovim's input thread busy until the test lets it go, since a
  limit would let Neovim go on in the middle of a slow run.
- **No fixed waits.** A UI test does not run the event loop for 100 ms and then check: that fails
  when the step takes longer. Where the step is done before it returns (a host command or Undo on
  the UI thread), the wait only hides that: a later change that makes the step queue its work goes
  unnoticed until a slow machine fails it. The test waits for the outcome (`waitUntil`), for
  Neovim (`settle`), or for the UI thread to run what is queued (`UiTestSupport.runUntilIdle`), or,
  for a step done at once, checks right after it. The one fixed wait, `UiTestSupport.spin`, is for
  the Marketplace pictures, where a paint must reach the screen and nothing reports that it has.

The plug-in's own limits stay as they are in tests: a state reply within 750 ms, an RPC answer
within 5 s, Neovim started within 10 s. They are what a user on a slow machine meets too, and
scaling them for tests would add a setting only tests use. A test that fails on one of them says
that the limit may be too short for users as well; look at the limit, not at the test.

To reproduce CI's conditions, run the tests on fewer cores rather than next to a CPU hog: the run
then behaves the same way each time, and the JVM, the test Eclipse and Neovim all see the small
machine (on Linux the JVM sizes its thread pools and garbage collector by the cores it may use; on
Windows it must be told, see below). Child processes inherit the restriction:

**Linux.** `taskset -c` takes the list of cores the command may use (`0` is core 0 alone, `0,1`
the first two). Put it in front of any build command; with `xvfb-run`, in front of that:

```bash
taskset -c 0 xvfb-run -a ./mvnw verify -Pui -Dnvim.path=/path/to/nvim                       # one core
taskset -c 0,1 ./mvnw test -f tests/unit/pom.xml -Pintegration -Dnvim.path=/path/to/nvim   # two cores
taskset -c 0,1 xvfb-run -a ./mvnw verify -PbeforePush -Dnvim.path=/path/to/nvim               # LikeCi's groups, two cores
taskset -c 0,1 ./mvnw verify -PtimeoutReliant -Dnvim.path=/path/to/nvim                    # the clock tests
```

**Windows.** `start /affinity` takes a hexadecimal bit mask of cores: `1` is core 0 alone, `3`
cores 0 and 1 (binary 11). `/wait` waits for the build to end, `/b` keeps it in the same console,
and the empty `""` is the window title `start` expects first.

Unlike on Linux, a JVM on Windows does not count the cores in its mask, so also tell every JVM how
many there are with `JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=N` (N: the number of cores in the
mask). Without it, a JVM pinned to one core of a ten-core machine still sizes itself for ten: nine
garbage-collector threads, which then take turns on that one core with Eclipse's UI thread. In
`-PbeforePush` runs pinned to one core on such a machine, a busy collector thread (`G1 Refine#0`) held the
UI thread up long enough for 15 s test waits to run out; with the setting, the same run took half
the time (5½ minutes instead of 10) and passed. From `cmd`:

```bat
set JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=2
start "" /affinity 3 /wait /b mvnw.cmd verify -Pui -Dnvim.path=C:\path\to\nvim
set JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=1
start "" /affinity 1 /wait /b mvnw.cmd test -f tests\unit\pom.xml -Pintegration -Dnvim.path=C:\path\to\nvim
```

From PowerShell, pin the shell itself, with the same mask, and set the variable, then build: the
shell's `ProcessorAffinity` and environment are passed on to every program it starts. (`start` is
not available here: in PowerShell it names `Start-Process`, and passing a `start` line through
`cmd /c` can fail without a sign, ending with status 0 although no build ran.) Quote every `-D`
argument whose name has a dot, or PowerShell splits it at the dot:

```powershell
(Get-Process -Id $PID).ProcessorAffinity = 3; $env:JAVA_TOOL_OPTIONS = '-XX:ActiveProcessorCount=2'
.\mvnw.cmd verify -PbeforePush "-Dnvim.path=C:\path\to\nvim"
```

The pin and the variable last as long as that PowerShell window; open a new window to use every core
again.

LikeCi and the other tools run only from Git Bash ("Developer tools: where they run"). There, pin
the shell itself the same way, through PowerShell, which sets the affinity of Git Bash's own
process (`/proc/$$/winpid` is its Windows process ID); every program the shell starts after that
inherits the pin. `start /affinity` from Git Bash would not do: it makes cmd LikeCi's parent, and
the tools refuse cmd.

```sh
powershell -Command "(Get-Process -Id $(cat /proc/$$/winpid)).ProcessorAffinity = 1"
JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=1 java releng/tools/ci/LikeCi.java
```

To check that the mask took effect, open Task Manager, *Details*, right-click a `java.exe` or
`nvim.exe` process and choose *Set affinity*: only the chosen cores are ticked. To check the JVM's
count, run `jcmd <pid> VM.flags -all | findstr ActiveProcessorCount` on a running `java.exe`: it
shows the number you set, where `-1` means the JVM counted the cores itself.

**macOS** cannot pin a process to cores. The nearest substitute makes every JVM size itself as if the
machine had two cores (thread pools, garbage collector), though they still run on all of them, and
so do Neovim and the test Eclipse's native code. It shows sizing problems, not slowness:

```bash
JAVA_TOOL_OPTIONS=-XX:ActiveProcessorCount=2 ./mvnw verify -Pui -Dnvim.path=/path/to/nvim
```

`JAVA_TOOL_OPTIONS` reaches the forked test JVMs too, where `MAVEN_OPTS` would not; each JVM prints
"Picked up JAVA_TOOL_OPTIONS" as it starts. For a slow machine, use a Linux or Windows one, or a
virtual machine with two cores.

### The clipboard in tests

The clipboard belongs to the whole computer, and to a virtual machine's host too where they share it
(Parallels, VMware, VirtualBox and UTM offer that). A test that used it would fail when someone copies
something meanwhile, and nearly every UI test would replace what you had copied, since each yank and
`dd` in Neovim is copied. So the tests do not use it:

- The plug-in reaches the clipboard only through `core/SystemClipboard`. Around every test in
  `tests/swt` and every UI test, `testing/ClipboardForEachTest` puts an empty clipboard in memory there.
  JUnit applies it by itself; a new test class needs nothing. A test reads or fills the clipboard with
  the same calls: `SystemClipboard.INSTANCE.copy(Selection.CLIPBOARD, "text")`.
- A few tests are about the real one: `ClipboardBridgeTest`, and
  `EditorEndToEndTest.eclipsesPasteKeyWorksWhileEclipseTypes`, since Eclipse's own Paste reads no other.
  They are tagged `@Tag(ClipboardForEachTest.SYSTEM_CLIPBOARD)` and left out by default.

The tagged tests run:

- on GitHub's runners (`CI=true`), and in `LikeCi` on Linux: `xvfb-run`'s screen has its own clipboard;
- on macOS and Windows with `LikeCi --clipboard`, which a release runs on each system. Use it too after
  a change to `ClipboardBridge`. By hand: `-PsystemClipboard` beside `-Pui` or `-PbeforePush`.

While they run, copy nothing, and do not run them at once on two systems that share a clipboard.
Runs without them can go at the same time: a release starts Windows' one-core run beside the Mac's full
one ([docs/MANUAL_CHECKS.md](docs/MANUAL_CHECKS.md), card `rl-tests-windows-1core`).
`ClipboardLookupTest` fails if any other source uses SWT's clipboard. It cannot see a test that runs
Eclipse's own Copy, Cut or Paste in an editor: tag such a test.

### Real keys and clicks on macOS

A few UI tests send keys and clicks through the operating system, as a keyboard and a mouse do,
instead of handing synthetic events to a widget (`RealInput`): `RealMouseEndToEndTest`, the real
click in `PickersEndToEndTest` and the real Ctrl+W in `NeovimPagesEndToEndTest`. macOS takes such
input only from an app it has granted the Accessibility permission, and the Java the tests run in
counts as the app that started them. To run these tests, open *System Settings → Privacy & Security
→ Accessibility* (*Device Control and Data Access* on newer macOS; not the top-level *Accessibility*
settings), turn on the app you start the tests from (Terminal, iTerm2, your IDE), and restart that
app if the tests still skip. The permission lets that app control the whole Mac: turn it off again
when the run is done. Without it macOS drops the input without an error: the first of these tests
sends one Shift that does nothing, waits for it as long as any test wait (`-Dtest.wait.seconds`, 15
by default), and when it never comes these tests are skipped with the reason "Accessibility not
granted to the app running the tests". Linux and Windows need no permission (a Wayland session takes
no clicks from a program, and the click tests skip there).

While they run, the real pointer moves and real keys are pressed, in whichever window is in front:
leave the Mac alone until the run ends. Each test first checks that the test Eclipse's window is
the active one, and fails without sending anything otherwise. For a release, card
`rl-real-input-macos` in [docs/MANUAL_CHECKS.md](docs/MANUAL_CHECKS.md) runs them with the
permission, when the files they cover changed.

### Code coverage

Every test run also measures coverage with [JaCoCo](https://www.jacoco.org/jacoco/): a Java agent
records which lines and branches the tests execute, and a report shows them per package, class and
source line (green: run, yellow: a branch only partly taken, red: never run). Open the report in a
browser:

| Tests | Report |
|-------|--------|
| Unit tests (`./mvnw verify` or `./mvnw test -f tests/unit/pom.xml`) | `tests/unit/target/site/jacoco/index.html` |
| Unit tests against real Neovim (`-Pintegration`) | `tests/unit/target/site/jacoco-integration/index.html` |
| Text-model tests (`./mvnw verify` or `./mvnw test -f tests/text/pom.xml`) | `tests/text/target/site/jacoco/index.html` |
| SWT tests (`./mvnw verify` or `./mvnw test -f tests/swt/pom.xml`) | `tests/swt/target/site/jacoco/index.html` |
| UI tests (`./mvnw verify -Pui`) | `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/target/site/jacoco/index.html` |
| Every unit-module group but the download at once (`-PbeforePush`) | `tests/unit/target/site/jacoco-beforePush/index.html` (the UI tests' report is the usual one) |
| The download test (`-Pnetwork`) | `tests/unit/target/site/jacoco-network/index.html` |

**Why one report per kind of test, not one merged report.** Each report is made by the module whose tests
it is about, right after they ran, so it is there after a run of that module alone. It also says which
*kind* of test covers a class, which is what you want to know when a test could move to a cheaper module.
To see the combined picture for one class, open it in both reports. Nothing merges them, though it could be
done: JaCoCo matches what it recorded to class files by a checksum of their bytecode, and the unit
tests' own copy of `core/` and `util/` has the same bytecode as the plug-in, since one compiler makes both.

**How to read it.** Coverage says which code *no* test runs; it does not say the tests check the
right thing (a line can run without any assertion looking at its result). Use it to find untested
logic and to check that moving a test from one module to another did not lose anything. There is no
minimum percentage: a threshold rewards tests written for the number.

Baseline on 2026-10-18 (lines covered; before the text-model tests moved from the UI tests to
`tests/text`, whose report is `tests/text/target/site/jacoco/index.html` and covers `sync` and the
`editor` classes it compiles). After that move no line covered before lost its coverage: the
end-to-end tests still run the rest.

| Package | Unit tests | UI tests |
|---------|-----------|----------|
| `util` | 98% (808/823) | 67% |
| `core` | 59% (539/919; the rest needs Neovim) | 78% (with real Neovim) |
| `sync` | not compiled | 87% (131/151) |
| `editor` | not compiled | 68% (1013/1498) |
| `prefs` | not compiled | 74% |
| All | 77% of 1742 lines | 71% of 3660 lines |

The integration profile alone covers 49% of `core` and `util`.

Avoid `clean` while a runtime Eclipse launched from the IDE is running: it deletes the plug-in's
`lib/*.jar`, which that Eclipse is using.

The installable archive is `releng/io.github.jm6cnddxbwftaks.neovim4eclipse.updatesite/target/neovim4eclipse-<version>.zip`.

## Run it from Eclipse

See [docs/HOWTO_ECLIPSE.md](docs/HOWTO_ECLIPSE.md). In short: *File > Import > Existing Maven Projects*,
then open `plugins/.../META-INF/MANIFEST.MF` and click *Launch an Eclipse application*.

## Project layout

| Path | Contents |
|------|----------|
| `plugins/io.github.jm6cnddxbwftaks.neovim4eclipse` | the plug-in; its packages under `src/io/github/jm6cnddxbwftaks/neovim4eclipse/` follow |
| `.../util/` | pure Java, no Eclipse: key mapping, mode strings, text and column conversion, the decisions the Eclipse classes call |
| `.../core/` | `NeovimSession` (the Neovim process, RPC and events) and the Lua it sends (`LuaScripts`, and the files in `core/lua/`); no Eclipse imports |
| `.../core/rpc/` | the plug-in's own msgpack-rpc client: connection, encoding, the typed Neovim API |
| `.../sync/` | `BufferSynchronizer`: an Eclipse document and its Neovim buffer, kept equal; the text model only |
| `.../editor/` | attaching to editors, key interception, the caret, status bar and command line, `:w` and `:q` |
| `.../prefs/` | the preference pages (Neovim, Status Bar, Ctrl Keys) and their defaults |
| `.../dialogs/` | the layout the longer dialogs share (the welcome, Restart Neovim, Get Neovim) and the copy field; SWT and JFace, no workbench |
| `plugins/.../lib/` | the msgpack-core jar, copied by the build (its version is in the root `pom.xml`) |
| `tests/unit` | JUnit tests of `util` and `core`, without Eclipse |
| `tests/text` | JUnit tests of code that uses Eclipse's text model but no widgets (`sync`, parts of `editor`), without a workbench |
| `tests/swt` | JUnit tests of `editor` classes that use SWT widgets but not the workbench; need a display |
| `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests` | workbench tests (a fragment of the plug-in) |
| `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared` | test helpers every test module uses (`TestWait`, `ExpectedLog`): the fragment's second source folder, a test source of the other modules. Inside the fragment because PDE takes no source folder outside a project |
| `features/...feature` | the installable feature |
| `releng/...updatesite` | the p2 update site and its ZIP |
| `releng/eclipse-formatter.xml` | the Java formatter profile |
| `releng/eclipse-compiler.prefs` | the compiler warnings that fail the build: all that Eclipse gives with its settings as they come |
| `releng/release-notes.sh` | prints a version's `CHANGELOG.md` section, the release notes |
| `releng/tools/` | developer tools run with `java`: `release/Release.java` (a release, step by step), `neovim/NeovimUpgrade.java` (a move to a new Neovim release), `maven/MavenUpgrade.java` (a move to a new Maven or Maven wrapper), `javarelease/JavaUpgrade.java` (a raise of the Java release the plug-in needs), `dependencies/Dependencies.java` (a move of the libraries, Maven plug-ins and GitHub Actions to their newest releases), `eclipse/EclipseUpgrade.java` (a move of the oldest supported or the newest tested Eclipse; its `smoke` installs this checkout into both), `runner/UbuntuUpgrade.java` (a move of the Ubuntu release CI's Linux jobs run on), `ci/LikeCi.java` (the tests as CI runs them), `checks/ManualChecks.java` (the manual checks), `checks/InstallCheck.java` (a release installed from the update site), `marketplace/Marketplace.java` (the Marketplace listing's page, pictures and logo PNGs); `common/` holds what they share. All but LikeCi need a JDK of release 22 or newer |
| `releng/marketplace/` | the Eclipse Marketplace listing's fields and description, facts filled in by `tools/marketplace/Marketplace.java` |
| `releng/update-site.sh` | builds the permanent update site (a composite p2 repository) from the release ZIPs |
| `releng/smoke-install.sh` | installs the plug-in from an update site into an Eclipse with p2's director, and checks the version (CI's smoke job; `EclipseUpgrade.java smoke` does the same in Java, on every platform) |
| `releng/input-method-session.sh` | runs a command on Linux with a screen, a window manager and a Japanese input method of its own, for the tests tagged `inputMethod` |
| `docs/` | learning guide, architecture, keys, packaging, platform notes, upgrading versions |
| `docs/design/` | design notes: how each larger part works and why ([index](docs/design/README.md)) |
| `.tool-cache/` | not in Git: what the developer tools write, one folder per tool (see below) |

The project has two names. People see **Neovim for Eclipse** (feature, bundle name, preference
page, release titles); everything a machine reads uses **neovim4eclipse**: the repository, the
Maven artifactIds, the ZIP (`neovim4eclipse-0.1.0.zip`), the bundle IDs and Java packages
(`io.github.jm6cnddxbwftaks.neovim4eclipse`), `-Dneovim4eclipse.logLevel` and the guard variable
`vim.g.neovim4eclipse`. Why these two:

- The Eclipse Foundation's trademark guidelines do not allow "Eclipse" inside a third-party product
  name; "*product* for Eclipse" is the accepted form (it matters for an Eclipse Marketplace listing).
- Java packages and OSGi bundle IDs cannot contain a hyphen, so the machine name is one word, and
  the "4" keeps it readable. Using the same word everywhere means there is only one to remember.

A bundle ID is part of what users install: p2 sees a renamed bundle as a different plug-in (no
update, only uninstall and reinstall), and saved preferences live under it. Do not rename it after a
release.

### Developer tools: where they run

The plug-in supports Linux, macOS and Windows, and every tool under `releng/tools` (LikeCi among
them) is supported on **Linux, macOS, and Windows in Git Bash** (Git for Windows' shell). Started
from cmd or PowerShell, a tool stops at once and says so:

```text
Release: runs on Linux, macOS and in Git Bash on Windows, not from cmd or PowerShell. Run it from Git Bash.
```

Why: a tool prints commands for you to paste back (its `--yes` line to run it again, the step it
is about to run), quoted for a POSIX shell (`common/Shell.display`). cmd keeps a single quote as
part of the word, and PowerShell runs `$(...)` even inside double quotes, so a line that is right
in bash can split a path or run something else there. On Windows a tool runs only when both signs
say Git Bash: `MSYSTEM` is set (Git Bash sets it), and the program that started it is `bash.exe`,
`sh.exe` or `java.exe` (a tool another tool starts); anything else is refused, a cmd or PowerShell
opened from Git Bash, which inherits `MSYSTEM`, included. Refusing those two shells is one check,
`Shell.requireSupportedShell`, which every program's `main` calls first (the single-file programs
LikeCi, Proxy, ArchiveCheck and the prompt's ToolShell, which cannot import it, hold a copy); `ShellDisplayTest` checks
each. Quoting for cmd and PowerShell would be a rule for every word of every printed line. Maven
itself (`mvnw.cmd`) runs from any shell; the commands in "Tests on a loaded machine" are Maven's.

### The Neovim for Eclipse Prompt

One command opens your own shell set up for the tools, so nothing has to be set by hand first:

```sh
releng/tools/shell/n4e-shell         # zsh: macOS and Linux
releng/tools/shell/n4e-shell.bash    # bash: Linux, and Git Bash on Windows
```

It finds a JDK of release 22 or newer (the tools need one; `shell/ToolShell.java`) and puts it
first on `PATH`, starts in the checkout, marks your prompt with a cyan `(neovim4eclipse)`, and adds
commands that run a tool from the checkout's root wherever you are:

| Command | Runs |
| --- | --- |
| `n4e-mc due` | `java releng/tools/checks/ManualChecks.java due` |
| `n4e-likeci --clean` | `java releng/tools/ci/LikeCi.java --clean` |
| `n4e-release` | `java releng/tools/release/Release.java` |
| `n4e-installcheck` | `java releng/tools/checks/InstallCheck.java` |
| `n4e-plugins fetch` | `java releng/tools/plugins/TestPlugins.java fetch` |
| `n4e-mvn verify -Pui` | `./mvnw -Dnvim.path=<pinned Neovim> verify -Pui` |
| `n4e-env` | what the prompt runs with |

`n4e-shell -c 'n4e-mc due'` runs one command in that setting and returns, without reading your
startup files (bash still reads a `BASH_ENV` you set). The prompt itself runs yours first (zsh's from your `ZDOTDIR`, in zsh's usual order;
bash's `~/.bashrc`), so your aliases, prompt theme and history are as always. It is no login shell:
`.zprofile`, `.zlogin` and `~/.bash_profile` are not read, which matters only if you start it from
something other than a terminal (whose login shell has read them already). In zsh the prompt's
part runs from a `precmd` hook it adds before your `.zshrc`: a `.zshrc` that sets
`precmd_functions` outright, rather than adding to it, or a system `zshenv` that sets `ZDOTDIR`
itself, leaves it out (no mark, no `n4e-` commands). Nothing is overridden: a `JAVA_HOME` you set is kept (with a warning if it is older
than 22), `ECLIPSE` and `N4E_NVIM` too. The prompt sets neither: the tools find your Eclipse
themselves (`common/EclipseCopy.defaultEclipse`, the usual install folders), and `n4e-mvn` takes the
pinned Neovim as LikeCi installs it, unless `N4E_NVIM` names another. Starting it takes about a
second, while Java finds the JDK.

Run it from anywhere, or put a link to it in a folder on your `PATH`
(`ln -s "$PWD/releng/tools/shell/n4e-shell" ~/bin/`): it finds the checkout from its own place.
The finder runs on any `java` of release 11 or newer on `PATH` (or `JAVA_HOME`'s); with none, the
launcher says so, and an older one stops with Java's own message (it cannot run a source file).

### Where the tools keep their files

`target/` belongs to Maven: only a build writes there, and `./mvnw clean` removes exactly what a
build makes again. Everything a tool under `releng/tools` writes goes to `.tool-cache/<tool>/` at
the root instead, whatever it is: a download, a record that a step passed, a page to look at. For
example LikeCi's pinned Neovim is in `.tool-cache/like-ci/`, the fetched test plug-ins in
`.tool-cache/test-plugins/`, the Release tool's record of passed local tests in
`.tool-cache/release-tool/tested`, the Marketplace page in `.tool-cache/marketplace/listing.html`.
So a `clean` keeps them, and the gallery after `./mvnw clean verify -Pgallery` still has its
plug-ins. A tool still reads Maven's outputs from `target/` (the built update site, test reports,
screenshots).

The folder is git-ignored and safe to delete: to start from nothing, delete `.tool-cache/` (as
`git clean -x` does); each tool downloads again (hash-checked, as always) or asks for its step to be
run again. The names are in `releng/tools/common/ToolCache.java`; `ToolCacheTest` fails when a
tool names a folder under `target/` other than a Maven output, and checks the three literal copies
(`LikeCi`, `PinnedPlugins`, the Lua tests' `harness.lua`). If the repository is a project in an Eclipse
workspace, mark `.tool-cache/` as derived (*Properties › Resource*), so that searches and the Open
Resource dialog leave its Neovim runtime and plug-ins out.

## Rules the code relies on

These are explained in [docs/LEARNING.md](docs/LEARNING.md); breaking them causes freezes or wrong
text that tests do not always catch.

1. **Never wait for Neovim on the SWT UI thread.** Use the session's `...Async` methods; blocking calls
   belong on the session's input thread. The one exception is bounded: before Eclipse deletes or
   closes a project, `ProjectFolderExit` waits at most 1 s for Neovim to leave its folder, since the
   delete cannot wait for a callback (see ARCHITECTURE.md, "Working folder").
2. **Touch widgets and documents only on the UI thread.** From other threads, use
   `Display.asyncExec`.
3. **Keep `util` and `core` free of `org.eclipse.*` imports.** `tests/unit` compiles them without
   Eclipse, so the build fails if they gain such an import.
4. **Convert columns.** Neovim columns are UTF-8 bytes, Eclipse offsets UTF-16 characters
   (`DocumentPositions`, `Utf8Columns`).
5. **While Neovim is blocked** (after `f`, `r`, `"`, ...), send nothing but `nvim_input` and
   `nvim_get_mode`.
6. **Never pull the whole buffer after every key.** The buffer's line events say what changed;
   `NvimKeys.isBufferMutating` lists the exceptions.
7. **Take back every listener.** One left on a widget, the display or the session keeps the object that
   added it in memory (docs/LEARNING.md, 1.5). Add it through a `CleanupList`, which notes its removal in
   the same call. Older classes that add and remove by hand are fine as they are.

## Making a change

- Put decisions that need no Eclipse in `util` (or `core` for Neovim logic) with a unit test, and keep
  the Eclipse class a thin caller. Code that needs only the text model gets a test in `tests/text`,
  widget code in `tests/swt`; only workbench glue gets a test in the UI test fragment.
- Library versions live only in the root `pom.xml`. A new library needs a `dependencyManagement` entry,
  an `artifactItem` in the plug-in's `pom.xml`, a `Bundle-ClassPath` entry in `MANIFEST.MF`
  (`BundleClassPathConsistencyTest` checks them) and its license in `plugins/.../licenses/` and
  `about.html`.
- [docs/LEARNING.md](docs/LEARNING.md), part 4, has recipes: adding a preference, a Neovim event, an
  Eclipse-side `:` command.
- A larger change (several commits, a new subsystem, a release process) gets a design note in
  [docs/design/](docs/design/README.md), or adds to an existing one, in the same branch: how it
  works and why, not how it was planned (that page says what goes in a note and what does not).
- Update the documentation (README, [docs/USER_GUIDE.md](docs/USER_GUIDE.md), `docs/`, Javadoc)
  when behavior changes.
- **The names in the README's [Settings](README.md#settings) stay.** Users' `init.lua`,
  `eclipse.ini`, key bindings and saved preferences hold them, and a renamed one is ignored without
  a word. Never rename one in passing: a rename takes a release that still accepts the old name and
  warns about it, and a changelog entry. A name goes only with the part of the plug-in it set, once
  it has no effect left: it moves to the README's *Removed* list, with the release, and to
  `SettingsNamesTest.REMOVED`, which fails if the code reads it again (a user's old value would come
  back). A stored value of a removed preference stays in the workspace, unread, and harms nothing.
  A new name a user sets (an `init.lua` switch, a
  preference key, a `plugin.xml` command, an Ex command) goes into that table, or is marked
  internal. `SettingsNamesTest` fails on a promised name gone from the code and on a new one in
  neither list.
- Something only a person can check (a real download, a system dialog, macOS's Look Up)
  gets a
  card in [docs/MANUAL_CHECKS.md](docs/MANUAL_CHECKS.md), in the same commit, with the files it
  depends on; anything a test can check gets the test instead.
- Add a line to [CHANGELOG.md](CHANGELOG.md), under *Unreleased*, for every change a user of the
  plug-in would notice (a feature, a fix, a changed default). Internal changes (refactoring, tests,
  build) need none.
- To change a version (JDK, Eclipse, a library, a build tool, Neovim), follow
  [docs/UPGRADING.md](docs/UPGRADING.md); `VersionConsistencyTest` lists any copy left behind.
- `AGENTS.md` (read by Claude Code through `CLAUDE.md`) gives AI assistants the same rules in short.

## Style

- Format Java with `releng/eclipse-formatter.xml` (*Window > Preferences > Java > Code Style > Formatter
  > Import...*). It leaves comments alone; wrap them by hand at about 100 characters.
- [`.editorconfig`](.editorconfig) sets indentation and line endings for other files.
- Comments explain *why*, and name the Eclipse or Neovim concept involved, so that the code teaches
  how it works.
- No compiler warnings: each one fails the build, in the plug-in and in every test module. The compiler
  is Eclipse's own, and it warns about what Eclipse underlines with its settings as they come: an
  unused import or private method, a stream never closed, a raw type, dead code, a deprecated call
  (`releng/eclipse-compiler.prefs` lists them). So nobody has to open the project in Eclipse to find
  them. Put the code right where you can. Where the code is right and the compiler cannot know it, a
  `@SuppressWarnings` with the reason beside it, on the smallest piece of code that will do:
  `@SuppressWarnings("unchecked") // the test answers with what it was asked for`. One that suppresses
  nothing is a warning, too. What the build cannot see is what Eclipse says about a project's setup,
  such as a Java version it has no JDK for, and a warning that only an Eclipse newer than the build's
  compiler gives.
- No `@SuppressWarnings("resource")` where the code can show who closes the object instead: a
  try-with-resources, or a method that returns an object others hold without keeping it in a local
  variable (`UnattachedDocumentSync.current`). A suppression would hide the next, real leak in that method, too.
- An exception class of our own extends `util/NeovimExceptionBase` (abstract, unchecked), so that
  `catch (NeovimExceptionBase e)` catches everything the plug-in raises itself. Examples:
  `core/rpc/NeovimErrorException` (Neovim refused a call), `NeovimConnectionClosedException`
  (Neovim is gone).
- Every source file starts with the SPDX header:

  ```java
  // SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
  // SPDX-License-Identifier: EPL-2.0
  ```

  in the comment syntax of its language (`#` in a shell script or `.properties`, `<!-- -->` in XML),
  at most one opening line before it (a shebang, the XML declaration, `<!DOCTYPE html>`, an SVG's
  opening tag, a CSS comment's `/*`). `SpdxHeaderTest` checks every file git lists: each must be of
  a kind that needs the header, or of a kind or a path it exempts, with the reason (Markdown,
  pictures, `MANIFEST.MF`, the Maven wrapper's files, `LICENSE` and third-party license texts, ...).
  A file of a kind it does not know fails it, so the first file of a new kind gets a decision: add
  its extension to one of its lists, or the file's path to the exempt ones.

## Branches

Work flows up through three kinds of branches, and a branch is deleted once it has been merged
into the next one up (right away, or at a cleanup):

```text
fix/<name>, feature/<name>  ──►  release/<next version>  ──►  main  (tagged v<version>)
```

- **`main`** holds released code only. It moves forward only at a release (*promote* in
  "Releasing"), and every tag `v<version>` is on it.
- **`release/<version>`**, for example `release/0.1.2`, collects the fixes and features of the
  next release. It is cut from `main` right after a release, and its first commit sets the version
  in the POMs to `<version>-SNAPSHOT` (see "Releasing", the step *next*). The *Build* workflow does not run
  on it automatically, to save Actions minutes: run it by hand when a change needs CI. At a
  release, the *Build* on `main` is the test run, after the rehearsal on `rehearse/<version>`
  ("Releasing"). If the scope grows, rename it (0.1.2 to 0.2.0)
  and set the version again.
- **`fix/<name>`** and **`feature/<name>`** hold one piece of work, cut from the release branch and
  merged back into it, by pull request or directly. They are not built automatically; run the
  *Build* workflow on one by hand when a change needs CI before the merge.
- **An urgent fix** while the release branch holds work that is not ready: rename that branch to
  the version after (`release/0.1.2` to `release/0.1.3`, setting its version again), cut a new
  `release/0.1.2` from `main` for the fix alone, release it, then rebase `release/0.1.3` onto
  `main` so it has the fix too (`git rebase origin/main` on it, then
  `git push --force-with-lease`). A merge would make a merge commit, which the history does not
  take (see below); a cherry-pick would leave `main` with a commit `release/0.1.3` lacks, so
  `main` could not fast-forward to it at the next release. The rebase rewrites the branch, so
  anyone with a clone of it resets theirs (`git reset --hard origin/release/0.1.3`).

The upgrade tools (`releng/tools/neovim`, `eclipse`, `maven`) commit only on the release branch
the POM's version names (`release/0.2.11` while the POM says `0.2.11-SNAPSHOT`) or on a `fix/` or
`feature/` branch. On `main`, a detached HEAD or an earlier release's branch they stop before any
change, and also on any branch whose POM version is released already (its tag `v<version>`
exists, as far as the clone knows: `git fetch` brings new tags; a release keeps the `-SNAPSHOT`
version): a move committed there would never reach the next release.

Pull requests are optional: merging directly keeps the same flow.

**History stays linear: no merge commits.** A straight line of commits reads like a story in
`git log`, and `git bisect` steps through it one change at a time. So a branch is rebased onto the
one it goes into, then merged as a fast-forward:

```bash
git switch fix/my-change && git rebase release/0.1.2   # replay the work on top of the release branch
git switch release/0.1.2 && git merge --ff-only fix/my-change
```

Rerun the tests after a rebase that had conflicts. Three guards keep it so:

- a GitHub ruleset ("Linear history on main and release branches") refuses a push of a merge commit
  to `main` or `release/**`, from everyone, the maintainer included (it has no bypass; git cannot
  carry `merge.ff` into a fresh clone, so the server is where the rule holds for every clone);
- GitHub offers only *Rebase and merge* and *Squash and merge* on a pull request (merge commits are
  turned off);
- `git config merge.ff only` in your clone makes a plain `git merge` refuse to make a merge commit
  (set it once; it stays in `.git/config`, which is not shared).

## Commits and pull requests

- One logical change per commit, with a message that says what changed and why.
- Pull requests use the template in [.github](.github): describe the change and how you tested it.
  The *Build* workflow must pass.

## Releasing

A release is a `v<version>` tag on `main`; pushing it starts the *Release* workflow
(`.github/workflows/release.yml`), which builds that version (and tests it, unless the *Build* on
`main` already passed for that commit), signs the ZIP with the project's PGP key (see
[docs/PACKAGING.md](docs/PACKAGING.md), "PGP signing of releases"), publishes a GitHub Release with
it, and then rebuilds the update site on GitHub Pages (`.github/workflows/update-site.yml`, see
[docs/PACKAGING.md](docs/PACKAGING.md)) with the new release in it.

### With the Release tool

`releng/tools/release/Release.java` runs the steps below, from the repository's root, on the
release branch. It needs a JDK of release 22 or newer (it is several source files, which `java` runs
without a build only from that release on; the plug-in itself stays on 21), `gh` signed in (`gh auth login`), and, for
the signature checks, `bash` and `gpg` (the ZIP's signature) and `python3` (the jars' signatures;
on Windows, Git for Windows' bash). Without them it says which check it skipped:

```bash
java releng/tools/release/Release.java            # where the release stands, and the next step
java releng/tools/release/Release.java go         # every step from there to the end
java releng/tools/release/Release.java promote    # one step
```

It checks before it acts, and asks `[y/N]` before every push, tag, commit, workflow run and branch
delete, showing the command or diff first. `--dry-run` prints what a step would do; `--yes` does it
without asking, for a step already approved. Without a terminal (a script, an AI's shell) it never
waits for an answer: it stops before the first side effect and prints the command that does it with
`--yes`. Every step reads git and GitHub afresh, so any step can be run again after a failure, and
ends with the step to run next (`go` only after the last). For
release 0.2.3, on `release/0.2.3`:

1. **check**: the branch is clean and not behind origin, *Unreleased* in
   [CHANGELOG.md](CHANGELOG.md) lists the changes, the six pinned Neovim archives still match (downloaded in
   full, so at most once a day for the same pins)
   (and a line when Neovim has a newer release: move the pin once it is a week old,
   [docs/UPGRADING.md](docs/UPGRADING.md), "Following Neovim's releases"; likewise for Eclipse,
   Maven, and the libraries, plug-ins and actions, each with the tool that moves it). It lists the manual
   checks this release needs ([docs/MANUAL_CHECKS.md](docs/MANUAL_CHECKS.md)); do them. Then it
   runs every test on this machine, those CI leaves out and the download test included
   (`LikeCi.java --download --clipboard`; see [Tests
   on a loaded machine](#tests-on-a-loaded-machine)), and records the commit that passed. It prints
   the same command for macOS and Windows: run it there too.
2. **prepare**: renames `## [Unreleased]` to `## [0.2.3] - <today, UTC>` under a new, empty
   `## [Unreleased]` (that section becomes the release notes; `releng/release-notes.sh 0.2.3`
   prints them as they will appear), puts the version in the README's status line, and commits.
3. **promote**: pushes the branch, and pushes it again to `rehearse/0.2.3`, which starts the
   *Release rehearsal* (`.github/workflows/rehearse-release.yml`): what otherwise runs only at the
   tag, the build at the release's version, signing (with a throwaway key), the publish job's checks
   and notes, both update sites and the installs into the oldest and newest Eclipse, publishing
   nothing. It watches the rehearsal, deletes that branch, fast-forwards `main` to the release
   branch and watches the *Build* there. That run is the release's test run: the *Release*
   workflow finds it and only builds the ZIP instead of running every test again, Windows and macOS
   included. `promote` wants the local tests of `check` on this commit, or on one that differs only
   in the changelog and README. With `--ci-on-branch` it also runs the *Build* on the release
   branch first, for a change that should not reach `main` untested. Run again with `main` already
   at the commit, it follows the newest *Build* there that has not passed (a rerun among them).
4. **tag**: tags `main`, pushes the tag, and watches the *Release* workflow to the end (it publishes
   the update site too). Not while the *Build* on `main` at that commit has failed or runs again:
   `status` and `go` then name `promote`, and `tag` refuses with the rerun command. With no *Build*
   run on `main` at all, the *Release* workflow runs every test itself. Then it checks the release
   as a user meets it: the run reused the *Build* on `main`, the GitHub Release has
   `neovim4eclipse-0.2.3.zip` and its `.asc`, both kinds of signature verify
   (`releng/verify-zip.sh`, `releng/verify-signatures.sh`), and the public update site lists the
   version.
5. **next**: cuts `release/0.2.4` from `main`, sets its version (`0.2.4-SNAPSHOT`), commits and
   pushes it; then deletes `release/0.2.3` and the `fix/`, `feature/` and `rehearse/` branches that
   `main` already has (`--next 0.3.0` starts another version). Last of all, it offers
   `InstallCheck` (below) for 0.2.3: recommended, not required.

   When the next release is not a patch, give `--next` to `go` itself (`go --yes --next 0.3.0`),
   or `go` cuts `release/0.2.4`. If it did, run `next --next 0.3.0` afterwards, still on
   `release/0.2.4` (an untagged branch one patch after the release `main` is tagged with counts as
   that release's next branch): it cuts `release/0.3.0` from `main` and offers to delete `release/0.2.4`, here and on origin, while that branch
   is still one commit on top of `main` that only sets its version (each removed line matches an
   added one once 0.2.3 and `0.2.4-SNAPSHOT` or `0.2.4.qualifier` are taken out). Any other work
   on it keeps it, and the tool prints why. Only that one name is looked at: an older stray branch
   is yours to delete (`git push origin --delete release/<version>`, then `git branch -D`).

The offer is the very end of a release run, after the questions of `next`, because it ends in an
Eclipse you try by hand and close. It installs the release just made (0.2.3) from the update site,
although the checkout is on `release/0.2.4` by then. If `next` stops before the end, its message
gives the command instead. You can install the release as a user does at any time after `tag`
(the status shows whether this passed; on `release/0.2.4`, that it passed for 0.2.3):

```bash
java releng/tools/checks/InstallCheck.java          # the newest release on the update site
java releng/tools/checks/InstallCheck.java 0.2.4    # a given one
```

It copies your Eclipse (with hard links, as `ManualChecks launch` does; `--eclipse` or `ECLIPSE`
names it, and it must keep to itself, as `docs/MANUAL_CHECKS.md` says under "The copy") to
`~/var/n4e-checks/install-check/`, afresh each run, and installs the release there from
the live update site with p2's director, trusting only the site's host and the release key (its
fingerprint computed from `releng/signing-key.asc`), no jar-signing certificate and no unsigned
artifact: what a careful user accepts in Eclipse's trust dialog. It also reads the director's trust
report and fails unless the release key signed the plug-in and the feature and nothing else is
listed. A `--root` folder it did not make (no `.install-check` file in it) is refused rather than
deleted. Then it offers to start that Eclipse, with a new workspace and an
empty Neovim folder, for the rest of the manual check `rl-publish`: *Get Neovim* opens, and a file
attaches after it. Nothing waits for it: a release that fails it is fixed by the next one, from the
branch `next` cuts, and `next --yes` still asks before it runs InstallCheck. It is worth running at
any time, too, such as after an Eclipse upgrade.

When a workflow run fails, the tool prints the lines of the failed jobs' logs that say what failed
(each failing test with its message, Maven's own error lines; the last lines when there are none)
and what to do: rerun the failed jobs for a runner hiccup, or fix the cause on the release branch
and run `check` and `promote` again. A rerun cannot help when Maven reports a plug-in "not found
... during a previous attempt": that "not found" came with the Maven cache the run restored, and
Maven does not look again without `-U` (only the *Set version* step passes it). Delete that cache first:
the failed job's log names its key ("Cache restored from key: ..."), and a run on a tag restores it
from `main`, so `gh cache list --ref refs/heads/main --key <key>` gives its id for `gh cache delete
<id>`. Then rerun. It never forces a push or moves a tag; when a tag must move, it prints the
commands. Its commits are in UTC. A `local.properties` beside a `settings.properties` overrides it
on one machine (each folder's `local.properties.example` lists the keys): in `releng/tools/common/`,
a last paragraph for every tool's commits; in `releng/tools/release/`, the local test run (`tests`:
LikeCi's arguments; `check` refuses one that runs no tests, such as `--text-stack`, and warns,
before and after the run, when it has no `--download` or no `--clipboard`; the status shows the setting the recorded run
used).

### By hand

The same steps as commands, for when the tool cannot run. For 0.1.2, released from `release/0.1.2`:

1. Check that the pinned Neovim matches (`java releng/UpdateNeovimDownloads.java --check`) and is
   Neovim's newest release that is a week old or more. List the manual checks this release needs
   (`java releng/tools/checks/ManualChecks.java due`) and do them. Run every test:

   ```bash
   java releng/tools/ci/LikeCi.java --download --clipboard
   ```

   In [CHANGELOG.md](CHANGELOG.md), rename `## [Unreleased]` to `## [0.1.2] - 2026-11-02` (the
   release date, in ISO form) and add a new, empty `## [Unreleased]` above it. Update the version
   in the README's status line. Commit and push. Rehearse the release, wait for it to pass, and
   delete the branch (a push, since GitHub's *Run workflow* button works only for a workflow
   already on `main`):

   ```bash
   git push origin release/0.1.2:rehearse/0.1.2
   gh run watch   # the Release rehearsal run
   git push origin --delete rehearse/0.1.2
   ```
2. Fast-forward `main` to the release branch (or merge a pull request from it), push `main`, and
   wait for the *Build* workflow on `main` to pass:

   ```bash
   git push origin release/0.1.2:main
   ```

   When the *Release* workflow finds a successful *Build* run on `main` for the tagged commit, it
   only builds the ZIP (the `skip-tests` input of `build.yml`). Only a push or *Run workflow* run of
   this repository counts: a pull request from a fork's own `main` also runs on a branch named
   `main`, but tests something else. Tag before that run has passed and the release runs every test
   itself; the log of its first job says which it found.

3. Tag the commit on `main` and push the tag, then check the GitHub Release's ZIP and signatures:

   ```bash
   git tag v0.1.2 origin/main && git push origin v0.1.2
   gh release download v0.1.2 --pattern 'neovim4eclipse-*.zip*'
   releng/verify-zip.sh neovim4eclipse-0.1.2.zip releng/signing-key.asc
   ```

4. Start the next release: cut `release/0.1.3` from `main`, set its version, commit, and push it;
   then delete `release/0.1.2` (and any merged `fix/` or `feature/` branches):

   ```bash
   git switch -c release/0.1.3 origin/main
   ./mvnw org.eclipse.tycho:tycho-versions-plugin:set-version -DnewVersion=0.1.3-SNAPSHOT
   git commit -am "Start 0.1.3: set the version to 0.1.3-SNAPSHOT" && git push -u origin release/0.1.3
   git push origin --delete release/0.1.2
   ```

### What the Release workflow refuses

The workflow stops before building anything if the tag is not `v<major>.<minor>.<patch>` (such as
`v0.1.2`; Git allows `$` and `;` in a tag name, and the version reaches shell lines and file names),
if the tagged commit is not on `main`, or if the changelog has no `0.1.2` section. Nothing is committed back: the build replaces the committed
`0.1.2-SNAPSHOT` / `0.1.2.qualifier` with the tag's `0.1.2` inside the runner only. Because each
release branch carries its own snapshot version, a test build of it (`0.1.3.<timestamp>`) sorts
above the last release, so Eclipse installs it as an update.

## License

By contributing you agree that your contribution is licensed under the
[Eclipse Public License 2.0](LICENSE), like the rest of the project.
