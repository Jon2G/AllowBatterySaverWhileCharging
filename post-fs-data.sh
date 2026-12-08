#!/system/bin/sh
# Early boot: point LSPosed at the Magisk-stable companion APK before SystemUI starts.
# /data/app is often still CE-locked when SystemUI launches (Direct Boot); a stale or
# CE-only apk_path skips SystemUI injection → disabled QS tile + missing battery tint.

MODDIR="${0%/*}"
PKG=com.jon2g.allowbatterysaverwhilecharging
STABLE_APK="$MODDIR/xposed/AllowBatterySaverWhileCharging_xposed.apk"
LSPD_DB="/data/adb/lspd/config/modules_config.db"
DEX="$MODDIR/bin/UpdateLspdApkPath.dex"

[ -f "$STABLE_APK" ] && [ -f "$DEX" ] && [ -f "$LSPD_DB" ] || exit 0

work=/data/local/tmp/abs_modules_config.db
cp "$LSPD_DB" "$work" 2>/dev/null || exit 0
rm -f "${work}-wal" "${work}-shm" 2>/dev/null
export CLASSPATH="$DEX"
if app_process /system/bin UpdateLspdApkPath "$work" "$PKG" "$STABLE_APK" >/dev/null 2>&1; then
    cp "$work" "$LSPD_DB"
    rm -f "${LSPD_DB}-wal" "${LSPD_DB}-shm" 2>/dev/null
    chmod 666 "$LSPD_DB" 2>/dev/null
fi
rm -f "$work" 2>/dev/null
exit 0
