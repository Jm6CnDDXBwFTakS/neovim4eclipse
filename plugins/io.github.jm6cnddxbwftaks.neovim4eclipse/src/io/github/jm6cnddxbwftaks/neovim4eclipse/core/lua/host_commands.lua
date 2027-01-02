-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Hands the ex commands Eclipse carries out (`:w`, `:q`, `:e file`, `:tabn` ...; see
-- `util/HostCommand`) from Neovim's command line to Eclipse. The argument names those commands by
-- Neovim's full name, with what each may have after it and what else this side must know of it
-- (HostCommand.Flag: whether Neovim waits for it, "The wait"; whether it takes a file name or a
-- +cmd; whether it acts on the buffer shown; which write it is), then the largest count and the
-- window commands Neovim waits for (`HostCommand.rulesForNeovim()`), as words:
-- `"edit=any,waits,file,cmd quit=none tabnext=count,waits wq=any,file,on_buffer,write ...
-- @count=999999 @window_waits=focus,split,tab,tabonly,totab"`. HostCommand's table is the one
-- place these are written: what this side checks before it hands a line over and what Eclipse
-- checks are the same rules.
--
-- How
-- 1. `:Eclipse[!] {command} {args}` is a user command that sends `eclipse_command` to Eclipse
--    (`:Eclipse tabnext 3`) with the name, the `!`, the arguments, the window it ran in (the
--    command's origin, `HostCommand.origin`: `:q` typed in a page's window is the page's) and the
--    buffer it ran in (`HostCommand.buffer`: `:q!` right after `:e b.txt` is b.txt's editor's, before
--    Eclipse has followed there). One that opens or switches editors then waits until Eclipse has
--    done it ("The wait", below). Anyone can use it, in a mapping too.
-- 2. Just before a `:` line runs, `CmdlineLeave` passes it through one gate (gate()): a command
--    that may be Eclipse's runs only alone on its line. Two checks, in order:
--    a. A line with no line break that Neovim's parser (`nvim_parse_cmd()`) reads as one command,
--       one that may be Eclipse's, is that command: `:tabn 3`, and also `:terminal make | tee log`
--       and `:e a\|b`, whose `|` belongs to the command (`:terminal` takes the rest of the line,
--       and `\|` is a `|` in a name).
--    b. Else the line is split, by its text alone, at every `|`, line break (Ctrl-V Ctrl-J) and
--       carriage return (Ctrl-V Ctrl-M, after which `:help` runs the rest), the places where a
--       command can begin, and each part is parsed and asked the same. A line
--       with such a part is refused whole, and nothing of it runs: `:w | q` shows "a command for
--       Eclipse must be alone on its line" (`:wq` does the same in one command). Every other line
--       is Neovim's, untouched: `:s/a/b/ | update`, `:echo "a|b"`, a line break between two
--       commands of Neovim's.
--    A line of check a is replaced, with `setcmdline()`, by `:Eclipse ++run {the line, in hex}`:
--    `:tabn 3` becomes `:Eclipse ++run 7461626e2033`, which carries out `tabnext 3`.
--
--    Why a gate rather than cutting the line into its commands: where a command ends is Vim's
--    business, with rules of its own (a `|` in a string or a pattern, `:w !cmd | x` giving the
--    `|` to the shell, `:g` and `:normal` keeping it, a line break that Neovim's parser and its
--    run read differently). Reading the text at every `|` and line break never needs them: it is
--    stricter than Neovim (`:echo "a | q"` is refused, since its part ` q"` reads as `:q`), never
--    looser, so no rule of Vim's can hide an Eclipse command from it. Check a trusts the parser
--    only where it finds an Eclipse command, never to clear a line: `:let x = 1 | q` parses as one
--    `:let` (the parser does not split it, Neovim's run does), and is refused by check b. And
--    what check a passes runs as the one command the parser read: `:Eclipse ++run` parses the
--    text again and refuses a second command. Left to Neovim, a `:q` on
--    the last window would end the embedded Neovim. The cost: a command for Eclipse goes on a
--    line of its own, and a rare line of Neovim's whose text looks like one is refused too
--    (`:s/a\|e/x/`, whose part `e/x/` reads as `:e`).
--
--    When the command is decided. `:Eclipse ++run` decides it when it runs: it parses it again, and
--    eclipse_form says, as data, what becomes of it: Eclipse carries it out at once with the
--    name, `!` and arguments it gives (`:tabn 3` is `tabnext` with `3`, `:q!` `quit` with the
--    `!`; run_eclipse, the same way a hand-typed `:Eclipse tabnext 3` goes), or it runs as typed
--    when it is Neovim's after all (a `:q` left to Neovim in a float). Never as a second command
--    line to be parsed again: a name is passed as the word it is. At Enter only the command's name and the shape of its arguments are read
--    (eclipse_form's `dry`); its file names are read when it runs, as in Vim. The line rides in
--    the :Eclipse line as hex, so that no character of it can end that line or begin another
--    command there: it comes back byte for byte. `:reg :` shows that hex form; the history shows
--    the line as typed (step 3).
--
--    An error of an `:Eclipse` command (a refusal, E194 for a `#` with no alternate file,
--    E37 from the `:buffer` of an open file) is shown as an error, as Vim shows one; `:silent!`
--    in front hides it (fail()). `:Eclipse` typed by hand or in a mapping is a command like any
--    other (`:Eclipse! quit | echo 1`): the gate does not stop it, and an error of it stops the
--    rest of its line, as in Vim.
-- 3. `:Eclipse` puts the line as typed back into the history, in place of its own, so Up in the `:`
--    box recalls `tabn 3`. Only when Neovim put the line into the history: it does for a line you
--    typed, not for one a mapping (`nnoremap <Space>w :w<CR>`) or a macro (`@a`) ran, and then the
--    entry last in the history is an earlier line of yours, which stays. The `:` line is read anew
--    each time one ends, so what one line left never reaches the history at another's; each
--    replaced line is put back once more after it has run (put_back), in case its `:Eclipse` never
--    ran.
-- 4. Refused commands. Other scripts can make a built-in command an error where it must not run,
--    through `package.loaded['neovim4eclipse.host_commands'].refuse(name, why)`: `why(p)`
--    returns the reason, or `nil` to let the command run; `p` is the command as
--    `nvim_parse_cmd()` gives it, or `nil` for an `:Eclipse name` typed or mapped as such. Such a
--    line shows `name: reason` as an error, runs none of the command and tells Eclipse
--    nothing. A built-in command cannot be mapped, so this is the only way to stop one. Example:
--    LuaScripts.WINDOW_COMMANDS refuses `:tabonly!` (`:tabonly` it translates: step 5).
-- 5. Translated commands. `translate(name, fn)`: a built-in command that Eclipse carries out in a
--    form of its own. `fn(p)` returns the words Eclipse carries out instead (the command's name,
--    then its arguments), or `nil` and why the command may not run, or a function that Neovim
--    calls instead of the command (nothing of it reaches Eclipse as a command), or nothing for the
--    usual handling (the table's command of that name, else Neovim). Example: LuaScripts.WINDOW_COMMANDS
--    turns `:vsplit` into `window split left same`, having read `'splitright'`. LuaScripts.FOLDS turns `:3,5fold`, in a
--    buffer whose folds are Eclipse's, into a function that names lines 3-5 to Eclipse. The words go to
--    Eclipse as they are: never written into a line, never expanded again.
--    `file_name(args)` reads a file argument as `:e` reads its name, for such a script.
-- 6. Commands Neovim owns here. `neovim_owns(name, p)` is the one rule for when a command that is
--    Eclipse's elsewhere is Neovim's where it runs, decided from Neovim's state at that moment: in a
--    side window (a float the user entered) `:q`, `:close` and `:file`, and `:bd`, `:wq`, `:x` with
--    no buffer named where the window shows no file; and `:file` in any buffer that is not an
--    editor's document. The command line (eclipse_form), `ZZ` and `ZQ` (LuaScripts.SETUP), the
--    `Ctrl-W q` and `c` keys and `:wincmd q` (LuaScripts.WINDOW_COMMANDS) all ask it.
--
-- Why replace the line rather than cancel it (set `v:event.abort` in `CmdlineLeave`): a cancelled line
-- is not "the last command line", so `@:` would fail with E30, while the replaced one is, and `@:`
-- repeats it. Only `:reg :` shows the replacement. (Checked on Neovim 0.12.6.)
--
-- A file name arrives as a full path (`:e name`, `:wq name`, `:x name`, `:file name`). The rewrite expands it
-- once, from the parsed line, as Neovim's own command would (`expandcmd()`: `%:h/x`, `#`, `~`,
-- escapes taken out) and makes it absolute against the window's folder (`paths.full`), so Eclipse uses the file Neovim would, and `:e x`, `:w x` and `:wq x` mean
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
-- Why `CmdlineLeave`, and not `CmdlineLeavePre` just before it. Both let the line be replaced, but only
-- this one always has the line that runs. The Enter that ends a line can still change it: with
-- `cnoreabbrev Q q`, it expands `:Q` to `:q`. A typed Enter fires `CmdlineLeavePre` before that, and
-- Neovim does not fire it again, so a gate there reads `:Q`, no command it knows, and lets Neovim run
-- the `:q` itself. `CmdlineLeave` fires once, when nothing more can change the line but a handler of
-- the event.
--
-- The handler is the first of its event, made before init.lua is read (util/NvimExecutable.FIRST_HOOKS):
-- an error in one handler of `CmdlineLeave` makes Neovim skip those after it and run the line all the
-- same, so behind a broken one of the user's this gate would never be asked. The price: a line that a
-- later handler changes runs as that one left it, unread here.
--
-- It also says whether the line runs: `v:event.abort` is true for one given up. Enter runs a line, and
-- so does Esc but for one that is typed (`:help c_<Esc>`: in a mapping or a macro, and with `x` in
-- 'cpoptions', Esc runs the line: `nnoremap <Space>q :q<Esc>`). A line given up (a typed Esc, Ctrl-C,
-- Ctrl-\ Ctrl-N) is left as it is, and so is its entry in the history.
--
-- It fires for `:` typed by a mapping, a macro, `:normal` and `feedkeys()` as
-- well, each line on its own, but not for `<Cmd>`, for the commands `:bufdo`, `:windo`, `:tabdo`, `:g` or `:exe`
-- run (`:windo q`, `:exe "q"`), for Lua, for a `:normal` command that is no `:` line (`:normal
-- ZZ`): those reach Neovim. A line Ex mode runs (`1q:`, `:exmode`) does not fire it either (Neovim
-- 0.13 runs each line itself, with `nvim_exec2`), but passes this gate all the same, through
-- LuaScripts.EX_MODE. For the ones that close
-- something there are safety nets, which tell Eclipse but cannot stop Neovim: `QuitPre` here (a
-- `:quit` Neovim runs, told once the window closed or Neovim ends; on its last window Neovim
-- ends), and `BufDelete` / `BufWipeout` on each
-- document buffer (LuaScripts.DOCUMENT_BUFFER_MODULE). Both send `eclipse_buffer_closed`, and
-- Eclipse closes the editor showing that buffer.
--
-- Sent as LuaScripts.HOST_COMMANDS (core/LuaModules runs this file as a chunk of its own).

local rules = {} -- { quit = 'none', edit = 'any', ... }
-- What HostCommand's table says of each command besides its rule (HostCommand.Flag), each a set
-- by name: no list here of its own, so a command added there is known here at once.
local WAITS = {} -- { edit = true, tabnext = true, ... }: the commands Neovim waits for ("The wait")
local file_commands = {} -- { edit = true, wq = true, ... }: take a file name, expanded once (file_words)
-- Of those, the ones that take a +cmd before it: :e[dit] [++opt] [+cmd] {file}, while
-- :wq, :x and :exit take [++opt] [file] only (:help :wq, :help :x). So :x +foo writes
-- the file "+foo" and runs no :foo, as in Vim.
local cmd_commands = {}
-- Act on the buffer shown: in a side window that is the window's own, and Eclipse would close,
-- save or discard the editor behind it (:bd! in a hover lost the editor's changes; neovim_owns).
local ON_BUFFER = {}
local WRITE_QUIT = {} -- { wq = 'write', xit = 'update', ... }: Neovim's write before the quit (write_quit)
local WINDOW_WAITS = {} -- { split = true, ... }: the :Eclipse window commands it waits for
local COUNT_MAX -- the largest count a 'count' command takes
for word in select(1, ...):gmatch('%S+') do
  local name, rule, flags = word:match('^(%a+)=(%a+)(.*)$')
  if name then
    rules[name] = rule
    local has = {}
    for flag in flags:gmatch(',([%a_]+)') do
      has[flag] = true
    end
    WAITS[name] = has.waits
    file_commands[name] = has.file
    cmd_commands[name] = has.cmd
    ON_BUFFER[name] = has.on_buffer
    WRITE_QUIT[name] = has.write and 'write' or has.update and 'update' or nil
  elseif word:match('^@count=') then
    COUNT_MAX = tonumber(word:match('=(%d+)$'))
  elseif word:match('^@window_waits=') then
    for verb in word:match('=(.*)$'):gmatch('%a+') do
      WINDOW_WAITS[verb] = true
    end
  end
end
assert(COUNT_MAX, 'HostCommand.rulesForNeovim() names no @count')
-- Whether `word` is a count a 'count' command takes, by HostCommand's rule: digits, at most
-- COUNT_MAX (HostCommand.isCount). Example: '3' and '007' are; '1234567' and '3x' are not, and
-- stay Neovim's (:tabn 1234567 says E475 there).
local function is_count(word)
  return word:match('^%d+$') ~= nil and tonumber(word) <= COUNT_MAX
end
-- The : line as typed while its replacement runs (for the history):
-- { line = 'tabn 3', cmd = 'Eclipse tabnext 3', hist = n }, hist being histnr(':') before Neovim
-- recorded the line. Neovim records the line (a new number, also for a line already in the
-- history, which moves to the end) only when it was typed; then the last entry is cmd.
local typed
local refusals = {} -- built-in command name -> function(p) returning why it may not run, or nil
-- built-in command name -> function(p) returning the :Eclipse words to run instead
-- ({ 'window', 'split', 'below', 'same' }), or nil and why it may not run, or nothing
-- at all to leave the command to Neovim
local translations = {}
-- The +cmd of :e +cmd name (:e +10 a.txt, :e + a.txt), waiting for Eclipse to show the
-- file: { [its full path (PATHS canonical)] = '10' }. By file, since one picker action
-- can open several (each with its own line). The attach push of that file's editor runs
-- its entry (GO_TO_LAST_POSITION, take_open_command below), as Vim runs it once the file
-- is read. The next : line drops those left over (Eclipse could not open them).
local open_commands = {}
local BS = string.char(92) -- a backslash (written as one char: in Java source it needs two)
-- A line break, which on a : line (typed as Ctrl-V Ctrl-J) separates commands as | does.
local NL = string.char(10)
-- Every character after which some command of Vim's runs the next one: |, a line break, and a
-- carriage return (Ctrl-V Ctrl-M), which `:help` ends its argument at too (`:help x^Mq` runs the
-- q). A pattern class, for the gate's split.
local SEPARATORS = '|' .. string.char(13, 10)
local LINE_BREAK = '[' .. string.char(13, 10) .. ']'
-- :Eclipse ++run {command}: the one command of a : line, as typed, decided when it runs (see
-- "When the command is decided" above). Written by the gate for a line that is one command that
-- may be Eclipse's; the word after it is the line, in hex.
local RUN = '++run'
-- :Eclipse ++alone: what a : line of several commands, one of them maybe Eclipse's, runs instead
-- (gate()): it only refuses the line.
local ALONE = '++alone'
local ALONE_MESSAGE = 'a command for Eclipse must be alone on its line; put the others on lines of their own'
-- An error of an :Eclipse command is shown as an error, and stops the rest of its | line, as an
-- error does in Vim (a hand-written `:Eclipse edit # | echo 1` with no alternate file echoes
-- nothing; a typed line has nothing after its :Eclipse); :silent! in front hides it.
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
-- "Lua :command callback: " in front, nor the plug-in's chunk and line (`neovim4eclipse/core/lua/host_commands.lua:640: `,
-- which Lua puts in front of an error a Neovim function raised in a function of the plug-in's chunk;
-- a user plug-in's own location stays), nor a traceback after it.
local function error_text(err)
  local text = tostring(err):gsub('%s*stack traceback:.*$', '')
  return (text:gsub('^.-Lua :command callback: ', ''):gsub('^neovim4eclipse/core/lua/[^%s:]+%.lua:%d+: ', '')
    :gsub('^Vim:', ''):gsub('^Vim%(%a+%):', ''))
end
package.loaded['neovim4eclipse.host_commands'] = {
  refuse = function(name, why)
    refusals[name] = why
  end,
  translate = function(name, fn)
    translations[name] = fn
  end,
}
local function refused(name, p)
  return refusals[name] and refusals[name](p) or nil
end
-- :detach and :connect (Neovim 0.13) close the channel of the UI they run in, here Eclipse's,
-- and keep Neovim running for a terminal to attach to later (`:connect` attaches to another
-- Neovim first): the editors would be left without one. Refused on the : line, with or without
-- `!` and a range. One run past it (a <Cmd> mapping, vim.cmd) ends the session instead, and
-- Eclipse starts a new Neovim for the editors at once (NeovimConnection's end of the channel).
refusals.detach = function()
  return "Eclipse's editors need their Neovim; to start a new one, use Neovim > Restart Neovim"
end
refusals.connect = function()
  return "Eclipse's editors stay on their own Neovim; another one can be reached from a terminal"
end
local canonical = package.loaded['neovim4eclipse.paths'].canonical -- PATHS: case, links, separators
local full = package.loaded['neovim4eclipse.paths'].full -- absolute, a leading ~ kept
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
-- ui2 leaves a line that ran on the command row, as Neovim does (:set nu stays shown). The
-- replacement comes too late to be drawn (CmdlineLeave), so the row keeps the line as typed. Only a
-- plug-in that redraws in a CmdlineLeave of its own, after this one, has it drawn
-- (:Eclipse ++run 77696e636d64206c for :wincmd l); then the line as typed is put back. Scheduled, to
-- come after that drawing. Only while the row still holds the replacement: a message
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

-- The wait
-- A command that opens or switches editors is over, in Vim, when the buffer is entered: in
-- `:e new.txt`, `ihello`, `:w`, all typed ahead or in one mapping, the rest is new.txt's. Eclipse does
-- these, on its own thread, and Neovim would go on in the old file meanwhile (the hello went into it,
-- and the :w saved it). So the command waits here until Eclipse answers (answered, below): once
-- Eclipse has carried it out and Neovim is in the editor in front (editor/CommandAnswers).
--
-- vim.wait, not vim.rpcrequest: it holds the keys typed ahead while Neovim goes on answering Eclipse,
-- which must make the new editor's buffer and window meanwhile. In a vim.rpcrequest Neovim answers no
-- nvim_get_mode, which Eclipse asks after every key, and the two would wait for each other.
--
-- Only for a `:` line, by itself: the command :Eclipse ++run runs (may_wait), whose keys come after it.
-- Everything else that sends a command goes on at once, as it must:
-- - A script Eclipse sends (Toggle Split Editor, the +cmd of an attach): Eclipse waits for its end, and
--   its input thread, held by that, could never send the answer.
-- - An autocommand, or anything run while another command waits (a timer): Neovim is in the middle of
--   something Eclipse's answer may need to be over.
-- - The command-line window: Eclipse draws it and sends it every key while it is open; an editor
--   attached meanwhile would take Neovim out of it.
-- - `<Cmd>`, the Ctrl-W keys, Lua: as before the wait, what follows may run in the old file.
--
-- Not for the commands that close something: Eclipse may ask about changes, and Neovim would wait as
-- long as the question is open. Which file those act on, the buffer sent along says. (:tabonly is one
-- that also switches, so it waits; a question it asks ends the wait at the limit.)
--
-- Without an answer in time (Eclipse is busy for seconds, or asks something), at Ctrl-C, and when
-- Eclipse has something in front that Neovim does not drive (a form page), the keys typed ahead are
-- dropped, never typed into the old file; a command Eclipse never carried out (its answer's error is
-- WaitAnswer.NOT_CARRIED_OUT) is failed with that error, so the dropped keys are explained. One
-- exception: in a :normal or a feedkeys(keys, 'x') only the keys inside can be dropped, since Neovim
-- keeps the ones outside where no script can reach them.
package.loaded['neovim4eclipse.host_commands'].wait_ms = 8000 -- a field, for the specs of the wait
local LOOK_MS = 5
-- Bounded: inside :normal and feedkeys(keys, 'x') getchar(0) never says there is no key left (it
-- gives an Esc for ever), and the loop would not end.
local MOST_KEYS = 10000
local NO_ANSWER = 'Eclipse did not answer in time; the keys typed since were dropped'
local running_line = false -- while :Eclipse ++run runs its command
local waiting = nil -- the id of the command that waits now; one at a time (may_wait)
local last_id = 0
local answer = nil -- { error, go_on } of the command that waits
-- How many waits ended with Eclipse's answer that Neovim is in the editor in front: for Ex mode,
-- which opens again only then (`answers()`, LuaScripts.EX_MODE).
local answers = 0
package.loaded['neovim4eclipse.host_commands'].answers = function()
  return answers
end
package.loaded['neovim4eclipse.host_commands'].answered = function(id, err, go_on)
  if id == waiting then -- one that has given up is gone
    answer = { err, go_on }
  end
end
local function may_wait()
  -- Not in the command-line window: found by the current window's type, since getcmdwintype()
  -- names one open anywhere (Neovim 0.13 lets Ctrl-W leave it open).
  return running_line and not waiting and vim.fn.win_gettype() ~= 'command'
    and not vim.fn.state('x'):find('x', 1, true)
end
local function drop_keys()
  for _ = 1, MOST_KEYS do
    if vim.fn.getchar(0) == 0 then
      return
    end
  end
end
local function wait_for_answer()
  local ok, how = vim.wait(package.loaded['neovim4eclipse.host_commands'].wait_ms, function()
    return answer ~= nil
  end, LOOK_MS)
  local err, go_on = unpack(answer or {})
  waiting, answer = nil, nil
  if not (ok and go_on) then
    drop_keys()
  end
  if not ok then
    fail(how == -2 and 'Interrupted' or NO_ANSWER)
  elseif err ~= '' then
    fail(err)
  end
  if go_on then
    answers = answers + 1
  end
end
-- Whether the current buffer is a file's: a document's, or one Eclipse opens an editor for
-- (PROJECT_FILES). Not a float's scratch buffer, a picker's prompt or a page.
-- What a float may keep of :bd, :wq, :x and ZZ (window_commands.lua, setup.lua).
local function in_file()
  local buf = vim.api.nvim_get_current_buf()
  local documents = package.loaded['neovim4eclipse.document_buffer']
  local files = package.loaded['neovim4eclipse.project_files']
  return documents ~= nil and documents.is_document(buf) or files ~= nil and files.file_of(buf) ~= ''
end
-- The number of the one buffer a name with a backslash means after :bd on Windows, or -1. The backslash
-- separates folders there, and <Tab> writes one before a quote or a space too: `a[1]\'s.txt` is the file
-- a[1]'s.txt, or 's.txt in the folder a[1]. A buffer is meant when the name is its own, from the current
-- folder, from ~, in full or as Neovim has it (bufname(), which <Tab> writes: `:cd` leaves some buffers the
-- name they had, and `..\a.txt` is one until then), with a separator for each separator and, between them, no
-- backslash that fnameescape() does not write there. It may be missing: the parser takes away the one
-- before a space, and <Tab> writes none before % and #. A path that ':p' makes the buffer's, every
-- backslash in it a separator, counts too (`.\two.txt`). With more than one such buffer, none is meant. So `sub\x.txt` is
-- never subx.txt, and it is never read as a pattern (`a[1]\'s.txt` is a1's.txt to one). Any number of
-- separators in a row is one: the parser makes one backslash of two. A name that ends in a backslash is
-- refused: the space after it may be part of the name (`sub\\ x.txt`, as <Tab> writes ` x.txt` in sub),
-- and the parser made two names of it, `sub\` and another file's x.txt. Part of a name
-- needs a / instead, and so may another case of it. Ctrl-V is left out, as in buffer_named().
local function buffer_written(name)
  local seps = '[' .. BS .. '/]+'
  local function plain(path)
    return (path:gsub(string.char(22), ''):gsub(seps, '/'))
  end
  local typed = name:gsub(string.char(22), '')
  if typed:sub(-1) == BS then
    return -1
  end
  local function written(path)
    local rest = typed
    -- The path's own separators are / here, so a backslash fnameescape() gives back is its own.
    for escape, char in vim.fn.fnameescape(plain(path)):gmatch('(' .. BS .. '?)(.)') do
      local here = rest:match(char == '/' and '^' .. seps or '^' .. (escape ~= '' and BS .. '?' or '') .. vim.pesc(char))
      if not here then
        return false
      end
      rest = rest:sub(#here + 1)
    end
    return rest == ''
  end
  local full = plain(vim.fn.fnamemodify(name, ':p'))
  local meant = vim.tbl_filter(function(buf)
    local of = vim.api.nvim_buf_get_name(buf)
    return of ~= '' and (plain(of) == full or written(of) or written(vim.fn.bufname(buf))
      or written(vim.fn.fnamemodify(of, ':.')) or written(vim.fn.fnamemodify(of, ':~')))
  end, vim.api.nvim_list_bufs())
  return #meant == 1 and meant[1] or -1
end
-- The number of the one buffer `name` names after :bd, or -1. On Windows a name with a backslash is
-- buffer_written()'s. Any other is asked in this order:
-- 1. `%`, `#`, `#3`: bufnr()'s. `$` is no buffer to :bd, and the last one to bufnr().
-- 2. A buffer's whole name, as <Tab> writes it. With a backslash in it, backslashes are left out on both
--    sides: only <Tab> and the parser know which of them escape, and the parser took some away. So the
--    buffer <Tab> named always counts, and when another one does too (`[id].tsx`, and the same with a
--    backslash in it), none is meant. Ctrl-V is left out always: the parser takes it away, and <Tab>
--    writes it as it is. Read as a pattern, such a name is another file's: `{Main,x}.java` is
--    Main.java's too, and `Main.java\\`, for a file whose name ends in a backslash.
-- 3. Else a unique part of a name, as Vim reads it (bufnr()). Not with a backslash: what it escaped is
--    not known.
-- The names are compared as text, not as paths (PATHS): <Tab> wrote the one from the other. A path
-- spelled in another way is 3's.
local function buffer_named(name)
  if name == '$' then
    return -1
  end
  local escapes = name:find(BS, 1, true) ~= nil
  if escapes and vim.fn.has('win32') == 1 then
    return buffer_written(name)
  end
  if not name:find('^[%%#]') then
    local function text(path)
      path = path:gsub(string.char(22), '') -- Ctrl-V
      return escapes and path:gsub(BS, '') or path
    end
    local meant = text(vim.fn.fnamemodify(name, ':p'))
    local whole = vim.tbl_filter(function(buf)
      local of = vim.api.nvim_buf_get_name(buf)
      return of ~= '' and text(of) == meant
    end, vim.api.nvim_list_bufs())
    if #whole > 0 then
      return #whole == 1 and whole[1] or -1
    end
  end
  return escapes and -1 or vim.fn.bufnr(name)
end
-- The one buffer-name rule for every command that names a buffer: :bd (tell below), :sbuffer and
-- Ctrl-W ^ (LuaScripts.WINDOW_COMMANDS), so that `:bd x` and `:sb x` mean the same buffer.
package.loaded['neovim4eclipse.host_commands'].buffer_named = buffer_named
-- Sends one command to Eclipse: every command goes through here. A command that names the file it runs
-- in (`:e +10 %`) does not wait: Neovim is there already, and its +cmd runs at once.
-- A buffer named after :bd is a number from here on: `%`, `#` or part of a name is what it is now, and
-- Eclipse, asking later, would get the buffer Neovim has gone to since. With one that names no buffer, or
-- more than one, nothing is closed (Vim closes those named before it): `:bd! my file.txt`, its space not
-- escaped, is two names, and "file.txt" may be part of another file's. A buffer named twice is sent
-- once: the second close would be its clone's (Window > Editor > Clone).
local function tell(name, bang, args)
  if rules[name] == 'buffers' then
    local buffers = {}
    for _, arg in ipairs(args) do
      local ref = (arg:gsub('^0+(%d)', '%1')) -- 02 is 2
      if not arg:match('^%d+$') then
        local buf = buffer_named(arg)
        if buf <= 0 then
          fail('E94: No matching buffer for ' .. arg)
        end
        ref = tostring(buf)
      end
      if not vim.list_contains(buffers, ref) then
        buffers[#buffers + 1] = ref
      end
    end
    args = buffers
  end
  local file = args[#args]
  local here = name == 'edit' and (not file or file:sub(1, 2) == '++'
      or canonical(file) == canonical(vim.api.nvim_buf_get_name(0)))
  local opens = WAITS[name] and not here or name == 'window' and WINDOW_WAITS[args[1]] or false
  local id = 0
  if opens and may_wait() then
    last_id = last_id + 1
    id, waiting, answer = last_id, last_id, nil
  end
  vim.rpcnotify(vim.g.neovim4eclipse_channel or 0, 'eclipse_command', name, bang, args, vim.api.nvim_get_current_win(),
    vim.api.nvim_get_current_buf(), id, package.loaded['neovim4eclipse.host_commands'].wait_ms)
  if id > 0 then
    wait_for_answer()
  end
end
package.loaded['neovim4eclipse.host_commands'].tell = tell
package.loaded['neovim4eclipse.host_commands'].in_file = in_file
-- Whether Neovim, not Eclipse, carries out command `name` (Neovim's full name) here, now: the one
-- rule every route asks (the header, step 6). `p` is the command as nvim_parse_cmd() gives it, or
-- nil for a key (ZZ is `xit`, ZQ and Ctrl-W q `quit`, Ctrl-W c `close`), which names no buffer.
-- Decided from Neovim's state when the command runs (its current window and buffer), never from a
-- copy kept along the way. Examples: `:q` in an entered hover float closes the float (Neovim's), in
-- the editor's window the editor (Eclipse's); `:bd 3` in the float is still for buffer 3's editor.
local function neovim_owns(name, p)
  -- :file renames the attached editor's file (editor/FileRenames), so it is Eclipse's only in an
  -- editor's own document buffer: elsewhere (a picker's preview, a scratch buffer, a page) :file
  -- renames that buffer, Neovim's own way, and no file on disk.
  if name == 'file' and vim.b.neovim4eclipse_file == nil then
    return true
  end
  local windows = package.loaded['neovim4eclipse.windows'] -- WINDOWS, which a session always has
  if not (windows and windows.is_side_window(0)) then
    return false
  end
  if ON_BUFFER[name] then
    -- Not with a buffer named (:bd 3, :3bd), which may be a document, nor in a float that shows a
    -- file (a plug-in's preview): the command is then for that file's editor, which Eclipse finds by
    -- the buffer, or refuses when none is open. Neovim would delete a document's buffer under its
    -- editor, and :wq of a file it did not read (PROJECT_FILES: a link to a pipe, a name with a line
    -- break) would write the empty buffer over it.
    local named = name:sub(1, 1) == 'b' and p ~= nil and (#(p.args or {}) > 0 or #(p.range or {}) > 0)
    return not named and not in_file()
  end
  -- :file too: in a side window it would rename the attached editor's file, not the buffer shown
  -- there (a plug-in's float may show another editor's document buffer).
  return name == 'quit' or name == 'close' or name == 'file'
end
-- Looked up in the module by eclipse_form, so that a spec can stand in for a side window.
package.loaded['neovim4eclipse.host_commands'].neovim_owns = neovim_owns

-- Defined below: the :Eclipse form of one parsed command, which :Eclipse ++run asks for.
local eclipse_form
-- Defined below: whether a part of the text, split at every | and line break, may be Eclipse's.
local any_part_eclipse
local expansions -- defined below with expand(): one expansion per name while a command is decided

-- Puts the line as typed back into the history in place of its replacement (step 3), when Neovim
-- recorded the replacement and nothing has been added since. More than once for a line, harmlessly: in
-- its :Eclipse, so that the line it runs sees the history right; and, in case its :Eclipse never ran,
-- once the line has run (a scheduled call from CmdlineLeave) or as the next one begins (CmdlineEnter),
-- whichever is first. It never runs for a line Neovim skips (the q in `:if 0`, `q`, `endif`), and for one
-- that a plug-in's own CmdlineLeave, run after this one, changes or gives up.
local function put_back(entry)
  if vim.fn.histnr(':') ~= entry.hist and vim.fn.histget(':', -1) == entry.cmd then
    vim.fn.histdel(':', -1)
    vim.fn.histadd(':', entry.line)
  end
end

-- What <Tab> offers on an :Eclipse line: the commands of the table (`:Eclipse tabf<Tab>` gives
-- `tabfirst`), for the first word only. File names never, and that is what keeps completion safe:
-- every candidate is a name of the table, which is letters, so none can end the line, begin a
-- command or be expanded. A file's name can (a cloned repository's, with a backtick or a `|`), and a
-- name after `:Eclipse edit` is read as typed, expanded once; `:e <Tab>` completes files, with
-- Neovim's own escaping. Not `window`: its words are LuaScripts.WINDOW_COMMANDS's.
--
-- Where the word is, Neovim's parser says, as for the command itself: the line up to the word, with
-- an `x` for it, must be a command with that one argument (Neovim asks only for an :Eclipse).
-- `silent! Eclipse q` is one, `Eclipse edit q` is not. It only reads: it runs no command and tells
-- Eclipse nothing.
local function complete_name(lead, line, pos)
  local ok, p = pcall(vim.api.nvim_parse_cmd, line:sub(1, pos - #lead) .. 'x', {})
  while ok and p.nextcmd ~= '' do -- tabnext | Eclipse q
    ok, p = pcall(vim.api.nvim_parse_cmd, p.nextcmd, {})
  end
  if not ok or #p.args ~= 1 then
    return {}
  end
  local names = vim.tbl_filter(function(name)
    return name ~= 'window' and vim.startswith(name, lead)
  end, vim.tbl_keys(rules))
  table.sort(names)
  return names
end

-- Carries out Eclipse's command `name` with its final arguments (a file name already the full
-- path, ++opt words and a +cmd as words of their own): the one way both a decided : line
-- (:Eclipse ++run) and a hand-typed :Eclipse go. A +cmd (:e +10 a.txt) is Neovim's to run once
-- the file is shown (open_commands), or at once when the file is this one.
-- :wq, :x and :exit (and ZZ, which is :x): Neovim writes, as `:w` and `:update` would, then the
-- editor closes as `:q` would, only once the write went through. The write is Neovim's own
-- command, so it is the one `:w` is: the document buffer's write hook asks Eclipse to save the
-- editor, or to write a copy under another name (an untitled editor is saved as that file), with
-- `++p` and the other `++opt` words, and Neovim's own checks (E13 for an existing file without
-- `!`, E139 for a file another buffer has) come first. The name is passed as one argument, the
-- `++opt` words in front, with no file name expansion or `|` (it is final: file_words read it
-- once). Which writes: `:wq` always (`:write`), `:x` and `:exit` only a changed buffer
-- (`:update`), as in Vim. Closing: only when a write of this buffer was recorded during the
-- command (Eclipse's, document_buffer's `writes`; or BufWritePost, should a document's write
-- ever be Neovim's own), or when `:x` had nothing to write; never because no error was raised,
-- since under `:silent!` a failed write raises nothing. So `:wq!` after a failed write keeps the
-- editor and its text, as Neovim keeps its window. Then `:q` with the command's `!`: `:wq
-- other.txt` writes the copy and asks about the editor's own changes (where Vim says E37), `:wq!
-- other.txt` discards them, as Vim's does.
local neovim_writes = {} -- buffer -> BufWritePost count: writes Neovim made itself (not a document's)
vim.api.nvim_create_autocmd('BufWritePost', {
  group = vim.api.nvim_create_augroup('neovim4eclipse_write_quit', { clear = true }),
  callback = function(ev)
    neovim_writes[ev.buf] = (neovim_writes[ev.buf] or 0) + 1
  end,
})
local function write_quit(name, bang, args)
  local buf = vim.api.nvim_get_current_buf()
  local documents = package.loaded['neovim4eclipse.document_buffer']
  if not (documents and documents.is_document(buf)) then
    -- Not an editor's document: Neovim writes nothing, and Eclipse decides as it always did. A
    -- page closes (:x) or refuses (:wq: a page is no file; util/PageCommands); a file no editor
    -- shows (a picker's preview, a link to nothing) is refused, where Neovim's own :wq would write
    -- its buffer over the file.
    tell(name, bang, args)
    return
  end
  local function writes()
    return documents.writes(buf) + (neovim_writes[buf] or 0)
  end
  local wrote = false
  if WRITE_QUIT[name] == 'write' or vim.bo[buf].modified then -- :wq writes even unchanged
    local before = writes()
    local cmd = { cmd = WRITE_QUIT[name], bang = bang, magic = { file = false, bar = false } }
    if #args > 0 then
      cmd.args = { table.concat(args, ' ') } -- `++p /ws/a b.txt`: one argument, read as :w reads its line
    end
    local ok, err = pcall(vim.api.nvim_cmd, cmd, {})
    if not ok then
      -- The write hook's error comes with Neovim's context in front (`..BufWriteCmd Autocommands
      -- for "<buffer=3>": Vim(append):E513: ...`): shown as the command's own error, one line, as
      -- a failed :wq is, not as an autocommand's, which would not stop a mapping.
      local text = tostring(err)
      fail(error_text(text:match('^[^' .. string.char(10) .. ']-Autocommands for "[^"]*": Vim%(%a*%):(.*)$') or text))
    end
    if writes() == before then
      return -- not written (an error :silent! hid): the editor stays
    end
    wrote = true
  end
  -- The ! goes on only after a write: `'modified'` follows Eclipse's dirty flag a moment late,
  -- so an `:x!` that found nothing to write may meet a change Eclipse made meanwhile (a quick fix
  -- from another editor), which a :q! would throw away. Without the !, Eclipse asks about it.
  tell('quit', bang and wrote, {})
end
package.loaded['neovim4eclipse.host_commands'].write_quit = write_quit

-- The changed files only Neovim holds: { buf, name } of every changed buffer of a file but the documents',
-- which are Eclipse's. `:cfdo %s/foo/BAR/` over closed files leaves such buffers. The one answer to what
-- `:wa` writes, what stops `:qa`, and what Eclipse names before it ends Neovim (own_changed_names).
local function own_changed()
  local documents = package.loaded['neovim4eclipse.document_buffer']
  local own = {}
  for _, buf in ipairs(vim.api.nvim_list_bufs()) do
    local name = vim.api.nvim_buf_get_name(buf)
    if name ~= '' and vim.api.nvim_buf_is_loaded(buf) and vim.bo[buf].modified and vim.bo[buf].buftype == ''
        and not documents.is_document(buf) then
      own[#own + 1] = { buf = buf, name = name }
    end
  end
  return own
end
package.loaded['neovim4eclipse.host_commands'].own_changed_names = function()
  return vim.tbl_map(function(file)
    return file.name
  end, own_changed())
end
local function unwritten_error(name)
  return 'E162: No write since last change for buffer "' .. vim.fn.strtrans(name) .. '"' -- on one line
end

-- :qa closes nothing while Neovim holds such a file: E162 names it, as Vim's :qa does. Eclipse asks about
-- its editors' changes, but knows nothing of these, and with the last editor gone nothing would show that
-- they are still there. `:qa!` drops them. Neovim runs on after Eclipse's `:qa`, so without that the next
-- `:wa` would write what the user threw away. Dropped as `:bunload!` does: the text goes, the buffer keeps
-- its number and marks, and the file is read again when needed. One in a window (a plug-in's float shows it)
-- is read again at once, as `:edit!` does: an unload would close the window, and fails for the last one. One
-- that cannot be dropped (E937: a plug-in's handler runs in it) stops the command, too.
local QUIT_ALL = { qall = true, quitall = true }
local function quit_own(bang)
  for _, file in ipairs(own_changed()) do
    if not bang then
      return unwritten_error(file.name) .. ' (add ! to override)'
    end
    if vim.api.nvim_buf_is_loaded(file.buf) then -- else an autocommand of the one before took it along
      local ok, err
      if #vim.fn.win_findbuf(file.buf) > 0 then
        ok, err = pcall(vim.api.nvim_buf_call, file.buf, function()
          vim.api.nvim_cmd({ cmd = 'edit', bang = true }, {})
        end)
      else
        ok, err = pcall(vim.api.nvim_buf_delete, file.buf, { force = true, unload = true })
      end
      -- By the buffer, not by the error: a plug-in's BufUnload handler may fail after the text is gone.
      if vim.api.nvim_buf_is_loaded(file.buf) and vim.bo[file.buf].modified then
        return ok and unwritten_error(file.name) or error_text(err)
      end
    end
  end
end

-- :wa, :wqa and :xa: Eclipse saves its editors, but a file Neovim changed that no editor shows is only
-- in its buffer (`:cfdo %s/foo/BAR/` over closed files), so Neovim writes those itself first, as its own
-- `:update` in the :cfdo would (own_changed).
-- All are tried, as Vim's :wa does; returns the first error (E45 for a read-only file), or nil when each
-- one is written. Written means that the buffer is no longer changed, never only that no error was
-- raised: `n` at Neovim's "Do you really want to write to it" (the file changed on disk) raises none, nor
-- does an error under `:silent!`, and `:wqa` would then close the editors and end the text with Neovim.
--
-- Not written at all, and an error too:
--   a file whose text Neovim did not read (project_files `unread`: a pipe, a name with a line break): its
--   buffer is empty but for the change, so the write would empty the file, or wait at the pipe for ever;
--   without `!`, a file made since Neovim opened its name as a new one (`made_since`; E13, as in Vim);
--   without `!`, a link to a missing file, which a cloned repository can point anywhere: the same rule as
--   for an editor's (editor/DanglingLinks).
local WRITE_ALL = { wall = true, wqall = true, xall = true }
local function write_one(buf, name, bang)
  local files = package.loaded['neovim4eclipse.project_files']
  if files and files.unread(buf) then
    return 'E212: Can\'t open file for writing: "' .. name .. '" was not read either'
  end
  if files and not bang and files.made_since(buf) then
    return 'E13: File exists (add ! to override): "' .. name .. '"'
  end
  local link = vim.uv.fs_lstat(name)
  if not bang and link and link.type == 'link' and not vim.uv.fs_stat(name) then
    return '"' .. name .. '" is a link to a file that does not exist; add ! to write there'
  end
  local ok, err = pcall(vim.api.nvim_buf_call, buf, function()
    vim.api.nvim_cmd({ cmd = 'write', bang = bang }, {})
  end)
  if not ok then
    return error_text(err)
  end
  if vim.api.nvim_buf_is_valid(buf) and vim.bo[buf].modified then
    return unwritten_error(name)
  end
end
local function write_own(bang)
  local first
  for _, file in ipairs(own_changed()) do
    -- A write's autocommands may have deleted, or written, one of the others meanwhile.
    if vim.api.nvim_buf_is_loaded(file.buf) and vim.bo[file.buf].modified then
      local unwritten = write_one(file.buf, file.name, bang)
      first = first or unwritten
    end
  end
  return first
end

local function run_eclipse(name, bang, args)
  if WRITE_QUIT[name] then
    write_quit(name, bang, args)
    return
  end
  local unwritten = WRITE_ALL[name] and write_own(bang)
  if unwritten then
    if name == 'wall' then
      tell(name, bang, args) -- the editors are saved all the same; the others close nothing
    end
    fail(unwritten)
  end
  local kept = QUIT_ALL[name] and quit_own(bang)
  if kept then
    fail(kept)
  end
  args = vim.deepcopy(args)
  local command -- the +cmd of :e +cmd name, which Neovim runs itself (open_commands)
  if cmd_commands[name] then
    for i = #args, 1, -1 do
      if args[i]:match('^%+[^+]') or args[i] == '+' then
        command = args[i]:sub(2)
        table.remove(args, i)
      end
    end
  end
  local here = command -- :e +10, or :e +10 of this file: here, once sent
  local file = args[#args]
  if command and file and file:sub(1, 2) ~= '++' and canonical(file) ~= canonical(vim.api.nvim_buf_get_name(0)) then
    open_commands[canonical(file)] = command -- first: the editor may show the file while this waits
    here = nil
  end
  tell(name, bang, args)
  if here then
    run_open_command(here)
  end
end

vim.api.nvim_create_user_command('Eclipse', function(o)
  if typed then
    put_back(typed)
    show_typed(typed.line)
    typed = nil
  end
  local name = o.fargs[1]
  if name == ALONE and #o.fargs == 1 then
    fail(ALONE_MESSAGE)
  end
  if name == RUN and #o.fargs == 2 then
    -- The line's one command, decided now: the same decision as at Enter (eclipse_form), but
    -- with its file names read now. Its :Eclipse form runs here, or the command as typed when
    -- it is Neovim's after all (a :q in a float). An error of either is shown (fail).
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
    p.typed = text -- for a hook: a range as written (`$tabn`), which p.range has as a number
    expansions = {}
    local decided, form = pcall(eclipse_form, p, false)
    expansions = nil
    if not decided then
      fail(error_text(form)) -- a hook's error: one line, as the others
    end
    -- Run as typed, the text must be one command for Neovim's run too, not only for its parser:
    -- the two disagree for :wincmd, whose parse keeps `| q` in its argument while its run takes
    -- one key and runs the rest (`:wincmd || q`). So a | or line break in it with a part for
    -- Eclipse refuses it, as the gate refuses such a line (check b).
    if not form and text:find('[' .. SEPARATORS .. ']') and any_part_eclipse(text) then
      fail(ALONE_MESSAGE)
    end
    -- nvim_command, not vim.cmd: it runs the text as one command line, as Neovim runs a typed
    -- one, so a line break escaped in a name stays in it. vim.cmd (nvim_exec2) reads the text as
    -- a script and splits at every line break: `:file a\<line break>lua=...`, a cloned
    -- repository's file completed into :file in a scratch buffer (Neovim's), ran that Lua.
    local outer = running_line
    running_line = true -- its :Eclipse command may wait ("The wait")
    -- Each called by pcall itself, not inside a function of this file: an error Neovim raises
    -- would then carry this file's line in front (`host_commands.lua:640: QuitPre Autocommands
    -- ...`), and the autocommand's error below would not be found at the start of the text.
    local ran, err
    if not form then
      ran, err = pcall(vim.api.nvim_command, text)
    elseif form.neovim then
      ran, err = pcall(vim.api.nvim_command, form.neovim)
    elseif form.run then
      ran, err = pcall(form.run)
    elseif form.refuse then
      ran, err = pcall(fail, form.refuse)
    else
      ran, err = pcall(run_eclipse, form.eclipse.name, form.eclipse.bang, form.eclipse.args)
    end
    running_line = outer
    if not ran then
      local message = error_text(err)
      -- An error of an autocommand the command set off (a plug-in's QuitPre, a BufEnter on the
      -- `buffer N` of :e) begins with Neovim's own context, the event first and then any function
      -- it called: `QuitPre Autocommands for "*"..function F, line 1: Vim(echoerr):boom`. Read at
      -- the start of the text only, up to the first `: Vim(`, where only Neovim writes; a file
      -- name or an argument can only come after it, in the message.
      local event, where, rest = tostring(err):match('^(%u%a+ Autocommands for "[^"]*")([^' .. string.char(10) .. ']-): Vim%(%a*%):(.*)$')
      if event then
        -- A line goes on after one in Vim (an autocommand's error is not the command's), so a
        -- hand-written `:Eclipse ++run {hex} | echo 1` does too, and a macro goes on. Shown as
        -- Neovim shows one (its header, then the message), and in v:errmsg; not as an error,
        -- which would stop the line here. Only :silent! hides it, as in Neovim.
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
  -- :Eclipse name args typed by hand (or in a mapping): checked and read here, then carried out
  -- as the decided form of a : line is.
  local why = refused(name)
  if why then
    fail(name .. ': ' .. why)
  end
  if not rules[name] then
    fail('E492: Not an Eclipse command: ' .. name) -- as HostCommand.NOT_AN_ECLIPSE_COMMAND (LuaScriptsTest)
  end
  local args = vim.list_slice(o.fargs, 2)
  if file_commands[name] then
    -- The rest of the line as typed (o.args keeps the escapes, as nvim_parse_cmd's args do;
    -- fargs would split the name at spaces and take a backslash away), read as a : line's name
    -- is (file_words), so that :Eclipse edit a  b opens the file "a  b", as :e a  b does.
    -- Completion adds no file name to this form (complete_name), so only what you typed is
    -- expanded, once.
    local words, why = file_words((o.args:gsub('^%S+%s*', '')), name)
    if not words then
      fail(name .. ': ' .. why)
    end
    args = words
  end
  run_eclipse(name, o.bang, args)
end, { nargs = '+', bang = true, bar = true, complete = complete_name, desc = 'Eclipse carries out an ex command (:Eclipse quit)' })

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
  -- A bare % is the document's file, by its full name: the name Neovim shows can be relative and read
  -- in another folder than it was given in (document_buffer.lua, write_target), and `:wq! %` then
  -- wrote over the file of that name there, and `:e %` went to it.
  if ok and raw == '%' and vim.b.neovim4eclipse_file then
    expanded = vim.api.nvim_buf_get_name(0)
  end
  -- A file:// link names the path it decodes to, as gf on it opens (project_files.file_url_path):
  -- `:e file:///ws/a\%20b.txt` is /ws/a b.txt (`%` and `#` escaped, since the : line reads them as
  -- the current and the alternate file, as in Vim). Here, so that both readers of the name take the
  -- path: open_document_edited (`:e` of a file another editor shows is a :buffer jump, as for the
  -- plain path) and file_words. A link it refuses is an error, with its reason.
  local files = package.loaded['neovim4eclipse.project_files']
  if ok and files and expanded:find('^[Ff][Ii][Ll][Ee]://') then
    local path, why = files.file_url_path(expanded, vim.fn.has('win32') == 1)
    ok, expanded = path ~= nil, path or why
  end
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
  local target = canonical(full(expanded))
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
-- (an escaped space a space, an escaped backtick a plain one); paths.full makes it
-- absolute against the window's folder (getcwd(0): the project's root, or a folder
-- you went to with :cd or :lcd), as Neovim's :w other.txt does, and
-- resolves ../, without expanding $NAME a second time (a file named x$HOME stays so, and one named ~x).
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
  -- `~` needs no mention: expanded, it is a path (`~/x`); left, the name's own (`:file ~x`).
  if beside and not rest:match('^[%%#$<`]') and vim.fn.fnamemodify(expanded, ':t') == expanded then
    -- A name with no folder in it, put beside the file: the folder is joined as a path, never
    -- expanded as text. Not `%:h/` in front of the typed name: expandcmd() would then read the
    -- file's folder as typed text, and a folder named with a backtick (a cloned repository's) ran
    -- its command in a shell when the name had a wildcard character (`:file don't.txt`).
    words[#words + 1] = vim.fs.normalize(vim.fs.joinpath(beside, expanded), { expand_env = false })
    return words
  end
  if expanded:sub(1, 1) == '~' and vim.fn.getcwd() == '' then
    return nil, 'E187: Directory unknown' -- the folder is gone: joined to it, ~x would be /~x
  end
  words[#words + 1] = full(expanded)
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

-- What becomes of one parsed command (p, from nvim_parse_cmd; what follows a | is not part of
-- it), as data, never as a command line to be parsed again:
-- - nil: Neovim runs the command as typed;
-- - { eclipse = { name, bang, args } }: Eclipse carries it out (run_eclipse), the arguments
--   final (a file name already expanded and made a full path, a buffer range made numbers);
-- - { neovim = text }: Neovim runs `text` instead (`buffer 3` for :e of a file another editor
--   has open);
-- - { refuse = message }: it may not run, and none of it does (:2tabclose, a hook's refusal).
-- - { run = fn }: Neovim calls `fn` instead (a `translate` hook's function: `:3,5fold` in a buffer
--   whose folds are Eclipse's names lines 3-5 to Eclipse, LuaScripts.FOLDS);
-- With `dry`, at Enter, only whether the command may be Eclipse's (true or nil), from its name and
-- the shape of its arguments: nothing that may change before it runs is read then (no file name
-- expanded, no translation asked, no buffer looked up), and :Eclipse ++run decides it for real
-- when it runs, as Vim reads a command's file names when it runs it.
-- Why data: before, the decision was written as an `:Eclipse name words` line and run, and every
-- word had to be spelled so that the line's own splitting gave it back (a backslash before each
-- space, |, " and backslash), with a marker for words already expanded and a table carrying the
-- reason of a refusal across: three places where a name could be read differently the second time.
function eclipse_form(p, dry)
  if dry and (refusals[p.cmd] or translations[p.cmd]) then
    return true
  end
  local why = refused(p.cmd, p)
  if why then
    return { refuse = p.cmd .. ': ' .. why } -- with any range and arguments: none of it runs
  end
  if not dry and package.loaded['neovim4eclipse.host_commands'].neovim_owns(p.cmd, p) then
    return nil -- :q in a floating window: Neovim closes that window (decided when it runs)
  end
  if translations[p.cmd] then
    local words, why = translations[p.cmd](p)
    if type(words) == 'function' then
      return { run = words } -- Neovim runs the function instead (:fold in a mirrored buffer)
    end
    for _, word in ipairs(words or {}) do
      -- Eclipse cannot show a name with a line break (a buffer named after a cloned
      -- repository's file with one in it), as for :e (file_words).
      if word:find(LINE_BREAK) then
        words, why = nil, 'a name with a line break is not supported'
        break
      end
    end
    if words then
      return { eclipse = { name = words[1], bang = false, args = vim.list_slice(words, 2) } }
    elseif why then
      return { refuse = p.cmd .. ': ' .. why }
    end
    -- Nothing: the usual handling below (:tabclose alone is the table's tabclose).
  end
  local open = not dry and open_document_edited(p)
  if open then
    -- :e of a file another editor has open: Neovim enters it (see above), with the modifiers
    -- typed before the :e (:keepalt).
    return { neovim = mods_prefix(p.mods or {}) .. 'buffer ' .. open }
  end
  local rule = rules[p.cmd]
  if not rule then
    return nil
  end
  local args = vim.deepcopy(p.args)
  local range = p.range or {}
  if #range > 0 then
    if rule == 'buffers' and #args == 0 then
      if dry then
        return true -- which buffers the range covers is read when it runs, not at Enter
      end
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
    elseif rule == 'buffers' and #range == 1 then
      table.insert(args, 1, tostring(range[1])) -- :bd 3 other.txt: the 3 is a range to the parser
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
  if rule == 'count' and (#args > 1 or (#args == 1 and not is_count(args[1]))) then
    return nil
  end
  if dry then
    return true
  end
  if file_commands[p.cmd] and #args > 0 then
    local words, why = file_words(table.concat(args, ' '), p.cmd)
    if not words then
      return { refuse = p.cmd .. ': ' .. why } -- without the name: none of it runs
    end
    args = words
  end
  for _, a in ipairs(args) do
    if a:find(LINE_BREAK) then -- :bd of a name with one: Eclipse cannot show such a name
      return { refuse = p.cmd .. ': a name with a line break is not supported' }
    end
  end
  return { eclipse = { name = p.cmd, bang = p.bang == true, args = args } }
end


-- Whether `text` is one command that may be Eclipse's, as Neovim's parser reads it (eclipse_form,
-- dry: only its name and the shape of its arguments). Text Neovim cannot parse (`3 `, an unknown
-- command) is not: Neovim reports it, when it runs the line.
local function eclipse_command(text)
  local ok, p = pcall(vim.api.nvim_parse_cmd, text, {})
  return ok and p.nextcmd == '' and eclipse_form(p, true) ~= nil
end

-- The gate (step 2 above): the line to run instead of `line`, or nil to leave it to Neovim as
-- typed. a: the line, with no line break, is one command that may be Eclipse's: `Eclipse ++run
-- {the line, in hex}`. b: else, split at every | and line break by its text alone, a part is such
-- a command: `Eclipse ++alone`, a refusal. Examples: `tabn 3` gives `Eclipse ++run
-- 7461626e2033`, and `terminal make | tee log` the same for its text; `w | q` and `echo 1<line
-- break>q` give `Eclipse ++alone`; `echo 1 | echo 2` and `s/a/b/ | update` give nil.
function any_part_eclipse(line) -- the local declared above the :Eclipse command
  for part in (line .. NL):gmatch('([^' .. SEPARATORS .. ']*)[' .. SEPARATORS .. ']') do
    if eclipse_command(part) then
      return true
    end
  end
  return false
end
local function gate(line)
  if not line:find(LINE_BREAK) and eclipse_command(line) then -- no line break, nor carriage return
    return 'Eclipse ' .. RUN .. ' ' .. hex(line)
  end
  if any_part_eclipse(line) then
    return 'Eclipse ' .. ALONE
  end
  return nil
end
package.loaded['neovim4eclipse.host_commands'].gate = gate -- for Ex mode (LuaScripts.EX_MODE) and the specs
--- Whether `cmd`, a line the gate gave, is an Eclipse command to carry out (`Eclipse ++run ...`),
--- not a refusal (`Eclipse ++alone`). For Ex mode, which runs the first later, the second at once.
package.loaded['neovim4eclipse.host_commands'].is_run = function(cmd)
  return type(cmd) == 'string' and vim.startswith(cmd, 'Eclipse ' .. RUN .. ' ')
end
package.loaded['neovim4eclipse.host_commands'].error_text = error_text -- for Ex mode's messages
-- The gate's refusal, for a block Ex mode refuses on its own rule (a line continued with `\`).
package.loaded['neovim4eclipse.host_commands'].refusal = 'Eclipse ' .. ALONE

-- Safety net: a :quit that Neovim runs itself (<Cmd>q, vim.cmd.quit(), :exe "q") closes the
-- editor too. It cannot stop the quit (on the last window Neovim ends anyway). Not for the
-- command-line window, whose :quit closes only that window, nor
-- while Eclipse ends Neovim (:qa!), which the session ignores.
--
-- QuitPre fires before Neovim decides whether the quit may happen, so it only notes the buffer of
-- the window the quit closes; Eclipse is told once Neovim has done it: the window closed
-- (WinClosed), or Neovim ends (VimLeavePre, for :qa and a quit of the last window). A quit Neovim
-- refuses tells Eclipse nothing: `<Cmd>qa` with a changed buffer (E162), `<Cmd>wqa` with a buffer
-- that has no name (E141), `<Cmd>q` on a changed buffer's last window with 'nohidden' (E37). (A
-- `:wq` whose write fails fires no QuitPre at all.)
--
-- The note of a refused quit is dropped when Neovim waits for a key in plain normal mode
-- (SafeState with mode 'n'), so that it is not taken for a window closed later another way
-- (`:close`). Only there, the one mode in which no quit can be half done: SafeState fires in a
-- prompt too (`:confirm qa` asking, mode 'r?'), on the command line and in the insert mode of a
-- hook's own feedkeys(). Not on Neovim's next loop either (vim.schedule): a hook that waits during
-- the quit (a BufLeave auto-save, an LSP format with vim.wait) runs the loop before the window
-- closes. Left as it is: a refused quit followed, before that moment, by another close of a window
-- of that buffer (`:exe "silent! q" | close!`) is told as a quit; Eclipse then closes the editor,
-- asking about changes.
--
-- The note is by window: QuitPre does not say which window the quit closes, only its buffer, so
-- every plain window showing that buffer is noted, and the one that goes is the one to tell of.
-- Left as it is: `:2quit` of a float followed, before that moment, by another close of a window of
-- its buffer is told as a quit; from a float, `:2quit` of a plain window showing the float's
-- buffer is not told. With a float on the editor's own file, in a tab with one plain window (an
-- editor's), nothing tells these apart: the editor's own quit closes its float first, with the
-- same events as `:2quit` of the float, and the float's own `:q` followed by a close looks like
-- its `:1quit`. (A float on another file could be told apart; left for its rarity.) Eclipse asks
-- about changes in each case it closes an editor.
-- A floating or side window is not noted (is_side_window), so its quit says nothing: its buffer may
-- be a document's (a plug-in's preview of another file), and its editor stays. Example: a peek
-- float at the editor's own file closes first, since Neovim closes a tab's floats before its last
-- plain window; the note, which is the editor's window's, waits for that one.
--
-- A window the plug-in closes itself is never a quit: whatever closes one in windows/ drops its
-- note first (forget_quit). Examples: Eclipse closed the editor; the WinNew net closes a plug-in's
-- stray split, which a refused quit had noted. So a noted window that is gone was closed in Neovim.
--
-- WinClosed may not fire for a window that closes: a quit in a hook on WinClosed itself (Neovim
-- does not nest one event in itself), 'eventignorewin'. So before the notes are dropped, their
-- windows are looked at, and one that is gone is told of then.
--
-- The notice names the window too, so that of two editors on one file the one that quit closes.
-- net.lua's WinClosed sends it first (quit_closed), before the notice that makes Eclipse forget
-- the window; without WINDOWS (the specs of this file alone) the autocommand below does.
--
-- Example: `<Cmd>q` in one of two windows closes it, WinClosed finds the note, and Eclipse closes
-- the editor showing that buffer, asking about changes as usual.
local quits = {} -- window -> its buffer, from QuitPre until it closed, or the quit was refused
local function tell_quit(buf, win)
  for win, noted in pairs(quits) do -- told once, whichever of the buffer's windows closed
    if noted == buf then
      quits[win] = nil
    end
  end
  vim.rpcnotify(vim.g.neovim4eclipse_channel, 'eclipse_buffer_closed', buf, win)
end
local function quit_closed(win)
  if quits[win] then
    tell_quit(quits[win], win)
  end
end
package.loaded['neovim4eclipse.host_commands'].quit_closed = quit_closed
package.loaded['neovim4eclipse.host_commands'].forget_quit = function(win)
  local buf = quits[win]
  quits[win] = nil
  return buf
end
package.loaded['neovim4eclipse.host_commands'].keep_quit = function(win, buf) -- a note forget_quit gave
  quits[win] = buf
end
vim.api.nvim_create_autocmd('QuitPre', {
  desc = 'a quit noted, until Neovim has run it',
  callback = function(ev)
    if vim.fn.win_gettype() == 'command' then -- a quit of the command-line window: no editor's
      return
    end
    if vim.startswith(vim.v.exitreason, 'restart') then -- :restart's (or :restart!'s) :qall: every editor follows the new Neovim (SETUP)
      return
    end
    -- ev.buf is the buffer of the window the quit closes, which is not the current one for `:2quit`.
    local windows = package.loaded['neovim4eclipse.windows'] -- WINDOWS, which a session always has
    if windows and windows.is_side_window(0) and vim.api.nvim_get_current_buf() == ev.buf then
      return -- a float's own quit (or :qa): the editor's windows of that buffer are not being quit
    end
    for _, win in ipairs(vim.fn.win_findbuf(ev.buf)) do
      if not (windows and windows.is_side_window(win)) then
        quits[win] = ev.buf
      end
    end
  end,
})
vim.api.nvim_create_autocmd('SafeState', {
  desc = 'quits that fired no WinClosed told, the notes of refused ones dropped',
  callback = function()
    if not next(quits) or vim.api.nvim_get_mode().mode ~= 'n' then
      return
    end
    for win in pairs(vim.deepcopy(quits)) do
      if not vim.api.nvim_win_is_valid(win) then
        quit_closed(win)
      end
    end
    quits = {}
  end,
})
vim.api.nvim_create_autocmd('WinClosed', {
  desc = 'Eclipse closes the editor whose window a quit closed',
  callback = function(ev)
    quit_closed(tonumber(ev.match))
  end,
})
vim.api.nvim_create_autocmd('VimLeavePre', {
  desc = 'Eclipse closes the editor whose quit ends Neovim',
  callback = function()
    for win, buf in pairs(vim.deepcopy(quits)) do
      if quits[win] then
        tell_quit(buf) -- no window closed: Neovim ends with them all
      end
    end
  end,
})

-- A replaced line whose :Eclipse never ran (the q in `:if 0`, `q`, `endif`) is put back by the
-- scheduled call below, but the next line may come before Neovim's next loop (a mapping, keys typed
-- ahead), and would then be the last entry: put back before that one begins.
local replaced
vim.api.nvim_create_autocmd('CmdlineEnter', {
  pattern = ':',
  desc = 'the last : line in the history as typed',
  callback = function()
    if replaced then
      put_back(replaced)
      replaced = nil
    end
  end,
})

-- Eclipse carries out :w, :q, :e, :tabn ... Run at CmdlineLeave by an autocommand made before the
-- user's init.lua (util/NvimExecutable.FIRST_HOOKS).
package.loaded['neovim4eclipse.line_ending'] = function()
  -- Only a : line, and only one that runs: one given up (a typed Esc) is left alone.
  if vim.fn.getcmdtype() ~= ':' or vim.v.event.abort then
    return
  end
  local line = vim.fn.getcmdline()
  typed = nil -- a net: left only by a line whose :Eclipse never ran
  open_commands = {} -- +cmds whose files Eclipse never showed
  local cmd = gate(line)
  if cmd then
    typed = { line = line, cmd = cmd, hist = vim.fn.histnr(':') }
    local entry = typed
    replaced = entry
    vim.schedule(function()
      put_back(entry)
    end)
    vim.fn.setcmdline(cmd)
  end
end
