<p align="center"><strong>简体中文</strong> · <a href="README.en.md" lang="en">English</a></p>

<p align="center">
  <img src="docs/icon.svg" width="88" height="88" alt="立直牌桌图标">
</p>

<h1 align="center">立直牌桌</h1>

<p align="center">Android 四人立直麻将，支持联机与复盘</p>

<p align="center">
  <a href="https://github.com/ECONNRST/Mahjong/releases/latest/download/release.apk">下载 APK</a> ·
  <a href="docs/PLAY.md">游戏指南</a> ·
  <a href="docs/BUILD.md">自行构建</a>
</p>

![四人南实战，东一局，对家已立直](docs/screenshots/table.png)

立直牌桌支持单人离线对战，也可以和朋友在同一局域网里打东风战或半庄战。复盘时，你可以回到自己出牌的那一巡，换一张牌继续打。新分支会单独保存，方便和原局并排对照。

## 下载安装

适用于 **Android 8.0 及以上**、支持 OpenGL ES 3.0 的 ARM64 手机和平板。

[下载最新版 release.apk](https://github.com/ECONNRST/Mahjong/releases/latest/download/release.apk)，直接在设备上安装。[发布说明](https://github.com/ECONNRST/Mahjong/releases/latest)中提供了文件的 SHA-256 校验值。

想自行构建，请参阅 [GitHub Actions 构建指南](docs/BUILD.md#使用-github-actions)。

## 游戏特色

- **单人对战**　三位 Miai 对手都在设备上运行，玩单机无需联网。
- **局域网联机**　最多四人同桌，空位可用 AI 补齐。有人掉线时，房主可等待原玩家重连，或让 AI 接替。
- **手牌分析**　选牌时预览向听数和进张。听牌后可查看待牌、荣和与自摸的番符估算，以及振听提示。
- **分支复盘**　为犹豫的那一手加书签。复盘时查看 Miai 的建议，或从这里续打，对照两种切牌的进张差异。
- **个人战绩**　查看近期位次走势、平均位次、和牌率与放铳率。只统计未使用实战提示或自动代打的已完赛原局。

## 游戏截图

| 庭院首页 | 局域网房间 |
| :---: | :---: |
| ![庭院首页](docs/screenshots/home.png) | ![四人南房间，房主和三位 AI 已就座](docs/screenshots/room.png) |
| **进张分析** | **牌谱回放** |
| ![选择四筒后，展开查看四种进张](docs/screenshots/efficiency.png) | ![牌谱回放开启提示，左侧对照实战与建议，右侧显示 Miai 偏好](docs/screenshots/review.png) |

第一次玩可以直接打开「牌谱记录 → 示例复盘」，试试从同一手牌走出不同的分支。

## 反馈与开发

欢迎通过 [GitHub Issues](https://github.com/ECONNRST/Mahjong/issues) 反馈问题。请附上 Android 版本和复现步骤。联机问题请注明自己是房主还是加入者。

应用使用 Kotlin 和 Jetpack Compose，规则基于 [RiichiEnv](https://github.com/smly/RiichiEnv)，本地 AI 使用 [Mikiri](https://github.com/nanomena/mikiri) 和 [Miai Mahjong by nanomena](https://riichi.miai.moe/)。音乐使用 [ACE Music](https://acemusic.ai) 制作。

[构建指南](docs/BUILD.md) · [发布流程](RELEASE.md) · [组件与素材署名](THIRD_PARTY.md)
