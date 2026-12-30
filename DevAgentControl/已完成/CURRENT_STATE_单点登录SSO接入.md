# CURRENT_STATE_单点登录SSO接入（工作卡）

> 状态：**✅ 已完成并归档（2026-12-30）**：单测 188 + 接口级 + 浏览器 E2E 全过，用户验收通过（登录/统一注销/切账号实测），完整提交 `d9df75196`（58 文件；此前 `044c9e8fd` 为中途快照，已 amend 补全）。**遗留**：真实认证中心联调——等高校 appkey/appsecret，管理页填入即可（零代码改动）。
> 方案文档：`devDocs/单点登录SSO配置方案.md`（§2 裁定 D1–D5 / §3 流程 / §4 配置模型 / §5-6 设计 / **§11 实施记录：文件清单、偏离增补、验证结果、踩坑**）
> 必读：`CLAUDE.md`（编译/验证/dev 实例纪律）、`devDocs/参数存储策略与参数清单.md`（动参数前必读）、`devDocs/LDAP配置改造方案.md`（外部身份→本地用户策略先例）、`devDocs/短信服务多运营商配置方案.md`（Provider 范式先例）

## 任务

为 MxsDoc 增加**可配置、可扩展**的单点登录能力（管理后台「系统管理 → 单点登录」），首个对接对象是某高校「统一身份认证系统 V5.0」（正方软科、Apereo CAS 内核，接入文档 `统一身份认证系统V5.0接入指南_v1.1.pdf`），文档要求「支持单点登录 + 支持统一注销」。

## 用户裁定（2026-12-29）

- **D1** 协议：**OAuth2 + CAS**。SAML2.0 **不实现、不排期**（OpenSAML 需十余个 jar，不划算），仅在接口/枚举/管理页预留扩展点。
- **D2** 版本：**仅企业版**（非企业版可保存配置，登录入口不生效并提示）。
- **D3** 统一注销：退出 MxsDoc **默认同时跳转认证中心注销**，每个认证源可关。
- **D4** 联调：先写**本地模拟认证服务器**做端到端验证；拿到 appkey 后管理页填入即切真实环境。
- **D5** 用户策略：默认**首次登录自动创建本地用户**（`createType=11`，禁止本地密码登录，同 LDAP）；按认证源可关；登录面板默认保留本地账号登录。

## 关键设计结论

| 角色 | 位置 | 说明 |
| --- | --- | --- |
| 权威源 | `system_setting.name='sso.config'` | `{version, enabled, baseUrl, localLoginEnabled, autoRedirect, providers:[...]}` JSON；**无 properties 镜像、单轨、保存即生效** |
| state 密钥 | `system_setting.name='sso.stateSecret'` | 首次使用 `seedIfAbsent` 自动生成；集群各节点共享 |
| 入口/回调 | `GET /DocSystem/Sso/login.do?id=P&redirect=R` | 无 code/ticket → 302 认证中心；有 → 验 state、换用户、建会话、302 到 R（默认 `web/projects.html`） |
| 业务系统退出地址 | `GET /DocSystem/Sso/logout.do?id=P` | 清本地会话 → 302 `web/index.html` |
| 登录面板数据 | `GET /DocSystem/Sso/providers.do` | 公开接口：启用认证源 `[{id,name,loginUrl}]` + `localLoginEnabled` + `autoRedirect` |
| 本地用户 | `User.createType = 11`（`UserCreateType_SSOLogin`） | 复刻 `ldapLoginCheck` 的自动建号策略；`defaultLoginCheck` 拒绝本地密码登录 |
| 管理接口 | `Manage/getSystemSsoConfig.do` / `setSystemSsoConfig.do` / `testSystemSsoProvider.do` | 均 `superAdminAccessCheck(authCode,"docSysInit",…)` |

