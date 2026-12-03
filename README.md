# TV Guardian — Android TV 防沉迷应用（分支 `TV`）

基于 V1.2 实施方案构建的 **离线优先、遥控器优先** Android TV 防沉迷应用（Kotlin + C++20 NDK + Room + AlarmManager）。

## 目录结构

- `app/src/main/cpp/`：C++20 纯业务核心（固定配比 30 题抽题、字典序干扰项排序、超时优先结算、内容校验）与 JNI 桥接
- `app/src/main/java/com/tvguardian/antiaddiction/`：Android TV 平台接入（四层设备能力探测、Room 事务账本、AlarmManager 降级/开机恢复、Leanback 应用发现、DPC Lock Task 策略、PBKDF2 PIN 与内存超级模式、遥控器 UI）
- `native-tests/`：脱离 Android Framework 可直接运行的 C++20 单元测试
- `content-pipeline/`：离线题库构建与质量门禁脚本（生成 `content.db` 与 SHA-256 清单）
- `scripts/`：一键编译脚本（`build-android.sh` / `build-android.ps1`）、Android TV Manifest 门禁与 16 KB ELF 页对齐校验脚本
- `.github/workflows/android-tv-ci.yml`：自动化 TV 兼容性与 Release APK/AAB 构建 CI 流水线
- `docs/`：源码编译说明（`BUILD_GUIDE.md`）、可行性分析、设备兼容性矩阵与 DPC 预置文档

## 源码编译快速开始

完整环境配置、签名密钥生成、GitHub Secrets 配置与真机安装说明请见 **[源码编译与发布指南 (`docs/BUILD_GUIDE.md`)](docs/BUILD_GUIDE.md)**。

### 一键编译 Release / Debug 包

```bash
# Linux / macOS：默认编译 Release APK（开启 R8 压缩与 16 KB 页对齐校验）
./scripts/build-android.sh

# 同时编译 Debug + Release APK 与 Release AAB
./scripts/build-android.sh --type all --aab
```

```powershell
# Windows PowerShell：编译 Release APK + AAB
.\scripts\build-android.ps1 -BuildType Release -BuildAab
```

> 本地未配置正式 Keystore 时，可先设置 `TVGUARDIAN_USE_DEBUG_SIGNING_FOR_RELEASE=true` 用于真机自测安装；正式发布请按 `docs/BUILD_GUIDE.md` 配置 `TVGUARDIAN_KEYSTORE_*` 环境变量或 GitHub Actions Secrets。

### 独立运行本地校验

```bash
# 1. C++20 核心单测
g++ -std=c++20 -Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror \
  -Iapp/src/main/cpp/include \
  native-tests/test_tvquiz_core.cpp \
  app/src/main/cpp/src/*.cpp \
  -o /tmp/tvquiz_core_tests && /tmp/tvquiz_core_tests

# 2. 离线题库构建与质量门禁
python3 content-pipeline/build_content.py
python3 content-pipeline/verify_content.py

# 3. Android TV Manifest 兼容性检查
python3 scripts/verify_tv_manifest.py app/src/main/AndroidManifest.xml
```
