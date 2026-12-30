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
import java.util.List;

/**
 * 自动化主流程（真机实测）：
 *  1. alipays:// 深链打开蚂蚁森林
 *  2. 自己森林：截图找亮绿能量球 → 逐个点击（被带离页面时自动回退并拉黑该位置）
 *  3. 好友森林：一直点「一键收」直到按钮消失 → 点「找能量」→ 看下一位好友有没有「一键收」，
 *     没有就说明好友能量收光了，这是本轮结束的唯一标志
 *  4. 领奖励：打开底部「领奖励」面板，按两个互相独立的开关分别处理
 *     「每日奖励（点领取）」与「支付宝内活动（去看看/逛一逛）」；站外活动立即返回并跳过
 */
public class ForestEngine implements Runnable {

    private static volatile boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    public static synchronized void start(Context ctx) {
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
                + " 每日奖励=" + Config.collectRewards
                + " 站内活动=" + Config.browseTasks
                + " 去抽奖=" + Config.drawTasks
                + " 省电取帧=" + Config.captureOnDemand);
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
            if (!openForest()) {
                Logs.i("无法打开蚂蚁森林，任务终止");
                return;
            }
            sleep(9000);
            ensureForest();
            // 每天第一次进森林经常先弹宣传页/活动页：确认真的站在森林首页，否则逐个关掉
            ensureForestHome("打开森林后");
            saveFrame("01_forest");

            collectOwnForest();

