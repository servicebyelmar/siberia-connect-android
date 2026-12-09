// Siberia Connect CAMO client (Go): local SOCKS5 -> camouflaged tunnel. Same protocol, config.json and modes as
// camo_vpn/client.py, built as a static executable for Android (packaged as libcamo.so) and other platforms.
//
//	camo --config config.json [--mode auto|standard|camo] [--listen 127.0.0.1:1080] [--status] [--watch-stdin]
//
// --watch-stdin: exit when stdin closes. The Android app starts this binary as a child process and keeps the
// pipe open; if the app process dies, the pipe closes and the tunnel exits instead of holding the SOCKS port.
package main

import (
	"encoding/binary"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"os/signal"
	"strconv"
	"sync"
	"syscall"
	"time"
)

var modes = map[string][]string{"camo": {"https"}, "standard": {"ws", "quic"}, "auto": {"https", "ws", "quic"}}

type Config struct {
	Server    string `json:"server"`
	Port      int    `json:"port"`
	Key       string `json:"key"`
	Mode      string `json:"mode"`
	Transport string `json:"transport"`
	Listen    string `json:"listen"`
	Cafile    string `json:"cafile"`
}

func logf(format string, a ...any) { log.Printf(format, a...) }

// transportsFor: transport order for a mode; in auto the preferred transport goes first.
func transportsFor(mode, preferred string) ([]string, error) {
	base, ok := modes[mode]
	if !ok {
		return nil, fmt.Errorf("mode must be one of auto, standard, camo")
	}
	out := append([]string{}, base...)
	if mode == "auto" {
		for i, t := range out {
			if t == preferred {
				out = append([]string{t}, append(out[:i:i], out[i+1:]...)...)
				break
			}
		}
	}
	return out, nil
}

func loadConfig(path string) (*Config, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	c := &Config{Port: 443, Mode: "auto", Transport: "https", Listen: "127.0.0.1:1080"}
	if err := json.Unmarshal(raw, c); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	if c.Server == "" || c.Key == "" {
		return nil, fmt.Errorf("%s: 'server' and 'key' are required", path)
	}
	if _, err := transportsFor(c.Mode, c.Transport); err != nil {
		return nil, err
	}
	if _, ok := map[string]bool{"https": true, "ws": true, "quic": true}[c.Transport]; !ok {
		return nil, fmt.Errorf("'transport' must be one of https, ws, quic")
	}
	return c, nil
}

// pipe splices a local TCP connection with a tunnel; EOF in either direction is passed on (half-close).
func pipe(t Tunnel, conn net.Conn) error {
	upErr := make(chan error, 1)
	go func() {
		buf := make([]byte, chunk-64) // a sealed block stays within one 16 KB frame
		for {
			n, err := conn.Read(buf)
			if n > 0 {
				if serr := t.Send(append([]byte{}, buf[:n]...)); serr != nil {
					upErr <- serr
					return
				}
			}
			if err != nil {
				upErr <- t.Send(nil)
				return
			}
		}
	}()
	var downErr error
	for {
		data, err := t.Recv()
		if err != nil || len(data) == 0 {
			if err != nil && !errors.Is(err, io.EOF) {
				downErr = err
			}
			break
		}
		if _, err := conn.Write(data); err != nil {
			downErr = err
			break
		}
	}
	if tc, ok := conn.(*net.TCPConn); ok {
		_ = tc.CloseWrite()
	}
	select { // let a half-closed peer finish sending
	case err := <-upErr:
		if downErr == nil {
			downErr = err
		}
	case <-time.After(time.Second):
	}
	return downErr
}

