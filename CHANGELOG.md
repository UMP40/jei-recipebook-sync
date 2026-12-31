# Changelog

## 0.1.0+mc26.2

### Features
- 监听 `ClientboundRecipeBookAddPacket`、`ClientboundRecipeBookRemovePacket` 与 `ClientboundUpdateRecipesPacket`，将服务器下发的自定义工作台、熔炉、烟熏炉、高炉、营火、切石机及锻造台配方同步至 JEI。
- 为服务端自定义数据组件物品提供独立的 JEI 子类型识别（支持 `custom_model_data`、`item_model`、`firework_explosion` 染色家具、自定义药水内容等），同时保留原版既有子类型稳定并忽略耐久/附魔/铁砧修复惩罚等瞬态组件。
- 支持组件受限输入展示、基于来源引用计数的差异同步与失败回滚，适配增量解锁/撤回、重同步、JEI 重启与 Velocity 跨服切换。
- 回溯修复 `mezz/JustEnoughItems#4599`，避免 JEI 拦截带显式 `ClickEvent` 的聊天物品链接左键点击（`require = 0` 软注入以提升跨版本兼容性）。

### Technical Notes
- 针对 JEI 30.x 启用 R8 全量优化导致的局部变量槽复用问题，对 `SubtypeManager` 采用 Fabric Loader 内置 MixinExtras `@WrapMethod` 包装，避免传统 `@Inject(RETURN)` 触发 `VerifyError`。
