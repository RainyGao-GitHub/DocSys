# 个人版本地文件编辑：免拷贝 + LocalFileEdit 虚拟化 + 退出即存

> 状态：**已结项（2026-12-25）——五轮用户实测全通过（免拷贝本体/版本历史/损坏版本提示/AI 编辑/定位"都正常了"），tmp-data 分工考古定案无 bug；用户另做压力测试**
> 方案文档（含调研链路与决策裁定 D1-D5）：`devDocs/个人版本地文件编辑免拷贝与保存时机优化方案.md`

## 一、需求（用户原话归纳）

1. Office/文本（含 Markdown）编辑不再拷贝进编辑服务仓库（与视频/音频/压缩等只读文件一致）
2. `rdata/LocalFileEdit_<key>/` 不产生实物（用户看不到中间态文件、不会误改破坏单编辑者原则）；
   `data/LocalFileEdit/<key>/meta.json` 是唯一映射
3. 个人版 Office 编辑：编辑者全部退出后**立即保存**（原为全员退出后延时 5s）

## 二、用户裁定（2026-12-25）

| # | 裁定 |
|---|---|
| D1 | DocSys 版本库快照（DB commit+rdata 快照）不保留；**OfficeEdit 增量数据（Editor.bin+changes）保留**——重开可查历史修改记录 |
| D2 | 存量清理：删除（一次性脚本 `scripts/lfe_cleanup_onetime.py`） |
| D3 | 文本保持"点击保存才保存"（不做退出即存） |
| D4 | 保存中重开等待上限 10s，超时提示 |
| D5 | 全文索引对内部编辑服务仓库加排除守卫 |

## 三、实现（核心设计：Shape C——外部形态保持 + 两端重塑）

**关键调研结论（开工时核实，方案原文风险#1）**：
- `buildBasicDocBase:5295` realDoc 的 **docId = 纯路径哈希**（level*1e11+hashCode+102147483647），
  不查 DB → 无需"负数段虚拟 docId"设计，**docId 迁移前后天然不变 → OfficeEdit 历史连续性免费获得**（D1）
- `downloadDoc.do:3413` / `sendTargetToWebPageEx:2345` 对 targetPath 直作磁盘绝对路径，无仓库围栏
- `OfficeBase.buildJsonObjForDocOpenResp:4860` 打开链服务端 `copyFileOrDir(doc.targetPath+doc.targetName,…)` 直读磁盘
- `RestoreAwareOfficeSocket:75-78` 重连守卫按 `fsGetDoc(localRootPath+path+name)` 重算 dockey 比对
  → doc 必须重塑为磁盘直读形态，否则首连即被拒

**形态约定**：
- 外部形态（前端/URL path 段）：`LocalFileEdit_<key>/`+name（docId 派生、key 传递依赖它，前端零改动）
- 磁盘直读形态（编辑会话内部 doc）：`localRootPath=磁盘父目录、path=""`（fsGetDoc/dockey/保存直写全指向原件），
  **docId/pid 保持外部路径派生值**（`buildLocalFileEditDiskDoc` 显式传入）
- 链接：新增显式 target 的 `buildDownloadDocLink/buildSaveDocLink` overload——URL 的 path 段走外部 doc，
  targetPath 段指磁盘原件

### 改动清单（5 文件，均未提交）

| 文件（仓） | 改动 |
|---|---|
| `src/com/DocSystem/common/BaseFunction.java`（主仓） | `localFileEditSavingKeys` 字段；`buildLocalFileEditKey` 上移（DocController 私有版删除）；`buildDownloadDocLink` 显式 target overload |
| `src/com/DocSystem/Controller/BaseController.java`（主仓） | LFE 助手集群（`resolveLocalFileForLocalFileEdit`/`buildLocalFileEditDiskDoc`/`writeLocalFileForLocalFileEdit` 三段式原子写+meta 刷新+saving 标记/`waitLocalFileEditSaveDone` D4/`saveLocalFileEditDoc`）；`buildSaveDocLink` 委托化+显式 target overload；`getEncryptFileCharset` private→protected；D5 索引守卫（`initReposExtentionConfigEx` 内部仓库强制 enable:0） |
| `src/com/DocSystem/Controller/DocController.java`（主仓） | `getDocInfoForLocalFileEdit`：D4 等待+`checkLocalFileExternalChange`（仅刷新基准，不再拷贝；`checkAndSyncLocalDocument`/`syncLocalDocumentToRepos` 删除）；`getDocContent`/`updateDocContent`（docType==1，位于权限检查后）LocalFileEdit 直读/直写分支；`clearOfficeEditCache` 磁盘分支 |
| `src/com/DocSystem/websocket/OfficeBase.java`（websocket 仓） | `getDocInfoFromUrl` LocalFileEdit 重塑分支；`saveDoc` 直写分支（跳过 updateDoc/版本 commit，保留 `saveOfficeDocHistory` D1 历史）；`addDelayTaskForSaveDoc` 个人版延时 0 |
| `src/com/DocSystem/websocket/BussinessController.java`（websocket 仓） | `getDocOfficeLink` LocalFileEdit diskDoc 分支（fileLink/saveFileLink 显式 target + key 按磁盘形态 + 存在性检查用磁盘 stat） |

