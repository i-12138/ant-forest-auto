package com.inkstone.antforest;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/**
 * 自动化主流程：
 * 1) alipays:// 深链打开蚂蚁森林
 * 2) 截图找色 → 点击自己森林里的能量球
 * 3) 「找能量」切好友 → 同样的方式收好友能量
 * 4) 进「领奖励」逐条领取活动奖励
 */
public class ForestEngine implements Runnable {

    private static volatile boolean running = false;
    private static volatile Thread thread;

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
    private int emptyStreak;

    private ForestEngine(Context ctx) {
        this.ctx = ctx;
    }

    private ForestAccessibilityService svc() {
        return ForestAccessibilityService.get();
    }

    @Override
    public void run() {
        long t0 = System.currentTimeMillis();
        int collected = 0;
        try {
            Logs.i("=== 任务开始 ===");
            if (!openForest()) {
                Logs.i("无法打开蚂蚁森林，任务终止");
                return;
            }
            sleep(7000);
            collected += collectCurrentPage("自己");

            if (Config.collectFriends && running) {
                collected += collectFriends();
            }
            if (Config.collectRewards && running) {
                claimRewards();
            }
            Logs.i("=== 任务结束：共点击能量球 " + collected + " 个，用时 "
                    + ((System.currentTimeMillis() - t0) / 1000) + "s ===");
        } catch (Throwable t) {
            Logs.i("任务异常: " + t);
        } finally {
            running = false;
        }
    }

    // ------------------------------------------------------------ 打开森林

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

    // ------------------------------------------------------------ 收能量球

    private int collectCurrentPage(String who) {
        int total = 0;
        emptyStreak = 0;
        for (int round = 1; round <= Config.maxBallRounds && running; round++) {
            ForestAccessibilityService s = svc();
            if (s == null) {
                Logs.i("服务已断开，停止收取");
                running = false;
                return total;
            }
            Bitmap bmp = s.screenshot();
            if (bmp == null) {
                Logs.i("截图失败，重试");
                sleep(1200);
                continue;
            }
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);
            List<EnergyBallDetector.Ball> balls =
                    EnergyBallDetector.detect(pixels, w, h, Config.ballParams());
            bmp.recycle();

            Logs.i("[" + who + "] 第" + round + "轮 识别能量球 " + balls.size() + " 个 (" + w + "x" + h + ")");
            if (balls.isEmpty()) {
                emptyStreak++;
                if (emptyStreak >= 2) {
                    break;
                }
                sleep(1000);
                continue;
            }
            emptyStreak = 0;
            for (EnergyBallDetector.Ball b : balls) {
                if (!running) {
                    break;
                }
                if (s.tap(b.x, b.y)) {
                    total++;
                }
                sleep(Config.tapIntervalMs);
            }
            sleep(700);
        }
        Logs.i("[" + who + "] 收能量结束，点击 " + total + " 次");
        return total;
    }

    // ------------------------------------------------------------ 好友

    private int collectFriends() {
        int total = 0;
        int emptyFriends = 0;
        for (int i = 1; i <= Config.friendRounds && running; i++) {
            boolean jumped = false;
            ForestAccessibilityService s = svc();
            if (s == null) {
                break;
            }
            if (s.clickFirst("找能量", "逛一逛", "去逛")) {
                jumped = true;
            } else if (Config.findEnergyX > 0 && Config.findEnergyY > 0) {
                jumped = s.tap(Config.findEnergyX, Config.findEnergyY);
                if (jumped) {
                    Logs.i("用兜底坐标点击「找能量」");
                }
            }
            if (!jumped) {
                Logs.i("没找到「找能量」入口，好友收取结束");
                break;
            }
            sleep(4000);
            int n = collectCurrentPage("好友" + i);
            total += n;
            if (n == 0) {
                emptyFriends++;
                if (emptyFriends >= 3) {
                    Logs.i("连续 3 位好友无可收能量，结束好友收取");
                    break;
                }
            } else {
                emptyFriends = 0;
            }
        }
        Logs.i("好友共点击 " + total + " 次");
        return total;
    }

    // ------------------------------------------------------------ 领奖励

    private void claimRewards() {
        ForestAccessibilityService s = svc();
        if (s == null) {
            return;
        }
        if (!s.clickFirst("领奖励", "奖励", "任务")) {
            Logs.i("没找到「领奖励」入口，跳过");
            return;
        }
        sleep(3000);
        int claimed = 0;
        for (int round = 1; round <= 8 && running && claimed < 30; round++) {
            List<AccessibilityNodeInfo> hits = s.findClickable(
                    "领取", "立即领取", "去完成", "去逛逛", "去看看", "收下");
            if (hits.isEmpty()) {
                Logs.i("奖励第" + round + "轮：没有可点的领取项，尝试上滑");
                s.swipe(540, 1600, 540, 900, 400);
                sleep(1500);
                continue;
            }
            Logs.i("奖励第" + round + "轮：发现 " + hits.size() + " 个可领取项");
            for (AccessibilityNodeInfo node : hits) {
                if (!running || claimed >= 30) {
                    break;
                }
                if (s.click(node)) {
                    claimed++;
                }
                sleep(1600);
            }
        }
        Logs.i("领奖励阶段共点击 " + claimed + " 次");
    }

    private void sleep(long ms) {
        long end = System.currentTimeMillis() + ms;
        while (running && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(Math.min(200, Math.max(1, end - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
