using System.Diagnostics;
using System.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using static Rolithax.Windows.WindowsUpdateFeed;

namespace Rolithax.Windows;

public sealed partial class MainWindow
{
    private bool updateChecking;
    private bool updateDialogOpen;
    private bool updateWorkInProgress;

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
            if (!candidate.CanDownload || candidate.Url is null || candidate.Sha256 is null)
            {
                if (manual) Notice("新版本缺少可校验的安装包，已取消更新", InfoBarSeverity.Error);
                return;
            }
            if (!forced && candidate.Notes.Contains("强制更新", StringComparison.Ordinal))
                forced = true;
            await ShowUpdateDialogAsync(new UpdateInfo(version, candidate.Notes, candidate.Url,
                candidate.Sha256, candidate.Size, forced));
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

    private static string FormatSize(long bytes) => bytes <= 0
        ? "未知大小"
        : bytes >= 1024 * 1024 ? $"{bytes / 1024.0 / 1024.0:F1} MB" : $"{bytes / 1024} KB";
}
