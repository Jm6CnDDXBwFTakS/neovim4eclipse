-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Hands the ex commands Eclipse carries out (`:w`, `:q`, `:e file`, `:tabn` ...; see
-- `util/HostCommand`) from Neovim's command line to Eclipse. The argument names those commands by
-- Neovim's full name, with what each may have after it (`HostCommand.rulesForNeovim()`), as words:
-- `"edit=any quit=none tabnext=count ..."`.
--
-- How
-- 1. `:Eclipse[!] {command} {args}` is a user command that sends `eclipse_command` to Eclipse
--    (`:Eclipse tabnext 3`) with the name, the `!`, the arguments and the window it ran in (the
--    command's origin, `HostCommand.origin`: `:q` typed in a page's window is the page's). Anyone
--    can use it, in a mapping too.
-- 2. Just before a `:` line runs, `CmdlineLeavePre` cuts it into its commands where Neovim's own
--    parser (`nvim_parse_cmd()`) says the next one begins (replacement()). Each command that may be
--    Eclipse's is replaced, with `setcmdline()`, by `:Eclipse ++run {its text, in hex} |`, and
--    every other one stays byte for byte; Neovim then runs the line, with its own rules (an error
--    stops the rest, a `:try` on one line catches): `:w | q` becomes `:w | Eclipse ++run 71`
--    (`q`), so Neovim writes through the write hook (LuaScripts.DOCUMENT_BUFFER_MODULE) and
--    Eclipse then closes the editor, asking first if the save failed. Left to Neovim, that `q`
--    would end the embedded Neovim on its last window. A command that reads `|` as part of its
--    argument (`:normal`, `:g`, `:let`, `:if`; `nvim_parse_cmd()` gives it no next command) keeps
--    the rest of its line.
--
--    Why cut where Neovim's parser says, and never trim: a command's text is the line's own, up
--    to where the next command begins, its `|` and the spaces after it included (`w  |  q` is
--    `w  |  ` and `q`), so no rule of Vim's command line (a `|` in a string, an escaped `\|`,
--    Ctrl-V) can come out differently here. Each replacement parses as one command
--    that ends at its own `|` (`:Eclipse` is defined with `bar`, and hex holds only [0-9a-f]), so
--    Neovim splits the new line where it split the old one. What the cut adds to Neovim's parse is
--    a short list: leading spaces, `:`, and a `|` with no command before it (`q | | q`, which
--    Neovim runs as `:print`) are kept as they are and skipped; `:w !cmd` and `:r !cmd` take
--    the rest of the line, as their run gives a `|` to the shell (`:help :bar`) though
--    `nvim_parse_cmd()` splits there, and so does a comment (`" note | q`); a part
--    `nvim_parse_cmd()` cannot read with a `|` after it (a bare range, `:3 | q`; a mark the line
--    sets first, `:2mark a | 'a,'ad | q`; `:r!cmd`, whose `!` the parse loses) becomes an
--    `:Eclipse ++run` of the whole rest, which refuses it when it runs, since what follows could
--    be Eclipse's (next_command).
--
--    A line break (Ctrl-V Ctrl-J) also separates commands, but where it ends one, Neovim's parser
--    and its run do not always agree (`:g/x/p`, a line break, `q`: the parse keeps the q in :g's
--    argument, the run splits there). So the cut never sees one: a line with a line break is read
--    part by part between its line breaks and `|`s (every place a command can begin), and when
--    any part may be Eclipse's, the whole line is refused (`:Eclipse ++linebreak`); else Neovim
--    runs it as typed. One check on the line's own
--    text, at the cost of a line break between commands on such a line (`|` does the same).
--
--    When each command is decided. `:Eclipse ++run` decides its command when it runs, after the
--    commands before it on the line: it parses it again and gives its `:Eclipse` form, run at once
--    (`:tabn 3` runs `:Eclipse tabnext 3`, `:q!` `:Eclipse! quit`), or runs it as typed when it is
--    Neovim's after all. So a file name is read when its command runs, as in Vim: `:cd sub | e x`
--    opens sub/x, and `:e two | e #` comes back to the first file. At Enter only the command's name
--    and the shape of its arguments are read (eclipse_form's `dry`), nothing the commands before it
--    could change: not the buffer (`:b 3 | file new.txt` renames buffer 3's file), nor the window
--    (a `:q` left to Neovim in a float). The command's text rides in the :Eclipse line as hex
--    (`:Eclipse ++run 7120` for `q `), so that no character of it can end that line or begin
--    another command there: it comes back byte for byte, and must parse again as one command
--    (its own `|` at the end is part of it, and begins none).
--    `:reg :` shows that hex form; the history shows the line as typed (step 3).
--
--    An error of an `:Eclipse` command (a refusal, E194 for a `#` with no alternate file,
--    E37 from the `:buffer` of an open file) stops the rest of the line, as an error does in Vim;
--    `:silent!` in front lets it go on (fail()).
-- 3. `:Eclipse` puts the line as typed back into the history, in place of its own, so Up in the `:`
--    box recalls `tabn 3`. Only when Neovim put the line into the history: it does for a line you
--    typed, not for one a mapping (`nnoremap <Space>w :w<CR>`) or a macro (`@a`) ran, and then the
--    entry last in the history is an earlier line of yours, which stays. The `:` line is read anew
--    each time one ends, so what one line left (an error before its `:Eclipse`) never reaches the
--    history at another's; such a line is put back once it has run (put_back), so `:b 999 | q`,
--    stopped by E86 before its `:Eclipse`, is in the history as typed too.
-- 4. Refused commands. Other scripts can make a built-in command an error where it must not run,
--    through `package.loaded['neovim4eclipse.host_commands'].refuse(name, why)`: `why(p)`
--    returns the reason, or `nil` to let the command run; `p` is the command as
--    `nvim_parse_cmd()` gives it, or `nil` for an `:Eclipse name` typed or mapped as such. Such a
--    line becomes `:Eclipse name`, which shows `name: reason` as an error and tells Eclipse
--    nothing. A built-in command cannot be mapped, so this is the only way to stop one. Example:
--    LuaScripts.FOLDS refuses `:fold` in buffers whose folds are Eclipse's, so `:3,5fold` shows
--    `fold: Eclipse defines the folds in this editor`; LuaScripts.WINDOW_COMMANDS refuses
--    `:tabonly`.
-- 5. Translated commands. `translate(name, fn)`: a built-in command that Eclipse carries out in a
--    form of its own. `fn(p)` returns the words of the `:Eclipse` line to run instead, or `nil` and
--    why the command may not run, or nothing for the usual handling (the table's command of that
--    name, else Neovim). Example: LuaScripts.WINDOW_COMMANDS turns `:vsplit` into `:Eclipse window
--    split left same`, having read `'splitright'`. The words are written so that `:Eclipse`'s
--    arguments give them back (a space in a file name is escaped), and they are not expanded again.
--    `file_name(args)` reads a file argument as `:e` reads its name, for such a script.
-- 6. Commands left to Neovim. `leave_to_neovim(fn)`: when `fn(name)` returns true, the command is
--    not replaced and runs as Neovim's, and the `QuitPre` safety net below says nothing for a
--    `:quit`. Example: LuaScripts.WINDOW_COMMANDS leaves `:q` and `:close` typed in a floating
--    window to Neovim, which closes that window, not the editor.
--
-- Why replace the line rather than cancel it (`v:event.abort` in `CmdlineLeave`): a cancelled line
-- is not "the last command line", so `@:` would fail with E30, while the replaced one is, and `@:`
-- repeats it. Only `:reg :` shows the replacement. (Checked on Neovim 0.12.6.)
--
-- A file name arrives as a full path (`:e name`, `:wq name`, `:x name`, `:file name`). The rewrite expands it
-- once, from the parsed line, as Neovim's own command would (`expandcmd()`: `%:h/x`, `#`, `~`,
-- escapes taken out) and makes it absolute against the window's folder (`fnamemodify(':p')`, then
-- `vim.fs.normalize`), so Eclipse uses the file Neovim would, and `:e x`, `:w x` and `:wq x` mean
-- the same file. `./x` is that folder too, as in Neovim; the file's own folder is `%:h/x`. One
-- exception: `:file x`, a name with no folder in it, is put beside the file (a rename in place),
-- its folder joined as a path, not expanded.
-- `:Eclipse` does not expand the name a second time (that ran a shell for a completed name with a
-- backslash and a backtick), and a name with a line break is refused. `:e +cmd name`: Eclipse opens
-- the file, and Neovim runs the `+cmd` once it shows it (LuaScripts.GO_TO_LAST_POSITION).
--
-- Not replaced, so left to Neovim: a range the command does not take (`:5,10w`), arguments it does
-- not take (`:q foo`: Neovim reports E488), a line Neovim cannot parse. A range of buffers
-- (`:3,5bd`, `:%bd`) becomes the listed buffers it covers, and a count in front of a tab command
-- (`:3tabn`) its argument.
--
-- `CmdlineLeavePre` fires on Esc too; `v:char` tells which key ended the line, and only Enter runs
-- it. It fires for `:` typed by a mapping, a macro, `:normal` and `feedkeys()` as well, each line
-- on its own, but not for `<Cmd>`, for the commands `:bufdo` runs, or after a `|` that
-- `nvim_parse_cmd()` does not split (`:let x = 1 | q`): those reach Neovim. For the ones that close
-- something there are safety nets, which tell Eclipse but cannot stop Neovim: `QuitPre` here (a
-- `:quit` Neovim runs; on its last window Neovim ends), and `BufDelete` / `BufWipeout` on each
-- document buffer (LuaScripts.DOCUMENT_BUFFER_MODULE). Both send `eclipse_buffer_closed`, and
-- Eclipse closes the editor showing that buffer.
--
-- Sent as LuaScripts.HOST_COMMANDS (core/LuaModules runs this file as a chunk of its own).

