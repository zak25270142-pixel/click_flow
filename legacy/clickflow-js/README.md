# ClickFlow — 手机端「条件式自动点击流水线」

自用抢课 / 抢票。跑在 **AutoJs6**（或 AutoX.js）上，无需 Root，无需电脑编译。
它针对通用自动点击器的痛点：**支持 if 分支、while/repeat 多层嵌套循环、break/continue、变量计数、组合条件**，并且支持 **模板找图** 和 **像素比色** 两种判断。

> 引擎逻辑已在本机用 Node 做过程序化模拟测试（`node tests/sim_test.js`，30+ 断言全过）。  
> **尚未在 OPPO A5 真机上跑过**——AutoJs 的截图/点击 API 只能到手机上验证，见文末「真机注意」。

---

## 1. 目录结构（都在 `C:/Users/LEGION1/Desktop/tempwork/clickflow/`）

| 文件 | 用途 | 放手机上哪 |
|---|---|---|
| `clickflow.js` | 主脚本：流水线引擎 + 你的 FLOW | 任意 AutoJs6 可访问目录，如 `/sdcard/脚本/` |
| `tools/probe.js` | 手机端探针：截整屏 / 裁剪模板 / 取色 | 与 `clickflow.js` 同目录 |
| `sim/sim.js` + `sim/png.js` | **PC 端模拟验收**：拿真实截图跑同一份 FLOW | 不上手机 |
| `tests/sim_test.js` | PC 端引擎单元测试（假运行时，30+ 断言） | 不上手机 |
| `tests/make_fixture.js` | 生成演示用的假截图 `sim/shot.png` 和假模板 | 不上手机 |

PC 上用 Node 直接跑（本机 Node 22 已验证）：`node tests/sim_test.js`、`node sim/sim.js`。

手机上会用到两个目录，脚本自动创建：
- `/sdcard/clickflow/img/` —— 模板小图（`refresh.png` 等）
- `/sdcard/clickflow/run.log` —— 运行日志（事后排查用）

---

## 2. 五步上手

1. **装 AutoJs6**：从 GitHub `SuperMonster003/AutoJs6` 的 Releases 下 APK 安装（AutoX.js 也能跑，API 兼容）。
2. **给权限**（ColorOS 会杀后台，缺一不可）：
   - 设置 → 其他设置 → 无障碍 → 开启 **AutoJs6**；
   - 设置 → 应用管理 → AutoJs6 → 权限：存储、悬浮窗（显示在其他应用上层）、后台弹出界面 全给；
   - 设置 → 电池 → 应用耗电管理（或「AutoJs6 → 耗电保护」）→ 允许后台运行 / 忽略电池优化；
   - 设置 → 其他设置 → 应用管理 → 自启动 → 允许 AutoJs6；
   - 最近任务界面 → 下拉 AutoJs6 卡片 **锁定**。
3. **拷文件**：把 `clickflow.js`、`probe.js` 拷到手机 `/sdcard/脚本/`（AutoJs6 默认脚本目录，或你自建的目录）。
4. **做素材**：在 AutoJs6 里运行 `probe.js`：
   - 菜单 1：截整屏 → `/sdcard/clickflow/shot.png`，去相册/图片编辑器量像素坐标（长按看位置）；
   - 菜单 2：输入模板名 + 像素矩形 `x1,y1,x2,y2`（例如 `300,1200,420,1280`），5 秒内切到目标界面，脚本自动裁剪保存到 `/sdcard/clickflow/img/` 并弹窗告诉你归一化 `region`；
   - 菜单 3：输入像素点 `x,y`，返回 `#rrggbb` 和归一化坐标，直接可用于 `color` 条件。
5. **改流水线、运行**：打开 `clickflow.js` 改 `FLOW` 数组 → 运行 → 按提示授权截图 → **音量下键 = 随时停止**。

---

## 3. 流水线语法速查

**坐标一律是归一化坐标**：`x,y` 取 0~1（屏幕宽高的比例），`region` 是 `[x, y, w, h]` 归一化矩形。  
`x:0.5, y:0.8` = 水平居中、80% 高度处。屏幕是 720×1520 还是别的分辨率都不用改。

### 指令（`op`）

| op | 字段 | 说明 |
|---|---|---|
| `log` | `msg`（支持 `{变量名}` 插值） | 打日志 |
| `wait` | `ms` | 等待 |
| `click` | `{x,y}` **或** `{on:"a.png", region?, threshold?, ox?, oy?}` | 点比例坐标 / 点模板匹配到的中心（`ox,oy` 像素微调）；`after` 为点击后等待 ms |
| `swipe` | `x1,y1,x2,y2,dur` | 滑动，比例坐标 |
| `back` | — | 按返回键 |
| `shot` | `path?` | 保存当前屏到图片（调试用，默认 `/sdcard/clickflow/shot.png`） |
| `waitFor` | 条件（可直接平铺 `image/color`，也可写 `cond`）+ `timeout` `poll` `onTimeout:"stop"` | 等条件成立，超时默认继续（`onTimeout:"stop"` 则终止） |
| `if` | `cond` + `then:[...]` + `else:[...]` | 分支，内部可任意嵌套 |
| `while` | `cond` + `do:[...]` + `max` + `interval` + `countVar` | 条件循环；`max` 默认 30 轮，达到自动跳出（防死循环）；`countVar` 把轮次写进变量可取用（`{n}`） |
| `repeat` | `times` + `do:[...]` + `indexVar` + `interval` | 计数循环 |
| `set` / `inc` | `name`, `value` / `by` | 设变量 / 变量加数 |
| `break` / `continue` | — | 只作用于**最近一层**循环 |
| `stop` | `msg?` | 立即结束整条流水线 |

