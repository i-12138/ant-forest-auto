package com.inkstone.antforest;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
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

/** 控制台：自动准备（①无障碍 ②截图）、手动执行、功能开关、定时计划、免锁屏、调试入口。 */
public class MainActivity extends Activity implements Logs.Sink {

    private static final int REQ_NOTIF = 1002;

    private TextView statusView;
    private TextView scheduleView;
    private TextView lockState;
    private TextView logView;
    private ScrollView logScroll;
    private EditText delayInput;
    private CheckBox cbSched;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("森林收割机");

        // 开关状态从配置恢复（三个功能互相独立）
        Prefs.loadIntoConfig(this);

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

        // ---------------- 自动准备（步骤 1 / 2 全自动） ----------------
        root.addView(button("一键自动准备 ① + ② 并立即收取", v -> {
            Logs.i("手动开始：自动准备无障碍 + 截图授权");
            AutoPrep.prepareAndCollect(this);
        }));

        TextView prepHint = new TextView(this);
        prepHint.setTextSize(11);
        prepHint.setTextColor(Color.GRAY);
        prepHint.setText("① 无障碍服务、② 截图授权都会自动完成（截图确认弹窗由本应用的无障碍服务自动点「立即开始」）。"
                + "\n① 需要一次 adb 授权：" + (AutoPrep.hasWriteSecureSettings(this)
                    ? "已具备 WRITE_SECURE_SETTINGS ✅" : "缺少 WRITE_SECURE_SETTINGS")
                + "\n启用定时后，平时不会执行这两步、也不占用屏幕采集（省电），到点才自动执行。");
        prepHint.setPadding(0, dp(2), 0, dp(8));
        root.addView(prepHint);

        root.addView(button("① 手动：打开系统无障碍设置（备用）", v -> AutoPrep.openAccessibilitySettings(this)));
        root.addView(button("② 手动：申请截图授权（备用）", v -> AutoPrep.requestCaptureAuto(this)));
        root.addView(button("悬浮窗权限（后台自动执行需要）", v -> AutoPrep.openOverlaySettings(this)));
        root.addView(button("停止任务", v -> ForestEngine.stop()));

        // ---------------- 三个功能开关 ----------------
        TextView secFn = new TextView(this);
        secFn.setText("功能开关（三个互相独立）");
        secFn.setTypeface(Typeface.DEFAULT_BOLD);
        secFn.setPadding(0, dp(14), 0, dp(2));
        root.addView(secFn);

        CheckBox cbFriends = new CheckBox(this);
        cbFriends.setText("① 收好友能量");
        cbFriends.setChecked(Config.collectFriends);
        cbFriends.setOnCheckedChangeListener((b, c) -> {
            Config.collectFriends = c;
            Prefs.setCollectFriends(this, c);
            Logs.i(c ? "已开启：收好友能量（找能量 → 一键收）" : "已关闭：不收好友能量，只收自己的");
        });
        root.addView(cbFriends);

        CheckBox cbRewards = new CheckBox(this);
        cbRewards.setText("② 领每日奖励");
        cbRewards.setChecked(Config.collectRewards);
        cbRewards.setOnCheckedChangeListener((b, c) -> {
            Config.collectRewards = c;
            Prefs.setCollectRewards(this, c);
            Logs.i(c ? "已开启：领每日奖励（面板里点「领取」直接到账）"
                     : "已关闭：不做任何「领取」动作");
        });
        root.addView(cbRewards);

        CheckBox cbTasks = new CheckBox(this);
        cbTasks.setText("③ 做支付宝内活动");
        cbTasks.setChecked(Config.browseTasks);
        cbTasks.setOnCheckedChangeListener((b, c) -> {
            Config.browseTasks = c;
            Prefs.setBrowseTasks(this, c);
            Logs.i(c ? "已开启：做支付宝内活动（去看看/逛一逛/抽奖，跳出支付宝的自动跳过并拉黑）"
                     : "已关闭：不点任何会跳转的活动项");
        });
        root.addView(cbTasks);

        TextView fnHint = new TextView(this);
        fnHint.setTextSize(11);
        fnHint.setTextColor(Color.GRAY);
        fnHint.setText("界限说明："
                + "\n• ② 只处理「领取」这类点了就直接到账、不离开面板的按钮；"
                + "\n• ③ 只处理「去看看 / 逛一逛 / 去参与 / 去抽奖」这类会跳页的活动，跳出支付宝立即返回并跳过；"
                + "\n• ② 和 ③ 都关 → 完全不打开奖励面板；只开 ③ → 面板照开，但一个「领取」都不点。");
        fnHint.setPadding(0, dp(2), 0, dp(6));
        root.addView(fnHint);

