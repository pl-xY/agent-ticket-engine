# Agent 工单执行引擎

一个用 LLM 理解用户诉求、通过 Tool 操作工单业务，并保证**执行可恢复、写入不重复、操作不越权、全程可追溯**的 Java Agent 服务。

它不是为了"再做一个 RAG 问答平台"，而是聚焦 Agent 落地时最容易被忽略的工程问题：**工具已经产生副作用，但执行状态还没落库时进程挂了，怎么办？**

---

## 1. 核心设计

| 问题 | 做法 |
|---|---|
| 重复建单 | `ticket.idempotency_key UNIQUE` + 幂等键由执行引擎注入，模型无法篡改 |
| 崩溃恢复 | 调用 Tool **之前**先把 `agent_step` 写成 `RUNNING` 并提交，恢复时用幂等键反查业务表 |
| 无法确认副作用 | `UNKNOWN` 状态转人工，禁止自动重试 |
| 并发恢复 | `acquireForRecovery` 带版本条件接管 run，同一版本只有一个实例能接管，未实现租约隔离 |
| 越权 | 身份只来自服务端上下文，Tool 不接受模型传入的 `userId` |
| 审计 | 业务过程写 `ticket_log`，Agent 执行过程写 `agent_step`，两张表职责分离 |
| 请求级幂等 | `POST /api/agent/runs` 支持 `Idempotency-Key`：同用户同 key 复用已有 run 并重放 `final_answer`，客户端重试不会重复建单 |
| 预算与超时 | Token 预算、run 截止时间、工具执行超时、单用户并发 run 上限由执行器及仓储共同检查 |
| 工具对账抽象 | 恢复服务不依赖任何业务表，由 `Tool.reconcile()` 声明对账能力；不支持对账且不可安全重试的工具标记 `UNKNOWN` 转人工 |
| 降级 | 无 LLM key 用规则决策器，无 embedding key 用哈希向量，链路始终可跑 |

---

## 2. 技术栈

- Java 17 / Spring Boot 3.5.16
- LangChain4j 1.24.0（原生 function calling + token usage 统计）
- PostgreSQL 16 + pgvector
- JdbcTemplate + Flyway（显式 SQL，便于讲清乐观锁与条件更新）
- 原生 HTML/CSS/JS（无前端构建步骤）
- JUnit 5 + AssertJ + Testcontainers

---

## 3. 架构

```mermaid
flowchart LR
    UI["静态页面<br/>对话 + Trace"] -->|"X-User-Id"| API["Spring Boot API"]

    API --> Agent["AgentExecutor<br/>执行循环"]
    Agent --> Decider["AgentDecider"]
    Decider --> LLM["LLM<br/>或规则降级"]
    Agent --> Registry["ToolRegistry"]
    Agent --> RunRepo["AgentRunRepository"]
    Agent --> StepRepo["AgentStepRepository"]

    Registry --> CreateTool["createTicket"]
    Registry --> QueryTool["getMyTickets"]
    Registry --> KnowledgeTool["knowledgeSearch"]

    CreateTool --> TicketSvc["TicketService<br/>状态机 + 幂等 + 日志"]
    QueryTool --> TicketSvc
    TicketSvc --> TicketRepo["TicketRepository"]

    KnowledgeTool --> KnowledgeSvc["KnowledgeService"]
    KnowledgeSvc --> Embed["EmbeddingProvider<br/>OpenAI / 哈希降级"]
    KnowledgeSvc --> KnowledgeRepo["KnowledgeRepository"]

    Recovery["AgentRecoveryService"] --> RunRepo
    Recovery --> StepRepo
    Recovery --> TicketRepo
    Recovery --> Agent
    Scheduler["RecoveryScheduler<br/>每 30s 扫描"] --> Recovery

    RunRepo --> PG[("PostgreSQL<br/>+ pgvector")]
    StepRepo --> PG
    TicketRepo --> PG
    KnowledgeRepo --> PG
```

---

### 建单与恢复边界

一次请求最多处理一个建单操作。规则决策器和执行器都检查用户原话，明确报修优先于排查关键词，否定、咨询等表达保守处理。中文规则仍可能误判，涉及高风险写入时需要独立确认。

建单工具成功后直接用返回的单号生成回执，不再调用模型总结。后台扫描默认等待 300 秒，超过默认 120 秒执行期限后仍能核实已提交工单并重放回执。过期未命中的建单转人工，不会自动补建。模型请求仍受独立客户端超时限制，token 按响应记账，不能保证实际费用不超额。

