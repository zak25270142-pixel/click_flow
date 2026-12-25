/**
 * tests/make_fixture.js —— 生成一套演示用「假截图 + 假模板」，用来试跑 sim/sim.js
 * 运行：node tests/make_fixture.js
 * 产物：sim/shot.png、sim/img/*.png
 */
"use strict";
const fs = require("fs");
const path = require("path");
const { writePNG } = require("../sim/png.js");

const W = 720, H = 1520;
const rgba = new Uint8Array(W * H * 4);

function hex(c) { return [parseInt(c.slice(1, 3), 16), parseInt(c.slice(3, 5), 16), parseInt(c.slice(5, 7), 16)]; }
function put(x, y, col) {
  if (x < 0 || y < 0 || x >= W || y >= H) return;
  const i = (y * W + x) * 4;
  rgba[i] = col[0]; rgba[i + 1] = col[1]; rgba[i + 2] = col[2]; rgba[i + 3] = 255;
}
function rect(x, y, w, h, col) {
  for (let yy = y; yy < y + h; yy++) for (let xx = x; xx < x + w; xx++) put(xx, yy, col);
}
// 假文字：一串宽度不一的竖条
function bars(x, y, w, h, col, seed, n) {
  let cx = x;
  for (let i = 0; i < n && cx < x + w; i++) {
    const bw = 5 + ((seed * 7 + i * 13) % 9);
    rect(cx, y, bw, h, col);
    cx += bw + 6;
  }
}
function makeBtn(x, y, w, h, bg, fg, seed) {
  rect(x, y, w, h, bg);
  rect(x, y, w, 3, [255, 255, 255]);         // 顶部高光
  bars(x + 24, y + h / 2 - 9, w - 48, 18, fg, seed, 6);
}

// 背景
rect(0, 0, W, H, hex("#f4f4f4"));
// 状态栏 + 标题
rect(0, 0, W, 56, hex("#ffffff"));
bars(24, 20, 120, 14, hex("#333333"), 3, 4);
rect(0, 120, W, 70, hex("#ffffff"));
rect(300, 140, 120, 26, hex("#222222"));
// 卡片列表
rect(50, 330, 620, 640, hex("#ffffff"));
for (let i = 0; i < 8; i++) {
  bars(80, 380 + i * 70, 420, 16, hex("#555555"), i + 1, 9);
  rect(540, 372 + i * 70, 90, 30, hex("#e8e8e8"));
}
// 刷新按钮
makeBtn(250, 180, 220, 84, hex("#2b6cff"), hex("#ffffff"), 2);
// 立即报名按钮
makeBtn(160, 1100, 400, 110, hex("#ff6a00"), hex("#ffffff"), 5);

fs.mkdirSync(path.join(__dirname, "../sim/img"), { recursive: true });
writePNG(path.join(__dirname, "../sim/shot.png"), W, H, rgba);

// 从截图里裁模板（模拟 probe.js 的裁剪效果）
function crop(src, sx, sy, sw, sh) {
  const out = new Uint8Array(sw * sh * 4);
  for (let y = 0; y < sh; y++) {
    const s = ((sy + y) * W + sx) * 4;
    out.set(src.subarray(s, s + sw * 4), y * sw * 4);
  }
  return { w: sw, h: sh, data: out };
}
const a = crop(rgba, 244, 174, 232, 96);
writePNG(path.join(__dirname, "../sim/img/refresh.png"), a.w, a.h, a.data);
const b = crop(rgba, 154, 1094, 412, 122);
writePNG(path.join(__dirname, "../sim/img/apply.png"), b.w, b.h, b.data);

// 屏幕上不存在的模板（灰度已售罄 / 确认弹窗 / 成功页），用独立图案生成
function pattern(w, h, bg, fg, seed) {
  const out = new Uint8Array(w * h * 4);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const i = (y * w + x) * 4;
    out[i] = bg[0]; out[i + 1] = bg[1]; out[i + 2] = bg[2]; out[i + 3] = 255;
  }
  const bw = 14;
  for (let i = 0; i < w / bw; i++) {
    const bar = ((seed * 31 + i * 17) % 3 === 0) ? 10 : 4;
    for (let y = 16 + (i % 3) * 3; y < h - 16; y++) {
      for (let x = 12 + i * bw; x < 12 + i * bw + bar && x < w - 8; x++) {
        const j = (y * w + x) * 4;
        out[j] = fg[0]; out[j + 1] = fg[1]; out[j + 2] = fg[2];
      }
    }
  }
  return out;
}
writePNG(path.join(__dirname, "../sim/img/sold_out.png"), 220, 72, pattern(220, 72, hex("#9e9e9e"), hex("#555555"), 4));
writePNG(path.join(__dirname, "../sim/img/confirm.png"), 300, 84, pattern(300, 84, hex("#1e88e5"), hex("#ffffff"), 7));
writePNG(path.join(__dirname, "../sim/img/success.png"), 260, 88, pattern(260, 88, hex("#43a047"), hex("#ffffff"), 9));

console.log("已生成 sim/shot.png 与 sim/img/{refresh,apply,sold_out,confirm,success}.png");
