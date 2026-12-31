-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.DOCUMENT_BUFFER_MODULE (setup per buffer: DOCUMENT_BUFFER): a document buffer is
-- written only through Eclipse. 'buftype' acwrite runs its BufWriteCmd, which asks Eclipse (the
-- eclipse_write request) and acts on the answer { error, message, saved_as } (saved_as may be left
-- out); and Neovim deleting the buffer by itself tells Eclipse (eclipse_buffer_closed).
-- Eclipse's side of the request is DocumentWriteTest; one round trip through the real session stays
-- in NeovimBufferIntegrationTest (aTypedWriteAsksEclipseAndShowsTheWrittenMessage).

local t = ...

--- Eclipse's answers, by buffer number: '' saves, any other text is the error. Records each request:
--- { buf, cmdarg } for a save of the editor's file, { buf, cmdarg, kind, file } for a copy or a
--- :saveas, and
--- { buf, cmdarg, kind, file, first, last, bang } for lines.
local function eclipse(failures)
  local asked = {}
  t.answer('eclipse_write', function(buf, cmdarg, kind, file, first, last, bang)
    if kind == '' then
      asked[#asked + 1] = { buf, cmdarg }
    elseif kind == 'copy' or kind == 'saveas' then
      asked[#asked + 1] = { buf, cmdarg, kind, file }
    else
      asked[#asked + 1] = { buf, cmdarg, kind, file, first, last, bang }
    end
    local err = (failures or {})[buf]
    if err then
      return { err, '' }
    end
    return { '', '"' .. vim.fn.fnamemodify(vim.api.nvim_buf_get_name(buf), ':t') .. '" written' }
  end)
  return asked
end

t.test('a write asks Eclipse, passes ++p along, clears modified and shows the answer', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a' })
  t.eq('acwrite', vim.bo[buf].buftype)
  t.type(':w ++p<CR>')
  t.eq({ { buf, ' ++p' } }, asked)
  t.eq(false, vim.bo[buf].modified, 'saved')
  t.ok(vim.fn.execute('messages'):find('"A.txt" written', 1, true), 'Vim\'s written message is shown')
  t.eq(0, vim.fn.filereadable(name), 'Neovim never writes the file itself')
end)

-- For :help on the document's own file, which sets help's 'iskeyword' (windows/pages.lua gives the kept one back).
t.test("a document's 'iskeyword' is kept as set, by hand too", function()
  t.setup()
  local buf = t.document('K.txt', { 'a' })
  t.type(':setlocal iskeyword=@,-<CR>')
  t.eq('@,-', vim.b[buf].neovim4eclipse_iskeyword)
  t.type(':setglobal iskeyword=@<CR>')
  t.eq('@,-', vim.b[buf].neovim4eclipse_iskeyword)
end)

-- The document's lines end in Eclipse, so Eclipse converts them; also for the value the option has, which is
-- how a file with both kinds gets one. Only what the user sets: opening a file never converts it.
t.test("a set 'fileformat' asks Eclipse to convert the document", function()
  t.setup()
  local buf = t.document('F.txt', { 'a' })
  local other = t.document('G.txt', { 'b' })
  vim.api.nvim_set_current_buf(buf)
  t.type(':set ff=dos<CR>:setlocal fileformat=dos<CR>:set ff=unix<CR>')
  t.eq({ { buf, 'dos' }, { buf, 'dos' }, { buf, 'unix' } }, t.sent('eclipse_file_format'))
  t.forget()
  vim.bo[other].fileformat = 'dos'
  t.eq({ { other, 'dos' } }, t.sent('eclipse_file_format'), 'the buffer it was set in, not the current one')
  t.forget()
  t.type(':setglobal ff=dos<CR>:set ff?<CR>')
  vim.api.nvim_create_autocmd('User', { pattern = 'OnOpen', once = true, callback = function()
    vim.bo[buf].fileformat = 'mac' -- an .editorconfig's end_of_line, an ftplugin
  end })
  vim.api.nvim_exec_autocmds('User', { pattern = 'OnOpen' })
  t.eq('mac', vim.bo[buf].fileformat)
  t.eq({}, t.sent('eclipse_file_format'))
end)

-- Whether Neovim takes a name that begins with ~ (`~x`, no home folder's) for absolute. Where it does, it
-- gives the write hook that name with no folder, and the write is refused; where not, the name is one of
-- the folder's, given in full, and written like any other. The tests ask Neovim, not the system's name.
local TILDE_ABSOLUTE = vim.fn.isabsolutepath('~x') == 1

t.test('Neovim takes a name that begins with ~ for absolute, but not on Windows', function()
  -- What the docs say of each system (USER_GUIDE.md, document_buffer.lua's write_target).
  t.eq(vim.fn.has('win32') == 0, TILDE_ABSOLUTE)
end)

--- The buffers but `buf` whose file begins with ~ or is in a folder that does, as `:w ~x` leaves one.
local function tilde_buffers(buf)
  return vim.tbl_filter(function(b)
    local name = vim.api.nvim_buf_get_name(b):gsub('\\', '/') -- vim.fs.normalize would expand a ~ in front
    return b ~= buf and (vim.startswith(name, '~') or name:find('/~', 1, true) ~= nil)
  end, vim.api.nvim_list_bufs())
end

local TILDE_WRITES = { -- what Eclipse is asked where the name is the folder's
  { 'w', 'copy' }, { 'w!', 'copy' }, { '1w', 'lines' }, { '1w!', 'lines' }, { 'w >>', 'append' }, { 'w! >>', 'append' },
  { 'sav', 'saveas' }, { 'sav!', 'saveas' }, { 'sil! w', 'copy' }, { 'bufdo w!', 'copy' }, { 'exe "w!"', 'copy' },
}
t.test('a write to a name that begins with ~ is refused where Neovim gives no folder, else the folder\'s file', function()
  t.setup()
  local asked = eclipse()
  local names = { '~x', '~', '~~', '~x/y' }
  if vim.fn.has('win32') == 0 then -- there a backslash is a separator
    vim.list_extend(names, { '\\~x', '\\~', '\\~root' })
  end
  local n = 0
  for _, write in ipairs(TILDE_WRITES) do
    local cmd, kind = write[1], write[2]
    for _, typed in ipairs(names) do
      n = n + 1
      local buf, name = t.document('A' .. n .. '.txt', { 'a', 'b' })
      local dir = vim.fn.fnamemodify(name, ':h')
      vim.cmd.lcd(vim.fn.fnameescape(dir))
      local file = vim.b[buf].neovim4eclipse_file
      local line = cmd == 'bufdo w!' and (buf .. 'bufdo w! ') or cmd
      if cmd == 'exe "w!"' then
        line = 'exe "w! ' .. typed:gsub('\\', '\\\\') .. '"'
      else
        line = line .. ' ' .. typed
      end
      vim.v.errmsg = ''
      pcall(t.type, ':' .. line .. '<CR>')
      if TILDE_ABSOLUTE then
        t.eq({}, asked, line .. ': Eclipse is asked nothing')
        if cmd ~= 'sil! w' then
          t.ok(vim.v.errmsg:find('type ./~', 1, true) ~= nil, line .. ': ' .. vim.v.errmsg)
        end
      else
        t.eq(1, #asked, line .. ': asked once; ' .. vim.v.errmsg)
        t.eq(kind, asked[1][3], line)
        t.eq(1, vim.fn.isabsolutepath(asked[1][4]), line .. ': ' .. asked[1][4])
        t.same_file(dir .. '/' .. typed, asked[1][4], line)
        t.eq(kind ~= 'saveas', vim.bo[buf].modified, line .. ': only a :sav saves the editor')
        asked[1] = nil
      end
      if not TILDE_ABSOLUTE and kind == 'saveas' then
        t.same_file(dir .. '/' .. typed, vim.api.nvim_buf_get_name(buf), line)
        t.same_file(dir .. '/' .. typed, vim.b[buf].neovim4eclipse_file, line)
      else
        t.wait_for(line .. ': the buffer has its name back', function()
          return vim.api.nvim_buf_get_name(buf) == name
        end)
        t.eq(file, vim.b[buf].neovim4eclipse_file, line)
      end
      t.wait_for(line .. ': no buffer left behind', function()
        return #tilde_buffers(buf) == 0
      end)
      vim.wait(0)
      vim.cmd('enew') -- leave the document, for the next one's :bufdo
      vim.api.nvim_buf_delete(buf, { force = true })
    end
  end
  local buf, name = t.document('B.txt', { 'a' })
  local dir = vim.fn.fnamemodify(name, ':h')
  vim.cmd.lcd(vim.fn.fnameescape(dir))
  for _, cmd in ipairs({ 'w', '1w', 'w! >>', 'sav' }) do
    asked[1] = nil
    t.type(':' .. cmd .. ' ./~x<CR>')
    t.ok(asked[1] ~= nil, cmd .. ' ./~x; ' .. vim.v.errmsg)
    t.eq(1, vim.fn.isabsolutepath(asked[1][4]), asked[1][4])
    t.same_file(dir .. '/~x', asked[1][4], cmd)
  end
end)

t.test('a refused :sav ~x says so once and leaves no buffer behind; a later rename is still explained', function()
  t.setup()
  -- Refused by the hook, which asks Eclipse nothing, or, where the name is the folder's, by Eclipse.
  local refusal = 'Eclipse cannot write it'
  local why = TILDE_ABSOLUTE and 'type ./~x' or refusal
  local asked = 0
  t.answer('eclipse_write', function()
    asked = asked + 1
    return { refusal, '' }
  end)
  local function refuse(cmd)
    local buf, name = t.document('A.txt', { 'a' })
    local dir = vim.fn.fnamemodify(name, ':h')
    vim.cmd.lcd(vim.fn.fnameescape(dir))
    vim.cmd('messages clear')
    pcall(t.type, ':' .. cmd .. ' ~x<CR>')
    t.wait_for(cmd .. ': the name is back, and no buffer is called ~x', function()
      return vim.api.nvim_buf_get_name(buf) == name and #vim.tbl_filter(function(b)
        return vim.fn.fnamemodify(vim.api.nvim_buf_get_name(b), ':t') == '~x'
      end, vim.api.nvim_list_bufs()) == 0
    end)
    return buf, vim.fn.execute('messages')
  end
  for _, cmd in ipairs({ 'w', 'sav', '1w' }) do
    local _, messages = refuse(cmd)
    t.eq(2, #vim.split(messages, why, { plain = true }), cmd .. ', once: ' .. messages)
    t.ok(not messages:find('names this buffer', 1, true), cmd .. ': the rename is not explained too: ' .. messages)
    -- The note that keeps it quiet is used up: a :file Neovim runs itself is explained as ever.
    vim.cmd('messages clear')
    pcall(vim.cmd, 'file other.txt')
    t.wait_for(cmd .. ', then :file: its message', function()
      return vim.fn.execute('messages'):find('names this buffer', 1, true) ~= nil
    end)
  end
  t.eq(TILDE_ABSOLUTE and 0 or 3, asked, 'Eclipse is asked')
end)

t.test('a document without a name has none again after a refused :sav ~x, and is written as before', function()
  t.setup()
  local dir = vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  vim.cmd.lcd(vim.fn.fnameescape(dir))
  vim.cmd.enew()
  local buf = vim.api.nvim_get_current_buf()
  t.run('DOCUMENT_BUFFER', tostring(buf))
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a' })
  local refused = eclipse({ [buf] = 'Eclipse cannot write it' }) -- it is asked only where the name is the folder's
  pcall(t.type, ':sav ~x<CR>')
  t.wait_for('the buffer to have no name again', function()
    return vim.api.nvim_buf_get_name(buf) == ''
  end)
  t.eq(TILDE_ABSOLUTE and 0 or 1, #refused)
  local asked = eclipse()
  t.type(':w ./~x<CR>')
  t.eq(1, #asked, vim.v.errmsg)
  t.same_file(dir .. '/~x', asked[1][4])
end)

--- A document whose buffer Neovim shows by a relative name, as each way there leaves it, in folder a;
--- b holds a file of the same name. `typed` is the name as the :sav has it, if not `file`. Returns the
--- buffer, the folders and what Eclipse is asked.
local function short_named(how, file, typed)
  t.setup()
  local asked = eclipse()
  local a, b = vim.fn.tempname(), vim.fn.tempname()
  vim.fn.mkdir(a, 'p')
  vim.fn.mkdir(b, 'p')
  a, b = vim.uv.fs_realpath(a), vim.uv.fs_realpath(b)
  for _, folder in ipairs({ a, b }) do
    vim.fn.mkdir(vim.fs.dirname(folder .. '/' .. file), 'p')
  end
  vim.fn.writefile({ 'precious' }, b .. '/' .. file)
  vim.o.hidden = true
  vim.cmd.lcd(vim.fn.fnameescape(a))
  local buf
  if how == 'sav' then
    buf = t.document('first.txt', { 'x', 'y' })
    vim.cmd.lcd(vim.fn.fnameescape(a))
    -- ~x as it is where Neovim takes it for the folder's: elsewhere that is refused.
    local folder = TILDE_ABSOLUTE and file:sub(1, 1) == '~' and './' or ''
    t.type(':sav ' .. (typed or (folder .. vim.fn.fnameescape(file))) .. '<CR>')
    asked[1] = nil
    t.wait_for('the buffer under the old name to be wiped (wipe_left_over), or :bufdo would go there', function()
      return #vim.tbl_filter(function(b)
        return vim.fn.fnamemodify(vim.api.nvim_buf_get_name(b), ':t') == 'first.txt'
      end, vim.api.nvim_list_bufs()) == 0
    end)
  else -- a buffer Neovim named by itself, made a document's (an editor opened again)
    vim.cmd.edit(vim.fn.fnameescape(a .. '/' .. file))
    buf = vim.api.nvim_get_current_buf()
    vim.cmd.lcd(vim.fn.fnameescape(a)) -- shortens a normal buffer's name
    t.run('DOCUMENT_BUFFER', tostring(buf))
    vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'x', 'y' })
  end
  t.eq(vim.fs.basename(file), vim.fn.fnamemodify(vim.fn.bufname(buf), ':t'))
  t.ok(vim.fn.bufname(buf) ~= vim.api.nvim_buf_get_name(buf), how .. ': a relative name')
  t.same_file(a .. '/' .. file, vim.api.nvim_buf_get_name(buf))
  return buf, a, b, asked
end

-- Each own write, after Neovim's folder changed each way. (`:w %` without ! Neovim refuses itself in
-- the other folder, E13, for the file that is there.)
local OWN_WRITES = { 'w', 'w!', 'up', 'wa', 'w! %', '<Cmd>w', '<Cmd>wa', 'bufdo update', 'exe "w"', 'lua vim.cmd.write()',
  'sil w', 'keepalt w', 'lua vim.api.nvim_cmd({ cmd = "write" }, {})' }
local FOLDER_CHANGES = { 'lcd', 'tcd', 'cd' }

--- Checks that each own write of the document short_named made is its own in folders a and b.
local function own_in_every_folder(file, buf, a, b, asked)
  vim.o.autowriteall = false
  for _, change in ipairs(FOLDER_CHANGES) do
    for _, write in ipairs(OWN_WRITES) do
      for _, folder in ipairs({ b, a }) do
        vim.cmd(change .. ' ' .. vim.fn.fnameescape(folder))
        asked[1] = nil
        vim.bo[buf].modified = true
        if write:sub(1, 5) == '<Cmd>' then
          vim.cmd('nnoremap <F20> ' .. write .. '<CR>')
          t.type('<F20>')
        else
          t.type(':' .. write .. '<CR>')
        end
        local what = ('%s %s, then %s'):format(change, folder == a and 'a' or 'b', write)
        t.eq({ { buf, '' } }, asked, what)
        t.eq(false, vim.bo[buf].modified, what .. ': saved')
        asked[1] = nil
      end
    end
    -- Lines of it: refused, as of any editor's own file.
    vim.cmd(change .. ' ' .. vim.fn.fnameescape(b))
    for _, write in ipairs({ '1w! %', 'w! >> %' }) do
      vim.v.errmsg = ''
      pcall(t.type, ':' .. write .. '<CR>')
      t.eq({}, asked, change .. ', ' .. write)
      t.ok(vim.v.errmsg:find('only whole', 1, true) ~= nil, write .. ': ' .. vim.v.errmsg)
    end
  end
  t.eq({ 'precious' }, vim.fn.readfile(b .. '/' .. file))
end

for _, how in ipairs({ 'sav', 'reopened' }) do
  -- sub/: a name with a folder in it, shown with a / on Windows too (with 'shellslash' off: below).
  for _, file in ipairs({ 'other.txt', 'a b.txt', '~x', 'sub/other.txt' }) do
    t.test(how .. ' ' .. file .. ': the editor\'s own write is its own in every folder, never a copy', function()
      own_in_every_folder(file, short_named(how, file))
    end)
  end

  -- 'shellslash' turned off after the name was made. Neovim before 0.13 turned the names it holds
  -- around then (sub\other.txt); 0.13 keeps a buffer's name with / on Windows whatever 'shellslash'
  -- says, as the hook's ev.match (<b>/sub/other.txt) has it. Should a backslash come back, the
  -- name check below fails, a sign to check the own write with a backslash name again.
  t.test(how .. ' sub/other.txt, shellslash turned off after: the own write is its own', function()
    if vim.fn.has('win32') == 0 then
      t.skip('only Windows has a backslash for a separator')
    end
    vim.o.shellslash = true
    local buf, a, b, asked = short_named(how, 'sub/other.txt')
    vim.o.shellslash = false
    t.eq('sub/other.txt', vim.fn.bufname(buf), 'the name shown')
    own_in_every_folder('sub/other.txt', buf, a, b, asked)
  end)

  t.test(how .. ': hidden, in another tab, and from another window\'s folder, :wa saves the editor\'s own file', function()
    local buf, a, b, asked = short_named(how, 'other.txt')
    local home = vim.api.nvim_get_current_win()
    vim.cmd('noautocmd tabnew')
    vim.cmd.lcd(vim.fn.fnameescape(b))
    for _, write in ipairs({ 'wa', 'bufdo update', ('lua vim.api.nvim_buf_call(%d, function() vim.cmd.write() end)'):format(buf),
      ('lua vim.api.nvim_win_call(%d, function() vim.cmd.write() end)'):format(home), ('call win_execute(%d, "w")'):format(home) }) do
      asked[1], asked[2] = nil, nil
      vim.bo[buf].modified = true
      pcall(t.type, ':' .. write .. '<CR>')
      t.eq({ { buf, '' } }, asked, write)
      vim.cmd('noautocmd buffer ' .. vim.fn.bufnr('$'))
      vim.cmd('noautocmd enew')
      vim.cmd.lcd(vim.fn.fnameescape(b))
    end
    vim.api.nvim_win_close(home, true)
    for _, write in ipairs({ 'wa', 'bufdo update' }) do
      asked[1], asked[2] = nil, nil
      vim.bo[buf].modified = true
      pcall(t.type, ':' .. write .. '<CR>')
      t.eq({ { buf, '' } }, asked, 'hidden, ' .. write)
      vim.cmd('noautocmd enew')
      vim.cmd.lcd(vim.fn.fnameescape(b))
    end
    t.eq({ 'precious' }, vim.fn.readfile(b .. '/other.txt'))
  end)

  t.test(how .. ': a write under another name is a copy as before, in every folder', function()
    local buf, a, b, asked = short_named(how, 'other.txt')
    -- In b, by any spelling but the buffer's own name, the file of the same name there is another.
    vim.cmd.lcd(vim.fn.fnameescape(b))
    for _, typed in ipairs({ './other.txt', b .. '/other.txt', '../' .. vim.fs.basename(b) .. '/other.txt' }) do
      for _, w in ipairs({ { 'w! ', 'copy' }, { '1w! ', 'lines' }, { 'w! >> ', 'append' } }) do
        asked[1] = nil
        vim.bo[buf].modified = true
        t.type(':' .. w[1] .. typed .. '<CR>')
        t.eq(w[2], asked[1] and asked[1][3], w[1] .. typed .. '; ' .. vim.v.errmsg)
        t.same_file(b .. '/other.txt', asked[1][4], w[1] .. typed)
        t.eq(true, vim.bo[buf].modified, w[1] .. typed .. ': a copy saves nothing')
      end
    end
    for _, folder in ipairs({ a, b }) do
      vim.cmd.lcd(vim.fn.fnameescape(folder))
      for _, w in ipairs({ { 'w new.txt', 'copy' }, { '1w new.txt', 'lines' }, { 'w! >> new.txt', 'append' } }) do
        asked[1] = nil
        t.type(':' .. w[1] .. '<CR>')
        t.eq(w[2], asked[1] and asked[1][3], w[1] .. '; ' .. vim.v.errmsg)
        t.same_file(folder .. '/new.txt', asked[1][4], w[1])
      end
    end
    vim.cmd.lcd(vim.fn.fnameescape(b))
    asked[1] = nil
    t.type(':sav! moved.txt<CR>')
    t.eq('saveas', asked[1] and asked[1][3])
    t.same_file(b .. '/moved.txt', asked[1][4])
    asked[1] = nil
    vim.cmd.lcd(vim.fn.fnameescape(a))
    t.type(':w<CR>')
    t.eq({ { buf, '' } }, asked, 'and its :w, back in a')
  end)
end

for _, shellslash in ipairs({ false, true }) do
  t.test((':sav sub\\other.txt typed, shellslash %s: the own write is its own'):format(shellslash), function()
    if vim.fn.has('win32') == 0 then
      t.skip('only Windows has a backslash for a separator')
    end
    vim.o.shellslash = shellslash
    local buf, a, b, asked = short_named('sav', 'sub/other.txt', 'sub\\other.txt')
    -- Neovim 0.13 names the buffer with / on Windows, whatever was typed and 'shellslash' says.
    t.eq('sub/other.txt', vim.fn.bufname(buf), 'the name shown')
    own_in_every_folder('sub/other.txt', buf, a, b, asked)
  end)
end

t.test('renamed, and in another folder since: a write by the name shown is refused, and reaches no file', function()
  local rename = {
    ['a refused :sav'] = function(asked, cmd)
      t.answer('eclipse_write', function(_, _, kind, file)
        asked[#asked + 1] = kind .. ' ' .. file
        return kind == 'saveas' and { 'refused', '' } or { '', 'written' }
      end)
      pcall(vim.cmd, cmd)
    end,
    ['a rename by a plug-in'] = function()
      vim.api.nvim_buf_set_name(0, 'n.txt')
    end,
    [':noautocmd file'] = function()
      vim.cmd('noautocmd file n.txt')
    end,
  }
  for how, go in pairs(rename) do
    for _, write in ipairs({ 'w', 'w!', 'up', 'wa', '1w! %', 'bufdo update' }) do
      local buf, _, b, asked = short_named('reopened', 'other.txt')
      vim.fn.writefile({ 'precious' }, b .. '/n.txt')
      go(asked, 'sav! n.txt')
      for i = #asked, 1, -1 do
        t.ok(tostring(asked[i]):find('^saveas ') ~= nil, how .. ': ' .. vim.inspect(asked[i]))
        asked[i] = nil
      end
      vim.cmd.lcd(vim.fn.fnameescape(b))
      vim.bo[buf].modified = true
      vim.v.errmsg = ''
      pcall(vim.cmd, 'silent! ' .. (write == 'bufdo update' and buf .. 'bufdo update' or write))
      t.eq({}, asked, how .. ', ' .. write .. ': Eclipse is asked nothing')
      t.eq(true, vim.bo[buf].modified, how .. ', ' .. write .. ': saved nothing')
      t.eq({ 'precious' }, vim.fn.readfile(b .. '/n.txt'))
      pcall(vim.cmd, 'noautocmd file ' .. vim.fn.fnameescape(vim.b[buf].neovim4eclipse_file))
      vim.bo[buf].modified = false
      vim.cmd.enew()
      vim.api.nvim_buf_delete(buf, { force = true })
    end
  end
end)

t.test('after a refused :sav the editor\'s own write works again once the name is back, in every folder', function()
  local buf, _, b, asked = short_named('reopened', 'other.txt')
  t.answer('eclipse_write', function(_, _, kind)
    asked[#asked + 1] = kind
    return kind == 'saveas' and { 'refused', '' } or { '', 'written' }
  end)
  local file = vim.api.nvim_buf_get_name(buf)
  pcall(t.type, ':sav! n.txt<CR>')
  t.wait_for('the name back', function()
    return vim.api.nvim_buf_get_name(buf) == file
  end)
  vim.cmd.lcd(vim.fn.fnameescape(b))
  vim.bo[buf].modified = true
  t.type(':w<CR>')
  t.eq({ 'saveas', '' }, asked)
  t.eq(false, vim.bo[buf].modified)
end)

t.test('an own write, and a refused one, wipe no buffer: not a :badd, not #, not one of another folder', function()
  for _, file in ipairs({ 'other.txt', '~x' }) do
    local buf, a, b = short_named('reopened', file)
    vim.cmd.lcd(vim.fn.fnameescape(b))
    local mine = vim.fn.bufadd(b .. '/' .. file)
    vim.bo[mine].buflisted = true
    for _, write in ipairs({ 'w', 'up', 'w! %', '1w! %', 'bufdo w' }) do
      vim.bo[buf].modified = true
      vim.cmd('noautocmd buffer ' .. buf)
      pcall(t.type, ':' .. (write == 'bufdo w' and buf .. 'bufdo w' or write) .. '<CR>')
      local done = false
      vim.schedule(function() -- after what the write scheduled
        done = true
      end)
      t.wait_for('what it scheduled', function()
        return done
      end)
      t.ok(vim.api.nvim_buf_is_valid(mine), file .. ', ' .. write)
    end
    vim.cmd.lcd(vim.fn.fnameescape(a))
    vim.cmd.enew()
    vim.api.nvim_buf_delete(buf, { force = true })
  end
  -- ~x, refused or a copy to a's, then another folder on the same line: b's ~x is not its left-over.
  local _, _, b = short_named('reopened', 'other.txt')
  local mine = vim.fn.bufadd(b .. '/~x')
  t.type(':sil! w! ~x | lcd ' .. vim.fn.fnameescape(b) .. '<CR>')
  local done = false
  vim.schedule(function()
    done = true
  end)
  t.wait_for('what it scheduled', function()
    return done
  end)
  t.ok(vim.api.nvim_buf_is_valid(mine), 'b/~x')
end)

t.test('autowriteall, autochdir, :windo, :tabdo and a folder that is gone: the own write is the editor\'s', function()
  local buf, a, b, asked = short_named('reopened', 'other.txt')
  local function own(what)
    t.eq({ { buf, '' } }, asked, what)
    asked[1] = nil
    vim.cmd('buffer ' .. buf) -- with its autocommands: 'autowriteall' unloaded it
    vim.cmd.lcd(vim.fn.fnameescape(b))
  end
  vim.cmd.lcd(vim.fn.fnameescape(b))
  for _, write in ipairs({ 'windo w', 'tabdo w', 'silent! windo update' }) do
    vim.bo[buf].modified = true
    t.type(':' .. write .. '<CR>')
    own(write)
  end
  vim.o.autowriteall = true
  vim.o.hidden = false
  vim.bo[buf].bufhidden = ''
  vim.bo[buf].modified = true
  vim.cmd('silent! enew')
  own('autowriteall')
  vim.o.autowriteall = false
  vim.o.hidden = true
  vim.o.autochdir = true
  vim.cmd.lcd(vim.fn.fnameescape(b))
  vim.bo[buf].modified = true
  t.type(':w<CR>')
  own('autochdir')
  vim.o.autochdir = false
  if vim.fn.has('win32') == 0 then -- Windows lets no one remove a current folder
    local gone = vim.fn.tempname()
    vim.fn.mkdir(gone)
    vim.cmd.lcd(gone)
    vim.fn.delete(gone, 'd')
    vim.bo[buf].modified = true
    t.type(':w<CR>')
    own('a folder that is gone')
    vim.cmd.lcd(vim.fn.fnameescape(a))
  end
end)

t.test('the editor\'s own file called ~x is written by :w, also after :lcd to another folder', function()
  t.setup()
  local asked = eclipse()
  local dir, away = vim.fn.tempname(), vim.fn.tempname()
  vim.fn.mkdir(dir, 'p')
  vim.fn.mkdir(away, 'p')
  vim.cmd.lcd(vim.fn.fnameescape(dir))
  vim.cmd.edit('~x') -- Neovim's own naming: the short name ~x, whatever the folder becomes
  local buf = vim.api.nvim_get_current_buf()
  t.run('DOCUMENT_BUFFER', tostring(buf))
  vim.api.nvim_buf_set_lines(buf, 0, -1, false, { 'a' })
  for _, folder in ipairs({ dir, away }) do
    vim.cmd.lcd(vim.fn.fnameescape(folder))
    asked[1] = nil
    vim.bo[buf].modified = true
    t.type(':w<CR>')
    t.eq({ { buf, '' } }, asked, 'the editor\'s file, saved by Eclipse, in ' .. folder)
  end
end)

t.test(':bufdo update asks only for the modified buffers', function()
  t.setup()
  local asked = eclipse()
  local a = t.document('A.txt', { 'a' })
  local b = t.document('B.txt', { 'b' })
  vim.bo[a].modified = true
  vim.bo[b].modified = false -- as SET_MODIFIED leaves a document without unsaved changes
  vim.cmd('bufdo update')
  t.eq({ { a, '' } }, asked)
end)

t.test('a failed save fails the write: modified stays, the error is Neovim\'s, :bufdo stops', function()
  t.setup()
  local a = t.document('A.txt', { 'a' })
  local b = t.document('B.txt', { 'b' })
  local asked = eclipse({ [a] = 'Eclipse could not save A.txt: read-only' })
  vim.bo[a].modified, vim.bo[b].modified = true, true

  local ok, err = pcall(vim.cmd, 'bufdo update')
  t.eq(false, ok, 'the command failed, as a real failed write does')
  t.ok(tostring(err):find('Eclipse could not save A.txt: read-only', 1, true), tostring(err))
  t.eq({ { a, '' } }, asked, 'B is not tried after A failed')
  t.eq(true, vim.bo[a].modified, ':update tries again next time')
end)

-- Recorded as Neovim behaves (checked against the TUI too): the error aborts a command run through
-- the API (nvim_command, vim.cmd), but a typed line goes on after |.
t.test('a typed :w | cmd still runs cmd after a failed save', function()
  t.setup()
  local a = t.document('A.txt', { 'a' })
  eclipse({ [a] = 'Eclipse could not save A.txt: read-only' })
  t.type(':w | let g:after = 1<CR>')
  t.eq(1, vim.g.after)
  t.eq(true, vim.bo[a].modified)
  t.eq('Eclipse could not save A.txt: read-only', vim.v.errmsg, 'v:errmsg has the text alone')
end)

t.test('a write under another name asks Eclipse for a copy and leaves the buffer as it was', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a' })
  vim.bo[buf].modified = true
  local other = vim.fs.dirname(name) .. '/other.txt'
  vim.cmd.lcd(vim.fn.fnameescape(vim.fs.dirname(name))) -- as the plug-in sets the window's folder
  t.type(':w ++p other.txt<CR>')
  t.eq({ { buf, ' ++p', 'copy', other } }, asked, 'the full name, resolved in the file\'s folder')
  t.eq(true, vim.bo[buf].modified, 'the editor\'s own changes are still unsaved, as in Vim')
  t.same_file(name, vim.api.nvim_buf_get_name(buf))
  t.eq(0, vim.fn.filereadable(other), 'Neovim never writes the file itself')
  -- Neovim keeps an empty buffer of the other name (Vim's alternate file); it would keep an editor
  -- opened on other.txt later from naming its buffer, so it goes once the command is over.
  t.wait_for('no buffer left of other.txt', function() return vim.fn.bufexists(other) == 0 end)
end)

-- Neovim refuses, as Vim does, to write a file another of its loaded buffers has (E139): an editor
-- on that file has its own buffer, which a copy would leave out of date. Eclipse is not asked.
t.test('a copy to a file another document buffer has is Neovim\'s E139, even with !', function()
  t.setup()
  local asked = eclipse()
  local _, other = t.document('Other.txt', { 'other' })
  vim.fn.writefile({ 'other' }, other) -- the file is on disk, as an open editor's is
  local buf = t.document('A.txt', { 'changed' })
  vim.bo[buf].modified = true
  t.eq(1, vim.fn.bufloaded(other), 'the reason for the refusal: Other.txt has a loaded buffer')
  local ok, err = pcall(vim.cmd, 'write! ' .. vim.fn.fnameescape(other))
  t.eq(false, ok)
  t.ok(tostring(err):find('E139', 1, true), tostring(err))
  t.eq({}, asked, 'Eclipse is not asked for a copy')
  t.eq(true, vim.bo[buf].modified, 'the editor\'s own changes are still unsaved')
  t.eq({ 'other' }, vim.fn.readfile(other), 'the file keeps its text')
end)

t.test('a copy over an existing file needs !, as in Vim (E13, before Eclipse is asked)', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a' })
  local other = vim.fs.dirname(name) .. '/other.txt'
  vim.fn.writefile({ 'old' }, other)
  local ok, err = pcall(vim.cmd.write, other)
  t.eq(false, ok)
  t.ok(tostring(err):find('E13', 1, true), tostring(err))
  t.eq({}, asked)
  vim.cmd.write({ other, bang = true })
  t.eq({ { buf, '', 'copy', other } }, asked)
end)

t.test(':saveas asks Eclipse to save as the new file, which becomes the buffer\'s', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a' })
  vim.bo[buf].modified = true
  local new = vim.fs.dirname(name) .. '/B.txt'
  vim.cmd.saveas(vim.fn.fnameescape(new))
  t.eq({ { buf, '', 'saveas', new } }, asked)
  -- t.same_file: on Windows the buffer's name can come back with backslashes (C:\Users\RUNNER~1\...
  -- \B.txt on GitHub's runner, whose user folder has an 8.3 short name) while new has the forward
  -- slashes of vim.fs.dirname; the plug-in compares names by the same rule (LuaScripts.PATHS).
  t.same_file(new, vim.api.nvim_buf_get_name(buf))
  t.same_file(new, vim.b[buf].neovim4eclipse_file, 'later writes compare with the new file')
  t.eq(false, vim.bo[buf].modified)
  t.ok(vim.fn.bufexists(name) == 1, 'Neovim keeps a buffer of the old name, as Vim does for :e #')
  t.wait_for('that buffer wiped', function() return vim.fn.bufexists(name) == 0 end)
  t.same_file(new, vim.api.nvim_buf_get_name(buf), 'the scheduled check leaves the new name alone')
  vim.cmd.write()
  t.eq({ buf, '' }, asked[2], 'a :w then saves the new file')
end)

-- An editor without a file of its own (File > New > Untitled Text File): Eclipse answers a copy
-- request by saving the document as that file and says so (the answer's third item); the buffer
-- then takes the file's name, as Vim names a buffer without a file after the file it writes
-- (:help cpo-F). Eclipse's side: EditorAttachManager (Kind.COPY to SAVE_AS), CommandBoxEndToEndTest.
t.test('a copy Eclipse saved as the file instead (an untitled editor) names the buffer after it', function()
  t.setup()
  local asked = {}
  t.answer('eclipse_write', function(buf, cmdarg, kind, file)
    asked[#asked + 1] = { buf, kind, file }
    if kind == 'copy' then
      return { '', '"a.txt" [New] 1L, 6B written', file }
    end
    return { '', '"a.txt" 1L, 6B written' }
  end)
  local buf, name = t.document('Untitled 1', { 'hello' })
  vim.bo[buf].modified = true
  local new = vim.fs.dirname(name) .. '/a.txt'
  vim.cmd.lcd(vim.fn.fnameescape(vim.fs.dirname(name)))
  t.type(':w a.txt<CR>')
  t.eq({ { buf, 'copy', new } }, asked)
  t.same_file(new, vim.api.nvim_buf_get_name(buf), 'the buffer is named after the file now')
  t.same_file(new, vim.b[buf].neovim4eclipse_file, 'later writes compare with the new file')
  t.eq(false, vim.bo[buf].modified)
  t.wait_for('no buffer left of the old name', function() return vim.fn.bufexists(name) == 0 end)
  t.same_file(new, vim.api.nvim_buf_get_name(buf), 'the scheduled check leaves the new name alone')
  t.ok(not vim.fn.execute('messages'):find('file: Eclipse', 1, true), 'no :file message')
  vim.cmd.write()
  t.eq({ buf, '', '' }, asked[2], 'a :w then saves the new file')
end)

-- If the buffer cannot take the name (a loaded buffer has it: E95), it keeps its name and its file,
-- so a later :w is the editor's own save, never a save as under the untitled name. (A plain :w a.txt
-- cannot get here, as Neovim refuses a name a loaded buffer has (E139) before asking; the answer
-- here names another file to reach it.)
t.test('a buffer that cannot take the saved-as name keeps its name, and :w still saves the editor', function()
  t.setup()
  local buf, name = t.document('Untitled 2', { 'hello' })
  local taken = vim.fs.dirname(name) .. '/taken.txt'
  local other = vim.fn.bufadd(taken)
  vim.fn.bufload(other) -- loaded: a rename onto its name fails with E95
  local asked = {}
  t.answer('eclipse_write', function(b, cmdarg, kind, file)
    asked[#asked + 1] = { b, kind, file }
    if kind == 'copy' then
      return { '', '', taken }
    end
    return { '', '' }
  end)
  -- The error fails the :write, as any error in the hook does (Eclipse did save the file).
  local ok, err = pcall(vim.cmd.write, vim.fn.fnameescape(vim.fs.dirname(name) .. '/a.txt'))
  t.eq(false, ok)
  t.ok(tostring(err):find('Eclipse saved taken.txt, but Neovim could not name this buffer after it', 1, true), tostring(err))
  t.eq(name, vim.api.nvim_buf_get_name(buf), 'the old name')
  t.eq(name, vim.b[buf].neovim4eclipse_file, 'the old file: a later :w is the editor\'s own save')
  vim.cmd.write()
  t.eq({ buf, '', '' }, asked[2], 'a :w then saves the editor, no save as under the old name')
end)

t.test('a :saveas Eclipse refused puts the old name back, with Eclipse\'s error only', function()
  t.setup()
  local buf, name = t.document('A.txt', { 'a' })
  eclipse({ [buf] = 'E139: File is loaded in another buffer' })
  local ok, err = pcall(vim.cmd.saveas, vim.fn.fnameescape(vim.fs.dirname(name) .. '/B.txt'))
  t.eq(false, ok)
  t.ok(tostring(err):find('E139', 1, true), tostring(err))
  t.wait_for('the old name', function() return vim.api.nvim_buf_get_name(buf) == name end)
  t.ok(not vim.fn.execute('messages'):find('file: Eclipse', 1, true), 'no :file message on top')
end)

-- A buffer left behind there is listed at the next :saveas, and `:bufdo update` writes it to a file of its name.
t.test('a refused :saveas leaves no buffer behind, nor does the next one that works', function()
  t.setup()
  for _, bang in ipairs({ '', '!' }) do
    local buf, name = t.document('refused' .. #bang .. '.txt', { 'a' })
    local new = vim.fn.tempname() .. '.txt'
    local before = #vim.api.nvim_list_bufs()
    eclipse({ [buf] = 'E212: refused' })
    t.eq(false, (pcall(vim.cmd, 'saveas' .. bang .. ' ' .. vim.fn.fnameescape(new))))
    t.wait_for('the old name', function() return vim.api.nvim_buf_get_name(buf) == name end)
    t.wait_for('no buffer left behind', function() return #vim.api.nvim_list_bufs() == before end)
    eclipse()
    vim.cmd('saveas' .. bang .. ' ' .. vim.fn.fnameescape(new))
    t.wait_for('none after the one that works', function() return #vim.api.nvim_list_bufs() == before end)
    t.eq(buf, vim.fn.bufnr(new))
  end
end)

-- The buffer that had the new name has the editor's old one then, listed by Neovim.
t.test('a :saveas! that works leaves no listed buffer of the old name behind', function()
  t.setup()
  local function at_rest() -- the checks after a rename schedule one another
    for _ = 1, 3 do
      local over = false
      vim.schedule(function() over = true end)
      t.wait_for('what is scheduled', function() return over end)
    end
  end
  local new
  local cases = {
    ['after E13'] = function(buf)
      t.eq(false, (pcall(vim.cmd.saveas, vim.fn.fnameescape(new))))
      t.eq(buf, vim.api.nvim_get_current_buf())
    end,
    badd = function() vim.cmd.badd(vim.fn.fnameescape(new)) end,
    quickfix = function() vim.fn.setqflist({ { filename = new, lnum = 1, text = 'one' } }) end,
    ['closed editor'] = function(buf)
      vim.cmd.badd(vim.fn.fnameescape(new))
      vim.b[vim.fn.bufnr(new)].neovim4eclipse_file = new -- kept with its number (BUFFER_NUMBERS.md)
      vim.bo[vim.fn.bufnr(new)].buflisted = false
    end,
  }
  for what, prepare in pairs(cases) do
    local buf, name = t.document('Untitled ' .. what:len(), { 'a' })
    new = vim.fn.tempname() .. '.txt'
    vim.fn.writefile({ 'one' }, new)
    eclipse()
    prepare(buf)
    at_rest()
    local before = #vim.api.nvim_list_bufs()
    local other = vim.fn.bufnr(new)
    t.ok(other > 0 and other ~= buf, what .. ': a buffer of the new name')
    vim.cmd('saveas! ' .. vim.fn.fnameescape(new))
    at_rest()
    t.eq(buf, vim.fn.bufnr(new), what)
    if what == 'quickfix' then
      t.eq({ true, false }, { vim.api.nvim_buf_is_valid(other), vim.bo[other].buflisted }, what)
    else
      t.eq({ false, before - 1 }, { vim.api.nvim_buf_is_valid(other), #vim.api.nvim_list_bufs() }, what)
    end
  end
end)

-- Neovim swaps the names of the two buffers at such a :saveas.
t.test('a refused :saveas leaves the buffer that had the new name as it was', function()
  t.setup()
  for _, case in ipairs({ { 'badd', true }, { 'quickfix', false } }) do
    for _, own in ipairs({ 'A', '' }) do
      local buf, name
      if own == '' then -- an untitled editor's
        vim.cmd.enew()
        buf, name = vim.api.nvim_get_current_buf(), ''
        t.run('DOCUMENT_BUFFER', tostring(buf))
      else
        buf, name = t.document(own .. case[1] .. '.txt', { 'a' })
      end
      local new = vim.fn.tempname() .. '.txt'
      vim.fn.writefile({ 'one', 'two' }, new)
      if case[1] == 'badd' then
        vim.cmd.badd(vim.fn.fnameescape(new))
      else
        vim.fn.setqflist({ { filename = new, lnum = 2, text = 'two' } })
      end
      local other = vim.fn.bufnr(new)
      eclipse({ [buf] = 'E139: File is loaded in another buffer' })
      t.eq(false, (pcall(vim.cmd, 'saveas! ' .. vim.fn.fnameescape(new))))
      local what = case[1] .. ' from "' .. own .. '"'
      local heard = {} -- by a plug-in, while the names are put back
      local listener = vim.api.nvim_create_autocmd({ 'BufAdd', 'BufDelete', 'BufFilePre', 'BufFilePost', 'OptionSet' }, {
        callback = function(ev)
          if ev.event ~= 'OptionSet' or ev.match == 'buflisted' then -- of the options, what plug-ins list buffers by
            heard[#heard + 1] = ev.event .. ' ' .. ev.match
          end
        end,
      })
      t.wait_for('the old name', function() return vim.api.nvim_buf_get_name(buf) == name end)
      vim.api.nvim_del_autocmd(listener)
      t.eq({}, heard, what)
      t.eq({ other, case[2] }, { vim.fn.bufnr(new), vim.bo[other].buflisted }, what)
      if case[1] == 'quickfix' then
        t.eq({ other, 1 }, { vim.fn.getqflist()[1].bufnr, vim.fn.getqflist()[1].valid }, what)
      end
      vim.cmd.bwipeout({ other, bang = true })
    end
  end
end)

t.test('a rename Neovim makes itself (a script\'s :file) is undone: the buffer keeps the editor\'s name', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a' })
  vim.cmd.file(vim.fn.fnameescape(vim.fs.dirname(name) .. '/renamed.txt'))
  t.wait_for('the old name', function() return vim.api.nvim_buf_get_name(buf) == name end)
  t.eq('file: Eclipse names this buffer after its file; :file name typed renames the file, :saveas writes a copy', vim.v.errmsg)
  t.eq(0, vim.fn.bufexists(vim.fs.dirname(name) .. '/renamed.txt'), 'no buffer left under the other name')
  vim.cmd.write()
  t.eq({ { buf, '' } }, asked, 'X1: a :w saves the editor\'s file, under its own name')
  t.ok(vim.fn.execute('file'):find('A.txt', 1, true), ':file alone still shows the file info')
end)

t.test('the same file named through a link or with other slashes is its own name', function()
  if vim.fn.has('win32') == 1 then
    t.skip('making a link needs rights a Windows runner may not have; the slashes are checked below')
  end
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a' })
  local link = vim.fn.tempname()
  assert(vim.uv.fs_symlink(vim.fs.dirname(name), link))
  vim.cmd.write(link .. '/A.txt') -- macOS: /var/... is /private/var/...
  t.eq({ { buf, '' } }, asked)
end)

t.test('where file names ignore case (Windows, macOS), the own file in other case is its own name', function()
  t.setup()
  -- Neovim itself already takes notes.TXT for the buffer's own file there (it compares names with
  -- 'fileignorecase'), so this guards the outcome; the plug-in's own check agrees (PATHS), found
  -- 2026-10-29 by weakening that rule: this case still passed.
  vim.o.fileignorecase = true -- as on Windows and macOS
  local asked = eclipse()
  local buf, name = t.document('Notes.txt', { 'a' })
  vim.cmd.write(vim.fn.fnameescape(vim.fs.dirname(name) .. '/notes.TXT'))
  t.eq({ { buf, '' } }, asked, 'a save, not a copy onto the same file behind the editor')
  vim.o.fileignorecase = false
end)

t.test('some lines to another file ask Eclipse for those lines', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a', 'b', 'c', 'd' })
  local part = vim.fs.dirname(name) .. '/part.txt'
  vim.cmd('2,3write ' .. vim.fn.fnameescape(part))
  t.eq({ { buf, '', 'lines', part, 2, 3, false } }, asked)
end)

t.test('>> asks Eclipse to append, with the ! that lets it create the file', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'a', 'b', 'c' })
  local log = vim.fs.dirname(name) .. '/log.txt'
  vim.cmd('write >> ' .. vim.fn.fnameescape(log))
  vim.cmd('2write! >> ' .. vim.fn.fnameescape(log))
  t.eq({ { buf, '', 'append', log, 1, 3, false }, { buf, '', 'append', log, 2, 2, true } }, asked)
end)

t.test('some lines or >> to the editor\'s own file are refused: Eclipse saves it whole', function()
  t.setup()
  local asked = eclipse()
  local _, name = t.document('A.txt', { 'a', 'b', 'c' })
  for _, cmd in ipairs({ '2,3write!', 'write >> ' .. vim.fn.fnameescape(name) }) do
    local ok, err = pcall(vim.cmd, cmd)
    t.eq(false, ok, cmd)
    t.ok(tostring(err):find('Eclipse saves this file only whole; use :w', 1, true), tostring(err))
  end
  t.eq({}, asked)
end)

t.test(':w !cmd pipes the text and asks Eclipse nothing', function()
  if vim.fn.has('win32') == 1 then
    t.skip('no cat on Windows')
  end
  t.setup()
  local asked = eclipse()
  t.document('A.txt', { 'a' })
  vim.cmd('silent w !cat >/dev/null')
  t.eq({}, asked)
end)

t.test('Neovim deleting or wiping a document buffer by itself tells Eclipse', function()
  t.setup()
  local a = t.document('A.txt')
  local b = t.document('B.txt')
  vim.cmd.bdelete(a)
  vim.cmd.bwipeout(b) -- BufDelete, then BufWipeout: told twice, and Eclipse closes the editor once
  t.eq({ { a }, { b }, { b } }, t.sent('eclipse_buffer_closed'))
end)

-- CLOSE_DOCUMENT_BUFFER: the last editor closed, the buffer is kept as Vim's :bd keeps it
-- (docs/design/BUFFER_NUMBERS.md): unloaded, unlisted, with its number and marks, for the file's next
-- editor (CREATE_DOCUMENT_BUFFER reuses it).

local function plugins_autocmds(buf)
  return #vim.api.nvim_get_autocmds({ group = 'neovim4eclipse_document', buf = buf })
end

t.test('closing a document keeps its buffer as :bd does: number, marks and last position', function()
  t.setup()
  local buf, name = t.document('Kept.txt', { '1', '2', '3' })
  vim.api.nvim_win_set_cursor(0, { 3, 0 })
  vim.api.nvim_buf_set_mark(buf, 'a', 2, 0, {})
  vim.cmd('enew') -- the plug-in leaves the buffer first (RELEASE_BUFFER)
  t.forget()
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(buf))
  t.eq(true, vim.api.nvim_buf_is_valid(buf), 'kept')
  t.eq(false, vim.api.nvim_buf_is_loaded(buf), 'unloaded')
  t.eq(false, vim.bo[buf].buflisted, 'only :ls! shows it')
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'))
  t.eq(3, vim.api.nvim_buf_get_mark(buf, '"')[1])
  t.eq(0, plugins_autocmds(buf), 'no write hook, no safety net')
  t.eq({}, t.sent('eclipse_buffer_closed'), 'Eclipse closed it: nothing to tell')
  local again = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq(buf, again, 'the next editor gets the same buffer')
end)

-- vim-fugitive's :Git commit waits for its message buffer's BufDelete; that buffer becomes the
-- editor's (CREATE_DOCUMENT_BUFFER reuses it by name), so the close must fire BufDelete, once:
-- the unload fires only BufUnload, taking the buffer off the list fires BufDelete.
t.test('closing a document fires BufDelete once, for a plug-in that waits for its buffer', function()
  t.setup()
  local buf = t.document('Waited.txt', { 'x' })
  local deleted = 0
  vim.api.nvim_create_autocmd('BufDelete', { buf = buf, callback = function()
    deleted = deleted + 1
  end })
  vim.cmd('enew') -- the plug-in leaves the buffer first (RELEASE_BUFFER)
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(buf))
  t.eq(1, deleted)
end)

t.test('a reused buffer gets the plug-in\'s autocommands once', function()
  t.setup()
  local buf = t.document('Twice.txt', { 'x' })
  local each = plugins_autocmds(buf)
  t.ok(each > 0, 'the write hook and the safety net')
  t.run('DOCUMENT_BUFFER', tostring(buf))
  t.eq(each, plugins_autocmds(buf))
end)

-- A plug-in's :edit! (reloading files after a git checkout, say) must not read the disk over
-- Eclipse's text: the text the unload took is put back at once, and Eclipse is asked to attach again
-- (true: kept). Here the file is in no project (PROJECT_FILES is not even loaded), as a file opened
-- with File > Open File.
t.test('a script\'s :edit! on a document keeps its text, marks and cursor, in a project or not', function()
  t.setup()
  local buf, name = t.document('Outside.txt', { 'one', 'unsaved in Eclipse', 'three' })
  vim.bo[buf].modified = true -- Eclipse's editor is dirty
  vim.api.nvim_buf_set_mark(buf, 'a', 2, 0, {})
  vim.api.nvim_buf_set_mark(buf, 'Q', 3, 1, {})
  vim.api.nvim_win_set_cursor(0, { 3, 0 })
  vim.fn.writefile({ 'disk' }, name)
  t.forget()
  vim.cmd('edit!')
  t.eq({ { buf, true } }, t.sent('eclipse_reload'))
  t.eq({ 'one', 'unsaved in Eclipse', 'three' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'the disk is not read')
  t.eq(3, vim.api.nvim_win_get_cursor(0)[1], 'the cursor keeps its line')
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'))
  t.eq({ 3, 1 }, vim.api.nvim_buf_get_mark(buf, 'Q'), 'a file mark too')
  t.eq(true, vim.bo[buf].modified, 'still as dirty as the editor')
  t.eq('acwrite', vim.bo[buf].buftype)
  t.type('u')
  t.eq({ 'one', 'unsaved in Eclipse', 'three' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'no undo step')
  -- Its editor closed, the buffer is a kept file's buffer again, which Neovim reads itself.
  vim.cmd('enew')
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(buf))
  t.forget()
  vim.cmd('buffer ' .. buf)
  t.eq({ 'disk' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false))
  t.eq({}, t.sent('eclipse_reload'))
end)

-- The module keeps each buffer's text by its number: two documents unloaded in one go and read
-- again before Neovim's next loop (a plug-in's :bunload of both, then its reads) each get their
-- own text back, not the other's.
t.test('two documents unloaded together each get their own text back', function()
  t.setup()
  local a = t.document('A.txt', { 'unsaved a' })
  local b = t.document('B.txt', { 'unsaved b' })
  vim.cmd('enew')
  t.forget()
  vim.cmd('bunload! ' .. a .. ' ' .. b) -- !: the editors' unsaved changes live in Eclipse
  vim.cmd('buffer ' .. a)
  vim.cmd('buffer ' .. b)
  t.eq({ { a, true }, { b, true } }, t.sent('eclipse_reload'))
  t.eq({ 'unsaved a' }, vim.api.nvim_buf_get_lines(a, 0, -1, false))
  t.eq({ 'unsaved b' }, vim.api.nvim_buf_get_lines(b, 0, -1, false))
end)

-- The session sends the module once (DOCUMENT_BUFFER_MODULE, as the harness does); each buffer then
-- calls it. The call reads it from package.loaded, never with require, which would search the
-- runtimepath for a module the session had not sent.
t.test('the per-buffer call only uses the module the session sent', function()
  local module = package.loaded['neovim4eclipse.document_buffer']
  t.ok(module ~= nil and type(module.setup) == 'function', 'the module, as the harness sent it')
  local buf = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_buf_set_name(buf, vim.fn.tempname() .. '-c.txt')
  -- A module require would find (package.preload comes before the runtimepath's files), as a
  -- file of the user's config or a plug-in would.
  local found = false
  package.loaded['neovim4eclipse.document_buffer'] = nil
  package.preload['neovim4eclipse.document_buffer'] = function()
    return { setup = function() found = true end }
  end
  local ok, err = pcall(t.run, 'DOCUMENT_BUFFER', tostring(buf))
  package.preload['neovim4eclipse.document_buffer'] = nil
  package.loaded['neovim4eclipse.document_buffer'] = module
  t.ok(not ok and tostring(err):find('not installed (LuaScripts.DOCUMENT_BUFFER_MODULE)', 1, true) ~= nil,
    'no module sent: an error that says so: ' .. tostring(err))
  t.eq(false, found, 'no other module stood in')
  t.eq('', vim.bo[buf].buftype)
end)

-- The module finds PATHS, which it uses, in package.loaded, as the session sent it first: without it
-- the install fails, rather than require searching the runtimepath (or ./?.lua) for it.
t.test('the module is not installed without PATHS sent first', function()
  local paths, module = package.loaded['neovim4eclipse.paths'], package.loaded['neovim4eclipse.document_buffer']
  local found = false
  package.loaded['neovim4eclipse.paths'] = nil
  package.preload['neovim4eclipse.paths'] = function()
    found = true
    return paths
  end
  package.loaded['neovim4eclipse.document_buffer'] = nil
  local ok, err = pcall(t.run, 'DOCUMENT_BUFFER_MODULE')
  package.preload['neovim4eclipse.paths'] = nil
  package.loaded['neovim4eclipse.paths'] = paths
  local installed = package.loaded['neovim4eclipse.document_buffer']
  package.loaded['neovim4eclipse.document_buffer'] = module
  t.ok(not ok and tostring(err):find('LuaScripts.PATHS', 1, true) ~= nil, tostring(err))
  t.eq(false, found, 'no other module stood in')
  t.eq(nil, installed)
end)

-- setup gives a buffer made a document one again nothing of what its hooks kept before: here the
-- text an unload took, still there in the same loop, does not come back to the buffer reused for
-- the next editor, which Eclipse fills instead (eclipse_reload, false).
t.test('a buffer made a document buffer again keeps nothing its unload took', function()
  t.setup()
  local buf = t.document('Again.txt', { 'old editor' })
  vim.cmd('enew')
  vim.cmd('bunload! ' .. buf) -- the unload keeps the text until Neovim's next loop
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(buf))
  t.run('DOCUMENT_BUFFER', tostring(buf)) -- the file's next editor, in the same loop
  t.forget()
  vim.cmd('buffer ' .. buf)
  t.eq({ { buf, false } }, t.sent('eclipse_reload'))
  t.eq({ '' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'not the old editor\'s text')
end)

-- The group is made again by each setup, as a script run per buffer made it: a config that deleted
-- it (:augroup!) does not keep the next editor's buffer from its hooks. And the buffers set up
-- before keep theirs, which Vim's :augroup! leaves in place under the deleted group: the module
-- knows them by their ids, not by the group's name, so an older document still gets 'acwrite' back
-- after an unload (else its next :w would write the disk behind Eclipse), and its close still
-- takes them off.
t.test('after :augroup! of the plug-in\'s group, old and new document buffers keep working', function()
  t.setup()
  local old = t.document('First.txt', { 'x' })
  vim.cmd('silent! augroup! neovim4eclipse_document') -- W19: still in use; the autocommands stay
  local buf = t.document('Second.txt', { 'y' })
  t.ok(plugins_autocmds(buf) > 0, 'the new buffer: the write hook and the safety net')
  t.eq('acwrite', vim.bo[buf].buftype)
  -- The old one, unloaded by a plug-in: 'acwrite' again on the next loop.
  vim.cmd('bunload! ' .. old)
  local next_loop = false
  vim.schedule(function() next_loop = true end) -- after the unload's own scheduled clean-up
  t.wait_for("Neovim's next loop", function() return next_loop end)
  t.eq('acwrite', vim.bo[old].buftype, 'still a document')
  -- Its editor closed: none of its autocommands is left (all of them the plug-in's here,
  -- whatever their desc).
  local before = vim.api.nvim_get_autocmds({ buf = old })
  t.ok(#before >= 10, 'every hook, in the deleted group: ' .. #before)
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(old))
  t.eq({}, vim.api.nvim_get_autocmds({ buf = old }))
  t.eq(false, package.loaded['neovim4eclipse.document_buffer'].is_document(old))
end)

-- Without the module (a config removed it), a close still takes the hooks off, by the group's name,
-- and keeps the buffer as :bd does: the session's undo of a buffer it could not make a document's
-- one relies on it (DocumentBuffers.undoCreate).
t.test('closing a document buffer without the module clears its hooks by the group', function()
  t.setup()
  local buf = t.document('NoModule.txt', { 'x' })
  vim.cmd('enew')
  local module = package.loaded['neovim4eclipse.document_buffer']
  package.loaded['neovim4eclipse.document_buffer'] = nil
  local ok, err = pcall(t.run, 'CLOSE_DOCUMENT_BUFFER', tostring(buf))
  package.loaded['neovim4eclipse.document_buffer'] = module
  t.ok(ok, tostring(err))
  t.eq(0, plugins_autocmds(buf))
  t.eq(true, vim.api.nvim_buf_is_valid(buf), 'kept, with its number')
  t.eq(false, vim.api.nvim_buf_is_loaded(buf), 'unloaded')
  t.eq(false, vim.bo[buf].buflisted)
  t.eq('', vim.bo[buf].buftype)
end)

-- The same with the group deleted too (:augroup! keeps its autocommands, as --Deleted--): the close
-- finds them by their desc, which every hook has.
t.test('closing without the module, after :augroup!, still takes every hook off', function()
  t.setup()
  local buf = t.document('NoGroup.txt', { 'x' })
  vim.cmd('enew')
  local before = vim.api.nvim_get_autocmds({ buf = buf })
  t.ok(#before >= 10, 'every hook: ' .. #before)
  for _, a in ipairs(before) do
    t.ok(a.desc ~= nil and a.desc:find('^Eclipse ') ~= nil, 'a desc: ' .. vim.inspect(a.event))
  end
  vim.cmd('silent! augroup! neovim4eclipse_document')
  local module = package.loaded['neovim4eclipse.document_buffer']
  package.loaded['neovim4eclipse.document_buffer'] = nil
  local ok, err = pcall(t.run, 'CLOSE_DOCUMENT_BUFFER', tostring(buf))
  package.loaded['neovim4eclipse.document_buffer'] = module
  t.ok(ok, tostring(err))
  t.eq({}, vim.api.nvim_get_autocmds({ buf = buf }))
end)

-- Kept only for the read that follows the unload at once (:edit! does both in one command): a buffer
-- a plug-in unloaded (:bunload) and that is read later must not get text that may be stale by then.
t.test('a document buffer unloaded on its own and read later comes back empty, for Eclipse to fill', function()
  t.setup()
  local buf = t.document('Unloaded.txt', { 'from Eclipse' })
  vim.cmd('enew')
  vim.cmd('bunload! ' .. buf) -- !: the editor's unsaved changes live in Eclipse
  local next_loop = false
  vim.schedule(function() next_loop = true end) -- runs after the unload's own scheduled clean-up
  t.wait_for("Neovim's next loop", function() return next_loop end)
  t.forget()
  vim.cmd('buffer ' .. buf)
  t.eq({ { buf, false } }, t.sent('eclipse_reload'))
  t.eq({ '' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'neither the disk nor old text')
end)

-- Neovim's own :bdelete (a Lua plug-in, <Cmd>bd) unloads the buffer before Eclipse closes the editor:
-- the close then only unlists it. nvim_buf_delete with unload fails on a buffer that is not loaded.
t.test('closing a buffer Neovim deleted itself succeeds and keeps it, marks and last position too', function()
  t.setup()
  local buf, name = t.document('Deleted.txt', { '1', '2', '3' })
  vim.api.nvim_win_set_cursor(0, { 3, 0 })
  vim.api.nvim_buf_set_mark(buf, 'a', 2, 0, {})
  vim.cmd('enew')
  vim.cmd('bdelete! ' .. buf) -- !: its text is unsaved; the safety net tells Eclipse, which closes the editor
  t.forget()
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(buf))
  t.eq(true, vim.api.nvim_buf_is_valid(buf), 'kept')
  t.eq(false, vim.api.nvim_buf_is_loaded(buf), 'unloaded')
  t.eq(false, vim.bo[buf].buflisted, 'only :ls! shows it')
  t.eq('', vim.bo[buf].buftype, 'a normal file again')
  t.eq(0, plugins_autocmds(buf), 'no write hook, no safety net')
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'), 'BufUnload unloaded it with buftype \'\' (X5)')
  t.eq(3, vim.api.nvim_buf_get_mark(buf, '"')[1])
  local again = unpack(t.run('CREATE_DOCUMENT_BUFFER', name))
  t.eq(buf, again, 'the next editor gets the same buffer')
end)

-- The BufUnload hook unloads with 'buftype' '' to keep the marks; a document's buffer that stays
-- unloaded (a plug-in's :bunload, its editor still open) is an acwrite buffer again on the next loop.
t.test('a document buffer unloaded on its own is acwrite again on the next loop, its marks kept, quietly', function()
  t.setup()
  local buf = t.document('Bunload.txt', { '1', '2' })
  vim.api.nvim_buf_set_mark(buf, 'a', 2, 0, {})
  vim.cmd('enew')
  -- Another plug-in watching 'buftype' sees nothing of the switch to '' and back.
  local seen = {}
  local watcher = vim.api.nvim_create_autocmd('OptionSet', {
    pattern = 'buftype',
    callback = function() table.insert(seen, vim.v.option_new) end,
  })
  -- Removed whatever happens, so that a failure here leaves no watcher for the specs after it.
  local ok, err = pcall(function()
    vim.cmd('bunload! ' .. buf)
    local next_loop = false
    vim.schedule(function() next_loop = true end) -- after the hook's own scheduled clean-up
    t.wait_for("Neovim's next loop", function() return next_loop end)
  end)
  vim.api.nvim_del_autocmd(watcher)
  if not ok then
    error(err, 0)
  end
  t.eq('acwrite', vim.bo[buf].buftype)
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(buf, 'a'))
  t.eq({}, seen, 'no OptionSet for buftype')
  t.eq('', vim.o.eventignore, "'eventignore' is put back")
end)

-- :edit! unloads and reads the buffer in one command: BufUnload sets 'buftype' to '', BufReadCmd
-- 'acwrite' again. Neither fires OptionSet, since autocommands do not nest; the scheduled clean-up
-- after them is quiet too.
t.test(':edit! of a document fires no OptionSet for its buftype', function()
  t.setup()
  local buf = t.document('EditBang.txt', { 'one' })
  local seen = {}
  local watcher = vim.api.nvim_create_autocmd('OptionSet', {
    pattern = 'buftype',
    callback = function() table.insert(seen, vim.v.option_new) end,
  })
  local ok, err = pcall(function()
    vim.cmd('edit!')
    local next_loop = false
    vim.schedule(function() next_loop = true end)
    t.wait_for("Neovim's next loop", function() return next_loop end)
  end)
  vim.api.nvim_del_autocmd(watcher)
  if not ok then
    error(err, 0)
  end
  t.eq('acwrite', vim.bo[buf].buftype)
  t.eq({ 'one' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false))
  t.eq({}, seen, 'no OptionSet for buftype')
end)

t.test('closing a buffer that is gone does nothing', function()
  t.run('CLOSE_DOCUMENT_BUFFER', '999')
end)

-- RENAME_DOCUMENT_BUFFER: Eclipse moved the editor to another file (a rename, File > Save As); the
-- buffer takes the file's name and keeps its number, undo history and marks.
t.test('a renamed buffer keeps its number and its undo, and the BufFilePost check keeps the name', function()
  t.setup()
  local asked = eclipse()
  local buf, name = t.document('A.txt', { 'abc' })
  t.type('x')
  t.eq({ 'bc' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false))
  local new = vim.fs.dirname(name) .. '/B.txt'
  vim.v.errmsg = ''
  t.eq(true, t.run('RENAME_DOCUMENT_BUFFER', tostring(buf), new))
  t.same_file(new, vim.api.nvim_buf_get_name(buf))
  t.same_file(new, vim.b[buf].neovim4eclipse_file)
  t.wait_for('the old name\'s left-over buffer wiped', function() return vim.fn.bufexists(name) == 0 end)
  t.same_file(new, vim.api.nvim_buf_get_name(buf), 'not put back by the :file check')
  t.eq('', vim.v.errmsg, 'no :file message')
  t.eq(buf, vim.api.nvim_get_current_buf(), 'the same buffer')
  t.type('u')
  t.eq({ 'abc' }, vim.api.nvim_buf_get_lines(buf, 0, -1, false), 'u undoes the edit from before the rename')
  vim.cmd.write()
  t.eq({ { buf, '' } }, asked, ':w saves the editor\'s file, now B.txt')
end)

t.test('renaming a buffer to its own name, or one that is gone, does nothing and succeeds', function()
  t.setup()
  local buf, name = t.document('A.txt', { 'a' })
  t.eq(true, t.run('RENAME_DOCUMENT_BUFFER', tostring(buf), name))
  t.eq(name, vim.api.nvim_buf_get_name(buf))
  t.eq(true, t.run('RENAME_DOCUMENT_BUFFER', '999', name))
end)

t.test('a name a loaded buffer has is refused: the buffer keeps its name and file', function()
  t.setup()
  local buf, name = t.document('A.txt', { 'a' })
  local _, other = t.document('B.txt', { 'b' })
  t.eq(false, t.run('RENAME_DOCUMENT_BUFFER', tostring(buf), other))
  t.eq(name, vim.api.nvim_buf_get_name(buf))
  t.eq(name, vim.b[buf].neovim4eclipse_file)
end)

-- A listed buffer without a name that no editor shows (a plug-in's nvim_create_buf(true, false))
-- is one more buffer for :bufdo to visit, as in Neovim: the walk goes on to the documents after it.
t.test(':bufdo goes through a listed scratch buffer to the documents after it', function()
  t.setup()
  local a = t.document('A.txt', { 'a' })
  local scratch = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_set_current_buf(scratch) -- entered and left again, as Eclipse sends Neovim back
  vim.api.nvim_set_current_buf(a)
  local b = t.document('B.txt', { 'banana' })
  vim.api.nvim_set_current_buf(a)
  t.type(':bufdo %s/^/>/<CR>')
  t.eq({ '>a' }, vim.api.nvim_buf_get_lines(a, 0, -1, true))
  t.eq({ '>' }, vim.api.nvim_buf_get_lines(scratch, 0, -1, true))
  t.eq({ '>banana' }, vim.api.nvim_buf_get_lines(b, 0, -1, true), 'the walk reached B.txt')
end)

-- The check the harness runs after every test (t.unchecked_loads): a document buffer unloaded and
-- loaded again without its BufReadCmd (here under 'eventignore', as a quiet show of the buffer
-- would) holds the file's text from disk, not Eclipse's. The check names it, also when the unload
-- fired no BufUnload (:noautocmd); a buffer loaded through the hook, or one left unloaded, passes.
t.test('the check after every test finds a document buffer loaded again without Eclipse\'s text', function()
  t.setup()
  local quiet = t.document('Quiet.txt', { 'unsaved' })
  local hooked = t.document('Hooked.txt', { 'b' })
  local left = t.document('Left.txt', { 'c' })
  local silent = t.document('Silent.txt', { 'd' })
  vim.cmd('enew')
  vim.cmd('bunload! ' .. quiet .. ' ' .. hooked .. ' ' .. left)
  vim.cmd('noautocmd bunload! ' .. silent) -- no BufUnload: the check sees it all the same
  t.eq({}, t.unchecked_loads(), 'unloaded buffers break nothing: their next load runs BufReadCmd')

  vim.fn.bufload(hooked) -- with autocommands: BufReadCmd sends eclipse_reload
  vim.o.eventignore = 'all'
  vim.fn.bufload(quiet) -- no BufReadCmd: Neovim reads the file from disk
  vim.fn.bufload(silent)
  vim.o.eventignore = ''
  local found = t.unchecked_loads()
  t.eq(2, #found, vim.inspect(found))
  t.ok(found[1]:find('buffer ' .. quiet .. ' ', 1, true), found[1])
  t.ok(found[2]:find('buffer ' .. silent .. ' ', 1, true), found[2])

  -- An editor attaching (setup again, as CREATE_DOCUMENT_BUFFER's reuse of a buffer does) pushes
  -- Eclipse's text: the quiet load before it counts no more.
  t.run('DOCUMENT_BUFFER', tostring(quiet))
  found = t.unchecked_loads()
  t.eq(1, #found, vim.inspect(found))
  t.ok(found[1]:find('buffer ' .. silent .. ' ', 1, true), found[1])

  -- Unloaded again right after a load through the hook, in the same loop, then loaded quietly:
  -- the hook's load is watched at once (not only on Neovim's next loop), so this unload counts.
  vim.cmd('bunload! ' .. hooked)
  vim.fn.bufload(hooked) -- through BufReadCmd
  vim.cmd('bunload! ' .. hooked)
  vim.o.eventignore = 'all'
  vim.fn.bufload(hooked)
  vim.o.eventignore = ''
  found = t.unchecked_loads()
  t.eq(2, #found, vim.inspect(found))
  t.ok(found[1]:find('buffer ' .. hooked .. ' ', 1, true), found[1])
  t.loads_unchecked('this test breaks the rule on purpose, to see the check find it')
end)

-- Each `line` runs on one command line, so before the write's clean-up.
for _, case in ipairs({
  { 'vimgrep after the write', 'w! qb.txt | vimgrep /foo/j q*.txt' },
  { 'lvimgrep after the write', 'w! qb.txt | lvimgrep /foo/j q*.txt' },
  { 'vimgrep before the write', 'vimgrep /foo/j q*.txt | w! qb.txt' },
  { 'an older list', 'w! qb.txt | vimgrep /foo/j q*.txt | cgetexpr []' },
  { ':badd', 'w! qb.txt | badd qb.txt' },
  { ':badd before the write', 'badd qb.txt | w! qb.txt' },
  { ':badd before a write of lines', 'badd qb.txt | 1w! qb.txt' },
  { ':badd before an appending write', 'badd qb.txt | w! >> qb.txt' },
  { 'a script\'s list before the write', "call setqflist([{'filename': 'qb.txt', 'lnum': 1}]) | w! qb.txt" },
}) do
  local what, line = case[1], case[2]
  t.test('a write keeps the buffer it left behind when it is in use: ' .. what, function()
    t.setup()
    t.document('A.txt', { 'a' })
    t.answer('eclipse_write', function() return { '', '', '' } end)
    local dir = vim.fn.tempname()
    vim.fn.mkdir(dir, 'p')
    for _, name in ipairs({ 'qa.txt', 'qb.txt', 'qc.txt' }) do
      vim.fn.writefile({ 'foo' }, dir .. '/' .. name)
    end
    vim.cmd('lcd ' .. vim.fn.fnameescape(dir))
    vim.cmd(line)
    local used = vim.fn.bufnr('^qb.txt$')
    t.ok(used > 0, 'a buffer for qb.txt')
    local looped = false
    vim.schedule(function() looped = true end)
    t.wait_for('the write\'s clean-up', function() return looped end)
    t.ok(vim.api.nvim_buf_is_valid(used), 'qb.txt keeps its buffer')
  end)
end

t.test('a write over a file the quickfix list has keeps that file\'s buffer', function()
  t.setup()
  t.document('A.txt', { 'a' })
  t.answer('eclipse_write', function() return { '', '', '' } end)
  local other = vim.fn.tempname() .. '-qb.txt'
  vim.fn.writefile({ 'foo' }, other)
  vim.fn.setqflist({ { filename = other, lnum = 1, text = 'foo' } })
  local listed = vim.fn.getqflist()[1].bufnr
  local looped = false
  vim.schedule(function() looped = true end)
  t.wait_for('the list made on an earlier loop', function() return looped end)
  vim.cmd('write! ' .. vim.fn.fnameescape(other))
  looped = false
  vim.schedule(function() looped = true end)
  t.wait_for('the write\'s clean-up', function() return looped end)
  t.ok(vim.api.nvim_buf_is_valid(listed), 'the list still points to a buffer')
  vim.cmd('cfirst')
  t.same_file(other, vim.api.nvim_buf_get_name(0))
end)
