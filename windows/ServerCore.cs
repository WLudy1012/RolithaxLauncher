using System.Text.Json;
using System.Text.RegularExpressions;

namespace Rolithax.Windows;

internal sealed record ResourceTarget(string GameVersion, string Loader, string Type)
{
    private static readonly string[] Loaders = [
        "neoforge", "fabric", "quilt", "forge", "folia", "purpur", "paper",
        "spigot", "bukkit", "velocity", "waterfall", "bungeecord", "sponge", "vanilla",
    ];

    public static ResourceTarget FromCore(string core)
    {
        var version = Regex.Match(core, @"(?<!\d)(?<!\d\.)(?:1|2[6-9])\.\d{1,2}(?:\.\d{1,2})?(?!\d)").Value;
        var loader = Loaders.FirstOrDefault(name => core.Contains(name, StringComparison.OrdinalIgnoreCase)) ?? "";
        var type = loader switch
        {
            "vanilla" => "datapack",
            "fabric" or "forge" or "neoforge" or "quilt" or "" => "mod",
            _ => "plugin",
        };
        return new ResourceTarget(version, loader, type);
    }
}

internal sealed record ServerCore(string FileName, string Url, string Sha256)
{
    private static readonly HttpClient Client = new()
    {
        Timeout = TimeSpan.FromSeconds(20),
        MaxResponseContentBufferSize = 8 * 1024 * 1024,
    };

    public static bool ValidVersion(string version) =>
        Regex.IsMatch(version, @"\A[0-9]{1,2}\.[0-9]{1,2}(?:\.[0-9]{1,2})?\z");

    public static bool ValidSource(string url, string hash) =>
        Uri.TryCreate(url, UriKind.Absolute, out var uri) && uri.Scheme == Uri.UriSchemeHttps &&
        uri.UserInfo.Length == 0 && hash.Length == 64 && hash.All(Uri.IsHexDigit);

    public static bool ValidDownloadName(string file) =>
        file.Length > 4 && file.EndsWith(".jar", StringComparison.OrdinalIgnoreCase) &&
        file.IndexOfAny(Path.GetInvalidFileNameChars()) < 0 && !file.Contains('\\') && !file.Contains(':');

    public static async Task<ServerCore> PaperAsync(string version)
    {
        if (!ValidVersion(version)) throw new ArgumentException("请填写正式版版本号，例如 1.21.4。");
        using var request = new HttpRequestMessage(HttpMethod.Get,
            $"https://fill.papermc.io/v3/projects/paper/versions/{version}/builds");
        request.Headers.UserAgent.ParseAdd("RolithaxLauncher/1.0 (https://github.com/WLudy1012/RolithaxLauncher)");
        using var response = await Client.SendAsync(request);
        response.EnsureSuccessStatusCode();
        using var json = JsonDocument.Parse(await response.Content.ReadAsByteArrayAsync());
        return SelectPaperBuild(version, json.RootElement);
    }

    internal static ServerCore SelectPaperBuild(string version, JsonElement builds)
    {
        foreach (var build in builds.EnumerateArray()
                     .Where(b => b.GetProperty("channel").GetString() == "STABLE")
                     .OrderByDescending(b => b.GetProperty("id").GetInt32()))
        {
            if (!build.GetProperty("downloads").TryGetProperty("server:default", out var file)) continue;
            var url = file.GetProperty("url").GetString() ?? "";
            var hash = file.GetProperty("checksums").GetProperty("sha256").GetString() ?? "";
            if (ValidSource(url, hash) && new Uri(url).Host == "fill-data.papermc.io")
                return new ServerCore($"paper-{version}.jar", url, hash);
        }
        throw new InvalidDataException($"找不到适用于 Minecraft {version} 的 Paper 稳定构建。");
    }
}
