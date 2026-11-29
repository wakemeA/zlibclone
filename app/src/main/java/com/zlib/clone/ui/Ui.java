package com.zlib.clone.ui;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.Toast;

import com.zlib.clone.R;
import com.zlib.clone.data.Prefs;
import com.zlib.clone.net.ApiException;

/**
 * UI 层公共工具：初始化、主题包装、dp、取色、Toast、异常文案、显隐、动效、401 处理、确认弹窗。
 * 颜色统一走 @color 资源（paper / ink / ink_secondary / primary / danger …），
 * 不提供硬编码色值常量。
 */
public final class Ui {

    private Ui() {
    }

    /** 防御性初始化 CORE 的 Prefs（App.onCreate 正常也会调，Prefs.init 幂等）。 */
    public static void init(Context context) {
        if (context == null) {
            return;
        }
        try {
            Prefs.init(context.getApplicationContext());
        } catch (Throwable ignored) {
            // CORE 已在 Application 中初始化过；这里失败不阻塞 UI。
        }
    }

    /**
     * 按用户设置的外观主题包装 Activity 基础上下文（纯 Framework API，无 AndroidX）。
     * 在各 Activity.attachBaseContext(Context) 中调用即可驱动 values / values-night 资源切换。
     */
    public static Context wrapThemeContext(Context base) {
        if (base == null) {
            return null;
        }
        try {
            Prefs.init(base);
            int mode = Prefs.themeMode();
            if (mode == Prefs.THEME_SYSTEM) {
                return base;
            }
            Configuration config = new Configuration(base.getResources().getConfiguration());
            int nightFlag = (mode == Prefs.THEME_DARK)
                    ? Configuration.UI_MODE_NIGHT_YES
                    : Configuration.UI_MODE_NIGHT_NO;
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightFlag;
            return base.createConfigurationContext(config);
        } catch (Throwable ignored) {
            return base;
        }
    }

    /** 按当前 Context 配置（含浅/深色主题）解析颜色资源。 */
    @SuppressWarnings("deprecation")
    public static int color(Context context, int colorRes) {
        if (context == null) {
            return 0;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return context.getColor(colorRes);
        }
        return context.getResources().getColor(colorRes);
    }

