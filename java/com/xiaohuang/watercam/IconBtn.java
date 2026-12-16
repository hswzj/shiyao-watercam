package com.xiaohuang.watercam;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 带文字说明的圆形/胶囊按钮：上方图标、下方文字。
 * 相机类应用里光靠图标猜功能太费劲，这里每个按钮都直接写明用途。
 */
public class IconBtn extends LinearLayout {

    private ImageView icon;
    private TextView label;
    private boolean compact = false;

    public IconBtn(Context context) {
        this(context, null);
    }

    public IconBtn(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context, attrs);
    }

    private void init(Context context, AttributeSet attrs) {
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setClickable(true);
        setFocusable(true);
        setBackgroundResource(R.drawable.bg_ctrl_btn);

        int iconRes = 0;
        String text = null;
        boolean showLabel = true;
        if (attrs != null) {
            TypedArray ta = context.obtainStyledAttributes(attrs, R.styleable.IconBtn);
            iconRes = ta.getResourceId(R.styleable.IconBtn_ib_icon, 0);
            text = ta.getString(R.styleable.IconBtn_ib_label);
            showLabel = ta.getBoolean(R.styleable.IconBtn_ib_showLabel, true);
            ta.recycle();
        }

        icon = new ImageView(context);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        LayoutParams ilp = new LayoutParams(dp(19), dp(19));
        addView(icon, ilp);

        label = new TextView(context);
        label.setTextColor(0xFFFFFFFF);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        label.setGravity(Gravity.CENTER);
        label.setIncludeFontPadding(false);
        label.setSingleLine(true);
        label.setShadowLayer(3f, 0f, 1f, 0xCC000000);
        LayoutParams tlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(2);
        addView(label, tlp);

        if (iconRes != 0) icon.setImageResource(iconRes);
        if (text != null) label.setText(text);
        if (!showLabel || text == null || text.length() == 0) {
            label.setVisibility(GONE);
        }

        applyStyle(false);
    }

    public void setIconRes(int resId) {
        if (icon != null) icon.setImageResource(resId);
    }

    public void setIconTint(int color) {
        if (icon != null) {
            icon.setImageTintList(android.content.res.ColorStateList.valueOf(color));
        }
    }

    public void setLabelText(String text) {
        if (label == null) return;
        label.setText(text == null ? "" : text);
        label.setVisibility(text == null || text.length() == 0 ? GONE : VISIBLE);
    }

    /** 横屏侧栏用紧凑尺寸，竖屏用常规尺寸 */
    public void setCompact(boolean compact) {
        if (this.compact == compact) return;
        applyStyle(compact);
    }

    private void applyStyle(boolean small) {
        this.compact = small;
        int iconSize = dp(small ? 17 : 19);
        int padH = dp(small ? 7 : 9);
        int padV = dp(small ? 4 : 5);

        LayoutParams ilp = (LayoutParams) icon.getLayoutParams();
        ilp.width = iconSize;
        ilp.height = iconSize;
        icon.setLayoutParams(ilp);

        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, small ? 9f : 9.5f);
        setPadding(padH, padV, padH, padV);
        setMinimumWidth(dp(small ? 44 : 48));
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}