package com.sgmwstarlight.starrange;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.Locale;

/** Background sampler and statistics engine. Reads the vehicle, persists state, no UI. */
public final class RangeService extends Service {
    private static final String TAG = "StarRange";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("RangeSampler");
    private final VehicleReader car = new VehicleReader();
    private Handler worker;
    private TripStore store;
    private TripLog trips;
    private RangeModel model;
    private Journey journey;
    private PowerManager power;
    private volatile boolean stopped;
    private boolean driveSampling;
    private double sessionRecovered;
    private long saved, goodAt, nextSample;
    private double lastCalibrationX = Double.NaN;
    private volatile String diagnostics = "waiting for vehicle";
    static volatile Reading latest = Reading.MISSING;
    // Copied for the open app window only.
    static volatile Journey.Snapshot journeys;
    static volatile boolean watched;
    private static final String CHANNEL = "range";

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "里程记录", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, CHANNEL).setContentTitle("里程记录")
                .setContentText("正在本机统计电耗和里程").setSmallIcon(R.drawable.ic_range)
                .setOngoing(true).setShowWhen(false).setOnlyAlertOnce(true).build();
        startForeground(27, n);
        power = getSystemService(PowerManager.class);
        thread.start();
        worker = new Handler(thread.getLooper());
        store = new TripStore(this);
        trips = new TripLog(getFilesDir());
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_DATE_CHANGED);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_SHUTDOWN);
        registerReceiver(screen, f);
        worker.post(() -> {
            model = store.load();
            journey = store.loadJourney();
            AutoGrant.cleanUp();
            car.connect(this, worker);
            tick.run();
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private void sample() {
        car.connect(this, worker);
        Sample s = car.sample();
        driveSampling = s.gear > 0 && s.gear != 10;
        double[] ec = EnergyCenterReader.state(this);
        double oemX = ec[1], oemKwh = ec[2];
        // Yunduo's VEC_CURRENT_POWER only covers the drive unit and under-reports
        // pack use by ~45%. The OEM energy-center cumulative counter includes
        // climate and low-voltage loads; BatteryFlow reconciles its integral
        // against this meter on every sample.
        if (Double.isFinite(oemKwh)) { s.discharge = oemKwh; s.recovery = 0; }
        long uptime = SystemClock.elapsedRealtime();
        if (model.accept(s)) {
            goodAt = uptime;
            if (Double.isFinite(model.flow.recovered)) sessionRecovered += model.flow.recovered;
            try {
                trips.record(s, model);
            } catch (RuntimeException e) {
                Log.w(TAG, "Trip log row skipped", e);
            }
            try {
                journey.power(Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, 1),
                        SystemClock.elapsedRealtime() - SystemClock.uptimeMillis());
                journey.record(s, model);
            } catch (RuntimeException e) {
                Log.w(TAG, "Trip statistics skipped", e);
            }
            // Once per new energy-curve point, reconcile the accumulated span
            // energy with the OEM cumulative counter (also heals old low readings).
            if (Double.isFinite(oemX) && oemX != lastCalibrationX) {
                lastCalibrationX = oemX;
                try {
                    double odo = model.lastOdo;
                    journey.calibrate(EnergyCenterReader.kwhBetween(this, odo - journey.since.km),
                            EnergyCenterReader.kwhBetween(this, odo - journey.trip.km));
                    // "Energy used this month" must be the same OEM counter
                    // difference over exactly the kilometres counted in the
                    // month card, not a mix of drive power, regen and parked loads.
                    double monthKwh = EnergyCenterReader.kwhBetween(this, oemX - model.monthlyKm);
                    if (Double.isFinite(monthKwh)) model.calibrateMonth(monthKwh);
                    // The recent 50 km card and the blended range rate need the
                    // same anchor: the drive-unit power integral alone is ~35%
                    // low on Yunduo.
                    double recentKwh = EnergyCenterReader.kwhBetween(this, odo - model.energy.distance());
                    if (Double.isFinite(recentKwh)) model.calibrateRecent(recentKwh);
                    double histKm = model.history.distance();
                    double histKwh = EnergyCenterReader.kwhBetween(this, odo - histKm);
                    if (!Double.isFinite(histKwh)) {
                        // The OEM curve keeps ~100 km; when history is longer,
                        // scale it to the average of the span the curve does cover.
                        double spanRate = EnergyCenterReader.availableRate(this);
                        if (Double.isFinite(spanRate)) histKwh = spanRate * histKm / 100;
                    }
                    if (Double.isFinite(histKwh)) model.calibrateHistory(histKwh);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Energy curve reconciliation skipped", e);
                }
            }
            if (watched || journeys == null) journeys = journey.snapshot(model);
            boolean save = model.important || uptime - saved > 30000;
            if (save) {
                store.save(model, journey);
                saved = uptime;
            }
            latest = new Reading(model);
            double average = model.history.average();
            diagnostics = String.format(Locale.US,
                    "soc=%.1f rawSoc=%.1f odo=%.4f gear=%d charge=%d/%d/%d power=%.3fkW out=%.2f in=%.2f " +
                    "remaining=%.2f full=%.2f learned=%.2f cycles=%d dayKm=%.3f sinceKm=%.3f hasCharge=%b " +
                    "windowKm=%.3f avg=%.2f sampleTime=%d cltc=%.1f available=%.2f rated=%.2f " +
                    "lastFull=%.2f usable=%.2f energyKm=%.2f rate=%.2f factory=%.2f historyKm=%.3f historyAvg=%.2f " +
                    "month=%d monthKm=%.3f monthKWh=%.3f " +
                    "netWh=%.3f recoveredWh=%.3f sessionRecoveredKWh=%.4f plugged=%b",
                    s.soc, s.rawSoc, s.odo, s.gear, s.chargeState, s.chargeLamp, s.cc, s.kw, s.discharge, s.recovery,
                    model.remainingKm(), model.fullKm(), model.learnedKm, model.cycles, model.dailyKm,
                    model.sinceKm, model.hasCharge, model.energy.distance(), model.average(), s.time,
                    model.instrumentKm, model.availableKwh, model.ratedKwh, model.lastFullKwh, model.remainingKwh(),
                    model.energyKm(), model.rate(), s.factoryAvg, model.history.distance(), average,
                    model.month, model.monthlyKm, model.monthMeasured ? model.monthlyKwh : Double.NaN,
                    model.flow.net*1000, model.flow.recovered*1000, sessionRecovered, model.charging)
                    + String.format(Locale.US, "\n    trip km=%.3f minutes=%.1f kWh=%.3f regen=%.3f aux=%.3f park=%.3f bins=%d"
                    + " | since km=%.3f measured=%.3f kWh=%.3f detailKm=%.3f bins=%d | auxKw=%.2f speed=%.1f",
                    journey.trip.km, (journey.trip.end - journey.trip.start) / 60000.0, journey.trip.kwh,
                    journey.trip.regen, journey.trip.aux, journey.trip.park, journey.trip.bins.size(),
                    journey.since.km, journey.since.measuredKm, journey.since.kwh, journey.since.detailKm,
                    journey.since.bins.size(), journey.auxKw, s.speed)
                    + String.format(Locale.US, " | initial=%.1f prior=%.1f", model.initialKm, model.priorKm());
        } else if (uptime - goodAt > 5000) {
            diagnostics = "no valid sample, gear=" + s.gear + " odo=" + s.odo + " soc=" + s.soc;
            publishMissing();
        }
    }

    private void publishMissing() {
        latest = Reading.MISSING;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (stopped) return;
            worker.removeCallbacks(this);
            boolean awake = power.isInteractive();
            try {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextSample) {
                    // Sample short braking events on each awake tick outside Park.
                    nextSample = now + (awake ? (driveSampling ? 450 : 950) : 10000);
                    sample();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Sample failed", e);
                publishMissing();
            }
            if (!stopped) worker.postDelayed(this, awake ? 495 : 10000);
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (stopped) return;
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction()) || Intent.ACTION_SHUTDOWN.equals(intent.getAction())) {
                worker.post(() -> store.save(model, journey));
            }
            worker.post(() -> { nextSample = 0; tick.run(); });
        }
    };

    @Override protected void dump(FileDescriptor fd, PrintWriter writer, String[] args) {
        if (args != null && args.length > 0 && "vhal".equals(args[0])) {
            writer.print(car.probe());
            return;
        }
        if (args != null && args.length > 1 && "prop".equals(args[0])) {
            // prop get <id>... | prop set <id> <value> [area]
            try {
                if ("set".equals(args[1]) && args.length >= 4) {
                    int id = (int) Long.decode(args[2]).longValue();
                    int value = Integer.parseInt(args[3]);
                    int area = args.length > 4 ? Integer.parseInt(args[4]) : 0;
                    writer.println("set 0x" + Integer.toHexString(id) + " area=" + area + " value=" + value
                            + " -> " + car.setProp(id, area, value));
                } else if ("get".equals(args[1])) {
                    for (int i = 2; i < args.length; i++) {
                        int id = (int) Long.decode(args[i]).longValue();
                        writer.println("get 0x" + Integer.toHexString(id) + " -> " + car.prop(id, 0));
                    }
                }
            } catch (RuntimeException e) {
                writer.println("ERR " + e);
            }
            return;
        }
        if (args != null && args.length > 0 && "log".equals(args[0])) {
            int rows = 300;
            try {
                if (args.length > 1) rows = Math.max(1, Math.min(20000, Integer.parseInt(args[1])));
            } catch (NumberFormatException ignored) {
            }
            trips.print(writer, rows);
            return;
        }
        writer.println(diagnostics);
    }
    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onDestroy() {
        stopped = true;
        latest = Reading.MISSING;
        unregisterReceiver(screen);
        main.removeCallbacksAndMessages(null);
        worker.removeCallbacks(tick);
        worker.post(() -> {
            store.save(model, journey);
            car.close();
            thread.quitSafely();
        });
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
