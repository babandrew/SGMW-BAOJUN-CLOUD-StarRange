package com.sgmwstarlight.starrange;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;

/**
 * Read-only vehicle properties. android.car is optional and is absent on many
 * Android 9 head units, so every Car API is reached through reflection to keep
 * this class verifiable on API 25+ without a hard android.car linkage.
 *
 * Android 9 (API 28) exposes Car.createCar(Context, ServiceConnection, long);
 * the CarServiceLifecycleListener overload only exists from API 29. Both are
 * supported so the same APK connects on F511C (Android 13) and Baojun Yunduo
 * (MT8666, Android 9).
 */
final class VehicleReader {
    private static final String TAG = "StarRange";
    private static final int STATUS_AVAILABLE = 1;

    // Baojun Yunduo (MT8666 / Android 9) VHAL ids, resolved from SGMWCarService
    // android.hardware.automotive.vehicle.V2_0.VehicleProperty constants.
    private static final int YD_SOC = 557862936;          // 0x21405018 ENERGY_SOC_VALUE
    private static final int YD_SPEED = 557862937;        // 0x21405019 CAR_SPEED
    private static final int YD_GEAR = 557862945;         // 0x21405021 CURRENT_GEAR
    private static final int YD_CHARGING = 557863288;     // 0x21405178 VEC_CHRGING_STATE
    private static final int YD_READY = 557863319;        // 0x21405197 VEHICLE_STATE_READY
    private static final int YD_REMAIN_KM = 559960132;    // 0x21605044 REMAIN_ODO
    private static final int YD_POWER_KW = 559960134;     // 0x21605046 VEC_CURRENT_POWER
    private static final int YD_VOLT = 559960151;         // 0x21605057 VEC_CURRENT_VOLTAGE
    private static final int YD_CURRENT = 559960152;      // 0x21605058 VEC_INSTANT_CURRENT
    private static final int YD_AVAIL_KWH = 559960370;    // 0x21605132 AVAILABLE_BATTERY_ENERGY
    private static final int YD_ODO = 559960376;          // 0x21605138 PERF_ODOMETER (CAR_MILEAGE)
    // Additional read-only Yunduo VHAL properties probed for aux / parked / climate attribution.
    private static final int YD_HVAC_CURRENT_POWER = 557928519; // 0x21415047 HVAC_CURRENT_POWER
    private static final int YD_ENV_TEMP = 559960329;          // 0x21605109 ENVIROMENT_TMTEMPRATURE
    private static final int YD_HVAC_POWER_ON = 622874644;     // 0x25205014 HVAC_POWER_ON
    private static final int YD_HVAC_AC_ON = 622874660;        // 0x25205024 HVAC_AC_ON
    private static final int YD_HVAC_FAN_RPM = 624971798;      // 0x25405016 HVAC_ACTUAL_FAN_SPEED_RPM
    private static final int YD_HVAC_TEMP_SET = 624971797;     // 0x25405015 HVAC_TEMPERATURE_SET
    private static final int YD_HVAC_RECIRC = 624971795;       // 0x25405013 HVAC_RECIRC_ON
    private static final int YD_PARKING_BRAKE = 287310850;     // 0x11200402 PARKING_BRAKE_ON
    private static final int YD_EV_CHARGE_RATE = 291504908;    // 0x1160030c EV_BATTERY_INSTANTANEOUS_CHARGE_RATE
    private Object car;
    private volatile Object properties;
    private Method getProperty;
    private boolean warned;
    private volatile boolean closed;
    private double lastFactory = Double.NaN;
    private double ratedKwh = Double.NaN;
    private long lastCheck;
    private boolean loggedConnected;
    private boolean loggedDenied;
    private boolean loggedProbe;

    void connect(Context context, Handler handler) {
        if (closed || car != null) return;
        try {
            final Class<?> carClass = Class.forName("android.car.Car");
            connectLifecycle(carClass, context, handler);
            if (car == null) connectServiceConnection(carClass, context);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            warn(e);
        }
    }

