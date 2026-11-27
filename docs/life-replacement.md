# 用 Shadow 替代 Life Android

替换成功的判断是，用户只打开 Shadow，就能继续查自己的记录、完成原有操作，锁屏后仍能收到通知和同步设备，换助手后还能打开原来的记录。本表以独立 Life Android 2.1.72（94）为功能基线，对应源码 `dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e`。它记录原生实现的范围和切换验收条件。真机验收结果需要随实际发布单独记录。[Life 客户端说明](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/README.md)

## 日常使用范围

Shadow 0.20 将 Life 的 Android 源码作为 Gradle 复合构建引入。两个客户端编译相同的 Compose 页面、数据层、设备服务和资源。在「生态」选「进入生活」回到今日，「快速记录」打开录入面板，「全部服务」打开搜索和分类目录。尚未登录时，入口先打开 Life 自己的登录页，登录成功后继续到所选位置。系统分享可以选择 Life 收存、助手，或将纯文字带入 Shadow 本机资料。

保留 Life 原有的七个模块入口、原生编辑器和数据访问逻辑。Shadow 的项目入口与对话卡片应能进入同一个工作区，从摘要继续到原始记录、来源和相关操作。以下各行都应在同一个 Life 账号下对照旧 App 验收。[原版导航图](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/android/app/src/main/java/com/shadow/life/LifeNavigation.kt)

| 用户要做的事 | 需要保留的原生行为 | 切换验收样例 |
| --- | --- | --- |
| 看今天、找记录 | 今日卡片与自定义排列、模块切换、全功能搜索、收件箱、按日回看、时间线分页、搜索结果直达记录和采集来源 | 从项目入口找到上周的记录，打开来源并返回原列表。首页设备状态须能区分读取、待传与上传结果 |
| 记一笔、补充或纠正 | 支出／收入、购买、退款、饮食、健康、训练、到访、旅程、物品、生活项目、资料共 11 种快捷记录。保留各自表单、日期、附件、关联项及服务端回执 | 离线新建一笔支持排队的记录，恢复网络后回读。再编辑已有记录并核对版本冲突处理 |
| 看健康、训练和恢复 | 体重与体成分、晨检、步数和运动量、睡眠分段、饮食与恢复、私密月历、体检资料和历史指标、不适发作。训练含动作、器械、组次、计划、历史与有数据时的轨迹等详情 | 从一张体重卡进入指定时间范围，查看某天的读数，再从训练历史或体检页回到原始记录 |
| 看某餐、安排饮食 | 按日／周查餐食、餐别、份量和营养，修正原餐并查看来源。保留饮食计划、食材库存和批次、购物清单、食谱、食堂菜品目录、偏好与统计 | 打开指定日期的午餐并核对菜品、份量、照片及已关联的支付。改一项后从时间线和详情重新读取 |
| 管账和消费 | 收支和购买明细、支付来源、部分退款、售后退货、外币与结算、商户消费和分类统计、比价与价格簿、预算、订阅、心愿、次卡和耗材。保留既有导入预览、选取及处理回执 | 从一笔购买追到售后和已分配的退款，从统计追到商户明细，按原币核对。用测试文件检验导入后能回读 |
| 管旅程 | 行程与日程、时区、交通住宿预订、候选地点、实际到访、清单、路线和原生地图、旅程账目、小记和票据、离线行程导出 | 打开跨日行程，核对预订日期和地图来源，找到当天支出并导出既有离线行程 |
| 管生活项目、物品和复盘 | 日程周切换、项目编辑与状态、关联证据，物品的购入、位置、收纳和生命周期，间隔事件、各期复盘及原始记录 | 由项目进入关联物品，回到购买记录。由复盘进入证据。记录一次间隔事件并回看历史 |
| 保存和阅读资料 | Life 服务端资料库支持文字、链接、图片、PDF 和文件，保留搜索、筛选、来源、附件、阅读位置和关联记录。Shadow 自身的本地资料库有独立身份 | 从系统分享保存资料，用原账号检索同一条目，打开原文件或指定修订的引用。两库的同名项各自打开正确来源 |
| 采集手机活动与真实来源 | 应用使用时段、无障碍文本、选定应用的订单与支付采集、快捷开关截屏／长截图、录音、定位、采集规则、转写和片段整理。保留用户启用范围、证据与缺失时段 | 在测试应用或测试样本上验证授权、开始、停止、锁屏通知及中断恢复。打开采集来源，核对账目和来源是否实际关联 |
| 使用 Life 助手和设置 | Life 既有会话历史、流式恢复、任务和执行回执、偏好与观察。保留账号登录登出、设备连接、队列重试、项目目录和收件箱通知偏好 | 打开原 Life 会话并查到历史。切换账号后核查读写身份，返回原账号后处理只属于该账号的排队任务 |

