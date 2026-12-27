package config

import (
	"testing"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/config"
	_ "github.com/metacubex/mihomo/hub"
)

func parseYAML(t *testing.T, y string) *config.RawConfig {
	t.Helper()
	raw, err := config.UnmarshalRawConfig([]byte(y))
	if err != nil {
		t.Fatalf("unmarshal: %v", err)
	}
	return raw
}

func TestApplyChains_AutoFrontAndExpose(t *testing.T) {
	raw := parseYAML(t, `
proxies:
  - name: "香港 01"
    type: ss
    server: 1.1.1.1
    port: 443
    cipher: aes-128-gcm
    password: secret
  - name: "美国 01"
    type: ss
    server: 2.2.2.2
    port: 443
    cipher: aes-128-gcm
    password: secret
  - name: "剩余流量：100GB"
    type: ss
    server: 3.3.3.3
    port: 443
    cipher: aes-128-gcm
    password: secret
proxy-groups:
  - name: "节点选择"
    type: select
    proxies:
      - "自动选择"
      - "香港 01"
      - "美国 01"
  - name: "自动选择"
    type: url-test
    include-all: true
    url: https://www.gstatic.com/generate_204
    interval: 300
  - name: "直连策略"
    type: select
    proxies:
      - DIRECT
      - "节点选择"
  - name: "动态选择"
    type: select
    include-all: true
rules:
  - MATCH,节点选择
`)

	chains := &ChainConfig{
		Enabled:        true,
		Expose:         true,
		PinToTop:       true,
		GroupName:      defaultChainGroupName,
		FrontGroupName: defaultFrontGroupName,
		FrontGroupType: "select",
		Nodes: []ChainNode{
			{
				Name:     "美国家宽",
				Enabled:  true,
				Type:     "socks5",
				Server:   "198.51.100.10",
				Port:     1080,
				Username: "u",
				Password: "p",
				Udp:      true,
				Dialer:   ChainDialerAuto,
			},
			{
				Name:    "已禁用节点",
				Enabled: false,
				Type:    "http",
				Server:  "198.51.100.11",
				Port:    8080,
				Dialer:  ChainDialerAuto,
			},
		},
	}

	if err := applyChains(raw, chains); err != nil {
		t.Fatalf("applyChains: %v", err)
	}

	parsed, err := config.ParseRawConfig(raw)
	if err != nil {
		t.Fatalf("ParseRawConfig failed: %v", err)
	}

	landing, ok := parsed.Proxies["美国家宽"]
	if !ok {
		t.Fatalf("landing proxy not injected")
	}
	if got := landing.ProxyInfo().DialerProxy; got != defaultFrontGroupName {
		t.Fatalf("expected dialer-proxy %q, got %q", defaultFrontGroupName, got)
	}
	if _, exists := parsed.Proxies["已禁用节点"]; exists {
		t.Fatalf("disabled node should not be injected")
	}

	// Verify front group excludes landing node and info node
	frontGrp := parsed.Proxies[defaultFrontGroupName].Adapter().(outboundgroup.ProxyGroup)
	for _, p := range frontGrp.Proxies() {
		if p.Name() == "美国家宽" || p.Name() == defaultChainGroupName {
			t.Fatalf("front group must not contain landing node %q", p.Name())
		}
		if p.Name() == "剩余流量：100GB" {
			t.Fatalf("front group should exclude info node")
		}
	}
	if len(frontGrp.Proxies()) != 2 {
		t.Fatalf("expected 2 subscription proxies in front group, got %d", len(frontGrp.Proxies()))
	}

	// Verify url-test include-all group excludes landing proxy
	autoGrp := parsed.Proxies["自动选择"].Adapter().(outboundgroup.ProxyGroup)
	for _, p := range autoGrp.Proxies() {
		if p.Name() == "美国家宽" {
			t.Fatalf("url-test include-all group must exclude landing proxy")
		}
	}

	// Verify 节点选择 has 🏠 住宅IP落地 pinned at index 0
	mainGrp := parsed.Proxies["节点选择"].Adapter().(outboundgroup.ProxyGroup)
	if mainGrp.Proxies()[0].Name() != defaultChainGroupName {
		t.Fatalf("expected %q pinned first in 节点选择, got %q", defaultChainGroupName, mainGrp.Proxies()[0].Name())
	}

	// Verify 直连策略 keeps DIRECT first and appends 🏠 住宅IP落地 at the end
	directGrp := parsed.Proxies["直连策略"].Adapter().(outboundgroup.ProxyGroup)
	if directGrp.Proxies()[0].Name() != "DIRECT" {
		t.Fatalf("expected DIRECT kept first in 直连策略, got %q", directGrp.Proxies()[0].Name())
	}
	if directGrp.Proxies()[len(directGrp.Proxies())-1].Name() != defaultChainGroupName {
		t.Fatalf("expected %q appended to 直连策略", defaultChainGroupName)
	}

	// Verify include-all select group ("动态选择") gets 🏠 住宅IP落地 AND excludes raw "美国家宽"
	dynGrp := parsed.Proxies["动态选择"].Adapter().(outboundgroup.ProxyGroup)
	foundLandingGrp := false
	for _, p := range dynGrp.Proxies() {
		if p.Name() == defaultChainGroupName {
			foundLandingGrp = true
		}
		if p.Name() == "美国家宽" {
			t.Fatalf("动态选择 should not contain raw landing proxy")
		}
	}
	if !foundLandingGrp {
		t.Fatalf("动态选择 (include-all select) should contain %q", defaultChainGroupName)
	}
}

