package mihomodbridge

import (
	"fmt"
	"net"
	"os"
	"syscall"
	"time"
)

// ServeTun takes VPN TUN descriptors from the app and answers with their number in this process,
// so the controller can switch the TUN on (file-descriptor: N) without restarting the core.
// The TUN listener closes the descriptor when the TUN is switched off again.
func ServeTun(name string) error {
	listener, err := net.ListenUnix("unix", &net.UnixAddr{Name: "\x00" + name, Net: "unix"})
	if err != nil {
		return err
	}
	go func() {
		for {
			connection, err := listener.AcceptUnix()
			if err != nil {
				return
			}
			go receiveTun(connection)
		}
	}()
	return nil
}

func receiveTun(connection *net.UnixConn) {
	defer connection.Close()
	if err := connection.SetDeadline(time.Now().Add(3 * time.Second)); err != nil || !sameUID(connection) {
		return
	}
	data := make([]byte, 1)
	oob := make([]byte, syscall.CmsgSpace(4))
	_, oobn, _, _, err := connection.ReadMsgUnix(data, oob)
	if err != nil {
		return
	}
	messages, err := syscall.ParseSocketControlMessage(oob[:oobn])
	if err != nil || len(messages) != 1 {
		return
	}
	fds, err := syscall.ParseUnixRights(&messages[0])
	if err != nil || len(fds) != 1 {
		for _, fd := range fds {
			syscall.Close(fd)
		}
		return
	}
	if _, err = fmt.Fprintf(connection, "%d\n", fds[0]); err != nil {
		syscall.Close(fds[0])
	}
}

// The socket is abstract, so anyone could connect; only the app itself may hand over a TUN.
func sameUID(connection *net.UnixConn) bool {
	raw, err := connection.SyscallConn()
	if err != nil {
		return false
	}
	same := false
	_ = raw.Control(func(fd uintptr) {
		credentials, err := syscall.GetsockoptUcred(int(fd), syscall.SOL_SOCKET, syscall.SO_PEERCRED)
		same = err == nil && int(credentials.Uid) == os.Getuid()
	})
	return same
}
