# 架构说明

## 总体

纯原生 Java，没有 WebView 层参与界面。三个 Activity 组成全部用户可见页面：

| 页面 | 类 | 职责 |
| --- | --- | --- |
| 相机 | `CameraActivity` | 预览、快门、确认页、定位与水印预览 |
| 设置 | `SettingsActivity` | 四个页签，纯代码构建 UI，全页自动保存 |
| 相册 | `AlbumActivity` | 日期分段、多选、看图、文件操作 |

`CameraActivity` 是 `LAUNCHER`，启动直接进相机，没有首页。

## 相机管线

```
Camera2 设备
   ├─ 预览  → SurfaceTexture → Camera2GlRenderer（GL 渲染）
   ├─ 拍照  → ImageReader(JPEG) → 临时文件 → 两段式处理
   └─ 录像  → MediaCodec(H.264/AAC) → Camera2MuxerSink(Media3 Muxer) → MP4
```

`Camera2Controller` 封装设备打开、会话创建、对焦/测光区域、变焦、闪光灯、曝光补偿。
拍照请求会把 `EDGE / NOISE_REDUCTION / SHADING / TONEMAP / COLOR_CORRECTION` 全部设为 `HIGH_QUALITY`
（低配模式退回 `FAST`），并下发 `CONTROL_AF_REGIONS` / `CONTROL_AE_REGIONS`，避免拍边缘目标虚焦。

### 拍照两段式

```
按下快门
  └─ photoExecutor 后台线程
       ├─ 采样解码 1440px（足够看清构图与文字）
       ├─ 旋转 / 镜像 / 调色（ColorMatrix 挂在 Paint 上）
       ├─ 在小图上画一遍水印
       └─ 主线程弹确认页    ← 311–514ms

点「保存」
  └─ photoExecutor 后台线程
       ├─ 全尺寸解码原始 JPEG
       ├─ 旋转 / 镜像 / 调色 / 烤水印（时间用 captureTimeMs）
       ├─ 写 EXIF
       ├─ 备份原图（可选，先复制未烤水印的文件）
       ├─ 写系统相册（MediaStore）
       └─ 入库（SQLite）+ GallerySync 记连线   ← 180–292ms

点「重拍」
  └─ 直接删临时文件，不做任何合成
```

关键点：**合成只发生一次**（保存时），确认页看到的水印是同一套绘制代码在小图上的预演，
所以「所见即所得」但不付出全尺寸开销。水印时间通过 `CapturedState.captureTimeMs`
经 `ThreadLocal` 传给 `PunchWatermark`，不会跟着保存时刻漂移。

## 水印绘制

`PunchWatermark` 用原生 `Canvas` 画 5 套模板：打卡、工程记录、极简、台账、铅印海报。
输入是照片尺寸 + 地址 / 时间 / 打卡文字 / 工程字段 / 记录人 / LOGO，输出直接画在传入的 `Bitmap` 上。

- 地址折行：`wrapAllAddress()`，一行最多 18 字，同时受卡片宽度约束
- LOGO：`decodeLogo()` 依次尝试 显式文件 → 自定义 `dsh_logo.png` → 配置默认 asset → `ROOT/logo.png` → 应用图标
- 抠底：`LogoProcessor` 从四条边向内泛洪，距离 ≤26 全透明、26–72 线性降 alpha、>72 停止；
  三处 `setHasAlpha(true)` 缺一不可，否则透明通道不被写入
- 相机页预览用同一套代码画到 `PunchWatermarkView` 上，长按可拖动、双指可缩放

## 相册

`AlbumActivity` 用 `ListView` 承载「日期头 + 三列照片行」的扁平行结构，逐行回收；
缩略图 `convertView` 复用 + `LruCache` + 后台双线程解码。

多选有三条路径，都绕开了 `ListView` 的坑：

- 点选：普通 `onItemClick`
- 拖选：长按起手决定本轮是「选」还是「取消」，`dispatchTouchEvent` 期间直接吃掉 MOVE 交给 `dragTo()`，
  坐标用 `ev.getX()/getY()`；不能 `notifyDataSetChanged()`，否则手指按着的格子被摘掉、手势 CANCEL
- 全选：只挑文件不挑文件夹

看图用 `ZoomImageView`（`ScaleType.MATRIX`）：捏合 5×、双击 2.5×、拖动 + `fixBounds()` 回弹，
单击走 `onSingleTapConfirmed`，避免第一下就把查看页关掉。

## 与系统相册的同步

拍照会落两份：一份进系统相册（`DCIM/Camera`，给别的 App 看），一份进应用私有目录（给档案页看）。
`GallerySync` 维护 `files/gallery_mirror.json`：

```json
[{ "n": "内部文件名", "u": "content://media/external/images/media/12345", "d": "显示名" }]
```

| 场景 | 处理 |
| --- | --- |
| 拍照且同步成功 | `remember()` 记连线 |
| 档案页删除 | `deletePublic()` 先删相册记录，再删本地 |
| 档案页重命名 | `renameEntry()` 同步改连线 |
| 打开档案页 | `reconcile()` 对账：相册里没了的删本地，本地没了的删相册 |

判断「相册里还在不在」先查 Uri，失效时按 `DISPLAY_NAME` 兜底（防媒体库重扫换 id），
API 30+ 还会读 `IS_TRASHED`。删不掉的记录（非本 App 创建）走 `MediaStore.createDeleteRequest` 让用户确认。

升级前拍的历史照片没有连线，靠 `backfill()` 用「原始文件名 + 大小」回填；
补不上的**不自动删**，改为进入页面时询问一次（危险操作按钮放左边）。

## 定位与地址

```
LocationManager (GPS + NETWORK)
   └─ 坐标（WGS84）
        ├─ 高德 GeocodeService 逆地理（可选，需 Key）→ 地址文字
        └─ 无 Key / 失败 → 经纬度文本（friendlyText 降级）
```

- 没有定位时沿用上一次有效坐标与地址（`loadLocationCache` / `saveLocationCache`）
- 设置里的「自定义位置」优先级最高，填了就完全跳过逆地理请求
- `GaodeApi` 内联了 WGS84 → GCJ02 的坐标转换，不依赖高德 SDK

## 数据存储

| 数据 | 位置 |
| --- | --- |
| 照片/视频 | 应用私有目录（可在设置里改到任意 SAF 目录） |
| 相册索引 | SQLite（`DatabaseHelper`） |
| 水印配置 | `files/punch.json`、`files/logo.png` |
| 偏好 | `SharedPreferences`（`CameraPrefs` 统一封装） |
| 相册连线 | `files/gallery_mirror.json` |