同一用户的活跃数检查与插入在同一个短事务中完成。同键竞争优先返回原任务，不同键超过上限返回 429。页面内相同用户重发未获响应的同一消息沿用请求键，刷新后不保留。

## 4. 崩溃恢复时序

这是整个项目最值得讲的一段：**Tool 已经写库，step 还没标记成功，进程挂了。**

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant E as AgentExecutor
    participant S as AgentStepRepository
    participant T as createTicket
    participant DB as PostgreSQL
    participant F as FaultInjection
    participant R as AgentRecoveryService

    U->>E: "帮我提交一张网络故障工单"
    E->>S: insertDecision(SUCCEEDED)
    E->>S: insertToolRunning(status=RUNNING, key=runId:2)
    S->>DB: 提交 RUNNING + 幂等键
    E->>T: execute(key)
    T->>DB: INSERT ticket ON CONFLICT (idempotency_key) DO NOTHING
    DB-->>T: ticket id
    E->>F: consumeCrash() == true
    Note over E: 不调用 markSucceeded，模拟进程崩溃
    Note over DB: run=RUNNING，step=RUNNING，ticket 已存在

    R->>DB: acquireForRecovery(runId, version)
    R->>S: findByRun → 找到 RUNNING 的 TOOL
    R->>DB: SELECT ticket WHERE idempotency_key = 'runId:2'
    DB-->>R: 已存在
    R->>S: markSucceeded(reconciled=true)
    R->>E: resume(runId)
    E->>E: 从已确认的 ticketNo 生成回执
    E->>DB: run=SUCCEEDED
```

关键点：**`RUNNING` 必须在调用 Tool 之前提交**。否则数据库里根本看不到"开始执行"的记录，恢复机制无从下手。

---

## 5. 目录结构

```
agent-ticket-engine/
├── pom.xml
├── src/main/java/com/agentticket/
│   ├── AgentTicketApplication.java
│   ├── common/
│   │   ├── enums/               # TicketStatus / RunStatus / StepStatus / StepType ...
│   │   ├── exception/
│   │   └── security/            # CurrentUser / UserLookup / 拦截器
│   ├── domain/
│   │   ├── ticket/              # Ticket / TicketRepository / TicketService / 状态机
│   │   ├── agent/               # AgentExecutor / AgentDecider / StepRecoveryDecision ...
│   │   ├── knowledge/           # 切分 / embedding / 入库 / 检索
│   │   └── eval/                # 评测用例加载与报告
│   ├── agent/
│   │   ├── tool/                # Tool 抽象与三个实现
│   │   └── recovery/            # 恢复服务 / 调度器 / 故障注入
│   └── web/                     # Controller / 全局异常
├── src/main/resources/
│   ├── application.yml
│   ├── static/                  # 前端页面
│   ├── eval/cases.jsonl         # 30 条评测用例
│   └── db/migration/            # V1 schema + V2 seed + V3 请求级幂等与最终回答
└── src/test/java/               # 单元测试 + 恢复集成测试（Testcontainers）
```

---

## 6. 快速开始

### 6.1 启动数据库

```bash
docker run -d --name agent-ticket-pg -p 5432:5432 \
  -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=agent_ticket \
  pgvector/pgvector:pg16
```

### 6.2 启动应用

```bash
cd agent-ticket-engine
mvn spring-boot:run
```

Flyway 会自动执行 `V1__init_schema.sql`、`V2__seed_data.sql` 和 `V3__request_idempotency_and_answer.sql`。

也可以一条命令起全套（应用 + pgvector）：

```bash
docker compose up --build
```

### 6.3 打开页面

访问 <http://localhost:8080/>。

- 身份选择 `alice`（普通员工）或 `bob`（IT 支持）；
- 输入「帮我提交一张网络故障工单」；
- 右侧 Trace 会展示每一步的决策、工具、耗时和幂等键。

### 6.4 可选：配置真实模型

```bash
export LLM_API_KEY=sk-xxx
export LLM_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode/v1
export LLM_MODEL=qwen-plus

export EMBEDDING_API_KEY=sk-xxx
export EMBEDDING_MODEL=text-embedding-v3
```

不配置也能跑：会自动降级为规则决策器和哈希向量。

---

## 7. 主要接口

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/agent/runs` | 发起一次 Agent 执行；可选 `Idempotency-Key` 请求头做请求级幂等 |
| GET | `/api/agent/runs/{id}` | 查看 run 与全部步骤 |
| POST | `/api/tickets` | 手动建单（需 `Idempotency-Key`） |
| GET | `/api/tickets/mine` | 查询自己的工单 |
| POST | `/api/tickets/{id}/transitions` | 推进工单状态 |
| POST | `/api/knowledge/docs` | 知识库入库 |
| POST | `/api/knowledge/search` | 知识库检索 |
| GET | `/api/eval/run` | 跑评测并返回报告 |
| POST | `/internal/debug/faults/crash-after-tool` | 注入崩溃 |
| POST | `/internal/debug/recover/{runId}` | 手动恢复 |