        CheckBox cbPower = new CheckBox(this);
        cbPower.setText("省电：只在本轮收取时取帧");
        cbPower.setChecked(Config.captureOnDemand);
        cbPower.setOnCheckedChangeListener((b, c) -> {
            Config.captureOnDemand = c;
            Prefs.setCaptureOnDemand(this, c);
            Logs.i(c ? "省电模式：任务结束就释放屏幕采集，下次到点再自动申请"
                     : "常驻模式：截图授权后一直保持采集（更耗电，但不用每次申请）");
        });
        root.addView(cbPower);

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
        delayInput = new EditText(this);
        delayInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        delayInput.setText(String.valueOf(Prefs.maxDelayMin(this)));
        delayInput.setTextSize(13);
        delayInput.setWidth(dp(90));
        delayRow.addView(delayInput);
        root.addView(delayRow);

        cbSched = new CheckBox(this);
        cbSched.setText("启用定时（到点后随机延迟再执行）");
        cbSched.setChecked(Prefs.schedEnabled(this));
        cbSched.setOnCheckedChangeListener((b, c) -> {
            Prefs.setSchedEnabled(this, c);
            int delay = parseInt(delayInput.getText().toString(), 15);
            Prefs.setMaxDelayMin(this, delay);
            if (c) {
                Scheduler.schedule(this);
                Logs.i("定时已启用：平时不执行 ①②、不占用屏幕采集，到点自动执行");
            } else {
                Scheduler.cancel(this);
            }
            render();
        });
        root.addView(cbSched);

        // ---------------- 免锁屏 ----------------
        TextView secLock = new TextView(this);
        secLock.setText("免锁屏（开 = 不用解锁；关 = 恢复锁屏/密码）");
        secLock.setTypeface(Typeface.DEFAULT_BOLD);
        secLock.setPadding(0, dp(14), 0, dp(4));
        root.addView(secLock);

        lockState = new TextView(this);
        lockState.setTextSize(13);
        lockState.setPadding(0, 0, 0, dp(6));
        lockState.setText("当前：" + NoLock.describe(this));
        root.addView(lockState);

        root.addView(button("切换免锁屏（开 / 关）", v -> toggleNoLock()));
        root.addView(button("立即锁屏验证（看是否要密码）", v -> {
            boolean ok = NoLock.lockNow(this);
            String msg = ok ? "已锁屏：现在应该需要密码/图案解锁（关闭免锁屏时）"
                            : "锁屏动作失败：需要无障碍服务在运行（Android 9+）";
            toast(msg);
        }));
        root.addView(button("系统「安全 / 锁屏密码」设置", v -> NoLock.openSecuritySettings(this)));

        TextView lockHint = new TextView(this);
        lockHint.setTextSize(11);
        lockHint.setTextColor(Color.GRAY);
        lockHint.setText("开关两个方向都会真的生效：打开 = 关掉锁屏（有密码时自动改用「常亮锁」，屏幕不熄灭就不会要求解锁）；"
                + "关闭 = 立刻释放常亮锁并把 lockscreen.disabled 写回 0，屏幕恢复正常熄灭，唤醒必须输密码。"
                + "\n系统规定「有锁屏密码」时 lockscreen.disabled 一定被忽略，所以有密码的机器走常亮锁这条路。"
                + "\n需要一次 adb 授权：adb shell pm grant com.inkstone.antforest android.permission.WRITE_SECURE_SETTINGS");
        lockHint.setPadding(0, dp(4), 0, dp(8));
        root.addView(lockHint);

        // ---------------- 到点自动解锁（真锁屏） ----------------
        TextView secUnlock = new TextView(this);
        secUnlock.setText("到点自动解锁（真锁屏，最省电）");
        secUnlock.setTypeface(Typeface.DEFAULT_BOLD);
        secUnlock.setPadding(0, dp(14), 0, dp(4));
        root.addView(secUnlock);

