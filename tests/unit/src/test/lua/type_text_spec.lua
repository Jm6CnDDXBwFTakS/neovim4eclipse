-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.TYPE_TEXT (core/lua/typed_keys.lua): the re-typing of what Eclipse typed (core/KeyInput), only into an open
-- insert. Outside one the same characters would be Normal-mode commands: a pasted ":!cmd" would run.
-- What KeyInput does when it is refused is KeyInputTest.

local t = ...

local function setup()
  t.setup()
  t.run('TYPED_KEYS', unpack(t.keys_together))
end

local function lines()
  return vim.api.nvim_buf_get_lines(0, 0, -1, false)
end

t.test('in insert mode the text is typed as raw characters, < and all, with no mapping', function()
  setup()
  vim.keymap.set('i', 'jk', '<Esc>')
  local typed = t.during('i', function() return t.run('TYPE_TEXT', '<b>jk:x', 0) end)
  vim.keymap.del('i', 'jk')
  t.eq(true, typed)
  t.eq({ '<b>jk:x' }, lines(), 'jk stays two letters, <b> is not key notation')
end)

t.test('in replace mode the text is typed too', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'abcdef' })
  vim.api.nvim_win_set_cursor(0, { 1, 0 })
  t.eq(true, t.during('R', function() return t.run('TYPE_TEXT', 'XY', 0) end))
  t.eq({ 'XYcdef' }, lines())
end)

t.test('in normal mode nothing is typed, so the text cannot run as commands', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  t.eq(false, t.run('TYPE_TEXT', 'ddihello', 0))
  t.type('') -- runs whatever was queued: nothing
  t.eq({ 'keep' }, lines())
end)

t.test('after insert-mode Ctrl-O (niI) nothing is typed', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  local result = t.during('A<C-o>', function()
    return { vim.api.nvim_get_mode().mode, t.run('TYPE_TEXT', 'dd', 0) }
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
  local typed = t.during('o', function() return t.run('TYPE_TEXT', ':lua vim.g.n4e_ran = 1\rx', 0) end)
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
  t.during('3i', function() return t.run('TYPE_TEXT', 'ab', 0) end)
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
  local result = t.during('3i', function() return { t.run('TYPE_TEXT', 'hi()', 0), t.run('BACK_OVER', ')', 0) } end)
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
    t.run('TYPE_TEXT', 'a(' .. decomposed .. ')', 0)
    return t.run('BACK_OVER', decomposed .. ')', 0)
  end)
  t.eq({ 'a(' .. decomposed .. ')' }, lines())
  t.eq({ 1, 1 }, vim.api.nvim_win_get_cursor(0), 'Esc from before the é: on the (')
end)

t.test('outside insert mode the move is refused, so nothing is moved', function()
  setup()
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
  vim.api.nvim_win_set_cursor(0, { 1, 3 })
  t.eq(false, t.run('BACK_OVER', 'ep', 0))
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
local function in_an_insert(in_terminal)
  local child = t.typing_neovim(in_terminal)
  child.lua(([[
    vim.g.ran = 0
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
    vim.cmd(%s)
    assert(load(%s))(%d)
    assert(load(%s))(unpack(%s))
  ]]):format(vim.inspect(t.insert_end_hook), vim.inspect(t.script('SETUP')), child.channel,
    vim.inspect(t.script('TYPED_KEYS')), vim.inspect(t.keys_together)))
  child.type('i')
  return child
end

local COMMAND = ':let g:ran=1\rdd'

-- The mode is still `i` as the text is given, but the insert is over when Neovim reads it.
t.test('text given as a plug-in ends the insert never runs as commands', function()
  for name, code in pairs({
    ['in the same turn'] = 'vim.cmd.stopinsert() give()',
    ['given first'] = 'give() vim.cmd.stopinsert()',
    ['in the middle of the end'] = [[
      vim.api.nvim_create_autocmd('InsertLeavePre', { once = true, callback = give })
      vim.cmd.stopinsert()]],
    ['read at once, in Normal mode'] = "give() vim.api.nvim_feedkeys(vim.keycode('<Esc>'), 'nx', false)",
    ["a prompt"] = "give() vim.schedule(vim.cmd.stopinsert) vim.fn.input('')",
  }) do
    for _, text in ipairs({ COMMAND, 'a\0b\3\27' .. COMMAND, 'é’' .. COMMAND }) do
      local child = in_an_insert()
      child.lua(([[
        local function give() (function(...) %s end)(%s, 0) end
        vim.schedule(function() vim.schedule(function() vim.g.done = 1 end) %s end)
      ]]):format(t.script('TYPE_TEXT'), vim.inspect(text), code))
      t.wait_for('the plug-in', function() return child.lua('return vim.g.done') == 1 end)
      child.type(name == 'a prompt' and '<CR>' or '<Esc>')
      child.type('Az')
      t.eq({ 0, { 'keepz' } }, child.lua('return { vim.g.ran, vim.api.nvim_buf_get_lines(0, 0, -1, false) }'), name)
      -- The next insert takes text again.
      child.type('<Esc>A')
      child.lua(("(function(...) %s end)('yes', 0)"):format(t.script('TYPE_TEXT')))
      child.settle()
      t.eq({ 'keepzyes' }, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), name)
      child.stop()
    end
  end
end)

