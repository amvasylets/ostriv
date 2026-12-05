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

    interface Host {
        void onTap();
        void onDoubleTap();
        void onLongPress();
        void onOutside();
        void onUserTouch();
    }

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
    private boolean added, focusable;
    private int kind = HIDDEN;
    private String id = "", geoSig = "";
    String anim = "iphone", size = "tight";

    IslandWindow(Context c, WindowManager wm, Host h) {
        this.ctx = c;
        this.wm = wm;
        this.host = h;
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { host.onTap(); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { host.onDoubleTap(); return true; }
            @Override public void onLongPress(MotionEvent e) { host.onLongPress(); }
        });
        root = new FrameLayout(c) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    if (kind == EXPANDED) host.onOutside();
                    return false;
                }
                if (kind != EXPANDED) {
                    gd.onTouchEvent(ev);
                    return true;
                }
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) host.onUserTouch();
                return super.dispatchTouchEvent(ev);
            }
        };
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

    int kind() { return kind; }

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
        int pillH = Math.max(dp(34), (g.side == TOP ? g.cam.height() : g.cam.width()) + dp(14));
        int camAcross = g.side == TOP ? g.cam.width() : g.cam.height();
        int pillW = "wide".equals(size) ? Math.max(dp(240), camAcross + dp(170)) : Math.max(dp(200), camAcross + dp(140));
        FrameLayout f = new FrameLayout(ctx);
        int x, y, aStart, bEnd;
        if (g.side == TOP) {
            x = clamp(g.cam.centerX() - pillW / 2, dp(4), g.sw - pillW - dp(4));
            y = Math.max(0, g.cam.centerY() - pillH / 2);
            aStart = dp(6);
            bEnd = dp(14);
        } else if (g.side == LEFT) {
            x = Math.max(0, g.cam.left - dp(7));
            y = clamp(g.cam.centerY() - pillH / 2, 0, g.sh - pillH);
            aStart = g.cam.right - x + dp(8);
            bEnd = dp(14);
        } else {
            x = Math.min(g.sw - pillW, g.cam.right + dp(7) - pillW);
            y = clamp(g.cam.centerY() - pillH / 2, 0, g.sh - pillH);
            aStart = dp(8);
            bEnd = x + pillW - g.cam.left + dp(8);
        }
        FrameLayout.LayoutParams la = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
        la.leftMargin = aStart;
        FrameLayout.LayoutParams lb = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        lb.rightMargin = bEnd;
        if (a != null) f.addView(a, la);
        if (b != null) f.addView(b, lb);
        set(f, pillW, pillH, x, y, pillH / 2f, COMPACT, newId, g, false);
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
        card.setBackground(newKind == IDLE ? null : Ui.round(Color.BLACK, radius));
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
        Log.i(IslandService.TAG, "show " + newId);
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

    private static int clamp(int v, int lo, int hi) {
        return hi < lo ? lo : Math.max(lo, Math.min(hi, v));
    }
}
