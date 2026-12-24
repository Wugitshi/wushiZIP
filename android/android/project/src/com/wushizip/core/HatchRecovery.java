package com.wushizip.core;

/** Read-only salvage of ordinary damaged ZIPs; encrypted entries cannot be recovered without their intact data. */
public final class HatchRecovery {
    static {System.loadLibrary("hatchzip_android");}
    private HatchRecovery(){}
    public static native String salvage(String source,String destination);
}
