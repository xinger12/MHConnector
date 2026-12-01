package com.operit.mhconnector;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 更新检查器：查询 GitHub Releases 最新版本，和本地版本比较。
 *
 * ============ 设计说明 ============
 * 更新源直接用 GitHub 项目地址，不写死任何第三方服务器：
 *   repo 形如 "xinger12/MHConnector" → 请求
 *   https://api.github.com/repos/{repo}/releases/latest
 *
 * 用户可以在设置里换成自己的 fork，只要仍是 GitHub owner/repo 形式即可。
 * 支持直接粘贴完整 URL（https://github.com/owner/repo），会自动解析。
 *
 * 版本比较：解析 tag 里的数字段（v1.1.0 / 1.1.0 / v1.1 都能处理），逐段比较。
 * 所有网络操作都在后台线程，结果回主线程。
 */
public class UpdateChecker {

    public interface Callback {
        /** 检查成功：返回最新版本、下载页、更新说明 */
        void onResult(Result r);

        /** 检查失败（无网络 / 仓库不存在 / 没有 release 等） */
        void onError(String message);
    }

    public static class Result {
        public String latestVersion = "";
        public String currentVersion = "";
        public String releaseUrl = "";
        public String changelog = "";
        public String apkUrl = "";
        public boolean hasUpdate = false;
    }

    /** 内置默认仓库，用户可在设置里改 */
    public static final String DEFAULT_REPO = "xinger12/MHConnector";

    /**
     * 把用户输入规范化成 owner/repo。
     * 支持：xinger12/MHConnector、https://github.com/xinger12/MHConnector、
     *      https://github.com/xinger12/MHConnector.git、
     *      git@github.com:xinger12/MHConnector.git
     */
    public static String normalizeRepo(String input) {
        if (input == null) {
            return DEFAULT_REPO;
        }
        String s = input.trim();
        if (s.isEmpty()) {
            return DEFAULT_REPO;
        }
        // 去协议
        s = s.replace("https://", "").replace("http://", "");
        // git@github.com:owner/repo.git
        if (s.startsWith("git@github.com:")) {
            s = s.substring("git@github.com:".length());
        }
        // 去域名前缀
        if (s.startsWith("github.com/")) {
            s = s.substring("github.com/".length());
        }
        if (s.startsWith("www.github.com/")) {
            s = s.substring("www.github.com/".length());
        }
        // 去掉尾部 .git、斜杠、查询串
        if (s.endsWith(".git")) {
            s = s.substring(0, s.length() - 4);
        }
        int q = s.indexOf('?');
        if (q > 0) {
            s = s.substring(0, q);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        // 只保留前两段 owner/repo
        String[] parts = s.split("/");
        if (parts.length >= 2) {
            return parts[0] + "/" + parts[1];
        }
        return DEFAULT_REPO;
    }

    /** 异步检查更新 */
    public static void checkAsync(final String repoInput, final String currentVersion,
                                  final Callback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Result r = doCheck(normalizeRepo(repoInput), currentVersion);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onResult(r);
                        }
                    });
                } catch (final Throwable t) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            cb.onError(t.getMessage() == null ? t.toString() : t.getMessage());
                        }
                    });
                }
            }
        }, "MHConnector-UpdateCheck").start();
    }

    private static Result doCheck(String repo, String currentVersion) throws Exception {
        // 请求 GitHub 原始 JSON，避免依赖 Gson/Jackson
        String api = "https://api.github.com/repos/" + repo + "/releases/latest";
        String body = httpGet(api);

        JSONObject o = new JSONObject(body);
        Result r = new Result();
        r.currentVersion = currentVersion;
        r.latestVersion = o.optString("tag_name", "").trim();
        r.releaseUrl = o.optString("html_url", "https://github.com/" + repo + "/releases");
        r.changelog = o.optString("body", "");

        // 找 apk 附件
        JSONArray assets = o.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                String name = a.optString("name", "");
                if (name.toLowerCase().endsWith(".apk")) {
                    r.apkUrl = a.optString("browser_download_url", "");
                    break;
                }
            }
        }

        r.hasUpdate = compareVersion(r.latestVersion, currentVersion) > 0;
        return r;
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "MHConnector-Android");

            int code = conn.getResponseCode();
            if (code == 404) {
                throw new Exception("仓库不存在或还没有发布 Release");
            }
            if (code == 403) {
                throw new Exception("GitHub API 请求过于频繁，请稍后再试");
            }
            if (code != 200) {
                throw new Exception("GitHub 返回 HTTP " + code);
            }

            InputStream in = conn.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            br.close();
            return sb.toString();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * 版本比较：只比数字段。
     * "v1.2.0" vs "1.1.9" → 1
     * "1.0"   vs "1.0.0" → 0
     */
    public static int compareVersion(String a, String b) {
        int[] pa = parseNums(a);
        int[] pb = parseNums(b);
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) {
                return va > vb ? 1 : -1;
            }
        }
        return 0;
    }

    private static int[] parseNums(String s) {
        if (s == null) {
            return new int[0];
        }
        String digits = s.replaceAll("[^0-9.]", " ");
        String[] parts = digits.trim().split("\\s+");
        String best = "";
        for (String p : parts) {
            if (p.replace(".", "").length() > best.replace(".", "").length()) {
                best = p;
            }
        }
        if (best.isEmpty()) {
            return new int[0];
        }
        String[] seg = best.split("\\.");
        int[] out = new int[seg.length];
        for (int i = 0; i < seg.length; i++) {
            try {
                out[i] = Integer.parseInt(seg[i]);
            } catch (Throwable t) {
                out[i] = 0;
            }
        }
        return out;
    }

    private UpdateChecker() {
    }
}