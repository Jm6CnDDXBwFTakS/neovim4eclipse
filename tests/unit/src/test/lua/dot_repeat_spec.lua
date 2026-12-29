-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.DOT_REPEAT (core/lua/dot_repeat.lua): `.` after an insert Eclipse typed and a plug-in ended. In a
-- Neovim of its own (t.typing_neovim), since CmdAtom comes only for keys typed at the main loop. EditorEndToEndTest
-- runs it with Eclipse's text.
local t = ...

local LINE = 'one (two "pq" five) xe six'

--- A Neovim with four equal lines, the cursor on the `t` of `two`, in which `typed` is what the next insert's
--- end brings, as insert_end.lua does it: written as lines, and told to the module.
local function neovim(typed)
  local child = t.typing_neovim()
  child.lua(([[
    assert(load(%s))()
    local typed = %s
    vim.api.nvim_buf_set_lines(0, 0, -1, false, { %q, %q, %q, 'last' })
    vim.api.nvim_win_set_cursor(0, { 1, 5 })
    vim.g.seen = {}
    vim.api.nvim_create_autocmd('InsertLeavePre', { callback = function()
      if typed then
        local at = vim.api.nvim_win_get_cursor(0)
        vim.api.nvim_buf_set_text(0, at[1] - 1, at[2], at[1] - 1, at[2], { typed })
        vim.api.nvim_win_set_cursor(0, { at[1], at[2] + #typed }) -- Eclipse's caret
        package.loaded['neovim4eclipse.dot_repeat'].expect(typed)
        typed = nil
      end
    end })
  ]]):format(vim.inspect(t.script('DOT_REPEAT')), vim.inspect(typed), LINE, LINE, LINE))
  return child
end

--- `entry` typed, the insert ended by `stop`, then `after` typed. Returns the lines.
local function lines_after(typed, entry, after, stop, before)
  local child = neovim(typed)
  if before then
    child.lua(before)
  end
  child.type(entry)
  child.lua(('vim.schedule(function() %s end)'):format(stop or 'vim.cmd.stopinsert()'))
  child.settle()
  child.type(after)
  local lines = child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)')
  local result = { lines = lines, lua = child.lua }
  return result, child
end

--- What the same keys do in a Neovim that types the text itself. `stop`: as for lines_after(), or the user's Esc.
local function plain(typed, entry, after, stop)
  local child = neovim(nil)
  if stop then
    child.type(entry .. typed)
    child.lua(('vim.schedule(function() %s end)'):format(stop))
    child.settle()
    child.type(after)
  else
    child.type(entry .. typed .. '<Esc>' .. after)
  end
  local lines = child.lua('return vim.api.nvim_buf_get_lines(0, 0, -1, false)')
  child.stop()
  return lines
end

t.test('`.` repeats the text with every way into an insert', function()
  for _, entry in ipairs({ 'i', 'I', 'a', 'A', 'o', 'O', 'gI', 's', '3s', 'S', 'C', 'cw', '2cw', 'c2w', 'cc', 'ciw', 'ct ',
    'cfe', 'cF(', 'ci(', 'ci"', 'cis', 'cip', 'cb', 'c$', 'cj', '"xcw', '"_cw' }) do
    local result, child = lines_after('AB', entry, 'j05l.')
    t.eq(plain('AB', entry, 'j05l.'), result.lines, entry)
    child.stop()
  end
end)

-- Neovim writes the byte 128 of a character as three in the keys it tells. "’" and "À" have one, "é" has none.
t.test('a character of several bytes is found', function()
  local text = "vim.api.nvim_buf_set_lines(0, 0, 2, false, { 'one two’s À é five', 'six’s À é ten' })"
  for _, entry in ipairs({ 'ct’', 'cfÀ', 'ctÀ', 'cfé', 'vf’c', 'c/’s<CR>', 'c/À é<CR>' }) do
    local result, child = lines_after('AB’', entry, 'j0.', nil, text)
    t.eq({ 'AB’', 'AB’' }, { result.lines[1]:match('AB’'), result.lines[2]:match('^AB’') }, entry)
    child.stop()
  end
end)

-- Each `.` on other text than the insert's: `viw` selects a longer word there, `V` an indented line.
t.test('a Visual change is repeated by its keys', function()
  for _, entry in ipairs({ 'viwc', 'v2lc', 'vec', 'v$c', 'vjc', 'v2jhc', 'vfec', 'vawoc', 'vi(c', 'vapc', 'Vc', 'Vjc', 'vC', 'vS', 'vR',
    'viw"xc', '"xviwc', 'v<Right>c', 'viw"_c' }) do
    local result, child = lines_after('AB', entry, 'j09l.')
    t.eq(plain('AB', entry, 'j09l.'), result.lines, entry)
    child.stop()
  end
end)

t.test('a change up to a match, or of one, is repeated by its search', function()
  for _, entry in ipairs({ 'c/fi<CR>', 'c/fi/e<CR>', 'c?on<CR>', '2c/e<CR>', 'c/[xs]<CR>', '"xc/pq<CR>', '/fi<CR>ggcn', '/fi<CR>gg$cN',
    '/five<CR>ggcgn', '/five<CR>GcgN', 'c/last<CR>', '"_c/fi<CR>', 'jc/^one<CR>', '/last<CR>ggcn', '/s.x<CR>gg"xcgn', '/five<CR>:nohlsearch<CR>ggcgn' }) do
    local result, child = lines_after('AB', entry, 'j0.')
    t.eq(plain('AB', entry, 'j0.'), result.lines, entry)
    child.stop()
  end
end)

-- Its only other match is two lines down, where the `.` finds it.
t.test('a match at the end of a line is found', function()
  local text = "vim.api.nvim_buf_set_lines(0, 0, -1, false, { 'one two five', 'none', 'three five' })"
  for entry, want in pairs({ ['c/five$<CR>'] = { 'one tABfive', 'none', 'ABfive' },
    ['/five$<CR>ggcgn'] = { 'one two AB', 'none', 'three AB' } }) do
    local result, child = lines_after('AB', entry, 'jj0.', nil, text)
    t.eq(want, result.lines, entry)
    child.stop()
  end
end)

t.test('the second pair of brackets around the cursor', function()
  local result, child = lines_after('AB', 'c2i(', '', nil, "vim.api.nvim_buf_set_lines(0, 0, 1, false, { 'a ((two)) b' })")
  t.eq('a (AB) b', result.lines[1])
  t.eq('AB', result.lua("return vim.fn.getreg('.')"))
  child.stop()
end)

-- A register has it as a line break, which cannot be put into a buffer's line.
t.test('a NUL character in the deleted text is no error', function()
  for _, entry in ipairs({ 'cc', 'C', 'viwc', 'c/xe<CR>' }) do
    local result, child = lines_after('AB', entry, '', nil, "vim.api.nvim_buf_set_lines(0, 0, 1, false, { 'one a\0b two xe' })")
    t.eq('AB', result.lua("return vim.fn.getreg('.')"), entry)
    child.stop()
  end
end)

t.test('the last search stays', function()
  local see = "return { vim.fn.getreg('/'), vim.v.searchforward, vim.v.hlsearch, vim.fn.histnr('/'), vim.fn.histget('/', -1) }"
  for _, entry in ipairs({ 'c/fi<CR>', 'c?on<CR>', '/five<CR>ggcgn', '/two<CR>:nohlsearch<CR>viwc' }) do
    for _, stop in ipairs({ 'vim.cmd.stopinsert()', "vim.api.nvim_feedkeys(vim.keycode('<Esc>?last<CR>'), 'nt', false)" }) do
      local child = neovim(nil)
      child.type(entry .. 'AB')
      child.lua(('vim.schedule(function() %s end)'):format(stop))
      child.settle()
      local want = child.lua(see)
      child.stop()
      local result
      result, child = lines_after('AB', entry, '', stop)
      t.eq(want, result.lua(see), entry .. ' ' .. stop)
      if not (entry:match('gn$') and stop:match('last')) then -- `cgn` is of the new pattern then, and has no match to try
        t.eq('AB', result.lua("return vim.fn.getreg('.')"), entry)
      end
      child.stop()
    end
  end
end)

t.test('the text never runs as commands', function()
  for _, entry in ipairs({ 'A', 'ci(', 'viwc', 'c/fi<CR>', '/five<CR>ggcgn' }) do
    local result, child = lines_after(':q! ddx', entry, 'j05l.')
    t.eq(plain(':q! ddx', entry, 'j05l.'), result.lines, entry)
    child.stop()
  end
end)

t.test('registers, clipboard, options and autocommands see nothing of it', function()
  local setup = [[
    vim.g.clipboard = { name = 'test', copy = { ['+'] = function(l) vim.g.copied = l end, ['*'] = function() end },
      paste = { ['+'] = function() return { { 'c' }, 'v' } end, ['*'] = function() return { { 'c' }, 'v' } end } }
    for i = 1, 9 do vim.fn.setreg(tostring(i), 'reg' .. i) end
    vim.fn.setreg('x', 'ex') vim.fn.setreg('/', 'slash') ]]
  local see = [[
    local seen = {}
    for name in ('0123456789-x"./'):gmatch('.') do seen[#seen + 1] = name .. vim.fn.getreg(name) end
    return { seen, vim.o.eventignore, vim.o.clipboard, vim.g.events or '', #vim.fn.getbufinfo({ buflisted = 1 }), vim.g.copied or '' } ]]
  for _, entry in ipairs({ 'cc', 'ciw', '"xciw', '"Xciw', '"0cc' }) do
    local child = neovim(nil)
    child.lua(setup)
    child.type(entry .. 'AB<Esc>')
    local want = child.lua(see)
    child.stop()
    local result
    result, child = lines_after('AB', entry, '', [[vim.api.nvim_create_autocmd(
      { 'TextYankPost', 'BufNew', 'WinEnter', 'BufEnter', 'ModeChanged', 'OptionSet', 'TextChanged' },
      { callback = function(e) vim.g.events = (vim.g.events or '') .. e.event .. e.buf .. e.match .. ' ' end })
      vim.cmd.stopinsert()]], setup)
    local got = result.lua(see)
    t.eq('ModeChanged1i:n TextChanged1 ', got[4], entry) -- the insert's own, in the user's buffer
    got[4] = want[4]
    t.eq(want, got, entry)
    child.stop()
  end
  local result, child = lines_after('AB', 'ciw', '', nil, setup .. "vim.o.clipboard = 'unnamedplus'")
  t.eq({ 'two' }, result.lua('return vim.g.copied'))
  t.eq('unnamedplus', result.lua('return vim.o.clipboard'))
  child.stop()
end)

t.test('what comes after the insert is what `.` repeats', function()
  for _, stop in ipairs({
    "vim.api.nvim_feedkeys(vim.keycode('<Esc>x'), 'nt', false)",
    "vim.api.nvim_feedkeys(vim.keycode('<Esc>A;<Esc>'), 'nt', false)",
    "vim.api.nvim_feedkeys(vim.keycode('<Esc>'), 'nt', false) vim.schedule(function() vim.cmd('normal! A;') end)",
    "vim.cmd.stopinsert() vim.schedule(function() vim.cmd('normal! x') end)",
    "vim.api.nvim_create_autocmd('InsertLeave', { once = true, callback = function() vim.cmd('normal! A;') end }) vim.cmd.stopinsert()",
    -- Changes that come between the end and its CmdAtom, and have none of their own.
    "vim.api.nvim_create_autocmd('InsertLeave', { once = true, callback = function() vim.schedule(function() vim.cmd('normal! x') end) end }) vim.cmd.stopinsert()",
    "vim.api.nvim_create_autocmd('ModeChanged', { once = true, callback = function() vim.schedule(function() vim.cmd('normal! x') end) end }) vim.cmd.stopinsert()",
    "vim.api.nvim_create_autocmd('SafeState', { once = true, callback = function() vim.schedule(function() vim.cmd('normal! x') end) end }) vim.cmd.stopinsert()",
    "vim.api.nvim_feedkeys(vim.keycode('<Esc>j'), 'nt', false)", -- no change: `.` is the insert
  }) do
    local result, child = lines_after('AB', 'i', '3G05l.', stop)
    t.eq(plain('AB', 'i', '3G05l.', stop)[3], result.lines[3], stop)
    child.stop()
  end
end)

-- It has no CmdAtom, so the text must not go to the next command's.
t.test('an insert a plug-in began by itself does not give its text to the next one', function()
  for _, entry in ipairs({ 'O', 'A', 'ciw' }) do
    local result, child = lines_after('AB', '', entry .. '<Esc>3G05l.',
      'vim.cmd.startinsert() vim.schedule(function() vim.cmd.stopinsert() end)')
    t.eq(0, vim.iter(result.lines):skip(1):filter(function(line) return line:find('AB') end):fold(0, function(n) return n + 1 end), entry)
    child.stop()
  end
end)

t.test('a text yanked to the clipboard is not copied there again', function()
  for _, entry in ipairs({ '"+ywA', '"*yyo', '"+yw"_ciw' }) do
    local result, child = lines_after('AB', entry, '', nil, [[
      vim.g.copies = 0
      local function copy() vim.g.copies = vim.g.copies + 1 end
      local function paste() return { { 'c' }, 'v' } end
      vim.g.clipboard = { name = 'test', copy = { ['+'] = copy, ['*'] = copy }, paste = { ['+'] = paste, ['*'] = paste } } ]])
    t.eq(1, result.lua('return vim.g.copies'), entry)
    t.eq('AB', result.lua("return vim.fn.getreg('.')"), entry)
    child.stop()
  end
end)

t.test('`;` looks for what it did', function()
  local result, child = lines_after('AB', 'cfx', '', "vim.api.nvim_feedkeys(vim.keycode('<Esc>fe'), 'nt', false)")
  t.eq('AB', result.lua("return vim.fn.getreg('.')"))
  t.eq('e', result.lua('return vim.fn.getcharsearch().char'))
  child.stop()
end)

t.test("a user's global 'nomodifiable' is no error", function()
  local result, child = lines_after('AB', 'A', '', nil, 'vim.go.modifiable = false')
  t.eq('AB', result.lua("return vim.fn.getreg('.')"))
  child.stop()
end)

-- `.` without the text, as before: what these do cannot be done twice, or not on other text.
t.test('an entry that is not known is not run again', function()
  for entry, count in pairs({ ['c:let g:ran = get(g:, "ran", 0) + 1 | normal! w<CR>'] = 1, ['v/fi<CR>c'] = 0,
    ['viwy2vc'] = 0, ['10000A'] = 0, ['viw:<C-u>let g:ran = 1 | normal! gv<CR>c'] = 1 }) do
    local result, child = lines_after('AB', entry, '')
    t.eq(count, result.lua('return vim.g.ran or 0'), entry)
    t.eq('', result.lua("return vim.fn.getreg('.')"), entry)
    child.stop()
  end
end)

t.test('an insert begun meanwhile keeps its own repeat', function()
  local result, child = lines_after('AB', 'i', 'CD<Esc>3G05l.', "vim.api.nvim_feedkeys(vim.keycode('<Esc>A'), 'nt', false)")
  t.eq(LINE .. 'CD', result.lines[3])
  child.stop()
end)

-- With a CmdAtom autocommand, Neovim 0.13.0 reads the buffer a command began in after the command wiped it, and can crash
-- (dot_repeat.lua, `change_pending`). The memory is freed only just then, so a test cannot count on a crash: it looks whether
-- somebody listens as a buffer goes.
t.test('nobody listens for commands while one of them wipes a buffer', function()
  local LISTENERS = "#vim.api.nvim_get_autocmds({ event = 'CmdAtom' })"
  for _, case in ipairs({
    { 'q:', ':q<CR>' }, -- the command-line window
    { 'ciw', '<Esc>', 'q:', ':q<CR>' },
    { '/five<CR>ggcgn', '<Esc>', 'q:', ':q<CR>' },
    { 'c<Esc>', 'q:', ':q<CR>' },
    { '2c<Esc>', ':bwipeout!<CR>' },
    { 'cc<Esc>', ':bwipeout!<CR>' },
    { 'c:bwipeout!<CR>' },
    { '<Cmd>startinsert<CR>', '<Cmd>stopinsert<CR>', ':bwipeout!<CR>' }, -- an insert without a CmdAtom
    { '<Cmd>startinsert<CR>', '<Cmd>stopinsert<CR>', 'q:', ':q<CR>' },
    { 'i', '<F5>' }, -- the insert's end and the next command at once
    { 'ciw', '<Esc>q::q<CR>' },
    { 'ciw', '<Esc>:new<CR>:bwipeout!<CR>' },
    { ':new | setlocal bufhidden=wipe<CR>', '<F6>' }, -- a `c` that is no change
  }) do
    local child = neovim('AB')
    child.lua(([[
      vim.g.listeners = {}
      vim.keymap.set('i', '<F5>', '<Esc>:bwipeout!<CR>')
      vim.keymap.set('n', '<F6>', '<C-w>c')
      local group = vim.api.nvim_create_augroup('test', {})
      local function look_last() -- behind the module's own handlers of BufWipeout, made before the `:` line at the latest
        vim.api.nvim_clear_autocmds({ group = group })
        vim.api.nvim_create_autocmd('BufWipeout', { group = group, callback = function()
          vim.g.wiped = true
          vim.g.listeners = vim.list_extend(vim.g.listeners, { %s })
        end })
      end
      look_last()
      vim.api.nvim_create_autocmd('CmdlineEnter', { callback = look_last })
    ]]):format(LISTENERS))
    for _, keys in ipairs(case) do
      child.type(keys)
    end
    local name = table.concat(case)
    t.eq(true, child.lua('return vim.g.wiped'), name)
    for _, count in ipairs(child.lua('return vim.g.listeners')) do
      t.eq(0, count, name)
    end
    t.eq(0, child.lua('return ' .. LISTENERS), name .. ', at rest')
    child.stop()
  end
end)

-- Also not after the change was done again in the hidden buffer, a `c` as well.
t.test('nobody listens at rest', function()
  for _, entry in ipairs({ 'ciw', '/five<CR>ggcgn', 'viwc', 'c<Esc>', 'gUU', ']c', 'fc' }) do
    local _, child = lines_after('AB', entry, '')
    t.eq({}, child.lua("return vim.api.nvim_get_autocmds({ event = 'CmdAtom' })"), entry)
    child.stop()
  end
end)

-- Neovim takes 'langmap' into account behind vim.on_key: whoever looks at the keys sees another letter than `c`.
t.test("a `c` that 'langmap' makes of another letter is known", function()
  for _, entry in ipairs({ '/five<CR>ggсgn', '/five<CR>gg"xсgn', 'сiw' }) do
    local result, child = lines_after('AB', entry, '3G05l.', nil, "vim.o.langmap = 'сc'")
    t.eq('AB', result.lua("return vim.fn.getreg('.')"), entry)
    t.eq(plain('AB', entry:gsub('с', 'c'), '3G05l.')[3], result.lines[3], entry)
    child.stop()
  end
end)

-- `:autocmd! CmdAtom` in a user's config, or a plug-in's, takes the listener away.
t.test('a listener somebody removed is no error', function()
  local child = neovim('AB')
  child.type('c')
  child.lua("vim.cmd('autocmd! CmdAtom')")
  child.type('<Esc>jciw')
  child.type('<Esc>')
  t.eq('AB', child.lua("return vim.fn.getreg('.')"))
  child.stop()
end)
