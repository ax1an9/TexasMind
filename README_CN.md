# 德州扑克多人在线游戏

[![CI](https://github.com/ax1an9/TexasMind/actions/workflows/ci.yml/badge.svg)](https://github.com/ax1an9/TexasMind/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.11%2B-3776AB?logo=python&logoColor=white)
![React](https://img.shields.io/badge/React-19-20232A?logo=react&logoColor=61DAFB)
[![License](https://img.shields.io/badge/License-MIT-2ebd85)](./LICENSE)

[English](./README.md)

一个支持 AI 对手的多人在线德州扑克游戏。采用 Java Spring Boot 后端、Python LangChain ReAct AI 代理、React 前端和 MongoDB 持久化玩家档案的三层架构。如果本项目对您有所帮助，欢迎点Star。

## 系统架构

```mermaid
flowchart LR
  Frontend[前端\nReact/Vite]
  Backend[Java 后端\nSpring Boot\n端口 8080]
  Agent[Python AI 代理\nLangChain ReAct\n端口 9090]
  Frontend -- "STOMP/WebSocket (端口 8080)" --> Backend
  Backend -- "gRPC (端口 9090)" --> Agent
```

**三层架构：**
- **前端** -- React 19 + Vite，采用 100vh 零滚动三段式竞技牌桌布局，通过 STOMP over WebSocket (SockJS) 与 REST API 通信
- **后端** -- Spring Boot 3.4 + MongoDB + 本地回放文件卷，管理房间、轻量 Token 鉴权、编排游戏流程、执行规则、持久化玩家档案与牌局回放
- **AI 代理** -- Python 3.11+，无状态 LangChain ReAct 代理（ADR-002），内置带 Pydantic `args_schema` 的扑克工具与超时启发式降级

## 核心功能

### 轻量会话 Token 鉴权与断线重连恢复

通过 `POST /api/auth/login`、`GET /api/auth/me`、`POST /api/auth/logout` 签发随机会话 Token，同时保护 STOMP WebSocket 连接与 REST API（`/api/replays/*`）：
- **5 秒 STOMP 双向心跳 & 120 秒断线宽限期**：确定性感知静默断网（拔网线 / Wi-Fi 断开），120 秒内保留座位与筹码（单人 + Bot 房不毁房），刷新或网络恢复后经 `/app/room/resume` 自动回到原牌桌；
- **断线与挂机统一 30s → 10s 超时 & 时间上限铁律**：断线首轮保持 30 秒，后续断线或在线连续挂机缩短为 10 秒，手动完成一次合法操作后恢复 30 秒；重连与非法动作均不重置或延长本轮剩余倒计时；
- **断线坐出、房主移交与双标签顶号**：宽限期内未归玩家自动坐出不阻塞其余玩家开下一手；多人房房主断线立即移交房主；同 Token 双标签页登录自动向旧标签页下发 `SESSION_REPLACED` 停止互踢，宽限期内禁止无原 Token 抢注同名昵称（`409 Conflict`）。

### 游戏模式解耦（锦标赛 / 经典）、零和账本与底层公平性规则

通过 `RoomModePolicy` 将游戏模式与 `GameRoom` 编排解耦：
- **锦标赛淘汰制（`TOURNAMENT`，默认）**：筹码归零玩家淘汰并转为隐藏底牌的观战视角，其余玩家继续对局直至决出最终冠军与完整 `#1 / #2 / ...` 排名；
- **经典模式（`CLASSIC`）**：保留任意在座玩家归零即结束整局的经典玩法；
- **全局零和筹码账本（`RoomChipLedger`）**：保留中途主动离桌与断线超期离桌记录，总战绩表净盈亏之和严格恒等于 `0`；
- **WSOP 底层公平性补齐（`poker-core`）**：支持全下不足最小加注时不重开已表态玩家加注权、平分底池余数筹码从庄家左手边顺时针分配，以及可选底注 `ante`。

### 多算法纯领域 AI 对手 & 无头 Core 实验平台

在房间等待区可直接选择 **5 种不同风格的 AI 对手**——所有非 LLM 算法均位于 `poker-ai`，仅依赖 `poker-core`（**严格零对手数据剥削 / 零 MongoDB 耦合**），并在决策前经 `GameStateSanitizer` 脱敏隐藏暗牌：
- **Simple (`simple`)**：轻量启发式规则基准；
- **Monte Carlo (`monte_carlo`)**：翻前 169 起手牌表 + 翻后 Monte Carlo 胜率采样 + 牌面质地动态尺度（`0.33x / 0.5x / 0.75x / 1.0x / 1.25x`）+ MDF 弃牌率模型 + 听牌半诈唬与极化纯诈唬；
- **IS-MCTS (`mcts`)**：Determinized Information-Set MCTS（UCB1 + 听牌/诈唬感知 rollout），直接基于 `poker-core` 不可变 `GameEngine` 前瞻推演；
- **MCCFR GTO (`mccfr`)**：External-Sampling MCCFR 自我博弈蓝图（6 动作抽象槽 + 听牌分桶），在线 `< 1 ms` 输出纳什近似混合策略；
- **ReAct LLM (`react`)**：无状态 Python LangChain ReAct 代理（gRPC 通信 + 超时启发式降级）。

全部算法统一输出 **v2 决策遥测结构**（`AgentDecision`：胜率、底池赔率、EV、采样次数、置信度、候选动作概率/EV 分布条、6 种战略意图 `VALUE / SEMI_BLUFF / BLUFF / POT_CONTROL / DEFEND / FOLD` 及牌面/搜索因子详情）。为保证局内绝对公平与沉浸感，AI 决策遥测**局内零下发**（连单手结算也不广播），仅持久化供局后**牌局回放**复盘查看。

支持通过 `make arena` 直接驱动 `poker-core` 运行无头对局基准测试（支持 Duplicate Deal 同牌互换座位降方差与逐手筹码守恒断言）：
```bash
make arena ARENA_ARGS="--agents simple,monte_carlo,mcts,mccfr --hands 500 --seed 42"
```

### 牌局回放查看器、AI 决策依据与 AI 教练复盘

每手牌结算后自动原子落盘到 `data/replays/{sessionId}/`（Docker 挂载 `replay-data:/app/data` 卷），通过大厅右上角「牌局回放」进入交互式复盘页（严格按会话与单手参与者隔离，防越权访问他人对局）：
- 支持按个人参与过的历史对局与手牌号切换；
- 支持上一步 / 自动播放 / 下一步 / 进度滑块与动作时间线跳转（时间线标出 `AI` 决策步），公共牌按街自动翻出；
- 支持 **上帝视角（全部明牌）** 与 **盲测视角（仅看本人底牌）** 一键切换；切到盲测视角时自动隐藏对手 AI 决策依据防剧透，顶栏也提供独立开/关按钮；
- **完整 AI 决策依据与本手快捷列表**：在复盘中展示策略意图徽标、局面与算法因子（位置 / 牌面结构 / 听牌 / 阻断牌 / 牌力分桶 / MCTS 采样深度 / MCCFR 蓝图命中）、置信度与回退标记、候选动作分布条、可展开完整推理原文，以及可折叠的「本手 AI 决策依据」一键跳步列表；
- **AI 视角复盘分析**：选择任意纯领域教练（`Monte Carlo` / `MCCFR GTO` / `IS-MCTS`）点击「AI 复盘分析」，后端按真实座位逐步重建牌局并脱敏评估你走过的每一步，给出四档评级（最佳 / 合理 / 偏差 / 失误）、EV 损失汇总与候选动作概率/EV 分布对比。

### 玩家数据统计与档案系统

自动追踪 7 项扑克统计数据，支持三个时间窗口（全部 / 最近 500 手 / 当前会话）：

| 指标 | 说明 | 可见性 |
|------|------|--------|
| VPIP | 自愿入池率 | 公开 |
| PFR | 翻牌前加注率 | 公开 |
| 3Bet | 三次下注率 | 私有 |
| AF | 激进因子 | 私有 |
| WTSD | 摊牌率 | 私有 |
| W$SD | 摊牌胜率 | 私有 |
| Fold CB | 对持续下注弃牌率 | 私有 |

根据 VPIP/PFR 比率自动分类玩家风格（紧凶 TAG、松凶 LAG、岩石、跟注站等）。数据持久化在 MongoDB 中，每手牌结束后自动更新。

### 游戏内提示系统与 100vh 三段式驾驶舱

采用「上方深松林墨绿呢绒椭圆桌 + 底部固定三段策略驾驶舱」一屏零滚动布局：
- **左段**：Hero 象牙白经典红黑双色底牌、筹码与内联 HUD；
- **中段**：下注操作栏（弃牌 / 过牌·跟注 / 加注滑块与 `1/2 Pot`、`Pot`、`2x`、`Max` 快捷预设 / 全下）；
- **右段**：常驻 AI 牌力提示面板（简洁 / 标准 / 详细 3 种模式），无需滚动即可实时查看手牌强度、底池赔率与因子分解。

### 玩家 HUD 与档案页面

- **PlayerHUD** -- 游戏内悬浮窗，展示所有玩家的公开数据（VPIP%、PFR%、手牌数）；点击展开可查看自己的私有数据
- **档案页面** -- 独立页面，包含数据面板、颜色编码的质量指示器、玩家风格卡片，以及全部/近期/会话三个时间窗口切换

### 国际化 (i18n)

基于 `i18next` 支持三种语言：简体中文（`zh-CN`）、繁体中文（`zh-TW`）和英文（`en`）。语言偏好持久化在 localStorage 中。

## 游戏展示

### 1. 游戏大厅

![游戏大厅](static/lobby.png)

### 2. 竞技牌桌与实时 AI 提示

![竞技牌桌与实时 AI 提示](static/room.png)

100vh 零滚动三段式策略驾驶舱：上方为深松林墨绿呢绒椭圆桌，底部左段展示手牌与 HUD、中段为操作栏与快捷下注预设、右段常驻 AI 牌力与底池赔率分析。

### 3. 牌局回放复盘

![牌局回放复盘](static/replay.png)

支持按历史对局与手牌号步进回放，公共牌按街自动翻出，支持一键切换上帝视角与盲测视角。

### 4. 玩家数据档案

![玩家数据档案](static/profile.png)

追踪 7 项核心扑克指标与玩家风格分类，支持全部 / 最近 500 手 / 当前会话三个时间窗口实时切换。

## 项目结构

```
texas/
├── poker-core/          # 纯游戏引擎 -- 规则、边池守恒、牌型评估、不可变状态模型
├── poker-ai/            # AI 代理 -- 共享牌力估算、启发式代理、提示顾问 + gRPC 桥接
├── poker-common/        # 共享 WebSocket 协议 DTO 与唯一权威 poker_agent.proto
├── poker-server/        # Spring Boot 服务器（STOMP + REST 鉴权/回放 + MongoDB）
├── poker-agent/         # 无状态 Python LangChain ReAct AI 代理（gRPC 服务）
├── poker-web/           # React + Vite 前端（大厅、牌桌、回放、档案）
├── benchmarks/          # 跨版本黑盒 REST/STOMP 并发压测套件（load_test / compare_reports）
├── scripts/             # 架构边界校验（check_boundaries.py）与 Docker 联调探针（smoke_docker.sh）
├── docs/                # API 文档、设计规范与架构决策记录（docs/adr/）
├── AGENTS.md            # Agent 协作规约、模块边界与开发工作流
└── Makefile             # 统一构建、测试、边界检查与 Docker 联调入口
```

### poker-core -- 游戏引擎

纯游戏引擎，无框架依赖。

| 类 | 说明 |
|----|------|
| `GameEngine` | 核心引擎 -- `startNewHand()`、`applyAction()`、盲注逻辑、边池计算 |
| `HandEvaluator` | 从 7 张牌中评估最佳 5 张牌组合（支持所有牌型） |
| `GameState` | 不可变游戏快照 -- 公共牌、玩家、底池、动作历史 |
| `Action` 体系 | `FoldAction`、`CheckAction`、`CallAction`、`BetAction`、`RaiseAction`、`AllInAction` |

### poker-ai -- AI 代理与实验平台

纯领域 AI 算法、统一 v2 决策遥测、无头对局实验引擎与 gRPC 桥接。

| 类 | 说明 |
|----|------|
| `BuiltinAgent` / `AgentDecision` | 统一接口（`decideWithMeta`）与 v2 遥测（`DecisionMetrics`、`CandidateAction`、`details`） |
| `AgentRegistry` | 统一注册 `simple`、`monte_carlo`、`mcts`、`mccfr`、`react` 实例 |
| `MonteCarloAgent` | Monte Carlo 胜率 + EV Softmax + 动态尺度（`BetSizingPolicy`）+ 纯博弈半诈唬/极化诈唬 |
| `IsMctsAgent` | Determinized IS-MCTS（UCB1 + 原生听牌/诈唬感知 rollout） |
| `MccfrTrainer` / `MccfrAgent` | External-Sampling MCCFR 自我博弈蓝图与毫秒级纳什混合策略推理 |
| `SimpleHoldemAgent` | 轻量启发式基准代理 |
| `AgentArena` / `ArenaCli` | 直接面向 `poker-core` 的无头基准平台（`make arena`），支持 Duplicate Deal 与筹码守恒断言 |
| `GrpcAgentBridge` | 通过 gRPC 将决策委托给 Python ReAct 代理，失败时自动降级 |
| `HintAdvisor` | 为人类玩家提供弃牌/跟注/加注提示 |

### poker-common -- 共享协议

约 20 个 WebSocket 通信协议消息类和 protobuf 定义（`poker_agent.proto`）。

### poker-server -- 游戏服务器

Spring Boot 应用（端口 8080）。

| 组件 | 说明 |
|------|------|
| `ClientMessageHandler` | STOMP 消息控制器 -- 大厅、房间和游戏操作 |
| `GameRoom` | 房间生命周期 -- 单房虚拟线程 Actor（`VirtualThreadRoomActor`）、断线宽限重连、Bot 管理、牌局结算 |
| `RoomModePolicy` / `RoomChipLedger` | 解耦锦标赛/经典游戏模式策略与全局零和筹码账本 |
| `RoomManager` | 管理所有活跃的 `GameRoom` 实例 |
| `BroadcastService` | STOMP 消息广播 |
| `GameStateProjection` | 将内部状态转换为客户端视图（隐藏对手手牌） |
| `ReplayRecorder` | 记录牌局历史到 `data/replays/` |
| `PlayerStatsService` | 牌局结算后处理统计数据，更新 MongoDB 玩家档案 |
| `StatsCalculator` | 纯逻辑统计计算（VPIP、PFR、3Bet、AF、WTSD、W$SD、Fold CB） |
| `PlayerProfile` | MongoDB 实体 -- 三个时间窗口的玩家数据 + 风格分类 |
| `HintAdvisor` | 分析当前手牌，为人类玩家提供弃牌/跟注/加注提示 |

### poker-agent -- AI 代理

Python LangChain ReAct 代理（gRPC 服务，端口 9090）。

| 模块 | 说明 |
|------|------|
| `agent.react_agent` | 核心 ReAct 代理 -- LLM 驱动，支持启发式回退 |
| `agent.prompt_builder` | 构建玩家和顾问模式的提示词 |
| `agent.output_parser` | 将 LLM 输出解析为合法动作 |
| `tools.hand_evaluation` | 估算手牌强度 |
| `tools.pot_odds` | 计算底池赔率和所需胜率 |
| `tools.opponent_modeling` | 对手行为分析 |
| `tools.history_analysis` | 动作历史分析 |
| `grpc.server` | 实现 `PokerAgent` 服务的 gRPC 服务器 |

### poker-web -- 前端

React 前端，通过 STOMP over WebSocket 通信。

| 组件 | 说明 |
|------|------|
| `App.jsx` | 根组件 -- 登录、大厅、游戏房间视图 |
| `WebSocketContext` | STOMP 连接提供者 |
| `Lobby` | 房间列表，创建/加入房间 |
| `Game` | 游戏桌面、操作栏、Bot 管理 |
| `Board` | 公共牌和底池显示 |
| `ActionBar` | 玩家操作（弃牌/过牌/跟注/下注/加注/全押）、实时倒计时条与不完整全下加注锁定 |
| `Replay` / `DecisionTraceCard` | 步进牌局回放、上帝/盲测双视角、完整 AI 决策依据卡片与 AI 教练复盘 |
| `PlayerHUD` | 游戏内数据悬浮窗 -- 所有玩家公开数据，本人可展开查看私有数据 |
| `Profile` | 档案页面 -- 数据面板、风格卡片、颜色编码指示器 |
| `HintPanel` | 提示面板，支持 3 种查看模式（简洁/标准/详细） |
| `usePlayerStats` | Hook，订阅 STOMP 主题获取实时数据更新 |
| `i18n/` | i18next 配置，包含 6 个命名空间：common、game、lobby、profile、hint、room |

## 环境要求

| 组件 | 版本要求 |
|------|---------|
| JDK | 21+ |
| Maven | 3.8+ |
| Python | 3.11+ |
| [uv](https://docs.astral.sh/uv/) | 最新版 |
| Node.js | 20+ |
| MongoDB | 6.0+（可选，用于玩家数据持久化） |

## 快速开始

### 1. 构建 Java 后端

```bash
mvn clean install -DskipTests
```

### 2. 启动 Python AI 代理（gRPC，端口 9090）

```bash
cd poker-agent
uv sync
uv run python -m poker_agent.grpc.server --config config/default.yaml --bind 0.0.0.0:9090
```

启动后日志应显示：
```
INFO: Starting PokerAgent gRPC server on 0.0.0.0:9090
```

### 3. 启动 Java 后端（gRPC 模式）

```bash
mvn spring-boot:run -pl poker-server \
  -Dspring-boot.run.arguments='--agent.type=grpc --agent.grpc.host=localhost --agent.grpc.port=9090'
```

或使用简单模式（不需要 Python 代理）：

```bash
mvn spring-boot:run -pl poker-server
```

### 4. 启动前端

```bash
cd poker-web
npm install
npm run dev
```

打开浏览器访问 http://localhost:3000

### Docker Compose 一键部署（推荐）

Docker Compose 一键启动全部四个服务（前端、后端、AI 代理、MongoDB）：

```bash
docker compose up --build
```

| 服务 | 地址 | 说明 |
|------|------|------|
| 前端 | http://localhost:3000 | React 应用 |
| 后端 | http://localhost:8080 | Spring Boot API + WebSocket |
| AI 代理 | localhost:9090 | Python gRPC 代理 |
| MongoDB | localhost:27017 | 玩家档案存储 |

**自定义 LLM 配置** -- 直接传递环境变量：

```bash
LLM_API_KEY=sk-xxx LLM_MODEL=gpt-4o LLM_BASE_URL=https://api.openai.com/v1 docker compose up --build
```

或在项目根目录创建 `.env` 文件：

```bash
LLM_API_KEY=sk-xxx
LLM_MODEL=gpt-4o
LLM_BASE_URL=https://api.openai.com/v1
LLM_PROVIDER=openai
```

**常用命令：**

```bash
# 后台启动（分离模式）
docker compose up -d --build

# 查看日志
docker compose logs -f            # 所有服务
docker compose logs -f backend    # 单个服务

# 停止所有服务
docker compose down

# 停止并清除数据卷（清空 MongoDB 数据）
docker compose down -v
```

### 一键启动脚本

保存为 `start.sh`：

```bash
#!/bin/bash
set -e

PROJECT_DIR="$(cd "$(dirname "$0")" && pwd)"

echo "=== 1. 启动 Python Agent (端口 9090) ==="
cd "$PROJECT_DIR/poker-agent"
uv run python -m poker_agent.grpc.server --config config/default.yaml --bind 0.0.0.0:9090 &
AGENT_PID=$!
sleep 2

echo "=== 2. 启动 Java 后端 (端口 8080) ==="
cd "$PROJECT_DIR"
mvn spring-boot:run -pl poker-server \
  -Dspring-boot.run.arguments='--agent.type=grpc --agent.grpc.host=localhost --agent.grpc.port=9090' &
SERVER_PID=$!
sleep 5

echo "=== 3. 启动前端 (端口 5173) ==="
cd "$PROJECT_DIR/poker-web"
npm run dev &
WEB_PID=$!

echo ""
echo "=== 所有服务已启动 ==="
echo "  前端:      http://localhost:5173"
echo "  后端:      http://localhost:8080"
echo "  Agent:     localhost:9090 (gRPC)"
echo ""
echo "按 Ctrl+C 停止所有服务"

trap "kill $AGENT_PID $SERVER_PID $WEB_PID 2>/dev/null; exit" SIGINT SIGTERM
wait
```

## 配置说明

### Agent 配置 (`poker-agent/config/default.yaml`)

```yaml
name: ProPokerAgent
mode: player
llm:
  provider: openai       # openai / anthropic / ollama
  model: gpt-4o-mini
  # api_key: sk-...      # 或设置环境变量 OPENAI_API_KEY
  temperature: 0.7
tools:
  hand_evaluation: { enabled: true }
  pot_odds: { enabled: true }
  opponent_modeling: { enabled: true }
  history_analysis: { enabled: true }
memory:
  persistence: file      # memory / file
  file_path: ./data/memory
```

### Java 后端配置

| 参数 | 默认值 | 说明 |
|------|--------|------|
| `agent.type` | `simple` | `simple` 使用内置 AI，`grpc` 使用 Python Agent |
| `agent.grpc.host` | `localhost` | Agent gRPC 地址 |
| `agent.grpc.port` | `9090` | Agent gRPC 端口 |
| `agent.grpc.timeout-ms` | `4000` | 决策超时（毫秒），超时自动回退 |
| `poker.virtual-threads.enabled` | `false` | 为 `aiExecutor` / `ioExecutor` 启用 JDK 21 虚拟线程（ADR-008） |
| `poker.virtual-threads.ai-max-concurrency` | `64` | 虚拟线程 `aiExecutor` 的 `Semaphore` 并发上限（`<= 0` 表示无界，ADR-009） |
| `poker.virtual-threads.io-max-concurrency` | `64` | 虚拟线程 `ioExecutor` 的 `Semaphore` 并发上限（`<= 0` 表示无界，ADR-009） |
| `poker.ws.heartbeat-ms` | `5000` | STOMP 双向心跳间隔（毫秒） |
| `poker.room.disconnect-grace-ms` | `120000` | 断线保留座位宽限期（毫秒） |
| `poker.room.human-turn-timeout-ms` | `30000` | 在线正常回合与断线首轮超时（毫秒） |
| `poker.room.disconnected-turn-timeout-ms` | `10000` | 确认断线或连续挂机后的缩短回合超时（毫秒） |

可观测性端点（Actuator + Micrometer Prometheus，ADR-009）：`/actuator/health`、`/actuator/metrics`、`/actuator/prometheus`（建议仅内网访问，`poker-web/nginx.conf` 默认不对外代理 `/actuator/`）。

## gRPC 服务定义

```protobuf
service PokerAgent {
  rpc Register(RegisterRequest) returns (RegisterResponse);
  rpc MakeDecision(DecisionRequest) returns (ActionResponse);
  rpc Ping(PingRequest) returns (PingResponse);
}
```

## 端口一览

| 服务 | 端口 | 协议 |
|------|------|------|
| 前端 | 3000 | HTTP |
| 后端 | 8080 | HTTP / WebSocket (STOMP) |
| AI 代理 | 9090 | gRPC |

## 验证部署

### 检查 Agent 是否就绪

```bash
cd poker-agent
uv run python -c "
import asyncio, grpc
from poker_agent.grpc.generated import poker_agent_pb2 as pb2
from poker_agent.grpc.generated import poker_agent_pb2_grpc as pb2_grpc

async def check():
    channel = grpc.aio.insecure_channel('localhost:9090')
    stub = pb2_grpc.PokerAgentStub(channel)
    resp = await stub.Ping(pb2.PingRequest())
    print(f'Agent OK: {resp.success}, version={resp.server_version}')
    await channel.close()

asyncio.run(check())
"
```

### 完整对局测试

1. 打开 http://localhost:5173
2. 输入昵称进入大厅
3. 创建房间
4. 点击"添加 Bot"添加 AI 玩家
5. 点击"准备" -> "开始"
6. 观察 Bot 使用 Python Agent 做决策（查看后端日志）

## 标准开发与验证命令（Makefile）

项目所有测试、构建与联调入口均收束在根目录 [Makefile](Makefile) 中，并与 [.github/workflows/ci.yml](.github/workflows/ci.yml) 保持 100% 一致：

```bash
make help               # 查看全部标准命令
make check              # 全量 CI 等价验证（边界检查 + Java + Python + Web）
make check-boundaries   # 校验模块边界与单一 .proto 源
make test-java          # mvn verify -B
make test-python        # uv sync --extra dev + 生成 proto + pytest -v
make install-web        # npm ci（首次安装前端依赖）
make test-web           # npm run lint && npm run build
make docker-up          # docker compose up -d --build
make docker-smoke       # 四容器端到端探针（/health、:3000、gRPC Ping）
make docker-down        # docker compose down
```

更多模块边界规约与架构决策请见 [AGENTS.md](AGENTS.md) 和 [docs/adr/README.md](docs/adr/README.md)。

## API 文档

完整的 WebSocket API 参考请见 [docs/api/server-api.md](docs/api/server-api.md)。

## 开发路线图

### 近期 (P0)

- [x] Docker Compose 部署与健康检查（`/health` + `make docker-smoke`）
- [x] GitHub Actions CI 与统一 `Makefile` 入口（边界检查、Java、Python、前端 lint & build）
- [x] 前端国际化 (i18n)（zh-CN / zh-TW / en）
- [x] 玩家数据统计与档案系统（MongoDB + 500 手精确滑动窗口）
- [x] 游戏内提示系统（3 种查看模式 + 100vh 三段式驾驶舱常驻展示）
- [x] 服务端核心流程单元测试（筹码守恒、min-raise、防底牌泄露、房间生命周期、鉴权与回放存储）
- [x] `.env.example` 与统一单一 `.proto` 源治理

### 中期 (P1)

- [x] 轻量会话 Token 鉴权与前端无感续期（STOMP + REST）
- [x] 游戏回放查看器（REST API + 前端步进复盘 + 上帝/盲测双视角 + AI 教练点评）
- [x] 仅复盘可见的 AI 决策依据面板（局内零剧透、6 种战略意图、牌面与搜索因子、可展开完整推理与盲测自动隐藏）
- [x] 断网心跳感知与断线重连恢复（5s 双向心跳、120s 宽限期、30s→10s 断线/挂机超时、坐出与房主移交）
- [x] 游戏模式解耦（锦标赛淘汰制 / 经典模式）、全局零和账本与底层 WSOP 公平性规则（不完整全下加注锁定、顺时针余数筹码、可选前注）

### 长期 (P2)

- [x] 高级 Agent 策略 -- Monte Carlo、IS-MCTS、MCCFR GTO 蓝图与无头 `AgentArena` 评测平台
- [x] 技术栈升级（JDK 21 + Spring Boot 3.4 + `sealed Action` + 可选虚拟线程，ADR-008）
- [x] 轻量 Actor 并发模型落地（每房间虚拟线程队列 `VirtualThreadRoomActor`，ADR-010，[5 路压测对比](docs/benchmarks/actor-concurrency-comparison.md)）与可观测性接入（Actuator + Micrometer Prometheus + 虚拟线程 Semaphore 背压，ADR-009）

### 未来展望（To Be Continued）

- [ ] 多实例水平扩展 -- 突破单机内存 Actor 边界，探索分布式房间路由、会话粘性与故障恢复
- [ ] 更深入的德扑 AI 研究 -- 更大规模 CFR / 实时子博弈求解，以及基于精确 EV 分析的混合式 LLM 复盘教练

## 常见问题

**Q: Agent 启动报错 `ModuleNotFoundError: No module named 'poker_agent'`**
A: 确保在 `poker-agent` 目录下使用 `uv run python -m poker_agent.grpc.server` 启动，不要直接运行 `python server.py`。

**Q: Java 后端连接 Agent 超时**
A: 确认 Agent 已在 9090 端口启动。检查防火墙设置。超时后会自动回退到 `SimpleHoldemAgent`。

**Q: 前端无法连接后端**
A: 确认后端在 8080 端口运行。检查 WebSocket 连接地址配置。

## 开源协议

MIT
