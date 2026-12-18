# FCMFix × HyperGMS

为国行 HyperOS 维护的 LSPosed 模块。基于 [kooritea/fcmfix](https://github.com/kooritea/fcmfix)，把应用白名单、Google Play 服务的系统策略适配和本机推送观测放在同一个 APK 里。

**[下载稳定版 APK](https://github.com/Matchout/fcmfix-hypergms/releases/latest)** · [更新记录](CHANGELOG.md) · [兼容性](docs/COMPATIBILITY.md) · [回退与排障](docs/TROUBLESHOOTING.md)

| 版本 | 适用情况 |
| --- | --- |
| [v1.1.0 · r49](https://github.com/Matchout/fcmfix-hypergms/releases/tag/v1.1.0) | 推荐。合入 r47 性能优化，可从长期签名的 r46、r47 覆盖升级。 |
| [v1.0.0 · r46](https://github.com/Matchout/fcmfix-hypergms/releases/tag/v1.0.0) | 上一稳定版。已安装新版请用 rollback-r46 回退。 |
| [r47 · 实测基线](https://github.com/Matchout/fcmfix-hypergms/actions/runs/50260692543) | 夜间实测正常。已装 r47 可继续使用。后续版本可用 rollback-r47 恢复此实现。 |

## 安装与升级

1. 确认设备已有可用的 Google Play 服务和 LSPosed。先记录当前白名单、开关和作用域，确认能在模块异常时从管理器停用它。
2. 在 Releases 的 Assets 中选取以 `.apk` 结尾的文件。Actions 自测包请选择名称以 `-signed` 结尾的压缩包，解压后安装。不要使用 `unsigned-input`。
3. 在 LSPosed 启用模块，只勾选 **系统框架**（`system`）和 **电量和性能**（`com.miui.powerkeeper`），重启。
4. 打开模块，等列表加载完成，勾选需要接收推送的应用。重新打开确认设置仍在。选择一个应用清理后台，再发一条带时间的测试消息。

包名为 `com.kooritea.fcmfix`。r45 起本仓库使用同一长期证书。旧版 r35、临时签名 r40 和其他来源的同包名 APK 可能需要先备份设置再卸载。若已装版本号更高，使用[覆盖回退](docs/TROUBLESHOOTING.md#覆盖回退)，不要先卸载。Android 安装成功后仍需重启，让系统进程加载新代码。

长期签名证书 SHA-256（每个 APK 自身的文件摘要见对应 Release）

```text
485d1f5a3ce9a6740427fd6502b59cef372cb9584e07cfd1854b4712978d00e2
```

## 读懂状态卡

点击状态卡查看最近保存的统计。目标 HyperOS 4 上的注册参考值是系统 12 组、省电 3 组。注册数不代表每个方法都已触发。C2DM 计数只说明系统观测到了广播，最终以目标应用收到消息为准。

本模块运行在系统进程，部分策略影响范围超出应用白名单。系统升级前请保留可用的恢复方式。没有对所有 ROM、深度休眠或网络条件作出送达保证。

## 源码导航

| 目录 | 内容 |
| --- | --- |
| [module](module/) | 入口模板、[系统 Hook](module/system/)、[省电策略](module/powerkeeper/)、[统计](module/status/)与状态卡 |
| [patches](patches/) | 上游补丁和 Java 组装，执行顺序见 [patch.py](patches/patch.py) |
| [resources](resources/layout/) | 页面和应用列表布局 |
| [scripts](scripts/) · [baselines](baselines/) · [tests](tests/) | 注册、回退、源码摘要和自动化测试 |
| [docs](docs/) · [releases](releases/) | 维护文档、发布说明和稳定版清单 |

## 维护入口

- [源码结构](docs/ARCHITECTURE.md) · [Hook 档案与历史取舍](docs/HOOKS.md) · [真机测试](docs/TESTING.md)
- [编译、发布和签名恢复](docs/RELEASING.md) · [协作规范](AGENTS.md)
- [固定的上游提交](https://github.com/kooritea/fcmfix/tree/e5ba88a668b4b4999bbbd39eefd9236749ed2370) · [上游 MIT 许可](docs/LICENSE-fcmfix.txt)

上游许可只说明所引用的上游代码，未替其他来源内容另行授予许可。请勿在公开 Issue 上传完整 LSPosed 日志、配置数据库、通知正文或签名材料。
