# 隐私说明

## 一句话

照片、配置、密钥都留在你自己的手机上。App 不上传任何数据，也不需要注册账号。

## 数据去哪了

| 数据 | 存放位置 | 是否外传 |
| --- | --- | --- |
| 拍摄的照片 / 视频 | 默认应用私有目录，可在设置里改为任意 SAF 目录；开启「同步相册」时另写一份到 `DCIM/Camera` | 否 |
| 相册索引 | 应用内 SQLite | 否 |
| 水印配置、LOGO | 应用私有目录（`punch.json` / `dsh_logo.png`） | 否 |
| 高德 Key | `SharedPreferences`，不写公共目录 | 否（只用于向高德发请求） |
| 定位坐标 | 仅内存与本地缓存，写入照片 EXIF | 否 |

## 唯一的外部请求

**高德逆地理编码**（`restapi.amap.com/v3/geocode/regeo`），只在你填了 Key、且水印需要显示地址时发起，
内容是你的坐标与 Key。请求由高德处理，适用[高德开放平台隐私政策](https://lbs.amap.com/pages/privacy/)。
不填 Key 时 App 完全不联网也能正常拍照，水印地址显示经纬度。

App 内没有统计 SDK、没有崩溃上报、没有广告。

## 权限用途

| 权限 | 用途 | 不授权的后果 |
| --- | --- | --- |
| `CAMERA` | 拍照、录像 | 无法使用核心功能 |
| `RECORD_AUDIO` | 录像收音 | 录像无声音 |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | 获取坐标，用于水印地址与照片 EXIF | 水印无法显示地址，可用「自定义位置」手填 |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 高德逆地理请求 | 无地址，其余功能正常 |
| `WRITE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE` | 同步系统相册（仅 Android 10 需要） | 照片只存在应用内 |
| `MANAGE_EXTERNAL_STORAGE`（所有文件访问） | **仅在把配置目录切到共享目录 `Download/DSH-Go` 时才会申请** | 用默认应用专属目录时不会打扰你 |
| `VIBRATE` | 按键与快门反馈 | 无震动反馈 |
| `POST_NOTIFICATIONS` | 后台保存进度提示 | 无进度提示 |
| `WAKE_LOCK` / `FOREGROUND_SERVICE` | 录像期间保持屏幕与进程 | 长时间录像可能被系统回收 |

> 说明：`MANAGE_EXTERNAL_STORAGE` 属于应用商店的重点审核权限。本项目默认配置目录在应用私有空间，
> 不需要该权限；如果计划上架 Google Play，建议直接移除共享目录模式后再提交。

## 删除数据

- 卸载 App 会删除应用私有目录内的全部照片与配置
- 已同步到系统相册的照片需要在手机相册里单独删除（App 内的删除会同步删除，除非你清过数据导致连线丢失）

## 儿童

本应用面向现场作业人员，不收集任何个人信息，也不针对儿童设计。
