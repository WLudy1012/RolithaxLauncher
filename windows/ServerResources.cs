using System.Net;
using System.Text.Json;
using System.Text.RegularExpressions;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;

namespace Rolithax.Windows;

public sealed partial class MainWindow
{
    private sealed record ResourceQuery(string Query, string Type, string GameVersion, string Loader, string ProviderId);

    private sealed class CartItem
    {
        public string ProjectId { get; init; } = "";
        public string ProviderId { get; init; } = "modrinth";
        public string Type { get; init; } = "mod";
        public string Title { get; init; } = "";
        public string Summary { get; init; } = "";
        public string Author { get; init; } = "";
        public string Slug { get; init; } = "";
        public string IconUrl { get; init; } = "";
        public bool ServerCompatible { get; init; } = true;
    }

    private sealed class ResourceState
    {
        public ResourceQuery? Search { get; set; }
        public ResourceQuery? ResultsQuery { get; set; }
        public JsonElement? NextOffsets { get; set; }
        public string[] Unavailable { get; set; } = [];
        public bool Searched { get; set; }
        public bool ShowCart { get; set; }
        public double SearchOffset { get; set; }
        public JsonElement[] Projects { get; set; } = [];
        public JsonElement? Detail { get; set; }
        public bool DetailLoading { get; set; }
        public string? DetailError { get; set; }
        public long DetailRevision { get; set; }
        public List<CartItem> Cart { get; set; } = [];
        public JsonElement? Resolution { get; set; }
        public string? ResolutionSignature { get; set; }
        public bool Resolving { get; set; }
        public bool Installing { get; set; }
        public string? ResolveError { get; set; }
        public JsonElement Task { get; set; }
        public long NextPoll { get; set; }
        public long TaskRevision { get; set; }
        public static bool Finished(JsonElement task) =>
            task.Field("status").StringValue() is "completed" or "failed" or "cancelled";
    }

    private Action<JsonElement>? resourceTaskView;

    private void ShowResources(Node node, Server server)
    {
        if (!node.Resources.TryGetValue(server.Id, out var state))
            node.Resources[server.Id] = state = new ResourceState();
        if (state.Search is null)
        {
            var target = ResourceTarget.FromCore(server.Core);
            state.Search = new ResourceQuery("", target.Type, target.GameVersion, target.Loader, "all");
        }
        var taskPanel = new StackPanel { Spacing = 8, Visibility = Visibility.Collapsed };
        resourceTaskView = task =>
        {
            taskPanel.Children.Clear();
            var id = task.Field("id").StringValue();
            taskPanel.Visibility = id.Length == 0 ? Visibility.Collapsed : Visibility.Visible;
            if (id.Length == 0)
                return;
            var status = task.Field("status").StringValue() switch
            {
                "queued" => "等待安装",
                "running" => "安装中",
                "completed" => "安装完成",
                "failed" => "安装失败",
                "cancelled" => "已取消",
                _ => "等待安装状态",
            };
            var files = task.Field("installedFiles").Items();
            var cancel = Button("取消安装", () => RunAsync(async () =>
            {
                if (!await ConfirmAsync("取消安装", Secondary($"取消 {server.Name} 上的当前资源安装？"), "取消安装", "返回"))
                    return;
                await CallAsync(node, "resourceCancel", new { taskId = id });
                await UpdateResourceTaskAsync(node, server, state, id);
            }));
            cancel.IsEnabled = !ResourceState.Finished(task);
            var detail = Stack(Text(status, "BodyStrongTextBlockStyle"), Secondary(task.Field("message").StringValue()));
            if (!ResourceState.Finished(task))
            {
                detail.Children.Add(new ProgressBar { Minimum = 0, Maximum = 100, Value = Math.Clamp(task.Field("progress").LongValue(), 0, 100) });
                detail.Children.Add(Actions(Button("刷新进度", () => RunAsync(() => UpdateResourceTaskAsync(node, server, state, id))), cancel));
            }
            if (files.Length > 0)
                detail.Children.Add(Secondary("已安装文件  " + string.Join("、", files.Select(file => file.StringValue()))));
            if (task.Field("status").StringValue() == "completed")
            {
                detail.Children.Add(Secondary("启动或重启服务器后，打开控制台检查插件加载日志。"));
                detail.Children.Add(Actions(
                    Button("前往概览", () => RunAsync(async () =>
                    {
                        await RefreshAsync(node);
                        if (selectedServer is { } current && IsResourceViewActive(node, server))
                            await ChangeTabAsync(node, current, "overview");
                    })),
                    Button("打开 Schema", () => RunAsync(() => ChangeTabAsync(node, server, "console-panel")))));
            }
            taskPanel.Children.Add(Card(Section("安装任务", detail)));
        };

        if (workspaceBody is null) return;
        var cart = new ContentControl { HorizontalContentAlignment = HorizontalAlignment.Stretch };
        void UpdateCart() => cart.Content = ResourceCartPanel(node, server, state);
        UpdateCart();
        UIElement browse;
        if (state.Detail is not null)
            browse = ResourceDetailCard(node, server, state);
        else
        {
            var results = ResourceResultsView(node, server, state);
            var stale = Secondary("筛选条件已改变，请重新搜索。");
            void RefreshFilters()
            {
                var changed = state.ResultsQuery is { } previous && state.Search != previous;
                results.Visibility = changed ? Visibility.Collapsed : Visibility.Visible;
                stale.Visibility = changed ? Visibility.Visible : Visibility.Collapsed;
            }
            RefreshFilters();
            browse = Stack(ResourceSearchCard(node, server, state, UpdateCart, RefreshFilters), stale, results);
        }
        var main = new ScrollViewer { Content = browse, Padding = new Thickness(0, 0, 8, 8) };
        if (state.Detail is null)
        {
            var offset = state.SearchOffset;
            main.Loaded += (_, _) =>
            {
                if (offset > 0) main.ChangeView(null, offset, null, true);
            };
            main.ViewChanged += (_, _) =>
            {
                if (main.IsLoaded && main.ViewportHeight > 0) state.SearchOffset = main.VerticalOffset;
            };
        }
        var side = new ScrollViewer { Content = Stack(taskPanel, cart), Padding = new Thickness(0, 0, 8, 8) };
        var layout = new Grid();
        layout.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        layout.RowDefinitions.Add(new RowDefinition());
        layout.ColumnDefinitions.Add(new ColumnDefinition());
        var sidebar = new ColumnDefinition();
        layout.ColumnDefinitions.Add(sidebar);
        var toggle = new SelectorBar();
        var find = new SelectorBarItem { Text = state.Detail is null ? "查找资源" : "项目详情" };
        var queue = new SelectorBarItem { Text = $"安装清单 ({state.Cart.Count})" };
        toggle.Items.Add(find);
        toggle.Items.Add(queue);
        toggle.SelectedItem = state.ShowCart ? queue : find;
        AutomationProperties.SetName(toggle, "资源中心");
        Grid.SetRow(main, 1);
        Grid.SetRow(side, 1);
        layout.Children.Add(toggle);
        layout.Children.Add(main);
        layout.Children.Add(side);
        void Arrange(double width)
        {
            var narrow = width < 880;
            sidebar.Width = new GridLength(narrow ? 0 : 340);
            layout.ColumnSpacing = narrow ? 0 : 16;
            toggle.Visibility = narrow ? Visibility.Visible : Visibility.Collapsed;
            Grid.SetColumn(side, narrow ? 0 : 1);
            main.Visibility = narrow && state.ShowCart ? Visibility.Collapsed : Visibility.Visible;
            side.Visibility = narrow && !state.ShowCart ? Visibility.Collapsed : Visibility.Visible;
        }
        toggle.SelectionChanged += (_, _) =>
        {
            state.ShowCart = toggle.SelectedItem == queue;
            Arrange(layout.ActualWidth);
        };
        Arrange(workspaceBody.ActualWidth);
        layout.SizeChanged += (_, e) => Arrange(e.NewSize.Width);
        workspaceBody.Children.Clear();
        workspaceBody.Children.Add(layout);
        resourceTaskView(state.Task);
    }

