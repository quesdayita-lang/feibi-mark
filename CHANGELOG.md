# 更新日志

版本号规则：`versionName` 按语义化递增，`versionCode` 每次发布 +1。
首次公开发布为 **1.14**；下方的 1.3–1.12 是开源前的内部迭代记录，1.0–1.2 为从上游
FileCamera 重构为原生实现的初始阶段。

## v1.14（2026-11-29）· 首个开源版

`1.14 / versionCode 17` · 菲比印记首个开源版本。

**水印**
- 5 种版式：标准条 / 台账 / 玻璃标签 / 记录卡 / 铅印海报，切换即时生效
- 字段：时间 · 日期 · 地址 · 天气 · 单位 · 工程记录（标题 / 工作内容 / 责任单位）· 手写签名
- 「水印 → 03 位置」可手填地址：手填后预览与成片都直接用这段文字，不再等 GPS/高德解析，
  也跳过逆地理请求；「恢复自动定位」清空即回退

**拍摄**
- 快门与合成拆成两段：快门仅采样解码 1440px 小图 → 画水印 → 弹确认页（311–514ms）；
  点保存才对原始 JPEG 做全尺寸合成、写 EXIF、备份原图、写相册、入库（180–292ms）
- 水印时间锁定快门瞬间：`CapturedState.captureTimeMs` + `PunchWatermark.draw(..., timestampMs)`，
  20:34 拍、20:35 存，成片水印仍是 20:34
- 原图单独备份为 `_原图.jpg`，先复制未烤水印的原始文件

**样式缩略图**
- 缩略图比例与卡片内容区一致（720×486），铺满卡片，不再左右留米白空底
- 背景为暗调斜向渐变 + 右上微光，白色水印看起来像打在照片上
- 标题 / 工作内容 / 责任单位留空时，预览用「巡检记录 / 日常巡查 / 示例单位」演示排版
  （仅预览，成片仍按实际填写内容）
- 示例地址为「示例省示例市示例区示例路88号」，不写入任何真实位置

**修复**
- 确认页偶发无水印：无旋转时 `BitmapFactory` 返回只读位图，`Canvas` 抛
  `Immutable bitmap passed to Canvas` 被静默吞掉。现在无变换时也先 `copy(ARGB_8888, true)`

## v1.12（2026-11-19）

`1.12 / versionCode 15` · 相册全选与滑动多选，相机相册与系统相册双向同步。

- 多选工具条拆两排：`已选 N 项 / 全选 / 取消` + `删除 / 移动 / 复制 / 分享 / 导出`
- 全选只选文件不选文件夹，判断「是否已全选」也只看文件
- 长按起手决定这一轮是选还是取消，滑过即处理，贴边自动滚
  - 不用 `notifyDataSetChanged()`（会摘掉手指按着的格子导致手势 CANCEL），改为按 `Cell` 就地重绘
  - 拖选期间在 `dispatchTouchEvent` 直接吃掉 MOVE，绕开 ListView 抢事件
  - 坐标用 `ev.getX()/getY()`，不能用 `getLocationOnScreen`（多选条出现后列表下移会整体偏移）
- 新增 `GallerySync`：维护 `gallery_mirror.json`（内部文件名 → MediaStore Uri + 显示名）
  - 拍照记连线、删除先删相册再删本地、重命名跟着改、打开相册时对账
  - 判存在先查 Uri 再按 `DISPLAY_NAME` 兜底，API 30+ 读 `IS_TRASHED`
  - 无权删除时走 `MediaStore.createDeleteRequest`
  - 历史照片靠 `backfill()` 按「原始文件名 + 大小」回填；补不上的不自动删，改为开页询问（危险按钮放左）

## v1.11（2026-11-17）

`1.11 / versionCode 14` · 变焦条改为三枚 34×34dp 正方形方章。

- 拆掉外层胶囊，三枚独立方章，圆角 4dp，选中墨块反白
- 字号 14sp → 12sp，整条宽度 164dp → 110dp
- 删除从未被 inflate 的 `layout-land/activity_camera.xml`

## v1.10（2026-11-17）

`1.10 / versionCode 13` · 变焦移到右下角、只留三档、地址 18 字折行、看图双指放大。

- `ZOOM_PRESETS` 从 11 档收敛为 `{0.5, 1, 2}`，过滤条件只卡上限（设备最小 0.6x 时 0.5x 仍可点，由控制器夹取）
- `wrapAllAddress()`：一行最多 18 字，同时受卡片宽度约束；打卡 / 极简 / 海报三套模板统一换用
- 新增 `ZoomImageView`：捏合 5×、双击 2.5×、拖动平移 + 边界回弹，单击走 `onSingleTapConfirmed`
- 看图解码上限 1440 → 2048

