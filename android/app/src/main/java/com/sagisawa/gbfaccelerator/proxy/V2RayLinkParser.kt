package com.sagisawa.gbfaccelerator.proxy

import org.json.JSONObject

object V2RayLinkParser {

    private data class LinkParts(
        val body: String,
        val name: String,
        val query: Map<String, String>
    )

    fun parse(link: String): ProxyNode? {
        val trimmed = link.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        val parsed: Map<String, Any?> = when {
            lower.startsWith("vmess://") -> parseVmess(trimmed.substring("vmess://".length))
            lower.startsWith("vless://") -> parseVless(trimmed.substring("vless://".length))
            lower.startsWith("trojan://") -> parseTrojan(trimmed.substring("trojan://".length))
            lower.startsWith("ss://") -> parseShadowsocks(trimmed.substring("ss://".length))
            lower.startsWith("hysteria2://") -> parseHysteria2(trimmed.substring("hysteria2://".length))
            lower.startsWith("hy2://") -> parseHysteria2(trimmed.substring("hy2://".length))
            lower.startsWith("tuic://") -> parseTuic(trimmed.substring("tuic://".length))
            else -> null
        } ?: return null
        val map = parsed.toMutableMap()
        val name = (map["name"] as? String)?.trim().orEmpty().ifBlank {
            val server = map["server"] as? String ?: "node"
            val port = map["port"]?.toString() ?: ""
            if (port.isBlank()) server else "$server:$port"
        }
        map["name"] = name
        val type = (map["type"] as? String) ?: "unknown"
        return ProxyNode(name, type, YamlWriter.proxyItem(map))
    }

    private fun splitLink(raw: String): LinkParts {
        val hashIndex = raw.indexOf('#')
        val name = if (hashIndex >= 0) {
            EncodingUtils.percentDecode(raw.substring(hashIndex + 1))
        } else {
            ""
        }
        val withoutFragment = if (hashIndex >= 0) raw.substring(0, hashIndex) else raw
        val queryIndex = withoutFragment.indexOf('?')
        val body = if (queryIndex >= 0) withoutFragment.substring(0, queryIndex) else withoutFragment
        val query = if (queryIndex >= 0) parseQuery(withoutFragment.substring(queryIndex + 1)) else emptyMap()
        return LinkParts(body, name, query)
    }

    private fun parseQuery(query: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (query.isBlank()) return result
        for (part in query.split('&')) {
            if (part.isBlank()) continue
            val index = part.indexOf('=')
            val key = if (index >= 0) part.substring(0, index) else part
            val value = if (index >= 0) part.substring(index + 1) else ""
            result[EncodingUtils.percentDecode(key).lowercase()] = EncodingUtils.percentDecode(value)
        }
        return result
    }

    private data class Authority(
        val userInfo: String,
        val host: String,
        val port: Int
    )

    private fun parseAuthority(authority: String): Authority? {
        val atIndex = authority.lastIndexOf('@')
        val userInfo = if (atIndex >= 0) authority.substring(0, atIndex) else ""
        val hostPort = if (atIndex >= 0) authority.substring(atIndex + 1) else authority
        val cleanedHostPort = hostPort.trim().trimEnd('/')
        if (cleanedHostPort.isEmpty()) return null
        val host: String
        val portText: String
        if (cleanedHostPort.startsWith("[")) {
            val end = cleanedHostPort.indexOf(']')
            if (end < 0) return null
            host = cleanedHostPort.substring(1, end)
            portText = cleanedHostPort.substring(end + 1).trimStart(':')
        } else {
            val colon = cleanedHostPort.lastIndexOf(':')
            if (colon < 0) return null
            host = cleanedHostPort.substring(0, colon)
            portText = cleanedHostPort.substring(colon + 1)
        }
        val port = portText.toIntOrNull() ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        return Authority(userInfo, host, port)
    }

