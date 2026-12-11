package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"fmt"
	"net"
	"sync"
	"time"
	"unsafe"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	"github.com/amnezia-vpn/amneziawg-go/tun/netstack"
	"golang.org/x/sys/unix"
)

// awgLogger: AmneziaWG logs to stdout, which the app reads into its log.
func awgLogger(level int) *device.Logger { return device.NewLogger(level, "amneziawg: ") }

// engine_awg_start_fd runs AmneziaWG (or WireGuard) on the VpnService TUN fd (ownership passes here) with the
// UAPI text uapi (foxy-ffi's wg_runner). Its UDP sockets are protected so they leave outside the tunnel.
// Returns a handle (stop it with engine_stop), or -1.
//
//export engine_awg_start_fd
func engine_awg_start_fd(fd C.int, uapi *C.char, n C.int) C.longlong {
	cfg := string(C.GoBytes(unsafe.Pointer(uapi), n))
	t, _, err := awgtun.CreateUnmonitoredTUNFromFD(int(fd))
	if err != nil {
		unix.Close(int(fd))
		return fail(fmt.Errorf("open the VPN interface: %w", err))
	}
	bind := conn.NewDefaultBind()
	dev := device.NewDevice(t, bind, awgLogger(device.LogLevelError))
	if err := dev.IpcSet(cfg); err != nil {
		dev.Close()
		return fail(fmt.Errorf("configure AmneziaWG: %w", err))
	}
	if err := dev.Up(); err != nil {
		dev.Close()
		return fail(fmt.Errorf("bring AmneziaWG up: %w", err))
	}
	// The caller protects the UDP sockets after this returns (engine_awg_socket), as wireguard-android does:
	// protect from inside this call was refused for the bound socket on Android 13.
	h := keep(awgInstance{dev})
	awgBinds.Store(int64(h), bind)
	return h
}

// Limitation: entries outlive their instance (a few bytes per connect); drop them in Close when that matters
var awgBinds sync.Map // handle -> conn.Bind, for engine_awg_socket

// engine_awg_socket: the fd of an AmneziaWG/WireGuard instance's UDP socket (v6 = 0: IPv4, 1: IPv6), for
// VpnService.protect, or -1 when there is none.
//
//export engine_awg_socket
func engine_awg_socket(h C.longlong, v6 C.int) C.int {
	b, ok := awgBinds.Load(int64(h))
	if !ok {
		return -1
	}
	p, ok := b.(conn.PeekLookAtSocketFd)
	if !ok {
		return -1
	}
	peek := p.PeekLookAtSocketFd4
	if v6 != 0 {
		peek = p.PeekLookAtSocketFd6
	}
	fd, err := peek()
	if err != nil {
		return -1
	}
	return C.int(fd)
}

// engine_awg_measure: real delay through an AmneziaWG (or WireGuard) server without a VPN interface: the device
// runs on a userspace netstack with the tunnel's addresses and DNS servers, its UDP sockets kept outside the
// tunnel, and the GETs dial through the netstack (realDelay, warmMs and followMs as engine_measure_batch).
// Returns ms, or -1 (see engine_last_error). The device is closed before return.
//
//export engine_awg_measure
func engine_awg_measure(uapi *C.char, n C.int, addrs, dns *C.char, mtu C.int, url *C.char, warmMs, followMs C.int) C.longlong {
	tdev, tnet, err := netstack.CreateNetTUN(parseAddrs(C.GoString(addrs)), parseAddrs(C.GoString(dns)), int(mtu))
	if err != nil {
		return fail(fmt.Errorf("netstack: %w", err))
	}
	bind := conn.NewDefaultBind()
	dev := device.NewDevice(tdev, bind, awgLogger(device.LogLevelError))
	defer dev.Close()
	if err := dev.IpcSet(string(C.GoBytes(unsafe.Pointer(uapi), n))); err != nil {
		return fail(fmt.Errorf("configure AmneziaWG: %w", err))
	}
	if err := dev.Up(); err != nil {
		return fail(fmt.Errorf("bring AmneziaWG up: %w", err))
	}
	if p, ok := bind.(conn.PeekLookAtSocketFd); ok {
		for _, peek := range []func() (int, error){p.PeekLookAtSocketFd4, p.PeekLookAtSocketFd6} {
			if s, err := peek(); err == nil && s >= 0 {
				if err := protect(s); err != nil {
					return fail(err)
				}
			}
		}
	}
	dial := func(ctx context.Context, addr string) (net.Conn, error) { return tnet.DialContext(ctx, "tcp", addr) }
	d, err := realDelay(context.Background(), dial, C.GoString(url), time.Duration(warmMs)*time.Millisecond, time.Duration(followMs)*time.Millisecond)
	if err != nil {
		return fail(err)
	}
	return C.longlong(max(d.Milliseconds(), 1))
}
