package com.inkstone.antforest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 定时触发 + 开机后恢复计划。 */
public class ScheduleReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN = "com.inkstone.antforest.SCHEDULED_RUN";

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
        try {
            Intent launch = new Intent(context, LaunchActivity.class);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            context.startActivity(launch);
        } catch (Throwable t) {
            Logs.i("启动定时界面失败: " + t);
        }

        // 不论这次成功与否，都安排下一次
        if (Prefs.schedEnabled(context)) {
            Scheduler.schedule(context);
        }
    }
}