    private UIElement ResourceSearchCard(Node node, Server server, ResourceState state, Action updateCart, Action refreshFilters)
    {
        var criteria = state.Search ?? throw new InvalidOperationException("资源筛选状态缺失");
        var search = new TextBox
        {
            PlaceholderText = "输入名称搜索，留空浏览兼容资源",
            Text = criteria.Query,
        };
        AutomationProperties.SetName(search, "搜索资源");
        var type = Choices(["模组", "插件", "整合包", "数据包"], criteria.Type switch
        {
            "plugin" => "插件",
            "modpack" => "整合包",
            "datapack" => "数据包",
            _ => "模组",
        });
        type.Header = "类型";
        AutomationProperties.SetName(type, "资源类型");
        var provider = Choices(["全部来源", "Modrinth", "CurseForge", "MCIM 国内镜像"], ResourceProviderOption(criteria.ProviderId));
        provider.Header = "来源";
        AutomationProperties.SetName(provider, "资源来源");
        var version = new TextBox { Header = "Minecraft 版本", PlaceholderText = "例如 1.21.1", Text = criteria.GameVersion };
        var loader = new TextBox { Header = "加载器", PlaceholderText = "例如 paper、fabric", Text = criteria.Loader };
        var filters = new Expander { HorizontalAlignment = HorizontalAlignment.Stretch };
        var warning = new InfoBar
        {
            Severity = InfoBarSeverity.Warning,
            IsClosable = false,
            IsOpen = false,
            Title = "目标信息不完整",
        };
        void RefreshWarning()
        {
            var versionText = version.Text.Trim();
            var loaderText = loader.Text.Trim();
            var needsLoader = type.SelectedIndex != 3;
            filters.Header = $"{type.SelectedItem}  ·  {provider.SelectedItem}  ·  Minecraft {versionText}  {loaderText}";
            warning.Message = ResourceTargetWarningMessage(server, versionText, needsLoader ? loaderText : "datapack");
            warning.IsOpen = versionText.Length == 0 || (needsLoader && loaderText.Length == 0);
        }
        void Sync()
        {
            var next = new ResourceQuery(
                search.Text.Trim(),
                type.SelectedIndex switch { 1 => "plugin", 2 => "modpack", 3 => "datapack", _ => "mod" },
                version.Text.Trim(),
                loader.Text.Trim().ToLowerInvariant(),
                ResourceProviderId(provider.SelectedIndex));
            if (next == state.Search) return;
            var targetChanged = next.GameVersion != state.Search?.GameVersion || next.Loader != state.Search?.Loader;
            UpdateResourceQuery(state, next);
            if (targetChanged) updateCart();
            refreshFilters();
            RefreshWarning();
        }
        search.TextChanged += (_, _) => Sync();
        version.TextChanged += (_, _) => Sync();
        loader.TextChanged += (_, _) => Sync();
        type.SelectionChanged += (_, _) => Sync();
        provider.SelectionChanged += (_, _) => Sync();
        RefreshWarning();

        var form = AdaptivePair(Stack(type, provider), Stack(version, loader), 390, equalColumns: true);
        var searchButton = Button("搜索资源", () => RunAsync(() => SearchResourcesAsync(node, server, state)), accent: true);
        search.KeyDown += async (_, e) =>
        {
            if (e.Key != global::Windows.System.VirtualKey.Enter) return;
            e.Handled = true;
            Sync();
            await RunAsync(() => SearchResourcesAsync(node, server, state));
        };
        var restoreButton = Button("恢复实例目标", () =>
        {
            var target = ResourceTarget.FromCore(server.Core);
            if (state.Search is { } current)
                UpdateResourceQuery(state, current with
                {
                    GameVersion = target.GameVersion, Loader = target.Loader, Type = target.Type,
                    ProviderId = current.ProviderId == "curseforge" && target.Type != "mod" ? "all" : current.ProviderId,
                });
            ShowResources(node, server);
            var incomplete = target.GameVersion.Length == 0 || target.Loader.Length == 0;
            Notice(incomplete ? "实例目标识别不完整，请手动填写缺失的版本或加载器。" : "已恢复实例目标。",
                incomplete ? InfoBarSeverity.Warning : InfoBarSeverity.Success);
        });
        filters.Content = Stack(form, restoreButton,
            Secondary("插件、数据包和整合包来自 Modrinth。模组还可选 CurseForge。网络较慢时可切换到 MCIM 国内镜像。"));
        filters.IsExpanded = warning.IsOpen;
        return Card(Stack(AdaptivePair(search, searchButton, 320), filters, warning));
    }

