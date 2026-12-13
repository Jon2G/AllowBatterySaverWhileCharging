# AllowBatterySaverWhileCharging

Keep **Battery Saver** enabled on Pixel / AOSP while the phone is charging.

Android’s `BatterySaverStateMachine` turns Battery Saver off (and refuses to turn it on) when powered. This project pairs:

1. **LSPosed hook** (`com.jon2g.allowbatterysaverwhilecharging`) — allows Battery Saver while charging  
2. **Magisk / KernelSU module** — charge-level policy + WebUI option

## Behavior

| Setting | Default | What it does |
|---------|---------|--------------|
| Prevent disable on plugged-in | **On** | Block stock “Plugged in” turn-off |
| Prevent disable on power | **On** | Hide powered state from BS auto-logic so charging alone does not clear it |
| Keep until I turn BS off | **Off** | Off: auto-off above **80%** while charging. On: stay on until you disable BS |

Manual off always wins; the module does not force Battery Saver back on until you enable it again.

## Requirements

- Root: **KernelSU Next** (or Magisk)
- **LSPosed** (e.g. Zygisk / ReZygisk + LSPosed) with scope:
  - **System Framework** (shown as recommended when the module’s `xposedscope` is read; legacy APK lists `android` for system_server)
  - **Android Auto** (`com.google.android.projection.gearhead`) — unlocks Battery Saver in AA while connected (rewrites sticky battery `plugged`/`status` extras in gearhead)
  - **Settings** (`com.android.settings`) — unlock Settings toggle while plugged in
  - **SystemUI** (`com.android.systemui`) — unlock Control Center / QS tile while plugged in
- Tested target: Pixel 11 Pro XL (`kodiak`), Android 17

## Install

1. Build / flash the Magisk module zip (installs the LSPosed companion APK).
2. Open **LSPosed** → enable **Allow Battery Saver While Charging** → scope **System Framework**, **Settings**, **SystemUI**, and **Android Auto** (or run `scripts/enable-lsposed.sh`).
3. Reboot.
4. While charging: confirm Settings and QS Battery Saver toggles stay enabled; turn BS on and confirm it stays on.
5. Optional: KernelSU module **WebUI** → check “Keep on until I turn Battery Saver off”.

### Build

```bash
# LSPosed APK (JDK 21 recommended; JDK 26 breaks AGP jlink)
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
cd xposed && ./gradlew :app:assembleRelease && cd ..

# Module zip (signs APK + packs Magisk/KSU zip)
OUT_DIR=./out ./scripts/pack-module.sh
# → out/AllowBatterySaverWhileCharging-v0.3.4.zip
```

### GitHub Release

1. Ensure `module.prop` `version` / `versionCode` match the tag (e.g. `v0.3.4`).
2. Push `main`, then either:
   - **Actions → Release module → Run workflow** with tag `v0.3.4`, or
   - `git tag v0.3.4 && git push origin v0.3.4`
3. The workflow builds the LSPosed APK, packs the Magisk zip, and publishes a GitHub Release asset.

## Config

`/data/adb/AllowBatterySaverWhileCharging/config`

```
keep_until_manual_off=false
auto_off_level=80
lock_on_plugged_in=true
lock_on_power=true
```

## Discovery note (Android 17)

`cmd power set-mode 1` / `settings put global low_power 1` while charging update settings but leave Battery Saver **OFF** (`enable && mIsPowered` guard). The LSPosed hook is required.
