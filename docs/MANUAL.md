# Android TV（arm64 + armv7）项目手册

## 已完成事项

详见 [CHANGELOG.md](./CHANGELOG.md)

**请自觉维护**

## 1. 当前项目定位

当前工程是“可编译、可侧载、可在 TV 上浏览骨架 UI”的第一阶段版本。

- 包名：`com.github.gbandszxc.tvmediaplayer`
- `minSdk`：`21`
- `targetSdk`：`34`
- `compileSdk`：`34`
- ABI：`armeabi-v7a`、`arm64-v8a`
- UI：Leanback

## 2. 关键文件结构（当前）

```text
tsm-player/
├─ DESIGN.md
├─ docs/MANUAL.md
├─ settings.gradle
├─ build.gradle
├─ gradle.properties
├─ local.properties
├─ gradlew
├─ gradlew.bat
├─ gradle/
│  └─ wrapper/
│     ├─ gradle-wrapper.jar
│     └─ gradle-wrapper.properties
├─ app/
│  ├─ build.gradle
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/github/gbandszxc/tvmediaplayer/
│     │  ├─ MainActivity.kt
│     │  ├─ data/repo/{FakeSmbRepository.kt,JcifsSmbRepository.kt,SmbConfigStore.kt,SmbFailureMapper.kt}
│     │  ├─ domain/model/{SmbConfig.kt,SmbEntry.kt,SavedSmbConnection.kt}
│     │  ├─ domain/repo/SmbRepository.kt
│     │  ├─ lyrics/{LrcParser.kt,SmbLyricsRepository.kt}
│     │  ├─ playback/{PlaybackService.kt,PlaybackQueueBuilder.kt,SmbMediaItemFactory.kt}
│     │  ├─ sleep/{SleepTimerState.kt,SleepTimerStore.kt,SleepTimerCustomDurationStore.kt,SleepTimerStartupCoordinator.kt,SleepTimerManager.kt,SleepDeviceAdminReceiver.kt,SleepDeviceController.kt,SleepAppExitController.kt}
│     │  └─ ui/
│     │     ├─ TvBrowseFragment.kt
│     │     ├─ TvBrowserViewModel.kt
│     │     ├─ SleepTimerActivity.kt
│     │     ├─ AppFonts.kt
│     │     └─ modal/{TsmModalCoordinator.kt,TsmModalModels.kt,TsmModalBuilders.kt,TsmModalFormValidators.kt}
│     └─ res/
│        ├─ layout/{activity_main.xml,dialog_tsm_modal_shell.xml,item_tsm_modal_list_row.xml,item_tsm_modal_action_row.xml,item_tsm_modal_form_field.xml,view_tsm_modal_progress.xml}
│        ├─ font/{misans_regular.ttf,misans_medium.ttf,misans_bold.ttf,misans_family.xml}
│        ├─ values/{strings.xml,colors.xml,themes.xml}
│        ├─ drawable/{ic_launcher_foreground.xml,tv_banner.xml,bg_modal_panel.xml,bg_modal_surface.xml,bg_modal_surface_focused.xml,bg_modal_list_row.xml,bg_modal_input.xml}
│        └─ mipmap-anydpi-v26/{ic_launcher.xml,ic_launcher_round.xml}
└─ docs/archive/
   ├─ plan/plan.md
   └─ prompt/ReqInit.txt
```

## 3. 常用命令

在项目根目录执行（Windows PowerShell）：

```powershell
# Debug（生成 `armeabi-v7a` / `arm64-v8a` 两个调试 APK，包名后缀 `.debug`）
.\gradlew.bat assembleDebug

# Release（生成 `armeabi-v7a` / `arm64-v8a` 两个签名 APK）
.\gradlew.bat assembleRelease

# Release（规避 lintVital 依赖下载问题）
.\gradlew.bat clean assembleRelease -x lintVitalAnalyzeRelease

# 清理
.\gradlew.bat clean
```

构建需要使用 JDK 17。推荐把本机 JDK 路径写入用户级 Gradle 配置：

```powershell
New-Item -ItemType Directory -Force "$env:USERPROFILE\.gradle"
Add-Content "$env:USERPROFILE\.gradle\gradle.properties" "org.gradle.java.home=<本机 JDK 17 目录>"
```

也可以只在当前 PowerShell 会话临时指定：

```powershell
$env:JAVA_HOME="<本机 JDK 17 目录>"
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat assembleDebug
```

## 4. 产物位置

```text
Debug:
  app\build\outputs\apk\debug\tsm-player-debug-armeabi-v7a-<versionName>.apk
  app\build\outputs\apk\debug\tsm-player-debug-arm64-v8a-<versionName>.apk

Release:
  app\build\outputs\apk\release\tsm-player-release-armeabi-v7a-<versionName>.apk
  app\build\outputs\apk\release\tsm-player-release-arm64-v8a-<versionName>.apk
```

## 5. Release 命令差异说明

1. `.\gradlew.bat assembleRelease`
直接执行 release 构建，沿用当前缓存；会包含 `lintVitalAnalyzeRelease`。

2. `.\gradlew.bat clean assembleRelease -x lintVitalAnalyzeRelease`
先清理再全量构建，且跳过 `lintVitalAnalyzeRelease` 任务。适合当前机器偶发的 TLS 握手失败场景（下载 lint 依赖中断）时使用。

3. 什么时候用哪条
- 网络正常时优先用标准命令：`assembleRelease`
- 出现 `lintVitalAnalyzeRelease` 依赖下载失败时，用 `-x lintVitalAnalyzeRelease` 兜底打包

## 6. 构建变体说明

项目只有 `debug` 和 `release` 两个构建变体，不再区分 flavor；每个构建变体都会按 ABI 拆成两个 APK：

1. `debug`
- 包名：`com.github.gbandszxc.tvmediaplayer.debug`（带 `.debug` 后缀，可与 release 并行安装）
- `android.software.leanback required=false`，可在手机/平板安装侧载调试
- 产物：`armeabi-v7a` 与 `arm64-v8a` 各一包

2. `release`
- 包名：`com.github.gbandszxc.tvmediaplayer`（正式包名）
- 使用签名配置，`required=false` 同样兼容多设备安装
- 产物：`armeabi-v7a` 与 `arm64-v8a` 各一包
## 7. 签名配置与安全

1. 项目已在 `app/build.gradle` 配置 `signingConfigs.release`。
2. 本地使用根目录 `key.properties` 读取签名参数。
3. `key.properties` 已加入 `.gitignore`，不会被提交。

## 8. 当前实现边界

1. 已完成 Media3 播放与后台通知主链路（含 SMB 流读取），并已落地首版播放页元信息/进度/歌词/封面展示。
2. 当前 SMB 浏览按目录逐级访问，尚未实现全库递归扫描聚合能力。
3. 当前播放能力已支持临时队列、默认收藏夹、自定义播放列表和播放历史的本地 SQLite 持久化；项目持久化正在收束到主库 `tsm-player.db`，设置页已支持该主库的本地全量导入/导出与 WebDAV 手动全量上传/下载；`1.0.9` 发布范围包含播放历史、备份恢复、播放页 metadata 回显修复和定位锚点冲突修复；尚未实现复杂歌单管理（重命名、排序、批量移动、自动云同步等）。
4. 内嵌封面（APIC/FLAC PICTURE）与精确标签解析尚未接入专用解析器。
5. 歌词 UI 当前为三行窗口（上一行/当前行高亮/下一行），尚未实现整段滚动歌词与全屏歌词模式。
6. 播放页已支持睡眠定时器、播放模式切换、定位按钮，但相比设计图仍缺少更多遥控器快捷交互。
7. 已可产出已签名 release，但仍建议补充签名校验与安装回归测试流程。
8. 浏览页会为当前激活的 SMB 连接持久化最近浏览目录；应用退到后台或页面重建后，会优先恢复到离开前层级，而不是仅回到连接初始路径。
9. SMB WAV/WAVE 元数据探测已采用 RIFF chunk-aware 快速复制：跳过大体积 PCM，支持位于 `data` 前后的 ID3/APIC；若快速探测未解析到元数据，则回退到完整复制解析。

