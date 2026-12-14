package main

/*
#include <stdint.h>
#include <stdlib.h>
typedef int (*protect_fn)(int fd);
static int call_protect(protect_fn fn, int fd) { return fn(fd); }
*/
import "C"

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"reflect"
	"runtime"
	"sort"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/common/observable"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/constant"
	CProvider "github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	LC "github.com/metacubex/mihomo/listener/config"
	mihomolog "github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

var (
	coreMu         sync.Mutex
	protectMu      sync.RWMutex
	globalProtectFn C.protect_fn
	currentTunFd   int = -1
	currentHomeDir atomic.Value // string
	coreRunning    atomic.Bool

	debugLogEnabled atomic.Bool
	logSubMu        sync.Mutex
	logSub          observable.Subscription[mihomolog.Event]

	openVpnForwardPort  atomic.Int32
	openVpnKeeperMu     sync.Mutex
	openVpnKeeperCancel context.CancelFunc
	openVpnAssignedIP   atomic.Value
	openVpnState        atomic.Value // "disabled" | "connecting" | "connected" | "error"
	openVpnError        atomic.Value // string
)

func getCurrentHomeDir() string {
	if v, ok := currentHomeDir.Load().(string); ok {
		return v
	}
	return ""
}

func setCurrentHomeDir(dir string) {
	currentHomeDir.Store(dir)
}

type openVpnInboundAdapter interface {
	EnsureConnected(ctx context.Context) ([]netip.Prefix, error)
	ListenTCPOnStack(ctx context.Context, port uint16) (net.Listener, netip.AddrPort, error)
}

type openVpnAllPortsAdapter interface {
	EnableInboundLocalForward(ctx context.Context) (<-chan struct{}, []netip.Prefix, error)
}

func getOpenVpnAssignedIP() string {
	if v, ok := openVpnAssignedIP.Load().(string); ok {
		return v
	}
	return ""
}

func setOpenVpnAssignedIP(ip string) {
	openVpnAssignedIP.Store(ip)
}

func getOpenVpnState() string {
	if v, ok := openVpnState.Load().(string); ok && v != "" {
		return v
	}
	return "disabled"
}

func setOpenVpnState(state string) {
	openVpnState.Store(state)
}

func getOpenVpnError() string {
	if v, ok := openVpnError.Load().(string); ok {
		return v
	}
	return ""
}

func setOpenVpnError(errMsg string) {
	openVpnError.Store(errMsg)
}

func firstAssignedIP(prefixes []netip.Prefix) string {
	for _, p := range prefixes {
		if p.Addr().Unmap().Is4() {
			return p.Addr().Unmap().String()
		}
	}
	if len(prefixes) > 0 {
		return prefixes[0].Addr().Unmap().String()
	}
	return ""
}

func stopOpenVpnKeeper() {
	openVpnKeeperMu.Lock()
	cancel := openVpnKeeperCancel
	openVpnKeeperCancel = nil
	openVpnKeeperMu.Unlock()
	if cancel != nil {
		cancel()
	}
	setOpenVpnAssignedIP("")
	setOpenVpnState("disabled")
	setOpenVpnError("")
}

func closeAllAdapters(
	oldProxies map[string]constant.Proxy,
	oldProviders map[string]CProvider.ProxyProvider,
	keepProxies map[string]constant.Proxy,
	keepProviders map[string]CProvider.ProxyProvider,
) {
	keptAdapters := make(map[any]struct{}, len(keepProxies))
	for _, p := range keepProxies {
		if p == nil {
			continue
		}
		if a := p.Adapter(); a != nil && reflect.TypeOf(a).Comparable() {
			keptAdapters[a] = struct{}{}
		}
	}
	closedAdapters := make(map[any]struct{}, len(oldProxies))
	for _, p := range oldProxies {
		if p == nil {
			continue
		}
		a := p.Adapter()
		if a == nil {
			continue
		}
		if reflect.TypeOf(a).Comparable() {
			if _, keep := keptAdapters[a]; keep {
				continue
			}
			if _, done := closedAdapters[a]; done {
				continue
			}
			closedAdapters[a] = struct{}{}
		}
		_ = a.Close()
	}

	keptProviders := make(map[any]struct{}, len(keepProviders))
	for _, pv := range keepProviders {
		if pv != nil && reflect.TypeOf(pv).Comparable() {
			keptProviders[pv] = struct{}{}
		}
	}
	for _, pv := range oldProviders {
		if pv == nil {
			continue
		}
		if reflect.TypeOf(pv).Comparable() {
			if _, keep := keptProviders[pv]; keep {
				continue
			}
		}
		if c, ok := pv.(io.Closer); ok {
			_ = c.Close()
		}
	}
}

