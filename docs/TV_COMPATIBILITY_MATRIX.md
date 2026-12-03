# Android TV 设备兼容性验证矩阵（阶段 0 模板）

> 原则：按具体型号 + 固件版本记录，绝不仅凭品牌或 `SDK_INT` 推断强管控能力。

| 设备型号 | 系统/平台 | API Level | ABI | 可装 APK | Leanback 入口 | 默认 HOME | 精确闹钟 | Device Owner / Lock Task | 实测运行模式 | 备注 |
|---|---|---|---|---|---|---|---|---|---|---|
| Sony Bravia XR (示例) | Google TV | 34 | arm64-v8a | 待测 | 待测 | 待测 | 待测 | 待测 | SOFT_HOME | Android 14 默认未授精确闹钟 |
| TCL Android TV (示例) | Android TV | 31 | arm64-v8a | 待测 | 待测 | 待测 | 待测 | 待测 | SOFT_HOME | 需验证遥控器 Menu 键码 |
| AOSP 电视盒子 (示例) | AOSP TV | 30 | arm64-v8a | 待测 | 待测 | 待测 | 待测 | 待测 | MANAGED_KIOSK (候选) | 可在出厂重置后通过 ADB 预置 DPC |
| Amazon Fire TV Stick | Fire OS | — | — | 第二阶段 | 需单独适配 | — | — | — | 第二阶段 | 不纳入 V1 首测 |
| Samsung Tizen / LG webOS | 非 Android | — | — | 不支持 | 不支持 | 不支持 | 不支持 | 不支持 | UNSUPPORTED | 需独立原生端 |
