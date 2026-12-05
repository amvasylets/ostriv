package ua.ostriv;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashSet;
import java.util.Set;

/** Налаштування острова (усе, що видно на екрані налаштувань). */
final class Prefs {
    static final String FILE = "ostriv";

    static final String ENABLED = "enabled";
    // сповіщення
    static final String NOTIF_SHOW = "notif_show";
    static final String HIDE_HEADS_UP = "hide_heads_up";
    static final String CALLS = "calls_in_island";
    static final String TEXT_LINES = "text_lines";
    static final String SHOW_IMAGES = "show_images";
    static final String QUICK_REPLY = "quick_reply";
    static final String EXCLUDED = "excluded_apps";
    // мультимедіа
    static final String MEDIA = "media_island";
    static final String MEDIA_LOCK = "media_lock";
    static final String MEDIA_SEEK = "media_seek";
    // рядок стану
    static final String SHADE_BLOCK = "shade_block";
    static final String HIDE_NOTIF_ICONS = "hide_notif_icons";
    static final String HIDE_CLOCK = "hide_clock";
    // натискання на камеру
    static final String TAP1 = "tap_single";
    static final String TAP2 = "tap_double";
    static final String TAPL = "tap_long";
    static final String TAP_VIBRATE = "tap_vibrate";
    // скриншоти
    static final String SHOTS_DELETE = "shots_delete";
    static final String SHOTS_DAYS = "shots_days";
    static final String SHOTS_STATUS = "shots_status";
    // поворот і вигляд
    static final String LANDSCAPE = "landscape";
    static final String SIZE = "size";
    static final String ANIM = "anim";
    // додаткові функції
    static final String NAV = "x_nav";
    static final String ALERTS = "x_alerts";
    static final String SVITLO = "x_svitlo";
    static final String VOLUME = "x_volume";
    static final String HEADPHONES = "x_headphones";
    static final String RINGER = "x_ringer";
    static final String SHOT_PREVIEW = "x_shot";
    static final String VPN = "x_vpn";

    static final String[][] TEXT_LINES_OPT = {{"3", "3 рядки"}, {"6", "6 рядків"}, {"all", "Весь текст"}};
    static final String[][] SHADE_OPT = {{"never", "Ніколи"}, {"lock", "На заблокованому екрані"}, {"always", "Завжди"}};
    static final String[][] ACTIONS = {
            {"expand", "Розгорнути острів"}, {"torch", "Ліхтарик"}, {"screenshot", "Знімок екрана"},
            {"lock", "Заблокувати екран"}, {"notifications", "Відкрити сповіщення"},
            {"quick_settings", "Швидкі налаштування"}, {"play_pause", "Пауза / відтворення"},
            {"camera", "Відкрити камеру"}, {"none", "Нічого"}};
    static final String[][] DAYS_OPT = {{"1", "1 день"}, {"3", "3 дні"}, {"7", "7 днів"}, {"14", "14 днів"}, {"30", "30 днів"}};
    static final String[][] SIZE_OPT = {{"tight", "Точно навколо камери"}, {"wide", "Ширший"}};
    static final String[][] ANIM_OPT = {{"iphone", "Як в iPhone"}, {"fast", "Швидка"}, {"none", "Без анімації"}};

    private Prefs() {}

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static boolean b(Context c, String k) {
        return get(c).getBoolean(k, defBool(k));
    }

    static String s(Context c, String k) {
        return get(c).getString(k, defStr(k));
    }

    static void put(Context c, String k, boolean v) {
        get(c).edit().putBoolean(k, v).apply();
    }

    static void put(Context c, String k, String v) {
        get(c).edit().putString(k, v).apply();
    }

    static boolean defBool(String k) {
        // значки сповіщень і годинник за замовчуванням НЕ ховаємо: інакше легко пропустити повідомлення
        if (HIDE_NOTIF_ICONS.equals(k) || HIDE_CLOCK.equals(k)) return false;
        return true;
    }

    static String defStr(String k) {
        switch (k) {
            case TEXT_LINES: return "all";
            case SHADE_BLOCK: return "lock";
            case TAP1: return "expand";
            case TAP2: return "torch";
            case TAPL: return "screenshot";
            case SHOTS_DAYS: return "7";
            case SIZE: return "tight";
            case ANIM: return "iphone";
            default: return "";
        }
    }

    static Set<String> excluded(Context c) {
        return new HashSet<>(get(c).getStringSet(EXCLUDED, new HashSet<String>()));
    }

    static void setExcluded(Context c, Set<String> s) {
        get(c).edit().putStringSet(EXCLUDED, new HashSet<>(s)).apply();
    }

    static String label(String[][] opts, String v) {
        for (String[] o : opts) if (o[0].equals(v)) return o[1];
        return opts.length > 0 ? opts[0][1] : "";
    }
}
