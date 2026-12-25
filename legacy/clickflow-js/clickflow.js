/**
 * ============================================================
 *  ClickFlow —— 条件式自动点击流水线（AutoJs6 / AutoX.js 脚本）
 *  适用：OPPO A5 (ColorOS / Android 8.1+)，自用抢课、抢票等
 * ============================================================
 * 用法：
 *   1. 手机安装 AutoJs6，开启无障碍服务，并给足 自启动 / 悬浮窗 /
 *      后台弹出界面 / 忽略电池优化 权限（ColorOS 会杀后台）
 *   2. 把本文件放到 AutoJs6 的脚本目录（如 /sdcard/脚本/clickflow.js）
 *   3. 模板图放 /sdcard/clickflow/img/*.png（用 tools/probe.js 裁剪）
 *   4. 改下面的 FLOW，运行。运行中按【音量下键】随时停止。
 *
 * 流水线 = 一个数组，从上到下执行；每个节点一条指令（op）：
 *   - 顺序：log / wait / click / swipe / back / shot / stop
 *   - 分支：if   （then / else 各是一个子流水线，可任意层嵌套）
 *   - 循环：while（cond + do，到上限自动跳出）、repeat（times + do）
 *           循环里可以用 break / continue
 *   - 等待：waitFor（条件在超时内成立才继续，否则按 onTimeout 处理）
 *   - 变量：set / inc，配合条件 compare 使用
 *   - 条件：image(模板找图) / color(像素比色) / all / any / not / compare
 *
 * 坐标一律用【归一化坐标】：0~1 的屏幕比例，x 向右、y 向下。
 * 例如 {x:0.5, y:0.8} 就是屏幕水平居中、80% 高度处。
 * 这样不用关心分辨率是 720x1520 还是别的。
 * ============================================================
 */

// ============================ 全局配置 ============================
var CFG = {
  imgDir: "/sdcard/clickflow/img/",   // 模板图目录
  logFile: "/sdcard/clickflow/run.log",
  logToFile: true,                    // 运行日志同时写入 run.log，方便事后看
  defaultThreshold: 0.85,             // 模板匹配相似度阈值 (0~1)
  defaultPoll: 250,                   // waitFor 轮询间隔 ms
  maxLoops: 30,                       // while 循环默认上限（防死循环）
  clickJitter: 2,                     // 点击坐标随机抖动 ±px，避免机械重复被风控
  clickHoldMs: 40
};

// ============================ 你的流水线 ============================
// 下面是一个「抢课 / 抢票」通用示例，模板文件名按实际改。
// 模板图：refresh.png(刷新按钮) sold_out.png(已售罄/无名额)
//         apply.png(立即报名) confirm.png(确认提交) success.png(提交成功)
var FLOW_NAME = "示例：抢课/抢票";

