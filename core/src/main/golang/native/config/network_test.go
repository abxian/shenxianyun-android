package config

import (
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
	_ "github.com/metacubex/mihomo/hub/executor"
	"reflect"
	"testing"
)

func TestNetwork(t *testing.T) {
	for _, mode := range []string{"smart", "compatible", "secure", "profile", "custom"} {
		cfg := config.DefaultRawConfig()
		cfg.DNS.Enable = true
		cfg.DNS.EnhancedMode = C.DNSFakeIP
		cfg.ProxyGroup = []map[string]any{{"name": "节点选择", "type": "select", "proxies": []any{"DIRECT"}}}
		cfg.Rule = []string{"DOMAIN-SUFFIX,douyin.com,节点选择", "MATCH,节点选择"}
		cfg.DNS.FakeIPFilter = []string{"+.test.org"}
		p := networkOptions{Mode: mode, Server: "https://dns.alidns.com/dns-query"}
		networkPolicy(cfg, p)
		if cfg.Rule[0] != "DOMAIN-SUFFIX,010199.xyz,DIRECT" || cfg.DNS.FakeIPFilter[1] != "+.010199.xyz" {
			t.Fatal(mode)
		}
		if servers, ok := cfg.DNS.NameServerPolicy.Get("+.010199.xyz"); !ok || servers.([]string)[0] != "https://223.5.5.5/dns-query#DIRECT" {
			t.Fatal(mode)
		}
		if cfg.Rule[1] != "DOMAIN-SUFFIX,douyin.com,节点选择" || cfg.Rule[len(cfg.Rule)-1] != "MATCH,节点选择" {
			t.Fatal(mode)
		}
		if mode == "profile" && len(cfg.Rule) != 3 {
			t.Fatal(mode)
		}
		if mode != "profile" {
			if len(cfg.Rule) < 20 || cfg.DNS.FakeIPFilter[0] != "+.test.org" {
				t.Fatal(mode)
			}
			cfg.DNS.NameServerPolicy.Set("+.qq.com", []string{"119.29.29.29"})
			rules := append([]string(nil), cfg.Rule...)
			networkPolicy(cfg, p)
			v, _ := cfg.DNS.NameServerPolicy.Get("+.qq.com")
			if !reflect.DeepEqual(v, []string{"119.29.29.29"}) || !reflect.DeepEqual(rules, cfg.Rule) {
				t.Fatal(mode)
			}
		}
		if _, err := config.ParseRawConfig(cfg); err != nil {
			t.Fatal(mode, err)
		}
	}
}
