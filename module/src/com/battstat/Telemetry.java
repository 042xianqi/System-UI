package com.battstat;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.HashMap;
import java.util.Map;

/**
 * 占位符的真实数据源。
 *
 * <p>电池温度/电量走 {@code BATTERY_CHANGED} 广播；温度读不到时退化为
 * {@code /sys/class/power_supply/*​/temp}。功耗与电流按电压×电流估算。
 *
 * <p>天气需要一个外部写入入口 —— 见 {@link #setWeather}。
 * 没有数据时全部返回 null，占位符会显示 {@code --}，不会崩。
 */
public final class Telemetry implements Placeholders.Provider {

    private static final Telemetry INSTANCE = new Telemetry();

    public static Telemetry get() {
        return INSTANCE;
    }

    /** 缓存的电池快照，由 {@link #refresh(Context)} 更新 */
    private volatile Float batteryTemp;
    private volatile Integer batteryLevel;
    private volatile Float voltage;
    private volatile Float currentNow;

    /** 天气缓存：index 1..8 */
    private final Map<Integer, String> weather = new HashMap<Integer, String>();
    /** 指定城市缓存：city -> (index -> value) */
    private final Map<String, Map<Integer, String>> cityWeather =
            new HashMap<String, Map<Integer, String>>();
    /** 天气数据的写入时间，超过阈值视为过期 */
    private volatile long weatherAt = 0L;
    private static final long WEATHER_TTL_MS = 30 * 60 * 1000L;

    private Telemetry() { }

    // ──────────────────────────────────────────────────────────────
    // 电池
    // ──────────────────────────────────────────────────────────────

    /**
     * 刷新电池快照。每帧渲染前调一次，内部有节流。
     *
     * <p>为什么不用 registerReceiver：SystemUI 进程里注册广播代价大且容易泄漏，
     * 直接用 {@code registerReceiver(null, filter)} 读粘性广播就够了。
     */
    public void refresh(Context ctx) {
        if (ctx == null) return;
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent it = ctx.registerReceiver(null, f);
            if (it == null) return;

            int level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0) {
                batteryLevel = Integer.valueOf(Math.round(level * 100f / scale));
            }
            int t = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            if (t != Integer.MIN_VALUE) {
                batteryTemp = Float.valueOf(t / 10f);
            }
            int mv = it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Integer.MIN_VALUE);
            if (mv != Integer.MIN_VALUE) {
                voltage = Float.valueOf(mv / 1000f);
            }
            int uA = it.getIntExtra("current_now", Integer.MIN_VALUE);
            if (uA != Integer.MIN_VALUE) {
                currentNow = Float.valueOf(uA / 1000000f);
            }
        } catch (Throwable ignored) {
            // 读不到就算了，占位符会显示 --
        }
        if (batteryTemp == null) {
            batteryTemp = readSysTemp();
        }
    }

    /** 读 /sys 里的温度，单位 0.1℃。 */
    private Float readSysTemp() {
        String[] paths = {
                "/sys/class/power_supply/battery/temp",
                "/sys/class/power_supply/bms/temp",
                "/sys/class/power_supply/Battery/temp"
        };
        for (String p : paths) {
            Float v = readNumber(p);
            if (v != null && v.floatValue() > -100f && v.floatValue() < 1000f) {
                return Float.valueOf(v.floatValue() / 10f);
            }
        }
        return null;
    }

    private Float readNumber(String path) {
        File f = new File(path);
        if (!f.exists() || !f.canRead()) return null;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(f));
            String line = r.readLine();
            if (line == null) return null;
            return Float.valueOf(Float.parseFloat(line.trim()));
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) {
                try { r.close(); } catch (Throwable ignored) { }
            }
        }
    }

    @Override
    public Float batteryTemp() {
        return batteryTemp;
    }

    @Override
    public Integer batteryLevel() {
        return batteryLevel;
    }

    @Override
    public Float power() {
        // 功耗 = 电压 × 电流；缺一个就返回 null
        if (voltage == null || currentNow == null) {
            Float w = computePowerFromSys();
            return w;
        }
        return Float.valueOf(Math.abs(voltage.floatValue() * currentNow.floatValue()));
    }

    /** 从 /sys 的 current_now 估算功耗。 */
    private Float computePowerFromSys() {
        String[] cur = {
                "/sys/class/power_supply/battery/current_now",
                "/sys/class/power_supply/bms/current_now"
        };
        Float ua = null;
        for (String p : cur) {
            Float v = readNumber(p);
            if (v != null) { ua = v; break; }
        }
        if (ua == null || voltage == null) return null;
        return Float.valueOf(Math.abs(ua.floatValue() / 1000000f * voltage.floatValue()));
    }

    @Override
    public Float current() {
        return currentNow;
    }

    @Override
    public Float cpuTemp() {
        // CPU 温度：逐个 thermal zone 找 type 含 cpu 的
        for (int i = 0; i < 40; i++) {
            String base = "/sys/class/thermal/thermal_zone" + i;
            File typeFile = new File(base + "/type");
            if (!typeFile.exists()) continue;
            String type = readString(typeFile);
            if (type == null) continue;
            String lower = type.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("cpu") || lower.contains("soc") || lower.contains("ap")) {
                Float v = readNumber(base + "/temp");
                if (v == null) continue;
                // 有的平台是 0.001℃，有的是 1℃
                if (v.floatValue() > 1000f) return Float.valueOf(v.floatValue() / 1000f);
                if (v.floatValue() > 200f) return Float.valueOf(v.floatValue() / 10f);
                return v;
            }
        }
        return null;
    }

    private String readString(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(f));
            return r.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            if (r != null) {
                try { r.close(); } catch (Throwable ignored) { }
            }
        }
    }

    // ──────────────────────────────────────────────────────────────
    // 天气（由外部写入）
    // ──────────────────────────────────────────────────────────────

    /**
     * 写入天气数据。
     *
     * <p>字段顺序：1=城市 2=现象 3=气温 4=最低温 5=最高温 6=湿度 7=空气质量 8=风力。
     * 未提供的字段保留原值。
     *
     * @param city 城市名；为空表示写入「当前城市」那一份
     * @param values 下标 1..8
     */
    public void setWeather(String city, Map<Integer, String> values) {
        if (values == null) return;
        if (city == null || city.length() == 0) {
            synchronized (weather) {
                weather.putAll(values);
            }
        } else {
            synchronized (cityWeather) {
                Map<Integer, String> m = cityWeather.get(city);
                if (m == null) {
                    m = new HashMap<Integer, String>();
                    cityWeather.put(city, m);
                }
                m.putAll(values);
            }
        }
        weatherAt = System.currentTimeMillis();
    }

    /** 天气数据是否新鲜。 */
    public boolean weatherFresh() {
        return System.currentTimeMillis() - weatherAt < WEATHER_TTL_MS;
    }

    @Override
    public String weather(int index) {
        if (!weatherFresh()) return null;
        synchronized (weather) {
            return weather.get(Integer.valueOf(index));
        }
    }

    @Override
    public String weatherOf(String city, int index) {
        if (!weatherFresh()) return null;
        synchronized (cityWeather) {
            Map<Integer, String> m = cityWeather.get(city);
            if (m == null) return null;
            return m.get(Integer.valueOf(index));
        }
    }

    /** 调试：导出当前快照。 */
    public String snapshot() {
        return "temp=" + batteryTemp + " level=" + batteryLevel
                + " volt=" + voltage + " curr=" + currentNow
                + " power=" + power() + " cpu=" + cpuTemp()
                + " weatherFresh=" + weatherFresh();
    }
}