func forwardOpenVpnInboundConn(ctx context.Context, inConn net.Conn, localPort int) {
	defer func() { _ = inConn.Close() }()
	target := fmt.Sprintf("127.0.0.1:%d", localPort)
	var d net.Dialer
	dialCtx, dialCancel := context.WithTimeout(ctx, 5*time.Second)
	outConn, err := d.DialContext(dialCtx, "tcp", target)
	dialCancel()
	if err != nil {
		mihomolog.Warnln("[OpenVPN-Inbound] dial %s failed: %v", target, err)
		return
	}
	defer func() { _ = outConn.Close() }()

	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		_, _ = io.Copy(outConn, inConn)
		if tc, ok := outConn.(*net.TCPConn); ok {
			_ = tc.CloseWrite()
		}
	}()
	go func() {
		defer wg.Done()
		_, _ = io.Copy(inConn, outConn)
		if cw, ok := inConn.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
	}()
	wg.Wait()
}

func unwrapProxyAdapter(a constant.ProxyAdapter) any {
	var cur any = a
	for i := 0; i < 8 && cur != nil; i++ {
		switch u := cur.(type) {
		case interface{ UnwrapAdapter() constant.ProxyAdapter }:
			next := u.UnwrapAdapter()
			if next == nil {
				return cur
			}
			cur = next
			continue
		case interface{ UnwrapAdapter() any }:
			next := u.UnwrapAdapter()
			if next == nil {
				return cur
			}
			cur = next
			continue
		}
		rv := reflect.ValueOf(cur)
		if rv.Kind() == reflect.Pointer && !rv.IsNil() {
			rv = rv.Elem()
		}
		if rv.Kind() == reflect.Struct {
			if field := rv.FieldByName("ProxyAdapter"); field.IsValid() && field.CanInterface() && field.Kind() == reflect.Interface && !field.IsNil() {
				cur = field.Interface()
				continue
			}
		}
		break
	}
	return cur
}

