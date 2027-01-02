-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.HOST_COMMANDS: which : lines Eclipse carries out. Neovim parses the line
-- (nvim_parse_cmd), CmdlineLeave swaps it for ":Eclipse <name> <args>", and that command sends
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

t.test('each command names the buffer it ran in, also right after a move to another file', function()
  start()
  local b = t.document('b.txt', { 'b' })
  local a = t.document('a.txt', { 'a' })
  t.type(':wa<CR>')
  t.type(':e ' .. vim.api.nvim_buf_get_name(b) .. '<CR>:q!<CR>') -- typed ahead: b.txt's :q!
  local sent = t.sent('eclipse_command')
  t.eq({ 'wall', a }, { sent[1][1], sent[1][5] })
  t.eq({ 'quit', b }, { sent[2][1], sent[2][5] })
end)

t.test('arguments are passed as typed, a count becomes the argument, and | goes on', function()
  start()
  t.type(':e my\\ file.txt<CR>')
  t.type(':2tabn<CR>')
  t.type(':Eclipse! quit | let g:after = 1<CR>')
  t.eq({
    -- The backslash keeps it one word, which goes to Eclipse without it. A file name is made a full
    -- path (the next tests).
    { 'edit', false, { sent_path(vim.fn.getcwd() .. '/my file.txt') } },
    { 'tabnext', false, { '2' } },
    { 'quit', true, {} },
  }, t.commands())
  t.eq(1, vim.g.after, 'the command after | ran')
end)

