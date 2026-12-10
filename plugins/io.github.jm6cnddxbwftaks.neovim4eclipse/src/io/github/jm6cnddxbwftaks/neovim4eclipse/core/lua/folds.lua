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
-- - `set(buf, folds, number, previous)`, used by LuaScripts.SET_FOLDS: replaces the current window's
--   folds. `folds` is a list of `{first, last, collapsed, was}` (1-based lines); `number` is the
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
-- Folds by hand are refused in a mirrored buffer: Eclipse decides where folds are, and its next
-- reconcile would replace them. `zf`, `zF`, `zd`, `zD` and `zE`, in normal and visual mode, show
-- `zf: Eclipse defines the folds in this editor`, in two places. Typed together, a buffer-local
-- mapping of the two keys refuses them. Typed apart, the mapping has timed out (`'timeoutlen'`) and
-- `z` is Neovim's own pending command, so a key watcher (`vim.on_key`) drops the second key when it
-- is typed while Neovim's pending command, as `'showcmd'` shows it, is `z`, and ends that `z`.
-- Example: `z`, two seconds, `E`: the `E` never reaches Neovim, and every fold stays. `z` alone is
-- not mapped, so the user's own mappings that start with `z` work, and a plug-in that lists what
-- can follow `z` (which-key) shows its menu. `'showcmd'` is kept on: the watcher sees nothing
-- without it. `:fold`, which cannot be mapped, is refused through LuaScripts.HOST_COMMANDS' hook,
-- so this script must run after it. Elsewhere (an editor that cannot fold) they are Neovim's. Only
-- typed command lines are caught, as for the other host commands: `vim.cmd.fold()` from Lua runs.
-- (Neovim has no `:folddelete`: deleting is `zd` only, and `:foldd` is `:folddoopen`, which opens
-- folds and stays Neovim's.)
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
-- is told, and the session drops the read when the key's snapshot came after the notice
-- (`poll_after_redraw` below). Reading the states costs about
-- 0.07 ms for 200 folds (docs/design/FOLDING.md, X12). Only the current window: it is the one
-- the snapshot reads, and the editor that shows it is the one the user looks at.
--
-- The old folds are deleted with `:noautocmd normal! zE`: Eclipse can send folds while Neovim is in
-- insert mode, and a plain `:normal` passes through normal mode, firing `ModeChanged`, which made
-- the plug-in take insert mode as ended.
--
-- An empty list means the editor cannot fold: the window gets `'nofoldenable'` (window-local), so a
-- user's `'foldmethod'` cannot hide lines that Eclipse shows, and the marks and
-- `b:neovim4eclipse_folds` (the "mirrored" flag) are removed. All options are set window-local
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

-- Making or deleting folds by hand: Eclipse decides where folds are, and its next
-- reconcile would replace them. The commands get a refusal in HOST_COMMANDS (built-in
-- commands cannot be mapped). The keys zf zF zd zD zE, in normal and visual mode, are
-- refused in two places, since they can reach Neovim in two ways:
--  1. Together (typed quickly, fed by a mapping or by a plug-in that lists what can
--     follow z): a buffer-local mapping of the two keys.
--  2. Apart: Neovim waits only 'timeoutlen' (1000 ms by default) for a mapping's second
--     key. After that z is Neovim's own pending command, and a slow zE would delete
--     every fold. So vim.on_key watches the typed keys: one of those keys typed while
--     Neovim's pending command is z is dropped, and the z ended.
-- z alone is not mapped (it was, through 0.2.22, reading the next key itself): so the
-- user's mappings that start with z work, whatever their length, and a plug-in that
-- shows what can follow z (which-key) gets its turn.
local REFUSED = 'Eclipse defines the folds in this editor'
local REFUSED_AFTER_Z = { n = { f = true, F = true, d = true, D = true, E = true },
                          x = { f = true, F = true, d = true, D = true, E = true } }
local ESC = string.char(27)

-- What each key would do, for its mapping's description: a plug-in that lists what can
-- follow z (which-key) shows it, so it names the command and says that it is off here,
-- e.g. for E: "Delete all folds: not here, Eclipse defines the folds".
local WOULD = { f = 'Create fold', F = 'Create fold for lines', d = 'Delete fold',
                D = 'Delete folds, nested too', E = 'Delete all folds' }

local function say_refused(key)
  vim.api.nvim_echo({ { 'z' .. key .. ': ' .. REFUSED } }, true, { err = true })
end

-- 1. The two keys together.
local function refuse_keys(buf, on)
  for mode, keys in pairs(REFUSED_AFTER_Z) do
    for key in pairs(keys) do
      if on then
        vim.keymap.set(mode, 'z' .. key, function()
          say_refused(key)
          if mode == 'x' then
            vim.api.nvim_feedkeys(ESC, 'n', false) -- leave visual mode, as zf does
          end
        end, { buffer = buf, desc = WOULD[key] .. ': not here, Eclipse defines the folds' })
      else
        pcall(vim.keymap.del, mode, 'z' .. key, { buffer = buf })
      end
    end
  end
end

-- 2. The keys apart. Whether Neovim's own pending command is z: what 'showcmd' would
-- show, without the count and the register that may come before it. Examples: "z",
-- "3z" and '"a2z' are a pending z; '"z' is a register waiting for its command ("zdd
-- deletes a line into register z), and "d" an operator.
local function z_pending()
  local shown = vim.api.nvim_eval_statusline('%S', {}).str
  shown = shown:gsub('^%d+', '')
  if shown:sub(1, 1) == '"' then
    shown = shown:sub(3):gsub('^%d+', '')
  end
  return shown == 'z'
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
-- it, as a refused zf does. Only typed keys: Neovim's own zE from this script
-- (delete_all_folds) and a :normal are not typed.
-- In pcall: Neovim removes an on_key function that fails, and the folds would be
-- unguarded from then on. A failure lets the key through: typing is never blocked.
-- At a typed z, 'showcmd' is turned on if it is off: z_pending() reads through it, and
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
    if not (mode and REFUSED_AFTER_Z[mode][typed] and z_pending()) then
      return false
    end
    vim.api.nvim_feedkeys(mode == 'x' and ESC .. ESC or ESC, 'ni', false)
    vim.schedule(function()
      say_refused(typed)
    end)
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

local host = package.loaded['neovim4eclipse.host_commands']
if host then
  host.refuse('fold', function()
    return vim.b.neovim4eclipse_folds and REFUSED or nil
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
-- and the scheduled poll runs before the session's snapshot request arrives. So Eclipse gets the
-- notice and then the snapshot, which reads the same change; the session drops the read the notice
-- asks for when a snapshot sent after the notice arrived was published (StateSync, "fold notices").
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
      vim.rpcnotify(chan, 'eclipse_folds_changed', buf)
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

function M.set(buf, folds, number, previous)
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
  if #folds == 0 then
    setlocal('foldenable', false)
    if vim.b[buf].neovim4eclipse_folds then
      refuse_keys(buf, false)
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
    refuse_keys(buf, true)
  end
  vim.b[buf].neovim4eclipse_folds = true
  vim.b[buf].neovim4eclipse_folds_list = number
  if mirrored and was_off then -- zn stays (states_kept turned folding on to read)
    setlocal('foldenable', false)
  end
  vim.fn.winrestview(view)
  return differs
end

package.loaded['neovim4eclipse.folds'] = M
return true