    private fun parseVmess(payload: String): Map<String, Any?>? {
        val jsonText = EncodingUtils.decodeBase64Flexible(payload) ?: return null
        val json = try {
            JSONObject(jsonText)
        } catch (_: Throwable) {
            return null
        }
        val server = json.optString("add").trim()
        val port = json.optString("port").trim().toIntOrNull()
            ?: json.optInt("port", 0).takeIf { it > 0 }
            ?: return null
        val uuid = json.optString("id").trim()
        if (server.isBlank() || uuid.isBlank()) return null
        val name = json.optString("ps").trim().ifBlank { "$server:$port" }
        val map = linkedMapOf<String, Any?>(
            "name" to name,
            "type" to "vmess",
            "server" to server,
            "port" to port,
            "uuid" to uuid,
            "alterId" to (json.optString("aid").trim().toIntOrNull() ?: json.optInt("aid", 0)),
            "cipher" to json.optString("scy").trim().ifBlank { "auto" },
            "udp" to true
        )
        val tls = json.optString("tls").trim()
        val useTls = tls.equals("tls", ignoreCase = true) || tls == "1" || tls == "true"
        val host = json.optString("host").trim()
        val sni = json.optString("sni").trim()
        if (useTls) {
            map["tls"] = true
            map["servername"] = sni.ifBlank { host }
        }
        if (EncodingUtils.parseBool(json.optString("allowInsecure")) ||
            EncodingUtils.parseBool(json.optString("skip-cert-verify"))
        ) {
            map["skip-cert-verify"] = true
        }
        json.optString("fp").trim().takeIf { it.isNotEmpty() }?.let { map["client-fingerprint"] = it }
        EncodingUtils.splitList(json.optString("alpn"))?.let { map["alpn"] = it }
        applyTransport(map, json.optString("net").trim(), host, json.optString("path").trim(), json.optString("type").trim())
        return map
    }

    private fun applyTransport(
        map: MutableMap<String, Any?>,
        networkRaw: String,
        host: String,
        path: String,
        headerType: String
    ) {
        val network = networkRaw.trim().lowercase()
        when (network) {
            "", "tcp" -> {
                if (headerType.equals("http", ignoreCase = true)) {
                    map["network"] = "http"
                    val httpOpts = linkedMapOf<String, Any?>(
                        "method" to "GET",
                        "path" to listOf(path.ifBlank { "/" })
                    )
                    if (host.isNotBlank()) {
                        httpOpts["headers"] = linkedMapOf("Host" to listOf(host))
                    }
                    map["http-opts"] = httpOpts
                }
            }
            "ws" -> {
                map["network"] = "ws"
                val wsOpts = linkedMapOf<String, Any?>("path" to path.ifBlank { "/" })
                if (host.isNotBlank()) {
                    wsOpts["headers"] = linkedMapOf("Host" to host)
                }
                map["ws-opts"] = wsOpts
            }
            "grpc" -> {
                map["network"] = "grpc"
                map["grpc-opts"] = linkedMapOf("grpc-service-name" to path)
            }
            "h2", "http" -> {
                map["network"] = "h2"
                val h2Opts = linkedMapOf<String, Any?>("path" to path.ifBlank { "/" })
                if (host.isNotBlank()) h2Opts["host"] = listOf(host)
                map["h2-opts"] = h2Opts
            }
            else -> map["network"] = network
        }
    }

    private fun parseVless(raw: String): Map<String, Any?>? {
        val parts = splitLink(raw)
        val authority = parseAuthority(parts.body) ?: return null
        val uuid = EncodingUtils.percentDecode(authority.userInfo).trim()
        if (uuid.isBlank()) return null
        val params = parts.query
        val map = linkedMapOf<String, Any?>(
            "name" to parts.name,
            "type" to "vless",
            "server" to authority.host,
            "port" to authority.port,
            "uuid" to uuid,
            "udp" to true
        )
        params["flow"]?.takeIf { it.isNotBlank() }?.let { map["flow"] = it }
        val security = params["security"]?.lowercase().orEmpty()
        val useTls = security == "tls" || security == "reality" || security == "xtls"
        val hostParam = params["host"].orEmpty()
        val sni = params["sni"] ?: params["peer"] ?: ""
        if (useTls) {
            map["tls"] = true
            map["servername"] = sni.ifBlank { hostParam }
        }
        if (EncodingUtils.parseBool(params["allowinsecure"]) ||
            EncodingUtils.parseBool(params["insecure"]) ||
            EncodingUtils.parseBool(params["skip-cert-verify"])
        ) {
            map["skip-cert-verify"] = true
        }
        params["fp"]?.takeIf { it.isNotBlank() }?.let { map["client-fingerprint"] = it }
        if (security == "reality") {
            val reality = linkedMapOf<String, Any?>()
            params["pbk"]?.takeIf { it.isNotBlank() }?.let { reality["public-key"] = it }
            params["sid"]?.takeIf { it.isNotBlank() }?.let { reality["short-id"] = it }
            if (reality.isNotEmpty()) map["reality-opts"] = reality
            if (params["fp"].isNullOrBlank()) map["client-fingerprint"] = "chrome"
        }
        EncodingUtils.splitList(params["alpn"])?.let { map["alpn"] = it }
        val network = params["type"] ?: params["network"] ?: "tcp"
        val path = params["path"] ?: params["servicename"] ?: ""
        applyTransport(map, network, hostParam, path, params["headertype"].orEmpty())
        return map
    }

