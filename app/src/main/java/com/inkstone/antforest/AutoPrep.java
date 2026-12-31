package com.inkstone.antforest;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 自动准备：把界面上原来要人工做的 ①「开启无障碍服务」、②「授权截图」变成自动完成。
 *
 * ① 无障碍服务：凭 WRITE_SECURE_SETTINGS（adb 授权一次）直接改写
 *    enabled_accessibility_services / accessibility_enabled，系统会立刻绑定服务；
 *    没有这个权限时退回「打开系统设置页」，并给出 adb 命令提示。
 *
 * ② 截图授权：MediaProjection 的确认弹窗是系统 UI，应用无法绕过，
 *    但本应用自己就有无障碍服务可以点它 —— 弹出后自动点「立即开始 / 开始录制 / 允许」。
 *
 * 省电约定：两个步骤都只在"真的要用"的时候执行（点「立即收取」或定时到点）。
 * 启用定时后，平时既不点亮屏幕也不持有 MediaProjection，收取结束就释放。
 */
public final class AutoPrep {

    /** 系统截图授权弹窗的 requestCode（MainActivity / LaunchActivity 共用）。 */
    public static final int REQ_CAPTURE = 1001;

    private static final String CH_PREP = "prep";
    private static final int NOTIF_PREP = 5001;

    /** 无障碍服务组件名（flattenToString 形式）。 */
    public static String accComponent(Context c) {
        return new ComponentName(c, ForestAccessibilityService.class).flattenToString();
    }

    public static boolean accessibilityReady() {
        return ForestAccessibilityService.get() != null;
    }

    public static boolean captureReady() {
        return ScreenCaptureService.isReady();
    }

