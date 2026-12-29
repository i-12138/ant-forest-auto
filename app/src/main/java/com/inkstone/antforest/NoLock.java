package com.inkstone.antforest;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;

/**
 * 锁屏相关的小工具。
 *
 * 注意：本应用**不再提供「免锁屏 / 常亮锁」开关**。
 * 屏幕该熄就熄（待机耗电与普通手机一致），到点由 {@link KeyguardUnlock} 自动点亮屏幕、
 * 输入本机保存的 PIN 解锁，跑完再用 {@link #lockNow(Context)} 把屏幕锁回去。
 */
public final class NoLock {

    private NoLock() {
    }

    public static boolean hasWriteSecureSettings(Context c) {
        return AutoPrep.hasWriteSecureSettings(c);
    }

    public static boolean isDeviceSecure(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isDeviceSecure();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 立即熄屏上锁（Android 9+，走无障碍的 GLOBAL_ACTION_LOCK_SCREEN）。 */
    public static boolean lockNow(Context c) {
        ForestAccessibilityService s = ForestAccessibilityService.get();
        if (s == null) {
            Logs.i("立即锁屏失败：无障碍服务未连接（锁屏动作需要无障碍权限）");
            return false;
        }
        return s.lockScreen();
    }

    /** 打开系统「安全 / 锁屏密码」页，方便设置或修改 PIN。 */
    public static void openSecuritySettings(Activity a) {
        String[] actions = {"android.settings.SECURITY_SETTINGS", "android.settings.SETTINGS"};
        for (String action : actions) {
            try {
                Intent i = new Intent(action);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
        }
        Logs.i("打不开系统安全设置");
    }
}
