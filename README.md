# Java_final_work

基于 LangChain4j 的个人 Java 考试复习助理。Vue 3 工作台提供多轮对话、计划预览和确认、课程资料、任务进度、剩余任务重排及本地日程。明确确认后，Spring Boot 后端通过工具落库并生成日程；启动时恢复正式计划和任务状态，并提醒逾期未完成任务。

## 本地运行

需要 JDK 17+、Maven 和 Node.js 20.19+（20.x）或 22.12+。本机使用 JDK 25.0.3、Maven 3.9.16 和 Node.js 22.18.0 验证，Java 源码按 Java 17 编译。以下命令在仓库根目录运行，将前端构建产物打包到可独立启动的 Spring Boot JAR。

```powershell
npm --prefix frontend ci
npm --prefix frontend run build
mvn -B -ntp -f backend/pom.xml -Pwith-frontend clean verify
java -jar backend/target/java-final-work-0.1.0.jar
```

打开 `http://127.0.0.1:8080/` 进入工作台。页面和 REST 同源，服务默认绑定本机回环地址。执行 `Invoke-RestMethod http://127.0.0.1:8080/api/health` 可检查服务、数据库和课程资料。自动化测试使用临时目录与模拟模型，常规回归无需联网请求模型。未配置模型时，生成、对话等需要模型的操作返回 `503 MODEL_UNAVAILABLE`，健康检查、资料、已有计划和日程仍可访问。

开发时分别运行后端和 Vite。Vite 默认将 `/api` 代理到 `http://127.0.0.1:8080`，后端使用其他端口时在启动 Vite 的终端设置 `STUDY_BACKEND_URL`。

```powershell
# 终端一
mvn -B -ntp -f backend/pom.xml spring-boot:run
# 终端二
npm --prefix frontend run dev
```

`frontend/src/api` 包装 HTTP 与错误，`src/types` 定义真实接口 DTO，`src/composables` 管理会话、正式计划、候选提案与任务状态，`src/components` 和 `src/views` 实现工作台。前端只访问 Java 的 `/api`，模型凭据由后端进程环境读取。

| 环境变量 | 默认值或用途 |
| --- | --- |
| `APP_MODEL_API_KEY` | 当前模型供应商的 API Key，仅从进程环境变量读取 |
| `DEEPSEEK_API_KEY` | 默认 DeepSeek 地址可使用此环境变量作为备用配置 |
| `APP_MODEL_BASE_URL` | `https://api.deepseek.com`。使用其他 OpenAI 兼容供应商时填其 API 基地址，例如 `https://api.openai.com/v1` |
| `APP_MODEL_NAME` | `deepseek-chat`。配置其他供应商时同步指定支持 Tool Calling 的模型 |
| `APP_MODEL_TIMEOUT` | `25s`，一次 HTTP 请求的超时设置 |
| `SERVER_ADDRESS` / `SERVER_PORT` | `127.0.0.1` / `8080` |
| `APP_DB_PATH` | `data/study.db` |
| `APP_MATERIALS_PATH` | `classpath:course-material.txt`，也可指定 UTF-8 文本文件 |
| `APP_SCHEDULE_PATH` | `data/schedule.txt` |
| `APP_OPERATIONS_PATH` | `data/operations.txt` |

相对路径以进程工作目录为准。数据库、日程与操作日志使用不同文件。课程资料每行按 `ref|章节|标题|摘要|正文` 编写，ref 唯一。运行记录放在被 Git 忽略的 `data/` 下。模型请求和响应日志在适配器中关闭。

### 豆包与真实联调

方舟文本模型使用独立的 Ark API Key。完成本轮预算确认后，在一个临时 PowerShell 会话中把凭据注入 `APP_MODEL_API_KEY`，然后指定方舟直连地址和模型。真实联调用例要求同一官方路由和模型。

```powershell
$env:APP_MODEL_BASE_URL = 'https://ark.cn-beijing.volces.com/api/v3'
$env:APP_MODEL_NAME = 'doubao-seed-2-1-lite-260915'
$arkInput = Read-Host '火山方舟文本 API Key' -AsSecureString
$env:APP_MODEL_API_KEY = [System.Net.NetworkCredential]::new('', $arkInput).Password
$env:JAVA_STUDY_ARK_LIVE = 'true'
try {
    mvn -B -ntp -f backend/pom.xml '-Dtest=ArkLiveStudyIT#executesPhaseOneAgainstArk' test
} finally {
    Remove-Item Env:APP_MODEL_API_KEY,Env:APP_MODEL_BASE_URL,Env:APP_MODEL_NAME,Env:JAVA_STUDY_ARK_LIVE -ErrorAction SilentlyContinue
    $arkInput.Dispose()
}
```