local rules = {} -- { quit = 'none', edit = 'any', ... }
for name, rule in select(1, ...):gmatch('(%a+)=(%a+)') do
  rules[name] = rule
end
-- The : line as typed while its replacement runs (for the history):
-- { line = 'tabn 3', cmd = 'Eclipse tabnext 3', hist = n }, hist being histnr(':') before Neovim
-- recorded the line. Neovim records the line (a new number, also for a line already in the
-- history, which moves to the end) only when it was typed; then the last entry is cmd.
local typed
local refusals = {} -- built-in command name -> function(p) returning why it may not run, or nil
local leaves = {} -- functions(name) returning true to leave that command to Neovim
-- built-in command name -> function(p) returning the :Eclipse words to run instead
-- ({ 'window', 'split', 'below', 'same' }), or nil and why it may not run, or nothing
-- at all to leave the command to Neovim
local translations = {}
-- The reasons eclipse_form found for the command it just decided, by name: its :Eclipse form
-- carries only the name, and the reason may depend on the rest (:2tabclose). Used up at once,
-- by that form, which :Eclipse ++run runs right after deciding it.
local refusing = {}
-- The +cmd of :e +cmd name (:e +10 a.txt, :e + a.txt), waiting for Eclipse to show the
-- file: { [its full path (PATHS canonical)] = '10' }. By file, since one picker action
-- can open several (each with its own line). The attach push of that file's editor runs
-- its entry (GO_TO_LAST_POSITION, take_open_command below), as Vim runs it once the file
-- is read. The next : line drops those left over (Eclipse could not open them).
local open_commands = {}
local BS = string.char(92) -- a backslash (written as one char: in Java source it needs two)
local LINE_BREAK = '[' .. string.char(13, 10) .. ']'
-- The first word of :Eclipse's arguments when eclipse_form wrote the line: the words after
-- it are final (++opt words, a +cmd, the full path) and are not expanded again.
local FINAL = '++expanded'
-- :Eclipse ++run {command}: the one command of a : line, as typed, decided when it runs (see
-- "When each command is decided" above). Written by CmdlineLeavePre for each command of the
-- line that may be Eclipse's; the word after it is that command's text, in hex.
local RUN = '++run'
-- :Eclipse ++linebreak: what a : line with a line break and a command that may be Eclipse's runs
-- instead (see NL below): it only refuses the line.
local BROKEN = '++linebreak'
-- :Eclipse ++uncut: what a : line runs instead when the cut fails its own check (replacement()):
-- it only refuses the line.
local UNCUT = '++uncut'
-- An error of an :Eclipse command stops the rest of its | line, as an error does in Vim (`:e #
-- | echo 1` with no alternate file echoes nothing); :silent! in front still lets it go on.
-- Raised as an error whose value is not a string, so Neovim shows only its text, after its
-- own "Lua :command callback: " (a string would bring a stack traceback). Example: E37.
local function fail(message)
  error(setmetatable({}, { __tostring = function()
    return message
  end }))
