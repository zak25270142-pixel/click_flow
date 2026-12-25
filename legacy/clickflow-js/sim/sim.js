/**
 * sim/sim.js —— 用一张真实截图在 PC 上「验收」你的 clickflow 流水线
 *
 * 用法：
 *   node sim/sim.js                                  # 默认读 sim/shot.png + sim/img/ + clickflow.js 的 FLOW
 *   node sim/sim.js --shot 路径 --img 模板目录 --out 标注图输出路径
 *
 * 做的事：
 *   1. 用 Node 解码截图 PNG 和模板 PNG
 *   2. 用零均值归一化互相关 (NCC) 复刻 findImage 的相似度（0~1，可直接和 threshold 对比）
 *   3. 用同一份 clickflow.js 引擎 + 同一份 FLOW 跑一遍，sleep/等待走虚拟时钟（不真等）
 *   4. 输出：匹配报告（每张模板的最佳相似度、是否过阈值、命中位置）+ 点击列表
 *      + 标注图 sim/out/annotated.png（绿框=匹配通过，橙框=未过阈值的最佳候选，红十字=点击点）
 *
 * 注意：这是「逻辑 + 素材」验收，不是真机验收。真机 API 行为仍需在 OPPO A5 上确认。
 */
"use strict";
const fs = require("fs");
const path = require("path");
const { decodePNG, writePNG } = require("./png.js");

const ROOT = path.resolve(__dirname, "..");

function parseArgs(argv) {
  const out = {
    shot: path.join(__dirname, "shot.png"),
    img: path.join(__dirname, "img"),
    out: path.join(__dirname, "out", "annotated.png")
  };
  for (let i = 2; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--shot") out.shot = path.resolve(argv[++i]);
    else if (a === "--img") out.img = path.resolve(argv[++i]);
    else if (a === "--out") out.out = path.resolve(argv[++i]);
    else if (a === "--log-full") out.logFull = true;
  }
  return out;
}

// ============================ 图像基础 ============================
function toGrayFloat(img) {
  const { width: w, height: h, data } = img;
  const g = new Float64Array(w * h);
  for (let i = 0, p = 0; i < w * h; i++, p += 4) {
    g[i] = (data[p] * 77 + data[p + 1] * 150 + data[p + 2] * 29) / 256;
  }
  return g;
}

function cropGray(gray, W, rx, ry, rw, rh) {
  const out = new Float64Array(rw * rh);
  for (let y = 0; y < rh; y++) {
    const src = (ry + y) * W + rx;
    out.set(gray.subarray(src, src + rw), y * rw);
  }
  return out;
}

/** 盒式降采样：对区域 crop (rx,ry,rw,rh) 以整数因子 f 求平均 */
function downsampleCrop(gray, W, rx, ry, rw, rh, f) {
  const w = Math.floor(rw / f), h = Math.floor(rh / f);
  const out = new Float64Array(w * h);
  const area = f * f;
  for (let y = 0; y < h; y++) {
    const y0 = ry + y * f;
    for (let x = 0; x < w; x++) {
      const x0 = rx + x * f;
      let s = 0;
      for (let dy = 0; dy < f; dy++) {
        const row = (y0 + dy) * W + x0;
        for (let dx = 0; dx < f; dx++) s += gray[row + dx];
      }
      out[y * w + x] = s / area;
    }
  }
  return { w, h, g: out };
}

function downsampleArr(arr, w, h, f) {
  const nw = Math.floor(w / f), nh = Math.floor(h / f);
  const out = new Float64Array(nw * nh);
  const area = f * f;
  for (let y = 0; y < nh; y++) {
    for (let x = 0; x < nw; x++) {
      let s = 0;
      for (let dy = 0; dy < f; dy++) {
        const row = (y * f + dy) * w + x * f;
        for (let dx = 0; dx < f; dx++) s += arr[row + dx];
      }
      out[y * nw + x] = s / area;
    }
  }
  return { w: nw, h: nh, g: out };
}

/**
 * 在 flat 灰度图 (img: 大小 iw*ih) 里找 tpl (tw*th)，返回最佳左上角 {x,y,score}
 * score ∈ [0,1]：零均值归一化互相关；模板近似纯色时退化为 1 - 平均绝对差/255
 */