var FLOW = [
  { op: "log", msg: "等待页面就绪…" },

  // 等到「刷新」按钮出现再开始（最多等 15 秒，等不到就停）
  { op: "waitFor", image: "refresh.png", region: [0.0, 0.05, 1.0, 0.90],
    threshold: 0.85, timeout: 15000, onTimeout: "stop", note: "刷新按钮出现" },

  { op: "set", name: "n", value: 0 },

  // 主循环：只要还没看到「提交成功」就继续；最多 60 轮，每轮间隔 300ms
  {
    op: "while",
    cond: { not: { image: "success.png", region: [0.1, 0.25, 0.8, 0.5], threshold: 0.85 } },
    max: 60,
    interval: 300,
    countVar: "n",
    do: [
      { op: "log", msg: "— 第 {n} 轮 —" },

      // 分支 1：售罄 / 无名额 → 点刷新
      {
        op: "if",
        cond: { any: [
          { image: "sold_out.png", region: [0.1, 0.3, 0.8, 0.5], threshold: 0.82 },
          { color: "#9e9e9e", x: 0.5, y: 0.86, tol: 18 }   // 按钮变灰也当作不可点
        ] },
        note: "是否没名额",
        then: [
          { op: "log", msg: "没名额，刷新重试" },
          { op: "click", on: "refresh.png", region: [0.2, 0.05, 0.6, 0.45], after: 800 }
        ],
        else: [
          // 分支 2：能看到「立即报名」→ 点它，再处理确认弹窗
          {
            op: "if",
            cond: { image: "apply.png", region: [0.0, 0.55, 1.0, 0.45], threshold: 0.82 },
            note: "是否有『立即报名』",
            then: [
              { op: "click", on: "apply.png", region: [0.0, 0.55, 1.0, 0.45], after: 1000 },
              { op: "waitFor", image: "confirm.png", region: [0.1, 0.5, 0.8, 0.5],
                threshold: 0.82, timeout: 4000 },
              {
                op: "if",
                cond: { image: "confirm.png", region: [0.1, 0.5, 0.8, 0.5], threshold: 0.82 },
                then: [
                  { op: "click", on: "confirm.png", region: [0.1, 0.5, 0.8, 0.5], after: 1200 }
                ]
              }
            ],
            else: [
              { op: "log", msg: "没识别到可操作按钮，等 0.8 秒再看" },
              { op: "wait", ms: 800 }
            ]
          }
        ]
      },

      // 轮次兜底：超过 40 轮主动退出（while 的 max 之外再加一道保险）
      { op: "if", cond: { compare: ["n", ">=", 40] },
        then: [ { op: "log", msg: "达到 40 轮上限，停止" }, { op: "break" } ] }
    ]
  },

  { op: "log", msg: "流水线结束" }
];

// ============================ 引擎（一般不用改） ============================

var RT = null;        // 运行时适配器（AutoJs 或测试桩）
var STOP = false;     // 音量下键置位

function setRuntime(rt) { RT = rt; }
function requestStop() { STOP = true; }

function pad(n, len) { var s = "" + n; while (s.length < len) s = "0" + s; return s; }

function say(msg) {
  if (RT && RT.log) RT.log(msg);
  else if (typeof log === "function") log(msg);
}

function indent(depth) {
  var s = "";
  for (var i = 0; i < depth; i++) s += "  ";
  return s;
}

// 模板图缓存与匹配
function findTemplate(shot, spec, st) {
  var name = spec.image || spec.on;
  if (!name) throw new Error("缺少 image/on 字段");
  var tmpl = RT.loadImage(name);
  if (!tmpl) throw new Error("模板不存在: " + CFG.imgDir + name);
  var th = (spec.threshold != null) ? spec.threshold : CFG.defaultThreshold;
  var opts = { threshold: th };
  var region = regionPx(spec.region, st);
  if (region) opts.region = region;
  var p = RT.match(shot, tmpl, opts);
  if (!p) return null;
  return {
    x: p.x, y: p.y, w: p.w, h: p.h,
    cx: Math.round(p.x + p.w / 2), cy: Math.round(p.y + p.h / 2),
    image: name
  };
}

function regionPx(region, st) {
  if (!region) return null;
  if (region.length !== 4) throw new Error("region 需要 4 个归一化数值 [x, y, w, h]");
  var x = Math.round(region[0] * st.W);
  var y = Math.round(region[1] * st.H);
  var w = Math.round(region[2] * st.W);
  var h = Math.round(region[3] * st.H);
  if (x < 0) { w += x; x = 0; }
  if (y < 0) { h += y; y = 0; }
  if (x > st.W - 1) x = st.W - 1;
  if (y > st.H - 1) y = st.H - 1;
  if (x + w > st.W) w = st.W - x;
  if (y + h > st.H) h = st.H - y;
  if (w < 1) w = 1;
  if (h < 1) h = 1;
  return [x, y, w, h];
}

function parseColor(c) {
  var r, g, b, s;
  if (typeof c === "number") {
    return [(c >> 16) & 255, (c >> 8) & 255, c & 255];
  }
  s = ("" + c).replace("#", "");
  if (s.length === 8) s = s.substring(2);   // AARRGGBB → 去掉 alpha
  if (s.length !== 6) throw new Error("颜色格式错误: " + c);
  r = parseInt(s.substring(0, 2), 16);
  g = parseInt(s.substring(2, 4), 16);
  b = parseInt(s.substring(4, 6), 16);
  if (isNaN(r) || isNaN(g) || isNaN(b)) throw new Error("颜色格式错误: " + c);
  return [r, g, b];
}

