package main

import (
	"bufio"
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

//go:embed pairing.html
var pairingPage string

type receiverStatus struct {
	sync.Mutex
	Book string    `json:"book"`
	Seen time.Time `json:"seen"`
	Last string    `json:"last"`
}

func (s *receiverStatus) read() { s.Lock(); defer s.Unlock(); s.Seen = time.Now() }
func (s *receiverStatus) saved(q query) {
	s.Lock()
	defer s.Unlock()
	col := ""
	for n := q.Col; n > 0; n = (n - 1) / 26 {
		col = string(rune('A'+(n-1)%26)) + col
	}
	s.Last = fmt.Sprintf("%s!%s%d", q.Sheet, col, q.Row)
}

type query struct {
	Action     string `json:"action"`
	Sheet      string `json:"sheet"`
	Row        int    `json:"row"`
	Col        int    `json:"col"`
	Token      string `json:"token"`
	Barcode    string `json:"barcode"`
	Replace    bool   `json:"replace"`
	WorkbookID string `json:"workbookId,omitempty"`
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
			if (q.Action != "write" && q.Action != "preview" && q.Action != "cellText" && q.Action != "clear" && q.Action != "verify") || q.Row < 1 || q.Row > 1048576 || q.Col < 1 || q.Col > 16384 || q.Sheet == "" || len(q.Sheet) > 128 {
				fail(400, "Invalid worksheet or cell.")
				return
			}
		}
		if q.Action == "clear" && (len(q.Token) != 44 || !q.Replace || q.Barcode != "") {
			fail(400, "Confirm clearing the selected cell and include its preview token.")
			return
		}
		if q.Action == "write" || q.Action == "verify" {
			if (q.Action == "write" && len(q.Token) != 44) || len(q.Barcode) == 0 || len(q.Barcode) > 2048 || strings.IndexFunc(q.Barcode, func(r rune) bool { return r < 32 || r == 127 }) >= 0 {
				fail(400, "Use one line of text, up to 2,048 bytes.")
				return
			}
		}
		if (q.Action == "verify" && len(q.WorkbookID) != 44) || (q.WorkbookID != "" && len(q.WorkbookID) != 44) {
			fail(400, "Refresh the workbook connection.")
			return
		}
		raw, err := call(q)
		if err != nil {
			w.WriteHeader(503)
			_ = json.NewEncoder(w).Encode(map[string]any{"error": "Excel is not responding. Reopen the Windows receiver.", "uncertain": q.Action == "write" || q.Action == "clear"})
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
	state := &receiverStatus{Book: result.Book}
	srv := &http.Server{Handler: routes(token, func(q query) (json.RawMessage, error) {
		state.read()
		raw, err := b.call(q)
		var obj struct{ Saved bool }
		if err == nil && json.Unmarshal(raw, &obj) == nil && obj.Saved {
			state.saved(q)
		}
		return raw, err
	}), ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 8 * time.Second, IdleTimeout: 20 * time.Second, MaxHeaderBytes: 8192}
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
		local, localErr := net.Listen("tcp4", "127.0.0.1:0")
		if localErr == nil {
			var random [18]byte
			if _, e := rand.Read(random[:]); e != nil {
				_ = local.Close()
				return e
			}
			key := base64.RawURLEncoding.EncodeToString(random[:])
			scope := "/" + key
			page := template.Must(template.New("pair").Parse(pairingPage))
			mux := http.NewServeMux()
			mux.HandleFunc(scope+"/", func(w http.ResponseWriter, r *http.Request) {
				if r.Method != http.MethodGet || r.URL.Path != scope+"/" {
					http.NotFound(w, r)
					return
				}
				w.Header().Set("Cache-Control", "no-store")
				w.Header().Set("Referrer-Policy", "no-referrer")
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				_ = page.Execute(w, cards)
			})
			mux.HandleFunc(scope+"/status", func(w http.ResponseWriter, r *http.Request) {
				if r.Method != http.MethodGet {
					w.WriteHeader(405)
					return
				}
				w.Header().Set("Content-Type", "application/json")
				w.Header().Set("Cache-Control", "no-store")
				state.Lock()
				defer state.Unlock()
				_ = json.NewEncoder(w).Encode(state)
			})
			mux.HandleFunc(scope+"/choose", func(w http.ResponseWriter, r *http.Request) {
				if r.Method != http.MethodPost || r.Header.Get("X-Barcode-Bridge") != "local" {
					w.WriteHeader(403)
					return
				}
				// A workbook switch invalidates old previews at the Excel bridge.
				w.Header().Set("Content-Type", "application/json")
				response, e := b.call(query{Action: "chooseWorkbook"})
				if e != nil {
					http.Error(w, "Excel is not responding", 503)
					return
				}
				var selected struct{ Book string }
				if json.Unmarshal(response, &selected) == nil && selected.Book != "" {
					state.Lock()
					state.Book = selected.Book
					state.Last = ""
					state.Unlock()
				}
				_, _ = w.Write(response)
			})
			localServer := &http.Server{Handler: mux, ReadHeaderTimeout: 4 * time.Second, MaxHeaderBytes: 8192}
			defer localServer.Close()
			go func() { _ = localServer.Serve(local) }()
			location := "http://" + local.Addr().String() + scope + "/"
			fmt.Println("Receiver window:", location)
			_ = exec.Command(filepath.Join(os.Getenv("SystemRoot"), "System32", "rundll32.exe"), "url.dll,FileProtocolHandler", location).Start()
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