-- `ab` is the text, all else a plug-in's keys, which do what they do without the text.
t.test("a plug-in's keys around the text stay", function()
  for code, want in pairs({
    -- the text is read in the insert
    ["give() keys('<Esc>oxy')"] = { 'abkeep', 'xy', 'two' },
    -- it is not
    ["give() keys('jx') vim.cmd.stopinsert()"] = { 'keep', 'wo' },
    ["keys('<Esc>jx') give()"] = { 'keep', 'wo' },
    ["keys('<Esc>onew<Esc>') give() keys('jx')"] = { 'keep', 'new', 'tw' },
    -- a part of it is
    ["vim.api.nvim_create_autocmd('InsertCharPre', { callback = function() vim.cmd.stopinsert() keys('jx') end }) give('a\\rb')"]
      = { 'akeep', 'wo' },
  }) do
    local child = in_an_insert()
    child.lua(([[
      vim.api.nvim_buf_set_lines(0, 1, -1, false, { 'two' })
      local function give(text) (function(...) %s end)(text or 'ab', 0) end
      local function keys(k) vim.api.nvim_feedkeys(vim.keycode(k), 'n', true) end
      vim.schedule(function() %s end)
    ]]):format(t.script('TYPE_TEXT'), code))
    child.settle()
    t.eq(want, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), code)
    child.stop()
  end
end)

