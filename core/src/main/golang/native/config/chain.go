package config

// Chain proxy (多重桥接 / 落地节点) support.
//
// The UI stores the landing nodes in <home>/chains.json. Every time a profile
// is loaded, patchChains injects them into the raw config:
//
//   phone -> front node (from subscription) -> landing node (residential IP) -> target
//
// This is implemented with mihomo's `dialer-proxy` option, so it survives
// subscription updates (the profile file itself is never modified).

import (
	"encoding/json"
	"fmt"
	"os"
	"regexp"
	"strings"

	"github.com/metacubex/mihomo/config"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
)

const (
	ChainDialerAuto   = "@auto"  // use the auto-created front group
	ChainDialerDirect = "DIRECT" // connect to the landing node directly

	defaultChainGroupName = "🏠 住宅IP落地"
	defaultFrontGroupName = "🔗 前置节点"
	defaultFrontTestUrl   = "https://www.gstatic.com/generate_204"
	frontInfoNodeFilter   = "(?i)剩余|到期|流量|官网|套餐|重置|expire|traffic|reset"
)

var frontInfoNodeRegex = regexp.MustCompile(frontInfoNodeFilter)

type ChainNode struct {
	Id             string `json:"id"`
	Name           string `json:"name"`
	Enabled        bool   `json:"enabled"`
	Type           string `json:"type"` // socks5 | http
	Server         string `json:"server"`
	Port           int    `json:"port"`
	Username       string `json:"username"`
	Password       string `json:"password"`
	Tls            bool   `json:"tls"`
	SkipCertVerify bool   `json:"skipCertVerify"`
	Udp            bool   `json:"udp"`
	Dialer         string `json:"dialer"`
}

type ChainConfig struct {
	Enabled bool `json:"enabled"`
	// put the landing group at the first position of eligible select groups
	// so it becomes the default choice for proxied traffic
	PinToTop bool `json:"pinToTop"`
	// insert the landing group into the select groups of the profile
	Expose         bool        `json:"expose"`
	GroupName      string      `json:"groupName"`
	FrontGroupName string      `json:"frontGroupName"`
	FrontGroupType string      `json:"frontGroupType"` // select | url-test | fallback
	Nodes          []ChainNode `json:"nodes"`
}

func chainsPath() string {
	return constant.Path.Resolve("chains.json")
}

func ReadChains() *ChainConfig {
	data, err := os.ReadFile(chainsPath())
	if err != nil {
		return nil
	}

	cfg := &ChainConfig{Enabled: true, Expose: true, PinToTop: true}
	if err := json.Unmarshal(data, cfg); err != nil {
		log.Warnln("[Chain] decode chains.json: %s", err.Error())
		return nil
	}

	return cfg
}

func toStringSlice(v any) []string {
	switch s := v.(type) {
	case []string:
		return s
	case []any:
		r := make([]string, 0, len(s))
		for _, i := range s {
			if str, ok := i.(string); ok {
				r = append(r, str)
			}
		}
		return r
	}
	return nil
}

func truthy(v any) bool {
	b, ok := v.(bool)
	return ok && b
}

func asString(v any) string {
	s, _ := v.(string)
	return s
}

func sanitizeChainName(name string) string {
	return strings.TrimSpace(strings.ReplaceAll(name, "`", ""))
}

func patchChains(cfg *config.RawConfig, _ string) error {
	chains := ReadChains()
	if chains == nil || !chains.Enabled {
		return nil
	}
	return applyChains(cfg, chains)
}

