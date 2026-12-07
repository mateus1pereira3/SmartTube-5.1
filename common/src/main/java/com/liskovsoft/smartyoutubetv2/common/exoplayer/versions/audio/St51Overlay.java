package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.audio;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Overlays do mod ST51, estetica minimal/moderna: painel translucido, tipografia leve,
 * monocromatico, movimento suave (fade + slide/scale, sem bounce).
 * Splash "MATEUS GP" no arranque; selo Dolby quando sai 5.1 de verdade.
 */
public final class St51Overlay {
    private static final Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);
    private static final Typeface THIN  = Typeface.create("sans-serif-thin", Typeface.NORMAL);
    private static final Typeface MED   = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private static WeakReference<Activity> sTop = new WeakReference<>(null);
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static boolean sStartupShown;

    public static void init(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {
                sTop = new WeakReference<>(a);
                if (!sStartupShown) { sStartupShown = true; H.postDelayed(St51Overlay::showStartup, 600); }
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
    }

    // ---------------- Splash de arranque ----------------
    private static void showStartup() {
        Activity a = sTop.get();
        if (a == null) return;
        try {
            LinearLayout box = panel(a);
            box.setPadding(dp(a, 48), dp(a, 30), dp(a, 48), dp(a, 30));

            TextView l1 = label(a, "MODED BY", 12, 0.5f, 0x80FFFFFF);
            box.addView(l1);

            TextView name = new TextView(a);
            name.setText("Mateus GP");
            name.setTextColor(Color.WHITE);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 38);
            name.setTypeface(THIN);
            name.setGravity(Gravity.CENTER);
            setSpacing(name, 0.01f);
            LinearLayout.LayoutParams np = wrap();
            np.topMargin = dp(a, 2); np.bottomMargin = dp(a, 14);
            box.addView(name, np);

            box.addView(hairline(a), lineParams(a, 56));

            TextView l3 = label(a, "SMARTTUBE 5.1", 11, 0.5f, 0x66FFFFFF);
            ((LinearLayout.LayoutParams) notNull(l3.getLayoutParams(), a)).topMargin = dp(a, 14);
            box.addView(l3);

            presentSlide(a, box, 3000);
        } catch (Throwable ignore) {}
    }

    // ---------------- Selo Dolby ----------------
    public static void showDolby() {
        H.post(() -> {
            Activity a = sTop.get();
            if (a == null) return;
            try {
                LinearLayout box = panel(a);
                box.setPadding(dp(a, 40), dp(a, 26), dp(a, 40), dp(a, 24));

                ImageView dd = new ImageView(a);
                int id = a.getResources().getIdentifier("st51_dolby", "drawable", a.getPackageName());
                if (id != 0) dd.setImageResource(id);
                box.addView(dd, new LinearLayout.LayoutParams(dp(a, 112), dp(a, 56)));

                TextView t1 = new TextView(a);
                t1.setText("DOLBY DIGITAL");
                t1.setTextColor(Color.WHITE);
                t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                t1.setTypeface(LIGHT);
                t1.setGravity(Gravity.CENTER);
                setSpacing(t1, 0.42f);
                LinearLayout.LayoutParams p1 = wrap(); p1.topMargin = dp(a, 12);
                box.addView(t1, p1);

                TextView t2 = label(a, "5.1 SURROUND", 11, 0.4f, 0x73FFFFFF);
                ((LinearLayout.LayoutParams) notNull(t2.getLayoutParams(), a)).topMargin = dp(a, 4);
                box.addView(t2);

                presentScale(a, box, 3000);
            } catch (Throwable ignore) {}
        });
    }

    // ---------------- helpers ----------------
    private static LinearLayout panel(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xCC0A0A0C);                 // translucido, quase preto
        g.setCornerRadius(dp(a, 26));
        g.setStroke(Math.max(1, dp(a, 1)), 0x14FFFFFF); // hairline subtil
        box.setBackground(g);
        box.setElevation(dp(a, 10));
        box.setClipToOutline(true);
        return box;
    }

    private static TextView label(Activity a, String s, float sp, float spacing, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(MED);
        t.setGravity(Gravity.CENTER);
        setSpacing(t, spacing);
        t.setLayoutParams(wrap());
        return t;
    }

    private static View hairline(Activity a) {
        View v = new View(a);
        v.setBackgroundColor(0x1FFFFFFF);
        return v;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static LinearLayout.LayoutParams lineParams(Activity a, int widthDp) {
        return new LinearLayout.LayoutParams(dp(a, widthDp), Math.max(1, dp(a, 1)));
    }

    private static ViewGroup.LayoutParams notNull(ViewGroup.LayoutParams lp, Activity a) {
        return lp != null ? lp : wrap();
    }

    private static void setSpacing(TextView tv, float s) {
        try { tv.setLetterSpacing(s); } catch (Throwable ignore) {}
    }

    private static FrameLayout mount(Activity a, View v) {
        final ViewGroup root = (ViewGroup) a.getWindow().getDecorView();
        FrameLayout wrap = new FrameLayout(a);
        wrap.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(wrap, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return wrap;
    }

    private static void remove(Activity a, FrameLayout wrap) {
        try { ((ViewGroup) a.getWindow().getDecorView()).removeView(wrap); } catch (Throwable ignore) {}
    }

    private static void presentSlide(Activity a, View v, int ms) {
        FrameLayout wrap = mount(a, v);
        v.setAlpha(0f); v.setTranslationY(dp(a, 18));
        v.animate().alpha(1f).translationY(0).setDuration(520)
                .setInterpolator(new DecelerateInterpolator(1.4f)).start();
        H.postDelayed(() -> v.animate().alpha(0f).translationY(-dp(a, 10)).setDuration(440)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> remove(a, wrap)).start(), Math.max(0, ms - 440));
    }

    private static void presentScale(Activity a, View v, int ms) {
        FrameLayout wrap = mount(a, v);
        v.setAlpha(0f); v.setScaleX(0.96f); v.setScaleY(0.96f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(460)
                .setInterpolator(new DecelerateInterpolator(1.3f)).start();
        H.postDelayed(() -> v.animate().alpha(0f).setDuration(460)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> remove(a, wrap)).start(), Math.max(0, ms - 460));
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}
