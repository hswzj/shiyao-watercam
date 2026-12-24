package com.xiaohuang.watercam;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 从 GitHub Releases 检查新版本（仅用 Android 自带 org.json，无第三方依赖）。
 * 应在后台线程调用 fetchLatest()，不要在主线程访问网络。
 */
public final class UpdateChecker {

    public static final String API_URL =
            "https://api.github.com/repos/hswzj/shiyao-watercam/releases/latest";

    /** 在线版本信息 */
    public static class Release {
        /** 标签，如 v12.1 */
        public String tag = "";
        /** 纯版本号，如 12.1 */
        public String version = "";
        /** 更新日志（Release 正文，已去掉 changelog 链接行） */
        public String notes = "";
        /** 发布时间 ISO 字符串 */
        public String publishedAt = "";
        /** Release 中 APK 的直链 */
        public String apkUrl = "";
        /** APK 字节数 */
        public long apkSize = 0;
    }

    private UpdateChecker() {
    }

    /** 后台线程调用；网络异常或数据无效时返回 null（静默失败，不打扰相机） */
    public static Release fetchLatest() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(API_URL).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "WaterCam-Update/1.0");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            reader.close();
            return parse(sb.toString());
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 后台线程调用：自下载 APK 到指定文件，成功返回 true，避免依赖系统 DownloadManager 状态机 */
    public static boolean downloadApk(String url, File dest) {
        HttpURLConnection conn = null;
        File tmp = new File(dest.getParentFile(), "update.apk.part");
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "WaterCam-Update/1.0");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return false;
            }
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            out.close();
            in.close();
            if (total < 1024) return false;
            if (dest.exists() && !dest.delete()) return false;
            return tmp.renameTo(dest);
        } catch (Throwable ignored) {
            tmp.delete();
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static Release parse(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        Release r = new Release();
        r.tag = o.optString("tag_name", "").trim();
        r.version = r.tag.replaceFirst("^[vV]", "").trim();
        r.publishedAt = o.optString("published_at", "");
        r.notes = cleanNotes(o.optString("body", ""));

        JSONArray assets = o.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                if (name.toLowerCase().endsWith(".apk")) {
                    r.apkUrl = a.optString("browser_download_url", "");
                    r.apkSize = a.optLong("size", 0);
                    break;
                }
            }
        }
        if (r.version.isEmpty() || r.apkUrl.isEmpty()) return null;
        return r;
    }

    /** 清理更新日志：去掉自动生成的 changelog 链接行与 markdown 粗体符号 */
    private static String cleanNotes(String body) {
        if (body == null) return "";
        StringBuilder out = new StringBuilder();
        String[] lines = body.split("\\r?\\n");
        for (String line : lines) {
            String s = line.trim();
            if (s.isEmpty()) continue;
            if (s.startsWith("**Full Changelog**") || s.startsWith("Full Changelog")) continue;
            s = s.replace("**", "");
            out.append(s).append('\n');
        }
        return out.toString().trim();
    }

    /** 语义版本比较：remote > current 返回 1，相等返回 0，更低返回 -1 */
    public static int compareVersion(String remote, String current) {
        int[] a = parts(remote);
        int[] b = parts(current);
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    /** 从 "v12.1" / "12.1.0" 中提取数字段，遇到非数字后缀即停止 */
    private static int[] parts(String v) {
        if (v == null) return new int[0];
        String s = v.replaceFirst("^[vV]", "").trim();
        StringBuilder clean = new StringBuilder();
        boolean lastDot = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                clean.append(c);
                lastDot = false;
            } else if (c == '.' && !lastDot) {
                clean.append('.');
                lastDot = true;
            } else {
                break;
            }
        }
        if (clean.length() == 0) return new int[0];
        String[] ps = clean.toString().split("\\.");
        int[] res = new int[ps.length];
        for (int i = 0; i < ps.length; i++) {
            try {
                res[i] = Integer.parseInt(ps[i]);
            } catch (Throwable ignored) {
                res[i] = 0;
            }
        }
        return res;
    }
}
