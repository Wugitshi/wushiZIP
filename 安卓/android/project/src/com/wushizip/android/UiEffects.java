package com.wushizip.android;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.app.AlertDialog;
import android.widget.Button;

/** Subtle pointer hover and press feedback shared by the native Android controls. */
final class UiEffects {
    private UiEffects() {}

    static void applyAll(View root) {
        if(root instanceof Button)apply(root);
        if(root instanceof ViewGroup){ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++)applyAll(group.getChildAt(i));}
    }
    static void dialog(AlertDialog dialog) {
        dialog.setOnShowListener(ignored->applyAll(dialog.getWindow().getDecorView()));
    }
    static AlertDialog show(AlertDialog.Builder builder) {AlertDialog dialog=builder.create();dialog(dialog);dialog.show();return dialog;}

    static void apply(View view) {
        if (view == null) return;
        view.setOnHoverListener((target, event) -> {
            if (event.getAction() == MotionEvent.ACTION_HOVER_ENTER) {
                target.animate().scaleX(1.025f).scaleY(1.025f).translationZ(3f).setDuration(120).start();
            } else if (event.getAction() == MotionEvent.ACTION_HOVER_EXIT) {
                target.animate().scaleX(1f).scaleY(1f).translationZ(0f).setDuration(140).start();
            }
            return false;
        });
        view.setOnTouchListener((target, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    target.animate().scaleX(0.97f).scaleY(0.97f).setDuration(75).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    target.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
                    break;
                default:
                    break;
            }
            return false;
        });
    }
}
