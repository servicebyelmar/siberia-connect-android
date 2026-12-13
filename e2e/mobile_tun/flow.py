"""Disposable stock AVD with ordinary Android UI consent and synthetic local accounts only."""
import hashlib
import re
from secrets import token_hex
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from guard import PKG, PROBE, adb, require, verify, guest
from fixture import serve

DIALOG = "com.android.vpndialogs"
NAME = "SC Mobile QA"


def ui():
    name="/sdcard/scqa_"+token_hex(8)+".xml"
    status=adb("shell","uiautomator","dump",name)
    if name not in status:
        return []
    raw=adb("exec-out","cat",name)
    try:
        return [e.attrib for e in ET.fromstring(raw).iter("node")]
    except ET.ParseError:
        return []


def label(n):
    text, desc = n.get("text",""), n.get("content-desc","")
    return " ".join((text if text == desc else text+" "+desc).split())


def positive(nodes):
    # AOSP API 34, English. Abort rather than tapping an unrecognized dialog.
    if not nodes or {e.get("package") for e in nodes}!={DIALOG}:
        return None
    if not any(label(n)=="Connection request" for n in nodes):
        return None
    if not any(n.get("resource-id")==DIALOG+":id/warning" and
               label(n).startswith(NAME+" wants to set up a VPN connection") for n in nodes):
        return None
    if not any(n.get("resource-id")=="android:id/button2" and label(n).upper()=="CANCEL" for n in nodes):
        return None
    accepted=[n for n in nodes if n.get("resource-id")=="android:id/button1" and label(n).upper()=="OK"
              and n.get("enabled")=="true" and n.get("clickable")=="true"]
    return accepted[0] if len(accepted)==1 else None


