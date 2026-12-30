<p align="center"><a href="README.md" lang="zh-CN">简体中文</a> · <strong>English</strong></p>

<p align="center">
  <img src="docs/icon.svg" width="88" height="88" alt="Riichi Table app icon">
</p>

<h1 align="center">Riichi Table</h1>

<p align="center">Four-player riichi mahjong for Android, with LAN multiplayer and game review</p>

<p align="center">
  <a href="https://github.com/ECONNRST/Mahjong/releases/latest/download/release.apk">Download APK</a> ·
  <a href="#features">Features</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="#build-from-source">Build from source</a>
</p>

![East 1 of a hanchan. The player across the table has declared riichi.](docs/screenshots/table.png)

Play an East-only game or a full East–South match (*hanchan*) against three AI opponents or friends on your local network. Wondering what would have happened if you’d discarded a different tile? Return to that turn and play it out. Riichi Table saves the new line separately so you can compare it with the original.

## Installation

Riichi Table runs on **ARM64 phones and tablets with Android 8.0 or later** and OpenGL ES 3.0. The game interface is in Simplified Chinese.

[Download release.apk](https://github.com/ECONNRST/Mahjong/releases/latest/download/release.apk) and install it directly on your device. The [release notes](https://github.com/ECONNRST/Mahjong/releases/latest) include the SHA-256 checksum.

You can also [build from source](#build-from-source).

## Features

- **Offline play** — All three Miai opponents run on your device. No internet connection is needed for solo games.
- **LAN multiplayer** — Up to four people can play together. Fill empty seats with AI. If someone disconnects, the host can wait for them to return or let an AI take over.
- **Hand analysis** — Select a discard to preview your shanten and the draws that improve your hand (*ukeire*). In tenpai, check your waits, estimated han and fu for ron and tsumo, and any furiten warnings.
- **Replay and review** — Bookmark a tough decision, see what Miai recommends, and compare which draws improve your hand after each of two possible discards.
- **Personal stats** — Track recent placements, average placement, win rate, and deal-in rate. Only completed games count. Practice branches and games with live hints or autoplay are excluded.

## Screenshots

| Home | LAN room |
| :---: | :---: |
| ![The home screen overlooking a garden](docs/screenshots/home.png) | ![The host and three Miai opponents ready for a hanchan](docs/screenshots/room.png) |
| **Hand analysis** | **Game review** |
| ![Four tile types improve the hand after discarding the four of circles](docs/screenshots/efficiency.png) | ![Replay with hints enabled. The left panel compares your discard with Miai’s recommendation. The right panel ranks the alternatives.](docs/screenshots/review.png) |

To try a replay before playing your first game, open **牌谱记录 → 示例复盘** (Game Log → Sample Replay). When it’s your turn, choose **更多操作 → 从这里续打** (More → Play from here) to try a different discard.

## Build from source

To build on GitHub, enable Actions in your fork and configure the four [signing secrets](RELEASE.md) in your own `release` environment. Restrict deployment to the `main` branch and the `v1.0` tag. Use the same signing key for future updates.

Push to `main`, select `main` under **Actions → Android ARM64 → Run workflow**, or push the `v1.0` tag for the first time. The workflow builds and tests the app, signs it, verifies the signature, and publishes `v1.0` to GitHub Releases with a single attachment, `release.apk`. If that version is already public, the workflow leaves the file and tag unchanged. Use a new version and tag for each update. Pull requests run checks only.

For a local build on x86-64 Linux, install JDK 21, the Android SDK command-line tools, rustup, Python 3, Git, curl, CMake, Ninja, and G++. Set `JAVA_HOME` and `ANDROID_HOME`, then run these commands from the repository root.

```bash
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install \
  'platforms;android-35' 'build-tools;35.0.0' 'ndk;28.2.13676358'
rustup toolchain install 1.92.0 --profile minimal --target aarch64-linux-android
bash tools/android-build.sh
```

The script downloads and verifies the native dependencies and AI model, builds the native libraries, and runs Gradle. Install `build/qa.apk` for testing. The locally built `build/release.apk` is unsigned and must be signed before installation.

## Feedback and credits

Please report bugs in [GitHub Issues](https://github.com/ECONNRST/Mahjong/issues). Include your Android version and steps to reproduce the issue. For LAN games, mention whether you hosted or joined the room.

Riichi Table uses Kotlin and Jetpack Compose, [RiichiEnv](https://github.com/smly/RiichiEnv) for the rules, and [Mikiri](https://github.com/nanomena/mikiri) with [Miai Mahjong by nanomena](https://riichi.miai.moe/) for on-device play. The music was created with [ACE Music](https://acemusic.ai).

Further reading in Chinese · [Player guide](docs/PLAY.md) · [Build guide](docs/BUILD.md) · [Release process](RELEASE.md) · [Third-party notices](THIRD_PARTY.md)
