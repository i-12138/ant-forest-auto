package com.inkstone.antforest;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 定时唤醒界面 / 前台中转界面。
 *
 * 为什么所有定时动作都必须经过一个 Activity：
 *   Android 10 起禁止后台启动 Activity（本机 EMUI 实测：广播里 startActivity 被
 *   「Background activity start ... isBgStartWhitelisted: false」直接拦掉；
 *   而全屏意图通知只在锁屏/熄屏时才会自动拉起界面，解锁后再发只会变成普通通知）。
 *   之前代码"先解锁 → 再拉界面"，正好两头不靠：解锁后全屏通知不触发、直接启动又被拦，
 *   于是定时任务到点后什么都拉不起来。现在反过来：
 *
 *   闹钟到点（广播仍有短暂豁免 / 锁屏时全屏意图必达）
 *     → 立刻拉起本界面（showWhenLocked + turnScreenOn，锁屏上直接显示）
 *     → 本界面负责：自动输 PIN 解锁 → ① 无障碍 → ② 截图授权（弹窗由无障碍自动点允许）
 *     → **由本界面（前台）发起** 支付宝蚂蚁森林深链 → 启动引擎 → 退出
 *
 * 引擎运行期间需要重新打开森林时，也通过本界面（MODE_OPEN_FOREST）当前台中转。
 */
public class LaunchActivity extends Activity {

    public static final String EXTRA_MODE = "mode";
    public static final String MODE_SCHEDULE = "schedule";
    public static final String MODE_OPEN_FOREST = "open_forest";

    private static final String CH = "run";
    private static final int NOTIF = 2001;

    /** 本界面当前是否可见（定时广播用它判断"界面到底起来没有"）。 */
    private static volatile boolean visible;
    /**
     * 同一个定时流程只允许一个实例执行。
     * 真机实测（2026-12-31 13:51 定时复测）：锁屏时 LaunchActivity 的 onResume 会被延迟，
     * 广播端的重试判断以为"界面没出现"，连拉了 4~5 个实例 —— 每个实例都各自输 PIN、各自打开深链。
     * 用这个标记保证只有第一个实例走解锁/打开流程，其余实例立刻退出。
     */
    private static final AtomicBoolean FLOW_CLAIMED = new AtomicBoolean(false);
    private static volatile boolean flowActive;
    /** 最近一次真正开始执行定时流程的时间：防止残留/重复实例在 2 分钟内再跑一遍。 */
    private static volatile long lastFlowAt;

