package libcore

import (
	"errors"
	"os"
	"path/filepath"
	"regexp"
	"time"

	"github.com/sagernet/bbolt"
	"golang.org/x/sys/unix"
)

// The settings UI and VPN run in different processes. Keep the lock outside the
// cache directory and hold it for the lifetime of the main box (never URL tests).
func lockRuleCache(wait bool) (*os.File, error) {
	if internalAssetsPath == "" || externalAssetsPath == "" {
		return nil, errors.New("rule storage unavailable")
	}
	f, err := os.OpenFile(filepath.Join(internalAssetsPath, ".rule-cache.lock"), os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	// A settings cleanup can briefly own the lock. Never hang a new start
	// behind a second running box.
	deadline := time.Now().Add(time.Second)
	for {
		err = unix.Flock(int(f.Fd()), unix.LOCK_EX|unix.LOCK_NB)
		if err == nil {
			return f, nil
		}
		if !wait || !errors.Is(err, unix.EWOULDBLOCK) || time.Now().After(deadline) {
			f.Close()
			return nil, err
		}
		time.Sleep(25 * time.Millisecond)
	}
}

func pendingRuleClear() string { return filepath.Join(internalAssetsPath, ".clear-remote-rules") }

// Returns true only when the cleanup actually completed. A running core keeps
// its current rules until the next start, even if the UI has stale service state.
func ClearRemoteRuleCache(deferOnly bool) (bool, error) {
	if internalAssetsPath == "" {
		return false, errors.New("rule storage unavailable")
	}
	if !deferOnly {
		lock, err := lockRuleCache(false)
		if err == nil {
			defer lock.Close()
			err = purgeRemoteRules()
			return err == nil, err
		}
		if !errors.Is(err, unix.EWOULDBLOCK) {
			return false, err
		}
	}
	return false, os.WriteFile(pendingRuleClear(), nil, 0600)
}

var legacyRuleFile = regexp.MustCompile(`^(geo(ip|site)-.+|.+-[0-9a-f]{8})\.srs(\.tmp)?$`)

func purgeRemoteRules() error {
	// Legacy cache.db also contains DNS, FakeIP and selector state.
	path := filepath.Join(internalAssetsPath, "../cache/cache.db")
	if _, err := os.Stat(path); err == nil {
		db, err := bbolt.Open(path, 0600, &bbolt.Options{Timeout: 200 * time.Millisecond})
		if err != nil {
			return err
		}
		err = db.Update(func(tx *bbolt.Tx) error {
			key := []byte("rule_set")
			if tx.Bucket(key) == nil {
				return nil
			}
			return tx.DeleteBucket(key)
		})
		closeErr := db.Close()
		if err != nil {
			return err
		}
		if closeErr != nil {
			return closeErr
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		return err
	}
	if err := os.RemoveAll(remoteDir()); err != nil {
		return err
	}
	// Only old downloader filenames. Local imports, Geo databases and derived
	// geoip_*/geosite_* files are not owned by the remote cache.
	dir := filepath.Join(externalAssetsPath, "srs")
	entries, err := os.ReadDir(dir)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}

	for _, e := range entries {
		if e.Type().IsRegular() && legacyRuleFile.MatchString(e.Name()) {
			if err = os.Remove(filepath.Join(dir, e.Name())); err != nil {
				return err
			}
		}
	}
	if err = os.Remove(pendingRuleClear()); errors.Is(err, os.ErrNotExist) {
		return nil
	}
	return err
}
