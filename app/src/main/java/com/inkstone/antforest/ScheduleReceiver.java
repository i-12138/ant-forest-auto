package com.inkstone.antforest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

/**
 * 定时触发 + 开机后恢复计划。
 *
 * 省电约定：平时（没到点）这里什么都不做 —— 不点屏幕、不申请授权、不取帧。
 * 只有到点这一刻才自动执行 ① 无障碍（后台写设置即可）和 ② 截图授权（需要界面，
 * 交给 {@link LaunchActivity}，弹窗由无障碍服务自动确认）。
 *
 * Android 10 起后台禁止 startActivity，所以：
 *  1) 先用唤醒锁点亮屏幕
 *  2) 条件都满足（未锁屏 + 无障碍 + 采集就绪）→ 直接在广播里启动引擎，完全不碰界面
 *  3) 否则走「全屏意图通知 + 直接 startActivity」双保险拉起 LaunchActivity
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
                Logs.i("开机：恢复定时任务（此时不做 ①②，到点再自动准备）");
                Scheduler.schedule(context);
            }
            return;
        }

        Logs.i("定时任务到点：开始自动准备 ① 无障碍 ② 截图");
        final Context app = context.getApplicationContext();
        final PendingResult pending = goAsync();

        // 1) 先点亮屏幕（30 秒；引擎开始后会自己再持有一把带超时的常亮锁）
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

        // 2) 后台做自动准备（① 可以完全后台完成；② 需要界面）
        new Thread(() -> {
            boolean needUi;
            boolean locked = true;
            boolean cap = false;
            try {
                Prefs.loadIntoConfig(app);
                boolean acc = AutoPrep.ensureAccessibility(app);
                try {
                    android.app.KeyguardManager km = (android.app.KeyguardManager)
                            app.getSystemService(Context.KEYGUARD_SERVICE);
                    locked = km != null && km.isKeyguardLocked();
                } catch (Throwable ignored) {
                }
                Logs.i("到点状态：锁屏=" + locked + " 无障碍=" + acc
                        + " 采集=" + ScreenCaptureService.isReady()
                        + " 会话=" + ScreenCaptureService.hasSession());

                // ① 先解锁：**必须在尝试拉起任何界面之前**完成。
                //    真机 00:13 的失败就是顺序反了：设备仍处于 LOCKSCREEN 时 startActivity 被
                //    EMUI 直接拦截（isNeedInterceptStart=true, interceptionState:LOCKSCREEN），
                //    解锁成功后也没有重试，于是整轮什么都没发生。
                if (locked && acc && Prefs.hasPin(app)) {
                    boolean unlocked = KeyguardUnlock.unlockWithPin(app, 25_000L);
                    Logs.i("到点自动解锁：" + (unlocked ? "成功" : "失败（将退回唤醒界面）"));
                    locked = KeyguardUnlock.isLocked(app);
                }

                // ② 再恢复取帧：上一轮只是暂停，复用原录屏会话，不需要任何界面
                cap = ScreenCaptureService.isReady();
                if (!cap && ScreenCaptureService.hasSession()) {
                    ScreenCaptureService.resumeCapture(app);
                    try {
                        Thread.sleep(1200);
                    } catch (InterruptedException ignored) {
                    }
                    cap = ScreenCaptureService.isReady();
                    Logs.i("到点恢复取帧：" + (cap ? "成功（复用会话）" : "失败"));
                }

                // ③ 条件齐了就直接在广播里跑，完全不碰界面
                needUi = locked || !acc || !cap;
                if (!needUi) {
                    ForestEngine.start(app);
                    Logs.i("已在广播内直接启动引擎（无需界面）");
                } else if (!cap && !ScreenCaptureService.hasSession()) {
                    // 会话彻底丢了（升级/进程被杀）：后台拉不起授权界面，只能发通知提醒
                    Logs.i("录屏会话已丢失，发通知提醒人工恢复");
                    AutoPrep.notifyUser(app, "截图授权已失效，定时收取未能执行",
                            "录屏会话因升级或进程重启而丢失。请点开 App 点「一键自动准备」恢复一次，"
                            + "之后定时就不需要再操作了。");
                } else {
                    Logs.i("仍缺条件（锁屏=" + locked + " 无障碍=" + acc + " 采集=" + cap
                            + "）→ 解锁后再拉起定时唤醒界面");
                }
            } catch (Throwable t) {
                Logs.i("到点准备异常: " + t);
                needUi = true;
            }
            if (needUi && !locked && ScreenCaptureService.hasSession()) {
                new Handler(Looper.getMainLooper()).post(() -> launchUi(app));
            }
            pending.finish();
        }, "sched-prep").start();

        // 3) 不论这次成功与否，都安排下一次
        if (Prefs.schedEnabled(context)) {
            Scheduler.schedule(context);
        }
    }

    private void launchUi(Context context) {
        if (ForestEngine.isRunning()) {
            Logs.i("引擎已在运行，不再拉起界面");
            return;
        }
        Intent launch = new Intent(context, LaunchActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);

        // 全屏意图通知（可越过锁屏拉起界面）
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
                        .setContentText("定时收取开始（自动准备 ①②）")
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

        // 直接启动一次（已授予悬浮窗权限时 Android 10 允许）
        try {
            context.startActivity(launch);
            Logs.i("已尝试直接拉起定时唤醒界面");
        } catch (Throwable t) {
            Logs.i("直接启动被拦（预期内，等全屏意图）: " + t);
        }
    }
}
