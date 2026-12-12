# Issue #2 — Android Auto beta shows Battery Saver blocked while connected

Issue: https://github.com/Jon2G/AllowBatterySaverWhileCharging/issues/2
Reported: 2026-12-12, after an Android Auto beta update. The keyboard-unlock
module kept working after the same update, so this looks specific to the
Battery Saver path rather than a general hook breakage.

## Current state (main, v0.3.4)

- LSPosed scope is only `android` (system_server), `com.android.settings`,
  and `com.android.systemui` (`xposed/app/src/main/res/values/arrays.xml`).
- `MainHook.handleLoadPackage` handles exactly those three packages.
- Android Auto (`com.google.android.projection.gearhead`) is not in scope and
  has no hooks today.

## First: reproduce and pin down where the block lives

1. Record versions: Android Auto beta version, module version, Android build.
2. Capture the exact blocked UI (screenshot + which screen: Android Auto
   settings on the phone, car display, or a system Battery Saver surface
   opened from Android Auto).
3. While connected/charging, check the surfaces the module already unlocks:
   Settings Battery Saver toggle and the QS/Control Center tile. Note whether
   they are still enabled and whether Battery Saver can be turned on there
   and stays on.
4. Check logcat for the `AllowBSWhileCharging` tag during connect + toggle
   attempts, to confirm system_server/Settings/SystemUI hooks still fire.

## Hypotheses, in order

1. **Android Auto added its own gate.** If Settings/QS still work while
   connected, the blocked state is decided inside Android Auto itself, which
   the module never hooks. Fix would mean adding
   `com.google.android.projection.gearhead` to the LSPosed scope and finding
   the check that disables the option while connected/charging.
2. **Android Auto reads a system state that changed.** If Settings/QS also
   regressed, compare against the existing system_server hooks
   (`BatterySaverStateMachine`, `mIsPowered`, `REASON_PLUGGED_IN`) and check
   whether the beta changed what it queries (e.g. power-save mode reason or
   charging state) rather than the toggle enablement.
3. **Scope/enablement drift.** Confirm the module is still enabled in LSPosed
   with all three scopes after the update, and that the companion APK path
   refresh (`service.sh` / `UpdateLspdApkPath`) still resolves.

## Implementation notes

- Prefer the smallest hook that matches where the block is decided; do not
  widen scope to Android Auto unless step 3 above shows Settings/QS are fine.
- If Android Auto scope is added: update `arrays.xml`, `module.prop`
  description, README scope/install steps, and `scripts/enable-lsposed.sh`
  together so install docs stay accurate.
- Keep existing behavior intact: Battery Saver stays on while charging,
  Settings/QS toggles stay clickable, optional AOD, battery tint.
- Bump `module.prop` version/versionCode, update `CHANGELOG.md` and
  `update.json` for the release.

## Done when

- [ ] Blocked surface identified (Android Auto UI vs system surface).
- [ ] With the current Android Auto beta and the module active, the Battery
      Saver option is no longer shown blocked while connected.
- [ ] Settings and QS toggles still work while charging (no regression).
- [ ] Verified on the Pixel with the beta version recorded above.
- [ ] Release published and issue #2 closed with a note asking to try the
      new release.

## Actualización 2026-12-12 — confirmado por Jonathan

- Settings/QS también están bloqueados conectado a Android Auto con la beta nueva. No es solo la UI de AA: el bloqueo volvió en todo el sistema.
- Dirección: ampliar el scope (incluir `com.google.android.projection.gearhead` si hace falta) y/o reforzar el hook en `android`.
- **Restricción clave: nada específico de versión.** Con AA_keyboard_unlock los hooks se rompían en cada release de Android Auto; evitar nombres ofuscados/internos de gearhead que cambien por versión. Preferir APIs públicas/estables del framework y hooks en system_server; si se toca gearhead, que sea por superficie estable (clases/métodos públicos o comportamiento observable), con degradación elegante si no se encuentra el objetivo.