function getShot(holder) {
  if (!holder.shot) holder.shot = RT.shot();
  return holder.shot;
}

/**
 * 条件求值。同一个 holder 内只截一次屏（多个子条件共用一张图）。
 * 支持的写法：
 *   {image:"a.png", region:[nx,ny,nw,nh], threshold:0.85}
 *   {color:"#ff8800", x:0.5, y:0.9, tol:20}
 *   {all:[cond,...]} / {any:[cond,...]} / {not:cond}
 *   {compare:["n", ">=", 3]}
 */
function evalCond(cond, st, holder) {
  if (!cond) return true;
  var i, shot, x, y, rgb, want, tol, d;
  if (cond.all) {
    for (i = 0; i < cond.all.length; i++) {
      if (!evalCond(cond.all[i], st, holder)) return false;
    }
    return true;
  }
  if (cond.any) {
    for (i = 0; i < cond.any.length; i++) {
      if (evalCond(cond.any[i], st, holder)) return true;
    }
    return false;
  }
  if (cond.not) return !evalCond(cond.not, st, holder);
  if (cond.compare) {
    var lv = Number(st.vars[cond.compare[0]]);
    var op = cond.compare[1];
    var rv = Number(cond.compare[2]);
    if (op === "==") return lv === rv;
    if (op === "!=") return lv !== rv;
    if (op === ">") return lv > rv;
    if (op === ">=") return lv >= rv;
    if (op === "<") return lv < rv;
    if (op === "<=") return lv <= rv;
    throw new Error("compare 运算符不支持: " + op);
  }
  if (cond.image) {
    shot = getShot(holder);
    return !!findTemplate(shot, cond, st);
  }
  if (cond.color) {
    shot = getShot(holder);
    x = Math.round((cond.x != null ? cond.x : 0.5) * st.W);
    y = Math.round((cond.y != null ? cond.y : 0.5) * st.H);
    rgb = RT.pixel(shot, x, y);
    want = parseColor(cond.color);
    tol = (cond.tol != null) ? cond.tol : 20;
    d = Math.max(Math.abs(rgb[0] - want[0]), Math.abs(rgb[1] - want[1]), Math.abs(rgb[2] - want[2]));
    return d <= tol;
  }
  throw new Error("无法识别的条件: " + JSON.stringify(cond));
}

function fmtMsg(msg, st) {
  return ("" + msg).replace(/\{(\w+)\}/g, function (m, k) {
    return (st.vars[k] != null) ? ("" + st.vars[k]) : m;
  });
}

function doClick(node, st, depth) {
  var x, y, m;
  if (node.on || node.image) {
    var holder = { shot: null };
    m = findTemplate(getShot(holder), node, st);
    if (!m) {
      say(indent(depth) + "✗ 未找到 " + (node.on || node.image) + "，本节点跳过");
      return false;
    }
    x = m.cx + (node.ox || 0);
    y = m.cy + (node.oy || 0);
  } else {
    x = Math.round(node.x * st.W);
    y = Math.round(node.y * st.H);
  }
  var j = CFG.clickJitter || 0;
  if (j > 0) {
    x += Math.round((Math.random() * 2 - 1) * j);
    y += Math.round((Math.random() * 2 - 1) * j);
  }
  if (x < 0) x = 0;
  if (y < 0) y = 0;
  if (x > st.W - 1) x = st.W - 1;
  if (y > st.H - 1) y = st.H - 1;
  RT.click(x, y);
  say(indent(depth) + "✓ 点击 (" + x + ", " + y + ")" + (node.note ? " — " + node.note : ""));
  if (node.after) RT.sleep(node.after);
  return true;
}

