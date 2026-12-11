// Android glue: sing-box gets the VpnService tun through a platform interface, every outbound socket of
// sing-box and Xray goes through VpnService.protect, and the default network comes from Kotlin
// (ConnectivityManager), because apps may not read routes over netlink on Android 11+.
package main

/*
#cgo LDFLAGS: -landroid
#include <stdlib.h>
#include <errno.h>
#include <android/multinetwork.h>
static int bind_network(long long h, int fd) { return android_setsocknetwork((net_handle_t)h, fd) == 0 ? 0 : errno; }
typedef int (*foxy_protect_fn)(int fd);
typedef int (*foxy_open_tun_fn)(const char *options_json);
static int call_protect(foxy_protect_fn f, int fd) { return f(fd); }
static int call_open_tun(foxy_open_tun_fn f, const char *s) { return f(s); }
*/
import "C"

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"runtime"
	"runtime/debug"
	"strings"
	"sync"
	"syscall"
	"unsafe"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/option"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"github.com/sagernet/sing/common/logger"
	"github.com/sagernet/sing/common/x/list"
	"github.com/sagernet/sing/service"
	"github.com/xtls/xray-core/transport/internet"
	"golang.org/x/sys/unix"
)

var (
	hostMu   sync.Mutex
	protectF C.foxy_protect_fn
	openTunF C.foxy_open_tun_fn
	monitor  = &ifMonitor{}
)

// protect keeps a socket out of the tunnel. First natively: bound to the underlying network (the VPN owner may
// pick any network), with no call into the JVM; the Kotlin callback (VpnService.protect, through JNA) only when
// that fails or no network is known. The callback alone failed silently on Xray's threads after a switch.
func protect(fd int) error {
	hostMu.Lock()
	f, h := protectF, netHandle
	hostMu.Unlock()
	if f == nil {
		return nil // no VPN service, no tunnel: nothing to keep sockets out of (latency tests while disconnected)
	}
	var bindErr C.int
	if h != 0 {
		if bindErr = C.bind_network(C.longlong(h), C.int(fd)); bindErr == 0 {
			return nil
		}
	}
	if C.call_protect(f, C.int(fd)) == 0 {
		return fmt.Errorf("VpnService.protect failed (binding to network %d: errno %d)", h, int(bindErr))
	}
	return nil
}

var netHandle int64 // the underlying network's handle (Network.getNetworkHandle), 0 = none

// engine_set_underlying_network: the handle of the network sockets leave by (0 = none known).
//
//export engine_set_underlying_network
func engine_set_underlying_network(h C.longlong) {
	hostMu.Lock()
	netHandle = int64(h)
	hostMu.Unlock()
}

func protectRaw(_, _ string, c syscall.RawConn) error {
	var err error
	if cerr := c.Control(func(fd uintptr) { err = protect(int(fd)) }); cerr != nil {
		return cerr
	}
	return err
}

// engine_set_host registers Kotlin's callbacks: protect(fd) returns 1 on success; open_tun(options JSON)
// builds the VpnService interface and returns its detached fd (ownership passes to Go), or -1.
//
//export engine_set_host
func engine_set_host(p C.foxy_protect_fn, o C.foxy_open_tun_fn) {
	hostMu.Lock()
	first := protectF == nil
	protectF, openTunF = p, o
	hostMu.Unlock()
	if first {
		internet.RegisterDialerController(protectRaw)
		internet.RegisterListenerController(protectRaw)
	}
}

// engine_set_default_interface: the default (underlying) network changed; name "" = none. addrs is a
// comma-separated list of prefixes (LinkProperties' link addresses): apps can't read them over netlink.
//
//export engine_set_default_interface
func engine_set_default_interface(name *C.char, mtu C.int, addrs *C.char) {
	monitor.set(C.GoString(name), int(mtu), C.GoString(addrs))
}

// ifIndex asks the kernel by ioctl (allowed for apps, unlike netlink).
func ifIndex(name string) int {
	fd, err := unix.Socket(unix.AF_INET, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, 0)
	if err != nil {
		return 0
	}
	defer unix.Close(fd)
	ifr, err := unix.NewIfreq(name)
	if err != nil || unix.IoctlIfreq(fd, unix.SIOCGIFINDEX, ifr) != nil {
		return 0
	}
	return int(ifr.Uint32())
}

// engine_crash_to: a fatal Go error (an unrecovered panic) is also written to path. Its stderr copy goes to the
// app's log pipe, whose reader dies with the process before it reads it; the app reads path at its next start.
//
//export engine_crash_to
func engine_crash_to(path *C.char) {
	if f, err := os.OpenFile(C.GoString(path), os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600); err == nil {
		_ = debug.SetCrashOutput(f, debug.CrashOptions{})
		f.Close()
	}
}

