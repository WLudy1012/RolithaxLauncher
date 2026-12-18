package com.wludy.rolithax.launcher.data.resources

/** 把 CurseForge 的 HTML / Modrinth 的 Markdown 详情转为可读纯文本，详情页不渲染远程 HTML。 */
internal fun cleanResourceDescription(value: String?): String {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return ""
    var text = raw
        .replace(Regex("(?i)<script[^>]*>.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("(?i)<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|div|li|h[1-6]|tr|blockquote)>"), "\n")
        .replace(Regex("(?i)<li[^>]*>"), "• ")
        .replace(Regex("<[^>]+>"), "")
    text = decodeHtmlEntities(text)
    text = text
        .replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        .replace(Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)"), "$1 ($2)")
        .replace(Regex("(?m)^#{1,6}\\s+"), "")
        .replace(Regex("(?m)^\\s*>\\s?"), "")
        .replace(Regex("`{1,3}"), "")
        .replace(Regex("(\\*\\*|__)(.+?)\\1"), "$2")
        .replace(Regex("(?m)^\\s*[-*+]\\s+"), "• ")
        .replace(Regex("\\r\\n?"), "\n")
        .replace(Regex("[ \\t]+\\n"), "\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
    return text.take(20_000)
}

private fun decodeHtmlEntities(value: String): String {
    var text = value
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
    text = Regex("&#(x?[0-9a-fA-F]+);").replace(text) { match ->
        val body = match.groupValues[1]
        val code = if (body.startsWith("x", ignoreCase = true)) body.drop(1).toIntOrNull(16) else body.toIntOrNull()
        code?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: match.value
    }
    return text
}
