#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/fib_rules.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/file.h>
#include <sys/inotify.h>
#include <sys/prctl.h>
#include <sys/signalfd.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <sys/xattr.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <charconv>
#include <chrono>
#include <cstddef>
#include <fstream>
#include <iostream>
#include <limits>
#include <optional>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#include <nlohmann/json.hpp>
#include <yaml-cpp/yaml.h>

namespace {
using Clock = std::chrono::steady_clock;
using Json = nlohmann::json;

constexpr const char* kDeploymentDirectory = "/data/adb/calibox";
constexpr const char* kEnabledFile = "/data/adb/calibox/.enabled";
constexpr const char* kConfigFile = "/data/adb/calibox/config.json";
constexpr const char* kProfileOptions = "/data/user_de/0/dev.calibox.tsu/files/profile-options.json";
constexpr const char* kProfileOverride = "/data/user_de/0/dev.calibox.tsu/files/profile-override.yaml";
// The kernel's stdout/stderr; it holds what the core prints at its own log-level.
constexpr const char* kLogFile = "/data/adb/calibox/calibox.log";
constexpr const char* kLogBackup = "/data/adb/calibox/calibox.log.1";
constexpr off_t kLogLimit = 2 * 1024 * 1024;
// Rotated files kept next to calibox.log, so the app can show older history.
constexpr int kLogBackups = 5;
constexpr int kLogRotateIntervalMs = 60000;
constexpr int kServiceWatchdogMinMs = 30000;
constexpr int kFallbackPollMs = 200;
constexpr const char* kCgroupRoot = "/sys/fs/cgroup";
constexpr const char* kCgroupDirectory = "/sys/fs/cgroup/caliboxd";
constexpr const char* kCgroupProcesses = "/sys/fs/cgroup/caliboxd/cgroup.procs";
constexpr const char* kDaemonRunDir = "/data/adb/calibox/run";
constexpr const char* kControlSocketPath = "/data/adb/calibox/run/control.sock";
constexpr const char* kControlLockPath = "/data/adb/calibox/run/control.lock";
constexpr const char* kProfilePrepareStamp = "/data/adb/calibox/run/profile_prepare.stamp";
constexpr char kServiceAliveSocket[] = "dev.calibox.tsu.7f3c91.alive";
constexpr const char* kPanelFile = "/data/user/0/dev.calibox.tsu/files/panel.json";
constexpr const char* kAppData = "/data/user/0/dev.calibox.tsu";
constexpr const char* kServiceComponent = "dev.calibox.tsu/dev.calibox.android.StatusService";
// StatusService runs in its own process so stopping it leaves the app UI alone.
constexpr const char* kServiceProcess = "dev.calibox.tsu:service";

volatile sig_atomic_t stopping = 0;

void on_signal(int) { stopping = 1; }

void unblock_daemon_signals() {
    sigset_t empty;
    sigemptyset(&empty);
    sigprocmask(SIG_SETMASK, &empty, nullptr);
}

int service_check_interval_ms(int watchdog_ms, bool app_config_written) {
    if (!app_config_written) return watchdog_ms;
    return std::max(watchdog_ms, kServiceWatchdogMinMs);
}

int compute_poll_timeout_ms(Clock::time_point now, bool core_running, bool enabled,
                            Clock::time_point next_core_start,
                            Clock::time_point next_app_check,
                            Clock::time_point next_log_rotate,
                            bool event_driven) {
    Clock::time_point earliest = std::min(next_app_check, next_log_rotate);
    if (!core_running && enabled && next_core_start < earliest) {
        earliest = next_core_start;
    }
    const auto remaining_us =
            std::chrono::duration_cast<std::chrono::microseconds>(earliest - now).count();
    const int timeout_ms = remaining_us <= 0
            ? 0
            : static_cast<int>(std::min<long long>(
                      (remaining_us + 999) / 1000, std::numeric_limits<int>::max()));
    if (!event_driven && timeout_ms > kFallbackPollMs) {
        return kFallbackPollMs;
    }
    return timeout_ms;
}

int open_signal_fd() {
    sigset_t mask;
    sigemptyset(&mask);
    sigaddset(&mask, SIGCHLD);
    sigaddset(&mask, SIGTERM);
    sigaddset(&mask, SIGINT);
    sigset_t prev;
    if (sigprocmask(SIG_BLOCK, &mask, &prev) != 0) return -1;
    const int fd = signalfd(-1, &mask, SFD_NONBLOCK | SFD_CLOEXEC);
    if (fd < 0) {
        sigprocmask(SIG_SETMASK, &prev, nullptr);
        return -1;
    }
    return fd;
}

// Blocked signals reach the signalfd only in the main loop, so long waits look for them here.
bool stop_requested() {
    sigset_t pending;
    if (sigpending(&pending) == 0 &&
        (sigismember(&pending, SIGTERM) == 1 || sigismember(&pending, SIGINT) == 1)) {
        stopping = 1;
    }
    return stopping != 0;
}

void drain_signal_fd(int fd) {
    signalfd_siginfo info{};
    while (true) {
        const ssize_t n = read(fd, &info, sizeof(info));
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n != static_cast<ssize_t>(sizeof(info))) break;
        if (info.ssi_signo == SIGTERM || info.ssi_signo == SIGINT) {
            stopping = 1;
        }
    }
}

int open_enabled_inotify(const char* dir_path = kDeploymentDirectory) {
    const int fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    if (fd < 0) return -1;
    const uint32_t mask = IN_DELETE | IN_MOVED_FROM | IN_CREATE | IN_MOVED_TO |
                          IN_DELETE_SELF | IN_MOVE_SELF;
    if (inotify_add_watch(fd, dir_path, mask) < 0) {
        close(fd);
        return -1;
    }
    return fd;
}

void drain_inotify(int fd) {
    alignas(inotify_event) char buf[4096];
    while (true) {
        const ssize_t n = read(fd, buf, sizeof(buf));
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
    }
}

std::string trim(std::string value) {
    const auto first = value.find_first_not_of(" \t\r\n");
    if (first == std::string::npos) return {};
    const auto last = value.find_last_not_of(" \t\r\n");
    return value.substr(first, last - first + 1);
}

struct Config {
    std::string workdir = std::string(kDeploymentDirectory) + "/work-dir";
    std::string binary = std::string(kDeploymentDirectory) + "/work-dir/calibox-core";
    std::string profile_helper = std::string(kDeploymentDirectory) + "/profile-helper";
    // Shared with the app's VPN mode; device-protected storage, so readable before first unlock.
    std::string profile = "/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml";
    std::string dashboard_url = "https://cdash.koi.ci";
    int watchdog_ms = 1000;
    int core_restart_ms = 1000;
    int app_start_grace_ms = 3000;
    int notification_refresh_ms = 2000;
};

struct DashboardConfig {
    std::string secret;
    int port = 9090;
};

void read_string(const Json& settings, const char* key, std::string& value) {
    const auto field = settings.find(key);
    if (field == settings.end() || !field->is_string()) return;
    const auto& candidate = field->get_ref<const std::string&>();
    if (!candidate.empty()) value = candidate;
}

int read_interval(const Json& settings, const char* key, int fallback,
                  int minimum = 200, int maximum = 60000) {
    const auto field = settings.find(key);
    if (field == settings.end() || !field->is_number_integer()) return fallback;
    const auto value = field->get<long long>();
    return value >= minimum && value <= maximum ? static_cast<int>(value) : fallback;
}

Config load_config() {
    Config config;
    std::ifstream input(kConfigFile);
    Json settings = input ? Json::parse(input, nullptr, false) : Json();
    if (!settings.is_object()) {
        std::cerr << "Cannot read daemon configuration: " << kConfigFile
                  << "; using defaults\n";
        settings = Json::object();
    }

    read_string(settings, "workdir", config.workdir);
    read_string(settings, "binary", config.binary);
    read_string(settings, "profile_helper", config.profile_helper);
    read_string(settings, "profile", config.profile);
    read_string(settings, "dashboard_url", config.dashboard_url);
    config.watchdog_ms = read_interval(
            settings, "watchdog_interval_ms", config.watchdog_ms);
    config.core_restart_ms = read_interval(
            settings, "core_restart_delay_ms", config.core_restart_ms);
    config.app_start_grace_ms = read_interval(
            settings, "app_start_grace_ms", config.app_start_grace_ms);
    config.notification_refresh_ms = read_interval(
            settings, "notification_refresh_interval_ms", config.notification_refresh_ms, 500);
    return config;
}

