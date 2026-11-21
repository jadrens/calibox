package mihomodbridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"time"

	"github.com/metacubex/bbolt"
)

var selectedBucket = []byte("selected")

// SyncSelections hands off panel choices while both cores are stopped.
func SyncSelections(rootConfig, vpnCache string, toVPN bool) error {
	if vpnCache == "" {
		return errors.New("missing VPN cache path")
	}
	workDir := filepath.Join(filepath.Dir(rootConfig), "work-dir")
	data, err := os.ReadFile(rootConfig)
	if err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	// Match the daemon's fallback when the file or workdir setting is absent or invalid.
	var settings map[string]json.RawMessage
	if json.Unmarshal(data, &settings) == nil {
		var configured string
		if json.Unmarshal(settings["workdir"], &configured) == nil && configured != "" {
			workDir = configured
		}
	}
	if !filepath.IsAbs(workDir) {
		// The daemon chdirs into workdir before passing the same path as -d.
		workDir = filepath.Join(workDir, workDir)
	}
	rootCache := filepath.Join(workDir, "cache.db")
	if toVPN {
		return copySelections(rootCache, vpnCache)
	}
	return copySelections(vpnCache, rootCache)
}

func copySelections(source, destination string) error {
	info, err := os.Stat(source)
	if errors.Is(err, fs.ErrNotExist) || err == nil && info.Size() == 0 {
		return nil
	}
	if err != nil {
		return err
	}
	if target, err := os.Stat(destination); err == nil && os.SameFile(info, target) {
		return nil
	}

	db, err := bbolt.Open(source, 0, &bbolt.Options{ReadOnly: true, Timeout: time.Second})
	if err != nil {
		return fmt.Errorf("open source cache: %w", err)
	}
	defer db.Close()

	return db.View(func(read *bbolt.Tx) error {
		selected := read.Bucket(selectedBucket)
		if selected == nil {
			return nil
		}
		if err := os.MkdirAll(filepath.Dir(destination), 0700); err != nil {
			return err
		}
		target, err := bbolt.Open(destination, 0600, &bbolt.Options{Timeout: time.Second})
		if err != nil {
			return fmt.Errorf("open destination cache: %w", err)
		}
		defer target.Close()
		return target.Update(func(write *bbolt.Tx) error {
			if err := write.DeleteBucket(selectedBucket); err != nil && err != bbolt.ErrBucketNotFound {
				return err
			}
			copied, err := write.CreateBucket(selectedBucket)
			if err != nil {
				return err
			}
			return selected.ForEach(copied.Put)
		})
	})
}