    private UIElement ResourceResultsView(Node node, Server server, ResourceState state)
    {
        var root = new StackPanel { Spacing = 8 };
        if (!state.Searched)
        {
            root.Children.Add(Secondary("按 Enter 搜索，留空可浏览兼容的服务端资源。"));
            return root;
        }
        var criteria = state.ResultsQuery ?? state.Search;
        var header = new StackPanel { Spacing = 2 };
        header.Children.Add(Text($"搜索结果（{state.Projects.Length}）", "BodyStrongTextBlockStyle"));
        if (criteria is not null)
        {
            header.Children.Add(Secondary(
                $"来源：{ResourceProviderScopeLabel(criteria.ProviderId)}  ·  Minecraft {criteria.GameVersion}  ·  加载器 {criteria.Loader}"));
        }
        root.Children.Add(header);
        if (state.Unavailable.Length > 0)
            root.Children.Add(Secondary($"{string.Join("、", state.Unavailable)} 暂时不可用，加载下一页时会重试。"));
        if (state.Projects.Length == 0 && state.NextOffsets is null)
        {
            root.Children.Add(Card(Secondary("没有找到匹配资源。请尝试更换关键词或来源，并核对目标 Minecraft 版本和加载器。")));
            return root;
        }
        foreach (var project in state.Projects)
        {
            var item = project;
            var title = item.Field("title").StringValue(item.Field("name").StringValue());
            if (title.Length == 0)
                title = "未命名资源";
            var providerId = item.Field("providerId").StringValue();
            var author = item.Field("author").StringValue();
            var summary = item.Field("description").StringValue(item.Field("summary").StringValue());
            var meta = new List<string> { ResourceProviderLabel(providerId) };
            if (author.Length > 0)
                meta.Add(author);
            if (item.Field("serverCompatible").ValueKind == JsonValueKind.False)
                meta.Add(string.Equals(providerId, "curseforge", StringComparison.OrdinalIgnoreCase)
                    ? "来源标记仅客户端（以文件标签为准）"
                    : "仅客户端 / 不支持服务端");
            var description = Secondary(summary.Length > 0 ? summary : "暂无简介");
            description.MaxLines = 2;
            description.TextTrimming = TextTrimming.CharacterEllipsis;
            var info = CompactStack(
                Text(title, "BodyStrongTextBlockStyle"),
                Secondary(string.Join("  ·  ", meta)),
                description);
            var detailButton = Button("查看详情", () => RunAsync(() => OpenResourceDetailAsync(node, server, state, item)));
            var selected = state.Cart.Any(c => SameResource(c.ProviderId, c.ProjectId, providerId, item.Field("id").StringValue()));
            var add = Button(selected ? "移出清单" : "加入清单", () => ToggleResourceCart(node, server, state, item), accent: !selected);
            add.IsEnabled = !ResourceLocked(state);
            AutomationProperties.SetName(add, $"{add.Content} {title}");
            var projectInfo = IconAndDetails(ResourceProjectIcon(item), info);
            root.Children.Add(Card(AdaptivePair(projectInfo, Actions(detailButton, add), 580)));
        }
        if (state.NextOffsets is not null)
        {
            var more = Button(state.Projects.Length == 0 ? "继续扫描兼容资源" : "加载更多资源",
                () => RunAsync(() => SearchResourcesAsync(node, server, state, append: true)));
            more.HorizontalAlignment = HorizontalAlignment.Center;
            root.Children.Add(more);
        }
        else root.Children.Add(Secondary($"已显示全部 {state.Projects.Length} 项资源。"));
        return root;
    }

    private static Grid ResourceProjectIcon(JsonElement project)
    {
        var icon = new Grid { Width = 44, Height = 44, CornerRadius = new CornerRadius(8), VerticalAlignment = VerticalAlignment.Top };
        var fallback = new SymbolIcon(Symbol.Library);
        icon.Children.Add(fallback);
        if (Uri.TryCreate(project.Field("iconUrl").StringValue(), UriKind.Absolute, out var uri) &&
            uri.Scheme == Uri.UriSchemeHttps && uri.IsDefaultPort && uri.UserInfo.Length == 0 &&
            uri.Host is "cdn.modrinth.com" or "media.forgecdn.net" or "mediafilez.forgecdn.net")
        {
            var image = new Image();
            image.ImageOpened += (_, _) => fallback.Visibility = Visibility.Collapsed;
            icon.Children.Add(image);
            image.Source = new BitmapImage { DecodePixelWidth = 96, UriSource = uri };
        }
        return icon;
    }

    private UIElement ResourceDetailCard(Node node, Server server, ResourceState state)
    {
        if (state.Detail is not { } item)
            return Card(Secondary("资源详情不可用，请返回搜索结果重试。"));
        var title = item.Field("title").StringValue(item.Field("name").StringValue("资源详情"));
        var providerId = item.Field("providerId").StringValue();
        var author = item.Field("author").StringValue();
        var summary = item.Field("summary").StringValue(item.Field("description").StringValue());
        var rawDescription = item.Field("description").StringValue();
        var description = CleanResourceDescription(rawDescription.Length > 0 ? rawDescription : summary);
        var loaders = item.Field("loaders").Items().Select(value => value.StringValue())
            .Where(value => value.Length > 0).ToArray();
        var gameVersions = item.Field("gameVersions").Items().Select(value => value.StringValue())
            .Where(value => value.Length > 0).ToArray();
        var downloads = item.Field("downloads").LongValue();
        var meta = new List<string>
        {
            ResourceTypeLabel(item.Field("type").StringValue("mod")),
            ResourceProviderLabel(providerId),
        };
        if (author.Length > 0)
            meta.Add(author);
        if (downloads > 0)
            meta.Add($"{downloads:N0} 次下载");
        if (item.Field("serverCompatible").ValueKind == JsonValueKind.False)
            meta.Add(string.Equals(providerId, "curseforge", StringComparison.OrdinalIgnoreCase)
                ? "来源标记仅客户端（以文件标签为准）"
                : "仅客户端 / 不支持服务端");
        var titleBlock = Text(title, "SubtitleTextBlockStyle");
        titleBlock.FontSize = 20;
        titleBlock.IsTextSelectionEnabled = true;
        var header = CompactStack(titleBlock, Secondary(string.Join("  ·  ", meta)));
        var criteria = state.Search;
        var versionText = criteria?.GameVersion ?? "";
        var loaderText = criteria?.Loader ?? "";
        var details = new StackPanel { Spacing = 8 };
        details.Children.Add(IconAndDetails(ResourceProjectIcon(item), header));
        details.Children.Add(Secondary(
            $"目标实例：{node.Connection.Name} / {server.Name}  ·  Minecraft {(versionText.Length > 0 ? versionText : "未填写")}  ·  加载器 {(loaderText.Length > 0 ? loaderText : "未填写")}"));
        if (loaders.Length > 0)
            details.Children.Add(Secondary("支持加载器：" + string.Join("、", loaders)));
        if (gameVersions.Length > 0)
            details.Children.Add(Secondary("支持版本：" + (gameVersions.Length <= 12
                ? string.Join("、", gameVersions)
                : string.Join("、", gameVersions.Take(12)) + $" 等 {gameVersions.Length} 个版本")));
        if (state.DetailLoading)
        {
            details.Children.Add(new ProgressBar { IsIndeterminate = true });
            details.Children.Add(Secondary("正在加载完整介绍…"));
        }
        if (state.DetailError is { Length: > 0 } detailError)
        {
            var retry = Button("重试", () => RunAsync(() => OpenResourceDetailAsync(node, server, state, item)));
            details.Children.Add(new InfoBar
            {
                Severity = InfoBarSeverity.Error,
                IsOpen = true,
                IsClosable = false,
                Title = "完整介绍加载失败",
                Message = detailError,
                ActionButton = retry,
            });
        }
        details.Children.Add(Text(state.DetailError is null ? "完整介绍" : "列表摘要", "BodyStrongTextBlockStyle"));
        var body = description.Length > 0 ? description
            : state.DetailLoading ? "正在加载完整介绍…"
            : state.DetailError is not null ? "完整介绍加载失败，当前仅显示列表摘要。"
            : "暂无详细介绍。";
        var descriptionBlock = Text(body, "BodyTextBlockStyle");
        descriptionBlock.IsTextSelectionEnabled = true;
        details.Children.Add(new Border
        {
            Style = Resource<Style>("RolithaxWorkspaceSurfaceStyle"),
            Padding = new Thickness(12),
            Child = descriptionBlock,
        });

        var inCart = state.Cart.Any(cartItem => SameResource(cartItem.ProviderId, cartItem.ProjectId, providerId, item.Field("id").StringValue()));
        var back = Button("返回搜索结果", () =>
        {
            state.Detail = null;
            state.DetailError = null;
            state.DetailLoading = false;
            state.DetailRevision++;
            ShowResources(node, server);
        });
        var toggle = Button(inCart ? "移出清单" : "加入安装清单", () => ToggleResourceCart(node, server, state), accent: !inCart);
        toggle.IsEnabled = !ResourceLocked(state);
        return Card(Stack(Actions(back, toggle), details));
    }

