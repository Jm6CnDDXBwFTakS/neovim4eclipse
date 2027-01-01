// SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
// SPDX-License-Identifier: EPL-2.0

package io.github.jm6cnddxbwftaks.neovim4eclipse.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import io.github.jm6cnddxbwftaks.neovim4eclipse.testing.TestWait;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.EditPath;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.HostCommand;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.JumpLabels;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.NvimExecutable;
import io.github.jm6cnddxbwftaks.neovim4eclipse.util.TestNeovim;

/**
 * Runs the Lua tests in {@code src/test/lua/*_spec.lua}: the plug-in's Lua scripts
 * ({@link LuaScripts}) inside a headless Neovim, without the Java session. See
 * {@code src/test/lua/harness.lua} for why and how.
 *
 * <p>Each spec file becomes a group in the JUnit report, each of its tests one JUnit test, run in
 * a Neovim of its own (about 50 ms each), so no test sees another's buffers or options. Tagged
 * {@code integration}: it needs a real Neovim, found as for the other integration tests
 * ({@code -Dnvim.path}, see {@link TestNeovim}).
 *
 * <p>Several of those Neovims run at once ({@link #SIDE_BY_SIDE}): there are over a thousand, each
 * mostly the start of a process, and they share nothing (every file a spec writes is in its own
 * Neovim's temporary folder). They run on threads of this class, not through JUnit's parallel
 * execution, which would also run them beside the other test classes: {@code
 * NeovimSessionIntegrationTest} looks at the Neovims this JVM has started, and would find these.
 * So the time a report gives one Lua test is how long JUnit still waited for it, often nothing.
 *
 * <p>The scripts are the Java constants as they are now, read by reflection and written to a Lua
 * module ({@code target/lua-tests/scripts.lua}) that the harness loads; so a test always
 * checks the text the session would send, and adding a script to {@link LuaScripts} needs no
 * change here. The module stays after the run, so a Lua test can be run by hand (see harness.lua).
 * Example of the module:
 *
 * <pre>
 * return { host_rules = [==[bdelete=buffers ...]==], scripts = { SETUP = [==[local chan = ...]==], ... } }
 * </pre>
 */
@Tag("integration")
class LuaScriptsInNeovimTest {

    /** Where the harness and the spec files are: {@code src/test/lua}, from the module's folder. */
    private static final Path LUA_DIR = Path.of(System.getProperty("lua.tests.dir", "src/test/lua")).toAbsolutePath();

    /** Where the module is written and Neovim runs: kept after the run, cleared by {@code mvn clean}. */
    private static final Path WORK = Path.of("target", "lua-tests").toAbsolutePath();