- 单点请求地址 = 回调地址 = `{外部访问地址}/DocSystem/Sso/login.do?id={认证源id}`（`id` 缺省取第一个启用的认证源）。
- state = `base64(providerId|redirect|过期|nonce[|lang]) + "." + HMAC-SHA256`，10 分钟有效；redirect 目标只取自签名载荷（防开放重定向）；英文站发起带 `lang=en`（失败跳英文提示页、登录后回英文页、注销回英文首页）。
- 协议差异全部配置化：`attributes` 三形态通吃、`tokenMethod` GET/POST_FORM/POST_BASIC、`profileTokenIn` BOTH/QUERY/BEARER。
- 安全：换 token 零重试；CAS XML 关 DOCTYPE/外部实体；日志不记 secret/code/token；SSO 用户不写 remember-me cookie。

## 生效约束

- 开发实例只用 `C:\TomcatForDocSysDev`（`PublishDev.bat` / schtasks 方式重启），**绝不碰 `C:\MxsDoc`**；部署前先查 8100 是否被用户 Eclipse 占用。
- 编译：`javac -g -encoding UTF-8 -d WebRoot/WEB-INF/classes`，只编改动文件。
- 不引入任何新 jar；不改 `UserController.login`；`sales`/`websocket` 子模块不动。
- 参数相关：新键须登记到 `devDocs/参数存储策略与参数清单.md` §2.1-A（已登记 `sso.config` / `sso.stateSecret`）。
- **CRLF 文件别用 Git Bash `sed -i`**（会把整文件改成 LF，见方案 §11.4-1）。

## 当前进展（2026-12-29）

