# Shadow

Shadow 是查看个人生活和投资信息的 Android 入口。可以从记录详情把具体内容带给 Losna，交代要处理的事，再回到来源核对结果。当前产品设计聚焦 Life、Foliant 和 Losna。完成交接后，所有 Android 能力统一在本仓维护和发布，各领域仓库维护服务端业务与接口。

首页「概览」可以直接称重、调整指标卡片和固定常用功能。点右上角「模块」进入账本、健康、饮食、投资、出行、资料、日常、采集或助手。放大镜可同时搜索功能和记录。底栏中央进入助手，右侧「我的」集中管理账号、资料库、外观与通知。

- **生活**可查看餐食、收支、行程、健康和资料原件。生活工作区沿用 Life 账号，已有手工更正、设备采集和本机队列。
- **投资**通过独立 OIDC 授权读取组合估值、估值日期、持仓与成交。可按证券名称、代码搜索，从成交详情把原记录交给助手。
- **助手**接收选中的记录、附件和文字，支持跟进事项、查看成果及从聊天卡片回访来源。可用操作由 Losna 的授权和领域能力决定。
- **本机资料**保存加密笔记和站点，可搜索、编辑、导入导出，也可收藏项目摘要。

## 开发

Android Kotlin / Compose，JDK 17、Android SDK 36。`app` 提供原生界面和本地加密存储，`bot-core` 提供协议与同步逻辑。生活界面和导航在 `app`，账号、队列与后台服务在 `life-runtime`，模型、数据库和设备协议在 `life/`。将 `ANDROID_HOME` 指向本机 SDK 后，单独检出本仓即可开发。

```sh
./gradlew :bot-core:test testDebugUnitTest :app:compileDebugKotlin :app:lintDebug
```

现有助手使用连接设置中的 Losna / DSH 模式。兼容 Shadow Product API v1 的独立网关可以使用自己的 HTTPS 接口根地址和网关令牌。实际地址、凭据和签名资料由使用者自行配置。

## 文档

- [Life 原生重做进度、数据承接与真机验收](docs/life-replacement.md)
- [个人信息入口、Agent 协作与实施顺序](docs/super-app-roadmap.md)
- [移动端可靠性设计与回归条件](docs/mobile-reliability.md)
- [原生项目页面与对话卡片](docs/native-project-cards.md)
- [个人生态、资料归属与助手网关接入](docs/personal-workspace.md)
- [设备会话、实时通知与伙伴音色](docs/bot-mobile-sessions-push-voice.md)
- [Bot / Agent 当前缺口核对](docs/bot-agent-current-audit.md)
- [浏览器接手与持续事项检索](docs/bot-browser-handoff.md)
- [手机持续事项与原工作接续](docs/bot-commitments.md)
- [手机成长手记与依据回查](docs/bot-growth-notebook.md)
- [Bot / Agent 缺口核对与事项检索](docs/bot-work-browser.md)

- [Bot 日常体验与逐项设计参考](docs/bot-everyday-experience.md)
- [历史搜索定位与前后文](docs/bot-history-context.md)
- [共享记忆检索与分页](docs/bot-memory-browser.md)
- [统一 OIDC 登录与接入边界](docs/bot-unified-login.md)

- [Bot 黑色界面与 Life 通用附件](docs/bot-dark-ui-and-attachments.md)

- [初期方案与实现顺序](docs/initial-bot-plan.md)
- [Bot / Agent 事项与成果迭代](docs/bot-agent-iteration.md)
- [协议与开发验证](docs/protocol-and-testing.md)
- [本轮交付与未完成项](docs/implementation-status.md)
