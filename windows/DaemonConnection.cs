namespace Rolithax.Windows;

internal sealed record DaemonConnection(Guid Id, string Name, string Address, string ApiKey, bool AllowHttp, bool AllowSelfSigned,
    string Kind = "mslx", string NodeId = "")
{
    public bool IsThirdParty => Kind is "mcsl" or "mcsm" or "pterodactyl";

    public bool NeedsCredentialReview(Uri target, string key) =>
        string.Equals(ApiKey.Trim(), key, StringComparison.Ordinal) &&
        (!Uri.TryCreate(Address, UriKind.Absolute, out var original) || !SameEndpoint(original, target));

    public static bool SameEndpoint(Uri left, Uri right) =>
        string.Equals(left.GetLeftPart(UriPartial.Authority), right.GetLeftPart(UriPartial.Authority), StringComparison.OrdinalIgnoreCase) &&
        string.Equals(left.AbsolutePath.TrimEnd('/'), right.AbsolutePath.TrimEnd('/'), StringComparison.Ordinal);

    public static void ValidateSaved(IEnumerable<DaemonConnection> connections)
    {
        var ids = new HashSet<Guid>();
        foreach (var connection in connections)
        {
            if (connection is null || connection.Id == Guid.Empty || !ids.Add(connection.Id) ||
                string.IsNullOrWhiteSpace(connection.Address) || string.IsNullOrWhiteSpace(connection.ApiKey) ||
                connection.Name is null || connection.NodeId is null ||
                (connection.Kind != "mslx" && !connection.IsThirdParty))
                throw new InvalidDataException("连接配置不完整或标识重复。");
        }
    }

    public override string ToString() => $"{Kind} ({Id})";
}
