-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- Installs the fold module, `package.loaded['neovim4eclipse.folds']`, unless the user's config
-- turned folding off with `vim.g.neovim4eclipse_folds = 0` (or `false`), and returns whether
-- folding is on. The session runs it once at start, right after LuaScripts.SETUP (so after
-- `init.lua`), and keeps the answer (`NeovimSession.foldsEnabled()`): when it is off, no other fold
-- script is ever sent, so the opt-out costs nothing (docs/design/FOLDING.md, 3.6). Changing the
-- variable later needs a Neovim restart.
--
-- What the module does. Eclipse's fold regions become Neovim manual folds (`'foldmethod'=manual`,
-- `:{first},{last}fold`) in the window that shows the buffer, and each fold gets an extmark in the
-- namespace `neovim4eclipse_folds` whose id is the fold's index in Eclipse's list plus one (extmark
-- ids start at 1). The marks move with the text as the folds do, so a fold can be named to Eclipse
-- after edits: by its first line, which Neovim's fold shares (`closed_marks`). Functions:
-- - `set(buf, folds, number, previous, folding)`, used by LuaScripts.SET_FOLDS: replaces the
--   current window's folds (`folding` false: the editor cannot fold, and Neovim's folding is turned
--   off in the window instead). `folds` is a list of `{first, last, collapsed, was}` (1-based lines); `number` is the
--   list's number from Eclipse (`editor/FoldMirror`), kept in `b:neovim4eclipse_folds_list`. A fold
--   whose `was` is not -1 takes Neovim's state, read from the fold that had index `was` in list
--   `previous` (below). Returns true when such a kept state differs from Eclipse's, so that Eclipse
--   is told.
-- - `list(buf)`: that number, or -1; LuaScripts.STATE_SNAPSHOT returns it beside the closed folds,
--   so Eclipse knows which list the indexes point into, and drops a report about an older one.
-- - `closed(win)`: the indexes (0-based) of the window's outermost closed folds. A fold inside a
--   closed fold is never listed, whatever its state: Neovim cannot see it (`foldclosed()` gives the
--   outer fold's first line for every line inside), so Eclipse keeps its own state for it
--   (`util/FoldRegions.stateChange`).
-- - `reopen(buf, number, ids)`, used by LuaScripts.REOPEN_FOLDS: opens the listed folds (0-based
--   indexes, as `closed` gives them, into list `number`; nothing if the buffer has another list)
--   where each is an outermost closed fold, one level, in the current window; every other fold
--   keeps its state. For a collapse Eclipse ignored
--   (`editor/FoldMirror`, "Folds Eclipse refuses"): Neovim follows Eclipse for that fold alone.
-- - `watch(fn)` and `poll(win)`: the one place that decides when fold state is read. Neovim has no
--   event for "a fold opened or closed" (no autocommand, and no UI event without `ext_multigrid`),
--   so two triggers call `poll`: LuaScripts.STATE_SNAPSHOT after every key, and a redraw of the
--   current window (below, "Fold changes without a key"). `poll` returns `closed(win)` and calls
--   every `watch` function when the list differs from the last one for that window and buffer.
--   Should Neovim add a fold event, only these triggers change. The first watcher fires
--   `User Neovim4EclipseFolds` (with `data = { buf = 3, closed = { 0, 2 } }`), so a user's config
--   can react to fold changes, for example: `vim.api.nvim_create_autocmd('User', { pattern =
--   'Neovim4EclipseFolds', callback = ... })`.
--
-- How `set` closes exactly the collapsed folds. Each fold is created open, outer first (`:fold`
-- makes a closed fold, and a range over a closed fold would grow to cover all of it: experiment
-- X3). Then the collapsed ones are closed, inner first, each with `:{l}foldclose` on one handle
-- line `l`: the first line of the fold that no open fold inside it covers. `:foldclose` closes the
-- innermost open fold on each line of its range (X11), and on a line covered only by closed inner
-- folds it closes the fold around them (X13). Example: a collapsed class on lines 1-20 whose lines
-- 1-8 are an open method is closed on line 9. When open inner folds cover every line, the first
-- line is used and the innermost of them closes instead; the next snapshot tells Eclipse.
--
-- After `zn`. `'nofoldenable'` hides every fold's state from `foldclosed()`, and Eclipse, which
-- shows what Neovim asked, has all its regions expanded. A resend (after a reconcile, say) with
-- Eclipse's states would mark them all open, and `zi` would then bring back nothing. So while the
-- window has `'nofoldenable'`, `set` first reads the states Neovim keeps: it turns folding on for
-- the length of the call (nothing is redrawn inside one call), opens the outermost closed folds
-- level by level, noting each range, and then uses those states for the folds whose range is
-- unchanged; new folds take Eclipse's. `'nofoldenable'` is set again at the end, and `zi` restores
-- the user's folds.
--
-- Kept states (`was`). Eclipse sends a fold's index in the list before (`was`) when it has not
-- collapsed or expanded it
-- since a report of Neovim's showed it the same on both sides (`editor/FoldMirror`): any change of
-- that fold's state since then is Neovim's, and Eclipse has not heard it yet. `set` reads Neovim's
-- states as after `zn` and keeps them for those folds, each from the mark of the fold it was in the
-- list before (its id is that index plus one; the marks move with the text as the folds do), so a
-- fold Eclipse now ends on another line than Neovim's (a reconcile that counts its lines
-- differently) keeps its state too, and so does one whose last line was deleted (the state is
-- read from Neovim's fold on the mark's first line, `closed_marks`).
-- When the buffer has another list than `previous` (Neovim skipped that one), a fold over the same
-- lines is used instead (a closed one by Neovim's own lines, `states_kept`); a fold
-- Eclipse changed, or a new one, takes Eclipse's state. Example: `zc` on a method while Eclipse
-- reconciles; the reconcile's list carries the method open, the report of the `zc` names the list
-- before and is dropped, yet the method stays closed, and `set` returns true so Eclipse collapses
-- it too. The same holds for a list Neovim skipped (its window showed `q:`) and Eclipse sends again.
--
-- Folds by hand. In a mirrored buffer Neovim makes and deletes no fold itself: Eclipse holds every
-- fold region, and Neovim's folds are its copy. So `zf{motion}`, `{Visual}zf`, `zF`, `zd`, `zD`,
-- `zE` (normal and visual mode) and `:{range}fold` only name lines to Eclipse, with the notice
-- `eclipse_fold_command(buf, kind, first, last, first_text, last_text)`; `editor/FoldMirror`
-- decides (`util/HandFolds`), and does nothing when its text on those lines is no longer the texts
-- sent (Eclipse changed it meanwhile, `HandFolds.stale`):
-- `zf` adds a fold of its own kind (a `HandFold`), collapsed, which reaches Neovim with the next
-- list as any fold does; `zd`, `zD` and `zE` delete such folds only, and a fold Eclipse made stays,
-- with a message. Kinds: `zf` (also `zF` and `:fold`, as lines), `zd`, `zD` and `zE` at the
-- cursor's line, `vzd` and `vzD` over a visual selection's lines. Lines are 1-based; a closed fold
-- at either end counts whole, as for any command on lines. Example: `zfj` on line 3 sends
-- `zf 3 4`, and Eclipse collapses lines 3-4. Why Eclipse: a fold Neovim made would be gone at
-- Eclipse's next list, and one Eclipse never heard of could not be collapsed with the ruler.
-- Only the first and last line's texts are compared: Eclipse inserting a line above a run of equal
-- lines (blank lines) is not seen, and the fold lands a line off (no text changes). `zd` and `zD`
-- where Neovim's copy shows no fold are Neovim's own: E490 at once, as in Vim, so it
-- stops a macro (`no_fold_here`). The keys reach Neovim in two ways:
--  1. Together (typed quickly, fed by a mapping or by a plug-in that lists what can follow z): a
--     buffer-local mapping of the two keys. `zf` is an operator (`g@`), so its motion, count and
--     text object are Neovim's own.
--  2. Apart: Neovim waits only `'timeoutlen'` for a mapping's second key; after that `z` is
--     Neovim's own pending command, and a slow `zE` would delete every fold in Neovim alone. So a
--     key watcher (`vim.on_key`) drops one of these keys when it is typed while Neovim's pending
--     command, as `'showcmd'` shows it, is `z`, ends that `z`, and does what the mapping does.
--     Example: `z`, two seconds, `E`: the `E` never reaches Neovim, and Eclipse is asked.
-- `z` alone is not mapped, so the user's own mappings that start with `z` work, and a plug-in that
-- lists what can follow `z` (which-key) shows its menu. `'showcmd'` is kept on: the watcher sees
-- nothing without it. `:fold`, which cannot be mapped, goes through LuaScripts.HOST_COMMANDS'
-- `translate` hook, so this script must run after it. Elsewhere (an editor that cannot fold) they
-- are Neovim's. A `:fold` line is caught as the other host commands are (typed, mapped, from a
-- macro or :normal); `:fold` inside another command (`:g/^def/.,/^$/fold`), `vim.cmd.fold()` from Lua, `:normal! zf` and a user's
-- mapping to Neovim's own `zf` make a fold in Neovim alone, which Eclipse never shows and its next
-- list removes. `.` after `zf` repeats the fold (g@ is always repeatable; Vim leaves its own zf
-- out of `.`), unless a user's own 'operatorfunc' was put back (`use_operator`). (Neovim has no `:folddelete`: deleting is `zd` only, and `:foldd` is
-- `:folddoopen`, which opens folds and stays Neovim's.)
--
-- Fold changes without a key. A plug-in's timer, a scheduled callback or a language server's
-- answer can open or close a fold while no key is typed (`vim.defer_fn(function()
-- vim.cmd('6foldclose') end, 50)`); the per-key snapshot would show it only at the next key. A
-- fold change always redraws the window, so a decoration provider (`nvim_set_decoration_provider`)
-- watches the redraws: its `on_win`, called for each window Neovim draws, only notes that the
-- current window, showing a mirrored buffer, was drawn (it may change nothing: Neovim is drawing),
-- and its `on_end` schedules one `poll` of that window for after the redraw. When `poll` finds a
-- list other than the last one reported, Neovim notifies Eclipse (`eclipse_folds_changed`), which
-- reads the state as after a key (LuaScripts.STATE_SNAPSHOT): the folds, then the cursor and the
-- selection that may have moved with them. The notification carries no state: Eclipse acts on
-- what its own read finds. A redraw that changed no fold, or a change a key's snapshot has
-- already reported, finds the same list and sends nothing; a key's change this poll finds first
-- is told, numbered, and the session drops the read when the key's snapshot came after the notice
-- (`poll_after_redraw` below). A list Eclipse sent is told too: the read brings back the cursor
-- that a fold collapsed around it moved (`M.set`). Reading the states costs about
-- 0.07 ms for 200 folds (docs/design/FOLDING.md, X12). Only the current window: it is the one
-- the snapshot reads, and the editor that shows it is the one the user looks at.
--
-- The old folds are deleted with `:noautocmd normal! zE`: Eclipse can send folds while Neovim is in
-- insert mode, and a plain `:normal` passes through normal mode, firing `ModeChanged`, which made
-- the plug-in take insert mode as ended.
--
-- An editor that cannot fold (`folding` false; no projection, or folding turned off in it): the
-- window gets `'nofoldenable'` (window-local), so a user's `'foldmethod'` cannot hide lines that
-- Eclipse shows, and the marks and `b:neovim4eclipse_folds` (the "mirrored" flag) are removed. An
-- editor that folds but has no fold yet (a plain text in the Generic Editor) is mirrored with none:
-- its `zf` makes the editor's first fold. All options are set window-local
-- (`:setlocal`), so other windows and the user's global values are untouched.
--
-- Sent as LuaScripts.FOLDS (core/LuaModules runs this file as a chunk of its own).

