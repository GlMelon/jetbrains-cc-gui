# B1 Steer Spike 报告（2026-12-21）

> 结论：**GO**（务实版：Claude 长驻进程 mid-turn 注入 + 其余 provider 走各自协议原语或降级队列派发）。
> 本 spike 为 0.5–1 人日探路，不做完整实现；实验 harness 留档于本目录，供有 CLI 环境时复跑实测校准。

## Spike 要回答的三个问题与结论

### Q1：`claude -p --input-format stream-json` 长驻进程 turn 中收到第二条 user 行的实际行为

**结论：steer 语义成立**——CLI 在 turn 运行中从 stdin 收到第二条 stream-json user 行时，不报错、不忽略，而是**吸收进运行中的轮**（下个工具/步骤边界生效），并落为带 `source_uuid` 的 `queued_command` 附件；来不及吸收则排队为下一轮 prompt；busy→排队 / idle→立即投递。

**证据（静态 grep，CLI v2.1.353 官方 npm 包 win32-x64 二进制，约 172MB，未执行）：**

| 证据 | 位置/形态 | 含义 |
|---|---|---|
| `absorbed_mid_turn` | 二进制字面量 | turn 中吸收是 CLI 的一等概念（标志字段名） |
| `"type":"queued_command"` | JSON 序列化形状 | 被吸收/排队命令在 transcript 中的附件类型 |
| `source_uuid` | 字段名 ×2 | 投递回执的 uuid 锚点（上游 fold 匹配键） |
| `conversation_has_message_as_queued_command` | 内部字段名 | 会话模型显式跟踪 queued_command |
| `[InboxPoller] Session busy, queuing for later delivery` / `Session idle, delivering` / `delivered mid-turn` | 日志串 | busy→排队、idle→立即投递、mid-turn 投递三分语义 |
| `tengu_subagent_steer_applied` | 遥测事件名 | steer 应用是显式事件 |
| 「The row the stopped turn wrote for it (a queued_command attachment) … until the prompt can no longer be put back」 | 二进制内嵌文档 | 中断时 queued 命令的生命周期（可回填、不留脏行） |
| 「Queued sends may coalesce into fewer turns」 | 二进制内嵌文档 | 排队投递可合并轮次 |
| 「(absorbed queued messages, task notifications, content from other turns)」 | transcript 范围文档 | 被吸收内容归属吸收它的轮 |

**佐证（agent-sdk 官方包静态 grep）：**

- SDK `writePrompt` 的 user 行形状 `{"type":"user","session_id":"","message":{"role":"user","content":[...]},...}` 与本地 `ClaudePersistentSendPath.buildUserMessageLine` 一致；SDK 对 CLI 的全部交互就是往该 stdin 持续写行 → **CLI 的 stdin 在 stream-json input 模式下整进程生命周期持续读取**（与本地 V1 interrupt 实测一致：`control_request{subtype:"interrupt"}` mid-turn 生效，本地已在用）。
- steer 管理协议（SDK 公开 API 对应的 control_request 子类型）：
  - `cancel_async_message`（`{message_uuid}` → 响应 `{cancelled:boolean}`）：取消尚未消费的排队消息；**refused（cancelled=false）= CLI 已把它取出执行**（上游以此区分 undelivered / folded）。
  - `update_queued_message`：排队消息可编辑 → 本地后续可做「steer 前改写排队消息」。
- `priority` 字段：SDK 文档明言 priority `'later'`「so a running turn cannot reorder them」→ 反证 user 行可携带 `priority`，`'next'` 即上游 steer 使用的值（透传字段，SDK 本体不设此键）。

**证据强度**：语义层面强（CLI 二进制 + SDK 线上协议 + 上游逆向注释三方互证）；**缺一次实机端到端**（本机无 CLI 与凭证）。复跑 `run-experiment.mjs` 可在实现首日以两段极小生成（计数 + 一个单词）补齐：① fold 帧在 stdout 的精确形状（`queued_command` 附件帧的 JSON 结构，本地 parser 需按此映射）；② steer 落在 result 与下一轮之间的行为；③ `cancel_async_message` refused 分支的响应形状。

### Q2：Codex / OpenCode 是否有等价机制

| Provider | 原语 | 证据 | 强度 |
|---|---|---|---|
| **Codex**（app-server 通道） | JSON-RPC `turn/steer`，参数 `{threadId, expectedTurnId?, input:[{type:"text",text}]}` | 本地 `CodexAppServerSession.steerAnswer`（`CodexAppServerSession.java:652`）已在异步问题场景调用同一方法；方法常量 `CliConstants.CODEX_APPSERVER_METHOD_TURN_STEER`（Codex 0.163+）；旧 CLI 无此方法时请求报错 → 明确的降级信号 | 强（本地已在用） |
| **OpenCode**（serve 通道） | 官方 v2：向运行中的 session 发 prompt = 进 inbox，「Steering wakes session execution」；UI 语义「Enter steers」（下一步边界生效）；`PATCH /session/{id}/inbox/{itemId}` 可改投递模式、`interrupt?resume=true` 带 pending steer 续跑 | 官方文档 docs/build/api + v2.3.0 changelog；本地 serve 路径现有 `POST /session/{id}/prompt_async` + SSE，busy 时再发一条即入 inbox | 中（文档证据；具体版本的端点/参数需实现时对实装 CLI 验证） |

