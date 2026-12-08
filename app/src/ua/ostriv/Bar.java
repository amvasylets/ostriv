package ua.ostriv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Свій рядок стану: більший годинник ліворуч (+ значки сповіщень), праворуч Wi-Fi або тип мережі з сигналом і батарея з %.
 * Вікно лежить ПІД системним рядком стану, шторкою й екраном блокування — тому вони його самі перекривають.
 * Стандартні годинник і значки ховає Shizuku (cmd statusbar send-disable-flag).
 */
final class Bar {
    interface Host {
        void onFullscreen(boolean fs);
        /** Дотик до годинника («clock»), Wi-Fi («wifi»), закресленого Wi-Fi («wifioff»), мережі («net»), батареї («bat»). */
        void onBarTap(String what);
        void onBarLong(String what);
        /** Свайп униз від годинника (ліворуч) чи значків (праворуч) — відкрити шторку. */
        void onBarSwipe(boolean right);
    }

    /** Розмір годинника; число в батареї й «4G» — такого самого. */
    static final float TEXT_SP = 17;

    private final Context ctx;
    private final WindowManager wm;
    private final Status st;
    private final Host host;
    private FrameLayout root;
    private LinearLayout left, right, icons;
    private TextClock clock;
    private ImageView wifi, wifiOff;
    /** Прозорі вікна над годинником і значками праворуч — ловлять дотики (решта рядка стану пропускає їх до системи). */
    private FrameLayout touchL, touchR;
    private WindowManager.LayoutParams tlpL, tlpR;
    private boolean touchAdded, swiped;
    /** Показувати тьмяний закреслений Wi-Fi, коли Wi-Fi вимкнено (дотик — увімкнути). */
    boolean wifiOffIcon;
    private TextView net;
    private SignalView sig;
    private BatteryView bat;
    private WindowManager.LayoutParams lp;
    private boolean added, hidden, dark, active;
    private int barH;
    private Rect island;
    boolean showIcons = true, showClock = true;

    Bar(Context c, WindowManager wm, Status st, Host host) {
        this.ctx = c;
        this.wm = wm;
        this.st = st;
        this.host = host;
    }


    boolean added() { return added; }

    boolean visible() { return added && active && !hidden; }

    /** Показувати свої годинник і значки (інакше вікно лише стежить, чи застосунок на весь екран). */
    void setActive(boolean a) {
        if (a == active || root == null) { active = a; return; }
        active = a;
        left.setVisibility(a ? View.VISIBLE : View.GONE);
        right.setVisibility(a ? View.VISIBLE : View.GONE);
        Log.i(IslandService.TAG, "bar active " + a);
    }

    int height() { return barH; }

