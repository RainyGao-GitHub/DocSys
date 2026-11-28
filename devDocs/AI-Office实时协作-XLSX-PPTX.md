# Excel、PPT 实时协作扩展

本次沿用 DOCX 的独立 AI 协作者、票据、权限、确认、自动保存和按对话轮次撤销链路。Agent 通过活动编辑器修改内容，打开同一文档的人可以立即看到修改并继续编辑。

## 操作范围

| 文件 | 实时读取 | 实时编辑 |
| --- | --- | --- |
| XLSX | 工作表清单、指定 A1 区域、单元格类型/值/公式/显示文字/格式 | 单格字符串、数值、布尔值、公式；加粗、斜体、字体、字号、文字色、填充色、数字格式、水平对齐 |
| PPTX | 幻灯片、文本形状身份、段落、文本与字符格式 | 形状全文（含多段文字）；加粗、斜体、字体、字号、文字色、段落对齐 |
| DOCX | 沿用原结构读取 | 沿用原结构化操作 |

继续使用 office_read / office_edit / office_screenshot。Excel 可在读取时指定 sheet、range；最多返回 1000 格，超过会返回 truncated=true，按区域继续读取。PPT 的 slide 从 0 开始，shapeId 必须来自实时读取。

Excel 和 PPT 的编辑必须携带最近读取返回的 expected。它是覆盖目标身份、内容和格式的 SHA-256 摘要，不能根据磁盘内容构造。改变同一目标后，下一次修改须重新读取校验值。每批最多 50 项，失败后余项跳过；部分成功不重放。

Excel 的字符串写入保留文本类型：“00123”、“TRUE”、“=1+2” 不自动转换为数字、布尔或公式。公式使用 set_cell_formula。合并单元格、数组公式等尚不支持的目标明确拒绝，不拆散原有结构。

公式先通过 SDK 解析，再核对实际写入的规范化公式。已有公式单元格收到无效的新公式时返回 INVALID_FORMULA，原公式、数值和格式保持；不会因旧公式仍存在而误报 applied。合法小写函数、空格表达式与依赖重算已单独验证。

本轮不含工作表/行列插删、图表、透视表、幻灯片增删、形状几何调整或图片编辑。PPT 非文本或不支持的复合内容返回明确的 unsupported，不提供可编辑签名。旧格式 XLS/PPT 不在实时编辑范围。

## 协作与撤销

- XLSX 按目标区域申请协同锁，获锁后再次检查目标，完成事务和重算后才回执。
- PPT 等待服务器确认全部目标形状的协同锁，确认后重新检查目标，再使用原生文本操作。不会提前回执，也不调用 SDK 的乐观失败全局回滚。
- expected 对内容、格式和目标身份的变化做冲突检查。不同单元格或形状的人工编辑可以保留；同一目标已变化则拒绝覆盖。
- 撤销记录只存于服务私有 office-undo 目录，不返回模型或聊天前端。Excel 保存类型和原生样式；PPT 保存原生文本片段及相关格式属性。
- 撤销前预检整轮，目标已被后续修改时返回 UNDO_CONFLICT。不用全局 Undo，不撤掉其他位置的人工操作。
- JSON journal 与 worker 协议保留 null，签名按内容规范化字段顺序，避免 Java JSON 往返引入误冲突。
- 当前编辑器生效与最终文件保存是不同证据。落盘通过编辑器正常退出保存，并由验收脚本独立用 POI 回读。

## 构建与部署

初轮在隔离 8102 验收；2026-11-11 已按用户要求部署到日常 8100，记录见下节。

主仓库依赖相邻 DocSys-websocket 的 bf3baa4e（允许 XLSX/PPTX AI 票据）。转换引擎仍为固定发布版本加已有两个 DOCX run-property 源码 overlay，不是完整转换引擎重建。

~~~sh
python3 scripts/office/build_backend.py \
  --websocket-source /absolute/path/to/DocSys-websocket \
  --office-source /absolute/path/to/DocSys-Office \
  --output /empty/build/directory
~~~

安装时须同时更新生成的 mxsdoc.jar、业务 classes/、WebRoot/web/static/sdkjs-plugins/docsys-ai/ 全目录和浏览器 runtime 中的 office-worker.mjs。不能只部署主仓库 Java 或只替换插件。固定编辑器为 OnlyOffice 7.0.1 build37；内部接口绑定该版本，升级 SDK 后须重跑验收。

## 复跑

隔离实例和生成测试账户的准备方式见 [验收说明](../scripts/acceptance/README.md)。以下命令中的 INSTANCE 是隔离实例绝对路径，RUNTIME 是该实例实际使用的浏览器运行目录。本轮为隔离实例建立独立 worker 副本，共用已安装浏览器的只读资源。

~~~sh
node scripts/acceptance/office-sheets-slides.mjs INSTANCE RUNTIME
python3 -B scripts/acceptance/office-formats-agent.py INSTANCE FIXTURE_REPORT
python3 -B scripts/acceptance/office-formats-real.py INSTANCE FIXTURE_DIRECTORY
~~~

