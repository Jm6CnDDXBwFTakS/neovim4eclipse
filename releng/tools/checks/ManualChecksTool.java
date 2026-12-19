// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package checks;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import common.EclipseCopy;
import common.Shell;
import common.ToolFailure;

/**
 * The manual checks before a release ({@code docs/MANUAL_CHECKS.md}): lists them, says which a
 * release needs, prepares their folders and starts Eclipse for one. Run through
 * {@code ManualChecks.java}, which needs Java 22 or newer for the reason it gives; it runs the same
 * on Linux, macOS and Windows.
 *
 * <h2>Usage</h2>
 * <pre>
 *   java releng/tools/checks/ManualChecks.java due [--since &lt;ref&gt;] [--all]
 *   java releng/tools/checks/ManualChecks.java why &lt;card&gt; [--since &lt;ref&gt;]
 *   java releng/tools/checks/ManualChecks.java list
 *   java releng/tools/checks/ManualChecks.java setup [--root &lt;folder&gt;]
 *   java releng/tools/checks/ManualChecks.java launch &lt;card&gt; [--root &lt;folder&gt;] [--eclipse &lt;program&gt;] [--zip &lt;file&gt;] [--own-eclipse] [--workspace ws2] [--yes]
 *   java releng/tools/checks/ManualChecks.java launch mp-setup [--root &lt;folder&gt;] [--eclipse &lt;program&gt;] [--proxy | --proxy-port &lt;port&gt;] [--yes]
 *   java releng/tools/checks/ManualChecks.java json            the cards as JSON, for a page that keeps ticks
 * </pre>
 *
 * <h2>Why the cards live in a Markdown file</h2>
 * The file is what a person reads and edits, and what a review sees next to the change that needs
 * a new card. This program reads the same file, so there is no second list to keep in step: a
 * card's {@code Areas} line (the files it depends on) drives {@code due}, its {@code Launch} line
 * drives {@code launch}. The format is described in the file itself, under "The format".
 *
 * <h2>How {@code due} decides</h2>
 * A card is due when a file one of its area globs matches changed since the last release tag, or
 * when its areas say {@code always}. Example: a release that changed only {@code util/ModeLabels.java}
 * needs the release cards and nothing about Get Neovim or the {@code :} box. The changed files are
 * {@code git diff --name-only <tag>}: the commits since the tag and what is not committed yet.
 * A build file whose only change is the version number does not count
 * ({@link #onlyTheVersionChanged}): each release branch starts by setting it in eleven POMs,
 * manifests and the feature, and cards that list {@code /pom.xml} (for an Eclipse or SWT upgrade)
 * would otherwise come up at every release. Nor does a Java or Lua file whose code is the same,
 * changed only in its comments or white space ({@link CodeOnly}): a reworded comment in a file a
 * card names (a release's docs work touches many) gives the person running the card nothing new to
 * find.
 * <p>{@code why <card>} shows what made a card due: each file, its size of change and its commits.
 * A card due for a change it cannot see (a log level in a file it names for another reason) is
 * then marked not needed, with the reason, on the page that keeps the release's ticks; the tool
 * keeps no list of its own, so every machine's {@code due} shows the same cards.
 *
 * <p>The parts that decide (parsing, globs, {@code due}, the HTML for {@code json}) are plain static
 * methods, tested in {@code tests/unit} ({@code ManualChecksTest}); {@link #main} only runs them.
 */
public final class ManualChecksTool {

    /** Where a relative area glob starts: the plug-in's source package. */
    static final String PLUGIN_SOURCES = "plugins/io.github.jm6cnddxbwftaks.neovim4eclipse/src/io/github/jm6cnddxbwftaks/neovim4eclipse/";

    /** The checklist, from the repository's root. */
    static final Path CHECKLIST = Path.of("docs", "MANUAL_CHECKS.md");

    static final List<String> PLATFORMS = List.of("linux", "macos", "windows");
    static final List<String> LAUNCHES = List.of("fresh", "checks", "normal", "new", "none");
    static final String ALWAYS = "always";

    private ManualChecksTool() {
    }

    /**
     * One card.
     *
     * @param section the {@code ##} heading it is under
     * @param on      platforms, or just {@code any}
     * @param areas   globs (see {@link #matches}), or just {@code always}
     * @param steps   the Markdown between the facts and {@code **Expect:**}
     * @param expect  the Markdown after {@code **Expect:**}
     */
    record Card(String id, String title, String section, List<String> on, String launch, List<String> areas,
            String steps, String expect) {

        boolean always() {
            return areas.equals(List.of(ALWAYS));
        }
    }

