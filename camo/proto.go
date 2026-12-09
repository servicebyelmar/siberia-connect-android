// Siberia Connect CAMO — wire protocol, byte-for-byte the same as camo_vpn/proto.py (the reference).
//
//	aes key  = SHA-256(secret)                      -> AES-256-GCM
//	key id   = SHA-256("camo-kid:" + secret)[:8]
//	sealed   = nonce(12) | GCM( len16 | data | zero padding )      data "" = end of stream
//	opening  = kid(8) | sealed("host:port")                         first message of every tunnel
//	frame    = len32 | blob   (HTTP/3 stream); len32 = 0 is a keepalive
package main

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"io"
	"math"
	mrand "math/rand/v2"
)

const (
	chunk     = 16384 // one HTTP/2 frame; sealed blocks never exceed it
	kidLen    = 8
	pollWait  = 1.0   // server long-poll wait, seconds (informational)
)

// padLen: log-normal target size, median ~900 B, capped at one HTTP/2 frame; big blocks only get jitter.
func padLen(n int) int {
	target := int(math.Exp(6.8 + 0.9*mrand.NormFloat64()))
	if target > chunk {
		target = chunk
	}
	p := target - n
	if p < 0 {
		p = 0
	}
	return p + mrand.IntN(64)
}

type Box struct{ aead cipher.AEAD }

func newBox(secret string) *Box {
	k := sha256.Sum256([]byte(secret))
	b, _ := aes.NewCipher(k[:])
	g, _ := cipher.NewGCM(b)
	return &Box{aead: g}
}

func (b *Box) Seal(data []byte) []byte {
	body := make([]byte, 2+len(data)+padLen(len(data)))
	binary.BigEndian.PutUint16(body, uint16(len(data)))
	copy(body[2:], data)
	nonce := make([]byte, 12)
	_, _ = rand.Read(nonce)
	return b.aead.Seal(nonce, nonce, body, nil)
}

func (b *Box) Open(blob []byte) ([]byte, error) {
	if len(blob) < 12+16 {
		return nil, errors.New("short block")
	}
	body, err := b.aead.Open(nil, blob[:12], blob[12:], nil)
	if err != nil {
		return nil, err
	}
	n := int(binary.BigEndian.Uint16(body))
	if 2+n > len(body) {
		return nil, errors.New("bad length")
	}
	return body[2 : 2+n], nil
}

// Key: one access key -> its id and cipher (client side).
type Key struct {
	Kid []byte
	Box *Box
}

func newKey(secret string) *Key {
	h := sha256.Sum256([]byte("camo-kid:" + secret))
	return &Key{Kid: h[:kidLen], Box: newBox(secret)}
}

// Opening: first message of a tunnel, kid | sealed(data).
func (k *Key) Opening(data []byte) []byte {
	return append(append([]byte{}, k.Kid...), k.Box.Seal(data)...)
}

func frame(blob []byte) []byte {
	out := make([]byte, 4+len(blob))
	binary.BigEndian.PutUint32(out, uint32(len(blob)))
	copy(out[4:], blob)
	return out
}

// readFrame: blob, or io.EOF at a clean end. A zero-length frame returns an empty, non-nil slice.
func readFrame(r io.Reader) ([]byte, error) {
	var hdr [4]byte
	if _, err := io.ReadFull(r, hdr[:]); err != nil {
		if errors.Is(err, io.ErrUnexpectedEOF) {
			return nil, io.EOF
		}
		return nil, err
	}
	blob := make([]byte, binary.BigEndian.Uint32(hdr[:]))
	if _, err := io.ReadFull(r, blob); err != nil {
		return nil, io.EOF
	}
	return blob, nil
}