    private fun parseTrojan(raw: String): Map<String, Any?>? {
        val parts = splitLink(raw)
        val authority = parseAuthority(parts.body) ?: return null
        val password = EncodingUtils.percentDecode(authority.userInfo)
        if (password.isBlank()) return null
        val params = parts.query
        val map = linkedMapOf<String, Any?>(
            "name" to parts.name,
            "type" to "trojan",
            "server" to authority.host,
            "port" to authority.port,
            "password" to password,
            "udp" to true
        )
        val sni = params["sni"] ?: params["peer"] ?: ""
        if (sni.isNotBlank()) map["sni"] = sni
        if (EncodingUtils.parseBool(params["allowinsecure"]) ||
            EncodingUtils.parseBool(params["insecure"]) ||
            EncodingUtils.parseBool(params["skip-cert-verify"])
        ) {
            map["skip-cert-verify"] = true
        }
        params["fp"]?.takeIf { it.isNotBlank() }?.let { map["client-fingerprint"] = it }
        EncodingUtils.splitList(params["alpn"])?.let { map["alpn"] = it }
        val network = params["type"] ?: params["network"] ?: "tcp"
        val path = params["path"] ?: params["servicename"] ?: ""
        applyTransport(map, network, params["host"].orEmpty(), path, params["headertype"].orEmpty())
        return map
    }

    private fun parseShadowsocks(raw: String): Map<String, Any?>? {
        val parts = splitLink(raw)
        var body = parts.body
        val query = parts.query
        val atIndex = body.lastIndexOf('@')
        val method: String
        val password: String
        val authority: Authority
        if (atIndex >= 0) {
            val userInfo = body.substring(0, atIndex)
            val hostPort = body.substring(atIndex + 1)
            val decodedUser = if (userInfo.contains(':')) {
                EncodingUtils.percentDecode(userInfo)
            } else {
                EncodingUtils.decodeBase64Flexible(userInfo) ?: EncodingUtils.percentDecode(userInfo)
            }
            val colon = decodedUser.indexOf(':')
            if (colon <= 0) return null
            method = decodedUser.substring(0, colon)
            password = decodedUser.substring(colon + 1)
            authority = parseAuthority("@$hostPort") ?: return null
        } else {
            val decoded = EncodingUtils.decodeBase64Flexible(body.trimEnd('/')) ?: return null
            val decodedAt = decoded.lastIndexOf('@')
            if (decodedAt < 0) return null
            val credentials = decoded.substring(0, decodedAt)
            val hostPort = decoded.substring(decodedAt + 1)
            val colon = credentials.indexOf(':')
            if (colon <= 0) return null
            method = credentials.substring(0, colon)
            password = credentials.substring(colon + 1)
            authority = parseAuthority("@$hostPort") ?: return null
        }
        val map = linkedMapOf<String, Any?>(
            "name" to parts.name,
            "type" to "ss",
            "server" to authority.host,
            "port" to authority.port,
            "cipher" to method,
            "password" to password,
            "udp" to true
        )
        val pluginRaw = query["plugin"]?.takeIf { it.isNotBlank() }
        if (pluginRaw != null) {
            val segments = pluginRaw.split(';').map { it.trim() }.filter { it.isNotEmpty() }
            if (segments.isNotEmpty()) {
                val pluginName = segments[0]
                val kv = LinkedHashMap<String, String>()
                var hasTlsFlag = false
                for (segment in segments.drop(1)) {
                    val eq = segment.indexOf('=')
                    if (eq > 0) {
                        kv[segment.substring(0, eq).lowercase()] = segment.substring(eq + 1)
                    } else if (segment.equals("tls", ignoreCase = true)) {
                        hasTlsFlag = true
                    }
                }
                when {
                    pluginName.startsWith("obfs", ignoreCase = true) ||
                        pluginName.startsWith("simple-obfs", ignoreCase = true) -> {
                        map["plugin"] = "obfs"
                        val opts = linkedMapOf<String, Any?>(
                            "mode" to (kv["obfs"] ?: kv["mode"] ?: "http")
                        )
                        (kv["obfs-host"] ?: kv["host"])?.takeIf { it.isNotBlank() }?.let { opts["host"] = it }
                        map["plugin-opts"] = opts
                    }
                    pluginName.startsWith("v2ray-plugin", ignoreCase = true) -> {
                        map["plugin"] = "v2ray-plugin"
                        val opts = linkedMapOf<String, Any?>(
                            "mode" to (kv["mode"] ?: "websocket")
                        )
                        kv["host"]?.takeIf { it.isNotBlank() }?.let { opts["host"] = it }
                        kv["path"]?.takeIf { it.isNotBlank() }?.let { opts["path"] = it }
                        if (hasTlsFlag || kv["tls"] == "true" || kv["tls"] == "1") opts["tls"] = true
                        map["plugin-opts"] = opts
                    }
                    else -> {
                        map["plugin"] = pluginName
                        if (kv.isNotEmpty()) map["plugin-opts"] = LinkedHashMap<String, Any?>(kv)
                    }
                }
            }
        }
        return map
    }

