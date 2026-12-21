package com.sagisawa.gbfaccelerator.proxy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

object SubscriptionStore {

    private const val FILE_DIR = "proxy"
    private const val FILE_NAME = "subscriptions.json"
    private val lock = Any()

    private data class StoreState(
        val activeId: String?,
        val subscriptions: List<Subscription>
    )

    private fun storeFile(context: Context): File {
        val dir = File(context.filesDir, FILE_DIR)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, FILE_NAME)
    }

    private fun load(context: Context): StoreState {
        val file = storeFile(context)
        if (!file.isFile) return StoreState(null, emptyList())
        return try {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val activeId = root.optString("activeId").takeIf { it.isNotBlank() }
            val array = root.optJSONArray("subscriptions") ?: JSONArray()
            val subscriptions = ArrayList<Subscription>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                subscriptions.add(parseSubscription(obj))
            }
            StoreState(activeId, subscriptions)
        } catch (_: Throwable) {
            StoreState(null, emptyList())
        }
    }

    private fun save(context: Context, state: StoreState) {
        val root = JSONObject()
        root.put("activeId", state.activeId ?: JSONObject.NULL)
        val array = JSONArray()
        for (sub in state.subscriptions) {
            array.put(toJson(sub))
        }
        root.put("subscriptions", array)
        val file = storeFile(context)
        val temp = File(file.parentFile, "$FILE_NAME.tmp")
        temp.writeText(root.toString(2), Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!temp.renameTo(file)) {
            file.writeText(temp.readText(Charsets.UTF_8), Charsets.UTF_8)
            temp.delete()
        }
    }

    private fun toJson(sub: Subscription): JSONObject {
        val obj = JSONObject()
        obj.put("id", sub.id)
        obj.put("name", sub.name)
        obj.put("source", sub.source)
        obj.put("isUrl", sub.isUrl)
        obj.put("updatedAt", sub.updatedAt)
        obj.put("expireAt", sub.expireAt)
        obj.put("upload", sub.upload)
        obj.put("download", sub.download)
        obj.put("total", sub.total)
        obj.put("updateIntervalMinutes", sub.updateIntervalMinutes)
        obj.put("lastError", sub.lastError)
        val nodes = JSONArray()
        for (node in sub.nodes) {
            val nodeObj = JSONObject()
            nodeObj.put("name", node.name)
            nodeObj.put("type", node.type)
            nodeObj.put("yaml", node.yaml)
            nodes.put(nodeObj)
        }
        obj.put("nodes", nodes)
        return obj
    }

    private fun parseSubscription(obj: JSONObject): Subscription {
        val nodesArray = obj.optJSONArray("nodes") ?: JSONArray()
        val nodes = ArrayList<ProxyNode>(nodesArray.length())
        for (i in 0 until nodesArray.length()) {
            val nodeObj = nodesArray.optJSONObject(i) ?: continue
            val name = nodeObj.optString("name")
            val type = nodeObj.optString("type", "unknown")
            val yaml = nodeObj.optString("yaml")
            if (name.isNotBlank() && yaml.isNotBlank()) {
                nodes.add(ProxyNode(name, type, yaml))
            }
        }
        return Subscription(
            id = obj.optString("id"),
            name = obj.optString("name"),
            source = obj.optString("source"),
            isUrl = obj.optBoolean("isUrl", false),
            nodes = nodes,
            updatedAt = obj.optLong("updatedAt", 0L),
            expireAt = obj.optLong("expireAt", 0L),
            upload = obj.optLong("upload", 0L),
            download = obj.optLong("download", 0L),
            total = obj.optLong("total", 0L),
            updateIntervalMinutes = obj.optInt("updateIntervalMinutes", 0),
            lastError = obj.optString("lastError", "")
        )
    }

    fun list(context: Context): List<Subscription> = synchronized(lock) {
        load(context).subscriptions
    }

    fun getActiveId(context: Context): String? = synchronized(lock) {
        load(context).activeId
    }

    fun getActive(context: Context): Subscription? = synchronized(lock) {
        val state = load(context)
        state.subscriptions.firstOrNull { it.id == state.activeId }
    }

    fun add(context: Context, subscription: Subscription, makeActiveIfNone: Boolean): Subscription =
        synchronized(lock) {
            val state = load(context)
            val withId = if (subscription.id.isBlank()) {
                subscription.copy(id = UUID.randomUUID().toString())
            } else {
                subscription
            }
            val updated = state.subscriptions + withId
            val activeId = state.activeId ?: if (makeActiveIfNone) withId.id else null
            save(context, StoreState(activeId, updated))
            withId
        }

    fun replace(context: Context, subscription: Subscription): Subscription = synchronized(lock) {
        val state = load(context)
        val updated = state.subscriptions.map {
            if (it.id == subscription.id) subscription else it
        }
        save(context, StoreState(state.activeId, updated))
        subscription
    }

    fun remove(context: Context, id: String): Boolean = synchronized(lock) {
        val state = load(context)
        val updated = state.subscriptions.filterNot { it.id == id }
        if (updated.size == state.subscriptions.size) return@synchronized false
        val activeId = if (state.activeId == id) null else state.activeId
        save(context, StoreState(activeId, updated))
        true
    }

    fun setActive(context: Context, id: String): Boolean = synchronized(lock) {
        val state = load(context)
        if (state.subscriptions.none { it.id == id }) return@synchronized false
        save(context, StoreState(id, state.subscriptions))
        true
    }

    fun clearActive(context: Context) = synchronized(lock) {
        val state = load(context)
        save(context, StoreState(null, state.subscriptions))
    }

    fun setInterval(context: Context, id: String, minutes: Int): Boolean = synchronized(lock) {
        val state = load(context)
        var changed = false
        val updated = state.subscriptions.map {
            if (it.id == id) {
                changed = true
                it.copy(updateIntervalMinutes = minutes.coerceAtLeast(0))
            } else {
                it
            }
        }
        if (changed) save(context, StoreState(state.activeId, updated))
        changed
    }
}
