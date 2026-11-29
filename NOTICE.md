# 署名与来源说明

## 上游项目

本项目衍生自 **巡查相机 FileCamera**：

- 仓库：https://gitee.com/zjywchenhui/filecamera
- 作者：zjywchenhui
- 许可证：MIT License

上游采用 WebView + Java 混合架构，提供相机、水印、文件夹管理、路线桩号、二维码导航等功能。
本项目保留了它的相机管线思路与部分基础模块，界面与业务逻辑做了大幅重写，详见下方差异说明。

根据 MIT 许可证要求，`LICENSE` 文件中同时保留了上游的版权声明。

## 本项目相对上游的主要改动

| 维度 | 上游 FileCamera | 本项目 |
| --- | --- | --- |
| 架构 | WebView + H5 + JS 桥 | 纯原生 Java（3 个 Activity） |
| 启动页 | 文件管理（H5） | 直接进相机 |
| 水印 | 配置驱动，JS 侧渲染 | 原生 Canvas 绘制，5 套模板 |
| 相册 | H5 文件管理器 | 原生 `AlbumActivity`，按日期分段 |
| 设置 | H5 页面 | 原生 `SettingsActivity`，四页签 + 自动保存 |
| 二维码 / 路线桩号 / 服务端同步 | 有 | 已移除 |
| 定位 | 系统定位 | 系统定位 + 高德逆地理（Key 可选） |

## 第三方组件

| 组件 | 版本 | 许可证 |
| --- | --- | --- |
| AndroidX AppCompat | 1.6.1 | Apache-2.0 |
| Material Components | 1.11.0 | Apache-2.0 |
| AndroidX ConstraintLayout | 2.1.4 | Apache-2.0 |
| AndroidX ExifInterface | 1.3.7 | Apache-2.0 |
| AndroidX DocumentFile | 1.0.1 | Apache-2.0 |
| AndroidX Media3（muxer / container） | 1.4.1 | Apache-2.0 |

应用图标 `ic_app_fb` 由本项目自行绘制，随项目按 MIT 许可发布。

## 地理位置服务

地址解析使用高德开放平台 Web 服务 API（`restapi.amap.com`）。
使用者需自行申请 Key，并遵守[高德开放平台服务条款](https://lbs.amap.com/)。本项目不附带任何 Key。
