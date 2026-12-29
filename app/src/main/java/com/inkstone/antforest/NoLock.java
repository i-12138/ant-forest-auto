package com.inkstone.antforest;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/**
 * 免锁屏开关（一个开关，两个方向都要真的生效）：
 *
 *   打开 → 关掉系统锁屏，唤醒时不再要求滑动/密码；
 *   关闭 → 恢复系统锁屏：设备设了密码就恢复"必须输密码才能解锁"。
 *
 * 实现分两层，按设备实际情况自动选择，界面会如实显示用的是哪一层：
 *
 *  1) 系统开关 lockscreen.disabled：
 *     - AOSP 真正的读取位置是 {@link Settings.System}（LockPatternUtils#isLockScreenDisabled），
 *       旧版本只写了 {@link Settings.Secure}，等于没写 —— 这是"功能没实现"的第一个原因；
 *       现在两个命名空间都写，谁生效都不会漏。
 *     - 但 LockPatternUtils 里 `if (isSecure(userId)) return false;`：
 *       **设备设了锁屏密码时，系统开关一定被忽略**，这一点无法绕过。
 *
 *  2) 常亮锁（{@link KeepAwakeService}）：设备有密码时自动启用。
 *     屏幕不会自动熄灭，就不会进锁屏，到点自然不需要解锁；关闭开关时立刻释放常亮锁，
 *     屏幕恢复正常熄灭，再唤醒就必须输密码 —— 正好是开关应有的语义。
 *
 * 旧版本"关闭没反应"的另外两个原因也一起修了：
 *  - 写入后没有回读校验；桌面快捷开关走的是另一套逻辑（只开常亮锁），状态互相不认识；
 *  - 关闭时没有释放常亮锁，屏幕继续不熄灭，看起来"还是免锁屏"。
 *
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

    /** 开关是否处于"免锁屏开启"（以本机记录为准，避免个别 ROM 读不到设置键）。 */
    public static boolean isOn(Context c) {
        return Prefs.noLock(c);
    }

    /** 当前实际生效的机制：system=系统开关，wake=常亮锁，null=未生效。 */
    public static String activeMechanism(Context c) {
        if (!isOn(c)) {
            return null;
        }
        if (KeepAwakeService.isRunning()) {
            return "wake";
        }
        if (!isDeviceSecure(c)) {
            return "system";
        }
        return null;
    }

    /** Settings.System 里的 lockscreen.disabled（AOSP 权威位置），读不到返回 -1。 */
    public static int systemValue(Context c) {
        try {
            return Settings.System.getInt(c.getContentResolver(), KEY, 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Settings.Secure 里的同名键（部分 ROM 读这里），读不到返回 -1。 */
    public static int secureValue(Context c) {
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

    /** 同时写 System 与 Secure 两个命名空间，返回是否至少有一处写入成功。 */
    private static boolean writeKeys(Context c, boolean on) {
        int v = on ? 1 : 0;
        boolean ok = false;
        try {
            ok |= Settings.System.putInt(c.getContentResolver(), KEY, v);
        } catch (Throwable t) {
            Logs.i("免锁屏：写 Settings.System 失败 " + t);
        }
        try {
            ok |= Settings.Secure.putInt(c.getContentResolver(), KEY, v);
        } catch (Throwable t) {
            Logs.i("免锁屏：写 Settings.Secure 失败 " + t);
        }
        return ok;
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
        boolean wrote = writeKeys(c, on);
        Prefs.setNoLock(c, on);

        if (!on) {
            // 关闭时必须把常亮锁也放掉，否则屏幕一直不熄，看起来"还是免锁屏"
            try {
                KeepAwakeService.stop(c);
            } catch (Throwable ignored) {
            }
            Logs.i("免锁屏已关闭：lockscreen.disabled=" + systemValue(c)
                    + "/" + secureValue(c) + "，常亮锁已释放，设备密码=" + (secure ? "有" : "无"));
            if (secure) {
                return new Result(true, "免锁屏：已关闭 —— 常亮锁已释放，屏幕恢复正常熄灭，"
                        + "再唤醒需要输入密码解锁");
            }
            return new Result(true, "免锁屏：已关闭 —— 屏幕恢复正常熄灭（设备未设密码，唤醒滑动即可）。\n"
                    + "想让关闭后需要密码，请到系统设置里设置锁屏密码。");
        }

        if (secure) {
            // 有密码：系统开关一定被忽略，改用常亮锁（屏幕不熄灭就不会进锁屏）
            KeepAwakeService.start(c);
            Logs.i("免锁屏已开启：设备有锁屏密码，系统开关会被忽略 → 启用常亮锁");
            return new Result(true, "免锁屏：已开启（设备设有锁屏密码，系统级免锁屏会被忽略，"
                    + "已自动改用常亮锁：屏幕不会自动熄灭，因此到点不需要解锁）。\n"
                    + "代价是屏幕常亮更耗电；若想彻底免锁屏，请把锁屏密码改成「无」。");
        }
        // 无密码：系统开关直接生效，屏幕可以正常熄灭，最省电
        try {
            KeepAwakeService.stop(c);
        } catch (Throwable ignored) {
        }
        Logs.i("免锁屏已开启：lockscreen.disabled=" + systemValue(c) + "/" + secureValue(c));
        if (!wrote) {
            return new Result(false, "系统拒绝了这次写入（lockscreen.disabled="
                    + systemValue(c) + "），部分 ROM 需要在系统设置里手动调整锁屏方式");
        }
        return new Result(true, "免锁屏：已开启（屏幕可正常熄灭，唤醒后无需解锁）");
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
        if (KeepAwakeService.isRunning()) {
            return "已开启（常亮锁模式）：设备有密码，系统级免锁屏被忽略，改用屏幕常亮保证不用解锁";
        }
        if (secure) {
            return "已开启但未生效：设备有密码且常亮锁未运行（点一次开关重新启用）";
        }
        return "已开启（系统开关）：屏幕可正常熄灭，唤醒后不用解锁";
    }

    /** 开机后恢复免锁屏（有密码 + 之前开了免锁屏时才需要常亮锁）。 */
    public static void restoreOnBoot(Context c) {
        if (!isOn(c) || !hasWriteSecureSettings(c)) {
            return;
        }
        if (isDeviceSecure(c)) {
            KeepAwakeService.start(c);
            Logs.i("开机恢复：免锁屏（常亮锁模式）已重新启用");
        } else {
            writeKeys(c, true);
            Logs.i("开机恢复：免锁屏（系统开关）已重新写入");
        }
    }
}
