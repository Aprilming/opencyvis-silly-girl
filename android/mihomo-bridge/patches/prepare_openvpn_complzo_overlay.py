#!/usr/bin/env python3
"""
Patches a temporary copy of mihomo's `transport/openvpn` package to auto-adapt
`comp-lzo` / `compress` framing from server `PUSH_REPLY`, matching official
OpenVPN client behavior.

Auto-disables itself as soon as upstream mihomo adds native support for pushed
`comp-lzo` / `compress` directives in `transport/openvpn/push.go`.

Usage:
    prepare_openvpn_complzo_overlay.py <mihomo_mod_dir> <tmp_dir>

Outputs `<tmp_dir>/mihomo` to stdout when a patched module copy is created
(for use via `GOWORK`), or outputs nothing when skipped (upstream already fixed).
"""

import os
import shutil
import stat
import sys


def log(msg: str) -> None:
    print(f"[mihomo-patch] {msg}", file=sys.stderr)


def patch_once(content: str, target: str, replacement: str, label: str) -> str:
    if target not in content:
        raise ValueError(f"anchor not found: {label}")
    if content.count(target) != 1:
        raise ValueError(f"anchor not unique ({content.count(target)}): {label}")
    return content.replace(target, replacement, 1)


def make_writable(path: str) -> None:
    for root, dirs, files in os.walk(path):
        os.chmod(root, os.stat(root).st_mode | stat.S_IWUSR)
        for name in files:
            fp = os.path.join(root, name)
            if not os.path.islink(fp):
                os.chmod(fp, os.stat(fp).st_mode | stat.S_IWUSR)


