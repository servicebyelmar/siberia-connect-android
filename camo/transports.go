package main

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
	"sync"
	"time"

	"github.com/gorilla/websocket"
	"github.com/quic-go/quic-go"
	"github.com/quic-go/quic-go/http3"
	"golang.org/x/net/http2"
)

const openTimeout = 10 * time.Second

// keepaliveEvery: empty HTTP/3 frame interval; the server drops streams silent for 60 s (proto.STREAM_IDLE).
var keepaliveEvery = 15 * time.Second

// ErrH2Required: the https transport got no HTTP/2 — camouflage broken, never tunnel over HTTP/1.x.
var ErrH2Required = errors.New("expected HTTP/2, server or middlebox offered HTTP/1.x")

// Tunnel: Recv returns plaintext or io.EOF; Send(nil) signals EOF to the far side.
type Tunnel interface {
	Recv() ([]byte, error)
	Send(data []byte) error
	Close()
}

type Client struct {
	host, base string
	port       int
	key        *Key
	roots      *x509.CertPool
	engine     *Engine
	h2         *http.Client
	h3         *http3.Transport

	mu          sync.Mutex
	h2Confirmed bool
	HTTPVersion string // "2" once the https transport confirmed HTTP/2
}

func NewClient(host string, port int, secret, cafile string, transports []string) (*Client, error) {
	roots, err := loadRoots(cafile)
	if err != nil {
		return nil, err
	}
	base := "https://" + host
	if port != 443 {
		base += ":" + strconv.Itoa(port)
	}
	c := &Client{host: host, port: port, base: base, key: newKey(secret), roots: roots, engine: NewEngine(transports)}
	c.h2 = &http.Client{Timeout: openTimeout + 5*time.Second, Transport: &http2.Transport{
		DialTLSContext: func(ctx context.Context, network, addr string, _ *tls.Config) (net.Conn, error) {
			uc, err := dialChrome(ctx, addr, host, roots, false)
			if err != nil {
				return nil, err
			}
			if uc.ConnectionState().NegotiatedProtocol != "h2" {
				uc.Close()
				return nil, ErrH2Required // checked BEFORE any request goes out
			}
			return uc, nil
		},
		ReadIdleTimeout: 30 * time.Second,
		PingTimeout:     15 * time.Second,
	}}
	c.h3 = &http3.Transport{
		TLSClientConfig: &tls.Config{ServerName: host, RootCAs: roots, NextProtos: []string{http3.NextProtoH3}},
		QUICConfig:      &quic.Config{KeepAlivePeriod: 15 * time.Second, MaxIdleTimeout: 60 * time.Second},
	}
	return c, nil
}

func (c *Client) Close() {
	c.h2.CloseIdleConnections()
	_ = c.h3.Close()
}

func (c *Client) setHeaders(r *http.Request, mode string) {
	for k, v := range fetchHeaders(c.base, mode) {
		r.Header.Set(k, v)
	}
}

// ---------- https: JSON long-poll over HTTP/2 ----------

func (c *Client) h2Do(req *http.Request) (*http.Response, error) {
	resp, err := c.h2.Do(req)
	if err != nil {
		return nil, err
	}
	if resp.ProtoMajor != 2 { // belt and braces: the transport above can only speak h2
		resp.Body.Close()
		return nil, ErrH2Required
	}
	c.mu.Lock()
	c.HTTPVersion = "2"
	c.mu.Unlock()
	return resp, nil
}

// ensureH2: before the first tunnel request on a session, load the page like a browser and confirm HTTP/2.
func (c *Client) ensureH2(ctx context.Context, force bool) error {
	c.mu.Lock()
	ok := c.h2Confirmed
	c.mu.Unlock()
	if ok && !force {
		return nil
	}
	req, _ := http.NewRequestWithContext(ctx, "GET", c.base+"/", nil)
	c.setHeaders(req, "navigate")
	req.Header.Set("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
	resp, err := c.h2Do(req)
	if err != nil {
		return err
	}
	io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("decoy page: HTTP %d", resp.StatusCode)
	}
	c.mu.Lock()
	c.h2Confirmed = true
	c.mu.Unlock()
	return nil
}

func (c *Client) post(ctx context.Context, body map[string]any, out any) error {
	raw, _ := json.Marshal(body)
	req, _ := http.NewRequestWithContext(ctx, "POST", c.base+"/tunnel", bytes.NewReader(raw))
	c.setHeaders(req, "cors")
	req.Header.Set("Content-Type", "application/json")
	resp, err := c.h2Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("/tunnel HTTP %d", resp.StatusCode)
	}
	return json.NewDecoder(resp.Body).Decode(out)
}

type httpsTunnel struct {
	c      *Client
	id     string
	ctx    context.Context
	cancel context.CancelFunc
	buf    [][]byte
	eof    bool
}

