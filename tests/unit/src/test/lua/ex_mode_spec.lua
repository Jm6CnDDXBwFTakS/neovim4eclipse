-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.EX_MODE: Neovim 0.13's Ex mode (`1q:`, `:exmode`), whose lines pass the `:` line's
-- gate (LuaScripts.HOST_COMMANDS) as they run. The rules are in core/lua/ex_mode/init.lua; the
-- fingerprint that keeps Ex mode off on a Neovim the plug-in does not know, in ex_mode/neovim.lua.
-- See harness.lua for how these tests run. What only Eclipse can show (an editor switched, the
-- window guard after Eclipse moved Neovim) is in the UI tests (ExModeTest).

local t = ...

local function start()
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  return t.run('EX_MODE')
end

-- Opens Ex mode as `1q:` and `:exmode` do in a Neovim with a UI: they call Ex mode's open (the
-- plug-in's wrapper of it). Here, in a headless Neovim with no UI, both keys run Neovim's
-- non-interactive Ex mode instead (`nvim -es`), so the tests call open themselves. Ex mode feeds
-- the `i` that starts Insert mode; the keys typed next follow it.
local function exmode(keys)
  require('vim._core.exmode').open()
  t.type(keys or '')
end

-- Opens Ex mode, types `keys`, and returns check()'s result while Ex mode is still on: t.type
-- alone ends it when its keys run out, as Esc would (harness.lua, t.during).
local function exmode_during(keys, check)
  require('vim._core.exmode').open()
  return t.during(keys, check)
end

local function ex_open()
  return vim.fn.win_gettype() == 'command' and vim.api.nvim_buf_get_name(0):find('Ex mode', 1, true) ~= nil
end

--- The Ex window's transcript, its lines.
local function transcript()
  for _, win in ipairs(vim.api.nvim_list_wins()) do
    if vim.fn.win_gettype(win) == 'command' then
      return vim.api.nvim_buf_get_lines(vim.api.nvim_win_get_buf(win), 0, -1, false)
    end
  end
  return {}
end

t.test('this Neovim\'s Ex mode is one the plug-in was checked against', function()
  -- Fails on a new Neovim whose Ex mode is built differently: check ex_mode/neovim.lua's five
  -- routes against it (docs/UPGRADING.md, "Neovim release"), then add the printed fingerprint.
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  local on = t.run('EX_MODE')
  local N = package.loaded['neovim4eclipse.ex_mode.neovim']
  t.eq(true, on, 'Ex mode is on; this Neovim\'s fingerprint is ' .. tostring(N.fingerprint()))
end)

