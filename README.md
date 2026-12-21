# GBF Cache（单 App 版）

> **非官方项目**：GBF Cache 与 Cygames, Inc. 无关联，未获其授权、认可或赞助。Granblue Fantasy 及相关名称、角色和素材归其权利人所有。本项目仅供个人学习与本地缓存研究；使用前请自行确认是否符合游戏服务条款。

GBF Cache 是一个 Android 端的《Granblue Fantasy》静态资源缓存加速器。它把 **VPN 分流、mihomo 规则引擎、GBF 缓存核心和 UI** 集成在同一个 APK 中，不需要安装 FlClash，也不需要 Root 或额外框架。

> 当前仓库处于开发阶段。构建方式见 [BUILD.md](BUILD.md)，架构与实现细节见 [DEVELOPMENT.md](DEVELOPMENT.md)。

## 仓库结构

- `android/`：第一方 Android App。
- `core/`：第一方 Go 缓存核心。
- `third_party/cmfa-aar/`：用于构建 CMFA core AAR 的最小工程。
- `third_party/cmfa-src/`：CMFA 上游源码快照，供审计和重建参考；APK 构建不直接使用。
- `scripts/`：统一构建脚本。

> **SkyLeap 不支持**：当前单 App 版不支持 `com.dena.skyleap`。SkyLeap 不信任用户安装的 CA，单 App 无法强制其信任；TLS 握手失败会导致白屏。请使用实测信任用户 CA 的浏览器，或让 SkyLeap 直连（不加速）。原因见下文「SkyLeap 不支持」。

## 目标

- 只接管选中的浏览器流量，其他 App 直连。
- 自动发现可处理 `https` 的已安装浏览器，首次运行默认全选，可在 App 内多选。
- GBF 静态素材走本地缓存核心；动态 API 不缓存。
- 一个 APK、一个 VPN 开关、内置规则，不需要手动导入配置。
- 不使用上游代理；非 GBF 流量不经过任何远程服务器。

## 工作原理

```text
选中的浏览器
      │
      ▼
Android VpnService / TUN
      │
      ▼
mihomo（CMFA core，进程内）
      ├─ GBF 域名 ──► 127.0.0.1:8124 ──► GBF core（MITM + 缓存）
      └─ 其他域名 ──► DIRECT
```

App 自身和 GBF core 子进程不加入 VPN allowlist，因此它们的回源流量会绕过 TUN，避免形成回环。

## 功能

- 系统级 VPN 分流，覆盖实测信任用户 CA 的 WebView 浏览器。
- 只代理已勾选浏览器；App 自身和其他 App 直连。
- 内置 GBF 域名规则，无需导入 FlClash 配置。
- 静态素材磁盘缓存、缓存命中统计、缓存清理。
- 可选 RAM 缓存和预取（移动端默认关闭）。
- QUIC/UDP 443 拦截，强制回退到 TCP，保证缓存生效。
- 本地 CA 证书安装入口。
- 关于页自动检查 GitHub Release，支持应用内下载并调用系统安装更新。
- 系统快捷设置磁贴，一键启停代理核心。
- 订阅代理（开发版）：支持多订阅保存但仅一个启用；支持 Clash YAML、v2ray 分享链接/Base64（vmess、vless、trojan、ss、hysteria2、tuic）与 HTTP 订阅地址；可切换“仅 GBF 上游流量”或“已选浏览器全部流量”走订阅节点；支持自动选择最快节点、手动切换、延迟测试、订阅过期/流量显示与可配置自动更新。开发版 `dev-2.0.1` 不检查应用内更新。
- Clash Meta 风格深色卡片 UI：首页核心卡片、运行指标、订阅代理、浏览器范围、缓存管理，底部提供日志、证书、设置、帮助、关于入口。

## 环境要求

- Android 8.0（API 26）及以上。
- arm64-v8a 设备。
- 首次开启 VPN 时系统会要求授权。
- 浏览器需要信任本地 CA 证书，才能正常访问 HTTPS GBF 资源。
- SkyLeap（`com.dena.skyleap`）不支持，原因见下文「SkyLeap 不支持」。

## 安装与使用

