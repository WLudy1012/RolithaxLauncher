using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using Rolithax.Windows;
using static Rolithax.Windows.WindowsUpdateFeed;

var bytes = "test setup"u8.ToArray();
var hash = Convert.ToHexStringLower(SHA256.HashData(bytes));
var update = new UpdateInfo("1.9.3", "", "https://github.com/test/setup", hash, bytes.Length, false);
var directory = Directory.CreateTempSubdirectory("RolithaxUpdateTest-");
var passed = 0;

void Check(bool result, string scenario)
{
    if (!result) throw new InvalidOperationException(scenario);
    passed++;
}

string Feed(string tag, bool cnb, string? digest, string? url = null) => JsonSerializer.Serialize(new
{
    tag_name = tag,
    body = cnb ? "CNB" : "GitHub",
    assets = new[] { new {
        name = "RolithaxLauncher-Windows-x64-Setup.exe", size = bytes.Length,
        browser_download_url = url ?? (cnb ? null : update.Url), path = "/download/setup",
        digest = cnb ? null : $"sha256:{digest}", hash_value = cnb ? digest : null
    } }
});

async Task<ReleaseLookup> Lookup(string? primary, string? mirror)
{
    using var client = new HttpClient(new Respond(request =>
    {
        var body = request.RequestUri!.Host == "cnb.cool" ? mirror : primary;
        return body is null ? new HttpResponseMessage(HttpStatusCode.BadGateway) : new() { Content = new StringContent(body) };
    }));
    return await FetchLatestCandidateAsync(client);
}

static HttpResponseMessage Redirect(string url) =>
    new(HttpStatusCode.Found) { Headers = { Location = new Uri(url, UriKind.RelativeOrAbsolute) } };

static HttpResponseMessage Package(byte[] value) => new() { Content = new ByteArrayContent(value) };

async Task Reject<T>(UpdateInfo info, Func<HttpRequestMessage, HttpResponseMessage> send, string scenario,
    CancellationToken token = default, TimeSpan? timeout = null) where T : Exception
{
    using var client = new HttpClient(new Respond(send));
    try
    {
        await DownloadUpdateAsync(info, _ => { }, token, client, directory.FullName, timeout);
        throw new Exception($"Accepted invalid download: {scenario}");
    }
    catch (T)
    {
        Check(!directory.EnumerateFiles().Any(), scenario);
    }
}

