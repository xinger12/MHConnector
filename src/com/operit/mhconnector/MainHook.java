package com.operit.mhconnector;

import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 小米运动健康（国区）Health Connect 桥接模块。
 *
 * ============ 功能一：补 UI 入口 ============
 * AuthConfigListAdapter.convertAuthConfigListToUiModelList(List)
 * 国区非 Play 渠道不调用 addHealthConnectToUiModelIfNeeded()，页面缺 HC 条目。
 * 方案：返回后复用私有方法 addTitleIfNeed(3,list) + addHealthConnectToUiModelIfNeeded(3,list)。
 *
 * ============ 功能二：放行 HC 同步 ============
 * HealthConnectComponent.checkAndStartSync（@ComponentTask(processName=":device")）
 * 内部的协程硬编码：
 *   if (!isInland && isHcInstalled) { updateTriggersIfNeeded(); syncDailyRecords(); ... }
 *   else { log("main land do not use health connect!!") }
 * 国区 isInland=true 永远走 else，连触发器都不装。
 * 方案：hook RegionExtKt.isInland，仅当调用栈来自 healthconnect 包时返回 false。
 *      全包 38 个调用点，其余 37 处保持国区语义 → 手环连接不受影响。
 *
 * ============ 功能三：自动周期同步 ============
 * App 原生靠 HealthConnectDataSyncedReceiver 收广播触发，但发送方用的是
 * LocalBroadcastManager（Ljzf），进程内广播，所以必须前台打开 App 才行。
 * 方案：在 :device 进程起独立 HandlerThread 定时器，直接调
 *      HealthConnectSyncUtils.syncDailyRecords(list) + syncReport()。
 *      BaseSyncBiz 时间窗口 7 天（0x93a80），每轮自动补齐近期未同步记录。
 *
 * ============ 配置（由模块 UI 写入）============
 * UI 与 hook 不同进程不同 uid，通过 XSharedPreferences 跨进程读取：
 *   开关 / 间隔 / 数据类型 / 运动记录，改动后无需重启，下一轮自动生效。
 */
public class MainHook implements IXposedHookLoadPackage {

    private static final String TAG = "MHConnector";
    private static final String TARGET_PKG = "com.mi.health";
    private static final String DEVICE_PROC = ":device";

    // ---- 功能一 ----
    private static final String ADAPTER_CLS =
            "com.xiaomi.fitness.mine.personal.data.management.recycler.AuthConfigListAdapter";
    private static final long APP_ID_HEALTH_CONNECT = -0x6bL; // -107
    private static final int AUTH_TYPE_OTHER = 3;

    // ---- 功能二 ----
    private static final String REGION_EXT_CLS = "com.xiaomi.fitness.login.export.RegionExtKt";
    private static final String REGION_MANAGER_CLS = "com.xiaomi.fitness.login.export.RegionManager";
    private static final String HC_PATH_PREFIX = "com.xiaomi.fitness.repo.healthconnect";
    private static final String HC_EXTRA_PREFIX = "com.xiaomi.fit.fitness.remote.FitnessDataRemoteImpl";

    // ---- 功能三 ----
    private static final String SYNC_UTILS_CLS =
            "com.xiaomi.fitness.repo.healthconnect.utils.HealthConnectSyncUtils";
    private static final long SYNC_FIRST_DELAY_MS = 45 * 1000L;
    /** 两次轮询之间的最小间隔，避免配置成 1 分钟时过于频繁 */
    private static final long MIN_TICK_MS = 20 * 1000L;

    private static volatile boolean sTimerStarted = false;
    private static HandlerThread sTimerThread;
    private static Object sSyncUtilsInstance;

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        XposedBridge.log(TAG + " loaded in " + lpparam.packageName + " proc=" + lpparam.processName);

