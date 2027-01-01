# Upgrading versions

How to move this project to a newer JDK, Eclipse release, library, build tool or Neovim. Each
version has **one source of truth**. A few files cannot read it (Tycho reads `MANIFEST.MF` and
`build.properties` as they are; GitHub reads the workflows), so they keep a literal copy, and
`VersionConsistencyTest` fails the build when a copy disagrees.

The safe loop for any upgrade:

1. Change the source of truth (table below).
2. Run the consistency tests; they list every copy you missed:
   ```bash
   ./mvnw test -f tests/unit/pom.xml -Dtest='VersionConsistencyTest,BundleClassPathConsistencyTest'
   ```
3. Run everything:
   ```bash
   ./mvnw verify -Pui -Dnvim.path=/usr/bin/nvim                               # plug-in, all tests incl. UI, ZIP
   ./mvnw test -f tests/unit/pom.xml -Pintegration -Dnvim.path=/usr/bin/nvim  # against a real Neovim
   ```
4. Install the ZIP in a real Eclipse and try it (the tests cannot cover every editor); then commit
   one upgrade per commit, so that a bad one can be reverted alone.

## Where each version lives

| What | Source of truth | Copies (checked by `VersionConsistencyTest` unless noted) |
|------|-----------------|-----------------------------------------------------------|
| Java release (minimum JRE) | `<java.release>` in the root `pom.xml` | listed under `[java.release]` in `releng/version-copies.txt`: `.java-version`; `Bundle-RequiredExecutionEnvironment` in both `MANIFEST.MF`; `jre.compilation.profile` in the plug-in's `build.properties`; "JDK/Java/JavaSE-N" in README, CONTRIBUTING, docs/HOWTO_ECLIPSE, docs/LEARNING |
| Eclipse release (oldest supported) | `<eclipse-repo.url>` in the root `pom.xml` | the release name (`2024-12`) and its number (`4.34`) where `releng/version-copies.txt` lists them, sections `[eclipse.oldest]` and `[eclipse.oldest.number]` (docs, `feature.xml`, workflow comments); the workbench's version in that release, by which the feature refuses an older Eclipse (`<eclipse.workbench.version>` in the root `pom.xml`, copied into `feature.xml`; `OldestEclipseTest` compares it with the Eclipse the UI tests run in); the first entry of the smoke job in `update-site.yml` and `rehearse-release.yml` (checked: its number and that its download is that release's). Not checked: the jar versions for `tests/text` and `tests/swt` (the other `<eclipse.*.version>` properties). `java releng/tools/eclipse/EclipseUpgrade.java oldest <release>` moves all of them |
| Eclipse release (newest tested) | the second entry (`eclipse: '4.41'`, its `java`, `platform-url` and `platform-sha512`) of the `smoke` job in `.github/workflows/update-site.yml` | the same entry in `rehearse-release.yml`; the README's "tested up to 2026-09 (4.41)" and the copies in sections `[eclipse.newest]` and `[eclipse.newest.number]`. `java releng/tools/eclipse/EclipseUpgrade.java newest` moves them |
| Embedded library (msgpack-core) | `<msgpack.version>` in the root `pom.xml` | none; `BundleClassPathConsistencyTest` checks the jar list. `plugins/.../licenses/` is compared by `Dependencies.java` |
| JUnit | `<junit.version>` in the root `pom.xml` | none |
| Tycho | `<tycho.version>` in the root `pom.xml` | `tycho-gpg-plugin`'s `<version>` in `releng/sign/pom.xml`, which has no parent (it signs releases without loading the target platform); listed as section `[tycho.version]` of `releng/version-copies.txt`, which `Dependencies.java` rewrites with the property |
| JaCoCo (coverage) | `<jacoco.version>` in the root `pom.xml` | none; used by the coverage agent and the UI tests' Ant report |
| Maven plug-ins | `<maven-*-plugin.version>` properties in the root `pom.xml` | none; child POMs may not pin one (checked) |
| Maven itself, and the Maven wrapper | `distributionUrl` and `distributionSha256Sum` (Maven), `wrapperVersion` (the scripts `mvnw` and `mvnw.cmd`) in `.mvn/wrapper/maven-wrapper.properties`; the line Maven stays on is `maven.line` in `releng/tools/maven/settings.properties` | none; `java releng/tools/maven/MavenUpgrade.java` moves both |
| Neovim (what *Get Neovim* installs, the oldest supported, and the one CI tests) | `version=` in the plug-in's `util/neovim-downloads.properties` (written by `releng/UpdateNeovimDownloads.java`; *Get Neovim* and CI both install from it; `NeovimVersion.MINIMUM` reads it) | the copies `releng/version-copies.txt` lists, section `[neovim]` (README, CONTRIBUTING, USER_GUIDE, `feature.xml`, the update site's `category.xml`); `java releng/tools/neovim/NeovimUpgrade.java` rewrites them |
| GitHub Actions | `uses: owner/repo@<commit SHA> # vX.Y.Z` lines in `.github/workflows/` | not checked by `VersionConsistencyTest`; `DependenciesTest` fails on a line that is not pinned this way |
| CI's Ubuntu release (the Linux jobs' runner) | `<ci.ubuntu>` in the root `pom.xml` | every `ubuntu-<release>` label in `.github/workflows/` (a `runs-on` line, a list, a matrix), section `[ci.ubuntu]` of `releng/version-copies.txt`; `VersionConsistencyTest` also refuses any other Ubuntu label there, `ubuntu-latest` included. `java releng/tools/runner/UbuntuUpgrade.java <release>` moves them |
| CI's Windows and macOS | `windows-latest` and `macos-latest` in the `windows` and `macos` jobs of `build.yml` | not pinned, not checked |

The libraries, the Maven plug-ins (Tycho among them) and the GitHub Actions move with
`java releng/tools/dependencies/Dependencies.java` (*Libraries, plug-ins and actions* below),
which follows the rules in `.github/dependabot.yml`. Dependabot reads the same file; its
version-update pull requests are turned off there (`open-pull-requests-limit: 0`), and only its
security updates open pull requests (*Security updates* below). Neither covers the JDK, the
Eclipse release or Neovim; those are upgraded with the steps below. Both skip, on purpose:

