#!/system/bin/sh
# Install companion LSPosed APK, seed config, and enable System Framework scope when possible.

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
    ui_print "- Enable in LSPosed → System Framework + Settings + SystemUI, then reboot"
else
    ui_print "! Missing xposed APK in module zip"
fi

ui_print "- Reboot required"
set_perm_recursive "$MODPATH" 0 0 0755 0644
[ -f "$MODPATH/service.sh" ] && set_perm "$MODPATH/service.sh" 0 0 0755
