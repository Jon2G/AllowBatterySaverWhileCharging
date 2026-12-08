#!/system/bin/sh
# Magisk / KernelSU late-start service: charge-level policy for Battery Saver.
# LSPosed hook allows BS while powered; this script applies the 80% / keep-until-manual policy.

MODDIR="${0%/*}"
PERSIT_DIR="/data/adb/AllowBatterySaverWhileCharging"
CONFIG_FILE="$PERSIT_DIR/config"
HOOK_CONFIG="/data/system/allowbatterysaverwhilecharging.conf"
LOG_FILE="$PERSIT_DIR/service.log"
PID_FILE="$PERSIT_DIR/service.pid"
ARMED_FILE="$PERSIT_DIR/armed"
MODULE_CONFIG="$MODDIR/config.prop"

mkdir -p "$PERSIT_DIR"

log() {
    if [ -f "$LOG_FILE" ]; then
        size=$(wc -c <"$LOG_FILE" 2>/dev/null || echo 0)
        [ "$size" -gt 65536 ] && mv "$LOG_FILE" "$LOG_FILE.1" 2>/dev/null
    fi
    echo "[$(date '+%Y-%m-%d %H:%M:%S')] $1" >>"$LOG_FILE"
}

ensure_key() {
    key=$1
    default=$2
    if ! grep -q "^${key}=" "$CONFIG_FILE" 2>/dev/null; then
        echo "${key}=${default}" >>"$CONFIG_FILE"
    fi
}

ensure_config() {
    if [ ! -f "$CONFIG_FILE" ]; then
        if [ -f "$MODULE_CONFIG" ]; then
            cp "$MODULE_CONFIG" "$CONFIG_FILE"
        else
            cat >"$CONFIG_FILE" <<'EOF'
keep_until_manual_off=false
auto_off_level=80
lock_on_plugged_in=true
lock_on_power=true
allow_aod_during_battery_saver=false
EOF
        fi
    fi
    ensure_key keep_until_manual_off false
    ensure_key auto_off_level 80
    ensure_key lock_on_plugged_in true
    ensure_key lock_on_power true
    ensure_key allow_aod_during_battery_saver false
    # Mirror for LSPosed (system_server can read /data/system)
    cp "$CONFIG_FILE" "$HOOK_CONFIG" 2>/dev/null
    chmod 644 "$HOOK_CONFIG" 2>/dev/null
    chown system:system "$HOOK_CONFIG" 2>/dev/null
    # Keep Settings.Secure in sync for Settings UI / hooks
    aod=$(cfg allow_aod_during_battery_saver)
    if [ "$aod" = "true" ] || [ "$aod" = "1" ]; then
        settings put secure abs_allow_aod_during_battery_saver 1 >/dev/null 2>&1
    else
        settings put secure abs_allow_aod_during_battery_saver 0 >/dev/null 2>&1
    fi
}

cfg() {
    sed -n "s/^${1}=//p" "$CONFIG_FILE" 2>/dev/null | tail -n 1
}

is_charging() {
    dumpsys battery 2>/dev/null | awk '
        /AC powered: true/ {c=1}
        /USB powered: true/ {c=1}
        /Wireless powered: true/ {c=1}
        /Dock powered: true/ {c=1}
        END { exit c ? 0 : 1 }'
}

battery_level() {
    dumpsys battery 2>/dev/null | awk '/level:/{print $2; exit}'
}

bs_enabled() {
    val=$(settings get global low_power 2>/dev/null)
    [ "$val" = "1" ]
}

enable_bs() {
    settings put global low_power 1 >/dev/null 2>&1
    cmd power set-mode 1 >/dev/null 2>&1
}

disable_bs() {
    cmd power set-mode 0 >/dev/null 2>&1
    settings put global low_power 0 >/dev/null 2>&1
}

arm() { echo 1 >"$ARMED_FILE"; }
disarm() { rm -f "$ARMED_FILE"; }
is_armed() { [ -f "$ARMED_FILE" ]; }

i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 120 ]; do
    sleep 2
    i=$((i + 1))
done
sleep 5

