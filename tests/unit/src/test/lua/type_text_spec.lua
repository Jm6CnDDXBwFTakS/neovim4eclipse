-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.TYPE_TEXT (core/lua/typed_keys.lua): the re-typing of what Eclipse typed (core/KeyInput), only into an open
-- insert. Outside one the same characters would be Normal-mode commands: a pasted ":!cmd" would run.
-- What KeyInput does when it is refused is KeyInputTest.

local t = ...

local function setup()
  t.setup()
  t.run('TYPED_KEYS')
end

local function lines()
  return vim.api.nvim_buf_get_lines(0, 0, -1, false)
end

t.test('in insert mode the text is typed as raw characters, < and all, with no mapping', function()
  setup()
  vim.keymap.set('i', 'jk', '<Esc>')
  local typed = t.during('i', function() return t.run('TYPE_TEXT', '<b>jk:x') end)
  vim.keymap.del('i', 'jk')
  t.eq(true, typed)
  t.eq({ '<b>jk:x' }, lines(), 'jk stays two letters, <b> is not key notation')
end)

t.test('in replace mode the text is typed too', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abcdef' })
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  t.eq(true, t.during('R', function() return t.run('TYPE_TEXT', 'XY') end))
  t.eq({ 'XYcdef' }, lines())
end)

t.test('in normal mode nothing is typed, so the text cannot run as commands', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  t.eq(false, t.run('TYPE_TEXT', 'ddihello'))
  t.type('') -- runs whatever was queued: nothing
  t.eq({ 'keep' }, lines())
end)

t.test('after insert-mode Ctrl-O (niI) nothing is typed', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  local result = t.during('A<C-o>', function()
    return { vim.api.nvim_get_mode().mode, t.run('TYPE_TEXT', 'dd') }
  end)
  t.eq({ 'niI', false }, result)
  t.eq({ 'keep' }, lines())
end)

-- A pasted line that looks like a command, with its line break, is re-typed at Esc (InsertReplay
-- turns the break into Enter, then 0 Ctrl-D: \r0\4, InsertReplay.ENTER; the Enter is the part
-- tested here) and stays text, and dot repeats it as text. A ":lua" line stands in for ":!echo hi": it is just as much a
-- command, and its effect can be checked (vim.g.n4e_ran stays unset).
t.test('a pasted command line and its line break stay text, and dot repeats them as text', function()
  setup()
  vim.g.n4e_ran = nil
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  local typed = t.during('o', function() return t.run('TYPE_TEXT', ':lua vim.g.n4e_ran = 1\rx') end)
  t.eq(true, typed)
  t.type('.')
  t.eq({ 'keep', ':lua vim.g.n4e_ran = 1', 'x', ':lua vim.g.n4e_ran = 1', 'x' }, lines(),
    'the text, twice: once re-typed, once by the dot')
  t.eq(nil, vim.g.n4e_ran, 'nothing ran')
end)

-- A key that does nothing follows the text, so that Neovim still counts text to take while it handles
-- the last letter (SAFE_STATE_NOTICE's 'typed'). It must leave nothing behind.
t.test('while the last letter is handled there is still text to take, and the insert is as without that', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'one' })
  local pending = {}
  local watcher = vim.on_key(function(key)
    if key == 'b' or key == ')' then table.insert(pending, vim.fn.state('m') ~= '') end
  end)
  t.during('3i', function() return t.run('TYPE_TEXT', 'ab') end)
  vim.on_key(nil, watcher)
  t.eq(true, pending[1], 'at the b')
  t.eq({ 'abababone' }, lines(), 'the count')
  t.eq('ab', vim.fn.getreg('.'), 'the . register')
  t.type('$.')
  t.eq({ 'abababonabababe' }, lines(), 'the dot')
  t.type('uu')
  t.eq({ 'one' }, lines(), 'one undo step each')
end)

-- LuaScripts.BACK_OVER: after the re-typing, Neovim's cursor moves back over the typed text after
-- Eclipse's caret (util/InsertReplay.backOver) with <C-g>U<Left>, specifically to match mini.pairs as
-- closely as is reasonable: the move stays inside the insert, so a count and the dot repeat it.
-- MiniIntegrationTest compares the whole result with the pinned mini.pairs' own.
t.test('3i with hi() re-typed and a move back over the ) gives hi(hi(hi())), one undo step', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'x' })
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  local result = t.during('3i', function() return { t.run('TYPE_TEXT', 'hi()'), t.run('BACK_OVER', ')') } end)
  t.eq({ true, true }, result)
  t.eq({ 'hi(hi(hi()))x' }, lines(), 'each copy inside the one before, as mini.pairs makes them')
  t.eq({ 1, 8 }, vim.api.nvim_win_get_cursor(0), 'on the last (, one left of the insert cursor')
  t.type('u')
  t.eq({ 'x' }, lines())
end)

