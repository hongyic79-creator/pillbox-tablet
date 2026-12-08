package com.pillbox.tablet;

import android.app.*;
import android.content.*;
import java.time.*;
import org.json.*;

public class ReminderReceiver extends BroadcastReceiver {
    private static final String CHANNEL = "med-reminders";

    static void schedule(Context context) {
        String raw = context.getSharedPreferences("tablet", 0).getString("plans", "[]");
        AlarmManager alarm = context.getSystemService(AlarmManager.class);
        PendingIntent pending = PendingIntent.getBroadcast(context, 1,
            new Intent(context, ReminderReceiver.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        alarm.cancel(pending);
        try {
            JSONArray plans = new JSONArray(raw);
            ZonedDateTime now = ZonedDateTime.now(ZoneId.of(context.getSharedPreferences("tablet", 0)
                .getString("planTimezone", ZoneId.systemDefault().getId())));
            ZonedDateTime next = null;
            for (int i = 0; i < plans.length(); i++) {
                JSONObject plan = plans.getJSONObject(i);
                if (!plan.optBoolean("enabled", true)) continue;
                ZonedDateTime candidate = now.toLocalDate().atTime(LocalTime.parse(plan.getString("time"))).atZone(now.getZone());
                if (!candidate.isAfter(now)) candidate = candidate.plusDays(1);
                if (next == null || candidate.isBefore(next)) next = candidate;
            }
            if (next == null) return;
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), pending);
        } catch (JSONException | java.time.DateTimeException ignored) { }
    }

    static void notify(Context context, String channel, String name, String title, String body, int id) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(channel, name, NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(context, 2, new Intent(context, MainActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(id, new Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(open).build());
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            notify(context, CHANNEL, "服药提醒", "用药时间提醒", "请打开药箱查看今天的计划。", 10);
        }
        schedule(context);
    }
}