另：`scripts/lfe_cleanup_onetime.py`（D2 一次性清理：DB doc/doc_lock + rdata/LocalFileEdit_* + vdata + ReposHistory；保留 meta 与 OfficeEdit；--dry-run 支持）

## 四、验证（2026-12-24/25 本机 dev Tomcat :8100）

- 编译：javac -encoding UTF-8 全过（部署到 `C:\TomcatForDocSysDev` webapp classes + 工作区 WebRoot classes）
- **Office E2E**：openLocalFile.html?fileLink → office.html 正常渲染（2 页）→ 输入 `E2E-COPYLESS-MARKER-1224`
  → 退出 → **23:34:39 退出 / 23:34:40 SaveDocDelayTask 同秒启动（延时0生效，旧为+5s）/ 23:34:50 磁盘原件落盘**
  （11s 为 bin→docx 转换本身，与普通仓库一致）→ document.xml 含 marker → 重开读回 marker ✓
- **文本 E2E**：getDocContent 直读返回 `ok+磁盘内容`；updateDocContent（同编辑器保存按钮接口）直写
  → 磁盘 91B 新内容、响应 ok；无 .mxsdocTmp/.mxsdocBak 残留
- **免拷贝**：全程 rdata 目录数不变（清理前后均无新增 LocalFileEdit_*）
- **D2 已执行（本机）**：DB doc 3122 行删除、rdata 3244 目录/3.4GB 删除、ReposHistory 2.2MB 删除；
  meta 3246 份与 OfficeEdit 3202 docId 完整保留；清理后重开 docx 正常（DB 空也工作，docId 纯路径哈希）
- **待用户验收**：普通仓库（非 repos 25）Office 协同编辑保存时机 5s 不变 + 文本/Office 编辑日常使用；
  （共享路径改动全部门控在 `isLocalFileEditRepos`，`buildSaveDocLink` 委托为输入等价改写）

## 五、用户实测反馈修复（2026-12-25）

**第一轮（版本历史接口）**：
- 用户实测功能基本正常（拟做压力测试）；发现 bug：Office 协作"版本历史"打不开——
  `getOfficeDocHistoryList.do` 的 `fsGetDoc` 存在性检查踩 rdata 路径报"文件不存在"
- 修复：`OfficeController.getOfficeDocHistoryList` 加 LocalFileEdit 分支（磁盘原文件存在性）。
  E2E 返回 ok+2 条历史 ✓

**第二轮（三项优化，2026-12-25 晚）**：
1. **损坏版本卡死→提示**：用户指正历史数据本体在 `data/OfficeEdit/<docId>/<dockey>/data/Editor.bin`
   （tmp/OfficeEdit 仅临时区）。根因：`downloadHistory` 旧逻辑读 tmp 区且要求复合 dockey（split("_")≥3 段），
   与前端传入的纯 dockey 不匹配——**任何版本点击都必然失败，sdkjs 空等=卡死**。
   修复：`downloadHistory` 改读 `data/OfficeEdit/<docId>/<dockey>/data/Editor.bin`（持久区，会话内细粒度
   orgChangeIndex 版本按该会话最终快照近似展示；复合 dockey 保留 tmp 区兼容回退）+ `isValidOfficeBin`
   魔数校验（存在+≥16B+DOCY 头）；前端 `setOfficeDocHistoryData` 预取版本 URL 校验（HTTP200+DOCY 魔数，
   20s 超时），失败弹"该版本数据异常"不再交给 sdkjs
2. **AI 调用报错（get_doc/office_read）**：实证 AI 的 get_doc 打到 `/Doc/getDoc.do` 死在 rdata 存在性
   （日志 08:15:02）。修复：`getDoc.do` else 分支加 LFE 重定向——doc 重塑磁盘直读形态
   （localRootPath=磁盘父目录、path=""，与历史 checkout 同模式），正文/结构/Office转换/下载链接全链指向
   磁盘原件，**返回前恢复外部 path**（响应身份/调用方定位依赖 LocalFileEdit_<key>/ 形态）；
   `AIOfficeController.getAIOfficeTicket` 存在性检查与 officeFile 切换磁盘原文件
   （worker 后续经 aiTicket 走 getDocOfficeLink 的 LFE 分支拿原件链接与 key，与用户编辑器同会话）
