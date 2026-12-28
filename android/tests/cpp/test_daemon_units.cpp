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

    assert(std::string(kControlSocketPath) == "/data/adb/calibox/run/control.sock");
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

void test_event_loop_timeouts_and_inotify() {
    const auto now = Clock::now();
    // Steady-state event-driven loop sleeps until next maintenance deadline (> 200 ms), never 200 ms polling.
    const int steady_ms = compute_poll_timeout_ms(
            now, true, true,
            now,
            now + std::chrono::milliseconds(30000),
            now + std::chrono::milliseconds(60000),
            true);
    assert(steady_ms == 30000);

    // When core is down and enabled, core restart backoff deadline takes priority immediately.
    const int restart_ms = compute_poll_timeout_ms(
            now, false, true,
            now + std::chrono::milliseconds(1000),
            now + std::chrono::milliseconds(30000),
            now + std::chrono::milliseconds(60000),
            true);
    assert(restart_ms == 1000);

    // When disabled, next_core_start is ignored so daemon stays asleep until maintenance deadline.
    const int disabled_ms = compute_poll_timeout_ms(
            now, false, false,
            now,
            now + std::chrono::milliseconds(30000),
            now + std::chrono::milliseconds(60000),
            true);
    assert(disabled_ms == 30000);

    // Fallback mode caps timeout to 200 ms when signalfd/inotify is unavailable.
    const int fallback_ms = compute_poll_timeout_ms(
            now, true, true,
            now,
            now + std::chrono::milliseconds(30000),
            now + std::chrono::milliseconds(60000),
            false);
    assert(fallback_ms == kFallbackPollMs);

    // Watchdog keeps fast initial retry before app config is written, then relaxes to >= 30s.
    assert(service_check_interval_ms(1000, false) == 1000);
    assert(service_check_interval_ms(1000, true) == kServiceWatchdogMinMs);
    assert(service_check_interval_ms(45000, true) == 45000);
    assert(kLogRotateIntervalMs >= 30000);

    // inotify wakes poll() immediately when .enabled is created or removed in the watched directory.
    char dir_tmpl[] = "/tmp/caliboxd-inotify-XXXXXX";
    char* dir = mkdtemp(dir_tmpl);
    assert(dir != nullptr);
    const int ifd = open_enabled_inotify(dir);
    assert(ifd >= 0);
    const std::string flag = std::string(dir) + "/.enabled";
    const int ffd = open(flag.c_str(), O_CREAT | O_WRONLY | O_CLOEXEC, 0600);
    assert(ffd >= 0);
    close(ffd);
    pollfd pfd{};
    pfd.fd = ifd;
    pfd.events = POLLIN;
    assert(poll(&pfd, 1, 1000) == 1 && (pfd.revents & POLLIN) != 0);
    drain_inotify(ifd);
    assert(unlink(flag.c_str()) == 0);
    pfd.revents = 0;
    assert(poll(&pfd, 1, 1000) == 1 && (pfd.revents & POLLIN) != 0);
    drain_inotify(ifd);
    close(ifd);
    rmdir(dir);
}

void write_file(const std::string& path, const std::string& content) {
    std::ofstream out(path, std::ios::trunc);
    assert(static_cast<bool>(out));
    out << content;
    out.flush();
    assert(static_cast<bool>(out));
}

void test_prepare_profile_stamp_cache() {
    char dir_tmpl[] = "/tmp/caliboxd-prepstamp-XXXXXX";
    char* dir = mkdtemp(dir_tmpl);
    assert(dir != nullptr);
    const std::string root(dir);
    const std::string workdir = root + "/work";
    assert(mkdir(workdir.c_str(), 0700) == 0);

    const std::string profile = root + "/profile.yaml";
    const std::string runtime = root + "/profile.yaml.runtime.yaml";
    const std::string override_path = root + "/profile-override.yaml";
    const std::string options_path = root + "/profile-options.json";
    const std::string helper = root + "/profile-helper";
    const std::string binary = root + "/calibox-core";
    const std::string geoip = workdir + "/GeoIP.dat";
    const std::string stamp_file = root + "/profile_prepare.stamp";

    write_file(profile, "port: 7890\n");
    write_file(runtime, "port: 7890\n");
    write_file(options_path, "{}");
    write_file(helper, "helper-v1");
    write_file(binary, "core-v1");
    write_file(geoip, "geoip-v1");

    const std::string stamp1 = build_prepare_profile_stamp(
            profile, override_path, options_path, helper, binary, workdir);
    assert(!prepare_profile_cache_hit(stamp_file, runtime, stamp1));

    assert(write_prepare_profile_stamp(stamp_file, runtime, stamp1));
    assert(prepare_profile_cache_hit(stamp_file, runtime, stamp1));

    // Missing or empty runtime file must invalidate cache hit even when stamp matches.
    write_file(runtime, "");
    assert(!prepare_profile_cache_hit(stamp_file, runtime, stamp1));
    // The app writes the same file for VPN mode.
    write_file(runtime, "port: 7890\ntun: {enable: true}\n");
    assert(!prepare_profile_cache_hit(stamp_file, runtime, stamp1));
    assert(write_prepare_profile_stamp(stamp_file, runtime, stamp1));
    assert(prepare_profile_cache_hit(stamp_file, runtime, stamp1));

    // Changing profile content (e.g. broken config) changes stamp -> cache miss.
    write_file(profile, "port: broken_config_longer\n");
    const std::string stamp_bad = build_prepare_profile_stamp(
            profile, override_path, options_path, helper, binary, workdir);
    assert(stamp_bad != stamp1);
    assert(!prepare_profile_cache_hit(stamp_file, runtime, stamp_bad));

    // Updating GEO data invalidates stamp.
    write_file(geoip, "geoip-v2-updated-payload");
    const std::string stamp_geo = build_prepare_profile_stamp(
            profile, override_path, options_path, helper, binary, workdir);
    assert(stamp_geo != stamp_bad);

    // Updating kernel binary invalidates stamp.
    write_file(binary, "core-v2-upgraded");
    const std::string stamp_bin = build_prepare_profile_stamp(
            profile, override_path, options_path, helper, binary, workdir);
    assert(stamp_bin != stamp_geo);

    unlink(stamp_file.c_str());
    unlink(geoip.c_str());
    unlink(binary.c_str());
    unlink(helper.c_str());
    unlink(options_path.c_str());
    unlink(runtime.c_str());
    unlink(profile.c_str());
    rmdir(workdir.c_str());
    rmdir(dir);
}

