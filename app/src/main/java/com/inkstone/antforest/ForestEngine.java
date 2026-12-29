package com.inkstone.antforest;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 自动化主流程（真机实测流程）：
 *  1. alipays:// 深链打开蚂蚁森林
 *  2. 自己森林：截图找亮绿能量球 → 逐个点击（带"被带离页面"守卫）
 *  3. 好友森林：点「找能量」进入 → 反复点「一键收」（无可收时按钮消失）→ 再「找能量」
 *  4. 领奖励：点底部「领奖励」→ 点「领取」→ 可选做「去看看/逛一逛」任务
 */
public class ForestEngine implements Runnable {

    private static volatile boolean running = false;
    private static Thread thread;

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
            Logs.i("还没有截屏帧，请先在 App 里点「授权截图」并等 2 秒");
            return;
        }
        running = true;
        thread = new Thread(new ForestEngine(ctx.getApplicationContext()), "forest-engine");
        thread.setDaemon(true);
        thread.start();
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

    private ForestEngine(Context ctx) {
        this.ctx = ctx;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        this.scaleX = dm.widthPixels / (float) Config.BASE_W;
        this.scaleY = dm.heightPixels / (float) Config.BASE_H;
    }

    private ForestAccessibilityService svc() {
        return ForestAccessibilityService.get();
    }

    private int x(int base) {
        return Math.round(base * scaleX);
    }

    private int y(int base) {
        return Math.round(base * scaleY);
    }

    @Override
    public void run() {
        long t0 = System.currentTimeMillis();
        try {
            Logs.i("=== 任务开始 ===");
            if (!openForest()) {
                Logs.i("无法打开蚂蚁森林，任务终止");
                return;
            }
            sleep(9000);
            ensureForest();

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
        }
    }

    // ------------------------------------------------------------ 基础动作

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

    /** 确保停留在蚂蚁森林页；被带离则回退，必要时重新深链打开。 */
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
            Logs.i("[自己] 第" + round + "轮：识别 " + balls.size() + " 个候选，可用 " + usable.size());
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
                    Logs.i("[自己] 被带离森林页，记录该位置并返回");
                    blockedAreas.add(new Rect(b.x - 80, b.y - 80, b.x + 80, b.y + 80));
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

    /** 顶部 HUD、右侧功能钮、底部按钮带等固定 UI 区域，避免误点。 */
    private boolean isExcludedUiArea(int px, int py) {
        int bx = Math.round(px / scaleX);
        int by = Math.round(py / scaleY);
        if (by < 420 && bx > 640) {
            return true; // 右上 Protect 叶子
        }
        if (bx > 840 && by > 760 && by < 920) {
            return true; // 右侧「领奖」礼盒
        }
        if (bx < 165 && by > 1000 && by < 1170) {
            return true; // 左侧 0g 小窗
        }
        if (by >= Config.bottomBarTop) {
            return true; // 底部三个圆钮 + 找能量
        }
        return false;
    }

    private boolean isBlocked(int px, int py) {
        for (Rect r : blockedAreas) {
            if (r.contains(px, py)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 好友森林

    private void collectFriends() {
        if (!ensureForest()) {
            return;
        }
        if (!tapFindEnergy()) {
            Logs.i("没找到「找能量」入口，跳过好友收取");
            return;
        }
        sleep(5500);

        int friendsWithEnergy = 0;
        int emptyStreak = 0;
        for (int i = 1; i <= Config.friendRounds && running; i++) {
            int taps = collectOneKey();
            if (taps > 0) {
                friendsWithEnergy++;
                emptyStreak = 0;
            } else {
                emptyStreak++;
                Logs.i("[好友" + i + "] 没有可收能量");
            }
            if (emptyStreak >= 3) {
                Logs.i("连续 3 位好友无可收能量，结束好友收取");
                break;
            }
            if (i == Config.friendRounds) {
                break;
            }
            if (!tapFindEnergy()) {
                Logs.i("「找能量」不见了，结束好友收取");
                break;
            }
            sleep(4500);
        }
        Logs.i("好友收取结束：有能量的好友 " + friendsWithEnergy + " 位");
        ensureForest();
    }

    /** 点「找能量」；优先用坐标（元素在画布上，控件树里没有）。 */
    private boolean tapFindEnergy() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return false;
        }
        Bitmap bmp = ScreenCaptureService.grab();
        boolean present = bmp != null && Pixels.isFindEnergyPresent(bmp, x(Config.findEnergyX), y(Config.findEnergyY), scaleX);
        if (bmp != null) {
            bmp.recycle();
        }
        if (!present) {
            bmp = ScreenCaptureService.grab();
            // 药丸没检测到，仍尝试一次坐标点击（换皮/位置微调时兜底）
            Logs.i("「找能量」药丸不在预期位置，仍尝试坐标点击");
        }
        boolean ok = s.tap(x(Config.findEnergyX), y(Config.findEnergyY));
        return ok;
    }

    /** 反复点「一键收」，直到按钮消失（=本页收干净）。返回点击次数。 */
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
            boolean active = Pixels.isOneKeyCollectActive(bmp, x(Config.oneKeyX), y(Config.oneKeyY), scaleX);
            bmp.recycle();
            if (!active) {
                break;
            }
            s.tap(x(Config.oneKeyX), y(Config.oneKeyY));
            taps++;
            sleep(1500);
        }
        if (taps > 0) {
            Logs.i("「一键收」点击 " + taps + " 次");
        }
        return taps;
    }

    // ------------------------------------------------------------ 领奖励

    private void collectRewards() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        if (!s.isForestPage()) {
            ensureForest();
        }
        Logs.i("打开「领奖励」面板");
        s.tap(x(Config.rewardIconX), y(Config.rewardIconY));
        sleep(3500);

        int claimed = 0;
        for (int round = 1; round <= 4 && running; round++) {
            List<AccessibilityNodeInfo> list = s.findClickable("领取");
            if (list.isEmpty()) {
                break;
            }
            Logs.i("发现 " + list.size() + " 个「领取」");
            for (AccessibilityNodeInfo n : list) {
                if (!running) {
                    break;
                }
                if (s.click(n)) {
                    claimed++;
                    ballTaps++;
                }
                sleep(1400);
            }
        }
        Logs.i("「领取」点击 " + claimed + " 次");

        if (Config.browseTasks && running) {
            browseTasks(s);
        }

        s.clickFirst("关闭奖励弹窗");
        sleep(1200);
    }

    /** 做「去看看 / 逛一逛 / 去参与」类任务：点进去停一会儿再退回来。 */
    private void browseTasks(ForestAccessibilityService s) {
        int done = 0;
        for (int i = 0; i < 4 && running; i++) {
            List<AccessibilityNodeInfo> acts = s.findClickable("去看看", "逛一逛", "去参与");
            if (acts.isEmpty()) {
                Logs.i("没有更多「去看看」类任务");
                break;
            }
            AccessibilityNodeInfo n = acts.get(0);
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            Logs.i("做任务：" + ForestAccessibilityService.label(n) + " @" + r.centerX() + "," + r.centerY());
            s.click(n);
            sleep(9000);

            for (int b = 0; b < 3 && !s.isForestPage() && running; b++) {
                s.back();
                sleep(1600);
            }
            if (!s.isForestPage()) {
                Logs.i("任务后未能回到森林，重新打开");
                if (!ensureForest()) {
                    break;
                }
            }
            done++;
            // 重新打开面板继续下一条
            s.tap(x(Config.rewardIconX), y(Config.rewardIconY));
            sleep(3000);
        }
        Logs.i("跳转类任务完成 " + done + " 条");
    }
}
