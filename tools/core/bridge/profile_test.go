package mihomodbridge

import (
	"bytes"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"go.yaml.in/yaml/v3"
)

const nodesOnly = "proxies:\n  - {name: on, type: socks5, server: 127.0.0.1, port: 1080}\n"

func decode(t *testing.T, data []byte) map[string]any {
	t.Helper()
	var value map[string]any
	if err := yaml.Unmarshal(data, &value); err != nil {
		t.Fatal(err)
	}
	return value
}

func TestDefaultsAndStacks(t *testing.T) {
	for _, stack := range []string{"gvisor", "system", "mixed"} {
		prepared, err := Prepare([]byte(nodesOnly), true, true, stack)
		if err != nil {
			t.Fatal(err)
		}
		cfg := decode(t, prepared)
		tun := cfg["tun"].(map[string]any)
		if tun["stack"] != stack || tun["file-descriptor"] != 3 || tun["auto-route"] != false {
			t.Fatal(tun)
		}
		if cfg["dns"].(map[string]any)["enable"] != true {
			t.Fatal("DNS disabled")
		}
		if cfg["proxies"].([]any)[0].(map[string]any)["name"] != "on" {
			t.Fatal("YAML 1.1 boolean damaged node name")
		}
		if cfg["proxy-groups"].([]any)[0].(map[string]any)["name"] != "Proxy" {
			t.Fatal("missing default selector")
		}
		if !reflect.DeepEqual(cfg["rules"], []any{"MATCH,Proxy"}) {
			t.Fatal("missing catch-all")
		}
	}
}

func TestPreservePoliciesAndResolvers(t *testing.T) {
	if _, err := Prepare([]byte("dns: {enable: true, nameserver: [1.1.1.1]}\nrules: ['MATCH,DIRECT']\n"), false, true, "gvisor"); err != nil {
		t.Fatal("valid DNS-only policy rejected:", err)
	}
	profile := nodesOnly + `dns:
  enable: true
  enhanced-mode: redir-host
  nameserver: [https://custom.example/dns-query]
  nameserver-policy: {'+.example': [1.2.3.4]}
proxy-groups: [{name: custom, type: select, proxies: [on]}]
rules: ['DOMAIN,example.org,DIRECT', 'MATCH,custom']
tun: {enable: false, stack: system}
`
	before := decode(t, []byte(profile))
	data, err := Prepare([]byte(profile), false, true, "gvisor")
	if err != nil {
		t.Fatal(err)
	}
	after := decode(t, data)
	for _, key := range []string{"proxies", "proxy-groups", "rules"} {
		if !reflect.DeepEqual(before[key], after[key]) {
			t.Fatalf("changed %s", key)
		}
	}
	for _, key := range []string{"nameserver", "nameserver-policy", "enhanced-mode"} {
		if !reflect.DeepEqual(before["dns"].(map[string]any)[key], after["dns"].(map[string]any)[key]) {
			t.Fatalf("changed DNS %s", key)
		}
	}
	if after["tun"].(map[string]any)["enable"] != false {
		t.Fatal("explicit root TUN disable overwritten")
	}
	disabled, err := Prepare([]byte(profile), false, false, "gvisor")
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(before, decode(t, disabled)) {
		t.Fatal("disabled defaults changed root profile")
	}
}

