package com.sgmwstarlight.starrange;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * Reads the OEM energy-center 20 km rolling average and its cumulative net
 * energy counter from the Room database. The database is copied into the app
 * cache before opening so a read-only caller never needs write access to the
 * system app's WAL/SHM files.
 */
final class EnergyCenterReader {
    private static final String TAG = "StarRange";
    private static final String DB_DIR = "/data/data/com.sgmw.lingos.setting/databases/";
    private static final String DB_NAME = "energycenter";
    private static final long TTL = 30000L;
    private static final long HEAL_MS = 60000L;
    private static final double WINDOW_KM = 20.0;
    private static final double[] NONE = {Double.NaN, Double.NaN, Double.NaN};

    private static double cachedRate = Double.NaN, cachedX = Double.NaN, cachedTotal = Double.NaN;
    private static long cachedAt = -TTL;
    private static long lastHeal;

    private EnergyCenterReader() {}

    /** {20 km rolling rate, latest odometer point, cumulative net kWh}. Shared 30 s cache. */
    static synchronized double[] state(Context context) {
        long now = System.currentTimeMillis();
        if (cachedAt < 0 || now - cachedAt >= TTL) {
            cachedAt = now;
            double[] fresh = load(context);
            cachedRate = fresh[0]; cachedX = fresh[1]; cachedTotal = fresh[2];
        }
        return new double[]{cachedRate, cachedX, cachedTotal};
    }

    static double recent20(Context context) { return state(context)[0]; }

    /**
     * OEM cumulative net pack energy in kWh (Point.total_y). Unlike the drive-unit
     * power signal this includes climate and low-voltage loads, so it is the
     * calibrated energy counter used to reconcile BatteryFlow's integral.
     */
    static double cumulativeKwh(Context context) { return state(context)[2]; }

