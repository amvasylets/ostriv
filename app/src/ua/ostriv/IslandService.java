package ua.ostriv;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.ContentObserver;
import android.database.Cursor;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Environment;
import android.util.Size;
import android.widget.FrameLayout;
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

    // додаткові функції
    private Item nav, alertItem;
    private boolean navExpanded, alertOn, extrasReady;
    private long navExpandedUntil, alertUntil, tUntil, volUntil, shotUntil, headAt, lastShotId = -1;
    private String tKind = "", tText = "";
    private int tIcon, tIconColor, tTextColor, volPct, headBattery = -1;
    private View volFill;
    private TextView volText;
    private ImageView volIcon;
    private Uri shotUri;
    private Bitmap shotBmp;
    private ContentObserver shotObs;
    private AudioDeviceCallback audioCb;
    private ConnectivityManager.NetworkCallback vpnCb;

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
        setupExtras();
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
        try { unregisterReceiver(rx2); } catch (Throwable ignored) {}
        try { if (audioCb != null) getSystemService(AudioManager.class).unregisterAudioDeviceCallback(audioCb); } catch (Throwable ignored) {}
        try { if (vpnCb != null) getSystemService(ConnectivityManager.class).unregisterNetworkCallback(vpnCb); } catch (Throwable ignored) {}
        try { if (shotObs != null) getContentResolver().unregisterContentObserver(shotObs); } catch (Throwable ignored) {}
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
        if (it.type == Item.NAV) {
            if (!Prefs.b(this, Prefs.NAV)) return;
            boolean first = nav == null;
            nav = it;
            if (first) {
                navExpanded = true;
                navExpandedUntil = SystemClock.uptimeMillis() + 6000;
                tick();
            }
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
        detectSpecial(it);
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
        if (nav != null && key.equals(nav.key)) { nav = null; navExpanded = false; }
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
            if (shotUri != null && now >= shotUntil) shotUri = null;
            if (navExpanded && now >= navExpandedUntil) navExpanded = false;
            if (alertOn && now >= alertUntil) alertOn = false;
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
        if (tUntil > now) next = Math.min(next, tUntil);
        if (volUntil > now) next = Math.min(next, volUntil);
        if (shotUri != null) next = Math.min(next, shotUntil);
        if (navExpanded) next = Math.min(next, navExpandedUntil);
        if (alertOn) next = Math.min(next, alertUntil);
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
        if (shotUri != null && now < shotUntil && !locked) { showShot(g); return; }
        if (expanded != null && !locked) { showNotif(g); return; }
        boolean mediaOk = mediaVisible();
        if (mediaOk && (mediaExpanded || (locked && !lockMediaCollapsed))) { showMedia(g); return; }
        mediaExpanded = false;
        if (nav != null && navExpanded && now < navExpandedUntil && !locked) { showNav(g); return; }

        if (now < volUntil) { compactVolume(g); return; }
        if (callOn != null) { compactCall(g); return; }
        if (alertOn && now < alertUntil && Prefs.b(this, Prefs.ALERTS)) { compactAlert(g); return; }
        if (now < tUntil) { compactFlash(g); return; }
        if (now < chargingUntil) { compactIcon(g, "charge:" + chargingPct, R.drawable.ic_bolt, Ui.GREEN, chargingPct + "%"); return; }
        if (torchOn) { compactIcon(g, "torch", R.drawable.ic_torch, Ui.YELLOW, "Увімкнено"); return; }
        if (nav != null && Prefs.b(this, Prefs.NAV)) { compactNav(g); return; }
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
        if (it.alert == 1) win.nextStroke = Ui.RED;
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
            case "c_nav":
                navExpanded = true;
                navExpandedUntil = SystemClock.uptimeMillis() + 8000;
                render();
                tick();
                return;
            case "c_alert":
                if (alertItem != null) {
                    pending.put(alertItem.key, alertItem);
                    showExpanded(alertItem);
                }
                return;
            case "c_vol":
                try {
                    getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI);
                } catch (Throwable ignored) {}
                volUntil = 0;
                render();
                return;
            case "c_flash":
                if ("svitlo".equals(tKind) && lastPending() != null) { showExpanded(lastPending()); return; }
                doAction(Prefs.s(this, Prefs.TAP1));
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
        if ("shot".equals(compactKind)) { shotUri = null; render(); return; }
        if ("nav".equals(compactKind)) { navExpanded = false; render(); return; }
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
        if ("shot".equals(compactKind)) shotUntil = SystemClock.uptimeMillis() + 15000;
        else if ("nav".equals(compactKind)) navExpandedUntil = SystemClock.uptimeMillis() + 10000;
        else if (expanded != null) hold = true;
        tick();
    }

    /** Свайпи: вліво — очистити, вправо — наступне повідомлення, вниз — відкрити острів, вгору — згорнути. */
    @Override public void onSwipe(int dir) {
        Log.i(TAG, "swipe " + dir + " on " + compactKind);
        if ("c_alert".equals(compactKind) && dir == IslandWindow.SW_LEFT) { alertOn = false; render(); return; }
        if ("shot".equals(compactKind) && (dir == IslandWindow.SW_UP || dir == IslandWindow.SW_LEFT)) { shotUri = null; render(); return; }
        if ("nav".equals(compactKind) && dir == IslandWindow.SW_UP) { navExpanded = false; render(); return; }
        if ("c_nav".equals(compactKind) && dir == IslandWindow.SW_DOWN) { onTap(); return; }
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

    /** Свайп униз по таблетці забрала шторка: ховаємо шторку і відкриваємо острів. */
    @Override public void onPulledDown() {
        h.postDelayed(new Runnable() {
            @Override public void run() { performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE); }
        }, 120);
        onSwipe(IslandWindow.SW_DOWN);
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

    // ---- додаткові функції ----

    private void setupExtras() {
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
            f.addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED");
            registerReceiver(rx2, f, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) { Log.w(TAG, "rx2", t); }
        try {
            audioCb = new AudioDeviceCallback() {
                @Override public void onAudioDevicesAdded(AudioDeviceInfo[] ds) { headphones(ds, true); }
                @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] ds) { headphones(ds, false); }
            };
            getSystemService(AudioManager.class).registerAudioDeviceCallback(audioCb, h);
        } catch (Throwable t) { Log.w(TAG, "audio cb", t); }
        try {
            vpnCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) {
                    if (extrasReady && Prefs.b(IslandService.this, Prefs.VPN))
                        flash("vpn", R.drawable.ic_key, Ui.GREEN, "VPN увімкнено", Ui.GREEN, 4000);
                }
                @Override public void onLost(Network n) {
                    if (extrasReady && Prefs.b(IslandService.this, Prefs.VPN))
                        flash("vpn", R.drawable.ic_key, 0xFF8E8E93, "VPN вимкнено", 0xFFC7C7CC, 3000);
                }
            };
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
            getSystemService(ConnectivityManager.class).registerNetworkCallback(req, vpnCb, h);
        } catch (Throwable t) { Log.w(TAG, "vpn cb", t); }
        try {
            shotObs = new ContentObserver(h) {
                @Override public void onChange(boolean self, Uri uri) {
                    h.removeCallbacks(shotR);
                    h.postDelayed(shotR, 700);
                }
            };
            getContentResolver().registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, shotObs);
        } catch (Throwable t) { Log.w(TAG, "shot observer", t); }
        // перші події після запуску — це стан «як є», а не зміни
        h.postDelayed(new Runnable() { @Override public void run() { extrasReady = true; } }, 3000);
    }

    /** Короткий показ у таблетці (світло, навушники, режим звуку, VPN, відбій). */
    private void flash(String kind, int icon, int iconColor, String text, int textColor, long ms) {
        tKind = kind;
        tIcon = icon;
        tIconColor = iconColor;
        tText = text;
        tTextColor = textColor;
        tUntil = SystemClock.uptimeMillis() + ms;
        render();
        tick();
    }

    /** Тривога, відбій, «Світло» — за словами в сповіщенні. */
    private void detectSpecial(Item it) {
        String low = it.lower();
        String title = it.title == null ? "" : it.title.toString().toLowerCase(java.util.Locale.ROOT);
        if (Prefs.b(this, Prefs.ALERTS)) {
            if (low.contains("відбій")) {
                it.alert = 2;
                alertOn = false;
                flash("allclear", R.drawable.ic_alert, Ui.GREEN, "Відбій", Ui.GREEN, 10000);
            } else if (emergency(it.pkg) || title.contains("тривог") || low.contains("повітряна тривога") || low.contains("air raid")) {
                it.alert = 1;
                alertOn = true;
                alertItem = it;
                alertUntil = SystemClock.uptimeMillis() + 3600000L;   // година, якщо «відбій» не прийде
            }
        }
        if (Prefs.b(this, Prefs.SVITLO)) {
            if (low.contains("світло зникло") || low.contains("немає світла") || low.contains("світла немає"))
                flash("svitlo", R.drawable.ic_bulb_off, 0xFF8E8E93, "Немає світла", 0xFFC7C7CC, 30000);
            else if (low.contains("світло з'явил") || low.contains("світло є"))
                flash("svitlo", R.drawable.ic_bulb, Ui.YELLOW, "Світло є", Ui.GREEN, 30000);
        }
    }

    /** Сповіщення про надзвичайні ситуації (ті, що Android показує на весь екран зі звуком). */
    private static boolean emergency(String pkg) {
        return pkg != null && pkg.contains("cellbroadcast");
    }

    private final BroadcastReceiver rx2 = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (AudioManager.RINGER_MODE_CHANGED_ACTION.equals(i.getAction())) {
                if (isInitialStickyBroadcast() || !extrasReady || !Prefs.b(IslandService.this, Prefs.RINGER)) return;
                int m = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1);
                if (m == AudioManager.RINGER_MODE_SILENT) flash("ring", R.drawable.ic_bell_off, Ui.ORANGE, "Без звуку", Ui.ORANGE, 2500);
                else if (m == AudioManager.RINGER_MODE_VIBRATE) flash("ring", R.drawable.ic_vibrate, Ui.WHITE, "Вібро", Ui.WHITE, 2500);
                else if (m == AudioManager.RINGER_MODE_NORMAL) flash("ring", R.drawable.ic_bell, Ui.WHITE, "Дзвінок", Ui.WHITE, 2500);
            } else {
                int lvl = i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1);
                if (lvl < 0 || lvl > 100) return;
                // заряд показуємо лише щойно підключених навушників (а не годинника чи браслета)
                if (SystemClock.uptimeMillis() - headAt < 15000) {
                    headBattery = lvl;
                    if ("head".equals(tKind) && tUntil > SystemClock.uptimeMillis())
                        flash("head", R.drawable.ic_headphones, Ui.WHITE, lvl + "%", Ui.GREEN, 5000);
                }
            }
        }
    };

    private void headphones(AudioDeviceInfo[] ds, boolean added) {
        if (!extrasReady || !Prefs.b(this, Prefs.HEADPHONES) || ds == null) return;
        for (AudioDeviceInfo d : ds) {
            int t = d.getType();
            boolean head = d.isSink() && (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                    || t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || t == AudioDeviceInfo.TYPE_USB_HEADSET);
            if (!head) continue;
            if (added) {
                headAt = SystemClock.uptimeMillis();
                headBattery = -1;
                flash("head", R.drawable.ic_headphones, Ui.WHITE, "Підключено", Ui.GREEN, 5000);
            } else {
                flash("head_off", R.drawable.ic_headphones, 0xFF8E8E93, "Відключено", 0xFFC7C7CC, 2500);
            }
            return;
        }
    }

    /** Кнопки гучності: смужка в острові замість стандартної панелі (під час дзвінка — як завжди). */
    @Override protected boolean onKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k != KeyEvent.KEYCODE_VOLUME_UP && k != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) Log.i(TAG, "key " + k);
        if (!started || !screenOn || callIn != null || !Prefs.b(this, Prefs.ENABLED) || !Prefs.b(this, Prefs.VOLUME)) return false;
        try {
            AudioManager am = getSystemService(AudioManager.class);
            if (am.getMode() != AudioManager.MODE_NORMAL) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        k == KeyEvent.KEYCODE_VOLUME_UP ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, 0);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int v = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                volPct = max > 0 ? Math.round(v * 100f / max) : 0;
                volUntil = SystemClock.uptimeMillis() + 1800;
                render();
                tick();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void compactVolume(IslandWindow.Geo g) {
        compactKind = "c_vol";
        if (win.current("c_vol", g) && volFill != null) { updateVol(); return; }
        volIcon = Ui.image(this, null, Ui.dp(this, 20));
        LinearLayout r = Ui.row(this);
        FrameLayout track = new FrameLayout(this);
        track.setBackground(Ui.round(0xFF3A3A3C, Ui.dp(this, 3)));
        volFill = new View(this);
        volFill.setBackground(Ui.round(Ui.WHITE, Ui.dp(this, 3)));
        track.addView(volFill, new FrameLayout.LayoutParams(0, Ui.dp(this, 6)));
        r.addView(track, new LinearLayout.LayoutParams(Ui.dp(this, 76), Ui.dp(this, 6)));
        volText = Ui.oneLine(this, "", 13, Ui.WHITE, true);
        volText.setGravity(Gravity.END);
        volText.setMinWidth(Ui.dp(this, 38));
        LinearLayout.LayoutParams tl = Ui.wrap();
        tl.leftMargin = Ui.dp(this, 8);
        r.addView(volText, tl);
        updateVol();
        win.nextWidth = Ui.dp(this, 260);
        win.compact("c_vol", g, volIcon, r);
    }

    private void updateVol() {
        volIcon.setImageDrawable(Ui.icon(this, volPct == 0 ? R.drawable.ic_volume_off : R.drawable.ic_volume, Ui.WHITE));
        setW(volFill, Ui.dp(this, 76) * volPct / 100);
        volText.setText(volPct + "%");
    }

    private static void setW(View v, int w) {
        android.view.ViewGroup.LayoutParams p = v.getLayoutParams();
        p.width = Math.max(0, w);
        v.setLayoutParams(p);
    }

    private void compactAlert(IslandWindow.Geo g) {
        compactKind = "c_alert";
        if (win.current("c_alert", g)) return;
        win.nextBg = 0xFF3B0D0C;
        win.nextStroke = Ui.RED;
        win.compact("c_alert", g, Ui.image(this, Ui.icon(this, R.drawable.ic_alert, Ui.RED), Ui.dp(this, 20)),
                Ui.oneLine(this, "Тривога", 14, 0xFFFF6961, true));
    }

    private void compactFlash(IslandWindow.Geo g) {
        String id = "c_flash:" + tKind + ":" + tText;
        compactKind = "c_flash";
        if (win.current(id, g)) return;
        win.compact(id, g, Ui.image(this, Ui.icon(this, tIcon, tIconColor), Ui.dp(this, 19)),
                Ui.oneLine(this, tText, 13, tTextColor, true));
    }

    private void compactNav(IslandWindow.Geo g) {
        String id = "c_nav:" + nav.title;
        compactKind = "c_nav";
        if (win.current(id, g)) return;
        View a = nav.avatar != null ? Ui.image(this, nav.avatar, Ui.dp(this, 22))
                : Ui.image(this, Ui.icon(this, R.drawable.ic_nav, Ui.BLUE), Ui.dp(this, 20));
        TextView b = Ui.oneLine(this, nav.title != null ? nav.title : "Навігація", 14, Ui.WHITE, true);
        b.setMaxWidth(Ui.dp(this, 92));
        win.compact(id, g, a, b);
    }

    private void showNav(IslandWindow.Geo g) {
        final Item it = nav;
        String id = "nav:" + it.key + ":" + it.title + ":" + it.text + ":" + it.sub;
        compactKind = "nav";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, "Навігація", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView app = Ui.oneLine(this, it.app, 12, Ui.GREY, false);
        app.setGravity(Gravity.END);
        head.addView(app, Ui.weight(1));
        head.setMinimumHeight(Ui.dp(this, 28));
        col.addView(head, Ui.matchWrap());

        LinearLayout row = Ui.row(this);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(Ui.BLUE, Ui.dp(this, 16)));
        ImageView arrow = new ImageView(this);
        arrow.setImageDrawable(it.avatar != null ? it.avatar : Ui.icon(this, R.drawable.ic_nav, Ui.WHITE));
        arrow.setScaleType(ImageView.ScaleType.FIT_CENTER);
        box.addView(arrow, new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36), Gravity.CENTER));
        row.addView(box, new LinearLayout.LayoutParams(Ui.dp(this, 60), Ui.dp(this, 60)));
        LinearLayout names = Ui.col(this);
        names.addView(Ui.oneLine(this, it.title != null ? it.title : "Навігація", 26, Ui.WHITE, true));
        if (!Item.empty(it.text)) {
            TextView t = Ui.text(this, it.text, 15, Ui.TEXT, false);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(0, Ui.dp(this, 4), 0, 0);
            names.addView(t);
        }
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 14);
        row.addView(names, nl);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendPi(it.content, null); navExpanded = false; render(); }
        });
        col.addView(row, topGap(10));
        if (!Item.empty(it.sub)) {
            View line = new View(this);
            line.setBackgroundColor(0xFF2C2C2E);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1)));
            ll.topMargin = Ui.dp(this, 12);
            col.addView(line, ll);
            TextView sub = Ui.oneLine(this, it.sub, 13, Ui.GREY, false);
            sub.setPadding(0, Ui.dp(this, 10), 0, 0);
            col.addView(sub);
        }
        win.expanded(id, g, col);
    }

    private final Runnable shotR = new Runnable() { @Override public void run() { checkShot(); } };

    /** Щойно зроблений скриншот — показати в острові. */
    private void checkShot() {
        if (!started || !Prefs.b(this, Prefs.SHOT_PREVIEW) || !Environment.isExternalStorageManager()) return;
        final ContentResolver cr = getContentResolver();
        new Thread(new Runnable() {
            @Override public void run() {
                long id = -1;
                Uri coll = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                String sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.DATE_ADDED + " >= ?";
                String[] args = {"%Screenshots%", String.valueOf(System.currentTimeMillis() / 1000 - 20)};
                try (Cursor c = cr.query(coll, new String[]{MediaStore.MediaColumns._ID}, sel, args,
                        MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                    if (c != null && c.moveToFirst()) id = c.getLong(0);
                } catch (Throwable t) {
                    Log.w(TAG, "shot query", t);
                }
                if (id < 0 || id == lastShotId) return;
                final long fid = id;
                final Uri u = ContentUris.withAppendedId(coll, id);
                final Bitmap b;
                try {
                    b = cr.loadThumbnail(u, new Size(720, 1440), null);
                } catch (Throwable t) {
                    return;   // файл ще записується — прийде наступна подія
                }
                h.post(new Runnable() {
                    @Override public void run() {
                        if (fid == lastShotId) return;
                        lastShotId = fid;
                        shotUri = u;
                        shotBmp = b;
                        shotUntil = SystemClock.uptimeMillis() + 7000;
                        if (win != null) win.forceRebuild();
                        render();
                        tick();
                    }
                });
            }
        }).start();
    }

    private void showShot(IslandWindow.Geo g) {
        String id = "shot:" + lastShotId;
        compactKind = "shot";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, "Знімок екрана", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView now = Ui.oneLine(this, "щойно", 12, Ui.GREY, false);
        now.setGravity(Gravity.END);
        head.addView(now, Ui.weight(1));
        head.setMinimumHeight(Ui.dp(this, 28));
        col.addView(head, Ui.matchWrap());
        ImageView iv = new ImageView(this);
        iv.setImageBitmap(shotBmp);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackground(Ui.round(Ui.BTN, Ui.dp(this, 18)));
        iv.setContentDescription("Мініатюра скриншота");
        Ui.clipRound(iv, Ui.dp(this, 18));
        iv.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openShot(); } });
        col.addView(iv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, g.landscape ? 150 : 260)));
        LinearLayout btns = Ui.row(this);
        Button share = Ui.pillButton(this, "Поділитися");
        share.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { shareShot(); } });
        addBtn(btns, share);
        Button del = Ui.pillButton(this, "Видалити");
        del.setTextColor(0xFFFF6961);
        del.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { deleteShot(); } });
        addBtn(btns, del);
        Button open = Ui.pillButton(this, "Відкрити");
        open.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openShot(); } });
        addBtn(btns, open);
        col.addView(btns, topGap(10));
        win.expanded(id, g, col);
    }

    private void shareShot() {
        Uri u = shotUri;
        shotUri = null;
        render();
        if (u == null) return;
        try {
            Intent s = new Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, u);
            s.setClipData(ClipData.newRawUri("", u));
            s.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent ch = Intent.createChooser(s, "Поділитися скриншотом");
            ch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(ch);
        } catch (Throwable t) {
            Log.w(TAG, "share", t);
            toast("Не вдалося поділитися");
        }
    }

    private void openShot() {
        Uri u = shotUri;
        shotUri = null;
        render();
        if (u == null) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, "image/*");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "open shot", t);
        }
    }

    private void deleteShot() {
        final Uri u = shotUri;
        shotUri = null;
        render();
        if (u == null) return;
        final ContentResolver cr = getContentResolver();
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.IS_TRASHED, 1);
                    msg = cr.update(u, v, null, null) > 0 ? "Скриншот у кошику" : null;
                    if (msg == null) msg = cr.delete(u, null, null) > 0 ? "Скриншот видалено" : "Не вдалося видалити";
                } catch (Throwable t) {
                    msg = "Не вдалося видалити";
                }
                final String m = msg;
                h.post(new Runnable() { @Override public void run() { toast(m); } });
            }
        }).start();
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
