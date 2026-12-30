package common

import (
	"context"
	"errors"
	"net"
	"os"
	"strings"
	"syscall"
	"time"
)

// The host app passes these when it runs the client under its own VPN
const (
	protectEnv = "TURNABLE_PROTECT"  // abstract unix socket that takes socket fds out of the VPN
	dnsFileEnv = "TURNABLE_DNS_FILE" // file with DNS servers of the underlying network, one per line
)

// ProtectControl hands a new socket to the host app so that its traffic bypasses the VPN
func ProtectControl(_, address string, c syscall.RawConn) error {
	name := os.Getenv(protectEnv)
	if name == "" {
		return nil
	}
	if host, _, err := net.SplitHostPort(address); err == nil {
		if ip := net.ParseIP(host); ip != nil && ip.IsLoopback() {
			return nil
		}
	}

	var protectErr error
	if err := c.Control(func(fd uintptr) { protectErr = protectFD(name, int(fd)) }); err != nil {
		return err
	}
	return protectErr
}

// protectFD sends fd over the unix socket and waits for a one byte verdict
func protectFD(name string, fd int) error {
	conn, err := net.DialTimeout("unix", "@"+name, 3*time.Second)
	if err != nil {
		return err
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(3 * time.Second))

	if _, _, err := conn.(*net.UnixConn).WriteMsgUnix([]byte{1}, syscall.UnixRights(fd), nil); err != nil {
		return err
	}
	reply := make([]byte, 1)
	if _, err := conn.Read(reply); err != nil {
		return err
	}
	if reply[0] != 1 {
		return errors.New("socket protect refused")
	}
	return nil
}

// ListenPacketProtected opens an outbound UDP socket outside of the VPN
func ListenPacketProtected(network string) (net.PacketConn, error) {
	lc := net.ListenConfig{Control: ProtectControl}
	return lc.ListenPacket(context.Background(), network, ":0")
}

// lookupHostDNS queries the DNS servers given by the host app, ok is false when there are none
func lookupHostDNS(host string) (ips []net.IP, ok bool, err error) {
	path := os.Getenv(dnsFileEnv)
	if path == "" {
		return nil, false, nil
	}
	data, _ := os.ReadFile(path)
	servers := append(strings.Fields(string(data)), "77.88.8.8")

	dialer := &net.Dialer{Timeout: 2 * time.Second, Control: ProtectControl}
	for _, server := range servers {
		r := &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			return dialer.DialContext(ctx, network, net.JoinHostPort(server, "53"))
		}}
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		ips, err = r.LookupIP(ctx, "ip", host)
		cancel()
		if err == nil && len(ips) > 0 {
			return ips, true, nil
		}
	}
	return nil, true, err
}
