package com.wushizip.core;

public final class PasswordItem {
    public String password;
    public String note;
    public String encoding;
    public boolean enabled;
    public PasswordItem(String password,String note,String encoding,boolean enabled) {
        this.password=password;this.note=note;this.encoding=encoding;this.enabled=enabled;
    }
}