    private fun parseHysteria2(raw: String): Map<String, Any?>? {
        val parts = splitLink(raw)
        val authority = parseAuthority(parts.body) ?: return null
        val params = parts.query
        val password = params["auth"]?.takeIf { it.isNotBlank() }
            ?: EncodingUtils.percentDecode(authority.userInfo).takeIf { it.isNotBlank() }
            ?: return null
        val map = linkedMapOf<String, Any?>(
            "name" to parts.name,
            "type" to "hysteria2",
            "server" to authority.host,
            "port" to authority.port,
            "password" to password,
            "udp" to true
        )
        (params["sni"] ?: params["peer"])?.takeIf { it.isNotBlank() }?.let { map["sni"] = it }
        if (EncodingUtils.parseBool(params["insecure"]) ||
            EncodingUtils.parseBool(params["allowinsecure"]) ||
            EncodingUtils.parseBool(params["skip-cert-verify"])
        ) {
            map["skip-cert-verify"] = true
        }
        params["obfs"]?.takeIf { it.isNotBlank() && !it.equals("none", true) }?.let { map["obfs"] = it }
        (params["obfs-password"] ?: params["obfs_password"])?.takeIf { it.isNotBlank() }?.let {
            map["obfs-password"] = it
        }
        params["up"]?.takeIf { it.isNotBlank() }?.let { map["up"] = it }
        params["down"]?.takeIf { it.isNotBlank() }?.let { map["down"] = it }
        EncodingUtils.splitList(params["alpn"])?.let { map["alpn"] = it }
        return map
    }

    private fun parseTuic(raw: String): Map<String, Any?>? {
        val parts = splitLink(raw)
        val authority = parseAuthority(parts.body) ?: return null
        val decodedUser = EncodingUtils.percentDecode(authority.userInfo)
        val colon = decodedUser.indexOf(':')
        val uuid: String
        val password: String
        if (colon >= 0) {
            uuid = decodedUser.substring(0, colon)
            password = decodedUser.substring(colon + 1)
        } else {
            uuid = decodedUser
            password = ""
        }
        if (uuid.isBlank()) return null
        val params = parts.query
        val map = linkedMapOf<String, Any?>(
            "name" to parts.name,
            "type" to "tuic",
            "server" to authority.host,
            "port" to authority.port,
            "uuid" to uuid,
            "password" to password,
            "udp" to true
        )
        (params["sni"] ?: params["peer"])?.takeIf { it.isNotBlank() }?.let { map["sni"] = it }
        if (EncodingUtils.parseBool(params["allowinsecure"]) ||
            EncodingUtils.parseBool(params["insecure"]) ||
            EncodingUtils.parseBool(params["skip-cert-verify"])
        ) {
            map["skip-cert-verify"] = true
        }
        EncodingUtils.splitList(params["alpn"])?.let { map["alpn"] = it }
        (params["congestion-controller"] ?: params["congestion_controller"])?.takeIf { it.isNotBlank() }?.let {
            map["congestion-controller"] = it
        }
        (params["udp-relay-mode"] ?: params["udp_relay_mode"])?.takeIf { it.isNotBlank() }?.let {
            map["udp-relay-mode"] = it
        }
        if (EncodingUtils.parseBool(params["reduce-rtt"]) || EncodingUtils.parseBool(params["reduce_rtt"])) {
            map["reduce-rtt"] = true
        }
        return map
    }
}