local enabled = vim.g.neovim4eclipse_folds
if enabled == 0 or enabled == false then
  return false
end
local M = {}
local ns = vim.api.nvim_create_namespace('neovim4eclipse_folds')
M.ns = ns
local watchers, last = {}, {}

local function setlocal(name, value)
  vim.api.nvim_set_option_value(name, value, { scope = 'local', win = 0 })
end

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
-- `g@` with it would). One set as a funcref to a lambda (`let &opfunc = {t -> ...}`, which reads
-- back as "function('<lambda>3')") cannot be: the lambda is gone once the option holds another
-- value. It is replaced, as Neovim's own `g@` mappings replace it.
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
  tell(buf, 'zf', first, last)
end
-- 'operatorfunc' holds text, not a Lua function: a Vim lambda that reads the module from
-- package.loaded, as every script of the plug-in does (`v:lua.require'...'` would search the
-- runtimepath, where a file of the user's or of a cloned repository could answer, should the
-- module be missing).
local OPERATOR = [[{_ -> luaeval("package.loaded['neovim4eclipse.folds'].hand_fold_operator()")}]]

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
    saved_operatorfunc = not current:find('<lambda>', 1, true) and current or nil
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

-- 1. The two keys together.
local function map_hand_keys(buf, on)
  for _, mode in ipairs({ 'n', 'x' }) do
    for key in pairs(HAND_KEYS) do
      if not on then
        pcall(vim.keymap.del, mode, 'z' .. key, { buffer = buf })
      elseif mode == 'n' and key == 'f' then
        vim.keymap.set(mode, 'zf', function()
          use_operator()
          return 'g@'
        end, { buffer = buf, expr = true, desc = WHAT.f })
      else
        vim.keymap.set(mode, 'z' .. key, function()
          if no_fold_here(mode, key) then
            vim.api.nvim_feedkeys('z' .. key, 'ni', false) -- Neovim's own: E490
            return
          end
          tell(vim.api.nvim_get_current_buf(), hand_command(mode, key, vim.v.count))
          if mode == 'x' then
            leave_visual(1)
          end
        end, { buffer = buf, desc = WHAT[key] })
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
    if no_fold_here(mode, typed) then
      return false -- Neovim's own z{typed}: E490
    end
    if mode == 'n' and typed == 'f' then
      use_operator()
      -- After Ctrl-O (mode "niI"), the Esc ends that one command and insert mode goes on: a
      -- Ctrl-O again makes the g@ a command, not typed text.
      local ctrl_o = vim.api.nvim_get_mode().mode:match('^ni') and string.char(15) or ''
      vim.api.nvim_feedkeys(ctrl_o .. (count > 0 and tostring(count) or '') .. 'g@', 'ni', false)
      vim.api.nvim_feedkeys(ESC, 'ni', false) -- in front of the g@: it ends the z first
      return true
    end
    tell(vim.api.nvim_get_current_buf(), hand_command(mode, typed, count))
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

