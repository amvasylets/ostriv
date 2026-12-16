package ua.ostriv;

import android.accessibilityservice.AccessibilityService;
import android.app.AlarmManager;
import android.hardware.HardwareBuffer;
import android.provider.AlarmClock;
import android.provider.Settings;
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
import android.telephony.TelephonyManager;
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
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/** Сам острів: спеціальні можливості дають право малювати поверх усього (і на заблокованому екрані). */
public class IslandService extends AccessibilityService
        implements IslandWindow.Host, SharedPreferences.OnSharedPreferenceChangeListener, Status.Listener, Bar.Host {
    static final String TAG = "Ostriv";
    static volatile IslandService inst;

    private static final long PENDING_MS = 20000, CHARGE_MS = 4000, MEDIA_PAUSED_MS = 10 * 60000, PANEL_MS = 7000;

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
    private boolean navExpanded, alertOn, alertYellow, extrasReady;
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

    // рядок стану, панель значків, будильник, оновлення
    private Status st;
    private Bar bar;
    private Item alarmRing;
    private boolean fullscreen, coversRight, alarmMin, timerExpanded, previewOn, updShow, grantsTried, barDark;
    private long panelUntil, timerUntil, updUntil, lastSample;
    private int lowBattShown = 101, dragStartVol, dragLastVol = -1, screenW;
    private String fgPkg = "", imePkg = "", mediaHidden, updStep;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    /** Для перевірки на емуляторі (там немає Shizuku): показати свій рядок стану. */
    private boolean forceBar, customBar;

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
        st = new Status(this, h, this);
        bar = new Bar(this, getSystemService(android.view.WindowManager.class), st, this);
        readLook();
        try {
            String ime = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime != null && ime.contains("/")) imePkg = ime.substring(0, ime.indexOf('/'));
        } catch (Throwable ignored) {}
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
        registerReceiver(phoneRx, new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), Context.RECEIVER_EXPORTED);
        dm.registerDisplayListener(displayL, h);
        setupTorch();
        setupExtras();
        st.start();
        try { Shizuku.addBinderReceivedListenerSticky(shizukuL); } catch (Throwable ignored) {}
        Prefs.get(this).registerOnSharedPreferenceChangeListener(this);
        started = true;
        onListenerReady();
        CleanupReceiver.schedule(this);
        CleanupReceiver.runAsync(this);
        h.postDelayed(new Runnable() { @Override public void run() { autoUpdateCheck(); } }, 90000);
        h.postDelayed(new Runnable() { @Override public void run() { svitloFetch(true); } }, 4000);
        Log.i(TAG, "service connected");
    }

    /** Shizuku з'явився: видати решту дозволів (тип мережі, свій рядок стану, оновлення) і застосувати зміни. */
    private final Shizuku.OnBinderReceivedListener shizukuL = new Shizuku.OnBinderReceivedListener() {
        @Override public void onBinderReceived() {
            h.post(new Runnable() { @Override public void run() { ensureGrants(); applyTweaks(); } });
        }
    };

    private void ensureGrants() {
        if (grantsTried || !Shell.granted()) return;
        StringBuilder cmd = new StringBuilder();
        String p = getPackageName();
        if (checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            cmd.append("pm grant ").append(p).append(" android.permission.READ_PHONE_STATE; ");
        if (!getPackageManager().canRequestPackageInstalls()) cmd.append("appops set ").append(p).append(" REQUEST_INSTALL_PACKAGES allow; ");
        grantsTried = true;
        if (cmd.length() == 0) return;
        Shell.async(cmd.toString(), new Shell.Callback() {
            @Override public void done(String out) {
                if (st != null) st.restartTelephony();
                applyTweaks();
                render();
            }
        });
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
        try { showCallChip(); } catch (Throwable ignored) {}
        try { unregisterReceiver(phoneRx); } catch (Throwable ignored) {}
        try { Tweaks.setHeadsUp(this, true); } catch (Throwable ignored) {}
        try { Tweaks.resetStatusBar(); } catch (Throwable ignored) {}
        try { if (bar != null) bar.hide(); } catch (Throwable ignored) {}
        try { if (st != null) st.stop(); } catch (Throwable ignored) {}
        try { Shizuku.removeBinderReceivedListener(shizukuL); } catch (Throwable ignored) {}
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
            // під час розблокування система ще мить каже «заблоковано» — перевірити ще раз
            if (l) { h.removeCallbacks(lockCheckR); h.postDelayed(lockCheckR, 700); }
        }
        // який застосунок зараз на екрані (для «ховати острів у вибраних застосунках»)
        CharSequence pk = e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ? e.getPackageName() : null;
        if (pk != null) {
            String p = pk.toString();
            if (!p.equals(getPackageName()) && !"com.android.systemui".equals(p) && !p.equals(imePkg) && !p.equals(fgPkg)) {
                fgPkg = p;
                if (Prefs.set(this, Prefs.HIDDEN_IN).contains(p) || win.kind() == IslandWindow.HIDDEN) render();
            }
        }
        if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) scheduleSample(450);
        // шторку відкрили — свій рядок стану одразу ховаємо (інакше годинники накладаються)
        checkFullscreen();
    }

    private final Runnable fsR = new Runnable() { @Override public void run() { checkFullscreen(); } };

    private final Runnable lockCheckR = new Runnable() {
        @Override public void run() {
            if (km == null || !screenOn) return;
            boolean l = km.isKeyguardLocked();
            if (l != locked) {
                locked = l;
                if (!l) lockMediaCollapsed = false;
                render();
            }
            applyTweaks();   // завжди: якщо минулого разу Shizuku не встиг — повторити
        }
    };
    private boolean sawStatusBar;

    /**
     * Повний екран (відео, ігри): у списку вікон немає системного рядка стану вгорі.
     * Вікна поверх застосунків не отримують вставок рядка стану, тому дивимось на самі вікна.
     */
    private void checkFullscreen() {
        if (!started || display == null) return;
        boolean sb = false, big = false;
        try {
            Point p = new Point();
            display.getRealSize(p);
            Rect r = new Rect();
            for (android.view.accessibility.AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) continue;
                w.getBoundsInScreen(r);
                if (r.top <= 0 && r.height() > 0 && r.height() < p.y / 4 && r.width() >= p.x * 9 / 10) sb = true;
                if (r.height() > p.y / 2) big = true;   // шторка, знімок екрана тощо — це не «повний екран»
            }
        } catch (Throwable t) {
            return;
        }
        if (sb) sawStatusBar = true;
        if (big != shadeOpen) {
            shadeOpen = big;
            Log.i(TAG, "shade " + big);
            updateBarVisibility();
        }
        long now = SystemClock.uptimeMillis();
        boolean candidate = sawStatusBar && !sb && !big && screenOn && !locked;
        if (!candidate) {
            fsSince = 0;
            if (!sb && big) return;                   // поки відкрита шторка — нічого не міняємо
            setFullscreen(false);
            return;
        }
        // рядок стану зникає й на мить, коли закривається шторка — чекаємо, чи це надовго
        if (fsSince == 0) fsSince = now;
        if (now - fsSince >= 650) setFullscreen(true);
        else { h.removeCallbacks(fsR); h.postDelayed(fsR, 700 - (now - fsSince)); }
    }

    private long fsSince;
    private boolean shadeOpen;

    /** Свій рядок стану не показуємо поверх шторки, екрана блокування і в повноекранних застосунках. */
    private void updateBarVisibility() {
        if (bar == null) return;
        boolean hd = fullscreen || shadeOpen || locked;
        if (locked && bar.added() && !bar.hiddenNow()) Log.i(TAG, "bar hidden on lock");
        bar.setHidden(hd);
    }

    private void setFullscreen(boolean fs) {
        if (fs == fullscreen) return;
        fullscreen = fs;
        Log.i(TAG, "fullscreen " + fs);
        updateBarVisibility();
        render();
    }

    @Override public void onInterrupt() {}

    @Override public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if (Prefs.SVITLO_QUEUE.equals(key) || Prefs.SVITLO.equals(key)) svitloFetch(true);
        readLook();
        applyTweaks();
        if (win != null) win.forceRebuild();
        render();
    }

    private void readLook() {
        if (win == null) return;
        win.anim = Prefs.s(this, Prefs.ANIM);
        win.sizeW = Prefs.i(this, Prefs.SIZE_W);
        win.sizeTop = Prefs.i(this, Prefs.SIZE_TOP);
        win.sizeBottom = Prefs.i(this, Prefs.SIZE_BOTTOM);
        win.sizeX = Prefs.i(this, Prefs.SIZE_X);
    }

    /** Системні зміни відповідно до налаштувань. */
    private void applyTweaks() {
        boolean on = Prefs.b(this, Prefs.ENABLED);
        boolean listener = NotifListener.inst != null;
        Tweaks.setHeadsUp(this, !(on && listener && Prefs.b(this, Prefs.NOTIF_SHOW) && Prefs.b(this, Prefs.HIDE_HEADS_UP)));
        applyStatusBar();
    }

    /** Рядок стану: свій (більший годинник, Wi-Fi або 4G, батарея) або стандартний із прихованими частинами. */
    private void applyStatusBar() {
        if (bar == null) return;
        boolean on = Prefs.b(this, Prefs.ENABLED);
        String shade = Prefs.s(this, Prefs.SHADE_BLOCK);
        boolean block = on && ("always".equals(shade) || ("lock".equals(shade) && locked));
        boolean want = on && screenOn && Prefs.b(this, Prefs.SB_CUSTOM) && (Shell.granted() || Tweaks.hidingSystem() || forceBar);
        if (want) {
            boolean was = bar.added();
            bar.show();
            if (!was && bar.added()) win.raise();
        } else bar.hide();
        boolean custom = want && bar.added();
        bar.setActive(custom);
        customBar = custom;
        updateBarVisibility();
        if (custom) {
            bar.showIcons = false;                      // значки сповіщень — в острові, біля годинника їх немає
            bar.showClock = !Prefs.b(this, Prefs.HIDE_CLOCK);
            bar.wifiOffIcon = "icon".equals(Prefs.s(this, Prefs.WIFI_ON));
            bar.applySizes();
            bar.update();
            Tweaks.statusBar(block, true, true, true);
        } else {
            Tweaks.statusBar(block, on && Prefs.b(this, Prefs.NOTIF_SHOW), on && Prefs.b(this, Prefs.HIDE_CLOCK), on && coversRight);
        }
        if (!on) showCallChip();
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
                    panelUntil = 0;
                    timerExpanded = false;
                    applyTweaks();
                    break;
                case Intent.ACTION_SCREEN_ON:
                    screenOn = true;
                    locked = km != null && km.isKeyguardLocked();
                    applyTweaks();
                    autoUpdateCheck();
                    svitloFetch(false);
                    // екран блокування іноді з'являється на мить пізніше — перевірити ще раз
                    for (long d : new long[]{300, 1000, 2500}) h.postDelayed(lockCheckR, d);
                    break;
                case Intent.ACTION_USER_PRESENT:
                    locked = false;
                    lockMediaCollapsed = false;
                    applyTweaks();
                    // після розблокування ще раз перевірити: шторка на основному екрані має витягуватись
                    for (long d : new long[]{300, 1000, 2500}) h.postDelayed(lockCheckR, d);
                    scheduleSample(600);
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
        // лишилось відкладеним після перезапуску острова — повернути, щоб не сховався наступний дзвінок
        if (callHiddenKey == null) for (StatusBarNotification sbn : NotifListener.snoozed())
            if (isDialer(sbn.getPackageName())) NotifListener.unsnooze(sbn.getKey());
        for (StatusBarNotification sbn : NotifListener.active()) {
            if (getPackageName().equals(sbn.getPackageName())) continue;
            Item it = Item.from(this, sbn, false);
            if (it == null) continue;
            if (it.type == Item.CALL_IN) callIn = it;
            else if (it.type == Item.CALL_ON) callOn = it;
            else if (it.type == Item.TIMER) timer = it;
            else if (it.type == Item.ALARM) alarmRing = it;
            else seen.add(it.key);   // старі повідомлення не вистрибують
        }
        hideCallChip();
        // сповіщення, що вже є в шторці, — одразу в острові (значками), без розгортання
        java.util.Set<String> ex = Prefs.excluded(this);
        for (StatusBarNotification sbn : NotifListener.loud()) {
            String p = sbn.getPackageName();
            if (getPackageName().equals(p) || "android".equals(p) || "com.android.systemui".equals(p) || ex.contains(p)) continue;
            Item it = Item.from(this, sbn, false);
            if (it != null && it.type == Item.MESSAGE && !pending.containsKey(it.key)) pending.put(it.key, it);
        }
        refreshShade();
    }

    // ---- значки сповіщень в острові: стільки, скільки їх у шторці ----

    /** Хто пише: фото людини або чату (як у сповіщенні), інакше значок застосунку; найновіші — першими. */
    private static final class Face {
        final Drawable d;
        final CharSequence name;
        Face(Drawable d, CharSequence name) { this.d = d; this.name = name; }
    }

    private final List<Face> shadeFaces = new ArrayList<>();
    private int shadeCount;
    private String shadeSig = "";

    private final Runnable shadeR = new Runnable() { @Override public void run() { refreshShade(); } };

    private void scheduleShade() {
        h.removeCallbacks(shadeR);
        h.postDelayed(shadeR, 120);
    }

    /** Ті самі сповіщення, що система показала б значками в рядку стану (без тихих, без плеєра, дзвінка, таймера, навігації). */
    private void refreshShade() {
        List<StatusBarNotification> l = NotifListener.loud();
        java.util.Collections.sort(l, new java.util.Comparator<StatusBarNotification>() {
            @Override public int compare(StatusBarNotification a, StatusBarNotification b) { return Long.compare(b.getPostTime(), a.getPostTime()); }
        });
        java.util.Set<String> ex = Prefs.excluded(this);
        LinkedHashMap<String, StatusBarNotification> byPkg = new LinkedHashMap<>();
        List<StatusBarNotification> shown = new ArrayList<>();
        int count = 0;
        StringBuilder sig = new StringBuilder();
        for (StatusBarNotification sbn : l) {
            String p = sbn.getPackageName();
            Notification n = sbn.getNotification();
            if (n == null || getPackageName().equals(p) || "android".equals(p) || "com.android.systemui".equals(p) || ex.contains(p)) continue;
            Bundle e = n.extras;
            if (e != null && e.containsKey(Notification.EXTRA_MEDIA_SESSION)) continue;
            if (Notification.CATEGORY_CALL.equals(n.category)) continue;
            if (Item.phoneStatus(sbn)) continue;                 // «Дзвінок через Wi-Fi» — не значком в острові
            if (sbn.isOngoing() && (Item.isNav(p) || (e != null && e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)))) continue;
            if (Notification.CATEGORY_ALARM.equals(n.category) && n.fullScreenIntent != null) continue;
            if (!byPkg.containsKey(p)) byPkg.put(p, sbn);
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) == 0) {
                count++;
                shown.add(sbn);
            }
            sig.append(sbn.getKey()).append('@').append(sbn.getPostTime()).append(';');
        }
        count = Math.max(count, byPkg.size());
        String ns = sig.toString();
        if (ns.equals(shadeSig)) return;
        shadeSig = ns;
        shadeCount = count;
        shadeFaces.clear();
        java.util.Set<String> pkgIcon = new java.util.HashSet<>();
        if (shown.isEmpty()) shown.addAll(byPkg.values());
        for (StatusBarNotification sbn : shown) {
            if (shadeFaces.size() >= 3) break;
            Item it = pending.get(sbn.getKey());
            if (it == null) it = Item.from(this, sbn, false);
            if (it != null && it.avatar != null) {           // фото того, хто пише (або чату)
                shadeFaces.add(new Face(it.avatar, it.title));
            } else if (pkgIcon.add(sbn.getPackageName())) {  // без фото — значок застосунку, один на застосунок
                Drawable d = it != null && it.appIcon != null ? it.appIcon : Item.appIcon(this, sbn.getPackageName());
                shadeFaces.add(new Face(d, it != null ? it.title : null));
            }
        }
        // у списку для розгортання лишаються лише ті, що ще є в шторці
        render();
    }

    void onPosted(StatusBarNotification sbn, int importance) {
        if (!started) return;
        String pkg = sbn.getPackageName();
        if (getPackageName().equals(pkg)) return;
        scheduleShade();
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
            hideCallChip();
            render();
            return;
        }
        if (it.type == Item.TIMER) {
            boolean newKey = timer == null || !timer.key.equals(it.key);
            timer = it;
            if (newKey) win.forceRebuild();
            render();
            return;
        }
        if (it.type == Item.ALARM) {
            boolean first = alarmRing == null || !alarmRing.key.equals(it.key);
            alarmRing = it;
            if (first) alarmMin = false;
            win.forceRebuild();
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
        if (again && alertOn && alertItem != null && alertItem.key.equals(it.key)) {
            detectSpecial(it);                          // те саме сповіщення тривоги змінилось на «відбій»
        }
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
        // у «Не турбувати» — лише таблетка з числом, без розгортання (тривогу показуємо завжди)
        boolean quiet = Prefs.b(this, Prefs.DND_QUIET) && st != null && st.dnd() && it.alert == 0;
        if (!locked && !quiet && !(expanded != null && hold)) {
            expanded = it;
            hold = false;
            expandedUntil = now + expandMs();
            win.forceRebuild();
        }
        render();
        tick();
    }

    private long expandMs() {
        try { return Long.parseLong(Prefs.s(this, Prefs.POPUP)) * 1000L; } catch (Throwable t) { return 7000; }
    }



    // ---- системна позначка дзвінка («📞 01:24» біля годинника) ----
    // Android 17 малює її зі сповіщення дзвонилки. На час розмови відкладаємо це сповіщення: розмову показує острів.
    // Відкладене сповіщення глушить і наступні з тим самим ключем, тому на другий вхідний і кінець розмови — одразу повертаємо.

    private static final long CALL_SNOOZE_MS = 60000, CALL_RENEW_MS = 40000;
    private String callHiddenKey;
    private boolean callRinging;

    boolean callHidden(String key) { return key.equals(callHiddenKey); }

    private boolean inPhoneCall() {
        try {
            return getSystemService(TelecomManager.class).isInCall();
        } catch (Throwable t) {
            return false;                                // немає READ_PHONE_STATE — не дізнаємось про кінець, тож не ховаємо
        }
    }

    private boolean isDialer(String pkg) {
        try { return pkg.equals(getSystemService(TelecomManager.class).getDefaultDialerPackage()); } catch (Throwable t) { return false; }
    }

    /** Лише розмова телефоном, коли вже йде лічильник (до того острову потрібні оновлення сповіщення). */
    private void hideCallChip() {
        if (callOn == null || !callOn.chrono || callRinging || !Prefs.b(this, Prefs.ENABLED)
                || !isDialer(callOn.pkg) || !inPhoneCall()) return;
        callHiddenKey = callOn.key;
        if (!NotifListener.snooze(callHiddenKey, CALL_SNOOZE_MS)) { callHiddenKey = null; return; }
        Log.i(TAG, "call chip hidden");
        h.removeCallbacks(callRenewR);
        h.postDelayed(callRenewR, CALL_RENEW_MS);
    }

    private final Runnable callRenewR = new Runnable() {
        @Override public void run() {
            if (callHiddenKey == null) return;
            if (!inPhoneCall()) { callEnded(); return; }
            if (!NotifListener.snooze(callHiddenKey, CALL_SNOOZE_MS)) { showCallChip(); return; }
            h.postDelayed(this, CALL_RENEW_MS);
        }
    };

    private void showCallChip() {
        if (callHiddenKey == null) return;
        String k = callHiddenKey;
        callHiddenKey = null;
        h.removeCallbacks(callRenewR);
        NotifListener.unsnooze(k);
        Log.i(TAG, "call chip released");
    }

    private void callEnded() {
        String k = callHiddenKey;
        showCallChip();
        if (k != null) onRemoved(k);
    }

    private final BroadcastReceiver phoneRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String s = i.getStringExtra(TelephonyManager.EXTRA_STATE);
            Log.i(TAG, "phone state " + s);
            callRinging = TelephonyManager.EXTRA_STATE_RINGING.equals(s);
            if (callRinging) showCallChip();             // другий вхідний — дзвонилка має його показати
            else if (TelephonyManager.EXTRA_STATE_IDLE.equals(s)) callEnded();
            else if (callHiddenKey == null) hideCallChip();
        }
    };

    void onRemoved(String key) {
        if (!started || key == null) return;
        if (callIn != null && key.equals(callIn.key)) { callIn = null; restoreRinger(); }
        if (callOn != null && key.equals(callOn.key)) { callOn = null; restoreRinger(); }
        if (timer != null && key.equals(timer.key)) timer = null;
        if (nav != null && key.equals(nav.key)) { nav = null; navExpanded = false; }
        if (alarmRing != null && key.equals(alarmRing.key)) { alarmRing = null; alarmMin = false; }
        if (alertItem != null && key.equals(alertItem.key)) { alertOn = false; alertItem = null; }   // тривога зникла зі шторки
        scheduleShade();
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
            if (shotUri != null && now >= shotUntil) shotUri = null;
            if (navExpanded && now >= navExpandedUntil) navExpanded = false;
            if (alertOn && now >= alertUntil) alertOn = false;
            if (timerExpanded && now >= timerUntil) timerExpanded = false;
            if (updShow && now >= updUntil && updStep == null) updShow = false;
            render();
            tick();
        }
    };

    private void tick() {
        h.removeCallbacks(tickR);
        long now = SystemClock.uptimeMillis(), next = Long.MAX_VALUE;
        if (expanded != null && !hold) next = Math.min(next, expandedUntil);
        if (chargingUntil > now) next = Math.min(next, chargingUntil);
        if (tUntil > now) next = Math.min(next, tUntil);
        if (volUntil > now) next = Math.min(next, volUntil);
        if (shotUri != null) next = Math.min(next, shotUntil);
        if (navExpanded) next = Math.min(next, navExpandedUntil);
        if (alertOn) next = Math.min(next, alertUntil);
        if (panelUntil > now) next = Math.min(next, panelUntil);
        if (timerExpanded) next = Math.min(next, timerUntil);
        if (updShow) next = Math.min(next, updUntil);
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
        expandedUntil = now + expandMs();
        if (win != null) win.forceRebuild();
        render();
        tick();
    }

    /** Пробний показ для перевірки (кнопка в налаштуваннях і тест на емуляторі). */
    void demo(String kind) {
        if ("panel".equals(kind)) { showPanelNow(); return; }
        if ("bar".equals(kind)) { forceBar = true; applyStatusBar(); scheduleSample(300); return; }
        if ("update".equals(kind)) {
            Prefs.put(this, Prefs.UPD_VER, "9.9.9");
            Prefs.put(this, Prefs.UPD_URL, "");
            Prefs.put(this, Prefs.UPD_NOTES, "Пробна картка оновлення");
            updShow = true;
            updStep = null;
            updUntil = SystemClock.uptimeMillis() + 15000;
            win.forceRebuild();
            render();
            tick();
            return;
        }
        demo();
    }

    /** Попередній показ таблетки на екрані «Розмір і положення». */
    void preview(boolean on) {
        previewOn = on;
        if (win != null) win.forceRebuild();
        render();
    }

    // ---------------- плеєр ----------------

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsL = new MediaSessionManager.OnActiveSessionsChangedListener() {
        @Override public void onActiveSessionsChanged(List<MediaController> list) { pickMedia(list); }
    };

    /** Пауза між піснями — не перемикатися одразу на «Світло». */
    private static final long MEDIA_GRACE_MS = 4000;
    private long mediaStoppedAt;
    private boolean mediaWasPlaying;
    private final Runnable renderLaterR = new Runnable() { @Override public void run() { render(); } };

    /** Музика грає (або щойно, кілька секунд тому, ще грала). */
    private boolean mediaPlayingNow() {
        return media != null && (playing(media) || SystemClock.elapsedRealtime() - mediaStoppedAt < MEDIA_GRACE_MS);
    }

    /** «Світло» — постійний стан острова (якщо вже був пуш і ввімкнено «Світло»). */
    private boolean svitloShown() {
        return Prefs.b(this, Prefs.SVITLO) && !Prefs.s(this, Prefs.SVITLO_STATE).isEmpty();
    }

    private final MediaController.Callback mediaCb = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) {
            boolean p = media != null && playing(media);
            if (p) mediaPlayingAt = SystemClock.elapsedRealtime();
            else {
                if (mediaWasPlaying) {
                    // музика перестала грати — за кілька секунд острів повернеться до «Світла»
                    mediaStoppedAt = SystemClock.elapsedRealtime();
                    h.removeCallbacks(renderLaterR);
                    h.postDelayed(renderLaterR, MEDIA_GRACE_MS + 200);
                }
                refreshSessions();
            }
            mediaWasPlaying = p;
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
        if (mediaHidden != null) {                       // свайпом угору сховали — до наступної пісні
            if (mediaHidden.equals(media.getPackageName() + ":" + mediaTitle(md))) return false;
            mediaHidden = null;
        }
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
        screenW = g.sw;
        if (g.landscape && !Prefs.b(this, Prefs.LANDSCAPE)) { win.hide(); return; }
        long now = SystemClock.uptimeMillis();

        if (previewOn) { compactPreview(g); return; }
        if (callIn != null && !locked && Prefs.b(this, Prefs.CALLS)) { showCall(g); return; }
        if (alarmRing != null && !locked) {
            if (alarmMin) compactAlarmRing(g); else showAlarm(g);
            return;
        }
        // повноекранний застосунок або застосунок зі списку — острів ховається (крім важливого)
        boolean quiet = !locked && ((fullscreen && Prefs.b(this, Prefs.FS_HIDE)) || Prefs.set(this, Prefs.HIDDEN_IN).contains(fgPkg));
        if (quiet) {
            if (now < volUntil) compactVolume(g);
            else if (alertOn && now < alertUntil && Prefs.b(this, Prefs.ALERTS)) compactAlert(g);
            else { compactKind = "hidden"; win.hide(); }
            return;
        }
        if (shotUri != null && now < shotUntil && !locked) { showShot(g); return; }
        if (expanded != null && !locked) { showNotif(g); return; }
        if (updShow && !locked) { showUpdate(g); return; }
        if (panelUntil > now && !locked) { showPanel(g); return; }
        if (timerExpanded && timer != null && !locked) { showTimer(g); return; }
        boolean mediaOk = mediaVisible();
        boolean svitlo = svitloShown();
        // на заблокованому екрані плеєр — поки грає музика; на паузі — знову «Світло»
        if (mediaOk && (mediaExpanded || (locked && !lockMediaCollapsed && (mediaPlayingNow() || !svitlo)))) { showMedia(g); return; }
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
        boolean notifPill = !locked && Prefs.b(this, Prefs.NOTIF_SHOW) && (shadeCount > 0 || !pending.isEmpty());
        if (mediaOk && mediaPlayingNow()) { compactMedia(g); return; }
        if (notifPill) { compactNotif(g); return; }
        // звичайний стан острова — «Світло є» / «Немає світла» (і на заблокованому екрані)
        if (svitlo) { compactSvitlo(g); return; }
        if (mediaOk) { compactMedia(g); return; }
        if (Prefs.b(this, Prefs.ALARM) && st != null && st.nextAlarm() > 0) { compactAlarm(g); return; }
        compactKind = "idle";
        win.idle(g);
    }

    // ---- рядок стану ----

    @Override public void onStatus() {
        if (bar != null && bar.visible()) bar.update();
        lowBattery();
        // панель і таблетка будильника перебудовуються лише тоді, коли значення справді змінились (id містить значення)
        if ("panel".equals(compactKind) || "c_alarm".equals(compactKind) || "idle".equals(compactKind)) render();
    }

    @Override public void onFullscreen(boolean fs) {}

    // ---- дотики в рядку стану ----

    @Override public void onBarTap(String what) {
        Log.i(TAG, "bar tap " + what);
        tickVibrate();
        switch (what) {
            case "clock":                                   // будильники
                startSafe(new Intent(AlarmClock.ACTION_SHOW_ALARMS));
                break;
            case "wifi":                                    // вимкнути Wi-Fi
                toggle("cmd wifi set-wifi-enabled disabled || svc wifi disable", new Intent(Settings.Panel.ACTION_WIFI));
                break;
            case "wifioff":                                 // увімкнути Wi-Fi
                wifiOn();
                break;
            case "net": {                                   // мобільний інтернет: увімкнути / вимкнути
                boolean on = st == null || st.dataEnabled();
                toggle(on ? "svc data disable" : "svc data enable", new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY));
                break;
            }
            case "bat": {                                   // економія заряду: увімкнути / вимкнути
                boolean on = st != null && st.saver();
                toggle("cmd power set-mode " + (on ? 0 : 1), new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS));
                break;
            }
            default: break;
        }
    }

    @Override public void onBarLong(String what) {
        Log.i(TAG, "bar long " + what);
        if ("net".equals(what) && "long".equals(Prefs.s(this, Prefs.WIFI_ON))) { vibrate(); wifiOn(); }
    }

    @Override public void onBarSwipe(boolean right) {
        performGlobalAction(right ? GLOBAL_ACTION_QUICK_SETTINGS : GLOBAL_ACTION_NOTIFICATIONS);
    }

    private void wifiOn() {
        toggle("cmd wifi set-wifi-enabled enabled || svc wifi enable", new Intent(Settings.Panel.ACTION_WIFI));
    }

    /** Через Shizuku — одразу; без нього — відкрити відповідні налаштування. */
    private void toggle(String cmd, Intent fallback) {
        if (Shell.granted()) {
            Shell.async(cmd, new Shell.Callback() {
                @Override public void done(String out) {
                    Log.i(TAG, "toggle: " + out);
                    refreshBarSoon();
                }
            });
        } else startSafe(fallback);
    }

    private void refreshBarSoon() {
        h.postDelayed(new Runnable() { @Override public void run() { if (bar != null) bar.update(); } }, 700);
        h.postDelayed(new Runnable() { @Override public void run() { if (bar != null) bar.update(); } }, 2500);
    }

    private void startSafe(Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "start " + i.getAction(), t);
        }
    }

    @Override public void onBounds(int kind, Rect r) {
        Rect ir = (kind == IslandWindow.COMPACT || kind == IslandWindow.EXPANDED) ? r : null;
        if (bar != null) bar.setIsland(ir);
        // стандартний рядок стану: якщо таблетка дістає до значків праворуч — ховаємо їх, поки вона там
        boolean cover = kind == IslandWindow.COMPACT && r != null && screenW > 0 && r.right > screenW - Ui.dp(this, 118);
        if (cover != coversRight && !customBar) {
            coversRight = cover;
            h.removeCallbacks(statusR);
            h.postDelayed(statusR, cover ? 0 : 400);
        }
    }

    private final Runnable statusR = new Runnable() { @Override public void run() { applyStatusBar(); } };

    private void lowBattery() {
        if (st == null || st.battery < 0) return;
        if (st.charging) { lowBattShown = 101; return; }
        int b = st.battery;
        int thr = b <= 10 ? 10 : b <= 20 ? 20 : 101;
        if (thr < lowBattShown && extrasReady && Prefs.b(this, Prefs.LOW_BATT)) {
            lowBattShown = thr;
            flash("batt", R.drawable.ic_battery_low, Ui.RED, "Заряд " + b + "%", 0xFFFF6961, 5000);
        } else if (thr > lowBattShown) lowBattShown = thr;
    }

    // ---- колір свого рядка стану: світле тло — темний текст ----

    private final Runnable sampleR = new Runnable() { @Override public void run() { sampleBar(); } };

    private void scheduleSample(long ms) {
        if (bar == null || !bar.visible()) return;
        h.removeCallbacks(sampleR);
        h.postDelayed(sampleR, ms);
    }

    private void sampleBar() {
        if (Build.VERSION.SDK_INT < 30 || bar == null || !bar.visible() || !screenOn || locked) return;
        if (win.kind() == IslandWindow.EXPANDED) { scheduleSample(1500); return; }
        long now = SystemClock.uptimeMillis();
        if (now - lastSample < 700) { scheduleSample(700); return; }
        lastSample = now;
        final int barH = bar.height();
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, bg, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult r) {
                    HardwareBuffer hb = r.getHardwareBuffer();
                    Bitmap sw = null;
                    try {
                        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
                        if (hw == null) return;
                        sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                        hw.recycle();
                        final Boolean dark = lightBackground(sw, barH);
                        if (dark != null) h.post(new Runnable() { @Override public void run() { if (bar != null) bar.setDark(dark); } });
                    } catch (Throwable t) {
                        Log.w(TAG, "sample", t);
                    } finally {
                        if (sw != null) sw.recycle();
                        hb.close();
                    }
                }
                @Override public void onFailure(int code) { Log.w(TAG, "screenshot failed " + code); }
            });
        } catch (Throwable t) {
            Log.w(TAG, "takeScreenshot", t);
        }
    }

    /** Смуга одразу під рядком стану (там тло застосунку): світла — true, темна — false. */
    private Boolean lightBackground(Bitmap b, int barH) {
        int w = b.getWidth();
        int y0 = Math.min(b.getHeight() - 1, barH + 2), y1 = Math.min(b.getHeight() - 1, barH + Ui.dp(this, 6));
        List<Float> lum = new ArrayList<>();
        for (int y = y0; y <= y1; y += 2) {
            for (int x = 4; x < w - 4; x += 6) {
                int c = b.getPixel(x, y);
                lum.add((0.2126f * ((c >> 16) & 255) + 0.7152f * ((c >> 8) & 255) + 0.0722f * (c & 255)) / 255f);
            }
        }
        if (lum.isEmpty()) return null;
        java.util.Collections.sort(lum);
        float med = lum.get(lum.size() / 2);
        if (med > 0.62f) barDark = true;
        else if (med < 0.48f) barDark = false;
        return barDark;
    }

    // ---- розгорнуте сповіщення ----

    private void showNotif(IslandWindow.Geo g) {
        final Item it = expanded;
        String id = "notif:" + it.key + ":" + it.postTime;
        compactKind = "notif";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        View.OnClickListener openIt = new View.OnClickListener() { @Override public void onClick(View v) { open(it); } };

        // верхній рядок (обабіч камери): аватар і назва застосунку ліворуч, час праворуч
        LinearLayout head = Ui.row(this);
        LinearLayout left = Ui.row(this);
        left.addView(avatar(it.avatar != null ? it.avatar : it.appIcon, it.title, Ui.dp(this, 26)));
        TextView appName = Ui.oneLine(this, it.app, 12, Ui.GREY, false);
        LinearLayout.LayoutParams al = Ui.weight(1);
        al.leftMargin = Ui.dp(this, 8);
        left.addView(appName, al);
        boolean top = g.side == IslandWindow.TOP;
        head.addView(left, Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView when = Ui.oneLine(this, ago(it.postTime), 12, Ui.GREY, false);
        when.setGravity(Gravity.END);
        head.addView(when, top ? Ui.weight(1) : Ui.wrap());
        head.setMinimumHeight(Ui.dp(this, 28));
        col.addView(head, Ui.matchWrap());

        // заголовок — на всю ширину під камерою
        TextView title = Ui.text(this, it.title != null ? it.title : it.app, 16, Ui.WHITE, true);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(title, topGap(8));

        if (!Item.empty(it.text)) {
            TextView body = Ui.text(this, it.text, 15, Ui.TEXT, false);
            body.setLineSpacing(0, 1.15f);
            body.setOnClickListener(openIt);
            String lines = Prefs.s(this, Prefs.TEXT_LINES);
            LinearLayout.LayoutParams bl = Ui.matchWrap();
            bl.topMargin = Ui.dp(this, 6);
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
            iv.setOnClickListener(openIt);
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
        if (btns.getChildCount() > 0) col.addView(btns, topGap(10));
        // ще один дотик по розгорнутому сповіщенню — відкрити застосунок (кнопка «Відкрити» не потрібна)
        col.setOnClickListener(openIt);
        if (it.alert == 1) win.nextStroke = it.yellow ? Ui.YELLOW : Ui.RED;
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
        if ("demo".equals(it.key)) pending.remove(it.key);   // справжні лишаються, поки вони є в шторці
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

        boolean below = "below".equals(Prefs.s(this, Prefs.CALL_STYLE));
        LinearLayout main = Ui.row(this);
        main.addView(avatar(it.avatar, it.title, Ui.dp(this, 52)));
        LinearLayout names = Ui.col(this);
        CharSequence who = it.title != null ? it.title : "Невідомий номер";
        if (below) names.addView(Ui.oneLine(this, who, 17, Ui.WHITE, true));      // один рядок на всю ширину
        else {                                                                     // два рядки поруч із круглими кнопками
            TextView nm = Ui.text(this, who, 17, Ui.WHITE, true);
            nm.setMaxLines(2);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(nm);
        }
        names.addView(Ui.oneLine(this, "дзвонить…", 13, Ui.GREY, false));
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 12);
        main.addView(names, nl);
        View.OnClickListener onNo = new View.OnClickListener() { @Override public void onClick(View v) { decline(it); } };
        View.OnClickListener onYes = new View.OnClickListener() { @Override public void onClick(View v) { answer(it); } };
        if (!below) {
            ImageButton no = Ui.iconButton(this, R.drawable.ic_phone_down, Ui.WHITE, Ui.RED, Ui.dp(this, 56), Ui.dp(this, 26), "Відхилити");
            no.setOnClickListener(onNo);
            main.addView(no);
            ImageButton yes = Ui.iconButton(this, R.drawable.ic_phone, Ui.WHITE, Ui.GREEN, Ui.dp(this, 56), Ui.dp(this, 24), "Прийняти");
            LinearLayout.LayoutParams yl = new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 56));
            yl.leftMargin = Ui.dp(this, 10);
            yes.setLayoutParams(yl);
            yes.setOnClickListener(onYes);
            main.addView(yes);
        }
        col.addView(main, topGap(8));
        if (below) {
            // прямокутні кнопки під ім'ям
            LinearLayout big = Ui.row(this);
            big.addView(callButton(R.drawable.ic_phone_down, "Відхилити", Ui.RED, onNo), new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1));
            LinearLayout.LayoutParams yl = new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1);
            yl.leftMargin = Ui.dp(this, 8);
            big.addView(callButton(R.drawable.ic_phone, "Прийняти", Ui.GREEN, onYes), yl);
            col.addView(big, topGap(12));
        }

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

    private View callButton(int icon, String text, int bg, View.OnClickListener l) {
        LinearLayout b = Ui.row(this);
        b.setGravity(Gravity.CENTER);
        b.setBackground(Ui.round(bg, Ui.dp(this, 16)));
        b.addView(Ui.image(this, Ui.icon(this, icon, Ui.WHITE), Ui.dp(this, 22)));
        TextView t = Ui.text(this, text, 15, Ui.WHITE, true);
        LinearLayout.LayoutParams tl = Ui.wrap();
        tl.leftMargin = Ui.dp(this, 8);
        b.addView(t, tl);
        b.setClickable(true);
        b.setContentDescription(text);
        b.setOnClickListener(l);
        return b;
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

    /** Таблетка з музикою: ◀◀ і обкладинка ліворуч, хвилі (або ▶ на паузі) і ▶▶ праворуч. */
    private void compactMedia(IslandWindow.Geo g) {
        MediaMetadata md = media.getMetadata();
        boolean play = playing(media);
        int badge = Prefs.b(this, Prefs.MEDIA_BADGE) && !locked ? shadeCount : 0;
        String id = "c_media:" + media.getPackageName() + ":" + mediaTitle(md) + ":" + play + ":" + badge;
        compactKind = "c_media";
        if (win.current(id, g)) { animateBars(); return; }
        int btn = Ui.dp(this, 30);
        LinearLayout a = Ui.row(this);
        a.addView(Ui.iconButton(this, R.drawable.ic_prev2, Ui.WHITE, Ui.BTN, btn, Ui.dp(this, 14), "Попередня пісня"));
        View art = artView(md, Ui.dp(this, 26), Ui.dp(this, 7), Ui.dp(this, 14));
        if (!play) art.setAlpha(0.55f);
        // синя цятка з числом сповіщень на обкладинці (якщо так вибрано)
        FrameLayout artBox = new FrameLayout(this);
        artBox.setClipChildren(false);
        artBox.addView(art, new FrameLayout.LayoutParams(Ui.dp(this, 26), Ui.dp(this, 26), Gravity.BOTTOM | Gravity.START));
        if (badge > 0) {
            TextView dot = Ui.text(this, String.valueOf(badge), 9, Ui.WHITE, true);
            dot.setGravity(Gravity.CENTER);
            dot.setMinWidth(Ui.dp(this, 15));
            dot.setPadding(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0);
            android.graphics.drawable.GradientDrawable bg = Ui.round(Ui.BLUE, Ui.dp(this, 8));
            bg.setStroke(Ui.dp(this, 1.5f), 0xFF000000);
            dot.setBackground(bg);
            artBox.addView(dot, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 15), Gravity.TOP | Gravity.END));
            dot.setContentDescription(badge + " сповіщень");
        }
        LinearLayout.LayoutParams artL = new LinearLayout.LayoutParams(Ui.dp(this, badge > 0 ? 33 : 26), Ui.dp(this, badge > 0 ? 32 : 26));
        artL.leftMargin = Ui.dp(this, 8);
        a.addView(artBox, artL);
        LinearLayout b = Ui.row(this);
        if (play) b.addView(barsView(16));
        else {
            bars.clear();
            b.addView(Ui.image(this, Ui.icon(this, R.drawable.ic_play, Ui.GREY), Ui.dp(this, 16)));
        }
        View nx = Ui.iconButton(this, R.drawable.ic_next2, Ui.WHITE, Ui.BTN, btn, Ui.dp(this, 14), "Наступна пісня");
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(btn, btn);
        nl.leftMargin = Ui.dp(this, 10);
        b.addView(nx, nl);
        // кнопки лише малюються; дотики ловить сама таблетка (край — пісні, середина — пауза, вбік — гучність)
        for (View v : new View[]{a.getChildAt(0), nx}) { v.setClickable(false); v.setFocusable(false); }
        win.nextSize = IslandWindow.WIDE;
        win.nextDrag = true;
        win.compact(id, g, a, b);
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

    /** Значки сповіщень біля камери (поки вони є в шторці). А — значки ліворуч, число праворуч; Б — значки обабіч камери. */
    private void compactNotif(IslandWindow.Geo g) {
        Item last = lastPending();
        List<Face> icons = new ArrayList<>(shadeFaces);
        int n = Math.max(shadeCount, pending.size());
        if (icons.isEmpty() && last != null) icons.add(new Face(last.avatar != null ? last.avatar : last.appIcon, last.title));
        boolean b2 = "b".equals(Prefs.s(this, Prefs.NOTIF_STYLE));
        String id = "c_notif:" + (b2 ? "b:" : "a:") + n + ":" + shadeSig + (last != null ? last.key : "");
        compactKind = "c_notif";
        if (win.current(id, g)) return;
        int sz = Ui.dp(this, 24);
        LinearLayout a = Ui.row(this), b = Ui.row(this);
        int leftN = b2 ? Math.min(2, icons.size()) : Math.min(3, icons.size());
        for (int i = 0; i < leftN; i++) addIcon(a, icons.get(i), sz);
        if (b2) {
            if (icons.size() > 2) addIcon(b, icons.get(2), sz);
            if (icons.size() > 3) {
                TextView more = Ui.text(this, "+" + (icons.size() - 3), 12, Ui.GREY, true);
                LinearLayout.LayoutParams ml = Ui.wrap();
                ml.leftMargin = Ui.dp(this, 6);
                b.addView(more, ml);
            }
        } else {
            // число сповіщень — просто біла цифра, без кружечка
            TextView c = Ui.text(this, String.valueOf(n), 15, Ui.WHITE, true);
            c.setGravity(Gravity.CENTER);
            c.setMinWidth(Ui.dp(this, 12));
            b.addView(c, Ui.wrap());
        }
        a.setContentDescription(n + " сповіщень");
        if (last != null && last.alert == 1) {
            win.nextBg = last.yellow ? ALERT_BG_YELLOW : ALERT_BG_RED;
            win.nextStroke = last.yellow ? Ui.YELLOW : Ui.RED;
        }
        win.nextSize = IslandWindow.NARROW;
        win.compact(id, g, a, b.getChildCount() > 0 ? b : null);
    }

    /** Кругле фото з чорною облямівкою; кожне наступне трохи заходить під попереднє (як стос). */
    private void addIcon(LinearLayout row, Face f, int sz) {
        int ring = Ui.dp(this, 2);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(0xFF000000, (sz + 2 * ring) / 2f));
        View av = avatar(f.d, f.name, sz);
        box.addView(av, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(sz + 2 * ring, sz + 2 * ring);
        int i = row.getChildCount();
        if (i > 0) p.leftMargin = -Ui.dp(this, 9);
        box.setTranslationZ(-i);                       // найновіше — зверху
        row.addView(box, p);
    }

    private void compactCall(IslandWindow.Geo g) {
        String id = "c_call:" + callOn.key + ":" + callOn.chrono + ":" + callOn.when + ":" + callOn.text;
        compactKind = "c_call";
        if (win.current(id, g)) return;
        View right;
        if (callOn.chrono) {
            // співрозмовник узяв слухавку — рахуємо час розмови
            right = chrono(callOn.when > 0 ? callOn.when : callOn.postTime, false, Ui.GREEN);
        } else {
            // ще набираємо — лічильника немає, лише «Виклик…»
            CharSequence st0 = Item.empty(callOn.text) ? "Виклик…" : callOn.text;   // текст дзвонилки: «Набір…», «Дзвінок…»
            TextView t = Ui.oneLine(this, st0, 13, 0xFFA1E8B3, true);
            t.setMaxWidth(Ui.dp(this, 90));
            right = t;
        }
        win.compact(id, g, Ui.image(this, Ui.icon(this, R.drawable.ic_phone, Ui.GREEN), Ui.dp(this, 18)), right);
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

    // ---- будильник, таймер, панель значків, оновлення ----

    /** Будильник стоїть — маленька таблетка ⏰ 6:00 біля камери. */
    private void compactAlarm(IslandWindow.Geo g) {
        String txt = st.alarmText();
        String id = "c_alarm:" + txt;
        compactKind = "c_alarm";
        if (win.current(id, g)) return;
        win.nextSize = IslandWindow.NARROW;
        win.compact(id, g, Ui.image(this, Ui.icon(this, R.drawable.ic_alarm, Ui.ORANGE), Ui.dp(this, 16)),
                Ui.oneLine(this, txt, 12, Ui.ORANGE, true));
    }

    private void compactAlarmRing(IslandWindow.Geo g) {
        String id = "c_alarmring:" + alarmRing.key;
        compactKind = "c_alarmring";
        if (win.current(id, g)) return;
        win.compact(id, g, Ui.image(this, Ui.icon(this, R.drawable.ic_alarm, Ui.ORANGE), Ui.dp(this, 18)),
                Ui.oneLine(this, alarmRing.title != null ? alarmRing.title : "Будильник", 13, Ui.ORANGE, true));
    }

    /** Будильник або таймер дзвонить: картка з кнопками застосунку («Відкласти», «Вимкнути»). */
    private void showAlarm(IslandWindow.Geo g) {
        final Item it = alarmRing;
        String id = "alarm:" + it.key + ":" + it.postTime + ":" + it.title + ":" + it.text;
        compactKind = "alarm";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, "Будильник", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView app = Ui.oneLine(this, it.app, 12, Ui.GREY, false);
        app.setGravity(Gravity.END);
        head.addView(app, Ui.weight(1));
        head.setMinimumHeight(Ui.dp(this, 28));
        col.addView(head, Ui.matchWrap());
        LinearLayout row = Ui.row(this);
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.round(0xFF3A2A0A, Ui.dp(this, 26)));
        box.addView(Ui.image(this, Ui.icon(this, R.drawable.ic_alarm, Ui.ORANGE), Ui.dp(this, 28)),
                new FrameLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28), Gravity.CENTER));
        row.addView(box, new LinearLayout.LayoutParams(Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout names = Ui.col(this);
        names.addView(Ui.oneLine(this, it.title != null ? it.title : "Будильник", 20, Ui.WHITE, true));
        if (!Item.empty(it.text)) {
            TextView t = Ui.text(this, it.text, 14, Ui.GREY, false);
            t.setMaxLines(2);
            t.setPadding(0, Ui.dp(this, 3), 0, 0);
            names.addView(t);
        }
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 12);
        row.addView(names, nl);
        col.addView(row, topGap(8));
        LinearLayout btns = Ui.row(this);
        for (final Notification.Action a : it.actions) {
            Button b = Ui.pillButton(this, a.title);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendPi(a.actionIntent, null); }
            });
            addBtn(btns, b);
        }
        if (btns.getChildCount() > 0) col.addView(btns, topGap(12));
        col.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sendPi(it.content, null); } });
        win.nextStroke = Ui.ORANGE;
        win.expanded(id, g, col);
    }

    /** Таймер / секундомір: великий час і кнопки застосунку. Ще один дотик — відкрити застосунок. */
    private void showTimer(IslandWindow.Geo g) {
        final Item it = timer;
        String id = "timer:" + it.key + ":" + it.when + ":" + it.actions.size();
        compactKind = "timer";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, it.countDown ? "Таймер" : "Секундомір", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView app = Ui.oneLine(this, it.app, 12, Ui.GREY, false);
        app.setGravity(Gravity.END);
        head.addView(app, Ui.weight(1));
        head.setMinimumHeight(Ui.dp(this, 28));
        col.addView(head, Ui.matchWrap());
        LinearLayout row = Ui.row(this);
        row.addView(Ui.image(this, Ui.icon(this, R.drawable.ic_timer, Ui.ORANGE), Ui.dp(this, 30)));
        Chronometer c = chrono(it.when, it.countDown, Ui.ORANGE);
        c.setTextSize(34);
        LinearLayout.LayoutParams cl = Ui.weight(1);
        cl.leftMargin = Ui.dp(this, 12);
        row.addView(c, cl);
        col.addView(row, topGap(8));
        if (!Item.empty(it.title)) col.addView(Ui.oneLine(this, it.title, 14, Ui.GREY, false), topGap(4));
        LinearLayout btns = Ui.row(this);
        for (final Notification.Action a : it.actions) {
            Button b = Ui.pillButton(this, a.title);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { sendPi(a.actionIntent, null); timerUntil = SystemClock.uptimeMillis() + 8000; tick(); }
            });
            addBtn(btns, b);
        }
        if (btns.getChildCount() > 0) col.addView(btns, topGap(12));
        col.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendPi(it.content, null); timerExpanded = false; render(); }
        });
        win.expanded(id, g, col);
    }

    /** Дотик до острова, коли сповіщень немає: усі значки стану. Дотик до значка — відкриває його налаштування. */
    private void showPanel(IslandWindow.Geo g) {
        String alarm = st.alarmText();
        int ring = st.ringer();
        String net = st.netName();
        String id = "panel:" + st.wifi + net + st.level + st.battery + st.charging + st.btOn() + st.btAudio() + alarm + st.vpn + st.dnd() + ring;
        compactKind = "panel";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        // місце під камеру (як у макеті: значки починаються нижче отвору)
        int winY = Math.max(Ui.dp(this, 4), g.cam.top - Ui.dp(this, 10));
        int gap = g.side == IslandWindow.TOP ? Math.max(Ui.dp(this, 8), g.cam.bottom + Ui.dp(this, 8) - winY - Ui.dp(this, 12)) : Ui.dp(this, 4);
        col.addView(Ui.space(this, 1, gap));
        List<View> tiles = new ArrayList<>();
        tiles.add(tile(Ui.image(this, Ui.icon(this, st.wifi ? R.drawable.ic_wifi : R.drawable.ic_wifi_off, st.wifi ? Ui.WHITE : Ui.GREY), Ui.dp(this, 20)),
                "Wi-Fi", st.wifi ? "Є" : "Немає", new Intent(Settings.Panel.ACTION_WIFI)));
        TextView nt = Ui.text(this, net.isEmpty() ? "—" : net, 15, Ui.WHITE, true);
        nt.setGravity(Gravity.CENTER);
        String op = st.operator();
        tiles.add(tile(nt, op.isEmpty() ? "Мережа" : op, bars(st.level), new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)));
        Bar.BatteryView bv = new Bar.BatteryView(this);
        bv.setLevel(st.battery, st.charging);
        bv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 18)));
        tiles.add(tile(bv, "Батарея", st.battery >= 0 ? st.battery + "%" : "—", new Intent(Intent.ACTION_POWER_USAGE_SUMMARY)));
        boolean bt = st.btOn(), bta = st.btAudio();
        tiles.add(tile(Ui.image(this, Ui.icon(this, R.drawable.ic_bt, bt ? Ui.BLUE : Ui.GREY), Ui.dp(this, 20)),
                "Bluetooth", bta ? "Навушн." : bt ? "Увімк." : "Вимк.", new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));
        tiles.add(tile(Ui.image(this, Ui.icon(this, R.drawable.ic_alarm, alarm.isEmpty() ? Ui.GREY : Ui.ORANGE), Ui.dp(this, 20)),
                "Будильник", alarm.isEmpty() ? "Немає" : alarm, new Intent(AlarmClock.ACTION_SHOW_ALARMS)));
        tiles.add(tile(Ui.image(this, Ui.icon(this, R.drawable.ic_key, st.vpn ? Ui.GREEN : Ui.GREY), Ui.dp(this, 20)),
                "VPN", st.vpn ? "Увімк." : "Вимк.", new Intent(Settings.ACTION_VPN_SETTINGS)));
        boolean dnd = st.dnd();
        tiles.add(tile(Ui.image(this, Ui.icon(this, R.drawable.ic_moon, dnd ? Ui.PURPLE : Ui.GREY), Ui.dp(this, 20)),
                "Не турбув.", dnd ? "Увімк." : "Вимк.", new Intent("android.settings.ZEN_MODE_SETTINGS")));
        int ri = ring == AudioManager.RINGER_MODE_SILENT ? R.drawable.ic_bell_off : ring == AudioManager.RINGER_MODE_VIBRATE ? R.drawable.ic_phone_vib : R.drawable.ic_bell;
        tiles.add(tile(Ui.image(this, Ui.icon(this, ri, ring == AudioManager.RINGER_MODE_SILENT ? Ui.ORANGE : Ui.WHITE), Ui.dp(this, 20)),
                "Звук", ring == AudioManager.RINGER_MODE_SILENT ? "Без звуку" : ring == AudioManager.RINGER_MODE_VIBRATE ? "Вібро" : "Дзвінок",
                new Intent(Settings.Panel.ACTION_VOLUME)));
        int cols = g.landscape ? 8 : 4;
        LinearLayout r = null;
        for (int i = 0; i < tiles.size(); i++) {
            if (i % cols == 0) {
                r = Ui.row(this);
                r.setGravity(Gravity.TOP);
                col.addView(r, i == 0 ? Ui.matchWrap() : topGap(8));
            }
            LinearLayout.LayoutParams tl = Ui.weight(1);
            if (i % cols > 0) tl.leftMargin = Ui.dp(this, 8);
            r.addView(tiles.get(i), tl);
        }
        win.expanded(id, g, col);
    }

    private static String bars(int level) {
        String[] b = {"▂", "▄", "▆", "█"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) sb.append(i < Math.max(0, level) ? b[i] : "_");
        return level < 0 ? "—" : sb.toString();
    }

    private View tile(View icon, String label, String value, final Intent open) {
        LinearLayout t = Ui.col(this);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setBackground(Ui.round(Ui.BTN, Ui.dp(this, 16)));
        t.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
        LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 20));
        il.gravity = Gravity.CENTER_HORIZONTAL;
        if (icon.getLayoutParams() != null) {
            il.width = icon.getLayoutParams().width;
            if (icon.getLayoutParams().height > 0) il.height = icon.getLayoutParams().height;
        }
        t.addView(icon, il);
        TextView l = Ui.oneLine(this, label, 11, Ui.GREY, false);
        l.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ll = Ui.matchWrap();
        ll.topMargin = Ui.dp(this, 5);
        t.addView(l, ll);
        TextView v = Ui.oneLine(this, value, 12, Ui.WHITE, true);
        v.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vl = Ui.matchWrap();
        vl.topMargin = Ui.dp(this, 3);
        t.addView(v, vl);
        t.setContentDescription(label + ": " + value);
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View vv) {
                panelUntil = 0;
                render();
                try {
                    open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(open);
                } catch (Throwable e) {
                    Log.w(TAG, "panel open", e);
                }
            }
        });
        return t;
    }

    /** Нова версія: «Оновити» / «Пізніше». */
    private void showUpdate(IslandWindow.Geo g) {
        final String ver = Prefs.s(this, Prefs.UPD_VER);
        String notes = Prefs.s(this, Prefs.UPD_NOTES);
        String id = "update:" + ver + ":" + updStep;
        compactKind = "update";
        if (win.current(id, g)) return;
        LinearLayout col = Ui.col(this);
        LinearLayout head = Ui.row(this);
        head.addView(Ui.oneLine(this, "Острів", 12, Ui.GREY, false), Ui.weight(1));
        head.addView(Ui.space(this, win.headerGap(g), 1));
        TextView r = Ui.oneLine(this, "оновлення", 12, Ui.GREY, false);
        r.setGravity(Gravity.END);
        head.addView(r, Ui.weight(1));
        head.setMinimumHeight(Ui.dp(this, 28));
        col.addView(head, Ui.matchWrap());
        LinearLayout row = Ui.row(this);
        row.addView(Ui.iconButton(this, R.drawable.ic_download, Ui.WHITE, Ui.BLUE, Ui.dp(this, 36), Ui.dp(this, 18), "Оновлення"));
        LinearLayout names = Ui.col(this);
        names.addView(Ui.oneLine(this, "Нова версія " + ver, 16, Ui.WHITE, true));
        String sub = updStep != null ? updStep : notes;
        if (!Item.empty(sub)) {
            TextView t = Ui.text(this, sub, 13, Ui.GREY, false);
            t.setMaxLines(2);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            t.setPadding(0, Ui.dp(this, 2), 0, 0);
            names.addView(t);
        }
        LinearLayout.LayoutParams nl = Ui.weight(1);
        nl.leftMargin = Ui.dp(this, 10);
        row.addView(names, nl);
        col.addView(row, topGap(8));
        if (updStep == null) {
            LinearLayout btns = Ui.row(this);
            Button ok = Ui.pillButton(this, "Оновити");
            ok.setBackground(Ui.round(Ui.BLUE, Ui.dp(this, 14)));
            ok.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { startUpdate(); } });
            addBtn(btns, ok);
            Button later = Ui.pillButton(this, "Пізніше");
            later.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { laterUpdate(); } });
            addBtn(btns, later);
            col.addView(btns, topGap(12));
        }
        win.expanded(id, g, col);
    }

    private void startUpdate() {
        String url = Prefs.s(this, Prefs.UPD_URL);
        if (url.isEmpty()) { toast("Це пробна картка — оновлення немає"); updShow = false; render(); return; }
        updStep = "Завантажую…";
        updUntil = SystemClock.uptimeMillis() + 120000;
        render();
        Updater.install(this, url, new Updater.Progress() {
            @Override public void step(String text, boolean finished, boolean ok) {
                if (finished) {
                    updStep = null;
                    updShow = false;
                    if (!ok) toast(text);
                } else updStep = text;
                render();
                tick();
            }
        });
    }

    private void laterUpdate() {
        Prefs.put(this, Prefs.UPD_LATER, Prefs.s(this, Prefs.UPD_VER) + "@" + System.currentTimeMillis());
        updShow = false;
        render();
    }

    /** Раз на добу (коли вмикається екран) — чи є нова версія. */
    private void autoUpdateCheck() {
        if (!started || !Prefs.b(this, Prefs.UPD_AUTO)) return;
        if (System.currentTimeMillis() - Prefs.l(this, Prefs.UPD_CHECKED) < 3 * 3600000L) return;   // не частіше, ніж раз на 3 години
        Updater.check(this, new Updater.Result() {
            @Override public void done(boolean newer, String ver, String notes, String err) {
                if (!newer || !started) return;
                String later = Prefs.s(IslandService.this, Prefs.UPD_LATER);
                if (later.startsWith(ver + "@")) {
                    long t = 0;
                    try { t = Long.parseLong(later.substring(later.indexOf('@') + 1)); } catch (Throwable ignored) {}
                    if (System.currentTimeMillis() - t < 24 * 3600000L) return;   // «Пізніше» — не раніше, ніж за добу
                }
                updShow = true;
                updStep = null;
                updUntil = SystemClock.uptimeMillis() + 20000;
                render();
                tick();
            }
        });
    }

    /** Попередній показ розміру: звичайна таблетка з синьою рамкою. */
    private void compactPreview(IslandWindow.Geo g) {
        String id = "c_preview:" + win.sizeW + ":" + win.sizeTop + ":" + win.sizeBottom + ":" + win.sizeX;
        compactKind = "c_preview";
        if (win.current(id, g)) return;
        win.nextStroke = 0xFF8AB4F8;
        win.compact(id, g, Ui.image(this, Ui.icon(this, R.drawable.ic_note, Ui.WHITE), Ui.dp(this, 18)),
                Ui.image(this, Ui.icon(this, R.drawable.ic_bell, Ui.WHITE), Ui.dp(this, 18)));
    }

    // ---- дотики до острова / камери ----

    @Override public void onTap() {
        vibrate();
        switch (compactKind) {
            case "c_notif":
                Item last = lastPending();
                if (last == null) { performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); return; }
                if (last != null) {
                    expanded = last;
                    hold = false;
                    expandedUntil = SystemClock.uptimeMillis() + expandMs() + 3000;
                    render();
                    tick();
                }
                return;
            case "c_media": {
                // ◀◀ ліворуч, ▶▶ праворуч, середина — пауза / відтворення
                MediaController mc = media;
                int z = win.zone();
                try {
                    if (z < 0 && mc != null) mc.getTransportControls().skipToPrevious();
                    else if (z > 0 && mc != null) mc.getTransportControls().skipToNext();
                    else playPause();
                } catch (Throwable ignored) {}
                return;
            }
            case "c_call":
                if (callOn != null) sendPi(callOn.content, null);
                return;
            case "c_timer":
                if (timer != null) {
                    timerExpanded = true;
                    timerUntil = SystemClock.uptimeMillis() + 8000;
                    render();
                    tick();
                }
                return;
            case "c_alarmring":
                alarmMin = false;
                render();
                return;
            case "c_alarm":
                showPanelNow();
                return;
            case "c_preview":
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

    /** Нічого розгортати (немає сповіщень і плеєра) — показати всі значки. */
    private boolean nothingToExpand() {
        return !mediaVisible() && (pending.isEmpty() || locked);
    }

    private void showPanelNow() {
        if (locked) return;
        panelUntil = SystemClock.uptimeMillis() + PANEL_MS;
        win.forceRebuild();
        render();
        tick();
    }

    /** Таблетка з музикою: палець веде вбік — гучність (вправо гучніше, вліво тихіше). */
    @Override public void onDrag(int phase, float dx) {
        if (!"c_media".equals(compactKind) && !"c_vol".equals(compactKind)) return;
        try {
            AudioManager am = getSystemService(AudioManager.class);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (phase == IslandWindow.DRAG_START) {
                dragStartVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                dragLastVol = dragStartVol;
                vibrate();
            }
            int v = Math.max(0, Math.min(max, dragStartVol + Math.round(dx / Ui.dp(this, 200) * max)));
            if (v != dragLastVol) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
                dragLastVol = v;
                tickVibrate();
            }
            volPct = max > 0 ? Math.round(v * 100f / max) : 0;
            volUntil = SystemClock.uptimeMillis() + (phase == IslandWindow.DRAG_END ? 1200 : 6000);
            if (phase == IslandWindow.DRAG_END) Log.i(TAG, "drag volume " + volPct + "%");
            render();
            tick();
        } catch (Throwable t) {
            Log.w(TAG, "drag volume", t);
        }
    }

    @Override public void onDoubleTap() {
        vibrate();
        doAction(Prefs.s(this, Prefs.TAP2));
    }

    @Override public void onLongPress() {
        vibrate();
        if ("c_media".equals(compactKind)) {          // довге натискання на музику — повний плеєр
            mediaExpanded = true;
            lockMediaCollapsed = false;
            render();
            return;
        }
        doAction(Prefs.s(this, Prefs.TAPL));
    }

    @Override public void onOutside() {
        if (callIn != null && !locked) return;           // вхідний дзвінок не ховаємо випадково
        if ("shot".equals(compactKind)) { shotUri = null; render(); return; }
        if ("nav".equals(compactKind)) { navExpanded = false; render(); return; }
        if ("panel".equals(compactKind)) { panelUntil = 0; render(); return; }
        if ("timer".equals(compactKind)) { timerExpanded = false; render(); return; }
        if ("alarm".equals(compactKind)) { alarmMin = true; render(); return; }
        if ("update".equals(compactKind)) { if (updStep == null) laterUpdate(); return; }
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
        else if ("panel".equals(compactKind)) panelUntil = SystemClock.uptimeMillis() + PANEL_MS;
        else if ("timer".equals(compactKind)) timerUntil = SystemClock.uptimeMillis() + 10000;
        else if ("update".equals(compactKind)) updUntil = SystemClock.uptimeMillis() + 30000;
        else if (expanded != null) hold = true;
        tick();
    }

    /** Свайпи: вліво — очистити, вправо — наступне повідомлення, вниз — відкрити острів, вгору — згорнути. */
    @Override public void onSwipe(int dir) {
        Log.i(TAG, "swipe " + dir + " on " + compactKind);
        if ("c_alert".equals(compactKind) && (dir == IslandWindow.SW_LEFT || dir == IslandWindow.SW_UP)) {
            // тривога не «висить»: вліво — прибрати (і зі шторки), вгору — просто сховати таблетку
            alertOn = false;
            if (dir == IslandWindow.SW_LEFT && alertItem != null) {
                pending.remove(alertItem.key);
                NotifListener.cancel(alertItem.key);
            }
            alertItem = null;
            render();
            return;
        }
        if ("c_alert".equals(compactKind) && dir == IslandWindow.SW_DOWN) { onTap(); return; }
        if (("panel".equals(compactKind) || "timer".equals(compactKind) || "update".equals(compactKind)) && dir == IslandWindow.SW_UP) { onOutside(); return; }
        if ("alarm".equals(compactKind) && dir == IslandWindow.SW_UP) { alarmMin = true; render(); return; }
        if ("c_alarmring".equals(compactKind) && dir == IslandWindow.SW_DOWN) { alarmMin = false; render(); return; }
        if ("c_timer".equals(compactKind) && dir == IslandWindow.SW_DOWN) { onTap(); return; }
        if ("c_alarm".equals(compactKind) && dir == IslandWindow.SW_DOWN) { showPanelNow(); return; }
        if ("c_media".equals(compactKind) && dir == IslandWindow.SW_UP) {
            // сховати музику до наступної пісні
            MediaController mc = media;
            if (mc != null) mediaHidden = mc.getPackageName() + ":" + mediaTitle(mc.getMetadata());
            render();
            return;
        }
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
        // таблетка без «розгортання» («Світло», короткі покази, будильник ⏰) — шторку не чіпаємо, хай відкривається як завжди
        String k = compactKind == null ? "" : compactKind;
        boolean opens = k.equals("c_notif") || k.equals("c_alert") || k.equals("c_media") || k.equals("c_nav")
                || k.equals("c_timer") || k.equals("c_alarmring") || k.equals("c_call");
        Log.i(TAG, "pulled down on " + k + (opens ? " → island" : " → shade"));
        if (!opens) {
            // жест почався на вікні острова — система може «відпустити» шторку назад; відкриваємо її до кінця самі
            if (shadeBlocked()) return;
            for (long d : new long[]{450, 1300}) h.postDelayed(openShadeR, d);
            return;
        }
        h.postDelayed(new Runnable() {
            @Override public void run() { performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE); }
        }, 120);
        onSwipe(IslandWindow.SW_DOWN);
    }

    private final Runnable openShadeR = new Runnable() {
        @Override public void run() {
            checkFullscreen();
            if (!shadeOpen && !shadeBlocked()) {
                Log.i(TAG, "open shade");
                performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            }
        }
    };

    /** Шторку заборонено зараз (налаштування «Заборона шторки»: завжди або на заблокованому екрані). */
    private boolean shadeBlocked() {
        if (!Prefs.b(this, Prefs.ENABLED)) return false;
        String shade = Prefs.s(this, Prefs.SHADE_BLOCK);
        return "always".equals(shade) || ("lock".equals(shade) && locked);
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
        expandedUntil = SystemClock.uptimeMillis() + expandMs() + 3000;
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
                    if (nothingToExpand() && Prefs.b(this, Prefs.PANEL)) { showPanelNow(); break; }
                    if (mediaVisible()) { mediaExpanded = true; lockMediaCollapsed = false; }
                    else if (!pending.isEmpty() && !locked) {
                        Item last = null;
                        for (Item i : pending.values()) last = i;
                        expanded = last;
                        hold = false;
                        expandedUntil = SystemClock.uptimeMillis() + expandMs();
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

    private void tickVibrate() {
        if (!Prefs.b(this, Prefs.TAP_VIBRATE)) return;
        try {
            VibratorManager vm = getSystemService(VibratorManager.class);
            Vibrator v = vm == null ? null : vm.getDefaultVibrator();
            if (v != null) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK));
        } catch (Throwable ignored) {}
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

    // ---- «Світло»: стан своєї черги з бота (на випадок, якщо пуш не прийшов або острів щойно встановили) ----

    private static final String SVITLO_URL = "https://svitlo-public.desperadoav.workers.dev/status.json";
    private static final String SVITLO_URL2 = "https://svitlo51.a-m-vasylets.workers.dev/api/status";
    private static final long SVITLO_EVERY = 3 * 60000L;
    private long svitloFetchedAt;
    private boolean svitloBusy;

    private final Runnable svitloR = new Runnable() { @Override public void run() { svitloFetch(false); } };

    /** На емуляторі (перевірки) справжнього бота не чіпаємо. */
    private static boolean emulator() {
        String f = Build.FINGERPRINT == null ? "" : Build.FINGERPRINT, hw = Build.HARDWARE == null ? "" : Build.HARDWARE;
        return f.contains("generic") || f.contains("emulator") || hw.contains("ranchu") || hw.contains("goldfish");
    }

    /** Узяти стан своєї черги з бота (не частіше, ніж раз на 3 хвилини, і лише коли екран увімкнений). */
    private void svitloFetch(boolean force) {
        h.removeCallbacks(svitloR);
        if (!started || !Prefs.b(this, Prefs.SVITLO)) return;
        final String q = Prefs.s(this, Prefs.SVITLO_QUEUE);
        if (q.isEmpty()) return;
        if (screenOn) h.postDelayed(svitloR, SVITLO_EVERY);
        if (!screenOn || svitloBusy) return;
        if (!force && SystemClock.elapsedRealtime() - svitloFetchedAt < SVITLO_EVERY - 5000) return;
        if (emulator()) { Log.i(TAG, "svitlo fetch skipped (emulator)"); return; }
        svitloBusy = true;
        svitloFetchedAt = SystemClock.elapsedRealtime();
        new Thread(new Runnable() {
            @Override public void run() {
                String st = null;
                for (String u : new String[]{SVITLO_URL, SVITLO_URL2}) {
                    try {
                        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(u).openConnection();
                        c.setConnectTimeout(10000);
                        c.setReadTimeout(15000);
                        c.setRequestProperty("User-Agent", "Ostriv/" + Updater.current(IslandService.this));
                        if (c.getResponseCode() != 200) continue;
                        java.io.InputStream in = c.getInputStream();
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        byte[] b = new byte[8192];
                        int n;
                        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                        in.close();
                        org.json.JSONArray a = new org.json.JSONObject(bo.toString("UTF-8")).getJSONArray("queues");
                        for (int i = 0; i < a.length(); i++) {
                            org.json.JSONObject x = a.getJSONObject(i);
                            if (q.equals(x.optString("name"))) { st = x.optString("state", "unknown"); break; }
                        }
                        break;
                    } catch (Throwable t) {
                        Log.w(TAG, "svitlo fetch " + u + ": " + t);
                    }
                }
                final String fs = st;
                h.post(new Runnable() {
                    @Override public void run() {
                        svitloBusy = false;
                        Log.i(TAG, "svitlo fetched " + q + " = " + fs);
                        if (!"on".equals(fs) && !"off".equals(fs)) return;
                        if (fs.equals(Prefs.s(IslandService.this, Prefs.SVITLO_STATE))) return;
                        // тихо (без підсвічування): пуш міг не прийти, або це перший запуск
                        Prefs.put(IslandService.this, Prefs.SVITLO_STATE, fs);
                        Prefs.put(IslandService.this, Prefs.SVITLO_SINCE, System.currentTimeMillis());
                        render();
                    }
                });
            }
        }).start();
    }

    /** Новий стан «Світла» з пушу: запам'ятати (острів показує його постійно) і коротко підсвітити. */
    private void svitloState(String s) {
        if (!s.equals(Prefs.s(this, Prefs.SVITLO_STATE))) {
            Prefs.put(this, Prefs.SVITLO_STATE, s);
            Prefs.put(this, Prefs.SVITLO_SINCE, System.currentTimeMillis());
        }
        Log.i(TAG, "svitlo " + s);
        // коротке підсвічування після пушу — та сама таблетка (лампочка + ✓ / ✗)
        flash("svitlo", 0, 0, s, 0, 30000);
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
            boolean clear = low.contains("відбій") || low.contains("отбой") || low.contains("all clear")
                    || (alertOn && title.contains("тривог") && (low.contains("заверш") || low.contains("скасов") || low.contains("кінець")));
            if (clear) {
                it.alert = 2;
                alertOn = false;
                flash("allclear", R.drawable.ic_alert, Ui.GREEN, "Відбій", Ui.GREEN, 10000);
            } else if (emergency(it.pkg) || title.contains("тривог") || low.contains("повітряна тривога") || low.contains("air raid")
                    || (low.contains("рівень") && (low.contains("жовт") || low.contains("червон")))) {
                it.alert = 1;
                it.yellow = yellowLevel(low);
                alertYellow = it.yellow;
                alertOn = true;
                alertItem = it;
                alertUntil = SystemClock.uptimeMillis() + 3600000L;   // година, якщо «відбій» не прийде
            }
        }
        if (Prefs.b(this, Prefs.SVITLO)) {
            String s = null;
            if (low.contains("світло зникло") || low.contains("немає світла") || low.contains("світла немає")) s = "off";
            else if (low.contains("світло з'явил") || low.contains("світло є")) s = "on";
            if (s != null) {
                // «Черга 3.2: …» — якщо своя черга ще не вибрана, беремо цю; пуші інших черг стан не змінюють
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("черга\\s*(\\d+\\.\\d+)").matcher(low);
                String q = m.find() ? m.group(1) : null;
                String mine = Prefs.s(this, Prefs.SVITLO_QUEUE);
                if (mine.isEmpty() && q != null) {
                    Prefs.put(this, Prefs.SVITLO_QUEUE, q);
                    mine = q;
                    Log.i(TAG, "svitlo queue " + q);
                }
                if (q == null || mine.isEmpty() || q.equals(mine)) svitloState(s);
            }
        }
    }

    /** Сповіщення про надзвичайні ситуації (ті, що Android показує на весь екран зі звуком). */
    /** Рівень тривоги: жовтий — дрони (БПЛА); червоний — ракети, комбінований чи масований удар. Невідомо — червоний. */
    static boolean yellowLevel(String low) {
        if (low.contains("червон") || low.contains("ракет") || low.contains("балістик") || low.contains("комбінов")
                || low.contains("масован") || low.contains("red level")) return false;
        return low.contains("жовт") || low.contains("дрон") || low.contains("бпла") || low.contains("шахед")
                || low.contains("безпілот") || low.contains("yellow level");
    }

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
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) Log.i(TAG, "key " + k);
        if (!started || !screenOn || callIn != null || !Prefs.b(this, Prefs.ENABLED) || !Prefs.b(this, Prefs.VOLUME)) {
            stopVolRepeat();
            return false;
        }
        try {
            AudioManager am = getSystemService(AudioManager.class);
            if (am.getMode() != AudioManager.MODE_NORMAL) { stopVolRepeat(); return false; }
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (e.getRepeatCount() > 0) return true;     // повтори рахує сам острів (нижче), щоб не було подвійних кроків
                stopVolRepeat();
                volKey = k;
                volStep(k);
                // тримаєш кнопку — гучність сама змінюється далі, поки не відпустиш
                volHeldSince = SystemClock.uptimeMillis();
                h.postDelayed(volRepeatR, 380);
            } else if (e.getAction() == KeyEvent.ACTION_UP) {
                stopVolRepeat();
            }
            return true;
        } catch (Throwable t) {
            stopVolRepeat();
            return false;
        }
    }

    private int volKey;
    private long volHeldSince;

    private final Runnable volRepeatR = new Runnable() {
        @Override public void run() {
            // запобіжник: якщо система не передала «відпустив» — зупинитися за 15 секунд
            if (volKey == 0 || SystemClock.uptimeMillis() - volHeldSince > 15000) { volKey = 0; return; }
            if (volStep(volKey)) h.postDelayed(this, 90);
            else volKey = 0;                            // уже 0% або 100%
        }
    };

    private void stopVolRepeat() {
        volKey = 0;
        h.removeCallbacks(volRepeatR);
    }

    /** Один крок гучності; false — далі нікуди (мінімум або максимум). */
    private boolean volStep(int k) {
        AudioManager am = getSystemService(AudioManager.class);
        int before = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        // FLAG_SHOW_UI — разом із островом показується й стандартне меню гучності (з перемикачем режиму звуку)
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                k == KeyEvent.KEYCODE_VOLUME_UP ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                Prefs.b(this, Prefs.VOL_SYS_UI) ? AudioManager.FLAG_SHOW_UI : 0);
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int v = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        volPct = max > 0 ? Math.round(v * 100f / max) : 0;
        volUntil = SystemClock.uptimeMillis() + 1800;
        render();
        tick();
        return v != before;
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

    static final int ALERT_BG_RED = 0xFF3B0D0C, ALERT_BG_YELLOW = 0xFF3A2F00, ALERT_TEXT_RED = 0xFFFF6961;

    /** Тривога: червоний рівень — червона таблетка, жовтий (дрони) — жовта. */
    private void compactAlert(IslandWindow.Geo g) {
        compactKind = "c_alert";
        String id = alertYellow ? "c_alert:y" : "c_alert:r";
        if (win.current(id, g)) return;
        int c = alertYellow ? Ui.YELLOW : Ui.RED;
        win.nextBg = alertYellow ? ALERT_BG_YELLOW : ALERT_BG_RED;
        win.nextStroke = c;
        View icon = Ui.image(this, Ui.icon(this, R.drawable.ic_alert, c), Ui.dp(this, 20));
        icon.setContentDescription(alertYellow ? "Тривога, жовтий рівень" : "Тривога, червоний рівень");
        win.compact(id, g, icon, Ui.oneLine(this, "Тривога", 14, alertYellow ? Ui.YELLOW : ALERT_TEXT_RED, true));
    }

    private void compactSvitlo(IslandWindow.Geo g) {
        boolean on = "on".equals(Prefs.s(this, Prefs.SVITLO_STATE));
        compactKind = "c_svitlo";
        svitloPill(g, on, "c_svitlo:" + on);
    }

    /** «Світло»: лампочка і зелена галочка (є світло) або червоний хрестик (немає) — вузька таблетка. */
    private void svitloPill(IslandWindow.Geo g, boolean on, String id) {
        if (win.current(id, g)) return;
        View bulb = Ui.image(this, Ui.icon(this, on ? R.drawable.ic_bulb : R.drawable.ic_bulb_off, on ? Ui.YELLOW : 0xFF8E8E93), Ui.dp(this, 19));
        View mark = Ui.image(this, Ui.icon(this, on ? R.drawable.ic_check : R.drawable.ic_cross, on ? Ui.GREEN : Ui.RED), Ui.dp(this, 18));
        bulb.setContentDescription(on ? "Світло є" : "Немає світла");
        win.nextSize = IslandWindow.NARROW;
        win.compact(id, g, bulb, mark);
    }

    private void compactFlash(IslandWindow.Geo g) {
        String id = "c_flash:" + tKind + ":" + tText;
        compactKind = "c_flash";
        if ("svitlo".equals(tKind)) { svitloPill(g, "on".equals(tText), id); return; }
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
        col.addView(btns, topGap(10));
        // другий дотик по картці (по знімку) — відкрити
        col.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { openShot(); } });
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
