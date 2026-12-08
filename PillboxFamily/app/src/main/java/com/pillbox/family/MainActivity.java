package com.pillbox.family;

import com.pillbox.connection.Connection;
import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final int INK=0xff182d37, MUTED=0xff4d6572, GREEN=0xff126252, PAPER=0xffedf4f3;
    private static final String[] TABS={"概览","计划","记录","提醒","设备"};
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LinearLayout content;
    private TextView feedback;
    private String base="", token="", id="", revision="", applied="", tabletRevision="", timezone="Asia/Shanghai", notice="";
    private boolean busy, dirty, onlineKnown, online, autoDispenseAllowed=true;
    private int tab;
    private JSONArray plans=new JSONArray(), events=new JSONArray(), alerts=new JSONArray();
    private boolean eventsLoaded, alertsLoaded;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        Connection connection=Connection.restore(this);
        if(connection!=null) useConnection(connection);
        render();
        if(connection!=null) refreshOverview();
    }

    private void useConnection(Connection connection){
        base=connection.address; token=connection.token; id=connection.device;
    }
    @Override public void onConfigurationChanged(Configuration config) { super.onConfigurationChanged(config); render(); }
    @Override protected void onDestroy(){ worker.shutdownNow(); super.onDestroy(); }
    private void render(){
        LinearLayout root=column();
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        LinearLayout top=column();
        top.setBackgroundColor(0xff143d37);
        top.setPadding(dp(20),dp(12),dp(20),dp(9));
        root.addView(top);
        title(top,"智能药箱子女端",24,0xffffffff);
        text(top,id.isEmpty()?"尚未连接家庭药箱":"家庭药箱 · "+id,14,0xffc8e8df);
        ScrollView scroll=new ScrollView(this);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout frame=column();
        frame.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(frame);
        content=column();
        int width=Math.min(getResources().getDisplayMetrics().widthPixels,dp(640));
        frame.addView(content,new LinearLayout.LayoutParams(width,-2));
        content.setPadding(dp(16),dp(12),dp(16),dp(24));
        title(content,TABS[tab],30,INK);
        feedback=text(content,notice,15,MUTED);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(notice.isEmpty()?View.GONE:View.VISIBLE);
        switch(tab){
            case 0: overview(); break;
            case 1: planning(); break;
            case 2: records(); break;
            case 3: reminders(); break;
            default: device(); break;
        }
        LinearLayout nav=new LinearLayout(this);
        nav.setBackgroundColor(0xffffffff);
        for(int i=0;i<TABS.length;i++){
            final int index=i;
            Button item=new Button(this);
            item.setText(TABS[i]); item.setAllCaps(false);
            item.setTextColor(i==tab?GREEN:MUTED);
            item.setBackground(shape(i==tab?0xffd9eee6:0xffffffff,12));
            item.setSelected(i==tab); item.setMinHeight(dp(52));
            nav.addView(item,new LinearLayout.LayoutParams(0,dp(54),1));
            item.setOnClickListener(v->select(index));
        }
        root.addView(nav);
        setContentView(root);
    }

    private void overview(){
        LinearLayout hero=card("家庭药箱");
        text(hero,onlineKnown?(online?"设备在线":"设备离线"):"等待设备状态",23,online?GREEN:INK);
        text(hero,id.isEmpty()?"在设备页绑定药箱后查看远程数据。":"计划 "+plans.length()+" 项   ·   "+planState(),15,MUTED);
        button(hero,id.isEmpty()?"前往设备页":"刷新概览",id.isEmpty()?()->select(4):this::refreshOverview);
        LinearLayout latest=card("最近服药记录");
        JSONObject taken=null;
        for(int i=0;i<events.length();i++){
            JSONObject event=events.optJSONObject(i);
            if("taken".equals(event.optString("type"))){taken=event;break;}
        }
        text(latest,taken==null?(eventsLoaded?"暂无已服药记录":"尚未读取记录"):
            time(taken.optString("at"))+" · "+taken.optString("name","用药"),16,INK);
        button(latest,"查看记录",()->select(2));
        LinearLayout notices=card("家庭关注提醒");
        text(notices,alertsLoaded?"服务器返回 "+alerts.length()+" 条提醒":"尚未读取提醒",16,INK);
        button(notices,"查看提醒",()->select(3));
    }

    private void refreshOverview(){
        String path=devicePath();
        run(api->new JSONObject().put("status",api.get(path+"/status"))
            .put("events",api.get(path+"/events?days=30")).put("alerts",api.get(path+"/alerts")), data->{
            online=data.getJSONObject("status").getBoolean("online"); onlineKnown=true;
            events=sorted(data.getJSONObject("events").getJSONArray("items")); eventsLoaded=true;
            alerts=data.getJSONObject("alerts").getJSONArray("items"); alertsLoaded=true;
            done("概览已更新。");
        });
    }

    private String planState(){
        if(dirty) return "有未提交更改";
        if(revision.isEmpty()) return "尚未读取";
        if(revision.equals(applied)) return "药箱固件已回执";
        return revision.equals(tabletRevision)?"平板已接收 · 等待药箱固件回执":"等待平板或药箱回执";
    }

    private void planning(){
        LinearLayout banner=card("远程用药计划");
        text(banner,planState(),18,GREEN);
        if(!revision.isEmpty()) text(banner,"服务器版本 "+revision+"  ·  设备版本 "+
            (applied.isEmpty()?"未回执":applied)+"  ·  "+timezone,14,MUTED);
        button(banner,"新增计划",this::addPlan);
        button(banner,"拉取计划与设备回执",this::loadPlans);
        if(revision.isEmpty()) return;
        if(dirty) button(banner,"提交计划",this::confirmPlans);
        for(int i=0;i<plans.length();i++){
            int index=i;
            JSONObject plan=plans.optJSONObject(i);
            LinearLayout row=card(plan.optString("time")+"   "+plan.optString("name"));
            text(row,plan.optString("dose")+" · "+plan.optInt("bay")+" 号药格",16,INK);
            text(row,(plan.optBoolean("enabled")?"已启用":"已暂停")+(plan.optBoolean("autoDispense")?" · 自动出药":" · 仅提醒"),14,MUTED);
            button(row,"编辑",()->editPlan(index));
            button(row,"移除",()->new AlertDialog.Builder(this).setTitle("移除这项草稿计划？")
                .setNegativeButton("取消",null).setPositiveButton("移除",(d,w)->{
                    plans.remove(index); dirty=true; done("计划已从草稿移除。");
                }).show());
        }
    }

    private void addPlan(){
        if(id.isEmpty()){
            select(4);
            show("连接药箱后即可新增用药计划。");
            return;
        }
        if(!revision.isEmpty()){editPlan(-1);return;}
        fetchPlans(()->editPlan(-1));
    }

    private void loadPlans(){
        if(dirty) new AlertDialog.Builder(this).setTitle("拉取计划会覆盖当前草稿")
            .setNegativeButton("取消",null).setPositiveButton("继续",(d,w)->fetchPlans(null)).show();
        else fetchPlans(null);
    }

    private void fetchPlans(Runnable afterLoad){
        if(!bound()) return;
        String path=devicePath();
        run(api->api.get(path+"/plans"),data->{
            applyPlans(data,timezone);
            done(planState()+"。");
            if(afterLoad!=null) afterLoad.run();
        });
    }
    private void applyPlans(JSONObject data,String fallbackZone) throws JSONException {
        JSONArray received=data.getJSONArray("plans");
        String version=data.getString("revision");
        String zone=data.optString("timezone",fallbackZone);
        if(version.trim().isEmpty()) throw new JSONException("服务器缺少计划版本");
        ZoneId.of(zone);
        for(int i=0;i<received.length();i++){
            JSONObject plan=received.getJSONObject(i);
            LocalTime.parse(plan.getString("time"));
            plan.getString("id"); plan.getString("name"); plan.getString("dose");
            int bay=plan.getInt("bay");
            if(bay<1 || bay>7) throw new JSONException("药格编号超出 1–7");
            plan.getBoolean("enabled");plan.getBoolean("autoDispense");
        }
        plans=received; revision=version; applied=data.optString("appliedRevision","");
        tabletRevision=data.optString("tabletRevision","");
        autoDispenseAllowed=data.optBoolean("autoDispenseAllowed",true);
        timezone=zone; dirty=false;
    }

    private void editPlan(int index){
        JSONObject p=index<0?new JSONObject():plans.optJSONObject(index);
        LinearLayout form=column(); form.setPadding(dp(20),0,dp(20),0);
        EditText at=field(form,"时间 HH:mm",p.optString("time","08:00"),InputType.TYPE_CLASS_DATETIME|InputType.TYPE_DATETIME_VARIATION_TIME);
        EditText name=field(form,"药品名称",p.optString("name"),InputType.TYPE_CLASS_TEXT);
        EditText dose=field(form,"剂量说明",p.optString("dose"),InputType.TYPE_CLASS_TEXT);
        EditText bay=field(form,"药格编号 1–7",p.optString("bay","1"),InputType.TYPE_CLASS_NUMBER);
        CheckBox enabled=new CheckBox(this);enabled.setText("启用计划");enabled.setChecked(p.optBoolean("enabled",true));form.addView(enabled);
        CheckBox auto=new CheckBox(this);
        auto.setText(autoDispenseAllowed?"允许药箱按计划自动出药":"当前仅支持定时提醒");
        auto.setChecked(autoDispenseAllowed && p.optBoolean("autoDispense"));
        auto.setEnabled(autoDispenseAllowed);
        form.addView(auto);
        ScrollView scroll=new ScrollView(this);scroll.addView(form);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(index<0?"新增计划":"编辑计划").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton("保存草稿",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            String hour=value(at);
            try{if(!hour.matches("[0-9]{2}:[0-9]{2}")) throw new IllegalArgumentException();LocalTime.parse(hour);}
            catch(RuntimeException e){at.setError("请输入有效的 HH:mm");return;}
            int slot;
            try{slot=Integer.parseInt(value(bay));if(slot<1 || slot>7) throw new NumberFormatException();}
            catch(NumberFormatException e){bay.setError("请输入 1–7");return;}
            if(value(name).isEmpty()){name.setError("请输入药品名称");return;}
            if(value(dose).isEmpty()){dose.setError("请输入剂量说明");return;}
            for(int i=0;i<plans.length();i++){
                JSONObject other=plans.optJSONObject(i);
                if(i!=index && other.optInt("bay")==slot && hour.equals(other.optString("time"))){
                    bay.setError("同一时间的药格不能重复");return;
                }
            }
            JSONObject draft=obj("id",p.optString("id",UUID.randomUUID().toString()),"time",hour,
                "name",value(name),"dose",value(dose),"bay",slot,"enabled",enabled.isChecked(),"autoDispense",auto.isChecked());
            try{if(index<0)plans.put(draft);else plans.put(index,draft);}
            catch(JSONException error){show(error.getMessage());return;}
            dirty=true;dialog.dismiss();done("已保存到本次会话的计划草稿。");
        }));
        dialog.show();
    }

    private void confirmPlans(){
        if(busy){show("请等待当前请求。");return;}
        new AlertDialog.Builder(this).setTitle("提交完整用药计划？")
            .setMessage("将覆盖服务器上的当前计划。计划时区为 "+timezone+"。请核对药品、剂量、时间和药格。")
            .setNegativeButton("取消",null).setPositiveButton("确认提交",(d,w)->{
                String path=devicePath(), zone=timezone;
                JSONObject body=obj("baseRevision",revision,"timezone",zone,"plans",plans);
                run(api->api.post(path+"/plans",body),data->{applyPlans(data,zone); done(planState()+"。");});
            }).show();
    }

    private void records(){
        LinearLayout summary=card("近 30 天");
        button(summary,"读取设备记录",()->{
            if(!bound()) return;
            String path=devicePath();
            run(api->api.get(path+"/events?days=30"),data->{events=sorted(data.getJSONArray("items"));eventsLoaded=true;done("记录已更新。");});
        });
        if(events.length()==0) text(summary,eventsLoaded?"该时段暂无记录。":"点击上方按钮读取记录。",16,MUTED);
        for(int i=0;i<events.length();i++){
            JSONObject row=events.optJSONObject(i);
            LinearLayout item=card(eventTitle(row.optString("type")));
            text(item,time(row.optString("at"))+" · "+row.optString("name","用药")
                +("manual".equals(row.optString("source"))?" · 平板人工确认":""),16,INK);
        }
    }

    private void reminders(){
        LinearLayout summary=card("关注提醒");
        text(summary,"仅显示服务端已授权给家庭账号的提醒。",15,MUTED);
        button(summary,"刷新提醒",()->{
            if(!bound()) return;
            String path=devicePath();
            run(api->api.get(path+"/alerts"),data->{alerts=data.getJSONArray("items");alertsLoaded=true;done("提醒已更新。");});
        });
        if(alerts.length()==0) text(summary,alertsLoaded?"暂无提醒。":"点击刷新查看提醒。",16,MUTED);
        for(int i=0;i<alerts.length();i++){
            JSONObject row=alerts.optJSONObject(i);
            if(row==null)continue;
            LinearLayout item=card(alertTitle(row.optString("level")));
            text(item,row.optString("message","暂无详情"),16,INK);
        }
    }

    private void device(){
        LinearLayout account=card("家庭药箱");
        if(!id.isEmpty()){
            text(account,"已绑定  "+id,17,INK);
            button(account,"解除本机连接",()->new AlertDialog.Builder(this)
                .setTitle("解除本机连接？").setMessage("再次连接需要向管理员领取安装码。")
                .setNegativeButton("取消",null).setPositiveButton("解除",(d,w)->{
                    clear();done("本机连接已解除。");
                }).show());
            return;
        }
        boolean predefined=!BuildConfig.DEFAULT_SERVER_URL.isEmpty();
        EditText code=field(account,predefined?"安装码":"管理员给的完整安装链接","",InputType.TYPE_CLASS_TEXT);
        button(account,"连接药箱",()->{
            try{
                Connection.Setup setup=Connection.prepare(this,value(code),BuildConfig.DEFAULT_SERVER_URL,"family");
                start(setup.address,"",api->api.post("/v1/activate",setup.body),data->{
                    useConnection(Connection.activate(this,setup,data));
                    tab=0;done("家庭药箱已绑定。");refreshOverview();
                });
            }catch(Exception invalid){show(invalid.getMessage());}
        });
    }
    private void clear(){
        if(busy)return;
        Connection.clear(this);
        dirty=onlineKnown=eventsLoaded=alertsLoaded=false; autoDispenseAllowed=true;
        base=token=id=revision=applied=tabletRevision="";timezone="Asia/Shanghai";
        plans=new JSONArray();events=new JSONArray();alerts=new JSONArray();
    }
    private void select(int index){
        if(busy){show("请等待当前请求。");return;}
        tab=index;notice="";render();
        if(index==1 && !id.isEmpty() && revision.isEmpty()) fetchPlans(null);
    }
    private boolean bound(){if(!id.isEmpty())return true;show("请在设备页绑定药箱。");return false;}
    private String devicePath(){return "/v1/devices/"+Uri.encode(id);}
    private interface Request {JSONObject send(Api api)throws Exception;}
    private interface Response {void receive(JSONObject data)throws Exception;}
    private void run(Request request,Response response){start(base,token,request,response);}
    private void start(String endpoint,String key,Request request,Response response){
        if(busy){show("请等待当前请求。");return;}
        busy=true;show("正在连接…");
        worker.execute(()->{
            try{
                JSONObject result=request.send(new Api(endpoint,key));
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    busy=false;
                    try{response.receive(result);}catch(Exception bad){show("响应无法处理 · "+bad.getMessage());}
                });
            }catch(Exception bad){runOnUiThread(()->{if(!isDestroyed()){busy=false;show("请求失败 · "+bad.getMessage());}});}
        });
    }
    private static JSONArray sorted(JSONArray raw){
        ArrayList<JSONObject> rows=new ArrayList<>();
        for(int i=0;i<raw.length();i++)if(raw.optJSONObject(i)!=null)rows.add(raw.optJSONObject(i));
        rows.sort(Comparator.comparing((JSONObject r)->instant(r.optString("at"))).reversed());
        return new JSONArray(rows);
    }
    private static Instant instant(String value){try{return Instant.parse(value);}catch(DateTimeException e){return Instant.MIN;}}
    private String time(String value){Instant at=instant(value);return at.equals(Instant.MIN)?"时间未知":CLOCK.format(at.atZone(ZoneId.of(timezone)));}
    private String eventTitle(String type){
        switch(type){case "taken":return "已服药";case "dispensed":return "药箱已出药";case "missed":return "未确认服药";case "fault":return "设备异常";default:return "设备记录";}
    }
    private String alertTitle(String level){
        switch(level){case "urgent":return "高优先级";case "attention":return "需要关注";case "info":return "一般提醒";default:return "提醒";}
    }
    private static JSONObject obj(Object... pairs){
        JSONObject o=new JSONObject();
        try{for(int i=0;i<pairs.length;i+=2)o.put((String)pairs[i],pairs[i+1]);}
        catch(JSONException e){throw new IllegalArgumentException(e);}
        return o;
    }

    private void done(String text){notice=text;render();}
    private void show(String text){notice=text;feedback.setText(text);feedback.setVisibility(View.VISIBLE);}
    private int dp(int size){return Math.round(size*getResources().getDisplayMetrics().density);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private LinearLayout card(String heading){
        LinearLayout c=column();c.setBackground(shape(0xffffffff,20));c.setPadding(dp(16),dp(12),dp(16),dp(12));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=dp(12);content.addView(c,params);
        title(c,heading,19,INK);return c;
    }
    private void title(LinearLayout parent,String s,int size,int color){text(parent,s,size,color).setTypeface(null,Typeface.BOLD);}
    private TextView text(LinearLayout parent,String s,int size,int color){
        TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);
        v.setPadding(0,dp(5),0,dp(5));parent.addView(v);return v;
    }
    private EditText field(LinearLayout parent,String hint,String initial,int type){
        EditText f=new EditText(this);f.setSingleLine(true);f.setHint(hint);f.setInputType(type);f.setText(initial);
        f.setSaveEnabled(false);parent.addView(f);return f;
    }
    private String value(EditText view){return view.getText().toString().trim();}
    private void button(LinearLayout parent,String label,Runnable action){
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextColor(GREEN);b.setMinHeight(dp(48));
        b.setBackground(shape(0xffe3f1eb,12));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=dp(7);
        parent.addView(b,params);b.setOnClickListener(v->{if(busy)show("请等待当前请求。");else action.run();});
    }
}
