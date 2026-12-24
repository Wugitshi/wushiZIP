package com.wushizip.android;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.graphics.Color;
import android.widget.*;
import android.view.View;
import com.wushizip.core.*;
import dev.hatchzip.app.engine.Native;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Folder-like archive browsing plus independent, journaled HatchZip tasks. */
public final class ArchiveToolsActivity extends Activity {
    private static final int PICK=1,OUTPUT=2;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean stop=new AtomicBoolean();
    private final List<Button> actions=new ArrayList<>();
    private Uri source;private String displayName="",folder="";private volatile String run;private volatile long handle;
    private File staged;private boolean busy;
    private final ArrayList<String> completedSources=new ArrayList<>();
    private File nativeResults(){File parent=new File(getNoBackupFilesDir(),"hatchzip-results");parent.mkdirs();return parent;}
    private final List<ArchiveCatalog.Entry> entries=new ArrayList<>(),shown=new ArrayList<>();
    private EditText password,filter;private TextView status,sourceLabel;private ListView list;private ProgressBar progress;
    private Button pause;private Spinner mode;private android.content.SharedPreferences prefs;
    private int dp(int value){return (int)(value*getResources().getDisplayMetrics().density+.5f);}
    private LinearLayout column(){LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);return row;}
    private TextView label(String value){TextView view=new TextView(this);view.setText(value);view.setPadding(0,dp(5),0,dp(5));return view;}
    private Button action(LinearLayout parent,String text,Runnable click){Button button=new Button(this);button.setText(text);button.setAllCaps(false);UiEffects.apply(button);button.setOnClickListener(v->{if(!busy)click.run();});parent.addView(button);actions.add(button);return button;}
    public void onCreate(Bundle state){
        super.onCreate(state);prefs=getSharedPreferences("settings",MODE_PRIVATE);
        LinearLayout root=column();root.setPadding(dp(16),dp(10),dp(16),dp(10));root.setBackgroundColor(Color.rgb(243,246,251));setContentView(root);
        root.addView(label("归档浏览 · 空间回收 · 恢复与续解压"));sourceLabel=label("选择一个归档");root.addView(sourceLabel);
        LinearLayout buttons=new LinearLayout(this);root.addView(buttons);action(buttons,"选择归档",this::pick);action(buttons,"输出目录",this::pickOutput);action(buttons,"未完成任务",this::pending);
        password=new EditText(this);password.setHint("已知归档密码（不自动尝试密码本）");PasswordFields.configure(password);LinearLayout secret=new LinearLayout(this);secret.addView(password,new LinearLayout.LayoutParams(0,-2,1));Button show=new Button(this);show.setText("显示");secret.addView(show);show.setOnClickListener(v->show.setText(PasswordFields.toggle(password)?"隐藏":"显示"));root.addView(secret);
        mode=new Spinner(this);mode.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"保留原包，可暂停后继续","边解压边回收空间（会消耗原包）"}));root.addView(mode);
        LinearLayout operations=new LinearLayout(this);root.addView(operations);action(operations,"浏览目录",this::load);action(operations,"开始 / 继续",this::start);action(operations,"损坏ZIP恢复",this::salvage);
        LinearLayout navigation=new LinearLayout(this);root.addView(navigation);action(navigation,"上级",()->{String value=folder.endsWith("/")?folder.substring(0,folder.length()-1):folder;int at=value.lastIndexOf('/');folder=at<0?"":value.substring(0,at+1);refresh();});action(navigation,"提取所选",()->extract(false));action(navigation,"打开所选",()->extract(true));
        filter=new EditText(this);filter.setHint("当前目录筛选；点文件夹进入，长按可选中文件夹");root.addView(filter);filter.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int d){}public void onTextChanged(CharSequence s,int a,int b,int c){refresh();}public void afterTextChanged(android.text.Editable s){}});
        list=new ListView(this);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));list.setOnItemClickListener((parent,view,index,id)->{ArchiveCatalog.Entry item=shown.get(index);if(item.directory){folder=item.path+"/";filter.setText("");refresh();}});list.setOnItemLongClickListener((parent,view,index,id)->{list.setItemChecked(index,!list.isItemChecked(index));return true;});
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);root.addView(progress);pause=new Button(this);pause.setText("暂停（保留进度）");pause.setEnabled(false);pause.setOnClickListener(v->{stop.set(true);String active=run;if(active!=null)try{Native.cancel(active);}catch(Throwable ignored){}status.setText("正在暂停，恢复记录会保留");});root.addView(pause);
        status=label("浏览不会完整解压。空间回收会改写原包，请保留恢复记录；卸载软件会丢失续解压记录。");root.addView(status);
        String uri=getIntent().getStringExtra("source");if(uri!=null){source=Uri.parse(uri);displayName=getIntent().getStringExtra("name");sourceLabel.setText(displayName);}password.setText(getIntent().getStringExtra("password"));
        try{answer(Native.init(new File(getNoBackupFilesDir(),"hatchzip").getAbsolutePath()));}catch(Throwable error){status.setText("原生续解压组件不可用："+error.getMessage());}
    }
    private static Object answer(String text)throws Exception{JSONObject object=new JSONObject(text);if(object.has("err"))throw new IOException(object.getJSONObject("err").optString("message","组件错误"));return object.opt("ok");}
    private String tool(){return new File(getApplicationInfo().nativeLibraryDir,"lib7zrunner.so").getAbsolutePath();}
    private void pick(){Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(intent,PICK);}
    private void pickOutput(){Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(intent,OUTPUT);}
    protected void onActivityResult(int request,int result,Intent intent){super.onActivityResult(request,result,intent);if(result!=RESULT_OK||intent==null||intent.getData()==null)return;Uri uri=intent.getData();try{getContentResolver().takePersistableUriPermission(uri,intent.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));}catch(SecurityException ignored){}if(request==OUTPUT){prefs.edit().putString("output",uri.toString()).apply();status.setText("已选择系统输出目录，可开始任务");}else if(request==PICK){source=uri;displayName=name(uri);clearStaged();entries.clear();folder="";sourceLabel.setText(displayName);refresh();}}
    private String name(Uri uri){try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(cursor!=null&&cursor.moveToFirst())return cursor.getString(0);}catch(Exception ignored){}return "archive";}
    private void busy(boolean value){busy=value;for(Button button:actions)button.setEnabled(!value);mode.setEnabled(!value);password.setEnabled(!value);pause.setEnabled(value);progress.setIndeterminate(value);}
    private interface Work{void run()throws Exception;}
    private void work(Work work){if(busy)return;stop.set(false);busy(true);worker.execute(()->{try{work.run();}catch(Throwable error){message((stop.get()?"已暂停。":"未完成：")+error.getMessage()+"；原包和恢复记录请保留");}finally{if(isFinishing())clearStaged();runOnUiThread(()->busy(false));}});}
    private void message(String text){runOnUiThread(()->status.setText(text));}
    private void requireSource()throws IOException{if(source==null)throw new IOException("请先选择归档");}
    private File staged()throws Exception{
        requireSource();if(staged!=null&&staged.isFile())return staged;File root=new File(getCacheDir(),"archive-browse/"+UUID.randomUUID());root.mkdirs();String safe=new File(displayName.replace('\\','/')).getName();if(safe.isEmpty()||safe.equals(".")||safe.equals(".."))safe="archive";File file=new File(root,safe);boolean complete=false;
        try(InputStream input=getContentResolver().openInputStream(source);OutputStream output=new BufferedOutputStream(new FileOutputStream(file))){if(input==null)throw new IOException("无法读取来源");byte[] buffer=new byte[1024*1024];int count;while((count=input.read(buffer))!=-1){if(stop.get())throw new InterruptedIOException("已取消");output.write(buffer,0,count);}complete=true;}finally{if(!complete)ArchiveEngine.remove(root);}staged=file;return file;
    }
    private void load(){final String pwd=password.getText().toString();work(()->{List<ArchiveCatalog.Entry> loaded=ArchiveCatalog.list(tool(),staged(),pwd,stop::get);runOnUiThread(()->{entries.clear();entries.addAll(loaded);folder="";refresh();status.setText("/ · "+entries.size()+" 个条目，仅建立目录，未完整解压");});});}
    private void refresh(){if(list==null)return;shown.clear();shown.addAll(ArchiveCatalog.children(entries,folder,filter.getText().toString()));List<String> labels=new ArrayList<>();for(ArchiveCatalog.Entry item:shown)labels.add((item.directory?"📁 ":"")+item.name()+(item.directory?"":String.format(Locale.ROOT," · %.1f MiB",item.size/1048576.0))+(item.link?" [链接]":""));list.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_multiple_choice,labels));}
    private void extract(boolean open){
        List<ArchiveCatalog.Entry> chosen=new ArrayList<>();for(int i=0;i<shown.size();i++)if(list.isItemChecked(i))chosen.add(shown.get(i));
        if(chosen.isEmpty()){message("请先勾选条目；长按可选择文件夹");return;}if(open&&(chosen.size()!=1||chosen.get(0).directory)){message("打开预览时请选择单个文件");return;}
        if(open){String path=chosen.get(0).path.toLowerCase(Locale.ROOT);if(!path.matches(".*\\.(txt|md|json|xml|csv|log|pdf|png|jpg|jpeg|gif|bmp|webp|mp3|mp4|mkv|wav|flac|ogg|mov)$")){message("此文件类型请先提取，再从文件管理器打开");return;}if(chosen.get(0).size>512L*1024*1024){new AlertDialog.Builder(this).setMessage("文件超过512 MiB，预览会占用相应空间。继续？").setPositiveButton("继续",(d,w)->extractChosen(chosen,true)).setNegativeButton("取消",null).show();return;}}
        extractChosen(chosen,open);
    }
    private void extractChosen(List<ArchiveCatalog.Entry> chosen,boolean open){
        if(!open&&prefs.getString("output","").isEmpty()){pickOutput();return;}String pwd=password.getText().toString();List<ArchiveCatalog.Entry> catalog=new ArrayList<>(entries);
        work(()->{File results=new File(getFilesDir(),"results");results.mkdirs();File output=ArchiveCatalog.extract(tool(),staged(),catalog,chosen,pwd,results,stop::get);
            if(open){File target=new File(output,chosen.get(0).path);String relative=target.getCanonicalPath().substring(results.getCanonicalPath().length()+1);Uri.Builder builder=new Uri.Builder().scheme("content").authority("com.wushizip.android.results");for(String segment:relative.split("/"))builder.appendPath(segment);Uri uri=builder.build();runOnUiThread(()->{try{startActivity(Intent.createChooser(new Intent(Intent.ACTION_VIEW).setDataAndType(uri,ResultStorage.mime(target.getName())).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"打开归档文件"));}catch(Exception error){message(error.getMessage());}});message("只提取了所选文件；可在查看结果中导出。");}
            else{export(output);message("所选内容已保存到系统目录，原包保留");}
        });
    }
    private void export(File output)throws Exception{ResultStorage storage=new ResultStorage(this);Uri parent=storage.outputParent(prefs.getString("output",""),source);Uri saved=storage.export(output,parent,stop::get);if(!prefs.edit().putString("lastExportedResult",saved.toString()).commit())throw new IOException("位置保存失败，应用内副本已保留");ResultDelivery.release(new File(getFilesDir(),"results"),output);message("结果位置："+saved);}
    private void completed(){String value=source.toString();if(!completedSources.contains(value))completedSources.add(value);runOnUiThread(()->setResult(RESULT_OK,new Intent().putStringArrayListExtra("completedSources",new ArrayList<>(completedSources))));}
    private void exportNative(String key,File output)throws Exception{
        String marker="hatchzip-exported-"+key;
        if(!key.matches("[a-zA-Z0-9_-]+"))throw new IOException("无效的续导出任务编号");
        File ledger=new File(nativeResults(),key+".export-log");
        if(prefs.getString(marker,"").isEmpty()){
            ResultStorage storage=new ResultStorage(this);Uri parent=storage.outputParent(prefs.getString("output",""),source);
            Uri saved;
            try(NativeExportJournal journal=new NativeExportJournal(ledger)){saved=new ResumableDelivery<Uri>(storage,journal,stop::get).export(output,parent);}
            if(!prefs.edit().putString("lastExportedResult",saved.toString()).putString(marker,saved.toString()).commit())throw new IOException("结果已导出，但位置保存失败；原生结果与恢复记录保留");
        }
        answer(Native.finish(key));
        // A crash before finish leaves both the finished record and complete
        // local result. After finish, this copy is safe to remove.
        ResultDelivery.release(nativeResults(),output);
        ledger.delete();
        prefs.edit().remove(marker).apply();
    }
    private void verifyOutput()throws Exception{ResultStorage storage=new ResultStorage(this);Uri parent=storage.outputParent(prefs.getString("output",""),source);if(parent==null)throw new IOException("请先授权系统输出目录");Uri probe=storage.create(parent,".wushiZIP-write-check-"+UUID.randomUUID(),false);if(probe==null)throw new IOException("输出目录不可写");try(OutputStream stream=storage.open(probe)){if(stream==null)throw new IOException("输出目录无法写入");stream.write(0);stream.flush();}finally{storage.delete(probe);}}
    private void start(){
        if(source==null){pick();return;}if(prefs.getString("output","").isEmpty()){pickOutput();return;}boolean selectedReclaim=mode.getSelectedItemPosition()==1;
        try{JSONArray records=(JSONArray)answer(Native.listRuns());for(int i=0;i<records.length();i++){JSONObject item=records.getJSONObject(i);if(source.toString().equals(item.optString("documentUri"))&&!item.optBoolean("finished"))selectedReclaim=item.optBoolean("inPlace");}}catch(Exception error){message(error.getMessage());return;}
        final boolean reclaim=selectedReclaim;String pwd=password.getText().toString();
        if(reclaim)new AlertDialog.Builder(this).setTitle("确认回收原包空间").setMessage("原包会在解压过程中被改写并逐步清空。暂停后必须保留应用与恢复记录，才能继续或恢复剩余压缩包。请仅对可重新获取的归档使用。确认处理这份文件？").setPositiveButton("启用并处理",(d,w)->begin(reclaim,pwd,null)).setNegativeButton("取消",null).show();else begin(false,pwd,null);
    }
    private void begin(boolean reclaim,String pwd,JSONObject previous){work(()->{
        requireSource();String output;JSONArray recorded=(JSONArray)answer(Native.listRuns());JSONObject existing=previous;for(int i=0;i<recorded.length();i++){JSONObject item=recorded.getJSONObject(i);if(source.toString().equals(item.optString("documentUri")))existing=item;}
        verifyOutput();
        if(existing!=null&&existing.optBoolean("finished")&&!existing.optBoolean("started")){answer(Native.finish(existing.getString("run")));existing=null;}
        output=existing==null?new File(nativeResults(),"续解压-"+UUID.randomUUID()).getAbsolutePath():existing.getString("outputDir");
        if(existing!=null&&existing.optBoolean("finished")){File result=new File(output);exportNative(existing.getString("run"),result);completed();message("已完成任务的结果已补导出；原包若已清空，请从文件管理器检查后移除");return;}
        boolean inPlace=existing==null?reclaim:existing.optBoolean("inPlace");
        try(ParcelFileDescriptor descriptor=getContentResolver().openFileDescriptor(source,inPlace?"rw":"r")){if(descriptor==null)throw new IOException("无法打开归档");boolean primary=primary(descriptor);JSONObject opened=(JSONObject)answer(Native.open(descriptor.detachFd(),source.toString(),displayName,primary));handle=opened.getLong("handle");}
        try{
            JSONObject plan=(JSONObject)answer(Native.plan(handle,output,pwd,false));if(plan.getLong("needed")>plan.getLong("free"))throw new IOException("空间不足，需要"+plan.getLong("needed")+"字节");if(reclaim&&plan.optBoolean("archiveKeptWhole"))message("此来源不支持原地回收，将保留原包并使用完整输出空间");
            run=(String)answer(Native.start(handle,output,pwd,prefs.getString("output",""),false));
            try{HatchService.begin(this,run);}catch(RuntimeException denied){answer(Native.cancel(run));throw new IOException("系统拒绝后台服务，任务已请求暂停",denied);}
            JSONObject state;do{state=(JSONObject)answer(Native.progress(run));long total=state.optLong("bytesTotal"),done=state.optLong("bytesDone"),freed=state.optLong("bytesFreed");message(String.format(Locale.ROOT,"%.1f%% · 已回收 %.1f MiB",total==0?0:done*100.0/total,freed/1048576.0));if(stop.get())answer(Native.cancel(run));if(!"Running".equals(state.optString("state")))break;Thread.sleep(200);}while(true);
            if(!"Finished".equals(state.getString("state")))throw new IOException(state.has("error")&&!state.isNull("error")?state.getJSONObject("error").optString("message"): "任务已暂停，可在未完成任务中继续");
            // Export first. If this fails, the finished native record and complete output remain recoverable.
            if(stop.get())throw new InterruptedIOException("原生解压已完成，结果保留待补导出");exportNative(run,new File(output));
            if(state.optBoolean("archiveEmptied"))deleteEmpty(state.optLong("archiveInode"));
            completed();message("已保存到系统目录，任务已完成");
        }finally{HatchService.end(this);if(handle!=0){Native.release(handle);handle=0;}run=null;}
    });}
    private boolean primary(ParcelFileDescriptor file){try{String path=android.system.Os.readlink("/proc/self/fd/"+file.getFd());return path.startsWith("/storage/emulated/")||path.matches("^/mnt/(user|pass_through|installer|androidwritable)/[0-9]+/emulated/.*")||path.startsWith("/data/media/");}catch(Exception error){return false;}}
    private void deleteEmpty(long inode){try(ParcelFileDescriptor file=getContentResolver().openFileDescriptor(source,"r")){if(file==null)return;android.system.StructStat stat=android.system.Os.fstat(file.getFileDescriptor());if(inode!=0&&stat.st_ino==inode&&stat.st_size==0&&DocumentsContract.isDocumentUri(this,source))DocumentsContract.deleteDocument(getContentResolver(),source);}catch(Exception error){message("结果已保存，已清空的原包请从文件管理器检查后移除");}}
    private void salvage(){if(source==null){pick();return;}if(prefs.getString("output","").isEmpty()){pickOutput();return;}new AlertDialog.Builder(this).setTitle("只读恢复损坏 ZIP").setMessage("只恢复仍可解码且CRC正确的条目，不修改原包；加密或已丢失的数据无法修复。扫描期间请等待，结束后输出缺失条目报告。").setPositiveButton("开始恢复",(d,w)->work(()->{runOnUiThread(()->pause.setEnabled(false));File results=new File(getFilesDir(),"results");results.mkdirs();File output=new File(results,"ZIP恢复-"+UUID.randomUUID());JSONObject report=(JSONObject)answer(HatchRecovery.salvage(staged().getAbsolutePath(),output.getAbsolutePath()));export(output);message("已恢复"+report.getLong("files")+"个文件；"+(report.optBoolean("complete")?"目录完整":"部分内容无法恢复，详见输出报告"));})).setNegativeButton("取消",null).show();}
    private void pending(){
        try{
            JSONArray records=(JSONArray)answer(Native.listRuns());
            if(records.length()==0){message("没有未完成的原生任务。普通导出失败结果可在主界面查看结果中补导出。");return;}
            String[] labels=new String[records.length()];for(int i=0;i<labels.length;i++)labels[i]=records.getJSONObject(i).getString("displayName");
            new AlertDialog.Builder(this).setTitle("选择未完成任务").setItems(labels,(d,index)->{
                try{
                    JSONObject item=records.getJSONObject(index);clearStaged();entries.clear();folder="";refresh();
                    source=Uri.parse(item.getString("documentUri"));displayName=item.getString("displayName");sourceLabel.setText(displayName);
                    new AlertDialog.Builder(this).setItems(new String[]{"继续 / 补导出","恢复剩余压缩包并停止任务"},(dialog,choice)->{
                        if(choice==0)begin(item.optBoolean("inPlace"),password.getText().toString(),item);else restore(item);
                    }).show();
                }catch(Exception error){message(error.getMessage());}
            }).show();
        }catch(Throwable error){message(error.getMessage());}
    }
    private void restore(JSONObject item){new AlertDialog.Builder(this).setTitle("恢复剩余压缩包").setMessage("将尚未取出的内容恢复为标准归档，并结束此任务。已取出且未改动的文件可能被重新收回归档，请先确认。").setPositiveButton("恢复",(d,w)->{String pwd=password.getText().toString();work(()->{try(ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(source,item.optBoolean("inPlace")?"rw":"r")){if(fd==null)throw new IOException("无法打开来源");boolean isPrimary=primary(fd);JSONObject opened=(JSONObject)answer(Native.open(fd.detachFd(),source.toString(),displayName,isPrimary));long id=opened.getLong("handle");try{Object report=answer(Native.restoreWith(item.getString("run"),pwd));message("恢复完成："+report);}finally{Native.release(id);}}});}).setNegativeButton("取消",null).show();}
    public void onBackPressed(){if(busy){message("请先暂停任务，等待进度保存后返回");return;}super.onBackPressed();}
    private void clearStaged(){if(staged!=null){ArchiveEngine.remove(staged.getParentFile());staged=null;}}
    protected void onDestroy(){if(isFinishing()){stop.set(true);if(run!=null)try{Native.cancel(run);}catch(Throwable ignored){}worker.shutdown();if(!busy)clearStaged();}super.onDestroy();}
}
