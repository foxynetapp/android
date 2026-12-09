// libfoxyengines.so: Xray-core, sing-box and amneziawg-go in one Go runtime, driven over a tiny C ABI.
// Loaded in-process by the app (JNA): tunnels from FoxyVpnService, real-delay latency probes.
package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"sync"
	"time"
	"unsafe"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/include"
	"github.com/sagernet/sing-box/option"
	sjson "github.com/sagernet/sing/common/json"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
	xnet "github.com/xtls/xray-core/common/net"
	xcore "github.com/xtls/xray-core/core"
	_ "github.com/xtls/xray-core/main/distro/all"
)

type instance interface{ Close() error }

const (
	kindXray    = 1
	kindSingBox = 2
)

var (
	mu      sync.Mutex
	next    int64 = 1
	running       = map[int64]instance{}
	lastErr string
)

func fail(err error) C.longlong {
	mu.Lock()
	lastErr = err.Error()
	mu.Unlock()
	return -1
}

func keep(i instance) C.longlong {
	mu.Lock()
	defer mu.Unlock()
	h := next
	next++
	running[h] = i
	return C.longlong(h)
}

// logPath, when set (Android: engine_log_to), is where both engines write their logs instead of stdout/stderr.
var logPath string

func startXray(data []byte) (*xcore.Instance, error) {
	if logPath != "" {
		var cfg map[string]any
		if err := json.Unmarshal(data, &cfg); err == nil {
			l, _ := cfg["log"].(map[string]any)
			if l == nil {
				l = map[string]any{}
			}
			l["error"] = logPath
			// one access line per connection is a disk write each: only at info/debug (battery, privacy)
			if lv, _ := l["loglevel"].(string); lv == "debug" || lv == "info" {
				l["access"] = logPath
			} else {
				l["access"] = "none"
			}
			cfg["log"] = l
			if b, err := json.Marshal(cfg); err == nil {
				data = b
			}
		}
	}
	return xcore.StartInstance("json", data)
}

func startSingBox(data []byte) (*box.Box, error) {
	ctx := platformContext(include.Context(context.Background()))
	opts, err := sjson.UnmarshalExtendedContext[option.Options](ctx, data)
	if err != nil {
		return nil, err
	}
	if logPath != "" {
		if opts.Log == nil {
			opts.Log = &option.LogOptions{}
		}
		opts.Log.Output = logPath
	}
	b, err := box.New(box.Options{Context: ctx, Options: opts})
	if err != nil {
		return nil, err
	}
	if err := b.Start(); err != nil {
		b.Close()
		return nil, err
	}
	return b, nil
}

// engine_start: kind 1 = Xray, 2 = sing-box. Returns a handle > 0, or -1 (see engine_last_error).
//
//export engine_start
func engine_start(kind C.int, cfg *C.char, n C.int) C.longlong {
	defer fillStdio() // a failed start closes its endpoints too
	data := C.GoBytes(unsafe.Pointer(cfg), n)
	switch kind {
	case kindXray:
		inst, err := startXray(data)
		if err != nil {
			return fail(err)
		}
		return keep(inst)
	case kindSingBox:
		b, err := startSingBox(data)
		if err != nil {
			return fail(err)
		}
		return keep(b)
	}
	return fail(fmt.Errorf("unknown engine kind %d", kind))
}

//export engine_stop
func engine_stop(h C.longlong) C.int {
	mu.Lock()
	i, ok := running[int64(h)]
	delete(running, int64(h))
	mu.Unlock()
	if !ok {
		return -1
	}
	err := i.Close()
	fillStdio()
	if err != nil {
		fail(err)
		return -1
	}
	return 0
}

// engine_measure starts an outbound-only instance (no inbounds, no listening ports), sends a warm-up HTTP
// GET to url through it (Xray: its default outbound; sing-box: the outbound tagged "proxy") and up to two
// more on the same connection, and returns the fastest follow-up in ms (pickDelay), or -1 (see
// engine_last_error). timeoutMs bounds all requests together. The instance is closed before return.
//
//export engine_measure
func engine_measure(kind C.int, cfg *C.char, n C.int, url *C.char, timeoutMs C.int) C.longlong {
	defer fillStdio()
	data := C.GoBytes(unsafe.Pointer(cfg), n)
	target := C.GoString(url)
	var dial func(ctx context.Context, addr string) (net.Conn, error)
	switch kind {
	case kindXray:
		inst, err := startXray(data)
		if err != nil {
			return fail(err)
		}
		defer inst.Close()
		dial = func(ctx context.Context, addr string) (net.Conn, error) {
			dest, err := xnet.ParseDestination("tcp:" + addr)
			if err != nil {
				return nil, err
			}
			return xcore.Dial(ctx, inst, dest)
		}
	case kindSingBox:
		b, err := startSingBox(data)
		if err != nil {
			return fail(err)
		}
		defer b.Close()
		// WireGuard, OpenVPN, Tailscale and the like are endpoints, not outbounds, since sing-box 1.11
		var out adapter.Outbound
		if o, ok := b.Outbound().Outbound("proxy"); ok {
			out = o
		} else if e, ok := b.Endpoint().Get("proxy"); ok {
			out = e
		} else {
			return fail(fmt.Errorf("no outbound or endpoint tagged proxy"))
		}
		dial = func(ctx context.Context, addr string) (net.Conn, error) {
			return out.DialContext(ctx, "tcp", M.ParseSocksaddr(addr))
		}
	default:
		return fail(fmt.Errorf("unknown engine kind %d", kind))
	}
	// One deadline for the whole measurement, engine boot included
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	d, err := realDelay(ctx, dial, target)
	if err != nil {
		return fail(err)
	}
	return C.longlong(max(d.Milliseconds(), 1))
}

