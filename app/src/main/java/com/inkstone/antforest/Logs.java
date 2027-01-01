package com.inkstone.antforest;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 极简日志：同时写 logcat（tag=AntForest）、内存环形缓冲和界面回调。 */
public final class Logs {

    public interface Sink {
        void onLog(String line);
    }

    private static final int MAX = 400;
    private static final List<String> LINES = new ArrayList<>();
    private static final List<Sink> SINKS = new ArrayList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final SimpleDateFormat FMT_FILE = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    /**
     * 落盘日志（files/run_log.txt，上限 ~64KB，超了从头重写）：
     * 用于事后排查"夜里定时没触发"这类只能复现一次的问题 —— logcat 缓冲几小时就被冲掉了，
     * 进程被杀后内存环形日志也没了，只有文件还在。用 `run-as` 即可取出。
     */
    private static volatile android.content.Context APP;
    private static final Object FILE_LOCK = new Object();
    private static final long MAX_FILE = 64 * 1024L;

    private Logs() {
    }

    public static void attach(android.content.Context c) {
        if (APP == null && c != null) {
            try {
                APP = c.getApplicationContext();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeFile(String line) {
        android.content.Context c = APP;
        if (c == null) {
            return;
        }
        synchronized (FILE_LOCK) {
            try {
                java.io.File f = new java.io.File(c.getFilesDir(), "run_log.txt");
                if (f.length() > MAX_FILE) {
                    // 太长：清掉重写（保留最新这次运行）
                    java.io.FileOutputStream cut = new java.io.FileOutputStream(f, false);
                    cut.write(("==== 日志已截断（保留最新） " + FMT_FILE.format(new Date()) + " ====\n").getBytes("UTF-8"));
                    cut.close();
                }
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f, true);
                fos.write((FMT_FILE.format(new Date()) + "  " + line + "\n").getBytes("UTF-8"));
                fos.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void i(String msg) {
        String line = FMT.format(new Date()) + "  " + msg;
        Log.i("AntForest", msg);
        writeFile(msg);
        synchronized (LINES) {
            LINES.add(line);
            while (LINES.size() > MAX) {
                LINES.remove(0);
            }
            for (Sink s : new ArrayList<>(SINKS)) {
                try {
                    s.onLog(line);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void addSink(Sink s) {
        synchronized (LINES) {
            SINKS.add(s);
        }
    }

    public static void removeSink(Sink s) {
        synchronized (LINES) {
            SINKS.remove(s);
        }
    }

    public static List<String> snapshot() {
        synchronized (LINES) {
            return new ArrayList<>(LINES);
        }
    }
}
