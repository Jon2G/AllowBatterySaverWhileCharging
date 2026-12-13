# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.3.6] - 2026-12-13

### Fixed
- Android Auto Battery Saver unlock: rewrite sticky `ACTION_BATTERY_CHANGED` `plugged`/`status` extras in gearhead (v0.3.5 `BatteryManager.isCharging` alone was unused by AA) ([#2](https://github.com/Jon2G/AllowBatterySaverWhileCharging/issues/2))
- Persist Android Auto in LSPosed scope across reboot (`UpdateLspdApkPath` was wiping gearhead on every boot)

## [0.3.5] - 2026-12-12

### Fixed
- Android Auto Battery Saver gearhead scope + `BatteryManager` charge fakes ([#2](https://github.com/Jon2G/AllowBatterySaverWhileCharging/issues/2)) — insufficient alone; superseded by 0.3.6 sticky-intent rewrite

### Changed
- LSPosed scope now includes Android Auto (`com.google.android.projection.gearhead`)

## [0.3.4] - 2026-12-08

### Fixed
- LSPosed companion APK path refresh after Magisk/KSU upgrades (stale `/data/app/~~…` entry prevented System Framework + SystemUI hooks — QS stayed disabled and charging+BS tint never applied)
- Prefer Magisk-stable APK path + `post-fs-data` refresh so the companion APK is readable early
- Restart SystemUI once per boot after LSPosed is ready (cold-boot race left QS/tint unhooked)

## [0.3.3] - 2026-12-08

### Fixed
- QS Battery Saver tile unlock while charging (clear `isPluggedIn` on Compose models + force legacy tile state)
- Status-bar `#9ACD32` tint when charging + Battery Saver (track via BatteryController; override PowerSave fill)

## [0.3.2] - 2026-12-08

### Fixed
- LSPosed **Module recommended** scope lists System Framework (legacy `xposedscope` uses `android` for system_server, not `system`)

## [0.3.1] - 2026-12-08

### Fixed
- Stable signed companion APK across CI/local builds (prevents silent `pm install -r` failure and dead LSPosed hooks after upgrading Magisk zip)
- Module installer uninstalls the old companion APK when signature replace fails

### Notes
- Upgrading from **v0.3.0** may uninstall/reinstall the LSPosed companion once (new signing key). Re-enable scopes if needed, then reboot.

## [0.3.0] - 2026-12-08

### Added
- Compose QS Battery Saver tile unlock while charging (mapper + click interactor)
- Settings → Battery → Battery Saver switch: **Keep Always-on display on** during Battery Saver
- Matching WebUI / Magisk config option (`allow_aod_during_battery_saver`)
- Status-bar battery tint `#9ACD32` when charging and Battery Saver are both on

### Fixed
- Magisk auto-off now triggers only when charge **crosses** the threshold (not when enabling already above 80%)
- `PowerManagerService.setLowPowerModeInternal` gate while powered so Settings/QS can turn Battery Saver on while charging

## [0.2.0] - 2026-12-08

### Added
- Keep Battery Saver **Settings** and **Control Center (QS)** toggles enabled while charging
- LSPosed scope for Settings (`com.android.settings`) and SystemUI (`com.android.systemui`) in addition to System Framework

### Notes
- Flash zip, enable all three LSPosed scopes, reboot, then verify toggles while plugged in

## [0.1.0] - 2026-12-07

### Added
- Magisk / KernelSU module to keep Battery Saver available while charging
- LSPosed companion hook for `BatterySaverStateMachine` (required on Android 17+)
- Default auto-off above 80% while charging
- Optional keep-until-manual-off mode (WebUI)
- Prevent disable on plugged-in / on power (defaults on)
- Module WebUI, icon, and flashable zip packaging

[Unreleased]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/compare/v0.3.6...HEAD
[0.3.6]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.6
[0.3.5]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.5
[0.3.4]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.4
[0.3.3]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.3
[0.3.2]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.2
[0.3.1]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.1
[0.3.0]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.3.0
[0.2.0]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.2.0
[0.1.0]: https://github.com/Jon2G/AllowBatterySaverWhileCharging/releases/tag/v0.1.0