-- A plug-in's question between inputsave() and inputrestore() puts the text aside, and Neovim waits for the user meanwhile.
t.test('text a plug-in puts aside for a question is still looked at after it', function()
  -- The question, the mode Neovim waits in, and the user's answer. The mapping is a completion plug-in's: Enter runs a
  -- function that feeds an Enter of its own.
  local mapped = "vim.keymap.set('c', '<CR>', function() vim.api.nvim_feedkeys('\\r', 'n', false) end) "
  for _, question in ipairs({
    { "vim.g.got = vim.fn.input('')", 'c', 'yes<CR>', 'yes' },
    { mapped .. "vim.g.got = vim.fn.input('')", 'c', 'yes<CR>', 'yes' },
    -- Other ends of input(): Shift+Enter, which Eclipse sends as <S-CR>, and `:help c_CTRL-\_CTRL-N`, which gives up.
    { "vim.g.got = vim.fn.input('')", 'c', 'yes<S-CR>', 'yes' },
    { "vim.g.got = vim.fn.input('')", 'c', 'yes<C-Bslash><C-n>', '' },
    { "vim.g.got = vim.fn.input('')", 'c', 'yes<C-Bslash><C-g>', '' },
    -- An Enter that ends the expression of a Ctrl-R =, not the answer. The mapping's `/` comes behind it.
    { "vim.cmd('cnoremap % <C-r>=\"dir\"<CR>/') vim.g.got = vim.fn.input('')", 'c', '%b<CR>', 'dir/b' },
    { "vim.g.got = vim.fn.confirm('Sure?', '&yes\\n&no')", 'r?', 'n', 2 },
  }) do
    local ask = 'vim.fn.inputsave() ' .. question[1] .. ' vim.fn.inputrestore() '
    for name, case in pairs({
      ['before its first key, then the insert ends'] = { 'give() ' .. ask .. 'vim.cmd.stopinsert()', { 'keep', 'two' } },
      ['before its first key, and the insert goes on'] = { 'give() vim.schedule(function() ' .. ask .. 'end)',
        { 'a:let g:ran=1', 'ddkeep', 'two' } },
      ['half read, then the insert ends'] = { [[
        vim.api.nvim_create_autocmd('InsertCharPre', { once = true, callback = function() -- at the `a`
          ]] .. ask .. [[ vim.cmd.stopinsert()
        end })
        give()]] }, -- no lines: Neovim itself drops the letter a handler asks at
    }) do
      local child = in_an_insert(question[2] == 'r?')
      child.lua(([[
        vim.api.nvim_buf_set_lines(0, 1, -1, false, { 'two' })
        local function give() (function(...) %s end)(%s, 0) end
        vim.schedule(function() %s end)
      ]]):format(t.script('TYPE_TEXT'), vim.inspect('a' .. COMMAND), case[1]))
      t.wait_for('the question', function() return child.mode() == question[2] end)
      child.type(question[3])
      local lines = child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)')
      name = question[1] .. ', ' .. name
      t.eq({ 0, 'two', question[4] }, { child.lua('return vim.g.ran'), lines[#lines], child.lua('return vim.g.got') }, name)
      t.eq(case[2] or lines, lines, name)
      child.stop()
    end
  end
end)

-- The same question, but the text comes back only after Neovim has waited for a key outside it.
t.test('text a plug-in gives back too late is thrown away', function()
  for name, over in pairs({ ['the insert is over'] = 'vim.cmd.stopinsert()', ['the insert goes on'] = '' }) do
    local child = in_an_insert(false)
    child.lua(([[
      vim.api.nvim_buf_set_lines(0, 1, -1, false, { 'two' })
      vim.api.nvim_create_autocmd('InsertCharPre', { once = true, callback = function() -- at the text's `a`
        local char = vim.v.char
        vim.fn.inputsave()
        vim.g.got = vim.fn.input('')
        vim.v.char = char -- the answer's Enter changed it
        %s
        vim.defer_fn(function() vim.fn.inputrestore() vim.g.back = 1 end, 20)
      end })
      vim.schedule(function() (function(...) %s end)(%s, 0) end)
    ]]):format(over, t.script('TYPE_TEXT'), vim.inspect('a' .. COMMAND)))
    t.wait_for('the question', function() return child.mode() == 'c' end)
    child.type('yes<CR>')
    t.wait_for('the late inputrestore()', function() return child.lua('return vim.g.back') == 1 end)
    child.settle()
    local lines = child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)')
    t.eq({ 'yes', 0, { 'akeep', 'two' } }, { child.lua('return vim.g.got'), child.lua('return vim.g.ran'), lines }, name)
    child.type(over == '' and 'Q<Esc>' or 'iQ<Esc>')
    t.ok(child.lua('return vim.api.nvim_buf_get_lines(0, 0, 1, false)')[1]:find('Q', 1, true), name .. ': the next key counts')
    child.stop()
  end
end)

-- The mouse on inputlist(): each event with its row from the top; -1 is the prompt, the last row.
local CLICK = { { 'left', 'press', 1 }, { 'left', 'release', 1 } }
local DRAG = { { 'left', 'press', -1 }, { 'left', 'drag', 1 }, { 'left', 'release', 1 } }
local RELEASE = { { 'left', 'press', -1 }, { 'left', 'release', 1 } }
local RIGHT = { { 'right', 'press', 1 }, { 'right', 'release', 1 } }

-- The second question comes at once, without inputsave(), so the text is what Neovim reads next.
t.test("the text does not answer a plug-in's second question", function()
  for _, question in ipairs({
    { "vim.fn.input('')", 'yes<CR>' },
    { "vim.fn.input('')", 'yes<S-CR>' },
    { "vim.fn.input('')", 'yes<kEnter>' },
    { "vim.fn.input('')", 'yes<C-Bslash><C-n>' },
    { "vim.fn.input('')", 'yes<C-Bslash><C-g>' },
    { "vim.fn.inputsecret('')", 'yes<CR>' },
    { "vim.fn.inputlist({ 'Which?', '1. one', '2. two' })", '1<CR>' },
    { "vim.fn.inputlist({ 'Which?', '1. one', '2. two' })", 'q' },
    { "vim.fn.inputlist({ 'Which?', '1. one', '2. two' })", CLICK },
    { "vim.fn.inputlist({ 'Which?', '1. one', '2. two' })", DRAG },
    { "vim.fn.inputlist({ 'Which?', '1. one', '2. two' })", RELEASE },
    { "vim.fn.inputlist({ 'Which?', '1. one', '2. two' })", RIGHT },
    { "vim.fn.confirm('Sure?', '&yes\\n&no')", 'n' },
  }) do
    for _, asked in ipairs({ { "vim.fn.input('')", 'n<CR>', 'n' }, { "vim.fn.confirm('Delete?', '&yes\\n&no', 0)", 'n', 2 } }) do
      local first, answer, name = question[1], question[2], question[1] .. ' ' .. vim.inspect(question[2]) .. ', ' .. asked[1]
      local child = in_an_insert(true)
      child.lua(([[
        vim.api.nvim_create_autocmd('InsertCharPre', { callback = function()
          if vim.v.char == '=' then
            vim.fn.inputsave() vim.g.first = %s vim.fn.inputrestore()
            vim.g.second = %s
          end
        end })
        vim.schedule(function() (function(...) %s end)('a=xyz', 0) end)
      ]]):format(first, asked[1], t.script('TYPE_TEXT')))
      local waits = answer == 'n' and 'r?' or 'c'
      t.wait_for('the first question', function() return child.mode() == waits end)
      if type(answer) == 'table' then
        for _, mouse in ipairs(answer) do
          child.lua(("vim.api.nvim_input_mouse('%s', '%s', '', 0, %d %% vim.o.lines, 2)"):format(unpack(mouse)))
          child.settle()
        end
      else
        child.type(answer)
      end
      child.type(asked[2]) -- not with the first: confirm() drops the keys behind its answer
      t.eq(asked[3], child.lua('return vim.g.second'), name)
      child.stop()
    end
  end
end)

-- getchar() takes keys without vim.on_key hearing of them. However many it takes, no letter of the text is left that the
-- plug-in does not know: each one here would change the lines (`D`, `J`, `x`) or move the cursor (`G`) as a command.
t.test('text whose first keys a plug-in takes for itself never runs as commands', function()
  for taken = 0, 9 do
    local child = in_an_insert()
    child.lua(([[
      vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep', 'two', 'three' })
      local function give() (function(...) %s end)('DJGxDJG', 0) end
      vim.schedule(function()
        give()
        for _ = 1, %d do vim.fn.getchar(0) end
        vim.cmd.stopinsert()
      end)
    ]]):format(t.script('TYPE_TEXT'), taken))
    child.settle()
    t.eq({ { 'keep', 'two', 'three' }, 1, 'n' }, { child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'),
      child.lua("return vim.fn.line('.')"), child.mode() }, taken .. ' keys taken')
    child.stop()
  end
end)

-- Neovim has eight keys to read for `abc`: one for each letter, one for the end, and as many to spare.
t.test('keys a plug-in takes while the insert goes on cost the text nothing up to half, then its last letters', function()
  for taken, want in pairs({ [4] = 'abckeep', [5] = 'abckeep', [6] = 'abkeep', [7] = 'akeep', [8] = 'keep' }) do
    local child = in_an_insert()
    child.lua(([[
      vim.schedule(function()
        (function(...) %s end)('abc', 0)
        for _ = 1, %d do vim.fn.getchar(0) end
      end)
    ]]):format(t.script('TYPE_TEXT'), taken))
    child.settle()
    t.eq(want, child.lua('return vim.api.nvim_get_current_line()'), taken .. ' keys taken')
    child.stop()
  end
end)

t.test('a plug-in that takes a key at every letter costs the text, its copies and the dot nothing', function()
  local child = in_an_insert()
  child.type('<Esc>2A')
  child.lua(([[
    vim.bo.autoindent = true
    vim.api.nvim_create_autocmd('InsertCharPre', { callback = function()
      if vim.fn.state('m') ~= '' then vim.fn.getchar(0) end -- not with the copies: they come from elsewhere
    end })
    vim.schedule(function() (function(...) %s end)(%s, 0) end)
  ]]):format(t.script('TYPE_TEXT'), vim.inspect('hello' .. t.keys_together[1] .. '  b')))
  child.settle()
  child.type('<Esc>.')
  t.eq({ 'keephello', '  bhello', '  bhello', '  bhello', '  b' }, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'))
  child.stop()
end)

-- Some of the text's keys mean something only together. A lone <C-g> would wait for the user's next key, an Esc say; a `U`,
-- or the `0` of a line break without its Ctrl-D, would be typed. The third text ends a completion (Ctrl-X Ctrl-Z): a
-- Ctrl-X alone would wait for a key too.
t.test('keys a plug-in takes do not cut in half what belongs together', function()
  for taken, want in pairs({
    [0] = { 'a(Zep)', { 'a', '  bZ' } },
    [4] = { 'a(Zep)', { 'a', '  bZ' } }, -- the last of a move's marks but one
    [5] = { 'a(eZp)', { 'a', '  bZ' } },
    [6] = { 'a(epZ)', { 'a', '  bZ' } },
    [7] = { 'a(epZ)', { 'a', '  bZ' } }, -- the last of a line break's
    [8] = { 'a(epZ)', { 'a', '  Z' } },
    [9] = { 'a(epZ)', { 'a', ' Z' } },
    [10] = { 'a(epZ)', { 'a', 'Z' } },
    [11] = { 'a(epZ)', { 'aZ' } },
    [12] = { 'a(epZ)', { 'Z' } },
  }) do
    for i, call in ipairs({ { 'BACK_OVER', 'ep' }, { 'TYPE_TEXT', 'a' .. t.keys_together[1] .. '  b' },
      { 'TYPE_TEXT', t.keys_together[2] } }) do
      local child = in_an_insert()
      child.lua(([[
        vim.bo.autoindent = true
        vim.api.nvim_buf_set_lines(0, 0, -1, false, { %q })
        vim.api.nvim_win_set_cursor(0, { 1, %d })
        vim.schedule(function()
          (function(...) %s end)(%s, 0)
          for _ = 1, %d do vim.fn.getchar(0) end
        end)
      ]]):format(i == 1 and 'a(ep)' or '', i == 1 and 4 or 0, t.script(call[1]), vim.inspect(call[2]), taken))
      child.settle()
      child.type('Z<Esc>')
      local lines = i == 1 and { want[1] } or i == 2 and want[2] or { 'Z' }
      t.eq({ lines, 'n' }, { child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), child.mode() },
        call[1] .. ', ' .. taken .. ' keys taken')
      child.stop()
    end
  end
end)

-- The insert ends in the middle of such keys, and the rest must not run as commands. Example: `D` would delete `ep`.
t.test('the rest of a move back or a line break is no command', function()
  for at, want in pairs({
    ['<C-G>'] = { 'keep' }, ['U'] = { 'keep' }, ['<Left>'] = { 'keep' }, -- a move back over `ee`
    ['<CR>'] = { 'keep' }, ['0'] = { 'ke', 'ep' }, ['<C-D>'] = { 'ke', '0ep' }, -- Enter and `D`
  }) do
    local child = in_an_insert()
    local move = at:find('G') or at == 'U' or at == '<Left>'
    child.lua(([[
      vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'keep' })
      vim.api.nvim_win_set_cursor(0, { 1, 2 })
      vim.on_key(function(key) if vim.fn.keytrans(key) == %q then vim.cmd.stopinsert() end end)
      vim.schedule(function() (function(...) %s end)(%s, 0) end)
    ]]):format(at, t.script(move and 'BACK_OVER' or 'TYPE_TEXT'), vim.inspect(move and 'ee' or t.keys_together[1] .. 'D')))
    child.settle()
    t.eq({ want, 'n' }, { child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), child.mode() }, at)
    child.stop()
  end
