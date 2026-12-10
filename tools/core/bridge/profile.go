package mihomodbridge

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"strconv"
	"strings"

	"go.yaml.in/yaml/v3"
)

func mapping(parent map[string]any, key string) (map[string]any, error) {
	if value, exists := parent[key]; exists && value != nil {
		if result, ok := value.(map[string]any); ok {
			return result, nil
		}
		return nil, fmt.Errorf("%s must be a mapping", key)
	}
	result := map[string]any{}
	parent[key] = result
	return result, nil
}

func missing(parent map[string]any, key string, value any) {
	if old, exists := parent[key]; !exists || old == nil {
		parent[key] = value
	}
}

func emptyList(value any) bool {
	if value == nil {
		return true
	}
	list, ok := value.([]any)
	return ok && len(list) == 0
}

func boolean(value any) bool {
	if result, ok := value.(bool); ok {
		return result
	}
	if text, ok := value.(string); ok {
		switch strings.ToLower(text) {
		case "y", "yes", "on":
			return true
		}
	}
	return false
}

// geoXKeys are the geox-url entries the app may override; every other key is rejected.
var geoXKeys = map[string]bool{"geoip": true, "geosite": true, "mmdb": true, "asn": true}

// ParseGeoX reads the app's GEO source override, a JSON object of geoXKeys to http(s) URLs.
// Empty text or empty values mean "keep the profile's own".
func ParseGeoX(text string) (map[string]string, error) {
	result := map[string]string{}
	if strings.TrimSpace(text) == "" {
		return result, nil
	}
	var raw map[string]any
	if err := json.Unmarshal([]byte(text), &raw); err != nil {
		return nil, fmt.Errorf("GEO sources: %w", err)
	}
	for key, value := range raw {
		if !geoXKeys[key] {
			return nil, fmt.Errorf("GEO sources: unknown key %q", key)
		}
		address, ok := value.(string)
		if !ok {
			return nil, fmt.Errorf("GEO sources: %s must be a string", key)
		}
		address = strings.TrimSpace(address)
		if address == "" {
			continue
		}
		parsed, err := url.Parse(address)
		if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
			return nil, fmt.Errorf("GEO sources: %s must be an http(s) URL", key)
		}
		result[key] = address
	}
	return result, nil
}

// Prepare never rewrites the subscription itself. The core still validates the resulting YAML.
func Prepare(profile []byte, vpn, defaults bool, stack string) ([]byte, error) {
	return PrepareGeoX(profile, vpn, defaults, stack, nil)
}

// PrepareGeoX is Prepare with GEO download sources that replace the profile's geox-url entries.
// VPN TUN choices set by the app; the defaults keep the original behavior.
var (
	// VPNDNSHijackAll answers DNS sent to any server; off, only the VPN's own resolver is answered.
	VPNDNSHijackAll = true
	// VPNIPv6 gives the TUN an IPv6 address; the app routes IPv6 into the VPN only when on.
	VPNIPv6 = true
	// VPNTun turns the TUN on; off, the core runs as a plain proxy until the VPN is switched on.
	VPNTun = true
)

// Override is a per-profile YAML mapping laid over the profile: mappings merge key by key,
// other values replace, and prepend-rules / append-rules extend the rule list.
var Override []byte

func applyOverride(config map[string]any, data []byte) error {
	var layer map[string]any
	if err := yaml.Unmarshal(data, &layer); err != nil {
		return err
	}
	rules := func(key string) ([]any, error) {
		value, exists := layer[key]
		delete(layer, key)
		if !exists || value == nil {
			return nil, nil
		}
		list, ok := value.([]any)
		if !ok {
			return nil, fmt.Errorf("%s must be a list", key)
		}
		return list, nil
	}
	prepend, err := rules("prepend-rules")
	if err != nil {
		return err
	}
	appended, err := rules("append-rules")
	if err != nil {
		return err
	}
	mergeLayer(config, layer)
	if len(prepend)+len(appended) > 0 {
		existing, ok := config["rules"].([]any)
		if config["rules"] != nil && !ok {
			return fmt.Errorf("rules must be a list")
		}
		combined := append(append([]any{}, prepend...), existing...)
		config["rules"] = append(combined, appended...)
	}
	return nil
}

func mergeLayer(target, layer map[string]any) {
	for key, value := range layer {
		if child, ok := value.(map[string]any); ok {
			if existing, ok := target[key].(map[string]any); ok {
				mergeLayer(existing, child)
				continue
			}
		}
		target[key] = value
	}
}

// VPNResolver is the DNS server the VpnService hands to Android.
const VPNResolver = "172.19.0.2:53"