    private UIElement ResourceCartPanel(Node node, Server server, ResourceState state)
    {
        var criteria = state.Search;
        var version = criteria?.GameVersion ?? "";
        var loader = criteria?.Loader ?? "";
        var root = new StackPanel { Spacing = 8 };
        root.Children.Add(Section($"安装清单 · {state.Cart.Count}",
            Secondary($"{node.Connection.Name} / {server.Name}"),
            Secondary($"Minecraft {(version.Length > 0 ? version : "未填写")}  ·  {(loader.Length > 0 ? loader : "未填写")}")));
        var needsLoader = state.Cart.Any(cartItem => cartItem.Type != "datapack");
        if (version.Length == 0 || (needsLoader && loader.Length == 0))
            root.Children.Add(ResourceTargetWarning(server, version, loader));
        if (state.Cart.Count == 0)
        {
            root.Children.Add(Secondary("从搜索结果加入多个项目，一次解析版本和必需依赖。"));
            return Card(root);
        }
        else
        {
            foreach (var cartItem in state.Cart.ToArray())
            {
                var item = cartItem;
                var title = item.Title.Length > 0 ? item.Title : item.ProjectId;
                var meta = $"{ResourceTypeLabel(item.Type)}  ·  {ResourceProviderLabel(item.ProviderId)}";
                if (item.Author.Length > 0)
                    meta += $"  ·  {item.Author}";
                var info = CompactStack(Text(title, "BodyStrongTextBlockStyle"), Secondary(meta));
                var remove = Button("移除", () =>
                {
                    if (ResourceLocked(state))
                        return;
                    state.Cart.RemoveAll(candidate => SameResource(candidate.ProviderId, candidate.ProjectId, item.ProviderId, item.ProjectId));
                    InvalidateResourceResolution(state);
                    ShowResources(node, server);
                    Notice($"已将“{title}”移出安装清单（剩余 {state.Cart.Count} 项）。");
                });
                remove.IsEnabled = !ResourceLocked(state);
                root.Children.Add(AdaptivePair(info, remove, 240));
            }
        }

        var resolveButton = Button("自动解析", () => RunAsync(() => ResolveResourceCartAsync(node, server, state)),
            accent: state.Resolution is null && state.ResolveError is null);
        resolveButton.IsEnabled = !ResourceLocked(state) && version.Length > 0 && (!needsLoader || loader.Length > 0);
        root.Children.Add(Actions(resolveButton));

        if (state.Resolving)
        {
            root.Children.Add(new ProgressBar { IsIndeterminate = true });
            root.Children.Add(Secondary("正在自动解析兼容版本、必需依赖与冲突，请稍候…"));
        }
        if (state.ResolveError is { Length: > 0 } resolveError)
        {
            var retry = Button("重试自动解析", () => RunAsync(() => ResolveResourceCartAsync(node, server, state)));
            root.Children.Add(new InfoBar
            {
                Severity = InfoBarSeverity.Error,
                IsOpen = true,
                IsClosable = false,
                Title = "自动解析失败",
                Message = resolveError,
                ActionButton = retry,
            });
        }
        if (state.Resolution is { } resolution)
        {
            var entries = resolution.Field("entries").Items();
            var issues = resolution.Field("issues").Items();
            var blocked = ResolutionBlocked(resolution, issues);
            var stale = state.ResolutionSignature != ResourceTargetSignature(state);
            root.Children.Add(new Border { Style = Resource<Style>("SchemaDividerStyle") });
            root.Children.Add(Text("自动解析结果", "BodyStrongTextBlockStyle"));
            if (stale)
            {
                root.Children.Add(new InfoBar
                {
                    Severity = InfoBarSeverity.Warning,
                    IsOpen = true,
                    IsClosable = false,
                    Message = "目标版本、加载器或安装清单已变更，旧解析结果已失效，请重新自动解析。",
                });
            }
            if (entries.Length > 0)
            {
                var cartKeys = state.Cart.Select(cartItem => CartKey(cartItem.ProviderId, cartItem.ProjectId))
                    .ToHashSet(StringComparer.OrdinalIgnoreCase);
                var dependencies = 0;
                var entryPanel = new StackPanel { Spacing = 6 };
                foreach (var entry in entries)
                {
                    var entryProvider = entry.Field("providerId").StringValue();
                    var entryProjectId = entry.Field("projectId").StringValue();
                    var isDependency = !cartKeys.Contains(CartKey(entryProvider, entryProjectId));
                    if (isDependency)
                        dependencies++;
                    var name = entry.Field("projectName").StringValue(entryProjectId);
                    var number = entry.Field("versionNumber").StringValue();
                    var versionName = entry.Field("versionName").StringValue();
                    var versionLabel = number.Length > 0 ? number
                        : versionName.Length > 0 ? versionName : entry.Field("versionId").StringValue();
                    var tags = $"{ResourceTypeLabel(entry.Field("type").StringValue())}  ·  {ResourceProviderLabel(entryProvider)}"
                        + (isDependency ? "  ·  必需依赖" : "");
                    entryPanel.Children.Add(CompactStack(
                        Text($"{name}  —  {versionLabel}", "BodyStrongTextBlockStyle"),
                        Secondary(tags)));
                }
                root.Children.Add(entryPanel);
                if (dependencies > 0)
                    root.Children.Add(Secondary($"已自动补齐必需依赖 {dependencies} 项。"));
            }
            else if (!blocked)
            {
                root.Children.Add(Secondary("未解析出可安装的资源。请重新自动解析。"));
            }
            var notices = new StackPanel { Spacing = 6 };
            if (issues.Length > 0)
            {
                var issuePanel = new StackPanel { Spacing = 6 };
                foreach (var issue in issues)
                {
                    var severity = issue.Field("severity").StringValue();
                    var message = issue.Field("message").StringValue();
                    if (message.Length == 0)
                        continue;
                    if (severity == "INFO")
                    {
                        notices.Children.Add(Secondary(message));
                        continue;
                    }
                    issuePanel.Children.Add(new InfoBar
                    {
                        Severity = severity switch
                        {
                            "BLOCKING" => InfoBarSeverity.Error,
                            "WARNING" => InfoBarSeverity.Warning,
                            _ => InfoBarSeverity.Informational,
                        },
                        IsOpen = true,
                        IsClosable = false,
                        Title = severity switch
                        {
                            "BLOCKING" => "阻断",
                            "WARNING" => "警告",
                            _ => "提示",
                        },
                        Message = message,
                    });
                }
                root.Children.Add(issuePanel);
            }
            var canInstall = !blocked && entries.Length > 0 && !stale && !ResourceLocked(state);
            if (blocked)
                root.Children.Add(Secondary("存在阻断问题，已禁用安装。请根据上述原因调整安装清单或目标后重新自动解析。"));
            var confirmButton = Button("确认安装", () => RunAsync(() => ConfirmResolvedInstallAsync(node, server, state)), accent: true);
            confirmButton.IsEnabled = canInstall;
            root.Children.Add(Actions(confirmButton));
            if (notices.Children.Count > 0)
                root.Children.Add(new Expander { Header = "解析详情", Content = notices, HorizontalAlignment = HorizontalAlignment.Stretch });
        }
        return Card(root);
    }

