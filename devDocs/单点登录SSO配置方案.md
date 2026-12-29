# 单点登录（SSO）统一身份认证接入方案（OAuth2 + CAS，可配置可扩展）

> 状态：**已裁定，实施中**（调研 2026-12-29，裁定 D1–D5 同日）
> 目标：为 MxsDoc 增加**可配置、可扩展**的单点登录能力，首个对接对象是某高校「统一身份认证系统 V5.0」（正方软科、Apereo CAS 内核），接入文档要求「支持单点登录 + 支持统一注销」。
> 裁定：D1=OAuth2 + CAS（SAML 不实现、不排期，仅预留扩展点）、D2=仅企业版、D3=退出默认同时注销认证中心（可关）、D4=先本地模拟认证服务器验证、D5=默认自动创建本地用户（可关）。
> 参照先例：`devDocs/LDAP配置改造方案.md`（外部身份→本地用户策略、配置存储范式）、`devDocs/短信服务多运营商配置方案.md`（Provider 接口 + 枚举 + impl 范式）。
> 工作卡：`DevAgentControl/CURRENT_STATE_单点登录SSO接入.md`

---

## 1. 背景与调研结论

### 1.1 对方系统

- 正方软科「统一身份认证系统 V5.0」（接口后缀 `.zf`），内核是 Apereo CAS；文档给出 OAuth2.0 / CAS Client / SAML2.0 三种接入方式，**推荐 OAuth2.0**。
- 对照同款系统公开文档（湖南大学 `cas.hnu.edu.cn/application/online/document.zf`、华东师大开发者平台）确认的协议差异（文档未写清但决定实现）：
  - `profile` 的 `attributes` 有**三种形态**：正方 `[{"CODE":..},{"XM":..}]`、普通对象 `{"XM":".."}`、标准 CAS `{"XM":[".."]}` → 解析器必须通吃，属性名大小写不敏感。
  - `accessToken` 端点：正方 **GET+query**；其它系统 POST+form 或 HTTP Basic → 必须做成配置项。
  - `code` 仅 **10 秒**有效且一次性 → 换 token 零重试、立即执行。
  - 「单点请求地址」必须包含注册的服务器地址，`redirect_uri` = 单点请求地址；「业务系统退出地址」供认证中心/门户反向注销。
  - 返回属性字段：`CODE` 学工号、`XM` 姓名、`DZYX` 电子邮箱、`YHLX` 用户类型、`DWH/DWMC` 机构、`ZJHM` 证件号等。
  - 错误码（文档七）：4001 appkey 有误 / 4003 code 无效或过期 / 4005 access_token 无效 / 4006 未允许此方式接入 / 4007 身份认证失败 / 4008 用户访问受限 / 4013 IP 受限。

### 1.2 MxsDoc 现状（与预期不同的几点）

| 事实 | 影响 |
| --- | --- |
| 前端 = jQuery + art-template（非 Vue）；工程 = Eclipse 动态 Web 项目（非 Maven）；JDK 8 / Spring 4.3.8 / fastjson 1.2.83 | **无需引入任何新 jar**：`SimpleHttpClient` + fastjson + JDK XML 即可 |
| LDAP 不是独立登录入口，是 `/User/login.do` 内部分支；首次登录自动建用户 `createType=10`，`defaultLoginCheck` 拒绝其本地密码登录 | SSO 完整复刻这套「外部身份→本地用户」策略，新类型 `createType=11` |
| 会话纯靠 HttpSession（`login_user`）；所有页面加载时调 `getLoginUser.do` | SSO 回调建立会话后直接 302 到前端页面即可，**前端不需要存任何状态** |
| 已有「配置存储 + 策略接口」范式：`system_setting` 存 JSON（`LdapConfigStore`）、`SmsProvider`/`MailProvider` 接口 + 枚举 + impl | 照抄 |
| 系统不知道自己的外网地址（反向代理后面拿不到） | 新增「系统外部访问地址」配置来拼 `redirect_uri` |
| 非 AJAX 请求经 `MyInterceptor.allowedUrl` 白名单放行 | 新公开端点必须登记 |
| remember-me cookie `dstoken` 存的是可逆密码，且每次页面加载都重跑 `loginCheck` | SSO 用户**永不**写 remember-me cookie |