## 9. 最近 UI/交互更新
0. 项目已增加基础 i18n 资源结构：中文默认资源位于 `app/src/main/res/values/strings.xml`，英文资源位于 `app/src/main/res/values-en/strings.xml`。新增用户可见文案时必须同步维护两个文件，避免在 Kotlin 或 XML 中继续写死可见中文；`LocalizationResourcesTest` 会校验英文资源 key 与默认资源一致，并禁止布局 `android:text` 继续硬编码中文。设置页“显示设置 > 语言”支持“跟随系统 / 中文 / English”手动切换，偏好持久化到主库 `tsm-player.db` 的 `ui.app_language`，`BaseActivity` 会在 Activity 创建和恢复时应用或刷新语言上下文。
1. SMB 浏览页的“播放控制”面板已移到“文件浏览”上方，结构顺序调整后仍保留原始按钮状态与焦点关系，便于用户先快速触达播放相关操作再滚动到文件列表。
2. 播放页底部按钮栏在“返回文件页”后新增 `btn_locate`（文本“定位”），采用 `bg_button_light_yellow` 并复用 `#3A2A00` 字色，保持现有焦点链（`nextFocusUp` 指向进度条）。该按钮将用于快速跳回当前播放曲目的目录，补全“播放目录定位”能力。
3. 播放页默认进入时焦点停在播放进度条，进度条按上可选中封面图；封面选中时会显示 3px 高亮直角边框，也支持点击/确认键进入图片全屏预览。播放页非全屏封面仍保留方形 `centerCrop` 裁切；全屏预览改用独立覆盖层，背景为同图铺满屏幕后的模糊图层，前景为原图 `fitCenter` 适应屏幕显示，不裁切原图内容。音频无封面时会全屏显示缺省封面图，触屏点击全屏图片任意位置可退出预览，遥控器返回键可退出预览。
4. 设置页左侧分类已区分“当前已进入分类”和“遥控器焦点”：当前分类显示左侧蓝色竖线与低亮底色，焦点项显示亮蓝填充与描边；当两者重合时同时保留竖线和焦点框，避免用户把未确认的焦点移动误认为已切换菜单。
5. 根目录 `DESIGN.md` 现在是当前 UI/交互设计规范，Android XML 样式已抽取为 `@color/ui_*`、`@dimen/ui_*`、`@style/Tsm*` 与可复用 `@drawable/bg_*`。后续 UI 修改需优先引用这些 token，避免新增通用硬编码样式。
6. 播放页 SeekBar 长按左右键快进/快退已改为“轻量预览 + 节流提交”：进度条与时间文本会跟随遥控 repeat 连续更新，实际 `seekTo` 会合并为约 250ms 一次，并在松手或短暂停顿后提交最终位置；预览态和最终提交后的短暂窗口内会屏蔽播放器旧进度回调对 UI 的覆盖，避免向右快进/向左快退时出现反向跳变；进度条精度提升到 10000 档，以改善一小时以上长音频在低配电视上的跳变感。
7. 播放页底部按钮栏已在”下一首”和”收藏”之间新增 `btn_play_mode`。播放模式默认为顺序播放，按 OK 依次切换”顺序播放 / 单曲循环 / 列表循环 / 随机播放”；按钮常驻 VectorDrawable 图标，采用播放中”暂停”同系颜色，未聚焦时为 icon 居中的紧凑矩形，获得焦点时展开显示短文字，切换后在播放页右上角显示 2 秒项目风格轻提示。播放模式不持久化，新建普通播放队列会重置为顺序播放。`btn_locate` 也改为紧凑图标按钮，未聚焦显示准星图标，聚焦时展开”定位”，继续使用黄色提醒型背景。
8. 播放页底部按钮栏在”收藏”和”歌词全屏”之间提供 `btn_sleep_timer` 睡眠定时入口。未开启时显示睡眠图标（紧凑居中）；开启后显示睡眠图标与剩余分钟数字，宽度自动扩展。点击按钮进入睡眠定时设置页，可选择 15/30/60/120 分钟预设或手动指定小时和分钟。设置页提供”开启/更新/关闭”操作。应用首次启动时会弹窗提示授权设备管理权限（用于定时结束时息屏），也可在设置页”应用设置”中重新授权。
9. 播放页底部按钮栏的 `btn_prev`、`btn_play_pause`、`btn_next` 已从文字按钮改为纯 VectorDrawable 图标按钮，聚焦时也不展开文字；定稿图标为上一首 A、播放/暂停 A、下一首 A。`btn_lyrics_fullscreen` 与 `btn_back_to_browser` 改为默认紧凑图标、聚焦展开文字，定稿图标分别为歌词全屏 C（四角全屏 + 文本横线）与返回文件夹 A（文件夹 + 左箭头），颜色沿用原按钮样式。
10. 播放页底部按钮栏已在播放模式与睡眠定时之间增加“收藏”按钮，红色 danger 样式默认折叠为爱心图标，聚焦时展开文案；短按可加入/移出默认收藏夹，长按可选择已有播放列表或新建播放列表并加入当前歌曲。
11. SMB 浏览页“播放控制”行已在顺序播放前新增“收藏”入口按钮，点击会进入 `FavoritesActivity`。浏览页收藏、顺序播放、随机播放按钮未聚焦时折叠为图标，获得焦点时展开显示文案，右侧“回到当前播放/继续上次播放”按钮仍使用 `0dp + weight=1` 自适应剩余宽度。
12. `FavoritesActivity` 已实现收藏页宫格与歌曲列表：入口页第一个 tile 为“添加播放列表”，之后显示默认收藏夹与自定义播放列表；tile 会按多行宫格换行，封面优先使用最后加入歌曲 artwork，缺失时使用 `default_cover`。点击播放列表进入纵向歌曲列表，点击歌曲会从当前收藏列表构建 Media3 队列并跳到所选 index 播放；右侧删除按钮与失效歌曲确认弹窗都只移除收藏记录，不删除 SMB 原文件。复杂歌单管理（重命名、排序、批量移动、云同步等）仍未实现。
13. 播放页与全屏歌词页在自动切歌后，如果新歌首句歌词尚未到达，歌词滚动视口会先回到顶部等待首句高亮，不再沿用上一首歌曲结束时的滚动位置，避免首句出现时突兀跳回。
14. 收藏页播放队列按所选歌曲的 SMB 来源配置过滤，避免不同 NAS、账号、共享路径或 SMB 版本混入同一 Media3 队列；无来源配置的歌曲只与同样无来源配置的歌曲组队。收藏数据库使用 `track_key` 将 `mediaId` 与来源配置组合成稳定身份，因此同一路径来自不同来源时可同时收藏，默认收藏状态和移除操作不会串源。失效歌曲移除提示改为保守触发：空播放地址可直接提示，播放器错误仅在明确文件/路径不存在时提示移除；空播放列表焦点回落到右上角返回按钮。
15. SMB 浏览页“收藏 / 顺序播放 / 随机播放”三个紧凑按钮的未聚焦态已改为和播放页底部按钮栏一致的布局实现：按钮保持固定矩形宽度，折叠态图标通过 overlay 视觉居中，不再出现 icon 相对矩形向左偏的问题。
16. `FavoritesActivity` 的歌曲列表已补齐遥控器可达操作：整行继续支持触摸点击直接播放；遥控器模式下右侧新增绿色播放按钮，并将播放/删除都收敛为方形 icon-only 按钮，初始焦点会落在首行播放按钮。收藏页歌单 tile 封面也补齐了多级回显链路：先取最近有 `artworkUri` 的歌曲封面，再尝试播放页封面缓存、内嵌封面与同目录封面图，最后才回退到 `default_cover`。
17. 项目已新增统一的 TV 自绘 modal 体系，替换播放页、收藏页、SMB 连接管理、设置输入框、睡眠权限提示、更新确认框与下载进度框中的原生 `AlertDialog` / `ProgressDialog`。新 modal 统一采用深色面板、蓝色焦点和项目按钮语义，Back 关闭后会恢复打开前焦点。公共组件位于 `ui/modal` 包下，包含 `TsmModalCoordinator`（协调器）、`TsmModalModels`（数据模型）、`TsmModalBuilders`（便捷构建）和 `TsmModalFormValidators`（表单校验）。
18. 播放页长按“收藏”打开的“选择播放列表”弹窗已做两项修正：列表行之间补齐与文件列表一致的垂直留白，避免行块过于紧贴；在“加入现有播放列表”或“新建播放列表并加入”后，当前 modal 会立即刷新列表状态，新歌单和刚加入的歌单都会立刻回显“已在该播放列表中”，无需退出重进。
19. 收藏页与 SMB 连接管理的删除交互已收敛到统一 confirm 规范：收藏页歌曲行右侧”删除”按钮现在会先弹确认框，仅移除当前播放列表中的收藏记录；进入自定义播放列表后，右上角会在”返回”左侧显示红色”删除播放列表”按钮，确认后删除该自定义歌单及其收藏记录，默认”收藏夹”不显示此按钮也不可删除。SMB 浏览页”连接管理”弹窗在已保存的当前连接场景下会新增红色”删除当前连接”，确认后删除该保存连接并自动回落到其它已保存连接或未配置状态。播放页短按红色”收藏”按钮从默认收藏夹移除当前歌曲仍保持特例，不追加 confirm。
20. SMB 浏览页文件列表已增加文件大小和最后修改时间展示；顶部工具区收敛为”刷新当前目录”和排序下拉，默认按文件名升序排序，目录始终位于文件前，`..` 始终固定最上且不显示大小/修改时间占位。缺省大小或修改时间显示为居中的 `--`，真实值保持右对齐。排序下拉面板为轻量锚定式浮层，支持六种排序：文件名 ↑/↓、文件大小 ↑/↓、修改时间 ↑/↓，选中后立即应用并收起；触屏点击下拉框外区域只关闭浮层，不触发重排序，也不透传到底层列表或按钮。
21. SMB 浏览页排序下拉面板在下方可见高度不足时会自动下滚页面，保证六个排序选项完整显示；面板展开期间，上下方向键焦点限制在排序选项内部，避免在最后一项继续向下时误跳到文件列表。
22. 设置页新增“备份恢复”分类。备份范围为应用主 SQLite 数据库 `tsm-player.db`，当前包含收藏/歌单、播放历史、SMB 连接、浏览锚点、UI 设置、播放恢复状态、睡眠设置和 WebDAV 配置；歌词/封面磁盘缓存仍视作缓存，不进入备份。旧 `favorites.db`、`smb_config` DataStore 和旧 SharedPreferences 会在对应新表/键为空时渐进迁移进主库，迁移后新读写以 `tsm-player.db` 为权威源。本地“导出本地备份”会打开系统文件保存器，由用户选择保存位置后写入当前主库；“导入本地备份”会打开系统文件选择器，由用户选择备份文件后校验主库核心表结构，确认后覆盖当前主库。WebDAV 配置只包含 URL、用户名和密码；URL 表示 WebDAV 目录地址，需要子目录时直接写进 URL，不再单独配置远端目录。设置页提供“测试 WebDAV 连接”，通过 HEAD 请求确认目录是否真实存在，并提示 HTTP 状态、认证失败、URL 不存在、服务器不支持 WebDAV、网络超时或 TLS/SSL 等详细原因；当 URL 指向的目录不存在时，会递归确认上级目录并通过 MKCOL 自动创建缺失目录，成功后提示已创建目录，创建失败会提示权限、上级目录或服务器错误。坚果云等服务可能对不存在目录的 OPTIONS 仍返回 200，因此目录存在性不得仅依赖 OPTIONS。“上传到 WebDAV”会先确保 URL 目录存在，再生成本地全量备份，并以固定文件名 `tsm-player.db` 手动上传到该 URL 下；“从 WebDAV 下载并恢复”会下载同名文件到临时位置，校验后覆盖当前主库。该功能不做自动同步、后台轮询或启动时自动恢复。
23. SMB 浏览页连接失败策略已调整为“自动尝试 + 失败熔断 + 手动刷新重试”：进入当前连接时网络类失败会按指数退避最多尝试 3 次，仍失败则 Toast 提示并在页面内显示错误；随后当前连接进入进程内失败锁定，自动路径恢复、目录切换和定位不会继续刷新 SMB。用户点击“刷新当前目录”时才会触发一次新的 3 次退避重试；退出软件后锁定状态随进程重置。
24. SMB 连接配置回显已优化：在用户名或密码输入非空内容时会自动取消“访客 / 匿名”；连接管理的“编辑/新建/切换/删除”操作点击后会关闭旧操作面板，避免保存、切换或删除完成后仍停留在旧连接页；切换连接成功后列表弹窗即时关闭；删除最后一个已保存连接后浏览页回到未配置/根目录连接管理状态，便于直接新建连接。
25. SMB 浏览页“播放控制”行已在“收藏”右侧新增黄色“历史”入口按钮，未聚焦时只显示历史图标，遥控器聚焦时展开“历史”文字。历史记录写入主库 `tsm-player.db` 的 `play_history` 表，最多保留最近 1000 条，同一来源同一路径歌曲重复播放会更新时间而不新增重复记录；历史页按最近播放时间倒序分页展示，一页 50 条，支持按歌曲文件名、标签歌曲名、歌手名、专辑名模糊搜索。
26. 播放页“定位”按钮现在会以当前 Media3 播放项作为显式焦点目标：回到 SMB 浏览页加载当前播放文件所在目录后，优先聚焦当前播放文件，并覆盖该目录旧焦点锚点，避免从播放列表第 1 首进入后切到第 3 首时仍回到第 1 首。
27. 浏览页右上角在“设置”左侧新增来源模式按钮，默认网络，选择会持久化；未聚焦时只显示切换图标，遥控器聚焦时展开切换目标文字（网络模式显示“本地”，本地模式显示“网络”）。本地使用主共享外部存储目录树，隐藏根级连接管理与 Menu 连接管理入口；排序、焦点锚点、播放、收藏、历史、定位、同名 LRC、内嵌标签和同目录封面继续复用现有链路。本地首次进入会引导系统“所有文件访问权限”，未授权时显示“前往授权”。
27. 播放页“定位”、列表页“历史”和“回到当前播放/继续上次播放”三类按钮配色已统一到 `TsmButtonWarning`：默认黄色、聚焦深黄色加描边，文字和图标统一使用深色提醒文本色，避免同一语义按钮出现白色图标与深色文字混用。
28. SMB 浏览页播放控制区的收藏、历史、顺序播放、随机播放四个紧凑按钮在聚焦展开时改为按当前语言文案 `wrap_content` 自适应宽度，并保留最小宽度约束：收藏、历史等短按钮使用较短的 96dp 最小宽度，顺序播放、随机播放等长文案按钮使用 132dp 最小宽度；英文模式下 `History`、`Play in Order`、`Shuffle` 等文案不再因为固定宽度过窄而换行。
29. “继续上次播放”重建 Media3 队列时会恢复当前歌曲保存的标题、艺术家和专辑；若艺术家或专辑缺少真实元信息，则按文件列表播放同一规则回退为 SMB 共享名/主机和父目录名。播放页暂停或切到全屏歌词等其它页面前保存快照时，会优先保存当前页面最终显示的 metadata，避免返回播放页后艺术家/专辑丢失或从真实标签退回为空值。
30. 设置页左侧分类列表已改为标题固定、分类列表单独滚动；小屏触摸设备可纵向滑动触达“关于”等底部分类，遥控器焦点移动仍会自动滚动到可见区域。统一沉浸式全屏逻辑在主题层与 Activity `setContentView` 前共同声明 display cutout 策略，公共全屏 Modal 和设置页自定义全屏 Dialog 也会对独立窗口应用相同策略：Android P/Q 使用 `shortEdges`，Android R 及以上使用 `always` 并关闭 decor 的系统窗口适配，避免刘海屏横屏左侧继续被系统预留为只有背景、没有页面内容的安全区。
31. 设置页“显示设置 > 全局缩放”已从点击条目循环下一档，改为点击后打开统一 modal 外壳中的步进控件；中间以文本框样式回显当前倍率，左右 `-` / `+` 按钮按 5% 即时调整，支持 80% 到 120%。调整时设置页和当前 modal 会同步缩放以提供即时预览；底部“确认”保留当前倍率，“取消”、Back 或外部关闭会恢复打开前倍率。设置项说明文案改为直白解释“倍率高则字大信息密度低，反之字少信息密度高”。
32. 全部交互界面补齐动效与微交互，且触屏与遥控器严格隔离，可复用逻辑收敛到 `ui/UiMotion.kt`。触屏点按按钮/文件行/设置项/modal 行时，由真实触摸（`MotionEvent`）驱动一层 overlay 色 `RippleDrawable`（`foreground`）产生“涟漪 + 加深/提亮”，并使用控件现有背景 Drawable 的副本作为 ripple mask 复用圆角 alpha 轮廓，不使用可能在 selector 背景上误裁内容的 `clipToOutline`；遥控器 OK 键不产生 `MotionEvent`，因此该反馈物理上不会在遥控器触发。释放后清除 ripple foreground，遥控器 OK 的 pressed 态不会触发 ripple。彩色/高亮面（蓝/绿/红/黄/琥珀、modal 主/危险按钮）使用 `@color/ui_press_overlay_dark`（加深），深色中性面（文件行、暗按钮、歌单 tile、modal surface/list row/input、设置项、睡眠预设）使用 `@color/ui_press_overlay_light`（提亮）。遥控器聚焦“展开文字”按钮（浏览页紧凑按钮、播放页底部展开按钮）时，宽度以 Material decelerate（展开约 200ms）/ accelerate（收起约 150ms）非线性动画过渡；图标统一使用 Button compound drawable，收起态清空文字与 drawablePadding，并按 `(collapsedWidth - iconWidth) / 2` 对称计算左右内边距使图标严格几何居中；展开时恢复对称 padding 与图文间距。文字强制单行，并在图标和文字都就位后测量展开宽度；展开过程裁切原文而不逐帧重算省略号，避免收起错位、展开目标偏窄、播放页高度跳变和文案跳变。动画由 `ValueAnimator`/Choreographer 跟随设备 VSYNC，不固定 60 FPS；90/120/144 Hz 设备会按实际刷新率取样，相邻帧舍入为同一整数宽度时跳过重复 `requestLayout()`，减少高刷下整行重复测量。每次状态切换会先取消同控件的旧动画，避免快速切焦竞争。触屏模式、未布局或宽度为 0 时直接落定目标宽度不播动画，保证单测同步契约与触屏互斥。动效自动遵守系统“动画时长缩放”。`foreground` 涟漪在 API 23+ 渲染，API 21–22 为 no-op。详细规范见 `DESIGN.md`“动效与微交互”小节。
33. `BaseActivity` 会在 Android 6.0 及以上请求当前物理分辨率所支持的最高刷新率 display mode，不跨分辨率切换；因此高刷实机可让 Choreographer 动画按 90/120/144 Hz VSYNC 取样。最终模式仍受系统省电、温控和外接显示器策略控制。MuMu 当前仅暴露 60 Hz mode，模拟器只能用于 60 FPS 帧耗验证。
34. 文件浏览新增列表 / 宫格切换并全局记住最后选择，NAS 与本地来源共用。视图按钮默认只显示当前模式 SVG，聚焦后展开当前模式文案“列表视图 / 宫格视图”，图标和文字都不表示待切换目标；点击后立即回显新的当前模式。宫格列数会随 80%–120% 全局缩放后的可用宽度自动调整，卡片仅显示封面/类型图标和文件名；目录显示文件夹 SVG，音频优先显示同目录或内嵌封面，无封面时显示音频 SVG，不使用 `default_cover`。宫格封面复用播放页内存与内容寻址磁盘缓存，同内容只保存一份；SMB 内嵌封面使用独立的严格局部标签探测，不会因解析失败而复制完整音频。播放页、收藏页和宫格统一采用尺寸探测后采样解码，缓存 Bitmap 最长边限制为 1024px，避免 5K 等高分辨率封面在 ARGB_8888 解码后膨胀到百兆像素缓冲并触发 Canvas 崩溃。

