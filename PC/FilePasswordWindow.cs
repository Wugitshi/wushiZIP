using System.Windows;
using System.Windows.Controls;

namespace WushiZip;

public sealed class FilePasswordWindow : Window
{
    public FilePasswordOptions? PasswordOptions { get; private set; }
    public FilePasswordWindow(string label,FilePasswordOptions? current=null)
    {
        Title="单个文件的解压密码";Width=600;SizeToContent=SizeToContent.Height;ResizeMode=ResizeMode.NoResize;WindowStartupLocation=WindowStartupLocation.CenterOwner;
        var panel=new StackPanel{Margin=new Thickness(22)};Content=panel;
        panel.Children.Add(new TextBlock{Text=label,TextWrapping=TextWrapping.Wrap,FontWeight=FontWeights.SemiBold});
        panel.Children.Add(new TextBlock{Text="此设置优先用于所选文件和它的内层。每项留空时继续使用全局密码和密码本。",TextWrapping=TextWrapping.Wrap,Margin=new Thickness(0,10,0,15)});
        panel.Children.Add(new TextBlock{Text="压缩包 / 隐写密码",Margin=new Thickness(0,0,0,5)});
        var archive=new PasswordInput{Password=current?.UnifiedPassword??""};panel.Children.Add(archive);
        panel.Children.Add(new TextBlock{Text="ENC 独立密码",Margin=new Thickness(0,13,0,5)});
        var enc=new PasswordInput{Password=current?.EncPassword??""};panel.Children.Add(enc);
        var remember=new CheckBox{Content="完整成功后允许将这些密码保存到密码本",IsChecked=current?.SaveSuccessfulPasswords??true,Margin=new Thickness(0,15,0,0)};panel.Children.Add(remember);
        panel.Children.Add(new TextBlock{Text="同时需要勾选主窗口的“成功后保存密码”；失败或部分完成时不会保存。",TextWrapping=TextWrapping.Wrap,Margin=new Thickness(0,5,0,16)});
        var buttons=new StackPanel{Orientation=Orientation.Horizontal,HorizontalAlignment=HorizontalAlignment.Right};panel.Children.Add(buttons);
        var reset=new Button{Content="恢复全局设置"};reset.Click+=(_,_)=>{PasswordOptions=null;DialogResult=true;};buttons.Children.Add(reset);
        var save=new Button{Content="应用",IsDefault=true};save.Click+=(_,_)=>{var value=new FilePasswordOptions(archive.Password.Length>0?archive.Password:null,enc.Password.Length>0?enc.Password:null,remember.IsChecked==true);PasswordOptions=value.HasOverride?value:null;DialogResult=true;};buttons.Children.Add(save);
        var close=new Button{Content="取消",IsCancel=true};buttons.Children.Add(close);
    }
}
