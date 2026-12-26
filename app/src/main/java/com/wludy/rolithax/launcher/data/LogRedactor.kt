package com.wludy.rolithax.launcher.data

internal object LogRedactor {
    private val payload = Regex("""(?i)mslxp1:[^\s"'<>]+""")
    private val header = Regex("""(?i)\b(authorization|cookie|set-cookie)["']?\s*[:=][^\r\n]*""")
    private val bearer = Regex("""(?i)\bBearer\s+[^\s"'<>]+""")
    private val secret = Regex(
        """(?i)((?:x-)?api[_-]?key|previousApiKey|(?:access[_-]?|refresh[_-]?|session[_-]?)?token|password|passwd|deviceFingerprint)["']?\s*[:=]\s*(?:"(?:[^"\\\r\n]++|\\.)*"|'[^'\r\n]*'|[^\s&"'<>]+)""",
    )
    private val url = Regex("""(?i)\b(?:https?|wss?)://[^\s"'<>]+""")
    private val windowsPath = Regex("""(?i)\b[A-Z]:\\[^\r\n<>:"|?*]*""")
    private val unixPath = Regex("""(?<![\w:])/[^\s"'<>]*""")
    private val address = Regex("""\b(?:(?:25[0-5]|2[0-4]\d|1?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|1?\d?\d)(?::\d{1,5})?\b""")

    fun sanitize(text: String): String {
        var out = header.replace(text) { it.groupValues[1] + "=***" }
        out = payload.replace(out, "<pairing>")
        out = bearer.replace(out, "Bearer ***")
        out = secret.replace(out) { it.groupValues[1] + "=***" }
        out = url.replace(out, "<url>")
        out = windowsPath.replace(out, "<path>")
        out = unixPath.replace(out, "<path>")
        return address.replace(out, "<address>")
    }
}
