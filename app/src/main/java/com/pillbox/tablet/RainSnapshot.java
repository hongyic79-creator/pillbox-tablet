package com.pillbox.tablet;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** One node, one status read and one parameter read. No hardware event time is implied. */
final class RainSnapshot {
    final String node, readAt, link, session, replyId, uptime, receiptId, receiptSession, raw;
    final String heart, oxygen, firstWeight, secondWeight;
    final Boolean firstReminder, secondReminder;
    final String timezone, scheduleCount, state, action;
    final boolean connected, compatible;
    final int requestedSlot, receiptSlot;

    RainSnapshot(String node, boolean connected, JSONObject root) {
        this.node=node;
        raw=root.toString();
        this.connected=connected;
        readAt=LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss",Locale.ROOT));
        JSONObject plan=group(root,"Medication_Plan");
        JSONObject hw=group(plan,"Hardware_Status");
        JSONObject result=group(plan,"Selection_Result");
        JSONObject vitals=group(root,"心率检测");
        compatible=hw.optInt("v",-1)==1 && result.optInt("v",-1)==1;
        link=hw.optString("link","").trim();
        session=number(hw,"session");
        replyId=number(hw,"reply_id");
        uptime=number(hw,"box_uptime_ms");
        receiptId=number(result,"id");
        receiptSession=number(result,"session");
        state=result.optString("state","");
        action=result.optString("action","");
        requestedSlot=slot(plan,"Open_Box");
        receiptSlot=slot(result,"slot");
        firstReminder=flag(plan,"Notify_User_One");
        secondReminder=flag(plan,"Notify_User_Two");
        firstWeight=number(plan,"User_One");
        secondWeight=number(plan,"User_Two");
        heart=number(vitals,"心率");
        oxygen=number(vitals,"血氧");
        JSONObject time=group(root,"Time");
        String zone=time.optString("TZ","").trim();
        if(zone.isEmpty()) zone=time.optString("TZ-POSIX","").trim();
        timezone=zone.isEmpty()?(time.length()==0?"未上报":"未设置"):zone;
        JSONArray list=group(root,"Schedule").optJSONArray("Schedules");
        scheduleCount=list==null?"未上报":list.length()+" 项";
    }

    private static JSONObject group(JSONObject parent,String key) {
        JSONObject child=parent.optJSONObject(key);
        return child==null?new JSONObject():child;
    }
    private static String number(JSONObject obj,String key) {
        Object n=obj.opt(key);
        return n instanceof Number && Double.isFinite(((Number)n).doubleValue())?n.toString():"—";
    }
    private static Boolean flag(JSONObject obj,String key) {
        Object value=obj.opt(key);
        return value instanceof Boolean?(Boolean)value:null;
    }
    static String reminder(Boolean value){
        return value==null?"未上报":value?"开启":"关闭";
    }
    String summary(){return connectivity()+"\n"+diagnostics();}
    private static int slot(JSONObject obj,String key) {
        Object value=obj.opt(key);
        if(!(value instanceof Number))return -1;
        double n=((Number)value).doubleValue();
        return n>=0 && n<=7 && n==(int)n?(int)n:-1;
    }
    boolean linkUp(){return "online".equalsIgnoreCase(link);}
    String connectivity(){
        String hardware=linkUp()?"在线":"offline".equalsIgnoreCase(link)?"离线":link.isEmpty()?"未知":link;
        return "云端"+(connected?"在线":"离线")+"　·　硬件链路"+hardware;
    }
    String timestamp(){
        return "读取于 "+readAt+(!connected||!linkUp()?"　·　可能为缓存数据":"　·　云端快照");
    }
    boolean sameSession(){return !session.equals("—") && session.equals(receiptSession);}
    boolean selected(){
        return compatible && sameSession() && receiptSlot>=0 && receiptSlot==requestedSlot &&
            "selection_only".equals(action) && "selected".equals(state) && !"—".equals(receiptId);
    }
    static String slotName(int slot){return slot<0?"未上报":slot==0?"档位 0":slot+" 号药格";}
    String selection(){
        if(selected())return "回执显示已选 "+slotName(receiptSlot)+"，仅选格";
        if(receiptSlot<0)return "暂无有效选格回执";
        if(!compatible)return "回执协议版本未知";
        if(!sameSession())return "回执与当前硬件会话不匹配";
        if(receiptSlot!=requestedSlot)return "回执为 "+slotName(receiptSlot)+"，与目标不一致";
        return "选格尚未确认"+(state.isEmpty()?"":"（"+state+"）");
    }
    String diagnostics(){
        return "目标："+slotName(requestedSlot)+"　·　"+selection()+"\n硬件会话 "+session+
            "　·　响应编号 "+replyId+"　·　运行时间 "+uptime+" ms\n选格回执 "+receiptId+
            "　·　回执会话 "+receiptSession+"　·　"+timestamp();
    }
}
