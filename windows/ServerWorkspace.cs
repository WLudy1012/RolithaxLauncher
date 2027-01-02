using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.System;

namespace Rolithax.Windows;

public sealed partial class MainWindow
{
    private sealed class ConsoleRun(Node node, long serverId, long epoch)
    {
        public Node Node { get; } = node;
        public long ServerId { get; } = serverId;
        public long Epoch { get; } = epoch;
        public bool Polling { get; set; }
        public bool Connected { get; set; }
        public string ConnectionError { get; set; } = "";
        public long LastSequence { get; set; }
        public List<string> Lines { get; } = [];
        public List<string> CommandHistory { get; } = [];
        public int HistoryIndex { get; set; }
        public string Draft { get; set; } = "";
        public string Filter { get; set; } = "";
        public bool Follow { get; set; } = true;
        public double ScrollOffset { get; set; }
        public int SelectionStart { get; set; }
        public int SelectionLength { get; set; }
        public bool EulaRequired { get; set; }
        public bool EulaAcknowledged { get; set; }
        public ConsolePanelSnapshot? Panel { get; set; }
        public bool ImportedPanel { get; set; }
        public SchemaPackage? SchemaPackage { get; set; }
        public SchemaInstallation? PanelInstallation { get; set; }
        public string SchemaCompatibility { get; set; } = "";
        public string[] SchemaChecks { get; set; } = [];
        public bool SchemaCompatibilityAllowsActions { get; set; } = true;
        public HashSet<string> AllowedPanelGrants { get; set; } = [];
        public string SchemaBindingKey => ServerId.ToString(System.Globalization.CultureInfo.InvariantCulture);
        public Dictionary<string, string> AllowedPanelCommands { get; set; } = [];
        private readonly Dictionary<string, PanelSession> panels = [];
        public PanelSession CurrentPanel
        {
            get
            {
                var key = PanelInstallation?.Digest ?? "";
                if (!panels.TryGetValue(key, out var session)) panels[key] = session = new();
                return session;
            }
        }
        public Dictionary<string, string> PanelDrafts => CurrentPanel.Drafts;
    }

    private sealed class PanelSession
    {
        public Dictionary<string, string> Drafts { get; } = [];
        public double ScrollOffset { get; set; }
    }

    private ConsoleRun? consoleRun;
    private Task consoleStop = Task.CompletedTask;
    private bool polling;
    private ScrollViewer? consoleOutputScroll;
    private TextBlock? consoleOutput;
    private TextBlock? consolePlaceholder;
    private TextBlock? consoleStatus;
    private Button? consoleSend;
    private Button? consoleEula;

    private Task OpenServer(Node node, Server server, string destination) => RunAsync(async () =>
    {
        SelectNode(node);
        LeaveServer();
        selectedServer = server;
        remotePath = "";
        if (page != "instances")
            Navigate("instances");
        await ChangeTabAsync(node, server, node.Connection.IsThirdParty ? "console" : destination);
    });

    private void LeaveServer()
    {
        selectedServer = null;
        StopConsole();
    }

    private void StopConsole()
    {
        if (consoleRun is { } run)
        {
            consoleRun = null;
            consoleStop = StopConsoleAsync(run.Node);
        }
        ResetConsoleViews();
    }

    private void ResetConsoleViews()
    {
        consoleOutputScroll = null;
        consoleOutput = null;
        consolePlaceholder = null;
        consoleStatus = null;
        consoleSend = null;
        consoleEula = null;
        consolePluginView?.SaveScroll();
        consolePluginView = null;
    }

    private async Task StopConsoleAsync(Node node)
    {
        try { await CallAsync(node, "consoleStop"); }
        catch (Exception) { }
    }

