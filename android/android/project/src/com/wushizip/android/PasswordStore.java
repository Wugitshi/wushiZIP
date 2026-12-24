package com.wushizip.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.wushizip.core.PasswordItem;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

public final class PasswordStore {
    private final Context context;
    private static final String ALIAS="wushiZIP-password-book-v1";
    private static final Object BOOK_LOCK=new Object();
    public PasswordStore(Context context){this.context=context;}
    private SecretKey key()throws Exception{KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);if(store.containsAlias(ALIAS))return (SecretKey)store.getKey(ALIAS,null);KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());return generator.generateKey();}
    public List<PasswordItem> load()throws Exception{synchronized(BOOK_LOCK){return loadUnlocked();}}
    private List<PasswordItem> loadUnlocked()throws Exception{return loadFile(new File(context.getFilesDir(),"password-book.dat"));} public List<PasswordItem> previousSave()throws Exception{synchronized(BOOK_LOCK){File file=new File(context.getFilesDir(),"password-book.dat.bak");if(!file.isFile())throw new IOException("没有可撤回的保存记录");return loadFile(file);}} private List<PasswordItem> loadFile(File file)throws Exception{if(!file.exists())return new ArrayList<>();byte[] bytes=read(file);if(bytes.length<29||bytes[0]!='W'||bytes[1]!='Z')throw new IOException("密码本损坏");int ivSize=bytes[2]&255;if(ivSize<8||ivSize>32||bytes.length<ivSize+19)throw new IOException("密码本损坏");Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Arrays.copyOfRange(bytes,3,3+ivSize)));byte[] plain=cipher.doFinal(bytes,3+ivSize,bytes.length-3-ivSize);try{JSONArray array=new JSONArray(new String(plain,StandardCharsets.UTF_8));List<PasswordItem> list=new ArrayList<>();for(int i=0;i<array.length();i++){JSONObject obj=array.getJSONObject(i);list.add(new PasswordItem(obj.getString("password"),obj.optString("note"),obj.optString("encoding"),obj.optBoolean("enabled",true)));}return list;}finally{Arrays.fill(plain,(byte)0);}}
    public void save(List<PasswordItem> entries)throws Exception{synchronized(BOOK_LOCK){saveUnlocked(entries);}}
    private void saveUnlocked(List<PasswordItem> entries)throws Exception{saveUnlocked(entries,false);}
    private void saveUnlocked(List<PasswordItem> entries,boolean preserveExisting)throws Exception{JSONArray array=new JSONArray();Set<String> seen=new HashSet<>();for(PasswordItem entry:entries){if(!preserveExisting&&(entry.password.isEmpty()||!seen.add(entry.password+"\u0000"+entry.encoding)))continue;JSONObject obj=new JSONObject();obj.put("password",entry.password);obj.put("note",entry.note);obj.put("encoding",entry.encoding);obj.put("enabled",entry.enabled);array.put(obj);}byte[] plain=array.toString().getBytes(StandardCharsets.UTF_8);Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());byte[] encrypted;try{encrypted=cipher.doFinal(plain);}finally{Arrays.fill(plain,(byte)0);}File target=new File(context.getFilesDir(),"password-book.dat"),temp=new File(context.getFilesDir(),"password-book.tmp");try(OutputStream out=new FileOutputStream(temp)){out.write('W');out.write('Z');out.write(cipher.getIV().length);out.write(cipher.getIV());out.write(encrypted);}if(target.exists()){File backup=new File(context.getFilesDir(),"password-book.dat.bak");if(backup.exists())backup.delete();if(!target.renameTo(backup))throw new IOException("无法备份密码本");}if(!temp.renameTo(target))throw new IOException("无法保存密码本");}
    /** Merge only new password text; preserve all existing metadata and disabled records. */
    public static List<PasswordItem> mergeSuccessful(List<PasswordItem> existing,List<PasswordItem> learned){List<PasswordItem> result=new ArrayList<>();Set<String> seen=new HashSet<>();for(PasswordItem item:existing){result.add(new PasswordItem(item.password,item.note,item.encoding,item.enabled));seen.add(item.password);}for(PasswordItem item:learned)if(item!=null&&item.password!=null&&!item.password.isEmpty()&&seen.add(item.password))result.add(new PasswordItem(item.password,"自动保存的成功密码",item.encoding==null?"":item.encoding,true));return result;}
    public List<PasswordItem> learnSuccessful(List<PasswordItem> learned)throws Exception{synchronized(BOOK_LOCK){List<PasswordItem> existing=loadUnlocked(),merged=mergeSuccessful(existing,learned);if(merged.size()>existing.size())saveUnlocked(merged,true);return merged;}}
    public static byte[] read(File file)throws IOException{try(InputStream input=new FileInputStream(file);ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=input.read(b))!=-1){if(out.size()>16*1024*1024)throw new IOException("文件过大");out.write(b,0,n);}return out.toByteArray();}}
}
