package com.xiaohuang.watercam;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 在线更新检测（个人 NAS 更新源优先 + GitHub Releases 兜底）：
 * 1. 并行请求所有更新源，取版本号最高者；版本相同时按源顺序优先 NAS；
 * 2. 清单兼容两种格式：NAS 简洁 version.json 与 GitHub releases/latest；
 * 3. 下载 APK 后按清单内联 sha256 / SHA256SUMS.txt 校验完整性。
 *
 * 所有网络方法均应在后台线程调用，失败返回 null / 错误信息，不抛给调用方。
 */
public final class UpdateChecker {

    private static final String REPO = "hswzj/shiyao-watercam";
    private static final String GITHUB_LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    /** 个人 NAS 更新源：外网域名（5G/外网可达） */
    private static final String NAS_WAN = "http://wzj423.wicp.net:8088/shiyao-camera/version.json";
    /** 个人 NAS 更新源：局域网直连（同 Wi-Fi 下无需路由器 NAT 回流） */
    private static final String NAS_LAN = "http://192.168.1.250:8088/shiyao-camera/version.json";

    private static final int CONNECT_TIMEOUT = 4000;
    private static final int READ_TIMEOUT = 7000;
    /** 多源并行检查的总等待上限 */
    private static final long CHECK_WAIT_MS = 8000L;

    /** 在线版本信息 */
    public static class Release {
        /** 标签，如 v12.6 */
        public String tag = "";
        /** 纯版本号，如 12.6 */
        public String version = "";
        /** 更新日志（已去掉 changelog 链接行与 markdown 粗体符号） */
        public String notes = "";
        /** 发布时间 ISO 字符串 */
        public String publishedAt = "";
        /** 下载 APK 的直链 */
        public String apkUrl = "";
        /** APK 文件名 */
        public String apkName = "";
        /** APK 字节数（清单未提供时 0） */
        public long apkSize = 0;
        /** 清单内联 SHA256（无则空串） */
        public String sha256 = "";
        /** SHA256SUMS.txt 地址（无则空串） */
        public String shaUrl = "";
        /** 命中的更新源名称（仅内部排序用，不展示给用户） */
        public String source = "";
    }

    /** 需要并行查询的更新源 */
    private static class Source {
        final String label;
        final String url;
        final boolean github;

        Source(String label, String url, boolean github) {
            this.label = label;
            this.url = url;
            this.github = github;
        }
    }

    private UpdateChecker() {
    }

    /** 并行查询 NAS（外网域名、局域网）与 GitHub，取版本最高者；全部失败返回 null */
    public static Release fetchLatest() {
        final List<Source> sources = new ArrayList<Source>();
        sources.add(new Source("NAS", NAS_WAN, false));
        sources.add(new Source("NAS-LAN", NAS_LAN, false));
        sources.add(new Source("GitHub", GITHUB_LATEST, true));

        final Release[] results = new Release[sources.size()];
        ExecutorService pool = Executors.newFixedThreadPool(sources.size());
        for (int i = 0; i < sources.size(); i++) {
            final int idx = i;
            final Source src = sources.get(i);
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        String body = httpGetText(src.url,
                                src.github ? "application/vnd.github+json" : "application/json");
                        results[idx] = parse(body, src.url, src.label);
                    } catch (Throwable ignored) {
                        results[idx] = null;
                    }
                }
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(CHECK_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        pool.shutdownNow();

        Release best = null;
        for (Release candidate : results) {
            if (candidate == null || candidate.version.isEmpty() || candidate.apkUrl.isEmpty()) continue;
            // 版本相同时保留靠前的源：NAS 外网域名 > NAS 内网 > GitHub
            if (best == null || compareVersion(candidate.version, best.version) > 0) best = candidate;
        }
        return best;
    }

    /**
     * 下载 APK 并校验完整性；成功返回 null，失败返回给用户看的原因。
     * 先按清单内联 sha256 校验，缺失时再拉取 SHA256SUMS.txt 匹配文件名。
     */
    public static String downloadApk(Release rel, File dest) {
        if (rel == null || rel.apkUrl.isEmpty()) return "更新清单无效";
        File tmp = new File(dest.getParentFile(), dest.getName() + ".part");
        HttpURLConnection conn = null;
        try {
            if (dest.getParentFile() != null && !dest.getParentFile().exists()) {
                dest.getParentFile().mkdirs();
            }
            conn = (HttpURLConnection) new URL(rel.apkUrl).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT + 3000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "WaterCam-Update/1.0");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) return "下载失败（HTTP " + status + "）";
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
            conn.disconnect();
            conn = null;

            if (rel.apkSize > 0 && total != rel.apkSize) {
                tmp.delete();
                return "下载不完整（" + total + "/" + rel.apkSize + " 字节）";
            }
            if (total < 1024) {
                tmp.delete();
                return "安装包内容异常";
            }

