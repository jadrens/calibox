package main

import (
	"fmt"
	"os"

	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/mihomodbridge"
)

// Installed as zzzz_mihomod.go in an isolated copy of the selected core source.
// The ordinary -v flag also makes capability/preparation calls safe on an older core.
func init() {
	if config := os.Getenv("MIHOMOD_SYNC_SELECTIONS"); config != "" {
		if err := mihomodbridge.SyncSelections(config, os.Getenv("MIHOMOD_VPN_CACHE"),
			os.Getenv("MIHOMOD_SYNC_TO_VPN") == "1"); err != nil {
			fmt.Fprintln(os.Stderr, err)
			os.Exit(1)
		}
		fmt.Println("mihomod-selections-ok")
		os.Exit(0)
	}
	if os.Getenv("MIHOMOD_CAPABILITIES") == "1" {
		fmt.Println("mihomod-bridge-v1: protect,profile-defaults,geox")
		os.Exit(0)
	}
	if input := os.Getenv("MIHOMOD_PREPARE_INPUT"); input != "" {
		mihomodbridge.VPNDNSHijackAll = os.Getenv("MIHOMOD_PREPARE_DNS_HIJACK") != "0"
		mihomodbridge.VPNIPv6 = os.Getenv("MIHOMOD_PREPARE_IPV6") != "0"
		mihomodbridge.VPNTun = os.Getenv("MIHOMOD_PREPARE_TUN") != "0"
		geox, err := mihomodbridge.ParseGeoX(os.Getenv("MIHOMOD_PREPARE_GEOX"))
		if path := os.Getenv("MIHOMOD_PREPARE_OVERRIDE"); err == nil && path != "" {
			mihomodbridge.Override, err = os.ReadFile(path)
		}
		if err == nil {
			err = mihomodbridge.PrepareFile(input, os.Getenv("MIHOMOD_PREPARE_OUTPUT"),
				os.Getenv("MIHOMOD_PREPARE_MODE") == "vpn",
				os.Getenv("MIHOMOD_PREPARE_DEFAULTS") == "1", os.Getenv("MIHOMOD_PREPARE_STACK"), geox)
		}
		if err != nil {
			fmt.Fprintln(os.Stderr, "Profile adaptation failed:", err)
			os.Exit(1)
		}
		os.Exit(0)
	}
	if socket := os.Getenv("MIHOMOD_PROTECT_SOCKET"); socket != "" {
		dialer.DefaultSocketHook = mihomodbridge.SocketHook(socket)
	}
	if socket := os.Getenv("MIHOMOD_TUN_SOCKET"); socket != "" {
		if err := mihomodbridge.ServeTun(socket); err != nil {
			fmt.Fprintln(os.Stderr, "TUN handover unavailable:", err)
		}
	}
}
