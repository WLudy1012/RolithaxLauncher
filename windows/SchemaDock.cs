using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using System.Text.Json;

namespace Rolithax.Windows;

public sealed partial class MainWindow
{
    private FrameworkElement SchemaDock(ConsoleRun run, ConsolePluginView view)
    {
        SchemaInstallation[] installed;
        try
        {
            installed = schemaLibrary.Installed().OrderBy(item => item.Metadata.Name,
                StringComparer.CurrentCultureIgnoreCase).ToArray();
        }
        catch (Exception error) when (error is IOException or JsonException or UnauthorizedAccessException or InvalidDataException)
        {
            installed = [];
            Notice("无法读取已安装插件，请检查插件中心。");
        }
        SchemaInstallation?[] choices = [null, .. installed];
        var items = new StackPanel { Spacing = 5, VerticalAlignment = VerticalAlignment.Center };
        var scroll = new ScrollViewer
        {
            Width = 88, Content = items, VerticalContentAlignment = VerticalAlignment.Center,
            HorizontalScrollMode = ScrollMode.Disabled, VerticalScrollBarVisibility = ScrollBarVisibility.Hidden,
        };
        AutomationProperties.SetName(scroll, "Schema 插件栏");
        var dock = new Border { Child = scroll, Style = Resource<Style>("RolithaxWorkspaceSurfaceStyle"),
            CornerRadius = new CornerRadius(10), Padding = new Thickness(2, 5, 2, 5) };
        var icons = new List<Grid>();
        var labels = new List<TextBlock>();
        var buttons = new List<Button>();
        var lifetime = new CancellationTokenSource();
        var settle = DispatcherQueue.CreateTimer();
        settle.IsRepeating = false;
        settle.Interval = TimeSpan.FromMilliseconds(350);
        dock.Unloaded += (_, _) =>
        {
            if (lifetime.IsCancellationRequested) return;
            settle.Stop();
            lifetime.Cancel();
            lifetime.Dispose();
        };
        var selected = -1;
        var wheelPosition = 0;
        Task Select(int index) => RunAsync(async () =>
        {
            if (!IsCurrentConsole(run) || tab != "console-panel") return;
            if (choices[index] is { } choice)
                await EnableInstalledSchemaAsync(run, choice);
            else if (run.ImportedPanel)
                await RestoreConsolePanelAsync(run);
        });
        for (var index = 0; index < choices.Length; index++)
        {
            var choice = choices[index];
            var name = choice?.Metadata.Name ?? "内置面板";
            var icon = PluginIcon();
            if (choice is null)
            {
                icon.Children.Clear();
                icon.Children.Add(new Image { Source = new BitmapImage(new Uri("ms-appx:///Assets/Rolithax.png")),
                    Stretch = Stretch.Uniform });
            }
            else
                _ = LoadInstalledIconAsync(choice, icon, lifetime.Token);
            var label = Text(name, "CaptionTextBlockStyle");
            label.TextAlignment = Microsoft.UI.Xaml.TextAlignment.Center;
            label.MaxLines = 2;
            label.TextTrimming = TextTrimming.CharacterEllipsis;
            var content = CompactStack(icon, label);
            var button = new Button { Content = content, Width = 80, MinHeight = 44,
                Padding = new Thickness(3, 5, 3, 5), HorizontalAlignment = HorizontalAlignment.Center };
            int target = index;
            button.Click += async (_, _) =>
            {
                settle.Stop();
                wheelPosition = target;
                await Select(target);
                if (dock.IsLoaded) ReturnToActive();
            };
            AutomationProperties.SetName(button, name);
            ToolTipService.SetToolTip(button, name);
            AutomationProperties.SetHelpText(button, "点击或按回车打开面板，滚轮切换插件");
            icons.Add(icon);
            labels.Add(label);
            buttons.Add(button);
            items.Children.Add(button);
        }
        void ShowPosition(int position)
        {
            for (var i = 0; i < choices.Length; i++)
            {
                var activeItem = i == selected;
                var distance = Math.Min(Math.Abs(i - position), 3);
                icons[i].Width = icons[i].Height = 34 - 4 * distance;
                icons[i].Opacity = systemThemeSettings?.HighContrast == true ? 1 : 1 - 0.09 * distance;
                labels[i].Visibility = activeItem || i == position ? Visibility.Visible : Visibility.Collapsed;
                buttons[i].Style = Resource<Style>(activeItem ? "SchemaDockSelectedStyle" : "SubtleButtonStyle");
                AutomationProperties.SetItemStatus(buttons[i], activeItem ? "当前面板" : "");
            }
        }
        void ReturnToActive()
        {
            var previous = wheelPosition;
            wheelPosition = Math.Max(selected, 0);
            ShowPosition(wheelPosition);
            if (previous != wheelPosition)
                buttons[wheelPosition].StartBringIntoView(new BringIntoViewOptions { VerticalAlignmentRatio = 0.5 });
        }
        view.RefreshDock = () =>
        {
            var index = run.SchemaPackage is { } activePackage
                ? Array.FindIndex(choices, item => item?.Metadata.Id == activePackage.Metadata.Id) : 0;
            if (selected == index) return;
            selected = index;
            wheelPosition = Math.Max(index, 0);
            ShowPosition(wheelPosition);
            if (index >= 0)
                DispatcherQueue.TryEnqueue(() => buttons[index].StartBringIntoView(new BringIntoViewOptions
                    { VerticalAlignmentRatio = 0.5, AnimationDesired = systemUi.AnimationsEnabled }));
        };
        settle.Tick += async (_, _) =>
        {
            if (wheelPosition != selected && dock.IsLoaded) await Select(wheelPosition);
            if (dock.IsLoaded) ReturnToActive();
        };
        void Browse(int steps)
        {
            if (busy || steps == 0) return;
            var next = Math.Clamp(wheelPosition + steps, 0, choices.Length - 1);
            if (next == wheelPosition) return;
            settle.Stop();
            wheelPosition = next;
            ShowPosition(next);
            buttons[next].StartBringIntoView(new BringIntoViewOptions { VerticalAlignmentRatio = 0.5 });
            if (next != selected) settle.Start();
        }
        var wheelDelta = 0;
        dock.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, args) =>
        {
            var pointer = args.GetCurrentPoint(dock).Properties;
            if (pointer.IsHorizontalMouseWheel || choices.Length < 2) return;
            args.Handled = true;
            wheelDelta += pointer.MouseWheelDelta;
            Browse(-wheelDelta / 120);
            wheelDelta %= 120;
        }), true);
        dock.KeyDown += (_, args) =>
        {
            if (args.Key is not (global::Windows.System.VirtualKey.Up or global::Windows.System.VirtualKey.Down)) return;
            args.Handled = true;
            Browse(args.Key == global::Windows.System.VirtualKey.Down ? 1 : -1);
        };
        return dock;
    }
}