func TestApplyChains_LoopProtectionAndMissingDialerFallback(t *testing.T) {
	raw := parseYAML(t, `
proxies:
  - name: "香港 01"
    type: ss
    server: 1.1.1.1
    port: 443
    cipher: aes-128-gcm
    password: secret
proxy-groups:
  - name: "总选择"
    type: select
    proxies:
      - "香港组"
  - name: "香港组"
    type: select
    proxies:
      - "香港 01"
rules:
  - MATCH,总选择
`)

	chains := &ChainConfig{
		Enabled:  true,
		Expose:   true,
		PinToTop: true,
		Nodes: []ChainNode{
			{
				Name:    "通过香港组",
				Enabled: true,
				Type:    "http",
				Server:  "203.0.113.5",
				Port:    8080,
				Dialer:  "香港组",
			},
			{
				Name:    "订阅改名后节点",
				Enabled: true,
				Type:    "socks5",
				Server:  "203.0.113.6",
				Port:    1080,
				Dialer:  "已被删除的旧节点",
			},
		},
	}

	if err := applyChains(raw, chains); err != nil {
		t.Fatalf("applyChains: %v", err)
	}

	parsed, err := config.ParseRawConfig(raw)
	if err != nil {
		t.Fatalf("ParseRawConfig failed: %v", err)
	}

	// 香港组 is used as dialer -> must NOT contain 🏠 住宅IP落地 (would cause loop)
	hkGrp := parsed.Proxies["香港组"].Adapter().(outboundgroup.ProxyGroup)
	for _, p := range hkGrp.Proxies() {
		if p.Name() == defaultChainGroupName {
			t.Fatalf("dialer group 香港组 must not contain landing group")
		}
	}

	// 总选择 is NOT reachable from 香港组 -> gets 🏠 住宅IP落地
	mainGrp := parsed.Proxies["总选择"].Adapter().(outboundgroup.ProxyGroup)
	if mainGrp.Proxies()[0].Name() != defaultChainGroupName {
		t.Fatalf("expected 总选择 to pin %q", defaultChainGroupName)
	}

	// Missing dialer should fall back to auto front group rather than breaking
	fallbackNode := parsed.Proxies["订阅改名后节点"]
	if fallbackNode == nil {
		t.Fatalf("node with missing dialer should still exist via fallback")
	}
	if got := fallbackNode.ProxyInfo().DialerProxy; got != defaultFrontGroupName {
		t.Fatalf("expected fallback dialer %q, got %q", defaultFrontGroupName, got)
	}
}
