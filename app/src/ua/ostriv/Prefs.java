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
    static final String VOL_SYS_UI = "x_vol_sys_ui";   // разом зі смужкою показувати й стандартне меню гучності
    static final String HEADPHONES = "x_headphones";
    static final String RINGER = "x_ringer";
    static final String SHOT_PREVIEW = "x_shot";
    static final String VPN = "x_vpn";
    static final String ALARM = "x_alarm";
    /** Останній стан «Світла» з пушів: «on» / «off» (порожньо — ще не було) і коли змінився. */
    static final String SVITLO_STATE = "svitlo_state";
    static final String SVITLO_SINCE = "svitlo_since";
    /** Своя черга «Світла» (1.1, 3.2…): її стан острів сам бере з бота кожні кілька хвилин. */
    static final String SVITLO_QUEUE = "svitlo_queue";
    static final String LOW_BATT = "x_lowbatt";
    // свій рядок стану
    static final String SB_CUSTOM = "sb_custom";
    static final String SB_ICONS = "sb_icons";
    /** Значки сповіщень в острові: «a» — значки ліворуч, число праворуч; «b» — значки обабіч камери. */
    static final String NOTIF_STYLE = "notif_style";
    /** Як увімкнути Wi-Fi з рядка стану: «long» — довге натискання на «4G»; «icon» — тьмяний закреслений значок Wi-Fi. */
    static final String WIFI_ON = "wifi_on";
    /** Вхідний дзвінок: «two» — ім'я у два рядки, круглі кнопки; «below» — ім'я в один рядок, прямокутні кнопки нижче. */
    static final String CALL_STYLE = "call_style";
    /** Музика + синя цятка з числом сповіщень на обкладинці. */
    static final String MEDIA_BADGE = "media_badge";
    // свій рядок стану: розмір (dp) і місце годинника, мережі, батареї
    static final String SB_CLOCK_SIZE = "sb_clock_size";
    static final String SB_CLOCK_X = "sb_clock_x";
    static final String SB_CLOCK_Y = "sb_clock_y";
    static final String SB_NET_SIZE = "sb_net_size";
    static final String SB_NET_GAP = "sb_net_gap";
    static final String SB_BAT_SIZE = "sb_bat_size";
    static final String SB_BAT_X = "sb_bat_x";
    static final String SB_BAT_Y = "sb_bat_y";
    // розмір і положення таблетки (dp)
    static final String SIZE_W = "size_w";
    static final String SIZE_TOP = "size_top";
    static final String SIZE_BOTTOM = "size_bottom";
    static final String SIZE_X = "size_x";
    // поведінка
    static final String PANEL = "tap_panel";
    static final String POPUP = "popup_sec";
    static final String DND_QUIET = "dnd_quiet";
    static final String FS_HIDE = "fs_hide";
    static final String HIDDEN_IN = "hidden_in_apps";
    // оновлення
    static final String UPD_AUTO = "upd_auto";
    static final String UPD_VER = "upd_ver";
    static final String UPD_URL = "upd_url";
    static final String UPD_NOTES = "upd_notes";
    static final String UPD_CHECKED = "upd_checked";
    static final String UPD_LATER = "upd_later";

    static final int DEF_W = 150;

    static final String[][] TEXT_LINES_OPT = {{"3", "3 рядки"}, {"6", "6 рядків"}, {"all", "Весь текст"}};
    static final String[][] SHADE_OPT = {{"never", "Ніколи"}, {"lock", "На заблокованому екрані"}, {"always", "Завжди"}};
    static final String[][] ACTIONS = {
            {"expand", "Розгорнути острів"}, {"torch", "Ліхтарик"}, {"screenshot", "Знімок екрана"},
            {"lock", "Заблокувати екран"}, {"notifications", "Відкрити сповіщення"},
            {"quick_settings", "Швидкі налаштування"}, {"play_pause", "Пауза / відтворення"},
            {"camera", "Відкрити камеру"}, {"none", "Нічого"}};
    static final String[][] DAYS_OPT = {{"1", "1 день"}, {"3", "3 дні"}, {"7", "7 днів"}, {"14", "14 днів"}, {"30", "30 днів"}};
    static final String[][] NOTIF_STYLE_OPT = {{"a", "Ліворуч значки, праворуч число"}, {"b", "Значки обабіч камери"}};
    static final String[][] WIFI_ON_OPT = {{"long", "Довге натискання на «4G»"}, {"icon", "Тьмяний закреслений значок Wi-Fi"}};
    static final String[][] CALL_STYLE_OPT = {{"below", "Ім'я в один рядок, кнопки нижче"}, {"two", "Ім'я у два рядки, кнопки праворуч"}};
    static final String[][] QUEUE_OPT = {{"", "Не вибрано"}, {"1.1", "Черга 1.1"}, {"2.1", "Черга 2.1"}, {"3.1", "Черга 3.1"},
            {"3.2", "Черга 3.2"}, {"4.1", "Черга 4.1"}, {"6.1", "Черга 6.1"}};
    static final String[][] POPUP_OPT = {{"4", "4 секунди"}, {"7", "7 секунд"}, {"12", "12 секунд"}, {"20", "20 секунд"}};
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
            case POPUP: return "7";
            case NOTIF_STYLE: return "a";
            case WIFI_ON: return "long";
            case CALL_STYLE: return "below";
            case ANIM: return "iphone";
            default: return "";
        }
    }

    static int i(Context c, String k) {
        return get(c).getInt(k, defInt(k));
    }

    static int defInt(String k) {
        switch (k) {
            case SIZE_W: return DEF_W;
            case SB_CLOCK_SIZE: case SB_NET_SIZE: case SB_BAT_SIZE: return 20;
            case SB_CLOCK_X: return 22;
            case SB_BAT_X: return 20;
            case SB_NET_GAP: return 9;
            default: return 0;
        }
    }

    static void put(Context c, String k, int v) {
        get(c).edit().putInt(k, v).apply();
    }

    static long l(Context c, String k) {
        return get(c).getLong(k, 0);
    }

    static void put(Context c, String k, long v) {
        get(c).edit().putLong(k, v).apply();
    }

    static Set<String> excluded(Context c) {
        return set(c, EXCLUDED);
    }

    static void setExcluded(Context c, Set<String> s) {
        setSet(c, EXCLUDED, s);
    }

    static Set<String> set(Context c, String k) {
        return new HashSet<>(get(c).getStringSet(k, new HashSet<String>()));
    }

    static void setSet(Context c, String k, Set<String> s) {
        get(c).edit().putStringSet(k, new HashSet<>(s)).apply();
    }

    static String label(String[][] opts, String v) {
        for (String[] o : opts) if (o[0].equals(v)) return o[1];
        return opts.length > 0 ? opts[0][1] : "";
    }
}
