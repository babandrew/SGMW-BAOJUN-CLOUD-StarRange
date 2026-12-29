package com.sgmwstarlight.starrange;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/**
 * One-tap system setup for Baojun Yunduo (Android 9).
 *
 * A normal install cannot read CAR_VENDOR_EXTENSION: it is signature|privileged.
 * The head unit already runs adbd as root on 127.0.0.1:5557 (the same channel
 * AutoGrant uses for appops). On first launch this class copies its own APK into
 * /system/priv-app/, drops a dedicated privapp-permissions XML next to the OEM
 * one (SystemConfig reads every *.xml in that directory, so the original file is
 * never touched), opens the energy-center DB for reading and reboots once.
 *
 * Only offered on API <= 28 and only while the privileged permission is missing,
 * so Android 13 Wuling Starlight behaves exactly as upstream.
 */
final class SelfInstall {
    private static final String TAG = "StarRange";
    private static final String PERM = "android.car.permission.CAR_VENDOR_EXTENSION";
    private static final String DEST = "/system/priv-app/StarRange/StarRange.apk";
    private static final String XML = "/system/etc/permissions/privapp-permissions-starrange.xml";
    private static boolean offering;

    private SelfInstall() {}

    static boolean ready(Context c) {
        return c.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
    }

    /** True when the setup dialog is shown (so the caller skips its own sheet). */
    static boolean maybeOffer(Activity a) {
        if (offering || ready(a)) return false;
        if (Build.VERSION.SDK_INT > 28) return false;
        offering = true;
        new AlertDialog.Builder(a)
                .setTitle("云朵车机适配")
                .setMessage("首次安装需要一次系统授权。\n\n"
                        + "应用会通过车机自带的调试服务（127.0.0.1:5557，以 root 运行）"
                        + "把自己安装为系统应用、放行车辆数据权限，并重启一次。"
                        + "重启后续航、能耗与近期电耗即可正常读取。\n\n"
                        + "前提：车机已开启无线 ADB，端口 5557。")
                .setPositiveButton("一键完成适配", (d, w) -> run(a))
                .setNegativeButton("稍后", null)
                .setOnDismissListener(d -> offering = false)
                .show();
        return true;
    }

    /** Command list, kept short enough for one adb OPEN packet each. */
    static List<String> commands(Context c) {
        String src = c.getApplicationInfo().sourceDir;
        List<String> l = new ArrayList<>();
        l.add("id");
        l.add("mount -o remount,rw /");
        l.add("mkdir -p /system/priv-app/StarRange");
        l.add("cp " + src + " " + DEST);
        l.add("chmod 755 /system/priv-app/StarRange");
        l.add("chmod 644 " + DEST);
        l.add("printf '%s\\n' " + xmlArgs() + " > " + XML);
        l.add("chmod 644 " + XML);
        l.add("chmod 755 /data/data/com.sgmw.lingos.setting /data/data/com.sgmw.lingos.setting/databases");
        l.add("chmod 644 /data/data/com.sgmw.lingos.setting/databases/energycenter*");
        l.add("echo SELF_INSTALL_OK");
        l.add("reboot");
        return l;
    }

    private static String xmlArgs() {
        String[] lines = {
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>",
            "<permissions>",
            "    <privapp-permissions package=\"com.sgmwstarlight.starrange\">",
            "        <permission name=\"android.car.permission.CAR_VENDOR_EXTENSION\"/>",
            "        <permission name=\"android.car.permission.CAR_MILEAGE\"/>",
            "        <permission name=\"android.car.permission.CAR_DYNAMICS_STATE\"/>",
            "    </privapp-permissions>",
            "</permissions>"
        };
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() > 0) sb.append(' ');
            sb.append('\'').append(line).append('\'');
        }
        return sb.toString();
    }

    /** Null on success, else a message for the user. Blocking, call off the UI thread. */
    static String execute(List<String> cmds) {
        for (int i = 0; i < cmds.size(); i++) {
            String cmd = cmds.get(i);
            boolean last = i == cmds.size() - 1;
            String problem = AutoGrant.shell(cmd);
            if (last) return null; // reboot closes the socket, an IOException here is expected
            if (problem != null) return problem;
            String out = AutoGrant.output();
            if (cmd.equals("id") && !out.contains("uid=0"))
                return "车机调试服务未以 root 运行，无法写入系统分区";
            if (cmd.contains("SELF_INSTALL_OK") && !out.contains("SELF_INSTALL_OK"))
                return "系统授权命令执行失败，请用电脑运行一键安装脚本";
            Log.i(TAG, "SelfInstall [" + i + "] " + cmd + " -> " + out.replace('\n', ' '));
        }
        return null;
    }

    private static void run(Activity a) {
        Context app = a.getApplicationContext();
        AlertDialog wait = new AlertDialog.Builder(a)
                .setTitle("正在完成车机适配")
                .setMessage("正在写入系统分区，稍后车机会自动重启。请勿断电。")
                .setCancelable(false)
                .show();
        new Thread(() -> {
            String problem = execute(commands(app));
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                try { wait.dismiss(); } catch (RuntimeException ignored) {}
                if (problem == null) {
                    Toast.makeText(a, "适配完成，车机即将重启", Toast.LENGTH_LONG).show();
                    a.finish();
                } else {
                    Toast.makeText(a, "未能自动适配：" + problem, Toast.LENGTH_LONG).show();
                }
            });
        }, "SelfInstall").start();
    }
}
