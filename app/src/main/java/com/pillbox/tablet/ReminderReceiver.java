package com.pillbox.tablet;

import android.app.*;
import android.content.*;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import java.time.*;
import org.json.*;

public class ReminderReceiver extends BroadcastReceiver {
    private static final String MEDICATION_CHANNEL = "med-reminders-voice-v1";
    private static final String MEDICATION_ALARM = "com.pillbox.tablet.MEDICATION_ALARM";
    private static final String EXTRA_DUE = "medication_due";
    private static final String NEXT_DUE = "medication_next_due";
    private static final String LAST_DELIVERED = "medication_last_delivered";
    static final String EXTRA_REMINDER = "medication_reminder_text";

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("tablet", 0);
    }

    private static JSONArray plans(SharedPreferences prefs) throws JSONException {
        return new JSONArray(prefs.getString("plans", "[]"));
    }

    private static ZoneId timezone(SharedPreferences prefs) {
        return ZoneId.of(prefs.getString("planTimezone", ZoneId.systemDefault().getId()));
    }

    static boolean canSchedulePrecisely(Context context) {
        return Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static void schedule(Context context) {
        SharedPreferences prefs = preferences(context);
        AlarmManager alarm = context.getSystemService(AlarmManager.class);
        PendingIntent legacy = PendingIntent.getBroadcast(context, 1, new Intent(context, ReminderReceiver.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE);
        if (legacy != null) alarm.cancel(legacy);
        Intent intent = new Intent(context, ReminderReceiver.class).setAction(MEDICATION_ALARM);
        PendingIntent current = PendingIntent.getBroadcast(context, 1, intent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE);
        if (current != null) alarm.cancel(current);
        MainActivity.scheduleVisibleReminder(0);
        try {
            JSONArray saved = plans(prefs);
            ZonedDateTime now = ZonedDateTime.now(timezone(prefs));
            ZonedDateTime next = null;
            for (int i = 0; i < saved.length(); i++) {
                JSONObject plan = saved.getJSONObject(i);
                if (!plan.optBoolean("enabled", true)) continue;
                LocalTime time = LocalTime.parse(plan.getString("time"));
                ZonedDateTime candidate = now.toLocalDate().atTime(time).atZone(now.getZone());
                if (!candidate.isAfter(now)) candidate = now.toLocalDate().plusDays(1).atTime(time).atZone(now.getZone());
                if (next == null || candidate.isBefore(next)) next = candidate;
            }
            if (next == null) {
                prefs.edit().remove(NEXT_DUE).apply();
                return;
            }
            long due = next.toInstant().toEpochMilli();
            prefs.edit().putLong(NEXT_DUE, due).apply();
            PendingIntent pending = PendingIntent.getBroadcast(context, 1, intent.putExtra(EXTRA_DUE, due),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            MainActivity.scheduleVisibleReminder(due);
            try {
                if (canSchedulePrecisely(context)) {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pending);
                    return;
                }
            } catch (SecurityException ignored) {
                // Access can be revoked between the permission check and scheduling.
            }
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pending);
        } catch (JSONException | DateTimeException ignored) { }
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

    private static void notifyMedication(Context context, String details) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(MEDICATION_CHANNEL, "服药语音提醒", NotificationManager.IMPORTANCE_HIGH);
        Uri voice = Uri.parse("android.resource://" + context.getPackageName() + "/raw/medication_reminder");
        channel.setSound(voice, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        manager.createNotificationChannel(channel);
        Intent target = new Intent(context, MainActivity.class).putExtra(EXTRA_REMINDER, details)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(context, 3, target,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        manager.notify(10, new Notification.Builder(context, MEDICATION_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("用药时间到了")
            .setContentText("点击查看本次用药计划。").setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true).setContentIntent(open).build());
    }

    private static String dueDetails(Context context, long due) {
        try {
            if (due <= 0) return "";
            SharedPreferences prefs = preferences(context);
            ZonedDateTime scheduled = Instant.ofEpochMilli(due).atZone(timezone(prefs));
            JSONArray saved = plans(prefs);
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < saved.length(); i++) {
                JSONObject plan = saved.optJSONObject(i);
                if (plan == null || !plan.optBoolean("enabled", true)) continue;
                LocalTime time = LocalTime.parse(plan.getString("time"));
                if (!scheduled.toLocalDate().atTime(time).atZone(scheduled.getZone()).toInstant().equals(scheduled.toInstant())) continue;
                if (result.length() > 0) result.append('\n');
                result.append(plan.optString("time")).append("  ").append(plan.optString("name"))
                    .append("  ·  ").append(plan.optString("dose"))
                    .append("  ·  ").append(plan.optInt("bay")).append(" 号格");
            }
            return result.toString();
        } catch (JSONException | DateTimeException ignored) {
            return "";
        }
    }

    static void deliver(Context context, long due) {
        SharedPreferences prefs = preferences(context);
        if (due <= 0 || due > System.currentTimeMillis() || due == prefs.getLong(LAST_DELIVERED, 0)) return;
        String details = dueDetails(context, due);
        if (details.isEmpty()) return;
        prefs.edit().putLong(LAST_DELIVERED, due).apply();
        if (!MainActivity.showReminderIfVisible(details)) notifyMedication(context, details);
    }

    static void resume(Context context) {
        long due = preferences(context).getLong(NEXT_DUE, 0);
        long now = System.currentTimeMillis();
        // Recover an alarm that became due while the app was returning to the foreground.
        if (due > 0 && due <= now && now - due < 60_000) deliver(context, due);
        schedule(context);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (MEDICATION_ALARM.equals(intent.getAction())) deliver(context, intent.getLongExtra(EXTRA_DUE, -1));
        schedule(context);
    }
}
