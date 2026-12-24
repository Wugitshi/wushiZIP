namespace WushiZip;

internal static class ArchivePreviewCache
{
    public static string Prepare()
    {
        string parent = Path.Combine(Path.GetTempPath(), "wushiZIP-preview");
        Directory.CreateDirectory(parent);
        // Only this component's GUID directories, after seven days. A locked
        // preview is retained. Never inspect recovery journals or user outputs.
        foreach (string directory in Directory.EnumerateDirectories(parent, "归档选择-*"))
        {
            string name = Path.GetFileName(directory);
            if (!Guid.TryParseExact(name[5..], "N", out _) || Directory.GetLastWriteTimeUtc(directory) > DateTime.UtcNow.AddDays(-7)) continue;
            try { Directory.Delete(directory, true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
        return parent;
    }
}