func TestVpnCompatibilityAndValidation(t *testing.T) {
	if _, err := Prepare([]byte(nodesOnly+"dns: {enable: on, nameserver: [1.1.1.1]}\n"), true, false, "system"); err != nil {
		t.Fatal("valid legacy YAML boolean rejected:", err)
	}
	profile := nodesOnly + "dns: {enable: true, nameserver: [1.1.1.1], listen: '0.0.0.0:53'}\nredir-port: 7892\nport: 80\nlisteners: [{name: x, type: tun, port: 1234}]\n"
	data, err := Prepare([]byte(profile), true, false, "mixed")
	if err != nil {
		t.Fatal(err)
	}
	cfg := decode(t, data)
	if _, exists := cfg["dns"].(map[string]any)["listen"]; exists {
		t.Fatal("privileged DNS listener survived")
	}
	if cfg["port"] != 0 || cfg["redir-port"] != 0 || len(cfg["listeners"].([]any)) != 0 {
		t.Fatal("root-only listener survived")
	}
	if _, err = Prepare([]byte(nodesOnly), true, false, "mixed"); err == nil {
		t.Fatal("missing DNS silently accepted with defaults off")
	}

	root, err := Prepare([]byte(nodesOnly+"tun: {enable: true, file-descriptor: 3, auto-route: false}\n"), false, true, "gvisor")
	if err != nil {
		t.Fatal(err)
	}
	rootTun := decode(t, root)["tun"].(map[string]any)
	if _, exists := rootTun["file-descriptor"]; exists || rootTun["auto-route"] != true {
		t.Fatal("Root kept another app's inherited TUN descriptor")
	}
	for _, input := range []string{"", "dns: [", "[]", "proxies: []", "x: 1\nx: 2", "x: 1\n---\nx: 2"} {
		if _, err = Prepare([]byte(input), true, true, "mixed"); err == nil {
			t.Fatalf("accepted invalid/incomplete input %q", input)
		}
	}
}

func TestOriginalAndFailedRuntimePreserved(t *testing.T) {
	dir := t.TempDir()
	input := filepath.Join(dir, "original.yaml")
	output := filepath.Join(dir, "runtime.yaml")
	original := []byte(nodesOnly)
	os.WriteFile(input, original, 0600)
	if err := PrepareFile(input, output, true, true, "system", nil); err != nil {
		t.Fatal(err)
	}
	saved, _ := os.ReadFile(output)
	source, _ := os.ReadFile(input)
	if !bytes.Equal(source, original) {
		t.Fatal("subscription overwritten")
	}
	if err := PrepareFile(input, output, true, true, "invalid", nil); err == nil {
		t.Fatal("invalid stack accepted")
	}
	current, _ := os.ReadFile(output)
	if !bytes.Equal(current, saved) {
		t.Fatal("failed adaptation replaced runtime")
	}
}

func TestUntouchedScalarsKeepLiteralText(t *testing.T) {
	profile := `secret: 0123
hex: 0x1F
grouped: 1_000
exp: 1e3
since: 2024-01-01
proxies:
  - name: r
    type: vless
    server: 127.0.0.1
    port: 443
    short-id: 0123
    flow: xtls-rprx-vision
`
	for _, vpn := range []bool{false, true} {
		data, err := Prepare([]byte(profile), vpn, true, "mixed")
		if err != nil {
			t.Fatal(err)
		}
		text := string(data)
		for _, want := range []string{"secret: 0123\n", "hex: 0x1F\n", "grouped: 1_000\n", "exp: 1e3\n",
			"since: 2024-01-01\n", "short-id: 0123\n"} {
			if !strings.Contains(text, want) {
				t.Fatalf("vpn=%v lost literal %q:\n%s", vpn, want, text)
			}
		}
	}
}

func TestAnchorsSurviveEdits(t *testing.T) {
	profiles := []string{
		// Merge keys in untouched entries are reused verbatim.
		"common: &common {type: socks5, server: 127.0.0.1}\nproxies:\n  - {<<: *common, name: a, port: 1080}\n",
		// An edited subtree that defines an anchor forces the plain re-encode.
		"dns: &dns {enable: false, nameserver: [1.1.1.1]}\nkeep: *dns\n" + nodesOnly,
		// A dropped listener that defines an anchor must not leave a dangling alias.
		nodesOnly + "listeners:\n  - &l {name: r, type: redir, port: 7000}\nkeep: *l\n",
	}
	for _, profile := range profiles {
		for _, vpn := range []bool{false, true} {
			data, err := Prepare([]byte(profile), vpn, true, "mixed")
			if err != nil {
				t.Fatalf("%q vpn=%v: %v", profile, vpn, err)
			}
			cfg := decode(t, data)
			if cfg["dns"].(map[string]any)["enable"] != true {
				t.Fatalf("defaults lost:\n%s", data)
			}
			if strings.HasPrefix(profile, "common:") && !strings.Contains(string(data), "<<: *common") {
				t.Fatalf("untouched merge key re-encoded:\n%s", data)
			}
			proxy := cfg["proxies"].([]any)[0].(map[string]any)
			if proxy["server"] != "127.0.0.1" || proxy["type"] != "socks5" {
				t.Fatalf("merged proxy damaged:\n%s", data)
			}
		}
	}
}

