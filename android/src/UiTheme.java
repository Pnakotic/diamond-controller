package app.asx.adaptercheck;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;

/**
 * Zero-dependency Light / Dark / Auto visual theme tokens and native ripple drawable helpers
 * for Diamond Controller (API 23–35).
 */
final class UiTheme {
    static final int MODE_AUTO = 0;
    static final int MODE_LIGHT = 1;
    static final int MODE_DARK = 2;

    final boolean dark;
    final int bg;
    final int surface;
    final int surfaceMuted;
    final int border;
    final int textPrimary;
    final int textSecondary;
    final int accent;
    final int accentText;
    final int accentSoft;
    final int accentSoftText;
    final int amberBg;
    final int amberText;
    final int rust;
    final int rustBg;
    final int logBg;
    final int logText;
    final int rippleColor;

    private UiTheme(boolean dark, int bg, int surface, int surfaceMuted, int border,
                    int textPrimary, int textSecondary, int accent, int accentText,
                    int accentSoft, int accentSoftText, int amberBg, int amberText,
                    int rust, int rustBg, int logBg, int logText, int rippleColor) {
        this.dark = dark;
        this.bg = bg;
        this.surface = surface;
        this.surfaceMuted = surfaceMuted;
        this.border = border;
        this.textPrimary = textPrimary;
        this.textSecondary = textSecondary;
        this.accent = accent;
        this.accentText = accentText;
        this.accentSoft = accentSoft;
        this.accentSoftText = accentSoftText;
        this.amberBg = amberBg;
        this.amberText = amberText;
        this.rust = rust;
        this.rustBg = rustBg;
        this.logBg = logBg;
        this.logText = logText;
        this.rippleColor = rippleColor;
    }

    static final UiTheme LIGHT = new UiTheme(
            false,
            0xfff3f7f9, // bg
            0xffffffff, // surface
            0xffeaf1f4, // surfaceMuted
            0xffcfdce0, // border
            0xff102d3b, // textPrimary
            0xff465e68, // textSecondary
            0xff006857, // accent
            0xffffffff, // accentText
            0xffdef2ed, // accentSoft
            0xff005c4d, // accentSoftText
            0xfffff3dc, // amberBg
            0xff8a4b00, // amberText
            0xffa33219, // rust
            0xfffdebe7, // rustBg
            0xff102d3b, // logBg
            0xffb3f6e5, // logText
            0x26006857  // rippleColor
    );

    static final UiTheme DARK = new UiTheme(
            true,
            0xff0d171e, // bg
            0xff16242e, // surface
            0xff1c2d39, // surfaceMuted
            0xff2a4150, // border
            0xffeaf3f7, // textPrimary
            0xff95aebc, // textSecondary
            0xff158f79, // accent
            0xffffffff, // accentText
            0xff143635, // accentSoft
            0xff79e4ce, // accentSoftText
            0xff3a2a10, // amberBg
            0xfff6bf5c, // amberText
            0xffe5634d, // rust
            0xff3b1d1b, // rustBg
            0xff091117, // logBg
            0xff9ae9d7, // logText
            0x3379e4ce  // rippleColor
    );

    static UiTheme resolve(Context ctx, int mode) {
        if (mode == MODE_DARK) return DARK;
        if (mode == MODE_LIGHT) return LIGHT;
        int night = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES ? DARK : LIGHT;
    }

    static String modeLabel(int mode) {
        if (mode == MODE_DARK) return "Dark";
        if (mode == MODE_LIGHT) return "Light";
        return "Auto";
    }

    static int nextMode(int mode) {
        return (mode + 1) % 3;
    }

    int dialogTheme() {
        return dark
                ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    @SuppressWarnings("deprecation")
    void applySystemBars(Activity activity) {
        Window w = activity.getWindow();
        if (w == null) return;
        if (Build.VERSION.SDK_INT < 35) {
            w.setStatusBarColor(bg);
            w.setNavigationBarColor(bg);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = w.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        } else {
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility();
            int lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                lightFlags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            if (dark) {
                flags &= ~lightFlags;
            } else {
                flags |= lightFlags;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    GradientDrawable panel(int fill, int radiusPx) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(radiusPx);
        return shape;
    }

    GradientDrawable borderedPanel(int fill, int stroke, int radiusPx, int strokePx) {
        GradientDrawable shape = panel(fill, radiusPx);
        shape.setStroke(strokePx, stroke);
        return shape;
    }

    Drawable ripplePanel(int fill, int radiusPx) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), panel(fill, radiusPx), null);
    }

    Drawable rippleBordered(int fill, int stroke, int radiusPx, int strokePx) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor),
                borderedPanel(fill, stroke, radiusPx, strokePx), null);
    }
}
