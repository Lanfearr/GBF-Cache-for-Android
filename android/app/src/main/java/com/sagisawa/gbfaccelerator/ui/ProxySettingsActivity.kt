package com.sagisawa.gbfaccelerator.ui

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.lifecycleScope
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.sagisawa.gbfaccelerator.R
import com.sagisawa.gbfaccelerator.core.CoreManager
import com.sagisawa.gbfaccelerator.core.CoreService
import com.sagisawa.gbfaccelerator.proxy.MihomoConfigBuilder
import com.sagisawa.gbfaccelerator.proxy.ProxySettings
import com.sagisawa.gbfaccelerator.proxy.Subscription
import com.sagisawa.gbfaccelerator.proxy.SubscriptionStore
import com.sagisawa.gbfaccelerator.proxy.SubscriptionUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProxySettingsActivity : BasePageActivity() {

    private lateinit var switchProxy: SwitchCompat
    private lateinit var tvProxyStatus: TextView
    private lateinit var rgMode: RadioGroup
    private lateinit var rbModeGbf: RadioButton
    private lateinit var rbModeAll: RadioButton
    private lateinit var llSubscriptions: LinearLayout
    private lateinit var tvSubscriptionsEmpty: TextView
    private lateinit var llNodes: LinearLayout
    private lateinit var tvCurrentNode: TextView
    private lateinit var tvNodeStatus: TextView
    private lateinit var btnTestLatency: Button

    private var binding = false
    private var testing = false
    private var delays: Map<String, Int> = emptyMap()
    private var nodeQueryGeneration = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (!contents.isNullOrBlank()) {
            importSource(null, contents)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_proxy_settings)
        setupPageHeader(R.string.title_upstream_proxy)
        initViews()
        refreshAll()
    }

    override fun onResume() {
        super.onResume()
        if (::switchProxy.isInitialized) {
            refreshAll()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun initViews() {
        switchProxy = findViewById(R.id.switch_proxy)
        tvProxyStatus = findViewById(R.id.tv_proxy_status)
        rgMode = findViewById(R.id.rg_proxy_mode)
        rbModeGbf = findViewById(R.id.rb_mode_gbf)
        rbModeAll = findViewById(R.id.rb_mode_all)
        llSubscriptions = findViewById(R.id.ll_subscriptions)
        tvSubscriptionsEmpty = findViewById(R.id.tv_subscriptions_empty)
        llNodes = findViewById(R.id.ll_nodes)
        tvCurrentNode = findViewById(R.id.tv_current_node)
        tvNodeStatus = findViewById(R.id.tv_node_status)
        btnTestLatency = findViewById(R.id.btn_test_latency)

        switchProxy.setOnCheckedChangeListener { _, checked ->
            if (binding) return@setOnCheckedChangeListener
            if (ProxySettings.isEnabled(this) != checked) {
                ProxySettings.setEnabled(this, checked)
                onProxySettingsChanged()
            }
        }

        rgMode.setOnCheckedChangeListener { _, checkedId ->
            if (binding) return@setOnCheckedChangeListener
            val mode = if (checkedId == R.id.rb_mode_all) {
                ProxySettings.MODE_ALL_TRAFFIC
            } else {
                ProxySettings.MODE_GBF_ONLY
            }
            if (ProxySettings.getMode(this) != mode) {
                ProxySettings.setMode(this, mode)
                onProxySettingsChanged()
            }
        }

        findViewById<Button>(R.id.btn_add_subscription).setOnClickListener { showAddDialog() }
        findViewById<Button>(R.id.btn_import_clipboard).setOnClickListener { importFromClipboard() }
        findViewById<Button>(R.id.btn_scan_qr).setOnClickListener { launchScanner() }
        btnTestLatency.setOnClickListener { testLatency() }
    }

    private fun onProxySettingsChanged() {
        if (CoreManager.currentState == CoreManager.State.RUNNING) {
            CoreService.reloadProxy(this)
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    refreshCurrentNode()
                    renderNodes()
                }
            }, 1800)
        }
        refreshAll()
    }

    private fun refreshAll() {
        binding = true
        val enabled = ProxySettings.isEnabled(this)
        if (switchProxy.isChecked != enabled) {
            switchProxy.isChecked = enabled
        }
        val mode = ProxySettings.getMode(this)
        val target = if (mode == ProxySettings.MODE_ALL_TRAFFIC) rbModeAll else rbModeGbf
        if (!target.isChecked) {
            target.isChecked = true
        }
        binding = false
        tvProxyStatus.setText(
            if (CoreManager.currentState == CoreManager.State.RUNNING) {
                R.string.proxy_status_running
            } else {
                R.string.proxy_status_stopped
            }
        )
        renderSubscriptions()
        renderNodes()
        refreshCurrentNode()
    }

    private fun renderSubscriptions() {
        llSubscriptions.removeAllViews()
        val subscriptions = SubscriptionStore.list(this)
        val activeId = SubscriptionStore.getActiveId(this)
        tvSubscriptionsEmpty.visibility = if (subscriptions.isEmpty()) View.VISIBLE else View.GONE
        for (subscription in subscriptions) {
            llSubscriptions.addView(
                createSubscriptionRow(subscription, subscription.id == activeId)
            )
        }
    }

    private fun createSubscriptionRow(subscription: Subscription, isActive: Boolean): View {
        val row = layoutInflater.inflate(R.layout.item_subscription_row, llSubscriptions, false)
        val tvName = row.findViewById<TextView>(R.id.tv_subscription_name)
        val tvBadge = row.findViewById<TextView>(R.id.tv_subscription_badge)
        val tvMeta = row.findViewById<TextView>(R.id.tv_subscription_meta)
        val tvInterval = row.findViewById<TextView>(R.id.tv_subscription_interval)
        val tvQuota = row.findViewById<TextView>(R.id.tv_subscription_quota)
        val tvExpire = row.findViewById<TextView>(R.id.tv_subscription_expire)
        val tvError = row.findViewById<TextView>(R.id.tv_subscription_error)
        val btnToggle = row.findViewById<Button>(R.id.btn_subscription_toggle)
        val btnUpdate = row.findViewById<Button>(R.id.btn_subscription_update)
        val btnInterval = row.findViewById<Button>(R.id.btn_subscription_interval)
        val btnDelete = row.findViewById<Button>(R.id.btn_subscription_delete)

        tvName.text = subscription.name
        tvBadge.setText(
            if (isActive) R.string.proxy_subscription_active else R.string.proxy_subscription_inactive
        )
        tvBadge.alpha = if (isActive) 1f else 0.55f
        tvMeta.text = getString(
            R.string.proxy_subscription_nodes_format,
            subscription.nodes.size,
            formatTimestamp(subscription.updatedAt)
        )

        if (!subscription.isUrl) {
            tvInterval.setText(R.string.proxy_subscription_local)
            btnInterval.isEnabled = false
            btnInterval.alpha = 0.45f
        } else {
            val intervalText = when {
                subscription.updateIntervalMinutes <= 0 ->
                    getString(R.string.proxy_subscription_interval_off)
                subscription.updateIntervalMinutes % 60 == 0 ->
                    getString(
                        R.string.proxy_subscription_interval_hours_format,
                        subscription.updateIntervalMinutes / 60
                    )
                else ->
                    getString(
                        R.string.proxy_subscription_interval_minutes_format,
                        subscription.updateIntervalMinutes
                    )
            }
            tvInterval.text = getString(R.string.proxy_subscription_interval_format, intervalText)
        }

        if (subscription.total > 0) {
            tvQuota.visibility = View.VISIBLE
            tvQuota.text = getString(
                R.string.proxy_subscription_quota_format,
                formatBytes(subscription.usedBytes),
                formatBytes(subscription.total)
            )
        } else if (subscription.usedBytes > 0) {
            tvQuota.visibility = View.VISIBLE
            tvQuota.text = getString(
                R.string.proxy_subscription_used_format,
                formatBytes(subscription.usedBytes)
            )
        } else {
            tvQuota.visibility = View.GONE
        }

        if (subscription.expireAt > 0) {
            tvExpire.visibility = View.VISIBLE
            tvExpire.text = if (subscription.expireAt < System.currentTimeMillis()) {
                getString(R.string.proxy_subscription_expired)
            } else {
                getString(
                    R.string.proxy_subscription_expire_format,
                    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(subscription.expireAt))
                )
            }
        } else {
            tvExpire.visibility = View.GONE
        }

        if (subscription.lastError.isNotBlank()) {
            tvError.visibility = View.VISIBLE
            tvError.text = getString(R.string.proxy_subscription_error_format, subscription.lastError)
        } else {
            tvError.visibility = View.GONE
        }

        btnToggle.setText(
            if (isActive) R.string.proxy_subscription_deactivate else R.string.proxy_subscription_activate
        )
        btnToggle.setOnClickListener {
            if (isActive) {
                SubscriptionStore.clearActive(this)
            } else {
                SubscriptionStore.setActive(this, subscription.id)
            }
            ProxySettings.clearManualNode(this)
            onProxySettingsChanged()
        }

        btnUpdate.setOnClickListener {
            btnUpdate.isEnabled = false
            Toast.makeText(this, R.string.proxy_updating, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    SubscriptionUpdater.updateSubscription(this@ProxySettingsActivity, subscription.id)
                }
                val message = if (result.success) {
                    result.message
                } else {
                    getString(R.string.proxy_update_failed, result.message)
                }
                Toast.makeText(this@ProxySettingsActivity, message, Toast.LENGTH_LONG).show()
                refreshAll()
            }
        }

        btnInterval.setOnClickListener { showIntervalDialog(subscription) }

        btnDelete.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.proxy_subscription_delete_title)
                .setMessage(getString(R.string.proxy_subscription_delete_message, subscription.name))
                .setPositiveButton(R.string.dialog_confirm) { _, _ ->
                    val wasActive = SubscriptionStore.getActiveId(this) == subscription.id
                    SubscriptionStore.remove(this, subscription.id)
                    if (wasActive) {
                        ProxySettings.clearManualNode(this)
                        onProxySettingsChanged()
                    } else {
                        refreshAll()
                    }
                }
                .setNegativeButton(R.string.dialog_cancel, null)
                .show()
        }
        return row
    }

    private fun showAddDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_add_subscription, null)
        val etName = dialogView.findViewById<EditText>(R.id.et_subscription_name)
        val etSource = dialogView.findViewById<EditText>(R.id.et_subscription_source)
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.proxy_subscription_add_title)
            .setView(dialogView)
            .setPositiveButton(R.string.proxy_subscription_add_confirm, null)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val source = etSource.text.toString().trim()
                if (source.isEmpty()) {
                    etSource.error = getString(R.string.proxy_subscription_source_required)
                    return@setOnClickListener
                }
                val name = etName.text.toString().trim().ifEmpty { null }
                dialog.dismiss()
                importSource(name, source)
            }
        }
        dialog.show()
    }

    private fun importFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
            ?.trim()
            .orEmpty()
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.proxy_clipboard_empty, Toast.LENGTH_SHORT).show()
            return
        }
        importSource(null, text)
    }

    private fun launchScanner() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt(getString(R.string.proxy_scan_prompt))
            setBeepEnabled(false)
            setOrientationLocked(false)
        }
        scanLauncher.launch(options)
    }

    private fun importSource(name: String?, source: String) {
        Toast.makeText(this, R.string.proxy_importing, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                SubscriptionUpdater.importSubscription(this@ProxySettingsActivity, name, source)
            }
            val message = if (result.success) {
                result.message
            } else {
                getString(R.string.proxy_import_failed, result.message)
            }
            Toast.makeText(this@ProxySettingsActivity, message, Toast.LENGTH_LONG).show()
            refreshAll()
        }
    }

    private fun showIntervalDialog(subscription: Subscription) {
        val values = intArrayOf(0, 15, 30, 60, 180, 360, 720, 1440)
        val labels = arrayOf(
            getString(R.string.proxy_subscription_interval_0),
            getString(R.string.proxy_subscription_interval_15),
            getString(R.string.proxy_subscription_interval_30),
            getString(R.string.proxy_subscription_interval_60),
            getString(R.string.proxy_subscription_interval_180),
            getString(R.string.proxy_subscription_interval_360),
            getString(R.string.proxy_subscription_interval_720),
            getString(R.string.proxy_subscription_interval_1440)
        )
        val checked = values.indexOf(subscription.updateIntervalMinutes)
        AlertDialog.Builder(this)
            .setTitle(R.string.proxy_subscription_interval_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                SubscriptionStore.setInterval(this, subscription.id, values[which])
                dialog.dismiss()
                refreshAll()
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun renderNodes() {
        llNodes.removeAllViews()
        val active = SubscriptionStore.getActive(this)
        val nodes = active?.nodes ?: emptyList()
        val enabled = ProxySettings.isProxyActive(this)
        val manual = ProxySettings.getManualNode(this)
        val running = CoreManager.currentState == CoreManager.State.RUNNING
        val canTest = enabled && running && nodes.isNotEmpty()

        btnTestLatency.isEnabled = canTest && !testing
        btnTestLatency.alpha = if (canTest && !testing) 1f else 0.45f
        if (!testing) {
            btnTestLatency.setText(R.string.proxy_node_test_latency)
        }

        if (active == null) {
            tvNodeStatus.visibility = View.VISIBLE
            tvNodeStatus.setText(R.string.proxy_node_disabled)
            return
        }
        if (nodes.isEmpty()) {
            tvNodeStatus.visibility = View.VISIBLE
            tvNodeStatus.setText(R.string.proxy_node_no_nodes)
            return
        }
        if (!enabled) {
            tvNodeStatus.visibility = View.VISIBLE
            tvNodeStatus.setText(R.string.proxy_node_disabled)
        } else if (!running) {
            tvNodeStatus.visibility = View.VISIBLE
            tvNodeStatus.setText(R.string.proxy_node_not_running)
        } else {
            tvNodeStatus.visibility = View.GONE
        }

        llNodes.addView(
            createNodeRow(
                name = getString(R.string.proxy_node_auto_label),
                type = "url-test",
                delayText = "",
                checked = manual == null
            ) { selectNode(null) }
        )
        for (node in nodes) {
            val delay = delays[node.name]
            val delayText = when {
                delay == null -> getString(R.string.proxy_node_delay_untested)
                delay <= 0 -> getString(R.string.proxy_node_delay_timeout)
                else -> getString(R.string.proxy_node_delay_ms, delay)
            }
            llNodes.addView(
                createNodeRow(
                    name = node.name,
                    type = node.type.uppercase(Locale.US),
                    delayText = delayText,
                    checked = manual == node.name
                ) { selectNode(node.name) }
            )
        }
    }

    private fun createNodeRow(
        name: String,
        type: String,
        delayText: String,
        checked: Boolean,
        onClick: () -> Unit
    ): View {
        val row = layoutInflater.inflate(R.layout.item_proxy_node, llNodes, false)
        row.findViewById<RadioButton>(R.id.rb_node).isChecked = checked
        row.findViewById<TextView>(R.id.tv_node_name).text = name
        row.findViewById<TextView>(R.id.tv_node_type).text = type
        row.findViewById<TextView>(R.id.tv_node_delay).text = delayText
        row.setOnClickListener { onClick() }
        return row
    }

    private fun selectNode(nodeName: String?) {
        val active = SubscriptionStore.getActive(this) ?: return
        if (nodeName != null && active.nodes.none { it.name == nodeName }) return
        val running = CoreManager.currentState == CoreManager.State.RUNNING &&
            ProxySettings.isProxyActive(this)
        if (!running) {
            if (nodeName == null) {
                ProxySettings.clearManualNode(this)
            } else {
                ProxySettings.setManualNode(this, nodeName)
            }
            renderNodes()
            refreshCurrentNode()
            return
        }
        lifecycleScope.launch {
            val target = nodeName ?: MihomoConfigBuilder.GROUP_AUTO
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    Clash.patchSelector(MihomoConfigBuilder.GROUP_UPSTREAM, target)
                }.getOrDefault(false)
            }
            if (ok) {
                if (nodeName == null) {
                    ProxySettings.clearManualNode(this@ProxySettingsActivity)
                } else {
                    ProxySettings.setManualNode(this@ProxySettingsActivity, nodeName)
                }
                renderNodes()
                refreshCurrentNode()
            } else {
                Toast.makeText(
                    this@ProxySettingsActivity,
                    R.string.proxy_node_switch_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun refreshCurrentNode() {
        val generation = ++nodeQueryGeneration
        val active = SubscriptionStore.getActive(this)
        if (active == null || active.nodes.isEmpty()) {
            tvCurrentNode.setText(R.string.proxy_node_disabled)
            return
        }
        val manual = ProxySettings.getManualNode(this)
        if (!ProxySettings.isProxyActive(this)) {
            tvCurrentNode.text = if (manual != null) {
                getString(R.string.proxy_node_manual_current_format, manual)
            } else {
                getString(R.string.proxy_node_auto_label)
            }
            return
        }
        if (CoreManager.currentState != CoreManager.State.RUNNING) {
            val base = if (manual != null) {
                getString(R.string.proxy_node_manual_current_format, manual)
            } else {
                getString(R.string.proxy_node_auto_label)
            }
            tvCurrentNode.text = "$base · ${getString(R.string.proxy_node_not_running)}"
            return
        }
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    val upstream = Clash.queryGroup(MihomoConfigBuilder.GROUP_UPSTREAM, ProxySort.Default)
                    if (upstream.now == MihomoConfigBuilder.GROUP_AUTO) {
                        val auto = Clash.queryGroup(MihomoConfigBuilder.GROUP_AUTO, ProxySort.Default)
                        "auto:${auto.now}"
                    } else {
                        "manual:${upstream.now}"
                    }
                }.getOrNull()
            }
            if (generation != nodeQueryGeneration) return@launch
            if (info == null) {
                tvCurrentNode.text = if (manual != null) {
                    getString(R.string.proxy_node_manual_current_format, manual)
                } else {
                    getString(R.string.proxy_node_auto_label)
                }
            } else if (info.startsWith("auto:")) {
                val current = info.removePrefix("auto:").ifBlank {
                    getString(R.string.proxy_node_auto_label)
                }
                tvCurrentNode.text = getString(R.string.proxy_node_auto_current_format, current)
            } else {
                tvCurrentNode.text = getString(
                    R.string.proxy_node_manual_current_format,
                    info.removePrefix("manual:")
                )
            }
        }
    }

    private fun testLatency() {
        if (testing) return
        if (CoreManager.currentState != CoreManager.State.RUNNING || !ProxySettings.isProxyActive(this)) {
            Toast.makeText(this, R.string.proxy_node_test_requires_running, Toast.LENGTH_LONG).show()
            return
        }
        testing = true
        btnTestLatency.isEnabled = false
        btnTestLatency.alpha = 0.45f
        btnTestLatency.setText(R.string.proxy_node_testing)
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    withTimeout(20000) {
                        Clash.healthCheck(MihomoConfigBuilder.GROUP_AUTO).await()
                    }
                    val auto = Clash.queryGroup(MihomoConfigBuilder.GROUP_AUTO, ProxySort.Default)
                    auto.proxies.associate { it.name to it.delay }
                }
            }
            testing = false
            if (outcome.isSuccess) {
                delays = outcome.getOrDefault(emptyMap())
                Toast.makeText(
                    this@ProxySettingsActivity,
                    R.string.proxy_node_test_done,
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                val reason = outcome.exceptionOrNull()?.message ?: "timeout"
                Toast.makeText(
                    this@ProxySettingsActivity,
                    getString(R.string.proxy_node_test_failed, reason),
                    Toast.LENGTH_LONG
                ).show()
            }
            renderNodes()
            refreshCurrentNode()
        }
    }

    private fun formatTimestamp(timestamp: Long): String {
        if (timestamp <= 0) return "--"
        return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return if (index == 0) {
            "$bytes ${units[index]}"
        } else {
            String.format(Locale.US, "%.2f %s", value, units[index])
        }
    }
}
