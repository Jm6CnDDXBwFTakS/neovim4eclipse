-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- LuaScripts.PROJECT_FILES: Neovim never reads a file of an open Eclipse project by itself, so no
-- filetype plug-in, FileType autocommand or language server runs for it (docs/design/
-- BUFFER_NUMBERS.md, 2.3). Eclipse's side (opening the file's editor when Neovim enters such a
-- buffer) is in the UI tests (TwoEditorsEndToEndTest); the folders Eclipse sends are ProjectFoldersTest.

local t = ...

--- A project folder with files, the module installed and told about it. Returns the folder.
local function project()
  vim.cmd('filetype plugin indent on') -- as in a normal Neovim: what the hook must keep away
  t.setup()
  t.run('PROJECT_FILES')
  local dir = vim.fs.normalize(vim.uv.fs_realpath(vim.fn.tempname()) or vim.fn.tempname())
  local root = vim.fs.joinpath(vim.fn.fnamemodify(dir, ':h'), vim.fn.fnamemodify(dir, ':t') .. '-app')
  vim.fn.mkdir(vim.fs.joinpath(root, 'src'), 'p')
  vim.fn.writefile({ 'see B.java' }, vim.fs.joinpath(root, 'src', 'A.java'))
  vim.fn.writefile({ 'class B {', '\tint x;', '}' }, vim.fs.joinpath(root, 'src', 'B.java'))
  t.run('SET_PROJECT_FOLDERS', { root })
  return root
end

