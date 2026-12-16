package ua.ostriv;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/** Отримує сповіщення (а з ними — дзвінки й доступ до плеєрів) і передає острову. */
public class NotifListener extends NotificationListenerService {
    static volatile NotifListener inst;

    @Override public void onListenerConnected() {
        inst = this;
        Log.i(IslandService.TAG, "listener connected");
        IslandService s = IslandService.inst;
        if (s != null) s.onListenerReady();
    }

    @Override public void onListenerDisconnected() {
        inst = null;
        try { requestRebind(new ComponentName(this, NotifListener.class)); } catch (Throwable ignored) {}
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn, RankingMap rm) {
        IslandService s = IslandService.inst;
        if (s == null || sbn == null) return;
        int imp = NotificationManager.IMPORTANCE_DEFAULT;
        try {
            Ranking r = new Ranking();
            if (rm != null && rm.getRanking(sbn.getKey(), r)) imp = r.getImportance();
        } catch (Throwable ignored) {}
        try {
            s.onPosted(sbn, imp);
        } catch (Throwable t) {
            Log.e(IslandService.TAG, "onPosted", t);
        }
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rm, int reason) {
        IslandService s = IslandService.inst;
        if (s == null || sbn == null) return;
        if (reason == REASON_SNOOZED && s.callHidden(sbn.getKey())) return;   // відклали самі — розмова триває
        try {
            s.onRemoved(sbn.getKey());
        } catch (Throwable t) {
            Log.e(IslandService.TAG, "onRemoved", t);
        }
    }

    /** Відкласти сповіщення на ms (воно зникає зі шторки й рядка стану, потім повертається саме). */
    static boolean snooze(String key, long ms) {
        NotifListener l = inst;
        if (l == null) return false;
        try { l.snoozeNotification(key, ms); return true; } catch (Throwable t) {
            Log.w(IslandService.TAG, "snooze failed", t);
            return false;
        }
    }

    /** Повернути відкладене сповіщення одразу; якщо дзвінок уже закінчився — система лише забуде про нього. */
    static void unsnooze(String key) {
        if (Shell.granted()) Shell.async("cmd notification unsnooze '" + key.replace("'", "'\\''") + "'", null);
        else snooze(key, 1);
    }

    static StatusBarNotification[] snoozed() {
        NotifListener l = inst;
        try {
            StatusBarNotification[] a = l == null ? null : l.getSnoozedNotifications();
            return a == null ? new StatusBarNotification[0] : a;
        } catch (Throwable t) {
            return new StatusBarNotification[0];
        }
    }

    static void cancel(String key) {
        NotifListener l = inst;
        if (l != null) try { l.cancelNotification(key); } catch (Throwable ignored) {}
    }

    /** Сповіщення, чиї значки система показала б у рядку стану (без тихих). */
    static java.util.List<StatusBarNotification> loud() {
        java.util.List<StatusBarNotification> out = new java.util.ArrayList<>();
        NotifListener l = inst;
        if (l == null) return out;
        try {
            RankingMap rm = l.getCurrentRanking();
            Ranking r = new Ranking();
            for (StatusBarNotification s : active()) {
                int imp = NotificationManager.IMPORTANCE_DEFAULT;
                if (rm != null && rm.getRanking(s.getKey(), r)) imp = r.getImportance();
                if (imp >= NotificationManager.IMPORTANCE_DEFAULT) out.add(s);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    static StatusBarNotification[] active() {
        NotifListener l = inst;
        if (l == null) return new StatusBarNotification[0];
        try {
            StatusBarNotification[] a = l.getActiveNotifications();
            return a == null ? new StatusBarNotification[0] : a;
        } catch (Throwable t) {
            return new StatusBarNotification[0];
        }
    }
}
