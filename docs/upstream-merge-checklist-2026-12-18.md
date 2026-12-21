# Upstream 合并清单（upstream v0.6.8 → v0.7.1 → 本地 feature/v0.6.7）

> 基准：merge-base `1c05436e9`；远程参照分支 `feature/v0.7.1`（本地已建，跟踪 `upstream/feature/v0.7.1`）。
> 结论来源：2026-12-18 全候选可行性评估（4 个专项分析 + 次级候选排查）。
> 规则：所有项均无法直接 cherry-pick（本地已迁移 typed handler + SSOT 协议体系，远程仍为字符串派发 + 裸 JS 回调），一律「参考远程实现、按本地架构适配重写」。每项合并前必须先做对比分析（防重复/遗漏），完成后在本清单登记 commit。
> 效果预览：`docs/merged-features-mockup.html`（A1 胶囊/A2 send-now/B3 编辑合并/A3 恢复条，可交互）、`docs/history-pagination-mockup.html`（历史列表分页，可交互）。

## 下次继续（2026-12-21 会话交接）

已落地：A2（send-now）、A3（队列恢复）、B3（edit-group）、历史列表分页（B4 本地化）、A4（usage 瘦身版，聚合已下沉后端）、B1（steer，见下）、B2（跨分页提问目录，见下）；A1/B4 裁定不移植。剩余待做：
- **B1 实测校准**（人工核对时顺带）：在装有 CLI 的环境跑 `docs/spikes/b1-steer/run-experiment.mjs`，核对 fold 帧是否外发 stdout、cancel_async_message 响应形状；若与静态证据不符（fold 帧不外发/第二行被忽略），steer 结算仍按「result 时 cancel + 超时保守 delivered」兜底，仅需修正 fold 提前确认的期望
- **B2 实测校准**（人工核对时顺带）：打开 >30 轮的翻页历史会话核对提问目录三态（触发胶囊出现/索引读取/seek 预览），确认「加载更早」游标不被 seek 移动；grok/kimi/pi 走一遍目录路径（provider 均一路由,测试未覆盖真实盘 reader）

## 状态图例

⬜ 待合并 | 🔄 进行中 | ✅ 已完成（附 commit） | ⏸️ 暂缓 | ⛔ 不移植（附理由）

## 〇、上游增量待评估（2026-12-21 新摸底，评估基线 `b7f8fb97b` 之后）

2026-12-18 全候选评估的基线是 `b7f8fb97b`（12-17）；其后上游又进了 ~16 个提交（截至 `a87fe2b24`，12-20），以下为首轮分诊（按回移植价值排序，未做逐项对比分析）：

| 组 | 提交 | 内容 | 规模 | 首轮判断 → 2026-12-21 逐项结论（详录见下方「〇.1」） |
|---|---|---|---|---|
| A-1 | `63db00469` | steer 时保留 editor 文件 chips（useMessageSender） | 46 行/2 文件 | **⛔ 不移植（病灶不存在）**：本地 steer 与普通发送同为原文透传，上游要修的「文本构造不对称」本地没有 |
| A-2 | `685f1caea` | 文件目标在 draft 编辑/queue recovery 中保留 | 570/-366，21 文件 | **✅ 已按本地架构落地（并入 A-3 一并实现）** |
| A-3 | `4afcf5188` | 发送前解析 editor file chips + queue drafts 保留 | 192/-73，4 文件 | **✅ 已按本地架构落地**（`72cc7823e`） |
| A-4 | `8e5f09db4` | 压缩回复 + queue backups 保留（0.7.1 收口） | 116/4 行，7 文件 | **✅ queue 部分**已同源移植（`8bcf703ea`）；**压缩回复部分**并入 B 组定性 |
| A-5 | `cdcfbef3a` | 邮箱地址旁文件引用误判修复 | 实为 14 行/2 文件（清单首轮规模记录有误） | **✅ 已按本地等价位置落地**（`57e79b29f`：病灶在 findMatches 而非 ai-bridge） |
| B 组 | `d92d1ad47`+`09e43643f`+`eaf67f651`+`38f736355` | Claude compaction 段修复系列（live 段分割/晚到 step 更新/压缩段调和） | 合计 ~1300 行 | **⛔ 不移植（2026-12-21 对比定性）**：病灶为 SDK bridge 推流模型专属，本地 CLI 直连架构三层挂载点均不存在；同主题场景本地已有等价机制覆盖（详录见「〇.2」） |
| C-1 | `b7e8eefdd` | Gemini step thinking 先于调用 + stream/stored cursor 分离 | 实为 2 文件 169 行（清单首轮规模记录有误） | **⛔ 暂不移植（2026-12-21 对比定性）**：本地 message-service.js 与远程深度分叉（1487 行差异，含本地自有 250 行块），patch 基代不存在；以终态重写需连带移植整套 tool 簿记中间结构，冲突面大；病灶为 thinking 展示级双消费，非功能损益（详录见「〇.4」） |
| C-2 | `6124a9fda` | Gemini agy CLI 无头 spawn 禁后台自动更新 | 46 行/3 文件 | **✅ 已落地（2026-12-21，详录见「〇.4」）** |
| D-1 | `430a20acf`（PR #2194：`a01ed94ed`+`9704e2356` 等） | **/btw 侧问**：主回合运行中提侧问，绑定会话与模型 | ~816+ 行，24 文件 | **✅ 已按本地架构务实版落地（2026-12-21，详录见「〇.3」）**：one-shot CLI 承载替代已移除的 daemon runtime，浮层问答不进主 transcript |
| E 组 | `6f64c7846` | RTL 按段落定方向 | 190/11 行 | **倾向不移植**：本地 10 locale 无 RTL 语言 |
| E 组 | `5f769fb6f`+`4b2e3cf65` | Codex 悬浮宠物重绘优化 | ~170 行 | **不移植**：本地无 pet 功能 |
| E 组 | `a87fe2b24` | changelog 历史按需加载（perf） | 356/-65，14 文件 | 低价值：本地 changelog 交互需先确认有无卡顿诉求 |
| E 组 | `bb0cde519` | ai-bridge MCP 无响应子进程 reap + 关停硬化 | 305/-37，17 文件 | 待对比：本地 `cli-spawn.js` 已有 reap 关键词命中，可能部分已有 |
| E 组 | `234611114`/`ee7374b73`/`d0dfbec00`/`38f736355` | 测试基建/CI 稳定化 | — | test-only：随所属功能组顺带，不单独立项 |

