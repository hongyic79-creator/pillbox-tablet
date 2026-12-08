package com.pillbox.connection;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

public final class Connection {
    private static final String KEY = "pillbox-activation";
    private static final int B64 = Base64.NO_WRAP | Base64.URL_SAFE | Base64.NO_PADDING;

    public final String address, token, device;
    private Connection(String address, String token, String device) {
        this.address = address; this.token = token; this.device = device;
    }
    public static final class Setup {
        public final String address;
        public final JSONObject body;
        private Setup(String address, JSONObject body) { this.address = address; this.body = body; }
    }

    public static Setup prepare(Context context, String input, String predefined, String role) throws Exception {
        String address = predefined, code = input.trim();
        if (code.startsWith("https://")) {
            URI link = URI.create(code);
            code = link.getRawFragment();
            address = link.toString().split("#", 2)[0];
            if (!predefined.isEmpty() && !endpoint(predefined).equals(endpoint(address))) {
                throw new IllegalArgumentException("安装码不属于此应用的服务器。");
            }
        }
        if (address.isEmpty()) throw new IllegalArgumentException("请粘贴管理员发送的完整安装链接。");
        if (code == null || !code.matches("[A-Za-z0-9_-]{22}")) {
            throw new IllegalArgumentException("请输入有效的安装码。");
        }
        return new Setup(endpoint(address), new JSONObject().put("code", code)
            .put("role", role).put("installation", installation(context)));
    }

    public static Connection activate(Context context, Setup setup, JSONObject result) throws Exception {
        Connection connection = from(new JSONObject().put("address", setup.address)
            .put("token", result.getString("token")).put("device", result.getString("deviceId")));
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        String json = new JSONObject().put("address", connection.address).put("token", connection.token)
            .put("device", connection.device).toString();
        String blob = Base64.encodeToString(cipher.getIV(), B64) + "."
            + Base64.encodeToString(cipher.doFinal(json.getBytes(StandardCharsets.UTF_8)), B64);
        if (!prefs(context).edit().putString("connection", blob).commit()) throw new IllegalStateException("保存连接失败，请重试。");
        return connection;
    }

    public static Connection restore(Context context) {
        String blob = prefs(context).getString("connection", "");
        if (blob.isEmpty()) return null;
        try {
            String[] pieces = blob.split("\\.", 2);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, Base64.decode(pieces[0], B64)));
            return from(new JSONObject(new String(cipher.doFinal(Base64.decode(pieces[1], B64)), StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            clear(context);
            return null;
        }
    }

    public static void clear(Context context) {
        prefs(context).edit().remove("connection").apply();
    }

    private static Connection from(JSONObject data) throws Exception {
        String token = data.getString("token"), device = data.getString("device");
        if (!token.matches("[A-Za-z0-9_-]{43}") || !device.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("服务器返回的连接资料不完整。");
        }
        return new Connection(endpoint(data.getString("address")), token, device);
    }

    private static String endpoint(String value) {
        URI uri = URI.create(value);
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("安装链接必须指向有效的 HTTPS 地址。");
        }
        return uri.toString().replaceAll("/+$", "");
    }

    private static String installation(Context context) {
        SharedPreferences values = prefs(context);
        String proof = values.getString("installation", "");
        if (!proof.isEmpty()) return proof;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        proof = Base64.encodeToString(random, B64);
        if (!values.edit().putString("installation", proof).commit()) throw new IllegalStateException("无法保存安装状态。");
        return proof;
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("activation", 0); }
    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY, null);
        if (!create) throw new IllegalStateException("Missing connection key");
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