### 导航和资源核对

下列名称对应基线中的全部 33 个 `composable` 注册项，均省略末尾的 `Route`。共享详情路由还接收领域、对象 ID 或页签等参数。页面内操作、弹层和清单驱动的入口也要随原生代码带入。[路由定义与注册](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/android/app/src/main/java/com/shadow/life/LifeNavigation.kt)

| 范围 | 原生路由 |
| --- | --- |
| 跨模块查阅、写入、设置 | Today、Records、Workspace、Detail、Features、Settings、Connections、Inbox |
| 计划、复盘、物品、资料、助手 | Plans、PlanDetail、ReviewDetail、Items、OwnedItemDetail、Library、PersonalAgent |
| 健康、训练、采集 | HealthModule、Wellness、HealthArchive、Training、ActivityCapture、CaptureSource |
| 餐食 | MealsModule、DishStats、DishCatalog |
| 消费和售后 | MoneyModule、ForeignMoney、ReturnCases、PriceBook、MerchantRecords、ConsumptionStats |
| 旅程和跨领域记录 | TravelModule、PersonalRecords、IntervalEvents |

原版还从清单生成十组入口，依次涵盖路线与训练复盘、资料筛选、旅行小记与票据、售后与消费来源、收纳位置、体检项目对照、不适发作、精选录音、线下时间线、门店食品库。集成时要同时打入共享清单 `personal-records.json` 和原版训练资源 `home-workout.json`。验收时应逐组打开至少一个表单，并浏览一个带动作明细的居家训练计划。[共享清单](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/features/personal-records.json) · [训练资源](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/android/app/src/main/assets/home-workout.json)

## 卡片与助手

0.20 的餐食卡用记录 ID 定位那一餐，体重趋势卡对应打开时的近 30 天。点卡片后，Shadow 通过当前助手连接重新读取原生只读详情。完整 Life 工作区使用自己的账号访问记录和编辑器。[项目卡片协议](native-project-cards.md)

后续逐项把聊天引用接到需要编辑的业务页面。先确认助手引用与 Life 会话对应同一数据来源，再按业务 ID、可选修订或时间范围定位。用更新、删除、撤权和离线样本分别验收。每次增加卡片类型，都要从项目入口和历史聊天打开同一对象，再返回原位置。

当前使用 DSH，后续可接自研、Codex、Claude 或 Gemini。助手通过受支持的领域 skill 和 CLI/API 生成引用或执行获授权的动作。页面归属、账号范围和业务 ID 由 Shadow 与 Life 维护。替换助手时保留聊天里的引用、Life 的授权与写入回执。原版应用对外声明的 HTTPS `/app` 入口只证明工作区可启动，具体页面的定位仍需逐项映射与验证。[超级 App 路线](super-app-roadmap.md)

## 包名变化与数据承接

### 开发与验证

首次检出 Shadow 后执行 `git submodule update --init integrations/shadow-life`。与独立 Life 同时开发时，可向 Gradle 传入 `-PshadowLifeSource=/path/to/shadow-life`。私有 Life 服务配置通过 `-PSHADOW_LIFE_CONFIG_FILE=/path/to/life.properties` 提供。宿主的 Life 默认 OAuth 回调为 `com.shadow.app:/life/oauth2redirect`，助手沿用 `com.shadow.app:/oauth2redirect`。实际登录环境须登记对应客户端与回调。同包两套登录共用 AppAuth 浏览器接收组件，真机验收需分别测试顺序登录和两次登录重叠时的取消恢复。可选 Samsung SDK 通过 `-PSAMSUNG_HEALTH_DATA_AAR=/path/to/sdk.aar` 指定。普通源码检出使用示例服务参数。

宿主专用的示例包含服务根地址、公开客户端 ID、资源标识与回调。按实际 Life 环境填写后再进行账号验收。[Shadow 配置示例](../config/life.example.properties)

### 旧客户端与新客户端的交接

独立 Life 使用 `com.shadow.life`，Shadow 使用 `com.shadow.app`。Android 按包隔离存储、系统授权、后台任务和系统入口。先用下表登记旧 App 的本机状态，保留旧安装直至目标数据回读和本机专属项交接完成。[原版 Manifest](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/android/app/src/main/AndroidManifest.xml) · [登录与账号绑定](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/android/app/src/main/java/com/shadow/life/OidcSessions.kt)