- the `org.eclipse.platform` jars: they must match the Eclipse release, so they move with it;
- the Maven wrapper (Maven itself and the wrapper scripts): Dependabot would update it by running
  `./mvnw wrapper:wrapper` on a copy of the repository without the `MANIFEST.MF` files, which
  Tycho needs before it runs any goal, so every such job fails. `MavenUpgrade.java` does it in
  the real checkout (*Build tools* below); `Release.java check` says when there is something to do;
- major releases of the libraries and plug-ins: they change APIs and need a deliberate upgrade.

Dependabot's pull requests target `main`, the default branch, which moves only at a release; the
tool commits on the current release branch (`release/<next version>`, see CONTRIBUTING.md,
"Branches") instead. GitHub reads `dependabot.yml` from `main` only, so a change to it reaches
Dependabot at the next release; the tool reads the checkout's copy.

**Security updates**: when a dependency has a known vulnerability, Dependabot opens a pull request
against `main` (on in the repository's security settings). Move the dependency on the release
branch to the version it names or a newer one, and release; the pull request closes by itself
once `main` has it. The tool does it when the newest release it would take has the fix: add
`--allow-young` for a fix out less than a week, `--major <name>` for one in a major release. It
cannot pick a given version, so for an older one change the property by hand (*Embedded library*
and *Build tools* below say what else to check). Dependabot's branches
(`dependabot/maven/…`) are left out of the ruleset that lets only the owner create branches:
the pattern is `refs/heads/dependabot/**/*`, since GitHub's `**` at the end of a pattern stands
for one folder only.

## Libraries, plug-ins and actions

`java releng/tools/dependencies/Dependencies.java` (a JDK of release 22 or newer, and `gh` signed
in) looks where Dependabot looks and commits what it would propose:

1. **Find the updates.** Each version property of the root `pom.xml`, with every artifact that uses
   it in any POM of the build, against Maven Central's `maven-metadata.xml` (a property moves only
   to a release all its artifacts have: Tycho's plug-ins share one); each action of the workflows
   against its GitHub releases. Previews (`4.0.0-beta-2`, `3.6.0-M1`) never count. The rules of
   `.github/dependabot.yml` apply, read by a small reader of its own: a key it does not know
   (`allow`, `cooldown`, `versions` in an ignore entry) stops the tool rather than be skipped.
2. **A week old.** A release younger than seven days is passed over for the newest one that is old
   enough, and named in a note; `--allow-young actions/setup-java` takes it for that dependency only
   (repeat it for more), `--allow-young` alone for every one. The date is the POM's on Central, the
   release's on GitHub. The commit an action's tag points to is what gets pinned, so a tag whose
   commit is newer than its release (moved after the release came out) stops the tool: check that
   release on GitHub by hand.
3. **Majors of the libraries and plug-ins are only named**, in a note ("junit 6.1.3 is out, a
   major release …"): `dependabot.yml` ignores them. `--major junit` (the property without
   `.version`) takes one, in a commit of its own; read its migration notes first. The file ignores
   no action's majors, as Dependabot would propose them too, so an action's major release moves
   with the others; the plan marks it, and its release notes say what changed.
4. **One commit per Dependabot group** (`build-tools`: Tycho, the Maven plug-ins, the codehaus
   mojos; `actions`: every action), **one per dependency in no group** (msgpack-core, JUnit,
   JaCoCo), each after y/N. A copy moves with its property (Tycho's in `releng/sign/pom.xml`). An
   action moves on every line that uses it: the tool asks GitHub for the commit of the new tag
   and writes SHA and comment together.
5. **The embedded library is checked first** (*Embedded library* below): the new jar must carry no
   license file, the `NOTICE` and `LICENSE.txt` at the new version's tag of msgpack-java must be
   the same as the copies in `plugins/.../licenses/` (else the diff is shown and the tool stops),
   and its POM must need no new jar at run time. Its commit adds a changelog line, since it ships
   inside the plug-in; the others change only the build.
6. **Every test once**, after the last commit (`LikeCi`); on a failure the tool lists the
   commits, to find the one at fault and `git revert` it. With only actions moved, no test runs
   here: they run on GitHub, so the next CI run is their test.

`--dry-run` shows every step; `--no-tests` skips step 6. Then read each release's notes and run
`LikeCi` on macOS and Windows; after a Tycho move, test signing as *Build tools* says.
`Release.java check` prints a line when there are updates to make. The tool's settings
(`releng/tools/dependencies/settings.properties`) name the embedded library's license files; a
property's copies are its section in `releng/version-copies.txt` (`[tycho.version]`).

## JDK / Java release

The Java release is the **minimum** Java the plug-in runs on, not the JDK you build with. Building
with a newer JDK is fine: `--release 21` produces Java 21 class files on JDK 25 too.

**The tool** (a JDK of release 22 or newer runs it, as the Release tool) does steps 3 to 6 and
proves the result:

```bash
java releng/tools/javarelease/JavaUpgrade.java 25 --java /usr/lib/jvm/temurin-25-jdk
```

It raises only to a long-term-support release (17, 21, 25, 29: every fourth since 17, the ones
with years of updates; Eclipse raises its own minimum only to one), higher than today's, and wants
a JDK of exactly that release (`--java` names its home; on macOS `…/Contents/Home`). It downloads
no JDK. After y/N it sets `<java.release>`, rewrites every copy listed under `[java.release]` in
`releng/version-copies.txt`, raises each smoke entry's `java` that is lower (in both workflows: no
Eclipse is installed on a Java below the plug-in's), and adds the changelog entry users need
(**Java 25 or newer** is now required…). Then, with `JAVA_HOME` and `PATH` on that JDK, so that
`./mvnw` builds with it: `EclipseUpgrade.java smoke`, which installs the plug-in into the oldest
and the newest pinned Eclipse, each on its entry's Java (the new JDK, or for an entry already
above it, a JDK of that release from `eclipse.java` in `releng/tools/common/local.properties`),
and `LikeCi`. Only after both does it
commit *Raise the Java release to 25*; a failure puts every file back. If the oldest Eclipse does
not start on the new Java (4.34 refuses 24 and newer), raise it first, on today's Java (next
section). `--no-tests` skips the proof, `--dry-run` shows the steps. Steps 1, 2 and 7 stay yours,
and `LikeCi` and `smoke` on macOS and Windows (on Windows from Git Bash: CONTRIBUTING.md,
"Developer tools: where they run").