    private async Task SearchResourcesAsync(Node node, Server server, ResourceState state, bool append = false)
    {
        if (state.Search is not { } criteria)
            return;
        if (append && (state.ResultsQuery != criteria || state.NextOffsets is null)) return;
        var needsLoader = criteria.Type != "datapack";
        if (criteria.GameVersion.Length == 0 || (needsLoader && criteria.Loader.Length == 0))
            throw new DaemonException("请先填写 Minecraft 版本和加载器，再搜索资源。");
        if (criteria.ProviderId == "curseforge" && criteria.Type != "mod")
            throw new DaemonException("CurseForge 仅提供模组搜索，请选择“全部来源”或“Modrinth”，或将类型切换为模组。");
        var reply = await CallAsync(node, "resourceSearchPage", new
        {
            offsets = append ? state.NextOffsets : null,
            query = criteria.Query,
            type = criteria.Type,
            gameVersion = criteria.GameVersion,
            loader = criteria.Loader,
            providerId = criteria.ProviderId,
            serverOnly = true,
        });
        if (criteria != state.Search) return;
        var next = reply.Field("nextOffsets");
        if (next.ValueKind != JsonValueKind.Object || reply.Field("projects").ValueKind != JsonValueKind.Array)
            throw new DaemonException("资源分页响应无效，请重试。");
        state.NextOffsets = next.EnumerateObject().Any() ? next : null;
        state.Unavailable = reply.Field("unavailable").Items().Select(p => ResourceProviderLabel(p.StringValue())).ToArray();
        state.ResultsQuery = criteria;
        if (!append) state.SearchOffset = 0;
        var projects = reply.Field("projects").Items();
        state.Projects = append ? state.Projects.Concat(projects)
            .DistinctBy(p => CartKey(p.Field("providerId").StringValue(), p.Field("id").StringValue()))
            .DistinctBy(p => p.Field("mergeKey").StringValue()).ToArray() : projects;
        state.Searched = true;
        state.Detail = null;
        state.DetailError = null;
        state.DetailLoading = false;
        state.DetailRevision++;
        if (IsResourceViewActive(node, server))
            ShowResources(node, server);
    }

    private async Task OpenResourceDetailAsync(Node node, Server server, ResourceState state, JsonElement project)
    {
        var projectId = project.Field("id").StringValue();
        var providerId = project.Field("providerId").StringValue();
        if (projectId.Length == 0 || providerId.Length == 0)
            throw new DaemonException("资源缺少项目 ID 或来源，无法加载详情。");
        var revision = ++state.DetailRevision;
        state.Detail = project;
        state.DetailLoading = true;
        state.DetailError = null;
        if (IsResourceViewActive(node, server))
            ShowResources(node, server);
        try
        {
            var type = project.Field("type").StringValue("mod");
            var detail = await CallAsync(node, "resourceDetail", new
            {
                projectId,
                providerId,
                type,
                typeHint = type,
                title = project.Field("title").StringValue(project.Field("name").StringValue(projectId)),
                name = project.Field("name").StringValue(project.Field("title").StringValue(projectId)),
                summary = project.Field("summary").StringValue(project.Field("description").StringValue()),
                description = project.Field("description").StringValue(),
                author = project.Field("author").StringValue(),
                slug = project.Field("slug").StringValue(),
                iconUrl = project.Field("iconUrl").StringValue(),
                downloads = project.Field("downloads").LongValue(),
                updatedAt = project.Field("updatedAt").StringValue(),
                loaders = project.Field("loaders").Items().Select(value => value.StringValue()).Where(value => value.Length > 0).ToArray(),
                gameVersions = project.Field("gameVersions").Items().Select(value => value.StringValue()).Where(value => value.Length > 0).ToArray(),
                serverCompatible = project.Field("serverCompatible").ValueKind != JsonValueKind.False,
                clientCompatible = project.Field("clientCompatible").ValueKind != JsonValueKind.False,
            });
            if (revision != state.DetailRevision)
                return;
            state.Detail = detail;
            state.DetailLoading = false;
            state.DetailError = null;
        }
        catch (Exception error)
        {
            if (revision == state.DetailRevision)
            {
                state.DetailLoading = false;
                state.DetailError = error is DaemonException ? error.Message : "完整介绍加载失败，请检查网络后重试。";
            }
            if (IsResourceViewActive(node, server))
                ShowResources(node, server);
            throw;
        }
        if (IsResourceViewActive(node, server))
            ShowResources(node, server);
    }

