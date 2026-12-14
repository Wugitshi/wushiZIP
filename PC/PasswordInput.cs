using System.Globalization;
using System.Windows;
using System.Windows.Automation.Peers;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;

namespace WushiZip;

// A real TextBox keeps IME composition, paste and Unicode editing intact.
// Hidden mode draws password dots over transparent text without rewriting it.
public sealed class PasswordInput : UserControl
{
    private readonly PasswordEditor editor;
    private readonly PasswordMask mask;
    private readonly Button reveal;
    private readonly Brush textBrush = new SolidColorBrush(Color.FromRgb(0x17, 0x25, 0x54));
    public string Password
    {
        get => editor.Text;
        set { editor.Text = value ?? ""; editor.CaretIndex = editor.Text.Length; }
    }
    public bool IsPasswordVisible { get; private set; }

    public PasswordInput()
    {
        editor = new PasswordEditor(this) { VerticalContentAlignment = VerticalAlignment.Center,
            Padding = new Thickness(9, 7, 9, 7), BorderBrush = new SolidColorBrush(Color.FromRgb(0xcb, 0xd5, 0xe1)),
            CaretBrush = textBrush, IsUndoEnabled = false };
        InputMethod.SetIsInputMethodEnabled(editor, true);
        mask = new PasswordMask(editor, textBrush) { IsHitTestVisible = false, ClipToBounds = true };
        var field = new Grid(); field.Children.Add(editor); field.Children.Add(mask);
        reveal = new Button { Content = "显示密码", Padding = new Thickness(8, 7, 8, 7), Margin = new Thickness(6, 0, 0, 0),
            MinWidth = 66, ToolTip = "显示或隐藏已输入的密码；支持中文、日文等输入法" };
        reveal.Click += (_, _) => TogglePasswordVisibility();
        var layout = new Grid(); layout.ColumnDefinitions.Add(new ColumnDefinition());
        layout.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        layout.Children.Add(field); Grid.SetColumn(reveal, 1); layout.Children.Add(reveal); Content = layout;
        editor.TextChanged += (_, _) => mask.InvalidateVisual();
        editor.SelectionChanged += (_, _) => mask.InvalidateVisual();
        editor.SizeChanged += (_, _) => mask.InvalidateVisual();
        editor.AddHandler(ScrollViewer.ScrollChangedEvent, new ScrollChangedEventHandler((_, _) => mask.InvalidateVisual()));
        Loaded += (_, _) => mask.InvalidateVisual();
        ApplyVisibility();
    }

    public void TogglePasswordVisibility()
    {
        IsPasswordVisible = !IsPasswordVisible;
        ApplyVisibility();
        editor.Focus();
    }
    public void Clear()
    {
        editor.Clear(); IsPasswordVisible = false; ApplyVisibility();
    }
    private void ApplyVisibility()
    {
        editor.Foreground = IsPasswordVisible ? textBrush : Brushes.Transparent;
        editor.SelectionTextBrush = IsPasswordVisible ? textBrush : Brushes.Transparent;
        mask.Visibility = IsPasswordVisible ? Visibility.Collapsed : Visibility.Visible;
        reveal.Content = IsPasswordVisible ? "隐藏密码" : "显示密码";
        mask.InvalidateVisual();
    }

    private sealed class PasswordMask(TextBox editor, Brush brush) : FrameworkElement
    {
        protected override void OnRender(DrawingContext drawing)
        {
            base.OnRender(drawing);
            if (!editor.IsArrangeValid || editor.Text.Length == 0) return;
            var clip = new Rect(editor.BorderThickness.Left + editor.Padding.Left, editor.BorderThickness.Top,
                Math.Max(0, ActualWidth - editor.BorderThickness.Left - editor.BorderThickness.Right - editor.Padding.Left - editor.Padding.Right),
                Math.Max(0, ActualHeight - editor.BorderThickness.Top - editor.BorderThickness.Bottom));
            drawing.PushClip(new RectangleGeometry(clip));
            int[] starts = StringInfo.ParseCombiningCharacters(editor.Text);
            for (int index = 0; index < starts.Length; index++)
            {
                var before = editor.GetRectFromCharacterIndex(starts[index]);
                var after = editor.GetRectFromCharacterIndex(index + 1 < starts.Length ? starts[index + 1] : editor.Text.Length);
                if (before.IsEmpty || after.IsEmpty) continue;
                double x = (before.X + after.X) / 2, radius = Math.Max(1.5, editor.FontSize * 0.14);
                drawing.DrawEllipse(brush, null, new Point(x, before.Top + before.Height / 2), radius, radius);
            }
            drawing.Pop();
        }
    }
    private sealed class PasswordEditor(PasswordInput owner) : TextBox
    {
        protected override AutomationPeer OnCreateAutomationPeer() => new PasswordEditorPeer(this, owner);
    }
    private sealed class PasswordEditorPeer(TextBox editor, PasswordInput owner) : TextBoxAutomationPeer(editor)
    {
        protected override bool IsPasswordCore() => !owner.IsPasswordVisible;
        public override object? GetPattern(PatternInterface patternInterface)
            => !owner.IsPasswordVisible && patternInterface is PatternInterface.Value or PatternInterface.Text
                ? null : base.GetPattern(patternInterface);
    }
}
