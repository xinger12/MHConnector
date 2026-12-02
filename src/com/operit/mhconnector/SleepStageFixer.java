package com.operit.mhconnector;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 睡眠数据修复器 —— 只同步手环记录，并清洗脏片段。
 *
 * ============ 问题一：手机自算的睡眠记录不准，且不去重 ============
 * App 里同一天常有两份睡眠记录，来源不同：
 *
 *   ① sid=808712762            手环上报  deep=151 light=209 rem=97 ver=4
 *   ② sid=hlth.gen_177452...   手机自算  deep=0   light=0   全是 awake
 *
 * 手机那份完全不能用（没有任何睡眠阶段，全是清醒），但 App 不同步时去重，
 * 两条都推进 HC，结果「一天两条睡眠」「总时长虚高到 16.5 小时」。
 *
 * ============ 如何识别来源 ============
 * SleepSegmentReport.version：
 *   手环 → 4      （实测 11/11 条）
 *   手机 → null   （实测 56/56 条）
 * 全量数据验证 100% 区分。
 *
 * ============ 问题二：手环记录里也有脏片段 ============
 * items 里混有零长度片段且与相邻片段重叠：
 *   [ 5] state=5  14:06:10 ~ 15:21:27  (4517 秒)
 *   [ 6] state=6  14:06:10 ~ 14:06:10  (0 秒)  ← 与 [5] 重叠
 *
 * 触发 HC 两级校验：
 *   1) Stage.<init>       要求 startTime < endTime
 *   2) SleepSessionRecord 要求 stages 有序不重叠
 * 任一失败 → 整条记录构建抛异常 → 异常冒到 syncSleepSegmentIfNeeded
 * → 整个睡眠同步中断。
 *
 * ============ 方案：在列表层面过滤，而不是逐个 report 拦截 ============
 * 关键教训（踩过的坑）：
 *   早先试过 hook getSleepItems() 返回 null 来"丢弃"手机记录。
 *   结果手机记录走了 buildSleepSessionRecord 的 :cond_0 分支，
 *   用 bedtime~wakeup 造 Stage，仍有概率触发校验异常，
 *   异常冒到协程层，把同批次的手环记录也一起带崩——
 *   日志里 unSync size:2 但 insert record 一条都没有。
 *
 * 所以改成 hook SleepSyncBiz.buildSleepSessionRecords(List, String)：
 *   在进入遍历构建之前，直接把手机记录从 List 里移除，
 *   顺带清洗手环记录的脏片段。
 *   这样手机记录根本不会进入 buildSleepSessionRecord，
 *   不可能抛异常，也就不会连累手环记录。
 *
 * ============ 为什么用反射 ============
 * SleepStateItem 在别的 dex，getStartTime/getEndTime 返回 long；
 * SleepSegmentReport 的 getVersion/getSleepItems/getBedTime 也是运行时类。
 * 全程反射，避免编译期依赖。
 */
public final class SleepStageFixer {

    private static final String TAG = "MHConnector";

    private static final String REPORT_CLS =
            "com.xiaomi.fit.fitness.export.data.item.SleepSegmentReport";
    private static final String BIZ_CLS =
            "com.xiaomi.fitness.repo.healthconnect.biz.daily.SleepSyncBiz";

    private static volatile boolean sInstalled = false;
    private static volatile int sDroppedItems = 0;
    private static volatile int sDroppedReports = 0;
    private static volatile int sKeptReports = 0;

    private SleepStageFixer() {
    }

