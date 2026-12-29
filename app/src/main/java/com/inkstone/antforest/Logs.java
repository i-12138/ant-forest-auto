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

    private Logs() {
    }

    public static void i(String msg) {
        String line = FMT.format(new Date()) + "  " + msg;
        Log.i("AntForest", msg);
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
