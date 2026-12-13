package com.xiaohuang.watercam;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 水印绘制，两种样式 × 两套配色
 * 样式：施工记录（带标题条的卡片）/ 打卡（大字，无标题条）
 * 配色：橙 / 蓝
 */
public class WatermarkRenderer {

    private static final String[] WEEK = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};

    // ---------------- 配色 ----------------

    /** 标题条主色（透明度由整体 alpha 统一控制） */
    private static int colorStart(Prefs p) {
        return p.theme == 1 ? 0xFF2F7BFF : 0xFFF97316;
    }

    private static int colorEnd(Prefs p) {
        return p.theme == 1 ? 0xFF1B4FD6 : 0xFFE2570A;
    }

    /** 整块水印的不透明度：100%（对照参考图） */
    private static final int WATERMARK_ALPHA = 255;

    /** 统一文字投影：白字压在任意背景上都读得清 */
    private static void fade(TextPaint p) {
        p.setAlpha(WATERMARK_ALPHA);
        float size = p.getTextSize();
        p.setShadowLayer(size * 0.22f, 0, size * 0.06f, 0xAA000000);
    }

    private static int colorSolid(Prefs p) {
        return p.theme == 1 ? 0xFF2F6BFF : 0xFFF26A21;
    }

    // ---------------- 文字 ----------------

    public static String clockText(Prefs p) {
        SimpleDateFormat f = new SimpleDateFormat(p.showSeconds ? "HH:mm:ss" : "HH:mm", Locale.CHINA);
        return f.format(new Date());
    }

    public static String dateText() {
        Calendar c = Calendar.getInstance();
        String d = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date());
        return d + "  " + WEEK[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    public static String timeText(Prefs p) {
        SimpleDateFormat f = new SimpleDateFormat(p.showSeconds ? "yyyy-MM-dd HH:mm:ss" : "yyyy-MM-dd HH:mm",
                Locale.CHINA);
        return f.format(new Date());
    }

    public static String[] labels() {
        return new String[]{"天　　气：", "经　　度：", "纬　　度：", "地　　址：", "我的工程：", "时　　间："};
    }

    public static String[] values(Prefs p, LocationHelper loc) {
        String weather = loc != null && loc.weather != null && loc.weather.length() > 0
                ? loc.weather : (loc != null && loc.hasFix ? "获取中…" : "定位中…");
        String addr = loc != null && loc.address != null && loc.address.length() > 0
                ? loc.address : "定位中…";
        String extra = p.addrExtra == null ? "" : p.addrExtra.trim();
        boolean locating = addr.equals("定位中…");
        addr = composeAddress(addr, extra, loc != null ? loc.poi : null, locating);
        boolean fix = loc != null && loc.hasFix;
        String lon = fix ? String.format(Locale.CHINA, "%.6f", loc.lon) : "--";
        String lat = fix ? String.format(Locale.CHINA, "%.6f", loc.lat) : "--";
        String project = p.project == null || p.project.trim().isEmpty() ? "未命名工程" : p.project.trim();
        return new String[]{weather, lon, lat, addr, project, timeText(p)};
    }

    /**
     * 水印地址统一格式：市 + 县（区）+ 路 + x号 + 公司名 + 附近。
     * 公司名优先用手填的"地址补充"，没填就用定位里提取的 POI；都没有就只补"附近"。
     */
    private static String composeAddress(String addr, String extra, String poi, boolean locating) {
        String base = addr == null ? "" : addr.trim();
        if (locating) return base;                      // "定位中…"原样显示
        while (base.endsWith("在")) base = base.substring(0, base.length() - 1).trim();
        if (base.endsWith("附近")) base = base.substring(0, base.length() - 2).trim();

        String org = extra != null && extra.length() > 0 ? extra
                : (poi == null ? "" : poi.trim());
        org = stripAdminPrefix(org, base);
        String out = base;
        if (org.length() > 0 && !out.contains(org)) out = out + org;   // 已在地址里就不重复拼
        if (!out.endsWith("附近")) out = out + "附近";
        return out;
    }

    /** 有的 ROM 会把区县名粘在公司名前面，去掉这段已经在地址里出现过的行政区前缀 */
    private static String stripAdminPrefix(String org, String base) {
        if (org == null || org.length() < 4 || base == null || base.length() == 0) {
            return org == null ? "" : org;
        }
        for (int i = org.length() - 2; i >= 2; i--) {
            char last = org.charAt(i - 1);
            if (last != '市' && last != '县' && last != '区' && last != '镇') continue;
            String prefix = org.substring(0, i);
            if (base.contains(prefix) && org.length() - i >= 3) return org.substring(i);
        }
        return org;
    }

    // ---------------- 入口 ----------------

    public static void draw(Bitmap bmp, Prefs p, LocationHelper loc) {
        if (p.style == 1) {
            drawPunch(bmp, p, loc);
        } else {
            drawRecord(bmp, p, loc);
        }
    }

    private static float cardX(Prefs p, int w, float cardW) {
        float side = w * 0.005f;
        if (p.pos == 0) return side;
        if (p.pos == 2) return w - cardW - side;
        return (w - cardW) / 2f;
    }

    /** 横图（w>h）水印收一档；16:9 画面更宽更矮，再收一档 */
    private static float landscapeFactor(Prefs p, int w, int h) {
        if (w <= h) return 1f;
        return p.aspect == 1 ? 0.68f : 0.82f;
    }

    private static float cardRatio(Prefs p, int w, int h) {
        return p.cardRatio() * landscapeFactor(p, w, h);
    }

    // ---------------- 样式一：施工记录 ----------------

    private static void drawRecord(Bitmap bmp, Prefs p, LocationHelper loc) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();

        float cardW = w * cardRatio(p, w, h);
        float cx = cardX(p, w, cardW);

        float rowSize = cardW * 0.0345f;
        float titleSize = rowSize * 1.18f;
        float padX = cardW * 0.012f;
        float padY = rowSize * 0.33f;
        float rowH = rowSize * 1.33f;
        float titleH = titleSize * 1.70f;
        float radius = 0f;      // 直角卡片

        String[] labels = labels();
        String[] vals = values(p, loc);

        TextPaint labelPaint = textPaint(rowSize, false);
        TextPaint valuePaint = textPaint(rowSize, false);
        TextPaint titlePaint = textPaint(titleSize, true);
        titlePaint.setTextAlign(Paint.Align.CENTER);
        fade(titlePaint);
        fade(labelPaint);
        fade(valuePaint);

        // 标签列宽：约占卡片宽 24%，和参考图一致
        float labelW = rowSize * 6.6f;
        float valueX = cx + padX + labelW;
        float valueW = cx + cardW - padX - valueX;
        StaticLayout addrLayout = makeLayout(vals[3], valuePaint, (int) valueW);
        float addrBlockH = Math.max(rowH, addrLayout.getHeight() + rowSize * 0.20f);

        float cardH = titleH + padY + rowH * 5 + addrBlockH + padY;
        float cardY = h * 0.970f - cardH;

        Canvas canvas = new Canvas(bmp);

        // 整块水印垫一层 50% 黑底（含标题条区域）
        Paint cardBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardBg.setColor(0x66000000);
        canvas.drawRect(new RectF(cx, cardY, cx + cardW, cardY + cardH), cardBg);

        Paint titleBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        titleBg.setAlpha(WATERMARK_ALPHA);
        titleBg.setColor(colorEnd(p));
        canvas.drawRect(new RectF(cx, cardY, cx + cardW, cardY + titleH), titleBg);

        Paint.FontMetrics tfm = titlePaint.getFontMetrics();
        canvas.drawText(p.title == null || p.title.trim().isEmpty() ? "施工记录" : p.title.trim(),
                cx + cardW / 2f, cardY + titleH / 2f - (tfm.ascent + tfm.descent) / 2f, titlePaint);

        float y = cardY + titleH + padY;
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        for (int i = 0; i < labels.length; i++) {
            float baseline = y + rowH / 2f - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(labels[i], cx + padX, baseline, labelPaint);
            if (i == 3) {
                canvas.save();
                canvas.translate(valueX, y + Math.max(0f, (addrBlockH - addrLayout.getHeight()) / 2f));
                addrLayout.draw(canvas);
                canvas.restore();
                y += addrBlockH;
            } else {
                canvas.drawText(vals[i], valueX, baseline, valuePaint);
                y += rowH;
            }
        }

    }

    // ---------------- 样式二：打卡 ----------------

    private static void drawPunch(Bitmap bmp, Prefs p, LocationHelper loc) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();

        // 打卡比记录版更宽一点（最多到 98%）
        float cardW = w * Math.min(0.98f, p.cardRatio() * 1.12f) * landscapeFactor(p, w, h);
        float cx = cardX(p, w, cardW);

        // 更宽更矮：字号收小、行距压紧
        float rowSize = cardW * 0.030f;
        float padX = cardW * 0.015f;
        float padY = rowSize * 0.62f;
        float gap = rowSize * 0.20f;
        int main = colorSolid(p);

        String[] vals = values(p, loc);
        float contentW = cardW - padX * 2;

        float tagText = rowSize * 1.28f;
        float tagPadX = tagText * 0.55f;
        float tagPadY = tagText * 0.22f;
        float clockSize = rowSize * 1.95f;
        float smallSize = rowSize * 0.86f;

        TextPaint tagPaint = textPaint(tagText, true);
        tagPaint.setColor(Color.WHITE);
        TextPaint clockPaint = textPaint(clockSize, true);
        TextPaint datePaint = textPaint(rowSize * 0.85f, false);
        TextPaint smallPaint = textPaint(smallSize, false);
        TextPaint bodyPaint = textPaint(smallSize, false);
        fade(tagPaint);
        fade(clockPaint);
        fade(datePaint);
        fade(smallPaint);
        fade(bodyPaint);

        float tagW = tagPaint.measureText("打卡") + tagPadX * 2f;
        float tagH = (tagPaint.descent() - tagPaint.ascent()) + tagPadY * 2f;
        float clockH = clockSize * 1.18f;
        float row1H = Math.max(tagH, clockH);

        float smallH = smallSize * 1.45f;
        StaticLayout addrLayout = makeLayout(vals[3], bodyPaint, (int) contentW);
        float addrH = addrLayout.getHeight();

        // 四行：标签+时间+日期 / 天气 / 经纬度 / 地址
        float cardH = padY * 2 + row1H + smallH * 2 + addrH + gap * 2.4f;
        float cardY = h * 0.970f - cardH;

        Canvas canvas = new Canvas(bmp);

        Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardPaint.setColor(0x66000000);   // 与施工记录一致的 40% 黑底
        canvas.drawRoundRect(new RectF(cx, cardY, cx + cardW, cardY + cardH), 0f, 0f, cardPaint);

        // 左侧主色竖条
        Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        barPaint.setColor(main);
        barPaint.setAlpha(WATERMARK_ALPHA);
        float barW = Math.max(3f, cardW * 0.006f);
        canvas.drawRect(new RectF(cx, cardY, cx + barW, cardY + cardH), barPaint);

        float x = cx + padX;
        float y = cardY + padY;

        // —— 第一行：打卡 + 时间 + 日期 + 工程名（右）
        float tagTop = y + (row1H - tagH) / 2f;
        canvas.drawRoundRect(new RectF(x, tagTop, x + tagW, tagTop + tagH),
                tagText * 0.42f, tagText * 0.42f, barPaint);
        canvas.drawText("打卡", x + tagPadX, tagTop + tagPadY - tagPaint.ascent(), tagPaint);

        String clockStr = clockText(p);
        String dateStr = dateText();
        float clockX = x + tagW + rowSize * 0.55f;
        float base1 = y + row1H / 2f - (clockPaint.ascent() + clockPaint.descent()) / 2f;
        canvas.drawText(clockStr, clockX, base1, clockPaint);
        float clockRight = clockX + clockPaint.measureText(clockStr);

        // 工程名放右上角，样式和"打卡"一致（主色圆角底 + 白字）
        String prj = vals[4];
        float prjRight = cx + cardW - padX;
        float tagRadius2 = tagText * 0.42f;
        float prjW = tagPaint.measureText(prj) + tagPadX * 2f;
        boolean prjFits = prjRight - prjW > clockRight + rowSize * 0.4f;

        // 日期：紧跟时间后面，读起来像“15:42:08 2026-10-27 周二”
        float dateW = datePaint.measureText(dateStr);
        float dateX = clockRight + rowSize * 0.45f;
        float limit = (prjFits ? prjRight - prjW : prjRight - smallPaint.measureText(prj))
                - rowSize * 0.30f;
        if (dateX + dateW > limit) {
            // 空间不够：日期先缩一号，再尽量往左收，不压到工程名标签
            datePaint.setTextSize(rowSize * 0.72f);
            dateW = datePaint.measureText(dateStr);
            dateX = Math.max(clockRight + rowSize * 0.30f, limit - dateW);
        }
        canvas.drawText(dateStr, dateX, base1, datePaint);

        if (prjFits) {
            float prjLeft = prjRight - prjW;
            canvas.drawRoundRect(new RectF(prjLeft, tagTop, prjRight, tagTop + tagH),
                    tagRadius2, tagRadius2, barPaint);
            canvas.drawText(prj, prjLeft + tagPadX, tagTop + tagPadY - tagPaint.ascent(), tagPaint);
        } else {
            // 工程名太长放不下时退回小字
            smallPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(prj, prjRight, base1, smallPaint);
            smallPaint.setTextAlign(Paint.Align.LEFT);
        }
        y += row1H + gap;

        // —— 第二行：天气
        canvas.drawText(vals[0], x, y + smallH / 2f - (smallPaint.ascent() + smallPaint.descent()) / 2f, smallPaint);
        y += smallH + gap * 0.6f;

        // —— 第三行：经纬度合并一行
        canvas.drawText("经度 " + vals[1] + "   ·   纬度 " + vals[2],
                x, y + smallH / 2f - (smallPaint.ascent() + smallPaint.descent()) / 2f, smallPaint);
        y += smallH + gap;

        // —— 第四行：地址
        canvas.save();
        canvas.translate(x, y);
        addrLayout.draw(canvas);
        canvas.restore();
    }

    // ---------------- 工具 ----------------

    private static TextPaint textPaint(float size, boolean bold) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL));
        p.setColor(Color.WHITE);
        p.setTextSize(size);
        p.setShadowLayer(size * 0.55f, 0, size * 0.09f, 0xE6000000);
        return p;
    }

    private static StaticLayout makeLayout(String text, TextPaint paint, int width) {
        if (width < 10) width = 10;
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0, 1.0f)
                    .setIncludePad(false)
                    .build();
        }
        return new StaticLayout(text, paint, width, Layout.Alignment.ALIGN_NORMAL, 1.0f, 0, false);
    }
}
