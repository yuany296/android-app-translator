/*!
 * MtOverlay —— 内嵌浏览器「译文 DOM 覆盖层」渲染器
 *
 * 移植自 C:\homework\translator 扩展的渲染层（styles.css + rendering/* +
 * content/modules/lifecycle-*），适配 Android WebView：
 *   - 场景数据由 Kotlin 侧（BrowserSceneBuilder）下发，全部百分比坐标；
 *   - 清理图走 https://mtlocal.overlay/clean/<token> 拦截通道（短 URL，天然避开
 *     Chromium 行内样式单个值约 2MB 的静默上限；dataURL → blob URL 出口仍保留兜底）；
 *   - OCR 暂不提供倾斜四边形时，遮罩按轴对齐框渲染（可降级路径，不报错）。
 *
 * 数据流：applySceneJson(payload) → RenderScene(冻结) → cover 层全部挂载 → text 层
 * 全部挂载 → 逐帧只同步 root 的 left/top/width/height（相对层原点）。
 */
(function () {
  "use strict";
  if (window.MtOverlay) return;

  // ---------------------------------------------------------------------------
  // 常量（对齐扩展 reader-state.js 的同名口径）
  // ---------------------------------------------------------------------------
  var FONT_MIN = 10;
  var FONT_MAX = 52;
  var FONT_ABS_MAX = 120;
  /**
   * 字号**绝对下限**（2026-10-12 用户规则「译文装不下原文位置时，自适应缩减字号」）。
   *
   * 此前二分下限就是 FONT_MIN=10：10px 仍装不下 → 走 `expandForTextOverflow`
   * 把节点撑出气泡框 —— 译文叠到邻近气泡/面板上（用户 2026-10-12 截图）。
   * 现在二分一路缩到 8px（与画布渲染 `BubbleImageRenderer.MIN_FONT_SIZE_PX` 同档）
   * 才允许撑开，撑开从「常规兜底」降级成「极端兜底」。
   */
  var FONT_ABS_MIN = 8;
  var FONT_BASE_RATIO = 0.78;          // 拿不到原字高时：起点 = 框高 × 0.78
  var FONT_BINARY_STEPS = 9;
  /**
   * 「放宽守行数」的宽度二分步数（2026-11-21）。8 步能把 [字形框, 气泡框] 区间
   * 收到 1/256 —— 宽度差两三个像素就会多折一行，比字号二分更需要精度。
   */
  var WIDEN_BINARY_STEPS = 8;
  /**
   * 放宽宽度落地的亚像素余量（px，2026-11-21 真机回归）。
   *
   * 现场：探针在 120.83px 上判 3 行（内容宽 113.99px，5 个字 114.0px 刚好放得下），
   * 但宽度按百分比回写到节点：29.368% × 411.3 = 120.79px → 内容宽 113.95px，
   * 比 114.0px 少 0.05px，浏览器又折回 4 行。二分出的宽度正好压在折行阈值上时，
   * 百分比取整的零点几像素就足以把结论翻回去 —— 落地时统一加 0.6px（仍 ≤ 气泡框）。
   */
  var WIDEN_APPLY_SLACK_PX = 0.6;
  /**
   * 透视变换的启用门槛（2026-11-21）：上下边的角度差 / 长度差超过它才用 `matrix3d`。
   * 纯旋转/纯缩放的四边形继续走 `rotate()`（老路径），避免矩阵路径影响既有渲染。
   */
  var PERSPECTIVE_MIN_ANGLE_DEG = 0.5;
  var PERSPECTIVE_MIN_LENGTH_RATIO = 0.02;
  var FONT_SAFETY = 1.0;               // 横排安全系数（2026-11-20 用户口径定稿，见下）
  var FONT_SAFETY_VERTICAL = 0.92;
  /**
   * 字号口径定稿（2026-11-20 用户逐字确认）：
   *
   * > 「字高 × 1.08 是可以的，看上去和原字号差不多了。」
   *
   * 所以横排最终字号 = **原文单行字高 × 1.08**，不再额外乘安全系数 ——
   * 原来的 0.96 把净效果压到 1.037，用户看到的就是「有点小」。二分本身就在测真实溢出，
   * 少这 4% 不会溢出，只会让最后一行更贴近框边，正是想要的效果。
   * 竖排保持 0.92（竖排的字宽口径另有松弛，用户未反馈过，不动）。
   */
  var FONT_ORIGINAL_SCALE = 1.08;      // 原字高 ×1.08 = 起点/上限
  var FONT_CACHE_MAX = 600;
  /**
   * 「守住原文行数」的字号下限，相对**放开行数能拿到的字号**。
   *
   * ⚠️ 0.60 → **0.90**（2026-11-20 晚，用户：「但是字号也有问题啊」「不能直接用原字号吗」）。
   *
   * 这个旋钮的代价一直被低估：为了让译文折成和原文一样的行数，字号可以被砍到放开方案的
   * **六折**。模拟器实测就是它 —— 原文 3 行、译文被压到 60%，用户看到的就是「字小」。
   * 行数是「观感」，字号是「可读性」；两者冲突时 **字号优先**，行数允许差一行。
   * 0.90 = 只有为守行数付出的字号代价 ≤10% 才让路，否则宁可多一行。
   *
   * 与 Kotlin 链路 `BubbleLineLimit.STRICT_SIZE_KEEP_RATIO` 同口径同值。
   */
  var LINE_KEEP_RATIO = 0.90;
  /** 短译文（去空白 ≤6 字）同口径：短句也不许为凑行数把字号砍小。 */
  var LINE_KEEP_RATIO_SHORT = 0.90;
  /**
   * 行数崩坏兜底的下限（2026-11-22，用户「省略号没合并、框过窄、哇只有一半」）。
   *
   * 0.90 档拒绝守行数后，若**放开行数会把行数撑爆**（loose 的行数 > 原文行数：
   * 短行韩文泡里 4 行挤 34px 窄框、省略号被 `word-break:break-word` 强拆成
   * 「哇... / ..这」），而 strict 能守住原文行数，就仍然守 —— 前提是 strict ≥
   * loose × 本比例（0.75）。行数崩坏比字号小 15~25% 难看得多；同时上限仍锁死，
   * 正常气泡（loose 自己就能守住行数）一个都不受影响。
   */
  var LINE_KEEP_FALLBACK_RATIO = 0.75;

  /** 短译文判定：去空白后的字符数 ≤ 6（净化。=3 算短；别那么死板嘛。=7 不算）。 */
  function isShortTranslation(text) {
    var units = String(text || "").replace(/\s+/g, "");
    return units.length > 0 && units.length <= 6;
  }
  var STROKE_RATIO = 0.085;            // 描边宽 = 字号 × 0.085，clamp [1.8, 4.2]
  var COVER_TILT_TOLERANCE_DEG = 0.5;
  /**
   * 「OCR 的 rotation_deg 是不是真在说这块文字歪了」的**旋转噪声地板**（对齐参考项目
   * `cover-geometry.js` 的同名常量，2026-10-14 移植）。
   *
   * 与 [COVER_TILT_TOLERANCE_DEG] 分工不同：那个判定的是**四边形本身**是否轴对齐，
   * 这个判定的是 rotation_deg 这条独立证据值不值得相信。参考项目现场（Lezhin 跨页气泡）：
   * rotation_deg = -0.6° 是纯粹的识别噪声（0.6° 在 122px 高的框上只挪约 1px），
   * 却让「斜排」成立 → 盖板按字形四边形裁剪，原文直接露在译文下面。
   * 真正的斜排 SFX 远大于这个角度（夹具实测 12°/20°/35°），所以地板取 2°：
   * 低于它一律按轴对齐处理（不旋转、不裁剪）。
   */
  var COVER_ROTATION_NOISE_DEG = 2;
  // 遮罩外扩档位（见 resolveCoverQuad）。**默认 0**：外扩不在这里做。
  // 2026-09-30 用户要求「盖板不进行扩展，要扩也只是几个像素，顶多遮住 OCR 没识别到的像素点」——
  // 于是外扩改成宿主（Kotlin）按**像素**算好，写进 `polygon` / `region_polygon` / `cover_box`：
  // 百分比外扩在 x/y 上共用同一比例，而 x%、y% 的像素尺度不同，算出来的像素数两个方向并不相等。
  var COVER_PADDING_BASE = 0.05;
  var COVER_PADDING_MAX = 1.2;
  /**
   * 遮罩外扩档位（见 resolveCoverQuad）。**现在恒为 0**：
   * 外扩已改成宿主按像素算好写进 `polygon` / `region_polygon` / `cover_box`。
   * 保留这个旋钮是为了让 `_resolveCoverQuad` 的单测还能喂非 0 值。
   */
  var COVER_PADDING_DEFAULT = 0;
  var RENDER_ROTATION_VERTICAL_MIN_DEG = 60;
  /**
   * 接缝带允许的两张切片间隙（px）—— 见 [resolveSeamBand]。
   * 超过它才判定「两张图真的不相接」，退回两半渲染。
   */
  var SEAM_MAX_PAGE_GAP_PX = 3;

  // ---------------------------------------------------------------------------
  // 基础工具
  // ---------------------------------------------------------------------------
  function clamp(value, min, max) {
    var n = Number(value);
    if (!Number.isFinite(n)) return min;
    return Math.min(max, Math.max(min, n));
  }

  function isDataUrl(value) {
    return /^data:image\//i.test(String(value || ""));
  }

  // Chromium 对行内 style 的单个 CSS 值有约 2MB 静默上限（写入不报错、读回空串）。
  // 本工程清理图主走 mtlocal 短 URL，不会触线；这里保留 dataURL → Blob URL 的统一
  // 出口兜底：同一 dataURL 恒返回同一 blob:URL，保证「值相等不重写」的幂等判断成立。
  var MASK_INLINE_STYLE_SAFE_LIMIT = 1500000;
  var MASK_BLOB_URL_CACHE_LIMIT = 16;
  var maskBlobUrlCache = new Map();

  function dataUrlToObjectUrl(dataUrl) {
    try {
      var comma = dataUrl.indexOf(",");
      if (comma < 0) return "";
      var meta = dataUrl.slice(5, comma);
      var mime = meta.split(";")[0] || "image/png";
      var body = dataUrl.slice(comma + 1);
      var bytes;
      if (/;base64/i.test(meta)) {
        var binary = atob(body);
        bytes = new Uint8Array(binary.length);
        for (var i = 0; i < binary.length; i += 1) bytes[i] = binary.charCodeAt(i);
      } else {
        bytes = new TextEncoder().encode(decodeURIComponent(body));
      }
      if (typeof URL === "undefined" || typeof URL.createObjectURL !== "function") return "";
      return URL.createObjectURL(new Blob([bytes], { type: mime }));
    } catch (err) {
      return "";
    }
  }

  function maskCssValue(value) {
    var raw = String(value || "");
    if (!raw) return "";
    if (isDataUrl(raw)) {
      if (raw.length <= MASK_INLINE_STYLE_SAFE_LIMIT) return 'url("' + raw + '")';
      var cached = maskBlobUrlCache.get(raw);
      if (cached) {
        maskBlobUrlCache.delete(raw);
        maskBlobUrlCache.set(raw, cached);
        return 'url("' + cached + '")';
      }
      var blobUrl = dataUrlToObjectUrl(raw);
      if (!blobUrl) return 'url("' + raw + '")';
      maskBlobUrlCache.set(raw, blobUrl);
      while (maskBlobUrlCache.size > MASK_BLOB_URL_CACHE_LIMIT) {
        var oldestKey = maskBlobUrlCache.keys().next().value;
        var oldestUrl = maskBlobUrlCache.get(oldestKey);
        maskBlobUrlCache.delete(oldestKey);
        try { URL.revokeObjectURL(oldestUrl); } catch (err) { /* 回收失败不影响遮罩 */ }
      }
      return 'url("' + blobUrl + '")';
    }
    // http(s) 短 URL（mtlocal 拦截通道）原样包 url()
    return 'url("' + raw + '")';
  }

  function djb2Hash(text) {
    var hash = 5381;
    var raw = String(text || "");
    for (var i = 0; i < raw.length; i += 1) {
      hash = ((hash << 5) + hash + raw.charCodeAt(i)) | 0;
    }
    return (hash >>> 0).toString(36);
  }

  // ---------------------------------------------------------------------------
  // 遮罩几何（rendering/cover-geometry.js 移植，纯数学，单位由调用方决定）
  // ---------------------------------------------------------------------------

  function normalizeBox(value) {
    if (!value || typeof value !== "object") return null;
    var x = Number(value.x != null ? value.x : value.left);
    var y = Number(value.y != null ? value.y : value.top);
    var w = Number(value.w != null ? value.w : value.width);
    var h = Number(value.h != null ? value.h : value.height);
    if (![x, y, w, h].every(Number.isFinite) || !(w > 0) || !(h > 0)) return null;
    return { x: x, y: y, w: w, h: h };
  }

  function normalizePoints(points, minimum) {
    if (!Array.isArray(points) || points.length < (minimum || 4)) return null;
    var normalized = points.slice(0, 4).map(function (point) {
      return { x: Number(point && point.x), y: Number(point && point.y) };
    });
    var ok = normalized.every(function (point) {
      return Number.isFinite(point.x) && Number.isFinite(point.y);
    });
    return ok ? normalized : null;
  }

  function boundsOfPoints(points) {
    var normalized = normalizePoints(points, 1);
    if (!normalized) return null;
    var xs = normalized.map(function (point) { return point.x; });
    var ys = normalized.map(function (point) { return point.y; });
    var x = Math.min.apply(null, xs);
    var y = Math.min.apply(null, ys);
    var w = Math.max.apply(null, xs) - x;
    var h = Math.max.apply(null, ys) - y;
    return w > 0 && h > 0 ? { x: x, y: y, w: w, h: h } : null;
  }

  /** 绕外接框中心等比外扩：方向无关，对任意四边形都成立。 */
  function inflatePolygonAboutCenter(points, scale) {
    var normalized = normalizePoints(points, 1);
    var bounds = normalized && boundsOfPoints(normalized);
    if (!bounds) return null;
    var factor = Number.isFinite(scale) && scale > 0 ? scale : 1;
    var centerX = bounds.x + bounds.w / 2;
    var centerY = bounds.y + bounds.h / 2;
    return normalized.map(function (point) {
      return {
        x: centerX + (point.x - centerX) * factor,
        y: centerY + (point.y - centerY) * factor
      };
    });
  }

  /** 轴对齐框 → 绕自身中心缩放后旋转的四边形（只有 rotation_deg、没有倾斜 polygon 时用）。 */
  function rotateBoxQuad(box, rotationDeg, scale) {
    var normalized = normalizeBox(box);
    if (!normalized) return null;
    var factor = Number.isFinite(scale) && scale > 0 ? scale : 1;
    var centerX = normalized.x + normalized.w / 2;
    var centerY = normalized.y + normalized.h / 2;
    var halfW = normalized.w / 2 * factor;
    var halfH = normalized.h / 2 * factor;
    var radians = (Number(rotationDeg) || 0) * Math.PI / 180;
    var cos = Math.cos(radians);
    var sin = Math.sin(radians);
    return [[-halfW, -halfH], [halfW, -halfH], [halfW, halfH], [-halfW, halfH]].map(function (pair) {
      return {
        x: centerX + pair[0] * cos - pair[1] * sin,
        y: centerY + pair[0] * sin + pair[1] * cos
      };
    });
  }

  /** 四边形相对坐标轴的倾斜角（折到 ±45°）：轴对齐矩形返回 0。 */
  function polygonTiltDeg(points) {
    var normalized = normalizePoints(points, 4);
    if (!normalized) return 0;
    return normalized.reduce(function (max, point, index) {
      var next = normalized[(index + 1) % normalized.length];
      var dx = next.x - point.x;
      var dy = next.y - point.y;
      if (!(Math.abs(dx) > 0 || Math.abs(dy) > 0)) return max;
      var deg = Math.atan2(dy, dx) * 180 / Math.PI;
      while (deg >= 90) deg -= 180;
      while (deg < -90) deg += 180;
      deg = Math.abs(deg) <= 45 ? Math.abs(deg) : 90 - Math.abs(deg);
      return Math.max(max, deg);
    }, 0);
  }

  var LONG_EDGE_MIN_ASPECT = 1.2;

  /**
   * 四边形倾角（度，折到 ±90°）：先看歪没歪，歪了取最长边作为文字行方向。
   * 轴对齐框（倾斜 ≤ 0.5°）一律返回 0；近正方形判断不出行方向时取更接近水平的边。
   * scaleX/scaleY 把百分比坐标换算成像素比例（百分比角度与像素角度本来就不同）。
   */
  function polygonRotationDeg(points, scaleX, scaleY) {
    var normalized = normalizePoints(points, 4);
    if (!normalized) return 0;
    if (polygonTiltDeg(normalized) <= COVER_TILT_TOLERANCE_DEG) return 0;
    var sx = Number.isFinite(Number(scaleX)) && Number(scaleX) > 0 ? Number(scaleX) : 1;
    var sy = Number.isFinite(Number(scaleY)) && Number(scaleY) > 0 ? Number(scaleY) : 1;
    var edges = normalized.map(function (current, index) {
      var next = normalized[(index + 1) % normalized.length];
      var dx = (next.x - current.x) * sx;
      var dy = (next.y - current.y) * sy;
      var deg = Math.atan2(dy, dx) * 180 / Math.PI;
      while (deg >= 90) deg -= 180;
      while (deg < -90) deg += 180;
      return { length: Math.hypot(dx, dy), deg: deg };
    }).filter(function (edge) { return edge.length > 0; });
    if (edges.length === 0) return 0;
    var longest = edges[0];
    var shortest = edges[0];
    edges.forEach(function (edge) {
      if (edge.length > longest.length) longest = edge;
      if (edge.length < shortest.length) shortest = edge;
    });
    if (longest.length >= shortest.length * LONG_EDGE_MIN_ASPECT) return longest.deg;
    return edges.reduce(function (best, edge) {
      return Math.abs(edge.deg) < Math.abs(best.deg) ? edge : best;
    }, edges[0]).deg;
  }

  /**
   * 倾角取证：显式 rotationDeg 优先（0 视作「没有明确信息」），否则在候选四边形里
   * 「哪个真的倾斜就用哪个」。四条渲染路径共用这一个口径，避免文字倾斜、遮罩水平。
   */
  function resolveTiltRotationDeg(rotationDeg, polygons, scaleX, scaleY) {
    var explicit = Number(rotationDeg);
    if (Number.isFinite(explicit) && Math.abs(explicit) > COVER_TILT_TOLERANCE_DEG) return explicit;
    var list = Array.isArray(polygons) ? polygons : [];
    for (var i = 0; i < list.length; i += 1) {
      var angle = polygonRotationDeg(list[i], scaleX, scaleY);
      if (Math.abs(angle) > COVER_TILT_TOLERANCE_DEG) return angle;
    }
    return 0;
  }

  /**
   * 几何自洽：|倾角| ≥ 60° 且框宽 > 框高 → 判为误判（OCR 把多行横排读成竖排），按水平渲染。
   * 真正的竖排（框高大于宽）与斜排 SFX（|倾角| < 60°）不受影响。
   */
  function sanitizeRenderRotationDeg(rotation, boxWidth, boxHeight, vertical) {
    var angle = Number(rotation) || 0;
    if (Math.abs(angle) < RENDER_ROTATION_VERTICAL_MIN_DEG) return angle;
    // 2026-10-18 真机：竖排接缝气泡的 OCR 四边形是斜的，quad 角度给到 -82.6°。
    // 这个角度是「这一列的方向」，不是要把整列再转 82°；竖排已经由 writing-mode
    // 表达，再旋转会把一条竖列转成横跨画面的巨大横排（用户截图「巨大横排中文」）。
    // 框的宽高在这种近方形/竖长框上又不足以触发下面的自动纠偏，所以必须显式看 vertical。
    if (vertical === true) return 0;
    var width = Number(boxWidth) || 0;
    var height = Number(boxHeight) || 0;
    if (!(width > 0 && height > 0)) return angle;
    return width > height ? 0 : angle;
  }

  /**
   * 遮罩四边形：
   * - polygon 本身倾斜 → 直接用（外扩后），贴着字形；
   * - polygon 是轴对齐框但 rotation_deg 说它歪 → 按倾角旋转该框；
   * - 都没有 → 轴对齐框。
   * ⚠️ 绝不拿 rotation_deg 与百分比 polygon 的夹角「比对是否一致」：两套坐标读出的
   *    角度本来就不同，误判成冲突会退回旋转外接框，把遮罩撑成包围盒。
   *
   * ⚠️ rotation_deg 有两条"不算斜排"的硬门槛（2026-10-14 移植参考项目 cover-geometry.js）：
   * - **|倾角| ≥ [RENDER_ROTATION_VERTICAL_MIN_DEG] 是竖排方向，不是"歪了"**：检测器对
   *   高而窄的框一律给 ±90°，照它旋转外接框会把竖列转成**横条** —— 盖板/清理图只盖上
   *   一条横带、原文大面积露出（用户 2026-10-14 截图：气泡原文透过译文可见），
   *   外框还会被撑成横跨画面的包围盒（"盖板太大"同源）。这种角度必须按四边形/原框走。
   * - **亚 [COVER_ROTATION_NOISE_DEG] 是识别噪声**：0.6° 在 120px 高的框上只挪 1px，
   *   旋转只会把盖板转歪、把原文边角露出来。
   */
  function resolveCoverQuad(options) {
    var padding = Number(options && options.padding) || 0;
    var scale = 1 + COVER_PADDING_BASE * clamp(padding, 0, COVER_PADDING_MAX);
    var rotation = Number(options && options.rotationDeg) || 0;
    var rotationTilted = Math.abs(rotation) > COVER_ROTATION_NOISE_DEG
      && Math.abs(rotation) < RENDER_ROTATION_VERTICAL_MIN_DEG;
    var polygonPoints = normalizePoints(options && options.polygon, 4);
    var polygonBox = polygonPoints && boundsOfPoints(polygonPoints);
    var normalizedBox = normalizeBox(options && options.box) || polygonBox;
    if (!polygonPoints && !normalizedBox) return null;
    var quad = null;
    var tilted = rotationTilted;
    var polygonTilted = Boolean(polygonPoints) && polygonTiltDeg(polygonPoints) > COVER_TILT_TOLERANCE_DEG;
    if (polygonPoints && rotationTilted && !polygonTilted) {
      quad = rotateBoxQuad(polygonBox, rotation, scale);
    } else if (polygonPoints) {
      quad = inflatePolygonAboutCenter(polygonPoints, scale);
      tilted = rotationTilted || polygonTilted;
    } else {
      // 只有框、没有四边形：竖排（≥60°）与噪声（≤2°）都不旋转 —— 竖排的框就是那一列，
      // 噪声的框本来就该是轴对齐的。
      quad = rotateBoxQuad(normalizedBox, rotationTilted ? rotation : 0, scale);
    }
    var bounds = boundsOfPoints(quad || []);
    if (!bounds) {
      var fallback = rotateBoxQuad(normalizedBox, rotationTilted ? rotation : 0, 1);
      var fallbackBounds = boundsOfPoints(fallback || []);
      return fallbackBounds
        ? { quad: fallback, bounds: fallbackBounds, rotationDeg: rotation, tilted: tilted }
        : null;
    }
    return { quad: quad, bounds: bounds, rotationDeg: rotation, tilted: tilted };
  }

  /** 四边形 → 相对 bounds 的 clip-path 百分比；退化时返回空串（调用方保留兜底遮罩）。 */
  function polygonClipPathPercent(points, bounds) {
    var normalized = normalizePoints(points, 3);
    var box = normalizeBox(bounds);
    if (!normalized || !box) return "";
    var values = normalized.map(function (point) {
      var x = (point.x - box.x) / box.w * 100;
      var y = (point.y - box.y) / box.h * 100;
      return Number.isFinite(x) && Number.isFinite(y)
        ? x.toFixed(2) + "% " + y.toFixed(2) + "%"
        : "";
    });
    return values.every(Boolean) ? "polygon(" + values.join(", ") + ")" : "";
  }

  /** region_polygon → 相对指定框的 clip-path（实底填充裁剪用）。 */
  function buildRegionClipPath(points, x, y, width, height) {
    if (!Array.isArray(points) || points.length < 3 || !(width > 0) || !(height > 0)) return "";
    var values = points.map(function (point) {
      var localX = (Number(point && point.x) - x) / width * 100;
      var localY = (Number(point && point.y) - y) / height * 100;
      return Number.isFinite(localX) && Number.isFinite(localY)
        ? localX.toFixed(2) + "% " + localY.toFixed(2) + "%"
        : "";
    });
    return values.every(Boolean) ? "polygon(" + values.join(", ") + ")" : "";
  }

  /**
   * Sutherland–Hodgman：把凸多边形裁到矩形内（跨页/分片遮罩按页取交用）。
   * 与参考项目 cover-geometry.js 的 `clipConvexPolygonToRect` 同口径：
   * 斜排文字压在两张图上时，每页的遮罩 =「倾斜四边形 ∩ 页矩形」。
   */
  function clipConvexPolygonToRect(points, rect) {
    var normalized = normalizePoints(points, 3);
    var box = normalizeBox(rect);
    if (!normalized || !box) return [];
    var right = box.x + box.w;
    var bottom = box.y + box.h;
    var boundaries = [
      { inside: function (p) { return p.x >= box.x; }, cut: function (a, b) { return cutVertical(a, b, box.x); } },
      { inside: function (p) { return p.x <= right; }, cut: function (a, b) { return cutVertical(a, b, right); } },
      { inside: function (p) { return p.y >= box.y; }, cut: function (a, b) { return cutHorizontal(a, b, box.y); } },
      { inside: function (p) { return p.y <= bottom; }, cut: function (a, b) { return cutHorizontal(a, b, bottom); } }
    ];
    var output = normalized;
    for (var i = 0; i < boundaries.length; i += 1) {
      var boundary = boundaries[i];
      var input = output;
      output = [];
      for (var index = 0; index < input.length; index += 1) {
        var current = input[index];
        var previous = input[(index + input.length - 1) % input.length];
        var currentInside = boundary.inside(current);
        var previousInside = boundary.inside(previous);
        if (currentInside) {
          if (!previousInside) output.push(boundary.cut(previous, current));
          output.push(current);
        } else if (previousInside) {
          output.push(boundary.cut(previous, current));
        }
      }
      if (output.length === 0) return [];
    }
    return output;
  }

  function cutVertical(a, b, x) {
    var dx = b.x - a.x;
    var ratio = Math.abs(dx) > Number.EPSILON ? (x - a.x) / dx : 0;
    return { x: x, y: a.y + (b.y - a.y) * ratio };
  }

  function cutHorizontal(a, b, y) {
    var dy = b.y - a.y;
    var ratio = Math.abs(dy) > Number.EPSILON ? (y - a.y) / dy : 0;
    return { x: a.x + (b.x - a.x) * ratio, y: y };
  }

  // ---------------------------------------------------------------------------
  // 样式注入（styles.css 覆盖层子集 + 宿主样式隔离）
  // ---------------------------------------------------------------------------

  var OVERLAY_CSS = [
    ".mt-overlay-layer{position:absolute;inset:0;z-index:2147483000;pointer-events:none;overflow:visible;",
    // 字号基准显式写死：宿主若用元素级选择器统一正文（div,li,a{font-size:13px}），
    // 元素选择器优先级高于继承，会把还没被 inline 字号覆盖的节点（例如遮罩层）压成 13px。
    "font-size:16px;line-height:normal;}",
    ".mt-overlay-root{position:absolute;pointer-events:none;contain:layout style;overflow:hidden;",
    "font-size:inherit;line-height:normal;}",
    // 接缝覆盖层（跨两张图一个气泡）：root 就是「接缝带」本体的矩形，两端各有一半落在
    // 相邻两张图上；abut 的两张图之间没有可裁的边界，所以**不能** overflow:hidden
    // （译文排版框按带尺寸自适应，撑开时不能被带边裁掉）。
    ".__mt_seam_root{overflow:visible;z-index:2;}",
    // 宿主页面文字样式隔离：页面常用元素级规则（div,li,a{font-size:13px;color:#333}）
    // 高于继承，会把覆盖层 inline 的 40~70px 字号与颜色全部改掉，而且测量探针同样被改，
    // 溢出永远测不出来、字号再也不会被收小。这里显式声明=原本的继承值，在正常站点是 no-op。
    // font-size 也一并声明：探针/遮罩在 inline 字号写入之前就要和宿主无关。
    ".mt-overlay-root,.mt-bubble,.mt-bubble-content,.mt-loading-card,.mt-loading-label{letter-spacing:normal;font-style:normal;",
    "text-transform:none;font-size:inherit;line-height:normal;}",
    // 截图翻译的译文层 = **纯展示**：整棵场景根（含气泡的 click 目标）禁用指针事件，
    // 触摸/滚动全部**穿透到页面**，不再影响站内交互（用户 2026-10-14 报「译文盖在上面、
    // 影响应用交互」）。点气泡看原文只保留在活翻译链路（那本来就是半透明探索层）。
    ".__mt_no_touch,.__mt_no_touch *{pointer-events:none!important;cursor:default!important;}",
    ".mt-bubble{position:absolute;box-sizing:border-box;max-width:none;max-height:none;",
    "display:flex;flex-direction:column;align-items:center;justify-content:center;",
    "font-family:\"Source Han Sans SC\",\"Noto Sans SC\",\"Noto Sans CJK SC\",sans-serif;",
    "font-weight:var(--mt-font-weight,500);border-radius:0.36em;padding:0.12em 0.15em;",
    "overflow:visible;cursor:pointer;user-select:none;pointer-events:auto;isolation:isolate;",
    "color:var(--mt-text-color,#111827);--mt-stroke-width:2px;--mt-base-transform:none;",
    "transform:var(--mt-base-transform);transition:opacity 0.15s ease;}",
    ".mt-bubble-content{display:block;width:100%;font-family:inherit;font-size:inherit;font-weight:inherit;",
    // 行高 = **原文行距**（2026-11-20 用户「这个行距不是定值吧」）：以前这里是写死的
    // 1.48，对每一页每一条气泡都一样。现在宿主逐气泡实测「原文行距 ÷ 原文单行字高」
    // 下发 → JS 换算成 `--mt-line-height` 挂到节点上（见 resolveSourceLineHeight）；
    // 没量到（单行气泡）时退回 1.25 = 模拟器上 6 条多行气泡实测值的中位数。
    "color:inherit;text-align:center;white-space:pre-line;line-height:var(--mt-line-height,1.25);letter-spacing:normal;",
    "margin:0;padding:0;word-break:break-word;}",
    ".mt-bubble.mt-jp-vertical .mt-bubble-content{white-space:normal;line-height:1.34;}",
    ".mt-bubble.mt-jp-vertical{writing-mode:vertical-rl;text-orientation:upright;white-space:normal;",
    "line-height:1.34;padding:0.34em 0.12em;",
    "font-family:\"Noto Serif JP\",\"Noto Serif CJK JP\",serif;}",
    ".mt-bubble.mt-stream-enter{opacity:0;animation:mt-bubble-in 0.24s ease forwards;",
    "animation-delay:var(--mt-stream-delay,0ms);}",
    ".mt-bubble.mt-cover-only{color:transparent!important;pointer-events:none;cursor:default;",
    "-webkit-text-stroke:0 transparent!important;text-shadow:none!important;}",
    ".mt-cover-clip{position:absolute;box-sizing:border-box;overflow:hidden;clip-path:inset(0);pointer-events:none;}",
    ".mt-bubble.mt-text-layer{background:transparent!important;background-image:none!important;",
    "border-color:transparent!important;box-shadow:none!important;backdrop-filter:none!important;",
    "-webkit-backdrop-filter:none!important;}",
    ".mt-bubble.mt-text-layer::before{content:none!important;}",
    // 斜排实底把填充挪到裁剪层（世界坐标）后，节点自己的 ::before 必须闭嘴，否则画两遍。
    ".mt-bubble.mt-fill-outside::before{content:none!important;}",
    ".mt-fill-flat{position:absolute;z-index:-1;pointer-events:none;}",
    ".mt-bubble.mt-text-layer>.mt-fill-tilted{display:none!important;}",
    ".mt-measure-probe{position:fixed!important;left:-200vw!important;top:-200vh!important;",
    "visibility:hidden!important;opacity:0!important;pointer-events:none!important;z-index:-1!important;",
    "transform:none!important;justify-content:flex-start!important;}",
    ".mt-bg-solid{background:transparent;border:0;box-shadow:none;overflow:visible;}",
    ".mt-bg-solid::before{content:\"\";position:absolute;left:var(--mt-fill-left,0);top:var(--mt-fill-top,0);",
    "width:var(--mt-fill-width,100%);height:var(--mt-fill-height,100%);z-index:-1;",
    "background:var(--mt-adaptive-bg,rgba(255,255,255,0.96));clip-path:var(--mt-region-clip,inset(0));pointer-events:none;}",
    ".mt-fill-tilted{position:absolute;left:0;top:0;width:100%;height:100%;z-index:-1;pointer-events:none;}",
    ".mt-bg-transparent{background:rgba(255,255,255,0.45);border:1px solid rgba(15,23,42,0.3);",
    "backdrop-filter:blur(1.8px);-webkit-backdrop-filter:blur(1.8px);",
    "text-shadow:0 1px 0 rgba(255,255,255,0.5),0 0 2px rgba(255,255,255,0.72);}",
    // 拿不到清理图时保持透明，绝不画纯色补丁（实测纯色补丁比没有遮罩更糟）。
    ".mt-bg-none{background:transparent;background-image:var(--mt-cleaned-image,none);",
    "background-repeat:no-repeat;background-size:var(--mt-cleaned-size-x,auto) var(--mt-cleaned-size-y,auto);",
    "background-position:var(--mt-cleaned-position-x,0) var(--mt-cleaned-position-y,0);",
    "border:1px solid transparent;-webkit-text-stroke:var(--mt-stroke-width,2px) var(--mt-stroke-color,#fff);",
    "paint-order:stroke fill;text-shadow:0 0 1px var(--mt-stroke-color,#fff);}",
    // **不透明实底盖板**（宿主显式下发 `flat_cover`，见 createCoverNode）：速度优先路线上宁可
    // 用一块纯色把原文彻底盖住，也不要「贴片边缘留残影」。选择器比 .mt-bg-none 更具体，
    // 也压过 data-cleaned-layers="2" 的多层清理图规则。
    ".mt-bubble.mt-cover-only[data-cover-fill=\"flat\"],",
    ".mt-bubble.mt-cover-only[data-cover-fill=\"flat\"]::before{background:var(--mt-adaptive-bg,rgba(255,255,255,0.96))!important;",
    "background-image:none!important;}",
    // 背景单色且原文无描边 → 整条描边关掉（2026-09-30 用户要求）。
    // ⚠️ 只把 --mt-stroke-width 置 0 还不够：`.mt-bg-none` 还有一条 1px 的白 text-shadow，
    // 留着就是一圈极浅的白晕，10px 小字上依然会糊掉笔画。选择器比 `.mt-bg-none` 多一个类，稳赢。
    ".mt-bubble.mt-no-stroke{-webkit-text-stroke:0 transparent;text-shadow:none!important;}",
    // §11 三级背景降级第 2/3 级：同一遮罩里带内区域用复合清理图、带外区域用整页清理图。
    // 选择器比 .mt-bg-none 更具体，因此只在显式置 data-cleaned-layers="2" 时生效；
    // CSS 多背景第一层盖在最上面，正好让带内复合图压住整页图，两层各管一段。
    ".mt-bubble[data-cleaned-layers=\"2\"]{background-image:var(--mt-cleaned-image),var(--mt-cleaned-page-image);",
    "background-repeat:no-repeat,no-repeat;",
    "background-size:var(--mt-cleaned-size-x,auto) var(--mt-cleaned-size-y,auto),var(--mt-page-size-x,auto) var(--mt-page-size-y,auto);",
    "background-position:var(--mt-cleaned-position-x,0) var(--mt-cleaned-position-y,0),var(--mt-page-position-x,0) var(--mt-page-position-y,0);}",
    ".mt-overlay-root.mt-show-source .mt-bubble{color:transparent!important;background:transparent!important;",
    "background-image:none!important;border-color:transparent!important;box-shadow:none!important;",
    "-webkit-text-stroke:0 transparent!important;text-shadow:none!important;opacity:0;}",
    ".mt-overlay-root.mt-show-source .mt-bubble::before{content:none;}",
    // 「显示原文」必须把**所有**遮罩层一起藏掉。
    // 历史 bug（2026-09-29 用户反馈「点击之后还有字体，没有恢复原文」）：
    // 斜排实底的填充块 `.mt-fill-flat` 是裁剪层里的**独立 div**，不继承 `.mt-bubble` 的规则，
    // 只藏 `.mt-bubble` 会让它继续盖住原文。
    // ⚠️ 这里必须用 opacity 而**不能**用 display:none —— 点击监听器挂在文字节点自身，
    // display:none 会让它再也收不到第二次点击，于是「点一次能看原文、再点回不去译文」
    // （2026-09-29 用户实测反馈）。opacity:0 既看不见、又保留命中区域，双向切换才成立。
    ".mt-overlay-root.mt-show-source .mt-cover-clip,",
    ".mt-overlay-root.mt-show-source .mt-fill-flat,",
    ".mt-overlay-root.mt-show-source .mt-fill-tilted,",
    ".mt-overlay-root.mt-show-source .mt-text-layer{opacity:0!important;}",
    // --- loading 框（2026-10-02，对齐参考项目 `C:\\homework\\translator` 的 .mt-loading-card）---
    // 正在处理的那张图上方浮一个半透明胶囊：让用户知道「这张图在处理」，而不是盯着原图干等。
    ".mt-loading-root{position:absolute;pointer-events:none;z-index:2147483002;}",
    ".mt-loading-card{display:inline-flex;align-items:center;gap:6px;",
    "min-width:118px;max-width:min(74%,300px);padding:7px 12px;border-radius:999px;",
    "font-size:12px;line-height:1.2;text-align:center;color:#0f172a;",
    "background:rgba(255,255,255,0.85);border:1px solid rgba(15,23,42,0.2);",
    "box-shadow:0 3px 10px rgba(15,23,42,0.12);",
    "backdrop-filter:blur(1px);-webkit-backdrop-filter:blur(1px);",
    "white-space:nowrap;overflow:hidden;text-overflow:ellipsis;",
    "animation:mt-loading-pulse 1.05s ease-in-out infinite;}",
    ".mt-loading-spinner{flex:0 0 auto;width:10px;height:10px;border-radius:50%;",
    "border:2px solid rgba(15,23,42,0.18);border-top-color:#3b82f6;",
    "animation:mt-loading-spin 0.7s linear infinite;}",
    ".mt-loading-label{overflow:hidden;text-overflow:ellipsis;}",
    "@keyframes mt-loading-pulse{0%,100%{opacity:0.72;}50%{opacity:1;}}",
    "@keyframes mt-loading-spin{to{transform:rotate(360deg);}}",
    "@keyframes mt-bubble-in{from{opacity:0;transform:var(--mt-base-transform) scale(0.985);}",
    "to{opacity:1;transform:var(--mt-base-transform) scale(1);}}"
  ].join("\n");

  var cssInjected = false;
  function injectCss() {
    if (cssInjected) return;
    var style = document.createElement("style");
    style.id = "mt-overlay-style";
    style.textContent = OVERLAY_CSS;
    (document.head || document.documentElement).appendChild(style);
    cssInjected = true;
  }

  /**
   * 当前场景的清理图 URL（渲染是同步的，所以用模块级变量传递，避免逐气泡透传）。
   * - composite：捕获带内专用的复合清理图（payload.cleaned_url）
   * - page：整页清理图（payload.page_cleaned_url，可选；用于带外区域补背景）
   */
  var sceneCleanedUrls = { composite: null, page: null };

  // ---------------------------------------------------------------------------
  // 排版规则（lifecycle-bubble.js 移植）
  // ---------------------------------------------------------------------------

  function cleanRenderableText(text) {
    return String(text || "").replace(/[\r\t]+/g, " ").trim();
  }

  /**
   * CJK 邻接空白清理（2026-11-22，与 Kotlin `CjkJoinerWhitespace.strip` 同权重）。
   *
   * 译文里的空格是 OCR 行拼接 / 旧行结构的残留（「定不久后 海上」「什 么事。」），
   * 不是排版指令 —— 中文/日文不用词间空格，画出来就是用户看到的「这里有空格」。
   * 规则：一段空白**两侧都是** CJK 邻接字符（汉字/假名/CJK 标点/全角标点）才删；
   * 谚文（韩文）刻意不算邻接字符（词间空格有语法意义）；拉丁与 CJK 之间（`iOS 版`）
   * 保留；`\n` 不动（缓存折叠在宿主侧完成，这里只管行内空白）。
   *
   * ⚠️ isSpace 里有**不可见字面量**：NBSP(U+00A0)、窄 NBSP(U+202F)、全角空格(U+3000)
   * （2026-11-22 十六进制核对 C2A0 / E280AF / E38080）。编辑时别被编辑器"顺手规范化"
   * 掉；想改成显式转义时直接整段重写。
   */
  function stripCjkJoinerSpaces(text) {
    var raw = String(text || "");
    if (!raw) return raw;
    var isSpace = function (ch) {
      return ch === " " || ch === "\t" || ch === "\r" ||
        ch === " " || ch === " " || ch === "　";
    };
    var isCjkNeighbor = function (ch) {
      var code = ch.codePointAt(0);
      return (code >= 0x2010 && code <= 0x2027) ||
        (code >= 0x3000 && code <= 0x303f) ||
        (code >= 0x3040 && code <= 0x30ff) ||
        (code >= 0x3190 && code <= 0x31ff) ||
        (code >= 0x3400 && code <= 0x4dbf) ||
        (code >= 0x4e00 && code <= 0x9fff) ||
        (code >= 0xf900 && code <= 0xfaff) ||
        (code >= 0xff01 && code <= 0xff60);
    };
    var out = "";
    var i = 0;
    while (i < raw.length) {
      if (isSpace(raw.charAt(i))) {
        var j = i;
        while (j < raw.length && isSpace(raw.charAt(j))) j += 1;
        var prevCjk = out.length > 0 && isCjkNeighbor(out.charAt(out.length - 1));
        var nextCjk = j < raw.length && isCjkNeighbor(raw.charAt(j));
        if (!(prevCjk && nextCjk)) out += raw.slice(i, j);
        i = j;
      } else {
        out += raw.charAt(i);
        i += 1;
      }
    }
    return out;
  }

  function normalizeBgType(value) {
    var raw = String(value || "").trim().toLowerCase();
    if (raw === "solid") return "solid";
    if (raw === "transparent") return "transparent";
    return "none";
  }

  function normalizeAlignment(value) {
    var raw = String(value || "").trim().toLowerCase();
    if (raw === "left" || raw === "right") return raw;
    return "center";
  }

  function normalizeFontWeight(value, fallback) {
    // ⚠️ 必须显式拦 null/空串：`Number(null) === 0` 且 isFinite(0) 为真 —— 场景 JSON 里
    // host 下发 `"font_weight":null`，旧实现于是把 null 钳成 **100（极细）**，fallback 600
    // 永远轮不到（2026-10-16 真机 CDP 实测：节点 --mt-font-weight=100）。这就是用户
    // 「字体加粗一点」的直接原因。
    if (value === null || value === undefined || value === "") return fallback;
    var n = Number(value);
    if (!Number.isFinite(n)) return fallback;
    n = Math.round(n / 100) * 100;
    return clamp(n, 100, 900);
  }

  function looksLikeCjkText(text) {
    return /[\u3400-\u9fff\u3040-\u30ff\uac00-\ud7af]/.test(String(text || ""));
  }

  function looksLikeJapaneseText(text) {
    var raw = String(text || "").trim();
    if (!raw) return false;
    if (/[\u3040-\u30ff\u31f0-\u31ff\u30fc\uff66-\uff9f]/.test(raw)) return true;
    if (/[\u3001\u3002\u30fb\u300c\u300d\u300e\u300f\u301c]/.test(raw) && /[\u4e00-\u9fff]/.test(raw)) return true;
    return false;
  }

  /**
   * 断行：已知原文行数时用全局最优（DP）替换贪心换行。
   * 代价 = Σ(行长 - 目标行长)² + 单字行 120 + 末行≤2字 45 + CJK 非标点处断行 4。
   * 贪心换行会让最后一行只剩一个字 —— 气泡排版最常见的丑。
   */
  function formatTranslationForOriginalLines(text, requestedLines) {
    var raw = String(text || "").replace(/\s+/g, " ").trim();
    var lineCount = Math.max(1, Math.min(8, Math.round(Number(requestedLines) || 1)));
    if (!raw || lineCount <= 1 || raw.indexOf("\n") >= 0) return raw;
    var isCjk = /[\u3400-\u9fff]/.test(raw);
    var units = isCjk ? Array.from(raw.replace(/\s+/g, "")) : raw.split(/\s+/).filter(Boolean);
    if (units.length <= lineCount) return raw;

    var targetLength = units.length / lineCount;
    var punctuation = /[，。！？、；：,.!?;:]/;
    var states = [];
    for (var s = 0; s <= lineCount; s += 1) states.push(new Map());
    states[0].set(0, { score: 0, breaks: [] });
    for (var line = 1; line <= lineCount; line += 1) {
      var current = states[line];
      for (var end = line; end <= units.length - (lineCount - line); end += 1) {
        var best = null;
        for (var start = line - 1; start < end; start += 1) {
          var previous = states[line - 1].get(start);
          if (!previous) continue;
          var length = end - start;
          var score = previous.score + Math.pow(length - targetLength, 2);
          if (length === 1) score += 120;
          if (line === lineCount && length <= 2) score += 45;
          if (isCjk && start > 0 && !punctuation.test(units[start - 1])) score += 4;
          var candidate = { score: score, breaks: previous.breaks.concat([end]) };
          if (!best || candidate.score < best.score) best = candidate;
        }
        if (best) current.set(end, best);
      }
    }
    var result = states[lineCount].get(units.length);
    if (!result) return raw;
    var rows = [];
    var begin = 0;
    result.breaks.forEach(function (at) {
      rows.push(units.slice(begin, at).join(isCjk ? "" : " "));
      begin = at;
    });
    return rows.filter(Boolean).join("\n");
  }

  // ---------------------------------------------------------------------------
  // 像素感知均衡断行（2026-10-14）
  //
  // 为什么加：字符数均衡（上面的 formatTranslationForOriginalLines）只解决「行数对」，
  // 不解决三件事 ——
  // 1. 行数 = 1 的气泡完全不参与（全靠 CSS 贪心换行 → 末行一两个字）；
  // 2. 按**字数**均衡，不是按**渲染宽度**均衡（CJK 标点/英数字宽度不同，实际仍不均）；
  // 3. 断点可以落在**词中间**（用户截图：「讨｜厌它」被劈成两行）。
  //
  // 这一层用「分词 + 实测宽度 + 动态规划」替换贪心：断点只在词边界，标点优先，
  // 行首/行尾禁则，且每行宽度不超过容器可用宽度。
  // ---------------------------------------------------------------------------

  /** 行首不能出现的收尾标点（会挂在前一行末尾）。 */
  var BREAK_CLOSING_PUNCT = /[。，、！？；：）］｝」』〉》’”…‥・,!?;:)\]}'"]/;
  /** 行尾不能出现的开引/开括号（会挂到下一行开头）。 */
  var BREAK_OPENING_PUNCT = /[（［｛「『〈《“‘〔【(\[{]/;
  /** 断点落在标点之后是「自然断点」：给折扣，优先在标点后断行。 */
  var BREAK_PUNCT_BONUS = 60;
  /** 行首出现收尾标点 / 行尾出现开括号：罚到几乎不可能（除非无解）。 */
  var BREAK_FORBIDDEN_PENALTY = 600;
  /** 单单元成行（一个词/一个字占一行）：丑，罚分。 */
  var BREAK_SINGLE_UNIT_PENALTY = 120;
  /** 末行太短（≤2 字符）：丑，罚分。 */
  var BREAK_SHORT_LAST_PENALTY = 45;
  /** 超宽（行宽超过可用宽度）：尽量别发生；实在无解时允许（CSS 会再折，字号拟合兜底）。 */
  var BREAK_OVERFLOW_WEIGHT = 8;
  var BREAK_OVERFLOW_FLAT = 400;
  /** 均衡断行最多支持几行（与字符数 DP 的上限一致）。 */
  var BREAK_MAX_LINES = 8;
  /**
   * `.mt-bubble` 的水平内边距（em，见 OVERLAY_CSS 的 `padding:0.12em 0.15em`）。
   *
   * 0.34 → 0.15（2026-11-20）：排版框的宽度现在**就是原文字形框**（见
   * `WebtoonImageTranslator.LAYOUT_FIT_MAX_WIDTH_RATIO`），原文字符宽度已经含在框里，
   * 再挖 0.34em×2 的边距等于白丢 0.68 个字位 —— 3 行的译文就因此多折成 4 行，
   * 用户口径是「行数尽量和原图一样」。译文比原文字号大 8%，本来就多占 8% 宽度，
   * 边距必须让位给字位。
   */
  var BUBBLE_PADDING_X_EM = 0.15;
  /** CJK 字符判定（含假名/谚文），用于「超宽单元拆字」。 */
  var CJK_CHAR_RE = /[\u3400-\u9fff\u3040-\u30ff\uac00-\ud7af]/;
  /** 省略号字符（2026-11-22 用户反馈「省略号太长了，占据了两行」）：连续省略号是
   * 一个**不可拆**的整体 —— 断在两个 … 之间会把省略号劈成上下两行。 */
  var ELLIPSIS_CHAR_RE = /[‥…⋯]/;
  var ELLIPSIS_RUN_RE = /[‥…⋯]{2,}/;

  /**
   * 合并分词结果里的「连续省略号」为一个单元（纯函数，可单测）。
   * Intl.Segmenter 与退化分词都可能把 … 逐个切开；断行 DP/贪心在单元之间选断点，
   * 不合并就会出现「…｜…」这种断点。
   */
  function mergeEllipsisRuns(units) {
    if (!units || units.length < 2) return units;
    var result = [];
    for (var i = 0; i < units.length; i += 1) {
      var unit = units[i];
      var last = result[result.length - 1];
      if (last && ELLIPSIS_CHAR_RE.test(last.text) && ELLIPSIS_CHAR_RE.test(unit.text) &&
        !last.sepAfter && !unit.sepAfter) {
        last = {
          text: last.text + unit.text,
          sepAfter: unit.sepAfter || "",
          wordLike: last.wordLike && unit.wordLike
        };
        result[result.length - 1] = last;
        continue;
      }
      result.push(unit);
    }
    return result;
  }

  /**
   * 译文文本：给**连续省略号**的字符之间插入 WORD JOINER（U+2060，零宽、不可断）——
   * 即使断行交给浏览器自然折行（MTBREAK keep-dom-lines 路径），也不能把 …… 劈到两行。
   * 用纯文本插入而不是 nowrap span：三条渲染链路 + 测试桩都走 textContent 契约。
   *
   * ⚠️ 2026-11-23 实测：**WJ 在真机 WebView 里挡不住这种换行** —— 真机 DOM 文本确实是
   * `哇…⁠…这`（WJ 在），Chromium 照样在两个 … 之间断行。所以它只是「文本层没有副作用
   * 的标记」，真正拦住断点的是 [writeBubbleContent] 里的 nowrap 片段。
   */
  function ellipsisGuardedText(text) {
    return String(text || "").replace(ELLIPSIS_RUN_RE, function (run) {
      return Array.from(run).join("\u2060");
    });
  }

  /** 连续省略号（允许夹 WJ）：内容写入时把每一串包成不可断片段。 */
  var ELLIPSIS_RUN_SPLIT_RE = /[‥…⋯](?:\u2060?[‥…⋯])+/g;

  /**
   * 把译文写进内容层：连续省略号包成 `<span style="white-space:nowrap">`。
   *
   * 为什么必须做成不可断片段（2026-11-23，用户「哇只显示一半 / 省略号未合并」）：
   * `……` 是两个独立字符，浏览器在 CJK 下允许在中间换行。可选宽度里「最小的、行数对」
   * 的那一档偏偏就断在中间 —— 真机 `哇……这` 63.6px 宽排出「哇…｜…这」，行尾甩两个点、
   * 行首再挂两个点。WJ 拦不住（见 [ellipsisGuardedText]），靠「宽度二分时避开这个断点」
   * 也不行（探针与真实字形度量有 ±1 字误差）。包成 nowrap 后**浏览器自己在任何宽度下都
   * 不会**把这一串拆开：宽度不够时横向溢出判据（`scrollWidth > clientWidth`）会先拦下，
   * 字号/宽度拟合自然往「整串放得下」的那一档走。
   */
  function writeBubbleContent(contentEl, text) {
    var raw = ellipsisGuardedText(text);
    if (typeof document === "undefined" || !document.createTextNode) {
      contentEl.textContent = raw;
      return;
    }
    contentEl.textContent = "";
    ELLIPSIS_RUN_SPLIT_RE.lastIndex = 0;
    var last = 0;
    var match = ELLIPSIS_RUN_SPLIT_RE.exec(raw);
    while (match) {
      if (match.index > last) contentEl.appendChild(document.createTextNode(raw.slice(last, match.index)));
      var span = document.createElement("span");
      span.style.whiteSpace = "nowrap";
      span.textContent = match[0];
      contentEl.appendChild(span);
      last = match.index + match[0].length;
      match = ELLIPSIS_RUN_SPLIT_RE.exec(raw);
    }
    if (last < raw.length) contentEl.appendChild(document.createTextNode(raw.slice(last)));
  }

  /** 译文内容统一从这里写入：硬断行（\n）+ 省略号不可断片段一起生效。 */
  function setBubbleContent(contentEl, text) {
    if (!contentEl) return;
    writeBubbleContent(contentEl, text);
  }

  /**
   * 内容层里有没有**某个省略号串被折成了两行**（2026-11-23，真机 `哇…｜…这`）。
   *
   * 写进 DOM 的每一串省略号都是 `<span style="white-space:nowrap">`（见
   * [writeBubbleContent]），正常情况下一串绝不可能跨行 —— 这个函数因此只在
   * 「nowrap 没生效 / 被外部样式覆盖」时才会返回 true，是回归哨兵而不是主判据：
   * 验收测试与复现台拿它断言「省略号没有被劈开」，真机日志不必每条都跑。
   */
  function probeSplitsEllipsis(node) {
    var inner = node && node.firstElementChild;
    if (!inner || !inner.childNodes) return false;
    var kids = inner.childNodes;
    for (var k = 0; k < kids.length; k += 1) {
      var piece = kids[k];
      if (piece.nodeType !== 1) continue;
      var rects = piece.getClientRects ? piece.getClientRects() : null;
      if (!rects || rects.length < 2) continue;
      var firstTop = rects[0].top;
      for (var i = 1; i < rects.length; i += 1) {
        if (Math.abs(rects[i].top - firstTop) > 1) return true;
      }
    }
    return false;
  }


  /**
   * 分词（Intl.Segmenter，词典分词）：返回 `[{text, sepAfter, wordLike}]`。
   * 段后空白挂到前一段（`sepAfter=" "`）；不支持 Segmenter 的旧 WebView 退化为
   * 「拉丁按空格切词 + CJK/标点逐字」——不强求精度，只求断点不落在词中间。
   */
  function segmentTextForBreaking(text) {
    var raw = String(text || "");
    var units = [];
    var segmenter = null;
    try {
      if (typeof Intl !== "undefined" && typeof Intl.Segmenter === "function") {
        segmenter = new Intl.Segmenter(undefined, { granularity: "word" });
      }
    } catch (err) {
      segmenter = null;
    }
    if (segmenter) {
      try {
        var segments = segmenter.segment(raw);
        for (var segment of segments) {
          if (/^\s+$/.test(segment.segment)) {
            if (units.length > 0 && !units[units.length - 1].sepAfter) {
              units[units.length - 1].sepAfter = " ";
            }
            continue;
          }
          units.push({
            text: segment.segment,
            sepAfter: "",
            wordLike: segment.isWordLike === true
          });
        }
        return mergeEllipsisRuns(units);
      } catch (err) {
        units = [];
      }
    }
    var buffer = "";
    var flush = function () {
      if (buffer) {
        units.push({ text: buffer, sepAfter: "", wordLike: true });
        buffer = "";
      }
    };
    Array.from(raw).forEach(function (ch) {
      if (/\s/.test(ch)) {
        flush();
        if (units.length > 0 && !units[units.length - 1].sepAfter) {
          units[units.length - 1].sepAfter = " ";
        }
        return;
      }
      if (CJK_CHAR_RE.test(ch) || BREAK_CLOSING_PUNCT.test(ch) || BREAK_OPENING_PUNCT.test(ch)) {
        flush();
        units.push({ text: ch, sepAfter: "", wordLike: CJK_CHAR_RE.test(ch) });
        return;
      }
      buffer += ch;
    });
    flush();
    return mergeEllipsisRuns(units);
  }

  /** 单元有效宽度 = 文本宽 + 段后空白宽（换行时行尾空格会被 CSS 折叠，这里略微保守）。 */
  function unitWidths(units, measure) {
    return units.map(function (unit) {
      return Number(measure(unit.text + (unit.sepAfter || ""))) || 0;
    });
  }

  /** 单个 CJK 单元比一行还宽（长词/无标点长串）时拆成单字，否则 DP 只能让它超宽。 */
  function splitOverwideUnits(units, maxWidthPx, measure) {
    var result = [];
    units.forEach(function (unit) {
      var width = Number(measure(unit.text + (unit.sepAfter || ""))) || 0;
      // 省略号**不拆**（2026-11-23 用户「省略号未合并、排版不美观」）：`mergeEllipsisRuns`
      // 刚把 `……` 合成一个单元，这里再拆回去等于白合并 —— DP 立刻能在两个点之间落断点，
      // 排出来就是「…」/「…」上下两行（用户截图里那种散落的点）。宁可让这一单元略超宽
      // （浏览器会在必要时自己折），也不要主动把它劈开。
      if (width <= maxWidthPx || !CJK_CHAR_RE.test(unit.text) || ELLIPSIS_CHAR_RE.test(unit.text)) {
        result.push(unit);
        return;
      }
      var chars = Array.from(unit.text);
      chars.forEach(function (ch, index) {
        result.push({
          text: ch,
          sepAfter: index === chars.length - 1 ? (unit.sepAfter || "") : "",
          wordLike: false
        });
      });
    });
    return result;
  }

  /** 贪心换行需要几行（用于「保持当前行数」——重排后行数变了会让字号拟合失效）。 */
  function greedyLineCount(units, widths, maxWidthPx) {
    if (!units || units.length === 0) return 0;
    var lines = 1;
    var used = 0;
    for (var i = 0; i < units.length; i += 1) {
      var width = widths[i];
      if (used > 0 && used + width > maxWidthPx) {
        lines += 1;
        used = width;
      } else {
        used += width;
      }
    }
    return lines;
  }

  /** `dataset` 里的原文行宽（逗号分隔）→ 数值数组；坏值返回 null。 */
  function parseLineWidthRatios(value) {
    var text = String(value || "").trim();
    if (!text) return null;
    var parts = text.split(",");
    var values = [];
    for (var i = 0; i < parts.length; i += 1) {
      var number = Number(parts[i]);
      if (!isFinite(number) || number <= 0) return null;
      values.push(number);
    }
    return values.length ? values : null;
  }

  /** 原文行宽比例是否可用（长度必须 = 行数，且都 > 0）。 */
  function sanitizeLineWidthRatios(values, lines) {
    if (!values || !values.length || values.length !== lines || lines <= 1) return null;
    var sum = 0;
    for (var i = 0; i < values.length; i += 1) {
      var value = Number(values[i]);
      if (!isFinite(value) || value <= 0) return null;
      sum += value;
    }
    return sum > 0 ? values : null;
  }

  /**
   * 劣质比例守卫（2026-11-19，与 Kotlin BalancedLineBreaker.hasFeasibleTargets 同权重）：
   * OCR 在光晕/描边字上经常多切出窄条行框，宽度比例里会混进「只装得下一两个字」的
   * 细条 —— DP 代价是像素平方级，为贴目标会把一两个字硬挤成一行（真机案例：
   * 「别说搏斗的痕迹，连逃跑的痕迹都没有。」的「连」孤行）。任一行目标宽度装不下
   * 1.5 个平均单元，整组比例放弃，退回贪心 + 末行孤字修正。
   */
  function hasFeasibleLineTargets(ratios, widths) {
    if (!ratios || !ratios.length || !widths || !widths.length) return false;
    var total = 0;
    for (var i = 0; i < widths.length; i += 1) total += widths[i];
    var ratioSum = 0;
    for (var r = 0; r < ratios.length; r += 1) ratioSum += Number(ratios[r]);
    if (!(total > 0) || !(ratioSum > 0)) return false;
    var minTarget = (total / widths.length) * 1.5;
    for (var t = 0; t < ratios.length; t += 1) {
      if (total * Number(ratios[t]) / ratioSum < minTarget) return false;
    }
    return true;
  }

  /**
   * 贪心填行 + **末行孤字修正**（纯函数）：每行填到可用宽度，末行只有 1~2 个单元时
   * 从上一行挪一个下来（挪完不超宽才挪）。行数必须正好 [lines]，否则返回 null。
   *
   * 2026-11-04 用户：「排版太均匀，不好看」。固定总宽时 DP 的 Σ(行宽 − 目标)²
   * 最优解就是等宽 —— 所以要有一条真正参差的路径。
   */
  function greedyWithOrphanFix(units, widths, lines, maxWidthPx) {
    var rows = [];
    var current = [];
    var used = 0;
    for (var i = 0; i < units.length; i += 1) {
      var width = widths[i];
      if (used > 0 && used + width > maxWidthPx) {
        rows.push(current);
        current = [];
        used = 0;
      }
      current.push(i);
      used += width;
    }
    if (current.length) rows.push(current);
    if (rows.length !== lines) return null;
    var last = rows[rows.length - 1];
    if (rows.length >= 2 && last.length <= 2) {
      var previous = rows[rows.length - 2];
      if (previous.length >= 2) {
        var moved = previous[previous.length - 1];
        var lastWidth = widths[moved];
        for (var j = 0; j < last.length; j += 1) lastWidth += widths[last[j]];
        if (lastWidth <= maxWidthPx) {
          previous.pop();
          last.unshift(moved);
        }
      }
    }
    return rows.map(function (row) {
      var text = "";
      row.forEach(function (index) {
        text += units[index].text + (units[index].sepAfter || "");
      });
      return text.replace(/\s+$/, "");
    });
  }

  /**
   * 断行（纯函数，可单测）：把 [units] 断成恰好 [lineCount] 行。
   *
   * - 给了原文行宽比例 [lineWidthRatios]：DP 的每行目标宽度按比例分配，
   *   译文模仿原文的「短-长-中」形状；
   * - 没给：**贪心 + 末行孤字修正**；贪心凑不出目标行数时退回等分 DP（老行为兜底）。
   *
   * DP 代价 = Σ(行宽 − 目标行宽)² + 单单元成行罚 + 末行过短罚 + 超宽重罚
   *          − 标点后断行折扣（≥0）+ 行首收尾标点/行尾开括号重罚。
   * 无解（装不下、单元数不够）返回 null —— 调用方保持原文本，不赌。
   */
  function breakBalancedLines(units, widths, lineCount, maxWidthPx, lineWidthRatios) {
    var n = units.length;
    var lines = Math.max(1, Math.min(BREAK_MAX_LINES, Math.round(Number(lineCount) || 1)));
    if (n === 0 || lines <= 1 || n < lines) return null;
    var ratios = sanitizeLineWidthRatios(lineWidthRatios, lines);
    if (ratios && !hasFeasibleLineTargets(ratios, widths)) ratios = null;
    if (!ratios) {
      var greedy = greedyWithOrphanFix(units, widths, lines, maxWidthPx);
      if (greedy) return greedy;
    }
    var prefix = new Array(n + 1);
    prefix[0] = 0;
    for (var i = 0; i < n; i += 1) prefix[i + 1] = prefix[i] + widths[i];
    var total = prefix[n];
    var ratioSum = 0;
    if (ratios) {
      for (var r = 0; r < ratios.length; r += 1) ratioSum += Number(ratios[r]);
    }
    var targets = new Array(lines);
    for (var t = 0; t < lines; t += 1) {
      targets[t] = ratios && ratioSum > 0
        ? Math.min(maxWidthPx, Math.max(1, total * Number(ratios[t]) / ratioSum))
        : total / lines;
    }
    var INF = 1e12;

    var cost = [];
    var back = [];
    for (var k = 0; k <= lines; k += 1) {
      cost.push(new Array(n + 1).fill(INF));
      back.push(new Array(n + 1).fill(-1));
    }
    cost[0][0] = 0;
    for (var line = 1; line <= lines; line += 1) {
      // 第 line 行至少得有 line 个单元；后面还要留 (lines - line) 个单元。
      for (var end = line; end <= n - (lines - line); end += 1) {
        var best = INF;
        var bestStart = -1;
        for (var start = line - 1; start < end; start += 1) {
          var previous = cost[line - 1][start];
          if (previous >= INF) continue;
          var width = prefix[end] - prefix[start];
          var target = targets[line - 1];
          var lineCost = previous + Math.pow(width - target, 2);
          if (width > maxWidthPx) {
            lineCost += Math.pow(width - maxWidthPx, 2) * BREAK_OVERFLOW_WEIGHT + BREAK_OVERFLOW_FLAT;
          }
          var unitsOnLine = end - start;
          var firstText = units[start].text;
          var lastText = units[end - 1].text;
          if (unitsOnLine === 1) lineCost += BREAK_SINGLE_UNIT_PENALTY;
          if (end === n && unitsOnLine <= 2) lineCost += BREAK_SHORT_LAST_PENALTY;
          if (BREAK_CLOSING_PUNCT.test(firstText.charAt(0))) lineCost += BREAK_FORBIDDEN_PENALTY;
          if (BREAK_OPENING_PUNCT.test(lastText.charAt(lastText.length - 1))) lineCost += BREAK_FORBIDDEN_PENALTY;
          if (BREAK_CLOSING_PUNCT.test(lastText.charAt(lastText.length - 1))) lineCost -= BREAK_PUNCT_BONUS;
          if (lineCost < best) {
            best = lineCost;
            bestStart = start;
          }
        }
        cost[line][end] = best;
        back[line][end] = bestStart;
      }
    }
    if (cost[lines][n] >= INF) return null;
    var rows = new Array(lines);
    var cursor = n;
    for (var rowIndex = lines; rowIndex >= 1; rowIndex -= 1) {
      var startIndex = back[rowIndex][cursor];
      if (startIndex < 0) return null;
      var row = "";
      for (var index = startIndex; index < cursor; index += 1) {
        row += units[index].text + (units[index].sepAfter || "");
      }
      rows[rowIndex - 1] = row.replace(/\s+$/, "");
      cursor = startIndex;
    }
    return rows;
  }

  /** 对「已有换行的文本」按可用宽度数实际行数（每段各算一次贪心换行）。 */
  function countGreedyLines(text, maxWidthPx, measure, tokenize) {
    var raw = String(text || "");
    if (!raw || !(maxWidthPx > 0)) return 0;
    var total = 0;
    raw.split("\n").forEach(function (segment) {
      var trimmed = segment.trim();
      if (!trimmed) return;
      var units = (tokenize || segmentTextForBreaking)(trimmed);
      if (!units || units.length === 0) return;
      total += greedyLineCount(units, unitWidths(units, measure), maxWidthPx);
    });
    return total;
  }

  /**
   * 组合入口：分词 → 测宽 → DP → 用 `\n` 连接。
   * @param {string} text 归一空白后的译文（不允许已含 `\n`）
   * @param {number} lineCount 目标行数（调用方按「当前渲染行数」给）
   * @param {number} maxWidthPx 可用宽度（内容宽 = 盒子宽 − 左右内边距）
   * @param {function(string):number} measure 文本宽度测量
   * @param {function(string):Array} [tokenize] 分词（测试可注入）
   * @returns {string|null} 断好的文本；不行返回 null（调用方保持原文本）
   */
  function formatBalancedLines(text, lineCount, maxWidthPx, measure, tokenize, lineWidthRatios) {
    // 2026-11-22：先清 CJK 邻接空格再分词 —— 这些空格不是词界，留着会把「什 么事」
    // 切成假词界、还会被 sepAfter 原样画进行中（与 Kotlin BalancedLineBreaker 同口径）。
    var raw = stripCjkJoinerSpaces(String(text || "").replace(/\s+/g, " ")).trim();
    var lines = Math.round(Number(lineCount) || 0);
    if (!raw || lines <= 1 || lines > BREAK_MAX_LINES || raw.indexOf("\n") >= 0) return null;
    if (!(maxWidthPx > 0) || typeof measure !== "function") return null;
    var units = (tokenize || segmentTextForBreaking)(raw);
    if (!units || units.length <= lines) return null;
    units = splitOverwideUnits(units, maxWidthPx, measure);
    var rows = breakBalancedLines(
      units,
      unitWidths(units, measure),
      lines,
      maxWidthPx,
      lineWidthRatios
    );
    if (!rows) return null;
    return rows.join("\n");
  }

  /** canvas 测量缓存（同一字号只用一套 font 串）。 */
  var measureCanvasContext = null;

  /**
   * bg=none（旁白/拟声词）的横向裕量。
   *
   * ⚠️ 1.25 → **1.0**（2026-11-20 用户口径）：「**旁白就尽量收紧**」。
   *
   * 历史：2026-11-19 因为 ML Kit 对光晕/描边字的框宽量偏小（≈84%），设了 25% 裕量，
   * 让文字可以溢出到补片两侧。代价是折行位置被放宽 —— 模拟器现场那条旁白
   * 原文 3 行「전투 흔적은 고사하고 / 도주의 흔적조차 / 없다.」被排成 2 行，
   * 用户：「这个旁白就感觉没有收紧，行数也不一样」。
   *
   * 现在 1.0：拟合宽度 = 框宽本身，内容层 100% 宽、左右 margin 0（依然是严格居中）。
   * 旁白没有气泡可以借空间，收紧 + 行数对齐原文优先于「不让字变小」。
   */
  var FIT_NONE_WIDTH_SLACK = 1.0;
  /** 旁白均分断行时的宽度余量：抵消 canvas 量宽与 DOM 排版的「一字」误差。 */
  var NARRATION_BREAK_SAFETY = 0.94;

  // ---------------------------------------------------------------------------
  // 行距（2026-11-20 用户「这个行距不是定值吧」）
  //
  // 在此之前行距是**一个**写死的 CSS 常量：`.mt-bubble-content{line-height:1.48}`，
  // 整本书每一页每一条气泡都一个值。用户看出来了 —— 原文的行距/字高比例随作品和字号
  // 变，写死必然「有的对、有的挤、有的松」。
  //
  // 现在宿主逐气泡实测「原文行距 ÷ 原文单行字高」下发（`line_spacing_ratio`），
  // 这里直接当 CSS 行距乘数用。为什么可以直接用：
  //   译文字号 F = 1.08 × 原文字高，CSS 行距 = F × line-height，
  //   要让「译文的行距 / 原文字高」也等于 1.08 × 原文比例 ⇒ line-height = 原文比例。
  // 真机核对（模拟器韩漫页，6 条气泡）：原文 1.03 / 1.22 / 1.23 / 1.25 / 1.25 / 1.33，
  // 旧常量 1.48 让 4 行的块比原文高 19%，高度约束又反过来把字号压到 76% ——
  // 用户看到的「行距不对」和「字号小了」是同一个根因。
  // ---------------------------------------------------------------------------
  /** 没量到原文行距时的默认行距乘数 = 上面那批实测的中位数。 */
  var DEFAULT_LINE_HEIGHT = 1.25;
  var LINE_HEIGHT_MIN = 0.95;
  var LINE_HEIGHT_MAX = 1.90;

  /**
   * 原文「行距 ÷ 字高」→ CSS `line-height` 乘数（纯函数，可单测）。
   *
   * @param {number} ratio 宿主实测值；0 / 非法 / 离谱 → 返回 [DEFAULT_LINE_HEIGHT]。
   */
  function resolveSourceLineHeight(ratio) {
    var value = Number(ratio);
    if (!(value > 0) || !isFinite(value)) return DEFAULT_LINE_HEIGHT;
    if (value < LINE_HEIGHT_MIN) return LINE_HEIGHT_MIN;
    if (value > LINE_HEIGHT_MAX) return LINE_HEIGHT_MAX;
    return Math.round(value * 100) / 100;
  }

  /** 节点当前生效的行距乘数（没设过就是默认值；用于量行数时折算行高）。 */
  function nodeLineHeight(node) {
    var raw = node && node.style ? parseFloat(node.style.getPropertyValue("--mt-line-height")) : 0;
    return raw > 0 ? raw : DEFAULT_LINE_HEIGHT;
  }

  /**
   * 文本宽度测量（px）。canvas `measureText` 优先；不可用时按字宽估算兜底
   * （CJK ≈ 1em，其余 ≈ 0.55em）——估算只影响均衡与断点选择，硬约束由字号拟合兜底。
   */
  function measureTextPx(text, fontSizePx, node) {
    var value = String(text || "");
    if (!value) return 0;
    try {
      if (!measureCanvasContext && typeof document !== "undefined" && document.createElement) {
        var canvas = document.createElement("canvas");
        measureCanvasContext = canvas && canvas.getContext ? canvas.getContext("2d") : null;
      }
      if (measureCanvasContext) {
        var weight = String((node && node.dataset && node.dataset.mtFontWeight) || "500");
        var family = "\"Source Han Sans SC\",\"Noto Sans SC\",\"Noto Sans CJK SC\",sans-serif";
        try {
          var style = node && typeof getComputedStyle === "function" ? getComputedStyle(node) : null;
          if (style && style.fontFamily) family = String(style.fontFamily);
        } catch (err) {
          // 拿不到就用默认字体族（宽度略有出入，不影响断点决策的大局）。
        }
        measureCanvasContext.font = weight + " " + fontSizePx + "px " + family;
        var measured = Number(measureCanvasContext.measureText(value).width) || 0;
        // halt 标点挤压修正（2026-11-19）：canvas 的 font 简写带不上
        // fontFeatureSettings，居中节点渲染时全角标点按半宽（halt），canvas 却按
        // 全宽测 —— 每个全角标点多算 0.5em，短句（真机：「净化。」）被宽度约束
        // 压小一号。node 的 computed style 里带 halt 时按半宽扣回。
        try {
          var mStyle = node && typeof getComputedStyle === "function" ? getComputedStyle(node) : null;
          if (mStyle && String(mStyle.fontFeatureSettings || "").indexOf("halt") >= 0) {
            var punctCount = (value.match(/[。，、！？；：…‥]/g) || []).length;
            measured -= punctCount * 0.5 * fontSizePx;
          }
        } catch (haltErr) {
          // 修正失败按全宽算（保守，只会偏小字号不会溢出）。
        }
        return measured > 0 ? measured : 0;
      }
    } catch (err) {
      measureCanvasContext = null;
    }
    var width = 0;
    Array.from(value).forEach(function (ch) {
      width += CJK_CHAR_RE.test(ch) ? fontSizePx : fontSizePx * 0.55;
    });
    return width;
  }

  /**
   * 就地重排一个文字节点（在字号拟合之后调用）。
   *
   * 约束「重排前后行数不变」：行数变 = 文字块高度变 = 刚拟合好的字号失效。
   * 断点用词边界 + 标点禁则；断不开（无解/竖排/跨图固定字号）就什么都不做。
   * 幂等：同一 (原文, 宽, 字号) 只算一次；宽度/字号变化时按**原文**重算。
   *
   * @param {number} [expectedLines] 探针（DOM 真实排版）为这版字号/宽度定下的行数
   *   （2026-11-21）。canvas 测宽与 DOM 布局有亚像素差 —— 模拟器现场：内容宽
   *   113.98px 时 canvas 量「要不要去看」= 114.0px 判 4 行，DOM 实际排 3 行。
   *   以 canvas 行数为准会写死 4 行硬断行（用户看到的「放宽了还是 4 行」）。
   *   给了 expectedLines 且与 canvas 贪心不一致时**不写硬断行**，把内容还原成
   *   原文让 DOM 在真实宽度上自然折行（行数已由探针证实）。
   */
  function rebalanceTextNode(node, widthPx, fontSizePx, expectedLines) {
    if (!node || !node.dataset || !node.classList) return;
    if (node.classList.contains("mt-jp-vertical")) return;
    if (Number(node.dataset.fixedFontPercent) > 0 || node.dataset.stitchOverflow === "true") return;
    var raw = node.dataset.translated || "";
    var content = node.querySelector ? node.querySelector(".mt-bubble-content") : null;
    if (!raw || !content || !(widthPx > 8) || !(fontSizePx > 0)) return;
    var expected = Number(expectedLines) || 0;
    var key = raw + "|" + Math.round(fontSizePx * 10) + "|" + Math.round(widthPx) + "|" + expected;
    if (node.dataset.mtRebalanceKey === key) return;
    node.dataset.mtRebalanceKey = key;
    var measure = function (text) { return measureTextPx(text, fontSizePx, node); };
    var contentWidth = Math.max(8, widthPx - 2 * BUBBLE_PADDING_X_EM * fontSizePx);
    var current = String(content.textContent || "");
    var lineCount = countGreedyLines(current, contentWidth, measure);
    if (lineCount <= 1) return;
    // 探针行数与 canvas 贪心不一致 → 以探针为准：撤掉上一版的硬断行，交给 DOM
    // 自然折行（canvas 的亚像素误差不该覆盖真实排版结果）。省略号 nowrap 保护
    // （setBubbleContent）仍要生效 —— 自然折行也不能把 …… 劈到两行。
    if (expected > 0 && expected !== lineCount) {
      if (current !== raw) setBubbleContent(content, raw);
      console.log(
        "MTBREAK keep-dom-lines bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
          " canvasLines=" + lineCount + " probeLines=" + expected +
          " width=" + Math.round(contentWidth)
      );
      return;
    }
    // 有原文逐行宽度就按原文形状分配目标行宽；没有走贪心（不再拉平成一样宽）。
    var lineWidths = parseLineWidthRatios(node.dataset.sourceLineWidths);

    // 渲染后校验（2026-11-19）：canvas measureText 与 DOM 实际排版存在 1 字级误差
    // （回退字体/字形成形差异），重排好的行放进真实盒子可能**再被软换行** ——
    // 真机案例：重排出「别说搏斗的痕迹，就|连逃跑的痕迹都|没有。」3 行，首行实际
    // 超宽 1 字，「就」被浏览器挤下来单占一行（用户看到的孤字）。设进 DOM 后量
    // 实际渲染行数，超了就按 88% 内容宽收缩重排一次，仍超则回滚贪心排版。
    // （Kotlin 链路用 StaticLayout/Paint 测宽与渲染同引擎，不存在此误差，无需校验。）
    var contentStyle = typeof getComputedStyle === "function" ? getComputedStyle(content) : null;
    var lineHeightPx = contentStyle ? parseFloat(contentStyle.lineHeight) || 0 : 0;
    function renderedLineCount() {
      if (!(lineHeightPx > 0)) return lineCount;
      var padY = (parseFloat(contentStyle.paddingTop) || 0) + (parseFloat(contentStyle.paddingBottom) || 0);
      return Math.max(1, Math.round((content.scrollHeight - padY) / lineHeightPx));
    }
    function tryApply(width) {
      var candidate = formatBalancedLines(raw, lineCount, width, measure, null, lineWidths);
      if (!candidate || candidate === current) return false;
      if (countGreedyLines(candidate, width, measure) !== lineCount) return false;
      setBubbleContent(content, candidate);
      return renderedLineCount() <= lineCount;
    }

    var appliedWidth = contentWidth;
    if (!tryApply(contentWidth)) {
      setBubbleContent(content, current);
      var shrunkWidth = Math.max(8, Math.floor(contentWidth * 0.88));
      if (!tryApply(shrunkWidth)) {
        setBubbleContent(content, current);
        return;
      }
      appliedWidth = shrunkWidth;
    }
    console.log(
      "MTBREAK rebalance bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
        " lines=" + lineCount + " width=" + Math.round(appliedWidth) +
        " text=" + String(content.textContent).replace(/\n/g, "⏎").slice(0, 40)
    );
  }

  /**
   * 竖排判定：原文含韩文/拉丁且不像日文 → 横排；日文且高宽比 ≥ 0.82 → 竖排；
   * OCR 明确给出 vertical=true 时直接竖排（宽扁气泡不会被误转，writing-mode 不涉及旋转）。
   */  function shouldUseVerticalLayout(bubble, displayText) {
    if (bubble.vertical === true) return true;
    var originalText = String(bubble.original_text || "").trim();
    if (originalText && /[\uac00-\ud7afA-Za-z]/.test(originalText) && !looksLikeJapaneseText(originalText)) {
      return false;
    }
    if (!looksLikeJapaneseText(originalText)) return false;
    if (!looksLikeCjkText(displayText)) return false;
    var hPercent = Number(bubble.h) || 0;
    var wPercent = Number(bubble.w) || 1;
    return hPercent / Math.max(wPercent, 0.1) >= 0.82;
  }

  /** 译文永远以原文字块中心为锚点（translate(-50%,-50%) rotate(θ)），不继承左上角。 */
  function applyAnchorStyle(node, options) {
    var x = Number(options.x) || 0;
    var y = Number(options.y) || 0;
    var w = Math.max(0, Number(options.w) || 0);
    var h = Math.max(0, Number(options.h) || 0);
    var angle = Number(options.rotation) || 0;
    var unit = options.unit || "%";
    var allowVerticalOverflow = options.allowVerticalOverflow === true;
    var centerX = x + w / 2;
    var centerY = y + h / 2;
    var anchorCenterY = allowVerticalOverflow || unit !== "%" ? centerY : clamp(centerY, 0, 100);
    node.style.left = centerX + unit;
    node.style.top = anchorCenterY + unit;
    node.style.transformOrigin = "center center";
    node.style.setProperty("--mt-base-transform", "translate(-50%, -50%) rotate(" + angle.toFixed(2) + "deg)");
  }

  // ---------------------------------------------------------------------------
  // 清理图贴图数学（target-resolve.js getCleanedPatchStyle 同口径）
  // ---------------------------------------------------------------------------

  function normalizeFillBox(value, allowVerticalOverflow) {
    if (!value || typeof value !== "object") return null;
    var rawX = Number(value.x != null ? value.x : value.left);
    var rawY = Number(value.y != null ? value.y : value.top);
    var rawW = Number(value.w != null ? value.w : value.width);
    var rawH = Number(value.h != null ? value.h : value.height);
    if (![rawX, rawY, rawW, rawH].every(Number.isFinite) || rawW <= 0 || rawH <= 0) return null;
    var box = {
      x: clamp(rawX, 0, 100),
      y: allowVerticalOverflow ? rawY : clamp(rawY, 0, 100),
      w: clamp(rawW, 0, 100),
      h: clamp(rawH, 0, 100)
    };
    return box.w > 0 && box.h > 0 ? box : null;
  }

  /**
   * 整页清理图 → 单个气泡局部坐标：
   *   sizeX = 10000/box.w %，positionX = box.x/(100-box.w)×100 %
   * （CSS background-size/position 的百分比相对元素自身尺寸，公式已按此推导。）
   *
   * box 是**要贴出来的源区域**：默认就是气泡自身的框；清理图补丁另有源区域时
   * 传 cleaned_source_box，公式不变 —— 元素整块正好显示源区域那一块像素。
   */
  function getCleanedPatchStyle(sourceBox) {
    var box = normalizeFillBox(sourceBox) || { x: 0, y: 0, w: 100, h: 100 };
    var positionX = box.w < 100 ? box.x / (100 - box.w) * 100 : 0;
    var positionY = box.h < 100 ? box.y / (100 - box.h) * 100 : 0;
    return {
      sizeX: 10000 / box.w + "%",
      sizeY: 10000 / box.h + "%",
      positionX: positionX + "%",
      positionY: positionY + "%"
    };
  }

  // ---------------------------------------------------------------------------
  // 气泡节点（cover 投影 + text 层，lifecycle-bubble.js / renderer-cover.js 移植）
  // ---------------------------------------------------------------------------

  function resolveBubblePolygon(value, allowOverflow) {
    if (!Array.isArray(value) || value.length < 4) return null;
    var points = value.slice(0, 4).map(function (point) {
      var x = clamp(Number(point && point.x), 0, 100);
      var rawY = Number(point && point.y);
      var y = allowOverflow ? rawY : clamp(rawY, 0, 100);
      return Number.isFinite(x) && Number.isFinite(y) ? { x: x, y: y } : null;
    });
    return points.every(Boolean) ? points : null;
  }

  function resolveBubbleRotation(bubble) {
    var explicit = Number(bubble && bubble.rotation_deg);
    // 译文专用四边形优先（2026-11-21）：宿主的 `text_polygon` 是逐行拼出的梯形
    // （带透视），而 `polygon` 是盖板用的字形框；两者同源时宿主不下发 text_polygon。
    var candidates = [bubble && bubble.text_polygon, bubble && bubble.polygon];
    return sanitizeRenderRotationDeg(
      resolveTiltRotationDeg(explicit, candidates),
      Number(bubble && bubble.w) || 0,
      Number(bubble && bubble.h) || 0,
      bubble && bubble.vertical === true
    );
  }

  /**
   * 盖板框：优先用宿主算好的 `cover_box`（= 字形范围 + 几像素，**不含**排版外扩），
   * 否则退回倾斜 polygon 的外接框，最后才是 x/y/w/h（排版框）。
   */
  function resolveBubbleCoverBox(bubble) {
    var allowVerticalOverflow = bubble.stitch_overflow === true;
    var explicit = normalizeFillBox(bubble.cover_box, allowVerticalOverflow);
    if (explicit) return explicit;
    var polygon = resolveBubblePolygon(bubble.polygon, allowVerticalOverflow);
    if (polygon) return boundsOfPoints(polygon);
    return normalizeFillBox({ x: bubble.x, y: bubble.y, w: bubble.w, h: bubble.h }, allowVerticalOverflow);
  }

  /**
   * cover 节点：负责遮掉原文。
   * - solid：::before 填采样底色（范围 = 文字框 ∪ fill_box，再按 region_polygon 裁剪）；
   * - none：透明 + 整页清理图按贴图数学映射为局部背景（patch_url 直连时用 100% 铺满）；
   * - 拿不到清理图：保持透明（绝不画纯色补丁）。
   */
  function createCoverNode(bubble, index) {
    var allowVerticalOverflow = bubble.stitch_overflow === true;
    // 盖板用 cover_box（字形范围 + 几像素）；**不要**用 x/y/w/h —— 那是排版框，
    // 字形框每侧还外扩 15%，当盖板用就会「比文字大出 30%+」。
    var box = normalizeFillBox(bubble.cover_box, allowVerticalOverflow) ||
      normalizeFillBox({ x: bubble.x, y: bubble.y, w: bubble.w, h: bubble.h }, allowVerticalOverflow);
    if (!box) return null;
    var bgType = normalizeBgType(bubble.bg_type);
    var rotation = resolveBubbleRotation(bubble);
    var coverBubble = {
      x: box.x, y: box.y, w: box.w, h: box.h,
      bg_type: bgType, bg_color: bubble.bg_color,
      fill_box: bubble.fill_box, region_polygon: bubble.region_polygon,
      cleaned_source_box: bubble.cleaned_source_box,
      polygon: bubble.polygon, rotation_deg: rotation,
      stitch_overflow: allowVerticalOverflow, patch_url: bubble.patch_url,
      patch_box: bubble.patch_box,
      // §11 分片：是否为「全部落在捕获带内」，决定要不要叠整页清理图。
      __segmentAllInBand: bubble.__segmentAllInBand
    };
    var node = document.createElement("div");
    node.className = "mt-bubble mt-bg-" + bgType + " mt-cover-only";
    node.dataset.mtOverlay = "true";
    node.dataset.index = String(index);
    node.dataset.xPercent = String(box.x);
    node.dataset.yPercent = String(box.y);
    node.dataset.wPercent = String(box.w);
    node.dataset.hPercent = String(box.h);
    if (bgType === "solid" && coverBubble.bg_color) {
      // 只有实底气泡才允许出现纯色填充；复杂背景（none/transparent）绝不画纯色补丁，
      // 否则会出现「比没有遮罩更糟」的白色方块（§14 反模式）。
      node.style.setProperty("--mt-adaptive-bg", String(coverBubble.bg_color));
    }
    if (bgType === "none") {
      if (bubble.flat_cover === true) {
        // **不透明实底盖板**（2026-10-11 用户要求：「现在会有残影，不要这样的，而是用实体的
        // 背景遮挡」）。宿主在没有清理图纹理时（速度优先模式关闭「精细擦字」，或清理图建失败）
        // 直接下发 flat_cover：这里用采样出来的气泡底色铺一块 100% 不透明的底，原文一点不露。
        // 代价是背景纹理变成纯色 —— 这是「只要显示出来译文就行」的路线上明确接受的取舍；
        // 贴片/清理图那两条路保持原样（有纹理时仍然用纹理，老场景没有这个字段 → 行为不变）。
        node.dataset.coverFill = "flat";
        node.style.setProperty("--mt-adaptive-bg", String(bubble.bg_color || "rgba(255,255,255,0.96)"));
      } else if (coverBubble.patch_url) {
        // 跨图续排的擦字贴片：独立小图 100% 铺满补丁框（patch_box 在外层 clip 节点上）。
        node.style.setProperty("--mt-cleaned-image", maskCssValue(coverBubble.patch_url));
        node.style.setProperty("--mt-cleaned-size-x", "100%");
        node.style.setProperty("--mt-cleaned-size-y", "100%");
        node.style.setProperty("--mt-cleaned-position-x", "0");
        node.style.setProperty("--mt-cleaned-position-y", "0");
      } else {
        // 清理图补丁要映射的**源区域**：缺省就是气泡框自身。
        var sourceBox = normalizeFillBox(coverBubble.cleaned_source_box, allowVerticalOverflow) ||
          { x: box.x, y: box.y, w: box.w, h: box.h };
        var patch = getCleanedPatchStyle(sourceBox);
        node.style.setProperty("--mt-cleaned-size-x", patch.sizeX);
        node.style.setProperty("--mt-cleaned-size-y", patch.sizeY);
        node.style.setProperty("--mt-cleaned-position-x", patch.positionX);
        node.style.setProperty("--mt-cleaned-position-y", patch.positionY);
      }
      // §11 三级背景降级（第 2 级）：分段只有一部分落在捕获带外时，带内用复合清理图、
      // 带外用整页清理图。整页图缺位就退回单层复合图 —— 不能出现「有遮罩但背景是空的」。
      if (coverBubble.__segmentAllInBand === false && sceneCleanedUrls.page) {
        var pagePatch = getCleanedPatchStyle(sourceBox || { x: box.x, y: box.y, w: box.w, h: box.h });
        node.style.setProperty("--mt-cleaned-page-image", maskCssValue(sceneCleanedUrls.page));
        node.style.setProperty("--mt-page-size-x", pagePatch.sizeX);
        node.style.setProperty("--mt-page-size-y", pagePatch.sizeY);
        node.style.setProperty("--mt-page-position-x", pagePatch.positionX);
        node.style.setProperty("--mt-page-position-y", pagePatch.positionY);
        node.dataset.cleanedLayers = "2";
      }
    }
    var fillBox = bgType === "solid"
      ? buildSolidBackgroundBox(box, coverBubble.fill_box, allowVerticalOverflow)
      : null;
    if (fillBox) {
      node.style.setProperty("--mt-fill-left", (fillBox.x - box.x) / box.w * 100 + "%");
      node.style.setProperty("--mt-fill-top", (fillBox.y - box.y) / box.h * 100 + "%");
      node.style.setProperty("--mt-fill-width", fillBox.w / box.w * 100 + "%");
      node.style.setProperty("--mt-fill-height", fillBox.h / box.h * 100 + "%");
    }
    if (bgType === "solid") {
      // 实底容器轮廓：优先 region_polygon（真正的实底轮廓），没有就用文字四边形收边。
      // 两者都是**世界坐标**百分比；轴对齐时直接交给 ::before 的 clip-path 即可。
      var clipTarget = fillBox || box;
      var regionPoints = Array.isArray(coverBubble.region_polygon) && coverBubble.region_polygon.length >= 3
        ? coverBubble.region_polygon
        : (Array.isArray(bubble.polygon) && bubble.polygon.length >= 4 ? bubble.polygon : null);
      var regionClip = regionPoints
        ? buildRegionClipPath(regionPoints, clipTarget.x, clipTarget.y, clipTarget.w, clipTarget.h)
        : "";
      if (regionClip) node.style.setProperty("--mt-region-clip", regionClip);
      // 斜排实底：::before 活在**旋转后的节点局部坐标**里，世界坐标的填充范围会被转歪。
      // 这里改成把填充画到裁剪层（世界坐标、不旋转）里，见 createCoverClipNode。
      if (Math.abs(rotation) > COVER_TILT_TOLERANCE_DEG) {
        node.dataset.fillTilted = "true";
      }
    }
    node.style.width = box.w + "%";
    node.style.height = box.h + "%";
    applyAnchorStyle(node, {
      x: box.x, y: box.y, w: box.w, h: box.h,
      rotation: rotation, unit: "%",
      allowVerticalOverflow: allowVerticalOverflow
    });
    return node;
  }

  function buildSolidBackgroundBox(textBox, fillBoxValue, allowVerticalOverflow) {
    var text = normalizeFillBox(textBox, allowVerticalOverflow);
    var fill = normalizeFillBox(fillBoxValue, allowVerticalOverflow);
    if (!text) return fill;
    if (!fill) return text;
    var left = Math.min(text.x, fill.x);
    var top = Math.min(text.y, fill.y);
    var right = Math.max(text.x + text.w, fill.x + fill.w);
    var bottom = Math.max(text.y + text.h, fill.y + fill.h);
    return { x: left, y: top, w: right - left, h: bottom - top };
  }

  /**
   * §11 跨页/分片遮罩段：把 `cover_segments` 按 page_id 合并成「每页一块 union 遮罩」。
   *
   * 为什么必须按页 union：同一页可能有多段（被扫描线切成两半的行、落在捕获带外的
   * 相邻行）。逐段各建一个节点时，后一段的背景映射会顶掉前一段，遮罩出现残缺
   * （参考项目实测过 662px 残留）。合并成一块后每页只写一次背景。
   *
   * 返回 null 表示「没有分片信息」→ 调用方走单块遮罩，行为与旧版完全一致。
   */
  function resolveCoverSegments(bubble) {
    var raw = bubble && bubble.cover_segments;
    if (!Array.isArray(raw) || raw.length === 0) return null;
    var allowVerticalOverflow = bubble.stitch_overflow === true;
    var groups = [];
    var indexByPage = {};
    raw.forEach(function (segment, i) {
      if (!segment) return;
      var box = normalizeFillBox(
        { x: segment.x, y: segment.y, w: segment.w, h: segment.h },
        allowVerticalOverflow
      );
      if (!box) return;
      var pageId = String(segment.page_id || ("p" + i));
      var polygon = resolveBubblePolygon(segment.polygon, allowVerticalOverflow);
      var cleanedSourceBox = normalizeFillBox(segment.cleaned_source_box, allowVerticalOverflow);
      var inBand = segment.in_band !== false;
      var slot = indexByPage[pageId];
      if (slot === undefined) {
        indexByPage[pageId] = groups.length;
        groups.push({
          pageId: pageId,
          box: box,
          polygon: polygon,
          cleanedSourceBox: cleanedSourceBox,
          allInBand: inBand,
          count: 1
        });
        return;
      }
      var group = groups[slot];
      var left = Math.min(group.box.x, box.x);
      var top = Math.min(group.box.y, box.y);
      var right = Math.max(group.box.x + group.box.w, box.x + box.w);
      var bottom = Math.max(group.box.y + group.box.h, box.y + box.h);
      group.box = { x: left, y: top, w: right - left, h: bottom - top };
      // 多段的并集没有简单的四边形表达：丢掉倾角、退回外接框。
      // 宁可少斜一点，也不能把两段的四边形硬拼成歪的遮罩。
      group.polygon = null;
      group.allInBand = group.allInBand && inBand;
      group.cleanedSourceBox = group.cleanedSourceBox || cleanedSourceBox;
      group.count += 1;
    });
    return groups.length > 0 ? groups : null;
  }

  /** 把气泡几何换成某一分段的（尺寸/四边形/清理图源区域），其余字段原样继承。 */
  function scopeBubbleToSegment(bubble, group) {
    var scoped = {};
    Object.keys(bubble).forEach(function (key) { scoped[key] = bubble[key]; });
    scoped.x = group.box.x;
    scoped.y = group.box.y;
    scoped.w = group.box.w;
    scoped.h = group.box.h;
    scoped.cover_segments = null;
    scoped.polygon = group.polygon || bubble.polygon;
    if (group.cleanedSourceBox) scoped.cleaned_source_box = group.cleanedSourceBox;
    scoped.__segmentAllInBand = group.allInBand === true;
    scoped.__segmentPageId = group.pageId;
    return scoped;
  }

  /**
   * 一个气泡可能产出多块遮罩（多页/多段）。没有分片信息时就是单块，
   * 保证既有链路的节点结构与层级顺序完全不变。
   */
  function createCoverLayers(bubble, index) {
    var segments = resolveCoverSegments(bubble);
    if (!segments) {
      var coverNode = createCoverNode(bubble, index);
      if (!coverNode) return [];
      var clipNode = createCoverClipNode(bubble, coverNode);
      return clipNode ? [clipNode] : [];
    }
    var nodes = [];
    segments.forEach(function (group) {
      var scoped = scopeBubbleToSegment(bubble, group);
      var cover = createCoverNode(scoped, index);
      if (!cover) return;
      var clip = createCoverClipNode(scoped, cover);
      if (!clip) return;
      clip.dataset.pageId = group.pageId;
      clip.dataset.coverSegments = String(segments.length);
      nodes.push(clip);
    });
    return nodes;
  }

  /** 遮罩裁剪层：外层按四边形外接框 + clip-path 承担倾角，内层填充不旋转。 */
  function createCoverClipNode(bubble, coverNode) {
    var allowVerticalOverflow = bubble.stitch_overflow === true;
    var box = resolveBubbleCoverBox(bubble) ||
      normalizeFillBox(bubble, allowVerticalOverflow);
    if (!coverNode || !box) return coverNode;
    if (bubble.patch_box) {
      // 补丁背书气泡（跨图续排）：clip 层直接用补丁目标框，cover 节点 100% 铺满。
      var patchBox = normalizeFillBox(bubble.patch_box, true) || box;
      var clipNode = document.createElement("div");
      clipNode.className = "mt-cover-clip";
      clipNode.dataset.mtOverlay = "true";
      clipNode.style.left = (patchBox.x + patchBox.w / 2) + "%";
      clipNode.style.top = (patchBox.y + patchBox.h / 2) + "%";
      clipNode.style.width = patchBox.w + "%";
      clipNode.style.height = patchBox.h + "%";
      clipNode.style.transform = "translate(-50%, -50%)";
      clipNode.style.transformOrigin = "center center";
      coverNode.style.left = "50%";
      coverNode.style.top = "50%";
      coverNode.style.width = "100%";
      coverNode.style.height = "100%";
      coverNode.style.setProperty("--mt-base-transform", "translate(-50%, -50%)");
      clipNode.appendChild(coverNode);
      return clipNode;
    }
    var polygon = resolveBubblePolygon(bubble.polygon, allowVerticalOverflow);
    var rotation = resolveBubbleRotation(bubble);
    var geometry = resolveCoverQuad({
      polygon: polygon,
      rotationDeg: rotation,
      box: box,
      // 遮罩按比例略微外扩：字形边缘（抗锯齿、描边、ML Kit 偏松/偏紧的框）常常比检测框
      // 多出一点，不外扩就会留下原字的边角（2026-09-29 用户反馈「倾斜文本没有完全覆盖」
      // 「粉红色的字后面没有覆盖层」）。0.6 → 外扩约 3%，足以吃掉边缘又不至于糊到相邻画面。
      padding: COVER_PADDING_DEFAULT
    });
    var bounds = geometry && geometry.bounds ? geometry.bounds : box;
    var clip = document.createElement("div");
    clip.className = "mt-cover-clip";
    clip.dataset.mtOverlay = "true";
    clip.style.left = (bounds.x + bounds.w / 2) + "%";
    clip.style.top = (bounds.y + bounds.h / 2) + "%";
    clip.style.width = bounds.w + "%";
    clip.style.height = bounds.h + "%";
    // 裁剪层恒为世界坐标轴对齐：倾角只由 quad 的 clip-path 表达（与下面「斜排实底」
    // 的注释同一口径）。此前这里在「无四边形」时额外 rotate 了整层 —— 与 clip-path
    // 叠加等于转两次；竖排（±90°）与噪声（≤2°）现在都不旋转，rotate 只会帮倒忙。
    clip.style.transform = "translate(-50%, -50%)";
    clip.style.transformOrigin = "center center";
    // 斜排文字绝不能退回轴对齐矩形：拿到四边形就用它裁剪；
    // 无倾角时裁剪结果等于原蓝框，视觉与轴对齐一致。
    var clipPath = geometry ? polygonClipPathPercent(geometry.quad, bounds) : "";
    if (clipPath) {
      clip.style.clipPath = clipPath;
    } else if (polygon) {
      clip.style.clipPath = buildRegionClipPath(polygon, bounds.x, bounds.y, bounds.w, bounds.h);
    }
    var x = Number(coverNode.dataset.xPercent) || box.x;
    var y = Number(coverNode.dataset.yPercent) || box.y;
    var w = Number(coverNode.dataset.wPercent) || box.w;
    var h = Number(coverNode.dataset.hPercent) || box.h;
    // 斜排实底：填充块画在裁剪层里（裁剪层是世界坐标轴对齐的，只靠 clip-path 表达倾角），
    // 于是「填充范围 = 文字框 ∪ fill_box + region_polygon 裁剪」不会被节点旋转带歪。
    if (coverNode.dataset && coverNode.dataset.fillTilted === "true") {
      var flatFill = createFlatFillNode(bubble, bounds, w, h, x, y);
      if (flatFill) {
        clip.appendChild(flatFill);
        coverNode.classList.add("mt-fill-outside");
      }
    }
    coverNode.style.left = (x + w / 2 - bounds.x) / bounds.w * 100 + "%";
    coverNode.style.top = (y + h / 2 - bounds.y) / bounds.h * 100 + "%";
    coverNode.style.width = w / bounds.w * 100 + "%";
    coverNode.style.height = h / bounds.h * 100 + "%";
    coverNode.style.setProperty("--mt-base-transform", "translate(-50%, -50%)");
    clip.appendChild(coverNode);
    return clip;
  }

  /**
   * 世界坐标（不旋转）的实底填充块：相对裁剪层 bounds 定位，
   * 填充范围 = 文字框 ∪ fill_box，再按 region_polygon（或文字四边形）裁剪。
   */
  function createFlatFillNode(bubble, bounds, w, h, x, y) {
    var allowVerticalOverflow = bubble.stitch_overflow === true;
    var textBox = normalizeFillBox({ x: x, y: y, w: w, h: h }, allowVerticalOverflow);
    if (!textBox) return null;
    var fill = buildSolidBackgroundBox(textBox, bubble.fill_box, allowVerticalOverflow);
    if (!fill) return null;
    var node = document.createElement("div");
    node.className = "mt-fill-flat";
    node.dataset.mtOverlay = "true";
    node.style.left = (fill.x - bounds.x) / bounds.w * 100 + "%";
    node.style.top = (fill.y - bounds.y) / bounds.h * 100 + "%";
    node.style.width = fill.w / bounds.w * 100 + "%";
    node.style.height = fill.h / bounds.h * 100 + "%";
    node.style.background = String(bubble.bg_color || "rgba(255,255,255,0.96)");
    var regionPoints = Array.isArray(bubble.region_polygon) && bubble.region_polygon.length >= 3
      ? bubble.region_polygon
      : (Array.isArray(bubble.polygon) && bubble.polygon.length >= 4 ? bubble.polygon : null);
    var regionClip = regionPoints
      ? buildRegionClipPath(regionPoints, fill.x, fill.y, fill.w, fill.h)
      : "";
    if (regionClip) node.style.clipPath = regionClip;
    return node;
  }

  /**
   * text 节点：负责画译文。背景一律透明（背景在 cover 层），
   * .mt-bg-none 的描边规则照搬（旁白类文字必渲染描边保证可读性）。
   */
  function createTextNode(bubble, index) {
    var allowVerticalOverflow = bubble.stitch_overflow === true;
    var box = normalizeFillBox({ x: bubble.x, y: bubble.y, w: bubble.w, h: bubble.h }, allowVerticalOverflow);
    if (!box) return null;
    var originalText = cleanRenderableText(bubble.original_text);
    // 2026-11-22：译文先清 CJK 邻接空格（OCR 行拼接/旧行结构残留），再兜底原文。
    var translatedText = stripCjkJoinerSpaces(cleanRenderableText(bubble.translated_text)) || originalText;
    if (!translatedText) return null;
    var bgType = normalizeBgType(bubble.bg_type);
    var rotation = resolveBubbleRotation(bubble);
    var alignment = normalizeAlignment(bubble.alignment);
    // 默认字重 500（Medium；2026-10-16 用户定稿）：此前 host 下发 `font_weight:null` 被
    // null 陷阱钳成 100（极细），修掉后先定 700，用户试看后定为 500 ——
    // 比正文（400）重半档，压在插画上够稳、又不像 Bold 那么黑。
    var fontWeight = normalizeFontWeight(bubble.font_weight, 500);
    var node = document.createElement("div");
    node.className = "mt-bubble mt-bg-" + bgType + " mt-text-layer mt-align-" + alignment;
    node.dataset.mtOverlay = "true";
    node.dataset.index = String(index);
    node.dataset.original = originalText;
    node.dataset.translated = translatedText;
    node.dataset.sourceLineCount = String(Math.max(1, Math.round(Number(bubble.source_line_count) || 1)));
    // 原文逐行宽度（百分比，按行序）：重排时按它分配目标行宽，模仿原文形状。
    node.dataset.sourceLineWidths = Array.isArray(bubble.source_line_widths)
      ? bubble.source_line_widths.map(function (value) { return Number(value) || 0; }).join(",")
      : "";
    node.dataset.sourceFontHeightPercent = String(Number(bubble.font_height_percent) || 0);
    // 排版宽度上限（原图百分比宽，0 = 不放宽）：只在「原字号 × 原文行数放不下」时才用，
    // 且只用刚好够的那一档（2026-11-20 用户口径），见 widenBubbleForSourceLines。
    node.dataset.maxFitWidthPercent = String(Number(bubble.max_fit_width_percent) || 0);
    // 行距跟原文走（2026-11-20 用户「这个行距不是定值吧」）：宿主实测的
    // 「原文行距 ÷ 原文单行字高」→ CSS 行距乘数。走 CSS 自定义属性而不是给
    // .mt-bubble-content 加 inline style，是为了让字号拟合的**探针**也能拿到同一个值
    // （探针只复制 class 与几个自定义属性，复制不了 inline style）。
    var sourceLineSpacing = Number(bubble.line_spacing_ratio) || 0;
    node.dataset.sourceLineSpacing = String(sourceLineSpacing);
    node.style.setProperty("--mt-line-height", String(resolveSourceLineHeight(sourceLineSpacing)));
    node.dataset.fixedFontPercent = String(Number(bubble.fixed_font_percent) || 0);
    node.dataset.wPercent = String(box.w);
    node.dataset.hPercent = String(box.h);
    node.dataset.xPercent = String(box.x);
    node.dataset.yPercent = String(box.y);
    node.dataset.rotationDeg = String(rotation);
    node.dataset.mtFontWeight = String(fontWeight);
    node.dataset.stitchOverflow = allowVerticalOverflow ? "true" : "";
    // 描边开关（2026-09-30 用户要求「白边黑边只在背景有多种颜色的时候有」）：
    // 宿主按**背景（清理图）的亮度离散度**判定后下发；缺省（老宿主 / 字段缺失）保留描边，
    // 与改动前行为一致。见 applyStrokeWidth / .mt-no-stroke。
    node.dataset.mtNoStroke = bubble.needs_stroke === false ? "1" : "";
    if (bubble.text_color) node.style.setProperty("--mt-text-color", String(bubble.text_color));
    if (bubble.stroke_color) node.style.setProperty("--mt-stroke-color", String(bubble.stroke_color));
    node.style.setProperty("--mt-font-weight", String(fontWeight));
    node.style.width = box.w + "%";
    node.style.height = box.h + "%";
    applyAnchorStyle(node, {
      x: box.x, y: box.y, w: box.w, h: box.h,
      rotation: rotation, unit: "%",
      allowVerticalOverflow: allowVerticalOverflow
    });
    // 倾角要**按图片实际像素尺寸再校正一次**（见 applyAspectCorrectedTilt）：
    // 上面算出的 rotation 是「百分比空间」的角度，而 CSS rotate 作用在屏幕像素上。
    // 先把多边形存下来，等 root 有尺寸时换算并覆盖 --mt-base-transform。
    // 译文专用四边形优先（2026-11-21，透视梯形）；没有才用盖板用的字形框。
    var tiltPolygon = Array.isArray(bubble.text_polygon) && bubble.text_polygon.length >= 4
      ? bubble.text_polygon
      : bubble.polygon;
    if (Array.isArray(tiltPolygon) && tiltPolygon.length >= 4) {
      node.dataset.mtTiltPolygon = JSON.stringify(tiltPolygon);
    }
    node.addEventListener("click", function (event) {
      event.preventDefault();
      event.stopPropagation();
      var root = node.closest(".mt-overlay-root");
      if (root) root.classList.toggle("mt-show-source");
    });
    return node;
  }

  // ---------------------------------------------------------------------------
  // 字号拟合（lifecycle-font-fit.js 移植）
  // ---------------------------------------------------------------------------

  var fontFitCache = new Map();
  var measureProbe = null;

  function ensureMeasureProbe() {
    if (measureProbe && measureProbe.isConnected) return measureProbe;
    measureProbe = document.createElement("div");
    measureProbe.className = "mt-bubble mt-measure-probe";
    document.documentElement.appendChild(measureProbe);
    return measureProbe;
  }

  /**
   * 装不下？（**只判横向**，纵向见 [probeOverflows]）
   *
   * 保留这个窄口径版本给「宽度必须严格」的场合用；字号拟合一律走 [probeOverflows]。
   */
  function isProbeOverflowing(probe) {
    return probe.scrollHeight > probe.clientHeight + 0.5 ||
      probe.scrollWidth > probe.clientWidth + 0.5;
  }

  // ---------------------------------------------------------------------------
  // 纵向留白补偿：**墨迹框 vs CSS 行框**（2026-11-20）
  //
  // 宿主下发的排版框是**墨迹框** —— 从第一行字的墨迹顶到最后一行字的墨迹底。
  // 而这里量的是 DOM 的**行框**：每行 `line-height × font-size` 高，字墨只占中间
  // 那 `INK_HEIGHT_RATIO × font-size`，上下多出来的是行间距（leading）。
  //
  // 于是「装进框里」这个判据天然把自己的行间距离算成了超高：
  // 一个 3 行的墨迹框 = `2×行距 + 墨高`，而 CSS 块高 = `3×行距`，差 20%，
  // 字号被压到 ~78%。单行最惨：框只有墨高，CSS 却要一整行框，字号压到 ~50%。
  //
  // 用户反复说「字号还是小了」「现在这个字号有点小了」，根子就在这里 ——
  // 不是 ×1.08 的问题，是 ×1.08 之后立刻被这次误判按 0.78/0.5 折掉。
  //
  // 修法：允许内容超出框**一个 leading**，因为超出的部分只是行间距，字墨仍然落在
  // 原来的墨迹位置上（`.mt-bubble` 纵向 flex 居中，超出的 leading 上下对称分摊）。
  // ---------------------------------------------------------------------------
  /** 渲染字体的墨迹高 ÷ em（CJK 实测；韩文约 1.2，但排的是中文，按中文取值）。 */
  var INK_HEIGHT_RATIO = 0.88;

  /** 一个 leading 的像素数 = (行距乘数 − 墨迹占比) × 字号。 */
  function leadingSlackPx(node, fontSizePx) {
    var mul = nodeLineHeight(node);
    var slack = (mul - INK_HEIGHT_RATIO) * Number(fontSizePx);
    return slack > 0 ? slack : 0;
  }

  /**
   * 装不下？—— 纵向按**墨迹**判，横向仍然铁面无私。
   *
   * 横向不放宽：宽度超了就是真的折不下（字会戳出气泡左右），没有 leading 一说。
   * 纵向放一个 leading：见上方注释，那是被行框虚增的部分。
   */
  function probeOverflows(probe, node, fontSizePx) {
    if (!probe) return false;
    if (probe.scrollWidth > probe.clientWidth + 0.5) return true;
    var slack = leadingSlackPx(node, fontSizePx);
    return probe.scrollHeight > probe.clientHeight + 0.5 + slack;
  }

  /**
   * 探针当前的实际渲染行数（2026-11-20，行数守卫用）。
   *
   * `.mt-bubble-content` 的 line-height 是 `var(--mt-line-height,1.25)` 乘数，computed
   * style 会解析成 px 值，直接按它折算；拿不到 computed style 时退回
   * 字号 × [nodeLineHeight]（跟着该气泡的原文行距走，不能写死）。内容层 padding 为 0
   * （padding 在 .mt-bubble 上），保守起见仍扣掉它，口径与 rebalanceTextNode 的
   * renderedLineCount 一致。
   */
  function probeLineCount(probe) {
    var inner = probe.firstElementChild || probe.firstChild;
    if (!inner) return 1;
    var lineHeight = 0;
    var padY = 0;
    try {
      if (typeof getComputedStyle === "function") {
        var style = getComputedStyle(inner);
        lineHeight = parseFloat(style && style.lineHeight) || 0;
        padY = (parseFloat(style && style.paddingTop) || 0) + (parseFloat(style && style.paddingBottom) || 0);
      }
    } catch (err) {
      lineHeight = 0;
    }
    if (!(lineHeight > 0)) {
      var fontSize = parseFloat(probe.style.fontSize);
      lineHeight = fontSize > 0 ? fontSize * nodeLineHeight(probe) : 0;
    }
    if (!(lineHeight > 0)) return 1;
    return Math.max(1, Math.round((inner.scrollHeight - padY) / lineHeight));
  }

  /**
   * 行数守卫的决策（纯函数，可单测，2026-11-20）：strict 字号能守住原文行数
   * （> 0 且 ≥ 放开行数字号 × keep ratio）才守；否则放开行数换大字号。
   * 短译文（≤6 字）下限放宽到 0.55 —— 一行塞得下就塞。
   */
  function keepStrictLineCount(strictSize, looseSize, shortText) {
    var ratio = shortText ? LINE_KEEP_RATIO_SHORT : LINE_KEEP_RATIO;
    return strictSize > 0 && strictSize >= looseSize * ratio;
  }

  /**
   * 行数崩坏兜底（纯函数，可单测，2026-11-22）：0.90 档拒绝守行数、且**放开行数
   * 的行数超过原文行数**（行数会崩）时，降档到 [LINE_KEEP_FALLBACK_RATIO] 再试一次。
   *
   * 为什么需要第二档：现场（와/이건 泡）字形并集只有 41px，容器内缩 + 气泡框夹持后
   * 可用宽度 ~70px，strict（守 2 行）≈ 原字号的 0.83 —— 0.90 档拒绝 → 放开行数
   * → 4 行挤窄框、省略号被强拆。0.75 档接住它；正常气泡 loose 行数本来就不超，
   * `looseLinesExceeds=false` 直接走原档，行为零变化。
   */
  function keepStrictLineCountWithFallback(strictSize, looseSize, shortText, looseLinesExceeds) {
    if (keepStrictLineCount(strictSize, looseSize, shortText)) return true;
    if (!looseLinesExceeds) return false;
    return strictSize > 0 && looseSize > 0 && strictSize >= looseSize * LINE_KEEP_FALLBACK_RATIO;
  }

  function prepareMeasureProbe(node, width, height, text, fontSize) {
    resetOverflowExpansion(node);
    var probe = ensureMeasureProbe();
    probe.className = node.className + " mt-measure-probe";
    // 字重必须与真实节点一致（否则粗体字宽不同、溢出测不出来）：节点上是 inline
    // 自定义属性，探针复制不了 inline style，这里手动搬一份；没有就退回 CSS 默认（500）。
    var weight = node.style && node.style.getPropertyValue("--mt-font-weight");
    if (weight) probe.style.setProperty("--mt-font-weight", weight);
    else probe.style.removeProperty("--mt-font-weight");
    // 行距也必须一致（2026-11-20）：探针决定字号拟合的溢出判定，行距不同 → 判定与
    // 真实渲染不一致（节点按原文行距 1.75、探针按默认 1.25，拟合出的字号放进去就溢出）。
    var lineHeightVar = node.style && node.style.getPropertyValue("--mt-line-height");
    if (lineHeightVar) probe.style.setProperty("--mt-line-height", lineHeightVar);
    else probe.style.removeProperty("--mt-line-height");
    probe.style.width = width + "px";
    probe.style.height = height + "px";
    probe.style.fontSize = fontSize + "px";
    // ⚠️ 纵向 padding 必须清零（2026-11-20）：`.mt-bubble` 有 `padding:0.12em`，
    // 而宿主给的框是**墨迹框**（从字顶到字底），没有给内边距留位置。探针里这段
    // padding 会被比较「吃两次」（scrollHeight 算一次、clientHeight 再扣一次，合计
    // 0.48em），单行字直接被压到 ~55%。横向 padding 保留：宽度约束必须和真实节点
    // 一致，否则折行判断会偏。
    probe.style.padding = "0 0.15em";
    probe.textContent = "";
    // 探针复制真实双层结构（.mt-bubble > .mt-bubble-content），行距/换行测量才一致。
    // 内容必须走和真实节点同一个写入器（[writeBubbleContent]）：省略号是 nowrap 片段，
    // 探针要是按普通文本量，「整串放不下」这件事在探针里根本不会发生，宽度二分就会
    // 选到「断在省略号中间」的那一档（2026-11-23 真机 `哇…｜…这`）。
    var inner = document.createElement("div");
    inner.className = "mt-bubble-content";
    writeBubbleContent(inner, text);
    probe.appendChild(inner);
    return probe;
  }

  /**
   * 对话泡「按需放宽」—— 旧版 canvas 兜底（2026-11-21 起主路径在 fitBubbleFontSize）。
   *
   * fit 现在会用**探针**（与渲染同一套度量）在 [字形框, 气泡框] 上二分最小放宽宽度，
   * 并把字号一起决策（`__mtFitLayout` > 0 = 已放宽）；调用方只在 fit 没定宽度时
   * （老宿主没下发 `max_fit_width_percent`）才走这里，按 chosen 字号用 canvas
   * measureText 再试一次。
   *
   * 用户口径（2026-11-20）：
   * > 「对话泡直接被放宽到气泡框了。但是只有放不下的时候才进行放宽。如果原来的行数和
   * >  字号是可以放下的话，就不需要放宽了。而且放宽也不能直接放宽到整个气泡框宽度，
   * >  而是放宽到可以按照原来的行数可以放下。」
   *
   * 判据：
   * - 基线宽 = 字形框宽（排版框现在就是字形框原样）；
   * - 若在基线上「原字号」就能排进原文行数 → **一个像素都不放宽**；
   * - 否则在 [基线宽, 气泡框宽] 上二分出**最小**的、能让行数回到原文行数的宽度。
   *
   * 为什么不用 Kotlin 侧算：宿主只有 StaticLayout（系统字体），而真正排版的是 WebView，
   * 字体不同会差一个字宽 —— 这里的 canvas `measureText` 才和最终渲染同一套度量。
   *
   * @return 实际使用的框宽（px）；没有放宽时返回 0。
   */
  function widenBubbleForSourceLines(node, boxWidthPx, boxHeightPx, fontSizePx, imageWidthPx) {
    if (!node || !node.dataset || !node.classList) return 0;
    if (node.classList.contains("mt-jp-vertical")) return 0;
    if (Number(node.dataset.fixedFontPercent) > 0) return 0;
    var maxPercent = Number(node.dataset.maxFitWidthPercent) || 0;
    if (!(maxPercent > 0) || !(imageWidthPx > 0)) return 0;
    var sourceLines = Math.max(1, Math.round(Number(node.dataset.sourceLineCount) || 1));
    if (sourceLines < 2) return 0;
    var content = node.querySelector ? node.querySelector(".mt-bubble-content") : null;
    if (!content) return 0;
    var maxWidth = imageWidthPx * maxPercent / 100;
    if (!(maxWidth > boxWidthPx + 1)) return 0;
    var measure = function (text) { return measureTextPx(text, fontSizePx, node); };
    var padW = 2 * BUBBLE_PADDING_X_EM * fontSizePx;
    var text = String(content.textContent || "");
    function contentWidthFor(boxWidth) {
      return Math.max(8, boxWidth - padW);
    }
    function linesAt(boxWidth) {
      return countGreedyLines(text, contentWidthFor(boxWidth), measure);
    }
    if (linesAt(boxWidthPx) <= sourceLines) return 0;
    var lo = boxWidthPx;
    var hi = maxWidth;
    var best = 0;
    for (var step = 0; step < 8; step += 1) {
      var mid = (lo + hi) / 2;
      if (linesAt(mid) <= sourceLines) {
        best = mid;
        hi = mid;
      } else {
        lo = mid;
      }
    }
    if (!(best > 0)) return 0;
    var wPercent = Number(node.dataset.wPercent) || 0;
    if (!(wPercent > 0)) return 0;
    node.style.width = (wPercent * best / boxWidthPx).toFixed(3) + "%";
    console.log(
      "MTWIDEN bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
        " srcLines=" + sourceLines +
        " width=" + Math.round(best) + "/" + Math.round(boxWidthPx) +
        " cap=" + Math.round(maxWidth) + " text=" + text.slice(0, 16)
    );
    return best;
  }

  /**
   * 把译文**重排回原文行数**（字号/框宽都不动）。2026-11-20 为旁白而写，2026-11-23 起
   * 对话泡也走这里。
   *
   * 旁白现场（2026-11-20 用户「旁白就尽量收紧」「行数也不一样」）：旁白画在插画上、
   * 没有气泡约束，译文比原文短就自己并成更少的行（韩文 3 行 → 中文 2 行），整块反而
   * 比原文松。
   *
   * 对话泡现场（2026-11-23 用户「原本应为四行的内容被合并成三行」，接缝带那格
   * 「小番茄、玉米和豌豆都去哪儿了…」）：排版框按容器内壁扩过（`resolveLayoutFitRect`），
   * 译文自然折行只折到 3 行；字号本身是 1.0 倍原文、完全没有被压小，**只是为了守行数
   * 排得宽**。这种「字号代价为零」的行数差异可以、也应该修回来 —— 用户口径一直是
   * 「行数和字号都尽量还原原文」。
   *
   * 打法：**字号不动、框宽不动**，只把译文重新**均分**成原文的行数
   * （`formatBalancedLines`；有原文逐行宽比例时按原图的行形分配，例如末行本来就短）。
   *
   * 为什么不是「把框压窄逼它折行」：实测那样只会把末尾一个字挤到下一行
   * （9 字 / 9 字 / 「。」），比 2 行更难看。均分出来才是 6 / 6 / 7 这种正常形状。
   *
   * 三道闸：译文太短（字元数 < 行数 × 3）不动；任何一行 < 2 字不动；**实底气泡**
   * 排完还得装得进框（超了会顶出白色填充区，比行数不对更难看）。
   */
  /**
   * 内容节点**真实渲染**出来的行数（2026-11-20）。
   *
   * 不能用 canvas 度量代替：真盒子里少一个字宽就会再折一次，正好把均分好的行拆坏。
   * 拿不到 computed style（离屏/未布局）时返回 0 = 「无法判断」，调用方按通过处理。
   *
   * @param {number} [lineHeightMul] 该气泡的 CSS 行距乘数；缺省从父节点
   *        `--mt-line-height` 现取 —— 每条气泡行距不同，不能再按常量折算。
   */
  function renderedContentLines(content, fontSizePx, lineHeightMul) {
    if (!content || !(fontSizePx > 0)) return 0;
    var lineHeight = 0;
    var padY = 0;
    try {
      if (typeof getComputedStyle === "function") {
        var style = getComputedStyle(content);
        lineHeight = parseFloat(style && style.lineHeight) || 0;
        padY = (parseFloat(style && style.paddingTop) || 0) + (parseFloat(style && style.paddingBottom) || 0);
      }
    } catch (err) {
      lineHeight = 0;
    }
    if (!(lineHeight > 0)) {
      var mul = Number(lineHeightMul) > 0 ? Number(lineHeightMul) : nodeLineHeight(content.parentNode);
      lineHeight = fontSizePx * mul;
    }
    var height = Number(content.scrollHeight) || 0;
    if (!(height > 0)) return 0;
    return Math.max(1, Math.round((height - padY) / lineHeight));
  }

  /**
   * 均分后的旁白每一行是否都还读得下去（2026-11-20）。
   *
   * 判据只有一条：**任意一行的字元数 < 2 就否决**。硬凑原文行数时最容易出这种形状，
   * 与其排出一个孤零零的「物」，不如让行数自然多一行或少一行。
   */
  function narrationLinesAreReadable(text) {
    var lines = String(text || "").split("\n");
    for (var i = 0; i < lines.length; i += 1) {
      if (lines[i].replace(/\s+/g, "").length < 2) return false;
    }
    return true;
  }

  function restoreSourceLineCount(node, boxWidthPx, boxHeightPx, fontSizePx) {
    if (!node || !node.dataset || !node.classList) return;
    if (node.classList.contains("mt-cover-only")) return;
    if (node.classList.contains("mt-jp-vertical")) return;
    if (Number(node.dataset.fixedFontPercent) > 0) return;
    var bubble = node.classList.contains("mt-bg-solid") || node.classList.contains("mt-bg-transparent");
    var sourceLines = Math.max(1, Math.round(Number(node.dataset.sourceLineCount) || 1));
    if (sourceLines < 2 || sourceLines > BREAK_MAX_LINES) return;
    var raw = String(node.dataset.translated || "").trim();
    if (!raw || !(boxWidthPx > 16) || !(fontSizePx > 0)) return;
    var units = raw.replace(/\s+/g, "");
    // 字元数下限 = 行数 × 2，不是 × 3（2026-11-23 接缝泡 `一切都沉没在海里`）。
    //
    // 现场：图缝上原文 3 行（모든 것이 / 바다에 / 잠겨 있으니..），译文 8 字。8 个字在
    // 框内一行排得下（172px < 273px），自然折行就是 1 行 → 用户「译文只有一行啊」。
    // 旧闸门 sourceLines × 3 = 9 > 8，直接把「行数还原」挡在门外 —— 它当初是为了挡住
    // 「硬凑行数排出孤字」，但**孤字由下面的 narrationLinesAreReadable（每行 < 2 字就否决）
    // 真正兜着**，×3 只是把 8 字 / 3 行这种完全能读的形状（3 / 3 / 2）一起误杀了。
    // 改成 ×2 = 可读性下限本身：低于它无论如何都会有一行 ≤ 1 字。
    if (units.length < sourceLines * 2) return;
    var content = node.querySelector ? node.querySelector(".mt-bubble-content") : null;
    if (!content) return;
    var measure = function (text) { return measureTextPx(text, fontSizePx, node); };
    var contentWidth = Math.max(8, boxWidthPx - 2 * BUBBLE_PADDING_X_EM * fontSizePx);
    var current = String(content.textContent || "");
    var wasLines = countGreedyLines(current, contentWidth, measure);
    if (wasLines >= sourceLines) return;
    var lineWidths = parseLineWidthRatios(node.dataset.sourceLineWidths);
    // 断行宽度留 6% 余量（2026-11-20 实机失败后补）：canvas `measureText` 与 DOM 真实排版
    // 存在一字宽的误差（回退字体/字形合成差异），按满宽断出来的行放进真盒子会被**再折一次** ——
    // 现场「以为是巨型怪物」在真机上被拆成「…怪」+「物」，「物」孤零零一行。
    var breakWidth = Math.max(8, Math.floor(contentWidth * NARRATION_BREAK_SAFETY));
    var candidate = formatBalancedLines(current, sourceLines, breakWidth, measure, null, lineWidths);
    if (!candidate) return;
    if (countGreedyLines(candidate, contentWidth, measure) !== sourceLines) return;
    // 「单字成行」闸（2026-11-20 用户「需要」）：硬凑原文行数会把译文拆出光秃秃的一行
    // （现场：5 行旁白排成「等级高到让 / 我差点误 / 以为是巨型怪 / 物 / 的猎人啊。」——
    // 「物」独占一行）。只要有任何一行字元数 < 2，就放弃强制行数、保持自然折行：
    // 行数对不上是「不够像」，单字成行是「难看」，后者更不能接受。
    if (!narrationLinesAreReadable(candidate)) return;
    // 渲染后实测（2026-11-20，参照 rebalanceTextNode 的同款校验）：canvas 量得再准，
    // 也得以真盒子为准。设进 DOM 后按实际高度数行数，与目标行数不符就**整段回滚**，
    // 保持自然折行 —— 宁可行数不齐，也不能排出孤字。
    var previous = content.textContent;
    setBubbleContent(content, candidate);
    var rendered = renderedContentLines(content, fontSizePx);
    // 实底气泡多一道高度闸（2026-11-23）：字底下的填充按字形区裁，排出来的行超出框
    // 就是「字跑到白色区外面」。旁白（bg=none）溢出只是压在插画上，不闸。
    var overflow = bubble && boxHeightPx > 0 &&
      (Number(content.scrollHeight) || 0) > boxHeightPx + leadingSlackPx(node, fontSizePx) + 1;
    if (rendered > sourceLines || overflow) {
      setBubbleContent(content, previous);
      console.log(
        "MTNARROW-REJECT bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
          " srcLines=" + sourceLines + " rendered=" + rendered + (overflow ? " overflow=1" : "")
      );
      return;
    }
    // 记住这一版，避免后续 rebalance 按「行数不变」的前提又并回去。
    node.dataset.mtRebalanceKey = raw + "|" + Math.round(fontSizePx * 10) + "|" + Math.round(boxWidthPx);
    console.log(
      "MTNARROW bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
        " srcLines=" + sourceLines + " wasLines=" + wasLines + " rendered=" + rendered +
        " text=" + candidate.replace(/\n/g, "|").slice(0, 40)
    );
  }

  /**
   * 字号拟合结果缓存：值 = `{size, width, lines}`（2026-11-21）。
   * `width` = 行数守卫决定的排版宽度（px；0 = 没放宽）；`lines` = 探针实测行数。
   * 场景重建换新节点后靠它把放宽宽度/行数补回来，否则新节点会回到窄框、行数回弹。
   */
  function rememberFontFit(key, value, layoutWidthPx, lines) {
    fontFitCache.set(key, {
      size: value,
      width: Number(layoutWidthPx) || 0,
      lines: Number(lines) || 0
    });
    if (fontFitCache.size <= FONT_CACHE_MAX) return;
    fontFitCache.delete(fontFitCache.keys().next().value);
  }

  /**
   * 「放宽守行数」的宽度回写（2026-11-21 用户口径）。
   *
   * fit 决定的排版宽度 > 原框宽时，把节点宽度按比例放大 —— 节点锚点是
   * applyAnchorStyle 的中心定位（translate(-50%,-50%)），放大即**向两侧对称放宽**；
   * 不需要放宽（≤ 原框宽）时还原成 `wPercent`，上一轮的放宽不会残留。
   *
   * @returns 实际生效的排版宽度（px）；没有放宽返回 0。
   */
  function applyWidenedLayoutWidth(node, baseWidthPx, layoutWidthPx) {
    if (!node || !node.style || !node.dataset) return 0;
    var wPercent = Number(node.dataset.wPercent) || 0;
    var base = Number(baseWidthPx) || 0;
    var target = Number(layoutWidthPx) || 0;
    if (!(wPercent > 0) || !(base > 1)) return 0;
    if (!(target > base + 0.5)) {
      node.style.width = wPercent + "%";
      node.__mtFitLayout = 0;
      return 0;
    }
    node.style.width = (wPercent * target / base).toFixed(3) + "%";
    node.__mtFitLayout = target;
    return target;
  }

  function resetOverflowExpansion(node) {
    if (!node || !node.style) return;
    node.style.removeProperty("min-width");
    node.style.removeProperty("min-height");
    expandMaskChain(node, null);
    if (node.dataset && node.dataset.expandedForText === "true") {
      restoreFillVar(node, "--mt-fill-left", node.dataset.originalFillLeft);
      restoreFillVar(node, "--mt-fill-top", node.dataset.originalFillTop);
      restoreFillVar(node, "--mt-fill-width", node.dataset.originalFillWidth);
      restoreFillVar(node, "--mt-fill-height", node.dataset.originalFillHeight);
    }
    if (node.dataset) node.dataset.expandedForText = "";
  }

  /** 把文字节点的撑开尺寸同步到它配对的遮罩链（cover + clip 层）；尺寸为空则复位。 */
  function expandMaskChain(node, minWidth) {
    var chain = node && node.__mtMaskChain;
    if (!chain) return;
    var width = minWidth == null ? "" : minWidth;
    var height = minWidth == null ? "" : node.style.minHeight;
    chain.forEach(function (target) {
      if (!target || !target.style) return;
      if (!width) {
        target.style.removeProperty("min-width");
        target.style.removeProperty("min-height");
        return;
      }
      target.style.minWidth = width;
      target.style.minHeight = height;
    });
  }

  function restoreFillVar(node, name, value) {
    if (value) node.style.setProperty(name, value);
    else node.style.removeProperty(name);
  }

  function expandForTextOverflow(node, width, height, probe) {
    if (!node || !probe) return;
    node.style.minWidth = Math.max(width, Math.ceil(probe.scrollWidth + 2)) + "px";
    node.style.minHeight = Math.max(height, Math.ceil(probe.scrollHeight + 2)) + "px";
    expandMaskChain(node, node.style.minWidth);
    if (!node.dataset) return;
    node.dataset.expandedForText = "true";
    if (!node.classList.contains("mt-bg-solid")) return;
    node.dataset.originalFillLeft = node.style.getPropertyValue("--mt-fill-left") || "";
    node.dataset.originalFillTop = node.style.getPropertyValue("--mt-fill-top") || "";
    node.dataset.originalFillWidth = node.style.getPropertyValue("--mt-fill-width") || "";
    node.dataset.originalFillHeight = node.style.getPropertyValue("--mt-fill-height") || "";
    node.style.setProperty("--mt-fill-left", "0%");
    node.style.setProperty("--mt-fill-top", "0%");
    node.style.setProperty("--mt-fill-width", "100%");
    node.style.setProperty("--mt-fill-height", "100%");
  }

  function getOriginalTextHeight(node, bubbleHeightPx, imageHeightPx) {
    var percent = Number(node && node.dataset && node.dataset.sourceFontHeightPercent);
    if (percent > 0 && Number(imageHeightPx) > 0) {
      return Number(imageHeightPx) * percent / 100;
    }
    var lines = Math.max(1, Number(node && node.dataset && node.dataset.sourceLineCount) || 1);
    return Number(bubbleHeightPx) / lines;
  }

  /**
   * 字号区间（纯函数，可单测）。
   *
   * ⚠️ 2026-11-20 修：`FONT_ORIGINAL_SCALE`（×1.08）**从来没有生效过**。
   * 原写法 `startSize = min(originalH, …)` 之后又 `min(startSize, originalH × 1.08)` ——
   * `min(originalH, originalH×1.08)` 恒等于 `originalH`，而二分搜索的上界就是 `startSize`，
   * 于是字号永远等于原字高、1.08 那 8% 被自己吃掉了。这就是用户反复说「字号还是小了」
   * 的直接原因（实测译文墨高只有原文的 87%）。现在起点直接乘上去。
   *
   * 口径（用户 2026-11-20 逐字确认）：
   * - 起点 = **原文单行字高 × 1.08**（拿不到原字高才退「框高 × 0.78」）；
   * - 上限 = min(120px 防爆, 框高 × 0.88, 原字高 × 1.08)，但**不许压到起点之下** ——
   *   框高那道闸只用于「极端窄框」，不该把 1.08 抵消掉。
   */
  function resolveFontSizeRange(height, originalH) {
    var startSize;
    var maxFont = Math.min(FONT_ABS_MAX, height * 0.88);
    if (originalH > 0) {
      startSize = Math.min(originalH * FONT_ORIGINAL_SCALE, FONT_ABS_MAX);
      maxFont = Math.max(
        Math.min(maxFont, originalH * FONT_ORIGINAL_SCALE),
        Math.min(startSize, FONT_ABS_MAX)
      );
    } else {
      startSize = Math.min(clamp(height * FONT_BASE_RATIO, FONT_MIN, FONT_MAX), FONT_MAX);
    }
    return { startSize: startSize, maxFont: Math.max(maxFont, FONT_MIN) };
  }

  /**
   * 字号拟合：原文字高可信 → 从原字高出发（不设 52px 硬顶，只留 120px 防爆）；
   * 否则按框高×0.78 起步。离屏探针上二分 9 次，判据 scroll 尺寸溢出；
   * ×0.96（竖排 ×0.92）安全系数后仍溢出则允许把节点撑开。
   */
  /**
   * 字号拟合：原文字高可信 → 从原字高出发（不设 52px 硬顶，只留 120px 防爆）；
   * 否则按框高×0.78 起步。离屏探针上二分 9 次，判据 scroll 尺寸溢出；
   * ×0.96（竖排 ×0.92）安全系数后仍溢出则允许把节点撑开。
   *
   * @param {number} [maxBubbleWidthPx] 气泡框宽度上限（屏幕 px，2026-11-21）。
   *   宿主把「字形框 → 气泡框内壁」的可放宽宽度折成原图百分比
   *   （`max_fit_width_percent`）下发，调用方按图片显示宽度换算成 px 传入。
   *   0 / 不比排版框宽 = 没有上限（旁白 bg=none、老宿主）→ 行数守卫走旧的
   *   「字形框内缩字号」路径，不放宽。
   */
  function fitBubbleFontSize(node, bubbleWidthPx, bubbleHeightPx, imageHeightPx, maxBubbleWidthPx) {
    var width = Math.max(8, Math.round(bubbleWidthPx));
    var height = Math.max(8, Math.round(bubbleHeightPx));
    var text = String(node.textContent || "").trim();
    if (!text) return FONT_MIN;
    var vertical = node.classList.contains("mt-jp-vertical");
    // bg=none（擦字补片上的旁白/特效字）横向裕量（2026-11-19）：ML Kit 对光晕/
    // 描边字的宽度测量偏小（真机：「정화.」框宽 ≈ 真实字宽的 84%），盒宽约束会
    // 把字号压到原文的一半以下。文字居中，向两侧溢出到补片上，通常仍是同色背景。
    var fitWidth = width;
    if (node.classList.contains("mt-bg-none")) {
      fitWidth = Math.max(width, Math.round(width * FIT_NONE_WIDTH_SLACK));
    }
    // 气泡框宽度上限（2026-11-21 用户口径）：行数守卫「放宽」只能在
    // [排版框, 气泡框] 区间里做，且**不比排版框宽 1px 以上就当没有**。
    var widenCapPx = Math.round(Number(maxBubbleWidthPx) || 0);
    if (!(widenCapPx > fitWidth + 1)) widenCapPx = 0;
    var fixedPercent = Number(node.dataset.fixedFontPercent) || 0;
    if (fixedPercent > 0 && Number(imageHeightPx) > 0) {
      // 跨图续排：与上一张图同一个字号（换算成显示像素），保证接缝两侧断行一致。
      //
      // ⚠️ 「固定字号」只能当**上限**，不能当硬值（2026-09-30）：给号的宿主算字号时按
      // 「图像像素宽度」估可用宽度，而真正排版的是这里的 DOM 盒子（`.mt-bubble` 有
      // `padding:0.12em 0.34em` 的 em 内边距、两侧图显示宽度也可能有一两像素差）。
      // 只要差一点点，CJK 译文就会折行 —— 折行后文字层高度直接翻倍、从气泡里溢出来
      // （实测：盒子 266×59、内容 233×113、2 行；用户看到的正是「字超出了原来的字体位置」）。
      // 所以这里只**收不放**：放得下就照抄固定值，放不下才二分收小到塞得进去。
      var fixed = Math.round(Number(imageHeightPx) * fixedPercent / 100 * 10) / 10;
      var fixedProbe = prepareMeasureProbe(node, fitWidth, height, text, fixed);
      if (!probeOverflows(fixedProbe, node, fixed)) return fixed;
      var fixLow = FONT_ABS_MIN;
      var fixHigh = fixed;
      var fixBest = FONT_ABS_MIN;
      for (var fixStep = 0; fixStep < FONT_BINARY_STEPS; fixStep += 1) {
        var fixMid = (fixLow + fixHigh) / 2;
        fixedProbe.style.fontSize = fixMid + "px";
        if (probeOverflows(fixedProbe, node, fixMid)) {
          fixHigh = fixMid;
        } else {
          fixBest = fixMid;
          fixLow = fixMid;
        }
      }
      var fixSafety = vertical ? FONT_SAFETY_VERTICAL : FONT_SAFETY;
      return Math.round(Math.max(fixBest * fixSafety, FONT_ABS_MIN) * 10) / 10;
    }
    var originalH = Number(getOriginalTextHeight(node, height, imageHeightPx)) || 0;
    var range = resolveFontSizeRange(height, originalH);
    var startSize = range.startSize;
    var maxFont = range.maxFont;
    var sourceHeightKey = originalH > 0 ? Math.round(originalH * 10) / 10 : 0;
    // 行数守卫的决策依赖 source_line_count，必须进缓存键（2026-11-20）：
    // 同文本同框的两个气泡，原文行数不同 → strict 决策不同。
    var sourceLinesKey = vertical ? "" : "|" + Math.max(1, Math.round(Number(node.dataset.sourceLineCount) || 1));
    // 放宽上限必须进缓存键（2026-11-21）：同文本同框的两个气泡，气泡框宽度不同 →
    // 「放宽守行数」的决策不同。
    var cacheKey = "std|" + (vertical ? "v" : "h") + "|" + fitWidth + "x" + height + "|" + sourceHeightKey + sourceLinesKey + "|" + text + "|" + widenCapPx;
    var cachedFit = fontFitCache.get(cacheKey);
    if (cachedFit && Number.isFinite(cachedFit.size)) {
      var cachedProbe = prepareMeasureProbe(node, fitWidth, height, text, cachedFit.size);
      if (probeOverflows(cachedProbe, node, cachedFit.size)) {
        logFontExpansion(node, width, height, cachedFit.size, cachedProbe, "cache");
        expandForTextOverflow(node, width, height, cachedProbe);
      }
      // 缓存命中的气泡也要回写放宽宽度（场景重建会换新节点，放宽丢失 = 行数回弹）；
      // 行数从缓存带出，供均衡重排对齐（2026-11-21）。
      applyWidenedLayoutWidth(node, bubbleWidthPx, cachedFit.width);
      node.__mtFitLines = Number(cachedFit.lines) || 0;
      return cachedFit.size;
    }

    resetOverflowExpansion(node);
    var probe = prepareMeasureProbe(node, fitWidth, height, text, startSize);
    var low = FONT_ABS_MIN;
    var high = Math.max(startSize, FONT_ABS_MIN);
    var best = FONT_ABS_MIN;
    for (var step = 0; step < FONT_BINARY_STEPS; step += 1) {
      var mid = (low + high) / 2;
      probe.style.fontSize = mid + "px";
      if (probeOverflows(probe, node, mid)) {
        high = mid;
      } else {
        best = mid;
        low = mid;
      }
    }
    var safety = vertical ? FONT_SAFETY_VERTICAL : FONT_SAFETY;
    var safeSize = clamp(best * safety, FONT_ABS_MIN, maxFont);
    probe.style.fontSize = safeSize + "px";
    if (probeOverflows(probe, node, safeSize)) {
      // 到绝对下限仍装不下才撑开（极端：框比一个字还小）。撑开是最后手段，
      // 会把译文画出原文位置 —— 必须留下诊断，下一份日志能直接定位是哪个气泡、差多少。
      logFontExpansion(node, width, height, safeSize, probe, "floor");
      expandForTextOverflow(node, width, height, probe);
    }
    var normalized = Math.round(safeSize * 10) / 10;
    // ---- 行数守卫（2026-11-20，issue② 真机复发修）----
    // 拟合本身只保证「装进框里」，行数由**框高**决定 —— ML Kit 的块框常比字形高出
    // 半行以上，框高富余时「多折一行 + 字号更大」会赢，于是 `정화.` → 「净化。」被
    // 折成「净 / 化。」（Kotlin 链路同款现场，那边由 BubbleLineLimit 管）。
    //
    // ⚠️ 2026-11-21 口径升级（用户：「我的目标是行数和字号都尽量还原原文」）：
    // 旧口径全部在字形框里决策 —— 译文比原文长时要么缩字号（模拟器 b1：orig=24.6
    // 被压到 20，行数对了但字小了 19%），要么放开行数（어르신 现场：orig=53、
    // chosen=28.9、还多一行，两头都没还原）。新口径：
    //   ① 有放宽上限（气泡框 > 字形框）的对话泡：**主决策直接在 [字形框, 气泡框] 上做** ——
    //      loose 参考系 = 气泡框上「放开行数」的字号；strict = 气泡框上「守住原文行数」
    //      的字号（上限仍是原字号）。strict ≥ loose × 0.90 才守行数；选中的字号再二分
    //      出**最小**宽度（放得下就一个像素都不放宽，放宽不超气泡框）；
    //   ② 没有放宽上限（旁白 bg=none / 老宿主）：字形框内的旧 strict vs loose 口径
    //      （旁白按用户口径缩字号，不放宽）。
    if (!vertical) {
      var sourceLines = Math.max(1, Math.round(Number(node.dataset.sourceLineCount) || 1));
      var looseLines = probeLineCount(probe);
      var chosenWidth = 0;   // > fitWidth = 已放宽（applyWidenedLayoutWidth 会回写）
      // —— 决策用二分（探针复用，函数退出前恢复 fitWidth/字号）——
      function probeAtSize(sizePx) {
        probe.style.fontSize = sizePx + "px";
      }
      function fitsOverflowAt(sizePx) {
        probeAtSize(sizePx);
        return !probeOverflows(probe, node, sizePx);
      }
      function fitsLinesAt(sizePx) {
        probeAtSize(sizePx);
        // 纵向不闸（2026-11-23，用户「那个哇只有一半」第三轮）：原文字形框是韩文墨迹的
        // 紧框，中文按 1.45 行距排同两行天然比它高约一个行距 —— 纵向当硬闸会把「守住
        // 原文行数」判成装不下，字号被砍到 0.68 或干脆放开行数（4 行挤出、哇被裁一半、
        // 省略号被 break-word 强拆）。纵向超出的部分只是行距留白：文字层居中锚在字形框
        // 上，多出的部分上下对称落在气泡内部留白里，不会戳出白色泡沿。横向仍然铁面无私
        //（scrollWidth 一像素都不许超）。
        return probe.scrollWidth <= probe.clientWidth + 0.5 &&
          probeLineCount(probe) <= sourceLines;
      }
      function largestSizeWhere(predicate, lowSize, highSize) {
        var low = Math.max(FONT_ABS_MIN, lowSize);
        var high = Math.max(low, highSize);
        var found = 0;
        for (var step = 0; step < FONT_BINARY_STEPS; step += 1) {
          var mid = (low + high) / 2;
          if (predicate(mid)) {
            found = mid;
            low = mid;
          } else {
            high = mid;
          }
        }
        return found;
      }
      function roundSize(value) {
        return value > 0 ? Math.round(clamp(value * safety, FONT_ABS_MIN, maxFont) * 10) / 10 : 0;
      }
      function smallestWidthFor(sizePx, withLineLimit) {
        // 候选宽度的合格判据：行数/溢出达标（按 [withLineLimit]）。
        // 省略号串是 nowrap 片段（见 [writeBubbleContent]），所以「整串放不下」会以
        // `scrollWidth > clientWidth` 的形式被 [fitsLinesAt] 的横向闸拦下 —— 宽度二分
        // 自然就往「整串放得下」的那一档走，不需要在这里再单独判断点。
        function ok() {
          return withLineLimit ? fitsLinesAt(sizePx) : fitsOverflowAt(sizePx);
        }
        // 先验「全宽放不放得下」：放不下直接 0（调用方回退）；
        // 放得下则 found 从上限起步 —— 最小宽度恰好压在气泡框上的边界 case
        // （二分中点永远到不了右端点）才不会漏判成 0。
        probe.style.width = widenCapPx + "px";
        var okAtCap = ok();
        if (!okAtCap) return 0;
        var lo = fitWidth;
        var hi = widenCapPx;
        var found = widenCapPx;
        for (var step = 0; step < WIDEN_BINARY_STEPS; step += 1) {
          var mid = (lo + hi) / 2;
          probe.style.width = mid + "px";
          if (ok()) {
            found = mid;
            hi = mid;
          } else {
            lo = mid;
          }
        }
        probe.style.width = fitWidth + "px";
        // 放得下就不放宽（用户口径）：原框宽上就能装下 → 直接返回原框宽
        // （二分分辨率会多出零点几像素，不能当成「需要放宽」）。
        if (ok()) {
          return fitWidth;
        }
        // 落地余量（见 WIDEN_APPLY_SLACK_PX）：二分出的最小宽度正好压在折行阈值上，
        // 百分比回写的零点几像素会把 3 行翻回 4 行 —— 加 0.6px，仍不超过气泡框。
        if (found > 0) found = Math.min(widenCapPx, found + WIDEN_APPLY_SLACK_PX);
        return found;
      }
      var guardShort = isShortTranslation(String(node.dataset.translated || ""));
      var strictSize = 0;
      if (widenCapPx > 0) {
        // ① capped 主决策：loose/strict 都以**气泡框**为参考系（探针先撑到全宽）。
        probe.style.width = widenCapPx + "px";
        var capLooseRef = largestSizeWhere(fitsOverflowAt, FONT_ABS_MIN, startSize);
        var capStrictRef = capLooseRef > 0
          ? largestSizeWhere(fitsLinesAt, FONT_ABS_MIN, startSize)
          : 0;
        probe.style.width = fitWidth + "px";
        if (capLooseRef > 0) {
          var capLooseSize = roundSize(capLooseRef);
          var capStrictSize = roundSize(capStrictRef);
          var capKeepsLines = keepStrictLineCountWithFallback(
            capStrictSize, capLooseSize, guardShort, looseLines > sourceLines
          );
          var capChosen = capKeepsLines ? capStrictSize : capLooseSize;
          var capLineFallback = capKeepsLines &&
            !keepStrictLineCount(capStrictSize, capLooseSize, guardShort);
          var shrinkToCap = false;
          normalized = capChosen;
          strictSize = capStrictSize;
          // 选中的字号在 [字形框, 气泡框] 上二分「刚好够」的宽度 —— 多数气泡回到字形框。
          // 省略号串是 nowrap 片段，所以「为了不劈省略号而多放宽十几像素」是这条二分
          // 自动得出的结果（2026-11-23 真机 `哇……这`：63.6px 会劈成 `哇…｜…这`，
          // 宽度抬到「哇……」整串放得下才合格）。
          chosenWidth = smallestWidthFor(capChosen, capKeepsLines);
          // 同字号在整个 [字形框, 气泡框] 里都守不住原文行数 → **不许把「放宽」丢掉**。
          //
          // 真机现场（2026-11-23 用户「到底是什么 那句话变成三行了，本来应该是两行的」）：
          // 框 72px、放宽上限 84.4px，两行要 `3 × 25.8 + 2 × 0.15em = 85.1px` —— 差 0.7px，
          // 于是 `smallestWidthFor` 在 cap 上就判失败、退回字形框宽 72；字号保住了，
          // 行数却崩成 3 行。差零点几像素时，**用 0.4px 的字号换回一整行**显然更划算：
          // 放宽到上限，再把字号收到「上限宽度上仍然守得住原文行数」的那一档。
          if (!chosenWidth && capKeepsLines && widenCapPx > 0) {
            probe.style.width = widenCapPx + "px";
            var shrunkRef = largestSizeWhere(fitsLinesAt, FONT_ABS_MIN, capChosen);
            if (shrunkRef > 0) {
              var shrunkSize = roundSize(shrunkRef);
              probe.style.fontSize = shrunkSize + "px";
              // roundSize 的 clamp/safety 可能把字号抬回去一点点，落地前实测行数，
              // 超了就以 0.5px 为步长继续收（最多 8 步，最后仍超就不采用这一档）。
              var shrinkGuard = 0;
              while (shrunkSize > FONT_ABS_MIN &&
                probeLineCount(probe) > sourceLines && shrinkGuard < 8) {
                shrunkSize = Math.max(FONT_ABS_MIN, Math.round((shrunkSize - 0.5) * 10) / 10);
                probe.style.fontSize = shrunkSize + "px";
                shrinkGuard += 1;
              }
              if (probeLineCount(probe) <= sourceLines) {
                normalized = shrunkSize;
                chosenWidth = widenCapPx;
                shrinkToCap = true;
              }
            }
            probe.style.width = fitWidth + "px";
          }
          chosenWidth = chosenWidth || fitWidth;
          // 探针实测行数（2026-11-21）：均衡重排必须与它对齐，不能信 canvas 的亚像素误差。
          probe.style.width = chosenWidth + "px";
          probe.style.fontSize = normalized + "px";
          node.__mtFitLines = probeLineCount(probe);
          probe.style.width = fitWidth + "px";
          var appliedCapWiden = applyWidenedLayoutWidth(node, bubbleWidthPx, chosenWidth);
          console.log(
            "MTFIT linefit bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
              " src=" + sourceLines + " looseLines=" + looseLines +
              " loose=" + capLooseSize + " strict=" + capStrictSize + " chosen=" + normalized +
              " widen=" + (appliedCapWiden > 0 ? Math.round(chosenWidth) + "/" + Math.round(bubbleWidthPx) : "0") +
              " cap=" + Math.round(widenCapPx) +
              (capLineFallback ? " linefall=1" : "") +
              (shrinkToCap ? " shrink=1" : "") +
              " text=" + String(node.dataset.translated || "").slice(0, 16)
          );
        }
      } else if (looseLines > sourceLines) {
        // ② 兜底（旁白 / 老宿主）：字形框内 strict vs loose（2026-11-20 原口径）。
        var lineLow = FONT_ABS_MIN;
        var lineHigh = safeSize;
        var lineBest = 0;
        for (var lineStep = 0; lineStep < FONT_BINARY_STEPS; lineStep += 1) {
          var lineMid = (lineLow + lineHigh) / 2;
          probe.style.fontSize = lineMid + "px";
          if (probeLineCount(probe) > sourceLines || probe.scrollWidth > probe.clientWidth + 0.5) {
            lineHigh = lineMid;
          } else {
            lineBest = lineMid;
            lineLow = lineMid;
          }
        }
        strictSize = lineBest > 0
          ? Math.round(clamp(lineBest * safety, FONT_ABS_MIN, maxFont) * 10) / 10
          : 0;
        if (keepStrictLineCount(strictSize, safeSize, guardShort)) {
          normalized = strictSize;
        }
        // 探针实测行数（2026-11-21）：给均衡重排对齐用。
        probe.style.fontSize = normalized + "px";
        node.__mtFitLines = probeLineCount(probe);
        var appliedWiden = applyWidenedLayoutWidth(node, bubbleWidthPx, 0);
        console.log(
          "MTFIT linefit bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
            " src=" + sourceLines + " looseLines=" + looseLines +
            " loose=" + (Math.round(safeSize * 10) / 10) + " strict=" + strictSize + " chosen=" + normalized +
            " widen=" + (appliedWiden > 0 ? Math.round(chosenWidth) + "/" + Math.round(bubbleWidthPx) : "0") +
            " cap=" + Math.round(widenCapPx) +
            " text=" + String(node.dataset.translated || "").slice(0, 16)
        );
      } else if (Number(node.__mtFitLayout) > 0) {
        // 行数已经守住的复查帧（例如上限变化后原字号直接放得下了）：
        // 撤掉上一轮的放宽宽度，别让旧宽度残留到这一版排版里。
        applyWidenedLayoutWidth(node, bubbleWidthPx, 0);
        node.__mtFitLines = looseLines;
      }
    }
    // 字号收缩比诊断（2026-11-20）：`orig` = 宿主下发的「原文单行字高 × 1.08」，
    // `fit` = 本次真正用的字号。ratio 掉到 0.85 以下就说明是被框逼小的，不是口径问题
    // —— 上一轮「字号小」就是 ratio 长期在 0.5~0.8 之间，而日志里只有最终值看不出。
    if (originalH > 0) {
      console.log(
        "MTFITSIZE bubble=" + (node.dataset.mtLayer || node.dataset.index || "?") +
          " orig=" + (Math.round(startSize * 10) / 10) + " fit=" + normalized +
          " ratio=" + (Math.round(normalized / startSize * 100) / 100) +
          " box=" + width + "x" + height + " lines=" + (node.dataset.sourceLineCount || 1)
      );
    }
    rememberFontFit(cacheKey, normalized, chosenWidth, node.__mtFitLines || 0);
    return normalized;
  }

  /**
   * 撑开兜底的诊断（2026-10-12）：走到这里 = 缩到 8px 下限仍装不下，节点要被撑出
   * 原文位置了。打出「哪个气泡、框多大、字实际需要多大、最终几号」，下一份 logcat
   * 能直接回答「是框给小了还是译文太长」。
   */
  function logFontExpansion(node, width, height, fontSize, probe, reason) {
    var meta = node && node.dataset;
    var id = (meta && meta.mtLayer) || (meta && meta.index) || "?";
    console.log(
      "MTFONT expand reason=" + reason + " bubble=" + id +
        " box=" + width + "x" + height +
        " need=" + Math.ceil(probe.scrollWidth) + "x" + Math.ceil(probe.scrollHeight) +
        " font=" + fontSize +
        " text=" + String((meta && meta.translated) || "").slice(0, 24)
    );
  }

  function dynamicStrokeWidth(fontSize) {
    var width = clamp((Number(fontSize) || 0) * STROKE_RATIO, 1.8, 4.2);
    return Math.round(width * 10) / 10;
  }

  /**
   * 节点最终该用多宽的描边（并挂上 `.mt-no-stroke` 类）。
   *
   * 宿主按「背景多色 或 原文自带描边」判定后下发 `needs_stroke`（见 [BackgroundOutlinePolicy]）；
   * 这一层只负责执行。**没下发字段时保留描边** —— 老版本宿主的场景 JSON 里没有这个键，
   * 走 `undefined === false` 为假 → 与改动前完全一致。
   */
  function applyStrokeWidth(node, fontSize) {
    if (!node || !node.style || !node.classList) return 0;
    var noStroke = node.dataset && node.dataset.mtNoStroke === "1";
    var width = noStroke ? 0 : dynamicStrokeWidth(fontSize);
    node.classList.toggle("mt-no-stroke", noStroke);
    node.style.setProperty("--mt-stroke-width", width.toFixed(1) + "px");
    return width;
  }

  // ---------------------------------------------------------------------------
  // 挂载宿主与位置同步（overlay-host.js + lifecycle-position.js 精简移植）
  // ---------------------------------------------------------------------------

  var layersByHost = new WeakMap();
  var layers = new Set();
  var overlaysById = new Map();
  // 接缝覆盖层：一条图缝一个 root（key = seam_key），跨两张图只画「一块盖板 + 一份译文」。
  var seamsByKey = new Map();
  var frameSyncHandle = 0;

  function isScrollHost(node) {
    if (!node || typeof getComputedStyle !== "function") return false;
    var style = getComputedStyle(node);
    var scrollValues = /(auto|scroll|overlay|hidden)/;
    var scrolls = scrollValues.test(String(style.overflowY || "").toLowerCase()) ||
      scrollValues.test(String(style.overflowX || "").toLowerCase());
    if (!scrolls) return false;
    return node.scrollHeight > node.clientHeight + 4 || node.scrollWidth > node.clientWidth + 4;
  }

  function isDocumentHost(node) {
    return !node || node === document.documentElement || node === document.body;
  }

  /** 宿主选择：目标最近的可滚动祖先（覆盖层与原图共享滚动上下文，滚动由合成线程一起移动）；没有就退回 documentElement。 */
  function resolveOverlayHost(target) {
    var node = target && target.parentElement;
    while (node && node !== document.documentElement) {
      if (isScrollHost(node)) return node;
      node = node.parentElement;
    }
    return document.documentElement;
  }

  function ensureHostPosition(host) {
    if (!host || isDocumentHost(host) || typeof getComputedStyle !== "function" || !host.style) return;
    var position = getComputedStyle(host).position;
    if (!position || position === "static") host.style.position = "relative";
  }

  function pruneEmptyLayers(keep) {
    layers.forEach(function (layer) {
      if (layer === keep) return;
      if (!layer || !layer.isConnected) {
        layers.delete(layer);
        return;
      }
      if (layer.childElementCount > 0) return;
      layer.remove();
      layers.delete(layer);
    });
  }

  function ensureLayerOnHost(target) {
    var host = resolveOverlayHost(target);
    var known = layersByHost.get(host);
    if (known && known.isConnected) {
      pruneEmptyLayers(known);
      return known;
    }
    ensureHostPosition(host);
    var layer = document.createElement("div");
    layer.className = "mt-overlay-layer";
    layer.dataset.mtOverlay = "true";
    host.appendChild(layer);
    layersByHost.set(host, layer);
    layers.add(layer);
    pruneEmptyLayers(layer);
    return layer;
  }

  /**
   * 可视矩形：与所有 overflow 裁剪祖先求交（否则横滑列表会算错）。
   * 横向被裁切时用 clip-path: inset(0 R 0 L) 收边，不卸载重建。
   */
  function visibleRectOf(target, rect) {
    var visible = { left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom };
    var node = target.parentElement;
    while (node && node !== document.documentElement) {
      var style;
      try { style = getComputedStyle(node); } catch (err) { style = null; }
      if (style) {
        var ox = String(style.overflowX || "").toLowerCase();
        var oy = String(style.overflowY || "").toLowerCase();
        var clipsX = ox === "hidden" || ox === "clip" || ox === "auto" || ox === "scroll";
        var clipsY = oy === "hidden" || oy === "clip" || oy === "auto" || oy === "scroll";
        if (clipsX || clipsY) {
          var hostRect = node.getBoundingClientRect();
          if (clipsX) {
            visible.left = Math.max(visible.left, hostRect.left);
            visible.right = Math.min(visible.right, hostRect.right);
          }
          if (clipsY) {
            visible.top = Math.max(visible.top, hostRect.top);
            visible.bottom = Math.min(visible.bottom, hostRect.bottom);
          }
          if (visible.right <= visible.left || visible.bottom <= visible.top) return null;
        }
      }
      node = node.parentElement;
    }
    return visible;
  }

  /**
   * 把「百分比空间算出来的倾角」换算成**屏幕角度**并写回译文节点。
   *
   * 为什么必须换算（2026-09-29 用户反馈「倾斜文本角度和宽度都不对 / 没有完全覆盖」的根因）：
   * 多边形与 `rotation_deg` 都是在**图像百分比空间**里表达的，而 CSS `rotate()` 作用在
   * **屏幕像素**上。图片不是正方形时这两个空间的角度不相等 —— 实测 900×1400 的图上同一个
   * 斜排：百分比空间 13.07°，换成像素是 **19.86°**。遮罩用的是 `clip-path`（百分比直接映射到
   * 元素盒子，形状本来就是对的），只有译文节点的 `rotate()` 会偏；不换算就成了
   * 「遮罩 20°、文字 13°」——文字从遮罩里斜着露出来，看起来就是「没盖住 + 角度不对」。
   *
   * 这个 bug 与 OCR 引擎无关：PaddleOCR 的真实四边形同样会偏（实测 11.30° vs 真实 20°）。
   */
  function applyAspectCorrectedTilt(nodes, rootWidth, rootHeight) {
    if (!nodes || !nodes.length) return;
    var sx = Number(rootWidth);
    var sy = Number(rootHeight);
    if (!(sx > 0) || !(sy > 0)) return;
    nodes.forEach(function (node) {
      if (!node || !node.dataset || !node.dataset.mtTiltPolygon) return;
      var polygon = null;
      try {
        polygon = JSON.parse(node.dataset.mtTiltPolygon);
      } catch (err) {
        polygon = null;
      }
      if (!polygon) return;
      // 透视变换（2026-11-21）：有真实四角点时，把文字框按**齐次映射**贴到四边形上
      // —— 不再只有 rotate。画在斜置/透视面板上的台词（用户：「没有倾斜度，也没有
      // 透视形变」）会跟着原图的梯形一起变形。退化/放宽过的节点回退为纯旋转。
      var perspective = perspectiveTransformForNode(node, polygon, sx, sy);
      if (perspective) {
        node.style.setProperty("--mt-base-transform", "translate(-50%, -50%) " + perspective);
        return;
      }
      var angle = sanitizeRenderRotationDeg(
        polygonRotationDeg(polygon, sx, sy),
        Number(node.dataset.wPercent) || 0,
        Number(node.dataset.hPercent) || 0,
        node.classList.contains("mt-jp-vertical")
      );
      // 只在真的需要倾斜时改写：轴对齐的多边形 polygonRotationDeg 返回 0，
      // 覆盖成 rotate(0.00deg) 与原来的 translate(-50%,-50%) 等价。
      node.style.setProperty(
        "--mt-base-transform",
        "translate(-50%, -50%) rotate(" + angle.toFixed(2) + "deg)"
      );
    });
  }

  /**
   * 「文字框 → 文字四边形」的透视矩阵（2026-11-21）。
   *
   * 解 8 元线性方程组求单应矩阵 H（`(x,y,1) → (u,v,1)` 齐次坐标），再拼成 CSS
   * `matrix3d`。只处理「节点宽度 == 原始框宽」的节点：放宽过的节点（`__mtFitLayout`）
   * 的排版宽度与四边形对应的框不同，硬套会把文字拉变形，交给 rotate 兜底。
   *
   * @return `matrix3d(...)` 字符串；退化/不适用返回 null。
   */
  function perspectiveTransformForNode(node, polygon, rootWidth, rootHeight) {
    if (!node || !node.dataset || !Array.isArray(polygon) || polygon.length !== 4) return null;
    if (node.classList.contains("mt-jp-vertical")) return null;
    var wPct = Number(node.dataset.wPercent) || 0;
    var hPct = Number(node.dataset.hPercent) || 0;
    if (!(wPct > 0) || !(hPct > 0)) return null;
    // 放宽过的节点（宽度 ≠ 原始框宽）跳过：四边形只对原始框成立。
    var styled = parseFloat(node.style.width);
    if (isFinite(styled) && Math.abs(styled - wPct) > 0.05) return null;
    var boxX = Number(node.dataset.xPercent) || 0;
    var boxY = Number(node.dataset.yPercent) || 0;
    var boxW = wPct / 100 * rootWidth;
    var boxH = hPct / 100 * rootHeight;
    if (!(boxW > 1) || !(boxH > 1)) return null;
    var centerX = boxX / 100 * rootWidth + boxW / 2;
    var centerY = boxY / 100 * rootHeight + boxH / 2;
    var corners = orderQuadCorners(polygon.map(function (point) {
      return {
        x: Number(point && point.x) / 100 * rootWidth,
        y: Number(point && point.y) / 100 * rootHeight
      };
    }));
    if (!corners) return null;
    // 纯旋转/纯缩放的四边形（上下边平行且等长）继续走 rotate：透视矩阵与旧行为
    // 视觉等价，但会改变既有测试与渲染路径；只有**真的出现透视/剪切**时才启用。
    var topX = corners[1].x - corners[0].x;
    var topY = corners[1].y - corners[0].y;
    var bottomX = corners[2].x - corners[3].x;
    var bottomY = corners[2].y - corners[3].y;
    var topLength = Math.hypot(topX, topY);
    var bottomLength = Math.hypot(bottomX, bottomY);
    if (!(topLength > 1) || !(bottomLength > 1)) return null;
    var topAngle = Math.atan2(topY, topX) * 180 / Math.PI;
    var bottomAngle = Math.atan2(bottomY, bottomX) * 180 / Math.PI;
    var angleDelta = Math.abs(topAngle - bottomAngle);
    var lengthDelta = Math.abs(topLength - bottomLength) / ((topLength + bottomLength) / 2);
    if (angleDelta <= PERSPECTIVE_MIN_ANGLE_DEG && lengthDelta <= PERSPECTIVE_MIN_LENGTH_RATIO) {
      return null;
    }
    // 源框四角（相对节点中心）→ 目标四边形四角（相对节点中心）。
    var halfW = boxW / 2;
    var halfH = boxH / 2;
    var source = [
      { x: -halfW, y: -halfH },
      { x: halfW, y: -halfH },
      { x: halfW, y: halfH },
      { x: -halfW, y: halfH }
    ];
    var target = corners.map(function (point) {
      return { x: point.x - centerX, y: point.y - centerY };
    });
    var matrix = quadHomographyMatrix(source, target);
    return matrix;
  }

  /**
   * 四个点按「离包围盒四角最近」排成 TL / TR / BR / BL（倾斜 < 45° 时稳定）。
   * 任一点被重复分配（四边形退化成三角形）时返回 null。
   */
  function orderQuadCorners(points) {
    if (!points || points.length !== 4) return null;
    var minX = Infinity;
    var maxX = -Infinity;
    var minY = Infinity;
    var maxY = -Infinity;
    points.forEach(function (point) {
      minX = Math.min(minX, point.x);
      maxX = Math.max(maxX, point.x);
      minY = Math.min(minY, point.y);
      maxY = Math.max(maxY, point.y);
    });
    function nearest(px, py, used) {
      var best = null;
      var bestDistance = Infinity;
      points.forEach(function (point, index) {
        if (used.indexOf(index) >= 0) return;
        var dx = point.x - px;
        var dy = point.y - py;
        var distance = dx * dx + dy * dy;
        if (distance < bestDistance) {
          bestDistance = distance;
          best = index;
        }
      });
      return best;
    }
    var used = [];
    var tl = nearest(minX, minY, used);
    if (tl == null) return null;
    used.push(tl);
    var tr = nearest(maxX, minY, used);
    if (tr == null) return null;
    used.push(tr);
    var br = nearest(maxX, maxY, used);
    if (br == null) return null;
    used.push(br);
    var bl = nearest(minX, maxY, used);
    if (bl == null) return null;
    return [points[tl], points[tr], points[br], points[bl]];
  }

  /**
   * 4 组点对（src→dst，顺序一致）→ 单应矩阵 → CSS `matrix3d` 字符串。
   * 高斯消元 8×8；退化（行列式≈0）返回 null。
   */
  function quadHomographyMatrix(source, target) {
    var rows = [];
    for (var i = 0; i < 4; i += 1) {
      var x = source[i].x;
      var y = source[i].y;
      var u = target[i].x;
      var v = target[i].y;
      rows.push([x, y, 1, 0, 0, 0, -u * x, -u * y, u]);
      rows.push([0, 0, 0, x, y, 1, -v * x, -v * y, v]);
    }
    for (var col = 0; col < 8; col += 1) {
      var pivot = col;
      for (var r = col + 1; r < 8; r += 1) {
        if (Math.abs(rows[r][col]) > Math.abs(rows[pivot][col])) pivot = r;
      }
      if (Math.abs(rows[pivot][col]) < 1e-9) return null;
      var tmp = rows[col];
      rows[col] = rows[pivot];
      rows[pivot] = tmp;
      var divisor = rows[col][col];
      for (var c = col; c < 9; c += 1) rows[col][c] /= divisor;
      for (var r2 = 0; r2 < 8; r2 += 1) {
        if (r2 === col) continue;
        var factor = rows[r2][col];
        if (!factor) continue;
        for (var c2 = col; c2 < 9; c2 += 1) rows[r2][c2] -= factor * rows[col][c2];
      }
    }
    var h = [
      rows[0][8], rows[1][8], rows[2][8],
      rows[3][8], rows[4][8], rows[5][8],
      rows[6][8], rows[7][8], 1
    ];
    if (!h.every(function (value) { return isFinite(value); })) return null;
    // CSS matrix3d 列主序：H = [[a,b,c],[d,e,f],[g,h,i]] →
    // matrix3d(a, d, 0, g,  b, e, 0, h,  0, 0, 1, 0,  c, f, 0, i)
    return "matrix3d(" + [
      h[0], h[3], 0, h[6],
      h[1], h[4], 0, h[7],
      0, 0, 1, 0,
      h[2], h[5], 0, h[8]
    ].map(function (value) { return Number(value).toFixed(6); }).join(", ") + ")";
  }

  /**
   * 目标 `<img>` 当前的内容地址（虚拟化阅读器会换内容，见 [syncOverlayPosition]）。
   * canvas 没有 src，返回空串（那种情况下不做这个判定）。
   */
  function targetImageSrc(target) {
    if (!target) return "";
    var raw = target.currentSrc || target.src || target.getAttribute && target.getAttribute("src") || "";
    return String(raw || "");
  }

  function syncOverlayPosition(entry) {
    if (!entry || !entry.target || !entry.root.isConnected) return;
    if (!entry.target.isConnected) {
      destroyOverlay(entry);
      return;
    }
    var rect = entry.target.getBoundingClientRect();
    if (!(rect.width >= 2) || !(rect.height >= 2)) {
      entry.root.style.display = "none";
      entry.fontPending = true;
      return;
    }
    // 元素被阅读器回收给了**别的图**：这块覆盖层不属于当前画面，整体卸掉（2026-10-03）。
    // 只认元素会导致「上一页的译文留在新画面上」（用户反馈「有时候不属于这个界面的译文会出现」），
    // 而虚拟化阅读器（Lezhin）恰恰会复用 `<img>`：元素还在、`isConnected` 为真、内容已换。
    if (entry.targetSrc) {
      var nowSrc = targetImageSrc(entry.target);
      if (nowSrc && nowSrc !== entry.targetSrc) {
        console.log("MTSTALE drop image=" + entry.imageId + " reason=target_src_changed");
        destroyOverlay(entry);
        return;
      }
    }
    var layer = entry.layer && entry.layer.isConnected ? entry.layer : ensureLayerOnHost(entry.target);
    entry.layer = layer;
    if (entry.root.parentElement !== layer) layer.appendChild(entry.root);
    var layerRect = layer.getBoundingClientRect();
    var visible = visibleRectOf(entry.target, rect);

    var maskStyle = entry.root.style;
    var maskUrl = entry.cleanedUrl ? maskCssValue(entry.cleanedUrl) : "";
    if (maskUrl) {
      if (maskStyle.getPropertyValue("--mt-cleaned-image") !== maskUrl) {
        maskStyle.setProperty("--mt-cleaned-image", maskUrl);
      }
    } else if (maskStyle.getPropertyValue("--mt-cleaned-image")) {
      maskStyle.removeProperty("--mt-cleaned-image");
    }

    entry.root.style.display = "block";
    if (!visible) {
      entry.root.style.visibility = "hidden";
      entry.fontPending = true;
      return;
    }
    entry.root.style.visibility = "";
    var clipLeft = Math.max(0, visible.left - rect.left);
    var clipRight = Math.max(0, rect.right - visible.right);
    if (clipLeft > 0.5 || clipRight > 0.5) {
      entry.root.style.clipPath = "inset(0 " + clipRight.toFixed(1) + "px 0 " + clipLeft.toFixed(1) + "px)";
    } else {
      entry.root.style.removeProperty("clip-path");
    }

    // 覆盖层与原图在同一个滚动容器里：这个差值在滚动中恒定 —— 只在布局变化时写入，
    // 滚动期间零写入，由合成线程一起移动（不会「拖拽感」「跳走又跳回」）。
    var nextRect = {
      left: Math.round(rect.left - layerRect.left),
      top: Math.round(rect.top - layerRect.top),
      width: Math.round(rect.width),
      height: Math.round(rect.height)
    };
    var last = entry.lastRect;
    var positionChanged = !last || last.left !== nextRect.left || last.top !== nextRect.top;
    var sizeChanged = !last || last.width !== nextRect.width || last.height !== nextRect.height;
    if (positionChanged || sizeChanged) {
      entry.root.style.left = nextRect.left + "px";
      entry.root.style.top = nextRect.top + "px";
      entry.root.style.width = nextRect.width + "px";
      entry.root.style.height = nextRect.height + "px";
      entry.lastRect = nextRect;
      // 百分比 → 像素的倾角换算依赖 root 尺寸，所以只在尺寸变化时重算（滚动期零写入）。
      applyAspectCorrectedTilt(entry.textNodes, nextRect.width, nextRect.height);
    }

    // 平移只更新根坐标；尺寸不变绝不重测文字（避免滚动抖动）。
    // 但 rect 无效期挂起的气泡（mtFontPending）在尺寸恢复后必须补一次适配。
    var pendingFontFit = entry.fontPending === true || entry.textNodes.some(function (node) {
      return node.isConnected && !node.style.fontSize;
    });
    // 锚点回稳后的补拟合（2026-11-23，用户「那个哇只有一半」第二轮）：首次拟合可能
    // 发生在锚点 <img> 还在加载/虚拟化搬移的时刻 —— rect.height 短暂失真（过大 →
    // bubbleHeightPx 被放大 → 纵向溢出闸永远不触发 → 字号停在原字号、行数爆掉，
    // 现场 와/이건 泡 4 行挤出上沿被裁；过小 → 字号被压扁）。之后锚点回稳，root 只
    // 平移（尺寸不变）→「尺寸不变绝不重测」让那一次坏拟合永远留在屏上。这里记住
    // **拟合时**的锚点高度，之后与它差超过 1px 就重新置上 fontPending（本次循环回落）。
    if (entry.lastFitAnchorHeight != null &&
      Math.abs(rect.height - entry.lastFitAnchorHeight) > 1) {
      entry.fontPending = true;
    }
    if (!sizeChanged && !pendingFontFit) return;

    entry.textNodes.forEach(function (node) {
      if (!node.isConnected) return;
      var wPercent = Number(node.dataset.wPercent) || 0;
      var hPercent = Number(node.dataset.hPercent) || 0;
      var bubbleWidthPx = rect.width * wPercent / 100;
      var bubbleHeightPx = rect.height * hPercent / 100;
      if (bubbleWidthPx < 2 || bubbleHeightPx < 2) {
        node.dataset.mtFontPending = "1";
        entry.fontPending = true;
        return;
      }
      node.dataset.mtFontPending = "";
      entry.fontPending = false;
      entry.lastFitAnchorHeight = rect.height;
      // 放宽上限 = 气泡框宽度（原图百分比 → 屏幕 px，2026-11-21）。fit 内部用它
      // 二分「最小放宽宽度」保住原字号 + 原文行数；0 = 没上限（旁白/老宿主）。
      var widenCapPx = rect.width * (Number(node.dataset.maxFitWidthPercent) || 0) / 100;
      var fitted = fitBubbleFontSize(node, bubbleWidthPx, bubbleHeightPx, rect.height, widenCapPx);
      node.style.fontSize = fitted.toFixed(1) + "px";
      applyStrokeWidth(node, fitted);
      // 对话泡「按需放宽」（2026-11-20 用户口径，2026-11-21 升级）：主路径挪进了
      // fitBubbleFontSize（字号 + 宽度一起决策，探针同引擎度量，__mtFitLayout > 0 =
      // 已放宽）。这里只剩旧版 canvas 兜底 —— fit 没定宽度时（老宿主没下发上限）
      // 才按 chosen 字号试一次。
      // 必须在均衡重排之前 —— 重排按传入宽度选断点，宽度定错断点就白排了。
      var layoutWidthPx = Number(node.__mtFitLayout) || 0;
      if (!(layoutWidthPx > bubbleWidthPx)) {
        layoutWidthPx = 0;
        try {
          layoutWidthPx = widenBubbleForSourceLines(
            node, bubbleWidthPx, bubbleHeightPx, fitted, rect.width
          );
        } catch (err) {
          layoutWidthPx = 0;
        }
      }
      var wrapWidthPx = layoutWidthPx > 0 ? layoutWidthPx : bubbleWidthPx;
      // 字号定了之后做一次「词边界 + 像素宽」均衡重排（2026-10-14）：
      // 保持行数不变，只换断点；断不开就保持现状（见 rebalanceTextNode）。
      // 行数以探针实测为准（2026-11-21）—— canvas 量宽有亚像素差，别让它写错行数。
      try {
        rebalanceTextNode(node, wrapWidthPx, fitted, Number(node.__mtFitLines) || 0);
      } catch (err) {
        // 重排失败不能拖垮渲染：保持原断行。
      }
      // 行数还原（2026-11-20 旁白 / 2026-11-23 对话泡）：必须放在均衡重排之后 ——
      // 重排按**整框宽**换断点，先还原会被它按原宽重新并回更少的行。
      try {
        restoreSourceLineCount(node, wrapWidthPx, bubbleHeightPx, fitted);
      } catch (err) {
        // 收紧失败只是行数不齐，不能拖垮渲染。
      }
    });
  }

  function destroyOverlay(entry) {
    if (entry.root && entry.root.isConnected) entry.root.remove();
    overlaysById.delete(entry.imageId);
    stopFrameSyncIfIdle();
  }

  /** 帧同步只在「一个覆盖层都没有」时停：接缝覆盖层与 loading 框也要跟着一起同步。 */
  function hasLiveOverlays() {
    return overlaysById.size > 0 || seamsByKey.size > 0 || loadingById.size > 0;
  }

  function stopFrameSyncIfIdle() {
    if (!hasLiveOverlays()) stopFrameSync();
  }

  function syncAllOverlays() {
    overlaysById.forEach(function (entry) {
      try {
        syncOverlayPosition(entry);
      } catch (err) {
        // 单个覆盖层同步失败不能拖垮整页。
      }
    });
    seamsByKey.forEach(function (entry) {
      try {
        syncSeamPosition(entry);
      } catch (err) {
        // 接缝覆盖层同步失败同样只影响它自己。
      }
    });
    loadingById.forEach(function (entry) {
      try {
        syncLoadingPosition(entry);
      } catch (err) {
        // loading 框同步失败不能拖垮整页。
      }
    });
  }

  function startFrameSync() {
    if (frameSyncHandle) return;
    var tick = function () {
      frameSyncHandle = 0;
      if (!hasLiveOverlays()) return;
      syncAllOverlays();
      frameSyncHandle = window.requestAnimationFrame(tick);
    };
    frameSyncHandle = window.requestAnimationFrame(tick);
  }

  function stopFrameSync() {
    if (frameSyncHandle) {
      window.cancelAnimationFrame(frameSyncHandle);
      frameSyncHandle = 0;
    }
  }

  // ---------------------------------------------------------------------------
  // 场景构建（render-scene.js 精简移植：冻结的纯数据 + 渲染器）
  // ---------------------------------------------------------------------------

  var LAYER_TYPES = Object.freeze({ COVER: "cover", TEXT: "text", DEBUG: "debug", LOADING: "loading" });

  function createRenderLayer(value) {
    if (!Object.values(LAYER_TYPES).includes(value && value.type)) {
      throw new TypeError("Unknown render layer type: " + (value && value.type));
    }
    var id = String(value.id || "").trim();
    if (!id) throw new TypeError("Render layer id is required");
    return Object.freeze({
      id: id,
      type: value.type,
      active: value.active !== false,
      geometry: Object.freeze(Object.assign({}, value.geometry || {})),
      content: value.content ? Object.freeze(Object.assign({}, value.content)) : null
    });
  }

  /**
   * RenderScene：不可变数据（Object.freeze）。layers 顺序 = 挂载顺序：
   * cover 层全部在前，text 层全部在后（相邻遮罩不能盖住别人的译文）。
   */
  function createRenderScene(id, payload) {
    var bubbles = Array.isArray(payload.bubbles) ? payload.bubbles : [];
    // §11 三级背景降级：复合清理图（带内）+ 整页清理图（带外）。跨页分段渲染依赖它们。
    sceneCleanedUrls = {
      composite: payload.cleaned_url || null,
      page: payload.page_cleaned_url || null
    };
    var layers = [];
    bubbles.forEach(function (bubble, index) {
      var bubbleId = String(bubble && bubble.id || "b" + index);
      // 单个气泡的渲染异常不能拖垮整页：坏气泡跳过，其余照常上屏。
      var coverNode = null;
      var clipNodes = [];
      try {
        clipNodes = createCoverLayers(bubble, index);
        coverNode = clipNodes.length > 0 ? clipNodes[0].querySelector(".mt-cover-only") : null;
      } catch (err) {
        coverNode = null;
        clipNodes = [];
      }
      clipNodes.forEach(function (clipNode, segIndex) {
        layers.push(createRenderLayer({
          id: bubbleId + ":cover" + (segIndex > 0 ? ":" + segIndex : ""),
          type: LAYER_TYPES.COVER,
          geometry: { box: resolveBubbleCoverBox(bubble) },
          content: { node: clipNode }
        }));
      });
      var textNode = null;
      try {
        textNode = createTextNode(bubble, index);
      } catch (err) {
        textNode = null;
      }
      if (textNode) {
        // 行结构完全交给「字号拟合（行数守卫）+ 像素感知均衡断行」两层
        // （2026-11-20，「정화. → 净/化。」终修）：以前这里按 source_line_count 用
        // 字符数 DP **强制**把译文拆成 N 行 —— sourceLineCount 被 OCR 误报抬高一
        // （爆炸泡被接缝横切，一行读成两个 lineBox）时，任何拟合守卫都拦不住它：
        // DP 在拟合之后直接把 3 个字劈成「净 / 化。」（末行 ≤2 字还有 +45 加分）。
        // 现在显示原始译文：拟合按行数守卫选字号，rebalanceTextNode 按拟合后的
        // 实际行数做词边界均衡 —— 行数错了也不再产生「按字数硬拆」的排版。
        // 2026-11-22：上屏文本同样先清 CJK 邻接空格（与 createTextNode 同口径）——
        // 这里是 DOM 链路真正显示的内容，pre-line 会把残留空格原样画出来。
        var displayText = stripCjkJoinerSpaces(cleanRenderableText(bubble.translated_text)) ||
          cleanRenderableText(bubble.original_text);
        var vertical = shouldUseVerticalLayout(bubble, displayText);
        textNode.classList.toggle("mt-jp-vertical", vertical);
        var contentNode = document.createElement("div");
        contentNode.className = "mt-bubble-content";
        setBubbleContent(contentNode, displayText);
        // 对齐必须跟随 bubble.alignment（2026-11-01 修）：这里以前硬编码 center，
        // 而 `.mt-align-*` 类又没有对应 CSS，导致左/右对齐的原文一律被译成居中。
        // 对齐只影响**行内**排版，文字块本身的宽度/位置仍由 bubble 框决定。
        contentNode.style.width = "100%";
        contentNode.style.textAlign = normalizeAlignment(bubble.alignment);
        contentNode.style.whiteSpace = "pre-line";
        // bg=none + 居中 + 非跨图固定字号：渲染宽度与字号拟合的横向裕量对齐
        //（2026-11-19 修「净/化。」折行——拟合给了裕量字号，渲染层仍按盒宽折行）。
        // 文字居中，向两侧对称溢出到擦字补片上（通常同色背景）。
        //
        // ⚠️ 负 margin 必须**两侧都给**（2026-11-20，用户「旁白偏左的」）：
        // `.mt-bubble` 是 `display:flex; align-items:center`，交叉轴居中按 **margin box**
        // 计算。只给 marginLeft 时 margin box = 125% − 12.5% = 112.5%，居中之后内容盒
        // 中心被拉左 (125−100)/4 = 6.25% 框宽 —— headless Chrome 实测：400px 宽的旁白
        // 框，内容中心在 196.15 而框中心在 220.00，**偏左 23.85px ≈ 一个字**。
        // 两侧同值时 margin box = 100%，居中即真正对称（实测偏移 0.01px）。
        // solid 气泡不走这条分支，所以只有旁白/无框文字会歪。
        if (contentNode.style.textAlign === "center" &&
            String(bubble.bg_type || "").toLowerCase() !== "solid" && Number(bubble.fixed_font_percent || 0) === 0) {
          var slackMargin = (-(100 * (FIT_NONE_WIDTH_SLACK - 1)) / 2) + "%";
          contentNode.style.width = (100 * FIT_NONE_WIDTH_SLACK) + "%";
          contentNode.style.marginLeft = slackMargin;
          contentNode.style.marginRight = slackMargin;
        }
        // 标点挤压（2026-11-19）：全角句号/逗号的字身格是一整个字宽，但字形只占
        // 格子左下角 —— 居中排版按整格计算，视觉上文字被推向左边（用户：「其实是
        // 有个句号，所以让本来居中的文字看起来不居中了」）。居中文本启用 halt
        // （半宽标点变体，Source Han Sans / Noto Sans CJK 均支持），这是 CJK 排版
        // 的标准做法；字体不支持时静默回退整宽，不产生回归。
        if (contentNode.style.textAlign === "center") {
          // 挂在气泡节点上：font-feature-settings 可继承到 content，
          // 且 measureTextPx 要从 node 的 computed style 读到 halt 做测宽修正。
          textNode.style.fontFeatureSettings = '"halt" 1';
        }
        textNode.appendChild(contentNode);
        // 字号兜底撑开时，实底遮罩必须同步撑满（否则译文张到框外、原文露在外面）。
        // 只对 solid 生效：清理图背景的贴图数学相对节点自身尺寸，撑开会错位。
        // 分片场景下多块遮罩各自撑开；这里把整条链都挂上，保证没有一块漏掉。
        if (clipNodes.length > 0 && coverNode && coverNode.classList.contains("mt-bg-solid")) {
          var maskChain = [];
          clipNodes.forEach(function (clipNode) {
            var inner = clipNode.querySelector(".mt-cover-only");
            if (inner) maskChain.push(inner, clipNode);
          });
          if (maskChain.length > 0) textNode.__mtMaskChain = maskChain;
        }
        layers.push(createRenderLayer({
          id: bubbleId + ":text",
          type: LAYER_TYPES.TEXT,
          geometry: { box: { x: Number(bubble.x) || 0, y: Number(bubble.y) || 0, w: Number(bubble.w) || 0, h: Number(bubble.h) || 0 } },
          content: { node: textNode }
        }));
      }
    });
    return Object.freeze({
      id: String(id || ""),
      surface: Object.freeze({ width: Number(payload.surface_width) || 0, height: Number(payload.surface_height) || 0 }),
      layers: Object.freeze(layers)
    });
  }

  // ---------------------------------------------------------------------------
  // loading 框（2026-10-02）
  //
  // 参考项目 `C:\homework\translator` 在漫画链路上会先给目标图挂一个 `.mt-loading-card`
  // （半透明胶囊 + 阶段文案：「识别当前页…」「翻译文字中…」「渲染结果…」），
  // 处理完再换成译文覆盖层。这里做同一件事，只是文案由 Kotlin 侧按阶段下发：
  // 单张图要走「下载解码 → OCR → 翻译 → 擦字渲染」，RIDI/Lezhin 这种大图上动辄 2–5 秒，
  // 没有卡片就是「盯着原图干等」。
  //
  // 三个容易做错的点：
  // 1. **锚点取「可见部分的中心」**：webtoon 一张图能有 3000px 高，图片中心在屏幕外，
  //    按图片中心摆等于没显示（参考项目的 getLoadingOverlayCardPosition 同理）；
  // 2. 卡片挂在**和译文覆盖层同一个 layer** 里，跟着滚动一起被合成线程搬运，不抖不飘；
  // 3. **任何出口都要清掉**（成功贴图 / 无文字 / 失败 / 停止会话 / 切「原文」/ 页面跳转），
  //    否则页面上会永久留一个"正在翻译"的胶囊 —— 那比没有 loading 更糟。
  // ---------------------------------------------------------------------------

  var loadingById = new Map();
  var DEFAULT_LOADING_LABEL = "OCR + 翻译中…";

  /** 视口尺寸兜底：极少数环境下 innerWidth/Height 拿不到，退回 documentElement 的盒子。 */
  function viewportSize() {
    var width = Number(window.innerWidth) || 0;
    var height = Number(window.innerHeight) || 0;
    if (!(width > 0) || !(height > 0)) {
      try {
        var docRect = document.documentElement.getBoundingClientRect();
        if (!(width > 0)) width = Number(docRect.width) || 0;
        if (!(height > 0)) height = Number(docRect.height) || 0;
      } catch (err) {
        // 量不到就按 0 处理：下面的 clamp 会用图片自己的边界兜底。
      }
    }
    return { width: width, height: height };
  }

  /** 图片元素：与场景同一条查找规则（扫描脚本打的 data-mt-id，兜底用元素 id）。 */
  function findImageTarget(imageId) {
    var id = String(imageId == null ? "" : imageId);
    if (!id) return null;
    return document.querySelector('[data-mt-id="' + id + '"]') || document.getElementById(id);
  }

  /** 卡片相对 layer 的落点：目标矩形 ∩ 被裁剪后的可见部分 ∩ 视口，取三者交集的中心。 */
  function loadingAnchor(entry) {
    var target = entry.target;
    if (!target || !target.isConnected) return null;
    var rect = target.getBoundingClientRect();
    if (!(rect.width >= 2) || !(rect.height >= 2)) return null;
    var visible = visibleRectOf(target, rect);
    if (!visible) return null;
    var view = viewportSize();
    var left = Math.max(rect.left, visible.left, 0);
    var right = Math.min(rect.right, visible.right, view.width > 0 ? view.width : rect.right);
    var top = Math.max(rect.top, visible.top, 0);
    var bottom = Math.min(rect.bottom, visible.bottom, view.height > 0 ? view.height : rect.bottom);
    if (!(right > left) || !(bottom > top)) return null;
    var layer = entry.layer && entry.layer.isConnected ? entry.layer : ensureLayerOnHost(target);
    var layerRect = layer.getBoundingClientRect();
    return {
      layer: layer,
      left: Math.round((left + right) / 2 - layerRect.left),
      top: Math.round((top + bottom) / 2 - layerRect.top)
    };
  }

  function syncLoadingPosition(entry) {
    if (!entry || !entry.root || !entry.root.isConnected) return;
    if (!entry.target || !entry.target.isConnected) {
      destroyLoading(entry);
      return;
    }
    var anchor = loadingAnchor(entry);
    if (!anchor) {
      // 整张图当前完全不可见（划走了 / 被裁掉）：藏起来但保留登记，滚回来还能接着显示。
      entry.root.style.visibility = "hidden";
      entry.lastPos = null;
      return;
    }
    if (entry.root.parentElement !== anchor.layer) anchor.layer.appendChild(entry.root);
    entry.layer = anchor.layer;
    entry.root.style.visibility = "";
    var last = entry.lastPos;
    if (!last || last.left !== anchor.left || last.top !== anchor.top) {
      entry.root.style.left = anchor.left + "px";
      entry.root.style.top = anchor.top + "px";
      entry.lastPos = { left: anchor.left, top: anchor.top };
    }
  }

  function destroyLoading(entry) {
    if (!entry) return false;
    if (entry.root && entry.root.isConnected) entry.root.remove();
    loadingById.delete(entry.imageId);
    stopFrameSyncIfIdle();
    return true;
  }

  /** 建卡/更新文案（幂等）：同一张图重复下发只改文字，不重建节点。 */
  function showLoading(payload) {
    injectCss();
    var imageId = String(payload && payload.image_id || "");
    if (!imageId) return JSON.stringify({ ok: false, reason: "no_image_id" });
    var target = findImageTarget(imageId);
    if (!target) return JSON.stringify({ ok: false, reason: "no_target" });
    var label = String((payload && payload.label) || "").trim() || DEFAULT_LOADING_LABEL;
    var existing = loadingById.get(imageId);
    if (existing && existing.target === target && existing.root.isConnected) {
      if (existing.label.textContent !== label) existing.label.textContent = label;
      syncLoadingPosition(existing);
      startFrameSync();
      return JSON.stringify({ ok: true, reused: true, image_id: imageId, label: label });
    }
    if (existing) destroyLoading(existing);

    var layer = ensureLayerOnHost(target);
    var root = document.createElement("div");
    root.className = "mt-loading-root __mt_loading_root";
    root.dataset.mtOverlay = "true";
    root.dataset.imageId = imageId;
    root.style.position = "absolute";
    root.style.transform = "translate(-50%, -50%)";
    var card = document.createElement("div");
    card.className = "mt-loading-card";
    var spinner = document.createElement("span");
    spinner.className = "mt-loading-spinner";
    var text = document.createElement("span");
    text.className = "mt-loading-label";
    text.textContent = label;
    card.appendChild(spinner);
    card.appendChild(text);
    root.appendChild(card);
    layer.appendChild(root);

    var entry = {
      imageId: imageId,
      target: target,
      root: root,
      card: card,
      label: text,
      layer: layer,
      lastPos: null
    };
    loadingById.set(imageId, entry);
    syncLoadingPosition(entry);
    startFrameSync();
    return JSON.stringify({ ok: true, reused: false, image_id: imageId, label: label });
  }

  function showLoadingJson(jsonText) {
    try {
      var payload = typeof jsonText === "string" ? JSON.parse(jsonText) : jsonText;
      return showLoading(payload);
    } catch (err) {
      return JSON.stringify({ ok: false, reason: "exception:" + String(err && err.message || err).slice(0, 80) });
    }
  }

  /** 关掉一张图的 loading 框（成功贴图 / 无文字 / 失败都会走到这里）。 */
  function hideLoading(imageId) {
    var entry = loadingById.get(String(imageId == null ? "" : imageId));
    if (!entry) return 0;
    destroyLoading(entry);
    return 1;
  }

  /** 清掉全部 loading 框（切「原文」、停止会话、页面跳转前的安全网）。 */
  function clearLoadings() {
    var count = 0;
    Array.from(loadingById.keys()).forEach(function (imageId) {
      var entry = loadingById.get(imageId);
      if (entry && destroyLoading(entry)) count += 1;
    });
    return count;
  }

  // ---------------------------------------------------------------------------
  // 入口
  // ---------------------------------------------------------------------------

  /**
   * 排版框重叠诊断（2026-10-12，只记日志不改行为）。
   *
   * 用户截图里「两份译文叠在同一处」可能有两种成因：宿主分组层把两个气泡的排版框
   * 算到了一起（框本身重叠），或接缝层与场景层各画了一份。这条日志把「同一 root 内
   * 两个文字节点的排版框大面积交叠」直接打出来 —— 下一份 logcat 就能区分：
   * MTGEOM 有输出 = 宿主下发的框本身重叠（查分组/接缝归属）；没有 = 渲染层自己画重了。
   *
   * 阈值 0.5：排版框是字形框朝气泡方向外扩过的产物，相邻气泡轻微相交属正常；
   * 交叠面积超过较小框的一半才值得报告。斜排气泡的轴对齐外接框相交更多，可能误报
   * —— 所以只记日志，绝不作为行为的判据。
   */
  function logTextOverlap(textNodes, context) {
    for (var i = 0; i < textNodes.length; i += 1) {
      for (var j = i + 1; j < textNodes.length; j += 1) {
        var a = textNodes[i];
        var b = textNodes[j];
        if (!a || !b || !a.dataset || !b.dataset) continue;
        var ax = Number(a.dataset.xPercent) || 0;
        var ay = Number(a.dataset.yPercent) || 0;
        var aw = Number(a.dataset.wPercent) || 0;
        var ah = Number(a.dataset.hPercent) || 0;
        var bx = Number(b.dataset.xPercent) || 0;
        var by = Number(b.dataset.yPercent) || 0;
        var bw = Number(b.dataset.wPercent) || 0;
        var bh = Number(b.dataset.hPercent) || 0;
        var ix = Math.max(0, Math.min(ax + aw, bx + bw) - Math.max(ax, bx));
        var iy = Math.max(0, Math.min(ay + ah, by + bh) - Math.max(ay, by));
        var inter = ix * iy;
        var minArea = Math.min(aw * ah, bw * bh);
        if (inter <= 0 || minArea <= 0) continue;
        var ratio = inter / minArea;
        if (ratio < 0.5) continue;
        console.log(
          "MTGEOM overlap " + context + " ratio=" + (Math.round(ratio * 100) / 100) +
            " a=" + ((a.dataset.mtLayer || a.dataset.index) || "?") + " " +
            Math.round(ax) + "," + Math.round(ay) + " " + Math.round(aw) + "x" + Math.round(ah) +
            " b=" + ((b.dataset.mtLayer || b.dataset.index) || "?") + " " +
            Math.round(bx) + "," + Math.round(by) + " " + Math.round(bw) + "x" + Math.round(bh)
        );
      }
    }
  }

  // ---------------------------------------------------------------------------
  // 场景间视觉去重（2026-11-22，用户「小番茄那句有重影」）。
  //
  // 现场同一物理气泡出现两份渲染：`__mt_seam_root` 接缝带一份（2 行版）+ 相邻分片
  // 的普通场景一份（3 行版），上下叠在一起就是「重影」。宿主侧的 seamSuppress
  // 登记只覆盖移交/认领**判决过**的气泡，时序缺口（场景在登记之后才上屏、
  // 晚邻接补建等）会漏。这里是渲染层的兜底网：任何一次场景/接缝带上屏时，
  // 与**已在屏上**的其他场景逐一比对，归一文本相同（或长文本一方包含另一方，
  // 接缝带与分片场景的译文可能差一两个标点）且当前布局矩形重叠率够高的气泡
  // 不再重复画。普通场景与接缝带冲突时接缝带赢（它的盖板几何是跨缝完整形状）。
  //
  // 为什么「此刻的矩形」可比：所有场景 root 都挂在同一个滚动容器里、随滚动一起
  // 平移 —— 同一时刻取的 rect 差值与滚动位置无关，位置比较是稳定的；之后滚动
  // 不需要重算（滚动中零写入）。
  // ---------------------------------------------------------------------------
  var SCENE_DEDUP_OVERLAP_RATIO = 0.55;
  /** 文本包含比较的最短长度：短于它的逐字相等才算同一句（防「嗯。」误吞）。 */
  var SCENE_DEDUP_CONTAIN_MIN_CHARS = 6;

  function normalizedBubbleText(text) {
    return String(text || "").replace(/\u2060/g, "").replace(/\s+/g, "");
  }

  function rectOverlapRatio(a, b) {
    var w = Math.min(a.right, b.right) - Math.max(a.left, b.left);
    var h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
    if (!(w > 0) || !(h > 0)) return 0;
    var inter = w * h;
    var areaA = (a.right - a.left) * (a.bottom - a.top);
    var areaB = (b.right - b.left) * (b.bottom - b.top);
    return inter / Math.max(1, Math.min(areaA, areaB));
  }

  /** 屏上其他场景（普通 + 接缝带）的气泡清单：`bubbleId` = layerId 去掉 `:text` 后缀。 */
  function liveSceneBubbles(excludeSceneId) {
    var out = [];
    overlaysById.forEach(function (entry, imageId) {
      if (imageId === excludeSceneId) return;
      (entry.textNodes || []).forEach(function (node) {
        if (!node || !node.isConnected) return;
        var rect = node.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return;
        out.push({
          sceneId: imageId,
          bubbleId: String((node.dataset && node.dataset.mtLayer) || "").split(":")[0],
          text: normalizedBubbleText(node.textContent),
          rect: rect,
          isSeam: false
        });
      });
    });
    seamsByKey.forEach(function (seam, seamKey) {
      if (seamKey === excludeSceneId) return;
      (seam.textNodes || []).forEach(function (node) {
        if (!node || !node.isConnected) return;
        var rect = node.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return;
        out.push({
          sceneId: seamKey,
          bubbleId: String((node.dataset && node.dataset.mtLayer) || "").split(":")[0],
          text: normalizedBubbleText(node.textContent),
          rect: rect,
          isSeam: true
        });
      });
    });
    return out;
  }

  /** 文本相同（或互相包含）且矩形重叠足够的「同一气泡」命中；没有返回 null。 */
  function findDuplicateLiveBubble(text, rect, live) {
    var key = normalizedBubbleText(text);
    if (!key) return null;
    for (var i = 0; i < live.length; i += 1) {
      var other = live[i];
      if (!other.text) continue;
      var sameText = other.text === key ||
        (key.length >= SCENE_DEDUP_CONTAIN_MIN_CHARS &&
          other.text.length >= SCENE_DEDUP_CONTAIN_MIN_CHARS &&
          (key.indexOf(other.text) >= 0 || other.text.indexOf(key) >= 0));
      if (!sameText) continue;
      if (rectOverlapRatio(rect, other.rect) >= SCENE_DEDUP_OVERLAP_RATIO) return other;
    }
    return null;
  }

  /**
   * 把场景 [entry]（id = [sceneId]）里与其他场景重复的气泡摘掉，返回摘掉的个数。
   * 摘除走 [suppressBubble]（登记进 suppressedHalves）：场景重贴会重新比对，
   * 上游的接缝失效恢复（restoreSeamHalves）语义不受影响。
   */
  function dedupSceneBubbles(entry, sceneId) {
    if (!entry || !entry.textNodes || !entry.textNodes.length) return 0;
    var live = liveSceneBubbles(sceneId);
    if (!live.length) return 0;
    var removedBubbles = 0;
    entry.textNodes.slice().forEach(function (node) {
      if (!node.isConnected) return;
      var rect = node.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return;
      var dup = findDuplicateLiveBubble(node.textContent, rect, live);
      if (!dup) return;
      var bubbleId = String((node.dataset && node.dataset.mtLayer) || "").split(":")[0];
      if (!bubbleId) return;
      var count = suppressBubble(sceneId, bubbleId);
      if (count > 0) {
        removedBubbles += 1;
        console.log("MTDEDUP scene=" + sceneId + " bubble=" + bubbleId +
          " dup_of=" + dup.sceneId + ":" + (dup.bubbleId || "?") +
          " seam=" + (dup.isSeam ? 1 : 0) +
          " text=" + normalizedBubbleText(node.textContent).slice(0, 16));
      }
    });
    return removedBubbles;
  }

  function applyScene(payload) {
    injectCss();
    var imageId = String(payload && payload.image_id || "");
    if (!imageId) return JSON.stringify({ ok: false, reason: "no_image_id" });
    var target = findImageTarget(imageId);
    if (!target) return JSON.stringify({ ok: false, reason: "no_target" });

    // 同一张 `<img>` 只允许一套覆盖层（2026-10-16，用户报「背景覆盖定位出错、超出对话框」）。
    //
    // 去重本来按 imageId 走，但 id 不总跟元素走：站点 SPA 重渲染 / 虚拟化重建 `<img>`
    // 后扫描脚本会赋**新 id**（`__mtSeq` 归零重来），旧 id 的覆盖层还挂在同一张图上 ——
    // `targetSrc` 判定只管「元素内容换人」，管不了「元素没换、id 换了」。两套覆盖层
    // 各自被帧同步锚到不同时刻的矩形，肉眼就是「盖板错位/戳出气泡」。
    // 这里按**目标元素**兜底清理：同一 `<img>` 上除当前 id 外的覆盖层一律卸掉。
    overlaysById.forEach(function (stale, staleId) {
      if (staleId === imageId) return;
      if (stale.target !== target) return;
      console.log("MTSTALE drop image=" + staleId + " reason=same_target_new_id current=" + imageId);
      destroyOverlay(stale);
    });

    var bubbles = Array.isArray(payload.bubbles) ? payload.bubbles : [];
    var signature = djb2Hash(JSON.stringify([
      payload.cleaned_url || "", payload.page_cleaned_url || "", bubbles
    ]));
    var existing = overlaysById.get(imageId);
    if (existing && existing.signature === signature) {
      // 相同场景只同步位置，保留 root 与节点身份 —— 重建就是肉眼可见的闪烁。
      syncOverlayPosition(existing);
      startFrameSync();
      return JSON.stringify({ ok: true, rebuilt: false, bubbles: bubbles.length });
    }

    var scene = createRenderScene(imageId, payload);
    var coverNodes = [];
    var textNodes = [];
    scene.layers.forEach(function (layer) {
      if (!layer.active) return;
      var node = layer.content && layer.content.node;
      if (!node) return;
      // 层 id 落到 DOM 上：§11 视觉去重按气泡摘节点时不用重发整个场景。
      node.dataset.mtLayer = layer.id;
      if (layer.type === LAYER_TYPES.COVER) coverNodes.push(node);
      if (layer.type === LAYER_TYPES.TEXT) textNodes.push(node);
    });
    if (coverNodes.length === 0 && textNodes.length === 0) {
      if (existing) destroyOverlay(existing);
      return JSON.stringify({ ok: true, rebuilt: true, bubbles: 0 });
    }
    logTextOverlap(textNodes, "scene=" + imageId);

    var layer = ensureLayerOnHost(target);
    var root = document.createElement("div");
    root.className = "mt-overlay-root __mt_scene_root";
    root.dataset.mtOverlay = "true";
    root.dataset.imageId = imageId;
    // 接缝层顶掉的「两半」在场景**重建**后要继续被顶掉（2026-10-14，用户：「向下划后再次
    // 向上划的时候可能会出现重复的译文」）。
    //
    // 现场：懒加载站点滚动时把 <img> 换成新 blob URL —— 会话按内容指纹复用场景重新下发，
    // `applyScene` 建新 root，而 `suppressBubble` 摘掉的那半块又回来了；接缝层仍活着
    // → 同一句台词画两遍（一份来自接缝带、一份来自被贴回来的半块）。
    // 登记表里的节点在这里**换绑到新 root**（同名 layerId 视为同一块），贴回时依旧有效。
    var visibleCoverNodes = rebindSuppressedNodes(imageId, root, coverNodes);
    var visibleTextNodes = rebindSuppressedNodes(imageId, root, textNodes);
    // 所有背景先绘制、所有译文后绘制：相邻蓝框再接近，背景也不能盖住别人的文字。
    visibleCoverNodes.forEach(function (node) { root.appendChild(node); });
    visibleTextNodes.forEach(function (node) {
      var delay = Math.min(visibleTextNodes.indexOf(node) * 34, 320);
      node.classList.add("mt-stream-enter");
      node.style.setProperty("--mt-stream-delay", delay + "ms");
      root.appendChild(node);
    });

    var entry = {
      imageId: imageId,
      target: target,
      /**
       * 绑定时这张图的内容地址（2026-10-03）。
       *
       * 为什么必须记住：虚拟化阅读器（Lezhin 实测）会**回收 `<img>` 元素**再拿去显示别的页 ——
       * 元素还在 DOM 里、`isConnected` 依然为真，但内容已经换人。覆盖层只认元素就会把**上一页的
       * 译文留在新画面上**（用户反馈「有时候不属于这个界面的译文会出现」）。
       * 见 [syncOverlayPosition] 里的 sameTargetImage 判定。
       */
      targetSrc: targetImageSrc(target),
      root: root,
      layer: layer,
      signature: signature,
      cleanedUrl: String(payload.cleaned_url || ""),
      // 只登记**留在画面上**的文字层：被接缝层顶掉的半块虽然换绑到了新 root，
      // 但它此刻不在 DOM 里（见 rebindSuppressedNodes），字号拟合/同步都该跳过它。
      textNodes: visibleTextNodes,
      lastRect: null,
      fontPending: true,
      // 上次字号拟合时的锚点高度（2026-11-23 锚点回稳补拟合用，见 syncOverlayPosition）。
      lastFitAnchorHeight: null,
      // §11 跨图 union 需要原始气泡数据来重建遮罩几何；按 id 存一份，避免二次解析 payload。
      bubbleById: (function () {
        var map = new Map();
        bubbles.forEach(function (bubble, index) {
          var id = String(bubble && bubble.id || "b" + index);
          map.set(id, { bubble: bubble, index: index });
        });
        return map;
      })()
    };
    if (existing) {
      if (existing.root.isConnected) existing.root.replaceWith(root);
      overlaysById.delete(existing.imageId);
    }
    layer.appendChild(root);
    overlaysById.set(imageId, entry);
    // 接缝层顶掉的两半（2026-11-21 重影回归）：宿主侧的抑制登记是一次性的，
    // 场景重贴（滚动回看 / 「原文 → 译文」）会把半块画回来 —— 这里按**存活接缝**
    // 的登记再摘一次，接缝死掉之前一直有效。
    var trackedSuppressed = suppressTrackedHalves(imageId);
    syncOverlayPosition(entry);
    startFrameSync();
    // 场景间视觉去重（2026-11-22，用户「小番茄那句有重影」）：同一物理气泡被相邻
    // 两个分片窗口各建一份渲染（接缝带一份 + 本图场景一份；宿主侧 seamSuppress
    // 登记只覆盖「移交/认领」判决过的那几块），两份都上屏就是重影。这里与**已上屏**
    // 的其他场景比对：归一文本相同（或互相包含）且矩形重叠 ≥ 阈值的气泡不再重复画。
    // 必须放在 syncOverlayPosition 之后 —— root 没定位时 getBoundingClientRect 全是 0。
    var sceneDeduped = dedupSceneBubbles(entry, imageId);
    // 流式入场：淡入结束后移除动画类（之后滚动/重建不再触发动画）。
    visibleTextNodes.forEach(function (node, index) {
      window.setTimeout(function () {
        if (node.isConnected) {
          node.classList.remove("mt-stream-enter");
          node.style.removeProperty("--mt-stream-delay");
        }
      }, Math.min(index * 34, 320) + 420);
    });
    return JSON.stringify({
      ok: true,
      rebuilt: true,
      bubbles: visibleTextNodes.length - sceneDeduped,
      suppressed: textNodes.length - visibleTextNodes.length + trackedSuppressed + sceneDeduped,
      covers: visibleCoverNodes.length,
      host: entry.layer === layer ? (isDocumentHost(layer.parentElement) ? "document" : "scroll") : "unknown"
    });
  }

  /**
   * 场景重建时把「被接缝层顶掉的半块」继续摘掉（2026-10-14）。
   *
   * 返回**该挂进新 root**的节点；被顶掉的节点换绑登记表的 parent/node 后不返回
   * （接缝层失效时 [restoreSeamHalves] 会把它们贴回来 —— 那时它们会被挂到新 root 上）。
   *
   * 只在同名 `data-mt-layer` 命中登记表时生效：登记表按 imageId + layerId 记录，
   * 会话重发的场景与第一次下发的场景同源（同一份 `BrowserSceneBuilder` 数据）。
   */
  function rebindSuppressedNodes(imageId, root, nodes) {
    if (!suppressedHalves.length) return nodes;
    var kept = [];
    nodes.forEach(function (node) {
      var layerId = String((node && node.dataset && node.dataset.mtLayer) || "");
      var record = layerId ? suppressedHalves.find(function (item) {
        return item.imageId === imageId && item.layerId === layerId;
      }) : null;
      if (!record) {
        kept.push(node);
        return;
      }
      record.node = node;
      record.parent = root;
    });
    return kept;
  }

  /** 由 Kotlin 侧调用：JSON 字符串 → 场景。 */
  function applySceneJson(jsonText) {
    try {
      var payload = typeof jsonText === "string" ? JSON.parse(jsonText) : jsonText;
      return applyScene(payload);
    } catch (err) {
      return JSON.stringify({ ok: false, reason: "exception:" + String(err && err.message || err).slice(0, 80) });
    }
  }

  /**
   * 移除全部场景 root（「原文」视图）。
   *
   * loading 框也要一起清掉：切「原文」的语义是「让我看原图」，
   * 留一个"正在翻译"的胶囊在上面既没意义、又会让用户以为切失败了。
   */
  function removeScenes() {
    var removed = 0;
    document.querySelectorAll(".__mt_scene_root").forEach(function (node) {
      node.remove();
      removed += 1;
    });
    Array.from(overlaysById.keys()).forEach(function (key) { overlaysById.delete(key); });
    // 接缝覆盖层也带着 __mt_scene_root（上面已从 DOM 摘掉），这里清掉它的登记表。
    seamsByKey.clear();
    // 「原文」视图：整个覆盖层都没了，被顶掉的两半也就不必再贴回去（登记表清掉，避免下次
    // 误贴进已经重建的层里）。
    suppressedHalves = [];
    clearLoadings();
    stopFrameSync();
    return removed;
  }

  /**
   * 定向摘掉**某一张图**的场景层（2026-10-16，Todolist §56）。
   *
   * 为什么不能用 [removeScenes] 代替：那是「原文」视图的整体摘除，会把**所有**图的场景一起
   * 拔掉并清空登记表。截图翻译的覆盖层走的是同一个 imageId 通道（`mt-shot`），收起它时若用
   * removeScenes，屏上活翻译的译文会跟着消失 —— 而会话的 `placedIds` 还记着"已经贴过"，
   * 那些译文就再也不会回来（用户 2026-10-16 报「点球无法翻译」的一条真实成因）。
   *
   * @return 摘掉的 root 数量（0 = 本来就没有）
   */
  function removeScene(imageId) {
    var key = String(imageId || "");
    if (!key) return 0;
    var entry = overlaysById.get(key);
    if (entry) {
      destroyOverlay(entry);
      return 1;
    }
    // 登记表里没有（例如页面重建过、登记被清）：按 data-image-id 兜底扫一遍。
    // 用 dataset 比对而不是属性选择器：dataset 是渲染层写 root 的唯一途径，
    // 两者一定一致；也免得依赖个别环境里属性反射的差异。
    var removed = 0;
    document.querySelectorAll(".__mt_scene_root").forEach(function (node) {
      if (!node || !node.dataset) return;
      if (String(node.dataset.imageId || "") !== key) return;
      node.remove();
      removed += 1;
    });
    if (removed > 0) stopFrameSyncIfIdle();
    return removed;
  }

  /**
   * 清理图晚绑定（§5 第 2 步）：整页清理图是页面级异步产物，覆盖层永远先上屏
   * （透明遮罩）。图落地那一刻**直接写到已经存在的 DOM 上**，不等下一次场景下发 ——
   * 少了这一步就会出现「同一章里有些分片有遮罩、有些没有」。
   * 幂等：值没变不重写（同一 dataURL 恒映射到同一个 blob URL 是这个判断成立的前提）。
   */
  function applyCleanedImage(imageId, url) {
    var entry = overlaysById.get(String(imageId || ""));
    if (!entry || !entry.root || !entry.root.isConnected) return false;
    var next = String(url || "");
    if (entry.cleanedUrl === next) return false;
    entry.cleanedUrl = next;
    var value = next ? maskCssValue(next) : "";
    if (value) entry.root.style.setProperty("--mt-cleaned-image", value);
    else entry.root.style.removeProperty("--mt-cleaned-image");
    // 定向刷新一次：只同步位置/裁剪，绝不重建节点。
    try { syncOverlayPosition(entry); } catch (err) { /* 单帧同步失败不影响遮罩已上屏 */ }
    return true;
  }

  /** 批量晚绑定：`[{"image_id":"..","url":".."}]`；返回实际写入条数。 */
  function applyCleanedImages(jsonText) {
    var list;
    try {
      list = typeof jsonText === "string" ? JSON.parse(jsonText) : jsonText;
    } catch (err) {
      return JSON.stringify({ ok: false, reason: "bad_json", applied: 0 });
    }
    var applied = 0;
    (Array.isArray(list) ? list : []).forEach(function (item) {
      try {
        if (applyCleanedImage(item && item.image_id, item && item.url)) applied += 1;
      } catch (err) { /* 单条失败不阻断其余 */ }
    });
    return JSON.stringify({ ok: true, applied: applied });
  }

  /** 渲染侧反推「我需要哪张清理图」：只有真的画了透明遮罩（bg_type=none）的覆盖层才需要。 */
  function pendingCleanedImageIds() {
    var ids = [];
    overlaysById.forEach(function (entry, imageId) {
      if (!entry || !entry.root || !entry.root.isConnected) return;
      if (entry.cleanedUrl) return;
      var needsCleaned = entry.textNodes.some(function (node) {
        return node.isConnected && node.classList.contains("mt-bg-none");
      });
      if (needsCleaned) ids.push(imageId);
    });
    return JSON.stringify(ids);
  }

  /**
   * §11 视觉去重：相邻分片重叠区里，同一个气泡可能被两轮翻译各渲染一次。
   * 上层判定出「这条是重复的」后，把指定气泡的遮罩+译文整组摘掉，
   * 不必重发整个场景（重发就是肉眼可见的闪烁）。
   * 返回被摘掉的节点数；气泡不存在时返回 0。
   *
   * 被接缝层顶掉的「两半」节点（2026-10-03）。
   *
   * 为什么必须留着：接缝层成功上屏后，宿主会立刻把上页/下页各自那一半摘掉（否则一块
   * 台词会画两遍）。但接缝层的几何前提**可能随后失效** —— 页面重排、两张切片不再相接、
   * 图被卸载重建 —— 那时接缝层会把自己 `display:none`，而两半已经被摘掉且**无法恢复**，
   * 接缝那块就只剩清理图背景（原文和译文同时消失）。
   *
   * 所以摘掉改成「移出 DOM 但登记起来」，接缝层一旦失效就按 seam_key 把对应节点贴回去。
   */
  var suppressedHalves = [];

  /**
   * 「接缝存活期间必须持续摘掉的两半」登记表（2026-11-21 真机「重影」回归）。
   *
   * 现场：接缝带 `mt84|mt85` 上屏、两半各自摘过一次之后，滚动回到上方触发
   * 「原文 → 译文」**重贴**（`applyScene` 按内容指纹重发同一场景）—— 重贴把
   * `mt85`/`mt81` 那半块又画了回来，而宿主侧的抑制登记是**一次性**的
   * （`seamSuppress.remove`），接缝层仍活着 → 同一句台词画两遍（重影）。
   *
   * 旧防线 `rebindSuppressedNodes` 只在「抑制登记还在」时生效；登记被消费后
   * 就漏了。现在由渲染层按**接缝生命周期**记着两侧的 bubble id：
   * - 接缝上屏/复用 → 登记；
   * - 每次 `applyScene` 重贴某张图 → 按登记再摘一遍（`suppressTrackedHalves`）；
   * - 接缝被丢弃 → 注销（并贴回两半）；
   * - 接缝被 invalidate（root 隐藏、两半已贴回）→ 不摘；恢复可见时再摘。
   *
   * key = seam_key（`ownImageId|nextImageId`）。
   */
  var seamHalfSuppress = new Map();

  /** `own_bubble_ids` / `next_bubble_ids` → 纯字符串数组（缺省 = 没有可摘的）。 */
  function normalizeBubbleIds(list) {
    if (!Array.isArray(list)) return [];
    var out = [];
    list.forEach(function (id) {
      var value = String(id == null ? "" : id);
      if (value) out.push(value);
    });
    return out;
  }

  function registerSeamHalfSuppress(seamKey, ownId, nextId, ownIds, nextIds) {
    if (!seamKey || !ownId || !nextId) return;
    seamHalfSuppress.set(String(seamKey), {
      own: String(ownId),
      next: String(nextId),
      ownIds: normalizeBubbleIds(ownIds),
      nextIds: normalizeBubbleIds(nextIds)
    });
  }

  function dropSeamHalfSuppress(seamKey) {
    seamHalfSuppress.delete(String(seamKey || ""));
  }

  /** 接缝「健康」= root 在 DOM 里、没被 invalidate 隐藏。不健康时不能摘两半。 */
  function seamHalfSuppressActive(entry) {
    return !!entry && !!entry.root && entry.root.isConnected && entry.reason === "";
  }

  /** 按登记表把某张图上「被接缝顶掉」的气泡节点再摘一次（场景重贴后调用）。 */
  function suppressTrackedHalves(imageId) {
    if (!seamHalfSuppress.size) return 0;
    var target = String(imageId || "");
    if (!target) return 0;
    var removed = 0;
    seamHalfSuppress.forEach(function (record, key) {
      if (!seamHalfSuppressActive(seamsByKey.get(key))) return;
      var ids = record.own === target ? record.ownIds : (record.next === target ? record.nextIds : null);
      if (!ids || !ids.length) return;
      ids.forEach(function (id) {
        removed += suppressBubble(target, id);
      });
    });
    if (removed > 0) {
      console.log("MTSEAM re-suppress image=" + target + " removed=" + removed);
    }
    return removed;
  }

  function suppressBubble(imageId, bubbleId) {
    var entry = overlaysById.get(String(imageId || ""));
    if (!entry || !entry.root) return 0;
    var target = String(bubbleId || "");
    if (!target) return 0;
    var removed = 0;
    var nodes = [];
    var all = entry.root.children || [];
    for (var i = 0; i < all.length; i += 1) {
      var node = all[i];
      var lid = node && node.dataset && node.dataset.mtLayer;
      if (!lid) continue;
      if (lid === target + ":text" || lid === target + ":cover" ||
        lid.indexOf(target + ":cover:") === 0) {
        nodes.push(node);
      }
    }
    nodes.forEach(function (node) {
      var parent = node.parentElement;
      if (!parent) return;
      suppressedHalves.push({
        node: node,
        parent: parent,
        imageId: String(imageId || ""),
        layerId: String((node.dataset && node.dataset.mtLayer) || "")
      });
      parent.removeChild(node);
      removed += 1;
    });
    if (removed > 0) {
      entry.textNodes = (entry.textNodes || []).filter(function (node) { return node.isConnected; });
    }
    return removed;
  }

  /**
   * 丢弃某个接缝登记的两半节点（**不贴回**）：目标图内容已换，贴回去等于把旧译文画到新画面上。
   */
  function discardSeamHalves(seamKey) {
    var parts = String(seamKey || "").split("|");
    if (parts.length !== 2) return 0;
    var own = parts[0];
    var next = parts[1];
    var kept = [];
    var dropped = 0;
    suppressedHalves.forEach(function (record) {
      if (record.imageId === own || record.imageId === next) {
        dropped += 1;
        return;
      }
      kept.push(record);
    });
    suppressedHalves = kept;
    return dropped;
  }

  /**
   * 把某个接缝（seam_key = `ownImageId|nextImageId`）挡掉的两半贴回去。
   *
   * 只在接缝层确实失效时调用；返回贴回的节点数。
   */
  function restoreSeamHalves(seamKey) {
    var parts = String(seamKey || "").split("|");
    if (parts.length !== 2) return 0;
    var own = parts[0];
    var next = parts[1];
    var kept = [];
    var restored = 0;
    var discarded = 0;
    suppressedHalves.forEach(function (record) {
      if (record.imageId !== own && record.imageId !== next) {
        kept.push(record);
        return;
      }
      // 记录还有效才贴回（2026-10-03）：节点所在的场景 root 可能已经被重建、或目标 `<img>`
      // 已被阅读器换成了别的页 —— 那时贴回去就是把**上一页的译文画到新画面上**。
      var entry = overlaysById.get(record.imageId);
      var stillValid = !!entry && !!entry.root && entry.root.isConnected &&
        record.parent === entry.root &&
        (!entry.targetSrc || targetImageSrc(entry.target) === entry.targetSrc);
      if (!stillValid) {
        discarded += 1;
        return;
      }
      if (record.parent && record.parent.isConnected && !record.node.isConnected) {
        record.parent.appendChild(record.node);
        restored += 1;
      }
    });
    suppressedHalves = kept;
    if (discarded > 0) {
      console.log("MTSTALE discard-halves seam=" + seamKey + " nodes=" + discarded);
    }
    return restored;
  }

  /**
   * §11 跨图 union 的增量入口：相邻分片翻译完回来时，把上一张图里某个已渲染气泡的
   * **遮罩几何**换成「跨图完整形状」（完整四边形 / 跨出边界的框）。
   *
   * 只重建这一个气泡的遮罩节点，译文节点与字号完全不动 —— 重排文字会让已经读了一半的
   * 台词跳一下，那是比遮罩略斜更糟的观感。分片场景下若换成了多段，也一并替换。
   *
   * 返回是否真的改动了 DOM。
   */
  function updateBubbleCover(imageId, bubbleId, geometry) {
    var entry = overlaysById.get(String(imageId || ""));
    if (!entry || !entry.root || !entry.root.isConnected || !entry.bubbleById) return false;
    var target = String(bubbleId || "");
    var record = entry.bubbleById.get(target);
    if (!target || !record) return false;
    var patch = geometry || {};

    var oldCovers = [];
    var textNode = null;
    var children = entry.root.children || [];
    for (var i = 0; i < children.length; i += 1) {
      var lid = children[i].dataset && children[i].dataset.mtLayer;
      if (!lid) continue;
      if (lid === target + ":cover" || lid.indexOf(target + ":cover:") === 0) oldCovers.push(children[i]);
      else if (lid === target + ":text") textNode = children[i];
    }
    if (oldCovers.length === 0) return false;

    // 原始气泡 + 跨图补丁：完整形状可能跨出本图（y 为负 / 超出 100），一律允许溢出。
    var merged = {};
    Object.keys(record.bubble).forEach(function (key) { merged[key] = record.bubble[key]; });
    ["x", "y", "w", "h"].forEach(function (key) {
      if (patch[key] != null && Number.isFinite(Number(patch[key]))) merged[key] = Number(patch[key]);
    });
    if (patch.polygon != null) merged.polygon = patch.polygon;
    if (patch.rotation_deg != null) merged.rotation_deg = patch.rotation_deg;
    if (patch.cleaned_source_box != null) merged.cleaned_source_box = patch.cleaned_source_box;
    if (patch.bg_color != null) merged.bg_color = patch.bg_color;
    // 增量更新只表达「一个完整遮罩」：显式清掉分片，交给单块路径重建。
    merged.cover_segments = null;
    merged.stitch_overflow = true;

    var freshCovers = [];
    try {
      freshCovers = createCoverLayers(merged, record.index);
    } catch (err) {
      return false;
    }
    if (freshCovers.length === 0) return false;

    var anchor = oldCovers[0];
    var parent = anchor.parentElement;
    if (!parent) return false;
    var insertAt = Array.prototype.indexOf.call(parent.children, anchor);
    oldCovers.forEach(function (node) { if (node.parentElement) node.parentElement.removeChild(node); });
    freshCovers.forEach(function (node, offset) {
      node.dataset.mtLayer = target + ":cover" + (offset > 0 ? ":" + offset : "");
      parent.insertBefore(node, parent.children[insertAt + offset] || null);
    });

    // 实底气泡的撑开链指向旧遮罩节点：换成新的，否则译文再撑开时遮罩不会跟着长。
    if (textNode && textNode.__mtMaskChain) {
      var inner = freshCovers[0].querySelector(".mt-cover-only");
      if (inner && inner.classList.contains("mt-bg-solid")) {
        var chain = [];
        freshCovers.forEach(function (clip) {
          var node = clip.querySelector(".mt-cover-only");
          if (node) chain.push(node, clip);
        });
        textNode.__mtMaskChain = chain;
      } else {
        textNode.__mtMaskChain = null;
      }
    }
    return true;
  }

  // ---------------------------------------------------------------------------
  // 接缝覆盖层（跨两张图一个气泡：**一块盖板 + 一份译文**）
  //
  // 现象：普通场景是「一张图一个 root」，root 尺寸 = 那张图的可见矩形。跨缝的气泡于是被
  // 拆成两个独立渲染单元（上页半块 + 下页半块），各自用自己那张清理图 → 接缝处必然出现
  // 「上下两层清理图」，译文也被排了两遍。用户要求「只有一个覆盖层」。
  //
  // 做法（对齐参考项目 crosspage-cover.js 的思路，坐标系换成更省事的一种）：
  // 把「接缝带」——Kotlin 侧从本图那张清理图里裁出来的、正好覆盖整个跨缝气泡的那一条
  // （上端落在本图内、下端落在下一张图内）——当成一张独立的虚拟图，root 就摆在这条虚拟图
  // 的屏幕矩形上。于是：
  //   * 整条带子来自**同一张清理图**，接缝处不可能出现两种纹理；
  //   * 带内坐标就是普通场景的百分比坐标，遮罩/四边形/实底/字号/清理图贴图数学全链路复用；
  //   * 一个 root、一个 cover 节点、一个 text 节点，跨缝两半不再各自渲染。
  // 前提是两张图「同宽同缩放、首尾相接」——否则这条带的像素映射不唯一，直接返回
  // ok:false，调用方保留原来的两半渲染，画面不会变坏。
  // ---------------------------------------------------------------------------

  function findOverlayTarget(imageId) {
    var id = String(imageId || "");
    if (!id) return null;
    return document.querySelector('[data-mt-id="' + id + '"]') || document.getElementById(id);
  }

  function isAncestorOf(ancestor, node) {
    for (var cursor = node; cursor; cursor = cursor.parentElement) {
      if (cursor === ancestor) return true;
    }
    return false;
  }

  /**
   * 接缝带的屏幕矩形 + 合法性判据（纯函数，可单测）。
   *
   * 带在「本图拼接坐标系」里：左上角 (band_left_px, band_top_px)、尺寸 band_width_px ×
   * band_height_px；该坐标系里本图从 top_h_px 开始、位图 source_width_px × source_height_px。
   * 屏幕矩形因此是
   *   scaleY = rect0.height / source_height_px,  scaleX = rect0.width / source_width_px
   *   left   = rect0.left + band_left_px * scaleX
   *   top    = rect0.top + (band_top_px - top_h_px) * scaleY
   *   width  = band_width_px * scaleX
   *
   * ⚠️ 左边距不能省：带是拼接图上**横向裁出来的一小块**（宽度往往远小于图宽），
   * 漏掉 band_left_px 就会把带当成「从图左边开始」，整块盖板与译文横向平移一个左边距
   * （2026-09-30 实测：496px 宽的带在 760px 宽的图上偏出 114px，盖板左边缘糊到气泡外面，
   * 气泡右侧的原文没被盖住）。
   *
   * 合法性判据全部来自「宿主拼接本身已经依赖的前提」，任何一条不成立都直接拒绝，
   * 让调用方保留原来的两半渲染（画面不会变坏）：
   * 1. 两张图**显示宽度相同**：拼接用的上下条带是按本图宽度重采样出来的
   *    （Kotlin `cropStrip`），只有显示宽度一致，带上的像素才能同时对齐两张图；
   * 2. 两张图**首尾相接**（间隙/重叠 ≤1.5px）：一条带会连页面间隙一起盖住；
   * 3. 左右对齐：x 轴偏移会让带整体错位。
   */
  function resolveSeamBand(payload, rect0, rect1) {
    var sourceWidth = Number(payload && payload.source_width_px) || 0;
    var sourceHeight = Number(payload && payload.source_height_px) || 0;
    var bandHeight = Number(payload && payload.band_height_px) || 0;
    var bandWidth = Number(payload && payload.band_width_px) || 0;
    var bandLeft = Number(payload && payload.band_left_px) || 0;
    var bandTop = Number(payload && payload.band_top_px) || 0;
    var topH = Number(payload && payload.top_h_px) || 0;
    if (!(sourceWidth > 0) || !(sourceHeight > 0) || !(bandHeight > 0) || !(bandWidth > 0)) {
      return { ok: false, reason: "bad_band_metrics" };
    }
    if (!(rect0.width > 2) || !(rect0.height > 2) || !(rect1.width > 2) || !(rect1.height > 2)) {
      return { ok: false, reason: "target_not_laid_out" };
    }
    if (Math.abs(rect1.width - rect0.width) / rect0.width > 0.02) {
      // 显示宽度不一致：拼接条带的重采样比例与下一张图的实际显示比例不再相消。
      return { ok: false, reason: "width_mismatch" };
    }
    var gap = rect1.top - rect0.bottom;
    // 2026-10-03：容忍放宽到 3px。1.5px 太紧 —— 阅读器给两张切片留 2px 边距就会被判
    // `page_gap`，于是接缝层整块被拒、退回「两半各画一份」（用户现场看到的重影/糊字）。
    // 小间隙由接缝带自己的纹理盖住，比退回两半更好。
    if (gap > SEAM_MAX_PAGE_GAP_PX || gap < -SEAM_MAX_PAGE_GAP_PX) {
      // reason 保持稳定字符串（宿主日志/单测都按它判断），实测间隙另放一个字段，
      // 日志里能分清「差 2px」和「差 200px」。
      return { ok: false, reason: "page_gap", gap_px: gap };
    }
    if (Math.abs(rect1.left - rect0.left) > 1.5) {
      return { ok: false, reason: "page_offset_x" };
    }
    var scaleX = rect0.width / sourceWidth;
    var scaleY = rect0.height / sourceHeight;
    return {
      ok: true,
      scaleX: scaleX,
      scaleY: scaleY,
      left: rect0.left + bandLeft * scaleX,
      top: rect0.top + (bandTop - topH) * scaleY,
      width: bandWidth * scaleX,
      height: bandHeight * scaleY
    };
  }

  function dropSeam(seamKey, restoreHalves) {
    // 接缝没了 → 注销「持续抑制」登记（2026-11-21）：之后重贴的场景不再摘两半。
    dropSeamHalfSuppress(seamKey);
    var entry = seamsByKey.get(seamKey);
    if (restoreHalves !== false) {
      // 接缝没了 → 两半必须回来，否则这块台词原文和译文都没有。
      var restored = restoreSeamHalves(seamKey);
      if (restored > 0) {
        console.log("MTSEAM restore seam=" + seamKey + " reason=drop nodes=" + restored);
      }
    }
    if (!entry) return false;
    if (entry.root && entry.root.isConnected) entry.root.remove();
    seamsByKey.delete(seamKey);
    stopFrameSyncIfIdle();
    return true;
  }

  /**
   * 接缝层失效时的统一出口（2026-10-03）：藏起来 + 把被它顶掉的两半贴回去。
   *
   * 幂等：同一 seam 的同一原因只贴一次（逐帧同步会反复走到这里）。
   */
  function invalidateSeam(entry, reason) {
    if (!entry || !entry.root) return;
    if (entry.root.isConnected) entry.root.style.display = "none";
    if (entry.reason === reason) return;
    entry.reason = reason;
    var restored = restoreSeamHalves(entry.seamKey);
    if (restored > 0) {
      // 走 console 是为了能在 logcat 里看到（WebView 的 console 会进 chromium CONSOLE 行）。
      console.log("MTSEAM restore seam=" + entry.seamKey + " reason=" + reason + " nodes=" + restored);
    }
  }

  /** 接缝覆盖层的位置同步：结构与 [syncOverlayPosition] 相同，只把「目标矩形」换成带矩形。 */
  function syncSeamPosition(entry) {
    if (!entry || !entry.root) return;
    if (!entry.root.isConnected) {
      seamsByKey.delete(entry.seamKey);
      stopFrameSyncIfIdle();
      return;
    }
    if (!entry.t0 || !entry.t0.isConnected || !entry.t1 || !entry.t1.isConnected) {
      invalidateSeam(entry, "target_detached");
      return;
    }
    // 两张图之一被阅读器回收换成别的页：这条缝（以及它顶掉的两半）都属于旧内容，
    // 直接丢掉、**不要**把两半贴回去（贴回去就是把上一页的译文画到新画面上）。
    var t0Now = entry.t0Src ? targetImageSrc(entry.t0) : "";
    var t1Now = entry.t1Src ? targetImageSrc(entry.t1) : "";
    if ((t0Now && entry.t0Src && t0Now !== entry.t0Src) ||
      (t1Now && entry.t1Src && t1Now !== entry.t1Src)) {
      console.log("MTSTALE drop seam=" + entry.seamKey + " reason=target_src_changed");
      discardSeamHalves(entry.seamKey);
      dropSeam(entry.seamKey, false);
      return;
    }
    var layer = entry.layer && entry.layer.isConnected ? entry.layer : ensureLayerOnHost(entry.t0);
    if (!layer || !layer.parentElement) {
      invalidateSeam(entry, "no_layer");
      return;
    }
    entry.layer = layer;
    if (entry.root.parentElement !== layer) layer.appendChild(entry.root);
    if (!isAncestorOf(layer.parentElement, entry.t1)) {
      // 两张图不在同一个覆盖层宿主里：一条带跨不过去。
      invalidateSeam(entry, "host_mismatch");
      return;
    }
    var band = resolveSeamBand(entry.payload, entry.t0.getBoundingClientRect(), entry.t1.getBoundingClientRect());
    if (!band.ok) {
      invalidateSeam(entry, band.reason);
      return;
    }
    // 接缝从 invalidate 恢复可见（2026-11-21）：失效期间两半已贴回，恢复后必须
    // 再摘一遍，否则接缝一恢复就是重影（同一句台词两张图各画一遍）。
    var wasInvalid = entry.reason !== "";
    entry.reason = "";
    entry.root.style.display = "block";
    if (wasInvalid) {
      suppressTrackedHalves(String(entry.payload && entry.payload.image_id || ""));
      suppressTrackedHalves(String(entry.payload && entry.payload.next_image_id || ""));
    }
    var layerRect = layer.getBoundingClientRect();
    var nextRect = {
      left: Math.round(band.left - layerRect.left),
      top: Math.round(band.top - layerRect.top),
      width: Math.round(band.width),
      height: Math.round(band.height)
    };
    var last = entry.lastRect;
    var positionChanged = !last || last.left !== nextRect.left || last.top !== nextRect.top;
    var sizeChanged = !last || last.width !== nextRect.width || last.height !== nextRect.height;
    if (positionChanged || sizeChanged) {
      entry.root.style.left = nextRect.left + "px";
      entry.root.style.top = nextRect.top + "px";
      entry.root.style.width = nextRect.width + "px";
      entry.root.style.height = nextRect.height + "px";
      entry.lastRect = nextRect;
      // 百分比 → 像素的倾角换算依赖 root 尺寸，尺寸变了才重算（滚动期零写入）。
      applyAspectCorrectedTilt(entry.textNodes, nextRect.width, nextRect.height);
    }
    var pendingFontFit = entry.fontPending === true || entry.textNodes.some(function (node) {
      return node.isConnected && !node.style.fontSize;
    });
    // 锚点回稳补拟合（2026-11-23）：与 syncOverlayPosition 同口径 —— 首帧 t0/t1 的
    // rect 失真会让带的 bubbleHeightPx 不可信；带只平移时（尺寸不变）也要补一次。
    if (entry.lastFitAnchorHeight != null &&
      Math.abs(nextRect.height - entry.lastFitAnchorHeight) > 1) {
      entry.fontPending = true;
    }
    if (!sizeChanged && !pendingFontFit) return;
    entry.textNodes.forEach(function (node) {
      if (!node.isConnected) return;
      var wPercent = Number(node.dataset.wPercent) || 0;
      var hPercent = Number(node.dataset.hPercent) || 0;
      var bubbleWidthPx = nextRect.width * wPercent / 100;
      var bubbleHeightPx = nextRect.height * hPercent / 100;
      if (bubbleWidthPx < 2 || bubbleHeightPx < 2) {
        node.dataset.mtFontPending = "1";
        entry.fontPending = true;
        return;
      }
      node.dataset.mtFontPending = "";
      entry.fontPending = false;
      entry.lastFitAnchorHeight = nextRect.height;
      // 与 [syncOverlayPosition] 同口径（2026-11-21）：fit 内部按气泡框上限二分
      // 「最小放宽宽度」保原字号 + 原文行数；这里只接旧版 canvas 兜底。
      var widenCapPx = nextRect.width * (Number(node.dataset.maxFitWidthPercent) || 0) / 100;
      var fitted = fitBubbleFontSize(node, bubbleWidthPx, bubbleHeightPx, nextRect.height, widenCapPx);
      node.style.fontSize = fitted.toFixed(1) + "px";
      applyStrokeWidth(node, fitted);
      var layoutWidthPx = Number(node.__mtFitLayout) || 0;
      if (!(layoutWidthPx > bubbleWidthPx)) {
        layoutWidthPx = 0;
        try {
          layoutWidthPx = widenBubbleForSourceLines(
            node, bubbleWidthPx, bubbleHeightPx, fitted, nextRect.width
          );
        } catch (err) {
          layoutWidthPx = 0;
        }
      }
      var wrapWidthPx = layoutWidthPx > 0 ? layoutWidthPx : bubbleWidthPx;
      try {
        rebalanceTextNode(node, wrapWidthPx, fitted, Number(node.__mtFitLines) || 0);
      } catch (err) {
        // 同上：重排失败保持原断行。
      }
      try {
        restoreSourceLineCount(node, wrapWidthPx, bubbleHeightPx, fitted);
      } catch (err) {
        // 同上：收紧失败只是行数不齐。
      }
    });
  }

  /**
   * 接缝场景下发：一条图缝只建一个 root，里面只放这一条缝上所有跨缝气泡的
   * 「一块盖板 + 一份译文」（每个气泡仍各一个 cover/一个 text，但不再是两个页面各一套）。
   *
   * payload：
   *   seam_key / image_id / next_image_id / cleaned_url（接缝带清理图）
   *   band_left_px / band_top_px / band_width_px / band_height_px / top_h_px /
   *   source_width_px / source_height_px / bubbles[]（百分比坐标以**带**为坐标系，允许溢出）
   */
  function applySeamScene(payload) {
    injectCss();
    var seamKey = String(payload && payload.seam_key || "");
    // 登记两侧要持续摘掉的半块（2026-11-21，重影回归）：接缝死掉之前，任何一次
    // 图场景重贴都会按它再摘一遍（见 seamHalfSuppress）。
    registerSeamHalfSuppress(
      seamKey,
      String(payload && payload.image_id || ""),
      String(payload && payload.next_image_id || ""),
      payload && payload.own_bubble_ids,
      payload && payload.next_bubble_ids
    );
    var t0 = findOverlayTarget(payload && payload.image_id);
    var t1 = findOverlayTarget(payload && payload.next_image_id);
    // 拒绝任何一条几何前提时都要顺手扔掉这条缝的旧 root：留着它就会和「两半渲染」
    // 同时出现在屏幕上（三个东西），而调用方并不知道我们拒绝了。
    if (!seamKey || !t0 || !t1) {
      dropSeam(seamKey);
      return JSON.stringify({ ok: false, reason: "no_target" });
    }
    var host = resolveOverlayHost(t0);
    if (!isAncestorOf(host, t1)) {
      dropSeam(seamKey);
      return JSON.stringify({ ok: false, reason: "host_mismatch" });
    }
    var band = resolveSeamBand(payload, t0.getBoundingClientRect(), t1.getBoundingClientRect());
    if (!band.ok) {
      dropSeam(seamKey);
      return JSON.stringify({ ok: false, reason: band.reason });
    }

    var bubbles = Array.isArray(payload.bubbles) ? payload.bubbles : [];
    // 2026-11-11：几何也进 signature。以前只有 `cleaned_url + bubbles`，接缝带高度
    // （`top_h_px` / `band_*`）变了也走「同一场景」复用：节点不重建、字号不重新拟合，
    // 文字/盖板停在旧带的位置（用户：「截页那句放到下一页，翻回去才回到中间」）。
    var signature = djb2Hash(JSON.stringify([
      payload.cleaned_url || "",
      Number(payload.band_left_px) || 0,
      Number(payload.band_top_px) || 0,
      Number(payload.band_width_px) || 0,
      Number(payload.band_height_px) || 0,
      Number(payload.top_h_px) || 0,
      Number(payload.source_width_px) || 0,
      Number(payload.source_height_px) || 0,
      bubbles
    ]));
    var existing = seamsByKey.get(seamKey);
    if (existing && existing.signature === signature && existing.root.isConnected) {
      // 同一场景（「原文 → 翻译」贴回）：只同步位置，保留节点身份（重建就是肉眼可见的闪烁）。
      existing.payload = payload;
      existing.t0 = t0;
      existing.t1 = t1;
      syncSeamPosition(existing);
      startFrameSync();
      // 接缝还在，图场景可能刚被重贴过 —— 两半再摘一遍（重影防线）。
      suppressTrackedHalves(String(payload.image_id || ""));
      suppressTrackedHalves(String(payload.next_image_id || ""));
      return JSON.stringify({ ok: true, rebuilt: false, bubbles: bubbles.length, mode: "seam" });
    }
    if (coverNodesEmpty(bubbles)) {
      dropSeamHalfSuppress(seamKey);
      if (existing) dropSeam(seamKey);
      return JSON.stringify({ ok: true, rebuilt: true, bubbles: 0, mode: "seam" });
    }

    var scene = createRenderScene(seamKey, { bubbles: bubbles, cleaned_url: payload.cleaned_url || null });
    var coverNodes = [];
    var textNodes = [];
    scene.layers.forEach(function (layer) {
      if (!layer.active) return;
      var node = layer.content && layer.content.node;
      if (!node) return;
      node.dataset.mtLayer = layer.id;
      // 层 id 落到 DOM 上（约定与普通场景一致）：接缝上的气泡也可以按 id 摘除。
      node.dataset.mtSeamKey = seamKey;
      if (layer.type === LAYER_TYPES.COVER) coverNodes.push(node);
      if (layer.type === LAYER_TYPES.TEXT) textNodes.push(node);
    });
    if (coverNodes.length === 0 && textNodes.length === 0) {
      if (existing) dropSeam(seamKey);
      return JSON.stringify({ ok: true, rebuilt: true, bubbles: 0, mode: "seam" });
    }
    logTextOverlap(textNodes, "seam=" + seamKey);

    var layer = ensureLayerOnHost(t0);
    var root = document.createElement("div");
    root.className = "mt-overlay-root __mt_scene_root __mt_seam_root";
    root.dataset.mtOverlay = "true";
    root.dataset.seamKey = seamKey;
    var cleanedValue = payload.cleaned_url ? maskCssValue(payload.cleaned_url) : "";
    if (cleanedValue) root.style.setProperty("--mt-cleaned-image", cleanedValue);
    // 所有背景先绘制、所有译文后绘制（与普通场景同序）。
    coverNodes.forEach(function (node) { root.appendChild(node); });
    textNodes.forEach(function (node) {
      var delay = Math.min(textNodes.indexOf(node) * 34, 320);
      node.classList.add("mt-stream-enter");
      node.style.setProperty("--mt-stream-delay", delay + "ms");
      root.appendChild(node);
    });

    var entry = {
      seamKey: seamKey,
      payload: payload,
      t0: t0,
      t1: t1,
      // 绑定时两张图的内容地址：虚拟化阅读器换图后这条缝就不属于当前画面了（见 syncSeamPosition）。
      t0Src: targetImageSrc(t0),
      t1Src: targetImageSrc(t1),
      root: root,
      layer: layer,
      cleanedUrl: String(payload.cleaned_url || ""),
      textNodes: textNodes,
      signature: signature,
      reason: "",
      lastRect: null,
      fontPending: true,
      // 上次字号拟合时的带高（2026-11-23 锚点回稳补拟合用，见 syncSeamPosition）。
      lastFitAnchorHeight: null
    };
    if (existing && existing.root.isConnected) {
      // 只替换旧 root：旧盖板/旧译文跟着旧 root 一起移除。
      // 被旧接缝挡掉的两半**保持抑制**（登记在 suppressedHalves 里，接缝失效时才恢复）——
      // 这里不能 restore：下一张图那半在宿主侧已经摘过一次，恢复后不会被再次抑制，
      // 会和新接缝同时出现（重影）。
      existing.root.replaceWith(root);
    } else {
      layer.appendChild(root);
    }
    seamsByKey.set(seamKey, entry);
    syncSeamPosition(entry);
    startFrameSync();
    // 接缝上屏 → 立刻把两侧的「半块」再摘一遍（宿主侧也会摘，幂等；重影防线）。
    suppressTrackedHalves(String(payload.image_id || ""));
    suppressTrackedHalves(String(payload.next_image_id || ""));
    // 镜像去重（2026-11-22 重影防线）：普通场景里与接缝气泡同文本、矩形重叠的那份
    // 摘掉 —— 跨缝气泡以接缝带为准（盖板是跨缝完整形状）。晚邻接补建 / 场景在
    // seamSuppress 登记之后才上屏的时序缺口由这里兜住。
    var seamDeduped = 0;
    liveSceneBubbles(seamKey).forEach(function (other) {
      if (other.isSeam) return; // 接缝 vs 接缝不去重：两条缝各管各的气泡
      textNodes.forEach(function (node) {
        if (!node.isConnected) return;
        var rect = node.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return;
        if (!findDuplicateLiveBubble(node.textContent, rect, [other])) return;
        var removed = suppressBubble(other.sceneId, other.bubbleId);
        if (removed > 0) {
          seamDeduped += 1;
          console.log("MTDEDUP seam=" + seamKey + " suppress_scene=" + other.sceneId +
            ":" + (other.bubbleId || "?") +
            " text=" + normalizedBubbleText(node.textContent).slice(0, 16));
        }
      });
    });
    textNodes.forEach(function (node, index) {
      window.setTimeout(function () {
        if (node.isConnected) {
          node.classList.remove("mt-stream-enter");
          node.style.removeProperty("--mt-stream-delay");
        }
      }, Math.min(index * 34, 320) + 420);
    });
    return JSON.stringify({
      ok: true,
      rebuilt: true,
      bubbles: textNodes.length,
      covers: coverNodes.length,
      suppressed: seamDeduped,
      mode: "seam"
    });
  }

  function coverNodesEmpty(bubbles) {
    return !Array.isArray(bubbles) || bubbles.length === 0;
  }

  function applySeamSceneJson(jsonText) {
    try {
      var payload = typeof jsonText === "string" ? JSON.parse(jsonText) : jsonText;
      return applySeamScene(payload);
    } catch (err) {
      return JSON.stringify({ ok: false, reason: "exception:" + String(err && err.message || err).slice(0, 80) });
    }
  }

  /** 某条缝当前是否真的在渲染（诊断用：Kotlin 侧据此决定要不要抑制两半）。 */
  function seamSceneState(seamKey) {
    var entry = seamsByKey.get(String(seamKey || ""));
    if (!entry) return "absent";
    if (!entry.root || !entry.root.isConnected) return "detached";
    if (entry.root.style.display === "none") return entry.reason || "hidden";
    return "visible";
  }

  /**
   * 把某张图（imageId）的场景层切成**纯展示**：整棵 root 禁用指针事件，触摸穿透到页面。
   *
   * 用途：截图翻译的译文是盖在**仍可交互的网页**上的，气泡自带的 click（点一下看原文）
   * 会吃掉触摸/滚动（用户 2026-10-14 报「影响应用交互」）。活翻译链路不调用它。
   */
  function noTouch(imageId) {
    var root = document.querySelector('.__mt_scene_root[data-image-id="' + String(imageId || "") + '"]');
    if (!root || !root.classList) return 0;
    root.classList.add("__mt_no_touch");
    return 1;
  }

  window.MtOverlay = Object.freeze({
    noTouch: noTouch,
    applyScene: applyScene,
    applySceneJson: applySceneJson,
    // 接缝覆盖层：一条图缝一个 root，一块盖板 + 一份译文（跨缝不再各画半块）。
    applySeamScene: applySeamScene,
    applySeamSceneJson: applySeamSceneJson,
    seamSceneState: seamSceneState,
    removeSeamScene: dropSeam,
    removeScenes: removeScenes,
    // 定向摘除单张图的场景（截图覆盖层收起时用，绝不许用 removeScenes 代替）。
    removeScene: removeScene,
    // loading 框（2026-10-02）：正在处理的图上方浮一个胶囊，文案由 Kotlin 按阶段下发。
    showLoadingJson: showLoadingJson,
    hideLoading: hideLoading,
    clearLoadings: clearLoadings,
    // 清理图晚绑定（§5）：页面级异步产物落地时直接写已存在的 DOM，不重渲染。
    applyCleanedImage: applyCleanedImage,
    applyCleanedImages: applyCleanedImages,
    pendingCleanedImageIds: pendingCleanedImageIds,
    // §11 视觉去重：按气泡摘掉已渲染的遮罩+译文，不重发场景。
    suppressBubble: suppressBubble,
    restoreSeamHalves: restoreSeamHalves,
    // §11 跨图 union：相邻分片回来时把某气泡的遮罩换成跨图完整形状。
    updateBubbleCover: updateBubbleCover,
    // 诊断出口：验收脚本可直接读。
    _overlays: overlaysById,
    _seams: seamsByKey,
    _loadings: loadingById,
    _suppressedHalves: function () { return suppressedHalves; },
    _resolveSeamBand: resolveSeamBand,
    _fitBubbleFontSize: fitBubbleFontSize,
    _resolveFontSizeRange: resolveFontSizeRange,
    _probeLineCount: probeLineCount,
    _keepStrictLineCount: keepStrictLineCount,
    _isShortTranslation: isShortTranslation,
    _lineKeepRatio: function () { return LINE_KEEP_RATIO; },
    _lineKeepRatioShort: function () { return LINE_KEEP_RATIO_SHORT; },
    // 行数崩坏兜底（2026-11-22）：0.90 档拒绝后、放开会撑爆行数时的降档比例。
    _keepStrictLineCountWithFallback: keepStrictLineCountWithFallback,
    _lineKeepFallbackRatio: function () { return LINE_KEEP_FALLBACK_RATIO; },
    // 场景间视觉去重（2026-11-22 重影）：纯函数出口，供验收脚本表驱动。
    _normalizedBubbleText: normalizedBubbleText,
    _rectOverlapRatio: rectOverlapRatio,
    _findDuplicateLiveBubble: findDuplicateLiveBubble,
    _narrationLinesAreReadable: narrationLinesAreReadable,
    _resolveSourceLineHeight: resolveSourceLineHeight,
    _defaultLineHeight: function () { return DEFAULT_LINE_HEIGHT; },
    _logTextOverlap: logTextOverlap,
    _resolveCoverQuad: resolveCoverQuad,
    _resolveCoverSegments: resolveCoverSegments,
    _createCoverLayers: createCoverLayers,
    _formatTranslationForOriginalLines: formatTranslationForOriginalLines,
    // CJK 邻接空白清理（2026-11-22，与 Kotlin CjkJoinerWhitespace.strip 同权重）。
    _stripCjkJoinerSpaces: stripCjkJoinerSpaces,
    // 像素感知均衡断行（2026-10-14）：纯函数入口，供验收测试表驱动。
    _breakBalancedLines: breakBalancedLines,
    _formatBalancedLines: formatBalancedLines,
    _segmentTextForBreaking: segmentTextForBreaking,
    _countGreedyLines: countGreedyLines,
    _rebalanceTextNode: rebalanceTextNode,
    // 省略号不可拆（2026-11-22 用户反馈「省略号太长了，占据了两行」）：
    // 连续省略号合并为一个断行单元 + 内容写入时在 … 字符之间插 WORD JOINER。
    _mergeEllipsisRuns: mergeEllipsisRuns,
    _ellipsisGuardedText: ellipsisGuardedText,
    // 断点不劈省略号（2026-11-23 真机 `哇……这` → 「哇…｜…这」）：宽度二分的额外约束。
    _probeSplitsEllipsis: probeSplitsEllipsis,
    // 行数还原（2026-11-23）：对话泡（实底）也按原文行数重排，供验收表驱动。
    _restoreSourceLineCount: restoreSourceLineCount,
    _polygonRotationDeg: polygonRotationDeg,
    _sanitizeRenderRotationDeg: sanitizeRenderRotationDeg,
    // 透视变换（2026-11-21）：四角点 → matrix3d。纯函数出口，供验收表驱动。
    _quadHomographyMatrix: quadHomographyMatrix,
    _orderQuadCorners: orderQuadCorners,
    _shouldUseVerticalLayout: shouldUseVerticalLayout,
    _getCleanedPatchStyle: getCleanedPatchStyle,
    _clipConvexPolygonToRect: clipConvexPolygonToRect,
    _polygonClipPathPercent: polygonClipPathPercent,
    _maskCssValue: maskCssValue,
    _dynamicStrokeWidth: dynamicStrokeWidth,
    _buildSolidBackgroundBox: buildSolidBackgroundBox,
    _dataUrlToObjectUrl: dataUrlToObjectUrl
  });
})();