所有 `/api/**` 请求都需要 `X-User-Id` 请求头（演示用，生产应替换为 JWT）。

---

## 8. 评测

### 8.1 决策与知识库

```bash
GET /api/eval/run
```

或用测试直接跑：

```bash
mvn test -Dtest=DecisionEvalTest
```

当前 30 条用例覆盖四类：

| 类别 | 数量 | 期望 |
|---|---|---|
| knowledge | 10 | `knowledgeSearch` |
| query | 6 | `getMyTickets` |
| create | 8 | `createTicket` |
| finish | 6 | 直接结束 |

阈值：工具选择准确率 ≥ 95%，意图准确率 ≥ 95%。

### 8.2 知识库命中率

```bash
# 需要 Docker 启动后才能跑
mvn test -Dtest=KnowledgeEvalTest
```

评测会先幂等入库一份 fixture，再对 knowledge 类用例检索 top5，判断是否包含期望关键词。阈值 70%（降级哈希向量不具备语义能力）。

### 8.3 恢复成功率

```bash
mvn test -Dtest=RecoveryEvalTest
```

三个场景：

1. 工具写库后崩溃 → 对账 → 不重复建单；
2. 连续恢复两次 → 幂等；
3. 对账发现无副作用 → 用同一幂等键重试。

成功率要求 100%。

> Testcontainers 相关测试在 Docker 不可用时会自动跳过。

### 8.4 不依赖 Docker 的单元测试

`mvn test` 包含非容器测试和 PostgreSQL 集成测试。无 Docker 时容器用例会跳过，请核对 Surefire 报告。新增覆盖：

- `LlmAgentDeciderTest`：stub ChatModel 验证原生 function calling 解析、工具定义下发、历史消息重建、token 统计与各类降级；
- `AgentExecutorGuardTest`：Mockito 验证 Token 预算、截止时间、工具超时转人工、并发 run 上限、请求级幂等重放与 `final_answer` 持久化；
- `RecoveryProtocolTest`：验证对账命中 / 对账未命中重试 / 只读工具重试 / 不支持对账转人工 / 接管失败跳过；
- 其余为状态机、切分器、哈希向量与规则决策评测。

---

## 9. 设计取舍（面试可直接讲）

1. **为什么不用 `langchain4j-agentic`**
   它仍是 beta，且会把执行状态藏在框架内部。这个项目的核心是"执行状态可持久化、可恢复"，自己实现状态机比依赖实验性模块更可控。

2. **为什么用 JdbcTemplate 而不是 JPA**
   恢复协议依赖显式的条件更新（`WHERE version = ?`）和 `ON CONFLICT` 语义。写 SQL 比让 ORM 生成更透明，也更容易在面试里讲清楚。

3. **为什么审计和业务日志分开**
   `ticket_log` 回答"工单发生了什么"，`agent_step` 回答"Agent 怎么想的、调了什么工具"。混在一起会导致两边都查不清。

4. **为什么只存 decision_summary，不存完整 Thought**
   完整推理文本可能包含敏感信息、长度不可控，而且 function calling 模式下模型本来就不返回显式 Thought。存结构化决策摘要就够审计和回放。

5. **为什么不做多 Agent**
   在当前场景里，单 Agent + 工具调用已经覆盖 90% 任务。多 Agent 会带来 2–3 倍延迟和调试成本，收益不抵成本。代码里保留了 `AgentDecider` 接口作为扩展点。

6. **为什么用 pgvector 而不是 Milvus**
   数据量小，少一个运维组件更重要。检索层通过 `KnowledgeRepository` 隔离，未来换向量库不影响业务代码。

7. **为什么用原生 function calling 而不是让模型输出 JSON 文本**
   工具定义通过 `toolSpecifications` 下发，模型返回结构化的 `toolExecutionRequests`，参数不再依赖正则截取；同时能拿到 `tokenUsage` 做预算控制。解析失败、未知工具、空响应仍返回 `ERROR` 并结束为 FAILED，循环一定停得下来。

