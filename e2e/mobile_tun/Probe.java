package org.example.scqatun.observer;

import android.app.Activity;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.LinkProperties;
import android.os.Build;
import android.os.Bundle;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** Separate non-launcher UID. One synthetic address, no selectable destination, no remote access. */
public final class Probe extends Activity {
    private static final String PKG="org.example.scqatun.observer";

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        String id = getIntent().getStringExtra("challenge");
        if (!PKG.equals(getPackageName()) || Build.VERSION.SDK_INT != 34 ||
                !(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish")) ||
                id == null || !id.matches("[0-9a-f]{32}")) {
            finish();
            return;
        }
        TextView display = new TextView(this);
        display.setText("QA observer");
        setContentView(display);
        new Thread(() -> {
            String result = runProbe(id);
            runOnUiThread(() -> display.setText("SCQA:" + id + ":" + result));
        },"qa-observer").start();
    }

    private String runProbe(String id) {
        ConnectivityManager cm=(ConnectivityManager)getSystemService(Context.CONNECTIVITY_SERVICE);
        Network net=cm.getActiveNetwork();
        NetworkCapabilities caps=cm.getNetworkCapabilities(net);
        LinkProperties links=cm.getLinkProperties(net);
        boolean vpn=caps!=null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        String name=links==null ? null : links.getInterfaceName();
        if (vpn && (name==null || !name.startsWith("tun"))) return "NO_TUN";
        boolean received=false;
        try (Socket s=new Socket(Proxy.NO_PROXY)) {
            s.setSoTimeout(3500);
            InetAddress dst=InetAddress.getByAddress(new byte[]{(byte)203,0,113,42});
            s.connect(new InetSocketAddress(dst,18080),3500);
            String req="GET /probe/" + id + " HTTP/1.1\r\nHost: 203.0.113.42:18080\r\nConnection: close\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            InputStream in=s.getInputStream();
            for(int x; data.size()<512 && (x=in.read())!=-1;) {
                received=true;
                data.write(x);
            }
            String reply=data.toString("US-ASCII");
            if (reply.isEmpty()) return vpn ? "OUTAGE" : "OFF";
            if (!vpn || !net.equals(cm.getActiveNetwork())) return "WRONG_PATH";
            for(String label:new String[]{"NL","FI","KZ"}) {
                if (reply.startsWith("HTTP/1.1 200 OK\r\n") && reply.endsWith("\r\n\r\nSCQA:"+id+":"+label)) return label;
            }
            return "INVALID";
        } catch (java.io.IOException unavailable) {
            if (received) return "INCOMPLETE";
            return vpn ? "OUTAGE" : "OFF";
        }
    }
}