## 10. 浏览导航增强

浏览页从文件区按上返回播放控制时会露出完整标题，NAS 根目录继续按上可到连接管理并回到顶部。排序选项的四向焦点留在浮层内，关闭后回到排序按钮。侧栏、播放工具栏、睡眠定时与公共弹窗在窄视口内随焦点滚动，设置、收藏和历史列表的滚动容器不单独接收遥控器焦点。通用交互规则见 [DESIGN.md](../DESIGN.md)。

当前在 TV 浏览页中，当目录项过多时可以长按确认进入快速定位模式。模式提示改为根布局右下角悬浮层，不再跟随长列表一起滚动，因此长按进入后会稳定显示“快速定位模式 xx%”和临时比例条；方向键仍保持上下整屏跳、左右 10% 分段跳，确认键接受落点、返回键取消。快速定位的计算与状态由 `TvBrowserViewModel` 驱动，UI 仅负责展现悬浮提示层以及进度数字。

为兼容电视实机遥控器的长按重复事件，浏览页在“长按确认进入快速定位模式”后，会在该次确认键释放前临时屏蔽残余确认事件，避免模式刚出现就被同一次长按立刻接受退出。

文件列表渲染已增加“目录内容指纹”门控：只有目录路径或条目内容真正变化时才重建整表；单纯的焦点移动、锚点写回、快速定位落点变更只做焦点更新，不再反复 `removeAllViews + inflate`，以降低电视端长按方向键连续滚动时的焦点丢失与卡顿风险。