func PrepareGeoX(profile []byte, vpn, defaults bool, stack string, geox map[string]string) ([]byte, error) {
	if len(profile) == 0 || len(profile) > 32*1024*1024 {
		return nil, fmt.Errorf("empty or oversized profile")
	}
	// The document is kept as a node tree so untouched scalars (0123, 0x1F, dates…) keep
	// their literal text; the edits below run on plain values and are merged back in.
	var document yaml.Node
	decoder := yaml.NewDecoder(bytes.NewReader(profile))
	if err := decoder.Decode(&document); err != nil {
		return nil, err
	}
	var extra yaml.Node
	if err := decoder.Decode(&extra); err != io.EOF {
		return nil, fmt.Errorf("only one YAML document is supported")
	}
	var original, config map[string]any
	if err := document.Decode(&original); err != nil {
		return nil, err
	}
	if len(original) == 0 {
		return nil, fmt.Errorf("profile must be a nonempty mapping")
	}
	if err := document.Decode(&config); err != nil {
		return nil, err
	}
	if len(Override) > 0 {
		if err := applyOverride(config, Override); err != nil {
			return nil, fmt.Errorf("override: %w", err)
		}
	}
	if defaults {
		if !portInUse(config, 7890) {
			missing(config, "mixed-port", 7890)
		}
		missing(config, "allow-lan", false)
		missing(config, "mode", "rule")
		missing(config, "log-level", "info")
		missing(config, "ipv6", true)
		if !nonEmpty(config["external-controller"]) && !nonEmpty(config["external-controller-unix"]) &&
			!nonEmpty(config["external-controller-tls"]) {
			config["external-controller"] = "127.0.0.1:9090"
		}
		dns, err := mapping(config, "dns")
		if err != nil {
			return nil, err
		}
		// Android TUN DNS cannot work with DNS disabled. Keep every supplied resolver/policy.
		dns["enable"] = true
		missing(dns, "ipv6", config["ipv6"])
		missing(dns, "enhanced-mode", "fake-ip")
		missing(dns, "fake-ip-range", "198.18.0.1/16")
		if emptyList(dns["default-nameserver"]) {
			dns["default-nameserver"] = []string{"1.1.1.1", "8.8.8.8"}
		}
		servers := []string{"https://1.1.1.1/dns-query", "https://dns.google/dns-query"}
		if emptyList(dns["nameserver"]) {
			dns["nameserver"] = servers
		}
		if boolean(dns["respect-rules"]) && emptyList(dns["proxy-server-nameserver"]) {
			dns["proxy-server-nameserver"] = servers
		}
		state, err := mapping(config, "profile")
		if err != nil {
			return nil, err
		}
		missing(state, "store-selected", true)
		missing(state, "store-fake-ip", true)
		if !vpn {
			tun, err := mapping(config, "tun")
			if err != nil {
				return nil, err
			}
			if fd, err := strconv.Atoi(fmt.Sprint(tun["file-descriptor"])); err == nil && fd >= 0 {
				delete(tun, "file-descriptor")
				tun["auto-route"], tun["auto-detect-interface"] = true, true
			}
			missing(tun, "enable", true)
			missing(tun, "stack", "mixed")
			missing(tun, "auto-route", true)
			missing(tun, "auto-detect-interface", true)
			missing(tun, "dns-hijack", []string{"any:53", "tcp://any:53"})
		}
		if err := routingDefaults(config); err != nil {
			return nil, err
		}
	}
	if len(geox) > 0 {
		// An explicit app setting, so it applies whether or not defaults are filled in.
		sources, err := mapping(config, "geox-url")
		if err != nil {
			return nil, err
		}
		for key, address := range geox {
			sources[key] = address
		}
	}
	if vpn {
		switch stack {
		case "system", "gvisor", "mixed":
		default:
			return nil, fmt.Errorf("unsupported VPN stack")
		}
		delete(config, "interface-name")
		delete(config, "routing-mark")
		config["find-process-mode"] = "off"
		config["tun"] = map[string]any{
			"enable": VPNTun, "stack": stack, "file-descriptor": 3, "mtu": 9000,
			"inet4-address": []string{"172.19.0.1/30"}, "inet6-address": []string{"fdfe:dcba:9876::1/126"},
			"auto-route": false, "auto-redirect": false, "auto-detect-interface": false,
			"dns-hijack": []string{"any:53", "tcp://any:53"},
		}
		tun := config["tun"].(map[string]any)
		if !VPNDNSHijackAll {
			tun["dns-hijack"] = []string{VPNResolver, "tcp://" + VPNResolver}
		}
		if !VPNIPv6 {
			delete(tun, "inet6-address")
		}
		dns, err := mapping(config, "dns")
		if err != nil {
			return nil, err
		}
		if !boolean(dns["enable"]) || emptyList(dns["nameserver"]) {
			return nil, fmt.Errorf("VPN needs enabled DNS and nameservers; enable compatibility defaults or supply DNS")
		}
		// VPN mode cannot open privileged/transparent listeners; the VpnService owns routing.
		for _, key := range []string{"port", "socks-port", "mixed-port"} {
			if privileged(config[key]) {
				config[key] = 0
			}
		}
		config["redir-port"], config["tproxy-port"] = 0, 0
		// An unprivileged core cannot bind the controller below 1024 either.
		if address, ok := config["external-controller"].(string); ok {
			if host, port, err := net.SplitHostPort(strings.TrimSpace(address)); err == nil && privileged(port) {
				config["external-controller"] = net.JoinHostPort(host, "9090")
			}
		}
		if address, ok := config["external-controller-tls"].(string); ok {
			if _, port, err := net.SplitHostPort(strings.TrimSpace(address)); err == nil && privileged(port) {
				delete(config, "external-controller-tls")
			}
		}
		if listen, ok := dns["listen"].(string); ok {
			if _, port, err := net.SplitHostPort(listen); err == nil && privileged(port) {
				delete(dns, "listen")
			}
		}
		if listeners, ok := config["listeners"].([]any); ok {
			filtered := make([]any, 0, len(listeners))
			for _, listener := range listeners {
				entry, ok := listener.(map[string]any)
				if !ok {
					return nil, fmt.Errorf("listener must be a mapping")
				}
				kind, _ := entry["type"].(string)
				if kind != "tun" && kind != "redir" && kind != "tproxy" && !privileged(entry["port"]) {
					filtered = append(filtered, entry)
				}
			}
			config["listeners"] = filtered
		}
	}
	if merged, ok := mergeNode(document.Content[0], original, config); ok {
		document.Content[0] = merged
		return yaml.Marshal(&document)
	}
	// Anchors in edited subtrees cannot be merged safely; fall back to a plain re-encode.
	return yaml.Marshal(config)
}