end
--- `text` as hex, two digits a byte, and back: the :Eclipse ++run word, which then holds only
--- [0-9a-f] (`q ` is 7120), whatever the command's text holds (|, ", a line break, Ctrl-V).
local function hex(text)
  return (text:gsub('.', function(c)
    return ('%02x'):format(c:byte())
  end))
end
local function unhex(word)
  if word:find('[^0-9a-f]') or #word % 2 == 1 then
    return nil
  end
  return (word:gsub('..', function(h)
    return string.char(tonumber(h, 16))
  end))
end
-- An error's text as fail() gave it, from what vim.cmd() or nvim_command() raised: without Neovim's "Vim:" and
-- "Lua :command callback: " in front, nor a traceback after it.
local function error_text(err)
  local text = tostring(err):gsub('%s*stack traceback:.*$', '')
  return (text:gsub('^.-Lua :command callback: ', ''):gsub('^Vim:', ''):gsub('^Vim%(%a+%):', ''))
end
package.loaded['neovim4eclipse.host_commands'] = {
  refuse = function(name, why)
    refusals[name] = why
  end,
  leave_to_neovim = function(fn)
    leaves[#leaves + 1] = fn
  end,
  translate = function(name, fn)
    translations[name] = fn
  end,
}
local function refused(name, p)
  return refusals[name] and refusals[name](p) or nil
end
local function left_to_neovim(name)
  -- :file renames the attached editor's file (editor/FileRenames), so it is Eclipse's only in an
  -- editor's own document buffer, decided from Neovim's state now: elsewhere (a picker's preview, a
  -- scratch buffer, a page) :file renames that buffer, Neovim's own way, and no file on disk.
  -- LuaScripts.WINDOW_COMMANDS also leaves it to Neovim in any float or side window, whatever
  -- buffer it shows.
  if name == 'file' and vim.b.neovim4eclipse_file == nil then
    return true
  end
  for _, fn in ipairs(leaves) do
    if fn(name) then
      return true
    end
  end
  return false
end
local file_commands = { edit = true, wq = true, xit = true, exit = true, file = true } -- take a file name
-- Of those, the ones that take a +cmd before it: :e[dit] [++opt] [+cmd] {file}, while
-- :wq, :x and :exit take [++opt] [file] only (:help :wq, :help :x). So :x +foo writes
-- the file "+foo" and runs no :foo, as in Vim.
local cmd_commands = { edit = true }
local canonical = package.loaded['neovim4eclipse.paths'].canonical -- PATHS: case, links, separators
-- Runs the +cmd of :e +cmd name as Vim does: + alone goes to the last line, +10 to line
-- 10, +/pat to the first match, any other an Ex command. It is what you typed (a
-- completed file name has its + escaped, so a name never becomes one).
local function run_open_command(command, later)
  local ok, err = pcall(vim.cmd, command == '' and '$' or command)
  if not ok then
    local message = tostring(err):gsub('^Vim:', '')
    local function say()
      vim.api.nvim_echo({ { message } }, true, { err = true })
    end
    -- At once, so that a failed +cmd stops a macro, as any failed command does. Later only
    -- inside nvim_win_call (later: GO_TO_LAST_POSITION, with Neovim in a float), where an
    -- error message would become an error of that call, and show nothing.
    if later then
      vim.schedule(say)
    else
      say()
    end
  end
end
package.loaded['neovim4eclipse.host_commands'].take_open_command = function(file, later)
  -- GO_TO_LAST_POSITION, after the attach push of file's editor: runs a waiting +cmd for
  -- that file, and says whether there was one (then the caret follows Neovim's cursor).
  local key = canonical(file)
  local command = open_commands[key]
  if not command then
    return false
  end
  open_commands[key] = nil
  run_open_command(command, later)
  return true
end
-- A plug-in's split of a file, handed to Eclipse (WINDOW_COMMANDS' open_beside): the new
-- editor starts where the plug-in put the cursor, by the same route as :e +10 name.
package.loaded['neovim4eclipse.host_commands'].open_at = function(file, line, col)
  open_commands[canonical(file)] = ('call cursor(%d, %d)'):format(line, col)
end
-- ui2 leaves a line that ran on the command row, as Neovim does (:set nu stays shown).
-- For a line :Eclipse replaced that would be the replacement (:Eclipse window focus l 0
-- for :wincmd l), so the line as typed is put back. Scheduled: ui2 draws the replacement
-- after the command runs. Only while the row still holds the replacement: a message
-- the command gave since (an error, Eclipse's answer) stays. Plain text: ui2's colors
-- for a : line are its own drawing's.
local function show_typed(line)
  vim.schedule(function()
    local ui2 = package.loaded['vim._core.ui2']
    local buf = ui2 and ui2.bufs and ui2.bufs.cmd
    if not buf or not vim.api.nvim_buf_is_valid(buf) or vim.api.nvim_buf_line_count(buf) ~= 1 then
      return
    end
    local shown = vim.api.nvim_buf_get_lines(buf, 0, 1, false)[1] or ''
    if shown:match('^:Eclipse!? ') then -- :e! runs as :Eclipse! edit
      vim.api.nvim_buf_set_lines(buf, 0, -1, false, { ':' .. vim.fn.strtrans(line) })
    end
  end)
end

-- Defined below; :Eclipse edit, wq, xit, exit and file typed by hand read their name with it,
-- as a : line's is read.
local file_words
-- Defined below: the :Eclipse form of one parsed command, which :Eclipse ++run asks for.
local eclipse_form
local expansions -- defined below with expand(): one expansion per name while a command is decided

-- Puts the line as typed back into the history in place of its replacement (step 3), when Neovim
-- recorded the replacement and nothing has been added since. Twice for each line, harmlessly: in
-- its :Eclipse, so that the line it runs sees the history right, and once the line has run (a
-- scheduled call from CmdlineLeavePre), for a line whose :Eclipse never ran (`:b 999 | q`: E86
-- stops the line before it).
local function put_back(entry)
  if vim.fn.histnr(':') ~= entry.hist and vim.fn.histget(':', -1) == entry.cmd then
    vim.fn.histdel(':', -1)
    vim.fn.histadd(':', entry.line)
  end
end

vim.api.nvim_create_user_command('Eclipse', function(o)
  if typed then
    put_back(typed)
    show_typed(typed.line)
    typed = nil
  end
  local name = o.fargs[1]
  if name == BROKEN and #o.fargs == 1 then
    fail('a line break is not supported on a line with a command for Eclipse; put | between commands')
  end
  if name == UNCUT and #o.fargs == 1 then
    fail('this line cannot be split into its commands safely; put them on lines of their own')
  end
  if name == RUN and #o.fargs == 2 then
    -- One command of the line, decided now that the commands before it have run: the same
    -- decision as at Enter (eclipse_form), but with its file names read now. Its :Eclipse form
    -- runs here, or the command as typed when it is Neovim's after all (a :q in the float a
    -- :wincmd before it went to). An error of either stops the rest of the line (fail).
    local text = unhex(o.fargs[2])
    if not text then
      fail('E474: Invalid argument: ' .. o.fargs[2])
    end
    local ok, p = pcall(vim.api.nvim_parse_cmd, text, {})
    if not ok then
      fail(error_text(p))
    end
    if p.nextcmd ~= '' then
      -- One command only, as written at Enter: vim.cmd(text) must not run a second one.
      fail('E474: Invalid argument: more than one command')
    end
    expansions = {}
    local decided, form = pcall(eclipse_form, p, false)
    expansions = nil
    if not decided then
      fail(error_text(form)) -- a hook's error: one line, as the others
    end
    -- nvim_command, not vim.cmd: it runs the text as one command line, as Neovim runs a typed
    -- one, so a line break escaped in a name stays in it. vim.cmd (nvim_exec2) reads the text as
    -- a script and splits at every line break: `:file a\<line break>lua=...`, a cloned
    -- repository's file completed into :file in a scratch buffer (Neovim's), ran that Lua.
    local ran, err = pcall(vim.api.nvim_command, form or text)
    if not ran then
      local message = error_text(err)
      -- An error of an autocommand the command set off (a plug-in's QuitPre, a BufEnter on the
      -- `buffer N` of :e) begins with Neovim's own context, the event first and then any function
      -- it called: `QuitPre Autocommands for "*"..function F, line 1: Vim(echoerr):boom`. Read at
      -- the start of the text only, up to the first `: Vim(`, where only Neovim writes; a file
      -- name or an argument can only come after it, in the message.
      local event, where, rest = tostring(err):match('^(%u%a+ Autocommands for "[^"]*")([^' .. string.char(10) .. ']-): Vim%(%a*%):(.*)$')
      if event then
        -- A typed line goes on after one, as `:w | q` does after a failed save, so this one does
        -- too. Shown as Neovim shows one (its header, then the message), and in v:errmsg; not as
        -- an error, which would stop the line here. Only :silent! hides it, as in Neovim.
        message = error_text(rest)
        if not (p.mods and p.mods.emsg_silent) then
          vim.api.nvim_echo({ { 'Error in ' .. event .. where .. ':' .. string.char(10) .. message, 'ErrorMsg' } }, true, {})
        end
      elseif not (p.mods and p.mods.emsg_silent) then
        fail(message)
      end
      vim.v.errmsg = message -- :silent! hides it and goes on, and v:errmsg has it, as in Vim
    end
    return
  end
  local why = refusing[name] or refused(name)
  refusing[name] = nil
  if why then
    fail(name .. ': ' .. why)
  end
  if not rules[name] then
    fail('E492: Not an Eclipse command: ' .. name)
  end
  local args = vim.list_slice(o.fargs, 2)
  local command -- the +cmd of :e +cmd name, which Neovim runs itself (open_commands)
  if file_commands[name] then
    if args[1] == FINAL then
      -- The usual way: eclipse_form wrote this line from the : line as typed, and
      -- already made the file name the full path (file_words). Expanding the words
      -- again would be wrong, and dangerous: splitting the arguments
      -- (fargs) turns a completed name's doubled backslash into one, so a backtick after
      -- it was no longer escaped, and expandcmd() ran what followed in a shell (a cloned
      -- repository's file named with a backslash and a backtick, completed into :x).
      table.remove(args, 1)
    else
      -- :Eclipse edit, wq, xit, exit or file typed by hand: the rest of the line as typed
      -- (o.args keeps the escapes, as nvim_parse_cmd's args do; fargs would split the name
      -- at spaces and take a backslash away), read as a : line's name is (file_words), so
      -- that :Eclipse edit a  b opens the file "a  b", as :e a  b does. The hand-typed form
      -- has no completion, so only what you typed is expanded, once.
      local words, why = file_words((o.args:gsub('^%S+%s*', '')), name)
      if not words then
        fail(name .. ': ' .. why)
      end
      args = words
    end
    for i = #args, 1, -1 do
      if cmd_commands[name] and (args[i]:match('^%+[^+]') or args[i] == '+') then
        command = args[i]:sub(2)
        table.remove(args, i)
      end
    end
  end
  vim.rpcnotify(vim.g.neovim4eclipse_channel, 'eclipse_command', name, o.bang, args, vim.api.nvim_get_current_win())
  if command then
    local file = args[#args]
    if file and file:sub(1, 2) ~= '++' and canonical(file) ~= canonical(vim.api.nvim_buf_get_name(0)) then
      open_commands[canonical(file)] = command
    else
      run_open_command(command) -- :e +10, or :e +10 of this file: here, now
    end
  end
end, { nargs = '+', bang = true, bar = true, desc = 'Eclipse carries out an ex command (:Eclipse quit)' })

-- The buffer of the document another editor has open when :e name is for its file, else
-- nil: then Neovim runs :buffer of it (not the :edit as typed; see below). It enters that
-- document's buffer, and Eclipse follows into the file's editor
-- with the window, as for :b and Ctrl-^ (docs/design/WINDOWS.md, E2): the window's jump
-- history and alternate file go along, so Ctrl-O goes back and :e # toggles between
-- the two editors, as in one Vim window. Example: Nested.txt and root.txt open, :e
-- root.txt, :e #, :e #: root.txt, Nested.txt, root.txt. Eclipse still opens a file
-- with no editor yet (only Eclipse can make an editor), and runs :e! name, :e +cmd name
-- and :e ++opt name, and :e of the current file (Neovim's would re-read the buffer).
-- The name is read as :Eclipse reads it (expandcmd, fnamemodify ':p'), and expanded once for
-- both (expand); a # with no alternate file is an error there and matches nothing, so the
-- :Eclipse edit reports it.
-- :buffer, not :edit: the one rule (PATHS) found the buffer, so Neovim must not match the
-- name again its own way. It would not always agree: on Windows a junction to a file not
-- on disk yet gives a new buffer, since Neovim matches such a name as written (found
-- 2026-10-29). :buffer is a jump and sets the alternate file as :edit does.
-- expandcmd() of a file name, once per command: open_document_edited and file_words both read the
-- name of the same :e, and a second expandcmd() would run a `cmd` in it a second time
-- (`:e `date +%s`.txt` ran date twice). `expansions` is a table only while :Eclipse ++run decides
-- one command; any other call (a hand-typed :Eclipse edit) expands anew. Returns ok, and the expansion or
-- the error.
local function expand(raw)
  local known = expansions and expansions[raw]
  if known then
    return known[1], known[2]
  end
  local ok, expanded = pcall(vim.fn.expandcmd, raw, { errmsg = true })
  if expansions then
    expansions[raw] = { ok, expanded }
  end
  return ok, expanded
end

local function open_document_edited(p)
  if p.cmd ~= 'edit' or p.bang or #p.args ~= 1 or p.args[1]:sub(1, 1) == '+' then
    return nil
  end
  local ok, expanded = expand(p.args[1])
  if not ok or expanded == '' then
    return nil
  end
  local target = canonical(vim.fn.fnamemodify(expanded, ':p'))
  local current = vim.api.nvim_get_current_buf()
  for _, b in ipairs(vim.api.nvim_list_bufs()) do
    local file = vim.b[b].neovim4eclipse_file -- a document's buffer (DOCUMENT_BUFFER)
    -- Loaded only: entering a buffer Neovim has not read would run its read instead.
    if b ~= current and file and vim.api.nvim_buf_is_loaded(b) and canonical(file) == target then
      return b
    end
  end
  return nil
end

-- Where the word of s that starts at i ends: the index after it. A backslash keeps the
-- next character in the word (an escaped space, as completion writes my file.txt, is in it).
local function word_end(s, i)
  while i <= #s do
    local c = s:sub(i, i)
    if c == BS then
      i = i + 2
    elseif c:match('%s') then
      return i
    else
      i = i + 1
    end
  end
  return #s + 1
end

-- The words :Eclipse sends for the argument of command `cmd` (:e, :wq, :x, :file), as
-- nvim_parse_cmd gives it (one string, escapes as typed): its ++opt words, its +cmd when the
-- command takes one (:e only; backslashes taken out, as Vim does), and the file as the full path
-- Neovim's own :edit or :write would use (the rest is one name, spaces and all, as for :edit:
-- :e a b is the file "a b"). Returns nil and why when it is refused.
--
-- :file takes no ++opt and no +cmd, in Vim as here: `:file ++p x` names the file "++p x"
-- (Neovim's own :file names the buffer so), and a name without a folder goes beside the file
-- (below).
--
-- The name is expanded here, once, from the parsed form, where a completed name's
-- escapes are as Neovim wrote them: expandcmd() expands what :edit expands (%, #, ~,
-- $HOME; E194 when there is no alternate file for #) and takes the backslashes out
-- (an escaped space a space, an escaped backtick a plain one); fnamemodify(':p') makes it
-- absolute against the window's folder (getcwd(0): the project's root, or a folder
-- you went to with :cd or :lcd), as Neovim's :w other.txt does; vim.fs.normalize
-- resolves ../, without expanding $NAME a second time (a file named x$HOME stays so).
-- Example, editing src/Main.java in /ws/app: `:e notes.txt` and `:e ./notes.txt` give
-- /ws/app/notes.txt, `:wq %:h/Copy.java` /ws/app/src/Copy.java, `:x ++p out/a.txt`
-- { '++p', '/ws/app/out/a.txt' }, `:e +10 a.txt` { '+10', '/ws/app/a.txt' }, and
-- `:x +10 a.txt` { '/ws/app/+10 a.txt' } (no +cmd for :x: the name is all of it).
--
-- A name with a line break is refused: Eclipse cannot show it, and the :Eclipse line
-- would end at it, running the rest of the name as a command (a cloned repository's file
-- named notes, a line break, then lua=os.execute(...)).
function file_words(raw, cmd) -- the local declared above the :Eclipse command
  local with_cmd = cmd_commands[cmd]
  -- :file name without a folder renames the file where it is (beside), as a rename in a file
  -- manager or Eclipse's own does: `:file todo.txt` in src/notes.txt is src/todo.txt.
  -- The folder of the editor's file (its document buffer's name), and none in another buffer: a
  -- picker's preview of lib/x.txt does not put the name in lib/.
  local document = vim.b.neovim4eclipse_file
  local beside = cmd == 'file' and document and vim.fs.dirname(document) or nil
  local words, rest = {}, raw
  while cmd ~= 'file' and rest:match('^%+%+') do -- ++opt words
    local e = word_end(rest, 1)
    words[#words + 1] = rest:sub(1, e - 1)
    rest = (rest:sub(e):gsub('^%s+', ''))
  end
  if with_cmd and rest:sub(1, 1) == '+' then -- +cmd; a backslash before a space keeps it in
    local e = word_end(rest, 1)
    words[#words + 1] = (rest:sub(1, e - 1):gsub(BS .. '(.)', '%1'))
    rest = (rest:sub(e):gsub('^%s+', ''))
  end
  if rest == '' then
    return words
  end
  if rest:find(LINE_BREAK) then
    return nil, 'a file name with a line break is not supported'
  end
  local ok, expanded = expand(rest)
  if not ok then
    return nil, (tostring(expanded):gsub('^Vim:', ''))
  end
  if expanded:find(LINE_BREAK) then
    return nil, 'a file name with a line break is not supported'
  end
  if beside and not rest:match('^[~%%#$<`]') and vim.fn.fnamemodify(expanded, ':t') == expanded then
    -- A name with no folder in it, put beside the file: the folder is joined as a path, never
    -- expanded as text. Not `%:h/` in front of the typed name: expandcmd() would then read the
    -- file's folder as typed text, and a folder named with a backtick (a cloned repository's) ran
    -- its command in a shell when the name had a wildcard character (`:file don't.txt`).
    words[#words + 1] = vim.fs.normalize(vim.fs.joinpath(beside, expanded), { expand_env = false })
    return words
  end
  words[#words + 1] = vim.fs.normalize(vim.fn.fnamemodify(expanded, ':p'), { expand_env = false })
  return words
end

-- The file a split command names ({ '++opt', 'name' } as nvim_parse_cmd gives its args),
-- as :e's name is read (file_words): the full path, or nil when it names none, or nil
-- and why. A +cmd is refused: Eclipse would have to run it in the new editor only.
package.loaded['neovim4eclipse.host_commands'].file_name = function(args)
  local words, why = file_words(table.concat(args, ' '), 'edit') -- [++opt] [+cmd] {file}, as :e
  if not words then
    return nil, why
  end
  local last = words[#words]
  for _, word in ipairs(words) do
    if word:sub(1, 1) == '+' and word:sub(1, 2) ~= '++' then
      return nil, 'a +cmd is not supported here; run it in the new window'
    end
  end
  if not last or last:sub(1, 2) == '++' then
    return nil
  end
  return last
end

-- One word as :Eclipse's line must spell it so that its fargs give the word back: a
-- backslash before each space, backslash, | and " (bar = true takes the one before | and
-- " away, splitting into fargs the one before a space or a backslash). Example:
-- /ws/my file|x gets a backslash before the space and one before the |.
-- Only space and tab split fargs (not the vertical tab and form feed Lua's %s also takes, which
-- would keep a backslash), and Neovim takes away a Ctrl-V and keeps the character after it, so a
-- Ctrl-V is doubled.
local CTRL_V = string.char(22)
local function fargs_word(word)
  return (word:gsub('[ ' .. string.char(9) .. '|"' .. BS .. CTRL_V .. ']', function(c)
    return (c == CTRL_V and CTRL_V or BS) .. c
  end))
end

-- The modifiers of p that :buffer takes, as text in front of it: `:keepalt e a.txt` of an open
-- file runs `keepalt buffer 3`, which keeps the alternate file, as Vim's :keepalt e would.
-- Example: { keepalt = true, silent = true, emsg_silent = true } gives 'keepalt silent! '.
-- Not :noautocmd: Eclipse follows Neovim into the file's editor at BufEnter (SETUP's
-- eclipse_buf_enter), so without it Neovim's window would show the file and Eclipse the old editor.
local BUFFER_MODS = { 'keepalt', 'keepjumps', 'keepmarks', 'keeppatterns', 'lockmarks',
                      'hide', 'confirm', 'unsilent', 'sandbox' }
local function mods_prefix(mods)
  local words = {}
  for _, name in ipairs(BUFFER_MODS) do
    if mods[name] then
      words[#words + 1] = name
    end
  end
  if mods.emsg_silent then
    words[#words + 1] = 'silent!'
  elseif mods.silent then
    words[#words + 1] = 'silent'
  end
  if (mods.verbose or -1) >= 0 then
    words[#words + 1] = mods.verbose .. 'verbose'
  end
  return #words > 0 and table.concat(words, ' ') .. ' ' or ''
end

-- The :Eclipse form of one parsed command (p, from nvim_parse_cmd; what follows a | is
-- not part of it), or nil to leave the command to Neovim. With `dry`, at Enter, only whether
-- the command may be Eclipse's (true or nil), from its name and the shape of its arguments:
-- nothing that the commands before it on the line could change is read then (no file name
-- expanded, no translation asked, no buffer looked up), and :Eclipse ++run decides it for
-- real when it runs.
function eclipse_form(p, dry)
  if dry and (refusals[p.cmd] or translations[p.cmd]) then
    return true
  end
  local why = refused(p.cmd, p)
  if why then
    refusing[p.cmd] = why
    return 'Eclipse ' .. p.cmd -- with any range and arguments: none of it runs
  end
  if not dry and left_to_neovim(p.cmd) then
    return nil -- :q in a floating window: Neovim closes that window (decided when it runs)
  end
  if translations[p.cmd] then
    local words, why = translations[p.cmd](p)
    for _, word in ipairs(words or {}) do
      -- A line break would end the :Eclipse line there and run the rest as a command
      -- (a buffer named after a cloned repository's file with one in its name), as for :e.
      if word:find(LINE_BREAK) then
        words, why = nil, 'a name with a line break is not supported'
        break
      end
    end
    if words then
      return 'Eclipse ' .. table.concat(vim.tbl_map(fargs_word, words), ' ')
    elseif why then
      refusing[p.cmd] = why
      return 'Eclipse ' .. p.cmd -- with any range and arguments: none of it runs
    end
    -- Nothing: the usual handling below (:tabclose alone is the table's tabclose).
  end
  local open = not dry and open_document_edited(p)
  if open then
    -- :e of a file another editor has open: Neovim enters it (see above), with the modifiers
    -- typed before the :e (:keepalt).
    return mods_prefix(p.mods or {}) .. 'buffer ' .. open
  end
  local rule = rules[p.cmd]
  if not rule then
    return nil
  end
  local args = vim.deepcopy(p.args)
  local range = p.range or {}
  if #range > 0 then
    if rule == 'buffers' and #args == 0 then
      -- :3,5bd, :%bd, :bd 3 (a number after :bd is a range too): the listed buffers it covers
      local last = range[2] or range[1]
      for _, b in ipairs(vim.fn.getbufinfo({ buflisted = 1 })) do
        if b.bufnr >= range[1] and b.bufnr <= last then
          args[#args + 1] = tostring(b.bufnr)
        end
      end
      if #args == 0 then
        return nil -- no such buffer: Neovim says so
      end
    elseif rule == 'count' and #args == 0 and #range == 1 then
      args = { tostring(range[1]) } -- :3tabn is :tabn 3
    else
      return nil
    end
  end
  if rule == 'none' and #args > 0 then
    return nil
  end
  if rule == 'name' and #args == 0 then
    return nil -- :file alone shows the file's info, Neovim's
  end
  if rule == 'count' and (#args > 1 or (#args == 1 and not args[1]:match('^%d+$'))) then
    return nil
  end
  if dry then
    return true
  end
  local cmd = 'Eclipse' .. (p.bang and '!' or '') .. ' ' .. p.cmd
  if file_commands[p.cmd] and #args > 0 then
    local words, why = file_words(table.concat(args, ' '), p.cmd)
    if not words then
      refusing[p.cmd] = why
      return 'Eclipse ' .. p.cmd -- without the name: none of it runs
    end
    return cmd .. ' ' .. FINAL .. ' ' .. table.concat(vim.tbl_map(fargs_word, words), ' ')
  end
  if #args > 0 then
    -- As typed: a name keeps its backslashes (one before a space or a %), but
    -- nvim_parse_cmd took away the one before |, " and a line break, so it goes back.
    -- :Eclipse takes a | after it (bar = true): without the backslash, a cloned
    -- repository's file named x|lua(os.execute)(...) ran that Lua when its name was
    -- completed into :e and Enter pressed, and a " began a
    -- comment. :Eclipse gets the backslashed | and " back as | and ", as any command
    -- marked -bar does. A line break would end the line there: refused, as for files.
    local typed_args = {}
    for i, a in ipairs(args) do
      if a:find(LINE_BREAK) then
        refusing[p.cmd] = 'a name with a line break is not supported'
        return 'Eclipse ' .. p.cmd
      end
      typed_args[i] = (a:gsub('[|"]', BS .. '%0'))
    end
    cmd = cmd .. ' ' .. table.concat(typed_args, ' ')
  end
  return cmd
end

-- What the cut keeps as it is and skips before a command: spaces, tabs, colons, and a | with no
-- command before it (`q | | q`), which nvim_parse_cmd would not read. Neovim runs that | as
-- `:print` (`:|`, as in Vi), and so it still does: the text stays. The cut never sees a line
-- break (see NL below), so | is its one separator.
local SKIP = '^[ ' .. string.char(9) .. ':|]+'
local SEPARATOR = '|'
-- A line break, which on a : line (typed as Ctrl-V Ctrl-J) separates commands as | does. Where
-- it ends a command, Neovim's parser and Neovim's run do not always agree (`:g/x/p`, a line break,
-- `q`: the parse keeps the q in :g's argument, the run splits there), so the cut leaves line
-- breaks out altogether: a line with one is refused when any part of it, read between its line
-- breaks and |s, may be Eclipse's (CmdlineLeavePre), and else left to Neovim whole.
local NL = string.char(10)

-- The number of ! in s.
local function bangs(s)
  return select(2, s:gsub('!', ''))
end
-- Whether :write's or :read's arguments are a shell command: a ! first, after any ++opt words
-- (`:w ++enc=utf-8 !cmd`, `:r ++bin !cmd`). A ++opt word ends as Neovim's own reading ends it
-- (getargopt): its name at the first character that is no letter, then a value only after a =,
-- up to white space. So `:r ++bin!cmd` is ++bin and the shell command !cmd, and `:w
-- ++enc=a!b x` writes the file x.
local function shell_args(args)
  local a = table.concat(args, ' ')
  while a:match('^%+%+%a') do
    a = a:gsub('^%+%+%a+', '', 1)
    if a:sub(1, 1) == '=' then
      a = a:gsub('^=%S*', '', 1)
    end
    a = a:gsub('^%s+', '', 1)
  end
  return a:sub(1, 1) == '!'
end

-- The next command of `rest` (the line from where the commands before it end, past SKIP): its
-- text, its parse, what follows it, and whether it is a comment. Neovim's parser decides where
-- it ends (nextcmd). The text is the line's own, up to where the next command begins, its |
-- included. Example: `w  |  q` gives `w  |  `, then `q`. The exceptions, where Neovim's run reads
-- the line otherwise than nvim_parse_cmd says:
-- - :w !cmd and :r !cmd give a | after them to the shell (:help :bar), though nvim_parse_cmd
--   splits there: they take the rest of the line.
-- - :r!cmd is a shell command too, but its parse keeps no trace of the ! (no bang, args without
--   it). A ! in a :read's or :write's text that neither its arguments, its bang nor :silent! hold
--   is taken as such a one, and the rest of the line is given no parse, so that it is refused if
--   a | follows (below), rather than guessed where it ends.
-- - A comment (`" note | q`) takes the rest of the line; nvim_parse_cmd cannot read it.
-- When nvim_parse_cmd cannot read the command (a bare range with a | after it, `3 | q`; an
-- unknown command), the text is the whole rest, with no parse; so it is when the next command is
-- not where the line ends, which Neovim's parser has never given (checked on 0.12.6): no guess
-- where it is.
local function next_command(rest)
  local ok, p = pcall(vim.api.nvim_parse_cmd, rest, {})
  if not ok then
    return rest, nil, '', rest:sub(1, 1) == '"'
  end
  local after = p.nextcmd
  if after ~= '' and rest:sub(-#after) ~= after then
    return rest, nil, ''
  end
  local text = rest:sub(1, #rest - #after)
  if p.cmd == 'write' or p.cmd == 'read' then
    if shell_args(p.args) then
      return rest, p, ''
    end
    local held = bangs(table.concat(p.args, ' ')) + (p.bang and 1 or 0) + (p.mods.emsg_silent and 1 or 0)
    if after ~= '' and bangs(text) > held then
      return rest, nil, ''
    end
  end
  return text, p, after
end

-- The line to run instead of `line`, or nil to leave it alone. Each command of a | chain is looked
-- at, not just the first: in `:w | q` Neovim writes (through Eclipse, the write hook), then Eclipse
-- closes the editor, asking first if the save failed. Without this the q would be Neovim's, and on
-- its last window Neovim would end. Each command that may be Eclipse's becomes `Eclipse ++run
-- {its text, in hex} | ` (no | after the last), and the rest of the line stays byte for byte.
-- Example: `w | q` becomes `w | Eclipse ++run 71`, `q | echo 1` `Eclipse ++run 71207c20 | echo 1`
-- (`q | `: its own | rides in the hex, and the added one ends the :Eclipse), and `q | | q`
-- `Eclipse ++run 71207c20 | | Eclipse ++run 71` (the bare |, Neovim's :print, kept as it was).
-- A part nvim_parse_cmd cannot read with a separator after it becomes one `Eclipse ++run` of the
-- whole rest, which refuses it when it runs (see step 2 above); a comment stays as it is.
-- The line cut into its commands: a list of { skip = the text SKIP took before it, text = its
-- text, p = its parse (nil when it has none), after = what follows it, comment = whether it is a
-- comment }, and last, when the line ends in skipped text, { skip = that text }. Joined, the skips
-- and texts give the line back; replacement() checks it. Example: `q | | q` gives { skip = '', text
-- = 'q | ' }, { skip = '| ', text = 'q' }.
local function cut(line)
  local list, rest = {}, line
  while true do
    local skipped = rest:match(SKIP) or ''
    rest = rest:sub(#skipped + 1)
    if rest == '' then
      if skipped ~= '' then
        list[#list + 1] = { skip = skipped }
      end
      return list
    end
    local text, p, after, comment = next_command(rest)
    list[#list + 1] = { skip = skipped, text = text, p = p, after = after, comment = comment }
    rest = after
  end
end
package.loaded['neovim4eclipse.host_commands'].cut = cut -- for the specs (host_commands_spec.lua)

-- The texts of a cut, skips included, in order: { '', 'q | ', '| ', 'q' } for `q | | q`.
local function cut_texts(list)
  local texts = {}
  for _, c in ipairs(list) do
    texts[#texts + 1] = c.skip
    texts[#texts + 1] = c.text
  end
  return texts
end

--
-- The self-check: the old line's pieces must join to the line itself, and the new line must cut,
-- by Neovim's parser, into the same pieces, each replaced or kept, in order. What it proves is that
-- each replacement (`Eclipse ++run {hex} | `) parses as one command ending at its own |, and that
-- the pieces around it parse as they did, so the new line splits where the old one did by the
-- same parser. It does not compare the parser with Neovim's run of the line: where those disagree
-- (`:w !cmd`, a line break), the rules above decide. When it fails, the line is refused
-- (`:Eclipse ++uncut`), never run cut wrongly.
local function replacement(line)
  local old = cut(line)
  local new, changed = {}, false
  for _, c in ipairs(old) do
    local text = c.text
    if text and ((c.p and eclipse_form(c.p, true)) or (not c.p and not c.comment and text:find(SEPARATOR))) then
      text = 'Eclipse ' .. RUN .. ' ' .. hex(text) .. (c.after ~= '' and ' | ' or '')
      changed = true
    end
    new[#new + 1] = { skip = c.skip, text = text }
  end
  if not changed then
    return nil
  end
  local new_line = table.concat(cut_texts(new))
  if table.concat(cut_texts(old)) ~= line or not vim.deep_equal(cut_texts(cut(new_line)), cut_texts(new)) then
    return 'Eclipse ' .. UNCUT
  end
  return new_line
end

-- Safety net: a :quit that Neovim runs itself (<Cmd>q, vim.cmd.quit(), :let x = 1 | q) closes the
-- editor too. It cannot stop the quit (on the last window Neovim ends anyway). Not for the
-- command-line window, whose :quit closes only that window, nor
-- while Eclipse ends Neovim (:qa!), which the session ignores.
vim.api.nvim_create_autocmd('QuitPre', {
  desc = 'Eclipse closes the editor',
  callback = function()
    -- Nor for a quit left to Neovim (leave_to_neovim): it closes a floating window, whose
    -- buffer may be a document's (a plug-in's preview of another file).
    if vim.fn.getcmdwintype() == '' and not left_to_neovim('quit') then
      vim.rpcnotify(vim.g.neovim4eclipse_channel, 'eclipse_buffer_closed', vim.api.nvim_get_current_buf())
    end
  end,
})

vim.api.nvim_create_autocmd('CmdlineLeavePre', {
  desc = 'Eclipse carries out :w, :q, :e, :tabn ...',
  callback = function()
    -- Only a : line, and only when Enter runs it (v:char is the key that ends the line:
    -- CR or NL, spelled as string.char because a backslash escape is Java's too).
    if vim.fn.getcmdtype() ~= ':' or (vim.v.char ~= string.char(13) and vim.v.char ~= string.char(10)) then
      return
    end
    local line = vim.fn.getcmdline()
    typed = nil -- a line that never got to its :Eclipse (an error before it) left one
    open_commands = {} -- +cmds whose files Eclipse never showed
    refusing = {} -- a line that never got to its :Eclipse (an error before it) left some
    local cmd
    if line:find(NL, 1, true) then
      -- Each part between line breaks and |s is read as a line of its own: a command can begin only
      -- at the line's start, after a | or after a line break, so every place one may begin is
      -- read. One that may be Eclipse's refuses the line. This is stricter than Neovim's own
      -- reading (a | or line break in a string or an escaped name splits a part too), never
      -- looser: a part read out of context (`" | q`, after `:echo "a<line break>`) would hide
      -- the q behind what looks like a comment. A line with none of them runs as typed.
      for part in (line .. NL):gmatch('([^|' .. NL .. ']*)[|' .. NL .. ']') do
        if replacement(part) then
          cmd = 'Eclipse ' .. BROKEN
          break
        end
      end
    else
      cmd = replacement(line)
    end
    if cmd then
      typed = { line = line, cmd = cmd, hist = vim.fn.histnr(':') }
      local entry = typed
      vim.schedule(function()
        put_back(entry)
      end)
      vim.fn.setcmdline(cmd)
    end
  end,
})
