package com.jon2g.allowbatterysaverwhilecharging;

import android.content.Context;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Allows Battery Saver to stay enabled while the device is powered/charging,
 * keeps Settings / QS toggles clickable while plugged in, optionally keeps AOD
 * on during Battery Saver, and tints the status-bar battery icon when charging
 * with Battery Saver active.
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "AllowBSWhileCharging";
    private static final String REASON_STRING_PLUGGED_IN = "Plugged in";
    /** AOSP {@code BatterySaverController.REASON_PLUGGED_IN}. */
    private static final int REASON_CODE_PLUGGED_IN = 7;
    /** {@code PowerManager.ServiceType.AOD} / BatterySaverPolicy case 14. */
    private static final int SERVICE_TYPE_AOD = 14;
    /** Settings.Secure key for AOD-during-BS (Settings UI + WebUI). */
    public static final String SECURE_ALLOW_AOD_DURING_BS = "abs_allow_aod_during_battery_saver";
    /** Yellow-green tint for charging + Battery Saver. */
    private static final int TINT_CHARGING_BS_ARGB = 0xFF9ACD32;
    /** Mirror written by the Magisk/KSU service (system-readable). */
    private static final String CONFIG_PATH =
            "/data/system/allowbatterysaverwhilecharging.conf";

    private Class<?> batterySaverStateMachineClass;
    private Field mIsPoweredField;

    /** Real charger state, tracked separately from the faked {@code mIsPowered}. */
    private volatile boolean reallyPowered = false;

    private volatile boolean lockOnPluggedIn = true;
    private volatile boolean lockOnPower = true;
    private volatile boolean allowAodDuringBatterySaver = false;
    private long lastConfigLoadMs = 0L;

    /**
     * True while status-bar attribution is PowerSave and the device is also
     * charging — used to retint PowerSave fill to {@link #TINT_CHARGING_BS_ARGB}.
     */
    private volatile boolean chargingAndPowerSave = false;
    private volatile long composeTintColor = 0L;
    private volatile boolean composeTintResolved = false;
    private volatile long originalDarkPowerSaveFill = 0L;
    private volatile long originalLightPowerSaveFill = 0L;
    private volatile boolean powerSaveFillCaptured = false;
    private Class<?> darkPowerSaveClass;
    private Class<?> lightPowerSaveClass;

    /** Rate-limit gearhead Intent.getIntExtra rewrite logs. */
    private volatile long lastGearheadPluggedLogMs = 0L;
    private volatile long lastGearheadStatusLogMs = 0L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        String pkg = lpparam.packageName;
        if ("android".equals(pkg)) {
            hookSystemServer(lpparam.classLoader);
            return;
        }
        if ("com.android.settings".equals(pkg)) {
            log("Hooking Settings for Battery Saver toggle unlock + AOD preference");
            hookSettingsToggle(lpparam.classLoader);
            hookSettingsAodPreference(lpparam.classLoader);
            log("Settings hooks installed");
            return;
        }
        if ("com.android.systemui".equals(pkg)) {
            log("Hooking SystemUI for Battery Saver QS unlock + AOD + battery tint");
            hookSystemUiToggle(lpparam.classLoader);
            hookSystemUiAodPowerSave(lpparam.classLoader);
            hookSystemUiBatteryTint(lpparam.classLoader);
            log("SystemUI hooks installed");
            return;
        }
        if ("com.google.android.projection.gearhead".equals(pkg)) {
            log("Hooking Android Auto (gearhead) process=" + lpparam.processName
                    + " package=" + lpparam.packageName);
            hookGearheadBatteryManager(lpparam.classLoader);
            hookGearheadBatteryChangedIntent(lpparam.classLoader);
            log("Android Auto hooks installed process=" + lpparam.processName);
        }
    }

    /**
     * Android Auto greys Battery Saver while connected by reading charge state.
     * v0.3.5: BatteryManager fakes alone were insufficient (AA prefers sticky
     * ACTION_BATTERY_CHANGED). Keep BM fakes; rewrite plugged/status extras.
     * Public framework APIs only — no gearhead internals.
     */
    private void hookGearheadBatteryManager(ClassLoader cl) {
        Class<?> bm = XposedHelpers.findClassIfExists("android.os.BatteryManager", cl);
        if (bm == null) {
            log("BatteryManager not found in gearhead");
            return;
        }
        // BatteryManager.BATTERY_PROPERTY_STATUS / BATTERY_STATUS_DISCHARGING
        final int batteryPropertyStatus = 6;
        final int batteryStatusDischarging = 3;
        try {
            XposedBridge.hookAllMethods(bm, "isCharging", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    log("gearhead BatteryManager.isCharging → false");
                    param.setResult(false);
                }
            });
            log("hooked BatteryManager.isCharging → false (gearhead)");
        } catch (Throwable t) {
            log("BatteryManager.isCharging hook failed: " + t);
        }
        try {
            XposedBridge.hookAllMethods(bm, "getIntProperty", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    int prop = (Integer) param.args[0];
                    if (prop != batteryPropertyStatus) {
                        return;
                    }
                    log("gearhead BatteryManager.getIntProperty(STATUS) → DISCHARGING");
                    param.setResult(batteryStatusDischarging);
                }
            });
            log("hooked BatteryManager.getIntProperty(STATUS) → DISCHARGING (gearhead)");
        } catch (Throwable t) {
            log("BatteryManager.getIntProperty hook failed: " + t);
        }
    }

    /** Rewrite sticky battery extras so AA sees unplugged / discharging. */
    private void hookGearheadBatteryChangedIntent(ClassLoader cl) {
        Class<?> intentClass = XposedHelpers.findClassIfExists("android.content.Intent", cl);
        if (intentClass == null) {
            log("Intent not found in gearhead");
            return;
        }
        final String actionBatteryChanged = "android.intent.action.BATTERY_CHANGED";
        final String extraPlugged = "plugged";
        final String extraStatus = "status";
        // BatteryManager.BATTERY_STATUS_DISCHARGING
        final int batteryStatusDischarging = 3;
        try {
            XposedBridge.hookAllMethods(intentClass, "getIntExtra", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                        return;
                    }
                    Object thisIntent = param.thisObject;
                    String action;
                    try {
                        action = (String) XposedHelpers.callMethod(thisIntent, "getAction");
                    } catch (Throwable t) {
                        return;
                    }
                    if (!actionBatteryChanged.equals(action)) {
                        return;
                    }
                    String name = (String) param.args[0];
                    long now = System.currentTimeMillis();
                    if (extraPlugged.equals(name)) {
                        if (now - lastGearheadPluggedLogMs > 5000L) {
                            lastGearheadPluggedLogMs = now;
                            log("gearhead Intent.getIntExtra(plugged) → 0");
                        }
                        param.setResult(0);
                    } else if (extraStatus.equals(name)) {
                        if (now - lastGearheadStatusLogMs > 5000L) {
                            lastGearheadStatusLogMs = now;
                            log("gearhead Intent.getIntExtra(status) → DISCHARGING");
                        }
                        param.setResult(batteryStatusDischarging);
                    }
                }
            });
            log("hooked Intent.getIntExtra for ACTION_BATTERY_CHANGED (gearhead)");
        } catch (Throwable t) {
            log("Intent.getIntExtra hook failed: " + t);
        }
    }

    private void hookSystemServer(ClassLoader cl) {
        reloadConfig(true);
        log("Hooking system_server BatterySaverStateMachine"
                + " lock_on_plugged_in=" + lockOnPluggedIn
                + " lock_on_power=" + lockOnPower
                + " allow_aod_during_battery_saver=" + allowAodDuringBatterySaver);

        batterySaverStateMachineClass = XposedHelpers.findClassIfExists(
                "com.android.server.power.batterysaver.BatterySaverStateMachine",
                cl);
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
        hookSetLowPowerModeInternal(cl);
        hookBatterySaverPolicyAod(cl);
        log("system_server hooks installed");
    }

    /**
     * Settings/QS call {@code PowerManager.setPowerSaveModeEnabled} →
     * {@code PowerManagerService.setLowPowerModeInternal}, which returns false when
     * {@code mIsPowered} without ever reaching BatterySaverStateMachine. Bypass that gate.
     */
    private void hookSetLowPowerModeInternal(ClassLoader cl) {
        Class<?> pms = XposedHelpers.findClassIfExists(
                "com.android.server.power.PowerManagerService", cl);
        if (pms == null) {
            log("PowerManagerService not found");
            return;
        }
        try {
            XposedBridge.hookAllMethods(pms, "setLowPowerModeInternal", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    reloadConfig(false);
                    if (!lockOnPluggedIn && !lockOnPower) {
                        return;
                    }
                    boolean enable = param.args.length > 0 && Boolean.TRUE.equals(param.args[0]);
                    boolean powered;
                    try {
                        powered = XposedHelpers.getBooleanField(param.thisObject, "mIsPowered");
                    } catch (Throwable t) {
                        return;
                    }
                    if (!powered) {
                        return;
                    }
                    Object bssm = XposedHelpers.getObjectField(
                            param.thisObject, "mBatterySaverStateMachine");
                    if (bssm == null) {
                        return;
                    }
                    log("setLowPowerModeInternal while powered → manual " + enable);
                    XposedHelpers.callMethod(bssm, "setBatterySaverEnabledManually", enable);
                    param.setResult(true);
                }
            });
            log("hooked PowerManagerService.setLowPowerModeInternal");
        } catch (Throwable t) {
            log("setLowPowerModeInternal hook failed: " + t);
        }
    }

    /** Clear AOD-disable bit (service type 14) when the user option is on. */
    private void hookBatterySaverPolicyAod(ClassLoader cl) {
        Class<?> policy = XposedHelpers.findClassIfExists(
                "com.android.server.power.batterysaver.BatterySaverPolicy", cl);
        if (policy == null) {
            log("BatterySaverPolicy not found");
            return;
        }
        try {
            XposedBridge.hookAllMethods(policy, "getBatterySaverPolicy", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    reloadConfig(false);
                    if (!allowAodDuringBatterySaver) {
                        return;
                    }
                    if (param.args.length == 0 || !(param.args[0] instanceof Integer)) {
                        return;
                    }
                    if ((Integer) param.args[0] != SERVICE_TYPE_AOD) {
                        return;
                    }
                    Object state = param.getResult();
                    if (state == null) {
                        return;
                    }
                    try {
                        boolean restricted = XposedHelpers.getBooleanField(state, "batterySaverEnabled");
                        if (!restricted) {
                            return;
                        }
                        boolean global = false;
                        try {
                            global = XposedHelpers.getBooleanField(state, "globalBatterySaverEnabled");
                        } catch (Throwable ignored) {
                        }
                        Object builder = XposedHelpers.newInstance(
                                XposedHelpers.findClass("android.os.PowerSaveState$Builder", cl));
                        XposedHelpers.callMethod(builder, "setGlobalBatterySaverEnabled", global);
                        XposedHelpers.callMethod(builder, "setBatterySaverEnabled", false);
                        param.setResult(XposedHelpers.callMethod(builder, "build"));
                        log("AOD policy: cleared disable_aod for service type 14");
                    } catch (Throwable t) {
                        log("AOD policy rewrite failed: " + t);
                    }
                }
            });
            log("hooked BatterySaverPolicy.getBatterySaverPolicy (AOD)");
        } catch (Throwable t) {
            log("BatterySaverPolicy AOD hook failed: " + t);
        }
    }

    private void hookEnableBatterySaver() {
        XposedBridge.hookAllMethods(batterySaverStateMachineClass, "enableBatterySaverLocked",
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        reloadConfig(false);
                        boolean enable = param.args.length > 0 && Boolean.TRUE.equals(param.args[0]);

                        if (!enable) {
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

    /** Keep Settings “Use Battery Saver” switch enabled while plugged in. */
    private void hookSettingsToggle(ClassLoader cl) {
        Class<?> buttonCtrl = XposedHelpers.findClassIfExists(
                "com.android.settings.fuelgauge.batterysaver.BatterySaverButtonPreferenceController",
                cl);
        if (buttonCtrl != null) {
            try {
                XposedBridge.hookAllMethods(buttonCtrl, "onBatteryChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object pref = XposedHelpers.getObjectField(param.thisObject, "mPreference");
                        if (pref != null) {
                            XposedHelpers.callMethod(pref, "setEnabled", true);
                        }
                    }
                });
                log("hooked BatterySaverButtonPreferenceController.onBatteryChanged");
            } catch (Throwable t) {
                log("onBatteryChanged hook failed: " + t);
            }
        } else {
            log("BatterySaverButtonPreferenceController not found");
        }

        Class<?> spaPref = XposedHelpers.findClassIfExists(
                "com.android.settings.fuelgauge.batterysaver.BatterySaverPreference", cl);
        if (spaPref != null) {
            try {
                XposedBridge.hookAllMethods(spaPref, "isEnabled", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(true);
                    }
                });
                log("hooked BatterySaverPreference.isEnabled");
            } catch (Throwable t) {
                log("BatterySaverPreference.isEnabled hook failed: " + t);
            }
        } else {
            log("BatterySaverPreference not found");
        }
    }

    /** Inject “Keep Always-on display on” into Battery Saver settings. */
    private void hookSettingsAodPreference(ClassLoader cl) {
        Class<?> fragment = XposedHelpers.findClassIfExists(
                "com.android.settings.fuelgauge.batterysaver.BatterySaverSettings", cl);
        if (fragment == null) {
            log("BatterySaverSettings not found");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(fragment, "onCreatePreferences",
                    android.os.Bundle.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            injectAodSwitchPreference(param.thisObject, cl);
                        }
                    });
            log("hooked BatterySaverSettings.onCreatePreferences");
        } catch (Throwable t) {
            // Some builds only override via DashboardFragment path
            log("onCreatePreferences hook failed, trying onStart: " + t.getMessage());
        }
        try {
            XposedBridge.hookAllMethods(fragment, "onStart", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    injectAodSwitchPreference(param.thisObject, cl);
                }
            });
            log("hooked BatterySaverSettings.onStart");
        } catch (Throwable t) {
            log("BatterySaverSettings.onStart hook failed: " + t);
        }
    }

    private void injectAodSwitchPreference(Object fragment, ClassLoader cl) {
        try {
            Object screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen");
            if (screen == null) {
                return;
            }
            Object existing = XposedHelpers.callMethod(screen, "findPreference", SECURE_ALLOW_AOD_DURING_BS);
            if (existing != null) {
                syncAodPreferenceChecked(existing, fragment);
                return;
            }

            Context context = (Context) XposedHelpers.callMethod(fragment, "getContext");
            if (context == null) {
                return;
            }

            Class<?> switchClass = XposedHelpers.findClassIfExists(
                    "androidx.preference.SwitchPreferenceCompat", cl);
            if (switchClass == null) {
                switchClass = XposedHelpers.findClassIfExists("androidx.preference.SwitchPreference", cl);
            }
            if (switchClass == null) {
                switchClass = XposedHelpers.findClassIfExists(
                        "android.preference.SwitchPreference", cl);
            }
            if (switchClass == null) {
                log("No SwitchPreference class for AOD inject");
                return;
            }

            Object pref = XposedHelpers.newInstance(switchClass, context);
            XposedHelpers.callMethod(pref, "setKey", SECURE_ALLOW_AOD_DURING_BS);
            XposedHelpers.callMethod(pref, "setTitle", "Keep Always-on display on");
            XposedHelpers.callMethod(pref, "setSummary",
                    "Allow AOD while Battery Saver is active");
            XposedHelpers.callMethod(pref, "setOrder", 50);
            syncAodPreferenceChecked(pref, fragment);

            Class<?> listenerClass = XposedHelpers.findClass(
                    "androidx.preference.Preference$OnPreferenceChangeListener", cl);
            Object listener = java.lang.reflect.Proxy.newProxyInstance(
                    cl,
                    new Class<?>[]{listenerClass},
                    (proxy, method, args) -> {
                        if ("onPreferenceChange".equals(method.getName()) && args != null && args.length >= 2) {
                            boolean enabled = Boolean.TRUE.equals(args[1])
                                    || "true".equals(String.valueOf(args[1]));
                            writeAodSecureSetting(context, enabled);
                            allowAodDuringBatterySaver = enabled;
                            lastConfigLoadMs = 0L;
                            return true;
                        }
                        return method.getName().equals("toString") ? "AbsAodListener" : null;
                    });
            XposedHelpers.callMethod(pref, "setOnPreferenceChangeListener", listener);
            XposedHelpers.callMethod(screen, "addPreference", pref);
            log("injected AOD preference into BatterySaverSettings");
        } catch (Throwable t) {
            log("inject AOD preference failed: " + t);
        }
    }

    private void syncAodPreferenceChecked(Object pref, Object fragment) {
        try {
            Context context = (Context) XposedHelpers.callMethod(fragment, "getContext");
            boolean on = Settings.Secure.getInt(
                    context.getContentResolver(), SECURE_ALLOW_AOD_DURING_BS, 0) == 1;
            XposedHelpers.callMethod(pref, "setChecked", on);
        } catch (Throwable t) {
            log("sync AOD pref failed: " + t);
        }
    }

    private static void writeAodSecureSetting(Context context, boolean enabled) {
        try {
            Settings.Secure.putInt(
                    context.getContentResolver(),
                    SECURE_ALLOW_AOD_DURING_BS,
                    enabled ? 1 : 0);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": write Secure AOD failed: " + t);
        }
    }

    /** Keep QS Battery Saver tile available while plugged in (legacy + Compose). */
    private void hookSystemUiToggle(ClassLoader cl) {
        Class<?> tileGoogle = XposedHelpers.findClassIfExists(
                "com.google.android.systemui.qs.tiles.BatterySaverTileGoogle", cl);
        Class<?> tileBase = XposedHelpers.findClassIfExists(
                "com.android.systemui.qs.tiles.BatterySaverTile", cl);

        XC_MethodHook clearPluggedInBefore = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    XposedHelpers.setBooleanField(param.thisObject, "mPluggedIn", false);
                } catch (Throwable ignored) {
                }
            }
        };

        XC_MethodHook forceStateAfter = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Object booleanState = param.args.length > 0 ? param.args[0] : null;
                    if (booleanState == null) {
                        return;
                    }
                    int s = XposedHelpers.getIntField(booleanState, "state");
                    if (s != 0) {
                        return;
                    }
                    boolean powerSave = XposedHelpers.getBooleanField(param.thisObject, "mPowerSave");
                    XposedHelpers.setIntField(booleanState, "state", powerSave ? 2 : 1);
                    XposedHelpers.setBooleanField(booleanState, "value", powerSave);
                    log("Legacy QS: forced state away from UNAVAILABLE (powerSave=" + powerSave + ")");
                } catch (Throwable t) {
                    log("Legacy QS forceState failed: " + t);
                }
            }
        };

        if (tileGoogle != null) {
            try {
                XposedBridge.hookAllMethods(tileGoogle, "handleUpdateState", clearPluggedInBefore);
                XposedBridge.hookAllMethods(tileGoogle, "handleUpdateState", forceStateAfter);
                log("hooked BatterySaverTileGoogle.handleUpdateState");
            } catch (Throwable t) {
                log("BatterySaverTileGoogle.handleUpdateState failed: " + t);
            }
        } else {
            log("BatterySaverTileGoogle not found");
        }

        if (tileBase != null) {
            try {
                XposedBridge.hookAllMethods(tileBase, "handleUpdateState", clearPluggedInBefore);
                XposedBridge.hookAllMethods(tileBase, "handleUpdateState", forceStateAfter);
                log("hooked BatterySaverTile.handleUpdateState");
            } catch (Throwable t) {
                log("BatterySaverTile.handleUpdateState: " + t.getMessage());
            }
            try {
                XposedBridge.hookAllMethods(tileBase, "onBatteryLevelChanged", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            XposedHelpers.setBooleanField(param.thisObject, "mPluggedIn", false);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("hooked BatterySaverTile.onBatteryLevelChanged");
            } catch (Throwable t) {
                log("onBatteryLevelChanged hook failed: " + t);
            }
            try {
                XposedBridge.hookAllMethods(tileBase, "handleClick", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object state = XposedHelpers.getObjectField(param.thisObject, "mState");
                            if (state != null) {
                                int s = XposedHelpers.getIntField(state, "state");
                                if (s == 0) {
                                    XposedHelpers.setIntField(state, "state", 1);
                                }
                            }
                            XposedHelpers.setBooleanField(param.thisObject, "mPluggedIn", false);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("hooked BatterySaverTile.handleClick");
            } catch (Throwable t) {
                log("handleClick hook failed: " + t);
            }
        }

        hookModelIsPluggedInFalse(cl,
                "com.android.systemui.qs.tiles.impl.battery.domain.model.BatterySaverTileModel");
        hookModelIsPluggedInFalse(cl,
                "com.android.systemui.qs.tiles.impl.battery.domain.model.BatterySaverTileModel$Standard");
        hookModelIsPluggedInFalse(cl,
                "com.android.systemui.qs.tiles.impl.battery.domain.model.BatterySaverTileModel$Extreme");

        // Field writes bypass isPluggedIn() hooks — clear on model construction.
        hookClearModelPluggedField(cl,
                "com.android.systemui.qs.tiles.impl.battery.domain.interactor.BatterySaverTileDataInteractor$tileData$1");
        hookClearModelPluggedField(cl,
                "com.google.android.systemui.qs.tiles.impl.battery.domain.interactor.BatterySaverTileDataInteractorGoogle$tileData$1");

        hookComposeQsMapper(cl);
        hookComposeQsUserAction(cl);
    }

    private void hookClearModelPluggedField(ClassLoader cl, String className) {
        Class<?> clazz = XposedHelpers.findClassIfExists(className, cl);
        if (clazz == null) {
            log(className + " not found");
            return;
        }
        try {
            XposedBridge.hookAllMethods(clazz, "invokeSuspend", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object model = param.getResult();
                    if (model == null) {
                        return;
                    }
                    try {
                        XposedHelpers.setBooleanField(model, "isPluggedIn", false);
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("hooked " + className + " → clear isPluggedIn field");
        } catch (Throwable t) {
            log(className + " clear-plugged hook failed: " + t);
        }
    }

    private void hookComposeQsMapper(ClassLoader cl) {
        Class<?> lambda = XposedHelpers.findClassIfExists(
                "com.android.systemui.qs.tiles.impl.battery.ui.mapper.BatterySaverTileMapper$$ExternalSyntheticLambda0",
                cl);
        if (lambda == null) {
            log("BatterySaverTileMapper lambda not found");
            return;
        }
        try {
            XposedBridge.hookAllMethods(lambda, "invoke", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // Kotlin often reads the isPluggedIn field; clear before map.
                    try {
                        Object model = XposedHelpers.getObjectField(param.thisObject, "f$1");
                        if (model != null) {
                            XposedHelpers.setBooleanField(model, "isPluggedIn", false);
                        }
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                        return;
                    }
                    Object builder = param.args[0];
                    Object model;
                    try {
                        model = XposedHelpers.getObjectField(param.thisObject, "f$1");
                    } catch (Throwable t) {
                        return;
                    }
                    if (model == null) {
                        return;
                    }
                    try {
                        Class<?> activationClass = XposedHelpers.findClass(
                                "com.android.systemui.qs.tiles.base.shared.model.QSTileState$ActivationState",
                                cl);
                        Object unavailable = XposedHelpers.getStaticObjectField(activationClass, "UNAVAILABLE");
                        Object current = XposedHelpers.getObjectField(builder, "activationState");
                        Object actions = XposedHelpers.getObjectField(builder, "supportedActions");
                        boolean needsUnlock = current != null && current.equals(unavailable);
                        if (!needsUnlock && actions instanceof Set) {
                            @SuppressWarnings("unchecked")
                            Set<Object> set = (Set<Object>) actions;
                            Class<?> userAction = XposedHelpers.findClass(
                                    "com.android.systemui.qs.tiles.base.shared.model.QSTileState$UserAction",
                                    cl);
                            Object click = XposedHelpers.getStaticObjectField(userAction, "CLICK");
                            needsUnlock = !set.contains(click);
                        }
                        if (needsUnlock) {
                            unlockMapperBuilder(builder, model, cl);
                        }
                    } catch (Throwable t) {
                        log("mapper afterHook failed: " + t);
                    }
                }
            });
            log("hooked BatterySaverTileMapper$$ExternalSyntheticLambda0.invoke");
        } catch (Throwable t) {
            log("Compose mapper hook failed: " + t);
        }
    }

    private void unlockMapperBuilder(Object builder, Object model, ClassLoader cl) {
        try {
            boolean saving = (Boolean) XposedHelpers.callMethod(model, "isPowerSaving");
            Class<?> activationClass = XposedHelpers.findClass(
                    "com.android.systemui.qs.tiles.base.shared.model.QSTileState$ActivationState", cl);
            Object active = XposedHelpers.getStaticObjectField(activationClass, "ACTIVE");
            Object inactive = XposedHelpers.getStaticObjectField(activationClass, "INACTIVE");
            XposedHelpers.setObjectField(builder, "activationState", saving ? active : inactive);

            Class<?> userAction = XposedHelpers.findClass(
                    "com.android.systemui.qs.tiles.base.shared.model.QSTileState$UserAction", cl);
            Object click = XposedHelpers.getStaticObjectField(userAction, "CLICK");
            Object longClick = XposedHelpers.getStaticObjectField(userAction, "LONG_CLICK");
            Set<Object> actions = new HashSet<>(Arrays.asList(click, longClick));
            XposedHelpers.setObjectField(builder, "supportedActions", actions);
            log("Compose QS mapper: unlocked tile (saving=" + saving + ")");
        } catch (Throwable t) {
            log("unlockMapperBuilder failed: " + t);
        }
    }

    private void hookComposeQsUserAction(ClassLoader cl) {
        Class<?> interactor = XposedHelpers.findClassIfExists(
                "com.android.systemui.qs.tiles.impl.battery.domain.interactor.BatterySaverTileUserActionInteractor",
                cl);
        if (interactor == null) {
            log("BatterySaverTileUserActionInteractor not found");
            return;
        }
        try {
            XposedBridge.hookAllMethods(interactor, "handleInput", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args == null || param.args.length == 0 || param.args[0] == null) {
                        return;
                    }
                    Object input = param.args[0];
                    Object action;
                    Object data;
                    try {
                        action = XposedHelpers.getObjectField(input, "action");
                        data = XposedHelpers.getObjectField(input, "data");
                    } catch (Throwable t) {
                        return;
                    }
                    if (action == null || data == null) {
                        return;
                    }
                    if (!action.getClass().getName().endsWith("$Click")
                            && !action.getClass().getSimpleName().equals("Click")) {
                        return;
                    }
                    boolean plugged = false;
                    try {
                        plugged = XposedHelpers.getBooleanField(data, "isPluggedIn");
                    } catch (Throwable ignored) {
                        try {
                            plugged = (Boolean) XposedHelpers.callMethod(data, "isPluggedIn");
                        } catch (Throwable t) {
                            return;
                        }
                    }
                    // Always run toggle while charging; field may already be cleared by mapper hooks.
                    if (!plugged && !reallyPowered) {
                        try {
                            Object bc = XposedHelpers.getObjectField(param.thisObject, "batteryController");
                            plugged = XposedHelpers.getBooleanField(bc, "mPluggedIn");
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!plugged && !reallyPowered) {
                        return; // stock path OK
                    }
                    try {
                        Object batteryController = XposedHelpers.getObjectField(
                                param.thisObject, "batteryController");
                        boolean saving = (Boolean) XposedHelpers.callMethod(data, "isPowerSaving");
                        boolean enable = !saving;
                        Object expandable = XposedHelpers.getObjectField(action, "expandable");
                        if (!saving && batteryController != null) {
                            Object refField = XposedHelpers.getObjectField(
                                    batteryController, "mPowerSaverStartExpandable");
                            XposedHelpers.callMethod(refField, "set",
                                    new java.lang.ref.WeakReference<>(expandable));
                        }
                        Context ctx = (Context) XposedHelpers.getObjectField(
                                batteryController, "mContext");
                        Class<?> utils = XposedHelpers.findClass(
                                "com.android.settingslib.fuelgauge.BatterySaverUtils", cl);
                        XposedHelpers.callStaticMethod(utils, "setPowerSaveMode", ctx, enable, true, 4);
                        Class<?> unit = XposedHelpers.findClass("kotlin.Unit", cl);
                        param.setResult(XposedHelpers.getStaticObjectField(unit, "INSTANCE"));
                        log("Compose QS click while plugged → setPowerSaveMode " + enable);
                    } catch (Throwable t) {
                        log("Compose QS handleInput bypass failed: " + t);
                    }
                }
            });
            log("hooked BatterySaverTileUserActionInteractor.handleInput");
        } catch (Throwable t) {
            log("Compose user-action hook failed: " + t);
        }
    }

    private void hookModelIsPluggedInFalse(ClassLoader cl, String className) {
        Class<?> clazz = XposedHelpers.findClassIfExists(className, cl);
        if (clazz == null) {
            log(className + " not found");
            return;
        }
        if (clazz.isInterface() || java.lang.reflect.Modifier.isAbstract(clazz.getModifiers())
                && !clazz.getName().contains("$")) {
            // Interface / abstract: implementations hooked separately
            if (clazz.isInterface()) {
                log(className + " is interface — skip");
                return;
            }
        }
        try {
            for (Method m : clazz.getDeclaredMethods()) {
                if (!"isPluggedIn".equals(m.getName()) || m.getParameterTypes().length != 0) {
                    continue;
                }
                if (java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        param.setResult(false);
                    }
                });
                log("hooked " + className + ".isPluggedIn → false");
            }
        } catch (Throwable t) {
            log(className + ".isPluggedIn hook failed: " + t);
        }
    }

    /** Belt-and-suspenders: force mAodPowerSave false when option is on; track plug+BS for tint. */
    private void hookSystemUiAodPowerSave(ClassLoader cl) {
        Class<?> ctrl = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.policy.BatteryControllerImpl", cl);
        if (ctrl == null) {
            log("BatteryControllerImpl not found");
            return;
        }
        XC_MethodHook syncTintFromController = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                reloadConfig(false);
                try {
                    boolean plugged = XposedHelpers.getBooleanField(param.thisObject, "mPluggedIn");
                    boolean powerSave = XposedHelpers.getBooleanField(param.thisObject, "mPowerSave");
                    reallyPowered = plugged;
                    setChargingAndPowerSave(plugged && powerSave);
                } catch (Throwable ignored) {
                }
                if (allowAodDuringBatterySaver) {
                    try {
                        XposedHelpers.setBooleanField(param.thisObject, "mAodPowerSave", false);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(ctrl, "updatePowerSave", syncTintFromController);
            XposedBridge.hookAllMethods(ctrl, "onReceive", syncTintFromController);
            log("hooked BatteryControllerImpl updatePowerSave/onReceive (AOD + tint track)");
        } catch (Throwable t) {
            log("BatteryControllerImpl hook failed: " + t);
        }
    }

    private void setChargingAndPowerSave(boolean enabled) {
        if (chargingAndPowerSave == enabled) {
            return;
        }
        chargingAndPowerSave = enabled;
        applyPowerSaveFillOverride(enabled);
        log("tint charging∧BS=" + enabled);
    }

    /** Tint status-bar battery `#9ACD32` when charging ∧ Battery Saver. */
    private void hookSystemUiBatteryTint(ClassLoader cl) {
        resolveComposeTintColor(cl);

        Class<?> attribution = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.pipeline.battery.domain.interactor.BatteryInteractor$batteryAttributionType$1",
                cl);
        if (attribution != null) {
            try {
                XposedBridge.hookAllMethods(attribution, "invokeSuspend", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            // combine(isCharging, isPowerSave, …)
                            boolean charging = XposedHelpers.getBooleanField(param.thisObject, "Z$0");
                            boolean powerSave = XposedHelpers.getBooleanField(param.thisObject, "Z$1");
                            setChargingAndPowerSave(charging && powerSave);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("hooked BatteryInteractor$batteryAttributionType$1.invokeSuspend");
            } catch (Throwable t) {
                log("attribution tint track failed: " + t);
            }
        } else {
            log("BatteryInteractor$batteryAttributionType$1 not found");
        }

        darkPowerSaveClass = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryColors$DarkTheme$PowerSave",
                cl);
        lightPowerSaveClass = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.pipeline.battery.shared.ui.BatteryColors$LightTheme$PowerSave",
                cl);
        captureOriginalPowerSaveFills();
        hookPowerSaveFill(cl, darkPowerSaveClass);
        hookPowerSaveFill(cl, lightPowerSaveClass);

        // Also retint when color profile selects PowerSave while we are charging+BS.
        Class<?> colorProfileLambda = XposedHelpers.findClassIfExists(
                "com.android.systemui.statusbar.pipeline.battery.ui.viewmodel.BatteryViewModel$_colorProfile$1",
                cl);
        if (colorProfileLambda != null) {
            try {
                XposedBridge.hookAllMethods(colorProfileLambda, "invokeSuspend", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!chargingAndPowerSave) {
                            return;
                        }
                        applyPowerSaveFillOverride(true);
                    }
                });
                log("hooked BatteryViewModel$_colorProfile$1.invokeSuspend");
            } catch (Throwable t) {
                log("colorProfile tint hook failed: " + t);
            }
        }
    }

    private void captureOriginalPowerSaveFills() {
        if (powerSaveFillCaptured) {
            return;
        }
        try {
            if (darkPowerSaveClass != null) {
                originalDarkPowerSaveFill = XposedHelpers.getStaticLongField(darkPowerSaveClass, "fill");
            }
            if (lightPowerSaveClass != null) {
                originalLightPowerSaveFill = XposedHelpers.getStaticLongField(lightPowerSaveClass, "fill");
            }
            powerSaveFillCaptured = true;
            log("captured PowerSave fill dark=" + Long.toHexString(originalDarkPowerSaveFill)
                    + " light=" + Long.toHexString(originalLightPowerSaveFill));
        } catch (Throwable t) {
            log("capture PowerSave fill failed: " + t);
        }
    }

    private void applyPowerSaveFillOverride(boolean tint) {
        resolveComposeTintColor(null);
        if (!composeTintResolved || composeTintColor == 0L) {
            return;
        }
        captureOriginalPowerSaveFills();
        try {
            if (darkPowerSaveClass != null) {
                XposedHelpers.setStaticLongField(darkPowerSaveClass, "fill",
                        tint ? composeTintColor : originalDarkPowerSaveFill);
            }
            if (lightPowerSaveClass != null) {
                XposedHelpers.setStaticLongField(lightPowerSaveClass, "fill",
                        tint ? composeTintColor : originalLightPowerSaveFill);
            }
        } catch (Throwable t) {
            log("applyPowerSaveFillOverride failed: " + t);
        }
    }

    private void hookPowerSaveFill(ClassLoader cl, Class<?> clazz) {
        if (clazz == null) {
            return;
        }
        int hooked = 0;
        for (Method m : clazz.getDeclaredMethods()) {
            if (m.getReturnType() != long.class && m.getReturnType() != Long.TYPE) {
                continue;
            }
            String name = m.getName();
            if (!(name.contains("getFill") || name.contains("Fill"))) {
                continue;
            }
            try {
                XposedBridge.hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!chargingAndPowerSave) {
                            return;
                        }
                        resolveComposeTintColor(cl);
                        if (composeTintResolved && composeTintColor != 0L) {
                            param.setResult(composeTintColor);
                        }
                    }
                });
                hooked++;
            } catch (Throwable t) {
                log("hook " + clazz.getName() + "." + name + " failed: " + t);
            }
        }
        log("hooked " + hooked + " fill method(s) on " + clazz.getSimpleName());
    }

    private void resolveComposeTintColor(ClassLoader cl) {
        if (composeTintResolved) {
            return;
        }
        if (cl == null) {
            composeTintColor = ((long) TINT_CHARGING_BS_ARGB) << 32;
            composeTintResolved = true;
            return;
        }
        try {
            Class<?> colorKt = XposedHelpers.findClassIfExists(
                    "androidx.compose.ui.graphics.ColorKt", cl);
            if (colorKt != null) {
                // Prefer Color(int) — XposedHelpers boxes ints, so invoke reflectively
                for (Method m : colorKt.getDeclaredMethods()) {
                    if (!"Color".equals(m.getName())) {
                        continue;
                    }
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 1 && p[0] == int.class) {
                        m.setAccessible(true);
                        Object packed = m.invoke(null, TINT_CHARGING_BS_ARGB);
                        if (packed instanceof Long) {
                            composeTintColor = (Long) packed;
                            composeTintResolved = true;
                            return;
                        }
                    }
                }
                for (Method m : colorKt.getDeclaredMethods()) {
                    if (!"Color".equals(m.getName())) {
                        continue;
                    }
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 4
                            && p[0] == float.class
                            && p[1] == float.class
                            && p[2] == float.class
                            && p[3] == float.class) {
                        float r = ((TINT_CHARGING_BS_ARGB >> 16) & 0xFF) / 255f;
                        float g = ((TINT_CHARGING_BS_ARGB >> 8) & 0xFF) / 255f;
                        float b = (TINT_CHARGING_BS_ARGB & 0xFF) / 255f;
                        float a = ((TINT_CHARGING_BS_ARGB >> 24) & 0xFF) / 255f;
                        m.setAccessible(true);
                        Object packed = m.invoke(null, r, g, b, a);
                        if (packed instanceof Long) {
                            composeTintColor = (Long) packed;
                            composeTintResolved = true;
                            return;
                        }
                    }
                }
            }
            // Compose Color(int) == (argb.toULong() shl 32)
            composeTintColor = ((long) TINT_CHARGING_BS_ARGB) << 32;
            composeTintResolved = true;
            log("compose tint fallback packed=" + Long.toHexString(composeTintColor));
        } catch (Throwable t) {
            // Last resort packing
            composeTintColor = ((long) TINT_CHARGING_BS_ARGB) << 32;
            composeTintResolved = true;
            log("resolveComposeTintColor fallback after error: " + t);
        }
    }

    private void reloadConfig(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastConfigLoadMs < 2000L) {
            return;
        }
        lastConfigLoadMs = now;

        // Defaults
        lockOnPluggedIn = true;
        lockOnPower = true;
        allowAodDuringBatterySaver = false;

        File file = new File(CONFIG_PATH);
        if (file.isFile()) {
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
                lockOnPluggedIn = parseBool(map.get("lock_on_plugged_in"), true);
                lockOnPower = parseBool(map.get("lock_on_power"), true);
                allowAodDuringBatterySaver = parseBool(map.get("allow_aod_during_battery_saver"), false);
            } catch (Throwable t) {
                // SystemUI often cannot read /data/system; Settings.Secure is the fallback.
                String msg = String.valueOf(t);
                if (!msg.contains("EACCES") && !msg.contains("Permission denied")) {
                    log("config read failed: " + t);
                }
            }
        }

        // Settings.Secure wins when present (Settings UI / WebUI sync)
        try {
            Context ctx = null;
            Object app = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", null),
                    "currentApplication");
            if (app instanceof Context) {
                ctx = (Context) app;
            } else {
                Object thread = XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass("android.app.ActivityThread", null),
                        "currentActivityThread");
                if (thread != null) {
                    Object sys = XposedHelpers.callMethod(thread, "getSystemContext");
                    if (sys instanceof Context) {
                        ctx = (Context) sys;
                    }
                }
            }
            if (ctx != null) {
                int v = Settings.Secure.getInt(
                        ctx.getContentResolver(), SECURE_ALLOW_AOD_DURING_BS, -1);
                if (v >= 0) {
                    allowAodDuringBatterySaver = v == 1;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean parseBool(String value, boolean defaultValue) {
        if (value == null || value.isEmpty() || "-1".equals(value)) {
            return defaultValue;
        }
        return "true".equalsIgnoreCase(value) || "1".equals(value);
    }

    private static boolean containsPluggedInReason(Object[] args) {
        for (Object arg : args) {
            if (REASON_STRING_PLUGGED_IN.equals(arg)) {
                return true;
            }
            if (arg instanceof Integer && ((Integer) arg) == REASON_CODE_PLUGGED_IN) {
                return true;
            }
        }
        return false;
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
