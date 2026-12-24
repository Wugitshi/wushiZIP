package com.wushizip.android;

import android.graphics.Typeface;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

/** Password visibility changes retain text input, IME composition and the caret. */
final class PasswordFields {
    private PasswordFields() {}
    static void configure(EditText field) {
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setTypeface(Typeface.DEFAULT);
        field.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        field.setTransformationMethod(PasswordTransformationMethod.getInstance());
    }
    static boolean toggle(EditText field) {
        int start=field.getSelectionStart(), end=field.getSelectionEnd();
        boolean visible=field.getTransformationMethod()==null;
        field.setTransformationMethod(visible?PasswordTransformationMethod.getInstance():null);
        field.setTypeface(Typeface.DEFAULT);
        field.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        if(start>=0&&end>=0)field.setSelection(Math.min(start,field.length()),Math.min(end,field.length()));
        return !visible;
    }
}