To raise it by hand (example: 21 to 25):

1. Check that the oldest supported Eclipse (`eclipse-repo.url`) runs on that Java and knows the
   execution environment `JavaSE-25`. If not, raise the Eclipse release first (next section).
2. Check that the Tycho version supports building for it (Tycho release notes).
3. Set `<java.release>25</java.release>` in the root `pom.xml`, and `25` in `.java-version`.
4. Update `Bundle-RequiredExecutionEnvironment: JavaSE-25` in
   `plugins/io.github.jm6cnddxbwftaks.neovim4eclipse/META-INF/MANIFEST.MF` and
   `tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/META-INF/MANIFEST.MF`, and
   `jre.compilation.profile = JavaSE-25` in the plug-in's `build.properties`.
5. Update the docs; the test prints each `file:line` that still names the old version.
6. Raise each smoke entry's `java` below 25 to 25, in both `update-site.yml` and
   `rehearse-release.yml` (`RehearsalTest` fails on one below `.java-version`).
7. In the IDE: register a JDK 25 under *Preferences > Java > Installed JREs > Execution
   Environments*, then *Maven > Update Project*.

Effect on users: an Eclipse running on an older Java refuses to install the plug-in ("missing
requirement: osgi.ee"). Say so in the release notes.

## Eclipse release

The plug-in supports a range of Eclipse releases, and each end lives in one place:

- the **oldest supported**, `<eclipse-repo.url>` in the root `pom.xml`: the p2 site the plug-in is
  compiled and tested against, so the oldest release known to work. Newer releases normally keep
  the APIs it uses, which is the promise "2024-12 (4.34) or newer". Raise it only when an API, a
  Java requirement or a bug forces it.
- the **newest tested**, the second entry of the `smoke` job in
  `.github/workflows/update-site.yml`: every release of the plug-in is installed into it (and into
  the oldest, the first entry) right after it is published, so both ends of the range the
  Marketplace listing claims are tried. Move it with each Eclipse release, every March, June,
  September and December.

Both are written into the docs by name and by number, `2024-12 (4.34)`: four releases a year, each
adding 1 to the `4.x` number, so one gives the other (`common/EclipseRelease`).
`releng/version-copies.txt` lists those copies (sections `[eclipse.oldest]`, `[eclipse.newest]` and
their `.number` twins), and `VersionConsistencyTest` checks them.

**The tool** (a JDK of release 22 or newer runs it, as the Release tool):

```bash
java releng/tools/eclipse/EclipseUpgrade.java newest          # test with the newest Eclipse release
java releng/tools/eclipse/EclipseUpgrade.java oldest 2025-12  # raise the oldest supported release
java releng/tools/eclipse/EclipseUpgrade.java smoke           # install this checkout into both, on this machine
```

Each one asks before it commits (`--yes` skips the question, `--dry-run` only prints the plan),
and puts the working tree back if a step fails. Downloads are kept in
`.tool-cache/eclipse-upgrade/downloads/` and checked against the drop's SHA-512 every time.

- **`newest`** reads the newest Platform release from
  <https://download.eclipse.org/eclipse/downloads/data.json> (the first entry of `"releases"`, for
  example `drops4/R-4.41-202608281142`) and does nothing if the smoke job has it. Otherwise it takes
  the Linux x86_64 Platform's SHA-512 from the drop's checksums file for CI, downloads this
  machine's Platform (or only CI's, with `--no-tests` or where the drop has none for this
  machine, which skips the local install), sets the smoke entry in `update-site.yml` and
  `rehearse-release.yml`, with the Java the job runs it on: the plug-in's (`.java-version`), or the
  one its `eclipse.ini` asks for (`-Dosgi.requiredJavaVersion`) if higher. Each entry has its own
  Java because no one Java runs both ends: 4.34 does not start on Java 24 and newer, and 4.42 asks
  for 25. So a newest Eclipse that needs a newer Java moves without raising the plug-in's. It
  rewrites the `[eclipse.newest]` copies, adds a changelog entry, builds the update site and
  installs it into that Eclipse, and commits *Test with Eclipse 2026-12 (4.42)*. Once the plug-in
  is listed, tick the release in the Marketplace listing.
- **`oldest <release>`** finds the release's drop on its p2 repository's page
  (`https://download.eclipse.org/eclipse/updates/4.38/`), downloads its Platform the same way,
  stops if it needs a newer Java than the plug-in is built for (raise the Java release first, in a
  commit of its own), and reads the nine `<eclipse.*.version>` properties from the Platform's
  `plugins/` folder. Eight (text, equinox.common, core.commands, swt, jface, jface.text,
  core.runtime, osgi) are jars `tests/text` and `tests/swt` take from Maven Central, which should be
  the ones the plug-in is built against; the ninth, the workbench, is what the feature asks for. Then it sets `<eclipse-repo.url>` and those properties, the first smoke
  entry (on the plug-in's Java), the `[eclipse.oldest]` copies, the feature's copy of the workbench's
  version and the changelog, runs every test (`LikeCi`), installs
  into the new oldest and the newest Eclipse, and commits. What stays yours: the release notes,
  the workarounds for older releases, and the comments that name the old release for itself
  (such as 4.34's `eclipse.ini`, which does not start on Java 24).
- **`smoke`** builds the update site from this checkout and installs it into both pinned releases
  with p2's director, as the smoke job does after a release, on Linux, macOS (from the `.dmg`) or
  Windows (from the `.zip`). Run it on macOS and Windows after a move (on Windows from Git Bash: it
  refuses cmd and PowerShell). A release with no Platform
  for this machine is skipped with a note (Eclipse 4.34 has no Windows on ARM build); it fails only
  if none can be installed into. A Platform brings no Java: each release runs on a Java of
  exactly its smoke entry's `java`, as CI runs it, the first found among `--java <home>` (give it
  once per Java), `eclipse.java` in `releng/tools/common/local.properties` (homes separated by
  commas), `JAVA_HOME` and the tool's own Java (a named folder that is no Java home is skipped
  with a note). Exactly, since a newer Java is no proof: Eclipse 4.34 needs Java 21 to 23 (its
  `eclipse.ini` asks for a security manager, which Java 24 removed). For entries on Java 21 and 25:

  ```bash
  java releng/tools/eclipse/EclipseUpgrade.java smoke --java /usr/lib/jvm/java-21-openjdk-amd64 --java /usr/lib/jvm/java-25-openjdk-amd64
  ```

