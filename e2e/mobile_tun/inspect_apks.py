"""Only admit test-only packages with two independent throwaway debug signers and local endpoints."""
from pathlib import Path
import hashlib
import re
import os
import subprocess as sp
import sys
import xml.etree.ElementTree as ET
import zipfile
from guard import require, PKG, PROBE
from stage import ICE

NS="{http://schemas.android.com/apk/res/android}"


def package_policy(xml, package):
    manifest=ET.fromstring(xml)
    require(manifest.get("package")==package,"wrong application ID")
    app=manifest.find("application")
    require(app is not None and app.get(NS+"testOnly")=="true" and app.get(NS+"debuggable")=="true",
            "require test-only debuggable package")
    perms={e.get(NS+"name") for e in manifest if e.tag.startswith("uses-permission")}
    require("android.permission.INTERNET" in perms and "android.permission.REQUEST_INSTALL_PACKAGES" not in perms,
            "wrong permission scope")
    if package==PROBE:
        require(perms=={"android.permission.ACCESS_NETWORK_STATE","android.permission.INTERNET"} and
                not list(manifest.iter("intent-filter")), "unexpected probe privileges or launcher")
    else:
        require(any(s.get(NS+"permission")=="android.permission.BIND_VPN_SERVICE" for s in app.findall("service")),
                "app lacks VpnService")


def inspect_apks(folder):
    fingerprints=[]
    for name,pkg in (("mobile",PKG),("probe",PROBE)):
        apk=folder/(name+".apk")
        manifest=sp.check_output(["apkanalyzer","manifest","print",str(apk)])
        package_policy(manifest,pkg)
        cert=sp.check_output([os.environ["ANDROID_HOME"]+"/build-tools/37.0.0/apksigner","verify","--print-certs",str(apk)],text=True)
        digests=re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-f]{64})$",cert,re.MULTILINE)
        expected=hashlib.sha256((folder/(name+".der")).read_bytes()).hexdigest()
        require(digests==[expected],"unexpected signing certificate")
        fingerprints.append(expected)
        with zipfile.ZipFile(apk) as z:
            code=b"".join(z.read(f) for f in z.namelist() if re.fullmatch("classes[0-9]*[.]dex",f))
            require(b"203.0.113.42" in code, "missing fixed QA target")
            for host in (b"sibirapp.duckdns.org", b"snezhnet.duckdns.org", b"sibir-cloud-api.ru", b"sibir-cloud-api.site"):
                require(host not in code,"production API in code")
            if pkg==PKG:
                require(b"10.0.2.2:18443" in code and b"203.0.113.42/32" in code, "missing local-only staging endpoints")
                require(hashlib.sha256(z.read("assets/ice/index.html")).hexdigest()==ICE, "unreviewed WebView")
                require(z.read("res/raw/qa_ca.pem")== (folder/"tls/ca.pem").read_bytes(),"test CA mismatch")
                for lib in ("libhev-socks5-tunnel.so","libhevsockstun.so","libcamo.so"):
                    require(z.getinfo("lib/x86_64/"+lib).file_size>0,"missing native input")
    require(len(set(fingerprints))==2,"shared signing identity")
    print("PASS two test-only QA packages, distinct ephemeral signers and fixed endpoints.")


if __name__=="__main__":
    inspect_apks(Path(sys.argv[1]))
