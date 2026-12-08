#!/system/bin/sh
# Install companion LSPosed APK, seed config, and refresh LSPosed apk_path + scopes.

ui_print "- AllowBatterySaverWhileCharging"

PERSIT_DIR="/data/adb/AllowBatterySaverWhileCharging"
mkdir -p "$PERSIT_DIR"

if [ ! -f "$PERSIT_DIR/config" ]; then
    cp "$MODPATH/config.prop" "$PERSIT_DIR/config"
    ui_print "- Seeded config (80% auto-off; lock plug-in + power on)"
fi
# Migrate older configs
grep -q '^lock_on_plugged_in=' "$PERSIT_DIR/config" 2>/dev/null || echo 'lock_on_plugged_in=true' >> "$PERSIT_DIR/config"
grep -q '^lock_on_power=' "$PERSIT_DIR/config" 2>/dev/null || echo 'lock_on_power=true' >> "$PERSIT_DIR/config"
cp "$PERSIT_DIR/config" /data/system/allowbatterysaverwhilecharging.conf 2>/dev/null
chmod 644 /data/system/allowbatterysaverwhilecharging.conf 2>/dev/null
chown system:system /data/system/allowbatterysaverwhilecharging.conf 2>/dev/null

PKG=com.jon2g.allowbatterysaverwhilecharging
APK="$MODPATH/xposed/AllowBatterySaverWhileCharging_xposed.apk"
# Prefer Magisk-stable path so LSPosed can open the APK before /data/app is ready.
STABLE_APK="/data/adb/modules/AllowBatterySaverWhileCharging/xposed/AllowBatterySaverWhileCharging_xposed.apk"
LSPD_DB="/data/adb/lspd/config/modules_config.db"
DEX="$MODPATH/bin/UpdateLspdApkPath.dex"

refresh_lsposed_apk_path() {
    # LSPosed caches modules.apk_path. Prefer the Magisk-stable copy under
    # /data/adb/modules/… — SystemUI starts in Direct Boot before /data/app
    # (CE) is unlocked, so a pm-path entry there races and leaves QS/tint unhooked.
    # Fall back to pm path only if the stable file is missing.
    apk_path=
    if [ -f "$STABLE_APK" ]; then
        apk_path="$STABLE_APK"
    else
        apk_path=$(pm path "$PKG" 2>/dev/null | head -n 1 | cut -d: -f2 | tr -d '\r')
    fi
    if [ -z "$apk_path" ] || [ ! -f "$DEX" ] || [ ! -f "$LSPD_DB" ]; then
        return 0
    fi
    work=/data/local/tmp/abs_modules_config.db
    cp "$LSPD_DB" "$work" 2>/dev/null || return 0
    rm -f "${work}-wal" "${work}-shm" 2>/dev/null
    export CLASSPATH="$DEX"
    if app_process /system/bin UpdateLspdApkPath "$work" "$PKG" "$apk_path" >/dev/null 2>&1; then
        cp "$work" "$LSPD_DB"
        rm -f "${LSPD_DB}-wal" "${LSPD_DB}-shm" 2>/dev/null
        chmod 666 "$LSPD_DB" 2>/dev/null
        ui_print "- Refreshed LSPosed module path"
    else
        ui_print "! Could not refresh LSPosed apk_path (enable scopes manually)"
    fi
    rm -f "$work" 2>/dev/null
}

if [ -f "$APK" ]; then
    ui_print "- Installing LSPosed companion APK"
    # Signature mismatch on upgrade (different CI/local keystores) makes pm install -r
    # fail silently and leaves LSPosed pointing at a stale /data/app path. Uninstall first
    # when replace fails, then install clean.
    if ! pm install -r "$APK" >/dev/null 2>&1 && ! pm install -r --user 0 "$APK" >/dev/null 2>&1; then
        ui_print "- APK replace failed (likely signature change); uninstalling old companion"
        pm uninstall "$PKG" >/dev/null 2>&1 || true
        pm install "$APK" >/dev/null 2>&1 || pm install --user 0 "$APK" >/dev/null 2>&1
    fi
    if ! pm path "$PKG" >/dev/null 2>&1; then
        ui_print "! Companion APK install failed — enable manually after install"
    fi
    mkdir -p "$(dirname "$STABLE_APK")"
    cp "$APK" "$STABLE_APK"
    chmod 644 "$STABLE_APK"
    refresh_lsposed_apk_path
    ui_print "- Enable in LSPosed → System Framework + Settings + SystemUI, then reboot"
else
    ui_print "! Missing xposed APK in module zip"
fi

ui_print "- Reboot required"
set_perm_recursive "$MODPATH" 0 0 0755 0644
[ -f "$MODPATH/service.sh" ] && set_perm "$MODPATH/service.sh" 0 0 0755
[ -f "$MODPATH/bin/UpdateLspdApkPath.dex" ] && set_perm "$MODPATH/bin/UpdateLspdApkPath.dex" 0 0 0644