---

## 2. 裁定（D1–D5）

| # | 决策 | 结论 | 理由 |
| --- | --- | --- | --- |
| D1 | 协议范围 | **OAuth2 + CAS**；SAML2.0 不实现、不排期 | OpenSAML 需新增十余个 jar、ProGuard 排除、SP 证书管理、测试需真实 IdP；对方文档不推荐且高校主流是 CAS 系（都提供 CAS/OAuth 入口） |
| D2 | 版本限制 | **仅企业版**（非企业版可保存配置，登录入口不生效并提示） | 与 LDAP 一致 |
| D3 | 统一注销 | 退出 MxsDoc 时**默认同时跳转认证中心注销**；每个认证源可关 | 满足「支持统一注销」 |
| D4 | 联调条件 | 先写本地模拟认证服务器做端到端验证；拿到 appkey 后管理页填入即切真实环境 | 尚未拿到 appkey/调试用户 |
| D5 | 用户策略 | 默认**首次登录自动创建本地用户**（`createType=11`，禁止本地密码登录）；按认证源可关；登录面板默认保留本地账号登录 | 与 LDAP 一致 |

---

## 3. 总体流程

```
浏览器                         MxsDoc 后端                                认证中心
  │ GET /DocSystem/Sso/login.do?id=P&redirect=R │                              │
  │────────────────────────▶│ 无 code/ticket → 生成签名 state              │
  │                          │─── 302 authorize?client_id&redirect_uri&state ──▶│
  │◀── 认证中心登录页 / 已有 SSO 会话则直接回跳 ────────────────────────────────│
  │◀── 302 /DocSystem/Sso/login.do?id=P&code=X&state=S ───────────────────────│
  │────────────────────────▶│ 校验 state → code 换 token → profile → 映射本地用户
  │                          │ → session.login_user → addSystemLog           │
  │◀────── 302 到 R（默认 web/projects.html）──│
```

- **单点请求地址 = 回调地址** = `{外部访问地址}/DocSystem/Sso/login.do?id={认证源id}`。一个 URL 同时承担入口与回调；`id` 缺省取第一个启用的认证源（兼容认证中心要求 redirect_uri 不能带参数）；另留 `redirectUri` 覆盖项。
- **业务系统退出地址** = `{外部访问地址}/DocSystem/Sso/logout.do?id={认证源id}`。
- 管理页直接展示这两个地址供复制（对方申请表要填）。
- CAS provider 走同一骨架：入口 `casLoginUrl?service=…`，回调 `?ticket=ST-…` → `GET {prefix}/p3/serviceValidate` 解析 XML。

---

## 4. 配置模型

`system_setting` **单键 `sso.config`**（JSON）。按 `devDocs/参数存储策略与参数清单.md` 硬约束：**无 properties 镜像、单轨、保存即生效**（经 `SystemSettingService` 60s 缓存，写时失效）。另加 `sso.stateSecret`（state 签名密钥，首次使用 `seedIfAbsent` 自动生成，集群各节点共享）。

```jsonc
{ "version": 1,
  "enabled": true,
  "baseUrl": "https://docs.xxx.edu.cn",   // 系统外部访问地址（拼 redirect_uri）；空=按请求头推导(X-Forwarded-Proto/Host)
  "localLoginEnabled": true,              // 保留本地账号密码登录
  "autoRedirect": false,                  // 未登录时自动跳 SSO（不弹登录框）
  "providers": [{
    "id": "…", "name": "学校统一身份认证", "type": "oauth2" | "cas", "enabled": true,
    "autoCreateUser": true, "logoutMode": "sso" | "local",
    "usernameAttr": "CODE", "realNameAttr": "XM", "emailAttr": "DZYX",   // 缺省：attributes[id] 兜底
    "redirectUri": "",                    // 覆盖回调地址（通常留空）
    // type=oauth2
    "authorizeUrl", "tokenUrl", "profileUrl", "logoutUrl", "clientId", "clientSecret", "scope",
    "tokenMethod": "GET" | "POST_FORM" | "POST_BASIC",       // 正方=GET
    "profileTokenIn": "BOTH" | "QUERY" | "BEARER",           // 默认 BOTH：query access_token + Bearer 头同时带
    "logoutRedirectParam": "service",
    // type=cas
    "casServerUrlPrefix", "casLoginUrl", "serviceValidateUrl", "logoutUrl"
  }] }
```

