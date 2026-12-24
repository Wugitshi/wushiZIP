package com.wushizip.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;

public final class Restorers {
    public static final class ApateInfo {
        public int mask;public long length;public String extension;public boolean archive;
        ApateInfo(int mask,long length,String extension,boolean archive){this.mask=mask;this.length=length;this.extension=extension;this.archive=archive;}
    }
    private static final byte[] SIMPLE=hex("000000206674797069736f6d0000020069736f6d69736f32617663316d703431");
    private static final int DEFAULT_SIZE=1175741;
    private static final String DEFAULT_HASH="2a21ca2dab1caaa34238accc403774224feec4e0b688b35db797e382c591f6d3";
    private static byte[] hex(String value){byte[] out=new byte[value.length()/2];for(int i=0;i<out.length;i++)out[i]=(byte)Integer.parseInt(value.substring(i*2,i*2+2),16);return out;}
    private static boolean starts(byte[] data,byte[] sig){if(data.length<sig.length)return false;for(int i=0;i<sig.length;i++)if(data[i]!=sig[i])return false;return true;}
    private static boolean starts(byte[] data,String sig){return starts(data,sig.getBytes(StandardCharsets.ISO_8859_1));}
    private static long little(byte[] b,int p,int count){long n=0;for(int i=0;i<count;i++)n|=(long)(b[p+i]&255)<<(8*i);return n;}
    private static long big(byte[] b,int p,int count){long n=0;for(int i=0;i<count;i++)n=(n<<8)|(b[p+i]&255);return n;}
    private static byte[] read(RandomAccessFile file,int count)throws IOException{byte[] b=new byte[count];file.readFully(b);return b;}
    public static byte[] head(File file,int count){try(RandomAccessFile f=new RandomAccessFile(file,"r")){return read(f,(int)Math.min(count,f.length()));}catch(IOException e){return new byte[0];}}
    public static boolean isMp4(File file){byte[] b=head(file,8);return b.length==8&&new String(b,4,4,StandardCharsets.US_ASCII).equals("ftyp");}
    public static boolean isMkv(File file){return starts(head(file,4),hex("1a45dfa3"));}
    public static boolean isEnc(File file){return starts(head(file,8),"SSE")&&file.length()>=8;}
    private static void cancel(BooleanSupplier flag)throws IOException{if(flag.getAsBoolean())throw new IOException("已取消");}
    public static ApateInfo inspectApate(File file,boolean related) {
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            if(f.length()<5||(!isMp4(file)&&!file.getName().toLowerCase(Locale.ROOT).endsWith(".mp4")))return null;
            byte[] prefix=read(f,(int)Math.min(32,f.length()));f.seek(f.length()-4);
            long m=little(read(f,4),0,4);if(m<1||m>Integer.MAX_VALUE/7||m>f.length()-4)return null;
            long n=f.length()-m-4;int size=(int)Math.min(n,32784),saved=(int)Math.min(m,size);
            byte[] original=new byte[size];f.seek(f.length()-4-saved);f.readFully(original,0,saved);
            for(int i=0;i<saved/2;i++){byte t=original[i];original[i]=original[saved-1-i];original[saved-1-i]=t;}
            if(size>saved){f.seek(m);f.readFully(original,saved,size-saved);}
            String ext=extension(original);boolean simple=m==32&&Arrays.equals(prefix,SIMPLE),known=false;
            if(m==DEFAULT_SIZE&&isMp4(file)){
                MessageDigest sha=MessageDigest.getInstance("SHA-256");f.seek(0);byte[] buffer=new byte[131072];long remain=m;
                while(remain>0){int count=(int)Math.min(buffer.length,remain);f.readFully(buffer,0,count);sha.update(buffer,0,count);remain-=count;}
                StringBuilder digest=new StringBuilder();for(byte b:sha.digest())digest.append(String.format(Locale.ROOT,"%02x",b&255));known=digest.toString().equals(DEFAULT_HASH);
            }
            if(ext==null&&!known&&!(simple&&(n<m||related)))return null;
            boolean archive=ext!=null&&Arrays.asList("zip","7z","rar","enc","gz","bz2","xz","zst","lz4","lz5","liz","cab","tar","iso","wim","cpio","arj","deb","rpm").contains(ext);
            return new ApateInfo((int)m,n,ext==null?"bin":ext,archive);
        }catch(Exception e){return null;}
    }
    public static void restoreApate(File source,File target,ApateInfo info,BooleanSupplier cancelled)throws Exception {
        try(RandomAccessFile input=new RandomAccessFile(source,"r");OutputStream out=new BufferedOutputStream(new FileOutputStream(target))){
            if(input.length()-info.mask-4!=info.length)throw new IOException("Apate 文件发生变化");
            long saved=Math.min(info.mask,info.length),done=0;byte[] buffer=new byte[1048576];
            while(done<saved){cancel(cancelled);int count=(int)Math.min(buffer.length,saved-done);input.seek(input.length()-4-done-count);input.readFully(buffer,0,count);for(int i=0;i<count/2;i++){byte t=buffer[i];buffer[i]=buffer[count-1-i];buffer[count-1-i]=t;}out.write(buffer,0,count);done+=count;}
            if(info.length>info.mask){input.seek(info.mask);copy(input,out,info.length-info.mask,cancelled);}
        }
        if(target.length()!=info.length)throw new IOException("Apate 长度校验失败");
    }
    public static List<File> mp4Payloads(File source,File folder,BooleanSupplier cancelled)throws Exception {
        List<File> result=new ArrayList<>();try(RandomAccessFile f=new RandomAccessFile(source,"r")){
            while(f.getFilePointer()+8<=f.length()){
                cancel(cancelled);long start=f.getFilePointer();byte[] h=read(f,8);long size=big(h,0,4);int header=8;
                if(size==1){if(f.getFilePointer()+8>f.length())break;size=big(read(f,8),0,8);header=16;}if(size==0)size=f.length()-start;
                if(size<header||size>f.length()-start)break;
                if(new String(h,4,4,StandardCharsets.US_ASCII).equals("free")&&size>header+4){
                    byte[] first=read(f,(int)Math.min(16,size-header));String ext=extension(first);
                    if(ext!=null&&Arrays.asList("zip","7z","rar","gz","enc").contains(ext)){
                        File target=new File(folder,"隐藏内容-"+(result.size()+1)+"."+ext);f.seek(start+header);try(OutputStream out=new BufferedOutputStream(new FileOutputStream(target))){copy(f,out,size-header,cancelled);}result.add(target);
                    }
                }
                f.seek(start+size);
            }
        }return result;
    }
    public static List<File> mkvAttachments(File source,File folder,BooleanSupplier cancelled)throws Exception {
        List<File> result=new ArrayList<>();try(RandomAccessFile f=new RandomAccessFile(source,"r")){scanMkv(f,0,f.length(),folder,result,cancelled,0);}return result;
    }
    private static final class Element {long id,size,data,end;Element(long id,long size,long data,long end){this.id=id;this.size=size;this.data=data;this.end=end;}}
    private static Element element(RandomAccessFile f,long limit)throws IOException {
        if(f.getFilePointer()>=limit)return null;int first=f.readUnsignedByte(),width=1,bit=128;while((first&bit)==0&&width<8){bit>>=1;width++;}if(width>4)throw new IOException("MKV 标识无效");long id=first;for(int i=1;i<width;i++)id=(id<<8)|f.readUnsignedByte();
        first=f.readUnsignedByte();width=1;bit=128;while((first&bit)==0&&width<8){bit>>=1;width++;}if(bit==0)throw new IOException("MKV 长度无效");long size=first&(bit-1),unknown=bit-1;for(int i=1;i<width;i++){size=(size<<8)|f.readUnsignedByte();unknown=(unknown<<8)|255;}long data=f.getFilePointer(),end=size==unknown?limit:data+size;if(end<data||end>limit)throw new IOException("MKV 元素不完整");return new Element(id,end-data,data,end);
    }
    private static void scanMkv(RandomAccessFile f,long start,long end,File folder,List<File> out,BooleanSupplier cancelled,int depth)throws Exception {
        if(depth>8)throw new IOException("MKV 嵌套过深");f.seek(start);while(f.getFilePointer()<end){cancel(cancelled);Element e=element(f,end);if(e==null)break;
            if(e.id==0x18538067L||e.id==0x1941A469L)scanMkv(f,e.data,e.end,folder,out,cancelled,depth+1);
            else if(e.id==0x61A7){String name="附件-"+(out.size()+1)+".bin";long data=-1,size=0;f.seek(e.data);while(f.getFilePointer()<e.end){Element child=element(f,e.end);if(child.id==0x466E&&child.size<65536)name=new String(read(f,(int)child.size),StandardCharsets.UTF_8);if(child.id==0x465C){data=child.data;size=child.size;}f.seek(child.end);}if(data>=0){name=new File(name.replace('\\','/')).getName();if(name.length()==0)name="附件.bin";File target=unique(folder,name);f.seek(data);try(OutputStream dest=new BufferedOutputStream(new FileOutputStream(target))){copy(f,dest,size,cancelled);}out.add(target);}}
            f.seek(e.end);
        }
    }
    public static void copy(RandomAccessFile source,OutputStream target,long length,BooleanSupplier cancelled)throws Exception{byte[] buffer=new byte[1048576];while(length>0){cancel(cancelled);int n=(int)Math.min(buffer.length,length);source.readFully(buffer,0,n);target.write(buffer,0,n);length-=n;}}
    public static File unique(File parent,String name){File result=new File(parent,name);int n=2,p=name.lastIndexOf('.');String stem=p>0?name.substring(0,p):name,ext=p>0?name.substring(p):"";while(result.exists())result=new File(parent,stem+" ("+(n++)+")"+ext);return result;}
    public static String extension(byte[] b){
        if(starts(b,hex("504b0304"))||starts(b,hex("504b0506"))||starts(b,hex("504b0708")))return "zip";
        if(starts(b,hex("377abcaf271c"))){if(b.length<32)return "7z";CRC32 crc=new CRC32();crc.update(b,12,20);return crc.getValue()==little(b,8,4)?"7z":null;}
        if(starts(b,hex("526172211a0700"))||starts(b,hex("526172211a070100")))return "rar";
        if(starts(b,"SSE")&&b.length>=8)return "enc";if(starts(b,hex("1f8b08")))return "gz";if(starts(b,"BZh"))return "bz2";if(starts(b,hex("fd377a585a00")))return "xz";if(starts(b,hex("28b52ffd")))return "zst";if(starts(b,hex("04224d18")))return "lz4";if(starts(b,hex("05224d18")))return "lz5";if(starts(b,hex("06224d18")))return "liz";if(starts(b,"MSCF"))return "cab";
        if(b.length>=262&&new String(b,257,5,StandardCharsets.US_ASCII).equals("ustar"))return "tar";if(b.length>=32774&&new String(b,32769,5,StandardCharsets.US_ASCII).equals("CD001"))return "iso";if(starts(b,"MSWIM\0\0\0"))return "wim";if(starts(b,"070701")||starts(b,"070702")||starts(b,"070707"))return "cpio";if(starts(b,hex("60ea")))return "arj";if(starts(b,"!<arch>\n"))return "deb";if(starts(b,hex("edabeedb")))return "rpm";
        if(starts(b,"%PDF-"))return "pdf";if(starts(b,hex("89504e470d0a1a0a")))return "png";if(starts(b,hex("ffd8ff")))return "jpg";if(b.length>=8&&new String(b,4,4,StandardCharsets.US_ASCII).equals("ftyp"))return "mp4";if(starts(b,hex("1a45dfa3")))return "mkv";return null;
    }
}