function nccSearch(img, iw, ih, tpl, tw, th) {
  if (iw < tw || ih < th) return { x: -1, y: -1, score: 0 };
  const n = tw * th;
  let sumT = 0;
  for (let i = 0; i < n; i++) sumT += tpl[i];
  const meanT = sumT / n;
  let varT = 0;
  const tz = new Float64Array(n);
  for (let i = 0; i < n; i++) { tz[i] = tpl[i] - meanT; varT += tz[i] * tz[i]; }
  const zeroVar = varT / n < 1e-3;

  // 积分图：sum 与 sum of squares
  const w1 = iw + 1;
  const S = new Float64Array(w1 * (ih + 1));
  const Q = new Float64Array(w1 * (ih + 1));
  for (let y = 0; y < ih; y++) {
    let rs = 0, rq = 0;
    const rowBase = y * iw;
    const prevBase = y * w1;
    const curBase = (y + 1) * w1;
    for (let x = 0; x < iw; x++) {
      const v = img[rowBase + x];
      rs += v; rq += v * v;
      S[curBase + x + 1] = S[prevBase + x + 1] + rs;
      Q[curBase + x + 1] = Q[prevBase + x + 1] + rq;
    }
  }
  function rect(arr, x, y, w, h) {
    return arr[(y + h) * w1 + (x + w)] - arr[y * w1 + (x + w)] - arr[(y + h) * w1 + x] + arr[y * w1 + x];
  }

  let best = -Infinity, bx = -1, by = -1;
  const maxX = iw - tw, maxY = ih - th;
  for (let y = 0; y <= maxY; y++) {
    for (let x = 0; x <= maxX; x++) {
      let score;
      if (zeroVar) {
        let sad = 0;
        for (let ty = 0; ty < th; ty++) {
          const io = (y + ty) * iw + x;
          const to = ty * tw;
          for (let tx = 0; tx < tw; tx++) {
            const d = img[io + tx] - tpl[to + tx];
            sad += d < 0 ? -d : d;
          }
        }
        score = 1 - sad / (n * 255);
      } else {
        const s = rect(S, x, y, tw, th);
        const q = rect(Q, x, y, tw, th);
        const varI = q - (s * s) / n;
        if (varI < 1e-3 * n) continue; // 窗口是纯色，和纹理模板不匹配
        let cross = 0;
        for (let ty = 0; ty < th; ty++) {
          const io = (y + ty) * iw + x;
          const to = ty * tw;
          for (let tx = 0; tx < tw; tx++) cross += tz[to + tx] * img[io + tx];
        }
        score = cross / Math.sqrt(varT * varI);
        if (score < 0) score = 0;
        if (score > 1) score = 1;
      }
      if (score > best) { best = score; bx = x; by = y; }
    }
  }
  return { x: bx, y: by, score: best === -Infinity ? 0 : best };
}

// ============================ 匹配引擎 ============================
function createEngine(shotImg) {
  const W = shotImg.width, H = shotImg.height;
  const gray = toGrayFloat(shotImg);
  const tplCache = {};

  function loadTemplate(file) {
    if (!tplCache[file]) {
      const im = decodePNG(file);
      tplCache[file] = { w: im.width, h: im.height, gray: toGrayFloat(im) };
    }
    return tplCache[file];
  }

  /** region: [x,y,w,h] px 或 null；返回 {x,y,w,h,score}（x,y 为左上角） */
  function search(tmpl, region) {
    const tw = tmpl.w, th = tmpl.h;
    let rx = 0, ry = 0, rw = W, rh = H;
    if (region) {
      rx = Math.max(0, Math.min(W - 1, Math.round(region[0])));
      ry = Math.max(0, Math.min(H - 1, Math.round(region[1])));
      rw = Math.min(W - rx, Math.max(1, Math.round(region[2])));
      rh = Math.min(H - ry, Math.max(1, Math.round(region[3])));
    }
    if (rw < tw || rh < th) return { x: -1, y: -1, w: tw, h: th, score: 0 };

    const area = rw * rh;
    let f = area > 400000 ? 3 : (area > 80000 ? 2 : 1);
    while (f > 1 && (tw < 8 * f || th < 8 * f)) f--;

    if (f === 1) {
      const arr = cropGray(gray, W, rx, ry, rw, rh);
      const r = nccSearch(arr, rw, rh, tmpl.gray, tw, th);
      return r.x < 0 ? { x: -1, y: -1, w: tw, h: th, score: 0 }
        : { x: rx + r.x, y: ry + r.y, w: tw, h: th, score: r.score };
    }

    // 粗搜（降采样）
    const crop = downsampleCrop(gray, W, rx, ry, rw, rh, f);
    const ts = downsampleArr(tmpl.gray, tw, th, f);
    const rc = nccSearch(crop.g, crop.w, crop.h, ts.g, ts.w, ts.h);
    if (rc.x < 0) return { x: -1, y: -1, w: tw, h: th, score: 0 };

    // 细搜（全分辨率，在粗搜候选附近 ±f）
    const gx = rx + rc.x * f, gy = ry + rc.y * f;
    const margin = f + 1;
    let fx = Math.max(rx, gx - margin), fy = Math.max(ry, gy - margin);
    let fw = Math.min(rx + rw, gx + margin + tw) - fx;
    let fh = Math.min(ry + rh, gy + margin + th) - fy;
    let best = { x: gx, y: gy, score: rc.score };
    if (fw >= tw && fh >= th) {
      const fine = cropGray(gray, W, fx, fy, fw, fh);
      const rf = nccSearch(fine, fw, fh, tmpl.gray, tw, th);
      if (rf.x >= 0 && rf.score >= rc.score) best = { x: fx + rf.x, y: fy + rf.y, score: rf.score };
    }
    return { x: best.x, y: best.y, w: tw, h: th, score: best.score };
  }

  return { W, H, gray, loadTemplate, search };
}