void test_geo_download_parsing_and_daemon_status() {
    const auto dl0 = parse_geo_download_line(
        "2026-12-28T00:00:00Z  INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=0 total=0\n");
    assert(dl0.has_value());
    assert(dl0->file == "geosite.dat");
    assert(dl0->received == 0);
    assert(dl0->total == 0);

    const auto dl1 = parse_geo_download_line(
        "2026-12-28T00:00:02Z INFO calibox::upgrade: downloading a missing database file=\"geoip.dat\" received=5242880 total=12582912\r\n");
    assert(dl1.has_value());
    assert(dl1->file == "geoip.dat");
    assert(dl1->received == 5242880ULL);
    assert(dl1->total == 12582912ULL);

    assert(!parse_geo_download_line("INFO calibox::upgrade: database installed file=\"geosite.dat\"").has_value());
    assert(!parse_geo_download_line("downloading a missing database received=10 total=20").has_value());

    const auto inst = parse_geo_installed_line(
        "2026-12-28T00:00:04Z INFO calibox::upgrade: database installed file=\"geosite.dat\"\n");
    assert(inst.has_value() && *inst == "geosite.dat");
    assert(!parse_geo_installed_line("unrelated log line").has_value());

    // Stream chunk ingestion across partial lines and status JSON serialization
    Daemon d;
    std::string partial;
    bool saw = false;
    d.preparing = true;
    d.ingest_geo_log_chunk(
        partial,
        "2026-12-28T00:00:01Z INFO calibox::upgrade: downloading a missing database file=\"geosite.dat\" received=1024",
        &saw);
    assert(!saw && !d.geo_download.has_value());

    d.ingest_geo_log_chunk(partial, " total=4096\n", &saw);
    assert(saw && d.geo_download.has_value());
    assert(d.geo_download->file == "geosite.dat");
    assert(d.geo_download->received == 1024);
    assert(d.geo_download->total == 4096);

    const Json st1 = Json::parse(d.status());
    assert(st1["running"] == true);
    assert(st1["core_running"] == false);
    assert(st1["preparing"] == true);
    assert(st1["geo_download"]["file"] == "geosite.dat");
    assert(st1["geo_download"]["received"] == 1024);
    assert(st1["geo_download"]["total"] == 4096);

    // Completion line clears geo_download
    d.ingest_geo_log_chunk(
        partial,
        "2026-12-28T00:00:02Z INFO calibox::upgrade: database installed file=\"geosite.dat\"\n");
    assert(!d.geo_download.has_value());
    d.preparing = false;
    const Json st2 = Json::parse(d.status());
    assert(st2["preparing"] == false);
    assert(!st2.contains("geo_download"));

    // Runtime core log tail scanning picks up post-fork geo downloads
    const std::string log_path = write_temp_yaml("initial boot line\n");
    struct stat lst {};
    assert(stat(log_path.c_str(), &lst) == 0);
    d.core_pid = 12345;
    d.core_log_scan_offset = lst.st_size;
    d.core_spawned_at = Clock::now();
    {
        std::ofstream out(log_path, std::ios::app);
        out << "2026-12-28T00:00:03Z INFO calibox::upgrade: downloading a missing database file=\"ASN.mmdb\" received=2048 total=8192\n";
    }
    d.refresh_core_startup_geo(log_path.c_str());
    assert(d.geo_download.has_value() && d.geo_download->file == "ASN.mmdb");
    {
        std::ofstream out(log_path, std::ios::app);
        out << "2026-12-28T00:00:04Z INFO calibox::upgrade: database installed file=\"ASN.mmdb\"\n";
    }
    d.refresh_core_startup_geo(log_path.c_str());
    assert(!d.geo_download.has_value());
    unlink(log_path.c_str());
}

}  // namespace

int main() {
    {
        const int fd = open_signal_fd();
        assert(fd >= 0);
        assert(!stop_requested());
        assert(raise(SIGTERM) == 0);
        assert(stop_requested());
        drain_signal_fd(fd);
        stopping = 0;
        assert(!stop_requested());
        close(fd);
        unblock_daemon_signals();
    }

    test_trim_and_intervals();
    test_controller_port_and_dashboard_yaml();
    test_selinux_mcs_netlink_priorities_and_abstract_socket();
    test_parse_profile_options();
    test_event_loop_timeouts_and_inotify();
    test_prepare_profile_stamp_cache();
    test_geo_download_parsing_and_daemon_status();
    std::puts("  caliboxd C++17 unit tests passed");
    return 0;
}