- [x] 调研：LDAP 实现、登录/会话/注销机制、配置存储体系、管理后台范式（结论见方案 §1）
- [x] 方案与裁定 D1–D5；方案文档 + 本工作卡
- [x] 后端核心 `commonService/sso`（`SsoProviderType`/`SsoProvider`/`SsoConfig`/`SsoProviderConfig`/`SsoUser`/`SsoException`/`SsoAttrUtil`/`SsoState`/`SsoUrls`/`SsoProviders`/`SsoProbe` + `impl/OAuth2Provider`/`impl/CasProvider`）
- [x] `service/sso/SsoConfigStore`（load/save/validate/normalize/findProvider/getOrCreateStateSecret）
- [x] 纯 Java 单测 **188 项全过**：`TestSsoCore` 86、`impl/TestSsoProviders` 66、`service/sso/TestSsoConfigStore` 36
- [x] 后端集成：`SsoController`（login/logout/providers）、`BaseController`（`setupLoginSession`/`clearLoginSession`/`createType=11` 拒绝本地登录）、`UserController.logOut` 返回 `ssoLogoutUrl`、`MyInterceptor` 白名单、`ManageController` 三个管理接口、`SysConfigController.JSON_OBJECT_KEYS`
- [x] 用户端前端：`login.html(_en)`/`login.js`/`logon.js`/`ssoResult.html(_en)`/`en.js`/版本号（`logon.js?v=20261230`、`login.js?v=20261230`）
- [x] 管理后台：`sidebar(_en)`/`main.js`（含 **`showErrorMessage` 修复**）/`systemSso.html(_en)`/`systemSsoProviderEdit.html(_en)+js`/`style.css`（标签列与弹窗布局修正）/`en.js`
- [x] 本地模拟认证服务器 `scripts/sso-mock-idp/mock_idp.py`（9090）
- [x] 编译 + PublishDev + schtasks 重启 dev Tomcat（8100 核实为 dev 实例，父链 cmd→svchost）
- [x] 接口级端到端（curl）全过：OAuth/CAS 全流程、自动建用户、本地登录拒绝、`autoCreateUser=false`、统一注销、`logoutMode=local`、业务系统退出地址、篡改/缺失 state、非法跳转、未知/停用认证源、`access_denied`、全局开关、连通性测试、权限控制、`lang=en` 各路径
- [x] 浏览器实测（ZCode 内置浏览器）全过：管理页（列表/全局表单/新增校验/编辑回填/协议切换/弹窗内 + 行内测试报告/启停/置顶/删除确认/全局保存，中英文）；用户端（登录框按钮、OAuth/CAS 点击全流程落地、统一注销→认证中心→首页、`localLoginEnabled=false`、`autoRedirect=true`、错误页中英文、英文站登录回 `projects_en.html`、英文站退出回 `index_en.html`）
- [x] 文档收尾：参数清单 §2.1-A 登记、方案 §11 实施记录、本工作卡、CLAUDE.md 指向
- [x] **用户验收通过**（2026-12-30）：管理页、登录框按钮、统一注销、mock 登录页切账号（testuser/teacher1/student9）均实测 OK
- [x] 提交：`d9df75196`【NewFeature】单点登录（SSO）实现（58 文件，工作区干净）
- [x] **验收后增补（2026-12-30，用户提出）：「认证源ID」可指定**。原来新增认证源一律自动生成随机 id，导致单点请求地址（`…/login.do?id=<随机串>`）必须等服务器上建好认证源才知道，申请表没法提前填全。现认证源编辑弹窗新增「认证源ID」输入框（zh/en）：可先定一个（如 `sso-main`）填进申请表，到服务器上配置同一个即可；留空仍自动生成；编辑时清空=沿用原 id、改动=地址随之变。校验：`[A-Za-z0-9_-]{1,64}`（前端 `validateSystemSsoProvider` + 后端 `SsoConfigStore.validate` 按**原文**校验——normalize 会把非法 id 静默换成随机值，那对"想让地址可预期"的场景是坑）+ 不与其它认证源重复（大小写不敏感，与后端口径一致）。改动：`SsoConfigStore.java`、`TestSsoConfigStore.java`（36→40 项）、`systemSsoProviderEdit{,_en}.html`、`systemSsoProviderEdit.js`、`main.js`（fill/validate/apply 三处）、`lang/en.js`、`main.html`（版本号 20261230）。**未提交，待用户验收后一并提交。**
- [ ] **真实认证中心联调（进行中，2026-12-30 现场联调）**：
  - 学校服务器已部署 MxsDoc：`http://172.16.6.110:8100/DocSystem`（企业版，Admin/Admin），SSO 已用 mock 联调打通（登录/自动建号/统一注销全过）。
  - **真实 appkey/appsecret 已配置就位（2026-12-30，值不写入本文档）**：mock 已用 `--app-key/--app-secret` 参数以正式密钥运行，服务器认证源 `sso-main` 的 clientId/clientSecret 已换成正式值并用 teacher1 全流程验证通过。**只剩最后一步**：学校登记完「单点请求地址」「业务系统退出地址」后，管理页编辑 `sso-main` 把四个地址换成真实认证中心（向学校要 authorize/accessToken/profile/logout 或基础地址 + 调试账号）→ 测试连通性 → 调试账号走登录/退出。
  - 联调期 mock 命令（在你电脑跑）：`python scripts/sso-mock-idp/mock_idp.py --port 9090 --host 0.0.0.0 --allow "http://172.16.6.110:8100/DocSystem/"`（`--allow` 是 2026-12-30 新增参数：模拟正方"redirect_uri 必须在登记的应用访问地址范围内"校验，mock_idp.py 改动未提交）。
  - 你的电脑内网 IP 当时为 `10.66.78.127`（DHCP，重连会变；变了只需管理页原地改四个地址）。

## dev 实例当前状态（供后续联调）

- SSO 配置：`enabled=true`、`baseUrl=http://localhost:8100`、`localLoginEnabled=true`、`autoRedirect=false`；两个认证源都指向 mock：`学校统一身份认证`（OAuth2.0，GET，统一注销开）、`CAS测试`（CAS，只退本系统）。
- mock 认证中心（当前为**弹登录页**模式，可切账号）：`python scripts/sso-mock-idp/mock_idp.py --port 9090`；用户 `testuser`/`teacher1`/`student9`，密码 `test`；appkey `mock_app_key`/`mock_app_secret`。要免输密码加 `--auto --auto-user <用户>`。
- 测试建出的用户：`testuser`(13)、`T0001`(14)、`S0009`(15)，`createType=11`；需要可直接删。
- 管理员 `Admin/Admin`；`system_setting` 里 `sso.config`、`sso.stateSecret` 两行。

## 下一步

（无——等高校 appkey/appsecret 到位后按上面遗留项联调即可）
