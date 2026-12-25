/**
 * 本地模拟测试（PC 上 node tests/sim_test.js 运行，不部署到手机）。
 * 用假运行时验证流水线引擎：分支、嵌套循环、break/continue、waitFor 超时、
 * 找图点击、比色、变量比较、模板缺失跳过。
 */
global.__CLICKFLOW_TEST__ = true;
const cf = require("../clickflow.js");

function makeWorld() {
  return {
    t: 0,
    tem: {},          // 模板名 -> true 表示当前屏幕可见
    pixels: {},       // "x,y" -> [r,g,b]
    clicks: [],
    swipes: [],
    sleeps: [],
    backs: 0,
    logs: [],
    shots: 0
  };
}

function makeRuntime(world) {
  return {
    now: () => world.t,
    sleep: (ms) => { world.sleeps.push(ms); world.t += ms; },
    screenSize: () => [720, 1520],
    shot: () => { world.shots++; return { id: world.shots }; },
    loadImage: (name) => (name === "missing.png" ? null : { name, w: 100, h: 40 }),
    match: (shot, tmpl) => world.tem[tmpl.name] ? { x: 200, y: 1000, w: tmpl.w, h: tmpl.h } : null,
    pixel: (shot, x, y) => world.pixels[x + "," + y] || [0, 0, 0],
    click: (x, y) => world.clicks.push([x, y]),
    swipe: (a, b, c, d, dur) => world.swipes.push([a, b, c, d, dur]),
    back: () => world.backs++,
    saveShot: () => {},
    log: (m) => world.logs.push(m)
  };
}

let failed = 0;
function ok(cond, name) {
  if (cond) console.log("  PASS " + name);
  else { failed++; console.log("  FAIL " + name); }
}
function approx(a, b, d) { return Math.abs(a - b) <= d; }
function resetCfg() { cf.CFG.clickJitter = 0; cf.CFG.logToFile = false; }

// ---------- 1. if / then / else + 模板点击（带偏移） ----------
{
  cf.CFG.clickJitter = 0;
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  w.tem["a.png"] = true;
  const flow = [
    { op: "if", cond: { image: "a.png", region: [0.1, 0.2, 0.5, 0.5], threshold: 0.8 },
      then: [{ op: "click", on: "a.png", ox: 5, oy: -5 }],
      else: [{ op: "click", x: 0.5, y: 0.5 }] }
  ];
  const r = cf.runFlow(flow, "t1");
  ok(r === "done", "1 if 流程完成");
  ok(w.clicks.length === 1 && w.clicks[0][0] === 255 && w.clicks[0][1] === 1015, "1 then 分支点击模板中心+偏移 (" + w.clicks[0] + ")");
  ok(w.shots >= 1, "1 使用截图匹配");
  console.log("  clicks:", JSON.stringify(w.clicks));
}

// ---------- 2. else 分支 + 模板缺失跳过 ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  const flow = [
    { op: "if", cond: { image: "a.png" },
      then: [{ op: "click", on: "a.png" }],
      else: [{ op: "click", x: 0.25, y: 0.5 }, { op: "click", on: "a.png" }] }
  ];
  cf.runFlow(flow, "t2");
  ok(w.clicks.length === 1 && approx(w.clicks[0][0], 180, 0) && approx(w.clicks[0][1], 760, 0), "2 else 分支按比例坐标点击");
  ok(/未找到 a\.png/.test(w.logs.join("\n")), "2 模板缺失时跳过并记录");
}

// ---------- 3. 嵌套 while + repeat + break + continue + countVar ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  // 外层循环最多 10 轮，第 3 轮 break；内层 repeat 5 次，第 2 次遇到 a.png 可见就 continue，第 4 次 break
  const flow = [
    { op: "set", name: "outer", value: 0 },
    { op: "while", cond: { compare: ["outer", "<", 10] }, max: 10, countVar: "outer", do: [
        { op: "repeat", times: 5, indexVar: "i", do: [
            { op: "log", msg: "o{outer} i{i}" },
            { op: "if", cond: { compare: ["i", "==", 2] }, then: [{ op: "continue" }], else: [] },
            { op: "if", cond: { compare: ["i", "==", 4] }, then: [{ op: "break" }], else: [] },
            { op: "inc", name: "inner" }
        ] },
        { op: "if", cond: { compare: ["outer", "==", 3] }, then: [{ op: "break" }], else: [] }
    ] }
  ];
  cf.runFlow(flow, "t3");
  const inner = w.logs.filter(l => /^\s*o\d i\d$/.test(l)).length;
  // 每轮 i=1..4 共 4 条日志，outer 跑 3 轮 => 12
  ok(inner === 12, "3 嵌套循环日志条数 = 12 (实际 " + inner + ")");
  ok(w.logs.some(l => /^\s*o3 i4$/.test(l)), "3 外层到第 3 轮");
  ok(!w.logs.some(l => /^\s*o4 /.test(l)), "3 外层 break 生效，未进入第 4 轮");
  ok(w.logs.some(l => /while 结束（执行 3 轮）/.test(l)), "3 while 计数为 3");
}

// ---------- 4. while 达到 max 自动跳出（防死循环） ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  const flow = [{ op: "set", name: "go", value: 1 },
    { op: "while", cond: { compare: ["go", "==", 1] }, max: 4, do: [{ op: "inc", name: "n" }] }];
  cf.runFlow(flow, "t4");
  ok(w.logs.some(l => /达到上限 4 轮/.test(l)), "4 while max 上限生效");
}