func restartOpenVpnKeeper() {
	stopOpenVpnKeeper()

	proxies := tunnel.Proxies()
	proxy, ok := proxies["ACTIVE_OPENVPN"]
	if !ok || proxy == nil {
		setOpenVpnState("disabled")
		setOpenVpnError("")
		return
	}
	rawAdapter := unwrapProxyAdapter(proxy.Adapter())
	allPortsAdapter, hasAllPorts := rawAdapter.(openVpnAllPortsAdapter)
	legacyAdapter, hasLegacy := rawAdapter.(openVpnInboundAdapter)
	if !hasAllPorts && !hasLegacy {
		setOpenVpnState("connected")
		setOpenVpnError("")
		mihomolog.Warnln("[OpenVPN-Inbound] ACTIVE_OPENVPN adapter (%T) does not support inbound listener", rawAdapter)
		return
	}

	setOpenVpnState("connecting")
	setOpenVpnError("")
	ctx, cancel := context.WithCancel(context.Background())
	openVpnKeeperMu.Lock()
	openVpnKeeperCancel = cancel
	openVpnKeeperMu.Unlock()

	go func() {
		defer runtime.KeepAlive(proxy)
		backoff := 3 * time.Second
		for ctx.Err() == nil {
			if hasAllPorts {
				if getOpenVpnAssignedIP() == "" {
					setOpenVpnState("connecting")
				}
				dialCtx, dialCancel := context.WithTimeout(ctx, 30*time.Second)
				doneCh, prefixes, err := allPortsAdapter.EnableInboundLocalForward(dialCtx)
				dialCancel()
				if err != nil {
					if ctx.Err() != nil {
						return
					}
					setOpenVpnAssignedIP("")
					setOpenVpnState("error")
					setOpenVpnError(err.Error())
					mihomolog.Warnln("[OpenVPN-Inbound] ACTIVE_OPENVPN connect failed (retrying in %s): %v", backoff, err)
					select {
					case <-time.After(backoff):
					case <-ctx.Done():
						return
					}
					if backoff < 15*time.Second {
						backoff += 3 * time.Second
					}
					continue
				}

				backoff = 3 * time.Second
				setOpenVpnState("connected")
				setOpenVpnError("")
				ipStr := firstAssignedIP(prefixes)
				if ipStr != "" && ipStr != getOpenVpnAssignedIP() {
					setOpenVpnAssignedIP(ipStr)
					mihomolog.Infoln("[OpenVPN-Inbound] ACTIVE_OPENVPN online, virtual IP: %s (all TCP/UDP ports & ICMP inbound enabled)", ipStr)
				}

				select {
				case <-doneCh:
					if ctx.Err() != nil {
						return
					}
					mihomolog.Warnln("[OpenVPN-Inbound] ACTIVE_OPENVPN tunnel closed; reconnecting")
				case <-ctx.Done():
					return
				}
				setOpenVpnAssignedIP("")
				setOpenVpnState("connecting")
				select {
				case <-time.After(3 * time.Second):
				case <-ctx.Done():
					return
				}
				continue
			}

			if getOpenVpnAssignedIP() == "" {
				setOpenVpnState("connecting")
			}
			dialCtx, dialCancel := context.WithTimeout(ctx, 30*time.Second)
			prefixes, err := legacyAdapter.EnsureConnected(dialCtx)
			dialCancel()
			if err != nil {
				if ctx.Err() != nil {
					return
				}
				setOpenVpnAssignedIP("")
				setOpenVpnState("error")
				setOpenVpnError(err.Error())
				mihomolog.Warnln("[OpenVPN-Inbound] ACTIVE_OPENVPN connect failed (retrying in %s): %v", backoff, err)
				select {
				case <-time.After(backoff):
				case <-ctx.Done():
					return
				}
				if backoff < 15*time.Second {
					backoff += 3 * time.Second
				}
				continue
			}

			backoff = 3 * time.Second
			setOpenVpnState("connected")
			setOpenVpnError("")
			ipStr := firstAssignedIP(prefixes)
			if ipStr != "" && ipStr != getOpenVpnAssignedIP() {
				setOpenVpnAssignedIP(ipStr)
				mihomolog.Infoln("[OpenVPN-Inbound] ACTIVE_OPENVPN online, virtual IP: %s", ipStr)
			}

			port := int(openVpnForwardPort.Load())
			if port <= 0 || port > 65535 {
				select {
				case <-time.After(15 * time.Second):
				case <-ctx.Done():
					return
				}
				continue
			}

			ln, localAddr, err := legacyAdapter.ListenTCPOnStack(ctx, uint16(port))
			if err != nil {
				if ctx.Err() != nil {
					return
				}
				mihomolog.Warnln("[OpenVPN-Inbound] listen %s:%d failed: %v", ipStr, port, err)
				select {
				case <-time.After(3 * time.Second):
				case <-ctx.Done():
					return
				}
				continue
			}

			mihomolog.Infoln("[OpenVPN-Inbound] forwarding %s -> 127.0.0.1:%d", localAddr.String(), port)
			doneWatch := make(chan struct{})
			go func() {
				select {
				case <-ctx.Done():
					_ = ln.Close()
				case <-doneWatch:
				}
			}()

			for ctx.Err() == nil {
				inConn, acceptErr := ln.Accept()
				if acceptErr != nil {
					if ctx.Err() == nil {
						mihomolog.Warnln("[OpenVPN-Inbound] listener closed (%v); reconnecting OpenVPN", acceptErr)
					}
					break
				}
				go forwardOpenVpnInboundConn(ctx, inConn, port)
			}
			close(doneWatch)
			_ = ln.Close()
			if ctx.Err() != nil {
				return
			}
			setOpenVpnAssignedIP("")
			select {
			case <-time.After(3 * time.Second):
			case <-ctx.Done():
				return
			}
		}
	}()
}

//export SetOpenVpnForwardPort
func SetOpenVpnForwardPort(port C.int) {
	p := int32(port)
	if p < 0 || p > 65535 {
		p = 0
	}
	prev := openVpnForwardPort.Swap(p)
	if coreRunning.Load() && prev != p {
		restartOpenVpnKeeper()
	}
}

