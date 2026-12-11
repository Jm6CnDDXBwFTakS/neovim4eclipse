-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Folds by hand (behavior and why: docs/design/FOLDING.md, 3.5 "Folds by hand"; the contexts
-- they are tested in: fold_keys_spec.lua's table "the fold commands in every context"). In a mirrored
-- buffer Neovim makes and deletes no fold itself: `zf`, `zF`, `zd`, `zD`, `zE` and `:fold` only
-- send `eclipse_fold_command(buf, kind, first, last, first_text, last_text)` (`tell`), and
-- Eclipse decides. Example: `zfj` on line 3 sends `zf 3 4`, and Eclipse collapses lines 3-4. The
-- code, in the order below:
--  - `tell`, `whole`: the notice, with the lines a closed fold at either end grows to;
--  - the operator (`hand_fold_operator`, `use_operator` and the 'operatorfunc' it keeps);
--  - `no_fold_here`: where Neovim's own zd/zD answer at once (E490);
--  - `hand_command`, `leave_visual`: what a key names, and leaving visual mode as Vim does;
--  - `fold_key`: what a fold key does, decided once for both routes that follow, which only
--    carry the answer out (a case for a fold key, the `zn` rule say, goes there, not into a route);
--  - 1. `map_hand_keys`: the two keys typed together (buffer-local mappings);
--  - 2. the key watcher (`vim.on_key`, `pending`, `z_mode`): the keys typed apart, after the
--    mapping timed out and `z` became Neovim's own pending command;
--  - the `:fold` hook (LuaScripts.HOST_COMMANDS' `translate`, so this script runs after it).
--
-- Part of the module `neovim4eclipse.folds` (init.lua says how its files fit together).

local S = package.loaded['neovim4eclipse.folds.shared']
if not S then
  return false -- folding is off (init.lua)
end
local M, setlocal = S.module, S.setlocal

-- Folds by hand ("Folds by hand" above): each key names lines to Eclipse, which decides.
local HAND_KEYS = { f = true, F = true, d = true, D = true, E = true }
local ESC = string.char(27)

-- What each key does here, for its mapping's description: a plug-in that lists what can follow z
-- (which-key) shows it.
local WHAT = { f = 'Create fold (in Eclipse too)', F = 'Create fold for lines (in Eclipse too)',
               d = 'Delete fold made with zf', D = 'Delete folds made with zf, nested too',
               E = 'Delete all folds made with zf' }

-- A line's text, as Eclipse has it too (the API gives a NUL in a line as "\0", as Eclipse holds it).
local function line_text(buf, line)
  return vim.api.nvim_buf_get_lines(buf, line - 1, line, false)[1] or ''
end

-- Tells Eclipse about buffer buf; Eclipse answers with the folds (a new list) and any message.
-- Only a notice: it changes nothing in Neovim, so the key watcher may send it too. The first and
-- last lines' texts go along: Eclipse drops the command when its text there is no longer that
-- (it changed the text after Neovim read the lines; util/HandFolds.stale).
local function tell(buf, kind, first, last)
  local chan = vim.g.neovim4eclipse_channel
  if chan then
    vim.rpcnotify(chan, 'eclipse_fold_command', buf, kind, first, last, line_text(buf, first), line_text(buf, last))
  end
end

-- `tell` for the fold keys. A fold made with keys (`zf`, `zF`, `{Visual}zf`) turns folding back on
-- first, as Vim's `zf` sets 'foldenable' (`:h zf`): after `zn`, `zfj` shows the new fold closed and
-- the folds closed before `zn` closed again. `:fold` does not (Vim's leaves 'foldenable' off): its
-- fold shows open until `zi` (`M.set`, "during zn"). FOLDING.md, 3.5 "Folds by hand".
local function tell_from_keys(buf, kind, first, last)
  if kind == 'zf' then
    setlocal('foldenable', true)
  end
  tell(buf, kind, first, last)
end

-- Vim turns folding on at the `zf` or `zF` key itself, before the motion runs (nv_fold): after
-- `zn`, with lines 3-8 closed before it, `5Gzfj` takes in the closed fold (3-9) and `zf<Esc>`
-- leaves folding on. So the plug-in turns it on before `g@` or `hand_command` reads the lines
-- (`whole` grows a range only over a fold closed while folding is on). A visual `zf` takes the
-- selected lines as they are, in Vim too: tell_from_keys turns folding on for it, after.
local function normal_fold_key(mode, key)
  if mode == 'n' and (key == 'f' or key == 'F') then
    setlocal('foldenable', true)
  end
end

-- first..last, grown to take in a closed fold at either end whole (as an operator takes it).
local function whole(first, last)
  if first > last then
    first, last = last, first
  end
  local closed_first, closed_last = vim.fn.foldclosed(first), vim.fn.foldclosedend(last)
  return closed_first ~= -1 and closed_first or first, closed_last ~= -1 and closed_last or last
end

-- The user's 'operatorfunc' before zf set the plug-in's, put back once the operator ran, or was
-- given up (`zf<Esc>`, a motion that fails): Neovim's own zf leaves the option alone, and a mapping
-- of the user's may set it once and map `g@` to it. An empty one is not put back: `.` after zf
-- then makes another fold (with the user's, `.` runs the user's operator over zf's motion, as
-- `g@` with it would). A name (`MyOperator`) and a Lua function (`vim.o.operatorfunc = fn`) read
-- back as themselves and are put back. A Vim lambda (`let &opfunc = {t -> ...}`, which reads back
-- as "<lambda>3") cannot be: the lambda is gone once the option holds another value. It is
-- replaced, as Neovim's own `g@` mappings replace it.
local saved_operatorfunc = nil
local restore_operatorfunc -- below, after OPERATOR

-- `zf{motion}`: the operator's lines, '[ to '] (g@ sets them).
-- 'operatorfunc' is global, so `.` may repeat this in a buffer whose folds Eclipse does not
-- mirror (another editor, one that cannot fold): there it makes Neovim's own fold, as zf would.
function M.hand_fold_operator()
  restore_operatorfunc()
  local buf = vim.api.nvim_get_current_buf()
  if not vim.b[buf].neovim4eclipse_folds then
    vim.cmd.fold({ range = { vim.fn.line("'["), vim.fn.line("']") } })
    return
  end
  local first, last = whole(vim.fn.line("'["), vim.fn.line("']"))
  tell_from_keys(buf, 'zf', first, last)
end
-- 'operatorfunc' holds this Lua function itself: Neovim 0.13 takes one, and reading the option
-- from Lua gives the same function back, so the plug-in's own value is known by identity (a Vim
-- lambda reads back as "<lambda>3", whichever it is). No name is looked up: `v:lua.require'...'`
-- would search the runtimepath, where a file of the user's or of a cloned repository could answer.
local function OPERATOR()
  M.hand_fold_operator()
end

-- Puts the user's 'operatorfunc' back (saved_operatorfunc), once; only over the plug-in's own, so
-- a value the user set meanwhile stays. In pcall: a value that cannot be set again must not stop
-- the fold (the operator calls this before it tells Eclipse).
restore_operatorfunc = function()
  local saved = saved_operatorfunc
  saved_operatorfunc = nil
  if saved and saved ~= '' and vim.o.operatorfunc == OPERATOR then
    pcall(function()
      vim.o.operatorfunc = saved
    end)
  end
end

-- Puts the user's 'operatorfunc' back at the first SafeState outside the command line: after a
-- `zf` given up, which never calls the operator. SafeState also comes while a search motion is typed
-- (`zf/pat`: the command line, with the operator pending): restored then, the user's operator would
-- run on <CR> instead of the fold, so it waits for the next. Decided by the mode, not by
-- `state('o')`, which is the same there but also set whenever a script runs keys (the specs).
local function restore_when_no_operator_pending()
  vim.api.nvim_create_autocmd('SafeState', {
    group = vim.api.nvim_create_augroup('neovim4eclipse_operatorfunc', { clear = true }),
    once = true,
    callback = function()
      if vim.api.nvim_get_mode().mode:sub(1, 1) == 'c' then
        restore_when_no_operator_pending()
      else
        restore_operatorfunc()
      end
    end,
  })
end

-- Sets 'operatorfunc' to the plug-in's for one `g@`, keeping the user's (saved_operatorfunc). The
-- operator puts it back, or restore_when_no_operator_pending does.
local function use_operator()
  local current = vim.o.operatorfunc
  if current ~= OPERATOR then
    local vim_lambda = type(current) == 'string' and current:find('<lambda>', 1, true)
    saved_operatorfunc = not vim_lambda and current or nil
  end
  vim.o.operatorfunc = OPERATOR
  restore_when_no_operator_pending()
end

-- Whether zd or zD at the cursor's line finds no fold in Neovim's copy of Eclipse's folds (with
-- 'foldenable' on: under `zn` foldlevel() is 0 everywhere, and Neovim's own zd would delete the
-- copy of a fold Eclipse keeps; Eclipse decides then): then
-- Neovim's own command runs, which gives E490 at once and changes nothing (there is no fold to
-- change), so that the error stops a macro or a :normal as in Vim. Eclipse's E490 comes only after
-- the command, too late for that.
local function no_fold_here(mode, key)
  return mode == 'n' and (key == 'd' or key == 'D') and vim.wo.foldenable and vim.fn.foldlevel('.') == 0
end

-- The command z{key} sends, except `zf` in normal mode (the operator), in mode 'n' or 'x', as
-- kind, first, last. Reads the lines now: in visual mode before the caller leaves it, and for the
-- key watcher before any key typed after this one has run. `count` is zF's line count (0: one).
local function hand_command(mode, key, count)
  if mode == 'x' then
    local first, last = whole(vim.fn.line('v'), vim.fn.line('.'))
    local kind = (key == 'd' or key == 'D') and ('vz' .. key) or (key == 'E' and 'zE' or 'zf')
    return kind, first, last
  end
  local line = vim.fn.line('.')
  if key == 'F' then
    local first, last = whole(line, math.min(line + math.max(count, 1) - 1, vim.fn.line('$')))
    return 'zf', first, last
  end
  return 'z' .. key, line, line
end

-- Leaves visual mode as Vim's fold keys do, with the cursor where the selection starts, as
-- Neovim's own zf puts it (probed): `V` the first line, column 0, or the cursor's column when the
-- cursor is on it above the other end (`11G6|Vkzf` ends on 10, column 6); `v` the earlier end; a
-- block its top line at its left screen column (getregionpos: tabs, multibyte characters and `$`
-- count as on screen); and the first line of a closed fold the start is in, column 0. The Escs come
-- first, then the move, both at the head of the typeahead ('i'): the Esc records the selection as
-- it was (`gv` selects it again), and the rest of a macro or a :normal (`Vjzfjdd`) runs after
-- both, in normal mode. `escs` is how many Escs: two after a pending z.
local function leave_visual(escs)
  local mode = vim.fn.mode()
  local v = vim.fn.getpos('v')
  local vl, vc = v[2], v[3] - 1
  local cl, cc = unpack(vim.api.nvim_win_get_cursor(0))
  local line, col
  if mode == 'V' then
    line, col = math.min(vl, cl), cl < vl and cc or 0
  elseif mode == 'v' then
    if cl < vl or (cl == vl and cc < vc) then
      line, col = cl, cc
    else
      line, col = vl, vc
    end
  else -- a block (Ctrl-V): its first line's piece starts at the left screen column
    local ok, region = pcall(vim.fn.getregionpos, v, vim.fn.getpos('.'), { type = mode, eol = true })
    local start = ok and region[1] and region[1][1]
    if start then
      line, col = start[2], start[3] - 1
    else
      line, col = math.min(vl, cl), math.min(vc, cc)
    end
  end
  local closed = vim.fn.foldclosed(line)
  if closed ~= -1 then
    line, col = closed, 0
  end
  local move = vim.keycode(('<Cmd>call cursor(%d, %d)<CR>'):format(line, col + 1))
  vim.api.nvim_feedkeys(string.rep(ESC, escs) .. move, 'ni', false)
end

-- What a fold key does, decided once for both routes below (the mappings, and the key watcher):
-- every case is handled here, and each route only carries the answer out its own way. Returns
-- - 'own': Neovim's own z{key} runs (zd or zD where it finds no fold: E490 at once);
-- - 'operator': `zf` in normal mode; 'operatorfunc' is set, and the route starts `g@`;
-- - 'told': Eclipse was told the command's lines (`tell`); the route leaves visual mode or ends the
--   pending z.
-- Before any of it, `zf` and `zF` turn folding on (normal_fold_key), as Vim's do at the key.
-- `count` is the count typed before z (zF's lines).
local function fold_key(mode, key, count)
  if no_fold_here(mode, key) then
    return 'own'
  end
  normal_fold_key(mode, key)
  if mode == 'n' and key == 'f' then
    use_operator()
    return 'operator'
  end
  tell_from_keys(vim.api.nvim_get_current_buf(), hand_command(mode, key, count))
  return 'told'
end

-- 1. The two keys together. `zf` in normal mode is an expression mapping that answers `g@`, so
-- that the count and the motion typed around it are the operator's, as with Neovim's own zf.
local function map_hand_keys(buf, on)
  for _, mode in ipairs({ 'n', 'x' }) do
    for key in pairs(HAND_KEYS) do
      if not on then
        pcall(vim.keymap.del, mode, 'z' .. key, { buf = buf })
      elseif mode == 'n' and key == 'f' then
        vim.keymap.set(mode, 'zf', function()
          return fold_key(mode, 'f', vim.v.count) == 'operator' and 'g@' or ''
        end, { buf = buf, expr = true, desc = WHAT.f })
      else
        vim.keymap.set(mode, 'z' .. key, function()
          local done = fold_key(mode, key, vim.v.count)
          if done == 'own' then
            vim.api.nvim_feedkeys('z' .. key, 'ni', false) -- Neovim's own: E490
          elseif mode == 'x' then
            leave_visual(1)
          end
        end, { buf = buf, desc = WHAT[key] })
      end
    end
  end
end

-- 2. The keys apart. What 'showcmd' shows of Neovim's own pending command, without the counts and
-- the register that may come before it, as count, rest. Vim takes a count before the register and
-- one after it, and multiplies them. Examples: "z" and "3z" are a pending z (count 0 and 3),
-- '"a2z' and '2"az' too (count 2), '2"a3z' (count 6); '"z' is a register waiting for its command
-- ("zdd deletes a line into register z), and "d" an operator.
local function pending()
  local shown = vim.api.nvim_eval_statusline('%S', {}).str
  local before, rest = shown:match('^(%d*)(.*)$')
  local after = ''
  if rest:sub(1, 1) == '"' then
    after, rest = rest:sub(3):match('^(%d*)(.*)$')
  end
  if before == '' and after == '' then
    return 0, rest
  end
  return (tonumber(before) or 1) * (tonumber(after) or 1), rest
end

-- 'n' in normal mode, 'x' in a visual mode, nil elsewhere (insert mode types its z and E,
-- and after an operator, mode "no", z is no fold command). Normal mode is also "niI"
-- and "niR": one command from insert or replace mode (Ctrl-O), where zE works as ever.
local function z_mode()
  local mode = vim.api.nvim_get_mode().mode
  if mode:sub(1, 1) == 'n' and mode:sub(2, 2) ~= 'o' then
    return 'n'
  end
  local first = mode:sub(1, 1)
  if first == 'v' or first == 'V' or first == string.char(22) then
    return 'x'
  end
  return nil
end

-- Returning '' drops the key (:help vim.on_key()); there is no way to put another in
-- its place. So the pending z is ended with an Esc fed to the head of the typeahead
-- ('i'), where it is the very next key z reads, before anything typed after the
-- dropped key (z, a pause, then "Eihello": the i must not become zi); not remapped
-- ('n'), so a user's mapping of Esc does not run. In visual mode a second Esc leaves
-- it, as zf does there. `zf` in normal mode starts the operator after that Esc, with the
-- pending count: `3z`, a pause, `fj` folds as `3zfj` (after Ctrl-O in insert mode, with a
-- Ctrl-O in front, since the Esc ended that one command). The other keys' lines and buffer are
-- read here, before the Esc and before any key typed after this one runs (`z`, a pause, `d`
-- and `jj` together: zd names the line the cursor was on), and Eclipse is told at once: the
-- notice changes nothing in Neovim. Only typed keys: Neovim's own zE from this script
-- (delete_all_folds) and a :normal are not typed.
-- In pcall: Neovim removes an on_key function that fails, and the folds would be
-- unguarded from then on. A failure lets the key through: typing is never blocked.
-- At a typed z, 'showcmd' is turned on if it is off: pending() reads through it, and
-- the OptionSet below does not hear every way of turning it off (:noautocmd, or
-- 'eventignore'); set here, before Neovim takes the z, it shows that z.
vim.on_key(function(_, typed)
  local ok, drop = pcall(function()
    if not typed or typed == '' or not vim.b.neovim4eclipse_folds then
      return false
    end
    if typed == 'z' and not vim.o.showcmd then
      vim.o.showcmd = true
      return false
    end
    local mode = z_mode()
    if not (mode and HAND_KEYS[typed]) then
      return false
    end
    local count, rest = pending()
    if rest ~= 'z' then
      return false
    end
    local done = fold_key(mode, typed, count)
    if done == 'own' then
      return false -- Neovim's own z{typed}: E490
    end
    if done == 'operator' then
      -- After Ctrl-O (mode "niI"), the Esc ends that one command and insert mode goes on: a
      -- Ctrl-O again makes the g@ a command, not typed text.
      local ctrl_o = vim.api.nvim_get_mode().mode:match('^ni') and string.char(15) or ''
      vim.api.nvim_feedkeys(ctrl_o .. (count > 0 and tostring(count) or '') .. 'g@', 'ni', false)
      vim.api.nvim_feedkeys(ESC, 'ni', false) -- in front of the g@: it ends the z first
      return true
    end
    if mode == 'x' then
      leave_visual(2)
    else
      vim.api.nvim_feedkeys(ESC, 'ni', false)
    end
    return true
  end)
  if ok and drop then
    return ''
  end
end, vim.api.nvim_create_namespace('neovim4eclipse_fold_keys'))

-- The guard reads Neovim's pending command through 'showcmd' (SETUP turns it on; the
-- status bar needs it too). Off, it would see nothing, and a slow zE would delete the
-- folds: so it is turned on again, with a word why, once.
local showcmd_said = false
vim.api.nvim_create_autocmd('OptionSet', {
  group = vim.api.nvim_create_augroup('neovim4eclipse_fold_keys', { clear = true }),
  pattern = 'showcmd',
  callback = function()
    if vim.o.showcmd then
      return
    end
    vim.schedule(function()
      vim.o.showcmd = true
      if not showcmd_said then
        showcmd_said = true
        vim.api.nvim_echo({ { "'showcmd' stays on in Eclipse: the plug-in reads Neovim's pending"
          .. ' command through it (the status bar, and the fold keys after z)' } }, true, {})
      end
    end)
  end,
})

-- `:{range}fold` names its lines to Eclipse as `zf` does (no range: the cursor's line, as in Vim).
local host = package.loaded['neovim4eclipse.host_commands']
if host then
  host.translate('fold', function(p)
    if not vim.b.neovim4eclipse_folds then
      return nil -- Neovim's own :fold
    end
    local range = p.range or {}
    local first = range[1] or vim.fn.line('.')
    local last = range[2] or first
    return function()
      tell(vim.api.nvim_get_current_buf(), 'zf', whole(first, last))
    end
  end)
end

-- For mirror.lua's `set`: the mappings come with a buffer's first folds and go when its editor
-- stops folding.
S.map_hand_keys = map_hand_keys
