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

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        IslandService s = IslandService.inst;
        if (s == null || sbn == null) return;
        try {
            s.onRemoved(sbn.getKey());
        } catch (Throwable t) {
            Log.e(IslandService.TAG, "onRemoved", t);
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
