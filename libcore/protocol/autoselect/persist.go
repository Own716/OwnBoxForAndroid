package autoselect

import (
	"encoding/json"
	"os"
	"path/filepath"
	"sync"
	"time"
)

const (
	persistedCacheFileName = "autoselect_cache.json"
	persistedMaxAge        = 24 * time.Hour
)

type persistedSiteRecord struct {
	SiteKey     string `json:"s"`
	NodeTag     string `json:"n"`
	UpdatedAtMs int64  `json:"t"`
}

type persistedGroupState struct {
	FastestTag    string                `json:"fastest_tag,omitempty"`
	LastGoodTag   string                `json:"last_good_tag,omitempty"`
	ActiveTag     string                `json:"active_tag,omitempty"`
	SelectionMode string                `json:"selection_mode,omitempty"`
	Delays        map[string]uint16     `json:"delays,omitempty"`
	Sites         []persistedSiteRecord `json:"sites,omitempty"`
	SavedAtMs     int64                 `json:"saved_at_ms,omitempty"`
}

type persistedCacheRoot struct {
	Groups map[string]persistedGroupState `json:"groups"`
}

var (
	persistCacheMu           sync.Mutex
	persistCacheFileOverride string
	cachedPersistPath        string
	cachedPersistModTime     time.Time
	cachedPersistSize        int64
	cachedPersistValid       bool
	cachedPersistRoot        persistedCacheRoot
)

func cacheFilePath() string {
	if persistCacheFileOverride != "" {
		return persistCacheFileOverride
	}
	return persistedCacheFileName
}

func clonePersistedGroupState(src persistedGroupState) persistedGroupState {
	dst := src
	if src.Delays != nil {
		dst.Delays = make(map[string]uint16, len(src.Delays))
		for k, v := range src.Delays {
			dst.Delays[k] = v
		}
	}
	if src.Sites != nil {
		dst.Sites = make([]persistedSiteRecord, len(src.Sites))
		copy(dst.Sites, src.Sites)
	}
	return dst
}

func clonePersistedCacheRoot(src persistedCacheRoot) persistedCacheRoot {
	dst := persistedCacheRoot{
		Groups: make(map[string]persistedGroupState, len(src.Groups)),
	}
	for k, v := range src.Groups {
		dst.Groups[k] = clonePersistedGroupState(v)
	}
	return dst
}

func loadCacheRootLocked(path string) (persistedCacheRoot, bool) {
	info, err := os.Stat(path)
	if err != nil {
		cachedPersistValid = false
		return persistedCacheRoot{}, false
	}
	if cachedPersistValid &&
		cachedPersistPath == path &&
		cachedPersistModTime.Equal(info.ModTime()) &&
		cachedPersistSize == info.Size() {
		return cachedPersistRoot, true
	}
	raw, err := os.ReadFile(path)
	if err != nil || len(raw) == 0 {
		cachedPersistValid = false
		return persistedCacheRoot{}, false
	}
	var root persistedCacheRoot
	if err := json.Unmarshal(raw, &root); err != nil {
		cachedPersistValid = false
		return persistedCacheRoot{}, false
	}
	if root.Groups == nil {
		root.Groups = make(map[string]persistedGroupState)
	}
	cachedPersistPath = path
	cachedPersistModTime = info.ModTime()
	cachedPersistSize = info.Size()
	cachedPersistRoot = root
	cachedPersistValid = true
	return root, true
}

func shouldSkipPersistedWrite(prev, next persistedGroupState, hasPrev bool, maxDelayDiff uint16, maxAge time.Duration) bool {
	if !hasPrev {
		return false
	}
	if prev.ActiveTag != next.ActiveTag ||
		prev.FastestTag != next.FastestTag ||
		prev.LastGoodTag != next.LastGoodTag ||
		prev.SelectionMode != next.SelectionMode {
		return false
	}
	if next.SavedAtMs < prev.SavedAtMs || (maxAge > 0 && next.SavedAtMs-prev.SavedAtMs >= maxAge.Milliseconds()) {
		return false
	}
	if len(prev.Sites) != len(next.Sites) {
		return false
	}
	for i := range next.Sites {
		if prev.Sites[i].SiteKey != next.Sites[i].SiteKey || prev.Sites[i].NodeTag != next.Sites[i].NodeTag {
			return false
		}
	}
	if len(prev.Delays) != len(next.Delays) {
		return false
	}
	for k, nextDelay := range next.Delays {
		prevDelay, ok := prev.Delays[k]
		if !ok {
			return false
		}
		var diff uint16
		if nextDelay >= prevDelay {
			diff = nextDelay - prevDelay
		} else {
			diff = prevDelay - nextDelay
		}
		if diff >= maxDelayDiff {
			return false
		}
	}
	return true
}

func loadPersistedGroupState(cacheKey string, now time.Time) (persistedGroupState, bool) {
	if cacheKey == "" {
		return persistedGroupState{}, false
	}
	persistCacheMu.Lock()
	defer persistCacheMu.Unlock()

	root, ok := loadCacheRootLocked(cacheFilePath())
	if !ok || len(root.Groups) == 0 {
		return persistedGroupState{}, false
	}
	st, ok := root.Groups[cacheKey]
	if !ok {
		return persistedGroupState{}, false
	}
	if st.SavedAtMs > 0 {
		savedAt := time.UnixMilli(st.SavedAtMs)
		if now.Sub(savedAt) > persistedMaxAge {
			return persistedGroupState{}, false
		}
	}
	return clonePersistedGroupState(st), true
}

func savePersistedGroupState(cacheKey string, state persistedGroupState) {
	if cacheKey == "" {
		return
	}
	persistCacheMu.Lock()
	defer persistCacheMu.Unlock()

	path := cacheFilePath()
	var root persistedCacheRoot
	if cached, ok := loadCacheRootLocked(path); ok {
		root = clonePersistedCacheRoot(cached)
	} else {
		root = persistedCacheRoot{
			Groups: make(map[string]persistedGroupState),
		}
	}
	root.Groups[cacheKey] = clonePersistedGroupState(state)

	encoded, err := json.Marshal(root)
	if err != nil {
		return
	}
	if dir := filepath.Dir(path); dir != "" && dir != "." {
		_ = os.MkdirAll(dir, 0755)
	}
	tmpPath := path + ".tmp"
	if err := os.WriteFile(tmpPath, encoded, 0600); err != nil {
		_ = os.Remove(tmpPath)
		return
	}
	if err := os.Rename(tmpPath, path); err != nil {
		_ = os.Remove(tmpPath)
		return
	}
	if info, err := os.Stat(path); err == nil {
		cachedPersistPath = path
		cachedPersistModTime = info.ModTime()
		cachedPersistSize = info.Size()
		cachedPersistRoot = root
		cachedPersistValid = true
	} else {
		cachedPersistValid = false
	}
}