| 状态 | 实际切换办法和检查项 |
| --- | --- |
| 服务端已确认的记录、资料、历史 | 在 Shadow 登录同一 Life 环境和身份，按日期、业务 ID、修订和附件对照。Shadow 聊天的登录态与 Life API 的授权分别验证 |
| OIDC 会话 | 在新包中走完整登录、回调、刷新、切换账号和登出。并装时验证 Life 与 Shadow Bot 的 OAuth 回调及各自的接收端，检查中途取消与进程回收。使用应用专属的本地流程建立新会话 |
| 待提交命令、结果未知的命令、草稿及待传附件 | 保留旧客户端、当前账号和现有请求号，在旧队列查询回执并完成可重试项，再到新包按业务 ID 查证。未上送草稿、仅本地的采集或附件需逐项导出／重录或实现专门迁移，记录无法恢复的项目，避免以新请求号重复记账 |
| 私有缓存、设备凭据、主页顺序、偏好 | 新包有自己的 Room、加密存储、私有文件和 Android Keystore。分别核对资料原件是否已上传、本机设置能否恢复、体脂秤参数是否需重录。旧包仍持有的 URI 授权需要在新包按用途重新选取文件 |
| 健康与设备数据源 | 旧包停止相应采集后再启用新包采集。Health Connect 的来源实例包含包名与设备标识的派生值。核对原有历史、首个同步窗口、两端最新样本、来源及聚合结果，防止同一读数被计为两条 |
| 权限、系统入口及第三方资格 | 逐项恢复通知、蓝牙附近设备或旧版 Android 定位权限、录音、定位、使用情况访问、无障碍、快捷设置磁贴等。Health Connect、Samsung Health、地图和经验证的 App Link 分别核对新包、签名或服务方配置 |

## 真机切换验收

宿主的 Robolectric 测试已在合并资源下启动真实 Life Activity，验证首次登录界面、测试会话的快速记录和服务中心、单一桌面和分享入口、Life 系统入口、录音通知目标以及两份原生资源。测试用本地首选项替代 JVM 缺少的 AndroidKeyStore，并将测试会话的请求限制在回环地址。下列检查需要用户实际的身份、数据、设备或系统授予的权限。[宿主集成测试](../app/src/test/kotlin/com/shadow/app/EmbeddedLifeNavigationTest.kt)

1. **原生入口。** 在新安装和两个 App 并装的设备上，从 Shadow 项目页、聊天卡片、桌面、通知、快捷磁贴和系统分享进入。分享覆盖纯文字、链接、单图、多附件和带临时读取授权的文件。验证返回位置、冷启动、旋转或进程重建。采集中的常驻通知必须能回到采集页面。
2. **离线与账号。** 在断网测试中创建一条支持离线的记录并附文件，恢复网络、重启应用、切换账号后核对请求号、上传状态、服务端回执和唯一业务结果。再打开已有餐食、资料、物品和体重样本核对同一身份的历史。
3. **健康与秤。** 仅在构建已启用且设备支持时检验 Health Connect。Samsung Health 需要对应 SDK、服务方登记及兼容真机。分别测试授权、一次手动同步、一次后台同步与权限撤销。若使用小米体脂秤 2 或 S400，分别实测启动扫描、接收完整读数、停止扫描、重连及上传回读。S400 另核对绑定参数。缺少硬件或发行配置的项应列为待验收。[Health Connect 来源实现](https://github.com/Cylunex/shadow-life/blob/dad9c279399b7fbdf5c10b7738ad5e1c0e60d99e/client/android/app/src/main/java/com/shadow/life/HealthConnectSync.kt)
4. **系统采集。** 在已授权设备上分别测试录音和定位的开始、锁屏、停止、中断恢复，验证采集记录和来源。快捷设置截屏、订单／支付采集需在用户已开启的规则内检验。确认撤销权限后界面可恢复，后台状态与通知一致。
5. **业务与助手。** 按上表逐领域走完读取、创建、编辑、回读和返回。医疗资料、退款等使用测试记录。用同一张历史卡片分别验证已登录、已登出、源记录更新与目标不存在时的行为。独立核实助手的写入回执以及原生页显示的最终数据。
6. **交接。** 保存两个客户端的版本、账号所属环境、测试设备系统版本、待传数量、核验的记录和未完成项。确认所有在用本机能力和独有数据已有去向后，再决定停用独立 Life。需要回切时先停新包采集，再启用旧包、核对上次回执及来源，继续使用同一业务账号。