end)

-- There are 16 marks (typed_keys.lua), so the later texts have the last one's mark.
t.test('many texts given at once are typed in their order', function()
  setup()
  local want = {}
  t.during('i', function()
    for i = 1, 40 do
      want[i] = ('<%d>'):format(i)
      t.run('TYPE_TEXT', want[i], 0)
    end
  end)
  t.eq({ table.concat(want) }, lines())
end)

-- An error in a plug-in's vim.on_key throws away the keys that wait, the text's marks too. Its letters must not come with
-- the later text that has the same mark.
t.test('the rest of a text an error threw away does not come back', function()
  local child = in_an_insert()
  child.lua(([[
    function _G.give(text) (function(...) %s end)(text, 0) end
    vim.on_key(function(key) if key == '!' then error('at the !') end end)
    vim.schedule(function() give('a!OLD') end)
  ]]):format(t.script('TYPE_TEXT')))
  child.settle()
  child.type('<Esc>ccx') -- away with the error's message, and a line of its own
  local want = 'x'
  for i = 1, 20 do
    child.lua(('give("<%d>")'):format(i))
    child.settle()
    want = want .. ('<%d>'):format(i)
  end
  t.eq(want, child.lua('return vim.api.nvim_get_current_line()'))
  child.stop()
end)

-- A line break typed into a prompt buffer answers the plug-in (`:help prompt-buffer`).
t.test('text goes into its own buffer only', function()
  for name, order in pairs({ ['entered before'] = { 'enter()', 'give()' }, ['entered behind'] = { 'give()', 'enter()' } }) do
    for _, script in ipairs({ 'TYPE_TEXT', 'BACK_OVER' }) do
      local child = in_an_insert()
      child.lua(([[
        local home = vim.api.nvim_get_current_buf()
        local prompt = vim.api.nvim_create_buf(false, true)
        vim.bo[prompt].buftype = 'prompt'
        vim.fn.prompt_setcallback(prompt, function() vim.g.answered = true end)
        local function give() vim.g.given = (function(...) %s end)('ab\r', home) end
        local function enter()
          vim.api.nvim_open_win(prompt, true, { relative = 'editor', row = 1, col = 1, width = 9, height = 1 })
        end
        vim.schedule(function() %s %s end)
      ]]):format(t.script(script), order[1], order[2]))
      child.settle()
      t.eq({ order[1] == 'give()', { '% ' }, { 1, 2 } }, child.lua('return { vim.g.given, vim.api.nvim_buf_get_lines(0, 0, -1, '
        .. 'false), vim.api.nvim_win_get_cursor(0), vim.g.answered }'), script .. ' ' .. name)
      child.stop()
    end
  end
end)