列表 / 宫格切换、宫格列数或缩放后的可用宽度变化会纳入渲染指纹并触发必要重建；宫格快速定位的整页跳转数量按“可见行数 × 当前列数”计算，保持与列表模式一致的整屏跳转语义。

文件宫格最小卡片宽度为 116dp。960dp 宽的横屏使用默认 100% 缩放时每行显示 6 张，窄视口与 120% 缩放档位按可用宽度自动调整列数。

浏览页已保证 `MENU` 键在任意焦点位置（文件项、顶部按钮、快速定位模式）都可触发“连接管理”。

目录焦点会在 `SmbConfigStore` 中以“连接命名空间 + 目录路径”为粒度保存锚点，返回同一路径时由 ViewModel 恢复焦点到离开前的条目；若条目已失效则按历史 `anchor.index` 回到最近可用位置（clamp 到列表范围），并继续提示“目录内容已变化，已回到开头”。

当 `activeConnectionId == null`（未保存/临时配置）时，ViewModel 会基于 `host/share/path/username/guest/smb1Enabled` 生成稳定且不含密码的指纹命名空间，避免不同临时连接共享同一空锚点空间。

设置页的 “清理缓存” 会调用 `SmbConfigStore.clearBrowseCache()`，除了歌词与封面磁盘缓存还会重置这些目录焦点锚点，缓存清除后需要重新浏览一次才能再生成新锚点。

## 11. 单测基线状态
截至 `2026-04-06`，此前记录在长列表导航计划中的 3 个 `Track9` 相关“基线失败”已不再复现，当前 `.\gradlew.bat testDebugUnitTest` 可通过，不再将它们视为已知失败项。

## 12. 应用内更新检测

应用启动进入主界面时会在本进程内自动检查一次 GitHub 最新 Release；启动自动检查为单次、无重试，未发现新版本或网络异常时保持静默。若同次启动需要展示睡眠权限提示，自动检查会等权限提示关闭后再执行，避免启动期多个全屏 modal 叠加导致弹窗闪现或焦点被抢。设置页“关于”分类下也提供“检查更新”手动入口，手动检查不受稍后策略影响。检测逻辑直接解析公开 Release 页面：先访问 `/releases/latest` 获取最新 tag，再访问 `/releases/expanded_assets/<tag>` 读取 assets HTML，不依赖 `api.github.com` REST API。随后读取当前 `BuildConfig.VERSION_NAME` 与设备 ABI，在 Release assets 中匹配命名为 `tsm-player-release-<abi>-<versionName>.apk` 且版本号更高的安装包。

若发现新版本，会弹窗询问是否下载；更新提示和稍后时间选择不显示左上角分区标签。“稍后”“下载并安装”及稍后时间选项均支持遥控器确认和触屏点按；更新提示或稍后选择列表可通过 Back 或触摸遮罩直接忽略，不写入稍后策略。选择“本次”只跳过当前进程中的下一次自动提示；选择“7天”会在到期前跳过所有自动更新提示，即使期间发布了更高版本也不提示，到期后重新检测最新版本；选择“下个版本”只跳过当前发现版本，若之后检测到更高版本会重新提示。用户确认下载后前台显示下载进度弹窗，内容包含文件名、实时网速、已下载/总大小和蓝色从左向右填充的进度条，不再显示百分比，也不使用系统流动进度背景。下载任务会从 APK 响应头读取 `Content-Length` 作为总大小；若服务器未返回总大小，则保守显示已下载大小并保持稳定轨道。下载完成后通过系统 APK 安装页面继续安装。APK 临时保存在 `cacheDir/updates/`，并通过 `FileProvider` 只授权该缓存目录给系统安装器读取。

Debug 包在设置页“关于”分类下提供“预览启动更新提示”和“预览更新下载样式”入口。“预览启动更新提示”会展示与开屏自动更新一致的新版本提示和“稍后”时间选择效果，不访问 GitHub Release、不下载真实 APK，也不会写入真实稍后策略；点击预览弹窗的“下载并安装”只会提示预览模式不会下载或安装。“预览更新下载样式”只模拟下载状态并展示同一套进度弹窗，不访问 GitHub Release、不下载真实 APK，也不会触发安装；Release 包不会显示这些入口。

## 13. GitHub Actions 发版

正式发版统一在 GitHub 的 **Actions → 发布 Android APK → Run workflow** 执行，选择 `main`。

- **发布新版本**：在 `main` 上填写目标 `version` 和 Markdown `release_notes`。版本号高于源码版本时，工作流更新 `app/build.gradle` 的 `versionName` 并将 `versionCode` 加 1。构建和签名校验通过后，工作流把版本提交推送到 `main`，从同一提交创建 `v<version>` Release。源码已填写目标版本且标签尚未创建时，沿用源码中的 `versionCode`。
- **覆盖同版本**：填写已有版本的 `version`，勾选 `overwrite`。工作流从现有 `v<version>` 标签重新构建并替换两个 APK，保留标签和 `versionCode`。`release_notes` 留空时保留原说明，填写时更新发布说明。

也可以在 PowerShell 中用 GitHub CLI 触发。使用 `-F` 从 Markdown 文件读取多行更新日志。

```powershell
gh workflow run release.yml --ref main -f version=1.2.1 -F "release_notes=@release-notes.md"
gh workflow run release.yml --ref main -f version=1.2.0 -f overwrite=true
```

工作流使用 JDK 17 和 Gradle 依赖缓存，直接执行 `:app:assembleRelease`，并校验两个发布 APK 和签名证书。发布后在对应 Release 确认这两个附件均可下载。

- `tsm-player-release-armeabi-v7a-<version>.apk`
- `tsm-player-release-arm64-v8a-<version>.apk`

## 14. GitHub Actions 签名配置

仓库的 Actions Secrets 通过 `gh secret set` 从标准输入配置。

- `ANDROID_RELEASE_KEYSTORE` 保存正式发版 keystore 的 Base64。
- `ANDROID_RELEASE_SIGNING_PROPERTIES` 保存 `storePassword`、`keyPassword` 和 `keyAlias` 三行 Java Properties 文本的 Base64。工作流会补上 `storeFile`。
- Actions 变量 `ANDROID_RELEASE_CERT_SHA256` 保存正式发版证书的 SHA-256 指纹。可通过 `gh variable set` 配置，用于检查每个发布 APK 是否与已发行版本使用相同证书。

## 15. 睡眠定时器

播放页底部按钮栏提供睡眠定时入口（位于"收藏"和"歌词全屏"之间）。未开启时显示睡眠图标（紧凑居中）；开启后显示睡眠图标与剩余分钟数字，分钟向上取整，宽度自动扩展。点击按钮进入睡眠定时设置页，可选择 15、30、60、120 分钟预设，或手动选择小时和分钟。自定义小时/分钟滚轮支持遥控器上下键，也支持触屏单指上下滑动；触屏采用反向滚动，上划数字变大，下划数字变小。遥控器在分钟滚轮按右键会进入"开启睡眠/更新睡眠"按钮，而不是落到返回按钮。应用会保存最近一次成功开启/更新的自定义时长，未开启睡眠定时时再次点击"自定义"会默认回显该时长；已有定时优先回显当前定时值。

睡眠定时依赖后台播放服务存活。只要播放器仍在后台播放，倒计时会继续，到点后保存当前播放快照、停止播放、退出应用，并通过设备管理权限请求电视睡眠或息屏。如果设备管理权限未授权，到点仍会停止播放并退出应用，但不能保证电视息屏。应用完全退出后重新冷启动时会清除未完成的睡眠倒计时，不恢复上次睡眠状态；最近一次自定义时长会继续保留。该功能不承诺真正断电关机，也不使用 Android 12+ 精确闹钟权限。

首次启动应用时会弹窗提示授权设备管理权限，用户可选择"去授权"或"暂不授权"。未授权时仍可正常使用播放器和睡眠定时功能（仅不能息屏）。设置页"应用设置"分类下提供"睡眠权限"条目，可查看当前授权状态并重新打开授权页面。

