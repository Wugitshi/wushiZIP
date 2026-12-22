using Microsoft.Win32;
using System.Collections.ObjectModel;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;

namespace WushiZip;

public partial class PasswordSettingsWindow : Window
{
    private readonly Settings settings;
    private readonly ObservableCollection<PasswordBookEntry> entries;
    private string? loadError;
    private readonly List<List<PasswordBookEntry>> undo=[];
    private bool restoredPreviousSave;
    private void Snapshot(){undo.Add(entries.Select(entry=>entry.Clone()).ToList());int limit=Math.Clamp(2000000/Math.Max(1,entries.Count),2,64);while(undo.Count>limit)undo.RemoveAt(0);RefreshCount();}
    private void SelectAllEntries(object sender,RoutedEventArgs e)=>BookGrid.SelectAll();
    private void ShowSelectedEntries(object sender,RoutedEventArgs e){var selected=BookGrid.SelectedItems.Cast<PasswordBookEntry>().ToArray();if(selected.Length==0)return;bool show=selected.Any(entry=>!entry.ShowPassword);foreach(var entry in selected)entry.ShowPassword=show;BookGrid.Items.Refresh();ShowEntriesButton.Content=show?"隐藏所选密码":"显示所选密码";}
    private void UndoBook(object sender,RoutedEventArgs e){try{List<PasswordBookEntry>? previous=null;if(undo.Count>0){previous=undo[^1];undo.RemoveAt(undo.Count-1);}else if(!restoredPreviousSave&&File.Exists(PasswordBookStore.FilePath+".bak")){previous=PasswordBookStore.ReadBackup(PasswordBookStore.FilePath+".bak");restoredPreviousSave=true;}if(previous==null)return;entries.Clear();foreach(var entry in previous)entries.Add(entry.Clone());BookGrid.UnselectAll();RefreshCount();}catch(Exception error){MessageBox.Show(this,error.Message,"无法撤回");}}
    private void BookKeyDown(object sender,KeyEventArgs e){if(e.Key==Key.Delete){RemoveEntry(sender,new());e.Handled=true;}else if((Keyboard.Modifiers&ModifierKeys.Control)!=0&&e.Key==Key.A){BookGrid.SelectAll();e.Handled=true;}else if((Keyboard.Modifiers&ModifierKeys.Control)!=0&&e.Key==Key.Z){UndoBook(sender,new());e.Handled=true;}}
    private void BeforeBookClick(object sender,MouseButtonEventArgs e){for(DependencyObject? element=e.OriginalSource as DependencyObject;element!=null;element=VisualTreeHelper.GetParent(element)){if(element is CheckBox){Snapshot();return;}if(element==BookGrid)return;}}
    public PasswordSettingsWindow(Settings settings, int tab = 0, string initialPassword = "")
    {
        this.settings=settings;
        try{entries=new(PasswordBookStore.Load().Select(e=>e.Clone()));}
        catch(Exception error){entries=[];loadError=error.Message;}
        InitializeComponent();
        BookGrid.ItemsSource=entries;EntryEncoding.ItemsSource=EncodingCatalog.EntryChoices;EntryEncoding.SelectedValue=0;
        GlobalEncoding.ItemsSource=EncodingCatalog.All;GlobalEncoding.SelectedValue=settings.PasswordCodePage;
        if(GlobalEncoding.SelectedItem==null)GlobalEncoding.SelectedValue=65001;
        TryEncodingsBox.IsChecked=settings.TryCommonPasswordEncodings;SettingsTabs.SelectedIndex=tab;
        PasswordWorkersBox.Text=Math.Clamp(settings.PasswordMatchThreads,0,32).ToString(System.Globalization.CultureInfo.InvariantCulture);
        try{ProtectBookBox.IsChecked=File.Exists(PasswordBookStore.FilePath)?PasswordBookStore.IsProtected:settings.ProtectPasswordBook;}
        catch{ProtectBookBox.IsChecked=settings.ProtectPasswordBook;}
        EntryPassword.Password=initialPassword;
        EncodingCountText.Text=$"可选 {EncodingCatalog.All.Count} 种系统支持的编码。";
        PathText.Text=PasswordBookStore.FilePath;PathText.ToolTip=PasswordBookStore.FilePath;RefreshCount();
    }
    private void RefreshCount(){CountText.Text=loadError==null?$"共 {entries.Count} 条 · Ctrl/Shift 多选 · Ctrl+A 全选":"密码本读取失败，可使用“恢复备份”修复";CountText.ToolTip=loadError;if(UndoButton!=null)UndoButton.IsEnabled=undo.Count>0||(!restoredPreviousSave&&File.Exists(PasswordBookStore.FilePath+".bak"));}
    private PasswordBookEntry? ReadEditor()
    {
        if(EntryPassword.Password.Length==0){MessageBox.Show(this,"请输入要保存的密码。","密码本");return null;}
        return new(){Password=EntryPassword.Password,Note=EntryNote.Text,Enabled=true,CodePage=EntryEncoding.SelectedValue is int cp?cp:0};
    }
    private void AddEntry(object sender,RoutedEventArgs e)
    {
        var entry=ReadEditor();if(entry==null)return;
        if(loadError!=null){MessageBox.Show(this,"现有密码本无法读取，请先恢复备份，避免覆盖原密码本。","密码本");return;}
        if(entries.Any(p=>p.Password==entry.Password&&p.CodePage==entry.CodePage)){MessageBox.Show(this,"相同密码与编码已存在。","密码本");return;}
        Snapshot();entries.Add(entry);RefreshCount();ClearEditor(sender,e);
    }
    private void UpdateEntry(object sender,RoutedEventArgs e)
    {
        if(BookGrid.SelectedItem is not PasswordBookEntry selected)return;
        var entry=ReadEditor();if(entry==null)return;
        Snapshot();entry.Enabled=selected.Enabled;entries[entries.IndexOf(selected)]=entry;BookGrid.SelectedItem=entry;
    }
    private void RemoveEntry(object sender,RoutedEventArgs e){var selected=BookGrid.SelectedItems.Cast<PasswordBookEntry>().ToArray();if(selected.Length==0)return;Snapshot();foreach(var entry in selected)entries.Remove(entry);EntryPassword.Clear();RefreshCount();}
    private void ClearEditor(object sender,RoutedEventArgs e){BookGrid.UnselectAll();EntryPassword.Clear();EntryNote.Clear();EntryEncoding.SelectedValue=0;}
    private void SelectEntry(object sender,SelectionChangedEventArgs e)
    {if(EntryPassword!=null&&BookGrid.SelectedItem is PasswordBookEntry entry){EntryPassword.Password=entry.Password;EntryNote.Text=entry.Note;EntryEncoding.SelectedValue=entry.CodePage;}}
    private void ImportText(object sender,RoutedEventArgs e)
    {
        var dialog=new OpenFileDialog {Title="导入密码文本（密码或密码|备注，每行一条；使用编码页所选文本编码，自动识别 BOM）",Filter="密码文本|*.txt|所有文件|*.*"};
        if(dialog.ShowDialog(this)!=true)return;
        try
        {
            Encoding encoding=EncodingCatalog.Get(GlobalEncoding.SelectedValue is int cp?cp:65001);
            Snapshot();
            foreach(var entry in PasswordBookStore.ImportText(dialog.FileName,encoding))
                if(!entries.Any(p=>p.Password==entry.Password&&p.CodePage==entry.CodePage))entries.Add(entry);
            RefreshCount();
        }catch(Exception error){MessageBox.Show(this,error.Message,"导入失败");}
    }
    private void Store()
    {
        if(!int.TryParse(PasswordWorkersBox.Text,System.Globalization.NumberStyles.None,System.Globalization.CultureInfo.InvariantCulture,out int workers)||workers<0||workers>32)throw new IOException("密码匹配线程请输入 0（自动）或 1–32。");
        BookGrid.CommitEdit(DataGridEditingUnit.Cell,true);BookGrid.CommitEdit(DataGridEditingUnit.Row,true);
        settings.ProtectPasswordBook=ProtectBookBox.IsChecked==true;
        if(loadError==null && (entries.Count>0||File.Exists(PasswordBookStore.FilePath)))PasswordBookStore.Save(entries,settings.ProtectPasswordBook);
        settings.PasswordCodePage=GlobalEncoding.SelectedValue is int cp?cp:65001;
        settings.TryCommonPasswordEncodings=TryEncodingsBox.IsChecked==true;
        settings.PasswordMatchThreads=workers;
        settings.Save();
    }
    private void SaveSettings(object sender,RoutedEventArgs e)
    {try{Store();DialogResult=true;}catch(Exception error){MessageBox.Show(this,error.Message+(ProtectBookBox.IsChecked==true?"\n若当前 Windows 用户加密不可用，可取消“使用 Windows 当前用户加密保存”，明确选择普通本地密码本后重试。":""),"无法保存密码本");}}
    private void CancelSettings(object sender,RoutedEventArgs e)=>DialogResult=false;
    private void BackupBook(object sender,RoutedEventArgs e)
    {
        var dialog=new SaveFileDialog {Title="备份密码本（保留当前存储方式）",Filter="wushiZIP 密码本备份|*.wzpw",FileName="wushiZIP-密码本.wzpw"};
        if(dialog.ShowDialog(this)!=true)return;
        try{Store();PasswordBookStore.ExportBackup(dialog.FileName);MessageBox.Show(this,"密码本备份已保存。","密码本");}catch(Exception error){MessageBox.Show(this,error.Message,"备份失败");}
    }
    private void RestoreBook(object sender,RoutedEventArgs e)
    {
        var dialog=new OpenFileDialog {Title="恢复加密密码本",Filter="wushiZIP 加密密码本|*.wzpw;*.dat;*.bak|所有文件|*.*"};
        if(dialog.ShowDialog(this)!=true)return;
        try{Snapshot();PasswordBookStore.RestoreBackup(dialog.FileName);entries.Clear();foreach(var entry in PasswordBookStore.Load())entries.Add(entry);loadError=null;ProtectBookBox.IsChecked=PasswordBookStore.IsProtected;RefreshCount();}
        catch(Exception error){MessageBox.Show(this,error.Message,"恢复失败");}
    }
}