def tap(node):
    rect=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",node.get("bounds",""))
    require(rect is not None, "no visible control")
    x,y,a,b=map(int,rect.groups())
    require(x<a and y<b and a<=3000 and b<=4000 and node.get("enabled")=="true","invalid bounds/disabled")
    adb("shell","input","tap",str((x+a)//2),str((y+b)//2))


def wait(label_name, get, seconds=45):
    until=time.monotonic()+seconds
    while time.monotonic()<until:
        verify(True)
        value=get()
        if value:
            return value
        time.sleep(0.65)
    raise RuntimeError("timeout at "+label_name)


def find(pattern, seconds=45, package=PKG, click=False):
    def match():
        nodes=ui()
        for n in nodes:
            if n.get("package")==package and re.search(pattern,label(n)) and n.get("enabled")=="true":
                if click and n.get("clickable")!="true":
                    continue
                return n
        return None
    node=wait("visible control in "+package,match,seconds)
    if click:
        tap(node)
    return node


def consent():
    def requested():
        nodes=ui()
        if not nodes:
            return None
        if any(n.get("package")==DIALOG for n in nodes):
            require(positive(nodes),"unknown consent layout or unexpected app")
            return True
        return None
    wait("stock VPN request",requested,75)
    guest(False)
    ok=positive(ui())
    require(ok,"consent changed")
    tap(ok)
    print("PASS normal AOSP VPN permission prompt for SC Mobile QA",flush=True)


def ready():
    def check_home():
        nodes=ui()
        if not nodes:
            return False
        for n in nodes:
            if (n.get("package") in ("com.android.permissioncontroller","com.google.android.permissioncontroller")
                and n.get("resource-id","").endswith(":id/permission_deny_button")
                and any(NAME in label(e) and "notifications" in label(e) for e in nodes)):
                tap(n)
                return False
        return any(e.get("package")==PKG and "Выбор сервера" in label(e) for e in nodes)
    wait("mobile WebView",check_home,120)


def observation(result, expected, state, nonce):
    require(result==expected,"unexpected result from independent observer")
    if result in ("NL","FI","KZ"):
        require(state.seen.get(nonce)==result,"observer proof missing at expected test node")
    else:
        require(result in ("OFF","OUTAGE") and nonce not in state.seen,"unexpected direct response")
        if result=="OUTAGE":
            require(state.outages.get(nonce)=="KZ","missing matching KZ outage challenge")
        else:
            require(nonce not in state.outages,"direct probe reached the QA endpoint")


def probe(state,expected):
    guest(False)
    nonce=token_hex(16)
    adb("shell","am","start","-W","-n",PROBE+"/.Probe","--es","challenge",nonce)
    n=find("^SCQA:"+nonce+":[A-Z_]+$",25,PROBE)
    observation(label(n).split(":")[-1],expected,state,nonce)
    adb("shell","input","keyevent","KEYCODE_BACK")
    ready()
    print("PASS independent UID observation: "+expected,flush=True)


def select_node(country):
    find("Выбор сервера",click=True)
    names=" ".join(label(n) for n in ui() if n.get("package")==PKG)
    require(all(x in names for x in ("Казахстан","Нидерланды","Финляндия","Ирбис")),"missing country or node")
    find(country,click=True)
    find("Выбор сервера.*"+country)


def installed_app(package, expected_digest):
    # AOSP API 34: one new normal UID under user 0 and exactly one unsplit package.
    require(package in (PKG, PROBE), "unexpected QA identifier")
    listing=adb("shell","pm","list","packages","-U","--user","0",package)
    record=re.fullmatch(r"package:"+re.escape(package)+r" uid:(1[0-9]{4})",listing)
    require(record is not None, "missing, ambiguous or non-user-0 QA app")
    # Validate the entire Package Manager output before passing any file name back to adb.
    android_id=r"[A-Za-z0-9_-]{22}=="
    path_re=r"package:(/data/app/~~"+android_id+"/"+re.escape(package)+"-"+android_id+r"/base\.apk)"
    match=re.fullmatch(path_re,adb("shell","pm","path","--user","0",package))
    require(match is not None, "unexpected QA base.apk location or split")
    path=match[1]
    measured=adb("shell","sha256sum",path,timeout=60)
    require(re.fullmatch(re.escape(expected_digest)+r"[ \t]+"+re.escape(path),measured),
            "installed QA bytes differ from the checked signed APK")
    return int(record[1])


def install_pair(folder):
    guest(True)
    # Include retained and uninstalled entries. Do not repair, replace, grant or reuse a previous app.
    inventory=adb("shell","pm","list","packages","-u","--user","0").splitlines()
    require("package:android" in inventory and not any(
        p.startswith(("package:com.siberiaconnect.vpn","package:"+PROBE)) for p in inventory),
        "require clean disposable user 0")
    manifest=(folder/"checked-apks.sha256").read_text().splitlines()
    require(len(manifest)==2,"missing trusted APK checksums")
    uids=set()
    for (app,package),line in zip((("mobile.apk",PKG),("probe.apk",PROBE)),manifest):
        verify(True)
        digest=re.fullmatch(r"([a-f0-9]{64})  "+re.escape(app),line)
        require(digest is not None,"wrong QA filename or checksum")
        with (folder/app).open("rb") as source:
            require(hashlib.file_digest(source,"sha256").hexdigest()==digest[1],"staged APK changed after preflight")
        # adb() uses check_output, so a nonzero process status always aborts. No incremental or replace.
        result=adb("install","--no-incremental","-t","--user","0",str(folder/app),timeout=120)
        require(result.splitlines() in (["Performing Streamed Install","Success"],["Success"]),
                "missing unambiguous non-incremental install result for "+app)
        uid=installed_app(package,digest[1])
        require(uid not in uids,"shared QA UID")
        uids.add(uid)
        print("PASS "+app+": exact fresh user-0 identity, base path and signed APK SHA-256.",flush=True)
    guest(False)
    print("PASS two fresh, separate QA UIDs with identical bytes to the preverified packages.",flush=True)


def run(folder):
    verify()
    with serve(folder/"tls") as state:
        install_pair(folder)
        adb("shell","am","start","-W","-n",PKG+"/com.v2ray.ang.ui.sc.ScActivity")
        ready()
        require(state.counts[("sub","active")]>0,"fixture profile not loaded")
        probe(state,"OFF")
        select_node("Казахстан")
        find("^Подключиться$",click=True)
        consent()
        find("^Подключено$",75)
        probe(state,"KZ")
        select_node("Финляндия")
        find("^Подключено$",75)
        probe(state,"FI")
        select_node("Казахстан")
        find("^Подключено$",75)
        probe(state,"KZ")
        # No cellular/network changes on host: inject a controlled one-node response outage in memory.
        state.down=True
        probe(state,"OUTAGE")
        state.down=False
        probe(state,"KZ")
        find("^Отключиться$",click=True)
        find("^Отключено$")
        probe(state,"OFF")
        state.mode="status503"
        find("^Подключиться$",click=True)
        find("^Подключено$",75)
        require(state.counts[("status","status503")]>0,"status outage not reached")
        probe(state,"KZ")
        find("^Отключиться$",click=True)
        find("^Отключено$")
        probe(state,"OFF")
        state.mode="expired"
        find("^Подключиться$",click=True)
        find("Подписка закончилась")
        require(state.counts[("status","expired")]>0,"explicit refusal not reached")
        probe(state,"OFF")
        # A failed refresh must not undo the prior refusal; only an explicit active answer may do so.
        degraded_before=state.counts[("status","status503")]
        state.mode="status503"
        find("^Повторить$|^Подключиться$",click=True)
        wait("unavailable status after refusal",lambda:state.counts[("status","status503")]>degraded_before)
        find("Подписка закончилась")
        probe(state,"OFF")
        restored_before=state.counts[("status","active")]
        state.mode="active"
        find("^Повторить$|^Подключиться$",click=True)
        find("^Подключено$",75)
        require(state.counts[("status","active")]>restored_before,"no explicit reauthorization")
        probe(state,"KZ")
        find("^Отключиться$",click=True)
        find("^Отключено$")
        probe(state,"OFF")
        verify(True)
        print("PASS synthetic mobile TUN: restricted QA route only; not a production or physical network test.")


if __name__=="__main__":
    run(Path(sys.argv[1]))