-- A handler that asks for a key itself can take the one behind the text. The user's next keys are not thrown away for it.
t.test("a handler's getchar() behind the text costs no key", function()
  local child = in_an_insert()
  child.lua(([[
    vim.o.eventignore = 'SafeState'
    vim.api.nvim_create_autocmd('InsertCharPre', { callback = function()
      if vim.v.char == 'b' then vim.fn.getchar(0) end
    end })
    vim.schedule(function() (function(...) %s end)('ab', 0) end)
  ]]):format(t.script('TYPE_TEXT')))
  child.settle()
  child.type('<Esc>x')
  t.eq({ 'akeep' }, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'))
  child.stop()
end)

-- The user has typed something else by then: their keys count, and the text is still too late.
t.test('text given back after the next key is thrown away too', function()
  for name, case in pairs({
    ['the insert is over'] = { 'vim.cmd.stopinsert()', 'j', { 'akeep', 'two', 'three' }, 'x', { 'akeep', 'wo', 'three' } },
    ['the insert goes on'] = { '', 'Q', { 'aQkeep', 'two', 'three' }, 'R<Esc>', { 'aQRkeep', 'two', 'three' } },
    ['another insert is open'] = { 'vim.cmd.stopinsert()', 'jiQ', { 'akeep', 'Qtwo', 'three' }, 'R<Esc>', { 'akeep', 'QRtwo', 'three' } },
    -- <F2> is mapped to <Ignore>, the key behind the text, as an <expr> mapping that does nothing is.
    ['after an <Ignore>'] = { 'vim.cmd.stopinsert()', '<F2>', { 'akeep', 'two', 'three' }, '0jx', { 'akeep', 'wo', 'three' } },
    ['after an <Ignore>, in the insert'] = { '', '<F2>', { 'akeep', 'two', 'three' }, 'R<Esc>', { 'aRkeep', 'two', 'three' } },
    -- <F3> gives another text, <F4> ends the insert too.
    ['after another text'] = { '', '<F3>', { 'anewkeep', 'two', 'three' }, 'R<Esc>', { 'anewRkeep', 'two', 'three' } },
    ['after another text and the end'] = { '', '<F4>', { 'anewkeep', 'two', 'three' }, '0jx', { 'anewkeep', 'wo', 'three' } },
  }) do
    local child = in_an_insert(false)
    child.lua(([[
      vim.api.nvim_buf_set_lines(0, 1, -1, false, { 'two', 'three' })
      vim.api.nvim_create_autocmd('InsertCharPre', { once = true, callback = function() -- at the text's `a`
        local char = vim.v.char
        vim.fn.inputsave()
        vim.fn.input('')
        vim.v.char = char
        %s
      end })
      local function give(text) (function(...) %s end)(text, 0) end
      vim.schedule(function() give(%s) end)
      vim.keymap.set({ 'n', 'i' }, '<F2>', '"<Ignore>"', { expr = true, replace_keycodes = false })
      vim.keymap.set('i', '<F3>', function() give('new') end)
      vim.keymap.set('i', '<F4>', function() give('new') vim.schedule(vim.cmd.stopinsert) end)
    ]]):format(case[1], t.script('TYPE_TEXT'), vim.inspect('a' .. COMMAND)))
    t.wait_for('the question', function() return child.mode() == 'c' end)
    child.type('yes<CR>')
    child.type(name == 'the insert is over' and '0' .. case[2] or case[2])
    child.lua('vim.schedule(function() vim.fn.inputrestore() vim.g.back = 1 end)')
    t.wait_for('the late inputrestore()', function() return child.lua('return vim.g.back') == 1 end)
    child.settle()
    local lines = child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)')
    t.eq({ 0, case[3] }, { child.lua('return vim.g.ran'), lines }, name)
    child.type(case[4])
    t.eq(case[5], child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), name .. ': the next key counts')
    child.stop()
  end
