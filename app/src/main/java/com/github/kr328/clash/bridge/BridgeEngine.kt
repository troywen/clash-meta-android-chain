package com.github.kr328.clash.bridge

import java.net.URI
import java.net.URLDecoder

object BridgeEngine {
    private val schemeRegex = Regex("^(socks5h?|socks|https?)://(.+)$", RegexOption.IGNORE_CASE)
    private val flowNameRegex = Regex("""(?:^|[,\s{])["']?name["']?\s*:\s*("([^"]*)"|'([^']*)'|([^,}\r\n]+))""")
    private val blockNameRegex = Regex("""^\s*-\s+["']?name["']?\s*:\s*("([^"]*)"|'([^']*)'|([^#\r\n]+))""")
    private val inlineNameRegex = Regex("""^\s*["']?name["']?\s*:\s*("([^"]*)"|'([^']*)'|([^#\r\n]+))""")

    private fun normalizePort(raw: String): Int? {
        val port = raw.trim().toIntOrNull() ?: return null
        return if (port in 1..65535) port else null
    }

    private fun decodeSafe(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    private fun parseHostPort(segment: String): Pair<String, Int>? {
        val trimmed = segment.trim()
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close < 0) return null
            val host = trimmed.substring(1, close).trim()
            val rest = trimmed.substring(close + 1)
            if (!rest.startsWith(":")) return null
            val port = normalizePort(rest.substring(1)) ?: return null
            return if (host.isNotEmpty()) host to port else null
        }
        val colon = trimmed.lastIndexOf(':')
        if (colon <= 0) return null
        val host = trimmed.substring(0, colon).trim()
        val port = normalizePort(trimmed.substring(colon + 1)) ?: return null
        return if (host.isNotEmpty()) host to port else null
    }

    private fun defaultName(protocol: ResidentialProtocol, host: String, port: Int, note: String?): String =
        if (!note.isNullOrBlank()) note.trim() else "住宅IP-${protocol.label}-$host:$port"

    fun parseResidentialLine(rawLine: String): Pair<ResidentialProxy?, String?> {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) return null to "空行"

        val hashIdx = trimmed.indexOf('#')
        val note = if (hashIdx >= 0) decodeSafe(trimmed.substring(hashIdx + 1).trim()).ifBlank { null } else null
        val main = if (hashIdx >= 0) trimmed.substring(0, hashIdx).trim() else trimmed

        // Case 1: URI scheme
        val schemeMatch = schemeRegex.matchEntire(main)
        if (schemeMatch != null) {
            val scheme = schemeMatch.groupValues[1].lowercase()
            val protocol = if (scheme.startsWith("http")) ResidentialProtocol.HTTP else ResidentialProtocol.SOCKS5
            val tls = scheme == "https"
            return try {
                val uri = URI("${protocol.yamlType}://${schemeMatch.groupValues[2]}")
                val host = uri.host?.removePrefix("[")?.removeSuffix("]")
                val port = if (uri.port in 1..65535) uri.port else null
                if (host.isNullOrBlank() || port == null) {
                    null to "缺少有效的主机或端口（1-65535）"
                } else {
                    val userInfo = uri.rawUserInfo
                    val (username, password) = if (!userInfo.isNullOrEmpty()) {
                        val sep = userInfo.indexOf(':')
                        if (sep >= 0) {
                            decodeSafe(userInfo.substring(0, sep)) to decodeSafe(userInfo.substring(sep + 1))
                        } else {
                            decodeSafe(userInfo) to null
                        }
                    } else null to null
                    ResidentialProxy(
                        name = defaultName(protocol, host, port, note),
                        protocol = protocol,
                        host = host,
                        port = port,
                        username = username?.ifEmpty { null },
                        password = password?.ifEmpty { null },
                        note = note,
                        udp = protocol == ResidentialProtocol.SOCKS5,
                        tls = tls,
                        skipCertVerify = tls,
                    ) to null
                }
            } catch (_: Exception) {
                null to "URL 格式无法解析"
            }
        }

        // Case 2: user:pass@host:port
        val atIdx = main.lastIndexOf('@')
        if (atIdx > 0) {
            val cred = main.substring(0, atIdx)
            val hp = parseHostPort(main.substring(atIdx + 1))
                ?: return null to "主机或端口无效（示例：user:pass@1.2.3.4:1080）"
            val sep = cred.indexOf(':')
            val user = (if (sep >= 0) cred.substring(0, sep) else cred).ifBlank { null }
            val pass = (if (sep >= 0) cred.substring(sep + 1) else null)?.ifBlank { null }
            return ResidentialProxy(
                name = defaultName(ResidentialProtocol.SOCKS5, hp.first, hp.second, note),
                protocol = ResidentialProtocol.SOCKS5,
                host = hp.first,
                port = hp.second,
                username = user,
                password = pass,
                note = note,
                udp = true,
            ) to null
        }

        // Case 3: host:port:user:pass[:note]
        if (!main.startsWith("[")) {
            val parts = main.split(':')
            if (parts.size >= 4) {
                val host = parts[0].trim()
                val port = normalizePort(parts[1])
                if (host.isEmpty() || port == null) {
                    return null to "主机或端口无效（示例：1.2.3.4:1080:user:pass）"
                }
                val user = parts[2].trim().ifBlank { null }
                val pass = parts[3].trim().ifBlank { null }
                val inlineNote = if (parts.size > 4) parts.drop(4).joinToString(":").trim().ifBlank { note } else note
                return ResidentialProxy(
                    name = defaultName(ResidentialProtocol.SOCKS5, host, port, inlineNote),
                    protocol = ResidentialProtocol.SOCKS5,
                    host = host,
                    port = port,
                    username = user,
                    password = pass,
                    note = inlineNote,
                    udp = true,
                ) to null
            }
        }

        // Case 4: host:port
        val hp = parseHostPort(main)
        if (hp != null) {
            return ResidentialProxy(
                name = defaultName(ResidentialProtocol.SOCKS5, hp.first, hp.second, note),
                protocol = ResidentialProtocol.SOCKS5,
                host = hp.first,
                port = hp.second,
                note = note,
                udp = true,
            ) to null
        }

        return null to "未识别格式，请使用 host:port:user:pass、socks5://user:pass@host:port 或 http://..."
    }

    fun parseResidentialProxies(
        text: String,
        existingPool: List<ResidentialProxy> = emptyList(),
        defaultProtocol: ResidentialProtocol = ResidentialProtocol.SOCKS5,
    ): ParseBatchResult {
        val seen = existingPool.map { it.fingerprint }.toMutableSet()
        val parsed = mutableListOf<ResidentialProxy>()
        val invalid = mutableListOf<InvalidProxyLine>()
        var duplicates = 0

        text.lineSequence().forEachIndexed { idx, raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) return@forEachIndexed
            val (proxy, error) = parseResidentialLine(trimmed)
            if (proxy == null) {
                invalid.add(InvalidProxyLine(idx + 1, trimmed, error ?: "格式无效"))
                return@forEachIndexed
            }
            val hasExplicitScheme = schemeRegex.matches(trimmed)
            val normalized = if (!hasExplicitScheme && proxy.protocol != defaultProtocol) {
                proxy.copy(
                    protocol = defaultProtocol,
                    udp = defaultProtocol == ResidentialProtocol.SOCKS5,
                    name = defaultName(defaultProtocol, proxy.host, proxy.port, proxy.note),
                )
            } else {
                proxy
            }
            if (!seen.add(normalized.fingerprint)) {
                duplicates += 1
            } else {
                parsed.add(normalized)
            }
        }

        return ParseBatchResult(parsed, duplicates, invalid)
    }

    private fun extractMatchName(match: MatchResult?): String? {
        if (match == null) return null
        val g2 = match.groupValues.getOrNull(2).orEmpty()
        val g3 = match.groupValues.getOrNull(3).orEmpty()
        val g4 = match.groupValues.getOrNull(4).orEmpty()
        return (g2.ifEmpty { g3.ifEmpty { g4 } }).trim().ifEmpty { null }
    }

    fun parseSubscriptionSummary(yamlText: String): SubscriptionSummary {
        val lines = yamlText.lines()
        val proxyBlocks = mutableListOf<RawProxyBlock>()
        val groupNames = mutableListOf<String>()

        var section: String? = null
        var currentProxyLines = mutableListOf<String>()
        var currentProxyName: String? = null

        fun flushProxy() {
            val name = currentProxyName
            if (!name.isNullOrBlank() &&
                !name.startsWith(BridgeConstants.BRIDGE_GENERATED_PREFIX) &&
                currentProxyLines.isNotEmpty()
            ) {
                proxyBlocks.add(RawProxyBlock(name, currentProxyLines.toList()))
            }
            currentProxyLines = mutableListOf()
            currentProxyName = null
        }

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                if (section == "proxies" && currentProxyLines.isNotEmpty()) {
                    currentProxyLines.add(line)
                }
                continue
            }

            // Top-level key detection (indent 0)
            val isTopLevel = !line.startsWith(" ") && !line.startsWith("\t") && !trimmed.startsWith("-")
            if (isTopLevel) {
                flushProxy()
                section = when {
                    trimmed.startsWith("proxies:") -> "proxies"
                    trimmed.startsWith("proxy-groups:") -> "proxy-groups"
                    else -> null
                }
                continue
            }

            if (section == "proxies") {
                if (Regex("^\\s*-\\s+").containsMatchIn(line)) {
                    flushProxy()
                    currentProxyLines.add(line)
                    currentProxyName = if (trimmed.startsWith("- {")) {
                        extractMatchName(flowNameRegex.find(trimmed))
                    } else {
                        extractMatchName(blockNameRegex.find(line))
                    }
                } else if (currentProxyLines.isNotEmpty()) {
                    currentProxyLines.add(line)
                    if (currentProxyName == null) {
                        currentProxyName = extractMatchName(inlineNameRegex.find(line))
                    }
                }
            } else if (section == "proxy-groups") {
                val gName = if (trimmed.startsWith("- {")) {
                    extractMatchName(flowNameRegex.find(trimmed))
                } else if (trimmed.startsWith("- name:") || trimmed.startsWith("- \"name\":") || trimmed.startsWith("- 'name':")) {
                    extractMatchName(blockNameRegex.find(line))
                } else {
                    null
                }
                if (!gName.isNullOrBlank() &&
                    gName != BridgeConstants.BRIDGE_EXIT_GROUP_NAME &&
                    gName != BridgeConstants.TRANSIT_GROUP_NAME &&
                    gName != BridgeConstants.AUTO_TRANSIT_GROUP_NAME
                ) {
                    groupNames.add(gName)
                }
            }
        }
        flushProxy()

        return SubscriptionSummary(
            nodeNames = proxyBlocks.map { it.name },
            groupNames = groupNames.distinct(),
            proxyBlocks = proxyBlocks,
        )
    }

    fun createAutoBridgeChain(residential: ResidentialProxy, useAutoUrlTest: Boolean = false): BridgeChain {
        val now = System.currentTimeMillis()
        val ref = if (useAutoUrlTest) BridgeConstants.AUTO_TRANSIT_GROUP_NAME else BridgeConstants.TRANSIT_GROUP_NAME
        return BridgeChain(
            name = residential.name,
            enabled = true,
            createdAt = now,
            updatedAt = now,
            hops = listOf(
                BridgeHop(
                    kind = BridgeHopKind.GROUP,
                    refId = ref,
                    label = if (useAutoUrlTest) "自动测速中转组（普通订阅）" else "前置中转组（普通订阅）",
                ),
                BridgeHop(
                    kind = BridgeHopKind.RESIDENTIAL,
                    refId = residential.id,
                    label = residential.name,
                ),
            ),
        )
    }

    fun validateBridgeChain(
        chain: BridgeChain,
        residentialPool: List<ResidentialProxy>,
        sourceNodeNames: List<String>,
        sourceGroupNames: List<String>,
    ): ChainValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val poolMap = residentialPool.associateBy { it.id }
        val nodeSet = sourceNodeNames.toSet()
        val groupSet = (sourceGroupNames + listOf(
            BridgeConstants.TRANSIT_GROUP_NAME,
            BridgeConstants.AUTO_TRANSIT_GROUP_NAME,
        )).toSet()

        if (chain.hops.isEmpty()) {
            return ChainValidationResult(false, listOf("链路为空，请至少添加一个前置中转跳和一个住宅 IP 出口跳。"), emptyList())
        }
        if (chain.hops.size == 1) {
            warnings.add("当前只有 1 跳，尚未形成桥接；建议至少配置 2 跳（中转 → 出口）。")
        }

        val seen = mutableSetOf<String>()
        chain.hops.forEachIndexed { idx, hop ->
            val no = idx + 1
            if (hop.kind == BridgeHopKind.RESIDENTIAL && hop.refId !in poolMap) {
                errors.add("第 $no 跳引用的住宅 IP 已不存在，请重新选择或移除。")
            }
            if (hop.kind == BridgeHopKind.NODE && sourceNodeNames.isNotEmpty() && hop.refId !in nodeSet) {
                warnings.add("第 $no 跳节点「${hop.refId}」在当前源订阅中未找到。")
            }
            if (hop.kind == BridgeHopKind.GROUP && hop.refId !in groupSet) {
                warnings.add("第 $no 跳策略组「${hop.refId}」在当前源订阅中未找到。")
            }
            if (idx > 0 && hop.kind == BridgeHopKind.GROUP) {
                warnings.add("第 $no 跳是策略组，作为中间/出口跳可能无法固定 IP，建议改为具体节点或住宅 IP。")
            }
            if (!seen.add("${hop.kind.name}:${hop.refId}")) {
                warnings.add("第 $no 跳与前面的跳点重复，可能导致无效回环。")
            }
        }
        if (chain.hops.last().kind != BridgeHopKind.RESIDENTIAL) {
            warnings.add("最后一跳不是住宅 IP 池节点，最终出口可能不是你的个人住宅 IP。")
        }

        return ChainValidationResult(errors.isEmpty(), errors, warnings)
    }

    private fun yamlQuote(value: String): String =
        "\"" + value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", " ") + "\""

    private fun sanitize(value: String): String =
        value.replace(Regex("[\r\n]+"), " ").trim().take(28)

    private fun appendResidentialProxyYaml(
        sb: StringBuilder,
        res: ResidentialProxy,
        name: String,
        dialerProxy: String?,
    ) {
        sb.appendLine("  - name: ${yamlQuote(name)}")
        sb.appendLine("    type: ${res.protocol.yamlType}")
        sb.appendLine("    server: ${yamlQuote(res.host)}")
        sb.appendLine("    port: ${res.port}")
        if (!res.username.isNullOrEmpty()) sb.appendLine("    username: ${yamlQuote(res.username)}")
        if (!res.password.isNullOrEmpty()) sb.appendLine("    password: ${yamlQuote(res.password)}")
        if (res.protocol == ResidentialProtocol.SOCKS5) sb.appendLine("    udp: ${res.udp}")
        if (res.tls) {
            sb.appendLine("    tls: true")
            sb.appendLine("    skip-cert-verify: ${res.skipCertVerify}")
        }
        if (!dialerProxy.isNullOrBlank()) sb.appendLine("    dialer-proxy: ${yamlQuote(dialerProxy)}")
    }

    private fun appendChainedNodeClone(
        sb: StringBuilder,
        block: RawProxyBlock,
        newName: String,
        dialerProxy: String,
    ) {
        val firstTrimmed = block.lines.first().trim()
        if (firstTrimmed.startsWith("- {") && firstTrimmed.endsWith("}")) {
            val inner = firstTrimmed.removePrefix("- {").removeSuffix("}")
            val replaced = inner.replace(
                Regex("""(["']?name["']?\s*:\s*)("([^"]*)"|'([^']*)'|([^,}]+))"""),
                "$1${yamlQuote(newName)}",
            )
            sb.appendLine("  - { $replaced, dialer-proxy: ${yamlQuote(dialerProxy)} }")
            return
        }

        var replacedName = false
        var skippedDialer = false
        for (line in block.lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("dialer-proxy:")) {
                skippedDialer = true
                continue
            }
            if (!replacedName && (blockNameRegex.containsMatchIn(line) || inlineNameRegex.containsMatchIn(line))) {
                val prefix = if (trimmed.startsWith("-")) "  - name: " else "    name: "
                sb.appendLine("$prefix${yamlQuote(newName)}")
                replacedName = true
            } else {
                sb.appendLine(line)
            }
        }
        if (!skippedDialer || skippedDialer) {
            sb.appendLine("    dialer-proxy: ${yamlQuote(dialerProxy)}")
        }
    }

    private fun normalizeTokens(items: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        val out = mutableListOf<String>()
        for (raw in items) {
            val token = raw.trim().trim(',', ';', ' ')
            if (token.isNotEmpty() && seen.add(token.lowercase())) {
                out.add(token)
            }
        }
        return out
    }

    fun generateBridgeYaml(
        sourceYaml: String,
        residentialPool: List<ResidentialProxy>,
        chains: List<BridgeChain>,
        activeChainId: String?,
        antiLeak: AntiLeakSettings,
        routing: RoutingSettings,
    ): GenerateBridgeYamlResult {
        val summary = parseSubscriptionSummary(sourceYaml)
        val blockMap = summary.proxyBlocks.associateBy { it.name }
        val poolMap = residentialPool.associateBy { it.id }

        val generatedProxiesSb = StringBuilder()
        val usedProxyNames = summary.nodeNames.toMutableSet()
        fun ensureUniqueName(baseName: String): String {
            if (usedProxyNames.add(baseName)) return baseName
            var counter = 2
            while (!usedProxyNames.add("$baseName #$counter")) {
                counter += 1
            }
            return "$baseName #$counter"
        }
        val exitProxyNames = mutableListOf<String>()
        var activeExitName: String? = null

        val enabledChains = chains.filter { it.enabled && it.hops.isNotEmpty() }

        for (chain in enabledChains) {
            var previousTarget: String? = null
            val shortChain = sanitize(chain.name)

            chain.hops.forEachIndexed { idx, hop ->
                val isFirst = idx == 0
                val isLast = idx == chain.hops.lastIndex

                when (hop.kind) {
                    BridgeHopKind.GROUP -> {
                        previousTarget = hop.refId
                    }
                    BridgeHopKind.NODE -> {
                        val block = blockMap[hop.refId]
                        if (block == null || isFirst || previousTarget == null) {
                            previousTarget = hop.refId
                        } else {
                            val hopName = ensureUniqueName(
                                "${BridgeConstants.BRIDGE_GENERATED_PREFIX}[$shortChain] H${idx + 1}·${sanitize(block.name)}",
                            )
                            appendChainedNodeClone(generatedProxiesSb, block, hopName, previousTarget!!)
                            previousTarget = hopName
                        }
                    }
                    BridgeHopKind.RESIDENTIAL -> {
                        val res = poolMap[hop.refId] ?: return@forEachIndexed
                        val hopName = ensureUniqueName(
                            if (isLast) {
                                "${BridgeConstants.BRIDGE_GENERATED_PREFIX}[$shortChain] 出口·${sanitize(res.name)}"
                            } else {
                                "${BridgeConstants.BRIDGE_GENERATED_PREFIX}[$shortChain] H${idx + 1}·${sanitize(res.name)}"
                            },
                        )
                        appendResidentialProxyYaml(generatedProxiesSb, res, hopName, previousTarget)
                        previousTarget = hopName
                    }
                }
            }

            val exit = previousTarget
            if (!exit.isNullOrBlank() && exit !in exitProxyNames) {
                exitProxyNames.add(exit)
                if (chain.id == activeChainId) {
                    activeExitName = exit
                }
            }
        }

        if (activeExitName != null) {
            exitProxyNames.remove(activeExitName)
            exitProxyNames.add(0, activeExitName!!)
        } else if (exitProxyNames.isNotEmpty()) {
            activeExitName = exitProxyNames.first()
        }

        val cleanDns = antiLeak.dnsServers.map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { DEFAULT_DNS_SERVERS }
        val cleanDirectDomains = normalizeTokens(routing.directDomains)

        val sb = StringBuilder()
        sb.appendLine("mixed-port: 7890")
        sb.appendLine("allow-lan: false")
        sb.appendLine("mode: rule")
        sb.appendLine("log-level: info")
        sb.appendLine("ipv6: ${!antiLeak.disableIpv6}")
        sb.appendLine("unified-delay: true")
        sb.appendLine("tcp-concurrent: true")

        // DNS configuration
        sb.appendLine("dns:")
        sb.appendLine("  enable: true")
        sb.appendLine("  ipv6: ${!antiLeak.disableIpv6}")
        if (antiLeak.forceFakeIp) {
            sb.appendLine("  enhanced-mode: fake-ip")
            sb.appendLine("  fake-ip-range: 198.18.0.1/16")
            sb.appendLine("  respect-rules: false")
            sb.appendLine("  fake-ip-filter:")
            listOf(
                "*.lan",
                "*.local",
                "localhost.ptlogin2.qq.com",
                "+.msftconnecttest.com",
                "+.msftncsi.com",
                "dns.alidns.com",
                "doh.pub",
            ).forEach { sb.appendLine("    - ${yamlQuote(it)}") }
            cleanDirectDomains.forEach { sb.appendLine("    - ${yamlQuote("+.$it")}") }
            sb.appendLine("  default-nameserver:")
            sb.appendLine("    - 223.5.5.5")
            sb.appendLine("    - 119.29.29.29")
            sb.appendLine("  proxy-server-nameserver:")
            DOMESTIC_DNS_SERVERS.forEach { sb.appendLine("    - $it") }
            sb.appendLine("  direct-nameserver:")
            DOMESTIC_DNS_SERVERS.forEach { sb.appendLine("    - $it") }
            sb.appendLine("  nameserver-policy:")
            sb.appendLine("    \"geosite:private\":")
            DOMESTIC_DNS_SERVERS.forEach { sb.appendLine("      - $it") }
            if (routing.bypassChina) {
                sb.appendLine("    \"geosite:cn\":")
                DOMESTIC_DNS_SERVERS.forEach { sb.appendLine("      - $it") }
            }
            cleanDirectDomains.forEach { d ->
                sb.appendLine("    ${yamlQuote("+.$d")}:")
                DOMESTIC_DNS_SERVERS.forEach { sb.appendLine("      - $it") }
            }
            sb.appendLine("  nameserver:")
            cleanDns.forEach { sb.appendLine("    - $it") }
        } else {
            sb.appendLine("  enhanced-mode: redir-host")
        }

        // Proxies
        sb.appendLine("proxies:")
        if (summary.proxyBlocks.isEmpty() && generatedProxiesSb.isEmpty()) {
            sb.appendLine("  []")
        } else {
            for (block in summary.proxyBlocks) {
                block.lines.forEach { sb.appendLine(it) }
            }
            sb.append(generatedProxiesSb.toString())
        }

        // Proxy groups
        sb.appendLine("proxy-groups:")
        sb.appendLine("  - name: ${yamlQuote(BridgeConstants.BRIDGE_EXIT_GROUP_NAME)}")
        sb.appendLine("    type: select")
        sb.appendLine("    proxies:")
        val exitCandidates = when {
            exitProxyNames.isNotEmpty() && antiLeak.killSwitch -> exitProxyNames + "REJECT"
            exitProxyNames.isNotEmpty() -> exitProxyNames + BridgeConstants.TRANSIT_GROUP_NAME + "DIRECT"
            antiLeak.killSwitch -> listOf("REJECT")
            else -> listOf(BridgeConstants.TRANSIT_GROUP_NAME, "DIRECT")
        }
        exitCandidates.forEach { sb.appendLine("      - ${yamlQuote(it)}") }

        sb.appendLine("  - name: ${yamlQuote(BridgeConstants.TRANSIT_GROUP_NAME)}")
        sb.appendLine("    type: select")
        sb.appendLine("    proxies:")
        if (summary.nodeNames.isNotEmpty()) {
            sb.appendLine("      - ${yamlQuote(BridgeConstants.AUTO_TRANSIT_GROUP_NAME)}")
            summary.nodeNames.forEach { sb.appendLine("      - ${yamlQuote(it)}") }
        } else {
            sb.appendLine("      - DIRECT")
        }

        sb.appendLine("  - name: ${yamlQuote(BridgeConstants.AUTO_TRANSIT_GROUP_NAME)}")
        sb.appendLine("    type: url-test")
        sb.appendLine("    url: https://www.gstatic.com/generate_204")
        sb.appendLine("    interval: 300")
        sb.appendLine("    tolerance: 50")
        sb.appendLine("    proxies:")
        if (summary.nodeNames.isNotEmpty()) {
            summary.nodeNames.forEach { sb.appendLine("      - ${yamlQuote(it)}") }
        } else {
            sb.appendLine("      - DIRECT")
        }

        // Rules (strict priority order matching desktop)
        sb.appendLine("rules:")
        listOf(
            "IP-CIDR,127.0.0.0/8,DIRECT,no-resolve",
            "IP-CIDR,10.0.0.0/8,DIRECT,no-resolve",
            "IP-CIDR,172.16.0.0/12,DIRECT,no-resolve",
            "IP-CIDR,192.168.0.0/16,DIRECT,no-resolve",
            "DOMAIN-SUFFIX,local,DIRECT",
            "GEOSITE,private,DIRECT",
            "DOMAIN,dns.alidns.com,DIRECT",
            "DOMAIN,doh.pub,DIRECT",
        ).forEach { sb.appendLine("  - $it") }

        cleanDirectDomains.forEach { sb.appendLine("  - DOMAIN-SUFFIX,$it,DIRECT") }

        if (routing.bypassChina) {
            sb.appendLine("  - DOMAIN-SUFFIX,cn,DIRECT")
            sb.appendLine("  - GEOSITE,cn,DIRECT")
            sb.appendLine("  - GEOIP,CN,DIRECT,no-resolve")
        }

        if (routing.mode == RoutingMode.SPLIT) {
            normalizeTokens(routing.processNames).forEach {
                sb.appendLine("  - PROCESS-NAME,$it,${BridgeConstants.BRIDGE_EXIT_GROUP_NAME}")
            }
            normalizeTokens(routing.domainKeywords).forEach {
                sb.appendLine("  - DOMAIN-KEYWORD,$it,${BridgeConstants.BRIDGE_EXIT_GROUP_NAME}")
            }
            normalizeTokens(routing.domainSuffixes).forEach {
                sb.appendLine("  - DOMAIN-SUFFIX,$it,${BridgeConstants.BRIDGE_EXIT_GROUP_NAME}")
            }
            val fallback = if (routing.unmatchedFallback == UnmatchedFallback.DIRECT) {
                "DIRECT"
            } else {
                BridgeConstants.TRANSIT_GROUP_NAME
            }
            sb.appendLine("  - MATCH,$fallback")
        } else {
            sb.appendLine("  - MATCH,${BridgeConstants.BRIDGE_EXIT_GROUP_NAME}")
        }

        return GenerateBridgeYamlResult(
            yamlText = sb.toString(),
            exitProxyNames = exitProxyNames,
            activeExitName = activeExitName,
            transitNodeCount = summary.nodeNames.size,
            chainCount = enabledChains.size,
        )
    }
}
