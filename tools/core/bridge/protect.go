package mihomodbridge

import (
	"errors"
	"fmt"
	"io"
	"net"
	"syscall"
	"time"
)

// Only core outbound sockets use this hook. System-stack TCP listeners stay inside the VPN.
func SocketHook(name string) func(string, string, syscall.RawConn) error {
	return func(_, _ string, raw syscall.RawConn) error {
		var protectErr error
		if err := raw.Control(func(fd uintptr) { protectErr = protectFD(name, int(fd)) }); err != nil {
			return err
		}
		return protectErr
	}
}

// The Java side accepts one request at a time behind a small listen backlog, so a burst of
// dials can briefly see EAGAIN (queue full) or ECONNREFUSED; retry those within a bounded budget.
const protectRetryBudget = 2 * time.Second

func dialProtector(name string) (net.Conn, error) {
	deadline := time.Now().Add(protectRetryBudget)
	delay := 2 * time.Millisecond
	for {
		connection, err := net.DialTimeout("unix", "\x00"+name, 3*time.Second)
		if err == nil || !(errors.Is(err, syscall.EAGAIN) || errors.Is(err, syscall.ECONNREFUSED)) ||
			time.Now().Add(delay).After(deadline) {
			return connection, err
		}
		time.Sleep(delay)
		if delay < 100*time.Millisecond {
			delay *= 2
		}
	}
}

func protectFD(name string, fd int) error {
	connection, err := dialProtector(name)
	if err != nil {
		return fmt.Errorf("VPN socket protector unavailable: %w", err)
	}
	defer connection.Close()
	socket := connection.(*net.UnixConn)
	if err = socket.SetDeadline(time.Now().Add(3 * time.Second)); err != nil {
		return err
	}
	if _, _, err = socket.WriteMsgUnix([]byte{1}, syscall.UnixRights(fd), nil); err != nil {
		return err
	}
	var reply [1]byte
	if _, err = io.ReadFull(socket, reply[:]); err != nil {
		return err
	}
	if reply[0] != 1 {
		return fmt.Errorf("Android rejected VPN socket protection")
	}
	return nil
}