3. **「定位到改动」跳出个人版**：根因=`OfficeAgentPanel.matches` 全量比对（含 authCode/myComputer），
   而选区契约文档只带 vid/path/name 三键→个人版必失配→落入 popup 跳普通 office.html（无 authCode，
   需登录形态）。修复：matches 只比身份键（vid/path/name）；popup 回退分支对 LocalFileEdit 路径改带
   authCode+userId=-2+userName=LocalFileUser（agent/index.html 暴露 window.DOCSYS_AUTH_CODE）

**第二轮 E2E（2026-12-25 上午，全绿）**：
- downloadHistory：用户报障的版本3（dockey -1326006845）**200+PPTY+169345B**；首版本（idx -1）200+PPTY；
  坏 dockey 500 明确报错（前端预检弹"该版本数据异常"）；downloadHistoryDiff changes.zip 200+PK
- getDoc.do：笔记.md 返回 ok+docText（磁盘内容含 E2E-TEXT-MARKER）
- 前端三处（OfficeEditor 预检/AgentPanel.matches/office-collaboration）为逻辑改动，待用户浏览器实测
- **bin 魔数是格式族**：DOCY=Word / **PPTY=PPT** / XLSY=Excel（首版只认 DOCY 把 PPT 全误判损坏已修）；
  现网 2981 个 bin 统计：1804 DOCY + 568 PPTY + 607 XLSY + 2 个空文件（真损坏，正确拒绝对象）

**第三轮（用户复测反馈两例，2026-12-25 上午）**：

**3a. 历史版本卡死（已验证解决）**：截图+日志定案——预检/魔数只能拦"缺文件/坏魔数"，**内容级坏 bin 会让 sdkjs
渲染崩溃**（changesError: TypeError → 服务端 changesErrorHandler 保存+RemoveDocData 复位会话 →
前端 errorCode=-82 弹旧"清缓存"confirm，点取消后遮罩卡死）。
修复：OfficeEditor.js 加 `historyViewActive` 标志（onRequestHistory 置位/Close 复位），
**onError 在历史视图激活时改走新分支**：alert"该版本数据异常…即将返回当前文档"→ 自动 reload
（服务端已保存，reload 拿到的即最新内容；不再走"清除缓存"误导路径）。
**IAB E2E 完整复现验证**：点 15:23:29 崩溃条目 → alert 弹出（类型=alert 而非旧 confirm，证明走新分支）
→ 回车关闭 → 自动 reload → 编辑器完整恢复（菜单/幻灯片/缩放全在，无遮罩）✓ **用户复测通过**

**3b. AI 编辑（个人版）执行失败——office_read ACTION_TIMEOUT（第四轮修复）**：
用户对照实验：同一文件在正常仓库（reposId=2）AI 编辑成功，个人版失败 → rdata 相关。
日志链：worker 成功 getAIOfficeTicket → getDocOfficeLink(aiTicket) → 编辑页握手 dockey 1831257786 成功
→ **websocket auth 失败 `auth Failed to setOfficeEditorData`** → 编辑器未真正入会话 → office_read 超时。
**根因**：`OfficeBase.setOfficeEditorData:3597` AI 票据校验
`aiCode.officePath == editorData.doc.getPath()`——票据存外部形态 `LocalFileEdit_<key>/`（签发时），
而 doc 经 getDocInfoFromUrl 重塑后 `path=""` → 必不相等 → AI 协作者 auth 必被拒。
**修复**：新增 `aiTicketPathMatches`——常规仓库走等值比对；个人版 LFE（path="" 且票据带 LocalFileEdit_
前缀）时从磁盘原件重算 key 还原外部形态再比对（与 getDocInfoForLocalFileEdit 的 key 派生一致）。
票据其余绑定（reposId/name/documentKey/participantId）不受重塑影响已逐一核对。
链路其余环节复核：AIOfficeTickets.claim 用外部 path ✓、roundFile/unsavedEditors 用磁盘形态且
sameDocument 两边一致 ✓、saveDoc LFE 直写 ✓。**用户实测通过（2026-12-25 复测："现在AI编辑功能已经可以了…都正常了"）**

（补充第三轮早前两例的修复记录）
- AI 选区"无法访问选区所属文件"：`OfficeTaskScope.verifyAccess` → `/agent/office/access` →
  `OfficeDocumentController.roundFile:250` 的 fsGetDoc 踩 rdata → 404。修复：roundFile 加 LFE 分支
  （磁盘直读形态 + localFile() 安全检查落原件；形态一致同时保证 unsavedEditors 的 sameDocument 匹配）

