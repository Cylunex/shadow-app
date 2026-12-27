# 协议与开发验证

2026-11-06 增量：当前 0.12.0（22）已构建并沿用原签名覆盖安装，服务端累计增量已部署；原 0.7.x 记录作为历史保留。新增能力与验证见[日常体验设计](bot-everyday-experience.md)、[人格卡文件](bot-persona-files.md)、[历史定位](bot-history-context.md)、[统一登录](bot-unified-login.md)与[记忆检索](bot-memory-browser.md)。

## 工程

- 编译使用 JDK 17，应用的 Robolectric 测试使用 JDK 21。Gradle Wrapper 9.9.4，AGP 9.5.3，Kotlin / Compose 编译插件 2.5.0。应用编译使用 SDK 37.1，库模块使用 SDK 37.0，应用 targetSdk 37、minSdk 29。跨模块依赖版本统一维护在 `gradle/libs.versions.toml`。
- 在 Android 17 及以上使用局域网助手时，从连接页面按需授权访问局域网。通过公网登录无需此权限。
- `local.properties` 保存本机 SDK 路径，已忽略。助手地址在连接设置中输入。内嵌 Life 的域服务、登录回调及可选设备能力使用独立的私有构建配置。[Life 配置与验收](life-replacement.md)
- `app` 使用系统 `org.json`；纯 JVM `bot-core` 测试使用固定版本依赖，避免把重复的平台 JSON 类打入应用。
- 保留应用 ID `com.shadow.app`、提升源码 versionCode。0.7.0（15）已在仓库外使用原发布签名签署并完成真机首次安装，签名与上一包一致；私钥、签名参数和 APK 由工作区 operations 管理，未写入源码。0.12.0 已验证覆盖升级、原登录保留和进程重启后的会话恢复。

2026-11-06 后续源码 0.13.0（23）增加[事项检索](bot-work-browser.md)，未部署或构建安装包。

后续源码 0.14.0（24）增加[成长手记](bot-growth-notebook.md)：`GET growth?entryId=…&ifRevision=…`，`growthSnapshots` 开启有效投影的条件读取，旧 `growth` 服务按完整响应兼容。没有新增写入端点；本增量同样未部署或构建安装包。

后续源码 0.16.0（26）新增 `browserHandoff` / `GET browser-sessions` / `POST browser/<id>` 与 `commitmentBrowse` / `GET commitment-page`。浏览器输入及截图不进入状态文件或待发队列，未知操作不自动重放；持续事项旧接口保持兼容。协议、敏感数据边界与 83 + 37 项验证见[浏览器接手与检索](bot-browser-handoff.md)。本批未部署或构建安装包。

后续源码 0.15.0（25）增加[持续事项管理](bot-commitments.md)，通过 `commitmentDetails` 与 `GET commitments` 条件读取当前伙伴的有效委托，动作沿用 `POST commands` 和原编号／版本。旧服务保留聊天入口，未部署或构建安装包。

## 加密存储兼容性

应用通过 `life:data` 的 `EncryptedStorage` 使用 `dev.spght:encryptedprefs-core`。账号、设备同步、体脂秤、离线缓存和交接草稿继续使用原有偏好文件、Android Keystore 别名和 Tink 密钥集。流式附件仍以文件名作为关联数据，写入临时目录并原子移动时必须保留文件名。助手会话、私人文件和早期附件沿用原有 AES-GCM 格式。

升级时直接读取原密文，不批量改写。发现非空偏好文件缺少密钥集、原密钥不可用或已有流式附件但密钥集丢失时，保留原件并报错。不要用清空偏好或重新生成密钥的方式恢复旧数据。跨设备拷贝文件无法替代原设备的密钥。

`StorageCompatibilityTest` 仅用内存密钥库代替设备硬件，以合成数据验证 AndroidX JetSec 1.1.0 与当前实现双向读写。原 AndroidX 库只用于单元测试。真机升级验收需使用相同签名覆盖安装，保留应用数据，核对账号切换、旧草稿预览、编辑后重启和退出登录。

## 已接入的 Product v1

设 DSH 根地址为 `https://example.com/dsh/`。统一 OIDC 登录和兼容口令连接并存，详情见[统一登录](bot-unified-login.md)。兼容登录请求为根地址加 `token` 参数，接收既有 DSH 签名 Cookie；不跟随跳转，不调用新账户接口。接口前缀为该根地址下 `losna/agent/api/`。

