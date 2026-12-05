package ua.ostriv;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.MediaStore;
import android.service.notification.StatusBarNotification;
import android.telecom.TelecomManager;
import android.text.InputType;
import android.util.Log;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Сам острів: спеціальні можливості дають право малювати поверх усього (і на заблокованому екрані). */
public class IslandService extends AccessibilityService
        implements IslandWindow.Host, SharedPreferences.OnSharedPreferenceChangeListener {
    static final String TAG = "Ostriv";
    static volatile IslandService inst;

    private static final long EXPAND_MS = 7000, PENDING_MS = 20000, CHARGE_MS = 4000, MEDIA_PAUSED_MS = 10 * 60000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private KeyguardManager km;
    private DisplayManager dm;
    private Display display;
    private IslandWindow win;

    // що зараз є
    private Item expanded, callIn, callOn, timer;
    private boolean hold, mediaExpanded, lockMediaCollapsed, locked, screenOn = true, ringMuted, started;
    private long expandedUntil, pendingUntil, chargingUntil, mediaPlayingAt;
    private int chargingPct;
    private final LinkedHashMap<String, Item> pending = new LinkedHashMap<>();
    private final Set<String> seen = new HashSet<>();
    private String compactKind = "idle";

    // ліхтарик
    private CameraManager camMgr;
    private String torchId;
    private boolean torchOn;

    // плеєр
    private MediaSessionManager msm;
    private MediaController media;
    private SeekBar seek;
    private TextView tPos, tRem;
    private ImageButton playBtn;
    private boolean seeking;
    private final List<View> bars = new ArrayList<>();

    // ---------------- життєвий цикл ----------------

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        inst = this;
        try {
            start();
        } catch (Throwable t) {
            Log.e(TAG, "start failed", t);
        }
    }

    private void start() {
        km = getSystemService(KeyguardManager.class);
        dm = getSystemService(DisplayManager.class);
        display = dm.getDisplay(Display.DEFAULT_DISPLAY);
        win = new IslandWindow(this, getSystemService(android.view.WindowManager.class), this);
        readLook();
        locked = km.isKeyguardLocked();
        PowerManager pm = getSystemService(PowerManager.class);
        screenOn = pm == null || pm.isInteractive();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(Intent.ACTION_POWER_CONNECTED);
        f.addAction(Intent.ACTION_POWER_DISCONNECTED);
        registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
        dm.registerDisplayListener(displayL, h);
        setupTorch();
        Prefs.get(this).registerOnSharedPreferenceChangeListener(this);
        started = true;
        onListenerReady();
        CleanupReceiver.schedule(this);
        CleanupReceiver.runAsync(this);
        Log.i(TAG, "service connected");
    }

    /** Доступ до сповіщень з'явився (або сервіс щойно запустився). */
    void onListenerReady() {
        if (!started) return;
        attachMedia();
        scanActive();
        applyTweaks();
        render();
    }

    @Override public boolean onUnbind(Intent intent) {
        stop();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        stop();
        super.onDestroy();
    }

    private void stop() {
        if (!started) return;
        started = false;
        inst = null;
        try { Tweaks.setHeadsUp(this, true); } catch (Throwable ignored) {}
        try { Tweaks.resetStatusBar(); } catch (Throwable ignored) {}
        try { unregisterReceiver(rx); } catch (Throwable ignored) {}
        try { dm.unregisterDisplayListener(displayL); } catch (Throwable ignored) {}
        try { if (camMgr != null) camMgr.unregisterTorchCallback(torchCb); } catch (Throwable ignored) {}
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessionsL); } catch (Throwable ignored) {}
        try { if (media != null) media.unregisterCallback(mediaCb); } catch (Throwable ignored) {}
        try { Prefs.get(this).unregisterOnSharedPreferenceChangeListener(this); } catch (Throwable ignored) {}
        h.removeCallbacksAndMessages(null);
        if (win != null) win.remove();
        restoreRinger();
        Log.i(TAG, "service stopped");
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (km == null) return;
        boolean l = km.isKeyguardLocked();
        if (l != locked) {
            locked = l;
            if (!l) lockMediaCollapsed = false;
            applyTweaks();
            render();
        }
    }

    @Override public void onInterrupt() {}

    @Override public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        readLook();
        applyTweaks();
        if (win != null) win.forceRebuild();
        render();
    }

    private void readLook() {
        if (win == null) return;
        win.anim = Prefs.s(this, Prefs.ANIM);
        win.size = Prefs.s(this, Prefs.SIZE);
    }

    /** Системні зміни відповідно до налаштувань. */
    private void applyTweaks() {
        boolean on = Prefs.b(this, Prefs.ENABLED);
        boolean listener = NotifListener.inst != null;
        Tweaks.setHeadsUp(this, !(on && listener && Prefs.b(this, Prefs.NOTIF_SHOW) && Prefs.b(this, Prefs.HIDE_HEADS_UP)));
        String shade = Prefs.s(this, Prefs.SHADE_BLOCK);
        boolean block = on && ("always".equals(shade) || ("lock".equals(shade) && locked));
        Tweaks.statusBar(block, on && Prefs.b(this, Prefs.HIDE_NOTIF_ICONS), on && Prefs.b(this, Prefs.HIDE_CLOCK));
    }

    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (a == null) return;
            switch (a) {
                case Intent.ACTION_SCREEN_OFF:
                    screenOn = false;
                    expanded = null;
                    hold = false;
                    mediaExpanded = false;
                    lockMediaCollapsed = false;
                    // шторку блокуємо одразу, щоб на увімкненому заблокованому екрані її вже не можна було відкрити
                    if (km != null && km.isDeviceSecure()) locked = true;
                    if (win != null) win.setFocusable(false);
                    applyTweaks();
                    break;
                case Intent.ACTION_SCREEN_ON:
                    screenOn = true;
                    locked = km != null && km.isKeyguardLocked();
                    applyTweaks();
                    break;
                case Intent.ACTION_USER_PRESENT:
                    locked = false;
                    lockMediaCollapsed = false;
                    applyTweaks();
                    break;
                case Intent.ACTION_POWER_CONNECTED:
                    BatteryManager bm = getSystemService(BatteryManager.class);
                    chargingPct = bm == null ? 0 : bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    chargingUntil = SystemClock.uptimeMillis() + CHARGE_MS;
                    tick();
                    break;
                case Intent.ACTION_POWER_DISCONNECTED:
                    chargingUntil = 0;
                    break;
            }
            render();
        }
    };

    private final DisplayManager.DisplayListener displayL = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) { if (id == Display.DEFAULT_DISPLAY) render(); }
    };

    // ---------------- сповіщення ----------------

    private void scanActive() {
        for (StatusBarNotification sbn : NotifListener.active()) {
            if (getPackageName().equals(sbn.getPackageName())) continue;
            Item it = Item.from(this, sbn, false);
            if (it == null) continue;
            if (it.type == Item.CALL_IN) callIn = it;
            else if (it.type == Item.CALL_ON) callOn = it;
            else if (it.type == Item.TIMER) timer = it;
            else seen.add(it.key);   // старі повідомлення не вистрибують
        }
    }

    void onPosted(StatusBarNotification sbn, int importance) {
        if (!started) return;
        String pkg = sbn.getPackageName();
        if (getPackageName().equals(pkg)) return;
        Item it = Item.from(this, sbn, Prefs.b(this, Prefs.SHOW_IMAGES));
        if (it == null) {
            onRemoved(sbn.getKey());
            return;
        }
        if (it.type == Item.CALL_IN) {
            callIn = it;
            mediaExpanded = false;
            render();
            return;
        }
        if (it.type == Item.CALL_ON) {
            if (callIn != null && callIn.key.equals(it.key)) callIn = null;
            callOn = it;
            render();
            return;
        }
        if (it.type == Item.TIMER) {
            timer = it;
            render();
            return;
        }
        // звичайне повідомлення
        if (!Prefs.b(this, Prefs.NOTIF_SHOW)) return;
        if ("android".equals(pkg) || "com.android.systemui".equals(pkg)) return;
        if (importance < NotificationManager.IMPORTANCE_DEFAULT) return;
        if (Prefs.excluded(this).contains(pkg)) return;
        if (seen.size() > 400) seen.clear();
        boolean again = !seen.add(it.key);
        if (again && it.onlyAlertOnce) {               // тихе оновлення того самого сповіщення
            if (pending.containsKey(it.key)) pending.put(it.key, it);
            if (expanded != null && expanded.key.equals(it.key) && !hold) {
                expanded = it;
                win.forceRebuild();
                render();
            }
            return;
        }
        pending.remove(it.key);
        pending.put(it.key, it);
        long now = SystemClock.uptimeMillis();
        pendingUntil = now + PENDING_MS;
        if (!locked && !(expanded != null && hold)) {
            expanded = it;
            hold = false;
            expandedUntil = now + EXPAND_MS;
            win.forceRebuild();
        }
        render();
        tick();
    }

    void onRemoved(String key) {
        if (!started || key == null) return;
        if (callIn != null && key.equals(callIn.key)) { callIn = null; restoreRinger(); }
        if (callOn != null && key.equals(callOn.key)) { callOn = null; restoreRinger(); }
        if (timer != null && key.equals(timer.key)) timer = null;
        pending.remove(key);
        seen.remove(key);
        if (expanded != null && key.equals(expanded.key) && !hold) collapseNotif();
        render();
    }

    private void collapseNotif() {
        expanded = null;
        hold = false;
        if (win != null) win.setFocusable(false);
    }

    /** Таймер: згортання розгорнутого сповіщення й прибирання старих. */
    private final Runnable tickR = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            if (expanded != null && !hold && now >= expandedUntil) collapseNotif();
            if (!pending.isEmpty() && now >= pendingUntil) pending.clear();
            render();
            tick();
        }
    };

    private void tick() {
        h.removeCallbacks(tickR);
        long now = SystemClock.uptimeMillis(), next = Long.MAX_VALUE;
        if (expanded != null && !hold) next = Math.min(next, expandedUntil);
        if (!pending.isEmpty()) next = Math.min(next, pendingUntil);
        if (chargingUntil > now) next = Math.min(next, chargingUntil);
        if (next != Long.MAX_VALUE) h.postDelayed(tickR, Math.max(50, next - now + 20));
    }

    /** Показати пробне сповіщення (кнопка «Перевірити острів»). */
    void demo() {
        Item it = new Item();
        it.type = Item.MESSAGE;
        it.key = "demo";
        it.pkg = getPackageName();
        it.postTime = System.currentTimeMillis();
        it.title = "Острів працює";
        it.app = "Острів";
        it.text = "Так виглядатиме сповіщення: увесь текст, картинка і поле для відповіді. "
                + "Натисни поза островом, щоб згорнути, або на камеру — щоб розгорнути знову.";
        it.appIcon = getDrawable(R.mipmap.ic_launcher);
        pending.remove(it.key);
        pending.put(it.key, it);
        long now = SystemClock.uptimeMillis();
        pendingUntil = now + PENDING_MS;
        expanded = it;
        hold = false;
        expandedUntil = now + EXPAND_MS;
        if (win != null) win.forceRebuild();
        render();
        tick();
    }

    // ---------------- плеєр ----------------

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsL = new MediaSessionManager.OnActiveSessionsChangedListener() {
        @Override public void onActiveSessionsChanged(List<MediaController> list) { pickMedia(list); }
    };

    private final MediaController.Callback mediaCb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) {
            if (media != null && playing(media)) mediaPlayingAt = SystemClock.elapsedRealtime();
            else refreshSessions();
            render();
        }
        @Override public void onMetadataChanged(MediaMetadata m) { render(); }
        @Override public void onSessionDestroyed() { refreshSessions(); }
    };

    private void attachMedia() {
        try {
            if (msm == null) msm = getSystemService(MediaSessionManager.class);
            ComponentName cn = new ComponentName(this, NotifListener.class);
            try { msm.removeOnActiveSessionsChangedListener(sessionsL); } catch (Throwable ignored) {}
            msm.addOnActiveSessionsChangedListener(sessionsL, cn, h);
            pickMedia(msm.getActiveSessions(cn));
        } catch (Throwable t) {
            Log.w(TAG, "media: no access yet");
        }
    }

    private void refreshSessions() {
        try {
            pickMedia(msm.getActiveSessions(new ComponentName(this, NotifListener.class)));
        } catch (Throwable t) {
            setMedia(null);
        }
    }

    private void pickMedia(List<MediaController> list) {
        MediaController best = null;
        if (list != null) {
            for (MediaController c : list) if (playing(c)) { best = c; break; }
            if (best == null && media != null)
                for (MediaController c : list) if (c.getSessionToken().equals(media.getSessionToken())) { best = c; break; }
            if (best == null && !list.isEmpty()) best = list.get(0);
        }
        setMedia(best);
    }

    private void setMedia(MediaController c) {
        if (media != null && c != null && media.getSessionToken().equals(c.getSessionToken())) {
            render();
            return;
        }
        if (media != null) try { media.unregisterCallback(mediaCb); } catch (Throwable ignored) {}
        media = c;
        if (c != null) {
            c.registerCallback(mediaCb, h);
            if (playing(c)) mediaPlayingAt = SystemClock.elapsedRealtime();
        }
        if (c == null) mediaExpanded = false;
        render();
    }

    private static boolean playing(MediaController c) {
        PlaybackState s = c == null ? null : c.getPlaybackState();
        if (s == null) return false;
        int st = s.getState();
        return st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
                || st == PlaybackState.STATE_FAST_FORWARDING || st == PlaybackState.STATE_REWINDING;
    }

    private boolean mediaVisible() {
        if (media == null || !Prefs.b(this, Prefs.MEDIA)) return false;
        if (locked && !Prefs.b(this, Prefs.MEDIA_LOCK)) return false;
        MediaMetadata md = media.getMetadata();
        if (md == null || Item.empty(md.getString(MediaMetadata.METADATA_KEY_TITLE))
                && Item.empty(md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))) return false;
        if (playing(media)) return true;
        PlaybackState s = media.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PAUSED
                && SystemClock.elapsedRealtime() - mediaPlayingAt < MEDIA_PAUSED_MS;
    }

    // ---------------- що показати ----------------

    private IslandWindow.Geo geo() {
        IslandWindow.Geo g = new IslandWindow.Geo();
        Point p = new Point();
        display.getRealSize(p);
        g.sw = p.x;
        g.sh = p.y;
        g.landscape = p.x > p.y;
        Rect cam = null;
        try {
            DisplayCutout dc = display.getCutout();
            if (dc != null) for (Rect r : dc.getBoundingRects()) if (!r.isEmpty()) { cam = new Rect(r); break; }
        } catch (Throwable ignored) {}
        g.side = IslandWindow.TOP;
        if (cam != null) {
            int top = cam.top, left = cam.left, right = g.sw - cam.right, bottom = g.sh - cam.bottom;
            int min = Math.min(Math.min(top, bottom), Math.min(left, right));
            if (min == left && g.landscape) g.side = IslandWindow.LEFT;
            else if (min == right && g.landscape) g.side = IslandWindow.RIGHT;
            else if (min == bottom) cam = null;   // телефон догори дриґом — острів просто вгорі
            if (cam != null) {
                // деякі телефони описують виріз разом із полоскою до краю — лишаємо сам отвір
                if (g.side == IslandWindow.TOP && cam.height() > cam.width() * 1.3f) cam.top = cam.bottom - cam.width();
                if (g.side == IslandWindow.LEFT && cam.width() > cam.height() * 1.3f) cam.left = cam.right - cam.height();
                if (g.side == IslandWindow.RIGHT && cam.width() > cam.height() * 1.3f) cam.right = cam.left + cam.height();
            }
        }
        if (cam == null) {
            int s = Ui.dp(this, 24), top = Ui.dp(this, 20);
            cam = new Rect(g.sw / 2 - s / 2, top, g.sw / 2 + s / 2, top + s);
            g.side = IslandWindow.TOP;
        }
        g.cam = cam;
        String sig = g.sig();
        if (!sig.equals(lastGeo)) {
            lastGeo = sig;
            Log.i(TAG, "geo " + sig);
        }
        return g;
    }

    private String lastGeo = "";

    private void render() {
        if (!started || win == null) return;
        try {
            renderInner();
        } catch (Throwable t) {
            Log.e(TAG, "render", t);
        }
    }

    private void renderInner() {
        stopMediaTimers();
        if (!Prefs.b(this, Prefs.ENABLED) || !screenOn) { win.hide(); return; }
        IslandWindow.Geo g = geo();
        if (g.landscape && !Prefs.b(this, Prefs.LANDSCAPE)) { win.hide(); return; }
        long now = SystemClock.uptimeMillis();

        if (callIn != null && !locked && Prefs.b(this, Prefs.CALLS)) { showCall(g); return; }
        if (expanded != null && !locked) { showNotif(g); return; }
        boolean mediaOk = mediaVisible();
        if (mediaOk && (mediaExpanded || (locked && !lockMediaCollapsed))) { showMedia(g); return; }
        mediaExpanded = false;

        if (callOn != null) { compactCall(g); return; }
        if (now < chargingUntil) { compactIcon(g, "charge:" + chargingPct, R.drawable.ic_bolt, Ui.GREEN, chargingPct + "%"); return; }
        if (torchOn) { compactIcon(g, "torch", R.drawable.ic_torch, Ui.YELLOW, "Увімкнено"); return; }
        if (timer != null) { compactTimer(g); return; }
        if (!pending.isEmpty() && !locked) { compactNotif(g); return; }
        if (mediaOk) { compactMedia(g); return; }
        compactKind = "idle";
        win.idle(g);
    }

    // ---- розгорнуте сповіщення ----

    private void showNotif(IslandWindow.Geo g) {
        final Item it = expanded;
        String id = "notif:" + it.key + ":" + it.postTime;
        compactKind = "notif";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);

        LinearLayout head = Ui.row(this);
        LinearLayout left = Ui.row(this);
        left.addView(avatar(it.avatar != null ? it.avatar : it.appIcon, it.title, Ui.dp(this, 40)));
        LinearLayout names = Ui.col(this);
        names.addView(Ui.oneLine(this, it.title != null ? it.title : it.app, 15, Ui.WHITE, true));
        names.addView(Ui.oneLine(this, it.app, 12, Ui.GREY, false));
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 10);
        left.addView(names, nl);
        left.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { open(it); } });
        boolean top = g.side == IslandWindow.TOP;
        head.addView(left, Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        LinearLayout right = Ui.row(this);
        right.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        TextView when = Ui.oneLine(this, ago(it.postTime), 12, Ui.GREY, false);
        right.addView(when);
        ImageButton up = Ui.iconButton(this, R.drawable.ic_up, Ui.WHITE, Ui.BTN, Ui.dp(this, 40), Ui.dp(this, 18), "Згорнути острів");
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
        ul.leftMargin = Ui.dp(this, 6);
        up.setLayoutParams(ul);
        up.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { collapseNotif(); render(); tick(); } });
        right.addView(up);
        head.addView(right, top ? Ui.weight(1) : Ui.wrap());
        col.addView(head, Ui.matchWrap());

        if (!Item.empty(it.text)) {
            TextView body = Ui.text(this, it.text, 15, Ui.TEXT, false);
            body.setLineSpacing(0, 1.15f);
            body.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { open(it); } });
            String lines = Prefs.s(this, Prefs.TEXT_LINES);
            LinearLayout.LayoutParams bl = Ui.matchWrap();
            bl.topMargin = Ui.dp(this, 10);
            if ("all".equals(lines)) {
                IslandWindow.MaxScroll sv = new IslandWindow.MaxScroll(this, (int) (g.sh * (g.landscape ? 0.30f : 0.42f)));
                sv.addView(body);
                col.addView(sv, bl);
            } else {
                body.setMaxLines("3".equals(lines) ? 3 : 6);
                body.setEllipsize(android.text.TextUtils.TruncateAt.END);
                col.addView(body, bl);
            }
        }

        if (it.picture != null && Prefs.b(this, Prefs.SHOW_IMAGES) && !g.landscape) {
            ImageView iv = new ImageView(this);
            iv.setImageDrawable(it.picture);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setContentDescription("Фото з повідомлення");
            Ui.clipRound(iv, Ui.dp(this, 18));
            LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 170));
            il.topMargin = Ui.dp(this, 12);
            iv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { open(it); } });
            col.addView(iv, il);
        }

        if (it.reply != null && Prefs.b(this, Prefs.QUICK_REPLY)) col.addView(replyRow(it), topGap(12));

        LinearLayout btns = Ui.row(this);
        for (final Notification.Action a : it.actions) {
            Button b = Ui.pillButton(this, a.title);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sendPi(a.actionIntent, null);
                    done(it);
                }
            });
            addBtn(btns, b);
        }
        if (it.content != null) {
            Button o = Ui.pillButton(this, "Відкрити");
            o.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { open(it); } });
            addBtn(btns, o);
        }
        if (btns.getChildCount() > 0) col.addView(btns, topGap(10));
        win.expanded(id, g, col);
    }

    private View replyRow(final Item it) {
        LinearLayout rr = Ui.row(this);
        final EditText et = new EditText(this);
        et.setHint("Відповісти…");
        et.setHintTextColor(0xFF8E8E93);
        et.setTextColor(Ui.WHITE);
        et.setTextSize(15);
        et.setBackground(Ui.round(Ui.BTN, Ui.dp(this, 22)));
        et.setPadding(Ui.dp(this, 16), Ui.dp(this, 11), Ui.dp(this, 16), Ui.dp(this, 11));
        et.setMinHeight(Ui.dp(this, 44));
        et.setMaxLines(4);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        et.setHorizontallyScrolling(false);
        et.setImeOptions(EditorInfo.IME_ACTION_SEND);
        et.setContentDescription("Відповідь");
        et.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    hold = true;
                    win.setFocusable(true);
                    h.postDelayed(new Runnable() {
                        @Override public void run() {
                            et.requestFocus();
                            InputMethodManager imm = getSystemService(InputMethodManager.class);
                            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
                        }
                    }, 80);
                }
                return false;
            }
        });
        final Runnable send = new Runnable() {
            @Override public void run() {
                String txt = et.getText().toString().trim();
                if (txt.isEmpty()) return;
                InputMethodManager imm = getSystemService(InputMethodManager.class);
                if (imm != null) imm.hideSoftInputFromWindow(et.getWindowToken(), 0);
                sendReply(it, txt);
                done(it);
            }
        };
        et.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) {
                if (actionId == EditorInfo.IME_ACTION_SEND) { send.run(); return true; }
                return false;
            }
        });
        rr.addView(et, Ui.weight(1));
        ImageButton sb = Ui.iconButton(this, R.drawable.ic_send, Ui.WHITE, Ui.BLUE, Ui.dp(this, 44), Ui.dp(this, 20), "Надіслати");
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44));
        sl.leftMargin = Ui.dp(this, 8);
        rr.addView(sb, sl);
        sb.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { send.run(); } });
        return rr;
    }

    private void sendReply(Item it, String txt) {
        try {
            Notification.Action a = it.reply;
            RemoteInput[] ris = a.getRemoteInputs();
            Intent fill = new Intent();
            Bundle b = new Bundle();
            for (RemoteInput ri : ris) b.putCharSequence(ri.getResultKey(), txt);
            RemoteInput.addResultsToIntent(ris, fill, b);
            RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
            a.actionIntent.send(this, 0, fill);
            Log.i(TAG, "reply sent " + it.pkg);
            toast("Надіслано");
        } catch (Throwable t) {
            Log.w(TAG, "reply failed", t);
            toast("Не вдалося надіслати");
        }
    }

    private void open(Item it) {
        if (it.content != null) sendPi(it.content, null);
        if (it.autoCancel) NotifListener.cancel(it.key);
        done(it);
    }

    private void done(Item it) {
        pending.remove(it.key);
        collapseNotif();
        render();
        tick();
    }

    // ---- дзвінок ----

    private void showCall(IslandWindow.Geo g) {
        final Item it = callIn;
        String id = "call:" + it.key + ":" + it.postTime + ":" + ringMuted;
        compactKind = "call";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, "Вхідний дзвінок", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView app = Ui.oneLine(this, it.app, 12, Ui.GREY, false);
        app.setGravity(Gravity.END);
        head.addView(app, Ui.weight(1));
        col.addView(head, Ui.matchWrap());

        LinearLayout main = Ui.row(this);
        main.addView(avatar(it.avatar, it.title, Ui.dp(this, 52)));
        LinearLayout names = Ui.col(this);
        names.addView(Ui.oneLine(this, it.title != null ? it.title : "Невідомий номер", 17, Ui.WHITE, true));
        names.addView(Ui.oneLine(this, "дзвонить…", 13, Ui.GREY, false));
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 12);
        main.addView(names, nl);
        ImageButton no = Ui.iconButton(this, R.drawable.ic_phone_down, Ui.WHITE, Ui.RED, Ui.dp(this, 56), Ui.dp(this, 26), "Відхилити");
        no.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { decline(it); } });
        main.addView(no);
        ImageButton yes = Ui.iconButton(this, R.drawable.ic_phone, Ui.WHITE, Ui.GREEN, Ui.dp(this, 56), Ui.dp(this, 24), "Прийняти");
        LinearLayout.LayoutParams yl = new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56));
        yl.leftMargin = Ui.dp(this, 10);
        yes.setLayoutParams(yl);
        yes.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { answer(it); } });
        main.addView(yes);
        col.addView(main, topGap(8));

        LinearLayout btns = Ui.row(this);
        if (!ringMuted) {
            Button mute = Ui.pillButton(this, "Без звуку");
            mute.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { muteRinger(); } });
            addBtn(btns, mute);
        }
        if (it.phone != null) {
            Button sms = Ui.pillButton(this, "Відповісти SMS");
            sms.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    decline(it);
                    try {
                        startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + it.phone)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Throwable t) { Log.w(TAG, "sms", t); }
                }
            });
            addBtn(btns, sms);
        } else if (it.content != null) {
            Button o = Ui.pillButton(this, "Відкрити");
            o.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sendPi(it.content, null); } });
            addBtn(btns, o);
        }
        if (btns.getChildCount() > 0) col.addView(btns, topGap(10));
        win.expanded(id, g, col);
    }

    @SuppressWarnings("deprecation")
    private void answer(Item it) {
        if (it.answer != null) sendPi(it.answer, null);
        else try {
            TelecomManager tm = getSystemService(TelecomManager.class);
            if (tm != null) tm.acceptRingingCall();
        } catch (Throwable t) { Log.w(TAG, "answer", t); }
        callIn = null;
        restoreRinger();
        render();
    }

    @SuppressWarnings("deprecation")
    private void decline(Item it) {
        if (it.decline != null) sendPi(it.decline, null);
        else try {
            TelecomManager tm = getSystemService(TelecomManager.class);
            if (tm != null) tm.endCall();
        } catch (Throwable t) { Log.w(TAG, "decline", t); }
        callIn = null;
        restoreRinger();
        render();
    }

    private void muteRinger() {
        try {
            AudioManager am = getSystemService(AudioManager.class);
            am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0);
            ringMuted = true;
        } catch (Throwable t) {
            Log.w(TAG, "mute", t);
        }
        render();
    }

    private void restoreRinger() {
        if (!ringMuted) return;
        ringMuted = false;
        try {
            AudioManager am = getSystemService(AudioManager.class);
            am.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0);
        } catch (Throwable t) {
            Log.w(TAG, "unmute", t);
        }
    }

    // ---- плеєр ----

    private void showMedia(IslandWindow.Geo g) {
        final MediaController mc = media;
        MediaMetadata md = mc.getMetadata();
        String title = mediaTitle(md);
        String id = "media:" + mc.getPackageName() + ":" + title + ":" + locked;
        compactKind = "media";
        if (win.current(id, g)) { updateMedia(); animateBars(); return; }

        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, "Зараз грає", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        LinearLayout r = Ui.row(this);
        r.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (locked) {
            ImageView lk = Ui.image(this, Ui.icon(this, R.drawable.ic_lock, Ui.GREY), Ui.dp(this, 12));
            r.addView(lk);
            r.addView(Ui.space(this, Ui.dp(this, 5), 1));
        }
        r.addView(Ui.oneLine(this, Item.appLabel(this, mc.getPackageName()), 12, Ui.GREY, false));
        head.addView(r, g.side == IslandWindow.TOP ? Ui.weight(1) : Ui.wrap());
        head.setMinimumHeight(Ui.dp(this, 28));
        head.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { mediaExpanded = false; if (locked) lockMediaCollapsed = true; render(); }
        });
        col.addView(head, Ui.matchWrap());

        LinearLayout row = Ui.row(this);
        View art = artView(md, Ui.dp(this, 64), Ui.dp(this, 14), Ui.dp(this, 28));
        row.addView(art);
        LinearLayout names = Ui.col(this);
        names.addView(Ui.oneLine(this, title, 17, Ui.WHITE, true));
        TextView artist = Ui.oneLine(this, mediaArtist(md), 14, Ui.GREY, false);
        artist.setPadding(0, Ui.dp(this, 3), 0, 0);
        names.addView(artist);
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 14);
        row.addView(names, nl);
        row.addView(barsView(20));
        View.OnClickListener openApp = new View.OnClickListener() {
            @Override public void onClick(View v) {
                PendingIntent pi = mc.getSessionActivity();
                if (pi != null) { sendPi(pi, null); mediaExpanded = false; render(); }
            }
        };
        art.setOnClickListener(openApp);
        names.setOnClickListener(openApp);
        col.addView(row, topGap(10));

        seek = new SeekBar(this);
        seek.setProgressTintList(Ui.csl(Ui.WHITE));
        seek.setProgressBackgroundTintList(Ui.csl(0xFF3A3A3C));
        seek.setThumbTintList(Ui.csl(Ui.WHITE));
        seek.setSplitTrack(false);
        seek.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        seek.setEnabled(Prefs.b(this, Prefs.MEDIA_SEEK));
        seek.setContentDescription("Перемотування");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) showTimes(p * 1000L, s.getMax() * 1000L);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                try { mc.getTransportControls().seekTo(s.getProgress() * 1000L); } catch (Throwable ignored) {}
            }
        });
        col.addView(seek, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 28)));
        LinearLayout times = Ui.row(this);
        tPos = Ui.oneLine(this, "0:00", 12, Ui.GREY, false);
        tRem = Ui.oneLine(this, "", 12, Ui.GREY, false);
        tRem.setGravity(Gravity.END);
        times.addView(tPos, Ui.weight(1));
        times.addView(tRem, Ui.weight(1));
        times.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), 0);
        col.addView(times, Ui.matchWrap());

        LinearLayout ctl = Ui.row(this);
        ctl.setGravity(Gravity.CENTER);
        ImageButton prev = Ui.iconButton(this, R.drawable.ic_prev, Ui.WHITE, 0, Ui.dp(this, 56), Ui.dp(this, 30), "Попередній трек");
        playBtn = Ui.iconButton(this, playing(mc) ? R.drawable.ic_pause : R.drawable.ic_play, Ui.WHITE, Ui.BTN, Ui.dp(this, 64), Ui.dp(this, 30), playing(mc) ? "Пауза" : "Відтворити");
        ImageButton next = Ui.iconButton(this, R.drawable.ic_next, Ui.WHITE, 0, Ui.dp(this, 56), Ui.dp(this, 30), "Наступний трек");
        prev.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { try { mc.getTransportControls().skipToPrevious(); } catch (Throwable ignored) {} } });
        next.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { try { mc.getTransportControls().skipToNext(); } catch (Throwable ignored) {} } });
        playBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playPause(); } });
        ctl.addView(prev);
        ctl.addView(Ui.space(this, Ui.dp(this, 28), 1));
        ctl.addView(playBtn);
        ctl.addView(Ui.space(this, Ui.dp(this, 28), 1));
        ctl.addView(next);
        col.addView(ctl, topGap(4));

        win.expanded(id, g, col);
        updateMedia();
        animateBars();
    }

    private final Runnable mediaTickR = new Runnable() {
        @Override public void run() { updateMedia(); }
    };

    private void updateMedia() {
        MediaController mc = media;
        if (mc == null || seek == null) return;
        PlaybackState st = mc.getPlaybackState();
        MediaMetadata md = mc.getMetadata();
        long dur = md == null ? 0 : md.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long pos = 0;
        boolean play = playing(mc);
        if (st != null) {
            pos = st.getPosition();
            if (st.getState() == PlaybackState.STATE_PLAYING && st.getLastPositionUpdateTime() > 0)
                pos += (long) ((SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime()) * st.getPlaybackSpeed());
        }
        if (dur > 0) pos = Math.max(0, Math.min(pos, dur));
        if (!seeking) {
            seek.setMax((int) Math.max(1, dur / 1000));
            seek.setProgress((int) (pos / 1000));
            showTimes(pos, dur);
        }
        seek.setVisibility(dur > 0 ? View.VISIBLE : View.INVISIBLE);
        if (playBtn != null) {
            playBtn.setImageDrawable(Ui.icon(this, play ? R.drawable.ic_pause : R.drawable.ic_play, Ui.WHITE));
            playBtn.setContentDescription(play ? "Пауза" : "Відтворити");
        }
        h.removeCallbacks(mediaTickR);
        if (play && "media".equals(compactKind)) h.postDelayed(mediaTickR, 500);
    }

    private void showTimes(long pos, long dur) {
        if (tPos == null) return;
        tPos.setText(fmt(pos));
        tRem.setText(dur > 0 ? "−" + fmt(dur - pos) : "");
    }

    private void playPause() {
        MediaController mc = media;
        try {
            if (mc != null) {
                if (playing(mc)) mc.getTransportControls().pause();
                else mc.getTransportControls().play();
            } else {
                AudioManager am = getSystemService(AudioManager.class);
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
            }
        } catch (Throwable t) {
            Log.w(TAG, "play/pause", t);
        }
    }

    private void compactMedia(IslandWindow.Geo g) {
        MediaMetadata md = media.getMetadata();
        String id = "c_media:" + media.getPackageName() + ":" + mediaTitle(md);
        compactKind = "c_media";
        if (win.current(id, g)) { animateBars(); return; }
        View art = artView(md, Ui.dp(this, 26), Ui.dp(this, 7), Ui.dp(this, 14));
        win.compact(id, g, art, barsView(16));
        animateBars();
    }

    private String mediaTitle(MediaMetadata md) {
        if (md == null) return "";
        String t = md.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (Item.empty(t)) t = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        return t == null ? "" : t;
    }

    private String mediaArtist(MediaMetadata md) {
        if (md == null) return "";
        String a = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (Item.empty(a)) a = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        if (Item.empty(a)) a = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        return a == null ? "" : a;
    }

    private View artView(MediaMetadata md, int size, int radius, int iconPx) {
        Bitmap b = null;
        if (md != null) {
            b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        }
        ImageView iv = new ImageView(this);
        iv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        if (b != null) {
            iv.setImageDrawable(new BitmapDrawable(getResources(), b));
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        } else {
            iv.setImageDrawable(Ui.icon(this, R.drawable.ic_note, Ui.WHITE));
            iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int p = (size - iconPx) / 2;
            iv.setPadding(p, p, p, p);
            iv.setBackground(Ui.round(0xFF3D5A80, radius));
        }
        iv.setContentDescription("Обкладинка");
        Ui.clipRound(iv, radius);
        return iv;
    }

    private View barsView(int maxDp) {
        bars.clear();
        LinearLayout l = Ui.row(this);
        l.setGravity(Gravity.BOTTOM);
        l.setMinimumHeight(Ui.dp(this, maxDp));
        int[] hs = {9, 20, 13, 17};
        for (int i = 0; i < 4; i++) {
            View v = new View(this);
            v.setBackground(Ui.round(Ui.BARS, Ui.dp(this, 2)));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(this, 3), Ui.dp(this, hs[i] * maxDp / 20f));
            if (i > 0) p.leftMargin = Ui.dp(this, 3);
            l.addView(v, p);
            bars.add(v);
        }
        l.setTag(maxDp);
        return l;
    }

    private final Runnable barsR = new Runnable() { @Override public void run() { animateBars(); } };

    private void animateBars() {
        h.removeCallbacks(barsR);
        if (bars.isEmpty() || !playing(media) || !screenOn) return;
        Object tag = ((View) bars.get(0).getParent()).getTag();
        int max = tag instanceof Integer ? (Integer) tag : 16;
        for (View v : bars) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) v.getLayoutParams();
            p.height = Ui.dp(this, 4 + rnd.nextInt(Math.max(1, max - 3)));
            v.setLayoutParams(p);
        }
        h.postDelayed(barsR, 300);
    }

    private void stopMediaTimers() {
        h.removeCallbacks(mediaTickR);
        h.removeCallbacks(barsR);
    }

    // ---- компактні ----

    private void compactNotif(IslandWindow.Geo g) {
        Item last = null;
        for (Item i : pending.values()) last = i;
        int n = pending.size();
        String id = "c_notif:" + last.key + ":" + n;
        compactKind = "c_notif";
        if (win.current(id, g)) return;
        View a = avatar(last.avatar != null ? last.avatar : last.appIcon, last.title, Ui.dp(this, 28));
        TextView b = Ui.oneLine(this, n == 1 ? "1 нове" : n + " нових", 13, Ui.WHITE, true);
        win.compact(id, g, a, b);
    }

    private void compactCall(IslandWindow.Geo g) {
        String id = "c_call:" + callOn.key;
        compactKind = "c_call";
        if (win.current(id, g)) return;
        win.compact(id, g, Ui.image(this, Ui.icon(this, R.drawable.ic_phone, Ui.GREEN), Ui.dp(this, 18)),
                chrono(callOn.when > 0 ? callOn.when : callOn.postTime, false, Ui.GREEN));
    }

    private void compactTimer(IslandWindow.Geo g) {
        String id = "c_timer:" + timer.key + ":" + timer.when;
        compactKind = "c_timer";
        if (win.current(id, g)) return;
        win.compact(id, g, Ui.image(this, Ui.icon(this, R.drawable.ic_timer, Ui.ORANGE), Ui.dp(this, 18)),
                chrono(timer.when, timer.countDown, Ui.ORANGE));
    }

    private void compactIcon(IslandWindow.Geo g, String id, int icon, int color, String text) {
        compactKind = id.startsWith("torch") ? "c_torch" : "c_icon";
        if (win.current(id, g)) return;
        win.compact(id, g, Ui.image(this, Ui.icon(this, icon, color), Ui.dp(this, 18)), Ui.oneLine(this, text, 13, color, true));
    }

    private Chronometer chrono(long when, boolean down, int color) {
        Chronometer c = new Chronometer(this);
        c.setTextColor(color);
        c.setTextSize(14);
        c.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        c.setBase(SystemClock.elapsedRealtime() + (when - System.currentTimeMillis()));
        c.setCountDown(down);
        c.start();
        return c;
    }

    // ---- дотики до острова / камери ----

    @Override public void onTap() {
        vibrate();
        switch (compactKind) {
            case "c_notif":
                Item last = null;
                for (Item i : pending.values()) last = i;
                if (last != null) {
                    expanded = last;
                    hold = false;
                    expandedUntil = SystemClock.uptimeMillis() + EXPAND_MS + 3000;
                    render();
                    tick();
                }
                return;
            case "c_media":
                mediaExpanded = true;
                lockMediaCollapsed = false;
                render();
                return;
            case "c_call":
                if (callOn != null) sendPi(callOn.content, null);
                return;
            case "c_timer":
                if (timer != null) sendPi(timer.content, null);
                return;
            case "c_torch":
                toggleTorch();
                return;
            default:
                doAction(Prefs.s(this, Prefs.TAP1));
        }
    }

    @Override public void onDoubleTap() {
        vibrate();
        doAction(Prefs.s(this, Prefs.TAP2));
    }

    @Override public void onLongPress() {
        vibrate();
        doAction(Prefs.s(this, Prefs.TAPL));
    }

    @Override public void onOutside() {
        if (callIn != null && !locked) return;           // вхідний дзвінок не ховаємо випадково
        if (expanded != null) {
            if (hold) {                                   // набирали відповідь — просто ховаємо клавіатуру
                hold = false;
                expandedUntil = SystemClock.uptimeMillis();
            }
            collapseNotif();
        } else if (mediaExpanded || locked) {
            mediaExpanded = false;
            if (locked) lockMediaCollapsed = true;
        }
        render();
        tick();
    }

    @Override public void onUserTouch() {
        if (expanded != null) hold = true;
    }

    /** Свайпи: вліво — очистити, вправо — наступне повідомлення, вниз — відкрити острів, вгору — згорнути. */
    @Override public void onSwipe(int dir) {
        Log.i(TAG, "swipe " + dir + " on " + compactKind);
        boolean notif = "notif".equals(compactKind) || "c_notif".equals(compactKind);
        if (notif) {
            Item cur = expanded != null ? expanded : lastPending();
            if (cur == null) return;
            vibrate();
            switch (dir) {
                case IslandWindow.SW_LEFT:
                    clearItem(cur);
                    return;
                case IslandWindow.SW_RIGHT:
                    Item nx = nextPending(cur);
                    if (nx != null) showExpanded(nx);
                    return;
                case IslandWindow.SW_DOWN:
                    if (expanded == null) showExpanded(cur);
                    return;
                case IslandWindow.SW_UP:
                    collapseNotif();
                    render();
                    tick();
                    return;
                default:
                    return;
            }
        }
        if (dir == IslandWindow.SW_DOWN && "c_media".equals(compactKind)) {
            mediaExpanded = true;
            lockMediaCollapsed = false;
            render();
        } else if (dir == IslandWindow.SW_UP && "media".equals(compactKind)) {
            mediaExpanded = false;
            if (locked) lockMediaCollapsed = true;
            render();
        } else if (dir == IslandWindow.SW_DOWN && "idle".equals(compactKind)) {
            onTap();
        }
    }

    private Item lastPending() {
        Item last = null;
        for (Item i : pending.values()) last = i;
        return last;
    }

    /** Наступне (старіше) повідомлення по колу. */
    private Item nextPending(Item cur) {
        List<Item> l = new ArrayList<>(pending.values());
        if (l.size() < 2) return null;
        int idx = -1;
        for (int i = 0; i < l.size(); i++) if (l.get(i).key.equals(cur.key)) idx = i;
        if (idx < 0) return l.get(l.size() - 1);
        return l.get((idx - 1 + l.size()) % l.size());
    }

    private void showExpanded(Item it) {
        if (locked) return;
        expanded = it;
        hold = false;
        pendingUntil = SystemClock.uptimeMillis() + PENDING_MS;
        expandedUntil = SystemClock.uptimeMillis() + EXPAND_MS + 3000;
        win.forceRebuild();
        render();
        tick();
    }

    /** Очистити: прибрати з острова і зі шторки. */
    private void clearItem(Item it) {
        pending.remove(it.key);
        if (!"demo".equals(it.key)) NotifListener.cancel(it.key);
        if (expanded != null && expanded.key.equals(it.key)) {
            Item nx = lastPending();
            if (nx != null) { showExpanded(nx); return; }
            collapseNotif();
        }
        win.forceRebuild();
        render();
        tick();
    }

    private void doAction(String a) {
        Log.i(TAG, "action " + a);
        try {
            switch (a) {
                case "expand":
                    if (mediaVisible()) { mediaExpanded = true; lockMediaCollapsed = false; }
                    else if (!pending.isEmpty() && !locked) {
                        Item last = null;
                        for (Item i : pending.values()) last = i;
                        expanded = last;
                        hold = false;
                        expandedUntil = SystemClock.uptimeMillis() + EXPAND_MS;
                        tick();
                    }
                    render();
                    break;
                case "torch": toggleTorch(); break;
                case "screenshot":
                    h.postDelayed(new Runnable() { @Override public void run() { performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT); } }, 200);
                    break;
                case "lock": performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN); break;
                case "notifications": performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); break;
                case "quick_settings": performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS); break;
                case "play_pause": playPause(); break;
                case "camera":
                    Intent i = new Intent(locked ? MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE : MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    break;
                default: break;
            }
        } catch (Throwable t) {
            Log.w(TAG, "action " + a, t);
        }
    }

    private void vibrate() {
        if (!Prefs.b(this, Prefs.TAP_VIBRATE)) return;
        try {
            VibratorManager vm = getSystemService(VibratorManager.class);
            Vibrator v = vm == null ? null : vm.getDefaultVibrator();
            if (v != null) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK));
        } catch (Throwable ignored) {}
    }

    // ---- ліхтарик ----

    private final CameraManager.TorchCallback torchCb = new CameraManager.TorchCallback() {
        @Override public void onTorchModeChanged(String id, boolean enabled) {
            if (id.equals(torchId)) {
                torchOn = enabled;
                render();
            }
        }
    };

    private void setupTorch() {
        try {
            camMgr = getSystemService(CameraManager.class);
            for (String id : camMgr.getCameraIdList()) {
                CameraCharacteristics ch = camMgr.getCameraCharacteristics(id);
                Boolean flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = ch.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(flash) && facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    torchId = id;
                    break;
                }
            }
            camMgr.registerTorchCallback(torchCb, h);
        } catch (Throwable t) {
            Log.w(TAG, "torch setup", t);
        }
    }

    private void toggleTorch() {
        if (camMgr == null || torchId == null) { toast("Ліхтарик недоступний"); return; }
        try {
            camMgr.setTorchMode(torchId, !torchOn);
        } catch (Throwable t) {
            toast("Ліхтарик зайнятий: працює камера");
        }
    }

    // ---- спільне ----

    private View avatar(Drawable d, CharSequence name, int size) {
        if (d != null) return Ui.circle(this, d, size);
        return Ui.letters(this, name, size, Ui.PURPLE);
    }

    private void addBtn(LinearLayout row, Button b) {
        if (row.getChildCount() > 0) {
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) b.getLayoutParams();
            p.leftMargin = Ui.dp(this, 8);
        }
        row.addView(b);
    }

    private LinearLayout.LayoutParams topGap(int dpv) {
        LinearLayout.LayoutParams p = Ui.matchWrap();
        p.topMargin = Ui.dp(this, dpv);
        return p;
    }

    private void sendPi(PendingIntent pi, Intent fill) {
        if (pi == null) return;
        try {
            Bundle opts = null;
            if (Build.VERSION.SDK_INT >= 34) {
                ActivityOptions o = ActivityOptions.makeBasic();
                o.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                opts = o.toBundle();
            }
            pi.send(this, 0, fill, null, null, null, opts);
        } catch (Throwable t) {
            Log.w(TAG, "send pending intent", t);
        }
    }

    private void toast(String s) {
        try { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) {}
    }

    private static String ago(long t) {
        long m = (System.currentTimeMillis() - t) / 60000;
        if (m < 1) return "зараз";
        if (m < 60) return m + " хв";
        return (m / 60) + " год";
    }

    private static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long hh = s / 3600, mm = (s % 3600) / 60, ss = s % 60;
        return hh > 0 ? String.format(java.util.Locale.US, "%d:%02d:%02d", hh, mm, ss) : String.format(java.util.Locale.US, "%d:%02d", mm, ss);
    }
}