    /** API 29+: createCar(Context, Handler, long, CarServiceLifecycleListener). */
    private void connectLifecycle(Class<?> carClass, Context context, Handler handler) {
        try {
            final Class<?> listenerClass = Class.forName("android.car.Car$CarServiceLifecycleListener");
            InvocationHandler listener = (proxy, method, args) -> {
                if ("onCarServiceReady".equals(method.getName()) && args != null && args.length > 1) {
                    if (closed) return null;
                    boolean ready = Boolean.TRUE.equals(args[1]);
                    properties = ready ? managerOf(args[0]) : null;
                    logConnected();
                }
                return null;
            };
            Object lifecycle = Proxy.newProxyInstance(listenerClass.getClassLoader(),
                    new Class<?>[]{listenerClass}, listener);
            car = carClass.getMethod("createCar", Context.class, Handler.class, long.class, listenerClass)
                    .invoke(null, context, handler, 0L, lifecycle);
        } catch (ReflectiveOperationException | LinkageError e) {
            Log.i(TAG, "CarServiceLifecycleListener unavailable, using ServiceConnection", e);
        }
    }

    /** API 28 (Android 9): createCar(Context, ServiceConnection, long). */
    private void connectServiceConnection(Class<?> carClass, Context context)
            throws ReflectiveOperationException {
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder service) {
                Log.i(TAG, "CarService onServiceConnected " + name);
                if (closed || car == null) return;
                properties = managerOf(car);
                logConnected();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                Log.i(TAG, "CarService onServiceDisconnected " + name);
                properties = null;
                getProperty = null;
            }
        };
        try {
            car = carClass.getMethod("createCar", Context.class, ServiceConnection.class, long.class)
                    .invoke(null, context, connection, 0L);
        } catch (NoSuchMethodException e) {
            car = carClass.getMethod("createCar", Context.class, ServiceConnection.class)
                    .invoke(null, context, connection);
        }
        if (car != null) {
            Log.i(TAG, "Car createCar(ServiceConnection) ok");
            // Android 9 Car.createCar() returns a disconnected instance; connect()
            // starts the bind to car_service and triggers onServiceConnected.
            try {
                car.getClass().getMethod("connect").invoke(car);
                Log.i(TAG, "Car.connect() invoked");
            } catch (NoSuchMethodException e) {
                Log.i(TAG, "Car.connect() not present");
            } catch (java.lang.reflect.InvocationTargetException e) {
                Log.i(TAG, "Car.connect() -> " + e.getCause());
            }
        }
    }

    private Object managerOf(Object carInstance) {
        try {
            Object manager = carInstance.getClass().getMethod("getCarManager", String.class)
                    .invoke(carInstance, "property");
            getProperty = manager == null ? null
                    : manager.getClass().getMethod("getProperty", int.class, int.class);
            return manager;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            warn(e);
            return null;
        }
    }

    private void logConnected() {
        if (!loggedConnected) {
            Log.i(TAG, "CarPropertyManager connected=" + (properties != null)
                    + " getProperty=" + (getProperty != null));
            loggedConnected = true;
            if (properties != null && getProperty != null) {
                // One-shot probe of Yunduo VHAL ids to check reachability and permissions.
                int[] probe = {YD_SOC, YD_REMAIN_KM, YD_AVAIL_KWH, YD_ODO};
                for (int id : probe) {
                    try {
                        Object v = getProperty.invoke(properties, id, 0);
                        Object raw = v == null ? null : v.getClass().getMethod("getValue").invoke(v);
                        Log.i(TAG, String.format(Locale.US, "Probe 0x%08x -> %s", id, raw));
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        Log.w(TAG, String.format(Locale.US, "Probe 0x%08x -> %s", id, e.getCause()));
                    } catch (Exception e) {
                        Log.w(TAG, String.format(Locale.US, "Probe 0x%08x -> %s", id, e));
                    }
                }
            }
        }
    }

    void close() {
        closed = true;
        Object current = car;
        car = null;
        properties = null;
        getProperty = null;
        if (current != null) {
            try {
                current.getClass().getMethod("disconnect").invoke(current);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                warn(e);
            }
        }
    }

    private void warn(Throwable e) {
        if (!warned) Log.w(TAG, "Vehicle read unavailable", e);
        warned = true;
    }

    private double read(int id, double lo, double hi) {
        Object p = properties;
        Method get = getProperty;
        if (p == null || get == null) return Double.NaN;
        try {
            Object v = get.invoke(p, id, 0);
            if (v == null) return Double.NaN;
            Class<?> valueClass = v.getClass();
            Object rawStatus = valueClass.getMethod("getStatus").invoke(v);
            int status = rawStatus instanceof Number ? ((Number) rawStatus).intValue() : -1;
            Object value = valueClass.getMethod("getValue").invoke(v);
            // Yunduo's SGMW VHAL fills values but leaves status at 0 (unspecified);
            // only reject explicit STATUS_ERROR (2) so both head units work.
            if (status != 2 && value instanceof Number) {
                double n = ((Number) value).doubleValue();
                if (n >= lo && n <= hi) return n;
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SecurityException) logDenied(id, (SecurityException) cause);
            else warn(cause == null ? e : cause);
        } catch (SecurityException e) {
            logDenied(id, e);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            warn(e);
        }
        return Double.NaN;
    }

    private void logDenied(int id, SecurityException e) {
        if (!loggedDenied) {
            Log.w(TAG, String.format(Locale.US, "Car property permission denied for 0x%08x: %s",
                    id, e.getMessage()));
            loggedDenied = true;
        }
    }

    private double readAny(double lo, double hi, int... ids) {
        for (int id : ids) {
            double v = read(id, lo, hi);
            if (!Double.isNaN(v)) return v;
        }
        return Double.NaN;
    }

    private int state(int id, int max) {
        double value = read(id, 0, max);
        return Double.isNaN(value) ? -1 : (int) value;
    }

    private int stateAny(int max, int... ids) {
        double value = readAny(0, max, ids);
        return Double.isNaN(value) ? -1 : (int) value;
    }

    private boolean busReady() {
        // Yunduo reports VEHICLE_STATE_READY=1; F511C reports BUS_READY=0.
        int yd = state(YD_READY, 1);
        if (yd >= 0) return yd == 1;
        return state(557842587, 1) == 0;
    }

    Sample sample() {
        Sample s = new Sample();
        s.time = System.currentTimeMillis();
        if (properties == null || !busReady()) return s;

        s.instrumentKm = readAny(0, 700, 559939673, YD_REMAIN_KM); // EV_REMAINING_ODOMETER / REMAIN_ODO
        s.odo = readAny(0, 2000000, 559939738, YD_ODO);            // ODO / PERF_ODOMETER
        s.soc = readAny(0, 100, 559939647, YD_SOC);                // POWER_BATTERY_SOC / ENERGY_SOC_VALUE
        s.rawSoc = read(559939602, 0, 100);
        if (!Double.isFinite(s.soc)) s.soc = s.rawSoc;
        if (s.soc == 0 && s.rawSoc > 8) s.soc = Double.NaN; // bus initialization

        // Yunduo CURRENT_GEAR is a vendor enum (1=D, 2=R, 3=P). Map it to
        // StarRange's standard gear codes (12=D, 14=R, 10=P), corroborated by
        // speed and power, so trip detection, parked-use accounting and the
        // energy model all see a consistent drive state.
        double ydGear = state(YD_GEAR, 14);
        double ydSpeed = read(YD_SPEED, 0, 400);
        double ydKw = read(YD_POWER_KW, -900, 900);
        double volt = read(YD_VOLT, 0, 600);
        double amp = read(YD_CURRENT, -1000, 1000);
        double ivKw = Double.isFinite(volt) && Double.isFinite(amp) ? volt * amp / 1000.0 : Double.NaN;
        if (ydGear >= 0) {
            boolean moving = ydSpeed > 0.5 || Math.abs(ydKw) > 0.4;
            s.gear = ydGear == 2 ? 14 : ydGear == 3 ? 10 : (moving ? 12 : 10);
        } else {
            s.gear = state(557842502, 14);
        }
        // Same indicator conditions used by the OEM status bar in its 440..622 slot.
        s.assistantIcon = state(557843376, 7) == 1 || state(557843377, 7) == 2
                || state(557843381, 7) == 2 || state(557843380, 7) == 2;

        int ydCharge = state(YD_CHARGING, 3);
        s.chargeState = ydCharge >= 0 ? (ydCharge == 0 ? 0 : 1) : stateAny(3, 557842451);
        s.chargeLamp = state(557842501, 2);
        s.cc = state(557842559, 3);
        double legacyKw = read(559939598, -900, 900) * read(559939600, 100, 600) / 1000;
        s.kw = Double.isNaN(ydKw) ? legacyKw : ydKw;
        // VEC_CURRENT_POWER reports 0 while parked even though the pack still
        // feeds climate and electronics; V*I gives the real standby draw.
        if (s.gear == 10 && Double.isFinite(ivKw) && Math.abs(s.kw) < 0.05) s.kw = ivKw;
        s.speed = Double.isNaN(ydSpeed)
                ? (s.gear > 0 && s.gear != 10 ? read(559940320, 0, 400) : Double.NaN)
                : ydSpeed;
        s.discharge = read(559939606, 0, 10000);
        s.recovery = read(559939607, 0, 10000);
        if (s.time - lastCheck > 15000 || s.time < lastCheck) {
            lastFactory = read(559939700, 0.1, 99.9);
            ratedKwh = readAny(10, 120, 559939605, YD_AVAIL_KWH);
            lastCheck = s.time;
        }
        s.ratedKwh = ratedKwh;
        s.availableKwh = readAny(0, 120, 559939601, YD_AVAIL_KWH);
        s.factoryAvg = lastFactory;
        if (!loggedProbe) {
            loggedProbe = true;
            Log.i(TAG, String.format(Locale.US,
                    "Car probe soc=%.1f availKwh=%.1f odoKm=%.1f remainKm=%.1f speed=%.1f gear=%d kw=%.2f "
                            + "volt=%.1f amp=%.1f charge=%d",
                    s.soc, s.availableKwh, s.odo, s.instrumentKm, s.speed, s.gear, s.kw,
                    read(YD_VOLT, 0, 600), read(YD_CURRENT, -1000, 1000), s.chargeState));
        }
        return s;
    }

    /** Active read of one int VHAL property (dumpsys diagnostics / hidden switches). */
    String prop(int id, int area) {
        Object p = properties;
        Method get = getProperty;
        if (p == null || get == null) return "CarPropertyManager unavailable";
        try {
            Object v = get.invoke(p, id, area);
            if (v == null) return "null";
            Object value = v.getClass().getMethod("getValue").invoke(v);
            Object status = v.getClass().getMethod("getStatus").invoke(v);
            if (value instanceof int[]) return java.util.Arrays.toString((int[]) value) + " status=" + status;
            return String.valueOf(value) + " status=" + status;
        } catch (java.lang.reflect.InvocationTargetException e) {
            return "ERR " + e.getCause();
        } catch (Exception e) {
            return "ERR " + e;
        }
    }

    /** Write one int VHAL property; returns the boolean reported by CarPropertyManager. */
    String setProp(int id, int area, int value) {
        Object p = properties;
        if (p == null) return "CarPropertyManager unavailable";
        try {
            Method set = p.getClass().getMethod("setIntProperty", int.class, int.class, int.class);
            return String.valueOf(set.invoke(p, id, area, value));
        } catch (java.lang.reflect.InvocationTargetException e) {
            return "ERR " + e.getCause();
        } catch (Exception e) {
            return "ERR " + e;
        }
    }

    /** Active reads of optional Yunduo VHAL properties that produce no events. */
    String probe() {
        int[] ids = {YD_HVAC_CURRENT_POWER, YD_ENV_TEMP, YD_HVAC_POWER_ON, YD_HVAC_AC_ON,
                YD_HVAC_FAN_RPM, YD_HVAC_TEMP_SET, YD_HVAC_RECIRC, YD_PARKING_BRAKE,
                YD_EV_CHARGE_RATE, YD_VOLT, YD_CURRENT, YD_POWER_KW, YD_GEAR, YD_SPEED};
        String[] names = {"HVAC_CURRENT_POWER", "ENVIROMENT_TMTEMPRATURE", "HVAC_POWER_ON",
                "HVAC_AC_ON", "HVAC_ACTUAL_FAN_SPEED_RPM", "HVAC_TEMPERATURE_SET",
                "HVAC_RECIRC_ON", "PARKING_BRAKE_ON", "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE",
                "VEC_CURRENT_VOLTAGE", "VEC_INSTANT_CURRENT", "VEC_CURRENT_POWER",
                "CURRENT_GEAR", "CAR_SPEED"};
        int[] areas = {0, 0, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0};
        StringBuilder sb = new StringBuilder();
        Object p = properties;
        Method get = getProperty;
        if (p == null || get == null) return "CarPropertyManager unavailable";
        for (int i = 0; i < ids.length; i++) {
            try {
                Object v = get.invoke(p, ids[i], areas[i]);
                if (v == null) { sb.append(names[i]).append("=null\n"); continue; }
                Object value = v.getClass().getMethod("getValue").invoke(v);
                String text;
                if (value instanceof int[]) text = java.util.Arrays.toString((int[]) value);
                else if (value instanceof Integer[]) text = java.util.Arrays.toString((Integer[]) value);
                else if (value instanceof byte[]) text = java.util.Arrays.toString((byte[]) value);
                else text = String.valueOf(value);
                sb.append(names[i]).append('=').append(text).append('\n');
            } catch (java.lang.reflect.InvocationTargetException e) {
                sb.append(names[i]).append("=ERR ").append(e.getCause()).append('\n');
            } catch (Exception e) {
                sb.append(names[i]).append("=ERR ").append(e).append('\n');
            }
        }
        return sb.toString();
    }
}
