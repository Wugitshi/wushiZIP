using System.Windows;
using System.Windows.Controls;

namespace WushiZip;

public sealed class RenameSettingsWindow : Window
{
    public RenameSettingsWindow(Settings settings)
    {
        Title="解压完成后改名";Width=650;Height=420;WindowStartupLocation=WindowStartupLocation.CenterOwner;ResizeMode=ResizeMode.NoResize;
        var panel=new StackPanel{Margin=new Thickness(22)};Content=panel;var enabled=new CheckBox{Content="完整解压成功后自动更改原压缩包名称",IsChecked=settings.RenameAfterExtraction};panel.Children.Add(enabled);
        panel.Children.Add(new TextBlock{Text="改名模板（可直接编辑）",Margin=new Thickness(0,16,0,5)});var template=new ComboBox{IsEditable=true,ItemsSource=ArchiveRename.Templates,Text=settings.RenameTemplate};panel.Children.Add(template);
        panel.Children.Add(new TextBlock{Text="时间格式",Margin=new Thickness(0,12,0,5)});var time=new TextBox{Text=settings.RenameTimeFormat};panel.Children.Add(time);
        panel.Children.Add(new TextBlock{Text="{} / {name} 原名；（）/() / {password} 成功密码；【】 / {time} / {date} 完成时间；{duration} 为秒。可组合这些占位符。原扩展名保留，同名自动编号。",TextWrapping=TextWrapping.Wrap,Margin=new Thickness(0,12,0,5)});
        var preview=new TextBlock{TextWrapping=TextWrapping.Wrap};panel.Children.Add(preview);void Refresh(){try{preview.Text="预览："+ArchiveRename.Render(template.Text,"示例压缩包","示例密码",DateTime.Now,TimeSpan.FromSeconds(12.34),time.Text)+".7z";}catch{preview.Text="请检查模板与时间格式。";}}
        template.AddHandler(TextBox.TextChangedEvent,new TextChangedEventHandler((_,_)=>Refresh()));time.TextChanged+=(_,_)=>Refresh();Refresh();
        panel.Children.Add(new TextBlock{Text="使用密码占位符会把密码写进文件名；文件名禁止的字符替换为 _。默认关闭。",TextWrapping=TextWrapping.Wrap,Margin=new Thickness(0,10,0,10)});
        var save=new Button{Content="保存设置",HorizontalAlignment=HorizontalAlignment.Right};save.Click+=(_,_)=>{try{_=ArchiveRename.Render(template.Text,"示例","",DateTime.Now,TimeSpan.Zero,time.Text);settings.RenameAfterExtraction=enabled.IsChecked==true;settings.RenameTemplate=template.Text;settings.RenameTimeFormat=time.Text;settings.Save();DialogResult=true;}catch(Exception error){MessageBox.Show(this,error.Message,"改名设置");}};panel.Children.Add(save);
    }
}
