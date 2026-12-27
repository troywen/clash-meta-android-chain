package com.github.kr328.clash

import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.design.ChainProxyDesign
import com.github.kr328.clash.design.model.ChainConfig
import com.github.kr328.clash.design.model.ChainNode
import com.github.kr328.clash.design.model.ExitIpInfo
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

class ChainProxyActivity : BaseActivity<ChainProxyDesign>() {
    private var config = ChainConfig()

    override suspend fun main() {
        config = loadConfig()

        val design = ChainProxyDesign(this)
        setContentDesign(design)
        design.render(config, clashRunning)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ClashStart, Event.ClashStop, Event.ProfileLoaded, Event.ServiceRecreated -> {
                            design.render(config, clashRunning)
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive { req ->
                    when (req) {
                        ChainProxyDesign.Request.Add -> {
                            val (groups, proxies) = loadFrontCandidates()
                            val created = design.editNode(null, groups, proxies) ?: return@onReceive
                            saveConfig(design, config.copy(nodes = config.nodes + created))
                        }
                        is ChainProxyDesign.Request.Edit -> {
                            val (groups, proxies) = loadFrontCandidates()
                            val updated = design.editNode(req.node, groups, proxies) ?: return@onReceive
                            val next = config.nodes.map { if (it.id == updated.id) updated else it }
                            saveConfig(design, config.copy(nodes = next))
                        }
                        is ChainProxyDesign.Request.Delete -> {
                            if (design.requestDeleteConfirm(req.node)) {
                                val next = config.nodes.filterNot { it.id == req.node.id }
                                saveConfig(design, config.copy(nodes = next))
                            }
                        }
                        is ChainProxyDesign.Request.Toggle -> {
                            val next = config.nodes.map {
                                if (it.id == req.node.id) it.copy(enabled = req.enabled) else it
                            }
                            saveConfig(design, config.copy(nodes = next))
                        }
                        is ChainProxyDesign.Request.Settings -> {
                            saveConfig(design, req.config)
                        }
                        is ChainProxyDesign.Request.Check -> {
                            checkNode(design, req.node)
                        }
                        ChainProxyDesign.Request.CheckGroup -> {
                            checkGroup(design)
                        }
                    }
                }
            }
        }
    }

    private suspend fun loadConfig(): ChainConfig {
        val raw = runCatching { withClash { queryChains() } }.getOrDefault("")
        return ChainConfig.parse(raw)
    }

    private suspend fun saveConfig(design: ChainProxyDesign, next: ChainConfig, toast: Boolean = true) {
        config = next
        withClash { patchChains(config.toJson()) }
        design.render(config, clashRunning)
        if (toast) {
            val msg = if (clashRunning) "已保存并热重载配置" else "已保存，启动代理后自动生效"
            design.showToast(msg, ToastDuration.Short)
        }
    }

    private suspend fun loadFrontCandidates(): Pair<List<String>, List<String>> {
        if (!clashRunning) return emptyList<String>() to emptyList()

        val excluded = buildSet {
            add("DIRECT")
            add("REJECT")
            add("REJECT-DROP")
            add("COMPATIBLE")
            add("PASS")
            add("PASS-RULE")
            add("GLOBAL")
            add(config.groupName.replace("`", "").trim())
            add(config.frontGroupName.replace("`", "").trim())
            config.nodes.forEach { add(it.runtimeName) }
        }

        return runCatching {
            val global = withClash { queryProxyGroup("GLOBAL", ProxySort.Default) }
            val groups = mutableListOf<String>()
            val proxies = mutableListOf<String>()
            for (p in global.proxies) {
                if (p.name in excluded) continue
                if (p.isGroup) {
                    groups.add(p.name)
                } else {
                    proxies.add(p.name)
                }
            }
            groups to proxies
        }.getOrDefault(emptyList<String>() to emptyList())
    }

    private suspend fun waitProfileReload() {
        withTimeoutOrNull(4000L) {
            while (isActive) {
                val ev = events.receive()
                if (ev == Event.ProfileLoaded) break
            }
        }
        delay(200L)
    }

    private suspend fun checkNode(design: ChainProxyDesign, node: ChainNode) {
        if (!clashRunning) {
            design.showMessage("服务未启动", "请先回到主页启动代理服务，然后再检测出口 IP。")
            return
        }
        if (!config.enabled || !node.enabled) {
            design.showMessage("节点未启用", "请先开启「启用多重桥接」和该落地节点的开关，等待配置重载后再检测。")
            return
        }

        val (exitInfo, frontInfo, frontName) = design.withProgress("正在通过桥接链路检测出口 IP…") {
            val expectedFront = config.frontRuntimeName(node)
            coroutineScope {
                val exitDeferred = async {
                    ExitIpInfo.parse(withClash { queryExitIp(node.runtimeName) })
                }
                val frontDeferred = expectedFront?.let { fn ->
                    async {
                        ExitIpInfo.parse(withClash { queryExitIp(fn) })
                    }
                }
                val exitRes = exitDeferred.await()
                val actualFrontName = exitRes.dialerPath.substringBefore(" → ").ifBlank { expectedFront ?: "" }
                val frontRes = when {
                    actualFrontName.isBlank() -> null
                    actualFrontName == expectedFront && frontDeferred != null -> frontDeferred.await()
                    else -> ExitIpInfo.parse(withClash { queryExitIp(actualFrontName) })
                }
                Triple(exitRes, frontRes, actualFrontName.ifBlank { null })
            }
        }

        val report = buildReport(
            targetLabel = "${node.runtimeName} (${node.type.uppercase()})",
            isDirect = node.dialer == ChainNode.DIALER_DIRECT,
            frontName = frontName,
            frontInfo = frontInfo,
            exitInfo = exitInfo,
        )

        val altType = if (node.type == ChainNode.TYPE_HTTP) ChainNode.TYPE_SOCKS5 else ChainNode.TYPE_HTTP
        val actionLabel = if (!exitInfo.ok) "切换为 ${altType.uppercase()} 并重试" else null

        val shouldSwitch = design.showMessage(
            title = if (exitInfo.ok) "出口 IP 检测结果" else "出口 IP 检测失败",
            message = report,
            actionLabel = actionLabel,
        )

        if (shouldSwitch) {
            val updated = node.copy(type = altType)
            val next = config.nodes.map { if (it.id == updated.id) updated else it }
            // Drain any stale events before triggering reload
            while (events.tryReceive().isSuccess) Unit
            saveConfig(design, config.copy(nodes = next), toast = false)
            design.withProgress("已切换为 ${altType.uppercase()}，正在重载配置…") {
                waitProfileReload()
            }
            checkNode(design, updated)
        }
    }

    private suspend fun checkGroup(design: ChainProxyDesign) {
        if (!clashRunning) {
            design.showMessage("服务未启动", "请先回到主页启动代理服务，然后再检测出口 IP。")
            return
        }
        if (!config.enabled || config.nodes.none { it.enabled }) {
            design.showMessage("未启用落地节点", "请先开启多重桥接并至少启用一个落地节点。")
            return
        }

        val groupName = config.groupName.replace("`", "").trim().ifEmpty { ChainConfig.DEFAULT_GROUP_NAME }
        val (exitInfo, frontInfo, frontName) = design.withProgress("正在检测「$groupName」当前出口 IP…") {
            val exitRes = ExitIpInfo.parse(withClash { queryExitIp(groupName) })
            val actualFront = exitRes.dialerPath.substringBefore(" → ").takeIf { it.isNotBlank() }
            val frontRes = actualFront?.let { fn ->
                ExitIpInfo.parse(withClash { queryExitIp(fn) })
            }
            Triple(exitRes, frontRes, actualFront)
        }

        val report = buildReport(
            targetLabel = groupName,
            isDirect = frontName == null,
            frontName = frontName,
            frontInfo = frontInfo,
            exitInfo = exitInfo,
        )

        design.showMessage(
            title = if (exitInfo.ok) "当前落地出口 IP" else "出口 IP 检测失败",
            message = report,
        )
    }

    private fun buildReport(
        targetLabel: String,
        isDirect: Boolean,
        frontName: String?,
        frontInfo: ExitIpInfo?,
        exitInfo: ExitIpInfo,
    ): String = buildString {
        appendLine("【检测对象】$targetLabel")
        val path = when {
            exitInfo.dialerPath.isNotBlank() && exitInfo.resolvedPath.isNotBlank() ->
                "手机 → ${exitInfo.dialerPath} → ${exitInfo.resolvedPath} → 目标网站"
            exitInfo.resolvedPath.isNotBlank() && isDirect ->
                "手机 → ${exitInfo.resolvedPath}（直连） → 目标网站"
            exitInfo.resolvedPath.isNotBlank() ->
                "手机 → ${exitInfo.resolvedPath} → 目标网站"
            else -> null
        }
        if (path != null) {
            appendLine("【实际链路】$path")
        }
        appendLine()

        if (!isDirect && frontInfo != null) {
            appendLine("━━ 前置出口（${frontName ?: "机场"}）━━")
            if (frontInfo.ok) {
                appendLine("IP：${frontInfo.ip}")
                if (frontInfo.location.isNotBlank()) appendLine("地区：${frontInfo.location}")
                val org = listOf(frontInfo.isp, frontInfo.asn).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                if (org.isNotBlank()) appendLine("运营商：$org")
                appendLine("性质：${frontInfo.kind}")
                appendLine("耗时：${frontInfo.latencyMs} ms（${frontInfo.source}）")
            } else {
                appendLine("❌ 前置查询失败：${frontInfo.error}")
            }
            appendLine()
        }

        appendLine("━━ 最终出口（住宅IP）━━")
        if (exitInfo.ok) {
            appendLine("IP：${exitInfo.ip}")
            if (exitInfo.location.isNotBlank()) appendLine("地区：${exitInfo.location}")
            val org = listOf(exitInfo.isp, exitInfo.asn).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            if (org.isNotBlank()) appendLine("运营商：$org")
            appendLine("性质：${exitInfo.kind}")
            appendLine("耗时：${exitInfo.latencyMs} ms（${exitInfo.source}）")
        } else {
            appendLine("❌ 连接失败：${exitInfo.error}")
            appendLine()
            appendLine("排查建议：")
            appendLine("1. 商家只给 IP:端口:用户名:密码 时，如果不确定协议，点下方按钮切换 SOCKS5 / HTTP 再试；")
            appendLine("2. 检查前置节点是否能正常上网（可在「代理」页切换「${config.frontGroupName}」里的机场节点）；")
            appendLine("3. 确认住宅 IP 仍在有效期内、用户名密码无多余空格，且未限制白名单 IP。")
        }

        if (exitInfo.ok) {
            appendLine()
            appendLine("━━ 诊断结论 ━━")
            when {
                frontInfo != null && frontInfo.ok && exitInfo.ip == frontInfo.ip ->
                    append("⚠️ 最终出口 IP 与前置 IP 相同，请确认落地节点地址是否与前置重合。")
                frontInfo != null && frontInfo.ok && exitInfo.hasFlags && !exitInfo.hosting ->
                    append("✅ 桥接成功！最终出口已从前置（${frontInfo.ip}）切换为住宅/家宽 IP（${exitInfo.ip}）。")
                frontInfo != null && frontInfo.ok && exitInfo.hasFlags && exitInfo.hosting ->
                    append("⚠️ 桥接已生效（IP 已从 ${frontInfo.ip} 变为 ${exitInfo.ip}），但该出口被检测源识别为机房/数据中心 IP，请向商家核实。")
                frontInfo != null && frontInfo.ok ->
                    append("✅ 桥接已生效！最终出口 IP 已从前置（${frontInfo.ip}）切换为 ${exitInfo.ip}。")
                exitInfo.hasFlags && !exitInfo.hosting ->
                    append("✅ 连接成功，当前出口为住宅/家宽 IP（${exitInfo.ip}）。")
                else ->
                    append("✅ 连接成功，当前最终出口 IP 为 ${exitInfo.ip}。")
            }
        }
    }
}