// ============================ 标注绘制 ============================
function drawRect(rgba, W, H, x, y, w, h, c, t) {
  t = t || 2;
  const put = (px, py) => {
    for (let dy = 0; dy < t; dy++) for (let dx = 0; dx < t; dx++) {
      const X = px + dx, Y = py + dy;
      if (X < 0 || Y < 0 || X >= W || Y >= H) continue;
      const i = (Y * W + X) * 4;
      rgba[i] = c[0]; rgba[i + 1] = c[1]; rgba[i + 2] = c[2]; rgba[i + 3] = 255;
    }
  };
  for (let dx = 0; dx < w; dx++) { put(x + dx, y); put(x + dx, y + h - 1); }
  for (let dy = 0; dy < h; dy++) { put(x, y + dy); put(x + w - 1, y + dy); }
}

function drawCross(rgba, W, H, cx, cy, c) {
  const put = (x, y) => {
    if (x < 0 || y < 0 || x >= W || y >= H) return;
    const i = (y * W + x) * 4;
    rgba[i] = c[0]; rgba[i + 1] = c[1]; rgba[i + 2] = c[2]; rgba[i + 3] = 255;
  };
  for (let r = -12; r <= 12; r++) { put(cx + r, cy); put(cx, cy + r); }
  for (let a = 0; a < 360; a += 6) {
    const x = Math.round(cx + 15 * Math.cos(a * Math.PI / 180));
    const y = Math.round(cy + 15 * Math.sin(a * Math.PI / 180));
    put(x, y);
  }
}

function printLogs(logs, max) {
  max = max || 70;
  if (logs.length <= max) { logs.forEach(l => console.log(l)); return; }
  const head = Math.floor(max * 0.65), tail = max - head - 1;
  logs.slice(0, head).forEach(l => console.log(l));
  console.log("  … 省略 " + (logs.length - head - tail) + " 行（用 --log-full 看全部）…");
  logs.slice(logs.length - tail).forEach(l => console.log(l));
}