    /** 是否已经拿到 WRITE_SECURE_SETTINGS（决定 ① 能否全自动）。 */
    public static boolean hasWriteSecureSettings(Context c) {
        try {
            return c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 悬浮窗权限：Android 10 后台拉起界面的合法豁免项，定时任务靠它稳定自动准备。 */
    public static boolean hasOverlay(Context c) {
        try {
            return Settings.canDrawOverlays(c);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void openOverlaySettings(Activity a) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + a.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Throwable t) {
            Logs.i("打开悬浮窗设置失败: " + t);
        }
    }

    public static void openAccessibilitySettings(Context c) {
        try {
            // 没有公开常量，直接用系统 action 字符串（API 26+）
            Intent i = new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS");
            i.putExtra("android.provider.extra.COMPONENT_NAME", accComponent(c));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            } catch (Throwable t2) {
                Logs.i("打开无障碍设置失败: " + t2);
            }
        }
    }

    // ------------------------------------------------------------ ① 无障碍

    /**
     * 步骤①：自动开启自己的无障碍服务。
     * 返回 true 表示服务已经连上（可以直接用）。
     */
    public static boolean ensureAccessibility(Context c) {
        if (accessibilityReady()) {
            Logs.i("[自动准备] ① 无障碍服务已在运行");
            return true;
        }
        if (!hasWriteSecureSettings(c)) {
            Logs.i("[自动准备] ① 缺少 WRITE_SECURE_SETTINGS，无法自动开启（adb 授权一次即可）");
            notifyUser(c, "无障碍服务未开启",
                    "执行一次 adb shell pm grant " + c.getPackageName()
                            + " android.permission.WRITE_SECURE_SETTINGS 之后即可全自动准备");
            return false;
        }
        String comp = accComponent(c);
        try {
            String cur = Settings.Secure.getString(c.getContentResolver(),
                    "enabled_accessibility_services");
            StringBuilder sb = new StringBuilder();
            boolean present = false;
            if (cur != null) {
                for (String s : cur.split(":")) {
                    if (s == null || s.trim().isEmpty()) {
                        continue;
                    }
                    if (s.equalsIgnoreCase(comp)) {
                        present = true;
                    }
                    sb.append(s).append(':');
                }
            }
            if (!present) {
                sb.append(comp).append(':');
            }
            Settings.Secure.putString(c.getContentResolver(),
                    "enabled_accessibility_services", sb.toString());
            Settings.Secure.putInt(c.getContentResolver(), "accessibility_enabled", 1);
            Logs.i("[自动准备] ① 已写入无障碍开关，等待系统绑定服务…");
        } catch (Throwable t) {
            Logs.i("[自动准备] ① 写入无障碍开关失败: " + t);
            return false;
        }
        for (int i = 0; i < 20; i++) {
            if (accessibilityReady()) {
                Logs.i("[自动准备] ① 无障碍服务已自动连接");
                return true;
            }
            sleep(300);
        }
        Logs.i("[自动准备] ① 写入成功但服务未连上（部分 ROM 需要重启无障碍开关）");
        return false;
    }

    // ------------------------------------------------------------ ② 截图授权

    /**
     * 步骤②：弹出系统截图授权并尝试自动确认。
     * 必须在 Activity 里调用（MediaProjection 授权是 startActivityForResult 流程）。
     */
    public static void requestCaptureAuto(final Activity a) {
        if (ScreenCaptureService.isReady()) {
            Logs.i("[自动准备] ② 屏幕采集已就绪");
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) a.getSystemService(
                Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            Logs.i("[自动准备] ② 取不到 MediaProjectionManager");
            return;
        }
        Logs.i("[自动准备] ② 弹出系统截图授权，随后自动点确认");
        try {
            a.startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
        } catch (Throwable t) {
            Logs.i("[自动准备] ② 拉起授权失败: " + t);
            return;
        }
        new Thread(() -> {
            for (int i = 0; i < 24; i++) {
                sleep(500);
                if (ScreenCaptureService.isReady()) {
                    Logs.i("[自动准备] ② 采集已就绪");
                    return;
                }
                if (autoConfirmSystemDialog()) {
                    return;
                }
            }
            Logs.i("[自动准备] ② 未找到弹窗确认按钮（可能需要人工点一下「立即开始」）");
        }, "autoprep-capture").start();
    }

    /** 把系统授权弹窗的结果交给采集服务。返回 true 表示已提交启动。 */
    public static boolean handleCaptureResult(Context c, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            Logs.i("[自动准备] ② 截图授权被拒绝或取消");
            return false;
        }
        try {
            Intent svc = new Intent(c, ScreenCaptureService.class);
            svc.putExtra(ScreenCaptureService.EXTRA_CODE, resultCode);
            svc.putExtra(ScreenCaptureService.EXTRA_DATA, data);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                c.startForegroundService(svc);
            } else {
                c.startService(svc);
            }
            Logs.i("[自动准备] ② 截图授权成功，采集服务启动中");
            return true;
        } catch (Throwable t) {
            Logs.i("[自动准备] ② 启动采集服务失败: " + t);
            return false;
        }
    }

    /**
     * 点掉系统截图授权弹窗（只认系统 UI 的包名，避免误点支付宝页面）。
     *
     * 真机踩坑：弹窗标题是 "Allow 森林收割机 to record/project the screen?"，
     * 早期按关键字包含匹配会先命中这条**标题文本**（不可点），戳到的位置在标题中间，
     * 结果"自动点了"却没生效、采集一直不就绪。现在只认可点击、且文案足够短的按钮。
     */
    private static boolean autoConfirmSystemDialog() {
        ForestAccessibilityService s = ForestAccessibilityService.get();
        if (s == null) {
            return false;
        }
        for (AccessibilityNodeInfo n : s.textNodes()) {
            CharSequence cs = n.getText();
            String text = cs == null ? "" : cs.toString().trim();
            if (text.isEmpty() || text.length() > 16) {
                continue;   // 标题/说明都是长句，直接排除
            }
            if (text.contains("?") || text.contains("？")) {
                continue;
            }
            String pkg = n.getPackageName() == null ? "" : n.getPackageName().toString();
            if (!isSystemUi(pkg)) {
                continue;
            }
            if (!n.isClickable()) {
                continue;   // 只点按钮本体
            }
            String up = text.toUpperCase(java.util.Locale.US);
            if (up.contains("DENY") || up.contains("CANCEL")
                    || up.contains("拒绝") || up.contains("取消")) {
                continue;
            }
            if (!isAllowButton(up)) {
                continue;
            }
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) {
                continue;
            }
            if (s.tap(r.centerX(), r.centerY())) {
                Logs.i("[自动准备] ② 已自动点击系统弹窗按钮「" + text + "」");
                return true;
            }
        }
        return false;
    }

    /** 授权弹窗里的"同意"按钮文案白名单（英文 ROM 是 ALLOW，中文 ROM 是「立即开始」）。 */
    private static boolean isAllowButton(String up) {
        String[] exact = {"ALLOW", "START", "START NOW", "OK", "AGREE", "CONTINUE",
                "立即开始", "开始录制", "开始录屏", "开始", "允许", "确定", "同意"};
        for (String e : exact) {
            if (up.equals(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSystemUi(String pkg) {
        return pkg.contains("systemui")
                || pkg.contains("permissioncontroller")
                || pkg.contains("packageinstaller")
                || pkg.equals("android");
    }

    // ------------------------------------------------------------ 组合流程

    /**
     * 一键自动准备 + 立即收取：① 无障碍（后台完成）→ ② 截图授权（弹窗自动确认）→ 启动引擎。
     * 由 MainActivity / LaunchActivity 调用。
     */
    public static void prepareAndCollect(final Activity a) {
        Prefs.loadIntoConfig(a);
        if (ForestEngine.isRunning()) {
            Logs.i("[自动准备] 任务已在运行，忽略本次请求");
            return;
        }
        Logs.i("[自动准备] 开始自动准备 ① 无障碍 ② 截图");
        new Thread(() -> {
            final boolean acc = ensureAccessibility(a);
            if (!acc) {
                post(() -> openAccessibilitySettings(a));
                return;
            }
            // 上一轮只是暂停了取帧：先复用原录屏会话恢复，不需要重新弹授权
            if (!ScreenCaptureService.isReady() && ScreenCaptureService.hasSession()) {
                ScreenCaptureService.resumeCapture(a);
                sleep(1200);
            }
            a.runOnUiThread(() -> {
                if (ScreenCaptureService.isReady()) {
                    Logs.i("[自动准备] 两步都就绪，直接开始收取");
                    ForestEngine.start(a.getApplicationContext());
                    return;
                }
                requestCaptureAuto(a);
                pollThenStart(a, 0);
            });
        }, "autoprep").start();
    }

    /** 后台版本（定时广播里用）：不弹界面，两步都就绪才启动引擎。 */
    public static void prepareAndStart(final Context c) {
        Prefs.loadIntoConfig(c);
        if (ForestEngine.isRunning()) {
            Logs.i("[自动准备] 任务已在运行");
            return;
        }
        new Thread(() -> {
            boolean acc = ensureAccessibility(c);
            if (!acc) {
                notifyUser(c, "定时收取未执行",
                        "无障碍服务没连上：请执行一次 adb 授权，或在系统设置里开启「森林收割机」");
                return;
            }
            // 上一轮只是暂停了取帧：复用原录屏会话，不需要任何界面
            if (!ScreenCaptureService.isReady() && ScreenCaptureService.hasSession()) {
                ScreenCaptureService.resumeCapture(c);
                sleep(1200);
            }
            if (ScreenCaptureService.isReady()) {
                ForestEngine.start(c);
                Logs.i("[自动准备] 两步都就绪，已在后台启动收取");
                return;
            }
            Logs.i("[自动准备] 录屏会话已丢失（升级/进程被杀后会出现），需要人工重新授权");
            notifyUser(c, "截图授权已失效，请点一下恢复",
                    "录屏会话因升级或进程重启而丢失。点开 App 点「一键自动准备」即可恢复，"
                    + "恢复后下次定时就不需要再操作了。");
        }, "autoprep-bg").start();
    }

    /**
     * 退出程序：停任务 → 停采集 → 关闭自己的无障碍服务，让进程能被系统回收。
     *
     * 之前只有「打开 App 才能停」，应用常驻后台时没有办法真正退出，这里补上；
     * 通知栏也挂了同样的入口（{@link ExitReceiver}）。
     */
    public static void exitProgram(Context c) {
        Logs.i("=== 退出程序：停任务 + 停采集 + 关闭无障碍 ===");
        notifyUser(c, "已退出森林收割机",
                "任务与采集已停止、无障碍已关闭。下次要用时打开 App 点「一键自动准备」即可");
        ForestEngine.stop();
        try {
            ScreenCaptureService.stopCapture(c);
        } catch (Throwable ignored) {
        }
        try {
            String cur = Settings.Secure.getString(c.getContentResolver(),
                    "enabled_accessibility_services");
            String comp = accComponent(c);
            StringBuilder sb = new StringBuilder();
            boolean others = false;
            if (cur != null) {
                for (String s : cur.split(":")) {
                    if (s == null || s.trim().isEmpty()) {
                        continue;
                    }
                    if (s.equalsIgnoreCase(comp)) {
                        continue;
                    }
                    sb.append(s).append(':');
                    others = true;
                }
            }
            Settings.Secure.putString(c.getContentResolver(),
                    "enabled_accessibility_services", others ? sb.toString() : "");
            if (!others) {
                Settings.Secure.putInt(c.getContentResolver(), "accessibility_enabled", 0);
            }
            Logs.i("已从无障碍列表移除本服务（其它无障碍服务保持不动）");
        } catch (Throwable t) {
            Logs.i("关闭无障碍失败: " + t);
        }
    }

    /** 轮询等待采集就绪后启动引擎（定时唤醒界面用）。 */
    public static void pollThenStart(final Activity a, final int tries) {
        if (ScreenCaptureService.isReady()) {
            Logs.i("[自动准备] 采集就绪，开始收取");
            ForestEngine.start(a.getApplicationContext());
            return;
        }
        if (tries >= 24) {
            Logs.i("[自动准备] 等待采集超时（可能需要人工点一下授权弹窗）");
            notifyUser(a, "截图授权未完成",
                    "请在弹窗里点「立即开始」，或打开 App 点「一键自动准备」");
            return;
        }
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                pollThenStart(a, tries + 1);
            }
        }, 700);
    }

    // ------------------------------------------------------------ 工具

    public static void notifyUser(Context c, String title, String text) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CH_PREP, "自动准备提醒", NotificationManager.IMPORTANCE_HIGH);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(c, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(c, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(c)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setChannelId(CH_PREP)
                    .build();
            nm.notify(NOTIF_PREP, n);
        } catch (Throwable t) {
            Logs.i("发通知失败: " + t);
        }
    }

    /** 免锁屏开启时，直接把系统锁屏收起来，让"免锁屏"立刻可见。 */
    public static void dismissKeyguardIfLocked(Activity a) {
        try {
            KeyguardManager km = (KeyguardManager) a.getSystemService(Context.KEYGUARD_SERVICE);
            if (km != null && km.isKeyguardLocked() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                km.requestDismissKeyguard(a, null);
            }
        } catch (Throwable t) {
            Logs.i("收起锁屏失败: " + t);
        }
    }

    private static void post(Runnable r) {
        new Handler(Looper.getMainLooper()).post(r);
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private AutoPrep() {
    }
}
