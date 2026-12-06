package ua.ostriv;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;

import rikka.shizuku.Shizuku;

/** Оновлення прямо з застосунку: остання версія з GitHub Releases, встановлення через Shizuku (або системне вікно). */
final class Updater {
    /** Публічний репозиторій застосунку (там самі випуски — без жодних ключів). */
    static final String API = "https://api.github.com/repos/amvasylets/ostriv/releases/latest";

    interface Result { void done(boolean newer, String ver, String notes, String err); }
    interface Progress { void step(String text, boolean finished, boolean ok); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Updater() {}

    static String current(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Throwable t) { return "0"; }
    }

    /** 1.0.12 > 1.0.9 */
    static boolean newer(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\."), y = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    /** Перевірити (у фоні). Знайдене зберігається в налаштуваннях. */
    static void check(final Context c, final Result r) {
        new Thread(new Runnable() {
            @Override public void run() {
                String ver = null, notes = "", url = null, err = null;
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL(API).openConnection();
                    h.setConnectTimeout(15000);
                    h.setReadTimeout(20000);
                    h.setRequestProperty("Accept", "application/vnd.github+json");
                    h.setRequestProperty("User-Agent", "Ostriv");
                    int code = h.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    JSONObject j = new JSONObject(read(h.getInputStream()));
                    ver = j.optString("tag_name", "").replaceFirst("^v", "");
                    notes = j.optString("body", "").trim();
                    JSONArray as = j.optJSONArray("assets");
                    if (as != null) for (int i = 0; i < as.length(); i++) {
                        JSONObject a = as.getJSONObject(i);
                        if (a.optString("name", "").endsWith(".apk")) { url = a.optString("browser_download_url", null); break; }
                    }
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                    Log.w(IslandService.TAG, "update check: " + err);
                }
                Prefs.put(c, Prefs.UPD_CHECKED, System.currentTimeMillis());
                final boolean nw = ver != null && url != null && newer(ver, current(c));
                if (nw) {
                    Prefs.put(c, Prefs.UPD_VER, ver);
                    Prefs.put(c, Prefs.UPD_URL, url);
                    Prefs.put(c, Prefs.UPD_NOTES, notes.length() > 160 ? notes.substring(0, 160) + "…" : notes);
                } else if (ver != null) {
                    Prefs.put(c, Prefs.UPD_VER, "");
                }
                Log.i(IslandService.TAG, "update check: latest " + ver + ", installed " + current(c) + (nw ? " -> NEW" : ""));
                final String fv = ver, fn = notes, fe = err;
                if (r != null) MAIN.post(new Runnable() { @Override public void run() { r.done(nw, fv, fn, fe); } });
            }
        }).start();
    }

    /** Завантажити й встановити. */
    static void install(final Context c, final String url, final Progress p) {
        new Thread(new Runnable() {
            @Override public void run() {
                File f = new File(c.getCacheDir(), "update.apk");
                try {
                    post(p, "Завантажую…", false, false);
                    download(url, f);
                    if (Shell.granted()) {
                        post(p, "Встановлюю…", false, false);
                        String out = shizukuInstall(f);
                        Log.i(IslandService.TAG, "update install: " + out);
                        // якщо все добре, система зараз перезапустить острів уже новою версією
                        if (out.contains("Success")) { post(p, "Встановлено", true, true); return; }
                        Log.w(IslandService.TAG, "shizuku install failed, fallback: " + out);
                    }
                    post(p, "Підтвердь встановлення", false, false);
                    sessionInstall(c, f);
                    post(p, "", true, true);
                } catch (Throwable t) {
                    Log.w(IslandService.TAG, "update install", t);
                    post(p, "Не вдалося: " + (t.getMessage() == null ? t : t.getMessage()), true, false);
                }
            }
        }).start();
    }

    private static void post(final Progress p, final String s, final boolean fin, final boolean ok) {
        if (p != null) MAIN.post(new Runnable() { @Override public void run() { p.step(s, fin, ok); } });
    }

    private static void download(String url, File to) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(15000);
            h.setReadTimeout(60000);
            h.setRequestProperty("User-Agent", "Ostriv");
            int code = h.getResponseCode();
            if (code >= 300 && code < 400) { url = h.getHeaderField("Location"); continue; }
            if (code != 200) throw new Exception("HTTP " + code);
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(to)) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
            if (to.length() < 10000) throw new Exception("файл завеликий або порожній");
            return;
        }
        throw new Exception("забагато переадресацій");
    }

    /** pm install через Shizuku: файл передаємо через стандартний вхід (оболонці не треба доступу до наших файлів). */
    private static String shizukuInstall(File f) throws Exception {
        Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        Process pr = (Process) m.invoke(null, new String[]{"sh", "-c", "pm install -r -S " + f.length()}, null, null);
        try (InputStream in = new FileInputStream(f); OutputStream out = pr.getOutputStream()) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            out.flush();
        }
        String o = read(pr.getInputStream()) + read(pr.getErrorStream());
        pr.waitFor();
        return o.trim();
    }

    /** Звичайне встановлення: Android покаже вікно «Оновити застосунок?». */
    private static void sessionInstall(Context c, File f) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("base.apk", 0, f.length())) {
                byte[] b = new byte[65536];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                s.fsync(out);
            }
            Intent i = new Intent(c, InstallReceiver.class);
            PendingIntent pend = PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            s.commit(pend.getIntentSender());
        }
    }

    private static String read(InputStream in) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}