// handleSOCKS: SOCKS5 CONNECT, no auth (listen on localhost only).
func handleSOCKS(c *Client, conn net.Conn) {
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(30 * time.Second))
	hdr := make([]byte, 2)
	if _, err := io.ReadFull(conn, hdr); err != nil || hdr[0] != 5 {
		return
	}
	if _, err := io.ReadFull(conn, make([]byte, hdr[1])); err != nil {
		return
	}
	conn.Write([]byte{5, 0})
	req := make([]byte, 4)
	if _, err := io.ReadFull(conn, req); err != nil {
		return
	}
	var host string
	switch req[3] {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(conn, b); err != nil {
			return
		}
		host = net.IP(b).String()
	case 3:
		l := make([]byte, 1)
		if _, err := io.ReadFull(conn, l); err != nil {
			return
		}
		b := make([]byte, l[0])
		if _, err := io.ReadFull(conn, b); err != nil {
			return
		}
		host = string(b)
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(conn, b); err != nil {
			return
		}
		host = "[" + net.IP(b).String() + "]"
	default:
		return
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(conn, pb); err != nil {
		return
	}
	if req[1] != 1 {
		conn.Write([]byte{5, 7, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	target := host + ":" + strconv.Itoa(int(binary.BigEndian.Uint16(pb)))
	tr, tun, err := c.OpenTunnel(target)
	if err != nil {
		logf("socks %s: %v", target, err)
		conn.Write([]byte{5, 1, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer tun.Close()
	conn.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
	_ = conn.SetDeadline(time.Time{})
	if err := pipe(tun, conn); err != nil {
		c.engine.Report(tr, false, -1) // mid-stream reset is a DPI signal too
	}
}

func serve(c *Client, ln net.Listener) error {
	for {
		conn, err := ln.Accept()
		if err != nil {
			return err
		}
		go handleSOCKS(c, conn)
	}
}

func main() {
	log.SetFlags(log.LstdFlags)
	cfgPath := flag.String("config", "config.json", "client config (see config.example.json)")
	mode := flag.String("mode", "", "override config mode: auto|standard|camo")
	listen := flag.String("listen", "", "override config listen (host:port)")
	status := flag.Bool("status", false, "print this key's status (active/blocked/unknown) and exit")
	watchStdin := flag.Bool("watch-stdin", false, "exit when stdin closes (child process of an app)")
	flag.Parse()

	cfg, err := loadConfig(*cfgPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, "config error:", err)
		os.Exit(2)
	}
	if *mode != "" {
		cfg.Mode = *mode
	}
	if *listen != "" {
		cfg.Listen = *listen
	}
	trs, err := transportsFor(cfg.Mode, cfg.Transport)
	if err != nil {
		fmt.Fprintln(os.Stderr, "config error:", err)
		os.Exit(2)
	}
	c, err := NewClient(cfg.Server, cfg.Port, cfg.Key, cfg.Cafile, trs)
	if err != nil {
		fmt.Fprintln(os.Stderr, "client error:", err)
		os.Exit(2)
	}
	defer c.Close()

	if *status {
		s, err := c.KeyStatus()
		if err != nil {
			fmt.Fprintln(os.Stderr, "status error:", err)
			os.Exit(1)
		}
		if s == "" {
			s = "unknown"
		}
		fmt.Println(s)
		return
	}

	var ln net.Listener
	for i := 0; i < 30; i++ { // an app restarting the core may still have the previous instance exiting on this port
		if ln, err = net.Listen("tcp", cfg.Listen); err == nil || !errors.Is(err, syscall.EADDRINUSE) {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "listen error:", err)
		os.Exit(1)
	}
	logf("SOCKS5 on %s, mode %s, transports %v", cfg.Listen, cfg.Mode, trs)
	stop := make(chan struct{})
	var once sync.Once
	quit := func() { once.Do(func() { close(stop); ln.Close() }) }
	go c.engine.Watch(c.Probe, 30*time.Second, stop)
	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	go func() { <-sig; quit() }()
	if *watchStdin {
		go func() { io.Copy(io.Discard, os.Stdin); logf("stdin closed: parent gone, exiting"); quit() }()
	}
	_ = serve(c, ln)
}