int parse_controller_port(std::string_view address, int fallback) {
    const auto colon = address.rfind(':');
    if (colon == std::string_view::npos) return fallback;
    const auto text = address.substr(colon + 1);
    int port = 0;
    const auto result = std::from_chars(text.data(), text.data() + text.size(), port);
    return result.ec == std::errc{} && result.ptr == text.data() + text.size() &&
                   port >= 1 && port <= 65535
            ? port : fallback;
}

DashboardConfig load_dashboard_config(const std::string& profile_path) {
    DashboardConfig dashboard;
    try {
        const YAML::Node profile = YAML::LoadFile(profile_path);
        if (!profile.IsMap()) {
            std::cerr << "Profile must be a YAML mapping\n";
            return dashboard;
        }
        bool has_api_listen = false;
        bool has_api_secret = false;
        std::string top_secret;
        bool has_top_secret = false;
        std::string top_controller;
        bool has_top_controller = false;

        // Iterate map entries rather than chaining operator[] on const YAML::Node,
        // which throws YAML::InvalidNode on missing keys in yaml-cpp 0.8.
        for (auto it = profile.begin(); it != profile.end(); ++it) {
            const YAML::Node k_node = it->first;
            if (!k_node.IsScalar()) continue;
            const std::string key = k_node.Scalar();
            const YAML::Node val = it->second;
            if (key == "api" && val.IsMap()) {
                bool api_enabled = true;
                std::string listen_str;
                std::string api_secret_str;
                bool found_api_secret = false;
                for (auto ait = val.begin(); ait != val.end(); ++ait) {
                    const YAML::Node ak_node = ait->first;
                    if (!ak_node.IsScalar()) continue;
                    const std::string akey = ak_node.Scalar();
                    const YAML::Node aval = ait->second;
                    if (akey == "enable" && aval.IsScalar() && !aval.IsNull()) {
                        try {
                            api_enabled = aval.as<bool>();
                        } catch (const YAML::Exception&) {
                            api_enabled = true;
                        }
                    } else if (akey == "listen" && aval.IsScalar() && !aval.IsNull()) {
                        listen_str = trim(aval.Scalar());
                    } else if (akey == "secret" && aval.IsScalar() && !aval.IsNull()) {
                        api_secret_str = aval.Scalar();
                        found_api_secret = true;
                    }
                }
                if (api_enabled) {
                    if (!listen_str.empty()) {
                        dashboard.port = parse_controller_port(listen_str, 19090);
                    } else {
                        dashboard.port = 19090;
                    }
                    has_api_listen = true;
                    if (found_api_secret) {
                        dashboard.secret = api_secret_str;
                        has_api_secret = true;
                    }
                } else {
                    has_api_listen = true;
                    has_api_secret = true;
                    dashboard.port = 0;
                    dashboard.secret.clear();
                }
            } else if (key == "secret" && val.IsScalar() && !val.IsNull()) {
                top_secret = val.Scalar();
                has_top_secret = true;
            } else if (key == "external-controller" && val.IsScalar() && !val.IsNull()) {
                top_controller = val.Scalar();
                has_top_controller = true;
            }
        }
        if (!has_api_secret && has_top_secret) {
            dashboard.secret = top_secret;
        }
        if (!has_api_listen && has_top_controller) {
            dashboard.port = parse_controller_port(top_controller, dashboard.port);
        }
    } catch (const YAML::Exception& e) {
        std::cerr << "Cannot read profile: " << profile_path << ": " << e.what() << '\n';
    }
    return dashboard;
}

bool write_all(int fd, std::string_view data) {
    size_t offset = 0;
    while (offset < data.size()) {
        const ssize_t count = write(fd, data.data() + offset, data.size() - offset);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        offset += static_cast<size_t>(count);
    }
    return true;
}

bool send_all(int fd, std::string_view data) {
    size_t offset = 0;
    while (offset < data.size()) {
        const ssize_t count = send(
                fd, data.data() + offset, data.size() - offset, MSG_NOSIGNAL);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        offset += static_cast<size_t>(count);
    }
    return true;
}

struct AbstractSocketAddress {
    sockaddr_un address{};
    socklen_t length;

    template <size_t N>
    explicit AbstractSocketAddress(const char (&name)[N])
        : length(static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + N)) {
        static_assert(N <= sizeof(address.sun_path), "abstract socket name too long");
        address.sun_family = AF_UNIX;
        memcpy(address.sun_path + 1, name, N - 1);
    }
};

