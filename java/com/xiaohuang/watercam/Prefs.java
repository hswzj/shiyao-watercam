package com.xiaohuang.watercam;

import android.content.Context;
import android.content.SharedPreferences;

/** 水印设置，存在 SharedPreferences 里 */
public class Prefs {

    private static final String FILE = "wm_settings";

    /** 蓝色标题栏文字 */
    public String title = "施工记录";
    /** 工程名称 */
    public String project = "世耀工程";
    public boolean showSeconds = true;
    /** 水印位置：0 左下 / 1 居中 / 2 右下 */
    public int pos = 0;
    /** 水印大小：0 小 / 1 中 / 2 大 */
    public int size = 0;
    /** 施工记录的水印大小：0 小 / 1 中 / 2 大 */
    public int sizeRecord = 0;
    /** 打卡的水印大小：0 小 / 1 中 / 2 大，和施工记录各存各的 */
    public int sizePunch = 0;
    /** 画面比例：0 四比三 / 1 十六比九 */
    public int aspect = 0;
    /** 拍完先确认再分享；默认关闭，拍完直接保存并弹分享 */
    public boolean confirmShot = false;
    /** 配色：0 橙 / 1 蓝；默认蓝色 */
    public int theme = 1;
    /** 样式：0 施工记录 / 1 打卡 */
    public int style = 0;
    /** 上次用的前置摄像头 */
    public boolean frontCamera = false;
    /** 允许横屏 */
    public boolean allowLandscape = true;
    /** 自动更新：用户选择忽略的版本标签（如 v12.1），空串表示不忽略 */
    public String ignoreVersion = "";
    /** 常用厂区校准：锁定的准确地址、中心点经纬度和生效半径（米） */
    public String pinAddr = "";
    public double pinLat = 0;
    public double pinLon = 0;
    public int pinRadius = 150;

    public static Prefs load(Context ctx) {
        Prefs p = new Prefs();
        SharedPreferences sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        p.title = sp.getString("title", p.title);
        p.project = sp.getString("project", p.project);
        p.showSeconds = sp.getBoolean("seconds", true);
        p.pos = sp.getInt("pos", 0);
        p.size = sp.getInt("size", 0);
        // 旧版本只存了一个 size，第一次升级时两种样式都先沿用它的值
        p.sizeRecord = sp.getInt("sizeRecord", p.size);
        p.sizePunch = sp.getInt("sizePunch", p.size);
        p.aspect = sp.getInt("aspect", 0);
        p.confirmShot = sp.getBoolean("confirmShot", false);
        p.theme = sp.getInt("theme", 1);
        // 老用户之前存的是橙色/开确认；这一版统一改回默认：蓝配色 + 不弹确认
        // 用一个标记只迁移一次，之后用户自己改的选择不会被覆盖
        if (!sp.getBoolean("cfgDefaultV2", false)) {
            p.theme = 1;
            p.confirmShot = false;
            sp.edit().putBoolean("cfgDefaultV2", true)
                    .putInt("theme", 1)
                    .putBoolean("confirmShot", false)
                    .apply();
        }
        p.style = sp.getInt("style", 0);
        p.frontCamera = sp.getBoolean("front", false);
        p.allowLandscape = sp.getBoolean("landscape", true);
        p.ignoreVersion = sp.getString("ignoreVersion", "");
        p.pinAddr = sp.getString("pinAddr", "");
        p.pinLat = sp.getLong("pinLatBits", 0L) == 0L ? 0
                : Double.longBitsToDouble(sp.getLong("pinLatBits", 0L));
        p.pinLon = sp.getLong("pinLonBits", 0L) == 0L ? 0
                : Double.longBitsToDouble(sp.getLong("pinLonBits", 0L));
        p.pinRadius = sp.getInt("pinRadius", 150);
        return p;
    }

    /** 画面宽高比（横图方向） */
    public float aspectRatio() {
        return aspect == 1 ? 16f / 9f : 4f / 3f;
    }

    /** 卡片宽度占照片宽度的比例 */
    public float cardRatio() {
        int sz = style == 1 ? sizePunch : sizeRecord;
        return sz == 2 ? 0.92f : sz == 1 ? 0.82f : 0.70f;
    }

    public void save(Context ctx) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putString("title", title)
                .putString("project", project)
                .putBoolean("seconds", showSeconds)
                .putInt("pos", pos)
                .putInt("size", size)
                .putInt("sizeRecord", sizeRecord)
                .putInt("sizePunch", sizePunch)
                .putInt("aspect", aspect)
                .putBoolean("confirmShot", confirmShot)
                .putInt("theme", theme)
                .putInt("style", style)
                .putBoolean("front", frontCamera)
                .putBoolean("landscape", allowLandscape)
                .putString("ignoreVersion", ignoreVersion)
                .putString("pinAddr", pinAddr)
                .putLong("pinLatBits", Double.doubleToLongBits(pinLat))
                .putLong("pinLonBits", Double.doubleToLongBits(pinLon))
                .putInt("pinRadius", pinRadius)
                .apply();
    }
}
