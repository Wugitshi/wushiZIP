using System.Buffers.Binary;
using System.Diagnostics;
using System.Runtime.InteropServices;

namespace WushiZip;

internal sealed class ProcessJob(IntPtr handle) : IAsyncDisposable
{
    public static ProcessJob? Attach(Process process)
    {
        if(!OperatingSystem.IsWindows())return null;IntPtr job=CreateJobObject(IntPtr.Zero,null);if(job==IntPtr.Zero)return null;
        byte[] limits=new byte[IntPtr.Size==8?144:112];BinaryPrimitives.WriteUInt32LittleEndian(limits.AsSpan(16),0x2000);
        if(!SetInformationJobObject(job,9,limits,(uint)limits.Length)||!AssignProcessToJobObject(job,process.Handle)){CloseHandle(job);return null;}return new(job);
    }
    public async ValueTask DisposeAsync()
    {
        TerminateJobObject(handle,1);byte[] accounting=new byte[48];try{for(int i=0;i<80;i++){if(QueryInformationJobObject(handle,1,accounting,48,IntPtr.Zero)&&BinaryPrimitives.ReadUInt32LittleEndian(accounting.AsSpan(40))==0)break;await Task.Delay(25);}}finally{CloseHandle(handle);}
    }
    public void Stop()=>TerminateJobObject(handle,1);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode)]private static extern IntPtr CreateJobObject(IntPtr attributes,string? name);
    [DllImport("kernel32.dll")][return:MarshalAs(UnmanagedType.Bool)]private static extern bool SetInformationJobObject(IntPtr job,int info,byte[] data,uint length);
    [DllImport("kernel32.dll")][return:MarshalAs(UnmanagedType.Bool)]private static extern bool AssignProcessToJobObject(IntPtr job,IntPtr process);
    [DllImport("kernel32.dll")][return:MarshalAs(UnmanagedType.Bool)]private static extern bool QueryInformationJobObject(IntPtr job,int info,[Out]byte[] data,uint length,IntPtr resultLength);
    [DllImport("kernel32.dll")][return:MarshalAs(UnmanagedType.Bool)]private static extern bool TerminateJobObject(IntPtr job,uint code);
    [DllImport("kernel32.dll")][return:MarshalAs(UnmanagedType.Bool)]private static extern bool CloseHandle(IntPtr handle);
}