# Keep LSPosed modules.apk_path in sync with the installed companion APK.
# pm install on upgrades changes /data/app/~~… paths; stale entries break
# system_server/SystemUI injection on the *next* boot.
refresh_lsposed_apk_path() {
    pkg=com.jon2g.allowbatterysaverwhilecharging
    lspd_db=/data/adb/lspd/config/modules_config.db
    dex="$MODDIR/bin/UpdateLspdApkPath.dex"
    stable="$MODDIR/xposed/AllowBatterySaverWhileCharging_xposed.apk"
    # Prefer Magisk-stable APK (available before CE /data/app unlock).
    if [ -f "$stable" ]; then
        apk_path="$stable"
    else
        apk_path=$(pm path "$pkg" 2>/dev/null | head -n 1 | cut -d: -f2 | tr -d '\r')
    fi
    [ -n "$apk_path" ] && [ -f "$dex" ] && [ -f "$lspd_db" ] || return 0
    work=/data/local/tmp/abs_modules_config.db
    cp "$lspd_db" "$work" 2>/dev/null || return 0
    rm -f "${work}-wal" "${work}-shm" 2>/dev/null
    export CLASSPATH="$dex"
    if app_process /system/bin UpdateLspdApkPath "$work" "$pkg" "$apk_path" >/dev/null 2>&1; then
        cp "$work" "$lspd_db"
        rm -f "${lspd_db}-wal" "${lspd_db}-shm" 2>/dev/null
        chmod 666 "$lspd_db" 2>/dev/null
        log "refreshed LSPosed apk_path=$apk_path"
    fi
    rm -f "$work" 2>/dev/null
}

ensure_config
refresh_lsposed_apk_path
# SystemUI often starts before LSPosed finishes wiring app-process modules on cold
# boot (system_server + Settings still hook). One restart picks up QS unlock + tint.
MARKER="$PERSIT_DIR/systemui_rehooked"
BOOT_ID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
PREV=
[ -f "$MARKER" ] && PREV=$(cat "$MARKER" 2>/dev/null)
if [ -n "$BOOT_ID" ] && [ "$BOOT_ID" != "$PREV" ]; then
    killall com.android.systemui 2>/dev/null
    echo "$BOOT_ID" >"$MARKER"
    log "restarted SystemUI for LSPosed rehook (boot_id=$BOOT_ID)"
fi
echo $$ >"$PID_FILE"
log "service start pid=$$"

prev_bs=0
bs_enabled && prev_bs=1
# If BS is already on at boot, treat as armed
[ "$prev_bs" -eq 1 ] && arm

# Track level so auto-off only fires on crossing the threshold (e.g. 79→81),
# not when the user manually enables BS already above auto_off_level.
prev_lvl=$(battery_level)
case "$prev_lvl" in
    ''|*[!0-9]*) prev_lvl=0 ;;
esac

while true; do
    if [ -f "$MODDIR/disable" ]; then
        sleep 10
        continue
    fi

    ensure_config
    keep=$(cfg keep_until_manual_off)
    [ -z "$keep" ] && keep=false
    level_cut=$(cfg auto_off_level)
    case "$level_cut" in
        ''|*[!0-9]*) level_cut=80 ;;
    esac

    charging=0
    is_charging && charging=1

    now_bs=0
    bs_enabled && now_bs=1

    lvl=$(battery_level)
    case "$lvl" in
        ''|*[!0-9]*) lvl=0 ;;
    esac

    # User (or us) turned BS on → arm
    if [ "$prev_bs" -eq 0 ] && [ "$now_bs" -eq 1 ]; then
        arm
        log "armed (Battery Saver enabled) level=$lvl"
    fi

    # User turned BS off → disarm and do not fight
    if [ "$prev_bs" -eq 1 ] && [ "$now_bs" -eq 0 ]; then
        disarm
        log "disarmed (Battery Saver disabled)"
        prev_bs=0
        prev_lvl=$lvl
        sleep 3
        continue
    fi

    if is_armed && [ "$charging" -eq 1 ]; then
        # Auto-off only when charge crosses above the cut while armed.
        # Enabling at 85% with cut=80 must stick until the user turns it off.
        if [ "$keep" != "true" ] && [ "$prev_lvl" -le "$level_cut" ] && [ "$lvl" -gt "$level_cut" ]; then
            log "auto-off: crossed $level_cut while charging ($prev_lvl → $lvl)"
            disable_bs
            disarm
            prev_bs=0
            prev_lvl=$lvl
            sleep 5
            continue
        fi

        # Stock may race and clear BS while charging; restore only if still armed
        if [ "$now_bs" -eq 0 ]; then
            log "re-enable: stock cleared BS while charging (armed)"
            enable_bs
            now_bs=1
        fi
    fi

    prev_bs=$now_bs
    prev_lvl=$lvl
    if [ "$charging" -eq 1 ]; then
        sleep 5
    else
        sleep 15
    fi
done
