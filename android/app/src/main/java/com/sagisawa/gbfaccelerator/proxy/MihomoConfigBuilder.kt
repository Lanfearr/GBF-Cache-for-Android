package com.sagisawa.gbfaccelerator.proxy

object MihomoConfigBuilder {

    const val LOCAL_MIXED_PORT = 17890
    const val GROUP_UPSTREAM = "GBF-Upstream"
    const val GROUP_AUTO = "GBF-Upstream-Auto"

    private val topLevelKeyRegex = Regex("^([A-Za-z0-9_.-]+)\\s*:.*$")

    fun build(
        baseConfig: String,
        nodes: List<ProxyNode>,
        proxyActive: Boolean,
        routeAllTraffic: Boolean
    ): String {
        if (!proxyActive || nodes.isEmpty()) return baseConfig

        val normalized = baseConfig.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        val header = mutableListOf<String>()
        val sections = mutableListOf<Pair<String, MutableList<String>>>()
        var currentKey: String? = null
        var currentLines: MutableList<String>? = null
        for (line in lines) {
            val match = topLevelKeyRegex.matchEntire(line)
            if (match != null) {
                currentKey = match.groupValues[1]
                currentLines = mutableListOf(line)
                sections.add(currentKey to currentLines)
            } else if (currentLines != null) {
                currentLines.add(line)
            } else {
                header.add(line)
            }
        }

        val output = mutableListOf<String>()
        output.addAll(header)
        output.add("unified-delay: true")

        val hasProxies = sections.any { it.first == "proxies" }
        val hasGroups = sections.any { it.first == "proxy-groups" }
        val hasRules = sections.any { it.first == "rules" }

        for ((key, sectionLines) in sections) {
            when (key) {
                "proxies" -> output.addAll(buildProxies(nodes))
                "proxy-groups" -> output.addAll(buildGroups(nodes))
                "rules" -> output.addAll(buildRules(sectionLines, routeAllTraffic))
                else -> output.addAll(sectionLines)
            }
        }
        if (!hasProxies) output.addAll(buildProxies(nodes))
        if (!hasGroups) output.addAll(buildGroups(nodes))
        if (!hasRules) output.addAll(buildRules(emptyList(), routeAllTraffic))

        return output.joinToString("\n")
    }

    private fun buildProxies(nodes: List<ProxyNode>): List<String> {
        val out = mutableListOf<String>()
        out.add("proxies:")
        val gbfCore = linkedMapOf<String, Any?>(
            "name" to "gbf-core",
            "type" to "http",
            "server" to "127.0.0.1",
            "port" to 8124
        )
        out.addAll(YamlWriter.blockList(listOf(YamlWriter.proxyItem(gbfCore)), 2))
        out.addAll(
            YamlWriter.blockList(
                nodes.map { node ->
                    val trimmed = node.yaml.trim()
                    if (trimmed.startsWith("-")) trimmed else "- $trimmed"
                },
                2
            )
        )
        return out
    }

    private fun buildGroups(nodes: List<ProxyNode>): List<String> {
        val out = mutableListOf<String>()
        out.add("proxy-groups:")
        out.add("  - name: GBF")
        out.add("    type: select")
        out.add("    proxies:")
        out.add("      - gbf-core")
        out.add("      - DIRECT")
        out.add("  - name: $GROUP_AUTO")
        out.add("    type: url-test")
        out.add("    url: \"https://www.gstatic.com/generate_204\"")
        out.add("    interval: 60")
        out.add("    timeout: 5000")
        out.add("    tolerance: 50")
        out.add("    lazy: false")
        out.add("    proxies:")
        for (node in nodes) {
            out.add("      - ${YamlWriter.quote(node.name)}")
        }
        out.add("  - name: $GROUP_UPSTREAM")
        out.add("    type: select")
        out.add("    proxies:")
        out.add("      - $GROUP_AUTO")
        for (node in nodes) {
            out.add("      - ${YamlWriter.quote(node.name)}")
        }
        return out
    }

    private fun buildRules(originalRules: List<String>, routeAllTraffic: Boolean): List<String> {
        val out = mutableListOf<String>()
        out.add("rules:")
        out.add("  - SRC-IP-CIDR,127.0.0.1/32,$GROUP_UPSTREAM,no-resolve")
        for (line in originalRules.drop(1)) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#")) continue
            val rule = trimmed.removePrefix("-").trim()
            if (rule.startsWith("MATCH,")) continue
            out.add(line.trimEnd())
        }
        out.add(if (routeAllTraffic) "  - MATCH,$GROUP_UPSTREAM" else "  - MATCH,DIRECT")
        return out
    }
}