func nonEmpty(value any) bool {
	text, _ := value.(string)
	return strings.TrimSpace(text) != ""
}

// portInUse reports whether a top-level or listener port already takes the given port.
func portInUse(config map[string]any, port int) bool {
	same := func(value any) bool {
		number, err := strconv.Atoi(fmt.Sprint(value))
		return err == nil && number == port
	}
	for _, key := range []string{"port", "socks-port", "mixed-port", "redir-port", "tproxy-port"} {
		if same(config[key]) {
			return true
		}
	}
	listeners, _ := config["listeners"].([]any)
	for _, listener := range listeners {
		if entry, ok := listener.(map[string]any); ok && same(entry["port"]) {
			return true
		}
	}
	return false
}

// mergeNode returns node updated from oldValue (node's decoded form) to newValue, reusing every
// unchanged subtree verbatim. It reports false when an edit would drop or replace an anchor.
func mergeNode(node *yaml.Node, oldValue, newValue any) (*yaml.Node, bool) {
	if reflect.DeepEqual(oldValue, newValue) {
		return node, true
	}
	oldMap, oldIsMap := oldValue.(map[string]any)
	newMap, newIsMap := newValue.(map[string]any)
	if node.Kind == yaml.MappingNode && oldIsMap && newIsMap && !hasMergeKey(node) {
		result := *node
		result.Content = nil
		seen := map[string]bool{}
		for i := 0; i+1 < len(node.Content); i += 2 {
			key, value := node.Content[i], node.Content[i+1]
			var name string
			if err := key.Decode(&name); err != nil {
				return nil, false
			}
			seen[name] = true
			updated, exists := newMap[name]
			if !exists {
				if hasAnchor(key) || hasAnchor(value) {
					return nil, false
				}
				continue
			}
			merged, ok := mergeNode(value, oldMap[name], updated)
			if !ok {
				return nil, false
			}
			result.Content = append(result.Content, key, merged)
		}
		var added []string
		for name := range newMap {
			if !seen[name] {
				added = append(added, name)
			}
		}
		sort.Strings(added)
		for _, name := range added {
			key, keyOK := encodeValue(name)
			value, valueOK := encodeValue(newMap[name])
			if !keyOK || !valueOK {
				return nil, false
			}
			result.Content = append(result.Content, key, value)
		}
		return &result, true
	}
	oldList, oldIsList := oldValue.([]any)
	newList, newIsList := newValue.([]any)
	if node.Kind == yaml.SequenceNode && oldIsList && newIsList && len(oldList) == len(node.Content) {
		// Kept entries (e.g. filtered listeners) reuse their nodes in order.
		result := *node
		result.Content = nil
		next := 0
		for _, entry := range newList {
			match := -1
			for i := next; i < len(oldList); i++ {
				if reflect.DeepEqual(oldList[i], entry) {
					match = i
					break
				}
			}
			if match < 0 {
				value, ok := encodeValue(entry)
				if !ok {
					return nil, false
				}
				result.Content = append(result.Content, value)
				continue
			}
			for _, dropped := range node.Content[next:match] {
				if hasAnchor(dropped) {
					return nil, false
				}
			}
			result.Content = append(result.Content, node.Content[match])
			next = match + 1
		}
		for _, dropped := range node.Content[next:] {
			if hasAnchor(dropped) {
				return nil, false
			}
		}
		return &result, true
	}
	if hasAnchor(node) {
		return nil, false
	}
	return encodeValue(newValue)
}

