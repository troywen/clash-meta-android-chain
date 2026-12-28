package com.github.kr328.clash.bridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class BridgeStore(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): BridgeState {
        val raw = prefs.getString(KEY_STATE, null) ?: return BridgeState()
        return try {
            val obj = JSONObject(raw)
            val pool = obj.optJSONArray("residentialPool")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val p = arr.optJSONObject(i) ?: return@mapNotNull null
                    ResidentialProxy(
                        id = p.optString("id", newShortId()),
                        name = p.optString("name", "住宅IP"),
                        protocol = ResidentialProtocol.fromString(p.optString("protocol")),
                        host = p.optString("host", ""),
                        port = p.optInt("port", 1080),
                        username = p.optString("username").ifEmpty { null },
                        password = p.optString("password").ifEmpty { null },
                        note = p.optString("note").ifEmpty { null },
                        udp = p.optBoolean("udp", true),
                        tls = p.optBoolean("tls", false),
                        skipCertVerify = p.optBoolean("skipCertVerify", false),
                        createdAt = p.optLong("createdAt", System.currentTimeMillis()),
                    )
                }
            } ?: emptyList()

            val chains = obj.optJSONArray("chains")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val c = arr.optJSONObject(i) ?: return@mapNotNull null
                    val hops = c.optJSONArray("hops")?.let { hArr ->
                        (0 until hArr.length()).mapNotNull { j ->
                            val h = hArr.optJSONObject(j) ?: return@mapNotNull null
                            BridgeHop(
                                id = h.optString("id", newShortId()),
                                kind = BridgeHopKind.fromString(h.optString("kind")),
                                refId = h.optString("refId", ""),
                                label = h.optString("label", ""),
                            )
                        }
                    } ?: emptyList()
                    BridgeChain(
                        id = c.optString("id", newShortId()),
                        name = c.optString("name", "桥接链路"),
                        hops = hops,
                        enabled = c.optBoolean("enabled", true),
                        createdAt = c.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = c.optLong("updatedAt", System.currentTimeMillis()),
                    )
                }
            } ?: emptyList()

            val antiObj = obj.optJSONObject("antiLeak")
            val antiLeak = AntiLeakSettings(
                forceFakeIp = antiObj?.optBoolean("forceFakeIp", true) ?: true,
                killSwitch = antiObj?.optBoolean("killSwitch", true) ?: true,
                disableIpv6 = antiObj?.optBoolean("disableIpv6", true) ?: true,
                dnsServers = antiObj?.optJSONArray("dnsServers")?.toStringList()?.ifEmpty { DEFAULT_DNS_SERVERS }
                    ?: DEFAULT_DNS_SERVERS,
            )

            val routeObj = obj.optJSONObject("routing")
            val routing = RoutingSettings(
                mode = RoutingMode.fromString(routeObj?.optString("mode")),
                unmatchedFallback = UnmatchedFallback.fromString(routeObj?.optString("unmatchedFallback")),
                bypassChina = routeObj?.optBoolean("bypassChina", true) ?: true,
                directDomains = routeObj?.optJSONArray("directDomains")?.toStringList() ?: emptyList(),
                domainSuffixes = routeObj?.optJSONArray("domainSuffixes")?.toStringList() ?: emptyList(),
                domainKeywords = routeObj?.optJSONArray("domainKeywords")?.toStringList() ?: emptyList(),
                processNames = routeObj?.optJSONArray("processNames")?.toStringList() ?: emptyList(),
            )

            BridgeState(
                residentialPool = pool,
                chains = chains,
                activeChainId = obj.optString("activeChainId").ifEmpty { null },
                antiLeak = antiLeak,
                routing = routing,
                selectedSourceProfileUuid = obj.optString("selectedSourceProfileUuid").ifEmpty { null },
            )
        } catch (_: Exception) {
            BridgeState()
        }
    }

    fun save(state: BridgeState) {
        val obj = JSONObject()
        obj.put("activeChainId", state.activeChainId ?: "")
        obj.put("selectedSourceProfileUuid", state.selectedSourceProfileUuid ?: "")

        val poolArr = JSONArray()
        state.residentialPool.forEach { p ->
            poolArr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("protocol", p.protocol.yamlType)
                put("host", p.host)
                put("port", p.port)
                put("username", p.username ?: "")
                put("password", p.password ?: "")
                put("note", p.note ?: "")
                put("udp", p.udp)
                put("tls", p.tls)
                put("skipCertVerify", p.skipCertVerify)
                put("createdAt", p.createdAt)
            })
        }
        obj.put("residentialPool", poolArr)

        val chainsArr = JSONArray()
        state.chains.forEach { c ->
            val hopsArr = JSONArray()
            c.hops.forEach { h ->
                hopsArr.put(JSONObject().apply {
                    put("id", h.id)
                    put("kind", when (h.kind) {
                        BridgeHopKind.GROUP -> "group"
                        BridgeHopKind.NODE -> "node"
                        BridgeHopKind.RESIDENTIAL -> "residential"
                    })
                    put("refId", h.refId)
                    put("label", h.label)
                })
            }
            chainsArr.put(JSONObject().apply {
                put("id", c.id)
                put("name", c.name)
                put("enabled", c.enabled)
                put("createdAt", c.createdAt)
                put("updatedAt", c.updatedAt)
                put("hops", hopsArr)
            })
        }
        obj.put("chains", chainsArr)

        obj.put("antiLeak", JSONObject().apply {
            put("forceFakeIp", state.antiLeak.forceFakeIp)
            put("killSwitch", state.antiLeak.killSwitch)
            put("disableIpv6", state.antiLeak.disableIpv6)
            put("dnsServers", JSONArray(state.antiLeak.dnsServers))
        })

        obj.put("routing", JSONObject().apply {
            put("mode", state.routing.mode.wireValue)
            put("unmatchedFallback", state.routing.unmatchedFallback.wireValue)
            put("bypassChina", state.routing.bypassChina)
            put("directDomains", JSONArray(state.routing.directDomains))
            put("domainSuffixes", JSONArray(state.routing.domainSuffixes))
            put("domainKeywords", JSONArray(state.routing.domainKeywords))
            put("processNames", JSONArray(state.routing.processNames))
        })

        prefs.edit().putString(KEY_STATE, obj.toString()).apply()
    }

    private fun JSONArray.toStringList(): List<String> =
        (0 until length()).mapNotNull { optString(it).trim().ifEmpty { null } }

    companion object {
        private const val PREFS_NAME = "cmfa_bridge_studio_v1"
        private const val KEY_STATE = "state_json"
    }
}
