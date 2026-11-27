# Shadow

Shadow 是个人生态的 Android 入口。打开应用即可访问常用服务、整理自己的资料，再把选定的内容带给助手。当前助手默认连接 Losna / DSH。

- **生态**首页的「进入生活」打开完整的原生 Life，沿用原来的今日、时间线、各模块及编辑器。「快速记录」直接打开记录面板，「全部服务」可以查找功能。Life 使用自己的账号和数据接口。首页的近期记录还能进入餐食、体重趋势、书架、片库和成交详情。
- **资料**保存本机加密笔记和站点，支持检索、编辑、JSON 导入与导出。系统分享的文字、选中的项目记录和聊天消息都能收进资料库。尚未连接助手时也可以使用。
- **助手**支持收发项目卡片。你和伙伴可以围绕同一顿午餐、一本书或一张体重趋势图讨论，从聊天记录点回原页。附件、语音、设备会话与通知按连接能力提供。

## 开发

Android Kotlin / Compose，JDK 17、Android SDK 36。`app` 提供原生界面和本地加密存储，`bot-core` 提供协议与同步逻辑。Life 作为固定版本的源码子模块参与 Gradle 构建。将 `ANDROID_HOME` 指向本机 SDK，供两个构建共同使用。

```sh
git submodule update --init integrations/shadow-life
./gradlew :bot-core:test :app:testDebugUnitTest :app:compileDebugKotlin :app:lintDebug
```

现有助手使用连接设置中的 Losna / DSH 模式。兼容 Shadow Product API v1 的独立网关可以使用自己的 HTTPS 接口根地址和网关令牌。实际地址、凭据和签名资料由使用者自行配置。

## 文档

- [完整 Life 工作区、数据承接与真机验收](docs/life-replacement.md)
- [超级 App 各项目范围与实施顺序](docs/super-app-roadmap.md)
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
