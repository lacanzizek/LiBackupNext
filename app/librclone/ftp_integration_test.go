package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"testing"

	"github.com/rclone/rclone/fs/config/obscure"
	"github.com/rclone/rclone/librclone/librclone"
)

// TestFTPRPCBridge is a local integration-test transport, not an app service.
// The Python fixture drives the same registered backends/RC API as main.go,
// without dlopen (Go c-shared cannot be loaded on some PRoot hosts).
func TestFTPRPCBridge(t *testing.T) {
	if os.Getenv("LIBACKUP_FTP_RPC") != "1" {
		t.Skip("run via scripts/test-ftp-backend.py --rpc-executable")
	}
	librclone.Initialize()
	defer librclone.Finalize()
	scanner := bufio.NewScanner(os.Stdin)
	scanner.Buffer(make([]byte, 4096), 1024*1024)
	for scanner.Scan() {
		var req struct {
			Method   string          `json:"method"`
			Args     json.RawMessage `json:"args"`
			Password string          `json:"password"`
		}
		if err := json.Unmarshal(scanner.Bytes(), &req); err != nil {
			t.Fatal(err)
		}
		var body json.RawMessage
		status := 200
		if req.Method == "test/obscure" {
			encoded, err := json.Marshal(obscure.MustObscure(req.Password))
			if err != nil {
				t.Fatal(err)
			}
			body = encoded
		} else {
			output, code := librclone.RPC(req.Method, string(req.Args))
			body, status = json.RawMessage(output), code
		}
		response, err := json.Marshal(struct {
			Status int             `json:"status"`
			Body   json.RawMessage `json:"body"`
		}{status, body})
		if err != nil {
			t.Fatal(err)
		}
		fmt.Println(string(response))
	}
	if err := scanner.Err(); err != nil {
		t.Fatal(err)
	}
}