### 〇.1 增量 A 组逐项结论（2026-12-21，3 个 commit）

**共同主题**：队列消息的内容保真（quote 文本 + 文件 chip 目标跨 enqueue → 备份 → 恢复 → 派发 → steer → 编辑全链路不丢）。上游四个提交（A-1~A-4）在其自有架构（FileTagSpan 位置跟踪 / draftContent/draftFileSpans / review 机制）上迭代三版；本地按自身架构一步到位。

1. **A-1 `63db00469` ⛔ 不移植**。上游病灶 = steer 路径只做 quote 展开、普通 Claude 发送会解析 @fileReferences→绝对路径，两条路径文本构造不对称。本地两条路径都是原文透传（文件上下文走结构化 `fileTags` 旁路，`@displayPath` 由 CLI 按 cwd 解析），**天然对称、无病灶**。其揭示的「队列项必须携带文件引用快照」缺口并入 A-2/A-3 落地。
2. **A-2+A-3 ✅ `72cc7823e` fix(queue): carry quote and file-reference snapshots across the queue lifecycle**。本地实证病灶（比上游更重）：① `renderQuoteTags` 每次 prune 输入框外令牌，入队后用户继续打字或重启恢复即剪掉队列项引用的 quote，派发时 `expandQuoteTokens` **静默丢弃**（内容丢失）；② 队列项无 fileTags 快照，派发从已清空的输入框现取 → Codex 注入丢失；③ steer 直接发送含 PUA 令牌的原文（未展开）；④ 编辑回填丢 quotes/chips。修复 = 提交时（deferred clear 前）快照 `quotes`+`fileReferences` 随队列入队/备份/恢复（Store 已有 validateStringMap 支持，Java 零改动）+ 消费点（派发/steer/编辑）restoreQuotes + 新 `applyFileTags` imperative handle 重注册映射并重渲染 chips。**有意差异**（vs 上游终态）：不做发送前 `@displayPath`→绝对路径文本替换（本地直发语义=CLI 解析 @mention，改动影响面大收益小，留档）；不做 FileTagSpan 位置跟踪与 draftFileSpans（本地 renderQuoteTags/renderFileTags 管线已具备令牌→chip 重建能力）；不做 rekeyRestoredQuotes（原 id 重注册无冲突源）。**验证**：quoteRegistry 3 新例 + useMessageQueue 3 新例过、`tsc`、`vite build` 过。
3. **A-4 queue 部分 ✅ `8bcf703ea` fix(queue): harden recovery store release and manifest validation**。本地 Store 与远程修复前逐字同源（A3 照搬时点），四处对照直移：release 空 items → owners.remove + sweepBlobsQuietly（留 savedAt-only 残记录的旧行为废弃）；空 owners 会话目录整体回收；manifest 读取时 validateRecord 全 owner 结构校验（revision/savedAt/items/attachment.blob，防半可读 manifest 被修剪/blob 收集破坏）；全局过期清扫 1 小时限频（原来每次 tab 切换都全扫）。测试 2 新例 + 1 断言收紧，**16/16 过**。压缩回复部分（messageSync 延迟快照匹配）→ 见 B 组定性。
4. **A-5 ✅ `57e79b29f` fix(webview): ignore email-style @ prefixes when matching file references**。清单首轮规模记录有误（写成 ai-bridge 297 行，实为前端 14 行）。上游病灶在 messageText @解析器；本地等价病灶在 `useFileTags.findMatches`（遍历每个 `@` 与注册表匹配，`dev@app.ts` 命中 `app.ts` 文件名别名误转 chip）。同语义一行修复（@ 前是 email 字符集则跳过）。改动孤立，tsc/build 兜底，无独立单测（hook 级 DOM 依赖，成本>收益，留档）。

