package com.sagisawa.gbfaccelerator.proxy

import java.io.ByteArrayOutputStream
import java.util.Base64

internal object EncodingUtils {

    fun decodeBase64Flexible(text: String): String? {
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.isEmpty()) return null
        val normalized = compact.replace('-', '+').replace('_', '/')
        val pad = (4 - normalized.length % 4) % 4
        val padded = normalized + "=".repeat(pad)
        return try {
            val bytes = Base64.getDecoder().decode(padded)
            String(bytes, Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val out = ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch == '%' && index + 2 < value.length) {
                val hex = value.substring(index + 1, index + 3).toIntOrNull(16)
                if (hex != null) {
                    out.write(hex)
                    index += 3
                    continue
                }
            }
            out.write(ch.toString().toByteArray(Charsets.UTF_8))
            index++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    fun parseBool(value: String?): Boolean {
        val v = value?.trim()?.lowercase() ?: return false
        return v == "1" || v == "true" || v == "yes" || v == "on"
    }

    fun splitList(value: String?): List<String>? {
        if (value.isNullOrBlank()) return null
        val list = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return list.ifEmpty { null }
    }
}
