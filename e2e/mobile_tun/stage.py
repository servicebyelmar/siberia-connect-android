"""Create an isolated source COPY with test-only constants. The checked-out source is not edited."""
import hashlib
from pathlib import Path
import shutil
import subprocess as sp
import sys
import xml.etree.ElementTree as ET

from guard import require

SOURCE="9706e8fd843211db7c12b7523631e07ed669af59"
TREE="5bb0d749d80badd7e882c982152ad44729de979d"
ICE="80e06d8418de2ffd243d3ab3b8b86639a77ae95106681f6d796c0a696abde7ee"
NETWORK="""<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors><certificates src="@raw/qa_ca"/></trust-anchors>
    </base-config>
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">203.0.113.42</domain>
    </domain-config>
</network-security-config>"""
OVERLAY="""<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools">
    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" tools:node="remove"/>
    <application android:testOnly="true" android:usesCleartextTraffic="false"
        tools:replace="android:usesCleartextTraffic" />
</manifest>"""

def replace(path, changes):
    text=path.read_text()
    for before, after in changes:
        require(text.count(before)==1, "source changed: "+path.name)
        text=text.replace(before,after,1)
    path.write_text(text)


def make_tls(root):
    root.mkdir(mode=0o700)
    def run(*args):
        sp.run(["openssl",*args],cwd=root,stdout=sp.DEVNULL,stderr=sp.DEVNULL,check=True)
    (root/"ext").write_text("subjectAltName=IP:10.0.2.2\nbasicConstraints=critical,CA:FALSE\nextendedKeyUsage=serverAuth\n")
    run("req","-x509","-newkey","rsa:2048","-nodes","-days","1","-subj","/CN=Ephemeral Mobile QA CA",
        "-addext","basicConstraints=critical,CA:TRUE","-keyout","ca.key","-out","ca.pem")
    run("req","-new","-newkey","rsa:2048","-nodes","-subj","/CN=10.0.2.2","-keyout","leaf.key","-out","leaf.csr")
    run("x509","-req","-days","1","-in","leaf.csr","-CA","ca.pem","-CAkey","ca.key","-CAcreateserial",
        "-extfile","ext","-out","leaf.pem")
    run("verify","-CAfile","ca.pem","-verify_ip","10.0.2.2","leaf.pem")


