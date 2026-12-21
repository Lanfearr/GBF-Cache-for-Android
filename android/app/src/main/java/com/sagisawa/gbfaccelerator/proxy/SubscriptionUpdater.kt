package com.sagisawa.gbfaccelerator.proxy

import android.content.Context
import com.sagisawa.gbfaccelerator.core.CoreManager
import com.sagisawa.gbfaccelerator.core.CoreService
import java.io.IOException
import java.net.URI

object SubscriptionUpdater {

    private val linkRegex = Regex(
        "(?:https?|vmess|vless|trojan|ss|hysteria2|hy2|tuic)://\\S+",
        RegexOption.IGNORE_CASE
    )

    data class Result(
        val success: Boolean,
        val subscription: Subscription? = null,
        val message: String
    )

    private fun redact(message: String): String {
        return linkRegex.replace(message, "[链接已隐藏]").take(240)
    }

    fun importSubscription(context: Context, nameInput: String?, sourceInput: String): Result {
        val source = sourceInput.trim()
        if (source.isEmpty()) return Result(false, null, "订阅链接或内容不能为空")
        return try {
            val isUrl = isHttpUrl(source)
            val outcome = fetchAndParse(source, isUrl)
            val existing = SubscriptionStore.list(context)
            val name = resolveName(nameInput, source, isUrl, existing)
            val interval = if (isUrl) {
                outcome.quota.updateIntervalMinutes?.let { if (it <= 0) 0 else it } ?: 1440
            } else {
                0
            }
            val subscription = Subscription(
                id = "",
                name = name,
                source = source,
                isUrl = isUrl,
                nodes = outcome.parsed.nodes,
                updatedAt = System.currentTimeMillis(),
                expireAt = outcome.quota.expireAt,
                upload = outcome.quota.upload,
                download = outcome.quota.download,
                total = outcome.quota.total,
                updateIntervalMinutes = interval
            )
            val previousActive = SubscriptionStore.getActiveId(context)
            val saved = SubscriptionStore.add(context, subscription, makeActiveIfNone = true)
            val activeChanged = SubscriptionStore.getActiveId(context) != previousActive
            if (activeChanged) {
                ProxySettings.clearManualNode(context)
                reloadIfNeeded(context)
            }
            Result(true, saved, buildMessage("已添加", saved, outcome.parsed.warnings))
        } catch (e: Throwable) {
            Result(false, null, redact(e.message ?: e.javaClass.simpleName))
        }
    }

    fun updateSubscription(context: Context, id: String): Result {
        val existing = SubscriptionStore.list(context).firstOrNull { it.id == id }
            ?: return Result(false, null, "订阅不存在")
        return try {
            val outcome = fetchAndParse(existing.source, existing.isUrl)
            val quota = outcome.quota
            val hasQuota = quota.upload > 0 || quota.download > 0 || quota.total > 0 || quota.expireAt > 0
            val updated = existing.copy(
                nodes = outcome.parsed.nodes,
                updatedAt = System.currentTimeMillis(),
                expireAt = if (hasQuota) quota.expireAt else existing.expireAt,
                upload = if (hasQuota) quota.upload else existing.upload,
                download = if (hasQuota) quota.download else existing.download,
                total = if (hasQuota) quota.total else existing.total,
                lastError = ""
            )
            SubscriptionStore.replace(context, updated)
            val isActive = SubscriptionStore.getActiveId(context) == id
            if (isActive) {
                ProxySettings.clearManualNode(context)
                reloadIfNeeded(context)
            }
            Result(true, updated, buildMessage("已更新", updated, outcome.parsed.warnings))
        } catch (e: Throwable) {
            val message = redact(e.message ?: e.javaClass.simpleName)
            SubscriptionStore.replace(context, existing.copy(lastError = message))
            Result(false, existing, message)
        }
    }

    fun updateActiveIfDue(context: Context): Result? {
        val active = SubscriptionStore.getActive(context) ?: return null
        if (!active.isUrl || active.updateIntervalMinutes <= 0) return null
        val intervalMs = active.updateIntervalMinutes * 60_000L
        if (System.currentTimeMillis() - active.updatedAt < intervalMs) return null
        return updateSubscription(context, active.id)
    }

    private data class Outcome(
        val parsed: ParsedSubscription,
        val quota: SubscriptionQuota
    )

    private fun fetchAndParse(source: String, isUrl: Boolean): Outcome {
        var quota = SubscriptionQuota()
        val body = if (isUrl) {
            val fetched = SubscriptionFetcher.fetch(source)
            quota = fetched.quota
            fetched.body
        } else {
            source
        }
        val parsed = SubscriptionParser.parse(body) { providerUrl ->
            SubscriptionFetcher.fetch(providerUrl).body
        }
        if (parsed.nodes.isEmpty()) {
            val warning = parsed.warnings.lastOrNull()
            throw IOException(warning ?: "未解析到可用节点")
        }
        return Outcome(parsed, quota)
    }

    private fun resolveName(
        nameInput: String?,
        source: String,
        isUrl: Boolean,
        existing: List<Subscription>
    ): String {
        val base = nameInput?.trim()?.takeIf { it.isNotEmpty() } ?: run {
            if (isUrl) {
                try {
                    URI(source).host ?: "订阅 ${existing.size + 1}"
                } catch (_: Throwable) {
                    "订阅 ${existing.size + 1}"
                }
            } else {
                "订阅 ${existing.size + 1}"
            }
        }
        val used = existing.map { it.name }.toSet()
        var candidate = base
        var index = 2
        while (candidate in used) {
            candidate = "$base ($index)"
            index++
        }
        return candidate
    }

    private fun buildMessage(prefix: String, sub: Subscription, warnings: List<String>): String {
        val base = "$prefix ${sub.name}，共 ${sub.nodes.size} 个节点"
        return if (warnings.isEmpty()) base else "$base（跳过 ${warnings.size} 条提示）"
    }

    private fun isHttpUrl(value: String): Boolean {
        return value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
    }

    private fun reloadIfNeeded(context: Context) {
        if (!ProxySettings.isEnabled(context)) return
        if (CoreManager.currentState == CoreManager.State.RUNNING) {
            CoreService.reloadProxy(context)
        }
    }
}