| 方法与路径 | 用途 |
| --- | --- |
| GET auth/native/config | 同一 Host／Origin 下公开的原生 OIDC 参数，不含本人绑定值 |
| GET auth/me | 已验证的 OIDC 身份；需要原生 bearer |
| GET handshake | 协议版本、代次、能力、联系人与会话 ID |
| GET snapshot?entryId=… | 最近 200 条消息和真实事项状态；entryWorks 按入口先过滤再取最近 100 项 |
| GET history?entryId=…&before=…&query=… | 按入口和 memory epoch 分页／搜索有效历史 |
| GET message-context?entryId=…&id=…&role=…&epoch=… | 定位可见原消息，before／after 双向分页；详见历史定位说明 |
| GET live?entryId=… | 当前临时生成正文，非正式聊天记录 |
| GET artifact-content/{id}?entryId=… | 校验入口、来源和快照的原件下载 |
| GET memory/{id} | 有效记忆、当前版本和来源片段 |
| POST contact | 联系人归档／恢复与版本检查 |
| GET inbox | 各伙伴最近可见消息与在办事项数量 |
| GET work-page?entryId=…&query=…&status=…&before=… | 当前伙伴全部有效事项检索／状态筛选／分页，支持 ifRevision 条件读取；旧 GET works 保留原语义 |
| GET work-detail/{id}?entryId=… | 事项计划、结果、执行记录、成果与当前允许操作 |
| GET artifact-text/{id}?entryId=… | 原成果快照的只读文本预览 |
| GET events?after=… | 失效通知与游标；有变化后回读快照 |
| POST commands | 消息、work.resume / work.cancel 或 memory.correct / memory.quiet / memory.forget；稳定命令 ID、generation 与目标 expectedVersion，分别使用 workId / memoryId |
| POST attachments?id=…&entryId=…&name=… | 二进制原件转接 Life 通用 assets 接口，每个最多 20 MiB |
| GET attachments/{id}?entryId=… | 校验所属伙伴与来源后读取原件缓存 |
| POST roles | 新 Bot 联系人，客户端生成 `bot-UUID`；同 ID 同资料重试幂等 |
| GET persona?entryId=… | 现有 Personas 权威的人格卡与 revision |
| POST persona | 按 revision 保存人格；冲突刷新后处理，不盲目覆盖 |
| GET memories?query=…&kind=…&before=… | 本人有效记忆关键词／类型筛选与分页，支持 ifRevision 条件读取；详见记忆检索说明 |

除附件二进制上传外，写入使用 JSON 与 `X-Losna-Request: 1`。服务端继续经过既有 DSH admission / Host / Origin 检查。新角色仅保存 id 与名字，复用主模型配置，QQ 禁用；不生成凭据、职业模板、独立主脑或记忆库。人格卡独立于 entry，会话 ID 不随卡片切换而变化。

本机待发送队列最多 20 条，单条最多 4000 UTF-16 字符；写盘成功后才发请求。回执未知时保留原 id、entryId、action、text、workId／commitmentId／memoryId 和 expectedVersion，不自动重放旧意图。409 保留原记录，核对后移除再提交新意图，不自动刷新版本重试。状态文件写入版本 6，保存会话、待发引用与聊天／工作／持续事项草稿，兼容读取版本 1–5；OIDC AuthState 与旧 Cookie 均在原加密边界内。换服务器或断开本机前先处理待发记录。草稿不进入系统 saved state，改为加密原子保存；已读取的附件原件另存加密文件。排队与消费草稿在同一次提交完成。待确认消息、事项与记忆命令保留原编号和目标版本。

Android SEND / PROCESS_TEXT 最多接收 4000 字符。选择伙伴后，分享文字作为独立材料预览，保留原草稿。默认「只问这次」仅在线使用，原文不写入草稿或待发队列。需要随附件发送时，选择「作为任务资料」。未开放 `scopedMaterial` 的连接会保留待处理的分享并提示用户。SEND / SEND_MULTIPLE 还接收最多 8 个 content URI 附件，与原草稿合计最多 8 个，上传完成后留在草稿，不自动发送。

401 停止轮询，重连保留待发命令；本机断开只清除本机会话，不声称吊销服务端 Cookie。新角色与人格的跨端变更在刷新／回前台时回读。前台通常每 4 秒检查事件；支持生成预览时，选中聊天每秒更新正文与事件。后台停止前台轮询，用户可开启 WorkManager 定期检查，最短周期 15 分钟且不保证准时；服务端 Agent 不依赖手机在线。

## 验证

```sh
./gradlew :bot-core:test testDebugUnitTest :app:lintDebug
```

核心测试涵盖接收后丢回执、原 ID 重试、服务代次变化、游标失效、遗忘后快照替换、跨角色切换、持久化失败阻断发送、401 保留待发、Cookie 登录与不跟随重定向、协议参数与错误处理，以及工作版本冲突、遗忘后撤回详情和预览、旧状态迁移、首页摘要与分享草稿。

本机有 Losna 源码及其依赖时可执行跨仓库合成集成测试：

```sh
./gradlew :bot-core:test -PlosnaRepo=/path/to/shadow-losna -PlifeRepo=/path/to/shadow-life
```

该测试启动只监听回环的临时 Node HTTP 服务，运行真实 Losna Product / Runtime / SQLite / Conversation，替换模型为合成回复；Kotlin HTTP 客户端实际创建角色、编辑人设、收发消息、重试、切换会话和重新连接，以及继续原工作、读取执行记录与实际保存的文本成果。临时状态退出时删除，不加载线上配置、不连接 QQ、不调用真实模型。它验证真实应用协议，不代表设备、反向代理或生产模型验收。

服务端修改还须在 Losna 运行 `npm run check` 与 `npm test`。所有上述命令不执行 APK assemble、签名、安装或生产部署。

附件命令可附 `attachmentIds`，无正文但有有效附件时允许发送。上传沿用 `X-Losna-Request: 1` 与 DSH Cookie；Life CLI 调用 `assets.upload_local_attachment`，通用 HTTP 接口仍为 `/api/assets`。资产回执与 SHA-256 校验、入会话绑定和原编号重试见 [附件设计](bot-dark-ui-and-attachments.md)。

## 人格卡文件（0.9.0）

文件交换仅在手机解析，保存仍使用原 `POST persona` 与 revision；卡片复制／导入生成新 ID，移除保留默认卡，不修改联系人和会话归属。文件格式、字段上限、冲突处理和未实现格式见[人格卡文件说明](bot-persona-files.md)。