func ensureLogSubscriberLocked() {
	if logSub != nil {
		return
	}
	sub := mihomolog.Subscribe()
	logSub = sub
	go func(ch observable.Subscription[mihomolog.Event]) {
		for ev := range ch {
			if !debugLogEnabled.Load() && ev.LogLevel < mihomolog.ERROR {
				continue
			}
			dir := getCurrentHomeDir()
			if dir == "" {
				continue
			}
			logPath := filepath.Join(dir, "proxy_debug.log")
			if fi, err := os.Stat(logPath); err == nil && fi.Size() > 256*1024 {
				if data, rerr := os.ReadFile(logPath); rerr == nil && len(data) > 160*1024 {
					_ = os.WriteFile(logPath, data[len(data)-160*1024:], 0o600)
				}
			}
			f, err := os.OpenFile(logPath, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o600)
			if err != nil {
				continue
			}
			ts := time.Now().Format("15:04:05.000")
			_, _ = fmt.Fprintf(f, "[%s][mihomo/%s] %s\n", ts, ev.LogLevel.String(), ev.Payload)
			_ = f.Close()
		}
	}(sub)
}

//export SetDebugLogEnabled
func SetDebugLogEnabled(enabled C.int) {
	on := enabled != 0
	debugLogEnabled.Store(on)
	if on {
		mihomolog.SetLevel(mihomolog.DEBUG)
	} else {
		mihomolog.SetLevel(mihomolog.INFO)
	}
}

//export RegisterProtectCallback
func RegisterProtectCallback(fn C.protect_fn) {
	protectMu.Lock()
	globalProtectFn = fn
	protectMu.Unlock()

	dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
		return conn.Control(func(fd uintptr) {
			protectMu.RLock()
			cb := globalProtectFn
			protectMu.RUnlock()
			if cb != nil {
				C.call_protect(cb, C.int(fd))
			}
		})
	}
}

//export StartCore
func StartCore(homeDir *C.char, configYaml *C.char, tunFd C.int) *C.char {
	coreMu.Lock()
	defer coreMu.Unlock()

	dir := C.GoString(homeDir)
	yamlStr := C.GoString(configYaml)

	if err := os.MkdirAll(dir, 0o700); err != nil {
		if int(tunFd) >= 0 {
			_ = syscall.Close(int(tunFd))
		}
		return C.CString(fmt.Sprintf("mkdir homeDir failed: %v", err))
	}
	setCurrentHomeDir(dir)
	logSubMu.Lock()
	ensureLogSubscriberLocked()
	logSubMu.Unlock()
	constant.SetHomeDir(dir)

	cfg, err := executor.ParseWithBytes([]byte(yamlStr))
	if err != nil {
		if int(tunFd) >= 0 {
			_ = syscall.Close(int(tunFd))
		}
		return C.CString(fmt.Sprintf("parse config failed: %v", err))
	}

	currentTunFd = int(tunFd)
	if cfg.General != nil {
		cfg.General.Tun.Enable = true
		cfg.General.Tun.Stack = constant.TunGvisor
		cfg.General.Tun.MTU = 9000
		cfg.General.Tun.FileDescriptor = currentTunFd
		cfg.General.Tun.AutoRoute = false
		cfg.General.Tun.AutoRedirect = false
		cfg.General.Tun.AutoDetectInterface = false
	}

	stopOpenVpnKeeper()
	oldProxies := tunnel.Proxies()
	oldProviders := tunnel.Providers()
	executor.ApplyConfig(cfg, true)
	closeAllAdapters(oldProxies, oldProviders, tunnel.Proxies(), tunnel.Providers())
	if debugLogEnabled.Load() {
		mihomolog.SetLevel(mihomolog.DEBUG)
	}
	coreRunning.Store(true)
	restartOpenVpnKeeper()
	return nil
}

