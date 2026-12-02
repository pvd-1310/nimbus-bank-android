package com.example.final_term.ui.common;

import android.graphics.Rect;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

/** Applies system bars, cutouts and the keyboard to a full-screen dialog's content. */
public final class FullscreenInsets {
    private FullscreenInsets() { }

    public static void apply(Window window, View content) {
        apply(window, content, null);
    }

    /** Fits a form to its dialog window and hides its bottom actions while editing. */
    public static void apply(Window window, View content, View actionBar) {
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        final int left = content.getPaddingLeft();
        final int top = content.getPaddingTop();
        final int right = content.getPaddingRight();
        final int bottom = content.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
            view.setPadding(left + safe.left, top + safe.top, right + safe.right,
                    bottom + Math.max(safe.bottom, keyboard.bottom));
            if (actionBar != null) {
                boolean imeVisible = isKeyboardVisible(insets);
                actionBar.setVisibility(imeVisible ? View.GONE : View.VISIBLE);
                if (imeVisible) revealFocusedView(content);
            }
            return insets;
        });
        ViewCompat.requestApplyInsets(content);
    }

    /** Hides a floating bottom action bar while the soft keyboard is open so it never covers focused inputs. */
    public static void hideOnKeyboard(View root, View target) {
        if (root == null || target == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            target.setVisibility(isKeyboardVisible(insets) ? View.GONE : View.VISIBLE);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    public static boolean isKeyboardVisible(WindowInsetsCompat insets) {
        return insets != null && (insets.isVisible(WindowInsetsCompat.Type.ime())
                || insets.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0);
    }

    public static void revealFocusedView(View root) {
        root.post(() -> {
            View focused = root.findFocus();
            if (focused != null && focused != root) {
                focused.requestRectangleOnScreen(new Rect(0, 0, focused.getWidth(), focused.getHeight()), false);
            }
        });
    }
}
