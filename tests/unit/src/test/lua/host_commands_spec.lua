-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.HOST_COMMANDS: which : lines Eclipse carries out. Neovim parses the line
-- (nvim_parse_cmd), CmdlineLeavePre swaps it for ":Eclipse <name> <args>", and that command sends
-- eclipse_command (name, bang, args, the window it ran in) to Eclipse. What Eclipse then does with it is HostCommandTest
-- and HostCommandRunnerTest (tests/unit, no Neovim). See harness.lua for how these tests run.

local t = ...

--- A full path as :Eclipse sends it: vim.fs.normalize'd, so with / only. On Windows getcwd(),
--- tempname() and expand('~') give backslashes (C:\Users\me), and an expected path built from them
--- with .. '/name' would mix the two; Java turns the / form into the system's (Path.of).
--- Without expanding $NAME: a file named x$HOME is sent as that (no second expansion).
local function sent_path(path)
  return vim.fs.normalize(path, { expand_env = false })
end

local function start()
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
end

t.test('a typed line, a mapping, a macro and @: all reach Eclipse, parsed by Neovim', function()
  start()
  vim.cmd('nnoremap <Space>q :q<CR>')
  vim.fn.setreg('a', ':tabn 3\r')

  t.type(':wa<CR>') -- an abbreviation: Neovim expands it to wall
  t.eq({ { 'wall', false, {} } }, t.commands())
  t.eq('wa', vim.fn.histget(':', -1), 'the history keeps the line as typed, not the :Eclipse one')

  t.type('<Space>q')
  t.type('@a')
  t.type('@:') -- repeats the last typed line, :wa
  t.type(':q!<CR>')
  t.eq({
    { 'wall', false, {} },
    { 'quit', false, {} },
    { 'tabnext', false, { '3' } },
    { 'wall', false, {} },
    { 'quit', true, {} },
  }, t.commands())
end)

t.test('each command names the window it ran in, its origin', function()
  start()
  local first = vim.api.nvim_get_current_win()
  t.type(':wa<CR>')
  vim.cmd('noautocmd tabnew')
  local second = vim.api.nvim_get_current_win()
  t.type(':q<CR>')
  local sent = t.sent('eclipse_command')
  t.eq({ 'wall', first }, { sent[1][1], sent[1][4] })
  t.eq({ 'quit', second }, { sent[2][1], sent[2][4] }, ':q typed in another window names that one')
end)

t.test('arguments are passed as typed, a count becomes the argument, and | goes on', function()
  start()
  t.type(':e my\\ file.txt<CR>')
  t.type(':2tabn<CR>')
  t.type(':Eclipse! quit | let g:after = 1<CR>')
  t.eq({
    -- The backslash keeps it one argument; :Eclipse's fargs drop it. A file name is made a full
    -- path (the next tests).
    { 'edit', false, { sent_path(vim.fn.getcwd() .. '/my file.txt') } },
    { 'tabnext', false, { '2' } },
    { 'quit', true, {} },
  }, t.commands())
  t.eq(1, vim.g.after, 'the command after | ran')
end)

