package com.inkstone.antforest;

/** 全局可调参数（先给保守默认值，实机上按需微调）。 */
public final class Config {

    /** 每页最多识别几轮能量球。 */
    public static int maxBallRounds = 14;
    /** 两次点击之间的间隔。 */
    public static long tapIntervalMs = 220;
    /** 是否收好友能量。 */
    public static boolean collectFriends = true;
    /** 最多逛几位好友。 */
    public static int friendRounds = 12;
    /** 是否领「领奖励」里的活动奖励。 */
    public static boolean collectRewards = true;
    /** 「找能量」按钮兜底坐标（-1 表示不用坐标）。 */
    public static int findEnergyX = -1;
    public static int findEnergyY = -1;

    public static EnergyBallDetector.Params ballParams() {
        return new EnergyBallDetector.Params();
    }

    private Config() {
    }
}
