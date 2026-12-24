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

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;

/**
 * 定位 + 逆地理 + 天气。
 * 定位用系统 LocationManager；地址先用系统 Geocoder，失败再走 BigDataCloud；
 * 天气用 Open-Meteo（免费、不用申请 key）。
 */
public class LocationHelper {

    public interface Listener {
        void onUpdated();
    }

    public volatile double lat = 0;
    public volatile double lon = 0;
    public volatile boolean hasFix = false;
    public volatile String address = "";
    public volatile String weather = "";

    /** 常用厂区校准：人在此范围内时固定用校准地址，不受 GPS 漂移影响 */
    public static class PinnedPlace {
        public double lat;
        public double lon;
        public int radius = 150;
        public String address = "";

        public boolean valid() {
            return address != null && address.trim().length() > 0
                    && lat != 0 && lon != 0 && radius > 0;
        }

        public boolean contains(double la, double lo) {
            if (!valid()) return false;
            return distanceMeters(lat, lon, la, lo) <= radius;
        }
    }

    /** 球面距离（米），纯 Java 实现，便于独立验证 */
    static float distanceMeters(double la1, double lo1, double la2, double lo2) {
        double dLat = Math.toRadians(la2 - la1);
        double dLon = Math.toRadians(lo2 - lo1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return (float) (6371000.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a)));
    }

    private volatile PinnedPlace pinned;
    private boolean inPin = false;
    private Location bestSample;
    private long sampleStartMs = 0;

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

            // 先用缓存位置，界面马上有数；按"时间新 + 精度好"挑，误差太大的缓存直接丢掉
            Location last = null;
            float bestScore = Float.MAX_VALUE;
            String[] providers = {LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER};
            for (String p : providers) {
                try {
                    if (!lm.isProviderEnabled(p)) continue;
                    Location l1 = lm.getLastKnownLocation(p);
                    if (l1 == null) continue;
                    long age = System.currentTimeMillis() - l1.getTime();
                    if (age < 0 || age > 3 * 60 * 1000L) continue;
                    float acc = l1.hasAccuracy() ? l1.getAccuracy() : 500f;
                    if (acc > 200f) continue;      // 误差两百米以上的缓存容易落到隔壁厂区
                    float score = age / 1000f + acc * 2f;
                    if (score < bestScore) {
                        bestScore = score;
                        last = l1;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (last != null) applyLocation(last);

            bestSample = null;
            sampleStartMs = System.currentTimeMillis();

            locListener = new LocationListener() {
                @Override
                public void onLocationChanged(Location location) {
                    considerSample(location);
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

            // 最多采 12 秒，期间挑精度最好的点，避免第一次网络定位飘到隔壁厂区
            main.removeCallbacks(sampleFinish);
            main.postDelayed(sampleFinish, 12000);
        } catch (Throwable ignored) {
        }
    }

    /** 采样结束：用目前精度最好的点收工 */
    private final Runnable sampleFinish = new Runnable() {
        @Override
        public void run() {
            if (bestSample != null) applyLocation(bestSample);
            bestSample = null;
            stopUpdates();
        }
    };

    /** 连续采点，只留精度更高的；定位够准就提前收工 */
    private void considerSample(Location l) {
        if (l == null) return;
        double la = l.getLatitude(), lo = l.getLongitude();
        if (la == 0 && lo == 0) return;
        float acc = l.hasAccuracy() ? l.getAccuracy() : 500f;
        if (acc > 250f) return;                 // 误差超 250 米的点直接丢掉
        if (bestSample == null || sampleScore(l) < sampleScore(bestSample)) {
            bestSample = l;
        }
        long elapsed = System.currentTimeMillis() - sampleStartMs;
        if ((acc <= 25f && elapsed >= 3000L) || (acc <= 60f && elapsed >= 6000L)) {
            main.removeCallbacks(sampleFinish);
            sampleFinish.run();
        }
    }

    /** 越小越好：精度权重高于时间 */
    private static float sampleScore(Location l) {
        long age = Math.max(0L, System.currentTimeMillis() - l.getTime());
        float acc = l.hasAccuracy() ? l.getAccuracy() : 500f;
        return age / 1000f + acc * 2f;
    }

    /** 设置/取消常用厂区锁定，立即生效 */
    public void setPinned(PinnedPlace p) {
        pinned = p;
        if (p != null && p.valid()) {
            lat = p.lat;
            lon = p.lon;
            hasFix = true;
            inPin = true;
            String cleaned = cleanAddress(p.address);
            address = cleaned.length() > 0 ? cleaned : p.address;
        } else {
            inPin = false;
        }
        notifyUpdate();
    }

    private void stopUpdates() {
        main.removeCallbacks(sampleFinish);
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

        // 落在常用厂区范围内：固定用校准的地址和坐标，彻底挡住 GPS 漂移
        PinnedPlace pin = pinned;
        if (pin != null && pin.contains(la, lo)) {
            lat = pin.lat;
            lon = pin.lon;
            hasFix = true;
            inPin = true;
            address = cleanAddress(pin.address);
            notifyUpdate();
            refreshWeatherIfNeeded();
            return;
        }

        boolean moved = !hasFix || inPin;    // 走出常用厂区要重新取真实地址
        if (hasFix && !inPin) {
            moved = distanceMeters(lat, lon, la, lo) > 120f;   // 走出 120 米以内不折腾
        }
        inPin = false;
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
        String s = systemGeocode(la, lo);
        if (s != null && s.length() > 1) return cleanAddress(s);
        s = onlineGeocode(la, lo);
        if (s != null && s.length() > 1) return cleanAddress(s);
        return "";
    }

    private String systemGeocode(double la, double lo) {
        try {
            if (!Geocoder.isPresent()) return null;
            Geocoder gc = new Geocoder(ctx, Locale.CHINA);
            // 多取几条，从中挑信息最全的一条
            List<Address> list = gc.getFromLocation(la, lo, 5);
            if (list == null || list.isEmpty()) return null;

            // 地址格式：市 + 县/区 + 路 + 门牌号 + 厂区/单位名
            // 不要省级（如"河北省"），不要镇/街道；厂区名由定位 POI 自动带出
            String best = "";
            int bestScore = Integer.MIN_VALUE;
            for (int i = 0; i < list.size(); i++) {
                Address a = list.get(i);
                String city = a.getLocality();
                String county = countyPart(a);           // 县/区（不含镇、街道）
                String road = a.getThoroughfare();
                String num = a.getSubThoroughfare();
                if (!nonEmpty(num)) num = houseNumber(a.getFeatureName());
                String s = composeAddress(city, county, road, num,
                        a.getFeatureName(), a.getPremises(), a.getAddressLine(0));
                if (s.length() <= 1) continue;

                String baseOnly = composeAddress(city, county, road, num, null, null, null);
                boolean hasSite = s.length() > baseOnly.length();

                // 打分：道路/门牌/县区越全越好；同分时排在前面的结果优先（相关性更高），
                // 不再"谁更长选谁"，避免选到相邻厂区的 POI
                int score = ((nonEmpty(city) ? 1 : 0) + (nonEmpty(county) ? 1 : 0)
                        + (nonEmpty(road) ? 4 : 0) + (nonEmpty(num) ? 3 : 0)) * 10
                        - i * 4 + (hasSite ? 2 : 0);
                if (s.length() > 70) score -= 5;
                if (score > bestScore) {
                    bestScore = score;
                    best = s;
                }
            }
            return best.length() > 1 ? best : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取县/区级字段：优先 SubAdminArea，其次 SubLocality（仅当它是区/县/旗），都不行再从整行地址里抠 */
    private static String countyPart(Address a) {
        if (a == null) return null;
        String sa = a.getSubAdminArea();
        if (nonEmpty(sa)) {
            String t = sa.trim();
            if (!isTownName(t)) return t;
        }
        String sl = a.getSubLocality();
        if (nonEmpty(sl)) {
            String t = sl.trim();
            if (!isTownName(t) && (t.endsWith("区") || t.endsWith("县") || t.endsWith("旗"))) return t;
        }
        return extractCountyFromLine(a.getAddressLine(0));
    }

    private static boolean isTownName(String s) {
        if (s == null) return false;
        return s.endsWith("镇") || s.endsWith("乡") || s.endsWith("街道");
    }

    /** 从整行地址里抠出"XX县/XX区/XX旗"（仅作字段缺失时的兜底） */
    private static String extractCountyFromLine(String line) {
        if (line == null) return null;
        String s = line.trim();
        int p = s.indexOf('市');
        int from = p >= 0 ? p + 1 : 0;
        int best = -1;
        char[] ends = {'区', '县', '旗'};
        for (char c : ends) {
            int i = s.indexOf(c, from);
            if (i >= 0 && (best < 0 || i < best)) best = i;
        }
        if (best < 0) return null;
        String c = s.substring(from, best + 1);
        if (c.length() < 2 || c.length() > 8) return null;
        if (c.contains("省") || c.contains("市") || c.contains("镇")) return null;
        return c;
    }

    /**
     * 拼接最终地址：市 + 县/区 + 路 + 门牌号 + 厂区/单位名。
     * 纯字符串静态方法，便于单测。
     */
    static String composeAddress(String city, String county, String road, String num,
                                 String featureName, String premises, String addressLine) {
        StringBuilder base = new StringBuilder();
        addPart(base, city);
        addPart(base, county);
        addPart(base, road);
        addPart(base, num);
        String baseStr = base.toString();
        String site = pickSiteName(featureName, premises, addressLine, baseStr);
        String full = site == null ? baseStr : baseStr + site;
        full = cleanAddress(full);
        if (full.length() > 70) full = full.substring(0, 70);
        return full;
    }

    /** 厂区/单位名：优先 FeatureName，其次 Premises，最后从整行地址"号"后面取 */
    static String pickSiteName(String featureName, String premises, String addressLine, String base) {
        String s = siteCandidate(featureName, base);
        if (s != null) return s;
        s = siteCandidate(premises, base);
        if (s != null) return s;
        if (addressLine != null) {
            int i = addressLine.lastIndexOf('号');
            if (i > 0 && i + 1 < addressLine.length()) {
                s = siteCandidate(addressLine.substring(i + 1), base);
                if (s != null) return s;
            }
            // 整行地址没有门牌号时，从行政区之后直接取地点名
            String line = cleanAddress(addressLine);
            if (line != null && base != null && base.length() > 0 && line.startsWith(base)) {
                s = siteCandidate(line.substring(base.length()), base);
                if (s != null) return s;
            }
        }
        return null;
    }

    /** 过滤门牌号、道路名、行政区名，只留下像厂区/单位的名称 */
    private static String siteCandidate(String raw, String base) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        int hn = s.lastIndexOf('号');
        if (hn >= 0) {
            if (hn == s.length() - 1) return null;      // 纯门牌号（"61号"），不是厂区名
            s = s.substring(hn + 1).trim();             // "发展新路61号河北正禹…"取号后面的部分
        }
        while (s.length() > 0 && " ，,、:：-—".indexOf(s.charAt(0)) >= 0) s = s.substring(1).trim();
        // 系统整行地址常在门牌号后带镇/村名，再跟厂区名，先把镇/村前缀剥掉
        s = stripAdminPrefix(s);
        // 一条里塞了两个厂区（"…有限公司XX有限公司"）时，只留紧挨门牌号的第一个
        s = collapseDoubleOrg(s);
        // 店铺/公园等两个不同地点直接粘在一起时，只留第一个
        s = trimExtraPoi(s);
        while (s.length() > 0 && " ，,、:：-—".indexOf(s.charAt(0)) >= 0) s = s.substring(1).trim();
        if (s.length() < 2 || s.length() > 30) return null;
        if (s.startsWith("中国") || s.equals("中华人民共和国")) return null;
        if (base != null && base.length() > 0 && base.contains(s)) return null;
        if (isAdministrativeName(s) || isRoadOrNumber(s)) return null;
        return s;
    }

    /** 去掉厂区名前面粘着的镇/乡/街道/村/社区前缀（如"侯口镇河北中润…"→"河北中润…"） */
    private static String stripAdminPrefix(String raw) {
        if (raw == null) return null;
        String cur = raw.trim();
        for (int round = 0; round < 3; round++) {
            String[] marks = {"街道", "镇", "乡", "村", "社区"};
            int cut = -1;
            for (String m : marks) {
                int i = cur.indexOf(m);
                // 只认开头几个字里的行政词，避免误伤公司名中间的字
                if (i >= 0 && i <= 4 && (cut < 0 || i + m.length() < cut)) {
                    cut = i + m.length();
                }
            }
            if (cut <= 0 || cut >= cur.length()) break;
            String rest = cur.substring(cut).trim();
            if (rest.length() < 2) break;
            cur = rest;
        }
        return cur;
    }

    private static boolean isAdministrativeName(String s) {
        if (s == null) return false;
        String[] tails = {"省", "市", "区", "县", "镇", "乡", "街道", "村", "社区",
                "自治区", "自治州", "自治县", "自治旗", "旗"};
        for (String t : tails) {
            if (s.endsWith(t)) return true;
        }
        return false;
    }

    private static boolean isRoadOrNumber(String s) {
        if (s == null) return false;
        if (s.endsWith("路") || s.endsWith("街") || s.endsWith("大道") || s.endsWith("巷")
                || s.endsWith("弄") || s.endsWith("胡同") || s.endsWith("段") || s.endsWith("号")) {
            return true;
        }
        // 楼栋/门牌描述（"1号楼""2栋""3单元"）不算厂区名
        if (s.matches(".*(号楼|号院|栋|幢|单元|层|室)$")) return true;
        return s.matches("[0-9A-Za-z\\-]+");
    }

    /** 从 FeatureName 里只提取门牌号（如"61号"），忽略公司/厂区名 */
    private static String houseNumber(String fn) {
        if (fn == null) return null;
        String s = fn.trim();
        int i = s.lastIndexOf('号');
        if (i <= 0) return null;
        int start = i;
        while (start > 0) {
            char c = s.charAt(start - 1);
            if (Character.isDigit(c)) start--;
            else break;
        }
        String num = s.substring(start, i + 1);
        return num.length() <= 8 ? num : null;
    }

    /** 统一地址清洗：去省名、去镇/乡/街道、只留第一个厂区名。所有出口都走这里 */
    public static String cleanAddress(String s) {
        if (s == null) return "";
        String t = s.replace("中华人民共和国", "").trim();
        t = stripLeadingProvince(t);
        t = stripTownTokens(t);
        t = collapseDoubleOrg(t);
        t = trimExtraPoi(t);
        // 在线逆地理常带「……在XX公司附近」，去掉「在/附近」只留门牌号 + 厂区名
        if (t.endsWith("附近")) {
            t = t.substring(0, t.length() - 2).trim();
            t = t.replaceAll("(?<=[号路街巷])在(?=[^在]{2,})", "");
        }
        while (t.length() > 0 && " ，,、:：-—".indexOf(t.charAt(0)) >= 0) t = t.substring(1).trim();
        return t;
    }

    /** 常见地点/单位结尾词；用于识别一条地址里连着拼出的第二个地点 */
    private static final String[] POI_ENDINGS = {
            "有限责任公司", "股份有限公司", "有限公司", "股份公司", "分公司",
            "维修服务中心", "客户服务中心", "服务中心", "维修服务部", "维修部", "维修店", "维修站",
            "营业厅", "服务站", "加油站", "充电站", "检测站", "收费站", "客运站",
            "火车站", "汽车站", "地铁站", "停车场", "村委会", "居委会", "派出所",
            "交警队", "消防队", "税务局", "供电所", "政务中心", "行政大厅",
            "大药房", "便利店", "专卖店", "旗舰店", "门市部", "经营部", "事务所",
            "加工厂", "制造厂", "机械厂", "产业园", "工业园", "开发区", "工业区",
            "名苑", "茗苑", "小区", "家园", "花园", "公园", "广场", "市场", "超市",
            "酒店", "宾馆", "饭店", "餐厅", "药房", "药店", "学校", "中学", "小学",
            "幼儿园", "大学", "学院", "医院", "诊所", "卫生院", "银行", "信用社",
            "影院", "影城", "网吧", "公司", "集团", "工厂", "厂区", "园区",
            "基地", "农场", "大厦", "公寓", "商场", "集市", "维修", "门店", "商店", "商行"
    };

    /**
     * 一条地址末尾连着两个不同地点（如"天诚电子手机维修迎宾公园"）时，
     * 只保留第一个（最近的一个）：从市/县/区/号之后的地点名里找结尾词，
     * 出现两段及以上互不相连的地点就从第一段结尾截断。
     */
    static String trimExtraPoi(String s) {
        if (s == null || s.length() < 6) return s;
        int from = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '市' || c == '县' || c == '区' || c == '号') from = i + 1;
        }
        if (from >= s.length() - 1) return s;

        int[][] raw = new int[128][2];
        int n = 0;
        for (String kw : POI_ENDINGS) {
            int p = from;
            int hit;
            while ((hit = s.indexOf(kw, p)) >= 0 && n < raw.length) {
                raw[n][0] = hit;
                raw[n][1] = hit + kw.length();
                n++;
                p = hit + 1;
            }
        }
        if (n == 0) return s;
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (raw[j][0] < raw[i][0]) {
                    int a = raw[i][0], b = raw[i][1];
                    raw[i][0] = raw[j][0]; raw[i][1] = raw[j][1];
                    raw[j][0] = a; raw[j][1] = b;
                }
            }
        }
        int segs = 0;
        int[] segEnd = new int[128];
        for (int i = 0; i < n; i++) {
            if (segs == 0 || raw[i][0] > segEnd[segs - 1] + 1) {
                segEnd[segs++] = raw[i][1];
            } else if (raw[i][1] > segEnd[segs - 1]) {
                segEnd[segs - 1] = raw[i][1];
            }
        }
        if (segs >= 2 && segEnd[0] < s.length()) {
            return s.substring(0, segEnd[0]).trim();
        }
        return s;
    }

    /** 去掉地址里所有"XX镇 / XX乡 / XX街道"（含门牌号后面粘着的） */
    static String stripTownTokens(String s) {
        if (s == null || s.length() < 3) return s;
        String t = s;
        // 开头的 XX镇/XX乡/XX街道
        t = t.replaceAll("^[^市县区路号]{1,6}?(?:镇|乡|街道)", "");
        // 紧跟在 市/县/区/号 后面的 XX镇/XX乡/XX街道，不跨过其他行政/道路字段
        t = t.replaceAll("(?<=[市县区号])[^市县区路号]{1,6}?(?:镇|乡|街道)", "");
        return t.trim();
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

    private static boolean nonEmpty(String s) {
        return s != null && s.trim().length() > 0;
    }

    /** 逐段拼接，已经在里面的就不再追加，避免同名重复 */
    private static void addPart(StringBuilder sb, String part) {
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
            if (loc.length() > 1 && !isTownName(loc) && !sb.toString().contains(loc)) sb.append(loc);
            return sb.length() > 0 ? cleanAddress(sb.toString()) : null;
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
