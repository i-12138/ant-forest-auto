package com.inkstone.antforest;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 到点自动解锁：平时保持「真锁屏」（最省电），定时到点由无障碍服务在锁屏键盘上输入本机保存的 PIN。
 *
 * 为什么不伪造距离传感器：PROXIMITY_SCREEN_OFF 的判定值由 system_server 自己订阅 sensorservice
 * 拿到（本机订阅者是 uid=1000 的 HwScreenOnProximityLock / DisplayPowerController），
 * App 侧和 shell 都没有注入入口，只能 root 改 HAL。所以走"真解锁"这条合法路径。
 *
 * 流程：点亮屏幕 → 若是"滑动解锁"先上滑 → 找到 PIN 键盘 → 逐位点击 → 校验是否已解锁，
 * 失败最多重试 2 次。需要无障碍服务在运行（手势注入）。
 */
public final class KeyguardUnlock {

    private static PowerManager.WakeLock wakeLock;

    private KeyguardUnlock() {
    }

    public static boolean isLocked(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 点亮屏幕（锁屏状态下 MediaProjection / 手势都需要屏幕醒着）。 */
    public static void wakeScreen(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm == null) {
                return;
            }
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(
                        PowerManager.FULL_WAKE_LOCK
                                | PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.ON_AFTER_RELEASE, "antforest:unlock");
            }
            if (!wakeLock.isHeld()) {
                wakeLock.acquire(30_000L);
                Logs.i("[自动解锁] 已点亮屏幕");
            }
        } catch (Throwable t) {
            Logs.i("[自动解锁] 点亮屏幕失败: " + t);
        }
    }

    public static void releaseWake(Context c) {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 用保存的 PIN 解锁。阻塞调用（放在后台线程里跑），返回是否已解锁。
     */
    public static boolean unlockWithPin(Context c, long timeoutMs) {
        ForestAccessibilityService s = ForestAccessibilityService.get();
        if (s == null) {
            Logs.i("[自动解锁] 无障碍服务未连接，无法自动解锁");
            return false;
        }
        final String pin = Prefs.pin(c);
        if (pin == null || pin.length() < 4) {
            Logs.i("[自动解锁] 还没保存 PIN");
            return false;
        }
        if (!isLocked(c)) {
            Logs.i("[自动解锁] 当前没有锁屏，无需解锁");
            return true;
        }
        wakeScreen(c);
        long end = System.currentTimeMillis() + Math.max(5000L, timeoutMs);
        int attempts = 0;
        while (System.currentTimeMillis() < end && attempts < 3) {
            if (!isLocked(c)) {
                Logs.i("[自动解锁] 已解锁");
                return true;
            }
            if (isPinPadVisible(s)) {
                attempts++;
                if (typePin(s, pin)) {
                    Logs.i("[自动解锁] 已输入 PIN（第 " + attempts + " 次），等待校验");
                    sleep(1200);
                    if (!isLocked(c)) {
                        Logs.i("[自动解锁] 解锁成功");
                        return true;
                    }
                    tapEnter(s);
                    sleep(1200);
                    if (!isLocked(c)) {
                        Logs.i("[自动解锁] 解锁成功（确认键）");
                        return true;
                    }
                    Logs.i("[自动解锁] 这次没成功，重试");
                }
            } else {
                Logs.i("[自动解锁] 没看到 PIN 键盘，上滑一次");
                s.swipe(540, 1800, 540, 700, 250);
                sleep(1200);
            }
        }
        boolean ok = !isLocked(c);
        Logs.i("[自动解锁] 结束：locked=" + !ok);
        return ok;
    }

    /** 锁屏数字键盘是否已经显示（systemui 里能看到 0-9 这些单字符节点）。 */
    private static boolean isPinPadVisible(ForestAccessibilityService s) {
        int digits = 0;
        for (AccessibilityNodeInfo n : s.textNodes()) {
            CharSequence t = n.getText();
            if (t == null || t.length() != 1) {
                continue;
            }
            char ch = t.charAt(0);
            if (ch >= '0' && ch <= '9') {
                digits++;
            }
        }
        return digits >= 6;
    }

    /** 逐位点击 PIN。返回是否成功点完。 */
    private static boolean typePin(ForestAccessibilityService s, String pin) {
        int typed = 0;
        for (int i = 0; i < pin.length(); i++) {
            String digit = String.valueOf(pin.charAt(i));
            if (tapDigit(s, digit)) {
                typed++;
                sleep(180);
            } else {
                Logs.i("[自动解锁] 找不到数字键 " + digit);
                break;
            }
        }
        return typed == pin.length();
    }

    private static boolean tapDigit(ForestAccessibilityService s, String digit) {
        List<AccessibilityNodeInfo> hits = new ArrayList<>();
        for (AccessibilityNodeInfo n : s.textNodes()) {
            CharSequence t = n.getText();
            if (t != null && digit.contentEquals(t)) {
                hits.add(n);
            }
        }
        // 同屏可能有多个"1"（输入框里的圆点/提示），取最靠下的那个（键盘在下方）
        AccessibilityNodeInfo best = null;
        int bestY = -1;
        for (AccessibilityNodeInfo n : hits) {
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (r.centerY() > bestY) {
                bestY = r.centerY();
                best = n;
            }
        }
        if (best == null) {
            return false;
        }
        android.graphics.Rect r = new android.graphics.Rect();
        best.getBoundsInScreen(r);
        return s.tap(r.centerX(), r.centerY());
    }

    /** 有些 ROM 需要点一下确认/回车键才提交。 */
    private static void tapEnter(ForestAccessibilityService s) {
        String[] words = {"Enter", "OK", "确认", "确定", "完成", "解锁", "Done"};
        for (String w : words) {
            List<AccessibilityNodeInfo> list = s.findClickable(w);
            for (AccessibilityNodeInfo n : list) {
                android.graphics.Rect r = new android.graphics.Rect();
                n.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0) {
                    if (s.tap(r.centerX(), r.centerY())) {
                        Logs.i("[自动解锁] 已点击「" + ForestAccessibilityService.label(n) + "」");
                        return;
                    }
                }
            }
        }
    }

    /** 调试用：立刻锁屏，delayMs 后用保存的 PIN 自动解锁。 */
    public static void selfTest(final Context c, final long delayMs) {
        new Thread(() -> {
            Logs.i("[自动解锁] 自测开始：先锁屏，然后 " + delayMs + "ms 后自动解锁");
            boolean locked = NoLock.lockNow(c);
            if (!locked) {
                Logs.i("[自动解锁] 自测：锁屏指令失败（需要无障碍）");
                return;
            }
            sleep(delayMs);
            boolean ok = unlockWithPin(c, 25_000L);
            Logs.i("[自动解锁] 自测结果：" + (ok ? "成功解锁" : "未能解锁"));
            releaseWake(c);
        }, "unlock-selftest").start();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
