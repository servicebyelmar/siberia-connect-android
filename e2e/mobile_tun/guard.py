"""Fail closed on any non-ephemeral host, external route, fixture escape or non-stock guest."""
import ipaddress
import json
import os
import re
from pathlib import Path
import socket
import subprocess as sp
import sys

PKG = "com.siberiaconnect.vpn.qatun"
PROBE = "org.example.scqatun.observer"
AVD = "emulator-5554"
PORTS = (18443, 19001, 19002, 19003)


def require(ok, label):
    if not ok:
        raise RuntimeError(label)


def validate_net(host, here, uid, caps, nnp, hosted, interfaces, addresses, routes, listeners=None):
    require(hosted and uid != 0 and not int(caps, 16) and nnp == "1", "require disposable unprivileged runner")
    require(host and here != host and interfaces == ["lo"], "require fresh loopback-only namespace")
    require(addresses and all(ipaddress.ip_address(a).is_loopback for a in addresses), "non-loopback address")
    for route in routes:
        require(route.get("dev") == "lo" and not route.get("gateway"), "external gateway/device")
        dst = route.get("dst", "default")
        require(dst != "default" and (ipaddress.ip_network(dst, strict=False).is_loopback or
                (dst == "ff00::/8" and route.get("type") == "multicast")), "unsafe route")
    if listeners is not None:
        for port in PORTS:
            sockets = [a for a in listeners if a.endswith(f":{port}")]
            require(sockets == [f"127.0.0.1:{port}"], "missing or exposed QA-only listener")


def verify(services=False):
    require(os.getenv("GITHUB_ACTIONS")=="true" and os.getenv("SC_RUNNER")=="github-hosted",
            "not a disposable GitHub runner")
    status = {a: b.strip() for line in Path("/proc/self/status").read_text().splitlines()
              for a, b in [line.split(":", 1)]}
    def ip(*args):
        return json.loads(sp.check_output(["ip", "-j", *args], timeout=5))
    listening = None
    if services:
        listening = [x.split()[3] for x in sp.check_output(["ss", "-H", "-ltn"], text=True, timeout=5).splitlines()]
    validate_net(os.getenv("SC_HOST_NS"), os.readlink("/proc/self/ns/net"), os.geteuid(), status["CapEff"],
                 status["NoNewPrivs"], os.getenv("GITHUB_ACTIONS") == "true" and os.getenv("SC_RUNNER") == "github-hosted",
                 [name for _, name in socket.if_nameindex()],
                 [a["local"] for item in ip("address", "show") for a in item["addr_info"]],
                 ip("-4", "route", "show", "table", "all")+ip("-6", "route", "show", "table", "all"), listening)


def adb(*args, timeout=25):
    require(os.getenv("ANDROID_SERIAL") == AVD, "unexpected serial")
    return sp.check_output(["adb", "-s", AVD, *args], text=True, timeout=timeout).strip()


def guest(clean):
    verify(services=True)
    devices = sp.check_output(["adb", "devices"], text=True, timeout=10).splitlines()[1:]
    require([d.strip().split() for d in devices if d.strip()] == [[AVD, "device"]], "unexpected adb device(s)")
    require(adb("shell", "getprop", "ro.build.version.sdk") == "34", "wrong API")
    require(any(adb("shell","getprop",k) == "1" for k in ("ro.kernel.qemu","ro.boot.qemu")), "not emulator")
    require(adb("shell", "id", "-u") == "2000", "adb must be standard shell")
    pkgs = {p.removeprefix("package:") for p in adb("shell", "pm", "list", "packages").splitlines()}
    own = {p for p in pkgs if p.startswith("com.siberiaconnect.vpn") or p == PROBE}
    require(own == (set() if clean else {PKG, PROBE}), "unexpected apps")
    if not clean:
        uids = {}
        for line in adb("shell", "pm", "list", "packages", "-U").splitlines():
            match = re.fullmatch(r"package:(\S+) uid:(\d+)", line.strip())
            if match and match[1] in (PKG, PROBE):
                uids[match[1]] = int(match[2])
        require(len(set(uids.values())) == 2 and min(uids.values()) >= 10000, "expected independent application UIDs")


if __name__ == "__main__":
    verify("--services" in sys.argv)
    print("Network guard passed: private namespace, only loopback, no default route or capabilities.")
