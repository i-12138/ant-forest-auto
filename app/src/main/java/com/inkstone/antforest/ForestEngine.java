package com.inkstone.antforest;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.graphics.Rect;
import android.net.Uri;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityNodeInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自动化主流程（真机实测）：
 *  1. alipays:// 深链打开蚂蚁森林（优先由前台界面发起，避免后台启动被系统拦截）
 *  2. 自己森林：截图找亮绿能量球 → 逐个点击（被带离页面时自动回退并拉黑该位置）
 *  3. 好友森林：一直点「一键收」直到按钮消失 → 点「找能量」→ 下一位好友；
 *     点了「找能量」页面不再切换（且没有「一键收」）→ 好友能量收光，本轮结束
 *  4. 去抽奖：首页「1t」挂件 → 抽奖页 → 每个皮肤各自「每日签到」+ 抽完次数 → 切换下一个皮肤
 *  5. 领奖励面板：按两个互相独立的开关分别处理「每日奖励（点领取）」与
 *     「支付宝内活动（去看看/逛一逛/去参与）」；跳到淘宝/闲鱼等外部 App 的活动立即返回并记住跳过
 */
public class ForestEngine implements Runnable {

    public static final String FOREST_URI = "alipays://platformapi/startapp?appId=60000002";

    private static volatile boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    public static synchronized void start(Context ctx) {
        Logs.attach(ctx.getApplicationContext());
        if (running) {
            Logs.i("任务已在运行");
            return;
        }
        if (ForestAccessibilityService.get() == null) {
            Logs.i("无障碍服务未连接，请先在系统设置里开启（或点「一键自动准备」）");
            return;
        }
        if (!ScreenCaptureService.isReady()) {
            Logs.i("还没有截屏帧，请先点「一键自动准备」完成截图授权");
            return;
        }
        // 关键：定时 / 后台 / 通知拉起时进程可能是新起的，必须先读回用户勾选的开关，
        // 否则会用 Config 的默认值，表现就是"勾选不起作用"
        Prefs.loadIntoConfig(ctx);
        Logs.i("本轮开关：收好友=" + Config.collectFriends
                + " 每日奖励（仅点一下到账）=" + Config.collectRewards
                + " 去抽奖=" + Config.drawTasks
                + " 能量雨=" + Config.collectRain
                + " 省电取帧=" + Config.captureOnDemand
                + " 调试帧=" + Config.saveDebugFrames);
        running = true;
        Thread t = new Thread(new ForestEngine(ctx.getApplicationContext()), "forest-engine");
        t.setDaemon(true);
        t.start();
    }

    public static void stop() {
        if (running) {
            Logs.i("收到停止指令");
        }
        running = false;
    }

    private final Context ctx;
    private final float scaleX;
    private final float scaleY;
    private final List<Rect> blockedAreas = new ArrayList<>();
    private int ballTaps;
    private android.os.PowerManager.WakeLock screenLock;

    // 奖励面板（③ 站内活动）运行期状态
    private final Set<String> rewardBlocked = new HashSet<>();
    private final Set<String> rewardHandled = new HashSet<>();
    private int rewardClaimed;
    private int rewardSkippedHard;
    private int rewardSkippedOutside;

    private ForestEngine(Context ctx) {
        this.ctx = ctx;
        // 必须用真实屏幕尺寸（含导航栏），否则坐标会整体偏移一个导航栏高度
        DisplayMetrics dm = new DisplayMetrics();
        android.view.WindowManager wm =
                (android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(dm);
        this.scaleX = dm.widthPixels / (float) Config.BASE_W;
        this.scaleY = dm.heightPixels / (float) Config.BASE_H;
        Logs.i("屏幕 " + dm.widthPixels + "x" + dm.heightPixels
                + " 缩放 " + scaleX + "/" + scaleY);
    }

    private ForestAccessibilityService svc() {
        return ForestAccessibilityService.get();
    }

    @Override
    public void run() {
        long t0 = System.currentTimeMillis();
        try {
            Logs.i("=== 任务开始 ===");
            acquireScreen();
            // 上一轮结束时只是"暂停"了取帧，这里复用原录屏会话直接恢复，无需任何界面
            if (!ScreenCaptureService.isReady() && ScreenCaptureService.hasSession()) {
                ScreenCaptureService.resumeCapture(ctx);
                sleep(1200);
            }
            if (!ScreenCaptureService.isReady()) {
                Logs.i("屏幕取帧未就绪（没有截屏帧），任务终止");
                return;
            }
            if (!openForest()) {
                Logs.i("无法打开蚂蚁森林，任务终止");
                return;
            }
            sleep(9000);
            ensureForestHome("打开森林后");
            // 每天第一次进森林经常先弹宣传页/活动页：确认真的站在森林首页，否则逐个关掉
            saveFrame("01_forest");

            collectOwnForest();

            if (Config.collectFriends && running) {
                collectFriends();
            }
            // ④ 去抽奖：森林首页右上角「1t」挂件进入的独立抽奖页（不在领奖励面板里）
            if (Config.drawTasks && running) {
                collectDrawActivity();
            }
            // 奖励面板：只做「点一下直接到账」的领取（跳转类活动一律不做）。
            // 关掉「领每日奖励」时完全不打开面板。
            if (Config.collectRewards && running) {
                collectRewards();
            }
            // ⑤ 自动玩能量雨：奖励面板「玩一场能量雨」→ 立即开启 → 实时识别下落球并点击
            if (Config.collectRain && running) {
                collectRainActivity();
            }
            Logs.i("=== 任务结束：共点能量球 " + ballTaps + " 个，用时 "
                    + ((System.currentTimeMillis() - t0) / 1000) + "s ===");
        } catch (Throwable t) {
            Logs.i("任务异常: " + t);
        } finally {
            running = false;
            releaseScreen();
            // 省电：暂停取帧（保留录屏会话，下次到点不用再弹授权界面）
            if (Config.captureOnDemand) {
                ScreenCaptureService.pauseCapture(ctx);
            }
            // 跑完把屏幕锁回去：平时就是普通待机（省电），下次到点再自动解锁
            if (Prefs.hasPin(ctx)) {
                boolean ok = NoLock.lockNow(ctx);
                Logs.i("任务结束：已锁屏恢复待机（" + (ok ? "成功" : "无障碍未连接，锁屏失败") + "）");
            }
        }
    }

    // ------------------------------------------------------------ 屏幕

    /**
     * 收取期间点亮并保持屏幕：屏幕熄灭时 MediaProjection 取不到画面。
     * 用带超时的唤醒锁，任务结束（或超时）自动松开，平时不耗电。
     */
    private void acquireScreen() {
        try {
            if (screenLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager)
                        ctx.getSystemService(Context.POWER_SERVICE);
                if (pm == null) {
                    return;
                }
                screenLock = pm.newWakeLock(
                        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                                | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | android.os.PowerManager.ON_AFTER_RELEASE,
                        "antforest:run");
            }
            if (!screenLock.isHeld()) {
                screenLock.acquire(Config.screenOnMinutes * 60_000L);
                Logs.i("已点亮屏幕并保持 " + Config.screenOnMinutes + " 分钟");
            }
        } catch (Throwable t) {
            Logs.i("点亮屏幕失败: " + t);
        }
    }

