package com.inkstone.antforest;

/**
 * 全局参数。坐标均以 1080x2340（本机实测分辨率）为基准，
 * 运行时按实际屏幕等比缩放。
 *
 * 注意：true/false 默认值只是"首次安装"的初值，
 * 每次开始任务前都会用 {@link Prefs#loadIntoConfig(android.content.Context)}
 * 覆盖成用户在界面上勾选的状态（定时/后台启动同样生效）。
 */
public final class Config {

    /** 基准分辨率。 */
    public static final int BASE_W = 1080;
    public static final int BASE_H = 2340;

    /** 「找能量」药丸按钮中心。 */
    public static int findEnergyX = 936;
    public static int findEnergyY = 1572;

    /** ④ 去抽奖：森林首页右上角「1t」挂件中心（红色角标显示剩余次数，下面写「还剩 N 天」）。 */
    public static int drawEntryX = 915;
    public static int drawEntryY = 455;

    /** ④ 去抽奖：抽奖页里那颗大黄按钮的参考中心（识别失败时兜底）。 */
    public static int drawPanelX = 540;
    public static int drawPanelY = 1680;

    /**
     * ④ 去抽奖：皮肤切换标签的候选点击位置（基准 1080x2340）。
     *
     * 实测（2026-12-31，1080x2340）：抽奖页顶部两个圆角标签左右平分：
     * 左标签约 [110,520]，右标签约 [540,920]，纵向 245~303。
     * 选中态的标签会更宽一点（左选中约 [100,540]，右选中约 [540,910]），
     * 所以取各自内缩后的中心点最稳：左 315,274；右 730,274。
     * 标签是画布画的、控件树里没有文字，只能按位置点；点完用画面指纹判断是否真的切了皮肤。
     */
    public static int[][] drawSkinTabs = {{315, 274}, {730, 274}};

    /**
     * 切换皮肤后画面指纹差异阈值，低于它认为"没切换"（或本来就只有这一个皮肤）。
     * 实测：同一皮肤重复截图差异 0.01~0.03；两个皮肤之间差异 0.22 左右。
     */
    public static float drawSkinSwitchDiff = 0.10f;

    /** 最多处理几个皮肤，防止来回抖动。 */
    public static int drawMaxSkins = 2; // 抽奖页只有两个皮肤标签（左 315/右 730），最多 2 个皮肤

    /** 抽奖结果弹层（"恭喜抽中"）底部 X 关闭按钮中心（基准 1080x2340，实测 540,2106）。 */
    public static int drawOverlayCloseX = 540;
    public static int drawOverlayCloseY = 2106;

    /** 活动插屏（"森林寻宝 赶紧点击抽奖吧"）底部 X 关闭按钮中心（基准 1080x2340，实测 540,1983）。 */
    public static int interstitialCloseX = 540;
    public static int interstitialCloseY = 1983;

    /** 每天第一次进森林时的宣传页/弹窗，最多尝试关闭几轮。 */
    public static int popupRounds = 6;

    /** 「一键收」按钮中心（仅好友森林有）。 */
    public static int oneKeyX = 539;
    public static int oneKeyY = 1392;

    /** 底部「领奖励」圆形入口中心。 */
    public static int rewardIconX = 445;
    public static int rewardIconY = 1580;

    /** 底部按钮带的上边界（用于排除误识别）。 */
    public static int bottomBarTop = 1490;

    // ---------------- 开关（功能互相独立） ----------------

    /** ① 收好友能量：找能量 + 一键收。 */
    public static boolean collectFriends = true;

    /** ② 领每日奖励：奖励面板里直接「领取」的到账奖励（不跳转）。 */
    public static boolean collectRewards = true;

    /**
     * ③ 做支付宝内活动（去看看/逛一逛/去参与）：已停用（默认 false）。
     * 用户要求（2026-12-31）：只做「点一下就领取」的奖励，需要跳转页面 / 跳外部 App 的活动一律不参与；
     * 代码里 collectRewards() 也不再处理任何浏览/跳转类活动。仅保留字段兼容旧配置。
     */
    public static boolean browseTasks = false;

