# Issue #2 — v0.3.5 hook did not work: diagnostic plan v3

Issue: https://github.com/Jon2G/AllowBatterySaverWhileCharging/issues/2
Date: 2026-12-12 (evening, after on-device test)

## What we know now

- Settings/QS Battery Saver work while connected; only the Android Auto
  surface is blocked (confirmed by Jonathan, correcting the earlier note).
- v0.3.5 shipped the plan-v2 approach (gearhead scope + public framework
  APIs, no obfuscated internals) and the option **still disables on
  connect**. Issue reopened.
- Constraint stands: nothing version-specific, no obfuscated gearhead
  internals (keyboard-unlock hooks broke on every AA release).

## Hypotheses, in order — test, don't guess

1. **AA reads the sticky battery intent, not `BatteryManager`.**
   `registerReceiver(null, IntentFilter(ACTION_BATTERY_CHANGED))` then
   `EXTRA_PLUGGED` / `EXTRA_STATUS` is the most common charging check and
   is untouched by an `isCharging()` fake.
2. **The gate is "connected to car", not "charging".** If so, no charging
   fake will ever unlock it. Discriminating test: wireless AA while not
   charging, or wired with charging paused (charge limit reached). If the
   option is still disabled, the gate is connection state.
3. **The hook never loads in gearhead.** LSPosed recommended scope changed
   in v0.3.5, so gearhead may not be ticked in the manager yet; or
   `handleLoadPackage` filters on process name and AA runs in a
   `:projection`-style subprocess that gets skipped.

## Step 1 — log-only diagnostic build (before any new fake)

Tag `AllowBSWhileCharging`, all inside the gearhead process:

- On load: log `packageName` + `processName` (kills hypothesis 3 in one run).
- Log calls (with a short stack trace) to:
  - `BatteryManager.isCharging()`, `getIntProperty(BATTERY_PROPERTY_STATUS)`
  - `Context.registerReceiver` / `registerReceiver` overloads when the
    filter contains `ACTION_BATTERY_CHANGED`
  - `Intent.getIntExtra` when `getAction()` is `ACTION_BATTERY_CHANGED`
    (log the extra name: `plugged` / `status`)
  - `PowerManager.isPowerSaveMode()`
- Reproduce: connect to the car, open the blocked surface, capture logcat.
  Whichever call fires at that moment is the gate. If none fire, hypothesis
  2 (connection state) moves to the top.

## Step 2 — fake only what the log proves, scoped to gearhead

- If sticky intent: prefer wrapping the receiver in
  `registerReceiver` and rewriting `EXTRA_PLUGGED=0` /
  `EXTRA_STATUS=BATTERY_STATUS_DISCHARGING` in the delivered intent.
  Fallback: hook `Intent.getIntExtra` only when the action is
  `ACTION_BATTERY_CHANGED` and the extra is `plugged`/`status`.
  Never fake other extras (level, temperature) — AA may use them for
  thermal/projection decisions.
- If connection state: stop faking charging. Next options are a UI-level
  unlock on the preference surface (public AndroidX preference classes,
  still version-independent) or accepting the AA surface stays blocked
  while Settings/QS work. Decide with Jonathan before building either.
- Keep every hook try/catch + log so a future AA release degrades to
  "blocked again", never a crash loop.

## Done when

- [ ] Diagnostic log captured on device; gate identified (sticky intent /
      connection state / hook not loading).
- [ ] Fix matches the proven gate only; no new version-specific hooks.
- [ ] Battery Saver option enabled in AA while connected; Settings/QS
      unchanged; AA connection stable on a real drive.
- [ ] Release published (module.prop, CHANGELOG.md, update.json) and
      issue #2 closed with a kind English comment asking to try it.
