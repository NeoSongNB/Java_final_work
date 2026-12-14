import assert from 'node:assert/strict'
import { spawn, execFileSync } from 'node:child_process'
import { mkdtemp, readFile, writeFile, mkdir, unlink, rm, realpath, copyFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { basename, delimiter, dirname, join, resolve, sep } from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { chromium } from 'playwright-core'

const live = process.argv.includes('--live')
const resume = live ? process.env.STUDY_BROWSER_RESUME : undefined
const repo = fileURLToPath(new URL('../..', import.meta.url))
const port = process.env.STUDY_BROWSER_PORT || (live ? '18087' : '18086')
const base = 'http://127.0.0.1:' + port
const out = await mkdtemp(join(tmpdir(), 'java-study-browser-'))
const dateFile = join(out, 'date.txt')
const database = join(out, 'study.db')
const schedule = join(out, 'schedule.txt')
const operations = join(out, 'operations.txt')
const screenshots = resolve(process.env.STUDY_SCREENSHOTS || join(out, 'screenshots'))
await mkdir(screenshots, { recursive: true })
await writeFile(dateFile, '2026-12-14')
let checkpoint
if (resume) {
  const source = await realpath(resume)
  assert.equal(dirname(source).toLowerCase(), (await realpath(tmpdir())).toLowerCase())
  assert.ok(basename(source).startsWith('java-study-browser-'))
  for (const filename of ['study.db', 'schedule.txt', 'operations.txt', 'date.txt']) {
    await copyFile(join(source, filename), join(out, filename))
  }
  checkpoint = JSON.parse(execFileSync(process.env.STUDY_PYTHON || 'python', ['-c', [
    'import sqlite3, sys, json',
    'db=sqlite3.connect(sys.argv[1])',
    '[(plan,version)]=db.execute("select id,version from plans").fetchall()',
    '[(session,)]=db.execute("select id from chat_sessions").fetchall()',
    'assert version==1 and db.execute("select count(*) from tasks where status=\'COMPLETED\'").fetchone()[0]==0',
    'print(json.dumps({"session":session,"plan":plan}))',
  ].join('\n'), database], { encoding: 'utf8' }))
}

const classpath = [
  join(repo, 'backend/target/test-classes'), join(repo, 'backend/target/classes'),
  (await readFile(join(repo, 'backend/target/browser-classpath.txt'), 'utf8')).trim(),
].join(delimiter)
const chrome = process.env.STUDY_CHROMIUM || chromium.executablePath()
let service
let browser
let page
let modelLog = ''
let planId

function untilExit(process) {
  return new Promise(resolveExit => {
    if (process.exitCode !== null || process.signalCode !== null) resolveExit()
    else process.once('exit', resolveExit)
  })
}
async function stop() {
  if (!service) return
  const process = service
  service = undefined
  process.kill()
  await untilExit(process)
}
async function start(mode, limit) {
  const environment = { ...process.env }
  if (mode !== 'live') delete environment.APP_MODEL_API_KEY
  let ownPort = false
  try {
    ownPort = (await fetch(base + '/api/health', { signal: AbortSignal.timeout(180) })).ok
  } catch {}
  assert.equal(ownPort, false, 'Browser acceptance port must be unused')
  const child = spawn('java', [
    '--enable-native-access=ALL-UNNAMED', '-Dfile.encoding=UTF-8', '-cp', classpath,
    'cn.neosong.study.ai.BrowserAcceptanceHost', '--server.port=' + port,
    '--browser.mode=' + mode, '--browser.limit=' + limit, '--browser.clock-file=' + dateFile,
    '--app.database=' + database, '--app.schedule=' + schedule, '--app.operations=' + operations,
    '--spring.web.resources.static-locations=' + pathToFileURL(join(repo, 'frontend/dist') + sep).href,
    '--app.model.timeout=45s', '--spring.main.banner-mode=off',
  ], { cwd: repo, env: environment, windowsHide: true })
  service = child
  child.stdout.on('data', chunk => { modelLog += chunk.toString('utf8') })
  child.stderr.on('data', chunk => { modelLog += chunk.toString('utf8') })
  const until = Date.now() + 20000
  while (Date.now() < until) {
    if (child.exitCode !== null) throw new Error('Browser acceptance host exited on startup')
    try {
      if ((await fetch(base + '/api/health', { signal: AbortSignal.timeout(400) })).ok) return
    } catch {}
    await new Promise(resolveDelay => setTimeout(resolveDelay, 200))
  }
  throw new Error('Browser acceptance host health check timed out')
}

async function read(path) {
  const response = await fetch(base + '/api' + path)
  assert.equal(response.status, 200, path)
  return (await response.json()).data
}
async function screenshot(page, name) {
  await page.screenshot({ path: join(screenshots, (live ? 'live-' : 'offline-') + name + '.png'), fullPage: true,
    animations: 'disabled' })
}
async function send(page, message) {
  await page.getByRole('textbox', { name: '复习对话输入' }).fill(message)
  await page.getByRole('button', { name: '发送消息' }).click()
}
async function showReplan(page, weekday = '90', weekend = '90') {
  await page.getByRole('button', { name: '重新安排剩余任务' }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('工作日可用分钟').fill(weekday)
  await dialog.getByLabel('周末可用分钟').fill(weekend)
  await dialog.getByLabel('调整要求').fill('优先安排逾期任务，请只从可用日期中选择新的日期。')
  await dialog.getByRole('button', { name: '生成重排方案' }).click()
}
function datePlus(day, count) {
  const time = new Date(day + 'T00:00:00Z')
  time.setUTCDate(time.getUTCDate() + count)
  return time.toISOString().slice(0, 10)
}
function feasibleMove(tasks) {
  const sorted = [...tasks].sort((a, b) => a.estimatedMinutes - b.estimatedMinutes)
  const used = new Map()
  for (const task of tasks) used.set(task.date, (used.get(task.date) ?? 0) + task.estimatedMinutes)
  for (const task of sorted) {
    for (let day = '2026-12-14'; day < '2026-12-20'; day = datePlus(day, 1)) {
      const weekday = new Date(day + 'T00:00:00Z').getUTCDay()
      if (day !== task.date && (used.get(day) ?? 0) + task.estimatedMinutes <= (weekday === 6 || weekday === 0 ? 60 : 45)) {
        return { task, day }
      }
    }
  }
  throw new Error('No valid move in browser fixture preview')
}
function databaseMatches() {
  const checked = execFileSync(process.env.STUDY_PYTHON || 'python', ['-c', [
    'import sqlite3,sys,pathlib',
    'db=sqlite3.connect(pathlib.Path(sys.argv[1]).as_uri()+"?mode=ro",uri=True)',
    'tasks=db.execute("SELECT plan_id,id,title,task_date,estimated_minutes,source_ref,status FROM tasks").fetchall()',
    'exported=[tuple(x.split("\\t")) for x in pathlib.Path(sys.argv[2]).read_text(encoding="utf8").splitlines()[1:]]',
    'assert sorted(tuple(map(str,r)) for r in tasks)==sorted(exported)',
    'assert db.execute("SELECT version FROM plans").fetchone()[0]>=3',
    'assert db.execute("SELECT count(*) FROM proposals WHERE status=\'APPLIED\'").fetchone()[0]==2',
    'print("SQL and schedule agree:",len(tasks),"tasks")',
  ].join('\n'), database, schedule], { encoding: 'utf8' })
  console.log(checked.trim())
}

try {
  await start(live ? 'live' : 'offline', live ? (resume ? 3 : 9) : 0)
  browser = await chromium.launch({ executablePath: chrome, headless: true })
  page = await browser.newPage({ viewport: { width: 1440, height: 1050 }, deviceScaleFactor: 1 })
  page.setDefaultTimeout(live ? 65000 : 10000)
  const uncaught = []
  let mutations = 0
  page.on('pageerror', e => uncaught.push(e.message))
  page.on('request', req => { if (req.method() === 'POST' && req.url().endsWith('/confirm')) mutations++ })
  if (checkpoint) await page.addInitScript(({ plan, session }) => {
    localStorage.setItem('java-study.plan', plan)
    localStorage.setItem('java-study.session', session)
  }, checkpoint)
  await page.goto(base)
  await page.getByText('服务在线').waitFor()
  let taskCount
  if (!resume) {
    await page.getByRole('button', { name: '新建会话' }).click()
    await page.getByText('新会话已建立').waitFor()

    await send(page, '下周考 Java，工作日每天只有45分钟')
    await page.getByText(/请补充.*具体考试日期.*周末可用时间/).waitFor()
    const previewRequest = page.waitForResponse(r => r.url().endsWith('/api/chat') && r.request().method() === 'POST')
    await send(page, '考试日期是12月25日，12月14日开始，周末每天60分钟。只安排三项任务：12月14日复习集合20分钟、12月15日复习线程20分钟、12月16日复习 JDBC 20分钟。其余日期不安排任务。')
    const previewResponse = await previewRequest
    const initial = (await previewResponse.json()).data.proposal
    await page.getByRole('heading', { name: '复习计划预览' }).waitFor()
    assert.equal(initial.candidate.constraints.weekdayMinutes, 45)
    assert.equal(initial.tasks.length, 3)
    taskCount = initial.tasks.length
    for (const task of initial.tasks) assert.equal((await read('/materials/' + task.sourceRef)).ref, task.sourceRef)
    const originalSchedule = await readFile(schedule, 'utf8')
    const move = feasibleMove(initial.tasks)
    await page.getByRole('button', { name: '修改方案', exact: true }).click()
    const editedResponse = page.waitForResponse(r => r.url().endsWith('/modify') && r.request().method() === 'POST')
    await send(page, '只把《' + move.task.title + '》（任务 ID ' + move.task.id + '）移到 ' + move.day + '，保留其他任务和约束。')
    const edited = (await (await editedResponse).json()).data
    assert.equal(edited.tasks.find(task => task.id === move.task.id).date, move.day)
    for (const task of initial.tasks.filter(task => task.id !== move.task.id)) {
      assert.deepEqual(edited.tasks.find(next => next.id === task.id), task)
    }
    await page.getByRole('heading', { name: '方案差异' }).waitFor()
    assert.equal((await read('/plans')).length, 0)
    assert.equal(await readFile(schedule, 'utf8'), originalSchedule)
    await screenshot(page, 'proposal')

    await page.getByRole('button', { name: '确认方案', exact: true }).evaluate(button => { button.click(); button.click() })
    await page.getByText('方案已确认。', { exact: true }).waitFor()
    assert.equal(mutations, 1, 'duplicate confirm clicks send a single request')
  }
  const plan = (await read('/plans'))[0]
  planId = plan.id
  assert.equal(plan.version, 1)
  if (resume) {
    assert.equal(planId, checkpoint.plan)
    taskCount = plan.tasks.length
  }
  const planPanel = page.locator('.plan-panel')
  await planPanel.getByRole('button', { name: /查看资料/ }).first().click()
  await page.getByRole('heading', { name: '知识点详情' }).waitFor()
  await page.getByRole('button', { name: '查看全部资料' }).click()
  await page.getByRole('heading', { name: '课程资料', exact: true }).waitFor()
  await page.getByRole('textbox', { name: '搜索课程资料' }).fill('JDBC')
  await page.getByRole('dialog').getByRole('button', { name: /PreparedStatement/ }).waitFor()
  await page.getByRole('button', { name: '关闭', exact: true }).click()

  await planPanel.getByRole('button', { name: /^完成 / }).first().click()
  await page.getByText('已标记任务完成。').waitFor()
  const before = await read('/plans/' + plan.id)
  const finished = before.tasks.find(task => task.status === 'COMPLETED')
  const firstPending = before.tasks.find(task => task.status === 'PENDING')
  await writeFile(dateFile, datePlus(firstPending.date, 1))
  const beforeSchedule = await readFile(schedule, 'utf8')
  if (!live) {
    await showReplan(page, '0', '0')
    await page.getByRole('dialog').getByText(/剩余可安排 0 分钟/).waitFor()
    await page.getByRole('button', { name: '关闭', exact: true }).click()
  }
  await showReplan(page)
  await page.getByRole('heading', { name: '剩余任务重排' }).waitFor()
  await page.getByText('已完成 · 锁定').waitFor()
  assert.equal(await readFile(schedule, 'utf8'), beforeSchedule)
  assert.equal((await read('/plans/' + plan.id)).version, 2)

  if (!live) {
    const completed = await page.request.patch(base + '/api/tasks/' + firstPending.id + '/complete')
    assert.equal(completed.status(), 200)
    await page.getByRole('button', { name: '确认方案', exact: true }).click()
    await page.getByText(/这份提案已过期/).waitFor()
    await page.getByRole('button', { name: '重新生成', exact: true }).click()
    await page.getByRole('dialog').getByRole('button', { name: '生成重排方案' }).click()
    await page.getByRole('dialog').waitFor({ state: 'hidden' })
    await page.getByRole('button', { name: '确认方案', exact: true }).waitFor()
    await unlink(schedule)
    await mkdir(schedule)
    await writeFile(join(schedule, 'fixture'), '阻止覆盖')
  } else {
    await screenshot(page, 'replan')
  }
  await page.getByRole('button', { name: '确认方案', exact: true }).click()
  await page.getByText('方案已确认。', { exact: true }).waitFor()
  if (!live) {
    await page.getByText('计划已确认、日程同步失败').waitFor()
    await rm(schedule, { recursive: true })
    await page.getByRole('button', { name: '重试同步', exact: true }).click()
    await page.getByText('日程已同步。').waitFor()
  }

  const applied = await read('/plans/' + plan.id)
  assert.equal(applied.version, live ? 3 : 4)
  assert.deepEqual(applied.tasks.find(task => task.id === finished.id), { ...finished, overdue: false })
  assert.equal(applied.tasks.length, taskCount)
  databaseMatches()
  await screenshot(page, 'workspace')

  const remaining = applied.tasks.find(task => task.status === 'PENDING')
  await writeFile(dateFile, datePlus(remaining.date, 1))
  await stop()
  await start(live ? 'off' : 'offline', 0)
  await page.reload()
  await page.getByText('服务在线').waitFor()
  await planPanel.getByRole('button', { name: /查看资料/ }).first().waitFor()
  assert.equal((await read('/plans/' + plan.id)).version, applied.version)
  assert.equal((await read('/plans/' + plan.id + '/progress')).completed, live ? 1 : 2)
  const overdue = await read('/reminders/overdue')
  assert.ok(overdue.length && overdue.every(task => task.status === 'PENDING'))
  await page.getByRole('button', { name: '逾期提醒' }).click()
  await page.getByRole('dialog').getByText(remaining.title).waitFor()
  await page.getByRole('button', { name: '关闭', exact: true }).click()
  await planPanel.getByRole('button', { name: '逾期', exact: true }).click()
  await planPanel.getByText(remaining.title).waitFor()
  await planPanel.getByRole('button', { name: '全部任务' }).click()
  await planPanel.getByLabel('按日期筛选').selectOption(remaining.date)
  await planPanel.getByText(remaining.title).waitFor()
  await planPanel.getByLabel('按日期筛选').selectOption('')
  await page.getByRole('button', { name: '本地日程' }).click()
  await page.getByRole('dialog').getByText('已同步', { exact: true }).waitFor()
  await page.getByRole('button', { name: '关闭', exact: true }).click()
  assert.deepEqual(uncaught, [])

  if (!live) {
    await page.setViewportSize({ width: 390, height: 844 })
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
    await screenshot(page, 'mobile')
    await page.setViewportSize({ width: 1440, height: 1050 })

    await send(page, '查看当前计划的学习进度')
    await page.getByText('已完成 2 / 3，逾期 1', { exact: true }).waitFor()
    await send(page, '查看当前计划')
    await page.getByText(/Java 考试复习，共 3 项任务/).waitFor()
    await send(page, '网络样例')
    await page.getByText('模型暂时不可用，请检查配置或稍后重试。').or(
      page.getByText('模型暂时不可用，请检查配置或稍后重试', { exact: true })).first().waitFor()
    const blockChat = route => route.abort()
    await page.route('**/api/chat', blockChat)
    await page.getByRole('button', { name: '重试', exact: true }).click()
    await page.getByText('无法连接后端，请检查服务后重试。').waitFor()
    await page.unroute('**/api/chat', blockChat)
    await page.getByRole('button', { name: '连接失败', exact: true }).click()
    await page.getByText('服务在线').waitFor()
    await send(page, '你好')
    await page.getByText(/我可以帮你制定、修改 Java 复习计划/).waitFor()

    await page.getByRole('button', { name: '按条件生成' }).click()
    const form = page.getByRole('dialog')
    await form.getByLabel('复习目标').fill('表单生成验收')
    await form.getByLabel('开始日期').fill('2026-12-14')
    await form.getByLabel('考试日期').fill('2026-12-25')
    await form.getByRole('button', { name: '生成复习方案' }).click()
    await page.getByRole('heading', { name: '复习计划预览' }).waitFor()
    await page.getByRole('button', { name: '拒绝方案' }).click()
    await page.getByText('已拒绝这份方案。').waitFor()

    await planPanel.getByRole('button', { name: '修改计划' }).click()
    await send(page, '只将《' + remaining.title + '》调整到 2026-12-22，保留其他任务。')
    await page.getByRole('heading', { name: '方案差异' }).waitFor()
    await page.getByRole('button', { name: '拒绝方案' }).click()
    await page.getByText('已拒绝这份方案。').waitFor()
    assert.equal((await read('/plans/' + plan.id)).version, applied.version)
  } else {
    const sent = modelLog.match(/^BROWSER_ARK sent=.*$/gm) ?? []
    const responses = modelLog.match(/^BROWSER_ARK response=.*$/gm) ?? []
    assert.equal(sent.length, resume ? 3 : 9)
    assert.equal(responses.length, resume ? 3 : 9)
    assert.equal(responses.filter(line => line.endsWith('calendarCalls=1')).length, resume ? 1 : 2)
  }
  console.log((live ? 'LIVE' : 'OFFLINE') + ' browser acceptance passed')
} catch (failure) {
  if (page) {
    console.error('Visible alerts:', await page.getByRole('alert').allTextContents())
    await page.screenshot({ path: join(out, 'failure.png'), fullPage: true }).catch(() => {})
  }
  throw failure
} finally {
  if (browser) await browser.close()
  await stop()
  await writeFile(join(out, 'application.log'), modelLog)
  for (const line of modelLog.match(/^BROWSER_ARK .*$/gm) ?? []) console.log(line)
  if (process.env.STUDY_COPY_REDACTED_LOG && planId) {
    const log = await readFile(operations, 'utf8')
    const redacted = log.replace(/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}/gi, '[entity-id]')
    await writeFile(process.env.STUDY_COPY_REDACTED_LOG, redacted)
  }
  console.log('Acceptance files: ' + out + ' (' + basename(screenshots) + ')')
}
