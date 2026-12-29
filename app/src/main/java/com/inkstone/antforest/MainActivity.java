package com.inkstone.antforest;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/** 控制台：权限、手动执行、定时计划、调试入口。 */
public class MainActivity extends Activity implements Logs.Sink {

    private static final int REQ_CAPTURE = 1001;
    private static final int REQ_NOTIF = 1002;

    private TextView statusView;
    private TextView scheduleView;
    private TextView logView;
    private ScrollView logScroll;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("森林收割机");

        // 开关状态从配置恢复
        Config.collectFriends = Prefs.collectFriends(this);
        Config.collectRewards = Prefs.collectRewards(this);
        Config.browseTasks = Prefs.browseTasks(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("森林收割机");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setTextSize(13);
        statusView.setPadding(0, dp(6), 0, dp(10));
        root.addView(statusView);

        root.addView(button("① 开启无障碍服务", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Throwable t) {
                Logs.i("打开无障碍设置失败: " + t);
            }
        }));
        root.addView(button("② 授权截图（重启手机后需重授）", v -> requestCapture()));
        root.addView(button("③ 立即收能量", v -> ForestEngine.start(getApplicationContext())));
        root.addView(button("停止", v -> ForestEngine.stop()));

        CheckBox cbFriends = new CheckBox(this);
        cbFriends.setText("收好友能量（找能量 + 一键收）");
        cbFriends.setChecked(Config.collectFriends);
        cbFriends.setOnCheckedChangeListener((b, c) -> {
            Config.collectFriends = c;
            Prefs.setCollectFriends(this, c);
        });
        root.addView(cbFriends);

        CheckBox cbRewards = new CheckBox(this);
        cbRewards.setText("领「领奖励」里的每日奖励");
        cbRewards.setChecked(Config.collectRewards);
        cbRewards.setOnCheckedChangeListener((b, c) -> {
            Config.collectRewards = c;
            Prefs.setCollectRewards(this, c);
        });
        root.addView(cbRewards);

        CheckBox cbTasks = new CheckBox(this);
        cbTasks.setText("做「支付宝内」活动（站外的自动跳过）");
        cbTasks.setChecked(Config.browseTasks);
        cbTasks.setOnCheckedChangeListener((b, c) -> {
            Config.browseTasks = c;
            Prefs.setBrowseTasks(this, c);
        });
        root.addView(cbTasks);

        // ---------------- 定时 ----------------
        TextView secTitle = new TextView(this);
        secTitle.setText("定时收取");
        secTitle.setTypeface(Typeface.DEFAULT_BOLD);
        secTitle.setPadding(0, dp(14), 0, dp(4));
        root.addView(secTitle);

        scheduleView = new TextView(this);
        scheduleView.setTextSize(13);
        scheduleView.setPadding(0, 0, 0, dp(6));
        root.addView(scheduleView);

        root.addView(button("设定每天执行时间", v -> pickTime()));

        LinearLayout delayRow = new LinearLayout(this);
        delayRow.setOrientation(LinearLayout.HORIZONTAL);
        delayRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView delayLabel = new TextView(this);
        delayLabel.setText("随机延迟上限（分钟）：");
        delayLabel.setTextSize(13);
        delayRow.addView(delayLabel);
        EditText delayInput = new EditText(this);
        delayInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        delayInput.setText(String.valueOf(Prefs.maxDelayMin(this)));
        delayInput.setTextSize(13);
        delayInput.setWidth(dp(90));
        delayRow.addView(delayInput);
        root.addView(delayRow);

        CheckBox cbSched = new CheckBox(this);
        cbSched.setText("启用定时（到点后随机延迟再执行）");
        cbSched.setChecked(Prefs.schedEnabled(this));
        cbSched.setOnCheckedChangeListener((b, c) -> {
            Prefs.setSchedEnabled(this, c);
            int delay = parseInt(delayInput.getText().toString(), 15);
            Prefs.setMaxDelayMin(this, delay);
            if (c) {
                Scheduler.schedule(this);
            } else {
                Scheduler.cancel(this);
            }
            render();
        });
        root.addView(cbSched);

        // ---------------- 免锁屏 ----------------
        TextView secLock = new TextView(this);
        secLock.setText("免锁屏（取消锁屏，屏幕可正常熄灭）");
        secLock.setTypeface(Typeface.DEFAULT_BOLD);
        secLock.setPadding(0, dp(14), 0, dp(4));
        root.addView(secLock);

        TextView lockState = new TextView(this);
        lockState.setTextSize(13);
        lockState.setPadding(0, 0, 0, dp(6));
        lockState.setText("当前：" + NoLock.describe(this));
        root.addView(lockState);

        root.addView(button("切换免锁屏（开 / 关）", v -> {
            boolean turnOn = !NoLock.isOn(this);
            String err = NoLock.set(this, turnOn);
            String msg = err == null
                    ? (turnOn ? "免锁屏：已开启（屏幕可正常熄灭，唤醒后不用解锁）"
                              : "免锁屏：已关闭（唤醒需要解锁）")
                    : err;
            lockState.setText("当前：" + NoLock.describe(this) + (err == null ? "" : "\n" + err));
            // 状态栏图标颜色跟随免锁屏状态：开=琥珀色，关=白色
            ScreenCaptureService.refreshNotification(this);
            try {
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
            render();
        }));

        TextView lockHint = new TextView(this);
        lockHint.setTextSize(11);
        lockHint.setTextColor(Color.GRAY);
        lockHint.setText("说明：系统规定只有「未设置锁屏密码」时才能完全关闭锁屏。"
                + "若显示被忽略，请到 设置 → 安全 → 锁屏密码 里选「无」。"
                + "定时到点时程序会自动点亮屏幕并在收取结束后松开，平时屏幕正常熄灭，不额外耗电。");
        lockHint.setPadding(0, dp(4), 0, dp(8));
        root.addView(lockHint);

        // ---------------- 调试 ----------------
        root.addView(button("抓取控件树（调试）", v -> {
            ForestAccessibilityService s = ForestAccessibilityService.get();
            if (s == null) {
                Logs.i("无障碍服务未连接");
                return;
            }
            s.dumpTree();
        }));
        root.addView(button("保存一帧调试截图（调试）", v -> saveDebugShot()));

        TextView hint = new TextView(this);
        hint.setTextSize(11);
        hint.setTextColor(Color.GRAY);
        hint.setPadding(0, dp(8), 0, dp(6));
        hint.setText("日志同时输出到 logcat（tag: AntForest）。定时执行需要：无障碍已开 + 截图授权有效 + 手机能解锁。");
        root.addView(hint);

        logView = new TextView(this);
        logView.setTextSize(10);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(Color.parseColor("#222222"));

        logScroll = new ScrollView(this);
        logScroll.addView(logView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(logScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView page = new ScrollView(this);
        page.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(page);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
        }
        render();
        Logs.addSink(this);

        // 若已启用定时但没有登记下一次时间，补登记
        if (Prefs.schedEnabled(this) && Prefs.nextTrigger(this) <= 0) {
            Scheduler.schedule(this);
        }
    }

    private void pickTime() {
        TimePickerDialog d = new TimePickerDialog(this, (view, hour, minute) -> {
            Prefs.setTime(this, hour, minute);
            Logs.i(String.format(Locale.US, "定时时间设为 %02d:%02d", hour, minute));
            if (Prefs.schedEnabled(this)) {
                Scheduler.schedule(this);
            }
            render();
        }, Prefs.hour(this), Prefs.minute(this), true);
        d.show();
    }

    private int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private void requestCapture() {
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Throwable t) {
            Logs.i("请求截图权限失败: " + t);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) {
            return;
        }
        if (resultCode != RESULT_OK || data == null) {
            Logs.i("用户拒绝了截图授权");
            return;
        }
        Intent svc = new Intent(this, ScreenCaptureService.class);
        svc.putExtra(ScreenCaptureService.EXTRA_CODE, resultCode);
        svc.putExtra(ScreenCaptureService.EXTRA_DATA, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        Logs.i("截图授权成功，采集服务启动中");
        new android.os.Handler(getMainLooper()).postDelayed(
                () -> Logs.i("采集状态：" + (ScreenCaptureService.isReady() ? "已就绪" : "未就绪（可再点一次授权）")),
                2500);
    }

    private void saveDebugShot() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            Logs.i("当前没有屏幕帧，先授权截图");
            return;
        }
        try {
            File dir = getExternalFilesDir("shots");
            if (dir == null) {
                dir = getFilesDir();
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, "shot_" + System.currentTimeMillis() + ".png");
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            Logs.i("调试截图已保存 " + f.getAbsolutePath());
        } catch (Throwable t) {
            Logs.i("保存截图失败: " + t);
        } finally {
            bmp.recycle();
        }
    }

    private Button button(String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private void render() {
        boolean acc = ForestAccessibilityService.get() != null;
        boolean cap = ScreenCaptureService.isReady();
        String ver = "?";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable ignored) {
        }
        statusView.setText("版本 " + ver
                + " ｜ 无障碍：" + (acc ? "已连接" : "未连接")
                + " ｜ 采集：" + (cap ? "就绪" : "未就绪")
                + " ｜ 任务：" + (ForestEngine.isRunning() ? "运行中" : "空闲"));

        String base = String.format(Locale.US, "%02d:%02d", Prefs.hour(this), Prefs.minute(this));
        scheduleView.setText("基准时间 " + base
                + " ｜ 随机延迟 0~" + Prefs.maxDelayMin(this) + " 分钟"
                + "\n下次执行：" + (Prefs.schedEnabled(this) ? Scheduler.describeNext(this) : "未启用"));

        StringBuilder sb = new StringBuilder();
        for (String line : Logs.snapshot()) {
            sb.append(line).append('\n');
        }
        logView.setText(sb.toString());
        logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    @Override
    public void onLog(String line) {
        runOnUiThread(this::render);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Logs.addSink(this);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Logs.removeSink(this);
    }
}
