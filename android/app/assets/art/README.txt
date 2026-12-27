界面图片槽位（可选）
================
把图片按「槽位名.jpg / .webp / .png」放在这个目录里，App 就会自动用它替换内置的程序化画面。
一张图都不放也完全能用。

槽位：hero / card_defog / card_perf / card_map / card_<新功能id> /
      server_cn / server_bili / server_tw / server_jp / about

可选 art.txt（UTF-8，TAB 分隔）：槽位  焦点x  焦点y  署名
  焦点是 0~1 的裁切中心；署名会出现在「关于 → 素材与许可」。

说明文档：docs/素材与授权.md

注意：游戏图片版权归权利方，本目录里的图片已被 .gitignore 忽略，请不要提交进仓库。
