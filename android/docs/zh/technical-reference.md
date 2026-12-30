> [项目首页](../../README.md) · [English technical reference](../technical-reference.md)

# calibox 技术参考

`calibox-core` 负责代理，`caliboxd` 负责完整生命周期和通知服务的定时保活。calibox APK 包含两部分：原生管理界面（取代网页面板，并能用 root 一键部署内核和守护进程），以及运行在独立 `:service` 进程里、由 `caliboxd` 拉起的通知服务。有 root 时 App 本身不运行 calibox-core；没有 root 的设备可以改用 [VPN 模式](#vpn-模式免-root)，由 App 通过 Android VPN 自己运行内置内核。

## 目录与部署

| 路径 | 用途 |
| --- | --- |
| `daemon/` | C++ 守护进程、CMake 和原生构建脚本 |
| `android/` | 通知 APK 的 Gradle 工程与构建脚本 |
| `build.sh` | 依次构建守护进程和 APK |
| `dist/` | 要部署到 `/data/adb/calibox` 的内容 |

`dist/` 布局：

```text
dist/
├── caliboxd
├── profile-helper       # 与内置内核相同的配置编译器，root 升级内核后仍保留
├── calibox-vpn-exec
├── calibox.apk
├── config.json
├── clash_profile.yaml    # 本地副本，不部署（见“配置文件”）
├── start.sh
├── stop.sh
└── work-dir/
    ├── calibox-core
    ├── GeoIP.dat
    └── GeoSite.dat
```

`.enabled` 位于 `/data/adb/calibox/.enabled`，由启动和停止脚本管理，不预置在 `dist/`。`dist/clash_profile.yaml` 只是本地留存的配置副本，含个人代理与控制器凭据；它和属于运行数据的 `dist/work-dir/cache.db` 都不会提交到 Git，也不会打进 APK。

首次部署只需安装 APK 并授予通知权限：

```sh
adb install -r dist/calibox.apk
adb shell pm grant dev.calibox.tsu android.permission.POST_NOTIFICATIONS
```

然后打开 App，在“设置 → 服务”授予 root 并点“安装 / 更新内核与守护进程”，再到“仪表盘 → 配置”导入配置文件或从订阅下载，最后在“概览”页启动服务。也可以照旧手动把 `dist/` 复制到 `/data/adb/calibox`。

## App

底部是带文字的导航栏，与网页面板的手机版一致，向下浏览页面时自动滑出隐藏，往回滚动或回到顶部时立即出现；所有滚动视图都通过 `MainActivity.floatAbove` 登记，保证最后一项能滚到导航栏上方。切换时页面淡入上移，选中项显示 Material 3 式的药丸指示器：

| 按钮 | 内容 |
| --- | --- |
| 概览 | 服务状态、悬浮在导航栏上方的圆形启动/停止按钮（停止时为播放图标，运行时为停止图标；长按重启）、实时上下行曲线、总流量、连接数、内存、TUN 开关、出站模式；右上角地球按钮打开网页面板 |
| 仪表盘 | 顶部可横向滚动的标签切换九个部分（记住上次选择，标题栏随之显示当前部分名称和工具按钮）：**代理**、**配置**、**前置跳板**、**规则**、**连接**、**统计**、**抓包**、**用户**、**日志**，见下表 |
| 设置 | 顶部分为三类（记住上次选择）：**服务**（运行方式、部署、开机自启、分应用代理）、**内核**（核心设置、GEO 数据源、核心操作、控制器）、**界面**（代理显示、测速与切换、外观、语言）。每张卡片都可点标题折叠，展开状态按卡片记住；默认展开部署、分应用代理、核心设置、代理显示和外观 |

仪表盘各部分：

| 部分 | 内容 |
| --- | --- |
| 代理 | 代理组（按 GLOBAL 顺序，`xxx[abc]` 形式的组收进抽屉 abc）、点选切换节点、长按节点单独测速、长按代理组整组测速（带测速动画，不做自动测速）、组名带品牌关键词时显示品牌图标（OpenAI、Anthropic、Claude、Gemini、Google、Meta、Microsoft、Apple、Grok、DeepSeek、Perplexity、Mistral 及通用 AI）、搜索、排序、隐藏不可用节点、落地节点默认只显示中转条目（名字末尾显式带非空 `{标记}`，如 `<落地>{vhk1u}`、`<落地>{vjp1t}`，设置里“允许直连落地节点”打开后才显示落地本身）、代理集合的更新/流量与到期 |
| 配置 | 可保存多份配置，每份有自己的名称、订阅地址或本地文件、请求头和下载代理；点按即切换使用，刷新按钮更新订阅，可编辑或删除（见下文“配置文件”）；配置兼容 |
| 前置跳板 | 每个出站经由哪一跳拨出（`/dialers`）；可按全部、已挂载、已覆盖筛选，点按更换跳板，恢复单个或全部默认值；内核锁定的条目只读 |
| 规则 | `route.db` 动态规则的新增、编辑、停用和删除（`/route/rules`，立即生效，不改配置文件），未生效的规则会注明原因；其后是只读的配置规则和规则集合。旧内核没有该接口时只显示后者 |
| 用户 | 入站用户的会话数、上下行流量和配额（`/users`），每 3 秒刷新 |
| 连接 | 每秒刷新的活动连接、实时速度、筛选与排序、详情、断开单个或全部 |
| 日志 | 按级别实时日志、筛选、暂停、清空 |

界面与 `calibox-core/client-dashboard` 网页面板使用同样的布局、圆角、组件样式和默认的 calibox 暖色配色，由本项目的原生 Kotlin 视图实现（`Ui.kt`）；动效沿用 [FlClash](https://github.com/chen08209/FlClash) 与 [LibChecker](https://github.com/LibChecker/LibChecker) 的做法：

- 分区卡片圆角 14dp、列表卡片 12dp、节点 8dp，均为 1px 描边、无阴影；标题前是 40dp 的色调图标块。
- 代理组标出切换节点时对已有连接的处理方式（`reset-conn`、`keep-conn`、`trans-conn`，长按显示说明）；内核因权限不足而停用或替换功能时，“核心”卡片显示告警数，点按查看详情（`/warnings`）。
- 概览：运行时状态点向外发出脉冲光环；网速用大号等宽数字配小号单位，以彩色 ↓/↑ 箭头代替文字标注；曲线为平滑贝塞尔线加渐变填充，新采样从右侧滑入，量程变化时平滑缩放；总流量、连接、内存为独立的数字小卡片，点“连接”直接打开仪表盘的连接页。
- 动效：按钮、卡片和节点按下时轻微下沉并弹回；分段选择器的高亮块带回弹滑动；切换页面或分段时按方向滑入，卡片依次升起；标题文字上滑切换；导航图标弹跳、指示器展开；设置卡片按高度平滑展开收起；内容滚动后标题栏抬起并变为表面色。
- 选中节点用色调底加主色描边标出。
- 状态用图标而不是整句表示（`Ui.StatusLine`）：标题栏副标题在连上控制器时显示绿色对勾和内核版本，连不上时显示红色标记；“核心”卡片用图标显示内核状态（对勾、等待、错误），控制器地址前是链接图标，只有错误信息比“无法连接”多出内容时才另起一行；设置里的部署摘要带对勾、警告或错误图标。会自动选节点的代理组显示小类型图标（URLTest、Fallback、LoadBalance、Relay，长按显示名称），普通 Selector 组不加标记。

Home、Dashboard、Settings 支持左右滑动切换。底部导航指示器的位置和图标颜色与页面滑动进度同步，取消拖动、快速甩动或打断点击切换动画时，都从当前位置连续衔接。纵向滚动和子控件保留自己的触摸处理；预览相邻页面不会启动其后台轮询。Dashboard 内部仍通过分段栏切换。

界面支持英文和简体中文，默认跟随系统语言，也可在“设置 → 界面 → 语言”的列表里切换（每种语言用它自己的名字显示）。Android 13 及以上使用系统的“应用语言”设置（两处互通），通知和快捷设置磁贴同步切换。文案在 `android/app/src/main/res/values/strings.xml`（英文，默认）和 `values-zh/strings.xml`；新增语言时添加 `values-xx/strings.xml`，并在 `Lang.TAGS` 和 `SettingsPage.buildLanguage` 的名称列表里加上它；系统设置所需的语言列表由构建自动生成。

外观在“设置 → 界面 → 外观”：主题模式可选跟随系统、浅色、深色、纯黑；默认 calibox 主题取自桌面图标，使用暖橙、墨蓝与浅蓝。Android 12 及以上可选壁纸取色，也可选择八种预设色。预设色由 `Palette.kt` 按 Material 3 的做法生成：取种子色的色相，在 CIE L\* 固定色调上生成主色、容器、背景、表面等角色，所以换色不改变对比度（`tests/run.sh` 会检查每种颜色在浅色和深色下的对比度）。`Theme.kt` 负责覆盖深浅模式并替换 `app_*` 颜色；页面里取色都要经过 `Ui.color`，直接 `getColor` 不会跟随主题色。状态色（运行、警告、错误）和上下行颜色不随主题色变化。

“设置 → 界面 → 代理显示”可分别开关按 `[标签]` 后缀折叠代理组、折叠中转节点变体，以及是否允许直连落地节点。关闭代理组折叠后，`Video[media]` 等名称会完整显示为独立代理组；关闭中转变体折叠后，变体会显示为独立节点，落地节点仍由直连开关控制。默认保留原有显示行为，开关不会修改配置文件或当前节点选择，已保存的组展开状态也会保留。

节点布局可选自适应（随屏幕宽度显示 2–4 列）、列表（1 列）或网格（2 列）。代理组右侧的闪电按钮可直接测速，长按组名仍然可用。搜索时临时展开匹配的代理组和代理集合，也可手动折叠搜索结果；清除搜索后恢复原先的展开状态，无结果时显示提示。布局选择和显式测速入口参考了 [FlClash 的代理界面](https://github.com/chen08209/FlClash/tree/be84736605527034689c95bf27828ff27d912c5e/lib/views/proxies)，由本项目的原生 Kotlin 界面实现。

“设置 → 内核 → GEO 数据源”用于选择 calibox-core 下载 GeoIP、GeoSite、MMDB 和 ASN 数据的地址：**使用配置中的设置**（不覆盖，默认）、**MetaCubeX（GitHub）**、**MetaCubeX（jsDelivr CDN）**、**Loyalsoldier**（GeoIP/GeoSite 来自 `v2ray-rules-dat`，MMDB 来自 `Loyalsoldier/geoip`，ASN 沿用配置）或**自定义地址**（http/https；留空的项沿用配置中的地址）。选择保存在 `profile-options.json`（`geo-provider`、`geox-url`），由配置编译器写入运行副本的 `geox-url`，两种运行方式都生效（root 模式经由 caliboxd 和 `profile-helper`）；原订阅不会被修改。保存后会重启运行中的内核。工作目录中已有的文件会继续使用，直到被刷新，因此之后请在同一卡片点“更新 GEO 数据”。

控制器地址默认读取守护进程（或 VPN 模式）写入的 `files/panel.json`；从未运行过时，通过 root（VPN 模式则直接）读取配置文件顶层的 `external-controller` 和 `secret`；切换运行方式时会删除旧的 `panel.json`；也可以在“设置 → 内核 → 控制器”手动指定。

部署内容由构建时的 `stagePayload` 任务从 `dist/` 打进 APK 的 `assets/payload/`，附带 sha256 清单（内核例外：它以 `lib/arm64-v8a/libcalibox.so` 的形式打包，因为 Android 只允许 App 执行原生库目录里的文件；root 部署从该目录复制同一份文件，APK 里不会有两份）：`caliboxd`、`start.sh`、`stop.sh` 和内核每次安装都会替换（内容相同则跳过），`config.json` 与 GEO 数据只在设备上缺失时写入；`clash_profile.yaml` 和 `cache.db` 永不打包。文件先写成 `.new` 再改名，替换正在运行的二进制也安全；服务运行中替换了守护进程或内核时会在后台自动重启。部署状态与内置版本一致时，管理页只显示一行摘要，点开才显示详情和安装按钮。开机自启会写入 `/data/adb/service.d/caliboxd.sh`（Magisk、KernelSU、APatch 通用），开机完成后仅在 `.enabled` 存在时运行 `start.sh`。

停止和重启通过 `setsid` 脱离 App 进程执行，App 随后轮询 `caliboxd --status` 直到状态到位。

## 配置文件

两种运行方式共用一份原始配置：`/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml`，位于 App 自己的设备加密存储（device-protected storage）。App 不需要 root 就能读写它；caliboxd 以 root 身份直接读取，`config.json` 的 `profile` 默认指向这里。之所以不用普通私有目录 `/data/user/0/…`，是因为那里要等开机后首次解锁才能访问，而开机自启和“始终开启的 VPN”可能在解锁前就要读配置。这份文件受设备密钥加密，但不受锁屏密码保护，与 `/data/adb` 相同。卸载 App 会同时删除它。

Android 会将 `dev.calibox.tsu` 与 `dev.calibox.android` 识别为两个独立应用。在 calibox 中部署 root 模式时，如果新应用没有配置，会导入旧应用的共享配置，并更新 `config.json` 里的旧默认配置路径。Android 权限和应用偏好归各自的安装管理。

“仪表盘 → 配置 → 配置兼容 → 使用兼容默认值补全缺失配置”默认开启。它在运行副本中补全缺失的 DNS、控制器、端口、TUN、节点选择组和兜底规则，并启用已关闭的 DNS；已有解析器、分流规则及组保持优先。关闭后 Root 模式按原配置运行；VPN 模式仍需要适配 Android 接管的 TUN 和不能使用的特权监听端口，缺少必要 DNS 时明确报错。原订阅始终保留，运行副本在启动、导入和重载时重新生成：Root 为原文件旁的 `.runtime.yaml`，VPN 为 `files/vpn/config.yaml`。此处理参考 [CMFA 的配置适配流程](https://github.com/MetaCubeX/ClashMetaForAndroid/blob/main/core/src/main/golang/native/config/process.go)。

“配置”部分可保存任意多份配置。每行显示来源（云图标为订阅，文档图标为本地文件）、名称和上次更新时间，正在使用的那份带色调底和对勾。点按另一行即切换使用；刷新按钮重新下载该配置的订阅；铅笔按钮（或长按）可编辑名称、订阅地址、请求头和下载代理，或删除。正在使用的配置不能删除，需先切换，保证内核始终有配置可用。

配置保存在同一设备加密存储的 `files/profiles/` 下：`profiles.json` 是列表（可能含请求头里的令牌，只留在 App 私有存储中），每份配置一个 `<id>.yaml`，并保留上一版的 `.bak`。正在使用的配置复制为共享的 `clash_profile.yaml`，守护进程、`config.json` 和 VPN 模式的运行方式完全不变。升级后首次启动时，已有的 `clash_profile.yaml` 连同原来的订阅地址、请求头和代理设置收为第一份配置；Root 模式下若这份配置没有地址，仍会读取一次手写 update.sh 里的地址。

新内容（导入的文件、新订阅、更新）在保存前都用内置内核检查；检查不过的不会进入列表，日志给出内核的原因。新订阅首次下载成功后才加入列表，失败时编辑框带着已填内容重新打开。第一份配置会立即启用；之后添加的只加入列表，点按才启用。切换到已保存的配置时跳过完整的内核检查（保存时已检查过），只按当前运行方式做适配，几秒即可完成；更新正在使用的配置时，照旧重载运行中的内核。

保存内容时：先用内置内核 `calibox-core -t` 检查（VPN 模式检查的是改写 tun 段后的版本），该配置的上一版保留为它的 `.bak`；若它是正在使用的配置，还会替换 `clash_profile.yaml`（备份为 `clash_profile.yaml.bak`），服务运行中则立即重载。进度面板依次显示连接/读取、下载字节数（服务器给出长度时为确定进度）、内核检查和重载，成功后自动淡出，失败时保留并在日志中给出原因。

Root 模式更新订阅时，通过控制器 API 直接提交生成的运行配置内容，避免 App 私有目录不在内核工作目录内导致热重载被拒绝；内核对文件路径请求的安全检查保持启用。

下载设置属于每份配置，在它的编辑框里设置：

- **附加请求头**：每行一个 `Name: value`，`#` 开头的行忽略，同名（不区分大小写）以最后一行为准；名称或值不合法时就地提示并拒绝下载。默认 `User-Agent: clash.meta`，可在此覆盖。
- **下载方式**：直连（不指定代理；VPN 模式运行时 App 自身流量仍经过 VPN）、经 calibox-core（通过控制器 `/configs` 读取运行中内核的 mixed 端口，没有则用 HTTP、SOCKS 端口，需要服务正在运行）、自定义代理（`http://主机:端口`、`socks5://主机:端口` 或 `主机:端口`）。

请求头可能含令牌，日志只记录请求头名称。

从旧版升级时，root 模式下 App 会做一次迁移：若 App 还没有配置，就把 `/data/adb/calibox/clash_profile.yaml` 复制过来；若 `config.json` 仍指向旧路径，就改成新路径，并在 caliboxd 运行中时重启一次。旧文件保留不动，确认无误后可以手动删除。

## VPN 模式（免 root）

在“设置 → 服务”把运行方式切到“VPN（免 root）”即可在没有 root 的设备上使用；首次打开 App 时若找不到 `su`，会自动选中 VPN 模式。切换前需先停止当前方式的服务（两者会抢同一组端口）。

- 使用上面的共享配置。下文的 `files/vpn/` 同样位于设备加密存储（`/data/user_de/0/dev.calibox.tsu/files/vpn/`）。GEO 数据首次使用时从 APK 复制到 `files/vpn/work-dir/`。
- 启动时 `VpnCoreService`（`:service` 进程）通过内置内核的配置编译器生成运行副本，替换为接收 fd 3 的 TUN、关闭核心自动路由和进程查找。非 Root 可在“设置 → 内核 → 核心设置 → TUN 协议栈”选择 **System / gVisor / Mixed**；切换时重启内核。
- **分应用代理**：“设置 → 服务 → 分应用代理”可选“全部应用 / 仅代理所选 / 所选绕过”，并在应用列表（可搜索，可显示系统应用，只列出申请了网络权限的应用）中勾选。由于免 root 时内核无法把包名映射到 uid，过滤由 `VpnService.Builder` 的 `addAllowedApplication` / `addDisallowedApplication` 实现，而不是配置里的 `tun.include-package` / `exclude-package`（那些只在 Root 模式生效）。“仅代理所选”时本 App 始终留在 VPN 内，否则 system/mixed 协议栈的回包无法返回 TUN；已卸载的包名保留在选择中，建 VPN 时跳过；“仅代理所选”却没有任何已安装的所选应用时按全部应用代理，避免 VPN 显示已连接却什么都不代理。设置保存在 `files/profile-options.json`（`vpn-apps-mode`、`vpn-apps`），VPN 运行中修改会重建 VPN 接口并重启内核。列出全部应用需要 `QUERY_ALL_PACKAGES` 权限。
- `VpnService` 建立 VPN（`172.19.0.1/30`、`fdfe:dcba:9876::1/126`，IPv4/IPv6 全路由，DNS `172.19.0.2`，MTU 1500）。App 自身也留在 VPN 中，system/mixed 的 TCP 回包因此能返回 TUN。只有内核的出站 socket 经同 UID 的 abstract Unix socket 传递给服务，在连接前逐个调用 `VpnService.protect`；`protect` 瞬态失败时会在有界后台线程池短暂重试而不阻塞接收循环，重试仍失败则直接失败，不回退到不受保护的拨号。
- 物理网络监控拆分全物理网络回调与默认物理网络回调（Android 12+ 使用 `registerBestMatchingNetworkCallback`，旧版系统在 VPN 遮蔽默认网络时按验证状态、以太网、Wi-Fi、蜂窝网的优先顺序估算）：`setUnderlyingNetworks` 随活跃物理网络更新，全部物理网络断开后去抖 2.5 秒再通过空数组标为离线；备用网络变化不触发 `/network/changed`，仅默认物理网络真正切换时触发一次。进入 Doze（`ACTION_DEVICE_IDLE_MODE_CHANGED`）后，`VpnCoreService` 将日志轮转等待从 1 分钟放宽至 5 分钟并跳过日志轮转 I/O；退出 Doze 时触发去抖后的 `POST /network/changed`，促使内核清理陈旧 DNS/UDP 状态。
- `App` 与 `VpnCoreService` 响应 `onTrimMemory` / `onLowMemory`：`TRIM_MEMORY_UI_HIDDEN` 时清理 UI 进程的应用图标 `LruCache`，`TRIM_MEMORY_RUNNING_LOW` 时同时清理 `:service` 进程的 `OwnerResolver` UID 缓存，`TRIM_MEMORY_BACKGROUND` / `TRIM_MEMORY_RUNNING_CRITICAL` 时清理图标、应用元数据与 UID 缓存。
- `calibox-core -t` 配置检查（`profile_check.stamp`）、VPN 启动配置编译（`launch_config.stamp`）以及 `caliboxd` Root 配置准备（`profile_prepare.stamp`）均对配置、内核二进制与 GEO 数据库（`mtime:size`）做指纹校验：完全未变更时跳过重复检查/准备，任何配置、内核或 GEO 变更（或上次校验失败）均强制重新校验。
- `VpnCoreService` 声明 `android.net.VpnService.SUPPORTS_ALWAYS_ON=true`，在设备加密存储中记录用户期望开启状态（`files/vpn/vpn-desired`），并在开启 VPN 时返回 `START_STICKY` 以便被系统回收后自动恢复；用户主动关闭、关闭 TUN、授权被撤销（`onRevoke`）或反复崩溃熔断时都会清除该状态，不再自动拉起。此后需手动开启 VPN，才能恢复自动启动，包括系统的“始终开启的 VPN”。打开应用启动待机代理会保留这一选择。
- 非 Root 开机自启由“设置 → 服务 → 开机自启”开关控制（默认关闭，保存为 `files/profile-options.json` 中的 `vpn-boot-start`）。非导出的 `VpnBootReceiver` 接收 `BOOT_COMPLETED` 和 `MY_PACKAGE_REPLACED`，仅在开关打开、上次未手动关闭且 VPN 授权仍有效时启动 VPN。
- Android 的 `ProcessBuilder` 会关闭子进程里 stderr 以外的所有描述符，所以由 `libvpnexec.so`（`daemon/src/vpn_exec.cpp`）中转：它监听一个随机命名的 abstract socket，只接受同 uid 的连接，经 `SCM_RIGHTS` 收到 TUN 后放到 fd 3，再 exec 内核。它设置了 `PR_SET_PDEATHSIG`，内核不会比启动它的服务线程活得更久。
- 启动时即显示前台通知。内核 API 确认 TUN 已启用后，概览才显示 VPN 运行中。通知或快捷设置磁贴上的“关闭 TUN”会停止 VPN，停止后点按磁贴可重新启动，需要时会先打开 App 申请 VPN 权限。
- 内核异常退出时沿用同一个 TUN 在 1 秒后重启，60 秒内崩溃 5 次则放弃并清除期望开启状态。启动失败的原因写入 `files/vpn/last_error`，在“概览”页和通知里显示；内核输出见 `files/vpn/calibox.log`。

协议栈变更、重载配置和分应用代理变更会重启内核。服务按当前分应用设置重建 VPN 接口，再交付新的 TUN 描述符；内核意外崩溃后的自动重启沿用原 TUN。VPN 模式运行时不能替换 APK 内的只读内核，进程规则不可用。开机自启可通过设置中的开关或系统的“始终开启的 VPN”实现。Root 模式在线升级内核时，单独部署的 `profile-helper` 会保留。

## 工作流程

`start.sh` 写入 `.enabled` 后直接后台启动 `caliboxd`。重复运行脚本是安全的：只有成功占用管理 socket 的守护进程会继续启动流程。

守护进程按以下顺序启动：

1. 读取 `/data/adb/calibox/config.json`。
2. 创建并进入 `/sys/fs/cgroup/caliboxd` 独立 cgroup。
3. 启动 calibox-core；calibox-core 使用 `PR_SET_PDEATHSIG` 绑定守护进程生命周期。
4. 从 Clash 配置顶层的 `external-controller` 和 `secret` 读取面板端口和密钥。
5. 将面板信息和通知周期写入 APK 私有目录的 `files/panel.json`。
6. 通过 `am start-foreground-service` 启动通知 App。
7. 等待 `app_start_grace_ms`，然后定时检测 App 的存活 socket。

App 的前台 Service 在运行期间独占名为 `dev.calibox.tsu.7f3c91.alive` 的 abstract Unix datagram socket。`caliboxd` 每隔 `watchdog_interval_ms` 尝试 bind 同一 socket：返回 `EADDRINUSE` 表示 App 仍在；bind 成功表示 App 已死亡，守护进程立即释放探测 socket 并重新拉起 App。其他 socket 错误不会触发误重启。

通知服务在创建或收到启动命令时读取 `files/panel.json`，运行期间不轮询文件。灭屏或进入 Doze 时监控线程在锁上挂起（0 次唤醒、0 次 HTTP 请求），亮屏或退出 Doze 时立即唤醒。亮屏时，待机状态（`tun == false`）或通知被禁用时跳过 `/traffic` 与 `/connections`（每 30 秒同步一次 `/configs` 以维持快捷磁贴状态）；TUN 开启且通知可见时，按 `notification_refresh_interval_ms` 请求 `/traffic`（连续空闲后退避至 6 秒）、每 10 秒请求 `/connections`（空闲时 30 秒）、每 30 秒同步 `/configs`（切换/重载/亮屏/退出 Doze 时立即同步），仅在渲染内容真正变化时调用 `NotificationManager.notify()`。通知使用紧凑和展开两套自定义布局，显示 TUN 本次持续开启时长、实时上下行、连接数与本次累计流量，并适配浅色和深色主题。持续时间使用 Android 系统 Chronometer 每秒更新，不增加 API 请求或文件 I/O。点击通知按钮后会立即显示切换进度，并在核心接受切换后立刻显示最终状态；关闭 TUN 会清零计时，下次开启重新计时，定时刷新不会用旧状态覆盖切换结果。流程中没有 `/version` 请求或 ready 握手。

在 Android 桌面的小部件列表中添加 **calibox 开关**。如果桌面支持固定小部件，也可从“设置 → 界面”添加。这个 2 × 1 小部件显示服务状态，点按即可启停当前选择的运行模式。首次使用 VPN 时会弹出 Android 的授权对话框。如果 HyperOS 拒绝从设置固定小部件，请在 calibox 的应用权限里允许「桌面快捷方式」。

APK 还提供 `Calibox TUN` 快捷设置磁贴（`ACTIVE_TILE=true`）。用户从系统的快捷设置编辑页面添加后，可以直接开关 TUN；磁贴会同步显示已启用、已关闭、切换中和服务未运行状态。离散状态变化时会主动调用 `TileService.requestListeningState()` 刷新（不随流量或计时器每秒刷新），锁屏状态下点击会先要求解锁（`unlockAndRun`）。

calibox-core 异常退出时，只要 `.enabled` 存在，守护进程会在 `core_restart_delay_ms` 后重新启动它。

`stop.sh` 先通过管理 socket 发送关闭命令，再删除 `.enabled`，固定等待 5 秒。守护进程收到 socket 命令、发现 `.enabled` 消失或收到结束信号时，均会依次结束 calibox-core、用 `am stopservice` 停止通知服务（2 秒内未释放存活 socket 则 `SIGKILL` 掉 `dev.calibox.tsu:service` 进程），然后退出并尝试清理独立 cgroup。管理界面在另一个进程里，不受影响。5 秒后 `caliboxd`、`calibox-core` 或 `dev.calibox.tsu:service` 仍有进程时，脚本会对它们发送 `SIGKILL`。

管理 socket 只接受 root 客户端：

```sh
/data/adb/calibox/caliboxd --status
/data/adb/calibox/caliboxd --stop
```

正常停止应使用 `stop.sh`，以便同时删除 `.enabled` 并执行 5 秒后的兜底检查。

## 配置

`config.json` 支持以下字段：

| 字段 | 默认值 | 用途 |
| --- | ---: | --- |
| `workdir` | `/data/adb/calibox/work-dir` | calibox-core 工作目录 |
| `binary` | `/data/adb/calibox/work-dir/calibox-core` | calibox-core 可执行文件 |
| `profile` | `/data/user_de/0/dev.calibox.tsu/files/clash_profile.yaml` | 原始配置输入，与 App 共用 |
| `profile_helper` | `/data/adb/calibox/profile-helper` | 由原始配置生成运行副本的内置编译器 |
| `dashboard_url` | `https://metacubex.github.io/metacubexd` | 通知打开的面板地址 |
| `watchdog_interval_ms` | `1000` | APK socket 检测间隔 |
| `core_restart_delay_ms` | `1000` | calibox-core 异常退出后的重启等待 |
| `app_start_grace_ms` | `3000` | 拉起 APK 后首次 socket 检测的等待时间 |
| `notification_refresh_interval_ms` | `2000` | APK 更新通知的周期 |

时间字段单位都是毫秒，最大值为 60000。通知周期最小为 500，其余周期最小为 200；超出范围时使用默认值。

`external-controller` 可以写成 `:9090` 或 `127.0.0.1:9090`。无法解析有效端口时使用 9090。点击通知或通知上的“打开面板”按钮会打开原生 App；网页面板可从概览右上角的地球按钮、“设置”页，或长按桌面图标的“网页面板”快捷方式直接打开，它在内嵌 WebView 中加载 `dashboard_url/?hostname=…&port=…&secret=…`，需要 calibox-core 配置允许 `dashboard_url` 来源使用 CORS 和私有网络访问。

## 构建

需要 Python 3.12+、Go 1.27.3、CMake、Ninja、JDK 21，以及 Android SDK Platform 35、Build Tools 36.0.0 和 NDK 30.0.16248370。首次构建需要网络下载依赖。当前支持 Android 8.0+、arm64-v8a。构建全部产物：

```sh
./build.sh
```

`build.sh` 先运行 `tools/prepare_payload.py`：从 `payload/` 复制缺失的公开模板，并按 `tools/build_core.py` 下载、校验固定版本源码，通过 `tools/build_core.py` 编入配置编译器和 VPN socket 保护Android 适配。兼容的已有内核和本地配置会保留；旧版未含Android 适配的独立内核会被拒绝。保留自己的 fork 可先运行 `python3 tools/build_core.py --source /path/to/calibox-core`，构建只使用独立源码副本，不修改原仓库。源码地址和二进制摘要随 APK 的 payload 清单记录；发布自定义内核时应提供对应源码。GEO 数据可选：存在时打包，缺失时由内核按配置下载。必需的守护进程、VPN 启动器、内核或模板缺失会使打包失败。

使用其他 NDK 路径时设置 `ANDROID_NDK_HOME` 或 `ANDROID_NDK_ROOT`。`daemon/build.sh` 固定生成 Android `arm64-v8a`、API 26、静态 C++ 运行库的 `dist/caliboxd` 和 `dist/calibox-vpn-exec`，并检查 ELF 架构和 Android linker。`android/build.sh` 生成 `dist/calibox.apk`，并把当时 `dist/` 里的守护进程、VPN 启动器、内核、脚本和 GEO 数据打进 APK（约 35 MB），所以应先构建原生程序再构建 APK。

单独构建 APK 或运行 Android Lint：

```sh
./android/gradlew -p android :app:assembleDebug --no-daemon
./android/gradlew -p android :app:lintDebug --no-daemon
```

calibox-core 自身仍会写入 `work-dir/cache.db` 等运行文件；APK 除启动时读取一次初始配置外，只执行通知和 calibox-core API 所需操作。

代理组图标都在 `res/drawable/ic_brand_*.xml`。AI 品牌来自 [lobe-icons](https://github.com/lobehub/lobe-icons)（MIT），由 `android/tools/svg2vd.py` 转换；其余品牌（[Simple Icons](https://simpleicons.org)，CC0）、通用图标（[Material Design Icons](https://pictogrammers.com/library/mdi/)）和国旗（[country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons)，MIT）由 `android/tools/gen_icons.py` 按固定版本从 npm 拉取后生成，加图标就往它的 `ICONS` 里加一项，再在 `Brands.BRANDS` 里配关键词。


发布版使用 `./build.sh release`。签名只从环境变量 `CALIBOX_KEYSTORE`、`CALIBOX_STORE_PASSWORD`、`CALIBOX_KEY_ALIAS`、`CALIBOX_KEY_PASSWORD` 读取；缺失时明确失败，不回退到调试签名。默认版本名取自仓库根目录的 `VERSION` 文件，版本号为 3，后续发布通过 Gradle 属性 `appVersionName`、`appVersionCode`（或对应 `ORG_GRADLE_PROJECT_*` 环境变量）指定递增版本。已有个人安装可继续使用保留的 debug 构建，切换签名身份前需处理原安装的签名兼容。

`bash tests/run.sh` 运行宿主机回归测试，覆盖并发文件写入、配置替换失败恢复、持续及暂停日志、测速结果解析、连续节点切换，订阅请求头、下载代理解析、下载进度计数，以及主题色的对比度。`tools/verify_apk.py` 校验 APK 中的必需 payload、架构和摘要，并拒绝个人配置、订阅更新脚本和缓存数据库。GitHub Actions 在干净环境中构建、运行回归测试和 Lint、检查缺失 payload 必须报错，并输出 APK 校验和；手动触发时可选择使用仓库 secrets 构建签名发布版。第三方许可证和来源说明位于 `android/app/src/main/assets/licenses/`，随 APK 分发。

`tools/build_core.py` 构建前运行配置合并和 SCM_RIGHTS socket 保护回归测试，覆盖三种 TUN 协议栈、开关关闭、已有规则/解析器优先级、原文件保护、无效 YAML 拒绝以及描述符传递成功/失败。

本文与[英文技术参考](../technical-reference.md)同步更新。