def main() -> int:
    if len(sys.argv) != 3:
        log("usage: prepare_openvpn_complzo_overlay.py <mihomo_mod_dir> <tmp_dir>")
        return 1

    mihomo_dir = os.path.abspath(sys.argv[1])
    tmp_dir = os.path.abspath(sys.argv[2])

    push_src_path = os.path.join(mihomo_dir, "transport", "openvpn", "push.go")
    client_src_path = os.path.join(mihomo_dir, "transport", "openvpn", "client.go")
    outbound_src_path = os.path.join(mihomo_dir, "adapter", "outbound", "openvpn.go")
    wireguard_src_path = os.path.join(mihomo_dir, "adapter", "outbound", "wireguard.go")
    base_src_path = os.path.join(mihomo_dir, "adapter", "outbound", "base.go")

    push_patched = None
    client_patched = None
    outbound_patched = None
    base_patched = None

    if os.path.isfile(push_src_path) and os.path.isfile(client_src_path):
        with open(push_src_path, "r", encoding="utf-8") as f:
            push_src = f.read()

        # Auto-skip comp-lzo patch as soon as upstream mihomo implements pushed comp-lzo / compress handling.
        if 'case "comp-lzo"' in push_src or 'case "compress"' in push_src or "CompLZO" in push_src:
            log("Upstream mihomo already handles pushed comp-lzo/compress; skipping comp-lzo patch.")
        else:
            with open(client_src_path, "r", encoding="utf-8") as f:
                client_src = f.read()

            try:
                # 1. Patch push.go: record pushed comp-lzo / compress framing on PushReply
                push_patched = patch_once(
                    push_src,
                    "\t// Cipher is the single cipher pushed by the server via the \"cipher\"\n"
                    "\t// option (legacy or fallback).\n"
                    "\tCipher string\n",
                    "\t// Cipher is the single cipher pushed by the server via the \"cipher\"\n"
                    "\t// option (legacy or fallback).\n"
                    "\tCipher string\n\n"
                    "\t// CompLZO records pushed comp-lzo/compress framing (\"yes\" or \"off\"; empty if not pushed).\n"
                    "\tCompLZO string\n",
                    "push.go PushReply.Cipher",
                )

                push_patched = patch_once(
                    push_patched,
                    "\t\tcase \"push-continuation\":\n"
                    "\t\t\tif len(fields) != 2 {\n"
                    "\t\t\t\treturn nil, errors.New(\"invalid push-continuation\")\n"
                    "\t\t\t}\n"
                    "\t\t\tn, err := strconv.Atoi(fields[1])\n"
                    "\t\t\tif err != nil || n < 0 || n > 2 {\n"
                    "\t\t\t\treturn nil, fmt.Errorf(\"invalid push-continuation %q\", fields[1])\n"
                    "\t\t\t}\n"
                    "\t\t\treply.PushContinuation = n\n"
                    "\t\t}\n",
                    "\t\tcase \"push-continuation\":\n"
                    "\t\t\tif len(fields) != 2 {\n"
                    "\t\t\t\treturn nil, errors.New(\"invalid push-continuation\")\n"
                    "\t\t\t}\n"
                    "\t\t\tn, err := strconv.Atoi(fields[1])\n"
                    "\t\t\tif err != nil || n < 0 || n > 2 {\n"
                    "\t\t\t\treturn nil, fmt.Errorf(\"invalid push-continuation %q\", fields[1])\n"
                    "\t\t\t}\n"
                    "\t\t\treply.PushContinuation = n\n"
                    "\t\tcase \"comp-lzo\":\n"
                    "\t\t\t// Any pushed comp-lzo (yes/no/adaptive) requires the 1-byte LZO framing header.\n"
                    "\t\t\treply.CompLZO = CompLzoYes\n"
                    "\t\tcase \"compress\":\n"
                    "\t\t\tif len(fields) == 1 {\n"
                    "\t\t\t\treply.CompLZO = \"off\"\n"
                    "\t\t\t} else {\n"
                    "\t\t\t\tswitch strings.ToLower(strings.TrimSpace(fields[1])) {\n"
                    "\t\t\t\tcase \"lzo\", \"stub\":\n"
                    "\t\t\t\t\treply.CompLZO = CompLzoYes\n"
                    "\t\t\t\tdefault:\n"
                    "\t\t\t\t\treply.CompLZO = \"off\"\n"
                    "\t\t\t\t}\n"
                    "\t\t\t}\n"
                    "\t\t}\n",
                    "push.go switch push-continuation",
                )

                # 2. Patch client.go: track effectiveCompLZO atomically and update from PUSH_REPLY
                client_patched = patch_once(
                    client_src,
                    "\tlastSendNano    atomic.Int64\n"
                    "\tlastReceiveNano atomic.Int64\n"
                    "}\n",
                    "\tlastSendNano     atomic.Int64\n"
                    "\tlastReceiveNano  atomic.Int64\n"
                    "\teffectiveCompLZO atomic.Bool\n"
                    "}\n",
                    "client.go Client struct",
                )

                client_patched = patch_once(
                    client_patched,
                    "\tclient.markSend()\n"
                    "\tclient.markReceive()\n"
                    "\tgo client.flushControlACKs()\n",
                    "\tclient.effectiveCompLZO.Store(config.CompLZO == CompLzoYes)\n"
                    "\tclient.markSend()\n"
                    "\tclient.markReceive()\n"
                    "\tgo client.flushControlACKs()\n",
                    "client.go NewClient init",
                )

                client_patched = patch_once(
                    client_patched,
                    "\tif len(push.Prefixes) == 0 {\n"
                    "\t\treturn nil, fmt.Errorf(\"openvpn push reply missing ifconfig address\")\n"
                    "\t}\n"
                    "\tc.push = push\n",
                    "\tif len(push.Prefixes) == 0 {\n"
                    "\t\treturn nil, fmt.Errorf(\"openvpn push reply missing ifconfig address\")\n"
                    "\t}\n"
                    "\tc.push = push\n"
                    "\tif push.CompLZO != \"\" {\n"
                    "\t\tc.effectiveCompLZO.Store(push.CompLZO == CompLzoYes)\n"
                    "\t}\n",
                    "client.go doKeyExchange push.CompLZO",
                )

                client_patched = patch_once(
                    client_patched,
                    "func (c *Client) WritePing(ctx context.Context) error {\n"
                    "\treturn c.writeDataPacket(ctx, openVPNPingPacket, false)\n"
                    "}\n",
                    "func (c *Client) WritePing(ctx context.Context) error {\n"
                    "\t// Match OpenVPN ping.c encrypt_sign(c, true): apply LZO framing when active.\n"
                    "\treturn c.writeDataPacket(ctx, openVPNPingPacket, true)\n"
                    "}\n",
                    "client.go WritePing",
                )

                client_patched = patch_once(
                    client_patched,
                    "\tif compress && c.config.CompLZO == CompLzoYes {\n",
                    "\tif compress && c.effectiveCompLZO.Load() {\n",
                    "client.go writeDataPacket",
                )

                client_patched = patch_once(
                    client_patched,
                    "\t\tc.markReceive()\n"
                    "\t\tif IsPingPacket(plain) {\n"
                    "\t\t\tcontinue\n"
                    "\t\t}\n"
                    "\t\tif c.config.CompLZO == CompLzoYes && len(plain) > 0 {\n"
                    "\t\t\treturn lzo1xDecompressSafe(plain)\n"
                    "\t\t}\n"
                    "\t\treturn plain, nil\n",
                    "\t\tc.markReceive()\n"
                    "\t\tif c.effectiveCompLZO.Load() && len(plain) > 0 {\n"
                    "\t\t\tvar err error\n"
                    "\t\t\tplain, err = lzo1xDecompressSafe(plain)\n"
                    "\t\t\tif err != nil {\n"
                    "\t\t\t\treturn nil, err\n"
                    "\t\t\t}\n"
                    "\t\t\tif len(plain) == 0 {\n"
                    "\t\t\t\tcontinue\n"
                    "\t\t\t}\n"
                    "\t\t}\n"
                    "\t\tif IsPingPacket(plain) {\n"
                    "\t\t\tcontinue\n"
                    "\t\t}\n"
                    "\t\treturn plain, nil\n",
                    "client.go ReadIPPacket",
                )

                client_patched = patch_once(
                    client_patched,
                    "\tif next.Cipher == \"\" {\n"
                    "\t\tnext.Cipher = prev.Cipher\n"
                    "\t}\n",
                    "\tif next.Cipher == \"\" {\n"
                    "\t\tnext.Cipher = prev.Cipher\n"
                    "\t}\n"
                    "\tif next.CompLZO == \"\" {\n"
                    "\t\tnext.CompLZO = prev.CompLZO\n"
                    "\t}\n",
                    "client.go mergePushReply",
                )
            except ValueError as err:
                log(f"Comp-LZO patch skipped ({err}).")
                push_patched = None
                client_patched = None

    # 3. Patch adapter/outbound/base.go: allow unwrapping autoCloseProxyAdapter so mihomo-bridge
    #    can reach the underlying *outbound.OpenVPN adapter parsed by adapter.ParseProxy().
    if os.path.isfile(base_src_path):
        with open(base_src_path, "r", encoding="utf-8") as f:
            base_src = f.read()

        if "func (p *autoCloseProxyAdapter) UnwrapAdapter(" in base_src:
            log("adapter/outbound/base.go already exposes autoCloseProxyAdapter.UnwrapAdapter; skipping base patch.")
        else:
            try:
                base_patched = patch_once(
                    base_src,
                    "func NewAutoCloseProxyAdapter(adapter ProxyAdapter) ProxyAdapter {\n",
                    "func (p *autoCloseProxyAdapter) UnwrapAdapter() C.ProxyAdapter {\n"
                    "\treturn p.ProxyAdapter\n"
                    "}\n\n"
                    "func NewAutoCloseProxyAdapter(adapter ProxyAdapter) ProxyAdapter {\n",
                    "outbound/base.go autoCloseProxyAdapter.UnwrapAdapter",
                )
            except ValueError as err:
                log(f"autoCloseProxyAdapter.UnwrapAdapter patch skipped ({err}).")
                base_patched = None

    # 4. Patch adapter/outbound/openvpn.go: expose EnsureConnected, ListenTCPOnStack, and
    #    EnableInboundLocalForward (supporting both mipstack.Stack and sing-wireguard gVisor stack)
    #    so mihomo-bridge can keep OpenVPN actively online and forward all inbound TCP/UDP ports.
    if os.path.isfile(outbound_src_path):
        with open(outbound_src_path, "r", encoding="utf-8") as f:
            outbound_src = f.read()

        has_mipstack = False
        if os.path.isfile(wireguard_src_path):
            with open(wireguard_src_path, "r", encoding="utf-8") as f:
                has_mipstack = '"github.com/metacubex/mipstack"' in f.read()

        if "func (o *OpenVPN) EnableInboundLocalForward(" in outbound_src:
            log("adapter/outbound/openvpn.go already exposes EnableInboundLocalForward; skipping inbound patch.")
        else:
            try:
                outbound_patched = patch_once(
                    outbound_src,
                    "\t\"fmt\"\n"
                    "\t\"net\"\n",
                    "\t\"fmt\"\n"
                    "\t\"io\"\n"
                    "\t\"net\"\n",
                    "outbound/openvpn.go stdlib imports",
                )

                extra_imports = (
                    "\t\"github.com/metacubex/mipstack\"\n"
                    if has_mipstack
                    else ""
                ) + (
                    "\twireguard \"github.com/metacubex/sing-wireguard\"\n"
                    "\t\"github.com/metacubex/sing/common/buf\"\n"
                    "\tM \"github.com/metacubex/sing/common/metadata\"\n"
                    "\tN \"github.com/metacubex/sing/common/network\"\n"
                    "\t\"golang.org/x/sync/semaphore\"\n"
                )
                outbound_patched = patch_once(
                    outbound_patched,
                    "\t\"golang.org/x/sync/semaphore\"\n",
                    extra_imports,
                    "outbound/openvpn.go sing/mipstack imports",
                )

                outbound_patched = patch_once(
                    outbound_patched,
                    "\ttunDevice ipStack\n"
                    "\tclient    *ovpn.Client\n",
                    "\ttunDevice         ipStack\n"
                    "\tclient            *ovpn.Client\n"
                    "\tprefixes          []netip.Prefix\n"
                    "\tsessionDone       chan struct{}\n"
                    "\tinboundRegistered bool\n",
                    "outbound/openvpn.go OpenVPN struct",
                )

                outbound_patched = patch_once(
                    outbound_patched,
                    "\to.client = nil\n"
                    "\to.tunDevice = nil\n"
                    "\to.running = false\n",
                    "\to.client = nil\n"
                    "\to.tunDevice = nil\n"
                    "\to.prefixes = nil\n"
                    "\to.inboundRegistered = false\n"
                    "\to.running = false\n",
                    "outbound/openvpn.go Close",
                )

                outbound_patched = patch_once(
                    outbound_patched,
                    "\to.client = client\n"
                    "\to.tunDevice = tunDevice\n"
                    "\to.running = true\n",
                    "\to.client = client\n"
                    "\to.tunDevice = tunDevice\n"
                    "\to.prefixes = append([]netip.Prefix(nil), push.Prefixes...)\n"
                    "\to.sessionDone = make(chan struct{})\n"
                    "\to.inboundRegistered = false\n"
                    "\to.running = true\n",
                    "outbound/openvpn.go startLocked",
                )

                outbound_patched = patch_once(
                    outbound_patched,
                    "\tclient := o.client\n"
                    "\ttunDevice := o.tunDevice\n"
                    "\tvar stopOnce sync.Once\n"
                    "\tstop := func() {\n"
                    "\t\tstopOnce.Do(func() {\n"
                    "\t\t\trunCancel()\n"
                    "\t\t\t_ = client.Close()\n"
                    "\t\t\t_ = tunDevice.Close()\n"
                    "\t\t\t_ = o.runLock.Acquire(context.Background(), 1)\n"
                    "\t\t\tif o.client == client {\n"
                    "\t\t\t\to.client = nil\n"
                    "\t\t\t\to.tunDevice = nil\n"
                    "\t\t\t\to.running = false\n"
                    "\t\t\t}\n"
                    "\t\t\to.runLock.Release(1)\n"
                    "\t\t})\n"
                    "\t}\n",
                    "\tclient := o.client\n"
                    "\ttunDevice := o.tunDevice\n"
                    "\tsessionDone := o.sessionDone\n"
                    "\tvar stopOnce sync.Once\n"
                    "\tstop := func() {\n"
                    "\t\tstopOnce.Do(func() {\n"
                    "\t\t\trunCancel()\n"
                    "\t\t\t_ = client.Close()\n"
                    "\t\t\t_ = tunDevice.Close()\n"
                    "\t\t\t_ = o.runLock.Acquire(context.Background(), 1)\n"
                    "\t\t\tif o.client == client {\n"
                    "\t\t\t\to.client = nil\n"
                    "\t\t\t\to.tunDevice = nil\n"
                    "\t\t\t\to.prefixes = nil\n"
                    "\t\t\t\to.sessionDone = nil\n"
                    "\t\t\t\to.inboundRegistered = false\n"
                    "\t\t\t\to.running = false\n"
                    "\t\t\t}\n"
                    "\t\t\to.runLock.Release(1)\n"
                    "\t\t\tif sessionDone != nil {\n"
                    "\t\t\t\tclose(sessionDone)\n"
                    "\t\t\t}\n"
                    "\t\t})\n"
                    "\t}\n",
                    "outbound/openvpn.go startPacketLoops stop",
                )

                mipstack_register_branch = (
                    "\t\tif ms, ok := tunDevice.(*mipstack.Stack); ok {\n"
                    "\t\t\tfwd := newOpenVpnLocalForwarder(o.name, prefixes)\n"
                    "\t\t\tsessionCtx, sessionCancel := context.WithCancel(o.runCtx)\n"
                    "\t\t\tif done != nil {\n"
                    "\t\t\t\tgo func() {\n"
                    "\t\t\t\t\tselect {\n"
                    "\t\t\t\t\tcase <-done:\n"
                    "\t\t\t\t\t\tsessionCancel()\n"
                    "\t\t\t\t\tcase <-o.runCtx.Done():\n"
                    "\t\t\t\t\t\tsessionCancel()\n"
                    "\t\t\t\t\t}\n"
                    "\t\t\t\t}()\n"
                    "\t\t\t}\n"
                    "\t\t\tif _, regErr := mipstack.NewTCPForwarder(ms, mipstack.TCPForwarderOptions{}, func(req *mipstack.TCPForwarderRequest) {\n"
                    "\t\t\t\tfwd.handleMipstackTCP(sessionCtx, req)\n"
                    "\t\t\t}); regErr != nil {\n"
                    "\t\t\t\tsessionCancel()\n"
                    "\t\t\t\to.runLock.Release(1)\n"
                    "\t\t\t\treturn nil, nil, regErr\n"
                    "\t\t\t}\n"
                    "\t\t\tif _, regErr := mipstack.NewUDPForwarder(ms, mipstack.UDPForwarderOptions{}, func(req *mipstack.UDPForwarderRequest) {\n"
                    "\t\t\t\tfwd.handleMipstackUDP(sessionCtx, req)\n"
                    "\t\t\t}); regErr != nil {\n"
                    "\t\t\t\tsessionCancel()\n"
                    "\t\t\t\to.runLock.Release(1)\n"
                    "\t\t\t\treturn nil, nil, regErr\n"
                    "\t\t\t}\n"
                    "\t\t\to.inboundRegistered = true\n"
                    "\t\t} else if rf, ok := tunDevice.(wireguard.RegisterForward); ok {\n"
                    if has_mipstack
                    else "\t\tif rf, ok := tunDevice.(wireguard.RegisterForward); ok {\n"
                )

                mipstack_methods = (
                    "\nfunc (f *openVpnLocalForwarder) handleMipstackTCP(runCtx context.Context, req *mipstack.TCPForwarderRequest) {\n"
                    "\tflow := req.Flow()\n"
                    "\tif !f.isOwnAddr(flow.Destination.Addr()) {\n"
                    "\t\t_ = req.Reject()\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tdstPort := flow.Destination.Port()\n"
                    "\tdialCtx, cancel := context.WithTimeout(runCtx, 3*time.Second)\n"
                    "\tdoneStop := make(chan struct{})\n"
                    "\tgo func() {\n"
                    "\t\tselect {\n"
                    "\t\tcase <-req.Done():\n"
                    "\t\t\tcancel()\n"
                    "\t\tcase <-doneStop:\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\tvar d net.Dialer\n"
                    "\tlocalConn, err := d.DialContext(dialCtx, \"tcp4\", fmt.Sprintf(\"127.0.0.1:%d\", dstPort))\n"
                    "\tif err != nil {\n"
                    "\t\tlocalConn, err = d.DialContext(dialCtx, \"tcp6\", fmt.Sprintf(\"[::1]:%d\", dstPort))\n"
                    "\t}\n"
                    "\tclose(doneStop)\n"
                    "\tcancel()\n"
                    "\tif err != nil {\n"
                    "\t\tlog.Debugln(\"[OpenVPN-Inbound](%s) TCP %s -> :%d refused/failed: %v\", f.name, flow.Source, dstPort, err)\n"
                    "\t\t_ = req.Reject()\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tacceptCtx, acceptCancel := context.WithTimeout(runCtx, 10*time.Second)\n"
                    "\tstackConn, err := req.Accept(acceptCtx)\n"
                    "\tacceptCancel()\n"
                    "\tif err != nil {\n"
                    "\t\t_ = localConn.Close()\n"
                    "\t\tlog.Debugln(\"[OpenVPN-Inbound](%s) TCP accept %s -> :%d failed: %v\", f.name, flow.Source, dstPort, err)\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tlog.Infoln(\"[OpenVPN-Inbound](%s) TCP %s -> %s -> 127.0.0.1:%d\", f.name, flow.Source, flow.Destination, dstPort)\n"
                    "\tgo f.pipeTCP(runCtx, stackConn, localConn)\n"
                    "}\n\n"
                    "func (f *openVpnLocalForwarder) handleMipstackUDP(runCtx context.Context, req *mipstack.UDPForwarderRequest) {\n"
                    "\tflow := req.Flow()\n"
                    "\tif !f.isOwnAddr(flow.Destination.Addr()) {\n"
                    "\t\t_ = req.Reject()\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tstackConn, err := req.Accept()\n"
                    "\tif err != nil {\n"
                    "\t\tlog.Debugln(\"[OpenVPN-Inbound](%s) UDP accept %s -> :%d failed: %v\", f.name, flow.Source, flow.Destination.Port(), err)\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tgo f.serveMipstackUDP(runCtx, stackConn, flow)\n"
                    "}\n\n"
                    "func (f *openVpnLocalForwarder) serveMipstackUDP(runCtx context.Context, stackConn *mipstack.UDPConn, flow mipstack.ForwarderFlow) {\n"
                    "\tdstPort := flow.Destination.Port()\n"
                    "\tlocalConn, err := net.DialUDP(\"udp4\", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(dstPort)})\n"
                    "\tif err != nil {\n"
                    "\t\t_ = stackConn.Close()\n"
                    "\t\tlog.Debugln(\"[OpenVPN-Inbound](%s) UDP %s -> :%d dial failed: %v\", f.name, flow.Source, dstPort, err)\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tlog.Infoln(\"[OpenVPN-Inbound](%s) UDP %s -> %s -> 127.0.0.1:%d\", f.name, flow.Source, flow.Destination, dstPort)\n"
                    "\tdone := make(chan struct{})\n"
                    "\tvar closeOnce sync.Once\n"
                    "\tcloseAll := func() {\n"
                    "\t\tcloseOnce.Do(func() {\n"
                    "\t\t\tclose(done)\n"
                    "\t\t\t_ = stackConn.Close()\n"
                    "\t\t\t_ = localConn.Close()\n"
                    "\t\t})\n"
                    "\t}\n"
                    "\tdefer closeAll()\n"
                    "\tgo func() {\n"
                    "\t\tselect {\n"
                    "\t\tcase <-runCtx.Done():\n"
                    "\t\t\tcloseAll()\n"
                    "\t\tcase <-done:\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\tvar wg sync.WaitGroup\n"
                    "\twg.Add(2)\n"
                    "\tgo func() {\n"
                    "\t\tdefer wg.Done()\n"
                    "\t\tdefer closeAll()\n"
                    "\t\trbuf := make([]byte, 65535)\n"
                    "\t\tfor {\n"
                    "\t\t\t_ = stackConn.SetReadDeadline(time.Now().Add(60 * time.Second))\n"
                    "\t\t\tn, rerr := stackConn.Read(rbuf)\n"
                    "\t\t\tif rerr != nil {\n"
                    "\t\t\t\treturn\n"
                    "\t\t\t}\n"
                    "\t\t\tif n > 0 {\n"
                    "\t\t\t\tif _, werr := localConn.Write(rbuf[:n]); werr != nil {\n"
                    "\t\t\t\t\treturn\n"
                    "\t\t\t\t}\n"
                    "\t\t\t}\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\tgo func() {\n"
                    "\t\tdefer wg.Done()\n"
                    "\t\tdefer closeAll()\n"
                    "\t\trbuf := make([]byte, 65535)\n"
                    "\t\tfor {\n"
                    "\t\t\t_ = localConn.SetReadDeadline(time.Now().Add(60 * time.Second))\n"
                    "\t\t\tn, rerr := localConn.Read(rbuf)\n"
                    "\t\t\tif rerr != nil {\n"
                    "\t\t\t\treturn\n"
                    "\t\t\t}\n"
                    "\t\t\tif n > 0 {\n"
                    "\t\t\t\tif _, werr := stackConn.Write(rbuf[:n]); werr != nil {\n"
                    "\t\t\t\t\treturn\n"
                    "\t\t\t\t}\n"
                    "\t\t\t}\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\twg.Wait()\n"
                    "}\n"
                    if has_mipstack
                    else ""
                )

                outbound_patched += (
                    "\n// EnsureConnected actively establishes the OpenVPN tunnel and returns the\n"
                    "// server-assigned virtual IP prefixes.\n"
                    "func (o *OpenVPN) EnsureConnected(ctx context.Context) ([]netip.Prefix, error) {\n"
                    "\tif _, _, err := o.run(ctx); err != nil {\n"
                    "\t\treturn nil, err\n"
                    "\t}\n"
                    "\t_ = o.runLock.Acquire(context.Background(), 1)\n"
                    "\tout := append([]netip.Prefix(nil), o.prefixes...)\n"
                    "\to.runLock.Release(1)\n"
                    "\treturn out, nil\n"
                    "}\n\n"
                    "// ListenTCPOnStack binds a TCP listener on the OpenVPN userspace IP stack\n"
                    "// so external OpenVPN peers can connect inbound to local device services.\n"
                    "func (o *OpenVPN) ListenTCPOnStack(ctx context.Context, port uint16) (net.Listener, netip.AddrPort, error) {\n"
                    "\ttunDevice, _, err := o.run(ctx)\n"
                    "\tif err != nil {\n"
                    "\t\treturn nil, netip.AddrPort{}, err\n"
                    "\t}\n"
                    "\t_ = o.runLock.Acquire(context.Background(), 1)\n"
                    "\tprefixes := append([]netip.Prefix(nil), o.prefixes...)\n"
                    "\to.runLock.Release(1)\n"
                    "\tvar bindAddr netip.Addr\n"
                    "\tfor _, p := range prefixes {\n"
                    "\t\tif p.Addr().Unmap().Is4() {\n"
                    "\t\t\tbindAddr = p.Addr().Unmap()\n"
                    "\t\t\tbreak\n"
                    "\t\t}\n"
                    "\t}\n"
                    "\tif !bindAddr.IsValid() && len(prefixes) > 0 {\n"
                    "\t\tbindAddr = prefixes[0].Addr().Unmap()\n"
                    "\t}\n"
                    "\tif !bindAddr.IsValid() {\n"
                    "\t\treturn nil, netip.AddrPort{}, errors.New(\"openvpn has no assigned local ip\")\n"
                    "\t}\n"
                    "\tlocal := netip.AddrPortFrom(bindAddr, port)\n"
                    "\tln, err := tunDevice.ListenTCP(ctx, \"tcp\", local)\n"
                    "\tif err != nil {\n"
                    "\t\treturn nil, netip.AddrPort{}, err\n"
                    "\t}\n"
                    "\treturn ln, local, nil\n"
                    "}\n\n"
                    "// EnableInboundLocalForward actively connects OpenVPN and registers a full\n"
                    "// TCP/UDP forwarder on the userspace IP stack so any OpenVPN peer can reach\n"
                    "// any local service listening on this device via the OpenVPN virtual IP.\n"
                    "func (o *OpenVPN) EnableInboundLocalForward(ctx context.Context) (<-chan struct{}, []netip.Prefix, error) {\n"
                    "\ttunDevice, _, err := o.run(ctx)\n"
                    "\tif err != nil {\n"
                    "\t\treturn nil, nil, err\n"
                    "\t}\n"
                    "\t_ = o.runLock.Acquire(context.Background(), 1)\n"
                    "\tprefixes := append([]netip.Prefix(nil), o.prefixes...)\n"
                    "\tdone := o.sessionDone\n"
                    "\tif !o.inboundRegistered {\n"
                    + mipstack_register_branch
                    + "\t\t\tfwd := newOpenVpnLocalForwarder(o.name, prefixes)\n"
                    "\t\t\tif regErr := rf.RegisterForward(wireguard.ForwardOptions{Handler: fwd}); regErr != nil {\n"
                    "\t\t\t\to.runLock.Release(1)\n"
                    "\t\t\t\treturn nil, nil, regErr\n"
                    "\t\t\t}\n"
                    "\t\t\to.inboundRegistered = true\n"
                    "\t\t} else {\n"
                    "\t\t\to.runLock.Release(1)\n"
                    "\t\t\treturn nil, nil, fmt.Errorf(\"openvpn ip stack %T does not support inbound forwarding\", tunDevice)\n"
                    "\t\t}\n"
                    "\t}\n"
                    "\to.runLock.Release(1)\n"
                    "\tif done == nil {\n"
                    "\t\tclosed := make(chan struct{})\n"
                    "\t\tclose(closed)\n"
                    "\t\tdone = closed\n"
                    "\t}\n"
                    "\treturn done, prefixes, nil\n"
                    "}\n\n"
                    "type openVpnUdpFwdKey struct {\n"
                    "\tsrc     netip.AddrPort\n"
                    "\tdstPort uint16\n"
                    "}\n\n"
                    "type openVpnLocalForwarder struct {\n"
                    "\tname     string\n"
                    "\tprefixes []netip.Prefix\n"
                    "\tudpMu    sync.Mutex\n"
                    "\tudpConns map[openVpnUdpFwdKey]*net.UDPConn\n"
                    "}\n\n"
                    "func newOpenVpnLocalForwarder(name string, prefixes []netip.Prefix) *openVpnLocalForwarder {\n"
                    "\treturn &openVpnLocalForwarder{\n"
                    "\t\tname:     name,\n"
                    "\t\tprefixes: append([]netip.Prefix(nil), prefixes...),\n"
                    "\t\tudpConns: make(map[openVpnUdpFwdKey]*net.UDPConn),\n"
                    "\t}\n"
                    "}\n\n"
                    "func (f *openVpnLocalForwarder) isOwnAddr(addr netip.Addr) bool {\n"
                    "\taddr = addr.Unmap()\n"
                    "\tfor _, p := range f.prefixes {\n"
                    "\t\tif p.Addr().Unmap() == addr {\n"
                    "\t\t\treturn true\n"
                    "\t\t}\n"
                    "\t}\n"
                    "\treturn false\n"
                    "}\n\n"
                    "func (f *openVpnLocalForwarder) pipeTCP(runCtx context.Context, conn, localConn net.Conn) {\n"
                    "\tdone := make(chan struct{})\n"
                    "\tvar closeOnce sync.Once\n"
                    "\tcloseAll := func() {\n"
                    "\t\tcloseOnce.Do(func() {\n"
                    "\t\t\tclose(done)\n"
                    "\t\t\t_ = conn.Close()\n"
                    "\t\t\t_ = localConn.Close()\n"
                    "\t\t})\n"
                    "\t}\n"
                    "\tdefer closeAll()\n"
                    "\tgo func() {\n"
                    "\t\tselect {\n"
                    "\t\tcase <-runCtx.Done():\n"
                    "\t\t\tcloseAll()\n"
                    "\t\tcase <-done:\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\tvar wg sync.WaitGroup\n"
                    "\twg.Add(2)\n"
                    "\tgo func() {\n"
                    "\t\tdefer wg.Done()\n"
                    "\t\t_, _ = io.Copy(localConn, conn)\n"
                    "\t\tif cw, ok := localConn.(interface{ CloseWrite() error }); ok {\n"
                    "\t\t\t_ = cw.CloseWrite()\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\tgo func() {\n"
                    "\t\tdefer wg.Done()\n"
                    "\t\t_, _ = io.Copy(conn, localConn)\n"
                    "\t\tif cw, ok := conn.(interface{ CloseWrite() error }); ok {\n"
                    "\t\t\t_ = cw.CloseWrite()\n"
                    "\t\t}\n"
                    "\t}()\n"
                    "\twg.Wait()\n"
                    "}\n"
                    + mipstack_methods
                    + "\nfunc (f *openVpnLocalForwarder) NewConnection(ctx context.Context, conn net.Conn, metadata M.Metadata) error {\n"
                    "\tif !f.isOwnAddr(metadata.Destination.Addr) {\n"
                    "\t\t_ = conn.Close()\n"
                    "\t\treturn errors.New(\"destination is not local openvpn ip\")\n"
                    "\t}\n"
                    "\tdstPort := metadata.Destination.Port\n"
                    "\tdialCtx, cancel := context.WithTimeout(ctx, 3*time.Second)\n"
                    "\tvar d net.Dialer\n"
                    "\tlocalConn, err := d.DialContext(dialCtx, \"tcp4\", fmt.Sprintf(\"127.0.0.1:%d\", dstPort))\n"
                    "\tif err != nil {\n"
                    "\t\tlocalConn, err = d.DialContext(dialCtx, \"tcp6\", fmt.Sprintf(\"[::1]:%d\", dstPort))\n"
                    "\t}\n"
                    "\tcancel()\n"
                    "\tif err != nil {\n"
                    "\t\t_ = conn.Close()\n"
                    "\t\tlog.Debugln(\"[OpenVPN-Inbound](%s) TCP %s -> :%d refused/failed: %v\", f.name, metadata.Source, dstPort, err)\n"
                    "\t\treturn err\n"
                    "\t}\n"
                    "\tlog.Infoln(\"[OpenVPN-Inbound](%s) TCP %s -> %s -> 127.0.0.1:%d\", f.name, metadata.Source, metadata.Destination, dstPort)\n"
                    "\tf.pipeTCP(ctx, conn, localConn)\n"
                    "\treturn nil\n"
                    "}\n\n"
                    "func (f *openVpnLocalForwarder) NewPacket(ctx context.Context, key netip.AddrPort, packet *buf.Buffer, metadata M.Metadata, init func(N.PacketConn) N.PacketWriter) {\n"
                    "\tdefer packet.Release()\n"
                    "\tif !f.isOwnAddr(metadata.Destination.Addr) {\n"
                    "\t\treturn\n"
                    "\t}\n"
                    "\tdstPort := metadata.Destination.Port\n"
                    "\tfwdKey := openVpnUdpFwdKey{src: key, dstPort: dstPort}\n"
                    "\tf.udpMu.Lock()\n"
                    "\tuc, ok := f.udpConns[fwdKey]\n"
                    "\tif !ok {\n"
                    "\t\tvar dialErr error\n"
                    "\t\tuc, dialErr = net.DialUDP(\"udp4\", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(dstPort)})\n"
                    "\t\tif dialErr != nil {\n"
                    "\t\t\tf.udpMu.Unlock()\n"
                    "\t\t\treturn\n"
                    "\t\t}\n"
                    "\t\tf.udpConns[fwdKey] = uc\n"
                    "\t\twriter := init(nil)\n"
                    "\t\tdstMeta := metadata.Destination\n"
                    "\t\tgo func(conn *net.UDPConn, k openVpnUdpFwdKey) {\n"
                    "\t\t\tdefer func() {\n"
                    "\t\t\t\tf.udpMu.Lock()\n"
                    "\t\t\t\tif f.udpConns[k] == conn {\n"
                    "\t\t\t\t\tdelete(f.udpConns, k)\n"
                    "\t\t\t\t}\n"
                    "\t\t\t\tf.udpMu.Unlock()\n"
                    "\t\t\t\t_ = conn.Close()\n"
                    "\t\t\t}()\n"
                    "\t\t\tgo func() {\n"
                    "\t\t\t\t<-ctx.Done()\n"
                    "\t\t\t\t_ = conn.Close()\n"
                    "\t\t\t}()\n"
                    "\t\t\trbuf := make([]byte, 65535)\n"
                    "\t\t\tfor {\n"
                    "\t\t\t\t_ = conn.SetReadDeadline(time.Now().Add(60 * time.Second))\n"
                    "\t\t\t\tn, rerr := conn.Read(rbuf)\n"
                    "\t\t\t\tif rerr != nil {\n"
                    "\t\t\t\t\treturn\n"
                    "\t\t\t\t}\n"
                    "\t\t\t\tif n > 0 {\n"
                    "\t\t\t\t\treply := make([]byte, n)\n"
                    "\t\t\t\t\tcopy(reply, rbuf[:n])\n"
                    "\t\t\t\t\t_ = writer.WritePacket(buf.As(reply), dstMeta)\n"
                    "\t\t\t\t}\n"
                    "\t\t\t}\n"
                    "\t\t}(uc, fwdKey)\n"
                    "\t}\n"
                    "\tf.udpMu.Unlock()\n"
                    "\t_, _ = uc.Write(packet.Bytes())\n"
                    "}\n"
                )
            except ValueError as err:
                log(f"OpenVPN inbound patch skipped ({err}).")
                outbound_patched = None

    if push_patched is None and client_patched is None and outbound_patched is None and base_patched is None:
        log("No patches applied; skipping overlay.")
        return 0

    patched_mod_dir = os.path.join(tmp_dir, "mihomo")
    shutil.copytree(mihomo_dir, patched_mod_dir, symlinks=True)
    make_writable(patched_mod_dir)

    if push_patched is not None:
        with open(os.path.join(patched_mod_dir, "transport", "openvpn", "push.go"), "w", encoding="utf-8") as f:
            f.write(push_patched)
    if client_patched is not None:
        with open(os.path.join(patched_mod_dir, "transport", "openvpn", "client.go"), "w", encoding="utf-8") as f:
            f.write(client_patched)
    if base_patched is not None:
        with open(os.path.join(patched_mod_dir, "adapter", "outbound", "base.go"), "w", encoding="utf-8") as f:
            f.write(base_patched)
    if outbound_patched is not None:
        with open(os.path.join(patched_mod_dir, "adapter", "outbound", "openvpn.go"), "w", encoding="utf-8") as f:
            f.write(outbound_patched)

    log(f"Prepared patched mihomo module copy at {patched_mod_dir}")
    print(patched_mod_dir)
    return 0


if __name__ == "__main__":
    sys.exit(main())
