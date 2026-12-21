package com.sagisawa.gbfaccelerator.proxy

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

object ProxyRuntime {
    @Volatile
    private var listenAddress: String? = null

    fun setListenAddress(address: String?) {
        listenAddress = address?.takeIf { it.isNotBlank() }
    }

    fun upstreamUrl(): String {
        val address = listenAddress ?: return ""
        return "http://$address"
    }
}

object ProxySettings {

    private const val PREFS_NAME = "gbf_proxy_prefs"
    private const val KEY_ENABLED = "proxy_enabled"
    private const val KEY_MODE = "proxy_mode"
    private const val KEY_MANUAL_NODE = "manual_node"

    const val MODE_GBF_ONLY = "gbf_only"
    const val MODE_ALL_TRAFFIC = "all_traffic"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }

    fun getMode(context: Context): String =
        prefs(context).getString(KEY_MODE, MODE_GBF_ONLY) ?: MODE_GBF_ONLY

    fun setMode(context: Context, mode: String) {
        val normalized = if (mode == MODE_ALL_TRAFFIC) MODE_ALL_TRAFFIC else MODE_GBF_ONLY
        prefs(context).edit { putString(KEY_MODE, normalized) }
    }

    fun isAllTrafficMode(context: Context): Boolean = getMode(context) == MODE_ALL_TRAFFIC

    fun getManualNode(context: Context): String? =
        prefs(context).getString(KEY_MANUAL_NODE, null)?.takeIf { it.isNotBlank() }

    fun setManualNode(context: Context, node: String?) {
        prefs(context).edit {
            if (node.isNullOrBlank()) remove(KEY_MANUAL_NODE) else putString(KEY_MANUAL_NODE, node)
        }
    }

    fun clearManualNode(context: Context) {
        prefs(context).edit { remove(KEY_MANUAL_NODE) }
    }

    fun hasActiveNodes(context: Context): Boolean {
        val active = SubscriptionStore.getActive(context) ?: return false
        return active.nodes.isNotEmpty()
    }

    fun isProxyActive(context: Context): Boolean =
        isEnabled(context) && hasActiveNodes(context)

    fun upstreamProxyUrl(context: Context): String {
        return if (isProxyActive(context)) {
            ProxyRuntime.upstreamUrl().ifEmpty {
                "http://127.0.0.1:${MihomoConfigBuilder.LOCAL_MIXED_PORT}"
            }
        } else {
            ""
        }
    }

    fun resolveUpstreamProxy(context: Context): String = upstreamProxyUrl(context)

    fun routeAllTraffic(context: Context): Boolean =
        isProxyActive(context) && isAllTrafficMode(context)

    fun runtimeConfigPatch(context: Context): Map<String, Any> {
        val upstream = upstreamProxyUrl(context)
        return mapOf(
            "upstream_proxy" to upstream,
            "backup_upstream_proxy" to "",
            "enable_upstream_failover" to false
        )
    }
}
