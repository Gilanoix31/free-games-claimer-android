package com.antigem.fgc;

import android.content.Context;
import android.content.SharedPreferences;

/** Persisted options, loosely matching free-games-claimer's env config. */
public final class Settings {

    private static final String PREFS = "fgc_settings";
    private static final String DESKTOP_UA = "desktop_ua";
    private static final String NOTIFY = "notify";
    private static final String REMINDER = "reminder";
    private static final String REMINDER_HOUR = "reminder_hour";
    private static final String REMINDER_MINUTE = "reminder_minute";

    private Settings() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean desktopUa(Context c) {
        return prefs(c).getBoolean(DESKTOP_UA, true);
    }

    public static void setDesktopUa(Context c, boolean value) {
        prefs(c).edit().putBoolean(DESKTOP_UA, value).apply();
    }

    public static boolean notifications(Context c) {
        return prefs(c).getBoolean(NOTIFY, true);
    }

    public static void setNotifications(Context c, boolean value) {
        prefs(c).edit().putBoolean(NOTIFY, value).apply();
    }

    public static boolean reminder(Context c) {
        return prefs(c).getBoolean(REMINDER, false);
    }

    public static int reminderHour(Context c) {
        return prefs(c).getInt(REMINDER_HOUR, 10);
    }

    public static int reminderMinute(Context c) {
        return prefs(c).getInt(REMINDER_MINUTE, 0);
    }

    public static void setReminder(Context c, boolean enabled, int hour, int minute) {
        prefs(c).edit()
                .putBoolean(REMINDER, enabled)
                .putInt(REMINDER_HOUR, hour)
                .putInt(REMINDER_MINUTE, minute)
                .apply();
    }
}
