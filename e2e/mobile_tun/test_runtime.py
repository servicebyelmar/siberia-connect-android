"""Local deterministic checks only. No AVD, production routes, Android signing or network listener."""
import ast
import base64
import io
import hashlib
from pathlib import Path
from types import SimpleNamespace
import subprocess as sp
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import unquote
import xml.etree.ElementTree as ET
from guard import validate_net, verify, PORTS, PROBE, PKG
from inspect_apks import package_policy
from fixture import State, Endpoint, DEST
from flow import positive, observation, DIALOG, install_pair
from stage import make_tls, OVERLAY, NETWORK, ICE
from guard import guest, AVD


class Wire:
    def __init__(self, value):
        self.input=io.BytesIO(value)
        self.output=bytearray()

    def settimeout(self, value):
        pass

    def makefile(self, mode, buffering):
        if mode!="rb":
            raise ValueError()
        return self.input

    def sendall(self, value):
        self.output.extend(value)


def exchange(state, path, node="KZ",dest=DEST):
    script=b"\x05\x01\x00\x05\x01\x00\x01"+dest+f"GET {path} HTTP/1.1\r\nHost: 203.0.113.42:18080\r\n\r\n".encode()
    wire=Wire(script)
    Endpoint(wire,("127.0.0.1",100),SimpleNamespace(state=state,node=node))
    return bytes(wire.output)


def sample():
    return dict(host="net:[12]",here="net:[15]",uid=1001,caps="0",nnp="1",hosted=True,interfaces=["lo"],
                addresses=["127.0.0.1","::1"],routes=[{"dev":"lo","dst":"127.0.0.0/8"},{"dev":"lo","dst":"::1"}],
                listeners=["127.0.0.1:"+str(p) for p in PORTS])


def dialog():
    return [{"text":text,"package":DIALOG,"resource-id":rid,"enabled":"true","clickable":"true"} for text,rid in
            (("Connection request","title"),("SC Mobile QA wants to set up a VPN connection",DIALOG+":id/warning"),
             ("CANCEL","android:id/button2"),("OK","android:id/button1"))]


