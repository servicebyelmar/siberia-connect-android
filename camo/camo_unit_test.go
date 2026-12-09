package main

// Unit tests that need nothing but Go (also run in the Android repo CI). End-to-end tests against the real
// Python server live in camo_e2e_test.go (only in the server repo, camo_vpn/go).

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"testing"
	"time"
)

const unitSecret = "go-test-secret"

func TestEngineRules(t *testing.T) {
	e := NewEngine([]string{"https", "ws", "quic"})
	e.Report("https", true, 0.05)
	e.Report("https", false, -1)
	if e.Current() != "https" {
		t.Fatal("one failure is noise")
	}
	e.Report("https", false, -1)
	if e.Current() != "ws" {
		t.Fatal("two in a row: rotate")
	}
	e.Report("https", false, -1)
	e.Report("https", false, -1)
	if e.Current() != "ws" {
		t.Fatal("fallback results must not judge the active wrapper")
	}
	for i := 0; i < 3; i++ {
		e.Report("ws", true, 0.05)
	}
	e.Report("ws", true, 1.0)
	e.Report("ws", true, 1.0) // 20x slower = throttling
	if e.Current() != "quic" {
		t.Fatalf("throttling must rotate, current %s", e.Current())
	}
	if o := e.Order(); strings.Join(o, ",") != "quic,https,ws" {
		t.Fatalf("order %v", o)
	}
}

func TestPaddingHidesSizes(t *testing.T) {
	b := newBox(unitSecret)
	for _, n := range []int{0, 1, 1000, 16000} {
		data := bytes.Repeat([]byte("z"), n)
		got, err := b.Open(b.Seal(data))
		if err != nil || !bytes.Equal(got, data) {
			t.Fatalf("roundtrip %d: %v", n, err)
		}
	}
	sizes := map[int]bool{}
	var all []int
	for i := 0; i < 300; i++ {
		l := len(b.Seal([]byte("k")))
		sizes[l] = true
		all = append(all, l)
	}
	sort.Ints(all)
	if len(sizes) < 150 || all[150] < 400 || all[150] > 2500 || all[299] > chunk+200 {
		t.Fatalf("padding sizes look wrong: distinct %d median %d max %d", len(sizes), all[150], all[299])
	}
}

func TestConfigAndModes(t *testing.T) {
	if o, _ := transportsFor("auto", "ws"); strings.Join(o, ",") != "ws,https,quic" {
		t.Fatalf("auto/ws %v", o)
	}
	if o, _ := transportsFor("camo", ""); strings.Join(o, ",") != "https" {
		t.Fatal("camo")
	}
	if o, _ := transportsFor("standard", ""); strings.Join(o, ",") != "ws,quic" {
		t.Fatal("standard")
	}
	if _, err := transportsFor("turbo", ""); err == nil {
		t.Fatal("bad mode accepted")
	}
	p := filepath.Join(t.TempDir(), "c.json")
	os.WriteFile(p, []byte(`{"server":"vpn.example.com","key":"k"}`), 0o600)
	c, err := loadConfig(p)
	if err != nil || c.Port != 443 || c.Listen != "127.0.0.1:1080" || c.Mode != "auto" {
		t.Fatalf("defaults: %+v %v", c, err)
	}
	os.WriteFile(p, []byte(`{"server":"vpn.example.com"}`), 0o600)
	if _, err := loadConfig(p); err == nil {
		t.Fatal("missing key accepted")
	}
}


// ---------------- TLS fingerprint ----------------

func isGrease(v uint16) bool { return v&0x0F0F == 0x0A0A && v>>8 == v&0xFF }

// captureHello: what our dialChrome sends as the first TLS record.
func captureHello(t *testing.T, h1only bool) (ciphers, order []uint16, exts map[uint16][]byte) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	got := make(chan []byte, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			got <- nil
			return
		}
		buf := make([]byte, 16384)
		c.SetReadDeadline(time.Now().Add(5 * time.Second))
		n, _ := io.ReadAtLeast(c, buf, 5)
		rl := int(binary.BigEndian.Uint16(buf[3:5]))
		for n < 5+rl {
			m, err := c.Read(buf[n:])
			if err != nil {
				break
			}
			n += m
		}
		c.Close()
		got <- buf[:n]
	}()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	dialChrome(ctx, ln.Addr().String(), "example.com", nil, h1only) // handshake fails, we only need the hello
	rec := <-got
	if len(rec) < 5 || rec[0] != 0x16 {
		t.Fatal("no TLS handshake record")
	}
	hs := rec[5:]
	p := 4 + 2 + 32
	p += 1 + int(hs[p])
	n := int(binary.BigEndian.Uint16(hs[p:]))
	for i := p + 2; i < p+2+n; i += 2 {
		ciphers = append(ciphers, binary.BigEndian.Uint16(hs[i:]))
	}
	p += 2 + n
	p += 1 + int(hs[p])
	end := p + 2 + int(binary.BigEndian.Uint16(hs[p:]))
	p += 2
	exts = map[uint16][]byte{}
	for p < end {
		typ, ln := binary.BigEndian.Uint16(hs[p:]), int(binary.BigEndian.Uint16(hs[p+2:]))
		order = append(order, typ)
		exts[typ] = hs[p+4 : p+4+ln]
		p += 4 + ln
	}
	return
}

func TestClientHelloLooksLikeChrome(t *testing.T) {
	for _, h1 := range []bool{false, true} {
		ciphers, order, exts := captureHello(t, h1)
		greaseC, greaseE := false, false
		for _, c := range ciphers {
			greaseC = greaseC || isGrease(c)
		}
		for _, e := range order {
			greaseE = greaseE || isGrease(e)
		}
		if !greaseC || !greaseE {
			t.Fatal("no GREASE: not a Chrome ClientHello")
		}
		if _, ok := exts[27]; !ok {
			t.Fatal("no compress_certificate (Chrome/BoringSSL)")
		}
		g := exts[10]
		pq := false
		for i := 2; i+1 < len(g); i += 2 {
			pq = pq || binary.BigEndian.Uint16(g[i:]) == 0x11EC
		}
		if !pq {
			t.Fatal("no X25519MLKEM768 group (Chrome 131+)")
		}
		_, alps1 := exts[17513]
		_, alps2 := exts[17613]
		hasH2 := bytes.Contains(exts[16], []byte("\x02h2"))
		if h1 && (hasH2 || alps1 || alps2) {
			t.Fatal("wss:// hello must offer http/1.1 only and no ALPS, like Chrome")
		}
		if !h1 && (!hasH2 || !(alps1 || alps2)) {
			t.Fatal("fetch hello must offer h2 with ALPS, like Chrome")
		}
	}
}
