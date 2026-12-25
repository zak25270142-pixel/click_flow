# ClickFlow 项目长期笔记

- **位置**：`d:/work/small_project/click_flow`（2026-12-25 从 `C:/Users/LEGION1/Desktop/tempwork/clickflow-android` 独立迁出；`legacy/clickflow-js/` 为早期 AutoJs6 同源脚本版存档，已废弃）。
- **当前版本**：v0.16.0 / versionCode 32；**Flow v3，不向下兼容**：旧存档（version<3）加载即重置为初始 `while 1`，不做迁移。
- **构建**：`bash build-apk.sh assembleDebug`，产物 `ClickFlow-debug.apk` + `dist/ClickFlow-debug.apk`。工具链共用 `C:/Users/LEGION1/Desktop/tempwork/toolchain`（JDK17 + Gradle 8.9 + Android SDK34），脚本自身路径自定位。
- **本地测试**：`bash tests/logic/run-test.sh`（42 项断言，覆盖 CardRules/Flow，纯 JVM 不连接手机）。
- **设备控制铁律**：任何测试先在电脑本地做；ADB 安装 APK 可直接执行，模拟点击/输入或改设备状态的测试须先说明并获批。真机为 OPPO PKQ110 / Android 16 / 1080×2412 / 480dpi（adb serial `1f8f0e46`）。
- **核心模型**：最小单位是「快照」与「坐标点」。`Point` 绝对点（归一化）；`Snapshot` = 名称 + PNG 模板 + 阈值 + 查找范围（固定框或绑定 2 点围成正矩形，DAG 防环） + 多个 `RelPoint`（相对匹配落点左上角的 px 偏移）。脚本积木 `Card` 三类：基础（Delay / 点击 / 拖动）、分支（if / elif / else 各 1 槽 + DelayUntil）、循环（while / break / continue）。
- **关键实现**：`TemplateFinder` 灰度金字塔粗搜 + 逐级灰度 ZNCC + RGB NCC 精验，悬浮条遮罩在粗搜/细化/精验全程剔除；`Runner` 分支链求值、while 组合条件、坐标点解析与缓存；`ProgrammingActivity` 三页签样板拖出即实例。
- **开发陷阱**：
  - `uiautomator dump` 会短暂 unbind 无障碍服务触发 cleanup 关闭会话，调试悬浮层时别用。
  - ColorOS 启用无障碍会弹安全确认，需点「保持开启」；其它自动点击器服务可能干扰注入事件。
  - Android 10 及以下 `takeScreenshot` 返回 null，需主页「授权截图」走 MediaProjection。
  - 悬浮条区域必须作为 `maskedRects` 从模板查找全程剔除，否则对齐被带偏。
- **USB 安装**：手机开开发者选项 + USB 调试并授权 RSA，`adb devices` 确认 `device`，然后 `adb install -r ClickFlow-debug.apk`，最后在系统无障碍设置里手动开启 ClickFlow 服务。详见 README。
- 详细版本演进与真机验证记录见 `PROJECT_HISTORY.md`；记忆于 2026-12-25 从工作区日志整理迁移。
