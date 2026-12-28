package com.github.kr328.clash.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object BridgeIpChecker {
    private val services = listOf(
        "https://api.ip.sb/geoip" to { j: JSONObject ->
            ExitIpResult(
                ip = j.optString("ip"),
                country = j.optString("country"),
                countryCode = j.optString("country_code"),
                city = listOf(j.optString("city"), j.optString("region")).filter { it.isNotBlank() }.joinToString(", "),
                isp = j.optString("organization").ifBlank { j.optString("isp", "未知 ISP") },
                asn = j.optInt("asn", 0),
                latencyMs = 0L,
            )
        },
        "https://ipwho.is/" to { j: JSONObject ->
            val conn = j.optJSONObject("connection")
            ExitIpResult(
                ip = j.optString("ip"),
                country = j.optString("country"),
                countryCode = j.optString("country_code"),
                city = listOf(j.optString("city"), j.optString("region")).filter { it.isNotBlank() }.joinToString(", "),
                isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty().ifBlank { "未知 ISP" } },
                asn = conn?.optInt("asn", 0) ?: 0,
                latencyMs = 0L,
            )
        },
        "https://get.geojs.io/v1/ip/geo.json" to { j: JSONObject ->
            ExitIpResult(
                ip = j.optString("ip"),
                country = j.optString("country"),
                countryCode = j.optString("country_code"),
                city = listOf(j.optString("city"), j.optString("region")).filter { it.isNotBlank() }.joinToString(", "),
                isp = j.optString("organization_name").ifBlank { "未知 ISP" },
                asn = j.optInt("asn", 0),
                latencyMs = 0L,
            )
        },
    )

    suspend fun check(): Result<ExitIpResult> = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for ((url, mapper) in services) {
            try {
                val start = System.currentTimeMillis()
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "ClashMetaForAndroid-BridgeStudio/1.0")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val elapsed = System.currentTimeMillis() - start
                val parsed = mapper(JSONObject(body))
                if (parsed.ip.isNotBlank()) {
                    return@withContext Result.success(parsed.copy(latencyMs = elapsed))
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        Result.failure(lastError ?: IllegalStateException("无法连接出口 IP 检测服务"))
    }
}
