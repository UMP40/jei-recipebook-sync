# JEI RecipeBook Sync

<p align="center">
  <img src="src/main/resources/assets/jei_recipebook_sync/icon.png" alt="JEI RecipeBook Sync Icon" width="128" height="128" />
</p>

适用于 **Minecraft 26.2 (Fabric)** 的纯客户端 JEI 辅助模组。为**毛玉线圈物语**服务器制作与测试，也适用于任何未安装服务端 JEI 的原版 / Paper / Velocity 多人服务器。

## 模组功能

- 自 Minecraft 1.21.2 以来，服务端不再向客户端发送完整的配方表，仅当玩家解锁对应配方时通过配方书下发对应配方。本模组将下发的配方书与切石机配方同步至 JEI 中，使得在不依赖 JEIRecipeFix 等插件的情况下可以正常使用 JEI 搜索服务器物品与配方，并支持服务器自定义物品。
- 修复 JEI 在 26.2 分支的一个 Bug（参见：[`mezz/JustEnoughItems#4599`](https://github.com/mezz/JustEnoughItems/issues/4599)）。在启用左键作为展示配方快捷键的情况下，该 Bug 会导致聊天栏里任何带有 `show_item` 悬停事件的文本均不能触发 `click_event`，典型代表为无法提交每日集物。该 Bug 在 JEI 后续更新中修复，但 26.2 分支在修复前已停止更新。本模组将对应修复应用到了 26.2 分支的 JEI 中。

## 环境要求

- **Minecraft**: `26.2`
- **Fabric Loader**: `>= 0.19.0`
- **Java**: `>= 25`
- **依赖模组**:
  - [Fabric API](https://modrinth.com/mod/fabric-api)
  - [Just Enough Items (JEI)](https://modrinth.com/mod/jei) `>= 30.0.0`（已在 `30.48.0.244` 上测试）

## 构建

```bash
./gradlew build
```

构建产物位于 `build/libs/`。

## 许可

本项目采用 [GNU LGPL v3.0](LICENSE) 开源。