end)

-- The way back over the text (BACK_OVER) is as late as the text: its `U` would undo the line in Normal mode.
t.test('a way back that is read outside the insert does nothing', function()
  local child = in_an_insert()
  child.type('Z<Esc>i')
  child.lua(([[
    vim.schedule(function() vim.cmd.stopinsert() (function(...) %s end)('ab', 0) end)
  ]]):format(t.script('BACK_OVER')))
  child.settle()
  t.eq({ { 'Zkeep' }, 'n' }, { child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), child.mode() })
  child.stop()
end)

-- Enter's `0` and its Ctrl-D (InsertReplay.ENTER).
t.test("a line break takes Neovim's own indent away, in a count's copies and the dot too", function()
  setup()
  vim.bo.autoindent = true
  vim.api.nvim_buf_set_lines(0, 0, -1, false, { '    foo' })
  t.during('2A', function() return t.run('TYPE_TEXT', '\r0\4  é’', 0) end)
  t.eq({ '    foo', '  é’', '  é’' }, lines())
  t.type('.')
  t.eq({ '    foo', '  é’', '  é’', '  é’', '  é’' }, lines())
  vim.bo.autoindent = false
end)

-- A plug-in's own vim.on_key. If it ends the insert at a letter, Neovim reads that letter again, in Normal mode.
t.test('a letter at which a plug-in ends the insert is no command', function()
  for text, want in pairs({ ['D'] = 'keep', ['aDD'] = 'akeep', ['xx'] = 'keep' }) do
    local child = in_an_insert()
    child.lua(([[
      vim.on_key(function(key) if key == %q then vim.cmd.stopinsert() end end)
      vim.schedule(function() (function(...) %s end)(%q, 0) end)
    ]]):format(text:sub(-1), t.script('TYPE_TEXT'), text))
    child.settle()
    t.eq({ { want }, 'n' }, { child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'), child.mode() }, text)
    child.stop()
  end
end)

-- The same, with a key of the plug-in's own read between a mark and the letter it brings, or with that letter put aside.
t.test('a letter is still looked at when a plug-in puts something in front of it', function()
  for code, text in pairs({
    ["keys('<Esc>')"] = 'DJG',
    ["keys('<C-o>')"] = 'DJG', -- it stays in the insert's Normal mode (`niI`): no key comes for it
    ["keys('<Cmd>lua enter()<CR>')"] = '\r',
    ["vim.cmd.stopinsert() aside()"] = 'DJG',
  }) do
    local child = in_an_insert()
    child.lua(([[
      vim.api.nvim_buf_set_lines(0, 1, -1, false, { 'two' })
      vim.g.home = vim.api.nvim_get_current_buf()
      local prompt = vim.api.nvim_create_buf(false, true)
      vim.bo[prompt].buftype = 'prompt'
      vim.fn.prompt_setcallback(prompt, function() vim.g.answered = true end)
      function _G.enter()
        vim.api.nvim_open_win(prompt, true, { relative = 'editor', row = 1, col = 1, width = 9, height = 1 })
      end
      local function keys(k) vim.api.nvim_feedkeys(vim.keycode(k), 'in', false) end
      local function aside()
        vim.fn.inputsave()
        vim.defer_fn(function() vim.fn.inputrestore() vim.g.back = 1 end, 20)
      end
      local function give() (function(...) %s end)(%s, 0) end
      give() -- the plug-in's watcher comes behind the text's own, so it has the letter in front already
      local done = false
      vim.on_key(function(key)
        if not done and vim.fn.keytrans(key):find('X%%dRelease') then
          done = true
          %s
        end
      end)
    ]]):format(t.script('TYPE_TEXT'), vim.inspect(text), code))
    if code:find('aside()', 1, true) then
      t.wait_for('the late inputrestore()', function() return child.lua('return vim.g.back') == 1 end)
    end
    child.settle()
    t.eq({ { 'keep', 'two' } }, child.lua('return { vim.api.nvim_buf_get_lines(vim.g.home, 0, -1, false), vim.g.answered }'), code)
    child.stop()
  end
end)

-- The first text is put aside with its `D` in front. It comes back in Normal mode; the later text has a `D` of its own.
t.test('a letter put aside is not taken for the same letter of a later text', function()
  for _ = 1, 4 do -- the texts are kept in a table without an order
    local child = in_an_insert()
    child.lua(([[
      function _G.give(text) (function(...) %s end)(text, 0) end
      give('DD')
      local done = false
      vim.on_key(function(key)
        if not done and vim.fn.keytrans(key):find('X%%dRelease') then
          done = true
          vim.fn.inputsave()
        end
      end)
    ]]):format(t.script('TYPE_TEXT')))
    child.settle()
    child.lua("give('xDy')")
    child.settle()
    child.lua('vim.schedule(vim.cmd.stopinsert)')
    child.settle()
    child.lua('vim.schedule(vim.fn.inputrestore)')
    child.settle()
    t.eq({ 'xDykeep' }, child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)'))
    child.stop()
  end
end)

t.test("a letter an error threw away does not cost the user's next insert that letter", function()
  local child = in_an_insert()
  child.lua(([[
    local failed = false
    vim.on_key(function(key)
      if not failed and vim.fn.keytrans(key):find('X%%dRelease') then
        failed = true
        error('at a mark')
      end
    end)
    vim.keymap.set('i', 'Q', 'axa')
    vim.schedule(function() (function(...) %s end)('x', 0) end)
  ]]):format(t.script('TYPE_TEXT')))
  child.settle()
  child.type('<Esc>ccQ')
  t.eq('axa', child.lua('return vim.api.nvim_get_current_line()'))
  child.stop()
end)

-- An error in a plug-in's vim.on_key throws away the keys that wait. A mark was heard then, its letter was not.
t.test("the key after an error at a mark is a plug-in's own", function()
  local child = in_an_insert()
  child.lua(([[
    vim.on_key(function(key) if vim.fn.keytrans(key):find('X1Release') then error('at a mark') end end)
    vim.schedule(function() (function(...) %s end)('ab', 0) end)
  ]]):format(t.script('TYPE_TEXT')))
  child.settle()
  child.lua('vim.schedule(vim.cmd.stopinsert)')
  child.settle()
  local before = #child.lua('return vim.api.nvim_get_current_line()')
  child.lua("vim.api.nvim_feedkeys('x', 'n', false)")
  child.settle()
  t.eq(before - 1, #child.lua('return vim.api.nvim_get_current_line()'))
  child.stop()
end)
