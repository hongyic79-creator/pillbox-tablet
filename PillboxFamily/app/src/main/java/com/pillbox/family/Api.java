package com.pillbox.family;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.json.*;

final class Api {
    private final String base, token;

    Api(String base, String token) {
        if (base.isEmpty()) throw new IllegalArgumentException("请先在设备页设置后端地址。");
        URI uri = URI.create(base);
        boolean localDebug = "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                && android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(uri.getHost());
        if ((!localDebug && !"https".equals(uri.getScheme())) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null || uri.getQuery() != null) {
            throw new IllegalArgumentException("请输入有效的 HTTPS 后端地址。");
        }
        this.base = base.replaceAll("/+$", "");
        this.token = token;
    }

    JSONObject get(String path) throws Exception { return send("GET", path, null); }
    JSONObject post(String path, JSONObject body) throws Exception { return send("POST", path, body); }

    private JSONObject send(String method, String path, JSONObject body) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(20000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream stream = connection.getOutputStream()) {
                    stream.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new IOException(status == 409 ? "计划版本已更新。当前草稿已保留，重新拉取会覆盖草稿。" : method + " " + path + " · HTTP " + status);
            if (status == 204) return new JSONObject();
            try (InputStream stream = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                byte[] block = new byte[4096];
                for (int count; (count = stream.read(block)) != -1;) {
                    if (bytes.size() + count > 2 * 1024 * 1024) throw new IOException("后端响应超过 2 MiB");
                    bytes.write(block, 0, count);
                }
                return new JSONObject(bytes.toString("UTF-8"));
            }
        } finally { connection.disconnect(); }
    }
}
