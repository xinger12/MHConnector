package com.operit.mhconnector;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 开发者 / 关于页面。
 * 纯原生 View 构建，浅蓝主题。
 */
public class DeveloperActivity extends Activity {

    private static final int C_BG_TOP = Color.parseColor("#EAF4FF");
    private static final int C_BG_BOTTOM = Color.parseColor("#F7FBFF");
    private static final int C_CARD = Color.WHITE;
    private static final int C_PRIMARY = Color.parseColor("#4A9EFF");
    private static final int C_PRIMARY_DEEP = Color.parseColor("#2C7BE5");
    private static final int C_TEXT = Color.parseColor("#2B3A4A");
    private static final int C_TEXT_SUB = Color.parseColor("#7A8DA1");
    private static final int C_DIVIDER = Color.parseColor("#E8F0F8");
    private static final int C_LINK_BG = Color.parseColor("#E3F0FF");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 21) {
            Window w = getWindow();
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(C_BG_TOP);
            w.setNavigationBarColor(C_BG_BOTTOM);
        }

        setContentView(buildRoot());
    }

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

        // 顶部返回
        TextView back = new TextView(this);
        back.setText("‹  返回");
        back.setTextSize(15);
        back.setTextColor(C_PRIMARY_DEEP);
        back.setPadding(0, 0, 0, dp(16));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        root.addView(back);

        // 头像 + 名字
        root.addView(buildProfile());
        root.addView(space(16));

        // 联系方式 / 主页
        root.addView(buildLinks());
        root.addView(space(14));

        // 项目信息
        root.addView(buildProject());
        root.addView(space(20));

        TextView footer = new TextView(this);
        footer.setText("感谢使用 · 由 " + Prefs.DEV_NAME + " 开发维护");
        footer.setTextSize(11);
        footer.setTextColor(C_TEXT_SUB);
        footer.setGravity(Gravity.CENTER);
        root.addView(footer);

        return scroll;
    }

    private View buildProfile() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);

        // 圆形头像占位（首字母）
        TextView avatar = new TextView(this);
        avatar.setText("新");
        avatar.setTextSize(34);
        avatar.setTextColor(Color.WHITE);
        avatar.setGravity(Gravity.CENTER);
        GradientDrawable av = new GradientDrawable();
        av.setShape(GradientDrawable.OVAL);
        av.setColors(new int[]{Color.parseColor("#6FB4FF"), Color.parseColor("#2C7BE5")});
        av.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        av.setOrientation(GradientDrawable.Orientation.TL_BR);
        avatar.setBackground(av);
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(76), dp(76));
        avLp.topMargin = dp(8);
        card.addView(avatar, avLp);

        TextView name = new TextView(this);
        name.setText(Prefs.DEV_NAME);
        name.setTextSize(21);
        name.setTextColor(C_TEXT);
        name.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = dp(12);
        card.addView(name, nLp);

        TextView role = new TextView(this);
        role.setText("开发者 / 维护者");
        role.setTextSize(12);
        role.setTextColor(C_TEXT_SUB);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(5);
        rLp.bottomMargin = dp(8);
        card.addView(role, rLp);

        return card;
    }

    private View buildLinks() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);
        card.addView(sectionTitle("联系方式 & 主页"));

        card.addView(linkRow("个人博客", Prefs.DEV_BLOG, "https://" + Prefs.DEV_BLOG));
        card.addView(divider());
        card.addView(linkRow("个人主页", Prefs.DEV_HOME, "https://" + Prefs.DEV_HOME));
        card.addView(divider());
        card.addView(linkRow("项目仓库", "GitHub · MHConnector", Prefs.DEV_REPO_URL));
        card.addView(divider());
        card.addView(linkRow("GitHub 主页", "xinger12", Prefs.DEV_GITHUB));

        return card;
    }

    private View linkRow(String title, String value, final String url) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        LinearLayout textBox = new LinearLayout(this);
        textBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(textBox, tlp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(C_TEXT);
        textBox.addView(t);

        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(12);
        v.setTextColor(C_PRIMARY);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(3);
        textBox.addView(v, vlp);

        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextSize(20);
        arrow.setTextColor(C_TEXT_SUB);
        row.addView(arrow);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                openUrl(url);
            }
        });
        return row;
    }

    private View buildProject() {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);
        card.addView(sectionTitle("关于本项目"));

        TextView desc = new TextView(this);
        desc.setText("为小米运动健康（中国区）补回 Health Connect 数据同步能力的 Xposed 模块。"
                + "在保持中国区、不影响手环连接的前提下，放行 HC 同步链路并支持自动周期同步。");
        desc.setTextSize(13);
        desc.setTextColor(C_TEXT);
        desc.setLineSpacing(dp(4), 1f);
        card.addView(desc);

        card.addView(divider());

        String[][] rows = {
                {"模块版本", Prefs.VERSION},
                {"目标应用", "com.mi.health 3.59.2"},
                {"运行环境", "LSPosed / Xposed API 82+"},
                {"最低系统", "Android 5.0 (API 21)"},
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

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开链接：" + url, Toast.LENGTH_SHORT).show();
        }
    }

    // ==================== UI 小工具 ====================

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(C_CARD);
        c.setBackground(bg);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return c;
    }

    private TextView sectionTitle(String s) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(13);
        tv.setTextColor(C_PRIMARY_DEEP);
        tv.getPaint().setFakeBoldText(true);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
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

    private View space(int d) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(d)));
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}