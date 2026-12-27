package com.github.kr328.clash.design

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.github.kr328.clash.design.model.ChainConfig
import com.github.kr328.clash.design.model.ChainNode
import com.github.kr328.clash.design.model.ProxyLineParser
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * UI of "多重桥接 · 住宅IP落地". Built programmatically (no data binding)
 * to keep the patch small and self-contained.
 */
class ChainProxyDesign(context: Context) : Design<ChainProxyDesign.Request>(context) {
    sealed class Request {
        object Add : Request()
        object CheckGroup : Request()
        data class Edit(val node: ChainNode) : Request()
        data class Delete(val node: ChainNode) : Request()
        data class Check(val node: ChainNode) : Request()
        data class Toggle(val node: ChainNode, val enabled: Boolean) : Request()
        data class Settings(val config: ChainConfig) : Request()
    }

    private val ctx = context
    private val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(24))
    }

    override val root: View = container

    private var config = ChainConfig()
    private var running = false

    init {
        // toolbar
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        val back = ImageView(context).apply {
            setImageResource(R.drawable.ic_baseline_arrow_back)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            imageTintList = ColorStateList.valueOf(attrColor(android.R.attr.textColorPrimary))
            background = attrDrawable(android.R.attr.selectableItemBackgroundBorderless)
            setOnClickListener { (ctx as? AppCompatActivity)?.onBackPressedDispatcher?.onBackPressed() }
        }
        val title = TextView(context).apply {
            text = ctx.getString(R.string.chain_proxy)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(attrColor(android.R.attr.textColorPrimary))
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(56), dp(56)))
        bar.addView(title)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(content)
        }

        container.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        container.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(sys.left, sys.top, sys.right, maxOf(sys.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(container)
    }

    // ---------------------------------------------------------------- render

    suspend fun render(config: ChainConfig, running: Boolean) = withContext(Dispatchers.Main) {
        this@ChainProxyDesign.config = config
        this@ChainProxyDesign.running = running

        content.removeAllViews()

        content.addView(statusBanner())
        content.addView(settingsCard())

        content.addView(sectionHeader("落地节点（住宅IP）", "添加") { requests.trySend(Request.Add) })

        if (config.nodes.isEmpty()) {
            content.addView(hint("还没有落地节点。点击右上角「添加」，粘贴商家给你的 IP:端口:用户名:密码 即可。"))
        } else {
            config.nodes.forEach { content.addView(nodeCard(it)) }

            content.addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "检测「${config.groupName}」当前出口 IP"
                setOnClickListener { requests.trySend(Request.CheckGroup) }
            }, lp(top = 8))
        }

        content.addView(sectionHeader("工作原理", null, null))
        content.addView(hint(HELP_TEXT))
    }

    private fun statusBanner(): View {
        val text = when {
            !running -> "⚪ 代理服务未启动：可以先配置，启动后自动生效；出口检测需要服务运行。"
            !config.enabled -> "⏸ 多重桥接已关闭。"
            config.nodes.none { it.enabled } -> "⚪ 没有已启用的落地节点。"
            else -> "🟢 已生效：手机 → 前置节点(机场) → 住宅IP → 目标网站"
        }
        return hint(text).apply { setTypeface(typeface, Typeface.BOLD) }
    }

    private fun settingsCard(): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }

        box.addView(switchRow("启用多重桥接", "关闭后恢复为原始订阅配置", config.enabled) {
            requests.trySend(Request.Settings(config.copy(enabled = it)))
        })
        box.addView(switchRow(
            "加入订阅的策略组",
            "把「${config.groupName}」加入订阅中所有手动选择的策略组，方便在「代理」页切换",
            config.expose
        ) {
            requests.trySend(Request.Settings(config.copy(expose = it)))
        })
        box.addView(switchRow(
            "置顶为默认出口",
            "放到策略组第一位：没有手动选过的策略组默认走住宅IP（直连 / 拦截类策略组不受影响）",
            config.pinToTop
        ) {
            requests.trySend(Request.Settings(config.copy(pinToTop = it)))
        })

        val frontLabel = when (config.frontGroupType) {
            ChainConfig.FRONT_URL_TEST -> "自动测速（选延迟最低的机场节点）"
            ChainConfig.FRONT_FALLBACK -> "故障转移（节点失效时自动切换）"
            else -> "手动选择（在「代理」页挑选机场节点）"
        }
        box.addView(clickRow("「${config.frontGroupName}」工作方式", frontLabel) { pickFrontType() })

        return card(box)
    }

    private fun nodeCard(node: ChainNode): View {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val name = TextView(ctx).apply {
            text = "🏠 " + node.runtimeName
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(attrColor(android.R.attr.textColorPrimary))
        }
        val sw = SwitchCompat(ctx).apply {
            isChecked = node.enabled
            setOnCheckedChangeListener { _, checked -> requests.trySend(Request.Toggle(node, checked)) }
        }
        head.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(sw)
        box.addView(head)

        val auth = if (node.username.isNotEmpty()) " · 有认证" else ""
        val tls = if (node.tls) " · TLS" else ""
        box.addView(small("${node.type.uppercase()}  ${maskServer(node.server)}:${node.port}$auth$tls"))
        box.addView(small("链路：手机 → ${dialerLabel(node.dialer)} → 住宅IP → 网站"))

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        fun action(text: String, block: () -> Unit) = MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            this.text = text
            setOnClickListener { block() }
        }
        actions.addView(action("检测出口") { requests.trySend(Request.Check(node)) })
        actions.addView(action("编辑") { requests.trySend(Request.Edit(node)) })
        actions.addView(action("删除") { requests.trySend(Request.Delete(node)) })
        box.addView(actions)

        return card(box)
    }

    // --------------------------------------------------------------- dialogs

    private fun pickFrontType() {
        val values = arrayOf(ChainConfig.FRONT_SELECT, ChainConfig.FRONT_URL_TEST, ChainConfig.FRONT_FALLBACK)
        val labels = arrayOf(
            "手动选择（在「代理」页挑选机场节点）",
            "自动测速（选延迟最低的机场节点）",
            "故障转移（节点失效时自动切换）"
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle("自动前置组工作方式")
            .setSingleChoiceItems(labels, values.indexOf(config.frontGroupType).coerceAtLeast(0)) { d, which ->
                d.dismiss()
                requests.trySend(Request.Settings(config.copy(frontGroupType = values[which])))
            }
            .show()
    }

    suspend fun requestDeleteConfirm(node: ChainNode): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c ->
            val d = MaterialAlertDialogBuilder(ctx)
                .setTitle("删除落地节点")
                .setMessage("确定删除「${node.runtimeName}」？")
                .setPositiveButton("删除") { _, _ -> if (c.isActive) c.resume(true) }
                .setNegativeButton("取消") { _, _ -> if (c.isActive) c.resume(false) }
                .setOnCancelListener { if (c.isActive) c.resume(false) }
                .show()
            c.invokeOnCancellation { d.dismiss() }
        }
    }

    suspend fun showMessage(
        title: String,
        message: CharSequence,
        actionLabel: String? = null,
    ): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c ->
            val builder = MaterialAlertDialogBuilder(ctx)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("好的") { _, _ -> if (c.isActive) c.resume(false) }
                .setOnCancelListener { if (c.isActive) c.resume(false) }
            if (actionLabel != null) {
                builder.setNeutralButton(actionLabel) { _, _ -> if (c.isActive) c.resume(true) }
            }
            val d = builder.show()
            d.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
            c.invokeOnCancellation { d.dismiss() }
        }
    }

    suspend fun <T> withProgress(message: String, block: suspend () -> T): T {
        val dialog = withContext(Dispatchers.Main) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), dp(24), dp(24), dp(24))
                addView(ProgressBar(ctx))
                addView(TextView(ctx).apply {
                    text = message
                    setPadding(dp(16), 0, 0, 0)
                })
            }
            MaterialAlertDialogBuilder(ctx).setView(row).setCancelable(false).show()
        }
        try {
            return block()
        } finally {
            withContext(Dispatchers.Main) { dialog.dismiss() }
        }
    }

    /**
     * Shows the add / edit dialog. [groups] and [proxies] are the proxy groups
     * and individual subscription nodes of the running profile, offered as
     * front proxy candidates.
     */
    suspend fun editNode(
        initial: ChainNode?,
        groups: List<String>,
        proxies: List<String>,
    ): ChainNode? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { c ->
            val node = initial ?: ChainNode()
            var dialer = node.dialer

            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
            }

            val paste = field("快速粘贴（IP:端口:用户名:密码）", "", multiLine = true)
            paste.second.hint = null
            val name = field("名称", node.name)
            val server = field("服务器地址 / IP", node.server)
            val port = field("端口", if (node.port > 0) node.port.toString() else "", InputType.TYPE_CLASS_NUMBER)
            val user = field("用户名（可选）", node.username)
            val pass = field("密码（可选）", node.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)

            val typeGroup = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
            val socks = RadioButton(ctx).apply { text = "SOCKS5"; id = View.generateViewId() }
            val http = RadioButton(ctx).apply { text = "HTTP"; id = View.generateViewId() }
            typeGroup.addView(socks)
            typeGroup.addView(http)
            typeGroup.check(if (node.type == ChainNode.TYPE_HTTP) http.id else socks.id)

            val tls = CheckBox(ctx).apply { text = "启用 TLS（商家注明 HTTPS / SOCKS5-TLS 时才勾选）"; isChecked = node.tls }
            val skip = CheckBox(ctx).apply { text = "跳过证书验证"; isChecked = node.skipCertVerify }
            val udp = CheckBox(ctx).apply { text = "UDP 转发（仅 SOCKS5，需前置与住宅IP均支持）"; isChecked = node.udp }

            val parsedHint = small("支持：IP:端口:用户名:密码、用户名:密码@IP:端口、socks5://… / http://… 链接")

            paste.first.editText?.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val p = ProxyLineParser.parse(s?.toString() ?: "") ?: run {
                        if (!s.isNullOrBlank()) parsedHint.text = "❌ 无法识别，请检查格式"
                        return
                    }
                    server.second.setText(p.server)
                    port.second.setText(p.port.toString())
                    user.second.setText(p.username)
                    pass.second.setText(p.password)
                    p.type?.let { typeGroup.check(if (it == ChainNode.TYPE_HTTP) http.id else socks.id) }
                    if (p.tls) tls.isChecked = true
                    if (name.second.text.isNullOrBlank()) name.second.setText("住宅IP ${p.server}")
                    parsedHint.text = "✅ 已识别：${p.server}:${p.port}" +
                            (if (p.username.isNotEmpty()) "（含用户名密码）" else "") +
                            (if (p.type == null) "。商家没写协议时一般先试 SOCKS5，不通再换 HTTP" else "")
                }
            })

            val dialerView = clickRow("前置节点（经由哪个机场节点/策略组）", dialerLabel(dialer)) {}
            dialerView.setOnClickListener {
                pickDialer(groups, proxies, dialer) { picked ->
                    dialer = picked
                    (dialerView.getChildAt(1) as TextView).text = dialerLabel(picked)
                }
            }

            box.addView(paste.first)
            box.addView(parsedHint)
            box.addView(name.first, lp(top = 8))
            box.addView(small("协议类型"), lp(top = 8))
            box.addView(typeGroup)
            box.addView(server.first)
            box.addView(port.first)
            box.addView(user.first)
            box.addView(pass.first)
            box.addView(dialerView, lp(top = 8))
            box.addView(tls)
            box.addView(skip)
            box.addView(udp)

            val scroll = ScrollView(ctx).apply { addView(box) }

            val dialog = MaterialAlertDialogBuilder(ctx)
                .setTitle(if (initial == null) "添加落地节点" else "编辑落地节点")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消") { _, _ -> if (c.isActive) c.resume(null) }
                .setOnCancelListener { if (c.isActive) c.resume(null) }
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val host = server.second.text.toString().trim()
                    val portNum = port.second.text.toString().trim().toIntOrNull()

                    server.first.error = if (host.isEmpty()) "请填写服务器地址" else null
                    port.first.error = if (portNum == null || portNum !in 1..65535) "端口应为 1-65535" else null
                    if (host.isEmpty() || portNum == null || portNum !in 1..65535) return@setOnClickListener

                    val result = node.copy(
                        name = name.second.text.toString().trim().ifEmpty { "住宅IP $host" },
                        type = if (typeGroup.checkedRadioButtonId == http.id) ChainNode.TYPE_HTTP else ChainNode.TYPE_SOCKS5,
                        server = host,
                        port = portNum,
                        username = user.second.text.toString().trim(),
                        password = pass.second.text.toString(),
                        tls = tls.isChecked,
                        skipCertVerify = skip.isChecked,
                        udp = udp.isChecked,
                        dialer = dialer,
                    )
                    dialog.dismiss()
                    if (c.isActive) c.resume(result)
                }
            }

            dialog.show()
            c.invokeOnCancellation { dialog.dismiss() }
        }
    }

    private fun pickDialer(
        groups: List<String>,
        proxies: List<String>,
        current: String,
        onPicked: (String) -> Unit
    ) {
        val values = mutableListOf(ChainNode.DIALER_AUTO, ChainNode.DIALER_DIRECT)
        val labels = mutableListOf(
            dialerLabel(ChainNode.DIALER_AUTO),
            dialerLabel(ChainNode.DIALER_DIRECT),
        )
        for (g in groups) {
            if (g !in values) {
                values.add(g)
                labels.add("📂 策略组：$g")
            }
        }
        for (p in proxies) {
            if (p !in values) {
                values.add(p)
                labels.add("✈️ 订阅节点：$p")
            }
        }
        labels.add("✏️ 手动输入名称…")

        val title = if (groups.isEmpty() && proxies.isEmpty())
            "选择前置（启动服务后可列出订阅里的策略组和节点）"
        else
            "选择前置策略组或节点"

        MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), values.indexOf(current)) { d, which ->
                d.dismiss()
                if (which < values.size) {
                    onPicked(values[which])
                } else {
                    val input = field("策略组或节点名称（需与订阅中完全一致）", if (current.startsWith("@")) "" else current)
                    val wrap = FrameLayout(ctx).apply {
                        setPadding(dp(20), dp(8), dp(20), 0)
                        addView(input.first)
                    }
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("手动输入前置")
                        .setView(wrap)
                        .setPositiveButton("确定") { _, _ ->
                            val v = input.second.text.toString().trim()
                            if (v.isNotEmpty()) onPicked(v)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .show()
    }

    fun dialerLabel(dialer: String): String = when (dialer) {
        ChainNode.DIALER_AUTO, "" -> "🔗 自动前置组「${config.frontGroupName}」（订阅全部节点，推荐）"
        ChainNode.DIALER_DIRECT -> "直连（不经过机场，直接连住宅IP）"
        else -> dialer
    }

    // ------------------------------------------------------------- helpers

    private fun maskServer(s: String): String {
        val parts = s.split('.')
        return if (parts.size == 4 && parts.all { it.toIntOrNull() != null })
            "${parts[0]}.${parts[1]}.*.${parts[3]}"
        else s
    }

    private fun field(
        hint: String,
        value: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        multiLine: Boolean = false
    ): Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(ctx)
        val edit = TextInputEditText(layout.context).apply {
            this.inputType = if (multiLine) inputType or InputType.TYPE_TEXT_FLAG_MULTI_LINE else inputType
            setText(value)
            if (!multiLine) maxLines = 1
        }
        layout.hint = hint
        layout.addView(edit)
        return layout to edit
    }

    private fun switchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(attrColor(android.R.attr.textColorPrimary))
        })
        texts.addView(small(summary))
        val sw = SwitchCompat(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        return row
    }

    private fun clickRow(title: String, value: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            background = attrDrawable(android.R.attr.selectableItemBackground)
            addView(TextView(ctx).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(attrColor(android.R.attr.textColorPrimary))
            })
            addView(small(value).apply { setTextColor(attrColor(com.google.android.material.R.attr.colorPrimary)) })
            setOnClickListener { onClick() }
        }
    }

    private fun sectionHeader(title: String, action: String?, onAction: (() -> Unit)?): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), 0, dp(4))
        }
        row.addView(TextView(ctx).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(attrColor(com.google.android.material.R.attr.colorPrimary))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null && onAction != null) {
            row.addView(MaterialButton(ctx).apply {
                text = action
                setIconResource(R.drawable.ic_baseline_add)
                setOnClickListener { onAction() }
            })
        }
        return row
    }

    private fun card(child: View): View = MaterialCardView(ctx).apply {
        radius = dp(12).toFloat()
        cardElevation = dp(1).toFloat()
        useCompatPadding = true
        addView(child)
    }

    private fun hint(text: String) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setLineSpacing(0f, 1.2f)
        setPadding(dp(4), dp(8), dp(4), dp(8))
        setTextColor(attrColor(android.R.attr.textColorSecondary))
    }

    private fun small(text: String) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(attrColor(android.R.attr.textColorSecondary))
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun attrColor(attr: Int): Int {
        val tv = TypedValue()
        ctx.theme.resolveAttribute(attr, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(ctx, tv.resourceId) else tv.data
    }

    private fun attrDrawable(attr: Int) = TypedValue().let {
        ctx.theme.resolveAttribute(attr, it, true)
        if (it.resourceId != 0) ContextCompat.getDrawable(ctx, it.resourceId) else null
    }

    companion object {
        private const val HELP_TEXT =
            "• 普通订阅（机场）负责「翻墙 + 加速」，住宅IP负责「最终出口」。流量路径：手机 → 机场节点 → 住宅IP → 目标网站，网站看到的是住宅IP。\n" +
            "• 落地节点会在每次加载配置时自动注入，订阅更新不会丢失，也不会修改原订阅文件。\n" +
            "• 前置推荐「自动前置组」：它包含订阅的全部节点，你可以在「代理」页的「🔗 前置节点」里切换机场节点；也可以直接选订阅里的某个策略组（如香港/自动选择）。\n" +
            "• 开启「加入订阅的策略组」后，在「代理」页的主策略组（如 节点选择）里选中「🏠 住宅IP落地」即可让对应流量走住宅IP。\n" +
            "• 商家只给 IP:端口:用户名:密码 时，一般先选 SOCKS5，点「检测出口」看是否成功；不通再改 HTTP。\n" +
            "• 检测结果中「前置出口」应为机场IP，「最终出口」应为住宅IP，且类型为住宅/家庭宽带。"
    }
}
