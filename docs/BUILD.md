# 构建 Android 应用

[返回立直牌桌](../README.md) · [发布与签名](../RELEASE.md)

## 使用 GitHub Actions

[下载最新版 release.apk](https://github.com/ECONNRST/Mahjong/releases/latest/download/release.apk) 即可安装。文件的 SHA-256 校验值见[发布说明](https://github.com/ECONNRST/Mahjong/releases/latest)。

**在自己的仓库构建**

1. Fork 仓库并在副本中启用 Actions。按照[签名配置](../RELEASE.md)创建受限的 `release` 环境，填入自己的四项签名凭据。
2. 推送到 `main`，或打开 **Actions → Android ARM64 → Run workflow**，选择 `main` 后运行。首次推送 `v1.0` 标签也会触发发布。
3. 编译、测试、签名和验签通过后，工作流直接在当前仓库的 **Releases** 页面发布 `v1.0`，只附加 `release.apk`，并在发布说明中写入 SHA-256 校验值。

拉取请求只运行检查。若同一版本已公开，工作流不会重复上传文件或移动标签。更新应用时请升级版本并使用新标签。

请妥善保存签名密钥。使用不同密钥签名的同包名应用无法相互覆盖安装，卸载会清除应用数据。

[工作流配置](../.github/workflows/android.yml) · [手动运行工作流](https://docs.github.com/zh/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)

## 在 Linux 上构建

在 x86_64 Linux 环境中安装 Git、curl、CMake、Ninja、G++、Python 3、rustup、JDK 21 和 Android SDK 命令行工具。配置好 `JAVA_HOME` 与 `ANDROID_HOME` 后，在仓库根目录运行以下命令。

```bash
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --install \
  'platforms;android-35' 'build-tools;35.0.0' 'ndk;28.2.13676358'
rustup toolchain install 1.92.0 --profile minimal --target aarch64-linux-android
bash tools/android-build.sh
```

首次构建需要联网。[构建脚本](../tools/android-build.sh)会取得固定版本的 Mikiri、Miai 权重和 RiichiEnv，校验提交号或文件摘要，编译规则、推理与渲染库，最后调用 Gradle Wrapper。直接运行 Gradle 会跳过原生库与模型的准备步骤。

| 文件 | 用途 |
| --- | --- |
| `build/qa.apk` | 可安装的调试签名测试版 |
| `build/qa-test.apk` | 与同次构建的测试版配套的 Android 仪器测试 |
| `build/release.apk` | 未签名的正式包，签名后才能安装 |
| `build/checks.txt` | Rust、C++、JNI、JVM、Lint 和 APK 检查摘要 |

连接一台开启 USB 调试的测试设备后，可用 `adb install -r -t build/qa.apk` 安装测试版。测试版包名为 `dev.riichi.table.qa`，与正式版的存档相互独立。

## 联机回归

完成本地构建后，在同一目录执行以下命令。脚本通过 JNI 加载规则引擎，让四个测试客户端走完东风战和半庄战，检查各席视角、合法操作与计分。GitHub Actions 也会执行此项检查。

```bash
bash checks/lan/loopback.sh
```
