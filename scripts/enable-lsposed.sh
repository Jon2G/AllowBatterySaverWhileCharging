#!/usr/bin/env bash
# Register the companion APK in LSPosed (System Framework) using the Magisk-stable path.
set -euo pipefail
SERIAL="${1:-$(adb get-serialno)}"
PKG=com.jon2g.allowbatterysaverwhilecharging
STABLE=/data/adb/modules/AllowBatterySaverWhileCharging/xposed/AllowBatterySaverWhileCharging_xposed.apk
OUT="${TMPDIR:-/tmp}/lspd_modules_config.db"

adb -s "$SERIAL" shell "su -c \"test -f $STABLE\"" || {
  echo "Missing $STABLE — install the Magisk/KSU module first" >&2
  exit 1
}

adb -s "$SERIAL" shell 'su -c "cp /data/adb/lspd/config/modules_config.db /data/local/tmp/modules_config.db; chmod 644 /data/local/tmp/modules_config.db"'
adb -s "$SERIAL" pull /data/local/tmp/modules_config.db "$OUT" >/dev/null
sqlite3 "$OUT" "INSERT OR REPLACE INTO modules(module_pkg_name, apk_path) VALUES ('$PKG', '$STABLE');"
sqlite3 "$OUT" "INSERT OR REPLACE INTO modules_state(module_pkg_name, user_id, enabled, scope_request_blocked) VALUES ('$PKG', 0, 1, 0);"
sqlite3 "$OUT" "INSERT OR REPLACE INTO scope(module_pkg_name, app_pkg_name, user_id) VALUES ('$PKG', 'system', 0);"
adb -s "$SERIAL" push "$OUT" /data/local/tmp/modules_config.db >/dev/null
adb -s "$SERIAL" shell 'su -c "cp /data/local/tmp/modules_config.db /data/adb/lspd/config/modules_config.db; rm -f /data/adb/lspd/config/modules_config.db-wal /data/adb/lspd/config/modules_config.db-shm; chmod 666 /data/adb/lspd/config/modules_config.db"'
echo "Enabled $PKG → $STABLE (system scope) on $SERIAL — reboot required"
