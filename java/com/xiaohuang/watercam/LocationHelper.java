package com.xiaohuang.watercam;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 定位 + 逆地理 + 天气。
 * 定位用系统 LocationManager；地址先用系统 Geocoder，失败再走 BigDataCloud；
 * 天气用 Open-Meteo（免费、不用申请 key）。
 */
public class LocationHelper {

    private static final String TAG = "WatermarkCam";

    public interface Listener {
        void onUpdated();
    }

    public volatile double lat = 0;
    public volatile double lon = 0;
    public volatile boolean hasFix = false;
    public volatile String address = "";
    /** 地址附近的公司/厂区/单位名，单独存，水印按"…路x号 + 公司名 + 附近"拼 */
    public volatile String poi = "";
    public volatile String weather = "";

    /** 上次成功取到天气的时间；失败时用它安排重试 */
    private long lastWeatherMs = 0;
    private int weatherFails = 0;
    private boolean weatherInFlight = false;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler bg;
    private Listener listener;
    private boolean running = false;
    private LocationManager lm;
    private LocationListener locListener;

    public LocationHelper(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private Handler bg() {
        if (bg == null) {
            thread = new HandlerThread("loc-bg");
            thread.start();
            bg = new Handler(thread.getLooper());
        }
        return bg;
    }

    private boolean hasPermission() {
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    public void start(Listener l) {
        listener = l;
        if (!hasPermission()) return;
        if (running) {
            notifyUpdate();
            return;
        }
        running = true;
        try {
            lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return;

            // 先用最近的缓存位置，界面马上有数
            Location last = null;
            String[] providers = {LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
            for (String p : providers) {
                try {
                    if (!lm.isProviderEnabled(p)) continue;
                    Location l1 = lm.getLastKnownLocation(p);
                    if (l1 != null && (last == null || l1.getTime() > last.getTime())) last = l1;
                } catch (Throwable ignored) {
                }
            }
            // 系统缓存可能是几小时前的位置，太旧就不要，等新的
            if (last != null && System.currentTimeMillis() - last.getTime() < 3 * 60 * 1000L) {
                applyLocation(last);
            }

            locListener = new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    applyLocation(location);
                    stopUpdates();
                }

                @Override
                public void onStatusChanged(String provider, int status, Bundle extras) {
                }

                @Override
                public void onProviderEnabled(String provider) {
                }

                @Override
                public void onProviderDisabled(String provider) {
                }
            };

            try {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 0, 0, locListener, Looper.getMainLooper());
            } catch (Throwable ignored) {
            }
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0, 0, locListener, Looper.getMainLooper());
            } catch (Throwable ignored) {
            }