func encodeValue(value any) (*yaml.Node, bool) {
	var node yaml.Node
	if err := node.Encode(value); err != nil {
		return nil, false
	}
	return &node, true
}

func hasMergeKey(node *yaml.Node) bool {
	for i := 0; i+1 < len(node.Content); i += 2 {
		if node.Content[i].Kind == yaml.ScalarNode && node.Content[i].Tag == "!!merge" {
			return true
		}
	}
	return false
}

func hasAnchor(node *yaml.Node) bool {
	if node == nil {
		return false
	}
	if node.Anchor != "" {
		return true
	}
	if node.Kind == yaml.AliasNode {
		return false
	}
	for _, child := range node.Content {
		if hasAnchor(child) {
			return true
		}
	}
	return false
}

func privileged(value any) bool {
	port, err := strconv.Atoi(fmt.Sprint(value))
	return err == nil && port > 0 && port < 1024
}

func routingDefaults(config map[string]any) error {
	if value, exists := config["proxy-groups"]; exists && value != nil {
		if _, valid := value.([]any); !valid {
			return fmt.Errorf("proxy-groups must be a list")
		}
	}
	groups, _ := config["proxy-groups"].([]any)
	target := ""
	for _, group := range groups {
		if entry, ok := group.(map[string]any); ok {
			if name, ok := entry["name"].(string); ok && name != "" {
				target = name
				break
			}
		}
	}
	if len(groups) == 0 {
		var names []string
		used := map[string]bool{}
		if nodes, ok := config["proxies"].([]any); ok {
			for _, node := range nodes {
				if entry, ok := node.(map[string]any); ok {
					if name, ok := entry["name"].(string); ok && name != "" {
						names = append(names, name)
						used[name] = true
					}
				}
			}
		}
		var providers []string
		if entries, ok := config["proxy-providers"].(map[string]any); ok {
			for name := range entries {
				providers = append(providers, name)
			}
		}
		sort.Strings(providers)
		if len(names)+len(providers) == 0 {
			if !emptyList(config["rules"]) || strings.EqualFold(strings.TrimSpace(fmt.Sprint(config["mode"])), "direct") {
				return nil // Valid DNS/firewall/direct-only profiles need no invented proxy group.
			}
			return fmt.Errorf("profile contains no proxies or proxy providers")
		}
		target = "Proxy"
		for used[target] {
			target += "_"
		}
		group := map[string]any{"name": target, "type": "select"}
		if len(names) > 0 {
			group["proxies"] = names
		}
		if len(providers) > 0 {
			group["use"] = providers
		}
		config["proxy-groups"] = []any{group}
	}
	if emptyList(config["rules"]) && target != "" {
		config["rules"] = []string{"MATCH," + target}
	}
	return nil
}

func PrepareFile(input, output string, vpn, defaults bool, stack string, geox map[string]string) error {
	source, _ := filepath.Abs(input)
	target, _ := filepath.Abs(output)
	if source == target || output == "" {
		return fmt.Errorf("runtime output must differ from the source profile")
	}
	file, err := os.Open(input)
	if err != nil {
		return err
	}
	data, err := io.ReadAll(io.LimitReader(file, 32*1024*1024+1))
	file.Close()
	if err != nil {
		return err
	}
	data, err = PrepareGeoX(data, vpn, defaults, stack, geox)
	if err != nil {
		return err
	}
	staged, err := os.CreateTemp(filepath.Dir(output), ".mihomod-profile-*")
	if err != nil {
		return err
	}
	defer os.Remove(staged.Name())
	if _, err = staged.Write(data); err == nil {
		err = staged.Sync()
	}
	if closeErr := staged.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(staged.Name(), output)
}
