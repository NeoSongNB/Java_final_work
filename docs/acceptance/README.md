# Java 复习助理验收记录

验收日期为 2026-12-14。后端按 Java 17 编译，实测使用 JDK 25.0.3、Maven 3.9.16、Spring Boot 3.5.11、LangChain4j 1.0.1、SQLite JDBC 3.50.3.0。前端使用 Node.js 22.18.0、Vue 3.5.47、TypeScript 5.9.3、Vite 8.4.2。浏览器使用 Playwright 控制 Chromium。

## 真实浏览器截图

| 场景 | 截图 |
| --- | --- |
| 豆包生成后的计划修改、差异和待确认任务 | [查看截图](images/live-proposal.png) |
| 豆包重排的前后日期对比与已完成任务锁定 | [查看截图](images/live-replan.png) |
| 豆包确认后的正式计划与进度 | [查看截图](images/live-workspace.png) |
| 移动端筛选、逾期与状态显示，使用本地模拟模型 | [查看截图](images/mobile.png) |

[脱敏操作日志](operations-sample.txt)来自真实演示的隔离应用。时间戳使用验收时钟，实体 UUID 已替换为占位符。

## 后端核验

| 要求 | 代码与验证结论 |
| --- | --- |
| 模型、结构化输出与多轮 | `LangChainModelClient` 处理路由、生成、修改与重排。方舟 JSON Object 和 LangChain4j DTO 经 Java 校验后才进入提案。会话持久化保存已收集约束，内存记录按会话隔离。 |
| SQLite 与文件 | `Database` 每连接启用外键，Repository 使用 PreparedStatement，多项业务状态更新通过同一事务。核对 SQLite 与日程 TSV 的任务字段一致。 |
| 资料与计划约束 | `CourseMaterialService` 读取 UTF-8 资料，`PlanValidator` 校验出处、日期、每日额度与任务 ID。资料出错、容量不足与越界不会写正式计划。 |
| 提案确认和工具调用 | `ProposalService` 校验会话、状态及版本，`CalendarTool` 要求一次性确认授权。真实豆包实际调用两次 `writeSchedule`。候选方案、拒绝和重复确认均通过验证。 |
| 进度、重排和提醒 | `TaskService` 幂等完成任务并递增版本，`ReplanService` 只调整剩余任务。旧版提案返回 409，完成记录冻结，逾期条件为未完成且任务日期早于当天。 |
| 投影和异常 | `CalendarFileService` 通过临时文件替换同步 TXT。验证数据库已提交但文件同步失败时的明确反馈、手动重试和启动恢复。 |

## 验证结果

| 场景 | 结果 |
| --- | --- |
| 后端全量回归 | `mvn -B -ntp -f backend/pom.xml -Pwith-frontend clean verify` 成功，11 项通过，失败、错误、跳过均为 0。 |
| 前端类型检查、生产构建与依赖检查 | `npm --prefix frontend run build` 通过类型检查与构建，`npm --prefix frontend audit` 报告 0 项已知漏洞。 |
| 本地模型模拟与真实后端 | 验证对话各类响应、条件生成、资料搜索、正式计划修改、提案修改与拒绝、进度与日期筛选，以及网络或模型失败后的重试。 |
| 本地故障隔离场景 | 两次快速点击只发送一次确认。全零容量清楚提示，其他请求完成任务后旧提案返回 409，可由当前版本重新生成。确认成功仍可显示文件同步失败，重试后 SQLite 和 TXT 再次一致。 |
| 真实豆包浏览器流程 | 新建会话、追问、生成、对话修改、确认、完成任务、预览重排及二次确认。首次确认后，课程资料测试定位器匹配到了背景任务按钮，脚本中止。收窄定位器后以同一隔离数据库的版本 1 为检查点续跑，完成版本 3。确认前检查正式计划和日程不变。 |
| 重启与数据恢复 | 浏览器测试关闭 Java 进程并用相同 SQLite 与文件路径启动新进程。读取恢复后的正式计划，已完成项冻结，启动后可以查看逾期提醒并筛选。独立打包 JAR 同源页面及 API 和 Vite 开发代理分别通过实测。 |

真实演示直连 `doubao-seed-2-1-lite-260915`。首段调用 6 次，续跑 3 次，共 9 次，输入 9,647 tokens、输出 1,097 tokens。按对应短输入档非缓存文本价格保守估算约 ¥0.021，实际账单以方舟控制台为准。密钥通过后端进程环境注入，联调测试和前端构建产物不保存真实凭据。[火山方舟价格说明](https://www.volcengine.com/docs/82379/1099320)

## 复验命令

从仓库根目录执行。浏览器用例通常可复用 Playwright 已安装的 Chromium，也可设置 `STUDY_CHROMIUM` 指定本机可执行文件。

```powershell
npm --prefix frontend ci
npm --prefix frontend run build
mvn -B -ntp -f backend/pom.xml -Pwith-frontend clean verify dependency:build-classpath '-Dmdep.outputFile=target/browser-classpath.txt' '-Dmdep.includeScope=test'
node frontend/scripts/browser-acceptance.mjs
```

真实复验按根目录 README 设置方舟环境变量，执行 `node frontend/scripts/browser-acceptance.mjs --live` 会另起隔离服务和数据目录，最多发送 9 次模型请求。若首次确认成功且尚未完成任何任务，可以把测试打印的隔离目录设为 `STUDY_BROWSER_RESUME` 继续同一份业务数据，最多发送 3 次模型请求。普通浏览器回归及重启检查均无需真实模型。
