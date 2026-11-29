# 安全策略

## 报告问题

如果发现安全问题（例如导出路径穿越、临时文件泄漏、权限绕过），请**不要**直接开公开 Issue。

- 用 GitHub 的 [Private vulnerability reporting](https://github.com/quesdayita-lang/feibi-mark/security/advisories/new) 提交
- 或在邮件里说明：影响版本、复现步骤、可能的后果

会在 7 天内回复，修复后一起公开致谢（如果你愿意署名）。

## 支持范围

只维护最新发布版本。旧版本发现问题会提示升级，不单独发补丁。

## 已知的安全设计

- **不保存任何密钥到公共目录**：高德 Key 只写 `SharedPreferences`，卸载即失效
- **文件路径校验**：导出、移动、复制都会校验目标路径在允许的根目录内（见 `StoragePaths`）
- **FileProvider** 只对分享用的临时授权开放，不导出 Activity
- **签名证书不入库**：`keystore.properties` 与 `*.jks` 都在 `.gitignore` 中