try
{
    var release = Feed("v1.9.3", false, hash);
    var mirror = Feed("v1.9.3", true, hash);
    Check(ParseStableVersion("v1.9.3-Force", out var force) == "1.9.3" && force, "forced release");
    Check(ParseStableVersion("v1.9.4-beta", out _) is null, "ignore beta");
    Check(ParseStableVersion("v1.99999999999", out _) is null, "version overflow");
    Check(IsNewerVersion("1.9.3.1", "1.9.3") && !IsNewerVersion("1.9.3", "1.9.3.0"), "four part versions");
    Check((await Lookup(release, mirror)).Candidate?.Url == update.Url, "prefer GitHub");
    Check((await Lookup("invalid json", mirror)).Candidate?.Url == "https://cnb.cool/download/setup", "mirror fallback");
    Check(!(await Lookup(null, null)).Succeeded, "both offline");
    var repaired = (await Lookup(Feed("v1.9.3", false, null), mirror)).Candidate;
    Check(repaired is { CanDownload: true, Notes: "GitHub", Url: "https://cnb.cool/download/setup" }, "missing digest");
    Check((await Lookup(Feed("v1.9.4", false, null), mirror)).Candidate is { CanDownload: false }, "different tags");
    Check((await Lookup(Feed("v1.9.3", false, new string('0', 64), "http://github.com"), mirror))
        .Candidate is { CanDownload: false }, "inconsistent digests");

    var requests = 0;
    await Reject<InvalidOperationException>(update with { Url = "http://github.com/test" }, _ =>
        { requests++; return Package(bytes); }, "initial URL");
    Check(requests == 0, "no request to invalid initial URL");
    await Reject<InvalidOperationException>(update, _ =>
        { requests++; return Redirect("https://untrusted.invalid/setup"); }, "redirect");
    Check(requests == 1, "check every redirect before sending");
    await Reject<InvalidOperationException>(update, _ => Redirect("/loop"), "redirect limit");
    await Reject<InvalidOperationException>(update, _ => Package([1, 2]), "size mismatch");
    await Reject<InvalidOperationException>(update with { Size = 0 }, _ => Package([]), "empty file");
    await Reject<InvalidOperationException>(update with { Sha256 = new string('0', 64) }, _ => Package(bytes), "digest mismatch");
    await Reject<HttpRequestException>(update, _ => new(HttpStatusCode.PartialContent), "partial response");
    await Reject<TimeoutException>(update, _ => new() { Content = new StreamContent(new BlockedBody()) },
        "response body deadline", timeout: TimeSpan.FromMilliseconds(150));
    using var cancel = new CancellationTokenSource();
    await Reject<OperationCanceledException>(update, _ => new() { Content = new StreamContent(new BlockedBody(cancel)) },
        "cancel response body", cancel.Token);

    var progress = new List<double>();
    using var success = new HttpClient(new Respond(request => request.RequestUri!.Host == "github.com"
        ? Redirect("https://release-assets.githubusercontent.com/setup") : Package(bytes)));
    var file = await DownloadUpdateAsync(update, progress.Add, default, success, directory.FullName);
    Check(File.ReadAllBytes(file).SequenceEqual(bytes) && directory.EnumerateFiles().Count() == 1, "verified setup");
    Check(progress.SequenceEqual([1d]), "completion after verification");
    var saved = new DaemonConnection(Guid.NewGuid(), "Test", "https://example.test/Service", "fixture-secret", false, false);
    var key = saved.ApiKey;
    Check(!saved.NeedsCredentialReview(new("https://EXAMPLE.test:443/Service/"), key), "same endpoint");
    Check(saved.NeedsCredentialReview(new("https://example.test/service"), key), "case-sensitive path");
    Check(saved.NeedsCredentialReview(new("https://example.test:8443/Service"), key), "different port");
    Check(saved.NeedsCredentialReview(new("http://example.test/Service"), key), "cleartext");
    Check(saved.NeedsCredentialReview(new("https://other.test/Service"), key), "new host");
    Check(!saved.NeedsCredentialReview(new("https://other.test"), "replacement"), "new credential");
    Check(!saved.ToString().Contains(key), "credential excluded from diagnostics");
    DaemonConnection.ValidateSaved([saved]);
    foreach (var invalid in new[] { saved, saved with { Id = Guid.Empty }, saved with { Id = Guid.NewGuid(), ApiKey = "" },
        saved with { Id = Guid.NewGuid(), Kind = "unknown" }, null! })
    {
        try
        {
            DaemonConnection.ValidateSaved([saved, invalid]);
            throw new InvalidOperationException("invalid stored record accepted");
        }
        catch (InvalidDataException) { passed++; }
    }
    Check(ResourceTarget.FromCore("paper-1.21.4-232.jar") == new ResourceTarget("1.21.4", "paper", "plugin"), "Paper target");
    Check(ResourceTarget.FromCore("NeoForge-21.4.10.jar") == new ResourceTarget("", "neoforge", "mod"), "not a Minecraft version");
    Check(ResourceTarget.FromCore("fabric-server-mc.1.21.4-loader.0.16.10.jar") ==
        new ResourceTarget("1.21.4", "fabric", "mod"), "Fabric target");
    Check(ResourceTarget.FromCore("vanilla-26.1.jar") == new ResourceTarget("26.1", "vanilla", "datapack"), "vanilla target");
    Check(ServerCore.ValidVersion("1.21.4") && !ServerCore.ValidVersion("1.21/../") && !ServerCore.ValidVersion("1.21\n"), "version path");
    Check(ServerCore.ValidDownloadName("Paper-1.21.4.jar") && !ServerCore.ValidDownloadName("../test.jar") &&
        !ServerCore.ValidDownloadName(@"..\test.jar") && !ServerCore.ValidDownloadName("file.bat"), "remote core filename");
    Check(!ServerCore.ValidSource("https://example.com/core", "abc") &&
        !ServerCore.ValidSource("http://example.com/core", hash) &&
        !ServerCore.ValidSource("https://user@example.com/core", hash), "download constraints");
    object Build(int id, string channel, string host) => new
    {
        id, channel, downloads = new Dictionary<string, object>
        {
            ["server:default"] = new { url = $"https://{host}/build/{id}", checksums = new { sha256 = hash } },
        },
    };
    var builds = JsonSerializer.SerializeToElement(new[] {
        Build(1, "STABLE", "fill-data.papermc.io"), Build(4, "ALPHA", "fill-data.papermc.io"),
        Build(3, "STABLE", "other.example"), Build(2, "STABLE", "fill-data.papermc.io")
    });
    Check(ServerCore.SelectPaperBuild("1.21.4", builds) ==
        new ServerCore("paper-1.21.4.jar", "https://fill-data.papermc.io/build/2", hash), "latest stable Paper download");
    SchemaInstallation Panel(string id, char digest) => new(
        new SchemaPluginMetadata(id, id, "1.0.0", "", "yaml", 2, [], "", "", null), new string(digest, 64), null, "test");
    var chunky = Panel("rolithax.chunky", 'a');
    var luck = Panel("rolithax.luckperms", 'b');
    var other = Guid.NewGuid();
    var index = Path.Combine(directory.FullName, "library.json");
    File.WriteAllText(index, JsonSerializer.Serialize(new
    {
        installations = new[] { chunky, luck },
        bindings = new[] { new { connectionId = saved.Id, serverId = "1", pluginId = luck.Metadata.Id,
            digest = luck.Digest, grants = new[] { "info" } } },
    }, JsonSerializerOptions.Web));
    var library = new SchemaLibrary(directory.FullName);
    Check(library.Binding(saved.Id, "1")?.Installation.Digest == luck.Digest, "legacy active panel");
    library.Bind(saved.Id, "2", luck, ["group-info"]);
    library.Bind(other, "1", chunky, ["progress"]);
    library.Bind(saved.Id, "1", chunky, ["selection", "selection"]);
    library = new SchemaLibrary(directory.FullName);
    Check(library.Binding(saved.Id, "1")?.Binding.Grants is ["selection"], "remember last panel across restart");
    Check(library.Binding(saved.Id, "1", luck.Metadata.Id)?.Binding.Grants is ["info"], "retain previous panel grants");
    library.SelectBuiltIn(saved.Id, "1");
    library = new SchemaLibrary(directory.FullName);
    Check(library.Binding(saved.Id, "1") is null, "built-in remains active after reopening");
    Check(library.Binding(saved.Id, "1", chunky.Metadata.Id)?.Binding.Grants is ["selection"], "switch to built-in keeps grants");
    Check(library.Binding(saved.Id, "2")?.Binding.Grants is ["group-info"] &&
        library.Binding(other, "1")?.Binding.Grants is ["progress"], "grants isolated by connection and instance");
    library.Bind(saved.Id, "1", luck, []);
    Check(library.Binding(saved.Id, "1")?.Binding.Grants is [], "read-only mode revokes previous grants");
    library.Uninstall(luck);
    Check(library.Binding(saved.Id, "1") is null && library.Binding(saved.Id, "2", luck.Metadata.Id) is null,
        "uninstall forgets active and inactive grants");
    Check(library.Binding(saved.Id, "1", chunky.Metadata.Id)?.Binding.Grants is ["selection"], "uninstall keeps unrelated grants");
    try
    {
        library.Bind(saved.Id, "1", chunky with { Digest = new string('c', 64) }, ["start"]);
        throw new InvalidOperationException("changed package reused grants");
    }
    catch (InvalidDataException) { passed++; }
    Console.WriteLine($"Windows update, connection, server and Schema checks passed: {passed}");
}
finally
{
    directory.Delete(recursive: true);
}

sealed class Respond(Func<HttpRequestMessage, HttpResponseMessage> respond) : HttpMessageHandler
{
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token) =>
        Task.FromResult(respond(request));
}

sealed class BlockedBody(CancellationTokenSource? caller = null) : MemoryStream
{
    public override long Length => 10;
    public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken token = default)
    {
        caller?.Cancel();
        await Task.Delay(TimeSpan.FromSeconds(3), token);
        return 0;
    }
}
