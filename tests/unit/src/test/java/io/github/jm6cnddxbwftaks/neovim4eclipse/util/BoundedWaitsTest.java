// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.RepositoryFiles;

/**
 * Every wait in the Java tests ends: it waits for a state with {@code TestWait}'s limit, or says on its own line why
 * it has none.
 *
 * <p><b>Why.</b> A test that waits without a limit for something that never comes ({@code process.waitFor()},
 * {@code thread.join()}, {@code latch.await()}, a {@code Display.sleep()} nothing wakes) does not fail: it hangs the
 * whole run, on CI until the job's own time limit, with no word of which test it was. And a test that sleeps for a
 * fixed time either waits longer than it needs or, on a loaded machine, not long enough (CONTRIBUTING.md, "Tests on a
 * loaded machine"). The waits that do it right are few and shared: {@code TestWait.until}, {@code await},
 * {@code join}, {@code get} and {@code ran} (the test modules' {@code shared/}), {@code EventLoop.until} on the UI
 * thread ({@code shared-swt/}), and the UI tests' {@code UiTestSupport.waitUntil} and {@code settle}.
 *
 * <p><b>How.</b> Every Java source under {@code tests/} (git's list, {@link RepositoryFiles}) is parsed by javac's
 * own parser (the JDK's {@code com.sun.source} API, no types resolved), so what is code, a comment, a string or a
 * text block is what the compiler says, and a call is a call however it is spread over lines. A program a test writes
 * for a child process, or Lua it sends Neovim, is a string, and may sleep as it likes. These are refused:
 * <ul>
 * <li>a call with no limit that can block: {@code join()}, {@code waitFor()}, {@code await()} (but
 * {@code ProcessorProbe.await()}, which has one), {@code wait()} and their uninterruptible kinds, and
 * {@code join(0)}, {@code wait(0)} and their {@code (0, 0)}, which wait for ever too;</li>
 * <li>{@code get()} or {@code join()} on a name the same file declares as a future (also with {@code var} and a
 * {@code new} or {@code *Async} call after it), or right on a call whose name ends in {@code Async}; a method
 * reference to a future's, a thread's, a process's, a job's or a latch's blocking call
 * ({@code CompletableFuture::join}, {@code answer::get}); {@code take()}, {@code put(...)} and {@code acquire()} on a
 * name declared as a blocking queue or a semaphore. A receiver is read by its last name: {@code this.answer} and
 * {@code obj.answer} are {@code answer}, {@code java.lang.Thread} is {@code Thread};</li>
 * <li>{@code Thread.sleep}, {@code TimeUnit.X.sleep}, {@code LockSupport.park}, a {@code sleep} or {@code park}
 * imported statically from them, and {@code Display.sleep()}, outside the files of the shared waits
 * ({@link #WAIT_HELPERS}).</li>
 * </ul>
 * A call whose name stands on a line that holds {@code // waits: <why>} is accepted: the few waits that must have no
 * limit, or must sleep, say why there (example: {@code TestWait.hold}, which keeps Neovim's input thread busy until
 * the test lets it go). Without types, the checks read names: a future that a method of another file returns, called
 * {@code answer.get()} here, is not seen, and {@code document.get()} is not refused. Nor does the check see a read of
 * a process's output on the test's thread ({@code readAllBytes()}): {@code TestWait.ran} is the way. A source javac
 * cannot parse fails the check, since a part of it would go unread.
 */
class BoundedWaitsTest {

    /** The files of the shared waits, which may sleep between their looks at the condition. */
    static final Set<String> WAIT_HELPERS = Set.of(
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/TestWait.java",
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/shared-swt/io/github/jm6cnddxbwftaks/neovim4eclipse/testing/EventLoop.java",
            "tests/io.github.jm6cnddxbwftaks.neovim4eclipse.tests/src/io/github/jm6cnddxbwftaks/neovim4eclipse/editor/UiTestSupport.java");

    /** What a line says to keep a wait without a limit. */
    static final String WAITS = "// waits:";

