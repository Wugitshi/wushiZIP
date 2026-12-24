package com.wushizip.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.widget.*;
import com.wushizip.core.ChecksumService;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class ChecksumUI {
    private ChecksumUI() {}
    static void show(Activity activity, List<Uri> sources, List<String> names) {
        if (sources == null || sources.isEmpty()) { Toast.makeText(activity, "请先添加要计算校验码的文件", Toast.LENGTH_LONG).show(); return; }
        List<Uri> selected = new ArrayList<>(sources);
        List<String> labels = new ArrayList<>(names);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        ProgressDialog progress = new ProgressDialog(activity);
        progress.setTitle("快速计算校验码");
        progress.setMessage("准备读取文件…");
        progress.setIndeterminate(true);
        progress.setCancelable(false);
        progress.setButton(DialogInterface.BUTTON_NEGATIVE, "取消", (dialog, which) -> cancelled.set(true));
        progress.show();
        new Thread(() -> {
            StringBuilder report = new StringBuilder();
            try {
                for (int i = 0; i < selected.size(); i++) {
                    if (cancelled.get()) throw new java.io.InterruptedIOException("已取消");
                    final int index = i;
                    activity.runOnUiThread(() -> progress.setMessage("正在读取：" + labels.get(index)));
                    LinkedHashMap<String,String> values;
                    try (InputStream input = activity.getContentResolver().openInputStream(selected.get(i))) {
                        values = ChecksumService.calculate(input, cancelled::get, null);
                    }
                    report.append(labels.get(i)).append((char)10);
                    for (Map.Entry<String,String> entry : values.entrySet()) report.append(entry.getKey()).append("  ").append(entry.getValue()).append((char)10);
                    report.append((char)10);
                }
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    TextView output = new TextView(activity);
                    output.setText(report.toString());
                    output.setTextIsSelectable(true);
                    output.setTextSize(13);
                    output.setPadding(32, 24, 32, 24);
                    ScrollView scroll = new ScrollView(activity); scroll.addView(output);
                    new AlertDialog.Builder(activity).setTitle("文件校验码").setView(scroll).setPositiveButton("关闭", null).show();
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    if (!cancelled.get()) new AlertDialog.Builder(activity).setTitle("校验码计算失败").setMessage(error.getMessage()).setPositiveButton("关闭", null).show();
                });
            }
        }, "wushiZIP-checksum").start();
    }
}
