package ua.ostriv;

import android.Manifest;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Handler;
import android.provider.Settings;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.text.format.DateFormat;
import android.util.Log;

import java.util.Calendar;
import java.util.concurrent.Executor;

/** Стан телефона для рядка стану й панелі значків: Wi-Fi, мережа, сигнал, батарея, будильник, VPN, «Не турбувати». */
final class Status {
    interface Listener { void onStatus(); }

    private final Context ctx;
    private final Handler h;
    private final Listener l;
    private TelephonyManager tm;
    private ConnectivityManager cm;
    private TelephonyCallback sigCb, infoCb;
    private ConnectivityManager.NetworkCallback netCb;
    private boolean started;

    boolean wifi, cell, vpn, charging;
    int level = -1, battery = -1, netType = TelephonyManager.NETWORK_TYPE_UNKNOWN, override = 0;
    private long nextAlarm;

    Status(Context c, Handler h, Listener l) {
        this.ctx = c;
        this.h = h;
        this.l = l;
    }

    void start() {
        if (started) return;
        started = true;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_BATTERY_CHANGED);
            f.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
            f.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
            f.addAction(Intent.ACTION_TIME_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            f.addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION);
            Intent b = ctx.registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
            if (b != null) battery(b);
        } catch (Throwable t) { Log.w(IslandService.TAG, "status rx", t); }
        readAlarm();
        try {
            cm = ctx.getSystemService(ConnectivityManager.class);
            netCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
                    final boolean w = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                    final boolean c = nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                    final boolean v = nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                    h.post(new Runnable() { @Override public void run() { setNet(w, c, v); } });
                }
                @Override public void onLost(Network n) {
                    h.post(new Runnable() { @Override public void run() { setNet(false, false, false); } });
                }
            };
            cm.registerDefaultNetworkCallback(netCb, h);
        } catch (Throwable t) { Log.w(IslandService.TAG, "status net", t); }
        startTelephony();
    }

    /** Після видачі дозволу READ_PHONE_STATE — перепідписатися (з'явиться тип мережі). */
    void restartTelephony() {
        stopTelephony();
        startTelephony();
    }

    private void startTelephony() {
        try {
            TelephonyManager base = ctx.getSystemService(TelephonyManager.class);
            int sub = SubscriptionManager.getDefaultDataSubscriptionId();
            tm = sub != SubscriptionManager.INVALID_SUBSCRIPTION_ID ? base.createForSubscriptionId(sub) : base;
            Executor ex = new Executor() { @Override public void execute(Runnable r) { h.post(r); } };
            sigCb = new SigCb();
            tm.registerTelephonyCallback(ex, sigCb);
            if (phoneState()) {
                infoCb = new InfoCb();
                tm.registerTelephonyCallback(ex, infoCb);
                try { netType = tm.getDataNetworkType(); } catch (Throwable ignored) {}
                if (netType == TelephonyManager.NETWORK_TYPE_UNKNOWN) try { netType = tm.getVoiceNetworkType(); } catch (Throwable ignored) {}
            }
            try {
                SignalStrength ss = tm.getSignalStrength();
                if (ss != null) level = ss.getLevel();
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            Log.w(IslandService.TAG, "status telephony", t);
        }
    }

    private void stopTelephony() {
        try { if (tm != null && sigCb != null) tm.unregisterTelephonyCallback(sigCb); } catch (Throwable ignored) {}
        try { if (tm != null && infoCb != null) tm.unregisterTelephonyCallback(infoCb); } catch (Throwable ignored) {}
        sigCb = null;
        infoCb = null;
    }

    void stop() {
        if (!started) return;
        started = false;
        try { ctx.unregisterReceiver(rx); } catch (Throwable ignored) {}
        try { if (cm != null && netCb != null) cm.unregisterNetworkCallback(netCb); } catch (Throwable ignored) {}
        stopTelephony();
    }

    boolean phoneState() {
        return ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
    }

    private final class SigCb extends TelephonyCallback implements TelephonyCallback.SignalStrengthsListener {
        @Override public void onSignalStrengthsChanged(SignalStrength ss) {
            int lv = ss == null ? -1 : ss.getLevel();
            if (lv != level) { level = lv; changed(); }
        }
    }

    private final class InfoCb extends TelephonyCallback implements TelephonyCallback.DisplayInfoListener {
        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo d) {
            netType = d.getNetworkType();
            override = d.getOverrideNetworkType();
            changed();
        }
    }

    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (Intent.ACTION_BATTERY_CHANGED.equals(a)) {
                // цей сигнал приходить часто (температура, напруга) — реагуємо лише на зміну заряду
                int was = battery;
                boolean wasCh = charging;
                battery(i);
                if (was == battery && wasCh == charging) return;
            } else if (AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED.equals(a)) readAlarm();
            changed();
        }
    };

    private void battery(Intent i) {
        int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (lv >= 0 && sc > 0) battery = Math.round(lv * 100f / sc);
        int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        charging = st == BatteryManager.BATTERY_STATUS_CHARGING || (st == BatteryManager.BATTERY_STATUS_FULL
                && i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
    }

    private void readAlarm() {
        try {
            AlarmManager am = ctx.getSystemService(AlarmManager.class);
            AlarmManager.AlarmClockInfo ai = am == null ? null : am.getNextAlarmClock();
            nextAlarm = ai == null ? 0 : ai.getTriggerTime();
        } catch (Throwable t) {
            nextAlarm = 0;
        }
    }

    private void setNet(boolean w, boolean c, boolean v) {
        if (w == wifi && c == cell && v == vpn) return;
        wifi = w;
        cell = c;
        vpn = v;
        changed();
    }

    private void changed() {
        if (started) l.onStatus();
    }

    // ---- що показувати ----

    /** «4G», «5G», «3G»… (порожньо, якщо невідомо). */
    String netName() {
        switch (override) {
            case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA: return "5G";
            case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED: return "5G+";
            case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO:
            case TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA: return "4G+";
            default: break;
        }
        switch (netType) {
            case TelephonyManager.NETWORK_TYPE_NR: return "5G";
            case TelephonyManager.NETWORK_TYPE_LTE:
            case TelephonyManager.NETWORK_TYPE_IWLAN: return "4G";
            case TelephonyManager.NETWORK_TYPE_HSPAP: return "H+";
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA: return "H";
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA: return "3G";
            case TelephonyManager.NETWORK_TYPE_EDGE: return "E";
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_GSM: return "G";
            default: return "";
        }
    }

    String operator() {
        try {
            String s = tm == null ? null : tm.getNetworkOperatorName();
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    boolean hasSim() {
        try { return tm != null && tm.getSimState() == TelephonyManager.SIM_STATE_READY; } catch (Throwable t) { return false; }
    }

    long nextAlarm() {
        if (nextAlarm > 0 && nextAlarm < System.currentTimeMillis()) readAlarm();
        return nextAlarm;
    }

    /** «6:00» на найближчу добу, інакше «Пн 6:00». */
    String alarmText() {
        long t = nextAlarm();
        if (t <= 0) return "";
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        String hm = DateFormat.is24HourFormat(ctx)
                ? String.format(java.util.Locale.US, "%d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
                : String.format(java.util.Locale.US, "%d:%02d", c.get(Calendar.HOUR) == 0 ? 12 : c.get(Calendar.HOUR), c.get(Calendar.MINUTE));
        if (t - System.currentTimeMillis() < 24 * 3600000L) return hm;
        String[] d = {"Нд", "Пн", "Вт", "Ср", "Чт", "Пт", "Сб"};
        return d[c.get(Calendar.DAY_OF_WEEK) - 1] + " " + hm;
    }

    /** Wi-Fi увімкнений (навіть якщо ще не під'єднався). */
    boolean wifiEnabled() {
        try { return ctx.getSystemService(android.net.wifi.WifiManager.class).isWifiEnabled(); } catch (Throwable t) { return true; }
    }

    /** Мобільний інтернет увімкнений. */
    boolean dataEnabled() {
        try { return tm == null || tm.isDataEnabled(); } catch (Throwable t) { return true; }
    }

    /** Економія заряду. */
    boolean saver() {
        try { return ctx.getSystemService(android.os.PowerManager.class).isPowerSaveMode(); } catch (Throwable t) { return false; }
    }

    boolean dnd() {
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            int f = nm.getCurrentInterruptionFilter();
            return f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
        } catch (Throwable t) {
            return false;
        }
    }

    int ringer() {
        try { return ctx.getSystemService(AudioManager.class).getRingerMode(); } catch (Throwable t) { return AudioManager.RINGER_MODE_NORMAL; }
    }

    boolean btOn() {
        try { return Settings.Global.getInt(ctx.getContentResolver(), "bluetooth_on", 0) != 0; } catch (Throwable t) { return false; }
    }

    boolean btAudio() {
        try {
            for (AudioDeviceInfo d : ctx.getSystemService(AudioManager.class).getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                    return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
