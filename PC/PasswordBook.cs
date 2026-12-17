using System.Runtime.InteropServices;
using System.ComponentModel;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace WushiZip;

public static class AppDataPaths
{
    public static string DataDirectory
    {
        get
        {
            string? configured = Environment.GetEnvironmentVariable("WUSHIZIP_DATA_DIR");
            return string.IsNullOrWhiteSpace(configured)
                ? Path.Combine(AppContext.BaseDirectory, "data")
                : Path.GetFullPath(configured);
        }
    }
}

public sealed class PasswordBookEntry
{
    public string Password { get; set; } = "";
    public string Note { get; set; } = "";
    public bool Enabled { get; set; } = true;
    public int CodePage { get; set; }
    public bool ShowPassword { get; set; }
    public string MaskedPassword => ShowPassword?Password:"••••••••";
    public string EncodingLabel => CodePage == 0 ? "使用全局编码" : EncodingCatalog.Name(CodePage);
    public PasswordBookEntry Clone() => new() { Password = Password, Note = Note, Enabled = Enabled, CodePage = CodePage };
}

/// <summary>Defaults to current-user DPAPI, with explicitly selected plaintext compatibility storage.</summary>
public static class PasswordBookStore
{
    private static readonly byte[] Header = [0x57, 0x5a, 0x50, 0x57, 1, 0, 0, 0];
    private static readonly byte[] PlaintextHeader = [0x57, 0x5a, 0x50, 0x54, 1, 0, 0, 0];
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("wushiZIP password book v1");
    private const int MaximumFileSize = 16 * 1024 * 1024;
    public static string FilePath => Path.Combine(AppDataPaths.DataDirectory, "password-book.dat");
    public static bool IsProtected
    {
        get
        {
            if (!File.Exists(FilePath)) return true;
            using var stream = File.OpenRead(FilePath);
            byte[] header = new byte[Header.Length];
            if (stream.Read(header) != header.Length) throw new IOException("密码本文件头不完整，原文件未改动。");
            return ReadProtectionMode(header);
        }
    }

