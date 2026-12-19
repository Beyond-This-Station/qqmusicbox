# QQ音乐盒 · QQ Music Box

把 **QQ 音乐** 搬进 Minecraft：在服务器里登录你的 QQ 音乐账号，**全服同步**放歌。

> Minecraft **1.21.1 / NeoForge 21.1.x** · Java 21 · 服务端必装，想听到歌的客户端也要装同一个 jar

---

## 它是什么

一个"把 QQ 音乐内置进 MC"的模组。音乐由**服务端**取流、缓存、分片，再通过游戏自带的 TCP 连接推给所有客户端；客户端本地解码播放，因此**全服玩家听到的是同一首歌、同一进度**，也不需要开任何额外端口。

```
┌────────────┐   QQ音乐 API    ┌──────────────┐   分片(24KB)   ┌────────────┐
│ 服务端 Mod │ ──────────────► │  MP3 缓存目录 │ ─────────────► │ 客户端 Mod │
│ 登录/取流  │                 │  config/…    │ NeoForge 通道  │ 解码+播放  │
└────────────┘                 └──────────────┘                └────────────┘
```

## 功能

### 登录
- **微信扫码**（推荐，微信注册的 QQ 音乐账号必须用这个）
- **QQ 扫码**（`/qqmusic login qq`）
- **QQ 音乐 App 扫码**（`/qqmusic login app`）
- Cookie / 会话文件导入
- 账号凭证**只保存在服务端**（`config/qqmusicbox/session.json`），客户端拿不到

### 播放
- 搜索点歌、播放队列、下一首、暂停/继续、停止
- 音质可选 **320k / 128k**（320 拿不到时自动回退 128）
- 取流用歌曲的 `media_mid` 拼文件名（部分歌曲 songmid ≠ media_mid，用错会取流失败）
- 全服同步：进度、暂停状态、切歌都广播给所有人

### 我的音乐
- **我喜欢**（列表 / 收藏 / 取消收藏）
- **我的歌单**（含"我喜欢"）
- **当前歌曲所在专辑**
- **专辑搜索**（走 smartbox 接口，无需登录）

### 歌词 HUD
- 滚动歌词，LRC 由服务端拉取并同步
- 位置（屏幕百分比）、大小、颜色、翻译颜色、行数、横/竖方向、阴影 全部可调
- 支持双语歌词（原文 + 翻译）

### 音效（客户端本地实时处理）
- 5 段 EQ（低音/低频/中频/高频/空气感）、预增益
- 混响（Schroeder）、乒乓延迟、立体声宽度、压缩器、tanh 限幅
- **10 个内置预设**：原声 / 流行 / 摇滚 / 人声 / 低音 / 电子 / 夜间 / 音乐厅 / 现场 / 老唱片
- 调好的参数可以**存成自己的预设**

### 全 GUI
所有功能都能在游戏内点出来，命令只是备选：

| 界面 | 入口 |
|---|---|
| 音乐盒（搜索/点歌/队列/暂停/登录/歌词/音效/我的音乐） | **F8**（可在 选项 → 控制 → 按键绑定 → QQ音乐盒 改键） |
| 我的音乐（我喜欢/歌单/专辑/音质/退出登录） | 音乐盒 → `我的音乐` |
| 列表（搜索列表/队列/歌单/专辑歌曲） | 各按钮打开 |
| 歌词设置 / 音效设置 | 音乐盒底部 |
| 扫码登录 | 音乐盒 → `微信扫码登录` |

列表操作：**左键 = 加入队列（界面不关，可连点）**，**Shift+左键 / 右键 = 立即播放并返回**。

## 安装

1. 服务端和客户端都装 **Minecraft 1.21.1 + NeoForge 21.1.x（Java 21）**
2. 把 `qqmusicbox-1.21.1-1.0.0.jar` 放进两边的 `mods/`
3. 启动服务端 → 客户端进服 → 按 **F8** → `微信扫码登录` → 手机扫码
4. 搜索歌名 → 点 `点歌`（或左键点列表里的歌）

> 服务端必须装（歌单、取流、缓存都在服务端）；客户端只有装了这个 jar 才能收到音频和歌词。
> 数据包通道是可选的，所以没装模组的客户端仍能正常进服，只是听不到。

## 命令（`/qqmusic`）

| 命令 | 说明 |
|---|---|
| `login` / `login wx` | 微信扫码登录（默认） |
| `login qq` / `login app` | QQ 扫码 / QQ 音乐 App 扫码 |
| `logout` | 退出登录 |
| `search <关键词>` | 搜索并列出结果（点击即加入队列） |
| `add <歌名\|序号>` | 加入队列（序号指上一次搜索结果） |
| `play <歌名\|序号>` | 立即播放（不排队） |
| `next` / `stop` / `pause` / `resume` | 切歌 / 停止 / 暂停 / 继续 |
| `volume <0-100>` | 全服音量 |
| `quality <128\|320>` | 音质 |
| `fav [数量]` | 列出「我喜欢」（默认**全部**，按 100 首/页自动翻页） |
| `like` | 收藏 / 取消收藏当前歌曲 |
| `lists` | 我的歌单 |
| `albums <关键词>` / `album [albumMid]` | 搜专辑 / 看专辑曲目 |
| `queue` / `list` | 播放队列 |
| `status` | 当前账号与播放状态 |

