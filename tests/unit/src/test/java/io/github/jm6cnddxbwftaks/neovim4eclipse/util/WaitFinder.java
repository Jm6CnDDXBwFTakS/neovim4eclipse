// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.util;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Name;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

import com.sun.source.tree.ClassTree;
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
import com.sun.source.tree.TryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

/**
 * Finds the calls in Java sources that can block for ever, and the sleeps: the reading half of
 * {@link BoundedWaitsTest}, which says why they are refused and which are accepted.
 *
 * <p><b>By type.</b> javac reads the sources and works out their types (the JDK's own {@code com.sun.source} API), so
 * a call is judged by the method it calls, not by how it is written. {@code answer.get()} on a {@code Map} or a
 * {@code Supplier} is no wait; {@code answer.get()} on a {@code Future} is one, and so are {@code
 * pool.submit(work).get()} and {@code helper().get()}, where the name of no variable says "future". A subclass counts
 * as its parent: {@code LinkedBlockingQueue.take()} is {@link java.util.concurrent.BlockingQueue#take}.
 *
 * <p><b>By name, for Eclipse's types.</b> {@code tests/unit} has no Eclipse on its class path (its point is to need
 * none), so to javac {@code Job}, {@code Display} and {@code IDocument} are unknown names. A call on such a value has
 * no method to judge, and its name decides ({@link Waits#refusedByName}): {@code job.join()} and
 * {@code display.sleep()} are refused, {@code document.get()} is not. javac reports thousands of errors about these
 * types; they are expected and not looked at. Two things are checked instead, since either would make this class
 * overlook waits in silence: a source that does not parse, and an import of anything but Eclipse's that javac does not
 * find ({@link #UNKNOWN_HERE}).
 *
 * <p><b>Refused when in doubt.</b> Near Eclipse's types javac sometimes gives a value no type at all, not even an
 * unknown name: the result of {@code pool.submit(document::get)}, a {@code var} set from an Eclipse call, the
 * {@code shell} of {@code for (var shell : display.getShells())}. A {@code get()} or {@code close()} there may be a
 * future's or a pool's, so it is refused, unless the methods or the class the value comes from show that it is none
 * ({@link Waits#refusedWithoutType}). Harmless code refused so passes once the variable is declared with its type:
 * {@code for (Shell shell : display.getShells())}.
 *
 * <p><b>Not seen.</b> A future that Eclipse itself hands out ({@code get()} on an unknown type is taken for a
 * document's), a read of a process's output on the test's thread ({@code readAllBytes()}: use {@code TestWait.ran}),
 * and a lock ({@code synchronized}, {@code Lock.lock()}).
 */
final class WaitFinder {

    /** What kind of waiting a call is: a sleep is allowed in the shared waits, a wait without a limit nowhere. */
    enum WaitKind {
        NO_LIMIT, SLEEP
    }

    /** One call that blocks for ever or sleeps: its file, the line of its name (from 1) and that line's text. */
    record Wait(String file, int line, String text, WaitKind kind) {
    }

