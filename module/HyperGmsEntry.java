package com.kooritea.fcmfix.hypergms;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

@SuppressWarnings("unchecked")
public final class HyperGmsEntry extends XposedModule {

    private static final String TAG = "HyperGMS";

    // 热路径 deopt 开关（性能实验）：AMS.broadcastIntentWithFeature 与
    // GreezeManagerService.isAllowBroadcast 方法体大、调用点多，不会被 ART 内联，
    // deopt 的净效果是让每次广播都退化成解释执行。现置 false 观察 hook 是否仍触发；
    // 若面板 c2dmAllowlist / isAllowBroadcast 计数不再增长，改回 true。
    private static final boolean DEOPT_HOT_PATHS = false;
    private static final String GMS = "com.google.android.gms";
    private static final String GMS_PERSISTENT = "com.google.android.gms.persistent";
    private static final String C2DM_RECEIVE = "com.google.android.c2dm.intent.RECEIVE";
    private static final String FEATURE_CN_GMS = "cn.google.services";
    private static final String FEATURE_SERVICES_UPDATER = "com.google.android.feature.services_updater";
    private static final List<String> GMS_ACTIONS = Arrays.asList(
            "com.google.android.gcm.CONNECTED",
            "com.google.android.gms.gcm.HEARTBEAT_ALARM",
            "com.google.android.intent.action.GCM_RECONNECT",
            "com.google.android.gcm.DISCONNECTED");