### 条件（`cond`）

| 写法 | 含义 |
|---|---|
| `{image:"a.png", region:[x,y,w,h], threshold:0.85}` | 屏幕（或区域内）找模板图，`threshold` 是相似度 0~1，不写默认 0.85；`region` 省略为全屏 |
| `{color:"#ff8800", x:0.5, y:0.9, tol:20}` | 比一个像素的颜色，`tol` 为单通道最大差值 0~255，默认 20 |
| `{compare:["n", ">=", 3]}` | 变量与数字比较，支持 `== != > >= < <=` |
| `{all:[c1,c2,...]}` | 全部成立 |
| `{any:[c1,c2,...]}` | 任一成立（**注意按顺序短路，排前面的会先截图**） |
| `{not:c}` | 取反 |

同一次条件求值里（例如 `all` 的多个子条件）**共用一张截图**，不会重复截屏；不同节点/不同轮次之间会重新截图。

### 其它全局配置（脚本顶部 `CFG`）

- `defaultThreshold: 0.85` 默认相似度；`defaultPoll: 250` waitFor 轮询间隔 ms
- `maxLoops: 30` while 默认上限；`clickJitter: 2` 点击坐标 ±2px 随机抖动
- `logToFile: true` 日志写入 `/sdcard/clickflow/run.log`

---

## 4. 两个示例

### 示例 A：模板版（脚本里自带的 `FLOW`，抢课/抢票通用骨架）

逻辑：等刷新按钮出现 → 循环（最多 60 轮，每轮间隔 300ms）→ 若「已售罄」或按钮变灰 → 点刷新；否则若「立即报名」→ 点它 → 等「确认提交」弹窗出现 → 点确认 → 若看到「提交成功」结束；再加一道 `n >= 40` 兜底 break。

需要的模板：`refresh.png`、`sold_out.png`、`apply.png`、`confirm.png`、`success.png`（按你的 App 实际按钮裁）。改文件名/区域即可复用。

### 示例 B：纯像素版（零模板，最容易先跑通）

适合按钮颜色会从灰变亮、位置固定的场景：

```js
var FLOW_NAME = "纯像素：等按钮变亮就点";
var FLOW = [
  { op: "set", name: "n", value: 0 },
  {
    op: "while", cond: { not: { image: "success.png" } }, max: 120, interval: 300, countVar: "n",
    do: [
      {
        op: "if",
        cond: { all: [
          { color: "#ff6a00", x: 0.5, y: 0.92, tol: 25 },      // 底部按钮变成橙色
          { color: "#ffffff", x: 0.5, y: 0.10, tol: 25 }       // 页面顶部仍是白色栏（防误判）
        ] },
        then: [
          { op: "click", x: 0.5, y: 0.92, after: 600 },
          { op: "waitFor", image: "confirm.png", region: [0.1, 0.55, 0.8, 0.4], timeout: 3000 },
          { op: "if", cond: { image: "confirm.png", region: [0.1, 0.55, 0.8, 0.4] },
            then: [{ op: "click", on: "confirm.png", after: 1000 }] }
        ],
        else: [{ op: "log", msg: "第 {n} 轮：还不能点" }]
      }
    ]
  }
];
```

### 嵌套循环 / 变量写法（示意）

```js
{ op: "while", cond: { compare: ["round", "<", 5] }, countVar: "round", max: 5, do: [
    { op: "repeat", times: 3, indexVar: "k", do: [
        { op: "if", cond: { compare: ["k", "==", 2] }, then: [{ op: "continue" }], else: [] },
        { op: "if", cond: { image: "ok.png" }, then: [{ op: "break" }], else: [] },   // 只跳出 repeat
        { op: "click", x: 0.5, y: 0.5, after: 300 }
    ] },
    { op: "if", cond: { image: "done.png" }, then: [{ op: "break" }] }               // 跳出 while
] }
```

---

## 5. PC 端验收（先不上手机，在电脑上验）

**能验什么**：流水线逻辑（分支/循环/break/变量/中断）、模板素材质量与阈值、点击坐标、比色值、截图上的命中位置。
**验不到什么**：AutoJs 真机 API 行为、A5 上的真实耗时、点完之后的页面跳转（见下方对照）。