t.test('a character and its combining accent are one move, as one <Left> goes over both', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '' })
  local decomposed = 'e\u{301}' -- é as e and U+0301
  t.during('i', function()
    t.run('TYPE_TEXT', 'a(' .. decomposed .. ')')
    return t.run('BACK_OVER', decomposed .. ')')
  end)
  t.eq({ 'a(' .. decomposed .. ')' }, lines())
  t.eq({ 1, 1 }, vim.api.nvim_win_get_cursor(0), 'Esc from before the é: on the (')
end)

t.test('outside insert mode the move is refused, so nothing is moved', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  vim.api.nvim_win_set_cursor(0, { 1, 3 })
  t.eq(false, t.run('BACK_OVER', 'ep'))
  t.type('')
  t.eq({ 1, 3 }, vim.api.nvim_win_get_cursor(0))
  t.eq({ 'keep' }, lines())
end)

-- LuaScripts.SAFE_STATE_NOTICE: asked before a <C-c> (KeyInput.awaitIdleBeforeCtrlC) and after a re-typing. During a plain
-- insert it arranges one notice at the next SafeState, whether Neovim was idle or inside a handler;
-- in another mode (a handler's input() shows c) nothing, so the <C-c> cancels the prompt at once;
-- nor when 'eventignore' ignores SafeState, where the notice would never come. Its test fire runs
-- only its own autocommand. NeovimSessionIntegrationTest runs it with real handlers.
t.test('a SafeState notice is arranged once per insert, never outside one or when SafeState is ignored', function()
  setup()
  local function ours() return #vim.api.nvim_get_autocmds({ group = 'neovim4eclipse_safe_state' }) end
  local function in_insert(token, keys)
    local answer = t.during(keys or 'i', function() return t.run('SAFE_STATE_NOTICE', token) end)
    t.type('<Esc>')
    return answer
  end
  local users = 0
  vim.api.nvim_create_autocmd('SafeState', { callback = function() users = users + 1 end })
  t.eq(false, t.run('SAFE_STATE_NOTICE', 6), 'Normal mode, as in a prompt: no wait')
  t.eq('taken', t.run('SAFE_STATE_NOTICE', 6, true), 'Normal mode after the end of an insert: its handlers may run')
  t.eq(false, t.during(':', function() return t.run('SAFE_STATE_NOTICE', 6, true) end), 'a prompt all the same: no wait')
  t.eq('taken', in_insert(7), 'in an insert: wait for SafeState')
  t.eq('taken', in_insert(8, 'R'), 'in Replace mode too')
  t.eq('taken', in_insert(9, 'gR'), 'in Virtual Replace mode too')
  t.eq(0, users, "the test fire ran none of the user's SafeState autocommands")
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'one', '# vim: set tw=7:' })
  vim.bo.modeline, vim.bo.textwidth = true, 0
  t.eq('taken', in_insert(9), 'with a modeline in the buffer')
  t.eq(0, vim.bo.textwidth, 'the test fire applied no modeline')
  vim.bo.modeline = false
  t.eq(1, ours(), 'one notice arranged: its group is cleared each time')
  for _, ignored in ipairs({ 'SafeState', 'safestate', 'all', 'WinEnter,SafeState' }) do
    vim.o.eventignore = ignored
    t.eq(false, in_insert(5), "'eventignore' " .. ignored .. ': the notice would never come, no wait')
    t.eq(0, ours(), "'eventignore' " .. ignored .. ': none left behind')
  end
  vim.o.eventignore = 'all,-SafeState'
  t.eq('taken', in_insert(9), "'eventignore' all,-SafeState lets SafeState through: wait")
  vim.o.eventignore = ''
  local sent = {}
  local rpcnotify = vim.rpcnotify
  vim.rpcnotify = function(...) -- the plug-in's own SafeState sends eclipse_mode too
    if select(2, ...) == 'eclipse_safe_state' then table.insert(sent, { ... }) end
  end
  local ok, err = pcall(function()
    vim.api.nvim_exec_autocmds('SafeState', {})
    vim.api.nvim_exec_autocmds('SafeState', {})
  end)
  vim.rpcnotify = rpcnotify -- restored before any check, so later tests send for real
  t.ok(ok, err)
  t.eq({ { 0, 'eclipse_safe_state', 9 } }, sent, 'sent once, for the last wait asked for')
end)

-- The answer says whether Neovim still has fed text to take. After a re-typing the wait is short once it has
-- none (NeovimSession.awaitSafeState): a handler in getchar() lets no SafeState come.
t.test('the answer about SafeState says whether fed text is still to be taken', function()
  setup()
  local before, after = unpack(t.during('i', function()
    local none = t.run('SAFE_STATE_NOTICE', 1)
    vim.api.nvim_feedkeys('text', 'n', true)
    return { none, t.run('SAFE_STATE_NOTICE', 2) }
  end))
  t.type('<Esc>')
  t.eq('taken', before)
  t.eq('typed', after)
end)