t.test('a fingerprint ignores comments, and changes when Ex mode runs a line another way', function()
  local file = vim.env.VIMRUNTIME .. '/lua/vim/_core/exmode.lua'
  if vim.fn.filereadable(file) == 0 then
    t.skip('no exmode.lua in ' .. vim.env.VIMRUNTIME)
  end
  start()
  local N = package.loaded['neovim4eclipse.ex_mode.neovim']
  local source = (table.concat(vim.fn.readfile(file, 'b'), '\n'):gsub('\r', ''))
  -- The fingerprint of Ex mode made from `text`: the script again, whose adapter reads anew
  -- the module it finds (the first one keeps Neovim's own open, once it wrapped it).
  local function fingerprint_of(text, chunk)
    package.loaded['vim._core.exmode'] = assert(loadstring(text, chunk or '@vim/_core/exmode'))()
    t.run('EX_MODE')
    return package.loaded['neovim4eclipse.ex_mode.neovim'].fingerprint()
  end
  local known = N.fingerprint()
  t.eq(known, fingerprint_of(source), 'the file as it is')
  -- Neovim for Windows names every chunk of its own `?`: there exmode.lua's chunk has the name of
  -- the function it takes from vim.fn (N_, Neovim's gettext), and the walk must not change.
  local shared = debug.getinfo(vim.fn.gettext, 'S').source
  t.ok(shared ~= '@vim/_core/exmode', shared)
  t.eq(known, fingerprint_of(source, shared), 'every chunk under one name, as on Windows')
  t.eq(known, fingerprint_of('-- a comment\n\n' .. (source:gsub('\n', '\n-- note\n', 3))), 'comments added')
  local captured, n = source:gsub('api%.nvim_exec2%(line', 'exec2(line', 1)
  t.eq(1, n)
  t.ok(known ~= fingerprint_of('local exec2 = vim.api.nvim_exec2\n' .. captured), 'nvim_exec2 captured once')
  local other, m = source:gsub('output = true', 'output = false', 1)
  t.eq(1, m)
  t.ok(known ~= fingerprint_of(other), 'an option changed')
end)

t.test('on a Neovim whose Ex mode the plug-in does not know, 1q: says Ex mode is off and opens nothing', function()
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  local ex = require('vim._core.exmode')
  local neovim_open = ex.open
  ex.open = function(...) -- other code than Neovim's: another fingerprint
    return neovim_open(...)
  end
  local off = t.run('EX_MODE') -- why Ex mode is off, for the session's log
  t.ok(type(off) == 'string' and off:find('not the Ex mode of Neovim', 1, true) ~= nil, vim.inspect(off))
  vim.v.errmsg = ''
  exmode()
  t.eq(false, ex_open(), 'no Ex window')
  t.ok(vim.v.errmsg:find('Ex mode is off', 1, true) ~= nil, vim.v.errmsg)
end)

t.test('an Eclipse command in Ex mode goes to Eclipse, a line of Neovim\'s runs in Neovim', function()
  start()
  local doc = t.document('a.txt', { 'one', 'two', 'three' })
  local open = exmode_during('2d<CR>wa<CR>', ex_open)
  t.eq({ 'one', 'three' }, vim.api.nvim_buf_get_lines(doc, 0, -1, false), '2d ran in the document')
  t.eq({ { 'wall', false, {} } }, t.commands(), ':wa through Eclipse, 2d not')
  -- Eclipse carries out :wa later, with no answer to wait for: which editor will be in front is
  -- not known then, so Ex mode does not open again (rule 4). The window it ran in is left in
  -- Normal mode, not Insert.
  t.eq({ false, 'n' }, { open, vim.api.nvim_get_mode().mode }, 'Ex mode closed, Normal mode')
end)

t.test('a line that would end the block probe\'s skipped if reaches it as a comment', function()
  -- Ex mode asks Neovim whether a line starts a block by running it inside a skipped `if`;
  -- `endif|qa!` would close that `if` and run for real. It is refused instead, as on the : line.
  start()
  t.document('a.txt', { 'one' })
  for _, line in ipairs({ 'endif|qa!', 'else|e other.txt', 'elseif 1|tabn 2' }) do
    local seen = exmode_during(line .. '<CR>', function()
      return { ex_open(), vim.fn.fnamemodify(vim.api.nvim_buf_get_name(vim.fn.winbufnr(vim.fn.winnr('#'))), ':t') }
    end)
    t.eq({ true, 'a.txt' }, seen, line .. ': nothing ran, Ex mode stays')
    t.eq({}, t.commands(), line .. ': nothing to Eclipse')
    pcall(require('vim._core.cmdwin')._cleanup)
  end
end)

t.test('a block is checked with its continued lines joined', function()
  start()
  t.document('a.txt', { 'one' })
  local seen = exmode_during('if 1<CR>sil<CR>\\ent! tabn 2<CR>endif<CR>', function()
    return { ex_open(), transcript() }
  end)
  t.eq({}, t.commands(), 'silent! tabn 2 neither to Eclipse nor run')
  t.eq(true, seen[1])
  t.ok(table.concat(seen[2], '\n'):find('must be alone on its line', 1, true) ~= nil, vim.inspect(seen[2]))
end)

t.test('Insert mode ends when Ex mode\'s window closes from inside a command', function()
  start()
  t.document('a.txt', { 'one' })
  local seen = exmode_during('exe "only"<CR>', function()
    return { ex_open(), vim.api.nvim_get_mode().mode }
  end)
  t.eq({ false, 'n' }, seen)
end)

t.test('Ex mode opens again after an Eclipse command, and a line typed ahead runs in it', function()
  start()
  local doc = t.document('a.txt', { 'one', 'two', 'three' })
  local win = vim.api.nvim_get_current_win()
  local seen = exmode_during('tabn 3<CR>2d<CR>', function()
    return { ex_open(), vim.fn.win_getid(vim.fn.winnr('#')) }
  end)
  t.eq({ { 'tabnext', false, { '3' } } }, t.commands())
  t.eq({ true, win }, seen, 'open again, over the document\'s window')
  t.eq({ 'one', 'three' }, vim.api.nvim_buf_get_lines(doc, 0, -1, false), '2d ran as an Ex line')
end)

t.test('a command Ex mode ends at goes to Eclipse, and Ex mode stays closed', function()
  start()
  t.document('a.txt', { 'one' })
  local open = exmode_during('q<CR>', ex_open)
  t.eq({ { 'quit', false, {} } }, t.commands())
  t.eq(false, open)
  exmode('qa!<CR>') -- qall is no command Ex mode ends at: Eclipse's, Neovim stays
  t.eq({ 'qall', true, {} }, t.commands()[2])
end)

t.test('an Eclipse command is still caught after Ex mode ran long enough for LuaJIT to compile it', function()
  -- LuaJIT rewrites a function's instructions once it has run it often (`FUNCF` becomes `JFUNCF`
  -- or, when its trace cannot be compiled, `IFUNCF`; loops alike): a check that knew Ex mode by
  -- its code lost it after enough lines, and Neovim then ran `qa!` and ended.
  start()
  t.document('a.txt', { 'one' })
  for _ = 1, 10 do -- Ex mode opened anew each round: its window closes when the keys run out
    exmode(('let g:n = get(g:, "n", 0) + 1<CR>'):rep(30))
  end
  t.eq(300, vim.g.n, 'every line ran')
  exmode('qa!<CR>')
  t.eq({ { 'qall', true, {} } }, t.commands(), 'qa! went to Eclipse, Neovim stays')
end)

t.test('what a line runs in turn is not checked again: an autocommand\'s :edit stays Neovim\'s', function()
  -- Ex mode's own line goes through the check; a command it starts (here an autocommand calling
  -- vim.cmd and nvim_exec2) runs as without the plug-in. The gate alone would send both :edit
  -- and :tabnext to Eclipse.
  start()
  local doc = t.document('a.txt', { 'one' })
  vim.api.nvim_create_autocmd('User', {
    pattern = 'Probe',
    callback = function()
      local ok, err = pcall(vim.cmd, 'edit')
      vim.g.edit = ok or tostring(err)
      vim.g.tab = vim.api.nvim_exec2('tabnext', { output = true }).output
    end,
  })
  local seen = exmode_during('doautocmd User Probe<CR>', ex_open)
  t.eq({}, t.commands(), 'nothing to Eclipse')
  -- :edit ran in Neovim, which refuses it on a changed buffer (E37); through Eclipse it would
  -- have been an :Eclipse command, with no such error.
  t.ok(tostring(vim.g.edit):find('Vim(edit):E37', 1, true) ~= nil, tostring(vim.g.edit))
  t.eq('', vim.g.tab, ':tabnext ran in Neovim')
  t.eq(true, seen, 'Ex mode stays')
  t.ok(vim.api.nvim_buf_is_valid(doc))
end)