func (c *Client) openHTTPS(ctx context.Context, target string) (Tunnel, error) {
	if err := c.ensureH2(ctx, false); err != nil {
		return nil, err
	}
	var r struct {
		ID string `json:"id"`
	}
	if err := c.post(ctx, map[string]any{"op": "open", "payload": base64.StdEncoding.EncodeToString(c.key.Opening([]byte(target)))}, &r); err != nil {
		return nil, err
	}
	tctx, cancel := context.WithCancel(context.Background())
	return &httpsTunnel{c: c, id: r.ID, ctx: tctx, cancel: cancel}, nil
}

func (t *httpsTunnel) Recv() ([]byte, error) {
	for len(t.buf) == 0 {
		if t.eof {
			return nil, io.EOF
		}
		var r struct {
			Payload []string `json:"payload"`
			EOF     bool     `json:"eof"`
		}
		if err := t.c.post(t.ctx, map[string]any{"op": "pull", "id": t.id}, &r); err != nil {
			return nil, err
		}
		for _, p := range r.Payload {
			blob, err := base64.StdEncoding.DecodeString(p)
			if err != nil {
				return nil, err
			}
			data, err := t.c.key.Box.Open(blob)
			if err != nil {
				return nil, err
			}
			t.buf = append(t.buf, data)
		}
		t.eof = r.EOF
	}
	d := t.buf[0]
	t.buf = t.buf[1:]
	return d, nil
}

func (t *httpsTunnel) Send(data []byte) error {
	var r map[string]any
	return t.c.post(t.ctx, map[string]any{"op": "push", "id": t.id, "payload": base64.StdEncoding.EncodeToString(t.c.key.Box.Seal(data))}, &r)
}

func (t *httpsTunnel) Close() {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	var r map[string]any
	_ = t.c.post(ctx, map[string]any{"op": "close", "id": t.id}, &r)
	t.cancel()
}

// ---------- ws: WebSocket over HTTP/1.1, Chrome TLS ----------

func (c *Client) wsDialer() *websocket.Dialer {
	return &websocket.Dialer{
		HandshakeTimeout: openTimeout,
		NetDialTLSContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			return dialChrome(ctx, addr, c.host, c.roots, true) // Chrome opens wss:// on its own HTTP/1.1 connection
		},
	}
}

type wsTunnel struct {
	key  *Key
	conn *websocket.Conn
}

func (c *Client) openWS(ctx context.Context, target string) (Tunnel, error) {
	h := http.Header{}
	for k, v := range fetchHeaders(c.base, "websocket") {
		if k != "Accept" {
			h.Set(k, v)
		}
	}
	h.Set("Cache-Control", "no-cache")
	h.Set("Pragma", "no-cache")
	conn, resp, err := c.wsDialer().DialContext(ctx, "wss"+c.base[len("https"):]+"/ws", h)
	if resp != nil && resp.Body != nil {
		resp.Body.Close()
	}
	if err != nil {
		return nil, err
	}
	if err := conn.WriteMessage(websocket.BinaryMessage, c.key.Opening([]byte(target))); err != nil {
		conn.Close()
		return nil, err
	}
	return &wsTunnel{key: c.key, conn: conn}, nil
}

func (t *wsTunnel) Recv() ([]byte, error) {
	for {
		mt, data, err := t.conn.ReadMessage()
		if err != nil {
			return nil, io.EOF // close frame or broken connection: end of tunnel
		}
		if mt == websocket.BinaryMessage {
			return t.key.Box.Open(data)
		}
	}
}

func (t *wsTunnel) Send(data []byte) error {
	return t.conn.WriteMessage(websocket.BinaryMessage, t.key.Box.Seal(data))
}

func (t *wsTunnel) Close() {
	_ = t.conn.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseNormalClosure, ""), time.Now().Add(time.Second))
	t.conn.Close()
}

// ---------- quic: full-duplex POST over HTTP/3 ----------

type quicTunnel struct {
	key    *Key
	pw     *io.PipeWriter
	body   io.ReadCloser
	cancel context.CancelFunc
	mu     sync.Mutex
	ended  bool
}

func (c *Client) openQUIC(ctx context.Context, target string) (Tunnel, error) {
	tctx, cancel := context.WithCancel(context.Background())
	pr, pw := io.Pipe()
	req, _ := http.NewRequestWithContext(tctx, "POST", c.base+"/api/v1/stream", pr)
	c.setHeaders(req, "cors")
	req.Header.Set("Content-Type", "application/octet-stream")
	go func() { _, _ = pw.Write(frame(c.key.Opening([]byte(target)))) }() // the server answers only after this frame

	type rr struct {
		resp *http.Response
		err  error
	}
	ch := make(chan rr, 1)
	go func() { r, err := c.h3.RoundTrip(req); ch <- rr{r, err} }()
	select {
	case <-ctx.Done():
		cancel()
		pw.Close()
		return nil, ctx.Err()
	case r := <-ch:
		if r.err != nil {
			cancel()
			pw.Close()
			return nil, r.err
		}
		if r.resp.StatusCode != 200 {
			r.resp.Body.Close()
			cancel()
			pw.Close()
			return nil, fmt.Errorf("/api/v1/stream HTTP %d", r.resp.StatusCode)
		}
		t := &quicTunnel{key: c.key, pw: pw, body: r.resp.Body, cancel: cancel}
		go t.keepalive()
		return t, nil
	}
}