    private async Task ChangeTabAsync(Node node, Server server, string destination)
    {
        tab = destination;
        if ((destination is "console" or "console-panel") && ConsoleFor(node, server) is null)
        {
            try
            {
                await consoleStop;
                var start = await CallAsync(node, "consoleStart", new { id = server.Id });
                if (closed)
                    return;
                var epoch = start.Field("streamEpoch").LongValue();
                consoleRun = new ConsoleRun(node, server.Id, epoch);
                if (!node.Connection.IsThirdParty) await RestoreSchemaBindingAsync(consoleRun);
            }
            catch
            {
                Render();
                throw;
            }
        }
        Render();
        switch (destination)
        {
            case "files":
                await ShowFilesAsync(node, server);
                break;
            case "configuration":
                await ShowServerSettingsAsync(node, server);
                break;
            case "addons":
                await ShowAddonsAsync(node, server, "plugins");
                break;
            case "resources":
                ShowResources(node, server);
                break;
        }
    }

    private ConsoleRun? ConsoleFor(Node node, Server server) =>
        consoleRun is { } run && run.Node == node && run.ServerId == server.Id ? run : null;

    private bool IsCurrentConsole(ConsoleRun run) =>
        !closed && consoleRun == run && active == run.Node && selectedServer?.Id == run.ServerId;

    private Grid? workspaceBody;

