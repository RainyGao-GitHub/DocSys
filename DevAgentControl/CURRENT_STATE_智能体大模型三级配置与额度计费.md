# 工作卡：智能体大模型三级配置与额度计费

> 创建：2026-12-01。方案已获用户批准（v3：计费本地化 + 充值码模式），本卡跟踪实施进展。

## 必要上下文

- **目标**：三级大模型配置——全局（dw.mxsdoc.com 云端下发，Key 加扰，本地直连不经过云端流量）/ 系统（管理员自配）/ 用户自定义（现状保留）。
- **计费**：本地积分制（tokens × 模型倍率）；当日免费额度（云端政策默认值，管理员只能调低）+ 付费额度（充值码：额度+有效时长，先到期先扣）。充值码 RSA 签名绑定 serverSN+userName，类似 License 购买。
- **代码归属**：云端=sales 包（AgentCloudController/register+models）；本地商业逻辑=websocket 包（AgentCloudSupportImpl：注册/拉取/AES解密/内存缓存 + AgentQuotaService 额度三表）；开源侧只留接口 AgentCloudSupport + Class.forName 软加载（开源构建缺实现时全局模型优雅降级、不影响编译）。
- **硬约束**（devDocs/参数存储策略与参数清单.md）：
  - 新增配置键全部走 system_setting：`llm.global.enabled`(默认1)、`llm.cloud.siteId`、`llm.cloud.siteSecret`；
  - 全局模型明文 Key **只存在于内存**（TTL 12h + 401 强制重取），绝不落 agent_config/properties/DB/日志；
  - 完工后必须把新键登记进《参数存储策略与参数清单》§二，并新建 devDocs 设计文档。

## 参考计划（批准版要点）

Phase 0 管理端 apiKey 脱敏 → Phase 1 云端 register/models+管理接口 → Phase 2 本地接入（selector `global:<name>`、models/list 分组、默认优先级 用户上次>sys:0>global:0）→ Phase 3 本地计费（websocket 三表：agent_llm_grant / agent_llm_usage_daily / agent_llm_code_used，软限额+防时钟回拨）→ Phase 4 充值闭环（云端额度包商品+充值码签发+本地兑换+后台手动授予）→ Phase 5 打磨。

## 关键改动点（文件）

- 已改：AgentController（GET 掩码/保存回填）、AgentLlmConfigStore（toMaskedLegacyString）、LLMUtil（maskApikey/maskLLMConfigApiKeys/llmAccessCheck 掩码）、ManageController（getSystemInfo/llmTest 脱敏）。
- 待改：UserLlmModelService.resolve()、AgentController models/list+stream/execute 计量接线、web/agent/index.html、manager systemLlm 页。
- 新增：util/Encrypt/AES.java、HMACSHA256.java；sales/AgentCloudController+AgentCloudStore；agent/llm/AgentCloudSupport+Factory+LLMUsageMeter；websocket/AgentCloudSupportImpl。

## 进展

- [x] 2026-12-01 方案 v3 批准
- [x] Phase 0 完成：4 处泄露点脱敏（config/llm-models GET 明文、legacy 串、llmAccessCheck 测试结果、ManageController getSystemInfo.do/llmTest.do）
- [x] Phase 1 云端：sales/AgentCloudController（register/models/admin 接口）+ AgentCloudStore（文件存储）+ MyInterceptor 白名单
- [x] Phase 2 本地接入：agent/llm 接口 + Class.forName 软加载工厂 + Bootstrap 注入桥；UserLlmModelService global: 分支与新默认优先级；models/list globalModels 组；LLMUsageMeter 计量 + 401 自愈
- [x] Phase 3 本地计费：websocket/AgentCloudSupportImpl（注册/拉取/AES解密/内存缓存 TTL12h + 额度三表 raw JDBC + 软限额 + 防时钟回拨 + 充值码验签兑换）；AgentController 前置校验/后置结算；三表登记 AgentDBTabNameMap（备份/导出/reset 生效）
- [x] Phase 4 前端与管理后台：agent 页全局分组/额度徽标/兑换/购买链接；manager systemLlm 页全局区块 + 用户额度管理；云端 adminIssueCode + web/sales/agentRecharge.html 购买页
- [x] 文档：参数清单 §2.1-A 登记新键 + 内存态 Key 特例；devDocs/全局大模型与额度计费方案.md
- [x] 编译验证：遵守 office 手册"禁止全量 javac"，显式编译全部改动文件（含 BaseController 表登记）零错误；main.js/agent 内联 JS node --check 通过
- [x] 本地验证指引：devDocs/全局大模型与额度计费方案.md §8（单机双角色：mxsdoc.conf 的 serverHost 指回本机，AgentCloud 接口在同一 WAR 内自演）；adminStatus 补充 serverSN 展示便于签发充值码