// keepalive: an empty frame every 15 s — hypercorn never tells the server app that a QUIC connection died,
// so the server drops streams silent for 60 s; this keeps idle but live tunnels open.
func (t *quicTunnel) keepalive() {
	tk := time.NewTicker(keepaliveEvery)
	defer tk.Stop()
	for range tk.C {
		t.mu.Lock()
		ended := t.ended
		t.mu.Unlock()
		if ended {
			return
		}
		if _, err := t.pw.Write(frame(nil)); err != nil {
			return
		}
	}
}

func (t *quicTunnel) Recv() ([]byte, error) {
	for {
		blob, err := readFrame(t.body)
		if err != nil {
			return nil, io.EOF
		}
		if len(blob) == 0 {
			continue
		}
		return t.key.Box.Open(blob)
	}
}

func (t *quicTunnel) Send(data []byte) error {
	t.mu.Lock()
	if t.ended {
		t.mu.Unlock()
		return nil
	}
	t.ended = len(data) == 0
	t.mu.Unlock()
	if _, err := t.pw.Write(frame(t.key.Box.Seal(data))); err != nil {
		return err
	}
	if len(data) == 0 {
		return t.pw.Close() // end of request body = end of our direction
	}
	return nil
}

func (t *quicTunnel) Close() {
	t.mu.Lock()
	t.ended = true
	t.mu.Unlock()
	t.pw.Close()
	t.body.Close()
	t.cancel()
}

// ---------- dispatch, probe, key status ----------

func (c *Client) open(ctx context.Context, transport, target string) (Tunnel, error) {
	switch transport {
	case "https":
		return c.openHTTPS(ctx, target)
	case "ws":
		return c.openWS(ctx, target)
	case "quic":
		return c.openQUIC(ctx, target)
	}
	return nil, fmt.Errorf("unknown transport %q", transport)
}

// OpenTunnel: the engine's current wrapper first, then the fallbacks; every result feeds the engine.
func (c *Client) OpenTunnel(target string) (string, Tunnel, error) {
	var last error
	for _, t := range c.engine.Order() {
		ctx, cancel := context.WithTimeout(context.Background(), openTimeout)
		t0 := time.Now()
		tun, err := c.open(ctx, t, target)
		cancel()
		if err == nil {
			c.engine.Report(t, true, time.Since(t0).Seconds())
			return t, tun, nil
		}
		logf("%s failed for %s: %v", t, target, err)
		c.engine.Report(t, false, -1)
		last = err
	}
	return "", nil, fmt.Errorf("all transports failed: %w", last)
}

func (c *Client) Probe(transport string) error {
	ctx, cancel := context.WithTimeout(context.Background(), openTimeout)
	defer cancel()
	switch transport {
	case "https":
		return c.ensureH2(ctx, true)
	case "ws":
		conn, resp, err := c.wsDialer().DialContext(ctx, "wss"+c.base[len("https"):]+"/ws", nil)
		if resp != nil && resp.Body != nil {
			resp.Body.Close()
		}
		if err == nil {
			conn.Close()
		}
		return err
	case "quic":
		req, _ := http.NewRequestWithContext(ctx, "GET", c.base+"/", nil)
		c.setHeaders(req, "navigate")
		resp, err := c.h3.RoundTrip(req)
		if err != nil {
			return err
		}
		resp.Body.Close()
		return nil
	}
	return fmt.Errorf("unknown transport %q", transport)
}

// KeyStatus: "active" / "blocked" as the server sees this key; "" if unknown to the server.
func (c *Client) KeyStatus() (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), openTimeout)
	defer cancel()
	if err := c.ensureH2(ctx, false); err != nil {
		return "", err
	}
	body := append(append([]byte{}, c.key.Kid...), c.key.Box.Seal([]byte("status"))...)
	req, _ := http.NewRequestWithContext(ctx, "POST", c.base+"/api/v1/status", bytes.NewReader(body))
	c.setHeaders(req, "cors")
	req.Header.Set("Content-Type", "application/octet-stream")
	resp, err := c.h2Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return "", nil
	}
	var r struct {
		Status string `json:"status"`
	}
	err = json.NewDecoder(resp.Body).Decode(&r)
	return r.Status, err
}
