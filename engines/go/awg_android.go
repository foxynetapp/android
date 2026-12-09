package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"fmt"
	"log"
	"os"
	"sync"
	"unsafe"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	awgtun "github.com/amnezia-vpn/amneziawg-go/tun"
	"golang.org/x/sys/unix"
)

// awgLogger writes AmneziaWG's log to the engines' log file (Android has no useful stdout).
func awgLogger(level int) *device.Logger {
	l := device.NewLogger(level, "amneziawg: ")
	if logPath == "" {
		return l
	}
	f, err := os.OpenFile(logPath, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0o600)
	if err != nil {
		return l
	}
	lg := log.New(f, "amneziawg: ", log.LstdFlags)
	out := func(format string, args ...any) { lg.Printf(format, args...) }
	if level >= device.LogLevelVerbose {
		l.Verbosef = out
	}
	l.Errorf = out
	return l
}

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
