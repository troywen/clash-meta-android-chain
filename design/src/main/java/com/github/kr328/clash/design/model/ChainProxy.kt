package com.github.kr328.clash.design.model

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.UUID

/**
 * Residential landing node (落地节点). Serialized to <home>/chains.json and
 * consumed by the core (native/config/chain.go).
 */
data class ChainNode(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val enabled: Boolean = true,
    val type: String = TYPE_SOCKS5,
    val server: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: String = "",
    val tls: Boolean = false,
    val skipCertVerify: Boolean = false,
    val udp: Boolean = true,
    val dialer: String = DIALER_AUTO,
) {
    /** Name of this node inside the running core (mirrors sanitizeChainName). */
    val runtimeName: String
        get() = name.replace("`", "").trim().ifEmpty { "$server:$port" }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("enabled", enabled)
        put("type", type)
        put("server", server)
        put("port", port)
        put("username", username)
        put("password", password)
        put("tls", tls)
        put("skipCertVerify", skipCertVerify)
        put("udp", udp)
        put("dialer", dialer)
    }

    companion object {
        const val TYPE_SOCKS5 = "socks5"
        const val TYPE_HTTP = "http"

        const val DIALER_AUTO = "@auto"
        const val DIALER_DIRECT = "DIRECT"

        fun fromJson(o: JSONObject) = ChainNode(
            id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
            name = o.optString("name"),
            enabled = o.optBoolean("enabled", true),
            type = o.optString("type", TYPE_SOCKS5),
            server = o.optString("server"),
            port = o.optInt("port"),
            username = o.optString("username"),
            password = o.optString("password"),
            tls = o.optBoolean("tls"),
            skipCertVerify = o.optBoolean("skipCertVerify"),
            udp = o.optBoolean("udp", true),
            dialer = o.optString("dialer", DIALER_AUTO).ifEmpty { DIALER_AUTO },
        )
    }
}

data class ChainConfig(
    val enabled: Boolean = true,
    val expose: Boolean = true,
    val pinToTop: Boolean = true,
    val groupName: String = DEFAULT_GROUP_NAME,
    val frontGroupName: String = DEFAULT_FRONT_GROUP_NAME,
    val frontGroupType: String = FRONT_SELECT,
    val nodes: List<ChainNode> = emptyList(),
) {
    fun toJson(): String = JSONObject().apply {
        put("enabled", enabled)
        put("expose", expose)
        put("pinToTop", pinToTop)
        put("groupName", groupName)
        put("frontGroupName", frontGroupName)
        put("frontGroupType", frontGroupType)
        put("nodes", JSONArray().apply { nodes.forEach { put(it.toJson()) } })
    }.toString(2)

    /** Runtime name of the front proxy used by [node], or null for DIRECT. */
    fun frontRuntimeName(node: ChainNode): String? = when (node.dialer) {
        ChainNode.DIALER_DIRECT -> null
        ChainNode.DIALER_AUTO, "" -> frontGroupName.replace("`", "").trim()
            .ifEmpty { DEFAULT_FRONT_GROUP_NAME }
        else -> node.dialer
    }

    companion object {
        const val DEFAULT_GROUP_NAME = "🏠 住宅IP落地"
        const val DEFAULT_FRONT_GROUP_NAME = "🔗 前置节点"

        const val FRONT_SELECT = "select"
        const val FRONT_URL_TEST = "url-test"
        const val FRONT_FALLBACK = "fallback"

        fun parse(text: String?): ChainConfig {
            if (text.isNullOrBlank()) return ChainConfig()

            return try {
                val o = JSONObject(text)
                val arr = o.optJSONArray("nodes") ?: JSONArray()
                ChainConfig(
                    enabled = o.optBoolean("enabled", true),
                    expose = o.optBoolean("expose", true),
                    pinToTop = o.optBoolean("pinToTop", true),
                    groupName = o.optString("groupName", DEFAULT_GROUP_NAME)
                        .ifEmpty { DEFAULT_GROUP_NAME },
                    frontGroupName = o.optString("frontGroupName", DEFAULT_FRONT_GROUP_NAME)
                        .ifEmpty { DEFAULT_FRONT_GROUP_NAME },
                    frontGroupType = o.optString("frontGroupType", FRONT_SELECT),
                    nodes = (0 until arr.length()).map { ChainNode.fromJson(arr.getJSONObject(it)) },
                )
            } catch (e: Exception) {
                ChainConfig()
            }
        }
    }
}

/** Result of parsing a pasted proxy line. */
data class ParsedProxy(
    val type: String?,
    val server: String,
    val port: Int,
    val username: String,
    val password: String,
    val tls: Boolean,
)

object ProxyLineParser {
    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (e: Exception) {
        s
    }

