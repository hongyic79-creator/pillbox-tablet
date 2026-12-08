package com.pillbox.tablet;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Daily self-ratings, drawn on their original 1–5 scale. Missing days leave gaps. */
final class MoodChart extends View {
    private static final int GRID=0xffd9e7e2, AXIS=0xff4d6760, HISTORY=0xff7a9e96;
    private static final int CURRENT=0xff14766a, LOW=0xffa84630, BASELINE=0xff5d736d;
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("MM/dd",Locale.ROOT);
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final MoodTrend trend;
    private final LocalDate today;

    MoodChart(Context context, MoodTrend trend, LocalDate today) {
        super(context);
        this.trend=trend;
        this.today=today;
        StringBuilder description=new StringBuilder("35 天自评折线图。");
        for(int i=0;i<trend.scores.length;i++){
            int rating=trend.scores[i];
            description.append(today.minusDays(6-i).format(DATE)).append(' ')
                .append(rating==0?"未记录":rating+" 分").append('。');
        }
        setContentDescription(description.toString());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private float dp(float value){return value*getResources().getDisplayMetrics().density;}
    private float sp(float value){return android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP,value,getResources().getDisplayMetrics());}
    private float y(double score,float top,float bottom){return bottom-(float)((score-1)/4)*(bottom-top);}

    @Override protected void onDraw(Canvas canvas){
        super.onDraw(canvas);
        float left=dp(26), right=getWidth()-dp(8), top=dp(18), bottom=getHeight()-dp(31);
        if(right<=left || bottom<=top) return;
        float step=(right-left)/34, divider=left+27.5f*step;
        paint.setColor(0xffedf7f2);
        canvas.drawRoundRect(divider,top,right+dp(4),bottom,dp(8),dp(8),paint);
        for(int value=1;value<=5;value++){
            float y=y(value,top,bottom);
            paint.setColor(GRID);paint.setStrokeWidth(dp(1));
            canvas.drawLine(left,y,right,y,paint);
            drawLabel(canvas,Integer.toString(value),dp(3),y+dp(4),Paint.Align.LEFT);
        }
        if(trend.baselineDays>=7){
            float y=y(trend.baselineMedian,top,bottom);
            paint.setColor(BASELINE);paint.setStrokeWidth(dp(1.4f));
            paint.setPathEffect(new DashPathEffect(new float[]{dp(5),dp(4)},0));
            canvas.drawLine(left,y,right,y,paint);
            paint.setPathEffect(null);
        }
        int previous=0;
        for(int i=0;i<trend.timeline.length;i++){
            int value=trend.timeline[i];
            if(value==0){previous=0;continue;}
            float x=left+step*i, shown=y(value,top,bottom);
            paint.setColor(i<28?HISTORY:CURRENT);paint.setStrokeWidth(dp(i<28?1.5f:2.5f));
            if(previous>0) canvas.drawLine(x-step,y(previous,top,bottom),x,shown,paint);
            if(i>=28 && value<=2) paint.setColor(LOW);
            canvas.drawCircle(x,shown,dp(i<28?2:3.7f),paint);
            previous=value;
        }
        drawLabel(canvas,today.minusDays(34).format(DATE),left,bottom+dp(22),Paint.Align.LEFT);
        if(getWidth()>=dp(245)) drawLabel(canvas,today.minusDays(6).format(DATE),divider,bottom+dp(22),Paint.Align.RIGHT);
        drawLabel(canvas,"今天",right,bottom+dp(22),Paint.Align.RIGHT);
    }

    private void drawLabel(Canvas canvas,String label,float x,float y,Paint.Align align){
        paint.setColor(AXIS);paint.setTextAlign(align);paint.setTextSize(sp(11));
        canvas.drawText(label,x,y,paint);
    }
}
