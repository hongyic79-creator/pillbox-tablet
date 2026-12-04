package com.pillbox.tablet;

import android.Manifest;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import android.net.Uri;
import android.security.keystore.*;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Objects;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

public class AlertSync extends JobService {
    private static final String KEY="pillbox-notification-session";
    private static final int JOB=12;

    private static javax.crypto.SecretKey key() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(store.containsAlias(KEY)) return (javax.crypto.SecretKey) store.getKey(KEY,null);
        KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("tablet",0);}
    static boolean enabled(Context c){return prefs(c).contains("notificationToken");}
    static void enable(Context context,String token) throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());
        String iv=Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP);
        String data=Base64.encodeToString(cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
        prefs(context).edit().putString("notificationToken",iv+"."+data).apply();
        int scheduled=context.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(JOB,new ComponentName(context,AlertSync.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15*60*1000L).setPersisted(true).build());
        if(scheduled!=JobScheduler.RESULT_SUCCESS){disable(context);throw new IllegalStateException("系统未启用后台通知检查");}
    }
    static void disable(Context context){
        prefs(context).edit().remove("notificationToken").apply();
        context.getSystemService(JobScheduler.class).cancel(JOB);
    }
    private String token() throws Exception{
        String raw=prefs(this).getString("notificationToken","");
        if(raw.isEmpty()) return "";
        String[] parts=raw.split("[.]",2);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
    static synchronized int deliver(Context c,String device,JSONArray items) throws JSONException {
        if(Build.VERSION.SDK_INT>=33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return 0;
        SharedPreferences prefs=prefs(c);
        int count=0;
        for(int i=0;i<items.length();i++){
            JSONObject alert=items.getJSONObject(i);
            String id=alert.getString("id"), level=alert.getString("level");
            String seen="alert:"+device+":"+id;
            if(prefs.contains(seen)) continue;
            String title;
            switch(level){
                case "info": title="一般";break;
                case "attention": title="需要关注";break;
                case "urgent": title="高优先级";break;
                default: continue;
            }
            ReminderReceiver.notify(c,"mood-"+level,"心情提醒 · "+title,"心情提醒 · "+title,
                "请打开 App 查看。",Objects.hash(device,id));
            prefs.edit().putBoolean(seen,true).apply(); count++;
        }
        return count;
    }
    private volatile Thread active;
    @Override public boolean onStartJob(JobParameters params){
        active=new Thread(()->{
            try{
                String id=prefs(this).getString("device",""), token=token();
                if(!id.isEmpty() && !token.isEmpty()){
                    Api api=new Api(prefs(this).getString("base",""),token);
                    JSONArray items=api.get("/v1/devices/"+Uri.encode(id)+"/alerts").getJSONArray("items");
                    if(!Thread.currentThread().isInterrupted() && enabled(this) && id.equals(prefs(this).getString("device","")))
                        deliver(this,id,items);
                }
            }catch(Exception ignored){ /* Retry on the next scheduled check. */ }
            if(!Thread.currentThread().isInterrupted()) jobFinished(params,false);
        },"pillbox-alert-sync");
        active.start();return true;
    }
    @Override public boolean onStopJob(JobParameters params){
        if(active!=null) active.interrupt();
        return false;
    }
}
