package com.inkstone.antforest;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/**
 * 定时计划：用户设定一个时间，实际执行时刻 = 设定时间 + 随机延迟（0~N 分钟），
 * 避免每天同一秒触发被风控识别为脚本。
 */
public final class Scheduler {

    private static final int REQ = 100;

    private Scheduler() {
    }

    private static PendingIntent pending(Context c) {
        Intent i = new Intent(c, ScheduleReceiver.class);
        i.setAction(ScheduleReceiver.ACTION_RUN);
        return PendingIntent.getBroadcast(c, REQ, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 安排下一次执行（会写入 next 时间）。 */
    public static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = pending(c);
        am.cancel(pi);

        int hour = Prefs.hour(c);
        int minute = Prefs.minute(c);
        int maxDelay = Prefs.maxDelayMin(c);

        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        int delay = maxDelay <= 0 ? 0 : new Random().nextInt(maxDelay + 1);
        long at = cal.getTimeInMillis() + delay * 60_000L;

        try {
            // setAlarmClock 是 Android 唯一保证"从后台拉起界面"的闹钟类型
            // （系统时钟应用用的就是它），触发后有一段短暂豁免期允许 startActivity。
            // 之前用 setExactAndAllowWhileIdle，EMUI 不给豁免 → 后台拉不起 Activity。
            AlarmManager.AlarmClockInfo info =
                    new AlarmManager.AlarmClockInfo(at, null);
            am.setAlarmClock(info, pi);
            Logs.i("已用 setAlarmClock 安排定时");
        } catch (Throwable t) {
            Logs.i("setAlarmClock 失败，退回 setExactAndAllowWhileIdle: " + t);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
                }
            } catch (Throwable t2) {
                Logs.i("设定定时失败: " + t2);
            }
        }
        } catch (Throwable t) {
            Logs.i("设定定时失败，退回非精确闹钟: " + t);
            am.set(AlarmManager.RTC_WAKEUP, at, pi);
        }
        Prefs.setNextTrigger(c, at);
        Logs.i("下次定时：" + format(at) + "（基准 "
                + String.format(Locale.US, "%02d:%02d", hour, minute)
                + " + 随机 " + delay + " 分钟）");
    }

    /**
     * 调试用：delayMs 之后触发一次，走的还是 {@link ScheduleReceiver#ACTION_RUN} 这条真实链路，
     * 用来复现「锁屏 + 支付宝已关闭」的定时场景。
     */
    public static void scheduleOnce(Context c, long delayMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        long at = System.currentTimeMillis() + Math.max(1000L, delayMs);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c));
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pending(c));
            }
            Prefs.setNextTrigger(c, at);
            Logs.i("已安排一次性触发：" + format(at) + "（" + (delayMs / 1000) + " 秒后，模拟定时）");
        } catch (Throwable t) {
            Logs.i("安排一次性触发失败: " + t);
        }
    }

    public static void cancel(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(pending(c));
        }
        Prefs.setNextTrigger(c, 0L);
        Logs.i("已取消定时任务");
    }

    public static String describeNext(Context c) {
        long at = Prefs.nextTrigger(c);
        if (at <= 0) {
            return "未设定";
        }
        return format(at);
    }

    public static String format(long at) {
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        return f.format(new Date(at));
    }
}
