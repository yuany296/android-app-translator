# Todolist

## 101. 用户 2026-12-06：截页重影再现（「……倒不如说，干脆」+ 整句叠加）—— 迟补带被过期卫兵拦死 + 等待窗收紧（2026-12-06）

### 一、现场与定位（真机 Lezhin《언더라인》8화，scrolls/3|4 缝）

- 用户截图：一个泡里四行两块叠字 ——「……倒不如/说，干脆」（半截块）+
  「倒不如说是个机会，/说不定早就放弃了。」（整句块），样式还不一样。
- CDP 取证（`.scratch/probe-scenes2.js`）：两条 `__mt_scene_root` 各有一个泡 ——
  scrolls/3 场景底部（local y=1428/1462）半截块 + scrolls/4 场景顶部（y=0）整句块。
- 日志链（2026-12-06 13:55 那轮）：
  1. `band_pair cur=scrolls/3 next=none no_next` → 等待 ~1.4s 放弃（**滚动静止 1 判即弃**，
     用户读图的短停顿就中招）→ `band_prep band=256 botH=0` → 底部跨缝泡按 owned 渲染半截，
     不移交、无接缝带；
  2. scrolls/4 反而拿到 `topH=256`（scrolls/3 的底带缓存），OCR 看到整句 →
     `slice_classify orphan_adopted=1` → 裁到本图可见区整句渲染；
  3. 两边各画一份 → 重影。之后 `no_target`（元素被阅读器卸载）/ content_reuse 重贴，
     坏场景一直留着。
- **为什么 §41 的迟补带（`tryLateSeamBand`）没兜住**：13:59:36 content_reuse 重贴
  scrolls/4 时它**根本没尝试**（日志里连 `seam_race_skip` 都没有）——
  `placedIds.contains(prevImage.id)` 在阅读器重建 `<img>` 元素后**恒 false**
  （placedIds 存的是旧元素 id），函数在这里静默 return。 §98 的
  `seam_next_ids_resolve` / `seam_dispatch` 本身是好的。

### 二、实现（app/EmbeddedBrowserScreen.kt）

1. **`tryLateSeamBand` 卫兵修正（根修）**：`placedIds.contains(prevImage.id)` 改成
   `placedIds.contains(...) || renderedScenes.containsKey(prevImage.src)` —— 元素重建后
   只要上一张场景还在缓存就继续；带按**当前**元素 id 下发，两半摘除登记跨场景重贴生效
   （§98 `seamHalfSuppress`）。所有静默 return 补 `seam_race_skip reason=…` 日志。
2. **等下一页出现更耐心（少进坏状态）**：
   - 滚动静止 **2 连判**才放弃等待（原来 1 判就弃，`NEXT_PAGE_STILL_GIVE_UP_ROUNDS = 2`）；
   - 等待窗 `NEXT_PAGE_WAIT_ROUNDS` 6 → **9**（总窗 ~6.3s；真机实测下一张 5s 左右才进
     扫描列表，6 轮 4.2s 差一点）；章节末尾由 2 连静止提前放弃，不会白等满窗。
3. **下一张位图取失败重试**：`next_bitmap_wait` 等最多 3 轮（~2.1s）再放弃 ——
   blob/canvas 站点（Pixiv）元素没渲染完时取像素是瞬时失败，URL 站点也可能撞网络抖动，
   直接带 `botH=0` 开翻等于放弃整条跨缝链路。

### 三、验证

- 全模块单测绿（改动只在会话编排层，SeamRaceBand 纯逻辑未动）。
- 真机复现闭环（`install -r` 后驱动浏览器重新连续翻译同一话，反向滚动顺序
  scrolls/6→5→4→3）：scrolls/4 先翻（orphan 整句），scrolls/3 后翻时**拿到 botH=256**
  （next 已在）→ `slice_classify cross=1` → `cross_out_probe flags=[1,…] probe=i0:ok` →
  **`seam_next_ids_resolve own=mt8 next=mt7 payload=[c0] resolved=[b0]`** →
  **`seam_dispatch own=mt8 next=mt7 ok=true texts=[차라리⏎기회였으면 포기라도 했→要是当成机会的话，大概早就放弃了]`**
  —— 正常移交 + 接缝带路径整条打通，scrolls/4 侧的半截按真实 id 摘掉。
- 视觉：缝上只剩**一块盖板一份译文**「要是当成机会的话，大概早就放弃了吧。」，
  无叠字、无露原文（截图留档 Emulator PIxel_8）。
- `next_bitmap_wait round=1..3` 日志按设计出现（scrolls/7 取图失败重试后照常处理）。

### 四、留给人工

- 见 `HumanTODO.md` 2026-12-06 第二条清单：正向顺序（scrolls/3 先于 scrolls/4）重放、
  章节末尾的等待窗体感、Pixiv 链路的 `next_bitmap_wait` 频率。

## 100. 用户 2026-12-06：「不想留着错误的术语在历史记录里」—— 查找并替换译文（2026-12-06）

### 一、需求

- 用户：「加个查找译文并替换的功能。因为我有时候不想留着错误的术语在历史记录里。
  虽然好像后面如果再翻译同一页是会重新翻译的。但是我就是想要这个功能。」
- 落点选**句子表**（`SentenceTranslationRepository`，5000 条）：2026-10-31 起界面上的
  「翻译历史」tab 直接读它，**看到的和实际生效（复用）的是同一份数据**；
  旧页面快照库（`TranslationHistoryRepository`，500 条）只剩回填来源/现场合并两个内部
  用途，它的展示界面 `HistoryScreen` 已不在任何 tab 挂载，本轮不动。

### 二、实现

- **core-store**（`SentenceTranslationRepository`）：
  - 实例方法 `replaceInTranslations(query, replacement): SentenceReplaceResult`：
    全库一次扫描、只匹配**译文**、不区分大小写、**字面替换**（不是正则，`替换为`
    里带 `.` `*` 也不会被解释）；只换值不动键（原文是缓存键），命中统计/来源列表
    保留，`glossaryFingerprint` 落 `manual`（与单句手工改译同待遇：术语表不再覆盖）；
    有改动才落盘一次。
  - 纯函数 `replacedTranslation(entry, query, replacement): SentenceReplaceOutcome`
    （sealed：`Updated` / `NotMatched` / `BlankResult`）：三种边界都按「宁可不动数据」处理 ——
    查找词空白=未命中；替换后归一化（trim+压空白）为空=**跳过不改**（存空句等于没翻）；
    替换前后一模一样（含只差大小写）=未命中（不空转落盘、不白动指纹）。
- **app**：
  - 新文件 `FindReplaceDialog.kt`：查找/替换两个输入框 + 实时命中预览（最多列 20 句，
    其余只报数「还有 N 句没列出来，替换时会一起处理」）；预览行 = 原文一行 + 新译文
    （换上的词用品牌色高亮，与搜索命中同配色）；预览归一化 `normalizeForPreview`
    与落库同口径（预览什么就是什么）。入口在翻译历史页标题行「查找替换」（清空左边）。
  - `SentencesScreen` 加 `onReplace(query, replacement)` 回调；`MainActivity` 里
    IO 线程调 `replaceInTranslations` → `refreshSentences()` → toast
    （「已替换 N 句 · 以后遇到都用新译文[ · M 句替换后为空已跳过]」）+
    日志 `sentence_replace done query_len=.. changed=.. skipped=..`。

### 三、验证

- 单测 16 条全绿：core-store `SentenceReplaceInTranslationsTest` 10 条（只匹配译文/
  大小写/多处替换/正则元字符字面/空白查找/manual 指纹+统计保留/整句替换成空白跳过/
  no-op 不算改动/替换后空白归一化）+ app `FindReplaceDialogTest` 6 条（高亮段拼接
  完整还原/空替换词/替换词不在文本/20 处封顶后文本完整/首尾高亮/预览归一化同口径）。
- 真机闭环（Pixel_8 emulator-5554，`install -r` 保数据，库内 1131 句）：
  - 入口：翻译历史页标题行出现「查找替换」；弹层文案/两输入框/「替换 0 句」置灰 ✓。
  - 端到端（拿库里只出现 1 次的「Spinoff」做**可回退**试验）：查找 Spinoff →
    预览「会改到 1 句」+ 新译文高亮 SpinoffX → 点替换 → toast「已替换 1 句 ·
    以后遇到都用新译文」→ `run-as` 拉文件确认译文已变 + 指纹已落 `manual` ✓。
  - **数据零残留**：测试后 force-stop → 推回测试前拉好的原始 JSON（md5 前后一致
    `3f4252d3…`）→ 重启 App ✓。`adb input text` 进不了 CJK（只认 ASCII），
    中文查找路径已由单测覆盖。
- 复用语义（无需人工验）：替换出的 `manual` 指纹让这句永远跳过术语指纹校验，
  下次遇到直接用新译文 —— 与单句「改译文」同一套机制。

### 三·五、追加：预览误读修正（2026-12-06 用户反馈「第一个译文和原文都没有 en」）

- 现场：用户拿「en」（替换为空）试，两条命中看着都像误命中 —— 预览只显示了**替换后**
  的新译文（`Ge Pixiv` / `ab tertainmt`），命中词已经被删掉，看不出这句为什么命中。
- 数据核实（`run-as` 拉文件）：两条都是**译文合法命中**——`Gene Pixiv`（Gen**en**…
  即 "Gene" 的 "en"）和 `（ab Entertainment、大队员）`（两处 en）；原文没参与匹配，
  「只匹配译文」的口径没问题。
- 修正：预览行改三行 = 原文（小字）+ **原译文（命中词 ignoreCase 高亮）** + 「→」新译文
  （替换词高亮）。新增纯函数 `buildQuerySegments` / `buildQueryAnnotated`
  （20 处封顶，与 `highlight()` 同思路），`FindReplaceDialogTest` 加 4 条（高亮完整还原/
  未命中/空查找词/封顶）。真机复验同款「en→空」场景：命中处高亮、删词结果一目了然 ✓
  （弹窗取消，未写数据）。

### 四、留给人工

- 见 `HumanTODO.md` 2026-12-06 清单（中文查找替换的真机抽查、按「按页」视图确认同步）。

## 98. 用户 2026-11-21 晚：跨页气泡残影根修三——倒序处理时接缝带摘不到下一侧半块

### 一、现场与定位（真机 RIDI《던전을 그리는 화가》17화）

- 用户截图：一个大泡里「내가」原字露出 + 半截淡韩文 + 残留译文「日记里」叠在上面
  （「单页的截页的识别结果又出来了。和合成的图的识别重叠了。有重影了。」）。
- WebView CDP 取证（`adb forward` + Runtime.evaluate，诊断脚本存 `.scratch/cdp-eval.ps1`）：
  - `mt34` 场景含顶边碎片泡 b0「日记里」（`y=0, h=4.53%`，bg=none 无盖板，原字透出）；
  - 接缝带 `mt38|mt34` 在屏（own 侧 mt38 半块已摘，`textNodes=0`），但 mt34 的 b0 **从未被摘**；
  - 残影 = 原字（接缝带被用户点成「原文」peek 时全透明）+ mt34 碎片泡的译文/盖板 同屏叠加。
- 根因（日志 `seam_dispatch own=mt38 next=mt34` + 处理时序还原）：
  **倒序处理**——下一张（mt34）先翻（当时 `topH=0`，没收到移交，场景只有自己 OCR 的
  `b*` 气泡），上一张（mt38）后翻才产出接缝带。`SeamBandScene.nextBubbleIds` 由管线写成
  `c${crossOut.size}`（假定「下一张稍后翻译时会拿移交建出 c0」），在已定稿的 mt34 场景里
  **指向不存在的节点** → `suppressBubble` 摘 0 个 → 下半块残留 = 「单页截页的识别结果」
  叠在「合成图的识别」（接缝带）上。§95 的 `seamHalfSuppress` 只保证「重贴后按登记再摘」，
  登记的 id 本身错了它也无能为力。

### 二、实现

- `SeamNextBubbleResolver`（纯函数 + 7 条单测）：接缝带下发前，若下一张图场景**已渲染**
  （`renderedScenes[nextImage.src]` 存在）且 payload 的 id 不全在其中，按几何解析真实 id：
  - 带越过本图下缝的深度 = `(band_top + band_h - top_h) - source_h`（本图源图像素；
    下条带本就从下一张图顶部裁出、显示宽度一致，像素深度同刻度）；
  - 带在下一张图上的投影 = x ∈ [band_left, band_left+band_w]（本图源宽百分比）、
    y ∈ [0, 越缝深度 ÷ 下一张图源高]；
  - **中心点**落在投影内的下一张场景气泡 = 要摘的半块（中心判定防误伤邻居：
    带框含排版外扩，邻居可能碰到边但中心不会）；
  - 下一张还没翻（正向顺序）、payload id 全部存在、几何不命中三种情况都原样返回
    payload，行为与改动前一致。
- `EmbeddedBrowserScreen.afterScenePlaced`（两条下发路径的汇合点）：下发前调用
  `resolveNextBubbleIds`（局部函数，读 `renderedScenes`），改动发生时打
  `seam_next_ids_resolve own=.. next=.. payload=.. resolved=.. scene=..`；
  `seamBySrc` 缓存、`seamSuppress` 登记、渲染层 JSON 全部用换好的 `SeamBandScene`。

### 三、验证

- 单测 `SeamNextBubbleResolverTest` 7/7（用例几何数字取自真机 logcat 现场）。
- 真机复现触发：新会话从章节中部起翻后向上回滚，日志命中
  `seam_next_ids_resolve own=mt80 next=mt73 payload=[c0] resolved=[b0, b1] scene=[b0, b1]`
  → `seam_dispatch ok=true`；
- 观感：原残影泡（mt85|mt83「내가 알기로」）现渲染为一块干净盖板「据我所知 …」，
  无「日记里」碎片、无露字；下方泡「我现在应该还在和乔瓦尼同步中才对。」完好。

## 99. 用户 2026-11-22 第十三轮：倾斜文本末行斜度不对（墨迹行带重切 + 带内屏蔽）

### 一、定位

- 用户：「倾斜文本形变还是有点问题，最后一行斜度不对。别的项目是怎么做的？找找参考」。
- 现场：`emulator-5554`→后来自建 `Pixel_8`（emulator-5556），RIDI 匾额页（quests 任务牌，
  3 行斜排金字，行角 11.6° / 9.75° / 8.05°——基线拟合实测）。
- 量法（可复现）：`blob→canvas` 取页面原图，金墨迹 mask + 投影扫描 / 每列墨迹底缘
  鲁棒基线拟合（`.verify/measure_tilt4.py`、`.verify/baseline_fit.py`）。
- DOM 实测：宿主下发 `text_polygon` 上边 11.46° / 下边 8.47°（像素空间），渲染末行 8.25°。
- 根因链（`ink_tilt` 探针 + `ocr_texts_dropped` 日志钉死）：
  1. **行分组被斜排 AABB 骗了**：斜排行的外接框高度 = 字高 + 行宽×sinθ（182px），
     相邻行 y 重叠 51% ≥ `SAME_LINE_OVERLAP`(0.45) → 3 行被并成 2「行」
     （`ocr_texts_dropped: blocks=4` 三行块齐全，`lines=2 lb=2`）；
  2. **末行窗口混进邻行**：`estimateLineTiltQuadPx` 拿「最后一个行框」当末行，
     它实际跨了两行 → 底边角度取了「两行混合」的 ~8.5°，且未行真值 8.05° 被埋掉；
  3. Paddle 精确逐行四边形在合块后丢弃（`mergedTiltQuadOf` 倾角差 > 8° 直接返回 null）。

### 二、参考项目调研（用户点名要看）

- **BallonsTranslator**（`textblock.py`）：块角 = 所有行方向**向量和的 atan2**（≈均值），
  |角|<3° 死区；渲染时整块**一个 rotate**（`get_transformed_region` 的逐行单应只用于 OCR 取字，
  不用于渲染）。**不做逐行透视渲染**。
- **manga-image-translator**（`mit_merge_textlines`）：`angle = mean(各行角度)` → 整块单角度渲染。同上。
- **本工程前身浏览器扩展**（`C:\homework\translator`，`layout/placement.js`）：
  块角 = 可信行角的**中位数**（`geometryReliability !== "fallback"` 过滤）；
  行间倾角差 > 8° 拆成不同块；DOM 渲染 `translate(-50%,-50%) rotate(中位角)`。
  行分组用**旋转投影**（`ocr-display-geometry.js buildRotatedClusterRows`：
  行中心投影到法向轴再按距离分行）——不是裸 y 重叠。
- 结论：**三家全部是「单角度整块旋转」，没有一家做逐行透视**；我们的 matrix3d 梯形
  保真度更高，但对输入数据质量敏感——这正是翻车点。参考项目最值得抄的是
  「逐行几何来自墨迹投影，不来自 OCR 分组」。

### 三、实现（core-translate + app）

- `TextSkewEstimator.inkRowBands`（新，纯 Kotlin + 单测）：窗口墨迹按块级投影角旋转，
  1px 行直方图 + 平滑 + 0.10×峰值阈值切「**墨迹行带**」，每条带给 AABB 与 **ry 区间**。
- `WebtoonImageTranslator.estimateLineTiltQuadPx` v2：先按行带重切，取**首、末行带**
  重建透视梯形（`band_quad=ok(top/bot)` 探针）；行带不足 / 重建失败退回逐行框老路径。
- `lineTiltQuadFromWindow` 支持**带内屏蔽**：斜排行的 AABB 与相邻行重叠（真机第 3 行
  窗口混进第 2 行尾部），量角前把 ry 带外像素抹成窗口众数（背景色）。
- `WebtoonImageTranslator` 字号闸：`quadThickness÷行数` 明显超过行框中位数
  （>1.35×，`QUAD_PITCH_SANITY_RATIO`）时退回中位数——行数被少算时不再把整段行距
  算进字高（匾额现场：跨 3 行梯形 ÷ 2 = 217px，真值 ~66-71px）。
- `PaddleOcrBlockMerger.mergedTiltQuadOf`：倾角**渐变**（spread 8~14°，
  `MERGED_TILT_PERSPECTIVE_SPREAD_DEG`）不再丢四边形，改用
  `TextQuadGeometry.mergeLineQuads` 把检测器精确逐行 quad 拼成透视梯形（Paddle 路径）。
- `SeamBubbleMerger.mergeDetections`：两半都有四边形时像素空间拼跨缝梯形
  （`mergePairPolygons`），不再只继承上半的（末行倾角跟着上半走）。
- `MTSEAM` 日志加 `poly=`（4 顶点），`ink_tilt` 探针加 `bands=N@deg band_quad=(top/bot)`。

### 四、验证

- 单测全绿：`TextSkewEstimatorBandTest`（新 3 条）、`PaddleOcrBlockMergerTest`
  （+2：渐变倾角保留透视梯形 / spread 过大仍轴对齐）、`SeamBubbleMergerTest`
  （+1：两半四边形拼跨缝梯形）；JS 验收 293/293。
- 上机（Pixel_8 AVD 自建实例，RIDI 会话随 AVD 数据恢复）：匾额页探针
  `skew=9.0 bands=3@9.0 band_quad=ok(11.50/8.50)`——行带正确切出 3 行（原文 3 行），
  梯形上下边 11.50° / 8.50°。
- 渲染实测（金墨迹投影量法）：译文第 1 行 11.50°（原文 11.63°）、末行 8.25°
  （原文末行基线拟合 8.05°，投影平台 7.5~8.5°）——**两端误差 ≈0.1~0.2°**；
  对比图 `.verify/plaque_compare_final2.png`。
- 遗留（非本轮，见 HumanTODO）：该泡 `lines=2`（行分组把斜排 AABB 当同行）→
  字号基线 `lineH=231` 仍偏大；行尾 `)` 残字（盖板框短 36px）。参考项目
  `buildRotatedClusterRows` 的旋转投影分组是下一步的正解。

### 五、追加一：底边角度改取**基线拟合**（用户「底边应该取底边的角度」）

- 用户点破后补的最后一刀：行投影锐度在真值附近是**宽平台**（末行 7~9° 的 Σh² 差
  < 2%，扫出 8.5 还是 9.0 全凭采样），而**基线是直的**——
  `TextSkewEstimator.baselineAngleFromLuma`（新）：每列墨迹最低点 + 两轮离群剔除的
  线性拟合；行带路径量角时优先用基线角（与矩形角差 >12° 才退回投影口径）。
- **ry 掩膜改单侧**：双向掩膜会把本行边缘的字缘像素误删——JVM 真数据测试实锤
  双向 9.63° vs 单侧 8.38°（真值 8.05）。底缘拟合取「每列最低墨迹」，上方邻行的
  墨迹天然不会被取到，只需挡「带下方」的下一行字尾。
- JVM 真数据测试 `TextSkewBaselineRealDataTest`（`.verify/orig_luma.bin` 本地数据，
  缺文件自动跳过）：未掩膜 8.17° / 单侧掩膜 8.38°（真值 8.05°）。

### 六、追加二：**回退 Paddle 透视分支 + 3° 死区**（用户「好多地方被误认为有倾斜」）

- 用户反馈：不少图上**没有倾斜**的地方被判成斜的了。根因 = 当天上午加的
  `mergedTiltQuadOf`「倾角渐变(8~14°)拼透视梯形」分支：Paddle 对水平文字的检测框
  自带 ±2~5° 角度噪声，两行噪声差落进 8~14° 是常事 → 水平块拿到斜四边形。
- 按用户指示**回退该分支**（`spread > 8°` 恢复为丢四边形）——参考项目
  （BallonsTranslator / manga-image-translator）对倾斜一律**单角度 + 3° 死区**，
  不做逐行透视；透视梯形只留给墨迹行带路径。
- **3° 死区闸**：`TextQuadGeometry.isPerspectiveQuad`（新，纯函数 + 单测）——
  梯形上/下边的绝对倾角都要 ≥ 3° 才承认透视；宿主行带路径与逐行框回退路径的
  产物都要过这道闸，贴地的一律当水平（不渲染倾斜）。
- 夹具页方案按用户指示放弃（「不用夹具了，用这个截图吧」）：
  `TextSkewBaselineRealDataTest.fullTiltChainOnUserScreenshot`（新）用**用户提供的
  匾额原图**（555×616，`.verify/user_plaque_luma.bin`，缺文件自动跳过）钉整条链：
  块投影角 ≈9.8°、行带 3 条、首行基线 ≈11.4°、末行基线 ≈7.8°、梯形 11.4/7.9
  且 `isPerspectiveQuad` 通过（真值 11.3~11.6 / 7.3~8.2）。
- 全部单测 + JS 293/293 复绿；APK 已装 Pixel_8（emulator-5556）。
  现场复测受阻：17 话与 16 话的 RIDI 租期到期（「대여 기간이 만료」），
  等用户续租后按 HumanTODO 复测。



## 97. 用户 2026-11-21 第十二轮：Paddle 排版跟 ML Kit 同步（逐行框接入）

### 一、定位

- 用户：「paddle 这个排版有问题……目标是行数和字号都尽量还原原文……
  之前只改了 ML Kit 的，paddle 也需要同步一下，好像还有行距的这些修改」。
- 现象（模拟器 `emulator-5554`，OCR=Paddle）：同一页里带气泡的对话
  `바깥에 / 다녀와 보니 / 차이가 확실히 / 느껴진다.` 译文 **29.4px**（原文按
  字形量约 22~24px），整块比原文高、贴近气泡上沿；行距固定 1.25（渲染层默认）。
- 日志证据：`ink_tilt: lit=0/0[] |b0 lineH=88.0 lines=4 lb=0` —— `lb=0` 说明
  **没有逐行框**，字号只能退回 `块框高 ÷ 行数`（含行距，n 行时误差
  `(2×行距 + 字高) ÷ 3` 起）；DOM 上 14 个节点 `--mt-line-height` 全是默认 1.25。
- 根因：昨天的「版式跟原文」（§95）与行距测量全部依赖 `Bubble.lineBoxes`，
  而它只有 ML Kit 有（`Text.Line.boundingBox`）；Paddle 只在
  `PaddleOcrBlockMerger.mergeGroupToBlock` 里给了 `lineCount`。

### 二、实现

- `PaddleOcrBlockMerger`：
  - 横排合并块用已有的 `groupByRows` 产出**逐行框**（同一行的多个碎片取并集），
    与 `lineCount` 同源；
  - **单块也补一条行框 = 自己的框**（`withSelfLineBox`，条件：带四边形 + 非竖列 +
    尚未有行框）。Paddle 最普遍的形态就是「一行一个 quad」，气泡由多个单行块拼成，
    不补这类块 = 整条气泡仍然没有行框（第一版就是漏了这条，真机 `lb=0` 依旧）。
- `TextLayoutMetrics.dedupeLineBoxes`（纯逻辑 + 6 条单测）：逐行框按**视觉行**去重
  （中心距 < 0.55×行高 = 同一行，取并集；竖排按列宽）。接缝重叠区会把同一行报两次，
  去重后**条数就等於行数**，两者同源。
- 三处「拼气泡」的地方统一走「去重后条数 = 行数、否则整组不要行框」：
  `BubbleFirstRegionPlanner`（逐块拼泡）、`WebtoonImageTranslator.buildLocalBubbleFromGroup`
  （本地兜底分组）、`SeamFragmentGroups` / `SeamBubbleMerger.mergeDetections` /
  `SeamBubbleTailMerger`（接缝成组与半截字配对）。
- `SeamBubbleMerger.clipDetection`：裁到可见区时**保留可见区内的行框**（行数 =
  留下的条数），不再按比例折算行数却留着整块行框。
- `resolveFinalBubbles`：新增一致性闸 `boxes.size == lineCount`（竖排豁免）——
  半套行框一律当没有，宁可退回「块框 ÷ 行数」，也不让 `maskRect` 只盖住其中几行。
- 接缝带：`SeamBubbleGeometry.lineSpacingRatio` → `buildSeamBubble` 下发
  `line_spacing_ratio`，接缝气泡也按原文行距排。
- 新的诊断日志：`MTSEAM id=.. src=.. boxes=.. cover=WxH text=..`
  （行数/行框/盖板三者是否自洽，一眼可见）。

### 三、验证

- 单测：`core-translate` 全绿（`PaddleOcrBlockMergerTest` 27 项，含新增 4 条：
  多行带行框 / 同行并集 / 单行块自框 / 无四边形保持老路径；
  `TextLayoutMetricsDedupeTest` 6 项）；`app` 48 个测试类全绿；JS **293/293**。
- 真机（`emulator-5554`，Paddle，同一页同一气泡）：
  - 日志 `MTSEAM id=s0 src=4 boxes=4`（改前 `boxes=-1`）；
  - DOM：该气泡 **27.3px**（改前 29.4）、`--mt-line-height = 1.22`（改前 1.25 默认）；
    上方 3 行泡 26.1px / 1.21；
  - 截图：4 行对 4 行、行距与原文一致，行尾不再露韩文残字
    （对照图 `.verify/paddle_compare_final.png`）。
- 已知限制：远程 OCR（无四边形）不补行框；单行块行框会参与「墨迹收紧」，
  理论上可能削掉字缘几像素（真机抽查未见残字）。

## 96. 用户 2026-11-21 第十一轮：倾斜文字被拍平（接缝 / 斜置面板）—— 用 ML Kit 四角点 + 透视变换

### 一、定位

- 用户截图：游戏系统面板上的 3 行韩文（倾斜、带透视）→ 译文水平排，
  「没有倾斜度，也没有透视形变」。
- 根因是**数据层**，不是渲染层：
  - 渲染层早就支持 `rotation_deg` / `polygon`（接缝带也透传 `rotation_deg`），
    但 ML Kit 路径的 `rotationDeg` 恒为 0、`polygon` 恒为 null；
  - ML Kit 的 `Text.Line.cornerPoints`（逐行四边形）一直没被读取 ——
    检测器只取了轴对齐 `boundingBox`（`TextTiltEstimator` 的注释「ML Kit 只返回
    轴对齐矩形」即由此而来，实际 v2 API 有 cornerPoints）；
  - 墨迹兜底（最小外接矩形）对**多行块**过不了各向异性闸（真机 3 行块 728×429、
    长宽比 1.7 < 2.0）；逐行框「行高~行宽」回归实测是噪声（同一气泡 10.1°/-2.2°），
    已放弃（本轮先做过、验证后撤掉）。

### 二、实现

- `MlKitLocalTextDetector`：
  - 读 `line.cornerPoints`（顺序 TL/TR/BR/BL），拼块四边形 = 最上行上边 +
    最下行下边（透视下上下边不平行，四边形能同时表达倾斜与透视）；
  - 只在 |倾角| ≥ 2° 时带出（正常横排保持轴对齐老路径）；
  - 同一套缩放/偏移换算回原图坐标；分块/同行归并/接缝拆分重建子块时置 null
    （源四边形不再成立）；
  - 新增日志 `mlkit_quads blocks=.. quads=..`（诊断「识别器没给四边形」还是
    「下游丢了」）。
- `mt-overlay-renderer.js`：
  - `perspectiveTransformForNode`：有四边形且**确实非仿射**（上下边角度差 >0.5°
    或长度差 >2%）时，把「文字框四角 → 四边形四角」的齐次映射拼成 CSS `matrix3d`；
  - 纯旋转/纯缩放仍走原来的 `rotate()`（老路径稳定，既有单测不变）；
  - 放宽过（`__mtFitLayout`）的节点跳过矩阵（四边形只对原始框成立），回退 rotate；
  - 纯函数出口 `_quadHomographyMatrix` / `_orderQuadCorners` 供验收测试。
- 验收：JS **293/293**（新增 §17：旋转单应、梯形单应、角点排序、退化保护）。

### 三、真机验证

- 面板气泡节点实测：`rotationDeg=7.506`、`--mt-base-transform =
  translate(-50%, -50%) rotate(7.51deg)`，polygon 已下发（64.88/7.44/10.97/68.42）。
- 已知限制：ML Kit 对**部分块/部分抓取**不给 cornerPoints（实测一页 5 块里 1 块有）；
  没给时仍水平。PaddleOCR 稳定给四边形，可作为该内容的替代引擎。

### 四、第二轮：透视形变（用户「现在是斜了，但是没有透视形变」）

- 现象：块四边形来自 ML Kit 逐行 cornerPoints 合并，几何上是**平行四边形**
  （同一旋转）→ 上下边平行等长 → 渲染层透视闸判「仿射」→ 只 rotate。
  但面板原文是透视的：首行 ~12°、末行 ~3°。
- 修复：
  - `TextQuadGeometry.mergeLineQuads` / `orderCorners`（纯几何、JVM 单测）：
    **逐行**墨迹最小外接矩形 → 首行上边 + 末行下边拼梯形；
  - `WebtoonImageTranslator.estimateLineTiltQuadPx`：逐行调用
    `TextTiltEstimator.estimateRectFromBitmap(..., minAbsDeg = 0f)` ——
    最平的底行可能只有 2~3°，默认闸（≥3°）会让整块梯形拼不出来（真机实锤）；
  - 无角点四边形时补 `skew` 倾角（墨迹行投影，`TextSkewEstimator`，置信闸对比 0°）；
  - `SceneBubble.textPolygon` / JSON `text_polygon`：梯形**只给译文**做透视变形；
    遮罩/擦字仍用字形框（梯形会切掉更长中间行的两端 → 露出原文）；
  - 渲染层：`mtTiltPolygon` 优先取 `text_polygon`；透视闸（上下边角度差 >0.5°
    或长度差 >2%）通过 → `matrix3d` 齐次映射；放宽过的节点回退 rotate。
- 真机验证：面板接缝气泡 `poly=yes`、
  `--mt-base-transform = translate(-50%,-50%) matrix3d(0.840571, ...)`；
  截图里 4 行译文随面板逐行收敛（上斜下平），与原文透视一致。
- 验收：JS **293/293**、core-translate 单测全绿（新增 `TextQuadGeometryMergeTest`、
  `TextSkewEstimatorTest`）。

### 五、第三轮：修正「鱼眼」形变（用户「感觉是鱼眼透视，不是长方体的透视」）

- 现象：透视生效后文字被横向吸进去，像鱼眼，而不是长方体倾斜。
- 根因：梯形的上下边取的是**首行/末行的墨迹宽度**。居中排版的行长短不一
  （面板：首行 8 字、末行 14 字），上下边长度差 27% → 齐次变换把上半截横向挤压。
  长方体透视只改变**行方向**，不改变块宽。
- 修复：`TextQuadGeometry.mergeLineQuads` 改为「上下边**同一宽度**（块内最宽行），
  只取首/末行的**角度**表达透视」。真机复验：该四边形上下边均 ≈230px（框宽 234），
  矩阵近似仿射（透视项 ~0.001），文字呈长方体倾斜（截图见 `.verify/panel-perspective.png`）。

### 六、第四轮：末行倾角被「墨迹最小外接矩形」压平（用户「最下面这一行明显和原图的倾斜度不一样」）

- 现象：透视形状对了，但**末行几乎水平**（渲染 ~2°），原图末行明显右下倾斜（实测 ~7.3°）。
- 根因：逐行四边形用**墨迹最小外接矩形**取角度，而末行带 `(0/1)` 这类**高字形**
  （括号比汉字高）——矩形为了包住高字形，会把长边「压平」：同一行真实 7.3°，矩形给 2.2°。
  首行没有高字形，所以首行 12° 反而接近真值（原图 11.8°）。
- 修复：逐行**角度改用行投影**（`TextSkewEstimator`，对字形形状不敏感），
  最小外接矩形只提供**中心/长宽**；两者差 >10° 时退回矩形角度。
  实测原图三行：11.8° / ~8° / 7.25°；渲染后四边形的上/下边 = **11.5° / 7.5°**，
  与原文一致（对照图 `.verify/compare_panel.png`）。

## 95. 用户 2026-11-20/21 第十轮：「行数和字号都尽量还原原文」—— 放宽守行数升级为主决策

### 〇、同日追修：跨页气泡「重影」（用户：「有好多重影」）

- 现场（实机 DOM 实测）：接缝带 `mt84|mt85` 与单图场景 `mt85` 同时画着
  「是因为不被当人看…」；`mt80|mt81` 与 `mt81` 同时画着「出去外面走了一趟…」。
  `suppressedHalves` 里只有 **own 侧**（mt84/mt80）—— next 侧那半块从未被摘。
- 根因：宿主 `seamSuppress` 是一次性登记（`seamSuppress.remove`，见
  `suppressSeamHalves`），next 侧那半要等它自己的场景再贴时摘；而场景重贴
  （滚动回看触发「原文 → 译文」、阅读器换 blob 重建 `<img>`）会把半块画回来，
  登记已消费 → 接缝层与半块同时存在 = 重影。旧防线 `rebindSuppressedNodes`
  只在登记还在时生效。
- 修复：
  - `BrowserSceneBuilder.buildSeamSceneJson` 增加 `own_bubble_ids` /
    `next_bubble_ids`（`EmbeddedBrowserScreen.dispatchSeamScene` 传
    `seam.ownBubbleIds` / `seam.nextBubbleIds`）；
  - `mt-overlay-renderer.js` 新增 `seamHalfSuppress` 登记表：接缝上屏/复用即登记；
    每次 `applyScene` 重贴后按存活接缝再摘一遍（`suppressTrackedHalves`，日志
    `MTSEAM re-suppress image=… removed=…`）；接缝 invalidate 期间不摘（两半已贴回），
    恢复可见时再摘；`dropSeam` 注销登记并贴回两半。
- 验收：JS 287/287（新增 §14.1：接缝上屏即摘两半 → 强制重建 next 场景后半块
  仍被摘 → 接缝失效后两半回来）；真机来回滚动复测重复译文数 **0**。

### 一、定位（模拟器 logcat 14:53 现场）

- 用户截图：韩文 3 行泡 `어르신을/뵈러 가볼까?/허니.` → 中文渲成 4 行
  `要不要去/看看老人/家？/Honey。`（断行把「老人家」拆坏）。
- 日志证据（同一页两条表现）：
  - `MTFIT linefit bubble=s0:text src=3 looseLines=4 loose=28.9 strict=24.3 chosen=28.9`
    + `MTFITSIZE orig=53 fit=28.9 ratio=0.54` —— 行数守卫的 0.90 闸把 loose
    （4 行、字号只剩 54%）放行，行数/字号两头都没还原；
  - `MTFITSIZE bubble=b1:text orig=24.6 fit=20 ratio=0.81 box=106x85 lines=3`
    —— 行数对了但字号被窄框压到 81%（守卫只在「行数超了」时才介入，
    「行数对、字被压小」根本没被管）。
- `ink_tilt` 证实 b1 的排版框已被宿主扩到气泡内壁（`fit=375x302` vs
  `mask=330x265`），但渲染层从未用这块余量 —— 拟合始终在字形框宽度上做。

### 二、实现（mt-overlay-renderer.js，DOM 渲染链路）

- `fitBubbleFontSize` 新增第 5 参 `maxBubbleWidthPx`（气泡框宽度上限，由两个
  调用点按 `图片显示宽 × max_fit_width_percent/100` 换算传入）。
- **有上限的对话泡：主决策挪进 [字形框, 气泡框] 区间**（探针同引擎度量）：
  1. loose 参考系 = 气泡框上「放开行数」能拿到的字号（`fitsOverflowAt`）；
  2. strict = 气泡框上「守住原文行数」能拿到的字号（`fitsLinesAt`，上限仍是
     原字号 `startSize`）；
  3. strict ≥ loose × 0.90（`keepStrictLineCount` 同闸）才守行数；选中字号后再
     二分出**最小**宽度（`smallestWidthFor`：放得下就一个像素不放宽，放宽不超
     气泡框；先验「全宽放不放得下」防右端点边界漏判）。
  - 效果：行数、字号同时还原 —— 字号不再为「装进窄框」提前缩水（b1 类），
    也不再「多一行换字号」（s0 类）；放宽按需、最小、不超气泡框（用户口径）。
- 无上限（旁白 bg=none / 老宿主）：字形框内旧 strict vs loose 口径不变
  （旁白 = 缩字号优先，用户 2026-11-21 确认「还没遇到这种问题」）。
- 字号拟合缓存值改为 `{size, width}`：场景重建换新节点后由
  `applyWidenedLayoutWidth` 把放宽宽度补回（否则行数回弹）。
- `MTFIT linefit` 日志新增 `widen=当前宽/原宽 cap=上限` 字段，下一份 logcat
  直接回答「放宽有没有触发、放宽到多少」。
- 接缝带气泡（s0）不动：其排版框本身就是宿主扩过的容器框（无独立上限可放）。

### 三、真机复验追修（安装后日志：决策=3 行/22.8px，屏幕仍 4 行）

- **① 均衡重排按 canvas 行数写死硬断行**：探针在 120.83px 上判 3 行，canvas
  `measureText` 量「要不要去看」= 114.0px > 内容宽 113.98px → 判 4 行，
  `rebalanceTextNode` 按 4 行写 `\n` 硬断行，宽度放宽被硬断行抵消。
  修：fit 把探针实测行数记到 `node.__mtFitLines`（并入字体缓存），重排传入
  `expectedLines`；不一致时**不写硬断行**、把内容还原成原文交给 DOM 自然折行，
  打 `MTBREAK keep-dom-lines canvasLines=.. probeLines=..` 诊断。
- **② 放宽宽度按百分比回写丢亚像素**：探针 120.83px 判 3 行，回写
  `29.368% × 411.3 = 120.79px` → 内容宽比 114.0px 少 0.05px，浏览器又折回 4 行。
  修：`smallestWidthFor` 落地统一加 0.6px（`WIDEN_APPLY_SLACK_PX`，仍 ≤ 气泡框）；
  原框宽就能装下时直接返回原框宽（放得下不放宽）。
- **真机 DOM 实测（注入同几何场景）**：`styleW 29.514% / fontSize 22.8px /
  __mtFitLines 3 / contentH 98px`，内容断行
  `要不要去看⏎看老人家？⏎Honey。` —— 行数=原文 3 行、字号=原文 24.6 的 93%、
  宽度从 107px 最小放宽到 121.4px（气泡框上限 121.8px）。

### 四、验证

- JS 验收 280/280（§7.5 五组放宽策略 + §7.6 canvas/探针行数分歧回归）。
- 构建 + `install -r` + 启动 app；真机 DOM 复验见上（见 HumanTODO 第十轮）。

## 94. 用户 2026-11-19 第九轮：「정화.→净化。」字号缩水一半 —— halt 测宽修正 + bg=none 横向裕量

### 一、定位（用户截图 + 14:07 日志）

- 原文「정화.」（白字蓝光晕，单行大字）渲成「净化。」字号约为原文的一半。
- 日志：OCR 块 `정화.@489,1125,300x158`（拼接图）→ 气泡框 28%×12%；拟合从原字高
  起步后被**盒宽约束**压到 ~28px。三个因素叠加：
  1. ML Kit 对光晕/描边字的宽度测量偏小 ~15%（框宽 ≈ 真实字宽的 84%）；
  2. canvas 测宽带不上 `fontFeatureSettings`：渲染时全角句号按 halt 半宽，
     测量按全宽 —— 每个句号多算 0.5 字宽（「净化。」= 多算半个字）；
  3. 拟合的 padding（0.34em×2）再吃掉一点。

### 二、实现（mt-overlay-renderer.js）

- `measureTextPx`：node 的 computed style 带 halt 时，全角标点按半宽扣回
  （`punctCount × 0.5 × fontSize`），canvas 测宽与 DOM 渲染同口径。
- `fitBubbleFontSize`：bg=none 气泡拟合宽度加 25% 横向裕量
  （`FIT_NONE_WIDTH_SLACK`）—— 文字居中，向两侧溢出到擦字补片上，通常仍是
  同色背景；探针/缓存键用裕量后宽度，渲染节点 overflow:visible 不裁剪。
- halt（居中标点挤压）从 content 移到气泡节点：font-feature-settings 继承到
  content，且 measureTextPx 能从 node 的 computed style 读到。
- JS 验收 246/246；构建 + `install -r` + 重启模拟器。

### 三、验证

- 同页重截：「净化。」字号应明显回升（约 +30~50%，因 halt 修正 + 25% 裕量）。
- 若仍偏小：`adb logcat | grep MTFONT/MTBREAK` 发我；ML Kit 框宽偏小是 OCR 端
  固有限制，裕量比例（FIT_NONE_WIDTH_SLACK）可再调。
- 竖排（mt-jp-vertical）与 solid 气泡不受影响（裕量仅 bg=none；竖排另有安全系数）。

## 93. 用户 2026-11-19 第八轮：颜色提取真实像素调参体系 —— 5 个错误案例全数达标

### 一、定位（用户批量提供错误样例，确立调参工作流）

- 用户工作模式（长期）：颜色/排版渲染错的**原样截图**发过来，Agent 存进
  `core-overlay/src/test/resources/colorcases/`，用真实像素跑
  [BubbleColorExtractor] 调算法，不再猜像素值。
- 首批 5 个错误案例 + 1 个正对照：绿字羊皮纸（渲成黑字）、紫光晕暗底（深紫近黑）、
  青字过曝底（白边丢失）、黄底绿字白边（渲成黑边）、霓虹粉暗底（暗紫无描边）、
  白泡黑字（对照）。

### 二、实现

- `BubbleColorExtractor` 接 `PixelSource` 抽象（`extract(source, width, height, bubble)`），
  JVM 单测直接喂真实截图（PNG 经 PowerShell 预转裸 RGB `.raw`，单测类路径无
  java.awt）；`Color.alpha/rgb` 全部替换为位运算/手工打包。
- **修复二次量化 bug**：`pickCoreInkColor` 返回的是颜色值，外层误当桶下标再过
  一次 `bucketColor()`，选对的字身色被搅成浅薄荷绿（调参日志 winner=#529E2A、
  上屏 #A6E2AA 的怪象即此）。
- **字身核心色新口径**（`pickCoreInkColor`，替换此前一串守卫的胜者）：
  彩色桶（色度 ≥ 30、票数 ≥ max(12, 总墨量 0.3%)）里先淘汰「离背景距离 <
  最远彩桶 × 60%」的**抗锯齿混色桶**（混色必然在背景→填充连线的近背景端），
  再按 `距离 × 票数^0.5` 选——白边/光晕票多但贴字身，混色近背景，只有字身
  填充「又彩又远又有分量」。纯黑白字无彩色候选 → null → 保持众数（黑字不变）。
- **彩色字一律描边**：`BackgroundOutlinePolicy.needsOutline` 增加
  `textChromatic` 参数（填充色度 ≥ 40 → 需要描边）——青字过曝底案例的白边
  与背景亮度太近，像素上不可分（originalHadOutline 探不出），改按「彩色字
  常规配边」兜底；黑字白泡行为不变。
- harness 结果与候选明细落 `build/colorcases-results.txt`（Gradle 不回显 println）。
- 测试：`BubbleColorPixelCasesTest` 6 例（5 错案 + 1 对照，含色相/描边断言）、
  `BubbleColorRulesTest` 字身核心色 3 例（最远彩簇/混色淘汰/黑字无候选）；
  全模块测试绿，JS 246/246 不受影响；构建 + `install -r` + 重启模拟器。

### 三、调参后结果（colorcases-results.txt）

| 案例 | 调参前 | 调参后 |
|---|---|---|
| 绿字羊皮纸 | #000000 黑字 | #529E2A 绿字 + 白边 |
| 紫光晕暗底 | #FEFEFE 白字黑边 | #2A02E2 紫字 + 白边 |
| 青字过曝底 | 青字但无描边 | #0A7A86 深青 + 白边（彩色字一律描边） |
| 黄底绿字 | #C2E266 浅混色 + 黑边 | #A2DA32 绿字 + 白边 |
| 霓虹粉暗底 | #8E366E 暗紫 | #CA06BE 亮品红 + 白边 |
| 白泡黑字（对照） | 黑字白边 | 不变 |

### 四、遗留 / 后续

- 已知限制：白边与背景亮度几乎相同（青字过曝底）时 originalHadOutline 探不出，
  依赖「彩色字一律描边」兜底；黑字+白边的原有判定不受影响。
- 品红案例渲染里文字后面有一块**擦除矩形痕迹**（擦字贴片没融合），单独问题待查。
- 译文尾巴「..」等 OCR 噪点字符，待做噪声清理。

## 92. 用户 2026-11-19 第七轮：一个气泡被 ML Kit 拆成两段两种字号 —— 字号闸「同列堆叠」例外

### 一、定位（用户截图 + 13:55 日志）

- 「그럼 그때 알려줄 테니 그동안은 초상화에서 쉬고 있어.」4 行气泡被拆成两段各自
  翻译渲染（前 3 行大字 + 末行小一号）。日志：
  `bubble_region_stats detected=0 blocks=2`（区域检测器本次没找到白泡，文字块走
  散块分组）+ `block_merge_reject reason=FONT_SCALE gap=98>98 lh=89
  a=463,72,349x109 b=466,0,351x69`。
- 根因：行高 = 框高 ÷ 行数，多行块的行数被 ML Kit 低报（上块 109px 报 1 行
  → 行高 109 vs 69，比例 0.63 < 0.65 字号闸）。两块左右边缘几乎重合
  （Δleft=3 / Δright=5 / 宽 349 vs 351），是同一段的上下行。

### 二、实现

- `OcrBlockMergeRules.shouldMerge` 字号闸加「同列堆叠」例外，两条件同时满足才跳过：
  1. 沿行方向两端边缘偏差 ≤ 平均行内宽度 8%；
  2. 行方向间隙 ≤ 较小行高的 40%（真机 3px vs 69px；「标题 + 正文」形态的段间距
     ≥ 0.5×行高不会误入 —— 现有 `fontScaleMismatchIsRejected` 测试（同宽同列、
     比值 0.5、间隙 10px=0.5×行高）钉住该形态，仍被拒）。
- 测试：`OcrBlockMergeRulesTest` +2 —— 真机案例回归（同列堆叠 → PARAGRAPH 合并）
  与对照（不同列堆叠仍 FONT_SCALE 拒绝）；既有全部用例不受影响。
- 构建 + `install -r` + 重启模拟器 app。

### 三、验证

- 同页重截：4 行气泡应合并为一段翻译渲染（单一字号）。
- 注意：该气泡的旧译文还在句子缓存（分两段的原文各自一条）——合并后的原文是
  一条新句，会自动重翻，无需清缓存；但旧的两条缓存会留在句子历史里（可手动作废）。

## 91. 用户 2026-11-19 第六轮：居中文本被全角句号推向一侧 —— halt 标点挤压

### 一、定位（用户截图 + 用户点破）

- 「看来得让 / 你来干活了。」在白泡里偏左。用户点破根因：**全角句号的字身格是
  一整个字宽，但字形只占格子左下角** —— 居中排版按整格计算，视觉上文字被推向
  左边（行尾句号格 ≈ 0.75em 的右侧空白）。

### 二、实现

- 三条渲染链路对**居中**文本统一启用 `halt`（半宽标点变体，CJK 标点挤压的
  标准做法；Source Han Sans / Noto Sans CJK 均支持，不支持则静默回退整宽）：
  - DOM：`mt-overlay-renderer.js` 设 textAlign=center 时同步
    `fontFeatureSettings='"halt" 1'`；
  - TextView 覆盖层：`OverlayController` StrokeTextView（横排居中）设
    `fontFeatureSettings`；竖排不适用（另一套 vert 特性，不在本口径）；
  - PNG 绘制：`WebtoonImageTranslator.drawText` 的 paint 按对齐设置
    （拟合后设置：halt 使标点变窄，绘制只会比拟合更窄，方向安全）。
- 常量 `HALT_FONT_FEATURE` 放 core-overlay 顶层（三链路共用）。
- 测试全绿（Kotlin + JS 246/246）；构建 + `install -r` + 重启模拟器 app。

### 三、验证

- 同页重截：居中气泡行尾的句号/逗号不再把文字推偏（标点占半宽）；
  左/右对齐与竖排行为不变。

## 90. 用户 2026-11-19 第五轮：「就」孤行真因 = 重排行超宽被二次软换行；渐变字身取彩色均值

### 一、定位（用户截图 + 13:21 日志）

- 日志 `MTBREAK rebalance ... text=别说搏斗的痕迹，就⏎连逃跑的痕迹都⏎没有。`——
  重排结果是 3 行（无孤字），但截图是 4 行、「就」单占一行：**重排后的首行（9 字）
  在真实 DOM 里超宽 1 字被浏览器软换行**。根因 = canvas `measureText` 与 DOM 排版
  存在 1 字级误差（回退字体/字形成形差异）。用户判断「第一行位置不够」正确。
- 颜色日志 `sampled_colors ... (top=#120266x41,#120262x30,#16026Ex29)`：紫字墨迹
  1565 个采样里众数桶只有 41 票——彩色像素分散在几十个桶（渐变/光晕字身特征），
  众数只能采到渐变最暗端 → 深紫近黑。

### 二、实现

- `mt-overlay-renderer.js` `rebalanceTextNode`：**渲染后校验** —— 设进 DOM 后用
  `scrollHeight / lineHeight` 量实际渲染行数，超过目标行数就按 88% 内容宽收缩
  重排一次，仍超则回滚贪心排版（防测量误差，DOM 链路特有；Kotlin 链路
  StaticLayout/Paint 测宽与渲染同引擎无需校验）。日志带 applied width。
- `BubbleColorExtractor.sampleInkColor`：累计彩色像素（色度 ≥ 40 且离背景够远）
  的均值；`pickInkColor`（纯函数）决策 —— 彩色像素 ≥ 24 且众数桶占墨迹 < 8%
  （= 颜色分散，渐变/光晕）时用彩色均值，否则维持众数。黑字白泡不受影响。
- 测试：`BubbleColorRulesTest` +3（发散均值获胜/平坦填充维持众数/稀疏彩色不启用），
  Kotlin 全绿；JS 验收 246/246；构建 + `install -r` + 重启模拟器 app。

### 三、验证

- 同页重截：「就」不应再孤行（若首选宽放不下会自动收缩重排或回滚，不再出现
  测量误差导致的孤字）；紫字应呈中亮紫色（渐变均值）+ 白描边。
- 若颜色仍偏暗：看 `sampled_colors` 的 `top=` 候选与文字色，继续调
  `GRADIENT_DISPERSION_RATIO` / `GRADIENT_MIN_PIXELS`。

## 89. 用户 2026-11-19 第四轮：确认重装生效 + 清句子缓存 + 墨色候选诊断

### 一、定位（用户反馈「还是原样，要不要作废历史」）

- 重装确认生效：`lastUpdateTime=13:07:17`，APK 内 mt-overlay-renderer.js 含新守卫；
  13:09 用户重测日志 `MTBREAK rebalance ... text=别说搏斗的痕迹，连⏎逃跑的痕迹都没⏎有。`
  —— 「连」已不再孤行（4 行→3 行；末行短是**模仿原文「없다.」短行形状**的既定行为）。
- 「翻译内容还是旧的」= 句子缓存命中（`mt_sentence_translation.json`），不会重翻。
- 颜色：13:09 该页采到 `#120266/#FEFEFE`（深紫 + 亮紫光晕被当背景）——
  比黑好但比原文字身暗，需要候选桶数据裁决该取多亮。

### 二、实现

- 备份后清句子缓存：手工备份（本机 /tmp + 设备 `mt_sentence_translation.json.bak-20261119`）
  → `am force-stop` → 删 `files/mt_sentence_translation.json` → 重启 app。
  同页重截将重新走 DeepSeek（含跨气泡 cont / 跨页 prev 合并）。
- `BubbleColorExtractor`：`BubbleColors.inkTopCandidates`（墨色像素数 Top3 候选桶，
  纯 JVM 可测）；`sampled_colors` 日志追加 `(top=#色x数,...)`。
- 备注脚本 `backup_device_data.bat` 在该模拟器上报「not debuggable」失败（run-as 实际可用），
  本轮改手工备份单文件；脚本问题待查（P3）。

### 三、验证

- 用户重截同一页：应看到**重新翻译**的文本（不是旧缓存）；断行无孤字；
  紫色字颜色以 `sampled_colors ... (top=...)` 为裁决依据再调。

## 88. 用户 2026-11-19 第三轮：断行「连」孤行 + 紫色发光字被渲染成黑色 —— 渲染守卫两枚

### 一、定位（用户截图，云端引擎下的渲染问题）

- **断行**：旁白发光字被 OCR 多切出窄条行框，`lineWidthRatios` 把它当译文行宽比例；
  DP 代价是像素平方级，目标行宽差 1 字即上万开销，固定罚项压不住 → 译文
  「别说搏斗的痕迹，连逃跑的痕迹都没有。」的「连」被单独挤成一行、「有。」孤行。
- **颜色**：外圈采样把「亮紫光晕」当背景，字行间露出的深色画面像素成了墨色主导桶
  （渐变紫色分散在多个量化桶、单桶计数小，众数竞争输给平坦的深色），紫字渲染成黑字。
- 另确认 12:46-48 的烂翻译是浏览器界面里引擎开关还在 ML Kit；12:54 起日志确认
  走 `api.deepseek.com`（译文质量正常），用户配置无误。

### 二、实现

- `BalancedLineBreaker`（Kotlin）：新增 `hasFeasibleTargets` 守卫 —— 任一行目标宽度
  < 1.5×平均单元宽时整组比例放弃，退回贪心 + 末行孤字修正（合理的短末行如
  「없다.」不受影响，existing 测试 [1, 0.35] 仍走 DP）。
- `mt-overlay-renderer.js`：`hasFeasibleLineTargets` 同权重镜像（DOM 渲染链路）。
- `BubbleColorExtractor`：新增 `resolveColouredInkSuspicion` 守卫（与白描边守卫同构）
  —— 主导墨色桶中性（色度 < 40）而存在「彩色（色度 ≥ 40）+ 离背景 ≥ 60 + 计数
  ≥ max(64, 总墨量 4%, 主导桶 12%)」的桶时，按「像素数 × 色度」让位给彩色桶；
  渐变彩色分散在多桶，故门槛放宽到主导桶的 12%。`bucketColor` 改手工位打包
  （等价 Color.rgb），规则可在 JVM 单测直接跑。
- 测试：`BalancedLineBreakerTest` +4（细条比例拒绝/合理短行保留/无孤字行/形状仍生效）、
  `BubbleColorRulesTest` +3（紫字让位/黑字不劫走/主导已彩色不干预）、
  JS 验收测试 +1（细条比例 3 行无单字行），JS 全套 246/246 通过。
- 构建 + `install -r` 安装模拟器并启动（第 2 节新规）。

### 三、验证

- 同一页复测：「连」不再孤行（断行自然参差）；紫色发光字译文应带紫色 + 白描边。
- 若颜色仍偶发不对：`adb logcat -s VisionClient:V TranslationPerf:V` 抓
  `sampled_colors` 反馈，调 `COLOURED_GUARD_*` 三个阈值。

## 87. 用户 2026-11-19 第二轮：跨页连句合并（prev 字段）—— 上一页末尾残句带进下一页整句翻

### 一、定位（用户确认上一轮案例本身就是跨页的）

- 一句话拆在两次截图/两页：上一页末气泡「태양의 신전에서도, 언론에서도」+
  下一页首气泡「이 사제의 실종 경우를 모른다니.」。上一轮的 cont 标记是按单页算的：
  末行恒不标（页内没有下一行），下一页首行也没有「承接上一页」的标记，
  跨页断句仍各自独立翻成残片。

### 二、实现

- 新增 `app/CrossPageTailStore.kt`（纯内存）：按「来源类型 + 站点标签」隔离保存
  上一页末尾的 cont 片段（raw 进缓存 key、normalized 进提示词），带 3 分钟新鲜期
  （超时=用户已离开阅读流，丢弃防串作品），peek/consume 分离、用后即焚。
- `PageTranslationResolver.resolveTranslations`：
  - 翻译前：云端引擎 + 本页第一个气泡未命中缓存时，peek 尾巴（尾巴归一化文本与
    首句相同=连续截图重叠，跳过）→ consume 并作为 `prevLine=(0, 尾巴)` 传入；
  - 翻译后：模型返回的 `prev_t`（上一页半句的更好拆分译文）回写句子缓存
    （key=上一页原文 raw，指纹同口径）——翻回上一页重截时命中的就是连贯前半段；
  - 所有出口（全缓存/成功/失败）调用 `updateCrossPageTail`：末句按
    `CrossBubbleContinuation.isSentenceIncomplete` 单独判（页内 flags 对末行恒 false，
    不能复用）→ 未完结存尾巴、完结清尾巴。
- `OpenAiVisionClient.translateTexts`：新增 `prevLine` 参数，随拆批/去图/单句重试
  正确切分；命中下标的输入对象带 `"prev"` 字段；提示词新增规则：prev+text 当一句
  翻、`t` 只回本行部分（prev 原文不得出现在 t）、可选 `prev_t` 返回上一页半句；
  解析侧 `ParsedTranslations.prevByIndex` 收集 prev_t（带序号/无序号单句两种形态），
  主译文同一套清理（去未配对符号、拒答丢弃）后经 `TextTranslationOutcome.prevTranslation` 带出。
- 测试：`CrossPageTailStoreTest`（4 例：隔离/过期/焚毁/大小写）、
  `TranslatePromptTest` +3（prev 提示词注入/不注入、输入 JSON prev 字段）、
  `OpenAiVisionClientTest` +2（prev_t 带序号/单句无序号解析）。
- 构建 + `install -r` 安装模拟器并启动（本轮起按 AGENTS.md 第 2 节新规执行）。

### 三、验证

- 真机复测：连续两屏出现跨页断句时，下一页首气泡的译文应是自然承接的「后半句」
  （不再凭空补主语）；翻回上一页重截同一屏，末气泡应显示整句拆分后的前半段
  （不再有句中句号）。
- 日志：`TranslationTimer` 里 `cross_page_prev`（附加了 prev）、
  `cross_page_prev_store`（回写了上一页缓存）；都没有说明尾巴没存上/被过期丢弃。

## 86. 用户 2026-11-19：跨气泡连句合并翻译（cont 标记）—— 整句理解、按气泡拆回

### 一、定位（用户报告截图，DeepSeek 云端引擎）

- 韩文页一句话被排版拆进两个气泡：「태양의 신전에서도, 언론에서도」+
  「이 사제의 실종 경우를 모른다니.」。按气泡逐条独立翻译时前半句没有谓语、
  后半句没有主语，模型只能硬翻：前半句被补上句号（「…寺庙里。在新闻界」）、
  后半句补了凭空主语（「我不知道这个牧师的消失。」），另有 실종→消失、
  신전→寺庙 等词不达意。

### 二、实现

- 新增 `core-translate/CrossBubbleContinuation.kt`：按句末形态给每行原文打
  cont 标记（话没说完、连着下一行）——行尾续接标点（逗号/顿号/破折号）直接命中；
  韩语连接语尾（도/고/며/서/면/지만/니까/는데…）、日语接续助词（で/て/から/のに…）、
  英语介词/连词按行尾词命中。句末标点（。.!？?…）视为完整句不标；刻意不收
  가/이/는/은/를/을（口语常省略谓语收尾，误标多）；末行永不标。
- `OpenAiVisionClient`：`translateTexts` 增加 `continuationFlags` 参数，
  随拆批/去图重试/单句重试一起切分；输入 JSON 对命中的行写 `"cont": true`；
  提示词注入连句规则：cont 行组与后续行合起来**当一句话翻**，再按气泡把译文
  拆回各条（输出契约不变：仍是一行一条、i 不变）；cont 行不许补句末标点。
  上下文块旧的「do not merge or split input lines」同步放宽为按 cont 例外。
- `PageTranslationResolver`：缓存查询按整页顺序算 cont 标记，记录未命中句的
  页内下标（缓存命中句不参与本批，但它们仍在整页上下文里，模型能看到后续行）；
  云端分支把标记传给 `translateTexts`。ML Kit / 百度分支不消费（逐条硬翻，无提示词）。
- 渲染端零改动：每个气泡仍贴自己的片段，`BalancedLineBreaker` 照常折行。
- 测试：`CrossBubbleContinuationTest`（7 例，含真机案例回归）+
  `TranslatePromptTest` 新增 4 例（连句指令注入/不注入、输入 JSON cont 字段），
  `:core-translate:testDebugUnitTest` 336 例全绿。

### 三、验证

- 真机（DeepSeek）复测同一页：两个气泡应显示「…神殿里、新闻界里」+「也不知道
  这位神父失踪的事」这类连贯拆分，前半句不再带句号、后半句不再凭空出现「我」。
- 注意：这两句的旧译文已进句子缓存，同页重截会直接命中旧译文；
  需先在句子历史删掉对应条目（或换新页验证）。

## 85. 用户 2026-11-12 深夜第二轮：漏检句子定位（miss.log）—— 空区域补扫

### 一、定位（真机日志 miss.log，ridibooks 内嵌浏览器链路）

- 用户确认漏检句 `가끔은 아주 위험한 놈들도 나타나곤 했다.` **Paddle 能识别、
  ML Kit 识别不到**；翻译历史无记录（没进管线）。
- 日志证据：大量页面 `bubble_region_stats detected=2/3/4 blocks=0/1` ——
  区域检测器找到了气泡，ML Kit 整页读不出或只读 1 块；
  `ocr_vision_fallback` 全程未触发（多模态档案不可用 + 读出 1 个好气泡时
  整页闸门也不报警）→ 漏检气泡无人兜底。

### 二、实现

- 新增 `app/RegionGapRescanner.kt`：
  - `selectGapRegions`（纯几何）：`BUBBLE` 区域与所有文字块的相交面积比
    < 0.08 即为缺口（面积下限 48×48，每页 ≤4 个）；
  - `rescan`：缺口区域裁剪（外扩 0.35×短边，夹 [8,96]px）→ **备用本地引擎**
    （ML Kit ↔ Paddle 互为备份）补检 → 全套几何（外框/逐行框/元素/多边形）
    平移回全图坐标 → 与现有块重叠 ≥50% 丢弃 → 并回；
  - `augmentBlocks`：两条链路共用入口（其他 OCR 引擎无本地备份，不补）。
- 接入：`WebtoonImageTranslator.detectBubbles` 与
  `TranslateOrchestrator.detectBubblesBubbleFirst`，在区域/文字块并行检测之后、
  planner.route 之前补扫并回；`bubble_region_stats` 补上 `blocks=` 数。
- 日志：TAG `RegionRescan`，`region_gap_rescan regions=N blocks=M gaps=K added=J`
  / `gap_rescan_dup` / `gap_rescan_fail`。

### 三、验证

- `:app:testDebugUnitTest` **429 条**通过（新增 `RegionGapRescannerTest` 7 条：
  缺口选择/整页空/覆盖阈值/小区域/数量上限/平移全几何/判重）；
  `:app:assembleDebug` 通过；真机安装（备份 `…224227.tar`，启动正常）。
- 真机复测：重翻 ridibooks 那几页，漏检句应出译文；logcat 过滤
  `RegionRescan` 看 `gaps/added`。

### 四、边界

- 只对 `BUBBLE` 类型区域补扫（OUTSIDE 区域框不可靠）；百度 OCR 等无本地
  备份引擎不补；补扫失败静默保持原结果。
- 补扫每区域一次裁剪识别（~100-300ms），每页 ≤4 个缺口。

### 五、撤回（2026-11-12 深夜第三轮，用户裁定）

- **整体撤回**：用户实测**明显变慢且无收益**。根因复盘：
  - 日志里 `regions=2/3/4 blocks=0` 的页面多为**本来就没有文字的纯画面页**
    （区域检测器把装饰区域误判成气泡），ML Kit 读不出是正确的 —— 补扫在
    这些页上白白跑 Paddle（每缺口一次检测模型推理），拖慢整本书的翻译；
  - 真正的问题页只有个别气泡（`detected=2 blocks=1`）漏检，补扫也未对其
    产生收益。
- 已删除 `RegionGapRescanner.kt` / 测试 / 两处接入，恢复原链路；
  `bubble_region_stats` 的 `blocks=` 计数保留（排障有价值）。
- 后续方向（待用户确认后再做）：该书整体切 **Paddle 引擎**（首页 → OCR 服务）
    是最对症的即时解法；如确需双引擎互补，应改为「仅用户主动重翻同一页时
    对单个缺口做一次局部补扫」，避免纯画面页的全局开销。

## 84. 用户 2026-11-12 晚：四连报 —— ①有的没翻译 ②居中误判左右对齐 ③省略号没翻 ④截页拆两句

### 一、问题与根因

1. **有的没翻译**：上一轮新增的拒答检测模式 `(抱歉|对不起)…(无法|不能)` 太宽，
   「抱歉，我无法接受」这类**正常台词**被误判成拒答 → 回原文 → 用户看到「没翻译」。
2. **居中被判成左右对齐**：`TextAlignment.infer` 的左/右对齐判据是「本侧边缘齐 +
   （对侧散 **或** 行宽差 > 0.75×行高）」——两侧边缘都在容差内的居中/满宽文本
   （OCR 行框略松时很常见）仅凭行宽差就被拖成左/右对齐。
3. **省略号没翻**：`…/.../···` 判「语言中立」后**原样显示**，韩文形态留在画面上。
4. **截页拆两句**：多行气泡跨缝时上半块在本图内（不贴缝）、下半块整块在条带里
   （`dropped_tail` 还给下一张图），配对合并被高度上限（条带+1行）拒绝 →
   一句台词在两张图上各翻半句。

### 二、实现

1. `TranslationCleanup`：拒答模式收紧 —— 中文必须带「翻译/处理/提供/协助」等
   **元词**才判拒答（对齐英文已有的 translat/assist 口径）。
2. `TextAlignment.infer`：判左/右对齐必须**对侧边缘确实不齐**（`> edgeTolerance`）；
   两侧都齐时保守判居中（居中被拉到一侧的视觉代价 > 左排版译文居中）。
3. `NonTranslatableText.normalizedDisplay`：省略号形态（…/.../···/‥/⋯）归一成
   中文省略号「……」；`PageTranslationResolver` 不可翻分支接线。
4. `SeamBubbleMerger.pairScore`：上下两块 **regionId 相同**（区域检测器认定同一
   气泡，OCR 拆成两框）时高度上限放大一倍 —— 有容器证据才放宽，「整幅场景框
   误配」事故（2026-10-03 收紧的历史）不会复发；同容器同时豁免句末标点拒绝。

### 三、验证

- `:app:testDebugUnitTest` + `:core-translate:testDebugUnitTest` **749 条**全绿
  （新增：拒答道歉台词反例 1 条、对齐两侧齐居中 2 条、省略号归一 2 条、
  同容器跨缝合并 1 条）；`:app:assembleDebug` 通过。
- 真机安装（先备份 `…20261112-222317.tar`，`install -r`，启动正常 pid=7005）。
- 复测清单见 `HumanTODO.md` 2026-11-12（第三十四轮）。

### 四、边界

- 问题 ①的其余可能原因（edge_defer 延后 / 云端部分失败 / 「读不出就别动」）
  有各自提示或日志，若误判修复后仍见「没翻」，需按日志定位。
- 问题 ④只放宽了「同容器」场景；无容器证据的多行跨缝块仍按原上限
  （防误合并历史事故），若真机仍见拆句，发 `slice_classify`/`seam_verdict` 日志。

### 五、修订（2026-11-12 深夜，用户复测反馈）

- **撤回省略号归一**：用户澄清问题是「句中省略号在译文里偶尔丢失」（模型行为，
  时有时无），不是「单独省略号气泡没翻」；归一改动改错了对象，已整体撤回
  （`NonTranslatableText.normalizedDisplay` / resolver 接线 / 两个测试全部删除，
  恢复原样展示口径）。句中省略号丢失暂不处理。
- **问题 ①补充证据**：用户给出具体句子
  `가끔은 아주 위험한 놈들도 나타나곤 했다.`（应为「偶尔也会出现极其危险的家伙。」），
  **翻译历史里完全没有这条** → 句子根本没进翻译管线，不是拒答/翻译失败。
  候选路径：OCR 漏读；浏览器链路接缝归属丢弃（dropped_tail 依赖「下一张必然
  完整看到」，若下一张 neighbour 配对失败 topH=0 则两边都没人翻）；悬浮球链路
  edge_defer / erase_skip。待用户复现日志定位（见 HumanTODO 第三十五轮）。

## 83. 用户 2026-11-12：译文/盖板「移位」，疑似截页（条带）问题

### 一、问题

- 用户反馈「会有移位……好像是截页的移位」。现象细节待复现采集（见
  `HumanTODO.md` 2026-11-12 第三十三轮），本轮先做代码层排查 + 修确定性 bug + 补日志。

### 二、排查结论（代码层）

- 悬浮球截图链路：`runOnce` 每帧先 `clearTranslationLayer()` 再画，`edge_defer`
  延后的气泡不会残留旧译文 —— 排除「延后不清层」假设。
- 浏览器条带链路发现**确定性 bug**：`prevBottomStrip`（上一张图的底部条带）复用为
  本图 topStrip 时不检查宽度 —— `buildStitched` 按原尺寸画条带、`topH = 条带高度`，
  两图宽度不同（广告页/异宽章节）时条带高度不对应本图比例，`-topH` 换算
  （盖板/贴片/接缝带）整体平移 = 「截页移位」。
- 其余候选（snap 位移抖动、配对状态变化导致 topH 有→无、blob 轮换重翻）需要
  真机日志区分，本轮补齐日志等待复现数据。

### 三、实现

- **修复**：新增 `app/StripReusePolicy.kt`（纯函数）+ `EmbeddedBrowserScreen`
  复用分支：宽度不同时等比重缩放到本图宽度再拼（日志 `strip_reuse_rescale`）；
  `prevBottomStrip` 落局部 val（修复闭包捕获 var 的 smart cast 编译错）。
- **日志**（TAG `EmbeddedBrowser` / `TranslationPerf`）：
  - `strip_snap side=top|bottom req=H snapped=S shift=±px img=WxH`（snap 位移非零才打，
    直接回答「这刀挪了多少、往哪边挪」）；
  - `strip_reuse_rescale prev=WxH cur_w=W scaled=WxH`（宽度错配触发时）；
  - `WebtoonImageTranslator` 的 `start` 打点补 `stitched=WxH`（topH/botH 与实际
    拼接画布是否一致的直接证据）。

### 四、验证

- `:app:testDebugUnitTest` **421 条**通过（新增 `StripReusePolicyTest` 6 条：
  等宽不复用/异宽重缩放/非法尺寸守卫/等比口径与 cropStrip 一致）；
  `:app:assembleDebug` 通过。
- 真机复现采集：见 `HumanTODO.md` 2026-11-12（第三十三轮）。

### 五、边界

- 移位的其它候选根因（snap 抖动 / 配对状态变化 / blob 轮换重翻）尚未闭环，
  等用户复现日志（`strip_snap`、`strip_reuse_rescale`、`start stitched`、
  `band_prep`、`content_reuse`）后下一轮定位。

## 82. 用户 2026-11-12：提高翻译质量（参考 manga-image-translator / BallonsTranslator）

### 一、背景与参考

- 用户问「怎么提高翻译质量，有什么参考」。核实 GitHub 参考项目后按性价比排了
  落地顺序（对话中用户批准）：
  - [manga-image-translator](https://github.com/zyddnys/manga-image-translator) 的
    `chatgpt_2stage`（视觉 OCR 纠错 + 带图翻译 + 拒答检测/未配对括号清理）；
  - [BallonsTranslator](https://github.com/dmMaze/BallonsTranslator) 的
    「+翻译历史」跨页上下文（token 预算、术语表「仅匹配」、备注列）。
- 本轮做四件事：跨页上下文、带图翻译、术语备注、译文加固；
  **明确不做**（后续轮次）：页面摘要+记忆、Stage-1 视觉 OCR 纠错全量重构、两遍翻译。

### 二、实现

- **跨页上下文**（参考「+翻译历史」）：
  - `core-store/TranslationPageRepository`：`TranslationPageInfo.contextLines`
    （`原文 => 译文`，阅读序；单行 ≤160 字符、每页 ≤60 行）；
    `record(..., contextLines)`，同 run 多批追加去重、重跑覆盖、失败传空保留旧值；
    `recentHistoryLines()`：同语言对 + 排除当前页 + 优先同 label（站点）/退回同 kind，
    字符预算 2400、最多 4 页，**返回时间正序**（故事顺序）。
  - `core-translate/OpenAiVisionClient.buildHistoryContextBlock`：`[H1]..[Hn]` 标号
    （与 C 标号、输入序号都不同形，防错位）；指令「只用于人名/代词/语气连贯，
    不翻译不照抄」。
  - `app/PageTranslationResolver`：页面历史记录时机从缓存查询后挪到**各出口**
    （全缓存/成功/失败），成功路径带最终译文组装台词行；翻译前查
    `recentHistoryLines` 注入（仅云端引擎 + 开关开），timer 打点 `history_context`。
  - 设置：独立 pref `translation_history_context_enabled` **默认开**
    （只影响缓存未命中的新句）；首页新增「翻译质量」区块（`HomeScreen`）。
  - **刻意不升句子缓存语义版本**：命中句子沿用既定译文是设计行为。
- **带图翻译**（参考 `chatgpt_2stage` 的 `stage2_send_image`）：
  - `translateTexts(..., pageImageDataUrl)`：user content 变 `[text, image_url]`
    数组；提示词加「图已附带，用于理解说话人性别/场景/拟声词；输出契约不变」。
  - 失败兜底：带图请求失败/解析失败 → 去图重发一次（日志 `translate_image_fallback`），
    本轮后续请求（拆批/单句重试）全部纯文本。
  - `PageTranslationResolver` 复用 `thumbnailSource`+裁剪参数（描述的就是「当前页」）
    编码（`ServiceLocator.encodeBitmapForVision` 参数化：翻译用 1MP/JPEG75，
    OCR 仍 4MP/JPEG80）；网页文字链路无图。
  - 设置：`translation_vision_context_enabled` **默认关**（需翻译模型支持视觉）。
- **术语备注**：
  - `GlossaryEntry.note`（JSON `note` 键，旧数据默认空）；`add(…, note)`、
    `update(…, note=null 保留)`；重命名（remove+add）保留备注。
  - 提示词：`core-translate/GlossaryTerm(source, target, note)`（模块依赖方向不能
    直接用 store 的 Entry）；`buildGlossaryLine` 渲染 `source=target (note)`，
    有备注时补「备注可能含性别/称谓指引，要遵守」。`TermRepair`/指纹仍用 pair
    （备注是建议性：改备注不作废句子缓存）。
  - 导入：JSON `note/info/remark/备注/说明` 键；CSV/Markdown 第三列 = 备注
    （第四列起忽略）；重复导入旧条目备注优先。导出：JSON 带 `note`；
    CSV 有备注才出第三列。复制/合并术语表保留备注。
  - UI：「添加术语」弹窗加「备注（可选）」输入（supportingText 给示例）；
    条目行下方小字显示 `备注：…`（编辑态不显示）。
- **译文加固**（参考 `chatgpt_2stage`）：
  - `core-translate/TranslationCleanup`（纯函数）：
    ①`stripUnpairedSymbols`：左右计数不等的括号/引号（CJK+ASCII）才删，
      奇数个 ASCII `"` 才删；②`looksLikeRefusal`：中英日拒答话术（≤120 字符，
      模式刻意保守）。
  - 接入 `translateTexts`：拒答句进「未生效」判定（单句重试），
    重试后仍拒答 → 回原文并计失败（不再把「我无法翻译」贴上屏幕）；
    最终译文过 `stripUnpairedSymbols`（日志 `translate_cleanup` / `translate_refusal`）。

### 三、验证

- 单测全绿：`:core-store`（`TranslationPageRepositoryTest` +9：合并/追加去重/预算/
  站点隔离/时间正序/单页超预算截断/JSON 往返含旧数据兼容；`Glossary*`/`ActiveMergeTest`
  适配 GlossaryEntry + note 用例）；`:core-translate`（`TranslatePromptTest` +7：
  H 标号块/顺序/截断/带图提示行/请求体形状；`GlossaryPromptTest` 重写 +4 备注用例；
  `TranslationCleanupTest` 10 条）；`:app:testDebugUnitTest`；`:app:assembleDebug` 通过。
- 真机人工复测清单见 `HumanTODO.md` 2026-11-12（第三十二轮）。

### 四、边界

- 跨页上下文只对云端引擎生效；旧页面记录没有 `contextLines`，功能对新翻译的页面
  逐步生效（不迁移）；按 label（站点 host）隔离，label 为空退回同来源类型。
- 带图翻译要求翻译模型本身多模态；被拒自动降级纯文本（多一次请求，日志可查）。
- 术语备注的**行内编辑**入口本轮未做（改备注需删除重加或重新导入）；
  添加/导入/合并/复制均支持。
- 拒答检测刻意保守：宁可漏判（当普通译文），不可误伤正常译文。

## 81. 用户 2026-11-11 第二轮：接缝覆盖层几何复用 + 竖列误读合并

### 一、问题

- **接缝覆盖层（内嵌浏览器）**：跨缝句子被放到下一页、翻回去才回到中间；旧盖板不清。
- **竖列误读（截图/浏览器）**：对齐夹具左对齐组被 ML Kit 读成竖列
  （`첫두셋 / 번번 / 짜째줄줄`），右对齐/居中组正常；`merge.log` 里
  `mlkit_det_tiled blocks=8`，左组只有 3 个竖条块（如 `151,524,74x280`）。

### 二、实现

- **接缝**（`mt-overlay-renderer.js`）：
  - `applySeamScene` 的 `signature` 加入 `band_left/top/width/height`、`top_h_px`、
    `source_width/height`：几何一变强制重建（以前只比 `cleaned_url + bubbles`，
    带高变了也复用旧节点 → 文字/盖板停在旧带位置）；
  - 重建前 `restoreSeamHalves(seamKey)`：旧的两半先贴回，新场景随后由宿主
    `MtOverlay.suppressBubble` 重新抑制，避免旧盖板残留。
- **竖列误读**：
  - 新增 `core-translate/OcrColumnMisreadDetector`：≥2 个「高 ≥ 1.2×宽、≤8 个字、
    无空格」的竖排列块 + 纵向有重叠 + 同页至少一个明显横排块。
  - `EngineSelectingTextDetector`：ML Kit 命中时用 **Paddle 重读一次**，
    只有 `OcrQualityGate.visionBeatsLocal`（目标脚本字符更多）才替换。
    日志 `ocr_column_misread` / `ocr_column_fallback ok=...`。

### 三、验证

- `OcrColumnMisreadDetectorTest` **5/5**；`core-translate` 全量单测通过；
- `node app/src/test/js/mt-overlay-acceptance.test.js` **245/245**；
- 真机 `install -r`（先 `backup_device_data.bat`）后 app 正常启动。

### 四、待真机确认

- 见 `HumanTODO.md` 2026-11-11（第三十一轮）。

## 80. 用户 2026-11-11：截图翻译「文字区域」偏大 / 左偏（方案 1+3+4）

### 一、问题

- 用户：实时截图翻译「盖板没问题，有问题的是文字的区域」，左对齐语句尤其像左偏；
- 设备记录（Lezhin，`sourceLanguage=en`）：OCR 只认出 `HLHL / www.lezhin.com / 27`，
  区域框 `x=0, w=99.9%, h=24.7%`、内容框只有 `cx=65.6%, cw=8.6%`；
  （语言问题已由用户把源语言改成韩文解决，本轮只修文字区域。）
- 根因：文字框和盖板框不是同一个框 —— 盖板/擦字用 `BubbleGeometry.contentRect`
  （原始内容框），文字还要过 `WritableAreaRefiner`：最小尺寸会按**中心**回撑到
  58%/54%，左边界跟着移；字号又按整个内容框高算，多行气泡里的一行短译文被放大成
  N 行字高。

### 二、实现（按用户「1、3、4，2 先不做」）

- `TranslateOrchestrator.prepareVisuals`：文字框直接复用盖板的**原始内容框**，
  不再走 `WritableAreaRefiner`。方案 2（精修按对齐方向锚定回撑）暂不做。
  日志 `content_rect bubble=… align=… lines=… raw=… render=…`。
- `OverlayController`：字号基线改成**原文单行字高** =
  内容框高 ÷ `max(sourceLineCount, 换行数 + 1)`；竖排仍按框高（本轮不动）。
  日志 `text_font bubble=… lines=… lineH=… sp=…`。
- 浏览器链路不动（仍用精修，用户本轮只反馈截图链路）。
- **右对齐修复（同日，真机复现后定位）**：实底气泡的译文由 `drawPatchText` 画在擦字层上。
  它用**整框宽度**构建 StaticLayout（对齐由布局自己做），但绘制原点用的是
  `computeHorizontalTextRect().left`（右对齐时 = `rect.right - 文字宽`）——
  行先右对齐到整框宽，再整体右移 `(框宽 − 文字宽)`，右边缘被推到
  `rect.right + (框宽 − 文字宽)`，短句直接飞出气泡/屏幕（夹具右组实测文字到 x>1224，
  左对齐/居中不受影响）。改为 `drawX = spec.rect.left + 1dp`，对齐交给 StaticLayout。
- 夹具修正：`.verify/web/align.png` 右组原来右边缘 `712/743/752`（差 40px）、居中组中心
  `378/438/360`（差 78px）—— 夹具本身没对齐，译文右对齐到内容框时看起来就偏。
  `make_align_page.ps1` 改成按 `MeasureString` 实测宽度定位（右组固定右边缘 790、居中组固定
  中心 450）；重新生成后实测右边缘 `787/785/783`、中心 `450.5/449.5/452`。
  `TextAlignmentTest` 增加两条夹具实测行框用例。

### 三、验证

- `:app:testDebugUnitTest` / `:core-overlay:testDebugUnitTest` 全绿；
- 真机 `install -r`（先 `backup_device_data.bat`）后 app 正常启动、无崩溃。

### 四、待真机确认

- 见 `HumanTODO.md` 2026-11-11（第三十轮）：左对齐起点、单行短译文字号、盖板不变。

## 79. 用户 2026-11-11：韩文单字被拆成「我」/ 读序乱 / 排版太均匀 / 实时截页

### 一、问题（用户原话）

1. 「我的韩文单出来了」：Ridi 韩漫（ML Kit）第二行「내 | 일만 더 늘겠지.」被拆成两块，
   「내」单独译成「我」贴在气泡中间；
2. 「其他的分片合并也有问题，这里都乱序了」：原文被拼成「파고들어봐야, 더 늘겠지. 일만」；
3. 「排版太均匀，不好看」；
4. 实时截图（悬浮球）没有截页处理；内嵌浏览器条带是固定高度，切线可能切在气泡上。

### 二、根因

1. `MlKitDetachedClusterSplitter` 用 `0.45 × 较小元素边长` 做间距阈值，且「任一方向超限就断开」；
   单字「내」的边长只有二三十像素，正常词距就超限。拆出的块带 `splitGroupId`，
   `OcrBlockMergeRules` 拒绝再合并 → 只能单独翻译。
2. 分组/成员排序用 `(top, left)`：同一视觉行里矮字的 `top` 更小，会被排到更靠左的块前面
   （`더 늘겠지.` 排到 `일만` 前面）。
3. `BalancedLineBreaker` 的 DP 代价 `Σ(行宽 − 平均行宽)²` 在固定总宽下最优解就是等宽，
   调权重改变不了「均匀」。
4. 实时链路只有当前视野；内嵌浏览器条带内边界固定高度。

### 三、实现

- **问题 3（拆分/读序）**
  - 新增 `core-translate/ReadingOrder.kt`：视觉行分组（中心差 ≤ 0.5 × 较小行高）+ 行内 `left`；
    竖排按列右→左。`TranslateOrchestrator`、`BubbleFirstRegionPlanner`、`WebtoonImageTranslator`
    的分组与成员排序、文本拼接全部改用它；ML Kit 元素块内部也用视觉行重建文字/`lineBoxes`
    （不再信 `lineIndex`）。
  - 拆分阈值改成**行高**：同一视觉行只看横向间距（`0.8 × 行高`），不同行只看纵向间距。
    `앗/쪽`（间距 0.9 字高）仍然拆开；韩文词距（0.3~0.6 字高）不再拆。
  - `buildTranslateKey` 版本 `translate_v3` → `translate_v4`，旧缓存不再复用。
  - `mlkit_cluster_split` 日志补元素框/行号（排障时能直接量词距 vs 行高）。
- **问题 2（排版）**
  - `BalancedLineBreaker.breakLines` 新增 `lineWidthRatios`：有原文逐行宽度就按比例分配
    每行目标宽度（模仿原文「短-长-中」）；没有就**贪心填行 + 末行孤字修正**，
    贪心凑不出目标行数时退回等分 DP 兜底。
  - 三条渲染链路同权重：悬浮球 `OverlayController.rebalancedBubbleText`、整图 PNG
    `WebtoonImageTranslator.balancedDrawText`、DOM `breakBalancedLines/formatBalancedLines`；
    场景 JSON 新增 `source_line_widths`。
- **问题 1（截页）**
  - 新增 `app/StripEdgeSnapper.kt`：条带内边界在目标位置 ±96px 内找最近的空白行
    （相邻像素通道差 ≤ 24），`cropStrip` 用它修正高度（对齐 SmartStitch 的「不切过气泡」）。
  - 新增 `app/EdgeCutBubbleFilter.kt`：实时截图里内容框贴到上下边缘（0.5%）的气泡本帧
    不擦、不翻、不画（原文保留），Toast 提示「滚动后再点一次」；日志 `edge_defer`。

### 四、验证

- `:core-translate:testDebugUnitTest` 全绿（新增 `ReadingOrderTest` 5 条、
  `MlKitDetachedClusterSplitterTest` +2 条、`BalancedLineBreakerTest` +3 条）；
- `:app:testDebugUnitTest` **415 条全绿**（新增 `EdgeCutBubbleFilterTest` 4 条、
  `StripEdgeSnapperTest` 5 条）；
- `node app/src/test/js/mt-overlay-acceptance.test.js` **245/245**（新增 profile/greedy 2 条）；
- 真机 `install -r`（先 `backup_device_data.bat`）后 app 正常启动、无崩溃。

### 五、边界

- 实时截图选「延后」而不是跨帧拼接：底部那句在滚动前保持原文（用户已确认可接受）。
- 气泡内不拆（按区域判定）本轮没做：ML Kit 检测器拿不到气泡区域，要改接口。
- 内嵌浏览器只挪**条带内边界**，两张图之间真实的接缝仍由接缝逻辑处理。

## 78. 用户 2026-11-03：安全跑设备测试，避免测试卸载 app / 清本地数据

### 一、问题

- `:app:connectedDebugAndroidTest` 结束后 Gradle/AGP 会自动卸载主 app，
  `files/`、`shared_prefs/` 一起被清掉；
- 该卸载走 ddmlib，不经过 shell，`permission.bash` 的
  `"adb uninstall *": "deny"` / `"adb shell pm uninstall *": "deny"` 拦不住；
- 2026-11-03 排查拟声词问题时已实际踩到一次：app 被卸载，API 配置等本地数据丢失。

### 二、实现

- 新增 `scripts/backup_device_data.bat`：
  - `run-as` + `tar` 备份 `files / shared_prefs / databases / no_backup`
    到 `logs\device-backups\com.manga.translator.app-<时间>.tar`；
  - 不安装、不卸载；备份后用 `tar -tf` 校验可读。
- 新增 `scripts/restore_device_data.bat`：
  - 支持指定 tar 或默认选最新备份；
  - 恢复前 `force-stop`，push 到 `/data/local/tmp` 后 `run-as tar -xf`；
  - 默认二次确认，`--yes` 可跳过。
- 新增 `scripts/run_device_test_safe.bat`：
  - 构建 `app-debug.apk` + `app-debug-androidTest.apk`；
  - 先备份，再 `adb install -r` 主 app/测试包；
  - 直接 `adb shell am instrument` 跑测试，解析 `OK (...)` / `FAILURES!!!`；
  - **全程不卸载主 app**；测试包默认留下（只卸载 `com.manga.translator.app.test` 是安全的）。
- 根 `build.gradle.kts` 增加任务图闸门：
  - 任务图里出现 `connected*AndroidTest` 时直接抛 `GradleException`，在安装/卸载发生前终止；
  - 确需运行时必须显式传 `-PALLOW_CONNECTED_ANDROID_TEST=true`，并先跑
    `scripts\backup_device_data.bat`。
- `scripts/reinstall_debug.bat` 的 `FORCE_UNINSTALL=1` 增加第二道闸：
  - 先自动备份；还必须同时设置 `ALLOW_DATA_LOSS=1` 才允许卸载。

### 三、验证

- 真机 HUAWEI MAA-AN10 实测：
  - `backup_device_data.bat` 生成约 7MB tar，包含 `files / shared_prefs / databases / no_backup`；
  - `run_device_test_safe.bat --class com.manga.translator.app.MlKitConfidenceProbeTest --no-build`
    5 条测试通过，跑完主 app 仍在、`files/` 仍在；
  - `restore_device_data.bat <tar> --yes` 恢复成功，app 可正常拉起。
- 文档：`docs/LOCAL_DEBUG_GUIDE.md` 新增「安全跑设备仪器测试」一节。

### 四、边界

- 备份依赖 `run-as`，只对 debug build 有效；
- 备份不含外部存储 / `app_webview`；
- 恢复会覆盖同名文件，恢复前如需保留当前数据，先手动跑一次备份；
- 多设备时先设置 `ANDROID_SERIAL`。

## 77. 用户 2026-11-03：分散的拟声词被合并成一块，清理图遮住一大片

### 一、问题

- 真机翻译历史（Lezhin，pageHash `4bee1031d4…`）里，同一页的拟声词 `하앗` 与 `쪽`
  本来分散在画面两处，最终却合成一个 `하앗쪽` 气泡；
- 该气泡的内容框是两段的外接框：`x=18.1%, y=57.1%, w=34.8%, h=34.8%`，
  占页面高度约 35%，清理图/盖板跟着铺成一大片，画面很难看；
- 不是「多模态重读」造成的：该页 `mt_translation_pages.json` 记录 `ocrEngine=ml_kit`。

### 二、根因

- ML Kit 的 block / line 粒度不可靠：现场把 `앗` 和 `쪽` 放进了**同一个 block 的同一行**
  （`BLOCK 0 text=[앗 쪽]`），块级框是两段的外接框；
- 下游 `BubbleFirstRegionPlanner` 只拿块级框/行框，无法看到中间那段空白，
  于是当成一块文字做擦字与盖板；
- 现有 `BubblePlausibility` 的单行 35% 高度上限刚好卡在 34.8% 之下，没有拦住。

### 三、实现

- 新增 `core-translate/MlKitDetachedClusterSplitter`：
  - ML Kit 检测器把每个 `Text.Element` 的框和行号一起带出（`TextElement`）；
  - 对可疑 block（块高 > 元素中位高 × 1.35，或同行元素间隙过大）先做**墨迹收紧**
    （复用 `TextInkBounds`），再按元素间距聚类；
  - 同一行间隙 > `0.45 × 较小边`、跨行间隙 > `0.85 × 较小边` 才断开，正常词距/行距不拆；
  - 拆出的块写 `splitGroupId`，`OcrBlockMergeRules` 对同组碎片直接返回
    `DETACHED_CLUSTER`，不会再被邻近规则拼回去；
  - 若某个碎片被另一个块完全包含（文本子串 + 面积重叠 ≥ 0.6），直接丢弃，
    避免 `하앗` 被拆成 `하` + `앗` 后重复翻译。
- `MlKitTiledBlockMerger.Candidate` 透传 `splitGroupId`，分块检测路径也不丢组标识；
- 日志：`mlkit_cluster_split from=… to=… before=[…] after=[…]`（TAG `MlKitLocalDetector`），
  下次现场只需看这一行就能确认是否触发拆分。

### 四、验证

- 新增 `MlKitDetachedClusterSplitterTest` 6 条：同行远距元素拆分、正常英文词距不拆、
  正常多行段落不拆、被完整包含的碎片丢弃、单元素块不拆、同组碎片不可再合并；
- 真机探针（720×720 合成韩文 SFX，位置/字号按现场复刻）：
  - 拆分前 ML Kit：`blocks=2`，`BLOCK 0 text=[앗 쪽]`（98×288）；
  - 接入拆分后：`BLOCK 0 text=[쪽]`（92×93）、`BLOCK 1 text=[하앗]`（180×92），
    两组框不再跨两段文字，`앗` 重复碎片被丢弃；
- `:core-translate:testDebugUnitTest`、`:app:testDebugUnitTest` 通过；
- 真机页面（原 Lezhin 第 4 页）复测项写入 `HumanTODO.md` 2026-11-03（第二十八轮）。

### 五、边界

- 只处理 ML Kit 的**元素级**合并；Paddle / 百度 / 远程多模态如果只返回一个整块
  （没有元素框），这条规则不会拆。后续如遇到，需要在对应解析器里补 line/element 证据。
- 拆分阈值刻意保守：正常词距（约 0.2~0.3 倍字高）和正常行距（约 0.2~0.6 倍）
  都会连在一起，只有明显像「两段独立 SFX」的间距才拆。
- 同一页最多把一个 block 拆成 4 段；超过 4 段视为误伤，放弃拆分、保持原行为。

## 76. 用户 2026-11-03：收藏网站时弹出编辑网址 / 名称窗口

### 一、需求

- 顶栏收藏星点一下直接收藏，网址和名称都不给用户看/改；
- 用户要求：收藏网站时先弹出窗口，能编辑 **网址** 和 **名称**，确认后再写入收藏。

### 二、实现

- `EmbeddedBrowserScreen` 的收藏星「添加」分支不再直接 `favoriteRepository.add(...)`，
  改为打开已有的 `FavoriteEditDialog`：
  - 网址预填**当前页完整地址**（与历史/收藏共用 `BrowserHistoryRepository.normalizeUrl`）；
  - 名称预填域名（`BrowserFavoriteRepository.defaultLabel`，去掉 `www.`）；
  - 两个字段都可改；确认走统一 `saveFavorite`，非法网址提示「网址无效，请填写完整地址」，
    弹窗保持打开；成功后才关闭并刷新星标状态。
- 新增纯函数 `favoriteEditorForCurrentPage(pageUrl)`（`EmbeddedBrowserScreen.kt`）承载预填规则，
  `about:blank` / `data:` / `intent:` / 空地址返回 null，调用方仍提示「当前没有打开的网页」。
- 已收藏状态保持原行为：点实心星直接「取消收藏」（名称/网址改名仍走新标签页收藏格的「编辑」）。
- 日志：`favorite_dialog_open source=page_star url=...`、`favorite_save mode=add|edit url=... result=...`
  （替换掉原来只在点星后打印的 `favorite_add`），排查收藏问题直接过滤 `EmbeddedBrowser`。

### 三、验证

- 新增 `FavoriteEditorPrefillTest` 3 条：完整 URL + 域名预填、去 `www.`/去首尾空白、
  `about:blank`/`data:`/`intent:`/空地址不可收藏；
- `:app:testDebugUnitTest` 全绿（含新增 3 条）；`:app:assembleDebug` 通过；
- 真机点星后弹窗、改名保存后的星标/收藏格效果待人工复测，清单见 `HumanTODO.md` 2026-11-03（第二十七轮）。

### 四、边界

- 预填名称只取域名，不取网页标题（标题常带章节名/站点后缀，且可能很长；用户可自行改）；
- 网址仍只接受 `http/https` 绝对地址，不自动补 `https://`（与「添加收藏」弹窗口径一致）；
- 上限仍是 24 个；已满时保存提示「收藏已满」，弹窗不关闭；
- 已收藏时点星仍是取消收藏，不弹编辑窗；如果后续需要「点已收藏的星也弹编辑窗」，
  需要再给弹窗加删除动作，避免取消收藏失去入口。

## 75. 用户 2026-11-02：浏览器历史会「吞网站」/ 有时候显示不全

### 一、问题

- 用户确认说的是**浏览器历史**（新标签页「历史记录」/「查看全部」），不是翻译历史。
- SPA 站内跳转（`pushState/replaceState`）不会触发 `onPageFinished`；旧代码在
  `doUpdateVisitedHistory` 只刷新地址栏，不写历史 → 章节/翻页类站点的子页被吞掉。
- 同一 URL 去重成一条，但界面不显示 `visitCount` → 看起来「访问了却没记录」。
- `MAX_ENTRIES = 300` 太小：长章节/多站点很容易满，最早访问的网站被淘汰。
- 标题只在 `onPageFinished` 读一次；`onReceivedTitle` 晚到或 JS 后改标题时，
  记录里标题为空/旧标题；标题存储上限只有 80 字。
- 历史行固定 56dp、标题/URL 单行省略，没有查看完整网址/首次访问/访问次数的入口。
- 历史 JSON 直接覆盖写；进程被杀/断电留下半截 JSON 时，下次解析失败会整份清空。

### 二、实现

- 记录时机：
  - `doUpdateVisitedHistory` 里补 `recordHistory`，覆盖 SPA 站内跳转；
  - `onPageStarted` 清空 `lastRecordedUrl`，刷新/重新进入同一 URL 也算一次新访问；
  - `WebChromeClient.onReceivedTitle` → `BrowserHistoryRepository.updateTitle`，
    只补标题、不重复加访问次数；
  - 记录时间用事件发生时刻 `visitedAt`，避免多个写入协程乱序导致 `lastVisitMs` 错。
- 数据：
  - `BrowserHistoryEntry` 新增 `firstVisitMs`；旧数据加载时回退为 `lastVisitMs`；
  - `MAX_ENTRIES` 300 → **2000**；`MAX_TITLE_LENGTH` 80 → **300**；
  - `urlWithoutScheme` 展示截断独立为 `MAX_URL_DISPLAY_LENGTH = 120`，完整 URL 进详情弹层；
  - 写盘改为「临时文件 + ATOMIC_MOVE」，失败才回退直接写，避免半截 JSON 清空历史。
- UI：
  - 新标签页标题显示 `历史记录（N）`，完整历史页标题右侧显示 `N 条`；
  - 每行 URL 后显示 `· 访问 N 次`；
  - 长按历史行打开详情弹层：完整标题、完整 URL、站点、访问次数、首次/最近访问，
    可「打开 / 复制网址 / 删除记录」；
  - 完整历史页顶部提示「长按记录查看完整网址与访问详情」。

### 三、验证

- `:core-store:testDebugUnitTest` **198 条**通过（`BrowserHistoryRepositoryTest` 补 firstVisit / 迁移 / hostOf / URL 截断）；
- `:app:testDebugUnitTest` **403 条**通过（新增 `BrowserHistoryFormattingTest`）；
- `:app:assembleDebug` 通过并安装 emulator-5554；
- 模拟机手动检查：
  - `lang-ko.html` 首次访问后历史出现；再次打开同一 URL，行内 `访问 2 次`；
  - SPA 夹具 `127.0.0.1:8777/spa.html` 每 2.5s `pushState` 一次：
    logcat `url_updated source=doUpdateVisitedHistory` + `history_record ...?page=1..10`；
    新标签页显示 `历史记录（18）`，列表出现 `SPA page 1..10`，不再只留入口页；
  - 长按行打开详情，完整 URL/标题/首次/最近时间正确，复制/删除可用；
  - 刷新页面后 `访问` 次数增加；
  - 旧历史文件（没有 firstVisitMs）加载后首次访问显示最近访问时间，不显示 1970。

### 四、边界

- 同一 URL 仍合并成一条记录（用 `访问 N 次` 表达重复访问），不是逐次流水；
  如果用户需要「每次访问一行」，要另做数据结构/UI，不和本次混在一起。
- query / hash 不同的 URL 仍视为不同记录（SPA 常用 `#/route`、`?chapter=` 定位）。
- 历史仍只记 http/https；`about:`、`data:`、`intent:` 等不入库。
- 标题最多存 300 字；超过部分详情里也看不到（正常网页标题远小于此）。
- 旧记录没有首次访问时间，首次=最近访问时间是迁移口径，不是真实首次访问。

## 74. 用户 2026-11-02：历史记录「记载有问题」—— 多页来源 + 页面详情 + 来源筛选修正

### 一、问题

- 用户反馈翻译历史的记载感觉有问题，希望尽量详细。
- 旧模型每句只有一个 `originPageHash` / `originLabel`：同一句在多页出现时，后一页会把前一页覆盖，
  「按页」历史会少句、串页；句子行也看不到「这句还在哪些页出现过」。
- 网页漫画主链路没有显式设置来源：`TranslationOrigin.label` 可能为空，或沿用上一次截图翻译留下的
  「截图翻译」，历史里会把漫画页记成截图。
- 按页卡片的时间取组内句子的 `max(lastHitAtMs, createdAtMs)`：只要在别的页命中一次缓存，
  旧页就会被顶成「刚刚」，不是这一页真正翻译的时间。
- 来源筛选计数只看主来源；按页展开后同一句可能同时属于网页文字和漫画图片，两个视图数字对不上。
- 详情不足：没有 URL、页面标题、页码、OCR/翻译引擎、本页新翻/复用/跳过句数、每页命中次数。

### 二、实现

- `core-store/TranslationPageRepository.kt`（新增）：
  - `TranslationOriginContext`（kind / label / url / title / pageIndex / pageTotal / runId）由调用方显式传入，
    不再用全局 `TranslationOrigin.label` 承载来源；
  - `TranslationPageInfo` 按 `pageHash` 记录：来源类型、站点、URL、标题、页码、语言对、OCR/翻译引擎、
    首次/最近翻译时间、翻译次数、本页句子/新翻/复用（精确/近似/模糊）/跳过/术语过期；
  - `runId` 区分一次逻辑运行；`accumulateStats=true`（网页文字多批）时累加统计，
    否则同一 run 的重跑覆盖统计（避免一张图重跑两次句数翻倍），不同 run 才把 `translateCount + 1`；
  - 上限 1000 页，JSON 落盘 `mt_translation_pages.json`。
- `SentenceTranslation` 增加 `origins: List<SentenceOrigin>`（每页的 firstSeen / lastSeen / hitCount /
  lastMatchKind，最多 12 页）；旧数据加载时用旧单页字段合成一条，不需要改缓存版本。
- `lookup` 增加 `originPageHash/originLabel`：命中缓存时把「本页也出现过」写进来源；`putAll` 新译文也合并来源。
- `PageTranslationResolver`：缓存统计后把页面现场写入 `TranslationPageRepository`；全缓存/失败也会记录；
  页面文本翻译按会话 `runId` 累加。
- 来源接线：网页漫画连续会话（`WEBTOON`）、网页截图（`WEB_SCREENSHOT`）、Pixiv（`PIXIV`）、
  网页文字（`WEBPAGE_TEXT`）、悬浮球截图（`SCREENSHOT`）分别传入 URL/标题/页码；修掉网页漫画来源为空/串成截图。
- `SentencesScreen`：
  - 「按句」meta 显示来源、首次、最近、命中次数、语言对；
  - 「按页」按每句 origins 展开（同一句可出现在多张页卡片），卡片头显示站点/标题/页码/新翻·复用·跳过/语言/短引擎名；
  - 新增「详情」页面弹层（URL、页标识、引擎、首次/最近、翻译次数、本页统计、缩略图）；
  - 点击句子行打开「译文详情」：语言、首次入库、最近命中、命中次数、术语状态、所有页面来源；
  - 来源筛选改为「任一来源匹配」，计数与按页展开一致；
  - 清空句子时一并清掉页面级详情（缩略图仍由「管理图片」单独管理）。

### 三、验证

- `:core-store:testDebugUnitTest` 196 条通过（新增 `SentenceOriginTest`、`TranslationPageRepositoryTest`）；
- `:app:testDebugUnitTest` 402 条通过（新增 `HistoryPageGroupingTest`、`TranslationHistoryFormattingTest`）；
- `:core-translate:testDebugUnitTest` 280 条通过；`:app:assembleDebug` 通过并安装 emulator-5554。
- 模拟机 `http://127.0.0.1:8766/lang-ko.html`：
  - logcat `TranslationHistory: page_record page=0dfb76a4… kind=webtoon count=2 new=0 cache=2 run=webtoon:1:mt2:…`；
  - `files/mt_translation_pages.json` 含 kind/label/url/title/pageIndex/pageTotal/引擎/统计；
  - 按页卡片：`漫画/图片 · 127.0.0.1:8766 · 2 句 · 1 分钟前` / `lang-ko-img` /
    `第 2/2 页 · 新翻 0 · 复用 2 · 跳过 0 · 韩文 → 简体中文 · ML Kit 本地`；
  - 句子行：`本页最近 1 分钟前 · 本页命中 2 次 · 韩文 → 简体中文`；
  - 页面详情与译文详情弹层字段完整；旧数据仍可按原有单页字段显示。
- 旧句子缓存加载后自动补 `origins`（现场 JSON 已出现 `lastMatchKind=EXACT`、本页命中 2 次）。

### 四、边界

- 同一句最多保留 12 页来源，超出丢最久以前的页；页面级详情上限 1000 页。
- 旧记录没有 `TranslationPageInfo`：卡片只显示来源 / 句数 / 来源命中，详情弹层明确写「旧记录没有页面级详情」。
- `pageHash` 仍是内容标识：同一张图在不同站点出现会共用一条页面详情；来源列表本身按页去重。
- 页面级统计记录的是「最近一次 run」（网页文字按一次会话累加）；不是逐次运行的历史流水。
- 清空句子会清页面级详情，但不会自动删页面缩略图（避免误删用户手动保存的图）。

## 73. 用户 2026-11-02：翻译历史按页保存原图 / 标记版 + 图片管理

### 一、需求

- 用户希望「按页查看翻译历史时保留原图」，并且原图和带标记版都要能看；
- 不只是排查多模态重读的框，其他问题也可能需要保存；
- 功能要能自己开关，已保存的图要能管理、单张删除、清空。

### 二、实现

- **开关**：`SettingsRepository.isHistorySnapshotEnabled()`，默认关；翻译历史页顶部「保存页面缩略图」。只对开启后新翻的页面生效。
- **存储**：`core-store/PageSnapshotRepository`，以 `pageHash` 为键，存 `filesDir/page_snapshots/<pageHash>/original.jpg` + `mt_page_snapshots.json`；上限 500 页 / 50MB，超了淘汰最旧图；删除只动图，不动句子历史。
- **缩略图**：`app/HistorySnapshotFactory` 在翻译时裁剪当前页（网页链路按 `topH + source.height` 去掉接缝条带），360px 宽、最长 1400px、JPEG 72；悬浮球传整张截图。
- **标记版**：不落盘，查看时按历史气泡几何实时画框（蓝=外框，红=内容框）；可「保存到相册」。
- **接线**：`PageTranslationResolver` 在句子缓存提前返回之前生成缩略图（整页全缓存也留图）；`TranslateOrchestrator` / `WebtoonImageTranslator` 传源图与裁剪参数；网页漫画补传 `TranslationOriginContext`（URL/标题/页码），按页卡片显示页面现场。
- **UI**：`SentencesScreen` 按页卡片左侧缩略图；点开「原图 / 标记版」；「管理图片」显示张数/占用、单张删除、清空全部。
- **多模态标记**：`VisionFallbackTracker` 在 `ocr_vision_fallback replace=true` 时按同一 `pageHash` 记一页；按页卡片/快照查看器显示「多模态重读」，不用再翻 logcat 判断框是不是它画的。

### 三、验证

- 模拟器 Pixel_8：`http://127.0.0.1:8766/lang-ko.html` 翻译后 logcat `HistorySnapshot snapshot_create src=720x900 crop=0+900 out=360x450 bytes=16929`；`page_record ... kind=webtoon`；按页卡片出现缩略图、站点、标题、`第 2/2 页 · 新翻 0 · 复用 2`。
- 原图/标记版切换、保存到相册、删除图片、管理图片、清空图片均在模拟器验证；删除后卡片头缩略图立即消失。
- 单测：`app` / `core-store` / `core-translate` 全绿（新增 `PageSnapshotCodecTest` 6 条；`SentenceOriginBackfillTest` 按新的 `origins` 语义补条件后恢复幂等）；`:app:assembleDebug` 通过并安装到 emulator-5554。
- 人工复测清单见 `HumanTODO.md` 2026-11-02（第二十四轮）。

## 72. 用户 2026-11-02：改了术语，新翻译仍用旧译名 —— 句子缓存加术语指纹 + 韩文匹配/术语修复

### 一、根因

- 句子缓存 key 只有 `源语言|目标语言|原文`，术语内容不参与命中判断；
- 新图也会命中旧缓存：缓存按**句**存，不按图存；同一句以前在别的页翻过就会直接返回旧译文；
- 术语注入本身正常（云端 API 下新句子确实能用新术语），所以问题不是术语表没保存、也不是提示词没注入。

### 二、实现

- `core-translate/GlossaryTermMatch.kt`：韩文助词链匹配（이/가/은/는/을/를/님/씨/라고요…）、NFC、空白折叠；拉丁词边界；拒绝更长单词。
- `core-translate/GlossaryFingerprint.kt`：`active` = 全部生效词条内容指纹；`relevant` = 只算这句原文命中的词条。句子缓存用后者，页面历史 key 用前者。
- `core-translate/TermRepair.kt`：译文里残留术语原文拼写时就地替换；韩文吃助词尾巴、拉丁词边界、长词优先、译名含原文则跳过。
- `core-store/SentenceTranslationRepository.kt`：`SentenceTranslation` / `SentenceTranslationUpdate` 增加 `glossaryFingerprint`；`lookup` 指纹不一致返回 stale miss；用户手工改过的译文写 `manual` 哨兵，永不被术语变动覆盖；旧缓存无该字段时按空串加载（含生效术语的句子自动重译，不含的照常命中）。
- `app/PageTranslationResolver.kt`：查缓存/写缓存都带 per-sentence 指纹；`buildTranslateKey` 改用全量术语指纹，删掉 `activeRevision` 求和。
- `core-translate/OpenAiVisionClient.kt`：术语注入过滤改用 `matchesSourceTerm`；请求前日志 `glossary_batch` / `glossary_line`，翻译后 `term_repair` / `glossary_miss`。
- 三处调用点（悬浮球 / 漫画 / 网页文字）只读一次 `activeGlossaryEntries()`，不再单独读 revision。

### 三、验证

- `:core-translate:testDebugUnitTest` 通过（新增 `GlossaryTermMatchTest` / `GlossaryFingerprintTest` / `TermRepairTest`；`TranslatePromptTest` 补韩文助词与拉丁边界）。
- `:core-store:testDebugUnitTest --tests com.manga.translator.store.SentenceCacheGlossaryFingerprintTest` 通过。
- 干净 worktree 里 `:app:compileDebugKotlin` + `:app:testDebugUnitTest` 通过。
- 真机未复测（用户明确不验证）；同日并行的「翻译历史来源/页面快照」WIP 与本轮无关。

## 71. 用户 2026-11-01：网页文字球与漫画球合并为一组（参考 translator）

### 一、需求

- 用户要求把网页文字悬浮球和漫画悬浮球放在一起，参考 `C:\homework\translator` 的浮动动作组；
- 外观改为「漫画分页 + 浏览器窗口」图标；参考项目主题是绿色、本项目是蓝色，因此不照搬薄荷绿成品图，改为白色线稿；
- ⋮ 白卡里不放「网页文字翻译」：网页文字球自己点一下即可，菜单不重复入口。

### 二、实现

- 新增 `BrowserFloatingBallGroup.kt`：竖排两球（上 = 网页文字 / 下 = 漫画），48dp + 6dp 间距，整组拖动/吸附/只存一份位置；
  - 位置编码仍以**下方漫画球**为锚点，旧 `browser_floating_ball_x/y_ratio` 直接复用，升级无需迁移；
  - 停靠余量 2dp → 6dp：状态角标向球外探出 3dp，贴边 2dp 时在模拟机上被屏幕裁掉一半；
  - ⋮ 胶囊保留；菜单仍只有「截图翻译 / 原文｜译文」两项，宽 120dp、高 102dp。
- 新增 `BrowserFloatingBallPresentation.kt`：图标常驻，状态走外圈/角标 —— 忙碌白色转圈、运行红色外圈 + 右下停止角标、截图在屏右上蓝 ✕、网页文字已翻译右上绿 ✓。
- `ui/MtUi.kt` 新增两个 24 视口白色线稿图标：`MtComicBallIcon`（页面 + 三格 + 顶格气泡）、`MtWebpageBallIcon`（浏览器窗口 + 顶栏三点）。
- `core-store/SettingsRepository`：删除网页文字球独立开关/位置读写；「文」球常驻，设置弹层只保留「网页文字翻译」动作按钮。
- 文案统一：`BrowserTranslateUiPolicy.idleHint` 以及「页面已跳转，点「翻译」继续」「点「翻译」重新翻译」等全部改成「点「译」球」。

### 三、验证

- `:app:testDebugUnitTest` **382 条**、`:core-store:testDebugUnitTest` **164 条**，0 失败；
- `:app:assembleDebug` 通过，装模拟机 `emulator-5554`（1080×2400 / 420dpi）；
- 模拟机实测（夹具 `127.0.0.1:8766/fixtures/web_reader.html` + Pixiv canvas 页）：
  - 空闲组：上「文」（浏览器窗口）/ 下「译」（漫画分页），⋮ 在组上方；组贴顶时胶囊自动翻到组下方；
  - 点「文」球：`text_ball_tap` → 页面文字翻译（夹具 1 段）→ 右上角绿 ✓ 完整可见；再点恢复原文；
  - 点「译」球：`ball_primary_tap action=START` + `session_start`，下球红圈 + 右下红停止角标（图标保留），再点停止；
  - ⋮ 菜单：只有「截图翻译 / 原文｜译文」两行，120dp，不再出现网页文字行；
  - 位置：旧漫画球位置直接恢复为组位置；组底边距内容区底 16dp。
- 临时本地验证服务：`python -m http.server 8766 --directory app/src/debug/assets` + `adb reverse tcp:8766`，验证后已停止。

### 四、边界

- 组贴顶时 ⋮ 胶囊翻到组下方（保证完整可见），这是刻意行为；
- 网页文字球常驻显示，没有「隐藏」开关（按用户 2026-11-01 决定）；
- 菜单仍只服务漫画链路；网页文字入口只在「文」球上（用户明确要求白卡里不要重复）；
- 旧网页文字球独立位置 pref 不再读取，已存值留在 SharedPreferences 中（不迁移、不清理）。

## 71. 用户 2026-11-01：网页自动检测源语言 + 底栏语言对

### 一、需求与交互定稿

- 首页**不出现**「自动检测」：源语言仍然只选具体语言，悬浮球截图/覆盖层全部按首页配置。
- 网页里**默认自动检测**页面语言；源语言使用浏览器独立 pref，不改写首页/全局源语言。
- 浏览器底栏改成两行：
  1. 源语言下拉 + 交换 + 译文语言下拉（用户给的图）；
  2. 后退 / 前进 / 刷新 + 状态文字。
- 译文语言与首页**共用全局设置**（用户 2026-11-01 确认）；改底栏目标语言会同步首页。
- 设置弹层里的语言对删除，避免和底栏重复。
- 自动检测显示：`日文（自动检测）` / `自动检测（识别中…）` / `自动检测（无法判断）`；
  手动选择时只显示语言名。

### 二、实现

- `core-store/BrowserSourceLanguage.kt`（新增）：`auto` + 具体语言归一，纯 Kotlin 可测。
- `SettingsRepository` 新增独立 pref `browser_source_language`（默认 auto）。
  不写进 `AppSettings.sourceLanguage`，否则首页/悬浮球也会出现 auto。
- `core-translate/PageLanguageDetector.kt`（新增，纯逻辑）：
  - 正文脚本强证据（谚文→ko、假名→ja）优先于 ML Kit；
  - ML Kit 候选取支持语言，置信度 ≥0.5、top1 与次优差距 ≥0.1 才 reliable；
  - 正文不足/候选不可用时用 `<html lang>` 等声明兜底（declared 永远不 reliable）；
  - `resolveSource`：浏览器具体语言 > 页面语言 > 首页源语言回退。
- `core-translate/MlKitLanguageIdentifier.kt`（新增）：
  bundled `com.google.mlkit:language-id:17.0.6`（约 +900KB，不联网），
  `identifyPossibleLanguages` + 1s 超时，失败返回空由声明/脚本兜底。
- `SourceScriptDetector` 增加 `countScripts` / `chineseVariant`，供页面级占比判据和简繁区分。
- `PAGE_LANGUAGE_JS` 改为**主内容优先**：`main/article/[role=main]` 采样，过滤
  `nav/footer/aside`、隐藏节点、自身覆盖层；不足 40 字才退回 `body`；声明语言只作 hint。
- 只有 `reliable = true` 的正文检测才允许「页面语言 == 目标语言 → 跳过翻译」；
  `<html lang="en">` 的 Pixiv 日文页不会被声明语言误跳过。
- `WebtoonImageTranslator.translateImage(..., sourceLanguageOverride)`：
  网页自动检测解析出的具体语言覆盖全局源语言；OCR/翻译/缓存/历史都按具体语言。
- `EmbeddedBrowserScreen`：
  - 底栏语言对 + 页面语言状态缓存；
  - 页面加载 / SPA 切换 / 点球前采样；
  - `webpage_text`、截图翻译、连续图片翻译统一走 `resolveBrowserSource`；
  - `onSettingsChanged` 同步目标语言给 MainActivity，切回首页立即看到新目标语言。

### 三、网页文字翻译后源语言被带成目标语言（用户 2026-11-01 追加）

- 现场日志：网页文字翻译后点球，
  `page_language mode=image lang=zh-cn chars=22 hints=ko` → `auto_source effective=zh-cn`。
- 根因：网页文字回填直接替换 `nodeValue`，DOM 已经是中文；再次采样就会把译文当页面语言。
- 修复：`pageLanguageLocked` 冻结页面语言：
  - 开始回填前锁定检测结果（含 null）；回填后点球/截图/切视图不再重采样；
  - 一条都没回填时解锁；恢复原文成功后解锁并重新检测；
  - SPA 换页先按网页文字注册表恢复原文，再解锁重采样；
  - 整页导航（onPageStarted）解锁；
  - 部分批次回填后异常也标记 `webpageTextApplied`，下一次点文字球先恢复，避免继续污染。
- 验证日志：
  - 翻译后点球：`page_language_locked mode=image lang=ja source=CONTENT`、
    `auto_source mode=image effective=ja`（不再出现 zh-cn）；
  - 恢复后：`webpage_text_restore restored=4 locked=false`。

### 四、验证

- 单测：
  - `PageLanguageDetectorTest`：内容优先、声明兜底、简繁、ML Kit 置信度/差距、
    未支持语言不硬猜英文、auto 解析顺序、同语言归一；
  - `SourceScriptDetectorTest`：脚本计数、简繁；
  - `BrowserSourceLanguageTest`：auto/具体语言/未知值回退；
  - `TranslatePromptTest`：auto 源语言提示词不写成中文；
  - `MlKitLanguageIdentifierProbeTest`（androidTest）：ja/ko/en/zh 真机识别候选。
- 模拟机验证（sdk_gphone64_x86_64）：
  - `.verify/web/page-language-mismatch.html`（`lang="en"` + 日文正文）：
    `page_language mode=page_load lang=ja source=CONTENT reliable=true chars=106
    candidates=ja:1.00 hints=en`，底部显示「日文 / 自动检测」；
  - 网页文字翻译后点漫画球：`page_language_locked mode=image lang=ja`，
    底部仍是「日文 / 自动检测」，源语言没有被译文带成简体中文；
  - 韩文夹具：底部显示「韩文 / 自动检测」；
  - 404 英文页：底部显示「英文 / 自动检测」。
- 构建：`:app:assembleDebug` 通过并安装模拟机。

### 五、边界

- 首页/悬浮球仍没有 auto；网页 auto 失败回退首页源语言，不改写首页设置。
- 声明语言（`<html lang>`）只用于选源语言，不触发「同语言跳过」。
- ML Kit 判成 App 不支持的语言时不用脚本硬猜，直接回退首页源语言。
- 底栏语言对占用 52dp，网页可视高度相应减少；语言下拉的菜单由 DropdownMenu 自动避让屏幕。
- 网页文字翻译后又恢复原文：解锁并重新检测；如果恢复 0 条（页面自己改过/节点已移除），
  保持冻结，避免用残留译文污染检测。

## 70. 用户 2026-11-01：旧夹具回归（左/中/右对齐 + 截断台词）

### 一、对齐（已修）

- 现象：`align.html` 里左对齐、右对齐的原文，译文都被渲染成居中；
  用户追加「其实左排版也有问题」。
- 根因：DOM 渲染层 `mt-overlay-renderer.js` 的 `createBubbleLayers` 把
  `.mt-bubble-content` 的 `text-align` **硬编码成 `center`**；`mt-align-left/right`
  类只有 class、没有任何 CSS 规则，所以 `Bubble.alignment` 一路传到了渲染层也没生效。
- 修复：`contentNode.style.textAlign = normalizeAlignment(bubble.alignment)`。
- 单测：`mt-overlay-acceptance.test.js` 新增 left/center/right 三条断言；
  `node app/src/test/js/mt-overlay-acceptance.test.js` → `ALL_OK 243/243`。
- 模拟机验证（CDP 读取真实 DOM）：
  - 左：`text-align:left`，文字块 `left=40 right=270`；
  - 中：`text-align:center`，`left=63 right=283`；
  - 右：`text-align:right`，`left=110 right=374`。
- 诊断日志：`bubble_alignment`（每页最多 8 个气泡，打印 `left/center/right`、
  行数、逐行框数、原文前 12 字），后续对齐问题先看这一行。

### 二、截断台词（已按 B 修）

- 夹具：`.verify/web/seam.html`（`seamA.png` + `seamB.png`），
  缝上有一句被切成两半的 `잘라진 대사입니`。
- 原日志：`slice_classify ... dropped_neighbor=1`、`seam_verdict d1=dropped_fragment`；
  上下两半都低于 `fragmentHeightPx`（0.4 行），各自被丢弃 → 谁都没翻译。
- 修法 B：`SeamConfig` 新增 `allowCrossFragment`（默认 false，保持旧行为）；
  网页链路置 true。跨下边界的薄片如果拼接图 OCR 已经读到整行，不再丢弃，而是
  `owned(cross=true)`，由接缝带跨两半盖住并只出一份译文。
- 单测：`SeamBubbleMergerTest.crossingFragmentIsOwnedWhenAllowCrossFragment`；
  旧的 `sliverCrossingBottomEdgeIsNotHandedOver` 仍守住默认 false 的旧行为。
- 模拟机验证（`seam.html`）：
  - `slice_classify ... owned=2 cross=1`；
  - `seam_verdict d0=owned d1=cross_fragment`；
  - `seam_scene mode=band bubbles=1 ... own=[b0] next=[c0]`；
  - `seam_dispatch ... texts=[잘라진 대사입니→被截断的台词]`；
  - DOM 只有一个 `被截断的台词` 文字节点 + 一个 `mt-bg-none` 盖板，mt1/mt2 两半都被摘除。
- 风险：如果薄片文本本身只是残片（不是整行），会画出一句残片译文；当前只对网页
  （`allowCrossFragment=true`）生效，后续可加像素证据再收紧。

### 三、右对齐为什么是斜的

- 对齐已修（`text-align` 跟随 left/center/right）；**倾斜没有改**。
- `align.html` 第三组的原文本身就是约 **18° 斜排**（`ink_tilt: ok(18deg,516x209)`），
  渲染层按 `bubble.rotationDeg`/多边形跟随原图倾角，这是刻意的排版还原，不是对齐错误。
- 如果希望「斜排原文也强制水平译文」，需要单独开关/策略；否则会与原文倾斜方向不一致，
  可能压到旁边画面。

## 69. 用户 2026-11-01：悬浮球位置记忆 + 网页语言检查 + 延迟剖析 + 夹具 + 日漫

### 一、背景

用户睡前提出五件事，按“可立即落地 + 风险”排序：

1. **P0** 重新进入网页时悬浮球总回默认位置，要求恢复上次拖动位置；
2. **P1** 暂时找不到真实问题漫画网页，先用本地夹具做回归验证；
3. **P2** 网页语言检查（图片/截图链路）；
4. **P3** 觉得速度偏慢但不知道慢在哪，怀疑 OCR，要求先测再优化；
5. **P4** 需要翻译日漫；用户 2026-11-02 尝试让 Paddle 使用自己的模型。

本轮先完成 P0，并在模拟机验证；P1–P4 保留为待办。

### 二、实施清单

- [x] **P0 悬浮球位置记忆**
      - 现状：`EmbeddedBrowserScreen.kt` 的 `rawOffset` 只是 `remember` 状态，
        `onDragEnd` 只把 `dragging` 置 false，位置没有持久化；离开页面再进入就回到
        `BrowserFloatingBallPolicy.defaultPosition(...)`。
      - `BrowserFloatingBallPolicy` 新增 `encodePosition` / `decodePosition`：把像素位置
        编码为**可移动范围内的比例**（0 = 左/上边缘，1 = 右/下边缘），恢复时按当前容器
        尺寸换算并 `clamp`；兼容旋转、分屏和不同安全区。
      - `SettingsRepository` 新增独立 pref（`browser_floating_ball_x_ratio` /
        `browser_floating_ball_y_ratio`），不放进 `AppSettings`，避免切换翻译配置档案时
        被连带重置（与 `browser_inpaint_clean` / `browser_dom_overlay` 同一口径）。
      - 保存时机：拖动结束/取消时写一次；保存「松手后会吸附到的那一侧」，下次进来
        直接出现在最终位置，不会先停在页面中间再滑过去。恢复时机：容器尺寸首次可用时，
        有记录就恢复，没有才用默认位置。
      - 日志：`ball_position_save` / `ball_position_restore`（含比例、像素、容器尺寸），
        真机排查位置问题时直接过滤 `EmbeddedBrowser`。
      - 单测：比例编解码往返、边缘 0/1、越界 clamp、无效容器返回 null、坏比例夹紧。
      - 模拟机验证（`sdk_gphone64_x86_64`，Android 16）：
        - 拖到左中：`ball_position_save x=0.0055 y=0.5005`；退出网页再进，
          `ball_position_restore saved=true x=5.25 y=896.94`，球 bounds `[5,1182][131,1308]`；
        - 拖到右上：`ball_position_save x=0.9945 y=0.1552`；`force-stop` 重开 app 再进，
          `ball_position_restore saved=true x=948.75 y=278.16`，球 bounds `[949,563][1075,689]`。
      - 验证通过：`app` 348 条、`core-overlay` 64 条、`core-translate` 234 条，0 失败；
        `:app:assembleDebug` 通过并装机到模拟机。

- [x] **P1 本地夹具与验证**
      - 背景：用户暂时找不到稳定的真实问题网页，先不依赖外网。
      - **OCR/气泡 JSON 夹具**（`app/src/test/resources/fixtures/ocr_pipeline/`，7 个场景）：
        切缝半行、切缝同侧合并、OCR 近似重复、同气泡错位两段（两个重叠 region）、
        气泡+气泡外续行、同 region 两段、相邻实底气泡不合并。
      - `OcrPipelineFixtureTest` 串起 `PaddleOcrBlockMerger.mergeBlocks` → `BubbleFirstRegionPlanner.route`
        → `buildBubblesFromAssignment`，断言合并块数/文本、气泡数/文本、outside 块；
        新增场景只需加 JSON + `index.txt`，不改测试代码。
      - **纯色气泡 Bitmap 夹具**（`app/src/androidTest/assets/fixtures/solid_bubble.png`）：
        `BubbleColorFixtureTest` 在模拟机跑真实 `Bitmap` 采样，验证白底、黑字、容器边带样本数、
        `flatBackground`；已通过。
      - **网页夹具**（`app/src/debug/assets/fixtures/`）：`web_reader.html` + 1080×3000
        三格韩漫 PNG（白/浅黄/浅蓝/浅粉气泡）。本机 `python -m http.server` + `adb reverse`
        打开，模拟机验证页面加载、滚动、悬浮球固定。
      - 说明：地址栏只接受 http/https，`file:///android_asset` 会被当搜索词；夹具用
        `python -m http.server 8765 --bind 0.0.0.0 --directory app/src/debug/assets`
        + `adb reverse tcp:8765 tcp:8765` 打开。2026-11-01 用户裁定：**不内置 debug
        卡片/虚拟域名**，只保留这套本地 HTTP 方式。
      - 验证：`app` 349 条、`core-overlay` 64 条、`core-translate` 234 条，0 失败；
        `BubbleColorFixtureTest` 模拟机通过；网页夹具已用上述 HTTP 方式跑通
        OCR 8 blocks / 6 bubbles。
      - 未做：日漫竖排/Ruby 夹具（随 P4）；找到真实网页 URL 后再补一条真实页回归。

- [x] **P2 网页语言检查（图片/截图链路，2026-11-01 已落地）**
      - 用户裁定：**直接用网页语言，不从图片/OCR 猜**；图片一般跟随网页语言，特殊页面
        由用户自己调源/目标语言。
      - `PAGE_LANGUAGE_JS` 读取 `<html lang>`、`<meta http-equiv=content-language>`、
        `<meta property=og:locale>`；都没有时用 `document.body.innerText` 前 2000 字做
        脚本体兜底（仍是网页文本，不跑 OCR）。**不用 `navigator.language`**（Pixiv 是
        英文 UI、日文内容）。
      - 网页文字链路：`startWebpageTextTranslation` 在收集文本后、翻译前判定；等于目标语言
        就整页跳过，提示“页面语言与目标语言相同，无需翻译”。
      - 图片链路：点球 START 时先读页面语言；等于目标语言直接跳过，不启动 session、
        不跑 OCR。日志 `page_same_lang mode=image lang=... source=... target=...`。
      - 辅助：`normalizePageLanguageHint`（`zh-Hans/zh-CN/zh-Hant/zh-TW/ja-JP/ko_KR`）
        + `PageLanguageHintTest`。
      - 模拟机验证：
        - `index.html`（`lang=zh-CN`，目标中文）点图片球 → `page_same_lang ...`，
          状态行“页面语言与目标语言相同，无需翻译”，无 session/OCR；
        - `webpage-text.html`（英文正文）网页文字翻译 → `lang=en source=body`，正常翻译。

- [x] **P2.1 Pixiv comic-store-viewer 适配（canvas 阅读器）**
      - 现场：`https://comic-store-viewer.pixiv.net/static/viewer?cid=...`，页图在
        `<canvas>` 里（5 canvas + 5 个 loading/占位 img），旧逻辑点球只显示
        “没找到可翻译的漫画图”。
      - 2026-11-01 复核修正：**CDN 返回的 JPEG 是 32px 块打乱的拼图，不能直接 OCR**；
        但阅读器 `currentScreen.canvas` 里的像素是**已还原**的，`toDataURL` 可导出。
        旧结论“canvas 无法导出像素”只适用于被站点污染的画布，不适用于 Pixiv。
      - 处理：START 时读 `PageProfile`；其他 canvas 阅读器仍走
        `shouldUseCanvasScreenshot(canvases, images)` 截图兜底；Pixiv viewer 优先走
        P2.3 的页会话。
      - 日志：`canvas_page_fallback canvases=5 images=5 ...`、`shot_start`/`shot_ok`。
      - 测试：`BrowserCanvasFallbackPolicyTest`（Pixiv 5/5 命中；普通图片页不误触发）。

- [x] **P2.2 网页文字翻译悬浮球（可选启用）**
      - 背景：入口埋在设置弹层里，用户觉得隐蔽、用起来耗时。
      - `SettingsRepository` 新增独立开关 `browser_webpage_text_ball`（默认 false）和
        独立位置 pref；设置弹层「网页文字翻译」按钮下新增“网页文字悬浮球”开关。
      - 开启后页面左侧出现 44dp「文」球：点一下翻译页面文字，已翻译时点一下恢复原文；
        可拖动、松手吸附左右边缘，位置按比例持久化，重进页面恢复。
      - 与图片翻译红色球独立：默认一左一右，互不覆盖。
      - 模拟机验证：开关开启→球出现→点球 `webpage_text_batch applied=3`→球变对勾→
        再点 `webpage_text_restore restored=3`；`force-stop` 重开球仍在。

- [x] **P2.3 Pixiv 页会话：预翻译下一页（2026-11-01）**
      - 用户诉求：Pixiv 是翻页阅读器，不要每翻一页都重新截图/等 OCR；像韩漫那样
        提前把后面的内容翻好。
      - 现场机制：阅读器把当前页画在 `currentScreen.canvas`，把下一页画在隐藏的
        `o5x` 缓冲；`rendererObj.renderNextLeft()` 只画隐藏缓冲，**不改可见页**。
        实测真实翻页后可见 canvas 与预抓缓冲**逐字节一致**。
      - 新建 `PixivViewerSupport`：probe 读 `viewerPage`/总页数/`leftDrawnRect`/
        `viewportId`/`contentId`；按绘制区域裁当前页/下一页，PNG base64 分片回传。
      - 新建 `PixivViewerSession`：watcher 每 ~300ms 读页号，处理翻页/原文译文切换；
        worker 串行抓图 → `translateImage` → 缓存；当前页优先，下一页预取；
        翻页直接贴缓存（`pixiv_apply source=cache`），不再截图/OCR。
      - 缓存：当前页 + 下一页 + 一页余量，LRU 淘汰；淘汰时释放
        `BrowserOverlayImageStore` 的清理图/贴片 token；`cid` 变化时整批作废。
      - 覆盖层：锚点挂在当前 `viewportId` 的页图绘制区域（不是整个视口），
        场景百分比坐标直接对齐页图；支持 `currentScreen` 在 viewport0/1 之间切换。
      - 译文过滤：`translatedText == originalText` 的气泡不画盖板（云端/本地对短标题、
        专有名词可能原样返回；不滤会在 TOC/扉页留下一排灰块）。日志
        `pixiv_scene_filter kept/total`。
      - 纯白/纯黑页（封面、扉页）标 `blank`，写空场景，不重试 OCR。
      - loading：当前页抓图/OCR 期间在页图区域挂 `MtOverlay` loading 胶囊
        （`预翻译中…` → `识别文字…` / `翻译文字…` / `擦字渲染…`）；译文贴上、
        页面无字、切原文或停止时收起。日志 `pixiv_loading_show`。
      - 日志：`pixiv_session_start`、`pixiv_probe`、`pixiv_capture mode=current|next`、
        `pixiv_translate_ok`、`pixiv_apply source=live|cache`、`pixiv_content_change`。
      - 模拟机验证：当前页 OCR 4 bubbles → `pixiv_scene_show`；下一页 11 bubbles
        预取完成；翻页 `pixiv_apply page=11 source=cache`，无截图、无等待。
      - 测试：`PixivViewerSupportTest`（URL/probe/几何/JS 契约）、
        `PixivViewerQueueTest`（当前页优先、翻页缓存命中、LRU、换章节清空）。
      - 边界：只预取 1 页（连续调用 `renderNextLeft` 仍是同一页）；双页模式回退截图；
        `renderNextLeft` 是阅读器内部 API，改版时 probe 失败自动回退截图链路。

- [x] **P2.4 Pixiv Comic 网页阅读器（`comic.pixiv.net`，2026-11-02）**
      - 现场：`https://comic.pixiv.net/viewer/stories/...`，页图不是 `<img>`/`<canvas>`，
        而是 `div#page-N { background-image: url("blob:https://comic.pixiv.net/...") }`，
        共 10–30 个纵向排列的页图；旧扫描能命中背景图候选，但提取器只认
        `<img>`/`<canvas>`，对 `div` 走 `naturalWidth` 得到 0 → `zero_size`，
        表现为「点球一直在读取图片，一张都翻不出来」。
      - 处理：`BrowserScanScript.EXTRACTOR_JS` 对非 img/canvas 元素读取
        `getComputedStyle(...).backgroundImage`，用 `fetch(blobURL) + FileReader`
        异步取 base64；加载期间返回 `reason=loading`，`extractPagePixels` 每 50ms
        短轮询（最多 2s）。
      - 模拟机验证（`comic.pixiv.net/viewer/stories/237108`）：
        `scan pending=10 scanned=10 adapter=pixiv` →
        `scene_ok bubbles=9/1/8/9` → 页面中文译文覆盖；状态
        `已显示 11 张 · 缓存1句 · 监听新图中…`。
      - 测试：`BrowserScanScriptTest.extractorSupportsAsyncCssBackgroundImages` /
        `scanScriptIncludesCssBackgroundCandidates`。

- [x] **P3 延迟剖析与第一轮优化（2026-11-02）**
      - 修正 `perf_summary` 阶段 tag 冲突：OCR/翻译共用 `request_send/response_ok` 会把
        OCR 时间覆盖，旧 `translate_ms` 永远为 0；现在拆成
        `pre_ms / ocr_ms / prep_ms / cache_ms / translate_ms / post_ms / store_ms / render_ms / total_ms`。
      - ML Kit `TextRecognizer` 按语言复用（不再每张图 create/close）；分块并行逻辑不变。
      - 句子缓存索引改为**增量维护 + 按语言对分桶**；旧实现每次 `put` 标记 dirty，
        下一张图重建最多 5000 条索引（真机 `cache_ms` 曾 200–350ms）。
      - 新译文改为 `putAll` 一页只落盘一次；旧实现每句重写整份 JSON。
      - 术语表 JSON 解析结果加内存缓存，并把 `activeGlossaryEntries/activeRevision`
        移到 IO、与擦字准备并行：大术语表不再在主线程重复 parse 多次。
      - 整页 `inpaint` 增加“全纯色气泡”快速路径：所有擦字目标都是 `solid` 时跳过整页
        Mat 转换/inpaint/JPEG 导出，直接走逐气泡快速贴片（不影响非纯色/旁白页）。
      - `planSeamOwnership` 增加无接缝快速路径：无上下条带、无移交、无碎片组时直接
        认领全部检测，跳过归属/配对/裁剪规则（成组逻辑保留）。
      - `buildPageHash` 改为逐行 `getPixels` 采样，并与 OCR 并行计算：`page_hash_done`
        实测 **10ms**，不再占串行主链；此前串行的 `prep_ms` 约 300–390ms，
        其中还叠着术语表读取和接缝几何。
      - 模拟机截图链路（ML Kit OCR + ML Kit 本地翻译，`align.html`）：
        - 冷缓存首跑：`ocr_ms=1019 prep_ms=390 cache_ms=18 translate_ms=0 render_ms=1278 total_ms=2715`
          （首次 OpenCV/字体初始化偏高）；
        - 热缓存复跑：`ocr_ms=423 prep_ms=299 cache_ms=4 post_ms=475 total_ms=1210`；
        - 句子缓存从全量重建的 200–350ms 降到 **4–21ms**；`store_ms` 0–3ms。
      - 说明：ML Kit 冷启动仍会有 1–2.4s 的首次 OCR（模型初始化），热起来后约 0.4–1s；
        页面指纹/缓存/落盘已不再是主要耗时。
      - 下一步候选（需真机多页数据决定优先级）：截图只裁正文/canvas 区域、网页文字多批并行、
        当前图翻译与下一张 OCR 流水线重叠、按需降低 OCR 输入长边。约束仍是不增加 OCR 次数、
        不增加模型请求、不等待邻页。

- [ ] **P4 日漫支持**
      - 竖排/右→左：气泡内文本行序、OCR 行合并方向、阅读顺序按右→左；横排日漫也兼容。
      - Ruby/注音过滤：识别正文旁的小号假名，避免把注音当正文重复翻译；纯几何/字号规则，
        零额外请求。
      - 日文语言配置：OCR 语言、翻译源语言可选日文；翻译 prompt 适配日漫口语与拟声词。
      - 拟声词/特效字：先不翻译或单独标记，避免破坏画面。
      - Paddle 自定义模型：等用户 2026-11-02 验证后接入；保留现有默认模型回退，
        记录模型路径/格式、检测/识别输入输出对齐、CPU/内存/首帧耗时；失败自动回退。
      - 夹具：竖排气泡、Ruby、拟声词各一份。

### 三、边界

- 悬浮球位置全局保存，不按 URL 区分；首次无记录才用默认位置。
- 语言检查不做逐节点/逐气泡混合语言判定（先页面级）。
- 延迟优化不以降低译文质量为代价；没有数据支持前不换 OCR 引擎/不改模型。
- 日漫拟声词暂不翻译；Paddle 自定义模型未验证前不设为默认。

## 68. 用户 2026-11-01：零/低延迟质量补强（接缝切线 + 实时底色来源 + 颜色采样诊断）

### 一、背景

用户明确关心的是**从识别到译文出现的端到端时间**，不是开发工时。因此只做：
不增加 OCR 次数、不增加模型请求、不等待邻页的改动；额外 CPU 控制在每页几毫秒内。

### 二、实施清单

- [x] `PaddleOcrBlockMerger`：段落合并时识别「贴图像上/下边」的行，不把它并进段落，
      留给接缝配对逻辑单独处理（纯几何，0 额外 OCR）。
- [x] `PaddleOcrBlockMerger`：拼接图**内部切缝**（`topLimit/bottomLimit`）也作为断点：
      跨缝两块不并段、贴缝半行单独成组；`LocalTextDetector` 新增带 seam 参数的
      `detect`，网页漫画链路把两条缝传进 Paddle（纯几何，0 额外 OCR）。
- [x] `BubbleColorExtractor`：`bgType=solid` 时背景色改为从**气泡容器内边带**采样
      （容器框内缩 `max(8px, 8%)`、排除文字框、采样上限 2048）；边距/样本不足时
      回退现有文字框环。墨色仍从文字框采，不改变文字色规则。
- [x] `BubbleColors` / `BubbleBackground` 带采样数；`sampled_colors` 日志追加 `n=ink/bg`，
      下次偏色能一眼判断是不是采样太少。
- [x] OCR 近似变体去重：`MlKitTiledBlockMerger` / `PaddleOcrBlockMerger` 对
      「文本高相似 + 框强重叠」的同一句两版只保留更可信的一份（现场
      `pageHash ca9603cd…`：正确两行版 + 错字单行版被拼成一句，译文重复两遍）。
- [x] 单测、构建、装机；真机复测项写入 `HumanTODO.md`。

### 三、为什么不会拖慢

- 接缝切线：纯几何判断，微秒级。
- 容器边带底色：只在 `solid` 气泡上多扫一个**有上限**的边带（≤8192 像素），
  不新增 Bitmap 解码、不新增 OCR/翻译请求；预计 <10ms/页。
- 采样数字段：复用已有循环，≈0。

### 四、实现细节

- `PaddleOcrBlockMerger.isEdgeCutLine`：容差 `max(2px, min(4px, 6% 行高))`；
  贴边行单独成组，且已含贴边行的组不再吸收普通行。
- `PaddleOcrBlockMerger.crossesSeam`：两块中心分处 `seamTopPx/seamBottomPx` 两侧时
  不并段；`isEdgeCutLine` 同时识别「跨缝/贴缝」的半行。
- `LocalTextDetector.detect(bitmap, lang, seamTopPx, seamBottomPx)`：默认忽略；
  `PaddleOcrLocalTextDetector` 透传到 `PaddleOcrBlockMerger`；`WebtoonImageTranslator`
  传入 `topLimit/bottomLimit`。
- `BubbleColorExtractor.solidBackgroundBandBoxes`：纯函数计算
  `[bandL, bandT, bandR, bandB, textL, textT, textR, textB]`；边带可用面积 <64px² 回退。
- `sampleSolidBackgroundBand`：按边带面积开方取步长，样本上限 2048；仍用 4bit 众数桶 +
  桶内均值 + 一致率。
- `sampled_colors` / `bubble_colors` 日志格式：`b0=#文字色/#底色(n=墨色样本/底色样本)`。
- `OcrTextSimilarity`（新增，core-translate）：归一化 Levenshtein；长度差 >30% 直接跳过，
  相似度 ≥0.80 才判近似。
- `MlKitTiledBlockMerger`：跨块/同块都做近似变体去重；要求横纵重叠 ≥0.55/0.50；
  保留行数更多 > 文本换行结构与 lineCount 更一致 > 面积更大。
- `MlKitLocalTextDetector`：短图（单趟、无分块）也过同一个合并器，覆盖
  「完整多行块 + 近似单行块」的单趟重复；带 seam 的 4 参检测用
  `MlKitSeamSplitter` 按 `lineBoxes` 把跨缝段落拆成缝上/缝下两块（不重新 OCR）。
- `PaddleOcrBlockMerger`：合并前先做同样的近似变体去重；保留行数更多 >
  文本换行结构更一致 > 置信度更高 > 文本更长 > 面积更大。两条路径都只动
  「几乎同框」的块，不碰独立气泡。
- **2026-11-01 用户裁定（C）**：不再按「共享气泡容器」合并 region。现场
  `3d15f3f7` / `8b81a41d` 是**同一个气泡框里故意错位的两段**，分开翻译才对；
  `mergeSharedContainerRegions` 已回退，只保留基于文本续行 + 几何的
  `mergeOutsideContinuationsIntoBubbles`。

### 五、验证

- `PaddleOcrBlockMergerTest`：贴底边/顶边的行不并入相邻段；正常两行段落仍合并；
  近似重复变体只留正确两行版；不同文本、不重叠的块保留。
- `MlKitTiledBlockMergerTest`：跨块/同块近似变体去重、不同文本高重叠保留、
  原有同块同文本低 IoU 行为不变。
- `MlKitSeamSplitterTest`：跨缝段落按 lineBoxes 拆开；同侧不拆；行数/文本不匹配时原样保留。
- `BubbleColorRulesTest`：容器边带框计算（正常/文字框几乎填满容器两种）。
- `:core-overlay:testDebugUnitTest` 64 条、`:core-translate:testDebugUnitTest` 234 条、
  `:app:testDebugUnitTest` 344 条，0 失败；`:app:assembleDebug` 通过并装机（01:53）。
- 真机：看接缝处半行是否还重复/漏翻；看纯色气泡文字色/盖板色是否更稳；
  `sampled_colors` 里应出现 `n=`。

### 六、边界

- 本轮“贴边”同时覆盖**图像上/下边**和**拼接图内部切缝**：
  - Paddle：`topLimit/bottomLimit` 传进 `LocalTextDetector` → `PaddleOcrBlockMerger`，
    跨缝两块不并段、贴缝半行单独成组。
  - ML Kit：`MlKitSeamSplitter` 用 `lineBoxes` 把跨缝段落按行拆成缝上/缝下两块（不重新 OCR）。
- 拆不了就原样保留：ML Kit 没有 `lineBoxes`，或 `text.lines()` 行数与 `lineBoxes` 不一致时，
  不猜文本（避免把一句拆坏），这类现场仍依赖 planner + 接缝配对。
- 容器边带只对 `bgType=solid` 生效；旁白/复杂背景完全走原路径。
- **同气泡错位两段不合并**（用户 2026-11-01 裁定）：`3d15f3f7` / `8b81a41d` 这类
  「一个气泡框里故意分开的两段」保持分开；不再用共享容器规则合并 region。
- 采样数只用于诊断，不参与判定。

## 67. 用户 2026-10-31：颜色偶发不准 + 合并不对（同句拆两块 / 气泡旁一行并进台词）

### 一、需求

用户反馈「好像没有文字颜色采样？还是规则比插件弱。总之有的时候颜色会不对」，以及
「除了采样颜色，还有合并规则」：一是同一句被拆成两块分别翻译；二是气泡框旁边的一行字
被并进气泡台词。

### 二、颜色：不是没采样，是采样密度问题

`BubbleColorExtractor` 的判定规则与插件 `bubble-colors.js` 逐条对齐（对比度 ≥4.5 或
色度 ≥40 保留原色；白描边守卫），还多了 `originalHadOutline`。真正的两个实现问题：

1. **墨色步长写错**：`step = 面积 / MAX_INK_SAMPLES`，实际采样数 ≈ `MAX² / 面积`
   （640×420 的框只剩几十个墨色样本；合成图实测深蓝 `#143C6E` 被采成 `#42628A`）。
   改为 `step = ceil(sqrt(面积 / 上限))`，小框仍逐像素。
2. **外圈底色超上限时截断**：旧实现先采上/下边、再采左/右边，超 8192 直接丢弃 →
   大框只剩上边一条，底色被上边框/相邻画面带偏。改为按固定间隔对整条环均匀抽样。

规则本身未动（避免把正常黑字判成彩字）。`BubbleColorRulesTest` 新增 2 条采样密度锁；
`:core-overlay:testDebugUnitTest` 62 条通过。

### 三、合并：两条规则（`BubbleFirstRegionPlanner`）

1. **合并少了（气泡内 + 气泡外续行）**：参考项目的行聚类在容器归属之前，且
   `areLocalPaddleRegionsCompatible` 对「一边没有容器」直接判兼容。新增
   `mergeOutsideContinuationsIntoBubbles`：气泡内最后一块以逗号/省略号收尾、气泡外
   下一块在正下方（垂直重叠 ≤0.1 行高、间隙 ≤1 行高）、且 `OcrBlockMergeRules`
   判对齐 → 收编进气泡并扩区域，再翻译成一句。
2. **合并多了（气泡旁一行）**：`matchScore` 收严到参考项目
   `find_best_visual_region` 口径 —— 中心在区域内还要 ≥18% 覆盖率；中心在外必须 ≥55%
   （旧实现 center inside 不看覆盖率、或 18% 就收编）。OpenCV 区域框带
   `max(6px, 6%)` 外扩，归属前先收掉一半；续行收编也要求外块真的在下方。

**未做**：两个**实底**气泡之间的同一句（真机 `표시된 차원 속 기존의 존재 중,` +
`'지오'에 해당하는 대상을 '적합자'라고 명명`）仍分开。插件段落规则在这组几何上
（中心距大、横向重叠 20% <35%）也会拒绝；强行合并可能把两个角色的台词并掉。
若确认是两个 caption 容器，再单独加「双实底 caption 续句」类型。

### 四、验证

- `:app:testDebugUnitTest` 344 条、`:core-overlay:testDebugUnitTest` 62 条，0 失败；
  新增 planner 单测覆盖：气泡外续行收编、气泡旁一行不并、OpenCV 外扩环、续行标点缺失。
- `:app:assembleDebug` 通过并装机（23:59 左右；装机前设备短暂断开一次）。
- 新增排障日志 `bubble_continuation_merge merged=N`、`bubble_first_texts 原文@x,y`；
  颜色问题仍看 `sampled_colors`。
- 真机复测清单见 `HumanTODO.md`。

## 66. 用户 2026-10-31：翻译历史区分网页文字/漫画图片 + 按页折叠

### 一、需求

网页翻译记录太多，找一条漫画/图片译文要划很久；希望两种来源分开，或把「按页」记录折叠。

### 二、改动

- `core-store/SentenceSource.kt`（新增）：`WEBPAGE_TEXT` = `originPageHash` 为
  `webpage-text` / `webpage-text:*`；其余（真实页面哈希、截图、旧数据）归 `IMAGE`。
  纯函数，不新增持久化字段，旧 JSON 直接可分类。
- `app/SentencesScreen.kt`：
  - 搜索框下加来源筛选 `全部 N / 网页文字 N / 漫画/图片 N`（带计数、可横向滚动）；
  - 按句行 meta 显示来源大类 + 站点（「网页文字 · lezhin.com」/「漫画/图片 · …」/「截图」）；
  - 按页卡片头改成 `来源 · N 句 · 时间`；
  - 卡片可折叠：点标题收起/展开，左侧小勾只选中本页；>40 句默认收起；
  - 右上「收起全部 / 展开全部」；切筛选回顶部并清空跨筛选选择。
- `app/EmbeddedBrowserScreen.kt`：每次网页文字翻译生成 `webpage-text:<时间戳>`，
  以后每次会话单独成卡，不再把所有网页句子并成一个巨型组。
- **性能修复（同日追加）**：第一版把整页句子塞进卡片头一个 LazyColumn item 的 `Column`，
  686 句展开时一次组合 686 个 `SentenceRow`，导致折叠/展开卡顿。现在改成
  「卡片头 item + 句子行 `itemsIndexed`」，边框用 `drawBehind` 逐项画；
  展开后只有可视区附近的行被组合，686 句组展开/收起 300ms 内完成；真机 705 句 + 66 句组同样即时。

### 三、验证

- 模拟器 Pixel_8 + 真机 2845 条缓存：全部 2845 / 网页文字 690 / 漫画图片 2155；
  两个筛选、按句来源、按页卡片头、7 句普通页展开、686 句旧网页组默认收起、
  「收起全部/展开全部」、选中本页均正常。
- `core-store` 162 条（新增 `SentenceSourceTest` 5 条）/ `app` 339 条，0 失败；
  `:app:assembleDebug` 通过并装机（22:52）。
- 真机复测清单见 `HumanTODO.md`。

### 四、边界

- 旧网页记录没有会话 id，仍是一个 686 句的大组；默认收起 + 筛选可避开，无法按旧会话拆。
- 该大组点「选中本页」会选中全部 686 句，「作废本页」会一次删掉整组缓存（原有行为）。

## 65. 用户 2026-10-31：最新翻译页原文/译文错位（页面上下文 + 缓存命中导致整批错一位）

### 一、真机数据

最新页（`pageHash=c1e51da30080…`，22:11:17，共 8 句）第 4 句 `으음` 命中句子缓存
（`으음...` → `嗯……`，COMPACT，`hitCount=1`），本批只送 7 句。模型返回的 7 条译文
却是整页前 7 句的译文；`normalizeTranslationList` 对无序号纯数组只校验长度，
7 == 7 就按下标回填，导致第 4 句之后整体错一位：

- `덮어둔 비닐…` 拿到 `嗯……`
- `동` 拿到 `看来盖着的塑料膜包得有点马虎……`
- `또 뭐가 문제래요?` 拿到 `咚`
- `그때도 멀쩡했구만 는` 拿到 `又说什么有问题了？`

### 二、根因（三处叠加）

1. `PageTranslationResolver`：`pageContext` 是整页 8 句，`missing` 跳过了缓存命中句，
   输入在页面顺序上**不连续**；
2. `OpenAiVisionClient.buildTranslatePrompt`：上下文用 `[1]..[8]` 编号，
   `INPUT_TEXTS_JSON` 是裸字符串数组，模型把「上下文前 7 行」当成本批输入；
3. `normalizeTranslationList`：纯数组无序号时按位置回填，长度相同就静默接受。

### 三、修复

- 输入改为 `[{"i":0,"text":"..."}, ...]`，模型复制 `i`，不再自己数序号；
- 上下文标号改为 `[C1]..[Cn]`，并写明「C1..Cn 不是输入序号」；
- 生产链路 `requireExplicitIndex=true`：纯数组、越界序号、重复序号一律 `parseFailed`，
  交给拆批/重试；宁可显示原文，也不把错位译文写进缓存；
- 新增 `VisionClient: translate_parse count=… indexed=… failed=… reason=…` 日志。

### 四、验证与残留

- `OpenAiVisionClientTest` 23 条 / `TranslatePromptTest` 8 条全过；
  `:app:assembleDebug` 通过并装机。
- **已写坏的 4 条缓存不会自动修复**：需在「翻译历史 → 按页 → 作废本页」后重翻。
- 复测步骤已写入 `HumanTODO.md`。

## 64. 用户 2026-10-30：适配 OpenCode Go 套餐（2026-10-30）

用户订阅了 [OpenCode Go](https://opencode.ai/console/go)，要求把 Go 作为云端翻译/OCR 厂商接进 App。
参考文档：`https://opencode.ai/v2/docs/console/api/inference`、`/v2/docs/console/harnesses#base-urls`、`/v2/docs/console/go`。

### 一、Go 与普通 OpenAI 兼容端点的差异

- **Base URL 分两段**：Go 的 OpenAI Chat Completions 是
  `https://opencode.ai/inference/go/openai/v1/chat/completions`；
  模型列表却是 `https://opencode.ai/inference/go/v1/models`（少一段 `/openai`）。
  旧 `https://opencode.ai/zen/go/v1` 仍可用，两份地址都按 `opencode.ai` 主机识别。
- **客户端身份**：Go 要求自带 User-Agent（不能是 `okhttp/x.y.z` 这类通用库名），
  并给每个会话带稳定的 `x-opencode-session`；缺会话头会影响路由/提示词缓存。
- **模型协议不统一**：同一个 Go Key 下，DeepSeek/GLM/Kimi/MiMo 等原生走 Chat Completions，
  GPT/Grok 走 Responses，Claude/Qwen/MiniMax 走 Anthropic Messages。
  本 App 只会发 Chat Completions，必须把后两类从模型列表里过滤掉，否则选中即失败。
- **思考开关**：Go 的 DeepSeek 中继接受 `thinking:{"type":"disabled"}` 关闭思考；
  反而 `reasoning_effort` 与 `reasoning_content` 回放组合会 400（社区已复现）。
  因此复用现有 GLM/DeepSeek 的 `thinking.type` 方言，不新增字段。

### 二、改动

- `core-store/AiProvider.kt`：新增 `OPENCODE_GO`（label「OpenCode Go」，
  base URL `https://opencode.ai/inference/go/openai/v1`，默认模型 `deepseek-v4.1-flash`，
  `supportsThinking=true`）。选完厂商自动带出地址/模型，用户只需粘 Console API Key。
  默认模型同时支持文本与图片输入（1M 上下文），翻译与「多模态重读」都能直接用。
- `core-translate/OpenCodeGoSupport.kt`（新增，纯逻辑 + OkHttp，可 JVM 单测）：
  - `applyHeaders`：仅对 `opencode.ai` 请求补 `User-Agent: manga-translator/1.0`
    与进程级稳定 `x-opencode-session: ses_<uuid>`，不把会话头泄漏给其它厂商；
  - `modelsEndpoint`：Go 的模型列表统一改写到 `/inference/go/v1/models`，
    其它厂商保持 `<baseUrl>/models`；
  - `isChatCompletionsModel`：模型元数据带 `api` 字段时只保留 `chat-completions`
    原生模型（无 `api` 字段的厂商维持全部返回）。
- `core-translate/OpenAiVisionClient.kt`：`executeRequest` 与 `fetchAvailableModels`
  接入上述头/地址/过滤；请求体不变。
- `ThinkingSupport`：`PROVIDER_IDS` / `THINKING_TYPE_PROVIDERS` 加入 `opencode-go`
  （与 `AiProvider.supportsThinking` 由一致性测试钉住）。

### 三、验证

- 新增 `OpenCodeGoSupportTest` 5 条（主机匹配/防伪域名、models 地址改写、头只发给
  opencode.ai、会话 ID 稳定且 `ses_` 前缀、协议过滤）；`ThinkingSupportTest` 扩到
  `opencode-go`；`OpenCodeGoProviderConsistencyTest` 钉住预设 base URL/默认模型。
- `:core-translate:testDebugUnitTest`、`:core-store:testDebugUnitTest`、
  `:app:testDebugUnitTest` 全绿；`:app:compileDebugKotlin` 通过。
- 实测公开端点：`GET https://opencode.ai/zen/go/v1/models` 返回 28 个模型；
  其中 11 个（Grok/GPT/Claude/Gemini/Muse/Qwen/MiniMax 等）不是 Chat Completions，
  会被过滤，剩 17 个可选；`deepseek-v4.1-flash` 的 `api` 为 `chat-completions`，且
  `modalities.input` 含 `image/jpeg`/`image/png`，默认模型可用于视觉 OCR。
- **待人工**：用真实 Go Key 在 App 里新建配置 → 获取模型列表 → 翻一页 + 跑一次
  多模态重读，确认计费走 Go、返回 200；真机/模拟器复测清单见 `HumanTODO.md` 2026-10-30。

### 四、注意

- Go 官方写明该订阅面向「coding agents」并会监控异常流量；本 App 已按文档补齐
  UA/会话头，但漫画翻译不属于典型编码流量，若后续被限流需改用普通 OpenAI 兼容厂商。
- Go 的免费模型仅限 OpenCode 客户端内使用，外部客户端会 403；默认选的是付费模型，
  但模型列表里的 `*-free` 仍可能被手动选中而失败（后续如需可再加 `*-free` 过滤）。

## 63. 用户 2026-10-27：术语导入「不知道放什么 + 文件列表全是不相关文件」—— 粘贴/示例/格式识别（2026-10-27）

用户三条诉求：①选文件时排除不符合的文件；②允许直接粘贴 JSON / Markdown；③给出格式示例。

改动：
- **文件选择**：`OpenDocument` 的 MIME 过滤收窄到 JSON / CSV / Markdown / TXT 文本类型；选后仍按扩展名 + 内容双重校验。
  部分机型/模拟器的文件管理器不遵守 MIME 过滤（Downloads 根目录仍显示图片/PDF），应用侧至少保证不会把非术语文件导进来。
- **导入入口** `GlossaryImportDialog`（app）：同一个居中弹窗里提供「选择文件」+ 多行粘贴框 + 实时识别状态
  （已识别：Markdown · 2 条术语）+ Markdown / JSON / CSV 三份示例 + 「填入 Markdown 示例」。
- **格式识别** `GlossaryTextImport`（core-store 纯函数）：
  - JSON：`{"glossary":[...]}` / `{"entries":[...]}` / `{"terms":[...]}` / 裸数组 / 数组套数组 /
    `{"Eren":"艾伦"}` 键值对 / 单条对象；字段别名 source/src/term/原文 + target/tgt/translation/译文。
  - Markdown：`| 原文 | 译文 |` + 分隔行；无分隔行时按表头关键字识别；支持代码围栏、`\|` 转义、多余列。
  - CSV：沿用现有解析，但识别时要求「有表头」或「至少两行且列数一致」——
    事故：`notes.txt` 里一句 `just a plain note, no glossary here` 曾被当成 1 条 CSV 术语。
- **文件解码** `GlossaryTextDecoding`：UTF-8（含 BOM）优先，失败回退 GBK（中文 Excel 导出的 CSV）。
- **导入确认框**：显示「已识别：格式 · N 条术语」，按钮改「创建并导入」；导入结果为 0 条时删掉刚建的空表并提示。
- 日志（TAG `MainActivityMT`）：`glossary_import_file/text`（format/terms）、`glossary_import done`（added/skipped）、
  `rejected reason=extension/no_terms`。

验证：
- `:core-store:testDebugUnitTest` 新增 `GlossaryTextImportTest`（30+ 条）与 `GlossaryTextDecodingTest` 4 条；`:app:testDebugUnitTest` 全绿。
- emulator-5554 实测：
  - 粘贴 Markdown 示例 → 2 条 → 新表「粘贴的术语」；
  - 文件 `glossary-test.json` → JSON 2 条；`glossary-test.csv` → CSV 2 条；
  - GBK 编码 `glossary-gbk.csv` → 1 条「测试 → 测试值」（中文不乱码）；
  - `notes.txt`（一句带逗号说明）→ 拒绝 `reason=no_terms`；
  - 图片等非文本文件在系统选择器里不可选（MIME 过滤），选后也有扩展名兜底。
真机复测清单见 `HumanTODO.md` 2026-10-27「术语表导入增强」。

## 62. 用户 2026-10-27：「无法添加术语」—— 填完点「添加术语」反而清空草稿（2026-10-27）

用户反馈术语表详情页加不了术语。模拟器（emulator-5554）按原路径复现：
术语表 → 打开 `jj` → 「添加术语」→ 输入 `Mikasa` → 点最显眼的「添加术语」。

根因：表单展开后底部按钮**仍然叫「添加术语」**，点击逻辑是「重置草稿并保持展开」，
真正保存只有键盘完成键；用户按这个按钮 = 输入被清空，表现就是“加不进去”。

改动：
- `GlossaryScreen.kt`：新增术语改为**居中弹窗**（原文 / 译文 + 保存 / 取消），保存动作与「添加术语」入口分开；
  提交统一走 `submitAdd()`；空原文 / 空译文 / 重复原文就地红字提示，弹窗不再静默关闭。
- 弹窗展开时自动聚焦「原文」并弹出键盘；系统返回键先收起弹窗（不退出详情）。
- 成功后清空搜索词，避免新条目被当前过滤条件藏起来（看起来像没加上）。
- 纯判定抽到 `GlossaryAddPolicy`（`app/.../GlossaryAddPolicy.kt`），口径与仓库 `add()` 一致：
  trim 后比较、区分大小写。

验证：`./gradlew :app:testDebugUnitTest` 通过（新增 `GlossaryAddPolicyTest` 6 条）；
`installDebug` 到 emulator-5554 实测：
1. 填 `Mikasa` / `MikasaCN` 后点弹窗「保存」→ 落库 `revision=2`、列表立即出现；
2. 空表单点保存 → 红字「请填写原文」、弹窗保持展开；
3. 重复原文 → 红字提示、仓库未被改写；
4. 「取消」收起弹窗，不产生条目。
真机复测清单见 `HumanTODO.md` 2026-10-27。

## 61. 接缝处理参考插件：分阶段实施清单（2026-10-27）

把 Android 接缝处理和 `C:\homework\translator` 的 canonical/seam 实现对比后，确定分 5 阶段移植；
完整 prompt、公共上下文与验收清单见 `docs/SEAM_IMPROVEMENT_PROMPTS.md`。

- 阶段 1（已整理成可直接粘贴的 prompt）：多碎片成组 / 同容器例外 / 高字例外 / 容器轮廓跨缝；
  纯几何，不新增 OCR，识别速度不变，整体速度不变或略快。
- 阶段 2：每页 span 的 `hasTextPixels` 三态 + text/cover 分离，解决空壳盖板/多擦。
- 阶段 3：`SeamPairState` + 双页边缘证据回退，补强短句/OCR 变体的晚邻接。
- 阶段 4：接缝清理图从复合带单独生成，解决接缝纹理不一致；会多一次 inpaint，需缓存。
- 阶段 5：独立接缝 OCR + primary/standby；**会增加识别耗时**，必须按需、默认关闭、先 A/B。

注意：工作区当前已有其他未提交修改；本条目只新增文档与索引，不要顺手提交。

## 60. 用户 2026-10-23：「不知道最新的修改有没有改过来」—— 分块并行已装机 + 翻页立即重排（2026-10-23）

用户追问上一轮「翻译变慢 / 下一页没提前翻」的修复是否生效。先核对运行态，再补掉
§59 没覆盖到的那一半根因。

### 一、核对「最新修改」是否已经在手机上

- 代码：§59 的块级并行在工作区里（`PaddleOcrLocalTextDetector` / `MlKitLocalTextDetector`），
  不是只写在文档里。
- 安装：`app-debug.apk` 构建于 **2026-10-22 23:21**（晚于源码 23:14/23:15），
  真机 `lastUpdateTime=2026-10-23 00:17` —— **最新包已经装上**。
- 但真机日志被 HONOR 限制/滚动很快，无法从 logcat 回放上一次会话的耗时；只能由用户复测。

### 二、§59 没覆盖到的根因：旧扫描快照把新图挡在队列外

§59 只降低了**单页检测耗时**，没有改变「一张一张、按扫描快照顺序处理」的调度：

- 外层 `while` 每轮扫一次页面，拿到 `images` 快照后，**整批**处理完才重扫；
- 懒加载阅读器的新图是用户往下翻时才挂出来的 —— 它们不在旧快照里；
- 于是用户已经看到第 N+1 页加载完成，程序还在按旧顺序翻前面的图，
  必须等整批结束才把第 N+1 页排进来。

这正是「并没有提前翻译下面已经加载完成的页，先停留挺久才开始」的另一半原因。

### 三、修复：处理每张图后检测滚动，变了就立即重扫重排

- `BrowserScanScript.SCAN_JS` payload 新增 `sy`（扫描时的 `window.scrollY`）；
  `ScanResult.scrollY` 解析它（旧脚本没有 `sy` → -1，保持旧行为）。
- 会话每处理完一张图（loading 摘掉后）读一次当前滚动位置：
  与 `sy` 相差 **≥160px** 就 `batch_reanchor` 结束本批，`continue` 回外层
  → 立即重扫 → `BrowserImageOrder.rotateToReadingAnchor` 按新阅读锚点重排。
- 判据抽成纯逻辑 `BrowserImageOrder.shouldReanchor`：上下翻都算；旧脚本/读取失败
  一律不重排；阈值至少 1px，防退化成每张图都重扫。
- 日志：`batch_reanchor reason=scroll from=… to=… delta=… processed=N/M`。
- 无滚动时**不增加任何额外扫描**，行为与旧版一致。

### 四、验证

- 新增 `BrowserImageOrderTest` 3 条（阈值边界/旧脚本禁用/非法阈值）；
  `BrowserScanScriptTest` 1 条（payload 必须带 `sy`）。
- `:core-translate:testDebugUnitTest` + `:app:testDebugUnitTest` 全绿；
  `:app:assembleDebug` 通过并安装真机（见 HumanTODO 2026-10-23 轮）。
- 真机效果待用户复测：往下翻页时 `batch_reanchor` 应紧跟在上一张 `scene_ok` 后出现，
  随后先处理眼前的图；长条页 `det_tiled totalMs` 应小于 `tileMs` 之和。

## 59. 用户 2026-10-22：「不知道改了什么，翻译速度变慢了」—— 分块检测串行 ×3 → 块级并行（2026-10-22）

用户报：翻译变慢；具体是「翻到某一页时并没有提前翻译下一页，先停留挺久后才开始翻译」，
并指出是**之前针对截页问题的修改**引入的、且「并没有修改好」。

### 一、定位

- 逐条排除本轮改动（历史页加载态 / 上限文案 / 常量可见性）——都不在翻译主链路。
- 锁定 §54/§55 的「长条图分块检测」（`a3e5839` Paddle / `ba636c5` ML Kit）：
  长宽比 ≥ 2 的长条几乎每页命中闸门，沿长边切 2~3 块、**串行**逐块跑检测 →
  检测耗时最多 ×3。管线又是串行逐张处理，循环追不上阅读速度 →
  表现正是「到下一页时还没提前翻完、干等几秒才开始」。
- 次要因素（老设计，未动）：当前页是扫到的最后一张时轮询等待下一张图出现
  （最多 ~4.2s，`NEXT_PAGE_WAIT_ROUNDS=6 × 700ms`）；识别前串行预取下一张图
  （下载+解码在关键路径上）。日志盲区：等待轮数无打点。

### 二、修复（两全：保留分块精度 + 找回速度）

分块本身不动（单字防漏检仍生效），把「块间串行」改成「块间并行」：

- `PaddleOcrLocalTextDetector.runDetTiled`：裁块后按块提交 `recPool` 并发跑
  `runDetPass`（`OrtSession.run` 官方线程安全，与 2026-09-15 框级识别并行同一依据）；
  **按块序**收齐后再做坐标映射 + IoU 去重 —— 输出与串行版逐位一致。
  超时 `DET_TILE_TIMEOUT_MS=60s`，超时只丢该块（`paddle_det_tile_fail`）。
- `MlKitLocalTextDetector.detectTiled`：同样并行化（ML Kit `process()` 为 Task 异步接口、
  同一 client 支持并发提交）；按块序收齐合并。超时 `TILE_AWAIT_TIMEOUT_MS=30s`
  （`mlkit_det_tile_fail`）；`Tasks.await` 8s→15s（并行共享 CPU 后避免低端机误判超时丢字）。
- 两条日志补 `totalMs=` / `tileMs=`（`det_tiled` / `mlkit_det_tiled`），真机上可直接量化收益。

### 三、验证

- `:core-translate:testDebugUnitTest` 全绿（含 `PaddleDetectionTilingTest` / `MlKitTiledBlockMergerTest`），
  `:app:compileDebugKotlin` 通过；合并逻辑未改（顺序保持块序），预期输出与串行一致。
- 真机收益待测（HumanTODO §59）：长条页应恢复接近单趟检测的速度；
  若 `tileMs` 显示三块明显互相拖慢，再考虑给 det 会话降 intra-op 线程数。

## 58. 用户 2026-10-19：三行韩文被读成 3→1→2 / 下面一句分成两块 —— Paddle 多行框逐行重排（2026-10-19）

用户报：①「下面那一句没有完全合并，它是分为了两块；交界处的有一块文字被合并到上面和下面都有了」；
②「历史记录里文字不是从上到下合并的，『못된 / 아이는 / 벌받아』被读成第三行、第一行、第二行，
所以翻成『角受罚没出息的孩子』」。

### 一、历史记录实证

同一页 `pageHash c731998c…` 的历史里能看到多次 OCR 结果：

```
h1792331576617  orig = "아이는\n벌받아"        （只有第 2、3 行，第 1 行漏掉）
h1792332179779  orig = "뿔받하못된아이는"       （第 3 行 → 第 1 行 → 第 2 行）
h1792337992178  orig = "뿔받하못된아이는"
h1792340909264  orig = "뿔받하못된아이는"
```

翻译模型只是照这个顺序翻，所以出现「角受罚没出息的孩子」。根因在 **Paddle 检测框把三行框成了一个 crop**，
`recognizeQuad` 只跑一次整框 rec，模型返回顺序不受控；`TextBlock.lineCount` 仍写 1，
后续排字/合并也拿不到真实行数。

### 二、修复

- 新增 `core-translate/PaddleTextLineSplitter.kt`（纯逻辑）：
  - 以整张 crop 的亮度中位数为背景，逐行统计偏离像素 → 墨迹投影（深底浅字/浅底深字都成立）；
  - 连续墨迹行成带，合并小间隙，丢掉描边/噪点碎片；2~6 行才切，单行/复杂排版返回空。
- `PaddleOcrLocalTextDetector.recognizeSplitLines`：
  - 只对横排、非竖排 crop、`allowLineSplit` 模式生效（均衡/质量开启，快速模式关闭）；
  - 按投影切行 → 每行单独 rec → 按 top 从上到下拼回；
  - 任一行失败 / 切分后字数少于整框 60% / 质量闸门不过 → 保留整框结果（旧行为）；
  - 整框 rec 为空但逐行成功时用逐行结果；
  - 填充 `lineCount` 与 `lineBoxes`（原图像素），后续字号/气泡归属直接受益；
  - 日志 `paddle_line_split quad_idx=… lines=… text=…`。
- 新增 `PaddleTextLineSplitterTest` +6（深底/浅底投影、三行顺序、间隙合并、描边过滤、
  均匀行空结果、上下限）。

### 三、验证

- 逐行实验版曾 `testDebugUnitTest` **695 通过 / 0 失败**（core-translate 194）；
  回退后当前为 **689 通过 / 0 失败**（core-translate 188），JS 验收 **240/240**。
- `:app:assembleDebug` 通过，已装 AN3GUT4A22006400。
- 真机复测（待用户）：重新打开这一话 → 点球重翻；历史里应看到
  `못된…아이는…벌받아` 的顺序，译文应接近「坏孩子要受罚」。
- 快速模式仍不切行（速度优先）；均衡/质量模式生效。

### 四、2026-10-19 回退（用户：识别越来越慢 + 出现「ii」）

- 逐行投影 + 二次 det + 逐行 rec 的实验**整体回退**：
  - `PaddleOcrLocalTextDetector` 恢复「单框一次 rec」，删除 `recognizeSplitLines` /
    `LineSplitResult` / 行 det / 调试落盘；
  - `PaddleTextLineSplitter.kt` 及其单测删除；
  - `SpeedModeConfig.allowLineSplit` 与 `LINE_SPLIT_*` 常量删除。
- 原因：真机上 ①仍出现 3→1→2；②有一版多出「ii」一行；③多行框多跑 det/rec，识别明显变慢。
- 当前结论：`3→1→2` 是 **Paddle mobile det** 的检测/行框问题；参考项目用的是
  `PP-OCRv5_server_det + split_multiline`，不是同一套模型。要修需要独立行检测/server det，
  不能靠当前 mobile det 上叠投影/二次 rec，否则只会更慢。
- 保留：竖排 ±90° 不旋转、盖板高度修正、页面上下文 A。
- 验证：回退后全模块测试通过（app 293 / core-translate 188 / core-store 113 /
  core-overlay 60 / core-capture 35 = 689），JS 240/240；APK 已重装，速度恢复单次识别。

### 五、未做 / 下一轮

1. **接缝重复**（同一行上下都有）：行序修好后，如果仍出现，下一步读活页面的
   seam root / 两张相邻图的气泡，确认是 `SeamBubbleMerger` 没合并、还是
   `suppressSeamHalves` 只摘掉了一半。优先做“行级文本 + 行几何”去重。
2. 如果三行仍被拆成两块：说明 Paddle 检测返回了**两个 quad**，逐行切分管不到跨 quad；
   需要在 `PaddleOcrBlockMerger` / `BubbleFirstRegionPlanner` 里按行框把同一气泡的
   上下块并回来。
3. 多行框多跑 N 次 rec，均衡/质量模式单张耗时会增加（当前未量化）；真机如果明显变慢，
   再按“行数/置信度”收紧闸门。

## 57. 用户 2026-10-18：竖排/多行盖板下面露原文 + 翻译上下文（A）——盖板钳制误伤真机实证（2026-10-18）

用户报两条：①「韩漫里竖排的文字，很容易下面没有背景覆盖，挡不住原文」；
②「漫画翻译不太流畅，是不是需要上下文」→ 用户选 **A（页面级上下文）**，翻译引擎 DeepSeek API。

### 一、真机取证（AN3GUT4A22006400，HONOR MAA-AN10 / Android 16）

这台机器的系统 logcat 受限（`adb logcat -g` 显示 main buffer `0 B readable`，`ink_tilt`
抓不到）。debug 包 WebView 开了 `setWebContentsDebuggingEnabled`，改用 CDP 直接读活页面 DOM
（`adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>` + `scripts/cdp-eval.mjs`）：

```
mt185（Kakao 760x1000，3 行韩文「角受罚/没出息/的孩子」）：
  cover  x=32.6  y=19.2  w=36.43 h=35.0   (%)   ← 正好是 35% 上限
  text   x=33.91 y=20.2  w=33.8  h=39.79  (%)   ← 文字层多出 4.79%
  dataset.sourceLineCount=1

竖排接缝层 mt197|mt198（「哦哦好可怕呀海神发怒了」）：
  cover  h=31.17% of band
  text   h=99.46% of band, mt-jp-vertical, sourceLineCount=1
```

结论：不是 OCR 没读到（文字层已经包含最后一行），是 §52 的
`BubblePlausibility.clampCoverHeight` 对所有气泡套 35%/60%：
竖排固定 `sourceLineCount=1` → 35%；`mt185` 的 3 行被检测器报成 1 行 → 也走 35%。
钳制只保上沿，下沿被切；接缝层的 cover 又来自被钳过的 owned 半块，所以竖排整列只盖了
31.17%。

### 二、修复

- **盖板钳制按方向/字形底修正**（`app/BubblePlausibility.kt`）：
  - `clampCoverHeight(coverBox, lineCount, vertical, glyphBottomPercent)`；
  - 竖排不做 35%/60% 高度钳制（高度上限 100%）；
  - 横排仍钳，但下限 = 字形底 + 下沿外扩；`maxHeight = max(ratioCap, glyphFloor)`，
    正常盖板（字形框 + 外扩）永远不会被钳短；只有「盖板明显高于字形底」才触发安全网。
- **调用点**（`WebtoonImageTranslator.resolveFinalBubbles`）：传入 `vertical` 与
  `maskRectPercent.bottom + coverPadBottomPx`；`ink_tilt` 诊断新增
  `cover_kept=<h>% glyph_floor=<...>%`，下一轮可直接看是否被钳。
- **页面级上下文 A**（`app/PageTranslationResolver.kt` + `core-translate/OpenAiVisionClient.kt`）：
  - `pageContext` = 整页台词（含缓存命中句）；只翻未命中的，但上下文全给；
  - prompt 新增 `The full page, in reading order, is context only` 块，要求利用相邻句
    解代词/省略/称呼/语气，仍保持 1:1、不合并/不拆分；上限 80 行 / 6000 字符；
  - 新增「Prefer natural word order over literal translation」；
  - 日志 `translate_context page=… missing=… cached=… skipped=…`。
- **句子缓存版本**（`core-store/SentenceTranslationRepository.kt`）：`version=2`；
  版本不符整份丢弃一次，避免旧硬译永远命中、页面上下文只对新句子生效。
- **测试**：`BubblePlausibilityTest` +4（竖排高列不钳 / 3 行误报 1 行不钳 /
  字形底不被切 / 异常盖板仍钳）；`TranslatePromptTest` +3（上下文注入 / 整页==input 不重复 /
  上下文 80 行截断）。

### 三、验证

- 全模块 `testDebugUnitTest`：**689 通过 / 0 失败**
  （app 293 / core-translate 188 / core-store 113 / core-overlay 60 / core-capture 35）；
  JS 验收 `mt-overlay-acceptance.test.js` **240/240**。
- `:app:assembleDebug` 通过，已装 AN3GUT4A22006400（app-debug）。
- 真机安装后旧会话停止；用户手机当时锁屏，**待解锁复测**：
  - `mt185` 的 cover 应从 35.0% 变成约 40.2%（文字 39.79% + pad），底部韩文被盖住；
  - 竖排接缝层 cover 应从 31.17% 变成接近 99%（整列）。
- 本轮用 CDP 读 DOM 取证，**不需要真机 logcat**（HONOR 限制）；后续排障可复用
  `adb forward` + `scripts/cdp-eval.mjs`。

### 四、2026-10-18 用户复测「没完全解决」的追加修复

用户 23:41 再报，截图是「一行巨大横排中文压在竖排韩文上」。CDP 抓到三条新证据：

```
mt21|mt22 竖排接缝：
  rotation_deg=-82.6，writing-mode: vertical-rl，text rect 503.9x116.7
  → 竖排 writing-mode + 近乎 90° 的 CSS rotate，竖列被转成横跨画面的巨大横排
mt20|mt21 接缝：
  cover 仍只在 band 左侧（1.77%..98.2%），原文列右侧约 40px 落在带外
深色岩石上的清理图 patch：
  仍残留原韩文（擦字没擦净），盖板铺满也“透”出白字
```

修复（保留）：

- **竖排不再吃 ±90° 旋转**（`mt-overlay-renderer.js`）：`sanitizeRenderRotationDeg`
  增加 `vertical` 参数，竖排 |角度| ≥ 60° 直接归零；`applyAspectCorrectedTilt`
  对 `.mt-jp-vertical` 同样跳过。竖排方向由 `writing-mode` 表达，不再二次旋转。
- JS 验收 +3（竖排文字节点不旋转、`_sanitizeRenderRotationDeg` 的 vertical 分支）。

### 五、2026-10-19 用户裁定回退「右移 + 深色实底」

用户看到上一版（右移 + `flat_cover`）后截图：竖排中文变成一块**很大的纯黑矩形**，
压在人物脸上，明确说「为什么要右移，回退」。

已回退：

- `SeamBubbleGeometry` 的 `verticalShiftX` / `verticalBleedX` / `layoutRectForBand` /
  `coverBoxForBand` / `maskPolygonForBand` / `regionPolygonForBand`；
- `buildSeamBubble` 的 `forceFlatCover` / `flatCover`；
- `SeamBandGeometry` 的 `verticalLayoutHorizontalShiftPx` /
  `verticalLayoutHorizontalBleedPx` / `shouldForceFlatCoverForVertical` 及两条单测。

当前口径：

- 接缝竖排 cover/layout **仍用本半页 OCR 得到的框**，不做横向平移/外扩；
- 深色竖排不再强制实底，回到清理图纹理；
- **保留**竖排 ±90° 不旋转、盖板高度钳制修正、页面上下文 A。
- 代价：下半列横向错位时右侧可能少盖一点（之前灰带的状态），但不会再把人物脸
  涂成黑板。

- 验证：全模块 **689 通过 / 0 失败**（app 293 / core-translate 188 / core-store 113 /
  core-overlay 60 / core-capture 35）；JS 验收 **240/240**；已装真机。

### 六、未做 / 下一轮

1. 「竖排接缝右下角少盖一点」如果要继续修：优先用「每页各自的 cover segment」
   或「下半列自己的 OCR 框」，不要再整块右移/实底（已证明代价太大）。
2. 图 5 的「巨大横排」已按 `rotation` 修掉；若用户仍看到，优先查是否旧场景/旧包
   （重开页面应消失），再读 `mt-jp-vertical` / `rotationDeg` / 场景 root 数量。
3. 页面上下文目前取调用方 `bubbles` 顺序（浏览器链路文档序、截图链路 OCR 序）；
   跨页/跨切图的上下文还没做（需要会话级上一张台词缓存）。
4. 上下文只走云端（ML Kit/百度逐句引擎无提示词入口）；本地引擎的连贯性仍是引擎上限。

## 56. 用户 2026-10-16/17：「截图翻译后换回原文，再点悬浮球就无法翻译了」—— 截图翻译 = 首页同款一次性覆盖层（重设计，2026-10-17）

用户原话两段：「截图翻译后，点击换回原文再次点击悬浮球就好像无法进行翻译了。总之就是截图翻译和
悬浮球翻译模式冲突了。需要重新设计。」+「我之前的的想法是截图翻译和首页的启动服务的交互相同，
点击截图翻译，截图在整个屏幕上建立译文层，不过这是在应用内，所以不要权限，然后点击译文层任意一个
地方，译文层消失。」

### 一、现场复现（emulator-5554 + `pages.html`，改代码前先取证）

`adb logcat -s EmbeddedBrowser:V` 抓到的真实序列（旧包，即 §46 修完后的行为）：

```
17:27:02 shot_start url=lezhin.com/ko/comic/gods_will/7 dom_overlay=true
17:27:06 shot_ok mode=dom bubbles=7 cost=3471ms
17:27:11 shot_dismiss source=page_tap            ← 点屏幕 = 恢复原文（首页同款，用户要的）
17:27:13 shot_reshow mode=dom bubbles=7          ← 点球：**重放了同一张截图**（不是翻译！）
17:27:14 session_start token=12 mode=TRANSLATE
17:27:14 scan … shown=3                          ← 会话以为 3 张"已在屏上"，一张都不会重贴
```

`shot_reshow` 就是用户看到的「点球没翻译」：球没有开始翻译，只是把刚摘掉的同一张截图又贴了回来；
紧接着那次 `session_start` 又因为屏上状态与宿主记账对不上，一张都上不了屏（状态行却写着
「原文显示中 · 后台继续翻译」）。

### 二、根因（四条，全部有代码定位）

- **A 球被"旧快照"劫持**：`onPrimaryAction` 前置拦截「空闲 + 有截图结果 + 屏上无译文 →
  重发截图」并 `return`，**永远轮不到 START**；而截图结果既不过期也不让位。
  且重发贴在**捕获时的文档位置**，用户滚动后回看就在屏外 —— 看起来更是"点了没反应"。
- **B 重发不动 `viewMode`**：`reShowScreenshot` 只写 `hasRenderOnPage`/状态行；点屏幕恢复原文已把
  `viewMode` 拨成 ORIGINAL，于是随后的会话 `isViewVisible` 恒假 → `canPlace()` 恒假 →
  OCR/翻译全做了却只 `scene_cached_hidden`。
- **C 一次性点屏监听跨模式泄漏**：它挂在 document 捕获阶段，**只在自身触发时自摘**；
  `showOriginal()` 与 `REMOVE_JS` 都不解除。留下后任意一次页面点击就 `querySelectorAll('.__mt_overlay,
  .__mt_scene_root').remove()` + `MtOverlay.removeScenes()` —— 把**活翻译层一起清掉**，再回宿主把
  视图拨成原文。
- **D 收层不还记账**：点屏幕收起时页面侧删了场景根，宿主 `placedIds` 却不清 → 会话判「已在屏上」
  （`needsReShow` 假）→ 译文再也不会回来。

小结：屏上状态散在 `hasRenderOnPage` / `viewMode` / `screenshotRender` 三处，各写各的；
再叠加"截图结果 = 第二种译文来源"，球就成了两种模式抢的同一个按钮。

### 三、重设计（定稿）

**截图翻译 = 首页那条链路的应用内版本：一次性覆盖层。**

| 动作 | 行为 |
| --- | --- |
| ⋮ 菜单「截图翻译」 | 停会话 → 等上一会话收尾 → **收起当前译文层** → 等一次视觉提交 → 截图 → 管线 → 建立覆盖整个视口的译文层 |
| 点译文层任意处 | 收起覆盖层（恢复原文），状态行「已恢复原文 · 再点球翻译整页」 |
| 覆盖层在屏时点球 | **恢复原文**（`BrowserPrimaryAction.RESTORE`，对齐 `CaptureForegroundService.handleFloatingTap`：译文层在屏时点球 = 恢复原文，不触发新翻译） |
| 收起后点球 | **开始整页翻译**，并切到「译文」视图（保证点球一定看到中文） |
| 想再来一次 | ⋮ 菜单「截图翻译」再点一次（**不再有"可重看"状态**：§46 那条"点球重看截图译文"整个删除） |

硬规则：**R1 一次只有一个译文来源**（`BrowserShownLayer`：NONE/LIVE/SNAPSHOT，唯一事实来源）、
**R2 球单击只有一个语义**（翻译/停止/恢复原文，由 `BrowserTranslateUiPolicy.resolve` 判定）、
**R3 「原文｜译文」段只显隐当前层**。

### 四、改动清单

- 新增 `app/BrowserLayerPolicy.kt`（`BrowserShownLayer` + `retireBefore`）；
  `BrowserTranslateUiPolicy` 增三态动作（`BrowserPrimaryAction.RESTORE`）、`screenshotBusy`、
  `primaryBusy`，删 `canReshow`；`idleHint` 口径改为"不再承诺点球重看"。
- `EmbeddedBrowserScreen`：删掉 `screenshotRender` / `ScreenshotRender` / `reShowScreenshot()` /
  `onPrimaryAction` 的重看拦截 / `hasRenderOnPage`；新增唯一写入口
  `hideTranslationLayer` / `displaySnapshotLayer` / `showLiveLayer` + `shotDismissBridge` 收紧为
  「屏上是不是快照」并补 `placedIds.clear()`。
- 截图链路：截图前 `stopSession` + **join 上一会话**（协作式停止是延迟生效的，防两个 OCR 抢引擎）、
  收层、`postVisualStateCallback` **等一次视觉提交**再 PixelCopy（顺带修掉「截图把已有译文一起截进去」）、
  失败/空/跳转自动贴回活翻译层（`layer_show source=live reason=shot_restore`）。
- 页面侧：`BrowserScreenshotTranslate.teardownJs()`（定向摘锚点/贴片/`MtOverlay.removeScene('mt-shot')`
  + 解除一次性监听）；`dismissOnTapJs` 的响应体从「整片摘除 + removeScenes」改成同一段定向逻辑；
  `REMOVE_JS` 拼装 `SHOT_DISARM_JS`（切原文也解除监听）；渲染层新增 `MtOverlay.removeScene(imageId)`。
- 球 UI：三态（蓝「译」/ 红方块「停止」/ 蓝 ✕「恢复原文」）+ 忙碌态（转圈、降透明度、
  点它把原因写进状态行，不再静默）；无障碍描述随三态变化。

### 五、验证

- 单测全模块 **682 通过 / 0 失败**（app 289 / core-translate 185 / core-store 113 /
  core-overlay 60 / core-capture 35；新增 `BrowserLayerPolicyTest` 4 条、
  `BrowserTranslateUiPolicyTest` 重写 11 条、`BrowserScreenshotTranslateTest` +4 条契约）。
- JS 验收 `mt-overlay-acceptance.test.js` **ALL_OK 237/237**（+9：`removeScene` 定向摘除/
  幂等/空 id/不动别的图）。
- 模拟器端到端（emulator-5556 / Pixel_8，`.verify/web/pages.html`，新包；日志 `EmbeddedBrowser`）：

  | # | 断言 | 实测 |
  | --- | --- | --- |
  | 1 | 截图翻译全链路 | `shot_start` → `shot_frame_wait committed=true` → `shot_capture … pixelcopy` → `layer_show source=snapshot mode=dom bubbles=3` → `shot_ok … cost=482~1051ms` |
  | 2 | 点屏幕 = 恢复原文（首页同款） | `shot_dismiss source=page_tap`；CDP：`roots=0`、`window.__mtShotDismiss=null` |
  | 3 | **核心回归**：收起后点球 | `ball_tap action=start shown=NONE` + `session_start … scan reshow=3`，8s 内 3 张译文上屏；**全程无 `shot_reshow`** |
  | 4 | 覆盖层在屏时点球 = 恢复原文 | 球 desc 变「点按恢复原文（截图译文显示中）」；`layer_hide reason=ball_restore previous=SNAPSHOT`，**不启动会话**，CDP `roots=0` |
  | 5 | 有活层时点「截图翻译」 | `shot_wait_prev waited=1106ms` + `layer_hide reason=shot_capture previous=LIVE` + `layer_show source=snapshot` |
  | 6 | 活层在屏时点页面 | **无 `shot_dismiss`**，3 个 root 保留（修 C 的硬断言） |
  | 7 | 菜单「原文」后点球 | `layer_hide reason=menu_original` → `ball_tap action=start` → 3 张秒回（D4：START 一并切回译文视图） |

  未在环内验证（留人工/下一轮）：截图**失败**时自动贴回活层（`layer_show source=live reason=shot_restore`；
  需要构造截图失败，本轮 pages.html 全成功）、球忙碌态（截图管线在本夹具上仅 0.5~1s，手的反应追不上）。

- 构建注意：本机 DSH 会话早前对仓库**旧有**目录（`app/`、`build/`）写入会报 `数据无效 (13)`（aapt2），
  本轮验证期间用 `mtbuild/redirect.gradle` 把 buildDirectory 重定向到工作区根下新建目录绕过；
  用户改完机器权限后**标准构建已恢复正常**（`:app:assembleDebug` 直接产出
  `app/build/outputs/apk/debug/app-debug.apk`），`mtbuild/` 已删除，仓库里不留临时文件。

### 六、未做 / 下一轮

1. 「原文｜译文」段在覆盖层期间显隐的是覆盖层本身（E2 定稿）；若用户希望这个开关完全不参与
   覆盖层（置灰 + "截图译文显示中"），是一行改动。
2. 覆盖层期间页面仍可滚动（`noTouch` 只禁指针事件）；滚动后覆盖层跟着文档走，位置正确但与
   当前视口错开 —— 与首页那条链路"锁定到点一下"不同，本轮没做"滚动即收起"。
3. 回到旧版本式的"截图结果重看"已被删除；若后续真需要，应该做成 ⋮ 菜单里的独立入口
   （不碰球的语义），不要恢复"球优先重放"。

## 55. 用户 2026-10-16 追加（ML Kit 模式）：「还有漏掉的」+「模拟器盖板定位出错/超出对话框」——两修（2026-10-16）


用户补充：这些问题**只在 ML Kit OCR 模式下出现，Paddle 没有**；并怀疑是 a3e5839 之后
的提交引入（「a3e5839 这个版本 ML Kit 都是好的」）。

### 一、取证（emulator-5554，Lezhin gods_will/7，CDP + adb 对照）

1. **ML Kit 漏检残留**：§54-B 的长条图分块检测**只接了 Paddle**；`MlKitLocalTextDetector`
   仍是整图缩到长边 1280 单趟 —— 600×2544 切图缩到 300×1272，检测框被切窄：
   「아 잠깐만요!!」框 158px（`!!!` 出框）、「같거든요..」尾部省略号丢 → 盖板旁
   露韩文尾巴。实测 `ocr_blocks_all` 对比：同页 6 块（旧）→ 8 块（分块后）。
2. **盖板定位出错/超出对话框**（老会话现场，重翻前）：把 DOM 盒子画到 CDP 截图上 +
   红色填充/描边实验 + adb 实测描边落点，证明 **paint == layout（无合成器 bug）**，
   错位来自**同一张 `<img>` 挂了两套覆盖层**：`applyScene` 按 `imageId` 去重，但站点
   SPA 重渲染/虚拟化重建 `<img>` 后扫描脚本赋**新 id**（`__mtSeq` 归零），旧 id 的
   覆盖层 `targetSrc` 判定不动（元素没换、src 没换）→ 不卸载；两套各自被帧同步锚到
   不同时刻的矩形（new: `overlaysById` 只认 id 不认元素）。重载页面 + 重翻后错误消失
   （现场自愈正是这个机制）。重翻后又抓到**接缝带与切片场景同句双画**
   （「我真的感冒了。」两份）—— 属 §42/§43 接缝抑制的另一形态，本轮未动。
3. **提交归因核实**：`git diff a3e5839..84834a3` 只有字重 700→500（渲染层 CSS 默认值、
   测量探针、PNG 链路 `Typeface.create(SERIF, 500, false)`），碰不到检测与盖板几何；
   上述两根因均为存量问题（覆盖层叠加随 §48 长会话更易触发：会话活得更久、
   站点重渲染机会更多）。

### 二、修复

- **A ML Kit 分块检测**（`MlKitLocalTextDetector`）：闸门/切块复用
  [PaddleDetectionTiling]（`shouldTile(w,h,1280)`，普通切图不满足闸门 → 单趟，
  行为与成本不变）；逐块缩放检测（块长边 ≈ 1280 → 块内接近原分辨率）→ 框加块偏移
  映射回整图 → 按外接框 IoU ≥ 0.45 去重（与 Paddle `MERGE_IOU_THRESHOLD` 同口径）。
  合并逻辑抽成纯对象 [MlKitTiledBlockMerger]（JVM 可测）。日志 `mlkit_det_tiled
  tiles= axis= ranges= blocks=`。实测同句框 158→176px、尾部符号进框、页内块数 6→8。
  **成本**：分块图单张检测 +2~3s（ML Kit 每块一趟）。
- **B 覆盖层同目标去重**（`mt-overlay-renderer.js#applyScene`）：建场景前按**目标元素**
  清理同 `<img>` 上其它 imageId 的覆盖层（日志 `MTSTALE drop … reason=same_target_new_id`），
  杜绝「元素没换、id 换了」时的双套叠加。

### 三、验证

- 单测：`MlKitTiledBlockMergerTest` +7（IoU 边界/重叠区去重/近邻保留/闸门联动）；
  全模块 `testDebugUnitTest` 全绿（含既有 664 条）；JS 验收 **228/228**。
- 模拟器端到端（新包）：`mlkit_det_tiled tiles=2 ranges=0-1334,1191-2544 blocks=8`
  生效；「哦，等等！」「芽。」「是啊。」「来到正在守卫乔治的孩子。」四泡放大检查
  **无韩文残留**；DOM 每张图恰好一套覆盖层（duplicates=[]）。

### 未做 / 下一轮

1. 接缝带与切片场景**同句双画**（重翻后「我真的感冒了。」两份）—— §42/§43 抑制
   在「重建后换绑」链路上的缺口，需要现场场景 JSON 才能定到分支；下一轮优先。
2. ML Kit 分块的耗时回调（闸门收紧 / 块内降采样到 1.1×）—— 等用户对速度的反馈。
3. 拟声词美术字（그렁셩/타）ML Kit 读不出 —— 引擎能力，等云端 API 配置后复核。

## 54. 用户 2026-10-16 反馈（Lezhin gods_will 7）：单字气泡没有 DOM / 多出绿色字 / 字号观感 ——三修（2026-10-16）

用户原话拆成三条：①「有些单个字的气泡没有 DOM 覆盖」（配图：칫、억!、윽、흠 等单字泡）；
②「图 1 下面就多了一个绿色的『엎!』」（切「原文」视图确认是**应用画的**）；
③「字号是不是缩小了一点；原文小的时候看着费劲」。

### 一、现场取证（用户正在读的那一话就在模拟器上开着，直接取证）

环境：`emulator-5554` + Lezhin `gods_will/7`。用 WebView CDP（`scripts/cdp-eval.mjs`）
读 DOM 真实几何 + logcat（`PaddleOcr/TranslationPerf/EmbeddedBrowser`）+ 应用本地缓存
（`run-as cat files/mt_sentence_translation.json`）。三种形态各自钉死：

1. **真·漏检**：日志里 `흠`(U+D6A0)、`윽`、`엎` **从头到尾没有出现过**。原因链：
   页面取像素先缩到长边 2400（1280×5120 → 600×2400），Paddle 检测再把长边缩到 960
   → 单字 chip（19×26px）在检测输入里只剩 ~8×10px，落在 `DET_BOX_THRESH=0.6` 阈下。
   对照：稍大的字（`칫`、`우`、`에`）都正常检出 —— 所以不是「被过滤」。
2. **接缝认领错位**（= 绿色「엎!」的来源）：`SeamBubbleMerger.clipDetection` 里
   「content 裁完退化 → 回退用 outer」的旧逻辑，把 24×21px 单字 chip 的**区域大框**
   （597×587px 的白色带）当成了文字框：
   ```
   refine_boxes: b0=597x587@0,144->597x587@0,144   ← 24px 的字变成 587px 的框
   ink_tilt: b0 ... mask=597x587 ... sampled_colors: b0=#568276（灰绿）
   ```
   后果：译文被画到框中心（错位几百像素、颜色采样自画面）→ 用户看到「气泡没处理 +
   别处多出一个绿色的字」。
3. **译文==原文**（칫）：ML Kit 对单音节返回原样（`SentenceTranslationRepository` 的
   skip_noop 不入缓存 —— 缓存里没有 칫/우/에/빠），DOM 存在、显示的还是韩文。

### 二、修复

- **A 接缝认领**（`clipDetection`）：字形（content）整体在可见区之外时**不认领**、返回
  null（这块字的完整像素区在邻居图的画面里，邻居图的 owned 链路会处理）；新增判决
  `dropped_glyph_outside`。**半截字（部分可见）行为不变**。单测 +4（含真机 억! 几何 1:1 复刻）。
- **B 长条图分块检测**（新纯逻辑 `PaddleDetectionTiling`）：
  长宽比 ≥ 2 且长边 > 检测尺寸 × 1.6 的图，沿长边切 **≤3 块**（重叠 12%、块长均匀），
  逐块按接近原分辨率检测 → 四边形映射回原图 → 按 IoU（与 recovery 合并同口径）去重。
  `PaddleOcrLocalTextDetector.runDetTiled` 接入主检测；日志 `det_tiled tiles= axes= ranges= quads=`。
  Kakao 760×1000 这类常规切图不满足闸门，行为与成本不变。单测 +10。
- **C 字号**（用户定稿：维持原文字号 + 略加重字重 + **装得进对话框就不缩**）：
  - **字重 100 → 500 的 bug**：`normalizeFontWeight` 里 `Number(null)===0` 且 isFinite(0)
    为真，场景 JSON 的 `"font_weight":null` 被钳成 **100**（CDP 实测全站 `--mt-font-weight=100`）——
    fallback 永远轮不到。修掉 null 分支 + 默认字重（先 700，用户试看后定为 **500/Medium**）；
    探针同步字重（不然按另一档测量的
    的溢出测不出来）、`measureTextPx` 同步、PNG 兜底链路 `isFakeBoldText=true`。
  - **排版可用框 = 对话框内部**（新纯逻辑 `BubbleFitBoxPolicy` + `resolveLayoutFitRect`）：
    两级证据 —— ①`BubbleInteriorScanner` 可信内壁；②量不到（白气泡画在白面板上，内壁
    跨过描边量到整页）→ **区域框**，但要包住字形框且 ≤3.0×宽 / 4.0×高（真机事故的
    597×587/24×21≈25 倍在这里被拒）。拿到容器后**绕字形框中点对称扩**（只扩不缩，
    锚点不挪），内缩 `max(2px, 0.15×行高)`。遮罩/盖板/擦字/移交轮廓**一律不动**
    （仍然只按文字框 + 微扩，避免「锯齿背景」回归）。
  - 诊断：`ink_tilt` 新增 `fit=WxH`。

### 三、验证（全部完成）

- 模拟器现场（同一话、同一批气泡）：
  - `det_tiled tiles=3 axis=y ranges=0-910,812-1722,1624-2544 quads=15 img=600x2544`；
    此前 0 命中的 `흐음`（= 用户截图里的「흠」泡）被检出、走完全链路并拿到 DOM；
  - `seam_verdict … d2=dropped_glyph_outside`（旧代码这里会画出错位文字）；
  - `fit` 扩框 **13/15** 个气泡（比值 1.14~2.68×，全部在闸内）；
  - DOM 字号对比（同一批气泡）：`哦，是的！` 13.4→**17.3px**、`流`（흐음）11.1→**15.3px**、
    `有效的问题` 13.4→16.1px、`你没有任何问题。` 11.1→13.9px；字重全部 **500/Medium**
    （修 bug 后先定 700，用户试看后当轮改为 500）。
- 单测全模块 **664 通过 / 0 失败**（app 280 / core-translate 176 / core-store 113 /
  core-overlay 60 / core-capture 35）；JS 验收 **228/228**（+5：默认 500 / 显式字重优先 /
  探针同步字重）。
- 模拟器已装新包；真机（AN3GUT4A22006400）待用户复测（HumanTODO 第十六轮）。

### 未做 / 下一轮

1. **白气泡画在白面板上的容器测量**：内壁测量被可信闸拒绝后只能退到区域框（多为 1.14~1.5×），
   仍吃不满这类气泡的空白；要再进一步需要「描边线检测」（把 2~3px 的闭合描边当边界），
   属于扫描器的一次小手术，等真机效果反馈再定。
2. **ML Kit 的啰嗦译文**（「오랜만에 잘..잤고?」→「好吧，你一直在睡了很长时间。」）在小气泡里
   仍被压到 ~8.4px —— 这是翻译引擎质量问题，配云端 API 后自然缓解（现场只有 ML Kit）。
3. 图 4「이것 참 감동이라…」+"윽" 那张：本轮日志里整张已正常检出（`윽` 也在），之前用户截图
   瞬间无 DOM 的形态是 Lezhin 虚拟化/元素替换的时机问题，本轮未专门修、现场已恢复。

## 53. 用户 2026-10-15 追加：跨缝气泡「盖板高度是文字区域的两倍」——扩框行高用错口径（2026-10-15）

用户复测报：「盖住了，但是目测高度是文字区域的两倍」（配图：跨缝的圆形气泡）。
用 Chrome 取到**同一话的真切图**（cut6/cut7，经 `chrome-devtools` 的
`get_network_request(responseFilePath)` 拿原生 JPEG），在 emulator-5554 上用
三张真图夹具 `1:1` 复现出手机的同一组数字：

```
真机（band payload）：band=227x263@152,1140，气泡框 203x232（文字仅 203x102）
模拟器复现（同一张图，stitch=1456、cut_allow=501）：
  ocr_blocks_all: ?싸매두긴 했는?@164,1152,203x102
  ink_tilt: b0 lineH=116.0 lines=2 mask=203x232      ← 2 倍
  seam_scene: band=227x263@152,1140                   ← 与真机完全一致
```

### 根因（两条叠加）

1. **扩框口径错**（`growBubbleBottomPx`）：按 `行数 × **全页中位行高** × 1.2` 估「N 行
   文字要占多高」。混合字号页面上（同页有 209px 高的大字气泡）中位行高 130px，而这个小
   气泡自身行高只有 ~51px → 2 行小字被估成 312px（3 倍）；
2. **扩出来的高度收不回来**：加高后的框里正好包含**圆圈的下弧线**（真墨迹），随后的
   墨迹收紧（`TextInkBounds`）把它当字形锚住 → mask/盖板/接缝带全都 = 232px。

### 修复

- 新纯逻辑 `BubblePlausibility.effectiveLineHeightPx(median, boxHeight, lineCount)`：
  **优先用气泡自己的行高**（框高 ÷ 行数），中位行高只做**上限**；只有框矮到
  `MIN_LOCAL_BOX_PX(20px)` 以下的**截缝细条**（量不出行高，如 2026-10-11 的
  `box=60x6`）才退回中位行高。
- `growBubbleBottomPx` 改用这个行高（+0.3 行宽容差同步改）；
- 单测：`BubbleBoxGrowerTest`（原 5 条按新口径更新 + 新增 2 条：混合字号页小气泡不被
  放大 / 细条退回中位）、`BubblePlausibilityTest` +3 条（effectiveLineHeight 三种形态）。

### 验证

- 模拟器同夹具复跑（同一批日志位）：`mask=198x96`、`band=212x114`（修复前 203x232 /
  227x263）—— 盖板 = 文字 + 少量外扩 ✓；
- 全模块 **639 通过 / 0 失败**（+5 条新增/调整）；JS 验收 **223/223**；
- 真机（AN3GUT4A22006400）+ emulator-5554 均已装新包，请用户重翻复测
  （HumanTODO 第十五轮）。

### 复现资料（已留在本地）

- 真图：`.verify/web/cut-0/1/2.jpg`（= 真机 mt6/mt7/mt8）；夹具 `.verify/web/seam-cut012.html`；
- 取图方法：Chrome 里开同一话 → `list_network_requests(image)` 找到切图请求 →
  `get_network_request(reqid, responseFilePath)` 直接存原生 JPEG（画布被 CORS 污染，
  `toDataURL` 不可用，这条路可复用）。

## 52. 按 §51 的结论清单执行 A：盖板宽高合理性钳制（2026-10-15）

用户表示由我定（「我不知道哪个比较好」）——**选 A**：便宜、与参考项目同口径、不动现有
归属链路；B（切片尺寸元数据）与 C（回退策略）挂起，等真机现场复现再定。

### 一、实现

- 新纯逻辑 `app/BubblePlausibility.kt`：盖板框高度超过 **单行 35% / 多行 60% × 原图高**
  （参考项目 `stitch-mapping.js` 的 `maxH = lineCount > 1 ? 60 : 35`）时，返回钳高后的框
  （保持上沿/宽度），未超上限返回 null（不加工）。
- 接入 `resolveFinalBubbles`：`coverBoxPercent` 钳高；被钳时把 `regionPolygonPercent`
  置空（参考项目 `clampAdjusted ? null : …` 同口径）→ 渲染层退回纯矩形盖板；
  `ink_tilt` 诊断新增 `|b0 cover_clamped=<原h>-><上限>% `。
- **不碰**排版框/字号（用户规则「以原文为基准」），只钳盖板。
- `BubblePlausibilityTest` 4 条（35/60 上限、负上沿跨图框、非法输入）。

### 二、验证

- 全模块 **634 通过 / 0 失败**（+4）；JS 验收 **223/223**；`:app:assembleDebug` 通过。
- emulator-5554 已装新包；真机（AN3GUT4A22006400）本次未连接（`device not found`），
  等插上再装（此改动是防御性的，正常页面看不出差别）。

### 三、未做（挂起，等现场）

- B：接缝切片的 natural 尺寸/crop 元数据（需要「上下切片宽度不同」的夹具先复现）；
- C：丢弃过多 → 回退单页 OCR（大改，需要真机现场）。

## 51. 接缝/截页宽高口径 vs 参考项目：**结论清单（先读未改，等拍板）**（2026-10-15）

用户指定：「之前超出盖板的原因应该是截页的处理没处理好、把宽高算错了。可以参考
`C:\homework\translator` 是怎么做的。」本轮只读代码、给结论清单，**不改代码**。

### 参考项目的做法（读完的要点）

1. **画布/切片都有显式矩形**：拼接图 = 上切片 + owner + 下切片，每段带自己的
   `drawRect`（画布像素）+ `sourceCrop` + natural 尺寸；气泡映射回 owner 一律
   `y=(pixelY−owner.y)/owner.h*100`、`x=(pixelX−owner.x)/owner.w*100`
   （`stitch-mapping.js#mapKakaoStitchedResult`）。
2. **盖板按「页」取证**：`page_cover_boxes` = **每一页自己那批 OCR 证据的并集**
   （`projection-utils.js` / `seam-surface-utils.js`），跨页气泡每页各画自己那一段，
   不存在「一个框横跨两页」；轴对齐文字**不再裁剪**，只有斜排才按字形四边形
   `clip-path`（`crosspage-cover.js` 注释写明）。
3. **宽高合理性钳制（我们现在没有）**：普通气泡高度 ≤ owner 高的 60%（多行）/35%（单行），
   超了**钳高并丢掉 polygon/fill/region**（退回纯矩形）；跨缝溢出允许 y+h ≥ −35、
   y ≤ 135、h ≤ 60%；相邻带附件 −80..180、h ≤ 70%；越界即丢弃该气泡。
4. **可信度回退**：拼接 OCR 丢掉 >70% 的气泡、或坐标不合情理 → **整批回退到单页 OCR
   结果**（`shouldFallbackFromKakaoStitch`）。
5. **接缝专用 OCR + 配对**：在接缝小带上单独识别，上/下半按水平重叠、行高比、垂直间隙、
   倾角差、句尾标点（`seam-handling.js`）配对合并；不跨边界的候选一律拒掉。
6. **两切片尺寸不同**：靠每段的 `drawRect`/sourceCrop 显式换算，不假设切片同宽。

### 我们这边的对照（现状）

| 项 | 参考 | 我们 | 差距/风险 |
|---|---|---|---|
| 切片矩形 | 每段 drawRect + crop + natural | 下条带**按本图宽度重采样**（`cropBottomStrip(it, current.width)`）→ x 1:1；y 用 `topH/srcH` | 同宽场景等价；**源像素尺寸不同**时接缝带 scale 无口径（既有已知项：靠 2% 显示宽度检查兜底） |
| 盖板取证 | 每页各自并集 | 单框映射到 owner 百分比，`stitch_overflow` 允许越界；移交后由下一张自己重建 | 方向一致；但我们的换算链多（拼接 px → 源图 %），正是 2026-10-03 修过一处 `topH` 偏移 bug 的类别 |
| 宽高钳制 | 60%/35% + 越界丢弃 | **没有** | 「盖板超高/超出」的一个可能来源；加上它成本低（纯逻辑+单测） |
| 可信度回退 | >70% 丢弃/坐标离谱 → 回退单页 OCR | **没有**（靠归属/移交逐案修补） | 大改；需要真机现场才能定阈值 |
| 斜排裁剪 | 仅斜排按文字四边形裁 | 同（今天删掉容器轮廓后就是「文字框/四边形 + 外扩」） | ✅ 已对齐 |
| 接缝配对 | 专带 OCR + 几何/文本配对 | `SeamBubbleMerger` + `HandoffTextMatch`（文本 ≥0.7）+ 条带启发 | 判据不同但可比；既有失败形态已记录在 §42/§43 |

### 建议的下一步（按性价比排序，等用户拍板）

1. **A（建议先做）**：照参考项目加**宽高合理性钳制**（纯逻辑）：普通气泡
   h ≤ 60%/35% × owner 高、跨缝 h ≤ 60%；被钳的行丢 polygon/fill（盖板退纯矩形）。
   单测可钉住；不改现有归属链路。
2. **B**：接缝带补**每段尺寸元数据**（naturalW/H + crop），彻底解决「两切片尺寸不同」；
   需要一个「上下切片宽度不同」的夹具先复现。
3. **C**：回退策略（丢弃过多 → 回退单页 OCR）——大改，等真机现场复现再定。

**未做（等用户）**：以上均未动代码；需要真机「盖板再次超出」的截图/日志时优先按
`band_pair` / `slice_classify` / `seam_verdict` / `cross_prep` 四行定位到具体分支。

## 50. 用户 2026-10-15 裁定：**删除盖板「容器轮廓裁剪」机制**（§49 的后续，2026-10-15）

用户读完 §49 的解释后裁定：

> 「问题是它现在量的好像不是气泡轮廓，而是文字的轮廓。我觉得删掉这个机制比较好。
>  那个之前超出盖板的原因应该是截页的处理没处理好、把宽高算错了。
>  这里可以参考一下 C:\homework\translator 是怎么做的。」
> 补充澄清：「其实我的意思是 textbox 合并之后并扩张一点点的那个区域。」

### 一、参考项目核实（读代码确认，不是印象）

- `rendering/cover-geometry.js#resolveCoverQuad`：遮罩 = **文字几何**（Paddle 文字四边形，
  或合并后的 textbox）× `coverScale(padding)`（绕中心等比外扩，最大 +6%）；
- `resolveSolidFillOutline`：实底填充轮廓 = `region_polygon` → `polygon`（都是 **OCR 文字
  区域**；那是 Paddle 检测给出的区域多边形），**从不扫描气泡内壁**；
- 结论：我们自研的「逐行量容器内壁」不是参考项目的做法，删掉它符合用户判断。

### 二、删了什么

- `CoverOutlinePolygon.kt` + `CoverOutlinePolygonTest.kt`（12 条单测）整个删除；
- `WebtoonImageTranslator`：`resolveInteriorCap` / `InteriorCap` / `inkBandsForOutline` /
  `outlineDilatePx`、`cover_outline` 日志与探针（`outlineProbe`/`flushOutlineProbe`）、
  `ink_tilt` 里的 `interior_cap(cover_outline_only)=` 段、`OUTLINE_*` 与
  `INTERIOR_CAP_MAX_TILT_DEG` 常量，全部删除。
- **保留**：`regionPolygonPercent = defaultRegionPolygon` —— 即「合并后的文字区域 + 少量
  外扩」（有四边形时=外扩后的文字四边形；无四边形时=字形框 + 自适应外扩，下沿多留一点）。
  这就是用户澄清的「textbox 合并之后扩张一点点的区域」。
- `BubbleInteriorScanner` 保留（只服务「亮平底色 → 纯色盖板升级」这条证据链；
  排版框与轮廓两条消费路径都已删除）。

### 三、验证（emulator-5554，新包）

- 面板渐变夹具（§49 的复现场景）：**不再产生 `cover_outline` 日志**；DOM 里
  `--mt-region-clip = polygon(0% 0%, 100% 0%, 100% 100%, 0% 100%)`（纯矩形）——
  台阶从根上不可能再出现（`.verify/panel_cmp3.png` 右：直边盖板）。
- 椭圆夹具（灰度云椭圆泡）：盖板 = 文字矩形，四角会有一点戳出椭圆轮廓
  （`.verify/ellipse_noline.png`）—— 这是删掉机制的**已知代价**（参考项目同样口径）；
  真实漫画里椭圆气泡文字框通常小于气泡，影响远小于此夹具（文字占满椭圆）。
- 单测全模块 **630 通过 / 0 失败**；JS 验收 **223/223**。
- 真机（AN3GUT4A22006400）已装新包，等重翻复测（HumanTODO 第十三轮）。

### 四、紧接下一项（用户指定）

接缝/截页的宽高换算与参考项目对照（`stitch-mapping.js` / `seam-handling.js` /
`crosspage-cover.js` vs 我们的 `SeamBandGeometry` / `SeamBubbleMerger` /
`WebtoonImageTranslator`）：**先读、先给结论清单**，用户拍板后再改。

## 49. 用户 2026-10-15 追加：Kakao 盖板「锯齿状的背景」（§41 锯齿问题的真机重现场）（2026-10-15）

用户在新包上复测（真机 AN3GUT4A22006400，正在读的一话）报「出现了锯齿状的背景」。
CDP 读活页面 DOM 钉死：某纯色盖板的 `--mt-region-clip`（`region_polygon`）里有
**孤立内凹行** —— 面板型气泡里两行测量被字形卡住、随后被墨迹守卫夹到文字行带宽度，
比上下邻行各窄 30~40%，多边形在这里切出**单侧台阶**（浅底渐变面板上肉眼可见）。

### 一、修复（`CoverOutlinePolygon` 加固 3：孤立尖刺抑制）

- 判据改成**逐侧**检测：某条边的左/右边界比**两侧邻行都更靠内**、且幅度 ≥
  `SPIKE_SIDE_STEP_RATIO(0.15) × 最大弦` = 孤立尖刺（逐行收敛的椭圆/圆角顶底永远
  不会「同时比两侧都靠内」，不受影响）。
- 处理：内部行丢弃（邻行连成坡）；首/末行并入邻行边界（端行不能丢，丢了盖板上下沿裂缝）。
  端行额外要求「行带内（贴文字）或往里两行是平的（`SPIKE_TAIL_FLAT_RATIO`）」——
  保住收敛尾（椭圆顶/底）的轮廓贴合，不撑出白肩。跑两遍（端行复制了内部尖刺的情况）。
- 诊断：`cover_outline` 日志新增 `/spikeN` 段；`Diag.rowsSpikeFixed`。

### 二、验证

- 新夹具 `scripts/make_panel_gradient_fixture.py` → `.verify/web/panel-gradient.html`
  （深红画面 + 浅色渐变面板 + 两行短韩文；复刻真机几何：容器宽 ≈ 字形 1.85 倍）：
  - 修复前：`cover_outline b0=rows16/drop0/clamp1(+101px)/dil4`，DOM 里多边形有
    `0.62% 20.73%` 的内凹点（左右两侧邻行都是 -32.96%）—— 截图可见左侧台阶
    （`.verify/panel_cmp.png` 左）；
  - 修复后：`rows16/drop0/spike1/clamp1(+101px)/dil4`，该行被丢弃、多边形全行 -32.96%
    平滑（`.verify/panel_after_probe.json`）—— 截图无台阶（`.verify/panel_cmp.png` 右）。
- 椭圆回归（`.verify/web/ellipse-bubble.html`）：`spike0`（不误伤收敛尾）、
  译文仍在椭圆内、无白肩（`.verify/ellipse_after.png`）。
- 单测：`CoverOutlinePolygonTest` 12 条（新增 4 条：内部尖刺丢弃 / 端部尖刺在平坦上下文
  并入邻行 / 端部尖刺在行带内并入 / 收敛尾保持，2 条既有用例调整口径）；全模块
  **642 通过 / 0 失败**；JS 验收 **223/223**。
- 真机（AN3GUT4A22006400）已装新包，等用户复测。

### 未做 / 下一轮

1. 「尖刺」在**行带内**的行一律按尖刺处理（宁可盖宽）：如果站点真画出「同一条边先凹后凸」
   的气泡（罕见），会吃不到那条收腰 —— 真遇到再收紧。
2. 台阶阈值 0.15×最大弦 是按两个现场标的，真机再遇到别的形态（半行台阶、双向错位）
   把 `cover_outline … spikeN` 和截图发我。

## 48. 用户 2026-10-15 追加：Kakao「从中间打开但从头翻 / 看一半突然停了」——深层根因是扫描脚本 80 张硬上限（2026-10-15）

用户在真机（新包已装）复测 §47 那两条后仍报：打开一话停在中间位置，翻译却像从开头开始；
从头看，到某个位置翻译就停了。真机取证（用户手机 CDP 读 DOM）钉死根因：

1. **`BrowserScanScript` 的 `limit = 80` 是静默硬截断**：用户那一话有 **174 切**，
   扫描每轮只把前 80 张发进列表、前 80 张才拿到 `data-mt-id` —— 第 81 切起
    **永远进不了会话**（不下载、不 OCR、不翻）。这就是「看到某个位置突然停了」。
2. 同一根因解释「从中间打开但从头翻」：用户停在 80 切之后时，扫描列表里根本没有眼前
   那几张 → §47 的「阅读位置优先」无锚可对（`indexOfFirst` 找不到 → 退回文档序），
   只能从第 1 张开始翻。

### 一、修复

- `BrowserScanScript`：`limit` 80 → **600（安全阀）**；payload 增 `truncated` / `candidates`
  （命中安全阀不再是静默的）。
- `EmbeddedBrowserScreen`：`ScanResult.truncated` → `scan … capped=` 字段 + 首次命中
  `scan_capped` 警告日志；`MAX_RENDERED_SCENES` 80 → 600（场景缓存与接缝缓存共用，
  长章节从 81 切起不再淘汰「最早那批」）；**新增 `renderedSrcs`**（已产出过结果的 src 集合，
  不随场景缓存淘汰）—— 否则长章节翻完后最早的图会被缓存淘汰打回「待翻译」，会话无限重翻。
- `scripts/scan-script-verify.mjs`：新增 `long_chapter` 夹具（120 切，真实 Chrome）——
  全部进列表、尾部 cut119 不丢、`truncated=false`。
- `BrowserScanScriptTest`：新增 1 条结构性测试（limit ≥ 500 且带 `truncated`，防退回静默截断）。
- `scripts/cdp-eval.mjs`：支持 `@file` 表达式入参（Windows PowerShell 5.1 会吞掉内层引号，
  复杂表达式只能走文件；真机取证全靠它）。

### 二、验证（全部绿）

- 单测：`:app:testDebugUnitTest` 265（+1）；全模块 **638 通过 / 0 失败**
  （app 265 / core-translate 165 / core-store 113 / core-overlay 60 / core-capture 35）。
- `node scripts/scan-script-verify.mjs`：**39 通过 / 0 失败**（真实 Chrome，含新 120 切夹具；
  修复前该夹具在 80 张处截断，必然红）。
- `node app/src/test/js/mt-overlay-acceptance.test.js`：**ALL_OK 223/223**。
- 模拟器端到端（emulator-5556，`.verify/web/kakao-long.html` 100 切，`?cut=70` 打开后点球）：
  `scan pending=100 scanned=100 anchor=256 first_vy=219 capped=false`（从眼前第 70 切开始）→
  `scene_ok done=100`、状态「已显示 100 张 · 监听新图中…」、30s 无重翻；CDP 确认 100 张全部有
  场景根（`mt71..mt100` 也在）。修复前同场景 `scanned=80` 且从第 1 切开始。
- 真机（AN3GUT4A22006400）新包已装；真机 Kakao 复测见 HumanTODO 第十一轮。

### 未做 / 下一轮

1. **安全阀 600 与 idle 轮询体积**：600 张的扫描 JSON 约 200KB+，会话空闲时每 1.2s 解析一次。
   真实章节 ≤ 300 切没问题；若将来遇到超大页面再考虑「扫描带本轮已处理集合、回包只发增量」。
2. 页面上有 600+ 符合尺寸的图时（极端画廊/无限流页）仍会截断 —— 有 `scan_capped` 日志可查。
3. 场景缓存 600 的 DOM 开销（600 个 root 的逐帧同步）未专门量；真机遇到滚动掉帧再说。

## 47. 用户 2026-10-15 两条：移除语言提示（误报） / Kakao「从头开始翻 + 中途停下」（2026-10-15）

### 一、第 1 条：「语言可能选错了」提示整个移除（用户裁定）

用户报：韩漫里夹汉字或英文是常态，这种页面也会弹「语言可能选错了」（误报），所以
「不应该加上这个提示」。裁定执行——把 §46 刚建的整条提示链拆掉：

- `LanguageMismatchHint.kt`（底栏提示 + Toast + 去重）删除；`ServiceLocator` 的
  `onMismatch` 接线、`reportLanguageHint`、`probeSiblingLanguage`（姊妹模型探测）、
  `detectRuns`/`lastConfiguredLanguage`/`PROBE_EVERY_N_RUNS` 全部删除；
- `SourceScriptDetector` 收敛回 `detect`（网页文字翻译的「页面语言==目标语言 → 整页跳过」
  仍用它），`recognitionFamily`/`countScript`/探测判据与 `ScriptProbePolicyTest` 删除，
  `SourceScriptDetectorTest` 里 recognitionFamily 两条用例删除；类头文档写明
  「这两个用途都已按用户裁定移除，别加回来」；
- 附带收益：§46 的姊妹探测每 4 张图多付 1~2 次 Paddle 识别的开销一并消失；
- 保留的判定只有一处：网页文字翻译的「同语言跳过」（只影响要不要翻，不产生任何提示）。

### 二、第 2 条：Kakao「我在中间看，它先从头开始翻，然后中途停下来」—— 两个独立缺陷

模拟器夹具 `.verify/web/kakao-like.html`（12 张惰性 cut + 滚动时 `history.pushState('?cut=N')`，
模仿 page.kakao.com 阅读器）完整复现两个症状，然后分别修掉：

1. **「先从头开始翻」= 处理顺序是文档序**。扫描列表按 DOM 序排列，会话从第 1 张翻起，
   用户停在第 8 页时眼前那几页等最久。修：新增 `BrowserImageOrder.rotateToReadingAnchor` ——
   对齐参考项目 `scheduler.js#selectPendingAheadCandidates`：找文档序中第一张「底边越过
   阅读锚点（视口高度 × 35%）」的图，从它开始按文档序往下翻，视口上方已读过的部分轮转
   到末尾。**只旋转、不重排**：接缝/条带链路（incoming 交接、prevBottomStrip 复用）依赖
   文档序内的相邻关系，旋转保证每个连续段内部仍是文档序，唯一断点在「已读末尾 ↔ 锚点
   首张」——最不重要的边界。扫描输出新增 `vy`（元素视口纵坐标）与 `vh`（顶层视口高度），
   视口高度缺失时退化为文档序。日志 `scan … anchor= first_vy=`。
2. **「中途停下来」= pushState 被当成页面跳转**。会话每轮用
   `webView.url != sessionPageUrl` 判「页面已跳转」，而阅读器滚动时用 pushState 把阅读
   位置写进地址（`?cut=N`）——用户每次滚动都命中，状态行「页面已跳转，点『翻译』继续」、
   整段会话终止。修：新增 `BrowserUrlResolver.isSameDocument`（忽略查询串与片段，只比
   scheme/host/path），会话循环、截图贴回（`reShowScreenshot`）、截图作废
   （`startScreenshotTranslation`）三处 URL 比较全部换成同文档判定。真跳转（换 path/host）
   仍会被识别，且真正的整页导航本来就由 `onPageStarted` 负责停会话 —— 这里的比较只管
   「同文档内的位置漂移不该误杀」。

### 三、验证

- 单测全绿：core-translate 165 / core-store 113 / app 264（新增 `BrowserImageOrderTest` 6 条、
  `BrowserUrlResolverTest` 同文档 3 条；删除 `ScriptProbePolicyTest` 与 recognitionFamily 用例）；
  JS 验收 223/223（渲染层未动）。
- 模拟器（kakao-like 夹具）端到端：滚动到中部点翻译 → `scan … anchor=256 first_vy=200`
  （第一张处理的图视口纵坐标 200，就在眼前）✓；翻译/监听中滚动 → `url_updated ?cut=6/?cut=7`
  且会话仍存活（状态「已显示 12 张 · 监听新图中…」，无 session_stop）✓。

### 未做 / 下一轮

1. 真机 Kakao 复测：`adb logcat -s EmbeddedBrowser:V` 看 `scan … first_vy=` 是否始终
   指向眼前那几页；若「取图规则」还有别的问题（漏图/多图），把 `scan pending=… explicit=…`
   那行日志发我——它直接说明站点选择器命中情况。
2. 旋转调度的唯一顺序断点（已读末尾 ↔ 锚点首张）理论上可能丢一次接缝交接；该边界是
   已读内容，出现叠影概率低，真机若见到再说。

## 46. 用户 2026-10-15 六条反馈：语言提示实证修复 / 翻译提示词对齐插件 / 作废态收尾 / 档案不换语言 / 截图译文点不回来 / 公开仓库清理（2026-10-15）

用户报障清单（编号沿用原话）：2 语言提示无效、3 插件翻译更好、4 作废后还能改译文、
6 换配置换掉源语言、7 翻译层点不回来、8 清理 GitHub 公开文件。（1、5 不在本轮。）

### 一、第 2 条：语言提示「从没出现过」—— 根因实证 + 姊妹模型探测（`EngineSelectingTextDetector`）

- **根因（模拟器实测钉死）**：提示判据 = 首遍 OCR 文本的脚本族 vs 配置语言族。但 Paddle 各语种
  rec **词典互不相通**（`paddle_ja_dict.txt` 0 谚文 / `paddle_ko_dict.txt` 0 假名）——配 ja 读韩文时
  首遍输出是「ja 词典里的字形噪声」：`lang_hint configured=ja detected=ja`（假名 17/40、
  **置信度 0.89**）。检测器在垃圾上永远判「同族」，提示在结构上不可能出现。
- **修法：姊妹模型探测**（结果**只喂提示**，OCR/翻译/缓存一律不动 —— §45「只提示、不动作」边界不变）：
  - 触发：怀疑判据（配置语言字符占比 <15% 或均分 <0.75，`SourceScriptDetector.needsScriptProbe`）
    **或节奏兜底**（进程内首图 / 配置语言刚切换的那张 / 每 4 张图，`PROBE_EVERY_N_RUNS=4`）——
    实测怀疑判据对「ja↔ko 镜像组合」两条都会漏（垃圾假名 27%、conf 0.89），节奏兜底保证几页内必报；
  - 探测 = 用捆绑的姊妹 rec 模型（ja/ko/zh）把同一张图重读一遍，最多 2 次；
  - **验收三条件**（全部实测钉出来）：①探针读出的语言族 = 探针模型自己的族（zh 探针读日文页
    能读出假名，族检查挡掉）；②证据 ≥ `probeEvidenceThreshold`（ko 8 / ja 3 / zh 8）；
    ③**证据 > 首遍自身证据** —— 正确配置时首遍同族证据很高，垃圾探针赢不了
    （实测 ko 配置读韩文页：ja 探针从垃圾里凑出 14 假名 conf 0.89，被首遍 43 谚文压掉）。
- **报告时机**：`reportLanguageMismatch` 原来在多模态回退**之前**跑 —— 回退读出的文本才是真语言，
  挪到之后（`reportLanguageHint`）。
- **模拟器四象限实证**（夹具 `.verify/web/lang-ko.html` / `lang-ja.html`，白底椭圆泡 PNG）：
  | 配置 | 页面 | 结果 |
  | --- | --- | --- |
  | ja | ko | ko 探针 evidence=43 conf=0.99 → 底栏「语言可能选错了 · 页面是韩文」+ Toast ✓ |
  | ja | ja | ko 探针 evidence=0、zh 探针读出假名但族不符 → 不提示 ✓ |
  | ko | ko | ja 探针 14 / zh 探针 9，均 < 首遍 43 → 不提示 ✓ |
  | ko | ja | ja 探针 evidence=32 conf=1.00 → 提示「页面是日文」✓ |
- 日志：`lang_hint configured= detected= mismatched= probed=`、`lang_probe … first_pass= accepted=`、
  `lang_probe skipped … counts=`（怀疑判据没过时也留数字，方便下轮调阈值）。

### 二、第 3 条：翻译提示词对齐插件（`OpenAiVisionClient`）

对齐参考项目 `translation-provider.js`（用户问「插件是不是有输入上下文」——读完插件的实现，
差距不在上下文，在提示词三件套）：
1. **system 角色**：`manga dialogue translator. Translate from X to Y. Return JSON only…`
   （原来只有一句通用 "text translation engine"，模型不知道在译漫画、也不知道源语言）；
2. **质量规则**（对齐插件 webpage 提示词里同样适用于台词的几条）：不增删信息、语气口语化
   （随便/感叹保持）、保留引号、专有名词必须译/音译**不许留原文文字**、拟声词不丢；
3. **术语表按批过滤**：只注入本批文本里真正出现的词条（原来整表照抄，拆批后指令被稀释 ——
   这是「插件更好」的第二条）。`temperature=0` 原本就有。
- `PageTranslationResolver` 调用点补 `sourceLanguageId`；`buildTextTranslateBody` 接受 systemPrompt
  （grouping 另给 "text grouping engine"）。跨气泡上下文（把同页相邻气泡喂给模型）本轮**没做**：
  句子缓存按句存键，加上下文要动缓存语义，单独排期。
- 单测：`TranslatePromptTest` 4 条（system 角色/规则在/术语表过滤/语言名映射）。

### 三、第 4 条：作废态收尾（上轮遗留的半成品补完）

上轮未提交的 `HistoryBubble.invalidated` + `markBubbleInvalidated/markAllInvalidated` +
HistoryScreen「已作废」标记/「改后生效」入口/弹层说明、`MainActivity` 三处动作（改译文/作废单句/
作废整页：标记与删缓存同段落盘 + 列表即时 `refreshHistory`）**上轮 diff 已全部写好**；本轮把这些
纳入提交、跑绿单测，未再改行为。
- `HistoryBubbleInvalidateTest`（8 条）跑绿。

### 四、第 6 条：换配置档案不再换源语言

- 新纯逻辑 `core-store/ProfileApplyPolicy.kt`：`AppSettings.applyProfile(profile)` —— 档案只搬
  「档案表单里存在的字段」（厂商/BaseURL/Key/模型/多模态模型/思考/引擎），**语言对、OCR 引擎、
  百度凭据、服务开关保留用户当前值**（档案 = 整份 AppSettings 快照，整包替换会把建档时刻的
  语言快照顶回来，而档案表单里根本没有语言项）；
- 两处套用点都接上：首页 `LauncherScreen`（上轮已接，修掉插在 import 中间的语法错）+
  **浏览器齿轮弹层 `pickTranslateProfile`**（本轮补上，上轮漏的第二个套用点）；
- 单测：`ProfileApplyPolicyTest` 4 条（保留语言/搬凭据/保百度/纯函数）。

### 五、第 7 条：截图译文「点一下恢复原文」后点不回来 —— 两条路全断，都修了

- **根因**：恢复原文后（`hasRenderOnPage=false`、`screenshotRender` 还在）——
  ①点球走 `onPrimaryAction` → `controls.primaryAction` 只有 START/STOP → **起了一整轮新翻译**
  （状态行却承诺「点球重看截图译文」）；②⋮ 菜单「原文/译文」开关被 `hasRender=false` 禁用；
  且 dismiss 后 `viewMode` 停在「译文」→「译文」段已选中不可点。三条加起来 = 无路可回。
- **修**：
  1. `onPrimaryAction` 前置拦截：空闲 + 有截图结果 + 屏上没有 → `reShowScreenshot()`（重发已有场景，
     秒回，不 OCR）；贴回发起失败（页面已换）落回原 START 语义（`reShowScreenshot` 改返回 Boolean）；
  2. dismiss 时 `viewMode = ORIGINAL`（视图状态跟真实画面走）；
  3. `BrowserTranslateUiPolicy.resolve` 增 `canReshow` 参数：有可重看结果时开关不禁用；
  - 单测：`BrowserTranslateUiPolicyTest` 增 `dismissedScreenshot_canReshowKeepsToggleUsable`。
- **模拟器端到端**：截图翻译（`shot_ok mode=dom bubbles=5`）→ 点屏幕 → `shot_dismiss source=page_tap`
  → 点球 → **`shot_reshow mode=dom bubbles=5`**（不是 session_start）→ 状态「已显示截图译文」✓。

### 六、第 8 条：公开仓库清理

- `git rm --cached`（本地保留）：`tpl-00003/00004.md`（AI 工具的设计系统模板转储，与工程无关）、
  `.codex/*`（AI 协作日志）、`logs/regression-smoke-20260325-130302.txt`、
  `logs/translator-logcat-20260325-130358.txt`（真机 logcat）；`.gitignore` 补 `/.codex/`、`/tpl-*.md`；
- 排查过：跟踪文件里无真实密钥（HumanTODO 里的 `sk-aaa` 等是文档记录的**假**测试 key）；
  `ci/release.keystore` 是刻意的固定签名（gitignore 注释说明公开无影响）；`image/导览/*.png`
  是文档插图，保留；
- ⚠️ **git 历史里仍能看到已移除的文件**（以及更早提交过的 `verify_*.png` 等 App 截图）——
  要从历史里彻底抹掉需要 `git filter-repo` + force push，等用户拍板再做。

### 七、验证汇总

- 单测全绿：core-translate 176 / core-store 110 / app 258（新增 `ScriptProbePolicyTest` 9 条、
  `TranslatePromptTest` 4 条、`ProfileApplyPolicyTest` 4 条、`HistoryBubbleInvalidateTest` 8 条（上轮写的）、
  policy test 增 1 条）；JS 验收 223/223（渲染层未动）；`:app:assembleDebug` 通过，APK 已装
  emulator-5556 并完成上表四象限 + 第 7 条端到端验证。

### 未做 / 下一轮

1. **翻译质量的效果对照要真机**：提示词对齐插件后的实际译文质量需要用户配真实 API 后对比
   （模拟器上只有假 key）；跨气泡上下文（同页相邻句喂给模型）是下一步的候选，但要动句子缓存键。
2. 语言提示的探测每 4 张图多付 1~2 次 Paddle 识别（模拟器实测单探针 ~1-2s）；真机如果觉得
   翻页变慢，把 `PROBE_EVERY_N_RUNS` 调大或砍掉节奏兜底（怀疑判据仍保留）。
3. ML Kit 引擎路径没有单独验证探测（本轮全用 Paddle）；ML Kit 没有按语种分词典的问题，
   首遍判据 + 探测共用同一套逻辑。
4. git 历史清理（filter-repo + force push）等用户决定。

## 45. 新功能 UI 按画布定稿落地 + 语言识别收敛为「只提示」（2026-10-14 深夜，§44 的后续）

画布定稿（`浏览翻译弹层-终版v2` / `首页-完整版v2` / `语言提示-底栏规格`）落到代码。

### 一、语言自动识别：只提示、不动作（用户裁定「其他的就算了」）

- **删掉两个自动行为**：`EngineSelectingTextDetector` 不再换模型重跑 OCR（`refineByDetectedLanguage`/
  `pickBetter`/`scriptCharsOf` 整体删除）；`PageTranslationResolver` 不再让翻译源语言跟随识别结果
  （`effective` 恒等于用户配置）。翻译始终按用户选的语言走。
- **保留提示**：首遍 OCR 文本的脚本族与配置源语言**不同族**时写入新文件
  `app/LanguageMismatchHint.kt`（Compose `mutableStateOf`，IO 线程写、组合读），
  阅读底栏空闲时显示「语言可能选错了 · 页面是 X」（12sp Warning 橙 #D97706）；
  会话进行中让位给进度文案；`onPageStarted` 清除（提示只属于当前页面）。
  日志 `lang_hint configured= detected= mismatched=`。
- **开关删除**：`SettingsRepository.isAutoDetectSourceLanguageEnabled`/`set…` 与
  `KEY_AUTO_DETECT_SOURCE_LANGUAGE` 移除（默认开、无 UI，不需要 pref）。首页 OCR 卡与
  齿轮弹层的「自动识别语言」行、「低质量时用多模态重读」行（弹层里的）都删了。

### 二、弹层（BrowserSettingsSheet）改版

- 「网页文字翻译」从动作行改成 **Tonal 按钮**（h44 r12 `#E8F1FE`、15sp SemiBold 蓝字，
  画布 32:55），位置上移到语言对之下、设置分隔线之上；三态：网页文字翻译 → 翻译中…（禁用）→
  恢复页面原文。旧 `BrowserSheetActionRow`（箭头/「…」）删除。
- 开关统一走 `MtUi.kt` 新组件 `MtSwitch`（品牌蓝轨 + 白滑块）——修掉弹层裸用 M3 `Switch`
  的默认紫轨。`MtTonalButton` 增加 `enabled` 禁用态（灰底弱字）。
- 「精细擦字」开态副标题 = 用户定稿原文「可点击翻译直接切换原图。」（逐字用）。

### 三、首页改版

- OCR 卡删掉两行开关（自动识别语言 / 低质量时用多模态重读）。
- 新增**「多模态重读」区块**（与 OCR 服务同级）：「启用」开关行（副标题「本地读不好时交给云端重读
  （需配 API）」，写 `lowQualityVisionOcr` pref）+「配置档案」行。
- **配置档案是独立选择（23:59 用户纠偏：不是共用当前翻译配置，而是共用档案库）**：
  - 没选档案 = 跟随翻译配置（翻译走云端才生效，与历史行为一致，老用户无感）；
  - 选了档案 = 重读用**那个档案**的厂商 / Base URL / Key（`ServiceLocator.resolveVisionApiConfig`），
    **翻译选 ML Kit / 百度也照样能重读**（旧的 `translateEngine == CLOUD` 硬闸删除）；
  - 指针复用现成的 `lastOcrProfileName`（rename/delete 已由仓库维护）；弹层为多模态打开时
    标题变「选择多模态重读档案」、顶部多一条「跟随翻译配置」可回到跟随态、选中只记指针**不套用全局**；
  - 模型名 = 所选档案的「多模态识别模型」，留空跟随该档案的翻译模型；
  - 日志 `vision_ocr_request profile= model= provider=`（能看出用的哪套 API）。
- `MtPrefSwitchRow` 补上行内边距（左 16 / 右 12，对齐 `MtListRow`）并把名称改成 13sp 次级色——
  修掉「文字贴卡片边」的丑源。

## 44. 四个新功能 + 两个修复：语言自动识别 / 低质量多模态回退 / 网页文字翻译 / 短行合并修复 / 地址栏跟随（2026-10-14 深夜）

用户点名四项（「1.网站语言自动识别 2.低质量的识别进行多模态模型识别 3.网页文字翻译（参考项目）
4.合并有问题：只有两个字的短行合并不到，参考参考文件」），外加一条新 bug（收藏页里站内跳转后
顶栏地址不刷新）。

### 一、短行合并不到（对应用户第 4 条，也是 §43 待取证第 2/3 条的可修部分）

- **根因**（`core-translate/OcrBlockMergeRules.kt`）：2026-10-03 收严时把参考项目的
  「`widthRatio ≥ 0.35` **或** 边缘/中心对齐」改成了「宽度比是**硬闸**（不足直接拒）+ 且」——
  只有几个字的短行（气泡末行、CAUTION 带）宽度比必然 < 0.35，即使居中/贴左也在对齐检查
  **之前**就被拒了。本轮读参考项目 `ocr-lines.js#shouldMergeLocalPaddleParagraphLines` 确认：
  最终判决是 `widthRatio ≥ 0.35 || leftAligned || rightAligned || centerClose`（「或」）。
- **修**：删掉宽度比硬闸，短行走「边缘对齐或中心接近即可并入段落」；两样都没有仍拒
  （`knownRegionRelaxesAlignmentButNotGap` 的两气泡现场回归不受影响 —— 那对宽度比 1.0、
  但既不对齐也不中心接近，靠的还是对齐闸而非宽度闸）。`sameKnownRegion` 的放宽保持原样。
- 单测：`OcrBlockMergeRulesTest` 新增 3 条（居中短末行合并 / 贴左短末行合并 /
  错位短块仍拒）。

### 二、网站语言自动识别（用户第 1 条）

- **新纯逻辑 `core-translate/SourceScriptDetector.kt`**：脚本判定对齐参考项目
  `shared/languages.js#resolveSourceLanguage`——谚文≥2 → ko、假名≥1 → ja、汉字≥2 →
  zh-cn/zh-tw（繁体专用字区分）、拉丁≥6 → en；优先级 ko > ja > zh > en；证据不足返回 null。
  另有 `recognitionFamily`（Paddle 的 rec 模型只有 ZH/JA/KO、en 走 ZH；ML Kit 的识别器
  en 单独一族）。
- **OCR 换模型重跑**（`ServiceLocator.EngineSelectingTextDetector`）：首遍结果的语言与配置
  **不同族**且证据 ≥2 字符时，用识别出的语言重跑一遍，两遍里「目标脚本字符」多的胜出
  （打平取重跑）。日志 `lang_detect configured= detected= first= rerun= chosen=`。
- **翻译源语言跟随**（`PageTranslationResolver.resolveTranslations`）：气泡文本检测出的语言
  与配置不符（≥2 字符）时，句子缓存/引擎分发/历史记录全按生效语言走；配置的语言选择器
  退化为「识别不出来时的回退」。日志 `translate_source_autodetect`。
- **开关**：`SettingsRepository.isAutoDetectSourceLanguageEnabled`（独立 pref，默认开），
  首页 OCR 卡 + 浏览器齿轮弹层各一行「自动识别语言」。

### 三、OCR 低质量回退多模态（用户第 2 条）

- **新纯逻辑 `core-translate/OcrQualityGate.kt`**：判据对齐参考项目
  `background/modules/vision-ocr.js` 的低质量词修复——①块空/文本空；②Paddle 平均分
  < 0.62 或弱分块（<0.72）占比 > 0.5；③读出的文字里连一个期望语言的字符都没有
  （en 不做脚本检查，拉丁哪儿都有，必误报）。
- **接入**（`EngineSelectingTextDetector`）：闸门通过且**云端 API 已配置**（translateEngine
  = CLOUD + baseUrl/key 非空）时，整图走现成的 `OpenAiVisionClient.detectTextBlocks`
  （此前无生产调用方）重读；「目标脚本字符更多才替换」（`visionBeatsLocal`）。
  位图超 4MP 等比缩小后编码 JPEG（`encodeBitmapForVision`）。空结果连续 3 次多模态也读不出
  就不再对「空」触发（防无字漫画反复烧 API），任意一次有收获即复位。
  日志 `ocr_vision_fallback local= vision= took= replace=`。
- **开关**：`SettingsRepository.isLowQualityVisionOcrEnabled`（默认开；没配云端 API 时是
  纯 no-op），首页 OCR 卡 + 齿轮弹层各一行「低质量时用多模态重读」。

### 四、网页文字翻译（用户第 3 条，参考项目 webpage-* 模块的 WebView 平移）

- **新模块 `app/BrowserWebpageTextScript.kt`**：页面侧 `window.__mtWebpageText`
  （collect/apply/restore）：
  - 筛选对齐参考项目 `webpage-scanner.js`：黑名单标签（SCRIPT/STYLE/CODE/PRE/TEXTAREA/
    INPUT/…，**BUTTON 不排除**——普通按钮文字要翻）、contenteditable、隐藏节点、插件自身
    UI（`[data-mt-id]/.__mt_overlay/.mt-overlay-root/...`）、纯标点/URL/代码形态；
    上限 1200 节点；
  - 回填**直接替换 `nodeValue`**（不包 span，参考项目 webpage-node-state.js 的理由：
    包 span 破坏站点 CSS/hydration），保留原文首尾空白；守卫：节点仍在文档且当前值
    仍等于原文（页面自己改过就跳过——模拟器实测 h1 被站点脚本改写后 restore 正确跳过）；
  - 安装与调用分两次 evaluate（不走 eval，严格 CSP 的站点会拦）。
- **Kotlin 链路**（`EmbeddedBrowserScreen.startWebpageTextTranslation`）：收集 → 页面级
  语言判定（页面语言 == 目标语言则整页跳过）→ 按批（24 段/1600 字符谁先到谁切）走
  **`PageTranslationResolver`**——句级缓存/术语表/引擎分发/历史与漫画链路完全同源，
  同一句话两条链路共享缓存 → 每批一 evaluate 回填（边翻边贴）。状态行走底栏状态行。
  齿轮弹层动作行「翻译页面文字」↔「恢复页面原文」两态；页面跳转（onPageStarted）复位。
  与漫画图链路互不干扰（图链路只碰 img/canvas，这里只碰文本节点）。
- 单测：`BrowserWebpageTextScriptTest` 8 条（解析/切批/超长单段成批/载荷拼装/JS 入口名）。
- **模拟器端到端**（emulator-5554，夹具 `.verify/web/webpage-text.html`）：
  `webpage_text_plan collected=5 batches=1 lang=en target=zh-cn` →
  `webpage_text_batch applied=5` → 标题/两段正文/按钮/链接全部中文、隐藏文本与 script 代码
  被跳过、状态行「已翻译 5 段网页文字」；「恢复页面原文」`restored=4`（h1 被页面自己改过，
  守卫正确跳过）→ 文本全部回到英文（截图 `.verify/47_translated.png` / `50_restored.png`）。

### 五、地址栏不跟随站内跳转（用户新报 bug）

- **根因**：地址胶囊显示 `pageUrl`，而它只在 `onPageStarted` 里更新；SPA 站内跳转
  （pushState/replaceState）不触发任何 WebViewClient 回调（代码注释里其实早已注意到
  这个特性，只是没处理地址显示）。
- **修**：`EmbeddedBrowserScreen` 的 WebViewClient 补 `doUpdateVisitedHistory`——URL 变化时
  只刷新 `pageUrl` 与站点适配器，**不动**渲染层注入/译文层/会话（页面没重载）。
- **模拟器验证**：夹具内 `history.pushState` 跳转 → 日志
  `url_updated source=doUpdateVisitedHistory`、顶栏地址同步变成新 URL（`.verify/48_pushstate.png`）。

### 六、验证汇总

- 单测全模块通过（`core-translate` 含 `SourceScriptDetectorTest` 8 条 +
  `OcrQualityGateTest` 8 条 + `OcrBlockMergeRulesTest` 3 条新增；`app` 含
  `BrowserWebpageTextScriptTest` 8 条）；JS 验收 **223/223**（渲染层本轮未动）；
  `:app:assembleDebug` 通过，APK 已装 emulator-5554 并完成上述端到端验证。
- 日志 tag 汇总：`lang_detect` / `translate_source_autodetect`（EngineSelecting）、
  `ocr_vision_fallback`（EngineSelecting）、`webpage_text_*`（EmbeddedBrowser）、
  `url_updated`（EmbeddedBrowser）。

### 未做 / 下一轮

1. **语言识别对 OCR「首遍即垃圾」的场景覆盖有限**：配置 en（默认）+ Paddle 走 ZH 模型读
   韩文页，若首遍输出全是垃圾（无谚文证据），换模型重跑不会触发——这条链路靠第 III 节的
   多模态回退兜底（需配云端 API）。要不要给 auto 加「先探测一遍」的轻量 pass，等真机日志。
2. 多模态回退目前按**整页**重读（参考项目按低置信词裁小图修复，更省 token）；
   等真机确认触发频率后决定要不要做词级裁剪。
3. 网页文字翻译 v1 没有视口优先调度（参考项目 viewport/near/background 三级队列）、
   没有逐节点语言跳过（只有页面级判定）、没有双语模式——先验证实用性再决定加不加。
4. §43 其余各条（斜排 deskew 取证 `paddle_lines_all`、同一句两处等）不变，仍等真机取样。

## 43. 用户 2026-10-14 夜间实测 6 条（安卓内嵌浏览器，Lezhin）：第 1 条已修，其余已定位待取证（2026-10-14）

### 报障清单（原始截图顺序）

| # | 症状 | 状态 |
| --- | --- | --- |
| 1 | 气泡原文透过译文可见（盖板时有时无/只盖一部分）——「同款问题」 | **已修**（本节） |
| 2 | 同一句被画两处：一个窄竖条（逐字换行）+ 正确的气泡 | 待取证（本节四、1） |
| 3 | 一行文字太少时不与相邻文字框合并（CAUTION 带、断行孤字同源） | 待取证（本节四、2） |
| 4 | 斜排原文（报纸页 ~20°）不跟随：盖板/译文都是水平大块 | 待排期（本节四、3） |
| 5 | 译文本身出错：「只是只是把把东西落在落在家里了。水水」 | 待取证（本节四、4） |
| 6 | 盖板/译文框太大（远超原文气泡） | 部分随第 1 条修复（本节二） |

### 一、第 1 条的根因（已定位、已修）

`mt-overlay-renderer.js#resolveCoverQuad` 少了参考项目 `cover-geometry.js` 的两条硬门槛，
`rotation_deg ≈ ±90` 被当成「斜排」→ **外接框被旋转 90°**：盖板变成**横条**（竖列原文大面积
露出）、外框还被撑成横跨画面的包围盒（第 6 条同源）。而 ±90 的语义是**竖排方向**，不是「歪了」——
检测器（`PaddleQuadGeometry.rotationDeg`：取较长边方向）对高而窄的框一律给 ±90°，
`TextQuadGeometry.quadOf` 把它原样写进 `Bubble.rotationDeg`（浏览器链路只有
`pixelTiltDegFromPercentQuad` 那条（接缝部件）带了 60° 上限）。

- 修复（`app/src/main/assets/mt-overlay-renderer.js`）：
  1. 新增 `COVER_ROTATION_NOISE_DEG = 2`，`rotationTilted = |rot| > 2 && |rot| < 60`
     （与 `RENDER_ROTATION_VERTICAL_MIN_DEG` 同一口径）；
  2. 无四边形分支与兜底分支的 `rotateBoxQuad` 也跟着 `rotationTilted` 走（竖排/噪声不旋转）；
  3. 裁剪层不再额外 `rotate()`（倾角只由 quad 的 clip-path 表达，此前会转两次）。
- 回归闸门（`app/src/test/js/mt-overlay-acceptance.test.js` §17，4 条）：
  - 竖排（89.97° + 竖列四边形）盖板必须**高 > 宽**、无四边形时同理；
  - 亚 2°（-0.6°）必须**不旋转**且框 = 原框；
  - 真斜排（12°）行为不变（形状走 clip-path、不叠加节点旋转）。
- **已验证用例会红**：把渲染器临时改回修复前口径 → `FAILED 3/223`（两条竖排用例显示盖板
  变成 `60.0% × 10.0%` 的横条、噪声用例框被撑到 `40.10% × 10.42%`）；恢复后
  `ALL_OK 223/223`。

### 二、与第 6 条的关系

±90° 被旋转会同时产生「横条盖板」和「外框被撑成包围盒」两种形态（旋转后 bounds 交换宽高）。
第 6 条里那种「白盒远大于气泡」若仍能复现，按本节四、5 取样 —— 剩下可能是盖板框取到了
容器/背景估计（§39/§40 那一类），与倾角无关。

### 三、待真机复测

- [ ] 同款现场（Lezhin 53 话附近、译文盖住原文的那些气泡）重新翻译后：原文是否被完全盖住、
      盖板尺寸是否贴合原文；`adb logcat -s EmbeddedBrowser:V TranslationPerf:V` 抓
      `scene_ok` 一行；有 `rotation_deg≈±90` 的气泡重点看。

### 四、其余各条的定位与需要的取证

**已取样现场（用户唯一能复现的：47 话 13/74 页，含报纸斜排标题 + 多处跨页碎片）**

真机实测（emulator-5554，2026-10-14 07:34，`TranslationPerf` / `EmbeddedBrowser`）：

```
ocr_blocks_all  blocks=5 img=1280x2720 :: … ˌ 네 번째 살인미수에서 @188,1956,1019x452 ˌ …
ink_tilt        |b0 lineH=452.7 quad=0.0 lines=1 lb=0 poly=0 maskQuad=0 vertical=false
slice_classify  d0=cross（跨下边界）…
seam_dispatch   own=mt39 next=mt29 ok=true bubbles=1 covers=1 texts=[네 번째 살인미수에서 벗어 아→远离第四次谋杀的人数]
```
DOM 探针（CDP）：接缝带 root `mt39|mt29` 里那个气泡的
`data-original = "네 번째 살인미수에서 벗어 아니 레온 데븐포트"`、译文 `远离第四次谋杀的人数`、
框 `97.51% × 93.39%` —— 就是用户截图里那块「横着盖住报纸」的东西。

**两条根因（同一条链）**：
1. **识别把倾斜的标题读坏了**：真实标题是「네 번째 살인미수에서 벗어**난** 레온 데븐포트」，
   倾斜 ~12°；参考项目在 OCR 服务侧做 deskew（结果 JSON 里 `deskew: true`，本轮离线复跑
   同一张图读出的就是正确的 `에서 벗어`），**安卓端本地 PaddleOCR 只处理 ±90° 方向**
   （`PaddleQuadGeometry.selectBestOrientation`），小角度倾斜不 deskew → `난` 被读成 `아니`
   → 原文被污染 → 译文跟着错（同一页更早一次渲染译文还是对的「脱身的莱昂·达文波特」）。
   这一类同时解释了用户 #5（译文莫名其妙）的形态。
2. **倾角没有传给渲染层**：`ink_tilt` 里 `quad=0.0 poly=0`（`TextQuadGeometry` 只对**单框**组合
   透传 polygon/rotationDeg；跨页合并 / 多框块一律 null），于是那块大标题按轴对齐渲染成
   水平大块（用户 #4 的形态），盖板 = 整条接缝带（97.5% × 93.4%）。

**下一步（按此顺序做）**：
- ~~B. 倾角**多框也透传**~~ ✅ **已做（2026-10-14）**：`PaddleOcrBlockMerger.mergeGroupToBlock`
  对「组内每框都带四边形、倾角落在 2°..60°、互相偏差 ≤8°」的合并组，写回**最小外接矩形**
  四边形（`mergedTiltQuadOf`，像素空间绕公共角转正取 AABB 再转回）；倾角不一致 / 缺四边形 /
  竖排（≥60°）仍保持轴对齐（原 2026-09-29 的顾虑不变）。`TextBlock` 没有 rotationDeg 字段，
  倾角由消费端从四边形算（`TextQuadGeometry.rotationDeg` + 渲染层 aspect 校正）。
  单测：`PaddleOcrBlockMergerTest` 新增 3 条（一致倾角保留 12°、角度矛盾丢弃、竖排/缺框丢弃）
  并把原有 `mergedGroupDropsPolygonToAvoidWrongTilt` 改成「不一致才丢」的口径；
  `:core-translate:testDebugUnitTest` 143 通过 / `:app:testDebugUnitTest` 249 通过 / JS 验收 223。
- A. **「난 → 아니」到底是识别器输出还是合并引入**（还没定，先取证）：合并前新增行级日志
  `PaddleOcrLocalTextDetector` → `paddle_lines_all raw=N img=WxH :: 文本@x,y,WxH,rot=角度 ˌ …`
  （`adb logcat -s PaddleOcr:V`）。判断口径：若 `아니` 已出现在某一行里 → 是检测/识别（crop 或
  条带拼接）的问题，再看那一行的 `rot=` 与框位置；若行里没有、只有合并后才有 → 是后聚合。
  拿到这一行再决定要不要在本地 PaddleOCR 里加小角度 deskew（对齐参考项目 `crop_geometry.py`）。
- C. 之后再看接缝带那条 `texts=[…]` 的框是否还需要按倾角收窄。

1. **同一句两处（窄竖条 + 气泡）**：竖条 = 合并后的整段文本被塞进**小气泡的窄框**（逐字换行），
   另一处 = 长气泡自己那份。嫌疑顺序：`BubbleFirstRegionPlanner` 的分组/区域归属
   （小气泡 region 抢到整段文本）→ `buildBubblesFromAssignment` 的框来源。
   需要：复现页日志（`ocr_blocks_all` / `block_merge_reject` / `bubble_first_result_stats`）。
2. **短行不合并**：判据在 `BubbleFirstRegionPlanner`（间隙/重叠/中心距）；上面那两组行块
   （间隙 22px ≈ 0.46 行高、重叠 0.67）在本轮实测数据里属于**应该合并**的一类，
   若真机没合并，说明卡在**区域归属**（气泡区域优先）而不是纯邻接判据 —— 先用
   `block_merge_reject` 那一行确认卡在哪条。
3. **斜排原文（可做，方向已明确）**：把倾角证据从「单框 polygon」放宽到**多框合并块**：
   在**像素空间**对合并块的各框角点取「最长一致边方向」（各框倾角互相在 ±8° 内才采信），
   写进 `Bubble.rotationDeg`；渲染侧已支持 aspect 校正后的斜排（`applyAspectCorrectedTilt`），
   盖板侧本轮已修竖排/噪声两条门槛，只差喂进倾角。
4. **译文出错（叠词 + 물건→水）**：两种可能一眼可分 ——（a）送翻译的**原文**本身就重复
   （合并把同一段读了两遍）；(b) 翻译引擎（本地 ML Kit？）复读。需要：该页 + 当前翻译引擎设置 +
   同一页换 API 引擎的对照截图。
5. **盖板太大**：需要 `ink_tilt` / `cover_outline` 两行（容器量测与轮廓裁剪结果）+ 截图，
   用来判断是「字形框本身量大了」还是「轮廓裁剪被放弃后退回矩形」。

## 42.截页「三覆盖层」（晚邻接竞态）已修：B 侧补建接缝带（2026-10-14）

### 用户报障（承接 §40 未做项）

> 截页那里有三个覆盖层：①「笼子!!死了全速」= 第一二行的译文、位置正确；
> ②「[笼子!! 要退出连接…」= 吸收了上面的文字、整段译文，但**起点在第二页开头**、
> 整块向下**超出气泡框**；③「即使你…」位置正确。
> 截断出现在①和②中间、第二行底部偏上一点。

### 复现（新夹具 `.verify/web/seam-race.html`）

与 `seam-after-line2.html` 同一素材，但**下半张切片延迟 90 秒插入**（模拟懒加载：
上一张处理完时下一张还没出现）→ 模拟器稳定复现：
- A（`seamLine2A.png`）：`slice_classify owned=1 cross=0` → 整块画掉（覆盖层 1，根被 `overflow:hidden` 裁在缝上 = 用户说的「截断」）；
- B（`seamLine2B.png`，迟到 90s）：`orphan_adopted=1` → 整段认领重画（覆盖层 2，从缝口起排 → 向下溢出）；
- `seam_scene mode=none`（A 没建带）、`incoming=0`（没有移交）→ 没有任何机制消掉重复。

### 修复（方向 A + 门控收窄）

1. 新纯逻辑 `app/SeamRaceBand.kt`：把「A 贴底的泡 + B 贴顶的泡」按**文本（[HandoffTextMatch]
   字符覆盖率 ≥ 0.7）+ 几何（A 泡 y+h ≥ 92%、B 泡 y ≤ 8%）**匹配，给出接缝带几何
   （上一张图像素系、跨两张图）、带内百分比的排版/盖板框与两个待摘 id；
2. `EmbeddedBrowserScreen`：B 的场景上屏后调 `tryLateSeamBand` —— 触发条件全部收窄
   （B 有紧邻上一张、A/B 场景都在屏、A 没带过带、B 泡是实底、文本匹配过），
   命中就补发一条与正常路径同构的接缝带（`seam_dispatch` 复用），成功后
   `seam_suppress` 摘掉 A/B 两边重复块，并登记 `seamBySrc`（「原文→译文」贴回时会重发）；
3. 盖板避让：带盖板 = A/B 盖板并集，**被当前图其它气泡的顶/底收边**——
   认领框常比真实气泡高一点，不收边会盖掉下一个气泡的第一行（夹具实测并截图确认）。

### 验证（emulator-5556）

```
seam_race_band own=mt1 next=mt2 ok=true prev=b0 cur=b0 score=0.94 band=213x156@130,182
seam_dispatch   own=mt1 next=mt2 ok=true bubbles=1 covers=1
seam_suppress   image=mt1 bubbles=1 removed=2
seam_suppress   image=mt2 bubbles=1 removed=2
```

CDP：`__mt_seam_root=1`，可见节点 = 接缝带 1 份 + 下方气泡 1 份，A 的重复块 `visibility:hidden`
（离屏 -823px）。截图 `.verify/mt_seam_race_fixed2.png`：跨缝句一块盖板 + 一份译文、
缝口无截断、不再溢出；下方气泡首行「即使你得到一个徽」完整（修复前被带盖板压掉）。
单测：`SeamRaceBandTest` 8 条；全模块 **577 通过 / 0 失败**；JS 验收 **219/219**。

### 未做 / 下一轮

1. 非实底（旁白/插画底）跨缝句不补带（需要上一张的清理图纹理，竞态时已回收）——
   仍会双画；要修得让上一张的清理图带存活一小段（或改用本图的纹理做带）；
2. 斜排跨缝句不补带（四边形/倾角在带坐标系里要整套重算）；
3. 若 A 的泡底 < 92%（离缝较远）但确实是同一句，不匹配（宁可漏补，不乱摘）。

### 二修（用户 2026-10-14 追加：翻下去再滑上来、图片重新加载后同一句出现两次）

**原因**：阅读器把 `<img>` 换成新 blob URL（新元素 / 新 `data-mt-id`）后，接缝带的
`seamBySrc` 注册按**旧 src** 对不上 → 既找不到带（不重发），两半的抑制登记也失效 →
「原文→译文」贴回 / 重新翻译后，同一句又画两遍。

**修**：贴回分支补一次与翻译路径同源的 `tryLateSeamBand`（按几何贴边 + 文本匹配，
用**当前**元素 id 下发带并重新登记两边的抑制）。

**验证**：夹具 `seam-race.html` 增加「150s 后用新 blob URL 重建两张图」；
emulator-5556 实测：重建后 `seam_dispatch own=mt3 next=mt4 ok=true` +
`seam_suppress image=mt3 removed=2` / `image=mt4 removed=2`，
CDP 可见节点 = 带 1 份 + 下方气泡 1 份（旧带节点 0 尺寸已失效），
截图 `.verify/mt_seam_reshow.png`：无重复。

## 41.「原文回退 + 断行孤字/断在词中 + 盖板锯齿露原文」三连修（2026-10-14）

### 用户报的症状（三项）

> 1. 用 API 翻译的时候经常出现原文回退。是因为没有重试机制，还是等待时间太短？
> 2. 排版有问题，会出现有些行只有一两个字的状况。字最好模仿原文，不能模仿就直接均匀点。
> 3. （截图）背景不是实心的、呈锯齿状，无法完全盖住原文；断行把「讨厌它」劈成「讨｜厌它」。

### 定位

1. **原文回退**（`OpenAiVisionClient`）：
   - 超时本身很宽裕（read 120s），有重试阶梯但只覆盖「思考参数/`response_format` 被拒」两种降级；
   - 瞬时错误（超时/429/5xx）直接抛 → 整页「翻译失败，已显示原文」；
   - **解析失败静默整批返回原文**（`translate_parse_fallback`，用户无感知）；关思考时 `max_tokens=2048`
     对一页多句的 JSON 容易截断 → 非法 JSON → 命中该静默分支。
2. **排版**：三条渲染链路各自贪心断行（CSS / StaticLayout），字符数均衡只在「行数 > 1」的
   JS 路径上有，且按字数不按像素宽、断点可落在词中间。
3. **盖板锯齿/露原文**（`interiorOutlinePolygonPercent`）：纯色盖板按「容器逐行轮廓」裁剪，
   轮廓只有「弦宽过滤」一道防线 —— 走向被笔画卡住的窄行照样进多边形，
   **裁切切进字形区**（缺口处原文/背景透出来；逐行台阶 = 锯齿）。

### 修复

1. **原文回退三件套**（`core-translate/OpenAiVisionClient.kt`，2026-10-14）：
   - 瞬时错误退避重试：连接失败/超时（无响应）、408/425/429/5xx → 最多 3 次、600ms×n 退避，
     日志 `request_retry_transient`；
   - 解析失败/截断重试：`finish_reason=length` 或 JSON 解析失败 → 多句**对半拆批**（≤2 层，
     日志 `translate_split_retry`），单句换 `json_format=false` 重发（`translate_parse_retry`）；
     仍失败才 `translate_parse_giveup`；
   - 单句粒度重试：解析成功但「译文 == 原文」的句子单独再发一次（`sentence_retry`），
     与缓存层 `skip_noop` 同判据；返回 `TextTranslationOutcome.failedIndices` →
     `PageTranslationResolver` 给出「云端翻译部分句子未生效（N/M 句已显示原文）」提示（不再静默）；
   - `max_tokens` 跟着句子数走（`max(2048, 句数×96)`，上限 8192）。
2. **像素感知均衡断行**（三条链路统一，2026-10-14）：
   - 新纯逻辑 `core-translate/BalancedLineBreaker.kt`（ICU 词典分词 + 实测宽度 DP：
     词边界断行、标点禁则[行首不出现收尾标点/行尾不留开括号]、标点后断行折扣、
     单单元成行/末行过短罚、行宽约束）+ 单测 `BalancedLineBreakerTest`；
   - JS 渲染层同权重实现（`breakBalancedLines`/`formatBalancedLines`/`rebalanceTextNode`，
     日志 `MTBREAK`）：字号拟合后按**当前行数**重排（行数不变才采用），canvas 测宽、
     退化到字宽估算；`source_line_count` 仍用于挂载时的首排；
   - 悬浮球链路 `OverlayController.rebalancedBubbleText`、整图 PNG `WebtoonImageTranslator.balancedDrawText`
     同样「保持贪心行数」重排（断不开保持现状）。
3. **盖板轮廓加固**（`app/CoverOutlinePolygon.kt`，替换 `interiorOutlinePolygonPercent`）：
   - **墨迹守卫**：落在文字行带内的轮廓行不许窄于该行带的字形框（多行按行带分别守），
     窄了就往回扩 —— 裁剪永远不切进字形区，「缺口/露原文」从根上消除；
   - 整体外扩（行高 5%，钳 2–6px）吃掉抗锯齿/亚像素误差；
   - 端行延到盖板上下沿、弦宽过滤、退化整体放弃（落回矩形）等既有行为保留；
   - 诊断一行 `cover_outline b0=rows/drop/clamp(+px)/dil`（每张图一条）。

### 验证

- 单测全模块 **569 通过 / 0 失败**（新增 `CoverOutlinePolygonTest` 8 条、`BalancedLineBreakerTest` 9 条、
  `OpenAiVisionClientTest` 新增 6 条：瞬时错误判据 + 解析失败标记）；
- JS 验收 **219/219**（新增均衡断行 9 条）；
- 模拟器（emulator-5556，`ellipse-bubble.html` 灰云椭圆夹具）：`solid_upgrade` 后
  `cover_outline: b0=rows18/drop0/clamp5(+19px)/dil2` —— 5 行轮廓本会切进字形带，被守卫回扩；
  DOM 探针 `--mt-region-clip` 已覆盖字形带（此前会被 333px 的容器最窄处裁掉一截）；
  截图：译文 4 行、无孤字行、原文无残留。

### 未做 / 下一轮

1. 「模仿原文逐行断点」需要把**原文逐行文本**（`sourceLines`）随 Bubble 带下来（当前只有行数），
   本轮先落到「均匀 + 词边界」，逐行模仿留待后续；
2. 竖排（`mt-jp-vertical` / `VerticalTextView`）不参与重排（列方向均衡语义不同）；
3. 悬浮球链路的重排按**拟合字号**计算，用户手动放大字号（`fontScale`）后不重排。

## 40.「字号/位置以原文为基准」落法 + 盖板不实心修复 + 截页三覆盖层定位（2026-10-14）

### 用户规则（本轮一切改动的依据）

> 1. 译文的位置和字号，以原文为基准。不要为了「让译文更合适」去改 layoutRect，也不要横向或纵向收窄。
> 2. 唯一的例外：译文太长、按原文字号装不下时，才自适应缩小字号。
> 3. 不要顺手改别的东西；有别的问题先说，不要直接改。

### 改动一：排版框 = 字形框原样（§39 口径的收口）

`resolveFinalBubbles` 里 layoutRect 不再做任何加工：删掉 ±0.2 行高的垂直外扩、删掉
interiorCap 的横向扩宽（1.3×/容器）与纵向削高——那些都是在挪译文。字号基线本就来自
四边形厚度/字形框，不受排版框影响；装不下由渲染层二分缩字号（唯一允许的调整）。
`resolveInteriorCap` 的逐行扫描**保留**，但只喂盖板轮廓裁剪（regionPolygonPercent，防椭圆白肩），
不再参与排版。验收：文字在盒内双居中，对称改动不移动中心；短译文位置/字号与改前一致。

### 改动二：逐行框贯通——字号与盖板的「原文」量准（用户截图：译文比原文大 1/3、白盒戳出气泡）

**根因**（`ink_tilt` 探针钉死）：同一张图上 4 行泡 `lineH=45.3`、相邻 5 行泡 `34.9` ——
ML Kit 块级框偏松（含行距内边距，粘到气泡描边时 OTSU 收不回来），「块框高 ÷ 行数」把字号
基线系统性放大 ~1/3，盖板（= 块框 + pad）随之比原文大一圈。

**修**：ML Kit 自带的逐行 boundingBox 贯通到消费点：
- `TextBlock.lineBoxes` / `Bubble.lineBoxes`（百分比，坐标系同 x/y/w/h；Paddle/合并泡为 null 走老路径）；
- `MlKitLocalTextDetector` 带出逐行框（除回检测缩放）；`BubbleFirstRegionPlanner.buildBubbleFromBlocks`
  与 `WebtoonImageTranslator.buildLocalBubbleFromGroup` 换算成百分比；
- `resolveFinalBubbles`：**字形区 = 行框并集**（横排；斜排仍用墨迹最小外接矩形）、
  **字号基线 = 行高中位数**（竖排取列宽，`TextLayoutMetrics.medianLineBoxDimPx`，中位数抗单行离群）；
  老口径（块框 ÷ 行数）只在拿不到逐行框时兜底。
- 单测：`TextLayoutMetricsTest` +4 条（中位数/偶数取上中位/竖排列宽/退化框跳过）。

### 改动三：盖板「不实心/原文露出」（用户截图两例：韩文透过盖板可见）

**根因**（CDP 取证）：实底盖板 = `::before` 画 `--mt-adaptive-bg`，被 `--mt-region-clip`
（容器逐行轮廓多边形）裁剪。OCR 原框紧贴文字时，`BubbleInteriorScanner` 的扫描行**每行都穿过
密集字形**，走向被行内字间空隙卡住，量出的「弦」是字间空隙（真机取证：左边界在 37%↔48% 之间
来回跳），多边形自交成锯齿 → 盖板整块被裁没、原文全露。违反该函数自己注释的原则
「宁可不裁，也不能把盖板裁出缺口、露出原文」。

**修**：`interiorOutlinePolygonPercent` 加逐行弦宽防线——弦 < 最大弦 ×45%（`OUTLINE_ROW_MIN_CHORD_RATIO`）
的行按文字噪声丢弃；可用行不足 3 行整体放弃，落回矩形盖板（整块盖住原文，白肩是可接受的次坏解）。
另外容器扫描输入改回宽松的精修内容框（行框并集会让每行都穿过文字，见 `resolveFinalBubbles` 注释）。

### 验证（emulator-5556，Lezhin gamesal 第 1 话）

- 어린아이 泡（原症状现场）：修复前韩文全露、无盖板；修复后白色盖板完全盖住原文，
  译文两行贴原文位置、字号与原文一致（`.verify/90_chordfix.png`）。
- 逐行框生效：探针 `lb=N` 与 `lines=N` 全对齐，行高离群值（45+）消失；
  「这就是在这…」泡字号 22.9px → 18.1px（回到原文量级）。
- 接缝 7/8 页终态：笼子泡一段完整译文贴原文、无叠影无溢出；악질들泡 3 行贴原文（`.verify/92_seam_final.png`）。
- 全模块单测通过（新增 4 条）。

### 未做 / 下一轮：截页「三覆盖层」（用户 2026-10-14 详细报障，已定位未修）

用户描述与本轮日志对上的链条：**晚邻接竞态**。
1. 页 7 在邻接建立前就完成翻译提交（`scene_ok … cross=0`；`band_pair adjacent=true` 晚 2ms）→
   自己渲染泡上半（覆盖层 1「Ceilie 是!!死了全速」，位置正确）；
2. 页 8 首扫后 `seam_strip_sentence_cut` 触发条带加高重跑（2544→2688），重跑检出跨上边界泡 →
   `seam_dispatch own=mt6 next=mt7` 建带，带文本 = 吸收后的**整段**译文，带框被 `limitTop=topH`
   夹到缝上 → 整段译文从缝口起排 → 盖板+译文向下溢出气泡（覆盖层 2，用户描述完全吻合）；
3. 没有任何机制回溯抑制页 7 已渲染的 own 泡 → 1+2 同时在屏。
下一轮方向（任一）：A. 带挂载时按吸收文本/几何回溯隐藏前页同泡；B. 邻接晚到时用缓存内容+新条带
重跑前页归属（content_reuse 已有缓存，只缺重跑触发）；C. 下边界附近泡在邻图缺席时暂缓渲染。
另：覆盖层 1 的「Ceilie」是 ML Kit 对「케이지라고요」的本地译名质量问题，与几何无关。

## 39.「超出太多了吧」：白底同色页面量不到气泡轮廓 + 块内多行被算成一行（2026-10-14）

### 用户报的症状（附前后对照图）

> 「这里为什么会这样。超出太多了吧。这个位置」
> 译文比原文大一截、整块（连字号）戳出气泡；同一页另一个气泡也一样。

### 定位（模拟器复刻：白底面板 + 高椭圆泡 + 原文只占上半）

新夹具 `scripts/make_white_ellipse_fixture.py` → `.verify/web/white-ellipse.html`。
第一次复刻（`.verify/93_after.png`）完全重现用户截图，日志给出两个根因：

1. **「容器」量成了整页白底**：气泡是白的、面板也是白的 → 走向跨过那 3px 描边后**同一颜色**，
   于是一路走到画面边缘。`ink_tilt` 里 `interior_cap=213x659 mid=620` —— 中点行宽 620 =
   整页宽；逐行最窄处算出一个乱值 213（撞上椭圆描边的切线行）→ 排版框被压成一根 213px 窄柱
   → 译文挤成 6 行、整块戳出气泡。
2. **译文允许比原文宽 30%**：排版框 = 字形框每侧外扩 15%（朝气泡外框方向）。白底页面上
   量不到轮廓时，这个外扩就是纯粹的溢出预算（真机：4 行原文 420px 宽 → 译文铺满 464px，
   而气泡弦长只有 409）。
3. **ML Kit 把两行并成一个块 → 行数少算一行**：`lineCount=3`（实际 4 行）→
   `行高 = 框高 ÷ 行数` 从 42.5 变 70 → `font_height_percent` 翻倍 → 译文字号大一截。

### 修复

1. **`BubbleInteriorScanner.Interior.isTrustworthyContainer`**（新）：容器「贴着画面边缘」或
   「比字形框宽 > 2× / 高 > 2.6×」= 量到的是页面/面板，不是气泡 → 不采信（不收窄、也不外扩）。
   灰云背景上的椭圆泡（容器有边界）仍然采信 ✓。
2. **横向外扩必须有证据**（`WebtoonImageTranslator.resolveFinalBubbles`）：
   排版框从字形框出发，**默认就是字形框宽度**；只有量到可信容器时才允许扩到
   `min(1.3×字形宽, 容器逐行最窄处)`。删掉了 `growTowardOuter`（连同它 15% 的溢出预算）。
   依据：用户 2026-10-13 定的规则「字号跟原文，装不下才自适应缩小」—— 译文不该占**比原文更大**
   的面积。
3. **`TextLayoutMetrics.countVisualLines` 改成「按组求和块内行数」**：块自带的 `lineCount`
   （ML Kit = `block.lines`）以前被丢掉，两行并一块只算一行 → 行高翻倍 → 字号翻倍。
   单测 `blockSpanningTwoLinesCountsBoth` / `lineCountOneKeepsLegacyBehaviour` 钉住。

### 验证

- 夹具复刻 → 修复后同页（`.verify/95_after.png`）：两个气泡的译文都是**原字号**
  （CDP：`font=34.8px`，`lines=4`，`srcPct=6.07`（= 42.5px 行高，真值 44）），
  内容完全落在气泡内；修复前是同页的 70px 行高 + 5 行戳出气泡。
- 回归（灰云椭圆夹具 `.verify/96*`）：容器仍被采信，逐行最窄处按**每行**收窄
  （行数修对后 cap 从 401 变 333）→ 译文比原文略小、但不越出轮廓（用户规则：装不下才缩）。
- 单测全模块 **542 通过 / 0 失败**（新增 2 条行数用例 + 3 条容器可信度用例）；
  JS 验收 **210/210**。

### 未做 / 下一轮

1. 逐行最窄处是「单值上限」：译文所有行都被最窄那一行（通常是首行/末行）约束，
   字号可能比理论最优小一点。要更贴可以给渲染层下发**逐行可用宽度**（现在只下发一个宽度）；
2. 斜排（四边形）仍走原口径，不吃这套收窄/外扩规则。

## 38.「悬浮球点不动」= 点球停止时 SIGABRT（§31 遗留崩溃定位并修复）（2026-10-14）

### 用户报的症状

> 「不知道为什么悬浮球点不动」

### 复现与定位（模拟器 emulator-5556，本轮全自动）

- 点球**开始**翻译：正常；**再点一次（停止）**：进程 `Fatal signal 6 (SIGABRT)`，
  `Force finishing activity com.manga.translator.app/.MainActivity` → 画面回到桌面。
  连续 3 轮 start/stop 复现率 100%，用户看到的正是「点球之后什么都没了/点不动」。
- tombstone（`/data/tombstones` + `logcat -b crash`）钉死根因：

```
Abort message: 'No pending exception expected: kotlinx.coroutines.JobCancellationException:
                StandaloneCoroutine was cancelled (Throwable with no stack trace)'
#04 art::Thread::AssertNoPendingException
#05 art::ClassLinker::FindClass            ← 异常还在 pending 时解析「冷路径」里的类/字段
#09 art::interpreter::FindFieldSlow
#13 …app.EmbeddedBrowserScre…（解释器帧）
#29 kotlin.coroutines.jvm.internal.BaseContinuationImpl.resumeWith
#31 androidx.compose.ui.platform.AndroidUiDispatcher.performTrampolineDispatch
```

  即：**取消异常穿过会话的 suspend 状态机**，ART 解释器在「pending 异常 + 首次解析某个字段」
  时触发断言 → abort。会话每次运行都是新进程里的**第一次**走取消路径，所以必现。
  与 §31 记录的那条未修 SIGABRT（`String cannot be cast to Function0` 的 pending 异常）是同一处。

### 修复（`EmbeddedBrowserScreen.kt`）

1. **协作式停止**：`stopSession` 不再 `job.cancel()`，只 `session.token += 1`
   （会话在下一轮 `onSessionActive()` 检查时自己退出，最多等一个 1.2s 轮询间隔）；
   旧会话收尾期间不再写状态行（`reportStatus` 加 token 守卫）、不再上屏/登记结果
   （结果出口加 token 检查 + 回收跨图贴片，避免每停一次漏一批位图）。
2. **会话专用作用域** `sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)`：
   不再用 `rememberCoroutineScope()`（它在组合销毁时会取消协程 → 同样的崩溃路径）。
   截图翻译 / 截图贴回也改用它（同样会碰 WebView）。
3. **离开页面不再立刻 destroy WebView**：`onDispose` 先把 token 置停，等会话真正结束
   （`job.invokeOnCompletion` → `mainHandler.post`）才 `webView.destroy()` + 取消会话作用域；
   避免「会话还卡在 evaluateJavascript 里、WebView 已被销毁」的第二条崩溃路径。
4. 悬浮球手势 lambda 的**陈旧状态**修复：`pointerInput(Unit)` 的 lambda 只在首次组合创建，
   直接读 `running/reShowBusy/onPrimaryTap` 会永远停在第一次的值（实测：点「停止」时日志里
   `running` 仍是 false）。改用 `rememberUpdatedState`；贴回中忽略点击时也补一条日志
   （`ball_tap_ignored reason=reshow_busy`，以前是静默忽略）。
5. 系统悬浮球链路（`CaptureForegroundService`）补诊断：`translateJob` 在跑时的点击以前**静默
   return**，现在打 `floating_tap_busy overlay_active=…`（「点不动」排查时能区分「没收到点击」
   与「收到了但被挡掉」）。

### 验证

- 模拟器（新包）：start → stop → start 连点 3 轮 **pid 不变、无 SIGABRT**；
  会话运行中「离开网页」→ pid 不变、无崩溃；日志 `session_stop … cooperative=true`；
  点球时 `ball_primary_tap running=true/false` 与真实状态一致（修复前恒为 false）。
- 系统悬浮球（首页「启动服务」+ appops 放行录屏）：点球 → 翻译并覆写成功；译文层在时再点 →
  `floating_tap_restore_original`；全程无崩溃。
- 单测全模块 **537 通过 / 0 失败**；JS 验收 **210/210**。

### 未做

- 协作式停止让「停止」最多晚 ~1.2s 生效（球立刻变回可点、状态行立刻显示「已停止 · 译文保留」，
  只是后台可能还在跑完手上这一张）。要更快只能在取消路径上做手术（风险高，见上）。
- `CaptureForegroundService` 的 `translateJob?.cancel()`（onDestroy / resetActiveSession）保持原样：
  语义上确实要中断，且本轮无法在设备上稳定复现那两条路径的崩溃；已补诊断，等下一份日志。

## 37.「重复译文 / 纯色泡却用清理图 / 译文戳出气泡框」三连修（2026-10-13）

### 用户报的三条（截图 + 文字）

1. **「向下划后再次向上划的时候可能会出现重复的译文」**；
2. **「这个截页处的气泡框是纯色背景，但是它用的是清理图。希望处理为 solid」**；
3. **「ML Kit 的 OCR 识别有的时候文字会超出气泡框」**、**「paddle 的识别的清理图是在正常的位置，但是文字不会自适应缩小」**。

### 修复

1. **接缝抑制在场景重建后失效**（`mt-overlay-renderer.js`）：懒加载站点滚动时把 `<img>` 换成新
   blob URL（内容不变）→ 会话按内容指纹复用场景重新下发 → `applyScene` 建新 root，被
   `suppressBubble` 摘掉的那半块又跟着回来了；接缝带还活着 → 同一句台词画两遍。
   修：`rebindSuppressedNodes` —— 同名 `data-mt-layer` 的抑制登记在重建时**换绑到新 root**
   （`rebuilt.suppressed=N` 上进诊断），接缝层失效时仍能贴回新 root。
   另修**贴回路径拿错「下一张」**（`EmbeddedBrowserScreen`）：重发接缝时用的是「扫描顺序的下一张」
   而不是几何紧邻的那一张（扫描序不保证是文档序）→ `PendingSeam.nextSrc` 对不上 → 接缝层不重发、
   被它顶掉的半块也不补摘 = **永久两半各画一份**。现在与正常翻译路径共用
   `SeamNeighbourPolicy.successor`。
2. **纯色气泡走清理图**（`bubble_region_stats detected=0` 的页面占多数 → 所有气泡 `bg_type=none`
   → 盖板从 inpaint 清理图裁切 → 白气泡边上留灰痕）。修：**量出来的**平底色判据升级成 `solid`
   （对齐参考项目 `bubble-colors.js` 的 adaptiveBackground），两条证据任一成立即可：
   ① 外圈一致率 ≥ 0.92 且底色够亮（`BubbleBackgroundPolicy`）；
   ② 容器内部量测（`BubbleInteriorScanner.Interior.isFlatBrightContainer`）—— 真机夹具实测
   外圈只有 0.82（OCR 框比气泡宽，环的两端落在气泡外），靠内部一致率 0.99 升级成功。
   日志 `solid_upgrade count=1 evidence=ring0.82/flat0.99`。
3. **译文戳出气泡框**（排版框 = 字形框每侧扩 15%，而气泡轮廓不是矩形；ML Kit 的块级框还偏松）。
   修：`BubbleInteriorScanner` 从字形框中心向外逐行量容器边界（跨笔画、撞轮廓即停），
   按**原文字行数**分带取最窄可用宽度 → 排版框宽度上限（`ink_tilt` 的 `interior_cap=`）；
   另外把逐行轮廓折成 `region_polygon` 下发给渲染层，**纯色盖板按轮廓裁剪** ——
   否则椭圆/圆角泡收腰处会在轮廓外露出一块白肩（真机夹具实测 445px 框比轮廓宽 18px/侧）。
   只在量到「不比字形框窄的容器」且底色亮、内部一致率 ≥ 0.92 时生效；斜排（四边形/倾角 > 2°）
   跳过（逐行量的是水平弦）。装不下由渲染层按既有规则缩字号（用户规则：字号跟原文，装不下才缩）。

### 验证

- 单测：全模块 **537 通过 / 0 失败**（新增 `BubbleBackgroundPolicyTest` 7 条、
  `BubbleInteriorScannerTest` 8 条）；JS 验收 **210/210**（新增 §16 场景重建后抑制仍生效 9 条）。
- 模拟器（emulator-5556，debug 包）：
  - 新夹具 `.verify/web/ellipse-bubble.html`（椭圆白气泡 + 灰云背景 + 4 行韩文；生成脚本
    `scripts/make_ellipse_bubble_fixture.py`）。修前（旧包）：盖板是 inpaint 灰痕、译文左右戳出椭圆
    （`.verify/70_before_shot.png`）；修后：`solid_upgrade … ring0.82/flat0.99`、
    `interior_cap=401x347`、盖板纯白且按轮廓裁剪、译文在椭圆内（`.verify/74_after_shot.png`）。
  - 新夹具 `.verify/web/seam-rotate.html`（接缝链 + 每 6 秒轮换 blob URL，复现「滚动重建」）：
    30 秒内含 5 次轮换/重建，DOM 探针 202 次采样里同一句台词**最多只有一份**
    （`{max:1, ids:["mt2:b0:text"]}`），日志每次都是 `content_reuse` + `seam_suppress … removed=2`。

### 未做 / 下一轮

1. `interior_cap` 目前只对轴对齐气泡生效（斜排走原口径）—— 斜排需要按基线方向量弦；
2. 轮廓剖面取 18 行（`PROFILE_MAX_ROWS`），椭圆上仍能看到 1~2px 的台阶；要更贴可以插值；
3. 真机复测项见 `HumanTODO.md`（7/8 页交界 + 上下滚动各一次）。

## 36.blob 轮换打断移交链：按内容指纹换绑（2026-10-12 续二）

### 用户复核抓到的残留（第 7/8 页 케이지泡四份乱文：韩文残影 +「要么」+「我回到连接门或只有两个！」+「门或有两件事！」）

§35 收尾后用户真机复查，케이지泡仍乱。本轮 65_verify 日志钉死链条：

1. 页 7 处理完、登记移交（`incomingCrossSrc=页7`）；
2. **站点把页 7 `<img>` 换成新 blob URL** → 重扫，src 失配 →
   `incoming_dropped reason=no_prev count=2` —— **把自己刚登记的移交清掉**；
3. 页 7 换 URL 后走 content_reuse 复用场景（不重建移交）；
4. 页 8 incoming=0 → 缝上残行（케이지下半「접속게이트로…」）不被抑制 → 自己翻出
   坏译文「我回到连接门或只有两个！」叠在接缝带半句上，韩文残影同源。

### 修复（`EmbeddedBrowserScreen.kt`）

- 登记移交时记**来源图内容指纹**（`incomingCrossSrcFp = currentContentKey`）；
- 消费点新增换绑分支：src 失配但 `incomingCrossSrcFp == 当前图指纹` = 同一张图换了
  URL → **换绑 src 保留移交**（`incoming_rebind` 日志），本图不消费；content_reuse
  命中路径同样生效（换绑判定在命中分支之前）。
- 语义：移交跟随**内容**而非 URL——站点换 URL 不再打断接缝链。

### 模拟器终验（`.verify/65_final.png`，同页对比 §35 的 64_final.png）

- 케이지泡：四份乱文 → **一整句「[笼子!! 要退出连接，死亡或返回连接门或有两件事！」
  居中无叠影**；日志 `seam_dispatch ok=true bubbles=1`（不再拆半句）、页 8
  `incoming=1`、擦除贴片 `px=[181,0~511,172]` 落点正确。
- 악질들泡：中文完整、韩文擦净（§35 修复保持）。

### 遗留小瑕疵（下一轮打磨项）

- 악질들盖板比译文矮一点（第一行顶部有轻微裁切痕）：incoming 的擦除/盖板框沿用
  第 7 页条带里看到的（偏矮），可对 `contentRect` 做 growBubbleToTextHeight 同款
  行数扩展。
- 「지금 이 상황」泡译文超出白盖板（§35 已记录，渲染层缩字号判定口径）。

### 36b.横向收窄试错与回退（2026-10-12 续三，用户裁决）

曾尝试把排版框横向也收到字形框 ∓0.2 行高（想消「지금 이 상황」泡译文戳出白框）——
**用户真机对比后判定负优化**：악질들泡译文第一行被上方接缝盖板裁掉一截。已回退
（横向保持 15% 外扩），回退后同页验证：两泡各自一份完整译文，且右上角残留叠影
（§36 指纹换绑修复的增益）也消失。教训：横向外扩「探出盖板落在气泡白底上」的
原有取舍是对的——白盖板只盖字形框，文字探出落白底不可见；真正的问题（지금 이
상황 泡戳出**气泡轮廓**）出在渲染层 z 序/轮廓判断，与外扩无关，需另查。

## 35.接缝修复第二批：移交坐标系统一 + handed_tail 退役 + 吸收高度护栏（2026-10-12 续）

### 用户真机逐步确认的三轮进展（gamesal 第 7/8 页交界，同一页反复验收）

1. **악질들泡（下方泡）中文叠韩文** → 修①「handed_tail 不再移交」后**真机确认修好**
   （用户截图：韩文擦净、中文完整）。
2. **케이지泡「笼子!!死了全速」叠影** → 修②「sourceBoxPercent/polygon 拼接系→本图系换算」后
   **真机确认修好**（用户截图：一份整句译文）。
3. **악질들泡再次没翻译** → 修③「同行碎片吸收加高度护栏」后模拟器确认修好
   （`.verify/64_final.png`：中文完整、韩文擦净）。

### 三处根因（同一类：接缝状态在「拼接图坐标系」与「本图坐标系」之间串台）

1. **handed_tail 退役**（`SeamBubbleMerger.kt` 规则 4）：整块落在下条带里的检出不再
   「认领+移交」。移交框是拼接系百分比，下一张按「上一张本图高」解 → 整体错位一个
   坐标系；而下一张自己必然完整看到它，交给下一张的 owned 链路坐标天然正确。
   单测：`tailBlockInBottomBandIsDroppedForNextImage` 等 3 条改新语义。
2. **移交框/轮廓统一成本图系**（`WebtoonImageTranslator.kt` crossOut 构造）：
   `sourceBoxPercent` 与 `sourcePolygon` 的 y 从「÷拼接高」换成「减 topH ÷ source 高」，
   与 contentRect/patchDest 同口径。修前 c0 落在下一张页面外 → 「已被移交」抑制判据
   （isHandedOverByIncoming 用的是正确的 contentRect）与渲染几何失配 → 缝上残行被
   下一张又认领又翻一遍（「笼子!!死了全速」叠影）。
3. **吸收高度护栏**（`SeamIncomingGeometry.isSameLineFragment` 第 4 判据）：移交框是
   「上一张条带里看到的下半段」，条带够深时它的框能罩住画面里**嵌在它下方的另一个
   多行气泡**（악질들 118~239 被케이지移交框 0~288 吸走 → 不擦不翻不渲染）。
   真切缝残片只有半行/一行 → 碎片高度 > 1.6 行直接拒绝。单测：
   `multiLineBubbleNestedUnderTallHandoffIsNotAbsorbed`。

### 其他改动

- **「识别突然变慢」回归修复**（用户反馈）：等待下一张的分支此前只 `continue` 不 sleep，
  一轮修复补了 `delay(1200)` 但让每张图最多白等 7.2s。现改为 700ms 步进 +
  **滚动静止检测**（连续两轮 scrollY 不变 = 用户停住，懒加载不会再来新图，立即放弃）。
  实测连续滚动场景等待 0.7~1.5s（原 7.2s）。
- 新增 `ocr_blocks_all` 诊断日志（行块级全量坐标+文本，跨缝排查用）。

### 本轮发现、留给下一轮的（日志 `.verify/64_verify.logcat`、截图 `.verify/64_final.png`）

1. **Lezhin blob 轮换打断移交链**：处理途中站点把 `<img>` 换成新 blob URL（旧 blob
   detach）→ 重扫后 `incoming_dropped reason=no_prev` 把**自己刚登记的移交**清掉 →
   下一张 incoming=0 → 缝上残行被下一张自己翻出坏译文（「我回到连接门或只有两个！」）
   叠在接缝带上。方向：移交/接缝带状态改按**内容指纹**绑定（blob 换新但指纹相同就
   转移），或 incomingCrossSrc 失配时若「上一张指纹==当前处理图指纹」仍保留。
2. **排版框超出白盖板**（用户报「这个文字也超出气泡框了」，지금 이 상황 泡）：渲染层
   「装不下缩字号」的判定框 = 排版框（字形框横向扩 15%），气泡椭圆收腰处文字戳出白框。
   方向：缩字号判定改用 coverBox（盖板框）或按轮廓收紧排版框。

## 34.「处理接缝直到效果完全正确」：等待分支不 sleep 根因修复 + Lezhin 真站链路验证（2026-10-12）

### 背景（用户目标 + 本轮证据）

> 「/goal 处理接缝直到效果完全正确」「那个处理得很差的截页在第7页和第8页之间。但是不知道你计算的逻辑和网站的逻辑是否一致」「这个界面的接缝处理很正常，但是在漫画真实界面这个接缝的处理是不正常的。」

§33 留下的「接缝跨缝判定从未触发」（`band_pair adjacent=true` 但 `slice_classify cross=0`），
本轮用真站（Lezhin gamesal 第 1 话第 7/8 页交界，用户点名的页面）钉死根因并修复。

### 根因（一句话）

**会话循环的「等下一张图」分支只 `continue` 不 `delay`**：主循环只在完全空闲时才
`delay(IDLE_POLL_INTERVAL_MS)`，还有 pending 图时会立刻重扫 —— 6 轮等待在 0.38s 内烧完
（真机 trace：`band_pair` 20.094 → `band_prep` 20.477），而 Lezhin 懒加载下一张要 3~5s。
结果处理当前图时下一张永远不在扫描列表 → `botH=0` → `hasBottomBand=false` → 规则 1/3a
整个跳过 → 缝上气泡判 `owned` 本图渲染，下一张再 `orphan_adopted` 一遍 →
「一大一小两份译文叠着」（케이지/악질들 页的形态）。

### 修复（`EmbeddedBrowserScreen.kt`）

等待分支补 `delay(IDLE_POLL_INTERVAL_MS)`（与注释「每轮 ~1.2s」对齐）。总等待窗
6×1.2s=7.2s，覆盖真站 3~5s 的懒加载延迟。真机验证：等待期间下一张图进场
（`band_pair` 第二次判定 `next_adjacent=true`），随后 `cross=1/2/3` 全部触发。

### 真站验证（gamesal 1 话，ML Kit 引擎，日志 `.verify/60_clean1.logcat` / `60_lz_mlkit2.logcat`）

- `slice_classify cross=3 → crossOut=2 seam=2`；句中截断重跑触发（`cut_allow=144→288`）；
- `seam_dispatch own=mt2 next=mt3 ok=true bubbles=2 covers=2 texts=[케이지라고요!!…→[笼子!!…] ˌ [악질들한테…→即使你得到…]`
  —— 用户点名的两个跨缝气泡整句移交；
- 收到侧判据正确：`d2=suppressed`（被移交泡抑制）、`d5=dropped_top_handed`（上半已画过）；
- **视觉**：케이지泡现在是一整句中文 + 一块盖板、跨缝连续（修复前上下两份一大一小）。

### 本轮发现、留给下一轮的（日志 `.verify/60_lz_mlkit2.logcat`、截图 `.verify/60_final.png`）

1. **악질들泡（7/8 页第二个泡）中文叠韩文**：CDP 导出第 8 页 `<img>` 原始像素证实
   该泡**完整在第 8 页顶部 10%~20%，根本不跨缝**。但第 7 页重跑（288px 条带）把它
   **误吸**进接缝移交（`erase_target idx=1` 文本=악질들整句、框却落在条带边缘），
   第 8 页又因此抑制了自己的检出（`suppressed_incoming=1`）→ 两边都没人擦韩文，
   移交来的中文叠在上面。需要收紧「条带检出吸收/移交」判据：检出框必须与条带边缘
   真实相交（而不是文本被截断就吸收），或对移交泡做「第 8 页自检出复核」——
   盲改判据风险高，按排障规则留待下一轮带日志闭环。
2. **第 8 页 OCR 把上一张的中文译文读成检出**（`erase_target idx=6/7` 文本是中文）：
   时序污染——第 7 页 seam_dispatch 渲染后、第 8 页马上裁它的条带/扫它，把渲染层
   产物当原文。缓解方向：扫描前清掉接缝带层，或对检出文本做「目标语言过滤」。
3. **翻译 API 失效（独立问题）**：`translate_response failed=OpenAI-compatible API
   error: Access denied`（阿里云 qwen key 拒绝）→ 无译文 → `cross_out_probe i0:untranslated`
   移交被丢。本轮验证期间临时切 ML Kit 本地引擎绕过；**云端 key 需要用户续费/更换**
   （见 HumanTODO）。

## 33.「你能自己干吗」：模拟器自驱动复现 + 两处几何根因修复（2026-10-12）

### 背景（用户原话 + 截图）

> 「超级有问题的啊。你能自己干吗？我抓了一下，发现有好多。不知道哪个是你需要的。」
> 截图：译文行超出白色盖板下沿；另有 巨大「方法」/「[설정]」一字一行 形态。

用户抓日志有困难 → 本轮把复现/取证链路全部自动化，**不再需要用户抓日志**：
1. debug 包开 `WebView.setWebContentsDebuggingEnabled`（`EmbeddedBrowserScreen`，仅 DEBUG）；
2. 新工具 `scripts/cdp-eval.mjs`（adb forward + CDP Runtime.evaluate，Node 22 原生 WebSocket）
   —— 直接读 `MtOverlay._overlays`/DOM 的真实几何（排版框 vs 盖板 vs 实际字号）。
   ⚠️ 模拟器上可能同时有多个应用进程（force-stop 后旧 socket 名仍在），CDP 必须连
   `pidof` 当前进程，否则读到的是僵尸 WebView 的旧场景（本轮实测踩坑）。
3. 驱动路径：`am start` → tap 浏览器 tab(413,2254) → 历史第一条(524,1216) → 翻译(702,2258)
   → swipe 翻页；截图用 `adb exec-out screencap`（⚠️ 息屏后 screencap 返回**旧帧**，
   状态栏时钟不动就是信号 —— 先 `KEYCODE_WAKEUP`，必要时 HOME+重启 Activity 强制重绘）。

### 根因与修复（都在 `WebtoonImageTranslator.kt`，真机日志 + CDP 实证）

1. **`growBubbleToTextHeight` 折行估算把框撑爆**（用户两轮截图的共同根源）：
   单行小字气泡（OCR 框 316×25、全页中位行高 36）被「每行可容纳字数」折成 2 行
   → 框撑到 108px 高 → 扩出来的区域撞上气泡描边、墨迹精修把描边当墨迹收不回
   → `lineH=108.3` → `font_height_percent=4.51%`（真值 1.04%，CDP 实测）
   → 译文渲染大 4 倍、盖板伸出气泡外。
   修：撤掉折行估算（原文行宽 ≤ OCR 框宽是 OCR 的量测结果，该兜底只误伤），
   只按**硬行数**向下扩；判据抽成纯函数 `growBubbleBottomPx`（`BubbleBoxGrowerTest`
   6 条单测钉住两代真机现场）。修后同一气泡 `lineH=29.0 / mask=345x29`（trace 16744282）。
2. **排版框垂直外扩让译文探出盖板**：排版框=字形框每侧扩 15%，DOM 译文在框内**垂直居中**，
   盖板只盖字形+几px → 译文末行坐在没擦过的画面上（用户截图「超出白盖板下沿」）。
   修：排版框垂直收到 字形框 ∓ 0.2×行高（descender 级余量），横向保持 15%（帮字号拟合）。
   译文装不下由渲染层缩字号（8px 下限 + 撑开兜底，§32）。

### 验证

- `:app:testDebugUnitTest` 全绿（含 `BubbleBoxGrowerTest` 6 条）；渲染层验收 **201/201**。
- 模拟器端到端（gamesal 第 1 话）：笼子页**每个气泡只有一份译文、字号贴原字、不溢出**
  （修复前同页是一堆互相叠压、大小失控的文字）；`origH_pct` 全部回到 1.0~2.4 区间。

### 本轮发现、留给下一轮的（日志已存 `.verify/55/59_current.logcat`）

- **接缝跨缝判定从未触发**：`band_pair` 全部 `adjacent=true gap=0`，但 `slice_classify`
  每张 `cross=0` → 跨缝气泡两侧各渲染一份（笼子页「笼子!!死了两份」、방법 页「方法×2」，
  一大一小上下叠着）。需要查 `edge_window`/配对判据为什么在明显跨缝的气泡上不触发。
- **[설정] 气泡一字一行**：同 bubble 的另一切片副本呈竖排堆叠（本图副本正常 3 行 34.1px）——
  疑似另一副本的 vertical 误判（框 h/w≈1.2 越过 0.82 阈值？）待查 `layout_reason`。
- **flat 盖板取色偏色**：精细擦字=关 时 `flat_cover` 在深色画面上取到浅灰褐（[설정] 页）、
  白色盖板盖过气泡外的蓝条纹背景（等我。页）——取色环/裁剪轮廓口径待查。

## 32.译文字号自适应收口：装不下先缩字号，缩到 8px 下限才允许撑开（2026-10-12）

### 背景（用户原话 + 截图）

> 「字号大小和气泡框位置有问题。一般情况下，字号要保持和原图一致，但是如果翻译的字很多，
> 原文的文字位置大小装不下就要进行自适应的缩减大小。」

截图（Lezhin「笼子」那页）里除字号外还有「同一句话两份不同译文叠压」「气泡中部一块黑色矩形」
两个症状。可落地定因的部分（字号规则）本轮修掉；叠压的几何成因需要一份带新诊断日志的
logcat 才能钉死（见 HumanTODO 2026-10-12）——盲改几何没有检错闭环，违反排障规则。

### 改动（`app/src/main/assets/mt-overlay-renderer.js`）

1. **缩字号优先**：新增 `FONT_ABS_MIN = 8`（与画布渲染 `BubbleImageRenderer.MIN_FONT_SIZE_PX`
   同档）。二分拟合下限从 10px 降到 8px——译文装不下原文位置时，先一路缩字号装进去。
2. **撑开降级为极端兜底**：此前 10px 仍装不下就把节点撑出气泡框（`expandForTextOverflow`），
   译文叠到邻近气泡/面板上（用户截图里溢出的那几行就是它）。现在只有缩到 8px 仍装不下才
   撑开，且必须打 `MTFONT expand` 诊断（哪个气泡、框多大、字实际需要多大、最终几号、译文
   前 24 字）。接缝/跨图的 `fixed_font_percent` 分支同步收紧。
3. **排版框重叠诊断**（只记日志，不改行为）：普通场景/接缝场景构建时，同一 root 内两个
   文字节点的排版框交叠超过较小框面积一半 → `MTGEOM overlap`。下一份 logcat 用它区分
   「宿主分组下发的框本身重叠」还是「渲染层自己画重」。
4. 夹具 `.verify/font-shrink-check.html`：A（装得下=原字号）/ B（译文约 ×2 → 缩字号装进
   原框，实测 22.9px、不撑开）/ C（框小译文巨长 → 8.6px 贴地拟合、不撑开）三场景真浏览器
   验证。夹具第一版把气泡画成与文本框等大的椭圆，椭圆收腰处必然「文字戳出轮廓」
   （用户当场指出）——已改成「轮廓 > 排版框」的真实几何关系。

### 验证

- `node app/src/test/js/mt-overlay-acceptance.test.js` **197/197**（新增 §7.1 缩字号优先
  不撑开 + MTFONT 诊断断言、§7.2 MTGEOM 重叠诊断断言；§7 原有「强制溢出」分支改为钉
  8px 绝对下限）。
- 测试顺带抓出一个诊断函数自身的 bug：不相交的框 `ix`/`iy` 同时为负、负负相得报出
  `ratio=1.88` 的假重叠——已修（逐项 clamp ≥0 再乘）。
- `./gradlew :app:installDebug` 已装 emulator-5554；真机复测项见 HumanTODO 2026-10-12。

## 31.接缝收到侧「相邻行并回」：缝落在行与行之间时，同一气泡不再拆成两块各翻各的（2026-10-11）

### 背景（用户原话）

> 「接缝的效果需要好一点……总之就是一行文字被上下两页分开的情况，导致无法识别正确。
> 我想要它被正常识别和合并。然后不出现多余的残影。」

这条反馈对应 §30 明确留下的「第二轮未做 #1」：收到侧吸收窗口因此收紧到 `0.3 × 行高`
（只吸收「同一行的另一半」），**「同一气泡的相邻行」不吸收** —— 因为并进来会丢那行的译文。
本轮把这条支路补齐了（对齐参考项目 `seam-surface-utils.js:buildSeamExtendedBubbles` 的做法）。

### 改动

1. **判据**（`SeamIncomingGeometry.isAdjacentLineFragment`，纯逻辑可单测）：对齐参考项目
   `seam-residuals.js:isSeamAdjacentBubbleLine`（纵向窗口 `[-0.4, +0.55] × 行高`、横向重叠
   ≥0.5、与移交框重叠 < 较小框面积 0.35），两处刻意偏离：
   - 窗口单位用**行高**（参考用 minHeight——它的输入是逐行检测，我们是段落级框）；
   - **多两道守卫**：高度 ≤1.6 行（多行块 = 另一段）+ 面积 ≤2.5× 移交框（参考项目有
     `translationRole` 可核对身份，我们没有，误吸收整句串味的代价比漏吸收高）。
2. **吸收重构**（`absorbSameLineFragments` → `absorbIncomingFragments`）：同行碎片走原路
   （扩擦除框、摘掉本图块、文字丢弃——移交译文已覆盖整行）；相邻行额外返回**带原文**的
   明细（`AbsorbedFragment`），并从本图场景摘掉。
3. **译文并回**（`translateStitched`）：被吸收行的原文按纵向位置排序（`mergeAdjacentLineText`，
   移交框顶边可为负），并进移交气泡的原文 → 追加到本次翻译请求尾部（`resolveTranslations`
   按入参顺序 1:1 返回，结果按下标切回）→ 整句重翻一次 → 回填移交气泡
   （`translatedText` + `contentRect`/`sourceBoxPercent` 扩到「移交框 ∪ 被吸收行」并集，
   y% 口径 = 100 = 上一张图底边）。字号刻意不动：接缝两侧必须同字号，多出的行由并集框
   装下，万一溢出落点也是被清理图擦过的背景。
4. **擦除扩框**（`crossPrepareBubbles` 新参 `adjacentFragmentBoxes`）：相邻行用**普通并集**，
   不参与同行碎片的固定点链式扩框 —— 链式并掉一行后框下移、下一行又变得「相邻」，整段会被
   逐行吞进擦除框而这些行没并进翻译请求 → 擦掉却没人翻。扩框集合与并回集合必须严格同集。
5. **接缝带互斥门**（`translateImage.allowIncomingMerge`，会话侧传值）：有接缝带瞄准本图时
   **不并回**。接缝带的译文是上一张图按截断文本翻的、在缝上下连成一句（一块盖板 + 一份译文）；
   并回的整句重翻会被带派发摘掉（`seam_suppress` 移除 c 层）→ 并回的译文丢失。带在时保持
   旧行为，带不在（整图模式 / 移交失败 / 章节首尾）时才并回。
6. 诊断：`incoming_absorbed` 增 `same_line=/adjacent=` 计数；新增 `incoming_merge_request`
   （并回的合并原文）与 `incoming_merge`（回填了几个移交框、译文预览）。

### 验证

- 单测**全模块通过 0 失败**。新增 `SeamIncomingGeometryTest` 9 条：下一行/上一行/几像素重叠
  → 吸收；隔行 75px / 同行叠框 / 多行块 / 横向错位 → 拒收；合并文本按纵向排序、无碎片时保留
  移交原文。
- **真机待确认**（见 HumanTODO 2026-10-11）：需要用户用真实分片站验证「缝落在行间」的气泡
  是否已成一块盖板 + 一份完整译文。

### 第二轮（2026-10-11 真机复测 [Lezhin]：第一轮没解决，三张截图 + 全套日志定位）

- 现场三症状：①第二张图上缝下的原文**整段还留着**（「下面那个是完整的文字，没有完全合并」）；
  ②移交译文挤成一个小白框；③回滚到该页**又翻了一遍**，接缝带的大字译文 + 残字叠在第一层上面。
- 日志（trace `[588150]`，13:09）逐条对上：
  1. `incoming_decision kept=2 skipped=1 detail=i0:[접속종료를 접속]~[케이지라고요.!] sim=0.67`
     —— 移交气泡被冲突判定**误杀**：本图把「条带里的第 1 行 + 缝下第 2 行」读成一个框，
     它与移交原文只有部分字符重合（移交框只装了下半句），0.67 差 0.03 到 0.7 阈值。
     而本图 OCR **根本没检出**第 3、4 行（`detected_texts` 里没有 `접속게이트로/두 가지`）——
     移交是那些行的**唯一持有者**，丢掉 = 必然留原文（症状①）。
  2. 上一张的跨缝框被 OCR 截在条带深度内（`…돌아가거나⏎두 가`，下一行只进了两个字），
     框底距拼接图底边 54px —— **没顶到底边**，旧的 `seam_strip_short` 触发条件（框触底）
     不成立 → 没有加高条带重跑 → 移交永远只有半句（症状①②的源头）。
  3. `13:09:01 Fatal signal 6 (SIGABRT)`：会话取消路径上 `java.lang.String cannot be cast to
     Function0`（且挂起的 `JobCancellationException` 还在）→ ART abort → 进程死亡（`fg TOP`）
     → 内存态（renderedScenes/seamBySrc）全丢 → 回滚 = 全部重翻（症状③的「又翻一遍」）。
     新进程里接缝带照常派发（`seam_dispatch ok=true bubbles=3`），叠层是**带内渲染质量**问题
     （大字 + `1드하데 거리기라→1드하데 거리기라` 乱码原样上屏）+ 被误杀移交导致的孤儿气泡
     双份文本。
- 本轮改动：
  1. **同句重读豁免**（`filterContestedIncoming` + 新增 `isSameBubbleReRead`）：本图检出
     **①伸进上条带（top<0）②横向与移交框同列（±15%）③缝下部分被移交框覆盖 ≥90%** 时，
     它就是「同一句被条带+本图上下两半合并后的重读」，不能据此丢移交。
     反例守卫：`[32317270]` 的本图检出横向伸出移交框 104px（>15%）→ 不豁免，照旧丢弃。
  2. **句中截断触发重跑**（新增 `seam_strip_sentence_cut` 日志 + `stripTruncated`）：跨缝气泡
     框底距拼接图底边不足 2 行 + 句尾没有句末标点（`SeamTuning.endsSentence`）→ 走现成的
     `seam_strip_retry`（条带 144→288px）让上一张看到完整下半句。误报代价=一次重跑，
     漏报代价=缝下留原文。
  3. 行高计算提前（`medianLineHeight` 在收到侧交叉判定之前），供豁免判据与句中截断使用。
- 验证：全模块单测 0 失败；APK 已重装模拟器（21:1x），**等用户滚动复测**。
- 崩溃（SIGABRT）**本轮未修**：栈顶只有 `runTranslationSession` 的解释器帧，无 Java 行号，
  盲修风险大；已把 abort message 与栈定位记入 HumanTODO，下轮带复现步骤（滚动回滚触发取消）
  加最小日志抓 Java 栈。

### 第三轮（2026-10-11 真机复测二：重跑链路全通，暴露「框比文本矮」）

- 复测结果：`seam_strip_sentence_cut` ✓ 触发、`seam_strip_retry band=288px` ✓、乱码移交被跳过
  （`cross_out_probe i5:untranslated`）✓、重跑后 OCR 完整读出两个气泡（`케이지라고요!!⏎접속종료를
  하려면 죽거나⏎접속게이트로 돌아가거나⏎두 가지 밖에 없는데.!`、`악질들한테…고통받을수도
  있습니다.!`）→ 上气泡完整翻译（用户截图确认）。
- **新暴露的根因：OCR 框比它装的文本矮一半**（`erase_target idx=0 box=60x6` 装 4 行台词 →
  框高只够 2 行）→ 擦除/清理图只擦上半，下半原文留在画面（用户「清理图没了、原文露着」）；
  移交框/接缝带同样缺一截。**修法**：`growBubbleToTextHeight` —— 按原文硬换行 + 宽度折行估行数
  （CJK 字宽 0.72×行高、行距 1.2×行高）把框向下扩，邻居框（横向重叠 ≥30%、起点在下方）夹住
  框底，扩过头由墨迹精修收回。现场数字：4 行台词框 360×161 → 扩到 2570 被邻居夹到 2520
  = 真实底边。
- **另发现（未修）：阅读器回收 `<img>` 触发重扫重翻**——Lezhin 把已翻好的 `<img>` 换成新 blob
  URL（`MTSEAM restore seam=mt1|mt2 reason=target_detached` → 重扫得 mt4 → 同一内容重翻一遍、
  第二条接缝带（mt4|mt2）重新派发）。上一条接缝带的两半被贴回再摘除，期间用户会看到
  「贴回的译文浮在原文上」的中间态。要根治需要「同内容 blob 去重」（src 变了但像素相同
  则复用 mt1 的场景），见 HumanTODO。

### 第四轮（2026-10-11 真机复测三：接缝主链路已通，修「灰补丁」与同内容重翻）

- 复测确认：重跑链路稳定生效（`seam_strip_sentence_cut` → `seam_strip_retry band=288px` →
  两个气泡完整识别 → 气泡 1 完整译文上屏）。剩余问题两个：
  1. **白气泡上出现灰补丁/灰晕**：`cleanedForAllBubbles`（浏览器「inpaint 清理图」选项）把
     solid 气泡也交给整页 inpaint —— dense 文本退化成整块矩形擦除（paintInkMask 的
     DENSE_INK 回退），矩形角落伸进气泡锯齿轮廓外时把灰天空吸进来（用户原话：
     「背景是纯色的就不要用清理图了，直接用纯色就行」）。
     **修法**：①`CleanedImageProcessor.build()` 里 solid 气泡不再进 inpaint mask，
     改为 `applySolidFill` 直填——与 paintInkMask 同一条 RGB 距离判据把墨迹像素填成
     背景色（1px 膨胀吃抗锯齿带），没有重采样就没有色晕；②`BubbleColorExtractor.
     sampleBackgroundMedian` 改**主导色桶**（4bit/通道量化取众数再求均值）——原逐通道
     中位数在「框比锯齿轮廓大、底环采到灰天空」时取到白×灰混合色 → 盖板发灰。
  2. **同内容重翻（用户：「那个坑需要继续修」）**：Lezhin 把已翻好的 `<img>` 换成新 blob
     URL 重建元素 → 重扫重翻 → 译文闪没了、接缝带换绑（mt1|mt2 → mt4|mt2）。
     **修法**：会话内同内容去重——`contentFingerprint`（16 列网格 MD5，宽高参与）→
     `scenesByContent` 缓存命中直接复用已渲染场景 + 接缝带（`content_reuse` 日志），
     不重跑 OCR/翻译/擦除；场景几何全是百分比坐标，换 image id 照样成立；移交不重建
     （下一张早拿着第一次的移交翻好了）。上限 12 条 LRU。
- 验证：全模块单测 0 失败（492 条）；APK 已重装模拟器。**真机待确认**：灰补丁是否消失、
  同内容是否还会整页重翻（看 `content_reuse` 日志）。

### 未做 / 下一步（更新）

1. 接缝带在时相邻行保持旧行为（独立小块）：要彻底统一需要「并回否决」——接缝带派发后检测到
   并回时整带撤销（`dropSeam(key)` + 两半贴回），代价是接缝生命周期手术，风险高，等真机
   先确认并回路径的效果再决定做不做；
2. `seam_boxes`/`slice_classify` 日志已够定位吸收误判；若真机出现「整句串味」，用
   `incoming_merge_request` 的合并原文对照上一张的移交原文即可定位是吸收误判还是翻译问题；
3. §30 遗留各项（Lezhin 实机复测、条带高度自适应、条带/本图分开 OCR）不变。

## 30.跨切片续排的配对校验：别处的条带/移交糊到本图 + 本图文字被当「已翻过」丢掉（2026-10-03 深夜）

### 第二轮：用户报「现在变成这样了」（接缝处露字 + 乱码残留 + `page_gap`）

- 用户反馈（附截图：一个带接缝纹理的条带里，上一张的译文、边缘露出的原文 `밖에 …!!`、
  以及本图读坏的一行乱码 `1드하데 거리기라` 同时出现）：**「现在变成这样了。有关接缝处的代码在哪里」**，
  并要求**参考 `C:\homework\translator`**。

- 现场日志（trace `[5467219]`）：
  - `cross_prep: incoming=3 added=3 px=[188,0~491,85] [411,0~500,7] [103,124~357,145]`
    —— 上一张交了 3 块到本图顶部；
  - `erase_target idx=9 box=42x0@17,10 text=[1드하데 거리기라]` —— 本图把
    `악질들한테 걸리기라도` 读坏，框高 **<1%（退化框）** → 擦不到也盖不住；
  - `erase_target idx=7 box=50x3@31,5 text=[我回到连接门或只有两个！]` / `idx=8 box=14x0@68,5 [要么]`
    —— 移交过来的中文，盖板同样很薄；
  - `seam_scene: mode=band bubbles=2 band=311x98@16,2502 bg=cleaned own=[b0,b1] next=[c0,c1]`
    —— 接缝带**建出来了**；
  - `seam_dispatch own=mt2 next=mt3 ok=false bubbles=0 covers=0 reason=page_gap`
    —— 但渲染层要求两张图屏幕间隙 ≤3px，**整块被拒** → 退回「两半各画一份」；
  - `band_pair cur=<promotionBanner.webp> prev=<blob:…> adjacent=false reason=gap gap=46000`
    —— 原因：扫描列表里的「下一张」是**相距 46000px 的推广 banner**，不是下一片切片。

- 参考项目怎么做的（读源码后照抄/偏离都写明）：
  - `canonical/modules/seam-residuals.js`：接缝面吸收两类残片 ——
    `kind:"fragment"`（近完全包含：`captureCoverage ≥ 0.72 && overlap ≥ 0.9 && 残片面积 ≤ winner × 0.25`）
    与 `kind:"adjacent_line"`（同一气泡的相邻行：`isSeamAdjacentBubbleLine` = 纵向间隙落在
    `[-0.4, 0.55] × minHeight` 且横向重叠 ≥ **0.5**；并用 `overlapOverSmaller ≥ 0.35` 把「同一行的碎片」
    与「相邻行」分开）；第三条路径用 `残片面积 ≤ winner × 1.35` 兜底。
  - `canonical/modules/seam-surface-utils.js:buildSeamExtendedBubbles`：吸收相邻行后**把框并集扩大**、
    并把被吸收行的**译文按页序/纵向顺序并入 winner 的译文**（`sourceLineCount` 同步）；
    原文也逐行并进去（注释：「框和译文都盖住两行了，原文却还停在 winner 的半句上」）。
  - **我们的偏离**：吸收窗口取 `lineHeight × 0.3`（参考用 `minHeight × 0.55`）—— 它的输入是**逐行**检测
    （框高即行高），我们是 ML Kit 的**段落级**框，行高得自己算；窗口更紧是因为我们**还没有**「把被吸收
    行的译文并进 winner」这一步（见下「未做」），吃进相邻行会丢那行的译文。

- 本轮改动：
  1. **`next` 侧配对闸**（`SeamNeighbourPolicy.successor` + 会话循环）：只有几何上「本图正下方紧邻」
     的那张（gap ≤4px、同宿主/帧、宽度比 ≥0.9）才当下条带/接缝带/移交目标；否则本图当最后一片。
     真机 `page_gap` 与「两半各画一份」由此消失。
  2. **收到侧吸收**（新增 `SeamIncomingGeometry` + `WebtoonImageTranslator.absorbSameLineFragments`）：
     与本图移交框**同一行被横切成的另一半**（横向重叠 ≥50%、纵向 ≤0.3 行高、面积 ≤1.35×移交框，
     参考项目的 `fragment/adjacent_line` 口径）并进同一个框，并把那些碎片从本图场景里摘掉
     （它们本就是同一行，避免重复翻译）。
  3. **退化框兜底**（`crossPrepareBubbles`）：并框后仍不足一行高的框**向下扩到一行**（`enforceMinimumHeight`），
     仍 <4px 才丢弃 —— 真机 `box=42x0` 那种「擦了等于没擦」的框从此不会静默留下原文。
     并框放在「夹到上一张字形轮廓」**之后**：夹紧是为了不擦到邻居正文（2026-10-03 第一轮的修复），
     并框则用**本图自己的检出**作为「这里确实有字」的证据。
  4. 诊断：`band_pair` 增 `next/next_adjacent/next_reason/next_gap` 并做「同一图+结论只打一次」去重；
     新增 `incoming_absorbed`（吸收了哪几块、各自原文）。

- 验证（第二轮）：
  - 单测 **966 通过 / 0 失败**（全模块）。新增 `SeamIncomingGeometryTest`（9，含 `[5467219]` 的
    原始数字：移交框 `103,124~357,145` + 碎片 `102,110~354,123` → 必须并框；并排气泡/相隔一行的
    下一行/超大块 → 必须不并）、`SeamNeighbourPolicyTest` 增 successor 四条（含「相距 46000px 的
    banner 必须被判 gap」）。
  - **真机夹具 C（下一张是远处 banner，`seam-next-banner.html`：面板 + 20000px 间隔 + banner）**：
    `band_pair cur=two-bubbles.png … next=ani-panel.png next_adjacent=false next_reason=gap
    next_gap=20000`、`cross=0 crossOut=0`、`seam_scene: mode=none`（**不再**出现
    `mode=band` + `seam_dispatch … page_gap`）、该图仍 `final=2` 完整翻译；截图干净无糊字。
  - **回归 A（真相邻切片 `seam-after-line2.html`）**：`next_adjacent=true reason=adjacent next_gap=0`、
    `seam_dispatch ok=true bubbles=1 covers=1`、下一张 `prev adjacent=true` +
    `cross_prep incoming=1 added=1 px=[198,0~519,73]`、`scene_ok (owned=1 cross=1 incoming=1 final=2)`
    —— 跨缝仍是**一句译文、一块盖板**。
  - **回归 B（不相邻 `seam-foreign-band.html`）**：`next_adjacent=false reason=gap gap=72` +
    第二张 `adjacent=false reason=gap` → 两张各自独立翻译（`final=2` / `final=1`），
    无接缝带、无移交。

- **第二轮未做**：
  1. **被吸收行的译文没有并进 winner**（参考项目 `seam-surface-utils.js:buildSeamExtendedBubbles`
     会按页序把相邻行的译文并进去）—— 我们的吸收窗口因此收紧到 `0.3 × 行高`，
     只吸收「同一行的另一半」；「同一气泡的相邻行（缺译文）」目前不吸收（会丢那行译文）。
     要补齐需要一条「把吸收行的原文并进本次翻译请求」的支路；
  2. 接缝带被拒（`page_gap`/`host_mismatch`）后**两半的清理图纹理不同源**这一点没变：本轮只是
     让「下一张错配」不再发生，真·两张图屏幕间隙偏大（>3px）时仍会退回两半各画一份；
  3. `band_pair` 的「等下一页」轮询在有 banner 的场景里最多白等 `NEXT_PAGE_WAIT_ROUNDS` 轮
     （已按 `nextBoxCandidate == null` 收窄到「页面上确实没有下一张」才等）。

### 第一轮：本图文字被当「已翻过」丢掉 + 上一张的白框糊到本图

- 用户反馈（附三张截图：渲染结果 + 结果特写 + 该页原文）：
  **「出现了这种情况。我想看看代码在哪里」**。截图里一个气泡（原文
  `아니…하지만 그게… / 방해됐단말이야…`）出现三种东西：
  1. 第一行译出来了（「不是，但那」）；
  2. 第二行**还是韩文**（既没擦也没翻）；
  3. 旁边一个**白色矩形**，里面是**上一处内容**的中文（「接，死亡或返回连 / 接门或有两件事！」）。

- 现场日志（emulator-5556，Lezhin，trace `[32317270]`，前一条 `[32315535]` 是它的「上一张图」）：
  - `src=600x2400 stitch=600x2544 topH=144`（拼接图上方贴了上一张图底部 144px 条带）；
  - `ocr_texts_dropped … 방해됐단양이o를 하려면 죽거나@83,101,409x79` —— 条带里的尾行与本图顶部的字
    **被并成一行**（`…를 하려면 죽거나` 来自条带，`방해됐단…` 来自本图）；
  - `slice_classify … incoming=1 … dropped_neighbor=2`、`seam_verdict d0=dropped_top_handed d4=dropped_top_handed`
    —— 那块跨边界文本被当成「上一张已画过」**整块丢弃**（本图那半行于是既不擦也不翻）；
  - `cross_prep incoming=1 added=1 px=[187,0~499,82]` + `erase_target idx=4 text=[[笼子!! 要退出连接…]`
    —— 上一张移交的气泡按**整句**重排到本图顶部，就是截图里那个白框；
  - 上一张 `[32315535]` 的 `crossOut=1` 正是它交出来的那个气泡（`케이지라고요!!⏎접속종료를 하려면 죽거나`）。

- 根因（三条，环环相扣）：
  1. **配对没有校验**：`prevBottomStrip`（上一张图底部条带）与 `incomingCross`（上一张移交的气泡）
     跨 DOM 快照存活，而懒加载阅读器每轮只扫到 1~3 张图 ——「上一次处理的图」并不等于「本图正上方
     那张图」（`BrowserScanScript` 还先收显式选择器命中、再收通用命中，顺序不保证是文档序）。
     条带/移交因此可能属于**别处**的内容，而没有任何一处校验过这件事。
  2. **归属判定只看「边界以下那点可见区域」**：`SeamBubbleMerger.isSuppressedByIncoming` 把块裁到
     本图可见区再与 incoming 框比（现场 76% ≥ 60%）→ 整块 `dropped_top_handed`；可那块同时含本图
     自己的半行。
  3. **移交气泡无条件重排**：`crossPrepareBubbles` 用整个 `contentRect`（顶边可负）把上一张的整句译文
     铺到本图顶部 —— 一旦第 1 条配对错了，它就糊在本图的另一段上（白框）。

- 本轮改动（对齐 `Todolist.md` §29 的纪律：**先加证据，再堵闸**）：
  1. **新增 `SeamNeighbourPolicy`（纯逻辑，可单测）**：按**几何**找「本图正上方、最近」的那一张
     （不看扫描顺序、不看 `index-1`），再用 `decide()` 判相邻：同一宿主/帧、`gap ≤ 4px`、
     允许重叠 ≤4px、左右错位 ≤32px、宽度比 ≥0.9；不合格的原因都是稳定字符串
     （`no_prev`/`gap`/`overlap`/`not_above`/`x_offset`/`width_mismatch`/`other_host`/`invalid_size`）。
  2. **会话循环接闸**（`EmbeddedBrowserScreen`）：记录 `prevBottomStripSrc` / `incomingCrossSrc`；
     条带只在「来源图 == 几何上的上一张」时才复用（否则从那一张现场补裁），移交气泡来源不符则
     **整批丢弃并回收贴片**；新增两行诊断 `band_pair …`（cur/prev/adjacent/reason/gap/宽度/带宽/incoming）
     与 `incoming_dropped reason=…`。
  3. **上边界也是合并屏障**（`BubbleFirstRegionPlanner.setSeamBoundaries` + `crossesTopBandBoundary`）：
     拼接图上方条带属于上一张图，两侧文字**永不合并**（上边界不设「切开余量」——那是下边界专有的）。
     真机那行 `방해됐단양이o를 하려면 죽거나` 就是跨这条边界并出来的。
  4. **归属判定改口径**（`SeamBubbleMerger.isHandedOverByIncoming`）：满足**任一**才算「上一张已画过」
     —— ①整块面积被 incoming 覆盖 ≥60%；②可见段被覆盖 **且** 移交框**横向罩得住**本图检出（≥90%）。
     现场那对只有 34% / 74% → 不再丢弃；跨上边界的块在「没被整块移交」时一律
     **本图认领并裁进可见区**（撤掉旧的 `visibleFraction < 0.5 → dropped_mostly_above`）。
  5. **收到侧交叉判定 + 文本证据**（`WebtoonImageTranslator.filterContestedIncoming` +
     新增 `HandoffTextMatch`）：本图某检出与移交框重叠 ≥35% 且 <60%（= 伸出了移交框）且
     **本图文本解释不了移交原文**（字符多重集覆盖率 <0.7）时，丢弃该移交框、交由本图自己翻。
     `CrossBubblePart` 因此新增 `originalText`（下一张图第一次拿到文本证据），并打
     `incoming_decision kept/skipped detail=[原文]~[本图文本] sim=…`。
  6. **验收夹具**（真机 emulator-5556）：`.verify/web/seam-foreign-band.html`
     （两张**不相邻**的图 + 72px 空隙，素材是用户这次给的两张面板）。

- 验证：
  - 单测 **934 通过 / 0 失败**（全模块）。新增 `SeamNeighbourPolicyTest`（11）、
    `HandoffTextMatchTest`（6，含真机两形态 0.83 / 0.54），`SeamBubbleMergerTest` 加现场几何回归
    （`mixedLineStraddlingTopSeamIsNotDiscardedAsHandedOver`，用 `[32317270]` 的原始数字）与反向守卫
    （合法续排仍必须 `dropped_top_handed`），`BubbleFirstRegionPlannerTest` 加上边界屏障正反两条。
  - **真机夹具 A（不相邻，用户这类）**：`band_pair cur=ani-panel.png prev=two-bubbles.png
    adjacent=false reason=gap gap=72 band=0 incoming=0`、`incoming_dropped reason=gap count=1`、
    两张图各自 `scene_ok`（`final=3` / `final=1`），第二张的 `erase_target` 只有它自己的
    `아니.하지만 그게⏎방해됐단말이야`；截图里两段各自有中文、**没有白框糊在另一段上**。
  - **真机夹具 B（真相邻切片，§28 的老夹具 `seam-after-line2.html`，防回归）**：
    `band_pair … adjacent=true reason=adjacent band=90 incoming=1`、**没有** `incoming_decision skipped`
    （文本证据 0.83 ≥ 0.7 → 移交保留）、`cross_prep incoming=1 added=1 px=[198,0~519,73]`、
    `seam_dispatch ok=true covers=1`；截图里跨缝仍是**一句译文、一块盖板**。
  - 环境note：emulator-5556 的 guest 时钟比宿主快 5 天，跑两次后应用窗口又卡在
    `animation-leash of starting_reveal`（整窗黑屏、点击被吞）。**熄屏/亮屏**可解（实测两次），
    最后 `adb reboot` 后完成验证；这不是本轮代码问题，但会干扰真机验证（见 `HumanTODO.md`）。

- **下一步 / 未做**：
  1. **Lezhin 实机复测**（需要用户会话）：翻页 + 上下滚动各一次，看翻页后第一张是否还会出现
     上一页的白框中文、以及被切开的半行是否仍能接回（已写入 `HumanTODO.md`）；
  2. 条带高度自适应（`clamp(width×0.20,144,384)`）：日志显示 144px ≈ 一个面板文字高，
     是本轮现象的放大器（条带里能装下**整段**已翻过的文字），但先解决配对正确性；
  3. 「条带里的字与本图的字被检测器并成一行」目前只能靠归属/交叉判定兜，**不能拆分**；
     若要根治需要把条带与本图分开跑 OCR（代价：多一次识别）；
  4. `planSeamOwnership` 的 `minVisibleFraction` 字段已不再参与判定（保留记录意图），
     后续可连同 `dropped_mostly_above` 分支一起清理。

## 29.本地合并判据收严：两个独立气泡被并成一段（2026-10-03）

- 用户反馈（附两张截图：翻译结果 + 该页原文）：**「合并的规则需要收严。可以参考
  `C:\homework\translator`。图上的是一个气泡框里的两段文字，但是翻译的覆盖变成了一段。」**
  译文截图里上气泡 4 行 + 下气泡 3 行被合成**一句**中文、**一块盖板**（「笼子!! 要退出连接，
  骰子，连接门，或者有两件事，即使你得到徽章，你可能甚至不能死！」），下气泡原文被擦掉
  却没有自己的译文。

- 现场证据（`.verify/38_user.logcat`，Lezhin，本地 OCR）：
  - trace `[21930477]`：`bubble_region_stats: detected=0 blocks=11` →
    `bubble_first_result_stats: regions=0 assignments=5 final=5`；
    `erase_target idx=0` 的文本 = `케이지라고요.!!⏎접속종료를 하려면 죽거나⏎접속게이트로
    돌아가거나⏎두 가지 밖에 없는데.!! 악질들한테 걸리기라도⏎하면 죽지도 못하면서
    고통받을수도 있습니다.!`（**两个气泡的台词拼成一句**）；
  - trace `[21932148]`：该合并块作为跨缝气泡下发（`erase_target idx=5 text=[笼子!! …]`），
    即用户截图；
  - 原始块清单里这些块是 **ML Kit 段落级多行块**（`text` 内含 `⏎`，`@192,83 300x139` 是整段 4 行）。

- 根因（读代码定位）：无气泡区域时 `BubbleFirstRegionPlanner.route()` 走
  `buildOutsideAssignments → buildHeuristicTextBlockGroups → BubbleMergeHeuristics.shouldMerge
  (GENERIC_TEXT)`，而该函数**所有容差都用 `max(块高)` 归一化**：
  间距上限 `maxH × 1.35 = 139 × 1.35 ≈ 188px`，而两块真实间隙只有 **50px**（`272 − 222`）；
  行高被当成 139/65（**段落高度**）而不是 34.75/32.5（单行高）。
  同一个「单位错」上一轮已在 seam 模块修过（§28 第二轮 `medianLineHeight` = 框高 ÷ 行数），
  但 planner / orchestrator 的合并判据没跟着改。

- 对齐参考项目（只取**有调用方**的线上路径）：
  - `ocr-lines.js:getLocalPaddlePairGeometry` —— 所有阈值除以**投影后的行框高度** `avgHeight`；
  - `shouldMergeLocalPaddleSameLine` —— `lineOverlap ≥ 0.5·min(h)`、`|Δbottom| ≤ 0.35·avgH`、
    `inlineGap < 1.2·avgH`；硬闸：倾角差 > 18°、字号比 < 0.65；
  - `shouldMergeLocalPaddleParagraphLines` —— `lineGap < 1.2·avgH`（空行分段）+ 宽度比/边缘/中心对齐；
  - `isLocalPaddleParagraphBoundary` —— 组内 ≥4 行时 `gap ≥ 1.1·avgH` 才是段边界（我们取 1.1 作为合并上限）。
  - ⚠️ `ocr-cluster-geometry.js` 那套（`shouldJoinLocalPaddleCluster` 等）**没有任何调用方**，
    没有照抄。

- 本轮改动：
  1. **新增 `core-translate/…/translate/TextLineGeometry.kt`**：`lineCount`（显式行数、
     文本换行数+1、1 取最大 —— 对齐参考项目 `candidateLineCount`）、`lineHeightPx`
     （横排 = 框高 ÷ 行数；单列竖排 = 列宽）、`isVerticalColumn`（`lineCount == 1` 且
     高 ≥ 宽×2.0；**文本含 `\n` 时永不判竖排**，避免重犯 2026-09-30 的弱宽高比误判）。
  2. **新增 `core-translate/…/translate/OcrBlockMergeRules.kt`**：收严后的判决
     （行内 / 堆叠两分支 + 朝向、字号、间距、对齐四道闸 + 稳定 `reason`）。
     相对参考项目**刻意收紧**：段落分支要求「宽度比 ≥0.35 **且** 边缘/中心对齐」
     （区域已知时退回参考项目的宽松口径）；不实现它的 `sharedSpeechBubbleContainer` 逃生门。
  3. **`TextBlock` 新增 `lineCount` 字段**：ML Kit 取 `block.lines`；Paddle 单框 = 1，
     `PaddleOcrBlockMerger.mergeGroupToBlock` 横排取行数、竖排取 1。
     为什么必须有：Paddle 合并块的文本里**没有 `\n`**（刻意用空格连接，防止换行漏进译文），
     不给行数就只能退回「整块高度当行高」——同一个坑 Paddle 链路会再踩一次。
  4. **接入三处本地分组链路**：`BubbleFirstRegionPlanner`（outside 与区域内拆分两处，
     区域内的 `vSep > maxH×1.2` 改成 `1.1 × 平均行高`）、`TranslateOrchestrator`、
     `WebtoonImageTranslator` 的 local_group 兜底。远程百度 bubble 合并
     （`BubbleMergeHeuristics` + `OpenAiVisionClientTest` 的 7 条锁值）**未改**。
  5. **诊断**：`WebtoonImageTranslator` / `TranslateOrchestrator` 新增一行
     `block_merge_reject`（只打「接近但被拒」的出对，最多 3 条，含 `reason/gap/阈值/lh/框`），
     避免下次再从「最终气泡数」反推。

- 验证：
  - 单测 **全模块 898 通过 / 0 失败**（`:core-translate:test`、`:app:testDebugUnitTest` …）。
    新增 `OcrBlockMergeRulesTest`（17 条，含现场几何回归）、`PaddleOcrBlockMergerTest`
    补行数断言（10 条）、`BubbleFirstRegionPlannerTest` 补 3 条
    （无区域时两气泡不合并 / 一个气泡里两段拆成两个 / 同气泡多行仍是一个）。
  - **真机夹具 1（区域内拆分路径，用户那张原图）**：`.verify/web/two-bubbles.html`
    （`two-bubbles.png` = 用户面板原图，`width/height` 属性 + `aspect-ratio` 都写全）。
    `python scripts/verify-browser-page.py --url http://127.0.0.1:8899/two-bubbles.html
    --out .verify/39_two_bubbles.png --logcat .verify/39_two_bubbles.logcat --settle 35`：
    `bubble_region_stats detected=1 blocks=2` →
    `block_merge_reject pairs=1 sample=[reason=GAP gap=49>38 lh=35 a=51,304,309x104 b=179,112,310x143]`
    → `bubble_first_result_stats regions=1 assignments=2 final=2`，
    **两条** `erase_target`（`케이지라고요…` / `악질들한테…` 各自成句）、`scene_ok bubbles=2`；
    截图里两个气泡各自有中文译文与盖板。
  - **真机夹具 2（outside 路径，`detected=0`，与真机现场同一条链路）**：
    `.verify/web/two-segments-outside.html`（`make_two_segments_outside.py` 合成「无气泡轮廓 +
    两组韩文」，几何按现场日志复刻）。日志：`bubble_region_stats detected=0 blocks=3` →
    `block_merge_reject pairs=1 sample=[reason=GAP gap=56>33 lh=30 a=73,282,254x88 b=188,130,300x96]`
    → `bubble_first_result_stats regions=0 assignments=2 final=2`，两条独立 `erase_target`、
    `scene_ok bubbles=2`。旧代码同一对的上限是 `1.35 × 96 ≈ 130px` → 必定合并（即用户现场）。

- **下一步 / 未做**：
  1. Lezhin 实机复测需要你的会话（脚本代跑不了）—— 已写入 `HumanTODO.md`；
  2. 远程百度 bubble 合并仍用旧口径（它的竖排放宽是刻意为之，有锁值单测）；
     若日后也要按行高收严，需要先把 `BubbleMergeHeuristics` 的百分比坐标系换算清楚；
  3. 多列竖排块的「行高」拿到的是**并集列宽**（偏大）——本轮靠字号闸兜住（比值 <0.65 直接拒绝），
     没有做逐列还原；
  4. `TranslateOrchestrator` 的竖排判定仍是旧口径（`height ≥ width×1.15 || 文本 ≤ 2 字`），
     与 planner 已定稿的 `columns/narrow_block` 判据不一致 —— 悬浮球链路可另起一轮对齐。

## 28.跨页接缝：缝落在「第 2 行之后一点」时误擦邻居气泡 + 归属空洞（2026-10-03）

- 背景（用户反馈 + 三张截图）：**「感觉跨页的处理不好。原文的页是卡在第二行的后面一点。」**
  截图证据链（本轮逐张读过）：
  1. 原始面板：上气泡 4 行韩文（`『케이지』라고요…!! / 접속종료를 하려면 죽거나 / 접속게이트로
     돌아가거나 / 두 가지 밖에 없는데…!!`）+ 下气泡 3 行；
  2. 元素检查卡 `…to.overflow-hidden 720×2880 w-full …focusable` 的高亮块上边缘**正好在
     第 2 行之后**（= 站点把这一页切成了两张 720×2880 的切片）；
  3. 结果态：跨缝气泡整块被换成 4 行中文，第 1 行后留一团灰色糊痕；
     **下面那个气泡的第 1 行被擦掉却没有译文**（只剩笔画残渣），第 2/3 行仍是韩文。

- 根因（读代码 + 真机日志形态定位，全部有文件行号）：
  1. **归属空洞（最致命）**：`SeamBubbleMerger.planSeamOwnership` 的规则 2（整块跨上边界）与
     规则 4（`box.top` 落在邻居条带内）**无条件 drop**，前提是「上一张图会移交」。但上一张图
     并不总能移交（`botH=0`、贴片不足 2px、配对失败都会让 `crossOut` 为空）——
     于是这块文字**两边都不管**，永远保持原文。用户截图里「下半段没译文」正是这一类。
  2. **条带比「被切开的半行」深得多**：带宽 `clamp(width*0.20,144,384)`（720px 宽 = 144px ≈
     两行多），于是下一张图正文的开头也在条带里；跨缝框/盖板/接缝带纹理不受限地伸进去，
     就会盖到邻居正文上（截图里被擦掉一半的那一行）。
  3. **配对刀锋**：`min(h)/max(h) ≥ 0.5` 对「上 2 行 / 下 1 行」正好卡在 0.5；
     `maxCrossHeight = band × 1.5 = 216px` 又挡掉 3 行以上的合并 → 真机日志 `paired_bottom=0` 是常态。
  4. **两半的锚点被夹**：`buildScene` 给 owned 跨缝气泡**不**设 `stitch_overflow`，
     渲染层会把 `centerY` 夹到 0..100 → 大半落在缝以下时译文被整体上提、与盖板错位；
     整块落在下条带里的移交块更会在**页脚**画出一行假译文。
  5. **接缝层失效不可恢复**：接缝上屏后宿主立刻摘掉两半；之后接缝层若因布局变化
     `target_detached` / `page_gap` 自我隐藏，两半不会回来 —— 那块台词原文译文都没有。
  6. **条带截断无感知**：跨缝框顶到拼接图底边时说明条带装不下剩余部分，OCR 拿到的是半句
     （用户截图里 `Azidhadidagirad` 这种胡言乱语就是这么来的），此前没有任何日志。

- 本轮已做（对齐计划 §4.1–§4.5）：
  1. **归属不再有空洞**（`SeamBubbleMerger.kt`）：规则 2/4 的丢弃改成**以 `incomingCross`
     真的覆盖为前提**（同一 0.6 重叠判据）；没覆盖的框本图**认领**并裁进可见区
     （`clipDetection`，行数按可见比例折算）；整块落在下条带里的框改为
     `SeamOwnership(cross = true, renderHere = false)` —— **认领并移交下一页，但不在本图渲染**。
     新增计数 `orphanAdopted / handedTail / cappedCross` 与**逐框判决** `verdicts`。
  2. **切开余量上限**（`SeamConfig.cutAllowancePx` = `max(32, 行高×1.6)`）：跨下边界的框/配对
     合并框一律裁到 `分界 + 余量`，条带深处属于下一张图的正文不再被盖板/纹理吃进去。
  3. **配对判据改行数跨度**：`min/max ≥ 0.5` 的刀锋换成「以较小那块为一行，跨度 ≤ 3」；
     `maxCrossHeight = max(48, 条带 + 行高×2)`（行高未知时退回旧口径，旧单测不受影响）。
  4. **接收侧擦字夹紧**（`crossPrepareBubbles`）：擦字区域再夹到**移交过来的真实字形轮廓**
     （`sourcePolygonBoundsPx`，与渲染层同一坐标口径），夹完 < 4px 就不夹（口径对不上时宁保守）。
  5. **owned 跨缝气泡允许越界**（`buildScene`: `stitchOverflow = crossFlags[index]`）：
     锚点按真实框走，超出画面由 root 的 `overflow:hidden` 裁掉 —— 既修错位，也修页脚假译文。
  6. **接缝层失效可恢复**（`mt-overlay-renderer.js`）：`suppressBubble` 改成「移出 DOM + 登记」，
     接缝层失效（`dropSeam` / `invalidateSeam`）时按 `seam_key` 把两半**贴回去**并打
     `MTSEAM restore seam=… reason=… nodes=N`；`removeScenes`（「原文」）清空登记表。
  7. **接缝带几何容忍放宽**：两切片间隙容忍 1.5px → **3px**（小间隙由带纹理盖住，比退回两半更好），
     拒绝原因仍为稳定字符串 `page_gap`，实测间隙放在 `gap_px` 字段。
  8. **诊断**：`slice_classify` 增 `orphan_adopted/handed_tail/capped_cross/cut_allow`；
     新增 `seam_verdict`（每框一行判决）、`cross_prep` 明细（本图要求擦哪一块，像素框）、
     `seam_strip_short`（跨缝框顶到拼接图底边 = 条带截断嫌疑）。
  9. **`incomingCrossBoxes` 坐标口径 bug（真机抓到，本轮修）**：`detections` 是**拼接图**像素，
     而 `CrossBubblePart.contentRect` 是**本图**像素 —— 直接比较少了一个 `topH` 偏移。
     实测 `topH=129` 时「可见部分重叠 96%」被算成 **56%**（阈值 60%）→ 上一张图已经移交的
     下半句被本图**又认领又翻一遍**（截图里能看到没盖住的残字）。修法：给 `contentRect`
     的 y 加 `topH` 再传进去。这条在「归属空洞」修好之后才暴露 —— 以前它只表现为「少抑制一次」。
  10. **真机端到端夹具**：`.verify/web/seam-after-line2.html` + `make_seam_after_line2.py`
     （用用户截图那张原始面板按切点切成上下两张等宽切片，2× 放大）。
     ⚠️ 夹具的 `<img>` **必须带 `width`/`height` 属性**：扫描器在图片解码前用元素盒子
     判缩略图，`width:100%;height:auto` 的图解码前盒子高 0 → 上半切片**根本扫不到**
     （实测 `scan scanned=1`，那一半永远是原文；加了显式尺寸才是 `scanned=2`）。

- 验证（本机）：
  - `:app:testDebugUnitTest` **148/148**（新增：上 2 行/下 1 行必须配对、切开余量裁短、
    条带内整块认领并移交、跨上边界块「有移交才丢」的双向用例、`resolveCutAllowance`、
    `maxCrossHeight` 带行高）；
  - `node app/src/test/js/mt-overlay-acceptance.test.js` **186/186**（新增 §14：
    2px 间隙可用 / 大间隙仍拒并带实测值 / 接缝失效后两半贴回 / 幂等 / 「原文」清登记表）；
  - 新增夹具 `.verify/web/seam-after-line2.html`（+ 生成脚本 `make_seam_after_line2.py`）：
    **直接用用户截图那张原始面板按切点切成上下两张等宽切片**，缝落在第 2 行之后一点、
    下半切片里还带着那个被误擦的完整气泡；
  - **真机端到端**（emulator-5554 + `scripts/verify-browser-page.py`，日志
    `.verify/22_seam_line2.logcat`、截图 `.verify/22_seam_line2.png`）：
    页 A `seam_scene mode=band bubbles=1 band=909x437@503,259 own=[b0] next=[c0]`、
    `seam_dispatch ok=true covers=1`；页 B `seam_verdict d1=dropped_top_handed`、
    `cross_prep px=[536,0~1378,177]`（擦字**只在移交过来的那半句**上，下面那个气泡没被碰）、
    `scene_ok bubbles=2 (owned=1 cross=1 incoming=1 final=2)`。

### 第二轮：用户报「那两段合并了」（2026-10-03 晚，合并规则太宽泛）

- 用户反馈（附截图）：**「合并规则是不是太宽泛了。那两段合并了。」**
  截图里两个**各自独立的气泡**被合成一句翻译（「笼子!! 死了全速 但痛苦的笑声也在笑。
  我回到了连接门或两个。!!即使你到了浩瀚，你也可能遭受缺血，即使你不能死！」），
  并且整块字号被放大到铺满两段区域。

- 根因（我上一轮改出来的回归，链条清楚）：
  1. `medianLineHeight` 取的是**框高中位数** —— 缝上一张图只有一个检测框时，
     「行高」就等于**整个多行块**（真机实测 461px = 4 行块）；
  2. `maxCrossHeight` 是 `条带 + 行高×2`，于是被放大到 **1128px**（真机日志 `max_cross_h=1128`）；
  3. `resolveEdgeWindow(maxCrossHeight, lineHeight)` 与 `resolveMaxPairGap(..., maxCrossHeight)`
     又都拿它乘系数 → 贴边窗口 **507px**、配对间隙上限 **507px**；
  4. 结果：缝下方条带里的半行残片与**几十像素外的另一个气泡**同时落在窗口里、间隙也在上限内
     → `pairScore` 通过 → 两块被「配对合并」成一句。

- 修法（**对齐参考项目 `C:\homework\translator` 的纪律，同时辨别它自己的问题**）：
  - 参考 `seam-grouping.js` 的做法：所有判据以**行高为单位**，且要求分组**锚定在缝上**
    （`crossesBoundary` 或「上贴边 + 下贴边」同时存在）；它还给匿名行加了
    `heightRatio ≥ 0.7`、`gap ∈ [-0.25, 0.7]×平均行高`、旋转差 ≤12°、**≥3 片**才成组。
  - **它的问题**（仔细辨别后没有照抄）：`heightRatio ≥ 0.7` + 「匿名行 ≥3 片」会漏掉
    最常见的「一条行被切成两片、上下两片行数不等」（我们现场就是 2 行 / 1 行，比值 ~0.45）；
    而它靠 `region_id` 认「同一个气泡」——我们的拼接链路没有 region id。
    所以：**保留**我们的「行数跨度 ≤3」（补上它的漏），**采纳**它的「间隙按行高算」。
  - 具体改动：
    1. `medianLineHeight` 改成真正的**单行高**：`框高 ÷ 行数`，行数取
       `max(sourceLineCount, 文本换行数+1, 1)` —— 后者正是参考项目的 `candidateLineCount`
       （真机实测：文本里明明有换行而 `sourceLineCount` 还是 1，只信它就又退回「整块高度」）；
    2. `resolveEdgeWindow(lineHeight)`：`max(24, 行高×0.6)` —— **与 `maxCrossHeight` 解耦**；
    3. `resolveMaxPairGap(upperH, lowerH)`：`max(48, 较小那块×0.6)` —— 同样解耦
       （同一条被切开的行，间隙不会超过半行）；
    4. `maxCrossHeight = 条带 + 行高`（只多一行，不再是两行）；
    5. `resolveCutAllowance = 行高×1.2`（半行 + 行距，不再多到能圈住下一行）。

- 验证：
  - 单测 **152/152**（新增：`separateBubblesAcrossTheSeamAreNotMerged`（缝下方另一个气泡
    只在半行之外 → 不合并）、`genuineMidLineCutIsStillMerged`（真被切开的行 → 仍然合并）、
    `lineCountFallsBackToTextLineBreaks`、`medianLineHeightDividesByLineCount`，并更新了
    `edgeWindow`/`maxPairGap`/`maxCrossHeight`/`resolveCutAllowance` 的钉值）；
  - 真机（emulator-5554，`.verify/23_seam_line2.logcat`）：
    页 A `edge_window=272 max_cross_h=661 cut_allow=545`（修前 507 / 1128 / 737），
    `seam_verdict d0=cross`、接缝带 `band=908x429@498,270`；
    页 B `seam_verdict d0=owned d1=dropped_top_handed`（**不再有 orphan/重复翻译**）、
    `cross_prep px=[534,0~1370,180]`（擦字只在移交过来的那半句上）；
    `scene_ok bubbles=2 (owned=1 cross=1 incoming=1 final=2)`。
  - 注：行数回退修好后行高还会再小一半（真机那条检测文本有换行而 `sourceLineCount=1`），
    窗口/余量会进一步收紧 —— 这一条只跑了单测，没再跑一遍真机。

- **还没做（下一步）**：
  1. 真机复测（RIDI 同一页）：看 `seam_verdict` 是否还有去向缺口、`cross_prep` 的擦字框是否
     仍在邻居气泡上、`seam_strip_short` 是否出现；
  2. **条带截断自动重裁**：`seam_strip_short` 出现时把下条带加高到 2×（上限 768px）重跑一次 OCR
     —— 本轮只做了检测与日志，重裁需要会话侧重入，留作下一轮；
  3. **接缝带译文字号偏大**（夹具实测：译文占满整个气泡、字比原文大）：怀疑 `sourceLineCount`
     在拼接图上被低估（`原文字高 = 框高 ÷ 行数`）—— 与 2026-09-30「0.82× 偏小」是同一口径的
     另一侧，要单独收口；
  4. 两切片源像素尺寸不同时接缝带的 scale 口径（当前只用本图比例，靠 2% 显示宽度检查兜底）。

## 进行中（遗留问题，未处理）

- **RIDI 里仍有少量「无译文」的图**（实测 `2 张无译文`）：OCR 有检测（`detected=1/2`）但分组没产出气泡
  （`bubble_first_fallback reason=empty_result`）。这类图**已不再静默**（状态行会显示「N 张无译文」），
  但还没修「为什么分组没产出」。下一步方向：`bubble_first_fallback` 走的是 local_group，
  要看它对「跨页大图 / 旁白压在画面边缘」这类版式为什么产出 0 组。
- **Lezhin 实机确认未完成**：无头探针拿到的是「作品加载中」（按 IP/会话校验），
  只能在你设备的会话里验。Kakao Page 与 **RIDI 已实机通过**。

## 27.内嵌浏览器 loading 框：对齐参考项目的 `.mt-loading-card`（2026-10-02）

- 背景（用户要求）：**「还需要加上参考项目 C:\homework\translator 那样 loading 框」**。
- 参考项目怎么做的（已读源码）：漫画链路上先给目标图挂一个 `div.mt-overlay-root.mt-overlay-loading > .mt-loading-card`
  —— 半透明白色胶囊（`rgba(255,255,255,.85)` + 1px 描边 + 阴影 + 呼吸动画），文案按阶段换：
  「提取单页图片…」「识别当前页…」「解析识别结果…」「翻译文字中…」「处理跨页…」「渲染结果…」；
  位置取**目标可见部分的中心**（`getLoadingOverlayCardPosition`，webtoon 长图按图片中心会跑到屏幕外）；
  处理完换成译文覆盖层。

### 本轮已做

1. **渲染层 `app/src/main/assets/mt-overlay-renderer.js`**：
   - 新增 `MtOverlay.showLoadingJson / hideLoading / clearLoadings`，卡片挂在**和译文覆盖层同一个 layer**
     （`.mt-overlay-layer`）里，跟着滚动由合成线程一起搬运；锚点 = 目标矩形 ∩ 裁切可见部分 ∩ 视口 的中心；
   - 幂等：同一张图重复下发只改文案、不重建节点（重建就是肉眼可见的闪烁）；图片移出视口时置 `visibility:hidden` 但不注销登记；
   - 纳入帧同步（`hasLiveOverlays` / `syncAllOverlays`），`removeScenes()`（=「原文」视图）会一并清卡；
   - CSS 与参考项目同款（胶囊 + 呼吸动画），额外加了一个 10px 转圈；并把 `.mt-loading-card/.mt-loading-label`
     加进**宿主样式隔离**规则（RIDI 那种 `div{font-size:13px;letter-spacing:-.03em}` 会压到卡片上）。
2. **渲染管线 `WebtoonImageTranslator`**：`translateImage(onPhase=…)` 阶段回调 + `WebtoonPhase`
   文案常量（`识别文字… / 翻译文字… / 擦字渲染…`），由管线在 OCR 前、翻译前、渲染前各回调一次。
3. **会话 `EmbeddedBrowserScreen`**：取图前挂卡（`读取图片…`），阶段回调经 `mainHandler.post` 回主线程
   下发（回调可能在 IO 线程，WebView 线程受限）；三条出口都摘卡（成功贴图 / 图里没文字 / 失败），
   会话 `finally` 再补一次 `clearLoadings()` 兜底（点「停止」/ 跳转 / 离开 tab 时循环里那次可能走不到）；
   `REMOVE_JS`（「原文」）也带上 `.__mt_loading_root` 与 `clearLoadings()`；
   **「原文」视图下不挂卡**（用户要的就是干净原图）；贴回会话（RE_SHOW_ONLY）不挂卡（不处理任何图）。
   新增诊断日志 `loading_card_reject`（只在渲染层明确拒绝时打，用来区分「没调用」和「调了被拒」）。
4. **验收**：Node DOM 桩测试 `.verify/web` 前新增 §13（`app/src/test/js/mt-overlay-acceptance.test.js`）；
   真 WebView `rendercheck.html` 增 §12（6 条）；新增探针页 `.verify/web/loadingcheck.html`
   （每 400ms 把 `.__mt_loading_root` 的 DOM 实况打到 console，logcat 过滤 `LCPROBE`）。

### 验证证据（模拟器 emulator-5554，`127.0.0.1:8899/loadingcheck.html`，三张真实漫画图）

- `LCPROBE` 实测（DOM 实况，非 UI 桩）：
  `roots=1 html=<span class="mt-loading-spinner"></span><span class="mt-loading-label">读取图片…</span> top=292` →
  `识别文字…` → `翻译文字…` → `擦字渲染…` → 贴图后 `roots=0`；下一张图卡片跟着跳到 `top=637`；
  图片移出视口时 `visible=hidden`。
- 三个出口都验过：图片处理完 `roots=0`；**翻译中切「原文」**立刻 `roots=0`（且此后隐藏态继续翻完第 3 张但不再挂卡）；
  **处理中点「停止」** `roots=0`（会话 `finally` 兜底生效）。
- 单测：`:app:testDebugUnitTest` **143/143**；Node 渲染层验收 **175/175**（含新增 21 条）；
  真 WebView 自检 `rendercheck.html` → **pass=47 fail=0**（含 §11/§12 共 12 条）。
- 注：uiautomator 的无障碍树**看不到**这个卡片（`pointer-events:none` 的装饰节点），
  所以验收一律看页面侧 DOM 探针 + 截图，别用 `.verify/ui.ps1` 找它。
- 模拟器验证前后已还原系统 HTTP 代理（`10.0.2.2:7890`）。

## 26.内嵌浏览器底栏：「原文/译文」与「翻译/停止」拆成两种语义（2026-10-02）

- 背景（用户反馈）：**「内嵌浏览器那里原文切换和翻译两个按钮的功能不太统一或者说清晰」**。
- 现状诊断（都在代码里对得上）：
  1. 底栏一行塞 7 个元素（`EmbeddedBrowserScreen.kt` 原 1382-1441 行）：3 个导航图标 + 状态行 + 「原文」+「翻译/停止」；
     实测 360dp 屏上状态行只剩 ~68dp（约 5 个字）。
  2. 「原文」是**一次性动作**且带副作用：`restoreOriginal()` 先 `stopSession()` 再摘覆盖层；按钮本身没状态、没禁用态，
     没译过也能点，点了回一句「已恢复原文」。
  3. 「翻译」是**三合一**：开始连续翻译 / 停止 / 把缓存译文秒贴回来（`needsReShow` 分支）—— 文案在「翻译」「停止」之间跳，
     颜色蓝↔红，都没说明这一下会做什么。
  4. 「恢复原文」在齿轮菜单里又出现一次，与底栏按钮重复。
  5. 隐性 bug：接缝盖板的贴回依赖会话局部变量 `seamBySrc`，而贴回走的是**新会话** → 该路径恒为空，
     「原文 → 翻译」之后接缝那一段译文贴不回来。

### 设计定稿（用户从三个模型里选定「分段开关 + 独立任务按钮」）

| 概念 | 控件 | 性质 |
| --- | --- | --- |
| 看什么 | 「原文｜译文」两段式开关 | 只摘/贴译文层，**不**启停任务 |
| 翻不翻 | 「翻译/停止」主按钮 | **唯一**能开始/停止会话的地方 |
| 翻到哪了 | 状态行（行1 右侧） | 只写事实，首次空态才写引导 |

- **运行中点「原文」= 只隐藏，后台继续翻**（对齐参考项目 `C:\homework\translator` 的 `displayMode` 语义）；
  隐藏期间结果照常落缓存（`renderedScenes`/`renderedTokens`），只是不上屏、不进 `placedIds`，所以「译文」贴回是秒回。
- 「译文」在会话没跑时起一轮**只贴回**的一次性会话（`BrowserSessionMode.RE_SHOW_ONLY`），不再借用「翻译」按钮。
- 没有译文可切 → 分段开关置灰禁用（不再"点了没反应"）；齿轮菜单删掉「恢复原文」。

### 本轮已做

1. **新增 `app/.../app/BrowserTranslateUiPolicy.kt`（纯函数策略 + `BrowserTranslateUiPolicyTest` 8 条）**：
   把「什么状态下哪个控件可用/显示什么文案」钉成表格，避免以后再漂移（废掉「能点但没反应」这类问题）。
2. **`EmbeddedBrowserScreen.kt`**：
   - 底栏拆两行（行1 导航 + 状态行；行2 分段开关 + 主按钮），新增 `BrowserViewModeToggle`（选中段品牌色浅底+描边，
     与搜索引擎芯片同视觉语言；`contentDescription` = 「显示原文」/「显示译文」+ `selected` 语义，便于 `.verify/ui.ps1` 断言）；
   - 主按钮复用 `MtPrimaryButton`（给 `MtUi.kt` 加了 `height` 参数，默认 52 不变）；运行中红色「停止」+ 状态行小转圈；
   - `restoreOriginal()` → `showOriginal()`（不停会话）+ 新增 `showTranslations()`；`stopSession` 一起复位 `reShowBusy`；
   - 会话新增 `sessionMode` / `isViewVisible` / `onRendered` / `onFinished` 参数：贴图三处（缓存场景、缓存整图、新图场景/整图）
     与 `afterScenePlaced` 全部按视图闸门走，隐藏时不贴/不计数/不登记；`RE_SHOW_ONLY` 跳过一次 OCR 后直接收尾；
   - `placedIds` / `seamBySrc` 提升到 composable 作用域（修掉上面第 5 条隐患）；页面跳转重置视图与 `hasRenderOnPage`；
   - 「已显示 N 张」改用 `placedIds.size`（原来是"贴回次数"，会把同一张重复计数），隐藏时改说「已翻 N 张」。
3. **`.verify/web/rendercheck.html` 增 §11（6 条断言）**：`removeScenes → applySceneJson(同一份场景)` 后
   只重建一个 root、图层 8 个且 id 不重复、译文文本仍在 —— 这是「原文/译文」往返的 DOM 前提。

### 验证证据（模拟器 emulator-5554，本地验证页 `127.0.0.1:8899`，OCR=PaddleOCR / 翻译=ML Kit 本地）

- 单测：`:app:testDebugUnitTest` **143 个用例 / 12 个类全绿**（含新增 8 条）；`:app:assembleDebug` 成功。
- **未翻译态**：分段开关置灰，dump 里 `content-desc="原文/译文显示切换（还没有译文）"`；点它**无任何日志**（真禁用，不是"点了没反应"）。
- **运行态**：点「翻译」→ 主按钮变「停止」、开关可用；状态行 `已显示 1 张 · 缓存1 · 监听新图中…`（截图 `.verify/15_viewmode_running.png`）。
- **运行中点「原文」**：logcat `view_mode_set mode=original running=true cached=1`，**没有** `session_stop`；
  页面上的译文节点全部消失；状态行 `原文显示中 · 后台继续翻译 · 已翻 1 张…`；主按钮仍是「停止」。
- **后台继续翻**：15 图页面在「原文」态下连翻 11 张，日志逐张 `scene_cached_hidden bubbles=N`（只落缓存不上屏），
  状态行 `原文显示中 · 后台继续翻译 · 已翻 12 张 · 缓存1 · 1 张无译文…`。
- **点「译文」贴回（会话在跑）**：下一轮 `scan … reshow=14`，14 张覆盖层一次贴回（截图 `.verify/17_viewmode_reshow_many.png`）。
- **点「译文」贴回（会话已停）**：`session_start token=3 mode=RE_SHOW_ONLY` → `session_end token=3 mode=RE_SHOW_ONLY done=0 shown=1`
  —— `done=0` 证明没跑 OCR/网络，状态行 `已显示 1 张译文`。
- **往返 3 次无副作用**：每轮 `done=0 shown=1`，无重复 OCR；译文文本节点计数 8 → 0（原文）→ 8（译文），**无重影**。
- **刷新/跳转**：`session_stop reason=页面已跳转…` + 分段开关回到禁用态（`hasRenderOnPage=false`）。
- **齿轮菜单**：已无「恢复原文」条目（截图 `.verify/16_menu_no_restore_original.png`）。
- **WebView 自检**：`.verify/web/rendercheck.html` → **RC SUMMARY pass=41 fail=0**（含新增 §11 六条）。

### 待办（需真机看观感）

见 `HumanTODO.md` 2026-10-02 条目。另：模拟器验证前后已还原系统 HTTP 代理（`10.0.2.2:7890`）。

## 25.内嵌浏览器取图重构：站点适配表 + 懒加载/blob/canvas + 滚动容器坐标（2026-09-30）

- 背景（用户反馈）：**「kakaopage 可以，其他不行」**，Lezhin / RIDI 点「翻译」没反应；
  用户实际在用的三站是 Lezhin、RIDI、Kakao Page。
- 先纠正了一个前提：模拟器上装的是 **09:42 UTC** 的包，而本轮改动是 **21:0x–21:33** 才写的 ——
  **从未构建、从未安装**。所以「其他不行」是旧构建的表现，先重装再谈修复。

### 根因（三个真实 bug，都有证据）

1. **`lazyUrlOf` 无条件返回 `currentSrc`** —— 懒加载站的 `currentSrc` 恰恰是那张占位图，
   于是 `data-src` 上的真地址永远轮不到。表现：站点规则**命中了**（`explicit=3/4`）
   但候选一张都不剩。这是「Kakao 能翻、别的不能」的最直接原因。
2. **`isUsableImageValue` 把大 base64 当占位** —— `data-src` 上是 2.3 万字符的 base64 真图，
   因为 `naturalWidth=1`（占位图尺寸）被 `minNaturalWidth=200` 判成缩略图丢掉。
   区分「图还没来」必须看**地址来源**（`src` / `currentSrc` 还是懒加载属性），不是看尺寸。
3. **`isExcluded(el, doc)` 传错参数** —— 把 `document` 当成了排除项数组，`closest(document)`
   抛 TypeError，异常一路冒到 `collect` 外面被静默吞掉 → **配了排除项的站点整轮扫描返回空**，
   且日志里没有任何线索。现在每个候选单独兜异常，错误随结果带回（`errors` 字段）。

### 本轮已做

1. **`BrowserScanScript.kt`（新）** —— 取图扫描脚本从 `EmbeddedBrowserScreen` 里内联字符串
   变成独立模块，分两层：
   - 通用层：懒加载属性（`data-src`/`data-original`/`data-lazy-src`/`data-echo`…）、
     `srcset`/`<picture>`、CSS 背景图、`<canvas>`、`blob:`/`data:`、iframe（最多 4 个）；
   - 站点层：额外选择器、排除区、更合适的尺寸阈值。
   **坐标契约变了**：`left/top` 从「文档坐标」改成「**定位宿主**坐标系」，宿主 = 最近的可滚动
   祖先（与 `mt-overlay-renderer.js` 的 `resolveOverlayHost` 同一判据）。整图 PNG 兜底路径
   改成插进同一宿主，不再无脑挂 `document.body`（否则内层滚动时图文分家）。
2. **`BrowserSiteAdapter.kt`（新，`core-store`）** —— 12 个内置站点规则（含用户三站），
   纯数据 + 纯函数，匹配取**最长命中模式**让特化压过泛化。每站带 `note` 说明依据。
3. **`extractPagePixels`（新）** —— 让页面把像素交出来：`blob:` / `<canvas>` 走
   `toDataURL` + 分片回传（350k 字符/片）。画布被跨域污染时返回 `reason=tainted`，
   明确上报而不是静默失败。
4. **空结果画像** —— 扫不到图时状态行变成
   `没找到可翻译的漫画图（img=0 canvas=2）· 画面在 <canvas> 里：…`，
   用户看得见才有得报。
5. **站点适配 UI** —— 齿轮菜单新增「站点适配：Kakao Page / 通用规则」一行 + 开关；
   支持逐站关闭（`browser_disabled_sites`），总开关 `browser_site_adapter` 默认开。
6. **防注入损坏** —— 配置内联进 JS 前转义 U+2028/U+2029（它们是合法 JSON、却是 JS 换行符，
   不转义会 `evaluateJavascript` 语法错 → 表现为「点了完全不动」）。

### 验证（证据）

- **Node 真实浏览器验收**：`node scripts/scan-script-verify.mjs` → **34/34**。
  夹具覆盖：内层滚动容器坐标、`data-src` 懒加载、`<canvas>`、`blob:`、跨域污染画布报
  `tainted`、`<picture>`/srcset、CSS 背景图、排除区、容器命中去重、缩略图过滤。
  脚本从 **Kotlin 源码现抠**（不复制），抠不出来直接报错，避免「测试有拷贝、实现改了没跟上」。
- **Kotlin 单测**：Browser 相关 **82 项**全绿（`BrowserScanScriptTest` 15 项新增、
  `BrowserSiteAdapterTest` 17 项新增，含「不许写死哈希类名」这条约束）。
- **设备端到端**（`emulator-5554`，新包 `lastUpdateTime=2026-09-30 14:20:34 UTC`）：
  - `big.html`：`scene_ok bubbles=7`，截图确认 7 个气泡全变中文。
  - `.verify/web/lz.html`（自建「内层滚动容器 + `data-src` 懒加载」夹具，Lezhin 形态）：
    `scan pending=3 … scanned=3 lazy=3 hosted=3` → `scene_ok bubbles=7 host=scroll`。
    **`host=scroll` 就是关键**：覆盖层挂进了内层滚动容器（旧实现挂 document，滚动即错位）。

### 真实站点探针（`node scripts/real-site-probe.mjs`）

无头 Chrome 直接打开真页跑同一份脚本（用户给的免登录链接）：

- **Lezhin** `…/comic/gamesal/1`：页面文本 `01 화 5 / 37`（确实是阅读页），但图片区一直是
  「작품을 불러오고 있습니다」（作品加载中）→ 无头环境拿不到页图。**选择器 `.scroll-view img`
  命中 5 次**，确认阅读器本体是 `.scroll-view`；同时发现 `notice_contents` 警示图
  （`ko_warn_black.webp` 720×616）会被当正文，**已加进排除区**。
- **RIDI** `…/books/5208000065/view`：被 **Cloudflare 安全验证**拦下（`Ray ID …`），
  无头环境进不去。

### 未验完的部分（见 `HumanTODO.md`）

- Lezhin / RIDI 的**实机**取图结果（需要你设备上的登录会话）。
- RIDI 的阅读器是不是 `<canvas>`、画布有没有被跨域污染（决定要不要走「原生重取页图」）。
- 若确认被污染，备选方案（**尚未实现**）：用 `POST https://ridibooks.com/api/web-viewer/generate`
  `{"book_id":…}` 拿 `data.pages[].src`，再用现有 `BrowserImageDownloader`（已带 WebView
  Cookie + 页面 Referer）下载 —— 完全绕开画布与污染问题。该接口非公开，随时可能变更。

### 用户实测后的第二轮（2026-09-30 晚，RIDI「翻译失败」）

你实测 RIDI 后日志给出了**根因，而且是我这轮引入的**：

```
site_adapter page=ridibooks.com/books/5208000065/view adapter=ridibooks rules=true   ← 适配命中
scan pending=6 reshow=0 scanned=6 adapter=ridibooks explicit=68 frames=0 lazy=0 hosted=0
session_fail RuntimeException: A WebView method was called on thread
  'DefaultDispatcher-worker-1'. All WebView methods must be called on the same thread.
```

4. **`fetchImageBitmap` 在 IO 线程上碰 WebView** —— 这个函数整段跑在
   `withContext(Dispatchers.IO)` 里，而 blob/canvas 分支要调 `extractPagePixels()`
   （内部是 `webView.evaluateJavascript`）。WebView 方法是线程受限的，直接抛异常 → 会话当场结束
   → 表现就是「RIDI 翻译失败」。RIDI 第一张页图偏偏就是 canvas/blob，等于一张都翻不了。

   第一版修复用 `withContext(Dispatchers.Main)` **没生效**：栈里仍然是 worker 线程。
   说明这个环境里 `Dispatchers.Main` 没有正确落到 Android 主线程（其行为取决于
   `kotlinx-coroutines-android` 的 `MainDispatcherFactory` 是否被加载，不可用时会**静默**
   退化成共享线程池）。最终改成**自己绑 Looper**：

   ```kotlin
   private val mainThreadDispatcher: CoroutineDispatcher by lazy {
       Handler(Looper.getMainLooper()).asCoroutineDispatcher()
   }
   ```

   语义明确、不依赖任何隐式注册。教训：涉及「线程受限的框架对象」时，别信 `Dispatchers.Main`
   一定存在，要么自己绑 Looper，要么在调用点断言线程。

5. **扫描脚本不再静默吞异常** —— `collect()` 整个帧失败时会带上 `message + 栈首行`，
   随结果 JSON 的 `errors` 字段回传并进日志。上面那个「explicit 命中 68 条、候选只剩 6 张」
   的疑点就是靠这个机制暴露的（不然又是一次「日志里什么线索都没有」）。

**修复后的验证**（设备端，夹具页）：

- `.verify/web/cx.html`（新夹具，`pwsh .verify/make_canvas_page.ps1` 生成）：
  一页 `<canvas>` + 一页 `blob:` 对象 URL，**都画着真韩文**，放在内层滚动容器里。
  改这个夹具是为了补上一个盲区：原来的 `rc.html` 是纯色块，取像素成功也证明不了
  「取到的像素是对的」——纯色块永远 OCR 不出东西。
- 结果：`scan pending=1 … hosted=1` → OCR `detected=2 blocks=3`，读到的原文是
  `고마워요` / `그날 밤, 비가 내렸다` / `기다려 주세요`（**确实是从画布里取出来的像素**）
  → `render_done bubbles=3` → `scene_ok bubbles=3 rebuilt=true host=scroll`，无异常。

**真实 RIDI 实机复测（`https://ridibooks.com/books/5208000065/view`）**：

```
adapter=ridibooks rules=true
scan pending=2 … scanned=2, 4, 6, 7, 9 …        ← 阅读器边滚动边挂新页图
image_no_text url=blob:https://ridibooks.com/…   ← 页图是 blob: 对象 URL，
                                                   RIDI 把字节在 JS 里解出来交给 <img>
scene_ok bubbles=1 … done=7                      ← 逐张翻译，会话不再中断
```

截图确认：两个气泡已是中文（「我会把它放在笼子里。」「我不能吃其他蠕虫。」），
状态行 `翻译中 · 已完成 20 张`。

两个附带结论：

1. **RIDI 的页图是 `blob:`，不是 `<canvas>`** —— 之前调研推测「canvas 渲染」在这本书上不成立。
   这意味着「画布被跨域污染」那个担心的方案（原生重取页图）**暂时不需要**：
   `blob:` 是同源对象 URL，页面侧 `toDataURL` 一定能导出。
   仍需留意的反例：若某本书走 canvas 且被污染，会打 `pixel_extract reason=tainted`。
2. **`explicit=68` 是个观察点** —— RIDI 页面上 68 个元素命中了选择器，但只有 2~9 个是真页图。
   候选里混进了 UI 图（那些 `image_no_text` 基本就是它们）。目前不影响正确性（UI 图 OCR 不出文字，
   会被跳过、也不会贴覆盖层），但白跑 OCR 是浪费；后续可按「同一容器内宽度一致 + 纵向连续」
   再收一道，不急。

### 第三轮：用户报「有一张图是原图，没有覆盖层」（2026-09-30 晚）

用户的原话是「夹在『翅膀很漂亮』和『所以你拯救了蝴蝶吗』中间那张**是原图，没有覆盖层**」，
并问「是没有重试机制吗」。日志给出了答案，而且**卡顿和漏图是同一个根因**：

6. **`evaluateJavascriptSuspend` 没有超时兜底** —— 原来是
   `suspendCancellableCoroutine { evaluateJavascript(it) { r -> resume(r) } }`。
   回调在「页面正在导航 / WebView 已销毁 / 渲染主线程被同步脚本卡住」时**永远不会来**，
   协程就永久挂住 → **整个连续翻译会话停摆**：不再扫描、不再翻图，UI 还显示「翻译中」。
   实测到的表现就是主循环出现 **25.6s / 39.6s / 41.7s / 55.8s** 的空档（单张翻译其实只要
   300–900ms，所以问题不在翻译）。用户在这段时间滑过的图**再也没人管**。
   现在加了 3 秒超时 + 超时即打 `js_eval_timeout what=…`，调用方本来就把 `null` 当「这次拿不到」，
   会走重试或下一轮。

7. **「处理过但没产出译文」的图每轮重发一遍** —— 这条才是 50 秒空档的真凶。
   `scene != null` 时无论有没有气泡都会 `renderedScenes[src] = scene`，于是
   `needsReShow()` 永远为真（它以为覆盖层是被「原文」摘掉的）→ **每轮扫描都重新下发一次空场景**，
   白占主线程。而用户看到的是「原图 + 没有覆盖层」，它还不再重试。
   新增 `processedWithoutResult` 集合：这类图既不算「待处理」（不重跑 OCR），也不算「已渲染」
   （不重发空场景）。日志里 `image_no_bubbles` 与 `image_no_text` 都进这个集合。

**修复效果（同一本书、同一路径实机复测）**：

| | 修复前 | 修复后 |
|---|---|---|
| 扫描空档 | 25.6s / 39.6s / 41.7s / 55.8s（共约 2.7 分钟） | **无 >6s 空档** |
| 进度 | 长时间停在同一个 `done` | `done=1 → 2 → 3 → 4` 连续推进 |

顺带做的两件小事：

- **状态行现在会显示「N 张无译文」**。以前这类图是**静默**跳过的，用户只看到「某张图没翻」，
  分不清是识别不到还是程序漏了。这是「排障规则」里要求的：关键状态必须可见。
- `MAX_ATTEMPTS_PER_IMAGE` 3 → 5，并加了 `scan_slow` / `image_slow` 两处慢操作日志
  （超过 2s / 5s 才打，正常路径零噪声）。

**还没修的**：那些「2 张无译文」的图，是不是就是用户看到的那一张，还需要确认。
它们的特征是 OCR `detected=1/2` 但 `bubble_first_fallback reason=empty_result` ——
**分组**没把检测到的文字变成气泡。这是识别质量问题，不是流程问题，下一步单独查。

### 第四轮：用户报「跨页气泡的下半段没翻译」（2026-09-30 深夜）

用户先确认 **Lezhin 也能翻译了**，然后给出一个更精确的 bug：

> 「可能是跨页的气泡框翻译有问题。刚刚那个 ridi，没翻译的也是。它是一个跨页的气泡框，
> 但是有两段。一段在上面那页，一段在下面。然后下面的那个就没有翻译。」

这条把第三轮那个「某张图没翻」直接指向了**接缝（seam）链路**。日志证据：

```
页A  seam_scene: mode=band own=[b0] next=[c0]  render_done: bubbles=1 crossOut=1 seam=1
页B  render_done: bubbles=1 incoming=1 crossOut=0 seam=0     ← 收到 incoming 却没接缝
```

`Outcome.bubbleCount = finalBubbles.size + incomingCross.size`，页B 是 `1 + 1 = 2`，
但页A 渲染出的场景里**只有 1 个气泡**：

**下半那半进了 `incomingCross`（计数进去了）、却在 `buildScene` 里没被画进场景。**

三条候选路径，**没有猜**，而是加了精确计数让它下次自己说话：

1. `incoming=1 cross=1 final=2` 而渲染层只画了 1 个 → 问题在**下发/渲染层**
   （`mt-overlay-renderer.js` 的 `stitchOverflow` / 越界裁剪）；
2. `incoming=1 cross=0` → 卡在 `crossPrepareBubbles`（4 像素门槛、或坐标算出界）；
3. `incoming=0` → 上半那页根本没交出来。

为此加了 `sceneDiag`：`WebtoonImageTranslator` 在 `buildScene` 里记下
`owned / cross / incoming / final` 四个数，随 `Outcome` 带出，会话日志里打在 `scene_ok` 后面：

```
scene_ok bubbles=1 rebuilt=true host=document (owned=1 cross=1 incoming=1 final=2) done=…
```

> 为什么值得单独加这个：`bubbleCount` 是**和数**，本来就分不清「没进来」和「进来了没画」。
> 这是排障规则的直接应用 —— **先让关键计数可见，再改代码**。

**当前状态（2026-09-30 15:25 UTC 的包）**：诊断已装、跨页气泡的修复**尚未动手** ——
等下一次实机日志确定是上面三条里的哪一条，再改对应那一处。

### 过程记录：验证脚本把设备卡住过一次

第四轮期间我让 `scripts/verify-browser-page.py` 在设备上跑 80 秒的自动化验证，
它**卡在等待环节一直没退出，还占着模拟器**，用户反馈「刚刚好像卡住了」。

根因两条：

1. `wait_for()` 里的 ANR 弹窗处理是**无条件循环**：只要界面上老有「Wait」按钮，
   它就一轮一轮点下去，永远不会结束；
2. 没有全局超时，任何一步卡住都能把整个脚本无限拖住。

已加**三重保护**（用户要求「把验证脚本加个硬超时，防再挂住」）：

- **全局硬超时**：默认 300 秒（`--timeout` 可调），到点抛 `DeadlineExceeded`、
  以退出码 3 结束；
- **等待/取界面每次前检查剩余时间**，卡在轮询里也会被叫停；
- **ANR 弹窗最多连点 3 次**，之后判定「设备不健康」并放弃等待；
- 单个 `adb` 子进程超时封顶 60 秒。

教训：**给设备跑自动化，脚本自己必须有终点**；「等 UI 出现」这类循环没有硬超时，
等于把设备的控制权交给运气。

### 第五轮：用户给出缺句原文，范围收窄到「OCR 没认出来」（2026-09-30 深夜）

用户提供了那句没翻译的原文：**`햇빛을 받으면 반짝반짝 빛나고…`**，并说明它在
「翅膀很漂亮」和「所以你拯救了蝴蝶吗」之间。

有了具体句子就能逐句核对。本轮 OCR 认出的**全部**原文（`erase_target` 去重）是：

```
일렉스. · 나비를 무척 좋아하는 모양이구나. · 날개가 예쁘잖아요. · 그래서 나비를 구해줬니?
다른 벌레들이 잡아먹지 못하게. · 새장에 넣어줄 거예요. · 일렉스, · 감히 예쁜 나비를…
더러운 거미는 죽어야 해요. · 다른 거미들이 또 나비를 노릴지도 몰라요. · 그래서 근처에…
```

对照位置：`날개가 예쁘잖아요.`（翅膀很漂亮）之后直接就跳到 `그래서 나비를 구해줬니?`
（所以你拯救了蝴蝶吗）——**那句 `햇빛을 받으면…` 完全不在 OCR 结果里**。

**所以第四轮怀疑的「跨页下半没画」被排除了**：新加的计数证明接缝数据是齐的
（`scene_ok bubbles=2 (owned=1 cross=1 incoming=1 final=2)` —— 数据齐、也确实画了）。
问题在更前面：**OCR 识别 / 分组**。

于是再加一层诊断（只在可疑时打）：**当 OCR 文字块数多于最终气泡数时**，
把块的原样文本与坐标打出来 ——

- `ocr_texts_nobubble`：分组完全失败（有块没气泡）时打；
- `ocr_texts_dropped`：有气泡、但有块没被分进去时打。

三种走向一眼可辨：

| 日志 | 结论 | 改哪儿 |
|---|---|---|
| 块清单里有这句 | 分组把它漏了 | `BubbleFirstRegionPlanner` 归属判据 |
| 块清单里没有 | OCR 没认出来（小字/低对比/斜排） | 检测输入（放大、二值化、分辨率） |
| 连 `ocr_texts_*` 都没打 | 被并进了别的块 | 合并逻辑 |

**待用户复测**（新包 `lastUpdateTime=2026-09-30 15:32:51 UTC`）。

### 第六轮：盖板外扩改为随字号自适应（2026-09-30 收尾）

用户反馈：**「现在的译文下面有时候会有一点点原文残留。所以感觉覆盖层需要扩大一点点。」**
（截图：译文下缘能看到原文字形的一线笔画。）

根因：盖板（`cover_box`）的外扩是**固定 3px**（`COVER_PAD_PX`）。这个值来自同一天早些时候
用户「不扩展、最多几个像素」的要求 —— 但那次投诉的根因是**当时拿排版框（字形框 ×1.3）当盖板**，
而不是「3px 这个数本身不对」。固定 3px 在韩文小字上刚好，而韩文字形（尤其带收音的）
会探出 OCR 字形框一点点，**字号越大探得越多**，大字上就露出一线原文。

改法：**外扩随字高自适应并封顶** ——

```kotlin
fun coverPadPx(lineHeightPx: Float): Float =
    (lineHeightPx * COVER_PAD_RATIO).coerceIn(COVER_PAD_MIN_PX, COVER_PAD_MAX_PX)
// 0.06 / 3px / 8px
```

- 字高 108px → 约 6.5px（比原来多一线，够盖掉残留）；
- **8px 硬上限**：不会回到「盖板大出许多」那个被投诉过的状态；
- 三处（`region_polygon` / 四边形外扩 / `cover_box`）共用同一个值 ——
  它们口径不一致时，实底填充会被轮廓裁掉一圈。

**为防「调参调过头」，把逻辑抽成纯函数并加了 3 条单测把两个方向都钉住**：

| 测试 | 守的是什么 |
|---|---|
| `coverPadPx_neverShrinksBelowOriginalThreePixels` | 小字/字高未知 → 退回 3px，不许退步 |
| `coverPadPx_growsWithLineHeightButStaysCapped` | 大字要变大，但**必须封顶**，并断言上限仍是「几个像素」量级 |
| `coverPadPx_isMonotonicAndNeverExceedsCap` | 字高 1→500px 全程单调不减、不越界 |

> 为什么值得为「几个像素」写三条测试：这两个要求（盖多一点 / 盖板别太大）
> 是**互相拉扯**的，而两者只差几个常量。没有测试守着，某次调参就会悄悄越界，
> 而这类越界在真机上只表现为「观感不对」，很难反推是哪个数错了。

`SeamBandGeometryTest` 现在 10 项、app 单测合计 **122 项**全绿。

### 第七轮：OCR 质量闸门（过滤 `cYa` 这类误检噪声）（2026-09-30 收尾）

用户反馈：**「paddle 识别会出现这种字母。它没有去掉置信度低的识别框吗。
此外可能需要过滤一下这种无意义的句子」**（截图：空白处出现 `cYa`）。

#### 根因：只有一个「重试闸门」，没有「采纳闸门」

`PaddleQuadGeometry.isWeakResult`（分数 < 0.72 或无目标文字）**只用来决定
「要不要再转 180° 重试」**，重试完不管好坏都照样 `return` —— 于是误检一路流到
分组 → 翻译 → 覆盖层，最后被画在画面上。

设备日志完整复现了这个现象，**而且给出了分数，直接验证了判据该怎么设计**：

```
paddle_quad rot=-26 orient=180 text=cYa   score=0.550
paddle_quad rot=0   orient=0   text=caal  score=0.548
paddle_quad rot=0   orient=0   text=S     score=0.710   ← 高分噪声
paddle_quad rot=0   orient=0   text=O     score=0.783   ← 0.783！分数阈值杀不掉
…而真实台词：다른 거미들이 0.905 / 노릴지도 몰라요. 0.977
```

**结论：只靠分数阈值不够**（`S`/`O` 高达 0.71/0.78），必须加「目标语言文字数为 0」这一条。
真实韩文台词都在 0.90+，两者分得很开。

#### 改法

新增 `PaddleQuadGeometry.isAcceptableResult(text, score, lang)`，在
`PaddleOcrLocalTextDetector.recognizeQuad` 里做**入口质检**，不达标整条丢弃：

1. **分数下限** `MIN_ACCEPT_SCORE = 0.55`；
2. **必须是目标语言文字**：韩文页面上一个韩文字都没有 → 丢弃（专杀 `cYa`）；
3. 纯标点/无字母数字 → 丢弃。

两条刻意的设计约束：

- **只对韩文要求脚本**。日语**故意不要求** —— 日漫拟声词常是拉丁/片假名混排
  （`BANG`、`ドドド`），按脚本过滤会误杀。**宁可漏过滤，不可误杀。**
- 用「至少 1 个韩文字」而不是比例：韩漫里可能有纯拉丁的拟声词/外来语，
  比例会误杀；而「一个韩文字都没有」出现在韩文页面上基本就是噪声。

丢弃时打 `paddle_quad_reject quad_idx=… score=… script=… text=…` ——
不然「噪声莫名消失/出现」又会变成无线索排查（排障规则：关键决策要有日志）。

#### 与已有过滤器 `NonTranslatableText` 的分工（别混）

| 层 | 处理对象 | 行为 |
|---|---|---|
| **OCR 质量闸门**（本轮新增） | 误检噪声（`cYa`、`S`） | **丢弃**，不贴覆盖层 |
| `NonTranslatableText`（已有） | 纯数字/时钟/日期/URL/字母数字编码 | **原样直显**，跳过翻译引擎省钱 |

用户截图里那个漏在**第一层**：`cYa` 是「合法但无意义」的字符组合，
`isNonTranslatable` 判它可翻译（含字母），于是被翻译并显示。

#### 测试

`PaddleQuadGeometryTest` 新增 6 条，现在 18 项：

| 测试 | 守的是什么 |
|---|---|
| `acceptableResult_rejectsLatinNoiseOnKoreanPage` | `cYa`/`a c`/`c Y`/`XYZ` 全丢，**高分也丢** |
| `acceptableResult_acceptsRealKoreanEvenWhenShort` | `큭`、`얼음` 这类一个字的短台词不许误杀 |
| `acceptableResult_rejectsLowScoreRegardlessOfLanguage` | 分数下限对所有语言生效 |
| `acceptableResult_neverKillsJaLatinOnomatopoeia` | `BANG`/`ドドド` 不许误杀（防「改韩文顺手改了日文」） |
| `acceptableResult_rejectsPunctuationOnlyAndBlank` | 纯标点/空白 |
| `weakResultAndAcceptableResultAreDifferentGates` | 两个闸门职责不同，**高分噪声只被后者挡住** |

#### 一个已知的遗留风险（已评估，暂不处理）

`EngineSelectingTextDetector` 在「Paddle 返回空」时会回退 ML Kit。加了闸门后，
某页若 Paddle 只产出噪声（被全滤掉 → 空），就会触发回退，理论上噪声可能从 ML Kit 回来。
评估：**暂不处理** —— 回退只在「Paddle 一无所获」时发生，此时 ML Kit 顶多也返回噪声，
最坏情况不比改之前差；而「ML Kit 找到了 Paddle 漏掉的真文字」是收益。
若日后确认噪声真的从 ML Kit 回来，再改成「只有 Paddle **抛异常**才回退」。

### 第八轮：盖板「只对 ML Kit」再扩大一点点（2026-10-01）

用户反馈：**「现在的译文下面有时候会有一点点原文残留。所以感觉覆盖层需要扩大一点点。仅对于 ML Kit。」**
（截图：白色气泡里「我睡了三个小时。」下方露出一线原文字脚。）

#### 为什么上一轮（第六轮）的自适应外扩没根治

第六轮把盖板外扩从固定 3px 改成 `clamp(字高×0.06, 3, 8)`，但那是**通用档**。
用户这次的「仅对于 ML Kit」正是关键：两条链路的**字形框来源根本不同**——

| 引擎 | 字形框来源 | 盖板会不会切字 |
|---|---|---|
| PaddleOCR | **逐字紧贴字形的四边形** | 不会，轮廓就是字形本身 |
| ML Kit | 只给**块级矩形**，字形范围靠 `TextInkBounds` 在框内做 OTSU 反推 | **会** —— OTSU 把收笔/抗锯齿这类浅像素判成背景，墨迹框下沿落在字形里 |

于是 ML Kit 的盖板下边正好切在原文最后一行笔画上 → 译文下方那一线残留。

#### 改法：按「有没有文字四边形」分档（判据 = `bubble.polygon == null`）

| 路径 | 均匀外扩 | 下沿额外 | 下沿合计 |
|---|---|---|---|
| 有四边形（PaddleOCR） | `clamp(字高×0.06, 3, 8)`（**一个数没动**） | 0 | 3 ~ 8px |
| 无四边形（ML Kit） | `clamp(字高×0.08, 4, 10)` | `clamp(字高×0.08, 4, 6)` | **8 ~ 16px** |

- 字高 38px：下沿 3px → **8px**；字高 108px：6.5px → **14.6px**（用户截图那种单行气泡就在这个区间）。
- **额外余量只加下沿**：用户 09-30 投诉过「盖板框的**宽度**超出文字许多」，
  整体放大会把那个问题带回来；左右上只涨 1~2px。
- 斜排（≥3°，世界坐标的「下沿」≠ 文字的「下沿」）只吃均匀那一档，避免把四边形拉歪 ——
  这一条写进了代码注释与 `HumanTODO`。

#### 改动位置

| 文件 | 改动 |
| --- | --- |
| `SeamBandGeometry.kt` | 新增 ML Kit 档：`mlKitCoverPadPx` / `mlKitCoverPadBottomExtraPx` / `coverPadPxFor` / `coverPadBottomExtraPx` + 5 个常量（通用档 KDoc 标注「只给有四边形路径」） |
| `WebtoonImageTranslator.kt` | `resolveFinalBubbles` 按 `bubble.polygon != null` 选档；下沿额外值喂给 `region_polygon` 与 `cover_box` **同一份**参数（两处口径必须一致，否则实底填充会被轮廓裁掉一圈）；删掉已失效的三份重复常量 |
| `BrowserSceneBuilder.kt` | `expandPercentBoxByPx` 从私有方法提为公开纯函数并新增 `bottomPadPx`（默认等于 `padPx`）—— 「只加下沿」是用户可见行为的分界线，必须能直接单测 |

#### 验证（自动化）

| 证据 | 结果 |
| --- | --- |
| `SeamBandGeometryTest` | **13 项**（新增 3 项）：无四边形才吃新档、Paddle 路径逐值不变、ML Kit 档单调且封顶、下沿额外量恒 >0 且 ≤6px |
| `BrowserSceneBuilderTest` | **25 项**（新增 4 项）：下沿单独变大、默认对称口径不变、**横向一个像素都不多**、退化输入原样返回 |
| `./gradlew.bat :app:testDebugUnitTest --rerun` | **129 tests / 0 failures**（10 个测试类） |
| `./gradlew.bat :app:assembleDebug` | **BUILD SUCCESSFUL**，`app-debug.apk` @ `2026-10-01 00:56:08`（280 MB，含 PaddleOCR 模型） |

#### 本轮未覆盖

- **未上真机/模拟器**：观感（够不够干净 / 会不会盖过头）只能由用户判断，已写入 `HumanTODO.md`。
- 斜排 ML Kit 气泡（≥3°）没有下沿余量，若那里也有残留需要另做（不是简单加像素能解决的）。

### 第八轮：横排韩文被排成竖排（2026-09-30 收尾）

用户反馈：**「竖排的识别有问题。这里被识别成了竖排了。」**
截图：横排三行韩文 → 译文成了「捕, 追术教导技将它NPC唯一的那」。
用户补充关键限定：**「这个出现在 paddle 识别，ML Kit 没有」**。

#### 走错的一步（已撤回，记录教训）

第一版修法是**按源语言关掉竖排判定**（韩文→不信几何）。用户当场否掉：

> 「这样不好吧。韩文里面也可能会出现竖排文字」

**用户是对的。** 而且有反面证据：渲染层 `mt-overlay-renderer.js:600` **早就有**
「原文含韩文→不竖排」的判断，它并没有拦住这个 bug —— 说明按语言砍既无效又危险。
正确做法是**纯几何、与语言无关**的排布判据。该方向已全部撤回（含
`languageIsHorizontalOnly`，以及透传到 `route()` / `buildBubblesFromAssignment` 的 `sourceLanguage`）。

#### 根因：一个过松的几何判据被三处共用

`height >= width * 1.15f` 被用来判断「块是不是竖排」，出现在：

| 位置 | 后果 |
|---|---|
| `PaddleOcrBlockMerger.mergeGroupToBlock` | **主犯**：按 `centerX` 降序 + `joinToString("")` 拼原文 → **翻译前原文就乱了** |
| `BubbleFirstRegionPlanner.isVerticalTextBlock` | 下游再乱一次；且含 `text.length <= 2` 这条**语言无关**的误判 |
| `PaddleQuadGeometry.isConfidentVerticalCrop` | 决定要不要把 crop 转 ±90° 识别，判错则整段错乱 |

Paddle 倾向把整段合成**少数大块**，而 `hasTallBlockMajority`（`count*2 >= size`）
在只有 1 个块时**恒真** —— 这就是「Paddle 有、ML Kit 没有」的来源。

#### 改法：看**块的排布关系**，不看单个块的胖瘦

竖排的块是「**X 方向并排、Y 方向重叠**」→ 两块合起来**竖长**；
横排多行是「**Y 方向堆叠、X 方向重叠**」→ 合起来**偏宽**。

```kotlin
// 一对块是否构成并排的列
xOverlap < minW * 0.25f && (并集高 >= 并集宽 * 1.15f)
```

实测（临时埋点 `MT_MERGE_TRACE`，已移除）：

| 情形 | 并集 | 判断 |
|---|---|---|
| 横排一行碎片 | 200×60（0.30） | 横排 ✅ 未被拆散 |
| 横排第 1、2 行 | 500×160（0.32） | 横排 ✅ |
| 真竖排两列 | 90×200（2.22） | 竖排 ✅ 仍按右→左合并 |

**只看「有没有横向间隔」是错的**：真竖排相邻两列可能只隔 10px，横排同行碎片也可能隔 20px
—— 实测按间隔判会把一行拆成 4 块。必须叠加「合起来竖长」。

顺带修掉一个**原有 bug**：竖排分支要求 `overlapX >= minW * 0.55f`（水平重叠 ≥55%），
这与「并排的列」自相矛盾（并排按定义没有水平重叠）→ **真竖排的两列永远合不起来**。
改为「纵向重叠 + 水平相邻」。

#### 诊断日志不能打在 planner 里

`BubbleFirstRegionPlanner` 是被 JVM 单测**直接调用**的纯 Kotlin 类；加 `android.util.Log.d`
后 7 个单测一起抛 `Method d in android.util.Log not mocked`（实测踩到）。
改为把判定原因作为**数据**带出（`Bubble.layoutReason`），由 `WebtoonImageTranslator` 记录：

```
vertical_layout reason=columns box=11x13(%) text=…
```

`reason ∈ {columns, narrow_block, block_aspect}`，空 = 横排；**只在确实判竖排时打**。

#### 测试

`PaddleOcrBlockMergerTest` 新增 3 条，其中
`threeHorizontalLinesKeepRowMajorReadingOrder` 是**本 bug 的直接回归**；
`verticalColumnBlocksStillMergeRightToLeft` 是「不许为修横排牺牲真竖排」的守卫。
这两条**在改到一半时真实失败过**（`expected:1 but was:4` / `but was:2`），证明确实卡住了链路。

`BubbleFirstRegionPlannerTest` 新增 5 条，含
`legacyHeightMajorityHeuristicWouldMisjudgeShortWideRegion` —— 把**旧判据的错误行为**
钉在测试里防回流。

`PaddleQuadGeometryTest.verticalCropDetection` 更新为新契约（阈值 1.4 → 1.8），
并显式断言「1.41 倍这种旧阈值会误判的形态现在必须被拒绝」。

#### 诚实记录：planner 对「三行横排」其实算的是横排

用 `git show HEAD` 取回原始判据复算后发现：用户那个「三行横排 + 宽扁区域」，
**旧 planner 判据算出来是横排** —— 所以那次错乱的**主因是 merger**（原文按列序打乱），
不是 planner。planner 的旧判据确实会翻车，但翻在**矮而窄**区域上（`1*2>=1` 恒真）。
两条路径都改了、各自有测试守住；这个区分已写进对照测试，避免后人误判。

#### 验证

- app 134 / core-translate 90 / core-store 93 = **317 项单测全绿**（`--rerun-tasks` 强制重跑）；
- 无头扫描脚本 34/34；
- 新包已装：`lastUpdateTime=2026-09-30 17:05:23 UTC`（**只装不跑自动化**）。

## 24.用户四点：seam 单覆盖框 / 字号按框收缩 / 粉字清理图 / ML Kit 几何（含详细计划）（2026-09-29）

- 背景（用户四点）：
  1. seam 的覆盖框需要只有一个；
  2. 字号要仿照原文，但文字太多时可以适量缩小以适应 OCR 框；
  3. 粉字后面还是没有清理图（怀疑「各模式缓存互通」）；
  4. 倾斜文本仍未完全覆盖，角度和宽度都不对，字号和位置也不对 —— **要求给详细计划**。
- 本轮已做：
  1. **#4 详细计划**：写入 `docs/MLKIT_OVERLAY_PLAN.md`（现状实测数据表 + 六条问题根因
     A~F + 四步执行计划 + 验收方式 + 风险取舍）。核心结论：PaddleOCR 走「检测→四边形」正路，
     ML Kit 只有轴对齐块框，现在等于「拿块框当四边形用」再打补丁；应先按几何来源分两条分支。
  2. **#4 的核心修复（角度/宽度）**：`TextTiltEstimator` 增加 `estimateRectFromLuma/FromBitmap`，
     返回**最小面积外接矩形的 4 个顶点**。之前只给角度、让调用方旋转 ML Kit 的**轴对齐框** ——
     斜排文字的 AABB 宽 = 字宽·cosθ + 字高·sinθ，转出来必然又宽又偏，这正是「宽度不对」。
     实测：斜排实底填充块 `315.69×314.23` → **`105.24×72.45`**；`regionClip` 变成真正贴合的外接矩形。
     新增 3 条单测（顶点比 AABB 紧、顶点不越界、顶点长边角与 angleDeg 一致）。
  3. **#3 缓存假设已排除**：`CleanedImageProcessor.cacheKey` 本来就区分模式
     （`if (includeSolid) "$pageHash|include_solid" else pageHash`），开/关不会互相复用。
     实测粉字遮罩**确实挂上了清理图 URL 且映射公式正确**
     （`bgImg: url("https://mtlocal.overlay/c1581…jpg")`、`cleanedX=266.3%`、`cleanedPosX=15.1%`）——
     所以要查的是「这张图有没有真的加载/那块有没有真被擦掉/遮罩带是不是太窄」，
     计划里列了 3 条待查项与诊断页方案（`.verify/web/cleanedcheck.html`）。
  4. **#1 / #2 未做**（计划里排在第 3、4 步）：seam 覆盖框改用共享文字框、贴片退化为框内背景；
     字号拟合放宽上限到框高、去掉跨图气泡的 `fixed_font_percent` 短路。
- 验证：Node 验收 123/123；`:app :core-translate :core-overlay` 测试全绿；
  设备实测（ML Kit）斜排 `regionClip` 为外接矩形、填充块缩小到 1/3、`fillW ≤ 120.7%`。

## 23.用户六点反馈：覆盖层过大 / 点击切不回译文 / seam 两个译文 / 覆盖不全 / 粉字无遮罩 / 单页测试站（2026-09-29）

- 背景（用户六点，其中「覆盖层太大」用户补充：**只在 ML Kit 做 OCR 时出现**）。
- 逐条定位与修复：
  1. **覆盖层太大（ML Kit 专属）** —— 两个原因叠加：
     - ML Kit 返回的是**块级、偏松**的文字框（含行距/内边距），PaddleOCR 返回紧贴字形的四边形；
     - 实底填充用的是气泡**外框**，再叠上偏松的文字框 → `--mt-fill-width` 实测到 **351% / 505%**，
       填充宽是文字框的 1.85~5 倍、占整幅图 80% 宽，糊掉大片画面。
     修法两处：
     - 新增 `TextInkBounds`（复用 OTSU + 「少数派=墨迹」逻辑）：**没有四边形时**（= ML Kit）
       把内容框收紧到墨迹实际范围（面积需 < 原框 92% 才替换，避免为几像素抖动改布局）。
       实测粉色旁白框 `39.97×4.13` → `37.55×3.21`；
     - 新增 `BrowserSceneBuilder.clampFillBox`：填充相对文字框**每边最多外扩 20%**。
       实测同一页 `fillW` 从 `185% / 351% / 505%` 全部收敛到 **≤140%**。
  2. **点两次切不回译文** —— **是我上一轮改坏的**：为了让「显示原文」彻底生效，我把
     `.mt-cover-clip/.mt-fill-flat/.mt-text-layer` 设成 `display:none`；而点击监听器就挂在
     **文字节点自身**上，`display:none` 让节点再也收不到第二次点击 → 单向卡死。
     我上一轮的验收用 `dispatchEvent` 直接派发，绕过了命中测试，所以没发现。
     改成 `opacity:0`（看不见但保留命中区域），并在真实 WebView 里用
     `document.elementFromPoint` 断言文字节点仍可被点中。
  3. **seam 页有两个译文** —— 覆盖层根 `.mt-overlay-root` 是 `overflow:visible`，
     跨页气泡那一半的文字框会伸到图片外**仍然可见**：A 图显示整句、B 图也显示整句 → 看起来两份。
     改为 `overflow:hidden`，把覆盖层夹在图片元素范围内（每一半只显示自己那部分，合起来恰好一句）。
  4. **倾斜文本没完全覆盖 / 5. 粉字后面没有覆盖层** —— 遮罩按检测框 1:1 裁，字形边缘
     （抗锯齿、描边、框偏紧）会露出一点。给 `resolveCoverQuad` 传 `padding: 0.6`（外扩 3%），
     再叠加第 1 条的墨迹收紧，遮罩既不会过大也能盖住笔画边缘。
  6. **单页测试站** —— `.verify/web/index.html` 改成**单页**：所有测试图（syn1 / seamBubble A+B /
     seam A+B+Full / hard1+2 / align / page1-3 / big1 / 清理图对照）按用例顺序排在一页，
     每张上面一行「该看什么」，不再有跳转卡片。
- 验证：
  - Node 验收 → **ALL_OK 123/123**（新增「show-source 不得用 display:none，否则点击回不去」断言）；
  - `BrowserSceneBuilderTest` 新增 4 例填充限幅用例；`:app :core-translate :core-overlay` 测试
    与 `:app:assembleDebug` → BUILD SUCCESSFUL；
  - **真实 WebView 自检** `rendercheck.html` → **pass=34 fail=0**，含
    `text layer is still hit-testable while showing source :: mt-bubble-content`（真命中测试）
    与 `click again restores the translation`；
  - 设备实测（ML Kit）：`fillW` 收敛到 ≤140%；粉色旁白框收紧为 `37.55×3.21`。
- 待确认：第 3/4/5 条的**观感**需要你在测试站上再看一眼（几何与规则已按上面对齐）。

## 22.「怎么翻译不了了」：系统代理把 loopback 图片下载打挂（2026-09-29）

- 背景（用户反馈）：「怎么翻译不了了」。
- 定位（logcat）：
  ```
  EmbeddedBrowser: download_http code=502 url=localhost:8901/big1.png
  EmbeddedBrowser: image_fail url=localhost:8901/big1.png   ← 反复重试，永远翻不出来
  ```
  设备系统代理是 `10.0.2.2:7890`（宿主机代理）。
  **WebView 对 loopback 自带 bypass，所以页面能正常打开；但 OkHttp 默认走系统代理，
  代理连不到设备上的 localhost → 502 → image_fail**。表现就是「页面好好的，点翻译什么都不发生」。
  上一轮验收结束时我把代理还原成 `10.0.2.2:7890`，于是复现了这个问题。
- 修复（不是靠改设备设置，而是修 App 本身）：`EmbeddedBrowserScreen.BrowserImageDownloader`
  给 OkHttp 装上 `LoopbackBypassProxySelector` —— **本机地址（localhost / 127.0.0.0/8 / ::1 /
  10.0.2.2 / 10.0.2.15）直接 `Proxy.NO_PROXY`，其余主机照常交给系统默认代理**。
  这与 Chrome 的行为一致（Chromium 隐式 bypass localhost），也是 WebView 能开、
  OkHttp 开不了的根本差异。
- 实测：**代理保持 `10.0.2.2:7890` 不动**，重装后翻译 `big.html` →
  `erase_mode inpaint_clean=false policy=FAST_ONLY` → `scene_ok bubbles=7 rebuilt=true host=document done=1`，
  日志里不再有 `download_http code=502` / `image_fail`。
- 影响面：真机上的漫画站点不是 loopback，照常走系统代理，无行为变化。
- 副作用（正面）：以后本地测试页不再需要 `adb shell settings put global http_proxy :0`，
  也不用担心验证完忘了还原。

## 21.ML Kit 倾角兜底 + 「显示原文」没恢复 + 接缝两半倾角/字号一致（2026-09-29）

- 背景（用户三点）：
  1. 「ML Kit 下也尽量倾斜的 PCA 兜底」——做；
  2. 接缝还是有重影，「点击之后还有字体，没有恢复原文」；
  3. `dump.html` 里倾斜和竖排的覆盖背景图还在，点击不恢复。
- 修复：
  1. **ML Kit 倾角兜底**（新增 `core-translate/TextTiltEstimator.kt`）：取内容框内墨迹点云，
     求**凸包的最小面积外接矩形**（旋转卡壳），长边方向即文字方向。
     - 一开始按用户建议写的 **PCA（协方差主轴）**，但多行文字会被「行间距的竖直堆叠」拽偏：
       实测 3 行 20° 的文字块 PCA 给 25.7°（差 5.7°）。改成 minAreaRect 后同样数据给 20°。
     - 三道闸：墨迹像素数 ≥ 60、外接矩形长短边比 ≥ 2.0、倾角落在 `[3°, 45°]`；
       另外竖排直接跳过（主轴≈90°，不是横排倾角）。
     - 接线：`buildScene` 里 `OCR 四边形 ?: 墨迹估计四边形`，角度在**像素空间**算、
       再换成百分比顶点（渲染层的百分比空间是各向异性的，角度不能直接搬）。
     - 实测（模拟器，ML Kit）：`倾斜的文本` 气泡 → `rotate(13.04deg)` + `tilted:true`
       （同一气泡 PaddleOCR 的真实四边形给 11.30°，两者差 1.7°）。
  2. **点击「显示原文」没恢复**（`mt-overlay-renderer.js` CSS）：`mt-show-source` 只藏了 `.mt-bubble`
     和它的 `::before`，而**斜排实底的填充块 `.mt-fill-flat` 是裁剪层里的独立 div**，不继承 `.mt-bubble`
     的规则 → 点一下译文没了、底色还在，原文被糊住。
     改成按层类型整块隐藏：`.mt-cover-clip` / `.mt-fill-flat` / `.mt-fill-tilted` / `.mt-text-layer`
     统一 `display:none!important`。
  3. **接缝两半不一致**：
     - 框：上一轮已修（携带百分比框）；
     - 字号：上一轮已修（`fixed_font_percent` 共用）；
     - **倾角**：本轮补上 —— `CrossBubblePart` 增加 `sourcePolygon`，下一张图直接复用上一张图那一半
       的四边形（只把 y 减 100，两图紧邻），否则两半各自估计会得到不同角度（实测 -4.07° vs 0.00°）。
- 验证：
  - Node 验收 `mt-overlay-acceptance.test.js` → **ALL_OK 122/122**（新增「show-source 必须藏掉
    cover-clip / fill-flat / text-layer」等断言）；
  - 新增 `core-translate/TextTiltEstimatorTest`（13 例：正/负/小角度、多行、深底白字、横平/竖直/各向同性/墨点过少
    一律拒绝、旋转顶点几何），`core-overlay` 新增桶值域回归锁；全部 BUILD SUCCESSFUL；
  - **WebView 内自检**（`rendercheck.html`）→ **RC SUMMARY pass=33 fail=0**，其中
    `show-source hides the flat fill :: none`、`hides the cover clip :: none`、`hides the text layer :: none`、
    再点一下能恢复译文，全部通过；
  - 模拟器实测 ML Kit 斜排生效（见上）；接缝两半 `rotate` 与 `font` 一致（`0.00deg` / `47.6px`）。

## 20.彩色字被压成黑色：墨色量化桶数组开小了（2026-09-29）

- 背景（用户反馈）：「粉红色的字没有变红，我想要尽可能和原文相似」。
- 根因（`core-overlay/BubbleColorExtractor.sampleInkColor`）：
  ```kotlin
  val bucketCount = 64 * 64 * 64                       // 262144
  val buckets = IntArray(bucketCount.coerceAtMost(MAX_INK_SAMPLES * 2))  // ← 只有 16384
  ...
  if (bucket < buckets.size) { buckets[bucket]++; total++ }              // ← 静默丢弃
  ```
  桶下标 `(qr shl 12) or (qg shl 6) or qb` 值域是 `0..262143`，但数组只开了 16384 格，
  配合越界守卫等于**把所有红通道 ≥ 16 的像素全部丢掉** —— 只有接近纯黑（r<16）的墨色能被统计。
  于是彩色文字永远凑不够 `MIN_INK_SAMPLES`，一律退化到 `DARK_TEXT = #181818`，
  用户看到的就是「粉字/蓝字全变成黑的」。
- 修复：
  1. 桶数组改开满 `INK_BUCKET_COUNT = 64³`（提到文件级 `internal const`，便于单测引用）；
  2. 量化下标抽成 `inkBucketIndex(r,g,b)`（内部 `coerceIn(0,63)` 保证值域），去掉静默越界丢弃；
  3. 新增 `sampled_colors` 日志：`b0=#文字色/#底色 …`，以后配色问题直接看这一行。
- 回归锁（`BubbleColorRulesTest` 新增 2 例）：
  - `everyRgbMapsInsideTheInkBucketArray`：全色域采样点都必须落在桶数组内（钉死这类静默截断）；
  - `saturatedColorsGetTheirOwnBuckets`：粉字 `#e0447c`、深蓝字 `#143c6e` 的桶下标必须不同于近黑桶，
    且粉字桶下标必须 > 16384（正是旧数组放不下的区间）。
- 实测验证（模拟器 `dump.html` = 真实 20° 斜排 + 粉色旁白 + 竖排 + 实底的合成页）：
  | 气泡 | 原图颜色 | 修复前 | 修复后 |
  |---|---|---|---|
  | b4 粉红旁白 | `#e0447c` | `#181818` | **`#E2467E`** |
  | b2 斜排深蓝 | `#143c6e` | `#181818` | **`#163E6E`** |
  | b3 竖排 | `#1a1a2e` | `#181818` | **`#1A1A2E`** |
  | b0/b1 黑字 | 黑 | `#020202` | `#020202`（未回归） |
  DOM 侧确认（MTDUMP 回读）：`b4:text color=#e2467e`、`b2:text color=#163e6e`。
- 顺带说明「更像原文」的其余维度现状：底色取文字框边框区域中值、描边按文字亮度取反的黑/白
  （彩色字可读性由描边保证）、字号按原文字高拟合 —— 这几项此前已对齐参考项目，本轮只修了墨色这一处。

## 19.用户四点反馈修复：斜排随清理图开关 / 按钮点不动 / 接缝重影 / 测试站（2026-09-29）

- 背景（用户四点）：
  1. 关闭清理图模式时，倾斜文本的处理也要生效（怀疑没给它生效）；
  2. 设置图标点不动，软件内各种按钮都点不动；
  3. seam 图没处理好，有重影，「分开的和一起的会叠在一起」；
  4. 把测试图连成一个网站，方便自己看。
- 结论与修复：
  1. **斜排（#1）—— 根因不是清理图开关，是 OCR 引擎**。实测（`dump.html` 的 MTDUMP 真 DOM 回读）：
     - **PaddleOCR**：斜排气泡 `clip: polygon(4.86% 0%, 100% 66.63%, 95.14% 100%, 0% 33.27%)`、
       `rotate(11.30deg)`、`tilted:"true"`、`hasFlat:true`；
     - **ML Kit**：所有气泡 `rotate(0.00deg)` + 满矩形 clip（ML Kit Text Recognition 只给轴对齐矩形，
       **没有四边形**，所以 `polygon`/`rotation_deg` 全为 null）；
     - 把「精细擦字」开/关各跑一遍，MTDUMP **完全一致** → 倾斜处理与清理图开关无关。
     - 遗留：ML Kit 下**无法**拿到倾角。计划用「内容框内墨迹做 PCA 主轴估计」兜底（纯 Kotlin、
       可单测），本轮未做。
  2. **按钮点不动（#2）—— 环境态，不是 App bug**。复现到 `com.android.systemui` 的
     `MediaProjectionPermissionActivity` ANR，WindowManager 报
     `onPointerDownOutsideFocusLocked, drop event because ...MainActivity is occluded` —— 输入事件被整帧丢弃，
     表现就是「所有按钮都点不动」。冷启动 / 重启模拟器后实测：首页「交换语言」、底栏四个 tab、
     浏览器顶栏齿轮菜单、以及**翻译进行中**点齿轮，全部正常响应。恢复办法：重启设备 / 强制停掉
     卡住的系统对话框。
  3. **接缝重影（#3）—— 真 bug，已修**。根因两条：
     - **框不一致**：`CrossBubblePart.contentRect` 是**上一张图的像素坐标**，下一张图却拿它按
       **自己的宽高**折百分比；两图尺寸不同时 x/宽被缩放错，同一气泡在接缝两侧画成两个错位的框。
     - **字号不一致**：本图那一半走 DOM 自适应拟合，下一张图那一半走 Kotlin 算出的固定字号，
       两半字号不同 → 断行/位置都不齐。
     修法：`CrossBubblePart` 增加 `sourceBoxPercent`（上一张图**已经算好**的百分比框）+ `sourceHeightPx`，
     下一张图直接原样换算（y 下移一整张、高度不同按显示比例折）；`buildScene` 增加 `crossFlags`，
     跨图气泡本图那一半也写入 `fixed_font_percent`（与下一张图同一个 Kotlin 拟合值）。
     实测（`seamdump.html`）：修前两半 `x 33.49/39.67`、`w 18.77/22.23`；修后两半
     `x 47.16/47.16`、`w 69.86/69.86`、`h 18.59/18.59`、`font 55.4px/55.4px` —— 完全一致。
  4. **测试站（#4）—— 已做**。`.verify/web/index.html` 改成验证站首页（每个用例写了「该看什么」+
     图例 + 进入按钮），并新增：`scripts/serve-verify.mjs`（Node 静态服务，显式 `Connection: close`，
     替代会挂死的 `python -m http.server`）、`seamdump.html`（接缝专用几何回读）、`pages.html`
     （原三页漫画）。用法：`node scripts/serve-verify.mjs .verify/web 8899` + `adb reverse tcp:8899 tcp:8899`。
- 验证：
  - Node 验收 `mt-overlay-acceptance.test.js` → ALL_OK 116/116；
  - JVM `:app:testDebugUnitTest :core-translate:testDebugUnitTest :core-overlay:testDebugUnitTest :core-store:testDebugUnitTest` → BUILD SUCCESSFUL；
  - 模拟器：构建+安装成功；`scene_ok bubbles=1` ×2（跨页两图）；MTDUMP 两半几何/字号一致（见上）。
  - 注意：模拟器系统代理会让 App 下图 502（页面能开、点翻译没反应），测前
    `adb shell settings put global http_proxy :0`，测完还原。

## 18.WebView 译文 DOM 覆盖层对齐参考项目：数据契约 / 倾斜遮罩 / 晚绑定清理图 / 验收脚本（2026-09-29）

- 背景：参考项目 `C:\homework\translator` 扩展已经实现了一套高度成熟的「擦原文 → 画译文」渲染层（cover/text 双 layer、倾斜遮罩、清理图贴图、字号拟合、DP 断行、样式隔离）。内嵌浏览器链路虽然已有覆盖层，但数据契约不齐、斜排/晚绑定/验收脚本缺失。
- 目标：只改渲染相关代码，不重写 OCR / 翻译 / 阅读器适配层。
- 已做：
  1. **RenderScene 数据契约补全**：`BrowserSceneBuilder.SceneBubble` 增加 `polygon`、`rotation_deg`、`fill_box`、`region_polygon`、`cleaned_source_box`、`font_weight`，JSON 序列化与缺省/退化规则落地。
  2. **四边形透传**：`TextBlock` / `Bubble` 新增 `polygon`（TL/TR/BR/BL）和 `rotationDeg`；`PaddleOcrLocalTextDetector` 把检测四边形随块带出；`PaddleOcrBlockMerger` 单块保留、多合并丢弃；`BubbleFirstRegionPlanner` 与本地兜底分组转成百分比；`WebtoonImageTranslator.buildScene` 映射到原图坐标。
  3. **实底填充范围**：`fill_box` 生产者 = 气泡外框（与内容框取并集），`region_polygon` 裁剪，`mt-fill-flat` 在裁剪层（世界坐标）里画斜排实底，避免节点旋转把填充带歪。
  4. **复杂背景遮罩**：`cleaned_source_box` 支持；无清理图时保持透明、绝不画纯色补丁；`mt-bg-none` 只设 `--mt-adaptive-bg` 当 `solid` 时才写入。
  5. **清理图晚绑定**：`MtOverlay.applyCleanedImage(id, url)` / `applyCleanedImages(json)` / `pendingCleanedImageIds()`，幂等地把异步落地清理图直接绑到已存在的 DOM 上，不等场景重发。
  6. **Chromium 行内样式 2MB 上限**：`maskCssValue` 统一出口，dataURL ≤1.5MB 行内，>1.5MB 转 Blob URL 并 LRU 缓存，保证同一 dataURL 返回同一 URL。
  7. **字号拟合与遮罩同步**：提取纯函数 `resolveFontSizeRange`（原文字高可信时不设 52px 硬顶）；`expandForTextOverflow` 把 `min-width/min-height` 同步到 solid 遮罩链，实底填充同步撑满。
  8. **宿主样式隔离**：`.mt-overlay-layer` 显式声明 `font-size:16px`；`.mt-overlay-root/.mt-bubble/.mt-bubble-content` 显式声明 `font-size:inherit`，防止宿主元素选择器覆盖 inline 字号与探针测量。
  9. **稳定性**：场景签名 idempotence（相同内容不重建节点）、单气泡 try/catch 不坏整页、点击切换原文、幂等遮罩写入、`removeScenes` 正确清理。
  10. **凸多边形裁剪**：移植 `clipConvexPolygonToRect`（Sutherland–Hodgman），用于跨页/分片倾斜四边形按页矩形取交。
  11. **可执行验收**：新增 `app/src/test/js/dom-stub.js` + `mt-overlay-acceptance.test.js`，共 116 条断言覆盖 §0/§4/§5/§6/§7/§8/§9/§10/§11/§13 关键行为；Node 跑全过。
  12. **Kotlin 单测**：`BrowserSceneBuilderTest` 覆盖新契约字段；新增 `TextQuadGeometryTest`（像素→百分比、拼接图映射、退化处理）；`PaddleOcrBlockMergerTest` 覆盖单块/合并四边形透传；`gradlew :app:testDebugUnitTest :core-overlay:testDebugUnitTest :core-translate:testDebugUnitTest` 全过。
- §11 跨页分片（本轮第二轮，2026-09-29）：
  1. **分片遮罩契约**：`SceneBubble.coverSegments: List<CoverSegment>`（`page_id` / 子框 / 可选四边形 / `cleaned_source_box` / `in_band`），JSON 输出 `cover_segments`，缺省 null。
  2. **union 遮罩**：渲染层 `resolveCoverSegments` 按 `page_id` 把多段合并成**每页一块**遮罩（逐段各建节点会被后一段的背景映射顶掉，实测过遮罩残缺）；多段并集丢掉四边形退回外接框（宁可少斜，不可画歪）。
  3. **三级背景降级**：新增场景级 `page_cleaned_url`；分段跨出捕获带（`in_band=false`）且整页图就位时置 `data-cleaned-layers="2"`，CSS 多背景让带内复合清理图压住整页图；整页图缺位则退回单层复合图（绝不出现「有遮罩但背景是空的」）。`page_cleaned_url` 参与场景签名，落地后会触发重建。
  4. **视觉去重**：新增 `MtOverlay.suppressBubble(imageId, bubbleId)`，按气泡把遮罩+译文整组摘掉，不重发场景（重发就是肉眼可见的闪烁）；层 id 落到 `data-mt-layer`，分片遮罩 id 带 `:N` 后缀。
  5. **跨图 union 增量入口**：新增 `MtOverlay.updateBubbleCover(imageId, bubbleId, geometry)`，相邻分片翻译完回来时，把上一张图里某个**已经渲染过**的气泡遮罩换成跨图完整形状（完整四边形 / 跨出边界的框）。只重建这一个气泡的遮罩节点，**译文与字号完全不动**（重排文字会让读了一半的台词跳一下，比遮罩略斜更糟）；实底气泡的撑开链同步改指向新遮罩。这样不需要把场景下发延迟一格，也能修正「斜排跨图气泡在下半张丢掉倾角」。
- §11 结论（重要，避免误判成「没做」）：
  - **union 遮罩在本链路里本来就已达成**，只是走另一条路：识别时把上一张的底部条 / 下一张的顶部条**拼接**进当前图，跨边界的气泡在拼接图里是完整的，四边形随块带出；`TextQuadGeometry.stitchedPolygonToSource` 换算时允许 y 溢出（`coerceIn(-100,200)`），`resolveBubblePolygon(..., allowOverflow=true)` 也不收拢 —— 所以上一张图的遮罩**已经是完整形状的倾斜四边形**，只是被 root（图片元素）自然裁掉图外部分。这正是参考项目 union 遮罩想达到的效果。
  - 本轮新增的 `cover_segments`（按 `page_id` union）与 `updateBubbleCover`（相邻分片回来时增量补遮罩）是**同一件事的显式契约**：当拼接条带不可用（下一张图下载失败 / 站点按需加载 / 将来改成分片独立识别）时，靠它们仍能表达跨图完整形状，而不必把整套场景下发延迟一格。
- 剩余（后续继续）：
  1. §11 显式契约的**编排层接线**（可选增强）：`EmbeddedBrowserScreen` 记 `lastImageId` + `CrossBubblePart.sourceBubbleId` + 完整四边形，在下一张图翻译完后调用 `updateBubbleCover` 回补；以及把 `suppressBubble` 接到相邻分片重叠区的去重判定上（当前重复气泡已由 `SeamBubbleMerger` 的 `droppedNeighbor` 在 OCR 阶段拦住）。
  2. §2 浏览器取图 fallback（fetch/Referer/screenshot）和 OCR 输入长边 ≤1536 + JPEG 0.82 限制；当前由 PaddleOCR 内部 960 限制兜底，大图内存仍有优化空间。
  3. §5 清理图异步请求的去重/20s 超时/失败重试（当前本地流程同步生成）。
  4. §6 复杂背景 + 纯黑/纯白按原图重采的兜底逻辑。
  5. §12 canvas 合成路径与 DOM 覆盖层完全对齐。
- 验证（Node + JVM + 模拟器实机均已做；真机观感见 HumanTODO.md）：
  - Node：`node app/src/test/js/mt-overlay-acceptance.test.js` → ALL_OK 116/116。
  - JVM：`:app:testDebugUnitTest :core-overlay:testDebugUnitTest :core-translate:testDebugUnitTest :core-store:testDebugUnitTest` → BUILD SUCCESSFUL。
  - 模拟器（emulator-5554）：`adb install -r` 成功、启动无崩溃；WebView 内渲染自检 `.verify/web/rendercheck.html` → **RC SUMMARY pass=25 fail=0**（真 DOM 回读：斜排裁剪多边形、宿主 13px/#333 隔离、无清理图不画白块、横向裁切 `inset(...)`、幂等不重建、suppressBubble/updateBubbleCover）；端到端 `big.html` → `scene_ok bubbles=3`、`seambubble.html` → 跨页 `dropped_neighbor=1` + `incoming=1` → `scene_ok bubbles=1`；「原文」按钮 `session_stop reason=已恢复原文`。截图 `.verify/11_seam_translated_ver2.png`、`.verify/12_big_translated_ver2.png`。明细见 verification.md。
  - 坑：模拟器系统代理 `10.0.2.2:7890` 会让 OkHttp 下图 502（WebView 有 localhost bypass 所以页面能开），需先 `adb shell settings put global http_proxy :0`，验证后已还原。

## 17.内嵌浏览器四点反馈修复：地址栏原地编辑 / 「返回网页」按钮 / 精细擦字真差异 / 搜索引擎可换（2026-09-29）

- 背景（用户四点）：
  1. 跳到页面后点搜索框会立刻切回浏览器新标签页（底栏 tab 那个），正规浏览器应该是对 URL 原地编辑；
  2. 需要一个「马上回到浏览器界面（网页）」的返回按钮；
  3. 「清理图（精细擦字）」开不开好像一样，差距在哪里；
  4. 搜索引擎写死 Google，国内网络用不了。
- 已做：
  1. **地址栏原地编辑**（`app/EmbeddedBrowserScreen.kt`）：网页态顶栏地址框点按**不再跳新标签页**，改为就地变成输入框（`TextFieldValue` + `TextRange(0, len)` 全文选中，像 Chrome：直接打字即替换），回车 / IME Go 才导航；右侧「✕」或系统返回键取消编辑（`BackHandler` 优先处理编辑态），`onPageStarted` 自动退出编辑态。新标签页（收藏 / 历史）入口改到网页态设置菜单「新标签页（收藏 / 历史）」+ 返回手势。
  2. **「返回网页」按钮**：新标签页搜索行左侧在**有打开网页时**出现 ‹ 箭头（`content-desc=返回网页`），一键回网页态（`showBackToPage` / `onBackToPage`）。
  3. **「精细擦字」开关真的产生差异**（用户问的「差距在哪里」，旧实现确实没有差距）：以前关闭时逐气泡仍走 `OPENCV_INPAINT`，出来的背景和整页清理图几乎一样 —— 既没省时间也看不出区别。现在 `WebtoonImageTranslator.prepareVisuals` 按开关选擦字策略：
     - 开（默认）= `OPENCV_WHEN_AVAILABLE` + 整页 inpaint 清理图（`includeSolid=true`，**所有**气泡从清理图裁背景，纹理连续）；
     - 关 = `FAST_ONLY`（solid 气泡逐块取色贴片，**不跑 inpaint**，快但复杂背景会有色差；旁白仍用清理图贴片）。
     新增日志 `TranslationPerf: erase_mode: inpaint_clean=… policy=…`，`erase_apply` 补 `policy=` 便于核对。
  4. **搜索引擎可换**：新增 `core-store/BrowserSearchEngine`（必应 `cn.bing.com` / 百度 / Google，**默认必应**，国内可直连）+ `SettingsRepository` 独立 pref `browser_search_engine`（不进配置档案）；新标签页搜索框下方「搜索用」芯片行 + 网页态设置菜单里都能切，落盘立即生效。地址栏与搜索框共用 `core-store/BrowserUrlResolver`：完整地址原样开、裸域名 / IP / `localhost:端口` 补 `https://`、其余关键词走当前引擎（`URLEncoder` 编码）。
- 顺带：
  - **debug 构建放行本机明文**（新增 `app/src/debug/`）：内嵌浏览器开本地测试页（`.verify/web` + `python -m http.server` + `adb reverse tcp:8899 tcp:8899`）此前会被 Chromium 拒成 `net::ERR_CLEARTEXT_NOT_PERMITTED`（走 `10.0.2.2` 还会被系统 HTTP 代理转给宿主代理，连不通）；现在 debug 允许 `localhost / 127.0.0.1 / 10.0.2.2` 走 HTTP，release 不受影响。
  - **修掉历史遗留红测试**：`BubbleFontRulesTest` 仍按参考项目的 0.96 安全系数断言，而实现早在 2026-09-28「字号感觉小了」后上调到 0.98 → 2 条用例失败；已把用例与 `BubbleImageRenderer` 的 KDoc 对齐到 **0.98**（**未改渲染值**，只改测试与注释）。
- 验证（模拟器 emulator-5554，Pixel 8 AVD，`adb` 驱动；本地测试页 `big.html`，7 气泡）：
  - **地址栏**：网页态点地址框 → a11y 树出现 `EditText text="http://localhost:8899/big.html"`，网页与底部「原文 / 翻译」仍在（**没有**跳新标签页）✓；编辑态输入 `ridi` 回车 → `history_record url=baidu.com/s?wd=ridi`（提交走当前引擎）✓；点「✕」→ 回到只读地址显示、仍在网页 ✓。
  - **返回网页**：新标签页有网页时出现 `content-desc=返回网页`（bounds `[82,188][140,246]`），点按回到网页态（顶栏地址 `localhost:8899/big.html` + 网页导航底栏 + 「翻译」）✓。
  - **精细擦字**（同一页同一轮，只切开关）：
    - 开：`cleaned_image built=1600x2400 include_solid=true`(7366ms) → `erase_mode inpaint_clean=true policy=OPENCV_WHEN_AVAILABLE` → `erase_apply policy=OPENCV_WHEN_AVAILABLE fast=0 edge=0 opencv=0 patches=7 cleaned=true cleaned_patched=7 erase_dark_replace_ratio=0.000` → `image_ok bubbles=7 png=511585B`。
    - 关：`cleaned_image built=1600x2400 include_solid=false`(5224ms) → `erase_mode inpaint_clean=false policy=FAST_ONLY` → `erase_apply policy=FAST_ONLY fast=3 edge=0 opencv=0 patches=7 cleaned=true cleaned_patched=4 erase_dark_replace_ratio=0.174` → `image_ok bubbles=7 png=461895B`（**策略 / 成图字节数 / 耗时都不同**）。
  - **搜索引擎**：点「百度」芯片 → `search_engine_set id=baidu`；关键词 `ridi` → `baidu.com/s?wd=ridi`，历史里显示 `ridi - 百度` ✓；菜单里切回必应 → `search_engine_set id=bing` ✓；**重启 App 后仍保持百度**（芯片选中态布局与重启前一致）✓。
  - **单测**：`gradlew :app:testDebugUnitTest :core-store:testDebugUnitTest :core-overlay:testDebugUnitTest :core-translate:testDebugUnitTest :core-capture:testDebugUnitTest` **全绿**（新增 `BrowserSearchEngineTest` 4 条、`BrowserUrlResolverTest` 5 条；`BubbleFontRulesTest` 12 条由红转绿）。
- 待办（需真机看观感）：见 `HumanTODO.md` 2026-09-29 内嵌浏览器四点反馈确认清单。

## 16.浏览器新标签页收尾：搜索行排版 / 收藏真功能 + favicon / 对齐收尾（2026-09-28）

- 背景：并行会话按设计稿 `730751285322573` 重写了浏览器 UI（新标签页 / 历史页），但中途停止，留下三处占位：搜索行固定 238dp + SpaceBetween 导致右侧空隙过大、收藏是 7 个硬编码站点、「添加 / 编辑」只弹「即将开放」。用户要求：①搜索框与跳转钮排版收紧；②收藏显示站点 favicon、失败才用字母兜底；收藏初始为空、由用户自己添加（「添加」要变真功能）；③把之前没做的补上。
- 已做：
  1. **搜索行排版**：搜索框改 `weight(1f)`、与 52dp 圆形跳转钮之间固定 `spacedBy(10.dp)`（原来固定 238dp + `SpaceBetween`，宽屏上会拉出一大段空白）；框内右侧新增「清空」×（有内容时出现）。
  2. **收藏持久化**：新增 `core-store/BrowserFavoriteRepository`（JSON 落盘 `mt_browser_favorites.json`，同 URL 覆盖名称并保留原添加时间，上限 24 = 4 列 × 6 行；名称留空用域名兜底）。**初始为空**，全部由用户添加。
  3. **favicon**：新增 `app/SiteFaviconLoader`（先 `origin/favicon.ico` 再 `/favicon.png`，限体积 256KB、解码到 ≤96px，内存 LRU，失败也缓存「无图标」避免反复请求）；收藏格优先显示站点图标，失败/没有才用域名首字母兜底。
  4. **「添加 / 编辑」变真功能**：`FavoriteEditDialog`（网址必填、名称可留空，留空自动用域名）；收藏区标题右侧「编辑 / 完成」，编辑态下每个格子右上角出现删除角标、点格子变成改名；空态提示「还没有收藏，点「+」把常看的漫画站加进来」；网页态设置菜单新增「收藏当前页」（名称自动填域名）。
  5. **对齐收尾（之前列过没做的两项）**：
     - 竖排字号：竖排不再用框高估字高，改按**列宽 ÷ 列数**（横排仍为 框高 ÷ 行数）。
     - 悬浮球（截屏）链路接入对齐：`BubbleRenderState.alignment` / `PatchTextSpec.alignment`，擦字贴片文字层与调整态 `StrokeTextView` 的 `gravity` 都按 左/居中/右 渲染（原来一律居中）。
- 验证（模拟器 emulator-5556，隔离目录 + `--no-build-cache` 构建后真跑）：
  - 新标签页空态：显示「还没有收藏，点「+」把常看的漫画站加进来」+「添加」格。
  - 添加 `https://page.kakao.com` → 落盘 `{"entries":[{"label":"page.kakao.com","url":"https://page.kakao.com",...}]}`；格子显示的是**站点 favicon**（a11y 节点是带 `content-desc=page.kakao.com` 的 Image，不是字母兜底）✓。
  - 「编辑」→ 出现「完成」+ 删除角标 → 删除后回到空态且落盘 `{"entries":[]}` ✓。
  - 顶部布局：搜索框占满左侧、跳转钮紧贴其右（截图 `.verify/08_newtab_empty_favorites.png`）。
  - `gradlew test` 全模块通过（新增 `BrowserFavoriteRepositoryTest` 10 项、`BubbleFontRulesTest` 增加竖排用例）。
- 待办（真机）：见 HumanTODO.md 2026-09-28 浏览器新标签页收尾清单。悬浮球链路对齐目前只有编译级验证（跑通需要录屏授权 + 真机漫画界面）。

## 15.清理图模式渲染对齐参考项目：去白框 / 字号同原文 / 配色同原图 / 改名（2026-09-28）

- 背景（用户五点）：
  1. 「清理图上面叠一层白色框框，去掉它」；
  2. 「清理图模式的渲染逻辑要按照 C:\homework\translator」；
  3. 「字体大小要和原文一样」；4.「字体颜色尽量和原来一样」；5.「背景尽量和原来一样」；
  6. 「模式改个名字，普通人恐怕不知道这是什么意思」。
- 参考项目口径（`extension/public/styles.css` + `content/modules/lifecycle-font-fit.js` + `rendering/bubble-colors.js` + `reader-state.js`）：
  - `.mt-bg-none`（无实底/旁白）：**`background: transparent`** + 清理图当背景 + `-webkit-text-stroke` 描边 —— **没有白色衬底**（我们之前画的半透明白圆角框就是用户说的「白色框框」）。
  - `.mt-bg-solid`：透明底 + `::before` 填采样到的气泡底色（本工程等价物 = 擦字补丁/清理图里的原画背景）。
  - 字号：`startSize = 原文字高（originalTextHeight）`，上限 `min(120, 框高×0.88, 原字高×1.08)`，二分找最大可放字号后 ×`BUBBLE_FONT_SAFETY_SCALE(0.96)`；拿不到原字高才退回 `框高×0.78`。原字高 = `框高 ÷ 原文行数`。
  - 配色：对比度 ≥4.5 **或彩色（色度 ≥40）** → 保留原墨色；否则按对比度取黑/白；另有白描边守卫（主导桶无彩近白时让位给彩色笔画桶）。
- 已做：
  1. **去掉白色衬底**：`BubbleImageRenderer.drawText` 删除旁白白色圆角底（连 `narrationBgPaint` 一并删），旁白/透明气泡改为**只加描边**；背景完全由擦字补丁（精细擦字=整页 inpaint 的原画背景）提供。
  2. **字号同原文**：新增 `resolveStartSize / maxFontSizePx / originalLineHeightPx / planFontSize`（纯逻辑、可单测），字号起点 = 原文单行字高 ×1.08、放不下才二分缩小、×0.96；`renderSlice` 用「内容框高 ÷ 原文行数」算原字高并传给渲染器；跨图续排的 `fitFontSize` 同样带上原字高。
  3. **配色同原图**：`BubbleColorExtractor` 补上「彩色（chroma ≥40）也保留原墨色」判据 + 白描边守卫（跳过低对比度桶、主导桶无彩近白时让位给彩色笔画桶），常量与参考项目同名同值。
  4. **模式改名**：浏览器设置里「inpaint 清理图」→ **「精细擦字」**，副标题改成「整页重画背景，更接近原画（较慢）」/「逐块贴背景，速度快（可能有色差）」；状态提示同步改为「精细擦字不可用/未命中/部分生效」。
  5. 新增字号诊断日志 `TranslationPerf: render_font: 字号/原文行高 …`，真机可直接核对「字号是否与原文一致」。
  6. **左/居中/右对齐区分**（用户追加要求）：
     - 新增 `core-translate/.../TextAlignment.kt`：对齐参考项目 `inferTextAlignmentFromBoxes` 的判据（chat/comment/ui 一律左对齐；「短行嵌在长行中间」中心线更稳 → 居中；左/右边缘更稳 → 左/右；兜底取分布最稳者，判不出来才居中）。
     - `Bubble` 增加 `alignment` 字段；`BubbleFirstRegionPlanner.buildBubbleFromBlocks` 与浏览器链路本地兜底分组在构建气泡时用逐行 OCR 框推断；渲染器按对齐设置 `Layout.Alignment`（ALIGN_NORMAL/CENTER/OPPOSITE）**并决定整块的水平位置**（贴左/居中/贴右），跨图续排 `CrossBubblePart.alignment` 一并传递，缝两侧对齐一致。
  7. **原文字高修正（实测发现）**：第一版把「内容框高」当原字高，但规划器把逐行文字用空格连成一句、文本里没有换行 → 3 行气泡的行数被当成 1，原字高估成 213px，译文只剩 80px。新增 `Bubble.sourceLineCount`（= 逐行 OCR 框个数），字高 = 内容框高 ÷ 行数；接缝配对取两半行数的较大者（被切开的是同一行，不能相加）。
- 验证：
  - `:core-overlay:testDebugUnitTest` **通过**（新增 `BubbleColorRulesTest` 5 项：高对比保留、彩色低对比仍保留、灰阶低对比回退黑白、色度计算）。
  - `:core-translate:testDebugUnitTest` **通过**（新增 `TextAlignmentTest` 10 项：左/右/居中三类排版、长行嵌短行判居中、chat 左对齐、退化框忽略、归一化、兜底取最稳边缘）。
  - `gradlew test` 全模块 **通过**；新增 `BubbleFontRulesTest` 11 项（原文字高换算、行数取框数与换行数较大者、起点跟原字高不跟框高、上限收紧、短译文同字号、长译文缩小、不破下限、无原字高回退等）。
  - **设备实测（模拟器 emulator-5556，本地测试页）**：
    - 三气泡（左/右/居中）测试页 → `render_font: 73/71L 71/69C 72/69R`：三种对齐全部正确识别并沿用；**译文 71~73px ≈ 原文字高 69~71px**（1:1 同字号）。
    - 旁白/透明气泡不再画白色衬底（改前是 85% 白圆角框 + 描边；改后只剩描边，背景由清理图提供）。
  - 排障记录：并行会话（浏览器新标签页改版）同时跑 Gradle，**共享 build 目录 / build-cache 竞争**，曾产出缺类的坏 APK（`ClassNotFoundException: com.manga.translator.app.TranslatorApplication`）。本轮验证改用**独立目录副本 + `--no-build-cache`** 隔离构建后才拿到可用包 —— 多会话协作时要注意这一点。

## 14.分片接缝「半截字/缺字/跨页断句」处理（对齐 C:\homework\translator）（2026-09-28）

- 背景（用户）：漫画跨页或页边处的文字被中缝/裁切线截断，出现半截字、缺字或跨页断句，导致 OCR 识别错误；要求仿照 `C:\homework\translator` 处理。
- 参考项目调研（`extension/src/background/modules/seam-handling.js` / `seam-grouping.js` / `canonical-seam-ocr.js` / `stitch-mapping.js` / `content/modules/recognition-seam.js`）：
  - 接缝**复合图**：取上片底部 band + 下片顶部 band 拼成一张图再 OCR（band = `clamp(width*0.15, 64, 96)`）；本工程原本就是「当前图上下各拼一条邻居条带」。
  - 候选过滤：只保留确实跨边界的框；**只贴边**的框作为「半块」配对候选。
  - **半截字配对**（`buildSeamCrossPairCandidate`）：水平重叠 ≥0.25、行高比 ≥0.5、垂直间隙 ≤ 自适应上限、合并高度 ≤ `max(48, min(band)×1.5)`、旋转差 ≤20°。
  - **句子连续性**（`seamPairTextCanContinue`）：上块以句末标点收尾且两块间有明显间隙 → 是两句话，不合并。
  - 渲染：合并结果带 `stitch_overflow` → `allowVerticalOverflow`，即跨边界台词由拥有方渲染本页部分、剩余部分交给邻页继续画。
- 已做：
  1. **新增 `app/.../SeamBubbleMerger.kt`**（纯 float 几何，不依赖 android.graphics，便于 JVM 单测）：整块跨边界归属 + 半截字配对（判据同上，含句子连续性）+ 「与 incomingCross 明显重叠则抑制」（避免同一句被上一张移交的副本和本图自己配出来的副本画两遍）+ 上边界配对的几何裁进本图（保证整句都画得出来）。
  2. 接入 `WebtoonImageTranslator.translateStitched`；`slice_classify` 日志新增 `paired_top / paired_bottom / dropped_neighbor / suppressed_incoming / edge_window / max_cross_h`。
  3. 接缝带宽由固定 300px 改为**按图宽**（`clamp(width*0.20, 144, 384)`），对齐参考项目 `calculateCanonicalSeamHeight` 的 width×ratio+clamp 思路；窄图不再被条带吃掉近半张。
  4. **修复致命顺序 bug（本次最关键）**：擦字贴片在构造 `crossOut` **之前**就被回收 → `cross_out_probe: i0:recycled` → 「跨图气泡剩余部分交给下一张图继续画」这条链路**从来没有真正跑通过**（历史日志里 `cross_out` 恒为 0）。已把回收挪到 crossOut 之后，并修正裁切高度 `coerceAtMost(bitmap.height - offsetY)`（原写法在圆整后可能越界，被 runCatching 吞成 null）。
  5. 修正 `maxCrossHeight` 取 `min(带宽)` 的问题：本工程拼接图只有「另一侧」有带宽（章节首尾甚至没有），min 会退化成 48px → 配对永远失败（实测 `max_cross_h=48`、`paired_*=0`）；改为取**可用带宽**。
- 验证：
  - `SeamBubbleMergerTest` **21 条纯单测**：整块跨下/上边界归属、上下半块配对（含几何并集与裁剪）、水平不重叠/行高比不足/合并过高/文本重复/句末标点+间隙 → 不配对、贴边未配对者的归属、邻居条带丢弃、incomingCross 抑制、edgeWindow/maxPairGap/maxCrossHeight 自适应、句末标点识别。
  - 端到端（模拟器 emulator-5556 + 本地分片测试页，`.verify/make_seam_pages.ps1`、`make_seam_bubble_pages.ps1`）：760×1600 整图按 y=800 切成两张上下紧贴的图（切线正好穿字）——
    - 第一张：`cross=1` → `cross_out_probe: i0:ok` → `crossOut=1`；
    - 第二张：`incoming=1`，且自己重复检测到的同一行被 `dropped_neighbor=1` 丢弃（不重复翻译/不重影）；
    - 切线穿过整个对话气泡的变体同样 `crossOut=1` → `incoming=1`。
  - `gradlew test`：**162 项全通过**（新增 21 项）；`:app:assembleDebug` + `installDebug` 成功。
- 已知边界：
  - 参考项目的 region 级合并（`region_id` 多行聚合、anonymous body groups）未实现 —— 本工程 `Bubble` 模型没有 region id；1:1 半块配对该覆盖的场景已覆盖。
  - 悬浮球（截屏）链路没有邻页上下文，仍是单张截图；**扫描件里被物理裁掉/中缝压没的字**任何方案都无法恢复（只能靠拼接把「还画在纸上的另一半」找回）。
  - 上一张图失败或走缓存命中时链路会断（本图配对可兜底整句翻译，但上一张那半边的原文不会被擦除）。
- 待办（真机）：见 HumanTODO.md 2026-09-28 分片接缝真机验证清单。

## 13.内嵌浏览器实测反馈修复（清理图擦字 / 原文·翻译切换）（2026-09-28）

- 背景（用户实测两条）：
  1. 「那个清理图渲染有时候会不生效」；
  2. 「点击原文后切换不会来译文了」。
- 复现与定位（模拟器真跑，非猜测）：
  - **问题 2 复现**：会话跑完一轮后仍在轮询（按钮是「停止」），点「原文」只摘掉了覆盖层，而会话内 `attempts` 已把每张图标记为「已完成」→ 即使 `renderedTokens` 被清空也永远不会重贴；按钮又还是「停止」，用户再点一次只是把会话停掉，表现就是「译文回不来」。日志佐证：`session_stop` 后 `scan pending=0 reshow=0`。
  - **问题 1 三个成因都成立**：
    a) 切换「清理图」开关时旧成图同样被 `attempts` 挡住，选项看起来没生效（那时提示只说「下次翻译生效」）；
    b) 清理图构建失败（大图内存/异常）时**静默**回退到逐气泡贴片，观感与关闭时几乎一样，用户看到的就是「没生效」；
    c) OCR 内容框紧贴字形，粗体/描边字的抗锯齿边与连笔落在框外 → 留残影；而整块矩形 inpaint 又会把旁白底下的画面抹糊（实测 `residual_max=0.26`）。
- 已做：
  1. **原文/翻译改成视图开关**：`原文` = 只摘掉覆盖层、**保留已渲染成图**（`renderedTokens` + 内存仓），并停掉连续翻译会话；再点`翻译`直接贴回（`scan pending=0 reshow=N`，不重跑 OCR/翻译，实测约 2s 回来）。状态行区分「已翻 N 张 / 已显示 N 张」。
  2. **切换清理图开关**：清空已渲染成图 + 停会话 + 明确提示「点「翻译」重新翻译」，不再静默无效。
  3. **清理图状态可见**：不可用/未命中/部分生效时状态行直接说明（`清理图不可用，已回退贴片` / `清理图未命中，已回退贴片` / `清理图部分生效 N/M`）。`ErasePatch` 增加 `fromCleanedImage` 以便精确统计。
  4. **mask 加固**：内容框按字号比例外扩（solid 10%/16%，旁白 5%）+ 膨胀半径随字号缩放（旧实现固定 8px 封顶，粗体大字擦不净）；外扩以上限保护（气泡外框留 4px），避免把气泡描边一起 inpaint 掉。
  5. **mask 改为「墨迹级」**：用内容框亮度直方图众数估计背景，只把偏离背景的笔画像素打进 mask（笔画占比 >55% 才退化成整块擦）。旁白压在画面上的纹理/渐变不再被整块 inpaint 抹糊。
  6. **新增擦字质量诊断**：`erase_quality residual_avg=… residual_max=… worst=bgType:WxH residue=N missing=N`（逐气泡比较原图内容框与贴片同区域的墨迹占比），走 `TranslationPerf` 输出，便于真机取证。
- 验证（模拟器 emulator-5556，端到端）：
  - 新增本地用例：`hard.html`（粗描边大字 + 渐变底 + 无底气旁白，760×1200）、`big.html`（1600×2400、6 气泡 + 旁白，真实韩漫尺寸级别），生成脚本在 `.verify/`。
  - 墨迹级 mask 效果：hard `residual_avg/max = 0.00/0.00`；big `0.03/0.19`（整块矩形版本为 `0.07/0.26`，明显更干净）。
  - **诊断反过来抓到一个自己引入的坑**：`Mat.put(row, col, data)` 会被解释成「从 col 一直铺到行尾」，宽度不等于整图宽时 mask 错位（residual 飙到 `1.37`、整页被擦花）→ 改用 `mask.submat(...).put(...)`。
  - 原文 → 翻译：`session_stop reason=已恢复原文，点「翻译」显示译文` → `session_start` → `scan pending=0 reshow=1` → 覆盖层回来且无 `image_ok`（确认未重跑 OCR）✓
  - 会话运行中切开关：`session_stop reason=已关闭清理图，点「翻译」重新翻译` + 覆盖层清空 + 按钮回「翻译」✓
  - `gradlew test` 141 项全通过；`:app:assembleDebug` + `installDebug` 成功。
- 待办（真机）：见 HumanTODO.md 2026-09-28 内嵌浏览器实测反馈修复清单。

## 12.内嵌浏览器第二轮：浏览历史 / 连续自动翻译 / inpaint 清理图（2026-09-28）

- 背景（用户 4 点反馈）：
  1. 「内嵌浏览器的入口改为底栏」——底栏 tab 上一轮已加，但**没有构建安装**，用户在设备上看不到（原话「是不是没有构建啊。我没看到」）；本轮补齐构建 + 安装 + 模拟器实测。
  2. 「保存浏览历史」。
  3. 「翻译需要自动往下翻译，像 C:\homework\translator 的预先翻译；不过我觉得可以改为已经加载的都可以预先翻译」→ 用户进一步明确：**手动点一次「翻译」后整页自动翻，直到点「停止」**。
  4. 「渲染可以好看一点吗，最好用 inpaint 清理图；如果降低了速度就做成选项」→ **默认开启**，浏览器设置里可关。
- 已做：
  - **浏览历史**：新增 `core-store/.../BrowserHistoryRepository.kt`（JSON 落盘 `mt_browser_history.json`；同 URL 去重置顶 + 访问次数累加，上限 300；合并/裁剪/序列化/标题回退为纯函数便于单测）。
    - 空状态新增「最近访问」（≤6 条）+「全部历史」入口；设置菜单新增「浏览历史（N）」全屏面板（点条目回访 / 右侧 × 删除单条 / 清空带确认弹窗）。
    - 进 tab 时地址栏预填上次网址；地址栏右侧加 × 一键清空（预填长网址否则要逐字删）。
    - `onPageFinished` 记录（同一次加载多次回调只记一次），标题为空时列表退回「域名+路径」。
  - **连续自动翻译**：单次批处理改为常驻会话 `runTranslationSession(...)`——点「翻译」后按页面顺序逐张翻，翻完不退出，每 1.2s 轮询扫描，lazy-load/滚动出来的新图自动补翻；按钮变「停止」（红底），点了即停（token 序号防止旧协程回写状态）；页面跳转自动终止旧会话。
    - 扫描上限 40→80（长章节一页上百张图，尾部以前永远翻不到）；同 src 换尺寸（占位图→真图）重新翻；无文字的图本轮不重试，下载失败最多重试 3 次（网络抖动可恢复）。
    - 截页链路（`pendingBitmap` 预取 / `prevBottomStrip` / `incomingCross`）在整轮会话内保持，跨图气泡衔接到后续批次仍成立。
  - **inpaint 清理图（选项，默认开）**：`CleanedImageProcessor.buildCleanedImage(..., includeSolid)` + `TieredEraseProcessor.erasePage(..., cleanedForAllBubbles)`——开启时 solid 气泡也走整页 inpaint 清理图裁切（日志 `cleaned_patched=N`），背景连续、无逐气泡贴片色差；关闭时回到逐气泡贴片（日志 `opencv=N`）。开关存 `SettingsRepository.isBrowserInpaintCleanEnabled()`（独立 pref，**不进 AppSettings/配置档案**，否则切换配置档案时会被 `saveSettings` 连带重置）；切换后清掉已贴译文，下次翻译按新设置重画。
  - **渲染美化**：`BubbleImageRenderer` 字号改**二分搜索**「放得下的最大字号」（旧实现从 0.72×高 乘 0.9 退，容易退过头显得字小）；去掉 `setEllipsize(END)`（长译文以前会显示成「…」，信息丢失）；旁白衬底留白/圆角/描边随字号缩放；断行改 `BREAK_STRATEGY_SIMPLE`；极端溢出按内容框裁剪（±2px 余量）而不是糊到相邻画格。
  - 顺带修：`WebtoonImageTranslator` 擦字贴片改为按 `ErasePatch.bubbleId` 取（原来按下标 `getOrNull(index)`，空文本/失败缺项时会错位贴错图）。
- 验证（模拟器 emulator-5556，端到端真跑非仅编译）：
  - 底栏 4 tab 实测可见（首页/**浏览器**/术语表/翻译历史）；设置菜单 inpaint 开关默认 `checked=true`，关→开可往返。
  - 本地测试页（3 张 760×1200 韩文对白+旁白图，`python -m http.server`，`adb` 驱动）：点「翻译」→ `scan pending=3 scanned=3` → 3×`image_ok` → 状态「已翻 3 张 · 监听新图中…」，DOM 中出现 3 个 `mtlocal.overlay` 覆盖图；点「停止」→「已停止」按钮复原；跳转页面 → `session_stop reason=页面已跳转`。
  - inpaint 开：`cleaned_image built ... include_solid=true` + `erase_apply cleaned_patched=3`；关：`cleaned_patched=0 / opencv=3`。同批小图耗时同量级（开 0.36~1.00s，关 0.45~0.49s）；大图/多气泡时整页 inpaint 省掉 N 次逐气泡 inpaint，倾向更省。
  - 浏览历史：文件落盘含 `title/visitCount`、空状态「最近访问」、面板列表、× 删除后文件同步、`visitCount` 递增、重装 APK 后历史仍在。
  - `gradlew test`：5 个模块 **141 项全通过**（新增 `BrowserHistoryRepositoryTest` 11 项）；`:app:assembleDebug` + `installDebug` 成功。
  - 排障确认的坑：模拟器/真机若配了系统 HTTP 代理，WebView 对 `localhost` 直连（Chromium 内置 bypass）、OkHttp 走代理 → 本地测试页「页面能开、图下载失败」；已给下载器补 `download_fail` / `download_http` 日志（保留必要诊断）。
- 待办（真机）：见 HumanTODO.md 2026-09-28 第二轮清单（长章节连续翻译稳定性/耗时、真实站点历史与登录态、inpaint 开关在大图上的速度差）。

## 11.内嵌浏览器 + 网页漫画原位翻译（含截页处理）（2026-09-28）

- 背景：用户要求加「内嵌翻译」——App 内置浏览器打开漫画网页，网页里的漫画图逐张走现有翻译管线，画好译文的成图直接贴回网页原位（对齐 C:\homework\translator 扩展效果）；不需要录屏授权、悬浮窗权限、前台服务。并明确两点：①跨页/中缝截断的文字（半截字、缺字、跨页断句导致 OCR 识别错误）要专门处理；②入口放底栏，不放首页卡片。
- 已做：
  - **句子翻译解析器抽出**：`PageTranslationResolver.kt`（新建）从 `TranslateOrchestrator` 抽出句子缓存查找（EXACT/COMPACT/FUZZY）+ 引擎分发（ML Kit 本地/百度/云端）+ 缓存回写 + 历史异步写入，悬浮球与浏览器两条链路共用（`TranslateOrchestrator` 仅搬移不改动，1220→929 行）。
  - **单图翻译管线**：`WebtoonImageTranslator.kt`（新建）——气泡区域优先检测（bubble-first，与悬浮球同策略）→ OCR → 翻译 → 擦字贴片 → `BubbleImageRenderer` 渲染同尺寸译文图；渲染风格对齐扩展 kakaopage 设计（solid 气泡擦字+裸字、旁白半透明衬底+描边字、SERIF 居中自适应字号）。
  - **截页（中缝截字）处理**：`translateImage(source, topStrip, bottomStrip, incomingCross)`——①相邻图条带（各 300px）拼到当前图上下再 OCR，跨图断点气泡在拼接图里完整；②气泡按 `outer.top` 归属分类（邻居条内的跳过、跨下边界归当前图）；③跨图气泡的译文/擦字贴片按真实坐标渲染本图部分，剩余部分打包 `CrossBubblePart`（贴片裁子块、坐标减 `bottomLimit`、`fitFontSize` 在完整内容框定字号）交给下一张图；④下一张图渲染时补画（内容框顶边可为负续排，两侧同字号同 `contentWidth` 保证断行一致）。
  - **内嵌浏览器**：`EmbeddedBrowserScreen.kt`（新建）——WebView + JS 扫描 `<img>`（≤40 张、过滤小图/已贴图）→ OkHttp 下载（带 WebView Cookie/Referer/UA）→ 限长 2400px 解码 → 翻译管线 → 内存仓 `BrowserOverlayImageStore` → `shouldInterceptRequest` 拦截 `mtlocal.overlay` → JS 注入绝对定位覆盖层（pointer-events:none）；串行处理，预取下一张图，传递条带与 `crossOut`；「原文」按钮 REMOVE_JS 恢复。缓存命中（同 src）直接复用 token 不重复翻译。
  - **底栏入口**：`MainActivity.MainTab` 增至 4 个（首页/**浏览器**/术语表/翻译历史），`MtUi.kt` 新增 `MtBrowserIcon`（地球）；`pageIndex` 直接驱动浏览器开关（删除独立 `browserOpen` 状态）；`HomeScreen` 删除临时「内嵌浏览器」卡片与 `onOpenBrowser` 参数。
- 验证（模拟器环境编译级，非真机）：
  - `:app:compileDebugKotlin` BUILD SUCCESSFUL（0 error；已清理全部新增 warning）。
  - `:app:testDebugUnitTest --rerun-tasks` BUILD SUCCESSFUL：4 个测试类 12 条用例全过（0 失败 0 错误），结果 XML mtime 19:34 已核对（防 build cache 假绿）。
  - emulator-5554 当时被用户占用（前台是游戏），未做安装/UI 验证。
- 待办（真机）：见 HumanTODO.md 2026-09-28 内嵌浏览器真机验证清单。

## 10.翻译 API 配置按引擎按需显示（2026-09-15）

- 背景：用户要求「翻译 API 配置只在需要的时候显示，也就是选择云端 API 的时候」。此前「翻译 API 配置」整块（配置档案下拉 + 新建/编辑/删除）在翻译设置页**无条件常驻**，选百度或 ML Kit 本地引擎时依旧占着屏幕且与本引擎无关。
- 已做（`app/MainActivity.kt` `SimpleConfigScreen`）：
  - 「翻译 API 配置」整块改用 `if (TranslateEngine.fromId(translateEngine) == TranslateEngine.CLOUD)` 包裹，仅「云端 API」引擎下渲染；百度 / ML Kit 引擎下整块（含标题、配置档案下拉、三个按钮）全部不显示。
  - 该块内新增一行说明「配置保存在本机，切换翻译引擎后不会丢失。」，避免用户误以为切走引擎即丢失配置。
  - 顶部引擎说明文案「云端 API」一句改为「联网调用大模型翻译（质量好，延迟 2~5s）；选此项时下方会出现「翻译 API 配置」。」，与新的按需显示行为一致。
  - 百度引擎下的「百度翻译配置」原有条件显示行为不变。
- 验证（模拟器 emulator-5554，非真机）：
  - `:app:compileDebugKotlin` 与 `:app:assembleDebug` 均构建成功；APK 安装成功。
  - uiautomator 节点树核对三种引擎：**云端** → 有「翻译 API 配置 / 配置档案 / 新建配置·编辑·删除」；**ML Kit 本地** → 该块全部消失，仅剩引擎选择；**百度翻译** → 该块全部消失，仅剩「百度翻译配置」两项输入框。
  - 切回云端后配置档案仍为原选中项（`deepseek-v4-flash-260425`），确认隐藏不影响持久化。
  - 截图：`verify_apiconfig_cloud.png` / `verify_apiconfig_mlkit.png` / `verify_apiconfig_baidu.png` / `verify_apiconfig_back_to_cloud.png`。
- 待办（真机）：见 HumanTODO.md 2026-09-15 翻译 API 配置按需显示真机确认。

## 9.多术语表管理（冲突可见 + 优先级可控 + 表间复制/合并）（2026-09-15）

- 背景：用户提出「多术语表管理」。核对发现多表基础能力（多集合 CRUD、多选生效、合并注入、JSON/CSV 导入导出）在 2026-08-23 已具备，缺的是"管理"层能力。
- 已做：
  - **生效优先级可调**：`GlossaryRepository.moveActiveCollection(name, delta)` + 列表页 ↑/↓ 按钮。此前优先级由存储顺序决定、界面不可控，冲突时"谁赢"对用户不可知。
  - **跨表冲突可见**：`findConflicts()` 检测同一原文在多张生效表中译文不一致的条目；列表页显示「N 处术语冲突」徽标，点击弹出冲突面板，逐条标注哪张表**生效**、哪些被**忽略**，并提示调整生效顺序即可换赢家。
  - **术语表级操作**：`duplicateCollection`（复制整表，副本不自动生效）、`mergeCollections`（A 并入 B，重复原文跳过保留目标表译文，合并后删除 A；**若 A 原本生效，则 B 顶替 A 的生效位次**）。
  - 新增 `listInfos()` / `totalEntryCount()` 概览快照；列表页改为「统计条 + 生效区（带序号）/未生效区」分组。
  - 列表页行内 ⋮ 菜单：重命名 / 复制为新术语表 / 合并到其他术语表… / 删除（左滑删除保留）。
  - 新增 `MAX_COLLECTIONS = 50` 上限（`createCollection` / `duplicateCollection` 均做校验）。
  - 纯逻辑抽出为可单测的伴生函数 `movedOrder` / `planMergedActiveOrder` / `collectConflicts`。
- 验证（模拟器 Pixel_8 API 36.1，非真机）：
  - `:core-store:test` **46 项全通过**（新增 `GlossaryManagementTest` 15 项）；`:app:assembleDebug` 构建成功。
  - 注入 3 张表（2 张生效、7 条术语、1 处冲突）实测：概览统计正确 → 冲突面板标注「生效 通用术语：艾伦 / 忽略 进击的巨人：艾连」→ 点 ↑ 把「进击的巨人」提到第 1 位后，存储 `active` 变为 `["进击的巨人","通用术语"]`、冲突赢家同步变为「艾连」→ ⋮ 菜单四项正常 → 合并「进击的巨人」进「通用术语」后源表删除、`Levi` 并入、`Eren` 去重跳过、生效位次继承、冲突徽标消失。
  - 截图：`verify_glossary_overview.png` / `verify_glossary_conflict.png` / `verify_glossary_menu.png` / `verify_glossary_merge_dialog.png` / `verify_glossary_merged.png`。
- 待办（真机）：见 HumanTODO.md 2026-09-15 多术语表管理真机验证。

## 8.接入百度翻译 API（免费 + 快）（2026-08-27）

- 背景：用户要求"免费又快，或便宜点"的翻译方案，已确认有百度账号。
- 已做：`BaiduTranslateClient`（整页多句一次请求 <1s、MD5 签名、按 2000 字节分批 + QPS=1 限流）；`TranslateEngine.BAIDU`；设置项 `baiduTranslateAppId/SecretKey`（加密存储）；编排分支（未配置/失败提示，不回退云端，成功入句子缓存）；翻译设置页配置输入 UI。模拟器已验证 UI 切换与配置框显示。
- 待办：真实 APP ID/密钥验证翻译链路与质量（见 HumanTODO.md 2026-08-27 百度翻译接入）。

## 6.PaddleOCR 合并规则收紧 + 速度模式 + 倾斜文字日志（2026-08-27）

- 背景：用户反馈「paddle 的合并规则太宽松」「paddle 的速度真的好慢」「倾斜文字的处理不够好」。
- 已做：
  - `PaddleOcrBlockMerger` 再次收紧：行间距 1.0→0.65 倍字高、段落中心距 1.2→0.85 倍字高、同行内联间距 0.9→0.65、倾斜碎片斜率范围收窄、增加全局段落中心距上限与高度一致性检查。
  - 新增 `OcrSpeedMode`（快速/均衡/质量）与首页选择器：`PaddleOcrLocalTextDetector` 按模式动态调整检测分辨率、级联置信度阈值、recovery 变体数量；快速模式降低分辨率并减少变体。
  - 倾斜文字：`PaddleQuadGeometry.checkQuadHealth` 检测退化四边形，`cropQuad` 对高长宽比倾斜框减小 padding 并提前拒绝退化框；`paddle_total_ms` 日志增加 `crop_fail` / `degenerate` / `speed_mode`。
  - ML Kit 翻译：新增「译文质量可疑」启发式检查（目标为中文时 CJK 表意文字占比过低），可疑时抛异常回退云端，避免把未翻译/翻译腔句子写入缓存。
- 待办：
  - 真机验证 PaddleOCR 合并是否不再把不同气泡/旁白误合并为一句。
  - 真机对比三种速度模式：快速模式 `paddle_total_ms` 是否显著下降、识别率是否可接受；质量模式对艺术字/彩色大字是否有改善。
  - 真机验证倾斜/竖排文字：logcat `paddle_quad_degenerate` / `paddle_crop_fail` 数量，确认倾斜文字识别结果是否改善。

## 7.ML Kit 翻译不可用/误判/回退云端 修复（2026-08-27）

- 已做（模拟器已验证 `translate_local ok=mlkit` 全链路成功）：
  - 符号/emoji 文本不再被质量检查误判为"未翻译"（`containsTranslatableScript` 前置过滤 + 逐句容错）。
  - 模型未就绪时翻译不再阻塞 6 分钟（`ensureModelReadyOrThrow` 3s 探测 + 后台下载 + 提示稍后重试）。
  - 选 ML Kit 引擎时本地失败不再回退云端，直接显示原文并 Toast 提示原因。
  - 服务启动强制清除残留译文层；锁定层任何手势（含双指/滑动）都释放锁定清除译文。
  - **译文层显示时点击悬浮球 = 恢复原文**（`hasActiveTranslationLayer` + `floating_tap_restore_original`），不再显示"翻译中"；无译文层时点击悬浮球照常翻译（模拟器已验证两者）。
- 待办（真机）：见 HumanTODO.md 2026-08-27 真机验证清单（下载完成后重试、纯 emoji 文本、滑动解锁、重启服务无残留译文层、译文层时点悬浮球恢复原文）。

## 4.特殊字体识别（PaddleOCR）✅ 已接入可选引擎（2026-08-24）

- 现状：ML Kit 对特殊字体/艺术字识别率不足，参考项目 C:\homework\translator 使用 PaddleOCR。
- 已做（2026-08-24）：
  - 评估 Paddle-Lite（JNI，仅 arm，9.23MB 预编译）vs ONNX Runtime（纯 Java API，含 x86_64 可模拟器验证），选用 ONNX Runtime，详见 docs/PADDLE_OCR_MOBILE_INTEGRATION.md。
  - 新增 `PaddleOcrLocalTextDetector` 接入现有 `LocalTextDetector` 接口：PP-OCRv5 mobile det+rec（zh/ja/ko 三语模型+字典内置 assets），参数与参考项目对齐（det thresh 0.3 / box 0.6 / unclip 1.2、rec 48x320、CTC 解码）。
  - 模型加载支持**打包进 APK**（2026-08-25）：`ensureModelsLoaded` 优先从 assets 加载模型，assets 缺失才回退在线下载（BOS tar 主源 + HF 直连回退，det/rec 各自独立判断可部分打包）；提供 `scripts\download-paddle-models.ps1` 一键把 det + zh/ja/ko rec 四个 ONNX 下到 `core-translate\src\main\assets\paddle_models\`，实现完全离线 OCR。失败自动回退 ML Kit（`EngineSelectingTextDetector`）。见 HumanTODO.md 2026-08-25 PaddleOCR 模型打包。
  - 首页新增「OCR 引擎」选择（ML Kit / PaddleOCR）；AppSettings/SettingsRepository 新增 `ocrEngine` 字段。
  - 模拟器 androidTest 已真识别日语「こんにちは世界」（score 0.999）通过。
- 待办（真机）：
  - 跑 `scripts\download-paddle-models.ps1` 下载模型后 `assembleDebug`，安装到无网设备验证 PaddleOCR 全程离线（logcat `model_loaded_from_asset`，无 `model_download_*`）；确认包体积增量（约 50MB）可接受。
  - 真机确认特殊字体/艺术字识别率对比 ML Kit；若 assets 为部分打包，确认缺失语言仍走下载回退。
  - 若 HuggingFace 不可达，确认 BOS tar 下载路径（已做 BOS 优先）。
  - 确认本次增强（recovery 检测变体、多 crop 识别投票、ratio-based 行/段落合并）对彩色大字和跨行对白的召回/聚合效果（见 HumanTODO.md 2026-08-24 PaddleOCR 彩色大字/聚合改进）。

## 5.翻译速度

- 已做：擦除/颜色/布局计算与翻译请求并行（async + coroutineScope），减少总等待时间；OCR 已本地化（bubble-first + ML Kit / PaddleOCR 可选）；翻译已可选本地引擎（ML Kit 端侧离线，2026-08-25，见 HumanTODO.md）。
- 待办：真机采集 TranslationPerf 日志确认各阶段耗时，若翻译请求本身慢则考虑流式输出/更小 prompt。

## 8.思考功能开关（2026-10-02）

- 背景：用户指着「新建配置 · 填写信息」表单反馈「这里可能需要限制一下思考功能。因为有思考功能会慢很多」→「需要添加一个参数，表示是否开启思考功能」。
- 已做：
  - 表单新增**思考功能**开关（配置档案级，默认关）：`app/.../HomeScreen.kt` 的 `ProfileFormScreen`（新组件 `MtThinkingRow`）。新建一律 false，编辑沿用档案里保存的值；厂商不支持时开关置灰并提示「仅千问 / GLM 支持」，切到不支持的厂商会把开关收回 false，避免存下一个永不生效的 true。
  - 保存写入 `AppSettings.enableThinking`（字段本就有，档案 JSON + 全局 prefs 都已读写，**无需迁移**）；`thinkingBudget` 不暴露，沿用默认 8192。
  - 请求体改为**思考三态**（`core-translate/.../OpenAiVisionClient.kt` 新增 `ThinkingMode` / `ThinkingSupport`）：`ENABLED`（`enable_thinking:true` + `thinking_budget`）/ `DISABLED_EXPLICIT`（**显式 `enable_thinking:false`** + `max_tokens`，专治 Qwen3 / qwen3-vl 这类「默认就开思考」的模型）/ `OMIT`（厂商不支持该参数，保持旧行为完全不发）。
  - 重试阶梯改为**有界阶梯**（最多 4 次 + `attempted` 去重）：`ENABLED → DISABLED_EXPLICIT → OMIT` 逐级降级，`response_format` 降级保留；顺手去掉旧代码「不发 `enable_thinking` 却塞 `thinking_budget`」的怪逻辑。
  - `isThinkingUnsupported` 增加第二判据（错误文本含 `parameter` + unknown/unsupported/invalid），兜住「拒绝参数但不回显字段名」的端点——否则「关」路径新发的字段可能把本来能用的请求打挂。
  - 日志：`VisionClient request_send … thinking=ENABLED|DISABLED_EXPLICIT|OMIT` + 新增 `request_retry`；`TranslationPerf request_send … thinking=${enableThinking} provider=…`，便于按 traceId 对比开/关思考耗时。
- 单测（9 条全绿）：`ThinkingSupportTest`（8 条：厂商门控、三态、降级阶梯、字段落法、budget clamp）、`ThinkingProviderConsistencyTest`（1 条：UI 门控 `AiProvider.supportsThinking` 与客户端门控一致，防两处漂移）。
- 待办（真机/人工）：
  - 用真实千问 / GLM Key 比对「开思考 vs 关思考」的耗时（`TranslationPerf response_ok`、`VisionClient response_ok cost_ms=`）；**必须用没翻译过的新页面**，句子级缓存命中会直接跳过 API。
  - 扩展思考到更多厂商（硅基流动 / 火山方舟等）需要同时改 `AiProvider.supportsThinking` 与 `ThinkingSupport.PROVIDER_IDS`（一致性测试会挡住漏改）。

## 9.「无法编辑配置」修复（2026-10-02 用户反馈）

- 现象：用户「我发现无法编辑配置」——配置档案底部弹层里，**当前使用**的那一条只有勾标、没有「更多」菜单，所以打不开 编辑/重命名/复制/删除。而新建配置后它**立刻变成当前使用**，等于「刚建好的配置反而编辑不了」（模拟器复现一致）。
- 根因：`app/.../HomeScreen.kt` 的 `ProfileRow`：`if (active) 勾标 else 更多菜单` —— 两者被写成了互斥分支。
- 已做：
  - 「当前使用」只用勾标表示，**「更多」菜单对所有行都显示**（含当前使用行）。
  - 顺带补上新出现的状态：现在可以删掉「当前使用」的那条配置，删的若是最后一条，会把翻译 API 配置（provider/baseUrl/model/apiKey + enableThinking）一起清空，避免「首页显示未配置、后台还在用已删档案的 key」；provider 记住的 key 不受影响，重建同厂商档案会自动带回。
- 模拟器已验证：唯一档案（当前使用）→ 点「更多」→「编辑」能打开编辑表单，思考功能开关回读为「开」。

---

## 已完成功能记录

- 2026-10-02 「无法编辑配置」修复：配置档案弹层的「更多」菜单改为对所有行显示（此前与「当前使用」勾标互斥，导致当前使用/刚新建的档案无法编辑）；删掉最后一条配置时同步清空翻译 API 配置。模拟器已验证当前使用行可编辑
- 2026-10-02 思考功能开关：配置表单可开关「思考功能」（默认关、仅千问/GLM 可开），请求体改三态发送（关思考时**显式** `enable_thinking:false`，专治 Qwen3 默认开思考导致的慢）；重试阶梯改为有界阶梯；新增 9 条单测（`ThinkingSupportTest` 8 + `ThinkingProviderConsistencyTest` 1，全绿）；模拟器已验证表单四种状态（OpenAI 置灰 / 千问可开 / 新建默认关 / 编辑回读为开）与「切不支持厂商自动收回」

- 2026-08-25 倾斜/变形文字处理（对齐 C:\homework\translator crop_geometry.py / crop_recognition.py）：PaddleOCR 检测四边形按边长度透视矫正裁剪（修复轴对齐包围盒导致的倾斜字拉伸变形）+ 外扩 padding（min(12, max(2, 边长*0.06))）；竖排 crop（高≥宽×1.4）旋转 ±90° 识别并按「识别质量 + 检测方向」择优（VERTICAL_ORIENTATION_TIE_MARGIN=0.08、弱识别 0.72 阈值）；横排弱结果旋转 180° 重试；`orderedCorners` 改参考项目角度排序法修复薄/倾斜矩形角点重叠导致的退化四边形（15° 倾斜文字模拟器实测 こんにちは@0.996 完全识别，修复前整行漏检）。新增 `PaddleQuadGeometry`（纯 Kotlin 可单测，12 条单测通过；模拟器 androidTest 竖排/倾斜/倒置 3 条通过）。见 HumanTODO.md 2026-08-25 倾斜/变形文字
- 2026-08-25 本地翻译引擎（ML Kit 端侧翻译）接入：新增「翻译引擎」选择（云端 API / ML Kit 本地离线），`TranslateEngine` 枚举 + `AppSettings/SettingsRepository.translateEngine` 字段；新增 `LocalTranslator` 接口与 `MlKitLocalTranslator`（com.google.mlkit:translate:17.0.3，覆盖 英/日/韩 → 简中 及互译，繁体目标不支持自动回退云端）；`TranslateOrchestrator.translateMissing` 本地优先、云端回退；`CaptureForegroundService.prewarmTranslateModel` 服务启动后台预热模型；首页「翻译引擎」下拉 UI。详见 HumanTODO.md 2026-08-25
- 2026-08-25 PaddleOCR 提速：识别级联（原图置信度≥0.93 直接返回，跳过其余 7 个变体，配 rec_cascade_hit/full 计数）；recovery 变体在降采样工作图（长边≤960）上构建再映射回原图坐标；区域检测与整页 OCR 并行；centerDHash 移 IO。模拟器实测 OCR 2846ms→944ms、清理图 566ms→228ms
- 2026-08-25 整页"清理图"（cleaned image）接入：新增 `CleanedImageProcessor`（对齐参考项目 local-ocr-service 的 build_cleaned_image_data_url：非 solid 气泡内容框生成 mask + 椭圆膨胀（半径 clamp(高*0.08,2,8)）+ 整页 TELEA inpaint），`TieredEraseProcessor` 对非 solid（旁白/透明）气泡改为从清理图裁切贴片（外扩 10px 保证无缝），无清理图时回退原"创可贴"墨色替换；按 pageHash 缓存
- 2026-08-24 PaddleOCR 可选 OCR 引擎：PP-OCRv5 mobile（ONNX Runtime）接入 LocalTextDetector，zh/ja/ko 三语模型按需下载，失败回退 ML Kit，首页引擎选择，评估文档 docs/PADDLE_OCR_MOBILE_INTEGRATION.md
- 2026-08-23 底栏 4 tab：首页 / 翻译设置 / 术语表 / 翻译历史
- 2026-08-23 术语表：CRUD + JSON 导入导出（SAF）+ 翻译 prompt 注入 + revision 指纹
- 2026-08-23 OCR / 翻译分离缓存：OCR 层 2h TTL，译文永久保存
- 2026-08-23 翻译历史库：永久保存（JSON 文件，上限 500 条）+ 历史命中复用 + 历史页查看/删除/清空
- 2026-08-23 背景/字体颜色参考原图：气泡区域像素采样，覆写颜色贴近原图（默认直接应用）
- 2026-08-23 术语表重构：集合列表/详情双级页面 + 内联编辑 + 右滑删除 + JSON 导入新建集合 + 新建集合自动跳转详情 + 空 active 集合支持
- 2026-08-23 术语表多集合：多选生效集合、冲突按 active 顺序优先、翻译时合并注入
- 2026-08-23 术语表 UI 修复：左滑删除按钮不可见（offset/background 顺序）、添加术语按钮被压缩为 0 高度（fillMaxSize→weight(1f)）、失焦自动保存、原文/译文编辑切换、长列表添加行固定显示 + imePadding
- 2026-08-23 术语表批量编辑：清空按钮改为编辑模式（复选框多选 + 全选 + 删除选中）、标题直接显示术语表名、JSON/CSV 合并为导出下拉
- 2026-08-23 全局命名：「集合」→「术语表」
- 2026-08-23 翻译配置档案：多配置下拉管理（新建/编辑/删除），编辑表单与新建一致
- 2026-08-23 配置向导：新建配置先选厂商（OpenAI/千问/GLM/DeepSeek/Kimi/硅基流动/火山方舟/自定义），Base URL 预填，获取模型列表（/models）+ Model 原位下拉选择，自定义无预填 URL
- 2026-08-23 渲染配色参考 kakao 设计：背景=边框区域中值采样，墨色=RGB 距离量化主导桶，文字对比度≥4.5 保留原色否则黑白，描边=深字白边/浅字黑边；去掉文字区不透明底色矩形
- 2026-08-23 翻译速度：擦除/颜色/布局计算与翻译请求并行
- 2026-08-24 旁白/透明文字块渲染背景：所有文字块先画背景再画译文（旁白/transparent 画半透明白色圆角底、solid 无擦除贴片时回退为采样边框底色），解决文字叠加看不清
- 2026-08-24 旁白"创可贴"清理贴片：擦除处理器不再只处理 solid，旁白/透明文字块同样按内容框生成清理贴片（含白色文字墨色处理），精准盖住原字
- 2026-08-24 翻译缓存命中增强：translate 指纹改为空白归一化+文本排序；新增 pageHash 兜底命中（气泡数一致才复用）；翻译 readTimeout 60s→120s 防慢接口误报超时
- 2026-08-24 翻译缓存改为句子级"原文→译文"一一对应：按（源语言,目标语言）隔离（mt_sentence_translation.json，上限 5000 条），缺失句子才调 API，不再依赖页码/指纹；移除 OCR 持久缓存（截图随时间变化命中率低），每次重新 OCR

### 第三轮：夹具换成用户给的真面板 + 「切开余量」口径修正（2026-10-03 深夜）

- 用户要求：**「你可以不用夹具图，而是直接用这个图然后截开吗」**（给了一张 622×829 的真面板：
  上气泡 4 行韩文 + 下气泡 3 行 + 人物，比例接近真页面）。
- 做法：`make_seam_after_line2.py` 改成**自动找切点** —— 在气泡文字区按行统计暗像素聚成
  「文字行带」（顺手滤掉气泡描边：描边带 18px、正文行 29-37px，按中位数 0.75 倍过滤），
  取第 N 条行带下沿 + pad 作为切点。真面板实测行带
  `[(282,310),(319,348),(357,385),(394,423),(467,503),…]` → 取第 2 条 + 12px = **y=360**，
  切成 `seamLine2A.png 622x360` / `seamLine2B.png 622x469`（咬进第 3 行一点，复现你的「半截字」）。
- **夹具立刻证伪了我第一轮的「切开余量」**（这正是换真面板的价值）：
  - 现象（`.verify/24_seam_realpanel.logcat` + 截图 `24_seam_realpanel.png`）：
    A `cut_allow=51`（行高×1.2）→ 只交出去 51px，而 B 的可见剩余是 80px → 覆盖率 57% < 60%
    → B 把自己那块**又认领又翻了一遍** → 缝上出现两层译文（截图里那行被压住的糊字）。
  - 结论：**「被切开的半行不会超过一行」这个前提是错的** —— 缝落在第 2 行之后时，
    第 3/4 行本来就在下一张图上（也在条带里），气泡是**跨缝延续**的，不是只被切掉半行。
  - 改法：`resolveCutAllowance(行高, 条带)` = **条带本身**（A 只能看到条带里的内容），
    条带极短时保底两行；邻居正文的保护交给「不合并两个独立气泡」（第二轮）+
    「接收侧擦字夹到移交过来的字形轮廓」。
- 修后真机（`.verify/25_seam_realpanel.logcat`）：
  A `cut_allow=117 capped_cross=0`、`seam_scene mode=band band=347x168@185,269`、`seam_dispatch ok=true`；
  B `dropped_neighbor=1`、**`d1=dropped_top_handed`（不再是 orphan_adopted → 不再重复翻译）**、
  `cross_prep px=[198,0~519,73]`（擦字只覆盖移交过来的那条，下面那个气泡完全没被碰）、
  `scene_ok bubbles=2 (owned=1 cross=1 incoming=1 final=2)`。
- 单测 **152/152**（`cutAllowanceFollowsTheStripNotTheLineHeight` 替换原用例）。
- 注：这一轮的最终截图没抓干净（模拟器连续操作后停在浏览器起始页，点历史行没进去），
  但日志已经把 A/B 两侧的判决、擦字框与场景计数都记全了。

### 第四轮：在真机 Lezhin 上实测（用户：「不是 ridi，是 lezhin 上的漫画」）2026-10-03

- 用户指出夹具被**拉长**（我的错：`<img>` 写了 `height` 属性，而 CSS 只有 `width:100%` →
  呈现提示覆盖了原始比例）。已改成 `height:auto` + `aspect-ratio:622/360`：
  **属性**保证解码前有确定盒子（否则扫描器把上半切片当缩略图跳过），**CSS** 保证不拉伸。
- 用户还说「我不知道这些数据在哪里找」→ 这些日志不用他找：**我在同一台设备上用 adb 直接抓**
  （`adb logcat -s TranslationPerf:V EmbeddedBrowser:V`）。实测抓到的真实页面证据
  （`.verify/29_lezhin_live.logcat`，`adapter=lezhin`，真实章节）：
  - 页 A（600×2400，`botH=144`）：`detected=5 … d3=cross`、`seam_scene mode=band band=405x227`、
    `seam_dispatch ok=true`；
  - **`seam_strip_short: count=1 band=144px stitched_h=2544 :: [케이시 접속종료를 죽거나 ]`**
    —— 默认带宽装不下被切开的内容，句子被**截断着**读出来（`…접속게이트로 돌`，译文因此串味），
    而且移交深度（134px）比下一张图看到的浅；
  - 页 B：`orphan_adopted=1`（`d2` 被本图又认领一次）→ **缝上两层译文**，正是用户看到的现象。
- 因此本轮补上两件事（都是真机证据直接指向的）：
  1. **`seam_strip_short` → 加高条带重跑一次**：`Outcome.stripTruncated` 由管线带出，
     会话用 2× 带宽（上限 768px、且不超过整页一半）重裁并重跑一次（每张图只重跑一次；
     仅当 `incomingCross` 为空，因为移交贴片已被上一次调用回收）。日志 `seam_strip_retry` /
     `seam_strip_still_short`。
  2. **懒加载阅读器等待下一页**：Lezhin 翻页时下一张 `<img>` 往往还没出现，此时 `botH=0`
     → 跨缝链路整条不生效（真机 `seam_strip_short band=0px`）。现在「当前扫到的最后一张」
     先等最多 `NEXT_PAGE_WAIT_ROUNDS=3` 轮轮询（≈3.6s）等下一页露出来；等不到照常处理
     （章节最后一页就是没有下一张）。
- 状态：`./gradlew :app:testDebugUnitTest` **152/152**、已 installDebug 到 emulator-5554。
  **Lezhin 上的端到端复测还没拿到干净证据**：Lezhin 是分页阅读器，我脚本化的 scroll 手势
  会误触底栏（实测跳到了「术语表」tab），推进不了它的翻页；需要用户手动翻到问题页，
  我再用 adb 抓日志（`slice_classify / seam_verdict / cross_prep / seam_strip_short /
  seam_strip_retry`）。

### 第五轮：用户「试了，没有好」→ 抓真机日志定位并修掉两处（2026-10-03）

用户实测反馈后，我从设备上抓了他那次会话的日志（`.verify/34_lezhin_user.logcat`，201 行），
按每条 `seam_boxes` 算清了两个原因：

1. **加高重跑被「有移交」挡掉了**（主因）：上一张图 `d1=2457~2688`（底边正好顶到拼接图底边
   → `seam_strip_short band=144px`），因此只移交了 **134px**；下一张图的 `d2=54~402`，
   可见部分 `144~402`（258px），与 incoming（stitched 144~278）重叠 **134/258 = 52% < 60%**
   → 判成 `orphan_adopted` → **这张图又翻一遍 → 缝上两层**。
   而重跑当时被限制成「只在 `incomingCross` 为空时才做」——真机上**最需要重跑的恰恰是有移交的那张**。
   修：重跑前先把移交贴片**复制一份**（`incomingBackup`），有副本就允许重跑；副本没人用就回收。
2. **条带边缘的残片被当气泡**：`d1=23~169`（可见高度只有 25px，OCR 文本 `용살가`）被判
   `orphan_adopted`、`d2=2533~2574`（41px）判 `cross` → 画出 25px 的假气泡 / 43px 的薄盖板。
   修：新增**碎片守卫** `SeamConfig.fragmentHeightPx`（= 行高 × 0.4）：
   可见高度不足它的框一律 `dropped_fragment`（不认领、不移交、不渲染），留给真正看得到整行的那一侧。

验证：`./gradlew :app:testDebugUnitTest` **155/155**（新增 3 条：上边缘残片丢弃、跨下边界薄片不移交、
正常高度不受守卫影响），已 installDebug 到 emulator-5554。
Lezhin 的端到端复测仍需用户手动翻页（它是分页阅读器，脚本化手势会误触底栏），
日志我这边用 `adb logcat -s TranslationPerf:V EmbeddedBrowser:V` 直接抓。

### 第六轮：用户「现在是两段文字合成为一块了」→ 顶部尾巴被当成整句（2026-10-03）

抓日志（`.verify/35_user.logcat`，366 行）定位到的是**上边界侧**的问题，与上一轮的「下边界移交不足」相对称：

```
页3 topH=144 botH=0：
  d0 = 97~186（整块 89px，其中 47px 在上一张的条带里）
  可见部分 = 144~186 = 42px（片段守卫阈值 17px → 不算碎片 → 认领）
  refine_boxes b0 = 236x34@67,144     ← 把**整句**译文画进 34px 高的框
  OCR 文本 = "아니하지만 그게 방해됐단말이야"（整句）
```

上一张那边这段原文没被擦（它只是被上一张「截断着」画了上部），本页又在下面叠了一份整句译文
→ 读者看到「韩文 + 中文上下叠着」= 用户说的「两段文字合成为一块」。

- 修：`SeamConfig.minVisibleFraction = 0.5` —— 跨上边界的块**只有可见部分占整块 ≥50% 才认领**，
  否则整块归上一张（`dropped_mostly_above`）。这与下边界「移交覆盖率」的要求是对称的。
- 顺带：`NEXT_PAGE_WAIT_ROUNDS` 3 → 6（≈7s）：Lezhin 懒加载下一页常常慢于 3 轮，
  等待窗口太短就拿不到下条带（`botH=0`），跨缝链路整条不生效。
- 验证：`./gradlew :app:testDebugUnitTest` **157/157**（新增：大半在上条带 → 不认领；
  大半在本页 → 仍然认领并裁进可见区），已 installDebug。

### 第七轮：用户「有时候不属于这个界面的译文会出现」→ 元素回收（2026-10-03）

真机日志（`.verify/37_user.logcat`）里的关键几行：

```
seam_dispatch own=mt5 next=mt2 ok=true ...                    ← 一条缝被绑到两个**元素 id**
seam_suppress image=mt5 bubbles=1 removed=2                   ← 只摘掉了一半
[CONSOLE] "MTSEAM restore seam=mt1|mt2 reason=target_detached nodes=2"   ← 目标脱离 → 把两半贴回
scene_ok bubbles=5 (owned=4 cross=1 incoming=1 final=5)        ← 于是同一句在页面上出现两份
```

根因：Lezhin 是**虚拟化/回收 `<img>`** 的阅读器 —— 元素还在 DOM 里（`isConnected` 为真），
内容已经换成别的页。覆盖层只认元素 id，于是**旧译文留在新画面上**；而上一轮为「接缝失效不许
空白」加的「把两半贴回来」在元素被回收后会把这份错位放大（贴回的是旧页的节点）。

- 修 1（覆盖层）：`applyScene` 记录绑定时的 `targetSrc`；`syncOverlayPosition` 里发现元素的
  内容地址变了 → **整块卸掉**并打 `MTSTALE drop image=… reason=target_src_changed`。
- 修 2（接缝层）：同样记录 `t0Src/t1Src`；任一元素内容变了 → `dropSeam(restoreHalves=false)`
  并 `discardSeamHalves`（不贴回旧节点）。
- 修 3（恢复路径）：`restoreSeamHalves` 增加「记录仍有效」校验 —— 节点所在 root 必须还是当前
  注册的那个 root、目标图内容没变；否则丢弃并打 `MTSTALE discard-halves`。
- 验证：渲染层验收 **189/189**（新增 §15：目标图内容变了 → 旧覆盖层被卸掉、DOM 里不留 scene root），
  已 installDebug。

### 第八轮：用户再报「那两段合并成一块」→ 合并发生在**分组层**（2026-10-03）

用户第二次报同一症状，并提示「也许可以看看参考项目」。真机日志（`.verify/38_user.logcat`）把层次钉死了：

```
erase_target idx=0 text = 케이지라고요!! / 접속종료를 하려면 죽거나 / 접속게이트로 돌아가거나
                         두 가지 밖에 없는데.! 악질들한테 걸리기라도 / 하면 죽지도 못하면서 고통받을수도 있습니다.!
seam_boxes  d0 = 2305~2658（353px，横跨两个气泡）
bubble_first_result_stats regions=0 assignments=5 final=5   ← 气泡区域检测没命中 → 纯邻近分组
```

即：**加高条带之后**，条带里同时能看到「上一气泡的尾行」和「下一气泡的首行」，两块几何上确实挨得
很近（两个气泡轮廓几乎相接）→ 邻近合并把它们并成一个气泡 → 一个译文同时含两个气泡的台词，
而下一气泡自己又翻一遍 → 用户看到「两段合成一块」。

参考项目靠**气泡区域**（`region_id` + `sharedSpeechBubble`）区分同一气泡；我们这页 `regions=0`
退化成邻近度。而我们有一个参考项目没有的确定事实：**页面切缝**。

- 修（`BubbleFirstRegionPlanner`）：新增**缝感知分组** —— `setSeamBoundary(缝, 余量)`；
  两块分处缝两侧且间隙 > 余量（默认 `max(6px, 行高×0.35)`）时**不合并**（`crossesSeamBoundary`）。
  真被切开的同一行（间隙 ≤ 余量）仍然合并；而且**跨缝那半行的归属另有归属/配对层处理**
  （`SeamBubbleMerger` 的规则 1/3a），所以这里不合并不会丢句子。
- 接线（`WebtoonImageTranslator.detectBubbles`）：把 `bottomLimit`（本图下边界）与余量传给 planner，
  `route()` 用完立刻复位（planner 是复用的，避免把这条缝带给悬浮球链路）。
- 验证：`:app:testDebugUnitTest` **159/159**（新增两条：跨缝两块不合并、贴着缝的同一行仍合并），
  已 installDebug。

## 颜色/排版残留问题三连修（2026-11-20，交接文档 `.scratch/color-tuning/ISSUES.md`）

用户把「颜色渲染错误 + 排版错误」的原样截图交给上一轮做像素级调参，留下 6 条问题，
本轮把其中三条可离线复现的收口（③⑤ 需要用户提供具体页面与日志，仍未动）。

### ① 行首直引号/逗号（断行禁则从软罚分改成硬约束）

- 交接文档以为只是「Kotlin 侧漏加直引号」，实际 `CLOSING_PUNCT` 里早有 `\u0027`/`\u0022`。
- 真正的毛病是**禁则只是 600 分的软罚分**：真机那句 `'伊瑟尔',我身边的银河啊。` 的三行分配里，
  「行首挂标点」比「把两行拉平」便宜 600 分以上 → DP 照样把 `',` 断到行首。
  新加的单测第一次跑就复现了这个失败，不是猜测。
- 修：`BalancedLineBreaker.plan` 在同一个 DP 状态里分别记录「合规断点」与「违规断点」，
  只要存在合规断点就只在合规里选；全都违规才退回罚分最小者（不会因此无解）。

### ④ 红橙字 + 白边（灰白斑驳底）渲成白字黑边

- 见 `.scratch/color-tuning/ISSUES.md` 问题④：填充分散在几十个量化桶里，每桶 < 12 票，
  单桶门槛永远选不出它，白描边反而占满众数位。
- 修：`BubbleColorExtractor.pickCoreInkByHueFamily`（色相族回退）—— 桶按 30° 分族求和，
  族代表取族内最饱和一批成员的票数加权平均（#BB3A0B，真值 #C83A00）。
  另加「族色相 ≈ 背景色相且有彩度 → 判为背景明暗梯度」的否决，专挡纯白字暗泡的蓝色尖刺，
  两个案例不再互相打架。
- 验收：red-hunter 用例取消 `@Ignore`，8 个颜色案例全通过，其余 7 个结果逐位不变。

### ⑥ 气泡最后一行贴着接缝 → 被拆成「主体 + 底部小段」（两段两字号）

- 交接时的猜测（分组层缺兜底）不对，根因在更上游：`MlKitSeamSplitter` 按**行中心**分侧，
  缝压在某行上时这行被判到缝下方 → 拆出「下半块」，而这块**本身还跨缝** →
  归属层按 cross 整块认领 → 一个气泡变两个气泡、两份译文、两个字号。
- 修：只在「缝落在两行之间的空隙」时才拆（容差 1.5px）。缝穿过行框内部 = 截图分界压在
  同一行上，拆开毫无意义（拆出来的还是跨缝块），整块交给归属层即可。
- 验收：`MlKitSeamSplitterTest` 新增「缝穿行框不拆」「一条缝违规另一条合法仍拆」。

### 验证

- `:core-translate:testDebugUnitTest` 351 / `:core-overlay:testDebugUnitTest` 78 /
  `:app:testDebugUnitTest` 426 —— **855 项全过，0 跳过**（此前 red-hunter 是 @Ignore）。
- 已 `:app:assembleDebug` + `adb install -r` 装机启动。真机复测项见 `HumanTODO.md`。

### 取证日志（issue③/⑤，2026-11-20）

`detectBubbles` 新增 `ocr_script_mismatch`：首页源语言是韩/日时，若本页 OCR 结果里几乎没有
对应脚本字符，打一行 `hangul/kana/han/latin` 计数 + 前 6 块原文。

理由：「末行变 `o?`」「只认出前两个字」这类现场，先要分清是**模型读错语言**还是排版丢字。
`o?` 没有任何谚文，若是整页都这样，就是识别器选错了语言（日文模型读韩文的经典形态，
置信度还很高），重试排版参数没用。只取证不自动换模型重跑：整页重识别代价大，而且会掩盖
真实原因 —— 真机日志出现这条之后再决定要不要做「脚本不匹配 → 换模型重跑」。

### 折行：拟合行数从未参考原文行数（2026-11-20 第二轮，用户重发旧截图）

用户重发「净化 → 净/化。」与「别那么死板嘛 → 别那么死/板嘛。」，并质疑「保住原文行数
会缩字号」。定位：

- `OverlayController` 里 `baseMaxLines = 框高/12dp + 1`（常 4~5 行）完全由**框高**推算，
  与原文行数无关；拟合（`fitTextToBox`）取「能塞下的最大字号」，于是「多折一行 + 字号更大」
  也满足约束，算法就选了它。中文比韩文宽，短译文特别容易多折一行，行变短、断点跟着乱。
- 修：`BubbleLineLimit.preferredMaxLines` 先把行数上限压到原文行数；守不住（被截断，
  或字号掉到放开方案的 85% 以下）才退回框高上限 —— 避免「为了守行数把字缩成蚂蚁」。
- 诊断：`RenderDebug` 新增 `fit bubble=… srcLines=… strict=… boxMax=… sp=… trunc=… box=WxH`。
- 单测：`BubbleLineLimitTest`（6 条）。**未加任何 OCR 补扫**（用户明确否决：会拖慢）。

## ②⑥ 复测失败后的第二轮重修（2026-11-20 第四轮，交接文档 `.scratch/color-tuning/ISSUES.md`）

用户真机复测裁定上一轮的 ②（净/化。折行）与 ⑥（气泡拆两段）**没有解决**。本轮找到
各自剩下的根因并重修，全部离线复现 + 单测钉住。

### ② 折行：三个叠加根因

1. **用户在内嵌浏览器，走 JS 渲染器**（`mt-overlay-renderer.js`），上一轮只改了悬浮球
   链路的 `OverlayController`。JS 拟合是「自由折行 + 探针溢出」，行数完全不受约束。
   修：`fitBubbleFontSize` 增加行数守卫 —— 按 `source_line_count` 二分 strict 字号
   （`probeLineCount` 数探针实际行数），`keepStrictLineCount`（≥ loose × 0.70）决定
   守/放；缓存键加入行数；打 `MTFIT linefit` 诊断。
2. **keep ratio 0.85 卡死本案例**：CJK 译文守单行常要缩到 0.75~0.85，两端
   （`BubbleLineLimit.STRICT_SIZE_KEEP_RATIO` 与 JS `LINE_KEEP_RATIO`）一起降到 **0.70**。
3. **拟合宽度 ≠ 渲染宽度**：`StrokeTextView` 的 dp(1)×2 内边距没扣，边界 case 拟合
   放得下、视图折行。修：拟合与重排统一用「视图宽 − 2dp」；`TextFitResult.maxLines`
   带出选中行数，`tv.maxLines = fit.maxLines`（视图不可能再多折一行）。

### ⑥ 接缝拆段：拆分从块级合并层看不见的路径存活

两条新定位的路径：**分组归属分家**（主体命中气泡区域、尾巴没命中 → 不同 assignment
从未两两比较；`mergeOutsideContinuationsIntoBubbles` 要求逗号收尾，韩文 `은` 不满足）、
**拆散组永不回并**（`splitGroupId` 按设计拒绝回并）。修：新增 `SeamBubbleTailMerger`
（纯 Kotlin）在 `detectBubbles` 构泡后、翻译前对气泡列表跑 `SeamSplitLineTail` 同一套
窄判据 + 新增硬条件 **缝必须落在接缝点 ±0.35 行内**（单测抓到：没有它，远处的缝挡不住
「两个独立堆叠气泡被误并」—— 2026-10-03 事故形态）。合并后一份译文走正常翻译，
跨缝交给归属层 cross 链路；命中时打 `seam_tail_merge` 日志。

### 验证

- `:app`（含 `SeamBubbleTailMergerTest` 9 条）/:core-overlay（含 BubbleLineLimit 新回归）/
  `:core-translate` 单测全绿；JS 验收 `mt-overlay-acceptance.test.js` **251/251**
  （新增 §7.4 行数守卫 4 条 + dom-stub 扩展：content scrollHeight 注入、computed
  lineHeight 透传）。
- `:app:assembleDebug` + `adb install -r` 装模拟器（emulator-5554）并启动。
- 真机复测项与抓日志方法见 `HumanTODO.md` 第四轮。

## 复测三连修（2026-11-20 第五轮：颜色粉字 / 净化仍折行 / 文字偏左）

用户复测反馈：⑥ 接缝拆段**已解决** ✓；但①「白字渲成粉白色」、②「净化。」仍两行、
新见「有些气泡文字偏左」。本轮逐一定位并修复。

### 颜色：白字被渲成粉白 #FEDEE6（真机截图采样实证）

用户截图采样：底部泡（다 같이 즐겁자고 하는 일에. → 这可是大家一起开心的事啊。）
译文渲成 #FEDEE6（粉白），原文纯白。裁原图进 colorcases（white-on-darkred），
5 档内容框复现：最松框下 **#CE568E（粉）→ 修复过程中还暴露 #6A5A96（紫灰）**。

根因是**单桶核心色路线缺三道闸**（族回退路线本来就有/不受影响）：
1. **[背景同色相]**：粉光晕桶与暗红背景同在 ±25° 色相带 —— 单桶路线没有族路线的
   这条否决。补上（见下「已知盲区」）。
2. **[族票弱]**：紫灰杂物（画面里紫发/贴纸越进内容框）所在色相族只有 22 票；
   真填充族（9 个案例）都占总墨量 40%+。新常量 `CORE_INK_MIN_FAMILY_RATIO = 0.02`，
   单桶候选所在族票数 < 总墨量 2% → 否决；族回退路线门槛同步从 0.3% 收紧到 2%。
3. **[光晕混色]**：粉桶贴在「众数白 ↔ 背景同色相强色 #C20821」的混色线段上
   （实测距离 ~31）。新常量 `CORE_INK_GLOW_MIX_MAX_DIST = 48`，贴线候选 → 否决。

验证：white-on-darkred 5 档内容框全出 #FEFEFE；8 个既有案例结果逐一不变。
**已知盲区（用户 2026-11-20 指出，本轮未能完全解决）**：「字身与背景同色相 + 白边」
的合法形态（暗红泡上的亮红字描白边）会被 [背景同色相] 挡住 → 回退白边色（可读但非
真实填充）。区分「同色相填充」与「同色相背景花纹」需要空间证据（填充聚在笔画内、
花纹铺满内容框），桶统计分不开 —— 等真机案例进 colorcases 再定逃生门。

### ② 净化。仍折行：第三条渲染链路漏守

项目有**三条渲染链路**：悬浮球 OverlayController（已守）、DOM 覆盖层 JS（已守）、
**画布兜底渲染 BubbleImageRenderer（漏）**——`browser_dom_overlay` 设置关闭或场景
构建失败回退时走它，`fitFontSize` 无行数约束。修：`drawText`/`fitFontSize` 增加
`sourceLineCount`/`maxLines` 参数，先按原文行数拟 strict 字号，
`BubbleLineLimit.keepsStrictLimit`（0.70）决定守/放（BubbleLineLimit 改 public
供 app 模块复用）；竖排不参与。

### 文字偏左：对齐兜底把行框噪声放大成决定

`TextAlignment.infer` 的老兜底「左/右/中取分布最稳的那个」——居中原文的 OCR 行框
噪声（标点/引号让某侧边缘恰好最小）会把整段拖成左对齐。收紧：只有某侧边缘**真的
在容差内稳定**（≤ edgeTolerance）才判左/右，否则一律居中；真左/右对齐（一侧稳 +
对侧散）由显式分支接住。同步更新 `TextAlignmentTest` 被钉的兜底用例。

### 验证

- 三模块单测全绿 + JS 验收 251/251；assembleDebug + install -r 装模拟器并启动。
- 真机复测项见 HumanTODO.md 第五轮。

## 省略号/标点框选/接缝四行三修（2026-11-23 第六轮，真机复现取证）

用户三张截图：①「哇」只显示一半、省略号未合并；②「……？」框选区域没包含标点、
字迹过小；③接缝应四行被并成三行、盖板面积不对。

### ① 省略号被折行劈开（真机 `哇……这`）

真机 DOM 实证（`.verify/expr-*.js` + CDP，`emulator-5556`）：
`哇…⁠…这`（WJ 在）在 63.55px 宽、27.4px 字号下排成「哇…｜…这」——
**行尾甩两个点、行首再挂两个点**。`…` 实测 19.39px（0.7em，Source Han），
`哇……`=66.18 → 63.55px 框（内容 55.3）放不下，于是断在两个 `…` 之间。

两处根因，缺一不可：
1. `smallestWidthFor` 的判据只有「行数 ≤ 原文行数」，**最小的那一档正好断在省略号中间**；
   真正干净的宽度（再宽 11px 让「哇……」整串上第一行）永远走不到。
2. `WORD JOINER` 在真机 WebView 里**挡不住**这个换行（UAX#14 的 WJ 在 CJK 标点边界失效）。

修法（不再靠「猜断点」）：`writeBubbleContent` 把每一串连续省略号包成
`<span style="white-space:nowrap">`，内容层与**测量探针**都走同一个写入器。
nowrap 之后浏览器在任何宽度下都不会拆开这一串，「整串放不下」以
`scrollWidth > clientWidth` 的形式被 `fitsLinesAt` 的横向闸拦下 —— 宽度二分
自然往「整串放得下」的一档走。真机结果：`box 39→80`、`font 27.4→24.2`、
2 行、`哇……` / `这`，不再劈开。
（WJ 保留：零宽、无副作用，仍是文本层标记；`probeSplitsEllipsis` 降级为回归哨兵。）

### ② 标点碎片合并（Kotlin）

`OcrBlockMergeRules.shouldMerge` 的间距闸原来用 `avgLineHeight`，纯标点碎片的框只有
正文五六成高 → 上限被压到 0.6×正文行高 → 正常挂在段末下方一行的 `……?` 必被 GAP 拒。
新增 `PUNCT_FRAGMENT_GAP_MAX_RATIO = 1.5`，碎片对改用 `max(两块行高)` 作分母；
`BubbleFirstRegionPlanner.shouldMergeBlocksInBubbleRegion` 的碎片专用通道同步
（`TextLineGeometry.maxLineHeight`）。新增 3 条用例（贴合/过远/两条尾巴不并）。

⚠️ 本轮真机取证发现**更上游的限制**：这一页 ML Kit 只回 1 个块
（`mlkit_quads blocks=1 [내 작고 소중한⏎텃  lines=2]`），末尾那行 `...?`
**压根没被识别**，块文本里也没有 → 框自然不含它、`srcLines=2`、字号被压到 13.5px
（0.53×）。`와…/이건…` 同理：ML Kit 读成 `와.` / `이건`，原文省略号留在框外。
这一类「OCR 没看见」的残留，合并判据改不动，已记入 HumanTODO 观察项。
新增常驻诊断 `punct_fragment`（块数 ≤ 24 时整份打块文本+坐标+最终气泡），
下一份日志能一句话回答「碎片到底有没有单独成块」。

### ③ 接缝四行还原（真机已验）

`tightenNarrationLines` → `restoreSourceLineCount`：原来只对 `mt-bg-none`（旁白）生效，
接缝带是 `bg_type=solid` → 对话泡永远只走自然折行，4 行被并成 3 行。现在实底气泡也走
行数还原，并新增**实底高度闸**（`scrollHeight > boxH + leadingSlack + 1` 就回滚）。
真机日志 `MTNARROW bubble=s0:text srcLines=4 wasLines=3 rendered=4`，
截图 4 行「小番茄、玉米 / 和豌豆都去哪 / 儿了，怎么变 / 成亚马逊了。」全在气泡内。

「盖板面积不正确」这一条本轮**未复现**：对照隐藏覆盖层的原图，白泡外那块深灰矩形
是原作本身的明暗分界（`와` 那张同样存在），不是盖板；接缝盖板=字形框+3px 未变。

### ④ 补修：「到底是什么？」被排成 3 行（用户当天追问）

用户复测后指出：`대체 뭐지?` → `到底是什么？` 变成三行了，本来应该是两行。

真机数据（`MTFIT linefit bubble=b1`）：框 72px、放宽上限 `cap=85`（20.54%）、字号 25.8、
`widen=0`、`fitLines=3`、DOM `到底⏎是什⏎么？`。

算术一遍就清楚了：两行最宽的那行是 `到底是`=3×25.8=77.4，加两侧 `0.15em` 内边距需要
**85.1px**，而放宽上限只有 84.4px —— **差 0.7px**。

根因不在算术，在失败处理：`smallestWidthFor(25.8, 守行数)` 在 cap 上判定失败 →
返回 0 → 调用方 `|| fitWidth` **把「放宽」整个丢掉**，退回 72px；字号保住了，行数崩了。
（`capStrictSize` 是 `roundSize` 之后的 25.8，比二分出来的 ref 大零点几，在 cap 上
刚好从「放得下」翻成「放不下」—— 这类 0.1px 级翻转以前一直没有兜底。）

修法：`smallestWidthFor` 返回 0 且本来要守行数时，改为**放宽到上限 + 在该宽度上重新
二分「守得住原文行数」的字号**，落地前实测行数，超了按 0.5px 继续收（≤8 步）。
差零点几像素时，用 0.1~0.4px 的字号换回一整行，比少一行划算。日志新增 `shrink=1`。

真机结果：`chosen=25.7 widen=85/72 shrink=1`，DOM `到底是⏎什么？` 两行、整块在泡内。
复现台新增 `daitai`/`daitai2`（后者把 cap 再压低 2px，专门逼出 shrink 分支）。

### 验证

- `node app/src/test/js/mt-overlay-acceptance.test.js` → `ALL_OK 324/324`
- `./gradlew :core-translate:testDebugUnitTest :app:testDebugUnitTest --rerun-tasks` → BUILD SUCCESSFUL
- 复现台 `.verify/fit-harness`（真实渲染器 + headless Chromium，新增 `wa3` 多省略号用例）：
  `wa` → `哇……`/`这` split=false；`wa3` → `哇………`/`这` split=false；
  `garden` 3 行 `事……？` 完整；`tomato` 4 行。
- 装机复测：`emulator-5556`，日志 `MTFIT linefit … widen=64/39`、`MTNARROW … rendered=4`。

### ⑤ 回退：盖板「下沿兜底」两版全撤，改修坐标钳制（用户：「可以直接回退吗」）

用户看到小番茄接缝泡第 4 行仍露原文后要求回退。查 git：`buildSeamBubble` 里那两版兜底
（v1 扩到排版框下沿 / v2 扩到「字形框下沿 + 8px」）都是**未提交**的本轮改动，
HEAD 的原版只有一句 `coverBox = SeamBandGeometry.percentBox(entry.coverBox, band)`。

按用户要求撤掉 v1+v2，连带 `SEAM_COVER_MASK_PAD_PX`、`SeamBandGeometry.extendCoverToLayout`
及其两条单测（HEAD 里本来就没有）。

但只退回代码不够 —— v2 静默失效只是**露出一半**：

- `entry.coverBox` 来自 `geometry.coverBoxPercent`，而它由 `stitchedRectPxToSource` 换算；
- 本泡整个落在拼接图**底条**里（本图 1280 高、顶条 256、字形框 1579~1938 → 原图 y=103.4%）；
- 该函数把 y 钳在 0..100 → 换算回来盖板整体**上移 3.4% 图高 = 43px**；
- 前 3 行还盖得住，末行 `아마존이 있는 거야.` 只被盖到上沿 → 译文最后一行下面露半截原文。

修法（两处，都只影响「本来就越界」的气泡）：

- `stitchedRectPxToSource` 的 `allowOverflowY` 上界从 100 → 200（下界本来就允许 -100）；
- `resolveFinalBubbles` 的 `maskRectPercent` 传入 `allowOverflowY = true`。

渲染层 `normalizeFillBox` 只在 `stitch_overflow === true`（接缝带）时用真值，普通气泡
仍钳 0..100 → **普通场景行为零变化**，只有接缝带拿到正确位置。

真机复测（emulator-5556，同一页）：

| | 修复前 | 修复后 |
|---|---|---|
| 盖板 yPercent | 14.59% | **21.27%** |
| 盖板 hPercent | 58.3% | 58.3% |
| 盖板 wPercent | 70.15% | 70.15% |

下移 6.68% × 644px(带高) = **43px**，与算术一致；宽高完全没变 → 不是「多扩一块」，
而是位置回到字形框上。截图第 4 行 `成亚马逊了。` 无任何叠字/切痕。

单测：`BrowserSceneBuilderTest` 新增两条（越界 y 保持 103.36 / 不带开关仍钳 100），
`:app:testDebugUnitTest` 41 例全绿。

## ⑦ 接缝译文只排一行 + 「红框有标点、OCR 没有、译文却有」的真相（2026-11-23）

### A. 接缝泡 3 行原文 → 译文只有 1 行

用户原话：「这里为什么译文只有一行啊。是不是对接缝处的文字的行数处理没处理好」。

现场：图缝上原文 `모든 것이 / 바다에 / 잠겨 있으니..` = 3 行，译文 `一切都沉没在海里`
= 8 字。8 个字在内容宽 273px、字号 21.6px 下**一行排得下**（173px），自然折行就是 1 行。

根因是行数还原函数的入口闸门，不是接缝专属逻辑：
`restoreSourceLineCount` 要求 `字元数 >= 行数 × 3`（3 行 = 9），8 < 9 → 直接返回。
这个 ×3 当时是为了挡「硬凑行数排出孤字」，但孤字**真正由 `narrationLinesAreReadable`
（每行 < 2 字即否决）兜着**，×3 只是把 8 字 / 3 行这种正常形状（3 / 3 / 2）一起误杀。

修法：闸门 `× 3` → `× 2`（= 可读性下限本身，低于它必然有一行 ≤ 1 字）。字号、框宽不动。

复现台：`.verify/seam-line-count-repro.js`（同一份现场数据跑接缝场景 API）。
验收：`mt-overlay-acceptance.test.js` 新增 §12.1b 四条（3 行还原 / 每行 ≥ 2 字 /
宽度字号不动 / 太短的译文仍保持自然折行），全套 `ALL_OK 328/328`。

> 顺带查清：`rebalanceTextNode` 里 `stitchOverflow === "true"` 的排除**不是**本 bug 的原因
> （它只做「行数不变换断点」，而行数本来是 1）。没有改它。

### B. 红框包含 `…?`、OCR 文本没有、译文却有

用户截图问：「那个红框是有包含……？的。但是 OCR 识别是没有的。但是译文是有的。是哪里有问题吗」。

三件事，各有各的来源，没有一件是矛盾：

1. **红框 = 内容框 = 从像素量的墨迹框**（`Bubble.contentX/Y/W/H`，历史快照里
   `CONTENT_COLOR = 0xFFEF4444`，注释写明「与渲染盖板/擦字用的是同一个框」）。
   像素上那几个点确实有墨 → 框得到。
2. **OCR 文本 = ML Kit 认出来的字符**。纯标点、笔画细、字号小 → ML Kit 常常
   「给不出这一行的字」，甚至整行不给行框。句子缓存里的原文可以作证：
   `내 작고 소중한 텃밭에 무슨 일이`（**没有 `…?`**）。
3. **译文里的 `……？` 是翻译模型自己补的**。喂进去的原文停在「무슨 일이」（话没说完），
   模型按语境收尾成 `我那小小珍贵的菜园到底出了什么事……？`。所以「译文有」不等于
   「OCR 有」—— 那两个省略号根本不来自 OCR。

真正的后果只有一个，就是之前一直在追的现象：**遮罩按逐行框并集画**，OCR 没给那行 →
那行擦不掉 → 原文标点露在译文下面（上一张截图「省略号被甩到下一行」其实是这个）。

### C. 遮罩补齐为什么一直没生效（本次抓到的真因）

`expandMaskWithBlockInk` 的准入判据原来是「块框**严格包住**行框并集」。真机日志
（35 条 MTMASK 里 **30 条** `skip=nocover`）证明这个判据是错的：

```
line=467,1321,778,1582  block=467,1320,809,1582   ← 右侧多 31px = 漏认的标点，最该补
line=330,1065,834,1419  block=313,1045,834,1403   ← 块框上/左更大，下/右反而小 16px
line=368,693,904,726    block=368,687,904,724     ← 只差 2px，整条被判死
```

块框是 ML Kit 的块外框、行框并集是逐行框的并，某一侧差几像素是常态。改成
**重叠面积占比 ≥ 75%**（`sameTextBlock`，`BLOCK_INK_MIN_OVERLAP`），单测
`SameTextBlockTest` 用上面三组真机坐标 + 两个反例钉住（6 例全绿）。

真机复测（emulator-5556，同一页，新包）：本轮 **0 条 `skip=nocover`**，原来被跳过的三条
全部走 `grow`，其中一条右缘 912 → **918（+6px）**，正是行尾漏认的点。

### 遗留

- OCR 漏认「纯标点行」本身没有修：那行不会进译文/缓存。当前只在**视觉上**把它擦干净。
  真要补字，得在 OCR 后处理里按块框把「有墨无字」的行并进文本 —— 会改缓存 key，
  需要单独一轮评估。

---

## ⑦ 遮罩不按比例外扩：只给几个像素（2026-11-23 第三轮）

用户看完上一条修复后的真机结果，连着两句：

- 「现在这个框太大了。需要收紧一点。这个字号好像也有点大了」
  → 随即自我修正：「我觉得宽度放宽没有问题。用宽度换行数没有问题。**问题是高度**。」
- 「下面那个问号被遮住了一半。」
- 最后直接给出方案：「**这个遮罩应该不按比例外扩。外扩只要几个像素就行了。**」

### 病根：按边长 25% 给额度 = 必然切在字里

上一轮 `expandMaskWithBlockInk` 每侧额度是 `边长 × 0.25`。2 行小气泡高约 166px →
额度 **41px**，而漏认的 `…?` 就在行框下方 93px 处。于是遮罩向下伸 41px 才停 ——
正好停在问号钩子的中间：**钩子上半截被擦掉，下半截和下面的点留在外面**。
高倍截图对比（修复前 vs 修复后）是同一个小问号，前者只剩一撇斜杠。

盖板边缘落在字形内部只有两种正当结局：整块盖住，或者一点都不盖。
按比例外扩**必然**产出「切一半」—— 因为「按比例」和「字有多大」没有关系。

### 修法（两条一起才成立）

1. 额度改成**绝对像素** `BLOCK_INK_GROW_PX = 5f`（不再乘边长）。5px 只够吃掉收笔/
   抗锯齿这类浅像素；**任何字形都比它高**，所以边缘不可能落进字里。
2. 保留「能完整盖住才扩、盖不住这一侧一点都不动」的逐侧判定。配合 5px 额度后，
   一整行漏认的标点（65 / 93 / 159px）永远过不了闸 → 整块留在盖板外。

逻辑抽成纯函数 `WebtoonImageTranslator.growMaskSides(line, ink, capPx)`，单测
`GrowMaskSidesTest` 7 例（补满 3px / 标点整块在外不扩 / 刚好等于额度 / 超 1px 不动 /
墨迹在框内不动 / 四侧独立 / 亚像素抖动不触发），全绿。

### 真机复测（emulator-5556，同一页，同一气泡）

```
line=266,881,700,1047  ink=267,882,698,1140  need=-1/-1/-2/93  cap=5  →  未扩
line=468,238,591,423   ink=469,237,656,428   need=-1/1/65/5    cap=5  →  右侧不扩、下沿 +5
```

高倍截图：`…?` 现在是**完整的**（三个点 + 问号钩子 + 问号下点），没有任何水平切边。
代价是原文标点整块露在译文下面 —— 这正是用户要的（「没看到的不用盖住」）。

### 未做 / 待观察

- 字号仍是 25.3px（用户先说「有点大」、随后把问题收敛到高度）。本轮只动高度，
  字号没动；如果下一轮仍觉得大，那是 `fontHeightPercent` 口径的事，不在遮罩这一层。
- `cap=5` 让「行尾漏认的点相差 6px」那种边界情况退回不扩（宁可露全，不许切半）。

回归：`./gradlew :app:testDebugUnitTest --rerun-tasks` → **490 例 0 失败**；
JS 验收 `node app/src/test/js/mt-overlay-acceptance.test.js` → **ALL_OK 328/328**。

---

## ⑧ 排版框解耦尝试 —— 已撤回（2026-11-23 第四轮）

用户「这次的字号小了…行间距它没有了」之后，我判断根因是**排版框直接拿 maskRect**：
遮罩从「25% 外扩」收紧成「±≤5px」后，2 行气泡框高 207→166（拼接像素），渲染层高度预算
跟着掉，真机 `MTFITSIZE orig=25.3 fit=16.7 ratio=0.66 box=139x53`（前一天 `box=139x67 ratio=1`）。
行距按字号倍数算，字号一小行距同时消失 —— 两个现象一个根因，这个判断成立。

修法是新增 `typesetRect` = 行框并集上下各补
`(行数 × 原文行距 × 字高 × 1.08 − 墨迹框高) / 2`，并把它同时给
`resolveLayoutFitRect(glyphRect=…)` 和 `boxPercent`。数值上 208 vs 旧值 207，几乎重合
（旧的外扩其实一直在替排版框兜底）。

**结果被用户否掉**：字号是回去了，但窄气泡断行崩了 —— 「哇……这」被拆成
`哇。/ ……。/ 这` 三行，用户「这个上面的会话好像有问题了」→「还是撤回到上次的那个修改吧」。

已回滚（`typesetRect` / `boxPercent` / `RENDERER_FONT_ORIGINAL_SCALE` 三处全删），
app 单测 490 例 0 失败，包已装回。**不要原样重试**：把高度预算单独调大的同时没有解决
宽度，字号一变宽高比就失衡，窄气泡（框宽 39px 级）立刻碎成多行。

### 真正的下一步（未做）

- 「哇……这」这个气泡是真问题，但不是遮罩造成的：回滚前那版日志就是
  `looseLines=3 loose=24.2 widen=80/39 cap=80`，三行是它自己的断点选出来的。
  要看的是 `rebalanceTextNode` / 行数守卫为什么允许 `……` 单独占一行（孤标点行）。
- 字号若仍被嫌小，得先解决「高度够但宽度不够」这对矛盾（宽度上限 `maxFitWidthPercent`
  只有气泡框宽度），否则加高度只会换来越来越碎的断行。