## 16. 版本 1.1.0

新增本地音乐播放支持，文件页可切换宫格或列表展示；优化 WAV 格式音频封面加载，以及遥控器聚焦按钮的展开动画。

## 17. Launcher 图标资源

当前优化版图标源图为 `docs/icon/icon_raw_v2.png`，保留了“TV 音乐播放器 + 可爱看板娘 + 二次元手游图标”的主旨，并将看板娘、耳机、遥控器和云朵主体收进 Android adaptive icon 安全区，减少电视 Launcher 圆形或圆角遮罩裁切。原始 Gemini 版本仍保留在 `docs/icon/icon_raw.png`，便于回退或对比。

图标候选和裁切预览保存在：

```text
docs/icon/icon_candidate_1.png
docs/icon/icon_candidate_2.png
docs/icon/icon_candidate_3.png
docs/icon/icon_candidates_preview.png
docs/icon/icon_final_preview.png
```

重新生成 Android 图标资源时，在项目根目录执行：

```powershell
.\docs\icon\generate_android_icons.ps1 -SourcePath docs/icon/icon_raw_v2.png -ResRoot app/src/main/res
```

脚本会更新 `mipmap-mdpi` 到 `mipmap-xxxhdpi` 下的 `ic_launcher.png`、`ic_launcher_round.png` 和 `ic_launcher_foreground.png`。生成后需至少执行 `.\gradlew.bat assembleDebug` 确认 Debug APK 可打包。

## 18. 代码质量专项（refactor/code-quality 分支）

2026-08-15 在 `refactor/code-quality` 分支完成一轮全局代码 review 与改造，前提是功能与交互逻辑不变，共 5 个批次提交：

1. **死代码清理**：删除生产代码中无引用的 `FakeSmbRepository`、`TsmModalBuilders`、`FavoritePlaylistChoiceAdapter` 与若干无调用方法；同步删除 7 条无引用字符串（中英）、1 个 drawable、1 个 color、3 个 dimens、1 个 style，并同步 `DESIGN.md` token 表；移除未直接使用的 `recyclerview` 显式依赖（leanback 传递提供，`appcompat` 因 `fontFamily` attr 依赖保留）。
2. **数据层**：`FavoritesDbHelper` 改为按 applicationContext 进程级共享单连接（`FavoritesDbHelper.shared()/resetShared()`），修复各 Store 重复开库与 `ensureDefaultPlaylist` 误关共享库的问题；`AppSettingsDbStore` 新增 `inTransaction` 批量写入；`SmbConfigStore` 全部 suspend 方法切 `Dispatchers.IO`、legacy 迁移一次性标志、多写合并单事务、迁移解码失败增加日志；`SleepTimerStore` 增加原始状态 1s 短缓存（播放页 300ms ticker 不再反复查库）；`LastPlaybackStore` 读写合并单事务。备份导入前 `resetShared` 关闭旧连接，替换主库后自动重开，避免旧页缓存。
3. **播放层**：`SmbContextFactory` 按 `SmbConfig` 缓存 `CIFSContext`（连接复用），四处重复的 `buildContext` 收敛到工厂；`SmbAudioMetadataProbe` 内存缓存改 16MB 字节预算 LruCache、miss 集合封顶、`probeArtwork` 读穿复用 `probe()` 缓存；`PlaybackArtworkCache`/`PlaybackLyricsCache` 磁盘键由 `String.hashCode` 改 MD5（防碰撞串图/串歌词），内存缓存按字节/条目数封顶；`SmbDataSource` 增加预读世代标记修复复用实例时旧预读线程污染新队列的竞态；`PlaybackService` 切歌快照主线程采集、IO 落盘，睡眠到点路径保持同步写盘。
4. **UI 层**：播放页收藏状态按曲目 key 记忆化、歌词渲染 timeline+高亮行未变时跳过重建、进度文本去重；浏览页状态收集绑定 `viewLifecycleOwner`、工具栏按钮按组合 key 去重、目录指纹增加列表恒等短路、`SimpleDateFormat` ThreadLocal 复用；收藏页歌单 tile 查询移出主线程、Back 关闭弹窗后重置去重闩；历史页查询切 IO；设置页缓存统计/清理切 IO；五个页面的 `MediaController` future 回调增加释放竞态守卫。
5. **安全加固**：`AppUpdateManager` 单一 `MainScope` + Activity 存活守卫 + APK 临时目录清理；WebDAV 上传分块传输防 OOM、URL 解析错误映射为可读提示；`MainActivity` 定位 Intent 改进程内随机 token（凭据不再进 exported 组件 extras）；新增 `res/xml/backup_rules.xml` 与 `data_extraction_rules.xml` 将含明文凭据的主库排除出 Android 云备份（设备直连迁移保留）。

注意事项：封面/歌词磁盘缓存键格式升级为 MD5，升级后首次使用视为缓存未命中（旧文件等待“清理缓存”或系统回收）；`FavoritesDbHelper.shared()` 语义要求新代码不要再直接 `FavoritesDbHelper(context)` 长期持连接。全部改动通过 `testDebugUnitTest`（247 项）与 `assembleDebug` 双 ABI 打包验证。


## 19. 液态玻璃视觉 Demo（feature/liquid-glass 分支）

2026-11-15 在 `feature/liquid-glass` 分支完成整体视觉从"实色大色块"向"深色液态玻璃"的换装 Demo，**整体布局与交互结构不变**，只动材质、透明度与焦点动效。方向由产品负责人指定；PRODUCT.md 的 anti-reference 已同步修订（禁亮色玻璃拟态，深色液态玻璃为正式方向）。

1. **玻璃 token**：`colors.xml` 新增 `ui_glass_*`（panel/panel_strong/panel_deep/panel_muted/item/item_focus/sidebar 半透明填充 + rim_light/rim_soft 白光描边 + gloss_top/gloss_bottom 顶部光泽）与 `ui_ambient_scrim(_deep)`；`dimens.xml` 新增 `ui_stroke_glass_rim 1.5dp`、`ui_stroke_hairline 1dp`。焦点语义描边沿用既有 `ui_accent_*_stroke`，未改。
2. **玻璃配方（纯 XML，全设备可用）**：外层白光渐变 rim + 内层内缩 `ui_stroke_glass_rim` 玻璃底 + 内层 gloss 渐变，焦点态换玻璃亮面填充 + gloss + 语义描边。改造 16 个 `bg_*` drawable：`bg_panel`、`bg_file_item`、`bg_playlist_tile`、`bg_button_dark`、5 个彩色按钮（实色语义填充 + 顶部光泽，不玻璃化）、`bg_modal_panel/surface/surface_focused/input`、`bg_browser_sort_dropdown`、`bg_playback_toast`、`bg_settings_category/entry`；新增 `bg_ambient_fallback.xml` 深色渐变兜底。浓度红线：面板 ≥70%、modal/浮层 ≥80%、条目 ≥60%（DESIGN.md Elevation & Depth）。
3. **氛围底 `ui/AmbientBackdrop.kt`**：当前播放封面缩样 ≤160px → 复用 `BitmapBlur.blur(radius=14)` 一次性 CPU 模糊 → RGB_565 小缓存（LruCache 3 张）→ `TransitionDrawable` 250ms 交叉淡入；无封面/解码失败回落 `bg_ambient_fallback`。不做逐帧/GPU 实时模糊（低配 TV 红线）。接入点：浏览页（`TvBrowseFragment` 经 MediaController currentMediaItem artworkUri）、播放页（`PlaybackActivity` setCurrentArtworkBitmap/setDefaultArtwork 钩子）、收藏页（默认歌单封面）、设置页与历史页（仅兜底渐变）；5 个页面根布局第 0/1 位插入 `iv_ambient` + `view_ambient_scrim`（设置页根布局从 LinearLayout 包了一层 FrameLayout）。
4. **Modal 窗口模糊增强（API 31+ 自动降级）**：`TsmModalCoordinator.applyGlassWindowBackdrop` 统一 5 处弹窗窗口设置——API 31+ 且 `isCrossWindowBlurEnabled` 时 `Window.setBackgroundBlurRadius(24)` 并把遮罩降为 `ui_ambient_scrim` 浓度；低版本/不支持时保持纯遮罩。
5. **焦点缩放动效**：`UiMotion.animateFocusScale(view, focused)`——聚焦 150ms 放大 1.04、失焦 120ms 回落，沿用 EXPAND/COLLAPSE 插值与触屏模式/未布局守卫，切焦点前取消旧动画。应用于卡片类表面：文件行/宫格卡、歌单 tile、设置分类与条目、收藏页操作按钮；按钮不叠加（避免与聚焦展开动效冲突）。

注意事项：玻璃面板下方必须铺氛围底，否则半透明材质失去意义；新页面接入氛围底时根布局须为 FrameLayout，第 0/1 位放 `iv_ambient`/`view_ambient_scrim` 并调用 `AmbientBackdrop.bind`；`ui_bg_tv_blue` 仍作为浏览/收藏/历史页根布局兜底色（被氛围层覆盖）。该 Demo 分支尚未在真机/模拟器上完成逐屏截图走查（本地 FmTV 模拟器缺 hypervisor 驱动、MuMu 无法命令行拉起、TLS 连接的手机中途离线），采纳前需补一轮设备验证。

### 19.1 首版走查修正（v2）

首版在 MuMu（Android 15）真机内容走查暴露三类问题，当日修正：

