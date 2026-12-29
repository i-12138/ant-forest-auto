package com.inkstone.antforest;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * 「假常亮」的两条路，严格区分：
 *
 * A) 真·面板断电但系统认为屏幕亮着
 *    第三方唯一入口是 {@link PowerManager#PROXIMITY_SCREEN_OFF_WAKE_LOCK}（通话贴脸熄屏那套）。
 *    它让 DisplayPowerController 把面板关掉，而 mWakefulness 仍是 Awake、不会上锁。
 *    能否用完全取决于 ROM 是否放行（近年被收紧），所以这里做成可实测的实验入口。
 *
 * B) 不碰系统私有行为：亮度压到最低 + 常亮锁
 *    系统照常认为屏幕亮着（不上锁），面板仍在但背光/像素几乎不发光，
 *    再用距离传感器「手离开」作为唤醒信号把亮度恢复。省电收益大、零风险。
 */
public final class FakeScreen {

    private static final String PROX_TAG = "antforest:fakeoff";
    /** 压暗时用的亮度值：0 会被部分 ROM 夹到最小值，这里直接用 0 交给系统夹。 */
    private static final int DIM_LEVEL = 0;

    private static SensorManager sensorManager;
    private static SensorEventListener proximityListener;
    private static android.os.PowerManager.WakeLock proximityLock;

    private FakeScreen() {
    }

    // ---------------------------------------------------------------- 亮度

    public static boolean canWriteSettings(Context c) {
        try {
            return Settings.System.canWrite(c);
        } catch (Throwable t) {
            return false;
        }
    }

    public static int currentBrightness(Context c) {
        try {
            return Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 把屏幕压到最暗（记住原亮度）。返回是否成功。 */
    public static boolean dim(Context c) {
        if (!canWriteSettings(c)) {
            Logs.i("[假常亮] 压暗失败：没有 WRITE_SETTINGS（adb: appops set "
                    + c.getPackageName() + " WRITE_SETTINGS allow）");
            return false;
        }
        int now = currentBrightness(c);
        if (now < 0) {
            return false;
        }
        if (!Prefs.hasDimBackup(c)) {
            Prefs.setDimBackup(c, now);
        }
        try {
            Settings.System.putInt(c.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            boolean ok = Settings.System.putInt(c.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, DIM_LEVEL);
            Logs.i("[假常亮] 屏幕压暗 " + now + " → " + DIM_LEVEL + "，结果=" + ok);
            return ok;
        } catch (Throwable t) {
            Logs.i("[假常亮] 压暗异常: " + t);
            return false;
        }
    }

    /** 恢复压暗前的亮度。 */
    public static boolean restore(Context c) {
        if (!Prefs.hasDimBackup(c)) {
            return false;
        }
        int before = Prefs.dimBackup(c);
        Prefs.clearDimBackup(c);
        if (!canWriteSettings(c)) {
            return false;
        }
        try {
            boolean ok = Settings.System.putInt(c.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, before);
            Logs.i("[假常亮] 亮度恢复 → " + before + "，结果=" + ok);
            return ok;
        } catch (Throwable t) {
            Logs.i("[假常亮] 恢复亮度异常: " + t);
            return false;
        }
    }

    // ---------------------------------------------------------------- 距离传感器

    /**
     * 监听距离传感器：手/口袋离开时回调（相当于"有人要用了"），用来把屏幕点亮到正常亮度。
     */
    public static void startProximityWatch(Context c, final Runnable onFar) {
        if (proximityListener != null) {
            return;
        }
        try {
            sensorManager = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
            if (sensorManager == null) {
                return;
            }
            Sensor prox = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
            if (prox == null) {
                Logs.i("[假常亮] 没有距离传感器，只能用按键/解锁唤醒");
                return;
            }
            proximityListener = new SensorEventListener() {
                private boolean wasNear;

                @Override
                public void onSensorChanged(SensorEvent event) {
                    float v = event.values.length > 0 ? event.values[0] : -1;
                    float max = event.sensor.getMaximumRange();
                    boolean near = v >= 0 && v < max;
                    Logs.i("[假常亮] 距离传感器 " + v + " → " + (near ? "靠近" : "离开"));
                    if (wasNear && !near && onFar != null) {
                        onFar.run();
                    }
                    wasNear = near;
                }

                @Override
                public void onAccuracyChanged(Sensor sensor, int accuracy) {
                }
            };
            sensorManager.registerListener(proximityListener, prox,
                    SensorManager.SENSOR_DELAY_NORMAL);
            Logs.i("[假常亮] 已监听距离传感器");
        } catch (Throwable t) {
            Logs.i("[假常亮] 监听距离传感器失败: " + t);
        }
    }

    public static void stopProximityWatch() {
        try {
            if (sensorManager != null && proximityListener != null) {
                sensorManager.unregisterListener(proximityListener);
            }
        } catch (Throwable ignored) {
        }
        proximityListener = null;
        sensorManager = null;
    }

    // ---------------------------------------------------------------- A 路实验

    /**
     * 实验：申请 PROXIMITY_SCREEN_OFF_WAKE_LOCK，看面板是否真的被关掉
     * （判定方法：dumpsys power 里 Display Power state=OFF / mScreenState=OFF，而 mWakefulness=Awake）。
     */
    public static String experimentProximity(Context c, long holdMs) {
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        if (pm == null) {
            return "拿不到 PowerManager";
        }
        boolean supported;
        try {
            supported = pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK);
        } catch (Throwable t) {
            supported = false;
        }
        Logs.i("[实验] 系统声明支持 PROXIMITY_SCREEN_OFF = " + supported);
        if (!supported) {
            return "系统不支持 PROXIMITY_SCREEN_OFF";
        }
        releaseProximity();
        try {
            proximityLock = pm.newWakeLock(
                    PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, PROX_TAG);
            proximityLock.acquire(holdMs);
            Logs.i("[实验] 已获取 proximity 熄屏锁 " + holdMs + "ms（标签 " + PROX_TAG + "）");
            new Handler(Looper.getMainLooper()).postDelayed(FakeScreen::releaseProximity,
                    holdMs + 500);
            return "已获取（保持 " + holdMs / 1000 + "s）";
        } catch (Throwable t) {
            Logs.i("[实验] 获取 proximity 锁失败: " + t);
            return "获取失败: " + t;
        }
    }

    public static void releaseProximity() {
        try {
            if (proximityLock != null && proximityLock.isHeld()) {
                proximityLock.release();
                Logs.i("[实验] 已释放 proximity 熄屏锁");
            }
        } catch (Throwable t) {
            Logs.i("[实验] 释放 proximity 锁异常: " + t);
        }
        proximityLock = null;
    }
}