    /**
     * How many Neovims run at once: half the processors, so that a machine doing something else too
     * (LikeCi runs the UI tests meanwhile) keeps room, and at least one. Ten processors give 5; one
     * gives 1, the tests one after another.
     */
    private static final int SIDE_BY_SIDE = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);

    private static String nvim;
    private static Path module;

    @BeforeAll
    static void writeTheScripts() throws Exception {
        TestNeovim.require();
        nvim = NvimExecutable.resolve(TestNeovim.PATH);
        Files.createDirectories(WORK);
        module = WORK.resolve("scripts.lua");
        Files.writeString(module, scriptsModule(), StandardCharsets.UTF_8);
    }

    @TestFactory
    Stream<DynamicContainer> luaSpecs() throws IOException {
        List<Path> specs;
        try (Stream<Path> files = Files.list(LUA_DIR)) {
            specs = files.filter(p -> p.getFileName().toString().endsWith("_spec.lua")).sorted().toList();
        }
        assertFalse(specs.isEmpty(), "no *_spec.lua in " + LUA_DIR.toAbsolutePath());
        ExecutorService neovims = Executors.newFixedThreadPool(SIDE_BY_SIDE, Thread.ofPlatform().name("lua-test-", 1).daemon().factory());
        try {
            List<Future<List<String>>> listed = specs.stream().map(spec -> neovims.submit(() -> testNames(spec))).toList();
            List<DynamicContainer> groups = new ArrayList<>();
            for (int i = 0; i < specs.size(); i++) {
                groups.add(group(specs.get(i), outcome(listed.get(i)), neovims));
            }
            neovims.shutdown(); // takes no more work; what was submitted still runs, and its threads then end
            return groups.stream();
        } catch (RuntimeException | Error e) {
            neovims.shutdownNow(); // a spec that does not load: no test here runs, so none may run beside the next class
            throw e;
        }
    }

    /** One spec's group: its tests start now, on {@code neovims}, and each JUnit test reports its own one's outcome. */
    private static DynamicContainer group(Path spec, List<String> names, ExecutorService neovims) {
        // The harness gets the test's number (1 is the first), not its name: a name may hold a
        // double quote ('"+p asks Eclipse ...'), and on Windows ProcessBuilder does not escape
        // one, so the command line would split the name there and the harness would not find it.
        List<DynamicTest> tests = IntStream.rangeClosed(1, names.size()).mapToObj(n -> {
            Future<?> run = neovims.submit(() -> runOne(spec, n, names.get(n - 1)));
            return DynamicTest.dynamicTest(names.get(n - 1), () -> outcome(run));
        }).toList();
        return DynamicContainer.dynamicContainer(spec.getFileName().toString(), tests);
    }

    /**
     * What {@code run} gives, once it has ended: its value, or what it threw, as if it had run here
     * (JUnit then sees the test's own failure, or the abort that marks it skipped). The wait needs no
     * limit of its own: {@link #nvim} gives every Neovim one, so each run ends, and so does the queue.
     */
    private static <T> T outcome(Future<T> run) {
        try {
            return run.get(); // waits: for its turn in the queue; every Neovim in it has a limit (see above)
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException thrown) {
                throw thrown;
            }
            if (e.getCause() instanceof Error thrown) {
                throw thrown;
            }
            throw new AssertionError(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }

    /** The spec's test names, as the harness lists them. */
    private static List<String> testNames(Path spec) {
        Run run = nvim(spec, "--list");
        assertEquals(0, run.exit(), "listing the tests of " + spec + " failed:\n" + run.output());
        List<String> names = new ArrayList<>();
        for (String line : run.output().split("\\R")) {
            if (line.startsWith("TEST\t")) {
                names.add(line.substring(5));
            }
        }
        assertFalse(names.isEmpty(), spec + " declares no test (t.test)");
        assertTemporaryFolderGone(run, spec + " --list");
        return names;
    }

    /**
     * Runs test {@code number} of {@code spec}. The harness's verdict is a line of its output (a message
     * Neovim had queued may follow it): {@code PASS}, {@code FAIL: ...}, or {@code SKIP: <why>} from {@code t.skip} (a test that cannot run on this
     * system), which becomes a skipped JUnit test with that reason.
     *
     * <p>The name's SHA-256 goes along (a hash, not the name, for the double quote above): the harness
     * fails when its test {@code number} has another name, as when a spec makes its tests in
     * {@code pairs()} order, which differs from one Neovim to the next.
     */
    private static void runOne(Path spec, int number, String name) {
        Run run = nvim(spec, "--number", Integer.toString(number), sha256(name));
        String verdict = run.output().substring(run.output().indexOf('\n') + 1); // without the folder's line
        int skip = verdict.lastIndexOf("SKIP: ");
        if (run.exit() == 0 && skip >= 0) {
            assertTemporaryFolderGone(run, spec + " " + number);
            Assumptions.abort(verdict.substring(skip + "SKIP: ".length()).strip());
        }
        if (run.exit() != 0 || !verdict.contains("PASS")) {
            fail("Lua test failed (exit " + run.exit() + "; module " + module + "):\n" + run.output());
        }
        assertTemporaryFolderGone(run, spec + " " + number);
    }

    /** The lowercase hex SHA-256 of {@code text}'s UTF-8 bytes, as Neovim's {@code sha256()} gives it. */
    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks that the run left no temporary folder behind: the one the harness named in its first line
     * ({@code TEMP}, a tab, the folder). Neovim deletes it as it ends, but not when the harness's
     * script ends the process under it ({@code os.exit}); see {@code finish} in harness.lua.
     */
    private static void assertTemporaryFolderGone(Run run, String what) {
        String folder = run.output().lines().filter(line -> line.startsWith("TEMP\t")).findFirst()
                .map(line -> line.substring("TEMP\t".length())).orElse("");
        assertFalse(folder.isBlank(), what + " named no temporary folder:\n" + run.output());
        assertFalse(Files.exists(Path.of(folder)), what + " left its temporary folder behind: " + folder);
    }

    private record Run(int exit, String output) {
    }

    /**
     * Starts {@code nvim --clean --headless -l harness.lua module spec what...} ({@code --list}, or
     * {@code --number 3}) and returns its exit status and output (stdout and stderr together: the
     * harness's verdict and anything Neovim printed, such as an echoed message).
     */
    private static Run nvim(Path spec, String... what) {
        List<String> cmd = new ArrayList<>(List.of(nvim, "--clean", "--headless", "--cmd",
                "let g:" + NvimExecutable.GUARD_VARIABLE + "=1", "-l", LUA_DIR.resolve("harness.lua").toString(),
                module.toString(), spec.toString()));
        cmd.addAll(List.of(what));
        try {
            ProcessBuilder builder = new ProcessBuilder(cmd).redirectErrorStream(true).directory(WORK.toFile());
            NvimExecutable.prepareEnvironment(builder.environment(), io.github.jm6cnddxbwftaks.neovim4eclipse.util.PlatformUtil.isWindows(), false);
            // The harness's t.wait_for waits as every test does (TestWait), not with a limit of its own.
            builder.environment().put("TEST_WAIT_MS", Long.toString(TestWait.millis()));
            Process process = builder.start();
            process.getOutputStream().close(); // no input: a script that waited for a key would hang
            // Read on another thread while waiting: a full pipe would block Neovim, and a read on
            // this thread would return only at the end, so a Neovim that hangs would hang the test
            // instead of failing it at the limit.
            CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> {
                try {
                    return process.getInputStream().readAllBytes();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            // Twice the limit: a t.wait_for inside may take one whole limit, and when it runs out,
            // its own message ("timed out waiting for ...") should be what the test reports.
            if (!process.waitFor(2 * TestWait.millis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                fail("Neovim did not finish: " + String.join(" ", cmd));
            }
            // The process has ended, so its output ends too; the limit only guards a stray child
            // that kept the pipe open.
            byte[] output = out.get(TestWait.millis(), TimeUnit.MILLISECONDS);
            return new Run(process.exitValue(), new String(output, StandardCharsets.UTF_8));
        } catch (ExecutionException | TimeoutException e) {
            throw new AssertionError("could not read the output of " + cmd, e);
        } catch (IOException e) {
            throw new AssertionError("could not start " + cmd, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted", e);
        }
    }

    /**
     * The Lua module the harness loads: every {@code static final String} of {@link LuaScripts}, the
     * host-command rules, the autocommand {@code --cmd} makes for an insert's end
     * ({@link NvimExecutable#INSERT_END_HOOK}), and the IDE keys' arguments ({@link IdeKeys#toLuaArgs}), as the
     * session passes them.
     */
    static String scriptsModule() throws IllegalAccessException {
        StringBuilder lua = new StringBuilder("return {\n  host_rules = ").append(LuaModules.longString(HostCommand.rulesForNeovim()))
                .append(",\n  insert_end_hook = ").append(LuaModules.longString(NvimExecutable.INSERT_END_HOOK))
                .append(",\n  ide_keys = {");
        for (String arg : IdeKeys.toLuaArgs()) {
            lua.append(' ').append(LuaModules.longString(arg)).append(',');
        }
        lua.append(" },\n  jump_label_prefixes = {");
        for (String prefix : JumpLabels.BUILT_IN_PREFIXES) {
            lua.append(' ').append(LuaModules.longString(prefix)).append(',');
        }
        lua.append(" },\n  kernel_folders = {");
        for (String folder : EditPath.KERNEL_FOLDERS) {
            lua.append(' ').append(LuaModules.longString(folder)).append(',');
        }
        lua.append(" },\n  keys_together = {");
        for (String keys : KeyInput.KEYS_TOGETHER) { // by their bytes: Lua reads the \r of a long string as \n
            lua.append(" string.char(").append(keys.chars().mapToObj(String::valueOf).collect(Collectors.joining(", "))).append("),");
        }
        lua.append(" },\n  scripts = {\n");
        for (Field field : LuaScripts.class.getDeclaredFields()) {
            int m = field.getModifiers();
            if (Modifier.isStatic(m) && Modifier.isFinal(m) && field.getType() == String.class) {
                field.setAccessible(true);
                lua.append("    ").append(field.getName()).append(" = ").append(LuaModules.longString((String) field.get(null))).append(",\n");
            }
        }
        return lua.append("  },\n}\n").toString();
    }

    // A check of the module itself, so a broken one fails here and not as every Lua test at once.
    @org.junit.jupiter.api.Test
    void theModuleHasEveryScript() throws Exception {
        String lua = scriptsModule();
        assertTrue(lua.contains("    SETUP = [") && lua.contains("    HOST_COMMANDS = [") && lua.contains("    DOCUMENT_BUFFER = ["), lua);
    }
}
