package com.inkstone.antforest;

import android.app.KeyguardManager;
import android.content.Context;
import android.provider.Settings;

/**
 * 免锁屏：直接关闭系统锁屏（Settings.Secure#lockscreen.disabled）。
 *
 * 与"常亮"方案的区别：屏幕可以正常熄灭省电，唤醒时不再要求解锁/滑动。
 * 系统限制：只有在设备没有安全锁屏（未设 PIN/图案/密码）时才会生效，
 * 有密码时 AOSP 会忽略该开关，这里会把该状态如实反馈给界面。
 *
 * 需要 WRITE_SECURE_SETTINGS 权限（adb: pm grant com.inkstone.antforest
 * android.permission.WRITE_SECURE_SETTINGS）。
 */
public final class NoLock {

    private static final String KEY = "lockscreen.disabled";

    private NoLock() {
    }

    public static boolean isOn(Context c) {
        try {
            return Settings.Secure.getInt(c.getContentResolver(), KEY, 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isDeviceSecure(Context c) {
        try {
            KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isDeviceSecure();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 返回 null 表示成功，否则返回给用户看的原因。 */
    public static String set(Context c, boolean on) {
        boolean secure = isDeviceSecure(c);
        try {
            boolean ok = Settings.Secure.putInt(c.getContentResolver(), KEY, on ? 1 : 0);
            if (!ok) {
                Logs.i("免锁屏写入失败（权限或系统拒绝）");
                return "写入失败：缺少 WRITE_SECURE_SETTINGS 权限";
            }
            Logs.i("免锁屏" + (on ? "已开启" : "已关闭")
                    + "（lockscreen.disabled=" + (on ? 1 : 0) + "）"
                    + (secure ? "；注意：设备有锁屏密码，系统会忽略该开关" : ""));
            if (on && secure) {
                return "已写入，但设备设有锁屏密码，系统会忽略；请先移除锁屏密码";
            }
            return null;
        } catch (SecurityException e) {
            Logs.i("免锁屏无权限: " + e);
            return "缺少 WRITE_SECURE_SETTINGS 权限（可用 adb 授予）";
        } catch (Throwable t) {
            Logs.i("免锁屏设置异常: " + t);
            return "设置失败: " + t;
        }
    }

    public static String describe(Context c) {
        if (!isOn(c)) {
            return "已关闭（屏幕正常熄灭，唤醒需解锁）";
        }
        if (isDeviceSecure(c)) {
            return "已开启，但设备有锁屏密码 → 系统会忽略（请移除密码）";
        }
        return "已开启：屏幕可正常熄灭，唤醒后不用解锁";
    }
}