8. **为什么恢复服务不直接查 ticket 表**
   早期版本在 `AgentRecoveryService` 里硬编码了 `TicketRepository`，新增任何有副作用的工具都要改恢复流程。现在由 `Tool` 自己声明 `supportsReconciliation()` / `reconcile(key)` / `safeToRetry()`：建单工具按幂等键反查工单，只读工具直接重试，两者都不是则标记 `UNKNOWN` 转人工。恢复协议对所有工具统一。

---

## 10. 面试问答清单

### Q1：为什么不让 Agent 直接连数据库？

Agent 只是编排入口，不是数据访问层。权限校验、事务边界、幂等、审计都必须落在 Service/Repository，模型只能"请求调用工具"，不能决定 SQL。否则一个提示词注入就能让 Agent 删表。

### Q2：为什么调用 Tool 之前就要写 RUNNING？

因为崩溃可能发生在"工具执行成功"和"状态更新"之间。如果先执行后记录，进程挂了以后数据库里没有任何痕迹，恢复时就不知道这个工具到底执行过没有。先写 RUNNING 并提交，才能留下"可能已产生副作用"的证据。

### Q3：幂等键怎么设计？Redis 和数据库谁兜底？

分两层：

1. **请求级**：`POST /api/agent/runs` 支持 `Idempotency-Key` 请求头。`agent_run` 上的唯一索引 `(user_id, request_key)` 保证同一用户同一 key 只创建一个 run；重复提交直接重放该 run 的 `final_answer`，不再调用模型和工具。这解决"客户端超时重试导致重复建单"。
2. **步骤级**：`runId:stepNo` 在 TOOL step 创建时固化，重试时复用。最终保证是数据库唯一约束 `ticket.idempotency_key UNIQUE`。

Redis `SETNX` 只能做快速拦截，正确性最终由数据库唯一约束兜底；Redis 失效、进程重启都不影响结果。

### Q4：恢复时怎么判断副作用是否已经发生？

用幂等键反查业务表。查到工单 → 说明上次已经写成功，直接回填 observation 并标记 SUCCEEDED；本地查询未命中且期限未过时用同一个 key 重试，过期未命中转人工。对不支持幂等键的外部工具，只能标记 UNKNOWN 转人工。

### Q5：UNKNOWN 为什么不能自动重试？

UNKNOWN 表示"无法确认副作用是否发生"，例如外部 API 超时、没有幂等键。自动重试可能导致重复扣款、重复下单。这种状态必须人工介入，或者由业务方提供对账接口。

### Q6：为什么 AgentExecutor 不能整体加 `@Transactional`？

如果整个执行循环在一个事务里，`RUNNING` 状态不会提前提交。进程崩溃后事务回滚，数据库里看不到"开始执行"的记录，恢复机制直接失效。所以每个 Repository 方法独立提交，这是有意为之。

### Q7：恢复时怎么防止两个实例同时接管同一个 run？

`acquireForRecovery` 是一条带版本条件的 UPDATE：`WHERE id=? AND status='RUNNING' AND version=?`。读取同一版本时只有一个实例能更新成功。后续读取新版本的实例仍可能再次接管。

### Q8：Agent 循环怎么保证一定停得下来？

`AgentExecutor.runLoop` 里强制执行的约束：

1. **最大步数**：`max-steps`，超出以 `FAILED` 收尾；
2. **run 截止时间**：创建 run 时写入 `deadline`，每轮决策前后检查，超时 `FAILED`；
3. **Token 预算**：每次决策把 `tokenUsage` 累加到 `agent_run.total_tokens`，超过 `token_budget` 立即停止，不再执行工具；
4. **工具超时**：`toolTimeoutSeconds` 用独立线程池 + `Future.get(timeout)` 约束，超时按协议标记 step `UNKNOWN`、run `WAITING_APPROVAL`，不自动重试；
5. **单用户并发 run 上限**：`max-active-runs-per-user`，超出返回 429；
6. **决策降级**：模型异常、空响应、未知工具返回 `ERROR` 并结束为 FAILED。

任何一条触发都必须能收尾。

### Q9：怎么防止 Agent 越权？

`CurrentUser` 只从服务端请求上下文构造，`ToolContext` 由执行引擎注入，Tool 不接受模型传入的 `userId`。查询类 Tool 直接用 `context.user().id()`，模型无法伪造。

### Q10：为什么审计和业务日志要分开？

`ticket_log` 是业务事实（谁把工单从什么状态改到什么状态），`agent_step` 是执行事实（模型选了什么工具、参数是什么、耗时多少、幂等键是什么）。两者的生命周期、查询主体和保留策略都不同。