    static PasswordBookStore() => Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);

    public static List<PasswordBookEntry> Load()
    {
        if (!File.Exists(FilePath)) return [];
        return DecodeFile(FilePath);
    }

    public static void Save(IEnumerable<PasswordBookEntry> entries, bool protect = true)
        => SaveCore(entries, protect, allowRecovery: false);

    internal static void SavePreservingExisting(IEnumerable<PasswordBookEntry> entries, bool protect)
        => SaveCore(entries, protect, allowRecovery: false, preserveExisting: true);

    private static void SaveCore(IEnumerable<PasswordBookEntry> entries, bool protect, bool allowRecovery, bool preserveExisting = false)
    {
        var clones = entries.Select(entry => entry.Clone());
        var snapshot = (preserveExisting ? clones : clones.DistinctBy(entry => (entry.Password, entry.CodePage))).ToList();
        Validate(snapshot);
        if (!allowRecovery && File.Exists(FilePath)) _ = DecodeFile(FilePath);
        byte[] payload = Encode(snapshot, protect);
        try { WriteAtomically(FilePath, payload, true); }
        finally { CryptographicOperations.ZeroMemory(payload); }
    }

    public static List<PasswordBookEntry> ImportText(string path, Encoding encoding)
    {
        using (var stream = File.OpenRead(path))
        {
            if (stream.Length >= Header.Length)
            {
                byte[] header = new byte[Header.Length]; stream.ReadExactly(header);
                if (header.AsSpan().SequenceEqual(Header) || header.AsSpan().SequenceEqual(PlaintextHeader))
                    throw new IOException("这是 wushiZIP 密码本备份，请使用“恢复备份”，不能当作普通文本导入。");
            }
        }
        var result = new List<PasswordBookEntry>();
        using var reader = new StreamReader(path, encoding, detectEncodingFromByteOrderMarks: true);
        string? line;
        while ((line = reader.ReadLine()) != null)
        {
            if (line.Length == 0 || line.StartsWith('#')) continue;
            int separator = line.IndexOf('|');
            string password = separator < 0 ? line : line[..separator];
            if (password.Length == 0) continue;
            result.Add(new PasswordBookEntry { Password = password, Note = separator < 0 ? "" : line[(separator + 1)..] });
        }
        return result;
    }

    public static void ExportBackup(string path)
    {
        if (!File.Exists(FilePath)) throw new IOException("请先保存密码本，再创建备份。");
        var entries = DecodeFile(FilePath, out bool protect);
        byte[] payload = Encode(entries, protect);
        try { WriteAtomically(Path.GetFullPath(path), payload, false); }
        finally { CryptographicOperations.ZeroMemory(payload); }
    }

    public static void RestoreBackup(string path)
    {
        // Decode and validate before touching the current file.
        var entries = DecodeFile(path, out bool protect);
        SaveCore(entries, protect, allowRecovery: true);
    }
    public static List<PasswordBookEntry> ReadBackup(string path)=>DecodeFile(Path.GetFullPath(path)).Select(entry=>entry.Clone()).ToList();

    private sealed record StoredEntry(string Password, string Note, bool Enabled, int CodePage);

    private static byte[] Encode(IEnumerable<PasswordBookEntry> entries, bool protect)
    {
        byte[] plaintext = JsonSerializer.SerializeToUtf8Bytes(entries.Select(entry => new StoredEntry(entry.Password, entry.Note, entry.Enabled, entry.CodePage)).ToArray());
        try
        {
            if (plaintext.Length > MaximumFileSize - Header.Length) throw new IOException("密码本过大，无法保存。");
            // Plaintext is an explicit caller-selected compatibility mode only.
            // A failed DPAPI call never silently switches protection mode.
            byte[] ciphertext = protect ? Dpapi(plaintext, true) : plaintext.ToArray();
            byte[] file = new byte[checked(Header.Length + ciphertext.Length)];
            (protect ? Header : PlaintextHeader).CopyTo(file, 0); ciphertext.CopyTo(file, Header.Length);
            CryptographicOperations.ZeroMemory(ciphertext);
            return file;
        }
        finally { CryptographicOperations.ZeroMemory(plaintext); }
    }

    private static List<PasswordBookEntry> DecodeFile(string path) => DecodeFile(path, out _);

    private static bool ReadProtectionMode(ReadOnlySpan<byte> header)
    {
        if (header.SequenceEqual(Header)) return true;
        if (header.SequenceEqual(PlaintextHeader)) return false;
        throw new IOException("这不是受支持的 wushiZIP 密码本，原文件未改动。");
    }

    private static List<PasswordBookEntry> DecodeFile(string path, out bool protect)
    {
        byte[] file;
        try
        {
            long length = new FileInfo(path).Length;
            if (length <= Header.Length || length > MaximumFileSize) throw new InvalidDataException();
            file = File.ReadAllBytes(path);
        }
        catch (InvalidDataException) { throw new IOException("密码本文件格式无效或已损坏，原文件未改动。"); }
        protect = ReadProtectionMode(file.AsSpan(0, Header.Length));
        byte[] ciphertext = file.AsSpan(Header.Length).ToArray();
        byte[]? plaintext = null;
        try
        {
            plaintext = protect ? Dpapi(ciphertext, false) : ciphertext.ToArray();
            var stored = JsonSerializer.Deserialize<List<StoredEntry>>(plaintext) ?? throw new JsonException();
            var entries = stored.Select(entry => entry == null ? throw new JsonException() : new PasswordBookEntry { Password = entry.Password, Note = entry.Note, Enabled = entry.Enabled, CodePage = entry.CodePage }).ToList();
            Validate(entries);
            return entries;
        }
        catch (CryptographicException) { throw new IOException("密码本无法解密：文件可能已损坏，或不属于当前 Windows 用户。原文件未改动。"); }
        catch (JsonException) { throw new IOException("密码本内容无效或已损坏，原文件未改动。"); }
        finally
        {
            CryptographicOperations.ZeroMemory(ciphertext);
            CryptographicOperations.ZeroMemory(file);
            if (plaintext != null) CryptographicOperations.ZeroMemory(plaintext);
        }
    }

    private static void Validate(IEnumerable<PasswordBookEntry> entries)
    {
        foreach (var entry in entries)
        {
            if (entry.Password == null || entry.Note == null || entry.CodePage < 0) throw new IOException("密码本包含无效记录，原文件未改动。");
            if (entry.CodePage == 0) continue;
            try { _ = Encoding.GetEncoding(entry.CodePage); }
            catch (ArgumentException) { throw new IOException("密码本包含本机不支持的编码，原文件未改动。"); }
        }
    }

    private static void WriteAtomically(string destination, byte[] payload, bool keepBackup)
    {
        destination = Path.GetFullPath(destination);
        string directory = Path.GetDirectoryName(destination)!;
        Directory.CreateDirectory(directory);
        string temporary = Path.Combine(directory, ".wushizip-password-book-" + Guid.NewGuid().ToString("N") + ".tmp");
        try
        {
            using (var output = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            {
                output.Write(payload);
                output.Flush(flushToDisk: true);
            }
            if (File.Exists(destination)) File.Replace(temporary, destination, keepBackup ? destination + ".bak" : null, ignoreMetadataErrors: true);
            else File.Move(temporary, destination);
        }
        finally { if (File.Exists(temporary)) File.Delete(temporary); }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct DataBlob { public int Length; public IntPtr Data; }

    private static DataBlob Allocate(byte[] data)
    {
        var blob = new DataBlob { Length = data.Length, Data = Marshal.AllocHGlobal(data.Length) };
        try { Marshal.Copy(data, 0, blob.Data, data.Length); return blob; }
        catch { ClearNative(blob); Marshal.FreeHGlobal(blob.Data); throw; }
    }

    private static void ClearNative(DataBlob blob)
    {
        if (blob.Data == IntPtr.Zero || blob.Length <= 0) return;
        byte[] zeros = new byte[Math.Min(blob.Length, 4096)];
        for (int offset = 0; offset < blob.Length; offset += zeros.Length)
            Marshal.Copy(zeros, 0, IntPtr.Add(blob.Data, offset), Math.Min(zeros.Length, blob.Length - offset));
    }

    private static byte[] Dpapi(byte[] data, bool protect)
    {
        DataBlob input = default, entropy = default, output = default; IntPtr description = IntPtr.Zero;
        try
        {
            input = Allocate(data); entropy = Allocate(Entropy);
            const uint UiForbidden = 1;
            bool success = protect
                ? CryptProtectData(ref input, "wushiZIP password book", ref entropy, IntPtr.Zero, IntPtr.Zero, UiForbidden, out output)
                : CryptUnprotectData(ref input, out description, ref entropy, IntPtr.Zero, IntPtr.Zero, UiForbidden, out output);
            if (!success) throw new CryptographicException("Windows 数据保护操作失败。", new Win32Exception(Marshal.GetLastWin32Error()));
            if (output.Length < 0 || output.Length > MaximumFileSize) throw new CryptographicException("Windows 数据保护返回了无效的数据长度。");
            byte[] result = new byte[output.Length];
            if (output.Length != 0) Marshal.Copy(output.Data, result, 0, result.Length);
            return result;
        }
        finally
        {
            ClearNative(input); ClearNative(entropy); ClearNative(output);
            Marshal.FreeHGlobal(input.Data); Marshal.FreeHGlobal(entropy.Data);
            if (output.Data != IntPtr.Zero) LocalFree(output.Data);
            if (description != IntPtr.Zero) LocalFree(description);
        }
    }

    [DllImport("crypt32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptProtectData(ref DataBlob input, string? description, ref DataBlob entropy, IntPtr reserved, IntPtr prompt, uint flags, out DataBlob output);
    [DllImport("crypt32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CryptUnprotectData(ref DataBlob input, out IntPtr description, ref DataBlob entropy, IntPtr reserved, IntPtr prompt, uint flags, out DataBlob output);
    [DllImport("kernel32.dll")]
    private static extern IntPtr LocalFree(IntPtr memory);
}
