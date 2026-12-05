package ua.ostriv;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Старі скриншоти — у кошик (звідти їх можна відновити 30 днів). */
final class ScreenshotCleaner {
    private ScreenshotCleaner() {}

    static synchronized String run(Context c) {
        if (!Prefs.b(c, Prefs.SHOTS_DELETE)) return "вимкнено";
        String when = new SimpleDateFormat("d.MM HH:mm", Locale.US).format(new Date());
        if (!Environment.isExternalStorageManager()) {
            return save(c, when + ": немає доступу до файлів — дай його в налаштуваннях острова");
        }
        int days = 7;
        try { days = Integer.parseInt(Prefs.s(c, Prefs.SHOTS_DAYS)); } catch (Throwable ignored) {}
        long cutoff = System.currentTimeMillis() / 1000 - days * 86400L;
        ContentResolver cr = c.getContentResolver();
        Uri coll = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
        List<Long> ids = new ArrayList<>();
        String sel = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ? AND " + MediaStore.MediaColumns.DATE_ADDED + " < ?";
        try (Cursor cur = cr.query(coll, new String[]{MediaStore.MediaColumns._ID}, sel,
                new String[]{"%Screenshots%", String.valueOf(cutoff)}, null)) {
            if (cur != null) while (cur.moveToNext()) ids.add(cur.getLong(0));
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "shots query", t);
            return save(c, when + ": не вдалося знайти скриншоти");
        }
        int moved = 0;
        String err = null;
        for (long id : ids) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.IS_TRASHED, 1);
                moved += cr.update(ContentUris.withAppendedId(coll, id), v, null, null);
            } catch (Throwable t) {
                err = t.getClass().getSimpleName();
                Log.w(IslandService.TAG, "trash " + id, t);
            }
        }
        Log.i(IslandService.TAG, "screenshots: found " + ids.size() + ", trashed " + moved);
        if (ids.isEmpty()) return save(c, when + ": старих скриншотів немає");
        if (moved == 0 && err != null) return save(c, when + ": не вдалося перемістити в кошик (" + err + ")");
        return save(c, when + ": у кошик перенесено " + moved);
    }

    private static String save(Context c, String s) {
        Prefs.put(c, Prefs.SHOTS_STATUS, s);
        return s;
    }
}
