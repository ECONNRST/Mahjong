# 发布立直牌桌 1.0

[Android ARM64 工作流](.github/workflows/android.yml)使用 Android 应用 ID `dev.riichi.table`、版本名 `1.0`、版本码 `15`。GitHub Releases 中唯一上传的附件是可直接安装的 [release.apk](https://github.com/ECONNRST/Mahjong/releases/latest/download/release.apk)。

## 1　构建与发布条件

推送到 `main`、在 **Actions → Android ARM64 → Run workflow** 中手动选择 `main` 运行，或首次推送 `v1.0` 标签，都会触发发布流程。

工作流从源码构建，执行 C++、JNI、Rust、JVM、Lint、APK 和四客户端联机检查。通过检查后，工作流签名并验签，直接在 GitHub Releases 公开发布 `v1.0`，将文件的 SHA-256 校验值写入发布说明。

若 `v1.0` 已公开，工作流不会重复上传安装包或移动标签。拉取请求只运行构建和检查。

[本地构建](docs/BUILD.md#在-linux-上构建)生成的 `build/release.apk` 仍需自行签名。

## 2　配置正式签名

在仓库 **Settings → Environments** 中创建名为 `release` 的环境。将部署范围限制为分支 `main` 和标签 `v1.0`，根据需要设置审批人。Fork 仓库的维护者也要在自己的副本中配置环境并使用自己的签名密钥。审核工作流和签名脚本后，在该环境的 **Environment secrets** 中添加以下四项。

| Secret | 值 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 已备份的正式 JKS 或 PKCS12 文件的 Base64 内容 |
| `ANDROID_KEY_ALIAS` | 正式签名条目别名 |
| `ANDROID_KEYSTORE_PASSWORD` | 密钥库密码 |
| `ANDROID_KEY_PASSWORD` | 私钥密码，与密钥库密码相同时填同一值 |

正式密钥和密码应离线备份，日后更新应用仍需保持签名一致。勿提交密钥库、Base64 文件或密码。Base64 只是编码。使用 GitHub CLI 配置凭据时，先将 `KEYSTORE_PATH` 设为仓库外的密钥库路径，再从仓库目录运行以下命令。

```bash
set -o pipefail
base64 < "${KEYSTORE_PATH:?请设置正式密钥库路径}" | tr -d '\r\n' | gh secret set ANDROID_KEYSTORE_BASE64 --env release
gh secret set ANDROID_KEY_ALIAS --env release
gh secret set ANDROID_KEYSTORE_PASSWORD --env release
gh secret set ANDROID_KEY_PASSWORD --env release
```

[签名脚本](tools/sign-release.sh)检查包名、版本、ABI、对齐和调试标记，拒绝默认调试签名。只有签名步骤使用环境中的签名凭据，脚本退出时清理临时密钥库。

## 3　核验安装包与更新版本

从 [Releases](https://github.com/ECONNRST/Mahjong/releases/latest) 下载 `release.apk` 到仓库根目录。执行以下检查，将文件 SHA-256 与发布说明中的值比对，再将证书 SHA-256 指纹与自己保存的正式证书比对。

```bash
sha256sum release.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs release.apk
python3 tools/check-apk.py release.apk
```

每次更新应用都要提升版本号和版本码，使用新标签。同步更新 [Gradle 版本](app/build.gradle.kts)、[APK 校验](tools/check-apk.py)、[签名校验](tools/sign-release.sh)与[工作流](.github/workflows/android.yml)，并更新 `release` 环境允许部署的标签。

参见 [GitHub 环境](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments)、[Secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets)、[GitHub Releases](https://cli.github.com/manual/gh_release_create) 和 [Android 签名](https://developer.android.com/studio/publish/app-signing)。
