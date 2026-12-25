# 个人版本地文件编辑：免拷贝 + LocalFileEdit 虚拟化 + 退出即存

> 状态：**已实现+本机 E2E 全绿（2026-12-25），待用户浏览器实测验收 → 提交（双仓 5 文件未提交）**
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

- **用户实测**：功能基本正常（拟做压力测试）；发现 bug：Office 协作"版本历史"打不开——
  `getOfficeDocHistoryList.do` 的 `fsGetDoc` 存在性检查踩 rdata 路径报"文件不存在"
- **修复**：`OfficeController.getOfficeDocHistoryList`（websocket 仓第 6 个改动文件）加 LocalFileEdit 分支
  ——存在性检查改用磁盘原文件（`resolveLocalFileForLocalFileEdit`+`buildLocalFileEditDiskDoc`，与
  clearOfficeEditCache 同模式）；历史本体读 `data/OfficeEdit/<docId>/history.txt`（reposPath 基准+docId
  路径哈希不变）天然不受虚拟化影响。**E2E 已验证**：明文 path+name 调用返回 ok+2 条历史记录 ✓；
  downloadHistory/downloadHistoryDiff 代码审读无 rdata 依赖，未改
- **排障过程中的测试工具三连坑（记录防重蹈）**：①fetch 必须 `charset=UTF-8`（Tomcat7 表单默认 ISO8859-1）
  ②接口 path/name 传**明文**（仅 downloadHistory* REST 版才传 base64，控制器自己解码）③从 URL 提取
  base64 参数禁用 `URLSearchParams`（会把 `+` 当空格毁掉 base64），用 `decodeURIComponent` 手工解析

## 六、遗留与注意

1. **StackEdit（.md 编辑器页）在 ZCode IAB 内不启动**（splash 卡住）——与本次改动无关（页面/JS 未动，
   后端接口 fetch 探测正常）；用户常规浏览器不受影响，验收时注意区分
2. 编辑器内下载/预览"编辑中含最新修改"（`getDownloadDocInfo` 按 rdata stat 计算 dockey）对 LFE 文档失效
   （无 rdata 实物）——下载会拿到落盘版本；如需"含未保存修改"的下载再立卡
3. `LocalFileEditSave`（旧回存钩子）保留未删：rdata 无实物后自然不触发，防旧路径漏网
4. docsys_restart.bat 出现过一次 stop 成功但 start 未起（复跑 docsys_start_hidden.bat 恢复；
   与 CLAUDE.md SmartArt 条目记录的包装脚本静默失败现象一致）
5. 发布时 D2 脚本须随版本在用户机执行一次（停服后运行，支持 --dry-run）
