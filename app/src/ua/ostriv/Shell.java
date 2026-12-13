package ua.ostriv;

import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/** Команди з правами «оболонки» через Shizuku (як в aShell You). */
final class Shell {
    private static final ExecutorService EX = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Callback { void done(String out); }

    private Shell() {}

    /** Shizuku запущений. */
    static boolean running() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    /** Shizuku запущений і дав нам дозвіл. */
    static boolean granted() {
        try {
            return running() && !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Виконати команду (НЕ на головному потоці). Повертає вивід або «ERR: …». */
    static String exec(String cmd) {
        if (!granted()) return "ERR: Shizuku недоступний";
        try {
            Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            Process p = (Process) m.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
            String out = read(p.getInputStream());
            String err = read(p.getErrorStream());
            p.waitFor();
            String r = (out + (err.isEmpty() ? "" : "\n" + err)).trim();
            Log.i(IslandService.TAG, "shell: " + cmd + " -> " + r);
            return r;
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "shell failed: " + cmd, t);
            return "ERR: " + t;
        }
    }

    /** Довгоживучий процес «оболонки» (НЕ на головному потоці): з ним говорять через стандартний вхід/вихід. null — недоступно. */
    static Process spawn(String cmd) {
        if (!granted()) return null;
        try {
            Method m = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            Process p = (Process) m.invoke(null, new String[]{"sh", "-c", cmd}, null, null);
            Log.i(IslandService.TAG, "shell spawn: " + cmd);
            return p;
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "shell spawn failed: " + cmd, t);
            return null;
        }
    }

    /** Виконати щось у фоні по черзі з командами. */
    static void bg(Runnable r) { EX.execute(r); }

    static void async(final String cmd, final Callback cb) {
        EX.execute(new Runnable() {
            @Override public void run() {
                final String r = exec(cmd);
                if (cb != null) MAIN.post(new Runnable() { @Override public void run() { cb.done(r); } });
            }
        });
    }

    private static String read(InputStream in) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }
}