    private Grid ServerWorkspace(Node node, Server server)
    {
        var root = new Grid { Margin = new Thickness(16, 8, 16, 16), RowSpacing = 10 };
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition());
        var back = new Button { Content = new SymbolIcon(Symbol.Back), Style = Resource<Style>("SubtleButtonStyle") };
        AutomationProperties.SetName(back, "返回服务器列表");
        ToolTipService.SetToolTip(back, "返回服务器列表");
        back.Click += (_, _) => { LeaveServer(); Render(); };
        var title = Text(server.Name, "SubtitleTextBlockStyle");
        title.TextWrapping = TextWrapping.NoWrap;
        title.TextTrimming = TextTrimming.CharacterEllipsis;
        title.VerticalAlignment = VerticalAlignment.Center;
        AutomationProperties.SetHeadingLevel(title, Microsoft.UI.Xaml.Automation.Peers.AutomationHeadingLevel.Level1);
        root.Children.Add(AdaptivePair(IconAndDetails(back, title), WorkspaceTabs(node, server), 760));
        if (IsServerSettingsTab(tab))
        {
            var links = Actions();
            foreach (var (key, name) in new[] { ("configuration", "启动配置"), ("files", "文件"),
                         ("addons", "插件与模组") })
                links.Children.Add(Button(name, () => RunAsync(() => ChangeTabAsync(node, server, key)), accent: key == tab));
            Grid.SetRow(links, 1);
            root.Children.Add(links);
        }
        workspaceBody = new Grid();
        Grid.SetRow(workspaceBody, 2);
        root.Children.Add(workspaceBody);
        if (tab == "overview")
            SetWorkspace(Card(Section("运行状态", Actions(ServerState(server), Secondary(ServerDetail(server))),
                ServerCommands(node, server))), Card(Section("实例信息",
                CompactStack(Secondary("所属连接"), Text(node.Connection.Name)), CompactStack(Secondary("实例名称"), Text(server.Name)))));
        if (tab is "console" or "console-panel")
            workspaceBody.Children.Add(ConsoleFor(node, server) is { } run
                ? tab == "console" ? ConsolePanel(run, server) : ConsolePluginPanel(run)
                : Card(Section("控制台尚未打开", Button("连接控制台",
                    () => RunAsync(() => ChangeTabAsync(node, server, tab)), accent: true))));
        return root;
    }

    private static bool IsServerSettingsTab(string destination) =>
        destination is "files" or "configuration" or "addons";

    private CommandBar ServerCommands(Node node, Server server)
    {
        var stopped = server.Status == 0;
        var running = server.Status == 2;
        var commands = new CommandBar
        {
            Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
            DefaultLabelPosition = CommandBarDefaultLabelPosition.Right,
            HorizontalAlignment = HorizontalAlignment.Left,
            VerticalContentAlignment = VerticalAlignment.Center,
            Padding = new Thickness(0, 0, 6, 0),
        };
        AppBarButton Command(string label, Symbol icon, Func<Task> action, bool enabled = true)
        {
            var button = new AppBarButton { Label = label, Icon = new SymbolIcon(icon), IsEnabled = enabled };
            button.Click += async (_, _) => await RunAsync(action);
            return button;
        }
        bool Supports(string action) => !node.Connection.IsThirdParty || server.Powers.Contains(action);
        var lifecycle = stopped ? "start" : "stop";
        if (Supports(lifecycle)) commands.PrimaryCommands.Add(Command(stopped ? "启动" : "停止", stopped ? Symbol.Play : Symbol.Stop,
            () => ServerActionAsync(node, server, lifecycle), stopped || running));
        if (Supports("restart")) commands.PrimaryCommands.Add(Command("重启", Symbol.Sync, () => ServerActionAsync(node, server, "restart"), running));
        if (!node.Connection.IsThirdParty) commands.PrimaryCommands.Add(Command("备份", Symbol.Save,
            () => ServerActionAsync(node, server, "backup"), running));
        commands.PrimaryCommands.Add(Command("刷新状态", Symbol.Refresh, async () =>
        {
            await RefreshAsync(node);
            if (selectedServer is { } refreshed)
                await ChangeTabAsync(node, refreshed, tab);
            else
                Render();
        }));
        if (Supports("kill")) commands.SecondaryCommands.Add(Command("强制停止", Symbol.Stop, () => ServerActionAsync(node, server, "forceExit"), !stopped));
        if (!node.Connection.IsThirdParty) commands.SecondaryCommands.Add(Command("删除服务器", Symbol.Delete, () => DeleteServerAsync(node, server), stopped));
        return commands;
    }

    private Grid WorkspaceTabs(Node node, Server server)
    {
        var selector = new SelectorBar { Padding = new Thickness(0), Visibility = Visibility.Collapsed };
        AutomationProperties.SetName(selector, "服务器工作区");
        var compact = new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch };
        AutomationProperties.SetName(compact, "工作区选项");
        (string Key, string Label)[] destinations = node.Connection.IsThirdParty
            ? [("overview", "概览"), ("console", "命令行")]
            : [("overview", "概览"), ("console-panel", "Schema"), ("console", "命令行"), ("resources", "资源中心"), ("configuration", "设置")];
        foreach (var (key, label) in destinations)
        {
            var item = new SelectorBarItem { Text = label, Tag = key };
            var option = new ComboBoxItem { Content = label, Tag = key };
            selector.Items.Add(item);
            compact.Items.Add(option);
            if (key == tab || key == "configuration" && IsServerSettingsTab(tab))
            {
                selector.SelectedItem = item;
                compact.SelectedItem = option;
            }
        }
        Task SelectAsync(string? destination) => destination is null || destination == tab
            ? Task.CompletedTask : RunAsync(() => ChangeTabAsync(node, server, destination));
        selector.SelectionChanged += async (_, _) => await SelectAsync(selector.SelectedItem?.Tag as string);
        compact.SelectionChanged += async (_, _) => await SelectAsync((compact.SelectedItem as ComboBoxItem)?.Tag as string);
        var tabs = new Grid { MinWidth = 165 };
        tabs.Children.Add(selector);
        tabs.Children.Add(compact);
        void Update(double width)
        {
            var narrow = width < 590;
            selector.Visibility = narrow ? Visibility.Collapsed : Visibility.Visible;
            compact.Visibility = narrow ? Visibility.Visible : Visibility.Collapsed;
        }
        void OnHostSizeChanged(object sender, SizeChangedEventArgs args) => Update(args.NewSize.Width);
        tabs.Loaded += (_, _) => { Update(PageHost.ActualWidth); PageHost.SizeChanged += OnHostSizeChanged; };
        tabs.Unloaded += (_, _) => PageHost.SizeChanged -= OnHostSizeChanged;
        return tabs;
    }

    private async Task ServerActionAsync(Node node, Server server, string action)
    {
        var label = action switch { "start" => "启动", "stop" => "停止", "restart" => "重启",
            "backup" => "备份", "forceExit" => "强制停止", _ => throw new InvalidOperationException() };
        if (action is "stop" or "restart" or "forceExit")
        {
            var detail = $"{label} {server.Name}？";
            if (action == "forceExit")
                detail += "进程可能来不及保存数据。";
            if (!await ConfirmAsync(label + "服务器", Secondary(detail), label))
                return;
        }
        if (action == "start" && !node.Connection.IsThirdParty)
        {
            SelectNode(node);
            if (selectedServer?.Id != server.Id) LeaveServer();
            selectedServer = server;
            if (page != "instances") Navigate("instances");
            await ChangeTabAsync(node, server, "console");
            if (consoleRun is { } starting)
            {
                for (var i = 0; i < 20 && !starting.Connected && IsCurrentConsole(starting); i++)
                {
                    await PollConsoleAsync();
                    if (!starting.Connected) await Task.Delay(100);
                }
                if (!IsCurrentConsole(starting)) return;
            }
        }
        var reply = await CallAsync(node, "action", new { id = server.Id, action });
        Notice(reply.StringValue($"{label}指令已发送。"));
        if (action == "backup")
            return;
        await RefreshAsync(node);
        if (selectedServer is { } refreshed)
        {
            Render();
            if (tab == "files")
                await ShowFilesAsync(node, refreshed);
            else if (tab == "configuration")
                await ShowServerSettingsAsync(node, refreshed);
            else if (tab == "addons")
                await ShowAddonsAsync(node, refreshed, "plugins");
            else if (tab == "resources")
                ShowResources(node, refreshed);
        }
        else
            Render();
    }

    private async Task DeleteServerAsync(Node node, Server server)
    {
        var files = new CheckBox { Content = "同时删除服务器文件" };
        if (!await ConfirmAsync("删除服务器", Stack(
            Secondary($"删除 {node.Connection.Name} 上的 {server.Name}（#{server.Id}）？此操作无法撤销。"), files), "删除"))
            return;
        var reply = await CallAsync(node, "deleteInstance", new { id = server.Id, deleteFiles = files.IsChecked == true });
        LeaveServer();
        await RefreshAsync(node);
        Render();
        Notice(reply.StringValue("已删除服务器。"));
    }

    private Border ConsolePanel(ConsoleRun run, Server server)
    {
        var panel = new Grid { RowSpacing = 10 };
        panel.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        panel.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        panel.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var search = new TextBox { PlaceholderText = "筛选输出", Text = run.Filter, Width = 146 };
        AutomationProperties.SetName(search, "筛选控制台日志");
        var findLogs = new KeyboardAccelerator { Key = VirtualKey.F, Modifiers = VirtualKeyModifiers.Control, ScopeOwner = panel };
        findLogs.Invoked += (_, args) => args.Handled = search.Focus(FocusState.Programmatic);
        panel.KeyboardAccelerators.Add(findLogs);
        var follow = new Microsoft.UI.Xaml.Controls.Primitives.ToggleButton
        {
            Content = "跟随输出",
            IsChecked = run.Follow,
        };
        var copy = Button("复制日志", () =>
        {
            if (!IsCurrentConsole(run) || consoleOutput is null || consoleOutput.Text.Length == 0)
                return;
            var package = new global::Windows.ApplicationModel.DataTransfer.DataPackage();
            package.SetText(consoleOutput.Text);
            global::Windows.ApplicationModel.DataTransfer.Clipboard.SetContent(package);
            Notice("已复制当前日志。");
        });
        var clear = Button("清空", () =>
        {
            if (!IsCurrentConsole(run))
                return;
            run.Lines.Clear();
            run.SelectionStart = run.SelectionLength = 0;
            UpdateLog(run);
        });
        ToolTipService.SetToolTip(clear, "清除当前显示的日志");
        clear.KeyboardAccelerators.Add(new KeyboardAccelerator
        {
            Key = VirtualKey.L,
            Modifiers = VirtualKeyModifiers.Control,
            ScopeOwner = panel,
        });
        consoleEula = Button("查看 EULA", () => RunAsync(() => ReviewEulaAsync(run, server)));
        consoleEula.Visibility = run.EulaRequired && !run.EulaAcknowledged ? Visibility.Visible : Visibility.Collapsed;
        consoleStatus = Secondary(ConsoleConnectionStatus(run));
        var heading = Section("实时输出", consoleStatus);
        heading.Spacing = 2;
        var outputTitle = heading.Children[0];
        var toolbar = Actions(search, follow, copy, clear, consoleEula);
        if (run.Node.Connection.IsThirdParty)
        {
            toolbar.Children.Add(Button("重连", () => RunAsync(async () =>
            {
                StopConsole();
                await ChangeTabAsync(run.Node, server, "console");
            })));
        }
        panel.Children.Add(AdaptivePair(heading, toolbar, 690));
        // 只读日志使用可选择的 TextBlock + ScrollViewer：TextBox 在大段日志下每次重排/选择开销很高，
        // 且未聚焦时 Select(end) 不会把视口滚动到最新行，导致“跟随输出”实际锁定失败、输入命令卡顿。
        consoleOutput = new TextBlock
        {
            TextWrapping = TextWrapping.Wrap,
            FontFamily = new FontFamily("Cascadia Mono, Consolas"),
            FontSize = 14,
            IsTextSelectionEnabled = true,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            Visibility = Visibility.Collapsed,
        };
        consolePlaceholder = new TextBlock
        {
            Text = "等待日志输出…",
            TextWrapping = TextWrapping.Wrap,
            Style = Resource<Style>("RolithaxSecondaryTextStyle"),
        };
        var outputGrid = new Grid();
        outputGrid.Children.Add(consoleOutput);
        outputGrid.Children.Add(consolePlaceholder);
        consoleOutputScroll = new ScrollViewer
        {
            Content = outputGrid,
            HorizontalScrollMode = ScrollMode.Disabled,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollMode = ScrollMode.Enabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            Padding = new Thickness(14),
        };
        AutomationProperties.SetName(consoleOutputScroll, "控制台日志");
        var scroll = consoleOutputScroll;
        scroll.ViewChanged += (_, _) =>
        {
            // 始终记录当前视口位置：跟随状态下锁定在底部，用户取消跟随后从当前位置继续锁定。
            run.ScrollOffset = scroll.VerticalOffset;
        };
        scroll.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, args) =>
        {
            // 用户在跟随状态下向上翻看历史：自动解除跟随并停在其停下的位置，而不是下一批日志把它拉回底部。
            if (run.Follow && args.GetCurrentPoint(scroll).Properties.MouseWheelDelta < 0 && scroll.ScrollableHeight > 0)
            {
                run.Follow = false;
                follow.IsChecked = false;
            }
        }), true);
        scroll.SizeChanged += (_, _) =>
        {
            if (run.Follow)
                scroll.ChangeView(null, scroll.ScrollableHeight, null, true);
        };
        var outputSurface = new Border
        {
            Style = Resource<Style>("RolithaxWorkspaceSurfaceStyle"),
            Child = scroll,
            VerticalAlignment = VerticalAlignment.Stretch,
        };
        Grid.SetRow(outputSurface, 1);
        panel.Children.Add(outputSurface);
        search.TextChanged += (_, _) => { run.Filter = search.Text; UpdateLog(run); };
        follow.Checked += (_, _) => { run.Follow = true; UpdateLog(run); };
        follow.Unchecked += (_, _) => run.Follow = false;
        var input = new TextBox
        {
            PlaceholderText = "›  输入控制台指令",
            MaxLength = 8192,
            Text = run.Draft,
            FontFamily = new FontFamily("Cascadia Mono, Consolas"),
        };
        AutomationProperties.SetName(input, "服务器控制台指令");
        input.TextChanged += (_, _) => run.Draft = input.Text;
        async Task Send()
        {
            var command = input.Text.Trim();
            if (tab != "console" || command.Length == 0 || !run.Connected || !IsCurrentConsole(run))
                return;
            await RunAsync(async () =>
            {
                await CallAsync(run.Node, "consoleSend", run.Epoch == 0
                    ? (object)new { command }
                    : new { id = run.ServerId, streamEpoch = run.Epoch, command });
                if (run.CommandHistory.Count == 0 || run.CommandHistory[^1] != command)
                {
                    run.CommandHistory.Add(command);
                    if (run.CommandHistory.Count > 100)
                        run.CommandHistory.RemoveAt(0);
                }
                run.HistoryIndex = run.CommandHistory.Count;
                input.Text = "";
            });
            input.Focus(FocusState.Programmatic);
        }
        consoleSend = Button("发送", Send, accent: true);
        consoleSend.IsEnabled = run.Connected;
        input.KeyDown += async (_, args) =>
        {
            switch (args.Key)
            {
                case VirtualKey.Enter:
                    args.Handled = true;
                    await Send();
                    break;
                case VirtualKey.Up:
                case VirtualKey.Down:
                    if (run.CommandHistory.Count == 0)
                        return;
                    run.HistoryIndex = Math.Clamp(run.HistoryIndex + (args.Key == VirtualKey.Up ? -1 : 1), 0, run.CommandHistory.Count);
                    input.Text = run.HistoryIndex == run.CommandHistory.Count ? "" : run.CommandHistory[run.HistoryIndex];
                    input.SelectionStart = input.Text.Length;
                    args.Handled = true;
                    break;
            }
        };
        var row = new Grid { ColumnSpacing = 8 };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.Children.Add(input);
        consoleSend.Margin = new Thickness(0);
        consoleSend.VerticalAlignment = VerticalAlignment.Stretch;
        Grid.SetColumn(consoleSend, 1);
        row.Children.Add(consoleSend);
        Grid.SetRow(row, 2);
        panel.Children.Add(row);
        UpdateLog(run);
        var card = Card(panel);
        card.SizeChanged += (_, args) =>
        {
            var condensed = args.NewSize.Height < 360;
            card.Padding = new Thickness(condensed ? 10 : 16);
            panel.RowSpacing = condensed ? 6 : 10;
            outputTitle.Visibility = condensed ? Visibility.Collapsed : Visibility.Visible;
        };
        return card;
    }

    private void UpdateLog(ConsoleRun run)
    {
        if (consoleOutput is null || consoleOutputScroll is null || !IsCurrentConsole(run))
            return;
        var emptyText = run.Filter.Length == 0 ? "等待日志输出…" : "没有匹配的日志";
        var text = string.Join(Environment.NewLine, run.Lines.Where(line =>
            run.Filter.Length == 0 || line.Contains(run.Filter, StringComparison.OrdinalIgnoreCase)));
        if (consoleOutput.Text != text)
            consoleOutput.Text = text;
        consoleOutput.Visibility = text.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
        if (consolePlaceholder is { } placeholder)
        {
            placeholder.Text = emptyText;
            placeholder.Visibility = text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        }
        if (run.Follow)
        {
            // 先让新文本完成布局，再滚动到 ScrollableHeight；仅调用 Select/选择末尾不会滚动未聚焦的日志控件。
            consoleOutputScroll.UpdateLayout();
            consoleOutputScroll.ChangeView(null, consoleOutputScroll.ScrollableHeight, null, true);
            DispatcherQueue.TryEnqueue(() =>
            {
                if (IsCurrentConsole(run) && run.Follow && consoleOutputScroll is { } current)
                    current.ChangeView(null, current.ScrollableHeight, null, true);
            });
        }
        else
        {
            // 锁定查看历史时，追加新日志不能让视口跳回顶部/底部；恢复到用户停下时的滚动位置。
            consoleOutputScroll.UpdateLayout();
            consoleOutputScroll.ChangeView(null, Math.Min(run.ScrollOffset, consoleOutputScroll.ScrollableHeight), null, true);
        }
    }

    private async Task ReviewEulaAsync(ConsoleRun run, Server server)
    {
        if (!IsCurrentConsole(run) || !run.EulaRequired || run.EulaAcknowledged || server.Id != run.ServerId) return;
        if (!await ConfirmAsync("同意 Minecraft EULA",
            Stack(Secondary($"启动 {server.Name} 前需要接受 Minecraft 最终用户许可协议。"),
                new HyperlinkButton { Content = "阅读 Minecraft EULA", NavigateUri = new Uri("https://aka.ms/MinecraftEULA") }),
            "同意并启动") || !IsCurrentConsole(run)) return;
        await CallAsync(run.Node, "action", new { id = server.Id, action = "agreeEula?true" });
        run.EulaAcknowledged = true;
        if (!IsCurrentConsole(run)) return;
        RefreshConsoleStatus(run);
        await RefreshAsync(run.Node);
        if (!IsCurrentConsole(run) || selectedServer is not { } current) return;
        if (current.Status == 0)
            await ServerActionAsync(run.Node, current, "start");
        else
            Notice($"已同意 Minecraft EULA。当前状态为{current.StatusText}。");
    }

    private static string ConsoleConnectionStatus(ConsoleRun run) =>
        run.EulaRequired && !run.EulaAcknowledged ? "启动已暂停，请查看 Minecraft EULA。" :
        run.ConnectionError.Length > 0 ? run.ConnectionError :
        run.Connected ? "控制台已连接" : "等待控制台连接…";

    private async Task PollConsoleAsync()
    {
        if (consoleRun is not { Polling: false } run || !IsCurrentConsole(run))
            return;
        run.Polling = true;
        try
        {
            var result = await CallAsync(run.Node, "consolePoll", run.Epoch == 0
                ? (object)new { afterSequence = run.LastSequence }
                : new { id = run.ServerId, streamEpoch = run.Epoch, afterSequence = run.LastSequence,
                    afterPanelRevision = run.Panel?.Revision ?? -1, limit = 128 });
            if (!IsCurrentConsole(run))
                return;
            var wasConnected = run.Connected;
            run.Connected = result.Flag("connected");
            run.ConnectionError = result.Field("error").StringValue();
            run.EulaRequired = result.Flag("eulaRequired");
            var lines = result.Field("lines").Items();
            if (result.Field("firstAvailableSequence").LongValue() > run.LastSequence + 1)
                run.Lines.Add("［部分日志已超出缓冲区］");
            foreach (var line in lines)
            {
                var sequence = line.Field("sequence").LongValue();
                if (sequence <= run.LastSequence)
                    continue;
                run.LastSequence = sequence;
                run.Lines.Add(line.Field("line").StringValue());
            }
            if (run.Lines.Count > 500)
                run.Lines.RemoveRange(0, run.Lines.Count - 500);
            if (lines.Length > 0)
                UpdateLog(run);
            ApplyConsolePanel(run, result.Field("panel"));
            // ApplyConsolePanel 已在快照变化时刷新绑定；只有连接状态变化才需要再刷新一次按钮可用态。
            RefreshConsoleStatus(run, refreshPanel: wasConnected != run.Connected);
        }
        catch (Exception)
        {
            if (!IsCurrentConsole(run))
                return;
            run.Connected = false;
            run.ConnectionError = "控制台连接暂不可用，正在重试。";
            RefreshConsoleStatus(run);
        }
        finally
        {
            run.Polling = false;
        }
    }

    private void RefreshConsoleStatus(ConsoleRun run, bool refreshPanel = true)
    {
        if (consoleStatus is { } status)
            status.Text = ConsoleConnectionStatus(run);
        if (consoleSend is { } send)
            send.IsEnabled = run.Connected;
        if (consoleEula is { } eula)
            eula.Visibility = run.EulaRequired && !run.EulaAcknowledged ? Visibility.Visible : Visibility.Collapsed;
        if (refreshPanel) consolePluginView?.Refresh();
    }

    private async Task PollAsync()
    {
        if (polling || busy || closed || active is not { } node)
            return;
        polling = true;
        try
        {
            if (page == "overview" && monitorText is { } monitor)
            {
                if (!node.MonitorStarted)
                {
                    await CallAsync(node, "monitorStart");
                    node.MonitorStarted = true;
                }
                var result = await CallAsync(node, "monitorPoll");
                if (!closed && active == node && monitorText == monitor)
                    UpdateNodeMonitor(result);
            }
            await PollCreationAsync(node);
            await PollResourcesAsync(node);
        }
        catch (Exception)
        {
            if (!closed && active == node && monitorText is not null)
                ResetNodeMonitor("宿主机监控暂不可用。");
        }
        finally
        {
            polling = false;
        }
    }

    private void SetWorkspace(params UIElement[] elements)
    {
        if (workspaceBody is null)
            return;
        var body = Stack(elements);
        body.Spacing = 12;
        workspaceBody.Children.Clear();
        workspaceBody.Children.Add(new ScrollViewer { Content = body });
    }
}
