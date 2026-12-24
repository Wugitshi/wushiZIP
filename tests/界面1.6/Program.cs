using System.Globalization;
using System.IO;
using System.Reflection;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using WushiZip;

class Program
{
    static readonly string Root=@"D:\jiebao\wushiZIP\缓存\验证\1.6.0\UI";
    static readonly string Tools=@"D:\jiebao\wushiZIP\PC\tools";
    static readonly List<object> Results=[];
    static int failures;
    static void Assert(bool value,string reason){if(!value)throw new Exception(reason);}
    static void Check(string name,Action action){try{action();Results.Add(new{name,passed=true});Console.WriteLine("PASS "+name);}catch(Exception error){failures++;Results.Add(new{name,passed=false,error=error.ToString()});Console.WriteLine("FAIL "+name+": "+error.Message);}}
    static void Pump(Task task)
    {
        var frame=new DispatcherFrame();
        task.ContinueWith(_=>Dispatcher.CurrentDispatcher.BeginInvoke(()=>frame.Continue=false),TaskScheduler.FromCurrentSynchronizationContext());
        Dispatcher.PushFrame(frame);task.GetAwaiter().GetResult();
    }
    static T Field<T>(object owner,string name)=> (T)owner.GetType().GetField(name,BindingFlags.Instance|BindingFlags.NonPublic)!.GetValue(owner)!;
    static ArchiveFormat Format(string id)=>CompressionEngine.Formats.Single(f=>f.Id==id);
    [STAThread] static int Main()
    {
        Directory.CreateDirectory(Root);Environment.SetEnvironmentVariable("WUSHIZIP_DATA_DIR",Path.Combine(Root,"profile-"+Guid.NewGuid().ToString("N")));
        var app=new WushiZip.App();app.InitializeComponent();app.ShutdownMode=ShutdownMode.OnExplicitShutdown;
        SynchronizationContext.SetSynchronizationContext(new DispatcherSynchronizationContext(Dispatcher.CurrentDispatcher));
        Check("format-method-controls",()=>{
            var w=new CompressionWindow{ShowActivated=false,Left=-10000,Top=-10000};w.Show();w.UpdateLayout();
            var format=(ComboBox)w.FindName("Format");var method=(ComboBox)w.FindName("Method");
            void Visible(string name,bool expected)=>Assert(((UIElement)w.FindName(name)).Visibility==(expected?Visibility.Visible:Visibility.Collapsed),name+" visibility mismatch for "+format.SelectedItem);
            Assert(((CheckBox)w.FindName("SavePassword")).IsChecked==false,"Save default should be opt-in");
            foreach(var f in CompressionEngine.Formats){format.SelectedItem=f;w.UpdateLayout();Assert(method.SelectedItem!=null,"No method");Assert(((FrameworkElement)((FrameworkElement)w.FindName("Password")).Parent).Visibility==(f.Password?Visibility.Visible:Visibility.Collapsed),"Password row visibility");Visible("Cover",f.Id is "mp4" or "mp4zarchive" or "mkv" or "apate");Visible("Dictionary",f.Id=="7z");Visible("PasswordEncoding",f.Id is "zip" or "zipx" or "mp4" or "mp4zarchive" or "mkv" or "apate");}
            format.SelectedItem=Format("zip");method.SelectedItem="Copy";Visible("Level",false);
            format.SelectedItem=Format("tar");Visible("Level",false);Visible("PasswordEncoding",false);
            format.SelectedItem=Format("enc");Visible("Level",false);Visible("CodecQuality",false);
            format.SelectedItem=Format("7z");method.SelectedItem="Copy [std]";Visible("CodecQuality",false);Visible("Dictionary",false);Visible("Threads",false);Visible("Filter",false);
            method.SelectedItem="LZMA2 [std]";Visible("Dictionary",true);Visible("Filter",true);
            method.SelectedItem="Brotli";Visible("Dictionary",false);Visible("Filter",false);
            ((CheckBox)w.FindName("SelfExtract")).IsChecked=true;Visible("SplitSize",false);
            var button=(Button)w.FindName("Start");button.ApplyTemplate();Assert(button.Template.FindName("Chrome",button) is Border,"Animated template missing");
            w.Close();
        });
        Check("password-mask-graphemes-and-scroll",()=>{
            var input=new PasswordInput{Width=400,FontSize=18};var w=new Window{Content=input,Width=430,Height=110,ShowActivated=false,Left=-10000,Top=-10000};w.Show();
            var editor=Field<TextBox>(input,"editor");var mask=Field<FrameworkElement>(input,"mask");
            var geometry=new List<object>();
            foreach(string text in new[]{"iiiWWW123中文_日本語🔒e\u0301","אבג-中文-Wi🔒",new string('W',30)+"中文🔒iii"}){
                input.Password=text;w.UpdateLayout();editor.Focus();editor.CaretIndex=editor.Text.Length;editor.ScrollToHorizontalOffset(double.MaxValue);w.UpdateLayout();Pump(Task.Delay(25));
                var drawing=VisualTreeHelper.GetDrawing(mask);Assert(drawing!=null,"No dot drawing");
                IEnumerable<EllipseGeometry> Dots(Drawing d)=>d is DrawingGroup group?group.Children.SelectMany(Dots):d is GeometryDrawing {Geometry:EllipseGeometry ellipse}?new[]{ellipse}:[];
                var ellipses=Dots(drawing!).ToArray();
                Assert(ellipses.Length>0&&ellipses.Length<=StringInfo.ParseCombiningCharacters(text).Length,"Wrong grapheme dot count");
                double advance=Math.Max(8,editor.FontSize*0.7);
                for(int i=0;i<ellipses.Length;i++){var center=ellipses[i].Center;if(i>0)Assert(Math.Abs(center.X-ellipses[i-1].Center.X-advance)<0.01,"Uneven dot spacing");Assert(2*ellipses[i].RadiusX<advance,"Dots overlap");Assert(double.IsFinite(center.X)&&double.IsFinite(center.Y),"Nonfinite dot");}
                geometry.Add(new{text,offset=editor.HorizontalOffset,dots=ellipses.Select(e=>new{x=e.Center.X,y=e.Center.Y})});
            }
            input.Password="iiiWWW123中文_日本語🔒e\u0301";editor.ScrollToHome();w.UpdateLayout();
            var begin=mask.GetType().GetMethod("BeginSelection")!;begin.Invoke(mask,[new Point(12+3*Math.Max(8,editor.FontSize*0.7),30),false]);Assert(editor.CaretIndex==3,"Mask click did not map to matching grapheme");
            editor.CaretIndex=editor.Text.Length;w.UpdateLayout();Pump(Task.Delay(25));
            var bitmap=new RenderTargetBitmap((int)input.ActualWidth,(int)input.ActualHeight,96,96,PixelFormats.Pbgra32);bitmap.Render(input);var png=new PngBitmapEncoder();png.Frames.Add(BitmapFrame.Create(bitmap));using(var stream=File.Create(Path.Combine(Root,"password-mask.png")))png.Save(stream);
            File.WriteAllText(Path.Combine(Root,"password-geometry.json"),JsonSerializer.Serialize(geometry,new JsonSerializerOptions{WriteIndented=true}));
            input.TogglePasswordVisibility();Assert(input.IsPasswordVisible&&mask.Visibility==Visibility.Collapsed,"Reveal failed");input.Clear();Assert(input.Password.Length==0&&!input.IsPasswordVisible,"Clear failed");w.Close();
        });
        Check("native-progress-and-header-encryption",()=>Pump(TestCompression()));
        Check("process-progress-parser",()=>Pump(TestParser()));
        Check("compression-password-save",()=>Pump(TestSave()));
        File.WriteAllText(Path.Combine(Root,"results.json"),JsonSerializer.Serialize(new{passed=Results.Count-failures,total=Results.Count,tests=Results},new JsonSerializerOptions{WriteIndented=true}));
        app.Shutdown();return failures==0?0:1;
    }
    static async Task TestCompression()
    {
        string input=Path.Combine(Root,"input-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(input);byte[] data=new byte[1024*1024];new Random(123).NextBytes(data);for(int i=0;i<24;i++)File.WriteAllBytes(Path.Combine(input,"中文-"+i+".bin"),data);
        var updates=new List<ProgressUpdate>();var progress=new InlineProgress(updates.Add);
        string archive=Path.Combine(Root,"encrypted-"+Guid.NewGuid().ToString("N")+".7z");
        var result=await new CompressionEngine(progress,toolsDirectory:Tools).CreateAsync(new(new[]{input},archive,Format("7z"),"ui-test-password",Level:1));Assert(result.Success,result.Message);
        Assert(updates.Any(p=>p.Message.Contains("按字节")&&p.Percent>0&&p.Percent<100),"No real copy progress");Assert(updates.Any(p=>p.Message=="压缩 7Z"&&p.Percent.HasValue),"No native progress");Assert(updates[^1].Percent==100,"No successful final 100");
        var list=await ProcessRunner.RunAsync(Path.Combine(Tools,"7zip","7z.exe"),new[]{"l","-slt","-pwrong",archive},Root);Assert(list.Code!=0&&!list.Output.Contains("中文-0.bin"),"Encrypted header exposed filenames");
        var valid=await ProcessRunner.RunAsync(Path.Combine(Tools,"7zip","7z.exe"),new[]{"t","-pui-test-password",archive},Root);Assert(valid.Code==0,valid.Error);
        File.WriteAllText(Path.Combine(Root,"compression-progress.json"),JsonSerializer.Serialize(updates,new JsonSerializerOptions{WriteIndented=true}));
    }
    static async Task TestParser()
    {
        var values=new List<int>();await ProcessRunner.RunAsync(@"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe",new[]{"-NoProfile","-Command","[Console]::Write('build 43');[Console]::Out.Flush()"},Root,progress:values.Add);Assert(values.Count==0,"Bare integer mistaken for progress");
        await ProcessRunner.RunAsync(@"C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe",new[]{"-NoProfile","-Command","[Console]::WriteLine('PROGRESS:37');[Console]::WriteLine(' 76%')"},Root,progress:values.Add);Assert(values.Contains(76),"Native percent not parsed");
    }
    static async Task TestSave()
    {
        new Settings{ProtectPasswordBook=false}.Save();
        string input=Path.Combine(Root,"save-input.txt");File.WriteAllText(input,"save password test");
        var w=new CompressionWindow(new[]{input}){ShowActivated=false,Left=-10000,Top=-10000};w.Show();
        ((PasswordInput)w.FindName("Password")).Password="compression-save-test";((CheckBox)w.FindName("SavePassword")).IsChecked=true;((TextBox)w.FindName("Output")).Text=Path.Combine(Root,"save-"+Guid.NewGuid().ToString("N")+".7z");
        // Test build uses a tools junction prepared by its runner.
        Assert(Directory.Exists(Path.Combine(AppContext.BaseDirectory,"tools")),"Test tools junction missing");
        typeof(CompressionWindow).GetMethod("StartCompression",BindingFlags.Instance|BindingFlags.NonPublic)!.Invoke(w,[w,new RoutedEventArgs()]);
        var start=(Button)w.FindName("Start");while(!start.IsEnabled)await Task.Delay(20);
        File.WriteAllText(Path.Combine(Root,"password-save-log.txt"),((TextBox)w.FindName("Log")).Text);
        var stored=PasswordBookStore.Load();Assert(stored.Any(e=>e.Password=="compression-save-test"&&e.Note=="压缩成功保存"),"Compression password not saved: "+((TextBox)w.FindName("Log")).Text);
        Assert(SuccessfulPasswordLearner.Remember([new("compression-save-test",65001)],true,"重复")==0,"Duplicate password saved");w.Close();
    }
    sealed class InlineProgress(Action<ProgressUpdate> report):IProgress<ProgressUpdate>{public void Report(ProgressUpdate value)=>report(value);}
}
