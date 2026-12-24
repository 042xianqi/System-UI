package com.battstat;

import android.content.Context;

/**
 * 重启 SystemUI（状态栏）的封装。
 *
 * 为什么需要：改完设置或某些 hook 状态不对时，手动重启状态栏是最快的复位手段。
 *
 * 采用三条路径按顺序尝试：
 *   1. ActivityManager.forceStopPackage("com.android.systemui")
 *      —— 系统设置进程与 system 同 uid（android.uid.system），持 FORCE_STOP_PACKAGES，
 *         这是最干净的方式：不依赖 root，系统会自动拉起 SystemUI。
 *   2. su -c 'killall com.android.systemui'
 *      —— 设备已 root（KernelSU）时的兜底。
 *   3. killall（同 uid，通常无效，仅作最后一搏）
 *
 * 调用方应保证在主线程之外执行（或交由本类内部起线程），避免卡 UI。
 */
public final class RestartSystemUI {

    private RestartSystemUI() { }

    /** 发起重启 SystemUI。立即返回，实际动作在后台线程。 */
    public static void restart(final Context ctx) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    ok = forceStopByAm();
                } catch (Throwable t1) {
                    SelfCheck.log("RestartSystemUI am failed: " + t1);
                }
                if (!ok) {
                    try {
                        ok = exec(new String[]{"su", "-c", "killall com.android.systemui"});
                    } catch (Throwable t2) {
                        SelfCheck.log("RestartSystemUI su failed: " + t2);
                    }
                }
                if (!ok) {
                    try {
                        ok = exec(new String[]{"killall", "com.android.systemui"});
                    } catch (Throwable t3) {
                        SelfCheck.log("RestartSystemUI killall failed: " + t3);
                    }
                }
                SelfCheck.log("RestartSystemUI: attempted ok=" + ok);
            }
        }, "BattStat-restart-ui");
        t.setDaemon(true);
        t.start();
    }

    /** 通过 IActivityManager.forceStopPackage 停掉 SystemUI。 */
    private static boolean forceStopByAm() throws Throwable {
        // 方案 A：ServiceManager + IActivityManager.Stub.asInterface
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Object binder = sm.getMethod("getService", String.class).invoke(null, "activity");
        if (binder == null) return false;
        Class<?> stub = Class.forName("android.app.IActivityManager$Stub");
        Object am = stub.getMethod("asInterface", Class.forName("android.os.IBinder"))
                .invoke(null, binder);
        if (am == null) return false;
        for (java.lang.reflect.Method m : am.getClass().getMethods()) {
            if ("forceStopPackage".equals(m.getName()) && m.getParameterTypes().length == 2) {
                // 签名：forceStopPackage(String packageName, int userId)
                m.invoke(am, "com.android.systemui", android.os.Process.myUserHandle().hashCode());
                return true;
            }
        }
        return false;
    }

    private static boolean exec(String[] cmd) {
        try {
            Process p = Runtime.getRuntime().exec(cmd);
            p.waitFor();
            return p.exitValue() == 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