---

## 5. 后端设计

### 5.1 新增 `src/com/DocSystem/commonService/sso/`（镜像 `commonService/sms`）

| 类 | 职责 |
| --- | --- |
| `SsoProviderType` | 枚举 `OAUTH2`/`CAS`（code、displayName、requiredFields、`fromCode`）；管理页协议下拉由后端返回 |
| `SsoProvider` | 接口 `buildLoginUrl(config, callbackUrl, state)` / `handleCallback(config, request, callbackUrl)` —— **未来协议的扩展点** |
| `impl/OAuth2Provider` | 换 token（GET / POST_FORM / POST_BASIC）→ 取 profile；`SimpleHttpClient.execute(req, 10000, 0)` 零重试；兼容 `access_token` 与错误 `{error|errorcode, error_description|errormsg}`，错误码对照文档七给中文提示 |
| `impl/CasProvider` | service 必须与校验时逐字节一致（state/id 放进 service 查询串，校验时用同一串还原）；XML 解析关 DOCTYPE/外部实体 + `FEATURE_SECURE_PROCESSING`（防 XXE） |
| `SsoAttrUtil` | attributes 三形态归一化为 `Map<String,String>`（键大小写不敏感、数组取首值）；取值链：配置的 attr → `id` → `username`/`sub`/`name` |
| `SsoState` | `state = base64(payload) + "." + HMACSHA256.hex(secret, payload)`，payload=`providerId|redirect|过期时间|nonce`，10 分钟有效；redirect 目标来自签名载荷而非 URL → 天然防开放重定向，且无状态、集群安全 |
| `SsoConfig` / `SsoProviderConfig` / `SsoUser` / `SsoException` | POJO（派生 getter 加 `@JSONField(serialize=false, deserialize=false)`，见 `MailSmtpConfig.java:125` 的坑） |

### 5.2 新增 `src/com/DocSystem/service/sso/SsoConfigStore.java`（`@Component`）

`load()` / `save()` / `validate(config, docSysType)` / `getEnabledProviders()` / `findProvider(id)` / `getOrCreateStateSecret()`。

### 5.3 新增 `src/com/DocSystem/controller/SsoController.java`（`@RequestMapping("/Sso")`）

