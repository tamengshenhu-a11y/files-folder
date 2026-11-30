<p align="center">
  <img src="core/ui/src/main/res/drawable/kemono_logo.png" width="140" alt="Kemonos Android app logo"/>
</p>

<h1 align="center">Kemonos</h1>

<p align="center">
  Android client for <a href="https://kemono.cr/">kemono.cr</a> and <a href="https://coomer.st/">coomer.st</a><br/>
  Browse creators, posts, media, favorites, and search in a native app built with Kotlin + Jetpack Compose.
</p>

<p align="center">
  <a href="https://github.com/Helandy/Kemonos/releases"><img alt="Download Kemonos APK" src="https://img.shields.io/badge/Download-APK-2ea44f?style=for-the-badge"></a>
  <a href="https://github.com/Helandy/Kemonos"><img alt="GitHub stars" src="https://img.shields.io/github/stars/Helandy/Kemonos?style=for-the-badge"></a>
  <a href="https://github.com/Helandy/Kemonos/releases"><img alt="Latest release" src="https://img.shields.io/github/v/release/Helandy/Kemonos?style=for-the-badge"></a>
</p>

## Android app for Kemono and Coomer

Kemonos is an unofficial mobile app that helps you use Kemono/Coomer comfortably on Android:

- Faster navigation than a browser
- Better reading experience for posts and media
- Built-in search, filters, favorites, and profile tools
- Modern UI optimized for phones and tablets

Kemonos is focused on everyday mobile usage: quick browsing, comfortable reading, and fast access to creators and media.

## Features

- 🔐 Login support (Kemono / Coomer)
- 👤 Creator profiles with stats and tabs
- 🧾 Post feed with pagination
- 🏷️ Tag filters and navigation
- 🔎 Post search by query
- 🔥 Popular/trending feed with sorting
- ⭐ Favorites for creators
- ❤️ Favorites for posts
- 🔗 Quick actions: share/copy links
- 👀 Image previews before opening
- 🎬 Video previews with metadata
- ⬇️ Download manager with status filters and controls
- ☁️ PikPak transfers: download a post locally, then upload it to your PikPak drive
- 📦 Import/export favorites between devices
- 🚫 Author blacklist management
- 🛠️ Advanced settings: UI, downloads, creator tabs order
- 🌐 Translation settings and model selection

## PikPak transfers

Posts (Pawchive and the other sources) can be pushed to a PikPak drive. Each file
goes through a two-stage pipeline run by WorkManager, one job per file:

1. the file is downloaded to the device — into `Downloads/Kemonos/<creator>/<post>/`
   via MediaStore when *Keep the local copy* is on, otherwise into the app cache;
2. its GCID hash is computed and the file is registered with PikPak. If PikPak
   already knows the hash, nothing is transferred; otherwise the bytes go to the
   Aliyun OSS bucket PikPak hands out for that upload.

Stage state is stored in Room, so a killed process or a lost connection resumes
from where it stopped instead of restarting the whole post. **Profile → PikPak**
holds the account, the settings (Wi-Fi only, local copy, folder layout, root
folder) and the queue; the action itself appears in the post menu once an account
is connected and the feature is enabled.

> PikPak has no public API. The endpoints used here are observed from the
> official client and are isolated in `PikPakClientConfig`. Password sign-in
> depends on a captcha signature tied to a client version, so connecting with a
> **refresh token** is the supported path — it needs no captcha.

## Screenshots

| Creators | Profile | Similar |
|:---:|:---:|:---:|
| <img src="docs/screenshots/Creators.webp" width="220"/> | <img src="docs/screenshots/CreatorProfile.webp" width="220"/> | <img src="docs/screenshots/CreatorProfileSimilar.webp" width="220"/> |

| Post | Popular | Search |
|:---:|:---:|:---:|
| <img src="docs/screenshots/CreatorPost.webp" width="220"/> | <img src="docs/screenshots/PostsPopular.webp" width="220"/> | <img src="docs/screenshots/PostsSearch.webp" width="220"/> |

| Profile | Settings | Interface |
|:---:|:---:|:---:|
| <img src="docs/screenshots/Profile.webp" width="220"/> | <img src="docs/screenshots/Setting.webp" width="220"/> | <img src="docs/screenshots/SettingInterface.webp" width="220"/> |

## Download

Install the latest APK from [GitHub Releases](https://github.com/Helandy/Kemonos/releases).

## ☕ Support the project

Kemonos is developed and maintained independently.

If you enjoy using the app and want to support its future development:

[![Support on Boosty](https://img.shields.io/badge/Support%20on-Boosty-orange?style=for-the-badge)](https://boosty.to/etozhesandy)

You can also support the project for free:

* ⭐ **Star the repository** — it helps others discover the project
* 🐞 **Report bugs** via [Issues](https://github.com/Helandy/Kemonos/issues)
* 💡 **Suggest improvements** via [Issues](https://github.com/Helandy/Kemonos/issues)

## Disclaimer

- This is an unofficial client.
- The app does not host any content.
- The app does not bypass paywalls.
- All rights belong to their respective content owners.
