# ClickFlow 版本演进与关键决策（由 2026-12-23 ~ 12-25 工作区日志整理）

## 起点与早期（2026-12-23）
- 两套同源实现：`tempwork/clickflow`（AutoJs6 脚本，已归档至 `legacy/clickflow-js`）、`clickflow-android`（Kotlin 原生）。
- 0.4.0（vc5）：`capture()` 仅走 AccessibilityService.takeScreenshot(API30+)，Android 8.1 返回 null → 新增 `ProjectionGrabber.kt`（API<30 走 MediaProjection），置信度改 RGB 三通道 NCC，while 未设上限默认 30 轮，音量下键急停。
- 0.5.0（vc7）：主页/编程页按 Material3 重写；悬浮条改整条 DragBar 可拖且位置持久化（修「拖不动」）。
- 0.5.1~0.5.2：USB 调试真机联调（OPPO PKQ110 / Android 16 / 1080×2412 / 480dpi），takeScreenshot 54ms 可用；修编程页嵌套文字挤压、主页状态不实时刷新、编辑层命中优先级（类型 点>拖>比 → 选中优先 → 后添加在上）。
- 0.6.0（vc10）：编辑层透明底+深色彩色描边（点绿/拖橙/比蓝）；编程页改 Scratch 风积木（分类强色、C 型凹槽、长按拖拽排序/嵌套/空槽）。
- 0.7.0（vc11）：`FlowStore` 存档 `saves/<key>`（flow.json + img）、`_autobackup`、generation；主页存档区；按钮布局预览与 `onOwnUi` token 化隐藏。
- 0.8.0（vc12）：悬浮条横排五钮、边缘 28dp 内自动贴边收缩；编辑工具条可拖动持久化；双击比对框打开快照面板。

## 存档/会话/交互打磨（2026-12-24）
- 0.9.0（vc13）：悬浮条竖排；`active_key` 存档绑定（save 自动同步回绑定存档）；独立 `ArchiveActivity`；主页精简。
- 0.9.1~0.9.2（vc14~15）：抽出 `BarUi.kt` 统一悬浮条与编辑工具条；自绘 GripView 必须 override onMeasure 固定 24×22dp；六点柄原地收起/展开；自绘 PlayPauseView；编辑条竖排锚定主条六点柄。
- 0.10.0~0.10.3（vc16~19）：撤回/重做 JSON 栈 40 步（自绘箭头 + Ctrl+Z / Ctrl+Shift+Z）；坐标口径统一整屏 1080×2412（修编辑画布与 Runner 错位）；组件精确编辑弹窗与默认前摇/后摇；去日常 toast、点亮改文字变色+10dp 光晕；页面说明小字全删集中到指南页。
- 0.11.0~0.11.1（vc20~21）：主页「开始」进入未保存空档并弹球，服务连接不再自动弹球；悬浮条「关闭」；编辑工具条与悬浮条合并为同一窗口原位切换内容。
- 0.12.0（vc22）：**会话 = 画布窗 + 胶囊窗** 架构重构：`sessionActive`/`canvasView`/`barWindowShown`，全透明画布窗 1×1 GONE ↔ MATCH 切换，胶囊窗永远压在画布上方；`closeFlow` 走 `closeSession`。
- 0.12.1~0.12.5（vc23~27）：`addStateListener/notifyState` 消除主页状态滞后；编辑态六点柄可收起；开始按钮二态（无障碍未开灰不可点）；保存静默 + `uniqueArchiveName`/覆盖/改名；读档去确认弹窗；「关闭」彻底清会话生命周期（停运行、摘预览、清两窗、清 logs、解绑并删工作副本）。
- 0.13.0~0.13.1（vc28~29）：「穿透」改眼睛图标：显示态空白处转发触摸到底下应用，隐藏态画布 NOT_TOUCHABLE；编辑条眼睛与主条眼睛合并为同一 View 并按 editContent 动态分流。
- 0.14.0（vc30）：拖动标记放大（起点圆 8.5dp、空心终点三角）；组件编辑面板重做（默认前摇/后摇 + 持续时间 dur）；比对面板缩略图列表与快照详细设置；删 `Snapshot.enabled`；缩放比对框自动清空尺寸不符旧快照，撤回可恢复。

## 模板查找与数据模型重构（2026-12-25）
- 0.15.0（vc31）：新增 `TemplateFinder.kt`（灰度金字塔粗搜 → 逐级灰度 ZNCC 细化 → RGB NCC 精验），模板查找抗位移；`Snapshot` 增加取样框/默认偏移，`Card` 增 `file/useOff/offX/offY` 与 `locate`；`Runner` 引入 `Ctx(dx,dy)` 命中分支内坐标叠加 δ。
- 0.15.0 追加（未 bump）：
  - **不向下兼容**：Snapshot 全字段必写，缺 `sx/ox/sw` 直接丢弃，删除全部回退哨兵。
  - 持续时间必填 ≥1（tap 40 / drag 300 / compare 40），Runner 不再兜底。
  - 比对组件选项 `fillSample` / `centerAnchor` 默认 true；「更多设置」独立滚动面板；采样框只限制在屏幕内，模板未完整落在比对框内默认不匹配。
  - **TemplateFinder 遮罩修复**：本地 numpy 复现证实无 mask 时对齐漂到 182（真机旧实现 92.1% @183），mask-aware 收敛 162（真机 100% @162）。修复：粗搜仅对与 mask 相交的候选逐格跳过，其余走积分图快路径；`grayScore` 细化与最终 RGB 精验全程剔除 mask 像素；细化限制 ROI±(scale-1)，最终严格模板完整落 ROI。
- **0.16.0（vc32，当前）**：按用户最终方案整体重写 `Flow.kt` / `Runner.kt` / `EditOverlay.kt` / `ProgrammingActivity.kt`，新增 `CardRules.kt`：
  - 采集/编辑页只留「取点」与「采样」；采样临时框拍完即存快照，画布不留痕；前摇/后摇/偏移锚点/locate/比对组件全删。
  - 快照可命名，相对点挂在快照上（多个、单独命名）；查找范围默认固定拍摄框，或绑定两绝对/相对点围成正矩形（DAG 防环）。
  - 编程页三页签（基础/分支/循环）+ 样板区拖出即实例；基础 Delay/点击/拖动，分支 if/elif/else（各 1 槽，elif 接 if 下、else 接 if/elif 下）+ DelayUntil，循环 while/break/continue（while 属性全可选按「且」组合，初始 `while 1`）。
  - 本地验证：42 项 JVM 断言全通过 + APK 构建通过；尚未真机验收（用户规则：需先审批）。

## 测试与收尾约定
- 所有逻辑/算法测试先在电脑本地跑；ADB 安装 APK 可直接执行，模拟点击/输入或改设备状态须先向用户说明并获批（2026-12-25 用户放宽安装授权）。
- 真机测试收尾固定动作：删测试存档与 `_autobackup`，清工作副本与 `cf_store`，force-stop 后重设 `enabled_accessibility_services` 恢复 Bound，主页前台、悬浮条关闭，保留用户现有存档。
- `uiautomator dump` 会短暂 unbind 无障碍服务触发 cleanup 关闭会话，调试悬浮层时禁用。
