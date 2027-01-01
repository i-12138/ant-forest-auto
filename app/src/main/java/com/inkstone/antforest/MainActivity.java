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
    private TextView keepAliveView;
    private Button skipListBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Logs.attach(getApplicationContext());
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
        // 应用常驻后台时的退出入口（通知栏里也有同样两个动作）
        root.addView(button("退出程序（停任务 + 停采集 + 关无障碍）", v -> {
            AutoPrep.exitProgram(this);
            toast("已退出：任务与采集已停止，无障碍已关闭");
            finishAffinity();
        }));

        // ---------------- 功能开关 ----------------
        TextView secFn = new TextView(this);
        secFn.setText("功能开关（各自独立）");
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

        CheckBox cbDraw = new CheckBox(this);
        cbDraw.setText("④ 去抽奖（森林首页右上角「1t」抽奖页）");
        cbDraw.setChecked(Config.drawTasks);
        cbDraw.setOnCheckedChangeListener((b, c) -> {
            Config.drawTasks = c;
            Prefs.setDrawTasks(this, c);
            Logs.i(c ? "已开启：去抽奖（点首页「1t」挂件进抽奖页，有大黄按钮就点，直到次数用完）"
                     : "已关闭：不进抽奖页");
        });
        root.addView(cbDraw);

        CheckBox cbRain = new CheckBox(this);
        cbRain.setText("⑤ 自动玩能量雨（奖励面板「玩一场能量雨」，实时点下落能量球）");
        cbRain.setChecked(Config.collectRain);
        cbRain.setOnCheckedChangeListener((b, c) -> {
            Config.collectRain = c;
            Prefs.setCollectRain(this, c);
            Logs.i(c ? "已开启：自动玩能量雨（进能量雨页 → 立即开启 → 实时识别并点击下落能量球）"
                     : "已关闭：不玩能量雨");
        });
        root.addView(cbRain);

        TextView fnHint = new TextView(this);
        fnHint.setTextSize(11);
        fnHint.setTextColor(Color.GRAY);
        fnHint.setText("界限说明："
                + "\n• ② 只做「点一下就直接到账」的领取（立即领取/领取）；"
                + "\n• 需要跳转页面、弹活动插屏、跳外部 App 的活动一律不做（去看看/逛一逛/去参与 连点都不点），"
                + "并记入「不做的活动」名单，以后也跳过；"
                + "\n• ④ 走独立的抽奖页：森林首页右上角「1t」挂件（红色角标是剩余次数）→ 页内大黄按钮连抽，"
                + "「还有 N 次机会」读到 0 或次数不再减少就返回森林；"
                + "\n• ⑤ 能量雨：奖励面板「玩一场能量雨」→ 立即开启 → 游戏期间在本应用内实时取帧（约 16 帧/秒）"
                + "识别亮黄绿色下落能量球并逐个点击 → 结算页只读分数，点一次返回箭头回森林（不点「送TA机会」）；"
                + "没有入口/没有次数就跳过；"
                + "\n• ② 关 → 不打开奖励面板（⑤ 会自己打开）；④ 关 → 完全不进抽奖页；三者互不影响。");
        fnHint.setPadding(0, dp(2), 0, dp(6));
        root.addView(fnHint);

        skipListBtn = button("清空「不做的活动」名单", v -> {
            Prefs.clearExternalTasks(this);
            Logs.i("已清空「不做的活动」名单，下次会重新尝试这些活动");
            toast("已清空「不做的活动」名单");
            render();
        });
        root.addView(skipListBtn);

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

        // 复现"锁屏 + 支付宝已关闭"的定时场景：走与真实定时完全相同的广播路径
        root.addView(button("测试：3 分钟后触发一次（模拟定时）", v -> {
            Scheduler.scheduleOnce(this, 3 * 60 * 1000L);
            toast("已安排 3 分钟后触发；可先把支付宝划掉、按电源键锁屏，观察它能否自己跑起来");
            render();
        }));

        // ---------------- 后台保活（EMUI 电池供电 + 锁屏时能否唤起的关键） ----------------
        TextView secKeep = new TextView(this);
        secKeep.setText("后台保活（华为 EMUI 必看）");
        secKeep.setTypeface(Typeface.DEFAULT_BOLD);
        secKeep.setPadding(0, dp(14), 0, dp(4));
        root.addView(secKeep);

        keepAliveView = new TextView(this);
        keepAliveView.setTextSize(13);
        keepAliveView.setPadding(0, 0, 0, dp(6));
        root.addView(keepAliveView);

        root.addView(button("① 加入电池优化白名单（忽略电池优化）", v -> requestIgnoreBattery()));
        root.addView(button("② 打开本应用系统设置（找「应用启动管理」入口）", v -> openAppSystemSettings()));

        TextView keepHint = new TextView(this);
        keepHint.setTextSize(11);
        keepHint.setTextColor(Color.GRAY);
        keepHint.setText("真机结论（EMUI Android 10，2026-12-31）：插着电脑/充电时定时能拉起，拔线锁屏后拉不起，"
                + "系统日志里是 hwPS_PopupBackgroundWindowHelper … CHECK_RESULT:DENY（系统拦截了锁屏闹钟唤起界面）。"
                + "\n请手动完成一次：设置 → 应用 → 应用启动管理 → 森林收割机 → 关闭「自动管理」，"
                + "打开「自启动 / 关联启动 / 后台活动」三项。"
                + "常用路径：本应用系统设置 → 耗电详情 → 应用启动管理。这个开关 App 无权自己改。");
        keepHint.setPadding(0, dp(2), 0, dp(8));
        root.addView(keepHint);

        // ---------------- 到点自动解锁（本应用唯一的解锁方式） ----------------
        TextView secUnlock = new TextView(this);
        secUnlock.setText("到点自动解锁（保持真锁屏，最省电）");
        secUnlock.setTypeface(Typeface.DEFAULT_BOLD);
        secUnlock.setPadding(0, dp(14), 0, dp(4));
        root.addView(secUnlock);

        lockState = new TextView(this);
        lockState.setTextSize(13);
        lockState.setPadding(0, 0, 0, dp(6));
        lockState.setText("到点自动解锁：" + (Prefs.hasPin(this) ? "已就绪（PIN 已保存）" : "未启用（未保存 PIN）"));
        root.addView(lockState);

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
            Logs.i("已保存锁屏 PIN（" + p.length() + " 位，仅存本机）；到点将自动输 PIN 解锁");
            toast("已保存。保存后「到点自动解锁」立即生效（无需其它开关）");
            render();
        });
        pinRow.addView(savePin);
        Button clearPin = button("清除", v -> {
            Prefs.setPin(this, "");
            pinInput.setText("");
            Logs.i("已清除本机保存的 PIN（到点将无法自动解锁）");
            render();
        });
        pinRow.addView(clearPin);
        root.addView(pinRow);

        TextView unlockHint = new TextView(this);
        unlockHint.setTextSize(11);
        unlockHint.setTextColor(Color.GRAY);
        unlockHint.setText("原理：应用不做任何「免锁屏/常亮」处理 —— 屏幕该熄就熄，待机和普通手机一样；"
                + "定时到点先点亮屏幕，若停在「滑动解锁」就上滑，再逐位点击锁屏键盘输入本机保存的 PIN，"
                + "解锁成功后开始收取，跑完自动把屏幕锁回去。"
                + "\n保存 PIN 后本功能即生效，没有额外开关。"
                + "\nPIN 只存在本机 SharedPreferences，manifest 已关闭 allowBackup（不会进云备份）；"
                + "需要无障碍服务在运行（手势注入）。");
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

        // 已启用定时就重新排一次闹钟：升级安装（ACTION_PACKAGE_REPLACED）后系统会丢掉原闹钟，
        // 打开一次 App 即可保证"下次定时"仍然有效
        if (Prefs.schedEnabled(this)) {
            Scheduler.schedule(this);
        } else if (Prefs.nextTrigger(this) > 0) {
            Prefs.setNextTrigger(this, 0L);
        }
    }

    /** 用文本输入框设置时间，不用系统时钟盘（时钟盘在 adb/自动化场景下不好操作）。 */
    private void pickTime() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = dp(12);
        box.setPadding(pad, pad, pad, pad);

        final EditText hourInput = new EditText(this);
        hourInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        hourInput.setHint("时");
        hourInput.setText(String.valueOf(Prefs.hour(this)));
        hourInput.setTextSize(16);
        hourInput.setWidth(dp(80));
        box.addView(hourInput);
        TextView colon = new TextView(this);
        colon.setText(" : ");
        colon.setTextSize(16);
        box.addView(colon);
        final EditText minuteInput = new EditText(this);
        minuteInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        minuteInput.setHint("分");
        minuteInput.setText(String.valueOf(Prefs.minute(this)));
        minuteInput.setTextSize(16);
        minuteInput.setWidth(dp(80));
        box.addView(minuteInput);

        new android.app.AlertDialog.Builder(this)
                .setTitle("设定每天执行时间（24 小时制）")
                .setView(box)
                .setPositiveButton("确定", (dlg, which) -> {
                    int h = parseInt(hourInput.getText().toString(), Prefs.hour(this));
                    int m = parseInt(minuteInput.getText().toString(), Prefs.minute(this));
                    if (h < 0 || h > 23 || m < 0 || m > 59) {
                        toast("小时 0~23，分钟 0~59");
                        return;
                    }
                    Prefs.setTime(this, h, m);
                    Logs.i(String.format(Locale.US, "定时时间设为 %02d:%02d", h, m));
                    if (Prefs.schedEnabled(this)) {
                        Scheduler.schedule(this);
                    }
                    render();
                })
                .setNegativeButton("取消", null)
                .show();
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

    private boolean isIgnoringBattery() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(android.content.Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void requestIgnoreBattery() {
        try {
            if (isIgnoringBattery()) {
                toast("已在电池优化白名单中");
                return;
            }
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                toast("无法打开电池优化设置：" + t2);
            }
        }
    }

    private void openAppSystemSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            toast("无法打开系统设置：" + t);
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
                + " 能量雨=" + onOff(Config.collectRain)
                + " 省电=" + onOff(Config.captureOnDemand));

        String base = String.format(Locale.US, "%02d:%02d", Prefs.hour(this), Prefs.minute(this));
        scheduleView.setText("基准时间 " + base
                + " ｜ 随机延迟 0~" + Prefs.maxDelayMin(this) + " 分钟"
                + "\n下次执行：" + (Prefs.schedEnabled(this) ? Scheduler.describeNext(this) : "未启用")
                + (Prefs.schedEnabled(this) ? "\n（平时不执行 ①②、不取帧；到点自动执行并自动排下一天）" : ""));

        if (keepAliveView != null) {
            keepAliveView.setText("电池优化白名单：" + (isIgnoringBattery() ? "已加入 ✅" : "未加入（建议点下面 ① 加入）")
                    + "\n应用启动管理（自启动 / 关联启动 / 后台活动）：请在系统设置里确认三项都已打开"
                    + "\n全屏通知渠道：" + ScheduleReceiver.alarmChannelStatus(this));
        }
        if (skipListBtn != null) {
            int n = Prefs.externalTasks(this).size();
            skipListBtn.setText("清空「不做的活动」名单（已记 " + n + " 条，清空后可重试被跳过的活动）");
        }
        if (lockState != null) {
            lockState.setText("到点自动解锁：" + (Prefs.hasPin(this) ? "已就绪（PIN 已保存）" : "未启用（未保存 PIN）")
                    + " ｜ 设备密码：" + (NoLock.isDeviceSecure(this) ? "有" : "无")
                    + " ｜ 屏幕状态：保持真锁屏，平时正常熄灭");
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