func tid() int { return unix.Gettid() }

// fillStdio keeps fds 0-2 taken by /dev/null. sing-box's userspace endpoints (WireGuard, OpenVPN) close a zero
// fd when they stop: fd 0 then went to the next VPN interface, which sing-tun reads as "no fd" (it opened
// /dev/tun and failed), or to the GPU driver, whose fd was then closed under it (fdsan abort).
// Limitation: refills after the fact; a stop racing a GPU allocation can still lose fd 0. Upgrade: fix the close upstream.
func fillStdio() {
	for {
		fd, err := unix.Open("/dev/null", unix.O_RDWR|unix.O_CLOEXEC, 0)
		if err != nil {
			return
		}
		if fd > 2 {
			unix.Close(fd)
			return
		}
	}
}

func platformContext(ctx context.Context) context.Context {
	return service.ContextWith[adapter.PlatformInterface](ctx, &platform{})
}

// tunRequest is what Kotlin needs for VpnService.Builder.
type tunRequest struct {
	Inet4  []string `json:"inet4"`
	Inet6  []string `json:"inet6"`
	MTU    uint32   `json:"mtu"`
	Routes []string `json:"routes"`
	DNS    []string `json:"dns"`
}

// platform implements what sing-box asks of a mobile host; every Use* answer it doesn't support is false,
// so the embedded nil interface is never reached.
type platform struct{ adapter.PlatformInterface }

func (*platform) UsePlatformAutoDetectInterfaceControl() bool            { return true }
func (*platform) AutoDetectInterfaceControl(fd int) error                { return protect(fd) }
func (*platform) UsePlatformInterface() bool                             { return true }
func (*platform) ProcessPlatformOptions(option.TunPlatformOptions) error { return nil }
func (*platform) UsePlatformDefaultInterfaceMonitor() bool               { return true }
func (*platform) UsePlatformNetworkInterfaces() bool                     { return true }
func (*platform) UnderNetworkExtension() bool                            { return false }
func (*platform) NetworkExtensionIncludeAllNetworks() bool               { return false }
func (*platform) ClearDNSCache()                                         {}
func (*platform) RequestPermissionForWIFIState() error                   { return nil }
func (*platform) ReadWIFIState(context.Context) adapter.WIFIState        { return adapter.WIFIState{} }
func (*platform) UsePlatformConnectionOwnerFinder() bool                 { return false }
func (*platform) UsePlatformWIFIMonitor() bool                           { return false }
func (*platform) UsePlatformNotification() bool                          { return false }
func (*platform) UsePlatformNeighborResolver() bool                      { return false }
func (*platform) UsePlatformShell() bool                                 { return false }
func (*platform) UsePlatformBridge() bool                                { return false }
func (*platform) TailscaleHostname() string                              { return "" }
func (*platform) MyInterfaceAddress() []netip.Addr                       { return nil }

// Initialize hands over the running box's network manager: the monitor refreshes its interface list.
func (*platform) Initialize(nm adapter.NetworkManager) error {
	monitor.mu.Lock()
	monitor.nm = nm
	monitor.mu.Unlock()
	return nil
}

func (*platform) CreateDefaultInterfaceMonitor(logger.Logger) tun.DefaultInterfaceMonitor {
	return monitor
}

func (*platform) NetworkInterfaces() ([]adapter.NetworkInterface, error) {
	if i := monitor.DefaultInterface(); i != nil {
		return []adapter.NetworkInterface{{Interface: *i}}, nil
	}
	return nil, nil
}

func (*platform) OpenInterface(options *tun.Options, _ option.TunPlatformOptions) (tun.Tun, error) {
	routes, err := options.BuildAutoRouteRanges(false)
	if err != nil {
		return nil, err
	}
	req := tunRequest{MTU: options.MTU}
	for _, p := range options.Inet4Address {
		req.Inet4 = append(req.Inet4, p.String())
	}
	for _, p := range options.Inet6Address {
		req.Inet6 = append(req.Inet6, p.String())
	}
	for _, p := range routes {
		req.Routes = append(req.Routes, p.String())
	}
	for _, a := range options.DNSAddress {
		req.DNS = append(req.DNS, a.String())
	}
	data, _ := json.Marshal(req)
	fillStdio() // the VPN interface must never get fd 0 (sing-tun reads 0 as "none")
	hostMu.Lock()
	f := openTunF
	hostMu.Unlock()
	if f == nil {
		return nil, errors.New("no host registered (engine_set_host)")
	}
	cs := C.CString(string(data))
	fd := int(C.call_open_tun(f, cs))
	C.free(unsafe.Pointer(cs))
	// 0 is what JNA returns when the Kotlin callback was garbage-collected; a real tun fd is never 0 (stdin).
	if fd <= 0 {
		return nil, fmt.Errorf("VpnService.Builder.establish failed (fd %d)", fd)
	}
	if ifr, err := unix.NewIfreq(""); err == nil && unix.IoctlIfreq(fd, unix.TUNGETIFF, ifr) == nil {
		options.Name = ifr.Name()
	}
	options.InterfaceMonitor.RegisterMyInterface(options.Name)
	options.FileDescriptor = fd
	t, err := tun.New(*options)
	if err != nil {
		unix.Close(fd) // else the established VPN interface stays up and blackholes the device
	}
	return t, err
}

