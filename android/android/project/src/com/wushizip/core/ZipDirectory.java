package com.wushizip.core;

import java.io.*;
import java.util.function.BooleanSupplier;

/** Validated byte range of a ZIP, including media prefixes and short trailers. */
final class ZipDirectory {
    final long prefix, centralStart, centralEnd, count, archiveEnd;
    private ZipDirectory(long prefix,long start,long end,long count,long archiveEnd){
        this.prefix=prefix;centralStart=start;centralEnd=end;this.count=count;this.archiveEnd=archiveEnd;
    }
    private static long le(byte[] data,int offset,int bytes)throws IOException{
        long value=0;for(int index=0;index<bytes;index++)value|=(long)(data[offset+index]&255)<<(8*index);
        if(value<0)throw new IOException("ZIP64 位置超出支持范围");return value;
    }
    private static byte[] read(RandomAccessFile source,int size)throws IOException{byte[] data=new byte[size];source.readFully(data);return data;}
    private static void check(BooleanSupplier cancelled)throws IOException{if(Thread.currentThread().isInterrupted()||(cancelled!=null&&cancelled.getAsBoolean()))throw new InterruptedIOException("处理已取消。");}
    static ZipDirectory inspect(File file,BooleanSupplier cancelled)throws IOException{
        try(RandomAccessFile source=new RandomAccessFile(file,"r")){
            int size=(int)Math.min(source.length(),65557L+1024L*1024L);long start=source.length()-size;
            source.seek(start);byte[] tail=read(source,size);
            for(int end=size-22;end>=0;end--){
                if((end&4095)==0)check(cancelled);
                if(le(tail,end,4)!=0x06054b50L||end+22+le(tail,end+20,2)>size)continue;
                try{
                    if(le(tail,end+4,2)!=0||le(tail,end+6,2)!=0||le(tail,end+8,2)!=le(tail,end+10,2))throw new IOException("ZIP 分卷目录不支持直接处理");
                    long endPosition=start+end,centralEnd=endPosition,count=le(tail,end+10,2),centralSize=le(tail,end+12,4),relative=le(tail,end+16,4);
                    if(count==0xffffL||centralSize==0xffffffffL||relative==0xffffffffL){
                        long locator=endPosition-20;if(locator<0)throw new IOException("ZIP64 目录不完整");
                        source.seek(locator);byte[] loc=read(source,20);
                        if(le(loc,0,4)!=0x07064b50L||le(loc,4,4)!=0||le(loc,16,4)!=1)throw new IOException("ZIP64 分卷目录无效");
                        long wideStart=Math.max(0,locator-1024L*1024L);source.seek(wideStart);byte[] wide=read(source,(int)(locator-wideStart));int position=-1;
                        for(int at=wide.length-56;at>=0;at--){if((at&4095)==0)check(cancelled);if(le(wide,at,4)==0x06064b50L&&le(wide,at+4,8)==wide.length-at-12L){position=at;break;}}
                        if(position<0||le(wide,position+16,4)!=0||le(wide,position+20,4)!=0||le(wide,position+24,8)!=le(wide,position+32,8))throw new IOException("ZIP64 目录无效");
                        centralEnd=wideStart+position;count=le(wide,position+32,8);centralSize=le(wide,position+40,8);relative=le(wide,position+48,8);
                    }
                    long centralStart=centralEnd-centralSize,prefix=centralStart-relative;
                    if(prefix<0||count>100000||centralSize>32L*1024L*1024L||count>centralSize/46||(count==0&&centralSize!=0))throw new IOException("ZIP 目录范围无效");
                    source.seek(centralStart);
                    for(long index=0;index<count;index++){
                        check(cancelled);if(source.getFilePointer()>centralEnd-46)throw new IOException("ZIP 目录不完整");
                        byte[] header=read(source,46);if(le(header,0,4)!=0x02014b50L)throw new IOException("ZIP 中央目录无效");
                        long next=source.getFilePointer()+le(header,28,2)+le(header,30,2)+le(header,32,2),local=le(header,42,4);
                        if(next>centralEnd)throw new IOException("ZIP 中央目录越界");
                        if(local!=0xffffffffL){long absolute=prefix+local;if(absolute>centralStart-30)throw new IOException("ZIP 本地目录越界");source.seek(absolute);if(le(read(source,4),0,4)!=0x04034b50L)throw new IOException("ZIP 本地记录无效");}
                        source.seek(next);
                    }
                    return new ZipDirectory(prefix,centralStart,centralEnd,count,endPosition+22+le(tail,end+20,2));
                }catch(InterruptedIOException error){throw error;}catch(IOException ignored){}
            }
            source.seek(0);byte[] head=read(source,(int)Math.min(4,source.length()));
            if(head.length==4&&(le(head,0,4)==0x04034b50L||le(head,0,4)==0x06064b50L))throw new IOException("ZIP 目录不完整或无效。");
            return null;
        }
    }
    static boolean encrypted(File file,BooleanSupplier cancelled)throws IOException{
        ZipDirectory directory=inspect(file,cancelled);if(directory==null)return false;
        try(RandomAccessFile source=new RandomAccessFile(file,"r")){
            source.seek(directory.centralStart);
            for(long index=0;index<directory.count;index++){
                check(cancelled);byte[] header=read(source,46);if((le(header,8,2)&1)!=0||le(header,10,2)==99)return true;
                source.seek(source.getFilePointer()+le(header,28,2)+le(header,30,2)+le(header,32,2));
            }
        }return false;
    }
}
