package ua.ostriv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Дрібні помічники для побудови вигляду з коду (без XML-розміток). */
final class Ui {
    static final int WHITE = Color.WHITE;
    static final int TEXT = 0xFFF2F2F7;
    static final int GREY = 0xFFA1A1AA;
    static final int BTN = 0xFF1C1C1E;
    static final int BLUE = 0xFF0A84FF;
    static final int GREEN = 0xFF30D158;
    static final int RED = 0xFFFF453A;
    static final int ORANGE = 0xFFFF9F0A;
    static final int YELLOW = 0xFFFFD60A;
    static final int PURPLE = 0xFF5E5CE6;
    static final int BARS = 0xFF8FB8E8;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    static TextView text(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static TextView oneLine(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = text(c, s, sp, color, bold);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    static Drawable icon(Context c, int res, int color) {
        Drawable d = c.getDrawable(res);
        if (d != null) {
            d = d.mutate();
            d.setTint(color);
        }
        return d;
    }

    static ImageView image(Context c, Drawable d, int sizePx) {
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(d);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return iv;
    }

    /** Кругла картинка (аватар). */
    static ImageView circle(Context c, Drawable d, int sizePx) {
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(d);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        iv.setClipToOutline(true);
        return iv;
    }

    /** Заокруглені кути у будь-якого вигляду. */
    static void clipRound(View v, final float radiusPx) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View vv, Outline o) { o.setRoundRect(0, 0, vv.getWidth(), vv.getHeight(), radiusPx); }
        });
        v.setClipToOutline(true);
    }

    /** Кружечок з літерами (коли немає фото). */
    static TextView letters(Context c, CharSequence name, int sizePx, int bg) {
        TextView t = text(c, initials(name), sizePx > dp(c, 34) ? 15 : 11, WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(bg, sizePx / 2f));
        t.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return t;
    }

    static String initials(CharSequence name) {
        if (name == null) return "•";
        String[] parts = name.toString().trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            int cp = p.codePointAt(0);
            if (Character.isLetterOrDigit(cp)) sb.appendCodePoint(Character.toUpperCase(cp));
            if (sb.length() >= 2) break;
        }
        return sb.length() == 0 ? "•" : sb.toString();
    }

    static ImageButton iconButton(Context c, int res, int iconColor, int bg, int sizePx, int iconPx, String desc) {
        ImageButton b = new ImageButton(c);
        b.setImageDrawable(icon(c, res, iconColor));
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Math.max(0, (sizePx - iconPx) / 2);
        b.setPadding(pad, pad, pad, pad);
        b.setBackground(bg == 0 ? null : round(bg, sizePx / 2f));
        b.setContentDescription(desc);
        b.setLayoutParams(new LinearLayout.LayoutParams(sizePx, sizePx));
        return b;
    }

    static Button pillButton(Context c, CharSequence label) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(WHITE);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setBackground(round(BTN, dp(c, 14)));
        b.setStateListAnimator(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(c, 44), 1f);
        b.setLayoutParams(lp);
        return b;
    }

    static View space(Context c, int w, int h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        return v;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, w);
    }

    static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    static ColorStateList csl(int color) {
        return ColorStateList.valueOf(color);
    }
}
