-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

--[[
The table of routes: every command Eclipse carries out (util/HostCommand's table, as
HostCommand.rulesForNeovim() hands it to LuaScripts.HOST_COMMANDS), run through every way a command
reaches Neovim, with what must become of it on each.

Why a table
-----------
A command reaches Neovim by many routes: typed after `:`, from a mapping, a macro, `@:`, `:normal`,
a `<Cmd>` mapping, `:execute`, a plug-in's Lua. The plug-in catches the first five in one place,
CmdlineLeave (host_commands.lua), every `:` line passes there; the last three never reach the
`:` line, and Neovim runs them itself, with safety nets for what closes an editor (QuitPre,
BufDelete, BufWipeout). A change to the command line is safe when every cell here still says the
same, and a review can check the table rather than hunt for the route nobody thought of. A command
added to HostCommand without a row fails ("every command Eclipse carries out has a row").

The outcomes
------------
  eclipse  Eclipse gets the command (eclipse_command), and Neovim runs nothing of it: the tabs,
           windows, current buffer and its name are as before. For :wq, :x and :exit Neovim
           writes first, through Eclipse's write hook, and Eclipse gets the quit (`eclipse_gets`,
           `writes_first`).
  net      Neovim runs it itself, and a safety net tells Eclipse (eclipse_buffer_closed for the
           document's buffer), which closes the editor its own way, asking about changes.
  refused  Neovim runs it, and the plug-in undoes it with an error (`:file` of a document: the
           buffer gets its name back, since Eclipse names it after its file).
  neovim   Neovim runs it itself, and Eclipse is told nothing as a command (it follows what
           Neovim did, as for any change: the buffer entered, the tab shown). Each such row says
           what Neovim's run changes (`ran`), so a cell where nothing ran fails.
Besides, an 'eclipse' cell asks Eclipse for no write and gives no error; other cells give only
the Neovim errors their row allows (E162 ...), so a plug-in's Lua error or a broken route fails.

Each cell is one test, so a report names the command and the route ('quit through a <Cmd>
mapping'), and each starts from the same state:
  tab 1: an empty window; tab 2 (current): the document a.txt, in two windows (split); tab 3: an
  empty window. Hidden, a changed buffer with no name.
The current window shows the document, so a command acts on it; the split keeps a `:q` from closing
the last window of a tab; and the changed buffer makes `:qa`, `:wqa` and `:xa` that Neovim runs
itself fail (E162, E141) instead of ending the Neovim that runs the test (so those rows show a
refused quit; host_commands_spec shows the net for one that ends Neovim). The document is
unchanged, so `:bd` and `:q` run without `!`; only the `:wa` row changes it, so that a write
shows. `'shell'` is a Neovim that ends at once, so `:terminal` runs no shell of the developer's
(its startup files) on any system.

What a row cannot show (left to the tests named): counts and ranges (`:3tabn`, `:%bd`;
host_commands_spec), a `:` line with more than the command (the gate; host_commands_spec "the table
of gate cases"), Eclipse's side (NotificationBridgeTest, the UI tests).
]]

local t = ...

--- For the rows of a quit Neovim refuses: it gave its error, and every window is still there.
local function refused_quit(_, before, _, errors)
  return errors ~= '' and vim.fn.tabpagenr('$') == before.tabs and vim.fn.winnr('$') == before.windows
end

--- Whether the current window is in tab `n`, for the tab rows' `ran`.
local function in_tab(n)
  return function()
    return vim.fn.tabpagenr() == n
  end
end

-- One row per command of HostCommand's table, by Neovim's full name:
--   line     the line that runs it (any spelling Neovim reads as that name);
--   beyond   the outcome of the routes that never reach the `:` line (<Cmd>, :execute, Lua);
--            every `:` line route must give 'eclipse';
--   ran      for 'neovim': what Neovim's run did, function(doc, before, writes, errors) -> boolean;
--   errors   for 'neovim' and 'net': the errors Neovim may give along the way (patterns; a
--            cell with none gives no error at all);
--   quits    for 'net': Neovim closes the window, and the notice comes once;
--   because  for 'refused': the plug-in's error;
--   modified true to start with the document changed;
--   skip     instead of all these, why no route can run the command.
-- The tabs are 3, the current one 2 (see the top of this file).
local ROWS = {
  bdelete = { line = 'bd', beyond = 'net' }, -- BufDelete
  bunload = { line = 'bun', beyond = 'neovim', ran = function(doc)
    return not vim.api.nvim_buf_is_loaded(doc) -- BufReadCmd gives it Eclipse's text when read
  end },
  bwipeout = { line = 'bw', beyond = 'net' }, -- BufWipeout
  close = { line = 'close', beyond = 'neovim', ran = function(_, before)
    return vim.fn.tabpagenr() == 2 and vim.fn.winnr('$') == before.windows - 1 -- a window, no editor (no QuitPre)
  end },
  edit = { line = 'e other.txt', beyond = 'neovim', ran = function()
    return vim.fs.basename(vim.api.nvim_buf_get_name(0)) == 'other.txt'
  end },
  enew = { line = 'enew', beyond = 'neovim', ran = function(doc)
    return vim.api.nvim_get_current_buf() ~= doc and vim.api.nvim_buf_get_name(0) == ''
  end },
  -- :wq, :x and :exit: Neovim writes (through Eclipse's write hook; :x only a changed buffer, and
  -- the document here is unchanged), then Eclipse gets the quit (host_commands.lua write_quit).
  exit = { line = 'exit', beyond = 'net', quits = true, eclipse_gets = { 'quit' } }, -- QuitPre
  file = { line = 'file renamed.txt', beyond = 'refused', because = 'Eclipse names this buffer after its file' },
  -- Neovim refuses the quit (the changed buffer, or the one with no name): no net, since the
  -- editor stays (the net tells Eclipse only once the window closed or Neovim ends).
  -- Past the gate Neovim's own :restart runs: it quits this Neovim (QuitPre tells Eclipse, as for
  -- :qa) and starts another that nothing follows. Not run here: it would end the test's Neovim.
  restart = { skip = 'past the gate it quits the Neovim the test runs in' },
  qall = { line = 'qa', beyond = 'neovim', errors = { 'E162', 'E37' }, ran = refused_quit },
  quit = { line = 'q', beyond = 'net', quits = true },
  quitall = { line = 'quitall', beyond = 'neovim', errors = { 'E162', 'E37' }, ran = refused_quit },
  tabNext = { line = 'tabN', beyond = 'neovim', ran = in_tab(1) },
  tabclose = { line = 'tabc', beyond = 'neovim', ran = function()
    return vim.fn.tabpagenr('$') == 2
  end },
  tabfirst = { line = 'tabfir', beyond = 'neovim', ran = in_tab(1) },
  tablast = { line = 'tabl', beyond = 'neovim', ran = in_tab(3) },
  tabnext = { line = 'tabn', beyond = 'neovim', ran = in_tab(3) },
  tabprevious = { line = 'tabp', beyond = 'neovim', ran = in_tab(1) },
  tabrewind = { line = 'tabr', beyond = 'neovim', ran = in_tab(1) },
  terminal = { line = 'terminal true', beyond = 'neovim', ran = function()
    return vim.bo.buftype == 'terminal'
  end },
  -- Neovim's :wa writes the document through its write hook (eclipse_write), then fails at the
  -- buffer with no name.
  wall = { line = 'wa', beyond = 'neovim', modified = true, errors = { 'E141' }, ran = function(doc, _, writes)
    return vim.deep_equal({ doc }, writes)
  end },
  window = { skip = 'no command of Neovim\'s: :Eclipse window is what WINDOW_COMMANDS turns'
    .. ' :split and its like into (windows_spec)' },
  wq = { line = 'wq', beyond = 'net', quits = true, eclipse_gets = { 'quit' }, writes_first = true },
  wqall = { line = 'wqa', beyond = 'neovim', errors = { 'E141' }, ran = refused_quit },
  xall = { line = 'xa', beyond = 'neovim', errors = { 'E141' }, ran = refused_quit },
  xit = { line = 'x', beyond = 'net', quits = true, eclipse_gets = { 'quit' } },
}

-- The routes, in the order of the report. `line` is true for the ones that pass the `:` line
-- (CmdlineLeave), whose outcome is always 'eclipse'.
local ROUTES = {
  { name = 'typed', line = true, run = function(l)
    t.type(':' .. l .. '<CR>')
  end },
  { name = 'an abbreviation', line = true, run = function(l)
    -- Expanded by the Enter that ends the line, after CmdlineLeavePre: `cnoreabbrev Q q`, `:Q`.
    vim.cmd('cnoreabbrev Zz ' .. l)
    t.type(':Zz<CR>')
  end },
  { name = 'a mapping', line = true, run = function(l)
    vim.cmd('nnoremap <F20> :' .. l .. '<CR>')
    t.type('<F20>')
  end },
  { name = 'a macro', line = true, run = function(l)
    vim.fn.setreg('a', ':' .. l .. '\r')
    t.type('@a')
  end },
  { name = '@:', line = true, prepare = function(l)
    t.type(':' .. l .. '<CR>') -- the line @: repeats; its own outcome is the typed route's
  end, run = function()
    t.type('@:')
  end },
  { name = ':normal', line = true, run = function(l)
    vim.cmd('execute "normal :' .. l .. '\\r"')
  end },
  { name = 'a <Cmd> mapping', run = function(l)
    vim.cmd('nnoremap <F21> <Cmd>' .. l .. '<CR>')
    t.type('<F21>')
  end },
  { name = ':execute', run = function(l)
    t.type(':execute "' .. l .. '"<CR>')
  end },
  { name = 'Lua', run = function(l)
    vim.cmd(l)
  end },
}

--- What a command Neovim ran would change: compared before and after a cell whose outcome is
--- 'eclipse', to show that Neovim ran nothing of it.
local function layout(doc)
  return {
    tab = vim.fn.tabpagenr(),
    tabs = vim.fn.tabpagenr('$'),
    windows = vim.fn.winnr('$'),
    buffer = vim.api.nvim_get_current_buf(),
    loaded = vim.api.nvim_buf_is_loaded(doc),
    name = vim.api.nvim_buf_get_name(doc),
    buffers = #vim.api.nvim_list_bufs(),
  }
end

--- The state each cell starts from (see the top of this file). Returns the document's buffer and
--- the list of the writes Neovim asks Eclipse for (eclipse_write), by buffer.
local function start(row)
  t.setup()
  t.run('HOST_COMMANDS', t.host_rules)
  local writes = {}
  t.answer('eclipse_write', function(buf)
    writes[#writes + 1] = buf
    return { '', 'written' }
  end)
  -- A Neovim that ends at once, as 'shell': :terminal then starts no shell of the developer's.
  -- (A name with a space is quoted, as :help 'shell' asks.)
  vim.o.shell = vim.v.progpath:find(' ') and ('"' .. vim.v.progpath .. '"') or vim.v.progpath
  vim.o.shellcmdflag = '--clean --headless -c qa!'
  vim.o.shellxquote, vim.o.shellquote = '', ''
  local changed = vim.api.nvim_create_buf(false, false)
  vim.api.nvim_buf_set_lines(changed, 0, -1, false, { 'keeps :qa from ending this Neovim' })
  vim.cmd('noautocmd tabnew')
  local doc = t.document('a.txt', { 'one' })
  vim.bo[doc].modified = row.modified == true -- unchanged: as SET_MODIFIED leaves a saved document
  vim.cmd('noautocmd split | noautocmd tabnew | noautocmd tabnext 2')
  t.eq(doc, vim.api.nvim_get_current_buf(), 'the current window shows the document')
  return doc, writes
end

local function names(commands)
  return vim.tbl_map(function(c)
    return c[1]
  end, commands)
end

local OUTCOMES = { net = true, neovim = true, refused = true }

--- Fails unless `errors` (what a cell raised and left in v:errmsg) is empty, or holds only Neovim's
--- errors the row allows: an 'eclipse' cell allows none. Each error is cut at its E-number and must
--- be one allowed; text with no E-number (a plug-in's "Lua callback: ...") fails.
local function expect_errors(errors, allowed)
  if errors == '' then
    return
  end
  local rest = errors
  for _, pattern in ipairs(allowed or {}) do
    rest = rest:gsub('[^%s]*' .. pattern .. ':[^\n]*', '')
  end
  t.eq('', vim.trim(rest), 'only the errors the row allows (' .. table.concat(allowed or {}, ', ') .. ') in: ' .. errors)
end

t.test('every command Eclipse carries out has a row, and every row names one', function()
  local rules = {}
  for word in t.host_rules:gmatch('%S+') do
    local name = word:match('^(%a+)=') -- not the @ words (@count, @window_waits)
    if name then
      rules[#rules + 1] = name
    end
  end
  table.sort(rules)
  local rows = vim.tbl_keys(ROWS)
  table.sort(rows)
  t.eq(rules, rows, 'HostCommand.rulesForNeovim() and ROWS')
  for name, row in pairs(ROWS) do
    if not row.skip then
      t.ok(type(row.line) == 'string', name .. ': a line, or a skip')
      t.eq(name, vim.api.nvim_parse_cmd(row.line, {}).cmd, row.line .. ' is the command ' .. name)
      t.ok(OUTCOMES[row.beyond], name .. ': beyond is net, neovim or refused, not ' .. tostring(row.beyond))
      t.ok((row.beyond == 'neovim') == (type(row.ran) == 'function'), name .. ': ran, for neovim only')
      t.ok((row.beyond == 'refused') == (type(row.because) == 'string'), name .. ': because, for refused only')
      t.ok(row.errors == nil or (row.beyond ~= 'refused' and type(row.errors) == 'table'), name .. ': errors, a list')
      for key in pairs(row) do
        t.ok(({ line = 1, beyond = 1, ran = 1, quits = 1, errors = 1, because = 1, modified = 1,
          eclipse_gets = 1, writes_first = 1 })[key], name .. ': no field ' .. key)
      end
    end
  end
end)

local commands = vim.tbl_keys(ROWS)
table.sort(commands)
for _, name in ipairs(commands) do
  local row = ROWS[name]
  for _, route in ipairs(ROUTES) do
    t.test(name .. ' through ' .. route.name, function()
      if row.skip then
        t.skip(row.skip)
      end
      local doc, writes = start(row)
      if route.prepare then
        route.prepare(row.line)
      end
      local before = layout(doc)
      t.forget()
      for i = #writes, 1, -1 do
        writes[i] = nil
      end
      vim.v.errmsg = ''
      -- Neovim's own error (E162 ...) is part of the outcome, not a failure. A route Neovim runs
      -- itself raises it (feedkeys of a <Cmd> mapping, vim.cmd), the others leave it in v:errmsg.
      -- Anything else raised is the route's own bug.
      local _, raised = pcall(route.run, row.line)
      t.ok(raised == nil or tostring(raised):find('E%d+:') ~= nil, 'the route ran: ' .. tostring(raised))
      -- vim.cmd's error names where it was raised ('[string "vim/_core/editor"]:353: nvim_exec2(),
      -- line 1: Vim(qall):E37: ...'): the error itself is what follows Vim(name):.
      raised = raised and (tostring(raised):match('Vim%(%a+%):(E%d+:.*)') or tostring(raised))
      local errors = vim.trim((raised or '') .. '\n' .. vim.v.errmsg) -- a line each, for expect_errors
      local want = route.line and 'eclipse' or row.beyond
      local closed = vim.tbl_filter(function(c)
        return c[1] == doc
      end, t.sent('eclipse_buffer_closed'))
      if want ~= 'refused' then
        expect_errors(errors, row.errors)
      end
      if want == 'eclipse' then
        t.eq(row.eclipse_gets or { name }, names(t.commands()), 'Eclipse gets the command')
        t.eq(before, layout(doc), 'Neovim ran nothing of it')
        t.eq(row.writes_first and { doc } or {}, writes, row.writes_first and 'Neovim wrote it through Eclipse' or 'Neovim wrote nothing')
        t.eq({}, closed, 'no safety net was needed')
        return
      end
      t.eq({}, names(t.commands()), 'Eclipse gets no command: Neovim runs it')
      if want == 'net' then
        -- At least once: :bwipeout fires BufDelete and then BufWipeout, each a net; Eclipse
        -- closes the editor at the first and ignores the second (no editor shows it then).
        t.ok(#closed >= 1, 'the safety net tells Eclipse')
        if row.quits then
          t.eq(before.windows - 1, vim.fn.winnr('$'), 'the window closed')
          t.eq(1, #closed, 'told once')
        end
        return
      end
      t.eq({}, closed, 'no safety net')
      if want == 'neovim' then
        t.ok(row.ran(doc, before, writes, errors), 'Neovim ran it')
      else -- refused: the hook undoes it on Neovim's next loop (document_buffer.lua, after_rename)
        t.wait_for('the refusal', function()
          return (errors .. vim.v.errmsg):find(row.because, 1, true) ~= nil
        end)
        t.eq(before.name, vim.api.nvim_buf_get_name(doc), 'the document has its name back')
      end
    end)
  end
end
