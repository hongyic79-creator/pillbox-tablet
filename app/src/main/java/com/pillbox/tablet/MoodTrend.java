package com.pillbox.tablet;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.json.*;

final class MoodTrend {
    enum Level {
        INSUFFICIENT("记录积累中"), STEADY("继续记录"), WATCH("建议多留意"), CONTACT("建议联系信任的人");
        final String title;
        Level(String title) { this.title = title; }
    }

    final int[] scores, timeline;
    final int lowStreak;
    final boolean comparable, drop;
    final int recentDays, baselineDays;
    final double recentMedian, baselineMedian;
    final Level level;
    final String reason;

    private MoodTrend(int[] timeline, List<Integer> recent, List<Integer> baseline) {
        this.timeline = timeline;
        scores = Arrays.copyOfRange(timeline, 28, 35);
        recentDays = recent.size();
        baselineDays = baseline.size();
        recentMedian = median(recent);
        baselineMedian = median(baseline);
        int low = 0;
        for (int i = scores.length - 1; i >= 0 && scores[i] >= 1 && scores[i] <= 2; i--) low++;
        lowStreak = low;
        boolean sustainedLow = lowStreak >= 3;
        comparable = recentDays >= 3 && baselineDays >= 7;
        drop = comparable && baselineMedian - recentMedian >= 1.0;
        if (drop && sustainedLow) {
            level = Level.CONTACT;
            reason = "最近连续 3 天自评为 1–2 分，本周中位数比个人基线低至少 1 分。";
        } else if (drop || sustainedLow) {
            level = Level.WATCH;
            reason = drop ? "本周中位数比个人基线低至少 1 分。" : "最近连续 3 天自评为 1–2 分。";
        } else if (!comparable) {
            level = Level.INSUFFICIENT;
            reason = "趋势比较需要本周至少 3 天、前 28 天至少 7 天的自评。漏记不会算作低分。";
        } else {
            level = Level.STEADY;
            reason = "本周数据未达到持续低分或明显下降的提醒条件。";
        }
    }

    static MoodTrend evaluate(JSONArray entries, LocalDate today, ZoneId zone) {
        Map<LocalDate,Instant> latest = new HashMap<>();
        Map<LocalDate,Integer> daily = new HashMap<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            int score = entry.optInt("score",0);
            LocalDate day = day(entry,zone);
            if (score < 1 || score > 5 || day == null || day.isAfter(today) || day.isBefore(today.minusDays(34))) continue;
            Instant at = Instant.parse(entry.optString("at"));
            if (latest.containsKey(day) && latest.get(day).isAfter(at)) continue;
            latest.put(day,at);
            daily.put(day,score);
        }
        int[] timeline = new int[35];
        List<Integer> recent = new ArrayList<>(), baseline = new ArrayList<>();
        for (Map.Entry<LocalDate,Integer> date : daily.entrySet()) {
            int age = (int) ChronoUnit.DAYS.between(date.getKey(),today);
            int score = date.getValue();
            timeline[34-age] = score;
            if (age < 7) {

                recent.add(score);
            } else {
                baseline.add(score);
            }
        }
        return new MoodTrend(timeline,recent,baseline);
    }

    static LocalDate day(JSONObject entry, ZoneId zone) {
        try { return Instant.parse(entry.optString("at")).atZone(zone).toLocalDate(); }
        catch (DateTimeException invalid) { return null; }
    }

    private static double median(List<Integer> values) {
        if (values.isEmpty()) return Double.NaN;
        Collections.sort(values);
        int mid = values.size()/2;
        return values.size()%2 == 1 ? values.get(mid) : (values.get(mid-1)+values.get(mid))/2.0;
    }

    String display(double value) {
        return Double.isNaN(value) ? "—" : String.format(Locale.ROOT,"%.1f",value);
    }
    Object jsonNumber(double value) { return Double.isNaN(value) ? JSONObject.NULL : value; }
    JSONArray exportEntries(LocalDate today) throws JSONException {
        JSONArray entries = new JSONArray();
        for(int i=0;i<scores.length;i++) {
            if(scores[i]>0) entries.put(new JSONObject().put("date",today.minusDays(6-i).toString())
                .put("score",scores[i]).put("source","self"));
        }
        return entries;
    }
}