int listen_control_socket() {
    if (mkdir(kDaemonRunDir, 0700) != 0 && errno != EEXIST) return -1;
    struct stat dir_st {};
    if (lstat(kDaemonRunDir, &dir_st) != 0 || !S_ISDIR(dir_st.st_mode) ||
        dir_st.st_uid != 0 || (dir_st.st_mode & 0777) != 0700) return -1;
    const int lock_fd = open(kControlLockPath, O_CREAT | O_RDWR | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (lock_fd < 0 || flock(lock_fd, LOCK_EX | LOCK_NB) != 0) {
        if (lock_fd >= 0) close(lock_fd);
        return -1;
    }
    unlink(kControlSocketPath);
    const int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    if (strlen(kControlSocketPath) >= sizeof(addr.sun_path)) {
        close(fd);
        return -1;
    }
    memcpy(addr.sun_path, kControlSocketPath, strlen(kControlSocketPath) + 1);
    const socklen_t len = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + strlen(kControlSocketPath) + 1);
    if (bind(fd, reinterpret_cast<sockaddr*>(&addr), len) != 0 || chmod(kControlSocketPath, 0600) != 0 || listen(fd, 8) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

int connect_control_socket() {
    const int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    if (strlen(kControlSocketPath) >= sizeof(addr.sun_path)) {
        close(fd);
        return -1;
    }
    memcpy(addr.sun_path, kControlSocketPath, strlen(kControlSocketPath) + 1);
    const socklen_t len = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + strlen(kControlSocketPath) + 1);
    if (connect(fd, reinterpret_cast<sockaddr*>(&addr), len) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

bool join_private_cgroup() {
    if (mkdir(kCgroupDirectory, 0755) != 0 && errno != EEXIST) return false;
    struct stat info {};
    if (lstat(kCgroupDirectory, &info) != 0 || !S_ISDIR(info.st_mode)) return false;

    const int fd = open(kCgroupProcesses, O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    const std::string pid = std::to_string(getpid()) + "\n";
    const bool moved = write_all(fd, pid);
    const int close_result = close(fd);
    return moved && close_result == 0;
}

void leave_private_cgroup() {
    const std::string root_processes = std::string(kCgroupRoot) + "/cgroup.procs";
    const int fd = open(root_processes.c_str(), O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd >= 0) {
        const std::string pid = std::to_string(getpid()) + "\n";
        (void)write_all(fd, pid);
        close(fd);
    }
    (void)rmdir(kCgroupDirectory);
}

bool has_mcs_categories(const char* label, ssize_t length) {
    if (length <= 0) return false;
    const size_t n = (label[length - 1] == '\0')
            ? static_cast<size_t>(length - 1)
            : static_cast<size_t>(length);
    return std::string_view(label, n).find(":s0:c") != std::string_view::npos;
}

bool copy_selinux_label(const char* primary_src, const char* fallback_src, const char* dst_path) {
    char label[4096]{};
    ssize_t length = primary_src != nullptr
            ? lgetxattr(primary_src, "security.selinux", label, sizeof(label))
            : -1;
    if (!has_mcs_categories(label, length) && fallback_src != nullptr) {
        char fallback_label[4096];
        const ssize_t fb_len =
                getxattr(fallback_src, "security.selinux", fallback_label, sizeof(fallback_label));
        if (fb_len > 0) {
            memcpy(label, fallback_label, static_cast<size_t>(fb_len));
            length = fb_len;
        }
    }
    if (length <= 0) return true;
    const int dst_fd = open(dst_path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (dst_fd < 0) return false;
    const int rc = fsetxattr(dst_fd, "security.selinux", label, static_cast<size_t>(length), 0);
    close(dst_fd);
    return rc == 0;
}

uid_t app_uid() {
    struct stat info {};
    return lstat(kAppData, &info) == 0 && S_ISDIR(info.st_mode) && info.st_uid >= 10000
            ? info.st_uid : static_cast<uid_t>(-1);
}

bool write_app_config(const Config& config, const DashboardConfig& dashboard) {
    const uid_t uid = app_uid();
    if (uid == static_cast<uid_t>(-1)) return false;

    const std::string files = std::string(kAppData) + "/files";
    if (mkdir(files.c_str(), 0700) != 0 && errno != EEXIST) return false;
    struct stat info {};
    if (lstat(files.c_str(), &info) != 0 || !S_ISDIR(info.st_mode)) return false;
    if (info.st_uid != uid && chown(files.c_str(), uid, uid) != 0) return false;
    (void)copy_selinux_label(kAppData, nullptr, files.c_str());

    const std::string payload = Json{{"base_url", config.dashboard_url},
                                     {"hostname", "127.0.0.1"},
                                     {"port", dashboard.port},
                                     {"secret", dashboard.secret},
                                     {"refresh_interval_ms", config.notification_refresh_ms}}
                                        .dump() + "\n";
    const std::string staged = std::string(kPanelFile) + ".tmp";
    const int fd = open(staged.c_str(),
                        O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;

    bool ok = fchown(fd, uid, uid) == 0 && fchmod(fd, 0600) == 0;
    if (ok) ok = write_all(fd, payload);
    if (ok) ok = fsync(fd) == 0;
    if (close(fd) != 0) ok = false;
    if (ok) (void)copy_selinux_label(files.c_str(), kAppData, staged.c_str());
    if (ok) ok = rename(staged.c_str(), kPanelFile) == 0;
    if (!ok) unlink(staged.c_str());
    return ok;
}

constexpr uint32_t kCaliboxRouteTable = 2026;
constexpr uint32_t kCaliboxRulePriorities[] = {8795, 8796, 8797, 8798, 8800, 8801};

bool is_calibox_rule_priority(uint32_t prio) {
    for (uint32_t candidate : kCaliboxRulePriorities) {
        if (prio == candidate) return true;
    }
    return false;
}

void netlink_send_delete(int fd, uint16_t nlmsg_type, const void* payload, size_t payload_len,
                         uint32_t& seq) {
    std::vector<uint8_t> frame(NLMSG_SPACE(payload_len), 0);
    auto* hdr = reinterpret_cast<nlmsghdr*>(frame.data());
    hdr->nlmsg_len = NLMSG_LENGTH(static_cast<uint32_t>(payload_len));
    hdr->nlmsg_type = nlmsg_type;
    hdr->nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
    hdr->nlmsg_seq = ++seq;
    memcpy(NLMSG_DATA(hdr), payload, payload_len);

    sockaddr_nl kern{};
    kern.nl_family = AF_NETLINK;
    if (sendto(fd, frame.data(), hdr->nlmsg_len, 0,
               reinterpret_cast<const sockaddr*>(&kern), sizeof(kern)) < 0) {
        return;
    }
    uint8_t ack_buf[4096];
    while (true) {
        const ssize_t n = recv(fd, ack_buf, sizeof(ack_buf), 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
        unsigned int rem = static_cast<unsigned int>(n);
        bool done = false;
        for (const auto* msg = reinterpret_cast<const nlmsghdr*>(ack_buf);
             NLMSG_OK(msg, rem);
             msg = NLMSG_NEXT(msg, rem)) {
            if (msg->nlmsg_seq == hdr->nlmsg_seq &&
                (msg->nlmsg_type == NLMSG_ERROR || msg->nlmsg_type == NLMSG_DONE)) {
                done = true;
                break;
            }
        }
        if (done) break;
    }
}

void cleanup_netlink_family(int fd, uint8_t family, uint32_t& seq) {
    sockaddr_nl kern{};
    kern.nl_family = AF_NETLINK;

    // 1. Dump and delete leftover Calibox FIB rules (priorities 8795..8801 or table 2026).
    {
        struct {
            nlmsghdr hdr;
            fib_rule_hdr rule;
        } req{};
        req.hdr.nlmsg_len = NLMSG_LENGTH(sizeof(fib_rule_hdr));
        req.hdr.nlmsg_type = RTM_GETRULE;
        req.hdr.nlmsg_flags = NLM_F_REQUEST | NLM_F_DUMP;
        req.hdr.nlmsg_seq = ++seq;
        req.rule.family = family;

        std::vector<std::vector<uint8_t>> matched_rules;
        if (sendto(fd, &req, req.hdr.nlmsg_len, 0,
                   reinterpret_cast<const sockaddr*>(&kern), sizeof(kern)) >= 0) {
            uint8_t buf[32768];
            bool done = false;
            while (!done) {
                const ssize_t n = recv(fd, buf, sizeof(buf), 0);
                if (n < 0) {
                    if (errno == EINTR) continue;
                    break;
                }
                if (n == 0) break;
                unsigned int rem = static_cast<unsigned int>(n);
                for (const auto* msg = reinterpret_cast<const nlmsghdr*>(buf);
                     NLMSG_OK(msg, rem);
                     msg = NLMSG_NEXT(msg, rem)) {
                    if (msg->nlmsg_type == NLMSG_DONE || msg->nlmsg_type == NLMSG_ERROR) {
                        done = true;
                        break;
                    }
                    if (msg->nlmsg_type != RTM_NEWRULE ||
                        msg->nlmsg_len < NLMSG_LENGTH(sizeof(fib_rule_hdr))) {
                        continue;
                    }
                    const auto* frh = reinterpret_cast<const fib_rule_hdr*>(NLMSG_DATA(msg));
                    uint32_t table = frh->table;
                    uint32_t priority = 0;
                    bool has_priority = false;
                    int attr_len = static_cast<int>(msg->nlmsg_len) -
                                   static_cast<int>(NLMSG_LENGTH(sizeof(fib_rule_hdr)));
                    for (const auto* attr = reinterpret_cast<const rtattr*>(
                                 reinterpret_cast<const uint8_t*>(frh) + NLMSG_ALIGN(sizeof(fib_rule_hdr)));
                         attr_len > 0 && RTA_OK(attr, attr_len);
                         attr = RTA_NEXT(attr, attr_len)) {
                        if (attr->rta_type == FRA_PRIORITY && RTA_PAYLOAD(attr) >= sizeof(uint32_t)) {
                            memcpy(&priority, RTA_DATA(attr), sizeof(uint32_t));
                            has_priority = true;
                        } else if (attr->rta_type == FRA_TABLE && RTA_PAYLOAD(attr) >= sizeof(uint32_t)) {
                            memcpy(&table, RTA_DATA(attr), sizeof(uint32_t));
                        }
                    }
                    if (table == kCaliboxRouteTable ||
                        (has_priority && is_calibox_rule_priority(priority))) {
                        const size_t payload_len = msg->nlmsg_len - NLMSG_HDRLEN;
                        const auto* start = reinterpret_cast<const uint8_t*>(NLMSG_DATA(msg));
                        matched_rules.emplace_back(start, start + payload_len);
                    }
                }
            }
        }
        for (const auto& payload : matched_rules) {
            netlink_send_delete(fd, RTM_DELRULE, payload.data(), payload.size(), seq);
        }
    }

    // 2. Dump and delete leftover routes in table 2026.
    {
        struct {
            nlmsghdr hdr;
            rtmsg rtm;
        } req{};
        req.hdr.nlmsg_len = NLMSG_LENGTH(sizeof(rtmsg));
        req.hdr.nlmsg_type = RTM_GETROUTE;
        req.hdr.nlmsg_flags = NLM_F_REQUEST | NLM_F_DUMP;
        req.hdr.nlmsg_seq = ++seq;
        req.rtm.rtm_family = family;

        std::vector<std::vector<uint8_t>> matched_routes;
        if (sendto(fd, &req, req.hdr.nlmsg_len, 0,
                   reinterpret_cast<const sockaddr*>(&kern), sizeof(kern)) >= 0) {
            uint8_t buf[32768];
            bool done = false;
            while (!done) {
                const ssize_t n = recv(fd, buf, sizeof(buf), 0);
                if (n < 0) {
                    if (errno == EINTR) continue;
                    break;
                }
                if (n == 0) break;
                unsigned int rem = static_cast<unsigned int>(n);
                for (const auto* msg = reinterpret_cast<const nlmsghdr*>(buf);
                     NLMSG_OK(msg, rem);
                     msg = NLMSG_NEXT(msg, rem)) {
                    if (msg->nlmsg_type == NLMSG_DONE || msg->nlmsg_type == NLMSG_ERROR) {
                        done = true;
                        break;
                    }
                    if (msg->nlmsg_type != RTM_NEWROUTE ||
                        msg->nlmsg_len < NLMSG_LENGTH(sizeof(rtmsg))) {
                        continue;
                    }
                    const auto* rtm = reinterpret_cast<const rtmsg*>(NLMSG_DATA(msg));
                    uint32_t table = rtm->rtm_table;
                    int attr_len = static_cast<int>(msg->nlmsg_len) -
                                   static_cast<int>(NLMSG_LENGTH(sizeof(rtmsg)));
                    for (const auto* attr = reinterpret_cast<const rtattr*>(
                                 reinterpret_cast<const uint8_t*>(rtm) + NLMSG_ALIGN(sizeof(rtmsg)));
                         attr_len > 0 && RTA_OK(attr, attr_len);
                         attr = RTA_NEXT(attr, attr_len)) {
                        if (attr->rta_type == RTA_TABLE && RTA_PAYLOAD(attr) >= sizeof(uint32_t)) {
                            memcpy(&table, RTA_DATA(attr), sizeof(uint32_t));
                        }
                    }
                    if (table == kCaliboxRouteTable) {
                        const size_t payload_len = msg->nlmsg_len - NLMSG_HDRLEN;
                        const auto* start = reinterpret_cast<const uint8_t*>(NLMSG_DATA(msg));
                        matched_routes.emplace_back(start, start + payload_len);
                    }
                }
            }
        }
        for (const auto& payload : matched_routes) {
            netlink_send_delete(fd, RTM_DELROUTE, payload.data(), payload.size(), seq);
        }
    }
}

void cleanup_kernel_routing() {
    const int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);
    if (fd < 0) return;
    const timeval tv{0, 500000};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
    sockaddr_nl local{};
    local.nl_family = AF_NETLINK;
    if (bind(fd, reinterpret_cast<sockaddr*>(&local), sizeof(local)) == 0) {
        uint32_t seq = 1;
        cleanup_netlink_family(fd, AF_INET, seq);
        cleanup_netlink_family(fd, AF_INET6, seq);
    }
    close(fd);
}

bool reap_process(pid_t pid, int* status = nullptr) {
    int local_status = 0;
    pid_t result;
    do {
        result = waitpid(pid, &local_status, WNOHANG);
    } while (result < 0 && errno == EINTR);
    if (result == pid) {
        if (status != nullptr) *status = local_status;
        return true;
    }
    return result < 0 && errno == ECHILD;
}

bool wait_for_process(pid_t pid, std::chrono::milliseconds timeout) {
    const auto deadline = Clock::now() + timeout;
    int status = 0;
    while (!reap_process(pid, &status)) {
        if (Clock::now() >= deadline) {
            kill(pid, SIGKILL);
            while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
            return false;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
    return WIFEXITED(status) && WEXITSTATUS(status) == 0;
}

pid_t fork_am() {
    const pid_t parent = getpid();
    const pid_t child = fork();
    if (child == 0) {
        unblock_daemon_signals();
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || getppid() != parent) _exit(126);
        const int nullfd = open("/dev/null", O_RDWR | O_CLOEXEC);
        if (nullfd >= 0) {
            dup2(nullfd, STDIN_FILENO);
            dup2(nullfd, STDOUT_FILENO);
            dup2(nullfd, STDERR_FILENO);
            if (nullfd > STDERR_FILENO) close(nullfd);
        }
    }
    return child;
}

bool start_notification_app() {
    const pid_t child = fork_am();
    if (child < 0) return false;
    if (child == 0) {
        execl("/system/bin/am", "am", "start-foreground-service", "-n",
              kServiceComponent, static_cast<char*>(nullptr));
        _exit(127);
    }
    return wait_for_process(child, std::chrono::seconds(3));
}

enum class SocketClaim { Occupied, Claimed, Error };

SocketClaim try_claim_service_socket() {
    const int fd = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return SocketClaim::Error;
    AbstractSocketAddress endpoint(kServiceAliveSocket);
    const int result = bind(
            fd, reinterpret_cast<sockaddr*>(&endpoint.address), endpoint.length);
    const int saved_errno = errno;
    close(fd);
    if (result == 0) return SocketClaim::Claimed;
    return saved_errno == EADDRINUSE ? SocketClaim::Occupied : SocketClaim::Error;
}

void kill_service_process() {
    DIR* proc = opendir("/proc");
    if (proc == nullptr) return;
    const std::string wanted(kServiceProcess);
    while (dirent* entry = readdir(proc)) {
        char* end = nullptr;
        const long pid = strtol(entry->d_name, &end, 10);
        if (pid <= 0 || end == nullptr || *end != '\0') continue;
        std::ifstream cmdline("/proc/" + std::string(entry->d_name) + "/cmdline");
        std::string argv0;
        if (std::getline(cmdline, argv0, '\0') && argv0 == wanted)
            kill(static_cast<pid_t>(pid), SIGKILL);
    }
    closedir(proc);
}

void stop_notification_app() {
    const pid_t child = fork_am();
    if (child < 0) return;
    if (child == 0) {
        execl("/system/bin/am", "am", "stopservice", "-n", kServiceComponent,
              static_cast<char*>(nullptr));
        _exit(127);
    }
    (void)wait_for_process(child, std::chrono::seconds(3));
    // A stopped service releases its alive socket; a stuck one loses its process instead.
    const auto deadline = Clock::now() + std::chrono::seconds(2);
    while (Clock::now() < deadline) {
        if (try_claim_service_socket() == SocketClaim::Claimed) return;
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
    }
    kill_service_process();
}

struct PreparedProfileOptions {
    bool defaults = true;
    bool root_tun = true;
    bool vpn_ipv6 = true;
    bool vpn_dns_hijack = true;
    std::optional<bool> persist_runtime_config;
    std::string root_stack;
    std::string geox_json;
    std::string stats_json;
};

PreparedProfileOptions parse_profile_options(const Json& settings) {
    PreparedProfileOptions out;
    if (!settings.is_object()) return out;
    if (settings.contains("defaults") && settings["defaults"].is_boolean())
        out.defaults = settings["defaults"].get<bool>();
    if (settings.contains("root-tun") && settings["root-tun"].is_boolean())
        out.root_tun = settings["root-tun"].get<bool>();
    if (settings.contains("vpn-ipv6") && settings["vpn-ipv6"].is_boolean())
        out.vpn_ipv6 = settings["vpn-ipv6"].get<bool>();
    if (settings.contains("vpn-dns-hijack") && settings["vpn-dns-hijack"].is_boolean())
        out.vpn_dns_hijack = settings["vpn-dns-hijack"].get<bool>();
    if (settings.contains("persist-runtime-config") && settings["persist-runtime-config"].is_boolean())
        out.persist_runtime_config = settings["persist-runtime-config"].get<bool>();
    if (settings.contains("root-stack") && settings["root-stack"].is_string())
        out.root_stack = settings["root-stack"].get<std::string>();
    // GEO download sources chosen in the app; the helper validates them.
    if (settings.contains("geox-url") && settings["geox-url"].is_object())
        out.geox_json = settings["geox-url"].dump();
    Json stats_obj = Json::object();
    const std::pair<const char*, const char*> stats_keys[] = {
            {"stats-persist", "persist"},
            {"stats-users", "users"},
            {"stats-connections", "connections"},
            {"stats-apps", "apps"},
            {"stats-history", "history"},
    };
    for (const auto& [opt_key, env_key] : stats_keys) {
        if (settings.contains(opt_key) && settings[opt_key].is_boolean())
            stats_obj[env_key] = settings[opt_key].get<bool>();
    }
    if (!stats_obj.empty()) out.stats_json = stats_obj.dump();
    return out;
}

// Keeps calibox.log under kLogLimit. The kernel writes with O_APPEND, so after the copy the
// truncate makes its next write land at the start of the emptied file.
void rotate_log() {
    struct stat info {};
    if (stat(kLogFile, &info) != 0 || info.st_size <= kLogLimit) return;
    const int in = open(kLogFile, O_RDONLY | O_CLOEXEC);
    if (in < 0) return;
    const std::string staged = std::string(kLogBackup) + ".new";
    const int out = open(staged.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    bool ok = out >= 0;
    char buffer[65536];
    while (ok) {
        const ssize_t count = read(in, buffer, sizeof(buffer));
        if (count == 0) break;
        if (count < 0) {
            if (errno == EINTR) continue;
            ok = false;
            break;
        }
        for (ssize_t done = 0; ok && done < count;) {
            const ssize_t written = write(out, buffer + done, count - done);
            if (written < 0 && errno != EINTR) ok = false;
            else if (written > 0) done += written;
        }
    }
    close(in);
    if (out >= 0) close(out);
    if (ok) {
        for (int i = kLogBackups - 1; i >= 1; --i) {
            const std::string from = std::string(kLogFile) + "." + std::to_string(i);
            const std::string to = std::string(kLogFile) + "." + std::to_string(i + 1);
            (void)rename(from.c_str(), to.c_str());
        }
        ok = rename(staged.c_str(), kLogBackup) == 0;
    }
    if (!ok) unlink(staged.c_str());
    // Truncate even when the copy failed so the log cannot fill the partition.
    (void)truncate(kLogFile, 0);
}

std::string ascii_lower(std::string_view input) {
    std::string out;
    out.reserve(input.size());
    for (char c : input) {
        out.push_back(c >= 'A' && c <= 'Z' ? static_cast<char>(c - 'A' + 'a') : c);
    }
    return out;
}

std::string file_stat_token(const std::string& path) {
    if (path.empty()) return "missing";
    struct stat st {};
    if (stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) return "missing";
    return std::to_string(st.st_mtim.tv_sec) + "." +
           std::to_string(st.st_mtim.tv_nsec) + ":" +
           std::to_string(st.st_size);
}

std::string geo_dir_stamp(const std::string& workdir) {
    static constexpr std::array kGeoNames = {"geoip.dat", "geosite.dat", "geoapp.dat", "asn.mmdb", "country.mmdb"};
    std::array<std::string, kGeoNames.size()> tokens;
    tokens.fill("missing");
    if (DIR* dir = opendir(workdir.c_str())) {
        while (const dirent* entry = readdir(dir)) {
            const std::string lower = ascii_lower(entry->d_name);
            for (size_t i = 0; i < kGeoNames.size(); ++i) {
                if (lower == kGeoNames[i]) {
                    tokens[i] = file_stat_token(workdir + "/" + entry->d_name);
                    break;
                }
            }
        }
        closedir(dir);
    }
    std::string out;
    for (size_t i = 0; i < kGeoNames.size(); ++i) {
        if (i > 0) out.push_back(',');
        out += kGeoNames[i];
        out.push_back('=');
        out += tokens[i];
    }
    return out;
}

std::string build_prepare_profile_stamp(const std::string& profile,
                                        const std::string& override_path,
                                        const std::string& options_path,
                                        const std::string& helper_path,
                                        const std::string& binary_path,
                                        const std::string& workdir) {
    return "v1|in=" + file_stat_token(profile) +
           "|ov=" + file_stat_token(override_path) +
           "|opt=" + file_stat_token(options_path) +
           "|hlp=" + file_stat_token(helper_path) +
           "|bin=" + file_stat_token(binary_path) +
           "|geo=" + geo_dir_stamp(workdir);
}

bool prepare_profile_cache_hit(const std::string& stamp_path,
                               const std::string& runtime_path,
                               const std::string& expected_stamp) {
    if (expected_stamp.empty()) return false;
    struct stat rt {};
    if (stat(runtime_path.c_str(), &rt) != 0 || !S_ISREG(rt.st_mode) || rt.st_size <= 0) {
        return false;
    }
    std::ifstream in(stamp_path);
    if (!in) return false;
    std::string cached;
    std::getline(in, cached);
    while (!cached.empty() && (cached.back() == '\r' || cached.back() == '\n' || cached.back() == ' ')) {
        cached.pop_back();
    }
    return cached == expected_stamp + "|rt=" + file_stat_token(runtime_path);
}

bool write_prepare_profile_stamp(const std::string& stamp_path,
                                 const std::string& runtime_path,
                                 const std::string& stamp) {
    const std::string tmp = stamp_path + ".tmp";
    const int fd = open(tmp.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (fd < 0) return false;
    const std::string payload = stamp + "|rt=" + file_stat_token(runtime_path) + "\n";
    const ssize_t written = write(fd, payload.data(), payload.size());
    close(fd);
    if (written != static_cast<ssize_t>(payload.size()) || rename(tmp.c_str(), stamp_path.c_str()) != 0) {
        unlink(tmp.c_str());
        return false;
    }
    return true;
}

struct GeoDownloadInfo {
    std::string file;
    uint64_t received = 0;
    uint64_t total = 0;

    bool operator==(const GeoDownloadInfo& other) const {
        return file == other.file && received == other.received && total == other.total;
    }
};

std::optional<std::string_view> extract_geo_log_field(std::string_view fields, std::string_view key) {
    size_t pos = 0;
    while (pos < fields.size()) {
        while (pos < fields.size() && (fields[pos] == ' ' || fields[pos] == '\t' || fields[pos] == '\r')) {
            ++pos;
        }
        if (pos >= fields.size()) break;
        size_t end = pos;
        while (end < fields.size() && fields[end] != ' ' && fields[end] != '\t' && fields[end] != '\r' &&
               fields[end] != '\n') {
            ++end;
        }
        const std::string_view token = fields.substr(pos, end - pos);
        if (token.size() > key.size() + 1 && token.substr(0, key.size()) == key && token[key.size()] == '=') {
            std::string_view val = token.substr(key.size() + 1);
            if (val.size() >= 2 && val.front() == '"' && val.back() == '"') {
                val = val.substr(1, val.size() - 2);
            }
            return val;
        }
        pos = end;
    }
    return std::nullopt;
}

uint64_t parse_u64_or_zero(std::optional<std::string_view> raw) {
    if (!raw.has_value() || raw->empty()) return 0;
    uint64_t out = 0;
    const char* first = raw->data();
    const char* last = first + raw->size();
    const auto [ptr, ec] = std::from_chars(first, last, out);
    return (ec == std::errc() && ptr == last) ? out : 0;
}

std::optional<GeoDownloadInfo> parse_geo_download_line(std::string_view line) {
    static constexpr std::string_view kMarker = "downloading a missing database";
    const size_t idx = line.find(kMarker);
    if (idx == std::string_view::npos) return std::nullopt;
    const std::string_view fields = line.substr(idx + kMarker.size());
    const auto file = extract_geo_log_field(fields, "file");
    if (!file.has_value() || file->empty()) return std::nullopt;
    return GeoDownloadInfo{
        std::string(*file),
        parse_u64_or_zero(extract_geo_log_field(fields, "received")),
        parse_u64_or_zero(extract_geo_log_field(fields, "total")),
    };
}

std::optional<std::string> parse_geo_installed_line(std::string_view line) {
    static constexpr std::string_view kMarker = "database installed";
    const size_t idx = line.find(kMarker);
    if (idx == std::string_view::npos) return std::nullopt;
    const std::string_view fields = line.substr(idx + kMarker.size());
    const auto file = extract_geo_log_field(fields, "file");
    if (!file.has_value() || file->empty()) return std::nullopt;
    return std::string(*file);
}

struct Daemon;
void handle_client(int server, Daemon& daemon);

struct Daemon {
    Config config;
    DashboardConfig dashboard;
    pid_t core_pid = -1;
    bool app_config_written = false;
    bool preparing = false;
    std::optional<GeoDownloadInfo> geo_download;
    off_t core_log_scan_offset = 0;
    std::string core_log_partial;
    Clock::time_point core_spawned_at{};
    Clock::time_point last_geo_activity{};
    Clock::time_point next_core_start = Clock::now();
    Clock::time_point next_app_check = Clock::now();
    Clock::time_point next_log_rotate = Clock::now() + std::chrono::milliseconds(kLogRotateIntervalMs);

    bool enabled() const { return access(kEnabledFile, F_OK) == 0; }

    std::string runtime_profile() const { return config.profile + ".runtime.yaml"; }

    enum class Prepared { Ready, HelperMissing, Failed };

    // Leftovers of an interrupted adaptation: the daemon's staged runtime files and the
    // helper's own temporaries. Only old ones, so an app import running right now is untouched.
    void remove_stale_staged_files() const {
        const auto slash = config.profile.rfind('/');
        if (slash == std::string::npos) return;
        const std::string directory = config.profile.substr(0, slash);
        const std::string staged_prefix = runtime_profile().substr(slash + 1) + ".new.";
        DIR* dir = opendir(directory.c_str());
        if (dir == nullptr) return;
        const time_t cutoff = time(nullptr) - 60;
        while (const dirent* entry = readdir(dir)) {
            const std::string_view name(entry->d_name);
            if (name.rfind(staged_prefix, 0) != 0 &&
                name.rfind(".calibox-profile-", 0) != 0 &&
                name.rfind(".caliboxd-profile-", 0) != 0)
                continue;
            const std::string path = directory + "/" + entry->d_name;
            struct stat info {};
            if (lstat(path.c_str(), &info) == 0 && S_ISREG(info.st_mode) && info.st_mtime < cutoff &&
                unlink(path.c_str()) == 0)
                std::cerr << "Removed stale staged profile: " << path << '\n';
        }
        closedir(dir);
    }

    void ingest_geo_log_chunk(std::string& partial, std::string_view chunk, bool* saw_activity = nullptr) {
        for (char ch : chunk) {
            if (ch != '\n') {
                if (partial.size() < 4096) partial.push_back(ch);
                continue;
            }
            if (const auto dl = parse_geo_download_line(partial)) {
                geo_download = *dl;
                last_geo_activity = Clock::now();
                if (saw_activity) *saw_activity = true;
            } else if (parse_geo_installed_line(partial).has_value()) {
                geo_download.reset();
                last_geo_activity = Clock::now();
                if (saw_activity) *saw_activity = true;
            }
            partial.clear();
        }
    }

    void refresh_core_startup_geo(const char* log_path = kLogFile) {
        if (preparing) return;
        if (core_pid <= 0) {
            geo_download.reset();
            core_log_partial.clear();
            return;
        }
        const auto now = Clock::now();
        const bool within_boot_window = (now - core_spawned_at) < std::chrono::seconds(180);
        if (!within_boot_window && !geo_download.has_value()) return;

        const int fd = open(log_path, O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            struct stat st {};
            if (fstat(fd, &st) == 0 && S_ISREG(st.st_mode)) {
                if (st.st_size < core_log_scan_offset) {
                    core_log_scan_offset = 0;
                    core_log_partial.clear();
                }
                if (st.st_size > core_log_scan_offset) {
                    const off_t max_step = 128 * 1024;
                    if (st.st_size - core_log_scan_offset > max_step) {
                        core_log_scan_offset = st.st_size - max_step;
                        core_log_partial.clear();
                    }
                    if (lseek(fd, core_log_scan_offset, SEEK_SET) == core_log_scan_offset) {
                        char buf[4096];
                        ssize_t n = 0;
                        while ((n = read(fd, buf, sizeof(buf))) > 0) {
                            core_log_scan_offset += n;
                            ingest_geo_log_chunk(core_log_partial,
                                                 std::string_view(buf, static_cast<size_t>(n)));
                        }
                    }
                }
            }
            close(fd);
        }
        if (geo_download.has_value() && (now - last_geo_activity) > std::chrono::seconds(90)) {
            geo_download.reset();
        }
    }

    Prepared prepare_profile(int server_fd = -1) {
        if (access(config.profile_helper.c_str(), X_OK) != 0) {
            std::cerr << "Profile helper unavailable (" << config.profile_helper << ": " << strerror(errno)
                      << ")\n";
            return Prepared::HelperMissing;
        }
        const std::string prepare_stamp = build_prepare_profile_stamp(
                config.profile, kProfileOverride, kProfileOptions,
                config.profile_helper, config.binary, config.workdir);
        if (prepare_profile_cache_hit(kProfilePrepareStamp, runtime_profile(), prepare_stamp)) {
            return Prepared::Ready;
        }
        std::ifstream input(kProfileOptions);
        const Json settings = input ? Json::parse(input, nullptr, false) : Json();
        const PreparedProfileOptions opts = parse_profile_options(settings);
        struct stat ov_info {};
        const bool has_override =
                stat(kProfileOverride, &ov_info) == 0 && S_ISREG(ov_info.st_mode) && ov_info.st_size > 0;
        std::string staged = runtime_profile() + ".new.XXXXXX";
        const int staged_fd = mkstemp(staged.data());
        if (staged_fd < 0) {
            std::cerr << "Cannot stage runtime profile " << staged << ": " << strerror(errno) << '\n';
            return Prepared::Failed;
        }
        close(staged_fd);

        int pipefd[2]{-1, -1};
        if (pipe2(pipefd, O_CLOEXEC) == 0) {
            const int flags = fcntl(pipefd[0], F_GETFL, 0);
            if (flags >= 0) (void)fcntl(pipefd[0], F_SETFL, flags | O_NONBLOCK);
        }

        const pid_t parent = getpid();
        const pid_t helper = fork();
        if (helper < 0) {
            std::cerr << "Cannot start profile helper: " << strerror(errno) << '\n';
            if (pipefd[0] >= 0) close(pipefd[0]);
            if (pipefd[1] >= 0) close(pipefd[1]);
            unlink(staged.c_str());
            return Prepared::Failed;
        }
        if (helper == 0) {
            unblock_daemon_signals();
            if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || getppid() != parent) _exit(126);
            if (pipefd[0] >= 0) close(pipefd[0]);
            if (pipefd[1] >= 0) {
                dup2(pipefd[1], STDOUT_FILENO);
                dup2(pipefd[1], STDERR_FILENO);
                close(pipefd[1]);
            } else {
                const int logfd = open(kLogFile, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
                if (logfd >= 0) { dup2(logfd, STDOUT_FILENO); dup2(logfd, STDERR_FILENO); }
            }
            setenv("NO_COLOR", "1", 1);
            setenv("CALIBOX_PREPARE_INPUT", config.profile.c_str(), 1);
            setenv("CALIBOX_PREPARE_OUTPUT", staged.c_str(), 1);
            setenv("CALIBOX_PREPARE_WORKDIR", config.workdir.c_str(), 1);
            setenv("CALIBOX_PREPARE_MODE", "root", 1);
            setenv("CALIBOX_PREPARE_DEFAULTS", opts.defaults ? "1" : "0", 1);
            setenv("CALIBOX_PREPARE_TUN", opts.root_tun ? "1" : "0", 1);
            setenv("CALIBOX_PREPARE_DNS_HIJACK", opts.vpn_dns_hijack ? "1" : "0", 1);
            setenv("CALIBOX_PREPARE_IPV6", opts.vpn_ipv6 ? "1" : "0", 1);
            if (opts.persist_runtime_config.has_value())
                setenv("CALIBOX_PREPARE_PERSIST_CONFIG", *opts.persist_runtime_config ? "1" : "0", 1);
            if (!opts.root_stack.empty()) setenv("CALIBOX_PREPARE_STACK", opts.root_stack.c_str(), 1);
            if (has_override) setenv("CALIBOX_PREPARE_OVERRIDE", kProfileOverride, 1);
            if (!opts.geox_json.empty()) setenv("CALIBOX_PREPARE_GEOX", opts.geox_json.c_str(), 1);
            if (!opts.stats_json.empty()) setenv("CALIBOX_PREPARE_STATS", opts.stats_json.c_str(), 1);
            execl(config.profile_helper.c_str(), config.profile_helper.c_str(), "-V", static_cast<char*>(nullptr));
            _exit(127);
        }
        if (pipefd[1] >= 0) close(pipefd[1]);
        const int logfd = pipefd[0] >= 0
                ? open(kLogFile, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600)
                : -1;

        struct PrepareReset {
            Daemon& d;
            int read_fd;
            int out_log_fd;
            ~PrepareReset() {
                d.preparing = false;
                d.geo_download.reset();
                if (read_fd >= 0) close(read_fd);
                if (out_log_fd >= 0) close(out_log_fd);
            }
        } reset_guard{*this, pipefd[0], logfd};

        preparing = true;
        geo_download.reset();
        std::string partial;

        auto drain_pipe = [&]() -> bool {
            if (pipefd[0] < 0) return false;
            bool saw_geo = false;
            char buf[4096];
            while (true) {
                const ssize_t n = read(pipefd[0], buf, sizeof(buf));
                if (n > 0) {
                    if (logfd >= 0) (void)write_all(logfd, std::string_view(buf, static_cast<size_t>(n)));
                    ingest_geo_log_chunk(partial, std::string_view(buf, static_cast<size_t>(n)), &saw_geo);
                    continue;
                }
                if (n < 0 && errno == EINTR) continue;
                break;
            }
            return saw_geo;
        };

        // Bounded, extended while downloading missing rule databases, and abandoned on SIGTERM or
        // a removed .enabled so stopping is never held up. Also services control.sock STATUS/STOP.
        const auto started_tp = Clock::now();
        const auto hard_deadline = started_tp + std::chrono::seconds(600);
        auto deadline = started_tp + std::chrono::seconds(20);
        int status = 0;
        bool finished = false;
        while (!(finished = reap_process(helper, &status))) {
            if (drain_pipe() || geo_download.has_value()) {
                deadline = std::min(hard_deadline, Clock::now() + std::chrono::seconds(90));
            }
            if (Clock::now() >= deadline || stop_requested() || !enabled()) break;
            pollfd wait_fds[2]{};
            nfds_t wait_nfds = 0;
            nfds_t pipe_idx = 2;
            nfds_t srv_idx = 2;
            if (pipefd[0] >= 0) {
                pipe_idx = wait_nfds++;
                wait_fds[pipe_idx] = {pipefd[0], POLLIN, 0};
            }
            if (server_fd >= 0) {
                srv_idx = wait_nfds++;
                wait_fds[srv_idx] = {server_fd, POLLIN, 0};
            }
            if (wait_nfds > 0) {
                (void)poll(wait_fds, wait_nfds, 50);
                if (pipe_idx < wait_nfds && (wait_fds[pipe_idx].revents & (POLLIN | POLLHUP))) {
                    if (drain_pipe() || geo_download.has_value()) {
                        deadline = std::min(hard_deadline, Clock::now() + std::chrono::seconds(90));
                    }
                }
                if (srv_idx < wait_nfds && (wait_fds[srv_idx].revents & POLLIN)) {
                    handle_client(server_fd, *this);
                }
            } else {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
            }
        }
        (void)drain_pipe();
        if (!finished) {
            kill(helper, SIGKILL);
            while (waitpid(helper, &status, 0) < 0 && errno == EINTR) {}
            (void)drain_pipe();
            unlink(staged.c_str());
            const auto elapsed_s =
                    std::chrono::duration_cast<std::chrono::seconds>(Clock::now() - started_tp).count();
            if (stopping || !enabled()) {
                std::cerr << "Profile helper cancelled by stop\n";
            } else {
                std::cerr << "Profile helper timed out after " << elapsed_s << " s\n";
            }
            return Prepared::Failed;
        }
        if (WIFEXITED(status) && WEXITSTATUS(status) == 127) {
            unlink(staged.c_str());
            std::cerr << "Profile helper could not be executed: " << config.profile_helper << '\n';
            return Prepared::HelperMissing;
        }
        if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
            unlink(staged.c_str());
            unlink(kProfilePrepareStamp);
            if (WIFEXITED(status))
                std::cerr << "Profile helper exited with status " << WEXITSTATUS(status) << " (details in "
                          << kLogFile << ")\n";
            else
                std::cerr << "Profile helper killed by signal " << WTERMSIG(status) << '\n';
            return Prepared::Failed;
        }
        struct stat info {};
        if (stat(staged.c_str(), &info) != 0 || info.st_size == 0) {
            unlink(staged.c_str());
            unlink(kProfilePrepareStamp);
            std::cerr << "Profile helper produced no runtime profile; core lacks Android profile support?\n";
            return Prepared::Failed;
        }
        // The shared profile/runtime belong to the app, including its SELinux categories.
        // A root-created 0600 file must not prevent the UI from importing or reloading later.
        bool ok = true;
        const char* step = "rename";
        const auto slash = config.profile.rfind('/');
        const std::string profile_dir =
                slash != std::string::npos && slash > 0 ? config.profile.substr(0, slash) : "";
        struct stat owner {};
        if (stat(config.profile.c_str(), &owner) == 0 ||
            (!profile_dir.empty() && stat(profile_dir.c_str(), &owner) == 0)) {
            const int sfd = open(staged.c_str(), O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
            struct stat sst {};
            step = "fchown";
            ok = sfd >= 0 && fstat(sfd, &sst) == 0 && S_ISREG(sst.st_mode) && fchown(sfd, owner.st_uid, owner.st_gid) == 0;
            if (sfd >= 0) close(sfd);
            if (ok) {
                step = "setxattr security.selinux";
                ok = copy_selinux_label(
                        config.profile.c_str(),
                        profile_dir.empty() ? nullptr : profile_dir.c_str(),
                        staged.c_str());
            }
        }
        if (ok) {
            step = "rename";
            ok = rename(staged.c_str(), runtime_profile().c_str()) == 0;
        }
        if (!ok) {
            std::cerr << "Cannot install runtime profile (" << step << "): " << strerror(errno) << '\n';
            unlink(kProfilePrepareStamp);
        } else {
            if (!write_prepare_profile_stamp(kProfilePrepareStamp, runtime_profile(), prepare_stamp))
                unlink(kProfilePrepareStamp);
        }
        unlink(staged.c_str());
        return ok ? Prepared::Ready : Prepared::Failed;
    }

    void start_core(int server_fd = -1) {
        std::string profile = runtime_profile();
        switch (prepare_profile(server_fd)) {
        case Prepared::Ready:
            break;
        case Prepared::HelperMissing:
            // Older deployments have no helper: run the core on the raw profile as before.
            std::cerr << "Starting core with the unadapted profile: " << config.profile << '\n';
            profile = config.profile;
            break;
        case Prepared::Failed:
            std::cerr << "Profile adaptation failed; core not started\n";
            next_core_start = Clock::now() + std::chrono::milliseconds(config.core_restart_ms);
            return;
        }
        struct stat log_st {};
        core_log_scan_offset = (stat(kLogFile, &log_st) == 0 && S_ISREG(log_st.st_mode)) ? log_st.st_size : 0;
        core_log_partial.clear();
        core_spawned_at = Clock::now();
        const pid_t parent = getpid();
        const pid_t child = fork();
        if (child < 0) {
            next_core_start = Clock::now() +
                    std::chrono::milliseconds(config.core_restart_ms);
            return;
        }
        if (child == 0) {
            unblock_daemon_signals();
            if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || getppid() != parent) _exit(126);
            if (chdir(config.workdir.c_str()) != 0) _exit(126);
            const int nullfd = open("/dev/null", O_RDONLY | O_CLOEXEC);
            if (nullfd >= 0) dup2(nullfd, STDIN_FILENO);
            const int logfd = open(kLogFile, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
            if (logfd >= 0) {
                dup2(logfd, STDOUT_FILENO);
                dup2(logfd, STDERR_FILENO);
            }
            setenv("NO_COLOR", "1", 1);
            execl(config.binary.c_str(), config.binary.c_str(), "-d", config.workdir.c_str(),
                  "-c", profile.c_str(), static_cast<char*>(nullptr));
            _exit(127);
        }
        core_pid = child;
        // A restarted core reads the current profile, including its controller credentials.
        dashboard = load_dashboard_config(profile);
        app_config_written = write_app_config(config, dashboard);
        if (app_config_written) launch_app();
    }

    void reap_core() {
        if (core_pid <= 0 || !reap_process(core_pid)) return;
        core_pid = -1;
        geo_download.reset();
        core_log_partial.clear();
        cleanup_kernel_routing();
        next_core_start = Clock::now() +
                std::chrono::milliseconds(config.core_restart_ms);
    }

    void launch_app() {
        (void)start_notification_app();
        next_app_check = Clock::now() +
                std::chrono::milliseconds(config.app_start_grace_ms);
    }

    void start(int server_fd = -1) {
        remove_stale_staged_files();
        start_core(server_fd);
        // A core that never started has already logged why; maintain() retries both.
        if (core_pid > 0 && !app_config_written) {
            std::cerr << "Cannot write APK configuration: " << kPanelFile << '\n';
            next_app_check = Clock::now() + std::chrono::milliseconds(config.watchdog_ms);
        }
    }

    void maintain(int server_fd = -1) {
        const auto now = Clock::now();
        reap_core();
        refresh_core_startup_geo();
        if (now >= next_log_rotate) {
            rotate_log();
            next_log_rotate = now + std::chrono::milliseconds(kLogRotateIntervalMs);
        }
        if (core_pid <= 0 && now >= next_core_start && enabled()) start_core(server_fd);
        if (now < next_app_check) return;

        if (!app_config_written) {
            app_config_written = write_app_config(config, dashboard);
            if (app_config_written) launch_app();
            else next_app_check = now + std::chrono::milliseconds(
                    service_check_interval_ms(config.watchdog_ms, false));
            return;
        }

        if (try_claim_service_socket() == SocketClaim::Claimed) {
            launch_app();
        } else {
            next_app_check = now + std::chrono::milliseconds(
                    service_check_interval_ms(config.watchdog_ms, true));
        }
    }

    std::string status() const {
        Json obj{{"running", true},
                 {"core_running", core_pid > 0},
                 {"core_pid", core_pid > 0 ? core_pid : 0},
                 {"preparing", preparing}};
        if (geo_download.has_value()) {
            obj["geo_download"] = {{"file", geo_download->file},
                                   {"received", geo_download->received},
                                   {"total", geo_download->total}};
        }
        return obj.dump() + "\n";
    }

    void stop_core() {
        geo_download.reset();
        core_log_partial.clear();
        if (core_pid <= 0) {
            cleanup_kernel_routing();
            return;
        }
        kill(core_pid, SIGTERM);
        (void)wait_for_process(core_pid, std::chrono::seconds(8));
        core_pid = -1;
        cleanup_kernel_routing();
    }

    void stop() {
        stop_core();
        stop_notification_app();
    }
};

void handle_client(int server, Daemon& daemon) {
    const int fd = accept4(server, nullptr, nullptr, SOCK_CLOEXEC);
    if (fd < 0) return;
    ucred credentials {};
    socklen_t size = sizeof(credentials);
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &credentials, &size) != 0 ||
        credentials.uid != 0) {
        close(fd);
        return;
    }

    const timeval timeout{1, 0};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
    char buffer[64] {};
    const ssize_t count = recv(fd, buffer, sizeof(buffer) - 1, 0);
    if (count > 0) {
        const std::string command = trim(
                std::string(buffer, static_cast<size_t>(count)));
        std::string reply;
        if (command == "STATUS") {
            daemon.refresh_core_startup_geo();
            reply = daemon.status();
        }
        else if (command == "STOP") {
            stopping = 1;
            reply = "OK\n";
        } else reply = "ERROR unknown command\n";
        (void)send_all(fd, reply);
    }
    close(fd);
}

int client_command(int argc, char** argv) {
    std::string command;
    if (argc == 2 && std::string(argv[1]) == "--status") command = "STATUS\n";
    else if (argc == 2 && std::string(argv[1]) == "--stop") command = "STOP\n";
    else return 2;

    const int fd = connect_control_socket();
    if (fd < 0) return 1;
    const timeval timeout{1, 0};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
    if (!send_all(fd, command)) {
        close(fd);
        return 1;
    }
    char response[1024] {};
    const ssize_t count = recv(fd, response, sizeof(response) - 1, 0);
    close(fd);
    if (count <= 0) return 1;
    std::cout.write(response, count);
    return strncmp(response, "ERROR", 5) == 0 ? 1 : 0;
}
}  // namespace

int main(int argc, char** argv) {
    if (argc != 1) return client_command(argc, argv);

    Daemon daemon;
    daemon.config = load_config();
    if (!daemon.enabled()) return 1;

    const int server = listen_control_socket();
    if (server < 0) return 1;
    const int sigfd = open_signal_fd();
    if (sigfd < 0) {
        signal(SIGTERM, on_signal);
        signal(SIGINT, on_signal);
    }
    signal(SIGPIPE, SIG_IGN);
    const int inotify_fd = open_enabled_inotify();
    const bool event_driven = sigfd >= 0 && inotify_fd >= 0;
    (void)setsid();

    const bool in_private_cgroup = join_private_cgroup();
    if (!in_private_cgroup) {
        std::cerr << "Warning: cannot enter private cgroup " << kCgroupDirectory
                  << " (" << strerror(errno) << "); continuing in inherited cgroup\n";
    }

    daemon.start(server);
    while (!stopping && daemon.enabled()) {
        pollfd fds[3]{};
        nfds_t nfds = 0;
        const nfds_t server_idx = nfds++;
        fds[server_idx] = {server, POLLIN, 0};
        nfds_t sig_idx = 3;
        if (sigfd >= 0) {
            sig_idx = nfds++;
            fds[sig_idx] = {sigfd, POLLIN, 0};
        }
        nfds_t inotify_idx = 3;
        if (inotify_fd >= 0) {
            inotify_idx = nfds++;
            fds[inotify_idx] = {inotify_fd, POLLIN, 0};
        }
        const int timeout_ms = compute_poll_timeout_ms(
                Clock::now(), daemon.core_pid > 0, daemon.enabled(),
                daemon.next_core_start, daemon.next_app_check,
                daemon.next_log_rotate, event_driven);
        (void)poll(fds, nfds, timeout_ms);
        if (fds[server_idx].revents & POLLIN) handle_client(server, daemon);
        if (sig_idx < nfds && (fds[sig_idx].revents & POLLIN)) drain_signal_fd(sigfd);
        if (inotify_idx < nfds && (fds[inotify_idx].revents & POLLIN)) drain_inotify(inotify_fd);
        if (stopping || !daemon.enabled()) break;
        daemon.maintain(server);
    }

    if (inotify_fd >= 0) close(inotify_fd);
    if (sigfd >= 0) close(sigfd);
    close(server);
    daemon.stop();
    if (in_private_cgroup) leave_private_cgroup();
    return 0;
}