    /** Показати (якщо є дозвіл «поверх інших застосунків»). */
    boolean show() {
        if (added) return true;
        build();
        hidden = false;
        try {
            wm.addView(root, lp);
            added = true;
            Log.i(IslandService.TAG, "bar shown h=" + barH);
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "bar add failed", t);
            added = false;
        }
        if (added) addTouch();
        update();
        return added;
    }

    // ---- дотики до годинника й значків ----

    private void addTouch() {
        touchL = touchView(false);
        touchR = touchView(true);
        tlpL = touchLp("OstrivBarTouchL");
        tlpR = touchLp("OstrivBarTouchR");
        try {
            wm.addView(touchL, tlpL);
            wm.addView(touchR, tlpR);
            touchAdded = true;
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "bar touch add failed", t);
        }
    }

    private WindowManager.LayoutParams touchLp(String title) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.width = 1;
        p.height = 1;
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setFitInsetsTypes(0);
        p.setTitle(title);
        return p;
    }

    private FrameLayout touchView(final boolean isRight) {
        final FrameLayout v = new FrameLayout(ctx);
        v.setVisibility(View.GONE);
        final android.view.GestureDetector gd = new android.view.GestureDetector(ctx, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(android.view.MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(android.view.MotionEvent e) {
                String w = hit(isRight, e.getRawX());
                if (w != null) host.onBarTap(w);
                return true;
            }
            @Override public void onLongPress(android.view.MotionEvent e) {
                if (swiped) return;
                String w = hit(isRight, e.getRawX());
                if (w != null) host.onBarLong(w);
            }
            @Override public boolean onScroll(android.view.MotionEvent e1, android.view.MotionEvent e2, float dx, float dy) {
                if (!swiped && e1 != null && e2.getRawY() - e1.getRawY() > dp(18)) {
                    swiped = true;
                    host.onBarSwipe(isRight);
                }
                return true;
            }
        });
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View vv, android.view.MotionEvent ev) {
                if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) swiped = false;
                gd.onTouchEvent(ev);
                return true;
            }
        });
        return v;
    }

    /** Що під пальцем (лише видиме й не закрите островом). */
    private String hit(boolean isRight, float x) {
        if (!isRight) return shown(clock) ? "clock" : null;
        View[] vs = {wifiOff, wifi, net, sig, bat};
        String[] ids = {"wifioff", "wifi", "net", "net", "bat"};
        int[] xy = new int[2];
        String best = null;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < vs.length; i++) {
            if (!shown(vs[i])) continue;
            vs[i].getLocationOnScreen(xy);
            float c = xy[0] + vs[i].getWidth() / 2f, d = Math.abs(x - c);
            if (d < bestD && d < vs[i].getWidth() / 2f + dp(10)) { bestD = d; best = ids[i]; }
        }
        return best;
    }

    private boolean shown(View v) {
        return v.getVisibility() == View.VISIBLE && v.getWidth() > 0 && !hits(v);
    }

    /** Поставити вікна дотиків точно над годинником і групою праворуч. */
    private void placeTouch() {
        if (!touchAdded || root == null) return;
        boolean on = added && active && !hidden;
        place(touchL, tlpL, on && shown(clock), clock);
        boolean anyRight = shown(wifiOff) || shown(wifi) || shown(net) || shown(sig) || shown(bat);
        place(touchR, tlpR, on && anyRight, right);
    }

    private void place(FrameLayout tv, WindowManager.LayoutParams p, boolean show, View over) {
        if (show && over.getWidth() > 0) {
            int[] xy = new int[2];
            over.getLocationOnScreen(xy);
            int pad = dp(8);
            int nx = Math.max(0, xy[0] - pad), nw = over.getWidth() + 2 * pad, nh = Math.max(barH, dp(24));
            if (p.x != nx || p.width != nw || p.height != nh || p.y != 0) {
                p.x = nx;
                p.y = 0;
                p.width = nw;
                p.height = nh;
                try { wm.updateViewLayout(tv, p); } catch (Throwable ignored) {}
            }
            if (tv.getVisibility() != View.VISIBLE) tv.setVisibility(View.VISIBLE);
        } else if (tv.getVisibility() != View.GONE) tv.setVisibility(View.GONE);
    }

    void hide() {
        if (!added) return;
        try { wm.removeViewImmediate(root); } catch (Throwable ignored) {}
        if (touchAdded) {
            try { wm.removeViewImmediate(touchL); } catch (Throwable ignored) {}
            try { wm.removeViewImmediate(touchR); } catch (Throwable ignored) {}
            touchAdded = false;
        }
        added = false;
        Log.i(IslandService.TAG, "bar hidden");
    }

    private int dp(float v) { return Ui.dp(ctx, v); }

    private int sysBarHeight() {
        int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? ctx.getResources().getDimensionPixelSize(id) : dp(28);
    }

    private void build() {
        barH = sysBarHeight();
        root = new FrameLayout(ctx);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                // вікна поверх застосунків зазвичай не отримують вставок рядка стану; якщо отримують — уточнюємо висоту
                int top = ins.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top;
                if (top > 0 && top != barH && added) {
                    barH = top;
                    lp.height = barH;
                    try { wm.updateViewLayout(root, lp); } catch (Throwable ignored) {}
                }
                return ins;
            }
        });

        left = Ui.row(ctx);
        clock = new TextClock(ctx);
        clock.setFormat12Hour("h:mm");
        clock.setFormat24Hour("H:mm");
        clock.setIncludeFontPadding(false);
        clock.setTypeface(MEDIUM);
        left.addView(clock, Ui.wrap());
        icons = Ui.row(ctx);
        LinearLayout.LayoutParams il = Ui.wrap();
        il.leftMargin = dp(8);
        left.addView(icons, il);
        root.addView(left, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START | Gravity.CENTER_VERTICAL));

        right = Ui.row(ctx);
        wifiOff = new ImageView(ctx);
        wifiOff.setImageResource(R.drawable.ic_wifi_off);
        wifiOff.setAlpha(0.45f);
        wifiOff.setVisibility(View.GONE);
        right.addView(wifiOff, new LinearLayout.LayoutParams(dp(20), dp(20)));
        wifi = new ImageView(ctx);
        wifi.setImageResource(R.drawable.ic_wifi);
        right.addView(wifi, new LinearLayout.LayoutParams(dp(20), dp(20)));
        net = Ui.text(ctx, "", 14, Color.WHITE, true);
        net.setTypeface(BOLD);
        right.addView(net, Ui.wrap());
        sig = new SignalView(ctx);
        right.addView(sig, new LinearLayout.LayoutParams(dp(20), dp(20)));
        // батарея з відсотками всередині
        bat = new BatteryView(ctx);
        right.addView(bat, new LinearLayout.LayoutParams(dp(40), dp(20)));
        root.addView(right, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END | Gravity.CENTER_VERTICAL));
        applySizes();
        left.setVisibility(active ? View.VISIBLE : View.GONE);
        right.setVisibility(active ? View.VISIBLE : View.GONE);

        // вікно спецможливостей: без дозволу «поверх інших застосунків» і без системного сповіщення про це
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.height = barH;
        lp.x = 0;
        lp.y = 0;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        lp.setTitle("OstrivBar");
        applyColor();
    }

    private static final android.graphics.Typeface MEDIUM = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL);
    private static final android.graphics.Typeface BOLD = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD);

    /**
     * Розмір і місце годинника, мережі й батареї — з налаштувань («Рядок стану: розмір і положення»).
     * За замовчуванням усе заввишки 20 dp (як батарейка), годинник за 22 dp від лівого краю, батарея за 20 dp від правого.
     */
    void applySizes() {
        if (root == null) return;
        int clockH = dp(Prefs.i(ctx, Prefs.SB_CLOCK_SIZE)), netH = dp(Prefs.i(ctx, Prefs.SB_NET_SIZE)), batH = dp(Prefs.i(ctx, Prefs.SB_BAT_SIZE));
        // годинник: цифри заввишки clockH
        clock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizeForHeight(MEDIUM, "0123456789", clockH));
        FrameLayout.LayoutParams ll = (FrameLayout.LayoutParams) left.getLayoutParams();
        ll.leftMargin = dp(Prefs.i(ctx, Prefs.SB_CLOCK_X));
        left.setLayoutParams(ll);
        left.setTranslationY(dp(Prefs.i(ctx, Prefs.SB_CLOCK_Y)));
        // мережа: сам значок Wi-Fi займає ~64% висоти малюнка — малюнок більший, щоб значок був заввишки netH
        int wifiBox = Math.round(netH / 0.64f);
        LinearLayout.LayoutParams wl = (LinearLayout.LayoutParams) wifi.getLayoutParams();
        wl.width = wifiBox;
        wl.height = wifiBox;
        wifi.setLayoutParams(wl);
        LinearLayout.LayoutParams wol = (LinearLayout.LayoutParams) wifiOff.getLayoutParams();
        wol.width = Math.round(wifiBox * 0.85f);
        wol.height = Math.round(wifiBox * 0.85f);
        wol.rightMargin = Math.round(netH * 0.3f);
        wifiOff.setLayoutParams(wol);
        net.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sizeForHeight(BOLD, "4G", netH));
        LinearLayout.LayoutParams sl = (LinearLayout.LayoutParams) sig.getLayoutParams();
        sl.width = Math.round(netH * 1.15f);
        sl.height = netH;
        sl.leftMargin = Math.round(netH * 0.3f);
        sig.setLayoutParams(sl);
        // батарея: ширина вдвічі більша за висоту, число всередині — у тій самій пропорції, що й було (17 на 20 dp)
        LinearLayout.LayoutParams bl = (LinearLayout.LayoutParams) bat.getLayoutParams();
        bl.width = batH * 2;
        bl.height = batH;
        bl.leftMargin = dp(Prefs.i(ctx, Prefs.SB_NET_GAP));
        bat.setLayoutParams(bl);
        bat.setTextPx(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, TEXT_SP, ctx.getResources().getDisplayMetrics())
                * batH / (float) dp(20));
        FrameLayout.LayoutParams rl = (FrameLayout.LayoutParams) right.getLayoutParams();
        rl.rightMargin = dp(Prefs.i(ctx, Prefs.SB_BAT_X));
        right.setLayoutParams(rl);
        right.setTranslationY(dp(Prefs.i(ctx, Prefs.SB_BAT_Y)));
        overlap();
    }

    /** Розмір шрифту, за якого текст (цифри) заввишки рівно h пікселів. */
    private static float sizeForHeight(android.graphics.Typeface tf, String sample, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(tf);
        p.setTextSize(100);
        Rect r = new Rect();
        p.getTextBounds(sample, 0, sample.length(), r);
        return r.height() > 0 ? h * 100f / r.height() : h * 1.4f;
    }

    boolean hiddenNow() { return hidden; }

    /** Сховати (шторка, екран блокування, застосунок на весь екран). Визначає острів за списком вікон. */
    void setHidden(boolean hd) {
        hidden = hd;
        if (root != null) root.setVisibility(hd ? View.INVISIBLE : View.VISIBLE);
        placeTouch();
    }

    /** Темний текст на світлому тлі (визначає острів за знімком верхньої смуги екрана). */
    void setDark(boolean d) {
        if (d == dark) return;
        dark = d;
        Log.i(IslandService.TAG, "bar dark " + d);
        applyColor();
    }

    private void applyColor() {
        if (root == null) return;
        int c = dark ? 0xFF111111 : Color.WHITE;
        int sh = dark ? 0x40FFFFFF : 0x59000000;
        for (TextView t : new TextView[]{clock, net}) {
            t.setTextColor(c);
            t.setShadowLayer(dp(2), 0, 0, sh);
        }
        wifi.setColorFilter(c);
        wifiOff.setColorFilter(c);
        sig.setColor(c);
        bat.setColor(c);
        for (int i = 0; i < icons.getChildCount(); i++) ((ImageView) icons.getChildAt(i)).setColorFilter(c);
    }

    /** Оновити значення (мережа, батарея). */
    void update() {
        if (!added) return;
        boolean w = st.wifi;
        wifi.setVisibility(w ? View.VISIBLE : View.GONE);
        wifiOff.setVisibility(!w && wifiOffIcon && !st.wifiEnabled() ? View.VISIBLE : View.GONE);
        String n = w ? "" : st.netName();
        net.setText(n);
        net.setVisibility(!w && !n.isEmpty() ? View.VISIBLE : View.GONE);
        // мобільний інтернет вимкнено — «4G» тьмяне
        net.setAlpha(st.dataEnabled() ? 1f : 0.4f);
        sig.setVisibility(!w && st.level >= 0 && st.hasSim() ? View.VISIBLE : View.GONE);
        sig.setLevel(st.level);
        bat.setLevel(st.battery, st.charging, st.saver());
        bat.setContentDescription(st.battery >= 0 ? "Батарея " + st.battery + "%" : "Батарея");
        clock.setVisibility(showClock ? View.VISIBLE : View.GONE);
        icons.setVisibility(showIcons ? View.VISIBLE : View.GONE);
        overlap();
    }

    /** Значки сповіщень біля годинника (по одному на застосунок, до 4). */
    void setNotifications(List<StatusBarNotification> list, String self) {
        if (!added) return;
        icons.removeAllViews();
        Set<String> seen = new HashSet<>();
        for (int i = list.size() - 1; i >= 0 && icons.getChildCount() < 4; i--) {
            StatusBarNotification s = list.get(i);
            if (s == null || self.equals(s.getPackageName()) || !seen.add(s.getPackageName())) continue;
            android.app.Notification n = s.getNotification();
            if (n == null) continue;
            Icon ic = n.getSmallIcon();
            Drawable d = ic == null ? null : Item.load(ctx, ic);
            if (d == null) continue;
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(d);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setColorFilter(dark ? 0xFF111111 : Color.WHITE);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(15), dp(15));
            if (icons.getChildCount() > 0) p.leftMargin = dp(5);
            icons.addView(iv, p);
        }
        overlap();
    }

    /** Де зараз таблетка острова (null — немає). Те, що вона перекриває, ховаємо (годинник лишається, якщо вміщається). */
    void setIsland(Rect r) {
        island = r == null ? null : new Rect(r);
        overlap();
    }

    private void overlap() {
        if (!added || root == null) return;
        root.post(new Runnable() {
            @Override public void run() {
                // ховаємо лише те, на що налазить острів: годинник, Wi-Fi, «4G», сигнал, батарею — кожне окремо
                fade(clock, hits(clock));
                fade(wifi, hits(wifi));
                fade(net, hits(net));
                fade(sig, hits(sig));
                fade(bat, hits(bat));
                fade(wifiOff, hits(wifiOff));
                placeTouch();
            }
        });
    }

    private boolean hits(View v) {
        if (island == null || v.getWidth() == 0) return false;
        int[] xy = new int[2];
        v.getLocationOnScreen(xy);
        Rect r = new Rect(xy[0] - dp(6), 0, xy[0] + v.getWidth() + dp(6), Math.max(barH, 1));
        return Rect.intersects(r, island);
    }

    private static void fade(View v, boolean hide) {
        float a = hide ? 0f : 1f;
        if (v.getAlpha() == a) return;
        v.animate().cancel();
        v.animate().alpha(a).setDuration(hide ? 120 : 220).start();
    }

    /** Межі груп ліворуч і праворуч (для сповіщень про перекриття в журналі). */
    String describe() {
        if (!added) return "none";
        int[] a = new int[2], b = new int[2];
        left.getLocationOnScreen(a);
        right.getLocationOnScreen(b);
        return "left " + a[0] + "-" + (a[0] + left.getWidth()) + " right " + b[0] + "-" + (b[0] + right.getWidth());
    }

    // ---- малюнки ----

    /** Чотири смужки сигналу. */
    static final class SignalView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int level = -1, color = Color.WHITE;

        SignalView(Context c) { super(c); }

        void setLevel(int l) { if (l != level) { level = l; invalidate(); } }

        void setColor(int c) { color = c; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), bw = w / 5.5f, gap = (w - 4 * bw) / 3f;
            for (int i = 0; i < 4; i++) {
                float bh = h * (0.36f + 0.213f * i);
                p.setColor(color);
                p.setAlpha(i < Math.max(0, level) ? 255 : 90);
                float x = i * (bw + gap);
                cv.drawRoundRect(new RectF(x, h - bh, x + bw, h), bw / 3, bw / 3, p);
            }
        }
    }

    /** Батарейка з відсотками всередині: число «вирізане» там, де заливка, і світле там, де порожньо. */
    static final class BatteryView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int level = -1, color = Color.WHITE;
        private boolean charging;
        private float textPx;

        BatteryView(Context c) {
            super(c);
            tp.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD));
            tp.setTextAlign(Paint.Align.CENTER);
        }

        private boolean saver;

        void setLevel(int l, boolean ch) { setLevel(l, ch, false); }

        /** saver — економія заряду: батарея жовта, як в Android. */
        void setLevel(int l, boolean ch, boolean sv) {
            if (l == level && ch == charging && sv == saver) return;
            level = l;
            charging = ch;
            saver = sv;
            invalidate();
        }

        void setColor(int c) { color = c; invalidate(); }

        /** Розмір числа (як у годинника); якщо не вміщається — трохи менше. */
        void setTextPx(float px) { textPx = px; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight(), s = Math.max(1.5f, h / 11f);
            float nub = Math.max(2f, h * 0.15f), bodyW = w - nub - s * 0.8f;
            int sc = cv.saveLayer(0, 0, w, h, null);
            // корпус і «носик»
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(s);
            p.setColor(color);
            p.setAlpha(165);
            cv.drawRoundRect(new RectF(s / 2, s / 2, bodyW - s / 2, h - s / 2), h * 0.3f, h * 0.3f, p);
            p.setStyle(Paint.Style.FILL);
            cv.drawRoundRect(new RectF(bodyW + s * 0.4f, h * 0.34f, w, h * 0.66f), nub / 2, nub / 2, p);
            // заливка
            int lv = Math.max(0, Math.min(100, level));
            int fill = charging ? Ui.GREEN : saver ? 0xFFFFD60A : lv <= 15 ? Ui.RED : color;
            p.setColor(fill);
            p.setAlpha(255);
            float in = s * 1.5f;
            float fx = in + (bodyW - 2 * in) * lv / 100f;
            if (lv > 0) cv.drawRoundRect(new RectF(in, in, fx, h - in), h * 0.2f, h * 0.2f, p);
            // число
            if (level >= 0) {
                String t = String.valueOf(level);
                float in2 = bodyW - 2 * in - 2;
                float size = textPx > 0 ? textPx : h * 0.66f;
                tp.setTextSize(size);
                while (size > 6 && (tp.measureText(t) > in2 || -tp.ascent() * 0.78f > h - 2 * in)) {
                    size -= 0.5f;
                    tp.setTextSize(size);
                }
                float ty = h / 2f - (tp.descent() + tp.ascent()) / 2f;
                float tx = bodyW / 2f;
                cv.save();
                cv.clipRect(fx, 0, w, h);
                tp.setXfermode(null);
                tp.setColor(color);
                cv.drawText(t, tx, ty, tp);
                cv.restore();
                cv.save();
                cv.clipRect(0, 0, fx, h);
                boolean colored = fill != color;
                if (saver && !charging) {           // на жовтому — темне число
                    tp.setColor(0xFF1C1C1E);
                } else if (colored) {               // на зеленому / червоному — біле число
                    tp.setColor(Color.WHITE);
                } else {                            // на білому — число «вирізане» (видно тло)
                    tp.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
                }
                cv.drawText(t, tx, ty, tp);
                tp.setXfermode(null);
                cv.restore();
            }
            cv.restoreToCount(sc);
        }
    }
}
