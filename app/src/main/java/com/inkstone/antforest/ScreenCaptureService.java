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
 */
public class ScreenCaptureService extends Service {

    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";

    private static final String CHANNEL_ID = "capture";
    private static final int NOTIF_ID = 1001;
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

    /**
     * 省电：**暂停**取帧，但保留 MediaProjection 会话（只释放 VirtualDisplay + ImageReader）。
     *
     * 为什么不像以前那样直接 stopService：销毁服务会把录屏会话一起放掉，
     * 下次定时到点就必须弹出系统授权界面才能重新取帧，而后台又拉不起界面
     * （真机 00:13 就是这么失败的）。保留会话后到点只需 resume，全程不需要任何界面。
     */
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

    /**
     * 彻底释放 MediaProjection + 服务（「退出程序」用）。
     * 日常省电请用 {@link #pauseCapture(Context)}，不要用这个。
     */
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
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();
        if (intent == null) {
            return START_NOT_STICKY;
        }
        Intent data = intent.getParcelableExtra(EXTRA_DATA);
        int code = intent.getIntExtra(EXTRA_CODE, 0);
        if (data != null && projection == null) {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            try {
                projection = mpm.getMediaProjection(code, data);
            } catch (Throwable t) {
                Logs.i("获取 MediaProjection 失败: " + t);
                return START_NOT_STICKY;
            }
            if (projection != null) {
                startCapture();
            }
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
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        width = dm.widthPixels;
        height = dm.heightPixels;
        density = dm.densityDpi;

        thread = new HandlerThread("screen-capture");
        thread.start();
        handler = new Handler(thread.getLooper());

        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4);
        reader.setOnImageAvailableListener(r -> {
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastCapture < 120) {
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
            } catch (Throwable t) {
                Logs.i("取帧失败: " + t);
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
                    reader.getSurface(), null, handler);
            Logs.i("屏幕采集已启动 " + width + "x" + height);
        } catch (Throwable t) {
            Logs.i("创建虚拟屏幕失败: " + t);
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

    /** 只释放 VirtualDisplay + ImageReader，保留 MediaProjection 会话（供 pause/resume 用）。 */
    private void releaseDisplay() {
        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            if (reader != null) {
                reader.setSurface(null);
                reader.close();
                reader = null;
            }
        } catch (Throwable t) {
            Logs.i("释放虚拟屏幕失败: " + t);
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
            if (thread != null) {
                thread.quitSafely();
                thread = null;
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