    public static void install(final XC_LoadPackage.LoadPackageParam lpparam,
                               final boolean enabled) {
        if (!enabled) {
            XposedBridge.log(TAG + " SleepStageFixer disabled by config");
            return;
        }
        if (sInstalled) {
            return;
        }
        try {
            final Class<?> reportCls = XposedHelpers.findClass(REPORT_CLS, lpparam.classLoader);
            final Class<?> bizCls = XposedHelpers.findClass(BIZ_CLS, lpparam.classLoader);

            // 核心 hook：在构建前过滤列表
            XposedBridge.hookAllMethods(bizCls, "buildSleepSessionRecords", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args.length < 1 || !(param.args[0] instanceof List)) {
                            return;
                        }
                        List<?> src = (List<?>) param.args[0];
                        if (src == null || src.isEmpty()) {
                            return;
                        }
                        List<Object> filtered = filterReports(src);
                        if (filtered != null) {
                            param.args[0] = filtered;
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + " sleep filter error: " + t);
                    }
                }
            });

            sInstalled = true;
            XposedBridge.log(TAG + " SleepStageFixer installed on " + BIZ_CLS
                    + "#buildSleepSessionRecords (watch-only)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " SleepStageFixer install failed: "
                    + Log.getStackTraceString(t));
        }
    }

    /**
     * 过滤 SleepSegmentReport 列表。
     *   - 剔除手机自算记录（version == null）
     *   - 手环记录：若 items 有脏片段，替换为清洗后的 report
     *
     * @return 新的列表；若无需改动返回 null（调用方保持原值）
     */
    private static List<Object> filterReports(List<?> src) {
        List<Object> out = new ArrayList<Object>(src.size());
        int droppedReports = 0;
        int droppedItems = 0;
        boolean changed = false;

        for (Object report : src) {
            if (report == null) {
                changed = true;
                continue;
            }
            if (!isFromWatch(report)) {
                droppedReports++;
                changed = true;
                continue;
            }
            // 手环记录：清洗片段
            out.add(report);
            try {
                Object itemsObj = safeCall(report, "getSleepItems");
                if (itemsObj instanceof List) {
                    List<?> items = (List<?>) itemsObj;
                    if (!items.isEmpty()) {
                        List<Object> cleaned = sanitizeItems(items);
                        if (cleaned != null) {
                            // 写回清洗后的列表
                            Method setter = findMethod(report.getClass(),
                                    "setSleepItems", List.class);
                            if (setter != null) {
                                setter.setAccessible(true);
                                setter.invoke(report, cleaned);
                                droppedItems += (items.size() - cleaned.size());
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        if (!changed) {
            // 列表成员没变（没剔除手机记录），但片段可能被清洗过
            if (droppedItems > 0) {
                sDroppedItems += droppedItems;
                XposedBridge.log(TAG + " sleep items sanitized: dropped "
                        + droppedItems + " (total " + sDroppedItems + ")");
            }
            if (droppedReports == 0) {
                sKeptReports += out.size();
                return null;
            }
        }

        sDroppedReports += droppedReports;
        sDroppedItems += droppedItems;
        sKeptReports += out.size();
        XposedBridge.log(TAG + " sleep filter: " + src.size() + " -> " + out.size()
                + "  reports (drop phone=" + droppedReports
                + ", junk items=" + droppedItems
                + ", total dropReport=" + sDroppedReports
                + ", total dropItem=" + sDroppedItems + ")");
        return out;
    }

    /**
     * 判断是否来自手环。
     *   手环 → version = 4（非 null）
     *   手机 → version = null
     *
     * 判断失败返回 true（保守放行），宁可多同步也不误删手环数据。
     */
    private static boolean isFromWatch(Object report) {
        try {
            Object v = safeCall(report, "getVersion");
            if (v == null) {
                return false;
            }
            if (v instanceof Number) {
                return ((Number) v).intValue() > 0;
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 清洗片段：丢弃零长度/负长度、丢弃与前段重叠的片段。
     * @return 清洗后的列表；若本身合法返回 null
     */
    private static List<Object> sanitizeItems(List<?> src) {
        List<Object> out = new ArrayList<Object>(src.size());
        long prevEnd = Long.MIN_VALUE;
        boolean changed = false;

        for (Iterator<?> it = src.iterator(); it.hasNext(); ) {
            Object item = it.next();
            if (item == null) {
                changed = true;
                continue;
            }
            long st = toLong(safeCall(item, "getStartTime"));
            long en = toLong(safeCall(item, "getEndTime"));

            if (st >= en) {           // 零长度/负长度
                changed = true;
                continue;
            }
            if (st < prevEnd) {       // 与前段重叠
                changed = true;
                continue;
            }
            out.add(item);
            prevEnd = en;
        }
        return changed ? out : null;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... types) {
        try {
            return cls.getMethod(name, types);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object safeCall(Object obj, String method) {
        try {
            Method m = obj.getClass().getMethod(method);
            m.setAccessible(true);
            return m.invoke(obj);
        } catch (Throwable t) {
            return null;
        }
    }

    private static long toLong(Object v) {
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        return 0L;
    }

    public static int getDroppedItems() {
        return sDroppedItems;
    }

    public static int getDroppedReports() {
        return sDroppedReports;
    }

    public static int getKeptReports() {
        return sKeptReports;
    }
}