1. **密集条目"药丸群"**：rim/gloss 贴到每条列表行后亮边互相打架、gloss 在大表面呈灰色湿条。修正：行/modal 行/设置条目/暗按钮/歌单 tile 全部退为单层半透明平铺；rim+gloss 完整配方仅保留在 panel/modal 面板/排序下拉/播放提示/彩色按钮。
2. **玻璃底下纯黑**：冷启动无播放时 fallback 渐变 + 70% 遮罩≈纯黑，半透明不可见。修正：浏览页宫格封面解析复用为氛围底来源（无活跃播放时优先目录封面，零额外 IO）；fallback 增加径向光晕（`ui_ambient_glow`）；scrim 70%→60%。
3. **焦点环残缺**：全宽行 scale 1.04 超出父容器被裁剪，绿色描边只剩上下两段。修正：行/宫格卡/tile/设置条目移除 scale，`animateFocusScale` 仅保留在收藏页操作按钮（有间距吸收）；焦点态回归"亮填充 + 完整语义环"。
4. 参数降档：rim_light 40%→22%、rim_soft 10%→5%、gloss_top 15%→8%。
5. MuMu（API 35）实测 `isCrossWindowBlurEnabled=false`，Modal 窗口模糊按设计自动降级为纯遮罩——增强路径仅在支持的设备生效。

修正后 v2 走查全部通过：浏览列表/宫格（目录封面氛围底）、播放页（封面氛围底 + 底栏语义色）、设置页（玻璃侧栏）、连接管理 Modal、排序下拉、焦点态完整语义环。

### 19.2 v3——基底中性化与封面取色光晕

用户反馈"深蓝底色不搭、设置页观感未适配"，当日完成 v3：

1. **全套 token 中性化**：`ui_bg_*` 全家族（app/app_deep/sidebar/tv_blue/artwork/panel×3/item×2/overlay/track/divider）与 `ui_glass_*` 玻璃填充、`ui_ambient_scrim(_deep)` 全部去蓝相转中性深炭（明度关系不变）；`ui_bg_tv_blue` 为历史命名保留（值已中性化）。语义色 `ui_accent_*` 不动——蓝色只活在焦点与交互语义上。
2. **封面主色光晕**：`AmbientBackdrop.deriveGlowColor` 从模糊位图采样均值 → HSV 提饱和（0.25–0.6）限明度（0.35–0.55），以 0x30 透明度做右上角 radial 柔光（`GradientDrawable.RADIAL_GRADIENT`，与兜底渐变光晕同位）；每个封面的"房间灯光"色温不同，无封面时用中性微光（`ui_ambient_glow` 已去蓝）。
3. **设置页接播放状态**：`SettingsActivity` 补 MediaController 接线（对齐 HistoryActivity 模式），氛围底跟随当前播放封面；浏览页"当前播放"氛围源对 SMB URI 回退 `PlaybackArtworkCache` 内存位图。
4. 构建注意：JDK 目录已迁移（`jdk-17.0.16+8` 不存在），现用 `D:\Develop\Java\zulu17.58.21` 作为 Gradle JAVA_HOME。

v3 已在 MuMu 走查：根目录（中性底）、Apple 目录列表、播放页（封面光晕）、设置页（跟随播放封面 + 玻璃侧栏）全部通过。

### 19.3 v4——液态玻璃深度重构（1B 染色玻璃 + 2A 胶囊同心圆角 + 流畅弹簧动效）

2026-11-26 针对“材质闷灰不透、圆角不协调、动画缺乏液态感”三项痛点完成全套深度重构（P0+P1+P2）：

1. **光学层重构（去灰雾 + 真透视）**：
   - 氛围遮罩降为 40%（`ui_ambient_scrim`），`BitmapBlur` 升级为 O(W·H) 3-pass 滑动窗口近似高斯模糊，`AmbientBackdrop` 改用 160px ARGB_8888 缓存消除暗部色带并提取上下双区柔光（兜底渐变同步升级为冷银灰双光斑）。
   - 新增 `LiquidGlassDrawable` / `LiquidGlassSurface`（API 21+ 可用，实现 `ConstantState` 兼容 `RippleDrawable` mask）：45%–65% 烟熏填充 + 顶部 28% 局部内光泽 + 3 段对角镜面折射描边（仅 `STROKE` 不铺底层透穿）+ 一次性焦点掠光 `triggerSheen()`。
   - 修复 `bg_browser_sort_dropdown.xml` / `bg_playback_toast.xml` 同 `<shape>` 内 `<solid>` 被 `<gradient>` 覆盖导致透穿文字的 Bug；修复 `activity_favorites.xml` / `activity_history.xml` 根布局 padding 导致氛围底缩边的问题；为 `activity_sleep_timer.xml` 与 `activity_lyrics_fullscreen.xml` 接入氛围底；浏览页顶部增加 `bg_top_bar_scrim.xml` 渐隐底衬、路径槽改为 `bg_path_bar.xml`。
   - 修复 `TsmModalCoordinator` 弹窗主题：从不透明主题切换为自定义透明主题 `Theme.TsmModalDialog` 并启用 `FLAG_BLUR_BEHIND` + `blurBehindRadius=36` + `setBackgroundBlurRadius(36)`，在 MuMu Android 15 实测确认真跨窗口毛玻璃生效。
2. **1B 染色玻璃按钮 + 2A 胶囊与同心圆角**：
   - 所有操作按钮改用 24dp 全圆角胶囊（`ui_radius_button`），静置为 24%–25% 低饱和染色玻璃 + 1dp 同色折射边（警告系文本/图标切 `ui_text_warning_glass`），聚焦充能至 75%–77% 亮玻璃 + 2dp 语义亮边。
   - 圆角重排为同心阶梯：条目/输入槽 `12dp`、卡片/封面/下拉 `16dp`、面板 `20dp`、按钮/Modal `24dp`、播放坞 `28dp`、指示条 `999dp`。
3. **流畅液态动效体系**：
   - `UiMotion` 引入阻尼弹簧插值器 `SpringInterpolator`，升级胶囊展开动画（240ms）、卡片/封面弹性抬升（`1.045x` + `8dp` 阴影 + 掠光），新增下拉/Modal/轻提示入退场动画，并在 `themes.xml` 挂载统一 Activity/Modal 淡入微缩放转场。
   - 新增 `SlidingFocusHighlight`（基于 `ViewGroupOverlay`）：在文件列表/宫格、排序下拉、设置分类/详情、收藏宫格、历史列表、List Modal 上实现弹簧滑行玻璃焦点框（外发光 + 斜向掠光），同步移除受管条目 selector 的静态聚焦描边与水平偏移以避免双边框重影。
4. **播放页与全屏歌词沉浸升级**：
   - 播放页底部 9 枚胶囊按钮收纳入悬浮玻璃控制坞 `bg_playback_dock`，封面图 16dp 圆角裁剪 + 阴影 + 聚焦抬升，播放中启用 `AmbientBackdrop.setBreathing(true)` GPU 慢呼吸；播放页与全屏歌词采用 4 档景深色阶（`ui_lyric_active/near/mid/far`）、垂直渐隐边缘与可取消 `ObjectAnimator` 平滑滚动。

验证结果：全量单测 `.\gradlew.bat testDebugUnitTest` 通过，双 ABI Debug APK `.\gradlew.bat assembleDebug` 打包成功，并在 MuMu Android 15（`127.0.0.1:16448`）完成浏览列表/宫格、连接管理弹窗、排序下拉、设置、收藏、历史、播放页、睡眠定时与全屏歌词全页面实装截图验收。

### 19.4 v4 可读性加固与隐蔽交互面液态玻璃统一

1. **WCAG 2.1 可读性定量审计与自适应压暗**：
   - `AmbientBackdrop` 新增封面相对亮度计算与 `computeAdaptiveScrimAlpha()`：默认保持 40%/65% 氛围遮罩，遇到浅粉/纯白等亮色封面时平滑提高遮罩浓度（最高 97%，锁定有效背景亮度 `≤ 0.034`），保证 `ui_text_primary/secondary/muted` 在裸字和半透明玻璃面板上均满足 WCAG AA `≥ 4.5:1`。
   - 警告染色玻璃聚焦态（`ui_glass_yellow_focus` / `ui_glass_amber_focus`）加深为 `#CC9A5204`、绿色染色玻璃聚焦态（`ui_glass_green_focus`）加深为 `#BF15803D`（对比度提升至 ≥ 4.5:1）；歌词中远景色阶（`ui_lyric_mid` `#8ACBD5E1`、`ui_lyric_far` `#8A94A3B8`）同步提亮。新增 `ContrastReadabilityTest.kt` 校验深炭、浅粉与纯白封面场景下的对比度指标。
2. **遗漏深层页面与隐蔽状态补齐**：
   - 浏览页长按确认快速定位浮层：面板装配 `LiquidGlassSurface.applyModalPanel`、`UiMotion.animateToastEnter/Exit` 进退场，滑轨与指示块升级为 `999dp` 胶囊玻璃（`bg_fast_locate_track` / `bg_fast_locate_indicator`）及平滑 `translationY` 位移。
   - 播放页：`PlaybackActivity.showLocateConfirmationDialog` 从原生 `AlertDialog` 迁移至 `TsmModalCoordinator.showConfirmModal`（至此全应用零残留业务弹窗）；`pb_playback` 升级为 `bg_playback_seekbar` 蓝青流光玻璃槽并接入聚焦 `1.35x` 纵向弹簧缩放；全屏封面预览新增淡入 + `0.94x → 1.0x` 弹簧展开与退场淡出。
   - 睡眠定时与历史页：睡眠定时自定义滚轮切换为 `bg_wheel_panel`、`UiMotion.animateFocusScale` 焦点缩放与 `animateModalEnter` 展开动画，并接入 `MediaController` 监听与历史页一并通过 `AmbientBackdrop.Controller.updateFromMediaItem()` 实时同步播放封面氛围底。
   - 公共 Form Modal：`CHECKBOX` 字段接入 `bg_modal_list_row` 玻璃条目背景与遥控器聚焦高光框。

