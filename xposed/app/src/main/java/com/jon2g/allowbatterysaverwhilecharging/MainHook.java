package com.jon2g.allowbatterysaverwhilecharging;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Allows Battery Saver to stay enabled while the device is powered/charging.
 *
 * Defaults (overridable via Magisk config synced to {@link #CONFIG_PATH}):
 * <ul>
 *   <li>{@code lock_on_plugged_in=true} — block disable when reason is "Plugged in"</li>
 *   <li>{@code lock_on_power=true} — block any disable while actually powered</li>
 * </ul>
 *
 * Charge-level policy (80% / keep-until-manual) is enforced by the Magisk service.
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "AllowBSWhileCharging";
    private static final String REASON_STRING_PLUGGED_IN = "Plugged in";
    /** Mirror written by the Magisk/KSU service (system-readable). */
    private static final String CONFIG_PATH =
            "/data/system/allowbatterysaverwhilecharging.conf";

    private Class<?> batterySaverStateMachineClass;
    private Field mIsPoweredField;

    /** Real charger state, tracked separately from the faked {@code mIsPowered}. */
    private volatile boolean reallyPowered = false;

    private volatile boolean lockOnPluggedIn = true;
    private volatile boolean lockOnPower = true;
    private long lastConfigLoadMs = 0L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        reloadConfig(true);
        log("Hooking system_server BatterySaverStateMachine"
                + " lock_on_plugged_in=" + lockOnPluggedIn
                + " lock_on_power=" + lockOnPower);

        batterySaverStateMachineClass = XposedHelpers.findClassIfExists(
                "com.android.server.power.batterysaver.BatterySaverStateMachine",
                lpparam.classLoader);
        if (batterySaverStateMachineClass == null) {
            log("BatterySaverStateMachine not found");
            return;
        }

        try {
            mIsPoweredField = XposedHelpers.findField(batterySaverStateMachineClass, "mIsPowered");
        } catch (Throwable t) {
            log("mIsPowered field missing: " + t);
            return;
        }

        hookEnableBatterySaver();
        hookBatteryStatusPaths();
        log("Hooks installed");
    }

    private void hookEnableBatterySaver() {
        XposedBridge.hookAllMethods(batterySaverStateMachineClass, "enableBatterySaverLocked",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        reloadConfig(false);
                        boolean enable = param.args.length > 0 && Boolean.TRUE.equals(param.args[0]);

                        if (!enable) {
                            // Only block stock charger-driven disables. Manual / settings /
                            // Magisk policy (80% auto-off) must still be able to turn BS off.
                            if (lockOnPluggedIn && containsPluggedInReason(param.args)) {
                                log("Block disable: Plugged in");
                                param.setResult(null);
                                return;
                            }
                        }

                        if (enable && isPowered(param.thisObject)) {
                            log("Fake unpowered for enable while charging");
                            setPowered(param.thisObject, false);
                        }
                    }
                });
    }

    private void hookBatteryStatusPaths() {
        XposedBridge.hookAllMethods(batterySaverStateMachineClass, "setBatteryStatus",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        reloadConfig(false);
                        // Stock just wrote the real charger bit; remember it, then fake.
                        reallyPowered = isPowered(param.thisObject);
                        if (reallyPowered && (lockOnPluggedIn || lockOnPower)) {
                            setPowered(param.thisObject, false);
                        }
                    }
                });

        XC_MethodHook fakeUnpoweredIfNeeded = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                reloadConfig(false);
                if (isPowered(param.thisObject)) {
                    reallyPowered = true;
                }
                if (reallyPowered && (lockOnPluggedIn || lockOnPower)) {
                    setPowered(param.thisObject, false);
                }
            }
        };

        XposedBridge.hookAllMethods(batterySaverStateMachineClass, "doAutoBatterySaverLocked",
                fakeUnpoweredIfNeeded);
        XposedBridge.hookAllMethods(batterySaverStateMachineClass, "updateStateLocked",
                fakeUnpoweredIfNeeded);
    }

    private void reloadConfig(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastConfigLoadMs < 2000L) {
            return;
        }
        lastConfigLoadMs = now;

        File file = new File(CONFIG_PATH);
        if (!file.isFile()) {
            // Defaults when Magisk service has not synced yet
            lockOnPluggedIn = true;
            lockOnPower = true;
            return;
        }

        Map<String, String> map = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        } catch (Throwable t) {
            log("config read failed: " + t);
            return;
        }

        lockOnPluggedIn = parseBool(map.get("lock_on_plugged_in"), true);
        lockOnPower = parseBool(map.get("lock_on_power"), true);
    }

    private static boolean parseBool(String value, boolean defaultValue) {
        if (value == null || value.isEmpty()) {
            return defaultValue;
        }
        return "true".equalsIgnoreCase(value) || "1".equals(value);
    }

    private static boolean containsPluggedInReason(Object[] args) {
        return Arrays.asList(args).contains(REASON_STRING_PLUGGED_IN);
    }

    private boolean isPowered(Object stateMachine) {
        try {
            return mIsPoweredField.getBoolean(stateMachine);
        } catch (IllegalAccessException e) {
            return false;
        }
    }

    private void setPowered(Object stateMachine, boolean powered) {
        try {
            mIsPoweredField.setBoolean(stateMachine, powered);
        } catch (IllegalAccessException ignored) {
        }
    }

    private static void log(String message) {
        XposedBridge.log(TAG + ": " + message);
    }
}
