package main

// The L3 bridge (routed L3 servers on Android, where an app has one VPN interface): the L3 engine runs on a gVisor
// netstack holding the tunnel's address, and a SOCKS5 server on 127.0.0.1 dials through that netstack. sing-box owns
// the VPN interface and routes; its "tunnel" exit is a socks outbound to the bridge (core's Slots.l3_bridge).
//
// Packet engines (openvpn3, the system VPN clients) get one end of a datagram socketpair as their "tun"; AmneziaWG and
// WireGuard run on the netstack device directly. The SOCKS server asks for the per-attempt username and password
// (RFC 1929), and each UDP association gets its own relay socket that serves only its first sender, so no other app
// on the device can use the tunnel.

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"crypto/subtle"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	"github.com/amnezia-vpn/amneziawg-go/tun"
	"github.com/amnezia-vpn/amneziawg-go/tun/netstack"
)

type l3Bridge struct {
	dev        tun.Device
	nst        *netstack.Net
	sock       *os.File       // our end of the socketpair (packet engines), else nil
	awg        *device.Device // AmneziaWG / WireGuard on the netstack, else nil
	ln         net.Listener
	user, pass []byte
	once       sync.Once
}

var pending sync.Map // handle -> the packet engine's fd, taken once

func (b *l3Bridge) Close() error {
	b.once.Do(func() {
		b.ln.Close()
		if b.sock != nil {
			b.sock.Close()
		}
		// gVisor's stack close waits for its endpoints (live relayed connections): never block the caller on it
		go func() {
			if b.awg != nil {
				b.awg.Close() // closes dev
			} else {
				b.dev.Close()
			}
		}()
	})
	return nil
}

func parseAddrs(s string) (out []netip.Addr) {
	for _, f := range strings.Split(s, ",") {
		if a, err := netip.ParseAddr(strings.TrimSpace(strings.Split(f, "/")[0])); err == nil {
			out = append(out, a)
		}
	}
	return
}

// newBridge: the netstack and the SOCKS5 listener on 127.0.0.1:port (the port core put in the plan).
func newBridge(addrs, dns string, mtu, port int, user, pass string) (*l3Bridge, error) {
	if user == "" || pass == "" {
		return nil, errors.New("l3 bridge: no account")
	}
	dev, nst, err := netstack.CreateNetTUN(parseAddrs(addrs), parseAddrs(dns), mtu)
	if err != nil {
		return nil, fmt.Errorf("netstack: %w", err)
	}
	ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		dev.Close()
		return nil, fmt.Errorf("l3 bridge: %w", err)
	}
	return &l3Bridge{dev: dev, nst: nst, ln: ln, user: []byte(user), pass: []byte(pass)}, nil
}

// engine_l3_bridge_start: a bridge for a packet engine. addrs and dns are CSVs of the tunnel's addresses and DNS
// servers. Returns a handle; engine_l3_bridge_fd gives the engine's end of the socketpair.
//
//export engine_l3_bridge_start
func engine_l3_bridge_start(addrs, dns *C.char, mtu, port C.int, user, pass *C.char) C.longlong {
	b, err := newBridge(C.GoString(addrs), C.GoString(dns), int(mtu), int(port), C.GoString(user), C.GoString(pass))
	if err != nil {
		return fail(err)
	}
	fds, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_DGRAM, 0)
	if err != nil {
		b.ln.Close()
		b.dev.Close()
		return fail(err)
	}
	if b.sock, err = pollable(fds[0], "l3"); err != nil { // see pollable: Close must end pumpIn's Read
		syscall.Close(fds[1])
		b.ln.Close()
		b.dev.Close()
		return fail(err)
	}
	go b.pumpIn()
	go b.pumpOut()
	go b.serveTCP()
	h := keep(b)
	pending.Store(int64(h), fds[1])
	return h
}

//export engine_l3_bridge_fd
func engine_l3_bridge_fd(h C.longlong) C.int {
	if v, ok := pending.LoadAndDelete(int64(h)); ok {
		return C.int(v.(int))
	}
	return -1
}