## v1.9（2026-11-16）

`1.9 / versionCode 12` · 修复 LOGO 抠底「看着没生效」。

- 根因：JPG 解出的位图 `hasAlpha=false`，`copy()` 继承这面旗，即使写了 `alpha=0` 仍按不透明绘制
- 三处补 `setHasAlpha(true)`：`decode()` 末尾、`removeEdgeBackground()` copy 后、`savePng()` 编码前
- 修复后四角 alpha=0、透明占比 19.3%，内部白字完整

## v1.8（2026-11-16）

`1.8 / versionCode 11` · 换 LOGO 时可选抠白底 / 抠黑底。

- 选图后弹「原始 / 扣白底 / 扣黑底」三格真实预览，透明区域垫棋盘格，无变化的一格压暗
- `LogoProcessor` 只从四条边向内泛洪，避免挖空图案内部的白
- 距离 ≤26 全透明、26–72 按比例降 alpha、>72 停止扩散，边缘保留渐变带

## v1.7（2026-11-16）

`1.7 / versionCode 10` · 让高德 Key 更容易拿到并填入。

- 首次启动一次性引导：去高德申请 / 粘贴导入 / 稍后
- 切到浏览器复制的 Key，回前台时从剪贴板自动识别并询问
- 新增 `KeyImport`：`extractKey`（`[0-9a-fA-F]{32}`，兼容 `key=` 网址与混排文字）、`readClipboard`、`openApplyPage`、`mask`
- 设置页系统弹窗统一为墨底奶油字主题

## v1.6（2026-11-16）

`1.6 / versionCode 9` · Key 不再自我复活、水印不画错误码、更换 LOGO。

- 删除 Key 向公共目录 `gaode.txt` 的备份与启动回填，重装/清数据后就是空的
- `friendlyText()`：错误码降级为经纬度，没有定位则显示「位置未获取」
- 「更换院徽」改为「更换 LOGO」，带缩略图、状态与「恢复默认」；默认 LOGO 改用应用图标
- `punchFingerprint()` 加入 LOGO 文件状态，换图后预览立即重建

## v1.5（2026-11-16）

`1.5 / versionCode 8` · 相册按日期分段、默认新→旧、分享入口。

- 网格改 `ListView`，数据编成「日期头 + 三列照片行」，逐行回收
- 日期头带「今天/昨天/11.13」与「周一 · 4 张」，右侧一键分享当天全部照片
- 顶部「分享」、看图页「分享」，统一走 `FileProvider` + `ACTION_SEND(_MULTIPLE)`

## v1.4（2026-11-13）

`1.4 / versionCode 7` · 相册工具栏美术、闪光灯常亮、成像算法调优。

- 工具栏改为空心描边章，7 处 `AlertDialog` 换墨底主题
- 闪光灯三档：关 / 开 / 常亮（`FLASH_MODE_TORCH`）
- 拍照请求补齐 `EDGE / NOISE_REDUCTION / SHADING / TONEMAP / COLOR_CORRECTION` 高质量档
- 补 `CONTROL_AF_REGIONS` / `CONTROL_AE_REGIONS`，变焦停止 260ms 后自动重新对焦
- 新增曝光补偿与色彩风格（`ColorMatrix` 挂在合成 Paint 上，原图仍是直出）

## v1.3（2026-11-13）

`1.3 / versionCode 6` · 视觉统一到「铅印海报」，启动与拍照提速，设置页重排 + 自动保存。

- 设计令牌：奶油纸 `#EDE3D0` / 墨黑 `#101013` / 砖红 `#A8352A` / 琥珀 `#D99B3C`
- 水印新增第 5 款「铅印海报」
- 设置页四页签并取消「保存并返回」，改为全页自动保存
- 冷启动 129–180ms → 115–140ms，`onCreate` 关键路径压到 9–15ms
- 合成合并为一次 `Canvas.drawBitmap(matrix)`，0.71s → 0.53s
- 相册缩略图 `convertView` 复用 + `LruCache` + 后台双线程解码

## v1.0 – v1.2（2026-11）

从上游 FileCamera 重构为原生实现的初始阶段：

- 启动即相机，移除 WebView 文件管理页
- 水印重写为原生 `PunchWatermark`（打卡 / 工程记录两套模板）
- 拍照二次确认页、GPS 缓存、原生相册、原生设置页
- 照片默认写 `DCIM/Camera`，支持自定义存储目录