    /** 检查系统无障碍是否关闭了动画（ANIMATOR_DURATION_SCALE == 0 时尊重减弱动态）。 */
    public static boolean isAnimationsEnabled(Context context) {
        if (context == null) {
            return true;
        }
        try {
            float scale = Settings.Global.getFloat(
                    context.getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1.0f);
            return scale > 0.0f;
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * 骨架屏轻量呼吸脉动（alpha 1.0 ↔ 0.45）：
     * 仅使用原生 ObjectAnimator，尊重系统减弱动态设置，隐藏或销毁时自动释放防泄漏。
     */
    public static void setSkeletonPulse(View skeleton, boolean active) {
        if (skeleton == null) {
            return;
        }
        Object existing = skeleton.getTag(R.id.tag_skeleton_animator);
        if (!active) {
            if (existing instanceof ObjectAnimator) {
                ((ObjectAnimator) existing).cancel();
            }
            skeleton.setTag(R.id.tag_skeleton_animator, null);
            skeleton.setAlpha(1.0f);
            return;
        }
        if (!isAnimationsEnabled(skeleton.getContext())) {
            skeleton.setAlpha(1.0f);
            return;
        }
        if (existing instanceof ObjectAnimator && ((ObjectAnimator) existing).isRunning()) {
            return;
        }
        ObjectAnimator animator = ObjectAnimator.ofFloat(skeleton, View.ALPHA, 1.0f, 0.45f);
        animator.setDuration(900L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.REVERSE);
        skeleton.setTag(R.id.tag_skeleton_animator, animator);
        animator.start();
    }

    /** 标题栏刷新图标旋转反馈。 */
    public static void setRefreshSpin(View view, boolean spinning) {
        if (view == null) {
            return;
        }
        Object existing = view.getTag(R.id.tag_refresh_animator);
        if (!spinning) {
            if (existing instanceof ObjectAnimator) {
                ((ObjectAnimator) existing).cancel();
            }
            view.setTag(R.id.tag_refresh_animator, null);
            view.setRotation(0f);
            return;
        }
        if (!isAnimationsEnabled(view.getContext())) {
            return;
        }
        if (existing instanceof ObjectAnimator && ((ObjectAnimator) existing).isRunning()) {
            return;
        }
        ObjectAnimator animator = ObjectAnimator.ofFloat(view, View.ROTATION, 0f, 360f);
        animator.setDuration(800L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        view.setTag(R.id.tag_refresh_animator, animator);
        animator.start();
    }

    public static void toast(Context context, String message) {
        if (context == null || message == null || message.length() == 0) {
            return;
        }
        try {
            Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
            // Toast 失败不影响流程。
        }
    }

    public static void toast(Context context, int stringRes) {
        if (context == null) {
            return;
        }
        try {
            toast(context, context.getString(stringRes));
        } catch (Throwable ignored) {
            // 资源缺失时忽略。
        }
    }

    /** 把异常统一转成可展示的中文文案。 */
    public static String errorText(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        if (e instanceof ApiException) {
            ApiException api = (ApiException) e;
            if (api.serverError != null && api.serverError.length() > 0) {
                return api.serverError;
            }
            if (api.httpCode == 401 || api.httpCode == 403) {
                return "登录已过期或没有权限，请重新登录";
            }
            if (api.httpCode == 513) {
                // DiamWall 反爬挑战未通过（常见于 z-lib.sk 等镜像）。
                return "服务器反爬校验未通过，请点击重试（会自动切换服务器）";
            }
            if (api.httpCode > 0) {
                return "请求失败（HTTP " + api.httpCode + "）";
            }
            String msg = api.getMessage();
            return friendlyNetworkText(msg, "网络错误，请稍后重试");
        }
        String message = e.getMessage();
        String fallback = "网络错误，请稍后重试";
        if (e instanceof java.net.SocketTimeoutException) {
            fallback = "连接服务器超时，请检查网络或更换服务器地址";
        } else if (e instanceof java.net.UnknownHostException) {
            fallback = "无法解析服务器地址，请检查网络或更换服务器";
        }
        return friendlyNetworkText(message, fallback);
    }

    /** 把 HttpURLConnection 的英文网络异常翻译成用户能理解的中文提示。 */
    private static String friendlyNetworkText(String message, String fallback) {
        if (message == null || message.length() == 0) {
            return fallback;
        }
        String lower = message.toLowerCase(java.util.Locale.US);
        if (lower.contains("too many follow-up")
                || lower.contains("diamwall")
                || message.contains("重定向")) {
            return "服务器反爬/跳转异常，请点击重试（会自动切换服务器）";
        }
        if (lower.contains("timed out") || lower.contains("timeout")) {
            return "连接服务器超时，请检查网络或更换服务器地址";
        }
        if (lower.contains("unable to resolve host") || lower.contains("unknownhost")) {
            return "无法解析服务器地址，请检查网络或更换服务器";
        }
        if (lower.contains("no route to host") || lower.contains("network is unreachable")) {
            return "网络不可用，请检查网络连接或更换服务器";
        }
        return message;
    }

    public static void display(View view, boolean visible) {
        if (view == null) {
            return;
        }
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible && view.getTag(R.id.tag_skeleton_animator) != null) {
            setSkeletonPulse(view, false);
        }
    }

    public static int dp(Context context, float value) {
        if (context == null) {
            return (int) (value + 0.5f);
        }
        return (int) (TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()) + 0.5f);
    }

    /** 空串兜底。 */
    public static String text(String value, String fallback) {
        return (value == null || value.trim().length() == 0) ? fallback : value.trim();
    }

    /**
     * 统一处理登录失效：401/403 时清理本地登录态、跳转登录页并结束当前页面。
     *
     * @return true 表示已按登录失效处理，调用方不要再展示自己的错误态。
     */
    public static boolean handleAuthError(Activity activity, Throwable e) {
        if (!(e instanceof ApiException)) {
            return false;
        }
        int code = ((ApiException) e).httpCode;
        if (code != 401 && code != 403) {
            return false;
        }
        if (activity == null) {
            return true;
        }
        try {
            Prefs.clearUser();
        } catch (Throwable ignored) {
            // 忽略。
        }
        toast(activity, "登录已过期，请重新登录");
        try {
            Intent intent = new Intent(activity, LoginActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            activity.startActivity(intent);
            activity.finish();
        } catch (Throwable ignored) {
            // 忽略跳转失败。
        }
        return true;
    }

    /** 二次确认弹窗（沿用 framework AlertDialog，自动继承 Theme.ZL.AlertDialog 纸感圆角）。 */
    public static void confirm(Activity activity, String title, String message,
                               String positive, final Runnable onConfirm) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        try {
            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            if (title != null) {
                builder.setTitle(title);
            }
            if (message != null) {
                builder.setMessage(message);
            }
            builder.setNegativeButton(activity.getString(R.string.action_cancel), null);
            builder.setPositiveButton(positive, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    if (onConfirm != null) {
                        onConfirm.run();
                    }
                }
            });
            builder.show();
        } catch (Throwable ignored) {
            // 弹窗失败不影响主流程。
        }
    }
}
