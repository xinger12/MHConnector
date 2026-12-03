package com.operit.mhconnector;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 模块主界面：可视化管理自动同步。
 * 纯原生 View 构建（工程无 AndroidX/Gradle），浅蓝色温柔风格。
 */
public class MainActivity extends Activity {

    // ---- 配色：浅蓝温柔 ----
    private static final int C_BG_TOP = Color.parseColor("#EAF4FF");
    private static final int C_BG_BOTTOM = Color.parseColor("#F7FBFF");
    private static final int C_CARD = Color.WHITE;
    private static final int C_PRIMARY = Color.parseColor("#4A9EFF");
    private static final int C_PRIMARY_DEEP = Color.parseColor("#2C7BE5");
    private static final int C_TEXT = Color.parseColor("#2B3A4A");
    private static final int C_TEXT_SUB = Color.parseColor("#7A8DA1");
    private static final int C_DIVIDER = Color.parseColor("#E8F0F8");

    private static final int DP = 1; // 自行换算

    private SharedPreferences mPrefs;
    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private Switch mSwitchEnabled;
    private Spinner mSpinnerInterval;
    private Switch mSwitchReport;
    private Switch mSwitchStep, mSwitchHr, mSwitchSpo2, mSwitchCalorie, mSwitchSleep;
    private TextView mTvStatus;
    /** 运行状态卡片右上角的手动刷新按钮 */
    private TextView mBtnRefresh;
    /** 手动刷新时短暂高亮，给用户反馈 */
    private long mManualRefreshAnimUntil = 0L;
    /** 首次构建布局期间为 true，避免监听器在控件未齐时被触发 */
    private boolean mBuilding = true;
    /** 界面是否在前台，控制状态刷新轮询 */
    private boolean mRefreshing = false;

    // ---- 更新检查 ----
    private TextView mTvUpdateStatus;
    private EditText mEtRepo;
    private TextView mBtnCheckUpdate;
    private TextView mBtnOpenRelease;
    private UpdateChecker.Result mLastUpdateResult;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 状态栏染色，和浅蓝背景融合
        if (Build.VERSION.SDK_INT >= 21) {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(C_BG_TOP);
            w.setNavigationBarColor(C_BG_BOTTOM);
        }

        mPrefs = getSharedPreferences(Prefs.PREF_NAME, MODE_PRIVATE);
        setContentView(buildRoot());
        mBuilding = false;
        applyEnabledState();
        refreshStatus();
    }

    // ==================== 布局构建 ====================

    private View buildRoot() {
        ScrollView scroll = new ScrollView(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{C_BG_TOP, C_BG_BOTTOM});
        scroll.setBackground(bg);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(24), dp(18), dp(32));
        scroll.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(buildHeader());
        root.addView(space(18));

        root.addView(buildStatusCard());
        root.addView(space(14));

        root.addView(buildSyncCard());
        root.addView(space(14));

        root.addView(buildTypeCard());
        root.addView(space(14));

        root.addView(buildAboutCard());
        root.addView(space(14));

        root.addView(buildUpdateCard());
        root.addView(space(20));

        root.addView(buildDevEntry());

        return scroll;
    }

    private View buildHeader() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("MH HealthConnect");
        title.setTextSize(24);
        title.setTextColor(C_TEXT);
        title.getPaint().setFakeBoldText(true);
        box.addView(title);

        TextView sub = new TextView(this);
        sub.setText("小米运动健康 · Health Connect 桥接模块");
        sub.setTextSize(12);
        sub.setTextColor(C_TEXT_SUB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        box.addView(sub, lp);

        return box;
    }

    /** 运行状态卡片 */