-- LuaScripts.INSERT_KEY_MAPPED: asked right before a completion key goes to Neovim; a mapped one
-- (a completion plug-in's Ctrl-N) leaves the rest of the insert to Neovim (KeyInput.mappedInInsert).
t.test('a mapping that takes a completion key is told apart from none: global, buffer-local, Lua, empty, prefix', function()
  setup()
  vim.keymap.set('n', '<C-n>', 'j')
  t.eq(false, t.run('INSERT_KEY_MAPPED', '<C-n>'), 'a Normal-mode mapping is not one')
  vim.keymap.set('i', '<C-n>', function() end)
  t.eq(true, t.run('INSERT_KEY_MAPPED', '<C-n>'), 'a Lua callback, as nvim-cmp maps it')
  vim.keymap.del('i', '<C-n>')
  vim.keymap.set('i', '<C-p>', '<C-p>', { buf = 0 })
  t.eq(true, t.run('INSERT_KEY_MAPPED', '<C-p>'), 'a buffer-local one, as blink.cmp maps it')
  vim.api.nvim_create_buf(true, false)
  vim.cmd('enew')
  t.eq(false, t.run('INSERT_KEY_MAPPED', '<C-p>'), 'not in another buffer')
  vim.keymap.set('i', '<C-x>', '', { noremap = true })
  t.eq(true, t.run('INSERT_KEY_MAPPED', '<C-x><C-l>'), 'a mapping to nothing of the start takes the key too')
  vim.keymap.del('i', '<C-x>')
  vim.keymap.set('i', '<C-x><C-o>x', 'y')
  t.eq(true, t.run('INSERT_KEY_MAPPED', '<C-x><C-o>'), 'a longer mapping the key starts')
  t.eq(false, t.run('INSERT_KEY_MAPPED', '<C-x><C-l>'), 'not a key that starts no mapping')
  vim.keymap.del('i', '<C-x><C-o>x')
  vim.keymap.del('n', '<C-n>')
end)

-- KeyInput asks INSERT_KEY_MAPPED only for the completion keys, since Neovim maps none of them
-- itself; it does map other insert Ctrl keys (Ctrl-W to <C-G>u<C-W>). This fails if a release
-- starts to map one by default: Eclipse would then stop typing after every plain Ctrl-N.
t.test("Neovim's own default mappings take no completion key", function()
  setup()
  t.eq('<C-G>u<C-W>', vim.fn.mapcheck('<C-w>', 'i'), 'the defaults are loaded here (--clean keeps them)')
  for _, key in ipairs({ '<C-n>', '<C-p>', '<C-x>' }) do
    t.eq(false, t.run('INSERT_KEY_MAPPED', key), key)
  end
end)

--- A Neovim of its own with SETUP's part for the insert's end and the module, at rest in an insert.
local function in_an_insert()
  local child = t.typing_neovim()
  child.lua(([[
    vim.g.ran = 0
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
    vim.cmd(%s)
    assert(load(%s))(vim.api.nvim_list_chans()[1].id)
    assert(load(%s))()
  ]]):format(vim.inspect(t.insert_end_hook), vim.inspect(t.script('SETUP')), vim.inspect(t.script('TYPED_KEYS'))))
  child.type('i')
  return child
end

local COMMAND = ':let g:ran=1\rdd'

-- The mode is still `i` in both, but the insert is over before the next key is read.
t.test('text given as a plug-in ends the insert never runs as commands', function()
  for name, code in pairs({
    ['in the same turn'] = 'vim.cmd.stopinsert() vim.g.given = give()',
    ['given first'] = 'vim.g.given = give() vim.cmd.stopinsert()',
    ['in the middle of the end'] = [[
      vim.api.nvim_create_autocmd('InsertLeavePre', { once = true, callback = function() vim.g.given = give() end })
      vim.cmd.stopinsert()]],
  }) do
    for _, text in ipairs({ COMMAND, 'a\0b\3\27' .. COMMAND, 'é’' .. COMMAND }) do
      local child = in_an_insert()
      child.lua(([[
        local function give() return (function(...) %s end)(%s) end
        vim.schedule(function() %s vim.api.nvim_input('Az') end)
      ]]):format(t.script('TYPE_TEXT'), vim.inspect(text), code))
      child.settle()
      t.eq({ 0, { 'keepz' }, name ~= 'in the middle of the end' }, child.lua(
        'return { vim.g.ran, vim.api.nvim_buf_get_lines(0, 0, -1, false), vim.g.given }'), name)
      -- The next insert takes text again.
      child.type('<Esc>A')
      child.lua(("(function(...) %s end)('yes')"):format(t.script('TYPE_TEXT')))
      child.settle()
      t.eq({ 'keepzyes' }, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), name)
      child.stop()
    end
  end
end)

-- A plug-in's keys behind the text are its own, also when the text was read to its end in the insert: `<Esc>o` begins an
-- insert of the plug-in's.
t.test('only the text given is taken back, no key behind it', function()
  local child = in_an_insert()
  child.lua(([[
    vim.schedule(function()
      local given = (function(...) %s end)('ab')
      vim.api.nvim_feedkeys(vim.keycode('<Esc>oxy'), 'n', true)
    end)
  ]]):format(t.script('TYPE_TEXT')))
  child.settle()
  t.eq({ 'abkeep', 'xy' }, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'))
  child.stop()
end)
