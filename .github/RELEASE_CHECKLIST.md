# OwnBox Release & In-App Update Sync Checklist

All preview and formal releases MUST keep `nb4a.properties`, `CHANGELOG.md`, `RELEASE_NOTES.md`, Git tags, and GitHub Releases synchronized so in-app update checks ("检查正式版更新" & "检查预览版更新") always detect the exact latest versions immediately.

## 1. Metadata Rules (`nb4a.properties`)

- **Publishing a Preview Release** (`Preview Build` on `main`):
  1. Increment `VERSION_CODE` by `+1`.
  2. Bump `VERSION_NAME` (e.g. `26.12.1.1`) and set `PRE_VERSION_NAME` to `<VERSION_NAME>-preview` (must start with `${VERSION_NAME}-` and include `preview`/`beta`/`alpha`).
  3. Keep `LATEST_RELEASE_VERSION` equal to the **actual latest published formal release** in GitHub Releases (`releases/latest`), NEVER a preview version.
  4. Update `CHANGELOG.md` and `RELEASE_NOTES.md`.
  5. Push commit to `main`; wait for `Preview Build` (`Native Build (LibCore)` + `go test`, `Build OSS APK` + `testPreviewDebugUnitTest`, `Publish Preview Release`) to pass.
  6. Verify via GitHub API: `releases/tags/v<PRE_VERSION_NAME>` returns HTTP 200 with `prerelease=true`, `draft=false`, all 4 ABI APKs, and `sha256sums.txt`.

- **Publishing a Formal Release** (`Release Build` via `v*` tag):
  1. Increment `VERSION_CODE` by `+1`.
  2. Set BOTH `VERSION_NAME` and `LATEST_RELEASE_VERSION` to the new formal version (e.g. `26.12.1`).
  3. Keep `PRE_VERSION_NAME` set to the **actual latest published preview release** on GitHub Releases until a newer preview is published.
  4. Update `CHANGELOG.md` (with section `# OwnBox for Android v<VERSION_NAME> 正式版`) and `RELEASE_NOTES.md`.
  5. Commit and push to `main` (`Preview Build` gate automatically skips publishing because `VERSION_NAME == LATEST_RELEASE_VERSION`), then create and push tag `v<VERSION_NAME>`.
  6. Wait for `Release Build` (`Verify Version Sync`, `Native Build (LibCore)` + `go test`, `Build OSS APK` + `testOssDebugUnitTest` + `assembleOssRelease`, `Publish Release`) to pass.
  7. Verify via GitHub API:
     - `releases/latest` returns HTTP 200 with `tag_name=v<VERSION_NAME>`, `prerelease=false`, `draft=false`, all 4 ABI APKs, and `sha256sums.txt`.
     - Existing latest preview release (`releases/tags/v<PRE_VERSION_NAME>`) remains intact.
