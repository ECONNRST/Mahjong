# 第三方组件与素材

本页说明立直牌桌 Android 版的主要外部依赖、资源来源和署名。各项许可只适用于相应的代码、权重、字库或素材。仓库公开本身不授予额外的使用权。分发时请保留[随包声明](app/src/main/assets/licenses/)，并按实际打包的版本核对上游条款。

## 构建时取得的组件

[构建脚本](tools/android-build.sh)在编译 JNI 库前准备规则引擎与模型。首次构建需要访问上游仓库和发布文件，或预先备好符合校验值的副本。应用在设备上运行规则与推理。

| 组件 | 使用方式与许可 |
| --- | --- |
| [RiichiEnv v0.4.12](https://github.com/smly/RiichiEnv/tree/v0.4.12) | Rust 规则库依赖 `riichienv-core`。构建脚本校验源码压缩包及[Apache-2.0 许可](app/src/main/assets/licenses/riichienv.txt)和[上游第三方声明](app/src/main/assets/licenses/riichienv-notices.txt)。其中包含 [Nyanten](https://github.com/Cryolite/nyanten/tree/581aa72ce53e0ffeb0ef8d1ed14df2521ca5fb9b) 查表数据的 MIT 声明。上游网页查看器的牌图另有说明，本应用的牌面来源见下节。 |
| [Mikiri v2613](https://github.com/nanomena/mikiri/tree/5437f90729039208f87f6202024e7c02d82fdf59) | nanomena 的 C++ 推理引擎，采用 [MIT 许可](https://github.com/nanomena/mikiri/blob/5437f90729039208f87f6202024e7c02d82fdf59/LICENSE)。本项目通过 JNI 调用，并对模型目录读取、矩阵计算和注意力计算做移动端适配。 |
| [Miai 四人模型](https://github.com/nanomena/mikiri/releases/tag/v2613) | **[Miai Mahjong by nanomena](https://riichi.miai.moe/)**，Copyright © 2026 nanomena。权重 `riichi-4p-2613.safetensors` 适用独立的 [Miai Model License 1.0](https://github.com/nanomena/mikiri/releases/download/v2613/MODEL-LICENSE.txt)。 |

[模型准备脚本](native/ai/prepare.sh)核对 Mikiri 的提交号、模型许可和权重的 SHA-256。可用 `MIAI_CACHE` 指向预先下载的许可和权重目录。权重不纳入 Git，构建出的 APK 会包含权重、配置和 `assets/miai/` 下的 `MIKIRI-LICENSE.txt`、`MODEL-LICENSE.txt`、`NOTICE.txt`。分发原权重或衍生权重时应沿用同一模型许可、保留版权和上述署名、附许可全文，不对该许可授予的权利添加限制。衍生权重还须标明修改内容及是否使用蒸馏。

## 随源码提供的文件

- [stb_vorbis 1.25](native/table/vendor/stb_vorbis.c) 用于解码背景音乐。[随包 MIT 声明](app/src/main/assets/licenses/stb-vorbis.txt)列出 Sean Barrett 的版权信息、[上游版本](https://github.com/nothings/stb/blob/21866938dc8288aec83f31bb02e655a0d3847cd7/stb_vorbis.c)和源码摘要。
- 牌面采用 FluffyStuff 的 [Riichi Mahjong Tiles](https://github.com/FluffyStuff/riichi-mahjong-tiles/tree/26e127ba2117f45cdce5ea0225748cc0cfad3169)，原图按 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/) 提供。本项目将牌面排入图集并添加牌身、阴影等效果。见[牌面出处](app/src/main/assets/licenses/riichi-mahjong-tiles.txt)。庭院、木门和牌桌为本项目制作的分层插画，桌面道具使用游戏内牌面，木纹由程序生成。
- 字体与图集使用 [Barlow Condensed](app/src/main/assets/licenses/barlow-condensed.txt)、[Ma Shan Zheng](app/src/main/assets/licenses/ma-shan-zheng.txt)、[Noto Sans SC](app/src/main/assets/licenses/noto-sans-sc.txt) 和 [Noto Serif SC](app/src/main/assets/licenses/noto-serif-sc.txt)。题字、印章和结算文字使用了字形子集。字库适用 [SIL Open Font License 1.1](https://openfontlicense.org/open-font-license-official-text/)，再分发字库及其修改版时请保留相应版权与许可，遵守保留字体名称等条件。
- [Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties) 下载 Gradle 8.11.1。[Gradle](https://github.com/gradle/gradle/blob/v8.11.1/LICENSE) 的许可与第三方声明见上游。Android 构建使用 Kotlin、AndroidX Compose、Room、DataStore 等，版本见[项目配置](build.gradle.kts)和[应用依赖](app/build.gradle.kts)。Gradle 从 Google Maven、Maven Central 和插件门户解析依赖。Rust 依赖见 [Cargo.toml](native/rules/Cargo.toml) 和 [Cargo.lock](native/rules/Cargo.lock)，由 Cargo 解析。各依赖按自己的许可提供。

## 音效与合成语音

应用使用已生成的音频文件。编译和运行游戏均无需安装语音、音乐生成模型或原始采样库。[声音署名与逐条摘要](app/src/main/assets/licenses/table-sounds.txt)记录 62 条音效、96 条喊牌和 840 条报役。

- 牌桌和界面音效采用 OpenAI Sound 生成的拟音及程序合成。摸牌、选牌混入 [Open Tabletop](https://github.com/optimuspryne/open-tabletop/blob/3ca83253eceeb160e25a9eb6c395d89dbb71d9db/docs/ASSET_CREDITS.md) 的两条 CC0 陶瓷牌声。
- 七位角色通过 Qwen3-TTS 的 [VoiceDesign](https://huggingface.co/Qwen/Qwen3-TTS-12Hz-1.7B-VoiceDesign) 与 [Base](https://huggingface.co/Qwen/Qwen3-TTS-12Hz-1.7B-Base) 制作。两份模型卡标注 Apache-2.0，该标注针对模型。
- 修一使用 **VOICEVOX Nemo（男声2）**，美咲使用 **VOICEVOX Nemo（女声5）**，诚一使用 **VOICEVOX:玄野武宏**。使用这些音频必须保留署名，遵守 [VOICEVOX 条款](https://voicevox.hiroshiba.jp/term/)及对应的 [Nemo 条款](https://voicevox.hiroshiba.jp/nemo/term/)或 [VirVox Project 条款](https://virvoxproject.wixsite.com/official/voicevox%E3%81%AE%E5%88%A9%E7%94%A8%E8%A6%8F%E7%B4%84)。允许他人使用音频时，须要求对方遵守相应声库条款、履行署名并向后续使用者传递这些要求。Nemo 禁止用于机器学习。请勿用本项目收录的语音训练其他声音模型。

## 背景音乐与采样

[曲目清单](app/src/main/assets/bgm/album.json)包含六首主题、十六份音频。制作中使用自部署的 [ACE Music](https://acemusic.ai) V1 Flash，经选段、编配、调速和混音生成游戏播放文件。应用没有集成 ACE 的推理服务或模型权重。[模型社区许可](https://huggingface.co/ACE-Music/ACE-Music-V1-Flash/blob/main/LICENSE)分别说明模型和输出的适用条件。第 5 节及附件 A 对输出用途有规定，包括用于训练、蒸馏或改进其他 AI 模型的限制与例外。

[背景音乐署名](app/src/main/assets/licenses/table-bgm.txt)列出制作版本、具体处理及试制阶段使用过的音源。请保留相应作者、来源、改编说明及许可链接。

| 采样来源 | 作者与条件 |
| --- | --- |
| [Salamander Grand Piano V3](https://freepats.zenvoid.org/Piano/acoustic-grand-piano.html#SalamanderGrandPiano) | Alexander Holm，[CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Wurlitzer EP200](https://github.com/sfzinstruments/GregSullivan.E-Pianos/tree/8c3e581acda3594b553948ff0222d4f84a698376) | Greg Sullivan，kinwie 转制 SFZ，[CC BY 3.0](https://creativecommons.org/licenses/by/3.0/) |
| [Spanish Classical Guitar](https://freepats.zenvoid.org/Guitar/acoustic-guitar.html)、[Finger Bass YR](https://freepats.zenvoid.org/ElectricGuitar/clean-electric-bass.html) | FreePats 的 Roberto、Andrea Biasior，CC0 1.0 |
| [VCSL](https://versilian-studios.com/vcsl/)、[VSCO 2 CE](https://versilian-studios.com/vsco-community/) | Versilian Studios、Sam Gossner 等，CC0 1.0 |
