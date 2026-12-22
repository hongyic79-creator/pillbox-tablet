package com.pillbox.tablet;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Shared for the life of the tablet process. All requests are serialized. */
final class RainClient {
    static final RainClient INSTANCE = new RainClient();
    private static final String API="https://api.rainmaker.espressif.com/v1";
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    private volatile String access="";
    private String refresh="";
    volatile RainSnapshot snapshot;

    boolean signedIn(){return !access.isEmpty();}
    void login(String user,String secret) throws Exception {
        JSONObject tokens=request("POST","/login",new JSONObject()
            .put("user_name",user).put("password",secret),false);
        refresh=tokens.optString("refreshtoken");
        access=tokens.getString("accesstoken");
        snapshot=null;
    }
    void logout(){
        access=refresh="";
        snapshot=null;
    }
    RainSnapshot read(String node) throws Exception {
        boolean connected=request("GET",path("status",node),null,true)
            .getJSONObject("connectivity").getBoolean("connected");
        JSONObject data=request("GET",path("params",node),null,true);
        RainSnapshot latest=new RainSnapshot(node,connected,data);
        snapshot=latest;
        return latest;
    }
    String path(String kind, String selected) throws Exception {
        return "/user/nodes/" + kind + "?node_id=" + URLEncoder.encode(selected, "UTF-8");
    }

    JSONObject request(String method, String path, JSONObject payload, boolean auth) throws Exception {
        return request(method, path, payload, auth, true);
    }

    private JSONObject request(String method, String path, JSONObject payload, boolean auth, boolean retry) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(API + path).openConnection();
        int status;
        String body;
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(12000);
            connection.setRequestMethod(method);
            if (auth) connection.setRequestProperty("Authorization", "Bearer " + access);
            if (payload != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(payload.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            status = connection.getResponseCode();
            if (status >= 200 && status < 300) {
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
                    byte[] chunk = new byte[4096];
                    int length;
                    while ((length = input.read(chunk)) != -1) buffer.write(chunk, 0, length);
                    body = buffer.toString("UTF-8");
                }
            } else {
                body = "";
            }
        } finally {
            connection.disconnect();
        }
        if (status == 401 && auth && retry && !refresh.isEmpty()) {
            JSONObject tokens = request("POST", "/login", new JSONObject().put("refreshtoken", refresh), false, false);
            access = tokens.getString("accesstoken");
            refresh = tokens.optString("refreshtoken", refresh);
            return request(method, path, payload, true, false);
        }
        if (status < 200 || status >= 300) {
            throw new IOException(status == 401 ? "鉴权失败，请检查账号密码或退出后重新登录。" : "请求失败（HTTP " + status + "）");
        }
        JSONObject json = body.trim().isEmpty() ? new JSONObject() : new JSONObject(body);
        if ("failure".equalsIgnoreCase(json.optString("status")) || "failed".equalsIgnoreCase(json.optString("status"))) {
            throw new IOException("RainMaker 返回操作失败。");
        }
        return json;
    }

}
