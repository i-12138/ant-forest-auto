package com.inkstone.antforest;

import android.content.Context;
import android.content.SharedPreferences;

/** 配置持久化：定时计划 + 功能开关。 */
public final class Prefs {

    private static final String NAME = "antforest";

    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /**
     * 把用户勾选的状态读进 {@link Config} 的静态字段。
     *
     * 每次开始任务（手动 / 定时 / 后台广播 / 通知拉起）都必须先调用一次：
     * 进程被系统回收后重新起来时，静态字段只是默认值，
     * 不读盘就会出现"勾选了却不起作用"的现象。
     */
    public static void loadIntoConfig(Context c) {
        Config.collectFriends = collectFriends(c);
        Config.collectRewards = collectRewards(c);
        Config.browseTasks = browseTasks(c);
        Config.drawTasks = drawTasks(c);
        Config.collectRain = collectRain(c);
        Config.captureOnDemand = captureOnDemand(c);
        Config.saveDebugFrames = debugFrames(c);
    }

    // ---------------- 定时 ----------------

    public static boolean schedEnabled(Context c) {
        return sp(c).getBoolean("sched_enabled", false);
    }

    public static void setSchedEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("sched_enabled", v).apply();
    }

    public static int hour(Context c) {
        return sp(c).getInt("sched_hour", 7);
    }

    public static int minute(Context c) {
        return sp(c).getInt("sched_minute", 5);
    }

    public static void setTime(Context c, int hour, int minute) {
        sp(c).edit().putInt("sched_hour", hour).putInt("sched_minute", minute).apply();
    }

    /** 随机延迟上限（分钟）。 */
    public static int maxDelayMin(Context c) {
        return sp(c).getInt("sched_delay", 15);
    }

    public static void setMaxDelayMin(Context c, int v) {
        sp(c).edit().putInt("sched_delay", Math.max(0, Math.min(120, v))).apply();
    }

    public static long nextTrigger(Context c) {
        return sp(c).getLong("sched_next", 0L);
    }

    public static void setNextTrigger(Context c, long at) {
        sp(c).edit().putLong("sched_next", at).apply();
    }

    // ---------------- 功能开关 ----------------

    public static boolean collectFriends(Context c) {
        return sp(c).getBoolean("collect_friends", true);
    }

    public static void setCollectFriends(Context c, boolean v) {
        sp(c).edit().putBoolean("collect_friends", v).apply();
    }

    public static boolean collectRewards(Context c) {
        return sp(c).getBoolean("collect_rewards", true);
    }

    public static void setCollectRewards(Context c, boolean v) {
        sp(c).edit().putBoolean("collect_rewards", v).apply();
    }

    public static boolean browseTasks(Context c) {
        return sp(c).getBoolean("browse_tasks", false);
    }

    public static void setBrowseTasks(Context c, boolean v) {
        sp(c).edit().putBoolean("browse_tasks", v).apply();
    }

    /** ④ 去抽奖（从原来的「站内活动」里拆出来的独立开关）。 */
    public static boolean drawTasks(Context c) {
        return sp(c).getBoolean("draw_tasks", true);
    }

    public static void setDrawTasks(Context c, boolean v) {
        sp(c).edit().putBoolean("draw_tasks", v).apply();
    }

    /** ⑤ 自动玩能量雨（奖励面板「玩一场能量雨」小游戏）。 */
    public static boolean collectRain(Context c) {
        return sp(c).getBoolean("collect_rain", true);
    }

    public static void setCollectRain(Context c, boolean v) {
        sp(c).edit().putBoolean("collect_rain", v).apply();
    }

    // ---------------- 省电 ----------------

    /** 只在收取时取帧（默认开）：平时不持有 MediaProjection，到点再自动准备。 */
    public static boolean captureOnDemand(Context c) {
        return sp(c).getBoolean("capture_on_demand", true);
    }

    public static void setCaptureOnDemand(Context c, boolean v) {
        sp(c).edit().putBoolean("capture_on_demand", v).apply();
    }

    // ---------------- 免锁屏 ----------------

    /** 免锁屏开关的本机记录（个别 ROM 读不到 lockscreen.disabled，用这个当界面状态）。 */
    public static boolean noLock(Context c) {
        return sp(c).getBoolean("nolock_on", false);
    }

    public static void setNoLock(Context c, boolean v) {
        sp(c).edit().putBoolean("nolock_on", v).apply();
    }

    // ---------------- 到点自动解锁（真锁屏 + 无障碍输 PIN） ----------------

    /** 本机保存的锁屏 PIN（用户明确同意落盘；manifest 已关 allowBackup，不会进云备份）。 */
    public static String pin(Context c) {
        return sp(c).getString("unlock_pin", "");
    }

    public static void setPin(Context c, String pin) {
        sp(c).edit().putString("unlock_pin", pin == null ? "" : pin.trim()).apply();
    }

    public static boolean hasPin(Context c) {
        String p = pin(c);
        return p != null && p.length() >= 4;
    }

    public static boolean autoUnlock(Context c) {
        return sp(c).getBoolean("auto_unlock", false);
    }

    public static void setAutoUnlock(Context c, boolean v) {
        sp(c).edit().putBoolean("auto_unlock", v).apply();
    }

    /** 屏幕常亮（最耗电，默认关）：关着时免锁屏只负责"到点自动解锁"，屏幕该熄就熄。 */
    public static boolean screenAlwaysOn(Context c) {
        return sp(c).getBoolean("screen_always_on", false);
    }

    public static void setScreenAlwaysOn(Context c, boolean v) {
        sp(c).edit().putBoolean("screen_always_on", v).apply();
    }

    // ---------------- 调试帧（排障用，默认关，减少本机存储占用） ----------------

    public static boolean debugFrames(Context c) {
        return sp(c).getBoolean("debug_frames", false);
    }

    public static void setDebugFrames(Context c, boolean v) {
        sp(c).edit().putBoolean("debug_frames", v).apply();
    }

    // ---------------- 站外任务拉黑（点了会跳到淘宝/闲鱼等外部 App 的活动，记住后下次直接跳过） ----------------

    public static java.util.Set<String> externalTasks(Context c) {
        String s = sp(c).getString("external_tasks", "");
        java.util.Set<String> set = new java.util.LinkedHashSet<>();
        for (String x : s.split("\n")) {
            String t = x.trim();
            if (!t.isEmpty()) {
                set.add(t);
            }
        }
        return set;
    }

    public static void clearExternalTasks(Context c) {
        sp(c).edit().putString("external_tasks", "").apply();
    }

    public static void addExternalTask(Context c, String title) {
        if (title == null) {
            return;
        }
        String t = title.trim();
        if (t.isEmpty()) {
            return;
        }
        java.util.Set<String> set = externalTasks(c);
        if (set.contains(t) || set.size() >= 60) {
            return;
        }
        set.add(t);
        StringBuilder sb = new StringBuilder();
        for (String x : set) {
            sb.append(x).append('\n');
        }
        sp(c).edit().putString("external_tasks", sb.toString()).apply();
        Logs.i("[奖励] 已记住站外任务「" + t + "」，以后直接跳过");
    }
}