--- Eclipse's side of the write hook (DOCUMENT_BUFFER_MODULE's eclipse_write request): saves, or
--- fails with `err`. Returns the list of buffers asked for.
local function eclipse_saves(err)
  local asked = {}
  t.answer('eclipse_write', function(buf)
    asked[#asked + 1] = buf
    return err and { err, '' } or { '', 'written' }
  end)
  return asked
end

t.test('every command of a | chain is looked at: :w | q writes in Neovim, then Eclipse closes', function()
  start()
  vim.cmd('vsplit') -- if q were Neovim's, it would close a window (on the last one, end Neovim)
  local asked = eclipse_saves()
  local buf = t.document('A.txt', { 'a' })
  t.type(':w | q<CR>')
  t.eq({ buf }, asked, 'Neovim wrote, through Eclipse')
  t.eq({ { 'quit', false, {} } }, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'), 'no :quit reached Neovim')
  t.eq(2, #vim.api.nvim_list_wins(), 'nothing was closed')
  t.eq('w | q', vim.fn.histget(':', -1), 'the history keeps the line as typed')
end)

t.test('after a failed save, :w | q still hands the quit to Eclipse, which asks about the changes', function()
  start()
  vim.cmd('vsplit')
  local asked = eclipse_saves('Eclipse could not save A.txt: read-only')
  local buf = t.document('A.txt', { 'a' })
  t.type(':w | q<CR>')
  t.eq({ buf }, asked)
  t.eq(true, vim.bo[buf].modified, 'not saved')
  -- Eclipse closes a dirty editor only after asking, as for a plain :q (HostCommandRunner).
  t.eq({ { 'quit', false, {} } }, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'), 'the safety net did not close the editor behind the prompt')
  t.eq(2, #vim.api.nvim_list_wins())
end)

t.test('a host command anywhere in a chain goes to Eclipse; the others and refused ones stay Neovim\'s', function()
  start()
  t.type(':let g:a = 1 | echo 2<CR>') -- no host command: the line runs as typed
  t.type(':echo 1 | bd | let g:after = 1<CR>')
  t.type(':echo 1 |  tabn 3 | wa<CR>') -- spaces after | are Neovim's to skip
  t.eq({
    { 'bdelete', false, {} },
    { 'tabnext', false, { '3' } },
    { 'wall', false, {} },
  }, t.commands())
  t.eq(1, vim.g.a)
  t.eq(1, vim.g.after, 'the command after the host command ran')
  vim.cmd('vsplit')
  t.forget()
  t.type(':echo 1 | q foo<CR>') -- :q takes no argument: E488, from Neovim
  t.ok(vim.v.errmsg:find('E488', 1, true), vim.v.errmsg)
  t.eq({}, t.commands())
  t.eq(2, #vim.api.nvim_list_wins())
end)

t.test('a line Eclipse would refuse stays Neovim\'s', function()
  start()
  vim.cmd('vsplit') -- if :q foo were run, it would close a window, not end the test's Neovim
  t.type(':q foo<CR>') -- :q takes no argument: E488
  t.ok(vim.v.errmsg:find('E488', 1, true), 'Neovim reported it: ' .. vim.v.errmsg)
  t.type(':1,2tabn<CR>') -- a range where only a count fits
  t.type(':Eclipse nope<CR>')
  t.ok(vim.v.errmsg:find('E492: Not an Eclipse command: nope', 1, true), vim.v.errmsg)
  t.eq({}, t.commands())
  t.eq(2, #vim.api.nvim_list_wins(), 'nothing was closed')
end)

t.test(':bd with a range or numbers names the listed buffers it covers', function()
  start()
  local one = vim.api.nvim_get_current_buf()
  vim.cmd('badd two | badd three')
  local three = vim.fn.bufnr('three')
  t.type(':%bd<CR>')
  t.type((':%dbd<CR>'):format(three))
  t.type(':bd two<CR>')
  t.eq({
    { 'bdelete', false, { tostring(one), tostring(vim.fn.bufnr('two')), tostring(three) } },
    { 'bdelete', false, { tostring(three) } },
    { 'bdelete', false, { 'two' } },
  }, t.commands())
  t.eq(3, #vim.fn.getbufinfo({ buflisted = 1 }), 'Neovim deleted none of them: Eclipse closes the editors')
end)

t.test(':bd of a buffer number nobody has stays Neovim\'s, which says so', function()
  start()
  t.type(':99bd<CR>') -- a number after :bd is a range: no buffer in it
  t.eq({}, t.commands())
  t.ok(vim.v.errmsg:find('E16', 1, true), vim.v.errmsg) -- Invalid range
end)

t.test('a :quit Neovim runs itself (<Cmd>q) tells Eclipse through the QuitPre safety net', function()
  start()
  vim.cmd('vsplit') -- two windows, so the quit closes one instead of ending the test's Neovim
  local buf = vim.api.nvim_get_current_buf()
  vim.cmd('nnoremap <Space>q <Cmd>q<CR>')
  t.type('<Space>q')
  t.eq({}, t.commands(), '<Cmd> lines never reach CmdlineLeavePre')
  t.eq({ { buf } }, t.sent('eclipse_buffer_closed'))
end)

-- Not here: the command-line window (q:) closed by SETUP's CmdwinEnter. t.type ends a pending mode
-- by itself when the keys run out (see harness.lua), so the window would close either way;
-- NeovimSessionIntegrationTest.theCommandLineWindowClosesWithAMessage checks it with keys sent one
-- at a time.

-- ---- file names: the full path Neovim's own :edit or :write would use ----

--- A window working in /tmp/.../app (as the plug-in's :lcd to the project root), editing
--- app/src/Main.java. Returns the project folder.
local function editing_main_in_a_project()
  start()
  local app = vim.fn.tempname() .. '/app'
  vim.fn.mkdir(app .. '/src', 'p')
  -- The folder's one true spelling, as Eclipse gives a project's: links resolved (macOS: /var is
  -- /private/var) and, on Windows, short 8.3 names expanded. GitHub's Windows runner has its temp
  -- folder under C:/Users/RUNNER~1 (the user is runneradmin); with that spelling in :lcd, Neovim
  -- sent `:e ./notes.txt` as .../runneradmin/... but `:e notes.txt` as .../RUNNER~1/..., the same
  -- file spelled two ways. vim.fn.resolve keeps 8.3 names; the system's realpath does not.
  app = vim.fs.normalize(assert(vim.uv.fs_realpath(app)))
  vim.cmd.lcd(vim.fn.fnameescape(app))
  vim.cmd.file(vim.fn.fnameescape(app .. '/src/Main.java'))
  return app
end

t.test(':e name, ./name and ../name are relative to the window\'s folder, as in Neovim', function()
  local app = editing_main_in_a_project()
  t.type(':e notes.txt<CR>')
  t.type(':e ./notes.txt<CR>')
  t.type(':e ../other/x.txt<CR>')
  t.eq({
    { 'edit', false, { sent_path(app .. '/notes.txt') } },
    { 'edit', false, { sent_path(app .. '/notes.txt') } }, -- ./ is the same folder, not the file's
    { 'edit', false, { sent_path(vim.fn.fnamemodify(app, ':h') .. '/other/x.txt') } },
  }, t.commands())
end)

-- Completing a cloned repository's file named x|lua=... into :e escapes the | (x\|lua=...).
-- nvim_parse_cmd took that backslash away, so the :Eclipse line ran the rest as a command of its
-- own (0.2.1 security review). Now the name reaches Eclipse whole, and nothing runs.
t.test('a | or " in a name reaches Eclipse as part of the name, and nothing after it runs', function()
  local app = editing_main_in_a_project()
  vim.fn.setreg('a', 'clean')
  t.type([[:e x\|lua=vim.fn.setreg(string.char(97),string.char(80))<CR>]])
  t.type([[:e say\"hi<CR>]])
  t.eq({
    { 'edit', false, { sent_path(app .. '/x|lua=vim.fn.setreg(string.char(97),string.char(80))') } },
    { 'edit', false, { sent_path(app .. '/say"hi') } },
  }, t.commands())
  t.eq('clean', vim.fn.getreg('a'), 'the Lua after the | did not run')
end)

--- Makes a file named `name` in the window's folder and types `:<cmd> <prefix><Tab><CR>`, so that
--- Neovim's completion writes the name with its own escapes, as when you complete a name from a
--- cloned repository. Returns the folder.
local function complete_into(cmd, name, prefix)
  local app = editing_main_in_a_project()
  local f = assert(io.open(app .. '/' .. name, 'w'))
  f:write('hi\n')
  f:close()
  vim.o.wildmenu = false
  t.type(':' .. cmd .. ' ' .. prefix .. '<Tab><CR>')
  return app
end

-- 0.2.1 security review, file by file: nvim_parse_cmd also takes away the backslash before a line
-- break, so a completed name with one ended the :Eclipse line there and ran the rest. Such a name
-- is refused now, for :e, :wq and :x alike. (Not on Windows: a file name there may not hold a line
-- break, so completion cannot produce one, and the test cannot make the file.)
for _, cmd in ipairs({ 'e', 'wq', 'x' }) do
  t.test(':' .. cmd .. ' of a completed name with a line break is refused, and nothing in it runs', function()
    if vim.fn.has('win32') == 1 then
      t.skip('Windows names cannot hold a line break')
    end
    complete_into(cmd, 'notes\nlua=vim.g.ran=1', 'no')
    t.eq(nil, vim.g.ran, 'the Lua after the line break did not run')
    t.eq({}, t.commands(), 'nothing sent to Eclipse')
    t.ok(vim.fn.execute('messages'):find('line break is not supported', 1, true), 'the refusal is shown')
  end)
end

-- The same review: <f-args> made a completed name's doubled backslash a single one, which then
-- unescaped the backtick after it, and :Eclipse's second expandcmd() ran the rest in a shell, and
-- even put its output into the path Eclipse wrote. The name is expanded once now, from the parsed
-- line. (Backslashes in names are a Linux and macOS thing: on Windows the name is not legal.)
t.test('a completed name with a backslash and backticks reaches Eclipse literally; no shell runs', function()
  if vim.fn.has('win32') == 1 then
    t.skip('Windows names cannot hold a backslash')
  end
  local name = 'notes\\`touch MARK\\`.txt'
  local app = complete_into('x', name, 'no')
  t.eq({ { 'xit', false, { sent_path(app .. '/' .. name) } } }, t.commands())
  t.eq(0, vim.fn.filereadable(app .. '/MARK'), 'the shell command did not run')
end)

-- The same with a name legal on Windows too: completion escapes the backticks, and the name is
-- expanded once, so no shell runs (on Windows, cmd.exe would run mkdir).
t.test('a completed name with backticks reaches Eclipse literally; no shell runs', function()
  local name = 'notes`mkdir MARK`.txt'
  local app = complete_into('x', name, 'no')
  t.eq({ { 'xit', false, { sent_path(app .. '/' .. name) } } }, t.commands())
  t.eq(0, vim.fn.isdirectory(app .. '/MARK'), 'the shell command did not run')
end)

-- Skipped for x$HOME on Windows: there fnameescape() does not escape $, so completion writes
-- :e x$HOME, and Neovim's own :e opens xC:/Users/me/home as well; the plug-in does as Neovim does.
for _, name in ipairs({ 'x$HOME', 'a%b', 'my file.txt' }) do
  t.test('a completed name ' .. name .. ' keeps it: nothing is expanded a second time', function()
    if name:find('$', 1, true) and vim.fn.has('win32') == 1 then
      t.skip('on Windows fnameescape() leaves $ as it is, and :e expands it, as in Neovim')
    end
    local app = complete_into('e', name, name:sub(1, 1))
    t.eq({ { 'edit', false, { sent_path(app .. '/' .. name) } } }, t.commands())
  end)
end

t.test(':e a b is the one file "a b", as Neovim\'s :edit reads it', function()
  local app = editing_main_in_a_project()
  t.type(':e a b<CR>')
  t.eq({ { 'edit', false, { sent_path(app .. '/a b') } } }, t.commands())
end)

t.test(':e +cmd name sends the file alone, and the +cmd runs once Eclipse shows it', function()
  start()
  local _, a_name = t.document('a.txt', { 'one', 'two', 'three', 'four' })
  t.document('b.txt', { 'x' })
  t.forget()
  t.type(':e +3 ' .. vim.fn.fnameescape(a_name) .. '<CR>')
  t.eq({ { 'edit', false, { sent_path(a_name) } } }, t.commands(), 'no +3 for Eclipse')
  -- Eclipse opens a.txt: its attach push enters the buffer, then places the cursor.
  vim.cmd.buffer(vim.fn.bufnr(a_name))
  t.eq(true, t.run('GO_TO_LAST_POSITION', 'false', tostring(vim.api.nvim_get_current_buf()), tostring(vim.api.nvim_get_current_win())), 'the +cmd ran')
  t.eq(3, vim.fn.line('.'))
  t.eq(false, t.run('GO_TO_LAST_POSITION', 'false', tostring(vim.api.nvim_get_current_buf()), tostring(vim.api.nvim_get_current_win())), 'only once')

  t.forget()
  t.type(':e ++ff=unix + ' .. vim.fn.fnameescape(a_name) .. '<CR>') -- + alone: the last line
  t.eq({ 'edit' }, vim.tbl_map(function(c) return c[1] end, t.commands()))
  t.eq(4, vim.fn.line('.'), 'the current file: run at once')
end)

t.test(':e +cmd that fails says so, one that moves windows keeps its move, and from a float it stays there', function()
  start()
  local a, a_name = t.document('a.txt', { 'one', 'two', 'three' })
  local b = t.document('b.txt', { 'x' })
  local function go() -- as the attach push, for the document in the window it is in
    return t.run('GO_TO_LAST_POSITION', 'false', tostring(vim.fn.bufnr(a_name)), tostring(vim.fn.bufwinid(a_name)))
  end
  local function open_with(command)
    vim.cmd.buffer(b)
    t.type(':e +' .. command .. ' ' .. vim.fn.fnameescape(a_name) .. '<CR>')
    vim.cmd.buffer(vim.fn.bufnr(a_name))
  end
  open_with('nosuchcmd')
  vim.v.errmsg = ''
  t.eq(true, go(), 'the step goes on')
  t.wait_for('the error, shown', function() return vim.v.errmsg:find('E492', 1, true) ~= nil end)

  open_with('wincmd\\ w')
  local here = vim.api.nvim_get_current_win()
  local other = vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), false, { split = 'right' })
  t.eq(true, go())
  t.eq(other, vim.api.nvim_get_current_win(), 'the +cmd moved Neovim')
  vim.api.nvim_set_current_win(here)
  vim.api.nvim_win_close(other, true)

  open_with('3')
  local float = vim.api.nvim_open_win(vim.api.nvim_create_buf(false, true), true,
    { relative = 'editor', row = 1, col = 1, width = 5, height = 1 })
  t.eq(true, go())
  t.eq(float, vim.api.nvim_get_current_win(), 'Neovim stays in the float')
  t.eq(3, vim.api.nvim_win_get_cursor(here)[1], "the +cmd ran in the document's window")
  vim.api.nvim_win_close(float, true)
  t.eq(a, vim.api.nvim_win_get_buf(here))

  -- A failed +cmd stops a macro, as any failed command does: its next key must not run.
  vim.api.nvim_win_set_cursor(here, { 1, 0 })
  vim.fn.setreg('q', ':e +nosuchcmd ' .. vim.fn.fnameescape(a_name) .. '\rdd')
  pcall(t.type, '@q')
  t.eq({ 'one', 'two', 'three' }, vim.api.nvim_buf_get_lines(a, 0, -1, false))
end)

-- Wildcards, as Neovim's :edit takes them (expandcmd(), the same expansion): one match opens it,
-- several are E77 and nothing is sent, none edits the name as typed (a new file; E480 on Windows),
-- and an escaped wildcard is a literal character (not on Windows). 'wildignore' leaves out what it
-- names, as in Vim.
t.test(':e with wildcards opens the one match, refuses several with E77, and takes no match as the name', function()
  local app = editing_main_in_a_project()
  -- Two cases differ on Windows, in Neovim's own :e as here. A pattern with no match is E480
  -- there, nothing opened, where elsewhere it is taken as the name as typed. And an escaped *
  -- (:e c\*d.txt) names the file c*d.txt only elsewhere: on Windows no file name holds a *, and \ is
  -- a separator.
  local unix = vim.fn.has('win32') == 0
  local escaped = unix
  local files = { 'a1.txt', 'a2.txt', 'b.txt', 'skip.log' }
  if escaped then
    table.insert(files, 'c*d.txt')
  end
  for _, f in ipairs(files) do
    vim.fn.writefile({}, app .. '/' .. f)
  end
  t.type(':e b*.txt<CR>')
  t.type(':e a*.txt<CR>')
  t.type(':e z*.txt<CR>')
  if escaped then
    t.type(':e c\\*d.txt<CR>')
  end
  vim.o.wildignore = '*.log'
  t.type(':e skip*<CR>')
  local expected = { { 'edit', false, { sent_path(app .. '/b.txt') } } }
  if unix then
    table.insert(expected, { 'edit', false, { sent_path(app .. '/z*.txt') } }) -- no match: the name as typed, as Vim's :e
  end
  if escaped then
    table.insert(expected, { 'edit', false, { sent_path(app .. '/c*d.txt') } })
  end
  if unix then
    table.insert(expected, { 'edit', false, { sent_path(app .. '/skip*') } }) -- 'wildignore' hides skip.log: no match
  end
  t.eq(expected, t.commands(), 'nothing is sent for a*.txt')
  if not unix then
    t.ok(vim.fn.execute('messages'):find('E480', 1, true), 'no match on Windows: E480 is shown, as Neovim\'s :e')
  end
  t.ok(vim.fn.execute('messages'):find('E77', 1, true), 'several matches: E77 is shown')
end)

-- :file name typed renames the file in Eclipse (editor/FileRenames): a name with a folder is read as
-- :e reads it (a full path), one without is put beside the file, and Neovim's buffer is never renamed. :file alone shows the file's info, and
-- :0file (which takes the name away) is Neovim's, whose rename the document buffer puts back.
t.test(':file name goes to Eclipse as a full path; :file alone and :0file stay Neovim\'s', function()
  local app = editing_main_in_a_project()
  vim.b.neovim4eclipse_file = vim.api.nvim_buf_get_name(0) -- an editor's document buffer
  local before = vim.api.nvim_buf_get_name(0)
  t.type(':file docs/Notes.txt<CR>')
  t.type(':file<CR>')
  t.type(':file Util.java<CR>')
  t.eq({
    { 'file', false, { sent_path(app .. '/docs/Notes.txt') } }, -- with a folder: as :e reads it
    { 'file', false, { sent_path(app .. '/src/Util.java') } }, -- without: beside the file, a rename in place
  }, t.commands(), 'nothing for :file alone')
  t.eq(before, vim.api.nvim_buf_get_name(0), "Neovim's buffer keeps its name: Eclipse renames, the buffer follows")
end)

-- :file takes no ++opt, in Vim as here: `:file ++p docs/x` names "++p docs/x" (Neovim's own
-- :file names the buffer so), not docs/x with ++p. :Eclipse file typed by hand is read as :file
-- is: one name, beside the file when it has no folder.
t.test(':file ++p x is the name "++p x"; :Eclipse file by hand reads its name as :file does', function()
  local app = editing_main_in_a_project()
  vim.b.neovim4eclipse_file = vim.api.nvim_buf_get_name(0)
  t.type(':file ++p docs/x<CR>')
  t.type(':Eclipse file Util.java<CR>')
  t.type(':Eclipse file a  b<CR>')
  t.eq({
    { 'file', false, { sent_path(app .. '/++p docs/x') } },
    { 'file', false, { sent_path(app .. '/src/Util.java') } },
    { 'file', false, { sent_path(app .. '/src/a  b') } }, -- both spaces, as :file a  b
  }, t.commands())
  -- In a buffer that is no editor's document (a picker's preview of lib/x.txt), a name without a
  -- folder is not put beside that buffer's name: it is read against the window's folder.
  local preview = vim.api.nvim_create_buf(false, true)
  vim.api.nvim_buf_set_name(preview, app .. '/lib/x.txt')
  vim.api.nvim_set_current_buf(preview)
  t.forget()
  t.type(':Eclipse file y.txt<CR>')
  t.eq({ { 'file', false, { sent_path(app .. '/y.txt') } } }, t.commands())
end)

-- The file's folder is joined as a path, never expanded as text: in a folder whose name holds a
-- backtick (a cloned repository's), a name with a wildcard character runs no shell.
t.test(':file name beside a file in a folder named with a backtick runs nothing', function()
  local app = editing_main_in_a_project()
  local odd = app .. '/d`touch RAN`x'
  vim.fn.mkdir(odd, 'p')
  vim.cmd.file(vim.fn.fnameescape(odd .. '/a.txt'))
  vim.b.neovim4eclipse_file = vim.api.nvim_buf_get_name(0)
  vim.cmd.lcd(vim.fn.fnameescape(odd))
  t.type(":file don't.txt<CR>")
  t.eq({ { 'file', false, { sent_path(odd .. "/don't.txt") } } }, t.commands())
  t.eq(0, vim.fn.filereadable(odd .. '/RAN'), 'no shell ran the folder name')
end)

-- Decided from the buffer that is current: in a picker's preview or a scratch buffer (no
-- editor's document), :file is Neovim's and renames that buffer, not the editor's file (a
-- floating window: windows_spec).
t.test(':file name in a buffer that is no editor\'s document stays Neovim\'s', function()
  editing_main_in_a_project()
  local scratch = vim.api.nvim_create_buf(false, true)
  vim.api.nvim_set_current_buf(scratch)
  t.type(':file notes.md<CR>')
  t.eq({}, t.commands(), 'nothing sent to Eclipse')
  t.ok(vim.api.nvim_buf_get_name(scratch):find('notes.md', 1, true), 'Neovim named the scratch buffer')
end)

t.test('%, ~ and $HOME are expanded as Neovim\'s :edit expands them; # without one is E194', function()
  local app = editing_main_in_a_project()
  t.type(':e %:h/Util.java<CR>')
  t.type(':e ~/a.txt<CR>')
  t.type(':e #<CR>')
  t.eq({
    { 'edit', false, { sent_path(app .. '/src/Util.java') } }, -- beside Main.java
    { 'edit', false, { sent_path(vim.fn.expand('~') .. '/a.txt') } },
  }, t.commands(), 'nothing is sent for #')
  t.ok(vim.fn.execute('messages'):find('E194', 1, true), 'the error is shown')
end)

t.test(':wq name and :x name get the same full path as :w name; ++p stays', function()
  local app = editing_main_in_a_project()
  t.type(':wq copy.txt<CR>')
  t.type(':x ++p out/copy.txt<CR>')
  t.eq({
    { 'wq', false, { sent_path(app .. '/copy.txt') } },
    { 'xit', false, { '++p', sent_path(app .. '/out/copy.txt') } },
  }, t.commands())
end)

-- :Eclipse edit typed by hand reads the rest of the line as :e does: one name, spaces as typed,
-- an escaped space a space, its ++opt and +cmd words before it.
t.test(':Eclipse edit by hand reads its name as :e does', function()
  local app = editing_main_in_a_project()
  t.type(':Eclipse edit a  b.txt<CR>')
  t.type(':Eclipse edit ++ff=unix c\\ d.txt<CR>')
  t.type(':Eclipse wq out/e  f.txt<CR>')
  t.eq({
    { 'edit', false, { sent_path(app .. '/a  b.txt') } },
    { 'edit', false, { '++ff=unix', sent_path(app .. '/c d.txt') } },
    { 'wq', false, { sent_path(app .. '/out/e  f.txt') } },
  }, t.commands())
end)

t.test(':wq, :x and :exit take no +cmd: a leading + is part of the file name, as in Vim', function()
  local app = editing_main_in_a_project()
  vim.g.ran = nil
  vim.api.nvim_create_user_command('Ran', 'let g:ran = 1', {})
  t.type(':x +Ran<CR>')
  t.type(':wq ++p +Ran<CR>')
  t.type(':exit +3 a.txt<CR>')
  t.type(':Eclipse xit +Ran<CR>') -- typed by hand: expanded as a name too
  t.eq({
    { 'xit', false, { sent_path(app .. '/+Ran') } },
    { 'wq', false, { '++p', sent_path(app .. '/+Ran') } },
    { 'exit', false, { sent_path(app .. '/+3 a.txt') } },
    { 'xit', false, { sent_path(app .. '/+Ran') } },
  }, t.commands())
  t.eq(nil, vim.g.ran, ':Ran never ran')
end)

--- The names of the commands sent to Eclipse, with a ! for a bang: { 'edit', 'edit!' }.
local function sent_names()
  return vim.tbl_map(function(c)
    return c[1] .. (c[2] and '!' or '')
  end, t.commands())
end

t.test(':e of a file another editor has open is Neovim\'s :edit, so :e # toggles as in one window', function()
  start()
  local a, a_name = t.document('a.txt')
  local b = t.document('b.txt')
  t.forget()

  t.type(':e ' .. vim.fn.fnameescape(a_name) .. '<CR>')
  t.eq({}, t.commands(), 'not sent to Eclipse')
  t.eq(a, vim.api.nvim_get_current_buf(), 'Neovim entered a.txt (Eclipse follows into its editor)')
  t.type(':e #<CR>')
  t.eq(b, vim.api.nvim_get_current_buf())
  t.type(':e #<CR>')
  t.eq(a, vim.api.nvim_get_current_buf(), ':e # toggles')
  t.type('<C-o>')
  t.eq(b, vim.api.nvim_get_current_buf(), 'each :e is a jump, as in Vim')
  t.eq({}, t.commands())
end)

t.test(':e of an open file in other case (where names ignore case) or through a link is that file', function()
  start()
  vim.o.fileignorecase = true -- as on Windows and macOS (PATHS reads it)
  local a, a_name = t.document('a.txt')
  t.document('b.txt')
  t.forget()
  t.type(':e ' .. vim.fn.fnameescape(vim.fs.dirname(a_name) .. '/A.TXT') .. '<CR>')
  t.eq({}, t.commands(), 'other case: not sent to Eclipse')
  t.eq(a, vim.api.nvim_get_current_buf())
  vim.o.fileignorecase = false
  local link = vim.fn.tempname()
  if vim.uv.fs_symlink(vim.fs.dirname(a_name), link, { dir = true, junction = true }) then
    t.type(':e #<CR>')
    t.forget()
    t.type(':e ' .. vim.fn.fnameescape(link .. '/a.txt') .. '<CR>')
    t.eq({}, t.commands(), 'through a link (a junction on Windows): not sent to Eclipse')
    t.eq(a, vim.api.nvim_get_current_buf())
  end
end)

t.test('Eclipse still runs :e of a file without an editor, :e!, :e +cmd, :e ++opt and :e %', function()
  start()
  local _, a_name = t.document('a.txt')
  t.document('b.txt')
  local name = vim.fn.fnameescape(a_name)
  t.forget()

  t.type(':e ' .. vim.fn.fnameescape(vim.fn.tempname() .. '-new.txt') .. '<CR>') -- no editor: only Eclipse makes one
  t.type(':e! ' .. name .. '<CR>')
  t.type(':e +2 ' .. name .. '<CR>')
  t.type(':e ++ff=unix ' .. name .. '<CR>')
  t.type(':e %<CR>') -- the current file: Neovim's :edit would read it again
  t.eq({ 'edit', 'edit!', 'edit', 'edit', 'edit' }, sent_names())
end)

t.test(':e of a document whose buffer Neovim has not loaded goes to Eclipse', function()
  start()
  local a, a_name = t.document('a.txt')
  t.document('b.txt')
  vim.api.nvim_buf_call(a, function()
    vim.cmd('silent! bunload!')
  end)
  t.ok(not vim.api.nvim_buf_is_loaded(a), 'a.txt unloaded')
  t.forget()
  t.type(':e ' .. vim.fn.fnameescape(a_name) .. '<CR>')
  t.eq({ 'edit' }, sent_names())
end)

t.test(':e alone and :e! are left as they are', function()
  editing_main_in_a_project()
  t.type(':e<CR>')
  t.type(':e!<CR>')
  t.eq({ { 'edit', false, {} }, { 'edit', true, {} } }, t.commands())
end)

t.test('a mapping or a macro that runs a host command leaves your history as it was', function()
  start()
  vim.cmd('nnoremap <Space>q :tabn 3<CR>')
  vim.fn.setreg('a', ':tabn 4\r')
  t.type(':echo 1<CR>')
  t.type('<Space>q')
  t.type('@a')
  t.eq({ { 'tabnext', false, { '3' } }, { 'tabnext', false, { '4' } } }, t.commands())
  t.eq('echo 1', vim.fn.histget(':', -1), 'Neovim recorded neither line, so nothing was replaced')
  t.type(':tabn 2<CR>')
  t.eq('tabn 2', vim.fn.histget(':', -1), 'a typed line still goes in as typed')
  t.eq('echo 1', vim.fn.histget(':', -2))
end)

t.test('a typed line already in the history is put back as typed, at the end', function()
  start()
  t.type(':tabn 3<CR>')
  t.type(':echo 1<CR>')
  t.type(':tabn 3<CR>')
  t.eq('tabn 3', vim.fn.histget(':', -1))
  t.eq('echo 1', vim.fn.histget(':', -2))
end)

t.test(':e of a file another editor has open keeps the line as typed in the history', function()
  start()
  local a, a_name = t.document('a.txt')
  t.document('b.txt')
  t.forget()
  local line = 'e ' .. vim.fn.fnameescape(a_name)
  t.type(':' .. line .. '<CR>')
  t.eq(a, vim.api.nvim_get_current_buf(), 'Neovim entered a.txt')
  t.eq(line, vim.fn.histget(':', -1), 'not the :buffer it ran')
  t.type(':echo 1<CR>')
  vim.cmd('Eclipse tabnext') -- as <Cmd>Eclipse tabnext<CR> runs it: nothing of the :e is left
  t.eq('echo 1', vim.fn.histget(':', -1))
  t.eq(line, vim.fn.histget(':', -2))
  t.eq({ { 'tabnext', false, {} } }, t.commands())
end)

t.test('a line that never got to its :Eclipse leaves nothing for the history at a later one', function()
  start()
  t.type(':foo | tabn 3<CR>') -- E492 for foo: its :Eclipse tabnext never runs
  t.type(':echo 1<CR>')
  vim.cmd('Eclipse tabnext') -- as <Cmd>Eclipse tabnext<CR> runs it
  t.eq('echo 1', vim.fn.histget(':', -1), 'your last line stays')
end)

t.test(':e of a file another editor has open is Neovim\'s :buffer: its error stops the rest of the line', function()
  start()
  local a, a_name = t.document('a.txt')
  local b = t.document('b.txt')
  vim.bo[b].modified = true
  vim.o.hidden = false -- so that leaving the changed b.txt is E37, as in Vim
  t.forget()
  local line = 'e ' .. vim.fn.fnameescape(a_name) .. ' | let g:after = 1'
  pcall(t.type, ':' .. line .. '<CR>')
  t.eq(b, vim.api.nvim_get_current_buf(), 'E37: still in b.txt')
  t.eq(nil, vim.g.after, 'the command after the | did not run')
  t.eq(line, vim.fn.histget(':', -1), 'the history keeps the line as typed')
  vim.bo[b].modified = false
  vim.o.hidden = true
  t.type(':e ' .. vim.fn.fnameescape(a_name) .. ' | let g:after = 1<CR>')
  t.eq({ a, 1 }, { vim.api.nvim_get_current_buf(), vim.g.after }, 'without the error both run')
  t.eq({}, t.commands())
end)

t.test('an entry a plug-in added since is not taken for the replacement', function()
  start()
  t.type(':foo | tabn 3<CR>') -- E492 for foo: its :Eclipse tabnext never runs
  vim.fn.histadd(':', 'from a plug-in')
  vim.cmd('Eclipse tabnext')
  t.eq('from a plug-in', vim.fn.histget(':', -1))
end)

t.test(':keepalt and :keepjumps before :e of a file another editor has open still apply', function()
  start()
  local a, a_name = t.document('a.txt')
  local b = t.document('b.txt')
  local other = t.document('other.txt')
  vim.cmd('buffer ' .. b)
  vim.cmd('keepjumps buffer ' .. other)
  vim.cmd('buffer ' .. b) -- now b.txt, its alternate other.txt
  t.forget()
  t.type(':keepalt e ' .. vim.fn.fnameescape(a_name) .. '<CR>')
  t.eq(a, vim.api.nvim_get_current_buf())
  t.eq(other, vim.fn.bufnr('#'), 'keepalt: the alternate file is still other.txt')
  local jumps = #vim.fn.getjumplist()[1]
  t.type(':keepjumps e #<CR>')
  t.eq(other, vim.api.nvim_get_current_buf(), ':e # is other.txt: keepalt kept it')
  t.eq(jumps, #vim.fn.getjumplist()[1], 'keepjumps: no jump added')
  -- silent!: an error of the :buffer (E37, a changed buffer) is not shown and does not stop the
  -- line, as Vim's :silent! e does.
  vim.bo[other].modified = true
  vim.o.hidden = false
  t.type(':silent! e ' .. vim.fn.fnameescape(a_name) .. ' | let g:after = 1<CR>')
  t.eq({ other, 1 }, { vim.api.nvim_get_current_buf(), vim.g.after }, 'E37 kept other.txt, the line went on')
  vim.bo[other].modified = false
  t.eq({}, t.commands())
end)

t.test(':noautocmd e of a file another editor has open still lets Eclipse follow (BufEnter)', function()
  start()
  local a, a_name = t.document('a.txt')
  t.document('b.txt')
  local entered = {}
  vim.api.nvim_create_autocmd('BufEnter', { callback = function(ev) entered[#entered + 1] = ev.buf end })
  t.type(':noautocmd e ' .. vim.fn.fnameescape(a_name) .. '<CR>')
  t.eq(a, vim.api.nvim_get_current_buf())
  t.eq({ a }, entered, 'BufEnter fired, which Eclipse follows')
end)

t.test(':e with a backtick expression in its name runs it once', function()
  start()
  t.document('b.txt')
  vim.g.counted = 0
  vim.cmd([[
    function! CountedName()
      let g:counted += 1
      return 'counted.txt'
    endfunction
  ]])
  t.forget()
  t.type(':e `=CountedName()`<CR>')
  t.eq(1, vim.g.counted, 'expanded once, by the open-file check and the :Eclipse line together')
  t.eq({ { 'edit', false, { sent_path(vim.fn.getcwd() .. '/counted.txt') } } }, t.commands())
end)

t.test('a file name after a | is read when its command runs: :cd first, then :e', function()
  start()
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir .. '/sub', 'p')
  vim.cmd.cd(dir)
  t.type(':cd sub | e x.txt<CR>')
  -- :cd resolves the folder (on macOS /var/... becomes /private/var/...), so the sent name is
  -- compared by the path rule, not as text.
  local sent = t.commands()
  t.eq({ { 'edit', false } }, vim.tbl_map(function(c) return { c[1], c[2] } end, sent), vim.inspect(sent))
  t.eq(1, #sent[1][3], vim.inspect(sent[1][3]))
  t.same_file(dir .. '/sub/x.txt', sent[1][3][1], 'sub/x.txt, as in Vim')
  t.eq('cd sub | e x.txt', vim.fn.histget(':', -1), 'the history keeps the line as typed')
end)

t.test(':e two | e # comes back: # is read after the first :e ran', function()
  start()
  local _, one_name = t.document('one.txt')
  local two, two_name = t.document('two.txt')
  vim.cmd('buffer ' .. vim.fn.bufnr(one_name)) -- in one.txt, its alternate file two.txt
  t.forget()
  t.type(':e ' .. vim.fn.fnameescape(two_name) .. ' | e #<CR>')
  t.eq(vim.fn.bufnr(one_name), vim.api.nvim_get_current_buf(), 'into two.txt (open in another editor) and back')
  t.eq({}, t.commands(), 'both :buffer, Neovim\'s, nothing for Eclipse to open')
  t.eq(two, vim.fn.bufnr('#'), 'read at Enter, # was two.txt, and the line ended there')
end)

t.test('an error of an Eclipse command stops the rest of the line; :silent! lets it go on', function()
  start()
  vim.g.after = nil
  pcall(t.type, ':e # | let g:after = 1<CR>') -- no alternate file: E194
  t.eq(nil, vim.g.after, 'the let did not run')
  t.ok(vim.v.errmsg:find('E194', 1, true), vim.v.errmsg)
  t.type(':silent! e # | let g:after = 2<CR>')
  t.eq(2, vim.g.after, ':silent! goes on, as in Vim')
  t.eq({}, t.commands())
end)

t.test('a refusal belongs to its own command only, wherever it is on the line', function()
  start()
  local host = package.loaded['neovim4eclipse.host_commands']
  host.refuse('tabonly', function()
    return 'refused here'
  end)
  t.forget()
  pcall(t.type, ':tabn 2 | tabonly | tabn 3<CR>')
  t.eq({ { 'tabnext', false, { '2' } } }, t.commands(), 'tabn 2 ran; tabonly refused; tabn 3 not run after the error')
  t.ok(vim.v.errmsg:find('tabonly: refused here', 1, true), vim.v.errmsg)
end)

t.test('a Ctrl-V before a | in a name runs no second command (the text rides as hex)', function()
  start()
  vim.g.pwn = nil
  t.type(':e x<C-v><C-v>|let g:pwn = 2<CR>')
  t.eq(nil, vim.g.pwn, 'nothing after the escaped | ran')
  t.eq('edit', t.commands()[1][1])
end)

t.test('a line break between two commands, one of them Eclipse\'s: refused, and nothing in it runs', function()
  start()
  vim.g.counted = 0
  vim.cmd([[
    function! CountedName()
      let g:counted += 1
      return 'counted.txt'
    endfunction
  ]])
  vim.g.after = nil
  pcall(t.type, ':e `=CountedName()`<C-v><C-j>let g:after = 1<CR>')
  t.eq(0, vim.g.counted, 'the name was not expanded')
  t.eq(nil, vim.g.after)
  t.ok(vim.v.errmsg:find('line break is not supported', 1, true), vim.v.errmsg)
  t.eq('e `=CountedName()`' .. string.char(10) .. 'let g:after = 1', vim.fn.histget(':', -1),
    'the history keeps the line as typed')
  t.eq({}, t.commands())
end)

t.test('a name\'s escaped space before a | stays in the name', function()
  start()
  t.type(':e a\\ | tabn 2<CR>')
  t.eq({ { 'edit', false, { sent_path(vim.fn.getcwd() .. '/a ') } }, { 'tabnext', false, { '2' } } }, t.commands())
end)

t.test('whether a command is Neovim\'s is decided when it runs: :b 3 | file x renames buffer 3\'s file', function()
  start()
  local doc = t.document('a.txt')
  vim.cmd('enew') -- a scratch buffer: :file here would be Neovim's own
  t.forget()
  t.type(':b ' .. doc .. ' | file new.txt<CR>')
  t.eq(doc, vim.api.nvim_get_current_buf())
  t.eq('file', (t.commands()[1] or {})[1], 'Eclipse renames the document\'s file')
end)

t.test('a line break anywhere refuses a line with a command for Eclipse; a line without one runs', function()
  start()
  vim.cmd('vsplit') -- if a q were Neovim's, it would close a window
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' })
  for _, keys in ipairs({
    ':e a\\|<C-v><C-j>tabn 2<CR>', -- an escaped | before the line break
    ':q|<C-v><C-j>q<CR>',
    ':g/x/p<C-v><C-j>q<CR>', -- Neovim's parse keeps the q in :g's argument; its run splits there
    ':silent !echo<C-v><C-j>q<CR>', -- the same for :!
    ':echo 1<C-v><C-j>q<CR>', -- the line break first, the Eclipse command after it
    ':echo "a<C-v><C-j>" | q<CR>', -- in a string: the part after it alone (`" | q`) looks a comment
    ':let g:s = "a<C-v><C-j>" | q<CR>',
    ':echo "a<C-v><C-j>b" | q<CR>',
  }) do
    vim.v.errmsg = ''
    pcall(t.type, keys)
    t.ok(vim.v.errmsg:find('line break is not supported', 1, true), keys .. ': ' .. vim.v.errmsg)
  end
  t.eq({}, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'), 'no q reached Neovim')
  t.eq(2, #vim.api.nvim_list_wins())
  vim.g.after = nil
  t.type(':let g:after = 1<C-v><C-j>let g:after += 1<CR>') -- none of Eclipse's: Neovim's, as typed
  t.eq(2, vim.g.after)
end)

-- ---- where the line is cut: Neovim's parser, and the few cases it does not decide ----

t.test('a | with no command before it (q | | q) leaves both q to Eclipse', function()
  start()
  vim.cmd('vsplit') -- if a q were Neovim's, it would close a window
  -- A | with no command before it is :print in Vim (`:|`), so the buffer needs a line to print:
  -- on an empty one it fails (E749) and stops the line, as Neovim's own run does.
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' })
  t.type(':q | | q<CR>')
  t.type(':| :  q<CR>') -- :print first, then colons and spaces before the q
  t.eq({
    { 'quit', false, {} },
    { 'quit', false, {} },
    { 'quit', false, {} },
  }, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'), 'no :quit reached Neovim')
  t.eq(2, #vim.api.nvim_list_wins())
end)

t.test(':r !cmd keeps the | after it for the shell, as Neovim runs it, so nothing after it is cut off', function()
  start()
  vim.cmd('vsplit')
  -- Neovim runs `echo x | q` in the shell (:help :bar), though nvim_parse_cmd splits at the |:
  -- the q is the shell's, never a command of Eclipse's or Neovim's.
  pcall(t.type, ':silent r !echo x | q<CR>')
  t.eq('silent r !echo x | q', vim.fn.getreg(':'), 'the line ran as typed, not cut')
  t.eq({}, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'))
  t.eq(2, #vim.api.nvim_list_wins())
end)

t.test('a part Neovim cannot parse with a | after it is refused, so nothing after it escapes', function()
  start()
  vim.cmd('vsplit')
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'one', 'two', 'three' })
  -- A bare range before a |: nvim_parse_cmd cannot read `3 | q`, so the q could be Neovim's.
  pcall(t.type, ':3 | q<CR>')
  t.ok(vim.v.errmsg:find('E492', 1, true), vim.v.errmsg)
  -- A mark the line sets first: unreadable at Enter, refused when it runs (the rest is one :Eclipse).
  vim.v.errmsg = ''
  pcall(t.type, ":2mark a | 'a,'ad | q<CR>")
  t.ok(vim.v.errmsg:find('more than one command', 1, true), vim.v.errmsg)
  t.eq({ 'one', 'two', 'three' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'nothing deleted')
  t.eq({}, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'))
  t.eq(2, #vim.api.nvim_list_wins())
  -- Alone, with nothing after it, such a part is Neovim's as typed.
  t.type(':3<CR>')
  t.eq(3, vim.fn.line('.'))
end)

t.test('Neovim runs the line by its own rules: an error stops it with its own message, a :try catches', function()
  start()
  vim.cmd('vsplit')
  pcall(t.type, ':b 999 | q<CR>')
  t.eq('E86: Buffer 999 does not exist', vim.v.errmsg, 'Neovim\'s own message, nothing in front')
  t.eq({}, t.commands(), 'the error stopped the line before the q')
  vim.g.caught = nil
  t.type(':try | e # | catch | let g:caught = 1 | endtry<CR>') -- no alternate file: E194
  t.eq(1, vim.g.caught, 'the :try on one line caught the Eclipse command\'s error')
  t.type(':try | tabn 3 | endtry<CR>')
  t.eq({ { 'tabnext', false, { '3' } } }, t.commands(), 'and ran the one inside it')
end)

t.test(':r!cmd with a | after it is refused (its parse loses the !); ++opt before a !cmd is the shell\'s', function()
  start()
  vim.cmd('vsplit')
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' })
  vim.v.errmsg = ''
  pcall(t.type, ':r!echo x | q<CR>')
  t.ok(vim.v.errmsg:find('more than one command', 1, true), vim.v.errmsg)
  t.eq({ 'x' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'no shell ran')
  pcall(t.type, ':silent r ++bin !echo y | q<CR>') -- the | q is the shell's, as Neovim runs it
  t.eq('silent r ++bin !echo y | q', vim.fn.getreg(':'), 'the line ran as typed, not cut')
  pcall(t.type, ':silent w ++bin!cat | q<CR>') -- ++bin ends at the !, as Neovim reads it
  t.eq('silent w ++bin!cat | q', vim.fn.getreg(':'), 'the line ran as typed, not cut')
  pcall(t.type, ':silent r ++edit!echo y | q<CR>')
  t.eq('silent r ++edit!echo y | q', vim.fn.getreg(':'), 'the line ran as typed, not cut')
  t.eq({}, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'))
  t.eq(2, #vim.api.nvim_list_wins())
  -- A ! the parse holds (a bang, :silent!) is no shell: the line is cut as usual.
  eclipse_saves()
  t.document('A.txt', { 'a' })
  t.type(':w! | tabn 2<CR>')
  t.type(':silent! w | tabn 3<CR>')
  t.eq({ { 'tabnext', false, { '2' } }, { 'tabnext', false, { '3' } } }, t.commands())
end)

t.test('a comment after a | takes the rest of the line, as in Vim', function()
  start()
  vim.cmd('vsplit')
  vim.v.errmsg = ''
  t.type(':" a note | q<CR>')
  t.type(':echo 1 | " a note | q<CR>')
  t.eq('', vim.v.errmsg)
  t.eq({}, t.commands())
  t.eq(2, #vim.api.nvim_list_wins())
end)

t.test('a command left to Neovim keeps an escaped line break in its name: no second command runs', function()
  start()
  vim.cmd('enew') -- a scratch buffer: :file here is Neovim's own
  vim.g.pwn = nil
  -- Typed, such a line is refused for its line break (CmdlineLeavePre). :Eclipse ++run itself
  -- must hold too: it runs the text as one command line (nvim_command), where vim.cmd split it
  -- at the line break and ran the second line.
  local text = 'file a' .. string.char(92, 10) .. 'let g:pwn = 1'
  local hex = text:gsub('.', function(c)
    return ('%02x'):format(c:byte())
  end)
  pcall(t.type, ':Eclipse ++run ' .. hex .. '<CR>')
  t.eq(nil, vim.g.pwn, 'nothing after the escaped line break ran')
  t.eq({}, t.commands())
end)

t.test('a shell command or a comment with a line break after it is refused: Neovim ends them there', function()
  start()
  vim.cmd('vsplit')
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' })
  for _, keys in ipairs({
    ':silent r !echo y<C-v><C-j>q<CR>',
    ':silent w !cat<C-v><C-j>q<CR>',
    ':silent r ++bin !echo y<C-v><C-j>q<CR>',
    ':" a note<C-v><C-j>q<CR>',
    ':echo 1 | " a note<C-v><C-j>q<CR>',
  }) do
    vim.v.errmsg = ''
    pcall(t.type, keys)
    t.ok(vim.v.errmsg ~= '', keys .. ' was refused')
  end
  t.eq({ 'x' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'no shell ran')
  t.eq({}, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'), 'no q reached Neovim')
  t.eq(2, #vim.api.nvim_list_wins())
end)

-- ---- the table: every rule of the cut, one line each ----

-- Each row: the keys after `:`, and what becomes of the line: the names of the commands Eclipse
-- gets (in order), 'refused' and the error it gives (nothing for Eclipse), or 'neovim' (Neovim ran it as typed,
-- nothing for Eclipse). A new case found in a review is one more row. <C-v><C-j> types a line break.
local CUT_CASES = {
  { 'tabn 2 | tabn 3', { 'tabnext', 'tabnext' } },
  { 'echo 1 | tabn 2', { 'tabnext' } }, -- Neovim's command kept, Eclipse's handed over
  { 'echo "a|b" | tabn 2', { 'tabnext' } }, -- a | in a string is no cut
  { 'q | | q', { 'quit', 'quit' } }, -- a bare | is :print, kept, and skipped
  { '| q', { 'quit' } },
  { '  :  tabn 2', { 'tabnext' } },
  { 'tabn 2 |', { 'tabnext' } },
  { 'try | tabn 2 | endtry', { 'tabnext' } }, -- Neovim runs the :try
  { 'tabn 2 " c | q', { 'tabnext' } }, -- a comment after a command hides the q
  { '" c | q', 'neovim' }, -- a comment line
  { 'echo 1 | " c | q', 'neovim' }, -- a comment after a |
  { 'silent r !echo x | q', 'neovim' }, -- the | q is the shell's
  { 'silent r ++bin!echo x | q', 'neovim' }, -- ++bin ends at the !
  { 'silent w !cat | q', 'neovim' },
  { 'r!echo x | q', 'refused', 'more than one command' }, -- the parse loses the !: no guess
  { '3 | q', 'refused', 'E492' }, -- a bare range: Neovim's parser cannot read it
  { 'b 999 | q', 'refused', 'E86' }, -- Neovim's own error stops the line (E86)
  { 'echo 1<C-v><C-j>echo 2', 'neovim' }, -- a line break, nothing for Eclipse
  { 'echo 1<C-v><C-j>tabn 2', 'refused', 'line break is not supported' }, -- a line break and a command for Eclipse
  { 'g/x/p<C-v><C-j>q', 'refused', 'line break is not supported' },
  { 'echo "a<C-v><C-j>" | q', 'refused', 'line break is not supported' }, -- read at every | and line break, so no string hides the q
}

t.test('the table of cut cases', function()
  start()
  vim.cmd('vsplit') -- a q left to Neovim would close a window
  local host = package.loaded['neovim4eclipse.host_commands']
  for _, case in ipairs(CUT_CASES) do
    local keys, want, because = case[1], case[2], case[3]
    local line = keys:gsub('<C%-v><C%-j>', string.char(10))
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' }) -- :print and :g need a line
    t.forget()
    vim.v.errmsg = ''
    pcall(t.type, ':' .. keys .. '<CR>')
    local parts = {}
    for _, c in ipairs(host.cut(line)) do
      parts[#parts + 1] = (c.skip or '') .. (c.text or '')
    end
    t.eq(line, table.concat(parts), keys .. ': the cut joins back to the line')
    local names = vim.tbl_map(function(c)
      return c[1]
    end, t.commands())
    if want == 'refused' then
      t.eq({}, names, keys)
      t.ok(vim.v.errmsg:find(because, 1, true), keys .. ': refused: ' .. vim.v.errmsg)
    elseif want == 'neovim' then
      t.eq({}, names, keys)
      t.eq(line, vim.fn.getreg(':'), keys .. ': Neovim ran it as typed')
    else
      t.eq(want, names, keys)
    end
    -- Put back once the line has run, also when its :Eclipse never ran (put_back, scheduled).
    t.wait_for(keys .. ': the history keeps the line as typed', function()
      return vim.fn.histget(':', -1) == line
    end)
    t.eq({}, t.sent('eclipse_buffer_closed'), keys .. ': no q reached Neovim')
    t.eq(2, #vim.api.nvim_list_wins(), keys)
  end
end)

t.test('a cut that Neovim would split otherwise is refused, not run (the self-check)', function()
  start()
  vim.cmd('vsplit')
  -- A parser that reads the replacement line as one command, as if :Eclipse took the | after it:
  -- the new line no longer cuts where the old one did.
  local real = vim.api.nvim_parse_cmd
  vim.api.nvim_parse_cmd = function(text, opts)
    local p = real(text, opts)
    if text:match('^Eclipse') then
      p.nextcmd = ''
    end
    return p
  end
  vim.v.errmsg = ''
  local ok = pcall(t.type, ':q | echo 1<CR>')
  vim.api.nvim_parse_cmd = real
  t.ok(vim.v.errmsg:find('cannot be split into its commands safely', 1, true), tostring(ok) .. ' ' .. vim.v.errmsg)
  t.eq({}, t.commands())
  t.eq(2, #vim.api.nvim_list_wins())
end)

t.test('an autocommand\'s error in a command left to Neovim lets the line go on, as a typed line does', function()
  start()
  vim.cmd('vsplit') -- a float would be the usual case; here a :q left to Neovim by a hook
  local host = package.loaded['neovim4eclipse.host_commands']
  local leave = true
  host.leave_to_neovim(function(name)
    return leave and name == 'quit'
  end)
  vim.api.nvim_create_autocmd('QuitPre', { once = true, command = 'echoerr "a plug-in failed"' })
  vim.g.after = nil
  pcall(t.type, ':q | let g:after = 1<CR>')
  t.eq(1, vim.g.after, 'the rest of the line ran: ' .. vim.v.errmsg)
  t.eq('a plug-in failed', vim.v.errmsg)
  -- The same from a function the autocommand calls, as plug-ins mostly do.
  vim.cmd([[
    function! PluginFails()
      echoerr 'a function failed'
    endfunction
  ]])
  vim.api.nvim_create_autocmd('QuitPre', { once = true, command = 'call PluginFails()' })
  vim.g.after = nil
  pcall(t.type, ':q | let g:after = 2<CR>')
  leave = false
  t.eq(2, vim.g.after, 'the rest of the line ran: ' .. vim.v.errmsg)
  t.eq('a function failed', vim.v.errmsg)
  t.eq({}, t.commands())
  -- An error of the command itself still stops the line, as in Vim.
  vim.g.after = nil
  vim.cmd('enew') -- a scratch buffer: :file here is Neovim's
  pcall(t.type, ':file | let g:after = 1<CR>') -- :file alone is Neovim's too: no error
  vim.g.after = nil
  vim.cmd('new')
  vim.bo.buftype = 'nofile'
  vim.cmd('file taken')
  vim.cmd('enew')
  pcall(t.type, ':file taken | let g:after = 2<CR>') -- E95: a buffer with that name exists
  t.ok(vim.v.errmsg:find('E95', 1, true), vim.v.errmsg)
  t.eq(nil, vim.g.after, 'the error stopped the line')
end)
