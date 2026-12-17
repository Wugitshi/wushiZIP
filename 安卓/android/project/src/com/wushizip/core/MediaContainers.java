package com.wushizip.core;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.BooleanSupplier;

public final class MediaContainers {
    private static void check(BooleanSupplier stop)throws IOException{if(stop.getAsBoolean())throw new InterruptedIOException("已取消");}
    private static long be(byte[] data,int at,int count){long value=0;for(int i=0;i<count;i++)value=(value<<8)|(data[at+i]&255);return value;}
    private static void put(byte[] data,int at,long value,int count){for(int i=count-1;i>=0;i--){data[at+i]=(byte)value;value>>>=8;}}
    private static void copy(RandomAccessFile input,OutputStream output,long length,BooleanSupplier stop)throws Exception{Restorers.copy(input,output,length,stop);}
    private static byte[] free(long size){boolean wide=size+8>0xffffffffL;byte[] header=new byte[wide?16:8];put(header,0,wide?1:size+8,4);System.arraycopy("free".getBytes(StandardCharsets.US_ASCII),0,header,4,4);if(wide)put(header,8,size+16,8);return header;}
    private static final Set<String> CONTAINERS=new HashSet<>(Arrays.asList("moov","trak","mdia","minf","stbl","udta","edts","dinf","mvex","moof","traf","mfra","meta"));
    private static byte[] patch(byte[] atom,long delta)throws IOException{
        if(atom.length<8)throw new IOException("MP4 元数据不完整");String type=new String(atom,4,4,StandardCharsets.US_ASCII);int header=be(atom,0,4)==1?16:8;
        if(type.equals("stco")||type.equals("co64")){if(atom.length<header+8)throw new IOException("MP4 偏移表不完整");int count=(int)be(atom,header+4,4),width=type.equals("stco")?4:8;if(count<0||count>(atom.length-header-8)/width)throw new IOException("MP4 偏移表越界");for(int i=0;i<count;i++){int at=header+8+i*width;long value=be(atom,at,width);if(value<0||value>Long.MAX_VALUE-delta)throw new IOException("MP4 偏移量溢出");value+=delta;if(width==4&&value>0xffffffffL)throw new IOException("此 MP4 的偏移量需要转换 co64，请使用 PC 端生成此大型文件");put(atom,at,value,width);}return atom;}
        if(type.equals("tfhd")&&atom.length>=header+16&&(atom[header+3]&1)!=0)put(atom,header+8,be(atom,header+8,8)+delta,8);
        if(!CONTAINERS.contains(type))return atom;int at=header+(type.equals("meta")?4:0);while(at<atom.length){if(at>atom.length-8)throw new IOException("MP4 子原子不完整");long size=be(atom,at,4);int childHeader=8;if(size==1){if(at>atom.length-16)throw new IOException("MP4 子原子不完整");size=be(atom,at+8,8);childHeader=16;}if(size==0)size=atom.length-at;if(size<childHeader||size>atom.length-at)throw new IOException("MP4 子原子越界");byte[] child=Arrays.copyOfRange(atom,at,at+(int)size);patch(child,delta);System.arraycopy(child,0,atom,at,child.length);at+=child.length;}return atom;
    }
    public static void mp4(File zip,File output,File cover,boolean zarchiver,BooleanSupplier stop)throws Exception{
        if(!Restorers.isMp4(cover))throw new IOException("MP4 封面无效");try(RandomAccessFile video=new RandomAccessFile(cover,"r");RandomAccessFile payload=new RandomAccessFile(zip,"r");OutputStream out=new BufferedOutputStream(new FileOutputStream(output))){
            int padding=zarchiver?0:128;byte[] header=free(payload.length()+padding);if(!zarchiver){copy(video,out,video.length(),stop);out.write(header);byte[] random=new byte[padding];new SecureRandom().nextBytes(random);out.write(random);copy(payload,out,payload.length(),stop);return;}
            boolean first=true;long delta=payload.length()+header.length;while(video.getFilePointer()<video.length()){check(stop);long position=video.getFilePointer();if(position>video.length()-8)throw new IOException("MP4 原子不完整");byte[] atomHeader=new byte[16];video.readFully(atomHeader,0,8);long size=be(atomHeader,0,4);int count=8;if(size==1){video.readFully(atomHeader,8,8);size=be(atomHeader,8,8);count=16;}if(size==0)size=video.length()-position;String type=new String(atomHeader,4,4,StandardCharsets.US_ASCII);if(size<count||size>video.length()-position)throw new IOException("MP4 原子越界");if(first&&!type.equals("ftyp"))throw new IOException("MP4 缺少 ftyp");
                video.seek(position);if(CONTAINERS.contains(type)){if(size>128*1024*1024)throw new IOException("MP4 元数据过大");byte[] atom=new byte[(int)size];video.readFully(atom);out.write(patch(atom,delta));}else copy(video,out,size,stop);
                if(first){out.write(header);copy(payload,out,payload.length(),stop);first=false;}
            }
        }
    }
    private static void id(OutputStream output,long value)throws IOException{int width=1;while((value>>>(8*width))!=0)width++;byte[] bytes=new byte[width];put(bytes,0,value,width);output.write(bytes);}
    private static void length(OutputStream output,long value)throws IOException{byte[] bytes=new byte[8];put(bytes,0,value,8);bytes[0]|=1;output.write(bytes);}
    private static byte[] field(long id,byte[] data)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();id(out,id);length(out,data.length);out.write(data);return out.toByteArray();}
    private static final class Element{long id,size,data,end;Element(long id,long size,long data,long end){this.id=id;this.size=size;this.data=data;this.end=end;}}
    private static Element element(RandomAccessFile input)throws IOException{int first=input.readUnsignedByte(),width=1,bit=128;while((first&bit)==0&&width<8){bit>>=1;width++;}long id=first;for(int i=1;i<width;i++)id=(id<<8)|input.readUnsignedByte();first=input.readUnsignedByte();width=1;bit=128;while((first&bit)==0&&width<8){bit>>=1;width++;}long size=first&(bit-1),unknown=bit-1;for(int i=1;i<width;i++){size=(size<<8)|input.readUnsignedByte();unknown=(unknown<<8)|255;}long data=input.getFilePointer();if(size==unknown)size=input.length()-data;if(size<0||size>input.length()-data)throw new IOException("MKV 元素越界");return new Element(id,size,data,data+size);}
    public static void mkv(File zip,File output,File cover,BooleanSupplier stop)throws Exception{
        if(!Restorers.isMkv(cover))throw new IOException("安卓 MKV 模式请选择 MKV 封面；留空使用内置封面");
        try(RandomAccessFile video=new RandomAccessFile(cover,"r");RandomAccessFile payload=new RandomAccessFile(zip,"r");OutputStream out=new BufferedOutputStream(new FileOutputStream(output))){
            Element ebml=element(video);if(ebml.id!=0x1a45dfa3L)throw new IOException("MKV EBML 头无效");video.seek(0);copy(video,out,ebml.end,stop);Element segment=element(video);if(segment.id!=0x18538067L)throw new IOException("MKV Segment 无效");id(out,segment.id);out.write(new byte[]{1,-1,-1,-1,-1,-1,-1,-1});
            while(video.getFilePointer()<segment.end){check(stop);long start=video.getFilePointer();Element child=element(video);if(child.end>segment.end)throw new IOException("MKV 子元素越界");if(child.id!=0x114d9b74L&&child.id!=0x1c53bb6bL&&child.id!=0xbfL){video.seek(start);copy(video,out,child.end-start,stop);}video.seek(child.end);}
            byte[] name=field(0x466e,"隐藏内容.zip".getBytes(StandardCharsets.UTF_8)),mime=field(0x4660,"application/zip".getBytes(StandardCharsets.US_ASCII)),uid=field(0x46ae,new byte[]{1,2,3,4,5,6,7,8});long attached=name.length+mime.length+uid.length+2+8+payload.length();id(out,0x1941a469L);length(out,2+8+attached);id(out,0x61a7);length(out,attached);out.write(name);out.write(mime);out.write(uid);id(out,0x465c);length(out,payload.length());copy(payload,out,payload.length(),stop);
        }
    }
}
