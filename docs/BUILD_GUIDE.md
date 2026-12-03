# TV Guardian Android TV 源码编译与发布指南

本文档说明如何从源码构建 **TV Guardian（V1.2 Kotlin + C++20 NDK）** 的 Debug / Release 安装包（`.apk` 与 `.aab`），以及如何在 GitHub Actions CI 中自动签发正式 Release 包。

---

## 1. 环境前置依赖

| 组件 | 推荐版本 | 说明 |
|---|---|---|
| JDK | **17**（Temurin / Corretto） | AGP 8.7.3 与 Kotlin 2.0.21 要求 JDK 17 |
| Gradle | **8.11.1** | 与 `gradle/libs.versions.toml` 匹配 |
| Android SDK Platform | **API 35**（`platforms;android-35`） | `compileSdk = 35`, `targetSdk = 35`, `minSdk = 26` |
| Android Build-Tools | **35.0.0**（`build-tools;35.0.0`） | 资源与 APK 打包 |
| Android NDK | **r28**（`ndk;28.0.13004108`） | 默认支持 Android 15+/TV **16 KB ELF 页对齐** |
| CMake | **3.22.1**（`cmake;3.22.1`） | 编译 C++20 Native Core (`libtvquiz_core.so`) |
| Python | **3.10+** | 运行离线题库流水线与 Manifest 兼容性校验 |
| 宿主机 C++ 编译器（可选） | GCC 12+ / Clang 15+ | 本地直接运行脱离 Android 的 C++20 单元测试 |

使用 Android SDK `sdkmanager` 一键安装所需组件：

```bash
sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0" "cmake;3.22.1" "ndk;28.0.13004108"
```

配置环境变量（或在仓库根目录创建 `local.properties`，写入 `sdk.dir=/你的AndroidSDK路径`）：

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"
```

---

## 2. 准备 Release 正式签名密钥

Android TV 真机安装 Release APK 必须经过有效签名。**切勿将 `.jks` 密钥文件或密码提交到 Git 仓库。**

### 2.1 本地生成正式签名密钥

```bash
keytool -genkeypair -v \
  -keystore tvguardian-release.jks \
  -storetype PKCS12 \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -alias tvguardian-release
```

### 2.2 本地构建时传入签名环境变量

**Linux / macOS：**

```bash
export TVGUARDIAN_KEYSTORE_PATH="/abs/path/to/tvguardian-release.jks"
export TVGUARDIAN_KEYSTORE_PASSWORD="你的keystore密码"
export TVGUARDIAN_KEY_ALIAS="tvguardian-release"
export TVGUARDIAN_KEY_PASSWORD="你的key密码"
```

**Windows PowerShell：**

```powershell
$env:TVGUARDIAN_KEYSTORE_PATH = "C:\keys\tvguardian-release.jks"
$env:TVGUARDIAN_KEYSTORE_PASSWORD = "你的keystore密码"
$env:TVGUARDIAN_KEY_ALIAS = "tvguardian-release"
$env:TVGUARDIAN_KEY_PASSWORD = "你的key密码"
```

> **仅用于本地真机自测（无正式 Keystore 时）**：可设置 `TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE=true`，使 Release 包临时使用 debug 签名以便直接 `adb install`。

---

## 3. 使用一键编译脚本（推荐）

脚本会自动串联 **离线题库构建与哈希校验 → TV Manifest 门禁 → C++20 原生单测 → Kotlin 单测与 Lint → Gradle 打包 → 16 KB ELF 页对齐校验 → 归档 `dist/` 与生成 `SHA256SUMS.txt`**。

### Linux / macOS

```bash
# 编译 Release APK（默认）
./scripts/build-android.sh

# 同时编译 Debug + Release APK 与 Release AAB
./scripts/build-android.sh --type all --aab

# 仅编译 Debug APK（跳过单测快速验证）
./scripts/build-android.sh --type debug --skip-tests
```

### Windows (PowerShell)

```powershell
# 编译 Release APK（默认）
.\scripts\build-android.ps1

# 同时编译 Debug + Release APK 与 Release AAB
.\scripts\build-android.ps1 -BuildType All -BuildAab