        LinearLayout pinRow = new LinearLayout(this);
        pinRow.setOrientation(LinearLayout.HORIZONTAL);
        pinRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText pinInput = new EditText(this);
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        pinInput.setHint("锁屏 PIN");
        pinInput.setTextSize(13);
        pinInput.setText(Prefs.pin(this));
        pinRow.addView(pinInput, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button savePin = button("保存", v -> {
            String p = pinInput.getText().toString().trim();
            if (p.length() < 4) {
                toast("PIN 至少 4 位");
                return;
            }
            Prefs.setPin(this, p);
            Logs.i("已保存锁屏 PIN（" + p.length() + " 位，仅存本机）");
            toast("已保存。勾选「到点自动解锁」并把免锁屏关掉即可");
            render();
        });
        pinRow.addView(savePin);
        Button clearPin = button("清除", v -> {
            Prefs.setPin(this, "");
            pinInput.setText("");
            Logs.i("已清除本机保存的 PIN");
            render();
        });
        pinRow.addView(clearPin);
        root.addView(pinRow);

        CheckBox cbAutoUnlock = new CheckBox(this);
        cbAutoUnlock.setText("到点自动解锁（平时真锁屏，到点用无障碍输 PIN）");
        cbAutoUnlock.setChecked(Prefs.autoUnlock(this));
        cbAutoUnlock.setOnCheckedChangeListener((b, c) -> {
            Prefs.setAutoUnlock(this, c);
            if (c) {
                if (!Prefs.hasPin(this)) {
                    toast("请先保存锁屏 PIN");
                }
                // 这个模式的前提是"真锁屏"，所以顺手把免锁屏（常亮锁）关掉
                if (NoLock.isOn(this)) {
                    NoLock.set(this, false);
                }
                Logs.i("已启用：到点自动解锁（真锁屏 + 无障碍输 PIN）");
            } else {
                Logs.i("已关闭：到点自动解锁");
            }
            render();
        });
        root.addView(cbAutoUnlock);

        root.addView(button("测试：锁屏 → 5 秒后自动解锁", v -> {
            if (!Prefs.hasPin(this)) {
                toast("请先保存锁屏 PIN");
                return;
            }
            toast("5 秒后锁屏并用保存的 PIN 自动解锁，看日志确认");
            KeyguardUnlock.selfTest(getApplicationContext(), 5000L);
        }));

        TextView unlockHint = new TextView(this);
        unlockHint.setTextSize(11);
        unlockHint.setTextColor(Color.GRAY);
        unlockHint.setText("原理：平时保持系统真锁屏（最省电，屏幕正常熄灭）；定时到点先点亮屏幕，"
                + "若停在「滑动解锁」就上滑，再逐位点击锁屏键盘输入本机保存的 PIN，解锁成功后开始收取，"
                + "收取结束自动锁回去。"
                + "\nPIN 只存在本机 SharedPreferences，manifest 已关闭 allowBackup（不会进云备份）；"
                + "需要无障碍服务在运行（手势注入）。"
                + "\n这条路径不需要常亮锁，也不需要伪造距离传感器（sensorservice 只接受系统进程上报）。");
        unlockHint.setPadding(0, dp(4), 0, dp(8));
        root.addView(unlockHint);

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

        // ---------------- 假常亮实验 ----------------
        TextView secFake = new TextView(this);
        secFake.setText("假常亮实验");
        secFake.setTypeface(Typeface.DEFAULT_BOLD);
        secFake.setPadding(0, dp(14), 0, dp(2));
        root.addView(secFake);

        root.addView(button("实验A：假熄屏 15 秒（面板能否真关）", v -> {
            String r = FakeScreen.experimentProximity(this, 15000);
            Logs.i("[实验A] " + r);
            toast(r + "\n看 dumpsys power 里 mWakefulness 与 Display Power state");
        }));
        root.addView(button("实验B：压暗 15 秒（亮度 → 0）", v -> {
            boolean ok = FakeScreen.dim(this);
            toast(ok ? "已压暗 15 秒（看屏幕是否几乎全黑）"
                     : "压暗失败：需要 WRITE_SETTINGS（adb: appops set "
                       + getPackageName() + " WRITE_SETTINGS allow）");
            new android.os.Handler(getMainLooper()).postDelayed(() -> {
                FakeScreen.restore(this);
                toast("亮度已恢复");
            }, 15000);
        }));

        TextView fakeHint = new TextView(this);
        fakeHint.setTextSize(11);
        fakeHint.setTextColor(Color.GRAY);
        fakeHint.setText("说明：真正的「面板断电但系统认为亮着」只有 PROXIMITY_SCREEN_OFF 唤醒锁这一条路"
                + "（实验A 验证 ROM 是否放行）；不依赖系统私有行为的是实验B：常亮锁 + 亮度压到最低，"
                + "距离传感器检测到有人靠近就恢复亮度。"
                + "\n压暗需要一次 adb 授权：adb shell appops set " + getPackageName() + " WRITE_SETTINGS allow");
        fakeHint.setPadding(0, dp(4), 0, dp(8));
        root.addView(fakeHint);

        TextView hint = new TextView(this);
        hint.setTextSize(11);
        hint.setTextColor(Color.GRAY);
        hint.setPadding(0, dp(8), 0, dp(6));
        hint.setText("日志同时输出到 logcat（tag: AntForest）。定时执行需要：定时已启用 + 悬浮窗权限（后台拉起界面）+ 设备到点可解锁。");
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

        // 若已启用定时但没有登记下一次时间，补登记（只是排闹钟，不做 ①②，不耗电）
        if (Prefs.schedEnabled(this) && Prefs.nextTrigger(this) <= 0) {
            Scheduler.schedule(this);
        }
    }

