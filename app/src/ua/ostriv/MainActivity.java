package ua.ostriv;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import rikka.shizuku.Shizuku;

/** Екран налаштувань острова (як у погодженому макеті). */
public class MainActivity extends Activity {
    private static final int BG = 0xFF111318, CARD = 0xFF1C1E24, DIV = 0xFF2A2D35, TXT = 0xFFF2F2F5,
            SUB = 0xFFA3A7B3, ACC = 0xFF8AB4F8, MAIN = 0xFF24324A, OKC = 0xFF30D158, BADC = 0xFFFF9F0A;

    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout list, setupBox, statusLine;
    private TextView shotsStatus;
    private boolean autoSetupDone;

    private final Shizuku.OnRequestPermissionResultListener permL = new Shizuku.OnRequestPermissionResultListener() {
        @Override public void onRequestPermissionResult(int code, int result) {
            h.post(new Runnable() {
                @Override public void run() {
                    refreshSetup();
                    if (Shell.granted() && !allReady()) runSetup();
                }
            });
        }
    };
    private final Shizuku.OnBinderReceivedListener binderL = new Shizuku.OnBinderReceivedListener() {
        @Override public void onBinderReceived() { h.post(new Runnable() { @Override public void run() { refreshSetup(); } }); }
    };
    private final Shizuku.OnBinderDeadListener deadL = new Shizuku.OnBinderDeadListener() {
        @Override public void onBinderDead() { h.post(new Runnable() { @Override public void run() { refreshSetup(); } }); }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final int pad = dp(16);
        list.setPadding(pad, pad, pad, pad);
        sv.addView(list);
        sv.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets ins) {
                Insets bars = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                list.setPadding(pad, bars.top + dp(12), pad, bars.bottom + pad);
                return ins;
            }
        });
        setContentView(sv);
        build();
        handleDemo(getIntent());
        try {
            Shizuku.addBinderReceivedListenerSticky(binderL);
            Shizuku.addBinderDeadListener(deadL);
            Shizuku.addRequestPermissionResultListener(permL);
        } catch (Throwable ignored) {}
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleDemo(i);
    }

    /** Пробний показ (для перевірки на емуляторі): am start … --es demo panel|update|notif */
    private void handleDemo(Intent i) {
        final String d = i == null ? null : i.getStringExtra("demo");
        if (d == null) return;
        i.removeExtra("demo");
        if ("fs".equals(d)) {                       // застосунок на весь екран — острів має сховатись
            getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
            return;
        }
        h.postDelayed(new Runnable() {
            @Override public void run() {
                IslandService s = IslandService.inst;
                if (s != null) { moveTaskToBack(true); s.demo(d); }
            }
        }, 600);
    }

    @Override protected void onResume() {
        super.onResume();
        if (Prefs.b(this, Prefs.ENABLED) && IslandService.inst == null && Tweaks.canWriteSecure(this)) Tweaks.enableA11y(this);
        refreshSetup();
        refreshShots();
    }

    @Override protected void onDestroy() {
        try {
            Shizuku.removeBinderReceivedListener(binderL);
            Shizuku.removeBinderDeadListener(deadL);
            Shizuku.removeRequestPermissionResultListener(permL);
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ---------------- побудова екрана ----------------

    private void build() {
        TextView title = text("Острів", 28, TXT, true);
        title.setPadding(dp(8), 0, dp(8), 0);
        list.addView(title);
        TextView sub = text("Налаштування острова біля камери", 14, SUB, false);
        sub.setPadding(dp(8), dp(4), dp(8), 0);
        list.addView(sub);

        setupBox = card();
        list.addView(setupBox, gap(20));

        LinearLayout mainCard = new LinearLayout(this);
        mainCard.setOrientation(LinearLayout.VERTICAL);
        mainCard.setBackground(Ui.round(MAIN, dp(24)));
        mainCard.addView(switchRow("Острів увімкнено", null, Prefs.ENABLED, 18));
        list.addView(mainCard, gap(20));

        statusLine = new LinearLayout(this);
        statusLine.setOrientation(LinearLayout.VERTICAL);
        statusLine.setPadding(dp(8), dp(8), dp(8), 0);
        list.addView(statusLine);

        Button test = new Button(this);
        test.setText("Перевірити острів");
        test.setAllCaps(false);
        test.setTextColor(0xFF0B1B33);
        test.setTextSize(15);
        test.setBackground(Ui.round(ACC, dp(24)));
        test.setStateListAnimator(null);
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                IslandService s = IslandService.inst;
                if (s == null) toast("Спершу дай дозвіл «Спеціальні можливості» (вгорі)");
                else { s.demo(); moveTaskToBack(true); }
            }
        });
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        tl.topMargin = dp(14);
        list.addView(test, tl);

        // Сповіщення
        section("Сповіщення");
        LinearLayout c = card();
        c.addView(switchRow("Показувати сповіщення в острові", null, Prefs.NOTIF_SHOW, 16));
        c.addView(switchRow("Ховати стандартні спливаючі", "Звичайні віконця згори не з'являються, поки острів працює", Prefs.HIDE_HEADS_UP, 16));
        c.addView(switchRow("Дзвінки в острові", "Коли телефон у руках. На заблокованому екрані дзвінок як завжди", Prefs.CALLS, 16));
        c.addView(choiceRow("Вигляд дзвінка", Prefs.CALL_STYLE, Prefs.CALL_STYLE_OPT));
        c.addView(choiceRow("Значки сповіщень в острові", Prefs.NOTIF_STYLE, Prefs.NOTIF_STYLE_OPT));
        c.addView(switchRow("Цятка з числом на музиці", "Поки грає музика — синя цятка з числом сповіщень на обкладинці", Prefs.MEDIA_BADGE, 16));
        c.addView(choiceRow("Скільки тримати розгорнутим", Prefs.POPUP, Prefs.POPUP_OPT));
        c.addView(choiceRow("Скільки тексту показувати", Prefs.TEXT_LINES, Prefs.TEXT_LINES_OPT));
        c.addView(switchRow("Показувати картинки", null, Prefs.SHOW_IMAGES, 16));
        c.addView(switchRow("Швидка відповідь", null, Prefs.QUICK_REPLY, 16));
        c.addView(switchRow("«Не турбувати» — не розгортати", "Лише таблетка з числом нових. Тривогу показує завжди", Prefs.DND_QUIET, 16));
        c.addView(appsRow());
        divide(c);
        list.addView(c, gap(8));

        // Мультимедіа
        section("Мультимедіа");
        c = card();
        c.addView(switchRow("Плеєр в острові", null, Prefs.MEDIA, 16));
        c.addView(switchRow("На заблокованому екрані", "Керувати музикою й відео, не розблоковуючи телефон", Prefs.MEDIA_LOCK, 16));
        c.addView(switchRow("Перемотування", "Повзунок у розгорнутому плеєрі", Prefs.MEDIA_SEEK, 16));
        divide(c);
        list.addView(c, gap(8));
        list.addView(note("Таблетка з музикою: ◀◀ і ▶▶ на краях — попередня й наступна пісня, дотик посередині — пауза, затисни й веди вправо або вліво — гучність, свайп униз або довге натискання — повний плеєр, свайп угору — сховати до наступної пісні."));

        // Рядок стану
        section("Рядок стану");
        c = card();
        c.addView(switchRow("Свій рядок стану", "Ліворуч більший годинник, праворуч Wi-Fi (без нього — 4G і сигнал) і батарея з відсотками всередині. Значки сповіщень — в острові", Prefs.SB_CUSTOM, 16));
        c.addView(actionRow("Розмір і положення", "Годинник, мережа й батарея", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, SizeActivity.class).putExtra("mode", "bar"));
            }
        }));
        c.addView(choiceRow("Як увімкнути Wi-Fi", Prefs.WIFI_ON, Prefs.WIFI_ON_OPT));
        c.addView(choiceRow("Заборона шторки", Prefs.SHADE_BLOCK, Prefs.SHADE_OPT));
        c.addView(switchRow("Ховати годинник", null, Prefs.HIDE_CLOCK, 16));
        divide(c);
        list.addView(c, gap(8));
        list.addView(note("Дотик до годинника — будильники, до Wi-Fi — вимкнути, до «4G» — мобільний інтернет, до батареї — економія заряду (жовта батарея). Свайп униз — шторка. Що закриває острів, те на цей час ховається — лише воно, решта лишається на місці. Рядок стану острів змінює через Shizuku. Після перезавантаження телефона запусти Shizuku знову."));

        // Натискання на камеру
        section("Натискання на камеру");
        c = card();
        c.addView(choiceRow("Один дотик", Prefs.TAP1, Prefs.ACTIONS));
        c.addView(choiceRow("Подвійний дотик", Prefs.TAP2, Prefs.ACTIONS));
        c.addView(choiceRow("Довге натискання", Prefs.TAPL, Prefs.ACTIONS));
        c.addView(switchRow("Немає сповіщень — показати всі значки", "Wi-Fi, мережа, батарея, Bluetooth, будильник, VPN, «Не турбувати», звук", Prefs.PANEL, 16));
        c.addView(switchRow("Вібрація при натисканні", null, Prefs.TAP_VIBRATE, 16));
        divide(c);
        list.addView(c, gap(8));

        // Скриншоти
        section("Скриншоти");
        c = card();
        c.addView(switchRow("Видаляти старі скриншоти", "Спершу в кошик, звідти можна відновити 30 днів", Prefs.SHOTS_DELETE, 16));
        c.addView(choiceRow("Через скільки", Prefs.SHOTS_DAYS, Prefs.DAYS_OPT));
        c.addView(actionRow("Прибрати зараз", "", new View.OnClickListener() {
            @Override public void onClick(View v) {
                CleanupReceiver.runAsync(MainActivity.this);
                h.postDelayed(new Runnable() { @Override public void run() { refreshShots(); } }, 2500);
            }
        }));
        divide(c);
        list.addView(c, gap(8));
        shotsStatus = note("");
        list.addView(shotsStatus);

        // Поворот екрана
        section("Поворот екрана");
        c = card();
        c.addView(switchRow("Острів у горизонтальному положенні", "Показувати біля камери, збоку екрана", Prefs.LANDSCAPE, 16));
        list.addView(c, gap(8));

        // Вигляд
        section("Вигляд");
        c = card();
        c.addView(actionRow("Розмір і положення", "Ширина, верхній і нижній край, зсув", new View.OnClickListener() {
            @Override public void onClick(View v) { startActivity(new Intent(MainActivity.this, SizeActivity.class)); }
        }));
        c.addView(choiceRow("Анімація", Prefs.ANIM, Prefs.ANIM_OPT));
        c.addView(switchRow("Ховати в повноекранних застосунках", "Відео, ігри. Дзвінки, будильник і тривогу показує завжди", Prefs.FS_HIDE, 16));
        c.addView(appsRow("Ховати острів у застосунках", Prefs.HIDDEN_IN, "Ніде", "Острів ховається тут"));
        divide(c);
        list.addView(c, gap(8));

        // Додаткові функції
        section("Додаткові функції");
        c = card();
        c.addView(switchRow("Навігація", "Підказки Google Карт і Organic Maps в острові", Prefs.NAV, 16));
        c.addView(switchRow("Повітряна тривога", "Острів кольору рівня: червоний (ракети) або жовтий (дрони), поки не прийде «відбій»", Prefs.ALERTS, 16));
        c.addView(switchRow("«Світло»", "Острів постійно показує лампочку з зеленою галочкою (світло є) або червоним хрестиком (немає), і на заблокованому екрані. Музика, дзвінки й повідомлення — як завжди, поверх нього", Prefs.SVITLO, 16));
        c.addView(choiceRow("Моя черга «Світла»", Prefs.SVITLO_QUEUE, Prefs.QUEUE_OPT));
        c.addView(switchRow("Гучність в острові", "Смужка в острові. Натисни на неї — відкриється звичайна панель", Prefs.VOLUME, 16));
        c.addView(switchRow("Стандартне меню гучності", "Показувати разом зі смужкою — щоб швидко перемкнути дзвінок, вібро чи без звуку", Prefs.VOL_SYS_UI, 16));
        c.addView(switchRow("Навушники", "Підключення і заряд", Prefs.HEADPHONES, 16));
        c.addView(switchRow("Режим звуку", "Дзвінок, вібро або без звуку", Prefs.RINGER, 16));
        c.addView(switchRow("Щойно зроблений скриншот", "Поділитися або видалити одразу з острова", Prefs.SHOT_PREVIEW, 16));
        c.addView(switchRow("VPN", "Коли VPN вмикається або вимикається", Prefs.VPN, 16));
        c.addView(switchRow("Будильник біля камери", "Маленька таблетка ⏰ з часом, коли будильник стоїть. Коли дзвонить — кнопки в острові", Prefs.ALARM, 16));
        c.addView(switchRow("Низький заряд", "Попередження на 20% і 10%", Prefs.LOW_BATT, 16));
        divide(c);
        list.addView(c, gap(8));
        list.addView(note("Свайпи по острову з повідомленням: вліво — очистити, вправо — наступне, вниз або дотик — відкрити, вгору — згорнути."));

        // Оновлення
        section("Оновлення");
        c = card();
        updRow = (LinearLayout) actionRow("Перевірити оновлення", "Версія " + Updater.current(this), new View.OnClickListener() {
            @Override public void onClick(View v) { checkUpdate(); }
        });
        c.addView(updRow);
        c.addView(switchRow("Перевіряти самостійно", "Раз на добу. Нова версія з'явиться в острові — «Оновити» або «Пізніше»", Prefs.UPD_AUTO, 16));
        divide(c);
        list.addView(c, gap(8));

        // Повернути як було
        section("Якщо щось не так");
        c = card();
        c.addView(actionRow("Повернути все як було", "Вимкнути острів і повернути стандартні сповіщення та шторку", new View.OnClickListener() {
            @Override public void onClick(View v) {
                Prefs.put(MainActivity.this, Prefs.ENABLED, false);
                Tweaks.setHeadsUp(MainActivity.this, true);
                Tweaks.resetStatusBar();
                toast("Острів вимкнено, стандартні сповіщення повернуто");
                recreate();
            }
        }));
        list.addView(c, gap(8));

        String ver = "";
        try { ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Throwable ignored) {}
        TextView v = note("Версія " + ver);
        v.setGravity(Gravity.CENTER);
        list.addView(v);
    }

    // ---------------- що ще треба дозволити ----------------

    private boolean listenerOk() {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            return nm.isNotificationListenerAccessGranted(new ComponentName(this, NotifListener.class));
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean a11yOk() { return IslandService.inst != null || Tweaks.a11yEnabledInSettings(this); }

    private boolean callsOk() { return checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED; }

    private boolean allReady() {
        return a11yOk() && listenerOk() && Environment.isExternalStorageManager() && callsOk() && Tweaks.canWriteSecure(this)
                && checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
    }

    private void runSetup() {
        if (autoSetupDone) return;
        autoSetupDone = true;
        toast("Налаштовую…");
        Shell.async(Tweaks.setupCommands(this), new Shell.Callback() {
            @Override public void done(String out) {
                toast(out.contains("ГОТОВО") ? "Готово! Острів налаштовано" : "Не все вдалося: " + out);
                h.postDelayed(new Runnable() { @Override public void run() { autoSetupDone = false; refreshSetup(); } }, 1500);
            }
        });
    }

    private void refreshSetup() {
        if (setupBox == null) return;
        boolean shizRun = Shell.running(), shizOk = Shell.granted();
        boolean a11y = a11yOk(), lis = listenerOk(), files = Environment.isExternalStorageManager(), calls = callsOk(),
                secure = Tweaks.canWriteSecure(this);

        statusLine.removeAllViews();
        statusLine.addView(dot(shizOk ? "Shizuku підключено" : shizRun ? "Shizuku: немає дозволу" : "Shizuku не запущено", shizOk));
        statusLine.addView(dot(a11y ? "Спеціальні можливості увімкнено" : "Спеціальні можливості вимкнено", a11y));
        statusLine.addView(dot(lis ? "Доступ до сповіщень є" : "Немає доступу до сповіщень", lis));

        setupBox.removeAllViews();
        boolean all = a11y && lis && files && calls && secure;
        if (all) { setupBox.setVisibility(View.GONE); return; }
        setupBox.setVisibility(View.VISIBLE);
        TextView t = text("Що ще потрібно", 17, TXT, true);
        t.setPadding(dp(18), dp(16), dp(18), dp(4));
        setupBox.addView(t);
        if (!shizOk) {
            setupBox.addView(stepRow(shizRun ? "Дай острову дозвіл у Shizuku" : "Запусти Shizuku (як для aShell You)",
                    "Тоді острів сам увімкне все потрібне одним натиском", shizRun ? "Дати дозвіл" : "Відкрити",
                    new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            if (Shell.running()) {
                                try { Shizuku.requestPermission(7); } catch (Throwable e) { toast("Shizuku: " + e.getMessage()); }
                            } else {
                                Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
                                if (i != null) startActivity(i); else toast("Shizuku не встановлено");
                            }
                        }
                    }));
        } else {
            setupBox.addView(stepRow("Налаштувати все одним натиском", "Дозволи для острова через Shizuku", "Налаштувати",
                    new View.OnClickListener() { @Override public void onClick(View v) { autoSetupDone = false; runSetup(); } }));
        }
        if (!a11y) setupBox.addView(stepRow("Спеціальні можливості", "Встановлені застосунки → Острів → увімкнути", "Відкрити",
                open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        if (!lis) setupBox.addView(stepRow("Доступ до сповіщень", "Щоб показувати сповіщення, дзвінки й плеєр", "Відкрити",
                open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))));
        if (!files) setupBox.addView(stepRow("Доступ до файлів", "Лише щоб прибирати старі скриншоти", "Відкрити",
                open(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())))));
        if (!calls) setupBox.addView(stepRow("Дзвінки", "Щоб приймати й відхиляти дзвінки з острова", "Дозволити",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { requestPermissions(new String[]{Manifest.permission.ANSWER_PHONE_CALLS}, 3); }
                }));
        if (!a11y && !shizOk) setupBox.addView(note("Якщо Android пише «Обмежене налаштування»: Налаштування → Застосунки → Острів → ⋮ → «Дозволити обмежені налаштування», потім знову сюди."));
        divide(setupBox);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        refreshSetup();
    }

    private void refreshShots() {
        if (shotsStatus == null) return;
        String s = Prefs.s(this, Prefs.SHOTS_STATUS);
        shotsStatus.setText(s.isEmpty() ? "" : "Останнє прибирання — " + s);
        shotsStatus.setVisibility(s.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ---------------- рядки ----------------

    private View switchRow(String title, String desc, final String key, int titleSp) {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(18), dp(12), dp(18), dp(12));
        row.setMinimumHeight(dp(56));
        LinearLayout col = Ui.col(this);
        col.addView(text(title, titleSp, TXT, titleSp > 16));
        if (desc != null) {
            TextView d = text(desc, 13, SUB, false);
            d.setPadding(0, dp(3), 0, 0);
            col.addView(d);
        }
        row.addView(col, Ui.weight(1));
        final Switch sw = new Switch(this);
        sw.setChecked(Prefs.b(this, key));
        sw.setContentDescription(title);
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(st, new int[]{0xFF0B1B33, 0xFF9AA0AA}));
        sw.setTrackTintList(new ColorStateList(st, new int[]{ACC, 0xFF3A3D45}));
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                Prefs.put(MainActivity.this, key, v);
                if (Prefs.ENABLED.equals(key) && !v) {
                    Tweaks.setHeadsUp(MainActivity.this, true);
                    Tweaks.resetStatusBar();
                }
            }
        });
        LinearLayout.LayoutParams sl = Ui.wrap();
        sl.leftMargin = dp(12);
        row.addView(sw, sl);
        row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { sw.toggle(); } });
        return row;
    }

    private View choiceRow(final String title, final String key, final String[][] opts) {
        final TextView[] val = new TextView[1];
        View row = valueRow(title, Prefs.label(opts, Prefs.s(this, key)), val);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String cur = Prefs.s(MainActivity.this, key);
                String[] labels = new String[opts.length];
                int sel = 0;
                for (int i = 0; i < opts.length; i++) {
                    labels[i] = opts[i][1];
                    if (opts[i][0].equals(cur)) sel = i;
                }
                new AlertDialog.Builder(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle(title)
                        .setSingleChoiceItems(labels, sel, new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                Prefs.put(MainActivity.this, key, opts[w][0]);
                                val[0].setText(opts[w][1]);
                                d.dismiss();
                            }
                        })
                        .setNegativeButton("Скасувати", null)
                        .show();
            }
        });
        return row;
    }

    private View appsRow() {
        return appsRow("Застосунки", Prefs.EXCLUDED, "Усі", "Не показувати в острові");
    }

    private View appsRow(String title, final String key, final String none, final String dialogTitle) {
        final TextView[] val = new TextView[1];
        View row = valueRow(title, appsLabel(key, none), val);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickApps(val[0], key, none, dialogTitle); }
        });
        return row;
    }

    private String appsLabel(String key, String none) {
        int n = Prefs.set(this, key).size();
        if (n == 0) return none;
        return Prefs.EXCLUDED.equals(key) ? "Усі, крім вибраних (" + n + ")" : "Вибрано: " + n;
    }

    private LinearLayout updRow;

    private void checkUpdate() {
        toast("Перевіряю…");
        Updater.check(this, new Updater.Result() {
            @Override public void done(boolean newer, final String ver, String notes, String err) {
                if (isFinishing()) return;
                if (err != null) { toast("Немає зв'язку з GitHub: " + err); return; }
                if (!newer) { toast("Встановлено найновішу версію (" + Updater.current(MainActivity.this) + ")"); return; }
                new AlertDialog.Builder(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("Нова версія " + ver)
                        .setMessage(notes.isEmpty() ? "Оновити зараз?" : notes)
                        .setPositiveButton("Оновити", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) { install(); }
                        })
                        .setNegativeButton("Пізніше", null)
                        .show();
            }
        });
    }

    private void install() {
        Updater.install(this, Prefs.s(this, Prefs.UPD_URL), new Updater.Progress() {
            @Override public void step(String text, boolean finished, boolean ok) {
                if (!text.isEmpty()) toast(text);
            }
        });
    }

    private void pickApps(final TextView val, final String key, final String none, final String dialogTitle) {
        new Thread(new Runnable() {
            @Override public void run() {
                PackageManager pm = getPackageManager();
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                final Map<String, String> apps = new LinkedHashMap<>();
                List<ResolveInfo> ris = pm.queryIntentActivities(i, 0);
                List<String[]> rows = new ArrayList<>();
                for (ResolveInfo ri : ris) {
                    String p = ri.activityInfo.packageName;
                    if (p.equals(getPackageName()) || apps.containsKey(p)) continue;
                    apps.put(p, "");
                    rows.add(new String[]{p, String.valueOf(ri.loadLabel(pm))});
                }
                Collections.sort(rows, new Comparator<String[]>() {
                    @Override public int compare(String[] a, String[] b) { return a[1].compareToIgnoreCase(b[1]); }
                });
                final String[] pk = new String[rows.size()], lb = new String[rows.size()];
                final Set<String> ex = Prefs.set(MainActivity.this, key);
                final boolean[] ch = new boolean[rows.size()];
                for (int k = 0; k < rows.size(); k++) {
                    pk[k] = rows.get(k)[0];
                    lb[k] = rows.get(k)[1];
                    ch[k] = ex.contains(pk[k]);
                }
                h.post(new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(MainActivity.this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle(dialogTitle)
                                .setMultiChoiceItems(lb, ch, new DialogInterface.OnMultiChoiceClickListener() {
                                    @Override public void onClick(DialogInterface d, int w, boolean v) { ch[w] = v; }
                                })
                                .setPositiveButton("Зберегти", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int w) {
                                        ex.clear();
                                        for (int k = 0; k < pk.length; k++) if (ch[k]) ex.add(pk[k]);
                                        Prefs.setSet(MainActivity.this, key, ex);
                                        val.setText(appsLabel(key, none));
                                    }
                                })
                                .setNegativeButton("Скасувати", null)
                                .show();
                    }
                });
            }
        }).start();
    }

    private View valueRow(String title, String value, TextView[] out) {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(18), dp(12), dp(18), dp(12));
        row.setMinimumHeight(dp(56));
        LinearLayout col = Ui.col(this);
        col.addView(text(title, 16, TXT, false));
        TextView v = text(value, 13, ACC, false);
        v.setPadding(0, dp(3), 0, 0);
        col.addView(v);
        out[0] = v;
        row.addView(col, Ui.weight(1));
        ImageView ch = Ui.image(this, Ui.icon(this, R.drawable.ic_right, SUB), dp(18));
        row.addView(ch);
        row.setBackground(getDrawable(android.R.drawable.list_selector_background));
        return row;
    }

    private View actionRow(String title, String desc, View.OnClickListener l) {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(18), dp(12), dp(18), dp(12));
        row.setMinimumHeight(dp(56));
        LinearLayout col = Ui.col(this);
        col.addView(text(title, 16, TXT, false));
        if (desc != null && !desc.isEmpty()) {
            TextView d = text(desc, 13, SUB, false);
            d.setPadding(0, dp(3), 0, 0);
            col.addView(d);
        }
        row.addView(col, Ui.weight(1));
        row.addView(Ui.image(this, Ui.icon(this, R.drawable.ic_right, SUB), dp(18)));
        row.setOnClickListener(l);
        return row;
    }

    private View stepRow(String title, String desc, String btn, View.OnClickListener l) {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(18), dp(10), dp(14), dp(10));
        LinearLayout col = Ui.col(this);
        col.addView(text(title, 15, TXT, false));
        TextView d = text(desc, 13, SUB, false);
        d.setPadding(0, dp(3), 0, 0);
        col.addView(d);
        row.addView(col, Ui.weight(1));
        Button b = new Button(this);
        b.setText(btn);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTextColor(0xFF0B1B33);
        b.setBackground(Ui.round(ACC, dp(20)));
        b.setStateListAnimator(null);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40));
        bl.leftMargin = dp(10);
        row.addView(b, bl);
        return row;
    }

    private View.OnClickListener open(final Intent i) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { startActivity(i); } catch (Throwable t) { toast("Не вдалося відкрити налаштування"); }
            }
        };
    }

    // ---------------- дрібниці ----------------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.round(CARD, dp(24)));
        Ui.clipRound(c, dp(24));
        return c;
    }

    /** Тонкі лінії між рядками картки. */
    private void divide(LinearLayout c) {
        for (int i = c.getChildCount() - 1; i > 0; i--) {
            if (i == 1 && c.getChildAt(0) instanceof TextView) continue;   // під заголовком картки лінії не треба
            View line = new View(this);
            line.setBackgroundColor(DIV);
            c.addView(line, i, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
        }
    }

    private void section(String s) {
        TextView t = text(s, 13, ACC, true);
        t.setPadding(dp(8), 0, dp(8), 0);
        list.addView(t, gap(22));
    }

    private TextView note(String s) {
        TextView t = text(s, 13, SUB, false);
        t.setPadding(dp(8), dp(8), dp(8), 0);
        return t;
    }

    private View dot(String s, boolean ok) {
        LinearLayout r = Ui.row(this);
        View d = new View(this);
        d.setBackground(Ui.round(ok ? OKC : BADC, dp(4)));
        r.addView(d, new LinearLayout.LayoutParams(dp(8), dp(8)));
        TextView t = text(s, 13, SUB, false);
        t.setPadding(dp(8), dp(3), 0, dp(3));
        r.addView(t);
        return r;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = Ui.text(this, s, sp, color, bold);
        t.setIncludeFontPadding(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        return t;
    }

    private LinearLayout.LayoutParams gap(int top) {
        LinearLayout.LayoutParams p = Ui.matchWrap();
        p.topMargin = dp(top);
        return p;
    }

    private int dp(float v) { return Ui.dp(this, v); }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
}
