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
 *  3. 好友森林：颜色定位「找能量」→ 反复点「一键收」（收完按钮自动消失）→ 再「找能量」
 *  4. 领奖励：颜色定位底部「领奖励」圆钮 → 点「领取」→ 可选做「去看看/逛一逛」任务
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
            Logs.i("无障碍服务未连接，请先在系统设置里开启");
            return;
        }
        if (!ScreenCaptureService.isReady()) {
            Logs.i("还没有截屏帧，请先点「授权截图」并等 2 秒");
            return;
        }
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
            if (!openForest()) {
                Logs.i("无法打开蚂蚁森林，任务终止");
                return;
            }
            sleep(9000);
            ensureForest();
            saveFrame("01_forest");

            collectOwnForest();

            if (Config.collectFriends && running) {
                collectFriends();
            }
            if (Config.collectRewards && running) {
                collectRewards();
            }
            Logs.i("=== 任务结束：共点能量球 " + ballTaps + " 个，用时 "
                    + ((System.currentTimeMillis() - t0) / 1000) + "s ===");
        } catch (Throwable t) {
            Logs.i("任务异常: " + t);
        } finally {
            running = false;
            releaseScreen();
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

    private void collectFriends() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        if (!enterFriendForest()) {
            Logs.i("无法进入好友森林，跳过好友收取");
            return;
        }
        int friendsWithEnergy = 0;
        int emptyStreak = 0;
        for (int i = 1; i <= Config.friendRounds && running; i++) {
            int taps = collectOneKey();
            if (taps > 0) {
                friendsWithEnergy++;
                emptyStreak = 0;
            } else {
                emptyStreak++;
                Logs.i("[好友" + i + "] 无可收能量（标题：" + s.forestTitle() + "）");
            }
            saveFrame("friend" + i + "_done");
            if (emptyStreak >= 3) {
                Logs.i("连续 3 位好友无可收能量，结束好友收取");
                break;
            }
            if (i == Config.friendRounds) {
                break;
            }
            if (!enterFriendForest()) {
                Logs.i("「找能量」不可用，结束好友收取");
                break;
            }
        }
        Logs.i("好友收取结束：有能量的好友 " + friendsWithEnergy + " 位");
        ensureForest();
    }

    /** 点「找能量」并确认进入了某位好友的森林。 */
    private boolean enterFriendForest() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        for (int attempt = 1; attempt <= 2 && running; attempt++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp == null) {
                return false;
            }
            Point p = Pixels.findEnergyButton(bmp, bmp.getWidth(), bmp.getHeight());
            bmp.recycle();
            if (p == null) {
                p = new Point(Math.round(Config.findEnergyX * scaleX), Math.round(Config.findEnergyY * scaleY));
                Logs.i("没定位到「找能量」，用兜底坐标 " + p.x + "," + p.y);
            } else {
                Logs.i("定位到「找能量」@" + p.x + "," + p.y);
            }
            s.tap(p.x, p.y);
            for (int w = 0; w < 6 && running; w++) {
                sleep(900);
                if (s.isFriendForest()) {
                    Logs.i("已进入好友森林：" + s.forestTitle());
                    return true;
                }
            }
            Logs.i("第" + attempt + "次点「找能量」未进入好友森林，当前：" + s.forestTitle());
            // 可能被活动弹窗挡住，先关掉再重试
            if (s.dismissPopups()) {
                Logs.i("已关闭挡路弹窗，重试");
                sleep(1200);
            }
        }
        return false;
    }

    private int collectOneKey() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return 0;
        }
        int taps = 0;
        for (int k = 0; k < Config.oneKeyTaps && running; k++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp == null) {
                break;
            }
            Point p = Pixels.findOneKeyButton(bmp, bmp.getWidth(), bmp.getHeight());
            bmp.recycle();
            if (p == null) {
                break;
            }
            Logs.i("点「一键收」@" + p.x + "," + p.y);
            s.tap(p.x, p.y);
            taps++;
            sleep(1500);
        }
        return taps;
    }

    // ------------------------------------------------------------ 领奖励

    private void collectRewards() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        // 「领奖励」只在"自己的"森林里有，先回到自己的森林
        if (!ensureOwnForest()) {
            // 无障碍树有时读不到标题（服务被短暂解绑），但这不该挡住奖励环节：
            // 直接重新打开森林、按坐标点「领奖励」圆钮，面板能开就继续。
            Logs.i("标题识别失败，重新打开森林后直接按坐标尝试打开奖励面板");
            openForest();
            sleep(10000);
        }
        boolean opened = openRewardPanel(s);
        saveFrame("10_reward_panel");
        if (!opened) {
            Logs.i("奖励面板没打开，跳过奖励环节");
            return;
        }

        // 统一处理：点「领取 / 立即领取 / 去看看 / 逛一逛 / 去参与」，点完 1.6 秒判断是否跳出支付宝：
        // 跳出 = 站外活动，立即返回并永久跳过；没跳出 = 站内活动，停留取奖励。
        java.util.Set<String> skipped = new java.util.HashSet<>();
        java.util.Set<String> handled = new java.util.HashSet<>();
        int claimed = 0;
        int browsed = 0;
        int scrolls = 0;
        int vitalityBefore = s.readNumberBelow("活力值");
        for (int i = 0; i < 12 && running; i++) {
            AccessibilityNodeInfo picked = null;
            String label = null;
            String key = null;
            for (AccessibilityNodeInfo n : s.findClickable("领取", "去看看", "逛一逛", "去参与", "去抽奖")) {
                String l = ForestAccessibilityService.label(n);
                if (l.contains("已领取") || l.contains("淘宝") || skipped.contains(l)) {
                    continue;
                }
                if (!Config.browseTasks && !l.contains("领取")) {
                    continue; // 关闭活动任务时只领每日奖励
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
            Logs.i("点奖励项：" + label + " @" + r.centerX() + "," + r.centerY());
            s.click(picked);
            sleep(1600);

            String pkg = s.activePackage();
            if (!pkg.contains("Alipay")) {
                Logs.i("该项跳出支付宝（" + pkg + "），立即返回并跳过");
                skipped.add(label);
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

            if (label.contains("领取")) {
                claimed++;
            } else {
                browsed++;
                // 活动页里可能有「抽奖」大按钮（森林寻宝：立即抽奖 / 收下奖励），先帮它点掉
                drawIfPossible(label);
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
        Logs.i("领取类 " + claimed + " 次，站内活动 " + browsed + " 条，跳过站外 "
                + skipped.size() + " 条" + delta);

        s.clickFirst("关闭奖励弹窗");
        sleep(1200);
    }

    /**
     * 森林寻宝抽奖：底部大按钮在「立即抽奖 → 收下奖励」之间切换，
     * 收下后回到奖励面板。这里连续点，直到按钮消失或用完次数。
     */
    private int drawIfPossible(String tag) {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return 0;
        }
        int taps = 0;
        int emptyRounds = 0;
        for (int i = 0; i < Config.drawTaps && running; i++) {
            Bitmap bmp = ScreenCaptureService.grab();
            if (bmp == null) {
                break;
            }
            Point p = Pixels.findDrawButton(bmp, bmp.getWidth(), bmp.getHeight());
            bmp.recycle();
            if (p == null) {
                // 抽奖时页面有动画，单次没识别到不算结束
                if (++emptyRounds >= 2) {
                    break;
                }
                sleep(1200);
                continue;
            }
            emptyRounds = 0;
            Logs.i("[抽奖] " + tag + " 点击抽奖按钮 @" + p.x + "," + p.y);
            s.tap(p.x, p.y);
            taps++;
            sleep(2600);
        }
        if (taps > 0) {
            Logs.i("[抽奖] 本次共点击 " + taps + " 次（含收下奖励）");
        }
        return taps;
    }

    /** 打开发放奖励面板（定位失败则用兜底坐标）。 */    private boolean openRewardPanel(ForestAccessibilityService s) {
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