    /**
     * The calls that block with no limit, by the type that declares them, as {@code name/number of parameters}: the
     * number tells {@code Future.get()} from {@code Future.get(long, TimeUnit)}, which has a limit. For
     * {@code ExecutorService} and {@code HttpClient} that includes {@code close()}, which waits for what still runs,
     * also at the end of a {@code try (var pool = ...)}.
     */
    private static final Map<String, Set<String>> NO_LIMIT = Map.ofEntries(
            Map.entry("java.lang.Object", Set.of("wait/0")),
            Map.entry("java.lang.Process", Set.of("waitFor/0")),
            Map.entry("java.lang.Thread", Set.of("join/0")),
            Map.entry("java.net.http.HttpClient", Set.of("close/0")),
            Map.entry("java.util.concurrent.BlockingQueue", Set.of("take/0", "put/1")),
            Map.entry("java.util.concurrent.BlockingDeque",
                    Set.of("takeFirst/0", "takeLast/0", "putFirst/1", "putLast/1")),
            Map.entry("java.util.concurrent.TransferQueue", Set.of("transfer/1")),
            Map.entry("java.util.concurrent.CompletableFuture", Set.of("join/0")),
            Map.entry("java.util.concurrent.CompletionService", Set.of("take/0")),
            Map.entry("java.util.concurrent.CountDownLatch", Set.of("await/0")),
            Map.entry("java.util.concurrent.CyclicBarrier", Set.of("await/0")),
            Map.entry("java.util.concurrent.Exchanger", Set.of("exchange/1")),
            Map.entry("java.util.concurrent.ExecutorService", Set.of("close/0", "invokeAll/1", "invokeAny/1")),
            Map.entry("java.util.concurrent.ForkJoinPool", Set.of("invoke/1")),
            Map.entry("java.util.concurrent.ForkJoinTask",
                    Set.of("join/0", "invoke/0", "quietlyJoin/0", "quietlyInvoke/0")),
            Map.entry("java.util.concurrent.Future", Set.of("get/0")),
            Map.entry("java.util.concurrent.Phaser",
                    Set.of("arriveAndAwaitAdvance/0", "awaitAdvance/1", "awaitAdvanceInterruptibly/1")),
            Map.entry("java.util.concurrent.Semaphore",
                    Set.of("acquire/0", "acquire/1", "acquireUninterruptibly/0", "acquireUninterruptibly/1")),
            Map.entry("java.util.concurrent.locks.Condition", Set.of("await/0", "awaitUninterruptibly/0")));

    /** The calls with a limit in which 0 means none: {@code thread.join(0)}, {@code lock.wait(0, 0)}. */
    private static final Map<String, Set<String>> ZERO_IS_NO_LIMIT = Map.of(
            "java.lang.Object", Set.of("wait/1", "wait/2"),
            "java.lang.Thread", Set.of("join/1", "join/2"));

    /** The sleeps, by the type that declares them, whatever their parameters. */
    private static final Map<String, Set<String>> SLEEPS = Map.of(
            "java.lang.Thread", Set.of("sleep"),
            "java.util.concurrent.TimeUnit", Set.of("sleep"),
            "java.util.concurrent.locks.LockSupport", Set.of("park", "parkNanos", "parkUntil"));

    /** The names that wait without a limit when an unknown type's method has them and gets no argument. */
    private static final Set<String> NAMES_WITHOUT_LIMIT = Set.of("wait", "waitFor", "await", "awaitUninterruptibly",
            "acquire", "acquireUninterruptibly", "take");

    /**
     * What the class path of {@code tests/unit} does not hold: Eclipse, OSGi and JNA (the Windows input method tests'
     * native calls). Any other import must be found: were the plug-in's sources or JUnit missing, types would be
     * unknown, and a {@code get()} on a future would pass for a document's.
     */
    private static final List<String> UNKNOWN_HERE = List.of("org.eclipse.", "org.osgi.", "com.sun.jna.");

    private final Trees trees;
    private final Types types;
    private final Elements elements;

    private WaitFinder(JavacTask task) {
        this.trees = Trees.instance(task);
        this.types = task.getTypes();
        this.elements = task.getElements();
    }