    private void ToggleResourceCart(Node node, Server server, ResourceState state, JsonElement? result = null)
    {
        if (ResourceLocked(state))
        {
            Notice("请等待当前解析或安装任务完成后再修改安装清单。", InfoBarSeverity.Warning);
            return;
        }
        if ((result ?? state.Detail) is not { } project)
            return;
        var projectId = project.Field("id").StringValue();
        var providerId = project.Field("providerId").StringValue("modrinth");
        if (projectId.Length == 0)
            return;
        var title = project.Field("title").StringValue(project.Field("name").StringValue(projectId));
        var existing = state.Cart.FindIndex(cartItem => SameResource(cartItem.ProviderId, cartItem.ProjectId, providerId, projectId));
        if (existing >= 0)
        {
            state.Cart.RemoveAt(existing);
            InvalidateResourceResolution(state);
            ShowResources(node, server);
            Notice($"已将“{title}”移出安装清单（剩余 {state.Cart.Count} 项）。");
            return;
        }
        state.Cart.Add(new CartItem
        {
            ProjectId = projectId,
            ProviderId = providerId.Length > 0 ? providerId : "modrinth",
            Type = project.Field("type").StringValue("mod"),
            Title = title,
            Summary = project.Field("summary").StringValue(project.Field("description").StringValue()),
            Author = project.Field("author").StringValue(),
            Slug = project.Field("slug").StringValue(),
            IconUrl = project.Field("iconUrl").StringValue(),
            ServerCompatible = project.Field("serverCompatible").ValueKind != JsonValueKind.False,
        });
        InvalidateResourceResolution(state);
        ShowResources(node, server);
        Notice($"已将“{title}”加入安装清单（共 {state.Cart.Count} 项）。");
    }

    private async Task ResolveResourceCartAsync(Node node, Server server, ResourceState state)
    {
        if (state.Search is not { } criteria)
            return;
        var version = criteria.GameVersion.Trim();
        var loader = criteria.Loader.Trim().ToLowerInvariant();
        var needsLoader = state.Cart.Any(cartItem => cartItem.Type != "datapack");
        if (version.Length == 0 || (needsLoader && loader.Length == 0))
            throw new DaemonException("请先填写 Minecraft 版本和加载器；缺少目标信息时无法自动解析兼容版本。");
        if (state.Cart.Count == 0)
            throw new DaemonException("安装清单为空，请先从资源详情将资源加入安装清单。");
        if (state.Resolving || state.Installing || HasActiveResourceTask(state))
            throw new DaemonException("当前有正在进行的解析或安装任务，请等待完成或取消后再操作。");
        var signature = ResourceTargetSignature(state);
        var requestItems = state.Cart.Select(cartItem => new
        {
            projectId = cartItem.ProjectId,
            providerId = cartItem.ProviderId,
            type = cartItem.Type,
            title = cartItem.Title,
            summary = cartItem.Summary,
            author = cartItem.Author,
            slug = cartItem.Slug,
            iconUrl = cartItem.IconUrl,
            serverCompatible = cartItem.ServerCompatible,
        }).ToArray();
        state.Resolving = true;
        state.ResolveError = null;
        state.Resolution = null;
        state.ResolutionSignature = null;
        if (IsResourceViewActive(node, server))
            ShowResources(node, server);
        try
        {
            var resolution = await CallAsync(node, "resourceResolve", new
            {
                gameVersion = version,
                loader,
                items = requestItems,
            });
            if (ResourceTargetSignature(state) != signature)
            {
                state.Resolution = null;
                state.ResolutionSignature = null;
                state.ResolveError = "自动解析期间目标版本、加载器或安装清单已变更，请重新自动解析。";
            }
            else
            {
                state.Resolution = resolution;
                state.ResolutionSignature = signature;
                state.ResolveError = null;
            }
        }
        catch (Exception error)
        {
            state.Resolution = null;
            state.ResolutionSignature = null;
            state.ResolveError = error is DaemonException ? error.Message : "自动解析失败，请检查网络连接后重试。";
            throw;
        }
        finally
        {
            state.Resolving = false;
            if (IsResourceViewActive(node, server))
                ShowResources(node, server);
        }
    }

