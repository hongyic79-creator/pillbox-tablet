package com.pillbox.tablet;

import android.Manifest;
import com.pillbox.connection.Connection;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;

import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.speech.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final int INK=0xff172f29, GREEN=0xff196655, MUTED=0xff526a60, PAPER=0xffeff4ee;
    private static final int OCR_CAMERA=5, OCR_GALLERY=6;
    private static final String[] PAGES={"今日", "用药计划", "记录与趋势", "心理周报", "语音与识图", "设备"};
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private android.content.SharedPreferences prefs;
    private LinearLayout page;
    private TextView feedback;
    private EditText question;
    private SpeechRecognizer recognizer;
    private int tab, busy;
    private boolean wideLayout;
    private boolean moodPreview;
    private static WeakReference<MainActivity> visibleActivity=new WeakReference<>(null);
    private AlertDialog reminderDialog;
    private MediaPlayer reminderVoice;

    private String token="", notice="", spoken="", ocr="", answer="";
    private JSONArray plans=new JSONArray(), takes=new JSONArray(), samples=new JSONArray(), moods=new JSONArray();
    private JSONObject trend=new JSONObject(), report=new JSONObject();
    private final Runnable poll = new Runnable() {
        public void run() {
            if (!token.isEmpty() && busy == 0) pullAlerts(false);
            ui.postDelayed(this, 60000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=getSharedPreferences("tablet",0);
        removeLegacyDemoBinding();
        Connection connection=Connection.restore(this);
        if(connection!=null) useConnection(connection);
        plans=load("plans"); takes=load("takes"); samples=load("samples"); moods=load("moods");
        render();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
    }
    private void removeLegacyDemoBinding() {
        String endpoint=prefs.getString("base","");
        if(!"http://127.0.0.1:8787".equals(endpoint.replaceAll("/+$",""))) return;
        android.content.SharedPreferences.Editor update=prefs.edit().remove("base");
        if("demo-box".equals(prefs.getString("device",""))){
            String scope=syncScope();
            if(prefs.contains(revisionKey())) update.remove("plans").remove("planTimezone");
            update.remove("device").remove("takes").remove("samples")
                .remove(revisionKey()).remove("manual-outbox:"+scope);
        }
        update.apply();
        AlertSync.disable(this);
        ReminderReceiver.schedule(this);
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if(tab==4 && question!=null) spoken=value(question);
        render();
    }
    @Override protected void onStart() { super.onStart(); ui.postDelayed(poll, 60000); }
    @Override protected void onStop() {
        ui.removeCallbacks(poll);
        super.onStop();
    }
    @Override protected void onResume(){
        super.onResume();
        visibleActivity=new WeakReference<>(this);
        showReminderFromNotification();
    }

    @Override protected void onPause(){
        if(visibleActivity.get()==this) visibleActivity.clear();
        stopReminderVoice();
        super.onPause();
    }

    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        setIntent(intent);
        if(visibleActivity.get()==this) showReminderFromNotification();
    }

    static boolean showReminderIfVisible(String details){
        MainActivity activity=visibleActivity.get();
        if(activity==null || activity.isFinishing()) return false;
        activity.showMedicationReminder(details,true);
        return true;
    }

    private void showReminderFromNotification(){
        Intent intent=getIntent();
        String details=intent.getStringExtra(ReminderReceiver.EXTRA_REMINDER);
        if(details==null || details.isEmpty()) return;
        intent.removeExtra(ReminderReceiver.EXTRA_REMINDER);
        showMedicationReminder(details,false);
    }

    private void showMedicationReminder(String details,boolean speak){
        stopReminderVoice();
        if(reminderDialog!=null) reminderDialog.dismiss();
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("用药时间到了")
            .setMessage(details).setPositiveButton("我知道了",null)
            .setNeutralButton("再播报一次",null).create();
        reminderDialog=dialog;
        dialog.setOnDismissListener(d->{
            if(reminderDialog!=dialog) return;
            reminderDialog=null;
            stopReminderVoice();
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->playReminderVoice());
        if(speak) playReminderVoice();
    }

    private void playReminderVoice(){
        stopReminderVoice();
        try{
            AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            reminderVoice=MediaPlayer.create(this,R.raw.medication_reminder,attributes,0);
            if(reminderVoice==null){Toast.makeText(this,"语音暂时无法播放",Toast.LENGTH_SHORT).show();return;}
            reminderVoice.setOnCompletionListener(player->{if(reminderVoice==player) stopReminderVoice();});
            reminderVoice.setOnErrorListener((player,what,extra)->{
                if(reminderVoice==player) stopReminderVoice();
                Toast.makeText(this,"语音暂时无法播放",Toast.LENGTH_SHORT).show();
                return true;
            });
            reminderVoice.start();
        }catch(RuntimeException failure){
            stopReminderVoice();
            Toast.makeText(this,"语音暂时无法播放",Toast.LENGTH_SHORT).show();
        }
    }

    private void stopReminderVoice(){
        if(reminderVoice==null) return;
        reminderVoice.release();
        reminderVoice=null;
    }
    @Override protected void onDestroy() {
        if(reminderDialog!=null) reminderDialog.dismiss();
        stopReminderVoice();
        worker.shutdownNow();
        if (recognizer!=null) recognizer.destroy();
        super.onDestroy();
    }
    private JSONArray load(String key) {
        try { return new JSONArray(prefs.getString(key,"[]")); }
        catch (JSONException failure) { return new JSONArray(); }
    }
    private void save(String key, JSONArray values) {
        prefs.edit().putString(key, values.toString()).apply();
    }
    private static JSONObject obj(Object... entries) {
        JSONObject value=new JSONObject();
        try {
            for (int i=0;i<entries.length;i+=2) value.put((String)entries[i],entries[i+1]);
        } catch (JSONException failure) { throw new IllegalArgumentException(failure); }
        return value;
    }

    private void render() {
        boolean wide=getResources().getConfiguration().screenWidthDp>=760;
        LinearLayout root=layout(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        LinearLayout nav=layout(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xff163d33);
        nav.setPadding(dp(12),dp(14),dp(12),dp(12));
        if (wide) {
            root.addView(nav,new LinearLayout.LayoutParams(dp(200),-1));
            text(nav,"智能药箱",26,Color.WHITE);
            text(nav,"平板端",15,0xffb6d6c6);
        } else {
            HorizontalScrollView horizontal=new HorizontalScrollView(this);
            horizontal.setFillViewport(true);
            horizontal.addView(nav);
            root.addView(horizontal);
        }
        for (int i=0;i<PAGES.length;i++) {
            final int index=i;
            TextView item=text(nav,PAGES[i],16,Color.WHITE);
            item.setPadding(dp(14),dp(12),dp(14),dp(12));
            item.setBackground(shape(i==tab?0xff36745f:0xff163d33,12));
            item.setOnClickListener(v-> select(index));
            item.setFocusable(true);
        }
        ScrollView scroll=new ScrollView(this);
        root.addView(scroll,wide?new LinearLayout.LayoutParams(0,-1,1):new LinearLayout.LayoutParams(-1,0,1));
        page=layout(LinearLayout.VERTICAL);
        page.setPadding(dp(24),dp(18),dp(24),dp(24));
        scroll.addView(page);
        TextView title=text(page,PAGES[tab],32,INK);
        title.setTypeface(null,Typeface.BOLD);
        feedback=text(page,notice,15,MUTED);
        feedback.setVisibility(notice.isEmpty()?View.GONE:View.VISIBLE);
        wideLayout=wide;
        switch(tab) {
            case 0: today(); break;
            case 1: planning(); break;
            case 2: history(); break;
            case 3: mood(); break;
            case 4: assistant(); break;
            case 5: devices(); break;
        }
        setContentView(root);
    }
    private void select(int index) { if(index!=3) moodPreview=false; tab=index; notice=""; render(); }
    private void message(String value) {
        notice=value;
        if (feedback!=null) { feedback.setText(value); feedback.setVisibility(View.VISIBLE); }
    }
    private void today() {
        LinearLayout[] columns=sections();
        LinearLayout hero=card(columns[0],null);
        hero.setBackground(shape(0xff196655,24));
        text(hero,"今日用药",20,Color.WHITE);
        text(hero,LocalDate.now().toString(),34,Color.WHITE).setTypeface(null,Typeface.BOLD);
        text(hero,"计划 " + plans.length()+" 项  ·  设备 "+(token.isEmpty()?"未连接":prefs.getString("device","未绑定")),16,0xffddf1e8);
        LinearLayout list=card(columns[1],"每日安排");
        if (plans.length()==0) text(list,"添加计划后，这里会显示用药时间。",17,MUTED);
        for (int i=0;i<plans.length();i++) {
            JSONObject plan=plans.optJSONObject(i);
            if (plan!=null) text(list,planText(plan),17,INK);
        }
        button(list,"查看用药计划",()->select(1));
    }

    private void planning() {
        LinearLayout local=card(page,"平板提醒");
        text(local,"每日按平板时间提醒。硬件自动出药由已确认接收计划的设备执行。",16,MUTED);
        button(local,"添加每日计划",this::editPlan);
        for (int i=0;i<plans.length();i++) {
            JSONObject plan=plans.optJSONObject(i);
            if (plan==null) continue;
            text(local,planText(plan),18,INK);
            button(local,"删除 "+plan.optString("time")+" 的计划",()->new AlertDialog.Builder(this)
                .setTitle("删除这项平板计划？").setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{
                    for(int j=0;j<plans.length();j++) if(plan.optString("id").equals(plans.optJSONObject(j).optString("id"))) { plans.remove(j); break; }
                    savePlans(); render();
                }).show());
        }
        LinearLayout remote=card(page,"远程计划与自动出药");
        button(remote,"拉取远程计划",()->run(api->api.get(devicePath()+"/plans"),this::applyPlans));
        button(remote,"同步平板计划到药箱",()->new AlertDialog.Builder(this)
            .setTitle("确认发送计划")
            .setMessage("会提交当前平板计划。设备支持并回执对应版本后，计划才会在药箱生效。")
            .setNegativeButton("取消",null).setPositiveButton("同步",(d,w)->{
                String revision=prefs.getString(revisionKey(),"");
                if (revision.isEmpty()) { message("请先拉取此设备的远程计划。"); return; }
                JSONObject body=obj("baseRevision",revision,"timezone",prefs.getString("planTimezone",ZoneId.systemDefault().getId()),"plans",plans);
                run(api->api.post(devicePath()+"/plans",body),this::applyPlans);
            }).show());
    }
    private String planText(JSONObject p) {
        return p.optString("time")+"   "+p.optString("name")+"  ·  "+p.optString("dose")
            +"  ·  "+p.optInt("bay")+" 号格"+(p.optBoolean("autoDispense")?"  ·  自动出药":"");
    }
    private void editPlan() {
        LinearLayout form=layout(LinearLayout.VERTICAL);
        form.setPadding(dp(20),0,dp(20),0);
        EditText time=field(form,"时间 HH:mm","08:00",1);
        EditText name=field(form,"药品","",1);
        EditText dose=field(form,"计划剂量说明","",1);
        EditText bay=field(form,"药格 1–7","1",2);
        CheckBox automatic=new CheckBox(this); automatic.setText("提交给设备的计划允许自动出药"); form.addView(automatic);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("添加每日计划").setView(form)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            String hour=value(time);
            int slot;
            try {
                if (!hour.matches("[0-9]{2}:[0-9]{2}")) throw new IllegalArgumentException();
                LocalTime.parse(hour);
                slot=Integer.parseInt(value(bay));
                if(slot<1 || slot>7) throw new IllegalArgumentException();
            } catch (RuntimeException invalid) { time.setError("请输入有效时间和 1–7 号药格"); return; }
            if(value(name).isEmpty() || value(dose).isEmpty()) { name.setError("请填写药品和剂量说明"); return; }
            for(int i=0;i<plans.length();i++){
                JSONObject p=plans.optJSONObject(i);
                if(hour.equals(p.optString("time")) && slot==p.optInt("bay")){
                    bay.setError("该时间已有相同药格的计划"); return;
                }
            }
            plans.put(obj("id",UUID.randomUUID().toString(),"time",hour,"name",value(name),"dose",value(dose),
                "bay",slot,"enabled",true,"autoDispense",automatic.isChecked()));
            savePlans(); dialog.dismiss(); render();
        }));
        dialog.show();
    }
    private void savePlans() { save("plans",plans); ReminderReceiver.schedule(this); }
    private String syncScope(){return prefs.getString("base","")+"|"+prefs.getString("device","");}
    private String revisionKey(){ return "revision:"+syncScope(); }
    private void applyPlans(JSONObject payload) throws Exception {
        JSONArray received=payload.getJSONArray("plans");
        String revision=payload.getString("revision");
        for(int i=0;i<received.length();i++) {
            JSONObject p=received.getJSONObject(i);
            LocalTime.parse(p.getString("time"));
            if(p.getInt("bay")<1 || p.getInt("bay")>7 || p.getString("id").isEmpty()) throw new JSONException("计划药格或编号不正确");
            p.getString("name"); p.getString("dose"); p.getBoolean("enabled"); p.getBoolean("autoDispense");
        }
        String zone=payload.optString("timezone",prefs.getString("planTimezone",ZoneId.systemDefault().getId()));
        ZoneId.of(zone);
        if(revision.trim().isEmpty()) throw new JSONException("服务器未提供计划版本");
        if(!prefs.edit().putString(revisionKey(),revision).putString("planTimezone",zone)
                .putString("plans",received.toString()).commit()) throw new java.io.IOException("平板计划未保存");
        plans=received;
        ReminderReceiver.schedule(this);
        boolean firmwareApplied=revision.equals(payload.optString("appliedRevision"));
        notice=firmwareApplied?"药箱固件已回执当前计划。":"计划已保存到平板，等待药箱固件回执。";
        render();
        if(payload.optBoolean("tabletSync") && !revision.equals(payload.optString("tabletRevision"))){
            String path=devicePath();
            run(api->api.post(path+"/plans/tablet-receipt",obj("revision",revision)), response->{
                if(!revision.equals(response.optString("tabletRevision"))) throw new JSONException("服务端未确认该平板版本");
                message("平板接收回执已送达。"+(firmwareApplied?"药箱固件已回执。":"等待药箱固件回执。"));
            });
        }
    }

    private void uploadManualRecords() {
        String path=devicePath();
        String queueKey="manual-outbox:"+syncScope();
        JSONArray pending=load(queueKey);
        if(pending.length()==0){message("没有待上传的人工服药记录。");return;}
        JSONArray batch=new JSONArray();
        for(int i=0;i<Math.min(100,pending.length());i++)batch.put(pending.optJSONObject(i));
        run(api->api.post(path+"/events/manual",obj("items",batch)), result->{
            if(result.getInt("accepted")!=batch.length()) throw new JSONException("服务端未确认完整批次");
            Set<String> acknowledged=new HashSet<>();
            for(int i=0;i<batch.length();i++) acknowledged.add(batch.getJSONObject(i).getString("id"));
            JSONArray remaining=new JSONArray(), current=load(queueKey);
            for(int i=0;i<current.length();i++){
                JSONObject row=current.getJSONObject(i);
                if(!acknowledged.contains(row.getString("id")))remaining.put(row);
            }
            save(queueKey,remaining);
            message("已上传 "+batch.length()+" 条人工确认，剩余 "+remaining.length()+" 条。");
        });
    }
    private void history() {
        LinearLayout records=card(page,"服药记录");
        button(records,"同步设备记录",()->run(api->api.get(devicePath()+"/events?days=30"),data->{
            takes=merge(takes,data.getJSONArray("items")); save("takes",takes); render();
        }));
        if(!token.isEmpty()) button(records,"上传人工服药记录",this::uploadManualRecords);
        button(records,"手动确认一项服药",()->{
            if(plans.length()==0){message("请先添加用药计划。");return;}
            String[] choices=new String[plans.length()];
            for(int i=0;i<choices.length;i++) choices[i]=planText(plans.optJSONObject(i));
            new AlertDialog.Builder(this).setTitle("选择已服用的计划").setItems(choices,(d,i)->{
                JSONObject p=plans.optJSONObject(i);
                JSONObject entry=obj("id",UUID.randomUUID().toString(),"at",Instant.now().toString(),"name",p.optString("name"),
                    "type","taken","source","manual","planId",p.optString("id"));
                takes.put(entry);
                if(!token.isEmpty()){
                    String queueKey="manual-outbox:"+syncScope();
                    JSONArray pending=load(queueKey);
                    pending.put(entry);
                    save(queueKey,pending);
                }
                save("takes",takes); render();
            }).show();
        });
        recent(records,takes,r->r.optString("at")+"  "+r.optString("name")+"  "+r.optString("type")
            +(r.optString("source").equals("manual")?" · 人工确认":" · 设备"));
        LinearLayout chart=card(page,"近 7 天已服药记录");
        int[] counts=new int[7];
        LocalDate today=LocalDate.now();
        for(int i=0;i<takes.length();i++){
            JSONObject r=takes.optJSONObject(i);
            if(r==null || !"taken".equals(r.optString("type"))) continue;
            try {
                long age=java.time.temporal.ChronoUnit.DAYS.between(Instant.parse(r.getString("at")).atZone(ZoneId.systemDefault()).toLocalDate(),today);
                if(age>=0 && age<7) counts[6-(int)age]++;
            } catch(Exception ignored){}
        }
        int max=1; for(int n:counts) max=Math.max(max,n);
        for(int i=0;i<7;i++) {
            text(chart,today.minusDays(6-i)+"   "+counts[i]+" 条",14,MUTED);
            ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(max); bar.setProgress(counts[i]); chart.addView(bar,new LinearLayout.LayoutParams(-1,dp(9)));
        }
        LinearLayout baseline=card(page,"血氧与基线趋势");
        button(baseline,"录入外接血氧仪读数",this::enterSpo2);
        button(baseline,"同步传感器历史",()->run(api->api.get(devicePath()+"/samples?days=30"),data->{
            samples=merge(samples,data.getJSONArray("items")); save("samples",samples); render();
        }));
        button(baseline,"读取 7 天与 28 天基线",()->run(api->api.get(devicePath()+"/trends?metric=spo2&days=7&baselineDays=28"),data->{trend=data;render();}));
        if(trend.has("currentMean")) {
            text(baseline,"近 7 天 "+metric(trend,"currentMean")+"  ·  前 28 天基线 "+metric(trend,"baselineMean"),17,INK);
            JSONArray points=trend.optJSONArray("points");
            if(points!=null && points.length()>0) baseline.addView(new TrendLine(points),new LinearLayout.LayoutParams(-1,dp(120)));
        }
        recent(baseline,samples,r->r.optString("at")+"  "+r.optString("metric")+"  "+r.optString("value")+" "+r.optString("unit"));
    }
    private String metric(JSONObject stats,String key) {
        return stats.isNull(key)?"暂无数据":stats.optString(key)+"%";
    }
    private class TrendLine extends View {
        private final JSONArray values;
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        TrendLine(JSONArray points){super(MainActivity.this);values=points;setContentDescription("血氧趋势折线，详细数值见历史记录");}
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float top=dp(10), bottom=getHeight()-dp(12), width=getWidth()-dp(18);
            paint.setColor(0xffd0dfd6); paint.setStrokeWidth(dp(1));
            for(int i=0;i<=4;i++){
                float y=top+(bottom-top)*i/4;canvas.drawLine(dp(9),y,getWidth()-dp(9),y,paint);
            }
            double min=100,max=0;
            for(int i=0;i<values.length();i++){
                JSONObject point=values.optJSONObject(i);
                if(point==null) continue;
                double v=point.optDouble("value",Double.NaN);
                if(!Double.isNaN(v)){min=Math.min(min,v);max=Math.max(max,v);}
            }
            double floor=Math.max(0,min-2), range=Math.max(4,Math.min(100,max+2)-floor);
            float lastX=0,lastY=0; boolean previous=false;
            paint.setColor(GREEN);paint.setStrokeWidth(dp(2));
            for(int i=0;i<values.length();i++){
                JSONObject point=values.optJSONObject(i);
                double v=point==null?Double.NaN:point.optDouble("value",Double.NaN);
                if(Double.isNaN(v)){previous=false;continue;}
                float x=dp(9)+width*i/Math.max(values.length()-1,1);
                float y=bottom-(float)((v-floor)/range)*(bottom-top);
                if(previous)canvas.drawLine(lastX,lastY,x,y,paint);
                canvas.drawCircle(x,y,dp(3),paint);lastX=x;lastY=y;previous=true;
            }
        }
    }
    private void enterSpo2() {
        EditText number=new EditText(this); number.setHint("血氧仪读数（%）"); number.setInputType(2);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("记录血氧").setView(number)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            int reading;
            try {reading=Integer.parseInt(value(number)); if(reading<0 || reading>100) throw new NumberFormatException();}
            catch(NumberFormatException failure){number.setError("请输入 0 至 100 的整数");return;}
            samples.put(obj("id",UUID.randomUUID().toString(),"at",Instant.now().toString(),"metric","spo2","value",reading,"unit","%","source","manual"));
            save("samples",samples);dialog.dismiss();render();
        }));
        dialog.show();
    }
    private void mood() {
        LinearLayout[] columns=sections();
        LocalDate today=LocalDate.now();
        ZoneId zone=ZoneId.systemDefault();
        MoodTrend trend=MoodTrend.evaluate(moodPreview?sampleMoods(today,zone):moods,today,zone);
        LinearLayout preview=card(columns[0],moodPreview?"示例数据预览":"周报演示");
        if(moodPreview) text(preview,"当前展示 35 天的虚构自评。退出后回到真实记录。",16,MUTED);
        button(preview,moodPreview?"退出示例预览":"查看 35 天示例数据",()->{
            moodPreview=!moodPreview;
            notice="";
            render();
        });
        if(!moodPreview) renderMoodEntry(columns[0],today,zone,trend);
        renderMoodSummary(columns,today,zone,trend);
    }

    private JSONArray sampleMoods(LocalDate today, ZoneId zone){
        int[] recent={4,4,3,3,2,2,1};
        JSONArray samples=new JSONArray();
        for(int days=34;days>=0;days--){
            int score=days<7?recent[6-days]:days%8==0?3:days%7==0?5:4;
            samples.put(obj("at",today.minusDays(days).atTime(12,0).atZone(zone).toInstant().toString(),"score",score));
        }
        return samples;
    }

    private void renderMoodEntry(LinearLayout column, LocalDate today, ZoneId zone, MoodTrend trend){
        LinearLayout entry=card(column,"今日心情");
        text(entry,"回想今天整体感受，选一个分数。当天可以修改，周报只计一次。",16,MUTED);
        String[] labels={"很不好","不太好","一般","还不错","很好"};
        for(int i=0;i<labels.length;i++){
            int score=i+1;
            String label=labels[i];
            String marker=trend.scores[6]==score?" · 今日已选":"";
            button(entry,score+"   "+label+marker,()->recordMood(today,zone,score,label));
        }
        List<String> archived=new ArrayList<>();
        for(int i=moods.length()-1;i>=0 && archived.size()<7;i--){
            JSONObject old=moods.optJSONObject(i);
            if(old==null || old.has("score")) continue;
            LocalDate day=MoodTrend.day(old,zone);
            if(day!=null) archived.add(day+"  "+old.optString("mood"));
        }
        if(!archived.isEmpty()) {
            LinearLayout past=card(column,"早期文字记录");
            for(String line:archived) text(past,line,15,MUTED);
        }
    }

    private void renderMoodSummary(LinearLayout[] columns,LocalDate today,ZoneId zone,MoodTrend trend){
        LinearLayout notices=card(columns[0],moodPreview?"示例分级结果":"关注分级");
        int color=trend.level==MoodTrend.Level.CONTACT?0xff964a33:trend.level==MoodTrend.Level.WATCH?0xff875800:GREEN;
        text(notices,trend.level.title,22,color).setTypeface(null,Typeface.BOLD);
        text(notices,trend.reason,16,MUTED);
        LinearLayout evidence=card(columns[0],"分级依据");
        text(evidence,"连续低分  "+trend.lowStreak+" 天",18,INK);
        text(evidence,"自评 1–2 分计入，漏记会中断连续天数。",14,MUTED);
        text(evidence,trend.comparable?(trend.drop?"较个人基线下降至少 1 分":"较个人基线未下降 1 分"):"本周与基线样本暂不足",18,INK);
        text(evidence,"基线来自本周之前 28 天，不含本周。",14,MUTED);
        if(!moodPreview) button(notices,"检查服务端提醒",()->pullAlerts(true));

        LinearLayout week=card(columns[1],"心情趋势与个人基线");
        text(week,"评分 1–5 分   ·   每天取最后一次自评",14,MUTED);
        LinearLayout metrics=layout(LinearLayout.HORIZONTAL);
        week.addView(metrics,new LinearLayout.LayoutParams(-1,-2));
        moodMetric(metrics,"本周中位数",trend.display(trend.recentMedian),GREEN);
        moodMetric(metrics,"个人基线",trend.display(trend.baselineMedian),INK);
        double delta=trend.recentMedian-trend.baselineMedian;
        String change=trend.comparable?(delta==0?"0.0":String.format(Locale.ROOT,"%+.1f",delta)):"—";
        moodMetric(metrics,"较基线变化",change,trend.drop?0xff964a33:INK);
        if(trend.recentDays+trend.baselineDays>0){
            week.addView(new MoodChart(this,trend,today),new LinearLayout.LayoutParams(-1,dp(190)));
            text(week,"左侧 28 天基线窗口   ·   浅底为近 7 天   ·   虚线为基线中位数",13,MUTED);
        }else{
            text(week,"记录第一次心情后，这里会出现趋势。",15,MUTED);
        }
        text(week,"记录覆盖率",16,INK).setTypeface(null,Typeface.BOLD);
        moodCoverage(week,"近 7 天",trend.recentDays,7);
        moodCoverage(week,"基线窗口",trend.baselineDays,28);
        if(moodPreview){
            text(week,"示例周报仅供演示，无需联网。",15,MUTED);
            return;
        }
        text(week,"根据主动自评总结变化，供个人回顾。",15,MUTED);
        button(week,"生成服务端周报",()->{
            if(trend.recentDays==0){message("请先保存至少一条 1–5 分心情记录。");return;}
            new AlertDialog.Builder(this).setTitle("发送本周自评与趋势摘要？")
                .setNegativeButton("取消",null).setPositiveButton("发送",(d,w)->run(api->api.post("/v1/mood/weekly",
                    obj("deviceId",device(),"timezone",zone.getId(),"days",7,"entries",trend.exportEntries(today),
                        "trend",obj("method","daily-median-v1","level",trend.level.name(),
                            "recentDays",trend.recentDays,"baselineDays",trend.baselineDays,
                            "recentMedian",trend.jsonNumber(trend.recentMedian),"baselineMedian",trend.jsonNumber(trend.baselineMedian)))),
                    data->{report=data;render();})).show();
        });
        if(report.has("summary")) {
            if("statistics".equals(report.optString("source"))) text(week,"统计摘要",15,MUTED);
            text(week,report.optString("summary"),17,INK);
        }
    }
    private void moodMetric(LinearLayout row,String label,String value,int color){
        LinearLayout tile=layout(LinearLayout.VERTICAL);
        tile.setPadding(dp(8),dp(8),dp(8),dp(8));
        tile.setBackground(shape(0xffedf4f0,12));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(0,-1,1);
        params.setMarginEnd(dp(5));
        row.addView(tile,params);
        text(tile,label,13,MUTED);
        text(tile,value,24,color).setTypeface(null,Typeface.BOLD);
    }

    private void moodCoverage(LinearLayout target,String name,int count,int total){
        text(target,name+"   "+count+"/"+total+" 天",14,MUTED);
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(total);
        bar.setProgress(count);
        bar.setContentDescription(name+"已记录 "+count+" 天，总计 "+total+" 天");
        target.addView(bar,new LinearLayout.LayoutParams(-1,dp(8)));
    }
    private void recordMood(LocalDate day,ZoneId zone,int score,String label) {
        if(!day.equals(LocalDate.now(zone))) { render(); return; }
        for(int i=moods.length()-1;i>=0;i--){
            JSONObject row=moods.optJSONObject(i);
            if(row!=null && row.has("score") && day.equals(MoodTrend.day(row,zone))) moods.remove(i);
        }
        moods.put(obj("id",UUID.randomUUID().toString(),"at",Instant.now().toString(),
            "mood",label,"score",score,"source","self"));
        save("moods",moods);
        report=new JSONObject();
        MoodTrend current=MoodTrend.evaluate(moods,day,zone);
        String prior=prefs.getString("localMoodNotice:"+current.level.name(),"");
        if(current.level==MoodTrend.Level.WATCH || current.level==MoodTrend.Level.CONTACT) {
            String key=day+":"+current.level.name();
            if(!prior.equals(key) && (Build.VERSION.SDK_INT<33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)){
                ReminderReceiver.notify(this,"local-mood","心情趋势","心情趋势有更新","打开 App 查看自评周报。",104);
                prefs.edit().putString("localMoodNotice:"+current.level.name(),key).apply();
            }
        }
        notice="今日心情已保存。";
        render();
    }
    private void pullAlerts(boolean showDetails) {
        if (prefs.getString("device","").isEmpty()) { message("请先绑定设备。"); return; }
        run(api->api.get(devicePath()+"/alerts"),data->{
            JSONArray items=data.getJSONArray("items");
            int fresh=AlertSync.deliver(this,device(),items);
            if(fresh>0 || tab==3) message(fresh+" 条新提醒。");
            if(showDetails && tab==3 && getWindow().getDecorView().hasWindowFocus()){
                new AlertDialog.Builder(this).setTitle("分级提醒").setMessage(alertsText(items)).setPositiveButton("关闭",null).show();
            }
        });
    }
    private String alertsText(JSONArray items) {
        StringBuilder text=new StringBuilder();
        for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);
            if(row!=null) text.append(row.optString("level")).append("  ").append(row.optString("message")).append('\n');
        }
        return text.length()==0?"暂无记录。":text.toString();
    }

    private void assistant() {
        LinearLayout voice=card(page,"语音与问答");
        question=field(voice,"输入文字，或使用平板麦克风",spoken,1);
        button(voice,"语音转文字",this::startSpeech);
        button(voice,"发送给助手",()->{
            spoken=value(question); if(spoken.isEmpty()){message("请输入文字。");return;}
            String prompt=spoken;
            run(api->api.post("/v1/chat",obj("deviceId",device(),"text",prompt)),data->{answer=data.getString("reply");render();});
        });
        if(!answer.isEmpty()) text(voice,answer,18,INK);
        LinearLayout camera=card(page,"图像转文字");
        text(camera,"拍摄文字或从相册选图，确认后发送到 OCR 服务。",16,MUTED);
        button(camera,"拍照识字",this::capture);
        button(camera,"从相册选图",this::selectPhoto);
        if(!ocr.isEmpty()) text(camera,ocr,18,INK).setTextIsSelectable(true);
    }
    private void startSpeech() {
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},1);return;
        }
        if(!SpeechRecognizer.isRecognitionAvailable(this)){message("平板没有可用的系统语音识别服务。");return;}
        if(recognizer!=null) recognizer.destroy();
        recognizer=SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener(){
            public void onReadyForSpeech(Bundle b){message("请说话");}
            public void onBeginningOfSpeech(){}
            public void onRmsChanged(float v){}
            public void onBufferReceived(byte[] b){}
            public void onEndOfSpeech(){message("正在识别");}
            public void onError(int code){message("语音识别失败（"+code+"）");}
            public void onPartialResults(Bundle b){}
            public void onEvent(int e,Bundle b){}
            public void onResults(Bundle b){
                ArrayList<String> texts=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if(texts!=null && !texts.isEmpty()){spoken=texts.get(0); if(tab==4) question.setText(spoken);message("语音已转为文字。");}
            }
        });
        recognizer.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"zh-CN"));
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==1 && results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED) startSpeech();
    }
    private void capture(){
        File photo=CaptureProvider.image(this);
        if(photo.exists()) photo.delete();
        Uri uri=Uri.parse("content://"+getPackageName()+".capture/photo");
        Intent intent=new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT,uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri("OCR",uri));
        try{startActivityForResult(intent,OCR_CAMERA);}catch(ActivityNotFoundException missing){message("平板没有可用的相机应用。");}
    }
    private void selectPhoto(){
        if(Build.VERSION.SDK_INT>=33){
            try{
                startActivityForResult(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"),OCR_GALLERY);
                return;
            }catch(ActivityNotFoundException ignored){ }
        }
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*");
        try{startActivityForResult(picker,OCR_GALLERY);}
        catch(ActivityNotFoundException missing){message("平板没有可用的图片选择器。");}
    }

    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==OCR_CAMERA){
            File photo=CaptureProvider.image(this);
            if(result!=RESULT_OK || !photo.isFile()){photo.delete();return;}
            confirmOcr(Uri.fromFile(photo),photo);
        }else if(request==OCR_GALLERY && result==RESULT_OK){
            Uri selected=data==null?null:data.getData();
            if(selected==null || !"content".equals(selected.getScheme())){
                message("没有读取到所选图片。");return;
            }
            confirmOcr(selected,null);
        }
    }

    private void confirmOcr(Uri source,File temporaryPhoto){
        Runnable cleanup=()->{if(temporaryPhoto!=null) temporaryPhoto.delete();};
        new AlertDialog.Builder(this).setTitle("识别这张图片？")
            .setMessage("确认后，所选图片会发送到已配置的 OCR 后端。")
            .setNegativeButton("取消",(d,w)->cleanup.run()).setOnCancelListener(d->cleanup.run())
            .setPositiveButton("识别",(d,w)->{
                if(busy>0 || token.isEmpty()){cleanup.run();message("请先连接药箱，或等待当前请求完成。");return;}
                run(api->{
                    Bitmap bitmap=null;
                    try{
                        bitmap=loadOcrBitmap(source);
                        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
                        if(!bitmap.compress(Bitmap.CompressFormat.JPEG,82,bytes)) throw new java.io.IOException("图片编码失败");
                        String encoded=android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP);
                        return api.post("/v1/ocr",obj("contentType","image/jpeg","imageBase64",encoded));
                    }finally{
                        if(bitmap!=null) bitmap.recycle();
                        cleanup.run();
                    }
                },response->{
                    ocr=response.getString("text");
                    notice=ocr.isEmpty()?"没有识别到文字，请换一张更清晰的图片。":"文字识别完成。";
                    render();
                });
            }).show();
    }

    private Bitmap loadOcrBitmap(Uri source) throws java.io.IOException {
        if(Build.VERSION.SDK_INT>=28){
            ImageDecoder.Source input=ImageDecoder.createSource(getContentResolver(),source);
            return ImageDecoder.decodeBitmap(input,(decoder,info,unused)->{
                int width=info.getSize().getWidth(),height=info.getSize().getHeight();
                double scale=Math.min(1,1600.0/Math.max(width,height));
                decoder.setTargetSize(Math.max(1,(int)(width*scale)),Math.max(1,(int)(height*scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
        }
        BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
        try(InputStream input=openOcrImage(source)){BitmapFactory.decodeStream(input,null,options);}
        int length=Math.max(options.outWidth,options.outHeight);
        if(length<=0) throw new java.io.IOException("图片无法读取");
        options.inSampleSize=1;
        while(length/options.inSampleSize>1600) options.inSampleSize*=2;
        options.inJustDecodeBounds=false;
        Bitmap bitmap;
        try(InputStream input=openOcrImage(source)){bitmap=BitmapFactory.decodeStream(input,null,options);}
        if(bitmap==null) throw new java.io.IOException("图片无法读取");
        return rotateOcrPhoto(source,bitmap);
    }

    private InputStream openOcrImage(Uri source) throws java.io.IOException {
        InputStream input=getContentResolver().openInputStream(source);
        if(input==null) throw new java.io.IOException("所选图片无法读取");
        return input;
    }

    private Bitmap rotateOcrPhoto(Uri source, Bitmap bitmap) {
        Matrix transform=new Matrix();
        int orientation;
        try(InputStream input=openOcrImage(source)){
            orientation=new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
        }catch(java.io.IOException invalid){
            return bitmap;
        }
        switch(orientation){
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1,1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1,-1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: transform.setRotate(90);transform.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: transform.setRotate(-90);transform.postScale(-1,1);break;
            case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(-90); break;
            default: return bitmap;
        }
        Bitmap rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),transform,true);
        if(rotated!=bitmap) bitmap.recycle();
        return rotated;
    }
    private void useConnection(Connection connection) {
        String prior=prefs.getString("device","");
        boolean changed=!prior.isEmpty() && (!prior.equals(connection.device)
            || !prefs.getString("base","").equals(connection.address));
        android.content.SharedPreferences.Editor update=prefs.edit().putString("base",connection.address)
            .putString("device",connection.device);
        if(changed){
            AlertSync.disable(this);
            update.remove("takes").remove("samples");
            takes=new JSONArray();samples=new JSONArray();trend=new JSONObject();report=new JSONObject();
        }
        update.apply();
        token=connection.token;
    }

    private void devices() {
        LinearLayout cloud=card(page,"连接药箱");
        if(token.isEmpty()){
            boolean predefined=!BuildConfig.DEFAULT_SERVER_URL.isEmpty();
            EditText code=field(cloud,predefined?"安装码":"管理员给的完整安装链接","",1);
            code.setSaveEnabled(false);
            button(cloud,"连接药箱",()->{
                try {
                    Connection.Setup setup=Connection.prepare(this,value(code),BuildConfig.DEFAULT_SERVER_URL,"tablet");
                    start(setup.address,"",api->api.post("/v1/activate",setup.body),data->{
                        useConnection(Connection.activate(this,setup,data));
                        tab=0;notice="药箱已连接。";render();
                        if(plans.length()==0) run(api->api.get(devicePath()+"/plans"),this::applyPlans);
                    });
                }catch(Exception invalid){message(invalid.getMessage());}
            });
        }else{
            text(cloud,"已绑定  "+prefs.getString("device",""),17,INK);
            button(cloud,"查询设备状态",()->run(api->api.get(devicePath()+"/status"),data->{
                notice="在线："+data.getBoolean("online")+"  ·  配网状态："+data.optString("provisioningState");
                render();
            }));
            button(cloud,AlertSync.enabled(this)?"关闭后台提醒检查":"开启后台提醒检查",()->{
                if(AlertSync.enabled(this)){AlertSync.disable(this);notice="已关闭后台提醒检查。";render();return;}
                try {AlertSync.enable(this,token);notice="已启用后台提醒检查。";render();}
                catch(Exception error){message(error.getMessage());}
            });
            button(cloud,"解除本机连接",()->new AlertDialog.Builder(this).setTitle("解除本机连接？")
                .setMessage("再次连接需要向管理员领取安装码。平板本地提醒仍按已保存的计划运行。")
                .setNegativeButton("取消",null).setPositiveButton("解除",(d,w)->{
                    Connection.clear(this);
                    AlertSync.disable(this);
                    token="";
                    notice="本机连接已解除。";
                    render();
                }).show());
        }
        button(cloud,"打开系统 Wi-Fi 设置",()->startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)));
        LinearLayout lab=card(page,"RainMaker 空箱联调");
        text(lab,"使用已绑定 BOX-3 的 RainMaker 账号检查在线、药格和提醒开关。",16,MUTED);
        button(lab,"打开联调面板",()->startActivity(new Intent(this,RainMakerActivity.class)));
    }

    private String device() {
        String id=prefs.getString("device","");
        if(id.isEmpty()) throw new IllegalStateException("请先在设备页绑定药箱。");
        return id;
    }
    private String devicePath(){return "/v1/devices/"+Uri.encode(device());}
    private JSONArray merge(JSONArray original,JSONArray newItems) throws JSONException {
        Map<String,JSONObject> items=new LinkedHashMap<>();
        for(int i=0;i<original.length();i++){JSONObject r=original.getJSONObject(i);items.put(r.getString("id"),r);}
        for(int i=0;i<newItems.length();i++){
            JSONObject r=newItems.getJSONObject(i);
            Instant.parse(r.getString("at"));
            items.put(r.getString("id"),r);
        }
        List<JSONObject> ordered=new ArrayList<>(items.values());
        ordered.sort(Comparator.comparing(r->Instant.parse(r.optString("at"))));
        return new JSONArray(ordered);
    }
    private interface Format {String line(JSONObject row);}
    private void recent(LinearLayout target,JSONArray rows,Format format){
        if(rows.length()==0) text(target,"暂无记录",15,MUTED);
        for(int i=rows.length()-1;i>=0 && i>=rows.length()-12;i--) {
            JSONObject row=rows.optJSONObject(i);
            if(row!=null) text(target,format.line(row),16,INK);
        }
    }
    private interface Request {JSONObject execute(Api api) throws Exception;}
    private interface Response {void accept(JSONObject data) throws Exception;}
    private void run(Request request,Response response){
        if(busy>0){message("请等待当前请求完成。");return;}
        if(token.isEmpty()){message("请先在设备页连接药箱。");return;}
        start(prefs.getString("base",""),token,request,response);
    }
    private void start(String endpoint,String session,Request request,Response response){
        if(busy>0){message("请等待当前请求完成。");return;}
        busy++; message("正在连接服务…");
        worker.execute(()->{
            try{
                JSONObject result=request.execute(new Api(endpoint,session));
                ui.post(()->{
                    busy--; if(isDestroyed()) return;
                    notice="";
                    try{response.accept(result); if(notice.isEmpty()) message("已完成");}
                    catch(Exception invalid){message("处理失败 · "+invalid.getMessage());}
                });
            }catch(Exception failure){ui.post(()->{busy--;if(!isDestroyed())message("请求失败 · "+failure.getMessage());});}
        });
    }

    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private LinearLayout layout(int orientation){LinearLayout g=new LinearLayout(this);g.setOrientation(orientation);return g;}
    private LinearLayout[] sections() {
        if(!wideLayout) return new LinearLayout[]{page,page};
        LinearLayout row=layout(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        page.addView(row,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout left=layout(LinearLayout.VERTICAL), right=layout(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams first=new LinearLayout.LayoutParams(0,-2,1);
        first.rightMargin=dp(16);
        row.addView(left,first);
        row.addView(right,new LinearLayout.LayoutParams(0,-2,1));
        return new LinearLayout[]{left,right};
    }
    private LinearLayout card(LinearLayout parent,String label){
        LinearLayout card=layout(LinearLayout.VERTICAL); card.setPadding(dp(18),dp(14),dp(18),dp(14));
        card.setBackground(shape(Color.WHITE,20));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=dp(14);parent.addView(card,params);
        if(label!=null)text(card,label,21,INK).setTypeface(null,Typeface.BOLD);
        return card;
    }
    private TextView text(LinearLayout parent,String value,int size,int color){
        TextView t=new TextView(this); t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(5),0,dp(5));parent.addView(t);return t;
    }
    private EditText field(LinearLayout parent,String hint,String value,int type){
        EditText f=new EditText(this);f.setSingleLine(true);f.setInputType(type);f.setHint(hint);f.setText(value);f.setTextSize(17);parent.addView(f);return f;
    }
    private String value(EditText edit){return edit.getText().toString().trim();}
    private void button(LinearLayout parent,String value,Runnable action){
        Button b=new Button(this);b.setText(value);b.setAllCaps(false);b.setTextColor(GREEN);b.setTextSize(16);
        b.setBackground(shape(0xffe4f0e8,12));b.setMinHeight(dp(48));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);parent.addView(b,lp);
        b.setOnClickListener(v->{if(busy>0)message("请等待当前请求完成。");else action.run();});
    }
}