    private void toggleNoLock() {
        boolean turnOn = !NoLock.isOn(this);
        NoLock.Result r = NoLock.set(this, turnOn);
        Logs.i("免锁屏切换 → " + (turnOn ? "开" : "关") + "：" + r.text.replace('\n', ' '));
        if (turnOn && r.ok) {
            // 立刻收起系统锁屏，让"免锁屏"当场可见
            AutoPrep.dismissKeyguardIfLocked(this);
        }
        if (!turnOn && r.ok) {
            Logs.i("已恢复锁屏；可点「立即锁屏验证」确认是否已经需要密码");
        }
        ScreenCaptureService.refreshNotification(this);
        toast(r.text);
        render();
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

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != AutoPrep.REQ_CAPTURE) {
            return;
        }
        boolean submitted = AutoPrep.handleCaptureResult(this, resultCode, data);
        if (!submitted) {
            Logs.i("截图授权未完成；若已勾选「省电」，下一次收取会再次自动申请");
            return;
        }
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            Logs.i("采集状态：" + (ScreenCaptureService.isReady() ? "已就绪" : "未就绪（可再点一次授权）"));
            render();
        }, 2500);
    }

    private void saveDebugShot() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            Logs.i("当前没有屏幕帧，先完成截图授权");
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

    private void toast(String text) {
        try {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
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
                + " ｜ ①无障碍：" + (acc ? "已连接" : "未连接")
                + " ｜ ②采集：" + (cap ? "就绪" : "未取帧")
                + " ｜ 任务：" + (ForestEngine.isRunning() ? "运行中" : "空闲")
                + "\n开关：好友=" + onOff(Config.collectFriends)
                + " 每日奖励=" + onOff(Config.collectRewards)
                + " 站内活动=" + onOff(Config.browseTasks)
                + " 省电=" + onOff(Config.captureOnDemand));

        String base = String.format(Locale.US, "%02d:%02d", Prefs.hour(this), Prefs.minute(this));
        scheduleView.setText("基准时间 " + base
                + " ｜ 随机延迟 0~" + Prefs.maxDelayMin(this) + " 分钟"
                + "\n下次执行：" + (Prefs.schedEnabled(this) ? Scheduler.describeNext(this) : "未启用")
                + (Prefs.schedEnabled(this) ? "\n（平时不执行 ①②、不取帧；到点自动执行并自动排下一天）" : ""));

        if (lockState != null) {
            String mech = NoLock.activeMechanism(this);
            lockState.setText("当前：" + NoLock.describe(this)
                    + "\n生效方式：" + (mech == null ? "无" : ("wake".equals(mech) ? "常亮锁" : "系统开关"))
                    + " ｜ 常亮锁：" + (KeepAwakeService.isRunning() ? "运行中" : "未运行")
                    + "\nlockscreen.disabled：System=" + NoLock.systemValue(this)
                    + " Secure=" + NoLock.secureValue(this)
                    + " ｜ 设备密码：" + (NoLock.isDeviceSecure(this) ? "有" : "无"));
        }

        StringBuilder sb = new StringBuilder();
        for (String line : Logs.snapshot()) {
            sb.append(line).append('\n');
        }
        logView.setText(sb.toString());
        logScroll.post(() -> logScroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    private static String onOff(boolean b) {
        return b ? "开" : "关";
    }

    @Override
    public void onLog(String line) {
        runOnUiThread(this::render);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Prefs.loadIntoConfig(this);
        Logs.addSink(this);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Logs.removeSink(this);
    }
}