func applyChains(cfg *config.RawConfig, chains *ChainConfig) error {
	if chains == nil || !chains.Enabled {
		return nil
	}

	groupName := sanitizeChainName(chains.GroupName)
	if groupName == "" {
		groupName = defaultChainGroupName
	}
	frontName := sanitizeChainName(chains.FrontGroupName)
	if frontName == "" {
		frontName = defaultFrontGroupName
	}

	// collect every name that already exists in the profile (including proxy-providers
	// because mihomo rejects proxy groups whose name collides with a provider name)
	used := map[string]bool{
		"DIRECT": true, "REJECT": true, "REJECT-DROP": true,
		"PASS": true, "PASS-RULE": true, "COMPATIBLE": true, "GLOBAL": true,
	}
	proxyNames := map[string]bool{}
	hasNonInfoProxy := false
	for _, p := range cfg.Proxy {
		if n, ok := p["name"].(string); ok {
			used[n] = true
			proxyNames[n] = true
			if !frontInfoNodeRegex.MatchString(n) {
				hasNonInfoProxy = true
			}
		}
	}
	for name := range cfg.ProxyProvider {
		used[name] = true
	}
	groups := map[string]map[string]any{}
	for _, g := range cfg.ProxyGroup {
		if n, ok := g["name"].(string); ok {
			used[n] = true
			groups[n] = g
		}
	}

	unique := func(name string) string {
		if !used[name] {
			return name
		}
		for i := 2; ; i++ {
			c := fmt.Sprintf("%s (%d)", name, i)
			if !used[c] {
				return c
			}
		}
	}

	groupName = unique(groupName)
	used[groupName] = true

	frontName = unique(frontName)
	used[frontName] = true

	hasSubscriptionNodes := len(cfg.Proxy) > 0 || len(cfg.ProxyProvider) > 0

	// build landing proxies
	var landingNames []string
	dialers := map[string]bool{}

	for _, n := range chains.Nodes {
		if !n.Enabled {
			continue
		}

		name := sanitizeChainName(n.Name)
		if name == "" {
			name = fmt.Sprintf("%s:%d", n.Server, n.Port)
		}
		if strings.TrimSpace(n.Server) == "" || n.Port <= 0 || n.Port > 65535 {
			log.Warnln("[Chain] skip landing node %s: invalid server/port", name)
			continue
		}

		typ := strings.ToLower(strings.TrimSpace(n.Type))
		if typ != "http" {
			typ = "socks5"
		}

		dialer := strings.TrimSpace(n.Dialer)
		if dialer == "" {
			dialer = ChainDialerAuto
		}
		switch dialer {
		case ChainDialerAuto:
			if !hasSubscriptionNodes {
				log.Warnln("[Chain] skip landing node %s: profile has no subscription nodes for auto front group", name)
				continue
			}
			dialer = frontName
		case ChainDialerDirect:
			dialer = ""
		case "GLOBAL":
			log.Warnln("[Chain] fallback landing node %s: GLOBAL cannot be used as front proxy, using %s", name, frontName)
			if !hasSubscriptionNodes {
				continue
			}
			dialer = frontName
		default:
			if !proxyNames[dialer] && groups[dialer] == nil {
				if !hasSubscriptionNodes {
					log.Warnln("[Chain] skip landing node %s: front proxy/group `%s` not found", name, dialer)
					continue
				}
				log.Warnln("[Chain] front proxy/group `%s` not found in current profile, fallback to `%s`", dialer, frontName)
				dialer = frontName
			}
		}

		name = unique(name)
		used[name] = true

		mapping := map[string]any{
			"name":   name,
			"type":   typ,
			"server": strings.TrimSpace(n.Server),
			"port":   n.Port,
		}
		if n.Username != "" {
			mapping["username"] = n.Username
		}
		if n.Password != "" {
			mapping["password"] = n.Password
		}
		if n.Tls {
			mapping["tls"] = true
			mapping["skip-cert-verify"] = n.SkipCertVerify
		}
		if typ == "socks5" {
			mapping["udp"] = n.Udp
		}
		if dialer != "" {
			mapping["dialer-proxy"] = dialer
			dialers[dialer] = true
		}

		cfg.Proxy = append(cfg.Proxy, mapping)
		landingNames = append(landingNames, name)

		log.Infoln("[Chain] landing node %s (%s %s:%d) via %s", name, typ, n.Server, n.Port, func() string {
			if dialer == "" {
				return "DIRECT"
			}
			return dialer
		}())
	}

	if len(landingNames) == 0 {
		return nil
	}

	// exclude-filter matching ONLY the injected individual landing proxies
	// (NOT groupName, because mihomo applies exclude-filter to explicit proxies
	// too, and AllProxies only ever contains proxies, never proxy-groups).
	excludeParts := make([]string, 0, len(landingNames))
	for _, n := range landingNames {
		excludeParts = append(excludeParts, "^"+regexp.QuoteMeta(n)+"$")
	}
	landingExclude := strings.Join(excludeParts, "|")

	addExclude := func(g map[string]any) {
		if old, ok := g["exclude-filter"].(string); ok && old != "" {
			g["exclude-filter"] = old + "`" + landingExclude
		} else {
			g["exclude-filter"] = landingExclude
		}
	}

	// auto front group: every subscription node, never the landing nodes
	if dialers[frontName] {
		frontType := chains.FrontGroupType
		switch frontType {
		case "url-test", "fallback", "select":
		default:
			frontType = "select"
		}
		front := map[string]any{
			"name":        frontName,
			"type":        frontType,
			"include-all": true,
		}
		if frontType != "select" {
			front["url"] = defaultFrontTestUrl
			front["interval"] = 300
			front["lazy"] = true
		}
		addExclude(front)
		if hasNonInfoProxy || len(cfg.ProxyProvider) > 0 {
			front["exclude-filter"] = front["exclude-filter"].(string) + "`" + frontInfoNodeFilter
		}
		cfg.ProxyGroup = append(cfg.ProxyGroup, front)
		groups[frontName] = front
	}

	// groups reachable from any front (dialer) group must never contain the
	// landing group, otherwise a dial loop happens
	forbidden := map[string]bool{}
	var walk func(name string)
	walk = func(name string) {
		g := groups[name]
		if g == nil || forbidden[name] {
			return
		}
		forbidden[name] = true
		for _, member := range toStringSlice(g["proxies"]) {
			walk(member)
		}
	}
	for d := range dialers {
		walk(d)
	}

	// include-all groups would silently pick up the landing proxies; keep them
	// out so url-test groups never choose a (slower) double-hop node and no
	// loop can be formed through them
	for name, g := range groups {
		if name == frontName {
			continue
		}
		if truthy(g["include-all"]) || truthy(g["include-all-proxies"]) {
			addExclude(g)
		}
	}

	// landing group
	landingGroup := map[string]any{
		"name":    groupName,
		"type":    "select",
		"proxies": landingNames,
	}

	if chains.Expose {
		for _, g := range cfg.ProxyGroup {
			name, _ := g["name"].(string)
			if forbidden[name] || name == frontName {
				continue
			}
			if t, _ := g["type"].(string); t != "select" {
				continue
			}
			members := toStringSlice(g["proxies"])
			if len(members) == 0 {
				// allow general include-all / provider select groups (without region filter)
				hasDynamic := truthy(g["include-all"]) ||
					truthy(g["include-all-proxies"]) ||
					truthy(g["include-all-providers"]) ||
					len(toStringSlice(g["use"])) > 0
				if hasDynamic && strings.TrimSpace(asString(g["filter"])) == "" {
					g["proxies"] = []string{groupName}
				}
				continue
			}

			first := strings.ToUpper(members[0])
			pinnable := chains.PinToTop && first != "DIRECT" && !strings.HasPrefix(first, "REJECT")

			newMembers := make([]string, 0, len(members)+1)
			if pinnable {
				newMembers = append(newMembers, groupName)
				newMembers = append(newMembers, members...)
			} else {
				newMembers = append(newMembers, members...)
				newMembers = append(newMembers, groupName)
			}
			g["proxies"] = newMembers
		}
	}

	cfg.ProxyGroup = append([]map[string]any{landingGroup}, cfg.ProxyGroup...)

	return nil
}
