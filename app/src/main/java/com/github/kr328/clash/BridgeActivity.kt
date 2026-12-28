package com.github.kr328.clash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import com.github.kr328.clash.bridge.BridgeChain
import com.github.kr328.clash.bridge.BridgeConstants
import com.github.kr328.clash.bridge.BridgeEngine
import com.github.kr328.clash.bridge.BridgeHop
import com.github.kr328.clash.bridge.BridgeHopKind
import com.github.kr328.clash.bridge.BridgeIpChecker
import com.github.kr328.clash.bridge.BridgeState
import com.github.kr328.clash.bridge.BridgeStore
import com.github.kr328.clash.bridge.DEFAULT_DNS_SERVERS
import com.github.kr328.clash.bridge.ExitIpResult
import com.github.kr328.clash.bridge.ResidentialProtocol
import com.github.kr328.clash.bridge.ResidentialProxy
import com.github.kr328.clash.bridge.RoutingMode
import com.github.kr328.clash.bridge.BRIDGE_ROUTING_PRESETS
import com.github.kr328.clash.bridge.SubscriptionSummary
import com.github.kr328.clash.bridge.UnmatchedFallback
import com.github.kr328.clash.bridge.newShortId
import com.github.kr328.clash.common.constants.Authorities
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.util.withProfile
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class BridgeActivity : AppCompatActivity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: BridgeStore
    private lateinit var state: BridgeState

    private var sourceProfiles: List<Profile> = emptyList()
    private var sourceYaml: String = ""
    private var sourceSummary: SubscriptionSummary = SubscriptionSummary(emptyList(), emptyList(), emptyList())
    private var currentTab: Int = 0
    private var lastExitIp: ExitIpResult? = null
    private var lastExitError: String? = null
    private var checkingIp: Boolean = false
    private var showSecrets: Boolean = false

    private lateinit var tabContent: LinearLayout
    private lateinit var statusBanner: TextView
    private lateinit var exitSummaryText: TextView
    private lateinit var exitMetaText: TextView
    private lateinit var checkIpButton: MaterialButton
    private lateinit var sourceChipText: TextView

    private val isDark: Boolean
        get() {
            val mode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

    private fun cBg(): Int = if (isDark) Color.parseColor("#0F172A") else Color.parseColor("#F1F5F9")
    private fun cCard(): Int = if (isDark) Color.parseColor("#1E293B") else Color.WHITE
    private fun cText(): Int = if (isDark) Color.parseColor("#F8FAFC") else Color.parseColor("#0F172A")
    private fun cMuted(): Int = if (isDark) Color.parseColor("#94A3B8") else Color.parseColor("#64748B")
    private fun cStroke(): Int = if (isDark) Color.parseColor("#334155") else Color.parseColor("#E2E8F0")
    private val cPrimary = Color.parseColor("#2563EB")
    private val cGreen = Color.parseColor("#16A34A")
    private val cOrange = Color.parseColor("#D97706")
    private val cRed = Color.parseColor("#DC2626")
    private val cInfo = Color.parseColor("#0284C7")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = BridgeStore(this)
        state = store.load()

        setContentView(buildRootView())
        loadSourceProfiles()
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun saveState(next: BridgeState) {
        state = next
        store.save(next)
        renderCurrentTab()
        updateHeaderSummary()
    }

    private fun roundedBg(color: Int, radiusDp: Int = 14, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(strokeDp), strokeColor)
        }

    private fun buildRootView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg())
        }

        // Toolbar
        val toolbar = MaterialToolbar(this).apply {
            title = "多重桥接工作台"
            subtitle = "普通订阅高速中转 → 个人住宅 IP 出口"
            setTitleTextColor(Color.WHITE)
            setSubtitleTextColor(Color.parseColor("#DBEAFE"))
            setBackgroundColor(Color.parseColor("#1D4ED8"))
            setNavigationOnClickListener { finish() }
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            navigationIcon?.setTint(Color.WHITE)
        }
        root.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Scrollable Body
        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14))
        }

        // Hero Guide Card
        val guideCard = cardView(strokeColor = Color.parseColor("#93C5FD")).apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14))
                addView(TextView(this@BridgeActivity).apply {
                    text = "💡 新手 3 步快速上手"
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cPrimary)
                })
                addView(TextView(this@BridgeActivity).apply {
                    text = "1️⃣ 选一个普通订阅作为前置中转   2️⃣ 批量粘贴个人住宅 IP\n3️⃣ 一键自动桥接并生成配置（自动绕过中国大陆网站）"
                    textSize = 12f
                    setTextColor(cMuted())
                    setPadding(0, dp(6), 0, dp(8))
                    setLineSpacing(dp(3).toFloat(), 1f)
                })
                statusBanner = TextView(this@BridgeActivity).apply {
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cText())
                }
                addView(statusBanner)
            })
        }
        body.addView(guideCard, lpMatchWrap(bottom = 10))

        // Live Exit IP Checker Card
        val ipCard = cardView().apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14))
                val top = LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(this@BridgeActivity).apply {
                        text = "🌐 真实出口 IP 与连通性检测"
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(cText())
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    checkIpButton = MaterialButton(this@BridgeActivity).apply {
                        text = "立即检测"
                        textSize = 12f
                        setOnClickListener { runExitIpCheck() }
                    }
                    addView(checkIpButton)
                }
                addView(top)
                exitSummaryText = TextView(this@BridgeActivity).apply {
                    text = "点击「立即检测」，实测当前出口 IP、国家、ISP 与延迟。"
                    textSize = 13f
                    setTextColor(cText())
                    setPadding(0, dp(4), 0, 0)
                }
                exitMetaText = TextView(this@BridgeActivity).apply {
                    text = ""
                    textSize = 12f
                    setTextColor(cMuted())
                }
                addView(exitSummaryText)
                addView(exitMetaText)
            })
        }
        body.addView(ipCard, lpMatchWrap(bottom = 10))

        // Source Subscription Selector Row
        val sourceCard = cardView().apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                sourceChipText = TextView(this@BridgeActivity).apply {
                    text = "源订阅：读取中…"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cText())
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                addView(sourceChipText)
                addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "切换订阅"
                    textSize = 12f
                    setOnClickListener { showSourceProfilePicker() }
                })
            })
        }
        body.addView(sourceCard, lpMatchWrap(bottom = 10))

        // Tabs
        val tabs = TabLayout(this).apply {
            tabMode = TabLayout.MODE_FIXED
            setBackgroundColor(cCard())
            setSelectedTabIndicatorColor(cPrimary)
            setTabTextColors(cMuted(), cPrimary)
            addTab(newTab().setText("多跳链路"))
            addTab(newTab().setText("住宅 IP 池"))
            addTab(newTab().setText("分流规则"))
            addTab(newTab().setText("防泄漏"))
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    currentTab = tab.position
                    renderCurrentTab()
                }
                override fun onTabUnselected(tab: TabLayout.Tab) {}
                override fun onTabReselected(tab: TabLayout.Tab) {}
            })
        }
        body.addView(cardView().apply { addView(tabs) }, lpMatchWrap(bottom = 10))

        // Dynamic tab content
        tabContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        body.addView(tabContent, lpMatchWrap(bottom = 16))

        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Bottom Sticky CTA Bar
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cCard())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            elevation = dp(8).toFloat()
            addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "预览 YAML"
                textSize = 12f
                setOnClickListener { showYamlPreviewDialog() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
            addView(MaterialButton(this@BridgeActivity).apply {
                text = "一键自动桥接"
                textSize = 12f
                setBackgroundColor(cOrange)
                setOnClickListener { triggerQuickAutoBridge() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
            addView(MaterialButton(this@BridgeActivity).apply {
                text = "生成并启用"
                textSize = 13f
                setBackgroundColor(cPrimary)
                setOnClickListener { applyBridgeProfile() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        updateHeaderSummary()
        renderCurrentTab()
        return root
    }

    private fun cardView(strokeColor: Int? = null): MaterialCardView =
        MaterialCardView(this).apply {
            radius = dp(14).toFloat()
            cardElevation = dp(1).toFloat()
            setCardBackgroundColor(cCard())
            strokeWidth = dp(1)
            setStrokeColor(strokeColor ?: cStroke())
        }

    private fun lpMatchWrap(top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun updateHeaderSummary() {
        val srcName = sourceProfiles.firstOrNull { it.uuid.toString() == state.selectedSourceProfileUuid }?.name
            ?: sourceProfiles.firstOrNull()?.name
        sourceChipText.text = if (srcName != null) {
            "源订阅：$srcName（${sourceSummary.nodeNames.size} 节点）"
        } else {
            "源订阅：未找到普通订阅"
        }
        statusBanner.text = "当前：住宅 IP ${state.residentialPool.size} 个 · 链路 ${state.chains.size} 条 · 大陆直连 ${if (state.routing.bypassChina) "已开" else "已关"} · Kill-Switch ${if (state.antiLeak.killSwitch) "已开" else "已关"}"
    }

    private fun loadSourceProfiles() {
        uiScope.launch {
            try {
                val all = withProfile { queryAll() }
                sourceProfiles = all.filter { it.imported && it.name != BridgeConstants.BRIDGE_PROFILE_NAME }
                val target = sourceProfiles.firstOrNull { it.uuid.toString() == state.selectedSourceProfileUuid }
                    ?: sourceProfiles.firstOrNull()
                if (target != null) {
                    if (state.selectedSourceProfileUuid != target.uuid.toString()) {
                        state = state.copy(selectedSourceProfileUuid = target.uuid.toString())
                        store.save(state)
                    }
                    loadSourceYaml(target.uuid)
                } else {
                    sourceYaml = ""
                    sourceSummary = SubscriptionSummary(emptyList(), emptyList(), emptyList())
                }
            } catch (e: Exception) {
                toast("读取订阅列表失败：${e.message}")
            }
            updateHeaderSummary()
            renderCurrentTab()
        }
    }

    private suspend fun loadSourceYaml(uuid: UUID) {
        val text = withContext(Dispatchers.IO) {
            try {
                val uri = Uri.Builder()
                    .scheme("content")
                    .authority(Authorities.FILES_PROVIDER)
                    .appendPath("$uuid/config.yaml")
                    .build()
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
        sourceYaml = text
        sourceSummary = BridgeEngine.parseSubscriptionSummary(text)
    }

    private fun showSourceProfilePicker() {
        if (sourceProfiles.isEmpty()) {
            toast("请先在首页「配置」中导入普通订阅。")
            return
        }
        val names = sourceProfiles.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择前置中转源订阅")
            .setItems(names) { _, which ->
                val chosen = sourceProfiles[which]
                uiScope.launch {
                    loadSourceYaml(chosen.uuid)
                    saveState(state.copy(selectedSourceProfileUuid = chosen.uuid.toString()))
                }
            }
            .show()
    }

    private fun runExitIpCheck() {
        if (checkingIp) return
        checkingIp = true
        checkIpButton.isEnabled = false
        checkIpButton.text = "检测中…"
        exitSummaryText.text = "正在通过当前网络检测真实出口 IP…"
        exitMetaText.text = ""
        uiScope.launch {
            val res = BridgeIpChecker.check()
            checkingIp = false
            checkIpButton.isEnabled = true
            checkIpButton.text = "立即检测"
            res.onSuccess { info ->
                lastExitIp = info
                lastExitError = null
                val expected = state.activeChain?.hops?.lastOrNull()
                    ?.takeIf { it.kind == BridgeHopKind.RESIDENTIAL }
                    ?.let { hop -> state.residentialPool.firstOrNull { it.id == hop.refId } }
                val matchTag = when {
                    expected == null -> ""
                    info.ip.trim() == expected.host.trim() -> "  ✅ 已匹配目标住宅 IP"
                    expected.host.any { it.isLetter() } -> ""
                    else -> "  ⚠️ 与目标住宅 IP 不一致"
                }
                exitSummaryText.text = "${info.ip}  (${info.latencyMs} ms)$matchTag"
                exitSummaryText.setTextColor(if (matchTag.contains("⚠️")) cOrange else cGreen)
                exitMetaText.text = listOfNotNull(
                    "${info.countryCode} ${info.country}".trim().ifBlank { null },
                    info.city.ifBlank { null },
                    "ISP: ${info.isp}" + if (info.asn > 0) " (AS${info.asn})" else "",
                ).joinToString(" · ")
            }.onFailure { err ->
                lastExitIp = null
                lastExitError = err.message
                exitSummaryText.text = "❌ 检测失败：${err.message ?: "超时或断链"}"
                exitSummaryText.setTextColor(cRed)
                exitMetaText.text = "排查建议：① 确认主界面已启动代理；② 检查前置中转节点是否在线；③ 检查住宅 IP 账密与端口。"
            }
        }
    }

    private fun triggerQuickAutoBridge(target: ResidentialProxy? = null) {
        val res = target ?: state.residentialPool.firstOrNull()
        if (res == null) {
            toast("请先在「住宅 IP 池」导入至少 1 个住宅 IP。")
            return
        }
        val chain = BridgeEngine.createAutoBridgeChain(res, useAutoUrlTest = false)
        saveState(state.copy(chains = listOf(chain) + state.chains, activeChainId = chain.id))
        toast("已为「${res.name}」生成：普通订阅中转 → 住宅 IP 出口")
    }

    private fun generateCurrentYaml() = BridgeEngine.generateBridgeYaml(
        sourceYaml = sourceYaml,
        residentialPool = state.residentialPool,
        chains = state.chains,
        activeChainId = state.activeChain?.id,
        antiLeak = state.antiLeak,
        routing = state.routing,
    )

    private fun showYamlPreviewDialog() {
        val generated = generateCurrentYaml()
        val scroll = ScrollView(this)
        val text = TextView(this).apply {
            this.text = generated.yamlText
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(cText())
            setPadding(dp(12))
            setTextIsSelectable(true)
        }
        scroll.addView(text)
        AlertDialog.Builder(this)
            .setTitle("生成的 Mihomo YAML 配置")
            .setView(scroll)
            .setPositiveButton("复制 YAML") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("bridge-config.yaml", generated.yamlText))
                toast("已复制到剪贴板")
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun applyBridgeProfile() {
        if (state.chains.isEmpty()) {
            toast("请先导入住宅 IP 并点击「一键自动桥接」。")
            return
        }
        val generated = generateCurrentYaml()
        uiScope.launch {
            try {
                val targetUuid = withProfile {
                    val existing = queryAll().firstOrNull {
                        it.type == Profile.Type.File && it.name == BridgeConstants.BRIDGE_PROFILE_NAME
                    }
                    val uuid = existing?.uuid ?: create(Profile.Type.File, BridgeConstants.BRIDGE_PROFILE_NAME, "")
                    patch(uuid, BridgeConstants.BRIDGE_PROFILE_NAME, "", 0, null)
                    uuid
                }

                withContext(Dispatchers.IO) {
                    val uri = Uri.Builder()
                        .scheme("content")
                        .authority(Authorities.FILES_PROVIDER)
                        .appendPath("$targetUuid/config.yaml")
                        .build()
                    contentResolver.openOutputStream(uri, "wt")?.bufferedWriter()?.use {
                        it.write(generated.yamlText)
                    } ?: throw IllegalStateException("无法写入桥接配置文件")
                }

                withProfile {
                    commit(targetUuid)
                    queryByUUID(targetUuid)?.let { setActive(it) }
                }
                toast("已生成并启用「${BridgeConstants.BRIDGE_PROFILE_NAME}」（${generated.chainCount} 条链路 · ${generated.transitNodeCount} 个中转节点）")
            } catch (e: Exception) {
                toast("启用失败：${e.message}")
            }
        }
    }

    private fun renderCurrentTab() {
        tabContent.removeAllViews()
        when (currentTab) {
            0 -> renderChainsTab()
            1 -> renderPoolTab()
            2 -> renderRoutingTab()
            3 -> renderAntiLeakTab()
        }
    }

    // ==================== TAB 1: Multi-Hop Chains ====================
    private fun renderChainsTab() {
        // Saved chain chips
        val presetCard = cardView().apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12))
                addView(TextView(this@BridgeActivity).apply {
                    text = "已保存的桥接链路"
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cMuted())
                })
                val chipGroup = ChipGroup(this@BridgeActivity).apply {
                    setPadding(0, dp(6), 0, dp(6))
                }
                state.chains.forEach { chain ->
                    val selected = chain.id == state.activeChain?.id
                    chipGroup.addView(Chip(this@BridgeActivity).apply {
                        text = "${chain.name} · ${chain.hops.size}跳"
                        isCheckable = true
                        isChecked = selected
                        setOnClickListener { saveState(state.copy(activeChainId = chain.id)) }
                    })
                }
                if (state.chains.isEmpty()) {
                    addView(TextView(this@BridgeActivity).apply {
                        text = "尚未创建链路，导入住宅 IP 后点击下方「一键自动桥接」即可。"
                        textSize = 12f
                        setTextColor(cMuted())
                        setPadding(0, dp(4), 0, dp(6))
                    })
                } else {
                    addView(chipGroup)
                }
                addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "+ 新建空白链路"
                    textSize = 12f
                    setOnClickListener {
                        val c = BridgeChain(
                            name = "桥接链路 ${state.chains.size + 1}",
                            hops = listOf(
                                BridgeHop(
                                    kind = BridgeHopKind.GROUP,
                                    refId = BridgeConstants.TRANSIT_GROUP_NAME,
                                    label = "前置中转组（普通订阅）",
                                )
                            ),
                        )
                        saveState(state.copy(chains = listOf(c) + state.chains, activeChainId = c.id))
                    }
                })
            })
        }
        tabContent.addView(presetCard, lpMatchWrap(bottom = 10))

        val chain = state.activeChain ?: return

        val validation = BridgeEngine.validateBridgeChain(
            chain,
            state.residentialPool,
            sourceSummary.nodeNames,
            sourceSummary.groupNames,
        )

        // Visual Pipeline Card
        val pipelineCard = cardView().apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12))

                // Chain name & delete
                val header = LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(this@BridgeActivity).apply {
                        text = "链路：${chain.name}（${chain.hops.size} 跳）"
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(cText())
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = "改名"
                        textSize = 11f
                        setOnClickListener { showRenameChainDialog(chain) }
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(6)
                    })
                    addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = "删除"
                        textSize = 11f
                        setTextColor(cRed)
                        setOnClickListener {
                            val remaining = state.chains.filter { it.id != chain.id }
                            saveState(state.copy(chains = remaining, activeChainId = remaining.firstOrNull()?.id))
                        }
                    })
                }
                addView(header)

                // Horizontal Flow Indicator
                val hScroll = HorizontalScrollView(this@BridgeActivity).apply {
                    setPadding(0, dp(8), 0, dp(8))
                }
                val flow = LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(flowPill("📱 你的手机", cPrimary))
                    chain.hops.forEachIndexed { idx, hop ->
                        addView(TextView(this@BridgeActivity).apply {
                            text = "  ➜  "
                            setTextColor(cPrimary)
                            setTypeface(null, Typeface.BOLD)
                        })
                        val color = when {
                            hop.kind == BridgeHopKind.RESIDENTIAL || idx == chain.hops.lastIndex -> cOrange
                            hop.kind == BridgeHopKind.GROUP -> cGreen
                            else -> cInfo
                        }
                        addView(flowPill("H${idx + 1} · ${hop.label}", color))
                    }
                    addView(TextView(this@BridgeActivity).apply {
                        text = "  ➜  "
                        setTextColor(cOrange)
                        setTypeface(null, Typeface.BOLD)
                    })
                    addView(flowPill("🌐 目标网站", cOrange))
                }
                hScroll.addView(flow)
                addView(hScroll)

                // Editable Hop Cards (Vertical stack for easy mobile touch)
                chain.hops.forEachIndexed { idx, hop ->
                    val isLast = idx == chain.hops.lastIndex
                    val color = when {
                        hop.kind == BridgeHopKind.RESIDENTIAL || isLast -> cOrange
                        hop.kind == BridgeHopKind.GROUP -> cGreen
                        else -> cInfo
                    }
                    val role = when {
                        isLast && hop.kind == BridgeHopKind.RESIDENTIAL -> "最终出口"
                        hop.kind == BridgeHopKind.RESIDENTIAL -> "住宅跳板"
                        hop.kind == BridgeHopKind.GROUP -> "订阅中转"
                        else -> "节点跳板"
                    }
                    val hopRow = LinearLayout(this@BridgeActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        background = roundedBg(cBg(), 12, color, 1)
                        setPadding(dp(12))
                        addView(TextView(this@BridgeActivity).apply {
                            text = "第 ${idx + 1} 跳 · $role  —  ${hop.label}"
                            textSize = 13f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(color)
                        })
                        addView(TextView(this@BridgeActivity).apply {
                            text = if (idx == 0) "直接接收手机加密流量" else "经第 $idx 跳转发（dialer-proxy）后到达本跳"
                            textSize = 11f
                            setTextColor(cMuted())
                            setPadding(0, dp(2), 0, dp(6))
                        })
                        val actions = LinearLayout(this@BridgeActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            addView(smallBtn("更换") { showEditHopDialog(chain, idx, hop) })
                            addView(smallBtn("↑ 上移", enabled = idx > 0) { moveHop(chain, idx, -1) })
                            addView(smallBtn("↓ 下移", enabled = !isLast) { moveHop(chain, idx, 1) })
                            addView(smallBtn("移除", textColor = cRed) {
                                updateChain(chain.id) { it.copy(hops = it.hops.filter { h -> h.id != hop.id }) }
                            })
                        }
                        addView(actions)
                    }
                    addView(hopRow, lpMatchWrap(bottom = 8))
                }

                // Add hop buttons
                val addRow = LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(smallBtn("+ 订阅中转") {
                        addHop(chain, BridgeHop(kind = BridgeHopKind.GROUP, refId = BridgeConstants.TRANSIT_GROUP_NAME, label = "前置中转组（普通订阅）"))
                    })
                    addView(smallBtn("+ 订阅节点") {
                        val first = sourceSummary.nodeNames.firstOrNull()
                        if (first == null) toast("当前源订阅暂无节点")
                        else addHop(chain, BridgeHop(kind = BridgeHopKind.NODE, refId = first, label = first))
                    })
                    addView(smallBtn("+ 住宅 IP") {
                        val res = state.residentialPool.firstOrNull()
                        if (res == null) toast("请先在「住宅 IP 池」导入 IP")
                        else addHop(chain, BridgeHop(kind = BridgeHopKind.RESIDENTIAL, refId = res.id, label = res.name))
                    })
                }
                addView(addRow)

                // Validation messages
                validation.errors.forEach { err ->
                    addView(TextView(this@BridgeActivity).apply {
                        text = "❌ $err"
                        textSize = 12f
                        setTextColor(cRed)
                        setPadding(0, dp(6), 0, 0)
                    })
                }
                validation.warnings.forEach { warn ->
                    addView(TextView(this@BridgeActivity).apply {
                        text = "⚠️ $warn"
                        textSize = 12f
                        setTextColor(cOrange)
                        setPadding(0, dp(6), 0, 0)
                    })
                }
            })
        }
        tabContent.addView(pipelineCard, lpMatchWrap())
    }

    private fun flowPill(label: String, color: Int): TextView = TextView(this).apply {
        text = label
        textSize = 11f
        setTypeface(null, Typeface.BOLD)
        setTextColor(color)
        background = roundedBg(Color.argb(30, Color.red(color), Color.green(color), Color.blue(color)), 20, color, 1)
        setPadding(dp(10), dp(5), dp(10), dp(5))
    }

    private fun smallBtn(label: String, enabled: Boolean = true, textColor: Int = cPrimary, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 11f
            isEnabled = enabled
            setTextColor(if (enabled) textColor else cMuted())
            insetTop = 0
            insetBottom = 0
            minimumHeight = dp(32)
            minHeight = dp(32)
            setPadding(dp(10), dp(2), dp(10), dp(2))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }

    private fun updateChain(chainId: String, updater: (BridgeChain) -> BridgeChain) {
        saveState(state.copy(chains = state.chains.map {
            if (it.id == chainId) updater(it).copy(updatedAt = System.currentTimeMillis()) else it
        }))
    }

    private fun addHop(chain: BridgeChain, hop: BridgeHop) {
        updateChain(chain.id) { it.copy(hops = it.hops + hop) }
    }

    private fun moveHop(chain: BridgeChain, index: Int, delta: Int) {
        val target = index + delta
        if (target !in chain.hops.indices) return
        val next = chain.hops.toMutableList()
        val moved = next.removeAt(index)
        next.add(target, moved)
        updateChain(chain.id) { it.copy(hops = next) }
    }

    private fun showRenameChainDialog(chain: BridgeChain) {
        val input = EditText(this).apply { setText(chain.name) }
        AlertDialog.Builder(this)
            .setTitle("修改链路名称")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) updateChain(chain.id) { it.copy(name = name) }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditHopDialog(chain: BridgeChain, index: Int, hop: BridgeHop) {
        val options = mutableListOf<Triple<BridgeHopKind, String, String>>()
        options.add(Triple(BridgeHopKind.GROUP, BridgeConstants.TRANSIT_GROUP_NAME, "🚀 前置中转组（手动选普通节点）"))
        options.add(Triple(BridgeHopKind.GROUP, BridgeConstants.AUTO_TRANSIT_GROUP_NAME, "⚡ 自动测速中转（自动选最快）"))
        sourceSummary.groupNames.forEach { options.add(Triple(BridgeHopKind.GROUP, it, "策略组 · $it")) }
        sourceSummary.nodeNames.forEach { options.add(Triple(BridgeHopKind.NODE, it, "节点 · $it")) }
        state.residentialPool.forEach { options.add(Triple(BridgeHopKind.RESIDENTIAL, it.id, "🏠 住宅IP · ${it.name} (${it.host}:${it.port})")) }

        AlertDialog.Builder(this)
            .setTitle("选择第 ${index + 1} 跳节点")
            .setItems(options.map { it.third }.toTypedArray()) { _, which ->
                val (kind, ref, label) = options[which]
                updateChain(chain.id) {
                    it.copy(hops = it.hops.mapIndexed { i, h ->
                        if (i == index) h.copy(kind = kind, refId = ref, label = label.substringAfter(" · ", label)) else h
                    })
                }
            }
            .show()
    }

    // ==================== TAB 2: Residential IP Pool ====================
    private fun renderPoolTab() {
        val topCard = cardView().apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12))
                addView(TextView(this@BridgeActivity).apply {
                    text = "🏠 个人住宅 IP 池（共 ${state.residentialPool.size} 个）"
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cText())
                })
                addView(TextView(this@BridgeActivity).apply {
                    text = "独立保存在手机本地，更新普通订阅不会覆盖或丢失。"
                    textSize = 12f
                    setTextColor(cMuted())
                    setPadding(0, dp(2), 0, dp(8))
                })
                addView(LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(MaterialButton(this@BridgeActivity).apply {
                        text = "批量粘贴导入"
                        textSize = 12f
                        setOnClickListener { showBatchImportDialog() }
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
                    addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = if (showSecrets) "隐藏密码" else "显示地址"
                        textSize = 12f
                        setOnClickListener {
                            showSecrets = !showSecrets
                            renderCurrentTab()
                        }
                    })
                })
            })
        }
        tabContent.addView(topCard, lpMatchWrap(bottom = 10))

        if (state.residentialPool.isEmpty()) {
            tabContent.addView(cardView().apply {
                addView(TextView(this@BridgeActivity).apply {
                    text = "还没有导入住宅 IP。\n支持一次粘贴多条：\nhost:port:user:pass\nsocks5://user:pass@host:port#备注\nhttp://user:pass@host:port#备注"
                    textSize = 13f
                    setTextColor(cMuted())
                    gravity = Gravity.CENTER
                    setPadding(dp(20))
                    setLineSpacing(dp(4).toFloat(), 1f)
                })
            }, lpMatchWrap())
            return
        }

        state.residentialPool.forEach { res ->
            val card = cardView(strokeColor = cOrange).apply {
                addView(LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12))
                    addView(TextView(this@BridgeActivity).apply {
                        text = "${res.name}  [${if (res.tls) "HTTPS" else res.protocol.label}]"
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(cText())
                    })
                    val maskedHost = if (showSecrets) res.host else res.host.replace(Regex("^(\\d+\\.\\d+)\\..*"), "$1.*.*")
                    addView(TextView(this@BridgeActivity).apply {
                        text = "$maskedHost:${res.port}" + if (!res.username.isNullOrEmpty()) " · 账号: ${if (showSecrets) res.username else "••••"}" else ""
                        textSize = 12f
                        typeface = Typeface.MONOSPACE
                        setTextColor(cMuted())
                        setPadding(0, dp(3), 0, dp(8))
                    })
                    addView(LinearLayout(this@BridgeActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(MaterialButton(this@BridgeActivity).apply {
                            text = "一键自动桥接"
                            textSize = 11f
                            setBackgroundColor(cOrange)
                            setOnClickListener {
                                triggerQuickAutoBridge(res)
                                currentTab = 0
                                renderCurrentTab()
                            }
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(8)
                        })
                        addView(smallBtn("删除", textColor = cRed) {
                            saveState(state.copy(residentialPool = state.residentialPool.filter { it.id != res.id }))
                        })
                    })
                })
            }
            tabContent.addView(card, lpMatchWrap(bottom = 8))
        }
    }

    private fun showBatchImportDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14))
        }
        val protocolSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@BridgeActivity, android.R.layout.simple_spinner_dropdown_item, listOf("默认协议：SOCKS5（推荐）", "默认协议：HTTP"))
        }
        val input = EditText(this).apply {
            hint = "socks5://user:pass@1.2.3.4:1080#美国住宅1\n1.2.3.5:3128:user:pass:日本住宅"
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            textSize = 12f
        }
        val preview = TextView(this).apply {
            text = "等待粘贴…"
            textSize = 12f
            setTextColor(cMuted())
            setPadding(0, dp(6), 0, 0)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val proto = if (protocolSpinner.selectedItemPosition == 1) ResidentialProtocol.HTTP else ResidentialProtocol.SOCKS5
                val res = BridgeEngine.parseResidentialProxies(s?.toString().orEmpty(), state.residentialPool, proto)
                preview.text = "可导入 ${res.proxies.size} 条 · 重复跳过 ${res.duplicates} 条 · 异常 ${res.invalidLines.size} 行"
            }
        })
        box.addView(protocolSpinner)
        box.addView(input, lpMatchWrap(top = 8))
        box.addView(preview)

        AlertDialog.Builder(this)
            .setTitle("批量粘贴导入住宅 IP")
            .setView(box)
            .setPositiveButton("确认导入") { _, _ ->
                val proto = if (protocolSpinner.selectedItemPosition == 1) ResidentialProtocol.HTTP else ResidentialProtocol.SOCKS5
                val parsed = BridgeEngine.parseResidentialProxies(input.text.toString(), state.residentialPool, proto)
                if (parsed.proxies.isNotEmpty()) {
                    saveState(state.copy(residentialPool = parsed.proxies + state.residentialPool))
                    toast("成功导入 ${parsed.proxies.size} 个住宅 IP")
                } else {
                    toast("没有可导入的新住宅 IP")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== TAB 3: Routing & CN Bypass ====================
    private fun renderRoutingTab() {
        val r = state.routing

        // CN Bypass Card
        tabContent.addView(switchCard(
            title = "绕过中国大陆网站（推荐开启）",
            desc = "自动直连 .cn、GEOSITE,cn、GEOIP,CN 与内网域名，使用国内 DoH 解析，不浪费住宅 IP 流量。",
            checked = r.bypassChina,
        ) { saveState(state.copy(routing = r.copy(bypassChina = it))) }, lpMatchWrap(bottom = 10))

        // Custom Direct Whitelist
        tabContent.addView(tokenListCard(
            title = "自定义直连白名单（DIRECT，最高优先级）",
            hint = "如：bilibili.com, taobao.com, qq.com",
            items = r.directDomains,
            color = cGreen,
            onAdd = { tokens -> saveState(state.copy(routing = r.copy(directDomains = (r.directDomains + tokens).distinct()))) },
            onRemove = { item -> saveState(state.copy(routing = r.copy(directDomains = r.directDomains - item))) },
        ), lpMatchWrap(bottom = 10))

        // Routing Mode Switch
        tabContent.addView(switchCard(
            title = "分流模式（按域名 / 应用走住宅 IP）",
            desc = "关闭时为「全部非大陆流量走住宅 IP」；开启后仅命中的规则走住宅 IP，其余走普通订阅或直连。",
            checked = r.mode == RoutingMode.SPLIT,
        ) {
            saveState(state.copy(routing = r.copy(mode = if (it) RoutingMode.SPLIT else RoutingMode.ALL)))
        }, lpMatchWrap(bottom = 10))

        if (r.mode == RoutingMode.SPLIT) {
            tabContent.addView(switchCard(
                title = "未命中流量回退到直连（DIRECT）",
                desc = "关闭时未命中流量走「🚀 前置中转组」普通订阅；开启时直接连接。",
                checked = r.unmatchedFallback == UnmatchedFallback.DIRECT,
            ) {
                saveState(state.copy(routing = r.copy(unmatchedFallback = if (it) UnmatchedFallback.DIRECT else UnmatchedFallback.TRANSIT)))
            }, lpMatchWrap(bottom = 10))

            // Presets
            tabContent.addView(cardView().apply {
                addView(LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12))
                    addView(TextView(this@BridgeActivity).apply {
                        text = "一键添加常用场景域名预设"
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(cText())
                    })
                    val cg = ChipGroup(this@BridgeActivity).apply { setPadding(0, dp(6), 0, 0) }
                    BRIDGE_ROUTING_PRESETS.forEach { preset ->
                        cg.addView(Chip(this@BridgeActivity).apply {
                            text = "+ ${preset.label} (${preset.domainSuffixes.size})"
                            setOnClickListener {
                                saveState(state.copy(routing = r.copy(domainSuffixes = (r.domainSuffixes + preset.domainSuffixes).distinct())))
                                toast("已添加「${preset.label}」域名规则")
                            }
                        })
                    }
                    addView(cg)
                })
            }, lpMatchWrap(bottom = 10))

            tabContent.addView(tokenListCard(
                title = "域名后缀（DOMAIN-SUFFIX → 住宅 IP）",
                hint = "如：openai.com, claude.ai, paypal.com",
                items = r.domainSuffixes,
                color = cPrimary,
                onAdd = { tokens -> saveState(state.copy(routing = r.copy(domainSuffixes = (r.domainSuffixes + tokens).distinct()))) },
                onRemove = { item -> saveState(state.copy(routing = r.copy(domainSuffixes = r.domainSuffixes - item))) },
            ), lpMatchWrap(bottom = 10))

            tabContent.addView(tokenListCard(
                title = "域名关键词（DOMAIN-KEYWORD → 住宅 IP）",
                hint = "如：anthropic, stripe, shopify",
                items = r.domainKeywords,
                color = cInfo,
                onAdd = { tokens -> saveState(state.copy(routing = r.copy(domainKeywords = (r.domainKeywords + tokens).distinct()))) },
                onRemove = { item -> saveState(state.copy(routing = r.copy(domainKeywords = r.domainKeywords - item))) },
            ), lpMatchWrap(bottom = 10))

            tabContent.addView(tokenListCard(
                title = "应用包名 / 进程名（PROCESS-NAME → 住宅 IP）",
                hint = "Android 可填应用包名，如：com.android.chrome",
                items = r.processNames,
                color = cOrange,
                onAdd = { tokens -> saveState(state.copy(routing = r.copy(processNames = (r.processNames + tokens).distinct()))) },
                onRemove = { item -> saveState(state.copy(routing = r.copy(processNames = r.processNames - item))) },
            ), lpMatchWrap())
        }
    }

    private fun tokenListCard(
        title: String,
        hint: String,
        items: List<String>,
        color: Int,
        onAdd: (List<String>) -> Unit,
        onRemove: (String) -> Unit,
    ): MaterialCardView = cardView().apply {
        addView(LinearLayout(this@BridgeActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12))
            addView(TextView(this@BridgeActivity).apply {
                text = "$title  (${items.size})"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(color)
            })
            val row = LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val input = EditText(this@BridgeActivity).apply {
                    this.hint = hint
                    textSize = 12f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                addView(input)
                addView(MaterialButton(this@BridgeActivity).apply {
                    text = "添加"
                    textSize = 12f
                    setOnClickListener {
                        val tokens = input.text.toString()
                            .split(Regex("[\\r\\n,;，；\\s]+"))
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        if (tokens.isNotEmpty()) {
                            onAdd(tokens)
                            input.setText("")
                        }
                    }
                })
            }
            addView(row)
            if (items.isNotEmpty()) {
                val cg = ChipGroup(this@BridgeActivity).apply { setPadding(0, dp(4), 0, 0) }
                items.forEach { token ->
                    cg.addView(Chip(this@BridgeActivity).apply {
                        text = token
                        isCloseIconVisible = true
                        setOnCloseIconClickListener { onRemove(token) }
                    })
                }
                addView(cg)
            }
        })
    }

    // ==================== TAB 4: Anti-Leak Protection ====================
    private fun renderAntiLeakTab() {
        val a = state.antiLeak
        tabContent.addView(switchCard(
            title = "强制 fake-ip DNS 模式（防 DNS 泄漏）",
            desc = "域名由代理链路内部解析，避免运营商 DNS 暴露真实位置；大陆域名自动走国内 DoH。",
            checked = a.forceFakeIp,
        ) { saveState(state.copy(antiLeak = a.copy(forceFakeIp = it))) }, lpMatchWrap(bottom = 10))

        tabContent.addView(switchCard(
            title = "断链保护 Kill-Switch（宁断不漏）",
            desc = "住宅 IP 掉线时禁止回退到 DIRECT 直连，防止瞬间暴露真实 IP。",
            checked = a.killSwitch,
        ) { saveState(state.copy(antiLeak = a.copy(killSwitch = it))) }, lpMatchWrap(bottom = 10))

        tabContent.addView(switchCard(
            title = "关闭 IPv6（防双栈泄漏）",
            desc = "大多数住宅 IP 为纯 IPv4，关闭 IPv6 可防止浏览器或应用绕过代理。",
            checked = a.disableIpv6,
        ) { saveState(state.copy(antiLeak = a.copy(disableIpv6 = it))) }, lpMatchWrap(bottom = 10))

        // Custom DoH DNS
        tabContent.addView(cardView().apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12))
                addView(TextView(this@BridgeActivity).apply {
                    text = "远程加密 DNS（DoH，每行一个）"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cText())
                })
                val input = EditText(this@BridgeActivity).apply {
                    setText(a.dnsServers.joinToString("\n"))
                    minLines = 2
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    typeface = Typeface.MONOSPACE
                    textSize = 12f
                }
                addView(input, lpMatchWrap(top = 6, bottom = 6))
                addView(MaterialButton(this@BridgeActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "保存 DNS 设置"
                    textSize = 12f
                    setOnClickListener {
                        val list = input.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                            .ifEmpty { DEFAULT_DNS_SERVERS }
                        saveState(state.copy(antiLeak = a.copy(dnsServers = list)))
                        toast("已保存远程 DNS 设置")
                    }
                })
            })
        }, lpMatchWrap())
    }

    private fun switchCard(title: String, desc: String, checked: Boolean, onToggle: (Boolean) -> Unit): MaterialCardView =
        cardView(strokeColor = if (checked) cGreen else null).apply {
            addView(LinearLayout(this@BridgeActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14))
                val col = LinearLayout(this@BridgeActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10)
                    }
                    addView(TextView(this@BridgeActivity).apply {
                        text = title
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(cText())
                    })
                    addView(TextView(this@BridgeActivity).apply {
                        text = desc
                        textSize = 12f
                        setTextColor(cMuted())
                        setPadding(0, dp(3), 0, 0)
                        setLineSpacing(dp(2).toFloat(), 1f)
                    })
                }
                val sw = SwitchMaterial(this@BridgeActivity).apply {
                    isChecked = checked
                    setOnCheckedChangeListener { _, valChecked -> onToggle(valChecked) }
                }
                addView(col)
                addView(sw)
            })
        }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