// engine_awg_bridge_start runs AmneziaWG (or WireGuard, UAPI text uapi) on a bridge's netstack: no socketpair, no
// VPN interface of its own. Its UDP sockets are protected so they leave outside the tunnel.
//
//export engine_awg_bridge_start
func engine_awg_bridge_start(uapi *C.char, n C.int, addrs, dns *C.char, mtu, port C.int, user, pass *C.char) C.longlong {
	b, err := newBridge(C.GoString(addrs), C.GoString(dns), int(mtu), int(port), C.GoString(user), C.GoString(pass))
	if err != nil {
		return fail(err)
	}
	bind := conn.NewDefaultBind()
	b.awg = device.NewDevice(b.dev, bind, awgLogger(device.LogLevelError))
	if err := b.awg.IpcSet(string(C.GoBytes(unsafe.Pointer(uapi), n))); err != nil {
		b.Close()
		return fail(fmt.Errorf("configure AmneziaWG: %w", err))
	}
	if err := b.awg.Up(); err != nil {
		b.Close()
		return fail(fmt.Errorf("bring AmneziaWG up: %w", err))
	}
	if p, ok := bind.(conn.PeekLookAtSocketFd); ok {
		for _, peek := range []func() (int, error){p.PeekLookAtSocketFd4, p.PeekLookAtSocketFd6} {
			if s, err := peek(); err == nil && s >= 0 {
				if err := protect(s); err != nil {
					b.Close()
					return fail(err)
				}
			}
		}
	}
	go b.serveTCP()
	return keep(awgBridge{b})
}

// awgBridge answers engine_awg_handshaken like a plain AmneziaWG instance.
type awgBridge struct{ *l3Bridge }

func (a awgBridge) device() *device.Device { return a.awg }

// the packet engine -> netstack
func (b *l3Bridge) pumpIn() {
	buf := make([]byte, 65536)
	bufs := [][]byte{nil}
	for {
		n, err := b.sock.Read(buf[16:])
		if err != nil {
			return
		}
		bufs[0] = buf[:16+n]
		if _, err := b.dev.Write(bufs, 16); err != nil {
			return
		}
	}
}

// netstack -> the packet engine
func (b *l3Bridge) pumpOut() {
	bufs := [][]byte{make([]byte, 65536)}
	sizes := []int{0}
	for {
		n, err := b.dev.Read(bufs, sizes, 0)
		if err != nil {
			return
		}
		for i := 0; i < n; i++ {
			if _, err := b.sock.Write(bufs[i][:sizes[i]]); err != nil {
				return
			}
		}
	}
}

func socksAddr(r io.Reader) (string, error) {
	var t [1]byte
	if _, err := io.ReadFull(r, t[:]); err != nil {
		return "", err
	}
	var host string
	switch t[0] {
	case 1:
		var a [4]byte
		if _, err := io.ReadFull(r, a[:]); err != nil {
			return "", err
		}
		host = netip.AddrFrom4(a).String()
	case 4:
		var a [16]byte
		if _, err := io.ReadFull(r, a[:]); err != nil {
			return "", err
		}
		host = netip.AddrFrom16(a).String()
	case 3:
		var l [1]byte
		if _, err := io.ReadFull(r, l[:]); err != nil {
			return "", err
		}
		d := make([]byte, l[0])
		if _, err := io.ReadFull(r, d); err != nil {
			return "", err
		}
		host = string(d)
	default:
		return "", errors.New("socks: address type")
	}
	var p [2]byte
	if _, err := io.ReadFull(r, p[:]); err != nil {
		return "", err
	}
	return net.JoinHostPort(host, fmt.Sprint(binary.BigEndian.Uint16(p[:]))), nil
}

func (b *l3Bridge) serveTCP() {
	for {
		c, err := b.ln.Accept()
		if err != nil {
			return
		}
		go b.handle(c)
	}
}