def stage(src, out):
    src=src.resolve()
    out=out.resolve()
    require(not out.exists() and not out.is_relative_to(src), "only a new temporary directory outside source is allowed")
    def git(*args):
        return sp.check_output(["git","-C",str(src),*args],text=True).strip()
    require(git("rev-parse","HEAD")==SOURCE and git("rev-parse","HEAD^{tree}")==TREE,"wrong commit or tree")
    require(not git("status","--porcelain","--untracked-files=no","--","V2rayNG"), "tracked source differs")
    out.mkdir(mode=0o700)
    # Copy only tracked Android files from the exact pinned revision.
    paths=git("ls-files","-z","--","V2rayNG").split("\x00")
    for rel in filter(None,paths):
        target=out/rel
        require(not (src/rel).is_symlink() and (src/rel).is_file() and target.resolve().is_relative_to(out),"unexpected source entry")
        target.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(src/rel,target)
    make_tls(out/"tls")
    app=out/"V2rayNG/app"
    base=app/"src/main/java/com/v2ray/ang"
    res=app/"src/main/res"
    mobile=base/"ui/sc"
    require(hashlib.sha256((app/"src/icetest/assets/ice/index.html").read_bytes()).hexdigest()==ICE, "unreviewed ICE UI")
    replace(app/"build.gradle.kts", [
        ('applicationId = "com.siberiaconnect.vpn"','applicationId = "com.siberiaconnect.vpn.qatun"'),
        ('    buildTypes {','    buildTypes {\n        getByName("debug") { signingConfig = null }')])
    # Let AGP choose the debug flag. The same test-only manifest goes through release lint and debug packaging.
    for build_type in ("Release","Debug"):
        variant=app/("src/playstoreMobile"+build_type)
        variant.mkdir()
        (variant/"AndroidManifest.xml").write_text(OVERLAY)
        ET.parse(variant/"AndroidManifest.xml")
    (res/"raw").mkdir(exist_ok=True)
    shutil.copyfile(out/"tls/ca.pem",res/"raw/qa_ca.pem")
    (res/"xml/network_security_config.xml").write_text(NETWORK)
    (res/"xml/network_security_config_e2e.xml").write_text(NETWORK)
    replace(res/"values/strings.xml",[('name="app_name" translatable="false">Siberia Connect<','name="app_name" translatable="false">SC Mobile QA<')])
    replace(mobile/"ScActivity.kt",[
        ('const val PRIMARY_HOST = "sibirapp.duckdns.org"','const val PRIMARY_HOST = "10.0.2.2:18443"'),
        ('const val FALLBACK_HOST = "sibir-cloud-api.ru:9443"','const val FALLBACK_HOST = "10.0.2.2:18443"'),
        ('const val RU_ROUTING = """[','const val RU_ROUTING = """[\n {"remarks":"QA fixed destination only","outboundTag":"proxy","ip":["203.0.113.42/32"],"port":"18080","network":"tcp"},')])
    replace(base/"handler/ScLock.kt",[
        ('setOf("snezhnet.duckdns.org", "sibirapp.duckdns.org", "sibir-cloud-api.ru")','setOf("10.0.2.2")'),
        ('listOf("snezhnet.duckdns.org:2096", "sibir-cloud-api.ru:9443")','listOf("10.0.2.2:18443")'),
        ('const val PUBLIC_EDGE = "sibirapp.duckdns.org"','const val PUBLIC_EDGE = "10.0.2.2:18443"')])
    replace(base/"handler/ScUpdater.kt",[('listOf("https://sibirapp.duckdns.org/app/dl/", "https://sibir-cloud-api.site/dl/")','listOf("https://10.0.2.2:18443/app/dl/")')])
    replace(base/"AppConfig.kt",[('"https://www.gstatic.com/generate_204"','"http://203.0.113.42:18080/check"'),
                                  ('"https://www.google.com/generate_204"','"http://203.0.113.42:18080/check"')])
    replace(base/"handler/ScWatchdog.kt",[('"https://speed.cloudflare.com/__down?bytes=131072"','"http://203.0.113.42:18080/bulk"'),
                                            ('"https://proof.ovh.net/files/1Mb.dat"','"http://203.0.113.42:18080/bulk"')])
    replace(base/"handler/ScTelemetry.kt",[('tcp("1.1.1.1")','tcp("10.0.2.2")'),('tcp("8.8.8.8")','tcp("10.0.2.2")'),
        ('InetSocketAddress(ip, 443)','InetSocketAddress(ip, 18443)'),
        ('"http://connectivitycheck.gstatic.com/generate_204"','"https://10.0.2.2:18443/check"')])
    wrapper=out/"V2rayNG/gradle/wrapper/gradle-wrapper.properties"
    with wrapper.open("a") as f:
        f.write("\ndistributionSha256Sum=21bd5da2de49b642904077f38c0efdc7778e92b3ed0889392dca61b97e389607\n")
    for item in (res/"xml/network_security_config.xml",res/"values/strings.xml"):
        ET.parse(item)
    for entry in ("ScMobileServers.kt","ScAccount.kt","ScWebPolicy.kt"):
        f=mobile/entry
        require(f.read_bytes()==(src/f.relative_to(out)).read_bytes(),"test changed source logic")
    print("Pinned copy prepared; unchanged UI, login logic and WebView trust policy; single QA /32, test-only package and local CA.")


if __name__=="__main__":
    stage(Path(sys.argv[1]), Path(sys.argv[2]))