//export ReloadConfig
func ReloadConfig(configYaml *C.char) *C.char {
	coreMu.Lock()
	defer coreMu.Unlock()

	if !coreRunning.Load() {
		return C.CString("core is not running")
	}

	yamlStr := C.GoString(configYaml)
	cfg, err := executor.ParseWithBytes([]byte(yamlStr))
	if err != nil {
		return C.CString(fmt.Sprintf("parse reload config failed: %v", err))
	}

	if cfg.General != nil && currentTunFd >= 0 {
		// Copy listener.LastTunConf verbatim so ReCreateTun's tunConf.Equal(LastTunConf)
		// is guaranteed true and never closes or reopens the live Android VpnService fd.
		if listener.LastTunConf.Enable {
			cfg.General.Tun = listener.LastTunConf
		} else {
			cfg.General.Tun.Enable = true
			cfg.General.Tun.Stack = constant.TunGvisor
			cfg.General.Tun.MTU = 9000
			cfg.General.Tun.FileDescriptor = currentTunFd
			cfg.General.Tun.AutoRoute = false
			cfg.General.Tun.AutoRedirect = false
			cfg.General.Tun.AutoDetectInterface = false
		}
	}

	stopOpenVpnKeeper()
	oldProxies := tunnel.Proxies()
	oldProviders := tunnel.Providers()
	executor.ApplyConfig(cfg, false)
	closeAllAdapters(oldProxies, oldProviders, tunnel.Proxies(), tunnel.Providers())
	if debugLogEnabled.Load() {
		mihomolog.SetLevel(mihomolog.DEBUG)
	}
	restartOpenVpnKeeper()
	return nil
}

//export StopCore
func StopCore() {
	// Cancel OpenVPN keeper immediately before waiting on coreMu so any in-flight
	// OpenVPN dialer exits promptly.
	stopOpenVpnKeeper()

	coreMu.Lock()
	defer coreMu.Unlock()

	if !coreRunning.Load() {
		return
	}
	stopOpenVpnKeeper()
	// Close active tracked connections first so TUN/outbound shutdown doesn't stall.
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
	// Detach and explicitly close all outbound proxies & providers (OpenVPN, WireGuard,
	// EasyTier, Tailscale, ZeroTier, etc.) so their sockets, packet loops, and inbound
	// forwarders stop immediately even while the Android :core process stays cached.
	oldProxies := tunnel.Proxies()
	oldProviders := tunnel.Providers()
	tunnel.UpdateProxies(map[string]constant.Proxy{}, map[string]CProvider.ProxyProvider{})

	tunWasEnabled := listener.GetTunConf().Enable
	// Reset LastTunConf to disabled and close the active TUN listener so a subsequent
	// StartCore that reuses the same fd number is never skipped by ReCreateTun.
	listener.ReCreateTun(LC.Tun{Enable: false}, tunnel.Tunnel)
	executor.Shutdown()
	closeAllAdapters(oldProxies, oldProviders, nil, nil)
	if !tunWasEnabled && currentTunFd >= 0 {
		_ = syscall.Close(currentTunFd)
	}
	statistic.DefaultManager.ResetStatistic()
	currentTunFd = -1
	coreRunning.Store(false)
}

//export NotifyNetworkChanged
func NotifyNetworkChanged() {
	if !coreRunning.Load() {
		return
	}
	// Close existing connections so OpenVPN / proxy UDP & TCP sessions rebuild cleanly on the new network.
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
}

//export GetTrafficStats
func GetTrafficStats() *C.char {
	upSpeed, downSpeed := statistic.DefaultManager.Now()
	upTotal, downTotal := statistic.DefaultManager.Total()
	payload := map[string]any{
		"upSpeed":      upSpeed,
		"downSpeed":    downSpeed,
		"upTotal":      upTotal,
		"downTotal":    downTotal,
		"openVpnIp":    getOpenVpnAssignedIP(),
		"openVpnState": getOpenVpnState(),
		"openVpnError": getOpenVpnError(),
	}
	bytes, err := json.Marshal(payload)
	if err != nil {
		return C.CString("{}")
	}
	return C.CString(string(bytes))
}

//export GetCoreVersion
func GetCoreVersion() *C.char {
	return C.CString(constant.Version)
}

type proxyGroupInfo struct {
	Name string   `json:"name"`
	Type string   `json:"type"`
	Now  string   `json:"now"`
	All  []string `json:"all"`
}

