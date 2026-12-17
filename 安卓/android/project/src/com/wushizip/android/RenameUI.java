package com.wushizip.android;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.provider.*;
import android.widget.*;
import com.wushizip.core.ArchiveRename;
import java.io.*;
import java.util.*;

final class RenameUI {
    static final class Renamed{final int index;final Uri before,after;final String name;Renamed(int index,Uri before,Uri after,String name){this.index=index;this.before=before;this.after=after;this.name=name;}}
    static void show(Activity activity,SharedPreferences prefs){LinearLayout fields=new LinearLayout(activity);fields.setOrientation(1);fields.setPadding(24,16,24,16);CheckBox enabled=new CheckBox(activity);enabled.setText("完整解压成功后自动更改原压缩包名称");enabled.setChecked(prefs.getBoolean("rename",false));EditText template=new EditText(activity),time=new EditText(activity);template.setText(prefs.getString("renameTemplate","{}（）"));template.setHint("{}（） 或 {}（）【】");time.setText(prefs.getString("renameTime","yyyy-MM-dd HH-mm-ss"));time.setHint("时间格式");TextView note=new TextView(activity);note.setText("{} 原名，（）/() 成功密码，【】完成时间。也支持 {name}、{password}、{time}、{duration}。原扩展名与分卷保留。使用密码占位符会把密码写入文件名。来源无写权限时只解压并提示，默认关闭。");for(android.view.View view:Arrays.asList(enabled,template,time,note))fields.addView(view);UiEffects.show(new AlertDialog.Builder(activity).setTitle("解压后改名").setView(fields).setNegativeButton("取消",null).setPositiveButton("保存",(d,w)->{try{ArchiveRename.render(template.getText().toString(),"示例","",new Date(),0,time.getText().toString());prefs.edit().putBoolean("rename",enabled.isChecked()).putString("renameTemplate",template.getText().toString()).putString("renameTime",time.getText().toString()).apply();}catch(Exception error){Toast.makeText(activity,error.getMessage(),Toast.LENGTH_LONG).show();}}));}
    static List<Renamed> apply(Activity activity,List<Uri> selected,List<File> files,File input,String template,String password,double seconds,String timeFormat)throws Exception{
        Map<File,String> names=ArchiveRename.plan(files,input,template,password,new Date(),seconds,timeFormat);List<Renamed> staged=new ArrayList<>(),published=new ArrayList<>();List<String> originals=new ArrayList<>();
        try{for(Map.Entry<File,String> entry:names.entrySet()){int index=files.indexOf(entry.getKey());if(index<0)throw new IOException("无法定位原始文件");Uri uri=selected.get(index);if(!DocumentsContract.isDocumentUri(activity,uri))throw new IOException("此来源不支持重命名，请通过系统文件选择器重新授权");Uri temporary=DocumentsContract.renameDocument(activity.getContentResolver(),uri,".wushizip-rename-"+UUID.randomUUID());if(temporary==null)throw new IOException("来源没有改名权限");originals.add(entry.getKey().getName());staged.add(new Renamed(index,uri,temporary,entry.getValue()));}
            for(Renamed entry:staged){Uri target=DocumentsContract.renameDocument(activity.getContentResolver(),entry.after,entry.name);if(target==null)throw new IOException("无法更改来源名称");published.add(new Renamed(entry.index,entry.before,target,entry.name));try(android.database.Cursor cursor=activity.getContentResolver().query(target,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(cursor!=null&&cursor.moveToFirst()&&!entry.name.equals(cursor.getString(0)))throw new IOException("来源存在同名文件");}}return published;
        }catch(Exception error){for(int i=0;i<staged.size();i++){Renamed entry=staged.get(i);Uri current=i<published.size()?published.get(i).after:entry.after;try{DocumentsContract.renameDocument(activity.getContentResolver(),current,originals.get(i));}catch(Exception ignored){}}throw new IOException("解压已完成，但来源无法改名；请检查写入授权或同名文件");}
    }
}
