# FlowDownload 变更记录

## 1.0.0（本地候选版本）

- 核心库包名和 Maven group 使用 `com.kairowan.flowdownload`，最低 API 26，编译 SDK 36。新增可选的 `flowdownload-compose` 和示例应用。
- 下载任务支持快捷目录、配置 DSL、等待结果、进度估算、批量进度、动态并发、定时、限速、镜像和分片校验。
- 修复旧任务清理新文件、临时文件冲突、缺少校验器的错误续传、自动退避期间提前返回失败，以及 MediaStore 空占位文件误判。
- Room 升级到 v8，保留旧任务的断点路径，记录提交摘要和遗留分片。历史记录无法验证归属时保留最终文件。
- 自动重试与手动重试次数分开，支持 Retry-After。新增按页查询、过期清理、脱敏日志和同源链接刷新。
- 加入公开 API 基线、Dokka、可选 PGP 签名、本地 Maven 仓库和多版本 Android CI。升级及能力限制见 [README](README.md)。