## E2E 验证结果（2026-12-02，dev Tomcat 8100 单机双角色）

环境：serverHost 指回 `http://127.0.0.1:8100`（mxsdoc.conf）；云端数据 `C:/DocSysSales/AgentCloud/`（models.json 用**假 Key**，服务商侧必然 401，不影响额度/注册/兑换链路验证；计量在 finally 结算故亦可验证）。

| # | 验证项 | 结果 |
| --- | --- | --- |
| 1 | 登录 Admin、/agent/cloud/status 初始态（supported/enabled/serverSN） | ✅ |
| 2 | /cloud/refresh → 向**自己**注册（sites/ 落盘 siteId+siteSecret）→ models.do 拉取 + AES 解密入内存（modelCount=2, keyEpoch=1, free=100000） | ✅ |
| 3 | /agent/models/list：globalModels 2 条**无 endpoint 无 apiKey**、rates、defaultSelector=sys:0（系统优先）、globalQuota、rechargeUrl 带 serverSN/userName | ✅ |
| 4 | 对话计量：1 次对话记 14040 tokens / 14040 积分（rate=1，请求字符估算含系统提示词）、todayModels 分模型明细、免费额度扣减 | ✅ |
| 5 | 额度拦截：models.json 免费额度调至 10000 < 已用 14040 → 流式返回"今日额度已用完…充值引导" | ✅ |
| 6 | 充值码：adminIssueCode 签发（复用既有 rootKey/密钥对）→ redeem 验签兑换 +500000 → **重放被拒**（code_used 唯一约束） | ✅ |
| 7 | 消费顺序：付费放行后第二次对话免费剩余 0、全部进付费（usedPaidToday=14114，paidRemaining=485886） | ✅ |
| 8 | 脱敏：/agent/config/llm-models 的 apiKey 与 legacy 串均为 `sk-****后4位` | ✅ |

发现并已修复/记录：
- **javac 必须带 `-g`**：否则 Spring 4 表单参数绑定 500（局部变量表缺失），已补进《本地开发Tomcat部署与启动指南.md》§5.2；
- Git Bash 调 `PublishDev.bat /r` 因反斜杠转义静默失败，需分两步（已记录同上）；
- Git Bash curl 发中文 JSON 会 400（编码被 MSYS 干扰），测试用 ASCII body 规避（产品无此问题，前端 fetch 正常）；
- 计量口径：估算含系统提示词/工具定义，单次对话 tokens 偏大——后续可增强为"provider usage 帧优先、字符估算兜底"（已列入遗留）。

**真实模型 E2E（用户指定：用原配置的两个 DeepSeek 模型模拟云端）**：从运行期镜像 docSysConfig.properties 解析出 deepseek-v4-flash / deepseek-v4-pro 的真实 Key（注意 Properties 转义 `\:` `\=`，脚本需反转义；Key 不落日志），以"DeepSeek Flash（全局）/ DeepSeek Pro（全局）"之名写入 models.json（flash 倍率1 / pro 倍率3，免费额度恢复 100000，keyEpoch=2）。真实对话验证：`global:deepseek-v4-flash` 流式返回 reasoning 分片 + done(status=completed) + 正常正文 —— **完整链路（内存 Key → 直连服务商 → 流式回推 → 计量扣减）端到端打通**。用量：3 次调用共 45293 积分（免费 31179 + 付费 14114，付费余额 485886），分模型明细正确。

