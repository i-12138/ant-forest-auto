package com.inkstone.antforest;

/**
 * 全局参数。坐标均以 1080x2340（本机实测分辨率）为基准，
 * 运行时按实际屏幕等比缩放。
 */
public final class Config {

    /** 基准分辨率。 */
    public static final int BASE_W = 1080;
    public static final int BASE_H = 2340;

    /** 「找能量」药丸按钮中心。 */
    public static int findEnergyX = 936;
    public static int findEnergyY = 1572;

    /** 「一键收」按钮中心（仅好友森林有）。 */
    public static int oneKeyX = 539;
    public static int oneKeyY = 1392;

    /** 底部「领奖励」圆形入口中心。 */
    public static int rewardIconX = 445;
    public static int rewardIconY = 1580;

    /** 底部按钮带的上边界（用于排除误识别）。 */
    public static int bottomBarTop = 1490;

    // ---------------- 开关 ----------------

    /** 收好友能量。 */
    public static boolean collectFriends = true;
    /** 收「领奖励」里的活动奖励。 */
    public static boolean collectRewards = true;
    /** 顺手做「去看看/逛一逛」类跳转任务（会短暂离开支付宝，风险更高）。 */
    public static boolean browseTasks = true;

    // ---------------- 节奏 ----------------

    /** 自己森林最多识别几轮。 */
    public static int ownRounds = 8;
    /** 好友最多逛几位。 */
    public static int friendRounds = 15;
    /** 每位好友最多点几次「一键收」。 */
    public static int oneKeyTaps = 4;
    /** 点击间隔。 */
    public static long tapIntervalMs = 320;
    /** 是否保存调试帧（存到外部私有目录 frames/，便于核对识别效果）。 */
    public static boolean saveDebugFrames = true;
    /** 一次收取期间保持屏幕点亮的时长（分钟）；结束会立即松开。 */
    public static int screenOnMinutes = 8;
    /** 单次进入活动页最多点几次抽奖大按钮（点两次 = 抽一次 + 收下奖励）。 */
    public static int drawTaps = 8;

    public static EnergyBallDetector.Params ballParams() {
        EnergyBallDetector.Params p = new EnergyBallDetector.Params();
        // 成熟可收能量球：高饱和亮黄绿（实测 #BAF600 附近，S≈1.0 V≈0.96）
        p.hueMin = 62f;
        p.hueMax = 115f;
        p.satMin = 0.60f;
        p.valMin = 0.80f;
        p.minArea = 2600;
        p.maxArea = 26000;
        p.minAspect = 0.65f;
        p.maxAspect = 1.55f;
        p.mergeDistance = 40;
        p.sampleStep = 2;
        return p;
    }

    private Config() {
    }
}