// 执行一条指令。返回 null 继续；"break" / "continue" / "stop" 交给上层处理
function execNode(node, st, depth) {
  if (!node || !node.op) throw new Error("节点缺少 op 字段: " + JSON.stringify(node));
  var note, holder, ok, timeout, poll, t0, max, count, i, sig, x1, y1, x2, y2;
  note = node.note ? " — " + node.note : "";

  switch (node.op) {
    case "log":
      say(indent(depth) + fmtMsg(node.msg || "", st));
      return null;

    case "wait":
      RT.sleep(node.ms != null ? node.ms : 500);
      return null;

    case "set":
      st.vars[node.name || node.var] = node.value;
      return null;

    case "inc":
      var k = node.name || node.var;
      st.vars[k] = (Number(st.vars[k]) || 0) + (node.by != null ? node.by : 1);
      return null;

    case "click":
      doClick(node, st, depth);
      return null;

    case "swipe":
      x1 = Math.round(node.x1 * st.W); y1 = Math.round(node.y1 * st.H);
      x2 = Math.round(node.x2 * st.W); y2 = Math.round(node.y2 * st.H);
      RT.swipe(x1, y1, x2, y2, node.dur || 300);
      say(indent(depth) + "✓ 滑动 (" + x1 + "," + y1 + ") → (" + x2 + "," + y2 + ")" + note);
      return null;

    case "back":
      RT.back();
      say(indent(depth) + "✓ 返回" + note);
      return null;

    case "shot":
      RT.saveShot(node.path || "/sdcard/clickflow/shot.png");
      say(indent(depth) + "✓ 截图已保存" + note);
      return null;

    case "waitFor": {
      timeout = (node.timeout != null) ? node.timeout : 10000;
      poll = node.poll || CFG.defaultPoll;
      t0 = RT.now();
      ok = false;
      while (!STOP) {
        holder = { shot: null };
        // 条件既可以写在 cond 里，也可以像 if 一样直接平铺 image/color/...
        if (evalCond(node.cond || node, st, holder)) { ok = true; break; }
        if (RT.now() - t0 >= timeout) break;
        RT.sleep(poll);
      }
      if (STOP) return "stop";
      say(indent(depth) + (ok ? "✓ waitFor 成立" : "✗ waitFor 超时(" + timeout + "ms)") + note);
      if (!ok && node.onTimeout === "stop") return "stop";
      return null;
    }

    case "if": {
      holder = { shot: null };
      var yes = evalCond(node.cond, st, holder);
      say(indent(depth) + "if → " + (yes ? "then" : "else") + note);
      return execSeq(yes ? node.then : node.else, st, depth + 1);
    }

    case "while": {
      max = (node.max != null) ? node.max : CFG.maxLoops;
      count = 0;
      while (!STOP) {
        if (count >= max) {
          say(indent(depth) + "while 达到上限 " + max + " 轮，自动跳出" + note);
          break;
        }
        holder = { shot: null };
        if (node.cond && !evalCond(node.cond, st, holder)) break;
        count++;
        if (node.countVar) st.vars[node.countVar] = count;
        sig = execSeq(node.do, st, depth + 1);
        if (sig === "break") break;
        if (sig === "stop") return "stop";
        if (node.interval) RT.sleep(node.interval);
      }
      if (STOP) return "stop";
      say(indent(depth) + "while 结束（执行 " + count + " 轮）" + note);
      return null;
    }

    case "repeat": {
      count = (node.times != null) ? node.times : 1;
      for (i = 0; i < count; i++) {
        if (STOP) return "stop";
        if (node.indexVar) st.vars[node.indexVar] = i + 1;
        sig = execSeq(node.do, st, depth + 1);
        if (sig === "break") break;
        if (sig === "stop") return "stop";
        if (node.interval) RT.sleep(node.interval);
      }
      say(indent(depth) + "repeat 结束" + note);
      return null;
    }

    case "break":
      return "break";

    case "continue":
      return "continue";

    case "stop":
      say(indent(depth) + "■ 停止" + (node.msg ? "：" + fmtMsg(node.msg, st) : "") + note);
      return "stop";

    default:
      throw new Error("未知指令 op=" + node.op);
  }
}