遗留现场：dev Tomcat 保持运行中；mxsdoc.conf 的 serverHost 仍指向本机；models.json 为**真实 Key**（注意保管）。

## 与批准方案的偏差（已定案）

1. **云端存储改文件型**（{salesData}/AgentCloud/ 下 models.json + sites/）：放弃 ac_site/ac_model 建表——License 文件存储先例、免迁移、量级小。
2. **GlobalLlmService 放入 websocket 包**（原名 AgentCloudSupportImpl，商业版）：整条 Key+额度链路闭源；开源侧只留 `AgentCloudSupport` 接口 + `Class.forName` 软加载，开源构建优雅降级且零编译引用。
3. **充值收款为人工发码**（adminIssueCode.do，凭付款凭证）：支付宝自动签发留作后续（PayController goods 扩展）。
4. 用户额度授予 UI 采用 prompt 式输入（格式：用户名,积分,天数,备注），后续可升级为正式弹窗。

## 设计裁定（2026-12-02，用户）

- **全局模型费用由用户自理**：管理后台"全局大模型"区块只保留 启用开关 + 状态 + 手动刷新。已移除：免费额度下调配置（`llm.global.freeDailyCredits` 键及逻辑、AgentController 处理、后台 UI）、用户额度统计表、管理员手动授予（接口 `/agent/cloud/quota/list|grant`、接口方法 adminGrant/adminQuotaList、prompt 授予 UI 全部删除）。
- **token 用量移到 Agent 页用户自助查看**：quotaOverview 增加 todayModels 分模型明细；⚙模型→全局模型区展示 今日剩余/已用（积分、tokens、次数）+ 分模型明细。
- 免费额度政策完全由云端 models.json（含站点级覆盖）决定；本地超额验证步骤相应改为改 models.json。

## 2026-12-02 补齐：云端管理页（用户裁定：models.json 不能靠手工编辑）

- 管理后台"智能体设置"分组新增**全局大模型**菜单（与 AI接入设置 同级；`isSalesServer==1` + 超管可见——isSalesServer 由 SalesBase 类加载置 1，dev 实例天然满足）。涉及：sidebar.html 两处菜单、main.js 路由 case `agentCloudLlm` + 全套函数（模型 CRUD 内联表单/整份保存 keyEpoch+1/站点启停）、tmpl/agentCloudLlm.html + _en。
- 浏览器实测通过（IAB）：菜单出现、页面渲染（两模型 + 掩码 Key sk-5****15b4 + 倍率 + keyEpoch=2 + 站点表 ac_832c...）、内联编辑表单弹出（"留空则保留原 Key（sk-5****15b4）"提示正确）。截图功能超时未取，DOM 快照证据完整。
- 页面管理范围：模型（显示名/Key/标识/接入点/APIKey/倍率/参与免费/启停）+ 免费积分全局默认 + 站点启停；站点级额度覆盖/日封顶仍走 adminUpdateSite 接口（后续可加表单）。

## 2026-12-02 展示口径调整（用户裁定）

- Agent 页模型下拉**不再区分**系统模型/全局模型：全局模型并入"系统模型"分组，仅以 `（x倍率）` 标注积分消耗（如 `DeepSeek Pro（x3）`）；免费模型不显示倍率。额度徽标仅在选中消耗积分的模型时显示（已实测：选 global:deepseek-v4-pro 后显示"今日剩余 xx 积分（含充值 xx）"，选免费系统模型时不显示）。
- ⚙模型弹窗的额度区块更名"云端模型积分与充值"，模型行倍率标注统一为 `消耗积分 x{rate}`。
- 本地 models.json 展示名去掉"（全局）"后缀（数据层，正式云端配置同理）。

## 2026-12-02 交互重构（用户裁定 4 项）

