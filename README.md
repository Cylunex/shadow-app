# Shadow

Shadow 是个人生态的 Android 入口。打开应用即可访问常用服务、整理自己的资料，再把选定的内容带给助手。当前助手默认连接 Losna / DSH。

- **生态**可以打开已安装的 Life、Media、Link，以及自己收藏的网站。连接支持项目目录的服务后，可以查看项目，并从已授权的生活、投资、阅读和影视项目读取近期记录。
- **资料**保存本机加密笔记和站点，支持检索、编辑、JSON 导入与导出。系统分享的文字、选中的项目记录和聊天消息都能收进资料库。尚未连接助手时也可以使用。
- **助手**沿用已有伙伴、人格、聊天、记忆与事项。选中资料后可指定伙伴，编辑草稿并发送。既有的附件、语音、设备会话与通知按连接能力提供。

## 开发

Android Kotlin / Compose；JDK 17、Android SDK 36。`app` 提供原生界面和本地加密存储，`bot-core` 提供独立可测的协议与同步逻辑。

```sh
./gradlew :bot-core:test :app:testDebugUnitTest :app:compileDebugKotlin :app:lintDebug
```

现有助手使用连接设置中的 Losna / DSH 模式。兼容 Shadow Product API v1 的独立网关可以使用自己的 HTTPS 接口根地址和网关令牌。实际地址、凭据和签名资料由使用者自行配置。

## 文档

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
