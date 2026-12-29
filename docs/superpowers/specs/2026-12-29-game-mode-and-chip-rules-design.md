# 需求二设计文档：解耦游戏模式架构（锦标赛淘汰制）与底层扑克引擎公平性

> **状态**: `Approved / Ready for Implementation (定稿)`  
> **日期**: 2026-12-29  
> **关联 ADR**: [ADR-004](../../adr/ADR-004-core-rules-invariants.md)、[ADR-006](../../adr/ADR-006-lightweight-auth-and-hand-replay.md)、[ADR-010](../../adr/ADR-010-per-room-virtual-thread-actor.md)  
> **开发分支**: `feat/chip-rules-tournament`（与需求一 `feat/disconnect-reconnection` 并行开发）

---

## 目录与锚点索引（Anchors）

| 锚点 | 章节 | 关注重点 |
|---|---|---|
| [`#1-background`](#1-background) | 1. 背景与现状锚定 | 1 人输光全桌结束的反直觉问题、模式耦合风险、底层引擎规则细节缺口 |
| [`#2-scope-and-architecture`](#2-scope-and-architecture) | 2. 定稿范围与解耦架构 | Phase A（底层引擎）+ Phase B（`RoomModePolicy` 策略解耦、无补码、不涨盲） |
| [`#3-core-rules`](#3-core-rules) | 3. Phase A：`poker-core` 公平性规则补齐 | 全下不足最小加注的行动权限制、平分余数筹码顺时针分配、可选底注 `ante` |
| [`#4-room-mode-policy`](#4-room-mode-policy) | 4. Phase B：游戏模式策略解耦与账本守恒 | `RoomModePolicy`、`TournamentModePolicy`、`ClassicModePolicy`、`RoomChipLedger`、庄家位跳过坐出轮转 |
| [`#5-sequences`](#5-sequences) | 5. 关键时序图（Mermaid） | 全下不足最小加注与顺时针分池、3 人锦标赛淘汰观战到冠军排名结算 |
| [`#6-protocol-and-ui`](#6-protocol-and-ui) | 6. 协议与前端交互设计 | 建房模式选择、淘汰观战提示、最终排名与含“已离桌”账本的总战绩表 |
| [`#7-parallel-boundary`](#7-parallel-boundary) | 7. 与需求一的并行开发边界 | 统一坐出筛选、零冲突推进策略与合并验收点 |
| [`#8-verification`](#8-verification) | 8. 测试与验收计划 | `poker-core` 规则测试、`AgentArena` 回归、锦标赛与账本守恒测试 |

---

<a id="1-background"></a>
## 1. 背景与现状锚定

1. **任意 1 人输光即整桌结束（反直觉）** — `poker-server/src/main/java/com/texasholdem/server/room/GameRoom.java` (`L473-L485`)
   - 当前每手结算只要检测到任意在座玩家筹码 `<= 0`（`anyBusted == true`），立刻把整桌置为 `RoomStatus.GAME_OVER`。在 3–9 人桌中，1 个人输光就会强制打断剩下所有有筹码的玩家，无法决出最终冠军和完整排名。
2. **游戏模式写死在 `GameRoom` 中，后续扩展易耦合**
   - 结算判定、淘汰处理、开局座位筛选、终局名次计算全部内联在 `GameRoom.java` 中。未来如果要新增现金桌（带钱包/补码）或定时涨盲锦标赛，直接堆 `if/else` 会严重污染 `GameRoom`。
3. **总战绩账本不保留中途离桌记录** — `GameRoom.java` (`L162`, `L532-L545`)
   - 玩家中途离开或断线超时移出后，`playerChips.remove(userId)` 直接删除其记录，导致最终 `SessionSummaryMessage` 的总盈亏之和不为 `0`。
4. **底层引擎公平性细节（[ADR-004](../../adr/ADR-004-core-rules-invariants.md) 延后项）** — `poker-core/.../GameEngine.java` (`L165-L185`, `L301-L310`)
   - 当筹码很少的玩家全下（All-In），增加额不到最小加注幅度时，目前仍会重开已表态玩家的加注权；
   - 平分底池多出 1–2 个分不匀的余数筹码时，目前按列表下标分配，未从庄家左手边第一个赢家顺时针分配。

---

<a id="2-scope-and-architecture"></a>
## 2. 定稿范围与解耦架构

### 2.1 定稿原则

- **解耦优先**：把「游戏模式规则」抽象为独立的策略接口 `RoomModePolicy`，`GameRoom` 只负责 Actor 调度与流程编排，具体模式规则通过策略实现注入，未来新增任何模式互不耦合。
- **不做补码、不加涨盲**：在没有跨房间个人钱包的前提下，本次聚焦最自然的**锦标赛淘汰制（`TOURNAMENT`，默认）**，同时保留**经典单局制（`CLASSIC`，可选）**以兼容既有行为；全程保持建房时设定的固定大小盲注，简单直接。
- **架构模块分层**：
  - **Phase A（`poker-core` + `poker-ai`）**：纯领域引擎公平性补齐，零框架依赖，与需求一 **0 文件冲突**。
  - **Phase B（`poker-common` + `poker-server` + `poker-web`）**：`RoomModePolicy` 策略体系、`RoomChipLedger` 全局守恒账本、淘汰观战与冠军排名展示。

### 2.2 模式解耦类图（Mermaid）

```mermaid
classDiagram
    class GameRoom {
        -RoomModePolicy modePolicy
        -RoomChipLedger chipLedger
        -String lastDealerSeatId
        +startNewHand(requestedBy)
        -handleSettled()
        -selectActiveSeatsForNextHand()
    }

    class RoomModePolicy {
        <<interface>>
        +String getModeId()
        +boolean isSeatEligibleForHand(seatId, chips, connected)
        +SettlementDecision evaluateAfterHand(ledger, connections)
        +List~PlayerRanking~ buildSessionSummary(ledger)
    }

    class TournamentModePolicy {
        +String getModeId() "TOURNAMENT"
        +evaluateAfterHand() "筹码<=0即淘汰留房观战，剩余有筹码<2才GAME_OVER"
        +buildSessionSummary() "按冠军+淘汰逆序排名，保留已离桌账本"
    }

    class ClassicModePolicy {
        +String getModeId() "CLASSIC"
        +evaluateAfterHand() "任意在座玩家筹码<=0即GAME_OVER"
        +buildSessionSummary() "按筹码与净盈亏汇总，保留已离桌账本"
    }

    class RoomChipLedger {
        -Map~String, SeatLedgerEntry~ entries
        -List~String~ eliminationOrder
        +registerSeat(seatId, startingChips)
        +syncAfterHand(settledState)
        +recordDeparture(seatId)
        +getChips(seatId)
        +verifyGlobalZeroSum()
    }

    GameRoom --> RoomModePolicy : 策略委托
    GameRoom --> RoomChipLedger : 账本核算
    RoomModePolicy <|.. TournamentModePolicy
    RoomModePolicy <|.. ClassicModePolicy
```

---

<a id="3-core-rules"></a>
## 3. Phase A：`poker-core` 公平性规则补齐

严格保持 `poker-core` 零框架依赖与不可变状态快照。

### 3.1 全下（All-In）增加额不够最小加注时的行动权规则

- **大白话规则**：举例大盲 20，A 下注 20 后，B 只剩 30 并全下（比 A 只多了 10，不到 20）。此时轮回给已经表态过的 A，A 只能「跟注补齐 10」或「弃牌」，不能再把注抬高；但如果 B 后面还有另一个筹码少的 C 全下到 40（两人累计比 20 多了 20，达到最小加注门槛），A 的加注权就重新开放。还没表态过的玩家始终可以正常加注。
- **引擎实现**：
  - `GameState` (`poker-core/.../GameState.java`) 新增不可变字段 `int lastFullRaiseBet`（每街初始化为本街初始 `currentBet`，每发生一次完整加注更新为新的 `currentBet`）。保留既有构造函数重载（默认 `lastFullRaiseBet = currentBet`）保持 100% 向后兼容。
  - `PlayerState` (`poker-core/.../PlayerState.java`) 新增不可变字段 `boolean canReopenRaise`（新街初始化为 `true`）。
  - 在 `GameEngine.applyAction()` 处理 `AllInAction` 后若 `newContribution > currentBet`：
    - 计算相对最近一次完整加注的累计增量：`cumulativeDelta = newContribution - lastFullRaiseBet`。
    - 若 `cumulativeDelta >= minRaiseIncrement`（**完整加注成立**）：更新 `currentBet = newContribution`、`minRaiseIncrement = Math.max(minRaiseIncrement, cumulativeDelta)`、`lastFullRaiseBet = newContribution`，并对所有其他未弃牌/未全下玩家重置 `actedThisRound = false` 且 `canReopenRaise = true`。
    - 若 `cumulativeDelta < minRaiseIncrement`（**不完整全下**）：更新 `currentBet = newContribution`，不更新 `minRaiseIncrement` 和 `lastFullRaiseBet`；对其他活跃玩家：
      - 若 `actedThisRound == true`（本轮已表态）：置 `actedThisRound = false`（需表态是否跟注补差），同时置 `canReopenRaise = false`（锁定不能加注）；
      - 若 `actedThisRound == false`（尚未表态）：保持 `canReopenRaise = true`。
  - 当轮到 `!actor.canReopenRaise()` 的玩家时：`RaiseAction` 抛出 `IllegalArgumentException("Action is capped due to incomplete all-in raise")`；若其执行 `AllInAction` 且筹码大于跟注差额（企图借全下加注），同样拒绝（筹码 `<=` 跟注差额的全下视为跟注全下，合法放行）。
  - **同步适配 `poker-ai`**：更新 `LegalActionGenerator.java`，当 `!actor.canReopenRaise()` 时不生成 `RAISE` 以及超额 `ALL_IN`，仅生成 `FOLD`、`CALL`（筹码不足跟注时生成 `ALL_IN`），保证所有内置 AI 算法与 `AgentArena` 零异常。

### 3.2 平分底池余数筹码顺时针分配

- **位置锚点**：`GameEngine.settleShowdown()` (`L301-L310`)。
- 对主池及每个边池，当多名赢家手牌一样大且 `amount % winners.size() > 0` 时，按各赢家座位相对庄家位置 `dealerPosition` 的顺时针距离排序：
  $$\text{distance}(seatIndex) = (seatIndex - dealerPosition - 1 + N) \bmod N$$
  将余数个 `1` 筹码依次分配给距离最小（即庄家左手边顺时针最靠前）的赢家。严格保持筹码守恒。

### 3.3 `GameConfig` 预留可选底注 `ante`

- `GameConfig` 新增 5 参构造 `GameConfig(smallBlind, bigBlind, maxPlayers, startingChips, ante)`（原 4 参构造默认 `ante = 0`）。
- `startNewHand()` 发牌后、下大小盲注前，若 `ante > 0`，每位参战座位先投入 `Math.min(ante, chips)` 计入 `totalContribution`（不计入翻前 `roundContribution`，不抵扣大盲注）。

---

<a id="4-room-mode-policy"></a>
## 4. Phase B：游戏模式策略解耦与账本守恒

### 4.1 `RoomModePolicy` 策略接口与两个内置实现

- **`RoomMode` 枚举（`poker-common`）**：`TOURNAMENT`（默认）、`CLASSIC`。
- **`TournamentModePolicy`（锦标赛淘汰制，默认）**：
  1. 每人入座获得 1 份 `startingChips`，固定大小盲注，无补码。
  2. 手牌结算后，任意座位 `chips <= 0` → 在 `RoomChipLedger` 标记为 `ELIMINATED`（记录淘汰顺序，同时移出 `readyPlayers`）；该玩家留在房间内进入观战状态（收到的 `GameStateMessage` 所有底牌隐藏）。
  3. 统计所有 `chips > 0` 的在座玩家（含在座待重连者）：
     - 若有筹码在座玩家 `>= 2` → 房间回到 `WAITING`，其余有筹码且在线的玩家可直接开始下一手；
     - 若有筹码在座玩家 `< 2` → 唯一剩筹码者获得 **第 1 名（冠军）**，房间转入 `RoomStatus.GAME_OVER`，广播 `SessionSummaryMessage`（含完整排名 `1st / 2nd / 3rd...`）。
  4. 房主在 `GAME_OVER` 后点击“开始新一局”时，重置账本与淘汰记录，全员恢复 `startingChips` 重新开赛。
- **`ClassicModePolicy`（经典模式，向后兼容）**：
  - 保留原有“任意在座玩家 `chips <= 0` 即 `GAME_OVER`”语义，方便既有测试与对比模式。

### 4.2 `RoomChipLedger` 全局零和账本（保留中途离桌记录）

在 `poker-server/.../room/RoomChipLedger.java` 封装：
- 每个参与过本场对局的座位维护 `SeatLedgerEntry`：`seatId`、`startingChips`、`currentChips`、`eliminated`、`eliminationOrder`、`departed`（是否中途离开或断线超 120s 移出）。
- **中途离桌处理**：当玩家主动 `/room/leave` 或 120s 断线到期被移出房间时，调用 `ledger.recordDeparture(userId)`，锁定其离桌瞬间的 `currentChips` 并置 `departed = true`，**不从本场账本删除**。
- **全局守恒校验**：本场任意两手间隙与终局结算时，恒满足：
  $$\sum_{\text{entries (含已离桌)}} (\text{finalChips}_i - \text{startingChips}_i) = 0$$
- **排名规则（锦标赛）**：未淘汰且未离桌的冠军排第 1；其次按淘汰逆序（越晚被淘汰名次越靠前，同手被淘汰则按本手开始前筹码多者靠前）；中途带筹码离桌者在战绩表中标注 `departed = true`（“已离桌”），并清晰列出其净盈亏。

### 4.3 庄家位（Dealer Button）跳过坐出/淘汰座位轮转

- `GameRoom` 用 `String lastDealerSeatId` 记录上一手庄家座位 ID（取代容易错位的纯下标）。
- 开始新手牌时：
  1. 按房间物理座次顺序提取所有符合条件的参战座位 `activeSeats`（`connected && chips > 0`）。
  2. 若 `activeSeats.size() < 2`，不允许开局（等待其他玩家上线或按模式规则判定）。
  3. 从 `lastDealerSeatId` 在房间物理座次中的下一位起顺时针查找第一个属于 `activeSeats` 的座位作为本手新庄家，将其在 `activeSeats` 中的索引传给 `GameEngine.startNewHand(...)`，并更新 `lastDealerSeatId`。
  4. 效果：断线坐出与淘汰出局的座位被自然跳过，无死盲注，不污染 `poker-core`。

---

<a id="5-sequences"></a>
## 5. 关键时序图（Mermaid）

### 5.1 时序图 1：全下不足最小加注的行动权限制与余数筹码顺时针分配（`poker-core`）

```mermaid
sequenceDiagram
    autonumber
    participant A as 玩家 A (BTN, 已表态)
    participant B as 玩家 B (SB, 筹码仅 30)
    participant C as 玩家 C (BB, 未表态)
    participant Engine as GameEngine (poker-core)

    Note over Engine: FLOP: minRaiseIncrement=20, currentBet=0, lastFullRaiseBet=0

    A->>Engine: BetAction(20)
    Engine->>Engine: currentBet=20, lastFullRaiseBet=20, minRaiseIncrement=20
    Note over Engine: A.acted=true; B/C.canReopenRaise=true

    B->>Engine: AllInAction (全下 30, 累计增量 30-20=10 < 20)
    Engine->>Engine: 判定为不完整全下 -> currentBet=30, lastFullRaiseBet 保持 20
    Engine->>Engine: C 未表态保持 canReopenRaise=true; A 已表态置 acted=false 且 canReopenRaise=false

    C->>Engine: CallAction (跟注至 30)
    Engine->>Engine: C.acted=true, 轮到 A

    Note over A,Engine: A 被锁定 (canReopenRaise=false)，只能跟注或弃牌
    alt A 尝试 RaiseAction(50)
        A->>Engine: RaiseAction(50)
        Engine-->>A: IllegalArgumentException (capped by incomplete all-in)
    else A 选择 CallAction (补齐 10 至 30)
        A->>Engine: CallAction
        Engine->>Engine: 下注轮结束 -> 自动发牌至摊牌
    end

    Note over Engine: 摊牌：A(BTN) 与 C(BB) 平分 91 筹码底池 (每人 45, 余数 1)
    Engine->>Engine: 从庄家左手边顺时针排序赢家: SB -> BB(C) -> BTN(A)
    Engine->>Engine: C 获得 45+1=46, A 获得 45（总筹码严格守恒）
```

### 5.2 时序图 2：3 人锦标赛淘汰观战 → 决出冠军 → 含中途离桌账本的最终结算

```mermaid
sequenceDiagram
    autonumber
    participant A as 玩家 A (房主, 200)
    participant B as 玩家 B (200)
    participant C as 玩家 C (200)
    participant Room as GameRoom (Actor)
    participant Policy as TournamentModePolicy
    participant Ledger as RoomChipLedger

    Note over A,Ledger: Hand #4 结算：B 全下输光 (0), A=360, C=240

    Room->>Ledger: syncAfterHand(settledState)
    Room->>Policy: evaluateAfterHand(ledger, connections)
    Policy->>Ledger: 标记 B 为 ELIMINATED (淘汰顺位 #1)
    Policy-->>Room: continueSession=true (有筹码在座玩家=2 >= 2)

    Room->>Room: status=WAITING, B 移出 readyPlayers（留在房内观战）
    Room-->>A: ROOM_STATE (mode=TOURNAMENT, A:360, B:0/已淘汰, C:240, canStart=true)
    Room-->>B: ROOM_STATE (已淘汰，本场剩余对局可观战)

    A->>Room: /app/room/start (开始 Hand #5)
    Room->>Room: 筛选参战座位 [A, C]，顺时针跳过 B 确定新庄家
    Room-->>A: GAME_STATE (Hand #5, 2 人决战)
    Room-->>C: GAME_STATE (Hand #5, 2 人决战)
    Room-->>B: GAME_STATE (观战视角，A/C 底牌全部隐藏)

    Note over A,Ledger: Hand #5 结算：C 全下输光 (0), A=600 夺冠
    Room->>Ledger: syncAfterHand(settledState)
    Room->>Policy: evaluateAfterHand(ledger, connections)
    Policy->>Ledger: 标记 C 为 ELIMINATED (淘汰顺位 #2)
    Policy-->>Room: gameOver=true (有筹码在座玩家=1 < 2)

    Room->>Policy: buildSessionSummary(ledger)
    Note over Policy: 产出名次: #1 A (+400), #2 C (-200), #3 B (-200) — 若有人中途离桌也一并保留并标 departed=true
    Room->>Room: status=GAME_OVER
    Room-->>A: SESSION_SUMMARY (总盈亏之和严格 == 0)
    Room-->>B: SESSION_SUMMARY
    Room-->>C: SESSION_SUMMARY
```

---

<a id="6-protocol-and-ui"></a>
## 6. 协议与前端交互设计

### 6.1 `poker-common` 协议扩展（完全向后兼容）

1. **新增 `RoomMode` 枚举**（`poker-common/.../RoomMode.java`）：`TOURNAMENT`、`CLASSIC`。
2. **`CreateRoomRequest`**（`poker-common/.../CreateRoomRequest.java`）：
   - 新增 `String gameMode = "TOURNAMENT"`（默认锦标赛模式；旧客户端不传时默认 `TOURNAMENT` 或兼容解析）；
   - 新增 `int ante = 0`。
3. **`RoomStateMessage`**（`poker-common/.../RoomStateMessage.java`）：
   - 顶层追加 `String gameMode`（getter/setter）；
   - `PlayerSlot` 追加 `int chips`、`boolean eliminated`（仅追加字段与 getter/setter，不改既有构造签名，避免和需求一冲突）。
4. **`SessionSummaryMessage.PlayerSummary`**（`poker-common/.../SessionSummaryMessage.java`）：
   - 追加 `int rank`（1 = 冠军，2 = 亚军...，0 = 未排名/离桌）、`boolean departed`（中途离桌标记），保留原有构造签名向后兼容。
5. **`PlayerView`**（`poker-common/.../PlayerView.java`）：
   - 追加 `boolean canReopenRaise = true`（用于前端 `ActionBar` 在不完整全下场景禁用 Raise）。

### 6.2 `poker-web` 前端交互

1. **`CreateRoomModal.jsx`**：新增「游戏模式」下拉框（锦标赛淘汰制 `TOURNAMENT` / 经典模式 `CLASSIC`），固定盲注保持简洁。
2. **`Game.jsx`**：
   - 等待室座位显示各玩家当前筹码与「已淘汰」标签；
   - 自己已被淘汰且牌局继续时，显示清晰的“你已淘汰，正在观战（底牌已隐藏）”状态栏；
   - `SessionSummary` 总战绩表按名次（🥇/🥈/🥉）排序展示，中途离桌玩家带「已离桌」徽标，清晰展示初始筹码、最终筹码、净盈亏。
3. **`ActionBar.jsx`**：当 `self.canReopenRaise === false` 时禁用加注区域并提示“前位全下不足最小加注，本轮仅可跟注或弃牌”。
4. 同步补齐 `zh-CN` / `zh-TW` / `en` 三语种 i18n 文案。

---

<a id="7-parallel-boundary"></a>
## 7. 与需求一的并行开发边界

- **Phase A（`poker-core` + `poker-ai`）**：与需求一 **0 文件重叠**，可完全独立并行开发与测试。
- **Phase B（`poker-common` + `poker-server` + `poker-web`）**：
  - 需求二新增独立文件：`RoomMode.java`、`RoomModePolicy.java`、`TournamentModePolicy.java`、`ClassicModePolicy.java`、`RoomChipLedger.java`、`GameRoomTournamentTest.java`。
  - 交汇文件严格按约定隔离：
    - `RoomStateMessage.PlayerSlot`：只追加字段与 getter/setter，不改既有构造函数；
    - `GameRoom.java`：需求二集中在 `modePolicy`、`chipLedger`、`handleSettled()`、`startNewHand()`（参战座位筛选 + `lastDealerSeatId` 轮转）、`removePlayer()` 的 `ledger.recordDeparture()`；需求一集中在 `markDisconnected` / `reconnectPlayer` / `handleCurrentPlayer`。
  - **合并后联合验收点**：玩家既断线又淘汰时，宽限期到期移出后 `RoomChipLedger` 仍保留其离桌记录，总战绩净盈亏之和保持为 `0`。

---

<a id="8-verification"></a>
## 8. 测试与验收计划

1. **`poker-core` 单元测试（`GameEngineTest`）**：
   - 单次短码全下不足最小加注：已表态玩家 `Raise` 被拒、`Call`/`Fold` 合法；未表态玩家仍可 `Raise`；
   - 连续两次短码全下累计达到 `minRaiseIncrement`：已表态玩家加注权正确重开；
   - 余数筹码：2/3/4 人平分主池与边池，余数严格按庄家左手边顺时针分配，全过程筹码守恒；
   - `ante > 0`：扣前注、短码前注全下、前注不抵扣大盲注、筹码守恒。
2. **`poker-ai` 与 `AgentArena` 回归**：
   - `PureAlgorithmsTest` + `AgentArenaTest` + `make arena ARENA_ARGS="--hands 200 --seed 42"` 零异常、每手筹码守恒。
3. **`poker-server` 单元测试（新建 `GameRoomTournamentTest`）**：
   - 3 人锦标赛 1 人输光淘汰后房间保持 `WAITING`，其余 2 人正常继续，淘汰者观战视角无底牌泄露；
   - 决出最后 1 人夺冠后转入 `GAME_OVER`，`SessionSummaryMessage` 正确给出 `#1 / #2 / #3` 排名；
   - 中途主动离开玩家保留在 `RoomChipLedger`，总战绩 `sum(netChange) == 0` 严格成立；
   - 跳过淘汰/坐出座位的庄家位顺时针轮转正确；
   - `CLASSIC` 模式保持 1 人归零即结束的既有行为。
4. **全量检查**：`make check`（`check-boundaries` + `test-java` + `test-python` + `test-web`）。