    /** 广播端用：界面可见，或已有实例正在执行定时流程，都算"已拉起"。 */
    public static boolean isVisible() {
        return visible || flowActive;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;
    private volatile CountDownLatch captureLatch;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Logs.attach(getApplicationContext());
        // 取消定时广播发的全屏意图通知
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(ScheduleReceiver.NOTIF_ALARM);
            }
        } catch (Throwable ignored) {
        }
        // Android 9+ 必须用这两个 API，老的 FLAG_SHOW_WHEN_LOCKED 会被系统忽略
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        // 必须有不透明的内容：透明窗口无法承载锁屏密码框
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF101418);
        TextView tv = new TextView(this);
        tv.setText("定时收取准备中…\n正在解锁 / 自动完成 ① 无障碍 ② 截图授权 / 打开支付宝");
        tv.setTextColor(0xFFE8EAED);
        tv.setTextSize(17);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER;
        root.addView(tv, lp);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        if (started) {
            return;
        }
        started = true;
        // 等 resume 完成后（切到主线程队列）再开始处理，避免生命周期冲突
        handler.post(this::beginFlow);
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    private void beginFlow() {
        Prefs.loadIntoConfig(this);
        String mode = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_MODE);
        if (MODE_OPEN_FOREST.equals(mode)) {
            Logs.i("前台中转：由本界面打开蚂蚁森林深链");
            openAlipayForest();
            handler.postDelayed(this::finish, 1500);
            return;
        }
        if (ForestEngine.isRunning()) {
            Logs.i("定时唤醒：任务已在运行，界面退出");
            finishLater();
            return;
        }
        if (!FLOW_CLAIMED.compareAndSet(false, true)) {
            Logs.i("定时唤醒：已有实例在处理，本界面直接退出");
            handler.postDelayed(this::finish, 50);
            return;
        }
        if (System.currentTimeMillis() - lastFlowAt < 120_000L) {
            // 刚执行过（例如重复拉起留下的旧实例稍后又 resume 上来）：不重复解锁/打开支付宝
            Logs.i("定时唤醒：两分钟内已执行过一轮，本界面直接退出");
            FLOW_CLAIMED.set(false);
            finishLater();
            return;
        }
        lastFlowAt = System.currentTimeMillis();
        flowActive = true;
        new Thread(this::runScheduleFlow, "launch-flow").start();
    }

    /** 完整定时流程：解锁 → ① → ② → 前台打开支付宝 → 启动引擎。 */
    private void runScheduleFlow() {
        final Context app = getApplicationContext();
        Logs.i("定时唤醒：开始（锁屏=" + KeyguardUnlock.isLocked(app) + "）");
        // 1) 锁屏：自动输入 PIN 解锁（手势依赖无障碍，先把无障碍确保下来）
        if (KeyguardUnlock.isLocked(app)) {
            if (!Prefs.hasPin(app)) {
                Logs.i("定时唤醒：设备处于锁屏且未保存 PIN，无法自动解锁");
                notifyNeedUnlock("定时收取需要解锁：未保存锁屏 PIN，无法自动解锁");
                finishLater();
                return;
            }
            AutoPrep.ensureAccessibility(app);
            Logs.i("定时唤醒：屏幕已锁定，开始自动解锁");
            boolean unlocked = KeyguardUnlock.unlockWithPin(app, 25_000L);
            Logs.i("定时唤醒：自动解锁" + (unlocked ? "成功" : "失败"));
            if (!unlocked) {
                notifyNeedUnlock("自动解锁失败，定时收取已跳过（可点开 App 查看日志）");
                finishLater();
                return;
            }
        }
        // 2) ① 无障碍
        boolean acc = AutoPrep.ensureAccessibility(app);
        if (!acc) {
            Logs.i("定时唤醒：无障碍服务不可用，无法继续");
            notifyNeedUnlock("无障碍服务不可用：请打开 App 授予权限后重试");
            finishLater();
            return;
        }
        // 3) ② 截图授权（暂停中则恢复；会话丢失则弹出系统弹窗并由无障碍自动确认）
        if (!ensureCaptureReady()) {
            Logs.i("定时唤醒：截图取帧未就绪，无法继续");
            notifyNeedUnlock("截图授权未完成，本次定时收取已跳过");
            finishLater();
            return;
        }
        // 4) 由前台界面打开支付宝蚂蚁森林（关键：绕开后台启动 Activity 限制）
        Logs.i("定时唤醒：① ② 都就绪，由前台界面打开蚂蚁森林");
        runOnUiThread(this::openAlipayForest);
        sleep(3000);
        // 5) 启动引擎
        ForestEngine.start(app);
        for (int i = 0; i < 15 && !ForestEngine.isRunning(); i++) {
            sleep(200);
        }
        Logs.i("定时唤醒：引擎" + (ForestEngine.isRunning() ? "已启动，界面退出" : "未能启动"));
        finishLater();
    }

    private boolean ensureCaptureReady() {
        if (ScreenCaptureService.isReady()) {
            return true;
        }
        if (ScreenCaptureService.hasSession()) {
            Logs.i("定时唤醒：恢复上一轮暂停的取帧会话");
            ScreenCaptureService.resumeCapture(this);
            sleep(1500);
            if (ScreenCaptureService.isReady()) {
                return true;
            }
        }
        Logs.i("定时唤醒：需要截图授权，弹出系统弹窗（无障碍自动点允许）");
        final CountDownLatch latch = new CountDownLatch(1);
        captureLatch = latch;
        runOnUiThread(() -> AutoPrep.requestCaptureAuto(this));
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (captureLatch == latch) {
            captureLatch = null;
        }
        for (int i = 0; i < 25; i++) {
            if (ScreenCaptureService.isReady()) {
                return true;
            }
            sleep(400);
        }
        return ScreenCaptureService.isReady();
    }

    private void openAlipayForest() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(ForestEngine.FOREST_URI));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            Logs.i("定时唤醒：已由前台界面打开蚂蚁森林深链");
        } catch (Throwable t) {
            Logs.i("定时唤醒：打开蚂蚁森林失败: " + t);
        }
    }

    private void finishLater() {
        flowActive = false;
        FLOW_CLAIMED.set(false);
        handler.postDelayed(this::finish, 200);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == AutoPrep.REQ_CAPTURE) {
            // 系统截图授权弹窗的结果（弹窗按钮由无障碍服务自动点）
            boolean submitted = AutoPrep.handleCaptureResult(this, resultCode, data);
            Logs.i("定时唤醒：截图授权结果 submitted=" + submitted);
            CountDownLatch l = captureLatch;
            if (l != null) {
                l.countDown();
            }
        }
    }

    private void notifyNeedUnlock(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(new NotificationChannel(
                        CH, "定时提醒", NotificationManager.IMPORTANCE_HIGH));
            }
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this)
                    .setContentTitle("森林收割机")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setChannelId(CH)
                    .build();
            nm.notify(NOTIF, n);
        } catch (Throwable t) {
            Logs.i("发通知失败: " + t);
        }
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