-- An unload drops the buffer's fold list number. Why: a plug-in's `:edit!` (or its `:bunload` and a
-- read later) deletes every manual fold in the window and moves the fold marks past the buffer's
-- end, but keeps `b:` variables. With the number kept, the report read after it (a key that ran
-- `:edit!`) named the list Eclipse has, with no fold closed, and Eclipse opened its collapsed
-- folds; and a later `set` read kept states from the moved marks. Without it, that report names no
-- list (-1) and is dropped, and a `set` keeps nothing (`M.set`): every fold takes Eclipse's state.
-- NeovimSession sends the folds again after a reload of the editor's buffer. A buffer reloaded
-- while another editor is in front gets its folds when its editor is in front again, from a new
-- fold mirror, whose first send keeps nothing (outside `zn`, where only the missing number keeps
-- `M.set` from reading the moved marks).
vim.api.nvim_create_autocmd('BufUnload', {
  group = vim.api.nvim_create_augroup('neovim4eclipse_fold_lists', { clear = true }),
  callback = function(ev)
    if vim.b[ev.buf].neovim4eclipse_folds_list ~= nil then
      vim.b[ev.buf].neovim4eclipse_folds_list = nil
    end
  end,
})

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

-- Deletes every manual fold of the current window (zE), without ModeChanged.
-- Why: Eclipse may send folds while Neovim is in insert mode, and :normal passes through
-- normal mode on the way, which fires ModeChanged; the plug-in heard "normal" and took
-- insert mode as ended (a method typed in Eclipse then went missing). noautocmd keeps
-- that event (and the user's own autocommands) out; Neovim stays in insert mode. (Not
-- foldmethod=expr with foldexpr=0 and back: in insert mode Neovim does not recompute
-- expression folds, so the old folds stayed.)
local function delete_all_folds()
  vim.cmd('silent! noautocmd normal! zE')