### Q11：为什么用 `parent_step_id` 而不是拆两张审计表？

一次 DECISION 可能触发多个 TOOL。用 `parent_step_id` 把 TOOL 挂在 DECISION 下面，一张表就能表达层级关系，同时保留 `step_type` 区分。拆两张表会带来额外 JOIN 和一致性负担。

### Q12：RAG 效果不好，你怎么定位？

按环节拆：切分是否把语义切断、召回 topK 是否包含正确片段、相似度阈值是否合理、prompt 是否把检索结果用对。先看 `knowledgeSearch` 的 observation 里的 chunks 和 similarity，再决定改哪一层，不盲目换模型。

### Q13：怎么测试一个输出不确定的 Agent？

分三层：
1. 决策层用固定用例测工具选择，不执行工具；
2. 工具层用单元测试，mock LLM；
3. 执行层用故障注入 + Testcontainers 测恢复，断言数据库最终状态而不是模型文本。

### Q14：为什么无 key 时用规则决策器？

为了可测试、可演示。执行引擎、状态机、幂等、恢复都不依赖模型。规则决策器让整条链路在离线环境也能跑通，生产切 LLM 时执行引擎完全不变。

### Q15：为什么知识库用哈希向量降级？

没有 embedding key 时，哈希向量能让入库、检索、评测链路完整跑通。它不是语义检索，效果有限，所以评测阈值只要求 70%。面试时主动说明这是降级实现，比假装它是语义检索更可信。

### Q16：这个项目最大的难点是什么？

不是接模型，而是"崩溃窗口"的一致性：工具已经产生副作用，但执行状态还没落库。解决它需要同时设计好幂等键、状态机、恢复对账和并发接管，任何一环缺失都会导致重复写入或状态不一致。

### Q17：如果 QPS 上来，哪里先成为瓶颈？

先是同步的 LLM 调用和 embedding 调用（延迟高），然后是数据库的向量检索。优化顺序：Agent 执行改异步 + SSE、知识库入库改消息队列、向量检索加 HNSW 索引、热点工单查询加缓存。

### Q18：为什么工单状态用 VARCHAR 而不是 PostgreSQL ENUM？

VARCHAR + 应用层状态机更容易演进。PG ENUM 增加枚举值需要 DDL，且跨库迁移麻烦。状态合法性由 `TicketStateMachine` 保证，数据库只存值。

### Q19：这个项目有哪些已知限制？

身份是 header 模拟而非 JWT；Agent 执行是同步的，没有 SSE；`sessionId` 只落库，暂无跨 run 的会话记忆；知识库规模小，默认哈希向量；没有多租户；`/internal/**` 未鉴权；恢复调度有 5 分钟无进展窗口；工具超时通过中断实现，不保证立即终止阻塞中的 JDBC 调用（超时后按 `UNKNOWN` 转人工）。这些都写在 README 里，不藏着。

### Q20：你从这个项目学到了什么？

Agent 的可靠性不取决于模型多强，而取决于"工具调用"和"状态持久化"之间的边界设计。把副作用、幂等键、恢复对账想清楚，比堆功能更能体现后端工程能力。

---

## 11. 已知限制

- 身份认证是 `X-User-Id` 演示实现，生产需替换为 JWT/SSO；
- Agent 执行是同步的，没有流式输出；`sessionId` 只落库，暂无跨 run 的会话记忆；
- 知识库入库是同步的，大文件会阻塞请求；
- 默认使用哈希向量降级，语义检索能力有限；
- `/internal/debug/**` 仅用于演示，部署前必须关闭或加鉴权；
- 恢复调度默认只处理 5 分钟无进展的 run（按 `created_at` 与最近 step `started_at` 的较大值判断），避免误接管正在执行的 run；
- 工具超时通过 `Future.cancel(true)` 中断实现，不保证立即终止阻塞中的 JDBC 调用；超时后 step 标记 `UNKNOWN`、run 转 `WAITING_APPROVAL`，不会自动重试；
- 单用户准入依赖 PostgreSQL 用户行锁，所有新建 run 的入口都应经过该短事务；
- `max-tool-calls-per-decision` 目前为预留配置：单次决策只执行模型返回的第一个工具调用。

---

## 12. 后续可以做什么

- Agent 执行异步化 + SSE 流式输出；
- 知识库入库走消息队列，支持大文件与失败重试；
- 多租户与配额；
- 向量检索加 HNSW 索引并做压测；
- HITL 审批：高风险工具执行前挂起等待人工确认。