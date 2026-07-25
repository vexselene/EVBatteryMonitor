package com.vex.evbatterymonitor.ui.splash;

import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import com.vex.evbatterymonitor.R;
import com.vex.evbatterymonitor.ui.auth.AuthActivity;
import java.util.ArrayList;
import java.util.List;

/**
 * First screen shown on every cold start. Plays a short brand animation and
 * then hands off to {@link AuthActivity} — the app never shows device data
 * before the user has connected and authenticated with the ESP32.
 */
public class SplashActivity extends AppCompatActivity {

    private static final long NAVIGATE_DELAY_MS = 1900L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Animator> runningAnimators = new ArrayList<>();
    private final Runnable navigateRunnable = this::goToAuth;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_splash);

        playIntroAnimation();
        handler.postDelayed(navigateRunnable, NAVIGATE_DELAY_MS);
    }

    private void playIntroAnimation() {
        View logoCircleBg = findViewById(R.id.logoCircleBg);
        View logoIcon      = findViewById(R.id.logoIcon);
        View title          = findViewById(R.id.splashTitle);
        View tagline        = findViewById(R.id.splashTagline);
        View pulseRing1     = findViewById(R.id.pulseRing1);
        View pulseRing2     = findViewById(R.id.pulseRing2);

        AnimatorSet logoIn = new AnimatorSet();
        logoIn.playTogether(
                fadeScaleIn(logoCircleBg, 450),
                fadeScaleIn(logoIcon, 450));
        logoIn.setInterpolator(new OvershootInterpolator(1.6f));

        AnimatorSet textIn = new AnimatorSet();
        textIn.playTogether(fadeUpIn(title), fadeUpIn(tagline));
        textIn.setStartDelay(200);
        textIn.setInterpolator(new AccelerateDecelerateInterpolator());

        AnimatorSet intro = new AnimatorSet();
        intro.playTogether(logoIn, textIn);
        intro.addListener(new SimpleEndListener(() -> {
            startPulseLoop(pulseRing1, 0);
            startPulseLoop(pulseRing2, 700);
            startDotLoop();
        }));
        intro.start();
        runningAnimators.add(intro);
    }

    private Animator fadeScaleIn(View v, long duration) {
        AnimatorSet set = new AnimatorSet();
        set.playTogether(
                ObjectAnimator.ofFloat(v, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(v, View.SCALE_X, 0.5f, 1f),
                ObjectAnimator.ofFloat(v, View.SCALE_Y, 0.5f, 1f));
        set.setDuration(duration);
        return set;
    }

    private Animator fadeUpIn(View v) {
        v.setTranslationY(16f);
        AnimatorSet set = new AnimatorSet();
        set.playTogether(
                ObjectAnimator.ofFloat(v, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, 16f, 0f));
        set.setDuration(400);
        return set;
    }

    private void startPulseLoop(View ring, long startDelay) {
        ring.setScaleX(0.7f);
        ring.setScaleY(0.7f);
        ring.setAlpha(0f);

        ObjectAnimator scaleX = ObjectAnimator.ofFloat(ring, View.SCALE_X, 0.7f, 1.6f);
        ObjectAnimator scaleY = ObjectAnimator.ofFloat(ring, View.SCALE_Y, 0.7f, 1.6f);
        ObjectAnimator alpha  = ObjectAnimator.ofFloat(ring, View.ALPHA, 0.55f, 0f);

        AnimatorSet pulse = new AnimatorSet();
        pulse.playTogether(scaleX, scaleY, alpha);
        pulse.setDuration(1500);
        pulse.setStartDelay(startDelay);
        pulse.setInterpolator(new AccelerateDecelerateInterpolator());
        pulse.addListener(new SimpleEndListener(() -> startPulseLoop(ring, 0)));
        pulse.start();
        runningAnimators.add(pulse);
    }

    private void startDotLoop() {
        View[] dots = { findViewById(R.id.dot1), findViewById(R.id.dot2), findViewById(R.id.dot3) };
        for (int i = 0; i < dots.length; i++) {
            ValueAnimator anim = ValueAnimator.ofFloat(0.25f, 1f, 0.25f);
            anim.setDuration(900);
            anim.setStartDelay(i * 150L);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            View dot = dots[i];
            anim.addUpdateListener(a -> dot.setAlpha((float) a.getAnimatedValue()));
            anim.start();
            runningAnimators.add(anim);
        }
    }

    private void goToAuth() {
        if (isFinishing()) return;
        startActivity(new Intent(this, AuthActivity.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(navigateRunnable);
        for (Animator a : runningAnimators) a.cancel();
        runningAnimators.clear();
    }

    /** Small helper to avoid implementing every AnimatorListener callback inline. */
    private static class SimpleEndListener implements Animator.AnimatorListener {
        private final Runnable onEnd;
        private boolean cancelled;

        SimpleEndListener(Runnable onEnd) { this.onEnd = onEnd; }

        @Override public void onAnimationStart(Animator animation) { cancelled = false; }
        @Override public void onAnimationCancel(Animator animation) { cancelled = true; }
        @Override public void onAnimationRepeat(Animator animation) {}
        @Override public void onAnimationEnd(Animator animation) {
            if (!cancelled) onEnd.run();
        }
    }
}
