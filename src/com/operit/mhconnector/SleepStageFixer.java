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
 * 睡眠数据修复器 —— 过滤非法睡眠片段。
 *
 * ============ 问题 ============
 * 小米运动健康自己写进 sleep_segment 的数据里，一条睡眠记录的 items 数组中
 * 混有「零长度片段」和「与相邻片段重叠」的脏数据。实测某条记录 30 个片段里
 * 有 6 个是零长度，且全部与上一段重叠：
 *
 *   [ 5] state=5  14:06:10 ~ 15:21:27   (4517 秒)
 *   [ 6] state=6  14:06:10 ~ 14:06:10   (0 秒)  ← 起点与 [5] 相同，重叠
 *   [10] state=5  16:06:27 ~ 16:36:35   (1808 秒)
 *   [11] state=6  16:06:27 ~ 16:06:27   (0 秒)  ← 同样重叠
 *
 * 这会导致两级校验失败：
 *
 *   1) SleepSessionRecord$Stage.<init> 要求 startTime < endTime
 *      → IllegalArgumentException: startTime must be before endTime.
 *
 *   2) SleepSessionRecord.<init> 要求 stages 有序且不重叠
 *      → IllegalArgumentException: Failed requirement.
 *
 * 任一条不满足，整条睡眠记录构建失败，异常抛到
 * HealthConnectSyncUtils.syncSleepSegmentIfNeeded，
 * 整个睡眠同步中断，记录永远卡在 status=0（未同步）。
 * 其他类型（步数/心率/血氧/卡路里）都正常。
 *
 * ============ 方案 ============
 * Hook SleepSegmentReport.getSleepItems()，在返回前把脏片段过滤掉：
 *
 *   - 丢弃 start >= end 的零长度/负长度片段
 *   - 丢弃与前一段重叠的片段（start < 上一段 end）
 *
 * 之所以选 getSleepItems 而不是逐个修 Stage：
 *   - 零长度片段本身不携带任何睡眠信息，直接丢弃语义最正确
 *   - 若把 end 改成 start+1，会与相邻大片段重叠，仍过不了第二道校验
 *   - 在数据源头过滤，上层 SleepSyncBiz 一行不用改
 *
 * 过滤后剩余片段首尾相接、严格递增，两道校验都能通过。
 *
 * ============ 为什么用反射 ============
 * 片段元素类型 SleepStateItem 位于其他 dex，且其 getStartTime/getEndTime
 * 返回 long。这里用反射调用，不引入编译期依赖，兼容不同版本。
 */
public final class SleepStageFixer {

    private static final String TAG = "MHConnector";

    private static final String REPORT_CLS =
            "com.xiaomi.fit.fitness.export.data.item.SleepSegmentReport";

    private static volatile boolean sInstalled = false;
    private static volatile int sDroppedTotal = 0;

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

            XposedBridge.hookAllMethods(reportCls, "getSleepItems", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object result = param.getResult();
                    if (!(result instanceof List)) {
                        return;
                    }
                    try {
                        List<?> src = (List<?>) result;
                        if (src.isEmpty()) {
                            return;
                        }
                        List<Object> cleaned = sanitize(src);
                        if (cleaned == null) {
                            return; // 没有脏数据，保持原样
                        }
                        param.setResult(cleaned);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + " sleep sanitize error: " + t);
                    }
                }
            });

            sInstalled = true;
            XposedBridge.log(TAG + " SleepStageFixer installed on " + REPORT_CLS
                    + "#getSleepItems");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " SleepStageFixer install failed: "
                    + Log.getStackTraceString(t));
        }
    }

    /**
     * 清洗片段列表。
     *
     * @return 清洗后的新列表；若原列表本身合法则返回 null（调用方保持原值）
     */
    private static List<Object> sanitize(List<?> src) throws Throwable {
        List<Object> out = new ArrayList<Object>(src.size());
        long prevEnd = Long.MIN_VALUE;
        int dropped = 0;
        boolean changed = false;

        for (Iterator<?> it = src.iterator(); it.hasNext(); ) {
            Object item = it.next();
            if (item == null) {
                changed = true;
                dropped++;
                continue;
            }
            long st = getLong(item, "getStartTime");
            long en = getLong(item, "getEndTime");

            // 1) 零长度或负长度 → 丢弃
            if (st >= en) {
                changed = true;
                dropped++;
                continue;
            }
            // 2) 与前一段重叠 → 丢弃
            if (st < prevEnd) {
                changed = true;
                dropped++;
                continue;
            }

            out.add(item);
            prevEnd = en;
        }

        if (!changed) {
            return null;
        }

        sDroppedTotal += dropped;
        XposedBridge.log(TAG + " sleep items sanitized: " + src.size()
                + " -> " + out.size() + " (dropped " + dropped
                + ", total " + sDroppedTotal + ")");
        return out;
    }

    private static long getLong(Object obj, String method) throws Throwable {
        Method m = obj.getClass().getMethod(method);
        Object v = m.invoke(obj);
        if (v instanceof Long) {
            return (Long) v;
        }
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        throw new IllegalStateException(method + " 返回类型异常: " + v);
    }

    /** 已丢弃的非法片段累计数量，供诊断使用 */
    public static int getDroppedTotal() {
        return sDroppedTotal;
    }
}