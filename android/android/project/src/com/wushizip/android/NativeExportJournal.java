package com.wushizip.android;

import android.net.Uri;
import com.wushizip.core.ResumableDelivery;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

/** Append-only durable receipts. A partial final frame is discarded before resuming. */
final class NativeExportJournal implements ResumableDelivery.Journal<Uri>,Closeable {
    private final Map<String,ResumableDelivery.Receipt<Uri>> receipts=new LinkedHashMap<>();
    private final RandomAccessFile file;
    NativeExportJournal(File path)throws Exception{
        file=new RandomAccessFile(path,"rw");boolean ready=false;
        try{long good=0;
            while(file.getFilePointer()<file.length()){
                if(file.length()-file.getFilePointer()<4)break;
                int length=file.readInt();if(length<0||length>1024*1024)throw new IOException("导出记录损坏，请保留所有文件");
                if(file.length()-file.getFilePointer()<length+8L)break;
                byte[] bytes=new byte[length];file.readFully(bytes);long expected=file.readLong();CRC32 crc=new CRC32();crc.update(bytes);
                if(crc.getValue()!=expected)throw new IOException("导出记录校验失败，请保留所有文件");
                JSONObject record=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
                receipts.put(record.getString("path"),new ResumableDelivery.Receipt<>(Uri.parse(record.getString("uri")),record.getLong("size"),record.getBoolean("directory")));
                if(receipts.size()>100001)throw new IOException("导出条目超过100,000");good=file.getFilePointer();
            }
            file.setLength(good);file.seek(good);ready=true;
        }finally{if(!ready)file.close();}
    }
    public ResumableDelivery.Receipt<Uri> get(String path){return receipts.get(path);}
    public Collection<ResumableDelivery.Receipt<Uri>> entries(){return receipts.values();}
    public void save(String path,ResumableDelivery.Receipt<Uri> receipt)throws Exception{
        if(receipts.size()>=100001)throw new IOException("导出条目过多");
        byte[] bytes=new JSONObject().put("path",path).put("uri",receipt.target.toString()).put("size",receipt.size).put("directory",receipt.directory).toString().getBytes(StandardCharsets.UTF_8);
        CRC32 crc=new CRC32();crc.update(bytes);file.writeInt(bytes.length);file.write(bytes);file.writeLong(crc.getValue());file.getFD().sync();receipts.put(path,receipt);
    }
    public void close()throws IOException{file.close();}
}