**排障过程中的测试工具四连坑（记录防重蹈）**：①fetch 必须 `charset=UTF-8`（Tomcat7 表单默认 ISO8859-1）
②接口 path/name 传**明文**（仅 downloadHistory* REST 版才传 base64，控制器自己解码）③从 URL 提取
base64 参数禁用 `URLSearchParams`（会把 `+` 当空格毁掉 base64），用 `decodeURIComponent` 手工解析
④**从用户消息抄 key 必须与 meta.json/接口回显核对长度**（md5 恒 32 位；本案多抄 1 字符导致 docId 全错，
"修复无效"假象排查半小时）
⑤IAB 内操作 sdkjs 编辑器 iframe：坐标点击要用 evaluate 在 iframe contentDocument 里 getBoundingClientRect
（iframe 偏移 0,0 可直接用）；alert 弹窗用 `cua.keypress Enter` 关闭（getJsDialog 对象无 accept 方法）

## 五点五、tmp/OfficeEdit 分工复盘（用户提出疑似改坏，2026-12-25 中午——结论：无 bug，考古定案）

用户假说："data/OfficeEdit 是保存后从 tmp/OfficeEdit 拷入的，tmp 保存编辑中的历史修改" → **与代码/磁盘/git 三方证据不符**：

1. **代码**：`saveOrgChanges`（OfficeBase:4291）实时编辑的 orgChanges **直接写 data 侧**
   （`getOrgChangesPath→getOfficeEditPath=data`），不经过 tmp。tmp 的全部写者仅两处：
   `buildJsonObjForDocOpenResp:4890`（打开时原文件复制到 `tmp/<dockey>/org/input.ext` 供转换）+
   `saveParts:7602`（编辑器"下载/另存为"downloadas 产物）。
2. **磁盘**：repos 25 的 tmp/OfficeEdit 3229 个 dockey 目录——3228 个只含 org/，仅 1 个 downloadas 产物；
   无任何 `<dockey>_<idx>` 版本 bin。
3. **git 考古（websocket 仓）**：
   - 2023-01-10 原始设计：downloadHistory 就读 **data 侧** `data/OfficeEdit/<docId>/<dockey>/data/Editor.bin`
   - 2023-01-29 "下载优化"（0e7f0a0d）：引入复合 dockey + tmp 区 + `generateOfficeHistory`——**服务端按需
     生成细粒度版本（bin+orgChanges[:idx]→bin）缓存进 tmp**（数据流 data→tmp，与用户推测方向相反）
   - 同日 285b08a7"bin to bin 无法转换"→ 2023-02-17 9a0fa6cd"历史版本无法打开"：
     **作者自己删除了 generateOfficeHistory**，websocket 侧 versionHistory 退回 data 直读；
     **HTTP 侧 downloadHistory 忘了同步回退**，留下复合 dockey 解析 + tmp 取数死代码
     （与前端传纯 dockey 不匹配 → 点击必失败 → 用户报的"卡死"）
4. 本次修复 = 把 HTTP 侧恢复到作者 2023-02 终态设计（data 直读），与 websocket 侧重新一致。

**已知近似（非本次引入）**：同一会话内多个 orgChangeIndex 细粒度版本均显示该会话最终快照——
2023-02 作者删除生成器后的固有行为。**可选增强（另立卡）**：现有 Java 转换器的 bin+changes
应用链已高保真（Word-hang 工作验证），可复活"服务端按需生成中间版本"实现真正的细粒度历史展示。

## 六、遗留与注意

1. **StackEdit（.md 编辑器页）在 ZCode IAB 内不启动**（splash 卡住）——与本次改动无关（页面/JS 未动，
   后端接口 fetch 探测正常）；用户常规浏览器不受影响，验收时注意区分
2. 编辑器内下载/预览"编辑中含最新修改"（`getDownloadDocInfo` 按 rdata stat 计算 dockey）对 LFE 文档失效
   （无 rdata 实物）——下载会拿到落盘版本；如需"含未保存修改"的下载再立卡
3. `LocalFileEditSave`（旧回存钩子）保留未删：rdata 无实物后自然不触发，防旧路径漏网
4. docsys_restart.bat 出现过一次 stop 成功但 start 未起（复跑 docsys_start_hidden.bat 恢复；
   与 CLAUDE.md SmartArt 条目记录的包装脚本静默失败现象一致）
5. 发布时 D2 脚本须随版本在用户机执行一次（停服后运行，支持 --dry-run）

## 七、结项（2026-12-25）

- 用户终验原话："现在AI编辑功能已经可以了，另外，定位功能也验证过了，都正常了"；
  tmp/OfficeEdit 疑似改坏疑问经考古定案（见五点五）后确认："ok，这下清楚了……这个任务卡可以结项了"
- 代码状态：主仓改动用户已提交（0859891ea 等）；websocket 仓 `OfficeBase.aiTicketPathMatches`（AI 票据
  路径重塑比对，第四轮修复）随本次结项一并提交
- 后续：用户另行压力测试；可选增强卡（服务端细粒度中间版本生成）未立项，见五点五末