// ============================ 主流程 ============================
function main() {
  const args = parseArgs(process.argv);
  if (!fs.existsSync(args.shot)) {
    console.error("找不到截图: " + args.shot + "\n请先把手机截图放到该路径，或用 --shot 指定。");
    process.exit(2);
  }
  global.__CLICKFLOW_TEST__ = true;
  const cf = require(path.join(ROOT, "clickflow.js"));
  cf.CFG.imgDir = args.img.endsWith(path.sep) ? args.img : args.img + path.sep;
  cf.CFG.logToFile = false;
  cf.CFG.clickJitter = 0;      // 验收要可复现，不抖动；真机仍会抖动

  const shotImg = decodePNG(args.shot);
  const engine = createEngine(shotImg);
  const state = { logs: [], clicks: [], swipes: [], backs: 0, t: 0, shots: 0, sway: 0 };
  const matchCache = new Map();
  const report = [];
  const templates = {};

  const rt = {
    now: () => state.t,
    sleep: (ms) => { state.t += ms; },
    screenSize: () => [engine.W, engine.H],
    shot: () => { state.shots++; return { id: 1 }; },
    loadImage: (name) => {
      if (!templates[name]) {
        const p = path.join(args.img, name);
        if (!fs.existsSync(p)) {
          if (!state.warned) state.warned = {};
          if (!state.warned[name]) {
            state.warned[name] = true;
            console.log("  ⚠ 模板文件不存在: " + p);
          }
          return null;
        }
        templates[name] = engine.loadTemplate(p);
        templates[name].name = name;
      }
      return templates[name];
    },
    match: (shot, tmpl, opts) => {
      const region = opts.region || null;
      const key = tmpl.name + "|" + (region ? region.map(Math.round).join(",") : "full") + "|" + opts.threshold;
      let res = matchCache.get(key);
      if (!res) {
        res = engine.search(tmpl, region);
        matchCache.set(key, res);
        report.push({
          image: tmpl.name,
          region: region ? "[" + region.map(Math.round).join(",") + "]" : "全屏",
          threshold: opts.threshold,
          score: res.score,
          pass: res.score >= opts.threshold,
          x: res.x, y: res.y, w: tmpl.w, h: tmpl.h
        });
      }
      if (res.x < 0 || res.score < opts.threshold) return null;
      return { x: res.x, y: res.y, w: tmpl.w, h: tmpl.h };
    },
    pixel: (shot, x, y) => {
      if (x < 0 || y < 0 || x >= engine.W || y >= engine.H) return [0, 0, 0];
      const i = (y * engine.W + x) * 4;
      return [shotImg.data[i], shotImg.data[i + 1], shotImg.data[i + 2]];
    },
    click: (x, y) => { state.clicks.push([x, y]); },
    swipe: (a, b, c, d, dur) => { state.swipes.push([a, b, c, d, dur]); },
    back: () => { state.backs++; },
    saveShot: (p) => { try { writePNG(p, engine.W, engine.H, shotImg.data); } catch (e) {} },
    log: (m) => { state.logs.push(m); }
  };
  cf.setRuntime(rt);

  console.log("════════ ClickFlow PC 模拟验收 ════════");
  console.log("截图   : " + args.shot + "  (" + engine.W + "x" + engine.H + ")");
  console.log("模板目录: " + args.img);
  console.log("流水线 : " + (cf.FLOW_NAME || "未命名"));

  const t0 = Date.now();
  const result = cf.runFlow(cf.FLOW, cf.FLOW_NAME || "");
  const realMs = Date.now() - t0;

  console.log("\n── 运行日志（虚拟时钟）──");
  printLogs(state.logs, args.logFull ? 100000 : 70);

  // 匹配报告
  console.log("\n── 模板匹配报告（NCC，阈值同 findImage）──");
  if (report.length === 0) console.log("  (没有触发任何找图)");
  report.forEach(r => {
    const sc = r.score.toFixed(4);
    const pos = r.x >= 0 ? "命中左上角 (" + r.x + "," + r.y + ")" : "未找到";
    console.log("  " + (r.pass ? "✔" : "✘") + " " + r.image +
      "  区域 " + r.region + "  阈值 " + r.threshold +
      "  最佳 " + sc + "  " + pos);
  });

  // 点击列表（去重后按顺序）
  console.log("\n── 点击（去重后）──");
  if (state.clicks.length === 0) console.log("  (没有点击)");
  const seen = new Set();
  state.clicks.forEach(c => {
    const k = c[0] + "," + c[1];
    if (seen.has(k)) return;
    seen.add(k);
    console.log("  ✚ (" + c[0] + ", " + c[1] + ")");
  });
  console.log("  （共 " + state.clicks.length + " 次点击，" + state.swipes.length + " 次滑动，" + state.shots + " 次截图）");

  // 标注图
  const annotated = new Uint8Array(shotImg.data);
  report.forEach(r => {
    if (r.x < 0) return;
    drawRect(annotated, engine.W, engine.H, r.x, r.y, r.w, r.h, r.pass ? [0, 180, 0] : [255, 140, 0], 2);
  });
  seen.forEach(k => {
    const p = k.split(",");
    drawCross(annotated, engine.W, engine.H, Number(p[0]), Number(p[1]), [230, 0, 0]);
  });
  fs.mkdirSync(path.dirname(args.out), { recursive: true });
  writePNG(args.out, engine.W, engine.H, annotated);

  console.log("\n── 结论 ──");
  console.log("  流水线结果: " + result + "   （引擎逻辑耗时 " + realMs + "ms，虚拟时长 " + state.t + "ms）");
  console.log("  标注图   : " + args.out + "   （绿框=匹配通过，橙框=未过阈值的最佳候选，红十字=点击点）");
  const failedMatch = report.filter(r => !r.pass);
  if (failedMatch.length > 0) {
    console.log("  提示: 有 " + failedMatch.length + " 处找图未过阈值——看橙框位置是否命中、最佳分是多少；");
    console.log("        差一点点就调低 threshold 或重裁更干净的模板；完全没框=模板和截图对不上。");
  }
  if (result === "error") process.exitCode = 1;
}

main();