    /** ④ 去抽奖：专门进「去抽奖」活动页，两个皮肤各自签到 + 抽完。 */
    public static boolean drawTasks = true;

    /** ⑤ 自动玩能量雨：奖励面板「玩一场能量雨」→ 立即开启 → 实时识别下落能量球并逐个点击。 */
    public static boolean collectRain = true;

    /** ⑤ 能量雨：游戏期间取帧节流间隔（毫秒）。球下落约 85~130 px/s，60ms 一帧（≈16 帧/秒）足够跟手。 */
    public static long rainFrameGapMs = 60;

    /** ⑤ 能量雨：单局最长时间（毫秒，安全上限，正常一局约 20 秒）。 */
    public static long rainMaxMs = 45000;

    /**
     * ⑤ 能量雨：两次点击之间的最小间隔（毫秒）。
     * 无障碍手势一次笔画 45ms，期间再 dispatchGesture 会把上一个手势顶掉（笔画没走完就不生效），
     * 所以两次点击必须串行等上一次结束——参考开源方案 AutoJS 的 press() 也是同步等待。
     */
    public static long rainTapIntervalMs = 60;

    /** ⑤ 能量雨：点击时给球的 y 加的下落提前量（像素）。取帧到落指有 ~100ms 延迟，球速 85~130px/s，补 25px 提高命中率。 */
    public static int rainPredictPx = 25;

    /** ⑤ 能量雨：连续这么久识别不到球就切「固定列盲点」模式（节日皮肤换色时颜色检测会失效；开源方案实测盲点可满分）。 */
    public static long rainBlindAfterMs = 3000;

    /**
     * ⑤ 能量雨：点「立即开启」后到开始点球之间的等待（毫秒）——页面加载 + 3-2-1 倒计时。
     * 实测（2027-01-02）：游戏进行中 HUD「已拯救能量/剩余时间」是画布画的，控件树里读不到，
     * 所以不能用「出现 HUD」当游戏开始信号，只能按时间推进。
     */
    public static long rainStartDelayMs = 4500;

    /** ⑤ 能量雨：从点球开始算的最长点球窗口（毫秒）。正常一局 ~20s，30s 后无论画面如何都不再点（防误触结算页按钮）。 */
    public static long rainPlayWindowMs = 30000;

    /** 省电：只在本轮收取期间取帧，结束后释放 MediaProjection（平时不占电）。 */
    public static boolean captureOnDemand = true;

    // ---------------- 节奏 ----------------

    /** 自己森林最多识别几轮。 */
    public static int ownRounds = 8;
    /** 好友最多逛几位（安全上限，正常由「找能量后页面不再切换」提前结束）。 */
    public static int friendRounds = 30;
    /** 每位好友最多点几次「一键收」（安全上限，正常由按钮消失提前结束）。 */
    public static int oneKeyTaps = 12;
    /** 判断「一键收」出现 / 消失时的采样次数。 */
    public static int oneKeyWaitTries = 8;
    /** 「一键收」采样间隔（毫秒）。 */
    public static long oneKeyWaitGap = 700;
    /** 点「找能量」最多尝试几次。 */
    public static int findEnergyTries = 2;
    /** 点击间隔。 */
    public static long tapIntervalMs = 320;
    /** 是否保存调试帧（存到外部私有目录 frames/，排障用；只保留最近 N 张，自动清理）。 */
    public static boolean saveDebugFrames = false;
    /** 调试帧最多保留多少张。 */
    public static int maxDebugFrames = 24;
    /** 一次收取期间保持屏幕点亮的时长（分钟）；结束会立即松开。 */
    public static int screenOnMinutes = 8;
    /** 单次进入活动页最多点几次抽奖大按钮。 */
    public static int drawTaps = 8;
    /** 站内活动默认停留时长（毫秒）；页面文案里带「浏览 N 秒」时按文案来。 */
    public static long browseDwellMs = 16000;
    /** 「逛一逛」类任务没有写时长时的默认停留（这类通常要求 15s）。 */
    public static long browseDwellLongMs = 16000;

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
