# 第三方内容与许可

本文件列出**不属于**本项目 GPL-3.0 授权范围的第三方内容及其各自的许可。
本项目自身代码的许可见 [LICENSE](../LICENSE) 与 [NOTICE.md](../NOTICE.md)。

## 1. 星原档案室互动地图（promilia.wiki）

- 站点：<https://promilia.wiki>
- 许可页：<https://promilia.wiki/license>
- 桌面端与网站项目：<https://github.com/licy18/promilia-map-tool>

| 内容 | 许可 | 说明 |
|---|---|---|
| 网站与桌面端程序代码 | MIT | 本项目未复制其代码，只在 WebView 中打开其网页，并参考其地图包格式与坐标约定 |
| 点位整理数据、原创图标 | CC BY-NC 4.0 | 署名、非商业性使用、保留来源与许可链接、注明修改 |
| 游戏原素材（底图、图标、文本、角色形象等） | 归游戏开发商、发行商及其他权利人 | 站点许可不转授，本项目不打包任何游戏素材 |

> **与 GPL 的关系**：CC BY-NC 与 GPL 不兼容，该站的数据与图标不能并入 GPL 授权的代码或安装包后再分发。
> 因此本项目只在 WebView 里打开该站网页，不打包、不转存其数据；底图和点位由使用者在自己的手机上导入。

**本项目的署名（已内置于 App 地图页顶部）**

```text
数据来源：星原档案室／普罗米利亚星图 · promilia.wiki（CC BY-NC 4.0）
许可：https://promilia.wiki/license
数据版本：以实际打开页面显示的版本为准；本工具未对数据做任何修改，仅内嵌浏览。
该站点为非官方资料站，游戏素材版权归《蓝色星原：旅谣》所有；
本工具与该站点、游戏公司均无隶属或背书关系。
作者发布的版本完全免费，不销售任何数据包、不提供付费解锁。
```

## 2. Shizuku / Shizuku API

- 项目：<https://github.com/RikkaApps/Shizuku-API>
- 官网：<https://shizuku.rikka.app/>
- 构建依赖：`dev.rikka.shizuku:api / provider / aidl` 13.1.5（Maven Central）
- 许可：**MIT**（Copyright (c) 2021 RikkaW），全文见 [Shizuku-MIT.txt](Shizuku-MIT.txt)
- 构建时由 `tools/fetch-deps.ps1` 从 Maven Central 下载，不随仓库分发。
- 与 GPL-3.0 的关系：MIT 与 GPLv3 兼容，可以合并后分发；这部分代码保留 MIT 版权声明与许可文本。

## 3. AndroidX Annotation

- 依赖：`androidx.annotation:annotation:1.3.0`（Google Maven）
- 许可：**Apache-2.0**，全文见 [Apache-2.0.txt](Apache-2.0.txt)
- 仅编译期 / R8 分析需要，由 `tools/fetch-deps.ps1` 下载，不随仓库分发；与 GPLv3 兼容。
- 构建期还使用 **Google R8 9.5.26**（Apache-2.0）做代码混淆、优化与 DEX 生成，由 `tools/fetch-deps.ps1` 下载到 `tools/r8/`，不随仓库分发。

## 4. 游戏资源格式

UnityFS 容器格式、LZ4 块格式属公开规范；蛮啾（Manjuu）的 ArchiveStorage 信封参数来自公开社区资料。
本项目不包含任何游戏客户端代码或游戏资源文件。

## 5. 参考项目（仅思路与格式参考）

- <https://github.com/licy18/promilia-map-tool>（**代码 MIT；点位数据与原创图标 CC BY-NC 4.0**）：本项目未复制其代码，仅参考地图包目录结构、地图编号 / 坐标换算、点位字段与 MMap 容器的公开格式说明，并在国服资源上独立实现与验证。该项目的数据和游戏资源补丁文件未在本仓库分发。
- <https://github.com/X-Zero-L/AzurPromiliaCopilot>（**GPL-3.0**）：仅作思路参考（该项目为 Python，本项目为 Java，未引入其代码）。若将来复制或改写其代码，须保留其版权与许可声明，并在此登记。

## 6. 其他网站与组件

- **AzuPro Wiki**（<https://azupro.wiki>）：第三方非官方玩家资料站。仅在 `docs/可行性-AzuProWiki嵌入.md` 的可行性调研中引用，当前版本未集成、未打包其内容。
- **Leaflet**（<https://leafletjs.com>，BSD-2-Clause）及 **Font Awesome** 等：由 promilia.wiki 互动地图网页本身加载，遵循其各自许可与站点声明；本仓库不打包这些组件。

最后更新：2026-12-27（对应 1.3.0029 正式版）