### 19.5 v5——设置页、全屏封面与全屏歌词液态玻璃重构

1. **设置页（1A 双悬浮玻璃面板）**：
   - `activity_settings.xml` 与 `SettingsActivity.kt` 取消贴边直角侧栏与 `1dp` 竖分隔线，改用外周 `20dp` 边距 + 左右两块独立 `LiquidGlassSurface.applyPanel`（`20dp` 圆角 + 顶部 28% 光泽 + 3 段折射边），右栏固定顶部标题且条目降噪为 `ui_glass_item` 轻透行；`tv_settings_value` 升级为 `999dp` 玻璃胶囊徽章（开启/授权态使用绿玻璃胶囊 `bg_settings_value_pill_active`，普通值使用 `bg_settings_value_pill`）。
   - `bg_settings_category.xml` 与 `bg_settings_entry.xml` 移除聚焦整块实蓝填充，统一为 `ui_glass_item_focus` 烟熏提亮玻璃，聚焦高光完全交由 `SlidingFocusHighlight` 滑行折射框承担；切换分类时右栏支持 160ms 淡入轻上浮过渡，氛围底统一复用 `updateFromMediaItem()`。
2. **播放页全屏封面（2A 悬浮玻璃画框 + 自动隐去 HUD）**：
   - `LiquidGlassSurface` 新增纯描边折射框 `applyGlassFrameOverlay` 与悬浮胶囊 `applyFloatingHud`。
   - `activity_playback.xml` / `PlaybackActivity.kt` 为全屏赏图新增径向暗角氛围底（`bg_artwork_fullscreen_vignette` + 播放中慢呼吸）、在 `20dp / 16dp / 26dp` 紧凑留白内按原图比例精确自适应的不裁切 `20dp` 圆角悬浮画框与 `1dp` 玻璃折射高光边（进场/切歌带缩放淡入与斜向掠光），以及贴合屏幕底部的 `3dp` 极细不重叠自动淡出进度条（`3.5s` 自动隐去），支持全屏状态下 `OK` 播放/暂停与左右切歌。
3. **全屏歌词（3A 双栏剧场）**：
   - `activity_lyrics_fullscreen.xml` / `LyricsFullscreenActivity.kt` 重构为 34% 左栏（`20dp` 圆角玻璃框封面、曲名/歌手/专辑、流光细进度条、低调烟熏 `暂停/播放` 与 `返回播放页` 按钮）+ 66% 右栏大歌词视口（72dp 上下渐隐、视口动态首尾留白让首末句均居中、当前行 `1.08x` 加粗高亮 + `340ms` 阻尼弹簧滚动）。
4. **浏览页顶栏融入滚动流**：
   - 移除 `fragment_tv_browser.xml` 顶部固定 `56dp` 隔离区与 `bg_top_bar_scrim.xml` 硬裁切遮罩，改为主流 TV App 的 Inline 顶栏布局（`layout_top_bar` 放入 `root_scroll` 首行与下方玻璃面板左右齐平，配合 `24dp` 垂直渐隐边缘），彻底消除滚动时列表与顶栏按钮重叠割裂感。

### 19.6 v6——首页左侧可折叠液态玻璃导轨

1. **左导轨 + 右滚动双区布局**：
   - `fragment_tv_browser.xml` 新增左侧独立悬浮玻璃导轨 `panel_nav_rail`（静置 `64dp`、按可见文案动态对称展开，兜底 `148dp`，装配 `LiquidGlassSurface.applyPanel` + `applyRoundedClip` + `SlidingFocusHighlight`），集中收纳 `返回`、`切换本地/网络`、`收藏`、`历史`、`连接管理` 与底部常驻 `设置`；右侧 `root_scroll` 预留 `100dp` 左通道（取消顶部操作栏），消除长列表向上滚动时与顶栏的割裂，展开导轨作为浮层覆盖右侧轻量遮罩 `view_nav_rail_scrim` 上，不触发右侧列表/宫格重排闪烁。
   - 导轨内 6 枚矢量图标（`ic_nav_back`、`ic_switch_source`、`ic_favorite_outline`、`ic_history`、`ic_nav_connection`、`ic_settings`，同步保持 `ic_favorite_filled` 同源轮廓）已统一为 Lucide `24x24` `2dp` 圆角描边风格，图标与文本间距及左右留白保持对称。
2. **全场景确定性遥控器导航与焦点记忆**：
   - `SlidingFocusHighlight` 新增容器 `OnLayoutChangeListener`，在导轨宽度弹簧动画期间实时同步聚焦蓝框尺寸。
   - `TvBrowseFragment` 为左导轨配置严格上下闭环（跨底部留白从历史/连接管理直达设置、不串入右侧内容区），并为右侧功能区、列表行和宫格全方向建立确定性聚焦链路（消除了空列表/末行按 `↓` 跳入设置、末列按 `→` 越界等异常轨迹）；左侧入口按 `DPAD_LEFT` 唤起左导轨，导轨内按 `DPAD_RIGHT` 或 `Back` 原地恢复进入前焦点位置。

### 19.7 全局 100% 信息密度与视觉精致度调优

2026-11-28 基于 960×540dp 标准 TV 逻辑画布，完成全应用默认 100% 缩放下的信息密度与尺寸精致度收口（保持深色液态玻璃材质、语义配色、焦点规则与 80%–120% 缩放机制不变）：

1. **全局 Token 基准校准**：字号整体收敛一档（列表主字 `15sp`、按钮/路径 `14sp`、宫格卡片 `13sp`、描述/元信息 `12sp`、弱标注 `11sp`）；圆角阶梯同步收细（条目 `10dp`、卡片 `12dp`、面板 `16dp`、胶囊按钮 `18dp`、Modal `20dp`、播放坞 `22dp`）；`TsmButtonBase` 降至 `minHeight=36dp`；紧凑图标按钮由 `64dp` 收至 `48dp`。
2. **浏览页顶栏瘦身与密度倍增**：移除「播放控制」「文件浏览」冗余分区标题；NAS 根目录「连接管理」改为单行薄条；路径条与「刷新/排序/视图」工具栏合并为单行；左侧导轨收窄至 `52dp`（`20dp` 图标、`40dp` 行高、内容区左通道 `78dp`）。宫格卡片基准收至 `116dp`（960dp 宽 100% 缩放排 6 列，首屏可见 2 整行+露头），列表行收至 ~`40dp` 步距（首屏可见 9–10 行）。
3. **设置/收藏/历史/弹窗/播放页同步收口**：设置页左栏收窄至 `196dp`（行高 `42dp`）、右栏条目收紧至 ~`58dp`（播放/备份/关于等分类一屏完整显示）；收藏页歌单宫格改用 `BrowserGridSizer` 动态多列并适配接近 1:1 封面比例，歌曲行操作按钮改用专用 `38×38dp`（`ui_list_action_button_size`）；历史页压缩头部三层间距至首屏 7–8 条；Modal 面板默认宽从 `720dp` 收至 `540dp`；播放页底栏 9 枚按钮 100% 缩放一屏直显。
4. **全站业务 SVG 图标 Lucide 风格与尺寸统一**：全应用全部 27 枚业务 VectorDrawable（覆盖左导轨、播放页控制坞、浏览页文件夹/音频/视图切换、收藏页添加歌单/播放/删除、设置页关于 GitHub）已统一替换为 Lucide `24×24 / 2dp` 圆角描边风格；按钮与行图标统一使用 `@dimen/ui_button_icon_size`（`20dp`），宫格无封面占位留白使用 `@dimen/ui_grid_fallback_icon_padding`（`32dp`），收藏添加歌单卡片按 `20dp` 内边距等比收敛，并保持收起态胶囊的几何居中基准。

## 20. 版本 1.2.2：M4A / fragmented MP4 元数据与内嵌歌词修复（2026-12-25）

1. **背景**：部分 m4a（如 Bilibili XCoder 转码产物）是 fragmented MP4（`moov + mvex + sidx + moof/mdat`），jaudiotagger 3.0.1 的 `Mp4InfoReader` 读取音轨信息时会因声道信息缺失抛 `NullPointerException`，导致 `AudioFileIO.read` 整体失败，标题/歌手/专辑/封面/内嵌歌词全部丢失；旧探测在快速路径失败后还会回退整首复制，518MB 音频会占满缓存并长时间占用 SMB。
2. **MP4 标签解析**：新增 `playback/Mp4TagExtractor`，直接解析 `moov/udta/meta/ilst` 盒（兼容 FullBox meta 与无 version/flags 的 meta），读取 `©nam / ©ART / aART / ©alb / ©lyr / covr`，不依赖音轨流信息；`SmbAudioMetadataProbe.extractMetadata` 对 `m4a/mp4/m4b/aac/alac` 优先走该解析器，解析不到时再回退 jaudiotagger。
3. **MP4 快速探测**：`copyFastMetadataProbe` 对 MP4 系列改为 `copyMp4MetadataRegion`，只复制 `ftyp/styp` 与 `moov` 盒（上限 32MB），通过 `InputStream.skip`（SMB 流仅移动读取指针，不产生网络传输）跳过 `mdat/moof/sidx` 等音频数据，兼容 32/64 位盒长度与 `moov` 位于文件头或文件尾；实测 518MB 样本仅复制并读取 119,536 字节即解析出封面与歌词。
4. **超长歌词时间戳**：`LrcParser` 时间标签分钟位从固定 2 位放宽为 1–4 位，修复 100 分钟以上音频（如 `[148:55.87]`）末尾歌词行被丢弃的问题。
5. **测试**：新增 `Mp4TagExtractorTest`（fragmented moov 解析、moov 在尾部、64 位 mdat、仅复制 moov 且不读取音频数据、非 MP4 回退），补充 `LrcParserTest` 三位分钟用例；MuMu 模拟器实测封面、标题、歌手与内嵌歌词均正常显示。