# 仅编译 Debug APK
.\scripts\build-android.ps1 -BuildType Debug -SkipTests
```

编译产物统一输出至 `dist/` 目录：
- `dist/tvguardian-android-tv-release.apk`（启用 R8 混淆、资源压缩与 16 KB ELF 对齐）
- `dist/tvguardian-android-tv-release.aab`（传入 `--aab` / `-BuildAab` 时生成）
- `dist/tvguardian-android-tv-debug.apk`
- `dist/SHA256SUMS.txt`

---

## 4. 手动分步编译命令

如需单独执行某一环节，可直接使用以下命令：

```bash
# 1. 构建并校验离线 SQLite 题库（生成 content.db 与 SHA-256 清单）
python3 content-pipeline/build_content.py
python3 content-pipeline/verify_content.py

# 2. Android TV Manifest 兼容性门禁检查
python3 scripts/verify_tv_manifest.py app/src/main/AndroidManifest.xml

# 3. 宿主机 C++20 核心单测
g++ -std=c++20 -Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror \
  -Iapp/src/main/cpp/include \
  native-tests/test_tvquiz_core.cpp \
  app/src/main/cpp/src/*.cpp \
  -o /tmp/tvquiz_core_tests && /tmp/tvquiz_core_tests

# 4. Kotlin 单元测试与 Android Lint
gradle testDebugUnitTest testReleaseUnitTest lintDebug

# 5. 编译 Release APK 与 Release AAB
gradle assembleRelease bundleRelease

# 6. 校验 APK 内所有 .so 均包含 arm64-v8a 且满足 16 KB 页对齐
./scripts/verify_16kb_alignment.sh app/build/outputs/apk/release/app-release.apk
```

---

## 5. GitHub Actions CI 自动发布 GitHub Release

`.github/workflows/android-tv-ci.yml` 在每次推送 `TV` / `main` 分支、推送 `v*` 标签或手动触发 `workflow_dispatch` 时，都会自动执行全部门禁校验，并：
1. 在仓库 **Releases 页面** 自动创建/更新 Release（默认 `v1.2.0-tv`，或对应的 `v*` 标签），直接挂载 `tvguardian-android-tv-v1.2.0-release.apk`、`tvguardian-android-tv-v1.2.0-release.aab`、`tvguardian-android-tv-v1.2.0-debug.apk` 与 `SHA256SUMS.txt` 供一键下载。
2. 同步在 GitHub Actions 运行记录中归档 **`tvguardian-android-tv-release`** 与 **`tvguardian-android-tv-debug`** 制品。

如需 CI 使用您的正式生产密钥签名，只需在 GitHub 仓库的 **Settings → Secrets and variables → Actions** 中配置以下 4 个 Secret：

| Secret 名称 | 获取方式 / 说明 |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | `base64 -w 0 tvguardian-release.jks` 的输出字符串 |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore 密码 |
| `ANDROID_KEY_ALIAS` | Key 别名（如 `tvguardian-release`） |
| `ANDROID_KEY_PASSWORD` | Key 密码 |

未配置上述 Secret 时，CI 会自动生成临时签名的 Release 包用于安装与 16 KB 兼容性回归验证。

---

## 6. 安装到 Android TV / Google TV 真机

```bash
# 通过局域网连接电视 ADB（在电视开发者选项中开启网络调试）
adb connect <电视IP>:5555

# 安装 Release APK
adb install -r dist/tvguardian-android-tv-release.apk

# 可选：若需在受控盒子的出厂状态下预置 Device Owner (MANAGED_KIOSK)
# 详见 docs/DPC_PROVISIONING.md
```

---

## 7. 常见问题排查

- **提示 `ANDROID_HOME` 未设置**：设置环境变量或创建 `local.properties` 并写入 `sdk.dir=/path/to/Android/Sdk`。
- **NDK / CMake 版本缺失**：确认 `sdkmanager` 已安装 `ndk;28.0.13004108` 与 `cmake;3.22.1`。
- **生成的 APK 文件名为 `app-release-unsigned.apk`**：表示未提供 `TVGUARDIAN_KEYSTORE_PATH` 且未启用 `TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE=true`；请按第 2 节配置签名后重新编译。
- **16 KB 对齐检查失败**：确认未降级 NDK 版本且 `app/src/main/cpp/CMakeLists.txt` 保留了 `-Wl,-z,max-page-size=16384`。
