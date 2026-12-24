namespace WushiZip;
// Only needed to compile the unmodified encoding catalog in the host validator.
public sealed class Settings { public int PasswordCodePage { get; set; }=65001; public bool TryCommonPasswordEncodings { get; set; } }