结论：**三类 provider 均有原生等价物**，无 provider 需要「只能降级队列派发」的硬差异；降级路径仍保留（persistent/appserver/serve 未命中或版本不支持时 = 现有队列空闲派发语义，与 A2 send-now 手动兜底一致），但这是运行态降级而非架构缺失。

### Q3：go/no-go 与本地实现方案草案

**GO。** 物理通道已存在（Claude 长驻路径 stdin 跨轮不关闭，`CliPersistentProcess.writeStdinLine` synchronized 可复用）；CLI 语义已确认；三方 provider 原语齐全。风险集中在**收尾结算（settlement）**而非通道本身。

实现草案（按本地架构，规模预估 5–8 人日维持不变）：

1. **协议与入口**
   - 新增 `UpstreamAction.STEER_QUEUED_MESSAGE`（typed handler，`handler/steer/` 或并入 session 领域）+ payload `{queueRowId, message}`；下行复用队列状态事件扩展 steer 状态（`steered` / `undelivered`），或新增 `DownstreamEvent`——实现时按 payload 复杂度定，改枚举后跑 `generate-protocol-types.mjs`。
   - 前端能力闸口不下放前端判定：后端在 `SessionNegotiatedCapabilities`（`capabilities()`）增加 steer 支持位，由会话层按「provider + 当前路径（persistent/appserver/serve/one-shot）」协商下发。
2. **Claude 通道**（`cli/common/CliPersistentProcess` + `cli/claude/`）
   - `CliPersistentProcess` 新增 `injectMidTurn(line)`：仅当 `currentTurn != null` 时 `writeStdinLine`（复用既有锁），不新建 ActiveTurn；ActiveTurn 增 `pendingSteers` 记录 `{uuid, steerId}`。
   - user 行带 `uuid` + `priority:"next"`（透传扩展字段）。
   - 轮 handler 扩展：识别 fold 帧（`queued_command` 附件 + `source_uuid` 匹配）→ 下发 `steered` 回执；result 时对仍 pending 的 steer 发 `control_request{subtype:"cancel_async_message", message_uuid}`：
     - `cancelled=true` → 回执 `undelivered`（行回队列，不自动重发）；
     - refused → CLI 已取出（folded，含「作为下一轮执行」情形）→ 需登记「steer 跟随轮」：读行线程在 result 后短暂保留 handler 直到下一个 result 或超时，超时按 `undelivered` 收尾并 WARN。**这是本方案唯一的结构性改造点**（现读行线程 result 后即摘 handler，轮外行只 WARN 丢弃）。
   - one-shot 路径 stdin 写完即关 → steer 不可用属物理缺失，走降级队列派发（有意差异，总则六记录）。
3. **Codex 通道**（`cli/codex/appserver/`）：`steerAnswer` 同款 `turn/steer` 调用改投用户消息（`activeTurnId != null` 时可用；错误/旧 CLI → 降级）。`expectedTurnId` 栅栏天然防跨轮误投。
4. **OpenCode 通道**（`cli/opencode/serve/`）：serve session busy 时改发 `prompt_async`（入 inbox，默认 steer 语义）+ SSE 收尾不变；实现时对目标 opencode 版本验证 inbox/steer 端点行为。
5. **上游语义取弃**（对照 `8d03f3b61` steer-service.js，只取语义不搬实现）：
   - 取：steerId 格式校验、sessionId/epoch 匹配、uuid 锚定 fold（绝不按文本匹配）、每轮结算集合防双报、cancel refused = folded 的语义、undelivered 不自动重发。
   - 弃：per-session ledger 文件（本地 transcript 由后端权威，前端行状态走既有队列事件即可）、SDK runtime/turnSink 窗口概念（本地等价物是 `ActiveTurn` + persistent 进程注册表）、24+ 个修复中围绕 SDK runtime 生命周期的部分。
6. **测试**：纯函数（fold 匹配、结算集合、cancel 响应映射）单测；`CliPersistentProcess.injectMidTurn` 并发/关闭边界用源码字符串检查 + 进程级测试兜底；三方对称性按总则六逐项对照表落格。

## 复跑实验方法

```bash
node docs/spikes/b1-steer/run-experiment.mjs --claude <claude 可执行路径> [--cancel-test] [--outdir /tmp]
```

- 前置：CLI 已登录（`~/.claude` 有凭证）；成本 ≈ 两段小生成（60 行计数 + 一个单词），无工具调用。
- 观察点（输出 JSON 与 stderr 时间线）：
  1. turn 1 的 result 前 assistant 文本是否含 `BANANA` → 真 steer（吸收进当前轮）；
  2. `result` 行数 ≥2 → 第二行按新轮排队（非 steer，需改设计）；
  3. `queued_command` / `source_uuid` / `absorbed` 帧 → fold 帧形状，实现 parser 映射的依据；
  4. `--cancel-test`：`cancel_async_message` 的响应形状（尤其 refused 分支）。
- 若实测与本文档推断不符（例如 fold 帧不外发、或第二行被忽略），B1 结论需回滚为 no-go 重评——当前 GO 以静态证据链为前提。
