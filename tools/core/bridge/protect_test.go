package mihomodbridge

import (
	"errors"
	"net"
	"os"
	"strconv"
	"syscall"
	"testing"
	"time"
)

func TestProtectDescriptorAndRejection(t *testing.T) {
	for _, accepted := range []bool{true, false} {
		name := "mihomod-test-" + strconv.Itoa(os.Getpid()) + "-" + strconv.FormatInt(time.Now().UnixNano(), 10)
		server, err := net.ListenUnix("unix", &net.UnixAddr{Name: "\x00" + name, Net: "unix"})
		if err != nil {
			t.Fatal(err)
		}
		done := make(chan error, 1)
		go func() {
			conn, err := server.AcceptUnix()
			if err != nil {
				done <- err
				return
			}
			defer conn.Close()
			var data [1]byte
			control := make([]byte, syscall.CmsgSpace(4))
			_, count, _, _, err := conn.ReadMsgUnix(data[:], control)
			if err != nil {
				done <- err
				return
			}
			messages, err := syscall.ParseSocketControlMessage(control[:count])
			if err != nil {
				done <- err
				return
			}
			fds, err := syscall.ParseUnixRights(&messages[0])
			if err != nil {
				done <- err
				return
			}
			for _, fd := range fds {
				var stat syscall.Stat_t
				err = syscall.Fstat(fd, &stat)
				syscall.Close(fd)
			}
			ack := byte(0)
			if accepted {
				ack = 1
			}
			conn.Write([]byte{ack})
			done <- err
		}()
		socket, err := net.ListenPacket("udp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		raw, _ := socket.(*net.UDPConn).SyscallConn()
		err = SocketHook(name)("udp", "", raw)
		socket.Close()
		server.Close()
		if (err == nil) != accepted {
			t.Fatalf("accept=%v, error=%v", accepted, err)
		}
		if err := <-done; err != nil {
			t.Fatal(err)
		}
	}
}

// serveProtect acknowledges every request on listener until it is closed.
func serveProtect(listener net.Listener) {
	for {
		conn, err := listener.Accept()
		if err != nil {
			return
		}
		// Queued filler connections never send, so each request gets its own goroutine.
		go func() {
			defer conn.Close()
			var data [1]byte
			control := make([]byte, syscall.CmsgSpace(4))
			_, count, _, _, err := conn.(*net.UnixConn).ReadMsgUnix(data[:], control)
			if err != nil {
				return
			}
			if messages, err := syscall.ParseSocketControlMessage(control[:count]); err == nil && len(messages) == 1 {
				if fds, err := syscall.ParseUnixRights(&messages[0]); err == nil {
					for _, fd := range fds {
						syscall.Close(fd)
					}
				}
			}
			conn.Write([]byte{1})
		}()
	}
}

func protectTarget(t *testing.T) syscall.RawConn {
	t.Helper()
	socket, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { socket.Close() })
	raw, _ := socket.(*net.UDPConn).SyscallConn()
	return raw
}

func TestProtectRetriesFullBacklog(t *testing.T) {
	name := "mihomod-backlog-" + strconv.Itoa(os.Getpid()) + "-" + strconv.FormatInt(time.Now().UnixNano(), 10)
	fd, err := syscall.Socket(syscall.AF_UNIX, syscall.SOCK_STREAM, 0)
	if err != nil {
		t.Fatal(err)
	}
	if err = syscall.Bind(fd, &syscall.SockaddrUnix{Name: "@" + name}); err != nil {
		t.Fatal(err)
	}
	if err = syscall.Listen(fd, 0); err != nil {
		t.Fatal(err)
	}
	file := os.NewFile(uintptr(fd), name)
	listener, err := net.FileListener(file)
	file.Close()
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	// Fill the backlog until a non-blocking connect reports EAGAIN, as a busy protector would.
	var queued []net.Conn
	defer func() {
		for _, conn := range queued {
			conn.Close()
		}
	}()
	for {
		conn, err := net.Dial("unix", "\x00"+name)
		if err != nil {
			if !errors.Is(err, syscall.EAGAIN) {
				t.Fatal("expected a full backlog, got", err)
			}
			break
		}
		queued = append(queued, conn)
		if len(queued) > 64 {
			t.Fatal("backlog never filled")
		}
	}
	started := time.Now()
	go func() {
		time.Sleep(150 * time.Millisecond)
		serveProtect(listener)
	}()
	if err = SocketHook(name)("udp", "", protectTarget(t)); err != nil {
		t.Fatal("full backlog not retried:", err)
	}
	if time.Since(started) < 100*time.Millisecond {
		t.Fatal("protected before the backlog drained")
	}
}

func TestProtectRetryIsBounded(t *testing.T) {
	name := "mihomod-late-" + strconv.Itoa(os.Getpid()) + "-" + strconv.FormatInt(time.Now().UnixNano(), 10)
	started := time.Now()
	if err := SocketHook(name)("udp", "", protectTarget(t)); err == nil || !errors.Is(err, syscall.ECONNREFUSED) {
		t.Fatal("missing protector not reported:", err)
	}
	if elapsed := time.Since(started); elapsed < protectRetryBudget/2 || elapsed > protectRetryBudget+time.Second {
		t.Fatal("unexpected retry duration", elapsed)
	}
	// A protector that appears within the budget is used.
	go func() {
		time.Sleep(100 * time.Millisecond)
		listener, err := net.Listen("unix", "\x00"+name)
		if err == nil {
			time.AfterFunc(time.Second, func() { listener.Close() })
			serveProtect(listener)
		}
	}()
	if err := SocketHook(name)("udp", "", protectTarget(t)); err != nil {
		t.Fatal("late protector not retried:", err)
	}
}
