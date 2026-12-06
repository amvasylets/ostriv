package ua.ostriv;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ScrollView;

/** Вікно острова поверх усього: розмір і положення навколо камери, анімація, дотики. */
final class IslandWindow {
    static final int HIDDEN = 0, IDLE = 1, COMPACT = 2, EXPANDED = 3;
    static final int TOP = 0, LEFT = 1, RIGHT = 2;

    static final int SW_LEFT = 1, SW_RIGHT = 2, SW_DOWN = 3, SW_UP = 4;

    interface Host {
        void onTap();
        void onDoubleTap();
        void onLongPress();
        void onSwipe(int dir);
        void onPulledDown();
        void onOutside();
        void onUserTouch();
        /** Таблетка зайняла місце (null — нічого не займає). */
        void onBounds(int kind, Rect r);
        /** Палець веде по таблетці вбік (гучність): 0 — почали, 1 — рух, 2 — відпустили. */
        void onDrag(int phase, float dx);
    }

    static final int NORMAL = 0, NARROW = 1, WIDE = 2;
    static final int DRAG_START = 0, DRAG_MOVE = 1, DRAG_END = 2;

    /** Розмір екрана і де камера (у поточному повороті). */
    static final class Geo {
        int sw, sh, side;
        Rect cam;
        boolean landscape;

        String sig() { return sw + "x" + sh + ":" + cam.toShortString() + ":" + side; }
    }

    /** Прокрутка з обмеженою висотою (для довгого тексту). */
    static final class MaxScroll extends ScrollView {
        private final int max;

        MaxScroll(Context c, int max) {
            super(c);
            this.max = max;
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override protected void onMeasure(int w, int h) {
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
        }
    }

    private final Context ctx;
    private final WindowManager wm;
    private final Host host;
    private final FrameLayout root;
    private final FrameLayout card;
    private final WindowManager.LayoutParams lp;
    private final GestureDetector gd;
    private float downX, downY;
    private boolean moved, dragging;
    private int zone;
    /** Розмір таблетки з налаштувань (dp): ширина, зсув верхнього й нижнього краю, зсув убік. */
    int sizeW = Prefs.DEF_W, sizeTop, sizeBottom, sizeX;
    /** Наступна таблетка: вузька / звичайна / широка; чи можна вести пальцем убік (гучність у плеєрі). */
    int nextSize = NORMAL;
    boolean nextDrag;
    private boolean dragMode;
    private boolean added, focusable;
    private int kind = HIDDEN;
    private String id = "", geoSig = "", lastIns = "";
    String anim = "iphone";
    /** Вигляд наступного показу: колір тла, обвідка (тривога), ширша таблетка (гучність). Скидається після показу. */
    int nextBg = Color.BLACK, nextStroke = 0, nextWidth = 0;

