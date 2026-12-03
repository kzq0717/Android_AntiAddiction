# 电视防沉迷 APP（V1.2）可行性分析与工程落地报告

## 1. 总体结论：**方案高度可行（有条件落地，需严格区分软管控与强管控边界）**

基于《电视防沉迷 APP：产品、概要设计与详细实施方案（V1.2）》的逐项工程审校，结论如下：

- **完全可行且已在本分支工程落地**：
  1. **Kotlin + C++20 NDK 双层架构**：C++20 承担 30 题固定配比抽题、字典序干扰项排序、唯一正确校验、超时优先结算与防跨日负债扣分规则；Kotlin 承担 Android TV 生命周期、Room 事务账本、AlarmManager、Leanback 应用发现、遥控器按键去抖和原生音频。
  2. **离线题库生产流水线**：开发期由 `content-pipeline/build_content.py` 离线构建并校验 `content.db`（覆盖 1–9 年级英语七类题型与多出版社教材元数据映射），运行时通过 SHA-256 校验安装，彻底移除 `INTERNET` 权限。
  3. **错题闭环与周六门禁**：使用 Room `user.db` + 组合唯一索引 `(eventType, sourceId)` 保障奖励与周六扣分幂等；每周每题至多扣一次 300 秒，且不产生跨日负债。
  4. **遥控器优先体验**：2×2 显式焦点映射、独立 KeyCode 防抖（确认键 260ms 且屏蔽长按重复，方向键 80ms）、TV overscan 安全边距、45 秒单调时钟倒计时。
- **高风险约束（必须按能力分级承诺）**：
  1. **后台到时抢屏**：Android 10+ 限制后台启动 Activity（BAL），Android 14 进一步收紧精确闹钟默认权限。普通消费级电视只能承诺 **`SOFT_HOME` 软管控**（默认 HOME 拦截 + 通知提醒 + 回桌面立即门禁）；仅在完成 **Device Owner / DPC + Lock Task** 预置并经目标机型实测后，才升级为 **`MANAGED_KIOSK` 强管控**。
  2. **亮度归零 / 改 `SCREEN_OFF_TIMEOUT`**：已在 V1.2 中移除，不声明 `WRITE_SETTINGS`，避免电视黑屏假死。
  3. **Edge TTS 商用授权**：开发原型可用，正式商用发布前须核验语音再分发授权或切换至明确商用授权的离线语音包。
  4. **非 Android TV 平台**：Samsung Tizen / LG webOS 不可复用同一 APK；Fire OS 作为第二阶段单独适配。

## 2. 自动化 TV 兼容性 CI 门禁

仓库已配置 `.github/workflows/android-tv-ci.yml`，每次推送 `TV` 分支自动执行 4 项门禁：

1. **C++20 Native Core 单元测试**（`-Wall -Wextra -Wpedantic -Wconversion -Wshadow -Werror`）
2. **离线 SQLite 内容质量门禁**（SHA-256、四选一唯一正确、1–9 年级配比、音频防路径穿越）
3. **Android TV Manifest 策略门禁**（`LEANBACK_LAUNCHER`、`HOME+DEFAULT`、`touchscreen=false`、`leanback=false`、横屏、Banner、最小 `<queries>`、禁止 `INTERNET`/`QUERY_ALL_PACKAGES`/`USE_EXACT_ALARM`/`WRITE_SETTINGS`）
4. **Android TV Gradle 编译、Kotlin 单测、Lint 与 16 KB ELF 页对齐校验**（`arm64-v8a` + `x86_64` + NDK r28）