        hookUiEntry(lpparam);
        hookHealthConnectGate(lpparam);
        hookAutoSync(lpparam);
        // 睡眠片段修复：必须在 :device 进程安装，因为同步在那跑
        SleepStageFixer.install(lpparam, true);
        // 心率区间修复：endTime > startTime 时 HC 会拒绝，拉平成瞬间采样点
        HrFixer.install(lpparam, true);
    }

    // ==================== 功能一：补 HC 入口 ====================
    private void hookUiEntry(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            final Class<?> adapterCls = XposedHelpers.findClass(ADAPTER_CLS, lpparam.classLoader);
            XposedHelpers.findAndHookMethod(adapterCls, "convertAuthConfigListToUiModelList",
                    List.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object result = param.getResult();
                            if (!(result instanceof List)) {
                                return;
                            }
                            @SuppressWarnings("unchecked")
                            List<Object> list = (List<Object>) result;
                            for (Object item : list) {
                                if (item == null) {
                                    continue;
                                }
                                try {
                                    Object appId = XposedHelpers.callMethod(item, "getAppId");
                                    if (appId instanceof Long
                                            && ((Long) appId).longValue() == APP_ID_HEALTH_CONNECT) {
                                        XposedBridge.log(TAG + " health connect already present, skip");
                                        return;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            try {
                                Object adapter = param.thisObject;
                                Method addTitle = adapterCls.getDeclaredMethod(
                                        "addTitleIfNeed", int.class, List.class);
                                addTitle.setAccessible(true);
                                addTitle.invoke(adapter, AUTH_TYPE_OTHER, list);
                                Method addHc = adapterCls.getDeclaredMethod(
                                        "addHealthConnectToUiModelIfNeeded", int.class, List.class);
                                addHc.setAccessible(true);
                                addHc.invoke(adapter, AUTH_TYPE_OTHER, list);
                                XposedBridge.log(TAG + " injected health connect, size=" + list.size());
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + " inject failed: "
                                        + Log.getStackTraceString(t));
                            }
                        }
                    });
            XposedBridge.log(TAG + " ui entry hook installed");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " ui entry hook setup failed: " + Log.getStackTraceString(t));
        }
    }

    // ==================== 功能二：放行 HC 同步 ====================
    private void hookHealthConnectGate(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> regionExt = XposedHelpers.findClass(REGION_EXT_CLS, lpparam.classLoader);
            XposedHelpers.findClass(REGION_MANAGER_CLS, lpparam.classLoader);

            XposedBridge.hookAllMethods(regionExt, "isInland", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object r = param.getResult();
                    if (!(r instanceof Boolean) || !((Boolean) r)) {
                        return;
                    }
                    if (!isHealthConnectCallPath()) {
                        return;
                    }
                    param.setResult(Boolean.FALSE);
                    XposedBridge.log(TAG + " isInland -> false (health connect path)");
                }
            });
            XposedBridge.log(TAG + " health connect gate hook installed on " + regionExt.getName());
        } catch (Throwable t) {
            XposedBridge.log(TAG + " health connect gate hook failed: " + Log.getStackTraceString(t));
        }

        try {
            Class<?> accessMgr = XposedHelpers.findClass(
                    "com.xiaomi.fitness.access.export.AccessManager", lpparam.classLoader);
            XposedBridge.hookAllMethods(accessMgr, "isHealthConnectInstalled", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object r = param.getResult();
                    if (r instanceof Boolean && ((Boolean) r)) {
                        return;
                    }
                    param.setResult(Boolean.TRUE);
                    XposedBridge.log(TAG + " isHealthConnectInstalled forced true");
                }
            });
        } catch (Throwable t) {
            // 接口抽象方法无法 hook，属正常情况
        }
    }

    // ==================== 功能三：自动周期同步 ====================
    private void hookAutoSync(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.processName == null || !lpparam.processName.contains(DEVICE_PROC)) {
            return;
        }
        try {

            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            final Context appCtx = (Context) param.args[0];
                            if (sTimerStarted) {
                                return;
                            }
                            synchronized (MainHook.class) {
                                if (sTimerStarted) {
                                    return;
                                }
                                sTimerStarted = true;
                            }
                            // 首次读取配置
                            refreshConfig(appCtx);
                            XposedBridge.log(TAG + " autoSync: app attached, starting timer");
                            startSyncTimer(appCtx, lpparam.classLoader);
                        }
                    });
            XposedBridge.log(TAG + " autoSync hook installed in " + lpparam.processName);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " autoSync hook failed: " + Log.getStackTraceString(t));
        }
    }

    /** 缓存的配置快照，每轮同步前刷新一次 */
    private static android.os.Bundle sConfig;

    /**
     * 从模块的 ContentProvider 拉取配置。
     *
     * 为什么不用 XSharedPreferences：MODE_WORLD_READABLE 在 Android 7.0+ 已被禁用，
     * UI 端写不了 world-readable 文件，hook 端也就读不到。改用 Provider 的 call()，
     * 这是跨 uid 传递配置的官方路径。
     */
    private static void refreshConfig(Context ctx) {
        try {
            Context moduleCtx = ctx.createPackageContext(Prefs.MODULE_PKG,
                    Context.CONTEXT_IGNORE_SECURITY);
            sConfig = moduleCtx.getContentResolver().call(
                    ConfigProvider.URI, ConfigProvider.METHOD_GET_CONFIG, null, null);
        } catch (Throwable t) {
            // Provider 在模块 App 被 cached-app-freezer 冻结时会报
            // Unknown authority。此时退回直接读 XML 文件，保证用户设置不丢。
            Log.w(TAG, "refreshConfig provider failed: " + t + ", fallback to file");
            sConfig = readConfigFromFile();
        }
    }

    /** 兜底：直接解析模块的 SharedPreferences XML，避免 Provider 冻结导致配置丢失 */
    private static Bundle readConfigFromFile() {
        Bundle b = new Bundle();
        java.io.File f = new java.io.File(
                "/data/data/" + Prefs.MODULE_PKG + "/shared_prefs/" + Prefs.PREF_NAME + ".xml");
        if (!f.exists()) {
            return null;
        }
        java.io.BufferedReader br = null;
        try {
            br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                int nameIdx = line.indexOf("name=\"");
                if (nameIdx < 0) {
                    continue;
                }
                int nameEnd = line.indexOf('"', nameIdx + 6);
                if (nameEnd < 0) {
                    continue;
                }
                String key = line.substring(nameIdx + 6, nameEnd);

                int valIdx = line.indexOf("value=\"");
                if (valIdx < 0) {
                    continue;
                }
                int valEnd = line.indexOf('"', valIdx + 7);
                if (valEnd < 0) {
                    continue;
                }
                String val = line.substring(valIdx + 7, valEnd);

                if (line.contains("<long")) {
                    try {
                        b.putLong(key, Long.parseLong(val));
                    } catch (Throwable ignored) {
                    }
                } else if (line.contains("<int")) {
                    try {
                        b.putInt(key, Integer.parseInt(val));
                    } catch (Throwable ignored) {
                    }
                } else if (line.contains("<boolean")) {
                    b.putBoolean(key, "true".equalsIgnoreCase(val));
                } else if (line.contains("<string")) {
                    b.putString(key, val);
                }
            }
            br.close();
            return b;
        } catch (Throwable t) {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
            return null;
        }
    }

    private static boolean getBool(String key, boolean def) {
        try {
            if (sConfig != null && sConfig.containsKey(key)) {
                return sConfig.getBoolean(key, def);
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static int getInt(String key, int def) {
        try {
            if (sConfig != null && sConfig.containsKey(key)) {
                return sConfig.getInt(key, def);
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    /** 把本次同步时间回写给 UI */
    private static void reportLastSync(Context ctx, long ts) {
        // 方式一：走 Provider（模块 App 存活时可用）
        boolean ok = false;
        try {
            Context moduleCtx = ctx.createPackageContext(Prefs.MODULE_PKG,
                    Context.CONTEXT_IGNORE_SECURITY);
            Bundle b = moduleCtx.getContentResolver().call(ConfigProvider.URI,
                    ConfigProvider.METHOD_SET_LAST_SYNC, String.valueOf(ts), null);
            ok = b != null && b.getBoolean("ok", false);
        } catch (Throwable ignored) {
        }
        if (ok) {
            return;
        }
        // 方式二（兜底）：直接改写模块的 SharedPreferences 文件。
        // Provider 在模块 App 被 cached-app-freezer 冻结时会报
        // Unknown authority，导致回写永远失败、界面时间卡住不动。
        // hook 端以 App 身份运行但有 root，可以直接落文件。
        writeLastSyncDirect(ts);
    }

    /** 直接改写 /data/data/com.operit.mhconnector/shared_prefs/mhconfig.xml */
    private static void writeLastSyncDirect(long ts) {
        java.io.File f = new java.io.File(
                "/data/data/" + Prefs.MODULE_PKG + "/shared_prefs/" + Prefs.PREF_NAME + ".xml");
        if (!f.exists()) {
            return;
        }
        java.io.BufferedReader br = null;
        try {
            br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            boolean replaced = false;
            while ((line = br.readLine()) != null) {
                if (line.contains("name=\"" + Prefs.KEY_LAST_SYNC + "\"")) {
                    sb.append("    <long name=\"").append(Prefs.KEY_LAST_SYNC)
                            .append("\" value=\"").append(ts).append("\" />\n");
                    replaced = true;
                } else {
                    sb.append(line).append('\n');
                }
            }
            br.close();
            br = null;
            if (!replaced) {
                int idx = sb.lastIndexOf("</map>");
                if (idx > 0) {
                    sb.insert(idx, "    <long name=\"" + Prefs.KEY_LAST_SYNC
                            + "\" value=\"" + ts + "\" />\n");
                }
            }
            // 保持属主/权限：先写临时文件再 rename，避免破坏 inode 权限
            java.io.File tmp = new java.io.File(f.getParentFile(),
                    Prefs.PREF_NAME + ".xml.mhc");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
            fos.write(sb.toString().getBytes("UTF-8"));
            fos.getFD().sync();
            fos.close();
            // 复制原文件权限
            try {
                java.lang.Process p = Runtime.getRuntime().exec(new String[]{
                        "sh", "-c",
                        "chown $(stat -c %u:%g " + f.getAbsolutePath() + ") "
                                + tmp.getAbsolutePath()
                                + " ; chmod $(stat -c %a " + f.getAbsolutePath() + ") "
                                + tmp.getAbsolutePath()
                                + " ; mv " + tmp.getAbsolutePath() + " " + f.getAbsolutePath()});
                p.waitFor();
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored2) {
                }
            }
        }
    }

    private static void startSyncTimer(final Context ctx, final ClassLoader cl) {
        try {
            sTimerThread = new HandlerThread("MHConnector-AutoSync");
            sTimerThread.start();
            final Handler h = new Handler(sTimerThread.getLooper());
            final Runnable[] task = new Runnable[1];

            task[0] = new Runnable() {
                @Override
                public void run() {
                    long next = MIN_TICK_MS;
                    try {
                        // 每轮都重新拉一次配置，UI 改完无需重启进程
                        refreshConfig(ctx);

                        int intervalMin = getInt(Prefs.KEY_INTERVAL, Prefs.DEF_INTERVAL);
                        if (intervalMin < 1) {
                            intervalMin = 1;
                        }
                        next = intervalMin * 60 * 1000L;
                        if (next < MIN_TICK_MS) {
                            next = MIN_TICK_MS;
                        }

                        if (getBool(Prefs.KEY_ENABLED, Prefs.DEF_ENABLED)) {
                            doAutoSync(ctx, cl, intervalMin);
                        } else {
                            XposedBridge.log(TAG + " autoSync skipped (disabled)");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + " autoSync run error: " + Log.getStackTraceString(t));
                    } finally {
                        h.postDelayed(task[0], next);
                    }
                }
            };
            h.postDelayed(task[0], SYNC_FIRST_DELAY_MS);
            XposedBridge.log(TAG + " autoSync timer scheduled, first="
                    + (SYNC_FIRST_DELAY_MS / 1000) + "s");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " autoSync timer start failed: " + Log.getStackTraceString(t));
        }
    }

    /** 触发一次同步，按 UI 配置过滤数据类型 */
    private static void doAutoSync(Context ctx, ClassLoader cl, int intervalMin) throws Throwable {
        if (sSyncUtilsInstance == null) {
            Class<?> cls = XposedHelpers.findClass(SYNC_UTILS_CLS, cl);
            sSyncUtilsInstance = XposedHelpers.getStaticObjectField(cls, "INSTANCE");
        }
        Object inst = sSyncUtilsInstance;

        List<String> types = new ArrayList<String>(5);
        if (getBool(Prefs.KEY_TYPE_STEP, Prefs.DEF_TYPE_STEP)) {
            types.add("step");
        }
        if (getBool(Prefs.KEY_TYPE_HR, Prefs.DEF_TYPE_HR)) {
            types.add("hr");
        }
        if (getBool(Prefs.KEY_TYPE_SPO2, Prefs.DEF_TYPE_SPO2)) {
            types.add("spo2");
        }
        if (getBool(Prefs.KEY_TYPE_CALORIE, Prefs.DEF_TYPE_CALORIE)) {
            types.add("calorie");
        }
        if (getBool(Prefs.KEY_TYPE_SLEEP, Prefs.DEF_TYPE_SLEEP)) {
            types.add("sleep");
        }

        if (!types.isEmpty()) {
            // syncDailyRecords 内部切 Dispatchers.IO 起协程，不阻塞本线程
            XposedHelpers.callMethod(inst, "syncDailyRecords", types);
        }
        if (getBool(Prefs.KEY_SYNC_REPORT, Prefs.DEF_SYNC_REPORT)) {
            XposedHelpers.callMethod(inst, "syncReport");
        }

        long now = System.currentTimeMillis();
        // 回写时间戳给 UI 展示
        reportLastSync(ctx, now);

        XposedBridge.log(TAG + " autoSync triggered: types=" + types
                + " report=" + getBool(Prefs.KEY_SYNC_REPORT, Prefs.DEF_SYNC_REPORT)
                + " interval=" + intervalMin + "min at " + now);
    }

    /** 判断当前 isInland 调用是否来自 HC 同步链路 */
    private static boolean isHealthConnectCallPath() {
        StackTraceElement[] st = Thread.currentThread().getStackTrace();
        for (StackTraceElement e : st) {
            String cn = e.getClassName();
            if (cn == null) {
                continue;
            }
            if (cn.startsWith(HC_PATH_PREFIX) || cn.startsWith(HC_EXTRA_PREFIX)) {
                return true;
            }
        }
        return false;
    }
}