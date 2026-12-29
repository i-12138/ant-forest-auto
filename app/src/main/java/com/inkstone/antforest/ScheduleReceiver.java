package com.inkstone.antforest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;

/**
 * 定时触发 + 开机后恢复计划。
 *
 * Android 10 起后台无法直接 startActivity，所以到点时：
 *  1) 先拿唤醒锁把屏幕点亮
 *  2) 再发一条「全屏意图」通知（闹钟类应用的标准做法），由系统把界面拉到前台
 *  3) 仍然尝试直接启动一次，双保险
 */
public class ScheduleReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "com.inkstone.antforest.SCHEDULED_RUN";
    private static final String CH_ALARM = "alarm";
    private static final int NOTIF_ALARM = 3001;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            if (Prefs.schedEnabled(context)) {
                Logs.i("开机：恢复定时任务");
                Scheduler.schedule(context);
            }
            return;
        }

        Logs.i("定时任务到点，唤醒屏幕执行");

        // 0) 先决条件检查：未锁屏 + 采集就绪 + 无障碍在 → 直接在广播里启动引擎，
        //    完全绕开 Activity（Android 10 禁止后台启动 Activity，这是锁屏/后台场景下唯一可靠的路径）
        boolean startedDirectly = false;
        try {
            android.app.KeyguardManager km =
                    (android.app.KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            boolean locked = km != null && km.isKeyguardLocked();
            boolean accReady = ForestAccessibilityService.get() != null;
            boolean capReady = ScreenCaptureService.isReady();
            Logs.i("到点状态：锁屏=" + locked + " 无障碍=" + accReady + " 采集=" + capReady);
            if (!locked && accReady && capReady) {
                ForestEngine.start(context);
                Logs.i("已在广播内直接启动引擎（无需界面）");
                startedDirectly = true;
            }
        } catch (Throwable t) {
            Logs.i("直接启动引擎失败: " + t);
        }

        // 1) 点亮屏幕
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            try {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE, "antforest:alarm");
                wl.acquire(30_000L);
                Logs.i("已获取唤醒锁，屏幕应点亮");
            } catch (Throwable t) {
                Logs.i("唤醒锁失败: " + t);
            }
        }

        Intent launch = new Intent(context, LaunchActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);

        // 2) 全屏意图通知（可越过锁屏拉起界面）
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    NotificationChannel ch = new NotificationChannel(
                            CH_ALARM, "定时执行", NotificationManager.IMPORTANCE_HIGH);
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
                PendingIntent full = PendingIntent.getActivity(context, 1, launch,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                Notification n = new Notification.Builder(context)
                        .setContentTitle("森林收割机")
                        .setContentText("定时收取开始")
                        .setSmallIcon(android.R.drawable.ic_menu_agenda)
                        .setChannelId(CH_ALARM)
                        .setPriority(Notification.PRIORITY_HIGH)
                        .setCategory(Notification.CATEGORY_ALARM)
                        .setFullScreenIntent(full, true)
                        .setAutoCancel(true)
                        .build();
                nm.notify(NOTIF_ALARM + (int) (System.currentTimeMillis() / 1000 % 5000), n);
                Logs.i("已发出全屏意图通知");
                // 立刻把上一条旧的清掉，保证下次全屏意图还能重新触发
                nm.cancel(NOTIF_ALARM);
            }
        } catch (Throwable t) {
            Logs.i("全屏意图通知失败: " + t);
        }

        // 3) 直接启动一次（部分 ROM 允许）
        try {
            context.startActivity(launch);
        } catch (Throwable t) {
            Logs.i("直接启动被拦（预期内）: " + t);
        }

        // 不论这次成功与否，都安排下一次
        if (Prefs.schedEnabled(context)) {
            Scheduler.schedule(context);
        }
    }
}