### 〇.2 增量 B 组定性（2026-12-21，⛔ 不移植）

**结论**：上游 compaction 三层修复（`d92d1ad47` 段分割 + `09e43643f` 桥/handler/webview 三层调和 + `eaf67f651` 压缩回复保留/晚到 step 更新 + `38f736355` 测试稳定化）的病灶在本地架构下**不成立**，整组不移植。

逐层核对（探索报告结论）：
- **① ai-bridge 层**：上游改 `stream-event-processor.js`/`persistent-query-service.js`（compact_boundary/compact-summary 帧 flush deltas + 重置 cursor）——两文件本地不存在；本地 Claude 交互流由 Java 直接 spawn CLI（`ClaudeCliSession` 直读 stdout），不经 ai-bridge（`claude-channel.js` 头注释明示 SDK 已移除，ai-bridge 仅服务一次性 marker 协议任务）。
- **② Java 层**：上游改 `ClaudeMessageHandler`/`CallbackHandler`/`ClaudeSession`（关闭 live assistant 行、`onCompactionBoundary` 先于新行发布、`lastClosedAssistantMessage` usage 归属）——本地全 `src/main/java` 无任何 compaction 回调/字段；`ClaudeCliStreamParser` 帧类型 switch 无 compact 分支，未知帧 debug 丢弃。usage 归属走「最终 assistant 消息」直连路径，无拆段可发生。
- **③ webview 层**：上游 `reconcileCompactionRows`（按 segment 重排压缩前缀）本地不存在；同主题场景（压缩后快照收缩、流式气泡与持久化副本调和）由本地自有机制覆盖：`preserveLatestMessagesOnShrink`（收缩保尾 + merge-guard 防双显，注释直接点名 compact 场景）+ `ensureStreamingAssistantInList`（__turnId 精确匹配 + 尾窗弱匹配）+ 重放路径 `attachCompactBoundaryMetadata`（compact_boundary 行与 isCompactSummary user 行配对，仅展示层）。**A-4 的「压缩回复」部分同属此范畴，一并裁定不移植**。
- **残余观察项**（留档非欠账）：若未来 CLI 直连 stdout 输出未识别的 compaction 帧，本地会静默丢弃（仅 debug 日志）——届时该 turn 的内容/usage 可能出现缺口，需按 ClaudeCliStreamParser 帧类型补解析。

### 〇.3 增量 D-1 `/btw` 侧问（2026-12-21，✅ 已按本地架构务实版落地）

**远程形态**（PR #2194，`430a20acf`，~816 行/24 文件）：`/btw <问题>` 在主回合运行中提侧问，浮层面板多轮问答，独立 runtime（daemon persistent-query-service）执行、绑定来源会话与模型、effort 隔离（`cba777518`）、refusal fallback、transcript 快照授权（`bindSideQuestionSession`）。其执行承载（ClaudeSDKBridge/daemon/runtime-registry）本地已随 SDK 模式移除，无法照搬。

**本地务实版（one-shot CLI 承载）**：
- **协议**（SSOT 三件）：上行 `ask_side_question`/`cancel_side_question` + 下行 `side_question.result` + `SideQuestionRequestPayloadField`（requestId/question）/`SideQuestionResultPayloadField`（requestId/status/answer/error），生成器注册 `sideQuestionRequest/Result`。provider/model 不上送——后端按当前会话路由（与 steer 同约定）。
- **后端**：`SideQuestionService`（session 包，可注入 QuestionRunner 单测）= 每次 ask spawn `claude -p --output-format json [--model M]` 短命进程（不经主会长驻通道、不写主 transcript，与远程「答案不进主对话」同语义）；问题经 stdin 投递并关闭、stdout 守护线程 drain、`registerAuxiliaryProcess` 纳入生命周期、150s 硬超时 + cancel 均走 `PlatformUtils.terminateProcess` 杀进程树（总则六确定性终止）；env 与主会话等价（buildBaseEnvironment + readClaudeCliEnvironment + configDir + projectPath + gateway）；`extractAnswer` 解析 `result` 字段；**所有失败路径必答 error**（empty/unsupported/model_failed/timeout/cancelled，`history.directory.result` 同承诺）。typed `SideQuestionActionHandler` 双 action 一 handler，`ChatWindowDelegate` 注册。
- **前端**：`sideQuestionStore`（模块级外部 store：open/turns[question|answer|pending|error]，useSyncExternalStore）+ `sideQuestionBridge`（requestId 匹配 + 165s 超时兜底）+ `SideQuestionPanel`（右上浮层，MarkdownBlock 渲染答案、复制、首答 pending 禁输入、错误码→i18n 映射）+ `useLocalSlashCommands` 增 `side_question` 分支（`/btw` 开面板、`/btw <问题>` 直问）+ ChatScreen 渲染（messages-shell 锚位）+ App 会话/Provider 切换 `closeSideQuestion()`。`/btw` 经后端 `SlashCommandRegistry` 注册为 claude-only 本地命令（LOCAL_COMMANDS + LOCAL_ACTION_RULES，后端 SSOT 下发——远程是前端注入条目，本地架构更干净）。
- **有意简化**（vs 远程，留档）：① follow-up 为独立新问（one-shot 无记忆，不携带 history 轮次）；② 无 runtime 复用/effort 隔离/refusal fallback（daemon 概念本地不存在）；③ 无 transcript 快照授权（会话切换直接关面板替代）；④ 无 `/btw` 提交的输入历史豁免（本地 useSubmitHandler 统一记历史，无害）。
- **i18n**：10 locale × 13 键（`sideQuestion.*`）；覆盖检查 FAIL 经 stash 实证为存量债务（zh-TW missing=620 逐位一致）。
- **验证**：Java 定向（SideQuestionServiceTest 9 例 + SideQuestionActionHandlerContractTest 4 例）、vitest（sideQuestionStore 5 + sideQuestionBridge 3）、`tsc --noEmit`、`vite build`。**核对提示**（人工）：Claude 会话中输入 `/btw 怎么用 X API` → 右上浮层打开并出现 pending → 回答流式渲染完成后可复制/继续追问；主对话 transcript 不出现该问答；切会话/切 provider 后浮层关闭。

