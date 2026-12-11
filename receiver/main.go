package main

import (
	"bufio"
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"crypto/x509"
	_ "embed"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	qrcode "github.com/skip2/go-qrcode"
	"html/template"
	"io"
	"math/big"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
)

//go:embed excel.ps1
var excelScript []byte

type query struct {
	Action  string `json:"action"`
	Sheet   string `json:"sheet"`
	Row     int    `json:"row"`
	Col     int    `json:"col"`
	Token   string `json:"token"`
	Barcode string `json:"barcode"`
	Replace bool   `json:"replace"`
}
type bridge struct {
	sync.Mutex
	in  io.WriteCloser
	out *bufio.Reader
}

func (b *bridge) read() (json.RawMessage, error) {
	line, err := b.out.ReadBytes('\n')
	if err != nil {
		return nil, err
	}
	if !json.Valid(line) {
		return nil, errors.New("Unexpected response from Excel")
	}
	return json.RawMessage(line), nil
}
func (b *bridge) call(q query) (json.RawMessage, error) {
	b.Lock()
	defer b.Unlock()
	if err := json.NewEncoder(b.in).Encode(q); err != nil {
		return nil, err
	}
	return b.read()
}
func routes(token string, call func(query) (json.RawMessage, error)) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")
		fail := func(status int, s string) {
			w.WriteHeader(status)
			_ = json.NewEncoder(w).Encode(map[string]string{"error": s})
		}
		if r.Method != "POST" || r.URL.Path != "/api" {
			fail(404, "Not found.")
			return
		}
		if subtle.ConstantTimeCompare([]byte(r.Header.Get("Authorization")), []byte("Bearer "+token)) != 1 {
			fail(401, "Pair with the Windows receiver again.")
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 12*1024)
		d := json.NewDecoder(r.Body)
		d.DisallowUnknownFields()
		var q query
		if d.Decode(&q) != nil || d.Decode(new(any)) != io.EOF {
			fail(400, "Invalid request.")
			return
		}
		if q.Action != "sheets" {
			if (q.Action != "write" && q.Action != "preview" && q.Action != "cellText" && q.Action != "clear") || q.Row < 1 || q.Row > 1048576 || q.Col < 1 || q.Col > 16384 || q.Sheet == "" || len(q.Sheet) > 128 {
				fail(400, "Invalid worksheet or cell.")
				return
			}
		}
		if q.Action == "clear" && (len(q.Token) != 44 || !q.Replace || q.Barcode != "") {
			fail(400, "Confirm clearing the selected cell and include its preview token.")
			return
		}
		if q.Action == "write" {
			if len(q.Token) != 44 || len(q.Barcode) == 0 || len(q.Barcode) > 2048 || strings.IndexFunc(q.Barcode, func(r rune) bool { return r < 32 || r == 127 }) >= 0 {
				fail(400, "Use one line of text, up to 2,048 bytes.")
				return
			}
		}
		raw, err := call(q)
		if err != nil {
			fail(503, "Excel is not responding. Reopen the Windows receiver.")
			return
		}
		_, _ = w.Write(raw)
	})
}
func run() error {
	if runtime.GOOS != "windows" {
		return errors.New("Run the receiver on Windows with desktop Microsoft Excel installed")
	}
	paths, err := os.MkdirTemp("", "barcode-bridge-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(paths)
	script := filepath.Join(paths, "excel.ps1")
	if err = os.WriteFile(script, excelScript, 0600); err != nil {
		return err
	}
	process := exec.Command(filepath.Join(os.Getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe"), "-NoLogo", "-NoProfile", "-STA", "-ExecutionPolicy", "Bypass", "-File", script)
	process.Stderr = os.Stderr
	in, err := process.StdinPipe()
	if err != nil {
		return err
	}
	out, err := process.StdoutPipe()
	if err != nil {
		return err
	}
	if err = process.Start(); err != nil {
		return err
	}
	defer func() { _ = in.Close(); _ = process.Wait() }()
	b := &bridge{in: in, out: bufio.NewReader(out)}
	fmt.Println("Choose a workbook in the file picker. Close other copies in Excel first.")
	ready, err := b.read()
	if err != nil {
		return err
	}
	var result struct {
		Book  string
		Error string
	}
	_ = json.Unmarshal(ready, &result)
	if result.Error != "" {
		return errors.New(result.Error)
	}
	if result.Book == "" {
		return errors.New("No workbook opened")
	}
	addrs, _ := net.InterfaceAddrs()
	var ips []string
	for _, a := range addrs {
		if ip, _, e := net.ParseCIDR(a.String()); e == nil && ip.To4() != nil && ip.IsPrivate() {
			ips = append(ips, ip.String())
		}
	}
	if len(ips) == 0 {
		return errors.New("Connect the PC to the same private Wi-Fi/network as your phone")
	}
	var raw [24]byte
	if _, err = rand.Read(raw[:]); err != nil {
		return err
	}
	token := base64.RawURLEncoding.EncodeToString(raw[:])
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return err
	}
	now := time.Now()
	certTemplate := &x509.Certificate{SerialNumber: big.NewInt(1), NotBefore: now.Add(-time.Hour), NotAfter: now.Add(365 * 24 * time.Hour), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	cert, err := x509.CreateCertificate(rand.Reader, certTemplate, certTemplate, &key.PublicKey, key)
	if err != nil {
		return err
	}
	fingerprint := sha256.Sum256(cert)
	tlsConfig := &tls.Config{MinVersion: tls.VersionTLS12, Certificates: []tls.Certificate{{Certificate: [][]byte{cert}, PrivateKey: key}}}
	var listeners []net.Listener
	type card struct{ Address, PNG string }
	var cards []card
	srv := &http.Server{Handler: routes(token, b.call), ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 8 * time.Second, IdleTimeout: 20 * time.Second, MaxHeaderBytes: 8192}
	defer srv.Close()
	fmt.Printf("\nWorkbook: %s\nAndroid: choose Scan pairing QR. Use the IP for your Wi-Fi/Ethernet adapter.\n\n", result.Book)
	for _, ip := range ips {
		addr := net.JoinHostPort(ip, "48721")
		l, e := net.Listen("tcp4", addr)
		if e != nil {
			fmt.Printf("%s unavailable: %v\n", addr, e)
			continue
		}
		listeners = append(listeners, l)
		code, e := qrcode.New("https://"+addr+"#"+token+"."+base64.RawURLEncoding.EncodeToString(fingerprint[:]), qrcode.Low)
		if e != nil {
			return e
		}
		fmt.Printf("PC address: %s\n", addr)
		fmt.Println(code.ToSmallString(true))
		if png, pngErr := code.PNG(300); pngErr == nil {
			cards = append(cards, card{addr, base64.StdEncoding.EncodeToString(png)})
		}
		go func() { _ = srv.Serve(tls.NewListener(l, tlsConfig)) }()
	}
	if len(listeners) == 0 {
		return errors.New("Could not start receiver on port 48721")
	}
	if len(cards) > 0 {
		page := template.Must(template.New("pair").Parse(`<!doctype html><meta charset="utf-8"><title>Pair Barcode Bridge</title><meta name="viewport" content="width=device-width, initial-scale=1"><style>body{font:18px system-ui;color:#16382c;background:#edf4ee;margin:3rem}h1{margin-bottom:.5rem}main{display:flex;flex-wrap:wrap;gap:1rem}article{background:white;padding:1rem;border-radius:1rem;text-align:center}img{display:block}</style><h1>Pair Barcode Bridge</h1><p>Open Barcode Bridge on Android and tap <b>Scan pairing QR</b>. Keep the Windows receiver open. Don’t share these pairing codes.</p><main>{{range .}}<article><strong>{{.Address}}</strong><img width="300" height="300" alt="Pairing QR" src="data:image/png;base64,{{.PNG}}"></article>{{end}}</main>`))
		var html bytes.Buffer
		if page.Execute(&html, cards) == nil {
			pairingFile := filepath.Join(paths, "Pair Barcode Bridge.html")
			if os.WriteFile(pairingFile, html.Bytes(), 0600) == nil {
				fmt.Println("If the QR window does not open, use the QR above.")
				_ = exec.Command(filepath.Join(os.Getenv("SystemRoot"), "System32", "rundll32.exe"), "url.dll,FileProtocolHandler", pairingFile).Start()
			}
		}
	}
	fmt.Println("Keep this window open. Press Ctrl+C to stop pairing and close the receiver.")
	sig := make(chan os.Signal, 1)
	signal.Notify(sig, os.Interrupt)
	defer signal.Stop(sig)
	<-sig
	return nil
}
func main() {
	if err := run(); err != nil {
		fmt.Printf("\n%v\nPress Enter to close.\n", err)
		_, _ = bufio.NewReader(os.Stdin).ReadString('\n')
	}
}
