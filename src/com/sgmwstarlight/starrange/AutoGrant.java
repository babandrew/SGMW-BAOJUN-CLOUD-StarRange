package com.sgmwstarlight.starrange;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.TimeUnit;

/**
 * Sends shell commands to the head unit's own debugging service (adbd) for the
 * one-tap system setup in {@link SelfInstall}. Only the fixed command list in
 * SelfInstall is ever sent; nothing else runs there.
 *
 * An open port 5557 is used as it is and never changed. Head units leave the factory
 * with it closed; then adbd is asked to listen on an abstract local socket, which only
 * programs on the head unit can reach, and that is undone as soon as the command has
 * finished. A local socket another app already opened is shared, not replaced.
 * The network port is not opened: adbd asks for no key and runs as root.
 */
final class AutoGrant {
    private static final String TAG = "StarRange";
    private static final int PORT = 5557, READ_MS = 10000, START_MS = 10000;
    private static final String LISTEN = "service.adb.listen_addrs", SOCKET = "starrange-adb",
            LOCAL_ONLY = "localabstract:" + SOCKET;
    // How long another app's socket may take to answer before it counts as dead.
    private static final int SHARED_MS = 4000;
    private static final int MIN_SDK = 31; // adbd reads LISTEN from Android 12

    private AutoGrant() {}

    /** Output of the last command sent through the debug service. */
    private static String lastOutput;

    /**
     * Send one shell command through the head unit's root debug service.
     * Returns null on success, else the reason in the user's language. Blocking.
     * Package-private so SelfInstall can reuse the very same channel.
     */
    static synchronized String shell(String command) {
        lastOutput = null;
        String problem = null;
        try {
            if (!tcp(command) && !shared(command)) {
                problem = startListening();
                if (problem == null && !local(SOCKET, command)) problem = "车机的调试服务没有响应";
            }
        } catch (IOException e) {
            problem = e.getMessage() == null || e instanceof java.io.EOFException
                    || e instanceof java.net.SocketTimeoutException ? "与车机调试服务的连接中断" : e.getMessage();
            Log.w(TAG, "Debug service command failed", e);
        } finally {
            cleanUp(); // only ever undoes our own setting
        }
        return problem;
    }

    static String output() { return lastOutput == null ? "" : lastOutput; }

    /** Closes a local socket left open when the app was stopped halfway. */
    static synchronized void cleanUp() {
        if (!LOCAL_ONLY.equals(getprop(LISTEN))) return;
        Log.i(TAG, "Local debugging socket closed=" + (setprop(LISTEN, "") && setprop("ctl.restart", "adbd")));
    }

    /**
     * StarDash, MusicDock and others use the same setting. While one of them has a local
     * socket open, use that one: replacing the setting would cut off its command. It is
     * not closed here either. Its owner may close it at any moment, so try again.
     */
    private static boolean shared(String command) {
        long end = SystemClock.elapsedRealtime() + SHARED_MS;
        while (true) {
            java.util.List<String> names = AdbShell.localNames(getprop(LISTEN));
            if (names.isEmpty()) return false;
            for (String name : names) {
                try {
                    if (local(name, command)) return true;
                } catch (IOException cutOff) {
                    Log.i(TAG, "Local debugging socket " + name + " closed early");
                }
            }
            if (SystemClock.elapsedRealtime() >= end) return false;
            SystemClock.sleep(300);
        }
    }

    private static String startListening() {
        if (Build.VERSION.SDK_INT < MIN_SDK) return "车机的调试服务未打开，此系统版本不支持自动打开";
        if (!setprop(LISTEN, LOCAL_ONLY) || !setprop("ctl.restart", "adbd"))
            return "车机的调试服务未打开，系统不允许应用自动打开";
        long end = SystemClock.elapsedRealtime() + START_MS;
        while (SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(200);
            try (LocalSocket probe = new LocalSocket()) {
                probe.connect(new LocalSocketAddress(SOCKET));
                return null;
            } catch (IOException notYet) { /* adbd is still starting. */ }
        }
        return "车机的调试服务打开后没有响应";
    }

    /** False when nothing listens there. A failure after connecting is thrown. */
    private static boolean tcp(String command) throws IOException {
        try (Socket s = new Socket()) {
            try {
                s.connect(new InetSocketAddress("127.0.0.1", PORT), 2000);
            } catch (IOException closed) {
                return false;
            }
            s.setSoTimeout(READ_MS);
            log("port " + PORT, AdbShell.run(s.getInputStream(), s.getOutputStream(), command));
            return true;
        }
    }

    private static boolean local(String name, String command) throws IOException {
        try (LocalSocket s = new LocalSocket()) {
            try {
                s.connect(new LocalSocketAddress(name));
            } catch (IOException closed) {
                return false;
            }
            s.setSoTimeout(READ_MS);
            log(name, AdbShell.run(s.getInputStream(), s.getOutputStream(), command));
            return true;
        }
    }

    private static void log(String via, String output) {
        lastOutput = output;
        Log.i(TAG, "Command sent through " + via + (output.isEmpty() ? "" : ": " + output));
    }

    private static boolean setprop(String key, String value) {
        try {
            Process p = new ProcessBuilder("setprop", key, value).redirectErrorStream(true).start();
            if (p.waitFor(5, TimeUnit.SECONDS)) return p.exitValue() == 0;
            p.destroy();
        } catch (IOException e) {
            Log.w(TAG, "setprop " + key + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    private static String getprop(String key) {
        try {
            Object value = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, key);
            return value == null ? "" : value.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "";
        }
    }
}
