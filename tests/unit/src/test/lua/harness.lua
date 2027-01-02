-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

--[[
Runs one test of a *_spec.lua file inside a headless Neovim, against the plug-in's Lua scripts
(core/LuaScripts, and the files in core/lua/ that it reads), without Eclipse or the Java session.

Why this tier exists
--------------------
Since Neovim 0.12.6 much of the plug-in's logic is Lua that runs inside Neovim: which ex commands
Eclipse carries out (HOST_COMMANDS), the write hook (DOCUMENT_BUFFER_MODULE), the yank hook and the
clipboard provider (SETUP), leaving a folder (LEAVE_FOLDER). Through the Java session such a test
needs a Neovim process, the message channel, two threads and waits. Here the scripts run in the
Neovim that runs the test, and what they send to Eclipse is recorded instead of sent:

  * vim.rpcnotify is replaced by a recorder (t.sent), vim.rpcrequest by answers the test gives
    (t.answer). The scripts look these functions up when they call them, so the stubs apply.
  * Keys are typed with nvim_feedkeys(keys, 'xt'): 'x' runs them to the end before it returns,
    't' makes them count as typed, so mappings, the command line and its autocmds (CmdlineLeave)
    behave as when a person types. No waiting, no race: when t.type returns, everything is done.

One limit: when the keys run out, 'x' ends a pending mode as Esc would (an operator, the command
line, the command-line window). So a test cannot show that something stays open, or that a script
closed it; those checks stay in the integration tests, whose keys arrive one at a time. To look
while the mode is still on, use t.during(keys, check), which runs the check from a mapping. Work a
script deferred (vim.schedule) runs only once the event loop does: t.wait_for(condition).

The Java side of each case (what the plug-in does with a notification) is tested in tests/unit
without Neovim (NotificationBridgeTest, HostCommandTest, DocumentWriteTest...). What only the
real session can show stays in the integration tests.

The check after every test
--------------------------
Once a test's own code has passed, the harness checks one rule the plug-in depends on: a document
buffer that Neovim unloaded is loaded again only with Eclipse's text, through its BufReadCmd hook
(t.unchecked_loads). A load that skips the hook reads the file from disk and loses unsaved changes:
a show under `eventignore=all` of a buffer a `:bunload` left unloaded, say. Checked after every
test, not in tests about unloading only, since the route that breaks it is usually in code written
for something else. A test that breaks the rule on purpose says so with t.loads_unchecked(why).
The buffers are watched through the module's setup, wrapped below: a spec that installs
DOCUMENT_BUFFER_MODULE anew and keeps it must restore the harness's module, or nothing is watched.

File names in checks
--------------------
Compare file names with t.same_file(expected, actual), never with t.eq: the same file is spelled
differently on macOS (/var is a link to /private/var, and Neovim stores buffer names resolved) and
on Windows (\ or /, any case). t.same_file uses the plug-in's own rule (LuaScripts.PATHS), so a
spec that passes on Linux passes on the other two as well.

How it is run
-------------
core/LuaScriptsInNeovimTest (JUnit, tagged "integration") writes the scripts' current text to a
Lua module and starts, per test (a script made of a file in core/lua/ is the text the session
sends, which compiles the file as a chunk named after it: an error reads
neovim4eclipse/core/lua/folds/keys.lua:120, the file's line):

  nvim --clean --headless --cmd "let g:neovim4eclipse=1" -l harness.lua <module> <spec> --number <n> [<sha256>]

which runs the spec's n-th test (1 is the first declared). The first line it prints is "TEMP", a tab
and Neovim's folder for temporary files, gone when the process has ended. With "--list" instead it prints the
spec's test names, one per line after "TEST\t", in that order. By hand, a test name works in place
of "--number <n>". JUnit passes the number, not the name, because a name may hold a double quote
('"+p asks Eclipse ...'), and Windows splits a command-line argument at such a quote: Java does not
escape it when it builds the command line (Linux passes arguments one by one and has no such issue).
With the name's SHA-256 after the number (as JUnit passes it), the run fails unless test n has
that name here: JUnit lists the tests in one Neovim and runs each in another, so a spec must make
its tests in the same order every time (sorted keys, never a pairs() loop around t.test).
A test passes when the process ends with status 0; a failed check prints "FAIL: ..." and a
traceback, and ends with status 1. A test that cannot run on this system calls t.skip(why), which
prints "SKIP: <why>" and ends with status 0; JUnit reports it as skipped, with that reason. Such a
test is declared on every system, so each one lists the same tests. By hand, from tests/unit, after one JUnit run has written the
module to target/lua-tests/scripts.lua:

  nvim --clean --headless --cmd "let g:neovim4eclipse=1" -l src/test/lua/harness.lua \
    target/lua-tests/scripts.lua src/test/lua/host_commands_spec.lua --list

and then, with one of the names printed (or "--number 2" for the second test):

  nvim --clean --headless --cmd "let g:neovim4eclipse=1" -l src/test/lua/harness.lua \
    target/lua-tests/scripts.lua src/test/lua/host_commands_spec.lua \
    "arguments are passed as typed, a count becomes the argument, and | goes on"

A spec file gets the harness as its argument:

  local t = ...
  t.test(':wa goes to Eclipse', function()
    t.run('HOST_COMMANDS', t.host_rules)
    t.type(':wa<CR>')
    t.eq({ { 'wall', false, {} } }, t.commands())
  end)
]]

local module_path, spec_path, wanted = arg[1], arg[2], arg[3]
local generated = dofile(module_path) -- { scripts = { SETUP = '...', ... }, host_rules = '...', ide_keys = { ... } }

-- The one rule for comparing file paths, run first as the session runs it (LuaScripts.PATHS): the
-- scripts and t.same_file below use it.
assert(load(generated.scripts.PATHS, '=LuaScripts.PATHS'))()
-- Then the document buffers' module, as the session sends it next
-- (LuaScripts.DOCUMENT_BUFFER_MODULE): DOCUMENT_BUFFER, t.document below, calls it for each buffer.
assert(load(generated.scripts.DOCUMENT_BUFFER_MODULE, '=LuaScripts.DOCUMENT_BUFFER_MODULE'))()

local t = {
  --- HostCommand.rulesForNeovim(): HOST_COMMANDS's argument, as the session passes it.
  host_rules = generated.host_rules,
  --- JumpLabels.BUILT_IN_PREFIXES: HIGHLIGHTS's argument, as the session passes it.
  jump_label_prefixes = generated.jump_label_prefixes,
  --- KeyInput.KEYS_TOGETHER: TYPED_KEYS' arguments, as the session passes them. The first is InsertReplay.ENTER.
  keys_together = generated.keys_together,
  --- The folder of the spec being run, for files beside it (../resources/path-cases.tsv).
  spec_dir = vim.fs.dirname(vim.fs.normalize(vim.fn.fnamemodify(spec_path, ':p'))),
  --- The channel number the scripts send to (any number: nothing is sent).
  channel = 7,
}

local tests = {} -- { { name, fn }, ... } in the spec's order
local notifications = {} -- { { name, arg1, ... }, ... } as the scripts sent them
local answers = {} -- request name -> function(...) returning the answer

-- For the check that ends every test (t.unchecked_loads): when each document buffer was last
-- unloaded and last given Eclipse's text, as numbers of one count of events, so that "after" is
-- a comparison. Kept apart from `notifications`, which t.forget empties.
local events = 0
local unloaded_at = {} -- buffer -> the event its last unload was
local reloaded_at = {} -- buffer -> the event its last eclipse_reload was

--- Watches a loaded buffer for its next unload. Through nvim_buf_attach, not a BufUnload
--- autocommand: Neovim detaches a buffer's listeners at every unload (on_detach), also one under
--- `:noautocmd` or 'eventignore', which fires no BufUnload. One attach sees one unload, so a
--- buffer is watched again each time it gets Eclipse's text (eclipse_reload, below). Returns
--- whether it attached (not to a buffer that is not loaded yet). A buffer
--- loaded quietly is not watched again, which costs nothing: the check already holds its last
--- unload against it.
local function watch(buf)
  if vim.api.nvim_buf_is_valid(buf) and vim.api.nvim_buf_is_loaded(buf) then
    return vim.api.nvim_buf_attach(buf, false, {
      on_detach = function(_, b)
        events = events + 1
        unloaded_at[b] = events
      end,
    })
  end
end

local unanswered -- t.leave_commands_unanswered

vim.rpcnotify = function(_, name, ...)
  notifications[#notifications + 1] = { name, ... }
  if name == 'eclipse_command' then
    -- A command that waits (host_commands.lua, "The wait"): the session's answer, at once.
    local id = select(6, ...) -- after name, !, arguments, window and buffer
    if id and id > 0 and not unanswered then
      package.loaded['neovim4eclipse.host_commands'].answered(id, '', true)
    end
  end
  if name == 'eclipse_reload' then
    local buf = select(1, ...)
    events = events + 1
    reloaded_at[buf] = events
    -- Sent from BufReadCmd, while the buffer loads: watched now if Neovim lets a listener attach
    -- then, else once the load is done (an unload before that goes unseen: a missed case, never
    -- a false failure).
    local ok, attached = pcall(watch, buf)
    if not (ok and attached) then
      vim.schedule(function()
        watch(buf)
      end)
    end
  end
  return true
end

-- Each buffer made a document buffer (DOCUMENT_BUFFER calls the module's setup, looked up in
-- package.loaded each time) is watched from then on.
do
  local documents = package.loaded['neovim4eclipse.document_buffer']
  local setup = documents.setup
  documents.setup = function(buf, ...)
    local results = { setup(buf, ...) }
    -- A setup is an editor attaching, whose push gives the buffer Eclipse's text (a reused buffer
    -- that CREATE_DOCUMENT_BUFFER loaded quietly too): an unload before it counts no more.
    unloaded_at[buf] = nil
    watch(buf)
    return unpack(results)
  end
end

local rpcrequest = vim.rpcrequest -- the real one, to a Neovim a test starts (t.typing_neovim)
vim.rpcrequest = function(_, name, ...)
  local answer = answers[name]
  if not answer then
    error('the test gives no answer to the request ' .. name, 2)
  end
  return answer(...)
end

--- Declares a test (called by the spec file).
function t.test(name, fn)
  tests[#tests + 1] = { name, fn }
end

--- Marker of a skip: the error value t.skip raises, told apart from a failure after the run.
local SKIP = {}

--- Ends the running test as skipped, with the reason JUnit shows. For a test that cannot run on
--- this system: declare it on every system and skip it here, so each one runs the same list of
--- tests (the same count in every report) and the report says why one did not run, rather than
--- leaving it out or letting it pass with nothing checked. Example:
---   if vim.fn.has('win32') == 1 then t.skip('Windows names cannot hold a line break') end
function t.skip(why)
  error({ [SKIP] = why }, 0) -- a table, which debug.traceback passes on unchanged
end

--- Runs one of LuaScripts' scripts with its arguments, as nvim_exec_lua does, and returns its result.
--- Example: t.run('DOCUMENT_BUFFER', tostring(buf)).
function t.run(name, ...)
  local code = generated.scripts[name]
  if not code then
    error('LuaScripts has no script ' .. name, 2)
  end
  if name == 'PROJECT_FILES' then
    return assert(load(code, '=LuaScripts.' .. name))(generated.kernel_folders) -- as the session passes them
  end
  return assert(load(code, '=LuaScripts.' .. name))(...)
end

--- The text of LuaScripts' script `name`, for a script that takes another as its argument.
function t.script(name)
  return assert(generated.scripts[name], name)
end

--- The autocommands Neovim is started with (util/NvimExecutable.FIRST_HOOKS), for a t.typing_neovim().
t.first_hooks = generated.first_hooks

--- Runs SETUP with the test channel, as the session does first (g:neovim4eclipse_channel included),
--- then IDE_KEYS with core/IdeKeys's table (gd, K, the gr* keys), as the session does next. Before them the
--- autocommands --cmd makes in the plug-in's Neovim before any config (util/NvimExecutable.FIRST_HOOKS): a test
--- about a handler of the user's makes it between t.setup() and the script it runs.
function t.setup()
  vim.cmd(generated.first_hooks)
  local result = t.run('SETUP', tostring(t.channel))
  t.run('IDE_KEYS', unpack(generated.ide_keys))
  return result
end

--- Types keys as a person would, in Neovim's key notation ('<CR>', '<Esc>', '<Space>'), and returns
--- once Neovim has handled every one of them.
function t.type(keys)
  vim.api.nvim_feedkeys(vim.api.nvim_replace_termcodes(keys, true, false, true), 'xt', false)
end

--- Types `keys`, then runs check() while their mode is still on (visual mode, an operator, the
--- command line), and returns its result. t.type alone ends such a mode when the keys run out (see
--- the top of this file); here check() runs from a mapping on the key after them, as a script
--- Eclipse sends then would. Example: t.during('gg<C-v>jl', function() return t.run('STATE_SNAPSHOT', '0') end).
local CHECK_KEY = '<F35>' -- a key no keyboard sends
function t.during(keys, check)
  local modes = { 'n', 'x', 's', 'o', 'i', 'c' }
  local done, result = false, nil
  vim.keymap.set(modes, CHECK_KEY, function()
    result, done = check(), true
  end)
  t.type(keys .. CHECK_KEY)
  vim.keymap.del(modes, CHECK_KEY)
  if not done then
    error('the check never ran: the keys left no mode for its key', 2)
  end
  return result
end

--- How long t.wait_for waits at most: the limit every test waits with (TestWait in Java,
--- -Dtest.wait.seconds, 15 s by default), which LuaScriptsInNeovimTest passes in $TEST_WAIT_MS. A
--- limit of the harness's own would fail a spec on a slow machine with nothing wrong, as 5 s once
--- could. Run by hand, without the variable, it is TestWait's default.
local WAIT_MS = tonumber(vim.env.TEST_WAIT_MS) or 15000

--- Runs Neovim's event loop until condition() holds (work deferred with vim.schedule, a timer), and
--- fails after WAIT_MS. It returns as soon as condition() holds, so the limit costs a passing test
--- nothing.
function t.wait_for(what, condition)
  if not vim.wait(WAIT_MS, condition, 10) then
    error('timed out waiting for ' .. what, 2)
  end
end

--- The arguments of every notification named `name` sent so far, in order, each as a list.
--- Example: after :wa, t.sent('eclipse_command') is { { 'wall', false, {} } }.
function t.sent(name)
  local found = {}
  for _, n in ipairs(notifications) do
    if n[1] == name then
      found[#found + 1] = vim.list_slice(n, 2)
    end
  end
  return found
end

--- The commands sent to Eclipse (eclipse_command) so far, each as { name, bang, args }: what
--- t.sent('eclipse_command') gives without the fourth and fifth values, the window and the buffer
--- the command ran in (HostCommand.origin, HostCommand.buffer), which most tests do not look at.
--- Example: after :wa, t.commands() is { { 'wall', false, {} } }.
function t.commands()
  local found = {}
  for _, c in ipairs(t.sent('eclipse_command')) do
    found[#found + 1] = { c[1], c[2], c[3] }
  end
  return found
end

--- From now on no command that waits is answered (host_commands.lua, "The wait"): for the tests of
--- the wait itself, which set the module's wait_ms, or answer themselves with its answered(id, err).
function t.leave_commands_unanswered()
  unanswered = true
end

--- Forgets the notifications sent so far.
function t.forget()
  notifications = {}
end

--- Answers the request `name` with fn(...)'s result from now on (Eclipse's side of a vim.rpcrequest).
function t.answer(name, fn)
  answers[name] = fn
end

--- A new buffer for a file `name` in a fresh temporary folder, made a document buffer
--- (DOCUMENT_BUFFER), and shown. Returns its number and its full name.
function t.document(name, lines)
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  local path = dir .. '/' .. name
  vim.cmd.edit(vim.fn.fnameescape(path))
  local buf = vim.api.nvim_get_current_buf()
  t.run('DOCUMENT_BUFFER', tostring(buf))
  if lines then
    vim.api.nvim_buf_set_lines(buf, 0, -1, false, lines)
  end
  return buf, vim.api.nvim_buf_get_name(buf)
end

--- The folder of the Neovim plug-in pinned as `name` (releng/test-plugins.properties), or a skip:
--- not fetched (no network when the tool ran), or another commit or archive than the pin. The
--- plug-ins are not in the repository: `java releng/tools/plugins/TestPlugins.java fetch` unpacks
--- them into .tool-cache/test-plugins/ (a copy of common.ToolCache.TEST_PLUGINS, which
--- ToolCacheTest checks; not under target/, so ./mvnw clean leaves them in place). The marker it
--- writes beside each, "<commit> <sha256>", must be the pin's. Example: t.pinned_plugin('flash').
function t.pinned_plugin(name)
  local root = vim.fs.normalize(t.spec_dir .. '/../../../../..')
  local folder = '.tool-cache/test-plugins'
  local commit, sha
  for line in io.lines(root .. '/releng/test-plugins.properties') do
    commit = commit or line:match('^' .. vim.pesc(name) .. '%.commit=(%x+)%s*$')
    sha = sha or line:match('^' .. vim.pesc(name) .. '%.sha256=(%x+)%s*$')
  end
  if not commit or not sha then
    error('no pin named ' .. name)
  end
  local dir = root .. '/' .. folder .. '/' .. name
  local marker = io.open(dir .. '.pin')
  if not marker or vim.fn.isdirectory(dir) == 0 then
    if marker then
      marker:close()
    end
    t.skip(name .. ' is not fetched: java releng/tools/plugins/TestPlugins.java fetch')
  end
  local there = marker:read('*l') or ''
  marker:close()
  if vim.trim(there) ~= commit .. ' ' .. sha then
    t.skip(name .. ' is fetched at another commit or archive than the pin: java releng/tools/plugins/TestPlugins.java fetch')
  end
  return dir
end

--- Runs Lua `code` in a Neovim of its own, with PATHS, SETUP and PROJECT_FILES installed, and fails
--- if the code does, or if it has not ended when t.wait_for would give up: for code that may hang its
--- Neovim, as a read of a pipe does (nothing in this process could then end the test). Its standard
--- input is a pipe, so that a link to /dev/stdin leads to one Neovim has open. Example:
---   t.child_neovim("vim.cmd('buffer 3') assert(vim.fn.line('$') == 1)")
function t.child_neovim(code)
  local script = vim.fn.tempname() .. '.lua'
  vim.fn.writefile(vim.split(table.concat({
    'vim.rpcnotify = function() return true end',
    "local generated = dofile(" .. vim.inspect(vim.fn.fnamemodify(module_path, ':p')) .. ")",
    'local scripts = generated.scripts',
    "for _, name in ipairs({ 'PATHS', 'SETUP' }) do assert(loadstring(scripts[name]))('7') end",
    "assert(loadstring(scripts.PROJECT_FILES))(generated.kernel_folders)",
    'local ok, err = pcall(assert(loadstring(' .. ('%q'):format(code):gsub('\\\n', '\\n') .. ')))',
    "if not ok then io.stderr:write(tostring(err)) end",
    "vim.cmd(ok and 'qa!' or 'cquit')",
  }, '\n'), '\n'), script)
  local done = vim.system({ vim.v.progpath, '--clean', '--headless', '--cmd', 'let g:neovim4eclipse=1', '-l', script },
    { timeout = WAIT_MS, stdin = true }):wait()
  if done.code ~= 0 or done.signal ~= 0 then
    error(done.code == 124 and 'the child Neovim hung'
      or ('the child Neovim failed (exit %d, signal %d): %s'):format(done.code, done.signal, done.stderr), 2)
  end
end

--- A Neovim of its own that waits for keys, as the plug-in's does (`--embed`): for what happens only at its main
--- loop, such as CmdAtom. A table with
---   type(keys)  types them, and waits until Neovim is at rest; `<` begins a key name (`<Esc>`, `<lt>`)
---   lua(code)   runs Lua there and returns its result
---   settle()    waits until Neovim is at rest: what was scheduled has run, and what that scheduled
---   channel     its number for the channel to this Neovim (for the scripts that take Eclipse's)
---   stop()      ends it
--- `in_terminal`: started in a terminal of its own, so that it has a UI, as the plug-in's has: without one Neovim
--- answers confirm() itself. It connects back to this Neovim, whose address is right on every system.
--- Example: local child = t.typing_neovim() child.type('ihi<Esc>') child.stop()
function t.typing_neovim(in_terminal)
  local job, channel
  if in_terminal then
    local address = vim.fn.serverstart()
    _G.connected_child = nil
    job = vim.fn.jobstart({ vim.v.progpath, '--clean', '-n', '-c', ("call rpcnotify(sockconnect('%s', '%s', {'rpc': v:true}), "
      .. "'nvim_call_function', 'luaeval', ['rawset(_G, \"connected_child\", true)'])"):format(
      address:match('^%d') and 'tcp' or 'pipe', address) }, { pty = true, width = 80, height = 24 })
    t.wait_for('the child Neovim to connect', function() return _G.connected_child end)
    for _, chan in ipairs(vim.api.nvim_list_chans()) do
      channel = chan.stream == 'socket' and math.max(channel or 0, chan.id) or channel
    end
    vim.fn.serverstop(address)
  else
    job = vim.fn.jobstart({ vim.v.progpath, '--clean', '--embed', '--headless', '-n' }, { rpc = true })
    channel = job
  end
  local child = { channel = rpcrequest(channel, 'nvim_get_chan_info', 0).id }
  function child.lua(code)
    return rpcrequest(channel, 'nvim_exec_lua', code, {})
  end
  function child.settle()
    for _ = 1, 3 do -- each turn: the queue has been emptied once
      child.lua('vim.g.settled = nil vim.schedule(function() vim.g.settled = 1 end)')
      t.wait_for('the child Neovim to be at rest', function() return child.lua('return vim.g.settled') == 1 end)
    end
  end
  function child.type(keys)
    rpcrequest(channel, 'nvim_input', keys)
    child.settle()
  end
  function child.mode() -- answered also while a question waits
    return rpcrequest(channel, 'nvim_get_mode').mode
  end
  function child.stop()
    vim.fn.jobstop(job)
  end
  return child
end

--- The check that ends every test: a document buffer that was unloaded is loaded again only with
--- Eclipse's text. Why: Neovim keeps no copy of an unloaded buffer, and the document's hooks
--- (DOCUMENT_BUFFER_MODULE) fill it again through BufReadCmd, which sends eclipse_reload (Eclipse
--- then puts its text back). A load that skips BufReadCmd (one under 'eventignore', a quiet show
--- of the buffer) reads the file from disk instead: the buffer no longer holds Eclipse's text, and
--- unsaved changes are lost at the next sync. Such a route is easy to add and hard to see in a
--- review, so every test looks for it, not only the ones written about unloading.
---
--- Returns the buffers that break it, as text ('buffer 3 (/tmp/x/a.txt) was unloaded and loaded
--- again without Eclipse's text'), or {} when none does. A buffer still unloaded at the end is
--- fine: its next load runs BufReadCmd. Example of what it catches:
---   vim.cmd.bunload(buf); vim.o.eventignore = 'all'; vim.fn.bufload(buf)
function t.unchecked_loads()
  local documents = package.loaded['neovim4eclipse.document_buffer']
  local found = {}
  for buf, at in pairs(unloaded_at) do
    if vim.api.nvim_buf_is_valid(buf) and vim.api.nvim_buf_is_loaded(buf) and documents.is_document(buf)
        and not (reloaded_at[buf] and reloaded_at[buf] > at) then
      found[#found + 1] = ('buffer %d (%s) was unloaded and loaded again without Eclipse\'s text'):format(buf,
        vim.api.nvim_buf_get_name(buf))
    end
  end
  table.sort(found)
  return found
end

local unchecked_because -- why this test leaves t.unchecked_loads out (t.loads_unchecked)

--- Leaves the end-of-test check (t.unchecked_loads) out of this test, for one that breaks it on
--- purpose, such as the test of the check itself. Example: t.loads_unchecked('loads one quietly
--- on purpose'). A test that breaks it by accident is a bug to fix, not a reason to call this.
function t.loads_unchecked(why)
  unchecked_because = why
end

--- Fails unless `expected` and `actual` are equal (deeply, for tables).
function t.eq(expected, actual, what)
  if not vim.deep_equal(expected, actual) then
    error(('%s\n  expected: %s\n  actual:   %s'):format(what or 'not equal', vim.inspect(expected),
      vim.inspect(actual)), 2)
  end
end

--- Fails unless `expected` and `actual` name the same file, by the plug-in's one rule for paths
--- (neovim4eclipse.paths: separators, case where the system ignores it, links, .. resolved). Use it
--- for every comparison of file names: a raw t.eq of two spellings of one file passes on Linux and
--- fails on macOS (/var is /private/var) or Windows (\ or /), as quickfix_spec once did twice.
function t.same_file(expected, actual, what)
  local paths = package.loaded['neovim4eclipse.paths']
  if not paths.same(expected, actual) then
    error(('%s\n  expected: %s\n  actual:   %s\n  (canonical: %s and %s)'):format(what or 'not the same file',
      vim.inspect(expected), vim.inspect(actual), paths.canonical(expected), paths.canonical(actual)), 2)
  end
end

--- Fails unless `condition` holds.
function t.ok(condition, what)
  if not condition then
    error(what or 'expected true', 2)
  end
end

-- Neovim's folder for this process's temporary files (tempname()), which the tests' files are in.
-- Named before the spec is loaded, so that LuaScriptsInNeovimTest can check that it is gone at the end.
io.stdout:write('TEMP\t', vim.fn.fnamemodify(vim.fn.tempname(), ':h'), '\n')
io.stdout:flush() -- before anything a test prints to the other stream

--- Ends Neovim with `status`, by `:cquit`, after which Neovim deletes that folder: it alone knows for
--- certain which one it made. os.exit() leaves it behind, thousands of them after a while. Nothing is
--- deleted here, on purpose: tempname() gives '' when no folder can be made (a full disk), whose
--- folder is '.', and a recursive delete by name would then empty the folder of the specs. No
--- autocommand runs on the way out. What a test had queued (vim.schedule) does: a late message can
--- follow the verdict, and a late quit give another status, which fails the run. The functions are
--- the ones from before the test, which may have put its own in their place.
local chdir, set_option, command = vim.uv.chdir, vim.api.nvim_set_option_value, vim.api.nvim_command
local function finish(status)
  io.stdout:flush()
  pcall(chdir, t.spec_dir) -- out of the folder: Windows deletes no process's current one
  pcall(set_option, 'eventignore', 'all', {})
  pcall(command, status .. 'cquit')
  os.exit(status) -- Neovim refused: then the folder stays, and JUnit says so
end

assert(loadfile(spec_path))(t)

if wanted == '--list' then
  for _, test in ipairs(tests) do
    io.stdout:write('TEST\t', test[1], '\n')
  end
  finish(0)
end

--- The test to run: by number ("--number 3 <sha256 of its name>", as JUnit asks) or by name (by hand).
--- The runner took the number from another Neovim's --list, so the name's hash must match: a spec
--- that makes its tests in pairs() order (a hash table's, which differs from one Neovim to the next)
--- would otherwise run another test under this one's name, and leave some never run.
local function find_test()
  if wanted == '--number' then
    local n = tonumber(arg[4])
    local test = n and tests[n]
    if test and arg[5] and vim.fn.sha256(test[1]) ~= arg[5] then
      io.stdout:write('FAIL: test number ', tostring(n), ' of ', spec_path, ' is "', test[1],
        '" in this Neovim, not the one listed: the spec makes its tests in another order each time',
        ' (a loop over pairs()? walk the keys sorted)\n')
      finish(1)
    end
    return test, ('number ' .. tostring(arg[4]))
  end
  for _, test in ipairs(tests) do
    if test[1] == wanted then
      return test
    end
  end
  return nil, ('named ' .. tostring(wanted))
end

local test, which = find_test()
if not test then
  io.stdout:write('FAIL: no test ', which, ' in ', spec_path, ' (it has ', #tests, ')\n')
  finish(1)
end
local ok, err = xpcall(function()
  test[2]()
  local found = not unchecked_because and t.unchecked_loads() or {}
  if #found > 0 then
    error('a document buffer lost Eclipse\'s text: ' .. table.concat(found, '; '), 0)
  end
end, debug.traceback)
if ok then
  io.stdout:write('PASS\n')
  finish(0)
end
if type(err) == 'table' and err[SKIP] then
  io.stdout:write('SKIP: ', tostring(err[SKIP]), '\n')
  finish(0)
end
io.stdout:write('FAIL: ', test[1], ': ', tostring(err), '\n')
finish(1)
