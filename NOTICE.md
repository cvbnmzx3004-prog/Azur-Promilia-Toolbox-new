# 版权与许可声明

**蓝色星原 · 工具箱**（Azur-Promilia-Toolbox）
Copyright (C) 2025–2026 望无止

SPDX-License-Identifier: GPL-3.0-only

项目主页：<https://github.com/cvbnmzx3004-prog/Azur-Promilia-Toolbox-new>

## 1. 本项目的许可（分离许可）

本项目由几类性质不同的内容组成，**不能把整个仓库或整个安装包统一视为同一个许可**：

| 内容 | 许可 / 归属 | 说明 |
|---|---|---|
| 本项目原创代码与文档（`src/`、`android/`、`tools/` 下的 Java / PowerShell 源码，`docs/` 文档） | **GNU GPL v3.0（GPL-3.0-only）** | 全文见 [LICENSE](LICENSE) |
| 互动地图的网页内容、点位整理数据、原创图标 | 星原档案室／普罗米利亚星图（<https://promilia.wiki>）：网页与桌面端代码 **MIT**，点位整理与原创图标 **CC BY-NC 4.0** | **不属于**本项目，也**不能**并入 GPL 授权的包；本项目只在 WebView 中打开其网页，不打包、不转存。详见 [licensing/THIRD-PARTY.md](licensing/THIRD-PARTY.md) |
| 《蓝色星原：旅谣》的游戏素材（立绘、图标、文本、音视频等） | 游戏开发商、发行商及其他权利人 | 本项目不主张任何权利，也不对其再授权；仓库不含任何游戏素材 |
| 第三方依赖：Shizuku API / Provider / AIDL 13.1.5 | **MIT**（© 2021 RikkaW） | 仅构建时从 Maven Central 下载，不随仓库分发；见 [licensing/Shizuku-MIT.txt](licensing/Shizuku-MIT.txt) |
| 第三方依赖：AndroidX Annotation 1.3.0 | **Apache-2.0** | 编译期依赖；见 [licensing/Apache-2.0.txt](licensing/Apache-2.0.txt) |

使用者自行放进 `android/app/assets/art/` 的图片（见 [docs/素材与授权.md](docs/素材与授权.md)）同样**不属于** GPL 授权范围。

`android/app/assets/loc_jp_*`、`android/app/assets/loc_patch_meta_tw.txt` 与 `loc_preset_cn.tsv` 是游戏文本的译文数据，版权归游戏权利人，**不属于** GPL 授权范围，也不应提交到公开仓库（已写入 `.gitignore`）。`native/loc/opencc/` 的简繁词典来自 OpenCC（Apache-2.0），许可文本见该目录。

## 2. 版本边界

- **1.2.0011 及更早版本**采用 MIT 许可，原文见 [licensing/MIT-legacy.txt](licensing/MIT-legacy.txt)；已经按 MIT 拿到这些版本的人，仍可按 MIT 使用其手中的那些副本；
- **自 1.3 系列起**发布的版本，本项目原创代码按 **GPL-3.0-only** 授权；
- 本说明不撤销此前已经合法授予的许可，也不对原始事实主张独占。

## 3. GPL 声明

本程序是自由软件：你可以依据自由软件基金会发布的 GNU 通用公共许可证第 3 版的条款，再分发或修改本程序。
发布本程序是希望它有用，但**不提供任何担保**，甚至不隐含对适销性或特定用途适用性的担保。详见 GPL-3.0 第 15、16 条。
你应当已随本程序收到一份 GPL-3.0 副本（见 [LICENSE](LICENSE)）；如果没有，请见 <https://www.gnu.org/licenses/>。

（以上中文为非官方译述，以下英文原文与 LICENSE 为准。）

> This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, version 3 of the License.
>
> This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
>
> You should have received a copy of the GNU General Public License along with this program. If not, see <https://www.gnu.org/licenses/>.

## 4. 获取源码

- 源码仓库：<https://github.com/cvbnmzx3004-prog/Azur-Promilia-Toolbox-new>；
- 每个发布的 APK 对应本仓库的同版本源码标签（tag），构建方法见 [docs/构建说明.md](docs/构建说明.md)；
- 通过网盘等渠道发布 APK 时，请在下载页附上本仓库地址，让拿到 APK 的人同样方便地拿到源码（GPL-3.0 第 6 条）；
- App「关于 → 素材与许可」里有许可说明与源码入口。

## 5. 官方渠道与作者说明（不是许可条款）

- 官方下载：<https://pan.quark.cn/s/85c2869422c3>；
- 作者：望无止（B 站）<https://space.bilibili.com/178541178>；
- QQ 群：**1 群 105608408（已满）**，**2 群 1138653614**；
- 作者发布的版本完全免费，作者不出售本工具，也没有授权任何人以作者名义收费；
- 依 GPL，任何人在遵守许可的前提下都可以再分发本工具（包括收取分发费用），作者不会也无法通过本说明另加限制；
- 作者的请求：修改版请明确标注为「修改版」并写明修改日期（GPL-3.0 第 5 条本来就要求），不要冒用作者的名义或署名发布，不要使用容易引起误认的名称；
- 参考的项目与网站：星原档案室 / promilia.wiki、licy18/promilia-map-tool、RikkaApps/Shizuku-API、X-Zero-L/AzurPromiliaCopilot、AndroidX Annotation、azupro.wiki；详细许可见 [licensing/THIRD-PARTY.md](licensing/THIRD-PARTY.md)。
