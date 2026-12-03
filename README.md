# TV Guardian — Android TV 防沉迷应用（分支 `TV`）

基于 V1.2 实施方案构建的 **离线优先、遥控器优先** Android TV 防沉迷应用（Kotlin + C++20 NDK + Room + AlarmManager）。

## 目录结构

- `app/src/main/cpp/`：C++20 纯业务核心（固定配比 30 题抽题、字典序干扰项排序、超时优先结算、内容校验）与 JNI 桥接
- `app/src/main/java/com/tvguardian/antiaddiction/`：Android TV 平台接入（四层设备能力探测、Room 事务账本、AlarmManager 降级/开机恢复、Leanback 应用发现、DPC Lock Task 策略、PBKDF2 PIN 与内存超级模式、遥控器 UI）
- `native-tests/`：脱离 Android Framework 可直接运行的 C++20 单元测试
- `content-pipeline/`：离线题库构建与质量门禁脚本（生成 `content.db` 与 SHA-256 清单）
- `scripts/`：Android TV Manifest 兼容性门禁与 16 KB ELF 页对齐校验脚本
- `.github/workflows/android-tv-ci.yml`：自动化 TV 兼容性 CI 流水线
- `docs/`：可行性分析、设备兼容性矩阵与 DPC 预置文档

## 本地快速校验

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