### 〇.4 增量 C 组与 E-bb0cde519 定性（2026-12-21 二轮核查）

**上游增量**：`a87fe2b24` 之后仅 1 个 merge（`aad2d4f30`，PR #2197），与基线树逐字节相同，零实质新增量。

1. **C-2 `6124a9fda` ✅ 已落地**：agy CLI 后台自动更新在无头 spawn 时弹 Windows 控制台窗 / update.lock 竞争。本地 `agy-binary-verifier.js` 与远程修复前逐字同源，message-service（会话 spawn）/models-service（models 探测）的 `env = {...process.env}` 三处全部裸奔——病灶成立。按远程终态对齐：新增 `agy-env.js`（`AGY_CLI_DISABLE_AUTO_UPDATE=true` 规范注入 + Windows 大小写变体清理）+ verifier probeEnv（--version/--help 两探针）+ 两 service spawn env。verifier 测试补 1 例（16/16），message/models 160/160 过。
2. **C-1 `b7e8eefdd` ⛔ 暂不移植**：本地 `message-service.js` 与远程修复前深度分叉（1487 行差异，本地自有 250 行块），C-1 patch 依赖远程中间代结构（toolStates/pairToolId/turnBoundary/numericIdx/streamThinkingByStep）本地均不存在——patch 无法套用，以终态重写=连带移植整套 tool 簿记，冲突面大。病灶（SQLite stored 快照与 stdout thinking delta 共享归一化 cursor 致同前缀双消费/顺序错乱）在本地同族存在且更老（单一 `streamThinkingSnapshot` 跨 step 共享），但属**展示级瑕疵**（thinking 重复/顺序，不丢消息不丢数据）。留档触发条件：未来本地 gemini 通道与上游收敛、或 thinking 双消费被用户实测确认困扰时，按终态 `emitStepThinking`/`thinkingByStep{stream,stored}` 形态重写本地函数簇。
3. **E-bb0cde519 ⛔ 无需移植**：实质代码改动仅 3 行（killTimer 的 `!child.killed` 门控移除，SIGKILL 升级判定），本地 `mcp-status/process-manager.js` 已是修复后等价形态（且注释更完整）；其余 +191 行全为 test-only（fixture IPC/OMP deadline/Gemini fixture git 隔离），随本组不移植。

## 一、推荐移植项

