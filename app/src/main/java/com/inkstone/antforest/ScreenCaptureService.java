package com.inkstone.antforest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.nio.ByteBuffer;

/**
 * 用 MediaProjection 取屏幕帧（Android 10 没有无障碍截图 API）。
 * 前台服务常驻，帧缓存在内存里，Engine 按需 grab()。
 *
 * 省电：任务结束只"暂停"取帧（释放 VirtualDisplay / ImageReader / 采集线程），
 * 保留 MediaProjection 会话，下次到点 resumeCapture 即可，不需要再弹授权。
 */
public class ScreenCaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";

    private static final String CHANNEL_ID = "capture";
    private static final int NOTIF_ID = 1001;
    /** 默认取帧节流：最少间隔 ms（≈5 帧/秒，够识别用，明显降低 CPU/内存带宽占用）。 */
    private static final long DEFAULT_FRAME_GAP_MS = 200;
    /** 当前取帧节流间隔（能量雨小游戏期间临时调小到 ~60ms，跑完恢复 200ms）。 */
    private static volatile long frameGapMs = DEFAULT_FRAME_GAP_MS;

    /** 动态调整取帧节流间隔（毫秒，限制在 30~1000）。 */
    public static void setFrameGap(long ms) {
        frameGapMs = Math.max(30L, Math.min(1000L, ms));
    }

    public static long frameGap() {
        return frameGapMs;
    }

    private static volatile ScreenCaptureService instance;

    public static boolean isReady() {
        return instance != null && instance.cached != null;
    }

    public static boolean isRunning() {
        return instance != null;
    }

    /** 是否还持有 MediaProjection 会话（暂停取帧时依然保留，重新取帧不需要再授权）。 */
    public static boolean hasSession() {
        return instance != null && instance.projection != null;
    }

    /** 省电：暂停取帧，但保留 MediaProjection 会话（释放 VirtualDisplay + ImageReader + 采集线程）。 */
    public static void pauseCapture(Context c) {
        ScreenCaptureService s = instance;
        if (s == null) {
            return;
        }
        try {
            s.releaseDisplay();
            s.refreshNotification();
            Logs.i("省电：已暂停取帧（录屏会话保留，下次到点免授权）");
        } catch (Throwable t) {
            Logs.i("暂停取帧失败: " + t);
        }
    }

    /** 恢复取帧：复用已有会话重建 VirtualDisplay，不弹授权界面。 */
    public static boolean resumeCapture(Context c) {
        ScreenCaptureService s = instance;
        if (s == null) {
            Logs.i("采集服务已退出，无法复用会话（需要重新授权）");
            return false;
        }
        if (s.projection == null) {
            return false;
        }
        try {
            if (s.virtualDisplay == null) {
                s.startCapture();
                s.refreshNotification();
                Logs.i("已恢复取帧（复用原录屏会话）");
            }
            return true;
        } catch (Throwable t) {
            Logs.i("恢复取帧失败: " + t);
            return false;
        }
    }

    /** 彻底释放 MediaProjection + 服务（「退出程序」用）。 */
    public static void stopCapture(Context c) {
        if (c == null) {
            return;
        }
        try {
            Logs.i("释放屏幕采集（会话一并结束）");
            c.stopService(new Intent(c, ScreenCaptureService.class));
        } catch (Throwable t) {
            Logs.i("释放屏幕采集失败: " + t);
        }
    }

    public static Bitmap grab() {
        ScreenCaptureService s = instance;
        return s == null ? null : s.copyCached();
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;
    private HandlerThread thread;
    private Handler handler;
    /** 保护 cached 的读写与回收，避免跨线程 use-after-free（曾导致 native 崩溃）。 */
    private final Object lock = new Object();
    private volatile Bitmap cached;
    private volatile long lastCapture;
    private int width;
    private int height;
    private int density;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Logs.attach(getApplicationContext());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();
        if (intent == null) {
            return START_NOT_STICKY;
        }
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        int code = intent.getIntExtra(EXTRA_CODE, 0);
        if (data != null) {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            MediaProjection fresh = null;
            try {
                fresh = mpm.getMediaProjection(code, data);
            } catch (Throwable t) {
                Logs.i("获取 MediaProjection 失败: " + t);
            }
            if (fresh != null) {
                if (projection != null) {
                    // 之前还有一份旧会话（暂停中或已失效）：先彻底释放，避免复用失效会话导致"授权成功却没帧"
                    Logs.i("收到新的截图授权：先释放旧会话再重建");
                    releaseDisplay();
                    try {
                        projection.stop();
                    } catch (Throwable ignored) {
                    }
                    projection = null;
                }
                projection = fresh;
                startCapture();
                refreshNotification();
            }
            return START_STICKY;
        }
        // 服务被系统重建（intent==null）：没有会话，直接退出更省资源
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "屏幕采集", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private Notification buildNotification() {
        // 通知栏直接给出「停止任务 / 退出程序」两个入口，应用在后台时也能停
        android.app.PendingIntent stop = android.app.PendingIntent.getBroadcast(this, 11,
                new Intent(this, ExitReceiver.class).setAction(ExitReceiver.ACTION_STOP),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        android.app.PendingIntent exit = android.app.PendingIntent.getBroadcast(this, 12,
                new Intent(this, ExitReceiver.class).setAction(ExitReceiver.ACTION_EXIT),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this)
                .setContentTitle("森林收割机运行中")
                .setContentText(hasSession() && virtualDisplay == null
                        ? "取帧已暂停（会话保留），到点自动恢复"
                        : "正在采集屏幕以识别能量球")
                .setSmallIcon(R.drawable.ic_stat_off)
                .setOngoing(true)
                .setChannelId(CHANNEL_ID);
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "停止任务", stop).build());
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_delete),
                "退出程序", exit).build());
        return b.build();
    }

    /** 刷新通知文案（暂停/恢复取帧后调用）。 */
    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification());
            }
        } catch (Throwable t) {
            Logs.i("刷新通知失败: " + t);
        }
    }

    private void startCapture() {
        if (projection == null) {
            return;
        }
        // 清理可能残留的旧 VirtualDisplay / 采集线程，避免重复创建导致线程与内存泄漏
        releaseDisplay();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        width = dm.widthPixels;
        height = dm.heightPixels;
        density = dm.densityDpi;

        HandlerThread t = new HandlerThread("screen-capture");
        t.start();
        thread = t;
        handler = new Handler(t.getLooper());

        ImageReader r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4);
        reader = r;
        r.setOnImageAvailableListener(ir -> {
            Image img = null;
            try {
                img = ir.acquireLatestImage();
                if (img == null) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastCapture < frameGapMs) {
                    return;
                }
                lastCapture = now;
                Bitmap bmp = toBitmap(img);
                if (bmp != null) {
                    Bitmap old;
                    // 与 grab() 用同一把锁交换，避免"主线程正在 copy、采集线程已 recycle"的 use-after-free
                    synchronized (lock) {
                        old = cached;
                        cached = bmp;
                    }
                    if (old != null && !old.isRecycled()) {
                        try {
                            old.recycle();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable e) {
                Logs.i("取帧失败: " + e);
            } finally {
                if (img != null) {
                    img.close();
                }
            }
        }, handler);

        try {
            virtualDisplay = projection.createVirtualDisplay(
                    "ant-forest-capture", width, height, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    r.getSurface(), null, handler);
            Logs.i("屏幕采集已启动 " + width + "x" + height);
        } catch (Throwable e) {
            Logs.i("创建虚拟屏幕失败: " + e);
        }
    }

    private Bitmap toBitmap(Image img) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadding = rowStride - pixelStride * width;
        int bmpWidth = width + rowPadding / Math.max(1, pixelStride);
        Bitmap bmp = Bitmap.createBitmap(bmpWidth, height, Bitmap.Config.ARGB_8888);
        buffer.rewind();
        bmp.copyPixelsFromBuffer(buffer);
        if (bmpWidth != width) {
            Bitmap cropped = Bitmap.createBitmap(bmp, 0, 0, width, height);
            bmp.recycle();
            return cropped;
        }
        return bmp;
    }

    private Bitmap copyCached() {
        synchronized (lock) {
            Bitmap c = cached;
            if (c == null || c.isRecycled()) {
                return null;
            }
            try {
                return c.copy(Bitmap.Config.ARGB_8888, false);
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** 只释放 VirtualDisplay + ImageReader + 采集线程，保留 MediaProjection 会话（供 pause/resume 用）。 */
    private void releaseDisplay() {
        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
        } catch (Throwable t) {
            Logs.i("释放虚拟屏幕失败: " + t);
        }
        ImageReader r = reader;
        reader = null;
        if (r != null) {
            try {
                r.close();
            } catch (Throwable ignored) {
            }
        }
        HandlerThread t = thread;
        thread = null;
        handler = null;
        if (t != null) {
            try {
                t.quitSafely();
            } catch (Throwable ignored) {
            }
        }
        Bitmap c;
        synchronized (lock) {
            c = cached;
            cached = null;
        }
        if (c != null && !c.isRecycled()) {
            try {
                c.recycle();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public void onDestroy() {
        instance = null;
        releaseDisplay();
        try {
            if (projection != null) {
                projection.stop();
                projection = null;
            }
        } catch (Throwable ignored) {
        }
        Logs.i("屏幕采集已停止");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
