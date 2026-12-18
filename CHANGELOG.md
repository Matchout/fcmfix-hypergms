# 更新记录

发布标签用于标识经过选择的稳定构建，r 编号来自 GitHub Actions。下表保留原有开发版本名，编译结果和实测结论分别记录。

## 未发布 · 第三阶段

按系统服务、PowerKeeper 和统计拆分入口方法，按职责拆分上游补丁。构建时组装成同一个 Java 类。新增入口组装测试，构建与发布共用受保护文件清单。

拆出 Java 入口、状态卡片段、布局和上游补丁脚本，增加完整 app/src 摘要检查。保持 r47 生成结果和两个回退入口。详见[源码结构](docs/ARCHITECTURE.md)。

## v1.1.0 · r49 · 2026-12-19

[正式版](https://github.com/Matchout/fcmfix-hypergms/releases/tag/v1.1.0) · [主分支构建](https://github.com/Matchout/fcmfix-hypergms/actions/runs/50401509696)

- 合入下述 r47 系统侧性能改动，保留解冻顺序、广播临时豁免、白名单、作用域、上游版本及长期签名。versionCode 为 26111350。
- 新增 rollback-r47，保留 rollback-r46。两种模式均用新构建号签名，见[覆盖回退](docs/TROUBLESHOOTING.md#覆盖回退)。
- 真机反馈来自 r47。r49 通过构建和产物核验，尚未单独上机。

## 性能测试 · v009 / r47 · 2026-12-18

[测试提交](https://github.com/Matchout/fcmfix-hypergms/commit/e21bd75881bd6956c2676a3a79bd4e7afe7cecba) · [构建](https://github.com/Matchout/fcmfix-hypergms/actions/runs/50260692543)

- 普通广播跳过不必要的 UID 查询。复用最近一个匹配类的 intent 字段，减少系统侧重复日志和诊断广播。
- 系统侧统计改为按需合并写入。首次命中后约 10 秒写一次，空闲 60 秒后允许工作线程退出。
- 重启日志显示系统 12 组、省电 3 组。观察到清理进程后的 Firebase 广播拉起及通知入队。后续夜间息屏收信正常，功耗变化未经对照测试。

## v1.0.0 · v008 / r46 · 2026-12-18

[稳定源码](https://github.com/Matchout/fcmfix-hypergms/commit/adcca9be5e5cb57574d457a32d772fa6180ca8e3) · [原始构建](https://github.com/Matchout/fcmfix-hypergms/actions/runs/50259796183)

首次归档使用原始 r46 APK，保留内部版本名和 versionCode 26111347。采用固定上游、独立签名任务、同一长期证书。状态卡可查看两个进程的计数。列表晚绑定可恢复，配置提交失败时保留原勾选。安装范围维持 system 与 PowerKeeper。

| 构建 | 变更与证据 |
| --- | --- |
| r45 | 首次用长期密钥签名。与 r46 的包名和证书一致，版本号低一位。 |
| r41–r44 | 初始化并核验签名备份，修复二进制下载及工具输出兼容问题。没有可推荐安装的正式产物。 |
| r40 | GitHub 临时签名测试版。用户反馈正常收信，面板已显示 PowerKeeper 统计。该次私钥已销毁。 |
| r39 | 旧签名缓存未命中，GitHub 仅生成未签名构建。 |
| r38 | 配置读取、晚绑定、超时重试和提交失败处理，全选合并写入。 |
| r37 | 增加详细命中面板，停止不可见页面的状态刷新。 |
| r36 | 固定上游，加入关键源码和元数据校验。 |
| [r35](https://github.com/Matchout/fcmfix-hypergms/actions/runs/43457761673) · 2026-11-13 | v005，关闭两个高频方法的主动反优化，减少日志广播。用户长期反馈日常和夜间推送满意，另有一次历史断联，缺少功耗对照。 |

### 更早的维护记录

以下由历史记录整理，未逐版重新上机验证。r30 引入配置加载保护，r32 适配 HyperOS 4，r33 移除 GMS 作用域，r34 在广播检查返回前尝试解冻目标 UID。r35 的上游版本根据历史时间线推定，r36 起工作流明确锁定提交。
