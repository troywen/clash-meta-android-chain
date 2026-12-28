package com.github.kr328.clash.bridge

import java.util.UUID

enum class ResidentialProtocol(val yamlType: String, val label: String) {
    SOCKS5("socks5", "SOCKS5"),
    HTTP("http", "HTTP");

    companion object {
        fun fromString(raw: String?): ResidentialProtocol =
            if (raw.equals("http", ignoreCase = true) || raw.equals("https", ignoreCase = true)) {
                HTTP
            } else {
                SOCKS5
            }
    }
}

data class ResidentialProxy(
    val id: String = newShortId(),
    val name: String,
    val protocol: ResidentialProtocol = ResidentialProtocol.SOCKS5,
    val host: String,
    val port: Int,
    val username: String? = null,
    val password: String? = null,
    val note: String? = null,
    val udp: Boolean = true,
    val tls: Boolean = false,
    val skipCertVerify: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val fingerprint: String
        get() = "${protocol.yamlType}://${username.orEmpty()}@${host.lowercase()}:$port"
}

enum class BridgeHopKind(val label: String) {
    GROUP("订阅策略组"),
    NODE("指定订阅节点"),
    RESIDENTIAL("个人住宅 IP");

    companion object {
        fun fromString(raw: String?): BridgeHopKind = when (raw) {
            "node" -> NODE
            "residential" -> RESIDENTIAL
            else -> GROUP
        }
    }
}

data class BridgeHop(
    val id: String = newShortId(),
    val kind: BridgeHopKind,
    val refId: String,
    val label: String,
)

data class BridgeChain(
    val id: String = newShortId(),
    val name: String,
    val hops: List<BridgeHop>,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

data class AntiLeakSettings(
    val forceFakeIp: Boolean = true,
    val killSwitch: Boolean = true,
    val disableIpv6: Boolean = true,
    val dnsServers: List<String> = DEFAULT_DNS_SERVERS,
)

enum class RoutingMode(val wireValue: String) {
    ALL("all"),
    SPLIT("split");

    companion object {
        fun fromString(raw: String?): RoutingMode =
            if (raw == "split") SPLIT else ALL
    }
}

enum class UnmatchedFallback(val wireValue: String) {
    TRANSIT("transit"),
    DIRECT("direct");

    companion object {
        fun fromString(raw: String?): UnmatchedFallback =
            if (raw == "direct") DIRECT else TRANSIT
    }
}

data class RoutingSettings(
    val mode: RoutingMode = RoutingMode.ALL,
    val unmatchedFallback: UnmatchedFallback = UnmatchedFallback.TRANSIT,
    val bypassChina: Boolean = true,
    val directDomains: List<String> = emptyList(),
    val domainSuffixes: List<String> = emptyList(),
    val domainKeywords: List<String> = emptyList(),
    val processNames: List<String> = emptyList(),
)

data class BridgeState(
    val residentialPool: List<ResidentialProxy> = emptyList(),
    val chains: List<BridgeChain> = emptyList(),
    val activeChainId: String? = null,
    val antiLeak: AntiLeakSettings = AntiLeakSettings(),
    val routing: RoutingSettings = RoutingSettings(),
    val selectedSourceProfileUuid: String? = null,
) {
    val activeChain: BridgeChain?
        get() = chains.firstOrNull { it.id == activeChainId } ?: chains.firstOrNull()
}

data class InvalidProxyLine(
    val line: Int,
    val raw: String,
    val reason: String,
)

data class ParseBatchResult(
    val proxies: List<ResidentialProxy>,
    val duplicates: Int,
    val invalidLines: List<InvalidProxyLine>,
)

data class RawProxyBlock(
    val name: String,
    val lines: List<String>,
)

data class SubscriptionSummary(
    val nodeNames: List<String>,
    val groupNames: List<String>,
    val proxyBlocks: List<RawProxyBlock>,
)

data class ChainValidationResult(
    val valid: Boolean,
    val errors: List<String>,
    val warnings: List<String>,
)

data class GenerateBridgeYamlResult(
    val yamlText: String,
    val exitProxyNames: List<String>,
    val activeExitName: String?,
    val transitNodeCount: Int,
    val chainCount: Int,
)

data class RoutingPreset(
    val id: String,
    val label: String,
    val description: String,
    val domainSuffixes: List<String>,
)

data class ExitIpResult(
    val ip: String,
    val country: String,
    val countryCode: String,
    val city: String,
    val isp: String,
    val asn: Int,
    val latencyMs: Long,
)

object BridgeConstants {
    const val BRIDGE_EXIT_GROUP_NAME = "🌉 桥接出口"
    const val TRANSIT_GROUP_NAME = "🚀 前置中转组"
    const val AUTO_TRANSIT_GROUP_NAME = "⚡ 自动测速中转"
    const val BRIDGE_PROFILE_NAME = "多重桥接 · 住宅IP专线"
    const val BRIDGE_GENERATED_PREFIX = "⛓️ "
}

val DEFAULT_DNS_SERVERS = listOf(
    "https://1.1.1.1/dns-query",
    "https://dns.google/dns-query",
)

val DOMESTIC_DNS_SERVERS = listOf(
    "https://dns.alidns.com/dns-query",
    "https://doh.pub/dns-query",
)

val BRIDGE_ROUTING_PRESETS = listOf(
    RoutingPreset(
        id = "ai",
        label = "AI 平台",
        description = "OpenAI / ChatGPT / Claude / Gemini / Perplexity",
        domainSuffixes = listOf(
            "openai.com",
            "chatgpt.com",
            "oaistatic.com",
            "oaiusercontent.com",
            "anthropic.com",
            "claude.ai",
            "gemini.google.com",
            "perplexity.ai",
        ),
    ),
    RoutingPreset(
        id = "finance",
        label = "支付与风控",
        description = "PayPal / Stripe / Wise",
        domainSuffixes = listOf(
            "paypal.com",
            "paypalobjects.com",
            "stripe.com",
            "wise.com",
        ),
    ),
    RoutingPreset(
        id = "social",
        label = "社媒与跨境",
        description = "TikTok / X / Instagram / Reddit",
        domainSuffixes = listOf(
            "tiktok.com",
            "tiktokv.com",
            "x.com",
            "twitter.com",
            "instagram.com",
            "reddit.com",
        ),
    ),
    RoutingPreset(
        id = "ecommerce",
        label = "电商店铺",
        description = "Amazon / eBay / Shopify / Etsy",
        domainSuffixes = listOf(
            "amazon.com",
            "ebay.com",
            "shopify.com",
            "etsy.com",
            "sellercentral.amazon.com",
        ),
    ),
)

fun newShortId(): String = UUID.randomUUID().toString().replace("-", "").take(10)
