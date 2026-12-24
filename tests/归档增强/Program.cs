using System.IO.Compression;
using System.IO;
using System.Text;
using System.Text.Json;
using WushiZip;

string root = Path.GetFullPath(args[0]);
string scratch = Path.Combine(root, "缓存", "验证", "PC归档接口-" + Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(scratch);
Environment.SetEnvironmentVariable("WUSHIZIP_DATA_DIR", Path.Combine(scratch, "data"));
Environment.SetEnvironmentVariable("LOCALAPPDATA", Path.Combine(scratch, "profile"));
string seven = Path.Combine(root, "PC", "tools", "7zip", "7z.exe");
var checks = new List<object>();
void Check(bool passed, string name) { checks.Add(new { name, passed }); Console.WriteLine((passed ? "PASS " : "FAIL ") + name); if (!passed) throw new Exception(name); }
string zip = Path.Combine(scratch, "中文と日本語.zip");
using (var archive = ZipFile.Open(zip, ZipArchiveMode.Create))
    foreach (string name in new[] { "folder/[test].txt", "folder/中文.txt", "unselected.txt" })
    { using var writer = new StreamWriter(archive.CreateEntry(name).Open(), new UTF8Encoding(false)); writer.Write(name); }
try
{
    var entries = await ArchiveCatalog.ListAsync(seven, zip, "", default);
    Check(entries.Count == 3 && entries.Any(e => e.Path == "folder/中文.txt"), "PC Unicode metadata listing");
    var selected = entries.Where(e => e.Path == "folder/[test].txt");
    string output = await ArchiveCatalog.ExtractSelectionAsync(seven, zip, selected, "", scratch, default);
    Check(File.ReadAllText(Path.Combine(output, "folder", "[test].txt")) == "folder/[test].txt" && Directory.GetFiles(output, "*", SearchOption.AllDirectories).Length == 1, "Literal filename selection extracts exactly one file");
    output = await ArchiveCatalog.ExtractSelectionAsync(seven, zip, [new("folder", true, 0, false)], "", scratch, default);
    Check(Directory.GetFiles(output, "*", SearchOption.AllDirectories).Length == 2 && !File.Exists(Path.Combine(output, "unselected.txt")), "Directory selection excludes siblings");
    int rejected = 0;
    foreach (string path in new[] { "../escape", "C:/escape", "/absolute", "folder/CON.txt", "x:stream", "folder/file.", "folder/file\nname" })
        try { ArchiveCatalog.SafePath(path); } catch (IOException) { rejected++; }
    Check(rejected == 7, "Unsafe Windows paths rejected");
    string linkZip = Path.Combine(scratch, "links.zip");
    using (var archive = ZipFile.Open(linkZip, ZipArchiveMode.Create))
    { var entry = archive.CreateEntry("folder/link"); entry.ExternalAttributes = unchecked((int)0xA1FF0000); using var writer = new StreamWriter(entry.Open()); writer.Write("../../outside"); }
    byte[] encoded = File.ReadAllBytes(linkZip);
    for (int index = 0; index < encoded.Length - 46; index++)
        if (encoded[index] == 0x50 && encoded[index + 1] == 0x4B && encoded[index + 2] == 1 && encoded[index + 3] == 2) { encoded[index + 5] = 3; break; }
    File.WriteAllBytes(linkZip, encoded);
    var links = await ArchiveCatalog.ListAsync(seven, linkZip, "", default);
    Check(links.Single().Link, "Real Unix symlink ZIP recognized from mode attributes");
    bool refusedLink = false;
    try { await ArchiveCatalog.ExtractSelectionAsync(seven, linkZip, [new("folder", true, 0, false)], "", scratch, default); } catch (IOException) { refusedLink = true; }
    Check(refusedLink && !File.Exists(Path.Combine(scratch, "outside")), "Actual link descendant rejected before extraction");
    using var cancelled = new CancellationTokenSource(); cancelled.Cancel();
    bool didCancel = false;
    try { await ArchiveCatalog.ListAsync(seven, zip, "", cancelled.Token); } catch (OperationCanceledException) { didCancel = true; }
    Check(didCancel, "Metadata cancellation stops backend");
    string result = Path.Combine(scratch, "continued");
    var session = new ResumableArchive(zip, result, false, false);
    Check((await HatchZipService.CheckAsync(session, "", default)).Code == 0, "PC HatchZip planner accepts unencrypted archive");
    Check((await HatchZipService.RunAsync(session, "", false, null, default)).Code == 0 && File.Exists(zip) && File.Exists(Path.Combine(result, "folder", "中文.txt")), "PC resumable extraction wrapper keeps source");
    Check(HatchZipService.Pending().Count == 0, "Completed wrapper task removes pending record");
    // This uses the actual packaged Python/ratarmount process, not a mock.
    string tar = Path.Combine(scratch, "indexed.tar");
    await using (var stream = File.Create(tar))
    await using (var writer = new System.Formats.Tar.TarWriter(stream))
    { var entry = new System.Formats.Tar.PaxTarEntry(System.Formats.Tar.TarEntryType.RegularFile, "中文.txt") { DataStream = new MemoryStream(Encoding.UTF8.GetBytes("indexed")) }; writer.WriteEntry(entry); }
    entries = await ArchiveCatalog.ListAsync(seven, tar, "", default);
    output = await ArchiveCatalog.ExtractSelectionAsync(seven, tar, entries, "", scratch, default);
    Check(File.ReadAllText(Path.Combine(output, "中文.txt")) == "indexed", "PC ratarmount JSON integration reads selected content");
}
finally { File.WriteAllText(Path.Combine(scratch, "report.json"), JsonSerializer.Serialize(checks, new JsonSerializerOptions { WriteIndented = true })); Console.WriteLine("REPORT " + Path.Combine(scratch, "report.json")); }