```bash
cd C:/Users/LEGION1/Desktop/tempwork/clickflow

# 1) 可选：先看内置演示（假截图 + 假模板）
node tests/make_fixture.js
node sim/sim.js

# 2) 用你的真实素材验收（推荐流程）
#    手机截一张目标页面图 → 传到 PC 覆盖 sim/shot.png
#    模板放 sim/img/（文件名与 FLOW 里一致，直接拷手机上同一份）
node sim/sim.js --shot sim/shot.png --img sim/img
#    其它参数：--out 标注图路径（默认 sim/out/annotated.png）  --log-full 打印全部日志
```

看三块输出：

1. **模板匹配报告** —— 每张模板的「区域 / 阈值 / 最佳相似度(NCC 0~1) / 命中左上角」：
   - `✔` 说明这张图在阈值下能找到；若位置不在按钮上，就是**误命中**，要收紧 `region` 或换更独特的模板；
   - `✘` 若最佳分很接近阈值（差 0.02~0.05），可微调 `threshold`；最佳分很低（<0.5）说明模板与截图对不上（尺寸/缩放/被遮挡/裁错）。
2. **运行日志（虚拟时钟）** —— 看 `if → then/else`、`while 结束（执行 N 轮）`、`waitFor 成立/超时` 是否符合你设计的路径；sleep 只是推进虚拟时间，不真等。
3. **标注图** `sim/out/annotated.png` —— 绿框=匹配通过并定位到的模板位置，橙框=未过阈值时的最佳候选（用来判断是"差一点"还是"完全不对"），红十字=实际点击坐标。

**收尾检查清单**：分支是否走对 → 没用到的模板会不会在正常页面上误报（看它的最佳分够不够低）→ 点击坐标是否落在按钮上（对照标注图）→ `tol` 比色值是否与你 probe 取到的一致。改完再跑，一次 0.5~1s（演示 40 轮、881 次截图耗时 0.6s，所以可以反复调）。

**模拟器是怎么近似的**（心里有数即可）：灰度化 → 大区域自动降采样（面积 >40 万 px 用 3×，>8 万用 2×）+ 候选点附近全分辨率细化 → 零均值归一化互相关；纯色模板退化为平均绝对差。`clickJitter` 置 0 保证可复现。它和 AutoJs 原生 `findImage` 都是 0~1 相似度，但**分数不严格相等**，真机阈值建议留 0.03~0.05 余量。

**局限**：单屏验收——同一张截图会被重复使用（比如示例里点完「立即报名」后看到的还是原页面，confirm 永远不出现）。要验点击后的下一步页面，把 FLOW 里对应片段单独截出来、配那张页面截图再跑一次即可。

补充手段：`scrcpy` 投屏后可在 PC 上鼠标操作真机（跑的还是手机）；Android 模拟器里装 AutoJs6 是中间验证，但 ColorOS 杀后台/无障碍保活的问题只有真机才暴露。

---

## 6. 真机注意（OPPO A5 / ColorOS）

- **截图权限**：每次启动脚本系统会弹一次「开始录制或投放」→ 点「立即开始」；不给就一直截不到图。`captureScreen()` 走 MediaProjection，Android 8.1 可用；不需要 Android 11 的无障碍截图。
- **自检顺序**：先用示例跑，看 `/sdcard/clickflow/run.log`；如果卡在找图，用 `{op:"shot"}` 把当时的屏存下来对比模板——**截图分辨率必须和裁模板时一致**（AutoJs 截屏就是设备分辨率，别用相册里缩放过的图当模板）。
- **耗时**：每次判断 = 一次截图 + 一次匹配。A5 是入门级芯片，**没实测过**，量级估计每轮 0.3~1s；所以：模板尽量小（100×40 上下）、`region` 卡紧按钮附近、别全屏找图。想更快可以只用 `color` 条件（比色比找图便宜得多）。
- **状态栏/弹窗干扰**：截图包含状态栏；通知横幅、系统弹窗可能挡住按钮导致误判，尽量给 `region` 限定主体区域，或条件里加 `not` 排除。
- **验证码/滑块/支付确认**：脚本不处理，也不建议硬搞；流程设计成「最后一步停下来等你自己点」。
- **轮询频率**：`interval` 保持 ≥300ms（脚本默认就是），别同一页面开多个脚本并发刷；高频行为可能触发平台风控或账号限制，风险自担，仅限自用。
- **颜色会受屏幕亮度/深色模式/主题影响**：`color` 条件前先确认 app 没开自动夜间模式，`tol` 不要给太严。

---

## 7. 关于「独立 APK」

这台电脑上没有 JDK/Android Studio/Android SDK（已确认），所以**这里编译不出 APK、也没法签名**。两条路：

1. **先用 AutoJs6 跑脚本**（本方案，零编译，今天就能用）。
2. 如果一定要独立 App：我可以把完整 **原生 Kotlin 工程**写出来（`AccessibilityService` 发手势点击 + `MediaProjection` 截图 + `images.findImage` 同款模板匹配 + 本套 JSON 流水线解释器 + 手机上导入素材的界面），你在装有 Android Studio 的机器上 Build APK。告诉我一声，我直接建工程。