    private async Task ConfirmResolvedInstallAsync(Node node, Server server, ResourceState state)
    {
        if (state.Search is not { } criteria)
            return;
        var version = criteria.GameVersion.Trim();
        var loader = criteria.Loader.Trim().ToLowerInvariant();
        var needsLoader = state.Cart.Any(cartItem => cartItem.Type != "datapack");
        if (version.Length == 0 || (needsLoader && loader.Length == 0))
            throw new DaemonException("请先填写 Minecraft 版本和加载器，再确认安装。");
        if (state.Resolving || state.Installing || HasActiveResourceTask(state))
            throw new DaemonException("当前有正在进行的解析或安装任务，请等待完成或取消后再操作。");
        var signature = ResourceTargetSignature(state);
        if (state.Resolution is not { } resolution || state.ResolutionSignature != signature)
        {
            InvalidateResourceResolution(state);
            if (IsResourceViewActive(node, server))
                ShowResources(node, server);
            throw new DaemonException("解析结果已失效：目标版本、加载器或安装清单已变更，请重新“自动解析”。");
        }
        var entries = resolution.Field("entries").Items();
        var blocked = ResolutionBlocked(resolution, resolution.Field("issues").Items());
        if (blocked)
        {
            if (IsResourceViewActive(node, server))
                ShowResources(node, server);
            throw new DaemonException("自动解析存在阻断问题，无法安装。请先解决阻断原因并重新自动解析。");
        }
        if (entries.Length == 0)
        {
            if (IsResourceViewActive(node, server))
                ShowResources(node, server);
            throw new DaemonException("自动解析未返回可安装的资源，请重新自动解析。");
        }
        var items = entries.Select(entry => new
        {
            projectId = entry.Field("projectId").StringValue(),
            versionId = entry.Field("versionId").StringValue(),
            type = entry.Field("type").StringValue(),
            providerId = entry.Field("providerId").StringValue("modrinth"),
        }).ToArray();
        if (items.Any(item => item.projectId.Length == 0 || item.versionId.Length == 0 || item.type.Length == 0 || item.providerId.Length == 0))
            throw new DaemonException("解析结果缺少项目、版本、类型或来源信息，请重新自动解析。");
        var lines = entries.Select(entry =>
        {
            var projectName = entry.Field("projectName").StringValue(entry.Field("projectId").StringValue());
            var number = entry.Field("versionNumber").StringValue();
            var versionName = entry.Field("versionName").StringValue();
            var versionLabel = number.Length > 0 ? number : versionName.Length > 0 ? versionName : entry.Field("versionId").StringValue();
            return $"{projectName}  ·  {versionLabel}  ·  {ResourceTypeLabel(entry.Field("type").StringValue())}  ·  {ResourceProviderLabel(entry.Field("providerId").StringValue())}";
        }).ToArray();
        var confirmation = Stack(
            Secondary($"安装到 {node.Connection.Name} 上的 {server.Name}。"),
            Secondary($"目标：Minecraft {version}  ·  加载器 {loader}  ·  共 {items.Length} 项"),
            new Border
            {
                Style = Resource<Style>("RolithaxWorkspaceSurfaceStyle"),
                Padding = new Thickness(12),
                Child = Stack(lines.Select(line => (UIElement)Text(line)).ToArray()),
            },
            Secondary("将按上述自动解析结果安装，包含自动补齐的必需依赖。Daemon 会校验下载文件。"));
        if (!await ConfirmAsync("确认安装", new ScrollViewer { MaxHeight = 440, Content = confirmation }, "安装"))
            return;
        state.Installing = true;
        if (IsResourceViewActive(node, server))
            ShowResources(node, server);
        JsonElement submitted;
        try
        {
            state.TaskRevision++;
            state.NextPoll = 0;
            submitted = await CallAsync(node, "resourceInstallResolved", new
            {
                id = server.Id,
                gameVersion = version,
                loader,
                items,
            });
            if (submitted.Field("id").StringValue().Length == 0)
                throw new DaemonException("Daemon 没有返回安装任务 ID。请先检查实例文件，再决定是否重试。");
        }
        catch
        {
            state.Installing = false;
            if (IsResourceViewActive(node, server))
                ShowResources(node, server);
            throw;
        }
        state.Installing = false;
        ApplyResourceTask(node, server, state, submitted, submittedNow: true);
    }

    private async Task UpdateResourceTaskAsync(Node node, Server server, ResourceState state, string taskId)
    {
        state.NextPoll = Environment.TickCount64 + 2500;
        var revision = ++state.TaskRevision;
        var task = await CallAsync(node, "resourceTask", new { taskId });
        if (revision != state.TaskRevision)
            return;
        ApplyResourceTask(node, server, state, task);
    }

    private void ApplyResourceTask(Node node, Server server, ResourceState state, JsonElement task, bool submittedNow = false)
    {
        var previousFinished = !submittedNow && ResourceState.Finished(state.Task);
        state.Task = task;
        var status = task.Field("status").StringValue();
        if (status == "completed" && (state.Cart.Count > 0 || state.Resolution is not null))
        {
            // 安装完成后清空清单与旧解析结果，避免重复提交同一安装；任务记录保留供查看。
            state.Cart.Clear();
            InvalidateResourceResolution(state);
            if (IsResourceViewActive(node, server))
            {
                ShowResources(node, server);
                Notice("安装完成，安装清单已清空。", InfoBarSeverity.Success);
                return;
            }
        }
        if (ResourceState.Finished(task))
        {
            // failed/cancelled 也要重绘：否则按 running 构建的禁用按钮会停留在锁定状态，无法重试/修改清单。
            if (IsResourceViewActive(node, server))
            {
                ShowResources(node, server);
                if (!previousFinished)
                {
                    if (status == "failed")
                        Notice("资源安装失败，请查看任务原因后重试。", InfoBarSeverity.Error);
                    else if (status == "cancelled")
                        Notice("资源安装任务已取消。", InfoBarSeverity.Informational);
                }
            }
            return;
        }
        if (!IsResourceViewActive(node, server)) return;
        if (submittedNow)
        {
            ShowResources(node, server);
            Notice("资源安装任务已提交。");
        }
        else resourceTaskView?.Invoke(state.Task);
    }

    private Task PollResourcesAsync(Node node)
    {
        if (tab != "resources" || selectedServer is not { } server ||
            !node.Resources.TryGetValue(server.Id, out var state) || Environment.TickCount64 < state.NextPoll ||
            ResourceState.Finished(state.Task) || state.Task.Field("id").StringValue() is not { Length: > 0 } id)
            return Task.CompletedTask;
        return UpdateResourceTaskAsync(node, server, state, id);
    }

    private bool IsResourceViewActive(Node node, Server server) =>
        !closed && active == node && selectedServer?.Id == server.Id && tab == "resources";

    private static bool HasActiveResourceTask(ResourceState state) =>
        state.Task.Field("id").StringValue() is { Length: > 0 } && !ResourceState.Finished(state.Task);

    /** 清单增删、解析与确认安装共用的互斥条件：解析中/提交中/任务未终态均锁定。 */
    private static bool ResourceLocked(ResourceState state) =>
        state.Resolving || state.Installing || HasActiveResourceTask(state);

    private static void UpdateResourceQuery(ResourceState state, ResourceQuery next)
    {
        if (state.Search is { } previous
            && (!string.Equals(previous.GameVersion, next.GameVersion, StringComparison.Ordinal)
                || !string.Equals(previous.Loader, next.Loader, StringComparison.OrdinalIgnoreCase)))
            InvalidateResourceResolution(state);
        state.Search = next;
    }

    private static void InvalidateResourceResolution(ResourceState state)
    {
        state.Resolution = null;
        state.ResolutionSignature = null;
        state.ResolveError = null;
    }

    private static string ResourceTargetSignature(ResourceState state)
    {
        var criteria = state.Search;
        var version = criteria?.GameVersion.Trim() ?? "";
        var loader = criteria?.Loader.Trim().ToLowerInvariant() ?? "";
        var cart = string.Join("\u001e", state.Cart.Select(cartItem =>
            $"{cartItem.ProviderId.Trim().ToLowerInvariant()}:{cartItem.ProjectId.Trim().ToLowerInvariant()}:{cartItem.Type.Trim().ToLowerInvariant()}"));
        return version + "\u001f" + loader + "\u001f" + cart;
    }