    /** Calls that block until something happens when given no argument. */
    private static final Set<String> NO_LIMIT = Set.of("join", "waitFor", "wait", "await", "awaitUninterruptibly",
            "acquireUninterruptibly");

    /** The type names whose declared variables are futures. */
    private static final Pattern FUTURE_TYPE = Pattern.compile("\\w*Future|FutureTask");

    /** The type names whose declared variables block in take(), put(...) and acquire(). */
    private static final Pattern BLOCKING_TYPE = Pattern.compile(
            "\\w*Blocking(?:Queue|Deque)|SynchronousQueue|LinkedTransferQueue|TransferQueue|Semaphore");

    /** The types whose blocking calls a method reference may name ({@code Thread::join}). */
    private static final Pattern BLOCKING_REFERENCE_TYPE = Pattern.compile(
            "\\w*Future|FutureTask|Thread|Process|Job|CountDownLatch");

    @Test
    void everyWaitInTheTestsHasALimitOrSaysWhyNot() throws IOException {
        Path root = repoRoot();
        Map<String, String> sources = new LinkedHashMap<>();
        for (String file : testSources(root)) {
            sources.put(file, Files.readString(root.resolve(file), StandardCharsets.UTF_8));
        }
        assertEquals(List.of(), waitsIn(sources), "a wait without a limit hangs the run when what it waits for never"
                + " comes, and a sleep guesses at the machine's speed: wait for a state with TestWait (until, await,"
                + " join, get, ran), EventLoop.until on the UI thread or UiTestSupport.waitUntil; a wait that must"
                + " have no limit says why on its line, after " + WAITS + " (BoundedWaitsTest)");
    }

    /** The refused waits of one source, as {@code file:line: text}. */
    static List<String> waitsIn(String file, String source) {
        return waitsIn(Map.of(file, source));
    }

