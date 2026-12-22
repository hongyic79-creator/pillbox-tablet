package com.pillbox.tablet;

import android.app.*;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import org.json.*;

public class RainMakerActivity extends Activity {
    private final RainClient cloud=RainClient.INSTANCE;
    private EditText email, password;
    private Spinner devices, bays;
    private Button login, reload, read, send, trigger, logout;
    private TextView log, summary;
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
        TextView title = label(page, "RainMaker 设备与提醒", 29);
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
                cloud.login(user,secret);
                note("登录成功");
                loadNodes();
            });
        });
        logout = button(account, "退出登录", () -> {
            cloud.logout();
            summary.setText("已退出登录");
            email.setText("");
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
                RainSnapshot current=cloud.snapshot;
                if(current!=null && current.node.equals(node()))return;
                online = false;
                if(summary!=null)summary.setText("请读取当前设备参数");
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

        summary=label(device,"登录后读取设备状态",16);
        button(device,"返回药箱端",()->{if(!busy)finish();else note("请等待读取完成。");});
        LinearLayout control = card(page, "空箱测试");
        label(control, "云端和硬件链路均在线时可用。仅限空箱测试，请现场核对实际动作。", 15);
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
        log = label(diagnostics, cloud.signedIn()?"正在读取设备":"等待登录", 14);
        log.setTextIsSelectable(true);
        if(cloud.signedIn())perform(this::loadNodes);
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
                    if (!inspect(selected).connected) {
                        note("设备离线，已取消提醒设置。");
                        return;
                    }
                    JSONObject parameters = new JSONObject().put(key, requested);
                    cloud.request("PUT", cloud.path("params", selected),
                        new JSONObject().put("Medication_Plan", parameters), true);
                    note(label + "提醒设置已提交，正在读取云端状态。");
                    RainSnapshot result = inspect(selected);
                    Boolean actual = "Notify_User_One".equals(key)?result.firstReminder:result.secondReminder;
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

    private void confirm(String title, String name, Object value) {
        String selected = node();
        new AlertDialog.Builder(this).setTitle(title)
            .setMessage("目标设备：" + selected + "\n操作可能使药箱运动。请用空药箱测试。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认下发", (dialog, which) -> perform(() -> {
                RainSnapshot before=inspect(selected);
                if (!before.connected || !before.linkUp()) {
                    note("云端或硬件链路不可用，已取消下发。");
                    return;
                }
                JSONObject parameters = new JSONObject().put(name, value);
                cloud.request("PUT", cloud.path("params", selected),
                    new JSONObject().put("Medication_Plan", parameters), true);
                note("云端已接受命令，请观察实物确认是否执行。");
                if ("Open_Box".equals(name)) {
                    for(int attempt=0;attempt<3;attempt++){
                        Thread.sleep(1200);
                        RainSnapshot next=inspect(selected);
                        if(!next.connected || !next.linkUp() || !next.session.equals(before.session))break;
                        if(next.selected() && next.receiptSlot==(Integer)value && !next.receiptId.equals(before.receiptId)){
                            note("读到新的同档位选格回执，请核对实物。");
                            return;
                        }
                    }
                    note("未读到可核对的新回执，请刷新查看。未重复下发。");
                }
            })).show();
    }

    private void loadNodes() throws Exception {
        JSONArray nodes = cloud.request("GET", "/user/nodes", null, true).getJSONArray("nodes");
        String[] ids = new String[nodes.length()];
        for (int i = 0; i < ids.length; i++) ids[i] = nodes.getString(i);
        RainSnapshot prior=cloud.snapshot;
        int index=prior==null?-1:java.util.Arrays.asList(ids).indexOf(prior.node);
        if(index<0)cloud.snapshot=null;
        runOnUiThread(() -> {
            online=false;
            options(devices,ids);
            if(index>=0)devices.setSelection(index);
            clearReminders();
            summary.setText(ids.length==0?"账号下没有设备":"请选择设备并读取参数");
        });
        note("已读取 "+ids.length+" 台设备");
        if(ids.length==1 || index>=0)inspect(ids[Math.max(0,index)]);
    }

    private RainSnapshot inspect(String selected) throws Exception {
        RainSnapshot latest=cloud.read(selected);
        runOnUiThread(() -> {
            if(isDestroyed() || !selected.equals(node()))return;
            online=latest.connected;
            reminderOneValue=latest.firstReminder;
            reminderTwoValue=latest.secondReminder;
            summary.setText(latest.summary());
            update();
        });
        note(latest.connectivity()+"\n"+latest.diagnostics()+"\n云端参数快照\n"+new JSONObject(latest.raw).toString(2));
        return latest;
    }
    private interface Task { void run() throws Exception; }

    private void perform(Task task) {
        busy = true;
        update();
        cloud.worker.execute(() -> {
            try {
                task.run();
            } catch (Exception failure) {
                String message = failure instanceof JSONException ? "云端响应格式与接口约定不符。" : failure.getLocalizedMessage();
                runOnUiThread(()->{
                    online=false;
                    summary.setText("读取或操作失败，请重试。");
                    clearReminders();
                });
                note("失败 · " + message);
            } finally {
                runOnUiThread(() -> { busy = false; update(); });
            }
        });
    }

    private void update() {
        boolean signedIn = cloud.signedIn();
        login.setEnabled(!busy && !signedIn);
        logout.setEnabled(!busy && signedIn);
        reload.setEnabled(!busy && signedIn);
        read.setEnabled(!busy && signedIn && !node().isEmpty());
        RainSnapshot snapshot=cloud.snapshot;
        boolean ready=!busy && online && snapshot!=null && snapshot.node.equals(node()) && snapshot.linkUp();
        send.setEnabled(ready);
        trigger.setEnabled(ready);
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

}
