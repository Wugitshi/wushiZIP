package dev.hatchzip.app.engine;

/** ABI adapter for upstream HatchZip's unchanged MIT/Apache JNI bridge. */
public final class Native {
    static {System.loadLibrary("hatchzip_android");}
    private Native(){}
    public static native String init(String stateDir);
    public static native String open(int fd,String documentUri,String displayName,boolean onPrimaryStorage);
    public static native String plan(long handle,String outputDir,String password,boolean otherVolume);
    public static native String start(long handle,String outputDir,String password,String outputTree,boolean otherVolume);
    public static native String progress(String run);
    public static native String cancel(String run);
    public static native String finish(String run);
    public static native String listRuns();
    public static native String restoreWith(String run,String password);
    public static native String release(long handle);
    public static native String openSet(String parts,String treeUri,boolean onPrimaryStorage);
    public static native String volumeNames(String picked,String names);
}