// realDelay times GETs to target over dial: a warm-up request (engine boot, DNS, proxy and TLS handshakes), then
// follow-ups on the same kept-alive proxied connection, which time the round trip through the server.
func realDelay(ctx context.Context, dial func(ctx context.Context, addr string) (net.Conn, error), target string) (time.Duration, error) {
	transport := &http.Transport{
		DialContext:         func(ctx context.Context, _, addr string) (net.Conn, error) { return dial(ctx, addr) },
		MaxIdleConnsPerHost: 1,
	}
	defer transport.CloseIdleConnections()
	client := &http.Client{
		Transport:     transport,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
	get := func() (time.Duration, error) {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, target, nil)
		if err != nil {
			return 0, err
		}
		t := time.Now()
		resp, err := client.Do(req)
		if err != nil {
			return 0, err
		}
		d := time.Since(t)
		// drained, so the connection goes back to the pool for the next request
		io.Copy(io.Discard, io.LimitReader(resp.Body, 64<<10))
		resp.Body.Close()
		return d, nil
	}
	warm, err := get()
	// sing-box endpoints (WireGuard, OpenVPN) come up in the background after the box starts: wait for them
	// within the same deadline instead of failing the first request
	for err != nil && strings.Contains(err.Error(), "not ready") && ctx.Err() == nil {
		time.Sleep(100 * time.Millisecond)
		warm, err = get()
	}
	if err != nil {
		return 0, err
	}
	var follow []time.Duration
	for range 2 {
		d, err := get()
		if err != nil {
			break
		}
		follow = append(follow, d)
	}
	return pickDelay(warm, follow), nil
}

// engine_probe sends one HTTP GET to url through a running instance's exit, to tell a tunnel that carries traffic
// from one that only started: sing-box through the outbound or endpoint tagged tag, Xray through its default
// (first) outbound. Returns the time in ms, or -1 (see engine_last_error). Nothing is started or stopped.
//
//export engine_probe
func engine_probe(h C.longlong, tag *C.char, url *C.char, timeoutMs C.int) C.longlong {
	mu.Lock()
	i, ok := running[int64(h)]
	mu.Unlock()
	if !ok {
		return fail(fmt.Errorf("no instance %d", int64(h)))
	}
	var dial func(ctx context.Context, addr string) (net.Conn, error)
	switch inst := i.(type) {
	case *xcore.Instance:
		dial = func(ctx context.Context, addr string) (net.Conn, error) {
			dest, err := xnet.ParseDestination("tcp:" + addr)
			if err != nil {
				return nil, err
			}
			return xcore.Dial(ctx, inst, dest)
		}
	case *box.Box:
		t := C.GoString(tag)
		var d N.Dialer
		if out, ok := inst.Outbound().Outbound(t); ok {
			d = out
		} else if ep, ok := inst.Endpoint().Get(t); ok {
			d = ep
		} else {
			return fail(fmt.Errorf("no outbound or endpoint tagged %s", t))
		}
		dial = func(ctx context.Context, addr string) (net.Conn, error) {
			return d.DialContext(ctx, "tcp", M.ParseSocksaddr(addr))
		}
	default:
		return fail(fmt.Errorf("instance %d isn't Xray or sing-box", int64(h)))
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	transport := &http.Transport{DialContext: func(ctx context.Context, _, addr string) (net.Conn, error) { return dial(ctx, addr) }}
	defer transport.CloseIdleConnections()
	client := &http.Client{Transport: transport, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, C.GoString(url), nil)
	if err != nil {
		return fail(err)
	}
	t := time.Now()
	resp, err := client.Do(req)
	if err != nil {
		return fail(err)
	}
	resp.Body.Close()
	return C.longlong(max(time.Since(t).Milliseconds(), 1))
}

// engine_last_error returns a malloc'd string; free it with engine_free.
//
//export engine_last_error
func engine_last_error() *C.char {
	mu.Lock()
	defer mu.Unlock()
	return C.CString(lastErr)
}

//export engine_free
func engine_free(p *C.char) { C.free(unsafe.Pointer(p)) }

func main() {}
