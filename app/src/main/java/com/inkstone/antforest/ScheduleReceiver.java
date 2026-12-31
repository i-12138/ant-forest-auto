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
 * 省电约定：平时（没到点）这里什么都不做 —— 不点屏幕、不申请授权、不取帧。
 * 只有到点这一刻才唤醒屏幕，并立刻拉起 {@link LaunchActivity} 由它完成：
 * 自动输 PIN 解锁 → ① 无障碍 → ② 截图授权（或恢复暂停的会话）→ 前台打开支付宝蚂蚁森林 → 启动引擎。
 *
 * 关键（2026-12-31 真机结论）：绝不能"先在广播线程里解锁、再试着拉界面"：
 *   解锁后设备已不在锁屏态，全屏意图通知不会自动拉起界面（只会变成普通通知），
 *   而解锁耗掉的几秒又让广播的后台启动豁免过期，
 *   System 日志：Background activity start ... isBgStartWhitelisted: false。
 * 所以：广播里第一时间直接 startActivity（趁豁免窗口），同时发全屏意图通知兜底
 *   （锁屏/熄屏时系统一定会拉起带 fullScreenIntent 的界面）。
 */
public class ScheduleReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "com.inkstone.antforest.SCHEDULED_RUN";
    public static final int NOTIF_ALARM = 3001;
    private static final int NOTIF_FAIL = 3002;
    // 渠道重要性创建后不可改：老渠道叫 alarm，新建 alarm2 确保一定是 HIGH + 锁屏可见
    private static final String CH_ALARM = "alarm2";
    private static final String CH_RUN = "run";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            if (Prefs.schedEnabled(context)) {
                Logs.i("开机：恢复定时任务（此时不做 ①②，到点再自动准备）");
                Scheduler.schedule(context);
            }
            return;
        }

        Logs.i("定时任务到点：唤醒屏幕并拉起定时唤醒界面");
        final Context app = context.getApplicationContext();
        wakeScreen(app);

        // 不再带 CLEAR_TOP：EMUI 下"先拦一下、补拉才放行"很常见，补拉若带 CLEAR_TOP 会把
        // 正在 resume 路上的上一个实例直接 finish 掉（logcat: am_finish_activity reason=clear-task-top）。
        // 配合 LaunchActivity 的 singleTop，补拉只会把同一个实例带到前台。
        final Intent launch = new Intent(app, LaunchActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        launch.putExtra(LaunchActivity.EXTRA_MODE, LaunchActivity.MODE_SCHEDULE);

        final PendingResult pending = goAsync();
        new Thread(() -> {
            // 1) 先趁广播的豁免窗口，第一时间直接拉一次
            try {
                app.startActivity(launch);
                Logs.i("已直接拉起定时唤醒界面");
            } catch (Throwable t) {
                Logs.i("直接拉起定时唤醒界面失败: " + t);
            }
            // 2) 全屏意图通知兜底：锁屏/熄屏时系统会直接拉起该界面
            postFullScreen(app, launch);

            // 3) 轮询界面是否真的起来了；没起来就补拉（最多 2 次），每次补拉前重发一次全屏意图通知。
            //
            // 真机复盘（2026-12-31 EMUI Android 10，电池供电 + 锁屏 + 深度休眠）：
            //  - 闹钟把机器从 Doze 唤醒后，广播里第一次 startActivity(LaunchActivity) 可能被
            //    "后台弹窗/后台启动" 策略拦下（hwPS_PopupBackgroundWindowHelper CHECK_RESULT:DENY、
            //    BAL areBackgroundActivityStartsAllowed=false），ActivityRecord 建了但没 resume；
            //  - 之前补拉带 FLAG_ACTIVITY_CLEAR_TOP，会在上一个实例刚要 resume 时把它清掉
            //    （am_finish_activity reason=clear-task-top），补拉间隔又短（1.5s），偶发整次失败；
            //  - 系统里「应用启动管理」把本应用设为自动管理时，锁屏闹钟意图甚至会在拦截层被 DENY
            //    （INTERCEPTION_TYPE: ALARM, CHECK_RESULT:DENY）——这只能由用户在系统设置里放行，
            //    所以界面上提供了「后台保活设置」入口。
            //  → 现在的做法：补拉不带 CLEAR_TOP（singleTop 复用同一实例）、间隔 4s、最多补 2 次，
            //     每次补拉前先 cancel + 重发全屏意图通知（重新触发 heads-up / 锁屏拉起）。
            boolean up = false;
            for (int attempt = 0; attempt < 3 && !up; attempt++) {
                if (attempt > 0) {
                    Logs.i("定时唤醒界面尚未出现，重试拉起（第 " + attempt + " 次）");
                    try {
                        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
                        if (nm != null) {
                            nm.cancel(NOTIF_ALARM);
                        }
                    } catch (Throwable ignored) {
                    }
                    postFullScreen(app, launch);
                    try {
                        app.startActivity(launch);
                    } catch (Throwable ignored) {
                    }
                }
                for (int i = 0; i < 16; i++) {   // 16 × 250ms = 4s
                    sleep(250);
                    if (LaunchActivity.isVisible() || ForestEngine.isRunning()) {
                        up = true;
                        break;
                    }
                }
            }
            if (up) {
                Logs.i("定时唤醒界面已在前台");
            } else {
                Logs.i("定时唤醒界面未能拉起（可能被系统拦截），改发普通通知提醒");
                notifyLaunchFailed(app);
            }

            // 4) 不论这次成功与否，都安排下一次
            if (Prefs.schedEnabled(app)) {
                Scheduler.schedule(app);
            }
            pending.finish();
        }, "sched-launch").start();
    }

    private static void wakeScreen(Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE, "antforest:alarm");
                wl.acquire(45_000L);
                Logs.i("已获取唤醒锁，屏幕应点亮");
            }
        } catch (Throwable t) {
            Logs.i("唤醒锁失败: " + t);
        }
    }

    private static void postFullScreen(Context context, Intent launch) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CH_ALARM, "定时执行（全屏唤醒）", NotificationManager.IMPORTANCE_HIGH);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                ch.setBypassDnd(true);
                nm.createNotificationChannel(ch);
            }
            PendingIntent full = PendingIntent.getActivity(context, 1, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(context)
                    .setContentTitle("森林收割机")
                    .setContentText("定时收取开始")
                    .setSmallIcon(R.drawable.ic_stat_on)
                    .setChannelId(CH_ALARM)
                    .setPriority(Notification.PRIORITY_MAX)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setFullScreenIntent(full, true)
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_ALARM, n);
            Logs.i("已发出全屏意图通知（锁屏兜底拉起界面）");
        } catch (Throwable t) {
            Logs.i("全屏意图通知失败: " + t);
        }
    }

    /** 拉起失败：撤掉挂着的全屏意图通知，换成一条普通提醒（点开看日志）。 */
    private static void notifyLaunchFailed(Context context) {
        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            nm.cancel(NOTIF_ALARM);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(new NotificationChannel(
                        CH_RUN, "定时提醒", NotificationManager.IMPORTANCE_HIGH));
            }
            Intent open = new Intent(context, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(context, 2, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(context)
                    .setContentTitle("森林收割机")
                    .setContentText("定时收取未能自动启动，请打开应用查看日志（可重新点一次「一键自动准备」后重试）")
                    .setStyle(new Notification.BigTextStyle().bigText(
                            "定时收取未能自动启动，请打开应用查看日志（可重新点一次「一键自动准备」后重试）"))
                    .setSmallIcon(R.drawable.ic_stat_on)
                    .setChannelId(CH_RUN)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(NOTIF_FAIL, n);
        } catch (Throwable ignored) {
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
