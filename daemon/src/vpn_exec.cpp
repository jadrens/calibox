// Launcher for VPN mode without root. Android's ProcessBuilder closes every descriptor above
// stderr in the child, so the VpnService TUN cannot be inherited directly. This program listens
// on an abstract socket, takes the TUN over SCM_RIGHTS from the app, places it on fd 3 and
// execs calibox-core, whose generated profile sets `tun.file-descriptor: 3`.
//
// Usage: calibox-vpn-exec <abstract-socket-name> <calibox-core> [args...]

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#include <cstddef>

namespace {

constexpr int kTunFd = 3;
constexpr int kAcceptTimeoutMs = 10000;

int fail(const char* what) {
    fprintf(stderr, "calibox-vpn-exec: %s: %s\n", what, strerror(errno));
    return 1;
}

int listen_abstract(const char* name, socklen_t* length) {
    const size_t size = strlen(name);
    sockaddr_un address{};
    if (size == 0 || size + 1 > sizeof(address.sun_path)) {
        errno = ENAMETOOLONG;
        return -1;
    }
    address.sun_family = AF_UNIX;
    memcpy(address.sun_path + 1, name, size);
    *length = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + 1 + size);
    const int server = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (server < 0) return -1;
    if (bind(server, reinterpret_cast<sockaddr*>(&address), *length) != 0 ||
        listen(server, 1) != 0) {
        const int saved = errno;
        close(server);
        errno = saved;
        return -1;
    }
    return server;
}

// Only a peer running as this app may hand over the TUN.
bool same_uid(int client) {
    ucred credentials{};
    socklen_t size = sizeof(credentials);
    return getsockopt(client, SOL_SOCKET, SO_PEERCRED, &credentials, &size) == 0 &&
           credentials.uid == getuid();
}

int receive_fd(int client) {
    char byte = 0;
    iovec data{&byte, 1};
    alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int))] = {};
    msghdr message{};
    message.msg_iov = &data;
    message.msg_iovlen = 1;
    message.msg_control = control;
    message.msg_controllen = sizeof(control);
    ssize_t count;
    do {
        count = recvmsg(client, &message, MSG_CMSG_CLOEXEC);
    } while (count < 0 && errno == EINTR);
    if (count <= 0) {
        if (count == 0) errno = ECONNRESET;
        return -1;
    }
    for (cmsghdr* header = CMSG_FIRSTHDR(&message); header != nullptr;
         header = CMSG_NXTHDR(&message, header)) {
        if (header->cmsg_level == SOL_SOCKET && header->cmsg_type == SCM_RIGHTS &&
            header->cmsg_len == CMSG_LEN(sizeof(int))) {
            int fd;
            memcpy(&fd, CMSG_DATA(header), sizeof(fd));
            return fd;
        }
    }
    errno = EBADMSG;
    return -1;
}

}  // namespace

int main(int argc, char** argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <abstract-socket> <calibox-core> [args...]\n", argv[0]);
        return 2;
    }
    // Survives the exec below, so calibox-core dies with the app thread that started it.
    prctl(PR_SET_PDEATHSIG, SIGKILL);
    if (getppid() == 1) return 1;

    socklen_t length = 0;
    const int server = listen_abstract(argv[1], &length);
    if (server < 0) return fail("listen");

    int tun = -1;
    const auto started = time(nullptr);
    while (tun < 0) {
        pollfd ready{server, POLLIN, 0};
        const int remaining = kAcceptTimeoutMs - static_cast<int>(time(nullptr) - started) * 1000;
        if (remaining <= 0) {
            errno = ETIMEDOUT;
            return fail("waiting for the TUN");
        }
        const int polled = poll(&ready, 1, remaining);
        if (polled < 0 && errno == EINTR) continue;
        if (polled <= 0) {
            if (polled == 0) errno = ETIMEDOUT;
            return fail("waiting for the TUN");
        }
        const int client = accept4(server, nullptr, nullptr, SOCK_CLOEXEC);
        if (client < 0) continue;
        if (same_uid(client)) tun = receive_fd(client);
        close(client);
    }
    close(server);

    // dup2 clears close-on-exec on the target, which is what keeps the TUN across exec.
    if (tun != kTunFd) {
        if (dup2(tun, kTunFd) < 0) return fail("dup2");
        close(tun);
    } else if (fcntl(kTunFd, F_SETFD, 0) != 0) {
        return fail("fcntl");
    }

    execv(argv[2], argv + 2);
    return fail("exec calibox-core");
}