function execSeq(seq, st, depth) {
  if (!seq) return null;
  for (var i = 0; i < seq.length; i++) {
    if (STOP) return "stop";
    var sig = execNode(seq[i], st, depth);
    if (sig) return sig;
  }
  return null;
}

function runFlow(flow, name) {
  STOP = false;
  var sz = RT.screenSize();
  var st = {
    W: sz[0], H: sz[1],
    vars: {},
    start: RT.now()
  };
  say("▶ 开始: " + (name || "未命名流水线") + "  屏幕 " + st.W + "x" + st.H);
  var sig = null;
  var err = null;
  try {
    sig = execSeq(flow, st, 0);
  } catch (e) {
    err = e;
  }
  var cost = RT.now() - st.start;
  if (err) {
    say("✗ 运行出错: " + (err.message || err) + "  （耗时 " + cost + "ms）");
    if (typeof toast === "function") try { toast("流水线出错: " + (err.message || err)); } catch (e2) {}
    return "error";
  }
  if (STOP) {
    say("■ 已手动停止（耗时 " + cost + "ms）");
    return "stopped";
  }
  say("■ 流水线结束（耗时 " + cost + "ms）");
  return sig === "stop" ? "stopped" : "done";
}

// ============================ AutoJs 运行时接入 ============================
function createAutoRuntime() {
  var tmplCache = {};
  return {
    now: function () { return Date.now(); },
    sleep: function (ms) { sleep(ms); },
    screenSize: function () { return [device.width, device.height]; },
    shot: function () {
      if (typeof captureScreen === "function") return captureScreen();
      return images.captureScreen();
    },
    loadImage: function (name) {
      if (!tmplCache[name]) {
        var img = images.read(CFG.imgDir + name);
        if (!img) return null;
        tmplCache[name] = img;
      }
      return tmplCache[name];
    },
    match: function (shot, tmpl, opts) {
      var p = images.findImage(shot, tmpl, opts);
      if (!p) return null;
      var w = tmpl.getWidth ? tmpl.getWidth() : tmpl.width;
      var h = tmpl.getHeight ? tmpl.getHeight() : tmpl.height;
      return { x: p.x, y: p.y, w: w, h: h };
    },
    pixel: function (shot, x, y) {
      var c = images.pixel(shot, x, y);
      return [(c >> 16) & 255, (c >> 8) & 255, c & 255];
    },
    click: function (x, y) {
      if (typeof click === "function") click(x, y);
      else press(x, y, CFG.clickHoldMs);
    },
    swipe: function (x1, y1, x2, y2, dur) { swipe(x1, y1, x2, y2, dur); },
    back: function () { back(); },
    saveShot: function (path) { images.save(captureScreen(), path); },
    log: function (msg) {
      log(msg);
      if (CFG.logToFile) {
        try { files.append(CFG.logFile, msg + "\n"); } catch (e) {}
      }
    }
  };
}

function main() {
  auto.waitFor();

  // 音量下键 = 停止
  try {
    events.observeKey();
    events.setKeyInterceptionEnabled("volume_down", true);
    events.onKeyDown("volume_down", function () {
      requestStop();
      toast("ClickFlow: 收到停止指令");
    });
  } catch (e) {}

  try { files.ensureDir(CFG.imgDir); } catch (e) {}

  toast("ClickFlow 启动，正在请求截图权限…");
  try {
    requestScreenCapture();
  } catch (e) {
    toast("截图权限申请失败: " + e);
    exit();
  }
  sleep(500);

  RT = createAutoRuntime();
  say("==== " + new Date().toLocaleString() + " ====");
  runFlow(FLOW, FLOW_NAME);
  exit();
}

if (typeof __CLICKFLOW_TEST__ === "undefined") {
  main();
} else {
  module.exports = {
    CFG: CFG,
    FLOW: FLOW,
    FLOW_NAME: FLOW_NAME,
    setRuntime: setRuntime,
    requestStop: requestStop,
    runFlow: runFlow,
    createAutoRuntime: createAutoRuntime,
    parseColor: parseColor,
    evalCond: evalCond
  };
}