// ---------- 5. waitFor：先不满足后满足 ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  // 第 3 次截图时 b.png 才出现
  let calls = 0;
  const rt = makeRuntime(w);
  const realShot = rt.shot;
  rt.shot = () => { calls++; const s = realShot(); if (calls >= 3) w.tem["b.png"] = true; return s; };
  cf.setRuntime(rt);
  const flow = [{ op: "waitFor", image: "b.png", timeout: 5000, poll: 200, onTimeout: "stop" }, { op: "click", x: 0.5, y: 0.5 }];
  const r = cf.runFlow(flow, "t5");
  ok(r === "done" && w.clicks.length === 1, "5 waitFor 等到后继续执行");
  ok(calls === 3, "5 waitFor 轮询到第 3 次截图才成立 (实际 " + calls + ")");
  ok(w.logs.some(l => /waitFor 成立/.test(l)), "5 记录 waitFor 成立");
}

// ---------- 6. waitFor 超时 + onTimeout:stop ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  const flow = [{ op: "waitFor", image: "never.png", timeout: 1000, poll: 250, onTimeout: "stop" }, { op: "click", x: 0.5, y: 0.5 }];
  const r = cf.runFlow(flow, "t6");
  ok(r === "stopped", "6 超时 onTimeout:stop 终止");
  ok(w.clicks.length === 0, "6 超时后不点击");
  ok(w.t >= 1000, "6 轮询到超时 (t=" + w.t + ")");
}

// ---------- 7. 像素比色 + all/any/not ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  w.pixels["360,1368"] = [255, 136, 0];      // #ff8800
  w.pixels["360,1444"] = [158, 158, 158];    // #9e9e9e
  w.tem["a.png"] = true;
  const conds = [
    [{ color: "#ff8800", x: 0.5, y: 0.9, tol: 10 }, true],
    [{ color: "#ff8801", x: 0.5, y: 0.9, tol: 10 }, true],
    [{ color: "#00ff00", x: 0.5, y: 0.9, tol: 10 }, false],
    [{ all: [{ color: "#ff8800", x: 0.5, y: 0.9 }, { color: "#9e9e9e", x: 0.5, y: 0.95 }] }, true],
    [{ any: [{ color: "#000000", x: 0.5, y: 0.9 }, { image: "a.png" }] }, true],
    [{ not: { color: "#ff8800", x: 0.5, y: 0.9 } }, false],
    [{ not: { image: "nope.png" } }, true],
    [{ color: "#9e9e9e", x: 0.5, y: 0.95, tol: 2 }, true]
  ];
  for (const [c, expect] of conds) {
    const got = cf.evalCond(c, { W: 720, H: 1520, vars: {} }, { shot: null });
    ok(got === expect, "7 条件 " + JSON.stringify(c) + " => " + got);
  }
  ok(cf.parseColor("#ff8800").join() === "255,136,0", "7 parseColor #rrggbb");
  ok(cf.parseColor("#80ff8800").join() === "255,136,0", "7 parseColor #aarrggbb");
}

// ---------- 8. click on 模板缺失、swipe、back、shot、stop ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  const flow = [
    { op: "click", x: 0.5, y: 0.5 },
    { op: "swipe", x1: 0.5, y1: 0.8, x2: 0.5, y2: 0.2, dur: 300 },
    { op: "back" },
    { op: "shot" }
  ];
  const r = cf.runFlow(flow, "t8");
  ok(r === "done" && w.clicks.length === 1 && w.swipes.length === 1 && w.backs === 1, "8 swipe/back/shot 正常");
  ok(approx(w.clicks[0][0], 360, 0) && approx(w.clicks[0][1], 760, 0), "8 比例点击坐标正确");

  // 模板文件缺失属于配置错误，要大声报错并终止
  const w2 = makeWorld(); cf.setRuntime(makeRuntime(w2));
  const r2 = cf.runFlow([{ op: "click", on: "missing.png" }, { op: "click", x: 0.5, y: 0.5 }], "t8b");
  ok(r2 === "error" && /模板不存在/.test(w2.logs.join("\n")) && w2.clicks.length === 0, "8 模板缺失时中止并报错");
}

// ---------- 9. 完整示例流水线（FLOW）在模拟世界里跑通 ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  w.tem["refresh.png"] = true;    // 刷新按钮在
  const rt = cf.createAutoRuntime ? null : null;
  const r = cf.runFlow(cf.FLOW, "demo");
  ok(r === "done", "9 示例 FLOW 能跑完 (结果 " + r + ")");
  console.log("  demo logs 摘要:", w.logs.length, "条；前 8 条:");
  w.logs.slice(0, 8).forEach(l => console.log("    " + l));
}

// ---------- 10. 错误：未知 op / 缺 op ----------
{
  resetCfg();
  const w = makeWorld(); cf.setRuntime(makeRuntime(w));
  const r = cf.runFlow([{ op: "hack" }], "t10");
  ok(r === "error" && /未知指令/.test(w.logs.join("\n")), "10 未知指令报错");
}

console.log(failed === 0 ? "\nALL PASS" : "\n" + failed + " FAILED");
process.exit(failed === 0 ? 0 : 1);