t.test('a line with an Eclipse command among others, or a block with one, is refused whole', function()
  start()
  local doc = t.document('a.txt', { 'one', 'two' })
  local seen = exmode_during('echo 1 | q<CR>if 1<CR>q<CR>endif<CR>', function()
    return { ex_open(), transcript() }
  end)
  t.eq({}, t.commands(), 'nothing ran, the q of the block neither')
  t.eq(true, seen[1], 'Ex mode stays')
  local refusals = vim.tbl_filter(function(line)
    return line:find('must be alone on its line', 1, true) ~= nil
  end, seen[2])
  t.eq(2, #refusals, 'each refusal in the transcript: ' .. vim.inspect(seen[2]))
  t.eq({ 'one', 'two' }, vim.api.nvim_buf_get_lines(doc, 0, -1, false))
end)

t.test('Ex mode ends when Neovim\'s window leaves it', function()
  -- Here only that the window closes; that Insert mode ends with it, so that the next keys are
  -- not typed into the file, needs keys that come after, as a person types them: ExModeTest.
  start()
  t.document('a.txt', { 'one' })
  local win = vim.api.nvim_get_current_win()
  local seen = exmode_during('', function()
    local before = ex_open()
    vim.api.nvim_set_current_win(win) -- as a click in another editor, or Neovim following a file, does
    return { before, ex_open(), #vim.tbl_filter(function(w)
      return vim.fn.win_gettype(w) == 'command'
    end, vim.api.nvim_list_wins()) }
  end)
  t.eq({ true, false, 0 }, seen, 'open, then no Ex window left')
end)

