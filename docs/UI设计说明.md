# 界面设计说明（星原 Skyfield）

2026-12 的整体界面改版。目标：**换一套和游戏气质一致的界面，但不碰补丁引擎**；
所有功能逻辑（体检 / 打补丁 / 还原 / 深度扫描 / 解锁画质 / 帧率请求 / 地图 WebView）原样保留，
只是把「怎么显示、怎么点」重做了一遍，并让以后加功能更容易。

## 设计语言

- **气质**：蓝色星原的天空——明亮的天蓝、云层、星光，加一点金色作强调。深色模式是夜空。
- **主操作用金色**（打补丁、解锁画质），主色蓝用于导航与次要操作，警示用琥珀，危险用红。
- **卡片 20dp 圆角、柔和描边、几乎无阴影**；信息分层靠留白和色块，不靠分割线堆叠。
- **图标**：统一 24 网格线性矢量，全部写在代码里（`ui/Icons.java`），没有图片依赖。
- **文字**：只用系统字体（粗体/中粗/等宽三档），日志与包名用等宽。
- **动效**：卡片淡入上浮、按压缩放、忙碌时顶栏下的细进度线。克制，不拖慢操作。

### 色彩令牌（`ui/Theme.java`，浅色 / 深色）

| 令牌 | 浅色 | 深色 | 用途 |
|---|---|---|---|
| `BG` | `#F2F8FE` | `#0A1325` | 页面底 |
| `SURFACE` / `SURFACE2` | `#FFFFFF` / `#E8F1FB` | `#13213B` / `#1B2C4D` | 卡片 / 次级块 |
| `STROKE` | `#D6E4F4` | `#263C63` | 描边 |
| `INK` / `INK2` / `INK3` | `#122640` / `#566B87` / `#8A9DB6` | `#EAF1FF` / `#A9B9D6` / `#6E83A7` | 主 / 次 / 弱文字 |
| `PRIMARY` | `#2A8AEE` | `#5BAAFF` | 主色（蓝） |
| `GOLD` | `#F5B63A` | `#FFC95E` | 强调（主操作） |
| `OK` / `WARN` / `BAD` | `#11A06E` / `#D17E00` / `#E3464C` | `#38D39B` / `#FFB43C` / `#FF7479` | 成功 / 警示 / 危险 |

每个语义色都有一个 `_S`（soft）底色用于标签和提示条。深色模式由「设置 → 关于 → 外观」选择
跟随系统 / 浅色 / 深色，保存在 SharedPreferences `azp.themeMode`，切换时页面自动重建。

## 页面清单

| 页面 | 类 | 要点 |
|---|---|---|
| 首页 | `HomeActivity` | 顶部横幅（槽位 `hero`）+ 重叠的提权状态卡 + 功能卡片（来自注册表）+ 工具快捷入口 |
| 反虚化 · 选服 | `ServerListActivity` | 4 个服务器行，方块徽标（槽位 `server_*`）+ 能力标签；无权限时弹窗引导 |
| 服务器操作 | `ServerActivity` | 3 个状态格 + 1 体检 / 2 打补丁 / 3 还原 + 折叠的高级操作 + 实时日志 |
| 改帧率、画质解锁 | `PerformanceActivity` | 设备信息 + 服务器分段选择 + 画质解锁卡 + 帧率档位 + 日志 |
| 互动地图 | `MapActivity` | 整屏 WebView，顶栏刷新 / 浏览器打开，署名条，离线提示页 |
| 注意事项 | `NoticeActivity` | 文案仍在 `Notice.java`，按「【分节】/ 编号」自动排版，风险节用警示色 |
| 运行日志 | `LogActivity` | 全量日志 + 复制 / 清空（新增页，原先只有一个对话框） |
| 关于 · 反馈 | `AboutActivity` | 作者链接、QQ 群、检查更新、外观切换、素材与许可 |
| 弹窗 | `UiDialog` | 替换原 `AlertDialog`，带图标与语气色（信息 / 警示 / 危险） |

## 代码结构

```
com.azp.defog
  BaseActivity       所有页面的父类：主题、透明状态栏、toast、openUrl、Shizuku 引导、检查更新
  Feature / Features 功能注册表（首页卡片由此生成）→ 新增功能见《新增功能指南》
  ui/
    Theme            颜色/字体/dp 令牌，深浅色切换
    Icons / IconView 内置矢量图标
    SkyArt / Art / ArtView   程序化天空 + 图片槽位（有图用图，没图回退）
    Ui               卡片、分节标题、提示条、标签、动效等小工具
    Page / AppBar    子页面骨架与顶栏
    Btn / Segmented / FlowLayout / LogPanel / StatusCard / FeatureCardView / UiDialog
```

引擎（`azptool` 包、`Shell`、`VersionTable`、`PerfTargets`、`UpdateCheck`、`RunLog`）**没有改动**。
`ServerActivity` 与 `PerformanceActivity` 里的业务方法（`doPatch` / `doUnlock` / `locateTable` …）
与改版前逐行一致，仅把 `AlertDialog` 换成 `UiDialog`。

## 对行为有影响的几处（均为界面层）

- `ServerActivity` 的操作按钮在任务运行时会变灰并拒绝重复点击（原先靠 `busy` 标志位隐式拒绝）。
- 性能页的日志不再用 250ms 节流丢行，所有日志都会显示。
- 日志面板上限 60000 字符，超出自动丢最早的部分（磁盘上的 `运行日志.txt` 不受影响）。
- 主题改为 `Theme.Material.Light.NoActionBar`，顶栏由 `AppBar` 自绘；状态栏透明、内容延伸到状态栏下。

## 设计稿

`tools/ui-preview/index.html` 是 20 张屏幕的 HTML 设计稿（浅/深色），浏览器直接打开即可。
`tools/ui-preview/shared.js` 里的图标路径和天空绘制配方，和 `Icons.java` / `SkyArt.java` 是**同一份**
（随机数用同一个 mulberry32 种子序列，所以预览和手机上长得一样）。改图标或天空时两边一起改。