- `login.do`：入口 + 回调。入口校验 provider 启用 → 校验 `redirect`（必须以 `/DocSystem/` 开头、无 `//`、无 `\`）→ 生成 state → 302。回调：验 state → `provider.handleCallback` → 解析本地用户 → 建会话 → `addSystemLog`（只记认证源 id + 用户名，**不记 secret/code/token**）→ 302 到 redirect。失败 → 302 `web/ssoResult.html?error=…`。
- `logout.do`（业务系统退出地址，GET）：清本地会话 → 302 `web/index.html`。
- `providers.do`：公开接口，返回 `{providers:[{id,name,loginUrl}], localLoginEnabled, autoRedirect}`。

### 5.4 本地用户映射（复刻 `BaseController.ldapLoginCheck`）

`getUserByName` → 不存在且 `autoCreateUser` 则 `checkSystemUsersCount` → `userCheck(user,false,false,rt)` → `pwd=MD5(随机)`、`createType=UserCreateType_SSOLogin(11)`、`createTime` → `userService.addUser` → 重读 id → `checkIfClientNetworkIsSafeForUser`；realName/email 以认证中心为准（仅会话内）；不自动创建则报「账号未开通，请联系管理员」。

### 5.5 修改既有文件（最小化）

- `BaseFunction`：`UserCreateType_SSOLogin = 11`
- `BaseController`：`defaultLoginCheck` / `isTelUsed` / `isEmailUsed` 增加 `createType==11`；新增 `setupLoginSession` / `clearLoginSession`。**不改 `UserController.login`**
- `UserController.logOut`：清除前若 `session.sso_provider_id` 存在且认证源 `logoutMode=sso`，`rt.setData(ssoLogoutUrl)`
- `MyInterceptor.allowedUrl`：`Sso/login`、`Sso/logout`、`Sso/providers`
- `ManageController`：`getSystemSsoConfig.do` / `setSystemSsoConfig.do` / `testSystemSsoProvider.do`（均 `superAdminAccessCheck`）
- `SysConfigController.JSON_OBJECT_KEYS`：加 `sso.config`

---

## 6. 前端设计

**用户端（jQuery）**：`web/login.html`+`_en` 增 SSO 按钮容器；`web/login.js` 调 `Sso/providers.do` 渲染；`web/js/logon.js` 的 `showLoginPanel()` 支持 `autoRedirect`、`logout()` 识别 `ssoLogoutUrl`；新增 `web/ssoResult.html`+`_en` 错误页；`web/lang/en.js` 词条；相关脚本引用加 `?v=`。

**管理后台（art-template + bootstrapQ）**：系统管理组加「单点登录」菜单；`tmpl/systemSso.html`+`_en`（全局设置 + 认证源表格 + 两个地址复制框）；`systemSsoProviderEdit.html`+`_en`+`.js`（基本信息 / 协议端点按 type 切换 / 属性映射 / 用户策略 / 注销策略 / 连通性测试）；`main.js` 路由与一组函数（照 LDAP 段结构）。

---

## 7. 安全要点

- state HMAC 签名 + 10 分钟过期；redirect 目标只取自签名载荷
- 换 token 零重试（避免二次消费 code）；出站请求 10s 超时
- CAS XML 关闭 DOCTYPE / 外部实体
- 日志与审计不记 `clientSecret`/`code`/`access_token`；`clientSecret` 回显沿用 LDAP 绑定密码的现有惯例（明文回显给超管）
- SSO 用户永不被写入 remember-me cookie；`createType=11` 与 LDAP 用户同样禁止本地密码登录
- 已有同名本地用户时绑定到该用户（与 LDAP 行为一致；自注册开放时的「抢注」风险同 LDAP，不在本期处理）

---

## 8. 扩展点（纯预留，不实现）

`SsoProvider` 接口 + `SsoProviderType` 枚举 + 管理页协议下拉由后端驱动：未来若要支持任何新协议（SAML/OIDC 等），只需加枚举项 + 一个 impl + 编辑页一个分区，控制器/配置存储/登录面板/用户映射全部不动。本方案不含任何 SAML 代码、依赖或排期。

---

## 9. 验证

1. **纯 Java 单测**（`Test*` main 类，classpath `WebRoot/WEB-INF/classes;WebRoot/WEB-INF/lib/*`）：attributes 三形态 + 键大小写；state 签/验/过期/篡改；CAS XML 成功/失败 + XXE 被拒；OAuth 三种 tokenMethod 的请求形状；`SsoConfigStore.validate`
2. **本地模拟认证服务器** `scripts/sso-mock-idp/mock_idp.py`（Python 标准库，localhost:9090）：正方风格 `authorize`（自动授权、10s 一次性 code）、`accessToken`（GET+POST）、`profile`（形态可切换）、`logout`，CAS 的 `login` / `p3/serviceValidate`
3. **dev Tomcat 端到端**（严格按 CLAUDE.md 流程）：管理页配置 → 登录面板按钮 → 完整跳转回调 → 落地已登录 → 自动建用户 → 退出跳认证中心 → 再访问未登录；SSO 用户本地密码登录被拒；`autoCreateUser=false` 报错页；篡改 state 报错页；CAS 全流程；中英文；`localLoginEnabled=false` / `autoRedirect=true`
4. **真实环境**：拿到 appkey/secret/调试用户后，管理页填入地址与密钥，把两个地址填到对方申请表，用调试用户走通登录/退出

---

## 10. 不在本期范围

SAML2.0（仅预留接口）、可信反向代理头模式、CAS 后通道注销（POST logoutRequest）、管理后台登录页的 SSO 按钮、OIDC `id_token` 验签（仅用 userinfo）、client_secret 掩码回显。

---

## 11. 实施记录（2026-12-29）

### 11.1 文件清单

**后端**

| 文件 | 说明 |
| --- | --- |
| `commonService/sso/SsoProviderType.java`（新） | 枚举 `OAUTH2`/`CAS`（code、displayName、必填字段）；管理页协议下拉由它驱动 |
| `commonService/sso/SsoProvider.java`（新） | 协议扩展点：`buildLoginUrl` / `hasCredential` / `handleCallback`（不依赖 HttpServletRequest，便于单测） |
| `commonService/sso/SsoProviderConfig.java` / `SsoConfig.java`（新） | 认证源 / 根配置 POJO；派生 getter（默认 tokenMethod=GET、profileTokenIn=BOTH、logoutMode=sso、CAS 地址推导）全部 `@JSONField(serialize=false, deserialize=false)` |
| `commonService/sso/SsoUser.java` / `SsoException.java`（新） | 认证中心用户；错误码 `SSO_STATE/SSO_CONFIG/SSO_IDP/SSO_NO_USER/SSO_LOCAL` |
| `commonService/sso/SsoAttrUtil.java`（新） | `attributes` 三形态归一化（键小写、数组取首值）+ 用户名/姓名/邮箱取值链 |
| `commonService/sso/SsoState.java`（新） | `state = base64url(providerId|redirect|expiresAt|nonce[|lang]) + "." + HMAC-SHA256`，10 分钟有效 |
| `commonService/sso/SsoUrls.java`（新） | 路径常量、回调地址拼装、`sanitizeRedirect`（防开放重定向）、`X-Forwarded-*` 外部地址推导、回调参数/错误提取、`normalizeLang`/`resultPathFor`/`indexPathFor` |
| `commonService/sso/SsoProviders.java` / `SsoProbe.java`（新） | 实现注册表；管理页「测试」用的连通性探测（不发起真实登录） |
| `commonService/sso/impl/OAuth2Provider.java`（新） | 授权地址、换 token（GET / POST_FORM / POST_BASIC，零重试）、取 profile（query + Bearer 可配）、正方 4000–4013 错误码映射 |
| `commonService/sso/impl/CasProvider.java`（新） | `service` 与校验逐字节一致；`p3/serviceValidate` XML（关 DOCTYPE/外部实体）+ JSON 兜底 |
| `service/sso/SsoConfigStore.java`（新） | `@Component`：`load/save/validate/normalize/findProvider/getEnabledProviders/isSupported/getOrCreateStateSecret` |
| `controller/SsoController.java`（新） | `Sso/login.do`（入口 + 回调）、`Sso/logout.do`（业务系统退出地址）、`Sso/providers.do`（登录面板公开接口）、本地用户映射 `resolveLocalUser` |
| `common/BaseFunction.java` | +`UserCreateType_SSOLogin = 11` |
| `controller/BaseController.java` | `defaultLoginCheck` 拒绝 `createType=11` 本地密码登录；`isTelUsed/isEmailUsed` 跳过；+`setupLoginSession` / `clearLoginSession` / `SESSION_ATTR_SSO_PROVIDER`；`checkIfClientNetworkIsSafe*` private→protected |
| `controller/UserController.java` | +`SsoConfigStore`；`logOut` 清 session 前取 `ssoLogoutUrl`（`logoutUrl?service=外部地址/index[ _en].html`），`rt.data.ssoLogoutUrl` |
| `controller/MyInterceptor.java` | `allowedUrl` + `Sso/login`、`Sso/logout`、`Sso/providers` |
| `controller/ManageController.java` | +`getSystemSsoConfig.do` / `setSystemSsoConfig.do` / `testSystemSsoProvider.do` / `buildSystemSsoData` |
| `controller/SysConfigController.java` | `JSON_OBJECT_KEYS` + `sso.config` |

**前端**

| 文件 | 说明 |
| --- | --- |
| `web/login.html` + `login_en.html`、`web/login.js` | `#ordLogin` 下 `#ssoLoginBtns`（分隔线 + 按钮）；`SsoLoginInit()` 读 `providers.do` 渲染，`localLoginEnabled=false` 时隐藏本地表单；英文站追加 `&lang=en`、回跳 `projects_en.html` |
| `web/js/logon.js` | `showLoginPanel()` 外包 `ssoAutoRedirect()`（autoRedirect 直接跳第一个认证源）；`logout()` 成功后跳 `ssoLogoutUrl`；+`ssoLangExt()` |
| `web/ssoResult.html` + `ssoResult_en.html`（新） | 回调失败提示页，读 `?error=`；英文版经 `_LangWarning` 翻译服务端消息 |
| `web/lang/en.js` | +用户端/管理端词条与 `warningRules` 动态消息规则 |
| 12 个页面（index/install/myHostPage/myPreferLinks/project/projects × zh/en） | `logon.js?v=20261230`；`login.html(_en)` 的 `login.js?v=20261230`；`manager/main.html` 的 `main.js?v=20261229` |
| `manager/tmpl/sidebar.html` + `sidebar_en.html` | 系统管理组（桌面 + 移动）+「单点登录 / Single Sign-On」 |
| `manager/main.js` | 标题与 `showSystemPage` 加 `systemSso`；新增 `showSystemSso…`/`…Provider…` 一组函数（约 500 行）；**修复** `showErrorMessage` 连续调用的弹窗问题（见 11.2-3） |
| `manager/tmpl/systemSso.html` + `systemSso_en.html`（新） | 全局设置表单 + 认证源表（单点请求地址 / 业务系统退出地址 + 复制）+ 申请填写指引 |
| `manager/systemSsoProviderEdit.html` + `_en.html` + `systemSsoProviderEdit.js`（新） | 认证源编辑弹窗（协议分区切换、属性映射、用户/注销策略、连通性测试） |
| `manager/static/style/style.css` | +`#systemSsoGlobalForm .sso-label/.sso-field`、`#systemSsoProviderEdit` 弹窗加宽限高、`.systemSsoProviderForm` flex 标签列（见 11.2-2） |

**脚本 / 文档**

| 文件 | 说明 |
| --- | --- |
| `scripts/sso-mock-idp/mock_idp.py`（新） | 本地模拟认证中心（Python 标准库，127.0.0.1:9090）：正方风格 OAuth2（10s 一次性 code）+ CAS；`--attr-shape zf/plain/cas`、`--auto --auto-user` |
| `devDocs/单点登录SSO配置方案.md`（新） | 本文 |
| `DevAgentControl/CURRENT_STATE_单点登录SSO接入.md`（新） | 工作卡 |
| `devDocs/参数存储策略与参数清单.md` | §2.1-A 登记 `sso.config` / `sso.stateSecret` |
| `CLAUDE.md` | 当前任务指向工作卡 |

### 11.2 实施中的有意偏离 / 增补

1. **state 增加可选第 5 段 `lang`**（浏览器实测时发现）：后端所有跳转原本只会落到中文页——英文站用户单点登录失败会看到中文提示页、退出后落到中文首页。现英文站页面（`langExt = "_en"`）发起登录时追加 `&lang=en`，签进 state；失败时按它跳 `ssoResult_en.html`，登录后回跳 `projects_en.html`；`logout.do` 可带 `lang=en` 让认证中心注销后回 `index_en.html`。4 段旧格式仍可验，`lang` 只允许 `[A-Za-z0-9]{1,8}` 且仅 `en` 有效。
2. **管理页布局修正**（实测发现）：主题 `style.css` 把 `.form-horizontal .control-label` 固定为 90px，`col-lg-3` 被覆盖 → 「启用单点登录」「appsecret（client_secret）」等标签折成 2–3 行、保存按钮与输入框错位；`qiao.bs.dialog` 的 `big:true` 在本项目 bootstrap 里没有 `.modal-lg` 规则，弹窗只有 600px 且 20 个字段整体超出视口。改为：全局表单用 `.sso-label/.sso-field`（140px 标签列，窄屏回到上方）；编辑弹窗 ≥768px 时 780px、`.modal-body` 限高滚动（标题与按钮始终可见）、表单行 flex + 200px 标签列。
3. **修复 `showErrorMessage` 连续调用**（实测发现，LDAP 行内「测试」同病）：`qiao.bs.alert` 每次都追加一个同 id 弹窗，`$('#idAlertDialog')` 取到的却是前一个已显示的，于是「正在测试…」之后的结果弹窗永远 hidden（DOM 里能看到、用户看不到）。现在弹新提示前先 `closeBootstrapDialog` 移除旧弹窗。LDAP 设置页的行内「测试」已回归验证同样修好。
4. `SsoProvider.handleCallback` 入参用 `Map<String,String> params` + `callbackUrl` 而不是 `HttpServletRequest`（纯 Java 可单测）；`SsoUrls.extractCallbackParams` 负责从请求取参。
5. 测试用 `Test*` main 类放在对应包内（`commonService/sso`、`impl`、`service/sso`），与工程既有 `Test*` 风格一致。

### 11.3 验证结果

- **纯 Java 单测 188 项全过**：`TestSsoCore` 86（属性三形态/大小写、state 签验篡改过期 + `lang` 往返与 4/5/6 段边界、redirect 校验、回调地址、外部地址推导、配置 JSON 往返不泄漏派生 getter）、`TestSsoProviders` 66（OAuth 三种 tokenMethod 请求形状、profile 取值、错误码映射；CAS XML 成功/失败/JSON 兜底，DOCTYPE/外部实体/外部 DTD 全拒）、`TestSsoConfigStore` 36（validate/normalize）。
- **dev 实例接口级端到端（curl）全过**：OAuth 与 CAS 全流程（含 10s 一次性 code）、自动建用户（`createType=11`，姓名/邮箱映射）、SSO 用户本地密码登录被拒、`autoCreateUser=false` 报「账号未开通」、统一注销返回 `ssoLogoutUrl`、`logoutMode=local` 不返回、`Sso/logout.do` 清会话回首页、篡改/缺失 state、非法 redirect、未知/停用认证源、`access_denied` 透传、全局开关（`localLoginEnabled=false` / `autoRedirect=true` / 全局停用）、连通性测试（mock 通过、死地址失败）、权限控制（匿名 302、非超管拒绝）、`lang=en` 的英文提示页/英文落地页。
- **dev 实例浏览器实测（ZCode 内置浏览器）全过**：管理页列表/全局表单/新增（必填校验）/编辑回填/协议切换分区/弹窗内与行内「测试」报告/启停/置顶/删除确认/全局保存，中英文；用户端登录框按钮与链接、OAuth 与 CAS 按钮点击全流程落地 `projects.html` 已登录（S0009，createType=11）、统一注销 → 认证中心 logout → 首页且再访问为未登录、`localLoginEnabled=false` 只剩 SSO 按钮、`autoRedirect=true` 不弹框直接跳、错误页中英文、英文站登录回 `projects_en.html`。
- **未做**：真实认证中心联调（等对方 appkey/appsecret）；非企业版仅接口级验证了 `ssoSupported=false` 与保存校验口径，未在真实非企业版实例上点过。

### 11.4 踩坑（本次新增）

1. **Git Bash `sed -i` 会把 CRLF 文件改成 LF**：5 个 CRLF 文件（`manager/main.html`、`web/login.html`、`login_en.html`、`myPreferLinks*.html`）只改了 1 行却显示整文件 diff。已用 python 二进制替换恢复；以后改 CRLF 文件用 Edit/python，提交前按文件看 `git diff --stat`。
2. Windows 的 python/curl 不认 Git Bash 的 `/tmp/...`，文件参数要 `cygpath -w`；`curl --data-urlencode` 会把登录参数里已编码的 `%3D`（base64 密码）再编码一次 → 登录请用 `-d`。
3. `java -Dfile.encoding=UTF-8` 跑单测；生成含中文的 JSON 文件要 `PYTHONUTF8=1`，否则 GBK 字节入库变成乱码名称。
4. Cookie 按主机隔离：入口用 `localhost:8100` 就全程用它，混用 `127.0.0.1` 会「看着没登录」；接口调用带 `X-Requested-With: XMLHttpRequest` 否则拦截器 302 到 `tologin.do`。
5. ZCode 内置浏览器：`locator.click()` 在该页面常超时，`selectOption/fill` 正常 → 点击改用 `tab.cua.click` 坐标（先 `getBoundingClientRect`）；`domSnapshot` 之外不要在同一步截图（偶发 30s 超时）。
