# SourceForge project listing

Project: https://sourceforge.net/projects/ainoise/
(The web admin is interactive: these are the values entered in the project admin pages.)

## Short summary

Procedural relaxing noise for Android that adapts to your room

## Metadata

- License: MIT
- Operating system: Android
- Homepage / repository: https://github.com/alexwing/AInoise
- Releases: https://github.com/alexwing/AInoise/releases

## GitHub → SourceForge sync

Releases are mirrored automatically. A GitHub webhook (event `release` only, content type
`application/x-www-form-urlencoded`) points to
`https://sourceforge.net/p/ainoise/files-sf/github_webhook`; SourceForge shows
"Integration configured" on Admin → Files → GitHub Integration. Each `v*` tag builds the signed APK in
GitHub Actions, publishes the release, and SourceForge copies the new `AInoise-release.apk`.

Existing releases are not mirrored by the webhook; use Admin → Import → GitHub Downloads Importer
(one-time import) for those.

Set the default download for Android on the file (Files → ⓘ → "Default download for").

## Screenshots

Upload from `docs/screenshots/` in Admin → Screenshots: `home.png`, `presets.png`, `editor.png`,
`adaptive.png`.
