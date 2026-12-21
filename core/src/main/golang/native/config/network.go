package config

import (
	"encoding/json"
	"github.com/metacubex/mihomo/common/orderedmap"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	"net/url"
	"os"
	"strings"
)

type networkOptions struct {
	Mode   string
	Server string
	IPv4   bool
}

func networkSettings() networkOptions {
	var p networkOptions
	b, err := os.ReadFile(C.Path.Resolve("network-settings.json"))
	if err == nil && json.Unmarshal(b, &p) != nil {
		return networkOptions{Mode: "profile"}
	}
	return p
}

func networkPolicy(cfg *config.RawConfig, p networkOptions) {
	const direct = "DOMAIN-SUFFIX,010199.xyz,DIRECT"
	rules := make([]string, 1, len(cfg.Rule)+1)
	rules[0] = direct
	for _, rule := range cfg.Rule {
		if rule != direct {
			rules = append(rules, rule)
		}
	}
	cfg.Rule = rules
	dns := &cfg.DNS
	local := []string{"https://223.5.5.5/dns-query#DIRECT", "https://1.12.12.12/dns-query#DIRECT"}
	if dns.NameServerPolicy == nil {
		dns.NameServerPolicy = orderedmap.New[string, any]()
	}
	add := func(domain string, servers []string) {
		key := "+." + domain
		if _, exists := dns.NameServerPolicy.Get(key); !exists || domain == "010199.xyz" {
			dns.NameServerPolicy.Set(key, servers)
		}
		if dns.FakeIPFilterMode == C.FilterBlackList {
			for _, existing := range dns.FakeIPFilter {
				if existing == key {
					return
				}
			}
			dns.FakeIPFilter = append(dns.FakeIPFilter, key)
		}
	}
	add("010199.xyz", local)
	if p.Mode == "profile" {
		return
	}
	if len(dns.ProxyServerNameserver) == 0 {
		dns.ProxyServerNameserver = local
	}
	if len(dns.DirectNameServer) == 0 {
		dns.DirectNameServer = local
		dns.DirectNameServerFollowPolicy = true
	}
	if p.IPv4 {
		dns.IPv6 = false
	}
	if p.Mode == "compatible" {
		dns.EnhancedMode = C.DNSMapping
	}
	for _, s := range []string{"lan", "local", "home.arpa"} {
		add(s, []string{"system://"})
	}
	for _, s := range []string{"sxnn.de", "jc116.com", "sxy.52nm.de", "sxy-api.52nm.de"} {
		add(s, local)
	}
	domestic := strings.Fields("cn qq.com weixin.com wechat.com qpic.cn gtimg.com tencent.com taobao.com tmall.com alicdn.com alipay.com alipayobjects.com jd.com 360buyimg.com meituan.com dianping.com douyin.com douyincdn.com bytedance.com byteimg.com bilibili.com hdslb.com bilivideo.com baidu.com bdstatic.com 163.com 126.com xiaohongshu.com xhscdn.com kuaishou.com weibo.com sinaimg.cn amap.com mi.com miui.com")
	for _, s := range domestic {
		add(s, local)
	}
	if p.Mode == "secure" {
		dns.NameServer = local
		for _, group := range cfg.ProxyGroup {
			if group["name"] == "节点选择" {
				dns.NameServer = []string{"https://1.1.1.1/dns-query#节点选择", "https://8.8.8.8/dns-query#节点选择"}
				break
			}
		}
		dns.Fallback = nil
	} else if p.Mode == "custom" {
		if u, err := url.Parse(p.Server); err == nil && u.Scheme == "https" && u.Hostname() != "" && u.User == nil && u.Fragment == "" && u.RawQuery == "" {
			dns.NameServer = []string{p.Server}
			dns.Fallback = nil
		}
	}
	// The rule engine ignores this tail in global mode. Never precede a business rule.
	for i, r := range cfg.Rule {
		parts := strings.Split(r, ",")
		if len(parts) != 2 || !strings.EqualFold(strings.TrimSpace(parts[0]), "MATCH") {
			continue
		}
		target := strings.TrimSpace(parts[1])
		if target != "节点选择" && target != "漏网之鱼" && target != "代理" && target != "PROXY" {
			break
		}
		tail := []string{}
		for _, domain := range domestic {
			candidate := "DOMAIN-SUFFIX," + domain + ",DIRECT"
			exists := false
			for _, line := range cfg.Rule[:i] {
				if line == candidate {
					exists = true
					break
				}
			}
			if !exists {
				tail = append(tail, candidate)
			}
		}
		cfg.Rule = append(cfg.Rule[:i:i], append(tail, cfg.Rule[i:]...)...)
		break
	}
}
