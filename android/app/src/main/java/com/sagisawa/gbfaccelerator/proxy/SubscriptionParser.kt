package com.sagisawa.gbfaccelerator.proxy

import java.io.IOException

object SubscriptionParser {

    private val reservedNames = setOf(
        "gbf-core",
        "gbf",
        "direct",
        "reject",
        "reject-drop",
        "pass",
        "global",
        "compatible",
        "gbf-upstream",
        "gbf-upstream-auto"
    )

    private val topLevelKeyRegex = Regex("^([A-Za-z0-9_.-]+)\\s*:(.*)$")
    private val dashLineRegex = Regex("^(\\s*)-(\\s|$)")

    fun parse(
        content: String,
        fetchUrl: (String) -> String = { throw IOException("provider fetch unavailable") }
    ): ParsedSubscription {
        val text = content.replace("\uFEFF", "").trim()
        if (text.isEmpty()) return ParsedSubscription(emptyList(), listOf("订阅内容为空"))
        val warnings = mutableListOf<String>()
        if (looksLikeClashYaml(text)) {
            return parseClashYaml(text, fetchUrl, warnings, 0)
        }
        if (!text.contains("://")) {
            val decoded = EncodingUtils.decodeBase64Flexible(text)?.trim()
            if (!decoded.isNullOrEmpty()) {
                if (looksLikeClashYaml(decoded)) {
                    return parseClashYaml(decoded, fetchUrl, warnings, 0)
                }
                if (decoded.contains("://")) {
                    return parseLinks(decoded, warnings)
                }
            }
        }
        if (text.contains("://")) {
            return parseLinks(text, warnings)
        }
        return ParsedSubscription(emptyList(), warnings + "无法识别的订阅格式")
    }

    private fun looksLikeClashYaml(text: String): Boolean {
        return Regex("(?m)^\\s*(proxies|proxy-providers)\\s*:").containsMatchIn(text)
    }