// ifMonitor is the default-network monitor Kotlin feeds through engine_set_default_interface.
type ifMonitor struct {
	mu        sync.Mutex
	current   *control.Interface
	nm        adapter.NetworkManager
	callbacks list.List[tun.DefaultInterfaceUpdateCallback]
	mine      []string
}

func (m *ifMonitor) set(name string, mtu int, addrs string) {
	var i *control.Interface
	if name != "" {
		i = &control.Interface{Name: name, Index: ifIndex(name), MTU: mtu, Flags: net.FlagUp | net.FlagMulticast}
		for _, a := range strings.Split(addrs, ",") {
			if p, err := netip.ParsePrefix(a); err == nil {
				i.Addresses = append(i.Addresses, p)
			}
		}
	}
	m.mu.Lock()
	m.current = i
	nm := m.nm
	cur := m.current
	var cbs []tun.DefaultInterfaceUpdateCallback
	for e := m.callbacks.Front(); e != nil; e = e.Next() {
		cbs = append(cbs, e.Value)
	}
	m.mu.Unlock()
	if nm != nil {
		_ = nm.UpdateInterfaces() // sing-box only dials over interfaces in this list
	}
	for _, cb := range cbs {
		cb(cur, 0)
	}
}

// Start runs when a box starts: the interface may already be known, so fill sing-box's list now.
func (m *ifMonitor) Start() error {
	m.mu.Lock()
	nm := m.nm
	m.mu.Unlock()
	if nm != nil {
		return nm.UpdateInterfaces()
	}
	return nil
}

func (m *ifMonitor) Close() error             { return nil }
func (m *ifMonitor) OverrideAndroidVPN() bool { return false }
func (m *ifMonitor) AndroidVPNEnabled() bool  { return false }

func (m *ifMonitor) DefaultInterface() *control.Interface {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.current
}

func (m *ifMonitor) RegisterCallback(cb tun.DefaultInterfaceUpdateCallback) *list.Element[tun.DefaultInterfaceUpdateCallback] {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.callbacks.PushBack(cb)
}

func (m *ifMonitor) UnregisterCallback(e *list.Element[tun.DefaultInterfaceUpdateCallback]) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.callbacks.Remove(e)
}

func (m *ifMonitor) RegisterMyInterface(name string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.mine = append(m.mine, name)
}

func (m *ifMonitor) MyInterfaces() []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	return append([]string(nil), m.mine...)
}

// openTunFromHost calls Kotlin's open_tun with spec and returns the fd, or -1.
func openTunFromHost(spec string) int {
	hostMu.Lock()
	f := openTunF
	hostMu.Unlock()
	if f == nil {
		return -1
	}
	cs := C.CString(spec)
	defer C.free(unsafe.Pointer(cs))
	return int(C.call_open_tun(f, cs))
}

// engine_set_asset_dir points Xray at the folder holding `<sha256>.dat` geo files (Go keeps
// its own copy of the environment, so the variable must be changed from Go).
//
//export engine_set_asset_dir
func engine_set_asset_dir(path *C.char) {
	os.Setenv("XRAY_LOCATION_ASSET", C.GoString(path))
}

// engine_set_xray_tun_fd hands Xray's own TUN inbound the VpnService interface (Xray reads "xray.tun.fd").
// Engine per server: Xray runs its own TUN on servers only it can carry.
//
//export engine_set_xray_tun_fd
func engine_set_xray_tun_fd(fd C.int) {
	os.Setenv("xray.tun.fd", fmt.Sprint(int(fd)))
}

// engine_dump_goroutines writes every goroutine's stack to stderr (the app's log): when a stopped engine's VPN
// interface stays up, it shows which goroutine still holds the tun.
//
//export engine_dump_goroutines
func engine_dump_goroutines() {
	buf := make([]byte, 4<<20)
	os.Stderr.Write(buf[:runtime.Stack(buf, true)])
}
