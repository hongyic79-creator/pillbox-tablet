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

    private static final int OCR_CAMERA=5, OCR_GALLERY=6;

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
    private LinearLayout reminderTimingControls;
    private long visibleReminderDue;
    private final Runnable visibleReminder = () -> {
        ReminderReceiver.deliver(this, visibleReminderDue);
        ReminderReceiver.schedule(this);
    };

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

    private TextView offline;
    private android.net.ConnectivityManager network;
    private final android.net.ConnectivityManager.NetworkCallback connectionObserver=new android.net.ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(android.net.Network n){ui.post(MainActivity.this::refreshNetwork);}
        @Override public void onLost(android.net.Network n){ui.post(MainActivity.this::refreshNetwork);}
    };
    private void refreshNetwork(){
        if(offline!=null && network!=null)
            offline.setVisibility(network.getActiveNetwork()==null && tab!=IDLE ? View.VISIBLE:View.GONE);
    }
    @Override protected void onStart() {
        super.onStart();
        network=getSystemService(android.net.ConnectivityManager.class);
        if(network!=null) network.registerDefaultNetworkCallback(connectionObserver);
        refreshNetwork();
        ui.postDelayed(poll,60000);
    }
    @Override protected void onStop() {
        ui.removeCallbacks(poll);
        if(network!=null) network.unregisterNetworkCallback(connectionObserver);
        network=null;
        super.onStop();
    }
    @Override protected void onResume(){
        super.onResume();
        visibleActivity=new WeakReference<>(this);
        if(rainPage() && displayedRain!=rain.snapshot)render();
        showReminderFromNotification();
        ReminderReceiver.resume(this);
        updateReminderTimingControls();
    }

    @Override protected void onPause(){
        if(visibleActivity.get()==this) visibleActivity.clear();
        ui.removeCallbacks(visibleReminder);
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

    static void scheduleVisibleReminder(long due){
        MainActivity activity=visibleActivity.get();
        if(activity==null || activity.isFinishing()) return;
        activity.ui.removeCallbacks(activity.visibleReminder);
        activity.visibleReminderDue=due;
        if(due>0) activity.ui.postDelayed(activity.visibleReminder,Math.max(0,due-System.currentTimeMillis()));
    }

    private void updateReminderTimingControls(){
        if(reminderTimingControls!=null) reminderTimingControls.setVisibility(
            ReminderReceiver.canSchedulePrecisely(this)?View.GONE:View.VISIBLE);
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
        LinearLayout panel=layout(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);panel.setBackgroundColor(PAPER);
        panel.setPadding(dp(22),dp(34),dp(22),dp(34));
        String name=prefs.getString("nickname","");
        TextView heading=label((name.isEmpty()?"":name+"，")+"吃药时间到了！",wideLayout?32:25,INK);
        panel.addView(heading);gap(panel,18);
        panel.addView(art(R.drawable.avatar),new LinearLayout.LayoutParams(dp(112),dp(112)));
        gap(panel,22);panel.addView(label(details,22,INK));gap(panel,22);
        panel.addView(pill("再播报一次",Color.TRANSPARENT,INK,18,this::playReminderVoice));
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(panel);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(scroll).create();
        reminderDialog=dialog;
        TextView take=pill("查看取药计划",accent,contrast?Color.WHITE:INK,22,()->{dialog.dismiss();select(PICK);});
        panel.addView(take,new LinearLayout.LayoutParams(dp(wideLayout?310:230),-2));
        panel.addView(pill("关闭提醒",Color.TRANSPARENT,MUTED,18,dialog::dismiss));
        Runnable followUp=()->{
            if(dialog.isShowing()){
                heading.setText("还没确认取药哦");
                take.setText("核对用药计划");
            }
        };
        dialog.setOnDismissListener(d->{
            ui.removeCallbacks(followUp);
            if(reminderDialog!=dialog) return;
            reminderDialog=null;
            stopReminderVoice();
        });
        dialog.show();
        dialog.getWindow().setLayout(-1,-1);
        ui.postDelayed(followUp,60000);
        if(speak) playReminderVoice();
    }
    private void showAlerts(JSONArray items){
        LinearLayout panel=layout(LinearLayout.VERTICAL);
        panel.setPadding(dp(24),dp(28),dp(24),dp(28));
        panel.setBackgroundColor(PAPER);panel.setGravity(Gravity.CENTER);
        panel.addView(label("分级提醒",28,INK));gap(panel,20);
        if(items.length()>0){
            TextView warn=label("!",58,0xff97073c);warn.setBackground(shape(0xffcb8387,50));
            panel.addView(warn,new LinearLayout.LayoutParams(dp(96),dp(96)));gap(panel,20);
        }
        panel.addView(label(alertsText(items),19,INK));gap(panel,26);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(panel);
        AlertDialog d=new AlertDialog.Builder(this).setView(scroll).create();
        panel.addView(pill("我知道了",accent,contrast?Color.WHITE:INK,19,d::dismiss));
        d.show();d.getWindow().setLayout(-1,-1);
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

    private int INK, GREEN, MUTED, PAPER, accent, actionBlue;
    private float scale;
    private boolean contrast;
    private static final int SETTINGS=6, DISPLAY=7, BOX=8, IDLE=9, PICK=10, MEASURE=11, PRIVACY=12;
    private static final String[] PAGES={"首页","用药计划","近期服药记录","健康报告","和康康聊一聊","连接家庭网络",
        "设置","显示设置","药箱信息","待机","您需要取什么药品？","测量与趋势","隐私与拍摄说明"};
    private void palette(){
        int mode=prefs.getInt("palette",0);
        contrast=mode==1;
        scale=new float[]{1f,1.15f,1.3f}[prefs.getInt("font",0)];
        INK=contrast?0xff081534:0xff24315b;
        GREEN=contrast?INK:0xff34567d;
        MUTED=contrast?INK:0xff536381;
        PAPER=contrast?Color.WHITE:mode==2?0xfffbefd4:0xfff5f2e9;
        accent=contrast?INK:0xff6bb7cc;
        actionBlue=contrast?INK:0xff7898c5;
    }
    private LinearLayout row(LinearLayout parent){
        LinearLayout r=layout(LinearLayout.HORIZONTAL);
        r.setBaselineAligned(false);
        r.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(r,new LinearLayout.LayoutParams(-1,-2));
        return r;
    }
    private LinearLayout.LayoutParams weight(int height,float width,int margin){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,height,width);
        lp.setMarginStart(dp(margin));
        return lp;
    }
    private TextView label(String title,int size,int color){
        TextView t=new TextView(this);
        t.setText(title);t.setTextSize(size*scale);t.setTextColor(color);
        t.setTypeface(null,Typeface.BOLD);t.setGravity(Gravity.CENTER);
        return t;
    }
    private void tap(View view,Runnable action){
        view.setFocusable(true);
        view.setOnClickListener(v->action.run());
        android.content.res.ColorStateList ripple=android.content.res.ColorStateList.valueOf(0x2324315b);
        view.setForeground(new android.graphics.drawable.RippleDrawable(ripple,null,shape(Color.WHITE,20)));
    }
    private TextView pill(String title,int bg,int fg,int size,Runnable action){
        TextView t=label(title,size,fg);
        t.setPadding(dp(9),dp(10),dp(9),dp(10));
        t.setMinHeight(dp(54));t.setBackground(shape(bg,18));tap(t,action);
        return t;
    }
    private ImageView art(int id){
        ImageView image=new ImageView(this);
        image.setImageResource(id);image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return image;
    }
    private void gap(LinearLayout parent,int height){
        parent.addView(new Space(this),new LinearLayout.LayoutParams(-1,dp(height)));
    }
    private void render() {
        displayedRain=rain.snapshot;
        palette();
        int width=getResources().getConfiguration().screenWidthDp;
        wideLayout=width>=760;
        LinearLayout root=layout(LinearLayout.VERTICAL);
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        offline=pill("网络未连接　·　本地提醒照常运行　　设置 Wi-Fi",0xfff3e6bb,INK,16,()->system(android.provider.Settings.ACTION_WIFI_SETTINGS));
        offline.setVisibility(View.GONE);
        root.addView(offline);refreshNetwork();
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,-1));
        page=layout(LinearLayout.VERTICAL);
        int pad=dp(wideLayout?width/22:16);
        page.setPadding(pad,dp(wideLayout?24:14),pad,dp(22));
        scroll.addView(page,new ScrollView.LayoutParams(-1,-2));
        if(tab!=0 && tab!=IDLE){
            LinearLayout bar=row(page);
            bar.addView(pill("〈 返回",Color.TRANSPARENT,INK,18,this::back),new LinearLayout.LayoutParams(dp(100),-2));
            bar.addView(label(PAGES[tab],wideLayout?30:22,INK),weight(-2,1,0));
            if(wideLayout) bar.addView(pill("首页",Color.TRANSPARENT,INK,18,()->select(0)),new LinearLayout.LayoutParams(dp(100),-2));
        }
        feedback=text(page,notice,16,MUTED);
        feedback.setGravity(Gravity.CENTER);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(notice.isEmpty()?View.GONE:View.VISIBLE);
        switch(tab) {
            case 0: today(); break;
            case 1: planning(); break;
            case 2: history(); break;
            case 3: mood(); break;
            case 4: assistant(); break;
            case 5: devices(); break;
            case SETTINGS: settings(); break;
            case DISPLAY: displayOptions(); break;
            case BOX: inventory(); break;
            case IDLE: idle(); break;
            case PICK: medicines(); break;
            case MEASURE: measurements(); break;
            case PRIVACY: privacy(); break;
        }
        setContentView(root);
        if(Build.VERSION.SDK_INT>=33) updateBackNavigation();
    }
    private Object backAction;
    @android.annotation.TargetApi(33)
    private void updateBackNavigation(){
        if(backAction!=null) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback((android.window.OnBackInvokedCallback)backAction);
        backAction=null;
        if(tab!=0){
            android.window.OnBackInvokedCallback callback=this::back;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback);
            backAction=callback;
        }
    }
    private void back(){
        if(tab==DISPLAY||tab==PRIVACY) select(SETTINGS);
        else if(tab==0) super.onBackPressed();
        else select(0);
    }
    @Override public void onBackPressed(){back();}
    private void select(int index) {
        if(tab==4 && question!=null) spoken=value(question);
        if(index!=3) moodPreview=false;
        tab=index; notice=""; render();
    }
    private void message(String value) {
        notice=value;
        if (feedback!=null) { feedback.setText(value); feedback.setVisibility(View.VISIBLE); }
    }
    private String greeting(){
        int hour=LocalTime.now().getHour();
        String name=prefs.getString("nickname","");
        return (hour<6?"凌晨好":hour<12?"早上好":hour<18?"下午好":"晚上好")+(name.isEmpty()?"":"，"+name)+"！";
    }
    private ZoneId planZone(){return ZoneId.of(prefs.getString("planTimezone",ZoneId.systemDefault().getId()));}
    private Set<String> recordedToday(){
        Set<String> done=new HashSet<>();
        ZoneId zone=planZone();
        LocalDate today=LocalDate.now(zone);
        for(int i=0;i<takes.length();i++){
            JSONObject r=takes.optJSONObject(i);
            if(r==null||!"taken".equals(r.optString("type"))) continue;
            try{
                if(today.equals(Instant.parse(r.getString("at")).atZone(zone).toLocalDate()))
                    done.add(r.optString("planId"));
            }catch(Exception ignored){}
        }
        return done;
    }
    private List<JSONObject> daily(){
        List<JSONObject> list=new ArrayList<>();
        for(int i=0;i<plans.length();i++){
            JSONObject p=plans.optJSONObject(i);
            if(p!=null && p.optBoolean("enabled",true)) list.add(p);
        }
        list.sort(Comparator.comparing(p->p.optString("time")));
        return list;
    }
    private void today(){
        int h=getResources().getConfiguration().screenHeightDp;
        int w=getResources().getConfiguration().screenWidthDp;
        int unit=Math.max(56,Math.min(108,Math.min(w/12,(h-62)/7)));
        Set<String> times=new HashSet<>(),done=recordedToday();
        List<JSONObject> list=daily();
        for(JSONObject p:list) if(!done.contains(p.optString("id"))) times.add(p.optString("time"));
        LinearLayout top=row(page);
        int avatar=wideLayout?unit:60;
        top.addView(art(R.drawable.avatar),new LinearLayout.LayoutParams(dp(avatar),dp(avatar)));
        LinearLayout welcome=layout(LinearLayout.VERTICAL);
        top.addView(welcome,weight(-2,1,14));
        text(welcome,greeting(),wideLayout?29:22,INK).setTypeface(null,Typeface.BOLD);
        text(welcome,LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("M 月 d 日  EEEE",Locale.CHINA)),wideLayout?19:16,MUTED);
        tap(welcome,()->select(SETTINGS));
        TextView count=label(list.isEmpty()?"添加今日用药计划":times.isEmpty()?"今日计划均已记录":"今日未记录用药 "+times.size()+" 次",wideLayout?25:18,INK);
        count.setMinHeight(dp(48));tap(count,()->select(1));
        (wideLayout?top:page).addView(count);
        int space=wideLayout?unit/2:16;
        gap(page,space);
        LinearLayout body=wideLayout?row(page):page;
        LinearLayout left=layout(LinearLayout.VERTICAL);
        body.addView(left,wideLayout?weight(-2,1,0):new LinearLayout.LayoutParams(-1,-2));
        LinearLayout eat=row(left);
        eat.setGravity(Gravity.CENTER);eat.setMinimumHeight(dp(wideLayout?unit*2:94));
        eat.setBackground(shape(contrast?INK:0xffb2c6ad,36));
        eat.addView(label("吃 药",wideLayout?46:32,Color.WHITE));
        FrameLayout capsule=new FrameLayout(this);
        capsule.setBackground(shape(Color.WHITE,25));
        View tip=new View(this);tip.setBackground(shape(contrast?0xff6bb7cc:accent,25));
        capsule.addView(tip,new FrameLayout.LayoutParams(dp(34),dp(34),Gravity.END));
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(dp(74),dp(34));cp.leftMargin=dp(18);
        eat.addView(capsule,cp);tap(eat,()->select(PICK));
        gap(left,wideLayout?unit/3:14);
        TextView measure=pill("测 量",0xffa9d7ea,contrast?INK:0xff50789b,wideLayout?39:29,()->select(MEASURE));
        measure.setMinHeight(dp(wideLayout?unit*5/3:84));measure.setBackground(shape(0xffa9d7ea,36));
        left.addView(measure);
        if(!wideLayout) gap(body,14);
        LinearLayout chat=layout(LinearLayout.HORIZONTAL);
        GradientDrawable panel=shape(0xffeff7fc,30);panel.setStroke(dp(2),INK);
        chat.setBackground(panel);
        chat.setPadding(dp(12),dp(wideLayout?unit/2:18),dp(16),dp(18));
        if(wideLayout) chat.setMinimumHeight(dp(unit*2+unit/3+unit*5/3));
        body.addView(chat,wideLayout?weight(-2,1,unit/2):new LinearLayout.LayoutParams(-1,-2));
        int robot=wideLayout?Math.min(w/8,172):92;
        chat.addView(art(R.drawable.kangkang),new LinearLayout.LayoutParams(dp(robot),dp(robot*5/6)));
        LinearLayout words=layout(LinearLayout.VERTICAL);
        chat.addView(words,weight(-2,1,10));
        text(words,"我是康康，点这里就可以和我对话哦～",wideLayout?22:18,INK).setTypeface(null,Typeface.BOLD);
        gap(words,wideLayout?16:4);
        text(words,"我可以陪您聊聊天，也可以帮您识字。",wideLayout?19:16,MUTED);
        tap(chat,()->select(4));
        gap(page,space);
        String[] titles={"查询","健康报告","SOS 紧急呼叫","药箱信息","设置"};
        int[] links={2,3,-1,BOX,SETTINGS};
        LinearLayout line=null;
        boolean single=wideLayout && w>=900*scale;
        for(int i=0;i<5;i++){
            boolean start=i==0||(!single&&i==3);
            if(start){if(i!=0)gap(page,12);line=row(page);}
            int target=links[i];
            TextView b=pill(titles[i],i==2?0xff97073c:actionBlue,Color.WHITE,wideLayout?20:16,()->{if(target<0) sos();else select(target);});
            b.setMinHeight(dp(wideLayout?unit:72));
            line.addView(b,weight(-1,1,start?0:single?unit/3:10));
        }
        page.setGravity(Gravity.CENTER_VERTICAL);
    }

    private void idle(){
        page.setGravity(Gravity.CENTER);
        TextClock clock=new TextClock(this);clock.setFormat24Hour("HH:mm");clock.setFormat12Hour("HH:mm");
        clock.setTextColor(INK);clock.setTypeface(null,Typeface.BOLD);clock.setTextSize(68);
        clock.setGravity(Gravity.CENTER);page.addView(clock);
        gap(page,16);
        page.addView(art(R.drawable.kangkang),new LinearLayout.LayoutParams(-1,dp(wideLayout?270:180)));
        page.addView(label("轻触屏幕唤醒康康",22,MUTED));
        tap(page,()->select(0));
    }
    private void settings(){
        LinearLayout group=card(page,null);
        button(group,"显示设置　·　字号与色彩",()->select(DISPLAY));
        button(group,"屏幕亮度　·　系统显示设置",()->system(android.provider.Settings.ACTION_DISPLAY_SETTINGS));
        button(group,"语音音量　·　系统声音设置",()->system(android.provider.Settings.ACTION_SOUND_SETTINGS));
        button(group,"我的称呼　·　"+prefs.getString("nickname","未设置"),()->profile(false));
        button(group,"紧急联系人　·　"+(prefs.getString("contact","").isEmpty()?"未设置":"已设置"),()->profile(true));
        button(group,"连接家庭网络与设备",()->select(5));
        button(group,"隐私与拍摄说明",()->select(PRIVACY));
        button(group,"进入待机时钟",()->select(IDLE));
    }
    private void system(String action){
        try{startActivity(new Intent(action));}catch(ActivityNotFoundException e){message("请在平板系统设置中打开此选项。");}
    }
    private void profile(boolean phone){
        String key=phone?"contact":"nickname";
        EditText input=new EditText(this);
        input.setSingleLine(true);input.setText(prefs.getString(key,""));
        input.setInputType(phone?android.text.InputType.TYPE_CLASS_PHONE:android.text.InputType.TYPE_CLASS_TEXT);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(phone?22:10)});
        AlertDialog edit=new AlertDialog.Builder(this).setTitle(phone?"紧急联系人号码":"希望康康怎么称呼您？")
            .setMessage("仅保存在本机，清空后保存即可移除。").setView(input)
            .setNegativeButton("取消",null).setPositiveButton("保存",null).show();
        edit.getButton(-1).setOnClickListener(v->{
            String s=value(input);
            if(phone&&!s.isEmpty()&&!s.matches("[+]?[0-9]{3,20}")){input.setError("请输入有效电话号码");return;}
            prefs.edit().putString(key,s).apply();
            edit.dismiss();notice="偏好已保存";render();
        });
    }
    private void sos(){
        String number=prefs.getString("contact","");
        if(number.isEmpty()){profile(true);return;}
        new AlertDialog.Builder(this).setTitle("联系紧急联系人？").setMessage(number+"\n将在拨号界面由您确认呼叫。")
            .setNegativeButton("取消",null).setPositiveButton("打开拨号",(d,i)->{
                try{startActivity(new Intent(Intent.ACTION_DIAL,Uri.fromParts("tel",number,null)));}
                catch(ActivityNotFoundException e){new AlertDialog.Builder(this).setTitle("平板没有拨号应用")
                    .setMessage("请用手机拨打 "+number).setPositiveButton("知道了",null).show();}
            }).show();
    }
    private void displayOptions(){
        String[] keys={"font","palette"};
        String[][] options={{"标准","大号","特大"},{"标准配色","高对比","柔和配色"}};
        int[] selected={prefs.getInt(keys[0],0),prefs.getInt(keys[1],0)};
        for(int j=0;j<2;j++){
            final int k=j;
            gap(page,26);
            text(page,j==0?"文字大小":"屏幕对比度",22,INK).setTypeface(null,Typeface.BOLD);
            LinearLayout group=row(page);
            TextView[] buttons=new TextView[3];
            Runnable mark=()->{
                for(int i=0;i<3;i++){
                    boolean active=i==selected[k];
                    buttons[i].setSelected(active);
                    GradientDrawable bg=shape(active?INK:Color.WHITE,14);
                    bg.setStroke(dp(1),INK);buttons[i].setBackground(bg);
                    buttons[i].setTextColor(active?Color.WHITE:INK);
                }
            };
            for(int i=0;i<3;i++){
                final int n=i;
                buttons[i]=pill(options[j][i],Color.WHITE,INK,wideLayout?21:16,()->{selected[k]=n;mark.run();});
                group.addView(buttons[i],weight(-1,1,i==0?0:12));
            }
            mark.run();
        }
        gap(page,36);
        page.addView(pill("应用设置",accent,contrast?Color.WHITE:INK,22,()->{
            prefs.edit().putInt(keys[0],selected[0]).putInt(keys[1],selected[1]).apply();
            notice="显示设置已更新";render();
        }));
    }
    private void privacy(){
        LinearLayout info=card(page,"拍照与识字");
        text(info,"仅在您点击拍照或选图后读取图片。确认发送后，所选图片将交给已绑定的识字服务处理。",19,INK);
        text(info,"语音转文字由系统识别服务处理，可能需要网络。只有点击发送才会把文字提交给康康。",19,INK);
        text(info,"当前没有后台人脸识别或持续录音。",18,MUTED);
        button(info,"返回首页",()->select(0));
        button(info,"前往语音与识图",()->select(4));
    }
    private final RainClient rain=RainClient.INSTANCE;
    private RainSnapshot displayedRain;
    private boolean readingRain;

    private void openRain(){
        startActivity(new Intent(this,RainMakerActivity.class));
    }
    private boolean rainPage(){
        return tab==BOX || tab==MEASURE || tab==5 || (tab==3 && !moodPreview);
    }
    private void refreshRain(){
        RainSnapshot last=rain.snapshot;
        if(last==null){openRain();return;}
        if(readingRain)return;
        readingRain=true;
        message("正在读取 RainMaker 云端参数…");
        rain.worker.execute(()->{
            String error="";
            try{
                if(rain.snapshot==last && rain.signedIn())rain.read(last.node);
            }catch(Exception failure){
                error="读取失败，保留上次快照。请检查网络或重新登录。";
            }
            String result=error;
            ui.post(()->{
                readingRain=false;
                if(isDestroyed() || !rainPage())return;
                notice=result;
                render();
            });
        });
    }
    private void rainPanel(LinearLayout parent,boolean sensors){
        RainSnapshot s=rain.snapshot;
        LinearLayout box=card(parent,null);
        LinearLayout heading=row(box);
        TextView title=label(sensors?"药箱测量":"RainMaker 药箱",21,INK);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        heading.addView(title,weight(-2,1,0));
        heading.addView(pill(s==null?"连接设备":"刷新",actionBlue,Color.WHITE,17,this::refreshRain),
            new LinearLayout.LayoutParams(dp(114),-2));
        if(s==null){
            text(box,rain.signedIn()?"请选择设备并读取参数。":"登录 RainMaker 后可查看 BOX-3 云端数据。",16,MUTED);
            return;
        }
        text(box,s.connectivity(),19,s.connected && s.linkUp()?GREEN:INK);
        text(box,s.timestamp(),15,MUTED);
        if(sensors){
            rainValues(box,"心率",s.heart+" 次/分","血氧",s.oxygen+"%");
            rainValues(box,"用户一称重",s.firstWeight,"用户二称重",s.secondWeight);
            text(box,"称重单位未上报。此处为设备原值，不计入血氧趋势或服药记录。",15,MUTED);
            if(tab==3)button(box,"测量与趋势",()->select(MEASURE));
        }else{
            text(box,"目标："+RainSnapshot.slotName(s.requestedSlot)+"　·　"+s.selection(),18,INK);
            text(box,"服药提醒　用户一 "+RainSnapshot.reminder(s.firstReminder)+"　·　用户二 "+RainSnapshot.reminder(s.secondReminder),17,INK);
            text(box,"云端定时任务 "+s.scheduleCount+"　·　设备时区 "+s.timezone,16,MUTED);
            LinearLayout links=row(box);
            links.addView(pill("查看回执",contrast?INK:0xffe6f2fa,contrast?Color.WHITE:INK,17,()->
                new AlertDialog.Builder(this).setTitle("设备 "+s.node).setMessage(s.diagnostics()+
                "\n选格不代表出药或服药。").setPositiveButton("知道了",null).show()),weight(-2,1,0));
            links.addView(pill("设备与提醒",contrast?INK:0xffe6f2fa,contrast?Color.WHITE:INK,17,this::openRain),weight(-2,1,10));
        }
    }
    private void rainValues(LinearLayout parent,String left,String a,String right,String b){
        gap(parent,10);
        LinearLayout pair=row(parent);
        for(int i=0;i<2;i++){
            LinearLayout cell=layout(LinearLayout.VERTICAL);
            cell.setPadding(dp(12),dp(8),dp(12),dp(8));
            cell.setBackground(shape(contrast?Color.WHITE:0xffedf6f3,14));
            cell.addView(label(i==0?left:right,16,MUTED));
            cell.addView(label(i==0?a:b,22,INK));
            pair.addView(cell,weight(-2,1,i*10));
        }
    }

    private void inventory(){
        LinearLayout top=row(page);
        top.addView(pill("用药计划",actionBlue,Color.WHITE,19,()->select(1)),weight(-1,1,0));
        top.addView(pill("设备连接",actionBlue,Color.WHITE,19,()->select(5)),weight(-1,1,16));
        gap(page,18);
        rainPanel(page,false);
        text(page,"药格安排　·　设备尚未提供余量，请核对实物",18,MUTED);
        int columns=wideLayout?3:2;
        LinearLayout line=null;
        for(int i=1;i<=7;i++){
            if((i-1)%columns==0){gap(page,14);line=row(page);}
            Set<String> names=new LinkedHashSet<>();
            for(JSONObject p:daily()) if(p.optInt("bay")==i) names.add(p.optString("name"));
            boolean chosen=displayedRain!=null && displayedRain.selected() && displayedRain.receiptSlot==i;
            TextView tile=pill(i+" 号药格"+(chosen?" · 上次选中":"")+"\n"+(names.isEmpty()?"暂无计划":String.join("、",names)),
                chosen?GREEN:Color.WHITE,chosen?Color.WHITE:INK,19,()->select(1));
            tile.setMinHeight(dp(108));line.addView(tile,weight(-2,1,(i-1)%columns==0?0:12));
        }
        for(int i=1;i<columns;i++) line.addView(new Space(this),weight(1,1,12));
    }
    private void medicines(){
        List<JSONObject> list=daily();
        Set<String> done=recordedToday();
        text(page,list.isEmpty()?"还没有启用的用药计划":"按计划核对药品。请在实际服用后再记录，此处不会远程出药。",18,MUTED);
        for(JSONObject p:list){
            gap(page,12);
            boolean recorded=done.contains(p.optString("id"));
            TextView item=pill(planText(p)+(recorded?"　✓ 今日已记录":""),recorded?Color.WHITE:0xffe2f2fa,INK,20,
                ()->{if(recorded)select(2);else reviewMedication(p);});
            item.setMinHeight(dp(78));page.addView(item);
        }
        gap(page,18);button(page,"管理用药计划",()->select(1));
    }
    private void reviewMedication(JSONObject p){
        LinearLayout box=layout(LinearLayout.VERTICAL);
        box.setBackgroundColor(PAPER);box.setGravity(Gravity.CENTER);
        box.setPadding(dp(16),dp(28),dp(16),dp(28));
        box.addView(label("请核对取药信息",28,INK));gap(box,12);
        box.addView(art(R.drawable.avatar),new LinearLayout.LayoutParams(dp(96),dp(96)));
        gap(box,16);box.addView(label(planText(p),21,INK));
        RainSnapshot s=rain.snapshot;
        if(s!=null){
            text(box,s.timestamp()+"\n"+s.selection(),16,MUTED);
            if(s.selected() && s.receiptSlot!=p.optInt("bay"))
                text(box,"上次选格与计划不同，请核对药格。",18,INK);
        }
        text(box,"请核对药格与实物。此页面不会控制药箱出药，取药后请在实际服用时再确认。",17,MUTED);
        gap(box,18);
        ScrollView scroll=new ScrollView(this);scroll.addView(box);
        AlertDialog d=new AlertDialog.Builder(this).setView(scroll).create();
        box.addView(pill("已服用，前往确认",accent,contrast?Color.WHITE:INK,20,()->{d.dismiss();confirmTaken(p);}));
        box.addView(pill("返回",Color.TRANSPARENT,INK,17,d::dismiss));d.show();
    }
    private void confirmTaken(JSONObject p){
        String id=p.optString("id");
        LocalDate date=LocalDate.now(planZone());
        AlertDialog confirm=new AlertDialog.Builder(this).setTitle("请核对药品和服药时间")
            .setMessage(planText(p)+"\n\n仅在已实际服用后确认。此操作只添加一条人工记录。")
            .setNegativeButton("取消",null).setPositiveButton("我已服用，确认记录",(d,i)->{
                if(!date.equals(LocalDate.now(planZone()))||!daily().contains(p)||recordedToday().contains(id)){
                    notice="计划或记录已变化，请重新核对。";render();return;
                }
                JSONObject entry=obj("id",UUID.randomUUID().toString(),"at",Instant.now().toString(),"name",p.optString("name"),
                    "type","taken","source","manual","planId",id);
                takes.put(entry);
                SharedPreferences.Editor update=prefs.edit().putString("takes",takes.toString());
                if(!token.isEmpty()){
                    String queueKey="manual-outbox:"+syncScope();
                    update.putString(queueKey,load(queueKey).put(entry).toString());
                }
                update.apply();select(2);
                status("服药记录已保存",p.optString("name")+"　·　人工确认","好的",()->{});
            }).show();
        confirm.getButton(-1).setTextColor(INK);
    }
    private void status(String title,String detail,String action,Runnable next){
        LinearLayout box=layout(LinearLayout.VERTICAL);
        box.setBackgroundColor(PAPER);box.setGravity(Gravity.CENTER);
        box.setPadding(dp(24),dp(24),dp(24),dp(24));
        box.addView(label(title,28,INK));gap(box,22);
        TextView check=label("✓",58,Color.WHITE);
        check.setBackground(shape(0xff7b9375,60));box.addView(check,new LinearLayout.LayoutParams(dp(106),dp(106)));
        gap(box,22);box.addView(label(detail,19,INK));gap(box,36);
        ScrollView scroller=new ScrollView(this);scroller.addView(box);
        AlertDialog dialog=new AlertDialog.Builder(this).setView(scroller).create();
        box.addView(pill(action,accent,contrast?Color.WHITE:INK,20,()->{dialog.dismiss();next.run();}));
        dialog.show();
    }

    private void planning() {
        LinearLayout local=card(page,"平板提醒");
        text(local,"每日按平板时间提醒。硬件自动出药由已确认接收计划的设备执行。",16,MUTED);
        if(Build.VERSION.SDK_INT>=31){
            reminderTimingControls=layout(LinearLayout.VERTICAL);
            local.addView(reminderTimingControls);
            text(reminderTimingControls,"App 在前台会到点弹窗。开启精确提醒可减少后台通知延迟。",16,MUTED);
            button(reminderTimingControls,"开启精确提醒",()->startActivity(
                new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.fromParts("package",getPackageName(),null))));
            updateReminderTimingControls();
        }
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
        if(tab==1 && !isFinishing()) status("用药计划已更新",notice,"好的，我知道了",()->{});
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
        button(records,"手动补录已服药",()->select(PICK));
        if(takes.length()==0) text(records,"暂无服药记录",18,MUTED);
        for(int i=takes.length()-1;i>=0 && i>=takes.length()-50;i--){
            JSONObject r=takes.optJSONObject(i);
            if(r==null) continue;
            String when=r.optString("at");
            try{when=Instant.parse(when).atZone(planZone()).format(java.time.format.DateTimeFormatter.ofPattern("MM月dd日  HH:mm"));}
            catch(Exception ignored){}
            String type=r.optString("type");
            TextView entry=text(records,when+"　"+r.optString("name")+"　"+("taken".equals(type)?"已服用":type)
                +("manual".equals(r.optString("source"))?" · 人工确认":" · 设备"),17,INK);
            entry.setPadding(dp(12),dp(14),dp(12),dp(14));
            if(i%2==0) entry.setBackground(shape(0xffeff7fc,12));
        }
        button(page,"测量与趋势",()->select(MEASURE));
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
    }
    private void measurements(){
        rainPanel(page,true);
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
        if(!moodPreview)rainPanel(columns[0],true);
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
                showAlerts(items);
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

    private String xiaoheSid="", bridgeKey="";
    private JSONObject pairing(){
        if(!BuildConfig.DEBUG) return null;
        try {
            File file=new File(getFilesDir(),"xiaohe.json");
            JSONObject pair=new JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath()),"UTF-8"));
            if(!"live".equals(pair.optString("mode")))throw new JSONException("Inactive pairing");
            if(!pair.getString("key").equals(bridgeKey)){
                bridgeKey=pair.getString("key");
                xiaoheSid=""; answer=""; spoken="";
            }
            return pair;
        }catch(Exception ignored){
            if(!bridgeKey.isEmpty()){bridgeKey="";xiaoheSid="";answer="";spoken="";}
            return null;
        }
    }
    private void xiaohe(String prompt,boolean end){
        if(busy>0)return;
        String key=bridgeKey, sid=xiaoheSid;
        busy++;
        message("正在连接小禾…");
        worker.execute(()->{
            String result, next=sid;
            boolean success=false;
            try(android.net.LocalSocket socket=new android.net.LocalSocket()){
                socket.connect(new android.net.LocalSocketAddress("pillbox_xiaohe"));
                socket.setSoTimeout(65000);
                JSONObject req=obj("key",key,"session_id",sid,"message",prompt,"end",end,
                        "request_id",UUID.randomUUID().toString());
                socket.getOutputStream().write((req.toString()+"\n").getBytes("UTF-8"));
                String line=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),"UTF-8")).readLine();
                JSONObject response=new JSONObject(line);
                int status=response.getInt("status");
                if(status==200){
                    JSONObject data=response.getJSONObject("data");
                    result=end?"":data.getString("reply");
                    next=end?"":data.getString("session_id");
                    if(data.optBoolean("need_human_assistance"))result+="\n请联系家人或身边的人寻求帮助。";
                    if("mock".equals(data.optString("data_mode")) || result.startsWith("【模拟】"))throw new JSONException("Unexpected response");
                    success=true;
                }else if(response.optBoolean("offline"))result="小禾服务暂时离线（"+status+"），消息未发送。";
                else if(status==404){next="";result="会话已失效，请重新描述。";}
                else if(status==401||status==403) result="小禾授权失效，请检查电脑端配置。";
                else if(status==422)result="小禾无法处理这条消息，请换一种说法。";
                else result="小禾服务异常（"+status+"），请先核对提醒状态，避免重复创建。";
            }catch(Exception error){result="未收到小禾回复，请检查电脑端服务和 USB 调试连接。";}
            String reply=result, session=next;
            boolean done=success;
            ui.post(()->{
                busy--;
                if(isDestroyed()||!key.equals(bridgeKey))return;
                xiaoheSid=session;
                answer=reply;
                if(done && spoken.equals(prompt))spoken="";
                notice="";
                if(tab==4)render();
            });
        });
    }
    private void assistant() {
        JSONObject pair=pairing();
        LinearLayout intro=row(page);
        int side=wideLayout?144:86;
        intro.addView(art(R.drawable.kangkang),new LinearLayout.LayoutParams(dp(side),dp(side)));
        intro.addView(label(answer.isEmpty()?"今天过得怎么样？有什么想和我聊的吗？":answer,20,INK),weight(-2,1,16));
        LinearLayout voice=card(page,"语音与问答");
        if(pair!=null)text(voice,"小禾 · 临时测试通道，请勿输入隐私信息。提醒不会同步到平板闹钟。",16,MUTED);
        else if(BuildConfig.DEBUG)text(voice,"小禾尚未连接，请在电脑端启动对话服务并重新进入此页。",16,MUTED);
        question=field(voice,"输入文字，或使用平板麦克风",spoken,1);
        button(voice,"语音转文字",this::startSpeech);
        button(voice,"发送给助手",()->{
            spoken=value(question); if(spoken.isEmpty()){message("请输入文字。");return;}
            String prompt=spoken;
            if(pair!=null){xiaohe(prompt,false);return;}
            if(BuildConfig.DEBUG){message("小禾尚未连接，消息未发送。");return;}
            run(api->api.post("/v1/chat",obj("deviceId",device(),"text",prompt)),data->{answer=data.getString("reply");render();});
        });
        button(voice,"结束对话",()->{
            if(recognizer!=null){recognizer.destroy();recognizer=null;}
            if(pair!=null&&!xiaoheSid.isEmpty())xiaohe("",true);
            question.setText("");spoken="";answer="";select(0);
        });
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
            public void onError(int code){
                if(tab==4) message(code==SpeechRecognizer.ERROR_SPEECH_TIMEOUT || code==SpeechRecognizer.ERROR_NO_MATCH?
                    "我在这儿，慢慢说。点「语音转文字」再试一次。":"语音识别失败（"+code+"）");
            }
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
        rainPanel(page,false);
        LinearLayout cloud=card(page,"家庭药箱后端");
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
                        status("设备绑定成功！","已连接药箱服务","进入首页",()->{});
                        if(plans.length()==0) run(api->api.get(devicePath()+"/plans"),this::applyPlans);
                    });
                }catch(Exception invalid){message(invalid.getMessage());}
            });
        }else{
            text(cloud,"已绑定  "+prefs.getString("device",""),17,INK);
            button(cloud,"查询设备状态",()->run(api->api.get(devicePath()+"/status"),data->{
                notice="家庭后端已连接　·　固件心跳"+(data.getBoolean("online")?"在线":"离线")+"　·　配网状态："+data.optString("provisioningState");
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
        TextView t=new TextView(this); t.setText(value);t.setTextSize(size*scale);t.setTextColor(color);t.setPadding(0,dp(5),0,dp(5));parent.addView(t);return t;
    }
    private EditText field(LinearLayout parent,String hint,String value,int type){
        EditText f=new EditText(this);f.setSingleLine(true);f.setInputType(type);f.setHint(hint);f.setText(value);f.setTextSize(17*scale);parent.addView(f);return f;
    }
    private String value(EditText edit){return edit.getText().toString().trim();}
    private void button(LinearLayout parent,String value,Runnable action){
        Button b=new Button(this);b.setText(value);b.setAllCaps(false);b.setTextColor(GREEN);b.setTextSize(17*scale);
        b.setBackground(shape(contrast?INK:0xffe6f2fa,16));b.setTextColor(contrast?Color.WHITE:INK);b.setMinHeight(dp(56));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);parent.addView(b,lp);
        b.setOnClickListener(v->{if(busy>0)message("请等待当前请求完成。");else action.run();});
    }
}
