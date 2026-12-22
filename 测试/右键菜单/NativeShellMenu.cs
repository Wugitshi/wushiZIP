using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32;

// Queries the Windows Shell menu model without displaying or operating any UI.
internal static class NativeShellMenu
{
    public static List<string> Read(string file, bool directory = false, string? invokeAction = null)
    {
        Guid folderId = new("000214E6-0000-0000-C000-000000000046");
        Guid menuId = new("000214E4-0000-0000-C000-000000000046");
        Marshal.ThrowExceptionForHR(SHParseDisplayName(file, IntPtr.Zero, out IntPtr pidl, 0, out _));
        IntPtr parent = IntPtr.Zero, childArray = Marshal.AllocHGlobal(IntPtr.Size), keyArray = Marshal.AllocHGlobal(IntPtr.Size), menu = IntPtr.Zero;
        IContextMenu? context = null;
        try
        {
            Marshal.ThrowExceptionForHR(SHBindToParent(pidl, ref folderId, out parent, out IntPtr child));
            Marshal.WriteIntPtr(childArray, child);
            using var fileClass = Registry.CurrentUser.OpenSubKey(directory ? @"Software\Classes\Directory" : @"Software\Classes\*")!;
            Marshal.WriteIntPtr(keyArray, fileClass.Handle.DangerousGetHandle());
            var definition = new Definition { Folder = parent, ItemCount = 1, Items = childArray, KeyCount = 1, Keys = keyArray };
            Marshal.ThrowExceptionForHR(SHCreateDefaultContextMenu(ref definition, ref menuId, out context));
            menu = CreatePopupMenu();
            Marshal.ThrowExceptionForHR(context.QueryContextMenu(menu, 0, 1, 0x7fff, 0x1000));
            for (int index = 0; index < GetMenuItemCount(menu); index++)
            {
                var label = new StringBuilder(512);
                GetMenuString(menu, (uint)index, label, label.Capacity, 0x400);
                if (label.ToString().Replace("&", "") != "wushiZIP") continue;
                IntPtr popup = GetSubMenu(menu, index);
                if (popup == IntPtr.Zero) throw new Exception("Windows Shell treated wushiZIP as a command instead of a submenu");
                if (context is IContextMenu2 context2) context2.HandleMenuMsg(0x117, popup, IntPtr.Zero);
                var actions = new List<string>();
                for (int action = 0; action < GetMenuItemCount(popup); action++)
                {
                    label.Clear();
                    GetMenuString(popup, (uint)action, label, label.Capacity, 0x400);
                    actions.Add(label.ToString().Replace("&", ""));
                    if (actions[^1] == invokeAction)
                    {
                        uint id = GetMenuItemID(popup, action);
                        var command = new Invocation { Size = (uint)Marshal.SizeOf<Invocation>(), Mask = 0x500, Verb = new IntPtr(id - 1) };
                        IntPtr pointer = Marshal.AllocHGlobal(Marshal.SizeOf<Invocation>());
                        try { Marshal.StructureToPtr(command, pointer, false); Marshal.ThrowExceptionForHR(context.InvokeCommand(pointer)); }
                        finally { Marshal.FreeHGlobal(pointer); }
                    }
                }
                return actions;
            }
            throw new Exception("Windows Shell did not expose the wushiZIP menu");
        }
        finally
        {
            if (menu != IntPtr.Zero) DestroyMenu(menu);
            if (context != null) Marshal.ReleaseComObject(context);
            if (parent != IntPtr.Zero) Marshal.Release(parent);
            Marshal.FreeHGlobal(childArray); Marshal.FreeHGlobal(keyArray); Marshal.FreeCoTaskMem(pidl);
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct Definition
    {
        public IntPtr Window, Callback, FolderPidl, Folder;
        public uint ItemCount;
        public IntPtr Items, Association;
        public uint KeyCount;
        public IntPtr Keys;
    }
    [StructLayout(LayoutKind.Sequential)]
    private struct Invocation
    {
        public uint Size, Mask;
        public IntPtr Window, Verb, Parameters, Directory;
        public int Show;
        public uint Hotkey;
        public IntPtr Icon;
    }
    [ComImport, Guid("000214e4-0000-0000-c000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IContextMenu
    {
        [PreserveSig] int QueryContextMenu(IntPtr menu, uint index, uint first, uint last, uint flags);
        [PreserveSig] int InvokeCommand(IntPtr command);
        [PreserveSig] int GetCommandString(UIntPtr id, uint type, IntPtr reserved, IntPtr text, uint length);
    }
    [ComImport, Guid("000214f4-0000-0000-c000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IContextMenu2
    {
        [PreserveSig] int QueryContextMenu(IntPtr menu, uint index, uint first, uint last, uint flags);
        [PreserveSig] int InvokeCommand(IntPtr command);
        [PreserveSig] int GetCommandString(UIntPtr id, uint type, IntPtr reserved, IntPtr text, uint length);
        [PreserveSig] int HandleMenuMsg(uint message, IntPtr wparam, IntPtr lparam);
    }
    [DllImport("shell32.dll", CharSet = CharSet.Unicode)] private static extern int SHParseDisplayName(string path, IntPtr context, out IntPtr pidl, uint flags, out uint attributes);
    [DllImport("shell32.dll")] private static extern int SHBindToParent(IntPtr pidl, ref Guid iid, out IntPtr folder, out IntPtr child);
    [DllImport("shell32.dll")] private static extern int SHCreateDefaultContextMenu(ref Definition definition, ref Guid iid, [MarshalAs(UnmanagedType.Interface)] out IContextMenu menu);
    [DllImport("user32.dll")] private static extern IntPtr CreatePopupMenu();
    [DllImport("user32.dll")] private static extern bool DestroyMenu(IntPtr menu);
    [DllImport("user32.dll")] private static extern int GetMenuItemCount(IntPtr menu);
    [DllImport("user32.dll")] private static extern IntPtr GetSubMenu(IntPtr menu, int index);
    [DllImport("user32.dll")] private static extern uint GetMenuItemID(IntPtr menu, int index);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] private static extern int GetMenuString(IntPtr menu, uint index, StringBuilder text, int length, uint flags);
}