t.test('Ex mode stays open when Eclipse shows the window its lines run in, and ends when it shows another', function()
  -- After `b other.txt` typed in Ex mode, Eclipse brings other.txt's editor to the front and shows
  -- its window: the one Ex mode's lines run in, which jumped there (rule 5).
  t.setup()
  t.run('WINDOWS', tostring(vim.api.nvim_get_current_buf()))
  t.run('HOST_COMMANDS', t.host_rules)
  t.run('EX_MODE')
  local doc = t.document('a.txt', { 'one' })
  local win = vim.api.nvim_get_current_win()
  local other = vim.api.nvim_create_buf(true, true)
  local elsewhere = t.run('OPEN_WINDOW', tostring(other), '')
  local seen = exmode_during('b ' .. other .. '<CR>', function()
    local shown = t.run('SHOW_WINDOW', tostring(win), tostring(other), '1')
    local stays = ex_open()
    t.run('SHOW_WINDOW', tostring(elsewhere), tostring(doc), '1')
    return { shown, stays, vim.api.nvim_win_get_buf(win), ex_open(), vim.api.nvim_get_current_win() }
  end)
  t.eq({ win, true, other, false, elsewhere }, seen)
end)

t.test('Ex mode ends when Eclipse shows its editor again without a jump', function()
  -- After Detach and Attach Neovim: the editor does not draw Ex mode's window, so the next line
  -- would be typed into the file.
  t.setup()
  t.run('WINDOWS', tostring(vim.api.nvim_get_current_buf()))
  t.run('HOST_COMMANDS', t.host_rules)
  t.run('EX_MODE')
  local doc = t.document('a.txt', { 'one' })
  local win = vim.api.nvim_get_current_win()
  local seen = exmode_during('', function()
    local before = ex_open()
    t.run('SHOW_WINDOW', tostring(win), tostring(doc), '0')
    return { before, ex_open(), vim.api.nvim_get_current_win() }
  end)
  t.eq({ true, false, win }, seen)
end)

t.test('Ex mode does not open again where no editor is in front', function()
  start()
  exmode('tabn 3<CR>') -- the startup buffer: no document
  t.eq({ { 'tabnext', false, { '3' } } }, t.commands())
  t.eq(false, ex_open())
end)

t.test(':vi ends Ex mode as in Neovim, and q: stays the : line\'s', function()
  start()
  t.document('a.txt', { 'one' })
  exmode('vi<CR>')
  t.eq(false, ex_open())
  t.eq({}, t.commands())
  t.type('q:')
  vim.api.nvim_buf_set_lines(0, -2, -1, false, { 'tabn 2' })
  t.type('<CR>')
  t.eq({ { 'tabnext', false, { '2' } } }, t.commands(), 'q: confirms through the : line and its gate')
end)
