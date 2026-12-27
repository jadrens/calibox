// Host unit tests for caliboxd pure parsing, SELinux MCS, Netlink priority, and socket helpers.
#define main caliboxd_daemon_entry
#include "../../daemon/src/main.cpp"
#undef main

#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <string>

namespace {

std::string write_temp_yaml(const std::string& content) {
    char tmpl[] = "/tmp/caliboxd-unit-XXXXXX";
    const int fd = mkstemp(tmpl);
    assert(fd >= 0);
    const bool ok = write_all(fd, content);
    assert(ok);
    close(fd);
    return std::string(tmpl);
}

void test_trim_and_intervals() {
    assert(trim("  \thello world\r\n ") == "hello world");
    assert(trim("   \r\n\t ") == "");

    const Json cfg = {
        {"valid", 2500},
        {"too_small", 50},
        {"too_large", 90000},
        {"wrong_type", "1500"},
    };
    assert(read_interval(cfg, "valid", 1000) == 2500);
    assert(read_interval(cfg, "too_small", 1000) == 1000);
    assert(read_interval(cfg, "too_large", 1000) == 1000);
    assert(read_interval(cfg, "wrong_type", 1000) == 1000);
    assert(read_interval(cfg, "missing", 1000) == 1000);
    assert(read_interval(cfg, "too_small", 2000, 500, 60000) == 2000);
}

void test_controller_port_and_dashboard_yaml() {
    assert(parse_controller_port("127.0.0.1:19090", 9090) == 19090);
    assert(parse_controller_port("[::1]:19095", 9090) == 19095);
    assert(parse_controller_port("0.0.0.0:0", 9090) == 9090);
    assert(parse_controller_port("0.0.0.0:70000", 9090) == 9090);
    assert(parse_controller_port("127.0.0.1:notaport", 9090) == 9090);
    assert(parse_controller_port("no-colon", 9090) == 9090);

    // 1. Native calibox `api` block overrides legacy top-level `external-controller` & `secret`
    {
        const std::string path = write_temp_yaml(
            "external-controller: 127.0.0.1:9090\n"
            "secret: legacy-secret\n"
            "api:\n"
            "  enable: true\n"
            "  listen: '[::1]:19191'\n"
            "  secret: native-secret\n");
        const DashboardConfig d = load_dashboard_config(path);
        unlink(path.c_str());
        assert(d.port == 19191);
        assert(d.secret == "native-secret");
    }

    // 2. `api.enable: true` without `listen` defaults to port 19090
    {
        const std::string path = write_temp_yaml("api:\n  enable: true\n  secret: s1\n");
        const DashboardConfig d = load_dashboard_config(path);
        unlink(path.c_str());
        assert(d.port == 19090);
        assert(d.secret == "s1");
    }

    // 3. `api.enable: false` disables controller even when legacy fields are present
    {
        const std::string path = write_temp_yaml(
            "external-controller: 127.0.0.1:9090\n"
            "secret: legacy\n"
            "api:\n"
            "  enable: false\n"
            "  listen: 127.0.0.1:19090\n");
        const DashboardConfig d = load_dashboard_config(path);
        unlink(path.c_str());
        assert(d.port == 0);
        assert(d.secret.empty());
    }

    // 4. Legacy Mihomo/Clash top-level fallback
    {
        const std::string path = write_temp_yaml(
            "external-controller: 0.0.0.0:9099\n"
            "secret: clash-key\n");
        const DashboardConfig d = load_dashboard_config(path);
        unlink(path.c_str());
        assert(d.port == 9099);
        assert(d.secret == "clash-key");
    }

    // 5. Non-map or malformed YAML returns safe defaults without throwing
    {
        const std::string path = write_temp_yaml("- list_item_1\n- list_item_2\n");
        const DashboardConfig d = load_dashboard_config(path);
        unlink(path.c_str());
        assert(d.port == 9090);
        assert(d.secret.empty());
    }
}

void test_selinux_mcs_netlink_priorities_and_abstract_socket() {
    const char with_mcs[] = "u:object_r:app_data_file:s0:c112,c256";
    const char without_mcs[] = "u:object_r:system_data_file:s0";
    assert(has_mcs_categories(with_mcs, sizeof(with_mcs)));
    assert(has_mcs_categories(with_mcs, sizeof(with_mcs) - 1));
    assert(!has_mcs_categories(without_mcs, sizeof(without_mcs)));
    assert(!has_mcs_categories("", 0));
    assert(!has_mcs_categories(nullptr, -1));

    for (uint32_t p : {8795u, 8796u, 8797u, 8798u, 8800u, 8801u}) {
        assert(is_calibox_rule_priority(p));
    }
    for (uint32_t p : {0u, 100u, 8794u, 8799u, 8802u, 32766u}) {
        assert(!is_calibox_rule_priority(p));
    }

    AbstractSocketAddress addr(kControlSocketName);
    assert(addr.address.sun_family == AF_UNIX);
    assert(addr.address.sun_path[0] == '\0');
    assert(std::string(addr.address.sun_path + 1, sizeof(kControlSocketName) - 1) ==
           "caliboxd-control-v1");
}

void test_parse_profile_options() {
    {
        const PreparedProfileOptions def = parse_profile_options(Json());
        assert(def.defaults);
        assert(def.root_tun);
        assert(def.vpn_ipv6);
        assert(def.vpn_dns_hijack);
        assert(!def.persist_runtime_config.has_value());
        assert(def.root_stack.empty());
        assert(def.geox_json.empty());
        assert(def.stats_json.empty());
    }
    {
        const Json custom = {
            {"defaults", false},
            {"root-tun", false},
            {"vpn-ipv6", false},
            {"vpn-dns-hijack", false},
            {"persist-runtime-config", false},
            {"root-stack", "gvisor"},
            {"geox-url", {{"geoip", "https://example.invalid/geoip.dat"}}},
            {"stats-persist", true},
            {"stats-users", true},
            {"stats-connections", false},
            {"stats-apps", true},
            {"stats-history", true},
        };
        const PreparedProfileOptions parsed = parse_profile_options(custom);
        assert(!parsed.defaults);
        assert(!parsed.root_tun);
        assert(!parsed.vpn_ipv6);
        assert(!parsed.vpn_dns_hijack);
        assert(parsed.persist_runtime_config.has_value() && !*parsed.persist_runtime_config);
        assert(parsed.root_stack == "gvisor");
        const Json geox = Json::parse(parsed.geox_json);
        assert(geox["geoip"] == "https://example.invalid/geoip.dat");
        const Json stats = Json::parse(parsed.stats_json);
        assert(stats["persist"] == true);
        assert(stats["users"] == true);
        assert(stats["connections"] == false);
        assert(stats["apps"] == true);
        assert(stats["history"] == true);
    }
    {
        const PreparedProfileOptions enabled = parse_profile_options(Json{{"persist-runtime-config", true}});
        assert(enabled.persist_runtime_config.has_value() && *enabled.persist_runtime_config);
        const PreparedProfileOptions wrong_type = parse_profile_options(Json{{"persist-runtime-config", "1"}});
        assert(!wrong_type.persist_runtime_config.has_value());
    }
}

}  // namespace

int main() {
    test_trim_and_intervals();
    test_controller_port_and_dashboard_yaml();
    test_selinux_mcs_netlink_priorities_and_abstract_socket();
    test_parse_profile_options();
    std::puts("  caliboxd C++17 unit tests passed");
    return 0;
}