private View buildStatusCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(C_PRIMARY);
        dot.setBackground(dotBg);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(8);
        row.addView(dot, dotLp);

        TextView label = new TextView(this);
        label.setText("运行状态");
        label.setTextSize(13);
        label.setTextColor(C_TEXT_SUB);
        // weight=1 撑开，把刷新按钮推到最右边
        row.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // 手动刷新按钮（圆形）
        mBtnRefresh = new TextView(this);
        mBtnRefresh.setText("↻");
        mBtnRefresh.setTextSize(16);
        mBtnRefresh.setTextColor(C_PRIMARY_DEEP);
        mBtnRefresh.setGravity(Gravity.CENTER);
        GradientDrawable refreshBg = new GradientDrawable();
        refreshBg.setShape(GradientDrawable.OVAL);
        refreshBg.setColor(Color.parseColor("#E3F0FF"));
        mBtnRefresh.setBackground(refreshBg);
        mBtnRefresh.setClickable(true);
        LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        row.addView(mBtnRefresh, rfLp);

        mBtnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doManualRefresh();
            }
        });

        card.addView(row);


        mTvStatus = new TextView(this);
        mTvStatus.setTextSize(14);
        mTvStatus.setTextColor(C_TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        card.addView(mTvStatus, lp);

        TextView hint = new TextView(this);
        hint.setText("提示：修改设置后无需重启，进程内会在下一轮自动生效");
        hint.setTextSize(11);
        hint.setTextColor(C_TEXT_SUB);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(8);
        card.addView(hint, lp2);

        // 手动兜底：拉起小米运动健康 :device 进程
        TextView btnRestart = makeButton("重启同步进程", Color.parseColor("#FFF3EC"),
                Color.parseColor("#D97706"));
        btnRestart.setTextSize(13);
        btnRestart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                restartTargetProcess();
            }
        });
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);
        card.addView(btnRestart, brLp);

        return card;
    }

    /** 同步设置卡片 */
    private View buildSyncCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);

        card.addView(sectionTitle("同步设置"));

        // 自动同步开关
        mSwitchEnabled = new Switch(this);
        mSwitchEnabled.setText("自动同步");
        mSwitchEnabled.setTextSize(15);
        mSwitchEnabled.setTextColor(C_TEXT);
        mSwitchEnabled.setChecked(mPrefs.getBoolean(Prefs.KEY_ENABLED, Prefs.DEF_ENABLED));
        mSwitchEnabled.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                mPrefs.edit().putBoolean(Prefs.KEY_ENABLED, v).apply();
                if (mBuilding) {
                    return; // 首次构建时控件未齐，跳过
                }
                applyEnabledState();
                toast(v ? "自动同步已开启" : "自动同步已关闭");
            }
        });
        card.addView(wrapRow(mSwitchEnabled));

        card.addView(divider());

        // 同步间隔
        LinearLayout intervalRow = new LinearLayout(this);
        intervalRow.setOrientation(LinearLayout.HORIZONTAL);
        intervalRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvInterval = new TextView(this);
        tvInterval.setText("同步间隔");
        tvInterval.setTextSize(15);
        tvInterval.setTextColor(C_TEXT);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        intervalRow.addView(tvInterval, tlp);

        mSpinnerInterval = new Spinner(this);
        String[] items = new String[Prefs.INTERVAL_OPTIONS.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = Prefs.INTERVAL_OPTIONS[i] + " 分钟";
        }
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        mSpinnerInterval.setAdapter(ad);

        int cur = mPrefs.getInt(Prefs.KEY_INTERVAL, Prefs.DEF_INTERVAL);
        for (int i = 0; i < Prefs.INTERVAL_OPTIONS.length; i++) {
            if (Prefs.INTERVAL_OPTIONS[i] == cur) {
                mSpinnerInterval.setSelection(i);
                break;
            }
        }
        mSpinnerInterval.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                int min = Prefs.INTERVAL_OPTIONS[pos];
                mPrefs.edit().putInt(Prefs.KEY_INTERVAL, min).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> p) {
            }
        });
        intervalRow.addView(mSpinnerInterval);
        card.addView(wrapRow(intervalRow));

        card.addView(divider());

        // 运动记录开关
        mSwitchReport = new Switch(this);
        mSwitchReport.setText("同步运动记录");
        mSwitchReport.setTextSize(15);
        mSwitchReport.setTextColor(C_TEXT);
        mSwitchReport.setChecked(mPrefs.getBoolean(Prefs.KEY_SYNC_REPORT, Prefs.DEF_SYNC_REPORT));
        mSwitchReport.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                mPrefs.edit().putBoolean(Prefs.KEY_SYNC_REPORT, v).apply();
            }
        });
        card.addView(wrapRow(mSwitchReport));

        return card;
    }

    /** 数据类型卡片 */
    private View buildTypeCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);

        card.addView(sectionTitle("同步哪些数据"));
        card.addView(space(4));

        mSwitchStep = typeSwitch("步数", Prefs.KEY_TYPE_STEP, Prefs.DEF_TYPE_STEP);
        mSwitchHr = typeSwitch("心率", Prefs.KEY_TYPE_HR, Prefs.DEF_TYPE_HR);
        mSwitchSpo2 = typeSwitch("血氧", Prefs.KEY_TYPE_SPO2, Prefs.DEF_TYPE_SPO2);
        mSwitchCalorie = typeSwitch("卡路里", Prefs.KEY_TYPE_CALORIE, Prefs.DEF_TYPE_CALORIE);
        mSwitchSleep = typeSwitch("睡眠", Prefs.KEY_TYPE_SLEEP, Prefs.DEF_TYPE_SLEEP);

        card.addView(wrapRow(mSwitchStep));
        card.addView(divider());
        card.addView(wrapRow(mSwitchHr));
        card.addView(divider());
        card.addView(wrapRow(mSwitchSpo2));
        card.addView(divider());
        card.addView(wrapRow(mSwitchCalorie));
        card.addView(divider());
        card.addView(wrapRow(mSwitchSleep));

        return card;
    }

    private Switch typeSwitch(String name, final String key, boolean def) {
        final Switch sw = new Switch(this);
        sw.setText(name);
        sw.setTextSize(15);
        sw.setTextColor(C_TEXT);
        sw.setChecked(mPrefs.getBoolean(key, def));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton b, boolean v) {
                mPrefs.edit().putBoolean(key, v).apply();
            }
        });
        return sw;
    }

    /** 关于卡片 */
    private View buildAboutCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);

        card.addView(sectionTitle("关于"));

        String[][] rows = {
                {"模块版本", Prefs.VERSION},
                {"支持版本", "小米运动健康 3.59.2"},
                {"工作方式", "Xposed Hook · 国区放行 HC 同步"},
        };
        for (int i = 0; i < rows.length; i++) {
            card.addView(infoRow(rows[i][0], rows[i][1]));
            if (i != rows.length - 1) {
                card.addView(divider());
            }
        }
        return card;
    }

    private View infoRow(String k, String v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        TextView tvK = new TextView(this);
        tvK.setText(k);
        tvK.setTextSize(13);
        tvK.setTextColor(C_TEXT_SUB);
        row.addView(tvK, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvV = new TextView(this);
        tvV.setText(v);
        tvV.setTextSize(13);
        tvV.setTextColor(C_TEXT);
        row.addView(tvV);

        return row;
    }

    /** 检查更新卡片 */
    private View buildUpdateCard() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);
        card.addView(sectionTitle("版本更新"));

        mTvUpdateStatus = new TextView(this);
        mTvUpdateStatus.setText("当前版本 " + Prefs.VERSION);
        mTvUpdateStatus.setTextSize(13);
        mTvUpdateStatus.setTextColor(C_TEXT);
        card.addView(mTvUpdateStatus);

        card.addView(divider());

        // 更新源输入
        TextView lblRepo = new TextView(this);
        lblRepo.setText("更新源（GitHub owner/repo 或完整地址）");
        lblRepo.setTextSize(11);
        lblRepo.setTextColor(C_TEXT_SUB);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(8);
        card.addView(lblRepo, llp);

        mEtRepo = new EditText(this);
        mEtRepo.setText(mPrefs.getString(Prefs.KEY_UPDATE_REPO, UpdateChecker.DEFAULT_REPO));
        mEtRepo.setTextSize(13);
        mEtRepo.setTextColor(C_TEXT);
        mEtRepo.setHint(UpdateChecker.DEFAULT_REPO);
        mEtRepo.setSingleLine(true);
        mEtRepo.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI);
        GradientDrawable etBg = new GradientDrawable();
        etBg.setCornerRadius(dp(10));
        etBg.setColor(Color.parseColor("#F2F8FF"));
        etBg.setStroke(dp(1), Color.parseColor("#D6E8FC"));
        mEtRepo.setBackground(etBg);
        mEtRepo.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(6);
        card.addView(mEtRepo, elp);

        // 按钮行
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);
        card.addView(btnRow, brLp);

        mBtnCheckUpdate = makeButton("检查更新", C_PRIMARY, Color.WHITE);
        mBtnCheckUpdate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doCheckUpdate();
            }
        });
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        b1.rightMargin = dp(8);
        btnRow.addView(mBtnCheckUpdate, b1);

        mBtnOpenRelease = makeButton("打开发布页", Color.parseColor("#E3F0FF"), C_PRIMARY_DEEP);
        mBtnOpenRelease.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String repo = UpdateChecker.normalizeRepo(
                        mEtRepo.getText().toString());
                openUrl("https://github.com/" + repo + "/releases");
            }
        });
        btnRow.addView(mBtnOpenRelease, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        return card;
    }

    private TextView makeButton(String text, int bgColor, int textColor) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTextColor(textColor);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(12), dp(10), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(bgColor);
        b.setBackground(bg);
        b.setClickable(true);
        return b;
    }

    private void doCheckUpdate() {
        String repo = UpdateChecker.normalizeRepo(mEtRepo.getText().toString());
        mPrefs.edit().putString(Prefs.KEY_UPDATE_REPO, repo).apply();

        mBtnCheckUpdate.setEnabled(false);
        mBtnCheckUpdate.setText("检查中…");
        mTvUpdateStatus.setText("正在检查 " + repo + " …");

        UpdateChecker.checkAsync(repo, Prefs.VERSION, new UpdateChecker.Callback() {
            @Override
            public void onResult(UpdateChecker.Result r) {
                if (mBtnCheckUpdate != null) {
                    mBtnCheckUpdate.setEnabled(true);
                    mBtnCheckUpdate.setText("检查更新");
                }
                mPrefs.edit().putLong(Prefs.KEY_LAST_CHECK_UPDATE,
                        System.currentTimeMillis()).apply();
                mLastUpdateResult = r;

                if (r.hasUpdate) {
                    mTvUpdateStatus.setText("发现新版本 " + r.latestVersion
                            + "（当前 " + Prefs.VERSION + "）\n点击下方按钮前往下载");
                    mBtnOpenRelease.setText("去更新 " + r.latestVersion);

                    // 有 APK 附件就直达，否则去发布页
                    final String target = (r.apkUrl != null && !r.apkUrl.isEmpty())
                            ? r.apkUrl : r.releaseUrl;
                    mBtnOpenRelease.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openUrl(target);
                        }
                    });
                } else {
                    mTvUpdateStatus.setText("已是最新版本 " + Prefs.VERSION);
                    mBtnOpenRelease.setText("打开发布页");
                    mBtnOpenRelease.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            openUrl(r.releaseUrl);
                        }
                    });
                }
            }

            @Override
            public void onError(String message) {
                if (mBtnCheckUpdate != null) {
                    mBtnCheckUpdate.setEnabled(true);
                    mBtnCheckUpdate.setText("检查更新");
                }
                mTvUpdateStatus.setText("检查失败：" + message
                        + "\n（如果仓库还没发布 Release，属正常情况）");
            }
        });
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            toast("无法打开链接：" + url);
        }
    }

    /** 开发者页面入口 */
    private View buildDevEntry() {
        TextView btn = new TextView(this);
        btn.setText("开发者信息  ›");
        btn.setTextSize(15);
        btn.setTextColor(C_PRIMARY_DEEP);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(0, dp(16), 0, dp(16));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(Color.parseColor("#E3F0FF"));
        btn.setBackground(bg);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    startActivity(new android.content.Intent(MainActivity.this,
                            DeveloperActivity.class));
                } catch (Throwable t) {
                    toast("打开开发者页面失败：" + t);
                }
            }
        });
        return btn;
    }

    // ==================== 状态刷新 ====================

    private void applyEnabledState() {
        if (mSwitchEnabled == null) {
            return;
        }
        boolean on = mSwitchEnabled.isChecked();

        if (mSpinnerInterval != null) {
            mSpinnerInterval.setEnabled(on);
            mSpinnerInterval.setAlpha(on ? 1f : 0.45f);
        }
        Switch[] others = {mSwitchReport, mSwitchStep, mSwitchHr,
                mSwitchSpo2, mSwitchCalorie, mSwitchSleep};
        for (Switch s : others) {
            if (s != null) {
                s.setEnabled(on);
                s.setAlpha(on ? 1f : 0.45f);
            }
        }

        if (mTvStatus != null) {
            refreshStatus();
        }
    }

    /**
     * 手动刷新：强制重读配置并更新界面。
     *
     * 为什么需要手动按钮：Android 的 cached app freezer 会把后台进程整个挂起，
     * 从最近任务切回来时 onResume 不一定触发（视图还在，只是被冻结过），
     * 界面上就会留着旧时间。点一下强制重读最稳妥。
     */
    private void doManualRefresh() {
        mManualRefreshAnimUntil = System.currentTimeMillis() + 600L;
        if (mBtnRefresh != null) {
            mBtnRefresh.setText("↻");
            mBtnRefresh.setTextColor(Color.WHITE);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(C_PRIMARY);
            mBtnRefresh.setBackground(bg);
        }
        // 立即重读一次
        refreshStatus();
        if (mTvUpdateStatus != null) {
            mTvUpdateStatus.setText("当前版本 " + Prefs.VERSION);
        }
        // 600ms 后恢复原样式
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                restoreRefreshButton();
            }
        }, 600L);
    }

    private void restoreRefreshButton() {
        if (mBtnRefresh == null) {
            return;
        }
        if (System.currentTimeMillis() < mManualRefreshAnimUntil) {
            return;
        }
        mBtnRefresh.setTextColor(C_PRIMARY_DEEP);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor("#E3F0FF"));
        mBtnRefresh.setBackground(bg);
    }

    private void refreshStatus() {
        if (mTvStatus == null) {
            return;
        }
        boolean on = mPrefs.getBoolean(Prefs.KEY_ENABLED, Prefs.DEF_ENABLED);
        int min = mPrefs.getInt(Prefs.KEY_INTERVAL, Prefs.DEF_INTERVAL);
        long last = readLastSyncFromProvider();

        StringBuilder sb = new StringBuilder();
        sb.append(on ? "自动同步运行中" : "自动同步已停用");
        sb.append(" · 每 ").append(min).append(" 分钟");
        if (last > 0) {
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault());
            sb.append("\n上次同步：").append(f.format(new Date(last)));

            // 判断是否需要提醒：间隔的 2 倍 + 1 分钟仍未更新，说明可能停了
            long ageMin = (System.currentTimeMillis() - last) / 60000L;
            long threshold = min * 2L + 1L;
            if (on && ageMin > threshold) {
                sb.append("\n⚠ 已 ").append(ageMin).append(" 分钟未同步");
                sb.append("\n小米运动健康的 :device 进程可能已被系统回收");
                sb.append("\n点下方「重启进程」可恢复");
            }
        } else {
            sb.append("\n上次同步：暂无记录（打开小米运动健康后生效）");
        }

        // 显示本界面的读取时刻，方便判断界面数据是否新鲜
        SimpleDateFormat ff = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        sb.append("\n界面数据取自 ").append(ff.format(new Date()));

        mTvStatus.setText(sb.toString());

        // 定时刷新上次同步时间
        mHandler.removeCallbacksAndMessages(null);
        if (mRefreshing) {
            mHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    refreshStatus();
                }
            }, 3000);
        }
    }

    /**
     * 主动拉起小米运动健康的 :device 进程。
     *
     * 背景：定时器跑在 com.mi.health:device 进程里，进程被系统回收后定时器就没了。
     * 正常情况下手环蓝牙服务会自动把它拉起来，但某些机型/省电策略下不会。
     * 这里提供一个手动兜底：发一个隐式广播或直接 startService 触发 App 初始化。
     *
     * 注意：不能直接 am start-service，需要走 App 自己声明的入口。
     * 退而求其次的做法是打开一次主界面 —— 用户点一下，等同于"打开 App 一次"。
     */
    private void restartTargetProcess() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("com.mi.health");
            if (i == null) {
                toast("找不到小米运动健康");
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(i);
            toast("已拉起小米运动健康，:device 进程将随之启动");
        } catch (Throwable t) {
            toast("拉起失败：" + t);
        }
    }

    /**
     * 读上次同步时间。
     *
     * 优先走内存里的 SharedPreferences（同进程写入后立即可见），
     * 其次走 Provider，最后回退到直接读 XML —— 因为 hook 端在
     * Provider 不可用时会直接改写 XML 文件，这里的 SharedPreferences
     * 对象可能还缓存着旧值，所以文件时间更新则以文件为准。
     */
    private long readLastSyncFromProvider() {
        long fromPref = mPrefs.getLong(Prefs.KEY_LAST_SYNC, 0L);
        long fromFile = readLastSyncFromFile();

        // 取更新的那个
        long best = Math.max(fromPref, fromFile);
        if (best > fromPref) {
            mPrefs.edit().putLong(Prefs.KEY_LAST_SYNC, best).apply();
        }
        return best;
    }

    /** 直接解析 SharedPreferences XML，绕过进程内缓存 */
    private long readLastSyncFromFile() {
        java.io.File f = new java.io.File(getFilesDir().getParentFile(),
                "shared_prefs/" + Prefs.PREF_NAME + ".xml");
        if (!f.exists()) {
            return 0L;
        }
        java.io.BufferedReader br = null;
        try {
            br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.contains("name=\"" + Prefs.KEY_LAST_SYNC + "\"")) {
                    continue;
                }
                int valIdx = line.indexOf("value=\"");
                if (valIdx < 0) {
                    continue;
                }
                int valEnd = line.indexOf('"', valIdx + 7);
                if (valEnd < 0) {
                    continue;
                }
                try {
                    return Long.parseLong(line.substring(valIdx + 7, valEnd));
                } catch (Throwable ignored) {
                    return 0L;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return 0L;
    }

    @Override
    protected void onResume() {
        super.onResume();
        mRefreshing = true;
        if (mTvStatus != null) {
            refreshStatus();
        }
    }

    /**
     * 窗口获得焦点时刷新。
     *
     * 这是应对 cached app freezer 的关键：进程被冻结后从最近任务切回来，
     * 系统可能不会走完整的 onResume 流程（Activity 栈没变），
     * 但窗口焦点变化一定会触发。在这里补一次刷新，界面就不会留旧值。
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            mRefreshing = true;
            if (mTvStatus != null) {
                refreshStatus();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 进程被系统冻结/切后台时停止轮询，避免无意义的 Handler 唤醒
        mRefreshing = false;
        mHandler.removeCallbacksAndMessages(null);
    }

    // ==================== UI 小工具 ====================

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(C_CARD);
        c.setBackground(bg);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView sectionTitle(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(13);
        tv.setTextColor(C_PRIMARY_DEEP);
        tv.getPaint().setFakeBoldText(true);
        tv.setPadding(0, 0, 0, dp(8));
        return tv;
    }

    private View wrapRow(View v) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(v, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(C_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(2);
        v.setLayoutParams(lp);
        return v;
    }

    private View space(int dp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(dp)));
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}