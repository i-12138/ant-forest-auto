package com.inkstone.antforest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * 免锁屏的"常亮锁"实现：持有一把常亮的唤醒锁，让屏幕一直亮着。
 * 屏幕不熄灭就不会进锁屏，定时任务到点时自然处于"已解锁"状态。
 *
 * 为什么需要它：设备设了锁屏密码时，AOSP 的 lockscreen.disabled 一定被忽略
 * （LockPatternUtils#isLockScreenDisabled 里 `if (isSecure()) return false;`），
 * 这是不作弊、不 root 的前提下唯一能保证"到点不用解锁"的办法。
 * 关闭免锁屏时 {@link NoLock#set} 会立刻 stop 本服务，屏幕恢复正常熄灭。
 */
public class KeepAwakeService extends Service {

    private static final String CH = "keep";
    private static final int NOTIF = 4001;
    private static volatile boolean running;
    private PowerManager.WakeLock wakeLock;

    public static boolean isRunning() {
        return running;
    }

    public static void start(Context c) {
        // 先置位，界面立刻能看到"运行中"；真失败时在 catch 里回滚
        running = true;
        try {
            Intent i = new Intent(c, KeepAwakeService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                c.startForegroundService(i);
            } else {
                c.startService(i);
            }
        } catch (Throwable t) {
            running = false;
            Logs.i("常亮锁启动失败: " + t);
        }
    }

    public static void stop(Context c) {
        running = false;
        try {
            c.stopService(new Intent(c, KeepAwakeService.class));
        } catch (Throwable t) {
            Logs.i("常亮锁停止失败: " + t);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE, "antforest:keepawake");
                try {
                    wakeLock.acquire();
                    running = true;
                    Logs.i("免锁屏已开启（常亮锁）：屏幕保持常亮，不会自动进入锁屏");
                    // 「假常亮」B 路：系统仍认为屏幕亮着（不上锁），但把亮度压到最低省电；
                    // 手靠近再离开（有人要用了）就恢复亮度。
                    FakeScreen.dim(this);
                    FakeScreen.startProximityWatch(this, () -> {
                        Logs.i("[假常亮] 检测到有人靠近，恢复屏幕亮度");
                        FakeScreen.restore(this);
                    });
                } catch (Throwable t) {
                    running = false;
                    Logs.i("获取常亮锁失败: " + t);
                }
            }
        }
        return START_STICKY;
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CH, "免锁屏", NotificationManager.IMPORTANCE_LOW));
        }
        Notification n = new Notification.Builder(this)
                .setContentTitle("免锁屏已开启（常亮锁）")
                .setContentText("设备有锁屏密码，屏幕保持常亮以免进入锁屏；关闭免锁屏即恢复正常熄灭")
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setOngoing(true)
                .setChannelId(CH)
                .build();
        startForeground(NOTIF, n);
    }

    @Override
    public void onDestroy() {
        running = false;
        FakeScreen.stopProximityWatch();
        FakeScreen.restore(this);   // 压暗过就恢复原亮度，别把用户屏幕留在最暗
        if (wakeLock != null) {
            try {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                }
            } catch (Throwable ignored) {
            }
            wakeLock = null;
        }
        Logs.i("常亮锁已释放：屏幕恢复自动熄灭，唤醒需要解锁");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
