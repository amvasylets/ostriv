package ua.ostriv;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/** Двічі на добу прибирає старі скриншоти. */
public class CleanupReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context c, Intent i) {
        final PendingResult r = goAsync();
        new Thread(new Runnable() {
            @Override public void run() {
                try { ScreenshotCleaner.run(c.getApplicationContext()); } finally { r.finish(); }
            }
        }).start();
    }

    static void schedule(Context c) {
        try {
            AlarmManager am = c.getSystemService(AlarmManager.class);
            PendingIntent pi = PendingIntent.getBroadcast(c, 1, new Intent(c, CleanupReceiver.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 30 * 60000L,
                    AlarmManager.INTERVAL_HALF_DAY, pi);
        } catch (Throwable ignored) {}
    }

    static void runAsync(final Context c) {
        final Context app = c.getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try { ScreenshotCleaner.run(app); } catch (Throwable ignored) {}
            }
        }).start();
    }
}
