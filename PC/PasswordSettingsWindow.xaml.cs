using Microsoft.Win32;
using System.Collections.ObjectModel;
using System.Text;
using System.Windows;
using System.Windows.Controls;

namespace WushiZip;

public partial class PasswordSettingsWindow : Window
{
    private readonly Settings settings;
    private readonly ObservableCollection<PasswordBookEntry> entries;
    private string? loadError;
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
        try{ProtectBookBox.IsChecked=File.Exists(PasswordBookStore.FilePath)?PasswordBookStore.IsProtected:settings.ProtectPasswordBook;}
        catch{ProtectBookBox.IsChecked=settings.ProtectPasswordBook;}
        EntryPassword.Password=initialPassword;
        EncodingCountText.Text=$"可选 {EncodingCatalog.All.Count} 种系统支持的编码。";
        PathText.Text=PasswordBookStore.FilePath;PathText.ToolTip=PasswordBookStore.FilePath;RefreshCount();
    }
    private void RefreshCount(){CountText.Text=loadError==null?$"共 {entries.Count} 条常用密码 · 保存后自动载入":"密码本读取失败，可使用“恢复备份”修复";CountText.ToolTip=loadError;}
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
        entries.Add(entry);RefreshCount();ClearEditor(sender,e);
    }
    private void UpdateEntry(object sender,RoutedEventArgs e)
    {
        if(BookGrid.SelectedItem is not PasswordBookEntry selected)return;
        var entry=ReadEditor();if(entry==null)return;
        entry.Enabled=selected.Enabled;entries[entries.IndexOf(selected)]=entry;BookGrid.SelectedItem=entry;
    }
    private void RemoveEntry(object sender,RoutedEventArgs e){if(BookGrid.SelectedItem is PasswordBookEntry entry)entries.Remove(entry);RefreshCount();}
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
            foreach(var entry in PasswordBookStore.ImportText(dialog.FileName,encoding))
                if(!entries.Any(p=>p.Password==entry.Password&&p.CodePage==entry.CodePage))entries.Add(entry);
            RefreshCount();
        }catch(Exception error){MessageBox.Show(this,error.Message,"导入失败");}
    }
    private void Store()
    {
        BookGrid.CommitEdit(DataGridEditingUnit.Cell,true);BookGrid.CommitEdit(DataGridEditingUnit.Row,true);
        settings.ProtectPasswordBook=ProtectBookBox.IsChecked==true;
        if(loadError==null && (entries.Count>0||File.Exists(PasswordBookStore.FilePath)))PasswordBookStore.Save(entries,settings.ProtectPasswordBook);
        settings.PasswordCodePage=GlobalEncoding.SelectedValue is int cp?cp:65001;
        settings.TryCommonPasswordEncodings=TryEncodingsBox.IsChecked==true;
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
        try{PasswordBookStore.RestoreBackup(dialog.FileName);entries.Clear();foreach(var entry in PasswordBookStore.Load())entries.Add(entry);loadError=null;ProtectBookBox.IsChecked=PasswordBookStore.IsProtected;RefreshCount();}
        catch(Exception error){MessageBox.Show(this,error.Message,"恢复失败");}
    }
}
