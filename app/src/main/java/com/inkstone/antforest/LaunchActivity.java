package com.inkstone.antforest;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * 定时唤醒界面：亮屏 → 解除锁屏 → 自动完成 ① 无障碍 / ② 截图授权 → 启动收取 → 退出。
 *
 * 只在"到点"这一条路径上出现；平时不创建，也不做任何准备动作（省电）。
 * 这里是唯一能拉起系统截图授权弹窗的地方，确认按钮由本应用的无障碍服务自动点掉。
 *
 * 注意：用半透明主题而不是 Theme.NoDisplay —— NoDisplay 要求 onCreate 里立刻 finish()，
 * 否则会抛 "did not call finish() prior to onResume() completing"。
 */
public class LaunchActivity extends Activity {

    private static final String CH = "run";
    private static final int NOTIF = 2001;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;
    private boolean prepRequested;
    private int waited;
    private int watchTicks;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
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
        android.widget.TextView tv = new android.widget.TextView(this);
        tv.setText("定时收取准备中…\n正在自动完成 ① 无障碍 ② 截图授权");
        tv.setTextColor(0xFFE8EAED);
        tv.setTextSize(17);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = android.view.Gravity.CENTER;
        root.addView(tv, lp);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (started) {
            return;
        }
        started = true;
        // 等 resume 完成后（切到主线程队列）再开始处理，避免生命周期冲突
        handler.post(this::beginFlow);
    }

    private void beginFlow() {
        Prefs.loadIntoConfig(this);
        if (ForestEngine.isRunning()) {
            Logs.i("定时唤醒：任务已在运行，界面退出");
            finishLater();
            return;
        }
        Logs.i("定时唤醒：亮屏并检查锁屏状态");
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardLocked()) {
            Logs.i("屏幕已锁定，请求解锁");
            try {
                km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override
                    public void onDismissSucceeded() {
                        Logs.i("解锁成功");
                        handler.postDelayed(LaunchActivity.this::startPrep, 1200);
                    }

                    @Override
                    public void onDismissCancelled() {
                        notifyNeedUnlock("定时收取需要解锁手机");
                        finishLater();
                    }

                    @Override
                    public void onDismissError() {
                        notifyNeedUnlock("解锁失败，定时收取已跳过");
                        finishLater();
                    }
                });
            } catch (Throwable t) {
                Logs.i("请求解锁异常: " + t);
            }
            // 兜底：轮询等待人工解锁，最多 90 秒
            pollUnlock();
        } else {
            handler.postDelayed(this::startPrep, 800);
        }
    }

    private void pollUnlock() {
        final KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                boolean locked = km != null && km.isKeyguardLocked();
                if (!locked) {
                    Logs.i("检测到已解锁，继续");
                    startPrep();
                } else if (waited < 90) {
                    waited += 3;
                    handler.postDelayed(this, 3000);
                } else {
                    notifyNeedUnlock("等待解锁超时，定时收取已跳过");
                    finishLater();
                }
            }
        }, 3000);
    }

    /** 到点才做的自动准备：① 无障碍（后台写设置）→ ② 截图（弹窗 + 自动确认）→ 启动引擎。 */
    private void startPrep() {
        if (isFinishing() || prepRequested) {
            return;
        }
        prepRequested = true;
        Logs.i("定时执行：开始自动准备 ① 无障碍 ② 截图");
        AutoPrep.prepareAndCollect(this);
        watchStart();
    }

    /** 等引擎真正跑起来再退出界面（截图弹窗期间界面必须还活着）。 */
    private void watchStart() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                if (ForestEngine.isRunning()) {
                    Logs.i("定时执行：收取已开始，界面退出");
                    finishLater();
                    return;
                }
                if (++watchTicks < 50) {
                    handler.postDelayed(this, 800);
                } else {
                    notifyNeedUnlock("定时收取没能自动开始：请检查无障碍/截图授权（点开 App → 一键自动准备）");
                    finishLater();
                }
            }
        }, 1200);
    }

    private void finishLater() {
        handler.postDelayed(this::finish, 200);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == AutoPrep.REQ_CAPTURE) {
            // 系统截图授权弹窗的结果（弹窗按钮是 AutoPrep 自动点的）
            AutoPrep.handleCaptureResult(this, resultCode, data);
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
}