The release names come from counting quarters; the tool checks each against its drop, which is
built within two months of the release (`R-4.41-202608281142`, August, is 2026-09; a respin may
come after it), and stops if Eclipse's cycle ever changes. The Release tool's `check` prints a line when Eclipse has a
release newer than the smoke job's.

The smoke entries are pinned rather than looked up at run time, so a release of the plug-in never
fails just because Eclipse shipped that day. `Require-Bundle` and `Import-Package` in `MANIFEST.MF`
have no version ranges, so nothing but the feature's import of the bundle `org.eclipse.ui.workbench`
(`match="greaterOrEqual"`) stops an install on an Eclipse older than the target; the
target release is the promise. Each Eclipse release raises that bundle's version (3.133.0 in 4.33,
3.134.0 in 4.34, 3.135.0 in 4.35), so it tells the releases apart. Asking for the feature
`org.eclipse.platform` instead would need one exact version of every bundle in it, which a program
built on Eclipse need not have.

**By hand**, if the tool cannot run: the same edits. For the newest, the second smoke entry in both
workflows (`eclipse`; `java`, the higher of `.java-version` and the release's
`-Dosgi.requiredJavaVersion` in its `eclipse.ini`; `platform-url`, `platform-sha512`: the download's line in
`<drop>/eclipse-4.41-checksums`, for example
`curl -sSfL https://download.eclipse.org/eclipse/downloads/drops4/R-4.41-202608281142/eclipse-4.41-checksums | grep platform-4.41-linux-gtk-x86_64`)
and the `[eclipse.newest]` copies; then `releng/smoke-install.sh` into that Eclipse
(docs/PACKAGING.md). For the oldest, `<eclipse-repo.url>`, the nine `<eclipse.*.version>` properties (the folder names
in the release's `plugins/`, `org.eclipse.text_3.14.200.v20240915-0736.jar` meaning `3.14.200`),
the first smoke entry (its `java` as `.java-version`; older drops name their checksums `checksum/eclipse-<version>-SUMSSHA512`),
the `[eclipse.oldest]` copies and `[eclipse.workbench.version]`'s. `VersionConsistencyTest` lists every copy still missed.

## Embedded library (msgpack-core)

The plug-in embeds one library, msgpack-core, under its own RPC client in `core/rpc`. The jars are copied into `plugins/.../lib/` by the plug-in's `pom.xml` and redistributed inside the
plug-in, so their license files ship with it.

`Dependencies.java` (*Libraries, plug-ins and actions* above) makes steps 1 to 3 and runs step 5;
step 4 stays yours. By hand, to change a version:

1. Change its property in the root `pom.xml`. The jar names in `lib/` carry no version, so
   `MANIFEST.MF` does not change.
2. Compare the jar's own license files with the copies in `plugins/.../licenses/`; a new version can
   add or change a `NOTICE`, which must then be updated. For example:
   ```bash
   unzip -l ~/.m2/repository/org/msgpack/msgpack-core/0.9.15/msgpack-core-0.9.15.jar | grep -i -E 'notice|license'
   ```
   msgpack-core (0.9.3 to 0.9.15 at least) carries none in its jar: the `NOTICE` in `licenses/` comes from the
   [msgpack-java](https://github.com/msgpack/msgpack-java) repository, so compare with the one
   there at the new version's tag.
3. Check for new transitive dependencies, which are **not** copied automatically:
   ```bash
   ./mvnw dependency:tree -f tests/unit/pom.xml
   ```
4. Read the release notes for changes to the API `core/rpc/MsgpackValues` and `RpcChannel` use
   (`MessagePacker`, `MessageUnpacker`, the `MessagePackException`s). A major version changes APIs
   and needs code changes; Dependabot skips those on purpose.
5. Run everything, integration tests included (they exercise the RPC client against a real
   Neovim): `MsgpackValuesTest` pins the bytes on the wire, `RpcChannelTest` the protocol.

To add a library: add it to the root `dependencyManagement`, to `artifactItems` in the plug-in's
`pom.xml`, to `Bundle-ClassPath` in `MANIFEST.MF`, its license to `licenses/` and `about.html`, and
a row to `ACKNOWLEDGEMENTS.md`. `BundleClassPathConsistencyTest` checks the first three agree.

Avoid `./mvnw clean` while a runtime Eclipse started from the IDE is running: it deletes
`lib/*.jar`, which that Eclipse has open (on Windows the files are locked).

## Build tools

Tycho, the Maven plug-ins, JaCoCo and JUnit move with `Dependencies.java` (*Libraries, plug-ins
and actions* above); the bullets say what each needs besides, and how to move it by hand.

- **Tycho**: change `<tycho.version>`, and the same version in `releng/sign/pom.xml`. Read the
  release notes for removed parameters; Tycho also sets which Java the build itself needs. A new
  Tycho may change how `tycho-gpg-plugin` finds the key (see the comments in
  `releng/sign/pom.xml`), so test signing with a throwaway key before the next release:
  `releng/sign.sh` has the commands at its top. A new Tycho brings a newer Eclipse compiler, which may
  warn about something the old one let pass, and a warning fails the build (CONTRIBUTING.md, "Style"):
  put the code right in a commit of its own before the upgrade's, and add the warning's name to
  `releng/eclipse-compiler.prefs`. A newer Java release, Eclipse or library can stop the build the same way, by
  deprecating something the code calls.
- **Maven plug-ins**: change the matching `<maven-...-plugin.version>` property in the root
  `pom.xml` only.
- **Maven and the Maven wrapper**: `java releng/tools/maven/MavenUpgrade.java` (a JDK of release
  22 or newer) moves Maven to the newest release on `maven.line` (3.9, in
  `releng/tools/maven/settings.properties`) and the wrapper scripts to their newest release, one
  commit each, after y/N. `--maven <version>` or `--wrapper <version>` picks a release; a release
  under a week old is refused unless `--allow-young`; `--dry-run` shows the steps. Dependabot cannot
  do this (`.github/dependabot.yml` says why). What it does:
  1. Downloads each new archive from Maven Central and checks it: Maven's against Central's
     `.sha512`, the wrapper's against its `.sha1` (Central has no SHA-512 for it), and, when `gpg`
     is installed, both `.asc` signatures against Maven's
     [KEYS](https://downloads.apache.org/maven/KEYS) file, in a keyring of its own (a temporary
     folder, deleted at the end). Without `gpg` it says the PGP check was skipped; a GnuPG older
     than 2.1.1, which would accept a signed message in place of a signature, stops the tool.
  2. Runs Maven's own setup goal, `maven-wrapper-plugin` at the wrapper's exact version, with
     Maven's version and the SHA-256 of its archive, which `./mvnw` checks before it runs a
     downloaded Maven:
     `./mvnw -N -C org.apache.maven.plugins:maven-wrapper-plugin:<wrapper>:wrapper -Dtype=only-script -Dmaven=<maven> -DdistributionSha256Sum=<sha256>`.
  3. Checks what the plug-in wrote: `mvnw` and `mvnw.cmd` must be the checked archive's, and the
     settings file must name Maven's archive on Central (the plug-in takes the address from your
     `~/.m2/settings.xml`, so a mirror there would end up in the file) with that SHA-256.
  4. Runs every test (`LikeCi`, which downloads the new Maven through `./mvnw`) once, after
     the last of the two moves, then commits *Move to Maven Wrapper …* and *Move to Maven …*.

  Then read the release notes ([Maven](https://maven.apache.org/docs/history.html),
  [wrapper](https://github.com/apache/maven-wrapper/releases)) and run `LikeCi` on macOS and
  Windows. Stay on the 3.9 line until Tycho supports Maven 4; moving to it means changing
  `maven.line`, deliberately. `Release.java check` prints a line when either has a newer release.

  By hand, if the tool breaks: run the goal of step 2 with the versions you want, after taking the
  SHA-256 of Maven's archive (`curl -fsSLO` its URL from Central, compare its SHA-512 with the
  `.sha512` file next to it, then `sha256sum`), and check `git diff` as in step 3.
- **JaCoCo**: change `<jacoco.version>`. A JaCoCo release supports class files only up to the Java
  version it knows: when the build JDK gets newer than that, the agent fails while the tests start
  ("Unsupported class file major version"), so upgrade JaCoCo together with the JDK.
- **JUnit**: change `<junit.version>`. The UI tests use the JUnit from the Eclipse target instead.

## The plug-ins the tests run

The tests of the jump labels run four real Neovim plug-ins (flash, leap, hop, mini.jump2d), the
gallery's pictures a fifth, which-key, and the tests of floating windows that take the keyboard
five more: Telescope with its library plenary (a picker's prompt, its file and grep pickers),
fzf-lua (a picker that runs fzf in a terminal float), snacks.nvim (a picker that draws itself in
several floats) and lazy.nvim (a plug-in manager's window, best effort), and the tests of completion plug-ins three more:
blink.cmp, and nvim-cmp with its source cmp-buffer (a `Ctrl-N` they map, their menu a float),
and the tests of plug-ins that work on text three more: vim-surround and vim-repeat, through which
`.` repeats it (`SurroundIntegrationTest`, `SurroundEndToEndTest`), and mini.nvim, for its
mini.pairs and mini.ai (`MiniIntegrationTest`, `MiniEndToEndTest`), and the test of what noice.nvim
does in Eclipse two more: noice and its library nui.nvim (`NoiceIntegrationTest`), and the tests
of a status line one more: lualine (`LualineIntegrationTest`, `LualineEndToEndTest`), and the
tests of a file manager one more: oil.nvim (`OilIntegrationTest`, `OilEndToEndTest`), and the
tests of git through a plug-in one more: vim-fugitive (`FugitiveEndToEndTest`, which also needs git
on the `PATH`), and the tests of a list of files to jump between one more: harpoon, which uses the
plenary pinned for Telescope (`HarpoonEndToEndTest`), and the tests of file trees in their own
float mode two more: nvim-tree.lua and neo-tree.nvim, which uses the nui and plenary pinned above
(`FileTreesEndToEndTest`). flash's help
page also stands for a user's plug-in in the help editor's test (`windows_spec.lua`). They are
third-party
code that runs in the test Neovim, on your machine and wherever `LikeCi`
or the gallery runs, so each is pinned: `releng/test-plugins.properties` holds, per plug-in, its repository, one commit,
the SHA-256 of that commit's archive and its license. That file is the only place a commit or a
hash is written. Nothing of a plug-in is in the repository; `TestPlugins.java fetch` unpacks them
into `.tool-cache/test-plugins/`, and stops if an archive's hash is not the pinned one. Without a
network it leaves the plug-ins out and their tests are skipped; a connection that is not secure
(a certificate that does not fit, a proxy that opens TLS) stops it instead.

fzf-lua also needs the fzf program, which is not pinned: it is a Go program built per system and
processor, not a plug-in's source the tool could fetch and hash once for every machine. Its tests
(`FzfLuaIntegrationTest`, `FzfLuaEndToEndTest`) use the fzf in an absolute folder of `PATH`
(`apt install fzf`, `brew install fzf`, `winget install fzf`), and are skipped without one, or
with one older than the pinned fzf-lua accepts (it checks the version itself and names its
minimum; an old distribution's package can be too old). The *Build* workflow fetches no test
plug-ins, so they run only where a developer has fetched them and installed fzf. fzf reads options
from the environment (`FZF_DEFAULT_OPTS`, `FZF_DEFAULT_OPTS_FILE`, `FZF_DEFAULT_COMMAND`); the
tests take those out of the test Neovim before fzf-lua starts fzf, so your own fzf config does
not reach them (checked on Linux; on Windows the C runtime may keep a copy fzf-lua still reads).

blink.cmp would download a prebuilt program too, its Rust matcher, from its own releases. The
tests never let it: they set it up with its pure-Lua matcher (`fuzzy.implementation = 'lua'`, the
download off), and `vim.system` and `vim.fn.jobstart` refuse to start anything in that Neovim
(`PinnedPlugins.loadBlinkCmp`, `BLINK_READY`). Those two are the only ways blink.cmp starts a
program at its pin; when you move the pin, check that it still is so before you accept: search the
new commit's Lua for `io.popen`, `os.execute`, `vim.fn.system`, `uv.spawn` and `termopen`.

The pickers that list or search files run a program of the system's as well, which is not pinned
either, for the same reason. Telescope's `find_files` takes whichever lister the machine has
(`rg`, `fd`, `find`, on Windows `where`), so its tests run everywhere. Telescope's `live_grep`
and snacks.nvim's `files` need ripgrep: their tests (`PickersEndToEndTest`,
`SnacksPickerEndToEndTest`) use the `rg` on `PATH` (`apt install ripgrep`, `brew install
ripgrep`, `winget install BurntSushi.ripgrep.MSVC`) and are skipped without one. ripgrep reads a
config file named in `RIPGREP_CONFIG_PATH`; the tests take that out of the test Neovim first.

Move a pin when a plug-in changed something the tests should see (new highlight groups, a new way
of drawing labels), not routinely. The tool never looks for a newer commit and never moves a pin
by itself: you choose the commit on the plug-in's own page (its full id, 40 hex digits), and the
tool does the bookkeeping the tests depend on, the archive's hash and the entry's two lines.

Where to find the commit: each pin's `repository` line in `releng/test-plugins.properties` is the
plug-in's page (the tool's status, `java releng/tools/plugins/TestPlugins.java`, prints it beside
the pin). Open its list of commits (on GitHub `<repository>/commits`; on Codeberg the *Commits*
link of the repository's page), pick the commit, and copy its full id: the list shows the first
seven digits or so, the copy button beside it or the commit's own page gives all 40. The tool
takes nothing shorter, and no tag or branch name: a tag can be moved to other code later, a full
id cannot.

```bash
java releng/tools/plugins/TestPlugins.java                         # each pin, and whether it is fetched
java releng/tools/plugins/TestPlugins.java update flash <commit>   # step 1: download that commit for vetting
java releng/tools/plugins/TestPlugins.java accept flash <commit> <sha256>   # step 2, after vetting: the hash you vetted; look inside, then write the pin
```

A pin moves in two steps, with your own check between them, so that nothing opens the archive
before it has been scanned:

1. `update` downloads the commit's archive into `.tool-cache/test-plugins/vetting/` and prints its
   path, its SHA-256 and the VirusTotal address of that hash (a report if the file is known
   there; otherwise upload the archive). It only hashes the bytes: the ZIP is not opened.
2. Vet the archive.
3. `accept` takes the SHA-256 you vetted (`update` prints the whole command) and compares the
   file's with it before opening the ZIP; a hash that differs stops it with nothing unpacked.
   Why an argument: a second `update` can bring other bytes for the same commit, and a file can
   be replaced, so the tool checks what a person would otherwise compare by eye. It then unpacks
   the archive and prints the first lines of the license file and the files that differ from the
   pinned commit (if that one is fetched: run `fetch` before, to have the comparison), and after your yes writes the entry's two lines. If the license changed,
   correct `<name>.license` by hand.
4. `java releng/tools/plugins/TestPlugins.java fetch`, then `java releng/tools/ci/LikeCi.java`
   (the comment above each plug-in's lines in the file names the tests that run it), then commit
   the file.

`--dry-run` on any step leaves the pins file alone, and only that: `update` and `fetch` still
download, and `accept` still unpacks and shows the license and the differences. Unlike the other
tools, `accept` takes no `--yes` and does nothing without a terminal: a pin moves only on a yes
you type, so a script (or an AI running the tool) cannot move one for you.

By hand it is the same change of two lines: `update` gives the path and the hash; set
`<name>.commit` and `<name>.sha256` yourself once you have vetted the archive. Write each line as
`name.field=value`, with no space around the `=`: the tool refuses another form, since the tests
read the commit from the file with a plain search.

A forge makes `archive/<commit>.zip` on request and does not promise the same bytes forever. If
`fetch` one day reports a wrong hash for a commit that did not change, the archive may only have
been packed anew: `update <name> <commit>`, vet that file, and `accept` it with its new hash.

To pin another plug-in, add its four lines to the file, with a comment naming the tests that run
it, its name to `PinsTest`'s list, and a test (a jump plug-in's in `jump_plugins_spec.lua`); if a
jump plug-in should be known without a setting, add its prefix to `util/JumpLabels.BUILT_IN_PREFIXES`
and to the README's Settings row and the user guide's "Jump labels".

## Neovim

One version is what *Get Neovim* installs, the **oldest supported** Neovim, and the one CI tests:
`version=` in `util/neovim-downloads.properties`, which `NeovimVersion.MINIMUM` reads.
The plug-in refuses an older Neovim at start, with a message naming both versions
(`Neovim 0.12.4 is too old: Neovim for Eclipse needs X.Y.Z or newer.`, where X.Y.Z is the minimum),
so users never meet a half-working plug-in.

**When it moves**: with every Neovim release, about a week after it appears (see *Following
Neovim's releases* below). The pin and the minimum are one setting, so each move also raises the
oldest Neovim the plug-in accepts, even for a patch release: a program named with
`-Dneovim4eclipse.nvim` that is older than the new pin is refused from then on. Moving is what lets
the plug-in

- rely on what a new release adds instead of working around its absence (a new API, option,
  event or default; for example `vim.diagnostic.jump`'s `on_jump` instead of a `CursorMoved`
  check), and
- give users each Neovim fix, security fixes included.

The project's goal is that Neovim handles as much as possible itself; supporting old versions
would mean keeping the workarounds. Users need no Neovim of their own: the plug-in
runs only the dedicated Neovim that *Get Neovim* installs, this one version, hash-checked before
every start (docs/USER_GUIDE.md, *Finding Neovim*). So a new version costs them one *Get Neovim* when they
update the plug-in: the dedicated Neovim of the old version fails the check, and the plug-in
opens *Get Neovim* by itself at Eclipse's start. (A program named with the startup option
`-Dneovim4eclipse.nvim` instead runs unchecked and unsupported; one older than the minimum is
refused, as above.)

**How**, on the release branch, with the new release's number for `<version>`:

```bash
java releng/tools/neovim/NeovimUpgrade.java <version>
```

It asks once, then does each step and commits `Move to Neovim <version>`; if a step fails, the tree is
put back as it was. It needs a JDK of release 22 or newer, as the Release tool does
(CONTRIBUTING.md, "Releasing"); `--dry-run` shows the steps, `--yes` skips the question.

1. **The data file**: `java releng/UpdateNeovimDownloads.java <version>` rewrites
   `util/neovim-downloads.properties` (asset names, sizes, SHA-256 and tree hashes of the six release
   archives), after downloading each archive and comparing its hash with GitHub's published digest;
   it writes nothing if a step fails. It refuses a release less than a week old, so that an archive
   replaced on GitHub would likely have been noticed first (`--allow-young` after the version, for
   an urgent fix), and prints each archive's VirusTotal page: the tool asks whether you looked. If
   Neovim renamed an asset, the updater stops with a 404: fix that `.asset` line by hand and run the
   tool again. `NeovimVersion.MINIMUM` reads the file, so it moves too.
2. **The copies** of the number that `releng/version-copies.txt` lists (README, CONTRIBUTING,
   USER_GUIDE, `feature.xml`, `category.xml`): only where a reader needs the number before
   installing. Other docs write *Get Neovim…*, as the plug-in labels it, or X.Y.Z, so they need no
   change. `VersionConsistencyTest` checks
   that every listed pattern still finds the version: a reworded sentence needs its pattern changed
   with it. It also checks the other way: every Neovim version it finds in those docs ("Neovim
   0.12.6", "0.12.6 or newer") must be one a listed pattern finds, so a new sentence needs a pattern
   before the next upgrade, not during it.
3. **The changelog**: a *Changed* entry under *Unreleased* naming the new minimum, so users see it
   before updating.
4. **The archives as *Get Neovim* installs them**: the plug-in is compiled, and each archive the
   updater kept (one download serves both) is installed into a scratch folder by its own
   `util/NeovimInstaller`: size, SHA-256, unpacking (the tar reader refuses links, which Neovim's
   archives have not had so far), tree hash, and for this machine's archive, that Neovim runs. On
   Linux all six are installed; on macOS or Windows, whose file names ignore case, only that
   system's, and the others are hashed. This replaces running *Get Neovim* once in a development
   Eclipse.
5. **Every test** with the new Neovim: `java releng/tools/ci/LikeCi.java`. Run it on macOS and
   Windows too. Among them, the ui2 checks must pass: `tests/unit/src/test/lua/ui2_spec.lua` (each
   ui2 behavior the plug-in relies on: the four windows and their ids, `'cmdheight'` 1, the windows'
   width, the marks, `:messages` to its page, the command-line type) and
   `NeovimUi2IntegrationTest` (`-Pintegration`: a real UI attached, the typed line and the pager
   drawn as floats). ui2 draws the plug-in's command line, prompts, pager and messages, and there is
   no fallback to switch to (docs/ARCHITECTURE.md, "Messages and output"), so a failure here blocks
   the move. And `tests/unit/src/test/lua/ex_mode_spec.lua`'s first test, *this Neovim's Ex mode is
   one the plug-in was checked against*: it fails when the new Neovim's Ex mode (`vim._core.exmode`,
   `vim._core.cmdwin`) is built differently, even for a patch release, and prints the new
   fingerprint. That failure does not block the move: Ex mode is then off in the plug-in (`1q:`
   says so) until it is checked. To check it, read what changed in `exmode.lua` and `cmdwin.lua`,
   and in each Lua function they hold as an upvalue (today `N_`, the function `vim.fn` gives each
   name, made in `vim/_core/editor.lua`), against the five routes listed at the top of `core/lua/ex_mode/neovim.lua` (how a line reaches
   `nvim_exec2`, `vim.cmd` or `ex_docmd`, the Enter maps, `_cleanup`); fix the adapter there if a
   route moved;
   run `ex_mode_spec.lua` and `ExModeTest` (`-Pui`); then add the printed fingerprint to
   `KNOWN` in that file, beside the old one or in its place once the old Neovim is no longer the
   minimum. Example: 0.13.1 changes `run` to keep `local exec2 = api.nvim_exec2`: the spec fails,
   and the adapter needs another way to see the line before adding the fingerprint.

   LikeCi without `--download` does not test Get Neovim's own download of the new release: `LikeCi --download` does,
   right before the plug-in's release (CONTRIBUTING.md, "The download test").

What stays yours: read the release notes (`:help news`, and each patch release's changelog on
GitHub) for changes to what the plug-in uses (the API calls in `core/rpc`, the Lua in `core/lua/` and `LuaScripts`,
`ext_cmdline`, autocommand events, options it sets), then remove the workarounds the new version
makes unnecessary, each as its own commit after the move. Read every entry about **ui2**
(`vim._core.ui2`, its windows, `msg_history_show`, `'cmdheight'`) in particular: ui2 is
experimental, so it can change in a patch release without a deprecation, and the specs pin only
what the plug-in already relies on. A change there goes into `LuaScripts.UI2`, the one place the
plug-in talks to ui2, with a spec in `ui2_spec.lua`.
Look at the new runtime's `plugin/` folder too: a file reader or directory browser that is new or
renamed (0.13 rewrote the zip reader in Lua, with a new `loaded_nvim_zip_plugin` guard, and added a
directory browser) needs its guard in `NvimExecutable.READERS_OFF` and its autocommand group in
`readers_spec.lua`, so that Eclipse, not Neovim, keeps reading the files. The `pack/dist/opt/`
folder counts too: a config's `:packadd` loads what is there (0.13 kept its old zip reader as
`old-zip`, guarded by `loaded_zipPlugin`). A new command that quits Neovim, ends or replaces
Eclipse's connection (0.13: `:restart`, `:detach`, `:connect`) needs a rule at the `:` line's gate
(`core/lua/host_commands.lua`) and a test that it, run past the gate, still leaves no editor on a
dead Neovim and no Neovim running unseen. A new scope of working folder (0.13: `:bcd`) needs
`LuaScripts.LEAVE_FOLDER`, which moves every folder out of a project before it is deleted. And a key or mode Neovim
gives a new meaning (0.13: `gQ` and `Ctrl-C` in Insert mode) needs the docs that described the old
one changed with it.

By hand, the same: run the updater, change each copy `releng/version-copies.txt` lists, add the
changelog entry, run the tests with `-Dnvim.path=/path/to/nvim-<version>/bin/nvim` and *Get Neovim*
once in a development Eclipse, and commit.

**Following Neovim's releases**: the plug-in runs only the Neovim it pins, so its users get a
Neovim fix, a security fix included, only when the pin moves. Neovim ships those fixes as releases,
patch releases (0.12.x) included, and *Get Neovim* installs only a published release, checked
against its hash; a fix that waits on one of Neovim's branches is out of the plug-in's reach until
Neovim releases it. So there is no separate security check: follow each Neovim release about a week
after it appears (the updater's own wait, above), with the steps above; each move raises the minimum
too, as they are one setting. For a release that fixes something urgent, `--allow-young` moves
sooner.

Where the plug-in can guard against a known issue in the pinned Neovim, it does so in
`core/lua/setup.lua` (`LuaScripts.SETUP`) until a release fixes it, and the move to that release
removes the guard. Example: Neovim 0.12.6 ran a crafted R Markdown chunk header's backticks in a
shell (Vim 9.2.1178, GHSA-x2w5-pj55-7hpc), so SETUP turned `g:rmd_dynamic_fenced_languages` off;
0.12.7 has the fix in its `syntax/rmd.vim`, so the move to it removed that guard, and
`setup_spec.lua` now checks the pinned Neovim itself with the setting on, so that a later pin
without the fix fails there.

One guard stands elsewhere, in `core/lua/dot_repeat.lua` (`change_pending`, about 20 lines). It listens for
`CmdAtom` only while a `c` waits for its motion, and not all the time, because of two bugs of Neovim 0.13.0.
At each move, look whether both are fixed in the new release:

- a command that wipes the buffer it began in reads freed memory when a `CmdAtom` autocommand exists. Fixed
  when `atom_emit()` in Neovim's `src/nvim/input_cmdatom.c` asks `bufref_valid()` before it uses the command's
  buffer;
- [neovim#43437](https://github.com/neovim/neovim/issues/43437): files closed with `:bdelete` are missing from
  `:oldfiles` when one exists.

Then one autocommand that does nothing, made when the module loads, can take the guard's place, and the specs
*nobody listens for commands while one of them wipes a buffer* and *nobody listens at rest* go with it.
Leaving the guard in does no harm. If a release gathers the keys of `cgn` with nobody listening, that
autocommand is not needed either: the other specs of `dot_repeat_spec.lua` pass without it.

**Downloads in CI**: every job installs Neovim with
`java releng/UpdateNeovimDownloads.java install auto <folder>`, which takes the archive for the
runner's platform from the data file and checks its size, SHA-256 and tree hash. So CI needs no change of
its own; the release workflow also runs `java releng/UpdateNeovimDownloads.java --check`, which
compares all six archives with the file before anything is published.

## GitHub Actions and the runner

- Actions are pinned to a full commit SHA, with the release it is in as a comment:
  `actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1`. A tag such as `v7` can be
  moved by whoever controls the action's repository, a commit SHA cannot; the `sign` job, which
  holds the PGP key, runs these actions, so a moved tag would run someone else's code next to the
  key. `Dependencies.java` moves them, SHA and comment together (*Libraries, plug-ins and actions*
  above); read their release notes (for example `upload-artifact`'s `archive: false` needs v7). To
  pin a new action by hand: `gh api repos/actions/checkout/commits/v7.0.1 --jq .sha`.
- **The Ubuntu release** the Linux jobs run on is pinned: `<ci.ubuntu>` in the root `pom.xml`,
  copied into every `runs-on` (a workflow cannot read a Maven property). Not `ubuntu-latest`, which
  GitHub moves to a new Ubuntu on a day of its own (to 26.04 between October 19 and November 19,
  2026): a new Ubuntu brings other fonts, GTK and Pango, which the UI tests' measured text depends
  on, so the move is a commit of its own, made and checked when it suits.

  ```sh
  java releng/tools/runner/UbuntuUpgrade.java          # the release in use, and the ones GitHub offers
  java releng/tools/runner/UbuntuUpgrade.java 28.04    # move CI to Ubuntu 28.04, one commit after y/N
  ```

  It reads GitHub's list of runner images
  ([actions/runner-images](https://github.com/actions/runner-images#available-images)) and moves
  only to an x64 release listed there that is no longer a beta. A lower release is allowed: going
  back is how a move that broke the Build is undone. It pushes nothing and starts no run. Then, by
  hand: push the branch, run the Build there (ask first), and compare its step *Runner's text
  stack* with the last Build on the old release; a font or a GTK, Pango or cairo version that
  changed is the first suspect for a UI test that fails only on the new runner. Then move the
  Ubuntu VM for local runs (CONTRIBUTING.md, *Like CI, on Ubuntu*).
- **Windows and macOS** stay on `windows-latest` and `macos-latest`: their jobs run on demand (Run
  workflow), not on every push, and no test there depends on the runner's fonts the way the Linux
  UI tests do.