模型选择器由原生 `<select>` 改为**自绘下拉**（`.model-dd-*`），并拆分独立弹窗：
1. "我的模型"分组头右侧 **⚙ 设置** 图标 → 打开"我的模型"弹窗（原模型管理弹窗的自定义模型部分，CRUD 不变）；
2. "系统模型"分组头右侧显示 **积分 剩余/总可用**（`554,707 / 585,886` 千分位格式，余额为 0 变红），点击 → 打开"积分与充值"弹窗（额度/今日用量分模型明细/充值码兑换/购买链接）；**积分与自定义模型彻底分为两个独立弹窗**（creditsDialog / myModelsDialog，原 modelDialog 删除）；
3. 工具栏右侧"⚙ 模型"按钮、选中收费模型时的底部积分徽标、modelVisionStatus 状态文本**全部删除**；
4. 每个模型行增高，带**备注行**：免费模型显示"图片输入(未)启用"，云端模型显示"消耗积分 xN · 图片输入(未)启用"——图片输入提示随行走，不再挂在工具栏。

交互：行点击选择并持久化 localStorage、面板自动关闭；点击面板外/Esc 关闭；两个分组头入口点击后先关面板再开弹窗。已浏览器实测（DOM 断言 + 截图）：面板结构/两入口/行选择/持久化/旧元素清除全部通过。Office 内嵌 Agent 复用同页自动生效。JS 校验通过、已发布。

## 2026-12-02 积分充值购买化改造（用户裁定：参考 License 购买，免兑换）

**设计确认**：有效期内重复购买 = 独立叠加 + 先到期先扣（不做余额合并/顺延——积分是消耗品，且每张证书独立对应订单便于退款审计）；积分页补分笔明细展示。

**实现**（P1 云端 / P2 本地 / P3 购买页，全部完成并 E2E）：
- 云端：GoodsFactory 新增商品 4"AI 积分包"（credits×period SKU 独立价格矩阵，⚠️ 静态字段必须声明在 static 块**之前**——踩坑：声明在后导致静态块 NPE、运行时 NoClassDefFoundError）；OrderReq 扩展 serverSN/userName；saveOrder 分支（积分单签发 entitlement 而非 license，licenseId 复用 entitlementId）；新建 sales/AgentCloudCredits（signCert 抽取，adminIssueCode 复用）；AgentCloudStore 扩展 entitlement 文件操作；updateOrderStatus 挂钩（Success→available、退款→refunded，License 订单静默跳过）；新接口 entitlements.do（HMAC 按站点+用户下发 available 证书）/claimAck.do（标记 claimed）/downloadCert.do（.mdocac 下载，未支付/退款拒绝）；白名单 4 项。
- 本地：接口加 syncEntitlements；impl 重构 applyCreditsCode（兑换/领取/导入三路共用）+ signedCloudPost（HMAC 签名 POST 助手）+ 60s/用户节流 + **已用证书也回执 ack**（防云端重复下发）；quotaOverview 加 grants 分笔明细；AgentController /cloud/quota 先 sync 再返回（响应带 sync 到账结果）。
- 前端：agentRecharge.html 重写为真实购买页（serverSN/userName 自动带入、套餐+价格矩阵静态定义需与 GoodsFactory 同步、initOrder→document.write 支付宝表单）；积分页 openCredits 异步 sync+到账 toast、付费积分分笔明细（剩余/共/到期日/来源）、.mdocac 证书文件导入入口；充值码保留为人工兜底通道。

**E2E 结果（单机双角色 + manualNotify 替代）**：下单(10W/¥10 与 50W×1年/¥240 两次) → entitlement 随单签发(status=created) → 模拟支付 → **quota 调用自动到账 credited=500000** → 节流复验(65s 后 credited=0) → 分笔明细三笔各自到期日正确 → 云端全部转 claimed(含历史已用补 ack) → downloadCert 200/1716B 且未支付拒绝下载 → 购买页渲染(serverSN/userName 带入、4×3 档位、价格联动) → 积分页 UI(到账后余额 1,154,707、明细、导入控件、购买链接)。
⚠️ manualNotify 的强制成功分支在代码里被无条件禁用（"too dangerous"），E2E 用直接置 entitlement 状态模拟支付回调；updateOrderStatus 钩子为一行直调代码。
⚠️ Git Bash curl 发含中文 JSON 会 400（sku 含"1月"），须落文件 --data-binary @file。

