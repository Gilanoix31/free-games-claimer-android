package com.antigem.fgc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Notify.post(context, 42, "Free games day",
                "Open Free Games Claimer to collect this week's freebies.");
        if (Settings.reminder(context)) ReminderScheduler.schedule(context);
    }
}
