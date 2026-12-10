package cmd

import (
	"archive/zip"
	"bytes"
	"io"
	"os"
	"path/filepath"
	"testing"
)

func TestZipDirKeepsTreeUnderDirName(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "keys")
	if err := os.MkdirAll(filepath.Join(dir, "sub"), 0o755); err != nil {
		t.Fatal(err)
	}
	_ = os.WriteFile(filepath.Join(dir, "a.txt"), []byte("A"), 0o600)
	_ = os.WriteFile(filepath.Join(dir, "sub", "b.pem"), []byte("B"), 0o600)
	_ = os.Symlink("/etc/passwd", filepath.Join(dir, "link")) // must not be followed

	data, err := zipDir(dir + "/")
	if err != nil {
		t.Fatal(err)
	}
	zr, err := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if err != nil {
		t.Fatal(err)
	}
	got := map[string]string{}
	for _, f := range zr.File {
		rc, _ := f.Open()
		b, _ := io.ReadAll(rc)
		rc.Close()
		got[f.Name] = string(b)
	}
	if len(got) != 2 || got["keys/a.txt"] != "A" || got["keys/sub/b.pem"] != "B" {
		t.Fatalf("zip contents: %v", got)
	}
	if _, err := zipDir(t.TempDir()); err == nil {
		t.Error("an empty directory must be refused")
	}
}
