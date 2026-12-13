package ua.ostriv;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Одне сповіщення, розібране для острова: повідомлення, дзвінок або таймер. */
final class Item {
    static final int MESSAGE = 0, CALL_IN = 1, CALL_ON = 2, TIMER = 3, NAV = 4, ALARM = 5;
    /** Навігатори, чиї підказки показуємо в острові. */
    static final String[] NAV_PKGS = {"com.google.android.apps.maps", "app.organicmaps"};

    int type;
    int alert;            // 1 — тривога, 2 — відбій
    boolean yellow;       // тривога жовтого рівня (дрони); інакше — червоного
    String key, pkg;
    long postTime, when;
    CharSequence title, text, sub, app;
    Drawable avatar, appIcon, picture;
    Notification.Action reply;
    final List<Notification.Action> actions = new ArrayList<>();
    PendingIntent content;
    boolean autoCancel, countDown, onlyAlertOnce, chrono;
    PendingIntent answer, decline, hangUp;
    String phone;

    private static final Map<String, CharSequence> LABELS = new HashMap<>();

    static CharSequence appLabel(Context c, String pkg) {
        CharSequence l = LABELS.get(pkg);
        if (l != null) return l;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            l = pm.getApplicationLabel(ai);
        } catch (Throwable t) {
            l = pkg;
        }
        LABELS.put(pkg, l);
        return l;
    }

    static Drawable appIcon(Context c, String pkg) {
        try { return c.getPackageManager().getApplicationIcon(pkg); } catch (Throwable t) { return null; }
    }

    /** null — це сповіщення острову не цікаве (плеєр, службове постійне тощо). */
    static Item from(Context c, StatusBarNotification sbn, boolean wantImages) {
        try {
            return parse(c, sbn, wantImages);
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "parse failed " + sbn.getKey(), t);
            return null;
        }
    }

    private static Item parse(Context c, StatusBarNotification sbn, boolean wantImages) {
        Notification n = sbn.getNotification();
        if (n == null) return null;
        Bundle ex = n.extras != null ? n.extras : new Bundle();
        if (has(ex, Notification.EXTRA_MEDIA_SESSION)) return null;   // плеєр — через MediaSession
        if (phoneStatus(sbn)) return null;                            // «Дзвінок через Wi-Fi» тощо — не показувати

        Item it = new Item();
        it.key = sbn.getKey();
        it.pkg = sbn.getPackageName();
        it.postTime = sbn.getPostTime();
        it.when = n.when;
        it.chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false);   // для дзвінка: лічильник лише після відповіді
        it.app = appLabel(c, it.pkg);
        it.content = n.contentIntent;
        it.autoCancel = (n.flags & Notification.FLAG_AUTO_CANCEL) != 0;
        it.onlyAlertOnce = (n.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0;

        int callType = ex.getInt("android.callType", 0);
        boolean callCat = Notification.CATEGORY_CALL.equals(n.category);
        it.answer = pi(ex, "android.answerIntent");
        it.decline = pi(ex, "android.declineIntent");
        it.hangUp = pi(ex, "android.hangUpIntent");
        int nActions = n.actions == null ? 0 : n.actions.length;

        if (callType == 1 || (callCat && it.answer != null)
                || (callCat && n.fullScreenIntent != null && it.hangUp == null && nActions >= 2)) {
            it.type = CALL_IN;
            if (it.answer == null && nActions >= 2) it.answer = n.actions[nActions - 1].actionIntent;
            if (it.decline == null && nActions >= 1) it.decline = n.actions[0].actionIntent;
        } else if (callType == 2 || (callCat && sbn.isOngoing())) {
            it.type = CALL_ON;
            if (it.hangUp == null && nActions >= 1) it.hangUp = n.actions[nActions - 1].actionIntent;
        } else if (Notification.CATEGORY_ALARM.equals(n.category) && n.fullScreenIntent != null
                && !ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)) {
            it.type = ALARM;   // будильник або таймер дзвонить (стандартне спливаюче вікно сховане — показує острів)
            if (it.content == null) it.content = n.fullScreenIntent;
        } else if (sbn.isOngoing() && isNav(it.pkg)) {
            it.type = NAV;
        } else if (sbn.isOngoing()) {
            if (!ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)) return null;
            it.type = TIMER;
            it.countDown = ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false);
        } else {
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return null;
            it.type = MESSAGE;
        }

        // заголовок
        CharSequence title = cs(ex, Notification.EXTRA_CONVERSATION_TITLE);
        if (title == null) title = cs(ex, Notification.EXTRA_TITLE_BIG);
        if (title == null) title = cs(ex, Notification.EXTRA_TITLE);
        if (it.type == CALL_IN || it.type == CALL_ON) {
            Person caller = parcel(ex, "android.callPerson", Person.class);
            if (caller != null) {
                if (caller.getName() != null) title = caller.getName();
                if (caller.getIcon() != null) it.avatar = load(c, caller.getIcon());
                String uri = caller.getUri();
                if (uri != null && uri.startsWith("tel:")) it.phone = uri.substring(4);
            }
        }
        it.title = title;

        // текст: листування (останні повідомлення) або великий текст
        Parcelable[] msgs = null;
        try { msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES); } catch (Throwable ignored) {}
        if (msgs != null && msgs.length > 0) {
            boolean group = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false);
            StringBuilder sb = new StringBuilder();
            for (int i = Math.max(0, msgs.length - 6); i < msgs.length; i++) {
                if (!(msgs[i] instanceof Bundle)) continue;
                Bundle m = (Bundle) msgs[i];
                CharSequence t = m.getCharSequence("text");
                CharSequence sender = m.getCharSequence("sender");
                Person sp = parcel(m, "sender_person", Person.class);
                if (sender == null && sp != null) sender = sp.getName();
                Uri u = parcel(m, "uri", Uri.class);
                if (wantImages && u != null && i == msgs.length - 1) it.picture = decode(c, u);
                if (t == null) continue;
                if (sb.length() > 0) sb.append('\n');
                if (group && sender != null) sb.append(sender).append(": ");
                sb.append(t);
                if (i == msgs.length - 1 && it.avatar == null && sp != null && sp.getIcon() != null) it.avatar = load(c, sp.getIcon());
            }
            if (sb.length() > 0) it.text = sb;
        }
        it.sub = cs(ex, Notification.EXTRA_SUB_TEXT);
        if (it.text == null) it.text = cs(ex, Notification.EXTRA_BIG_TEXT);
        if (it.text == null) it.text = cs(ex, Notification.EXTRA_TEXT);
        if (it.text == null && it.type != NAV) it.text = it.sub;

        if (it.type == MESSAGE && empty(it.title) && empty(it.text)) return null;

        // картинка
        if (wantImages && it.picture == null) {
            Object pic = get(ex, Notification.EXTRA_PICTURE);
            if (pic instanceof Bitmap) it.picture = new BitmapDrawable(c.getResources(), (Bitmap) pic);
            else {
                Object pi = get(ex, "android.pictureIcon");
                if (pi instanceof Icon) it.picture = load(c, (Icon) pi);
            }
        }

        // аватар і значок застосунку
        if (it.avatar == null && n.getLargeIcon() != null) it.avatar = load(c, n.getLargeIcon());
        it.appIcon = appIcon(c, it.pkg);

        // дії: відповідь і до двох кнопок
        if (n.actions != null && (it.type == TIMER || it.type == ALARM)) {
            for (Notification.Action a : n.actions) {
                if (a != null && a.actionIntent != null && a.title != null && it.actions.size() < 3
                        && (a.getRemoteInputs() == null || a.getRemoteInputs().length == 0)) it.actions.add(a);
            }
        }
        if (n.actions != null && it.type == MESSAGE) {
            for (Notification.Action a : n.actions) {
                if (a == null || a.actionIntent == null) continue;
                if (it.reply == null && a.getRemoteInputs() != null && a.getRemoteInputs().length > 0
                        && a.getRemoteInputs()[0].getAllowFreeFormInput()) {
                    it.reply = a;
                } else if (it.actions.size() < 2 && a.title != null && a.getRemoteInputs() == null) {
                    it.actions.add(a);
                }
            }
        }
        return it;
    }

    /** Службові пакети телефона: дзвінки, Wi-Fi-дзвінки (IMS), Pixel IMS. */
    static final String[] PHONE_PKGS = {"com.android.phone", "com.android.server.telecom", "com.google.android.dialer",
            "com.android.dialer", "com.google.android.ims", "com.android.ims", "com.shannon.imsservice",
            "com.google.android.apps.carrier.carrierwifi", "dev.bluehouse.enablevolte"};

    static boolean phonePkg(String pkg) {
        if (pkg == null) return false;
        for (String p : PHONE_PKGS) if (p.equals(pkg)) return true;
        return pkg.contains("imsservice");
    }

    /** Службове сповіщення телефона (не сам дзвінок і не пропущений): «Дзвінок через Wi-Fi», «Wi-Fi Calling» тощо. */
    static boolean phoneStatus(StatusBarNotification sbn) {
        try {
            Notification n = sbn.getNotification();
            if (n == null || !phonePkg(sbn.getPackageName())) return false;
            if (Notification.CATEGORY_CALL.equals(n.category)) return false;   // сам дзвінок не чіпаємо
            if (sbn.isOngoing() && !Notification.CATEGORY_CALL.equals(n.category)) return true;
            Bundle e = n.extras;
            String t = ((e == null ? "" : String.valueOf(e.getCharSequence(Notification.EXTRA_TITLE))) + " "
                    + (e == null ? "" : String.valueOf(e.getCharSequence(Notification.EXTRA_TEXT))))
                    .toLowerCase(java.util.Locale.ROOT);
            return t.contains("wi-fi") || t.contains("wifi") || t.contains("wlan") || t.contains("vowifi")
                    || t.contains("через вайфай");
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isNav(String pkg) {
        for (String p : NAV_PKGS) if (p.equals(pkg)) return true;
        return false;
    }

    /** Увесь текст малими літерами — для пошуку слів «тривога», «світло з'явилось» тощо. */
    String lower() {
        String s = (title == null ? "" : title.toString()) + " " + (text == null ? "" : text.toString());
        return s.toLowerCase(java.util.Locale.ROOT).replace('’', '\'').replace('ʼ', '\'');
    }

    static boolean empty(CharSequence s) {
        return s == null || s.toString().trim().isEmpty();
    }

    private static boolean has(Bundle b, String k) {
        try { return b.containsKey(k) && b.get(k) != null; } catch (Throwable t) { return false; }
    }

    private static Object get(Bundle b, String k) {
        try { return b.get(k); } catch (Throwable t) { return null; }
    }

    private static CharSequence cs(Bundle b, String k) {
        try {
            CharSequence s = b.getCharSequence(k);
            return empty(s) ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static PendingIntent pi(Bundle b, String k) {
        Object o = get(b, k);
        return o instanceof PendingIntent ? (PendingIntent) o : null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T parcel(Bundle b, String k, Class<T> cls) {
        Object o = get(b, k);
        return cls.isInstance(o) ? (T) o : null;
    }

    static Drawable load(Context c, Icon ic) {
        try { return ic.loadDrawable(c); } catch (Throwable t) { return null; }
    }

    private static Drawable decode(Context c, Uri u) {
        try {
            ImageDecoder.Source src = ImageDecoder.createSource(c.getContentResolver(), u);
            Bitmap b = ImageDecoder.decodeBitmap(src, new ImageDecoder.OnHeaderDecodedListener() {
                @Override public void onHeaderDecoded(ImageDecoder d, ImageDecoder.ImageInfo info, ImageDecoder.Source s) {
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    int max = Math.max(w, h);
                    if (max > 900) d.setTargetSize(Math.max(1, w * 900 / max), Math.max(1, h * 900 / max));
                }
            });
            return new BitmapDrawable(c.getResources(), b);
        } catch (Throwable t) {
            return null;   // доступу до картинки немає — просто без неї
        }
    }
}