## 2026-12-02 计费模型简化（用户裁定：去每日刷新，参考 DeepSeek 充值页）

**旧模型**（每日免费刷新 + 付费分笔）→ **新模型**：每用户**一次性初始赠送额度**（云端政策 `policy.initialCredits`，models.do 兼容旧键 freeDailyCredits）+ **充值余额**（金额制：1 元=1 万积分，充值积分 1 年有效）+ **消耗记录**（usage_daily 按日按模型聚合，倒序 30 条）。无每日刷新、无防时钟回拨需求。

- 云端：GoodsFactory 积分包改**单价制**（sku="credits:10K#period:1年"，goodsNum=充值金额元数，价格矩阵单值 ¥1/万积分）；AgentCloudCredits.generateEntitlement credits=单价×goodsNum；models.do 输出 policy.initialCredits + siteInitialCredits 覆盖；云端管理页政策字段同步改名"初始赠送额度"。
- 本地 impl：checkQuota 改余额制（balance≤0 拒绝"积分余额不足，请充值"）；recordUsage 全额从 grants 扣（credits_free 弃用置 0，仅历史兼容）；删除 effectiveFreeQuota/effectiveDate/modelAllowFree；新增 **ensureInitialCredits**（synchronized 幂等，bonus 笔/永久）；quotaOverview → {initialCredits, balance, grants 分笔, records 消耗记录}；站点级 dailyCapCredits 防刷保留。
- 前端：模型下拉分组头改"**余额 xxx**"；积分弹窗 DeepSeek 风（余额卡：大字余额+分笔小字+充值按钮 → 购买页；消耗记录表格：日期/模型/tokens/次数/消耗积分；兑换码/证书导入折叠为"人工兜底通道"）；**agentRecharge.html 最终版完全复刻官方购买页骨架**（select.html/payProfessional.html 同款：MxsDoc header+shadow、panel"安全结算"+paper-plane 图标+订单表、金额档位 -/+ 步进器（amountList 10~5000 元）、到账积分联动、支付宝 payment-options.png 渠道块、panel"付款信息" form-horizontal 个人/公司 radio+邮箱+姓名电话+充值按钮；依赖 ../static/bootstrap、frontpage.css、font-awesome、jquery）——用户裁定：必须与官方购买页风格一致避免"不正规感"。

**E2E**：刷新政策(initialCredits=100000) → quota 自动发放 bonus 100000（balance=1,185,886，四笔 grants 含赠送长期）→ 消耗记录两条流水 → 下单 ¥10(goodsNum=10) → 证书 100,000/365天 → flip → 自动到账 +100,000（balance=1,285,886）→ 云端 claimed。浏览器：下拉"余额 1,285,886"、余额卡+分笔+3 行记录表+充值按钮+折叠兜底、购买页 5 档预设+自定义+500,000 积分联动，均截图。

## 2026-12-02 四项修正（用户反馈）

1. 商品名 "MxsDoc 全局大模型 积分充值" → "MxsDoc 大模型 积分充值"；删除底部"自动到账"说明段。
2. **有效期反转**：充值积分改**永久有效**（sku "credits:10K#period:永久"，证书 validDays=0=永久，全链路 signCert/applyCreditsCode/adminIssueCode 支持 0；grant expire NULL）；赠送积分改**限期**（政策 `bonusValidDays` 默认 30 天，ensureInitialCredits 写 expire）。分笔小字同步：充值(永久)、赠送(date到期)。历史已入账 grants 保持原 expire 不动。
3. **公司切换 bug 修复**：补公司名称输入框（companyNameGroup，选公司显示/选个人隐藏）+ radio change 绑定 + pay() 携带 companyName（公司身份时 buyerName 取公司名）+ 公司必填校验。
4. E2E：¥20 公司身份下单（validDays=0）→ 自动到账 200,000（grant expire=None）→ 删 bonus 行重发 → 新赠送 100,000 带 expire 2027-01-01（30天）→ 购买页四项 DOM 断言通过（商品名/说明已删/公司切换显隐/永久文案）。