1. 安装 `GBF-Cache-dev-2.0.1.apk`（arm64-v8a）。
2. 打开 App，进入“浏览器代理范围”勾选目标浏览器（不要勾选 SkyLeap）。
3. 进入“证书”页安装 CA 证书，按系统提示把证书安装为用户 CA。
4. 返回首页，点击“代理核心”卡片，在系统弹窗中授权 VPN。
5. 等待核心卡片显示运行中；点开“运行指标与缓存监控”可查看 PID、缓存命中、请求与 H2 复用。
6. 首页“静态缓存管理与维护”可查看缓存统计、清理或瘦身，并可切换 RAM 缓存与后台预加载。
7. 如需使用订阅节点，点击首页“订阅代理”卡片：启用代理、选择仅 GBF 上游或已选浏览器全流量模式，粘贴链接、从剪贴板导入或扫码添加订阅，并可手动切换节点或测速。
8. 底部可进入“日志”“设置”“帮助”“关于”；可将“GBF Cache”添加到系统快捷设置，用于一键启停。首次使用前仍需在 App 内完成 VPN 授权和浏览器选择。

## 订阅代理

- 订阅仅保存在应用私有目录，默认不加密；订阅链接和节点凭据不会写入日志。
- 订阅更新仅作用于当前启用的订阅；订阅更新后会清除之前的手动节点选择并回到自动选择。
- 自动选择组使用 `url-test` 持续检测可用性，手动节点不可用时监控任务会切回自动组。
- 仅 GBF 模式：GBF 域名 → `gbf-core` → 本地 HTTP 代理端口（`127.0.0.1:17890`）→ 订阅节点；其他流量直连。
- 全流量模式：已选浏览器中非 GBF 流量也经订阅节点转发；VPN allowlist 外的 App 不受影响。
- 订阅代理流量不进入 GBF 静态缓存，缓存仅处理 GBF 域名静态资源。

## CA 证书

- GBF core 首次启动后会生成 `files/certs/ca.crt`。
- App 内“证书”页提供“安装 CA 证书”按钮，会调用系统 `KeyChain` 安装流程。
- 如果系统不支持直接安装，可导出到 Download 目录后手动导入：
  `设置 → 安全 → 加密与凭据 → 安装证书 → CA 证书`。
- 证书 issuer 为 `GBF Local Accelerator`。
- **浏览器是否信任用户 CA 取决于其 WebView/网络栈实现，需要实测。** 如果出现 SSL 证书错误，请先确认 CA 已安装并启用；单 App 无法强制浏览器信任用户 CA。

## 浏览器范围

App 会在“浏览器代理范围”页自动发现可处理 `https` 链接的已安装浏览器，并以复选框列表展示：

- 首次运行默认勾选全部已发现浏览器；SkyLeap 即使被默认勾选，也应手动取消。
- 可同时勾选多个浏览器；勾选结果会保存。支持全选、清空选择与刷新列表。
- SkyLeap（`com.dena.skyleap`）即使未被系统查询返回，也会作为显式候选列出，但当前不支持，不应勾选；原因见下节。
- 未勾选的 App 不经过 VPN，保持直连。
- App 自身和 GBF core 永远不会加入 allowlist。
- VPN 运行期间修改勾选，需要重启 VPN 后生效。

## SkyLeap 不支持

当前单 App 版不支持 SkyLeap（`com.dena.skyleap`）。

原因：

- SkyLeap 的 WebView/网络栈不信任用户安装的 CA；单 App 无法向其他应用注入信任配置。
- GBF 域名被分流到 GBF core 后，core 使用本地 CA 终止 TLS；SkyLeap 拒绝该 CA，握手失败，表现为白屏或无提示。
- SkyLeap 的信任锚由自身决定，单 App 无法向其注入信任配置。修改客户端或安装系统 CA 不属于当前支持范围，并可能带来客户端完整性、更新和账号风险。

可行替代：

- 使用 Chrome、Via 或其他实测信任用户 CA 的浏览器。
- 如需继续使用官方 SkyLeap，请将其从 VPN allowlist 中移除，让它直连；此时没有缓存加速。

> 本项目不提供 SkyLeap 客户端修改、重打包或注入方案。

## 缓存说明