    /**
     * Net kWh consumed between an odometer position and the latest Point, from
     * the already copied database. Used to reconcile accumulated trip energy.
     */
    static synchronized double kwhBetween(Context context, double startX) {
        double[] s = state(context);
        if (!Double.isFinite(startX) || !Double.isFinite(s[1]) || !Double.isFinite(s[2])
                || startX >= s[1]) return Double.NaN;
        File copy = new File(new File(context.getCacheDir(), "energycenter"), DB_NAME);
        if (!copy.exists()) return Double.NaN;
        try {
            SQLiteDatabase db = SQLiteDatabase.openDatabase(copy.getAbsolutePath(),
                    null, SQLiteDatabase.OPEN_READONLY);
            try {
                double base = Double.NaN, baseX = Double.NaN;
                Cursor c = db.rawQuery("SELECT x,total_y FROM Point WHERE x>=? ORDER BY x ASC LIMIT 1",
                        new String[]{Double.toString(startX)});
                if (c.moveToFirst()) { baseX = c.getDouble(0); base = c.getDouble(1); }
                c.close();
                // Outside the retained curve the first row is not our start, and
                // using it would silently bill older driving to this window.
                if (!Double.isFinite(base) || !Double.isFinite(baseX) || baseX - startX > 0.5)
                    return Double.NaN;
                return Math.max(0, s[2] - base);
            } finally {
                db.close();
            }
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    /**
     * Average net kWh/100km across the whole retained OEM curve (first to last
     * point). Used when the retained history is longer than the curve, so the
     * long-term average can still be anchored to the counter.
     */
    static synchronized double availableRate(Context context) {
        double[] s = state(context);
        File copy = new File(new File(context.getCacheDir(), "energycenter"), DB_NAME);
        if (!Double.isFinite(s[1]) || !Double.isFinite(s[2]) || !copy.exists()) return Double.NaN;
        try {
            SQLiteDatabase db = SQLiteDatabase.openDatabase(copy.getAbsolutePath(),
                    null, SQLiteDatabase.OPEN_READONLY);
            try {
                Cursor c = db.rawQuery("SELECT x,total_y FROM Point ORDER BY x ASC LIMIT 1", null);
                double baseX = Double.NaN, base = Double.NaN;
                if (c.moveToFirst()) { baseX = c.getDouble(0); base = c.getDouble(1); }
                c.close();
                double km = s[1] - baseX, kwh = s[2] - base;
                if (!Double.isFinite(km) || !Double.isFinite(kwh) || km < 10 || kwh < 0) return Double.NaN;
                double rate = 100 * kwh / km;
                return rate >= 3 && rate <= 80 ? rate : Double.NaN;
            } finally {
                db.close();
            }
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    /**
     * The system resets the OEM database to 660 system:system on some boots and
     * after Room checkpoints, which locks out this app. Re-open it through the
     * head unit's own root debug service, at most once a minute.
     */
    private static void heal() {
        long now = System.currentTimeMillis();
        if (now - lastHeal < HEAL_MS) return;
        lastHeal = now;
        String problem = AutoGrant.shell("chmod 644 " + DB_DIR + DB_NAME + "*");
        Log.i(TAG, "EnergyCenter permission heal " + (problem == null ? "ok" : problem));
    }

    private static double[] load(Context context) {
        File dir = new File(context.getCacheDir(), "energycenter");
        if (!dir.exists() && !dir.mkdirs()) return NONE;
        File copy = new File(dir, DB_NAME);
        File wal = new File(dir, DB_NAME + "-wal");
        File shm = new File(dir, DB_NAME + "-shm");
        File source = new File(DB_DIR + DB_NAME);
        if (!source.canRead()) heal();
        if (!source.canRead()) return NONE;
        // Drop the previous snapshot first: a stale WAL paired with a newer
        // main file would replay over unrelated pages.
        if (wal.exists() && !wal.delete()) return NONE;
        if (shm.exists() && !shm.delete()) return NONE;
        copyIfPossible(source, copy);
        if (!copy.exists()) return NONE;
        try {
            copyIfPossible(new File(DB_DIR + DB_NAME + "-wal"), wal);
            copyIfPossible(new File(DB_DIR + DB_NAME + "-shm"), shm);
            SQLiteDatabase db = SQLiteDatabase.openDatabase(copy.getAbsolutePath(),
                    null, SQLiteDatabase.OPEN_READONLY);
            try {
                double lastX = Double.NaN, lastTotal = Double.NaN;
                Cursor c = db.rawQuery("SELECT x,total_y FROM Point ORDER BY x DESC LIMIT 1", null);
                if (c.moveToFirst()) {
                    lastX = c.getDouble(0);
                    lastTotal = c.getDouble(1);
                }
                c.close();
                if (!Double.isFinite(lastX) || !Double.isFinite(lastTotal)) return NONE;

                double baseX = Double.NaN, baseTotal = Double.NaN;
                c = db.rawQuery("SELECT x,total_y FROM Point WHERE x>=? ORDER BY x ASC LIMIT 1",
                        new String[]{Double.toString(lastX - WINDOW_KM)});
                if (c.moveToFirst()) {
                    baseX = c.getDouble(0);
                    baseTotal = c.getDouble(1);
                }
                c.close();
                double rate = Double.NaN;
                if (Double.isFinite(baseX) && lastX - baseX >= 1.0) {
                    double kwh = lastTotal - baseTotal;
                    double candidate = kwh / (lastX - baseX) * 100.0;
                    if (kwh >= 0 && candidate >= 3 && candidate <= 80) rate = candidate;
                }
                Log.i(TAG, String.format(Locale.US,
                        "EnergyCenter recent20=%.2f kWh/100km total=%.3f kWh x=%.3f km",
                        rate, lastTotal, lastX));
                return new double[]{rate, lastX, lastTotal};
            } finally {
                db.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "EnergyCenter database unavailable", e);
            return NONE;
        }
    }

    private static void copyIfPossible(File src, File dst) {
        if (!src.exists() || !src.canRead()) return;
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception ignored) {
            // A stale or locked WAL is fine; SQLite can still read the main DB.
        }
    }
}