-- The count rule is HostCommand's (@count in its rules): one Eclipse would refuse is never handed
-- over. Before, this side took any digits and Eclipse dropped :tabn 1234567 without a word, and the
-- keys typed after it with the wait.
t.test('a count larger than HostCommand.COUNT_MAX stays Neovim\'s, which says E475', function()
  start()
  t.type(':tabn 999999<CR>')
  t.type(':tabn 007<CR>')
  vim.v.errmsg = ''
  t.type(':tabn 1234567<CR>')
  t.eq({ { 'tabnext', false, { '999999' } }, { 'tabnext', false, { '007' } } }, t.commands(), 'only the counts Eclipse takes')
  t.eq(true, vim.v.errmsg:find('E475', 1, true) ~= nil, 'Neovim\'s own error: ' .. vim.v.errmsg)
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

t.test(':detach and :connect are refused: Eclipse keeps its channel to Neovim', function()
  start()
  for _, line in ipairs({ 'detach', 'detach!', '%detach', 'connect', 'connect ssh://example.org' }) do
    vim.v.errmsg = ''
    pcall(t.type, ':' .. line .. '<CR>')
    local name = line:match('%a+') -- Neovim's own errors start E5768, E6102
    t.ok(vim.v.errmsg:find(name .. ": Eclipse's editors", 1, true), line .. ': ' .. vim.v.errmsg)
    t.eq({}, t.commands(), line .. ': nothing to Eclipse')
  end
end)

t.test('a command for Eclipse beside another on a line refuses the whole line: :w | q writes nothing', function()
  start()
  vim.cmd('vsplit') -- if q were Neovim's, it would close a window (on the last one, end Neovim)
  local asked = eclipse_saves()
  local buf = t.document('A.txt', { 'a' })
  vim.bo[buf].modified = true
  vim.v.errmsg = ''
  pcall(t.type, ':w | q<CR>')
  t.ok(vim.v.errmsg:find('a command for Eclipse must be alone on its line', 1, true), vim.v.errmsg)
  t.eq({}, asked, 'nothing of the line ran: not the :w either')
  t.eq(true, vim.bo[buf].modified)
  t.eq({}, t.commands())
  t.eq({}, t.sent('eclipse_buffer_closed'), 'no :quit reached Neovim')
  t.eq(2, #vim.api.nvim_list_wins(), 'nothing was closed')
  t.eq('w | q', vim.fn.histget(':', -1), 'the history keeps the line as typed')
  t.type(':wq<CR>') -- the same in one command: Neovim writes through Eclipse, then Eclipse closes
  t.eq({ buf }, asked)
  t.eq({ { 'quit', false, {} } }, t.commands())
end)
-- :wq, :x, :exit and ZZ in a document are Neovim's writes, then Eclipse's quit (write_quit): the
-- editor closes only when the write went through, so a failed write keeps it and its text, as
-- Neovim keeps its window after a failed :wq!, also under :silent!, where the error raises nothing.
t.test(':wq! after a failed write keeps the editor, also under :silent!', function()
  start()
  local asked = eclipse_saves('E212: Can\'t open file for writing')
  local buf = t.document('A.txt', { 'a' })
  vim.bo[buf].modified = true
  vim.v.errmsg = ''
  pcall(t.type, ':wq!<CR>')
  t.eq({ buf }, asked, 'Neovim wrote through Eclipse')
  t.eq({}, t.commands(), 'no quit')
  t.ok(vim.v.errmsg:find('E212', 1, true), vim.v.errmsg)
  t.eq(nil, vim.v.errmsg:find('Autocommands', 1, true), 'the command\'s own error, not an autocommand\'s: ' .. vim.v.errmsg)
  pcall(t.type, ':silent! wq!<CR>')
  t.eq({ buf, buf }, asked)
  t.eq({}, t.commands(), 'no quit under :silent! either')
  t.eq(true, vim.bo[buf].modified, 'the text is still unsaved')
end)

t.test(':wq name writes a copy and asks about the rest; :x unchanged writes nothing and closes', function()
  start()
  local kinds = {}
  t.answer('eclipse_write', function(_, cmdarg, kind, name)
    kinds[#kinds + 1] = { vim.trim(cmdarg), kind, vim.fs.basename(name) }
    return { '', 'written' }
  end)
  local buf = t.document('A.txt', { 'a' })
  vim.bo[buf].modified = true
  local dir = vim.fs.dirname(vim.api.nvim_buf_get_name(buf))
  t.type(':wq ++p ' .. vim.fn.fnameescape(dir .. '/sub/b `c`.txt') .. '<CR>')
  t.eq({ { '++p', 'copy', 'b `c`.txt' } }, kinds, 'one name, ++p passed on, nothing expanded again')
  t.eq({ { 'quit', false, {} } }, t.commands(), 'then :q, which asks about A.txt\'s own changes')
  t.forget()
  kinds = {}
  vim.bo[buf].modified = false
  t.type(':x<CR>')
  t.eq({}, kinds, ':x writes only a changed buffer')
  t.eq({ { 'quit', false, {} } }, t.commands())
  -- :x! with nothing to write: its ! is not sent on. 'modified' follows Eclipse's dirty flag a
  -- moment late, and a :q! would throw away a change Eclipse made meanwhile; :q asks about it.
  t.forget()
  t.type(':x!<CR>')
  t.eq({ { 'quit', false, {} } }, t.commands())
  t.forget()
  vim.bo[buf].modified = true
  t.type(':x!<CR>')
  t.eq({ { 'quit', true, {} } }, t.commands(), 'after a write, the ! goes on')
end)

t.test('a line of Neovim\'s commands runs as typed; a host command among them refuses it', function()
  start()
  t.type(':let g:a = 1 | echo 2<CR>') -- no host command: the line runs as typed
  t.eq(1, vim.g.a)
  vim.g.after = nil
  pcall(t.type, ':echo 1 | bd | let g:after = 1<CR>')
  t.eq(nil, vim.g.after, 'refused: nothing of it ran')
  t.ok(vim.v.errmsg:find('alone on its line', 1, true), vim.v.errmsg)
  vim.cmd('vsplit')
  t.forget()
  t.type(':echo 1 | q foo<CR>') -- :q takes no argument: not Eclipse's, so E488 from Neovim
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
    { 'bdelete', false, { tostring(vim.fn.bufnr('two')) } },
  }, t.commands())
  t.eq(3, #vim.fn.getbufinfo({ buflisted = 1 }), 'Neovim deleted none of them: Eclipse closes the editors')
end)

t.test('a buffer named after :bd is the one it names when the command runs', function()
  start()
  vim.cmd('badd two')
  vim.cmd('edit first | edit two')
  local two, first = vim.fn.bufnr('two'), vim.fn.bufnr('first')
  t.type(':bd! %<CR>:bw #<CR>:bun two<CR>')
  t.eq({
    { 'bdelete', true, { tostring(two) } },
    { 'bwipeout', false, { tostring(first) } },
    { 'bunload', false, { tostring(two) } },
  }, t.commands())
end)

-- Each word is one name, escaped spaces and all: split in two, `a\ file.txt` with no such buffer was
-- `a` (none) and `file.txt` (part of "my file.txt", whose editor :bd! closed).
local function buffers(...)
  start()
  for _, name in ipairs({ ... }) do
    vim.cmd.badd(vim.fn.fnameescape(name))
  end
end

t.test('an escaped space after :bd is part of the name', function()
  buffers('my file.txt', 'myx.txt', 'a[1].txt')
  local file, myx = tostring(vim.fn.bufnr('my file.txt')), tostring(vim.fn.bufnr('myx.txt'))
  local count = 0
  for _, line in ipairs({ [[bd! my\ file.txt]], [[bd! my\ file]], [[Eclipse! bdelete my\ file.txt]] }) do
    t.type(':' .. line .. '<CR>')
    local sent = t.commands()
    t.eq({ 'bdelete', true, { file } }, sent[#sent], line)
    count = count + 1
    t.eq(count, #sent, line)
  end
  -- Windows's <Tab> escapes no [: a\[1].txt is the file [1].txt in the folder a there.
  t.type(':bd! myx my\\ file.txt ' .. vim.fn.fnameescape('a[1].txt') .. '<CR>')
  t.eq({ 'bdelete', true, { myx, file, tostring(vim.fn.bufnr('a[1].txt')) } }, t.commands()[count + 1])
end)

t.test('a buffer after :bd is sent once, and a number before a name goes along', function()
  buffers('my file.txt', 'myx.txt')
  local file, myx = tostring(vim.fn.bufnr('my file.txt')), tostring(vim.fn.bufnr('myx.txt'))
  t.type((':bd! %s myx my\\ file myx.txt %s 0%s<CR>'):format(file, file, file))
  t.eq({ { 'bdelete', true, { file, myx } } }, t.commands())
end)

t.test('a backslash in a name after :bd is part of it, as <Tab> writes it', function()
  if vim.fn.has('win32') == 1 then
    t.skip('a file name has no backslash on Windows')
  end
  -- To a pattern the trailing backslash is nothing, and "\\=" an optional character.
  local names = { 'm', [[m\=]], [[n\+]], 'n', 'k[1].txt', 'k1.txt', 'i.txt', '{i,x}.txt', [[j\t's]] }
  buffers(unpack(names))
  local number = {}
  for _, buf in ipairs(vim.api.nvim_list_bufs()) do
    number[vim.fs.basename(vim.api.nvim_buf_get_name(buf))] = buf
  end
  for i, name in ipairs(names) do
    t.type(':bd! ' .. vim.fn.fnameescape(name) .. '<CR>')
    t.eq({ 'bdelete', true, { tostring(number[name]) } }, t.commands()[i], name)
  end
  -- Two files the line may name, one with a backslash of its own: neither.
  for _, name in ipairs({ [[m\]], [[k\[1].txt]], [[\{i,x}.txt]], "jt's" }) do
    vim.cmd.badd(vim.fn.fnameescape(name))
    vim.v.errmsg = ''
    t.type(':bd! ' .. vim.fn.fnameescape(name) .. '<CR>')
    t.eq(#names, #t.commands(), name)
    t.ok(vim.v.errmsg:find('E94', 1, true), vim.v.errmsg)
  end
  t.type(':bd! m<CR>')
  t.eq({ 'bdelete', true, { tostring(number.m) } }, t.commands()[#names + 1], 'no backslash: the file m alone')
  vim.cmd.badd(vim.fn.fnameescape('n' .. string.char(22)))
  t.type(':bd! n<CR>')
  t.eq(#names + 1, #t.commands(), 'n, or the n with a Ctrl-V the parser takes away')
end)

-- On Windows a backslash separates folders, and <Tab> writes one before a quote or a space too. Read as
-- a pattern, `a[1]\'s.txt` was a1's.txt, whose editor :bd! closed.
for _, shellslash in ipairs({ false, true }) do
  t.test('a backslash in a name after :bd on Windows is as Neovim writes it, shellslash ' .. tostring(shellslash), function()
    if vim.fn.has('win32') == 0 then
      t.skip('Windows separates folders with a backslash')
    end
    vim.o.shellslash = shellslash
    local dir = vim.fn.tempname() .. "/it's here"
    vim.fn.mkdir(dir .. '/other', 'p')
    dir = vim.uv.fs_realpath(dir) -- as ':p' spells it: %TEMP% may be a short name (RUNNER~1)
    vim.env.HOME = vim.fn.fnamemodify(dir, ':h')
    vim.cmd.lcd(vim.fn.fnameescape(dir))
    local names = { "a[1]'s.txt", "a1's.txt", "{it,x}'s.txt", "it's.txt", "wait's.txt", "sub dir/it's.txt", 'sub/x.txt',
      'subx.txt', 'src/aMain.java', 'two.txt', "sub'y.txt", "d/'z.txt", "d'z.txt",
      "it's 50%.txt", '+x.txt', 'sub+x.txt' }
    start()
    local number, sent = {}, 0
    for _, name in ipairs(names) do
      number[name] = tostring(vim.fn.bufadd(name))
    end
    local function names_buffer(typed, name)
      t.type(':bd! ' .. typed .. '<CR>')
      sent = sent + 1
      t.eq(sent, #t.commands(), typed)
      t.eq({ 'bdelete', true, { number[name] } }, t.commands()[sent], typed)
    end
    local function refused(typed)
      vim.v.errmsg = ''
      t.type(':bd! ' .. typed .. '<CR>')
      t.eq(sent, #t.commands(), typed)
      t.ok(vim.v.errmsg:find('E94: No matching buffer for', 1, true), typed .. ': ' .. vim.v.errmsg)
    end
    for _, name in ipairs({ "a[1]'s.txt", "{it,x}'s.txt", "it's.txt" }) do
      local typed = vim.fn.fnameescape(name)
      t.ok(typed:find("\\'", 1, true), typed) -- or the test checks nothing
      names_buffer(typed, name)
      names_buffer(vim.fn.fnameescape(vim.fn.fnamemodify(name, ':p')), name) -- the full path
      names_buffer(vim.fn.fnameescape(vim.fn.fnamemodify(name, ':~')), name) -- from the home folder
    end
    names_buffer([[sub\ dir/it\'s.txt]], "sub dir/it's.txt")
    names_buffer([[sub\ dir\it\'s.txt]], "sub dir/it's.txt")
    names_buffer([[sub\x.txt]], 'sub/x.txt') -- not subx.txt
    names_buffer([[sub\/x.txt]], 'sub/x.txt') -- two separators in a row are one
    names_buffer([[it\'s\ 50%.txt]], "it's 50%.txt") -- as <Tab> writes it
    names_buffer([[it\'s\ 50\%.txt]], "it's 50%.txt") -- as fnameescape() does
    names_buffer([[\+x.txt]], '+x.txt')
    refused([[sub\+x.txt]]) -- not sub+x.txt: only a + in front is escaped
    names_buffer([[sub\'y.txt]], "sub'y.txt")
    names_buffer([[.\two.txt]], 'two.txt')
    names_buffer(vim.fn.fnameescape((vim.fn.fnamemodify('two.txt', ':p'):gsub('/', '\\'))), 'two.txt')
    local inner = vim.fn.bufadd("other/o'x.txt")
    number.inner = tostring(inner)
    vim.bo[inner].buftype = 'acwrite' -- a document: Neovim leaves its name of it as it is at :lcd
    vim.cmd.lcd('other') -- a name is of the folder it is typed in
    t.eq("other/o'x.txt", (vim.fn.bufname(inner):gsub('\\', '/')))
    names_buffer([[o\'x.txt]], 'inner')
    names_buffer([[..\two.txt]], 'two.txt')
    refused([[.\two.txt]])
    vim.cmd.lcd('..')
    refused([[src\a\Main.java]]) -- not src/aMain.java
    refused([[sub\two.txt]])
    refused([[d\'z.txt]]) -- two buffers Neovim writes so
    refused([[ait\'s.txt]])
    refused([[ub\x.txt]]) -- part of a name is not read with a backslash
    vim.fn.bufadd('sub/') -- the folder itself
    vim.fn.bufadd('x.txt')
    refused([[sub\\ x.txt]]) -- the parser makes two names of it, the folder and x.txt
    refused([[sub\\<C-v><C-v><C-v><C-v> x.txt]]) -- nor with a Ctrl-V between
    number.up = tostring(vim.fn.bufadd([[..\it's.txt]])) -- Neovim's own name of it, which <Tab> writes
    names_buffer([[..\it\'s.txt]], 'up')
    vim.fn.bufadd([[..\it\'s.txt]])
    refused([[..\it\'s.txt]]) -- 's.txt in the folder ..\it, or it's.txt as <Tab> writes it
    refused([[two.txt sub\two.txt]]) -- nor is the one before it closed
    vim.cmd.bwipeout(number['sub/x.txt'])
    refused([[sub\x.txt]]) -- only subx.txt is left
  end)
end

t.test('a name after :bd that is no buffer\'s, or more than one\'s, closes nothing at all', function()
  buffers('my file.txt', 'myx.txt', 'a1.txt', 'a2.txt')
  for _, case in ipairs({
    { [[bd! x\ file.txt]], 'x file.txt' }, -- "file.txt" alone would be my file.txt
    { [[bd! my\ a1]], 'my a1' },
    { [[bd! 1 nope]], 'nope' }, -- the 1 is a range to the parser
    { [[bd! $]], '$' }, -- bufnr()'s last buffer, none of :bd's
    { [[bd! nope myx]], 'nope' }, -- Vim stops there too
    { [[bd! myx nope]], 'nope' }, -- Vim has deleted myx by then
    { [[bw! myx a]], 'a' }, -- a1.txt and a2.txt
    { [[bun! myx\ ]], 'myx ' }, -- the space is part of the name
    { [[Eclipse! bdelete x\ file.txt]], 'x file.txt' },
  }) do
    local line, name = unpack(case)
    vim.v.errmsg = ''
    t.type(':' .. line .. '<CR>')
    t.eq({}, t.commands(), line)
    t.ok(vim.v.errmsg:find('E94: No matching buffer for ' .. name, 1, true), line .. ': ' .. vim.v.errmsg)
  end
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
  local win = vim.api.nvim_get_current_win()
  t.type('<Space>q')
  t.eq({}, t.commands(), '<Cmd> lines never reach CmdlineLeave')
  t.eq({ { buf, win } }, t.sent('eclipse_buffer_closed'))
end)

t.test('a quit Neovim runs itself and refuses tells Eclipse nothing, and leaves no note for a later close', function()
  start()
  vim.cmd('vsplit')
  local changed = vim.api.nvim_create_buf(false, false) -- makes :qa fail (E162)
  vim.api.nvim_buf_set_lines(changed, 0, -1, false, { 'x' })
  vim.cmd('nnoremap <Space>q <Cmd>qa<CR>')
  pcall(t.type, '<Space>q')
  t.ok(vim.v.errmsg:find('E162', 1, true) ~= nil, vim.v.errmsg)
  t.eq({}, t.sent('eclipse_buffer_closed'), 'the editor stays: Neovim quit nothing')
  vim.api.nvim_exec_autocmds('SafeState', {}) -- Neovim idle, waiting for a key: the note is dropped
  vim.cmd('wincmd w') -- the refused :qa showed the changed buffer here: the noted one is in the other window
  vim.cmd('close') -- a window closed another way
  t.eq({}, t.sent('eclipse_buffer_closed'), 'a :close is no quit')
end)

t.test('a quit of another window Neovim runs itself (<Cmd>2q) tells Eclipse that window\'s buffer', function()
  start()
  local other = t.document('other.txt', { 'o' })
  vim.cmd('vsplit')
  local current = t.document('current.txt', { 'c' })
  vim.bo[other].modified, vim.bo[current].modified = false, false
  local closing = vim.fn.win_getid(2)
  t.eq(other, vim.api.nvim_win_get_buf(closing), 'window 2 shows other.txt')
  vim.cmd('nnoremap <Space>q <Cmd>2q<CR>')
  t.type('<Space>q')
  t.eq({ { other, closing } }, t.sent('eclipse_buffer_closed'), 'the closed window\'s buffer, not the current one')
end)

t.test('a quit whose hook waits (vim.wait in WinLeave) still tells Eclipse once the window closed', function()
  start()
  vim.cmd('vsplit')
  local buf, win = vim.api.nvim_get_current_buf(), vim.api.nvim_get_current_win()
  -- As an auto-save on leaving, or an LSP format, that waits: Neovim runs its loop in the wait.
  vim.api.nvim_create_autocmd('WinLeave', { once = true, callback = function()
    vim.wait(20)
  end })
  vim.cmd('nnoremap <Space>q <Cmd>q<CR>')
  t.type('<Space>q')
  t.eq({ { buf, win } }, t.sent('eclipse_buffer_closed'))
end)

t.test('a <Cmd>wq whose write fails closes nothing and tells Eclipse nothing (it fires no QuitPre)', function()
  start()
  eclipse_saves('disk full')
  local doc = t.document('a.txt', { 'changed' })
  vim.cmd('vsplit')
  vim.cmd('nnoremap <Space>q <Cmd>wq<CR>')
  pcall(t.type, '<Space>q')
  t.eq(2, #vim.api.nvim_tabpage_list_wins(0), 'both windows stay')
  t.eq(true, vim.bo[doc].modified)
  t.eq({}, t.sent('eclipse_buffer_closed'))
end)

t.test('a quit Neovim runs itself that ends Neovim tells Eclipse as it ends (VimLeavePre)', function()
  start()
  local buf = vim.api.nvim_get_current_buf()
  -- As :qa that Neovim carries out: QuitPre, then VimLeavePre, with no window closed between
  -- (run here as events, since a real :qa would end the Neovim running the test).
  vim.api.nvim_exec_autocmds('QuitPre', {})
  t.eq({}, t.sent('eclipse_buffer_closed'), 'not before Neovim has decided')
  vim.api.nvim_exec_autocmds('VimLeavePre', {})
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

-- A typed :e reaches Eclipse, which takes its name as a path: a file:// link is turned into the
-- one it names first (project_files.file_url_path), as gf on it opens. `%` must be escaped on
-- the : line, as in Vim, where it stands for the current file. A link it refuses says why.
t.test('a typed :e of a file:// link sends Eclipse the path it names', function()
  local app = editing_main_in_a_project()
  t.run('PROJECT_FILES')
  local target = app .. '/a b.txt'
  local url = 'file://' .. (target:find('^%a:') and '/' or '') .. target:gsub(' ', '\\%%20')
  t.type(':e ' .. url .. '<CR>')
  t.eq({ { 'edit', false, { sent_path(target) } } }, t.commands())
  t.type(':e file:///x\\%0Ay<CR>')
  t.eq({ { 'edit', false, { sent_path(target) } } }, t.commands(), 'a refused link reaches nobody')
  t.ok(vim.fn.execute('messages'):find('control character', 1, true), 'it says why')
end)

-- :e of a file another editor shows is a :buffer jump in Neovim (open_document_edited), for its
-- link as for its path: Eclipse is not asked.
t.test('a typed :e of a file:// link to an open document jumps to its buffer, as its path does', function()
  start()
  t.run('PROJECT_FILES')
  local b = t.document('b.txt', { 'b' })
  t.document('a.txt', { 'a' })
  local name = vim.api.nvim_buf_get_name(b):gsub('\\', '/')
  t.type(':e file://' .. (name:find('^%a:') and '/' or '') .. name .. '<CR>')
  t.eq(b, vim.api.nvim_get_current_buf())
  t.eq({}, t.commands())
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
-- break, so a completed name with one ended the :Eclipse line there and ran the rest. Such a line
-- is refused now, for :e, :wq and :x alike: the gate reads a line break as the end of a command. (Not on Windows: a file name there may not hold a line
-- break, so completion cannot produce one, and the test cannot make the file.)
for _, cmd in ipairs({ 'e', 'wq', 'x' }) do
  t.test(':' .. cmd .. ' of a completed name with a line break is refused, and nothing in it runs', function()
    if vim.fn.has('win32') == 1 then
      t.skip('Windows names cannot hold a line break')
    end
    complete_into(cmd, 'notes\nlua=vim.g.ran=1', 'no')
    t.eq(nil, vim.g.ran, 'the Lua after the line break did not run')
    t.eq({}, t.commands(), 'nothing sent to Eclipse')
    t.ok(vim.fn.execute('messages'):find('alone on its line', 1, true), 'the refusal is shown')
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

--- The names of the table a user may type after :Eclipse, sorted.
local function table_names()
  local names = {}
  for word in t.host_rules:gmatch('%S+') do
    local name = word:match('^(%a+)=') -- not the @ words (@count, @window_waits)
    if name and name ~= 'window' then
      names[#names + 1] = name
    end
  end
  table.sort(names)
  return names
end

t.test(':Eclipse <Tab> offers the table\'s commands, for the first word only', function()
  start()
  local all = table_names()
  for _, line in ipairs({ 'Eclipse ', 'Eclipse! ', 'Eclipse   ', 'silent! Eclipse ', 'tabnext | Eclipse ', 'Ecl ' }) do
    t.eq(all, vim.fn.getcompletion(line, 'cmdline'), line)
  end
  t.eq({ 'tabNext', 'tabclose', 'tabfirst', 'tablast', 'tabnext', 'tabprevious', 'tabrewind' },
    vim.fn.getcompletion('Eclipse tab', 'cmdline'))
  -- No file, also where the folder has one that fits; nothing after the name; no internal word.
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  vim.cmd.lcd(vim.fn.fnameescape(dir))
  for _, file in ipairs({ 'quit.txt', 'edit', 'x`touch pwned`', '+cmd' }) do
    vim.fn.writefile({}, dir .. '/' .. file)
  end
  for _, line in ipairs({ 'Eclipse edit ', 'Eclipse edit q', 'Eclipse! edit ', 'Eclipse file ', 'Eclipse wq x',
                          'Eclipse terminal ', 'Eclipse edit Eclipse ', 'Eclipse +', 'Eclipse ++', 'Eclipse x`', 'Eclipse quit.' }) do
    t.eq({}, vim.fn.getcompletion(line, 'cmdline'), line)
  end
  t.eq({}, t.commands(), 'completing tells Eclipse nothing')
end)

t.test('every name <Tab> offers is letters, and a command of the table', function()
  start()
  local known = {}
  for _, name in ipairs(table_names()) do
    known[name] = true
  end
  local offered = 0
  for byte = 1, 255 do -- each character a word can begin with
    -- After a line break or a |, Neovim completes another command, by itself; a space or a tab
    -- begins no word.
    local ok, found = true, {}
    if not vim.tbl_contains({ 9, 10, 32, 124 }, byte) then
      ok, found = pcall(vim.fn.getcompletion, 'Eclipse ' .. string.char(byte), 'cmdline')
    end
    for _, name in ipairs(ok and found or {}) do
      offered = offered + 1
      t.ok(name:match('^%a+$') and known[name], ('%q after byte %d'):format(name, byte))
    end
  end
  t.eq(#table_names(), offered, 'each once, under its first letter')
end)

t.test('a command <Tab> completed runs as typed, under each \'wildmode\'', function()
  start()
  vim.o.wildcharm = 26
  for _, mode in ipairs({ 'full', 'longest', 'list:longest', 'longest:full,full' }) do
    t.forget()
    vim.o.wildmode = mode
    t.type(':Eclipse tabf<C-z><CR>')
    t.eq({ { 'tabfirst', false, {} } }, t.commands(), mode)
  end
end)

-- What plain Neovim opens for each: expandcmd() expands ~/x and ~user, and a ~ still in front after
-- it is the name's own (`\~` included).
t.test('a name that begins with ~ after the expansion is that file, not one by the home folder', function()
  local app = editing_main_in_a_project()
  local names = { ['~x'] = '~x', ['~x/y'] = '~x/y', ['~'] = '~', ['~~'] = '~~', ['./~x'] = '~x',
    ['sub/~x'] = 'sub/~x', ['~x/../y'] = 'y' }
  if vim.fn.has('win32') == 0 then -- there a backslash is a separator
    names['\\~x'], names['\\~'], names['\\~root'] = '~x', '~', '~root'
  end
  for typed, file in pairs(names) do
    for _, cmd in ipairs({ 'e', 'wq', 'x', 'exit', 'Eclipse edit', 'Eclipse wq' }) do
      t.forget()
      t.type(':' .. cmd .. ' ' .. typed .. '<CR>')
      local sent = t.commands()
      t.eq(1, #sent, cmd .. ' ' .. typed)
      t.eq({ sent_path(app .. '/' .. file) }, sent[1][3], cmd .. ' ' .. typed)
    end
  end
  t.forget()
  t.type(':e ~/x.txt<CR>') -- the home folder's, as before
  t.same_file(vim.fn.expand('~') .. '/x.txt', t.commands()[1][3][1])
end)

t.test('.. behind a link goes up from where the link leads, as in Neovim, absolute, relative or named ~l', function()
  local app = editing_main_in_a_project()
  local other = vim.fs.dirname(app) .. '/other'
  vim.fn.mkdir(other .. '/deep', 'p')
  for _, link in ipairs({ 'lnk', '~l' }) do
    local made, why = vim.uv.fs_symlink(other .. '/deep', app .. '/' .. link, { dir = true, junction = true })
    t.ok(made, why)
  end
  for _, typed in ipairs({ app .. '/lnk/../z.txt', 'lnk/../z.txt', '~l/../z.txt', app .. '/~l/../z.txt' }) do
    local plain = vim.fn.fnamemodify(typed:sub(1, 1) == '~' and './' .. typed or typed, ':p') -- Neovim's own reading
    for _, cmd in ipairs({ 'e', 'wq', 'x', 'Eclipse edit' }) do
      t.forget()
      t.type(':' .. cmd .. ' ' .. typed .. '<CR>')
      local sent = t.commands()
      t.eq(1, #sent, cmd .. ' ' .. typed)
      t.eq({ sent_path(vim.fs.normalize(plain, { expand_env = false })) }, sent[1][3], cmd .. ' ' .. typed)
      if vim.fn.has('win32') == 0 then
        t.same_file(other .. '/z.txt', sent[1][3][1], cmd .. ' ' .. typed)
      end
    end
  end
end)

t.test(':e of an open file through a link and .. is that file', function()
  local app = editing_main_in_a_project()
  local other = vim.fs.dirname(app) .. '/other'
  vim.fn.mkdir(other .. '/deep', 'p')
  local made, why = vim.uv.fs_symlink(other .. '/deep', app .. '/lnk', { dir = true, junction = true })
  t.ok(made, why)
  if vim.fn.has('win32') == 1 then
    t.skip('there a .. takes the link away as text')
  end
  local main = vim.api.nvim_get_current_buf()
  vim.o.hidden = true
  vim.cmd.edit(vim.fn.fnameescape(other .. '/z.txt'))
  local open = vim.api.nvim_get_current_buf()
  t.run('DOCUMENT_BUFFER', tostring(open))
  vim.b[open].neovim4eclipse_file = other .. '/z.txt'
  for _, typed in ipairs({ app .. '/lnk/../z.txt', 'lnk/../z.txt' }) do
    vim.cmd.buffer(main)
    t.forget()
    t.type(':e ' .. typed .. '<CR>')
    t.eq({}, t.commands(), typed .. ': Neovim\'s, since an editor has it open')
    t.eq(open, vim.api.nvim_get_current_buf(), typed)
  end
end)

t.test('in a folder that is gone, a name that begins with ~ is refused, not taken as one of the root folder', function()
  start()
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  vim.cmd.lcd(vim.fn.fnameescape(dir))
  local getcwd = vim.fn.getcwd
  vim.fn.getcwd = function() return '' end -- as Neovim answers then (Windows lets no one remove it)
  for _, cmd in ipairs({ 'e', 'wq', 'x', 'Eclipse edit' }) do
    vim.v.errmsg = ''
    pcall(t.type, ':' .. cmd .. ' ~x<CR>')
    t.ok(vim.v.errmsg:find('E187', 1, true) ~= nil, cmd .. ': ' .. vim.v.errmsg)
  end
  vim.fn.getcwd = getcwd
  t.eq({}, t.commands())
end)

t.test('a bare % is the editor\'s file by its full name, whatever the folder', function()
  local app = editing_main_in_a_project()
  local other = vim.fs.dirname(app) .. '/other'
  vim.fn.mkdir(other, 'p')
  vim.cmd.lcd(vim.fn.fnameescape(app .. '/src'))
  vim.cmd.edit('Main.java')
  local buf = vim.api.nvim_get_current_buf()
  t.run('DOCUMENT_BUFFER', tostring(buf))
  vim.bo[buf].buftype = '' -- shortened by a :lcd, as a kept buffer's name is
  vim.cmd.lcd(vim.fn.fnameescape(app .. '/src'))
  vim.bo[buf].buftype = 'acwrite'
  t.eq('Main.java', vim.fn.bufname(buf))
  vim.cmd.lcd(vim.fn.fnameescape(other))
  -- The other folder's file of that name, open in another editor: :e % does not go to it.
  local open = vim.fn.bufadd(other .. '/Main.java')
  vim.fn.bufload(open)
  vim.b[open].neovim4eclipse_file = other .. '/Main.java'
  -- :wq, :x and :exit are Neovim's writes (write_quit): the write of `%` is the editor's own
  -- save (kind ''), not a copy over the other folder's Main.java, and then the editor closes.
  local asked = {}
  t.answer('eclipse_write', function(_, _, kind, name)
    asked[#asked + 1] = { kind, name }
    return { '', 'written' }
  end)
  for _, cmd in ipairs({ 'wq!', 'x!', 'exit!', 'Eclipse! wq' }) do
    t.forget()
    asked = {}
    vim.bo[buf].modified = true -- so that :x writes too
    t.type(':' .. cmd .. ' %<CR>')
    t.eq({ { '', '' } }, asked, cmd .. ': the editor\'s own save')
    t.eq({ { 'quit', true, {} } }, t.commands(), cmd)
    t.eq(buf, vim.api.nvim_get_current_buf(), cmd)
  end
  for _, cmd in ipairs({ 'Eclipse edit', 'e', 'e!' }) do
    t.forget()
    t.type(':' .. cmd .. ' %<CR>')
    local sent = t.commands()
    t.eq(1, #sent, cmd)
    t.same_file(app .. '/src/Main.java', sent[1][3][1], cmd)
    t.eq(buf, vim.api.nvim_get_current_buf(), cmd)
  end
  -- For % with a modifier, as Neovim expands it: a copy into the other folder.
  t.forget()
  asked = {}
  t.type(':wq! %:h/x.txt<CR>')
  t.eq('copy', asked[1][1])
  t.same_file(other .. '/x.txt', asked[1][2])
  -- In a buffer that is no document, Eclipse gets the command as typed, % expanded as Neovim does.
  package.loaded['neovim4eclipse.document_buffer'].close(buf)
  vim.b[buf].neovim4eclipse_file = nil
  t.forget()
  t.type(':wq! %<CR>')
  t.same_file(other .. '/Main.java', t.commands()[1][3][1])
end)

t.test(':file ~x renames the file where it is; :file ~/x goes to the home folder', function()
  local app = editing_main_in_a_project()
  vim.b.neovim4eclipse_file = app .. '/src/Main.java'
  for _, typed in ipairs(vim.fn.has('win32') == 1 and { '~x' } or { '~x', '\\~x' }) do
    t.forget()
    t.type(':file ' .. typed .. '<CR>')
    t.eq({ { 'file', false, { sent_path(app .. '/src/~x') } } }, t.commands(), typed)
  end
  t.forget()
  t.type(':file ~/x.txt<CR>')
  t.same_file(vim.fn.expand('~') .. '/x.txt', t.commands()[1][3][1])
end)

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

t.test('a refused line leaves nothing for the history at a later one', function()
  start()
  pcall(t.type, ':foo | tabn 3<CR>') -- refused whole
  t.type(':echo 1<CR>')
  vim.cmd('Eclipse tabnext') -- as <Cmd>Eclipse tabnext<CR> runs it
  t.eq('echo 1', vim.fn.histget(':', -1), 'your last line stays')
end)

t.test(':e of a file another editor has open is Neovim\'s :buffer: its error is shown', function()
  start()
  local a, a_name = t.document('a.txt')
  local b = t.document('b.txt')
  vim.bo[b].modified = true
  vim.o.hidden = false -- so that leaving the changed b.txt is E37, as in Vim
  t.forget()
  local line = 'e ' .. vim.fn.fnameescape(a_name)
  vim.v.errmsg = ''
  pcall(t.type, ':' .. line .. '<CR>')
  t.eq(b, vim.api.nvim_get_current_buf(), 'E37: still in b.txt')
  t.ok(vim.v.errmsg:find('E37', 1, true), vim.v.errmsg)
  t.eq(line, vim.fn.histget(':', -1), 'the history keeps the line as typed')
  vim.bo[b].modified = false
  vim.o.hidden = true
  t.type(':' .. line .. '<CR>')
  t.eq(a, vim.api.nvim_get_current_buf(), 'without the error it enters a.txt')
  t.eq({}, t.commands())
end)
t.test('an entry a plug-in added since is not taken for the replacement', function()
  start()
  pcall(t.type, ':foo | tabn 3<CR>') -- refused whole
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
  -- silent!: an error of the :buffer (E37, a changed buffer) is not shown, as Vim's :silent! e.
  vim.bo[other].modified = true
  vim.o.hidden = false
  t.type(':silent! e ' .. vim.fn.fnameescape(a_name) .. '<CR>')
  t.eq(other, vim.api.nvim_get_current_buf(), 'E37 kept other.txt, and no error stopped the test')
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

t.test('an error of an Eclipse command is shown, and stops the rest of a line of :Eclipse; :silent! hides it', function()
  start()
  vim.v.errmsg = ''
  pcall(t.type, ':e #<CR>') -- no alternate file: E194
  t.ok(vim.v.errmsg:find('E194', 1, true), vim.v.errmsg)
  vim.v.errmsg = ''
  t.type(':silent! e #<CR>')
  t.ok(vim.v.errmsg:find('E194', 1, true), ':silent! hides it, and v:errmsg has it, as in Vim: ' .. vim.v.errmsg)
  vim.g.after = nil
  pcall(t.type, ':Eclipse edit # | let g:after = 1<CR>') -- :Eclipse by hand takes a | after it
  t.eq(nil, vim.g.after, 'the let did not run')
  t.eq({}, t.commands())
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
  t.ok(vim.v.errmsg:find('alone on its line', 1, true), vim.v.errmsg)
  t.eq('e `=CountedName()`' .. string.char(10) .. 'let g:after = 1', vim.fn.histget(':', -1),
    'the history keeps the line as typed')
  t.eq({}, t.commands())
end)

t.test('a name\'s escaped space at the end stays in the name', function()
  start()
  t.type(':e a\\ <CR>')
  t.eq({ { 'edit', false, { sent_path(vim.fn.getcwd() .. '/a ') } } }, t.commands())
end)

t.test('a space at the end of a name that is not escaped is dropped, as in Vim', function()
  start()
  t.type(':e a <CR>:wq! a <CR>:file a <CR>')
  for _, sent in ipairs(t.commands()) do
    t.eq('a', vim.fs.basename(sent[3][1]), sent[1])
  end
  t.ok(#t.commands() >= 2, 'the commands reached Eclipse')
end)
t.test('a command left to Neovim keeps an escaped line break in its name: no second command runs', function()
  start()
  vim.cmd('enew') -- a scratch buffer: :file here is Neovim's own
  vim.g.pwn = nil
  -- Typed, such a line is refused for its line break (CmdlineLeave). :Eclipse ++run itself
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

t.test('a command run as typed must be one for Neovim\'s run too: :wincmd q | q left to Neovim is refused', function()
  start()
  vim.cmd('vsplit')
  -- :wincmd's parse keeps `| q` in its argument, its run takes one key and runs the rest. Here a
  -- translation leaves it to Neovim, so :Eclipse ++run would run the text as typed.
  package.loaded['neovim4eclipse.host_commands'].translate('wincmd', function() end)
  vim.v.errmsg = ''
  pcall(t.type, ':wincmd w | q<CR>')
  t.ok(vim.v.errmsg:find('alone on its line', 1, true), vim.v.errmsg)
  t.eq(2, #vim.api.nvim_list_wins(), 'no q reached Neovim')
  t.eq({}, t.sent('eclipse_buffer_closed'))
  t.type(':wincmd w<CR>') -- alone it runs as typed
  t.eq({}, t.commands())
end)

-- ---- the table: the gate, one line each ----

-- Each row: the keys after `:`, and what becomes of the line: the names of the commands Eclipse
-- gets, 'refused' (the gate refuses it: nothing of it runs, nothing for Eclipse; the error is
-- "must be alone on its line" unless the row names another), or 'neovim'
-- (Neovim ran it as typed, nothing for Eclipse). A new case found in a review is one more row.
-- <C-v><C-j> types a line break, <C-v><C-m> a carriage return, <C-v><C-v> a Ctrl-V.
local GATE_CASES = {
  { 'tabn 2', { 'tabnext' } }, -- one command, Eclipse's
  { '  :  tabn 2', { 'tabnext' } },
  { 'terminal echo a | cat', { 'terminal' } }, -- the parser reads one command: :terminal takes the |
  { 'e a\\|b', { 'edit' } }, -- an escaped | is part of the name
  { 'tabn 2 |', { 'tabnext' } }, -- the parser reads one command, as Neovim's run does
  { 'echo 1 | echo 2', 'neovim' }, -- nothing of Eclipse's: as typed
  { 'echo "a|b"', 'neovim' },
  { 's/x/y/ | s/y/z/', 'neovim' },
  { 'echo 1<C-v><C-j>echo 2', 'neovim' },
  { 'echo 1 | q foo', 'neovim' }, -- :q with an argument is not Eclipse's: Neovim's E488
  { 'w | q', 'refused' },
  { 'tabn 2 | tabn 3', 'refused' },
  { 'echo 1 | tabn 2', 'refused' },
  { '| q', 'refused' },
  { 'q | | q', 'refused' },
  { 'let g:x = 1 | q', 'refused' }, -- the parser reads one :let; Neovim's run splits it
  { 'if 1 | q | endif', 'refused' },
  { 'try | tabn 2 | endtry', 'refused' },
  { 'echo "a | q"', 'refused' }, -- stricter than Vim: the part ` q"` reads as :q
  { 's/a\\|e/x/', 'refused' }, -- stricter than Vim: the part `e/x/` reads as :e
  { '" c | q', 'refused' },
  { 'silent r !echo x | q', 'refused' },
  { 'r!echo x | q', 'refused' },
  { '3 | q', 'refused' },
  { 'b 999 | q', 'refused' },
  { 'echo 1<C-v><C-j>tabn 2', 'refused' },
  { 'g/x/p<C-v><C-j>q', 'refused' }, -- the parser keeps the q in :g's argument; its run splits
  { 'silent !echo<C-v><C-j>q', 'refused' },
  { 'echo "a<C-v><C-j>" | q', 'refused' },
  { 'e a\\|<C-v><C-j>tabn 2', 'refused' },
  { 'terminal echo a<C-v><C-j>q', 'refused' }, -- a line break: no whole-line read
  { 'wincmd q | q', 'refused' }, -- the part `q` is Eclipse's (:wincmd itself is window_commands.lua's)
  { 'e a<C-v><C-v>|q', { 'edit' } }, -- a Ctrl-V on the line makes the | part of the name
  { 'echo 1<C-v><C-m>q', 'refused' }, -- a carriage return is read as a separator
  { 'help help<C-v><C-m>q', 'refused' }, -- :help ends its argument at it and runs the q
}

t.test('the table of gate cases', function()
  start()
  vim.cmd('vsplit') -- a q left to Neovim would close a window
  for _, case in ipairs(GATE_CASES) do
    local keys, want, because = case[1], case[2], case[3] or 'a command for Eclipse must be alone on its line'
    -- The line as Neovim holds it: Ctrl-V puts the key after it on the line as it is.
    local line = keys:gsub('<C%-v><C%-j>', string.char(10)):gsub('<C%-v><C%-m>', string.char(13)):gsub('<C%-v><C%-v>', string.char(22))
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' }) -- :print and :g need a line
    t.forget()
    vim.v.errmsg = ''
    pcall(t.type, ':' .. keys .. '<CR>')
    local names = vim.tbl_map(function(c)
      return c[1]
    end, t.commands())
    if want == 'refused' then
      t.eq({}, names, keys)
      t.ok(vim.v.errmsg:find(because, 1, true), keys .. ': refused: ' .. vim.v.errmsg)
      t.eq({ 'x' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), keys .. ': nothing of it ran')
    elseif want == 'neovim' then
      t.eq({}, names, keys)
      t.eq(line, vim.fn.getreg(':'), keys .. ': Neovim ran it as typed')
    else
      t.eq(want, names, keys)
    end
    t.wait_for(keys .. ': the history keeps the line as typed', function()
      return vim.fn.histget(':', -1) == line
    end)
    t.eq({}, t.sent('eclipse_buffer_closed'), keys .. ': no q reached Neovim')
    t.eq(2, #vim.api.nvim_list_wins(), keys)
  end
end)

--- Types `:Eclipse ++run {text, in hex} | {rest}`: a :Eclipse line by hand, as a mapping may
--- write one, so that something follows the ++run on its line (a typed line never has that: the
--- gate lets a command for Eclipse run only alone on its line).
local function run_by_hand(text, rest)
  local hex = text:gsub('.', function(c)
    return ('%02x'):format(c:byte())
  end)
  pcall(t.type, ':Eclipse ++run ' .. hex .. ' | ' .. rest .. '<CR>')
end

t.test('an autocommand\'s error in a command left to Neovim lets a hand-written :Eclipse line go on, as in Vim', function()
  start()
  vim.cmd('vsplit') -- a float would be the usual case; here a :q left to Neovim by a hook
  local host = package.loaded['neovim4eclipse.host_commands']
  local owns = host.neovim_owns
  host.neovim_owns = function(name) -- as in a side window: Neovim owns :q
    return name == 'quit'
  end
  vim.api.nvim_create_autocmd('QuitPre', { once = true, command = 'echoerr "a plug-in failed"' })
  vim.g.after = nil
  run_by_hand('q', 'let g:after = 1')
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
  run_by_hand('q', 'let g:after = 2')
  host.neovim_owns = owns
  t.eq(2, vim.g.after, 'the rest of the line ran: ' .. vim.v.errmsg)
  t.eq('a function failed', vim.v.errmsg)
  t.eq({}, t.commands())
  -- An error of the command itself still stops the line, as in Vim.
  vim.cmd('new')
  vim.bo.buftype = 'nofile'
  vim.cmd('file taken')
  vim.cmd('enew') -- a scratch buffer: :file here is Neovim's
  vim.g.after = nil
  run_by_hand('file taken', 'let g:after = 2') -- E95: a buffer with that name exists
  t.ok(vim.v.errmsg:find('E95', 1, true), vim.v.errmsg)
  t.eq(nil, vim.g.after, 'the error stopped the line')
end)

-- `cnoreabbrev Q q`: the Enter that ends the line `:Q` expands it first, so the line that runs is not
-- the line typed. Once the gate read the typed one (CmdlineLeavePre fires before the expansion, and not
-- again), and Neovim ran the :q itself.
-- One such line to a test: keys fed by t.type (feedkeys 'x') expand no second abbreviation after one
-- that an Enter expanded. Keys typed one at a time do.
t.test('a line whose last word is an abbreviation is decided as it runs, expanded', function()
  start()
  vim.cmd('cnoreabbrev Q q')
  vim.cmd('split')
  t.type(':Q<CR>')
  t.eq({ { 'quit', false, {} } }, t.commands())
  t.eq(2, vim.fn.winnr('$'), 'Neovim closed nothing')
  t.eq('q', vim.fn.histget(':', -1), 'the history has the expanded line, as in Vim')
  t.type('@:')
  t.eq({ { 'quit', false, {} }, { 'quit', false, {} } }, t.commands(), '@: repeats it')
end)

t.test('an <expr> abbreviation may choose a command for Eclipse by the file', function()
  start()
  vim.cmd('file query.sql')
  vim.cmd([[cnoreabbrev <expr> T getcmdline() ==# 'T' && expand('%:e') ==# 'sql' ? 'tabn 3' : 'T']])
  t.type(':T<CR>')
  t.eq({ { 'tabnext', false, { '3' } } }, t.commands())
end)

t.test('an abbreviation that puts a command for Eclipse beside another is refused', function()
  start()
  vim.g.ran = 0
  vim.cmd('cnoreabbrev Both let g:ran = 1 <Bar> q')
  pcall(t.type, ':Both<CR>')
  t.eq({}, t.commands())
  t.eq(0, vim.g.ran, 'nothing of it ran')
  t.ok(vim.v.errmsg:find('must be alone on its line', 1, true), 'refused: ' .. vim.v.errmsg)
end)

t.test('an abbreviation that hides a command for Eclipse leaves the line to Neovim', function()
  start()
  vim.cmd('cnoreabbrev q let g:ran = 1')
  t.type(':q<CR>')
  t.eq({}, t.commands())
  t.eq(1, vim.g.ran)
end)

-- Neovim skips the handlers of CmdlineLeave after one that fails, and runs the line: the gate comes first.
t.test('a CmdlineLeave handler of the user that fails does not let a line past', function()
  for _, handler in ipairs({ 'call Nope()', 'throw "x"', 'lua error("x")', 'let v:event.abort = 0' }) do
    t.setup()
    vim.cmd('autocmd! CmdlineLeave')
    vim.cmd('autocmd CmdlineLeave * ' .. handler)
    t.run('HOST_COMMANDS', t.host_rules)
    vim.cmd('split')
    local before = #t.commands()
    pcall(t.type, ':q<CR>')
    t.eq({ 'quit', false, {} }, t.commands()[before + 1], handler)
    t.eq(2, vim.fn.winnr('$'), 'Neovim closed nothing: ' .. handler)
    vim.cmd('only')
  end
end)

t.test('a line that Neovim skips stays in the history as typed, with the next ones typed ahead', function()
  start()
  t.type(':if 0<CR>q<CR>endif<CR>')
  t.eq({}, t.commands())
  t.eq({ 'if 0', 'q', 'endif' }, { vim.fn.histget(':', -3), vim.fn.histget(':', -2), vim.fn.histget(':', -1) })
end)

-- Esc abandons a : line only when it is typed: in a mapping or a macro, and with 'x' in
-- 'cpoptions', it runs the line (:help c_<Esc>), so such a line passes the gate as one ended by
-- Enter does. Once it did not, and Neovim ran the :q of a macro itself.
local ESC_ROUTES = {
  { 'a macro', function(line)
    vim.fn.setreg('a', ':' .. line .. '\27')
    t.type('@a')
  end },
  { 'a mapping', function(line)
    vim.cmd('nnoremap <F20> :' .. line:gsub('|', '<Bar>') .. '<Esc>')
    t.type('<F20>')
  end },
  { 'a command-line mapping', function(line)
    vim.cmd('cnoremap <F21> <Esc>')
    t.type(':' .. line .. '<F21>')
  end },
  { 'feedkeys', function(line)
    vim.api.nvim_feedkeys(':' .. line .. '\27', 'nx', false)
  end },
  { ":normal", function(line)
    vim.cmd('execute "normal :' .. line .. '\\e"')
  end },
  { "'cpoptions' x", function(line)
    vim.o.cpoptions = vim.o.cpoptions .. 'x'
    t.type(':' .. line .. '<Esc>')
  end },
}
for _, route in ipairs(ESC_ROUTES) do
  t.test('a line that Esc runs (' .. route[1] .. ') reaches Eclipse', function()
    start()
    vim.cmd('split')
    route[2]('q')
    t.eq({ { 'quit', false, {} } }, t.commands())
    t.eq(2, vim.fn.winnr('$'), 'Neovim closed nothing')
    t.eq({}, t.sent('eclipse_buffer_closed'), 'no safety net was needed')
  end)

  t.test('a line that Esc runs (' .. route[1] .. ') with a command for Eclipse beside another is refused', function()
    start()
    vim.g.ran = 0
    local _, raised = pcall(route[2], 'let g:ran = 1 | q') -- :normal raises the refusal
    t.eq({}, t.commands())
    t.eq(0, vim.g.ran, 'nothing of it ran')
    local errors = tostring(raised) .. vim.v.errmsg
    t.ok(errors:find('must be alone on its line', 1, true), 'refused: ' .. errors)
  end)
end

t.test('a typed line that Esc abandons runs nothing and is in the history as typed', function()
  start()
  t.type(':tabn 2<CR>')
  t.forget()
  for _, key in ipairs({ '<Esc>', '<C-[>', '<C-c>' }) do
    for _, line in ipairs({ 'tabn 3', 'wa | q' }) do
      t.type(':' .. line .. key)
      vim.wait(0) -- the put-back scheduled for the end of the line
      t.eq({}, t.commands(), line .. key)
      t.eq('', vim.v.errmsg, line .. key)
      t.eq(line, vim.fn.histget(':', -1), 'the history after ' .. line .. key)
    end
  end
  t.type('@:') -- repeats the last line that ran, not one abandoned since
  t.eq({ { 'tabnext', false, { '2' } } }, t.commands())
end)

t.test('a typed line that Esc abandons keeps the +cmd of an :e still opening its file', function()
  start()
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  local file = dir .. '/a.txt'
  t.type(':e +7 ' .. file .. '<CR>')
  t.type(':tabn 3<Esc>')
  vim.api.nvim_buf_set_lines(0, 0, -1, false, vim.fn['repeat']({ 'x' }, 9))
  t.ok(package.loaded['neovim4eclipse.host_commands'].take_open_command(file), 'the +7 still waits')
  t.eq(7, vim.fn.line('.'))
end)

-- The wait: a command that opens or switches editors is over once Eclipse says so, and what was typed
-- ahead comes after. `answer(id)` runs on Neovim's loop, while the command waits, as Eclipse's does.
local function answer_later(answer)
  t.leave_commands_unanswered()
  local send = vim.rpcnotify
  vim.rpcnotify = function(chan, name, ...)
    send(chan, name, ...)
    local id = name == 'eclipse_command' and select(6, ...) or 0
    if id > 0 then
      vim.schedule(function()
        answer(id)
      end)
    end
  end
end
local host = function()
  return package.loaded['neovim4eclipse.host_commands']
end
--- Answers as Eclipse does once the new file's editor is attached: in a new buffer, in a tab of its own.
local function open_new_file(id)
  vim.cmd('noautocmd tabnew')
  vim.api.nvim_buf_set_name(0, 'opened.txt')
  host().answered(id, '', true)
end

local AHEAD = {
  { 'typed ahead', function(keys)
    t.type(keys)
  end },
  { 'in a mapping', function(keys)
    vim.cmd('nnoremap <F20> ' .. keys)
    t.type('<F20>')
  end },
  { 'in a macro', function(keys)
    vim.fn.setreg('a', vim.keycode(keys))
    t.type('@a')
  end },
}
for _, ahead in ipairs(AHEAD) do
  for _, line in ipairs({ 'e /x/new.txt', 'enew', 'tabnext' }) do
    t.test('keys ' .. ahead[1] .. ' after :' .. line .. ' go into the file it opens', function()
      start()
      local old = t.document('a.txt', { 'one' })
      answer_later(open_new_file)
      ahead[2](':' .. line .. '<CR>ihello<Esc>')
      t.eq({ 'one' }, vim.api.nvim_buf_get_lines(old, 0, -1, false), 'the old file')
      t.eq({ 'hello' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'the new file')
    end)
  end

  t.test('a command Eclipse refuses stops the keys ' .. ahead[1] .. (ahead[1] == 'typed ahead' and ' as an error does' or ''), function()
    start()
    local old = t.document('a.txt', { 'one' })
    answer_later(function(id)
      host().answered(id, '"dir" is a directory', true)
    end)
    pcall(ahead[2], ':e /x/dir<CR>ihello<Esc>')
    t.ok(vim.v.errmsg:find('"dir" is a directory', 1, true) ~= nil or ahead[1] ~= 'typed ahead', vim.v.errmsg)
    if ahead[1] ~= 'typed ahead' then -- Vim drops a failed command's mapping or macro, not typed keys
      t.eq({ 'one' }, vim.api.nvim_buf_get_lines(old, 0, -1, false))
    end
  end)

  t.test('with no answer the keys ' .. ahead[1] .. ' are dropped, and a late answer is for no other command', function()
    start()
    local old = t.document('a.txt', { 'one' })
    t.leave_commands_unanswered()
    host().wait_ms = 20
    pcall(ahead[2], ':e /x/new.txt<CR>ihello<Esc>')
    t.eq({ 'one' }, vim.api.nvim_buf_get_lines(old, 0, -1, false))
    t.eq('n', vim.api.nvim_get_mode().mode)
    local id = t.sent('eclipse_command')[1][6]
    host().answered(id, 'late', true)
    t.forget()
    host().wait_ms = 15000
    answer_later(open_new_file)
    vim.v.errmsg = ''
    t.type(':e /x/other.txt<CR>')
    t.eq('', vim.v.errmsg)
    t.eq(1, #t.commands())
  end)
end

t.test('the commands that close, save or reload wait for nothing', function()
  start()
  t.leave_commands_unanswered()
  for _, line in ipairs({ 'q', 'q!', 'close', 'bd', 'wq', 'x', 'wa', 'qa', 'wqa', 'e', 'e!', 'file n.txt', 'terminal',
                          'Eclipse window only', 'Eclipse window size + 5', 'Eclipse window tabclose 2 0' }) do
    vim.v.errmsg = ''
    t.forget()
    t.type(':' .. line .. '<CR>')
    t.eq('', vim.v.errmsg, line)
    local sent = t.sent('eclipse_command')
    if #sent > 0 then
      t.eq(0, sent[1][6], line)
    end
  end
end)

t.test('in_file: a document, or a file Eclipse opens an editor for', function()
  start()
  t.run('PROJECT_FILES')
  local ran_in_file = host().in_file
  t.document('a.txt', { 'a' })
  t.eq(true, ran_in_file(), 'a document')
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  vim.fn.writefile({ 'b' }, dir .. '/b.txt')
  vim.cmd('buffer ' .. vim.fn.bufadd(dir .. '/b.txt'))
  t.eq(true, ran_in_file(), 'a file with no editor yet')
  vim.uv.fs_symlink(dir .. '/nowhere', dir .. '/dangling.txt')
  vim.cmd('buffer ' .. vim.fn.bufadd(dir .. '/dangling.txt'))
  t.eq(true, ran_in_file(), 'a file the hook did not read')
  vim.cmd('enew | setlocal buftype=nofile')
  t.eq(false, ran_in_file(), 'a scratch buffer')
end)

t.test('what Eclipse has in front is not Neovim\'s: the keys typed ahead are dropped, without an error', function()
  for _, ahead in ipairs(AHEAD) do
    start()
    local old = t.document('a.txt', { 'one' })
    answer_later(function(id)
      host().answered(id, '', false)
    end)
    vim.v.errmsg = ''
    ahead[2](':tabnext<CR>ihello<Esc>')
    t.eq({ 'one' }, vim.api.nvim_buf_get_lines(old, 0, -1, false), ahead[1])
    t.eq('', vim.v.errmsg, ahead[1])
  end
end)

t.test('only a : line waits: not <Cmd>, Lua, an autocommand, the command-line window or what runs while one waits', function()
  start()
  t.document('a.txt', { 'one' })
  t.leave_commands_unanswered()
  local function ids()
    return vim.tbl_map(function(c)
      return c[6]
    end, t.sent('eclipse_command'))
  end
  host().wait_ms = 20 -- a line that waits, and fails, before them: nothing of it is left
  t.type(':tabnext<CR>')
  t.ok(ids()[1] > 0, 'the line waits')
  t.forget()
  vim.keymap.set('n', '<F20>', '<Cmd>Eclipse tabnext<CR>')
  t.type('<F20>')
  vim.cmd('Eclipse tabnext')
  host().tell('window', false, { 'split', 'below', 'same' })
  vim.api.nvim_create_autocmd('User', { pattern = 'X', nested = true, callback = function()
    vim.cmd([[exe "normal :tabnext\r"]])
  end })
  vim.cmd('doautocmd User X')
  t.type('q::tabnext<CR>') -- in the command-line window, a : line
  vim.cmd('silent! close')
  t.eq({ 0, 0, 0, 0, 0 }, ids(), '<Cmd>, Lua, tell, the autocommand, the command-line window')
  host().wait_ms = 15000

  t.forget()
  answer_later(function(id) -- runs while the first waits, as a timer's would
    vim.cmd([[exe "normal :tabnext\r"]])
    host().answered(id, '', true)
  end)
  vim.v.errmsg = ''
  t.type(':tabnext<CR>')
  local sent = ids()
  t.ok(sent[1] > 0, 'the line waited')
  t.eq(0, sent[2])
  t.eq('', vim.v.errmsg, 'and got its answer')
end)

t.test(':e +cmd of the current file waits for nothing, and runs there', function()
  start()
  local buf, name = t.document('a.txt', { 'one', 'two' })
  t.leave_commands_unanswered()
  t.type(':e +2 ' .. vim.fn.fnameescape(name) .. '<CR>')
  t.eq(0, t.sent('eclipse_command')[1][6])
  t.eq(2, vim.fn.line('.'))
  t.eq(buf, vim.api.nvim_get_current_buf())
end)

t.test('an abandoned line is in the history as typed before the next line begins, typed ahead too', function()
  start()
  t.type(':tabn 3<Esc>:let g:x = 1<CR>')
  t.eq('tabn 3', vim.fn.histget(':', -2))
  t.eq('let g:x = 1', vim.fn.histget(':', -1))
  t.type(':wa | q<Esc>:<Up><CR>') -- recalls the line as typed, which is refused again
  t.eq('wa | q', vim.fn.histget(':', -1))
end)

-- A :cfdo over files without an editor leaves their text in Neovim's buffers alone.
local function changed_file(text)
  local name = vim.fn.tempname() .. '.txt'
  vim.fn.writefile({ 'foo' }, name)
  vim.cmd('edit ' .. vim.fn.fnameescape(name))
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { text })
  return name, vim.api.nvim_get_current_buf()
end

t.test(':wa writes the files Neovim changed that no editor shows, then Eclipse saves its own', function()
  start()
  local a = changed_file('A')
  local b = changed_file('B')
  local doc, shown = t.document('doc.txt', { 'eclipse' })
  vim.bo[doc].modified = true
  t.type(':wa<CR>')
  t.eq({ 'A' }, vim.fn.readfile(a))
  t.eq({ 'B' }, vim.fn.readfile(b))
  t.eq({}, t.sent('eclipse_write'), "a document's write is Eclipse's own Save All")
  t.eq(true, vim.bo[doc].modified)
  t.eq({ { 'wall', false, {} } }, t.commands())
end)

t.test(':wa goes on after a file it cannot write; :wqa then closes nothing', function()
  start()
  local a, buf = changed_file('A')
  vim.bo[buf].readonly = true
  local b = changed_file('B')
  vim.v.errmsg = ''
  t.type(':wa<CR>')
  t.eq({ 'foo' }, vim.fn.readfile(a))
  t.eq({ 'B' }, vim.fn.readfile(b))
  t.ok(vim.v.errmsg:find('E45', 1, true), vim.v.errmsg)
  t.eq({ { 'wall', false, {} } }, t.commands(), 'the editors are saved all the same')
  t.forget()
  t.type(':wqa<CR>')
  t.eq({}, t.commands())
  t.type(':wa!<CR>')
  t.eq({ 'A' }, vim.fn.readfile(a))
end)

t.test(':qa closes nothing while Neovim holds a changed file no editor shows; :qa! drops the change', function()
  start()
  local a, buf = changed_file('A')
  local doc = t.document('doc.txt', { 'eclipse' })
  vim.bo[doc].modified = true
  local host = package.loaded['neovim4eclipse.host_commands']
  t.eq({ vim.api.nvim_buf_get_name(buf) }, host.own_changed_names(), "not the document, which is Eclipse's")
  vim.v.errmsg = ''
  t.type(':qa<CR>')
  t.eq({}, t.commands())
  t.ok(vim.v.errmsg:find('E162: No write since last change for buffer "' .. vim.api.nvim_buf_get_name(buf), 1, true), vim.v.errmsg)
  t.eq({ 'A' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false))

  t.type(':qa!<CR>')
  t.eq({ { 'qall', true, {} } }, t.commands())
  t.eq({}, host.own_changed_names())
  t.eq(true, vim.bo[doc].modified, "the editors' changes are Eclipse's to discard")
  t.type(':wa<CR>')
  t.eq({ 'foo' }, vim.fn.readfile(a), 'no later :wa writes it')
  vim.fn.bufload(buf)
  t.eq({ 'foo' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'read again when needed')
end)

t.test(':quitall! drops a changed file that windows show, too, and leaves the windows', function()
  start()
  local _, buf = changed_file('A')
  vim.cmd('split')
  t.type(':quitall!<CR>')
  t.eq(2, #vim.fn.win_findbuf(buf))
  t.eq({ 'foo' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false))
  t.eq({ { 'quitall', true, {} } }, t.commands())
  t.eq({}, package.loaded['neovim4eclipse.host_commands'].own_changed_names())
end)

t.test(':qa! goes on when a BufUnload handler fails after the change is gone', function()
  start()
  changed_file('A')
  vim.cmd('enew')
  vim.api.nvim_create_autocmd('BufUnload', { once = true, callback = function() error('boom') end })
  t.type(':qa!<CR>')
  t.eq({ { 'qall', true, {} } }, t.commands())
  t.eq({}, package.loaded['neovim4eclipse.host_commands'].own_changed_names())
end)

t.test(':qa goes to Eclipse when nothing is changed in Neovim alone', function()
  start()
  t.document('doc.txt', { 'eclipse' })
  t.type(':qa<CR>')
  t.eq({ { 'qall', false, {} } }, t.commands())
end)

-- "Written" is asked of the buffer: under :silent! a failed write raises no error.
t.test(':wqa closes nothing when a write failed without an error', function()
  start()
  local a, buf = changed_file('A')
  vim.bo[buf].readonly = true
  vim.v.errmsg = ''
  pcall(vim.cmd, 'silent! Eclipse wqall')
  t.eq({ 'foo' }, vim.fn.readfile(a))
  t.eq({}, t.commands())
  t.ok(vim.v.errmsg:find('E162', 1, true), vim.v.errmsg)
end)

if vim.fn.has('win32') == 0 then
  t.test(':wa leaves a file Neovim did not read alone, and asks for ! at a link to nothing', function()
    start()
    t.run('PROJECT_FILES')
    local refused = vim.fn.tempname() .. 'a\nb.txt' -- not read for the line break in its name
    vim.fn.writefile({ 'precious' }, refused)
    local link, target = vim.fn.tempname() .. '.txt', vim.fn.tempname() .. '-target.txt'
    vim.uv.fs_symlink(target, link)
    for _, name in ipairs({ refused, link }) do
      local buf = vim.fn.bufadd(name)
      vim.fn.bufload(buf)
      vim.api.nvim_buf_set_lines(buf, 0, -1, false, { ';' })
    end
    t.type(':wa<CR>')
    t.eq(0, vim.fn.filereadable(target), 'not made without !')
    t.type(':wa!<CR>')
    t.eq({ ';' }, vim.fn.readfile(target))
    t.eq({ 'precious' }, vim.fn.readfile(refused))
  end)
end

t.test(':wa asks for ! where a file was made since its name was opened as a new one', function()
  start()
  t.run('PROJECT_FILES')
  local name = vim.fn.tempname() .. '-new.txt'
  vim.cmd('edit ' .. vim.fn.fnameescape(name))
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'mine' })
  vim.fn.writefile({ 'other' }, name)
  t.type(':wqa<CR>')
  t.eq({ 'other' }, vim.fn.readfile(name))
  t.eq({}, t.commands(), 'nothing closes')
  t.type(':wa!<CR>')
  t.eq({ 'mine' }, vim.fn.readfile(name))
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'more' })
  t.type(':wa<CR>')
  t.eq({ 'more' }, vim.fn.readfile(name), 'its own file now')
end)

if vim.fn.has('win32') == 0 then
  -- Not only :wa: 'readonly' stops each command that writes, until a read or a write with ! gives it the text.
  t.test('no command without ! writes a file Neovim did not read', function()
    start()
    t.run('PROJECT_FILES')
    local refused = vim.fn.tempname() .. 'a\nb.txt'
    vim.fn.writefile({ 'precious' }, refused)
    local buf = vim.fn.bufadd(refused)
    vim.cmd('silent! buffer ' .. buf)
    vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'LICENSE' })
    for _, write in ipairs({ 'update', 'write', 'noautocmd wall' }) do
      local ok, err = pcall(vim.cmd, write)
      t.eq(false, ok, write)
      t.ok(tostring(err):find('E45', 1, true), tostring(err))
    end
    t.eq({ 'precious' }, vim.fn.readfile(refused))
    vim.cmd('write!')
    t.eq({ 'LICENSE' }, vim.fn.readfile(refused), 'with ! as asked')
    t.eq(false, vim.bo[buf].readonly)
  end)
end