    private fun hostPort(s: String): Pair<String, Int>? {
        val str = s.trim().trimEnd('/')
        // [ipv6]:port
        if (str.startsWith("[")) {
            val end = str.indexOf("]")
            if (end < 0) return null
            val host = str.substring(1, end)
            val port = str.substring(end + 1).removePrefix(":").toIntOrNull() ?: return null
            return host to port
        }
        val idx = str.lastIndexOf(':')
        if (idx <= 0) return null
        val host = str.substring(0, idx)
        val port = str.substring(idx + 1).toIntOrNull() ?: return null
        if (port !in 1..65535 || host.contains(':')) return null
        return host to port
    }

    /**
     * Supported formats:
     *  - ip:port:user:pass   (most residential sellers)
     *  - ip:port
     *  - user:pass@ip:port / ip:port@user:pass
     *  - socks5://user:pass@ip:port, http(s)://user:pass@ip:port
     *  - whitespace / tab / | separated "ip port user pass"
     */
    fun parse(input: String): ParsedProxy? {
        var text = input.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        var type: String? = null
        var tls = false

        val schemeIdx = text.indexOf("://")
        if (schemeIdx > 0) {
            when (text.substring(0, schemeIdx).lowercase()) {
                "socks5", "socks5h", "socks", "socks4" -> type = ChainNode.TYPE_SOCKS5
                "http" -> type = ChainNode.TYPE_HTTP
                "https" -> {
                    type = ChainNode.TYPE_HTTP; tls = true
                }
            }
            text = text.substring(schemeIdx + 3).substringBefore('#').substringBefore('?')
            text = text.trimEnd('/')
        }

        if (text.contains('@')) {
            val at = text.lastIndexOf('@')
            val left = text.substring(0, at)
            val right = text.substring(at + 1)

            val matched = hostPort(right)?.let { it to left }
                ?: hostPort(left)?.let { it to right }

            if (matched != null) {
                val (hp, cred) = matched
                val user = cred.substringBefore(':')
                val pass = if (cred.contains(':')) cred.substringAfter(':') else ""
                return ParsedProxy(type, hp.first, hp.second, decode(user), decode(pass), tls)
            }
        }

        val parts = if (text.contains(Regex("[\\s|]")))
            text.split(Regex("[\\s|]+")).filter { it.isNotEmpty() }.flatMap {
                // "ip:port user pass"
                if (it.count { c -> c == ':' } == 1 && hostPort(it) != null) it.split(':') else listOf(it)
            }
        else
            text.split(':', limit = 4)

        if (parts.size < 2) return null
        val port = parts[1].trim().toIntOrNull() ?: return null
        if (port !in 1..65535) return null

        return ParsedProxy(
            type = type,
            server = parts[0].trim(),
            port = port,
            username = parts.getOrNull(2)?.trim() ?: "",
            password = if (parts.size >= 4) parts.drop(3).joinToString(":").trim() else "",
            tls = tls,
        )
    }
}

/** Parsed result of native exit ip lookup. */
data class ExitIpInfo(
    val ok: Boolean,
    val ip: String,
    val country: String,
    val region: String,
    val city: String,
    val isp: String,
    val org: String,
    val asn: String,
    val hosting: Boolean,
    val proxy: Boolean,
    val mobile: Boolean,
    val hasFlags: Boolean,
    val source: String,
    val latencyMs: Long,
    val resolvedPath: String,
    val dialerPath: String,
    val error: String,
) {
    val location: String
        get() = listOf(country, region, city).filter { it.isNotBlank() }.distinct().joinToString(" ")

    val kind: String
        get() = when {
            !hasFlags -> "类型未知（该检测源不提供）"
            hosting -> "⚠️ 机房 / 数据中心 IP"
            mobile -> "📱 移动蜂窝网络 IP"
            else -> "✅ 住宅 / 家庭宽带 IP"
        } + if (hasFlags && proxy) "（被标记为代理/VPN）" else ""

    companion object {
        fun parse(json: String): ExitIpInfo {
            val o = try {
                JSONObject(json)
            } catch (e: Exception) {
                JSONObject().put("error", json)
            }
            return ExitIpInfo(
                ok = o.optBoolean("ok"),
                ip = o.optString("ip"),
                country = o.optString("country"),
                region = o.optString("region"),
                city = o.optString("city"),
                isp = o.optString("isp"),
                org = o.optString("org"),
                asn = o.optString("asn"),
                hosting = o.optBoolean("hosting"),
                proxy = o.optBoolean("proxy"),
                mobile = o.optBoolean("mobile"),
                hasFlags = o.optBoolean("hasFlags"),
                source = o.optString("source"),
                latencyMs = o.optLong("latencyMs"),
                resolvedPath = o.optString("resolvedPath"),
                dialerPath = o.optString("dialerPath"),
                error = o.optString("error"),
            )
        }
    }
}
