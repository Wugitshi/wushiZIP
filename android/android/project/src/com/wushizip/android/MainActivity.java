package com.wushizip.android;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import com.wushizip.core.*;
import org.json.*;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final int PICK=10,OUTPUT=11,IMPORT=12,FOLDER=14,COVER=15,ARCHIVE_TOOLS=16;
    private final List<Uri> inputs=new ArrayList<>();
    private final List<String> inputNames=new ArrayList<>();
    private final List<PasswordItem> passwords=new ArrayList<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final AtomicBoolean cancelled=new AtomicBoolean(false);
    private PasswordStore store;
    private SharedPreferences prefs;
    private TextView fileText,outputText,status;
    private EditText password,encPassword,logView;
    private CheckBox recursive,useBook,autoEncoding,deleteOriginal,cleanExpanded;
    private static final class InputPassword{String archive="",enc="";boolean save;}
    private final Map<Uri,InputPassword> inputPasswords=new HashMap<>();
    private Spinner encoding;
    private ProgressBar progress;
    private Button start,cancel,add,chooseOutput,manage;
    private File lastResult;
    private Uri lastExternalResult;
    private boolean resumeAfterOutput;
    private final Map<String,List<Uri>> pendingCompletedInputs=new HashMap<>();
    private Uri coverUri;
    private Button compress;
    private boolean busy;
    private final List<String> charsets=new ArrayList<>();
    private int dp(int value){return (int)(value*getResources().getDisplayMetrics().density+.5f);}
    private LinearLayout column(){LinearLayout view=new LinearLayout(this);view.setOrientation(LinearLayout.VERTICAL);return view;}
    private TextView text(String content,int size,int color){TextView view=new TextView(this);view.setText(content);view.setTextSize(size);view.setTextColor(color);view.setPadding(0,dp(4),0,dp(4));return view;}
    private GradientDrawable background(int color,int radius){GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;}
    private LinearLayout card(LinearLayout parent,String title){LinearLayout card=column();card.setPadding(dp(16),dp(12),dp(16),dp(14));card.setBackground(background(Color.WHITE,12));LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.setMargins(dp(16),dp(12),dp(16),0);parent.addView(card,p);TextView heading=text(title,17,Color.rgb(19,35,74));heading.setTypeface(null,Typeface.BOLD);card.addView(heading);return card;}
    private Button button(String label){Button button=new Button(this);button.setText(label);button.setTextSize(13);button.setAllCaps(false);UiEffects.apply(button);return button;}
    private EditText passwordField(String hint){EditText input=new EditText(this);input.setHint(hint);input.setTextSize(14);PasswordFields.configure(input);return input;}
    private LinearLayout passwordRow(EditText input){
        LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(input,new LinearLayout.LayoutParams(0,-2,1));Button toggle=button("显示密码");
        row.addView(toggle,new LinearLayout.LayoutParams(-2,-2));toggle.setOnClickListener(v->{
            if(!input.isEnabled())return;toggle.setText(PasswordFields.toggle(input)?"隐藏密码":"显示密码");input.requestFocus();
        });return row;
    }
    protected void onCreate(Bundle state){super.onCreate(state);prefs=getSharedPreferences("settings",MODE_PRIVATE);store=new PasswordStore(this);try{passwords.addAll(store.load());}catch(Exception error){Toast.makeText(this,"密码本读取失败："+error.getMessage(),Toast.LENGTH_LONG).show();}createView();restoreResults();receive(getIntent());}
    protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);receive(intent);}
    private void createView(){
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);LinearLayout page=column();page.setBackgroundColor(Color.rgb(243,246,251));scroll.addView(page);setContentView(scroll);
        LinearLayout header=column();header.setPadding(dp(20),dp(18),dp(20),dp(18));header.setBackgroundColor(Color.rgb(19,35,74));page.addView(header);TextView title=text("wushiZIP",29,Color.WHITE);title.setTypeface(null,Typeface.BOLD);header.addView(title);header.addView(text("一键解压 · 隐写 / Apate 还原 · ENC 解密",13,Color.rgb(182,201,241)));
        LinearLayout files=card(page,"01  添加需要处理的文件");LinearLayout actions=new LinearLayout(this);add=button("添加文件");Button clear=button("清空");Button folder=button("压缩文件夹");actions.addView(folder,new LinearLayout.LayoutParams(0,-2,1));folder.setOnClickListener(v->{if(!busy){Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);startActivityForResult(intent,FOLDER);}});actions.addView(add,new LinearLayout.LayoutParams(0,-2,1));actions.addView(clear,new LinearLayout.LayoutParams(0,-2,1));files.addView(actions);fileText=text("从文件管理器打开，或通过分享发送到 wushiZIP。分卷请同时选择全部卷。",13,Color.rgb(71,85,105));files.addView(fileText);Button checksum=button("快速查看校验码");files.addView(checksum);checksum.setOnClickListener(v->{if(!busy)ChecksumUI.show(this,inputs,inputNames);});Button archiveTools=button("浏览归档 / 空间回收 / 恢复续解压");files.addView(archiveTools);archiveTools.setOnClickListener(v->{if(!busy)openArchiveTools();});Button perFile=button("为单个文件设置密码");files.addView(perFile);perFile.setOnClickListener(v->{if(!busy)chooseInputPassword();});add.setOnClickListener(v->pickFiles());clear.setOnClickListener(v->{if(!busy){inputs.clear();inputNames.clear();inputPasswords.clear();refreshFiles();}});
        LinearLayout options=card(page,"02  设置与常用密码本");chooseOutput=button("选择输出目录");options.addView(chooseOutput);outputText=text("未选择：保存到压缩包所在目录；无目录权限时先选择输出文件夹。",12,Color.rgb(100,116,139));options.addView(outputText);refreshOutput();chooseOutput.setOnClickListener(v->pickOutput(false));
        password=passwordField("统一密码（可留空）");encPassword=passwordField("ENC 独立密码（不同时填写）");options.addView(passwordRow(password));options.addView(passwordRow(encPassword));Button cover=button("选择 MP4/MKV 封面（可选）");options.addView(cover);cover.setOnClickListener(v->{if(!busy){Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.setType("video/*");intent.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(intent,COVER);}});useBook=new CheckBox(this);useBook.setText("根据密码本自动尝试（"+passwords.size()+" 条）");useBook.setChecked(prefs.getBoolean("book",true));options.addView(useBook);manage=button("管理常用密码本");options.addView(manage);Button rename=button("解压后改名设置");options.addView(rename);rename.setOnClickListener(v->{if(!busy)RenameUI.show(this,prefs);});manage.setOnClickListener(v->managePasswords());
        options.addView(text("密码编码",13,Color.rgb(71,85,105)));buildCharsets();encoding=new Spinner(this);encoding.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,charsets));int selected=charsets.indexOf(prefs.getString("encoding","UTF-8"));encoding.setSelection(Math.max(0,selected));options.addView(encoding);autoEncoding=new CheckBox(this);autoEncoding.setText("自动尝试常用编码");autoEncoding.setChecked(prefs.getBoolean("autoEncoding",false));options.addView(autoEncoding);recursive=new CheckBox(this);recursive.setText("自动继续解压内层文件");recursive.setChecked(prefs.getBoolean("recursive",true));options.addView(recursive);deleteOriginal=new CheckBox(this);deleteOriginal.setText("慎用：完整解压并导出成功后删除原压缩包");deleteOriginal.setChecked(false);options.addView(deleteOriginal);cleanExpanded=new CheckBox(this);cleanExpanded.setText("慎用：完整成功后清理解压结果中的中间压缩包");cleanExpanded.setChecked(false);options.addView(cleanExpanded);options.addView(text("ZIP 和隐写 ZIP 可更改密码字节编码；7z、RAR、ENC 按原格式规则解密。删除选项默认关闭，失败、部分完成和取消时保留来源。",12,Color.rgb(100,116,139)));
        LinearLayout run=card(page,"03  一键处理");start=button("一键解压");start.setTextColor(Color.WHITE);start.setBackground(background(Color.rgb(37,99,235),8));run.addView(start,new LinearLayout.LayoutParams(-1,dp(48)));start.setOnClickListener(v->start());compress=button("压缩 / 加密");run.addView(compress);compress.setOnClickListener(v->{if(!busy)CompressionUI.show(this,inputs,inputNames,password.getText().toString(),encPassword.getText().toString(),new File(getApplicationInfo().nativeLibraryDir,"lib7zrunner.so").getPath(),prefs.getString("output",""),coverUri,worker,cancelled,this::setBusy,this::append,result->{lastResult=result;lastExternalResult=null;refreshBook();status.setText("压缩完成，可查看或分享结果");});});cancel=button("取消任务");cancel.setVisibility(View.GONE);cancel.setOnClickListener(v->{cancelled.set(true);status.setText("正在取消并清理临时文件…");});run.addView(cancel);progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setIndeterminate(true);progress.setVisibility(View.GONE);run.addView(progress);status=text("准备就绪",14,Color.rgb(71,85,105));run.addView(status);LinearLayout outputActions=new LinearLayout(this);Button results=button("查看结果"),share=button("分享结果");outputActions.addView(results,new LinearLayout.LayoutParams(0,-2,1));outputActions.addView(share,new LinearLayout.LayoutParams(0,-2,1));run.addView(outputActions);results.setOnClickListener(v->showResults());share.setOnClickListener(v->shareResult());
        LinearLayout records=card(page,"处理记录");logView=new EditText(this);logView.setTextSize(12);logView.setTextColor(Color.rgb(71,85,105));logView.setMinLines(4);logView.setMaxLines(8);logView.setKeyListener(null);records.addView(logView);page.addView(text("  wushiZIP 1.7.0 · Android ARM64",11,Color.rgb(100,116,139)));append("支持 7-Zip ZS 格式、MP4/MKV 隐写、Apate 与 Paranoia/SSE ENC。");
    }
    private void buildCharsets(){String[] preferred={"UTF-8","UTF-16LE","UTF-16BE","GBK","GB18030","Big5","Shift_JIS","EUC-KR","windows-1252","IBM437","ISO-8859-1","UTF-32LE","UTF-32BE"};for(String name:preferred)if(Charset.isSupported(name)&&!charsets.contains(name))charsets.add(name);for(String name:Charset.availableCharsets().keySet())if(!name.equalsIgnoreCase("UTF-16")&&!name.equalsIgnoreCase("UTF-32")&&!charsets.contains(name))charsets.add(name);}
    private void pickFiles(){if(busy)return;Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.setType("*/*");intent.addCategory(Intent.CATEGORY_OPENABLE);intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(intent,PICK);}
    private String name(Uri uri){if(DocumentsContract.isTreeUri(uri)&&!DocumentsContract.isDocumentUri(this,uri))uri=DocumentsContract.buildDocumentUriUsingTree(uri,DocumentsContract.getTreeDocumentId(uri));try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(cursor!=null&&cursor.moveToFirst())return cursor.getString(0);}catch(Exception ignored){}String value=uri.getLastPathSegment();return value==null?"输入文件":new File(value).getName();}
    private void addUri(Uri uri){if(uri==null||busy||inputs.contains(uri))return;inputs.add(uri);inputNames.add(name(uri));refreshFiles();}
    private void receive(Intent intent){if(intent==null)return;if(Intent.ACTION_VIEW.equals(intent.getAction()))addUri(intent.getData());else if(Intent.ACTION_SEND.equals(intent.getAction()))addUri(intent.getParcelableExtra(Intent.EXTRA_STREAM));else if(Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())){ArrayList<Uri> list=intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);if(list!=null)for(Uri uri:list)addUri(uri);}if(intent.getComponent()!=null&&intent.getComponent().getClassName().endsWith("CompressionShare")&&!inputs.isEmpty())getWindow().getDecorView().post(()->CompressionUI.show(this,inputs,inputNames,password.getText().toString(),encPassword.getText().toString(),new File(getApplicationInfo().nativeLibraryDir,"lib7zrunner.so").getPath(),prefs.getString("output",""),coverUri,worker,cancelled,this::setBusy,this::append,packed->{lastResult=packed;lastExternalResult=null;refreshBook();status.setText("压缩完成，可查看或分享结果");}));if(intent.getComponent()!=null&&intent.getComponent().getClassName().endsWith("PasswordBookShare")&&!inputs.isEmpty()){useBook.setChecked(true);if(passwords.stream().anyMatch(p->p.enabled))getWindow().getDecorView().post(this::start);else Toast.makeText(this,"密码本为空，请先添加常用密码",Toast.LENGTH_LONG).show();}}
    private void openArchiveTools(){
        if(inputs.size()>1){new AlertDialog.Builder(this).setTitle("选择要浏览或续解压的归档").setItems(inputNames.toArray(new String[0]),(d,i)->openArchiveTools(i)).show();}
        else openArchiveTools(inputs.isEmpty()?-1:0);
    }
    private void openArchiveTools(int index){
        Intent intent=new Intent(this,ArchiveToolsActivity.class);
        if(index>=0){Uri input=inputs.get(index);InputPassword own=inputPasswords.get(input);intent.putExtra("source",input.toString()).putExtra("name",inputNames.get(index)).putExtra("password",own!=null&&!own.archive.isEmpty()?own.archive:password.getText().toString());}
        startActivityForResult(intent,ARCHIVE_TOOLS);
    }
    private void refreshFiles(){StringBuilder lines=new StringBuilder();for(int i=0;i<inputNames.size();i++)lines.append(i+1).append(". ").append(inputNames.get(i)).append(inputPasswords.containsKey(inputs.get(i))?" · 已设置独立密码":"").append('\n');fileText.setText(lines.length()==0?"尚未添加文件。分卷请同时选择全部卷。":lines.toString());}
    private void refreshOutput(){String output=prefs.getString("output","");outputText.setText(output.isEmpty()?"未选择：保存到压缩包所在目录；无目录权限时先选择输出文件夹。":"输出目录："+Uri.parse(output).getLastPathSegment());}
    protected void onActivityResult(int request,int result,Intent intent){super.onActivityResult(request,result,intent);if(request==ARCHIVE_TOOLS){
        if(result==RESULT_OK&&intent!=null){ArrayList<String> done=intent.getStringArrayListExtra("completedSources");if(done!=null)for(String value:done){Uri input=Uri.parse(value);int index=inputs.indexOf(input);if(index>=0){inputs.remove(index);inputNames.remove(index);inputPasswords.remove(input);}}refreshFiles();}
        refreshOutput();restoreResults();return;
    }if(result!=RESULT_OK||intent==null){if(request==OUTPUT){resumeAfterOutput=false;status.setText("未选择输出目录，任务和已有结果已保留");}return;}if(request==PICK){try{if((intent.getFlags()&Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)!=0){if(intent.getClipData()!=null){for(int i=0;i<intent.getClipData().getItemCount();i++)getContentResolver().takePersistableUriPermission(intent.getClipData().getItemAt(i).getUri(),intent.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));}else if(intent.getData()!=null)getContentResolver().takePersistableUriPermission(intent.getData(),intent.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));}}catch(SecurityException ignored){}if(intent.getClipData()!=null)for(int i=0;i<intent.getClipData().getItemCount();i++)addUri(intent.getClipData().getItemAt(i).getUri());else addUri(intent.getData());}else if(request==OUTPUT){
            Uri uri=intent.getData();boolean resume=resumeAfterOutput;resumeAfterOutput=false;
            if(uri==null||(intent.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0){Toast.makeText(this,"输出目录没有写入授权，请重新选择",Toast.LENGTH_LONG).show();return;}
            try{getContentResolver().takePersistableUriPermission(uri,intent.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION));}catch(SecurityException ignored){}
            prefs.edit().putString("output",uri.toString()).apply();refreshOutput();
            if(resume)start();else offerPendingExports();
        }else if(request==IMPORT)importPasswords(intent.getData());else if(request==FOLDER)addUri(intent.getData());else if(request==COVER){coverUri=intent.getData();Toast.makeText(this,"已选择 MP4 封面",Toast.LENGTH_SHORT).show();}}
    private void setBusy(boolean value){busy=value;compress.setEnabled(!value);start.setEnabled(!value);add.setEnabled(!value);chooseOutput.setEnabled(!value);manage.setEnabled(!value);password.setEnabled(!value);encPassword.setEnabled(!value);useBook.setEnabled(!value);recursive.setEnabled(!value);encoding.setEnabled(!value);autoEncoding.setEnabled(!value);deleteOriginal.setEnabled(!value);cleanExpanded.setEnabled(!value);cancel.setVisibility(value?View.VISIBLE:View.GONE);progress.setVisibility(value?View.VISIBLE:View.GONE);if(value)progress.setIndeterminate(true);}
    private void append(String line){runOnUiThread(()->{logView.append(line+"\n");if(logView.length()>50000)logView.setText(logView.getText().subSequence(logView.length()-30000,logView.length()));status.setText(line);java.util.regex.Matcher percent=java.util.regex.Pattern.compile("(\\d{1,3})%").matcher(line);if(percent.find()){progress.setIndeterminate(false);progress.setMax(100);progress.setProgress(Math.min(100,Integer.parseInt(percent.group(1))));}else if(line.startsWith("解压：")||line.startsWith("提取")||line.startsWith("ENC 解密"))progress.setIndeterminate(true);});}
    private void start(){
        if(busy)return;
        if(inputs.isEmpty()){pickFiles();return;}
        final List<Uri> selected=new ArrayList<>(inputs);
        final List<String> names=new ArrayList<>(inputNames);
        final String tree=prefs.getString("output","");
        ResultStorage storage=new ResultStorage(this);
        if(tree.isEmpty()){
            for(Uri source:selected)if(storage.outputParent("",source)==null){
                new AlertDialog.Builder(this).setTitle("选择解压输出文件夹")
                    .setMessage("Android 尚未授予压缩包所在文件夹的写入权限。请选择该文件夹或其他系统目录，授权后继续解压。结果将保存到选定位置。")
                    .setPositiveButton("选择目录并继续",(d,w)->pickOutput(true)).setNegativeButton("取消",null).show();
                return;
            }
        }
        final String pwd=password.getText().toString(),enc=encPassword.getText().toString(),page=encoding.getSelectedItem().toString();
        final boolean deleteSources=deleteOriginal.isChecked(),cleanup=cleanExpanded.isChecked();
        final Map<Uri,InputPassword> overrides=new HashMap<>();
        for(Map.Entry<Uri,InputPassword> item:inputPasswords.entrySet()){InputPassword value=new InputPassword();value.archive=item.getValue().archive;value.enc=item.getValue().enc;value.save=item.getValue().save;overrides.put(item.getKey(),value);}
        final boolean nested=recursive.isChecked(),auto=autoEncoding.isChecked(),useSavedBook=useBook.isChecked();
        final List<PasswordItem> book=new ArrayList<>(),recent=new ArrayList<>();
        if(useSavedBook)for(PasswordItem entry:passwords)book.add(new PasswordItem(entry.password,entry.note,entry.encoding,entry.enabled));
        prefs.edit().putBoolean("book",useBook.isChecked()).putBoolean("recursive",nested).putBoolean("autoEncoding",auto).putString("encoding",page).apply();
        cancelled.set(false);setBusy(true);
        worker.execute(()->{
            File batch=new File(getCacheDir(),"input-"+UUID.randomUUID());batch.mkdir();
            int success=0,failed=0,partial=0,pending=0;
            try{
                List<File> files=new ArrayList<>();
                for(int i=0;i<selected.size();i++){
                    if(cancelled.get())break;
                    String safe=new File(names.get(i).replace('\\','/')).getName().replace(':','_');
                    if(safe.equals(".")||safe.equals("..")||safe.isEmpty())safe="文件-"+(i+1);
                    File target=Restorers.unique(batch,safe);append("读取："+safe);
                    try(InputStream in=getContentResolver().openInputStream(selected.get(i));OutputStream out=new BufferedOutputStream(new FileOutputStream(target))){copy(in,out);}
                    files.add(target);
                }
                Map<File,ArchiveEngine.SourcePasswords> sourceOverrides=new HashMap<>();
                for(int index=0;index<files.size();index++){InputPassword value=overrides.get(selected.get(index));if(value!=null)sourceOverrides.put(files.get(index),new ArchiveEngine.SourcePasswords(value.archive,value.enc,value.save));}
                LinkedHashSet<File> roots=new LinkedHashSet<>();List<File> orderedFiles=new ArrayList<>(files);
                orderedFiles.sort(Comparator.comparing(ArchiveParts::isContinuation));for(File file:orderedFiles)roots.add(ArchiveEngine.firstVolume(file));
                Set<File> handled=new HashSet<>();File outputRoot=new File(getFilesDir(),"results");outputRoot.mkdirs();
                List<Charset> codecs=new ArrayList<>();codecs.add(Charset.forName(page));
                if(auto)for(String name:Arrays.asList("UTF-8","GBK","GB18030","UTF-16LE","UTF-16BE","Big5","Shift_JIS","windows-1252","IBM437","UTF-32LE","UTF-32BE"))if(Charset.isSupported(name))codecs.add(Charset.forName(name));
                String executable=new File(getApplicationInfo().nativeLibraryDir,"lib7zrunner.so").getPath();
                for(File input:roots){
                    if(cancelled.get())break;
                    if(handled.contains(input))continue;
                    File result=null;boolean exported=false;
                    try{
                        int sourceIndex=files.indexOf(input);
                        if(sourceIndex<0)throw new IOException("缺少首卷，请同时添加完整分卷");
                        InputPassword override=overrides.get(selected.get(sourceIndex));
                        String localPassword=override==null?"":override.archive,localEnc=override==null?"":override.enc;
                        long started=System.nanoTime();
                        ArchiveEngine engine=new ArchiveEngine(executable,prioritize(recent,book),pwd,enc,codecs,nested,this::append,cancelled::get)
                            .configureBatch(files,cleanup,localPassword,localEnc).configureSourcePasswords(sourceOverrides);
                        result=engine.extract(input,outputRoot);handled.addAll(engine.getConsumedSources());
                        boolean complete=engine.getWarnings().isEmpty();
                        final File recovery=result;
                        final List<Uri> consumed=sourceUris(selected,files,input,engine.getConsumedSources());
                        runOnUiThread(()->{lastResult=recovery;if(complete)pendingCompletedInputs.put(recovery.getAbsolutePath(),consumed);});
                        Uri parent=storage.outputParent(tree,selected.get(sourceIndex));
                        append("正在保存解压结果到系统目录…");
                        Uri destination=storage.export(result,parent,cancelled::get);
                        recordExport(result,destination);exported=true;
                        if(!deleteSources&&complete&&prefs.getBoolean("rename",false))try{
                            List<RenameUI.Renamed> renamed=RenameUI.apply(this,selected,files,input,prefs.getString("renameTemplate","{}（）"),String.join("、",engine.getTopPasswords()),(System.nanoTime()-started)/1000000000.0,prefs.getString("renameTime","yyyy-MM-dd HH-mm-ss"));
                            for(RenameUI.Renamed item:renamed)selected.set(item.index,item.after);
                            runOnUiThread(()->{for(RenameUI.Renamed item:renamed){int index=inputs.indexOf(item.before);if(index>=0){inputs.set(index,item.after);inputNames.set(index,item.name);InputPassword saved=inputPasswords.remove(item.before);if(saved!=null)inputPasswords.put(item.after,saved);}}refreshFiles();});
                            append("原压缩包已按模板改名");
                        }catch(Exception renameError){append("解压已完成，但原压缩包无法改名，请检查来源写入权限");}
                        final List<Uri> completed=sourceUris(selected,files,input,engine.getConsumedSources());
                        final boolean queueComplete=complete&&!cancelled.get();
                        runOnUiThread(()->{pendingCompletedInputs.remove(recovery.getAbsolutePath());CompletedInputs.remove(inputs,inputNames,inputPasswords,completed,queueComplete,true,false);refreshFiles();});
                        if(deleteSources&&engine.canDeleteOriginal()&&!cancelled.get())deleteSources(selected,files,input,engine.getConsumedSources());
                        List<PasswordItem> learned=engine.getSuccessfulPasswords();
                        if(useSavedBook)for(PasswordItem item:learned){recent.removeIf(previous->previous.password.equals(item.password));recent.add(0,item);if(recent.size()>16)recent.remove(recent.size()-1);}
                        if(!learned.isEmpty())try{
                            List<PasswordItem> stored=store.learnSuccessful(learned);
                            if(useSavedBook){book.clear();for(PasswordItem entry:stored)book.add(new PasswordItem(entry.password,entry.note,entry.encoding,entry.enabled));}
                            runOnUiThread(()->{passwords.clear();passwords.addAll(stored);useBook.setText("根据密码本自动尝试（"+passwords.size()+" 条）");});
                            append("成功密码已保存到密码本，已有密码已跳过");
                        }catch(Exception saveError){append("解压成功，但密码本保存失败");}
                        success++;if(!complete)partial++;
                        append(complete?"已保存到系统目录，已移除完成的待处理项":"部分完成：可查看已保存文件；待处理项已保留");
                    }catch(Exception error){
                        failed++;
                        if(result!=null&&!exported){pending++;append("尚未导出："+input.getName()+" · "+error.getMessage()+"；完整结果已保留，选择输出目录后可补导出");}
                        else append((cancelled.get()?"已取消：":"失败：")+input.getName()+" · "+error.getMessage());
                    }
                }
            }catch(Exception error){append("停止："+error.getMessage());failed++;}
            finally{
                ArchiveEngine.remove(batch);final int ok=success,bad=failed,part=partial,waiting=pending;
                runOnUiThread(()->{setBusy(false);status.setText((cancelled.get()?"已取消 · ":"")+ok+" 个已保存（"+part+" 个部分完成），"+bad+" 个未完成"+(waiting>0?" · "+waiting+" 个待导出":""));if(waiting>0)offerPendingExports();});
            }
        });
    }

    private List<Uri> sourceUris(List<Uri> selected,List<File> files,File input,Set<File> consumed){
        Set<Uri> sources=new LinkedHashSet<>();Set<File> staged=new LinkedHashSet<>(consumed);staged.add(input);
        for(File file:staged){int index=files.indexOf(file);if(index>=0)sources.add(selected.get(index));}
        return new ArrayList<>(sources);
    }

    private void pickOutput(boolean resume){
        if(busy)return;resumeAfterOutput=resume;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent,OUTPUT);
    }

    private void recordExport(File local,Uri destination)throws IOException{
        if(!prefs.edit().putString("lastExportedResult",destination.toString()).commit())throw new IOException("输出目录已写入，但结果位置保存失败；应用内副本已保留");
        runOnUiThread(()->{lastExternalResult=destination;lastResult=null;});
        try{ResultDelivery.release(new File(getFilesDir(),"results"),local);}
        catch(IOException cleanup){append("结果已保存，应用内副本未完全清理："+cleanup.getMessage());}
        append("结果位置："+destination.toString());
    }

    private File[] localResults(){
        File[] folders=new File(getFilesDir(),"results").listFiles(file->file.isDirectory()&&!file.getName().startsWith("."));
        if(folders==null)return new File[0];
        Arrays.sort(folders,Comparator.comparingLong(File::lastModified).reversed());return folders;
    }

    private void restoreResults(){
        String external=prefs.getString("lastExportedResult","");if(!external.isEmpty())lastExternalResult=Uri.parse(external);
        File[] local=localResults();if(local.length>0){lastResult=local[0];append("发现 "+local.length+" 组应用内结果，可点“选择输出目录”补导出；导出成功后自动清理副本");}
    }

    private void offerPendingExports(){
        if(busy)return;final File[] pending=localResults();if(pending.length==0)return;
        new AlertDialog.Builder(this).setTitle("导出应用内结果")
            .setMessage("还有 "+pending.length+" 组结果保存在应用内部。现在导出到系统目录，成功后自动清理应用内副本；未完成的原任务将继续保留。")
            .setPositiveButton("导出到系统目录",(d,w)->{if(prefs.getString("output","").isEmpty())pickOutput(false);else exportPending(pending);})
            .setNegativeButton("稍后",null).show();
    }

    private void exportPending(File[] pending){
        if(busy)return;final String tree=prefs.getString("output","");if(tree.isEmpty()){pickOutput(false);return;}
        final Map<String,List<Uri>> tasks=new HashMap<>(pendingCompletedInputs);cancelled.set(false);setBusy(true);
        worker.execute(()->{int saved=0;try{
            ResultStorage storage=new ResultStorage(this);Uri parent=storage.outputParent(tree,null);
            for(File folder:pending){
                if(cancelled.get())break;
                try{
                    Uri destination=storage.export(folder,parent,cancelled::get);recordExport(folder,destination);saved++;
                    List<Uri> completed=tasks.get(folder.getAbsolutePath());
                    runOnUiThread(()->{pendingCompletedInputs.remove(folder.getAbsolutePath());if(completed!=null)CompletedInputs.remove(inputs,inputNames,inputPasswords,completed,true,true,false);refreshFiles();});
                }catch(Exception error){append("导出失败："+folder.getName()+" · "+error.getMessage()+"；应用内结果已保留");}
            }
        }catch(Exception error){append("无法导出："+error.getMessage());}
        finally{final int count=saved;runOnUiThread(()->{setBusy(false);status.setText(count+" 组结果已保存到系统目录；原压缩包保留");});}});
    }

    private void showResults(){
        if(busy)return;final File[] local=localResults();
        if(local.length==0){if(lastExternalResult!=null)browseExternal(lastExternalResult);else browse(lastResult);return;}
        List<String> labels=new ArrayList<>();
        if(lastExternalResult!=null)labels.add("已保存到系统目录的结果");
        labels.add("将应用内结果导出到系统目录");
        for(File folder:local)labels.add("待导出 · "+folder.getName());
        final boolean hasExternal=lastExternalResult!=null;
        new AlertDialog.Builder(this).setTitle("解压结果").setItems(labels.toArray(new String[0]),(d,index)->{
            if(hasExternal&&index==0){browseExternal(lastExternalResult);return;}
            int item=index-(hasExternal?1:0);if(item==0)offerPendingExports();else browse(local[item-1]);
        }).setNegativeButton("关闭",null).show();
    }

    private void browseExternal(Uri folder){
        if(busy)return;setBusy(true);worker.execute(()->{try{
            final List<ResultStorage.Entry> entries=new ResultStorage(this).children(folder);
            runOnUiThread(()->{setBusy(false);String[] labels=new String[entries.size()];for(int i=0;i<labels.length;i++)labels[i]=(entries.get(i).isDirectory()?"📁 ":"")+entries.get(i).name;
                new AlertDialog.Builder(this).setTitle("系统目录中的结果").setItems(labels,(d,i)->{ResultStorage.Entry entry=entries.get(i);if(entry.isDirectory())browseExternal(entry.uri);else openResult(entry.uri,entry.mime);}).setNegativeButton("关闭",null).show();});
        }catch(Exception error){runOnUiThread(()->{setBusy(false);Toast.makeText(this,"无法打开输出目录，请重新授权："+error.getMessage(),Toast.LENGTH_LONG).show();});}});
    }

    private void openResult(Uri uri,String mime){
        try{Intent intent=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(Intent.createChooser(intent,"打开文件"));}
        catch(Exception error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}
    }

    private void chooseInputPassword(){if(inputs.isEmpty()){Toast.makeText(this,"请先添加文件",Toast.LENGTH_SHORT).show();return;}new AlertDialog.Builder(this).setTitle("选择文件设置独立密码").setItems(inputNames.toArray(new String[0]),(d,index)->editInputPassword(inputs.get(index),inputNames.get(index))).setNegativeButton("关闭",null).show();}
    private void editInputPassword(Uri uri,String name){InputPassword old=inputPasswords.get(uri);LinearLayout fields=column();fields.setPadding(dp(20),dp(8),dp(20),0);fields.addView(text("仅用于此文件及其内层。留空继续使用全局密码和密码本。",13,Color.rgb(71,85,105)));EditText archive=passwordField("此文件归档密码（可留空）"),enc=passwordField("此文件 ENC 密码（可留空）");if(old!=null){archive.setText(old.archive);enc.setText(old.enc);}fields.addView(passwordRow(archive));fields.addView(passwordRow(enc));CheckBox save=new CheckBox(this);save.setText("完整成功后保存这两个密码到密码本");save.setChecked(old!=null&&old.save);fields.addView(save);AlertDialog dialog=new AlertDialog.Builder(this).setTitle(name).setView(fields).setPositiveButton("保存设置",(d,w)->{InputPassword value=new InputPassword();value.archive=archive.getText().toString();value.enc=enc.getText().toString();value.save=save.isChecked();inputPasswords.put(uri,value);refreshFiles();}).setNegativeButton("取消",null).create();UiEffects.dialog(dialog);dialog.show();}
    private void deleteSources(List<Uri> selected,List<File> copied,File input,Set<File> consumed){for(File file:consumed){if(cancelled.get())return;int index=copied.indexOf(file);if(index<0)continue;Uri source=selected.get(index);try{boolean removed=DocumentsContract.isDocumentUri(this,source)?DocumentsContract.deleteDocument(getContentResolver(),source):getContentResolver().delete(source,null,null)>0;if(!removed)throw new IOException("来源不允许删除");runOnUiThread(()->{int found=inputs.indexOf(source);if(found>=0){inputs.remove(found);inputNames.remove(found);inputPasswords.remove(source);refreshFiles();}});append("已删除原压缩包："+file.getName());}catch(Exception error){append("解压已完成，原压缩包删除失败："+file.getName()+" · "+error.getMessage());}}}
    private void copy(InputStream input,OutputStream output)throws IOException{if(input==null)throw new IOException("无法读取文件");byte[] buffer=new byte[1048576];int n;while((n=input.read(buffer))!=-1){if(cancelled.get())throw new IOException("已取消");output.write(buffer,0,n);}}
    private static List<PasswordItem> prioritize(List<PasswordItem> recent,List<PasswordItem> stored){List<PasswordItem> result=new ArrayList<>(recent);result.addAll(stored);return result;} private void managePasswords(){if(busy)return;PasswordManagerDialog.show(this,passwords,updated->{passwords.clear();passwords.addAll(updated);useBook.setText("根据密码本自动尝试（"+passwords.size()+" 条）");},this::editPassword,()->{Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.setType("text/*");intent.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(intent,IMPORT);});}private void editPassword(int index){LinearLayout fields=column();fields.setPadding(dp(20),dp(8),dp(20),0);EditText pwd=passwordField("常用密码"),note=new EditText(this);note.setHint("备注");note.setSingleLine(true);Spinner codec=new Spinner(this);List<String> choices=new ArrayList<>();choices.add("使用全局编码");choices.addAll(charsets);codec.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,choices));CheckBox enabled=new CheckBox(this);enabled.setText("启用此密码");enabled.setChecked(true);fields.addView(passwordRow(pwd));fields.addView(note);fields.addView(codec);fields.addView(enabled);if(index>=0){PasswordItem old=passwords.get(index);pwd.setText(old.password);note.setText(old.note);codec.setSelection(old.encoding.isEmpty()?0:Math.max(0,choices.indexOf(old.encoding)));enabled.setChecked(old.enabled);}AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(index<0?"添加密码":"修改密码").setView(fields).setPositiveButton("保存",(d,w)->{String value=pwd.getText().toString();if(value.isEmpty()){Toast.makeText(this,"密码不能为空",Toast.LENGTH_SHORT).show();return;}PasswordItem entry=new PasswordItem(value,note.getText().toString(),codec.getSelectedItemPosition()==0?"":codec.getSelectedItem().toString(),enabled.isChecked());if(index<0)passwords.add(entry);else passwords.set(index,entry);saveBook();}).setNegativeButton("取消",null);if(index>=0)builder.setNeutralButton("删除",(d,w)->{passwords.remove(index);saveBook();});UiEffects.show(builder);}
    private void refreshBook(){try{List<PasswordItem> latest=store.load();passwords.clear();passwords.addAll(latest);useBook.setText("根据密码本自动尝试（"+passwords.size()+" 条）");}catch(Exception error){append("密码本刷新失败："+error.getMessage());}}
    private void saveBook(){try{store.save(passwords);useBook.setText("根据密码本自动尝试（"+passwords.size()+" 条）");Toast.makeText(this,"密码本已保存",Toast.LENGTH_SHORT).show();}catch(Exception e){Toast.makeText(this,"保存失败："+e.getMessage(),Toast.LENGTH_LONG).show();}}
    private void importPasswords(Uri uri){try(InputStream input=getContentResolver().openInputStream(uri);BufferedReader reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8))){String line;while((line=reader.readLine())!=null){if(line.startsWith("\ufeff"))line=line.substring(1);if(line.isEmpty()||line.startsWith("#"))continue;String[] parts=line.split("\\|",2);if(!parts[0].isEmpty())passwords.add(new PasswordItem(parts[0],parts.length>1?parts[1]:"","",true));}saveBook();}catch(Exception error){Toast.makeText(this,"导入失败："+error.getMessage(),Toast.LENGTH_LONG).show();}}
    private Uri uri(File file)throws IOException{File root=new File(getFilesDir(),"results").getCanonicalFile(),target=file.getCanonicalFile();if(!target.getPath().startsWith(root.getPath()+File.separator))throw new IOException("结果路径无效");String relative=target.getPath().substring(root.getPath().length()+1);Uri.Builder builder=new Uri.Builder().scheme("content").authority("com.wushizip.android.results");for(String segment:relative.split("/"))builder.appendPath(segment);return builder.build();}
    private void browse(File folder){if(folder==null||!folder.exists()){Toast.makeText(this,"尚无解压结果",Toast.LENGTH_SHORT).show();return;}File[] files=folder.listFiles();if(files==null)return;Arrays.sort(files,Comparator.comparing(File::getName));String[] labels=new String[files.length];for(int i=0;i<files.length;i++)labels[i]=(files[i].isDirectory()?"📁 ":"")+files[i].getName();new AlertDialog.Builder(this).setTitle(folder.getName()).setItems(labels,(d,i)->{if(files[i].isDirectory())browse(files[i]);else try{Uri uri=uri(files[i]);Intent intent=new Intent(Intent.ACTION_VIEW);intent.setDataAndType(uri,getContentResolver().getType(uri));intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(Intent.createChooser(intent,"打开文件"));}catch(Exception error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}}).setNegativeButton("关闭",null).show();}
    private void shareResult(){
        if(busy)return;
        if(lastResult!=null&&lastResult.exists()){
            List<File> files=new ArrayList<>();collect(lastResult,files);ArrayList<Uri> uris=new ArrayList<>();
            try{for(File file:files)uris.add(uri(file));shareUris(uris);}catch(IOException error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}return;
        }
        if(lastExternalResult==null){Toast.makeText(this,"尚无结果",Toast.LENGTH_SHORT).show();return;}
        final Uri folder=lastExternalResult;setBusy(true);worker.execute(()->{
            try{ArrayList<Uri> uris=new ArrayList<>();new ResultStorage(this).collect(folder,uris);runOnUiThread(()->{setBusy(false);shareUris(uris);});}
            catch(Exception error){runOnUiThread(()->{setBusy(false);Toast.makeText(this,"读取分享文件失败："+error.getMessage(),Toast.LENGTH_LONG).show();});}
        });
    }
    private void shareUris(ArrayList<Uri> uris){
        if(uris.isEmpty()){Toast.makeText(this,"结果中没有可分享的文件",Toast.LENGTH_SHORT).show();return;}
        Intent intent=new Intent(uris.size()==1?Intent.ACTION_SEND:Intent.ACTION_SEND_MULTIPLE);intent.setType("*/*");intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        ClipData clip=ClipData.newRawUri("解压结果",uris.get(0));for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));intent.setClipData(clip);
        if(uris.size()==1)intent.putExtra(Intent.EXTRA_STREAM,uris.get(0));else intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris);
        try{startActivity(Intent.createChooser(intent,"分享解压结果"));}catch(Exception error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();}
    }
    private void collect(File root,List<File> out){File[] list=root.listFiles();if(list!=null)for(File file:list)if(file.isDirectory())collect(file,out);else out.add(file);}
    protected void onDestroy(){if(isFinishing()){cancelled.set(true);worker.shutdownNow();}super.onDestroy();}
}