## 配置

- 服务端：`config/qqmusicbox-server.toml`（音量、队列上限、缓存上限、默认音质、自动下一首）
- 客户端：`config/qqmusicbox-client.toml`（音量/静音/HUD、歌词、音效与自定义预设）
- 登录态：`config/qqmusicbox/session.json`（仅服务端）

## 构建

```bash
# 需要 JDK 21 + Gradle 8.10.2（ModDevGradle 2.0.107）
gradle build          # 产物：build/libs/qqmusicbox-1.21.1-1.0.0.jar
gradle runServer      # 开发用服务端
gradle runClient      # 开发用客户端
```

JLayer（MP3 解码）通过 `embed` 配置打包进 jar，无需额外依赖。

> 本机把 NeoForged Maven 重写到 ForgeCDN 镜像，并因 NeoFormRuntime 在本机 JDK 21 上编译 Minecraft
> 源码失败而暂时跳过 `createMinecraftArtifacts`（改用已编好的 1.21.1 产物）；详细命令见 mc 目录下的
> `qqmusicbox-使用说明.md`。

## 目录结构

仓库里只有**源代码**；运行环境按用途分开，且不进版本库：

```
qqmusicbox/                  ← 本仓库（模组源码）
├─ src/main/java/…           唯一的源码树，所有环境共用
├─ src/main/resources/       mods.toml / 语言文件
├─ docs/使用说明.md           玩家手册
├─ build.gradle              NeoForge 工程（runs: client / server）
├─ run-client/               客户端运行环境（.gitignore）
└─ _server/                  专用服务端运行环境（.gitignore）
   ├─ build.gradle           只声明 sourceSets 指向 ../src，不再复制源码
   └─ run/                   世界、配置、session.json
```

开发机上还有一层**所有 mod 共用**的环境，放在仓库外面：

```
C:\Users\86\Desktop\mc\
├─ jdk17\            旧版 Forge 构建用的 JDK 17（1.21.1 构建改用 D:\Dev\jdk21）
├─ .gradle-home\     Gradle 缓存 / ModDevGradle 的 NeoForge 产物
├─ tools\            build-mod.ps1 等公共脚本
├─ build\            start-server.ps1 / start-client.ps1 与日志
├─ voicechat\        另一个 mod（独立仓库，互不引用）
└─ qqmusicbox\       本 mod
```

## 源码结构

```
src/main/java/com/qqmusicbox/
├─ QQMusicBox.java         模组入口
├─ ServerConfig.java       服务端配置
├─ ClientConfig.java       客户端配置（歌词/音效）
├─ net/Msg.java            网络通道与数据包
├─ server/
│  ├─ QqApi.java           QQ 音乐接口（搜索/取流/歌词/歌单/专辑/收藏）
│  ├─ AppLogin.java        App 扫码登录（MQTT over WebSocket）
│  ├─ WxLogin.java         微信扫码登录（OAuth → 换票）
│  ├─ MusicServer.java     播放状态机、缓存、分片、广播
│  └─ QqCommand.java       /qqmusic 命令树
└─ client/
   ├─ ClientMusic.java     客户端状态机（取片/解码/歌词同步）
   ├─ Mp3Player.java       JLayer 解码 → SourceDataLine
   ├─ AudioFx.java         实时音效链
   ├─ Lyrics*.java         歌词解析与 HUD
   └─ *Screen.java         全部 GUI
```

### 不用 Gradle 的快速构建（开发机脚本）

`tools\build-mod.ps1` 直接 javac 出一份 classes，再分别打包成两个环境的 dev jar：

```powershell
powershell -ExecutionPolicy Bypass -File C:\Users\86\Desktop\mc\tools\build-mod.ps1
```

## 重要说明（踩坑记录）

- **微信注册的 QQ 音乐账号必须用「微信扫码」登录**。用 App 扫码拿到的是 management 作用域的票，只能读歌单/收藏，取流会一直返回 `104003`。
- 取流失败会显示具体上游原因：`104003` = 该曲目需要会员权益 / 无播放权限；`101404` = 无版权或已下架。
- 服务端与客户端**必须在同一个大版本**，且客户端启动后**等服务器 `Done` 再进服**，否则可能出现握手超时。
- 音频全部走 NeoForge `CustomPacketPayload` 数据包通道，**不需要**开放 HTTP 端口或资源包。

## License

MIT
