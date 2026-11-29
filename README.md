# 菲比印记 · 巡检水印相机

一款给现场巡检用的 Android 水印相机：开盖即拍、水印可自定义、照片按日期归档，并且和系统相册双向同步。
纯原生 Java 实现，无广告、无账号、不联网也能拍。

[![License: MIT](https://img.shields.io/badge/License-MIT-101013.svg)](./LICENSE)
[![minSdk](https://img.shields.io/badge/minSdk-29%20(Android%2010)-2C3E50.svg)](#环境要求)
[![Build](https://github.com/quesdayita-lang/feibi-mark/actions/workflows/android.yml/badge.svg)](https://github.com/quesdayita-lang/feibi-mark/actions/workflows/android.yml)
[![Release](https://img.shields.io/github/v/release/quesdayita-lang/feibi-mark?color=8C3B2E)](https://github.com/quesdayita-lang/feibi-mark/releases/latest)

**[下载 APK v1.14](https://github.com/quesdayita-lang/feibi-mark/releases/latest)** · Android 10 及以上 · 免费无广告

![相机页](docs/screenshots/camera.png)

## 功能

### 相机

- **Camera2** 管线，启动即相机，冷启动 115–140ms（测试机 a8b2ddd5）
- 画幅 16:9 / 4:3 / 1:1，前后摄切换，触摸对焦
- 变焦三档 **0.5x / 1x / 2x**，右下角三枚方章；设备不支持 0.5x 时自动夹到最小可用倍数
- 闪光灯两档（关 / 开），录像可用常亮当补光
- 曝光补偿 −2 ~ +2 EV 实时生效，色彩风格 标准 / 鲜艳 / 柔和 只作用于成片
- 录像 1080p / 720p，**边录边把水印烧进 MP4**，输出标准 MP4
- 低配机模式：水印刷新降到 2 秒、JPEG 质量 85、录像默认 720p

### 拍照两段式：先看片，再合成

按下快门只做一次 1440px 采样解码，在小图上画水印出预览，**点「保存」才**对原始 JPEG 做全尺寸合成、
写 EXIF、写相册、入库。点「重拍」直接删临时文件，不产生任何合成开销。

| 阶段 | 耗时（2304×4096） |
| --- | --- |
| 快门 → 确认页 | 311–514ms |
| 点击保存后的全尺寸合成 | 180–292ms |

水印时间**锁定在快门瞬间**，20:34 拍照、20:35 保存，成片仍是 20:34。

### 水印

五套模板，点缩略图即时生效：**打卡 · 工程记录 · 极简 · 台账 · 铅印海报**。

- 打卡块文字、落款、标题、工作内容、责任单位、记录人（姓名 / 工号）均可配置，留空则整行不画
- **自定义位置**：直接手打地点文字，不必等高德/GPS 解析；清空即恢复自动定位
- 地址满 **18 字自动折行**，长地址不会拉成一条线
- LOGO 可替换，并支持**一键抠白底 / 抠黑底**（四边泛洪，不会挖掉图案内部的白）
- 相机页可长按水印拖动位置、双指缩放

<p align="center">
  <img src="docs/screenshots/watermark.png" width="72%" alt="水印细节：地址 18 字折行" />
</p>

### 相册

- 按日期分段（今天 / 昨天 / 11.13），默认新 → 旧，文件夹永远排在最前
- 多选：点选、**长按后滑动批量选**、**全选**（只选文件不选文件夹，避免误删整天）
- 删除 / 移动 / 复制 / 分享 / 导出 / 导入 / 重命名 / 排序
- 看图支持**双指放大**（上限 5×）、双击放大、拖动平移
- **与系统相册双向同步**：手机相册里删掉的照片，档案页对账时同步消失；反之亦然

### 定位与地址

![高德 Key 设置](docs/screenshots/amap-key.png)

- 坐标来自 Android `LocationManager`（GPS + 网络），**不需要任何 Key**
- 地址来自高德 Web 服务逆地理编码，**Key 可选**：不填就显示经纬度，填了自动升级成详细地址
- 信号弱时沿用上一次有效位置与地址（本地缓存）
- Key 支持粘贴导入（自动从剪贴板里抠出 32 位串），首次启动有一次性引导

### 设置

原生设置页四个页签，**全页自动保存**（开关即时写入，输入框 400ms 防抖，切页前落盘）：

| 页签 | 内容 |
| --- | --- |
| 01 拍摄 | 快门声、无水印原图、照片/录像水印开关、日期分文件夹、画幅、录像画质、曝光、色彩、低配模式 |
| 02 水印 | 模板、文字、位置、记录人、大小与 LOGO、工程记录字段 |
| 03 存储 | 照片目录（SAF 任选）、测试写入、配置目录切换 |
| 04 系统 | 高德 Key、关于 |

## 环境要求

- Android 10（API 29）及以上
- 构建：JDK 17+（推荐 21）、Android SDK Platform 34、Gradle 9.x（wrapper 自带）

## 构建

```bash
git clone https://github.com/quesdayita-lang/feibi-mark.git
cd feibi-mark
./gradlew assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

国内网络建议加镜像参数，首次同步会快很多：

```bash
./gradlew assembleDebug -PcnMirrors
```

出正式包需要自己的签名证书，在仓库根目录新建 `keystore.properties`（已在 `.gitignore` 中）：

```properties
storeFile=keystore/release.jks
storePassword=你的密码
keyAlias=你的别名
keyPassword=你的密码
```

没有这个文件时，`assembleRelease` 会自动回退用 debug 证书签名，方便直接试包。
更多细节见 [docs/BUILD.md](docs/BUILD.md)。

## 使用高德 Key（可选）

1. 在[高德开放平台](https://console.amap.com/dev/key/app)申请 **Web 服务** 类型的 Key（不绑包名、不绑 SHA1）
2. 打开 App → **设置 → 系统 → 高德 Key**，点「粘贴导入」或直接填写
3. 相机页首次启动会检查，没有 Key 时才弹一次引导

不填也能正常拍照，水印地址会显示经纬度。

## 隐私

- 照片、水印配置、Key 全部保存在本机，不上传任何服务器
- 唯一的外部请求是高德逆地理编码（仅在填了 Key 且需要地址时）
- 权限用途见 [docs/PRIVACY.md](docs/PRIVACY.md)

## 技术栈

| 类别 | 选型 |
| --- | --- |
| 语言 | Java 17 |
| 最低 / 目标 SDK | 29 / 34 |
| 相机 | Camera2 + GLSurfaceView |
| 视频封装 | MediaCodec + AndroidX Media3 Muxer |
| 图像 | 原生 Canvas / Bitmap，ExifInterface 读写 |
| 构建 | AGP 9.2.1 / Gradle 9.4.1 |

架构与关键实现见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 项目结构

```
.
├── app/
│   └── src/main/
│       ├── java/com/filecamera/apk/
│       │   ├── CameraActivity.java        # 相机主页面（预览、快门、确认页、定位）
│       │   ├── SettingsActivity.java      # 设置页（四页签，纯代码构建 UI）
│       │   ├── AlbumActivity.java         # 相册（分段、多选、拖选、看图）
│       │   ├── Camera2Controller.java     # Camera2 封装（预览、拍照、录像、对焦）
│       │   ├── PunchWatermark.java        # 水印绘制（5 套模板）
│       │   ├── GallerySync.java           # 内部文件 ↔ 系统相册 双向同步
│       │   ├── GaodeApi.java              # 高德逆地理 / 天气 / 坐标转换
│       │   └── ...
│       ├── res/                           # 布局、配色、图标
│       └── assets/config/                 # 默认水印配置
├── docs/                                  # 构建、架构、隐私、截图
└── .github/workflows/                     # CI
```

## 版本

当前 **1.14（versionCode 17）**，完整记录见 [CHANGELOG.md](CHANGELOG.md)。

## 参与贡献

欢迎提 Issue 和 PR，先读一下 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 致谢

本项目衍生自 [巡查相机 FileCamera](https://gitee.com/zjywchenhui/filecamera)（MIT），
保留了它的相机管线思路与部分基础模块，界面与业务逻辑做了大幅重写。详见 [NOTICE.md](NOTICE.md)。

## 许可证

[MIT License](./LICENSE) © 2025 zjywchenhui · © 2026 菲比印记 contributors
