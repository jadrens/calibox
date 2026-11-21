package mihomodbridge

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"github.com/metacubex/bbolt"
)

func TestSyncSelectionsBothDirections(t *testing.T) {
	dir := t.TempDir()
	config := filepath.Join(dir, "config.json")
	settings, err := json.Marshal(map[string]string{"workdir": dir})
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(config, settings, 0600); err != nil {
		t.Fatal(err)
	}
	rootCache := filepath.Join(dir, "cache.db")
	vpnCache := filepath.Join(dir, "vpn.db")
	writeCacheValue(t, rootCache, "selected", "proxy", "root-proxy")
	writeCacheValue(t, vpnCache, "selected", "stale", "old-vpn-proxy")
	writeCacheValue(t, vpnCache, "fakeip", "example.com", "198.18.0.2")
	if err := SyncSelections(config, vpnCache, true); err != nil {
		t.Fatal(err)
	}
	checkCacheValue(t, vpnCache, "selected", "proxy", "root-proxy")
	checkCacheValue(t, vpnCache, "selected", "stale", "")
	checkCacheValue(t, vpnCache, "fakeip", "example.com", "198.18.0.2")

	writeCacheValue(t, rootCache, "fakeip", "example.com", "198.18.0.3")
	writeCacheValue(t, vpnCache, "selected", "proxy", "vpn-proxy")
	writeCacheValue(t, vpnCache, "selected", "cleared", "")
	writeCacheValue(t, rootCache, "selected", "cleared", "old-root-proxy")
	if err := SyncSelections(config, vpnCache, false); err != nil {
		t.Fatal(err)
	}
	checkCacheValue(t, rootCache, "selected", "proxy", "vpn-proxy")
	checkCacheValue(t, rootCache, "selected", "cleared", "")
	checkCacheValue(t, rootCache, "fakeip", "example.com", "198.18.0.3")
}

func TestSyncSelectionsMissingSourcePreservesTarget(t *testing.T) {
	dir := t.TempDir()
	config := filepath.Join(dir, "config.json")
	vpnCache := filepath.Join(dir, "vpn.db")
	rootCache := filepath.Join(dir, "work-dir", "cache.db")
	writeCacheValue(t, vpnCache, "selected", "proxy", "vpn-proxy")
	if err := SyncSelections(config, vpnCache, true); err != nil {
		t.Fatal(err)
	}
	checkCacheValue(t, vpnCache, "selected", "proxy", "vpn-proxy")
	if err := SyncSelections(config, vpnCache, false); err != nil {
		t.Fatal(err)
	}
	checkCacheValue(t, rootCache, "selected", "proxy", "vpn-proxy")
}

func writeCacheValue(t *testing.T, path, bucket, key, value string) {
	t.Helper()
	db, err := bbolt.Open(path, 0600, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := db.Update(func(tx *bbolt.Tx) error {
		b, err := tx.CreateBucketIfNotExists([]byte(bucket))
		if err != nil {
			return err
		}
		return b.Put([]byte(key), []byte(value))
	}); err != nil {
		t.Fatal(err)
	}
}

func checkCacheValue(t *testing.T, path, bucket, key, want string) {
	t.Helper()
	db, err := bbolt.Open(path, 0600, &bbolt.Options{ReadOnly: true})
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := db.View(func(tx *bbolt.Tx) error {
		if got := string(tx.Bucket([]byte(bucket)).Get([]byte(key))); got != want {
			t.Errorf("cache %s/%s = %q, want %q", bucket, key, got, want)
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
}