| # | 状态 | 功能 | 远程提交 | 规模 | 难度 | 预估 | 对比分析结论 | commit |
|---|---|---|---|---|---|---|---|---|
| A1 | ⛔→并入三 | 等待用户输入时 tab 显示状态图标 | `f8ecafb02` | 129 行纯 Java | 低 | — | **2026-12-18 对比分析：本地已有等价实现，不移植**。本地 `TabAnswerStatus.AWAITING_APPROVAL` + `TabStatusPresentation` 绿色胶囊徽标（呼吸点 + 多语言文案），由三类确认对话框（工具授权/AskUserQuestion/计划审批，`PermissionService.registerDialogShower` 系）挂起触发 `enterAwaitingApproval()`、决策后恢复，覆盖 Claude/Codex/OpenCode 全闸口；另含未读红点（远程 unread dot 等价）。设计稿即 `docs/tab-status-mockup.html`。本地胶囊徽标比远程 SVG 图标 + tooltip 形态更强 | 无需 |
| A2 | ✅ | 队列消息 send-now（立即发送） | `eff9e9016` | 144 行纯前端 | 低-中 | 1–2 人日 | **2026-12-18 对比分析：本地无此功能，已适配移植**。远程语义 = 置顶该消息 + 清 refusal 标记 + 运行中先 interrupt + 空闲 drain 自动派发；本地队列无 refusal 机制，等价实现为复用既有 `reorder([id])` 置顶 + `loading` 时 `interruptSession()`，队列空闲派发 effect 天然承接，**未改 `useMessageQueue.ts`**。透传链 App→ChatScreen→ChatInputBox→ChatInputBoxHeader→MessageQueue（本地 `t` 用组件内 `useTranslation`，与远程 prop 传入不同）；新增 `.message-queue-send-now` 样式（accent hover，修正了远程 `--primary-color` 不存在的问题）+ 10 locale `chat.queue.sendNow/sendNowLabel` 键 + 3 个组件测试。**验证**：vitest 3/3、`tsc --noEmit` 通过、`vite build` 通过（i18n 覆盖检查的 FAIL 为预先存在的 locale 债务，stash 实证与本次无关）。**核对提示**：排队 ≥1 条消息 → 行内出现 ↑ 按钮 → 点击后若运行中则中断并优先发送该条 | `6dcc4ee8b` |
| A3 | ✅ | 重开会话恢复未发送排队消息 | `4152221b4` + `a5b38738f`/`db521f7b9`/`66cc0b873`/`b7f8fb97b` | ~47 文件 | 中高 | — | **2026-12-18 已按裁剪版移植，分两批落地**。① 后端（`0fb1de3cc`）：`QueueRecoveryStore` 735 行**逐字照搬**（页作用域 lease/原子清单写/revision 栅栏/附件 blob 引用计数 GC/7 天清扫，纯 JDK+gson 自洽）；handler 重写为 `QueueRecoveryService` + `QueueRecoveryActionHandler`（typed `QUEUE_RECOVERY` action），响应改走 `QUEUE_RECOVERY_RESPONSE` 下行事件（requestId 匹配），替代远程的捕获 JS 通道；被替换会话改为下次请求时惰性退役（本地 HandlerContext 无 sessionChanged 钩子）；删会话清备份（挂 `HistoryWorkflowService.deleteOne/deleteMany`）。② 前端（`8dff4746d` + `b03f687c9`）：`queueRecoveryBridge`（typed 通道 + requestId 匹配）、`queueRecoveryPending`、`useQueueRecovery`（裁剪 steer deliveryStatus 分支）、`QueueRecoveryNotice`（裁剪 paused 段）四件套；本地 `useMessageQueue` 织入备份/派发标记/ready 守卫（备份不可用时降级为仅派发，不阻塞发送）+ restore/discard 方法；App 经 `recoveryScope`（当前 sessionId；会话转换已由「清队列 + scope 变化重绑」覆盖）接入，Notice 经 ChatScreen→ChatInputBox→Header 渲染在队列上方。**验证**：Java Store 测试（远程 331 行套件）+ 切片测试全过、Gradle 编译、`tsc --noEmit`、bridge 测试 4/4（修复移植时 calls[0]/calls[1] 抄写错误）、`vite build`；6 个预先存在的无关失败经 stash 实证与本次无关。**核对提示**：会话中排 2 条消息 → 关闭该会话标签 → 重开同一会话 → 队列区出现「上次有 N 条未发送」恢复条 → 「恢复到队列」回填或「丢弃备份」清除；删除会话后备份同步清除 | `0fb1de3cc` + `8dff4746d` + `b03f687c9` |
| A4 | ✅ | usage 本地用量统计套件（瘦身版：核心数据层 + 基础面板，跳过分享海报/配额圆环） | `7f5994486` | Java 数据层 ~1490 行 + 前端 ~2200 行 | 中 | 5–7 人日 | **2026-12-21 已按瘦身版落地，分 5 个 commit**。① 数据层（`5b07f8b1d`）：4 类（NativeUsage/UsageCache/UsageParser/UsageScan，2027 行）+ prices.json + LICENSE + 测试套件**逐字照搬**，基准取 `71fa2fc88` 终态（含 `9a30b6fad` 大记录修复 + `71fa2fc88` 部分定价修复）；自包含仅依赖 gson/sqlite-jdbc/JDK；Windows 适配：`UsageScanTest` 的 sqlite URI 转义往返用 `Assume` 跳过（NTFS 禁 `?` 文件名），UNC 断言保留，测试 18/0。② 服务与聚合下沉（`e3c85ee59`）：`UsageStatisticsService` 单 worker 跑 scan + snapshot 切片累积 + 不可变行表原子发布（聚合/导出不阻塞扫描，同构远程 Worker 单线程）；`UsageReportAggregator` 逐行移植前端 `aggregate/csv`（report.worker 不再存在，data.test.ts 聚合断言翻为 Java 测试 3/0）；typed 4 handler（`GET_USAGE_STATISTICS` 重定义 + 新增 `CANCEL_USAGE_SCAN`/`GET_USAGE_REPORT`/`EXPORT_USAGE_CSV`）+ 下行 `usage.scan_update`/`usage.report`/`usage.export_result`；死键 `usage.statistics` 随 `ProjectConfigHandler.handleGetUsageStatistics` 死链路一并退役（`USAGE_UPDATE` 为 provider usage 推送活键，不动）。③ 面板（`f92b4ae95`）：9 组件 + logos + css 近原样搬，去 ShareSheet/share prop；CSV 导出走 `exportUsageCsv` typed 通道；远程 settings-header portal（`usage-actions` 挂载点本地不存在）改为面板内 actions 行（`usageActions bar`）；设置页新增 usage tab（barChart 图标）；前端只留展示格式化（amount/money/pct，data.test 3 例）+ timeRange 测试 11 例。④ i18n（`e3cb6f18b`）：10 locale × 83 键（远程现成翻译剔除海报专用键）+ `settings.usage.title`；覆盖检查 FAIL 为存量债务（stash 实证数字逐位一致）。⑤ 清理（`3dab5c478`）：tokentracker-dashboard 残留 + `updateUsageStatistics` 孤儿桩。**验证**：UsageScanTest 18/0、AggregatorTest 3/0、vitest 14/14、`tsc --noEmit`、Gradle 编译、`vite build` 全过。**核对提示**：设置 > 用量统计 → 首次进入自动扫描（六源进度条 + 单源重试）→ 完成出报表（KPI/趋势/热力/排名/明细）→ 切时间范围或来源筛选即时重聚合 → Details 的 Download 导出每日 CSV（含保存对话框） | `5b07f8b1d` + `e3c85ee59` + `f92b4ae95` + `e3cb6f18b` + `3dab5c478` |