- UI 追加（同日多轮）：模型选择与权限模式/工具按钮**分两行**（第一行模型独占、第二行模式+帮助/技能/设置，input-bottom-bar 改 flex-column）——解决 Office 内嵌 Agent 面板中下拉被遮挡的问题；充值页默认档 ¥10。

## 2026-12-02 文案与 UI 粗糙点清理（用户反馈：业余文案与粗糙 UI）

- **文案源头确认**：业余/啰嗦文案均出自本功能实现时随手写的工程师视角文案（含"人工兜底通道"等内部术语）——已清理积分弹窗三处（summary 去括号注释、兑换码 placeholder 纯净化、证书导入 label 简化为"积分证书文件"）。
- **命令帮助弹窗整体移除**（用户裁定：命令说明无必要，问智能体或用图形界面）：helpBtn 按钮、helpDialog 弹窗、Ctrl+H 快捷键、helpSearch 绑定及 showHelpDialog/renderHelpCommands/renderDefaultHelp 三个死函数全部删除。⚠️ 踩坑：删弹窗时遗留 helpSearch 事件绑定 → null 引用中断整个初始化脚本（模型列表空白）——已彻底清理并复验（6 模型/配额入口/弹窗全部恢复）。allSkills 数据由技能市场加载兜底，无功能回归。
- **设置弹窗记忆编辑框美化**：loadUserMemory 重写为卡片式（.memory-card：浅底卡片 + key 标题 + 统一样式 textarea（圆角/边框/focus 高亮）+ 右对齐按钮组：保存=主色/删除=次色）。
- **技能弹窗"我的可复用流程"分区化**：loadWorkflows 重写为独立分区容器（.flow-section：分区头"我的可复用流程 + N 条" + 灰底分隔；流程项 .flow-item 卡片 + **状态徽标**（待审阅=橙/可使用=绿/已停用=灰）+ 步骤折叠 + 操作按钮组），归属清晰。

- **管理员配置迁移（用户裁定：专业参数不进用户设置弹窗）**：Agent 设置弹窗的"管理员：权限与全局配置"区（执行轮数上限/追加绝对保护/内置保护展示）整体移除（HTML+loadAdminPermissionConfig/saveAdminPermissionConfig+绑定），迁移至**管理后台 → 智能体设置 → 执行参数**子菜单（sidebar 两处 + main.js 路由 agentParams + tmpl/agentParams.html/_en，接口复用 /agent/config/admin-permission，保存后新请求生效）。已浏览器实测：菜单出现、参数加载（maxTurns=0、内置保护 delete_repos）、中英模板齐。

## 2026-12-02 提示词管理打不开修复（用户报告）

**根因**：`/agent/config/system-prompt` 500 = `NoSuchMethodError: ToolDefinition.<init>(Builder, ToolDefinition)V`——**Eclipse 与 javac 混合编译产物冲突**（用户 Eclipse 测试期间把一批类编进工作区 WEB-INF/classes，与此前 javac 编译的类混杂；两个编译器对 Builder 合成构造器生成方式不同）。另发现一个**源码半成品**：`BussinessController:6756` 调 `revertRealDocHistory` 缺第 20 参 `expectedCurrentCommitId`（"撤销AI本轮修改"功能加参时漏改此调用点）——补 `null`（该方法全程 null 安全，null=跳过期望版本校验，等同旧行为）。
**修复**：清理 classes 中全部非 office 的 .class（1101 个）→ 用 javac **统一重编全部非 office 源码**（551 文件；剔除 `agent/office/*Support*` 桥接类与 Test*——前者依赖未移植完的 `office.t.a` 混淆包且无生产引用）→ publish + 重启。验证：system-prompt 200（success:true，页面正常渲染）、models/list、cloud/quota、admin-permission 全部 200。
**教训入部署指南待办**：Eclipse（output=WEB-INF/classes）与终端 javac 混用后，发布前应统一重编非 office 全量，避免混合产物。

