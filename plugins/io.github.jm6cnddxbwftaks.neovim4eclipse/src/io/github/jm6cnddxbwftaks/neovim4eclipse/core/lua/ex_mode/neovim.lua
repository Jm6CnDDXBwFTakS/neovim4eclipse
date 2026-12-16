-- SPDX-FileCopyrightText: 2026 Jm6CnDDXBwFTakS
-- SPDX-License-Identifier: EPL-2.0

-- The Ex mode module's adapter (part of `neovim4eclipse.ex_mode`; init.lua says how its two files
-- fit together): the one place that knows how Neovim's own Ex mode is built inside. Neovim offers
-- no API for Ex mode (0.13.0), so the plug-in reaches into five of its internals, and only here:
--
-- 1. `vim._core.exmode`'s `open` (`package.loaded`), which `1q:` and `:exmode` call each time:
--    replaced by a wrapper, so the plug-in sees each Ex mode that opens.
-- 2. The Enter maps (`<CR>`, `<NL>`, in Normal and Insert mode) that `open` sets on the Ex window's
--    buffer, each a Lua function (exmode.lua's `run`): replaced by wrappers that call it.
-- 3. `run` reaching `vim.api.nvim_exec2` and `vim.cmd` by name when it runs: while a wrapper of
--    2 runs, both are swapped for checked versions, and a call not made from inside another
--    (`depth` 0, see wrap_lines; not the commands it runs, nor their autocommands) goes
--    through the policy's check first. Example: Enter on `tabn 3` calls
--    `nvim_exec2('tabn 3', { output = true })`; the check turns it into Eclipse's `:tabnext 3`.
-- 4. `vim._core.cmdwin`'s `_cleanup`, which ends a command-line window (Ex mode is one): the
--    plug-in ends Ex mode with it, as Ex mode itself does for `:vi`.
-- 5. `vim._core.ex_docmd`, which `run` calls (through `block_complete`) to learn whether a block
--    (`if 1`, ..., `endif`) is complete: it runs the lines typed so far inside `if v:false` ...
--    `endif`, to be skipped, but a line that closes that `if` itself runs for real (`endif|qa!`
--    ended the embedded Neovim). While a wrapper of 2 runs, it is swapped too, and each line it
--    reads for Ex mode goes through the same check: a line the check would not leave as it is
--    reaches it as a comment (`"`). The block itself, once complete, runs through route 3, checked
--    again as a whole.
--
-- What keeps it safe: a fingerprint of that code. Every function the five routes run is walked
-- (`fingerprint()`), with the sets of names they hold (`exit_cmds`) and whether the `api` they
-- call is `vim.api` itself, the table route 3 swaps in. Only a Neovim whose fingerprint is in
-- KNOWN gets Ex mode; any other refuses it (the policy says so on `1q:`). So a Neovim release that changes how Ex mode runs a
-- line (a third route to `nvim_exec2`, a `local exec2` captured once, a new map) turns Ex mode
-- off until the plug-in is checked against it, instead of letting lines past the check.
-- Example: exmode.lua edited to `local exec2 = vim.api.nvim_exec2` gives another fingerprint, and
-- `:exmode` says Ex mode is off.
--
-- Why a walk with `jit.util`, not a hash of `string.dump`: LuaJIT seeds its string hash anew at
-- each start, and `string.dump` writes a table constant (`{ buf = ... }`) in the order of that
-- hash, so the same Neovim gives a new dump at each start (cmdwin.open did, 8 starts of 8). The
-- walk reads the instructions and constants one by one, and a table constant's keys sorted. What
-- it leaves out, on purpose: line numbers and names, so a comment or a blank line moved in
-- exmode.lua keeps the fingerprint. The walk gives the same text on Linux arm64, macOS arm64 and
-- Windows arm64 and x64 (LuaJIT's bytecode does not depend on the machine); ex_mode_spec.lua
-- checks the fingerprint on each system the tests run on. Read at Neovim's start, before Ex mode
-- ran: LuaJIT rewrites a function's instructions once the function or one of its loops turned
-- hot (`FUNCF` becomes `JFUNCF`, or `IFUNCF` when it cannot be compiled; `LOOP` becomes `JLOOP`
-- and the trace's number), so the same code read later may differ. A function that takes `...`
-- (`N_`) is never compiled, and keeps its instructions.
--
-- When Neovim moves on (docs/UPGRADING.md, "Neovim release"): `ex_mode_spec.lua` fails on the
-- new Neovim's fingerprint. Read what changed in exmode.lua and cmdwin.lua, and in each Lua
-- function they hold as an upvalue (today `N_`, the function `vim.fn.gettext` gives, made in
-- vim/_core/editor.lua for every `vim.fn` name), check the five routes above against it, run the Ex mode tests, then add the fingerprint the spec printed to KNOWN.
--
-- The interface the policy uses (init.lua), nothing else:
-- - `supported()`: true, or false and why Ex mode is off here.
-- - `wrap_open(fn)`: Ex mode's `open` becomes `fn(open)`; `open` is Neovim's own.
-- - `ex_window(caller)`: after Neovim's `open` ran in window `caller`, the Ex window's buffer, or
--   nil when none opened (E1292: a command-line window was open already).
-- - `wrap_lines(buf, check, after)`: the Enter maps of Ex buffer `buf` check each command before it
--   runs. `check(src, ends)` returns nil to run it as it is, a string to run instead, or
--   `{ later = cmd }` to end Ex mode and run `cmd` after, in the window Ex mode ran in; `ends` is
--   whether Ex mode ends itself before that command (its exit route). `after(later)` runs once the
--   map is over, with that `{ later = cmd, win = window }` or nil. Returns how many maps it wrapped.
-- - `close(buf)`: ends Ex mode on buffer `buf`, leaving Insert mode.
-- - `open()`: opens Ex mode in the current window, through the wrapper.

local N = {}

--- The fingerprints of the Ex modes the plug-in was checked against, and the Neovim each was
--- measured in. The one list: the spec reads it, the refusal names the versions.
N.KNOWN = {
  ['672f4defc8887511103506d805236204aba28db74a0cb4df2a4e970d975338c5'] = '0.13.0',
}

-- A module built into Neovim, or nil: from `package.loaded`, else from `package.preload`, where
-- Neovim keeps the modules compiled into it. Never `require`, which goes on to search the
-- runtimepath and `./?.lua` for a module not built in (a Neovim that renamed it, a Neovim without
-- LuaJIT), where a file of the user's or of a cloned repository (`jit/util.lua`) would run.
local function builtin(name)
  local m = package.loaded[name]
  local load = package.preload[name]
  if m == nil and type(load) == 'function' then
    local ok, loaded = pcall(load, name)
    if ok and loaded ~= nil then
      package.loaded[name] = loaded
      m = loaded
    end
  end
  return m
end
local function exmode()
  return builtin('vim._core.exmode')
end
local function cmdwin()
  return builtin('vim._core.cmdwin')
end

-- Writes value v into out, the same text for the same value whatever its table's hash order.
-- A table constant of LuaJIT's (a template the code copies, `{ buf = ... }`) marks a slot the
-- code fills when it runs with the table itself: that is written SLOT.
local function serialize(v, out)
  if type(v) ~= 'table' then
    out[#out + 1] = type(v) .. ':' .. tostring(v)
    return
  end
  local keys = {}
  for k in pairs(v) do
    keys[#keys + 1] = k
  end
  table.sort(keys, function(a, b)
    if type(a) ~= type(b) then
      return type(a) < type(b)
    end
    return a < b
  end)
  out[#out + 1] = '{'
  for _, k in ipairs(keys) do
    serialize(k, out)
    out[#out + 1] = '='
    if rawequal(v[k], v) then
      out[#out + 1] = 'SLOT'
    else
      serialize(v[k], out)
    end
    out[#out + 1] = ','
  end
  out[#out + 1] = '}'
end

-- Whether table t is a set of names, each key a string, each value true: `exit_cmds`, the
-- commands Ex mode ends at, written as code. Not a table Ex mode fills as it runs (`cont_lines`,
-- keyed by line number; cmdwin's `state`), which would change the fingerprint once Ex mode has
-- been used, nor an empty one.
local function name_set(t)
  if next(t) == nil then
    return false
  end
  for k, v in pairs(t) do
    if type(k) ~= 'string' or v ~= true then
      return false
    end
  end
  return true
end

-- The code of function or prototype f alone: its shape, each instruction, each constant; a
-- prototype it holds (a closure it makes) written PROTO. No name or line number: so the same
-- code gives the same text whatever its chunk is named (`@vim/_core/exmode` on Linux, `?` on
-- Windows, whose Neovim builds its own modules without names) and wherever a comment moved it.
local function code(f)
  local ju = builtin('jit.util')
  local fi = ju.funcinfo(f)
  local out = { ('F p%d s%d u%d v%s k%d g%d\n'):format(fi.params, fi.stackslots, fi.upvalues,
    tostring(fi.isvararg), fi.nconsts, fi.gcconsts) }
  local pc = 0
  while true do
    local ins, m = ju.funcbc(f, pc)
    if not ins then
      break
    end
    out[#out + 1] = ('%d/%d '):format(ins, m)
    pc = pc + 1
  end
  out[#out + 1] = '\nK'
  for i = 0, fi.nconsts - 1 do
    serialize(ju.funck(f, i), out)
  end
  for i = -1, -fi.gcconsts, -1 do
    local k = ju.funck(f, i)
    if type(k) == 'proto' then
      out[#out + 1] = 'PROTO'
    else
      serialize(k, out)
    end
  end
  return table.concat(out)
end

-- Whether v is a function written in Lua, whose code `code` can read (not one of C's).
local function lua_function(v)
  return type(v) == 'function' and debug.getinfo(v, 'S').what ~= 'C'
end

-- Writes into out the code of function f and of all it reaches: the prototypes it holds (`run`
-- inside `open`), and every Lua function it holds as an upvalue (`block_complete`,
-- `fill_history`, and `N_`, Neovim's gettext), each once. Of its other upvalues: a set of names
-- is written (`exit_cmds`, the commands Ex mode ends at), and whether one is `vim.api` itself
-- (`local api = vim.api`: what route 3 swaps nvim_exec2 in). A copy of it, or a table holding a
-- captured nvim_exec2, would give another fingerprint. Every Lua upvalue, not only those of the
-- same file: a chunk's name cannot tell the files apart where all are named `?`.
local function walk(f, out, seen)
  if seen[f] then
    out[#out + 1] = 'SEEN\n'
    return
  end
  seen[f] = true
  out[#out + 1] = code(f)
  out[#out + 1] = '\n'
  local ju = builtin('jit.util')
  for i = -1, -ju.funcinfo(f).gcconsts, -1 do
    local k = ju.funck(f, i)
    if type(k) == 'proto' then
      walk(k, out, seen)
    end
  end
  if type(f) == 'function' then
    local i = 1
    while true do
      local name, v = debug.getupvalue(f, i)
      if not name then
        break
      end
      if lua_function(v) then
        walk(v, out, seen)
      elseif rawequal(v, vim.api) then
        out[#out + 1] = 'U vim.api\n'
      elseif type(v) == 'table' and name_set(v) then
        out[#out + 1] = 'U '
        serialize(v, out)
        out[#out + 1] = '\n'
      end
      i = i + 1
    end
  end
end

-- Ex mode's `open` as Neovim made it, kept when the policy wraps it: the fingerprint is read
-- from it, never from the wrapper.
local neovim_open

--- The fingerprint of this Neovim's Ex mode: the SHA-256 of the walk of every function the routes
--- above run (exmode's `open`, cmdwin's `open` and `_cleanup`), or nil and why it cannot be taken.
function N.fingerprint()
  local ex, cw = exmode(), cmdwin()
  local open = neovim_open or (type(ex) == 'table' and ex.open)
  if type(open) ~= 'function' then
    return nil, 'Neovim has no vim._core.exmode.open'
  end
  if type(cw) ~= 'table' or type(cw.open) ~= 'function' or type(cw._cleanup) ~= 'function' then
    return nil, 'Neovim has no vim._core.cmdwin.open and _cleanup'
  end
  if type(builtin('jit.util')) ~= 'table' then
    return nil, 'this Neovim has no LuaJIT'
  end
  local out = {}
  for _, f in ipairs({ open, cw.open, cw._cleanup }) do
    walk(f, out, {})
  end
  return vim.fn.sha256(table.concat(out))
end

--- Whether the plug-in may run this Neovim's Ex mode: true, or false and why not.
function N.supported()
  local fp, why = N.fingerprint()
  if not fp then
    return false, why
  end
  if not N.KNOWN[fp] then
    local versions = vim.tbl_values(N.KNOWN)
    table.sort(versions)
    return false, ('it is not the Ex mode of Neovim %s, the one the plug-in was checked against'):format(
      table.concat(versions, ', '))
  end
  return true
end

function N.wrap_open(fn)
  local ex = exmode()
  if type(ex) ~= 'table' or type(ex.open) ~= 'function' then
    return -- no Ex mode in this Neovim: nothing to wrap
  end
  neovim_open = neovim_open or ex.open
  ex.open = fn(neovim_open)
end

--- Opens Ex mode in the current window, through the wrapper (as `:exmode` does).
function N.open()
  exmode().open()
end

function N.ex_window(caller)
  if vim.api.nvim_get_current_win() == caller or vim.fn.win_gettype() ~= 'command' then
    return nil
  end
  return vim.api.nvim_get_current_buf()
end

-- Which calls are Ex mode's own lines, while its Enter map runs: every call of a swapped
-- function (routes 3 and 5) that is not made from inside another one, `depth` 0. Ex mode makes
-- its own calls from there (`run`, the function it hands to nvim_win_call, `block_complete`);
-- what a line runs in turn (`vim.cmd`'s own nvim_exec2, an autocommand, a user command) is one
-- level deeper, and passes as it is, so the check sees each line once. Not by which code made the
-- call: a chunk's name says nothing on Windows (all are `?`), and a function's instructions
-- change once LuaJIT compiles one of its loops, which it does when a loop turns hot, at no
-- moment one can tell. Example: Enter on `tabn 3` calls nvim_exec2 at depth 0, Enter on `qa!`
-- calls vim.cmd at depth 0, both checked; Enter on `w`, Neovim's own, runs it at depth 1, where a
-- BufWritePre that calls vim.cmd is left alone. What else runs at depth 0 during the map is
-- checked too: refused, or sent to Eclipse as if typed, never run past the check. That is the
-- autocommands Ex mode's own closing fires before an exit command (`_cleanup`: CmdwinLeave,
-- WinClosed, the caller window's WinEnter and BufEnter; `:quit`'s QuitPre), and a plug-in's
-- callback on the transcript's lines. Example: a BufEnter that runs `vim.cmd('edit')` after `q`
-- in Ex mode reloads the file through Eclipse, not in Neovim.
function N.wrap_lines(buf, check, after)
  local wrapped = 0
  for _, mode in ipairs({ 'n', 'i' }) do
    for _, lhs in ipairs({ '<CR>', '<NL>' }) do
      local map = vim.fn.maparg(lhs, mode, false, true)
      if map.buffer == 1 and type(map.callback) == 'function' then
        local run = map.callback
        wrapped = wrapped + 1
        vim.keymap.set(mode, lhs, function()
          local exec2, cmd, docmd = vim.api.nvim_exec2, vim.cmd, vim._core.ex_docmd
          local later
          local depth = 0
          -- Calls fn(...) one level deeper, and returns what it returns, or raises its error.
          local function back(ok, ...)
            depth = depth - 1
            if not ok then
              error((...), 0)
            end
            return ...
          end
          local function deeper(fn, ...)
            depth = depth + 1
            return back(pcall(fn, ...))
          end
          -- What `run` runs through nvim_exec2: every command but the ones Ex mode ends before.
          -- In the window Ex mode runs in (nvim_win_call): an Eclipse command is not run there but
          -- after (`later`), once Ex mode is closed, so that Eclipse's switch of editors is not
          -- undone by nvim_win_call putting the Ex window back. One Eclipse command per Enter (a
          -- line holds at most one): a second one is dropped, never run in Neovim.
          vim.api.nvim_exec2 = function(src, ...)
            if depth == 0 and type(src) == 'string' then
              local instead = check(src, false)
              if type(instead) == 'table' then
                later = later or { cmd = instead.later, win = vim.api.nvim_get_current_win() }
                return { output = '' }
              end
              src = instead or src
            end
            return deeper(exec2, src, ...)
          end
          -- What `run` runs through vim.cmd: a command Ex mode ends before (`:q`, `:wq`), run
          -- once Ex mode closed, in the window it ran in. `vim.cmd.stopinsert()` and the like
          -- pass through: only a call with a string is a line.
          vim.cmd = setmetatable({}, {
            __index = cmd,
            __call = function(_, src, ...)
              if depth == 0 and type(src) == 'string' then
                local instead = check(src, true)
                if type(instead) == 'table' then
                  instead = instead.later
                end
                src = instead or src
              end
              return deeper(cmd, src, ...)
            end,
          })
          -- Route 5: the lines `block_complete` hands to ex_docmd to skip, which a line that ends
          -- the skipped `if` would run (`endif|e x`). One the check would not leave as it is
          -- (an Eclipse command, alone or among others) reaches it as a comment. Example: block
          -- `if 1`, `endif|qa!` is probed as `if 1`, `"`; it then runs whole through route 3,
          -- whose check refuses it.
          vim._core.ex_docmd = function(getline, ...)
            if depth == 0 and type(getline) == 'function' then
              local lines = getline
              getline = function(...)
                local line = lines(...)
                if type(line) == 'string' and check(line, false) ~= nil then
                  return '"'
                end
                return line
              end
            end
            return deeper(docmd, getline, ...)
          end
          local ok, err = pcall(run)
          vim.api.nvim_exec2, vim.cmd, vim._core.ex_docmd = exec2, cmd, docmd
          after(later)
          -- An error of Ex mode's own once its window is gone (the guard closed it while a
          -- command ran: `:help` enters another window, and `run` then writes the transcript to
          -- a buffer no longer there): nothing to show, Ex mode has ended.
          if not ok and vim.api.nvim_buf_is_valid(buf) then
            error(err, 0)
          end
        end, { buffer = buf, desc = 'Ex mode: run the line, Eclipse\'s commands through Eclipse' })
      end
    end
  end
  return wrapped
end

function N.close(buf)
  vim.cmd.stopinsert()
  local cw = cmdwin()
  if cw and cw._cleanup then
    pcall(cw._cleanup)
  end
  if vim.api.nvim_buf_is_valid(buf) then
    for _, win in ipairs(vim.fn.win_findbuf(buf)) do
      pcall(vim.api.nvim_win_close, win, true)
    end
  end
end

package.loaded['neovim4eclipse.ex_mode.neovim'] = N
