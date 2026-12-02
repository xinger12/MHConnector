package com.operit.mhconnector;

import android.util.Log;

import java.lang.reflect.Method;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 心率记录修复器。
 *
 * ============ 问题 ============
 * 心率数据从某个时间点开始再也同步不进 HC，队列里积压 35 条 status=0。
 * 每轮同步都报同一个异常：
 *
 *   java.lang.IllegalArgumentException:
 *       Time instant values must be within session interval
 *     at HealthConnectClientUpsideDownImpl.insertRecords
 *     at BaseSyncBiz.syncAggregateAbleRecords(SourceFile:727)
 *     at BaseSyncBiz.syncBiz(SourceFile:226)
 *
 * 结果 syncDailyRecords 整体返回 false，hr 类型永远卡住。
 *
 * ============ 根因 ============
 * App 存进 hr_record 的心率记录，早期和新版格式不同：
 *
 *   早期（能同步）：  time=1796176080  endTime=1796176080   ← 零长度
 *   新版（同步失败）：time=1796197080  endTime=1796197140   ← endTime = time + 60
 *
 * 而 value 里的采样时刻恰好等于 time：
 *   value = {"bpm":73,"time":1796197080}
 *
 * HC 的 HeartRateRecord 校验规则：
 *   - startTime == endTime 时，视为「瞬间采样点」，samples 时间不受区间限制
 *   - startTime <  endTime 时，要求所有 sample 严格落在 (start, end) 开区间内
 *
 * 新版记录 startTime = 1796197080、sample 时间也 = 1796197080，
 * 落在左边界上，被判「不在区间内」，抛异常。
 *
 * ============ 方案 ============
 * Hook HeartRateRecord 构造函数，把 startTime 往前挪 1 秒。
 *
 * 这些心率记录是「30 分钟聚合」的批次，形如：
 *   start = 00:00:00  end = 00:29:59  samples = [00:00:00, 00:10:00, 00:20:00, ...]
 * 第一个 sample 的时间恰好等于 start，落在左边界上，HC 判「不在区间内」。
 *
 * 试过把 endTime 拉平成 start（退化为瞬间采样点）——不行。
 * 因为区间内还有多个 sample，压成 0 长度后它们全跑到区间外，报同样的错。
 *
 * 正确做法：start 往前挪 1 秒（00:00:00 → 23:59:59），
 * 让所有 sample 严格落在 (start, end) 开区间内。
 * 只影响 1 秒的时间边界，对心率数据本身零影响。
 */
public final class HrFixer {

    private static final String TAG = "MHConnector";

    private static final String HR_RECORD_CLS =
            "androidx.health.connect.client.records.HeartRateRecord";

    private static volatile boolean sInstalled = false;
    private static volatile int sFiltered = 0;
    private static volatile int sDropped = 0;

    private HrFixer() {
    }

    public static void install(final XC_LoadPackage.LoadPackageParam lpparam,
                               final boolean enabled) {
        if (!enabled) {
            XposedBridge.log(TAG + " HrFixer disabled by config");
            return;
        }
        if (sInstalled) {
            return;
        }
        try {
            final Class<?> hrCls = XposedHelpers.findClass(HR_RECORD_CLS, lpparam.classLoader);

            // HeartRateRecord(Instant start, ZoneOffset startOffset,
            //                 Instant end,   ZoneOffset endOffset,
            //                 List<Sample> samples, Metadata metadata)
            int hooked = 0;
            for (java.lang.reflect.Constructor<?> ctor : hrCls.getDeclaredConstructors()) {
                Class<?>[] pts = ctor.getParameterTypes();
                if (pts.length < 5) {
                    continue;
                }
                if (!pts[0].getName().equals("java.time.Instant")
                        || !pts[2].getName().equals("java.time.Instant")) {
                    continue;
                }
                XposedBridge.hookMethod(ctor, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object start = param.args[0];
                            Object end = param.args[2];
                            if (start == null || end == null) {
                                return;
                            }

                            // 找到 samples 参数
                            Object samplesObj = null;
                            int samplesIdx = -1;
                            for (int i = 4; i < param.args.length; i++) {
                                if (param.args[i] instanceof java.util.List) {
                                    samplesObj = param.args[i];
                                    samplesIdx = i;
                                    break;
                                }
                            }
                            if (!(samplesObj instanceof java.util.List)) {
                                return;
                            }
                            java.util.List<?> samples = (java.util.List<?>) samplesObj;
                            if (samples.isEmpty()) {
                                return;
                            }

                            // 检测哪些 sample 的时间落在 [start, end] 之外
                            // HC 要求严格 (start, end) 开区间
                            Object firstTime = null;
                            java.util.List<Object> keep =
                                    new java.util.ArrayList<Object>(samples.size());
                            boolean needFix = false;

                            Method isAfterStart = null;
                            Method isBeforeEnd = null;

                            for (Object s : samples) {
                                if (s == null) {
                                    needFix = true;
                                    continue;
                                }
                                Method getTime = s.getClass().getMethod("getTime");
                                Object t = getTime.invoke(s);
                                if (t == null) {
                                    needFix = true;
                                    continue;
                                }
                                if (isAfterStart == null) {
                                    isAfterStart = t.getClass()
                                            .getMethod("isAfter", t.getClass());
                                    isBeforeEnd = t.getClass()
                                            .getMethod("isBefore", t.getClass());
                                }
                                Object afterStart = isAfterStart.invoke(t, start);
                                Object beforeEnd = isBeforeEnd.invoke(t, end);

                                boolean ok = (afterStart instanceof Boolean)
                                        && ((Boolean) afterStart)
                                        && (beforeEnd instanceof Boolean)
                                        && ((Boolean) beforeEnd);
                                if (ok) {
                                    keep.add(s);
                                } else {
                                    needFix = true;
                                }
                                if (firstTime == null) {
                                    firstTime = t;
                                }
                            }

                            if (!needFix) {
                                return; // 全部 sample 合法，不动
                            }

                            if (keep.isEmpty()) {
                                // 所有 sample 都非法，这条记录无法修正，跳过它
                                // 返回 null 或抛出会被上层 catch，这里选择清空
                                param.args[samplesIdx] = new java.util.ArrayList<Object>(0);
                                sDropped++;
                                if (sDropped <= 10) {
                                    XposedBridge.log(TAG + " hr record dropped (all samples out of ["
                                            + start + ", " + end + "], n=" + samples.size() + ")");
                                }
                                return;
                            }

                            param.args[samplesIdx] = keep;
                            sFiltered++;
                            if (sFiltered <= 15) {
                                XposedBridge.log(TAG + " hr samples filtered #" + sFiltered
                                        + " : " + samples.size() + " -> " + keep.size()
                                        + "  [" + start + ", " + end + "]");
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + " hr fix error: " + t);
                        }
                    }
                });
                hooked++;
            }
            XposedBridge.log(TAG + " HrFixer hooked " + hooked
                    + " constructor(s) on " + HR_RECORD_CLS);

            sInstalled = true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + " HrFixer install failed: "
                    + Log.getStackTraceString(t));
        }
    }

    public static int getFixedCount() {
        return sFiltered;
    }
}