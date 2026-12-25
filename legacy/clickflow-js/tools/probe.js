/**
 * probe.js —— ClickFlow 探针工具（AutoJs6 / AutoX.js）
 * 用途：
 *   1) 截取整屏，存到 /sdcard/clickflow/shot.png，用来量像素坐标
 *   2) 裁剪模板小图，存到 /sdcard/clickflow/img/<名字>.png，并给出可直接粘贴的 region
 *   3) 取某个像素的颜色值，用于 color 条件
 *
 * 用法：运行脚本 → 选菜单 → 输入参数 → 5 秒内切到目标界面（等它自己截图）
 */
auto.waitFor();
requestScreenCapture();
sleep(500);

var IMG_DIR = "/sdcard/clickflow/img/";
var SHOT_DIR = "/sdcard/clickflow/";
files.ensureDir(IMG_DIR);

var W = device.width, H = device.height;

function countdownAndShoot() {
  toast("5 秒后截图，请现在切到目标界面");
  sleep(5000);
  return captureScreen();
}

function splitNums(str) {
  var out = [];
  if (!str) return out;
  var parts = ("" + str).replace(/，/g, ",").split(",");
  for (var i = 0; i < parts.length; i++) {
    var s = parts[i].replace(/^\s+|\s+$/g, "");
    if (s.length === 0) continue;
    var n = Number(s);
    if (isNaN(n)) return null;
    out.push(n);
  }
  return out;
}

function hex2(n) {
  var s = n.toString(16);
  return s.length < 2 ? "0" + s : s;
}

var choice = dialogs.select("ClickFlow 探针（屏幕 " + W + "x" + H + "）", [
  "1. 截整屏 → /sdcard/clickflow/shot.png（用来量坐标）",
  "2. 裁剪模板小图 → img/<名字>.png",
  "3. 取某点颜色"
]);
if (choice < 0) exit();

if (choice === 0) {
  var shot = countdownAndShoot();
  images.save(shot, SHOT_DIR + "shot.png");
  dialogs.alert("完成", "已保存 /sdcard/clickflow/shot.png\n屏幕分辨率 " + W + "x" + H +
    "\n\n在相册/图片编辑器里看像素坐标，再除以 " + W + " 和 " + H + " 就得到归一化坐标。");
} else if (choice === 1) {
  var name = dialogs.rawInput("模板文件名（如 refresh.png）", "refresh.png");
  if (!name) exit();
  name = ("" + name).replace(/^\s+|\s+$/g, "");
  if (!/\.png$/i.test(name)) name += ".png";

  var rectStr = dialogs.rawInput("裁剪区域（像素 x1,y1,x2,y2）", "");
  var rect = splitNums(rectStr);
  if (!rect || rect.length !== 4) {
    dialogs.alert("参数错误", "需要 4 个数字，例如：300,1200,420,1280");
    exit();
  }
  var x1 = Math.round(rect[0]), y1 = Math.round(rect[1]);
  var x2 = Math.round(rect[2]), y2 = Math.round(rect[3]);
  if (x2 <= x1 || y2 <= y1) { dialogs.alert("参数错误", "要求 x2>x1 且 y2>y1"); exit(); }
  if (x1 < 0 || y1 < 0 || x2 > W || y2 > H) { dialogs.alert("参数错误", "超出屏幕范围 " + W + "x" + H); exit(); }

  var shot2 = countdownAndShoot();
  var clip = images.clip(shot2, x1, y1, x2 - x1, y2 - y1);
  images.save(clip, IMG_DIR + name);

  // 给出可直接粘进 flow 的归一化 region（略向外扩 2px 容错）
  var nx = Math.max(0, x1 - 2) / W;
  var ny = Math.max(0, y1 - 2) / H;
  var nw = Math.min(W, x2 + 2) / W - nx;
  var nh = Math.min(H, y2 + 2) / H - ny;
  var regionStr = "[" + nx.toFixed(3) + ", " + ny.toFixed(3) + ", " + nw.toFixed(3) + ", " + nh.toFixed(3) + "]";
  dialogs.alert("完成", "已保存 " + IMG_DIR + name + "\n尺寸 " + (x2 - x1) + "x" + (y2 - y1) +
    "\n\n在 flow 里可写：\nregion: " + regionStr);
} else {
  var ptStr = dialogs.rawInput("取色点（像素 x,y）", "");
  var pt = splitNums(ptStr);
  if (!pt || pt.length !== 2) { dialogs.alert("参数错误", "需要 2 个数字，例如：360,1300"); exit(); }
  var px = Math.round(pt[0]), py = Math.round(pt[1]);
  if (px < 0 || py < 0 || px >= W || py >= H) { dialogs.alert("参数错误", "超出屏幕范围 " + W + "x" + H); exit(); }
  var shot3 = countdownAndShoot();
  var c = images.pixel(shot3, px, py);
  var hex = "#" + hex2((c >> 16) & 255) + hex2((c >> 8) & 255) + hex2(c & 255);
  dialogs.alert("取色结果", "像素(" + px + "," + py + ") 颜色 " + hex +
    "\n归一化坐标: x=" + (px / W).toFixed(4) + ", y=" + (py / H).toFixed(4) +
    "\n\nflow 里可写：\n{ color: \"" + hex + "\", x: " + (px / W).toFixed(4) + ", y: " + (py / H).toFixed(4) + ", tol: 20 }");
}
exit();
