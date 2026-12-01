package com.example.final_term.ui.common;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import androidx.annotation.NonNull;
import com.example.final_term.R;

/**
 * Animated full-screen processing overlay that dims (and blurs on Android 12+)
 * the underlying transaction content while blocking user interaction.
 */
public final class TransactionLoadingOverlay {
    private static final float BLUR_RADIUS_PX = 18f;
    private static final long FADE_IN_MS = 200L;
    private static final long FADE_OUT_MS = 160L;

    private final View root;
    private final View card;
    private final View halo;
    private final View[] blurTargets;
    private AnimatorSet pulseAnimator;
    private boolean visible;

    public TransactionLoadingOverlay(@NonNull View overlayRoot, @NonNull View... blurTargets) {
        this.root = overlayRoot;
        this.card = overlayRoot.findViewById(R.id.processing_overlay_card);
        this.halo = overlayRoot.findViewById(R.id.processing_overlay_halo);
        this.blurTargets = blurTargets;
    }

    public void show() {
        if (visible) return;
        visible = true;

        applyBlur(true);
        root.animate().cancel();
        root.setAlpha(0f);
        root.setVisibility(View.VISIBLE);
        root.animate()
                .alpha(1f)
                .setDuration(FADE_IN_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        if (card != null) {
            card.animate().cancel();
            card.setAlpha(0f);
            card.setScaleX(0.94f);
            card.setScaleY(0.94f);
            card.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
        startPulse();
    }

    public void hide() {
        if (!visible && root.getVisibility() != View.VISIBLE) return;
        visible = false;
        stopPulse();
        applyBlur(false);
        root.animate().cancel();
        root.animate()
                .alpha(0f)
                .setDuration(FADE_OUT_MS)
                .withEndAction(() -> {
                    if (!visible) {
                        root.setVisibility(View.GONE);
                    }
                })
                .start();
    }

    public void release() {
        visible = false;
        stopPulse();
        applyBlur(false);
        root.animate().cancel();
        if (card != null) card.animate().cancel();
    }

    private void applyBlur(boolean enable) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        RenderEffect effect = enable
                ? RenderEffect.createBlurEffect(BLUR_RADIUS_PX, BLUR_RADIUS_PX, Shader.TileMode.CLAMP)
                : null;
        for (View target : blurTargets) {
            if (target != null) {
                target.setRenderEffect(effect);
            }
        }
    }

    private void startPulse() {
        stopPulse();
        if (halo == null) return;
        ObjectAnimator scaleX = ObjectAnimator.ofFloat(halo, View.SCALE_X, 0.92f, 1.12f);
        ObjectAnimator scaleY = ObjectAnimator.ofFloat(halo, View.SCALE_Y, 0.92f, 1.12f);
        ObjectAnimator alpha = ObjectAnimator.ofFloat(halo, View.ALPHA, 0.9f, 0.35f);
        for (ObjectAnimator anim : new ObjectAnimator[] { scaleX, scaleY, alpha }) {
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setRepeatMode(ValueAnimator.REVERSE);
        }
        pulseAnimator = new AnimatorSet();
        pulseAnimator.playTogether(scaleX, scaleY, alpha);
        pulseAnimator.setDuration(900L);
        pulseAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
        pulseAnimator.start();
    }

    private void stopPulse() {
        if (pulseAnimator != null) {
            pulseAnimator.cancel();
            pulseAnimator = null;
        }
        if (halo != null) {
            halo.setScaleX(1f);
            halo.setScaleY(1f);
            halo.setAlpha(1f);
        }
    }
}