    private static bool ResolutionBlocked(JsonElement resolution, JsonElement[] issues) =>
        resolution.Field("blocked").ValueKind == JsonValueKind.True
        || issues.Any(issue => issue.Field("severity").StringValue() == "BLOCKING");

    private static bool SameResource(string providerA, string projectA, string providerB, string projectB) =>
        string.Equals(providerA.Trim(), providerB.Trim(), StringComparison.OrdinalIgnoreCase)
        && string.Equals(projectA.Trim(), projectB.Trim(), StringComparison.OrdinalIgnoreCase);

    private static string CartKey(string providerId, string projectId) =>
        providerId.Trim().ToLowerInvariant() + "\u001f" + projectId.Trim().ToLowerInvariant();

    private static string ResourceProviderLabel(string providerId) => providerId.Trim().ToLowerInvariant() switch
    {
        "modrinth" => "Modrinth",
        "curseforge" => "CurseForge",
        "mcim" => "MCIM 国内镜像",
        "all" => "全部来源",
        "" => "未知来源",
        _ => providerId.Trim(),
    };

    private static string ResourceProviderScopeLabel(string providerId) => providerId.Trim().ToLowerInvariant() switch
    {
        "modrinth" => "Modrinth",
        "curseforge" => "CurseForge",
        "mcim" => "MCIM 国内镜像",
        _ => "全部来源",
    };

    private static string ResourceProviderOption(string providerId) => providerId.Trim().ToLowerInvariant() switch
    {
        "modrinth" => "Modrinth",
        "curseforge" => "CurseForge",
        "mcim" => "MCIM 国内镜像",
        _ => "全部来源",
    };

    private static string ResourceProviderId(int index) => index switch
    {
        1 => "modrinth",
        2 => "curseforge",
        3 => "mcim",
        _ => "all",
    };

    private static string ResourceTypeLabel(string type) => type.Trim().ToLowerInvariant() switch
    {
        "mod" => "模组",
        "plugin" => "插件",
        "modpack" => "整合包",
        "datapack" => "数据包",
        _ => type.Trim().Length > 0 ? type.Trim() : "资源",
    };

    private static string ResourceTargetWarningMessage(Server server, string version, string loader)
    {
        var missing = version.Length == 0 && loader.Length == 0 ? " Minecraft 版本和加载器"
            : version.Length == 0 ? " Minecraft 版本"
            : loader.Length == 0 ? "加载器" : "";
        if (missing.Length == 0)
            return "";
        var core = server.Core.Trim().Length > 0 ? $"（实例核心：{server.Core.Trim()}）" : "";
        return $"未能从实例核心自动识别{missing}{core}，请手动填写后再搜索或自动解析。";
    }

    private static UIElement ResourceTargetWarning(Server server, string version, string loader) => new InfoBar
    {
        Severity = InfoBarSeverity.Warning,
        IsOpen = true,
        IsClosable = false,
        Title = "目标信息不完整",
        Message = ResourceTargetWarningMessage(server, version, loader),
    };

    private static string CleanResourceDescription(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw))
            return "";
        var text = raw.Replace("\r\n", "\n").Replace('\r', '\n');
        text = StripResourceHtml(text);
        text = WebUtility.HtmlDecode(text);
        text = StripResourceHtml(text);
        var output = new List<string>();
        var inFence = false;
        foreach (var rawLine in text.Split('\n'))
        {
            if (rawLine.TrimStart().StartsWith("```", StringComparison.Ordinal))
            {
                inFence = !inFence;
                output.Add("");
                continue;
            }
            output.Add(inFence ? rawLine.TrimEnd() : CleanResourceMarkdownLine(rawLine));
        }
        var result = string.Join("\n", output);
        result = Regex.Replace(result, @"[ \t]+\n", "\n");
        result = Regex.Replace(result, @"\n{3,}", "\n\n");
        return result.Trim();
    }

    private static string StripResourceHtml(string text)
    {
        text = Regex.Replace(text, @"<\s*(script|style)\b[^>]*>.*?<\s*/\s*\1\s*>", "\n",
            RegexOptions.IgnoreCase | RegexOptions.Singleline);
        text = Regex.Replace(text, @"<\s*(script|style)\b[^>]*>.*\z", "\n",
            RegexOptions.IgnoreCase | RegexOptions.Singleline);
        text = Regex.Replace(text, "<!--.*?-->", "\n", RegexOptions.Singleline);
        text = Regex.Replace(text, @"<\s*br\s*/?\s*>", "\n", RegexOptions.IgnoreCase);
        text = Regex.Replace(text, @"<\s*/\s*(p|div|li|h[1-6]|tr|section|article|blockquote|ul|ol)\s*>", "\n",
            RegexOptions.IgnoreCase);
        text = Regex.Replace(text, @"<\s*li\b[^>]*>", "\n• ", RegexOptions.IgnoreCase);
        text = Regex.Replace(text, @"<\s*(p|div|h[1-6]|section|article|blockquote|tr)\b[^>]*>", "\n",
            RegexOptions.IgnoreCase);
        text = Regex.Replace(text, @"</?[A-Za-z][^>]*>", " ");
        text = Regex.Replace(text, @"<\s*/?\s*[A-Za-z][^>]*$", " ");
        return text;
    }

    private static string CleanResourceMarkdownLine(string line)
    {
        line = Regex.Replace(line, @"^\s{0,3}#{1,6}\s*", "");
        line = Regex.Replace(line, @"^\s*>\s?", "");
        line = Regex.Replace(line, @"^\s*([-*_])(?:\s*\1){2,}\s*$", "");
        line = Regex.Replace(line, @"^(\s*)[-*+]\s+", "$1• ");
        line = Regex.Replace(line, @"!\[([^\]]*)\]\([^)]*\)", "$1");
        line = Regex.Replace(line, @"\[([^\]]+)\]\(([^)]+)\)", "$1 ($2)");
        line = Regex.Replace(line, @"\*\*([^*]+)\*\*", "$1");
        line = Regex.Replace(line, @"__([^_]+)__", "$1");
        line = Regex.Replace(line, @"~~([^~]+)~~", "$1");
        line = Regex.Replace(line, @"`([^`]+)`", "$1");
        line = Regex.Replace(line, @"(?<!\*)\*([^*\n]+)\*(?!\*)", "$1");
        line = Regex.Replace(line, @"(?<!_)_([^_\n]+)_(?!_)", "$1");
        return line.TrimEnd();
    }
}
