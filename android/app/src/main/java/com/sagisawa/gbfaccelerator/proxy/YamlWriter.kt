package com.sagisawa.gbfaccelerator.proxy

object YamlWriter {

    fun quote(value: String): String {
        val builder = StringBuilder("\"")
        for (ch in value) {
            when (ch) {
                '\\' -> builder.append("\\\\")
                '"' -> builder.append("\\\"")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        builder.append(String.format("\\u%04x", ch.code))
                    } else {
                        builder.append(ch)
                    }
                }
            }
        }
        builder.append('"')
        return builder.toString()
    }

    fun proxyItem(map: Map<String, Any?>): String {
        val lines = mutableListOf<String>()
        emitMap(map, 2, lines)
        if (lines.isNotEmpty()) {
            lines[0] = "- " + lines[0].trimStart()
        }
        return lines.joinToString("\n")
    }

    fun blockList(items: List<String>, indent: Int): List<String> {
        val pad = " ".repeat(indent)
        val out = mutableListOf<String>()
        for (item in items) {
            for (line in item.trimEnd().split('\n')) {
                out.add(if (line.isBlank()) "" else pad + line)
            }
        }
        return out
    }

    private fun emitMap(map: Map<String, Any?>, indent: Int, out: MutableList<String>) {
        val pad = " ".repeat(indent)
        for ((key, value) in map) {
            if (value == null) continue
            when (value) {
                is Map<*, *> -> {
                    out.add("$pad$key:")
                    @Suppress("UNCHECKED_CAST")
                    emitMap(value as Map<String, Any?>, indent + 2, out)
                }
                is List<*> -> {
                    out.add("$pad$key:")
                    for (item in value) {
                        when (item) {
                            null -> Unit
                            is Map<*, *> -> {
                                val sub = mutableListOf<String>()
                                @Suppress("UNCHECKED_CAST")
                                emitMap(item as Map<String, Any?>, indent + 4, sub)
                                if (sub.isNotEmpty()) {
                                    sub[0] = " ".repeat(indent + 2) + "- " + sub[0].trimStart()
                                }
                                out.addAll(sub)
                            }
                            else -> out.add(" ".repeat(indent + 2) + "- " + scalar(item))
                        }
                    }
                }
                else -> out.add("$pad$key: " + scalar(value))
            }
        }
    }

    private fun scalar(value: Any): String = when (value) {
        is Boolean, is Int, is Long, is Double, is Float -> value.toString()
        else -> quote(value.toString())
    }
}
