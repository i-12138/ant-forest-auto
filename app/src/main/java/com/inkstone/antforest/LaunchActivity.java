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
 * 定时唤醒界面：亮屏 → 尝试解除锁屏 → 条件满足就启动收取。
 *
 * 注意：这里用半透明主题而不是 Theme.NoDisplay。
 * NoDisplay 主题要求 onCreate 里立刻 finish()，否则会抛
 * "did not call finish() prior to onResume() completing" 崩溃。
 */
public class LaunchActivity extends Activity {

    private static final String CH = "run";
    private static final int NOTIF = 2001;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean started;
    private int waited;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Android 9+ 必须用这两个 API，老的 FLAG_SHOW_WHEN_LOCKED 会被系统忽略
        // （否则系统日志里会出现 canShowActivityWhileKeyguardShowing false，界面不显示）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        // 必须有不透明的内容：透明窗口无法承载锁屏密码框
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(0xFF101418);
        android.widget.TextView tv = new android.widget.TextView(this);
        tv.setText("定时收取准备中…\n请解锁以继续");
        tv.setTextColor(0xFFE8EAED);
        tv.setTextSize(18);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT);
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
        Logs.i("定时唤醒：亮屏并检查锁屏状态");
        KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km != null && km.isKeyguardLocked()) {
            Logs.i("屏幕已锁定，请求解锁");
            try {
                km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                    @Override
                    public void onDismissSucceeded() {
                        Logs.i("解锁成功");
                        handler.postDelayed(LaunchActivity.this::tryStart, 1500);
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
            handler.postDelayed(this::tryStart, 1200);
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
                    tryStart();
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

    private void tryStart() {
        if (isFinishing()) {
            return;
        }
        if (ForestAccessibilityService.get() == null) {
            Logs.i("定时执行失败：无障碍服务未连接");
            notifyNeedUnlock("无障碍服务未连接，请在设置里重新开启");
            finishLater();
            return;
        }
        if (!ScreenCaptureService.isReady()) {
            Logs.i("定时执行失败：屏幕采集未就绪");
            notifyNeedUnlock("截图授权已失效，请打开 App 重新授权");
            finishLater();
            return;
        }
        Logs.i("定时执行：条件满足，开始收取");
        ForestEngine.start(getApplicationContext());
        finishLater();
    }

    private void finishLater() {
        handler.postDelayed(this::finish, 200);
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
