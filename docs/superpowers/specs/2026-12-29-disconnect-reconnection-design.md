# 需求一设计文档：断网心跳感知、120s 宽限期与玩家重连恢复

> **状态**: `Approved / Ready for Implementation (Rev 3 — 定稿)`  
> **日期**: 2026-12-29  
> **关联 ADR**: [ADR-006](../../adr/ADR-006-lightweight-auth-and-hand-replay.md)、[ADR-008](../../adr/ADR-008-jdk21-spring-boot-3-and-virtual-threads.md)、[ADR-009](../../adr/ADR-009-observability-and-vt-backpressure.md)、[ADR-010](../../adr/ADR-010-per-room-virtual-thread-actor.md)  
> **开发分支**: `feat/disconnect-reconnection`（与需求二 `feat/chip-rules-tournament` 并行开发）

---

## 目录与锚点索引（Anchors）

| 锚点 | 章节 | 关注重点 |
|---|---|---|
| [`#1-background`](#1-background) | 1. 背景与现状锚定 | 无 STOMP 心跳盲区、断线即踢毁房、刷新不回桌、非法动作刷时间漏洞 |
| [`#2-requirements`](#2-requirements) | 2. 定稿需求与配置项 | 5s 双向心跳、120s 宽限期、断线/挂机统一 30s→10s、回合时间上限铁律 |
| [`#3-heartbeat-detection`](#3-heartbeat-detection) | 3. 断网感知与 STOMP 双向心跳机制 | 优雅关闭 vs 静默断网（TCP 半开）、服务端/前端/Nginx 协同 |
| [`#4-state-machine`](#4-state-machine) | 4. 核心状态机（连接 × 行动超时 × 房主移交） | 座位在线/断线坐出、断线与 AFK 统一超时、严格剩余时间铁律 |
| [`#5-reconnection-scenarios`](#5-reconnection-scenarios) | 5. 玩家重连与双标签页全场景矩阵 | 原页重连、F5 刷新、双标签页顶号 `SESSION_REPLACED`、120s 防抢登 |
| [`#6-sequences`](#6-sequences) | 6. 关键时序图（Mermaid） | 心跳静默断网+30s→10s+严格剩余时间重连、双标签页顶号、断线坐出与房主移交、120s 超期清理 |
| [`#7-detailed-design`](#7-detailed-design) | 7. 分层详细设计与代码锚点 | `WebSocketConfig`、`AuthService`、`GameRoom`、DTO、前端恢复与倒计时 |
| [`#8-invariants`](#8-invariants) | 8. 核心不变量与安全边界 | 时间上限铁律、Actor 串行、底牌隐私、筹码守恒 |
| [`#9-parallel-boundary`](#9-parallel-boundary) | 9. 与需求二的并行开发边界 | 统一坐出接口、文件所有权矩阵与低冲突合并契约 |
| [`#10-verification`](#10-verification) | 10. 测试与验收计划 | 心跳、代次防抖、顶号、30s→10s、断线坐出、房主移交单测与演练 |

---

<a id="1-background"></a>
## 1. 背景与现状锚定

1. **STOMP 双向心跳未启用** — `poker-server/src/main/java/com/texasholdem/server/config/WebSocketConfig.java` (`L20-L23`) & `poker-web/nginx.conf` (`L7-L14`)
   - `enableSimpleBroker("/topic", "/queue")` 未配 `TaskScheduler` 和 `setHeartbeatValue(...)`，Spring 协商 `heart-beat:0,0`；Nginx `proxy_read_timeout 86400`。拔网线/Wi-Fi 失联/飞行模式等 **TCP 半开静默断网** 无法及时触发 `SessionDisconnectEvent`。
2. **断线即踢出与单人 Bot 房毁房** — `SessionDisconnectListener.java` (`L30-L49`) & `GameRoom.java` (`L175-L185`)
   - 断线立即 `removePlayer` 抹掉筹码；单人 + Bot 房刷新页面因 `humanCount == 0` 直接毁房。
3. **连接乱序与双标签页互踢隐患** — `AuthService.java` (`L23-L75`) & `UserInterceptor.java` (`L21-L36`)
   - `onlineUsers` 未绑定 `stompSessionId`，刷新时旧连接晚到的断开事件会误踢新连接；同浏览器双开标签页缺乏顶号通知会导致互踢。
4. **前端断网退回登录页、刷新不回桌且无倒计时** — `WebSocketContext.jsx`、`App.jsx`、`Game.jsx` (`L61-L63`)、`ActionBar.jsx`
   - 断网即跳登录页；刷新后停在大厅；未消费 `ActionRequiredMessage.timeLimitMs`。
5. **非法动作重置回合时间漏洞** — `GameRoom.java` (`L376-L382`)
   - 收到非法动作 `INVALID_ACTION` 后重新调用 `handleCurrentPlayer()` 会把 30s 倒计时重新拉满。

---

<a id="2-requirements"></a>
## 2. 定稿需求与配置项

### 2.1 定稿功能清单

1. **5 秒 STOMP 双向心跳**：服务端与前端默认每 `5000ms` 互发心跳；静默断网约 **10–15s** 被服务端确定性感知；前端叠加浏览器 `offline/online` 事件秒级提示与加速重连。
2. **120 秒可配置断线宽限期**：异常断线保留座位与筹码，单人 + Bot 房保留存活；超过 `120s` 未重连再正式移出并按需关房。玩家主动点击「离开房间」立即离桌。
3. **断线与在线挂机（AFK）统一的 30s → 10s 降级策略**：
   - 在线首轮 **30s**；断线后的**首次**行动轮（无论断线发生在回合内还是回合前）保持 **30s**；
   - 经历过 1 次断线回合，或在线挂机连续超时 1 次后，后续轮次统一缩短为 **10s**（均执行 `CHECK` 优先否则 `FOLD`）；
   - 重连成功或手动完成 1 次合法操作后，从**下一轮**恢复 30s。
4. **回合时间上限铁律**：单玩家单回合总占用时间**绝不超过本轮原定上限（30s / 10s）**。重连回来严格使用真实剩余毫秒数 `remainingMs = Math.max(0, deadline - now)`，绝不延长、绝不补足；非法动作也不重置计时器。
5. **断线坐出（Sit-Out）**：本手结算进入 `WAITING` 时，仍在 120s 宽限期未归的玩家自动进入“断线坐出”，**不阻塞**其余 `>= 2` 名在线玩家开下一手（跳过发牌与盲注）；重连时若新牌局正在进行则先观战，下一手自动归队。
6. **多人房房主断线立即移交**：房内还有其他在线人类玩家时，房主断线**立刻移交房主**给下一位在线人类（原房主重连后变普通玩家）；单人 + Bot 房则保留房主等待 120s。
7. **同 token 双标签页顶号与宽限期防抢登**：新标签页连上时顶掉旧标签页，向旧连接推送 `SESSION_REPLACED` 并停止自动重连；无原 `token` 的陌生浏览器在 120s 宽限期内登录同名昵称返回 `409 Conflict`。

### 2.2 配置项（`poker-server/src/main/resources/application.properties`）

| 配置键 | 默认值 | 说明 |
|---|---|---|
| `poker.ws.heartbeat-ms` | `5000` | STOMP 双向心跳间隔（毫秒） |
| `poker.room.disconnect-grace-ms` | `120000` | 断线保留座位宽限期（毫秒） |
| `poker.room.human-turn-timeout-ms` | `30000` | 在线正常回合与断线首轮超时（毫秒） |
| `poker.room.disconnected-turn-timeout-ms` | `10000` | 确认断线或连续挂机后的缩短回合超时（毫秒） |

---

<a id="3-heartbeat-detection"></a>
## 3. 断网感知与 STOMP 双向心跳机制

| 断网类型 | 底层信号 | 感知路径 | 预计延迟 |
|---|---|---|---|
| **刷新页面 / 关标签 / 杀进程** | WebSocket Close / TCP FIN/RST | Nginx 透传 → Spring `SessionDisconnectEvent` | **< 1 秒** |
| **静默断网（拔网线 / Wi-Fi 断 / 飞行模式 / 合盖）** | TCP 半开，无关闭帧 | 服务端 SimpleBroker 超过约 `2–3 × 5s` 未收到客户端心跳 → 主动关闭会话 → `SessionDisconnectEvent`<br>客户端 `window.offline` 即时切横幅 + `@stomp/stompjs` 心跳超时自动重连 | **服务端 10–15 秒**<br>**客户端 0–10 秒** |
| **SockJS 降级传输** | HTTP 长连接中断 | SockJS `disconnectDelay` + STOMP 心跳兜底 → `SessionDisconnectEvent` | **5–15 秒** |

- 服务端 `WebSocketConfig` 配置专用 `ThreadPoolTaskScheduler`（`stomp-heartbeat-`，Daemon 线程，优雅关闭）并绑定 `.setHeartbeatValue(new long[]{heartbeatMs, heartbeatMs})`。
- 前端 `WebSocketContext` 配置 `heartbeatIncoming: 5000`、`heartbeatOutgoing: 5000`、`reconnectDelay: 2000`，并用 4 态 `connectionState`（`DISCONNECTED` / `CONNECTING` / `CONNECTED` / `RECONNECTING`）避免断网退回登录页。

---

<a id="4-state-machine"></a>
## 4. 核心状态机（连接 × 行动超时 × 房主移交）

### 4.1 座位连接与超时降级统一状态机

```mermaid
stateDiagram-v2
    [*] --> ONLINE_NORMAL : join(userId) (timeout=30s)

    ONLINE_NORMAL --> ONLINE_AFK_SHORTENED : 在线回合 30s 超时自动 Check/Fold (下轮降为 10s)
    ONLINE_AFK_SHORTENED --> ONLINE_NORMAL : 玩家手动提交 1 次合法操作 (下轮恢复 30s)
    ONLINE_AFK_SHORTENED --> ONLINE_AFK_SHORTENED : 再次 10s 超时自动 Check/Fold

    ONLINE_NORMAL --> DISCONNECTED_FIRST : 断线 (启动 120s 宽限期，首轮保持 30s)
    ONLINE_AFK_SHORTENED --> DISCONNECTED_SHORTENED : 断线 (启动 120s 宽限期，延续 10s)

    DISCONNECTED_FIRST --> ONLINE_NORMAL : 120s 内重连 (本轮按真剩余时间，下轮恢复 30s)
    DISCONNECTED_FIRST --> DISCONNECTED_SHORTENED : 首轮行动结束或 30s 超时 (后续降为 10s)
    DISCONNECTED_FIRST --> REMOVED : 120s 宽限期到期

    DISCONNECTED_SHORTENED --> ONLINE_NORMAL : 120s 内重连 (本轮按真剩余时间，下轮恢复 30s)
    DISCONNECTED_SHORTENED --> DISCONNECTED_SHORTENED : 后续轮次 10s 超时自动 Check/Fold
    DISCONNECTED_SHORTENED --> REMOVED : 120s 宽限期到期

    ONLINE_NORMAL --> REMOVED : 主动 /room/leave
    ONLINE_AFK_SHORTENED --> REMOVED : 主动 /room/leave
    REMOVED --> [*] : 释放座位，无人类则关房
```

### 4.2 Actor 内核心字段与规则细节

每个人类座位在 `GameRoom` Actor 内维护（仅 Actor 线程读写）：
- `boolean connected`（默认 `true`）
- `boolean shortenedTurnTimeout`（默认 `false`：进入 `true` 后下轮起走 `10s`）
- `boolean disconnectedGraceTurnPending`（断线发生时：若当时未在自己回合且 `!shortenedTurnTimeout`，置 `true` 表示给首轮 30s；首轮开始后清为 `false` 并置 `shortenedTurnTimeout = true`）
- `ScheduledFuture<?> disconnectGraceTask`（120s 宽限期定时句柄）

房间级时间锚点：
- `long currentTurnDeadlineEpochMs`（本轮截止绝对时间戳）
- `int currentTurnHandNumber`、`String currentTurnSeatId`
- **铁律校验**：
  1. 玩家在当前回合内断线 → 不修改 `currentTurnDeadlineEpochMs`，标记 `shortenedTurnTimeout = true`；
  2. 玩家在本轮内重连 → **不修改 `currentTurnDeadlineEpochMs`**，向其下发 `remainingMs = Math.max(0L, currentTurnDeadlineEpochMs - System.currentTimeMillis())`；同时置 `connected = true`、`shortenedTurnTimeout = false`（仅影响下一次轮到该玩家）；
  3. 玩家提交非法动作 `INVALID_ACTION` → 沿用原 `currentTurnDeadlineEpochMs` 剩余时间重新调度定时器（若已 `<= 0` 直接触发超时兜底），彻底堵住刷时间漏洞。

### 4.3 断线坐出与房主立即移交

- **断线坐出**：本手结算进入 `WAITING` 后，所有 `!conn.isConnected()` 的座位自动处于“断线坐出”态，不阻塞其余在线人类与 Bot 开下一手；`startNewHand()` 仅向 `connected && chips > 0` 的座位发牌（详见需求二统一坐出筛选）。若玩家在新手牌进行中重连，收到脱敏观战视角（所有他人底牌隐藏），待本手结束后下一手自动恢复参战。
- **房主立即移交**：`markDisconnected(userId)` 若检测到 `userId.equals(hostId)`，立即查找房内其他 `connected && !isAiAgent` 的人类玩家：
  - **存在其他在线人类**：立刻将 `hostId` 移交给他，并将其加入 `readyPlayers`，广播最新 `RoomStateMessage`；原房主重连后成为普通玩家。
  - **不存在其他在线人类（如单人 + Bot 房，或全员断线）**：保留 `hostId` 与房间存活，等待 120s 宽限期。

---

<a id="5-reconnection-scenarios"></a>
## 5. 玩家重连与双标签页全场景矩阵

| 场景 | 触发条件 | 服务端行为 | 前端行为 |
|---|---|---|---|
| **S1. 原页网络闪断自动重连** | Wi-Fi 切换/断网恢复，页面未关 | 新连接带原 `token` 覆盖 `stompSessionId` → `/app/room/resume` 取消 120s 任务 → 单播完整快照 | 断网期间保留 `Game` 页显示重连横幅；重连后横幅消失、快照刷新 |
| **S2. F5 刷新 / 重开同浏览器标签** | `localStorage` 留有 `token` | `GET /api/auth/me` 返回 `activeRoomId` + `activeRoomName`；STOMP 代次防抖丢弃迟到的旧断开事件；`/app/room/resume` 恢复快照 | 自动跳过大厅回到 `Game` 页 |
| **S3. 对局中轮到自己时重连** | 宽限期内连上且当前 `currentPlayer == self` | 单播 `RoomState` + 脱敏 `GameState` + **`ActionRequiredMessage(真实 remainingMs)`**（绝不延长） | 点亮 `ActionBar`，倒计时条从真实剩余秒数接续倒数 |
| **S4. 断线错过一手后重连（正在打新手牌）** | 宽限期内连上但本手已作为坐出跳过 | 取消 120s 任务、恢复 `connected=true`；单播 `RoomState` + 观战视角 `GameState`（全部底牌隐藏） | 显示“已重连，等待下一手自动入局”提示条 |
| **S5. 同浏览器双标签页顶号** | 新标签页用同一 `token` 建立 STOMP `CONNECT` | `AuthService` 发现该 `userId` 已有活跃旧会话 `S1` → **在覆盖为 `S2` 前向旧会话 `S1` 推送 `SESSION_REPLACED`**（通过 session 定向消息或事件触发关闭） | 旧标签页收到 `SESSION_REPLACED` 后调用 `client.deactivate()` 停止自动重连并展示“已在另一标签页登录”，新标签页正常接管 |
| **S6. 超 120s 或房间已关闭后重连** | 宽限期到期后网络恢复 | `/app/room/resume` 单播 `RoomResumeMessage(resumed=false, reason)` | 清除 `currentRoom`，提示原因并平滑回到 `Lobby` |
| **S7. 宽限期内陌生设备同名登录** | 无原 `token` 请求 `/api/auth/login` | `AuthController` 检查 `authService.isOnline(name) || roomManager.getUserRoomId(name) != null` → 返回 **`409 Conflict`** | 提示昵称正在使用中，防止冒名偷看底牌 |

---

<a id="6-sequences"></a>
## 6. 关键时序图（Mermaid）

### 6.1 时序图 1：静默断网（5s 心跳感知）→ 首轮 30s → 次轮 10s → 原页重连按真实剩余时间操作

```mermaid
sequenceDiagram
    autonumber
    participant Client as Browser (Game.jsx + STOMP)
    participant Broker as Spring STOMP Broker (5s 心跳)
    participant Listener as SessionDisconnectListener
    participant Room as GameRoom (Actor)
    participant Sched as turnScheduler
    participant Table as 同桌玩家 (/topic/room/{id})

    Note over Client,Room: Hand #3 FLOP，玩家 A 在座，双方每 5s 互发心跳

    Client--xBroker: 静默断网（拔网线 / Wi-Fi 失联，无 TCP FIN）
    Client->>Client: window.offline 触发 -> 显示「正在重连...」横幅，保留在 Game 页

    Note over Broker: 约 10-15s 未收到客户端心跳帧
    Broker->>Broker: 心跳超时，主动关闭旧连接 S1
    Broker-->>Listener: SessionDisconnectEvent(userId="A", sessionId="S1")
    Listener->>Room: markDisconnected("A")
    Note over Room: connected=false, disconnectedGraceTurnPending=true
    Room->>Sched: schedule(graceTask, 120_000ms)
    Room-->>Table: ROOM_STATE (A.connected=false) & GAME_STATE (A.disconnected=true)

    Note over Room: 轮到玩家 A（断线后第 1 轮 -> 保持 30s）
    Room->>Room: handleCurrentPlayer("A") -> 给 30s，置 shortenedTurnTimeout=true
    Room->>Sched: schedule(turnTimeout, 30_000ms)

    Sched-->>Room: 30s 到期，自动执行 CHECK 或 FOLD
    Room-->>Table: GAME_STATE (推进至 TURN 街，假设 A 过牌仍在局中)

    Note over Room: TURN 街再次轮到 A（shortenedTurnTimeout=true -> 缩短为 10s）
    Room->>Room: handleCurrentPlayer("A") -> 给 10s，记录 currentTurnDeadlineEpochMs
    Room->>Sched: schedule(turnTimeout, 10_000ms)

    Note over Client,Room: 经过 4s，玩家 A 网络恢复（仍在 120s 宽限期内）
    Client->>Broker: window.online 触发，STOMP 带原 token 建立 S2 并重挂订阅
    Client->>Room: /app/room/resume
    Room->>Room: cancel(graceTask), connected=true, shortenedTurnTimeout=false
    Note over Room: 遵守时间上限铁律：不延长本轮 deadline，计算真实剩余 ~6000ms
    Room-->>Table: ROOM_STATE (A.connected=true)
    Room-->>Client: ROOM_RESUME(true) + ROOM_STATE + 脱敏 GAME_STATE
    Room-->>Client: ACTION_REQUIRED(timeLimitMs = 6000)

    Client->>Client: 隐藏重连横幅，ActionBar 从 6s 接续倒计时
    Client->>Room: /app/game/action {BET 20}
    Room->>Room: cancel(turnTimeout) & applyAction（下轮起恢复 30s）
```

### 6.2 时序图 2：F5 刷新连接代次防抖 & 同浏览器双标签页 `SESSION_REPLACED` 顶号

```mermaid
sequenceDiagram
    autonumber
    participant Tab1 as 旧标签页 (连接 S1)
    participant Tab2 as 新标签页 / 刷新页 (连接 S2)
    participant REST as AuthController /api/auth/me
    participant STOMP as UserInterceptor & STOMP
    participant Auth as AuthService (userId -> sessionId)
    participant Listener as SessionDisconnectListener
    participant Room as GameRoom (Actor)

    Note over Tab1,Room: Tab1 已在线，activeSessionByUser["A"] = "S1"

    Tab2->>REST: GET /api/auth/me (Bearer 同一 token)
    REST-->>Tab2: 200 {userId: "A", activeRoomId: "room_1", activeRoomName}

    Tab2->>STOMP: STOMP CONNECT (token) -> 会话 S2
    STOMP->>Auth: replaceOnlineSession("A", "S2")
    Auth-->>STOMP: 返回被顶掉的旧会话 previousSessionId="S1"

    opt 旧连接 S1 仍存活（双标签页场景）
        STOMP-->>Tab1: 仅向会话 S1 发送 /user/queue/session-replaced (SESSION_REPLACED)
        Tab1->>Tab1: client.deactivate() 停止自动重连，提示「已在另一标签页接管」
    end

    par 旧连接 S1 断开事件到达（无论是刷新晚到还是顶号关闭）
        STOMP-->>Listener: SessionDisconnectEvent(userId="A", sessionId="S1")
        Listener->>Auth: markOfflineIfCurrent("A", "S1")
        Auth-->>Listener: false (当前活跃已是 S2，丢弃过期事件)
        Note over Listener: 绝不触发 markDisconnected，防止误踢
    and Tab2 挂载订阅并恢复牌桌
        Tab2->>Room: /app/room/resume
        Room->>Room: reconnectPlayer("A") -> 单播完整房间与牌局快照
        Room-->>Tab2: ROOM_RESUME(true) + ROOM_STATE + GAME_STATE (+ ACTION_REQUIRED)
    end
```

### 6.3 时序图 3：多人房房主断线立即移交 & 断线坐出不阻塞开下一手

```mermaid
sequenceDiagram
    autonumber
    participant HostA as 房主 A (断线)
    participant PlayerB as 在线玩家 B
    participant PlayerC as 在线玩家 C
    participant Room as GameRoom (Actor)

    Note over HostA,Room: Hand #3 进行中，A 是房主，B/C 在线

    HostA--xRoom: 心跳超时 -> markDisconnected("A")
    Room->>Room: 检测到 A 是房主且房内有其他在线人类 (B, C)
    Room->>Room: 立即移交 hostId = "B"，并将 B 加入 readyPlayers
    Room-->>PlayerB: ROOM_STATE (hostId="B", A.connected=false)
    Room-->>PlayerC: ROOM_STATE (hostId="B", A.connected=false)

    Note over Room: Hand #3 结算进入 WAITING（A 仍在 120s 宽限期内）
    Room->>Room: A 自动标记断线坐出，不计入开局准备阻塞
    Room-->>PlayerB: ROOM_STATE (canStart=true, 可由新房主 B 开下一手)

    PlayerB->>Room: /app/room/start (新房主开 Hand #4)
    Room->>Room: 筛选参战座位 [B, C]，跳过断线坐出的 A（不给 A 发牌、不扣盲注）
    Room-->>PlayerB: GAME_STATE (Hand #4, 2 人局)
    Room-->>PlayerC: GAME_STATE (Hand #4, 2 人局)

    Note over HostA,Room: Hand #4 进行到一半，A 在 120s 内重连
    HostA->>Room: /app/room/resume
    Room->>Room: cancel(graceTask), A.connected=true（仍为普通玩家）
    Room-->>HostA: ROOM_STATE (hostId="B") + GAME_STATE (观战视角，所有底牌隐藏)
    Note over HostA,Room: Hand #4 结束后，A 在 Hand #5 自动归队参战
```

### 6.4 时序图 4：120s 宽限期到期清理 & 超期重连回退大厅

```mermaid
sequenceDiagram
    autonumber
    participant Player as 玩家 A (单人+Bot 房)
    participant RM as RoomManager
    participant Room as GameRoom (Actor)
    participant Sched as turnScheduler
    participant IO as ioExecutor (ReplayRecorder)

    Player--xRoom: 断线 -> markDisconnected("A")
    Note over RM,Room: 单人 Bot 房无其他在线人类 -> 保留 hostId="A" 与房间存活，启动 120s 定时器
    Room->>Sched: schedule(graceTask, 120_000ms)

    Sched-->>Room: 120s 到期回调
    Room->>Room: actor.ask: 检查 A 仍为 connected==false?
    alt 120s 内已重连
        Room->>Room: 幂等忽略
    else 仍处于断线状态
        Room->>Room: 若正轮到 A 先自动 Check/Fold，再移除 A 座位与筹码
        Room->>Room: 检查 humanCount == 0 -> status = CLOSED
        Room->>RM: unregisterUserRoom("A", room_1) & removeRoom("room_1")
        Room->>Room: actor.stop() (POISON_PILL)
        Room->>IO: lastIoTask.thenRunAsync(onSessionEnded)
        Room-->>RM: 广播最新大厅 RoomListMessage
    end

    Note over Player,RM: 第 150s 玩家 A 网络恢复
    Player->>RM: STOMP 重连 + /app/room/resume
    RM-->>Player: ROOM_RESUME(resumed=false, reason="GRACE_EXPIRED_OR_CLOSED")
    Player->>Player: 清空 currentRoom，提示「断线超过 120 秒已退出房间」，返回 Lobby
```

---

<a id="7-detailed-design"></a>
## 7. 分层详细设计与代码锚点

### 7.1 `poker-common` 协议变更（向后兼容）

1. **`RoomStateMessage.PlayerSlot`** (`poker-common/.../RoomStateMessage.java`)：新增 `boolean connected = true`（仅追加字段与 getter/setter，不修改既有构造签名）。
2. **`PlayerView`** (`poker-common/.../PlayerView.java`)：新增 `boolean disconnected` 及 getter/setter。
3. **新增 `RoomResumeMessage`** (`poker-common/.../RoomResumeMessage.java`，继承 `ServerMessage("ROOM_RESUME")`)：`boolean resumed`、`String roomId`、`String roomName`、`String reason`。
4. **新增 `SessionReplacedMessage`** (`poker-common/.../SessionReplacedMessage.java`，继承 `ServerMessage("SESSION_REPLACED")`)：`String reason`。

### 7.2 `poker-server` 后端变更

1. **`WebSocketConfig.java`**：注入 `poker.ws.heartbeat-ms`（默认 `5000`），创建 `ThreadPoolTaskScheduler` Bean 并配置 `enableSimpleBroker(...).setTaskScheduler(...).setHeartbeatValue(...)`。
2. **`RoomTimeoutConfig.java`**（新建）：不可变配置记录类（`disconnectGraceMs=120000`, `humanTurnTimeoutMs=30000`, `disconnectedTurnTimeoutMs=10000`），由 `AppConfig` 绑定并注入 `RoomManager` → `GameRoom`。
3. **`AuthService.java`**：
   - `ConcurrentHashMap<String, String> activeSessionByUser`（`userId -> stompSessionId`）；
   - `String replaceOnlineSession(String userId, String newSessionId)`：原子替换并返回旧 `sessionId`（若旧值存在且不等于新值，触发向旧会话定向推送 `SESSION_REPLACED`）；
   - `boolean markOfflineIfCurrent(String userId, String sessionId)`：`activeSessionByUser.remove(userId, sessionId)`；
   - 保留既有单参方法兼容老测试。
4. **`UserInterceptor.java` & `SessionDisconnectListener.java`**：
   - `CONNECT` 时使用 `accessor.getSessionId()` 调用 `replaceOnlineSession`；若返回旧会话 ID，通过 `SimpMessagingTemplate` 携带旧 `sessionId` 的 `SimpMessageHeaderAccessor` 向旧连接定向下发 `SESSION_REPLACED`。
   - `SessionDisconnectEvent` 仅在 `markOfflineIfCurrent` 返回 `true` 时调用 `room.markDisconnected(userId)`。
5. **`AuthController.java`**：
   - `POST /api/auth/login` 校验 `roomManager.getUserRoomId(nickname) != null` 时拒绝无原 `token` 的抢登（`409 Conflict`）；
   - `GET /api/auth/me` 返回 `userId`、`activeRoomId`、`activeRoomName`。
6. **`GameRoom.java` & `ClientMessageHandler.java` & `PokerMetrics.java`**：
   - 实现 `markDisconnected`、`reconnectPlayer`、`onDisconnectGraceExpired`、断线/AFK 统一 30s→10s、严格 `currentTurnDeadlineEpochMs` 剩余时间、多人房房主立即移交、断线坐出不阻塞开局；
   - 新增 `@MessageMapping("/room/resume")`；
   - `PokerMetrics` 新增 `players.disconnected`、`players.reconnected`、`players.disconnect_expired` Counter。

### 7.3 `poker-web` 前端变更

1. **`WebSocketContext.jsx`**：开启 5s 心跳 + `reconnectDelay: 2000` + `offline/online` 事件；引入 4 态 `connectionState`、`activeRoom`、`reconnectCount`、`sessionReplaced`；订阅 `/user/queue/session-replaced` 收到后立即 `deactivate()` 停止重连；`onConnect` 先重挂全部订阅再递增 `reconnectCount`。
2. **`App.jsx`**：仅 `!userId` 显示登录页；`RECONNECTING` 显示全局顶部重连横幅；`sessionReplaced` 显示顶号提示并提供“重新登录”按钮；有 `activeRoom` 自动进入 `Game` 页。
3. **`Game.jsx`、`ActionBar.jsx`、`Player.jsx`**：
   - `Game.jsx` 在建连/重连后发 `/app/room/resume`，处理 `ROOM_RESUME(false)` 回退大厅；解析 `ActionRequiredMessage.timeLimitMs` 驱动实时倒计时；
   - `ActionBar.jsx` 展示可视化回合倒计时条与剩余秒数；
   - `Player.jsx` 与等待室显示“断线重连中”标识；补齐 `zh-CN` / `zh-TW` / `en` i18n。

---

<a id="8-invariants"></a>
## 8. 核心不变量与安全边界

- **回合时间上限铁律**：任意一次轮到玩家行动，占用时长绝对不超过原定上限（30s 或 10s），重连与非法动作均不得刷时间。
- **ADR-010 Actor 串行性**：所有断线状态、房主移交、宽限期回调、超时执行均在 `VirtualThreadRoomActor` 内串行完成，无锁、无 Actor 内阻塞 I/O。
- **底牌隐私**：重连或观战收到的 `GameStateMessage` 严格通过 `GameStateProjection` 脱敏。
- **防冒名接管**：120s 宽限期内无原 `token` 无法抢注同名昵称。

---

<a id="9-parallel-boundary"></a>
## 9. 与需求二的并行开发边界

| 模块 | 需求一独占文件 | 需求二独占文件 | 交汇文件（低冲突合并约定） |
|---|---|---|---|
| `poker-core` | 无改动 | `GameEngine`, `GameState`, `PlayerState`, `GameConfig` 及 core 单测 | **零交汇** |
| `poker-ai` | 无改动 | `LegalActionGenerator` 及算法测试 | **零交汇** |
| `poker-common` | `RoomResumeMessage`, `SessionReplacedMessage`, `PlayerView.disconnected` | `RoomMode` / `CreateRoomRequest.mode/ante`, `SessionSummaryMessage` 排名与离桌字段, `PlayerView.canReopenRaise` | `RoomStateMessage.java`（各自仅追加字段与 setter，不改既有构造签名） |
| `poker-server` | `WebSocketConfig`, `RoomTimeoutConfig`, `AuthService`, `AuthController`, `UserInterceptor`, `SessionDisconnectListener`, `GameRoomReconnectTest` | `RoomModePolicy`, `TournamentModePolicy`, `ClassicModePolicy`, `RoomChipLedger`, `GameRoomTournamentTest` | `GameRoom.java`, `ClientMessageHandler.java`, `RoomManager.java` |
| `poker-web` | `WebSocketContext.jsx`, `App.jsx` | `CreateRoomModal.jsx` | `Game.jsx`, `ActionBar.jsx`, `Player.jsx`, `locales/*/*.json` |

> **统一坐出衔接约定**：合并时 `GameRoom.startNewHand()` 统一筛选条件为 `conn.isConnected() && ledger.getChips(userId) > 0`；庄家位按需求二的顺时针跳过坐出/淘汰座位逻辑轮转。

---

<a id="10-verification"></a>
## 10. 测试与验收计划

1. **Java 单元测试（`make test-java`）**：
   - `WebSocketConfigTest`：验证心跳调度器与 `5000ms` 双向心跳配置；
   - `AuthServiceTest`：代次防抖、旧会话顶号返回 `previousSessionId`、宽限期防同名抢登；
   - `SessionDisconnectListenerTest`：旧连接忽略、活跃连接走 `markDisconnected`；
   - `GameRoomReconnectTest`：
     - 断线保留座位与单人 Bot 房存活，120s 到期清理关房并触发 Replay 落盘；
     - 断线首轮 30s → 次轮 10s → 重连后本轮严格按真剩余时间（不延长）、下轮恢复 30s；
     - 在线挂机 AFK 超时 1 次后次轮降 10s，手动操作 1 次后下轮恢复 30s；
     - 非法动作不重置本轮截止时间；
     - 多人房房主断线立即移交，原房主重连为普通玩家；
     - 断线坐出不阻塞其余玩家开下一手，重连中途观战底牌隐藏，下一手自动归队。
2. **全量检查**：`make check`（`check-boundaries` + `test-java` + `test-python` + `test-web`）。