func TestVpnControllerPorts(t *testing.T) {
	profile := nodesOnly + "dns: {enable: true, nameserver: [1.1.1.1]}\nexternal-controller: '0.0.0.0:80'\nexternal-controller-tls: 127.0.0.1:443\n"
	data, err := Prepare([]byte(profile), true, false, "mixed")
	if err != nil {
		t.Fatal(err)
	}
	cfg := decode(t, data)
	if cfg["external-controller"] != "0.0.0.0:9090" {
		t.Fatal("privileged controller kept:", cfg["external-controller"])
	}
	if _, exists := cfg["external-controller-tls"]; exists {
		t.Fatal("privileged TLS controller kept")
	}
	if !strings.Contains(string(data), "\nexternal-controller: 0.0.0.0:9090\n") {
		t.Fatalf("controller not a plain top-level line for VpnCore.controller():\n%s", data)
	}
	kept := nodesOnly + "dns: {enable: true, nameserver: [1.1.1.1]}\nexternal-controller: 127.0.0.1:9999\nexternal-controller-tls: 127.0.0.1:9443\n"
	if data, err = Prepare([]byte(kept), true, false, "mixed"); err != nil {
		t.Fatal(err)
	}
	if cfg = decode(t, data); cfg["external-controller"] != "127.0.0.1:9999" || cfg["external-controller-tls"] != "127.0.0.1:9443" {
		t.Fatal("unprivileged controllers changed")
	}
	root, err := Prepare([]byte(profile), false, false, "mixed")
	if err != nil {
		t.Fatal(err)
	}
	if decode(t, root)["external-controller"] != "0.0.0.0:80" {
		t.Fatal("root controller changed")
	}
}

func TestDirectModeAndDefaultConflicts(t *testing.T) {
	for _, mode := range []string{"direct", "Direct", "DIRECT"} {
		if _, err := Prepare([]byte("mode: "+mode+"\n"), false, true, "mixed"); err != nil {
			t.Fatalf("mode %s rejected: %v", mode, err)
		}
	}
	if _, err := Prepare([]byte("mode: 1\n"), false, true, "mixed"); err == nil {
		t.Fatal("non-string mode accepted without proxies")
	}
	for _, extra := range []string{"port: 7890\n", "socks-port: 7890\n", "listeners: [{name: m, type: mixed, port: 7890}]\n"} {
		data, err := Prepare([]byte(nodesOnly+extra), false, true, "mixed")
		if err != nil {
			t.Fatal(err)
		}
		if _, exists := decode(t, data)["mixed-port"]; exists {
			t.Fatalf("mixed-port 7890 added beside %q", extra)
		}
	}
	data, _ := Prepare([]byte(nodesOnly), false, true, "mixed")
	if decode(t, data)["mixed-port"] != 7890 {
		t.Fatal("default mixed-port missing")
	}
	for _, extra := range []string{"external-controller-unix: mihomo.sock\n", "external-controller-tls: 127.0.0.1:9443\n"} {
		data, err := Prepare([]byte(nodesOnly+extra), false, true, "mixed")
		if err != nil {
			t.Fatal(err)
		}
		if _, exists := decode(t, data)["external-controller"]; exists {
			t.Fatalf("external-controller forced beside %q", extra)
		}
	}
	if data, _ = Prepare([]byte(nodesOnly+"external-controller: ''\n"), false, true, "mixed"); decode(t, data)["external-controller"] != "127.0.0.1:9090" {
		t.Fatal("empty controller not defaulted")
	}
}

