using System.Net;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text.Json;

namespace Rolithax.Windows;

internal static class WindowsUpdateFeed
{
    private const string GitHubLatestApi = "https://api.github.com/repos/WLudy1012/RolithaxLauncher/releases/latest";
    private const string CnbLatestApi = "https://cnb.cool/WLudy/RolithaxLauncher/-/releases/latest";
    private const string WindowsSetupAsset = "RolithaxLauncher-Windows-x64-Setup.exe";
    private const long MaxUpdateBytes = 320L * 1024 * 1024;
    private static readonly string[] TrustedUpdateHosts =
        ["github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com", "cnb.cool", "asset.cnb.cool"];

    internal sealed record UpdateInfo(
        string Version,
        string Notes,
        string Url,
        string Sha256,
        long Size,
        bool Forced);

    internal sealed record ReleaseCandidate(
        string Tag,
        string Notes,
        string? Url,
        string? Sha256,
        long Size)
    {
        public bool CanDownload => Sha256 is not null && Size is >= 0 and <= MaxUpdateBytes
            && Uri.TryCreate(Url, UriKind.Absolute, out var uri) && IsTrustedDownload(uri);
    }

    internal sealed record ReleaseLookup(bool Succeeded, ReleaseCandidate? Candidate);

    private static readonly HttpClient Client = new(new HttpClientHandler { AllowAutoRedirect = false })
    {
        Timeout = Timeout.InfiniteTimeSpan,
        MaxResponseContentBufferSize = 2 * 1024 * 1024,
        DefaultRequestHeaders = { { "User-Agent", "Rolithax-Launcher-Updater/1.0" } }
    };

