package main

import (
	"context"
	"crypto/x509"
	"fmt"
	"net"
	"os"
	"time"

	utls "github.com/refraction-networking/utls"
)

// Chrome on Android: what our requests look like (TLS ClientHello from utls, headers below).
const (
	userAgent = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
	secChUa   = `"Chromium";v="142", "Google Chrome";v="142", "Not_A Brand";v="99"`
)

// fetchHeaders: what Chrome adds to a same-origin fetch() / WebSocket.
func fetchHeaders(origin, mode string) map[string]string {
	dest := "empty"
	if mode == "websocket" {
		dest = "websocket"
	}
	return map[string]string{
		"User-Agent":         userAgent,
		"Accept":             "application/json, text/plain, */*",
		"Accept-Language":    "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7",
		"Origin":             origin,
		"Referer":            origin + "/",
		"Sec-Ch-Ua":          secChUa,
		"Sec-Ch-Ua-Mobile":   "?1",
		"Sec-Ch-Ua-Platform": `"Android"`,
		"Sec-Fetch-Dest":     dest,
		"Sec-Fetch-Mode":     mode,
		"Sec-Fetch-Site":     "same-origin",
	}
}

func loadRoots(cafile string) (*x509.CertPool, error) {
	if cafile == "" {
		return nil, nil // system roots (on Android: /system/etc/security/cacerts)
	}
	pem, err := os.ReadFile(cafile)
	if err != nil {
		return nil, err
	}
	p := x509.NewCertPool()
	if !p.AppendCertsFromPEM(pem) {
		return nil, fmt.Errorf("no certificates in %s", cafile)
	}
	return p, nil
}

// dialChrome opens TCP+TLS with Chrome's ClientHello. h1only: ALPN http/1.1 and no ALPS — what Chrome sends
// for wss://; otherwise ALPN h2,http/1.1 like a fetch() connection.
func dialChrome(ctx context.Context, addr, serverName string, roots *x509.CertPool, h1only bool) (*utls.UConn, error) {
	d := net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
	raw, err := d.DialContext(ctx, "tcp", addr)
	if err != nil {
		return nil, err
	}
	spec, err := utls.UTLSIdToSpec(utls.HelloChrome_Auto)
	if err != nil {
		raw.Close()
		return nil, err
	}
	if h1only {
		exts := spec.Extensions[:0]
		for _, e := range spec.Extensions {
			switch x := e.(type) {
			case *utls.ALPNExtension:
				x.AlpnProtocols = []string{"http/1.1"}
			case *utls.ApplicationSettingsExtension, *utls.ApplicationSettingsExtensionNew:
				continue // Chrome sends ALPS only next to h2
			}
			exts = append(exts, e)
		}
		spec.Extensions = exts
	}
	uc := utls.UClient(raw, &utls.Config{ServerName: serverName, RootCAs: roots}, utls.HelloCustom)
	if err := uc.ApplyPreset(&spec); err != nil {
		raw.Close()
		return nil, err
	}
	hctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if err := uc.HandshakeContext(hctx); err != nil {
		raw.Close()
		return nil, err
	}
	return uc, nil
}
