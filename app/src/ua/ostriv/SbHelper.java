package ua.ostriv;

import android.os.Binder;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;

/**
 * Окремий маленький процес із правами «оболонки». Острів запускає його через Shizuku:
 * {@code CLASSPATH=<apk> app_process /system/bin ua.ostriv.SbHelper}.
 *
 * Навіщо: системна позначка дзвінка в рядку стану («📞 01:24» біля годинника, коли екран дзвінка згорнули)
 * ховається лише прапорцем DISABLE_ONGOING_CALL_CHIP, а команда {@code cmd statusbar send-disable-flag} такого
 * варіанта не має. Тому процес сам викликає службу рядка стану.
 *
 * Команди — рядки в стандартний вхід: число прапорців (0x04000000 — сховати позначку, 0 — повернути).
 * Вхід закрився (острів вимкнули, оновили або він упав) — прапорці знімаються, процес завершується.
 * Система також сама знімає прапорці, коли процес зникає (вони прив'язані до його «жетона»).
 */
public final class SbHelper {
    static final int DISABLE_ONGOING_CALL_CHIP = 0x04000000;

    private SbHelper() {}

    public static void main(String[] args) {
        Object sb = null;
        Method disable = null;
        IBinder token = new Binder();
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "statusbar");
            sb = Class.forName("com.android.internal.statusbar.IStatusBarService$Stub")
                    .getMethod("asInterface", IBinder.class).invoke(null, b);
            disable = sb.getClass().getMethod("disable", int.class, IBinder.class, String.class);
            say("ready");
            BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
            String line;
            while ((line = in.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                int f;
                try { f = Integer.decode(line); } catch (NumberFormatException e) { say("ERR bad: " + line); continue; }
                disable.invoke(sb, f, token, "ua.ostriv");
                say("ok " + Integer.toHexString(f));
            }
        } catch (Throwable t) {
            Throwable c = t.getCause() != null ? t.getCause() : t;
            say("ERR " + c);
        }
        try { if (disable != null) disable.invoke(sb, 0, token, "ua.ostriv"); } catch (Throwable ignored) {}
        say("bye");
        System.exit(0);
    }

    private static void say(String s) {
        System.out.println(s);
        System.out.flush();
    }
}
