using System.Diagnostics;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace Rolithax.Windows;

public sealed partial class MainWindow
{
    private const string GitHubLatestApi = "https://api.github.com/repos/WLudy1012/RolithaxLauncher/releases/latest";
    private const string CnbLatestApi = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/latest";
    private const string WindowsSetupAsset = "RolithaxLauncher-Windows-x64-Setup.exe";
    private const long MaxUpdateBytes = 320L * 1024 * 1024;
    private static readonly string[] TrustedUpdateHosts =
        ["github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "cnb.cool", "asset.cnb.cool"];

    private bool updateChecking;
    private bool updateDialogOpen;
    private bool updateWorkInProgress;

    private sealed record UpdateInfo(
        string Version,
        string Notes,
        string Url,
        string Sha256,
        long Size,
        string ReleaseUrl,
        bool Forced);

    private sealed record ReleaseCandidate(
        string Tag,
        string Notes,
        string? Url,
        string? Sha256,
        long Size);

    private sealed record ReleaseLookup(bool Succeeded, ReleaseCandidate? Candidate);

    /// <summary>当前应用版本（发布构建通过 -p:Version 注入；四段版本保留 Revision）。</summary>
    private static string CurrentVersion()
    {
        var version = typeof(MainWindow).Assembly.GetName().Version;
        if (version is null) return "0.0.0";
        return version.Revision > 0
            ? $"{version.Major}.{version.Minor}.{version.Build}.{version.Revision}"
            : $"{version.Major}.{version.Minor}.{version.Build}";
    }

    private async Task CheckForUpdatesAsync(bool manual)
    {
        if (updateChecking || updateDialogOpen || updateWorkInProgress)
            return;
        updateChecking = true;
        try
        {
            var current = CurrentVersion();
            var lookup = await FetchLatestCandidateAsync();
            if (!lookup.Succeeded)
            {
                if (manual) Notice("检查更新失败，请稍后重试", InfoBarSeverity.Error);
                return;
            }
            var candidate = lookup.Candidate;
            if (candidate is null)
            {
                if (manual) Notice($"当前已是最新版本（{current}）", InfoBarSeverity.Success);
                return;
            }
            var version = ParseStableVersion(candidate.Tag, out var forced);
            if (version is null || !IsNewerVersion(version, current))
            {
                if (manual) Notice($"已是最新版本（{current}）", InfoBarSeverity.Success);
                return;
            }
            if (string.IsNullOrWhiteSpace(candidate.Url) || string.IsNullOrWhiteSpace(candidate.Sha256))
            {
                if (manual) Notice("新版本缺少可校验的安装包，已取消更新", InfoBarSeverity.Error);
                return;
            }
            if (!forced && candidate.Notes.Contains("强制更新", StringComparison.Ordinal))
                forced = true;
            await ShowUpdateDialogAsync(new UpdateInfo(version, candidate.Notes, candidate.Url,
                candidate.Sha256, candidate.Size,
                $"https://github.com/WLudy1012/RolithaxLauncher/releases/tag/{candidate.Tag}", forced));
        }
        catch (Exception)
        {
            if (manual) Notice("检查更新失败，请稍后重试", InfoBarSeverity.Error);
        }
        finally
        {
            updateChecking = false;
        }
    }

    private async Task ShowUpdateDialogAsync(UpdateInfo update)
    {
        updateDialogOpen = true;
        try
        {
            var status = Text($"当前 {CurrentVersion()} → 新版本 {update.Version}", "BodyStrongTextBlockStyle");
            var details = new TextBlock
            {
                Text = TrimReleaseNotes(update.Notes),
                TextWrapping = TextWrapping.Wrap,
                MaxWidth = 620,
            };
            var notes = new ScrollViewer
            {
                Content = details,
                MaxHeight = 300,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
            };
            var progress = new ProgressBar { Minimum = 0, Maximum = 1, Visibility = Visibility.Collapsed };
            var dialog = new ContentDialog
            {
                XamlRoot = Root.XamlRoot,
                RequestedTheme = Root.ActualTheme,
                Title = update.Forced ? $"必须更新到 v{update.Version}" : $"发现新版本 v{update.Version}",
                Content = Stack(status, notes, progress),
                PrimaryButtonText = "下载并安装",
                CloseButtonText = update.Forced ? string.Empty : "稍后",
                DefaultButton = ContentDialogButton.Primary,
            };
            dialog.Resources["ContentDialogMaxWidth"] = 760d;
            var allowClose = false;
            var downloading = false;
            var launching = false;
            CancellationTokenSource? downloadCts = null;
            dialog.Closing += (_, args) =>
            {
                if ((update.Forced || launching) && !allowClose)
                {
                    args.Cancel = true;
                    return;
                }
                // 非强制更新下载中点击“取消下载”/关闭：停止下载并关闭，不能继续静默安装。
                if (downloading && !allowClose) downloadCts?.Cancel();
            };
            dialog.PrimaryButtonClick += async (_, args) =>
            {
                args.Cancel = true;
                if (downloading) return;
                downloading = true;
                updateWorkInProgress = true;
                allowClose = false;
                var cts = new CancellationTokenSource();
                downloadCts = cts;
                dialog.IsPrimaryButtonEnabled = false;
                dialog.PrimaryButtonText = "下载中…";
                if (!update.Forced) dialog.CloseButtonText = "取消下载";
                status.Text = $"正在下载 v{update.Version}（{FormatSize(update.Size)}）";
                progress.Visibility = Visibility.Visible;
                progress.Value = 0;
                try
                {
                    var setupPath = await Task.Run(() => DownloadUpdateAsync(
                        update,
                        fraction => DispatcherQueue.TryEnqueue(() =>
                        {
                            if (ReferenceEquals(downloadCts, cts) && !cts.IsCancellationRequested)
                                progress.Value = fraction;
                        }),
                        cts.Token), cts.Token);
                    if (cts.IsCancellationRequested) return;
                    progress.Value = 1;
                    status.Text = "校验完成，正在启动安装程序…";
                    launching = true;
                    try
                    {
                        StartInstaller(setupPath);
                    }
                    catch (Exception startError)
                    {
                        launching = false;
                        progress.Visibility = Visibility.Collapsed;
                        status.Text = "无法启动安装程序：" + startError.Message;
                        dialog.IsPrimaryButtonEnabled = true;
                        dialog.PrimaryButtonText = "重试安装";
                        if (!update.Forced) dialog.CloseButtonText = "稍后";
                        return;
                    }
                    allowClose = true;
                    dialog.Hide();
                }
                catch (OperationCanceledException) when (cts.IsCancellationRequested)
                {
                    // 用户取消下载；对话框关闭，不启动安装程序。
                }
                catch (Exception error)
                {
                    if (ReferenceEquals(downloadCts, cts))
                    {
                        progress.Visibility = Visibility.Collapsed;
                        status.Text = "更新失败：" + error.Message;
                        dialog.IsPrimaryButtonEnabled = true;
                        dialog.PrimaryButtonText = "重试下载";
                        if (!update.Forced) dialog.CloseButtonText = "稍后";
                    }
                }
                finally
                {
                    if (ReferenceEquals(downloadCts, cts))
                    {
                        downloadCts = null;
                        downloading = false;
                        updateWorkInProgress = false;
                    }
                    cts.Dispose();
                }
            };
            await dialog.ShowAsync();
        }
        finally
        {
            updateDialogOpen = false;
        }
    }

    private static async Task<string> DownloadUpdateAsync(UpdateInfo update, Action<double> onProgress,
        CancellationToken cancellationToken)
    {
        var handler = new HttpClientHandler { AllowAutoRedirect = true };
        using var client = new HttpClient(handler) { Timeout = TimeSpan.FromMinutes(10) };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("Rolithax-Launcher-Updater/1.0");
        using var request = new HttpRequestMessage(HttpMethod.Get, update.Url);
        using var response = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cancellationToken);
        response.EnsureSuccessStatusCode();
        var finalUri = response.RequestMessage?.RequestUri;
        if (finalUri is null || finalUri.Scheme != Uri.UriSchemeHttps || !IsTrustedUpdateHost(finalUri.Host))
            throw new InvalidOperationException("下载地址不受信任");
        var length = response.Content.Headers.ContentLength ?? update.Size;
        if (length > MaxUpdateBytes)
            throw new InvalidOperationException("安装包大小异常");
        var directory = Path.Combine(Path.GetTempPath(), "RolithaxLauncher-update");
        Directory.CreateDirectory(directory);
        var path = Path.Combine(directory, WindowsSetupAsset);
        var partial = Path.Combine(directory, WindowsSetupAsset + ".part");
        try
        {
            await using (var input = await response.Content.ReadAsStreamAsync(cancellationToken))
            await using (var output = new FileStream(partial, FileMode.Create, FileAccess.Write, FileShare.None))
            using (var digest = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
            {
                var buffer = new byte[81920];
                long done = 0;
                while (true)
                {
                    cancellationToken.ThrowIfCancellationRequested();
                    var read = await input.ReadAsync(buffer, cancellationToken);
                    if (read == 0) break;
                    done += read;
                    if (done > MaxUpdateBytes) throw new InvalidOperationException("安装包大小异常");
                    await output.WriteAsync(buffer.AsMemory(0, read), cancellationToken);
                    digest.AppendData(buffer, 0, read);
                    if (length > 0) onProgress(Math.Clamp(done / (double)length, 0, 1));
                }
                if (length > 0 && done != length)
                    throw new InvalidOperationException("下载内容不完整");
                var actual = Convert.ToHexString(digest.GetHashAndReset()).ToLowerInvariant();
                if (!actual.Equals(update.Sha256, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException("安装包 SHA-256 校验失败");
            }
            File.Move(partial, path, overwrite: true);
            onProgress(1);
            return path;
        }
        catch
        {
            if (File.Exists(partial)) File.Delete(partial);
            throw;
        }
    }

    private void StartInstaller(string setupPath)
    {
        if (Environment.GetEnvironmentVariable("ROLITHAX_UPDATE_DRY_RUN") == "1")
        {
            Notice($"更新已下载并校验：{setupPath}（dry-run，未启动安装）");
            return;
        }
        var info = new ProcessStartInfo
        {
            FileName = setupPath,
            Arguments = "/SILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS",
            UseShellExecute = true,
            WorkingDirectory = Path.GetDirectoryName(setupPath) ?? Path.GetTempPath(),
        };
        var process = Process.Start(info);
        if (process is null) throw new InvalidOperationException("安装程序未能启动");
        // 安装程序会关闭并替换当前程序文件，留出启动时间后退出应用
        var timer = DispatcherQueue.CreateTimer();
        timer.Interval = TimeSpan.FromMilliseconds(1200);
        timer.IsRepeating = false;
        timer.Tick += (_, _) =>
        {
            timer.Stop();
            Close();
        };
        timer.Start();
    }

    private static async Task<ReleaseLookup> FetchLatestCandidateAsync()
    {
        using var client = new HttpClient { Timeout = TimeSpan.FromSeconds(12) };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("Rolithax-Launcher-Updater/1.0");
        var anySucceeded = false;
        foreach (var endpoint in new[] { GitHubLatestApi, CnbLatestApi })
        {
            try
            {
                using var request = new HttpRequestMessage(HttpMethod.Get, endpoint);
                request.Headers.Accept.ParseAdd(endpoint == GitHubLatestApi
                    ? "application/vnd.github+json"
                    : "application/json");
                using var response = await client.SendAsync(request);
                if (!response.IsSuccessStatusCode) continue;
                var json = await response.Content.ReadAsStringAsync();
                var candidate = endpoint == GitHubLatestApi ? ParseGitHubRelease(json) : ParseCnbRelease(json);
                anySucceeded = true;
                if (candidate is not null) return new ReleaseLookup(true, candidate);
            }
            catch
            {
                // 换下一个元数据源
            }
        }
        return new ReleaseLookup(anySucceeded, null);
    }

    private static ReleaseCandidate? ParseGitHubRelease(string json)
    {
        using var document = JsonDocument.Parse(json);
        var root = document.RootElement;
        if (root.TryGetProperty("draft", out var draft) && draft.GetBoolean()) return null;
        if (root.TryGetProperty("prerelease", out var prerelease) && prerelease.GetBoolean()) return null;
        var tag = root.GetProperty("tag_name").GetString() ?? "";
        if (ParseStableVersion(tag, out _) is null) return null;
        var body = root.TryGetProperty("body", out var bodyElement) ? bodyElement.GetString() ?? "" : "";
        if (!root.TryGetProperty("assets", out var assets) || assets.ValueKind != JsonValueKind.Array) return null;
        foreach (var asset in assets.EnumerateArray())
        {
            if (asset.TryGetProperty("name", out var name) && name.GetString() == WindowsSetupAsset)
                return ToCandidate(tag, body, asset, "browser_download_url", "digest", "size");
        }
        return null;
    }

    private static ReleaseCandidate? ParseCnbRelease(string json)
    {
        using var document = JsonDocument.Parse(json);
        var root = document.RootElement;
        if (root.TryGetProperty("draft", out var draft) && draft.GetBoolean()) return null;
        if (root.TryGetProperty("prerelease", out var prerelease) && prerelease.GetBoolean()) return null;
        var tag = root.TryGetProperty("tag_name", out var tagElement) ? tagElement.GetString() ?? "" : "";
        if (ParseStableVersion(tag, out _) is null) return null;
        var body = root.TryGetProperty("body", out var bodyElement) ? bodyElement.GetString() ?? "" : "";
        if (!root.TryGetProperty("assets", out var assets) || assets.ValueKind != JsonValueKind.Array) return null;
        foreach (var asset in assets.EnumerateArray())
        {
            if (!asset.TryGetProperty("name", out var name) || name.GetString() != WindowsSetupAsset) continue;
            var url = asset.TryGetProperty("browser_download_url", out var urlElement) ? urlElement.GetString() : null;
            if (string.IsNullOrWhiteSpace(url) && asset.TryGetProperty("path", out var pathElement))
                url = "https://cnb.cool" + (pathElement.GetString() ?? "");
            var hash = asset.TryGetProperty("hash_value", out var hashElement) ? hashElement.GetString() : null;
            var size = asset.TryGetProperty("size", out var sizeElement) && sizeElement.TryGetInt64(out var parsed) ? parsed : 0;
            return new ReleaseCandidate(tag, body, url, NormalizeHash(hash) ?? HashFromNotes(body), size);
        }
        return null;
    }

    private static ReleaseCandidate? ToCandidate(
        string tag, string body, JsonElement asset, string urlField, string hashField, string sizeField)
    {
        var url = asset.TryGetProperty(urlField, out var urlElement) ? urlElement.GetString() : null;
        if (string.IsNullOrWhiteSpace(url)) return null;
        var hash = asset.TryGetProperty(hashField, out var hashElement) ? hashElement.GetString() : null;
        var size = asset.TryGetProperty(sizeField, out var sizeElement) && sizeElement.TryGetInt64(out var parsed) ? parsed : 0;
        return new ReleaseCandidate(tag, body, url, NormalizeHash(hash) ?? HashFromNotes(body), size);
    }

    private static string? NormalizeHash(string? value)
    {
        if (string.IsNullOrWhiteSpace(value)) return null;
        var hash = value.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase) ? value[7..] : value;
        return hash.Length == 64 && hash.All(Uri.IsHexDigit) ? hash.ToLowerInvariant() : null;
    }

    /// <summary>从发布说明的 SHA-256 表格里补摘要，兼容旧版未提供 digest 的 Release。</summary>
    private static string? HashFromNotes(string notes)
    {
        foreach (var line in notes.Split('\n'))
        {
            if (!line.Contains(WindowsSetupAsset, StringComparison.OrdinalIgnoreCase)) continue;
            foreach (System.Text.RegularExpressions.Match match in System.Text.RegularExpressions.Regex.Matches(line, "[0-9a-fA-F]{64}"))
                return match.Value.ToLowerInvariant();
        }
        return null;
    }

    private static string TrimReleaseNotes(string notes)
    {
        if (string.IsNullOrWhiteSpace(notes)) return "本次更新没有提供说明。";
        var builder = new StringBuilder();
        var lastBlank = true;
        foreach (var raw in notes.Split('\n'))
        {
            var line = raw.Trim();
            if (line.Length == 0)
            {
                if (!lastBlank && builder.Length > 0) builder.AppendLine();
                lastBlank = true;
                continue;
            }
            if (line.StartsWith('|') || line.StartsWith("---") || line.StartsWith("<!--")) continue;
            var text = System.Text.RegularExpressions.Regex.Replace(line, "^#{1,6}\\s*", "");
            text = System.Text.RegularExpressions.Regex.Replace(text, "^>\\s*", "");
            text = System.Text.RegularExpressions.Regex.Replace(text, "!\\[[^\\]]*\\]\\([^)]*\\)", "");
            text = System.Text.RegularExpressions.Regex.Replace(text, "\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
            text = text.Replace("**", "").Replace("`", "").Trim();
            if (text.Length == 0) continue;
            builder.AppendLine(text);
            lastBlank = false;
        }
        var result = builder.ToString().Trim();
        return result.Length == 0 ? "本次更新没有提供说明。" : result;
    }

    private static string? ParseStableVersion(string tag, out bool forced)
    {
        forced = false;
        var value = tag.Trim();
        if (value.StartsWith('v') || value.StartsWith('V')) value = value[1..];
        if (value.Length == 0 || !char.IsAsciiDigit(value[0])) return null;
        var dash = value.IndexOf('-');
        if (dash > 0)
        {
            var suffix = value[(dash + 1)..];
            if (!suffix.Equals("Force", StringComparison.OrdinalIgnoreCase))
                return null; // Beta 等预发布不参与桌面端稳定更新
            forced = true;
            value = value[..dash];
        }
        var parts = value.Split('.');
        if (parts.Length is < 2 or > 4 || parts.Any(part => part.Length == 0 || !part.All(char.IsAsciiDigit)))
            return null;
        return value;
    }

    private static bool IsNewerVersion(string candidate, string current)
    {
        static int[] Parts(string value) =>
            value.Split('.').Select(part => int.TryParse(part, out var number) ? number : 0).ToArray();
        var left = Parts(candidate);
        var right = Parts(current);
        for (var index = 0; index < Math.Max(left.Length, right.Length); index++)
        {
            var a = index < left.Length ? left[index] : 0;
            var b = index < right.Length ? right[index] : 0;
            if (a != b) return a > b;
        }
        return false;
    }

    private static bool IsTrustedUpdateHost(string host) =>
        TrustedUpdateHosts.Contains(host, StringComparer.OrdinalIgnoreCase) ||
        host.EndsWith(".cnb.cool", StringComparison.OrdinalIgnoreCase);

    private static string FormatSize(long bytes) => bytes <= 0
        ? "未知大小"
        : bytes >= 1024 * 1024 ? $"{bytes / 1024.0 / 1024.0:F1} MB" : $"{bytes / 1024} KB";
}