--- Records Neovim's own read events from now on; returns the list.
local function reads()
  local seen = {}
  vim.api.nvim_create_autocmd({ 'BufReadPre', 'BufReadPost', 'FileType' }, { callback = function(ev)
    seen[#seen + 1] = ev.event .. ':' .. vim.fn.fnamemodify(ev.file, ':t')
  end })
  return seen
end

local function file(root, ...)
  return vim.fs.joinpath(root, ...)
end

t.test('gf into a project file: read without filetype, undo step or swap file; its name goes with BufEnter', function()
  local root = project()
  local seen = reads()
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  t.forget()
  vim.api.nvim_win_set_cursor(0, { 1, 5 })
  t.type('gf')
  local b = vim.api.nvim_get_current_buf()
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(b, 0, -1, false))
  t.eq({}, seen, 'no BufReadPre, BufReadPost or FileType')
  t.eq('', vim.bo[b].filetype)
  t.eq(false, vim.bo[b].swapfile)
  t.eq(false, vim.bo[b].modified)
  t.eq(0, vim.fn.undotree(b).seq_last, 'nothing to undo')
  local entered = t.sent('eclipse_buf_enter')
  t.eq(b, entered[#entered][1])
  t.eq(vim.api.nvim_buf_get_name(b), entered[#entered][4], 'the file, for Eclipse to open its editor')
end)

-- A modeline may set global options, 'isfname' among them: with ` and the space in it, Ctrl-X
-- Ctrl-F in any buffer takes a line's `...` for a file name and runs it in the shell. So no
-- modeline of a file the hook reads applies, as none of a document Eclipse opens does.
t.test('a modeline in a file the hook reads does not apply', function()
  local root = project()
  vim.o.modeline = true
  local isfname = vim.o.isfname
  vim.fn.writefile({ '// vim: set isfname+=`,32 tabstop=3 :', 'class B {}' }, file(root, 'src', 'B.java'))
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  vim.api.nvim_win_set_cursor(0, { 1, 5 })
  t.type('gf')
  t.eq('// vim: set isfname+=`,32 tabstop=3 :', vim.api.nvim_buf_get_lines(0, 0, 1, false)[1], 'the file was read')
  t.eq(isfname, vim.o.isfname, "'isfname' is as it was")
  t.ok(vim.bo.tabstop ~= 3, "nor did 'tabstop' change")
  t.eq(false, vim.bo.modeline)
end)

-- PROJECT_FILES finds PATHS in package.loaded, as the session sent it first: without it, the install
-- fails at once, rather than leaving a read hook that fails on every file (and Neovim reading the
-- disk itself), or require searching the runtimepath for it.
t.test('the project files module is not installed without PATHS sent first', function()
  local paths, files = package.loaded['neovim4eclipse.paths'], package.loaded['neovim4eclipse.project_files']
  package.loaded['neovim4eclipse.paths'], package.loaded['neovim4eclipse.project_files'] = nil, nil
  local ok, err = pcall(t.run, 'PROJECT_FILES')
  local installed = package.loaded['neovim4eclipse.project_files']
  package.loaded['neovim4eclipse.paths'], package.loaded['neovim4eclipse.project_files'] = paths, files
  t.ok(not ok and tostring(err):find('LuaScripts.PATHS', 1, true) ~= nil, tostring(err))
  t.eq(nil, installed)
end)

-- A cloned repository may hold a file whose name has a line break (legal on Linux and macOS). Built
-- into the hook's :read, the rest of the name ran as a command of its own: the attack needed only
-- a second file named like the first line plus a backslash, so the :read before it succeeded
-- (0.2.1 security review). Now such a file is not read at all.
t.test('a file name with a line break is not read, and nothing in it runs', function()
  if vim.fn.has('win32') == 1 then
    t.skip('Windows names cannot hold a line break')
  end
  local root = project()
  vim.g.pwned = nil
  local decoy = file(root, 'src', 'x\\')
  local evil = file(root, 'src', 'x\nlua=vim.g.pwned=1')
  vim.fn.writefile({ 'decoy' }, decoy)
  vim.fn.writefile({ 'evil' }, evil)
  local b = vim.fn.bufadd(evil)
  vim.api.nvim_set_current_buf(b)
  vim.cmd('silent! edit') -- loads it: the hook's BufReadCmd runs
  t.eq(nil, vim.g.pwned, 'the Lua in the name did not run')
  t.eq({ '' }, vim.api.nvim_buf_get_lines(b, 0, -1, false), 'not read')
  t.ok(vim.fn.execute('messages'):find('line break', 1, true), 'it says why')
end)

-- :vimgrep makes the buffers of the files it matched while it searches, without BufNew, and its
-- jump into one fires only BufAdd before the read (Neovim 0.12.6). Found on macOS 2026-10-30: the
-- buffers had no hook, and Eclipse opened no editor. The search reads each file through the hook's
-- read too (project_files.lua, ":vimgrep's search"), so no BufReadPre, BufReadPost or filetype
-- detection runs, and the first match stays loaded from that read (without a swap file: the search
-- makes none). Neovim then fires FileType for it, with no filetype, which no filetype plug-in or
-- language server answers. A later jump (:cnext) is read by the hook. Both go to Eclipse to open
-- their editors.
t.test(':vimgrep and :cnext into project files: Eclipse gets each file; :cnext reads by the hook', function()
  local root = project()
  vim.o.updatecount = 200 -- nvim -l starts with swap files off (0), a normal Neovim with 200
  vim.o.directory = vim.fn.tempname() .. '//'
  vim.fn.mkdir(vim.o.directory, 'p')
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  vim.cmd.lcd(vim.fn.fnameescape(root))
  vim.cmd.bwipeout() -- start with no buffer of either file, as after a fresh start
  t.forget()
  local searched = reads()
  vim.cmd('silent vimgrep /B/ src/*.java')
  local a = vim.api.nvim_get_current_buf()
  t.same_file(file(root, 'src', 'A.java'), vim.api.nvim_buf_get_name(a))
  t.eq({ 'FileType:A.java' }, searched, 'no BufReadPre or BufReadPost; FileType only for the kept first match')
  t.eq('', vim.bo[a].filetype, 'no filetype detected, so none for a language server to attach to')
  t.eq(false, vim.bo[a].swapfile, 'the first match, loaded by the search: no swap file')
  t.eq({}, vim.fn.glob(vim.o.directory .. '*', true, true), 'the search\'s swap file is gone')
  local entered = t.sent('eclipse_buf_enter')
  t.eq(vim.api.nvim_buf_get_name(a), entered[#entered][4], 'the first match\'s file, for Eclipse to open its editor')

  local seen = reads()
  vim.cmd('silent cnext')
  local b = vim.api.nvim_get_current_buf()
  t.same_file(file(root, 'src', 'B.java'), vim.api.nvim_buf_get_name(b))
  t.eq({}, seen, ':cnext: read by the hook, no BufReadPre, BufReadPost or FileType')
  t.eq('', vim.bo[b].filetype)
  entered = t.sent('eclipse_buf_enter')
  t.eq(vim.api.nvim_buf_get_name(b), entered[#entered][4], 'its file, for Eclipse to open its editor')
end)

-- Where no swap file can be made (E303; on Windows, the UI tests' long paths), :vimgrep stopped at a
-- prompt for each file it searched (found 2026-10-30). Its search now makes none, so it runs through;
-- here, from Lua, E303 would be an error. A regular file as 'directory' cannot hold swap files on
-- any system.
t.test(':vimgrep runs through where no swap file can be made, and \'swapfile\' comes back', function()
  local root = project()
  vim.o.updatecount = 200 -- nvim -l starts with swap files off (0), a normal Neovim with 200
  local not_a_folder = vim.fn.tempname()
  vim.fn.writefile({}, not_a_folder)
  vim.o.directory = not_a_folder .. '//'
  vim.o.swapfile = true
  vim.cmd.lcd(vim.fn.fnameescape(root))
  vim.cmd('silent vimgrep /B/ src/*.java')
  t.eq(2, #vim.fn.getqflist(), 'both matches')
  t.eq('n', vim.api.nvim_get_mode().mode, 'no prompt')
  t.same_file(file(root, 'src', 'A.java'), vim.api.nvim_buf_get_name(0))
  t.eq(false, vim.bo.swapfile, 'the first match has none')
  t.eq(true, vim.go.swapfile, 'the global value is back')
end)

-- BufAdd checks a buffer only when BufNew did not, under the same name: the check reads the disk
-- (is_help looks for a doc folder's tags file), and :vimgrep makes many buffers at once
-- (docs/design/DIAGNOSTICS.md, Q-E1).
t.test(':badd checks the new buffer once, not again on BufAdd', function()
  local root = project()
  local files = package.loaded['neovim4eclipse.project_files']
  local reads_, calls = files.eclipse_reads, 0
  files.eclipse_reads = function(...)
    calls = calls + 1
    return reads_(...)
  end
  local ok, err = pcall(vim.cmd.badd, vim.fn.fnameescape(file(root, 'src', 'B.java')))
  files.eclipse_reads = reads_
  assert(ok, err)
  t.eq(1, calls)
  t.ok(files.file_of(vim.fn.bufnr(file(root, 'src', 'B.java'))) ~= '', 'hooked')
end)

t.test('a file outside the projects is read by the hook too, and its name goes with BufEnter', function()
  local root = project()
  local sibling = root .. '2' -- a folder whose name starts as the project's
  vim.fn.mkdir(sibling, 'p')
  vim.fn.writefile({ 'class C {}' }, file(sibling, 'C.java'))
  local seen = reads()
  vim.cmd.edit(vim.fn.fnameescape(file(sibling, 'C.java')))
  t.eq({ 'class C {}' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  t.eq({}, seen, 'no filetype plug-in or language server: Eclipse opens its editor')
  local b = vim.api.nvim_get_current_buf()
  t.eq(vim.api.nvim_buf_get_name(b), package.loaded['neovim4eclipse.project_files'].file_of(b))
  local entered = t.sent('eclipse_buf_enter')
  t.eq(vim.api.nvim_buf_get_name(b), entered[#entered][4])
end)

t.test('a help page and a plug-in\'s buffer with a scheme are Neovim\'s', function()
  project()
  local files = package.loaded['neovim4eclipse.project_files']
  vim.cmd('help help')
  t.eq('help', vim.bo.buftype)
  t.ok(vim.api.nvim_buf_line_count(0) > 10, 'Neovim read the help file itself')
  t.eq('', files.file_of(vim.api.nvim_get_current_buf()))
  t.eq(true, files.is_help(vim.api.nvim_buf_get_name(0)))
  local entered = t.sent('eclipse_buf_enter')
  t.eq('', entered[#entered][4])
  local scheme = vim.api.nvim_create_buf(true, false)
  vim.api.nvim_buf_set_name(scheme, 'fugitive:///repo/.git//0/a.txt')
  t.eq(false, files.eclipse_reads(vim.api.nvim_buf_get_name(scheme)))
  t.eq(true, files.eclipse_reads('/etc/hosts'))
  t.eq(true, files.eclipse_reads('C:\\Users\\you\\a.txt'))
  t.eq(true, files.eclipse_reads('C:/Users/you/a.txt'))
  t.eq(true, files.eclipse_reads('\\\\server\\share\\a.txt'))
  t.eq(false, files.eclipse_reads(''))
end)

t.test('a project\'s own doc/*.txt beside doc/tags (a Vim plug-in\'s repository) is the project\'s', function()
  local root = project()
  vim.fn.mkdir(file(root, 'doc'), 'p')
  vim.fn.writefile({ '*myplugin.txt*  For Vim', '' }, file(root, 'doc', 'myplugin.txt'))
  vim.fn.writefile({ 'myplugin.txt\tmyplugin.txt\t/*myplugin.txt*' }, file(root, 'doc', 'tags'))
  local files = package.loaded['neovim4eclipse.project_files']
  t.eq(true, files.is_help(file(root, 'doc', 'myplugin.txt')), 'it looks like help')
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'doc', 'myplugin.txt')))
  local b = vim.api.nvim_get_current_buf()
  t.eq('', vim.bo[b].filetype, 'read by the hook, not as help')
  t.eq(vim.api.nvim_buf_get_name(b), files.file_of(b), 'Eclipse opens its editor')
end)

t.test('a file reached through a link to the project is the project\'s', function()
  local root = project()
  local link = root .. '-link'
  -- On Windows a symbolic link needs developer mode or admin rights (EPERM without them); a
  -- junction, the folder link Windows users usually make (mklink /J), needs neither.
  assert(vim.uv.fs_symlink(root, link, vim.fn.has('win32') == 1 and { junction = true } or nil))
  vim.cmd.edit(vim.fn.fnameescape(file(link, 'src', 'B.java')))
  t.eq('', vim.bo.filetype)
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
end)

t.test('a buffer made before the folders came has the hook, and keeps it when its project closes', function()
  vim.cmd('filetype plugin indent on')
  t.setup()
  t.run('PROJECT_FILES')
  local root = vim.fn.tempname()
  vim.fn.mkdir(root, 'p')
  local f = file(root, 'B.java')
  vim.fn.writefile({ 'class B {}' }, f)
  local early = vim.fn.bufadd(f)
  local files = package.loaded['neovim4eclipse.project_files']
  t.eq(vim.api.nvim_buf_get_name(early), files.file_of(early))
  t.run('SET_PROJECT_FOLDERS', { root })
  vim.fn.bufload(early)
  t.eq('', vim.bo[early].filetype, 'read by the hook')
  t.run('SET_PROJECT_FOLDERS', {}) -- the project was closed: a file outside the projects now
  t.eq(vim.api.nvim_buf_get_name(early), files.file_of(early))
end)

t.test('a closed document\'s buffer is read by the hook: its number, marks and last place stay', function()
  local root = project()
  local made = t.run('CREATE_DOCUMENT_BUFFER', file(root, 'src', 'B.java'))
  local b = made[1]
  vim.api.nvim_win_set_buf(0, b)
  t.run('DOCUMENT_BUFFER', tostring(b))
  t.run('LOAD_WITHOUT_UNDO', { 'class B {', '\tint x;', '}' })
  vim.api.nvim_buf_set_mark(b, 'a', 2, 0, {})
  vim.api.nvim_win_set_cursor(0, { 3, 0 })
  local other = vim.api.nvim_create_buf(true, true)
  vim.api.nvim_win_set_buf(0, other)
  t.run('CLOSE_DOCUMENT_BUFFER', tostring(b))
  local seen = reads()
  vim.cmd('buffer ' .. b)
  t.eq(b, vim.api.nvim_get_current_buf())
  t.eq({}, seen)
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(b, 0, -1, false))
  t.eq({ 2, 0 }, vim.api.nvim_buf_get_mark(b, 'a'))
  t.eq(3, vim.api.nvim_win_get_cursor(0)[1], "the cursor on '\"")
end)

t.test('a document reloaded by a script\'s :edit! keeps its text; loaded empty, Eclipse\'s reload fills it', function()
  local root = project()
  local path = file(root, 'src', 'B.java')
  local made = t.run('CREATE_DOCUMENT_BUFFER', path)
  local b = made[1]
  vim.api.nvim_win_set_buf(0, b)
  t.run('DOCUMENT_BUFFER', tostring(b))
  t.run('LOAD_WITHOUT_UNDO', { 'unsaved in Eclipse' })
  vim.api.nvim_buf_set_mark(b, 'a', 1, 0, {})
  t.forget()
  vim.cmd('edit!')
  t.eq({ { b, true } }, t.sent('eclipse_reload'), 'once: the project hook leaves it to the document')
  t.eq({ 'unsaved in Eclipse' }, vim.api.nvim_buf_get_lines(b, 0, -1, false), 'the disk is not read')
  -- RELOAD_DOCUMENT_BUFFER, for a buffer Neovim loaded empty (see document_buffer_spec):
  vim.api.nvim_buf_set_lines(b, 0, -1, false, { '' })
  local other = vim.api.nvim_create_buf(true, true)
  vim.api.nvim_win_set_buf(0, other) -- the reload works on a buffer that is not the current one
  t.run('RELOAD_DOCUMENT_BUFFER', tostring(b), { 'unsaved in Eclipse', 'two' })
  t.eq({ 'unsaved in Eclipse', 'two' }, vim.api.nvim_buf_get_lines(b, 0, -1, false))
  t.eq(false, vim.bo[b].modified)
  t.eq(other, vim.api.nvim_get_current_buf())
  vim.api.nvim_win_set_buf(0, b)
  t.type('u')
  t.eq({ 'unsaved in Eclipse', 'two' }, vim.api.nvim_buf_get_lines(b, 0, -1, false), 'no undo step')
  t.run('RELOAD_DOCUMENT_BUFFER', '9999', { 'x' }) -- a buffer that is gone: nothing
end)

t.test('a stale swap file does not stop the read at E325', function()
  local root = project()
  local path = file(root, 'src', 'B.java')
  -- A swap file as an earlier Neovim that crashed would leave it: made (by Neovim's own read, the
  -- project off for a moment), kept aside, put back.
  vim.o.updatecount = 200 -- nvim -l starts with swap files off (0), a normal Neovim with 200
  vim.o.directory = vim.fn.tempname() .. '//'
  vim.fn.mkdir(vim.o.directory, 'p')
  local probe = vim.fn.bufadd(path)
  vim.api.nvim_clear_autocmds({ group = 'neovim4eclipse_projects', buf = probe }) -- Neovim's own read
  vim.bo[probe].swapfile = true
  vim.fn.bufload(probe)
  vim.api.nvim_buf_call(probe, function() vim.cmd('silent! noautocmd normal! ix') vim.cmd('preserve') end)
  local swap = vim.fn.swapname(probe)
  t.ok(swap ~= '' and vim.fn.filereadable(swap) == 1, 'a swap file was made')
  assert(vim.uv.fs_copyfile(swap, swap .. '.keep'))
  vim.api.nvim_buf_delete(probe, { force = true })
  assert(vim.uv.fs_rename(swap .. '.keep', swap))
  vim.cmd.edit(vim.fn.fnameescape(path))
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  t.eq('n', vim.api.nvim_get_mode().mode, 'no question asked')
end)

t.test('a missing file stays empty, and encodings and line endings are decoded as Neovim does', function()
  local root = project()
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'gone.txt')))
  t.eq({ '' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  local function raw(name, bytes)
    local f = assert(io.open(file(root, name), 'wb'))
    f:write(bytes)
    f:close()
    return file(root, name)
  end
  vim.cmd.edit(vim.fn.fnameescape(raw('crlf.txt', 'one\r\ntwo\r\n')))
  t.eq({ 'one', 'two' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  t.eq('dos', vim.bo.fileformat)
  vim.cmd.edit(vim.fn.fnameescape(raw('latin1.txt', 'caf\233\n')))
  t.eq({ 'café' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
end)

t.test('bufload() of a project file (a picker\'s preview) is read by the hook too', function()
  local root = project()
  local seen = reads()
  local p = vim.fn.bufadd(file(root, 'src', 'B.java'))
  vim.fn.bufload(p)
  t.eq({}, seen)
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(p, 0, -1, false))
end)

t.test('a file another BufReadCmd reads (zip.lua browsing an archive) is left to it', function()
  local root = project()
  -- As Neovim's zip.lua does for *.zip: its own reader, defined before the plug-in's, read-only.
  vim.api.nvim_create_autocmd('BufReadCmd', { pattern = '*.archive', callback = function(ev)
    vim.api.nvim_buf_set_lines(ev.buf, 0, -1, false, { '" Browsing', 'inner.txt' })
    vim.bo[ev.buf].modifiable = false
  end })
  vim.fn.writefile({ 'raw bytes' }, file(root, 'x.archive'))
  vim.cmd('messages clear')
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'x.archive')))
  t.eq({ '" Browsing', 'inner.txt' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  t.eq('', vim.fn.execute('messages'):gsub('^%s+', ''), 'no E21')
end)

-- A cloned repository can hold a link to anything: a read of a pipe or of /dev/zero never ends, and
-- the hook's read hung Neovim, for every way into the file (gf, :b, a picker's bufload). The child
-- is a Neovim of its own, so that one that hangs fails its test instead of stopping them all.
local ENDLESS = {
  { 'a pipe', function(path)
    return vim.system({ 'mkfifo', path }):wait().code == 0
  end },
  -- Not readable: the hook's check of the file comes before its check of readability, else such a
  -- pipe went unchecked and Neovim watched it.
  { 'a pipe nobody may read', function(path)
    return vim.system({ 'mkfifo', '-m', '000', path }):wait().code == 0
  end },
  { 'a link to a pipe', function(path)
    return vim.system({ 'mkfifo', path .. '.pipe' }):wait().code == 0 and vim.uv.fs_symlink(path .. '.pipe', path)
  end },
  -- What a Git repository can hold by itself, since Git stores links, not pipes: a link to a pipe
  -- Neovim has open. Here its standard input (child_neovim); under Eclipse, where that is /dev/null,
  -- the pipe it talks to Eclipse through, such as /dev/fd/4.
  { 'a link to /dev/stdin', function(path)
    return vim.uv.fs_stat('/dev/stdin') and vim.uv.fs_symlink('/dev/stdin', path)
  end },
  { 'a link to /dev/zero', function(path)
    return vim.uv.fs_stat('/dev/zero') and vim.uv.fs_symlink('/dev/zero', path)
  end },
  { "a link to a kernel file, which looks regular", function(path)
    return vim.uv.fs_stat('/proc/self/pagemap') and vim.uv.fs_symlink('/proc/self/pagemap', path)
  end },
  { 'a file in a folder linked to /proc/self', function(path)
    return vim.uv.fs_stat('/proc/self/pagemap') and vim.uv.fs_symlink('/proc/self', path .. '.d')
        and path .. '.d/pagemap'
  end },
}
for _, kind in ipairs(ENDLESS) do
  t.test('the hook does not read ' .. kind[1], function()
    if vim.fn.has('win32') == 1 then
      t.skip('Windows has no such files')
    end
    local root = project()
    local path = file(root, 'endless.txt')
    local made = kind[2](path)
    if not made then
      t.skip('this system cannot make ' .. kind[1])
    end
    path = type(made) == 'string' and made or path
    vim.env.ENDLESS = path
    t.child_neovim([[
      vim.cmd('buffer ' .. vim.fn.bufadd(vim.env.ENDLESS))
      assert(vim.deep_equal({ '' }, vim.api.nvim_buf_get_lines(0, 0, -1, false)), 'nothing was read')
      -- Neovim's file watcher would open it on macOS, where opening a pipe waits forever.
      assert(vim.bo.autoread == false and vim.go.autoread, 'not watched, this buffer only')
      -- On macOS a watch of its own pipe ends Neovim once its event loop runs: a timer that fires
      -- proves it ran. On Linux the watch opens nothing; the assertion above is the check there.
      local fired = false
      vim.uv.new_timer():start(1, 0, function() fired = true end)
      assert(vim.wait(tonumber(vim.env.TEST_WAIT_MS) or 15000, function() return fired end), 'the event loop runs')
    ]])
  end)
end

t.test('a refused file that is an ordinary one by now is read, with the global autoread again', function()
  if vim.fn.has('win32') == 1 then
    t.skip('Windows has no pipes among its files')
  end
  local path = file(project(), 'replaced.txt')
  t.eq(0, vim.system({ 'mkfifo', path }):wait().code)
  vim.env.ENDLESS = path
  t.child_neovim([[
    vim.cmd('buffer ' .. vim.fn.bufadd(vim.env.ENDLESS))
    assert(vim.bo.autoread == false, 'refused')
    vim.cmd('edit')
    assert(vim.bo.autoread == false, 'refused again')
    assert(os.remove(vim.env.ENDLESS))
    vim.fn.writefile({ 'text' }, vim.env.ENDLESS)
    vim.cmd('edit')
    assert(vim.deep_equal({ 'text' }, vim.api.nvim_buf_get_lines(0, 0, -1, false)), 'read')
    assert(vim.bo.autoread == nil and vim.go.autoread, 'no local value left')
  ]])
end)

--- The search's global BufReadCmd (project_files.lua, ":vimgrep's search"), where one is there.
local function search_reads()
  local found = {}
  for _, au in ipairs(vim.api.nvim_get_autocmds({ group = 'neovim4eclipse_projects', event = 'BufReadCmd' })) do
    if not au.buflocal and au.pattern == '*' then
      found[#found + 1] = au
    end
  end
  return found
end

-- :vimgrep opened each file it searched itself, before any autocommand but a BufReadCmd could look:
-- over a pipe, or a link to Neovim's own pipe from Eclipse (/dev/fd/10 on Linux), it never ended,
-- in plain Neovim too. Its search now reads through the hook's read, which skips a file whose read
-- may never end. In a child Neovim, as above, whose standard input is a pipe nothing writes to.
for _, kind in ipairs(ENDLESS) do
  t.test(':vimgrep skips ' .. kind[1] .. ' and searches the files after it', function()
    if vim.fn.has('win32') == 1 then
      t.skip('Windows has no such files')
    end
    local root = project()
    local path = file(root, 'endless.txt')
    local made = kind[2](path)
    if not made then
      t.skip('this system cannot make ' .. kind[1])
    end
    vim.env.ENDLESS = type(made) == 'string' and made or path
    vim.env.ORDINARY = file(root, 'src', 'A.java')
    t.child_neovim([[
      vim.cmd('silent! vimgrep /see/j ' .. vim.fn.fnameescape(vim.env.ENDLESS) .. ' '
        .. vim.fn.fnameescape(vim.env.ORDINARY))
      local found = vim.fn.getqflist()
      assert(#found == 1 and found[1].text == 'see B.java', 'the ordinary file was searched: ' .. vim.inspect(found))
      for _, au in ipairs(vim.api.nvim_get_autocmds({ group = 'neovim4eclipse_projects', event = 'BufReadCmd' })) do
        assert(au.buflocal or au.pattern ~= '*', 'the search\'s read ends with the search')
      end
    ]])
  end)
end

-- :grep is the same search where 'grepprg' is "internal", and got the same read.
t.test(':grep with \'grepprg\' internal skips a pipe as :vimgrep does', function()
  if vim.fn.has('win32') == 1 then
    t.skip('Windows has no pipes among its files')
  end
  local root = project()
  local pipe = file(root, 'endless.txt')
  t.eq(0, vim.system({ 'mkfifo', pipe }):wait().code)
  vim.env.ENDLESS = pipe
  vim.env.ORDINARY = file(root, 'src', 'A.java')
  t.child_neovim([[
    vim.o.grepprg = 'internal'
    vim.cmd('silent! grep /see/j ' .. vim.fn.fnameescape(vim.env.ENDLESS) .. ' ' .. vim.fn.fnameescape(vim.env.ORDINARY))
    local found = vim.fn.getqflist()
    assert(#found == 1 and found[1].text == 'see B.java', 'the ordinary file was searched: ' .. vim.inspect(found))
  ]])
end)

-- The search's read is `nested` (for :read's events), so options it set with vim.bo fired
-- OptionSet: a user's OptionSet ran four times for every file searched.
t.test('the search\'s read fires no OptionSet', function()
  local root = project()
  local set = {}
  vim.api.nvim_create_autocmd('OptionSet', { callback = function(ev)
    set[#set + 1] = ev.match
  end })
  vim.cmd('silent vimgrep /class/j ' .. vim.fn.fnameescape(file(root, 'src', 'B.java')))
  t.eq(1, #vim.fn.getqflist(), 'searched')
  t.eq({}, set)
end)

-- An unloaded buffer keeps its 'filetype', and Neovim fires FileType for it when it is loaded
-- again, after the hook's read: so the hook clears it first, without autocommands.
t.test('a project file loaded again has no filetype it had before, and no FileType', function()
  local root = project()
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'B.java')))
  local b = vim.api.nvim_get_current_buf()
  vim.cmd('noautocmd setlocal filetype=java') -- as :setf java would, unheard here
  vim.cmd.enew()
  vim.cmd('bunload ' .. b)
  local seen = reads()
  vim.cmd('buffer ' .. b)
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(b, 0, -1, false))
  t.eq('', vim.bo[b].filetype)
  t.eq({}, seen, 'no FileType java')
end)

-- A FileReadPost of the user's that leaves the buffer 'nomodifiable' stopped the read's removal of
-- its empty first line (E21), and then its restoring of options. The read removes the line all
-- the same, so the matches are on their lines, and puts its options back: the buffer it keeps
-- (the first match) has its undo history, is not marked changed, and stays 'nomodifiable'.
t.test('the search\'s read puts its options back when a FileReadPost made the buffer unmodifiable', function()
  local root = project()
  local mine = vim.api.nvim_create_augroup('spec_locks_buffer', {})
  vim.api.nvim_create_autocmd('FileReadPost', { group = mine, pattern = '*.java', command = 'setlocal nomodifiable' })
  pcall(vim.cmd, 'silent vimgrep /class/ ' .. vim.fn.fnameescape(file(root, 'src', 'B.java')))
  vim.api.nvim_del_augroup_by_id(mine)
  local b = vim.fn.bufnr(file(root, 'src', 'B.java'))
  t.ok(b > 0 and vim.api.nvim_buf_is_loaded(b), 'the first match is kept')
  t.eq(vim.go.undolevels, vim.api.nvim_buf_call(b, function()
    return vim.o.undolevels
  end), "'undolevels' as before the read, not -1")
  t.eq(false, vim.bo[b].modified)
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(b, 0, -1, false), 'no empty first line')
  t.eq(1, vim.fn.getqflist()[1].lnum, 'the match on its own line')
  t.eq(false, vim.bo[b].modifiable, 'as the FileReadPost left it')
end)

-- A link beside a doc/tags looks like a help page, which Neovim reads itself: one to a file that
-- never ends hung Neovim, though the hook refuses it elsewhere. It gets the hook, which refuses it.
local HELP_ENDLESS = {
  { 'a pipe', function(path)
    local pipe = vim.fn.tempname()
    return vim.system({ 'mkfifo', pipe }):wait().code == 0 and vim.uv.fs_symlink(pipe, path)
  end },
  { 'a kernel file', function(path)
    return vim.uv.fs_stat('/proc/self/pagemap') and vim.uv.fs_symlink('/proc/self/pagemap', path)
  end },
}
for _, kind in ipairs(HELP_ENDLESS) do
  t.test('a help-looking link to ' .. kind[1] .. ' is refused, not read by Neovim', function()
    if vim.fn.has('win32') == 1 then
      t.skip('Windows has no such files')
    end
    local doc = vim.fn.tempname() .. '-plugin/doc'
    vim.fn.mkdir(doc, 'p')
    vim.fn.writefile({ 'x.txt\tx.txt\t/*x*' }, doc .. '/tags')
    local path = doc .. '/x.txt'
    if not kind[2](path) then
      t.skip('this system cannot make ' .. kind[1])
    end
    vim.env.ENDLESS = path
    t.child_neovim([[
      vim.cmd('buffer ' .. vim.fn.bufadd(vim.env.ENDLESS))
      assert(vim.deep_equal({ '' }, vim.api.nvim_buf_get_lines(0, 0, -1, false)), 'nothing was read')
      assert(vim.bo.autoread == false, 'not watched')
    ]])
  end)
end

-- The search's read lets :read's own events run (FileReadPre, FileReadPost), so a reader of
-- compressed files still decodes them for the search, as Neovim's gzip plug-in does: before, the
-- search read them with Neovim's own read. Neovim's decoding of line endings stays (`++edit`).
t.test(':vimgrep searches a compressed file through :read\'s events, without BufReadPost or a filetype', function()
  if vim.fn.executable('gzip') == 0 then
    t.skip('no gzip program here')
  end
  local root = project()
  vim.cmd('runtime plugin/gzip.vim') -- as a normal start loads it
  local gz = file(root, 'notes.txt.gz')
  local packed = vim.system({ 'gzip', '-c' }, { stdin = 'a needle in the archive\n', text = false }):wait()
  t.eq(0, packed.code, 'gzip made the archive')
  local out = assert(io.open(gz, 'wb'))
  out:write(packed.stdout)
  out:close()
  local crlf = file(root, 'dos.txt')
  out = assert(io.open(crlf, 'wb'))
  out:write('a needle with Windows line endings\r\n')
  out:close()
  -- Not gzip data: gzip's FileReadPost fails, which must not stop it before it puts back the
  -- global options it changed ('cpoptions' lost its a and A).
  local bad = file(root, 'bad.txt.gz')
  vim.fn.writefile({ 'not gzip data' }, bad)
  local cpo, patchmode = vim.o.cpoptions, vim.o.patchmode
  local seen = reads()
  vim.cmd('silent vimgrep /needle/j ' .. vim.fn.fnameescape(bad) .. ' ' .. vim.fn.fnameescape(gz) .. ' '
    .. vim.fn.fnameescape(crlf))
  local texts = {}
  for _, item in ipairs(vim.fn.getqflist()) do
    texts[#texts + 1] = item.text
  end
  t.eq({ 'a needle in the archive', 'a needle with Windows line endings' }, texts, 'decompressed; no \\r left')
  t.eq({}, seen, 'no BufReadPre, BufReadPost or FileType')
  t.eq({}, search_reads(), 'the search\'s read ends with the search')
  t.eq(cpo, vim.o.cpoptions, "gzip put 'cpoptions' back")
  t.eq(patchmode, vim.o.patchmode, "and 'patchmode'")
end)

-- A :vimgrep that stops before QuickFixCmdPost takes the search's read away too, as it does the
-- 'swapfile' it turned off: from a scheduled callback. Here a QuickFixCmdPre of the user's, which
-- runs after the plug-in's, fails: Neovim then ends the command without searching or QuickFixCmdPost.
t.test('the search\'s read ends with a :vimgrep that stopped before QuickFixCmdPost', function()
  local root = project()
  local post = false
  local mine = vim.api.nvim_create_augroup('spec_stops_vimgrep', {})
  vim.api.nvim_create_autocmd('QuickFixCmdPost', { group = mine, callback = function()
    post = true
  end })
  vim.api.nvim_create_autocmd('QuickFixCmdPre', { group = mine, callback = function()
    error('stopped by the user\'s autocommand')
  end })
  local ok = pcall(vim.cmd, 'silent vimgrep /see/j ' .. vim.fn.fnameescape(file(root, 'src', 'A.java')))
  vim.api.nvim_del_augroup_by_id(mine)
  t.eq(false, ok, 'the command failed')
  t.eq(false, post, 'no QuickFixCmdPost')
  t.wait_for('the search\'s read to end', function()
    return #search_reads() == 0
  end)
  -- And a later :edit reads as before: by the hook, without the search's events.
  local seen = reads()
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'B.java')))
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  t.eq({}, seen)
end)

--- A file:// link to path, as a README or a generated page writes one: `/` separators, a slash
--- before a Windows drive (file:///C:/x), a space as %20. Example: /ws/a b.txt -> file:///ws/a%20b.txt.
local function link(path)
  path = path:gsub('\\', '/')
  if path:find('^%a:') then
    path = '/' .. path
  end
  return 'file://' .. path:gsub(' ', '%%20')
end

--- netrw off, as NvimExecutable.READERS_OFF has it in a session: these specs start Neovim without
--- that start command, and netrw's own file:// reader (group Network) would run first.
local function netrw_off()
  pcall(vim.api.nvim_del_augroup_by_name, 'Network')
end

--- The names of the buffers named like a file:// link that are listed or loaded: none, once one
--- opened its file (its buffer stays, unloaded and unlisted, for a quickfix list that holds it).
local function link_buffers()
  return vim.tbl_map(vim.api.nvim_buf_get_name, vim.tbl_filter(function(b)
    return vim.api.nvim_buf_get_name(b):lower():find('^file://') ~= nil
      and (vim.bo[b].buflisted or vim.api.nvim_buf_is_loaded(b))
  end, vim.api.nvim_list_bufs()))
end

-- How a link becomes a path (RFC 8089), on both kinds of system: decoded, without its query or
-- fragment, localhost as no host. A host is a UNC path on Windows and no path elsewhere, where
-- //server/x would be the local /server/x. Control characters and a made-up host are refused.
t.test('a file:// link names the path it decodes to, and a host only on Windows', function()
  project()
  local files = package.loaded['neovim4eclipse.project_files']
  local function path(url, windows)
    return (files.file_url_path(url, windows))
  end
  t.eq('/ws/a b.txt', path('file:///ws/a%20b.txt', false))
  t.eq('/ws/a.txt', path('file://localhost/ws/a.txt', false))
  t.eq('/ws/a.txt', path('FILE://LOCALHOST/ws/a.txt', false), 'scheme and localhost in any case')
  t.eq('/ws/x.txt', path('file:///ws/x.txt#L10', false), 'a fragment is no part of the name')
  t.eq('/ws/x.txt', path('file:///ws/x.txt?raw=1', false), 'nor is a query')
  t.eq('/ws/a#1.txt', path('file:///ws/a%231.txt', false), 'an escaped # is')
  t.eq('C:/ws/a.txt', path('file:///C:/ws/a.txt', true))
  t.eq('/ws/a.txt', path('file:///ws/a.txt', true))
  t.eq('//server/share/x.txt', path('file://server/share/x.txt', true), 'the UNC path \\\\server\\share\\x.txt')
  t.eq(nil, path('file://server/share/x.txt', false), 'elsewhere not the local /server/share/x.txt')
  local _, why = files.file_url_path('file://server/share/x.txt', false)
  t.ok(why:find('only on Windows', 1, true), why)
  t.eq(nil, path('file:///ws/x%0Alua=vim.g.pwned=1', false), 'a line break')
  t.eq(nil, path('file:///ws/x%00.txt', true), 'a NUL')
  t.eq(nil, path('file://%2F%2Fserver/share/x', true), 'a host made by decoding')
  for _, windows in ipairs({ false, true }) do
    t.eq(nil, path('file:////server/share/x', windows), 'two slashes before the path: a host after all')
    t.eq(nil, path('file:///%2Fserver/share/x', windows), 'the same made by decoding')
    t.eq(nil, path('file:///%5C%5Cserver%5Cshare', windows), 'and with backslashes')
  end
  t.eq(nil, path('file://server', true), 'a host without a path')
  t.eq(nil, path('file://', false), 'no path')
  t.eq(nil, path('https://example.com/x', false), 'not a file:// link')
end)

t.test('gf on a file:// link opens its file as gf on the path would, and unloads the link\'s buffer', function()
  netrw_off()
  local root = project()
  vim.fn.writefile({ 'class C {}' }, file(root, 'src', 'C D.java'))
  vim.fn.writefile({ 'see ' .. link(file(root, 'src', 'C D.java')) .. '#L1' }, file(root, 'src', 'A.java'))
  local seen = reads()
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  local start = vim.api.nvim_get_current_buf()
  t.forget()
  vim.api.nvim_win_set_cursor(0, { 1, 6 })
  t.type('gf')
  local b = vim.api.nvim_get_current_buf()
  t.same_file(file(root, 'src', 'C D.java'), vim.api.nvim_buf_get_name(b))
  t.eq({ 'class C {}' }, vim.api.nvim_buf_get_lines(b, 0, -1, false), 'read')
  t.eq({}, seen, 'by the hook: no filetype plug-in or language server')
  t.eq(vim.api.nvim_buf_get_name(b), package.loaded['neovim4eclipse.project_files'].file_of(b))
  t.eq({}, link_buffers(), "the link's buffer is neither listed nor loaded")
  t.eq(start, vim.fn.bufnr('#'), 'the alternate file is the one the link was in')
  local entered = t.sent('eclipse_buf_enter')
  t.eq(b, entered[#entered][1])
  t.eq(vim.api.nvim_buf_get_name(b), entered[#entered][4], 'the file, for Eclipse to open its editor')
end)

t.test('a file:// link in any case opens its file, and a quickfix entry on one opens it every time', function()
  netrw_off()
  local root = project()
  local b_java = file(root, 'src', 'B.java')
  vim.cmd.edit(vim.fn.fnameescape((link(b_java):gsub('^file', 'File'))))
  t.same_file(b_java, vim.api.nvim_buf_get_name(0), 'File:/// as file:///')
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  vim.fn.setqflist({ { filename = link(b_java), lnum = 2 } })
  for round = 1, 2 do
    vim.cmd('cfirst')
    t.same_file(b_java, vim.api.nvim_buf_get_name(0), 'jump ' .. round)
    t.eq({}, link_buffers())
    vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  end
end)

-- bufload() (a picker's preview) reads into the buffer its caller holds, in an autocommand window:
-- an :edit there would read the file into another buffer and leave the caller's number to nothing.
t.test('bufload() of a file:// buffer leaves it the caller\'s, empty; a jump into it later opens the file', function()
  netrw_off()
  local root = project()
  local b_java = file(root, 'src', 'B.java')
  local b = vim.fn.bufadd(link(b_java))
  vim.fn.bufload(b)
  t.eq(true, vim.api.nvim_buf_is_valid(b), "the caller's buffer is still there")
  t.eq({ '' }, vim.api.nvim_buf_get_lines(b, 0, -1, false))
  vim.fn.setqflist({ { bufnr = b, lnum = 2 } }) -- a preview loaded it first (nvim-bqf, Trouble)
  vim.cmd('cfirst')
  t.same_file(b_java, vim.api.nvim_buf_get_name(0))
  t.eq({}, link_buffers())
end)

t.test(':e of a file:// link reaches a file that has a buffer already: that buffer, not a second one', function()
  netrw_off()
  local root = project()
  local path = file(root, 'src', 'B.java')
  vim.cmd.edit(vim.fn.fnameescape(path))
  local b = vim.api.nvim_get_current_buf()
  vim.cmd.edit(vim.fn.fnameescape(file(root, 'src', 'A.java')))
  vim.cmd.edit(vim.fn.fnameescape((link(path):gsub('^file://', 'file://localhost'))))
  t.eq(b, vim.api.nvim_get_current_buf())
  t.eq({}, link_buffers())
end)

-- Decoded, %0A is a line break, which would end the :edit command and start another: the link is
-- refused before any command is built from it, and says why.
t.test('a file:// link whose path decodes to a line break opens nothing, and nothing in it runs', function()
  netrw_off()
  local root = project()
  vim.g.pwned = nil
  pcall(vim.cmd, 'edit ' .. vim.fn.fnameescape(link(file(root, 'src')) .. '/x%0Alua=vim.g.pwned=1'))
  t.eq(nil, vim.g.pwned, 'the Lua in the link did not run')
  t.eq({ '' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'nothing read')
  t.ok(vim.fn.execute('messages'):find('control character', 1, true), 'it says why')
end)

t.test('a file:// link that names a host opens nothing outside Windows, and says why', function()
  if vim.fn.has('win32') == 1 then
    t.skip('on Windows such a link is a UNC path, which needs a server to open')
  end
  netrw_off()
  project()
  pcall(vim.cmd, 'edit file://server/share/x.txt')
  t.eq('file://server/share/x.txt', vim.api.nvim_buf_get_name(0), 'no local /server/share/x.txt')
  t.eq({ '' }, vim.api.nvim_buf_get_lines(0, 0, -1, false), 'nothing read')
  t.ok(vim.fn.execute('messages'):find('only on Windows', 1, true), 'it says why')
end)

-- On Windows a link that names a host is the UNC path, read as gf on \\host\share\x reads it. The
-- host here is this machine, through its administrative share (C$), which a runner may not offer:
-- then the test is skipped.
t.test('on Windows a file:// link that names a host opens the UNC path', function()
  if vim.fn.has('win32') == 0 then
    t.skip('a UNC path is Windows\'s')
  end
  netrw_off()
  local root = project()
  local local_path = file(root, 'src', 'B.java'):gsub('\\', '/')
  local drive, rest = local_path:match('^(%a):(/.*)$')
  local unc = '//127.0.0.1/' .. drive .. '$' .. rest
  if vim.fn.filereadable(unc) == 0 then
    t.skip('no administrative share here: ' .. unc)
  end
  vim.cmd.edit(vim.fn.fnameescape('file://127.0.0.1/' .. drive .. '$' .. rest))
  t.same_file(unc, vim.api.nvim_buf_get_name(0))
  t.eq({ 'class B {', '\tint x;', '}' }, vim.api.nvim_buf_get_lines(0, 0, -1, false))
  t.eq({}, link_buffers())
end)