//export GetProxyGroups
func GetProxyGroups() *C.char {
	proxies := tunnel.Proxies()
	groups := make([]proxyGroupInfo, 0)
	for name, proxy := range proxies {
		if name == "GLOBAL" {
			continue
		}
		if sel, ok := proxy.Adapter().(*outboundgroup.Selector); ok {
			allProxies := sel.GetProxies(false)
			allNames := make([]string, 0, len(allProxies))
			for _, p := range allProxies {
				allNames = append(allNames, p.Name())
			}
			groups = append(groups, proxyGroupInfo{
				Name: name,
				Type: "Selector",
				Now:  sel.Now(),
				All:  allNames,
			})
		}
	}
	sort.Slice(groups, func(i, j int) bool {
		return groups[i].Name < groups[j].Name
	})
	bytes, err := json.Marshal(groups)
	if err != nil {
		return C.CString("[]")
	}
	return C.CString(string(bytes))
}

//export SelectProxyGroup
func SelectProxyGroup(groupName *C.char, proxyName *C.char) *C.char {
	gName := C.GoString(groupName)
	pName := C.GoString(proxyName)

	proxies := tunnel.Proxies()
	proxy, ok := proxies[gName]
	if !ok {
		return C.CString(fmt.Sprintf("proxy group not found: %s", gName))
	}
	sel, ok := proxy.Adapter().(*outboundgroup.Selector)
	if !ok {
		return C.CString(fmt.Sprintf("proxy group is not selectable: %s", gName))
	}
	if err := sel.Set(pName); err != nil {
		return C.CString(err.Error())
	}
	// Close stale non-OpenVPN connections so browsers pick up the newly selected node immediately.
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		info := c.Info()
		if info != nil {
			for _, chain := range info.Chain {
				if chain == "ACTIVE_OPENVPN" {
					return true
				}
			}
		}
		_ = c.Close()
		return true
	})
	return nil
}

//export TestProxyDelay
func TestProxyDelay(proxyName *C.char, testUrl *C.char, timeoutMs C.int) *C.char {
	pName := C.GoString(proxyName)
	u := C.GoString(testUrl)
	if u == "" {
		u = "https://www.gstatic.com/generate_204"
	}
	timeout := time.Duration(timeoutMs) * time.Millisecond
	if timeout <= 0 {
		timeout = 5 * time.Second
	}

	proxies := tunnel.Proxies()
	proxy, ok := proxies[pName]
	if !ok {
		return C.CString(`{"delay":-1,"error":"proxy not found"}`)
	}

	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	delay, err := proxy.URLTest(ctx, u, nil)
	if err != nil {
		payload, _ := json.Marshal(map[string]any{
			"name":  pName,
			"delay": -1,
			"error": err.Error(),
		})
		return C.CString(string(payload))
	}
	payload, _ := json.Marshal(map[string]any{
		"name":  pName,
		"delay": int(delay),
	})
	return C.CString(string(payload))
}

//export TestGroupDelays
func TestGroupDelays(groupName *C.char, testUrl *C.char, timeoutMs C.int) *C.char {
	gName := C.GoString(groupName)
	u := C.GoString(testUrl)
	if u == "" {
		u = "https://www.gstatic.com/generate_204"
	}
	timeout := time.Duration(timeoutMs) * time.Millisecond
	if timeout <= 0 {
		timeout = 5 * time.Second
	}

	proxies := tunnel.Proxies()
	groupProxy, ok := proxies[gName]
	if !ok {
		return C.CString("{}")
	}
	sel, ok := groupProxy.Adapter().(*outboundgroup.Selector)
	if !ok {
		return C.CString("{}")
	}

	members := sel.GetProxies(false)
	results := make(map[string]int, len(members))
	var mu sync.Mutex
	var wg sync.WaitGroup
	sem := make(chan struct{}, 8)

	for _, member := range members {
		m := member
		name := m.Name()
		if name == "DIRECT" || name == "REJECT" || name == "PASS" {
			continue
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()

			ctx, cancel := context.WithTimeout(context.Background(), timeout)
			defer cancel()
			delay, err := m.URLTest(ctx, u, nil)
			mu.Lock()
			if err != nil {
				results[name] = -1
			} else {
				results[name] = int(delay)
			}
			mu.Unlock()
		}()
	}
	wg.Wait()

	bytes, err := json.Marshal(results)
	if err != nil {
		return C.CString("{}")
	}
	return C.CString(string(bytes))
}

//export FreeCString
func FreeCString(ptr *C.char) {
	if ptr != nil {
		C.free(unsafe.Pointer(ptr))
	}
}

func main() {}