## 21. SMB 断线自动恢复与网络重连提示（2026-12-25）

1. **背景与根因**：此前路由器短暂重启导致 SMB 连接中断时，`SmbDataSource` 预读线程捕获异常后会投递 `EOF_SENTINEL`，消费侧 `poll(10s)` 超时也直接返回 `C.RESULT_END_OF_INPUT`，把网络故障伪装成“歌曲自然播完”，导致 Media3 的加载重试机制完全不触发（或直接切下一首）。同时 `open()` 阶段使用的是 Media3 默认 `DefaultLoadErrorHandlingPolicy`（仅线性退避 0/1/2s、共 3 次），无法覆盖一次路由器重启（通常 30~90 秒）。
2. **读取异常如实抛出（`SmbPrefetchBuffer` / `SmbDataSource`）**：预读队列与消费读取从 `SmbDataSource` 抽离为内部类 `SmbPrefetchBuffer`（参数化 chunkSize / maxQueuedChunks / pollTimeoutMs，便于纯 JVM 测试）。底层读取异常、声明长度未读完却提前遇到 -1（文件被截断）、轮询超时（预读线程死亡或网络卡死）一律抛出 `IOException` 并保留原始 cause 链，绝不作为正常 EOF 返回；`open()` 重入前会先 `closeInternal` 清理旧世代预读线程与 RAF。
3. **Media3 加载层重试（`SmbLoadErrorHandlingPolicy`）**：通过 `DefaultMediaSourceFactory(...).setLoadErrorHandlingPolicy(...)` 挂载到 `PlaybackService` 的 ExoPlayer。
   - 可重试性由 `SmbRetryableErrorPolicy` 统一判断：超时、DNS 解析失败（`UnknownHostException`）、连接拒绝/重置、socket 断开、jcifs 传输异常及网络中断消息特征可重试；文件/路径不存在（含 `STATUS_OBJECT_NAME_NOT_FOUND` 等）、认证失败、`ParserException` 不自动重试，从而不会误触发收藏页/播放页的“移除失效歌曲”确认框。
   - 退避参数：1s → 2s → 4s → 8s 封顶的指数退避 + ±20% 随机抖动，单次中断总时间窗口默认 180s（不以固定重试次数卡死，`minimumLoadableRetryCount` 提高到 40 仅作上界）。窗口耗尽返回 `C.TIME_UNSET`；连续处于 `STATE_READY` 且 `playWhenReady=true` 满 15 秒后调用 `resetWindow()` 重置预算。
   - Media3 对已有点播文件在重试时会以 `DataSpec(position)` 从断点字节偏移重新 `open`，`SmbDataSource` 内 `raf.seek(dataSpec.position)` 对齐续播，不清空已缓冲样本、不重建队列。
4. **网络恢复事件加速（`SmbNetworkRecoveryMonitor`）**：基于 `ConnectivityManager.NetworkCallback`（`NET_CAPABILITY_INTERNET` / `NET_CAPABILITY_VALIDATED`）维护网络代次 `StateFlow<Long>`（Manifest 已声明 `ACCESS_NETWORK_STATE`）。加载策略发现代次增加时把下一次重试延迟缩短到 800ms；协调器退避中的重连也会被网络恢复事件立即唤醒。该机制只作“加速器”，因为路由器只重启 WAN/SMB 而局域网链路未断时不一定回调，定时指数退避独立保底。
5. **服务级兜底协调器（`SmbPlaybackRecoveryCoordinator`）**：负责 Media3 加载重试耗尽进入 `onPlayerError`（播放器 `STATE_IDLE`）后的恢复。
   - 退避序列 2s → 5s → 10s → 20s → 30s（封顶 30s），总窗口默认 180s，单次重连等待 `STATE_READY` 超时 45s；重连前调用 `SmbContextFactory.evict(config)` 淘汰可能残留半开连接的旧 SMB 会话池，再执行 `seekTo(当前位置)` + `prepare()` + `play()`，保留队列、播放模式与睡眠定时。
   - 只在 `playWhenReady=true` 时启动和继续；用户手动暂停、切歌、睡眠定时（先 pause 再 stop）会立即取消协程；恢复过程中进入 `STATE_READY`（如 Media3 内部重试已成功）会立即判定恢复成功并终止重复重连。
   - 预算耗尽后执行 `pause()`、保存播放快照（确保下次“继续上次播放”仍能回到该位置）并发布 `GaveUp` 状态。
6. **播放页交互（P1）**：服务与播放页通过进程内 `SmbPlaybackRecoveryStatus`（`StateFlow<SmbPlaybackRecoveryState>`）同步 Idle / Reconnecting / Recovered / GaveUp 状态。播放页 `onStart` 后收集该流，仅对当前曲目匹配的状态显示右上角既有样式的轻提示（重连中 / 已恢复 / 重连未恢复已暂停，中英文文案已同步），重连期间播放按钮保持暂停图标，按 OK 主动 `pause()` 取消自动恢复，不抢焦点、不用系统 Toast。
7. **测试**：新增 `SmbRetryableErrorPolicyTest`、`SmbLoadErrorHandlingPolicyTest`、`SmbPrefetchBufferTest`、`SmbPlaybackRecoveryCoordinatorTest`，覆盖错误分类白名单、指数退避封顶与时间窗口、网络恢复事件加速、预读异常不假报 EOF、重开流续读、协调器退避/手动暂停取消/超预算放弃。注意尚未在真实物理路由器上做断网重启实测。

## 自动续播（2026-12-26，Issue #2）

- 入口为“设置 → 播放设置 → 其它 → 自动续播”，默认关闭。关闭“记忆上次播放”会同时清空快照、关闭自动续播并还原接收器的默认禁用状态。设置写入主库，应用内恢复备份后同步开机接收器。交互规范见根目录 `DESIGN.md`。
- “打开应用时”处理桌面 Launcher / Leanback Launcher 新建的首页，也接受电视桌面直接启动首页组件（省略类别、只有 DEFAULT 或未传 action）。仍要求新建任务根页面，排除页面重建、最近任务恢复、带数据的请求和播放页定位。“设备开机时（实验性）”只处理 `BOOT_COMPLETED`，不监听亮屏和待机唤醒，不主动打开界面，不调节系统音量。
- 电视调试无需连接 ADB。手动播放后选定一种模式，重新启动应用或完整重启设备，再打开“自动续播”弹窗查看结果。`AutoResumeStatus` 只按模式保存状态，不记录曲目、路径或登录信息。若显示打开应用前未收到广播，在电视管家中检查自启动权限，测试前不要强行停止应用。若显示超时，检查开机后网络与音源何时可用。
- Android 11 起，启用开机接收器时在后台线程使用 [PackageManager.SYNCHRONOUS](https://developer.android.com/reference/android/content/pm/PackageManager#SYNCHRONOUS) 落盘，避免设置后立即重启丢失启用状态。若旧版本已选开机续播但接收器丢失，启动首页时重新启用，下一次完整开机生效。
- 只新增普通权限 `RECEIVE_BOOT_COMPLETED`。仅开机模式通过 `PackageManager` 启用 `BootCompletedReceiver`。收到广播时限定开机后 10 分钟内，按系统启动次数去重，旧设备用估算开机时间兜底。启用该模式及从桌面进入时也标记当前启动，抑制补发广播。
- 当前 targetSdk 34。运行系统与 targetSdk 均达到 35 时，按 [Android 开机前台服务限制](https://developer.android.com/about/versions/15/behavior-changes-15#fgs-boot-completed) 禁用开机选项。部分电视盒子还需在系统设置中允许自启动。若系统支持开机启动指定应用，可改用“打开应用时”。
- `PlaybackService` 在检查睡眠定时前执行同一进程只清一次的旧定时清理。开机先启动媒体前台服务，等待时使用与 Media3 相同的通知 ID，显式注册会话，出声后沿用既有媒体通知及音频焦点策略。
- `AutoResumeAttempt` 和手动继续播放共用 `LastPlaybackResumeBuilder`，自动路径只接受浏览器支持的本地和 SMB 音频队列。等待本地文件可读或 SMB 恢复的总上限为 90 秒，首次播放成功后沿用正常重连策略。已有队列不被覆盖，暂停、换曲后自动任务让出控制。超时清理临时队列并停止服务，保留上次快照。
- 有效播放中每 30 秒按 URI 与索引核对并单独更新进度。完整队列在切歌等既有时机保存。测试见 `AutoResumeTest`，真实设备验收需重启后确认停留桌面、只播放一次、断开 NAS 超时不再出声、待机唤醒不触发。
