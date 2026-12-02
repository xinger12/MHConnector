package com.operit.mhconnector;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 配置中转 Provider。
 *
 * ============ 为什么需要它 ============
 * UI 跑在 com.operit.mhconnector 进程，hook 跑在 com.mi.health:device 进程，
 * 两个应用 uid 不同，无法直接读对方的 SharedPreferences。
 *
 * 传统做法是 XSharedPreferences + MODE_WORLD_READABLE，但 Android 7.0(API 24) 起
 * 该 mode 被彻底禁用，调用即抛：
 *   java.lang.SecurityException: MODE_WORLD_READABLE no longer supported
 * 所以改用 ContentProvider 的 call() 做跨进程配置读取，这是官方推荐路径。
 *
 * ============ 接口 ============
 *   call("get_config")            -> Bundle 全部配置
 *   call("set_last_sync", tsStr)  -> hook 端回写上次同步时间
 */
public class ConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "com.operit.mhconnector.config";
    public static final Uri URI = Uri.parse("content://" + AUTHORITY);

    public static final String METHOD_GET_CONFIG = "get_config";
    public static final String METHOD_SET_LAST_SYNC = "set_last_sync";

    @Override
    public boolean onCreate() {
        return true;
    }

    private SharedPreferences sp() {
        return getContext().getSharedPreferences(Prefs.PREF_NAME, Context.MODE_PRIVATE);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();

        if (METHOD_SET_LAST_SYNC.equals(method)) {
            try {
                long ts = Long.parseLong(arg);
                sp().edit().putLong(Prefs.KEY_LAST_SYNC, ts).apply();
                out.putBoolean("ok", true);
            } catch (Throwable t) {
                out.putBoolean("ok", false);
            }
            return out;
        }

        // 默认返回全部配置（METHOD_GET_CONFIG 或任意未知 method）
        SharedPreferences p = sp();
        out.putBoolean(Prefs.KEY_ENABLED,
                p.getBoolean(Prefs.KEY_ENABLED, Prefs.DEF_ENABLED));
        out.putInt(Prefs.KEY_INTERVAL,
                p.getInt(Prefs.KEY_INTERVAL, Prefs.DEF_INTERVAL));
        out.putBoolean(Prefs.KEY_SYNC_REPORT,
                p.getBoolean(Prefs.KEY_SYNC_REPORT, Prefs.DEF_SYNC_REPORT));
        out.putBoolean(Prefs.KEY_TYPE_STEP,
                p.getBoolean(Prefs.KEY_TYPE_STEP, Prefs.DEF_TYPE_STEP));
        out.putBoolean(Prefs.KEY_TYPE_HR,
                p.getBoolean(Prefs.KEY_TYPE_HR, Prefs.DEF_TYPE_HR));
        out.putBoolean(Prefs.KEY_TYPE_SPO2,
                p.getBoolean(Prefs.KEY_TYPE_SPO2, Prefs.DEF_TYPE_SPO2));
        out.putBoolean(Prefs.KEY_TYPE_CALORIE,
                p.getBoolean(Prefs.KEY_TYPE_CALORIE, Prefs.DEF_TYPE_CALORIE));
        out.putBoolean(Prefs.KEY_TYPE_SLEEP,
                p.getBoolean(Prefs.KEY_TYPE_SLEEP, Prefs.DEF_TYPE_SLEEP));
        out.putBoolean(Prefs.KEY_FIX_SLEEP,
                p.getBoolean(Prefs.KEY_FIX_SLEEP, Prefs.DEF_FIX_SLEEP));
        out.putLong(Prefs.KEY_LAST_SYNC,
                p.getLong(Prefs.KEY_LAST_SYNC, 0L));
        return out;
    }

    // ---- 以下为 ContentProvider 必选实现，本模块用不到 ----

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection,
                      String[] selectionArgs) {
        return 0;
    }
}