func TestGeoXOverride(t *testing.T) {
	geox, err := ParseGeoX(`{"geoip":"https://example.com/geoip.dat","geosite":" ","asn":"http://mirror.test/asn.mmdb"}`)
	if err != nil || len(geox) != 2 {
		t.Fatalf("parse: %v %v", geox, err)
	}
	for _, bad := range []string{`{"mmdb":"ftp://x/y"}`, `{"other":"https://x/y"}`, `{"geoip":1}`, `[`} {
		if _, err := ParseGeoX(bad); err == nil {
			t.Fatalf("accepted %s", bad)
		}
	}
	if empty, err := ParseGeoX(""); err != nil || len(empty) != 0 {
		t.Fatalf("empty: %v %v", empty, err)
	}
	profile := nodesOnly + "geox-url: {geoip: https://old/geoip.dat, mmdb: https://old/country.mmdb}\n"
	for _, defaults := range []bool{true, false} {
		data, err := PrepareGeoX([]byte(profile+"dns: {enable: true, nameserver: [1.1.1.1]}\n"), true, defaults, "mixed", geox)
		if err != nil {
			t.Fatal(err)
		}
		sources := decode(t, data)["geox-url"].(map[string]any)
		if sources["geoip"] != "https://example.com/geoip.dat" || sources["asn"] != "http://mirror.test/asn.mmdb" ||
			sources["mmdb"] != "https://old/country.mmdb" || sources["geosite"] != nil {
			t.Fatalf("geox-url: %v", sources)
		}
	}
	data, err := Prepare([]byte(profile), false, true, "mixed")
	if err != nil {
		t.Fatal(err)
	}
	if decode(t, data)["geox-url"].(map[string]any)["geoip"] != "https://old/geoip.dat" {
		t.Fatal("profile geox-url changed without an override")
	}
}

func TestVpnNetworkOptions(t *testing.T) {
	profile := []byte("dns: {enable: true, nameserver: [1.1.1.1]}\nproxies: [{name: p, type: socks5, server: 127.0.0.1, port: 1080}]\n")
	defer func() { VPNDNSHijackAll, VPNIPv6 = true, true }()
	VPNDNSHijackAll, VPNIPv6 = false, false
	data, err := PrepareGeoX(profile, true, true, "mixed", nil)
	if err != nil {
		t.Fatal(err)
	}
	text := string(data)
	if !strings.Contains(text, VPNResolver) || strings.Contains(text, "any:53") || strings.Contains(text, "inet6-address") {
		t.Fatalf("options not applied:\n%s", text)
	}
	VPNDNSHijackAll, VPNIPv6 = true, true
	data, err = PrepareGeoX(profile, true, true, "mixed", nil)
	if err != nil || !strings.Contains(string(data), "any:53") || !strings.Contains(string(data), "inet6-address") {
		t.Fatalf("defaults changed: %v\n%s", err, data)
	}
}

func TestOverride(t *testing.T) {
	profile := []byte("mode: rule\ndns: {enable: true, nameserver: [1.1.1.1], ipv6: true}\n" +
		"proxies: [{name: p, type: socks5, server: 127.0.0.1, port: 1080}]\nrules:\n  - MATCH,p\n")
	defer func() { Override = nil }()
	Override = []byte("mode: global\ndns: {ipv6: false}\nprepend-rules:\n  - DOMAIN,a.com,DIRECT\n")
	data, err := PrepareGeoX(profile, true, true, "mixed", nil)
	if err != nil {
		t.Fatal(err)
	}
	var config map[string]any
	if err := yaml.Unmarshal(data, &config); err != nil {
		t.Fatal(err)
	}
	dns := config["dns"].(map[string]any)
	rules := config["rules"].([]any)
	if config["mode"] != "global" || dns["ipv6"] != false || dns["nameserver"] == nil ||
		len(rules) != 2 || rules[0] != "DOMAIN,a.com,DIRECT" || rules[1] != "MATCH,p" {
		t.Fatalf("override not applied:\n%s", data)
	}
	Override = []byte("append-rules: nope\n")
	if _, err := PrepareGeoX(profile, true, true, "mixed", nil); err == nil {
		t.Fatal("bad override accepted")
	}
}
