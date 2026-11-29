package com.tvcast.receiver;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/** In-memory ring buffer of human readable log lines, mirrored into the TV UI. */
public final class AppLog {

    public interface Listener {
        void onLog(String line);
    }

    private static final int MAX_LINES = 600;
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final SimpleDateFormat TIME = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private AppLog() {
    }

    public static void i(String tag, String msg) {
        append("I", tag, msg);
    }

    public static void w(String tag, String msg) {
        append("W", tag, msg);
    }

    public static void e(String tag, String msg) {
        append("E", tag, msg);
    }

    public static void e(String tag, String msg, Throwable t) {
        append("E", tag, msg + (t == null ? "" : " :: " + t.getClass().getSimpleName() + ": " + t.getMessage()));
    }

    private static void append(String level, String tag, String msg) {
        String line;
        synchronized (LINES) {
            line = TIME.format(new Date()) + " " + level + "/" + tag + "  " + msg;
            LINES.addLast(line);
            while (LINES.size() > MAX_LINES) {
                LINES.removeFirst();
            }
        }
        for (Listener l : LISTENERS) {
            try {
                l.onLog(line);
            } catch (Throwable ignored) {
                // a broken UI listener must never break the network threads
            }
        }
    }

    public static String dump() {
        StringBuilder sb = new StringBuilder();
        synchronized (LINES) {
            for (String s : LINES) {
                sb.append(s).append('\n');
            }
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (LINES) {
            LINES.clear();
        }
    }

    public static void addListener(Listener l) {
        LISTENERS.addIfAbsent(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }
}
