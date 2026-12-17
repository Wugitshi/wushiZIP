using System.Globalization;
using System.Windows;
using System.Windows.Automation.Peers;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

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
        editor.PreviewMouseLeftButtonDown += (_, e) =>
        {
            if (IsPasswordVisible) return;
            editor.Focus();
            if (e.ClickCount > 1) editor.SelectAll();
            else { mask.BeginSelection(e.GetPosition(mask), Keyboard.Modifiers.HasFlag(ModifierKeys.Shift)); editor.CaptureMouse(); }
            e.Handled = true;
        };
        editor.PreviewMouseMove += (_, e) =>
        {
            if (!IsPasswordVisible && editor.IsMouseCaptured && e.LeftButton == MouseButtonState.Pressed)
            { mask.ExtendSelection(e.GetPosition(mask)); e.Handled = true; }
        };
        editor.PreviewMouseLeftButtonUp += (_, e) =>
        {
            if (!IsPasswordVisible && editor.IsMouseCaptured) { editor.ReleaseMouseCapture(); e.Handled = true; }
        };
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
        editor.SelectionBrush = IsPasswordVisible ? SystemColors.HighlightBrush : Brushes.Transparent;
        editor.CaretBrush = IsPasswordVisible ? textBrush : Brushes.Transparent;
        mask.Visibility = IsPasswordVisible ? Visibility.Collapsed : Visibility.Visible;
        reveal.Content = IsPasswordVisible ? "隐藏密码" : "显示密码";
        mask.InvalidateVisual();
    }

    private sealed class PasswordMask : FrameworkElement
    {
        private readonly TextBox editor;
        private readonly Brush brush;
        private readonly DispatcherTimer blink = new() { Interval = TimeSpan.FromMilliseconds(500) };
        private readonly Brush selection = new SolidColorBrush(Color.FromArgb(75, 37, 99, 235));
        private int firstVisible, selectionAnchor;
        private bool showCaret = true;
        private double Advance => Math.Max(8, editor.FontSize * 0.7);
        public PasswordMask(TextBox editor, Brush brush)
        {
            this.editor = editor; this.brush = brush;
            blink.Tick += (_, _) => { showCaret = !showCaret; InvalidateVisual(); };
            Loaded += (_, _) => UpdateBlink();
            Unloaded += (_, _) => blink.Stop();
            IsVisibleChanged += (_, _) => UpdateBlink();
            editor.TextChanged += (_, _) => ResetCaret();
            editor.SelectionChanged += (_, _) => ResetCaret();
            editor.GotKeyboardFocus += (_, _) => ResetCaret();
            editor.LostKeyboardFocus += (_, _) => InvalidateVisual();
        }
        private void UpdateBlink() { if (IsLoaded && IsVisible) blink.Start(); else blink.Stop(); }
        private void ResetCaret() { showCaret = true; InvalidateVisual(); }
        private Rect Viewport()
        {
            var viewport = FindViewport(editor);
            if (viewport == null || viewport.RenderSize.Width <= 0 || viewport.RenderSize.Height <= 0) return Rect.Empty;
            var clip = viewport.TransformToVisual(this).TransformBounds(new Rect(viewport.RenderSize));
            clip.Intersect(new Rect(RenderSize));
            return clip;
        }
        public void BeginSelection(Point point, bool extend)
        {
            selectionAnchor = extend ? (editor.CaretIndex == editor.SelectionStart ? editor.SelectionStart + editor.SelectionLength : editor.SelectionStart) : IndexAt(point);
            ExtendSelection(point);
        }
        public void ExtendSelection(Point point)
        {
            int index = IndexAt(point);
            editor.Select(Math.Min(selectionAnchor, index), Math.Abs(index - selectionAnchor));
            ResetCaret();
        }
        private int IndexAt(Point point)
        {
            var clip = Viewport();
            if (clip.IsEmpty) return editor.CaretIndex;
            int[] starts = StringInfo.ParseCombiningCharacters(editor.Text);
            int slot = Math.Clamp(firstVisible + (int)Math.Round((point.X - clip.Left) / Advance), 0, starts.Length);
            return slot == starts.Length ? editor.Text.Length : starts[slot];
        }
        protected override void OnRender(DrawingContext drawing)
        {
            base.OnRender(drawing);
            if (!editor.IsArrangeValid) return;
            // The real editor retains IME and Unicode editing. Hidden text,
            // selection and caret share uniform grapheme slots in its viewport.
            var clip = Viewport();
            if (clip.IsEmpty) return;
            int[] starts = StringInfo.ParseCombiningCharacters(editor.Text);
            int caretSlot = starts.Count(start => start < editor.CaretIndex);
            int slots = Math.Max(1, (int)Math.Floor((clip.Width - 2) / Advance));
            firstVisible = Math.Clamp(firstVisible, 0, Math.Max(0, starts.Length - slots));
            if (caretSlot < firstVisible) firstVisible = caretSlot;
            if (caretSlot > firstVisible + slots) firstVisible = caretSlot - slots;
            Rect caret = editor.GetRectFromCharacterIndex(editor.CaretIndex);
            if (!caret.IsEmpty) caret = editor.TransformToVisual(this).TransformBounds(caret);
            double centerY = caret.IsEmpty ? clip.Top + clip.Height / 2 : caret.Top + caret.Height / 2;
            double height = caret.IsEmpty ? editor.FontSize * 1.3 : caret.Height;
            drawing.PushClip(new RectangleGeometry(clip));
            for (int index = firstVisible; index < Math.Min(starts.Length, firstVisible + slots); index++)
            {
                double left = clip.Left + (index - firstVisible) * Advance;
                if (starts[index] >= editor.SelectionStart && starts[index] < editor.SelectionStart + editor.SelectionLength)
                    drawing.DrawRectangle(selection, null, new Rect(left, centerY - height / 2, Advance, height));
                double radius = Math.Max(1.5, editor.FontSize * 0.14);
                drawing.DrawEllipse(brush, null, new Point(left + Advance / 2, centerY), radius, radius);
            }
            if (editor.IsKeyboardFocusWithin && editor.SelectionLength == 0 && showCaret)
            {
                double x = clip.Left + (caretSlot - firstVisible) * Advance;
                drawing.DrawLine(new Pen(brush, 1), new Point(x, centerY - height / 2), new Point(x, centerY + height / 2));
            }
            drawing.Pop();
        }
        private static ScrollContentPresenter? FindViewport(DependencyObject parent)
        {
            for (int i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
            {
                var child = VisualTreeHelper.GetChild(parent, i);
                if (child is ScrollContentPresenter viewport) return viewport;
                if (FindViewport(child) is { } found) return found;
            }
            return null;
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
