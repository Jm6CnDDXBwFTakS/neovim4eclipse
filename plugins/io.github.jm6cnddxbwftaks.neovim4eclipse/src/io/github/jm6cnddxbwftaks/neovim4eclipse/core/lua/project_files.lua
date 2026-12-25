-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Module `neovim4eclipse.project_files`: Neovim never reads a file on disk by itself, a project's
-- or not, since Eclipse opens an editor for either (docs/design/BUFFER_NUMBERS.md, 2.3). Help pages
-- and a plug-in's buffers with a scheme (`fugitive://`) are Neovim's.
--
-- Why. When Neovim reads a file (`gf`, `'A`, `:b` into a closed file, a quickfix entry), it runs
-- filetype detection, the filetype plug-ins (`indentexpr`, `commentstring`) and the user's
-- `FileType` autocommands, which may start a language server inside Eclipse's Neovim (Eclipse is
-- that server already: jdtls is Eclipse's JDT). The buffers the plug-in fills from Eclipse's text
-- never do. So such a file is read by a `BufReadCmd` of the plug-in's instead, which reads only the
-- text; Eclipse then opens the file's editor (`EditorAttachManager`) and the attach takes the
-- buffer over, as for a document's kept buffer.
--
-- Which buffers. Each new buffer (`BufNew`, also sent after a rename) named after a file
-- (`eclipse_reads`: an absolute path, no scheme, no help file) gets a buffer-local `BufReadCmd`,
-- which stays with the buffer while it is unloaded. A help file outside the projects is told by its
-- place (`is_help`: a `doc` folder with a tags file), since `:help` sets `'buftype'` only after
-- `BufNew`; inside a project the same file is the project's (a Vim plug-in's repository), by the
-- folders Eclipse sends (LuaScripts.SET_PROJECT_FOLDERS; `inside(path)`). A buffer added to the
-- list is checked too (`BufAdd`), unless `BufNew` checked it under the same name: `:vimgrep` makes
-- the buffers of the files it matched while it searches, without `BufNew`, and its jump into one
-- fires only `BufAdd` before the read (found 2026-10-30, on macOS: `:vimgrep` into closed files
-- opened no editor; any system, for files without a buffer yet). Its first match is loaded by the
-- search itself, through the search's read (below).
--
-- `:vimgrep`'s search, without swap files. To search a file, `:vimgrep` loads it into a buffer of
-- its own, made with the global `'swapfile'` and given a swap file before any autocommand runs.
-- Where the swap file cannot be made (E303: on Windows, the UI tests' long paths), Neovim stops at
-- a prompt for every file it searches (mode `r?`) and the search goes on only after a key: inside
-- Eclipse it looked stuck, the list empty (found 2026-10-30, Windows). So `QuickFixCmdPre` turns
-- the global `'swapfile'` off for `:vimgrep`, `:lvimgrep` and their `add` forms, and
-- `QuickFixCmdPost` turns it back (a scheduled callback too, in case the command ends early). The
-- searched buffers are thrown away, except the first match, which then has no swap file either:
-- right for a project file (as the hook's read does it), and for a file outside the projects the
-- same as `:noswapfile`. The paths are compared by LuaScripts.PATHS's rule (resolved: symbolic
-- links, Windows junctions and 8.3 short names, macOS's NFD names; `/` separators; lower case where
-- `'fileignorecase'` is on, Windows and macOS). Autocommand patterns were tried first and cannot
-- match a junction, an 8.3 name or a folder named `$HOME` on Windows (BUFFER_NUMBERS.md, X18d).
-- Example: `gf` on `src/B.java` in `/ws/app/A.java`, and on `/etc/hosts`, is read by the hook;
-- `:help` reads `$VIMRUNTIME/doc/help.txt` as Neovim does.
--
-- `:vimgrep`'s search (also `:grep` where `'grepprg'` is `internal`), read by the hook's read too.
-- The buffers it searches in get no `BufNew`, so no buffer-local hook: only a global `BufReadCmd`
-- comes before Neovim opens the file, and Neovim opened it before anything else could look
-- (`BufReadPre` comes after the open). Opening a pipe
-- waits until something writes to it, so a `:vimgrep` over a folder holding a pipe, or a link to
-- one, never ended; a cloned repository can hold such a link: to `/dev/fd/<n>`, where n is one of
-- Neovim's own pipes (10 on Linux and 4 on macOS was its pipe from Eclipse, when tried). In plain
-- Neovim too (0.12.7 and 0.13.0).
-- So from `QuickFixCmdPre` to `QuickFixCmdPost` (a scheduled callback too, as for `'swapfile'`)
-- a global `BufReadCmd` reads each searched file with the hook's read: one whose read may never end
-- (ends) stays empty and is not searched. The one difference from the hook's read: `:read`'s own
-- events, `FileReadPre` and `FileReadPost`, run (the autocommand is `nested` for them), so that a
-- reader of compressed files still decodes them for the search: Neovim's gzip plug-in handles both
-- `:read` and `:edit` (`*.gz`, `*.bz2`, `*.xz`, `*.zst`...). No `BufReadPre`, `BufReadPost` or
-- filetype detection runs, as for the hook: plug-ins that set themselves up for a buffer (a git
-- sign column, a language server on the first match's `FileType`) no longer do for buffers the
-- search throws away. A help page the search matched first stays loaded as this read left it,
-- without help's filetype (a later jump into a help page reads it as Neovim does). Not for
-- `:noautocmd vimgrep`, which skips every autocommand, this one too: it reads as Neovim does, and a
-- pipe still stops it. Example: `:vimgrep /TODO/ **/*` in a project with `notes.txt.gz` and a link
-- `tty -> /dev/fd/10` searches the text inside the archive and skips the link.
--
-- The read. `'swapfile'` off first: with a swap file left by an earlier Neovim, the read would stop
-- at the E325 question, which nothing can answer under `noautocmd` (X18c). Nothing for a file that
-- does not exist, or whose read may never end (ends), which Neovim must not watch either
-- (`'noautoread'`). Then `:read ++edit` (Neovim's own decoding of encodings, line endings and a BOM)
-- without autocommands, the empty first line removed, under `lockmarks` (the marks stay on their
-- lines) and with `'undolevels'` -1 (no undo step). A closed document's buffer then has its cursor
-- put on `'"`, where Vim's `:b` puts it; a mark jump or a quickfix entry moves it on afterwards. A
-- buffer that another `BufReadCmd` filled first (Neovim's `zip.lua` lists an archive's files,
-- read-only) is left to it: reading the raw bytes on top of it failed with E21.
--
-- A document's buffer (`'buftype'` `acwrite`, an editor shows it) is left alone:
-- LuaScripts.DOCUMENT_BUFFER_MODULE gives every document's buffer, inside a project or not, a
-- `BufReadCmd` of its own, which asks Eclipse for the text instead.
--
-- A `file://` link (`gf` on `file:///ws/app/notes%20old.txt` in a README, `:e file:///...`) opens
-- the file its path names, as `gf` on the plain path would: a `BufReadCmd` for `file://*` turns the
-- link into the path (`file_url_path`) and edits that, so the path takes every check a typed one
-- does (`eclipse_reads` above, Eclipse's editor). Why here: every way into a buffer named
-- `file://...` (gf, :e, :sp, Ctrl-W f, a quickfix entry) reads it through this one autocommand, so
-- one rule covers them all; a `:e` typed on the `:` line, which Eclipse runs, reads its name with
-- the same `file_url_path` (host_commands' `file_words`). Without it the buffer stayed empty under
-- the link's name: netrw, which used to read such links, is off (NvimExecutable.READERS_OFF), and
-- the name has a scheme, so `eclipse_reads` leaves it alone.
-- The link's own buffer is unloaded and unlisted, not wiped: a quickfix list or a plug-in may
-- hold its number, and the next jump to it reads the link again, to the same file. Not read
-- while loaded without a window of its own (`bufload()`, a picker's preview), whose caller reads
-- that buffer, and which an :edit would leave for another: it stays empty, marked, and the first
-- time a window enters it (a quickfix jump after the preview) it opens the file then.
-- A link that names a host (`file://server/share/x`) is a UNC path on Windows,
-- `\\server\share\x`, which `gf` on that plain path opens too; Windows then reaches the
-- server as it does for any program. Elsewhere it would turn into a local path of the same
-- letters (`//server/share/x` is `/server/share/x` on Linux and macOS), a different file from
-- the one the link means, so it is not opened there. `localhost` is no host: the local machine.
--
-- Functions: `set_folders(list)`; `file_of(buf)`, the buffer's file name when the hook is on it and
-- the buffer is a plain one (`'buftype'` empty), else `""` (sent with `eclipse_buf_enter`,
-- LuaScripts.SETUP); `unread(buf)` and `as_read(buf)`, what the last read of the buffer's file came
-- to; `eclipse_reads(name)`; `is_help(name)`; `inside(path)`;
-- `file_url_path(url, windows)`, the path a `file://` link names, or nil and why.
--
-- Sent as LuaScripts.PROJECT_FILES (core/LuaModules runs this file as a chunk of its own).

local paths = package.loaded['neovim4eclipse.paths'] -- the one rule for comparing paths (PATHS)
if not paths then
  -- Not installed without it: every read of a project file would fail, and Neovim would read
  -- the disk itself. PATHS is the session's first script (NeovimSession.initialize). Checked
  -- first, so that a failed install changes nothing (the group below is cleared when made).
  error('neovim4eclipse.project_files needs neovim4eclipse.paths (LuaScripts.PATHS) first', 0)
end
local M = {}
local group = vim.api.nvim_create_augroup('neovim4eclipse_projects', { clear = true })
local roots = {} -- the folders, as paths.canonical() gives them
local hooked = {} -- buffer number -> true, for the buffers that have the read hook
local unwatched = {} -- buffer number -> true, for those a refused read gave a local 'noautoread'
-- What the hook's last read of a buffer came to. A buffer whose file was refused or could not be read is
-- empty, and a write of it would put that in the file's place (or into the pipe the read was kept from),
-- so `:wa` asks before it writes one (host_commands.lua, `write_own`), as does an editor that takes the
-- buffer over (LuaScripts.CREATE_DOCUMENT_BUFFER), which also asks whether the file is still the one read.
-- Every other write (`:argdo ... | update`, a mapping's `<Cmd>wall<CR>`) is stopped by Neovim itself: such a
-- buffer is 'readonly' (E45), which only `!` overrides. One option on the buffer, not a check on each command.
local unread = {} -- buffer number -> true: there is a file, and its text is not in the buffer
local stamps = {} -- buffer number -> stamp() of the file the text was read from, or written to
local locked = {} -- buffer number -> true, for those that are 'readonly' because they are unread
local checked = {} -- buffer number -> the name check() last looked at

function M.inside(path)
  if path == '' or #roots == 0 then
    return false
  end
  local c = paths.canonical(path)
  for _, root in ipairs(roots) do
    if paths.within(c, root) then
      return true
    end
  end
  return false
end

-- Whether reading `name` ends: a regular file, judged by where its links lead, and none of the
-- kernel's, which say they are regular and may have no end (/proc/self/pagemap). A cloned repository
-- can hold a link to a pipe, /dev/zero or /dev/fd/<n> (one of Neovim's own pipes), and the read
-- below then hung Neovim. The same
-- rule as Eclipse's for an editor (EditPath.mayNeverEnd, whose list of kernel folders is this script's
-- argument), here for the ways into a file that Eclipse hears of only once Neovim has read it: gf,
-- :b, a quickfix entry, a picker's bufload().
-- Not on Windows, where an ordinary file can look like something else (a cloud drive's).
local KERNEL_FOLDERS = (...)
local function ends(name)
  if vim.fn.has('win32') == 1 then
    return true
  end
  local stat = vim.uv.fs_stat(name)
  if not stat or stat.type ~= 'file' then
    return false
  end
  local real = vim.uv.fs_realpath(name)
  if not real then
    return false
  end
  for _, folder in ipairs(KERNEL_FOLDERS) do
    if vim.startswith(real, folder .. '/') then
      return false
    end
  end
  return true
end

-- Sets buffer-local options without OptionSet. The search's read runs `nested` (see above), where
-- `vim.bo` would fire it: a user's `OptionSet *` then ran four times for every file searched.
local function quietly(buf, settings)
  vim.api.nvim_buf_call(buf, function()
    vim.cmd('noautocmd setlocal ' .. settings)
  end)
end

-- Which version of a file is on disk: its size and the time it was last written, or NO_FILE.
local NO_FILE = 'no file'
local function stamp_of(name)
  local stat = vim.uv.fs_stat(name)
  return stat and ('%d.%d %d'):format(stat.mtime.sec, stat.mtime.nsec, stat.size) or NO_FILE
end

-- The buffer's file is there, and its text is not in the buffer (see `unread`).
local function refuse(buf)
  unread[buf] = true
  if not vim.bo[buf].readonly then
    locked[buf] = true
    quietly(buf, 'readonly')
  end
end

-- The buffer has its file's text, or its file is new: `stamp` is the file's.
local function accept(buf, stamp)
  unread[buf] = nil
  stamps[buf] = stamp
  if locked[buf] then
    locked[buf] = nil
    quietly(buf, 'noreadonly')
  end
end

-- `events`: let `:read` run its FileReadPre and FileReadPost (the search's read; see above).
local function read(ev, events)
  local buf = ev.buf
  quietly(buf, 'noswapfile') -- first: a stale swap file would stop the read at E325
  -- A document's buffer: its own hook asks Eclipse for the text (DOCUMENT_BUFFER_MODULE). Known
  -- by the module's record (is_document) as well as by 'acwrite': during :edit! the buffer is
  -- read with 'buftype' '' (its BufUnload set it, to keep the marks), and this hook runs first.
  local documents = package.loaded['neovim4eclipse.document_buffer']
  if vim.bo[buf].buftype == 'acwrite' or (documents ~= nil and documents.is_document(buf)) then
    return
  end
  local name = ev.match
  local stamp = stamp_of(name) -- before the read: a change during it counts as one after it
  stamps[buf] = nil
  if stamp == NO_FILE then
    accept(buf, stamp)
  end
  -- The file was refused before (below), and may be an ordinary one by now: the global value again.
  if unwatched[buf] then
    unwatched[buf] = nil
    vim.api.nvim_buf_call(buf, function()
      vim.cmd('noautocmd set autoread<')
    end)
  end
  -- Before filereadable(): a pipe that cannot be read (a link a cloned repository holds to one
  -- with mode 000) must not be watched either. A name with no file at all (a new one) is neither.
  if vim.uv.fs_stat(name) and not ends(name) then
    -- No file watcher either. With 'autoread' on (the default), Neovim 0.13 watches a buffer's file
    -- from its BufReadPost on (runtime/lua/nvim/autoread.lua). No BufReadPost follows this hook for
    -- an ordinary file, but one does for a pipe, read here or not. On macOS a watch opens the file:
    -- a pipe nobody writes to then hung Neovim after all, and a link to /dev/fd/4, which a cloned
    -- repository can hold, ended it: that is Neovim's own pipe to Eclipse (its standard input is
    -- /dev/null under --embed). Nothing was read, so there is nothing to keep up to date.
    if vim.bo[buf].autoread ~= false then
      unwatched[buf] = true
      vim.api.nvim_buf_call(buf, function()
        vim.cmd('noautocmd setlocal noautoread')
      end)
    end
    refuse(buf)
    return
  end
  if vim.fn.filereadable(name) == 0 then
    if stamp ~= NO_FILE then
      refuse(buf) -- no permission to read it
    end
    return
  end
  -- Another reader came first (Neovim's zip.lua or tar.vim browse an archive with a
  -- BufReadCmd of their own, defined before this one): the buffer is theirs.
  local first = vim.api.nvim_buf_get_lines(buf, 0, 1, false)[1]
  if not vim.bo[buf].modifiable or vim.api.nvim_buf_line_count(buf) > 1 or (first and first ~= '') then
    accept(buf, stamp)
    return
  end
  -- No filetype either: an unloaded buffer keeps its 'filetype', and Neovim fires FileType for it
  -- when the buffer is loaded again, after this read or a refusal below, as if Neovim had read the
  -- file (see "Why" above). One set by hand (`:setf java`) or by a read of Neovim's before the hook
  -- (an external `:grep`'s file) would start a language server. Cleared without autocommands, so
  -- nothing hears it. Example: `:setf java`, `:bunload`, `:b B.java`: no FileType java, filetype ''.
  vim.api.nvim_buf_call(buf, function()
    vim.cmd('noautocmd setlocal filetype= syntax=')
  end)
  -- A line break in the name would split the :read below into two commands: fnameescape()
  -- puts a backslash before it but leaves it in, and vim.cmd() runs each line on its own,
  -- so a cloned repository's file named "x<newline>lua=os.execute(...)" ran that Lua when
  -- Neovim loaded it. Such a file is not read.
  if name:find('[\r\n]') then
    vim.api.nvim_echo({ { 'Neovim for Eclipse does not read a file whose name has a line break: '
      .. vim.inspect(name), 'ErrorMsg' } }, true, {})
    refuse(buf)
    return
  end
  -- No modeline of the file applies (NO_MODELINES says why). Said for this buffer
  -- too, should the user have turned 'modeline' on again: this read is the plug-in's.
  local saved = vim.bo[buf].undolevels
  quietly(buf, 'nomodeline undolevels=-1')
  -- The search's read keeps the marks :read sets: gzip's FileReadPost decodes the lines from '[ to
  -- '], which lockmarks would leave unset. Its buffer is a new one, with no marks of its own to keep.
  -- And `silent!`: an error in a FileReadPost (gzip's, for a .gz that is not gzip data) would end
  -- that function before it puts back the global options it changed ('cpoptions', 'patchmode').
  -- The file is then searched as it is, as Neovim's own search does.
  local ok, err = pcall(vim.cmd, (events and 'keepalt silent! ' or 'lockmarks keepalt noautocmd silent ')
    .. 'read ++edit ' .. vim.fn.fnameescape(name))
  -- A FileReadPost of the user's may leave the buffer 'nomodifiable': made modifiable for the
  -- removal (else E21 left the empty first line, and every match of the search was one line below
  -- its place), then left as that FileReadPost wanted it. Caught all the same, so that the options
  -- below always come back (else the buffer kept no undo history from then on).
  if ok then
    local modifiable = vim.bo[buf].modifiable
    quietly(buf, 'modifiable')
    ok, err = pcall(vim.cmd, 'lockmarks keepjumps noautocmd silent 1delete _')
    if not modifiable then
      quietly(buf, 'nomodifiable')
    end
  end
  quietly(buf, 'undolevels=' .. saved)
  vim.bo[buf].modified = false
  if not ok then
    vim.api.nvim_echo({ { tostring(err), 'ErrorMsg' } }, true, {})
    refuse(buf)
    return
  end
  accept(buf, stamp)
  if vim.b[buf].neovim4eclipse_file and vim.api.nvim_get_current_buf() == buf then
    local mark = vim.api.nvim_buf_get_mark(buf, '"')
    if mark[1] >= 1 and mark[1] <= vim.api.nvim_buf_line_count(buf) then
      pcall(vim.api.nvim_win_set_cursor, 0, mark)
    end
  end
end

local function hook(buf)
  if not hooked[buf] then
    hooked[buf] = true
    vim.api.nvim_create_autocmd('BufReadCmd', { group = group, buf = buf, callback = read })
  end
end

local function unhook(buf)
  if hooked[buf] then
    hooked[buf] = nil
    pcall(vim.api.nvim_clear_autocmds, { group = group, buf = buf, event = 'BufReadCmd' })
  end
end

-- Whether Eclipse reads name's file for Neovim: any file on disk, a project's or not
-- (/ws/app/B.java, /etc/hosts, ~/.config/nvim/init.lua), since Eclipse opens an editor
-- for either. A buffer's name for a file is its absolute path (/x, C:\x, C:/x,
-- \\server\share). Not a name with a scheme (zipfile://, fugitive://, term://, oil://):
-- those are a plug-in's buffers, which it fills itself.
function M.eclipse_reads(name)
  if name == '' or name:find('^%a[%w+.-]*://') then
    return false
  end
  -- A project's file is Eclipse's even where it looks like help: a Vim plug-in's own
  -- repository has doc/*.txt beside doc/tags, and its author edits them.
  if M.inside(name) then
    return true
  end
  -- Help only where the file ends: Neovim reads a help page itself, so a link beside a doc/tags
  -- (doc/x.txt -> /proc/self/pagemap, or to a pipe) would be opened by Neovim and hang it. The
  -- hook refuses such a file instead.
  if M.is_help(name) and ends(name) then
    return false
  end
  return name:find('^/') ~= nil or name:find('^%a:[/\\]') ~= nil
    or name:find('^[/\\][/\\]') ~= nil
end

--- The path a `file://` link names, or nil and a message saying why it is not opened. `windows`:
--- whether paths are Windows paths (a parameter, so the specs try both). The link is read as RFC
--- 8089 writes it: `file://<host><path>`, `%xx` escapes decoded (`%20` a space, `%23` a `#`), and
--- what follows a `?` or `#` left out, since that is the link's query or fragment
--- (`file:///x.txt#L10` is x.txt), never part of the name. Examples, on Linux:
--- `file:///ws/a%20b.txt` -> `/ws/a b.txt`; `file://localhost/ws/a.txt` -> `/ws/a.txt`;
--- `file://server/share/x` -> nil (a host). On Windows: `file:///C:/ws/a.txt` -> `C:/ws/a.txt`;
--- `file://server/share/x` -> `//server/share/x`, the UNC path `\\server\share\x`.
--- Not opened either: a path that decodes to a control character (`%0A`, a line break, would
--- end the :edit command early and start another; `%00` would cut the name short), a link
--- whose host is not a plain machine name (`file://%2Fserver/`), and one without a host whose
--- path begins with two separators (`file:////server/x`, `file:///%2Fserver/x`,
--- `file:///%5C%5Cserver`): checked on the decoded path, where it ends, so that decoding never
--- makes up a host, which would be a network path on Windows and the local `/server/x` elsewhere.
--- Cost: the four-slash spelling of a UNC link, which some programs write, is refused too.
function M.file_url_path(url, windows)
  local rest = url:match('^[Ff][Ii][Ll][Ee]://(.*)$')
  if not rest then
    return nil, 'not a file:// link: ' .. url
  end
  rest = rest:gsub('[?#].*$', '')
  local host, path = rest:match('^([^/]*)(.*)$')
  if host:lower() == 'localhost' then
    host = ''
  end
  if host ~= '' and not host:find('^[%w][%w.-]*$') then
    return nil, 'Neovim for Eclipse does not open a file:// link with this host: ' .. url
  end
  if host ~= '' and not windows then
    return nil, 'Neovim for Eclipse opens a file:// link that names a host only on Windows,'
      .. ' where it is a network path: ' .. url
  end
  path = vim.uri.decode(path)
  if path:find('%c') then
    return nil, 'Neovim for Eclipse does not open a file:// link whose path has a control character: '
      .. vim.inspect(url)
  end
  if host == '' and path:find('^[/\\][/\\]') then
    return nil, 'Neovim for Eclipse does not open a file:// link whose path begins with two slashes: ' .. url
  end
  if host ~= '' then
    if path == '' then
      return nil, 'Neovim for Eclipse does not open a file:// link that names only a host: ' .. url
    end
    return '//' .. host .. path
  end
  if path == '' then
    return nil, 'Neovim for Eclipse does not open a file:// link without a path: ' .. url
  end
  -- file:///C:/x is C:/x on Windows: the path's first slash only separates it from the empty host.
  if windows and path:find('^/%a:') then
    path = path:sub(2)
  end
  return path
end

-- Whether name is a help file, as Neovim finds them: a .txt in a doc folder that has a
-- tags file (doc/help.txt beside doc/tags), or a translated one (doc/usr_01.jax beside
-- doc/tags-ja). Neovim reads those itself: :help readies the buffer for them (concealed
-- tags, 'filetype' help), and 'buftype' help is set only after BufNew, too late for a
-- check by kind.
function M.is_help(name)
  local dir = vim.fn.fnamemodify(name, ':h')
  if vim.fn.fnamemodify(dir, ':t') ~= 'doc' then
    return false
  end
  local ext = vim.fn.fnamemodify(name, ':e')
  if ext == 'txt' then
    return vim.fn.filereadable(dir .. '/tags') == 1
  end
  return ext:find('^%a%ax$') ~= nil and vim.fn.filereadable(dir .. '/tags-' .. ext:sub(1, 2)) == 1
end

local function check(buf)
  local name = vim.api.nvim_buf_get_name(buf)
  checked[buf] = name
  if M.eclipse_reads(name) then
    hook(buf)
  else
    unhook(buf)
  end
end

function M.set_folders(folders)
  roots = {}
  for _, folder in ipairs(folders) do
    roots[#roots + 1] = paths.canonical(folder)
  end
  for _, buf in ipairs(vim.api.nvim_list_bufs()) do
    check(buf)
  end
end

function M.file_of(buf)
  if not hooked[buf] or vim.bo[buf].buftype ~= '' then
    return ''
  end
  return vim.api.nvim_buf_get_name(buf)
end

--- Whether the buffer's file exists and its text is not in the buffer: the read was refused, or failed.
function M.unread(buf)
  return unread[buf] == true
end

--- Whether the buffer's file is still the one its text was read from, or was last written to by Neovim.
--- False when that is not known (a file read or written under :noautocmd, or before the hook was there).
function M.as_read(buf)
  return stamps[buf] ~= nil and stamps[buf] == stamp_of(vim.api.nvim_buf_get_name(buf))
end

--- Whether there was no file when the buffer was made, and there is one now: `:w` needs `!` then (E13).
--- Neovim's own check does not see it, since it counts a buffer that a BufReadCmd read as one with a file.
function M.made_since(buf)
  return stamps[buf] == NO_FILE and stamp_of(vim.api.nvim_buf_get_name(buf)) ~= NO_FILE
end

-- Neovim wrote the buffer's own file (`:cfdo ... | update`), not a copy (`:w other.txt`).
vim.api.nvim_create_autocmd('BufWritePost', { group = group, callback = function(ev)
  local name = vim.api.nvim_buf_get_name(ev.buf)
  if hooked[ev.buf] and paths.canonical(vim.fn.fnamemodify(ev.match, ':p')) == paths.canonical(name) then
    accept(ev.buf, stamp_of(name))
  end
end })

vim.api.nvim_create_autocmd('BufNew', { group = group, callback = function(ev)
  check(ev.buf)
end })
-- BufAdd too: :vimgrep makes the buffers of the files it matched while it searches, with
-- no BufNew (Neovim 0.12.6), and the jump to one fires only BufAdd before reading it.
-- Most buffers had BufNew just before: those are not resolved again (fs_realpath).
vim.api.nvim_create_autocmd('BufAdd', { group = group, callback = function(ev)
  local buf = ev.buf
  if checked[buf] ~= vim.api.nvim_buf_get_name(buf) then
    check(buf)
  end
end })

-- A file:// link opens the file it names (the header says why). `nested`: the :edit below must
-- fire BufNew, BufReadCmd and BufEnter for the path's buffer, so that this module's hook reads it
-- and Eclipse opens its editor, as after `:e path`. `keepalt`: the alternate file stays the one
-- the link was in, not the link's buffer, which is unloaded and unlisted once the path's buffer
-- is current. The pattern takes the scheme in any case (`File:///x`), as file_url_path does. In
-- bufload()'s autocommand window the buffer is left empty and marked, and opened by BufEnter.
local function open_link(ev)
  local path, why = M.file_url_path(ev.match, vim.fn.has('win32') == 1)
  if not path then
    vim.api.nvim_echo({ { why, 'ErrorMsg' } }, true, {})
    return
  end
  local ok, err = pcall(vim.cmd, 'keepalt edit ' .. vim.fn.fnameescape(path))
  if not ok then
    vim.api.nvim_echo({ { tostring(err), 'ErrorMsg' } }, true, {})
    return
  end
  if ev.buf ~= vim.api.nvim_get_current_buf() and vim.api.nvim_buf_is_valid(ev.buf) then
    vim.bo[ev.buf].buflisted = false
    pcall(vim.api.nvim_buf_delete, ev.buf, { unload = true, force = true })
  end
end
local LINK = '[Ff][Ii][Ll][Ee]://*'
vim.api.nvim_create_autocmd('BufReadCmd', { group = group, pattern = LINK, nested = true, callback = function(ev)
  if vim.fn.win_gettype() == 'autocmd' then
    vim.b[ev.buf].neovim4eclipse_link_unread = true -- bufload(): opened when a window enters it
    return
  end
  open_link(ev)
end })
vim.api.nvim_create_autocmd('BufEnter', { group = group, pattern = LINK, nested = true, callback = function(ev)
  if vim.b[ev.buf].neovim4eclipse_link_unread and vim.fn.win_gettype() == '' then
    vim.b[ev.buf].neovim4eclipse_link_unread = nil
    open_link(ev)
  end
end })

-- :vimgrep's search without swap files (see the Java comment): its buffers take the
-- global 'swapfile' and get the file before any autocommand runs, and where it cannot
-- be made (E303) Neovim stops at a prompt for each file searched.
-- :grep and its forms are :vimgrep where 'grepprg' is "internal" (Neovim runs the same search).
local vimgreps = { 'vimgrep', 'vimgrepadd', 'lvimgrep', 'lvimgrepadd', 'grep', 'grepadd', 'lgrep', 'lgrepadd' }
local function searches_itself(command)
  return command:find('vimgrep', 1, true) ~= nil or vim.o.grepprg == 'internal'
end
local swapfile_before = nil -- the global 'swapfile' while a :vimgrep runs, else nil
local aside = nil -- a scratch buffer to set the global value from
-- Setting the global value acts on the current buffer too: turned on, it makes that
-- buffer's swap file at once (an empty unnamed buffer got one named after the folder).
-- Set from a scratch buffer, which never has one, nothing else changes.
local function set_global_swapfile(value)
  if not (aside and vim.api.nvim_buf_is_valid(aside)) then
    aside = vim.api.nvim_create_buf(false, true)
  end
  vim.api.nvim_buf_call(aside, function()
    vim.go.swapfile = value
  end)
end
-- The search's read (the header says why): the global BufReadCmd while a :vimgrep runs, else nil.
local search_read = nil
local function end_search()
  if swapfile_before ~= nil then
    set_global_swapfile(swapfile_before)
    swapfile_before = nil
  end
  if search_read ~= nil then
    pcall(vim.api.nvim_del_autocmd, search_read)
    search_read = nil
  end
end
vim.api.nvim_create_autocmd('QuickFixCmdPre', { group = group, pattern = vimgreps, callback = function(ev)
  if not searches_itself(ev.match) then
    return -- an external 'grepprg': the program reads the files
  end
  if swapfile_before == nil then
    swapfile_before = vim.go.swapfile
  end
  set_global_swapfile(false)
  if search_read == nil then
    -- nested: :read's FileReadPre and FileReadPost run for it. A buffer with the hook is read by
    -- the hook (before or after this one runs), not twice.
    search_read = vim.api.nvim_create_autocmd('BufReadCmd', { group = group, nested = true, callback = function(ev)
      if not hooked[ev.buf] then
        read(ev, true)
      end
    end })
  end
  vim.schedule(end_search) -- also when the command ends without QuickFixCmdPost
end })
vim.api.nvim_create_autocmd('QuickFixCmdPost', { group = group, pattern = vimgreps, callback = end_search })
vim.api.nvim_create_autocmd('BufWipeout', { group = group, callback = function(ev)
  hooked[ev.buf] = nil
  unwatched[ev.buf] = nil
  checked[ev.buf] = nil
end })
package.loaded['neovim4eclipse.project_files'] = M