    private void releaseScreen() {
        try {
            if (screenLock != null && screenLock.isHeld()) {
                screenLock.release();
                Logs.i("已松开屏幕唤醒锁，屏幕可正常熄灭");
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 基础：包名 / 深链

    private static boolean inAlipayPkg(String p) {
        return p != null && (p.contains("Alipay") || p.startsWith("com.alipay."));
    }

    private boolean inAlipay() {
        ForestAccessibilityService s = svc();
        return s != null && inAlipayPkg(s.activePackage());
    }

    private static String describePkg(String p) {
        return p == null || p.isEmpty() ? "未知" : p;
    }

    private boolean waitInAlipay(long ms) {
        long end = System.currentTimeMillis() + ms;
        do {
            if (inAlipay()) {
                return true;
            }
            sleep(250);
        } while (System.currentTimeMillis() < end && running);
        return inAlipay();
    }

    /**
     * 从外部应用（或其他非支付宝界面）回到支付宝。
     *
     * 真机结论（2026-12-31）：引擎在后台时，Android 10 的后台启动限制
     * （areBackgroundActivityStartsAllowed=false）会拦掉深链和 LaunchActivity，
     * 所以顺序是：返回键 →（不行）最近任务卡片 →（不行）回桌面深链（只在应用仍可见/被豁免时有效）。
     */
    private boolean recoverToAlipay(String pkg, String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        if (waitInAlipay(600)) {
            return true;
        }
        Logs.i("[" + where + "] 当前在外部应用（" + describePkg(pkg) + "），按一次返回");
        s.back();
        sleep(1000);
        if (waitInAlipay(1200)) {
            Logs.i("[" + where + "] 已返回支付宝");
            return true;
        }
        Logs.i("[" + where + "] 返回键退不出外部应用，改用「最近任务」卡片回到支付宝");
        if (s.openFromRecents("Alipay Ant Forest", "Alipay", "蚂蚁森林", "支付宝")) {
            if (waitInAlipay(3000)) {
                Logs.i("[" + where + "] 已通过最近任务回到支付宝");
                return true;
            }
        }
        Logs.i("[" + where + "] 最近任务没切回支付宝，回桌面尝试深链（后台可能被限制）");
        s.home();
        sleep(600);
        launchDeepLink();
        if (waitInAlipay(4500)) {
            Logs.i("[" + where + "] 已通过深链回到支付宝");
            return true;
        }
        return false;
    }

    /** 支付宝蚂蚁森林页面（标题含 Ant Forest，或画面里有「找能量」药丸 / 「领奖励」圆钮 / 「一键收」）。 */
    private boolean looksLikeForestPage() {
        ForestAccessibilityService s = svc();
        if (s == null || !inAlipayPkg(s.activePackage())) {
            return false;
        }
        String t = s.forestTitle();
        if (t != null && t.contains("Ant Forest")) {
            return true;
        }
        if (isFindEnergySummary(s)) {
            return true;   // 找能量结算页（「找能量共获得 xxg」+ 返回森林首页）
        }
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return false;
        }
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        boolean ok = Pixels.findEnergyButton(bmp, w, h) != null
                || Pixels.findRewardIcon(bmp, w, h) != null
                || Pixels.findOneKeyButton(bmp, w, h) != null;
        bmp.recycle();
        return ok;
    }

    private boolean waitForestVisible(long ms) {
        long end = System.currentTimeMillis() + ms;
        do {
            if (looksLikeForestPage()) {
                return true;
            }
            sleep(300);
        } while (System.currentTimeMillis() < end && running);
        return looksLikeForestPage();
    }

    private boolean launchDeepLink() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(FOREST_URI));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Logs.i("深链启动异常: " + t);
            return false;
        }
    }

    /**
     * 打开 / 回到蚂蚁森林。
     *
     * 关键：引擎线程在 App 处于后台时 ctx.startActivity 会被 Android 10 的后台启动限制拦下，
     * 所以没生效时改用前台中转界面（LaunchActivity OPEN_FOREST 模式）来发起深链。
     */
    private boolean openForest() {
        ForestAccessibilityService s = svc();
        String before = s == null ? "" : s.activePackage();
        Logs.i("打开蚂蚁森林（深链，当前前台：" + describePkg(before) + "）");
        launchDeepLink();
        if (waitForestVisible(6500)) {
            Logs.i("已用深链进入蚂蚁森林");
            return true;
        }
        Logs.i("深链未生效，尝试通过前台中转界面打开");
        try {
            Intent t = new Intent(ctx, LaunchActivity.class);
            t.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            t.putExtra(LaunchActivity.EXTRA_MODE, LaunchActivity.MODE_OPEN_FOREST);
            ctx.startActivity(t);
        } catch (Throwable e) {
            Logs.i("前台中转启动异常: " + e);
        }
        if (waitForestVisible(6500)) {
            Logs.i("已通过前台中转进入蚂蚁森林");
            return true;
        }
        Logs.i("打开蚂蚁森林失败（当前前台：" + describePkg(s == null ? "" : s.activePackage()) + "）");
        return false;
    }

    private boolean ensureForest() {
        if (looksLikeForestPage()) {
            return true;
        }
        return openForest() && waitForestVisible(2000);
    }

    /**
     * 「找能量」结算页（真机 2026-12-31）：好友能量全收完后点「找能量」，不再有下一位好友，
     * 而是弹出「找能量共获得 N g」的结算页（含任务列表 + 底部「返回森林首页」）。
     * 这就是好友收取的正常终点；顶栏返回箭头按两下（结算页 → 最后一位好友页 → 自家首页）即可回去。
     */
    private boolean isFindEnergySummary(ForestAccessibilityService s) {
        return s != null && inAlipayPkg(s.activePackage()) && s.hasText("找能量共获得");
    }

    /** 蚂蚁森林「稍等片刻…」加载页（绿色全屏）。 */
    private boolean isLoadingPage(ForestAccessibilityService s) {
        return s != null && s.hasText("稍等片刻");
    }

    /** 当前画面是否整体偏暗（有半透明黑色蒙层 / 活动插屏盖着）。 */
    private boolean isDarkFrame() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return false;
        }
        boolean d = Pixels.isDarkOverlay(bmp);
        bmp.recycle();
        return d;
    }

    /**
     * 关掉画布渲染的活动插屏（如点某些「立即领取」后弹出的「森林寻宝 赶紧点击抽奖吧」）。
     *
     * 真机（2026-12-31）：这类插屏没有控件节点、也没有关闭/跳过按钮，只有底部一个画布画的 X（540,1983）。
     * 系统返回键不能按：在支付宝里按返回会把整个蚂蚁森林退掉（实测退到了支付宝首页）。
     * 返回 true 表示处理掉了一个插屏。
     */
    private boolean dismissInterstitial(ForestAccessibilityService s) {
        if (s == null || !inAlipayPkg(s.activePackage()) || !isDarkFrame()) {
            return false;
        }
        Logs.i("[弹层] 画面整体变暗 → 判定有活动插屏盖在上面");
        if (s.closePopups()) {
            sleep(1200);
            if (!isDarkFrame()) {
                Logs.i("[弹层] 插屏已关闭（关闭按钮）");
                return true;
            }
        }
        int x = Math.round(Config.interstitialCloseX * scaleX);
        int y = Math.round(Config.interstitialCloseY * scaleY);
        s.tap(x, y);
        sleep(1600);
        boolean still = isDarkFrame();
        Logs.i("[弹层] 点插屏 X @" + x + "," + y + " 后" + (still ? "画面仍偏暗" : "插屏已关闭"));
        return !still;
    }

    // ------------------------------------------------------------ 页面状态

    /**
     * 森林首页是否真的可操作（没被宣传页/活动页盖住）。
     * 判据只看画面证据：在支付宝里，且能识别到首页的两个画布元素之一（「找能量」药丸 或「领奖励」圆钮）。
     */
    private boolean isForestHome() {
        ForestAccessibilityService s = svc();
        if (s == null || !inAlipayPkg(s.activePackage())) {
            return false;
        }
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return true;   // 没帧就先当作在首页，避免死循环
        }
        Point pill = Pixels.findEnergyButton(bmp, bmp.getWidth(), bmp.getHeight());
        Point reward = Pixels.findRewardIcon(bmp, bmp.getWidth(), bmp.getHeight());
        bmp.recycle();
        boolean ok = (pill != null || reward != null);
        Logs.i("[首页检查] 找能量=" + (pill != null) + " 领奖励=" + (reward != null)
                + " → " + (ok ? "在首页" : "被挡住了"));
        return ok;
    }

    /**
     * 确保停在可操作的森林首页（带宣传页/弹窗处理）。
     *
     * 规则：
     *  - 不在支付宝：先按返回（通常能退回支付宝）；退不回再回桌面走深链；
     *  - 在支付宝但不在蚂蚁森林：深链重开（最多 2 次）；
     *  - 在蚂蚁森林的其它页（好友森林 / 找能量结算页）：点小程序顶栏返回箭头（仍在支付宝内）；
     *  - 首页元素被盖住：只用安全白名单关弹窗、等画面稳定，反复不行就深链重开；
     *    绝不按系统返回（在蚂蚁森林根页面按返回会退出整个蚂蚁森林，甚至退回桌面）。
     */
    private boolean ensureForestHome(String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        int reopenTries = 0;
        int stuck = 0;
        for (int round = 1; round <= 10 && running; round++) {
            if (isForestHome()) {
                if (round > 1) {
                    Logs.i("[" + where + "] 第 " + (round - 1) + " 轮后回到森林首页");
                }
                return true;
            }
            String pkg = s.activePackage();
            if (pkg.isEmpty()) {
                sleep(400);
                continue;
            }
            if (!inAlipayPkg(pkg)) {
                if (reopenTries >= 2) {
                    Logs.i("[" + where + "] 回不到支付宝，放弃该阶段");
                    return false;
                }
                reopenTries++;
                if (recoverToAlipay(pkg, where)) {
                    continue;
                }
                Logs.i("[" + where + "] 回不到支付宝，放弃该阶段");
                return false;
            }
            // 仍在支付宝里
            if (dismissInterstitial(s)) {
                stuck = 0;
                continue;
            }
            if (isFindEnergySummary(s)) {
                Logs.i("[" + where + "] 当前是「找能量」结算页，点返回箭头回到好友页");
                if (s.tapBackArrow()) {
                    sleep(1800);
                    continue;
                }
            }
            if (s.closePopups()) {
                sleep(1200);
                continue;
            }
            if (!looksLikeForestPage()) {
                if (reopenTries >= 2) {
                    Logs.i("[" + where + "] 不在蚂蚁森林且重开无效，放弃该阶段");
                    return false;
                }
                reopenTries++;
                openForest();
                continue;
            }
            // 在蚂蚁森林页，但认不出首页元素：可能在加载/被弹层挡住，先等再判断
            if (isLoadingPage(s)) {
                sleep(800);
                continue;
            }
            stuck++;
            if (stuck >= 3) {
                if (reopenTries >= 2) {
                    Logs.i("[" + where + "] 首页元素始终被挡住，放弃该阶段");
                    return false;
                }
                reopenTries++;
                stuck = 0;
                Logs.i("[" + where + "] 首页元素被挡住，深链重开蚂蚁森林 " + reopenTries + "/2");
                openForest();
                continue;
            }
            Logs.i("[" + where + "] 在蚂蚁森林但识别不到首页元素，等画面稳定再判断（" + stuck + "/3）");
            sleep(1000);
        }
        boolean ok = isForestHome();
        if (!ok) {
            Logs.i("[" + where + "] 没能回到森林首页，跳过该阶段");
        }
        return ok;
    }

    /** 确认仍在蚂蚁森林页面（容忍无障碍树抖动/加载页：标题读不到时用画面证据判断）。 */
    private boolean ensureForestPage(String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        int recoverTries = 0;
        for (int i = 0; i < 10 && running; i++) {
            String pkg = s.activePackage();
            if (pkg.isEmpty()) {
                sleep(400);
                continue;
            }
            if (!inAlipayPkg(pkg)) {
                if (recoverTries >= 2) {
                    return false;
                }
                recoverTries++;
                if (recoverToAlipay(pkg, where)) {
                    continue;
                }
                return false;
            }
            if (dismissInterstitial(s)) {
                recoverTries = 0;
                continue;
            }
            if (isLoadingPage(s)) {
                sleep(700);
                continue;
            }
            if (isFindEnergySummary(s)) {
                return true;
            }
            String t = s.forestTitle();
            if (t != null) {
                if (t.contains("Ant Forest")) {
                    return true;
                }
                Logs.i("[" + where + "] 标题不是蚂蚁森林（" + t + "），点小程序返回箭头");
                if (s.tapBackArrow()) {
                    sleep(1500);
                    continue;
                }
                sleep(600);
                continue;
            }
            // 标题读不到（无障碍抖动）：看画面有没有森林元素，有就按仍在森林处理
            if (looksLikeForestPage()) {
                return true;
            }
            sleep(400);
        }
        return looksLikeForestPage();
    }

    /** 自己的森林首页：画面能看到「领奖励」圆钮且没有「一键收」（有「一键收」说明在好友森林）。 */
    private boolean isOwnForestHome() {
        ForestAccessibilityService s = svc();
        if (s == null || !inAlipayPkg(s.activePackage())) {
            return false;
        }
        // 标题可读且明确是自家森林（"Ant Forest"，不带 "'s"）时，「找能量」药丸也可以作为首页证据；
        // 好友森林的标题是 "xxx's Ant Forest"，不会被误判。
        String t = s.forestTitle();
        boolean ownTitle = t != null && t.contains("Ant Forest") && !t.contains("'s Ant Forest");
        // 画面识别在页面切换动画期间可能拿到上一帧，连续取 3 帧（间隔 450ms）任意一帧命中即可
        for (int k = 0; k < 3 && running; k++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp != null) {
                boolean reward = Pixels.findRewardIcon(bmp, bmp.getWidth(), bmp.getHeight()) != null;
                boolean oneKey = Pixels.findOneKeyButton(bmp, bmp.getWidth(), bmp.getHeight()) != null;
                boolean pill = ownTitle && Pixels.findEnergyButton(bmp, bmp.getWidth(), bmp.getHeight()) != null;
                bmp.recycle();
                if (!oneKey && (reward || pill)) {
                    return true;
                }
            }
            if (k < 2) {
                sleep(450);
            }
        }
        return false;
    }

    /**
     * 是否在「自家森林首页」这个根页面（用于决定能不能点小程序返回箭头）。
     * 标题可读时以标题为准（"Ant Forest" 且不是好友页）；标题读不到时要求同时看到「找能量」+「领奖励」+ 没有「一键收」。
     */
    private boolean atOwnForestRoot(ForestAccessibilityService s) {
        if (s == null || !inAlipayPkg(s.activePackage())) {
            return false;
        }
        String t = s.forestTitle();
        if (t != null) {
            if (t.contains("'s Ant Forest")) {
                return false;
            }
            if (t.contains("Ant Forest")) {
                return true;
            }
            // 标题明确是别的页面（中文标题的其它小程序页）
            return false;
        }
        // 标题读不到：看画面（自家首页 = 有「找奖励」圆钮 + 没有「一键收」）
        return isOwnForestHome();
    }

    private boolean looksLikeFriendForest() {        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return false;
        }
        boolean oneKey = Pixels.findOneKeyButton(bmp, bmp.getWidth(), bmp.getHeight()) != null;
        boolean reward = Pixels.findRewardIcon(bmp, bmp.getWidth(), bmp.getHeight()) != null;
        bmp.recycle();
        return oneKey && !reward;
    }

    /**
     * 回到「自己的森林首页」（或已打开的奖励面板）。抽奖 / 领奖励前调用。
     *
     * 只走三条安全路：
     *  1) 好友森林 / 找能量结算页 → 点小程序顶栏返回箭头（仍在支付宝/蚂蚁森林内）；
     *  2) 自家首页但元素认不出来 → 关弹窗 + 等画面稳定，反复不行就深链重开；
     *  3) 其它不知名页面 → 深链重开（最多 2 次），最后放弃。
     * 绝不在支付宝/蚂蚁森林里按系统返回 —— 那会退出整个蚂蚁森林，甚至退到桌面。
     */
    private boolean ensureOwnForestHome(String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        int reopenTries = 0;
        int stuck = 0;
        for (int round = 1; round <= 10 && running; round++) {
            String pkg = s.activePackage();
            if (pkg.isEmpty()) {
                sleep(400);
                continue;
            }
            if (!inAlipayPkg(pkg)) {
                if (reopenTries >= 2) {
                    Logs.i("[" + where + "] 回不到支付宝，放弃");
                    return false;
                }
                reopenTries++;
                if (recoverToAlipay(pkg, where)) {
                    continue;
                }
                Logs.i("[" + where + "] 回不到支付宝，放弃");
                return false;
            }
            if (isFindEnergySummary(s)) {
                Logs.i("[" + where + "] 当前是「找能量」结算页，点返回箭头回到好友页");
                if (s.tapBackArrow()) {
                    sleep(1800);
                    continue;
                }
            }
            if (dismissInterstitial(s)) {
                stuck = 0;
                continue;
            }
            if (s.hasText("正在跳转") && s.tapBackArrow()) {
                // 任务链接的「正在跳转 / 打开淘宝」中间页：点返回箭头退回蚂蚁森林原页面
                Logs.i("[" + where + "] 当前是跳转中间页，点返回箭头退回蚂蚁森林");
                sleep(1800);
                continue;
            }
            if (isOwnForestHome()) {
                return true;
            }
            if (isRewardPanelOpen(s)) {
                return true;
            }
            String t = s.forestTitle();
            if (t != null && t.contains("'s Ant Forest")) {
                Logs.i("[" + where + "] 当前在好友森林，点小程序返回箭头回自己的森林");
                if (s.tapBackArrow()) {
                    sleep(1800);
                    continue;
                }
                if (reopenTries < 2) {
                    reopenTries++;
                    openForest();
                    sleep(800);
                    continue;
                }
                Logs.i("[" + where + "] 无法离开好友森林，放弃");
                return false;
            }
            if (t != null && t.contains("Ant Forest")) {
                // 标题是自家森林（或标题相同的页面），但画面没认出首页元素
                if (isLoadingPage(s)) {
                    sleep(800);
                    continue;
                }
                if (s.closePopups()) {
                    sleep(1200);
                    continue;
                }
                stuck++;
                if (stuck >= 3) {
                    if (reopenTries >= 2) {
                        Logs.i("[" + where + "] 识别不到自己的森林首页，放弃");
                        return false;
                    }
                    reopenTries++;
                    stuck = 0;
                    Logs.i("[" + where + "] 标题是自家森林但识别不到首页元素，深链重开 " + reopenTries + "/2");
                    openForest();
                    continue;
                }
                Logs.i("[" + where + "] 标题是自家森林但识别不到首页元素，等画面稳定（" + stuck + "/3）");
                sleep(1000);
                continue;
            }
            // 其它页面（蚂蚁森林里的其它子页面，如任务页 / 会员中心 / 寻宝页）
            if ((looksLikeFriendForest() || !atOwnForestRoot(s)) && s.tapBackArrow()) {
                Logs.i("[" + where + "] 当前在蚂蚁森林的其它页，点小程序返回箭头退一层");
                sleep(2000);
                continue;
            }
            if (s.closePopups()) {
                sleep(1000);
                continue;
            }
            if (reopenTries < 2) {
                reopenTries++;
                Logs.i("[" + where + "] 不在自己的森林（标题=" + t + "），深链重开 " + reopenTries + "/2");
                openForest();
                sleep(800);
                continue;
            }
            Logs.i("[" + where + "] 不在自己的森林且重开无效，放弃");
            return false;
        }
        boolean ok = isOwnForestHome() || isRewardPanelOpen(s);
        if (!ok) {
            Logs.i("[" + where + "] 没能回到自己的森林首页");
        }
        return ok;
    }

    private void sleep(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (running && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(Math.min(150, Math.max(1, end - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 存一帧调试图（JPEG，体积约为 PNG 的 1/8；只保留最近 maxDebugFrames 张，自动清理最旧的）。 */
    private void saveFrame(String tag) {
        if (!Config.saveDebugFrames) {
            return;
        }
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return;
        }
        try {
            File dir = ctx.getExternalFilesDir("frames");
            if (dir == null) {
                return;
            }
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, tag + "_" + System.currentTimeMillis() + ".jpg");
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, fos);
            fos.close();
            trimFrames(dir);
        } catch (Throwable ignored) {
        } finally {
            bmp.recycle();
        }
    }

    private void trimFrames(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null) {
                return;
            }
            List<File> all = new ArrayList<>(Arrays.asList(files));
            int max = Math.max(4, Config.maxDebugFrames);
            if (all.size() <= max) {
                return;
            }
            all.sort((a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            int remove = all.size() - max;
            for (int i = 0; i < remove; i++) {
                // 只清理本应用生成的帧文件（含旧版本留下的 .png）
                String n = all.get(i).getName();
                if (n.endsWith(".jpg") || n.endsWith(".png")) {
                    //noinspection ResultOfMethodCallIgnored
                    all.get(i).delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 自己森林

    private void collectOwnForest() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        int emptyRounds = 0;
        for (int round = 1; round <= Config.ownRounds && running; round++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp == null) {
                Logs.i("没拿到屏幕帧，重试");
                sleep(1000);
                continue;
            }
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);
            List<EnergyBallDetector.Ball> balls =
                    EnergyBallDetector.detect(pixels, w, h, Config.ballParams());
            bmp.recycle();

            List<EnergyBallDetector.Ball> usable = new ArrayList<>();
            for (EnergyBallDetector.Ball b : balls) {
                if (!isExcludedUiArea(b.x, b.y) && !isBlocked(b.x, b.y)) {
                    usable.add(b);
                }
            }
            Logs.i("[自己] 第" + round + "轮：候选 " + balls.size() + "，可用 " + usable.size());
            if (usable.isEmpty()) {
                emptyRounds++;
                if (emptyRounds >= 2) {
                    break;
                }
                sleep(1200);
                continue;
            }
            emptyRounds = 0;
            for (EnergyBallDetector.Ball b : usable) {
                if (!running) {
                    return;
                }
                Logs.i("[自己] 点击能量球 " + b);
                s.tap(b.x, b.y);
                ballTaps++;
                sleep(Config.tapIntervalMs + 150);
                if (!looksLikeForestPage()) {
                    Logs.i("[自己] 被带离森林页，拉黑该位置并回退");
                    blockedAreas.add(new Rect(b.x - 90, b.y - 90, b.x + 90, b.y + 90));
                    if (!ensureForest()) {
                        return;
                    }
                    sleep(2500);
                }
            }
            sleep(600);
        }
        Logs.i("[自己] 收能量结束");
    }

    /** 排除固定 UI（HUD、Protect 徽章、领奖/排行榜、左侧小窗、底部按钮带）。 */
    private boolean isExcludedUiArea(int px, int py) {
        int bx = Math.round(px / scaleX);
        int by = Math.round(py / scaleY);
        if (by < 400) {
            return true; // 顶部标题 + 头像 + Protect 上沿
        }
        if (bx > 850 && by < 620) {
            return true; // 右上 Protect 叶子 / 1t 徽章
        }
        if (bx > 820 && by > 700 && by < 1000) {
            return true; // 右侧 领奖 + 排行榜
        }
        if (bx < 180 && by > 980 && by < 1180) {
            return true; // 左侧 0g 小窗
        }
        return by >= 1460;   // 底部按钮带（消息/背包/领奖励/找能量）
    }

    private boolean isBlocked(int px, int py) {
        for (Rect r : blockedAreas) {
            if (r.contains(px, py)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 好友

    private static final int FE_NOT_FOUND = 0;
    private static final int FE_SWITCHED = 1;
    private static final int FE_NO_SWITCH = 2;
    /** 点「找能量」后出现「找能量共获得」结算页 —— 好友能量已经全部收完（正常终点）。 */
    private static final int FE_SUMMARY = 3;

    /**
     * 好友能量：完全按"按钮状态 + 页面是否切换"驱动，不再靠固定的好友数/固定点击次数。
     *
     *   有「一键收」           → 继续点，直到按钮消失
     *   「一键收」消失         → 点「找能量」去下一位好友
     *   点完页面不再切换、也没有「一键收」 → 好友能量收光 → 停止（本轮结束标志）
     *
     * 注意：点「找能量」后如果页面没切换，绝不能乱点别处（旧版会去点关闭图标，
     * 把整个蚂蚁森林关掉、退回支付宝首页，然后在首页乱点拉起外部 App）。
     */
    private void collectFriends() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        Logs.i("[好友] 规则：有「一键收」就收，收到按钮消失 → 点「找能量」去下一家；"
                + "点了「找能量」页面不再切换且没有「一键收」→ 判定收光并停止");

        int r0 = clickFindEnergy("好友·进入");
        if (r0 == FE_NOT_FOUND) {
            Logs.i("[好友] 点不到「找能量」，跳过好友收取");
            return;
        }
        if (r0 == FE_SUMMARY) {
            Logs.i("[好友] 点「找能量」直接出现「找能量共获得」结算页 → 好友能量已收完");
            ensureOwnForestHome("好友结束");
            return;
        }
        if (r0 == FE_NO_SWITCH && findOneKey() == null) {
            Logs.i("[好友] 点「找能量」后页面没有切换，也没有「一键收」→ 好友能量已收光，跳过好友收取");
            ensureOwnForestHome("好友结束");
            return;
        }

        int friends = 0;
        int withEnergy = 0;
        int tapsTotal = 0;
        while (running && friends < Config.friendRounds) {
            friends++;
            if (!ensureForestPage("好友" + friends)) {
                Logs.i("[好友] 当前不在森林页且回不去，结束好友收取");
                break;
            }
            int taps = collectOneKeyUntilGone(friends);
            tapsTotal += taps;
            if (taps > 0) {
                withEnergy++;
            } else {
                Logs.i("[好友" + friends + "] 页面上没有「一键收」，视为无成熟能量");
            }
            saveFrame("friend" + friends + "_done");

            int res = clickFindEnergy("好友" + friends);
            if (res == FE_NOT_FOUND) {
                Logs.i("[好友] 「找能量」不可用，结束好友收取");
                break;
            }
            if (res == FE_SUMMARY) {
                Logs.i("[好友] 出现「找能量共获得」结算页 → 好友能量已收完，停止好友收取");
                break;
            }
            if (res == FE_NO_SWITCH) {
                // 没切换：先看看是不是动画/加载慢，页面上还有「一键收」就继续收当前好友
                if (findOneKey() != null) {
                    Logs.i("[好友" + friends + "] 页面未切换但仍有「一键收」，继续处理当前好友");
                    continue;
                }
                Logs.i("[好友] 点「找能量」后页面不再切换，也没有「一键收」"
                        + " → 好友能量已收光，停止好友收取");
                break;
            }
            Logs.i("[好友" + friends + "] 已切到下一位好友");
        }
        if (friends >= Config.friendRounds) {
            Logs.i("[好友] 已达安全上限 " + Config.friendRounds + " 位，结束好友收取");
        }
        Logs.i("[好友] 结束：共 " + friends + " 位，有能量 " + withEnergy
                + " 位，共点「一键收」" + tapsTotal + " 次");
        ensureOwnForestHome("好友结束");
    }

    /** 截图找「一键收」按钮中心；不存在（已收完）返回 null。 */
    private Point findOneKey() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return null;
        }
        Point p = Pixels.findOneKeyButton(bmp, bmp.getWidth(), bmp.getHeight());
        bmp.recycle();
        return p;
    }

    private int[] grabSig() {
        Bitmap b = ScreenCaptureService.grab();
        if (b == null) {
            return null;
        }
        int[] sig = Pixels.signature(b);
        b.recycle();
        return sig;
    }

    /** 定位「找能量」药丸（最多重试 4 次；不盲点固定坐标，避免误入活动页）。 */
    private Point locateFindEnergy() {
        for (int k = 0; k < 4 && running; k++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp != null) {
                Point p = Pixels.findEnergyButton(bmp, bmp.getWidth(), bmp.getHeight());
                bmp.recycle();
                if (p != null) {
                    return p;
                }
            }
            sleep(600);
        }
        return null;
    }

    /**
     * 点「找能量」切到下一位好友。
     *
     * @return {@link #FE_NOT_FOUND} 没识别到按钮；{@link #FE_SWITCHED} 已切到下一位；
     *         {@link #FE_NO_SWITCH} 点出去了但页面没切换（可能已到尽头）
     */
    private int clickFindEnergy(String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return FE_NOT_FOUND;
        }
        if (!ensureForestPage(where)) {
            Logs.i("[" + where + "] 不在森林页，放弃点「找能量」");
            return FE_NOT_FOUND;
        }
        if (isFindEnergySummary(s)) {
            return FE_SUMMARY;
        }
        int[] beforeSig = grabSig();
        int tries = Math.max(1, Config.findEnergyTries);
        for (int attempt = 1; attempt <= tries && running; attempt++) {
            Point p = locateFindEnergy();
            if (p == null) {
                Logs.i("[" + where + "] 第" + attempt + "次没识别到「找能量」按钮（不盲点，避免误入活动页）");
                if (s.closePopups()) {
                    sleep(800);
                }
                continue;
            }
            Logs.i("[" + where + "] 定位到「找能量」@" + p.x + "," + p.y + "，点击");
            if (!s.tap(p.x, p.y)) {
                Logs.i("「找能量」手势下发失败");
                continue;
            }
            // 等页面切换：出现好友标题 / 出现「一键收」/ 画面明显变化（连续两帧）/ 出现「找能量共获得」结算页
            long end = System.currentTimeMillis() + 8000;
            int changed = 0;
            while (System.currentTimeMillis() < end && running) {
                sleep(450);
                String pkg = s.activePackage();
                if (!pkg.isEmpty() && !inAlipayPkg(pkg)) {
                    Logs.i("[" + where + "] 点「找能量」后跳出了支付宝（" + pkg + "）");
                    break;
                }
                if (isFindEnergySummary(s)) {
                    Logs.i("[" + where + "] 出现「找能量共获得」结算页（好友能量收完）");
                    return FE_SUMMARY;
                }
                if (isLoadingPage(s)) {
                    changed = 0;   // 「稍等片刻…」绿屏加载页：等它加载完再判断
                    continue;
                }
                if (findOneKey() != null || s.isFriendForest()) {
                    Logs.i("[" + where + "] 已进入好友森林：" + s.forestTitle());
                    return FE_SWITCHED;
                }
                int[] now = grabSig();
                float d = Pixels.signatureDiff(beforeSig, now);
                if (d > 0.12f) {
                    changed++;
                    if (changed >= 2) {
                        Logs.i("[" + where + "] 画面已切换（差异 "
                                + String.format(Locale.US, "%.3f", d) + "）");
                        return FE_SWITCHED;
                    }
                } else {
                    changed = 0;
                }
            }
            Logs.i("[" + where + "] 第" + attempt + "次点「找能量」后页面没有切换（标题："
                    + s.forestTitle() + "）");
            saveFrame("find_energy_no_switch");
            return FE_NO_SWITCH;
        }
        return FE_NO_SWITCH;
    }

    /** 反复点「一键收」直到按钮消失（连续两帧都找不到才算消失）。返回点击次数。 */
    private int collectOneKeyUntilGone(int friendIndex) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return 0;
        }
        int taps = 0;
        int miss = 0;
        int guard = Math.max(1, Config.oneKeyTaps);
        while (running && taps < guard) {
            if (!inAlipay()) {
                Logs.i("[好友" + friendIndex + "] 已跳出支付宝，结束这一位的收取");
                break;
            }
            Point p = findOneKey();
            if (p == null) {
                if (++miss >= 2) {
                    break;
                }
                sleep(Config.oneKeyWaitGap);
                continue;
            }
            miss = 0;
            Logs.i("[好友" + friendIndex + "] 点「一键收」@" + p.x + "," + p.y
                    + "（第 " + (taps + 1) + " 次）");
            s.tap(p.x, p.y);
            taps++;
            ballTaps++;
            sleep(1500);
            if (!inAlipay()) {
                Logs.i("[好友" + friendIndex + "] 点击后跳出了支付宝");
                break;
            }
        }
        if (taps > 0) {
            Logs.i("[好友" + friendIndex + "] 「一键收」共点 " + taps + " 次，按钮已消失");
        }
        return taps;
    }

    // ------------------------------------------------------------ 领奖励

    /** 奖励面板条目只有两类：领取(②) / 浏览(③)。抽奖不在此面板，见 collectDrawActivity()。 */
    private static final int KIND_NONE = -1;
    private static final int KIND_CLAIM = 0;
    private static final int KIND_BROWSE = 1;

    /**
     * 分类：行标题里带「逛 / 看 / 参与 / 抽 / 浏览」的一律按站内活动（要停留浏览 + 退回），
     * 哪怕按钮写的是「立即领取」（真机：行「逛一逛神奇物种」的按钮就是「立即领取」）；
     * 其余看按钮文案：独立的「领取 / 去领取」= 直接到账（每日奖励），其它 = 站内活动。
     */
    private static int classify(String label, String title) {
        if (title.contains("逛") || title.contains("看") || title.contains("参与")
                || title.contains("抽") || title.contains("浏览")) {
            return KIND_BROWSE;
        }
        return isDirectClaim(label) ? KIND_CLAIM : KIND_BROWSE;
    }

    private static String kindName(int kind) {
        return kind == KIND_CLAIM ? "每日奖励" : "站内活动";
    }

    /** 面板里"点了就直接到账"的按钮（不会离开面板）。 */
    private static boolean isDirectClaim(String label) {
        if (!label.contains("领取")) {
            return false;
        }
        return !label.contains("去看看") && !label.contains("逛一逛")
                && !label.contains("去参与") && !label.contains("去抽奖")
                && !label.contains("去逛逛");
    }

    private static final class RewardTask {
        String title = "";
        String label = "";
        int kind;
        int cx;
        int cy;
        String key = "";
        long dwellMs;
    }

    private boolean isRewardPanelOpen(ForestAccessibilityService s) {
        if (s == null) {
            return false;
        }
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = ForestAccessibilityService.label(n).trim();
            // 「关闭奖励弹窗」是面板右上角 X 的 desc：只要面板开着它就一定在控件树里（列表滚到哪都在）
            if (t.contains("关闭奖励弹窗") || t.contains("我的活力值") || t.contains("坚持绿色承诺")) {
                return true;
            }
        }
        return false;
    }

    /** 打开奖励面板（先看是否已打开；定位不到「领奖励」圆钮时不做盲点）。 */
    private boolean openRewardPanel(ForestAccessibilityService s) {
        if (s == null) {
            return false;
        }
        if (isRewardPanelOpen(s)) {
            return true;
        }
        for (int attempt = 1; attempt <= 8 && running; attempt++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp == null) {
                return false;
            }
            Point p = Pixels.findRewardIcon(bmp, bmp.getWidth(), bmp.getHeight());
            bmp.recycle();
            if (p == null) {
                Logs.i("第" + attempt + "次没定位到「领奖励」圆钮");
                if (attempt == 3 || attempt == 5) {
                    // 可能页面还在加载 / 被带回子页：先确保停在自家森林首页再重试定位
                    if (isLoadingPage(s)) {
                        sleep(1500);
                    } else if (!looksLikeForestPage()) {
                        ensureOwnForestHome("领奖励重试");
                    }
                }
                sleep(1100);
                continue;
            }
            Logs.i("定位到「领奖励」圆钮 @" + p.x + "," + p.y);
            s.tap(p.x, p.y);
            for (int w = 0; w < 6 && running; w++) {
                sleep(1000);
                if (isRewardPanelOpen(s)) {
                    return true;
                }
            }
            Logs.i("第" + attempt + "次没打开奖励面板");
        }
        return isRewardPanelOpen(s);
    }

    /**
     * 奖励面板（② 每日奖励）：只做「点一下直接到账」的领取。
     *
     * 用户要求（2026-12-31）：
     *  - 面板里很多奖励点一下「立即领取」就到账，不用跳转过去 —— 只做这种；
     *  - 需要跳转页面 / 跳转外部 App 的活动一律不参与（以前是点进去停留再返回，容易跳出支付宝、风险大）；
     *  - 活动列表的相对位置每天都会变，认不准、不好做的就不做（直接跳过，不硬试）。
     *
     * 每次点完一个「立即领取」后的观察窗口（1.6 秒轮询是否跳出支付宝 + 再等 0.6 秒看页面）：
     *  - 前台包名变成非支付宝 → 跳到外部 App：立刻回支付宝，记入「不做的活动」名单（持久化）；
     *  - 画面整体变暗 → 弹出活动插屏（如「森林寻宝 赶紧点击抽奖吧」）：点底部 X 关掉，记入「不做的活动」；
     *  - 奖励面板不在前台（被带到别的页面）→ 顶栏返回箭头退回面板，记入「不做的活动」；
     *  - 以上都没有 → 确实点一下就到的领取，计为成功。
     */
    private void collectRewards() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        Logs.i("[奖励] 本次范围：只做「点一下直接到账」的领取；需要跳转页面/外部 App 的活动一律不做");
        rewardClaimed = 0;
        rewardSkippedHard = 0;
        rewardSkippedOutside = 0;
        rewardHandled.clear();
        rewardBlocked.clear();
        rewardBlocked.addAll(Prefs.externalTasks(ctx));
        if (!rewardBlocked.isEmpty()) {
            Logs.i("[奖励] 已记住不做的活动：" + rewardBlocked);
        }

        if (!ensureOwnForestHome("领奖励前")) {
            Logs.i("[奖励] 回不到自己的森林首页，跳过奖励环节");
            return;
        }
        if (!openRewardPanel(s)) {
            Logs.i("[奖励] 奖励面板没打开，跳过奖励环节");
            return;
        }
        saveFrame("10_reward_panel");

        int vitalityBefore = s.readNumberBelow("活力值");
        int scrolls = 0;
        int iter = 0;
        while (running && iter < 40) {
            iter++;
            if (dismissInterstitial(s)) {
                scrolls = 0;
                continue;   // 插屏只会盖在面板上（画布层），关掉后面板还在，重新挑任务
            }
            if (!isRewardPanelOpen(s)) {
                // 面板被关掉了 / 被带到了别的页面：统一恢复回奖励面板再挑任务
                if (!recoverToRewardPanel(s, "循环检查")) {
                    Logs.i("[奖励] 回不到奖励面板，结束奖励环节");
                    break;
                }
                scrolls = 0;
                continue;
            }
            RewardTask t = pickRewardTask(s);
            if (t == null) {
                if (scrolls < 4) {
                    scrolls++;
                    Logs.i("[奖励] 当前屏没有「点一下就到账」的了，上滑第 " + scrolls + " 屏继续找");
                    s.swipe(540, 1900, 540, 1050, 420);
                    sleep(1500);
                    continue;
                }
                Logs.i("[奖励] 没有更多可处理的奖励项");
                break;
            }
            rewardHandled.add(t.key);
            Logs.i("[奖励] 点（立即领取）：" + (t.title.isEmpty() ? "" : t.title + " / ") + t.label
                    + " @" + t.cx + "," + t.cy);
            s.tap(t.cx, t.cy);

            // 观察窗口 1：是否跳出支付宝（跳外部 App 的活动不参与）
            String left = waitLeavingAlipay(s, 1600);
            if (!left.isEmpty()) {
                if (!onExternalRewardTask(s, t, left)) {
                    return;
                }
                scrolls = 0;
                continue;
            }
            sleep(600);
            // 观察窗口 2：弹出活动插屏（画布蒙层）→ 不是直接到账，关掉并记下来不做
            if (isDarkFrame()) {
                markHardTask(t, "弹出了活动插屏");
                dismissInterstitial(s);
                scrolls = 0;
                continue;
            }
            // 观察窗口 3：被带到别的页面 → 不是直接到账，退回面板并记下来不做
            if (!isRewardPanelOpen(s)) {
                markHardTask(t, "跳转到了别的页面");
                if (!recoverToRewardPanel(s, "跳转返回")) {
                    Logs.i("[奖励] 回不到奖励面板，结束奖励环节");
                    break;
                }
                scrolls = 0;
                continue;
            }
            // 仍在面板：确实是点一下就到账的领取（按钮会变「已领取」或该行消失）；顺手点掉白名单小确认框
            rewardClaimed++;
            s.dismissPopups();
        }
        int vitalityAfter = s.readNumberBelow("活力值");
        String delta = (vitalityBefore >= 0 && vitalityAfter >= 0)
                ? ("，活力值 " + vitalityBefore + " → " + vitalityAfter
                    + "（+" + (vitalityAfter - vitalityBefore) + "）")
                : "";
        Logs.i("[奖励] 领取成功 " + rewardClaimed + " 次，跳过（插屏/跳转） " + rewardSkippedHard
                + " 条，跳出外部 App " + rewardSkippedOutside + " 条" + delta);

        // 关掉奖励面板（点面板右上角 X，desc=关闭奖励弹窗）。不按系统返回：在首页根页面按返回会退出蚂蚁森林。
        if (isRewardPanelOpen(s)) {
            if (dismissInterstitial(s)) {
                sleep(800);
            }
            if (!s.closeRewardPanel()) {
                Logs.i("[奖励] 面板上没有可点的 X，保持原样（下次运行会自动处理）");
            } else {
                sleep(900);
            }
        }
    }

    /** 记下「不好做」的活动：本次直接跳过，并持久化到「不做的活动」名单（以后运行也不再点）。 */
    private void markHardTask(RewardTask t, String why) {
        rewardSkippedHard++;
        if (t.title.isEmpty()) {
            // 认不出是哪一行：只在本次跳过（不写名单，避免把「立即领取」这种通用按钮文案写进去）
            Logs.i("[奖励] 点了会「" + why + "」→ 不是点一下就到账，本次跳过（未识别行标题，不记名单）");
            return;
        }
        rewardBlocked.add(t.title);
        Logs.i("[奖励] 「" + t.title + "」" + why + " → 不是点一下就到账，跳过（以后也不再做）");
        try {
            Prefs.addExternalTask(ctx, t.title);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从当前屏找下一个「点一下直接到账」的领取按钮（跳过已处理 / 已拉黑 / 已领取 / 需要跳转的）。
     *
     * 只认奖励面板右侧那一列动作药丸按钮（x 中心在 70%~95% 屏宽、宽度 ≤ 30% 屏宽、高度 ≤ 200px）：
     * 面板盖在森林首页上时，首页的节点（View All 等）和面板整行卡片节点都还在控件树里，
     * 不过滤会点到被盖住的元素或行卡片中心。
     *
     * 只要按钮文案是「领取 / 去领取 / 立即领取」；「去看看 / 逛一逛 / 去逛逛 / 去参与 / 去完成」
     * 这类要跳转的活动一律不选（连点都不点）。行标题里带「逛 / 看 / 参与 / 抽 / 浏览 / 寻宝」的也不要 ——
     * 真机上行「逛一逛神奇物种」的按钮就写着「立即领取」，点了会弹插屏/跳页面。
     */
    private RewardTask pickRewardTask(ForestAccessibilityService s) {
        int screenW = 1080;
        try {
            DisplayMetrics dm = new DisplayMetrics();
            android.view.WindowManager wm =
                    (android.view.WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            wm.getDefaultDisplay().getRealMetrics(dm);
            screenW = dm.widthPixels;
        } catch (Throwable ignored) {
        }
        int pillLeft = (int) (screenW * 0.70);
        int pillRight = (int) (screenW * 0.95);
        List<AccessibilityNodeInfo> nodes = s.findClickable("领取");
        for (AccessibilityNodeInfo n : nodes) {
            String l = ForestAccessibilityService.label(n);
            if (l.isEmpty() || l.length() > 12) {
                continue;
            }
            if (!isDirectClaim(l)) {
                continue;
            }
            if (l.contains("已领取") || l.contains("已参与") || l.contains("已完成")
                    || l.contains("已浏览") || l.contains("已逛")) {
                continue;
            }
            if (l.contains("去抽奖") || l.contains("去兑换") || l.contains("领取奖励")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0 || r.height() > 200) {
                continue;
            }
            if (r.centerX() < pillLeft || r.centerX() > pillRight || r.width() > screenW * 0.30) {
                continue;
            }
            String title = rowTitle(s, r);
            if (title.contains("逛") || title.contains("看") || title.contains("参与")
                    || title.contains("抽") || title.contains("浏览") || title.contains("寻宝")) {
                continue;   // 标题就是活动/浏览类：不做
            }
            if (isExternalHint(title)) {
                continue;   // 标题一看就是站外 App / 会员中心（如「去淘宝签到领红包」）：连点都不点
            }
            String base = title.isEmpty() ? l : title;
            if (rewardBlocked.contains(base)) {
                continue;
            }
            String key = base + "|" + l;
            if (rewardHandled.contains(key)) {
                continue;
            }
            RewardTask t = new RewardTask();
            t.title = title;
            t.label = l;
            t.kind = KIND_CLAIM;
            t.cx = r.centerX();
            t.cy = r.centerY();
            t.key = key;
            t.dwellMs = 0;
            return t;
        }
        return null;
    }

    /** 标题里带这些词 = 点下去就会跳外部 App 或会员中心类活动（实测：去淘宝签到领红包 → 插屏/淘宝）。 */
    private static boolean isExternalHint(String title) {
        if (title == null || title.isEmpty()) {
            return false;
        }
        String[] hints = {"淘宝", "天猫", "点淘", "高德", "支付宝会员", "会员中心", "饿了么",
                "飞猪", "闲鱼", "盒马", "钉钉", "夸克", "菜鸟", "游戏", "出行", "打车", "买票"};
        for (String h : hints) {
            if (title.contains(h)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                return true;
            }
        }
        return false;
    }

    /**
     * 取按钮左侧同一行的标题文案（用于日志 / 去重 / 站外名单）。
     * 必须含中文：面板盖在首页上时，同一行位置还叠着首页的英文节点（Get From Friends 等）。
     */
    private String rowTitle(ForestAccessibilityService s, Rect btn) {
        String best = "";
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = n.getText() == null ? "" : n.getText().toString().trim();
            if (t.isEmpty() || t.length() > 24 || !hasCjk(t)) {
                continue;
            }
            if (t.length() > 16 || t.contains(" ") || t.contains("\n")) {
                continue;   // 真机：任务标题都较短且不含空格；带空格的是面板横幅 / 首页动态文案
            }
            if (t.equals("领取") || t.equals("去领取") || t.equals("立即领取") || t.equals("去看看")
                    || t.equals("逛一逛") || t.equals("去逛逛") || t.equals("去参与")
                    || t.equals("去完成") || t.equals("已领取") || t.equals("已完成")
                    || t.equals("已参与") || t.equals("去抽奖") || t.equals("去兑换")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (Math.abs(r.centerY() - btn.centerY()) > 70) {
                continue;
            }
            if (r.centerX() > btn.centerX()) {
                continue;
            }
            if (t.length() > best.length()) {
                best = t;
            }
        }
        return best;
    }

    /** 行内说明文案写了「浏览 N 秒 / N s」就按它来（+2 秒余量），否则按按钮类型给默认值。 */
    private long rowDwellMs(ForestAccessibilityService s, Rect btn, String label) {
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = n.getText() == null ? "" : n.getText().toString().trim();
            if (t.isEmpty() || t.length() > 40) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (Math.abs(r.centerY() - btn.centerY()) > 140 || r.centerX() > btn.centerX()) {
                continue;
            }
            Matcher m = Pattern.compile("(\\d{1,2})\\s*(s|秒)").matcher(t);
            if (m.find()) {
                try {
                    int sec = Integer.parseInt(m.group(1));
                    if (sec >= 3 && sec <= 60) {
                        return (sec + 2) * 1000L;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return label.contains("逛") ? Config.browseDwellLongMs : Config.browseDwellMs;
    }

    /** 点击后轮询一段时间：一旦前台包名变成非支付宝（外部 App）立即返回该包名；一直没离开返回 ""。 */
    private String waitLeavingAlipay(ForestAccessibilityService s, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end && running) {
            String p = s.activePackage();
            if (!p.isEmpty() && !inAlipayPkg(p)) {
                return p;
            }
            sleep(250);
        }
        return "";
    }

    /** 处理"点了跳到外部应用"的任务：拉黑 + 返回支付宝 + 重开奖励面板。返回是否已回到奖励面板。 */
    private boolean onExternalRewardTask(ForestAccessibilityService s, RewardTask t, String pkg) {
        rewardSkippedOutside++;
        rewardBlocked.add(t.key);
        if (t.title.isEmpty()) {
            Logs.i("[奖励] 点了会跳到外部应用（" + pkg + "）→ 不参与，立即返回；未识别行标题，本次跳过不记名单");
        } else {
            rewardBlocked.add(t.title);
            Logs.i("[奖励] 「" + t.title + "」跳到外部应用（" + pkg + "）→ 不参与，立即返回并记入不做的名单");
            try {
                Prefs.addExternalTask(ctx, t.title);
            } catch (Throwable ignored) {
            }
        }
        returnToAlipay(s);
        if (!ensureOwnForestHome("站外返回")) {
            Logs.i("[奖励] 站外返回后回不到自己的森林，结束奖励环节");
            return false;
        }
        if (isRewardPanelOpen(s)) {
            return true;
        }
        return openRewardPanel(s);
    }

    /** 从外部 App 回到支付宝：先按返回；退不出就走「最近任务卡片」。 */
    private boolean returnToAlipay(ForestAccessibilityService s) {
        for (int i = 0; i < 2; i++) {
            s.back();
            sleep(900);
            if (inAlipay()) {
                return true;
            }
            String p = s.activePackage();
            if (p.isEmpty() && waitInAlipay(1500)) {
                return true;
            }
        }
        return recoverToAlipay(s.activePackage(), "返回支付宝");
    }

    /** 回不到奖励面板时的恢复路径（在支付宝内不按系统返回，避免退出蚂蚁森林）。 */
    private boolean recoverToRewardPanel(ForestAccessibilityService s, String where) {
        for (int i = 0; i < 5 && running; i++) {
            if (isRewardPanelOpen(s)) {
                return true;
            }
            if (!inAlipayPkg(s.activePackage())) {
                returnToAlipay(s);
                continue;
            }
            if (dismissInterstitial(s)) {
                continue;
            }
            if (readDrawChances(s) >= 0 || s.hasText("消耗活力值")) {
                // 被带进了抽奖页：用顶栏返回箭头退回
                if (s.tapBackArrow()) {
                    sleep(2200);
                    continue;
                }
            }
            if (s.hasText("正在跳转") && s.tapBackArrow()) {
                sleep(1800);
                continue;
            }
            if (s.closePopups()) {
                sleep(900);
                continue;
            }
            if (isOwnForestHome()) {
                break;
            }
            if (isFindEnergySummary(s) || s.isFriendForest()) {
                if (s.tapBackArrow()) {
                    sleep(1800);
                    continue;
                }
            }
            // 其它子页面（任务页 / 会员中心等）：顶栏返回箭头退一层，别按系统返回
            if (!atOwnForestRoot(s) && s.tapBackArrow()) {
                sleep(1900);
                continue;
            }
            break;
        }
        if (isRewardPanelOpen(s)) {
            return true;
        }
        if (!ensureOwnForestHome(where)) {
            return false;
        }
        return openRewardPanel(s);
    }

    // ------------------------------------------------------------ ④ 去抽奖

    /**
     * ④ 去抽奖：入口是森林首页右上角「1t」挂件 → 画布渲染的抽奖页
     * （顶部两个皮肤标签 + "还有 N 次机会" + 大黄按钮"立即抽奖"）。
     *
     * 真机要点（2026-12-31 复测）：
     *  1) 两个皮肤（如「冰雪大世界主题装扮」「戏灯迎新岁装扮」）各有独立的机会池与任务列表：
     *     切过去后签到按钮/剩余次数重新出现，所以每个皮肤都要单独做「每日签到」+ 抽完次数；
     *  2) 皮肤标签是画布画的，文字不在控件树里，只能按位置点（左标签 315,274；右标签 730,274），
     *     点完用画面指纹差异判断是否真的切到了另一个皮肤；
     *  3) 第二个皮肤的「每日签到」排在任务列表最下面，不滚动根本看不到「签到」按钮 —— 要向下滑找；
     *  4) 抽一次后会出现「恭喜抽中 xx」结果弹层（也是画布，底部 X 在 540,2106），
     *     不点 X 关掉会一直盖在页面上，次数也读不到。
     */
    private void collectDrawActivity() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        if (!ensureOwnForestHome("去抽奖前")) {
            Logs.i("[抽奖] 回不到自己的森林首页，跳过抽奖");
            return;
        }
        saveFrame("20_forest_before_draw");
        int entryX = Math.round(Config.drawEntryX * scaleX);
        int entryY = Math.round(Config.drawEntryY * scaleY);
        Logs.i("[抽奖] 点森林首页右上角「1t」挂件 @" + entryX + "," + entryY);
        s.tap(entryX, entryY);
        int first = -1;
        for (int i = 0; i < 14 && running; i++) {
            sleep(700);
            first = readDrawChances(s);
            if (first >= 0) {
                break;
            }
        }
        if (first < 0) {
            Logs.i("[抽奖] 没读到「还有 N 次机会」，可能没进抽奖页，放弃（避免乱点）");
            saveFrame("21_draw_page_fail");
            if (s.activePackage().contains("Alipay") && !atOwnForestRoot(s) && !isRewardPanelOpen(s)) {
                // 没进抽奖页：可能点到了别的小程序页，用顶栏返回箭头退一层（不按系统返回）
                s.tapBackArrow();
                sleep(1500);
            }
            return;
        }
        Logs.i("[抽奖] 已进入抽奖页，剩余 " + first + " 次");
        saveFrame("22_draw_page");

        List<int[]> visited = new ArrayList<>();
        int[] sig0 = grabSig();
        if (sig0 != null) {
            visited.add(sig0);
        }
        int skins = 0;
        while (running && skins < Config.drawMaxSkins) {
            skins++;
            Logs.i("[抽奖] --- 皮肤 " + skins + "（当前显示）---");
            doOneSkin(s, "皮肤" + skins);
            if (!running) {
                break;
            }
            // 切换皮肤前先把页面滚回顶部（签到可能把页面滑下去了，标签会看不见）
            scrollDrawToTop(s);
            if (readDrawChances(s) < 0) {
                Logs.i("[抽奖] 当前已不在抽奖页，结束抽奖环节");
                break;
            }
            boolean switched = false;
            for (int i = 0; i < Config.drawSkinTabs.length && running; i++) {
                int tx = Math.round(Config.drawSkinTabs[i][0] * scaleX);
                int ty = Math.round(Config.drawSkinTabs[i][1] * scaleY);
                int[] before = grabSig();
                Logs.i("[抽奖] 尝试切换皮肤：点标签 @ " + tx + "," + ty);
                s.tap(tx, ty);
                sleep(2800);
                dismissDrawOverlay(s);
                if (readDrawChances(s) < 0) {
                    Logs.i("[抽奖] 点标签后已不在抽奖页，跳过这个位置");
                    if (isOwnForestHome()) {
                        break;
                    }
                    continue;
                }
                int[] after = grabSig();
                float diff = Pixels.signatureDiff(before, after);
                Logs.i("[抽奖] 画面差异 " + String.format(Locale.US, "%.3f", diff));
                if (diff < Config.drawSkinSwitchDiff) {
                    Logs.i("[抽奖] 画面没变：这个位置就是当前已选中的皮肤标签");
                    continue;
                }
                boolean seen = false;
                for (int[] v : visited) {
                    if (Pixels.signatureDiff(v, after) < Config.drawSkinSwitchDiff) {
                        seen = true;
                        break;
                    }
                }
                if (seen) {
                    Logs.i("[抽奖] 切回了已处理过的皮肤，跳过");
                    continue;
                }
                if (after != null) {
                    visited.add(after);
                }
                switched = true;
                Logs.i("[抽奖] 已切换到新皮肤（" + (skins + 1) + "）");
                break;
            }
            if (!switched) {
                Logs.i("[抽奖] 没有发现更多皮肤");
                break;
            }
        }
        Logs.i("[抽奖] 共处理 " + skins + " 个皮肤");
        saveFrame("24_draw_all_done");
        leaveDrawPage(s);
    }

    /** 处理当前皮肤：每日签到（可能要先向下滚动）→ 连点大黄按钮抽到 0 次（每次关掉结果弹层）。 */
    private void doOneSkin(ForestAccessibilityService s, String tag) {
        scrollDrawToTop(s);
        dismissDrawOverlay(s);
        int before = readDrawChances(s);
        Logs.i("[抽奖] " + tag + "：进入时剩余 " + (before < 0 ? "未知" : before + " 次"));
        boolean signed = tapDailySignIn(s, tag);
        // 签到按钮可能在任务列表下方：不管有没有点到，抽奖前都先滚回顶部
        scrollDrawToTop(s);
        if (signed) {
            Logs.i("[抽奖] " + tag + "：已点「签到」，等待次数刷新");
            int after = -1;
            for (int i = 0; i < 6 && running; i++) {
                sleep(1300);
                after = readDrawChances(s);
                if (after > 0 && (before < 0 || after > before)) {
                    break;
                }
            }
            Logs.i("[抽奖] " + tag + "：签到后剩余 " + (after < 0 ? "未知" : after + " 次"));
        }
        int chances = readDrawChances(s);
        if (chances < 0) {
            Logs.i("[抽奖] " + tag + "：读不到剩余次数，不抽");
            return;
        }
        if (chances == 0) {
            Logs.i("[抽奖] " + tag + "：0 次机会，不抽");
            return;
        }
        int taps = 0;
        for (int round = 1; round <= Config.drawTaps && running; round++) {
            chances = readDrawChances(s);
            if (chances <= 0) {
                break;
            }
            Point p = findBigYellowButton();
            if (p == null) {
                Logs.i("[抽奖] " + tag + "：没识别到大黄按钮，停止抽奖");
                break;
            }
            Logs.i("[抽奖] " + tag + "：点抽奖按钮 @" + p.x + "," + p.y);
            s.tap(p.x, p.y);
            taps++;
            sleep(2400);
            boolean hadOverlay = dismissDrawOverlay(s);
            if (hadOverlay) {
                sleep(900);
            }
            int after = readDrawChances(s);
            if (after < 0 && dismissDrawOverlay(s)) {
                sleep(900);
                after = readDrawChances(s);
            }
            Logs.i("[抽奖] " + tag + "：第 " + round + " 次抽奖后剩余 "
                    + (after < 0 ? "未知" : after + " 次") + (hadOverlay ? "（已关闭结果弹层）" : ""));
            if (after < 0) {
                break;
            }
            if (after >= chances) {
                Logs.i("[抽奖] " + tag + "：次数没有减少，判定抽完");
                break;
            }
        }
        Logs.i("[抽奖] " + tag + "：共点击抽奖按钮 " + taps + " 次");
    }

    /**
     * 只点「每日签到」那一行的「签到」按钮（其它任务一律不点）。
     * 找不到就向下滚动任务列表再找（第二个皮肤的签到排在列表最下面）；
     * 如果那一行已经显示「已完成」，直接返回 false。
     */
    private boolean tapDailySignIn(ForestAccessibilityService s, String tag) {
        for (int scroll = 0; scroll <= 3 && running; scroll++) {
            for (AccessibilityNodeInfo n : s.textNodes()) {
                String t = n.getText() == null ? "" : n.getText().toString().trim();
                if (!t.equals("签到")) {
                    continue;
                }
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() <= 0 || r.height() <= 0) {
                    continue;
                }
                if (s.tap(r.centerX(), r.centerY())) {
                    Logs.i("[抽奖] " + tag + "：已点「每日签到」按钮 @" + r.centerX() + "," + r.centerY());
                    return true;
                }
            }
            AccessibilityNodeInfo done = s.findVisibleExact("已完成");
            if (done != null) {
                Rect dr = new Rect();
                done.getBoundsInScreen(dr);
                if (dr.centerY() > s.screenHeight() * 0.55) {
                    Logs.i("[抽奖] " + tag + "：签到一栏已显示「已完成」");
                    return false;
                }
            }
            if (scroll < 3) {
                Logs.i("[抽奖] " + tag + "：没看到可点的「签到」，向下滚动任务列表（第 "
                        + (scroll + 1) + " 次）");
                s.swipe(540, 1900, 540, 1000, 380);
                sleep(1300);
            }
        }
        Logs.i("[抽奖] " + tag + "：没有可点的「签到」（今天已签过或该皮肤没有签到任务）");
        return false;
    }

    /** 抽奖结果弹层：检测到就点底部 X 关掉（最多试两次）。返回是否曾检测到弹层。 */
    private boolean dismissDrawOverlay(ForestAccessibilityService s) {
        boolean ever = false;
        for (int attempt = 0; attempt < 2; attempt++) {
            Bitmap b = ScreenCaptureService.grab();
            if (b == null) {
                return ever;
            }
            boolean overlay = Pixels.isDrawRewardOverlay(b, b.getWidth(), b.getHeight());
            b.recycle();
            if (!overlay) {
                break;
            }
            ever = true;
            int x = Math.round(Config.drawOverlayCloseX * scaleX);
            int y = Math.round(Config.drawOverlayCloseY * scaleY);
            Logs.i("[抽奖] 检测到抽奖结果弹层，点 X 关闭 @" + x + "," + y);
            s.tap(x, y);
            sleep(900);
        }
        return ever;
    }

    /** 把抽奖页滚回顶部（皮肤标签在顶部，签到后页面可能停在下面）。 */
    private void scrollDrawToTop(ForestAccessibilityService s) {
        for (int i = 0; i < 3 && running; i++) {
            s.swipe(540, 700, 540, 1950, 260);
            sleep(550);
        }
    }

    /**
     * 从抽奖页退回森林首页。
     * 用小程序顶栏的返回箭头（已在真机验证：抽奖页 → 森林首页），不用系统返回键 ——
     * 之前用系统返回：第一下回首页但首页识别失败，第二下就把整个蚂蚁森林退掉、退回我们自己的
     * App / 桌面，之后后台又拉不起支付宝（BAL 限制），整轮后面的领奖励全废。
     */
    private void leaveDrawPage(ForestAccessibilityService s) {
        for (int i = 0; i < 4 && running; i++) {
            if (!inAlipayPkg(s.activePackage())) {
                break;
            }
            boolean onDraw = readDrawChances(s) >= 0 || s.hasText("消耗活力值");
            if (onDraw) {
                if (s.tapBackArrow()) {
                    sleep(2200);
                    continue;
                }
                Logs.i("[抽奖] 抽奖页没找到返回箭头");
                break;
            }
            // 已不在抽奖页：优先看首页元素；认不出就看标题（自家森林标题是 "Ant Forest"）
            if (isOwnForestHome() || s.hasText("找能量共获得")) {
                Logs.i("[抽奖] 已返回森林首页");
                return;
            }
            String t = s.forestTitle();
            if (t != null && t.contains("Ant Forest") && !t.contains("'s Ant Forest")) {
                Logs.i("[抽奖] 已返回森林首页（标题：" + t + "）");
                return;
            }
            if (isRewardPanelOpen(s)) {
                break;
            }
            sleep(1000);
        }
        if (isOwnForestHome()) {
            Logs.i("[抽奖] 已返回森林首页");
            return;
        }
        if (ensureOwnForestHome("抽奖结束")) {
            Logs.i("[抽奖] 已回到自己的森林首页");
        } else {
            saveFrame("draw_leave_fail");
            Logs.i("[抽奖] 未能确认回到森林首页");
        }
    }

    /** 读「还有 N 次机会」；兼容单节点与拆分节点两种写法，读不到返回 -1。 */
    private int readDrawChances(ForestAccessibilityService s) {
        if (s == null) {
            return -1;
        }
        Pattern p = Pattern.compile("还有\\s*(\\d+)\\s*次机会");
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = ForestAccessibilityService.label(n).replace(" ", "");
            Matcher m = p.matcher(t);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (Throwable ignored) {
                }
            }
        }
        // 拆成多个节点的写法：还有 / 1 / 次机会 / 46 / 天后清零
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = n.getText() == null ? "" : n.getText().toString().trim();
            if (!t.equals("还有")) {
                continue;
            }
            Rect a = new Rect();
            n.getBoundsInScreen(a);
            if (a.width() <= 0 || a.height() <= 0) {
                continue;
            }
            int best = -1;
            int bestAbs = Integer.MAX_VALUE;
            for (AccessibilityNodeInfo m : s.textNodes()) {
                CharSequence cs = m.getText();
                String v = cs == null ? "" : cs.toString().trim();
                if (!v.matches("\\d{1,3}")) {
                    continue;
                }
                Rect r = new Rect();
                m.getBoundsInScreen(r);
                if (r.width() <= 0 || r.height() <= 0) {
                    continue;
                }
                if (Math.abs(r.centerY() - a.centerY()) > 50) {
                    continue;
                }
                int dx = r.left - a.right;   // 紧挨在「还有」右边的那个数字才是次数
                if (dx < -40 || dx > 170) {
                    continue;
                }
                if (Math.abs(dx) < bestAbs) {
                    bestAbs = Math.abs(dx);
                    best = Integer.parseInt(v);
                }
            }
            if (best >= 0) {
                return best;
            }
        }
        return -1;
    }

    /** 抽奖页下半部的大黄按钮（立即抽奖）。 */
    private Point findBigYellowButton() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return null;
        }
        Point p = Pixels.findBigYellowButton(bmp, bmp.getWidth(), bmp.getHeight());
        bmp.recycle();
        return p;
    }

    // ------------------------------------------------------------ ⑤ 能量雨

    private static final String RAIN_HUD_SAVED = "已拯救能量";
    private static final String RAIN_HUD_TIME = "剩余时间";
    private static final String RAIN_START = "立即开启";
    private static final String RAIN_AGAIN = "再来一次";
    private static final String RAIN_RESULT = "恭喜获得";

    /** 页面上有开始按钮（正常入口「立即开启」或好友赠送后的「再来一次」）。 */
    private boolean hasRainStart(ForestAccessibilityService s) {
        return s.hasText(RAIN_START) || s.hasText(RAIN_AGAIN);
    }

    private int rainScreenW() {
        return Math.round(Config.BASE_W * scaleX);
    }

    private int rainScreenH() {
        return Math.round(Config.BASE_H * scaleY);
    }

    /**
     * ⑤ 自动玩能量雨（奖励面板里的「玩一场能量雨」小游戏）。
     *
     * 真机流程（2027-01-01 实测）：
     *  1) 奖励面板列表里有一行标题「玩一场能量雨」，右侧药丸按钮「去看看」（在列表偏下，可能要下滑）；
     *  2) 点进去是「能量雨」页面：大绿按钮「立即开启」（基准 540,1875）；
     *  3) 点「立即开启」后 3-2-1 倒计时，然后球从上方落下（一局约 20 秒），
     *     顶部 HUD「剩余时间 00:xx」「已拯救能量 000g」；球是亮黄绿色圆球，下落约 85~130 px/s；
     *  4) 结束后同一页面变成结算页：「恭喜获得 xg 绿色能量」+ 送好友机会（不点「送TA机会」）+ 好友排名；
     *  5) 结算页点一次小程序返回箭头 → 回到森林首页（奖励面板已关闭）。
     *
     * 画面是动态的，adb 截图来回太慢，所以游戏过程全部在本应用内完成：
     *  MediaProjection 取帧（临时把取帧间隔从 200ms 调到 ~60ms）+ 颜色连通域找球 + 无障碍手势点击。
     * 只有控件文本确认「已拯救能量 / 剩余时间」时才点，其它页面即使画面里出现黄绿色块也绝不点。
     */
    private void collectRainActivity() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        Logs.i("[能量雨] 开始：奖励面板 → 玩一场能量雨 → 立即开启 → 实时识别并点击下落能量球");
        if (!ensureOwnForestHome("能量雨前")) {
            Logs.i("[能量雨] 回不到自己的森林首页，跳过能量雨");
            return;
        }
        if (!openRewardPanel(s)) {
            Logs.i("[能量雨] 奖励面板没打开，跳过能量雨");
            return;
        }
        if (!openRainEntry(s)) {
            Logs.i("[能量雨] 奖励面板里没找到「玩一场能量雨」入口（今天可能已玩过），跳过");
            if (isRewardPanelOpen(s)) {
                s.closeRewardPanel();
                sleep(800);
            }
            return;
        }
        // 等「能量雨」页面出来（标题/文案 + 立即开启 / 游戏 HUD / 结算页任一）
        boolean page = false;
        for (int i = 0; i < 20 && running; i++) {
            sleep(500);
            if (s.hasText("能量雨") && (s.hasText(RAIN_START) || s.hasText(RAIN_HUD_SAVED)
                    || s.hasText(RAIN_HUD_TIME) || s.hasText(RAIN_RESULT) || s.hasText("找更多能量"))) {
                page = true;
                break;
            }
        }
        if (!page) {
            Logs.i("[能量雨] 没进入能量雨页面，尝试回到森林首页");
            saveFrame("50_rain_no_page");
            ensureOwnForestHome("能量雨未进入");
            return;
        }
        saveFrame("50_rain_page");
        if (!hasRainStart(s)) {
            Logs.i("[能量雨] 页面没有开始按钮（今天可能已玩过）→ 返回");
            leaveRainPage(s);
            return;
        }
        // 逐局玩：好友赠送的机会会在结算页出现「再来一次」，最多连玩 2 局
        for (int round = 1; round <= 2 && running; round++) {
            if (!hasRainStart(s)) {
                Logs.i("[能量雨] 第 " + round + " 局没找到开始按钮，停止");
                break;
            }
            if (!s.hasText("找更多能量")) {
                // 「找更多能量」在能量雨开始页和结算页都有、奖励面板里没有。
                // 没有它说明可能还停在奖励面板——此时兜底坐标/盲点会误点面板里的活动行，宁可放弃。
                Logs.i("[能量雨] 页面没有「找更多能量」标记，可能不在能量雨页，放弃本局（机会不会被消耗）");
                break;
            }
            if (!tapRainStart(s)) {
                Logs.i("[能量雨] 没点到开始按钮，放弃");
                break;
            }
            Logs.i("[能量雨] 已点开始按钮（第 " + round + " 局），等页面加载和 3-2-1 倒计时 "
                    + Config.rainStartDelayMs + "ms");
            // 实测：游戏进行中 HUD（已拯救能量/剩余时间）是画布画的，控件树里读不到，
            // 所以只能按固定延迟等倒计时结束，再用「结算页/开始按钮出现」来判断游戏结束。
            sleep(Config.rainStartDelayMs);
            playRainGame(s);
            // 等结算页
            boolean result = false;
            long resEnd = System.currentTimeMillis() + 12000;
            while (System.currentTimeMillis() < resEnd && running) {
                if (s.hasText(RAIN_RESULT)) {
                    result = true;
                    break;
                }
                sleep(300);
            }
            if (result) {
                String score = rainScore(s);
                Logs.i("[能量雨] 第 " + round + " 局结算：恭喜获得"
                        + (score.isEmpty() ? "（没读到数字）" : " " + score + " 绿色能量"));
            } else {
                Logs.i("[能量雨] 第 " + round + " 局没看到结算页（恭喜获得）");
            }
            if (!s.hasText(RAIN_AGAIN)) {
                break;   // 没有赠送的机会了
            }
            Logs.i("[能量雨] 结算页有「再来一次」（好友赠送的机会），再来一局");
            sleep(1000);
        }
        saveFrame("51_rain_after");
        leaveRainPage(s);
    }

    /**
     * 在已打开的奖励面板里找「玩一场能量雨」那一行并点右侧药丸按钮（去看看）。
     * 找不到就向下滑动列表再找（该行在列表偏下位置）。
     */
    private boolean openRainEntry(ForestAccessibilityService s) {
        int sw = rainScreenW();
        int sh = rainScreenH();
        final int maxScroll = 5;
        for (int scroll = 0; scroll <= maxScroll && running; scroll++) {
            Rect title = null;
            for (AccessibilityNodeInfo n : s.textNodes()) {
                String t = n.getText() == null ? "" : n.getText().toString().trim();
                if (t.isEmpty() || t.length() > 12 || !t.contains("能量雨")) {
                    continue;
                }
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() <= 0 || r.height() <= 0) {
                    continue;   // 被面板盖住的首页同名节点 rect 为 0
                }
                if (r.centerY() < sh * 0.15 || r.centerY() > sh * 0.90) {
                    continue;   // 太靠顶/太靠底：被挡住或只露出一半，先滚到可见区域
                }
                title = r;
                break;
            }
            if (title != null) {
                Rect pill = rainRowPill(s, title, sw);
                int x = pill != null ? pill.centerX() : Math.round(sw * 0.815f);
                int y = pill != null ? pill.centerY() : title.centerY();
                if (pill == null || Math.abs(y - title.centerY()) > 40) {
                    y = title.centerY();
                }
                Logs.i("[能量雨] 找到「玩一场能量雨」入口：标题 y=" + title.centerY()
                        + "，点右侧按钮 @" + x + "," + y);
                s.tap(x, y);
                sleep(1500);
                return true;
            }
            if (scroll < maxScroll) {
                Logs.i("[能量雨] 当前屏没看到「玩一场能量雨」，上滑列表继续找（第 " + (scroll + 1) + " 次）");
                s.swipe(540, Math.round(sh * 0.78f), 540, Math.round(sh * 0.45f), 420);
                sleep(1300);
            }
        }
        return false;
    }

    /** 同一行右侧的药丸按钮外接框；找不到返回 null。 */
    private Rect rainRowPill(ForestAccessibilityService s, Rect title, int sw) {
        Rect best = null;
        int bestArea = 0;
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String l = ForestAccessibilityService.label(n).trim();
            if (l.isEmpty() || l.length() > 12) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0 || r.height() > 220) {
                continue;
            }
            if (Math.abs(r.centerY() - title.centerY()) > 70) {
                continue;
            }
            if (r.centerX() < sw * 0.66f || r.centerX() > sw * 0.97f) {
                continue;
            }
            int area = r.width() * r.height();
            if (area > bestArea) {
                bestArea = area;
                best = r;
            }
        }
        return best;
    }

    /** 点能量雨开始页的大绿按钮「立即开启」（或结算页的「再来一次」）；优先按控件坐标，找不到再按基准坐标兜底。 */
    private boolean tapRainStart(ForestAccessibilityService s) {
        for (String label : new String[]{RAIN_START, RAIN_AGAIN}) {
            for (AccessibilityNodeInfo n : s.findClickable(label)) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0 && s.tap(r.centerX(), r.centerY())) {
                    return true;
                }
            }
        }
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = n.getText() == null ? "" : n.getText().toString().trim();
            if (!t.equals(RAIN_START) && !t.equals(RAIN_AGAIN)) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0 && s.tap(r.centerX(), r.centerY())) {
                return true;
            }
        }
        Logs.i("[能量雨] 控件里没找到开始按钮，按基准坐标 540,1875 兜底点击");
        return s.tap(Math.round(540 * scaleX), Math.round(1875 * scaleY));
    }

    /**
     * 实时玩：循环「取帧 → 找球 → 点最靠下的球」，直到确认游戏结束或超出点球窗口。
     *
     * 与开源方案比对 + 2027-01-02 真机实测后的关键设计（v1.0.100）：
     *  1) 结束信号只用「结算页（恭喜获得）的控件文本」——实测游戏进行中 HUD（已拯救能量/剩余时间）
     *     是画布画的、控件树里读不到（v1.0.99 因为等 HUD 出现一球没点，0g 收场）；
     *     开始按钮不用作结束信号：页面加载/切换期间它的节点可能残留，误判会让整局不点；
     *  2) 每次点击前都确认状态检查在 250ms 内且不在结算页：结算页上有「送TA机会」按钮，
     *     盲点/误报点上去会把来之不易的机会送出去；
     *  3) 点击串行：无障碍手势笔画 45ms，期间再 dispatchGesture 会把上一个手势顶掉，
     *     所以每次点击后等 rainTapIntervalMs（60ms）再发下一次（开源 AutoJS 方案的 press() 同步等待，同理）；
     *  4) 盲点兜底：连续 rainBlindAfterMs 识别不到球就切 5 固定列盲点（y=45% 屏高，避开顶部 HUD 与底部导航栏），
     *     重新识别到球自动切回（节日皮肤换色时颜色检测会失效；开源方案实测盲点可满分）；
     *  5) 提前量：点球 y 加 rainPredictPx 下落补偿（开源 IPL 项目用 314px/s×延迟做位置预测，我们链路短，补 25px 足够）；
     *  6) 硬窗口：rainPlayWindowMs（30s）后无论画面如何都停手——正常一局 ~20s，结算页一定已出现。
     */
    private static final float[] RAIN_BLIND_COLS = {0.16f, 0.32f, 0.50f, 0.68f, 0.84f};

    private void playRainGame(ForestAccessibilityService s) {
        Logs.i("[能量雨] 开始点球：窗口 " + (Config.rainPlayWindowMs / 1000) + "s，取帧 "
                + Config.rainFrameGapMs + "ms，点球间隔 " + Config.rainTapIntervalMs
                + "ms，提前量 +" + Config.rainPredictPx + "px，"
                + (Config.rainBlindAfterMs / 1000) + "s 没球切盲点");
        long t0 = System.currentTimeMillis();
        long deadline = t0 + Config.rainPlayWindowMs;
        long lastStateAt = 0;
        boolean onEndPage = false;   // 结算页或开始页出现 = 游戏结束
        int frames = 0;
        int taps = 0;
        long lastBallAt = t0;
        boolean blindMode = false;
        int blindIdx = 0;
        int sw = rainScreenW();
        int sh = rainScreenH();
        int navGuard = Math.max(110, sh / 18);
        ScreenCaptureService.setFrameGap(Config.rainFrameGapMs);
        try {
            while (running && System.currentTimeMillis() < deadline) {
                long now = System.currentTimeMillis();
                if (now - lastStateAt >= 250) {
                    lastStateAt = now;
                    // 结算页的文本是真实控件节点，出现「恭喜获得」即游戏结束。
                    // 注意：不能用「开始按钮出现」当结束信号——页面加载/切换期间开始按钮的节点可能还在，
                    // 误判会让整局一个球都不点（v1.0.99 的教训）；开始页误点画布是无害的。
                    onEndPage = s.hasText(RAIN_RESULT);
                    if (onEndPage) {
                        Logs.i("[能量雨] 检测到结算页，游戏结束，停止点球");
                        break;
                    }
                }
                Bitmap bmp = ScreenCaptureService.grab();
                if (bmp == null) {
                    sleep(30);
                    continue;
                }
                List<Point> balls;
                try {
                    balls = Pixels.findRainBalls(bmp);
                } finally {
                    bmp.recycle();
                }
                frames++;
                if (!balls.isEmpty()) {
                    if (blindMode) {
                        Logs.i("[能量雨] 盲点模式中重新识别到球（" + balls.size() + " 个），切回点球模式");
                        blindMode = false;
                    }
                    lastBallAt = System.currentTimeMillis();
                    Point b = balls.get(0);   // 已按 y 从大到小排序：最靠下的先点
                    if (isSafeToTap(s, lastStateAt)) {
                        int ty = Math.min(b.y + Config.rainPredictPx, sh - navGuard);
                        if (s.tap(b.x, ty)) {
                            taps++;
                        }
                        sleep(Config.rainTapIntervalMs);   // 等上一个手势走完再发下一个
                    }
                    if (frames % 20 == 0) {
                        Logs.i("[能量雨] 第 " + frames + " 帧：识别到 " + balls.size()
                                + " 个球，累计点击 " + taps + " 次");
                    }
                } else {
                    if (!blindMode && System.currentTimeMillis() - lastBallAt > Config.rainBlindAfterMs) {
                        blindMode = true;
                        blindIdx = 0;
                        Logs.i("[能量雨] 超过 " + (Config.rainBlindAfterMs / 1000)
                                + "s 没识别到球（可能换节日皮肤），切固定列盲点模式");
                    }
                    if (blindMode) {
                        if (!isSafeToTap(s, lastStateAt)) {
                            break;   // 盲点前必须确认不在结算页（有「送TA机会」按钮），状态过期就重新查
                        }
                        float colX = RAIN_BLIND_COLS[blindIdx++ % RAIN_BLIND_COLS.length];
                        if (s.tap(Math.round(sw * colX), Math.round(sh * 0.45f))) {
                            taps++;
                        }
                        sleep(110);
                    } else {
                        sleep(40);
                    }
                }
            }
        } finally {
            ScreenCaptureService.setFrameGap(200);
        }
        long cost = System.currentTimeMillis() - t0;
        Logs.i("[能量雨] 点球结束：处理 " + frames + " 帧，点击 " + taps + " 次，用时 " + (cost / 1000) + "s"
                + (blindMode ? "（结束时处于盲点模式）" : ""));
    }

    /** 点击前 250ms 内的状态检查仍然有效（不在结算页）才允许点；过期就重查一次，查到结算页则返回 false。 */
    private boolean isSafeToTap(ForestAccessibilityService s, long lastStateAt) {
        if (System.currentTimeMillis() - lastStateAt <= 250) {
            return true;
        }
        return !s.hasText(RAIN_RESULT);
    }

    /** 结算页上「xg」形式的能量数（读不到返回空串）。 */
    private String rainScore(ForestAccessibilityService s) {
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = ForestAccessibilityService.label(n).replace(" ", "");
            if (t.length() <= 8 && t.matches("\\d+(\\.\\d+)?g")) {
                return t;
            }
        }
        return "";
    }

    /** 从能量雨页（开始页/结算页）退回：只点一次小程序返回箭头，再确认回到自家森林首页。 */
    private void leaveRainPage(ForestAccessibilityService s) {
        for (int i = 0; i < 3 && running; i++) {
            if (isOwnForestHome()) {
                return;
            }
            if (!inAlipayPkg(s.activePackage())) {
                break;
            }
            boolean onRain = s.hasText("能量雨") && (s.hasText(RAIN_RESULT) || s.hasText(RAIN_START)
                    || s.hasText(RAIN_HUD_SAVED) || s.hasText("找更多能量"));
            if (onRain) {
                if (s.tapBackArrow()) {
                    sleep(1800);
                    continue;
                }
                Logs.i("[能量雨] 能量雨页没找到返回箭头");
                break;
            }
            break;
        }
        if (isOwnForestHome()) {
            Logs.i("[能量雨] 已返回森林首页");
            return;
        }
        if (ensureOwnForestHome("能量雨结束")) {
            Logs.i("[能量雨] 已回到自己的森林首页");
        } else {
            saveFrame("52_rain_leave_fail");
            Logs.i("[能量雨] 未能确认回到森林首页");
        }
    }

}
