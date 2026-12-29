package com.inkstone.antforest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 通知栏里的两个动作：
 *  - 「停止任务」：只停本轮收取，采集/无障碍保留，下次到点还能自动跑；
 *  - 「退出程序」：停任务 + 停采集 + 关闭自己的无障碍服务，让进程可以被系统回收。
 *
 * 之前只有「打开 App 才能停」，应用常驻后台时没有退出口，这里补上。
 */
public class ExitReceiver extends BroadcastReceiver {

    public static final String ACTION_EXIT = "com.inkstone.antforest.EXIT";
    public static final String ACTION_STOP = "com.inkstone.antforest.STOP_TASK";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            ForestEngine.stop();
            AutoPrep.notifyUser(context, "已停止本轮任务", "采集与无障碍保留，下次到点仍会自动执行");
            return;
        }
        AutoPrep.exitProgram(context);
    }
}