`ArkLiveStudyIT` 使用临时 SQLite 和文件目录，从会话创建走到重启和逾期提醒。完整流程最多发送 9 次模型请求，LangChain4j 不自动重试。测试记录请求数、响应数、工具调用、模型与 token 用量。方舟结构化请求使用 JSON Object 模式，确认请求注册 `writeSchedule` 工具。方舟请求将思考级别设为 `none`，控制推理用量。[火山方舟 Chat Completions API](https://www.volcengine.com/docs/82379/1494384)

如果验收执行到首次确认和一次任务完成后中断，JUnit 会保留隔离测试目录。可将 `JAVA_STUDY_ARK_RESUME_DIR` 指向该目录，显式执行 `mvn -B -ntp -f backend/pom.xml '-Dtest=ArkLiveStudyIT#resumesReplanFromConfirmedFixture' test`。续跑复制数据库与 TXT 文件并核对计划版本和完成记录，发送最多 3 次模型请求，覆盖重排预览、确认和重启。

## 业务流程

```mermaid
flowchart LR
    UI[Vue 工作台] --> REST[Spring Boot REST]
    REST --> Services[会话与计划服务]
    Services --> AI[LangChain4j 豆包适配]
    Services --> JDBC[JDBC / SQLite]
    AI --> Candidate[生成与校验候选提案]
    Candidate --> UI
    REST -->|明确确认| Grant[单次授权与版本校验]
    Grant -->|真实 Tool Calling| Tool[CalendarTool]
    Tool --> JDBC
    JDBC --> Files[日程 TXT 投影]
    JDBC --> Reminders[进度和逾期提醒]
```

1. `AssistantService` 用 LangChain4j 的结构化 DTO 提取意图与约束。进程内窗口记忆按会话隔离，SQLite 保存业务上下文。日期使用 `Asia/Shanghai` 业务时钟，考试当天不排任务。结构化请求缺少目标或考试日时返回校验错误，多轮对话会追问。
2. `PlanService` 和 `ReplanService` 将约束、有效 task ID 及课程资料交给模型。Java 校验出处、日期、分钟及冻结的完成记录，候选方案写入 `proposals`。初次安排分配稳定 UUID，修改保留原任务 ID。重排只允许移动现有未完成任务的日期。若今日已完成时长超过新额度，预览显示冲突提示，只有明确确认才应用方案。
3. 确认接口核验会话和待确认版本，绑定 60 秒的一次性授权。LangChain4j 在确认请求中注册 `CalendarTool.writeSchedule`，工具参数只有提案 ID。工具验证授权后通过同一 JDBC 事务写入计划、任务和提案状态。计划更新、重排及任务完成都会递增 `version`，旧提案返回 `409 STALE_PROPOSAL`。
4. `CalendarFileService` 从 SQLite 完整重建 UTF-8 日程，写临时文件后替换。`scheduleSynced=false` 时，确认或完成结果仍反映已提交的数据库状态，可调用同步接口恢复。启动时重试日程投影并逐项提醒逾期任务。当日未完成任务不计逾期。

### 数据库与文件

| 位置 | 保存内容 |
| --- | --- |
| `plans` | 已确认计划的约束、版本和时间戳 |
| `tasks` | 关联计划的稳定任务 ID、日期、时长、出处和完成时间 |
| `proposals` | CREATE、UPDATE、REPLAN 候选、基准版本与处理状态 |
| `chat_sessions` | 对话已收集的约束、最近关联的计划和提案 |
| `schedule.txt` | 由正式计划生成的 TSV，包含 planId、taskId、标题、日期、分钟、出处、状态 |
| `operations.txt` | 追加时间、业务操作、结果、实体 ID 和简要状态 |

`schema.sql` 在空目录启动时建表。连接启用 SQLite 外键与 5 秒 busy timeout，业务更新使用 PreparedStatement 和 JDBC 事务。进度的 `completionRate` 为 0–1，零任务返回 0。

## HTTP API

成功响应为 `{"data":...}`，错误响应含 `code`、`message`、`details`。JSON 字段使用 camelCase，业务日期以 YYYY-MM-DD 表示。修改目标需要澄清时返回 `data.kind=QUESTION`，校验失败返回 `400 VALIDATION_FAILED`。模型超时或限流返回 `503 MODEL_UNAVAILABLE`，空响应、无效 JSON 或确认时模型跳过工具返回 `502 MODEL_ERROR`。HTTP 200 的确认结果使用 `status` 与 `scheduleSynced` 分别表示落库与文件同步结果。

| Method | Path | 用途 |
| --- | --- | --- |
| GET | `/api/health` | 应用、SQLite 与课程资料状态 |
| GET | `/api/materials` | 知识点 ref、章节、标题和摘要 |
| GET | `/api/materials/{ref}` | 查询知识点正文 |
| POST | `/api/chat/sessions` | 创建会话 |
| POST | `/api/chat` | 多轮约束收集、生成、修改、重排或查询 |
| POST | `/api/plans/drafts` | 根据结构化约束生成 CREATE 提案 |
| GET | `/api/plans` | 已确认计划列表 |
| GET | `/api/plans/{id}` | 已确认计划及任务 |
| POST | `/api/plans/{id}/modify` | 以自然语言生成 UPDATE 提案 |
| GET | `/api/proposals/{id}` | 提案状态及修改差异 |
| POST | `/api/proposals/{id}/modify` | 修改待确认提案 |
| POST | `/api/proposals/{id}/confirm` | 明确确认，由工具落库 |
| POST | `/api/proposals/{id}/reject` | 拒绝待确认提案 |
| GET | `/api/plans/{id}/tasks?status=&overdue=` | 可选按状态及是否逾期过滤 |
| PATCH | `/api/tasks/{id}/complete` | 幂等标记任务完成 |
| GET | `/api/plans/{id}/progress` | 完成、未完成、逾期和完成率 |
| GET | `/api/reminders/overdue` | 逾期未完成任务 |
| POST | `/api/plans/{id}/replan` | 预览剩余任务重排与差异 |
| GET | `/api/schedule` | 返回正式日程内容和同步状态 |
| POST | `/api/schedule/sync` | 重试同步已确认日程 |

| 用途 | 请求参数 | 主要响应字段 |
| --- | --- | --- |
| 创建会话、对话 | 创建无需请求体；对话为 `{sessionId,message,planId?}` | `sessionId`；`kind,message,missingFields?,proposal?,plan?,progress?` |
| 结构化草稿 | `{sessionId,constraints:{goal,startDate,examDate,weekdayMinutes,weekendMinutes,preferences?}}` | `id,proposalId,planId,baseVersion,kind,status,candidate,tasks,summary,changes,beforeSummary,afterSummary,validation` |
| 修改、重排 | 修改为 `{sessionId,instruction}`；重排支持 `{sessionId,instruction?,availability?:{weekdayMinutes,weekendMinutes}}` | 提案；修改需要澄清时返回 `kind: QUESTION` |
| 确认、拒绝 | 确认为 `{sessionId,confirmed:true,baseVersion?}`；拒绝为 `{sessionId}` | 确认返回 `proposalId,status,alreadyApplied,plan,scheduleSynced,message`；拒绝返回提案 |
| 计划、任务 | 路径参数是计划或任务 ID；任务查询支持 `status`、`overdue`，工作台按日期进一步筛选 | 计划含约束、`version,tasks`；任务含 `id,planId,title,date,estimatedMinutes,sourceRef,status,completedAt,overdue` |
| 完成、进度 | 完成无需请求体 | `task,planVersion,alreadyCompleted,scheduleSynced,message`；进度含 `total,completed,pending,overdue,completionRate` |
| 日程、资料 | 日程同步无需请求体；知识点详情使用 `ref` | 日程为 `content,synced,message`；知识点为 `ref,chapter,title,summary,content`，列表省略正文 |

对话枚举为 `QUESTION / PROPOSAL / PLAN / PROGRESS / MESSAGE`。任务状态为 `PENDING / COMPLETED`，逾期通过 `overdue` 计算。提案类型为 `CREATE / UPDATE / REPLAN`，状态为 `PENDING / APPLIED / REJECTED / SUPERSEDED`，差异类型为 `ADDED / REMOVED / UPDATED`。常见错误为 HTTP 400 `INVALID_INPUT / VALIDATION_FAILED / CLARIFICATION_NEEDED`、404 `NOT_FOUND`、409 `STALE_PROPOSAL / INVALID_STATE`、502 `MODEL_ERROR`、503 `MODEL_UNAVAILABLE` 和 500 `INTERNAL_ERROR`。日程文件错误通过成功响应内的同步字段表达，因为 SQLite 业务事务可能已经提交。

### 请求与响应示例

健康检查与会话创建可直接执行。对话、生成草稿和首次确认需要配置模型。示例日期根据业务日期生成。

```powershell
$api = 'http://127.0.0.1:8080/api'
function Post-StudyJson($path, $body) {
    Invoke-RestMethod -Method Post -Uri "$api$path" -ContentType 'application/json' -Body (
        [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Depth 8))
    )
}

Invoke-RestMethod "$api/health"
$sessionId = (Invoke-RestMethod -Method Post "$api/chat/sessions").data.sessionId
# 对话示例
Post-StudyJson '/chat' @{sessionId=$sessionId; message='下周考 Java，工作日每天只有45分钟'}

# 也可直接提供结构化约束
$today = [TimeZoneInfo]::ConvertTimeBySystemTimeZoneId([DateTimeOffset]::UtcNow, 'China Standard Time').Date
$draft = (Post-StudyJson '/plans/drafts' @{
    sessionId=$sessionId
    constraints=@{
        goal='复习 Java 集合与并发'
        startDate=$today.ToString('yyyy-MM-dd')
        examDate=$today.AddDays(8).ToString('yyyy-MM-dd')
        weekdayMinutes=45
        weekendMinutes=60
        preferences=@('多做练习')
    }
}).data
Invoke-RestMethod "$api/proposals/$($draft.proposalId)"

# 查看方案并决定确认后，再执行
$result = (Post-StudyJson "/proposals/$($draft.proposalId)/confirm" @{
    sessionId=$sessionId; confirmed=$true
}).data
$result | Select-Object status,scheduleSynced,message
Invoke-RestMethod "$api/plans/$($result.plan.id)/progress"
```

缺信息的对话返回示例：

```json
{"data":{"kind":"QUESTION","message":"请补充具体考试日期、周末可用时间。","missingFields":["examDate","weekendMinutes"]}}
```

重排请求体示例：

```json
{"sessionId":"调用创建会话接口取得的 ID","instruction":"优先安排逾期任务","availability":{"weekdayMinutes":30,"weekendMinutes":60}}
```

重排响应的 `data` 含 `proposalId`、`baseVersion`、`changes`、`beforeSummary`、`afterSummary`、`validation`。检查差异和提示后可以沿用确认接口并带上 `baseVersion`。

```json
{"data":{"total":4,"completed":2,"pending":2,"overdue":1,"completionRate":0.5}}
```

旧版本确认失败示例：

```json
{"code":"STALE_PROPOSAL","message":"计划版本已变化，请重新预览","details":{}}
```

## 工作台演示

1. 启动包含前端的 JAR，打开首页并检查「服务在线」。新建会话，发送「下周考 Java，工作日每天只有45分钟」，再按追问补充明确的考试日和周末额度。
2. 在候选方案里打开一个资料出处，查看每日用时。使用「修改方案」描述要移到哪一天，查看日期差异，再点击「确认方案」。正式计划及本地日程随确认结果更新。
3. 完成一项任务并查看进度。点击「重新安排剩余任务」，输入新的可用分钟或调整要求，核对完成项锁定及日期差异，再确认重排。
4. 重启同一个 JAR，保留原 SQLite 与文件路径。重新打开工作台，核对完成状态、本地日程与逾期提醒。

测试记录、真实界面截图、脱敏日志及复验命令见 [整体验收材料](docs/acceptance/README.md)。

## 阶段一后端验证

- `PhaseOneIntegrationTest` 使用固定上海时区时钟、隔离的 SQLite 和模拟 ChatModel，覆盖三个指定案例、剩余任务重排、确认权限与幂等、坏 JSON、超时与限流映射、文件恢复、外键和事务回滚。
- `ModelHttpIntegrationTest` 用回环地址模拟 OpenAI 兼容 API，实际使用 LangChain4j HTTP 客户端收发结构化输出和工具消息，校验 SQLite 落库及日程同步。
- 2026-12-14 直连方舟 `doubao-seed-2-1-lite-260915` 完成真实联调。执行覆盖多轮追问、生成、自然语言修改、两次真实 `writeSchedule`、SQLite 及日程同步、标记完成、重排和重启提醒。最后一段在原隔离数据库的版本 2 检查点上续跑，通过后恢复版本 3。三段联调共 13 次请求，方舟返回用量合计为输入 14,637 tokens、输出 2,130 tokens。