    IslandWindow(Context c, WindowManager wm, Host h) {
        this.ctx = c;
        this.wm = wm;
        this.host = h;
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { if (!moved) host.onTap(); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { if (!moved) host.onDoubleTap(); return true; }
            @Override public void onLongPress(MotionEvent e) { if (!moved) host.onLongPress(); }
        });
        root = new FrameLayout(c) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_OUTSIDE) {
                    if (kind == EXPANDED) host.onOutside();
                    return false;
                }
                track(ev);
                if (kind != EXPANDED) {
                    gd.onTouchEvent(ev);
                    return true;
                }
                if (a == MotionEvent.ACTION_DOWN) host.onUserTouch();
                return super.dispatchTouchEvent(ev);
            }
        };
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets ins) {
                String d = "island insets vis=" + ins.isVisible(android.view.WindowInsets.Type.statusBars())
                        + " top=" + ins.getInsets(android.view.WindowInsets.Type.statusBars()).top;
                if (!d.equals(lastIns)) { lastIns = d; Log.i(IslandService.TAG, d); }
                return ins;
            }
        });
        card = new FrameLayout(c);
        root.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, baseFlags(false), PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        lp.setTitle("Ostriv");
        lp.width = 1;
        lp.height = 1;
    }

    private static int baseFlags(boolean expanded) {
        int f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        if (expanded) f |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        return f;
    }

    private int dp(float v) { return Ui.dp(ctx, v); }

    /** Свайпи рахуємо самі (за відстанню від дотику до відпускання) — так надійніше, ніж за швидкістю. */
    private void track(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getRawX();
                downY = ev.getRawY();
                moved = false;
                dragging = false;
                // де торкнулися таблетки: −1 — лівий край, 1 — правий, 0 — середина
                zone = 0;
                if (kind == COMPACT && lp.width > dp(120)) {
                    if (downX - lp.x < dp(44)) zone = -1;
                    else if (lp.x + lp.width - downX < dp(44)) zone = 1;
                }
                Log.i(IslandService.TAG, "touch " + kind + " " + (int) downX + "," + (int) downY);
                break;
            case MotionEvent.ACTION_MOVE: {
                float mx = ev.getRawX() - downX, my = ev.getRawY() - downY;
                if (Math.abs(mx) > dp(12) || Math.abs(my) > dp(12)) moved = true;
                if (dragMode && kind == COMPACT && !dragging && Math.abs(mx) > dp(10) && Math.abs(mx) > Math.abs(my) * 1.2f) {
                    dragging = true;
                    moved = true;
                    host.onDrag(DRAG_START, mx);
                } else if (dragging) host.onDrag(DRAG_MOVE, mx);
                break;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) {
                    dragging = false;
                    host.onDrag(DRAG_END, ev.getRawX() - downX);
                    break;
                }
                float dx = ev.getRawX() - downX, dy = ev.getRawY() - downY;
                int d = 0;
                if (Math.abs(dx) > Math.abs(dy) * 1.4f && Math.abs(dx) > dp(48)) d = dx < 0 ? SW_LEFT : SW_RIGHT;
                else if (Math.abs(dy) > Math.abs(dx) * 1.4f && Math.abs(dy) > (kind == EXPANDED ? dp(48) : dp(20))) d = dy > 0 ? SW_DOWN : SW_UP;
                if (d != 0) {
                    moved = true;
                    final int dir = d;
                    root.post(new Runnable() { @Override public void run() { host.onSwipe(dir); } });
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                // Рух униз від рядка стану забирає собі система (шторка). На таблетці це означає «відкрити острів».
                Log.i(IslandService.TAG, "touch cancelled");
                if (dragging) {
                    dragging = false;
                    host.onDrag(DRAG_END, ev.getRawX() - downX);
                } else if (kind == COMPACT) {
                    moved = true;
                    root.post(new Runnable() { @Override public void run() { host.onPulledDown(); } });
                }
                break;
            default:
                break;
        }
    }

    int kind() { return kind; }

    /** Де був дотик: −1 — лівий край таблетки, 1 — правий, 0 — середина. */
    int zone() { return zone; }

    boolean dragging() { return dragging; }

    /** Те саме вже показано (тоді досить оновити числа, без перебудови). */
    boolean current(String newId, Geo g) {
        return added && kind != HIDDEN && id.equals(newId) && geoSig.equals(g.sig());
    }

    void forceRebuild() { id = ""; }

    int headerGap(Geo g) { return g.side == TOP ? g.cam.width() + dp(24) : dp(8); }

    // ---- стани ----

    void hide() {
        if (!added || kind == HIDDEN) return;
        kind = HIDDEN;
        id = "";
        card.animate().cancel();
        root.setVisibility(View.GONE);
        lp.flags = baseFlags(false) | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        lp.width = 1;
        lp.height = 1;
        focusable = false;
        safeUpdate();
        Log.i(IslandService.TAG, "hide");
        host.onBounds(HIDDEN, null);
    }

    void remove() {
        if (!added) return;
        try { wm.removeViewImmediate(root); } catch (Throwable ignored) {}
        added = false;
        kind = HIDDEN;
        id = "";
    }

    /** Нічого не показуємо, але ловимо дотики до камери. */
    void idle(Geo g) {
        if (current("idle", g)) return;
        View v = new View(ctx);
        int pad = dp(10);
        set(v, g.cam.width() + 2 * pad, g.cam.height() + 2 * pad, g.cam.left - pad, Math.max(0, g.cam.top - pad), 0, IDLE, "idle", g, false);
    }

    /** Таблетка навколо камери: a — ліворуч (або після камери в горизонталі), b — праворуч. */
    void compact(String newId, Geo g, View a, View b) {
        int aw = mw(a), ah = mh(a), bw = mw(b), bh = mh(b);
        int sizeKind = nextSize;
        nextSize = NORMAL;
        dragMode = nextDrag;
        nextDrag = false;
        int pillW, pillH, x, y, aStart, bEnd;
        if (g.side == TOP) {
            int pad = dp(5);
            int top = g.cam.top - pad + dp(sizeTop), bottom = g.cam.bottom + pad + dp(sizeBottom);
            y = Math.max(0, top);
            pillH = Math.max(dp(22), bottom - y);
            aStart = Math.max(dp(3), (pillH - ah) / 2);
            bEnd = Math.max(dp(3), (pillH - bh) / 2);
            int half = Math.max(aStart + aw, bEnd + bw) + dp(7);
            int content = g.cam.width() + 2 * half;
            pillW = sizeKind == NARROW ? content
                    : sizeKind == WIDE ? Math.max(content, dp(sizeW + 100)) : Math.max(content, dp(sizeW));
            if (nextWidth > 0) pillW = Math.max(pillW, nextWidth);
            pillW = Math.min(pillW, g.sw - dp(8));
            x = clamp(g.cam.centerX() - pillW / 2 + dp(sizeX), dp(4), g.sw - pillW - dp(4));
        } else {
            pillH = Math.max(dp(30), g.cam.width() + dp(10));
            aStart = Math.max(dp(3), (pillH - ah) / 2);
            bEnd = Math.max(dp(3), (pillH - bh) / 2);
            int camPart = g.cam.height() + dp(7) + dp(8);
            int content = camPart + aw + dp(12) + bw + bEnd;
            pillW = sizeKind == NARROW ? content
                    : sizeKind == WIDE ? Math.max(content, dp(sizeW + 100)) : Math.max(content, dp(sizeW));
            if (nextWidth > 0) pillW = Math.max(pillW, nextWidth);
            pillW = Math.min(pillW, g.sw - dp(8));
            y = clamp(g.cam.centerY() - pillH / 2, 0, g.sh - pillH);
            if (g.side == LEFT) {
                x = Math.max(0, g.cam.left - dp(7));
                aStart = g.cam.right - x + dp(8);
            } else {
                x = Math.min(g.sw - pillW, g.cam.right + dp(7) - pillW);
                aStart = Math.max(dp(4), aStart);
                bEnd = x + pillW - g.cam.left + dp(8);
            }
        }
        FrameLayout f = new FrameLayout(ctx);
        // розмір значків зберігаємо (інакше аватар займає всю таблетку)
        FrameLayout.LayoutParams la = new FrameLayout.LayoutParams(w(a), h(a), Gravity.START | Gravity.CENTER_VERTICAL);
        la.leftMargin = aStart;
        FrameLayout.LayoutParams lb = new FrameLayout.LayoutParams(w(b), h(b), Gravity.END | Gravity.CENTER_VERTICAL);
        lb.rightMargin = bEnd;
        if (a != null) f.addView(a, la);
        if (b != null) f.addView(b, lb);
        set(f, pillW, pillH, x, y, pillH / 2f, COMPACT, newId, g, false);
    }

    private static int mw(View v) {
        if (v == null) return 0;
        int w = w(v);
        if (w > 0) return w;
        v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredWidth();
    }

    private static int mh(View v) {
        if (v == null) return 0;
        int h = h(v);
        if (h > 0) return h;
        v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    /** Розгорнутий острів із довільним вмістом. */
    void expanded(String newId, Geo g, View content) {
        int w, x, y;
        int pl = dp(16), pr = dp(16);
        if (g.side == TOP) {
            w = Math.min(g.sw - dp(20), dp(420));
            x = clamp(g.cam.centerX() - w / 2, dp(10), g.sw - w - dp(10));
            y = Math.max(dp(4), g.cam.top - dp(10));
        } else if (g.side == LEFT) {
            w = Math.min(dp(440), (int) (g.sw * 0.55f));
            x = Math.max(0, g.cam.left - dp(10));
            y = clamp(g.cam.centerY() - dp(44), dp(4), Math.max(dp(4), g.sh - dp(280)));
            pl = g.cam.right - x + dp(16);
        } else {
            w = Math.min(dp(440), (int) (g.sw * 0.55f));
            x = Math.max(0, Math.min(g.sw - w, g.cam.right + dp(10) - w));
            y = clamp(g.cam.centerY() - dp(44), dp(4), Math.max(dp(4), g.sh - dp(280)));
            pr = x + w - g.cam.left + dp(16);
        }
        content.setPadding(pl, dp(12), pr, dp(16));
        set(content, w, ViewGroup.LayoutParams.WRAP_CONTENT, x, y, g.landscape ? dp(30) : dp(34), EXPANDED, newId, g, true);
    }

    /** Поле відповіді: вікну треба дозволити клавіатуру. */
    void setFocusable(boolean f) {
        if (!added || focusable == f) return;
        focusable = f;
        if (f) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        safeUpdate();
    }

    // ---- спільне ----

    private void set(View v, int w, int h, int x, int y, float radius, int newKind, String newId, Geo g, boolean expanded) {
        int fromW = (added && kind != HIDDEN && kind != IDLE) ? card.getWidth() : 0;
        int fromH = (added && kind != HIDDEN && kind != IDLE) ? card.getHeight() : 0;
        card.animate().cancel();
        card.setScaleX(1f);
        card.setScaleY(1f);
        card.setAlpha(1f);
        card.removeAllViews();
        int ch = h == ViewGroup.LayoutParams.WRAP_CONTENT ? ViewGroup.LayoutParams.WRAP_CONTENT : h;
        card.setLayoutParams(new FrameLayout.LayoutParams(w, ch));
        card.addView(v, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ch == ViewGroup.LayoutParams.WRAP_CONTENT ? ViewGroup.LayoutParams.WRAP_CONTENT : ViewGroup.LayoutParams.MATCH_PARENT));
        if (newKind == IDLE) card.setBackground(null);
        else {
            android.graphics.drawable.GradientDrawable bg = Ui.round(nextBg, radius);
            if (nextStroke != 0) bg.setStroke(dp(1.5f), nextStroke);
            card.setBackground(bg);
        }
        nextBg = Color.BLACK;
        nextStroke = 0;
        nextWidth = 0;
        if (newKind != IDLE) Ui.clipRound(card, radius);
        else card.setClipToOutline(false);
        lp.flags = baseFlags(expanded);
        focusable = false;
        lp.width = w;
        lp.height = h;
        lp.x = x;
        lp.y = y;
        root.setVisibility(View.VISIBLE);
        if (!added) {
            try {
                wm.addView(root, lp);
                added = true;
            } catch (Throwable t) {
                Log.e(IslandService.TAG, "addView failed", t);
                return;
            }
        } else safeUpdate();
        boolean changedKind = kind != newKind;
        kind = newKind;
        id = newId;
        geoSig = g.sig();
        Log.i(IslandService.TAG, "show " + newId + " @" + x + "," + y + " " + w + "x" + h);
        if (newKind != COMPACT) dragMode = false;
        host.onBounds(newKind, newKind == IDLE ? null : new Rect(x, y, x + w, y + (h > 0 ? h : dp(200))));
        if (newKind != IDLE && (changedKind || fromW == 0)) animate(fromW, fromH, g.cam.centerX() - x, g.cam.centerY() - y);
    }

    private void animate(final int fromW, final int fromH, final float px, final float py) {
        if ("none".equals(anim)) return;
        final boolean fast = "fast".equals(anim);
        final long dur = fast ? 170 : 430;
        card.setAlpha(0f);
        card.post(new Runnable() {
            @Override public void run() {
                int w = card.getWidth(), h = card.getHeight();
                if (w == 0 || h == 0) { card.setAlpha(1f); return; }
                float sx = fromW > 0 ? Math.min(1.12f, (float) fromW / w) : 0.45f;
                float sy = fromH > 0 ? Math.min(1.12f, (float) fromH / h) : 0.45f;
                card.setPivotX(px);
                card.setPivotY(py);
                card.setScaleX(sx);
                card.setScaleY(sy);
                card.setAlpha(1f);
                card.animate().scaleX(1f).scaleY(1f).setDuration(dur)
                        .setInterpolator(fast ? new DecelerateInterpolator() : new OvershootInterpolator(0.7f)).start();
                View c = card.getChildAt(0);
                if (c != null) {
                    c.setAlpha(0f);
                    c.animate().alpha(1f).setStartDelay(dur / 4).setDuration(dur * 2 / 3).start();
                }
            }
        });
    }

    private void safeUpdate() {
        if (!added) return;
        try { wm.updateViewLayout(root, lp); } catch (Throwable t) { Log.w(IslandService.TAG, "update failed", t); }
    }

    private static int w(View v) {
        ViewGroup.LayoutParams p = v == null ? null : v.getLayoutParams();
        return p == null ? ViewGroup.LayoutParams.WRAP_CONTENT : p.width;
    }

    private static int h(View v) {
        ViewGroup.LayoutParams p = v == null ? null : v.getLayoutParams();
        return p == null ? ViewGroup.LayoutParams.WRAP_CONTENT : p.height;
    }

    private static int clamp(int v, int lo, int hi) {
        return hi < lo ? lo : Math.max(lo, Math.min(hi, v));
    }
}