end

-- The marks of buf as { first, last, index } (1-based lines, 0-based index), in index order.
local function marks(buf)
  local found = {}
  for _, m in ipairs(vim.api.nvim_buf_get_extmarks(buf, ns, 0, -1, { details = true })) do
    found[#found + 1] = { m[2] + 1, m[4].end_row + 1, m[1] - 1 }
  end
  table.sort(found, function(a, b) return a[3] < b[3] end)
  return found
end

-- The marks of buf whose fold is an outermost closed fold now, as `marks` gives them, in index
-- order. A mark names the fold that starts on its line; whether that fold is closed, and where it
-- ends, Neovim says when asked (`foldclosed`, `foldclosedend`), not the mark's end. Why: the mark's
-- end does not follow every edit as Neovim's fold does. `dd` on a fold's last line shrinks the fold
-- (3-8 becomes 3-7) while the mark, which ends at the start of the last line, keeps that line's old
-- place and ends at 8; a check of both ends took that fold as open, and its `zc` never reached
-- Eclipse. The first line follows the edits that keep the fold (probed: `dd`, `J`, `o`, `O` at
-- either end; a push of Eclipse's that replaces the fold's first line moves the mark to the
-- next line, and editor/FoldMirror sends the folds again after every changing push). The end
-- still tells apart folds that start on one line (a
-- method and its Javadoc, X3): the closed one is the mark whose end is nearest the closed fold's
-- end. Example: marks 2-10 and 2-4, `zc` on line 2 closes 2-4, so the mark 2-4 is the closed one.
local function closed_marks(buf)
  local by_line = {}
  for _, m in ipairs(marks(buf)) do
    by_line[m[1]] = by_line[m[1]] or {}
    table.insert(by_line[m[1]], m)
  end
  local found = {}
  for first, here in pairs(by_line) do
    if vim.fn.foldclosed(first) == first then -- closed, and not inside a closed fold starting earlier
      local last, best = vim.fn.foldclosedend(first), nil
      for _, m in ipairs(here) do -- in index order: on a tie the outer fold, listed first
        if not best or math.abs(m[2] - last) < math.abs(best[2] - last) then
          best = m
        end
      end
      found[#found + 1] = best
    end
  end
  table.sort(found, function(a, b) return a[3] < b[3] end)
  return found
end

function M.closed(win)
  local buf = vim.api.nvim_win_get_buf(win)
  if not vim.b[buf].neovim4eclipse_folds then
    return {}
  end
  return vim.api.nvim_win_call(win, function()
    local ids = {}
    if not vim.wo.foldenable then
      return ids -- zn: Eclipse shows every fold open, as Neovim does
    end
    for _, m in ipairs(closed_marks(buf)) do
      ids[#ids + 1] = m[3]
    end
    return ids
  end)
end

-- Opens one level of each listed fold that is an outermost closed fold now. A fold no longer closed,
-- inside another closed fold, or gone (its index past the list) is left alone. `:{first}foldopen`
-- opens one level on that line: this fold; the folds inside keep their state, so after `zM` and a
-- reopen of the class, its methods are still closed, as Vim keeps them. `:foldopen` moves neither
-- the cursor nor the view, so nothing is saved and restored as in `set`.
function M.reopen(buf, number, ids)
  if not vim.b[buf].neovim4eclipse_folds or not vim.wo.foldenable or M.list(buf) ~= number then
    return -- no folds, zn, or the indexes point into a list this buffer no longer has
  end
  local wanted = {}
  for _, id in ipairs(ids) do
    wanted[id] = true
  end
  -- Which to open is decided before any opens: opening an outer fold makes a closed fold inside
  -- it outermost, and a listed one there would otherwise open too, two levels in one call.
  local open = {}
  for _, m in ipairs(closed_marks(buf)) do
    if wanted[m[3]] then
      open[#open + 1] = m[1]
    end
  end
  for _, first in ipairs(open) do
    vim.cmd(first .. 'foldopen')
  end
end

-- The number of the fold list `set` gave the buffer, or -1 when it has none.
function M.list(buf)
  return vim.b[buf].neovim4eclipse_folds_list or -1
end

function M.watch(fn)
  watchers[#watchers + 1] = fn
end

-- Returns the ids, and whether they differ from the last list for this window and buffer (none
-- yet counts as none closed: a first poll with nothing closed is no change).
function M.poll(win)
  local ids = M.closed(win)
  local buf = vim.api.nvim_win_get_buf(win)
  local key = win .. ':' .. buf
  local joined = table.concat(ids, ',')
  local changed = (last[key] or '') ~= joined
  if changed then
    for _, fn in ipairs(watchers) do
      pcall(fn, ids, buf)
    end
  end
  last[key] = joined
  return ids, changed
end

M.watch(function(ids, buf)
  vim.api.nvim_exec_autocmds('User', { pattern = 'Neovim4EclipseFolds', modeline = false,
    data = { buf = buf, closed = ids } })
end)

-- The redraw trigger ("Fold changes without a key" above). `drawn` is set in `on_win` and read in
-- `on_end`; `scheduled` keeps to one poll however many redraws come before it runs.
local drawn, scheduled = false, false

-- Polls the current window and tells Eclipse when its closed folds changed; returns whether it
-- told. Exposed as `M.poll_after_redraw` for the specs, which call it as the scheduled callback
-- runs it. In pcall: an error here would otherwise show after every redraw; it tells nothing, and
-- the next key's snapshot reads the folds as ever.
--
-- A key's own fold change usually comes here first: Neovim redraws as soon as the key is handled,
-- and the scheduled poll may run before the session's snapshot request is handled. So Eclipse gets
-- the notice and then the snapshot, which reads the same change. Each notice carries its number
-- (`notices`), and each snapshot the number of the last notice sent before it was read
-- (`M.notices`, LuaScripts.STATE_SNAPSHOT): the session drops the read a notice asks for when a
-- snapshot it already has was read after it (StateSync, "fold notices"). Neovim's own count, read
-- with the state: no guess from when a message arrived. Example: zc, its notice 4, then the key's
-- snapshot, which says 4: the notice's read is dropped. A notice 5 sent after that snapshot is read.
local notices = 0

-- The number of the last fold notice sent (0: none yet), for the state snapshot.
function M.notices()
  return notices
end

function M.poll_after_redraw()
  scheduled = false
  local ok, told = pcall(function()
    local win = vim.api.nvim_get_current_win()
    local buf = vim.api.nvim_win_get_buf(win)
    if not vim.b[buf].neovim4eclipse_folds then
      return false
    end
    local _, changed = M.poll(win)
    if not changed then
      return false
    end
    local chan = vim.g.neovim4eclipse_channel
    if chan then
      notices = notices + 1
      vim.rpcnotify(chan, 'eclipse_folds_changed', buf, notices)
    end
    return true
  end)
  return ok and told
end

vim.api.nvim_set_decoration_provider(vim.api.nvim_create_namespace('neovim4eclipse_folds_redraw'), {
  on_win = function(_, win, buf)
    if win == vim.api.nvim_get_current_win() and vim.b[buf].neovim4eclipse_folds then
      drawn = true
    end
    return false -- no per-line callbacks
  end,
  on_end = function()
    if drawn and not scheduled then
      scheduled = true
      vim.schedule(M.poll_after_redraw)
    end
    drawn = false
  end,
})

-- zn in effect: the closed state of every existing fold, by 'first:last' and by index in the
-- buffer's list (true closed). Outer folds first: each closed one found is opened one level
-- (`:{first}foldopen`: this fold; the ones inside stay as they are), which makes the closed folds
-- inside it outermost for the next round. Each mark is taken once, so the rounds end.
-- By lines, a closed fold is keyed by Neovim's own lines (`foldclosedend`), not the mark's: the
-- mark's end does not follow `dd` on a fold's last line (`closed_marks`), and Eclipse sends the fold
-- with the lines it has now, which are Neovim's. Example: fold 3-8, `8Gdd`, `zc`: Neovim's fold is
-- 3-7, the mark still ends at 8, and Eclipse's next list has 3-7, which finds `3:7` closed. A mark's
-- own lines say only "open": with folds 3-9 and 3-8 and the same `dd`, the inner mark still reads
-- 3-8, which is now the outer fold's lines.
local function states_kept(buf)
  setlocal('foldenable', true)
  local closed, by_lines = {}, {}
  local opened = true
  while opened do
    opened = false
    for _, m in ipairs(closed_marks(buf)) do
      if not closed[m[3]] then
        closed[m[3]] = true
        by_lines[m[1] .. ':' .. vim.fn.foldclosedend(m[1])] = true
        vim.cmd(m[1] .. 'foldopen')
        opened = true
      end
    end
  end
  local states, by_index = by_lines, {}
  for _, m in ipairs(marks(buf)) do
    by_index[m[3]] = closed[m[3]] == true
    local key = m[1] .. ':' .. m[2]
    if states[key] == nil then
      states[key] = false -- open; a closed fold's mark lines, maybe stale, never say closed
    end
  end
  return states, by_index
end

-- The first line of folds[i] that no open fold inside it covers (see the comment above).
local function handle_line(folds, i, closed)
  local f = folds[i]
  local line = f[1]
  local moved = true
  while moved and line <= f[2] do
    moved = false
    for j = i + 1, #folds do
      local g = folds[j]
      if g[1] > f[2] then
        break -- sorted by first line: no later fold is inside f
      end
      if not closed[j] and g[2] <= f[2] and g[1] <= line and line <= g[2] then
        line, moved = g[2] + 1, true
      end
    end
  end
  return line <= f[2] and line or f[1]
end

function M.set(buf, folds, number, previous, folding)
  local view = vim.fn.winsaveview()
  local kept, kept_by_index = nil, nil
  local was_off = not vim.wo.foldenable
  local any_keep = false
  for _, f in ipairs(folds) do
    any_keep = any_keep or f[4] >= 0
  end
  -- The marks name list `previous` only if Neovim set it; otherwise match by lines.
  local by_index = vim.b[buf].neovim4eclipse_folds_list == previous
  local mirrored = #folds > 0 and vim.b[buf].neovim4eclipse_folds
  -- Read only when needed: it opens every closed fold, level by level (about 1 ms more per 1,000
  -- open folds than a plain set, 3 ms per 1,000 closed ones). Not after an unload, which took
  -- Neovim's folds and the list number with them (the BufUnload hook above): nothing to keep.
  if mirrored and vim.b[buf].neovim4eclipse_folds_list ~= nil and (any_keep or was_off) then
    kept, kept_by_index = states_kept(buf)
  end
  local differs = false
  vim.api.nvim_buf_clear_namespace(buf, ns, 0, -1)
  if not folding then
    setlocal('foldenable', false)
    if vim.b[buf].neovim4eclipse_folds then
      map_hand_keys(buf, false)
    end
    vim.b[buf].neovim4eclipse_folds = nil
    vim.b[buf].neovim4eclipse_folds_list = nil
    return false
  end
  setlocal('foldmethod', 'manual')
  setlocal('foldenable', true)
  setlocal('foldminlines', 0)
  delete_all_folds()
  local count = vim.api.nvim_buf_line_count(buf)
  local closed = {}
  for i, f in ipairs(folds) do
    local first, last = f[1], math.min(f[2], count)
    closed[i] = f[3]
    local neovims = nil
    if kept and f[4] >= 0 and by_index then
      neovims = kept_by_index[f[4]]
    elseif kept and (was_off or f[4] >= 0) then
      neovims = kept[f[1] .. ':' .. f[2]]
    end
    if neovims ~= nil then
      closed[i] = neovims
      -- With 'nofoldenable' Eclipse shows every fold open whatever Neovim keeps: nothing to tell.
      differs = differs or (not was_off and neovims ~= f[3])
    end
    if first < last then
      vim.cmd(first .. ',' .. last .. 'fold')
      vim.cmd(first .. 'foldopen')
      vim.api.nvim_buf_set_extmark(buf, ns, first - 1, 0, { id = i, end_row = last - 1, end_col = 0 })
    else
      closed[i] = false -- past the end of the buffer: no fold, so nothing to close
    end
  end
  for i = #folds, 1, -1 do
    if closed[i] then
      vim.cmd(handle_line(folds, i, closed) .. 'foldclose')
    end
  end
  if not vim.b[buf].neovim4eclipse_folds then
    map_hand_keys(buf, true)
  end
  vim.b[buf].neovim4eclipse_folds = true
  vim.b[buf].neovim4eclipse_folds_list = number
  if mirrored and was_off then -- zn stays (states_kept turned folding on to read)
    setlocal('foldenable', false)
  end
  vim.fn.winrestview(view)
  -- No poll here: the redraw after this set tells Eclipse when the closed folds changed, and the
  -- read that follows brings Neovim's cursor, which a fold collapsed around it moved (a hand fold
  -- made by `:3,5fold` with the cursor on line 4), and any fold `set` could not close as asked
  -- (`handle_line`'s fallback), back to Eclipse. It costs one read per send that changes them.
  return differs
end

package.loaded['neovim4eclipse.folds'] = M
return true
