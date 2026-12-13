"""Fail closed unless all test processes run in an unprivileged loopback-only Linux network namespace."""
import json
import os
import socket
import subprocess
import sys


def verify(services=False):
    host = os.getenv("SVOI_HOST_NS")
    if (os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("SVOI_DISPOSABLE") != "github-hosted"
            or os.geteuid() == 0 or not host or os.readlink("/proc/self/ns/net") == host):
        raise RuntimeError("Not in the disposable, unprivileged TV namespace")
    if [name for _, name in socket.if_nameindex()] != ["lo"]:
        raise RuntimeError("Expected only the loopback interface")
    for family in ("-4", "-6"):
        routes = json.loads(subprocess.check_output(["ip", "-j", family, "route", "show", "table", "all"]))
        if any(r.get("dev") != "lo" or r.get("gateway") or r.get("dst") == "default" for r in routes):
            raise RuntimeError("Unexpected network route")
    print("Network: isolated namespace, unprivileged, lo only, no external IPv4/IPv6 routes", flush=True)
    if services:
        listeners = subprocess.check_output(["ss", "-H", "-ltn"], text=True).splitlines()
        for port in (8099, 10001, 10002):
            actual = [line.split()[3] for line in listeners if line.split()[3].endswith(f":{port}")]
            if actual != [f"127.0.0.1:{port}"]:
                raise RuntimeError(f"Missing or non-loopback listener: {port}")
        print("Fixtures: 127.0.0.1 ports 8099, 10001, 10002 only", flush=True)


if __name__ == "__main__":
    verify(services="--services" in sys.argv)