    /**
     * The refused waits of {@code sources} (file name to text), as {@code file:line: text}, in the order given and by
     * line.
     *
     * @throws AssertionError when javac cannot parse one of them
     */
    static List<String> waitsIn(Map<String, String> sources) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new AssertionError("no Java compiler here (module jdk.compiler): run the tests with a JDK, not a JRE");
        }
        List<Source> units = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
        Map<URI, Source> byUri = new HashMap<>(); // javac hands its own wrapper of each back, with the same URI
        units.forEach(u -> byUri.put(u.toUri(), u));
        DiagnosticCollector<JavaFileObject> problems = new DiagnosticCollector<>();
        JavacTask task = (JavacTask) javac.getTask(null, null, problems, List.of("-proc:none"), null, units);
        Iterable<? extends CompilationUnitTree> trees;
        try {
            trees = task.parse();
        } catch (IOException e) {
            throw new AssertionError("could not read the sources", e);
        }
        List<String> errors = problems.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> (d.getSource() != null && byUri.containsKey(d.getSource().toUri())
                        ? byUri.get(d.getSource().toUri()).file : "javac") + ":" + d.getLineNumber() + ": "
                        + d.getMessage(null))
                .toList();
        if (!errors.isEmpty()) {
            throw new AssertionError("javac cannot parse, so part would go unread: " + errors);
        }
        SourcePositions positions = Trees.instance(task).getSourcePositions();
        List<String> found = new ArrayList<>();
        for (CompilationUnitTree unit : trees) {
            Source source = byUri.get(unit.getSourceFile().toUri());
            Map<Integer, String> lines = new TreeMap<>(); // by line, each line once
            new Waits(unit, positions, !WAIT_HELPERS.contains(source.file), (line, tree) -> {
                String text = source.lines[line - 1];
                if (!text.contains(WAITS)) {
                    lines.put(line, source.file + ":" + line + ": " + text.strip());
                }
            }).scanAll();
            found.addAll(lines.values());
        }
        return found;
    }

    /** What {@link Waits} reports: a refused call, by the line of its name. */
    @FunctionalInterface
    private interface Refusal {
        void at(int line, Tree call);
    }

    /** One source's refused waits, found by walking its tree. */
    private static final class Waits extends TreeScanner<Void, Void> {
        private final CompilationUnitTree unit;
        private final SourcePositions positions;
        private final boolean sleepsRefused;
        private final Refusal refusal;
        private final Set<String> futures = new HashSet<>();
        private final Set<String> blocking = new HashSet<>();
        private final Set<String> sleepsImported = new HashSet<>();

        Waits(CompilationUnitTree unit, SourcePositions positions, boolean sleepsRefused, Refusal refusal) {
            this.unit = unit;
            this.positions = positions;
            this.sleepsRefused = sleepsRefused;
            this.refusal = refusal;
        }

        /** Two walks: the declared names first (a field may be declared below its use), then the calls. */
        void scanAll() {
            new TreeScanner<Void, Void>() {
                @Override
                public Void visitVariable(VariableTree node, Void unused) {
                    String type = node.getType() != null ? simpleName(node.getType()) : initializedType(node.getInitializer());
                    if (type != null && FUTURE_TYPE.matcher(type).matches()) {
                        futures.add(node.getName().toString());
                    } else if (type != null && BLOCKING_TYPE.matcher(type).matches()) {
                        blocking.add(node.getName().toString());
                    }
                    return super.visitVariable(node, unused);
                }

                @Override
                public Void visitImport(ImportTree node, Void unused) {
                    String name = node.getQualifiedIdentifier().toString();
                    if (node.isStatic() && name.matches("java\\.lang\\.Thread\\.(?:sleep|\\*)")) {
                        sleepsImported.add("sleep");
                    } else if (node.isStatic() && name.matches("java\\.util\\.concurrent\\.locks\\.LockSupport\\.(?:park\\w*|\\*)")) {
                        sleepsImported.add("park");
                    }
                    return super.visitImport(node, unused);
                }
            }.scan(unit, null);
            scan(unit, null);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
            ExpressionTree select = node.getMethodSelect();
            List<? extends ExpressionTree> args = node.getArguments();
            if (select instanceof MemberSelectTree member) {
                String name = member.getIdentifier().toString();
                ExpressionTree receiver = member.getExpression();
                if (refusedOn(receiver, name, args)) {
                    refusal.at(lineOfName(member), node);
                }
            } else if (select instanceof IdentifierTree identifier) {
                String name = identifier.getName().toString();
                boolean refused = name.equals("wait") && (args.isEmpty() || zeros(args))
                        || name.equals("join") && zeros(args)
                        || sleepsRefused && name.equals("sleep") && sleepsImported.contains("sleep")
                        || sleepsRefused && name.startsWith("park") && sleepsImported.contains("park");
                if (refused) {
                    refusal.at(lineOfName(identifier), node);
                }
            }
            return super.visitMethodInvocation(node, unused);
        }

        private boolean refusedOn(ExpressionTree receiver, String name, List<? extends ExpressionTree> args) {
            String on = lastName(receiver);
            if (NO_LIMIT.contains(name) && args.isEmpty()) {
                return !(name.equals("await") && "ProcessorProbe".equals(on));
            }
            if ((name.equals("join") || name.equals("wait")) && zeros(args)) {
                return true;
            }
            if ((name.equals("get") || name.equals("join")) && args.isEmpty()) {
                return on != null && futures.contains(on) || receiver instanceof MethodInvocationTree call && isAsync(call);
            }
            if (on != null && blocking.contains(on)) {
                return (name.equals("take") || name.equals("acquire")) && args.isEmpty() || name.equals("put") && args.size() == 1;
            }
            if (!sleepsRefused) {
                return false;
            }
            return name.equals("sleep") && ("Thread".equals(on) || isTimeUnit(receiver) || args.isEmpty())
                    || name.startsWith("park") && "LockSupport".equals(on);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree node, Void unused) {
            String name = node.getName().toString();
            String on = node.getQualifierExpression() instanceof ParameterizedTypeTree generic ? simpleName(generic)
                    : lastName(node.getQualifierExpression());
            boolean blockingCall = Set.of("get", "join", "waitFor", "await").contains(name);
            boolean refused = blockingCall && on != null && (BLOCKING_REFERENCE_TYPE.matcher(on).matches() || futures.contains(on))
                    || sleepsRefused && name.equals("sleep") && "Thread".equals(on);
            if (refused) {
                refusal.at(lineOfName(node), node); // the reference ends with the name
            }
            return super.visitMemberReference(node, unused);
        }

        /** The line of a call's or a reference's name, where the tree ends: in {@code a\n    .waitFor()}, the second. */
        private int lineOfName(ExpressionTree select) {
            long end = positions.getEndPosition(unit, select);
            return line(end >= 0 ? end : positions.getStartPosition(unit, select));
        }

        private int line(long position) {
            return (int) unit.getLineMap().getLineNumber(position);
        }
    }

    /** Whether {@code args} are one or two literal zeros: {@code join(0)}, {@code wait(0L, 0)}. */
    private static boolean zeros(List<? extends ExpressionTree> args) {
        return !args.isEmpty() && args.size() <= 2 && args.stream().allMatch(a -> a instanceof LiteralTree literal
                && literal.getValue() instanceof Number number && number.longValue() == 0);
    }

    private static boolean isAsync(MethodInvocationTree call) {
        ExpressionTree select = call.getMethodSelect();
        String name = select instanceof MemberSelectTree member ? member.getIdentifier().toString()
                : select instanceof IdentifierTree id ? id.getName().toString() : "";
        return name.endsWith("Async");
    }

    /** {@code TimeUnit.SECONDS} or {@code java.util.concurrent.TimeUnit.SECONDS}, as the receiver of {@code sleep}. */
    private static boolean isTimeUnit(ExpressionTree receiver) {
        return receiver instanceof MemberSelectTree member && "TimeUnit".equals(lastName(member.getExpression()));
    }

    /**
     * The last name of a receiver: {@code answer} for {@code answer}, {@code this.answer} and {@code obj.answer};
     * {@code Thread} for {@code java.lang.Thread}. {@code null} for anything else (a call, a {@code new}).
     */
    private static String lastName(ExpressionTree receiver) {
        return receiver instanceof IdentifierTree id ? id.getName().toString()
                : receiver instanceof MemberSelectTree member ? member.getIdentifier().toString() : null;
    }

    /** The type a {@code var} gets from its initializer, where the tree shows it: {@code new X<>()}, {@code fooAsync()}. */
    private static String initializedType(ExpressionTree initializer) {
        if (initializer instanceof NewClassTree created) {
            return simpleName(created.getIdentifier());
        }
        if (initializer instanceof MethodInvocationTree call && isAsync(call)) {
            return "CompletableFuture";
        }
        return null;
    }

    /** {@code java.util.concurrent.Future<String>} → {@code Future}. */
    private static String simpleName(Tree type) {
        Tree raw = type instanceof ParameterizedTypeTree generic ? generic.getType() : type;
        String name = raw.toString();
        return name.substring(name.lastIndexOf('.') + 1);
    }

    /** A source given as text, under its repository path. */
    private static final class Source extends SimpleJavaFileObject {
        final String file;
        final String text;
        final String[] lines;

        Source(String file, String text) {
            super(uri(file), Kind.SOURCE);
            this.file = file;
            this.text = text;
            this.lines = text.split("\r?\n", -1);
        }

        /** One URI per path, any character in it escaped: {@code a b/X.java} and {@code a_b/X.java} stay apart. */
        private static URI uri(String file) {
            try {
                return new URI("string", null, "/" + file, null);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(file, e);
            }
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return text;
        }
    }

    /** {@code statements} as the body of a method, on the same lines, so that line 1 is the first statement's. */
    private static String inAMethod(String statements) {
        return "class F { void m() throws Exception { " + statements + "\n} }\n";
    }

    private static List<String> waitsInStatements(String file, String statements) {
        return waitsIn(file, inAMethod(statements));
    }

    @Test
    void everySpellingOfAWaitWithoutALimitIsFound() {
        String source = """
                p.waitFor();
                new ProcessBuilder("git").start()
                        .waitFor();
                thread.join();
                latch.await();
                lock.wait();
                wait();
                job.join(); done.awaitUninterruptibly();
                thread.join(0);
                wait(0);
                thread.join(0, 0);
                lock.wait(0L, 0);
                """;
        assertEquals(List.of("F:1", "F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10", "F:11", "F:12"),
                lineNumbers(waitsInStatements("F", source)), "join(0), wait(0) and their (0, 0) wait for ever too");
    }

    @Test
    void aWaitWithALimitIsNot() {
        String source = """
                p.waitFor(TestWait.millis(), TimeUnit.MILLISECONDS);
                thread.join(TestWait.duration());
                latch.await(5, TimeUnit.SECONDS);
                future.get(TestWait.millis(), TimeUnit.MILLISECONDS);
                ProcessorProbe.await();
                ProcessorProbe
                        .await();
                String.join(", ", words);
                document.get();
                value.get();
                waitForAttach(editor, "a.txt");
                thread.join(1);
                """;
        assertEquals(List.of(), waitsInStatements("F", source));
    }

    @Test
    void aFuturesGetIsFoundByItsDeclaredName() {
        String source = """
                CompletableFuture<Map<String, List<Object>>> answer = new CompletableFuture<>();
                Future<?> run, other;
                answer.get();
                answer.join();
                run.get();
                Stream.of(answer).map(CompletableFuture::join);
                requests.forEach(answer::get);
                s.luaAsync("return 1", x -> { }).get();
                answer.getNow(null);
                answer.get(TestWait.millis(), TimeUnit.MILLISECONDS);
                var made = new CompletableFuture<String>();
                var queued = s.runAsync("work", () -> { });
                made.join(); queued.get();
                s.luaAsync(String.format("return %d", Math.max(1, 2))).join();
                """;
        assertEquals(List.of("F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:13", "F:14"),
                lineNumbers(waitsInStatements("F", source)), "a future's name (var too), a method reference to a"
                        + " future's join or get, and a get right on an *Async call, nested parentheses and all");
    }

    @Test
    void aFieldDeclaredBelowItsUseIsKnown() {
        String source = """
                class F {
                    void m() throws Exception {
                        pending.get();
                    }

                    private final CompletableFuture<String> pending = new CompletableFuture<>();
                }
                """;
        assertEquals(List.of("F:3"), lineNumbers(waitsIn("F", source)));
    }

    @Test
    void aQueueOrASemaphoreIsFoundByItsDeclaredName() {
        String source = """
                BlockingQueue<String> lines = new LinkedBlockingQueue<>();
                Semaphore permits = new Semaphore(1);
                lines.take();
                lines.put("x");
                permits.acquire();
                lines.poll(1, TimeUnit.SECONDS);
                edits.take();
                """;
        assertEquals(List.of("F:3", "F:4", "F:5"), lineNumbers(waitsInStatements("F", source)),
                "edits is no blocking queue here (UnpushedEdits.take() does not wait)");
    }

    @Test
    void sleepsAreFoundOutsideTheSharedWaits() {
        String source = """
                Thread.sleep(25);
                TimeUnit.MILLISECONDS.sleep(5);
                LockSupport.parkNanos(1000);
                display.sleep();
                Display.getDefault()
                        .sleep();
                list.forEach(Thread::sleep);
                """;
        assertEquals(List.of("F:1", "F:2", "F:3", "F:4", "F:6", "F:7"), lineNumbers(waitsInStatements("F", source)));
        assertEquals(List.of(), waitsInStatements(WAIT_HELPERS.iterator().next(), source), "the shared waits may sleep");
    }

    @Test
    void aQualifiedReceiverIsReadByItsLastName() {
        String source = """
                CompletableFuture<String> answer = new CompletableFuture<>();
                BlockingQueue<String> queue = new LinkedBlockingQueue<>();
                java.lang.Thread.sleep(5);
                java.util.concurrent.TimeUnit.SECONDS.sleep(1);
                java.util.concurrent.locks.LockSupport.park();
                this.answer.get();
                other.queue.take();
                Stream.of(t).forEach(java.lang.Thread::join);
                list.stream().map(java.util.concurrent.CompletableFuture::join);
                join(0);
                io.github.x.ProcessorProbe.await();
                Stream.of(answer)
                        .map(CompletableFuture::join);
                """;
        assertEquals(List.of("F:3", "F:4", "F:5", "F:6", "F:7", "F:8", "F:9", "F:10", "F:13"),
                lineNumbers(waitsInStatements("F", source)),
                "a qualified class or field, a qualified method reference (on the line of its name), and a bare join(0)");
    }

    @Test
    void twoPathsThatDifferOnlyInASpaceStayApart() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("a b/X.java", inAMethod("p.waitFor();"));
        sources.put("a_b/X.java", inAMethod("\np.waitFor();"));
        assertEquals(List.of("a b/X.java:1: class F { void m() throws Exception { p.waitFor();", "a_b/X.java:2: p.waitFor();"),
                waitsIn(sources));
    }

    @Test
    void aStaticallyImportedSleepIsFound() {
        String source = """
                import static java.lang.Thread.sleep;
                import static java.util.concurrent.locks.LockSupport.*;
                class F {
                    void m() throws Exception {
                        sleep(5);
                        parkNanos(5);
                    }
                }
                """;
        assertEquals(List.of("F:5", "F:6"), lineNumbers(waitsIn("F", source)));
        assertEquals(List.of(), waitsIn("F", source.replace("import static", "// import static")),
                "a sleep of the class's own is not refused");
    }

    @Test
    void aLineThatSaysWhyIsAcceptedAndStringsCommentsAndTextBlocksAreNotRead() {
        String q = "\"\"\""; // a text block's quotes, written so that this file stays one Java source
        String source = "release.await(); // waits: the test lets it go in a finally\n"
                + "// thread.join(); in a comment\n"
                + "/* Thread.sleep(5) */ String s = \"Thread.sleep(5); p.waitFor();\";\n"
                + "String program = " + q + "\n    Thread.sleep(30_000);\n    " + q + "; p.waitFor();\n"
                + "char c = '\\''; p.waitFor();\n"
                + "String quoted = " + q + "\n    \\" + q + " b /* c\n    " + q + "; p.waitFor();\n"
                + "thread.join(); // */\n";
        assertEquals(List.of("F:6", "F:7", "F:10", "F:11"), lineNumbers(waitsInStatements("F", source)),
                "code after a text block, after an escaped quote, and after a text block holding \\\"\"\" and /* is"
                        + " read");
    }

    @Test
    void aSourceJavacCannotParseFailsTheCheck() {
        AssertionError failure = assertThrows(AssertionError.class, () -> waitsInStatements("F", "p.waitFor(;"));
        assertTrue(failure.getMessage().contains("F:1"), failure.getMessage());
    }

    /** The Java sources of the tests, relative to {@code root}. */
    private static List<String> testSources(Path root) throws IOException {
        List<String> sources = RepositoryFiles.list(root).stream()
                .filter(f -> f.startsWith("tests/") && f.endsWith(".java") && !f.contains("/target/"))
                .toList();
        assertTrue(sources.size() > 100, "the tests' sources were not found under " + root);
        assertTrue(sources.containsAll(WAIT_HELPERS), "a shared wait moved: " + WAIT_HELPERS);
        return sources;
    }

    private static List<String> lineNumbers(List<String> found) {
        return found.stream().map(c -> c.substring(0, c.indexOf(": "))).toList();
    }

    private static Path repoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null && !Files.isRegularFile(dir.resolve("AGENTS.md"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("AGENTS.md not found above " + System.getProperty("user.dir"));
        }
        return dir;
    }
}
