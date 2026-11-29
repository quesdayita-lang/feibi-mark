# 构建说明

## 环境

| 项 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 17+，推荐 21 | AGP 9.x 要求 JDK 17 以上；`gradle.properties` 里关闭了 Gradle 自动下载 JDK |
| Android SDK Platform | 34 | `compileSdk = 34` |
| Build Tools | 34.0.0 | 由 SDK Manager 安装 |
| Gradle | 9.4.1 | wrapper 自带，首次构建会下载 |

## 常用命令

```bash
# Debug 包（不混淆，崩溃堆栈可读）
./gradlew assembleDebug

# Release 包（R8 混淆 + 资源压缩）
./gradlew assembleRelease

# 只做编译检查
./gradlew compileDebugJavaWithJavac
```

产物：

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release.apk`

## 国内网络

默认走 `google()` / `mavenCentral()`，海外和 CI 环境最快。国内首次同步常常只有几十 KB/s，加参数切阿里云镜像：

```bash
./gradlew assembleDebug -PcnMirrors
```

也可以把参数写进 `~/.gradle/gradle.properties`：

```properties
cnMirrors=true
```

## 指定 JDK

Gradle 找不到合适的 JDK 时，在 `~/.gradle/gradle.properties` 里写死：

```properties
org.gradle.java.home=C:\\Program Files\\Java\\jdk-21
```

命令行临时指定：

```bash
JAVA_HOME=/path/to/jdk-21 ./gradlew assembleDebug
```

## 签名

仓库**不包含任何证书**。要出可以覆盖安装的正式包，在仓库根目录建 `keystore.properties`：

```properties
storeFile=keystore/release.jks
storePassword=******
keyAlias=release
keyPassword=******
```

- `storeFile` 相对仓库根目录
- 没有这个文件时，`assembleRelease` 自动回退 debug 证书（`signingConfigs.debug`），
  包能装能测，但不能上架、也不能覆盖别人签名的包

生成新证书：

```bash
keytool -genkeypair -v -keystore keystore/release.jks -alias release \
  -keyalg RSA -keysize 2048 -validity 10000
```

## 在 GitHub Actions 上签名

CI 默认只构建 debug 包。需要发布 APK 时，把证书转成 base64 存进 Secrets：

```bash
base64 -w0 keystore/release.jks > keystore.b64
```

在仓库 Secrets 里配置 `KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`，
工作流会还原证书并写入 `keystore.properties`。具体步骤见 `.github/workflows/android.yml` 里的注释。

## 常见问题

**`Could not find com.android.tools.build:gradle:9.2.1`**
依赖没下全。加了 `--offline` 但缓存里没有对应仓库的副本时会这样，去掉 `--offline` 重跑，或者加 `-PcnMirrors`。

**`The pluginManagement {} block must appear before any other statements`**
`settings.gradle` 里 `pluginManagement {}` 必须是第一条语句（注释可以），前面不能有 `def` 或 `import`。

**arm64 Linux 上 `aapt2` 报错**
`gradle.properties` 里放开这一行，指向本机 arm64 版 aapt2：

```properties
android.aapt2FromMavenOverride=/usr/lib/android-sdk/build-tools/34.0.0/aapt2
```

**Windows 中文路径构建失败**
把工程放到纯英文路径下再构建；`aapt2` 对非 ASCII 路径支持不稳定。