            if (Config.collectFriends && running) {
                collectFriends();
            }
            // ④ 去抽奖：森林首页右上角「1t」挂件进入的独立抽奖页（不在领奖励面板里）
            if (Config.drawTasks && running) {
                collectDrawActivity();
            }
            // 奖励面板：② 每日奖励 / ③ 站内活动 任一要处理就打开，
            // 全关时完全不打开面板（这也是"勾选起作用"的关键）
            if ((Config.collectRewards || Config.browseTasks) && running) {
                collectRewards();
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

    // ------------------------------------------------------------ 基础

    private boolean openForest() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("alipays://platformapi/startapp?appId=60000002"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Logs.i("已用深链打开蚂蚁森林");
            return true;
        } catch (Throwable t) {
            Logs.i("深链打开失败: " + t);
        }
        try {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage("com.eg.android.AlipayGphone");
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                Logs.i("已打开支付宝首页（需要人工进入蚂蚁森林）");
                return true;
            }
        } catch (Throwable t) {
            Logs.i("打开支付宝失败: " + t);
        }
        return false;
    }

    private boolean ensureForest() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            if (s.isForestPage()) {
                return true;
            }
            Logs.i("当前不在蚂蚁森林（" + s.activePackage() + "），回退");
            s.back();
            sleep(1500);
        }
        openForest();
        sleep(8000);
        return s.isForestPage();
    }

    /**
     * 森林首页是否真的可操作（没被宣传页/活动页盖住）。
     *
     * 判据只看**画面证据**：在支付宝里，且能识别到首页的两个画布元素之一
     * （右下「找能量」药丸 或 底部「领奖励」圆钮）。全屏宣传页把整页盖住时这两个都找不到。
     *
     * 刻意不再依赖 forestTitle()：无障碍树抖动时它经常返回 null，
     * 用标题判断会把"在森林页但被弹窗盖住"误判成"离开森林"，然后一路按返回把人踢出去。
     */
    private boolean isForestHome() {
        ForestAccessibilityService s = svc();
        if (s == null || !s.activePackage().contains("Alipay")) {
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
     * 确保停在可操作的森林首页。
     *
     * 每轮先判断"到底卡在哪"，再对症处理：
     *  - 连森林页都不是（被带到支付宝首页/其它活动页）→ 返回一次，还不行就重新用深链打开森林；
     *  - 在森林页但首页元素被盖住（宣传页/活动弹窗）→ 只点白名单按钮（关闭/跳过/我知道了…）。
     *
     * 真机教训（2026-12-30 07:57，锁屏+支付宝已关闭实测）：
     *  1) 把"不在森林页"当成"被弹窗挡住"，在支付宝页面上点 Close 图标把人踢出了支付宝；
     *  2) 闹钟广播给的的后台启动豁免只有几秒，之后从后台 ctx.startActivity 拉不起支付宝
     *     （EMUI: App targets O+, restricted），恢复循环每 10 秒空转一次。
     * 所以：深链重开最多试 2 次；仍不成功就放弃该阶段（跳过），让任务继续，绝不无限循环。
     */
    private boolean ensureForestHome(String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        int reopenTries = 0;
        for (int round = 1; round <= Config.popupRounds && running; round++) {
            if (isForestHome()) {
                if (round > 1) {
                    Logs.i("[" + where + "] 第 " + (round - 1) + " 轮后回到森林首页");
                }
                return true;
            }
            if (!s.activePackage().contains("Alipay")) {
                if (reopenTries >= 2) {
                    Logs.i("[" + where + "] 深链重开 " + reopenTries + " 次都没能回到支付宝，"
                            + "放弃该阶段（后台启动受系统限制）");
                    return false;
                }
                reopenTries++;
                Logs.i("[" + where + "] 已跳出支付宝（" + s.activePackage() + "），第 "
                        + reopenTries + " 次尝试深链重开");
                openForest();
                sleep(9000);
                continue;
            }
            if (s.closePopups()) {
                sleep(1200);
                continue;
            }
            if (round % 2 == 1) {
                Logs.i("[" + where + "] 没找到关闭按钮，按返回");
                s.back();
                sleep(1500);
            } else {
                int x = Math.round(Config.popupSkipX * scaleX);
                int y = Math.round(Config.popupSkipY * scaleY);
                Logs.i("[" + where + "] 试点右上角跳过兜底坐标 @" + x + "," + y);
                s.tap(x, y);
                sleep(1500);
            }
        }
        boolean ok = isForestHome();
        if (!ok) {
            Logs.i("[" + where + "] 没能回到森林首页，跳过该阶段");
        }
        return ok;
    }

    /** 回到「自己的」森林（好友页标题形如 "xxx's Ant Forest"）。 */
    private boolean ensureOwnForest() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        for (int i = 0; i < 3 && running; i++) {
            String t = s.forestTitle();
            if (t != null && !t.contains("'s Ant Forest")) {
                return true;
            }
            Logs.i("当前在好友森林（" + t + "），返回自己的森林");
            s.back();
            sleep(2000);
        }
        openForest();
        sleep(8000);
        return s.isForestPage() && !s.isFriendForest();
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

    /** 存一帧到外部私有目录，便于事后核对识别效果。 */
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
            File f = new File(dir, tag + "_" + System.currentTimeMillis() + ".png");
            FileOutputStream fos = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.PNG, 90, fos);
            fos.close();
            Logs.i("存帧 " + f.getName());
        } catch (Throwable ignored) {
        } finally {
            bmp.recycle();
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
                if (!s.isForestPage()) {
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

    /**
     * 好友能量：完全按"按钮状态"驱动，不再靠固定的好友数/固定点击次数。
     *
     *   有「一键收」           → 继续点，直到按钮消失
     *   「一键收」消失         → 点「找能量」去下一位好友
     *   点完还没有「一键收」   → 好友能量收光了 → 停止（本轮结束标志）
     */
    private void collectFriends() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        Logs.i("[好友] 规则：有「一键收」就收，收到按钮消失 → 点「找能量」；"
                + "点完仍无「一键收」即判定好友能量收光，结束");

        // 从自己的森林点一次「找能量」进入第一位好友
        if (!clickFindEnergy()) {
            Logs.i("[好友] 点不到「找能量」，跳过好友收取");
            return;
        }
        if (!waitOneKeyAppear()) {
            Logs.i("[好友] 进入好友页后没有「一键收」：好友能量已收光，结束好友收取");
            ensureForest();
            return;
        }

        int friends = 0;
        int withEnergy = 0;
        int tapsTotal = 0;
        while (running && friends < Config.friendRounds) {
            friends++;
            // 0) 每轮开始先确认还在森林页（被活动页带走就先退回来）
            if (!ensureForestPage("好友" + friends)) {
                Logs.i("[好友] 当前不在森林页且回不去，结束好友收取");
                break;
            }
            // 1) 有「一键收」就一直收，直到它消失
            int taps = collectOneKeyUntilGone(friends);
            tapsTotal += taps;
            if (taps > 0) {
                withEnergy++;
            } else {
                Logs.i("[好友" + friends + "] 页面上没有「一键收」，视为无成熟能量");
            }
            saveFrame("friend" + friends + "_done");

            // 2)「一键收」消失之后才点「找能量」
            if (!clickFindEnergy()) {
                Logs.i("[好友] 「找能量」不可用，结束好友收取");
                break;
            }

            // 3) 点完「找能量」仍没有「一键收」→ 好友能量收光 → 停止标志
            if (!waitOneKeyAppear()) {
                Logs.i("[好友] 点「找能量」后没有出现「一键收」"
                        + " → 好友能量已收光，停止好友收取");
                break;
            }
            Logs.i("[好友" + friends + "] 下一位好友有能量，继续");
        }
        if (friends >= Config.friendRounds) {
            Logs.i("[好友] 已达安全上限 " + Config.friendRounds + " 位，结束好友收取");
        }
        Logs.i("[好友] 结束：共 " + friends + " 位，有能量 " + withEnergy
                + " 位，共点「一键收」" + tapsTotal + " 次");
        ensureForest();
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

    /**
     * 确认还在森林页。
     *
     * 判定要容忍无障碍树抖动：`forestTitle()` 读不到时返回 null（服务被系统短暂解绑就会出现），
     * 早期把它当成"已离开森林"直接按返回，结果把人踢到支付宝首页甚至活动页
     * —— 这正是"收好友能量却跑到森林寻宝"的根源之一。现在只有**明确证据**才回退：
     *   1) 当前不是支付宝 → 返回；
     *   2) 标题存在且不含 "Ant Forest" → 返回；
     *   3) 标题读不到 → 多读几次，仍读不到就按"还在森林"处理，绝不按返回。
     */
    private boolean ensureForestPage(String where) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        String pkg = s.activePackage();
        if (!pkg.contains("Alipay")) {
            Logs.i("[" + where + "] 已跳出支付宝（" + pkg + "），返回");
            s.back();
            sleep(1500);
            return s.isForestPage() || ensureForest();
        }
        for (int i = 0; i < 3; i++) {
            String t = s.forestTitle();
            if (t != null) {
                if (t.contains("Ant Forest")) {
                    return true;
                }
                Logs.i("[" + where + "] 标题不是蚂蚁森林（" + t + "），返回");
                s.back();
                sleep(1500);
                return s.isForestPage() || ensureForest();
            }
            sleep(500);
        }
        Logs.i("[" + where + "] 标题读不到（无障碍抖动），按仍在森林页处理，不回退");
        return true;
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
            // 只在森林页上操作：不在就先退回来，避免在活动页上乱点
            if (!ensureForestPage("好友" + friendIndex)) {
                Logs.i("[好友" + friendIndex + "] 回不到森林页，结束这一位的收取");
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
            if (!s.isForestPage()) {
                // 万一「一键收」旁边就是活动入口，点完发现被带走了，立刻退回
                ensureForestPage("好友" + friendIndex + "·点击后");
            }
        }
        if (taps > 0) {
            Logs.i("[好友" + friendIndex + "] 「一键收」共点 " + taps + " 次，按钮已消失");
        }
        return taps;
    }

    /**
     * 等「一键收」出现（用于判断点完「找能量」后是否还有好友能量）。
     *
     * 页面守卫只在开始前做一次：进入等待循环后页面不会自己乱跳，
     * 每轮重复守卫既会打印误导日志（"先退回"却没退），又会因为
     * ensureForestPage 的多次重读把每次采样拖长 1.5 秒。
     */
    private boolean waitOneKeyAppear() {
        if (!ensureForestPage("等一键收")) {
            return false;
        }
        for (int i = 0; i < Config.oneKeyWaitTries && running; i++) {
            if (i > 0) {
                sleep(Config.oneKeyWaitGap);
            }
            if (findOneKey() != null) {
                Logs.i("「一键收」已出现（第 " + (i + 1) + " 次采样）");
                return true;
            }
        }
        return false;
    }

    /**
     * 点一次「找能量」进入下一位好友。
     *
     * 关键约束：**只在真的识别到「找能量」药丸按钮时才点击**。
     * 旧版定位失败时用固定坐标 (936,1572) 兜底，那个位置在部分页面上正好是
     * 「森林寻宝」等活动入口，于是"收好友能量"会莫名其妙跳到寻宝页 —— 这里彻底去掉盲点。
     *
     * @return true 表示点击已经发出去（是否真的切到下一位好友，由调用方的 waitOneKeyAppear 判定）
     */
    private boolean clickFindEnergy() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        if (!ensureForestPage("找能量")) {
            Logs.i("不在森林页，放弃点「找能量」");
            return false;
        }
        boolean tapped = false;
        int tries = Math.max(1, Config.findEnergyTries);
        for (int attempt = 1; attempt <= tries && running; attempt++) {
            Point p = null;
            for (int k = 0; k < 4 && p == null && running; k++) {
                Bitmap bmp = ScreenCaptureService.grab();
                if (bmp != null) {
                    p = Pixels.findEnergyButton(bmp, bmp.getWidth(), bmp.getHeight());
                    bmp.recycle();
                }
                if (p == null) {
                    sleep(700);
                }
            }
            if (p == null) {
                Logs.i("第" + attempt + "次没识别到「找能量」按钮（不盲点，避免误入活动页）");
                if (s.dismissPopups()) {
                    sleep(800);
                }
                continue;
            }
            Logs.i("定位到「找能量」@" + p.x + "," + p.y);
            if (!s.tap(p.x, p.y)) {
                Logs.i("「找能量」手势下发失败");
                continue;
            }
            tapped = true;
            for (int w = 0; w < 5 && running; w++) {
                sleep(900);
                if (s.isFriendForest() || findOneKey() != null) {
                    Logs.i("已进入好友森林：" + s.forestTitle());
                    return true;
                }
            }
            Logs.i("第" + attempt + "次点「找能量」后页面未切换（标题：" + s.forestTitle() + "）");
            if (!ensureForestPage("找能量·点击后")) {
                return tapped;
            }
            if (s.dismissPopups()) {
                Logs.i("已关闭挡路弹窗，再试一次");
                sleep(1200);
            }
        }
        return tapped;
    }

    // ------------------------------------------------------------ 领奖励

    /**
     * 奖励面板：② ③ 两个开关互不影响。
     *   ② 每日奖励 = 面板里直接「领取」就入账的按钮（不离开面板）
     *   ③ 站内活动 = 「去看看 / 逛一逛 / 去参与」，点进去必须仍在支付宝内
     * 抽奖（④）不在这里 —— 真实入口是森林首页右上角「1t」挂件，见 collectDrawActivity()。
     * 两个都关时本方法不会被调用（见 run()）。
     */
    private void collectRewards() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        final boolean daily = Config.collectRewards;
        final boolean activity = Config.browseTasks;
        Logs.i("[奖励] 本次范围：每日奖励=" + (daily ? "做" : "不做")
                + "，支付宝内活动=" + (activity ? "做" : "不做"));

        // 「领奖励」只在"自己的"森林里有，先回到自己的森林
        if (!ensureOwnForest()) {
            // 无障碍树有时读不到标题（服务被短暂解绑），但这不该挡住奖励环节：
            // 直接重新打开森林、按坐标点「领奖励」圆钮，面板能开就继续。
            Logs.i("标题识别失败，重新打开森林后直接按坐标尝试打开奖励面板");
            openForest();
            sleep(10000);
        }
        ensureForestHome("领奖励前");
        boolean opened = openRewardPanel(s);
        saveFrame("10_reward_panel");
        if (!opened) {
            Logs.i("奖励面板没打开，跳过奖励环节");
            return;
        }

        java.util.Set<String> skipped = new java.util.HashSet<>();
        java.util.Set<String> handled = new java.util.HashSet<>();
        int claimed = 0;
        int browsed = 0;
        int skippedOutside = 0;
        int scrolls = 0;
        int vitalityBefore = s.readNumberBelow("活力值");
        for (int i = 0; i < 16 && running; i++) {
            AccessibilityNodeInfo picked = null;
            String label = null;
            String key = null;
            int kind = KIND_NONE;
            for (AccessibilityNodeInfo n : s.findClickable("领取", "去看看", "逛一逛", "去参与")) {
                String l = ForestAccessibilityService.label(n);
                if (l.contains("已领取") || l.contains("已参与") || l.contains("淘宝")
                        || skipped.contains(l)) {
                    continue;
                }
                int k2 = classify(l);
                if (k2 == KIND_CLAIM && !daily) {
                    continue;   // 关掉「每日奖励」：领取类一律不动
                }
                if (k2 == KIND_BROWSE && !activity) {
                    continue;   // 关掉「站内活动」：浏览类一律不动
                }
                Rect rr = new Rect();
                n.getBoundsInScreen(rr);
                // 同一行（按纵向位置分桶）只处理一次，避免重复点同一项
                String k = l + "#" + (rr.centerY() / 60);
                if (handled.contains(k)) {
                    continue;
                }
                picked = n;
                label = l;
                key = k;
                kind = k2;
                break;
            }
            if (picked == null) {
                // 列表可能需要往下滚才有更多活动
                if (scrolls < 3) {
                    scrolls++;
                    Logs.i("当前屏没有可做的了，上滑第 " + scrolls + " 屏继续找");
                    s.swipe(540, 1900, 540, 1100, 400);
                    sleep(1500);
                    continue;
                }
                Logs.i("没有更多可处理的奖励项");
                break;
            }
            handled.add(key);
            Rect r = new Rect();
            picked.getBoundsInScreen(r);
            Logs.i("点奖励项（" + kindName(kind) + "）："
                    + label + " @" + r.centerX() + "," + r.centerY());
            s.click(picked);
            sleep(1600);

            String pkg = s.activePackage();
            if (!pkg.contains("Alipay")) {
                Logs.i("该项跳出支付宝（" + pkg + "），立即返回并跳过");
                skipped.add(label);
                skippedOutside++;
                s.back();
                sleep(1300);
                if (!s.activePackage().contains("Alipay")) {
                    s.home();
                    sleep(1000);
                }
                if (!ensureOwnForest() || !openRewardPanel(s)) {
                    return;
                }
                continue;
            }

            if (kind == KIND_CLAIM) {
                claimed++;
                // 领取类按钮理论上就地到账、不跳转；万一被带进活动页（森林寻宝等），退回并拉黑
                if (!s.isForestPage() && s.activePackage().contains("Alipay")) {
                    Logs.i("「领取」把页面带走了（标题：" + s.forestTitle() + "），返回并跳过该项");
                    skipped.add(label);
                    s.back();
                    sleep(1300);
                    if (!ensureOwnForest() || !openRewardPanel(s)) {
                        return;
                    }
                }
            } else {
                // ③ 站内活动：只浏览
                browsed++;
                sleep(4000);
                s.back();
                sleep(1500);
                if (!s.isForestPage()) {
                    s.back();
                    sleep(1500);
                }
                if (!ensureOwnForest() || !openRewardPanel(s)) {
                    return;
                }
            }
        }
        int vitalityAfter = s.readNumberBelow("活力值");
        String delta = (vitalityBefore >= 0 && vitalityAfter >= 0)
                ? ("，活力值 " + vitalityBefore + " → " + vitalityAfter
                    + "（+" + (vitalityAfter - vitalityBefore) + "）")
                : "";
        Logs.i("[奖励] 每日奖励 " + claimed + " 次，站内活动 " + browsed
                + " 条，站外跳过 " + skippedOutside + " 条" + delta);

        s.clickFirst("关闭奖励弹窗");
        sleep(1200);
    }

    /** 奖励面板条目只有两类：领取(②) / 浏览(③)。抽奖不在此面板，见 collectDrawActivity()。 */
    private static final int KIND_NONE = -1;
    private static final int KIND_CLAIM = 0;
    private static final int KIND_BROWSE = 1;

    private static int classify(String label) {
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
                && !label.contains("去参与") && !label.contains("去抽奖");
    }

    // ------------------------------------------------------------ ④ 去抽奖

    /**
     * ④ 去抽奖：真实入口是**森林首页右上角的「1t」挂件**（红色角标显示剩余次数，下面写「还剩 N 天」），
     * 点进去是一个画布渲染的抽奖页（"还有 N 次机会" + 大黄按钮"立即抽奖 / 去抽奖"）。
     *
     * 两条真机约束（2026-12-29 23:01 实测）：
     *  1) **每个皮肤是独立的机会池**：切到「冰雪大世界」后又是「还有0次机会」，而且签到按钮重新出现；
     *  2) 皮肤标签是画布画的，控件树里没有「装扮」这类文字，只能按位置点 + 用画面差异判断是否切换成功。
     *
     * 所以流程是：进页后先处理当前皮肤；再依次点候选标签位置，**只有画面真的变了**才认为切到了另一个皮肤，
     * 然后同样处理。每个皮肤只做「每日签到」这一个任务（不点去兑换 / 去逛逛 / 去看看），再连抽到 0 次。
     */
    private void collectDrawActivity() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        if (!ensureOwnForest()) {
            Logs.i("[抽奖] 回不到自己的森林，跳过");
            return;
        }
        if (!ensureForestHome("去抽奖前")) {
            Logs.i("[抽奖] 首页不可用（宣传页没退掉），跳过抽奖");
            return;
        }
        saveFrame("20_forest_before_draw");
        int entryX = Math.round(Config.drawEntryX * scaleX);
        int entryY = Math.round(Config.drawEntryY * scaleY);
        Logs.i("[抽奖] 点森林首页右上角「1t」挂件 @" + entryX + "," + entryY);
        s.tap(entryX, entryY);
        sleep(4000);

        if (readDrawChances(s) < 0) {
            Logs.i("[抽奖] 没读到「还有 N 次机会」，可能没进抽奖页，放弃（避免乱点）");
            saveFrame("21_draw_page_fail");
            if (!s.isForestPage()) {
                s.back();
                sleep(1500);
            }
            return;
        }
        saveFrame("22_draw_page");

        int skins = 0;
        // 1) 当前皮肤
        skins++;
        Logs.i("[抽奖] --- 皮肤 " + skins + "（当前显示）---");
        doOneSkin(s, "当前");

        // 2) 依次尝试候选标签位置，画面明显变化才算切到了另一个皮肤
        for (int i = 0; i < Config.drawSkinTabs.length && running; i++) {
            int tx = Math.round(Config.drawSkinTabs[i][0] * scaleX);
            int ty = Math.round(Config.drawSkinTabs[i][1] * scaleY);
            Bitmap before = ScreenCaptureService.grab();
            Logs.i("[抽奖] 尝试切换皮肤：点 @ " + tx + "," + ty);
            s.tap(tx, ty);
            sleep(2500);
            Bitmap after = ScreenCaptureService.grab();
            float diff = (before != null && after != null)
                    ? Pixels.diffRatio(before, after, 8, 0.12f, 0.55f) : 1f;
            if (before != null) {
                before.recycle();
            }
            if (after != null) {
                after.recycle();
            }
            Logs.i("[抽奖] 画面差异 " + String.format(java.util.Locale.US, "%.3f", diff));
            if (diff < Config.drawSkinSwitchDiff) {
                Logs.i("[抽奖] 画面没变，说明没有第二个皮肤（或已是该皮肤）");
                continue;
            }
            if (readDrawChances(s) < 0) {
                Logs.i("[抽奖] 切换后读不到次数，跳过这个皮肤");
                continue;
            }
            skins++;
            if (skins > Config.drawMaxSkins) {
                Logs.i("[抽奖] 已处理 " + Config.drawMaxSkins + " 个皮肤，停止");
                break;
            }
            Logs.i("[抽奖] --- 皮肤 " + skins + "（已切换）---");
            doOneSkin(s, "切换后");
        }
        Logs.i("[抽奖] 共处理 " + skins + " 个皮肤");
        saveFrame("24_draw_all_done");
        leaveDrawPage(s);
    }

    /**
     * 处理当前皮肤：只做「每日签到」→ 连点大黄按钮抽到 0 次。
     */
    private void doOneSkin(ForestAccessibilityService s, String tag) {
        int before = readDrawChances(s);
        Logs.i("[抽奖] " + tag + "：进入时剩余 " + (before < 0 ? "未知" : before + " 次"));
        // 只做每日签到（其它任务一律不点）
        if (tapDailySignIn(s)) {
            sleep(3000);
            // 签到后 +1 次机会，但页面刷新有延迟：轮询几次，等到次数变化再继续
            int after = -1;
            for (int i = 0; i < 5 && running; i++) {
                sleep(1500);
                after = readDrawChances(s);
                if (after > 0) {
                    break;
                }
            }
            Logs.i("[抽奖] " + tag + "：签到后剩余 " + (after < 0 ? "未知" : after + " 次"));
        } else {
            Logs.i("[抽奖] " + tag + "：没有可点的「签到」（今天已签过）");
        }
        int chances = readDrawChances(s);
        if (chances == 0) {
            Logs.i("[抽奖] " + tag + "：0 次机会，不抽");
            return;
        }
        int taps = 0;
        for (int round = 1; round <= 6 && running; round++) {
            chances = readDrawChances(s);
            if (chances == 0) {
                break;
            }
            Point p = findBigYellowButton();
            if (p == null) {
                p = new Point(Math.round(Config.drawPanelX * scaleX),
                        Math.round(Config.drawPanelY * scaleY));
                Logs.i("[抽奖] 没识别到大黄按钮，用参考坐标 " + p.x + "," + p.y);
            } else {
                Logs.i("[抽奖] 定位到大黄按钮 @" + p.x + "," + p.y);
            }
            s.tap(p.x, p.y);
            taps++;
            sleep(4000);
            int after = readDrawChances(s);
            Logs.i("[抽奖] " + tag + "：第 " + round + " 次抽奖后剩余 "
                    + (after < 0 ? "未知" : after + " 次"));
            if (after < 0) {
                break;
            }
            if (after >= chances) {
                Logs.i("[抽奖] " + tag + "：次数没有减少，判定抽完");
                break;
            }
        }
        Logs.i("[抽奖] " + tag + "：共点击 " + taps + " 次");
    }

    /**
     * 只点「每日签到」那一行的「签到」按钮。
     * 行标签是「每日签到」，按钮文案是「签到」；签过之后整行会消失。
     */
    private boolean tapDailySignIn(ForestAccessibilityService s) {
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
                Logs.i("[抽奖] 已点「每日签到」@" + r.centerX() + "," + r.centerY());
                return true;
            }
        }
        return false;
    }

    /** 从抽奖页退回森林。 */
    private void leaveDrawPage(ForestAccessibilityService s) {
        s.back();
        sleep(1500);
        if (!s.isForestPage()) {
            s.back();
            sleep(1500);
        }
        if (!s.isForestPage()) {
            ensureForest();
        }
        Logs.i("[抽奖] 已返回森林页");
    }

    /** 读「还有 N 次机会」；读不到返回 -1。 */
    private int readDrawChances(ForestAccessibilityService s) {
        if (s == null) {
            return -1;
        }
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("还有\\s*(\\d+)\\s*次机会");
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = ForestAccessibilityService.label(n).replace(" ", "");
            java.util.regex.Matcher m = p.matcher(t);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (Throwable ignored) {
                }
            }
        }
        // 拆成三个节点的写法：还有 / 3 / 次机会
        int anchorY = -1;
        int anchorX = -1;
        for (AccessibilityNodeInfo n : s.textNodes()) {
            String t = ForestAccessibilityService.label(n).trim();
            if (t.equals("还有") || t.startsWith("还有")) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                anchorY = r.centerY();
                anchorX = r.centerX();
                break;
            }
        }
        if (anchorY < 0) {
            return -1;
        }
        for (AccessibilityNodeInfo n : s.textNodes()) {
            CharSequence cs = n.getText();
            String t = cs == null ? "" : cs.toString().trim();
            if (!t.matches("\\d{1,2}")) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (Math.abs(r.centerY() - anchorY) < 60 && r.centerX() > anchorX - 40) {
                try {
                    return Integer.parseInt(t);
                } catch (Throwable ignored) {
                }
            }
        }
        return -1;
    }

    /** 抽奖页下半部的大黄按钮（立即抽奖 / 去抽奖）。 */
    private Point findBigYellowButton() {
        Bitmap bmp = ScreenCaptureService.grab();
        if (bmp == null) {
            return null;
        }
        Point p = Pixels.findBigYellowButton(bmp, bmp.getWidth(), bmp.getHeight());
        bmp.recycle();
        return p;
    }

    /** 打开奖励面板（定位失败则用兜底坐标）。 */
    private boolean openRewardPanel(ForestAccessibilityService s) {
        if (s == null) {
            return false;
        }
        for (int attempt = 1; attempt <= 3 && running; attempt++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp == null) {
                return false;
            }
            Point p = Pixels.findRewardIcon(bmp, bmp.getWidth(), bmp.getHeight());
            bmp.recycle();
            if (p == null) {
                p = new Point(Math.round(Config.rewardIconX * scaleX),
                        Math.round(Config.rewardIconY * scaleY));
                Logs.i("没定位到「领奖励」圆钮，用兜底坐标 " + p.x + "," + p.y);
            } else {
                Logs.i("定位到「领奖励」圆钮 @" + p.x + "," + p.y);
            }
            s.tap(p.x, p.y);
            for (int w = 0; w < 5 && running; w++) {
                sleep(1200);
                if (!s.findClickable("领取").isEmpty()) {
                    return true;
                }
            }
            Logs.i("第" + attempt + "次没打开奖励面板");
        }
        return false;
    }

}