    private Object powerExemptionManager;
    private int installedCount;
    private int installedPkCount;
    private int installedCurrent;
    private String statusKey = "hypergms_status_sys";
    private final Map<String, Integer> hits = new LinkedHashMap<>();
    private long lastHitTs;
    private long lastC2dmTs;
    private long lastWriteTs;
    private volatile Context sysContext;
    // system_server only. Never keep a periodic timer or a wakelock.
    private ScheduledThreadPoolExecutor statusWriter;
    private boolean flushPending;
    private boolean systemReady;

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage()) return;
        if (!"com.miui.powerkeeper".equals(param.getPackageName())) return;
        statusKey = "hypergms_status_pk";
        hookPowerkeeper(param.getClassLoader());
        installedCurrent = installedPkCount;
        writeStatus(true);
        log(Log.INFO, TAG, "HyperGMS injected into powerkeeper, hooks=" + installedPkCount);
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        statusKey = "hypergms_status_sys";
        ClassLoader cl = param.getClassLoader();
        hookGreeze(cl);
        hookAurogonImmobulus(cl);
        hookDomesticPolicy(cl);
        hookListAppsBlacklist(cl);
        hookAwareResource(cl);
        hookProcessPolicy(cl);
        hookAmsBroadcast(cl);
        hookSystemConfig(cl);
        synchronized (hits) {
            installedCurrent = installedCount;
        }
        writeStatus(true);
        synchronized (hits) {
            systemReady = true;
        }
        log(Log.INFO, TAG, "HyperGMS injected into system_server, hooks=" + installedCount);
    }

    private void hit(String key) {
        boolean schedule = false;
        synchronized (hits) {
            hits.put(key, hits.getOrDefault(key, 0) + 1);
            lastHitTs = System.currentTimeMillis();
            if ("c2dmAllowlist".equals(key)) lastC2dmTs = lastHitTs;
            if ("hypergms_status_sys".equals(statusKey)) {
                if (!systemReady || flushPending) return;
                flushPending = true;
                schedule = true;
            }
        }
        if (!schedule) {
            // Keep PowerKeeper's existing event-driven write cadence.
            if (System.currentTimeMillis() - lastWriteTs > 10000) writeStatus(false);
            return;
        }
        // Only the first hit per batch submits work, never under the counter lock.
        try {
            if (statusWriter == null) {
                ScheduledThreadPoolExecutor writer = new ScheduledThreadPoolExecutor(1, task -> {
                    Thread thread = new Thread(task, "FCMFix-status");
                    thread.setDaemon(true);
                    return thread;
                });
                writer.setKeepAliveTime(60, TimeUnit.SECONDS);
                writer.allowCoreThreadTimeOut(true);
                statusWriter = writer;
            }
            statusWriter.schedule(() -> writeStatus(false), 10, TimeUnit.SECONDS);
        } catch (RuntimeException e) {
            synchronized (hits) { flushPending = false; }
        }
    }

    private void writeStatus(boolean force) {
        final Map<String, Integer> snapshot;
        final long hitTime, c2dmTime;
        final int registered;
        synchronized (hits) {
            if ("hypergms_status_sys".equals(statusKey)) {
                if (!force) flushPending = false;
            } else {
                long now = System.currentTimeMillis();
                if (!force && now - lastWriteTs < 5000) return;
                lastWriteTs = now;
            }
            snapshot = new LinkedHashMap<>(hits);
            hitTime = lastHitTs;
            c2dmTime = lastC2dmTs;
            registered = installedCurrent;
        }
        try {
            Context ctx = getSysContext();
            if (ctx == null) return;
            StringBuilder sb = new StringBuilder(384).append("{\"installed\":").append(registered)
                    .append(",\"ts\":").append(hitTime)
                    .append(",\"c2dm\":").append(c2dmTime)
                    .append(",\"hits\":{");
            boolean first = true;
            for (Map.Entry<String, Integer> e : snapshot.entrySet()) {
                if (!first) sb.append(',');
                sb.append('"').append(e.getKey()).append("\":").append(e.getValue());
                first = false;
            }
            sb.append("}}");
            Settings.Global.putString(ctx.getContentResolver(), statusKey, sb.toString());
        } catch (Throwable ignored) {
            // Diagnostics must never prevent delivery.
        }
    }

    private Context getSysContext() {
        if (sysContext != null) return sysContext;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            if (thread != null) {
                Object ctx = at.getMethod("getSystemContext").invoke(thread);
                if (ctx instanceof Context) sysContext = (Context) ctx;
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "getSystemContext failed: " + t);
        }
        return sysContext;
    }

    private void logError(String section, Throwable t) {
        log(Log.ERROR, TAG, "Failed to hook " + section + ": " + t);
    }

    // ================= powerkeeper =================
    private void hookPowerkeeper(ClassLoader cl) {  // OS4: setGmsDnsBlockerState + updateFrameworkGmsNetStatus
        try {
            Class<?> netd = Class.forName("com.miui.powerkeeper.utils.NetdExecutor", false, cl);
            Method m;
            boolean dnsStyle;
            try {
                m = netd.getDeclaredMethod("setGmsDnsBlockerState", int.class, boolean.class);
                dnsStyle = true;
            } catch (NoSuchMethodException e) {
                m = netd.getDeclaredMethod("initGmsChain", String.class, int.class, String.class);
                dnsStyle = false;
            }
            final boolean dnsFlag = dnsStyle;
            deoptimize(m);
            hook(m).intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                if (dnsFlag) {
                    args[1] = Boolean.FALSE;
                } else {
                    args[2] = "ACCEPT";
                }
                hit("netdAccept");
                return chain.proceed(args);
            });
            installedPkCount++;
        } catch (Throwable t) {
            logError("NetdExecutor.setGmsDnsBlockerState", t);
        }
        try {
            Class<?> obs = Class.forName("com.miui.powerkeeper.utils.GmsObserver", false, cl);
            Method primary;
            boolean fwStyle;
            try {
                primary = obs.getDeclaredMethod("updateFrameworkGmsNetStatus", boolean.class);
                fwStyle = true;
            } catch (NoSuchMethodException e) {
                primary = obs.getDeclaredMethod("updateGmsAlarm", boolean.class);
                fwStyle = false;
            }
            final boolean fwFlag = fwStyle;
            deoptimize(primary);
            hook(primary).intercept(chain -> {
                Object[] args = chain.getArgs().toArray();
                args[0] = Boolean.FALSE;
                hit("gmsObserver");
                return chain.proceed(args);
            });
            installedPkCount++;
            if (!fwFlag) {
                String[] names = {"updateGmsNetWork", "updateGoogleReletivesWakelock"};
                for (String name : names) {
                    try {
                        Method m2 = obs.getDeclaredMethod(name, boolean.class);
                        deoptimize(m2);
                        hook(m2).intercept(chain -> {
                            Object[] args = chain.getArgs().toArray();
                            args[0] = Boolean.FALSE;
                            hit("gmsObserver");
                            return chain.proceed(args);
                        });
                        installedPkCount++;
                    } catch (Throwable t) {
                        logError("GmsObserver." + name, t);
                    }
                }
            }
        } catch (Throwable t) {
            logError("GmsObserver", t);
        }
        try {
            Class<?> helper = Class.forName("com.miui.powerkeeper.provider.GlobalFeatureConfigureHelper", false, cl);
            Method m = helper.getDeclaredMethod("getDozeWhiteListApps", Bundle.class);
            deoptimize(m);
            hook(m).intercept(chain -> {
                Object result = chain.proceed();
                if (result instanceof List) {
                    List<Object> list = (List<Object>) result;
                    if (!list.contains(GMS)) {
                        list.add(GMS);
                        hit("dozeWhiteList");
                    }
                }
                return result;
            });
            installedPkCount++;
        } catch (Throwable t) {
            logError("getDozeWhiteListApps", t);
        }
    }

    private void hookGreeze(ClassLoader cl) {
        try {
            Class<?> cls = Class.forName("com.miui.server.greeze.GreezeManagerService", false, cl);
            try {
                Method mAllow = cls.getDeclaredMethod(
                        "isAllowBroadcast", int.class, String.class, int.class, String.class, String.class);
                Method mGetPkg = cls.getDeclaredMethod("getPackageNameFromUid", int.class);
                mGetPkg.setAccessible(true);
                if (DEOPT_HOT_PATHS) {
                    boolean ok = deoptimize(mAllow);
                    log(Log.INFO, TAG, "deopt Greeze.isAllowBroadcast=" + ok);
                } else {
                    log(Log.INFO, TAG, "skip deopt Greeze.isAllowBroadcast (hot-path deopt disabled)");
                }
                hook(mAllow).intercept(chain -> {
                    Object action = chain.getArg(4);
                    if (C2DM_RECEIVE.equals(action)) {
                        if (!GMS.equals(chain.getArg(1))) return chain.proceed();
                        hit("isAllowBroadcast");
                        return Boolean.TRUE;
                    }
                    if (!(action instanceof String) || !GMS_ACTIONS.contains(action)) {
                        return chain.proceed();
                    }
                    // Only the four GMS lifecycle actions need UID resolution.
                    String callee = null;
                    try {
                        Object uid = chain.getArg(2);
                        if (uid instanceof Integer) {
                            Object res = getInvoker(mGetPkg).invoke(
                                    chain.getThisObject(), new Object[]{uid});
                            if (res instanceof String) callee = (String) res;
                        }
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "Failed to get callee package name: " + t);
                    }
                    Object arg3 = chain.getArg(3);
                    if (callee == null && arg3 instanceof String) callee = (String) arg3;
                    if (GMS.equals(callee) || GMS_PERSISTENT.equals(callee)) {
                        hit("isAllowBroadcast");
                        return Boolean.TRUE;
                    }
                    return chain.proceed();
                });
                installedCount++;
            } catch (Throwable t) {
                logError("GreezeManagerService#isAllowBroadcast", t);
            }
            try {
                Method m = cls.getDeclaredMethod("deferBroadcastForMiui", String.class);
                deoptimize(m);
                hook(m).intercept(chain -> {
                    Object a = chain.getArg(0);
                    if (a instanceof String && GMS_ACTIONS.contains(a)) {
                        hit("deferGreeze");
                        return Boolean.FALSE;
                    }
                    return chain.proceed();
                });
                installedCount++;
            } catch (Throwable t) {
                logError("GreezeManagerService#deferBroadcastForMiui", t);
            }
            try {
                Method m;
                try {
                    m = cls.getDeclaredMethod("triggerGMSLimitAction", boolean.class);
                } catch (NoSuchMethodException e) {
                    m = cls.getDeclaredMethod("triggerGMSLimitAction");
                }
                Field fLimitTmp = null;
                try {
                    fLimitTmp = cls.getDeclaredField("mGmsLimitEnabled");
                    fLimitTmp.setAccessible(true);
                } catch (Throwable ignored) {
                }
                final Field fLimit = fLimitTmp;
                deoptimize(m);
                hook(m).intercept(chain -> {
                    hit("triggerLimit");
                    if (fLimit != null) {
                        try {
                            fLimit.setBoolean(chain.getThisObject(), false);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!chain.getArgs().isEmpty()) {
                        Object[] args = chain.getArgs().toArray();
                        args[0] = Boolean.FALSE;
                        return chain.proceed(args);
                    }
                    return null;
                });
                installedCount++;
            } catch (java.lang.NoSuchMethodException nsme) {
                log(Log.INFO, TAG, "triggerGMSLimitAction not present on this ROM");
            } catch (Throwable t) {
                logError("GreezeManagerService#triggerGMSLimitAction", t);
            }
            try {
                Method m = cls.getDeclaredMethod("updateGmsNetStatus", boolean.class);
                deoptimize(m);
                hook(m).intercept(chain -> {
                    hit("gmsNetStatus");
                    Object[] args = chain.getArgs().toArray();
                    args[0] = Boolean.FALSE;
                    return chain.proceed(args);
                });
                installedCount++;
            } catch (java.lang.NoSuchMethodException nsme) {
                log(Log.INFO, TAG, "updateGmsNetStatus not present on this ROM");
            } catch (Throwable t) {
                logError("GreezeManagerService#updateGmsNetStatus", t);
            }
        } catch (Throwable t) {
            logError("GreezeManagerService", t);
        }
    }

    private void hookAurogonImmobulus(ClassLoader cl) {
        try {
            Class<?> aim = Class.forName("com.miui.server.greeze.AurogonImmobulusMode", false, cl);
            try {
                Method m = aim.getDeclaredMethod("removeAurogonAllowList", String.class);
                deoptimize(m);
                hook(m).intercept(chain -> {
                    Object a = chain.getArg(0);
                    if (GMS.equals(a)) {
                        hit("aurRemoveBlock");
                        return null;
                    }
                    return chain.proceed();
                });
                installedCount++;
            } catch (Throwable t) {
                logError("AurogonImmobulusMode#removeAurogonAllowList", t);
            }
        } catch (Throwable t) {
            logError("AurogonImmobulusMode", t);
        }
    }

    private void hookDomesticPolicy(ClassLoader cl) {
        try {
            Method m = Class.forName("com.miui.server.greeze.DomesticPolicyManager", false, cl)
                    .getDeclaredMethod("deferBroadcast", String.class);
            deoptimize(m);
            hook(m).intercept(chain -> {
                hit("deferDomestic");
                return Boolean.FALSE;
            });
            installedCount++;
        } catch (Throwable t) {
            logError("DomesticPolicyManager.deferBroadcast", t);
        }
    }

    private void hookListAppsBlacklist(ClassLoader cl) {
        String blackField = "SYSTEM_BLACK_LIST";
        try {
            Class.forName("com.miui.server.greeze.power.ListAppsManager", false, cl)
                    .getDeclaredField("SYSTEM_BLACK_LIST");
        } catch (Throwable ignored) {
            blackField = "mSystemBlackList";
        }
        hookBlacklistField(cl, "com.miui.server.greeze.power.ListAppsManager",
                blackField, "ListAppsManager." + blackField);
        try {
            Class<?> lam = Class.forName("com.miui.server.greeze.power.ListAppsManager", false, cl);
            Method m = lam.getDeclaredMethod("isInWhiteList", String.class);
            String whiteField = "USE_DATA_WHITE_LIST";
            try {
                lam.getDeclaredField("USE_DATA_WHITE_LIST");
            } catch (Throwable ignored) {
                whiteField = "mUseDataWhiteList";
            }
            Field fUseData = lam.getDeclaredField(whiteField);
            fUseData.setAccessible(true);
            final boolean staticWhite = java.lang.reflect.Modifier.isStatic(fUseData.getModifiers());
            deoptimize(m);
            hook(m).intercept(chain -> {
                try {
                    Object set = fUseData.get(staticWhite ? null : chain.getThisObject());
                    if (set instanceof java.util.Set) {
                        ((java.util.Set<Object>) set).add(GMS);
                        hit("useDataWhiteList");
                    }
                } catch (Throwable ignored) {
                }
                return chain.proceed();
            });
            installedCount++;
        } catch (Throwable t) {
            logError("ListAppsManager#isInWhiteList", t);
        }
    }

    private void hookAwareResource(ClassLoader cl) {
        hookBlacklistField(cl, "com.miui.server.greeze.power.AwareResourceControl",
                "mNoNetworkBlackUids", "AwareResourceControl.mNoNetworkBlackUids");
    }

    private void hookBlacklistField(ClassLoader cl, String clsName, String fieldName, String section) {
        try {
            Class<?> cls = Class.forName(clsName, false, cl);
            Field f = cls.getDeclaredField(fieldName);
            f.setAccessible(true);
            boolean hooked = false;
            for (Constructor<?> ctor : cls.getDeclaredConstructors()) {
                deoptimize(ctor);
                hook(ctor).intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        Object value = f.get(java.lang.reflect.Modifier.isStatic(f.getModifiers()) ? null : chain.getThisObject());
                        if (value instanceof List) {
                            if (((List<Object>) value).remove(GMS)) hit("blacklistRemove");
                        }
                    } catch (Throwable t) {
                        logError(section, t);
                    }
                    return result;
                });
                hooked = true;
            }
            if (hooked) installedCount++;
        } catch (Throwable t) {
            logError(section, t);
        }
    }

    private void hookProcessPolicy(ClassLoader cl) {
        try {
            Method m = Class.forName("com.android.server.am.ProcessPolicy", false, cl)
                    .getDeclaredMethod("getWhiteList", int.class);
            deoptimize(m);
            hook(m).intercept(chain -> {
                Object result = chain.proceed();
                Object flagObj = chain.getArg(0);
                if (flagObj instanceof Integer && (((Integer) flagObj) & 1) != 0 && result instanceof List) {
                    List<Object> list = (List<Object>) result;
                    boolean changed = false;
                    if (!list.contains(GMS)) {
                        list.add(GMS);
                        changed = true;
                    }
                    if (!list.contains(GMS_PERSISTENT)) {
                        list.add(GMS_PERSISTENT);
                        changed = true;
                    }
                    if (changed) hit("whiteListInject");
                }
                return result;
            });
            installedCount++;
        } catch (Throwable t) {
            logError("ProcessPolicy.getWhiteList", t);
        }
    }

    private void hookAmsBroadcast(ClassLoader cl) {
        try {
            Class<?> ams = Class.forName("com.android.server.am.ActivityManagerService", false, cl);
            String wantName = Build.VERSION.SDK_INT >= 31
                    ? "broadcastIntentWithFeature" : "broadcastIntent";
            Method m = findMethodWithIntentParam(ams, wantName);
            if (m == null) return;
            int intentIdx = indexOfIntentParam(m);
            if (intentIdx < 0) return;
            Class<?> iapp = Class.forName("android.app.IApplicationThread", false, cl);
            Method mGetRecord = Build.VERSION.SDK_INT >= 31
                    ? ams.getDeclaredMethod("getRecordForAppLOSP", iapp)
                    : ams.getDeclaredMethod("getRecordForAppLocked", iapp);
            Class<?> pr = Class.forName("com.android.server.am.ProcessRecord", false, cl);
            Field fInfo = pr.getDeclaredField("info");
            fInfo.setAccessible(true);
            Field fCtx = ams.getDeclaredField("mContext");
            fCtx.setAccessible(true);
            if (DEOPT_HOT_PATHS) {
                boolean ok = deoptimize(m);
                log(Log.INFO, TAG, "deopt AMS." + wantName + "=" + ok);
            } else {
                log(Log.INFO, TAG, "skip deopt AMS." + wantName + " (hot-path deopt disabled)");
            }
            hook(m).intercept(chain -> {
                Object intentObj = chain.getArg(intentIdx);
                if (intentObj instanceof Intent
                        && C2DM_RECEIVE.equals(((Intent) intentObj).getAction())) {
                    Intent intent = (Intent) intentObj;
                    try {
                        Object caller = getInvoker(mGetRecord).invoke(chain.getThisObject(),
                                new Object[]{chain.getArg(0)});
                        Object appInfo = caller == null ? null : fInfo.get(caller);
                        if (appInfo instanceof ApplicationInfo
                                && GMS.equals(((ApplicationInfo) appInfo).packageName)) {
                            hit("c2dmAllowlist");
                            if (Build.VERSION.SDK_INT >= 31) {
                                String pkg = intent.getPackage();
                                if (pkg != null) {
                                    Object ctxObj = fCtx.get(chain.getThisObject());
                                    if (ctxObj instanceof Context) {
                                        if (sysContext == null) sysContext = (Context) ctxObj;
                                        if (powerExemptionManager == null) {
                                            Class<?> pem = Class.forName("android.os.PowerExemptionManager");
                                            powerExemptionManager = pem.getConstructor(Context.class)
                                                    .newInstance((Context) ctxObj);
                                        }
                                        powerExemptionManager.getClass().getMethod(
                                                "addToTemporaryAllowList",
                                                String.class, int.class, String.class, long.class)
                                                .invoke(powerExemptionManager, pkg, 0x66, "GOOGLE_C2DM", 2000L);
                                    }
                                }
                            }
                            if ((intent.getFlags() & 0x20) == 0) intent.addFlags(0x20);
                        }
                    } catch (Throwable t) {
                        log(Log.ERROR, TAG, "Failed in AMS broadcast handling: " + t);
                    }
                }
                return chain.proceed();
            });
            installedCount++;
        } catch (Throwable t) {
            logError("ActivityManagerService.broadcastIntent", t);
        }
    }

    private void hookSystemConfig(ClassLoader cl) {
        try {
            Class<?> sc = Class.forName("com.android.server.SystemConfig", false, cl);
            Method removeFeature = sc.getDeclaredMethod("removeFeature", String.class);
            removeFeature.setAccessible(true);
            boolean hooked = false;
            for (Constructor<?> ctor : sc.getDeclaredConstructors()) {
                ctor.setAccessible(true);
                deoptimize(ctor);
                hook(ctor).intercept(chain -> {
                    Object result = chain.proceed();
                    Object self = chain.getThisObject();
                    if (self != null) removeCnFlags(removeFeature, self);
                    return result;
                });
                hooked = true;
            }
            for (Method m : sc.getDeclaredMethods()) {
                if ("getAvailableFeatures".equals(m.getName())) {
                    m.setAccessible(true);
                    deoptimize(m);
                    hook(m).intercept(chain -> {
                        Object self = chain.getThisObject();
                        if (self != null) removeCnFlags(removeFeature, self);
                        return chain.proceed();
                    });
                    hooked = true;
                }
            }
            if (hooked) installedCount++;
        } catch (Throwable t) {
            logError("SystemConfig", t);
        }
    }

    private void removeCnFlags(Method removeFeature, Object sc) {
        try {
            removeFeature.invoke(sc, FEATURE_CN_GMS);
            removeFeature.invoke(sc, FEATURE_SERVICES_UPDATER);
            hit("unlockCngms");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "removeFeature failed: " + t);
        }
    }

    private static Method findMethodWithIntentParam(Class<?> cls, String name) {
        Method best = null;
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name)) {
                for (Class<?> p : m.getParameterTypes()) {
                    if (p == Intent.class) {
                        if (best == null || m.getParameterCount() > best.getParameterCount()) {
                            best = m;
                        }
                        break;
                    }
                }
            }
        }
        return best;
    }

    private static int indexOfIntentParam(Method m) {
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (ps[i] == Intent.class) return i;
        }
        return -1;
    }
}