            // SHA256 校验：内联值优先，其次 SHA256SUMS.txt
            String expected = rel.sha256;
            if (expected.isEmpty() && !rel.shaUrl.isEmpty()) {
                try {
                    expected = parseSha256(httpGetText(rel.shaUrl, "text/plain"), rel.apkName);
                } catch (Throwable ignored) {
                }
            }
            if (!expected.isEmpty()) {
                String actual = sha256Of(tmp);
                if (!expected.equalsIgnoreCase(actual)) {
                    tmp.delete();
                    return "SHA256 校验失败，安装包已丢弃";
                }
            }

            if (dest.exists() && !dest.delete()) return "无法写入更新包";
            return tmp.renameTo(dest) ? null : "更新包保存失败";
        } catch (Throwable t) {
            try {
                tmp.delete();
            } catch (Throwable ignored) {
            }
            return "下载失败，请检查网络后重试";
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String httpGetText(String url, String accept) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT);
        conn.setReadTimeout(READ_TIMEOUT);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", accept);
        conn.setRequestProperty("User-Agent", "WaterCam-Update/1.0");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            reader.close();
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    /** 兼容 GitHub release JSON 与 NAS 简洁 version.json 两种清单 */
    private static Release parse(String body, String baseUrl, String label) throws Exception {
        JSONObject root = new JSONObject(body);
        Release r = new Release();
        r.source = label;

        JSONArray assets = root.optJSONArray("assets");
        if (assets != null) {
            // GitHub releases/latest
            r.tag = opt(root, "tag_name");
            r.version = r.tag.replaceFirst("^[vV]", "").trim();
            r.publishedAt = opt(root, "published_at");
            r.notes = cleanNotes(opt(root, "body"));
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = opt(a, "name");
                String url = resolveUrl(baseUrl, opt(a, "browser_download_url"));
                if (name.toLowerCase().endsWith(".apk")) {
                    r.apkUrl = url;
                    r.apkName = name;
                    r.apkSize = a.optLong("size", 0);
                } else if (name.equalsIgnoreCase("SHA256SUMS.txt")) {
                    r.shaUrl = url;
                }
            }
        } else {
            // NAS 简洁 version.json：version / tag / published_at / note / apk / size / sha256 / sha_file
            r.version = opt(root, "version").trim();
            r.tag = opt(root, "tag").trim();
            if (r.version.isEmpty()) r.version = r.tag.replaceFirst("^[vV]", "").trim();
            if (r.tag.isEmpty()) r.tag = "v" + r.version;
            r.publishedAt = opt(root, "published_at");
            r.notes = cleanNotes(opt(root, "note"));
            String apkRef = opt(root, "apk");
            if (!apkRef.isEmpty()) {
                r.apkUrl = resolveUrl(baseUrl, apkRef);
                r.apkName = fileNameOf(r.apkUrl);
                r.apkSize = root.optLong("size", 0);
            }
            String sha = opt(root, "sha256").trim().toLowerCase();
            if (sha.matches("[0-9a-f]{64}")) r.sha256 = sha;
            String shaRef = opt(root, "sha_file");
            if (!shaRef.isEmpty()) r.shaUrl = resolveUrl(baseUrl, shaRef);
        }

        if (r.version.isEmpty() || r.apkUrl.isEmpty()) return null;
        if (r.apkName.isEmpty()) r.apkName = fileNameOf(r.apkUrl);
        return r;
    }

    private static String resolveUrl(String base, String ref) {
        if (ref == null || ref.isEmpty()) return "";
        try {
            return new URL(new URL(base), ref).toString();
        } catch (Throwable t) {
            return ref;
        }
    }

    private static String fileNameOf(String url) {
        try {
            String path = new URL(url).getPath();
            int idx = path.lastIndexOf('/');
            return idx >= 0 ? path.substring(idx + 1) : path;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String parseSha256(String sums, String apkName) {
        if (sums == null || apkName == null || apkName.isEmpty()) return "";
        for (String line : sums.split("\\r?\\n")) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length >= 2 && parts[1].equals(apkName) && parts[0].matches("(?i)[0-9a-f]{64}")) {
                return parts[0];
            }
        }
        return "";
    }

    private static String sha256Of(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        FileInputStream in = new FileInputStream(file);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) digest.update(buf, 0, n);
        } finally {
            in.close();
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format("%02x", b & 0xff));
        return hex.toString();
    }

    private static String opt(JSONObject o, String key) {
        try {
            return o.isNull(key) ? "" : o.getString(key);
        } catch (Throwable t) {
            return "";
        }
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

    /** 从 "v12.6" / "12.6.0" 中提取数字段，遇到非数字后缀即停止 */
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
