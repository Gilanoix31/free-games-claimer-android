package com.antigem.fgc;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Tiny programmatic-UI toolkit; no AndroidX needed. */
public final class Ui {

    public static final int BG = 0xFF0B0D10;
    public static final int BG_ELEVATED = 0xFF10131A;
    public static final int CARD = 0xFF151922;
    public static final int CARD_HI = 0xFF1B202B;
    public static final int BORDER = 0xFF252B37;
    public static final int TEXT = 0xFFF1F3F7;
    public static final int TEXT_DIM = 0xFFC2C9D6;
    public static final int MUTED = 0xFF8E97A8;
    public static final int FAINT = 0xFF5C6575;
    public static final int GREEN = 0xFF7CE3A5;
    public static final int RED = 0xFFFF8087;
    public static final int AMBER = 0xFFFFC46B;
    public static final int EPIC = 0xFF8DF0B4;
    public static final int PRIME = 0xFF62C7F2;
    public static final int GOG = 0xFFC0A2FF;

    private Ui() { }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static GradientDrawable bg(int color, float radiusDp, int strokeColor, float strokeDp, Context c) {
        GradientDrawable d = bg(color, radiusDp, c);
        d.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        return d;
    }

    public static TextView text(Context c, CharSequence value, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        t.setLineSpacing(dp(c, 2), 1f);
        return t;
    }

    public static TextView label(Context c, CharSequence value, float sp, int color) {
        TextView t = text(c, value, sp, color, false);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    public static TextView button(Context c, CharSequence value, int textColor, int fill,
                                  float radiusDp, float paddingH, float paddingV) {
        TextView t = text(c, value, 13, textColor, true);
        t.setGravity(android.view.Gravity.CENTER);
        t.setPadding(dp(c, paddingH), dp(c, paddingV), dp(c, paddingH), dp(c, paddingV));
        t.setBackground(bg(fill, radiusDp, c));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    public static TextView pill(Context c, CharSequence value, int textColor, int fill) {
        return button(c, value, textColor, fill, 999, 16, 9);
    }

    public static View spacer(Context c, int heightDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, heightDp)));
        return v;
    }

    public static View divider(Context c) {
        View v = new View(c);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.7f)));
        lp.topMargin = dp(c, 12);
        lp.bottomMargin = dp(c, 12);
        v.setLayoutParams(lp);
        v.setBackgroundColor(BORDER);
        return v;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return l;
    }
}
