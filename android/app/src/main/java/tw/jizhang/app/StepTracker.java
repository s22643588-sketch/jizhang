package tw.jizhang.app;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * 讀手機內建計步器（開機後累計步數），換算成「App 啟用計步後累積走了幾步」。
 * 只在 App 打開時讀取；計步器本身在背景一直累計，所以打開 App 就會補上這段時間走的步數。
 */
public final class StepTracker implements SensorEventListener {
    private static StepTracker inst;
    private final Context app;

    private StepTracker(Context c) { app = c.getApplicationContext(); }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("steps", Context.MODE_PRIVATE);
    }

    static boolean hasSensor(Context c) {
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        return sm != null && sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null;
    }

    static boolean hasPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
    }

    /** "ok"／"noperm"／"nosensor" */
    static String status(Context c) {
        if (!hasSensor(c)) return "nosensor";
        return hasPermission(c) ? "ok" : "noperm";
    }

    static synchronized void start(Context c) {
        if (!hasSensor(c) || !hasPermission(c)) return;
        if (inst == null) inst = new StepTracker(c);
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        sm.unregisterListener(inst);
        sm.registerListener(inst, sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER), SensorManager.SENSOR_DELAY_NORMAL);
    }

    static synchronized void stop(Context c) {
        if (inst == null) return;
        SensorManager sm = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
        if (sm != null) sm.unregisterListener(inst);
    }

    /** 啟用以來累計的步數；-1 代表還沒讀到。 */
    static long total(Context c) {
        return sp(c).getLong("total", -1);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        long raw = (long) e.values[0];
        SharedPreferences p = sp(app);
        long last = p.getLong("lastRaw", -1), total = p.getLong("total", 0);
        if (last >= 0) total += raw >= last ? raw - last : raw;   // 重開機後計步器會歸零
        p.edit().putLong("lastRaw", raw).putLong("total", total).apply();
        MainActivity.stepPing();
    }

    @Override
    public void onAccuracyChanged(Sensor s, int a) { }
}
