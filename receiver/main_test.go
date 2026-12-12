package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestCellWorkflow(t *testing.T) {
	var value string
	const stamp = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	const changed = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	h := routes("pair-key", func(q query) (json.RawMessage, error) {
		switch q.Action {
		case "sheets":
			return json.RawMessage(`{"book":"Example.xlsx","sheets":["Inventory","Parts"]}`), nil
		case "cellText":
			if q.Sheet != "Parts" || q.Row != 41 || q.Col != 3 {
				t.Fatalf("wrong copy source %+v", q)
			}
			return json.Marshal(map[string]string{"text": "000123 label with spaces"})
		case "preview":
			if q.Sheet != "Parts" || q.Row != 42 || q.Col != 3 {
				t.Fatalf("wrong preview target %+v", q)
			}
			token := stamp
			if value != "" {
				token = changed
			}
			return json.Marshal(map[string]any{"rows": [][]any{{map[string]any{"text": value, "token": token, "occupied": value != ""}}}})
		case "clear":
			if q.Sheet != "Parts" || q.Row != 42 || q.Col != 3 {
				t.Fatalf("wrong clear target %+v", q)
			}
			if q.Token != changed {
				return json.RawMessage(`{"conflict":true}`), nil
			}
			value = ""
			return json.RawMessage(`{"saved":true}`), nil
		case "write":
			if q.Sheet != "Parts" || q.Row != 42 || q.Col != 3 {
				t.Fatalf("wrong write target %+v", q)
			}
			if (value == "" && q.Token != stamp) || (value != "" && (q.Token != changed || !q.Replace)) {
				return json.RawMessage(`{"conflict":true}`), nil
			}
			value = q.Barcode
			return json.RawMessage(`{"saved":true}`), nil
		}
		t.Fatal("unexpected action")
		return nil, nil
	})
	do := func(auth, body string) (int, string) {
		r := httptest.NewRequest(http.MethodPost, "/api", strings.NewReader(body))
		r.Header.Set("Authorization", "Bearer "+auth)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w.Code, w.Body.String()
	}
	if code, _ := do("bad", `{"action":"sheets"}`); code != 401 {
		t.Fatal(code)
	}
	if _, res := do("pair-key", `{"action":"sheets"}`); !strings.Contains(res, "Inventory") {
		t.Fatal(res)
	}
	if _, res := do("pair-key", `{"action":"preview","sheet":"Parts","row":42,"col":3}`); !strings.Contains(res, stamp) {
		t.Fatal(res)
	}
	if _, res := do("pair-key", `{"action":"cellText","sheet":"Parts","row":41,"col":3}`); !strings.Contains(res, "000123 label with spaces") {
		t.Fatal(res)
	}
	write := func(token, barcode string, replace bool) (int, string) {
		b, _ := json.Marshal(query{Action: "write", Sheet: "Parts", Row: 42, Col: 3, Token: token, Barcode: barcode, Replace: replace})
		return do("pair-key", string(b))
	}
	if _, res := write(stamp, "000012345", false); !strings.Contains(res, "saved") || value != "000012345" {
		t.Fatal(res, value)
	}
	if _, res := write(stamp, "stale", true); !strings.Contains(res, "conflict") {
		t.Fatal(res)
	}
	if _, res := write(changed, "unconfirmed", false); !strings.Contains(res, "conflict") {
		t.Fatal(res)
	}
	if code, _ := write(changed, "line\nbreak", true); code != 400 {
		t.Fatal(code)
	}
	if _, res := write(changed, "=1+1", true); !strings.Contains(res, "saved") || value != "=1+1" {
		t.Fatal(res, value)
	}
	clear := func(stamp string, confirm bool) (int, string) {
		data, _ := json.Marshal(query{Action: "clear", Sheet: "Parts", Row: 42, Col: 3, Token: stamp, Replace: confirm})
		return do("pair-key", string(data))
	}
	if code, _ := clear(changed, false); code != 400 || value == "" {
		t.Fatal("clear without confirmation", code, value)
	}
	if _, res := clear(stamp, true); !strings.Contains(res, "conflict") || value == "" {
		t.Fatal("clear from stale preview", res, value)
	}
	if _, res := clear(changed, true); !strings.Contains(res, "saved") || value != "" {
		t.Fatal("confirmed clear", res, value)
	}

}

func TestRecoveryReadAndAmbiguousWrite(t *testing.T) {
	const book = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	const stamp = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	calls := 0
	h := routes("pair-key", func(q query) (json.RawMessage, error) {
		calls++
		if q.WorkbookID != book || q.Row != 42 || q.Col != 3 {
			t.Fatalf("wrong recovery location: %+v", q)
		}
		if q.Action == "verify" && q.Barcode == "00017" {
			return json.RawMessage(`{"matches":true}`), nil
		}
		return nil, fmt.Errorf("receiver disconnected")
	})
	do := func(action, identity string) (int, string) {
		payload, _ := json.Marshal(query{Action: action, Sheet: "Inventory", Row: 42, Col: 3, Barcode: "00017", Token: stamp, WorkbookID: identity})
		r := httptest.NewRequest("POST", "/api", bytes.NewReader(payload))
		r.Header.Set("Authorization", "Bearer pair-key")
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w.Code, w.Body.String()
	}
	if code, _ := do("verify", ""); code != 400 || calls != 0 {
		t.Fatal("unbound recovery was allowed", code, calls)
	}
	if code, body := do("write", book); code != 503 || !strings.Contains(body, `"uncertain":true`) {
		t.Fatal(code, body)
	}
	if code, body := do("verify", book); code != 200 || !strings.Contains(body, `"matches":true`) || calls != 2 {
		t.Fatal(code, body, calls)
	}
}
