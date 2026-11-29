package com.battstat;

import android.view.View;

import java.lang.ref.WeakReference;

/**
* 让状态栏立即重新布局/重绘的工具。
*
* 照抄原包 io.github.symphonyhook.hooks.StatusBarLiveRefresh（147 行）。
* 它自己不提供任何功能，只做两件事：
*   rememberRoot(view) —— 记住状态栏根 View（弱引用，不阻止回收）
*   nudge()            —— 对它调 requestLayout() + invalidate()
*
* 为什么需要：字号、粗细、颜色这些改动只改了 TextView 的属性，
* 状态栏那层 ViewGroup 不会主动重新测量，于是要等下一次整体布局
* 才会反映出来——表现为「改完要等几秒」或「要重启系统界面」。
* 有了 nudge()，改完立刻重排。
*/
public final class LiveRefresh {

   private static volatile WeakReference<View> sRoot;

   private LiveRefresh() { }

   /** 记住状态栏根 View。传 null 无效果。 */
   public static void rememberRoot(View root) {
       if (root == null) return;
       sRoot = new WeakReference<>(root);
   }

   /** 取回状态栏根 View；已被回收返回 null。 */
   public static View root() {
       WeakReference<View> r = sRoot;
       return r == null ? null : r.get();
   }

   /** 让状态栏重新布局并重绘。任何异常都吞掉，绝不影响主流程。 */
   public static void nudge() {
       View v = root();
       if (v == null) return;
       try {
           v.requestLayout();
           v.invalidate();
       } catch (Throwable t) {
           SelfCheck.log("LiveRefresh.nudge failed: " + t);
       }
   }
}