    internal static async Task<ReleaseLookup> FetchLatestCandidateAsync(HttpClient? http = null)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(12));
        var github = ReadFeedAsync(http ?? Client, false, deadline.Token);
        var cnb = ReadFeedAsync(http ?? Client, true, deadline.Token);
        try
        {
            var first = await Task.WhenAny(github, cnb).ConfigureAwait(false);
            if (first == github && (await github).Candidate is { CanDownload: true })
                return await github;
            if (first == cnb && (await cnb).Candidate is { CanDownload: true })
            {
                await Task.WhenAny(github, Task.Delay(800, deadline.Token)).ConfigureAwait(false);
                if (!github.IsCompleted) return await cnb;
            }
            var primary = await github.ConfigureAwait(false);
            var mirror = await cnb.ConfigureAwait(false);
            if (primary.Candidate is { } release)
            {
                if (release.CanDownload || mirror.Candidate is not { CanDownload: true } copy ||
                    !string.Equals(release.Tag, copy.Tag, StringComparison.OrdinalIgnoreCase) ||
                    release.Sha256 is not null && release.Sha256 != copy.Sha256)
                    return primary;
                return new ReleaseLookup(true, copy with { Notes = release.Notes });
            }
            return mirror.Candidate is not null ? mirror : new ReleaseLookup(primary.Succeeded || mirror.Succeeded, null);
        }
        finally
        {
            deadline.Cancel();
        }
    }

    private static async Task<ReleaseLookup> ReadFeedAsync(HttpClient http, bool cnb, CancellationToken token)
    {
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, cnb ? CnbLatestApi : GitHubLatestApi);
            request.Headers.Accept.ParseAdd(cnb ? "application/json" : "application/vnd.github+json");
            using var response = await http.SendAsync(request, token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode) return new ReleaseLookup(false, null);
            var json = await response.Content.ReadAsStringAsync(token).ConfigureAwait(false);
            return new ReleaseLookup(true, ParseRelease(json, cnb));
        }
        catch (Exception ex) when (ex is HttpRequestException or OperationCanceledException or JsonException
            or InvalidOperationException or KeyNotFoundException or IOException)
        {
            return new ReleaseLookup(false, null);
        }
    }

    private static ReleaseCandidate? ParseRelease(string json, bool cnb)
    {
        using var document = JsonDocument.Parse(json);
        var root = document.RootElement;
        if (root.TryGetProperty("draft", out var draft) && draft.GetBoolean()) return null;
        if (root.TryGetProperty("prerelease", out var prerelease) && prerelease.GetBoolean()) return null;
        var tag = root.GetProperty("tag_name").GetString() ?? "";
        if (ParseStableVersion(tag, out _) is null) return null;
        var body = root.TryGetProperty("body", out var bodyElement) ? bodyElement.GetString() ?? "" : "";
        if (!root.TryGetProperty("assets", out var assets) || assets.ValueKind != JsonValueKind.Array)
            return new ReleaseCandidate(tag, body, null, null, 0);
        foreach (var asset in assets.EnumerateArray())
        {
            if (!asset.TryGetProperty("name", out var name) || name.GetString() != WindowsSetupAsset) continue;
            var url = asset.TryGetProperty("browser_download_url", out var urlElement) ? urlElement.GetString() : null;
            if (cnb && string.IsNullOrWhiteSpace(url) && asset.TryGetProperty("path", out var pathElement)
                && pathElement.GetString() is { } path && path.StartsWith('/'))
                url = "https://cnb.cool" + path;
            var hash = asset.TryGetProperty(cnb ? "hash_value" : "digest", out var value) ? value.GetString() : null;
            var size = asset.TryGetProperty("size", out var bytes) && bytes.TryGetInt64(out var parsed) ? parsed : 0;
            return new ReleaseCandidate(tag, body, url, NormalizeHash(hash) ?? HashFromNotes(body), size);
        }
        return new ReleaseCandidate(tag, body, null, null, 0);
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

    internal static string? ParseStableVersion(string tag, out bool forced)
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
        if (parts.Length is < 2 or > 4 || parts.Any(part => !part.All(char.IsAsciiDigit) || !int.TryParse(part, out _)))
            return null;
        return value;
    }

    internal static bool IsNewerVersion(string candidate, string current)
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

    private static bool IsTrustedDownload(Uri address) =>
        address.IsAbsoluteUri && address.Scheme == Uri.UriSchemeHttps && address.IsDefaultPort &&
        address.UserInfo.Length == 0 && (TrustedUpdateHosts.Contains(address.IdnHost, StringComparer.OrdinalIgnoreCase) ||
        address.IdnHost.EndsWith(".cnb.cool", StringComparison.OrdinalIgnoreCase));

    private static async Task<HttpResponseMessage> OpenPackageAsync(HttpClient http, Uri address, CancellationToken token)
    {
        for (var redirects = 0; redirects <= 5; redirects++)
        {
            if (!IsTrustedDownload(address))
                throw new InvalidOperationException("下载地址不受信任");
            using var request = new HttpRequestMessage(HttpMethod.Get, address);
            var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token);
            if (response.StatusCode == HttpStatusCode.OK) return response;
            using (response)
            {
                if (response.StatusCode is not (HttpStatusCode.MovedPermanently or HttpStatusCode.Found
                    or HttpStatusCode.SeeOther or HttpStatusCode.TemporaryRedirect or HttpStatusCode.PermanentRedirect)
                    || response.Headers.Location is not { } location)
                    throw new HttpRequestException($"下载安装包失败（HTTP {(int)response.StatusCode}）");
                address = new Uri(address, location);
            }
        }
        throw new InvalidOperationException("下载地址跳转过多");
    }

    internal static async Task<string> DownloadUpdateAsync(UpdateInfo update, Action<double> onProgress,
        CancellationToken cancellationToken, HttpClient? http = null, string? directory = null, TimeSpan? timeout = null)
    {
        var hash = NormalizeHash(update.Sha256) ?? throw new InvalidOperationException("缺少安装包校验信息");
        if (update.Size is < 0 or > MaxUpdateBytes)
            throw new InvalidOperationException("安装包大小异常");
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(timeout ?? TimeSpan.FromMinutes(10));
        var token = deadline.Token;
        directory ??= Path.Combine(Path.GetTempPath(), "RolithaxLauncher-update");
        var path = Path.Combine(directory, $"RolithaxLauncher-{hash}.exe");
        var partial = Path.Combine(directory, $"{Guid.NewGuid():N}.part");
        try
        {
            using var response = await OpenPackageAsync(http ?? Client, new Uri(update.Url), token);
            var length = response.Content.Headers.ContentLength ?? update.Size;
            if (length > MaxUpdateBytes || update.Size > 0 && update.Size != length)
                throw new InvalidOperationException("安装包大小与发布信息不符");
            Directory.CreateDirectory(directory);
            await using (var input = await response.Content.ReadAsStreamAsync(token))
            await using (var output = new FileStream(partial, FileMode.CreateNew, FileAccess.Write, FileShare.None, 81920, true))
            using (var digest = IncrementalHash.CreateHash(HashAlgorithmName.SHA256))
            {
                var buffer = new byte[81920];
                long done = 0;
                var lastProgress = 0d;
                while (true)
                {
                    var read = await input.ReadAsync(buffer, token);
                    if (read == 0) break;
                    done += read;
                    if (done > MaxUpdateBytes || length > 0 && done > length)
                        throw new InvalidOperationException("安装包大小异常");
                    await output.WriteAsync(buffer.AsMemory(0, read), token);
                    digest.AppendData(buffer, 0, read);
                    if (length > 0 && done < length && done / (double)length - lastProgress >= 0.005)
                    {
                        lastProgress = done / (double)length;
                        onProgress(lastProgress);
                    }
                }
                if (done == 0 || length > 0 && done != length)
                    throw new InvalidOperationException("下载内容不完整");
                if (!Convert.ToHexStringLower(digest.GetHashAndReset()).Equals(hash, StringComparison.Ordinal))
                    throw new InvalidOperationException("安装包 SHA-256 校验失败");
            }
            token.ThrowIfCancellationRequested();
            File.Move(partial, path, overwrite: true);
            onProgress(1);
            return path;
        }
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested && deadline.IsCancellationRequested)
        {
            throw new TimeoutException("下载超时，请检查网络后重试");
        }
        finally
        {
            if (File.Exists(partial)) File.Delete(partial);
        }
    }
}