- 静态素材：图片、音频、视频、JS、CSS 等可缓存。
- 动态 API：`game.granbluefantasy.jp` 等动态接口不缓存。
- 缓存目录：`files/cache/gbf/https`。
- 可在首页“静态缓存管理与维护”页查看缓存大小、清理缓存、执行缓存瘦身。
- RAM 缓存和预取默认关闭，可在缓存页切换，避免移动端内存和网络抖动。

## 验证缓存是否生效

1. 打开 GBF，进入游戏或切换页面。
2. 回到 App 查看“磁盘命中”是否增长。
3. 查看日志中是否出现 GBF core 的缓存命中记录。
4. 断网后重新进入已缓存页面，静态素材应仍可加载（动态 API 仍需要网络）。

## 故障排查

### VPN 无法开启

- 确认至少勾选了一个已安装浏览器。
- 确认系统 VPN 授权已允许。
- 检查是否有其他 VPN/代理 App 正在运行。
- 查看 App 日志中的 `VpnService` 错误。

### 浏览器无法访问 GBF / SSL 错误

- 确认 CA 已安装为用户 CA 并在系统设置中启用。
- 确认系统时间正确。
- 重新安装 CA 后重启浏览器。
- 如果浏览器是 SkyLeap：当前不支持，见上文「SkyLeap 不支持」；请将其从 VPN allowlist 移除或改用其他浏览器。

### 缓存命中不增长

- 确认目标浏览器已安装并已勾选。
- 确认 VPN 状态为 RUNNING，代理徽章显示 VPN ACTIVE。
- 确认 GBF core 正在监听 `127.0.0.1:8124`。
- 检查 QUIC 是否被正确拦截。
- 查看日志中是否有 `disk_hits` 增长。

### 开启 VPN 后网络异常

- 关闭 VPN，确认网络恢复。
- 检查是否误把 App 自身加入 allowlist。
- 检查 GBF core 是否崩溃；VPN 应自动停止或提示错误。
- 确认只代理已勾选浏览器。

### 浏览器证书错误

这是已知风险。单 App 方案无法强制 WebView 信任用户 CA。可尝试：

- 在 App 内勾选其他信任用户 CA 的浏览器。
- 在系统设置中确认 CA 已安装并启用。
- 如果仍失败，请改用其他信任用户 CA 的浏览器；本项目不提供浏览器补丁或注入方案。

## 安全与隐私

- 所有缓存和代理都在本机运行。
- 不使用远程上游代理。
- 非 GBF 流量直连。
- VPN 只接管选中的浏览器。
- 本地 CA 仅用于 GBF 域名 MITM；请勿把 CA 私钥分享给他人。
- 不建议在不可信设备上安装本地 CA。

## 卸载

1. 关闭 VPN。
2. 停止 Go Core。
3. 卸载 App。
4. 如需彻底清理，删除系统用户 CA 中的 `GBF Local Accelerator` 证书。

## 许可证

本项目整体按 **GNU General Public License v3.0** 分发。完整许可证文本见 [LICENSE](LICENSE) 和 [COPYING](COPYING)；新构建的 App 内也可在「关于 → 开源许可证」查看全文。

本项目包含或链接以下组件：

- GBF-Accelerator：MIT（`licenses/GBF-Accelerator-MIT.txt`）
- mihomo：GPL-3.0（`licenses/mihomo.txt`）
- ClashMetaForAndroid core：GPL-3.0
- AndroidX / Kotlin / kotlinx / purego：Apache-2.0（`licenses/Apache-2.0.txt`）

由于集成了 CMFA core，最终 APK 按 GPL-3.0 分发。源码和构建脚本见本仓库；分发二进制时需要同时提供对应源码。Release 页面会链接对应源码 tag 和源码归档；详见 [NOTICE](NOTICE)。

- v1.2.0 源码 tag：https://github.com/Lanfearr/GBF-Cache-for-Android/tree/v1.2.0
- v1.2.0 源码归档：https://github.com/Lanfearr/GBF-Cache-for-Android/archive/refs/tags/v1.2.0.zip

## 相关文档

- [BUILD.md](BUILD.md)：构建环境、CMFA AAR、APK 构建与验证。
- [DEVELOPMENT.md](DEVELOPMENT.md)：架构、数据流、关键实现和测试计划。
- [gbf-cache.yaml](android/app/src/main/assets/gbf-cache.yaml)：内置 mihomo 配置。