## 二、可选移植项（按需另启）

| # | 状态 | 功能 | 远程提交 | 难度 | 前置 | 对比分析结论 | commit |
|---|---|---|---|---|---|---|---|---|
| B1 | ✅ | steer 排队消息注入运行 turn（务实版：本地长驻进程「预投递」语义） | `8d03f3b61` | 中 | ✅ spike + 实现均 2026-12-21 完成 | **2026-12-21 spike 完成（`docs/spikes/b1-steer/README.md`，GO）+ 按草案实现，分 3 commit**。① 后端（`6780a35c2`）：协议三件（`steer_queued_message` 上行 + `steer.result` 下行 + `steerAvailable` 能力位）；`CliSession.steerQueued` default null（不支持的通道显式降级队列派发，总则六有意差异）；`CliPersistentProcess` 增 `injectMidTurn`（活跃轮 CAS 门禁 + 复用 `writeStdinLine`）+ `control_request/response` 往返基建（读行线程截获，requestId 关联，与轮无关）+ steer uuid 折叠帧检测（宽匹配，严禁文本匹配）+ 孤儿 uuid 转移（轮异常收尾不悬挂）；Claude 结算 = fold 提前确认 / result 时 `cancel_async_message`（cancelled=true→undelivered 回队列，refused→delivered，响应缺失→保守 delivered 防双发，进程死→undelivered），结算内联在 per-tab send 链完成前（天然防下一条 send 竞态）；Codex 复用 `turn/steer`（`expectedTurnId` 栅栏）；OpenCode busy 会话 `prompt_async` 入 inbox。② 前端（`008ebef9b`）：steerBridge（requestId 匹配 + 超时 undelivered 兜底）+ MessageQueue 行内 steer 按钮（`steerAvailable && loading` 才渲染，能力位后端下发前端不判定）+ steered 出队并落 transcript user 行 + undelivered/rejected 留队 toast + validator 严格判型。③ i18n（`4a6fe31b7`）10 locale × 5 键。**结算 v1 有意简化**（spike 草案的「跟随轮 handler」不做）：cancel refused（CLI 已把注入取出为下一轮）时跟随轮输出会被轮外丢弃 + WARN，消息状态仍按 delivered 正确——实测校准时观察该情形频率再决定是否立项。**验证**：Java 定向 9/9（SteerChannelSymmetryTest 5 + ParseCancelledTest 4，修复 Gson 非布尔字符串语义断言）、steerBridge/MessageQueue vitest 6/6、`tsc --noEmit`、Gradle compileJava、`vite build` 全过；locale 覆盖 FAIL 为存量债务（stash 实证 zh-TW missing=620 逐位一致）。**核对提示**：运行中（loading 状态）的队列行出现双向箭头按钮 → 点击后行消失并出现一条已注入的 user 行 + toast，当前轮的后续输出应回应注入内容；轮结束前注入来不及消费时消息可能按下一轮执行（输出归属 v1 已知限制，见上）；空闲时按钮不出现（排队消息自动派发） | `6780a35c2` + `008ebef9b` + `4a6fe31b7` |
| B2 | ✅ | 历史 prompt 跨分页搜索导航（本地务实版：跨分页提问目录） | `bc6d630b6`（终态并入修复 `919369b78`） | 中高 | — | **2026-12-21 已按本地架构务实版落地，分 3 commit**。① 后端（`5ef8bf039`）：协议三件（`load_turn_directory`/`load_history_turn` 上行 + `history.directory.result` 下行 + 2 组 payload SSOT 枚举，生成器注册 `historyDirectoryRequest/Result`）；`HistoryTurnDirectoryService` provider 均一路由（复用分页 handler 同源全量读取入口：Claude=Node bridge 重读、Codex/Native CLI=Java 直读；白名单/isCurrentSession/errorMessage 与 `LoadCodexHistoryPageActionHandler` 同源复用），索引=全部 human user 轮提取（`HistoryPrompt`：uuid 优先/`turn-<n>` 回退，轮编号与切片器同源），seek=`SessionHistoryPageSlicer.slice(turn+1, pageSize=1)` 单轮切片（天然含该轮全部工具往返），产出经 parseServerMessage + MessageJsonConverter 转成 updateMessages 同形 JSON；`HistoryDirectoryResultDispatcher` 承诺所有失败路径必答 error（远程 919369b78 同因修复：静默丢弃会让前端干等超时），requestId 形约束 `[a-zA-Z0-9_-]{1,100}`，会话切换后迟到读丢弃（前端超时兜底）。② 前端（`517fc673f`）：`useHistoryDirectory`（requestId pending-map + 30s 超时 + sessionId 过滤 + 会话/provider 切换重置 + 失败重试；与 MessageList 同订 `history.codex.page.info` 只取游标字段，earlier 按 `turn < fromTurn` 随向前翻页自动收缩，能力位纯后端数据推导前端不判定）+ `TurnDirectory`（trigger 胶囊 + 搜索面板，索引中/失败也露出以免无法重试，>300 行手工虚拟化 ROW_HEIGHT=56 + spacer）+ `HistoryTurn`（MessageItem 全量管线复用、工具回执查找限定本轮、key 用 10 万偏移隔离防主列表 fallback key 冲突）+ ChatScreen 接线（`returnToLatest` 清预览+恢复跟随+滚底；与 ConversationSearch 同锚位互斥渲染）+ MessageList 新增 `historyTurn` prop（渲染在折叠指示条之后）。**务实版有意简化**（远程 B2 的目录条承载了大量已裁定不移植的 a9a98c91c 范畴，本地已有等价覆盖）：只收「未加载的更早提问」，裁掉 active-turn 计数/本地已加载轮滚动定位/键盘行导航（本地轮导航走 MessageAnchorRail + ConversationSearch）；响应改单事件直发（本地 `updateMessages` 单次全量是既有先例，索引纯文本远小于 transcript，不搬远程分片回调通道——本地架构禁止裸 window 回调）。③ i18n（`a559b769a`）10 locale × 6 键（`chat.directory.title/search/loading/failed/empty/return`）。**验证**：Java 定向 14/14（HistoryPromptTest 3 + HistoryTurnDirectoryServiceTest 6 + 契约测试 5，修复 2 处源串断言与换行格式不符）、useHistoryDirectory vitest 7/7、`tsc --noEmit`、Gradle compileJava、`vite build` 全过；locale 覆盖 FAIL 为存量债务（stash 实证 zh-TW missing=620 等数字逐位一致）。**核对提示**：打开 >30 轮的翻页历史会话 → 右上出现「提问目录 N」胶囊 → 打开面板输入关键词过滤 → 点击命中条目 → 列表上方出现该轮完整预览（含工具往返），主列表与「加载更早」游标不动 → 点「第 N 轮 · 返回最新消息」清预览并回底部；向前翻页后 earlier 自动收缩；全量加载 provider（omp/dsh/minimax/gemini）无游标不出目录（设计使然） | `5ef8bf039` + `517fc673f` + `a559b769a` |
| B3 | ✅ | edit-group 同文件编辑合并为一行 | `bd10e4791` | 中 | — | **2026-12-18 对比分析：本地无此功能，已按本地组件重建**。本地 `EditToolGroupBlock`（409 行自研）与远程组件不同源（远程基座依赖本地不存在的 `EditDiffView`/`showMultiEditDiff`/折叠偏好工具），故不照搬 diff 而按本地结构实现 `buildEditRows` 分组模型（按文件路径保序聚合，additions/deletions 合计、状态聚合）。合并行展示「{{count}} 次编辑」+ 合计统计；diff 按钮走本地已有 `SHOW_EDITABLE_DIFF` typed action（多操作数组）替代远程的 `show_multi_edit_diff` 字符串协议，**零 Java/ai-bridge 改动**；单编辑行保留原 `SHOW_DIFF` 路径。header 计数改行数与列表一致；10 locale 补 `tools.editGroupEditCount`；3 个组件测试（合并/统计/批量 diff/refresh 去重）。**验证**：vitest 3/3、`tsc --noEmit`、`vite build` 通过。**核对提示**：一个 turn 内对同一文件多次 Edit → 列表合并为一行显示编辑次数与合计 +/- → 点 diff 按钮打开 IDEA 可交互批量 diff | `49a62fced` |
| B4 | ✅（本地等价自建，已升级为经典分页） | Codex 历史列表预取 | `75b49ce73` | 低 | — | **2026-12-18 演进**：① 分页底座本地自建（`feat(history): page the session list for every provider` `6461b8b94`）：`LOAD_HISTORY_PAGE` typed action → Java `buildPagePayload` 缓存切片 → `HISTORY_PAGE_INFO` 下发；② 经用户评审 `docs/history-pagination-mockup.html` 原型后升级为**经典分页控件**（`feat(history): add a classic pager to the paged session list` `22247b781`）：每页 20 条（可选 10/20/50）+ 底部页码栏（‹ › + 紧凑页码组带省略 + 跳页输入框）+ 总页数/总条数展示，**移除滚动到底自动加载**；页响应整体替换列表，`offset===0`（进入视图/切 provider/turn 结束刷新）时页码归位 1；`sessionCount` 为分页游标，`total` 保持「消息总数」旧语义不被覆盖；`utils/pagination.ts` 纯函数（页码序列/钳制）。**验证**：Java 切片测试 6 例、前端 pagination+merge 测试 9 例、`tsc --noEmit`、Gradle 编译、`vite build` 全过。**核对提示**：历史 > 20 条时底部出现页码栏，可点页码/‹ ›/输页码回车跳转；搜索时若不在第 1 页会自动回到第 1 页再过滤 | `6461b8b94` + `22247b781` |

