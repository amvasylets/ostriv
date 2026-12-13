package ua.ostriv;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.util.Log;

/** Системні зміни: спливаючі сповіщення, шторка, значки рядка стану, автоналаштування. */
final class Tweaks {
    private static String lastFlags = null;

    private Tweaks() {}

    static boolean canWriteSecure(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    /** Стандартні спливаючі сповіщення: on=false — сховати (їх показує острів). */
    static void setHeadsUp(Context c, boolean on) {
        int v = on ? 1 : 0;
        try {
            if (Settings.Global.getInt(c.getContentResolver(), "heads_up_notifications_enabled", 1) == v) return;
        } catch (Throwable ignored) {}
        if (canWriteSecure(c)) {
            try {
                Settings.Global.putInt(c.getContentResolver(), "heads_up_notifications_enabled", v);
                Log.i(IslandService.TAG, "heads-up " + v);
                return;
            } catch (Throwable t) {
                Log.w(IslandService.TAG, "heads-up write failed", t);
            }
        }
        Shell.async("settings put global heads_up_notifications_enabled " + v, null);
    }

    /** Чи сховали ми стандартні годинник і значки (тоді свій рядок стану мусить їх показувати). */
    static boolean hidingSystem() {
        return lastFlags != null && lastFlags.contains("clock") && lastFlags.contains("system-icons");
    }

    /** Рядок стану (лише через Shizuku): заборона шторки, значки сповіщень, годинник, значки праворуч. */
    static void statusBar(boolean blockShade, boolean hideIcons, boolean hideClock, boolean hideSystem) {
        StringBuilder f = new StringBuilder();
        if (blockShade) f.append(" statusbar-expansion");
        if (hideIcons) f.append(" notification-icons");
        if (hideClock) f.append(" clock");
        if (hideSystem) f.append(" system-icons");
        String flags = f.toString().trim();
        if (flags.equals(lastFlags)) return;
        if (!Shell.granted()) return;   // lastFlags не змінюємо — наступний виклик спробує знову
        lastFlags = flags;
        Log.i(IslandService.TAG, "statusbar flags [" + flags + "]");
        Shell.async("cmd statusbar send-disable-flag " + flags, null);
    }

    /** Повернути рядок стану як було. */
    static void resetStatusBar() {
        lastFlags = null;
        statusBar(false, false, false, false);
        callChip(null, false);
        synchronized (CHIP) { chipFails = 0; }
    }

    // ── Системна позначка дзвінка («📞 01:24» біля годинника) — дзвінок і так показує острів ──
    private static final Object CHIP = new Object();
    private static Process chipProc;          // процес SbHelper (через Shizuku)
    private static java.io.OutputStream chipIn;
    private static boolean chipWant;
    private static int chipFails;             // після 3 невдач не пробуємо до перезапуску острова

    /** hide=true — сховати системну позначку дзвінка в рядку стану (лише через Shizuku); false — повернути. */
    static void callChip(Context c, final boolean hide) {
        synchronized (CHIP) {
            if (hide == chipWant && (!hide || chipProc != null)) return;
            if (hide && (chipFails >= 3 || c == null || !Shell.granted())) return;
            chipWant = hide;
        }
        final String apk = c != null ? c.getApplicationInfo().sourceDir : null;
        Shell.bg(new Runnable() {
            @Override public void run() {
                synchronized (CHIP) {
                    if (chipWant != hide) return;          // поки чекали в черзі, передумали
                    try {
                        if (hide) {
                            if (chipProc == null) startChip(apk);
                            if (chipProc == null) { chipWant = false; chipFails++; return; }
                            chipIn.write(("" + SbHelper.DISABLE_ONGOING_CALL_CHIP + "\n").getBytes());
                            chipIn.flush();
                        } else if (chipProc != null) {
                            // закритий вхід — процес сам знімає прапорець і завершується
                            try { chipIn.write("0\n".getBytes()); chipIn.flush(); } catch (Throwable ignored) {}
                            try { chipIn.close(); } catch (Throwable ignored) {}
                            chipProc = null;
                            chipIn = null;
                            Log.i(IslandService.TAG, "call chip: released");
                        }
                    } catch (Throwable t) {
                        Log.w(IslandService.TAG, "call chip failed", t);
                        try { if (chipProc != null) chipProc.destroy(); } catch (Throwable ignored) {}
                        chipProc = null;
                        chipIn = null;
                        chipWant = false;
                        chipFails++;
                    }
                }
            }
        });
    }

    /** Під замком CHIP. */
    private static void startChip(String apk) {
        if (apk == null) return;
        final Process p = Shell.spawn("CLASSPATH='" + apk + "' exec app_process /system/bin " + SbHelper.class.getName());
        if (p == null) return;
        chipProc = p;
        chipIn = p.getOutputStream();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                boolean failed = false, ok = false;
                try {
                    java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
                    String line;
                    while ((line = r.readLine()) != null) {
                        Log.i(IslandService.TAG, "call chip: " + line);
                        if (line.startsWith("ERR")) failed = true;
                        if (line.startsWith("ok ")) ok = true;
                    }
                } catch (Throwable ignored) {}
                synchronized (CHIP) {
                    if (chipProc == p) {                  // процес закрився сам — наступний виклик запустить знову
                        chipProc = null;
                        chipIn = null;
                        chipWant = false;
                        if (failed || !ok) chipFails++;
                        Log.i(IslandService.TAG, "call chip: process ended");
                    }
                }
            }
        }, "call-chip");
        t.setDaemon(true);
        t.start();
    }

    static String a11yComponent(Context c) {
        return new ComponentName(c, IslandService.class).flattenToString();
    }

    static boolean a11yEnabledInSettings(Context c) {
        try {
            String s = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s == null) return false;
            ComponentName me = new ComponentName(c, IslandService.class);
            for (String part : s.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(part);
                if (me.equals(cn)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Увімкнути наш сервіс спеціальних можливостей без походу в налаштування (якщо є дозвіл WRITE_SECURE_SETTINGS). */
    static boolean enableA11y(Context c) {
        if (!canWriteSecure(c)) return false;
        try {
            String me = a11yComponent(c);
            String cur = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (!a11yEnabledInSettings(c)) {
                String v = (cur == null || cur.isEmpty() || "null".equals(cur)) ? me : cur + ":" + me;
                Settings.Secure.putString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, v);
            }
            Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            return true;
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "enable a11y failed", t);
            return false;
        }
    }

    /** Усі дозволи одним натиском (через Shizuku). */
    static String setupCommands(Context c) {
        String p = c.getPackageName();
        String a11y = a11yComponent(c);
        return "pm grant " + p + " android.permission.WRITE_SECURE_SETTINGS; "
                + "pm grant " + p + " android.permission.ANSWER_PHONE_CALLS; "
                + "pm grant " + p + " android.permission.BLUETOOTH_CONNECT; "
                + "pm grant " + p + " android.permission.READ_PHONE_STATE; "
                + "appops set " + p + " REQUEST_INSTALL_PACKAGES allow; "
                + "appops set " + p + " ACCESS_RESTRICTED_SETTINGS allow; "
                + "appops set " + p + " MANAGE_EXTERNAL_STORAGE allow; "
                + "cmd notification allow_listener " + p + "/" + p + ".NotifListener; "
                + "cur=$(settings get secure enabled_accessibility_services); "
                + "case \"$cur\" in *" + a11y + "*) ;; null|'') settings put secure enabled_accessibility_services " + a11y + " ;; "
                + "*) settings put secure enabled_accessibility_services \"$cur:" + a11y + "\" ;; esac; "
                + "settings put secure accessibility_enabled 1; echo ГОТОВО";
    }
}
