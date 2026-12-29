package com.inkstone.antforest;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/**
 * 免锁屏开关（一个开关，两个方向都要真的生效）：
 *
 *   打开 → 写入 Settings.Secure#lockscreen.disabled=1：系统锁屏被关掉，
 *          屏幕该熄就熄（省电），点亮后不再要求滑动/密码；
 *   关闭 → 写回 lockscreen.disabled=0，并释放常亮锁：锁屏立刻恢复，
 *          设备设了密码就恢复"必须输密码才能解锁"。
 *
 * 之前"关闭没反应"的原因：
 *  1) 写入后从来没有回读校验，rom 拒绝写入时界面照样显示"已关闭"；
 *  2) 界面开关和桌面快捷开关走了两套逻辑（一个改 secure 设置、一个开常亮锁），
 *     状态互相不认识；
 *  3) 关闭时没有释放 KeepAwakeService 的常亮锁，屏幕继续不熄灭，看起来"还是免锁屏"。
 *
 * 现在统一到本类：写入 → 回读校验 → 同步本地记录 → 释放常亮锁 → 返回可读的原因。
 * 需要 WRITE_SECURE_SETTINGS（adb 授权一次）：
 *   adb shell pm grant com.inkstone.antforest android.permission.WRITE_SECURE_SETTINGS
 */
public final class NoLock {

    private static final String KEY = "lockscreen.disabled";

    /** 操作结果：ok=false 时 text 是给用户看的原因。 */
    public static final class Result {
        public final boolean ok;
        public final String text;

        Result(boolean ok, String text) {
            this.ok = ok;
            this.text = text;
        }
    }

    private NoLock() {
    }

    public static boolean hasWriteSecureSettings(Context c) {
        return AutoPrep.hasWriteSecureSettings(c);
    }

    /** 开关是否处于"免锁屏开启"（以本机记录为准，避免个别 ROM 读不到 secure 键）。 */
    public static boolean isOn(Context c) {
        return Prefs.noLock(c);
    }

    /** 系统里 lockscreen.disabled 的真实值，读不到返回 -1。 */
    public static int systemValue(Context c) {
        try {
            return Settings.Secure.getInt(c.getContentResolver(), KEY, 0);
        } catch (Throwable t) {
            return -1;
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

    /** 打开 / 关闭免锁屏。 */
    public static Result set(Context c, boolean on) {
        if (!hasWriteSecureSettings(c)) {
            Logs.i("免锁屏：缺少 WRITE_SECURE_SETTINGS，无法修改锁屏设置");
            return new Result(false, "缺少 WRITE_SECURE_SETTINGS 权限：\n"
                    + "adb shell pm grant " + c.getPackageName()
                    + " android.permission.WRITE_SECURE_SETTINGS");
        }
        boolean secure = isDeviceSecure(c);
        boolean wrote;
        try {
            wrote = Settings.Secure.putInt(c.getContentResolver(), KEY, on ? 1 : 0);
        } catch (Throwable t) {
            Logs.i("免锁屏写入异常: " + t);
            return new Result(false, "写入失败：" + t);
        }
        int actual = systemValue(c);
        // 无论开还是关，都先同步本地记录，保证界面状态和实际操作一致
        Prefs.setNoLock(c, on);
        if (!on) {
            // 关闭时必须把常亮锁也放掉，否则屏幕一直不熄，看起来"还是免锁屏"
            try {
                KeepAwakeService.stop(c);
            } catch (Throwable ignored) {
            }
        }
        if (!wrote || (actual >= 0 && actual != (on ? 1 : 0))) {
            Logs.i("免锁屏写入未生效：ok=" + wrote + " 系统值=" + actual);
            return new Result(false, "系统拒绝了这次修改（当前 lockscreen.disabled="
                    + actual + "），部分 ROM 需要在系统设置里手动调整锁屏方式");
        }
        Logs.i("免锁屏" + (on ? "已开启" : "已关闭")
                + "：lockscreen.disabled=" + (on ? 1 : 0)
                + "，设备密码=" + (secure ? "有" : "无"));
        if (on) {
            if (secure) {
                return new Result(true, "已写入免锁屏，但设备设有锁屏密码，系统会忽略该开关。\n"
                        + "要真正免锁屏，请先在系统设置里把锁屏密码改成「无」（或用滑动解锁）。");
            }
            return new Result(true, "免锁屏：已开启（屏幕可正常熄灭，唤醒后无需解锁）");
        }
        if (secure) {
            return new Result(true, "免锁屏：已关闭，锁屏已恢复 —— 唤醒需要输入密码解锁");
        }
        return new Result(true, "免锁屏：已关闭，锁屏已恢复（设备未设密码，唤醒只需滑动解锁）。\n"
                + "想让关闭后需要密码，请到系统设置里设置锁屏密码。");
    }

    /** 立即锁屏，用来当场验证"关闭免锁屏后是不是真的要密码"。 */
    public static boolean lockNow(Context c) {
        ForestAccessibilityService s = ForestAccessibilityService.get();
        if (s == null) {
            Logs.i("立即锁屏失败：无障碍服务未连接（锁屏动作需要无障碍权限）");
            return false;
        }
        return s.lockScreen();
    }

    /** 打开系统「安全 / 锁屏密码」页，方便设置或取消密码。 */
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

    public static String describe(Context c) {
        if (!hasWriteSecureSettings(c)) {
            return "不可用：缺少 WRITE_SECURE_SETTINGS（adb 授权一次后可全自动）";
        }
        boolean secure = isDeviceSecure(c);
        if (!isOn(c)) {
            return secure
                    ? "已关闭：锁屏已恢复，唤醒需要输入密码"
                    : "已关闭：锁屏已恢复（未设密码，唤醒滑动即可）";
        }
        if (secure) {
            return "已开启，但设备有锁屏密码 → 系统会忽略（请把密码改成「无」）";
        }
        return "已开启：屏幕可正常熄灭，唤醒后不用解锁";
    }
}