## 三、不移植项（防止后续误重做，留档）

| 功能 | 远程提交 | 不移植理由 |
|---|---|---|
| CLI 更新提醒 + Homebrew 一键升级 | `8e789f960` | 本地已有等价机制（`CliEnvironmentChecker` + `UPDATE_CLI_TOOL` typed handler + 设置页更新按钮）；Homebrew 为 macOS 专属，Windows 无用 |
| CLI 更新阶段/耗时展示 | `4015b3693` | 硬依赖上一项；交互范式可后续并入本地 `CLI_INSTALL_RESULT` 增强 |
| IDEA 2023.3/2024.2 兼容修复 | `a0fd22d19` | 修复的 4 个 API 病灶（getDevToolsClient 捏合缩放/markdown 预览注解/IDE 背景图/marketplace）本地全部不存在。**留档：未来引入任一上游特性时须连带取用此修复的反射写法（本地 verifier 开 INTERNAL_API_USAGES）** |
| inline 工具活动 + turn 导航 | `a9a98c91c` | 1.2 万行接近前端重写，风险收益比不成立 |
| notifications 系列（toast 来源 tab + 点击聚焦） | `2ad2c53de`/`752d97b33`/`ca1f4e61a` | 本地已有等价实现（`notifications` 包 + `SystemNotificationService` + `NotificationSource`） |
| Codex 订阅配额后端 | `22e146e71`/`777daffed` | 本地已有 typed handler（`GetCodexSubscriptionQuotaActionHandler`），仅 UI 展示层差异 |
| usage 配额圆环（ContextBar 改造） | `76ca96532` | 本地 `PlanUsageIndicator`/`planUsagePace` 簇已深度分叉（205/365 行 vs 远程基座 124/约100 行），强行移植高冲突低价值 |
| usage 分享海报 + 时间范围切换 | `01380fc29`/`f50215c20` | 属 A4 可选追加，先跳过，A4 落地后按需追加 |
| 历史按日期分组 | `690c2c6fd` | 2417 行 + 重叠 30/35，高成本低收益 |
| 会话标题按需重生成 | `388b58f05` | 1095 行 + 重叠 32/35，暂缓，需要时再评估 |

## 四、共性适配规范（每项必查）

1. 上行：实现 `FrontendActionHandler<T>`，在 `ChatWindowDelegate.initializeHandlers()` 注册；禁止字符串派发
2. 下行：`DownstreamEvent` 枚举 + `HandlerContext.dispatchEvent`；禁止 `callJavaScript("window.xxx")` / 裸 window 回调
3. 协议 SSOT：改 Java 枚举后跑 `webview/scripts/generate-protocol-types.mjs`；前端只从 `generated/protocol.ts` 导入（`check-event-literals.mjs` CI 守门）
4. 业务下沉：远程放前端 Worker 的计算/聚合一律下沉后端；前端只留纯展示格式化
5. provider 字面量：改 `ProviderType.X.value()` / `CliConstants.MSG_*` / `CommonConstants`
6. i18n：10 个 locale 同步补键，跑 `check-locale-coverage.mjs`
7. 提交：Conventional Commits 全英文，每项独立 commit（可单独 revert）；提交前编译验证（failOnWarning）
8. 测试：只跑与改动相关的测试
