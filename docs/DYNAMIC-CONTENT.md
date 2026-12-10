# Amphora 动态与远端内容分发总览

> 统一说明 Amphora 生态里所有远端/动态内容的归属、签名校验、缓存路径、熔断与发布流程，避免多处清单语义交叉。

## 1. 总体模型：3 个平行签名频道 + 插件自治

宿主侧所有动态内容统一经由 **`https://cache.amphora.build`**（`amphora-build/amphora-cache`，Cloudflare Worker + R2）分发，共用同一对 **Ed25519 密钥（`amphora-cache-2026-12`）** 与全局熔断开关（`REMOTE_DISABLED`）；每个频道通过独立的签名域和兼容边界彼此解耦。

| 频道 | 路径 | R2 对象前缀 | Ed25519 签名域与 Canonical Payload | 兼容保护 | 更新节奏 |
|---|---|---|---|---|---|
| **1. Runtime 频道**（Wine/FEX/DXVK/vkd3d/Turnip + Mono） | `GET /v1/runtime/p<N>.meta.json`<br>`GET /v1/runtime/p<N>.json` | `runtime/p<N>.{meta.json,json}` | `amphora-runtime-v1\n{protocol}\n{format}\n{sha256_lower}\n{size}\n{updatedAt}` | 按宿主↔`wineandroid.drv` 协议号 `p<N>` 隔离（当前 `p1`）；不兼容协议绝不推给旧 APK；APK 内置 `assets/amphora/recipe.json` 兜底 | 按周/按需（可独立于 APK 升级 Mesa/DXVK/FEX/Wine 补丁） |
| **2. Fixes 频道**（按游戏配置规则，D15 Layer 3） | `GET /v1/fixes/v1.meta.json`<br>`GET /v1/fixes/v1.json` | `fixes/v1.{meta.json,json}` | `amphora-fixes-v1\n{format}\n{sha256_lower}\n{size}\n{updatedAt}` | 端侧按本地 `SettingsCatalog` 白名单逐键校验，未知/新版设置项静默忽略；优先级 `内置 recipe.fixes < 签名远端 fixes < 用户单游戏设置` | 随时（测好一款游戏即可发布） |
| **3. Shader 频道**（众包 Fossilize `.foz`） | `GET /v1/foz/:bucket/index.json`<br>`GET /v1/foz/:bucket/:gameId.meta.json`<br>`GET /v1/foz/:bucket/:gameId.foz`<br>`POST /v1/foz/:bucket/:gameId/submit` | `pool/foz/:bucket/...`<br>`inbox/foz/:bucket/...` | `amphora-foz-v1\n{bucket}\n{gameId}\n{sha256_lower}\n{size}\n{updatedAt}` | 按翻译层大版本分桶（如 `dxvk3-vkd3d3`），端侧本地 `fossilize-replay` 编译到当前 GPU | 每 6 小时自动合并 |

### 插件自治（不进宿主内容面）
游戏来源插件（`depotcore`、`amphora-plugin-vapor`、`amphora-plugin-itch` 等）自行管理其业务所需的远端内容（商店目录、Depot 下载、ColdClient / Valve Steam DLLs 清单等），宿主仅提供插件协议与存储代理，不接管插件的依赖分发。

---

## 2. 端侧落盘与防篡改规则（`:sdk`）

| 频道 | SDK 模块 | 本地目录 | TTL / 退避 | 离线与防篡改策略 |
|---|---|---|---|---|
| **Runtime** | `RuntimeChannelSync` | `files/amphora/runtime-channel/p1.{meta.json,json,checked}` | 成功/404: 6h；错误: 30m；503: 6h | 读取与同步均校验 Ed25519 + SHA-256 + HTTPS URL；篡改即清除；不静默中断已安装运行环境 |
| **Fixes** | `GameFixSync` | `files/amphora/fixes/v1.{meta.json,json,checked}` | 成功/404: 6h；错误: 30m；503: 6h | 启动时立即可读本地已验签缓存，后台非阻塞拉取更新并响应式推送到 `SettingsRepository` |
| **Shader** | `ShaderCacheSync` | `cache/amphora/games/<id>/fossilize/pool/cloud.{foz,sha256,...}` | 命中 6h；未命中 10m；503: 6h | 验签 + SHA-256 + `\x81FOSSILIZEDB` 魔数校验；计量网络限制 ≤ 4 MiB；不阻塞启动 |

> 说明：APK 内的 `sdk/src/main/assets/amphora/recipe.json` 字段 `shaderCacheUrl` 目前仍指向 `https://cache.amphora.build`（为保 `:sdk` 0.2.0 冻结 ABI 不改公开字段名，待 0.3 时再规划更名）。

---

## 3. 发布流程（私钥永不离开 `amphora-cache`）

所有签名私钥（`SIGNING_PRIVATE_KEY`）与发布凭证（`MERGE_TOKEN`）**仅保存在 `amphora-build/amphora-cache` 的 GitHub Secrets 中**：

1. **发布一条新的按游戏修复（Fixes 频道）**
   - 在 `amphora` 仓库新增/修改 `fixes/<id>.json`（必须写明 `reason` 和真机验证 `source`）。
   - 运行 `python3 tools/sync-fixes.py --sync` 同步进 `recipe.json`，并过 CI（`sync-fixes.py --check` + `RecipeTest` 强校验 `SettingsCatalog`）。
   - 合并进 `main` 后，在 `amphora-cache` 触发 **Publish Per-Game Fixes** workflow（`.github/workflows/publish-fixes.yml`），自动拉取、打包、Ed25519 签名并发布到 `/v1/fixes/`。

2. **发布兼容的 Runtime 频道更新（Runtime 频道）**
   - `amphora-engine` CI 发布新 Runtime Release 后，更新 `amphora/sdk/src/main/assets/amphora/recipe.json`（若未改宿主↔`wineandroid.drv` JNI/socket 协议，仍属 `protocol = 1`）。
   - 在 `amphora-cache` 触发 **Publish Runtime Channel** workflow（`.github/workflows/publish-runtime.yml`），自动导出 `p1.json`、Ed25519 签名并发布到 `/v1/runtime/p1.*`。

3. **紧急熔断**
   - 在 Cloudflare Dashboard 将 `amphora-cache` Worker 环境变量 `REMOTE_DISABLED` 设为 `"true"`，所有 `/v1/*` 立即返回 `503`，端侧自动退避 6 小时并无缝回退本地已验签缓存或 APK 内置 `recipe.json`。