    private fun parseClashYaml(
        text: String,
        fetchUrl: (String) -> String,
        warnings: MutableList<String>,
        depth: Int
    ): ParsedSubscription {
        val usedNames = mutableSetOf<String>()
        val nodes = mutableListOf<ProxyNode>()
        val proxyBlock = extractTopLevelBlock(text, "proxies")
        val items = splitListItems(proxyBlock)
        for ((index, item) in items.withIndex()) {
            val rawName = extractTopLevelValue(item, "name")?.let { parseScalar(it) }?.trim().orEmpty()
            val type = extractTopLevelValue(item, "type")?.let { parseScalar(it) }?.trim().orEmpty()
                .ifBlank { "unknown" }
            val baseName = rawName.ifBlank { "node-${index + 1}" }
            val finalName = uniqueName(baseName, usedNames)
            val finalItem = if (finalName != rawName) {
                renameProxyItem(item, finalName)
            } else {
                item
            }
            nodes.add(ProxyNode(finalName, type, finalItem.joinToString("\n").trimEnd()))
        }

        if (depth < 2) {
            val providerBlock = extractTopLevelBlock(text, "proxy-providers")
            for (url in extractProviderUrls(providerBlock)) {
                try {
                    val providerText = fetchUrl(url)
                    val providerParsed = if (looksLikeClashYaml(providerText)) {
                        parseClashYaml(providerText, fetchUrl, warnings, depth + 1)
                    } else {
                        val decoded = EncodingUtils.decodeBase64Flexible(providerText)
                        if (!decoded.isNullOrBlank() && looksLikeClashYaml(decoded)) {
                            parseClashYaml(decoded, fetchUrl, warnings, depth + 1)
                        } else {
                            ParsedSubscription(emptyList(), listOf("provider 内容不是 Clash YAML"))
                        }
                    }
                    warnings.addAll(providerParsed.warnings)
                    for (node in providerParsed.nodes) {
                        val finalName = uniqueName(node.name, usedNames)
                        val yaml = if (finalName != node.name) {
                            renameProxyItem(node.yaml.lines(), finalName).joinToString("\n")
                        } else {
                            node.yaml
                        }
                        nodes.add(node.copy(name = finalName, yaml = yaml))
                    }
                } catch (e: Throwable) {
                    warnings.add("获取 proxy-provider 失败: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
        if (nodes.isEmpty()) {
            warnings.add("未在 Clash 配置中找到 proxies 节点")
        }
        return ParsedSubscription(nodes, warnings)
    }

    private fun parseLinks(text: String, warnings: MutableList<String>): ParsedSubscription {
        val usedNames = mutableSetOf<String>()
        val nodes = mutableListOf<ProxyNode>()
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parsed = V2RayLinkParser.parse(line)
            if (parsed == null) {
                warnings.add("跳过不支持的链接: ${line.take(48)}")
                continue
            }
            val finalName = uniqueName(parsed.name, usedNames)
            val yaml = if (finalName != parsed.name) {
                renameProxyItem(parsed.yaml.lines(), finalName).joinToString("\n")
            } else {
                parsed.yaml
            }
            nodes.add(ProxyNode(finalName, parsed.type, yaml))
        }
        if (nodes.isEmpty()) {
            warnings.add("未解析到可用节点")
        }
        return ParsedSubscription(nodes, warnings)
    }

    private fun uniqueName(baseName: String, used: MutableSet<String>): String {
        var base = baseName.replace(Regex("[\\r\\n]+"), " ").trim().ifBlank { "node" }
        if (base.length > 120) base = base.take(120)
        var candidate = base
        var index = 2
        while (candidate.lowercase() in reservedNames || candidate in used) {
            candidate = "$base ($index)"
            index++
        }
        used.add(candidate)
        return candidate
    }

    private fun extractTopLevelBlock(text: String, key: String): List<String> {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var startIndex = -1
        var inlineValue = ""
        for (index in lines.indices) {
            val match = topLevelKeyRegex.matchEntire(lines[index]) ?: continue
            if (match.groupValues[1] == key) {
                startIndex = index
                inlineValue = match.groupValues[2].trim()
                break
            }
        }
        if (startIndex < 0) return emptyList()
        if (inlineValue.isNotEmpty() && !inlineValue.startsWith("#")) {
            return emptyList()
        }
        val out = mutableListOf<String>()
        for (index in startIndex + 1 until lines.size) {
            val line = lines[index]
            if (line.isBlank()) {
                out.add(line)
                continue
            }
            if (line.startsWith(" ") || line.startsWith("\t") || line.startsWith("#")) {
                out.add(line)
                continue
            }
            break
        }
        while (out.isNotEmpty() && out.last().isBlank()) {
            out.removeAt(out.size - 1)
        }
        return out
    }

    private fun splitListItems(block: List<String>): List<List<String>> {
        if (block.isEmpty()) return emptyList()
        val dashIndents = block.mapNotNull { line ->
            val match = dashLineRegex.find(line) ?: return@mapNotNull null
            match.groupValues[1].length
        }
        val dashIndent = dashIndents.minOrNull() ?: return emptyList()
        val items = mutableListOf<MutableList<String>>()
        var current: MutableList<String>? = null
        for (line in block) {
            val match = dashLineRegex.find(line)
            val indent = match?.groupValues?.get(1)?.length
            if (match != null && indent == dashIndent) {
                current = mutableListOf()
                items.add(current)
            }
            if (current != null) {
                val stripped = if (line.length >= dashIndent && line.take(dashIndent).isBlank()) {
                    line.substring(dashIndent)
                } else {
                    line
                }
                current.add(stripped)
            }
        }
        return items.map { item ->
            val copy = item.toMutableList()
            while (copy.isNotEmpty() && copy.last().isBlank()) copy.removeAt(copy.size - 1)
            copy
        }.filter { it.isNotEmpty() }
    }

    private fun extractTopLevelValue(item: List<String>, key: String): String? {
        if (item.isEmpty()) return null
        val firstTrimmed = item[0].trimStart()
        if (firstTrimmed.startsWith("-")) {
            val content = firstTrimmed.substring(1).trimStart()
            if (content.startsWith("{")) {
                return extractFlowValue(content, key)
            }
        }
        var topIndent: Int? = null
        for ((index, rawLine) in item.withIndex()) {
            val line = rawLine.trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val leading = line.length - line.trimStart().length
            val isFirstDash = index == 0 && line.trimStart().startsWith("-")
            val content = if (isFirstDash) {
                line.trimStart().substring(1).trimStart()
            } else {
                line.trimStart()
            }
            if (content.startsWith("{")) {
                return extractFlowValue(content, key)
            }
            val colon = content.indexOf(':')
            if (colon <= 0) continue
            if (isFirstDash) {
                val fieldName = content.substring(0, colon).trim()
                if (fieldName == key) {
                    return content.substring(colon + 1).trim()
                }
                continue
            }
            if (topIndent == null) {
                topIndent = leading
            }
            if (leading == topIndent) {
                val fieldName = content.substring(0, colon).trim()
                if (fieldName == key) {
                    return content.substring(colon + 1).trim()
                }
            }
        }
        return null
    }

    private fun extractFlowValue(flow: String, key: String): String? {
        val regex = Regex("(?:^|[,{])\\s*" + Regex.escape(key) + "\\s*:\\s*([^,}]+)")
        val match = regex.find(flow) ?: return null
        return match.groupValues[1].trim()
    }

    private fun renameProxyItem(item: List<String>, newName: String): List<String> {
        if (item.isEmpty()) return item
        val firstTrimmed = item[0].trimStart()
        if (firstTrimmed.startsWith("-") && firstTrimmed.substring(1).trimStart().startsWith("{")) {
            val regex = Regex("(name\\s*:\\s*)([^,}]+)")
            val match = regex.find(item[0])
            val updated = if (match != null) {
                item[0].replaceRange(match.range, match.groupValues[1] + YamlWriter.quote(newName))
            } else {
                item[0]
            }
            return listOf(updated) + item.drop(1)
        }
        val regex = Regex("^(\\s*(?:-\\s+)?name\\s*:\\s*).*$")
        var replaced = false
        return item.map { line ->
            if (!replaced) {
                val match = regex.matchEntire(line)
                if (match != null) {
                    replaced = true
                    match.groupValues[1] + YamlWriter.quote(newName)
                } else {
                    line
                }
            } else {
                line
            }
        }
    }

    private fun extractProviderUrls(block: List<String>): List<String> {
        val urls = mutableListOf<String>()
        val regex = Regex("^\\s*(?:-\\s+)?url\\s*:\\s*(.+)$")
        for (line in block) {
            val match = regex.matchEntire(line.trimEnd()) ?: continue
            val value = parseScalar(match.groupValues[1]).trim()
            if (value.startsWith("http://") || value.startsWith("https://")) {
                if (value !in urls) urls.add(value)
            }
        }
        return urls
    }

    private fun parseScalar(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        if (value.startsWith("\"")) {
            val builder = StringBuilder()
            var index = 1
            while (index < value.length) {
                val ch = value[index]
                if (ch == '\\' && index + 1 < value.length) {
                    val next = value[index + 1]
                    builder.append(
                        when (next) {
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            '"' -> '"'
                            '\\' -> '\\'
                            else -> next
                        }
                    )
                    index += 2
                    continue
                }
                if (ch == '"') break
                builder.append(ch)
                index++
            }
            return builder.toString()
        }
        if (value.startsWith("'")) {
            val end = value.indexOf('\'', 1)
            val body = if (end > 0) value.substring(1, end) else value.substring(1)
            return body.replace("''", "'")
        }
        val commentIndex = value.indexOf(" #")
        return (if (commentIndex >= 0) value.substring(0, commentIndex) else value).trim()
    }
}
