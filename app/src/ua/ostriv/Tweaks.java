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
        if (!Shell.granted()) return;
        lastFlags = flags;
        Log.i(IslandService.TAG, "statusbar flags [" + flags + "]");
        Shell.async("cmd statusbar send-disable-flag " + flags, null);
    }

    /** Повернути рядок стану як було. */
    static void resetStatusBar() {
        lastFlags = null;
        statusBar(false, false, false, false);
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
                + "appops set " + p + " SYSTEM_ALERT_WINDOW allow; "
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
