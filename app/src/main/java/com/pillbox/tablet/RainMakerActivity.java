package com.pillbox.tablet;

import android.app.*;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

public class RainMakerActivity extends Activity {
    private static final String API = "https://api.rainmaker.espressif.com/v1";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String access = "", refresh = "";
    private EditText email, password;
    private Spinner devices, bays;
    private Button login, reload, read, send, trigger, logout;
    private TextView log;
    private Switch reminderOne, reminderTwo;
    private Boolean reminderOneValue, reminderTwoValue;
    private boolean online, busy;
    private int teal = Color.rgb(12, 91, 77);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = column();
        page.setBackgroundColor(Color.rgb(239, 245, 242));
        page.setPadding(dp(20), dp(16), dp(20), dp(24));
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(dp(20), dp(16) + insets.getSystemWindowInsetTop(),
                dp(20), dp(24) + insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        scroll.addView(page);
        setContentView(scroll);
        TextView title = label(page, "RainMaker 空箱联调", 29);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(teal);
        label(page, "ESP RainMaker · BOX-3", 15);

        LinearLayout account = card(page, "云端账号");
        email = field(account, "RainMaker REST 邮箱", 33);
        password = field(account, "密码", 129);
        login = button(account, "登录并列出设备", () -> {
            String user = email.getText().toString().trim();
            String secret = password.getText().toString();
            if (user.isEmpty() || secret.isEmpty()) {
                note("请输入 REST 邮箱和密码。");
                return;
            }
            password.setText("");
            perform(() -> {
                JSONObject tokens = request("POST", "/login",
                    new JSONObject().put("user_name", user).put("password", secret), false);
                access = tokens.getString("accesstoken");
                refresh = tokens.optString("refreshtoken");
                note("登录成功");
                loadNodes();
            });
        });
        logout = button(account, "退出登录", () -> {
            access = refresh = "";
            online = false;
            options(devices, new String[0]);
            clearReminders();
            log.setText("已退出登录");
            update();
        });

        LinearLayout device = card(page, "设备与参数");
        devices = new Spinner(this);
        device.addView(devices);
        devices.setContentDescription("RainMaker 设备");
        devices.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                online = false;
                clearReminders();
            }
            public void onNothingSelected(AdapterView<?> parent) {
                online = false;
                clearReminders();
            }
        });
        reload = button(device, "刷新设备列表", () -> perform(this::loadNodes));
        read = button(device, "检查在线状态并读取参数", () -> {
            String selected = node();
            online = false;
            clearReminders();
            perform(() -> inspect(selected));
        });

        LinearLayout control = card(page, "下发验证");
        label(control, "检查到设备在线后可下发。请现场观察药箱的实际动作。", 15);
        bays = new Spinner(this);
        control.addView(bays);
        bays.setContentDescription("药格编号");
        options(bays, new String[]{"0","1","2","3","4","5","6","7"});
        send = button(control, "下发所选药格", () -> {
            int bay = bays.getSelectedItemPosition();
            confirm("下发 " + bay + " 号药格", "Open_Box", bay);
        });
        trigger = button(control, "触发一次药盒开关", () -> confirm("触发一次药盒开关", "药盒开关", true));

        LinearLayout reminders = card(page, "服药提醒");
        reminderOne = reminderSwitch(reminders, "用户一", "Notify_User_One");
        reminderTwo = reminderSwitch(reminders, "用户二", "Notify_User_Two");

        LinearLayout diagnostics = card(page, "通信记录");
        log = label(diagnostics, "等待登录", 14);
        log.setTextIsSelectable(true);
        update();
    }

    private Switch reminderSwitch(LinearLayout parent, String label, String key) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setMinHeight(dp(48));
        parent.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        toggle.setOnClickListener(view -> {
            boolean requested = toggle.isChecked();
            toggle.setChecked(!requested);
            String selected = node();
            perform(() -> {
                try {
                    if (!status(selected)) {
                        note("设备离线，已取消提醒设置。");
                        return;
                    }
                    JSONObject parameters = new JSONObject().put(key, requested);
                    request("PUT", path("params", selected),
                        new JSONObject().put("Medication_Plan", parameters), true);
                    note(label + "提醒设置已提交，正在读取云端状态。");
                    JSONObject result = readParams(selected);
                    Boolean actual = reminderValue(result.optJSONObject("Medication_Plan"), key);
                    if (Boolean.valueOf(requested).equals(actual)) {
                        note(label + "提醒状态已回读确认。");
                    } else {
                        note(label + "提醒状态尚未确认，请重新读取参数。");
                    }
                } catch (Exception failure) {
                    runOnUiThread(() -> clearReminders());
                    throw failure;
                }
            });
        });
        return toggle;
    }

    private void clearReminders() {
        reminderOneValue = reminderTwoValue = null;
        update();
    }

    private static Boolean reminderValue(JSONObject parameters, String key) {
        Object value = parameters == null ? null : parameters.opt(key);
        return value instanceof Boolean ? (Boolean) value : null;
    }

    private void confirm(String title, String name, Object value) {
        String selected = node();
        new AlertDialog.Builder(this).setTitle(title)
            .setMessage("目标设备：" + selected + "\n操作可能使药箱运动。请用空药箱测试。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认下发", (dialog, which) -> perform(() -> {
                if (!status(selected)) {
                    note("设备离线，已取消下发。");
                    return;
                }
                JSONObject parameters = new JSONObject().put(name, value);
                request("PUT", path("params", selected),
                    new JSONObject().put("Medication_Plan", parameters), true);
                note("云端已接受命令，请观察实物确认是否执行。");
                if ("Open_Box".equals(name)) readParams(selected);
            })).show();
    }

    private void loadNodes() throws Exception {
        JSONArray nodes = request("GET", "/user/nodes", null, true).getJSONArray("nodes");
        String[] ids = new String[nodes.length()];
        for (int i = 0; i < ids.length; i++) ids[i] = nodes.getString(i);
        runOnUiThread(() -> {
            online = false;
            options(devices, ids);
            clearReminders();
        });
        note(ids.length == 0 ? "该账号下没有设备。" : "已读取 " + ids.length + " 台设备，请选择目标后检查。");
    }

    private void inspect(String selected) throws Exception {
        status(selected);
        readParams(selected);
    }

    private boolean status(String selected) throws Exception {
        JSONObject result = request("GET", path("status", selected), null, true);
        boolean connected = result.getJSONObject("connectivity").getBoolean("connected");
        runOnUiThread(() -> {
            online = selected.equals(node()) && connected;
            update();
        });
        note(selected + (connected ? " 在线" : " 离线，参数可能是缓存值"));
        return connected;
    }

    private JSONObject readParams(String selected) throws Exception {
        JSONObject result = request("GET", path("params", selected), null, true);
        JSONObject parameters = result.optJSONObject("Medication_Plan");
        runOnUiThread(() -> {
            if (selected.equals(node())) {
                reminderOneValue = reminderValue(parameters, "Notify_User_One");
                reminderTwoValue = reminderValue(parameters, "Notify_User_Two");
                update();
            }
        });
        note("云端参数快照\n" + result.toString(2)
            + "\n以上为云端返回值。药盒动作请现场确认。");
        return result;
    }

    private String path(String kind, String selected) throws Exception {
        return "/user/nodes/" + kind + "?node_id=" + URLEncoder.encode(selected, "UTF-8");
    }

    private JSONObject request(String method, String path, JSONObject payload, boolean auth) throws Exception {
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
        String endpoint = method + " " + path.split("[?]", 2)[0];
        note(endpoint + " · HTTP " + status);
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

    private interface Task { void run() throws Exception; }

    private void perform(Task task) {
        busy = true;
        update();
        worker.execute(() -> {
            try {
                task.run();
            } catch (Exception failure) {
                String message = failure instanceof JSONException ? "云端响应格式与接口约定不符。" : failure.getLocalizedMessage();
                note("失败 · " + message);
            } finally {
                runOnUiThread(() -> { busy = false; update(); });
            }
        });
    }

    private void update() {
        boolean signedIn = !access.isEmpty();
        login.setEnabled(!busy && !signedIn);
        logout.setEnabled(!busy && signedIn);
        reload.setEnabled(!busy && signedIn);
        read.setEnabled(!busy && signedIn && !node().isEmpty());
        send.setEnabled(!busy && online);
        trigger.setEnabled(!busy && online);
        renderReminder(reminderOne, "用户一", reminderOneValue);
        renderReminder(reminderTwo, "用户二", reminderTwoValue);
        devices.setEnabled(!busy);
        email.setEnabled(!busy && !signedIn);
        password.setEnabled(!busy && !signedIn);
    }

    private void renderReminder(Switch toggle, String label, Boolean value) {
        if (toggle == null) return;
        toggle.setChecked(Boolean.TRUE.equals(value));
        toggle.setText(label + (value == null ? " · 未读取" : value ? " · 已开启" : " · 已关闭"));
        toggle.setEnabled(!busy && online && value != null);
    }

    private String node() {
        Object value = devices.getSelectedItem();
        return value == null ? "" : value.toString();
    }

    private void note(String message) {
        runOnUiThread(() -> {
            String text = message + "\n\n" + log.getText();
            log.setText(text.substring(0, Math.min(14000, text.length())));
        });
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout card(LinearLayout page, String title) {
        LinearLayout card = column();
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setCornerRadius(dp(16));
        card.setBackground(background);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(14);
        page.addView(card, layout);
        label(card, title, 19).setTypeface(null, Typeface.BOLD);
        return card;
    }
    private TextView label(LinearLayout parent, String text, int size) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(Color.rgb(29, 55, 48));
        label.setPadding(0, dp(5), 0, dp(5));
        parent.addView(label);
        return label;
    }
    private EditText field(LinearLayout parent, String hint, int type) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setHint(hint);
        field.setSaveEnabled(false);
        parent.addView(field);
        return field;
    }
    private Button button(LinearLayout parent, String text, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }
    private void options(Spinner spinner, String[] values) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setMinimumHeight(dp(48));
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
