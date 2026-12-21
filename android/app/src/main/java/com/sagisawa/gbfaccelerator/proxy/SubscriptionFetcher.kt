package com.sagisawa.gbfaccelerator.proxy

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object SubscriptionFetcher {

    private const val USER_AGENT = "ClashMetaForAndroid/2.11.37 GBF-Cache/dev-2.0.0"
    private const val TIMEOUT_MS = 20000

    fun fetch(url: String): FetchedSubscription {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.requestMethod = "GET"
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "*/*")
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            val body = connection.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
            val userInfo = connection.getHeaderField("subscription-userinfo")
                ?: connection.getHeaderField("Subscription-Userinfo")
            val interval = connection.getHeaderField("profile-update-interval")
            val quota = parseUserInfo(userInfo, interval)
            return FetchedSubscription(body, quota)
        } finally {
            connection.disconnect()
        }
    }

    fun parseUserInfo(header: String?, intervalHeader: String?): SubscriptionQuota {
        var upload = 0L
        var download = 0L
        var total = 0L
        var expire = 0L
        if (!header.isNullOrBlank()) {
            for (part in header.split(';')) {
                val pieces = part.split('=', limit = 2)
                if (pieces.size != 2) continue
                val key = pieces[0].trim().lowercase()
                val value = pieces[1].trim().toLongOrNull() ?: continue
                when (key) {
                    "upload" -> upload = value.coerceAtLeast(0L)
                    "download" -> download = value.coerceAtLeast(0L)
                    "total" -> total = value.coerceAtLeast(0L)
                    "expire" -> {
                        expire = if (value > 10_000_000_000L) value else value * 1000L
                    }
                }
            }
        }
        val intervalMinutes = intervalHeader?.trim()?.toIntOrNull()?.let { hours ->
            if (hours <= 0) 0 else (hours * 60).coerceAtLeast(15)
        }
        return SubscriptionQuota(
            upload = upload,
            download = download,
            total = total,
            expireAt = expire,
            updateIntervalMinutes = intervalMinutes
        )
    }
}