第一项产生 evidence/office-sheets-slides.json，可作为第二项的 FIXTURE_REPORT。第三项需要隔离实例私有的 real-office-model.json，模型密钥不应出现在命令、证据或仓库；fixture 由 OfficeSheetsSlidesProbe.java 生成。预设测试模型验收与真实模型验收分别记录。

## 验收证据

证据目录：[AI-Office-XLSX-PPTX-2026-11-11](验收证据/AI-Office-XLSX-PPTX-2026-11-11)。仅保留生成测试文件的脱敏报告与截图，不含票据、密钥、会话凭证或原生撤销片段。

- Java 全量 98 类通过，0 FAIL；10 条既有环境限制跳过。随后增加的 journal null 往返回归单独通过。
- DOCX 产品 worker 23 项通过，包含落盘重开撤销及独立 POI 回读。
- 两格式 Agent HTTP 31 项通过：读取、写入确认、权限、回执、按轮撤销和重复撤销保护。
- 真实 deepseek-flash 在两格式均完成读取、编辑、再次读取核对；独立 POI 回读确认保存后的数值、公式和格式。该模型未声明视觉能力，本轮不证明视觉识别。
- XLSX、PPTX 双编辑器各 12 项完整通过：AI 改动、人的键盘输入、双向读取、同目标冲突、保存及重开撤销；最终针对公式修复与锁/撤销修复的样本，从发起操作至另一页读取并完成绘制分别约 104–188ms、96–144ms。这是本机测试样本，不是生产延迟承诺。
- PPT 原生文本片段在获锁并创建协同历史之后才恢复；只读预检不注册用于广播的对象，保证撤销文本与格式同时同步到另一页。
- PPT 额外锁竞争验证：延迟实际服务器确认、两个编辑器竞争同一形状、等待期间真人键盘输入、真人持有服务器锁。回执晚于获锁；冲突或拒绝均不修改目标、不执行全局回滚，两页最终保留人工内容。

四类锁探针对应锁逻辑修复后的版本；随后仅调整撤销片段创建时机，最终版本已通过完整产品双页和 HTTP 验收。最终版本的 focused 锁复跑前两类通过，后续自然键盘步骤遇到 SDK 错误弹层而未完成，不能把该次 focused 复跑记为全通过。报告中的插件 hash 区分两次版本。

复杂模板、其他 SDK 版本、大文件、生产并发容量不在本轮验证范围。工作表或幻灯片身份无法唯一匹配时，撤销会明确拒绝；不会用模糊匹配覆盖内容。部分字体缺少 emoji 字形，截图中可见替代方框；文本与 OOXML 往返仍按 Unicode 核对。

## 8100 部署（2026-11-11）

部署前发现 8100 已运行另一工作区的 DOCX 增强版本 7e8630712。先将该版本合入本工作区，保留 DOCX 样式、原生表格、排版 skill 和逐页截图；合并提交 e9ea034ba。DOCX 的 page 参数仅用于 DOCX，XLSX/PPTX 继续截取当前视口。

- 合并构建：424 个业务源码、37 个协同服务源码及已有 2 个 rPr overlay，通过编译与序列化检查。
- 相关 Java 回归 6 类通过，3 条私有源码静态映射断言跳过；隔离 DOCX 排版验收通过，PPT 双页协作通过。隔离 XLSX 两次分别遇到打开超时、首次编辑忙状态，未将这些失败计为通过。
- 8100 实际产品 worker 冒烟三格式全部通过：独立 AI 票据、实时读取/编辑、关闭后 POI 落盘、重开撤销、截图、最终恢复原内容。报告为 [8100-deployment-smoke.json](验收证据/AI-Office-XLSX-PPTX-2026-11-11/8100-deployment-smoke.json)。首次测试的临时目录上传失败，随后已清理；最终通过测试使用新临时目录，不操作原有文件。
- 登录、首页、Agent 页面和认证健康检查通过；DOCX skill 保持启用。14 个原有文档的校验值、模型表及系统配置与备份一致；测试文件和目录均已清理。本次未调用模型。
- 后端 jar、619 个业务 class、DOCX 指导资源、完整 AI 插件及 worker 均已核对部署字节；[部署摘要](验收证据/AI-Office-XLSX-PPTX-2026-11-11/8100-deployment.json)。

入口：http://127.0.0.1:8100/DocSystem/ 。

备份及日志位于 /Users/freopen/.local/share/docsys-dev/backups/office-all-8100-20261111-100657/，目录权限 0700，包含原应用、外部配置、SQLite 备份、旧 worker、deployment.json 和 startup.log。服务在部署完成后持续运行；停止前用 lsof -nP -iTCP:8100 -sTCP:LISTEN 重新核对当前项目进程，再向该 PID 发送 SIGTERM。