## 2026-12-03 模型参数统一 + 全局大模型弹窗化（用户裁定后开工）

**统一参数矩阵**（公共=显示名/模型标识/接口地址/APIKey留空保留/图片输入/高级参数；特有=系统"启用"、全局"模型Key+积分倍率"）：
1. **全局大模型弹窗化**：新建 agentCloudLlmModelEdit.html/_en/.js（qiao.bs.dialog，与 AI接入设置同一交互：字段=名称/Key(编辑禁改)/标识/地址/Key留空保留/图片输入/高级参数(temperature/maxTokens/kv)/倍率/启用），main.js 改 add/edit→showPanel→validate→apply 三段式，删内联表单；列表列"免费额度"→"图片输入"。
2. **AI接入弹窗补图片输入**：systemLlmModelEdit.html/_en 加 checkbox（settings.supportsVision），js 收集 + main.js 回填。
3. **我的模型补高级参数**：modelForm 加勾选区块（mfUseAdvanced/temperature/maxTokens/kv），collectMfSettings 组 JSON 字符串走 settings 参数；**models/list 后端附带用户模型 settings**（否则编辑回填丢失）。
4. **allowFree 全链路删除**（计费v2后无实际作用）：云端 buildModelsData、本地 GlobalModel/解析/列表组、Agent页备注、云端管理页、models.json 数据；历史数据兼容（本地不读该键）。
验证：编译/JS 全过；浏览器断言（弹窗字段齐、Key禁改、Key掩码placeholder、allowFree 消失、列表列、AI接入 vision、我的模型高级参数区块）。

- **我的模型弹窗细化（2026-12-03）**：新增/编辑表单从 myModelsDialog 内嵌改为**独立叠加弹窗 modelFormDialog**（z-index 1100，打开/关闭不关父弹窗，mfCancelBtn/×/保存成功三条关闭路径）；列表"编辑/删除"按钮加 white-space:nowrap + flex:none 修复文字竖排（实测 63×37px 横向）。

- **我的模型弹窗修复（2026-12-03 用户报告：新增/编辑无反应、删除无确认）**：根因=前一轮 python 迁移把 modelFormDialog 误插进 skillsDialog 内部（父 overlay 不 active 时 display:none 连带隐藏）+ myModelsDialog 的 dialog-body 少闭合标签。修复：摘出误插块、补 body 闭合、弹窗移到 myModelsDialog 之后平级。**教训：用 python regex 迁移 HTML 块必须校验插入点的上下文标签配平**。另：deleteModel 加 uiDialog 确认（"确定删除此模型？删除后不可恢复。"）。复验：新增/编辑弹窗真实可见（1280x720 overlay）、取消/保存路径正常、删除出现确认框且可取消。

## 遗留 / 后续

- 充值自动支付闭环（goods"AI 额度包" + pay notify 自动签发）。
- 发现的既有缺口（非本次范围）：`agent_config`/`user_custom_llm_models` 未登记 AgentDBTabNameMap，不参与自动备份导出，建议补齐。
- 按站点独立 Key 模式（多 Key 服务商）。
- 云端 models.json 维护目前走 admin 接口/直接编辑文件，可视化页面可后续补。


## 生效约束 / 风险

- 保存回环依赖 fillApiKeyFromStored 按 id 回填（新模型必须输完整 Key，老模型留空/掩码=沿用）。
- llmTest.do 序列化掩码副本，真实 Key 对象保留给访问测试（勿改回）。
- 开源构建不得编译期引用 websocket 新类（只能 Class.forName 字符串）。
