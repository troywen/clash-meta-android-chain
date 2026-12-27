package tunnel

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/ca"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel"
)

// ExitIpInfo is the result of an exit ip lookup through a given proxy/group.
type ExitIpInfo struct {
	Ok           bool   `json:"ok"`
	Ip           string `json:"ip"`
	Country      string `json:"country"`
	Region       string `json:"region"`
	City         string `json:"city"`
	Isp          string `json:"isp"`
	Org          string `json:"org"`
	Asn          string `json:"asn"`
	Hosting      bool   `json:"hosting"`
	Proxy        bool   `json:"proxy"`
	Mobile       bool   `json:"mobile"`
	HasFlags     bool   `json:"hasFlags"`
	Source       string `json:"source"`
	LatencyMs    int64  `json:"latencyMs"`
	ResolvedPath string `json:"resolvedPath"`
	DialerPath   string `json:"dialerPath"`
	Error        string `json:"error"`
}

func newProxyClient(proxy C.Proxy) *http.Client {
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			metadata := &C.Metadata{NetWork: C.TCP}
			if err := metadata.SetRemoteAddress(addr); err != nil {
				return nil, err
			}
			return proxy.DialContext(ctx, metadata)
		},
		TLSClientConfig: &tls.Config{
			RootCAs: ca.GetCertPool(),
		},
		DisableKeepAlives:   true,
		TLSHandshakeTimeout: 10 * time.Second,
	}

	return &http.Client{Transport: transport, Timeout: 20 * time.Second}
}

// resolveProxyPath walks ProxyGroup selections to find the leaf proxy name
// and human-readable selection chain (e.g. "🏠 住宅IP落地 → 美国住宅1").
func resolveProxyPath(proxies map[string]C.Proxy, start string) (path string, leaf C.Proxy) {
	seen := map[string]bool{}
	var parts []string
	cur := start
	for i := 0; i < 12; i++ {
		if cur == "" || seen[cur] {
			break
		}
		seen[cur] = true
		parts = append(parts, cur)
		p, ok := proxies[cur]
		if !ok {
			break
		}
		leaf = p
		g, ok := p.Adapter().(outboundgroup.ProxyGroup)
		if !ok {
			break
		}
		now := g.Now()
		if now == "" || now == cur {
			break
		}
		// find the actual child proxy if it lives inside a provider
		if _, exists := proxies[now]; !exists {
			parts = append(parts, now)
			for _, child := range g.Proxies() {
				if child.Name() == now {
					leaf = child
					break
				}
			}
			break
		}
		cur = now
	}
	return strings.Join(parts, " → "), leaf
}

func fetchJson(client *http.Client, url string, out any) error {
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "curl/8.5.0")
	req.Header.Set("Accept", "application/json")

	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	body, err := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
	if err != nil {
		return err
	}
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("http %d", resp.StatusCode)
	}

	return json.Unmarshal(body, out)
}

func queryIpApi(client *http.Client) (*ExitIpInfo, error) {
	var r struct {
		Status     string `json:"status"`
		Message    string `json:"message"`
		Query      string `json:"query"`
		Country    string `json:"country"`
		RegionName string `json:"regionName"`
		City       string `json:"city"`
		Isp        string `json:"isp"`
		Org        string `json:"org"`
		As         string `json:"as"`
		Hosting    bool   `json:"hosting"`
		Proxy      bool   `json:"proxy"`
		Mobile     bool   `json:"mobile"`
	}
	err := fetchJson(client, "http://ip-api.com/json/?lang=zh-CN&fields=status,message,country,regionName,city,isp,org,as,query,proxy,hosting,mobile", &r)
	if err != nil {
		return nil, err
	}
	if r.Status != "success" {
		return nil, fmt.Errorf("ip-api: %s", r.Message)
	}
	return &ExitIpInfo{
		Ok: true, Ip: r.Query, Country: r.Country, Region: r.RegionName, City: r.City,
		Isp: r.Isp, Org: r.Org, Asn: r.As, Hosting: r.Hosting, Proxy: r.Proxy, Mobile: r.Mobile,
		HasFlags: true, Source: "ip-api.com",
	}, nil
}

func queryIpInfo(client *http.Client) (*ExitIpInfo, error) {
	var r struct {
		Ip      string `json:"ip"`
		City    string `json:"city"`
		Region  string `json:"region"`
		Country string `json:"country"`
		Org     string `json:"org"`
	}
	if err := fetchJson(client, "https://ipinfo.io/json", &r); err != nil {
		return nil, err
	}
	if r.Ip == "" {
		return nil, fmt.Errorf("ipinfo: empty response")
	}
	return &ExitIpInfo{
		Ok: true, Ip: r.Ip, Country: r.Country, Region: r.Region, City: r.City,
		Org: r.Org, Isp: r.Org, Source: "ipinfo.io",
	}, nil
}

func queryIpSb(client *http.Client) (*ExitIpInfo, error) {
	var r struct {
		Ip           string `json:"ip"`
		Country      string `json:"country"`
		Region       string `json:"region"`
		City         string `json:"city"`
		Isp          string `json:"isp"`
		Organization string `json:"organization"`
		Asn          int    `json:"asn"`
	}
	if err := fetchJson(client, "https://api.ip.sb/geoip", &r); err != nil {
		return nil, err
	}
	if r.Ip == "" {
		return nil, fmt.Errorf("ip.sb: empty response")
	}
	return &ExitIpInfo{
		Ok: true, Ip: r.Ip, Country: r.Country, Region: r.Region, City: r.City,
		Isp: r.Isp, Org: r.Organization, Asn: fmt.Sprintf("AS%d", r.Asn), Source: "ip.sb",
	}, nil
}

// QueryExitIp performs a real HTTP request through the given proxy or group
// and returns the public exit ip seen by the remote server.
func QueryExitIp(name string) *ExitIpInfo {
	proxies := tunnel.Proxies()
	proxy, ok := proxies[name]
	if !ok {
		return &ExitIpInfo{Error: fmt.Sprintf("代理 `%s` 不存在（请确认服务已启动且落地节点已启用）", name)}
	}

	resolvedPath, leaf := resolveProxyPath(proxies, name)
	dialerPath := ""
	if leaf != nil {
		if d := leaf.ProxyInfo().DialerProxy; d != "" {
			dialerPath, _ = resolveProxyPath(proxies, d)
		}
	}

	client := newProxyClient(proxy)

	var errs []string
	for _, q := range []func(*http.Client) (*ExitIpInfo, error){queryIpApi, queryIpInfo, queryIpSb} {
		start := time.Now()
		info, err := q(client)
		if err == nil {
			info.LatencyMs = time.Since(start).Milliseconds()
			info.ResolvedPath = resolvedPath
			info.DialerPath = dialerPath
			return info
		}
		errs = append(errs, err.Error())
	}

	return &ExitIpInfo{
		ResolvedPath: resolvedPath,
		DialerPath:   dialerPath,
		Error:        strings.Join(errs, "; "),
	}
}