// auth runs the SOCKS5 greeting with username/password (RFC 1929); anything else is refused.
func (b *l3Bridge) auth(c net.Conn) bool {
	var h [2]byte
	if _, err := io.ReadFull(c, h[:]); err != nil || h[0] != 5 {
		return false
	}
	methods := make([]byte, h[1])
	if _, err := io.ReadFull(c, methods); err != nil || !strings.ContainsRune(string(methods), 2) {
		c.Write([]byte{5, 0xff})
		return false
	}
	c.Write([]byte{5, 2})
	read := func() []byte {
		var l [1]byte
		if _, err := io.ReadFull(c, l[:]); err != nil {
			return nil
		}
		v := make([]byte, l[0])
		if _, err := io.ReadFull(c, v); err != nil {
			return nil
		}
		return v
	}
	var ver [1]byte
	if _, err := io.ReadFull(c, ver[:]); err != nil || ver[0] != 1 {
		return false
	}
	u, p := read(), read()
	ok := subtle.ConstantTimeCompare(u, b.user)&subtle.ConstantTimeCompare(p, b.pass) == 1
	if !ok {
		c.Write([]byte{1, 1})
		return false
	}
	c.Write([]byte{1, 0})
	return true
}

func (b *l3Bridge) handle(c net.Conn) {
	defer c.Close()
	c.SetDeadline(time.Now().Add(10 * time.Second))
	if !b.auth(c) {
		return
	}
	var r [3]byte
	if _, err := io.ReadFull(c, r[:]); err != nil {
		return
	}
	addr, err := socksAddr(c)
	if err != nil {
		return
	}
	c.SetDeadline(time.Time{})
	reply := func(code byte, port int) { c.Write([]byte{5, code, 0, 1, 127, 0, 0, 1, byte(port >> 8), byte(port)}) }
	switch r[1] {
	case 1: // CONNECT
		ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		up, err := b.nst.DialContext(ctx, "tcp", addr)
		cancel()
		if err != nil {
			reply(5, 0)
			return
		}
		defer up.Close()
		reply(0, 0)
		// a client that finished sending still reads the answer: pass its half-close on, don't close
		go func() {
			io.Copy(up, c)
			if cw, ok := up.(interface{ CloseWrite() error }); ok {
				cw.CloseWrite()
			} else {
				up.Close()
			}
		}()
		io.Copy(c, up)
	case 3: // UDP ASSOCIATE: a relay of its own, alive while this connection is
		udp, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if err != nil {
			reply(1, 0)
			return
		}
		defer udp.Close()
		reply(0, udp.LocalAddr().(*net.UDPAddr).Port)
		go b.relayUDP(udp)
		io.Copy(io.Discard, c)
	default:
		reply(7, 0)
	}
}

// relayUDP relays SOCKS5 UDP datagrams through the netstack, one netstack socket per destination. The first sender
// owns the relay: datagrams from any other address are dropped.
func (b *l3Bridge) relayUDP(udp *net.UDPConn) {
	var mu sync.Mutex
	conns := map[string]net.Conn{}
	defer func() {
		mu.Lock()
		for _, c := range conns {
			c.Close()
		}
		mu.Unlock()
	}()
	var owner *net.UDPAddr
	buf := make([]byte, 65536)
	for {
		n, client, err := udp.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if owner == nil {
			owner = client
		} else if !owner.IP.Equal(client.IP) || owner.Port != client.Port {
			continue
		}
		if n < 4 || buf[2] != 0 {
			continue // fragments aren't supported
		}
		hdrR := &countReader{b: buf[3:n]}
		dst, err := socksAddr(hdrR)
		if err != nil {
			continue
		}
		hdr := append([]byte{}, buf[:3+hdrR.n]...)
		payload := append([]byte{}, buf[3+hdrR.n:n]...)
		mu.Lock()
		up := conns[dst]
		mu.Unlock()
		if up == nil {
			if up, err = b.nst.Dial("udp", dst); err != nil {
				continue
			}
			mu.Lock()
			conns[dst] = up
			mu.Unlock()
			go func(up net.Conn, dst string, hdr []byte) {
				rb := make([]byte, 65536)
				for {
					up.SetReadDeadline(time.Now().Add(2 * time.Minute))
					m, err := up.Read(rb)
					if err != nil {
						mu.Lock()
						delete(conns, dst)
						mu.Unlock()
						up.Close()
						return
					}
					udp.WriteToUDP(append(append([]byte{}, hdr...), rb[:m]...), owner)
				}
			}(up, dst, hdr)
		}
		up.Write(payload)
	}
}

type countReader struct {
	b []byte
	n int
}

func (r *countReader) Read(p []byte) (int, error) {
	if r.n >= len(r.b) {
		return 0, io.EOF
	}
	m := copy(p, r.b[r.n:])
	r.n += m
	return m, nil
}
