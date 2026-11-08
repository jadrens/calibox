# mihomod

`mihomo` 负责代理，`mihomod` 负责完整生命周期和通知服务的定时保活。APK 包含两部分：原生管理界面（取代网页面板，并能用 root 一键部署内核和守护进程），以及运行在独立 `:bridge` 进程里、由 `mihomod` 拉起的通知服务。有 root 时 App 本身不运行 Mihomo；没有 root 的设备可以改用 [VPN 模式](#vpn-模式免-root)，由 App 通过 Android VPN 自己运行内置内核。

## 目录与部署

| 路径 | 用途 |
| --- | --- |
| `cpp/` | C++ 守护进程、CMake 和原生构建脚本 |
| `android/` | 通知 APK 的 Gradle 工程与构建脚本 |
| `build.sh` | 依次构建守护进程和 APK |
| `dist/` | 要部署到 `/data/adb/mihomo` 的内容 |

`dist/` 布局：

```text
dist/
├── mihomod
├── mihomo-vpn-exec
├── mihomod-bridge.apk
├── config.json
├── clash_profile.yaml    # 本地副本，不部署（见“配置文件”）
├── start.sh
├── stop.sh
└── work-dir/
    ├── mihomo
    ├── GeoIP.dat
    └── GeoSite.dat
```

`.enabled` 位于 `/data/adb/mihomo/.enabled`，由启动和停止脚本管理，不预置在 `dist/`。`dist/clash_profile.yaml` 只是本地留存的配置副本，含个人代理与控制器凭据；它和属于运行数据的 `dist/work-dir/cache.db` 都不会提交到 Git，也不会打进 APK。

首次部署只需安装 APK 并授予通知权限：

```sh
adb install -r dist/mihomod-bridge.apk
adb shell pm grant dev.mihomod.bridge android.permission.POST_NOTIFICATIONS
```

然后打开 App，在“管理”页授予 root 并点“安装 / 更新内核与守护进程”，再导入配置文件或从订阅下载，最后在“概览”页启动服务。也可以照旧手动把 `dist/` 复制到 `/data/adb/mihomo`。

## App

底部五个标签：

| 标签 | 内容 |
| --- | --- |
| 概览 | 服务状态与启动/停止/重启、实时上下行曲线、总流量、连接数、内存、TUN 开关、出站模式；右上角地球按钮打开网页面板 |
| 代理 | 代理组（按 GLOBAL 顺序，`xxx[abc]` 形式的组收进抽屉 abc）、点选切换节点、长按节点单独测速、长按代理组整组测速（带测速动画，不做自动测速）、组名带品牌关键词时显示品牌图标（OpenAI、Anthropic、Claude、Gemini、Google、Meta、Microsoft、Apple、Grok、DeepSeek、Perplexity、Mistral 及通用 AI）、搜索、排序、隐藏不可用节点、落地节点默认只显示中转条目（名字最后一段形如 `v<地区><编号>t` 或 `…u`，如 `<落地>_vhk1u`、`<落地>_vjp1t`，设置里“允许直连落地节点”打开后才显示落地本身）、代理集合的更新/流量与到期 |
| 连接 | 每秒刷新的活动连接、实时速度、筛选与排序、详情、断开单个或全部 |
| 日志 | 按级别实时日志、筛选、暂停、清空 |
| 管理 | 运行方式（Root / VPN）、root 部署、导入本地配置、保存订阅地址一键更新（同 update.sh 下载，并经内核检查后重载；首次自动读取 update.sh 里的地址）、开机自启、端口/局域网/IPv6/嗅探/日志级别/TUN 协议栈、重载配置、更新 GEO、刷新 DNS 缓存、清空 FakeIP、重启或升级内核、测速设置、控制器地址、打开网页面板、界面语言 |

界面支持英文和简体中文，默认跟随系统语言，也可在“管理”页底部切换。Android 13 及以上使用系统的“应用语言”设置（两处互通），通知和快捷设置磁贴同步切换。文案在 `android/app/src/main/res/values/strings.xml`（英文，默认）和 `values-zh/strings.xml`；新增语言时添加 `values-xx/strings.xml`，并在 `Lang.TAGS` 和“管理”页的语言选项里加上它；系统设置所需的语言列表由构建自动生成。

控制器地址默认读取守护进程（或 VPN 模式）写入的 `files/panel.json`；从未运行过时，通过 root（VPN 模式则直接）读取配置文件顶层的 `external-controller` 和 `secret`；切换运行方式时会删除旧的 `panel.json`；也可以在“管理”页手动指定。

部署内容由构建时的 `stagePayload` 任务从 `dist/` 打进 APK 的 `assets/payload/`，附带 sha256 清单（内核例外：它以 `lib/arm64-v8a/libmihomo.so` 的形式打包，因为 Android 只允许 App 执行原生库目录里的文件；root 部署从该目录复制同一份文件，APK 里不会有两份）：`mihomod`、`start.sh`、`stop.sh` 和内核每次安装都会替换（内容相同则跳过），`config.json` 与 GEO 数据只在设备上缺失时写入；`clash_profile.yaml` 和 `cache.db` 永不打包。文件先写成 `.new` 再改名，替换正在运行的二进制也安全；服务运行中替换了守护进程或内核时会在后台自动重启。部署状态与内置版本一致时，管理页只显示一行摘要，点开才显示详情和安装按钮。开机自启会写入 `/data/adb/service.d/mihomod.sh`（Magisk、KernelSU、APatch 通用），开机完成后仅在 `.enabled` 存在时运行 `start.sh`。

停止和重启通过 `setsid` 脱离 App 进程执行，App 随后轮询 `mihomod --status` 直到状态到位。

## 配置文件

两种运行方式共用一份配置：`/data/user_de/0/dev.mihomod.bridge/files/clash_profile.yaml`，位于 App 自己的设备加密存储（device-protected storage）。App 不需要 root 就能读写它；mihomod 以 root 身份直接读取，`config.json` 的 `profile` 默认指向这里。之所以不用普通私有目录 `/data/user/0/…`，是因为那里要等开机后首次解锁才能访问，而开机自启和“始终开启的 VPN”可能在解锁前就要读配置。这份文件受设备密钥加密，但不受锁屏密码保护，与 `/data/adb` 相同。卸载 App 会同时删除它。

导入本地文件和订阅更新都由 App 完成：先用内置内核 `mihomo -t` 检查（VPN 模式检查的是改写 tun 段后的版本），旧文件备份为 `clash_profile.yaml.bak`，服务运行中则立即重载。

从旧版升级时，root 模式下 App 会做一次迁移：若 App 还没有配置，就把 `/data/adb/mihomo/clash_profile.yaml` 复制过来；若 `config.json` 仍指向旧路径，就改成新路径，并在 mihomod 运行中时重启一次。旧文件保留不动，确认无误后可以手动删除。

## VPN 模式（免 root）

在“管理”页把运行方式切到“VPN（免 root）”即可在没有 root 的设备上使用；首次打开 App 时若找不到 `su`，会自动选中 VPN 模式。切换前需先停止当前方式的服务（两者会抢同一组端口）。

- 使用上面的共享配置。下文的 `files/vpn/` 同样位于设备加密存储（`/data/user_de/0/dev.mihomod.bridge/files/vpn/`）。GEO 数据首次使用时从 APK 复制到 `files/vpn/work-dir/`。
- 启动时 `VpnCoreService`（`:bridge` 进程）先由配置生成 `files/vpn/config.yaml`：删掉顶层的 `tun`、`find-process-mode`、`routing-mark`、`interface-name`，追加一个 `file-descriptor: 3`、不做 auto-route、协议栈固定为 gVisor 的 `tun` 段和 `find-process-mode: off`。system 栈（以及 mixed 的 TCP 部分）要经内核里属于本 App 的 socket 应答，而本 App 被排除在自己的 VPN 之外，应答会从真实网络发出，TCP 因此无法建立。其余内容逐行保留。
- 然后用 `VpnService` 建立 VPN（`172.19.0.1/30`、`fdfe:dcba:9876::1/126`，全部 IPv4/IPv6 路由，DNS `172.19.0.2` 由 `dns-hijack` 接管，MTU 9000），并把本 App 排除在 VPN 之外。内核以 App 的 uid 运行，它的出站连接因此直接走真实网络，不会绕回 VPN。
- Android 的 `ProcessBuilder` 会关闭子进程里 stderr 以外的所有描述符，所以由 `libvpnexec.so`（`cpp/src/vpn_exec.cpp`）中转：它监听一个随机命名的 abstract socket，只接受同 uid 的连接，经 `SCM_RIGHTS` 收到 TUN 后放到 fd 3，再 exec 内核。它设置了 `PR_SET_PDEATHSIG`，内核不会比启动它的服务线程活得更久。
- 内核 API 可用后启动通知服务；通知、快捷设置磁贴与 root 模式一致，共用一条通知。在 VPN 模式下 TUN 就是 VPN 本身：通知或磁贴上的“关闭 TUN”会停止 VPN 模式，磁贴在停止状态下点按会重新启动（需要时先打开 App 申请 VPN 权限）。
- 内核异常退出时沿用同一个 TUN 在 1 秒后重启，60 秒内崩溃 5 次则放弃。启动失败的原因写入 `files/vpn/last_error`，在“概览”页和通知里显示；内核输出见 `files/vpn/mihomo.log`。

限制：内核修改 TUN 后无法重新拿到描述符，所以 VPN 模式下“管理”页的 TUN 开关、协议栈和内核升级按钮都不可用（从网页面板修改 TUN 也会断开 VPN，需重新启动）。进程规则不可用；配置里的 `dns.listen` 若是 53 等特权端口会监听失败，只影响局域网 DNS 服务，不影响 VPN 内的 DNS。开机自启请改用系统设置里的“始终开启的 VPN”。

## 工作流程

`start.sh` 写入 `.enabled` 后直接后台启动 `mihomod`。重复运行脚本是安全的：只有成功占用管理 socket 的守护进程会继续启动流程。

守护进程按以下顺序启动：

1. 读取 `/data/adb/mihomo/config.json`。
2. 创建并进入 `/sys/fs/cgroup/mihomod` 独立 cgroup。
3. 启动 Mihomo；Mihomo 使用 `PR_SET_PDEATHSIG` 绑定守护进程生命周期。
4. 从 Clash 配置顶层的 `external-controller` 和 `secret` 读取面板端口和密钥。
5. 将面板信息和通知周期写入 APK 私有目录的 `files/panel.json`。
6. 通过 `am start-foreground-service` 启动通知 App。
7. 等待 `app_start_grace_ms`，然后定时检测 App 的存活 socket。

App 的前台 Service 在运行期间独占名为 `dev.mihomod.bridge.7f3c91.alive` 的 abstract Unix datagram socket。`mihomod` 每隔 `watchdog_interval_ms` 尝试 bind 同一 socket：返回 `EADDRINUSE` 表示 App 仍在；bind 成功表示 App 已死亡，守护进程立即释放探测 socket 并重新拉起 App。其他 socket 错误不会触发误重启。

通知服务启动时只读取一次 `files/panel.json`，运行期间不轮询文件。它按 `notification_refresh_interval_ms` 直接请求 `/traffic`、`/connections` 和 `/configs` 更新通知，并通过 `/configs` 切换 TUN。通知使用紧凑和展开两套自定义布局，显示 TUN 本次持续开启时长、实时上下行、连接数与本次累计流量，并适配浅色和深色主题。持续时间使用 Android 系统 Chronometer 每秒更新，不增加 API 请求或文件 I/O。点击通知按钮后会立即显示切换进度，并在核心接受切换后立刻显示最终状态；关闭 TUN 会清零计时，下次开启重新计时，定时刷新不会用旧状态覆盖切换结果。流程中没有 `/version` 请求或 ready 握手。

APK 还提供 `Mihomo TUN` 快捷设置磁贴。用户从系统的快捷设置编辑页面添加后，可以直接开关 TUN；磁贴会同步显示已启用、已关闭、切换中和服务未运行状态。

Mihomo 异常退出时，只要 `.enabled` 存在，守护进程会在 `mihomo_restart_delay_ms` 后重新启动它。

`stop.sh` 先通过管理 socket 发送关闭命令，再删除 `.enabled`，固定等待 5 秒。守护进程收到 socket 命令、发现 `.enabled` 消失或收到结束信号时，均会依次结束 Mihomo、用 `am stopservice` 停止通知服务（2 秒内未释放存活 socket 则 `SIGKILL` 掉 `dev.mihomod.bridge:bridge` 进程），然后退出并尝试清理独立 cgroup。管理界面在另一个进程里，不受影响。5 秒后 `mihomod`、`mihomo` 或 `dev.mihomod.bridge:bridge` 仍有进程时，脚本会对它们发送 `SIGKILL`。

管理 socket 只接受 root 客户端：

```sh
/data/adb/mihomo/mihomod --status
/data/adb/mihomo/mihomod --stop
```

正常停止应使用 `stop.sh`，以便同时删除 `.enabled` 并执行 5 秒后的兜底检查。

## 配置

`config.json` 支持以下字段：

| 字段 | 默认值 | 用途 |
| --- | ---: | --- |
| `workdir` | `/data/adb/mihomo/work-dir` | Mihomo 工作目录 |
| `binary` | `/data/adb/mihomo/work-dir/mihomo` | Mihomo 可执行文件 |
| `profile` | `/data/user_de/0/dev.mihomod.bridge/files/clash_profile.yaml` | Mihomo 配置文件，与 App 共用 |
| `dashboard_url` | `https://cdash.koi.ci` | 通知打开的面板地址 |
| `watchdog_interval_ms` | `1000` | APK socket 检测间隔 |
| `mihomo_restart_delay_ms` | `1000` | Mihomo 异常退出后的重启等待 |
| `app_start_grace_ms` | `3000` | 拉起 APK 后首次 socket 检测的等待时间 |
| `notification_refresh_interval_ms` | `2000` | APK 更新通知的周期 |

时间字段单位都是毫秒，最大值为 60000。通知周期最小为 500，其余周期最小为 200；超出范围时使用默认值。

`external-controller` 可以写成 `:9090` 或 `127.0.0.1:9090`。无法解析有效端口时使用 9090。点击通知或通知上的“打开面板”按钮会打开原生 App；网页面板可从概览右上角的地球按钮、“管理”页，或长按桌面图标的“网页面板”快捷方式直接打开，它在内嵌 WebView 中加载 `dashboard_url/?hostname=…&port=…&secret=…`，需要 Mihomo 配置允许 `dashboard_url` 来源使用 CORS 和私有网络访问。

## 构建

需要 Android NDK、CMake、Ninja、JDK 17 或更新版本，以及包含 Android 35 平台的完整 Android SDK。构建全部产物：

```sh
./build.sh
```

使用其他 NDK 路径时设置 `ANDROID_NDK_HOME` 或 `ANDROID_NDK_ROOT`。`cpp/build.sh` 固定生成 Android `arm64-v8a`、API 34、静态 C++ 运行库的 `dist/mihomod` 和 `dist/mihomo-vpn-exec`，并检查 ELF 架构和 Android linker。`android/build.sh` 生成 `dist/mihomod-bridge.apk`，并把当时 `dist/` 里的守护进程、VPN 启动器、内核、脚本和 GEO 数据打进 APK（约 35 MB），所以应先构建原生程序再构建 APK。

单独构建 APK 或运行 Android Lint：

```sh
./android/gradlew -p android :app:assembleDebug --no-daemon
./android/gradlew -p android :app:lintDebug --no-daemon
```

Mihomo 自身仍会写入 `work-dir/cache.db` 等运行文件；APK 除启动时读取一次初始配置外，只执行通知和 Mihomo API 所需操作。

代理组图标都在 `res/drawable/ic_brand_*.xml`。AI 品牌来自 [lobe-icons](https://github.com/lobehub/lobe-icons)（MIT），由 `android/tools/svg2vd.py` 转换；其余品牌（[Simple Icons](https://simpleicons.org)，CC0）、通用图标（[Material Design Icons](https://pictogrammers.com/library/mdi/)）和国旗（[country-flag-icons](https://gitlab.com/catamphetamine/country-flag-icons)，MIT）由 `android/tools/gen_icons.py` 按固定版本从 npm 拉取后生成，加图标就往它的 `ICONS` 里加一项，再在 `Brands.BRANDS` 里配关键词。
