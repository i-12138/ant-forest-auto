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
        return sp(c).getBoolean("browse_tasks", true);
    }

    public static void setBrowseTasks(Context c, boolean v) {
        sp(c).edit().putBoolean("browse_tasks", v).apply();
    }
}
