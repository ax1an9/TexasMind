# 设计文档：局内零 AI 剧透与复盘页 AI 决策依据升级

> **状态**: `Implemented`  
> **日期**: 2026-12-29  
> **关联 ADR**: [ADR-006](../../adr/ADR-006-lightweight-auth-and-hand-replay.md)、[ADR-007](../../adr/ADR-007-unified-decision-telemetry-and-pure-ai-agents.md)

---

## 目录与锚点索引（Anchors）

| 锚点 | 章节 | 关注重点 |
|---|---|---|
| [`#1-background`](#1-background) | 1. 背景与现状锚定 | 局内结算区会泄露 AI 思路；复盘页已落盘大量决策因子但前端未展示 |
| [`#2-scope`](#2-scope) | 2. 定稿范围与非目标 | 局内彻底关闭 + 复盘页看清 AI 决策依据；明确不做跨局统计看板与在线 Arena |
| [`#3-backend`](#3-backend) | 3. 后端变更（服务端防剧透） | `GameRoom` 不再通过 `GAME_RESULT` 下发 `aiDecisions`，仅落盘给复盘接口 |
| [`#4-frontend`](#4-frontend) | 4. 前端变更（局内清理 + 复盘升级） | `Game.jsx` 清理、`DecisionTraceCard.jsx` 完整决策因子展示、`Replay.jsx` 本手 AI 决策列表与盲测联动 |
| [`#5-i18n`](#5-i18n) | 5. 三语国际化文案 | `zh-CN` / `zh-TW` / `en` 补齐意图、因子、Fallback 与复盘交互文案 |
| [`#6-verification`](#6-verification) | 6. 测试与验收计划 | 服务端单测验证 `GAME_RESULT` 零 AI 遥测下发 + 回放保留完整遥测 + `make check` |

---

<a id="1-background"></a>
## 1. 背景与现状锚定

1. **局内结算区当前会直接暴露 AI 决策依据**
   - 服务端 `GameRoom.java`（`L83, L706-L709, L1013`）每手结算时会通过 `GameResultMessage.aiDecisions` 向全房广播本手所有 AI 的推理过程；
   - 前端 `Game.jsx`（`L537-L548`）在 `isSettled` 时会自动把 `gameResult.aiDecisions` 渲染在右下角，打断沉浸打牌并提前暴露同桌 AI 的打法思路。
2. **回放已保存完整 v2 遥测，但 `DecisionTraceCard.jsx` 漏掉了关键决策依据**
   - `ReplayRecorder`（`poker-server/.../replay/ReplayRecorder.java`）已在每手 `hand-NNN.json` 的 `ActionRecord` 中完整保存 `agentType`、`executionPath`、`confidence`、`latencyMs`、`summary`、`reasoning`、`metrics`、`candidates` 以及丰富的 `details`（如下表）：
     - `MonteCarloAgent`：`intent`（`VALUE` / `SEMI_BLUFF` / `BLUFF` / `POT_CONTROL`）、`position`、`boardTexture`、`activeOpponents`、`drawType`、`hasBlocker`、`preflopTier`
     - `MccfrAgent`：`intent`、`boardTexture`、`handBucket`、`blueprintHit`、`infosetVisits`
     - `IsMctsAgent`：`determinizations`、`maxDepth`、`ucbC`
     - `SimpleHoldemAgent`：`handRank`
     - `GrpcAgentBridge` (`react`)：`executionPath`、`fallback`、`confidence`、以及完整 `reasoning`
   - 但当前 `DecisionTraceCard.jsx`（`L1-L85`）**完全没有渲染 `details` 和 `confidence`**，且 `summary || reasoning` 在两者同时存在时会丢弃长文本 `reasoning`，也未标注 gRPC Fallback 状态。
3. **复盘页（`Replay.jsx`）查看 AI 决策不够直观，且盲测视角存在剧透**
   - 当前只能在时间线上手动一步步点到 AI 动作才能看到单张卡片，既没有标出哪些步骤是 AI 决策，也没有「本手全部 AI 决策依据」的一览与快捷跳转；
   - 切到「盲测视角（Self View）」时，对手底牌虽已隐藏，但仍会直接渲染对手 AI 的 `DecisionTraceCard`（胜率/意图/牌力直接剧透暗牌）。

---

<a id="2-scope"></a>
## 2. 定稿范围与非目标

### 定稿范围
1. **局内零 AI 决策暴露（前后端双重保障）**：
   - 后端不再通过房间 WebSocket 广播 `GAME_RESULT.aiDecisions`；
   - 前端移除 `Game.jsx` 结算区的 AI 决策渲染及无用样式。
2. **复盘页 AI 决策依据完整呈现（仅限当前正在复盘的这一手牌）**：
   - 升级 `DecisionTraceCard.jsx`：展示策略意图徽标、局面/算法因子标签、置信度、Fallback 警示、候选动作分布、以及摘要 + 可展开的完整推理原文；
   - 升级 `Replay.jsx`：
     - 时间线标出 AI 决策步骤；
     - 新增「本手 AI 决策依据」折叠/展开面板（列出本手所有 AI 动作摘要与意图，点击某条直接跳到该动作步并高亮牌桌状态）；
     - 盲测视角（Self View）联动：默认隐藏对手 AI 决策依据，并保留「显示/隐藏 AI 决策依据」开关（上帝视角默认开启，盲测视角默认关闭防剧透）。

### 明确非目标（Out of Scope）
- **不做**跨对局 AI 历史战绩统计、AI 胜率排行榜或跨局对比页面；
- **不记录**玩家与哪些 AI 交手过的历史聚合档案；
- **不做** Web 端在线 Arena 批量跑批评测页面；
- **不修改** `poker-core`、`poker-ai` 算法逻辑、`.proto` 契约或 `ReplayController` 既有参与者隔离权限。

---

<a id="3-backend"></a>
## 3. 后端变更（服务端防剧透）

变更范围极小、零协议破坏：

1. **`GameRoom.java`** (`poker-server/.../room/GameRoom.java`)：
   - 移除 `aiDecisionsThisHand` 字段及其在 `startNewHand` / `applyPlayerAction` / `broadcastGameResult` 中的收集与下发逻辑；
   - `broadcastGameResult()` 发出的 `GameResultMessage` 不再携带 `aiDecisions`（保持为 `null`/空），确保局内 WebSocket 流量（含浏览器 DevTools）绝不泄露任何 AI 推理数据；
   - `replayRecorder.onActionTaken(sessionId, handNumber, action, currentGameState.getPhase(), aiDecision)` 保持原样，继续将完整的 v2 遥测写入 `hand-NNN.json`，供复盘页读取。
2. **`GameResultMessage.java`** (`poker-common/.../protocol/GameResultMessage.java`)：
   - 保留 `AiDecisionView` / `MetricsView` / `CandidateView` 嵌套类型与字段定义不动（`ActionRecord`、`HandAnalysisResult`、`DecisionTelemetryMapper` 继续复用，确保完全向后兼容）。

```mermaid
flowchart LR
  AI["AI 决策\n(AgentDecision v2)"] --> Room["GameRoom (Actor)"]
  Room -- "GAME_RESULT (不含 aiDecisions)" --> WS["局内牌桌 Game.jsx\n零 AI 剧透"]
  Room -- "onActionTaken / onHandCompleted" --> Rec["ReplayRecorder\nhand-NNN.json"]
  Rec --> API["GET /api/replays/.../hands/{n}\n(仅本人参与可查)"]
  API --> Replay["Replay.jsx + DecisionTraceCard\n复盘查看完整 AI 决策依据"]
```

---

<a id="4-frontend"></a>
## 4. 前端变更（局内清理 + 复盘升级）

### 4.1 局内清理（`Game.jsx` & `Game.module.css`）
- `Game.jsx`：
  - 移除 `DecisionTraceCard` 导入；
  - 右下角策略区（`advisorZone`）不再区分 `isSettled && gameResult?.aiDecisions?.length > 0`，始终仅展示玩家自己的 `HintPanel`（结算阶段 `canRequest` 为 `false`）。
- `Game.module.css`：清理不再使用的 `.aiReview*` 样式类。

### 4.2 升级 `DecisionTraceCard.jsx` & `DecisionTraceCard.module.css`
保持组件向后兼容（同时服务于复盘中 AI 动作步与 AI Coach 建议步）：
1. **头部标识增强**：
   - 原有：座位、街次与动作、算法标签 + 耗时（ms）；
   - 新增：**策略意图徽标**（从 `decision.details?.intent` 提取：`VALUE` 翡翠绿、`SEMI_BLUFF` 琥珀金、`BLUFF` 绯红、`POT_CONTROL` 雾蓝）；
   - 新增：**Fallback 标记**（当 `executionPath === 'fallback'` 或 `details?.fallback === true` 时显示醒目提示徽标）。
2. **核心指标行（`metrics` + `confidence`）**：
   - 原有：`Equity`、`Pot Odds`、`EV (BB)`、`Simulations`；
   - 新增：若 `confidence > 0`（如 ReAct LLM），展示 `Confidence XX%`。
3. **决策因子标签行（来自 `details`）**：
   - 自动提炼并按友好文案展示已存在的非空因子：
     - 局面因子：`position`、`boardTexture`、`drawType`、`hasBlocker`、`preflopTier`、`handRank`、`activeOpponents`；
     - 算法因子：`determinizations` / `maxDepth`（IS-MCTS）、`blueprintHit` / `infosetVisits`（MCCFR）、`executionPath`（ReAct）。
4. **候选动作分布条（`candidates`）**：
   - 保持现有概率条与 EV 展示，高亮实际选中的动作。
5. **摘要与完整推理正文**：
   - 始终展示 `summary || reasoning`；
   - 当 `reasoning` 与 `summary` 同时存在且内容不同（例如 LLM ReAct 的长推理链）时，提供「展开完整推理 / 收起」按钮查看原始 `reasoning`。

### 4.3 升级 `Replay.jsx` & `Replay.module.css`
1. **AI 决策依据开关 & 盲测视角联动**：
   - 引入状态 `showAiReasoning`：默认随视角联动（上帝视角 `godMode=true` 时默认开启；切到盲测视角 `godMode=false` 时自动关闭，避免透视对手暗牌），同时在顶栏提供显式按钮允许用户按需手动开启/关闭；
   - 当 `showAiReasoning === false` 且当前步是 AI 动作时，不渲染 `DecisionTraceCard`，仅显示一句轻提示（“当前已隐藏 AI 决策依据，可在顶栏开启”）。
2. **时间线 AI 步标识与单步查看**：
   - 封装辅助判断 `hasAiTelemetry(action)`（检查 `agentType || executionPath || reasoning || summary || metrics || candidates?.length`）；
   - 时间线上对包含 AI 决策依据的步骤加上小标记（如 `AI` 徽点），方便一眼识别；
   - 选中某 AI 步时，在下方渲染升级后的 `DecisionTraceCard`。
3. **本手 AI 决策依据一览面板（手牌内快捷导航）**：
   - 当本手存在至少 1 条 AI 决策且 `showAiReasoning === true` 时，在时间线下方提供可折叠的「本手 AI 决策依据（N 条）」列表（默认在尚未选中具体 AI 步时方便总览，或在任意步一键展开）；
   - 每项展示：`#步数`、`街次`、`座位`、`动作`、`算法标签`、`意图徽标`、`一句话摘要`，点击即跳转到对应 `stepIndex` 并同步牌桌公共牌与手牌状态。

---

<a id="5-i18n"></a>
## 5. 三语国际化文案

在 `poker-web/src/locales/{zh-CN,zh-TW,en}/common.json` 补齐新文案（不新增无谓命名空间）：
- 开关与提示：`replayShowAiReasoning`、`replayHideAiReasoning`、`replayAiHiddenNotice`、`replayHandAiListTitle`、`replayJumpToStep`、`replayExpandReasoning`、`replayCollapseReasoning`
- 意图标签：`intent_VALUE`、`intent_SEMI_BLUFF`、`intent_BLUFF`、`intent_POT_CONTROL`
- 因子与指标标签：`metricConfidence`、`badgeFallback`、`detailPosition`、`detailBoardTexture`、`detailDraw`、`detailBlocker`、`detailPreflopTier`、`detailHandRank`、`detailOpponents`、`detailDeterminizations`、`detailMaxDepth`、`detailBlueprint`、`detailVisits`

---

<a id="6-verification"></a>
## 6. 测试与验收计划

1. **后端单元测试（`make test-java`）**：
   - 在 `GameRoomTest` 中新增/补强断言：AI 参与并结算一手牌后，广播的 `GameResultMessage.getAiDecisions()` 为空/null（局内零泄露），而 `ReplayStore` 落盘的 `HandRecord.actions` 仍完整保留 AI 的 `agentType`、`metrics`、`candidates`、`details`、`summary`/`reasoning`。
2. **前端静态检查与构建（`make test-web`）**：
   - `npm run lint && npm run build` 零告警零错误。
3. **全量 CI 验证（`make check`）**：
   - `check-boundaries` + `test-java` + `test-python` + `test-web` 全部通过。