class RuntimeTests(unittest.TestCase):
    def test_temp_avd_guards(self):
        # No Android binary runs in this test: stand-ins only emit tiny metadata inside the test directory.
        with tempfile.TemporaryDirectory(prefix="sc-mobile-gate.") as root:
            home=Path(root)/"home"
            home.mkdir()
            sdk=Path(root)/"sdk"
            (sdk/"emulator").mkdir(parents=True)
            ini=home/".android/avd/sc-mobile-isolated.ini"
            conf=ini.with_suffix(".avd")/"config.ini"
            manager=sdk/"avdmanager"
            emulator=sdk/"emulator/emulator"
            manager.write_text("""#!/bin/bash
set -euo pipefail
[[ "$1" == create && "$2" == avd && "$3" == -n && "$4" == sc-mobile-isolated ]]
[[ "$5" == -k && "$6" == 'system-images;android-34;default;x86_64' && "$7" == --device && "$8" == pixel_6 ]]
[[ "$9" == -p && "${10}" == "$ANDROID_AVD_HOME/sc-mobile-isolated.avd" ]]
mkdir "${10}"
echo "path=${10}" > "$ANDROID_AVD_HOME/$4.ini"
echo 'image.sysdir.1=system-images/android-34/default/x86_64/' > "${10}/config.ini"
""")
            emulator.write_text("""#!/bin/bash
[[ "$1" == -list-avds ]] || exit 1
echo sc-mobile-isolated
""")
            for f in (manager,emulator):
                f.chmod(0o700)
            env=dict(HOME=str(home),XDG_CONFIG_HOME=str(home/".config"),SC_RUNNER="github-hosted",GITHUB_ACTIONS="true",
                     ANDROID_HOME=str(sdk),ANDROID_USER_HOME=str(home/".android"),ANDROID_EMULATOR_HOME=str(home/".android"),
                     ANDROID_AVD_HOME=str(ini.parent),PATH=str(sdk)+":/bin:/usr/bin")
            def run(step,**changes):
                return sp.run(["bash","avd.sh",step],env=env|changes,capture_output=True,timeout=8).returncode
            self.assertEqual(len(Path(root).name.split(".")[-1]),8)
            self.assertEqual(run("create"),0)
            self.assertEqual(run("verify"),0)
            self.assertNotEqual(run("create"),0)
            self.assertNotEqual(run("verify",ANDROID_AVD_HOME=str(home)),0)
            self.assertNotEqual(run("verify",ANDROID_USER_HOME=str(home)),0)
            self.assertNotEqual(run("verify",SC_RUNNER="self-hosted"),0)
            for path,wrong in ((ini,""),(ini,"path=/tmp/other"),(ini,ini.read_text()+"path=/tmp/other"),
                               (conf,""),(conf,conf.read_text().replace("x86_64","arm64-v8a")),
                               (emulator,"#!/bin/bash\necho unexpected\n")):
                original=path.read_text()
                path.write_text(wrong)
                self.assertNotEqual(run("verify"),0)
                path.write_text(original)
            other=home/"outside.ini"
            conf.rename(other)
            conf.symlink_to(other)
            self.assertNotEqual(run("verify"),0)

    def test_only_disposable_guest_and_independent_uids(self):
        replies={("getprop","ro.build.version.sdk"):"34",("getprop","ro.kernel.qemu"):"1",("id","-u"):"2000",
                 ("pm","list","packages"):f"package:{PKG}\npackage:{PROBE}",
                 ("pm","list","packages","-U"):f"package:{PKG} uid:10100\npackage:{PROBE} uid:10101"}
        with patch("guard.verify"), patch("guard.sp.check_output",return_value="List of devices attached\n"+AVD+"\tdevice\n"), \
                patch("guard.adb",side_effect=lambda _,*args:replies[args]):
            guest(False)
            for key,invalid in ((("id","-u"),"0"),(("getprop","ro.build.version.sdk"),"35"),
                                (("pm","list","packages"),"package:com.siberiaconnect.vpn"),
                                (("pm","list","packages","-U"),f"package:{PKG} uid:10100\npackage:{PROBE} uid:10100")):
                with patch.dict(replies,{key:invalid}),self.assertRaises(RuntimeError):
                    guest(False)

    def test_workflow_independent_static_scope(self):
        host=Path("host.sh").read_text()
        inner=Path("isolated.sh").read_text()
        probe=Path("Probe.java").read_text()
        staging=Path("stage.py").read_text()
        self.assertEqual(staging.count("203.0.113.42/32"),1)
        self.assertNotIn("0.0.0.0/0",staging)
        self.assertNotIn("::/0",staging)
        self.assertIn("getByAddress(new byte[]{(byte)203,0,113,42})",probe)
        self.assertIn("new InetSocketAddress(dst,18080)",probe)
        self.assertEqual(probe.count("s.connect("),1)
        self.assertIn("NetworkCapabilities.TRANSPORT_VPN",probe)
        self.assertIn("DOES NOT VERIFY",host)
        self.assertIn('"-Duser.home=$HOME"',host)
        self.assertIn('ANDROID_AVD_HOME="$HOME/.android/avd"',host)
        self.assertIn('ANDROID_AVD_HOME="$3/.android/avd"',host)
        self.assertIn('-validity 2',host)
        self.assertIn('-PscE2eHooks=false',host)
        self.assertLess(host.index('avd.sh" create'),host.index('bash gradlew'))
        self.assertLess(host.index("inspect_apks.py"),host.index("unshare --net"))
        self.assertLess(inner.index('avd.sh" verify'),inner.index("adb start-server"))
        self.assertLess(inner.index("guard.py"),inner.index("adb start-server"))
        self.assertEqual(inner.count("guard.py"),2)
        self.assertEqual(len(ICE),64)

    def test_android_gradle_owns_the_debug_flag(self):
        host=Path("host.sh").read_text()
        staging=Path("stage.py").read_text()
        self.assertNotIn("android:debuggable",OVERLAY)
        self.assertIn('android:testOnly="true"',OVERLAY)
        self.assertIn('getByName("debug") { signingConfig = null }',staging)
        self.assertIn('for build_type in ("Release","Debug")',staging)
        self.assertIn(":app:lintVitalPlaystoreMobileRelease :app:assemblePlaystoreMobileDebug",host)
        self.assertIn("apk/**/debug/SiberiaConnect_",host)
        self.assertNotIn("assemblePlaystoreMobileRelease",host)
        self.assertNotIn("-x lint",host)
        self.assertNotIn("abortOnError",staging)

    def test_signature_gate_is_binary_and_separate_from_the_probe(self):
        inspection=Path("inspect_apks.py").read_text()
        host=Path("host.sh").read_text()
        checker=Path("CertProof.java").read_text()
        self.assertNotIn("--print-certs",inspection)
        self.assertIn('sp.run(["java","-cp",cp,"CertProof",str(folder)],check=True)',inspection)
        self.assertIn('sp.run([sdk/"apksigner","verify",apk],check=True',inspection)
        self.assertIn('2defad215d7ff52968a409cde528cdaef7918b115e276b8e3378ca7a178e4180',host)
        self.assertIn('-d cert-classes "$qa/CertProof.java"',host)
        self.assertNotIn("cert-classes",next(row for row in host.splitlines() if "/d8" in row))
        self.assertIn("result.isVerified()",checker)
        self.assertIn("result.getSignerCertificates().size() == 1",checker)
        self.assertIn("MessageDigest.isEqual(actual.getEncoded(), expected)",checker)
        self.assertIn("!MessageDigest.isEqual(mobile, observer)",checker)

    def install_scenario(self, fault=""):
        with tempfile.TemporaryDirectory() as raw:
            root=Path(raw)
            payload={"mobile.apk":b"mobile-qa-bytes","probe.apk":b"observer-qa-bytes"}
            sums={app:hashlib.sha256(data).hexdigest() for app,data in payload.items()}
            for app,data in payload.items():
                (root/app).write_bytes(data)
            checksums=[sums[app]+"  "+app for app in payload]
            if fault=="swapped filenames":
                checksums.reverse()
            if fault=="missing checksum":
                checksums.pop()
            (root/"checked-apks.sha256").write_text("\n".join(checksums)+"\n")
            if fault=="post-check tamper":
                (root/"mobile.apk").write_bytes(b"other")
            packages={PKG:"mobile.apk",PROBE:"probe.apk"}
            paths={p:"/data/app/~~"+"a"*22+"==/"+p+"-"+"B_"*11+"==/base.apk" for p in packages}
            installed=[]
            def fake(*args,timeout=25):
                if args==("shell","pm","list","packages","-u","--user","0"):
                    return {"old":"package:android\npackage:"+PKG,"old probe":"package:android\npackage:"+PROBE,
                            "unavailable inventory":""}.get(fault,"package:android")
                if args[:5]==("install","--no-incremental","-t","--user","0"):
                    self.assertEqual(len(args),6)
                    self.assertEqual(Path(args[-1]),root/list(payload)[len(installed)])
                    if fault=="nonzero":
                        raise sp.CalledProcessError(1,args)
                    installed.append(Path(args[-1]).name)
                    return {"incremental":"Performing Incremental Install\nSuccess\nInstall command complete in 64 ms",
                            "ambiguous":"Failure\nSuccess","empty":"","duplicate":"Success\nSuccess",
                            "failure":"Failure [INSTALL_FAILED]","spoof":"NotSuccess"}.get(fault,"Performing Streamed Install\nSuccess")
                if args[:6]==("shell","pm","list","packages","-U","--user"):
                    self.assertEqual(args[6],"0")
                    package=args[7]
                    uid=10100 if package==PKG or fault=="shared UID" else 10101
                    line=f"package:{package} uid:{uid}"
                    return {"missing app":"","other app":"package:other uid:10100","wrong user":line.replace("uid:","uid:1"),
                            "privileged UID":"package:"+package+" uid:0","duplicate app":line+"\n"+line}.get(fault,line)
                if args[:5]==("shell","pm","path","--user","0"):
                    path=paths[args[5]]
                    line="package:"+path
                    return {"other path":"package:/data/local/tmp/base.apk","wrong app path":"package:"+paths[PROBE],
                            "unexpected split":line+"\n"+line,"missing path":"","malformed path":line+" suffix"}.get(fault,line)
                if args[:2]==("shell","sha256sum"):
                    package=next(p for p in packages if paths[p]==args[2])
                    self.assertIn(packages[package],installed)
                    return {"wrong hash":"0"*64+"  "+args[2],"hash wrong path":sums[packages[package]]+"  /tmp/x",
                            "no hash":"", "crossed hash":sums["probe.apk"]+"  "+args[2]}.get(fault,sums[packages[package]]+"  "+args[2])
                raise AssertionError("Unexpected call")
            with patch("flow.guest") as guard,patch("flow.verify") as net,patch("flow.adb",side_effect=fake),patch("builtins.print"):
                install_pair(root)
                self.assertEqual([x.args for x in guard.call_args_list],[(True,),(False,)])
                self.assertEqual([x.args for x in net.call_args_list],[(True,),(True,)])
                self.assertEqual(installed,list(payload))

    def test_exact_package_path_sha_and_two_uids(self):
        self.install_scenario()
        host=Path("host.sh").read_text()
        self.assertLess(host.index("inspect_apks.py"),host.index("sha256sum mobile.apk probe.apk"))
        self.assertLess(host.index("sha256sum mobile.apk probe.apk"),host.index("unshare --net"))
        self.assertNotIn('"pull"',Path("flow.py").read_text())

    def test_install_transport_and_preexisting_apps_rejected(self):
        with self.assertRaises(sp.CalledProcessError):
            self.install_scenario("nonzero")
        for fault in ("old","old probe","unavailable inventory","incremental","ambiguous","empty","duplicate","failure","spoof"):
            with self.subTest(fault=fault),self.assertRaises(RuntimeError):
                self.install_scenario(fault)

    def test_missing_ambiguous_and_wrong_uid_paths_rejected(self):
        for fault in ("missing app","other app","wrong user","privileged UID","duplicate app","shared UID",
                      "other path","wrong app path","unexpected split","missing path","malformed path"):
            with self.subTest(fault=fault),self.assertRaises(RuntimeError):
                self.install_scenario(fault)

    def test_staged_and_device_hash_mismatch_rejected(self):
        for fault in ("swapped filenames","missing checksum","post-check tamper","wrong hash","hash wrong path","no hash","crossed hash"):
            with self.subTest(fault=fault),self.assertRaises(RuntimeError):
                self.install_scenario(fault)

    def test_namespace_success(self):
        validate_net(**sample())

    def test_wrong_namespace_rejected(self):
        for update in (dict(hosted=False),dict(uid=0),dict(caps="1"),dict(nnp="0"),dict(host=""),dict(here="net:[12]"),
                       dict(interfaces=["lo","eth0"]),dict(addresses=["192.0.2.1"]),dict(routes=[{"dev":"lo","dst":"default"}]),
                       dict(routes=[{"dev":"lo","dst":"::/0"}]),dict(routes=[{"dev":"eth0","dst":"127.0.0.1"}]),
                       dict(routes=[{"dev":"lo","dst":"127.0.0.1","gateway":"192.0.2.1"}]),dict(listeners=[]),
                       dict(listeners=sample()["listeners"]+["0.0.0.0:18443"])):
            with self.subTest(update=update),self.assertRaises(RuntimeError):
                validate_net(**(sample()|update))

    def test_guard_does_not_run_on_developer_pc(self):
        with patch.dict("os.environ",{},clear=True),self.assertRaises(RuntimeError):
            verify()

    def test_valid_consent_and_no_blind_click(self):
        self.assertEqual(positive(dialog())["resource-id"],"android:id/button1")
        for update in (dict(text=""),dict(package="other"),dict(enabled="false"),dict(clickable="false"),dict(**{"resource-id":"x"})):
            nodes=dialog()
            nodes[-1].update(update)
            self.assertIsNone(positive(nodes))
        bad=dialog()
        bad[1]["text"]="Siberia Connect wants to set up a VPN connection"
        for nodes in (bad,[],dialog()[:-1],dialog()+dialog()[-1:],dialog()[1:]):
            self.assertIsNone(positive(nodes))

    def test_api_only_local_and_nonrouting(self):
        state=State()
        status,body=state.contract("POST","/app/api/v1/device")
        self.assertEqual((status,body["status"]["state"]),(200,"active"))
        self.assertEqual(body["status"]["link"],"https://10.0.2.2:18443/sub/qa")
        status,body=state.contract("GET","/sub/qa")
        lines=unquote(base64.b64decode(body).decode()).strip().splitlines()
        self.assertEqual(len(lines),3)
        self.assertTrue(all(x.startswith("socks://10.0.2.2:19") for x in lines))
        self.assertIn("Ирбис",lines[2])
        self.assertEqual(state.contract("GET","/unexpected")[0],404)
        for mode in ("blocked","expired","device_limit","relogin"):
            state.mode=mode
            _,body=state.contract("POST","/app/api/v1/status")
            self.assertEqual((body["status"]["state"],body["status"]["link"]),(mode,""))

    def test_refused_and_degraded_are_different(self):
        state=State()
        state.mode="sub503"
        self.assertEqual(state.contract("GET","/sub/qa"),(503,b""))
        state.mode="status503"
        self.assertEqual(state.contract("POST","/app/api/v1/status")[0],503)
        state.mode="refused"
        status,reply=state.contract("GET","/sub/qa")
        self.assertEqual(status,200)
        self.assertIn("🔒 Ключ не принят",unquote(base64.b64decode(reply).decode()))

    def test_fixed_wire_only(self):
        q=State()
        self.assertIn(b"204 No Content", exchange(q,"/check"))
        self.assertIn(b"Content-Length: 131072", exchange(q,"/bulk"))
        for path in ("/","/probe/short","/other"):
            self.assertNotIn(b"HTTP/",exchange(q,path))
        self.assertNotIn(b"HTTP/",exchange(q,"/check",dest=DEST[:-1]+b"\x01"))
        self.assertNotIn(b"HTTP/",exchange(q,"/check",dest=b"\xc0\x00\x02\x01"+DEST[4:]))
        self.assertFalse(q.seen)

    def test_nonce_receipt_and_negative_controls(self):
        q=State()
        for i,node in enumerate(("NL","FI","KZ")):
            n=str(i)*32
            proof=exchange(q,"/probe/"+n,node)
            self.assertTrue(proof.endswith(("SCQA:"+n+":"+node).encode()))
            observation(node,node,q,n)
            self.assertNotIn(b"HTTP/",exchange(q,"/probe/"+n,node))
            with self.assertRaises(RuntimeError):
                observation("OFF","OFF",q,n)
        with self.assertRaises(RuntimeError):
            observation("KZ","KZ",q,"f"*32)
        with self.assertRaises(RuntimeError):
            observation("KZ","FI",q,"1"*32)
        observation("OFF","OFF",q,"a"*32)

    def test_controlled_outage_only_target_and_restore(self):
        q=State()
        q.down=True
        with self.assertRaises(RuntimeError):
            observation("OUTAGE","OUTAGE",q,"e"*32)
        self.assertNotIn(b"HTTP/",exchange(q,"/probe/"+"e"*32))
        observation("OUTAGE","OUTAGE",q,"e"*32)
        self.assertIn(b"HTTP/",exchange(q,"/probe/"+"a"*32,"FI"))
        q.down=False
        self.assertIn(b"HTTP/",exchange(q,"/probe/"+"b"*32))
        observation("KZ","KZ",q,"b"*32)

    def test_test_only_and_distinct_package_id(self):
        xml=Path("AndroidManifest.xml").read_text()
        package_policy(xml,PROBE)
        for other in (xml.replace(PROBE,"com.siberiaconnect.vpn"), xml.replace('testOnly="true"','testOnly="false"'),
                      xml.replace('debuggable="true"','debuggable="false"'), xml.replace("INTERNET","REQUEST_INSTALL_PACKAGES")):
            with self.assertRaises(RuntimeError):
                package_policy(other,PROBE)
        mock='<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="'+PKG+'"><uses-permission android:name="android.permission.INTERNET"/><application android:testOnly="true" android:debuggable="true"><service android:permission="android.permission.BIND_VPN_SERVICE"/></application></manifest>'
        package_policy(mock,PKG)
        with self.assertRaises(RuntimeError):
            package_policy(mock.replace("BIND_VPN_SERVICE","OTHER"),PKG)
        self.assertEqual([x.text for x in ET.fromstring(NETWORK).iter("domain")],["203.0.113.42"])
        self.assertNotIn('src="user"',NETWORK)
        ET.fromstring(OVERLAY)

    def test_ephemeral_ca_bound_to_emulator_alias(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)/"ca"
            make_tls(root)
            ret=sp.run(["openssl","verify","-CAfile","ca.pem","-verify_ip","127.0.0.1","leaf.pem"],cwd=root,capture_output=True)
            self.assertNotEqual(ret.returncode,0)

    def test_no_outgoing_client_or_unapproved_surface(self):
        body=Path("fixture.py").read_text()
        functions={x.func.attr for x in ast.walk(ast.parse(body)) if isinstance(x,ast.Call) and isinstance(x.func,ast.Attribute)}
        self.assertFalse(functions.intersection({"connect","create_connection","urlopen","request","getaddrinfo","socket","Popen","run"}))
        both=Path("host.sh").read_text()+Path("isolated.sh").read_text()+Path("flow.py").read_text()
        for denied in ("appops","adb root","ACTIVATE_VPN","upload-artifact","git push","logcat","secrets.","iptables","adb reverse"):
            self.assertNotIn(denied,both)
        for path in ("host.sh","isolated.sh","avd.sh"):
            sp.run(["bash","-n",path],check=True)
        inner=both.split("unshare --net -- /bin/bash -euc '",1)[1].split("' run ",1)[0]
        sp.run(["bash","-n"],input=inner,text=True,check=True)
        self.assertIn("exec setpriv",inner)
        self.assertIn("env -i",inner)


if __name__=="__main__":
    unittest.main(verbosity=2)
