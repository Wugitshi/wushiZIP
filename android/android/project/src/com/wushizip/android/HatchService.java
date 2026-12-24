package com.wushizip.android;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import dev.hatchzip.app.engine.Native;

/** Keeps the native run visible and requests a journaled pause when Android stops the service. */
public final class HatchService extends Service {
    private static volatile String activeRun;
    public static void begin(Context context,String run){activeRun=run;Intent intent=new Intent(context,HatchService.class).putExtra("run",run);context.startForegroundService(intent);}
    public static void end(Context context){activeRun=null;context.stopService(new Intent(context,HatchService.class));}
    public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null&&"pause".equals(intent.getAction())){pause();stopSelf();return START_NOT_STICKY;}
        if(intent!=null)activeRun=intent.getStringExtra("run");
        NotificationManager manager=getSystemService(NotificationManager.class);manager.createNotificationChannel(new NotificationChannel("archive-progress","归档续解压",NotificationManager.IMPORTANCE_LOW));
        Intent stop=new Intent(this,HatchService.class).setAction("pause");
        PendingIntent pause=PendingIntent.getService(this,1,stop,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,ArchiveToolsActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification notification=new Notification.Builder(this,"archive-progress").setContentTitle("wushiZIP 正在续解压").setContentText("进度会保存；可暂停后继续。勿删除恢复记录或卸载应用。").setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setContentIntent(open).addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"暂停",pause).build()).build();
        if(Build.VERSION.SDK_INT>=29)startForeground(172,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);else startForeground(172,notification);
        return START_NOT_STICKY;
    }
    private void pause(){String run=activeRun;if(run!=null)try{Native.cancel(run);}catch(Throwable ignored){}}
    public void onTimeout(int startId,int type){pause();stopSelf();}
    public void onDestroy(){pause();super.onDestroy();}
    public IBinder onBind(Intent intent){return null;}
}