    /**
     * The waits in {@code sources} (file name to text), in the order given and by line; a line with two calls of one
     * kind is named once. The sources may use each other's types, and those on this program's class path.
     *
     * @throws AssertionError when javac cannot parse one of them or finds an import missing (see the class comment)
     */
    static List<Wait> find(Map<String, String> sources) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            throw new AssertionError("no Java compiler here (module jdk.compiler): run the tests with a JDK, not a JRE");
        }
        List<Source> units = sources.entrySet().stream().map(e -> new Source(e.getKey(), e.getValue())).toList();
        Map<URI, Source> byUri = new HashMap<>(); // javac hands its own wrapper of each back, with the same URI
        units.forEach(u -> byUri.put(u.toUri(), u));
        DiagnosticCollector<JavaFileObject> problems = new DiagnosticCollector<>();
        // should-stop.ifError: javac normally stops before it works out types when a name is unknown; FLOW lets it go
        // on. It is no documented option: were it gone, BoundedWaitsTest's test beside Eclipse's types would fail.
        List<String> options = List.of("-proc:none", "-XDshould-stop.ifError=FLOW", "-classpath",
                System.getProperty("java.class.path"));
        JavacTask task = (JavacTask) javac.getTask(null, null, problems, options, null, units);
        List<CompilationUnitTree> parsed = new ArrayList<>();
        try {
            task.parse().forEach(parsed::add);
            failOnErrors(problems, byUri); // now, while the only errors are the parser's
            task.analyze();
        } catch (IOException e) {
            throw new AssertionError("could not read the sources", e);
        }
        WaitFinder finder = new WaitFinder(task);
        List<Wait> found = new ArrayList<>();
        for (CompilationUnitTree unit : parsed) {
            Source source = byUri.get(unit.getSourceFile().toUri());
            finder.failOnMissingImports(unit, source);
            finder.failOnUnknownClasses(unit, source);
            found.addAll(finder.waitsOf(unit, source));
        }
        return found;
    }

    private static void failOnErrors(DiagnosticCollector<JavaFileObject> problems, Map<URI, Source> byUri) {
        List<String> errors = problems.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> (d.getSource() != null && byUri.containsKey(d.getSource().toUri())
                        ? byUri.get(d.getSource().toUri()).file : "javac") + ":" + d.getLineNumber() + ": "
                        + d.getMessage(null))
                .toList();
        if (!errors.isEmpty()) {
            throw new AssertionError("javac cannot parse, so part would go unread: " + errors);
        }
    }

    private void failOnMissingImports(CompilationUnitTree unit, Source source) {
        for (ImportTree tree : unit.getImports()) {
            String name = tree.getQualifiedIdentifier().toString();
            if (tree.isStatic()) {
                name = name.substring(0, name.lastIndexOf('.')); // the type; the member's name is javac's to find
            }
            String known = name.endsWith(".*") ? name.substring(0, name.length() - 2) : name;
            if (UNKNOWN_HERE.stream().noneMatch(known::startsWith) && elements.getTypeElement(known) == null
                    && elements.getPackageElement(known) == null) {
                throw new AssertionError(source.file + ": javac does not find " + known + ", so the waits on its types"
                        + " would be overlooked: is it on the class path of tests/unit?");
            }
        }
    }

    /** javac works out no types in a class it has met before, in another source: its waits would be judged by name. */
    private void failOnUnknownClasses(CompilationUnitTree unit, Source source) {
        TreePath path = new TreePath(unit);
        for (Tree type : unit.getTypeDecls()) {
            Element element = trees.getElement(new TreePath(path, type));
            if (type instanceof ClassTree declared
                    && (element == null || element.asType().getKind() == TypeKind.ERROR)) {
                throw new AssertionError(source.file + ": the class " + declared.getSimpleName()
                        + " is in another source too, so javac reads only one of them");
            }
        }
    }

    private List<Wait> waitsOf(CompilationUnitTree unit, Source source) {
        Map<Integer, Map<WaitKind, Wait>> byLine = new TreeMap<>();
        new Waits((tree, kind) -> {
            long end = trees.getSourcePositions().getEndPosition(unit, tree);
            long at = end >= 0 ? end : trees.getSourcePositions().getStartPosition(unit, tree);
            int line = (int) unit.getLineMap().getLineNumber(at);
            byLine.computeIfAbsent(line, l -> new LinkedHashMap<>())
                    .put(kind, new Wait(source.file, line, source.lines[line - 1].strip(), kind));
        }).scan(unit, null);
        return byLine.values().stream().flatMap(kinds -> kinds.values().stream()).toList();
    }

    /** What {@link Waits} reports. The tree ends with the call's name: in {@code a\n    .waitFor()}, on line 2. */
    @FunctionalInterface
    private interface Report {
        void at(Tree endsWithName, WaitKind kind);
    }

    /** Walks one source's tree and reports its waits. */
    private final class Waits extends TreePathScanner<Void, Void> {
        private final Report report;

        Waits(Report report) {
            this.report = report;
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
            ExpressionTree select = node.getMethodSelect();
            String name = select instanceof MemberSelectTree member ? member.getIdentifier().toString()
                    : select instanceof IdentifierTree identifier ? identifier.getName().toString() : "";
            List<? extends ExpressionTree> args = node.getArguments();
            ExecutableElement method = calledHere();
            WaitKind kind;
            if (method != null) {
                kind = kindOf(method, zeros(args));
            } else {
                kind = refusedByName(name, args);
                if (kind == null && select instanceof MemberSelectTree member) {
                    kind = refusedWithoutType(member.getExpression(), new TreePath(getCurrentPath(), select),
                            name + "/" + args.size());
                }
            }
            if (kind != null) {
                report.at(select, kind);
            }
            return super.visitMethodInvocation(node, unused);
        }

        /** {@code Thread::join}, {@code answer::get}, {@code TimeUnit.SECONDS::sleep}. */
        @Override
        public Void visitMemberReference(MemberReferenceTree node, Void unused) {
            ExecutableElement method = calledHere();
            String name = node.getName().toString();
            WaitKind kind;
            if (method != null) {
                kind = kindOf(method, false);
            } else {
                // Handed to a method of Eclipse's (display.asyncExec(latch::await)): how many arguments it will get is
                // unknown, so any blocking method of that name on the value's type counts.
                TypeMirror on = typeOf(node.getQualifierExpression());
                kind = on != null && listed(SLEEPS, on, name) ? WaitKind.SLEEP
                        : on != null ? null : refusedByName(name, List.of());
                if (kind == null) {
                    kind = refusedWithoutType(node.getQualifierExpression(), getCurrentPath(), name + "/");
                }
            }
            if (kind != null) {
                report.at(node, kind);
            }
            return super.visitMemberReference(node, unused);
        }

        /** {@code try (var pool = Executors.newCachedThreadPool())} ends with {@code pool.close()}, which waits. */
        @Override
        public Void visitTry(TryTree node, Void unused) {
            for (Tree resource : node.getResources()) {
                TypeMirror type = typeOf(resource);
                boolean waits = type != null ? listed(NO_LIMIT, type, "close/0")
                        : isUntyped(trees.getTypeMirror(new TreePath(getCurrentPath(), resource)))
                                && !(resource instanceof VariableTree variable && variable.getInitializer() != null
                                        && neverOne(variable.getInitializer(),
                                                new TreePath(getCurrentPath(), resource), "close/0"));
                if (waits) {
                    report.at(resource, WaitKind.NO_LIMIT);
                }
            }
            return super.visitTry(node, unused);
        }

        /** The method called or referred to at the scanner's place, or {@code null} on a type javac does not know. */
        private ExecutableElement calledHere() {
            Element element = trees.getElement(getCurrentPath());
            return element instanceof ExecutableElement method && method.asType().getKind() != TypeKind.ERROR
                    && method.getEnclosingElement() instanceof TypeElement ? method : null;
        }

        /** The type of {@code tree}, a child of the scanner's place, or {@code null} when javac does not know it. */
        private TypeMirror typeOf(Tree tree) {
            TypeMirror type = trees.getTypeMirror(new TreePath(getCurrentPath(), tree));
            return type == null || type.getKind() != TypeKind.DECLARED && type.getKind() != TypeKind.TYPEVAR ? null : type;
        }

        /**
         * What a method of an unknown type (Eclipse's) is, by its name alone. For {@code join} the known good case is
         * the one let through: a number other than 0 first, as in {@code job.join(limit, monitor)}. That leaves
         * {@code job.join()}, {@code job.join(0, null)} and {@code Job.getJobManager().join(family, null)}, whose
         * family is no number, and which never has a limit.
         */
        private WaitKind refusedByName(String name, List<? extends ExpressionTree> args) {
            if (name.equals("join")) {
                boolean limited = !args.isEmpty() && !isZero(args.get(0)) && isNumber(args.get(0));
                return limited ? null : WaitKind.NO_LIMIT;
            }
            if (NAMES_WITHOUT_LIMIT.contains(name) && args.isEmpty() || name.equals("wait") && zeros(args)) {
                return WaitKind.NO_LIMIT;
            }
            return name.equals("sleep") ? WaitKind.SLEEP : null; // Display.sleep()
        }

        /**
         * What a call of {@code signature} on {@code receiver} is, when javac found no method for it and the name says
         * nothing. A receiver of a known type is judged by that type; one of a type javac can name but does not have
         * ({@code IDocument}) is Eclipse's, and no wait. One without any type is refused when {@code signature} waits
         * on some type, unless {@link #neverOne} shows that the receiver cannot be of it. A signature is a
         * {@code name/number of parameters}, or {@code name/} alone when the number is not known ({@link #holds}).
         */
        private WaitKind refusedWithoutType(ExpressionTree receiver, TreePath parent, String signature) {
            TypeMirror type = trees.getTypeMirror(new TreePath(parent, receiver));
            boolean waits;
            if (isUntyped(type)) {
                waits = NO_LIMIT.values().stream().anyMatch(s -> holds(s, signature))
                        && !neverOne(receiver, parent, signature);
            } else {
                waits = type.getKind() == TypeKind.DECLARED && listed(NO_LIMIT, type, signature);
            }
            return waits ? WaitKind.NO_LIMIT : null;
        }

        /**
         * Whether {@code value}, which javac could not type, surely has no waiting method {@code signature}: it is a
         * {@code new} of another class ({@code new Shell(display)}), or a call, and every method it may mean (by its
         * name, whatever its parameters) returns something else. Example: {@code documentOf(editor)}, whose one method
         * returns an {@code IDocument}; not {@code map.get(job)}, which returns whatever the map holds, nor a variable.
         */
        private boolean neverOne(ExpressionTree value, TreePath parent, String signature) {
            if (value instanceof NewClassTree created) {
                Tree name = created.getIdentifier();
                TreePath path = new TreePath(parent, created);
                if (name instanceof ParameterizedTypeTree generic) { // FutureTask<>: the class without its parameters
                    path = new TreePath(path, generic);
                    name = generic.getType();
                }
                return neverOne(trees.getTypeMirror(new TreePath(path, name)), signature);
            }
            if (!(value instanceof MethodInvocationTree call)) {
                return false;
            }
            TreePath path = new TreePath(new TreePath(parent, call), call.getMethodSelect());
            List<ExecutableElement> candidates;
            if (call.getMethodSelect() instanceof MemberSelectTree member) {
                TypeMirror on = trees.getTypeMirror(new TreePath(path, member.getExpression()));
                if (isUntyped(on)) {
                    return false;
                }
                if (on.getKind() == TypeKind.ERROR) {
                    return true; // Eclipse's method: what it returns is Eclipse's too
                }
                candidates = methods(types.asElement(on), member.getIdentifier());
            } else {
                candidates = methodsInScope(path, ((IdentifierTree) call.getMethodSelect()).getName());
            }
            return !candidates.isEmpty() && candidates.stream().map(ExecutableElement::getReturnType)
                    .allMatch(returned -> neverOne(returned, signature));
        }

        /** Whether a value of {@code type} surely has no waiting method {@code signature}; a type parameter may. */
        private boolean neverOne(TypeMirror type, String signature) {
            return !isUntyped(type) && type.getKind() != TypeKind.TYPEVAR
                    && !(type.getKind() == TypeKind.DECLARED && listed(NO_LIMIT, type, signature));
        }

        /** The methods a bare {@code name(...)} may mean: the enclosing classes', inherited ones too, and static imports'. */
        private List<ExecutableElement> methodsInScope(TreePath path, Name name) {
            List<ExecutableElement> found = new ArrayList<>();
            for (TreePath at = path; at != null; at = at.getParentPath()) {
                if (at.getLeaf() instanceof ClassTree) {
                    found.addAll(methods(trees.getElement(at), name));
                }
            }
            for (ImportTree tree : path.getCompilationUnit().getImports()) {
                String imported = tree.getQualifiedIdentifier().toString();
                if (tree.isStatic()) {
                    found.addAll(methods(elements.getTypeElement(imported.substring(0, imported.lastIndexOf('.'))), name));
                }
            }
            return found;
        }

        private List<ExecutableElement> methods(Element type, Name name) {
            return type instanceof TypeElement known ? ElementFilter.methodsIn(elements.getAllMembers(known)).stream()
                    .filter(m -> m.getSimpleName().equals(name)).toList() : List.of();
        }

        /** No type at all, as opposed to a named one that is not on the class path; javac prints it as {@code <any>}. */
        private static boolean isUntyped(TypeMirror type) {
            return type == null || type.getKind() == TypeKind.ERROR && type.toString().contains("<any>");
        }

        private boolean isNumber(ExpressionTree argument) {
            TypeMirror type = trees.getTypeMirror(new TreePath(getCurrentPath(), argument));
            return type != null && type.getKind().isPrimitive();
        }
    }

    private WaitKind kindOf(ExecutableElement method, boolean zeroLimit) {
        TypeMirror on = method.getEnclosingElement().asType();
        String name = method.getSimpleName().toString();
        String signature = name + "/" + method.getParameters().size();
        if (listed(SLEEPS, on, name)) {
            return WaitKind.SLEEP;
        }
        return listed(NO_LIMIT, on, signature) || zeroLimit && listed(ZERO_IS_NO_LIMIT, on, signature)
                ? WaitKind.NO_LIMIT : null;
    }

    private boolean listed(Map<String, Set<String>> table, TypeMirror on, String method) {
        return table.entrySet().stream().anyMatch(e -> holds(e.getValue(), method) && isA(on, e.getKey()));
    }

    /** Whether {@code methods} has {@code method}; {@code put/}, with no number, is any {@code put}. */
    private static boolean holds(Set<String> methods, String method) {
        return method.endsWith("/") ? methods.stream().anyMatch(m -> m.startsWith(method)) : methods.contains(method);
    }

    /** Whether {@code type} is the class or interface {@code name} or one below it, type parameters aside. */
    private boolean isA(TypeMirror type, String name) {
        TypeElement parent = elements.getTypeElement(name);
        return parent != null && types.isSubtype(types.erasure(type), types.erasure(parent.asType()));
    }

    /** Whether {@code args} are one or two literal zeros: {@code join(0)}, {@code wait(0L, 0)}. */
    private static boolean zeros(List<? extends ExpressionTree> args) {
        return !args.isEmpty() && args.size() <= 2 && args.stream().allMatch(WaitFinder::isZero);
    }

    private static boolean isZero(ExpressionTree argument) {
        return argument instanceof LiteralTree literal && literal.getValue() instanceof Number number
                && number.longValue() == 0;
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

        /** javac asks whether a public class is in the file of its name; the snippets of the tests need not be. */
        @Override
        public boolean isNameCompatible(String simpleName, Kind kind) {
            return true;
        }
    }
}