            // 12 秒还没拿到点就收工，用缓存位置
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    stopUpdates();
                }
            }, 12000);
        } catch (Throwable ignored) {
        }
    }

    private void stopUpdates() {
        try {
            if (lm != null && locListener != null) lm.removeUpdates(locListener);
        } catch (Throwable ignored) {
        }
        locListener = null;
    }

    private void applyLocation(Location l) {
        if (l == null) return;
        double la = l.getLatitude();
        double lo = l.getLongitude();
        if (la == 0 && lo == 0) return;

        boolean moved = !hasFix;
        if (hasFix) {
            float[] dist = new float[1];
            Location.distanceBetween(lat, lon, la, lo, dist);
            moved = dist[0] > 120f;          // 走出 120 米以内不折腾
        }
        lat = la;
        lon = lo;
        hasFix = true;
        notifyUpdate();

        // 天气和地址解耦：位置没动也要按时间刷新天气（天气会变，跟人走没走无关）
        refreshWeatherIfNeeded();

        if (!moved && address.length() > 0) return;   // 地址仍按位移取，省流量

        final double flat = la, flon = lo;
        bg().post(new Runnable() {
            @Override
            public void run() {
                final String addr = resolveAddress(flat, flon);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (addr != null && addr.length() > 0) address = addr;
                        notifyUpdate();
                    }
                });
            }
        });
    }

    /** 需要时取天气：没有天气、或距上次成功超过 10 分钟 */
    private void refreshWeatherIfNeeded() {
        if (!hasFix) return;
        long age = System.currentTimeMillis() - lastWeatherMs;
        if (weather.length() > 0 && age < 10 * 60 * 1000L) return;
        // 天气还空着、且当前没有请求在飞：重开一轮退避，别让 6 次失败后彻底摆烂
        if (weather.length() == 0 && !weatherInFlight) weatherFails = 0;
        fetchWeatherAsync(lat, lon);
    }

    /** 后台取天气（主接口失败自动切备用），失败按次数退避重试 */
    private void fetchWeatherAsync(final double la, final double lo) {
        if (weatherInFlight) return;   // 已有一个在飞，别堆叠请求
        weatherInFlight = true;
        bg().post(new Runnable() {
            @Override
            public void run() {
                final String w = fetchWeather(la, lo);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (w != null && w.length() > 0) {
                            weather = w;
                            lastWeatherMs = System.currentTimeMillis();
                            weatherFails = 0;
                            weatherInFlight = false;
                            notifyUpdate();
                        } else if (weatherFails < 6) {
                            // 一次失败不再永久空着：5s、10s、20s… 逐次拉长重试
                            weatherFails++;
                            long delay = Math.min(5 * 60 * 1000L, 5000L << (weatherFails - 1));
                            weatherInFlight = false;   // 放行，延时后由下面重新占上
                            main.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    fetchWeatherAsync(la, lo);
                                }
                            }, delay);
                        } else {
                            weatherInFlight = false;   // 彻底放弃这一轮，等下次定位/手动刷新
                        }
                    }
                });
            }
        });
    }

    /** 定时刷新：重新取一次位置，同时按节流检查天气，不阻塞界面 */
    public void refreshNow() {
        if (!hasPermission()) return;
        if (hasFix) refreshWeatherIfNeeded();   // 位置没动也能补天气
        stopUpdates();
        running = false;
        start(listener);
    }

    /** 手动触发一次刷新（比如从后台回来）；强制重取天气，不受 10 分钟节流限制 */
    public void refresh() {
        if (hasFix) {
            weatherFails = 0;
            lastWeatherMs = 0;
            fetchWeatherAsync(lat, lon);
        } else {
            running = false;
            start(listener);
        }
    }

    private void notifyUpdate() {
        final Listener l = listener;
        if (l != null) main.post(new Runnable() {
            @Override
            public void run() {
                l.onUpdated();
            }
        });
    }

    // ---------------- 逆地理 ----------------

    private String resolveAddress(double la, double lo) {
        poi = "";
        String s = systemGeocode(la, lo);
        if (s != null && s.length() > 1) return s;
        poi = "";
        s = onlineGeocode(la, lo);
        if (s != null && s.length() > 1) return s;
        return "";
    }

    private String systemGeocode(double la, double lo) {
        try {
            if (!Geocoder.isPresent()) return null;
            Geocoder gc = new Geocoder(ctx, Locale.CHINA);
            // 多取几条，从中挑信息最全的一条
            List<Address> list = gc.getFromLocation(la, lo, 5);
            if (list == null || list.isEmpty()) return null;

            // 地址主体只拼：市 + 县（区）+ 路 + 门牌号（按用户要求去掉省级和镇/街道）。
            // 公司/厂区名单独提取到 poi，由水印统一拼成"…路x号 + 公司名 + 附近"。
            String best = "";
            String bestPoi = "";
            for (Address a : list) {
                StringBuilder base = new StringBuilder();
                addPart(base, a.getLocality());        // 市（省级已按要求去掉）
                // 县（区）：个别 ROM 不给 SubAdminArea，此时若 SubLocality 是区/县就用它兜底
                String district = a.getSubAdminArea();
                if (district == null || district.trim().length() == 0) {
                    String sl = a.getSubLocality();
                    if (sl != null && (sl.endsWith("区") || sl.endsWith("县") || sl.endsWith("市"))) {
                        district = sl;
                    }
                }
                addPart(base, district);
                Log.d(TAG, "geo line=" + a.getAddressLine(0) + " | loc=" + a.getLocality()
                        + " sub=" + a.getSubAdminArea() + " sl=" + a.getSubLocality()
                        + " th=" + a.getThoroughfare() + " sth=" + a.getSubThoroughfare()
                        + " fn=" + a.getFeatureName());
                String road = a.getThoroughfare();     // 路
                String num = houseNumber(a.getSubThoroughfare());
                if (num == null) num = houseNumber(a.getFeatureName());   // 门牌号常藏在 FeatureName 里
                // 部分系统（如 vivo）只给一整行地址、不给结构化路名：从整行里抠"某某路12号"
                if (road == null || road.trim().length() == 0) {
                    String rn = roadFromLine(a.getAddressLine(0));
                    if (rn != null) {
                        road = rn;
                        if (rn.endsWith("号")) num = null;   // 门牌已经含在路名里
                        Log.d(TAG, "geo road fallback=" + road);
                    }
                }
                if (road != null && road.trim().length() > 0) {
                    addPart(base, road);
                    if (num != null) addPart(base, num);
                } else {
                    // 没有路名时才退回镇/街道，避免地址只剩"市+县"
                    addPart(base, a.getSubLocality());
                    if (num != null) addPart(base, num);
                }
                if (base.length() > best.length()) {
                    best = base.toString();
                    bestPoi = orgOf(a);
                }
            }
            if (bestPoi != null && bestPoi.length() > 0) poi = bestPoi;
            String s = best.replace("中华人民共和国", "").trim();
            s = stripLeadingProvince(s);   // 兜底：个别 ROM 会把省名塞进其他字段
            if (s.length() > 60) s = s.substring(0, 60);
            return s.length() > 1 ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从一条逆地理结果里抠出公司/厂区/单位名；抠不到返回 null */
    private static String orgOf(Address a) {
        String cand = orgName(a.getFeatureName());
        if (cand != null) return cand;
        // FeatureName 没有时，把整行地址里的行政区、道路、门牌都剔掉，剩下的尾巴多半就是 POI
        String line = a.getAddressLine(0);
        if (line == null || line.length() < 4) return null;
        String tail = line;
        String[] cut = {a.getCountryName(), a.getAdminArea(), a.getLocality(),
                a.getSubAdminArea(), a.getSubLocality(), a.getThoroughfare(),
                a.getSubThoroughfare(), a.getPremises()};
        for (String c : cut) {
            if (c != null && c.trim().length() > 1) tail = tail.replace(c.trim(), "");
        }
        return orgName(tail);
    }

    /** 判断一段文字是不是公司/厂区/单位名：剥掉门牌号、"在…附近"这类描述后仍像名字才要 */
    private static String orgName(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.length() < 3) return null;
        t = t.replaceAll("^(中华人民共和国|中国)", "").trim();
        t = t.replaceAll("^[,，、\\s在]+", "").replaceAll("[,，、\\s]+$", "");
        if (t.endsWith("附近")) t = t.substring(0, t.length() - 2).trim();
        // 结尾是数字门牌（"…材料库6号"）：把号码剥掉，前面那段才是名字
        int i = t.lastIndexOf('号');
        if (i > 0) {
            int st = i;
            while (st > 0 && Character.isDigit(t.charAt(st - 1))) st--;
            if (st < i) t = t.substring(0, st).trim();
        }
        t = t.replaceAll("^[,，、\\s]+", "").replaceAll("[,，、\\s]+$", "");
        // 去掉粘在前面的省/市/区/县（少数 ROM 会把整条地址塞进 FeatureName）
        t = t.replaceAll("^(?:[\\u4e00-\\u9fa5]{2,6}(?:省|市|区|县)){1,3}", "").trim();
        // 去掉粘在前面的镇/乡/街道/村（"西王镇天诚电子…" → "天诚电子…"）
        t = t.replaceAll("^(?:[\\u4e00-\\u9fa5]{1,6}(?:镇|乡|街道|村))+", "").trim();
        // 系统常把相邻两个地点拼成一串（"天诚电子手机维修迎宾公园"）：只留最近的一个
        t = firstPlaceName(t);
        if (t.length() < 3 || t.length() > 24) return null;
        if (t.matches("^[0-9\\-—]+$")) return null;
        // 以行政区/道路/门牌结尾的是地址片段，不是公司名
        String[] admin = {"省", "市", "县", "区", "镇", "乡", "街道", "路", "街", "道", "巷", "村", "号", "组"};
        for (String k : admin) {
            if (t.endsWith(k)) return null;
        }
        return t;
    }

    /** 从一整行地址里抠"某某路12号"：结构化字段缺失时兜底，行政区名和公司名不算 */
    private static String roadFromLine(String line) {
        if (line == null || line.length() < 4) return null;
        String s = line.replace("附近", "").replace("在", "");
        // 路名里不允许出现省/市/区/县/镇/乡/村这些行政字，避免把"市冀州区"吃进去
        Matcher m = Pattern.compile("([^省市区县镇乡村0-9]{2,10}(?:大道|大街|公路|路|街|道|巷))([0-9]{1,5}号)?")
                .matcher(s);
        String withNum = null;
        String any = null;
        while (m.find()) {
            any = m.group();
            if (m.group(2) != null) withNum = m.group();
        }
        return withNum != null ? withNum : any;
    }

    /**
     * 一串里拼了两个以上地点时，只保留最近的一个：
     * 从最早出现的"公司/厂/店/维修/超市…"这类经营主体后缀处截断。
     * 例："天诚电子手机维修迎宾公园" → "天诚电子手机维修"。
     */
    private static String firstPlaceName(String t) {
        if (t == null || t.length() < 6) return t;
        String[] biz = {"有限责任公司", "股份有限公司", "有限公司", "分公司", "公司",
                "工厂", "机械厂", "修理厂", "超市", "商店", "商行", "门市",
                "药店", "诊所", "医院", "学校", "幼儿园", "银行", "酒店", "宾馆", "饭店",
                "维修部", "维修", "服务部", "经营部", "合作社", "工作室"};
        int cut = -1;
        for (String k : biz) {
            int i = t.indexOf(k);
            if (i < 0) continue;
            int end = i + k.length();
            if (cut < 0 || end < cut) cut = end;
        }
        if (cut > 0 && cut < t.length()) return t.substring(0, cut).trim();
        return t;
    }

    /** 门牌号统一成"x号"：部分 ROM 只给"6"，也要补成"6号" */
    private static String houseNumber(String fn) {
        if (fn == null) return null;
        String s = fn.trim();
        if (s.length() == 0) return null;
        int i = s.lastIndexOf('号');
        if (i <= 0) {
            if (s.matches("^[0-9]{1,5}$")) return s + "号";
            return null;
        }
        int start = i;
        while (start > 0) {
            char c = s.charAt(start - 1);
            if (Character.isDigit(c)) start--;
            else break;
        }
        String num = s.substring(start, i + 1);
        return num.length() <= 8 ? num : null;
    }

    /** 兜底：去掉开头的省级行政区名（省/自治区）；直辖市名本身即城市名，保留不动 */
    private static String stripLeadingProvince(String s) {
        if (s == null || s.length() < 3) return s;
        String[] provinces = {
                "河北省", "山西省", "辽宁省", "吉林省", "黑龙江省", "江苏省", "浙江省",
                "安徽省", "福建省", "江西省", "山东省", "河南省", "湖北省", "湖南省",
                "广东省", "海南省", "四川省", "贵州省", "云南省", "陕西省", "甘肃省",
                "青海省", "台湾省", "内蒙古自治区", "广西壮族自治区", "西藏自治区",
                "宁夏回族自治区", "新疆维吾尔自治区"
        };
        for (String p : provinces) {
            if (s.startsWith(p)) return s.substring(p.length()).trim();
        }
        return s;
    }

    /** 直辖市：省级名本身就是城市名，去掉省级后仍要保留 */
    private static boolean isMunicipality(String s) {
        if (s == null) return false;
        return s.equals("北京市") || s.equals("天津市")
                || s.equals("上海市") || s.equals("重庆市");
    }

    /** 地址里是否已经带公司/厂区/单位名（这些词结尾说明主体已有名称，不必再前置 POI） */
    private static boolean hasCompanyName(String s) {
        if (s == null) return false;
        String[] kws = {"有限公司", "有限责任公司", "股份", "集团", "公司", "工厂",
                "机械厂", "厂区", "实业", "科技", "合作社", "经营部", "门市", "厂"};
        for (String k : kws) {
            if (s.contains(k)) return true;
        }
        return false;
    }

    /** 一条地址里若出现两个公司/厂区名，只保留第一个（第二个多半是系统多拼的相邻POI） */
    private static String collapseDoubleOrg(String s) {
        if (s == null || s.length() < 6) return s;
        String[] suffixes = {"有限责任公司", "股份有限公司", "有限公司", "股份公司",
                "分公司", "公司", "集团", "机械厂", "厂区", "工厂", "厂"};
        // 收集所有后缀出现区间
        int[][] raw = new int[64][2];
        int n = 0;
        for (String suf : suffixes) {
            int from = 0;
            int hit;
            while ((hit = s.indexOf(suf, from)) >= 0 && n < raw.length) {
                raw[n][0] = hit;
                raw[n][1] = hit + suf.length();
                n++;
                from = hit + 1;
            }
        }
        if (n == 0) return s;
        // 按起点排序
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (raw[j][0] < raw[i][0]) {
                    int t0 = raw[i][0], t1 = raw[i][1];
                    raw[i][0] = raw[j][0]; raw[i][1] = raw[j][1];
                    raw[j][0] = t0; raw[j][1] = t1;
                }
            }
        }
        // 合并重叠区间（"有限公司"和"公司"算同一个）
        int segs = 0;
        int[] segStart = new int[64], segEnd = new int[64];
        for (int i = 0; i < n; i++) {
            if (segs == 0 || raw[i][0] > segEnd[segs - 1]) {
                segStart[segs] = raw[i][0];
                segEnd[segs] = raw[i][1];
                segs++;
            } else if (raw[i][1] > segEnd[segs - 1]) {
                segEnd[segs - 1] = raw[i][1];
            }
        }
        // 出现两段及以上公司名：从第一段结尾截断，去掉后面拼上来的公司名
        if (segs >= 2) {
            int cut = segEnd[0];
            if (cut > 0 && cut < s.length()) return s.substring(0, cut).trim();
        }
        return s;
    }

    /** 兜底去重：把连续出现的相同公司/厂区名压成一个 */
    private static String dedupeCompany(String s) {
        if (s == null || s.length() < 4) return s;
        String[] kws = {"有限公司", "公司", "集团", "厂区", "机械厂", "厂"};
        for (String k : kws) {
            int first = s.indexOf(k);
            if (first < 0) continue;
            int nameStart = first;
            // 往回找到这个名字的起点（省市区镇之后）
            int[] seps = {-1};
            for (int i = first; i >= 0; i--) {
                char c = s.charAt(i);
                if (c == '省' || c == '市' || c == '县' || c == '区'
                        || c == '镇' || c == '路' || c == '号' || c == ' '
                        || c == '，' || c == ',') { seps[0] = i; break; }
            }
            nameStart = seps[0] + 1;
            String name = s.substring(nameStart, first + k.length());
            if (name.length() < 4) continue;
            String twice = name + name;
            if (s.contains(twice)) {
                return s.replace(twice, name);
            }
        }
        return s;
    }

    /** 从 Geocoder 的整条地址行末尾抠出 POI（国内 ROM 常把厂区名塞在这里） */
    private static String poiFromLine(String line) {
        if (line == null) return null;
        String s = line.trim();
        // 按常见分隔符切，取后面像厂区名的那一段
        String[] parts = s.split("[,，、\\s]+");
        String best = null;
        for (String p : parts) {
            String n = poiName(p);
            if (n == null) continue;
            // 省市县镇路这类行政词不算厂区
            if (n.endsWith("省") || n.endsWith("市") || n.endsWith("县")
                    || n.endsWith("区") || n.endsWith("镇") || n.endsWith("街道")
                    || n.endsWith("路") || n.endsWith("号")) continue;
            if (best == null || n.length() > best.length()) best = n;
        }
        return best;
    }

    /** 逐段拼接，已经在里面的就不再追加，避免同名重复 */
    private void addPart(StringBuilder sb, String part) {
        if (part == null) return;
        String p = part.trim();
        if (p.isEmpty()) return;
        if (p.equals("中国") || p.equals("中华人民共和国")) return;
        String cur = sb.toString();
        if (cur.contains(p)) return;
        sb.append(p);
    }

    /** 公司/建筑名，过滤掉没意义的短词 */
    private static String poiName(String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.length() < 3 || n.length() > 24) return null;
        if (n.equals("中国") || n.startsWith("中国,")) return null;
        return n;
    }

    private String onlineGeocode(double la, double lo) {
        try {
            String url = "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=" + la
                    + "&longitude=" + lo + "&localityLanguage=zh";
            String body = httpGet(url);
            if (body == null) return null;
            JSONObject o = new JSONObject(body);
            String prov = o.optString("principalSubdivision", "");
            String city = o.optString("city", "");
            String loc = o.optString("locality", "");
            StringBuilder sb = new StringBuilder();
            // 省级不拼（用户要求去掉"河北省"这类省名）；直辖市本身即城市，city 为空时用它兜底
            if (city.length() > 1) sb.append(city);
            else if (isMunicipality(prov)) sb.append(prov);
            if (loc.length() > 1 && !sb.toString().contains(loc)) sb.append(loc);
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 天气 ----------------

    /** 天气：主用 Open-Meteo，失败自动切 wttr.in 备用，两路都挂在 bg 线程 */
    private String fetchWeather(double la, double lo) {
        String w = fetchOpenMeteo(la, lo);
        if (w != null && w.length() > 0) return w;
        return fetchWttr(la, lo);
    }

    /** 主接口：Open-Meteo */
    private String fetchOpenMeteo(double la, double lo) {
        try {
            String url = "https://api.open-meteo.com/v1/forecast?latitude=" + la + "&longitude=" + lo
                    + "&current=temperature_2m,relative_humidity_2m,weather_code,wind_speed_10m,wind_direction_10m"
                    + "&timezone=Asia%2FShanghai";
            String body = httpGet(url);
            if (body == null) return null;
            JSONObject cur = new JSONObject(body).optJSONObject("current");
            if (cur == null) return null;
            double t = cur.optDouble("temperature_2m", Double.NaN);
            int rh = cur.optInt("relative_humidity_2m", -1);
            int code = cur.optInt("weather_code", -1);
            double ws = cur.optDouble("wind_speed_10m", 0);
            double wd = cur.optDouble("wind_direction_10m", 0);
            if (Double.isNaN(t) && code < 0) return null;   // 数据残缺，视为失败去走备用

            StringBuilder sb = new StringBuilder();
            if (code >= 0) sb.append(wmoText(code)).append(" ");
            if (!Double.isNaN(t)) sb.append(Math.round(t)).append("℃ ");
            sb.append(windDir(wd)).append(beaufort(ws)).append("级");
            if (rh >= 0) sb.append(" 湿度").append(rh).append("%");
            return sb.toString().trim();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 备用接口：wttr.in（线路和 Open-Meteo 不同，国内通常更稳） */
    private String fetchWttr(double la, double lo) {
        try {
            String url = "https://wttr.in/" + la + "," + lo + "?format=j1";
            String body = httpGet(url);
            if (body == null) return null;
            org.json.JSONArray arr = new JSONObject(body).optJSONArray("current_condition");
            if (arr == null || arr.length() == 0) return null;
            JSONObject c = arr.optJSONObject(0);
            if (c == null) return null;
            String ts = c.optString("temp_C", "");
            if (ts.length() == 0) return null;
            double t;
            try { t = Double.parseDouble(ts); } catch (Throwable e) { return null; }
            int code = parseWttrCode(c.optString("weatherCode", ""));
            double ws = 0, wd = 0;
            try { ws = Double.parseDouble(c.optString("windspeedKmph", "0")); } catch (Throwable ignored) {}
            String dir = c.optString("winddir16Point", "");
            wd = dirDegree(dir);
            int rh = -1;
            try { rh = Integer.parseInt(c.optString("humidity", "-1")); } catch (Throwable ignored) {}

            StringBuilder sb = new StringBuilder();
            if (code >= 0) sb.append(wmoText(code)).append(" ");
            sb.append(Math.round(t)).append("℃ ");
            sb.append(windDir(wd)).append(beaufort(ws)).append("级");
            if (rh >= 0) sb.append(" 湿度").append(rh).append("%");
            return sb.toString().trim();
        } catch (Throwable t) {
            return null;
        }
    }

    /** wttr.in 自己的天气码（非 WMO），换算成 wmoText 能认的码 */
    private static int parseWttrCode(String s) {
        try {
            int c = Integer.parseInt(s);
            if (c == 113) return 0;                 // 晴
            if (c == 116) return 1;                 // 晴间多云
            if (c == 119) return 2;                 // 多云
            if (c == 122) return 3;                 // 阴
            if (c == 143 || c == 248) return 45;    // 雾
            if (c == 176 || c == 263 || c == 266 || c == 293) return 61;  // 小雨
            if (c == 296) return 63;                // 中雨
            if (c == 302 || c == 305) return 65;    // 大雨
            if (c == 308 || c == 359) return 82;    // 暴雨
            if (c == 353 || c == 356) return 80;    // 阵雨
            if (c == 227) return 71;                // 小雪
            if (c == 323 || c == 326 || c == 331) return 85;  // 阵雪
            if (c == 329 || c == 371) return 75;    // 大雪
            if (c == 182 || c == 185 || c == 281 || c == 350 || c == 362 || c == 365) return 56;  // 冻雨
            if (c == 200) return 61;                // 雨
            return -1;
        } catch (Throwable e) {
            return -1;
        }
    }

    /** wttr.in 的 16 方位 → 角度，交给 windDir 转成中文 */
    private static double dirDegree(String p) {
        if (p == null) return 0;
        if (p.equals("N")) return 0;
        if (p.equals("NNE")) return 22.5;
        if (p.equals("NE")) return 45;
        if (p.equals("ENE")) return 67.5;
        if (p.equals("E")) return 90;
        if (p.equals("ESE")) return 112.5;
        if (p.equals("SE")) return 135;
        if (p.equals("SSE")) return 157.5;
        if (p.equals("S")) return 180;
        if (p.equals("SSW")) return 202.5;
        if (p.equals("SW")) return 225;
        if (p.equals("WSW")) return 247.5;
        if (p.equals("W")) return 270;
        if (p.equals("WNW")) return 292.5;
        if (p.equals("NW")) return 315;
        if (p.equals("NNW")) return 337.5;
        return 0;
    }

    private static String wmoText(int code) {
        switch (code) {
            case 0: return "晴";
            case 1: return "晴间多云";
            case 2: return "多云";
            case 3: return "阴";
            case 45:
            case 48: return "雾";
            case 51:
            case 53:
            case 55: return "毛毛雨";
            case 56:
            case 57: return "冻雨";
            case 61: return "小雨";
            case 63: return "中雨";
            case 65: return "大雨";
            case 66:
            case 67: return "冻雨";
            case 71: return "小雪";
            case 73: return "中雪";
            case 75: return "大雪";
            case 77: return "雪粒";
            case 80: return "阵雨";
            case 81: return "强阵雨";
            case 82: return "暴雨";
            case 85:
            case 86: return "阵雪";
            case 95: return "雷阵雨";
            case 96:
            case 99: return "雷雨冰雹";
            default: return "多云";
        }
    }

    private static String windDir(double deg) {
        String[] dirs = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
        int idx = (int) Math.round(((deg % 360) + 360) % 360 / 45.0) % 8;
        return dirs[idx] + "风";
    }

    /** km/h 转蒲福风级 */
    private static int beaufort(double kmh) {
        double[] limits = {1, 6, 12, 20, 29, 39, 50, 62, 75, 89, 103, 118};
        for (int i = 0; i < limits.length; i++) {
            if (kmh < limits[i]) return i;
        }
        return 12;
    }

    private String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "WatermarkCam/1.0 (Android)");
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