    /** Thrown for a checklist that does not follow the format; the message names the line. */
    static final class FormatException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        FormatException(int line, String message) {
            super("docs/MANUAL_CHECKS.md, line " + line + ": " + message);
        }
    }

    // ---- Parsing ----

    private static final Pattern CARD = Pattern.compile("^### `([a-z0-9-]+)` (.+)$");
    private static final Pattern FACT = Pattern.compile("^- \\*\\*(On|Launch|Areas):\\*\\* (.+)$");
    private static final String EXPECT = "**Expect:**";

    /**
     * The cards of a checklist, in order. A {@code ###} heading of the form {@code ### `id` Title}
     * starts a card; the next {@code ##} or {@code ###} heading ends it. Other {@code ###} headings
     * (not starting with a backtick), and everything before the first card, are prose for people and
     * ignored here.
     *
     * @throws FormatException for a card without one of its three facts, an unknown platform or
     *         launch, a missing {@code **Expect:**}, an id used twice, or a {@code ### `} heading that
     *         is not a card's
     */
    static List<Card> parse(String markdown) {
        List<Card> cards = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        String[] lines = markdown.split("\r?\n", -1);
        String section = "";
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            if (line.startsWith("## ")) {
                section = line.substring(3).trim();
                i++;
                continue;
            }
            Matcher card = CARD.matcher(line);
            if (!card.matches()) {
                if (line.startsWith("### `")) {
                    // Meant as a card, but not one: dropping it quietly would take it out of due.
                    throw new FormatException(i + 1, "a card heading is ### `id` Title, the id in lowercase"
                            + " letters, digits and -: " + line);
                }
                i++;
                continue;
            }
            int start = i + 1;
            String id = card.group(1);
            if (!ids.add(id)) {
                throw new FormatException(start, "the id " + id + " is used twice");
            }
            Map<String, String> facts = new LinkedHashMap<>();
            List<String> body = new ArrayList<>();
            boolean inFence = false;
            i++;
            while (i < lines.length && (inFence || !(lines[i].startsWith("## ") || lines[i].startsWith("### ")))) {
                String l = lines[i];
                if (l.startsWith("```")) {
                    inFence = !inFence;
                }
                Matcher fact = FACT.matcher(l);
                if (!inFence && body.stream().allMatch(String::isBlank) && fact.matches()) {
                    facts.put(fact.group(1), fact.group(2).trim());
                } else {
                    body.add(l);
                }
                i++;
            }
            cards.add(card(start, id, card.group(2).trim(), section, facts, body));
        }
        return cards;
    }

    private static Card card(int line, String id, String title, String section, Map<String, String> facts,
            List<String> body) {
        for (String name : List.of("On", "Launch", "Areas")) {
            if (!facts.containsKey(name)) {
                throw new FormatException(line, id + " has no **" + name + ":** line");
            }
        }
        List<String> on = list(facts.get("On"));
        boolean any = on.equals(List.of("any"));
        if (!any && (on.isEmpty() || !PLATFORMS.containsAll(on))) {
            throw new FormatException(line, id + ": On must be any, or some of " + PLATFORMS + ", not " + on);
        }
        String launch = facts.get("Launch");
        if (!LAUNCHES.contains(launch)) {
            throw new FormatException(line, id + ": Launch must be one of " + LAUNCHES + ", not " + launch);
        }
        List<String> areas = list(facts.get("Areas"));
        if (areas.contains(ALWAYS) && areas.size() > 1) {
            throw new FormatException(line, id + ": always stands alone in Areas");
        }
        String text = String.join("\n", body).strip();
        int expect = text.indexOf(EXPECT);
        if (expect < 0) {
            throw new FormatException(line, id + " has no " + EXPECT);
        }
        return new Card(id, title, section, on, launch, areas, text.substring(0, expect).strip(),
                text.substring(expect + EXPECT.length()).strip());
    }

    /** {@code "a, b,c"} as {@code [a, b, c]}. */
    private static List<String> list(String text) {
        return Stream.of(text.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    // ---- Areas and due ----

    /**
     * Whether a repository path ({@code /}-separated, from the root, as {@code git} prints it)
     * matches an area glob. Without a leading {@code /} the glob is inside {@link #PLUGIN_SOURCES};
     * {@code **} matches any number of folders (none included), {@code *} anything within one name.
     * Examples: {@code util/Neovim*.java} matches the plug-in's {@code util/NeovimDownload.java};
     * {@code /pom.xml} matches only the root POM; {@code dialogs/**} anything below {@code dialogs/}.
     */
    static boolean matches(String glob, String path) {
        String full = glob.startsWith("/") ? glob.substring(1) : PLUGIN_SOURCES + glob;
        return globPattern(full).matcher(path).matches();
    }

    private static Pattern globPattern(String glob) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*' && i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                boolean slash = i + 2 < glob.length() && glob.charAt(i + 2) == '/';
                regex.append(slash ? "(?:.*/)?" : ".*");
                i += slash ? 2 : 1;
            } else if (c == '*') {
                regex.append("[^/]*");
            } else if (c == '?') {
                regex.append("[^/]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }

    /**
     * The cards due for {@code changed} (repository paths), each with why: {@code "always"}, or the
     * first changed file one of its globs matches. In checklist order.
     */
    static Map<Card, String> due(List<Card> cards, Collection<String> changed) {
        Map<Card, String> due = new LinkedHashMap<>();
        for (Card card : cards) {
            if (card.always()) {
                due.put(card, ALWAYS);
                continue;
            }
            changed.stream().filter(path -> card.areas().stream().anyMatch(glob -> matches(glob, path)))
                    .findFirst().ifPresent(path -> due.put(card, path));
        }
        return due;
    }

    /** The build files whose version a release sets ({@code tycho-versions-plugin:set-version}). */
    static final Set<String> VERSIONED_FILES = Set.of("pom.xml", "MANIFEST.MF", "feature.xml");

    /** A version as the build files spell it: {@code 0.2.3}, {@code 0.2.3-SNAPSHOT}, {@code 0.2.3.qualifier}. */
    private static final Pattern VERSION_TEXT = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:-SNAPSHOT|\\.qualifier)?");

    /**
     * Whether {@code diff} ({@code git diff -U0} of one file) changes nothing but version numbers:
     * the removed and the added lines are the same once every version is blanked out. Example,
     * the start of a release branch:
     * <pre>
     *   -  &lt;version&gt;0.2.2-SNAPSHOT&lt;/version&gt;
     *   +  &lt;version&gt;0.2.3-SNAPSHOT&lt;/version&gt;
     * </pre>
     * Only for {@link #VERSIONED_FILES}: in a source file, a changed version number (the minimum
     * Neovim, say) is a change of behavior.
     */
    static boolean onlyTheVersionChanged(String diff) {
        List<String> removed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (String line : diff.lines().toList()) {
            if (line.startsWith("---") || line.startsWith("+++")) {
                continue;
            }
            if (line.startsWith("-")) {
                removed.add(VERSION_TEXT.matcher(line.substring(1)).replaceAll("<version>"));
            } else if (line.startsWith("+")) {
                added.add(VERSION_TEXT.matcher(line.substring(1)).replaceAll("<version>"));
            }
        }
        return !removed.isEmpty() && removed.equals(added);
    }

    /** Area globs that match none of {@code files}: a renamed or deleted file a card still names. */
    static List<String> unmatchedAreas(List<Card> cards, Collection<String> files) {
        List<String> unmatched = new ArrayList<>();
        for (Card card : cards) {
            if (!card.always()) {
                for (String glob : card.areas()) {
                    if (files.stream().noneMatch(path -> matches(glob, path))) {
                        unmatched.add(card.id() + ": " + glob);
                    }
                }
            }
        }
        return unmatched;
    }

    // ---- HTML and JSON, for a page that keeps ticks ----

    private static final Pattern ORDERED = Pattern.compile("^\\d+\\. (.*)$");

    /**
     * The small part of Markdown the checklist uses, as HTML: paragraphs, numbered and bulleted
     * lists (one level; an indented line continues the item), fenced code (a fence such as
     * {@code ```sh macos} becomes a block shown on macOS only), {@code `code`}, {@code **bold**},
     * {@code *italic*}, links, and {@code <kbd>} written as such. Other {@code <} and {@code &} are
     * escaped, so text cannot inject markup into the page.
     */
    static String html(String markdown) {
        StringBuilder out = new StringBuilder();
        String[] lines = markdown.split("\n", -1);
        String list = null; // "ol" or "ul" while inside one
        StringBuilder paragraph = new StringBuilder();
        StringBuilder item = null;
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            if (line.startsWith("```")) {
                item = flushItem(out, item);
                list = closeList(out, list);
                flushParagraph(out, paragraph);
                List<String> words = list(line.substring(3).replace(' ', ','));
                List<String> platforms = words.stream().filter(PLATFORMS::contains).toList();
                StringBuilder code = new StringBuilder();
                for (i++; i < lines.length && !lines[i].startsWith("```"); i++) {
                    code.append(code.isEmpty() ? "" : "\n").append(lines[i]);
                }
                i++;
                String block = "<div class=\"snip\"><pre>" + escape(code.toString()) + "</pre></div>";
                out.append(platforms.isEmpty() ? block : "<div class=\"plat-only"
                        + platforms.stream().map(p -> " only-" + p).reduce("", String::concat) + "\">" + block + "</div>");
                continue;
            }
            Matcher ordered = ORDERED.matcher(line);
            boolean bullet = line.startsWith("- ");
            if (ordered.matches() || bullet) {
                flushParagraph(out, paragraph);
                String kind = bullet ? "ul" : "ol";
                item = flushItem(out, item);
                if (!kind.equals(list)) {
                    closeList(out, list);
                    out.append('<').append(kind).append('>');
                    list = kind;
                }
                item = new StringBuilder(bullet ? line.substring(2) : ordered.group(1));
            } else if (item != null && line.startsWith("  ") && line.strip().startsWith(RESULT)) {
                item.append(RESULT_MARK).append(line.strip().substring(RESULT.length()).strip());
            } else if (item != null && line.startsWith("  ") && !line.isBlank()) {
                item.append(' ').append(line.strip());
            } else if (line.isBlank()) {
                item = flushItem(out, item);
                list = closeList(out, list);
                flushParagraph(out, paragraph);
            } else {
                item = flushItem(out, item);
                list = closeList(out, list);
                paragraph.append(paragraph.isEmpty() ? "" : " ").append(line.strip());
            }
            i++;
        }
        flushItem(out, item);
        closeList(out, list);
        flushParagraph(out, paragraph);
        return out.toString();
    }

    /** Starts a step's own expected result, on the line under the step (see the checklist's format). */
    static final String RESULT = "\u21D2"; // ⇒

    /** Stands for a {@link #RESULT} line inside a list item until it is turned into HTML; survives {@link #inline}. */
    private static final char RESULT_MARK = '\u0001';

    /**
     * Writes a list item. A step's result line becomes a block of its own under the step, so the page
     * can set it apart: {@code 1. Press Esc.\n   ⇒ The line closes.} gives
     * {@code <li>Press Esc.<div class="result">The line closes.</div></li>}.
     */
    private static StringBuilder flushItem(StringBuilder out, StringBuilder item) {
        if (item != null) {
            String[] parts = item.toString().split(String.valueOf(RESULT_MARK), -1);
            out.append("<li>").append(inline(parts[0]));
            for (int p = 1; p < parts.length; p++) {
                out.append("<div class=\"result\">").append(inline(parts[p])).append("</div>");
            }
            out.append("</li>");
        }
        return null;
    }

    private static String closeList(StringBuilder out, String list) {
        if (list != null) {
            out.append("</").append(list).append('>');
        }
        return null;
    }

    private static void flushParagraph(StringBuilder out, StringBuilder paragraph) {
        if (!paragraph.isEmpty()) {
            out.append("<p>").append(inline(paragraph.toString())).append("</p>");
            paragraph.setLength(0);
        }
    }

    private static final Pattern INLINE = Pattern.compile(
            "`([^`]+)`|\\*\\*(.+?)\\*\\*|\\*(.+?)\\*|\\[([^\\]]+)\\]\\(([^)]+)\\)|<kbd>(.*?)</kbd>");

    /** Inline Markdown as HTML; see {@link #html}. */
    static String inline(String text) {
        StringBuilder out = new StringBuilder();
        Matcher m = INLINE.matcher(text);
        int last = 0;
        while (m.find()) {
            out.append(escape(text.substring(last, m.start())));
            if (m.group(1) != null) {
                out.append("<code>").append(escape(m.group(1))).append("</code>");
            } else if (m.group(2) != null) {
                out.append("<b>").append(inline(m.group(2))).append("</b>");
            } else if (m.group(3) != null) {
                out.append("<i>").append(inline(m.group(3))).append("</i>");
            } else if (m.group(4) != null) {
                out.append(inline(m.group(4))); // links point into the repository: the text alone
            } else {
                out.append("<kbd>").append(escape(m.group(6))).append("</kbd>");
            }
            last = m.end();
        }
        return out.append(escape(text.substring(last))).toString();
    }

    static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /**
     * The cards as a JSON array of sections, {@code [{"title", "checks": [{"id", "on", "t", "s",
     * "e", "launch"}]}]}, with {@code s} and {@code e} as HTML: the shape a tick page renders. The
     * launch command is put first in {@code s}, so the page says how to start each card. It is a
     * code block of its own ({@code <div class="snip"><pre>...</pre></div>}, as the Markdown's code
     * blocks are), so the page can give it a Copy button like the other commands.
     */
    static String json(List<Card> cards) {
        Map<String, List<Card>> sections = new LinkedHashMap<>();
        for (Card card : cards) {
            sections.computeIfAbsent(card.section(), s -> new ArrayList<>()).add(card);
        }
        StringBuilder out = new StringBuilder("[\n");
        int s = 0;
        for (Map.Entry<String, List<Card>> section : sections.entrySet()) {
            out.append(s++ == 0 ? "" : ",\n").append(" {\"title\": ").append(quote(section.getKey()))
                    .append(", \"checks\": [\n");
            int c = 0;
            for (Card card : section.getValue()) {
                String launch = card.launch().equals("none") ? ""
                        : "<div class=\"snip\"><pre>java releng/tools/checks/ManualChecks.java launch " + card.id() + "</pre></div>";
                out.append(c++ == 0 ? "" : ",\n").append("  {\"id\": ").append(quote(card.id()))
                        .append(", \"on\": [").append(String.join(", ", card.on().stream().map(ManualChecksTool::quote).toList()))
                        .append("], \"launch\": ").append(quote(card.launch()))
                        .append(", \"t\": ").append(quote(inline(card.title())))
                        .append(", \"s\": ").append(quote(launch + html(card.steps())))
                        .append(", \"e\": ").append(quote(html(card.expect()))).append('}');
            }
            out.append("\n ]}");
        }
        return out.append("\n]\n").toString();
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c < 0x20 ? String.format("\\u%04x", (int) c) : String.valueOf(c));
            }
        }
        return out.append('"').toString();
    }

    // ---- The commands ----

    public static void main(String[] args) throws Exception {
        Shell.requireSupportedShell("ManualChecks");
        try {
            run(args);
        } catch (ToolFailure f) { // from the shared code in common/, such as EclipseCopy
            fail(f.getMessage());
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("--help") || args[0].equals("-h")) {
            System.out.println(usage());
            return;
        }
        if (!Files.isRegularFile(CHECKLIST)) {
            fail("run from the repository's root: " + CHECKLIST + " not found");
        }
        List<Card> cards;
        try {
            cards = parse(Files.readString(CHECKLIST));
        } catch (FormatException e) {
            fail(e.getMessage());
            return;
        }
        Options options = Options.of(args);
        switch (args[0]) {
            case "list" -> cards.forEach(card -> System.out.println(line(card, "")));
            case "due" -> due(cards, options);
            case "why" -> why(cards, options);
            case "setup" -> {
                setup(options.root());
                System.out.println("Ready: " + options.root() + "\nImport " + options.root().resolve("projects")
                        + " once in each workspace: File > Import > General > Existing Projects into Workspace.");
            }
            case "launch" -> launch(cards, options);
            case "json" -> System.out.print(json(cards));
            default -> fail("unknown command " + args[0] + "\n" + usage());
        }
    }

    private static String usage() {
        return """
                Usage: java releng/tools/checks/ManualChecks.java <command>
                  due [--since <ref>] [--all]   the cards this release needs (docs/MANUAL_CHECKS.md)
                  why <card> [--since <ref>]    the files and commits that make a card due
                  list                          every card
                  setup [--root <folder>]       make the test project and folders (default ~/var/n4e-checks)
                  launch <card> [--root <folder>] [--eclipse <program>] [--zip <file>] [--own-eclipse]
                                [--workspace ws2] [--yes]
                                starts the checks' Eclipse, a copy of yours with the plug-in just built
                  launch mp-setup [--root <folder>] [--eclipse <program>] [--proxy | --proxy-port <port>] [--yes]
                                starts a copy of yours made a new user's Eclipse, without the plug-in;
                                --proxy sets its Network Connections to java releng/tools/checks/Proxy.java
                                (port %d; --proxy-port for Proxy.java --port <port>)
                  json                          the cards as JSON, for a page that keeps ticks""".formatted(Proxy.DEFAULT_PORT);
    }

    private static String line(Card card, String why) {
        String on = String.join(" ", card.on());
        return String.format(Locale.ROOT, "%-24s %-22s %s%s", card.id(), on, card.title(),
                why.isEmpty() ? "" : "\n" + " ".repeat(25) + "because " + why);
    }

    /** The command line's options after the command; unknown ones stop the program. */
    record Options(String card, String since, boolean all, Path root, String eclipse, Path zip, boolean ownEclipse,
            String workspace, boolean yes, boolean proxy, int proxyPort) {

        static Options of(String[] args) {
            String card = null;
            String since = null;
            boolean all = false;
            Path root = Path.of(System.getProperty("user.home"), "var", "n4e-checks");
            String eclipse = System.getenv("ECLIPSE");
            Path zip = null;
            boolean ownEclipse = false;
            String workspace = "ws1";
            boolean yes = false;
            boolean proxy = false;
            int proxyPort = Proxy.DEFAULT_PORT;
            for (int i = 1; i < args.length; i++) {
                switch (args[i]) {
                    case "--since" -> {
                        since = value(args, ++i);
                        // Git would take a value starting with - as an option of its own (--output=...).
                        if (since.startsWith("-")) {
                            fail("--since needs a tag or commit, not " + since);
                        }
                    }
                    case "--all" -> all = true;
                    case "--root" -> root = Shell.path("--root", value(args, ++i));
                    case "--eclipse" -> {
                        eclipse = value(args, ++i);
                        Shell.path("--eclipse", eclipse); // a program's name or its path: checked here, looked up later
                    }
                    case "--zip" -> zip = Shell.path("--zip", value(args, ++i)).toAbsolutePath();
                    case "--own-eclipse" -> ownEclipse = true;
                    case "--workspace" -> workspace = value(args, ++i);
                    case "--yes" -> yes = true;
                    case "--proxy" -> proxy = true;
                    case "--proxy-port" -> {
                        proxy = true;
                        proxyPort = portOrFail(value(args, ++i));
                    }
                    default -> {
                        if (args[i].startsWith("-") || card != null) {
                            fail("unknown argument " + args[i] + "\n" + usage());
                        }
                        card = args[i];
                    }
                }
            }
            if (!isWorkspaceName(workspace)) {
                // A path elsewhere would escape the root, and with it the check that no Eclipse
                // runs from the copy before it is replaced (ChecksEclipse.refuseWhileRunning
                // looks only at the root's own folders).
                fail("--workspace takes a folder name under the root, such as ws2, not " + workspace);
            }
            return new Options(card, since, all, root.toAbsolutePath(), eclipse, zip, ownEclipse, workspace, yes, proxy,
                    proxyPort);
        }

        /** The port {@code text} names, as {@code Proxy.java --port} takes it ({@link Proxy#parsePort}); else the program stops. */
        static int portOrFail(String text) {
            java.util.OptionalInt port = Proxy.parsePort(text);
            if (port.isEmpty()) {
                fail("--proxy-port takes a port from 1 to 65535, not " + text);
            }
            return port.orElseThrow();
        }

        /** A plain folder name: {@code ws2}, not {@code /tmp/ws}, {@code ../ws} or {@code a/b}. */
        static boolean isWorkspaceName(String name) {
            return name.matches("[A-Za-z0-9][A-Za-z0-9._-]*") && !name.contains("..");
        }

        private static String value(String[] args, int i) {
            if (i >= args.length) {
                fail(args[i - 1] + " needs a value");
            }
            return args[i];
        }
    }

    private static void due(List<Card> cards, Options options) throws IOException, InterruptedException {
        if (options.all()) {
            cards.forEach(card -> System.out.println(line(card, "")));
            return;
        }
        String since = since(options);
        Changes changes = changes(since);
        Map<Card, String> due = due(cards, changes.changed());
        StringBuilder skipped = new StringBuilder();
        if (!changes.versionOnly().isEmpty()) {
            skipped.append(changes.versionOnly().size()).append(" build files only in their version");
        }
        if (!changes.commentsOnly().isEmpty()) {
            skipped.append(skipped.isEmpty() ? "" : ", ").append(changes.commentsOnly().size())
                    .append(" source files only in their comments");
        }
        System.out.println(due.size() + " of " + cards.size() + " cards are due: " + changes.changed().size()
                + " files changed since " + since + (skipped.isEmpty() ? "" : " (and " + skipped
                        + ", which count for no card)") + ".\n");
        due.forEach((card, why) -> System.out.println(line(card,
                why.equals(ALWAYS) ? "every release" : why.replace(PLUGIN_SOURCES, "") + " changed")));
        System.out.println("\n`why <card>` lists the files and commits that made a card due. A card those cannot"
                + " affect can be marked not needed, with the reason, where the release's ticks are kept.");
    }

    /** The release tag {@code due} and {@code why} compare with: {@code --since}, else the newest {@code v*} tag. */
    private static String since(Options options) throws IOException, InterruptedException {
        return options.since() != null ? options.since()
                : git("describe", "--tags", "--abbrev=0", "--match", "v*", "HEAD").strip();
    }

    /**
     * The files changed since a tag, sorted three ways: those that count for cards; build files
     * whose only change is the version ({@link #onlyTheVersionChanged}); and Java and Lua files whose
     * code is the same, changed only in comments or white space ({@link CodeOnly#sameCode}).
     */
    record Changes(List<String> changed, List<String> versionOnly, List<String> commentsOnly) {
    }

    private static Changes changes(String since) throws IOException, InterruptedException {
        List<String> changed = new ArrayList<>();
        List<String> versionOnly = new ArrayList<>();
        List<String> commentsOnly = new ArrayList<>();
        for (String file : git("diff", "--name-only", since).lines().filter(l -> !l.isBlank()).toList()) {
            boolean versioned = VERSIONED_FILES.contains(file.substring(file.lastIndexOf('/') + 1));
            if (versioned && onlyTheVersionChanged(git("diff", "-U0", since, "--", file))) {
                versionOnly.add(file);
            } else if (CodeOnly.reads(file) && sameCode(since, file)) {
                commentsOnly.add(file);
            } else {
                changed.add(file);
            }
        }
        return new Changes(changed, versionOnly, commentsOnly);
    }

    /**
     * Whether {@code file} holds the same code at {@code since} and in the working tree, which is
     * what {@code git diff <since>} compares. A file missing at either end (added or deleted; a
     * renamed one, which {@code git diff} lists under its new name only, is missing at {@code since})
     * is not the same.
     */
    private static boolean sameCode(String since, String file) throws IOException, InterruptedException {
        Path now = Path.of(file);
        Optional<String> before = gitIfFound("show", since + ":" + file);
        return before.isPresent() && Files.isRegularFile(now)
                && CodeOnly.sameCode(file, before.get(), Files.readString(now, StandardCharsets.UTF_8));
    }

    /**
     * {@code why <card>}: each changed file that makes the card due, with its lines added and
     * removed and the commits since the tag that touched it, and "not committed" for a change still
     * in the working tree. It only reads Git. Example:
     * <pre>
     *   tm-open is due: 1 file changed since v0.3.11
     *     util/HostCommand.java  +16 -1
     *       c54021f2 Restart Neovim from ZR and :restart as from the menu
     * </pre>
     */
    private static void why(List<Card> cards, Options options) throws IOException, InterruptedException {
        Card card = cards.stream().filter(c -> c.id().equals(options.card())).findFirst()
                .orElseGet(() -> {
                    fail(options.card() == null ? "why needs a card's id (see due)" : "no card " + options.card());
                    return null;
                });
        if (card.always()) {
            System.out.println(card.id() + " is due in every release.");
            return;
        }
        String since = since(options);
        Changes changes = changes(since);
        List<String> files = changes.changed().stream()
                .filter(path -> card.areas().stream().anyMatch(glob -> matches(glob, path))).toList();
        List<String> commentsOnly = changes.commentsOnly().stream()
                .filter(path -> card.areas().stream().anyMatch(glob -> matches(glob, path))).toList();
        System.out.println(card.id() + (files.isEmpty() ? " is not due" : " is due") + ": " + files.size()
                + (files.size() == 1 ? " file" : " files") + " changed since " + since
                + (commentsOnly.isEmpty() ? "" : ", and " + commentsOnly.size() + " only in comments ("
                        + String.join(", ", commentsOnly.stream().map(f -> f.replace(PLUGIN_SOURCES, "")).toList()) + ")"));
        for (String file : files) {
            String[] numstat = git("diff", "--numstat", since, "--", file).strip().split("\\s+");
            String size = numstat.length >= 2 ? "  +" + numstat[0] + " -" + numstat[1] : "";
            System.out.println("  " + file.replace(PLUGIN_SOURCES, "") + size);
            for (String commit : git("log", "--format=%h %s", since + "..HEAD", "--", file).lines()
                    .filter(l -> !l.isBlank()).toList()) {
                System.out.println("    " + commit);
            }
            if (!git("diff", "--name-only", "HEAD", "--", file).isBlank()) {
                System.out.println("    (not committed)");
            }
        }
    }

    private static String git(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process git = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(git.getInputStream(), StandardCharsets.UTF_8))) {
            output = String.join("\n", reader.lines().toList());
        }
        if (git.waitFor() != 0) {
            fail("git " + String.join(" ", args) + " failed:\n" + output);
        }
        return output;
    }

    /** {@code git args}' output, or empty when Git fails (a path not in that commit, for {@code git show}). */
    private static Optional<String> gitIfFound(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        Process git = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(git.getInputStream(), StandardCharsets.UTF_8))) {
            output = String.join("\n", reader.lines().toList());
        }
        return git.waitFor() == 0 ? Optional.of(output) : Optional.empty();
    }

    /**
     * The folders and the one project the cards use, under {@code root}. Leaves what is there, and
     * adds only what is missing, so {@code launch} runs it every time: a root made before a card
     * needed a new file gets that file. {@code float-prompt.lua}, {@code blink.lua} and
     * {@code wide.txt} are written every time: they are the tool's own, so a change to them reaches
     * a root made before, and a card that opens one finds it as the tool wrote it. One file is
     * removed: {@code ideas.txt}, which the card sp-restart expects to make new.
     */
    static void setup(Path root) throws IOException {
        Path alpha = root.resolve("projects/n4e-alpha");
        for (Path folder : List.of(root.resolve("xdg"), root.resolve("ws1"), root.resolve("ws2"), alpha.resolve("src"))) {
            Files.createDirectories(folder);
        }
        write(alpha.resolve(".project"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <projectDescription>
                	<name>n4e-alpha</name>
                	<comment></comment>
                	<projects></projects>
                	<buildSpec></buildSpec>
                	<natures></natures>
                </projectDescription>
                """);
        write(alpha.resolve("notes.txt"), """
                alphabet alpine alpaca alpha
                Type "alp" in insert mode, then Ctrl+N or Ctrl+P.
                foo bar baz
                indent me with Ctrl+T, unindent with Ctrl+D
                """);
        write(alpha.resolve("src/.keep"), "");
        // A floating prompt like a picker's (Telescope's prompt is a prompt buffer in a float too),
        // without any plug-in: the card fl-prompt opens it with `:source float-prompt.lua`, so a
        // config with no picker can check what only a person sees (an app switch, an input method).
        // Written every time, unlike the files above: it is the tool's own, never edited by hand,
        // so a root made before a change to it gets the new one.
        Files.writeString(alpha.resolve("float-prompt.lua"), """
                -- A floating prompt like a picker's, for the manual check fl-prompt
                -- (docs/MANUAL_CHECKS.md). In an editor of this project: :source float-prompt.lua
                -- Enter closes it and shows what you typed; Esc closes it.
                -- (ManualChecks.java setup writes this file; edits are overwritten.)
                local buf = vim.api.nvim_create_buf(false, true)
                vim.bo[buf].buftype = 'prompt'
                vim.bo[buf].bufhidden = 'wipe'
                vim.fn.prompt_setprompt(buf, '> ')
                local width = math.max(20, math.floor(vim.o.columns * 0.6))
                local win = vim.api.nvim_open_win(buf, true, {
                  relative = 'editor', row = 2, col = math.floor((vim.o.columns - width) / 2),
                  width = width, height = 1, border = 'rounded', title = ' Float prompt ', title_pos = 'center',
                })
                local function close()
                  if vim.api.nvim_win_is_valid(win) then
                    vim.api.nvim_win_close(win, true)
                  end
                end
                vim.fn.prompt_setcallback(buf, function(text)
                  close()
                  vim.notify('float prompt: ' .. text)
                end)
                vim.keymap.set('i', '<Esc>', close, { buf = buf })
                vim.cmd.startinsert()
                """);
        // A line wider than most editors, of wide and narrow letters mixed ("Wil1." 20 times, 100
        // characters), for the cards sl-sideways (a box under the caret at column 90, with the
        // system's own font: columns counted from one average width would drift along it) and
        // sl-layout (the second editor beside notes.txt). Written every time, as float-prompt.lua:
        // a card then opens it as it is, with nothing typed, so neither a tester's edit nor
        // Eclipse's auto-save can leave a changed file for the next run, and no card creates a
        // file of its own that another card (sp-splits' new ideas.txt) would find already there.
        Files.writeString(alpha.resolve("wide.txt"), "Wil1.".repeat(20) + "\n"
                + "The line above is 100 characters, wide and narrow letters mixed.\n"
                + "(ManualChecks.java setup writes this file; edits are overwritten.)\n");
        // The one file setup removes: the card sp-restart makes ideas.txt with `:split ideas.txt`
        // and expects a new file (`[New]`, never saved), so one a tester saved on an earlier run
        // would spoil the next. No card keeps anything in it, and the project is the tool's own.
        // Its restart step relaunches, so this runs mid-card too: a file saved by then goes, and
        // an unsaved one was never on disk.
        Files.deleteIfExists(alpha.resolve("ideas.txt"));
        // Highlights in the window that come and go while you compose on the `:` line, with a
        // redraw each time (Neovim redraws no window by itself while its command line is open), so
        // that the text is redrawn meanwhile, as a timer that redraws would: the card ime-compose
        // checks that the input method's list stays at the line's cursor. Written every time, as
        // float-prompt.lua.
        Files.writeString(alpha.resolve("blink.lua"), """
                -- Highlights the words "alp..." in this window every half second, for the manual
                -- check ime-compose (docs/MANUAL_CHECKS.md): :source blink.lua starts it, sourcing
                -- it again stops it, and it stops by itself after five minutes (with a message) or
                -- when the window goes. Each change is redrawn at once: while the command line is
                -- open, Neovim redraws no window by itself.
                -- (ManualChecks.java setup writes this file; edits are overwritten.)
                local state = _G.n4e_blink
                if state then
                  state.stop()
                  return
                end
                local win = vim.api.nvim_get_current_win()
                local timer = vim.uv.new_timer()
                local match
                local ticks = 0
                state = {}
                function state.stop()
                  if not timer:is_closing() then
                    timer:stop()
                    timer:close()
                  end
                  if match and vim.api.nvim_win_is_valid(win) then
                    pcall(vim.fn.matchdelete, match, win)
                  end
                  match = nil
                  if _G.n4e_blink == state then
                    _G.n4e_blink = nil -- not a newer run's, started after this one was stopped
                  end
                end
                _G.n4e_blink = state
                timer:start(500, 500, vim.schedule_wrap(function()
                  ticks = ticks + 1
                  -- One check every tick passes: stopped meanwhile, the window gone, or five minutes up.
                  if _G.n4e_blink ~= state or not vim.api.nvim_win_is_valid(win) then
                    state.stop()
                    return
                  end
                  if ticks > 600 then
                    state.stop()
                    vim.notify('blink.lua: stopped after five minutes')
                    return
                  end
                  if match then
                    pcall(vim.fn.matchdelete, match, win)
                    match = nil
                  else
                    match = vim.fn.matchadd('Search', [[\\<alp\\w*]], 10, -1, { window = win })
                  end
                  vim.cmd.redraw()
                end))
                """);
    }

    private static void write(Path file, String text) throws IOException {
        if (!Files.exists(file)) {
            Files.writeString(file, text);
        }
    }

    private static void launch(List<Card> cards, Options options) throws IOException, InterruptedException {
        Card card = cards.stream().filter(c -> c.id().equals(options.card())).findFirst()
                .orElseGet(() -> {
                    fail(options.card() == null ? "launch needs a card's id (see list)" : "no card " + options.card());
                    return null;
                });
        if (card.launch().equals("none")) {
            System.out.println(card.id() + " needs no Eclipse: see its steps in " + CHECKLIST + ".");
            return;
        }
        String here = currentPlatform();
        if (!card.on().contains("any") && !card.on().contains(here)) {
            fail(card.id() + " is a check for " + String.join(", ", card.on()) + ", not " + here);
        }
        if (options.proxy() && !card.launch().equals("new")) {
            fail("--proxy and --proxy-port are for a card that starts a new Eclipse (mp-setup), not " + card.id());
        }
        if (card.launch().equals("new")) {
            launchNew(card, options); // no setup: the card needs none of its files, and the root may be refused
            return;
        }
        Path root = options.root();
        setup(root); // every time: it adds what is missing, such as a file a newer card needs (javadoc of setup)

        Path xdg = root.resolve("xdg");
        Path workspace = root.resolve(options.workspace());
        String eclipse = null;
        for (Step step : plan(card.launch(), isNotEmpty(xdg), options.ownEclipse())) {
            switch (step) {
                case REFUSE -> ChecksEclipse.source(EclipseCopy.program(yours(options)));
                case WORKSPACE_FREE -> {
                    if (EclipseCopy.inUse(workspace)) {
                        // Eclipse would only say "workspace in use"; say it here, before anything changes.
                        fail("an Eclipse already runs in " + workspace + "; close it, or use --workspace ws2");
                    }
                }
                case ASK_TO_EMPTY_XDG -> {
                    if (!options.yes() && !confirm("Empty " + xdg + " (the checks' own plug-in folder) for a fresh start?")) {
                        fail("stopped; nothing was changed (--yes answers yes)");
                    }
                }
                case NONE_RUNNING -> ChecksEclipse.refuseWhileRunning(root);
                case EMPTY_XDG -> {
                    try {
                        deleteContents(xdg);
                    } catch (UncheckedIOException e) {
                        // Typically Windows: a Neovim from an earlier launch still runs from the folder.
                        fail("could not empty " + xdg + " (" + e.getCause().getMessage() + "). Close the Eclipse that"
                                + " uses it (and its Neovim), then launch again; the folder may be partly emptied.");
                    }
                }
                case PREPARE_COPY -> eclipse = ChecksEclipse.prepare(root, EclipseCopy.program(yours(options)),
                        options.zip(), options.yes()).toString();
                case START -> start(card, root, workspace, xdg, eclipse != null ? eclipse : yours(options));
            }
        }
    }

    /**
     * The steps of {@code launch}, in order. The order is the point: nothing that changes what a
     * running checks' Eclipse uses ({@code xdg}, where its Neovim may run, or the copy) comes before
     * the check that none runs, and nothing is emptied for an Eclipse that is then refused: REFUSE
     * ({@link ChecksEclipse#source}) comes first whenever a copy is made. Example: a {@code fresh}
     * card with a filled {@code xdg} is REFUSE, WORKSPACE_FREE, ASK_TO_EMPTY_XDG, NONE_RUNNING,
     * EMPTY_XDG, PREPARE_COPY, START. (PREPARE_COPY checks again that none runs before it changes
     * the copy, as it may come with nothing emptied before it, and reads the source afresh.)
     */
    enum Step { REFUSE, WORKSPACE_FREE, ASK_TO_EMPTY_XDG, NONE_RUNNING, EMPTY_XDG, PREPARE_COPY, START }

    /** Testable core of {@code launch}: its steps for a card's {@code Launch} kind. */
    static List<Step> plan(String launch, boolean xdgFilled, boolean ownEclipse) {
        List<Step> steps = new ArrayList<>(ownEclipse ? List.of() : List.of(Step.REFUSE));
        steps.add(Step.WORKSPACE_FREE);
        if (launch.equals("fresh") && xdgFilled) {
            steps.addAll(List.of(Step.ASK_TO_EMPTY_XDG, Step.NONE_RUNNING, Step.EMPTY_XDG));
        }
        if (!ownEclipse) {
            steps.add(Step.PREPARE_COPY);
        }
        steps.add(Step.START);
        return steps;
    }

    private static String yours(Options options) {
        return options.eclipse() != null ? options.eclipse() : EclipseCopy.defaultEclipse();
    }

    /**
     * The {@code new} launch ({@link NewEclipse}): a fresh copy of your Eclipse made a new user's
     * Eclipse, its own empty plug-in folder and workspace. The order is the point, as in
     * {@link #plan}, and is {@link NewEclipse#STEPS}: what is refused is refused before anything
     * changes, nothing is emptied while an Eclipse runs in its workspace (asked again after the
     * question), and the copy starts only once {@link NewEclipse#readiness} finds nothing of the
     * plug-in in it.
     */
    private static void launchNew(Card card, Options options) throws IOException, InterruptedException {
        if (options.zip() != null || options.ownEclipse() || !options.workspace().equals("ws1")) {
            fail(card.id() + " starts a fresh copy of your Eclipse in " + NewEclipse.WORKSPACE
                    + ": --zip, --own-eclipse and --workspace are for the checks' Eclipse");
        }
        // Real, as NewEclipse.refusal compares real paths; the root may not exist yet, and is made
        // only after the refusal, so that a root inside your Eclipse is refused before it is written.
        Path root = NewEclipse.realPath(options.root());
        Path program = EclipseCopy.program(yours(options)).toRealPath();
        Path installation = EclipseCopy.installation(program);
        Path workspace = root.resolve(NewEclipse.WORKSPACE);
        List<Path> folders = NewEclipse.FOLDERS.stream().map(root::resolve).toList();
        Path log = root.resolve("director-mp.log");
        Path copy = null;
        Path director = null;
        for (NewEclipse.Step step : NewEclipse.STEPS) {
            switch (step) {
                case REFUSE -> {
                    NewEclipse.refusal(installation, root).ifPresent(ManualChecksTool::fail);
                    EclipseCopy.notSelfContained(installation).ifPresent(ManualChecksTool::fail);
                    for (Path folder : folders) {
                        NewEclipse.folderRefusal(folder).ifPresent(ManualChecksTool::fail);
                    }
                }
                case WORKSPACE_FREE, WORKSPACE_STILL_FREE -> {
                    Files.createDirectories(root);
                    if (EclipseCopy.inUse(workspace)) {
                        fail("an Eclipse runs in " + workspace + "; close it, then launch again");
                    }
                }
                case ASK_TO_EMPTY -> {
                    boolean filled = false;
                    for (Path folder : folders) {
                        filled |= isNotEmpty(folder);
                    }
                    if (filled && !options.yes() && !confirm("Empty " + String.join(", ", NewEclipse.FOLDERS) + " under "
                            + root + " (the last " + card.id() + " run's Eclipse, plug-in folder and workspace)?")) {
                        fail("stopped; nothing was changed (--yes answers yes)");
                    }
                }
                case EMPTY -> {
                    for (Path folder : folders) {
                        emptyOrFail(folder);
                    }
                    Files.deleteIfExists(log);
                }
                case COPY -> {
                    copy = NewEclipse.copy(installation, root.resolve(NewEclipse.COPY));
                    director = EclipseCopy.director(NewEclipse.programInCopy(installation, program, copy));
                }
                case MAKE_NEW -> {
                    // InstallCheck's own steps, on this copy: the plug-in uninstalled, p2's trust and license choices dropped.
                    System.out.println("Making the copy a new user's Eclipse (p2's director, output in " + log + "):");
                    // dropins/ and links/ out first, so no director run reads what they name.
                    NewEclipse.newUserState(copy, options.proxy(), options.proxyPort());
                    InstallCheckTool.forgetTrust(director, copy.resolve(EclipseCopy.inner(copy)), log);
                }
                case READY -> {
                    List<String> list = new ArrayList<>(List.of(director.toString()));
                    list.addAll(InstallCheckTool.DIRECTOR);
                    list.addAll(List.of("-listInstalledRoots", "-data", "@none"));
                    String roots = EclipseCopy.run(list, log);
                    NewEclipse.readiness(roots, copy.resolve(EclipseCopy.inner(copy)))
                            .ifPresent(why -> fail(why + "; the copy is not started (" + log + ")"));
                }
                case START -> start(card, root, workspace, root.resolve(NewEclipse.XDG),
                        NewEclipse.programInCopy(installation, program, copy).toString());
            }
        }
    }

    /** Empties {@code folder} (making it if missing), or stops with what to close. */
    private static void emptyOrFail(Path folder) throws IOException {
        try {
            if (Files.isDirectory(folder)) {
                deleteContents(folder);
            }
            Files.createDirectories(folder);
        } catch (UncheckedIOException e) {
            fail("could not empty " + folder + " (" + e.getCause().getMessage() + "). Close whatever still uses"
                    + " a file there (a Neovim the last run started), then launch again.");
        }
    }

    /** Starts {@code eclipse} on the card's workspace, its output in a log under the root. */
    private static void start(Card card, Path root, Path workspace, Path xdg, String eclipse) {
        List<String> command = List.of(eclipse, "-data", workspace.toString());
        // Eclipse's working folder is the root, not the repository: a JVM crash file (hs_err_pid*.log)
        // or anything else written by a relative path lands with the checks, not as an untracked file.
        ProcessBuilder builder = new ProcessBuilder(command).directory(root.toFile());
        if (!card.launch().equals("normal")) {
            Shell.putEnv(builder.environment(), Map.of("XDG_DATA_HOME", xdg.toString()));
        }
        Path log = root.resolve("eclipse-" + card.id() + ".log");
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        try {
            builder.start();
        } catch (IOException e) {
            fail("could not start " + eclipse + " (" + e.getMessage() + "); name it with --eclipse or the ECLIPSE environment variable");
        }
        System.out.println("Started for " + card.id() + ": " + Shell.display(command)
                + (card.launch().equals("normal") ? "" : "\n  with XDG_DATA_HOME=" + xdg)
                + "\n  output in " + log + "\nSteps: " + CHECKLIST + ", " + card.id() + ".");
    }

    // ---- The checks' own Eclipse ----

    /**
     * The checks' own Eclipse: a copy of yours under {@code <root>/eclipse}, with the update site ZIP
     * just built installed into it, so {@code launch} always runs the version under test without
     * <i>Help &gt; Install New Software</i> by hand, and your own Eclipse is never changed.
     *
     * <h2>A copy, made cheap with hard links</h2>
     * The copy and the director are {@link EclipseCopy}'s, shared with {@code InstallCheck}; why a
     * hard-linked copy is safe and costs little is explained there.
     *
     * <h2>Installed with p2's director</h2>
     * The director ({@code -application org.eclipse.equinox.p2.director}) is <i>Install New
     * Software</i> without a window: it resolves the feature against the copy's own p2 profile, so a
     * dependency the plug-in needs and the Eclipse lacks fails here as it would for a user. A ZIP already installed (same SHA-256, kept in
     * {@code <root>/eclipse-copy.properties}) is not installed again. A new one replaces the old
     * feature in one step ({@code -uninstallIU} and {@code -installIU} together), as a newer build
     * of the same bundle could not sit beside it. Whether the copy has the feature at all is asked
     * once ({@code -listInstalledRoots}, a second Eclipse start), after a new copy: your Eclipse may
     * have it installed, and the copy then too. After that the state file remembers it.
     */
    static final class ChecksEclipse {

        /** Where {@code ./mvnw verify} leaves the update site ZIP, from the repository's root. */
        static final Path SITE_TARGET = Path.of("releng", "io.github.jm6cnddxbwftaks.neovim4eclipse.updatesite", "target");

        private static final String STATE = "eclipse-copy.properties";

        /**
         * The command that builds the update site ZIP, as typed in a POSIX shell, the only kind the
         * tool runs from ({@code Shell.requireSupportedShell}); in Git Bash on Windows {@code ./mvnw}
         * works too, where {@code .\mvnw.cmd} would lose its backslash.
         */
        static final String BUILD = "./mvnw verify -DskipTests";

        private ChecksEclipse() {
        }

        /**
         * The director's arguments that install {@code zip}, after the program. Example:
         * {@code --launcher.suppressErrors -nosplash -application org.eclipse.equinox.p2.director
         * -repository jar:file:///.../neovim4eclipse-0.2.1-SNAPSHOT.zip!/ -uninstallIU <feature>
         * -installIU <feature> -data @none}. {@code --launcher.suppressErrors} keeps a failed start
         * on the terminal instead of in a dialog; {@code -data @none} gives it no workspace.
         */
        static List<String> installArguments(Path zip, boolean installed) {
            List<String> args = new ArrayList<>(List.of("--launcher.suppressErrors", "-nosplash", "-application",
                    "org.eclipse.equinox.p2.director", "-repository", "jar:" + zip.toUri() + "!/"));
            if (installed) {
                args.addAll(List.of("-uninstallIU", EclipseCopy.FEATURE));
            }
            args.addAll(List.of("-installIU", EclipseCopy.FEATURE, "-data", "@none"));
            return args;
        }

        /**
         * The installation of the Eclipse program {@code yours}, once it is found fit to copy: an
         * Eclipse ({@code eclipse.ini} and {@code plugins/}), whose copy keeps to itself
         * ({@link EclipseCopy#notSelfContained}); else the launch stops. {@code launch} asks it
         * as its first step (REFUSE), so that nothing (not even the checks' {@code xdg}) is emptied for
         * an Eclipse that is then refused; {@link #prepare} asks again before it copies.
         */
        static Path source(Path yours) throws IOException {
            Path source = EclipseCopy.installation(yours.toRealPath());
            if (!EclipseCopy.isEclipse(source)) {
                fail(source + " (the folder of " + yours + ") is not an Eclipse installation: no eclipse.ini and"
                        + " plugins/ there. Name the eclipse program itself with --eclipse or the ECLIPSE environment variable, not a"
                        + " script that starts it");
            }
            EclipseCopy.notSelfContained(source).ifPresent(ManualChecksTool::fail);
            return source;
        }

        /**
         * Makes or refreshes the copy of the Eclipse {@code yours} starts and installs the ZIP into it;
         * returns the copy's program, which {@code launch} starts. Then checks that the copy starts
         * one build of the plug-in ({@link #buildsProblem}); if not, offers to make the copy anew,
         * and stops if it still does not.
         *
         * <h2>Why the check</h2>
         * The copy is kept from launch to launch, and each new build replaces the last in one director
         * run. Once, p2 removed a build from its profile but its line stayed in the copy's
         * {@code bundles.info}, the list of bundles Eclipse starts: from then on every start loaded
         * that old build beside the new one, the newest won, and the Error Log got "Another singleton
         * bundle selected" at each start, for a month. The check reads the file Eclipse itself reads
         * at start, after every launch's install (or none), so whatever the cause it is caught at the
         * next launch. Making the copy anew is the cure, not editing {@code bundles.info}: that file is
         * p2's, and a copy p2 has lost track of may hold more than one stale line. Your Eclipse is read
         * first: a new copy takes its {@code bundles.info}, so if that starts more than one build too,
         * nothing is deleted and the launch stops, naming it.
         *
         * @param zip the update site ZIP, or {@code null} for the newest in {@link #SITE_TARGET}
         */
        static Path prepare(Path root, Path yours, Path zip, boolean yes) throws IOException, InterruptedException {
            Path program = install(root, yours, zip, yes);
            Path source = source(yours);
            Path copy = root.resolve("eclipse").resolve(source.getFileName().toString());
            Optional<String> problem = buildsProblem(copy);
            if (problem.isEmpty()) {
                return program;
            }
            // A new copy takes configuration/ from your Eclipse: if that already starts more than one
            // build, making it anew cannot help, so nothing is deleted.
            Path yourBundles = source.resolve(EclipseCopy.inner(source)).resolve(NewEclipse.BUNDLES);
            if (Files.isRegularFile(yourBundles)
                    && plugInBuilds(Files.readAllLines(yourBundles, StandardCharsets.UTF_8)).size() > 1) {
                fail("the checks' Eclipse " + problem.get() + ", and so does your Eclipse, which every copy is made from ("
                        + yourBundles + "): remove the old build there (Help > About Eclipse > Installation Details), then"
                        + " launch again");
            }
            refuseWhileRunning(root);
            if (!yes && !confirm("The checks' Eclipse " + problem.get() + ". Empty " + root.resolve("eclipse")
                    + ", make the copy anew from your Eclipse and install the build again?")) {
                fail("stopped: the checks' Eclipse " + problem.get() + " (--yes makes it anew)");
            }
            if (yes) { // the question said why; --yes asks none, so say it here
                System.out.println("The checks' Eclipse " + problem.get() + ". Making it anew from your Eclipse.");
            }
            try {
                deleteContents(root.resolve("eclipse")); // links and copies only: your Eclipse keeps its files
            } catch (UncheckedIOException e) {
                fail("could not empty " + root.resolve("eclipse") + " (" + e.getCause().getMessage() + "). Close whatever"
                        + " still uses a file there, then launch again; the old copy may be partly deleted.");
            }
            Files.deleteIfExists(root.resolve(STATE)); // a new copy: nothing of the old one's installs holds
            program = install(root, yours, zip, yes);
            problem = buildsProblem(copy);
            if (problem.isPresent()) {
                fail("the checks' Eclipse " + problem.get() + ", even made anew (" + copy + ")");
            }
            return program;
        }

        /**
         * Why the copy at {@code copy} does not start exactly one build of the plug-in, or empty:
         * read from its {@code bundles.info} ({@link #bundlesProblem}).
         */
        static Optional<String> buildsProblem(Path copy) throws IOException {
            Path bundles = copy.resolve(EclipseCopy.inner(copy)).resolve(NewEclipse.BUNDLES);
            if (!Files.isRegularFile(bundles)) {
                return Optional.of("has no " + NewEclipse.BUNDLES + ", the list of the bundles it starts");
            }
            return bundlesProblem(Files.readAllLines(bundles, StandardCharsets.UTF_8));
        }

        /**
         * Why the lines of a {@code bundles.info} do not start exactly one build of the plug-in's
         * bundle, or empty. A line is {@code name,version,location,startLevel,autoStart}; {@code #}
         * starts a comment. Only the bundle's own name counts, not the feature's or another
         * bundle's that begins with it. Example:
         * <pre>
         * io.github.jm6cnddxbwftaks.neovim4eclipse,0.3.8.202612050907,plugins/...0.3.8.202612050907.jar,4,false
         * io.github.jm6cnddxbwftaks.neovim4eclipse,0.2.1.202611052019,plugins/...0.2.1.202611052019.jar,4,false
         * </pre>
         * is "starts 2 builds of the plug-in (0.3.8.202612050907, 0.2.1.202611052019) ...".
         */
        static Optional<String> bundlesProblem(List<String> lines) {
            List<String> builds = plugInBuilds(lines);
            if (builds.size() == 1) {
                return Optional.empty();
            }
            if (builds.isEmpty()) {
                return Optional.of("starts no build of the plug-in after the install");
            }
            return Optional.of("starts " + builds.size() + " builds of the plug-in (" + String.join(", ", builds)
                    + "): Eclipse runs the newest and logs an error for each other at every start");
        }

        /** The versions of the plug-in's bundle that the lines of a {@code bundles.info} start, in order. */
        static List<String> plugInBuilds(List<String> lines) {
            return lines.stream().filter(l -> !l.startsWith("#")).map(l -> l.split(",", 3))
                    .filter(f -> f.length >= 2 && f[0].strip().equals(NewEclipse.PLUGIN)).map(f -> f[1].strip()).toList();
        }

        /** {@link #prepare} without its check: makes or refreshes the copy, installs the ZIP. */
        private static Path install(Path root, Path yours, Path zip, boolean yes) throws IOException, InterruptedException {
            Path real = yours.toRealPath();
            Path source = source(yours); // before anything is deleted
            Path copies = root.resolve("eclipse");
            Path copy = copies.resolve(source.getFileName().toString());
            Path stateFile = root.resolve(STATE);
            Properties state = new Properties();
            if (Files.isRegularFile(stateFile)) {
                try (var in = Files.newBufferedReader(stateFile)) {
                    state.load(in);
                }
            }
            if (!source.toString().equals(state.getProperty("source")) || !Files.isDirectory(copy)) {
                if (isNotEmpty(copies)) {
                    if (!yes && !confirm("Replace the checks' Eclipse in " + copies + " (a copy of "
                            + state.getProperty("source", "another Eclipse") + ") with a copy of " + source + "?")) {
                        fail("stopped; nothing was changed (--yes answers yes, --own-eclipse starts yours as it is)");
                    }
                    refuseWhileRunning(root);
                    try {
                        deleteContents(copies); // links and copies only: your Eclipse keeps its files
                    } catch (UncheckedIOException e) {
                        fail("could not empty " + copies + " (" + e.getCause().getMessage() + "). Close whatever"
                                + " still uses a file there, then launch again; the old copy may be partly deleted.");
                    }
                }
                System.out.println("Copying " + source + " to " + copy + " ...");
                long[] counts = EclipseCopy.copyTree(source, copy, EclipseCopy.inner(source));
                System.out.println("  " + counts[0] + " files linked, " + counts[1] + " copied ("
                        + counts[2] / (1024 * 1024) + " MB of new space)");
                state.clear();
                state.setProperty("source", source.toString());
                save(state, stateFile);
            }
            Path program = copy.resolve(source.relativize(real).toString());
            Path site = zip != null ? zip : newestZip();
            warnIfStale(site);
            String sum = sha256(site);
            if (sum.equals(state.getProperty("zip"))) {
                System.out.println("The checks' Eclipse already has " + site.getFileName() + ".");
                return program;
            }
            refuseWhileRunning(root);
            Path director = EclipseCopy.director(program);
            Path log = root.resolve("director.log"); // this install's director runs, each appended
            Files.deleteIfExists(log);
            List<String> list = new ArrayList<>(List.of(director.toString(), "--launcher.suppressErrors", "-nosplash",
                    "-application", "org.eclipse.equinox.p2.director", "-listInstalledRoots", "-data", "@none"));
            // Asked only after a new copy, which may have the feature from your Eclipse; then remembered.
            String known = state.getProperty("installed");
            boolean installed = known != null ? known.equals("true") : EclipseCopy.installedVersion(EclipseCopy.run(list, log)).isPresent();
            List<String> install = new ArrayList<>(List.of(director.toString()));
            install.addAll(installArguments(site, installed));
            String output = EclipseCopy.run(install, log);
            if (!output.contains("Operation completed")) {
                state.remove("installed"); // ask again next time: the failure may have been a wrong guess
                save(state, stateFile);
                fail("installing " + site + " into " + copy + " failed:\n" + output + "\n(output in " + log + ")");
            }
            System.out.println("Installed " + site.getFileName() + " into the checks' Eclipse"
                    + (installed ? ", replacing the build it had" : "") + ".");
            state.setProperty("zip", sum);
            state.setProperty("installed", "true");
            save(state, stateFile);
            return program;
        }

        /**
         * Stops when an Eclipse started by {@code launch} still runs in any workspace under the root:
         * p2 must not change an installation in use, nor may its files be deleted, and a Neovim it
         * started may run from the {@code xdg} folder a {@code fresh} card empties (on macOS and
         * Linux that delete succeeds under the running program's feet).
         */
        static void refuseWhileRunning(Path root) throws IOException {
            if (!Files.isDirectory(root)) {
                return;
            }
            try (Stream<Path> folders = Files.list(root)) {
                for (Path workspace : folders.filter(Files::isDirectory).toList()) {
                    if (EclipseCopy.inUse(workspace)) {
                        fail("an Eclipse still runs in " + workspace + "; close it, then launch again");
                    }
                }
            }
        }

        /** The newest {@code neovim4eclipse-*.zip} in {@link #SITE_TARGET}. */
        private static Path newestZip() throws IOException {
            if (Files.isDirectory(SITE_TARGET)) {
                try (Stream<Path> files = Files.list(SITE_TARGET)) {
                    Optional<Path> newest = files.filter(f -> f.getFileName().toString().matches("neovim4eclipse-.*\\.zip"))
                            .max(Comparator.comparing(f -> f.toFile().lastModified()));
                    if (newest.isPresent()) {
                        return newest.get().toAbsolutePath();
                    }
                }
            }
            fail("no update site ZIP in " + SITE_TARGET + ": build it with " + BUILD + " (or name one with --zip)");
            return null;
        }

        /**
         * Warns when the ZIP may not hold the code under test: a file of the plug-in or the feature
         * changed after it was built. The files are what git knows there, committed or not, minus what
         * it ignores (such as {@code target/}): {@code git ls-files --cached --others --exclude-standard}.
         * File times, not commit times, are compared, since a rebase moves commit times forward and an
         * amend can keep them back, while an edit or a checkout always sets the file's time. A warning,
         * not a stop: a card about something else can run on an older build.
         */
        private static void warnIfStale(Path zip) throws IOException, InterruptedException {
            List<Path> files = git("ls-files", "--cached", "--others", "--exclude-standard", "--", "plugins", "features")
                    .lines().filter(l -> !l.isBlank()).map(Path::of).toList();
            Optional<Path> newer = newerThan(Files.getLastModifiedTime(zip).toMillis(), files);
            newer.ifPresent(file -> System.out.println("Warning: " + zip.getFileName() + " may not hold the code"
                    + " under test (" + file + " changed after it was built). Rebuild it with " + BUILD + "."));
        }

        /** The first of {@code files} changed after {@code built} (milliseconds), if any; missing files are skipped. */
        static Optional<Path> newerThan(long built, List<Path> files) throws IOException {
            for (Path file : files) {
                if (Files.isRegularFile(file) && Files.getLastModifiedTime(file).toMillis() > built) {
                    return Optional.of(file);
                }
            }
            return Optional.empty();
        }

        private static String sha256(Path file) throws IOException {
            try {
                return java.util.HexFormat.of().formatHex(
                        java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException("every JDK has SHA-256", e);
            }
        }

        private static void save(Properties state, Path file) throws IOException {
            try (var out = Files.newBufferedWriter(file)) {
                state.store(out, "The checks' Eclipse copy (ManualChecks launch): its source and the ZIP installed");
            }
        }
    }

    /** This machine as an {@code On:} word: linux, macos or windows. */
    static String currentPlatform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        return os.startsWith("mac") ? "macos" : os.startsWith("windows") ? "windows" : "linux";
    }

    private static boolean isNotEmpty(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return false;
        }
        try (Stream<Path> entries = Files.list(folder)) {
            return entries.findAny().isPresent();
        }
    }

    private static void deleteContents(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            paths.sorted(Comparator.reverseOrder()).filter(p -> !p.equals(folder)).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }

    /** Asks y/N on the terminal; without one, says no (a script or an AI gets the --yes hint). */
    private static boolean confirm(String question) {
        if (System.console() == null) {
            System.out.println(question + " (no terminal to ask on)");
            return false;
        }
        String answer = System.console().readLine("%s [y/N] ", question);
        return answer != null && answer.trim().equalsIgnoreCase("y");
    }

    private static void fail(String message) {
        System.err.println("ManualChecks: " + message);
        System.exit(1);
    }
}
