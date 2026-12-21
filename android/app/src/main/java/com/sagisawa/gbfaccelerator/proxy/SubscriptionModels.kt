package com.sagisawa.gbfaccelerator.proxy

data class ProxyNode(
    val name: String,
    val type: String,
    val yaml: String
)

data class Subscription(
    val id: String,
    val name: String,
    val source: String,
    val isUrl: Boolean,
    val nodes: List<ProxyNode>,
    val updatedAt: Long,
    val expireAt: Long,
    val upload: Long,
    val download: Long,
    val total: Long,
    val updateIntervalMinutes: Int,
    val lastError: String = ""
) {
    val usedBytes: Long
        get() = upload + download
}

data class SubscriptionQuota(
    val upload: Long = 0L,
    val download: Long = 0L,
    val total: Long = 0L,
    val expireAt: Long = 0L,
    val updateIntervalMinutes: Int? = null
)

data class FetchedSubscription(
    val body: String,
    val quota: SubscriptionQuota
)

data class ParsedSubscription(
    val nodes: List<ProxyNode>,
    val warnings: List<String> = emptyList()
)
