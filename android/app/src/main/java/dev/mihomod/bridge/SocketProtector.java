package dev.mihomod.bridge;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.UUID;

/** Protects only outbound core sockets; same-UID SCM_RIGHTS peers, one acknowledged FD per call. */
final class SocketProtector implements Closeable {
    final String name = "com.calimoe.calibox.protect." + UUID.randomUUID();
    private final LocalServerSocket server;
    private final VpnService service;
    private volatile boolean closed;
    private LocalSocket active;

    SocketProtector(VpnService service) throws IOException {
        this.service = service;
        server = new LocalServerSocket(name);
        Thread worker = new Thread(this::serve, "mihomo-socket-protector");
        worker.setDaemon(true);
        worker.start();
    }

    private void serve() {
        while (!closed) {
            try (LocalSocket client = server.accept()) {
                synchronized (this) {
                    if (closed) return;
                    active = client;
                }
                client.setSoTimeout(3000);
                if (client.getPeerCredentials().getUid() != Process.myUid()) continue;
                int request = client.getInputStream().read();
                FileDescriptor[] descriptors = client.getAncillaryFileDescriptors();
                boolean protectedSocket = false;
                if (descriptors != null) {
                    try {
                        if (request == 1 && descriptors.length == 1) {
                            try (ParcelFileDescriptor duplicate = ParcelFileDescriptor.dup(descriptors[0])) {
                                protectedSocket = service.protect(duplicate.getFd());
                            }
                        }
                    } finally {
                        for (FileDescriptor descriptor : descriptors) {
                            try { Os.close(descriptor); } catch (ErrnoException ignored) {}
                        }
                    }
                }
                client.getOutputStream().write(protectedSocket ? 1 : 0);
            } catch (IOException | RuntimeException e) {
                if (!closed) Log.w("MihomoVpn", "Socket protection request failed", e);
            } finally {
                synchronized (this) { active = null; }
            }
        }
    }

    @Override public synchronized void close() throws IOException {
        closed = true;
        try {
            server.close();
        } finally {
            if (active != null) active.close();
        }
    }
}
