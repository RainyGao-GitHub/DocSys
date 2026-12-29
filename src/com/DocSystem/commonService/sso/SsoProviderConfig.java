package com.DocSystem.commonService.sso;

import com.alibaba.fastjson.annotation.JSONField;

/**
 * 一个单点登录认证源（IdP）的结构化配置（管理后台「单点登录」页的编辑单元）。
 *
 * <p>所有协议差异都在这里配置化，不写死在代码里：</p>
 * <ul>
 * <li>OAuth2：{@code tokenMethod} 决定换 token 的形状（正方用 GET+query，标准实现用 POST+form 或 Basic 头）；
 * {@code profileTokenIn} 决定 access_token 放在哪（query / Bearer 头 / 两者都带）。</li>
 * <li>CAS：{@code casServerUrlPrefix} 为必填，登录/校验地址留空时按 {@code <prefix>/login}、
 * {@code <prefix>/p3/serviceValidate} 推导。</li>
 * <li>属性映射：{@code usernameAttr}/{@code realNameAttr}/{@code emailAttr} 为认证中心返回的属性名（大小写不敏感）；
 * 留空时用户名取 {@code id}，再兜底常见字段名（见 {@link SsoAttrUtil}）。</li>
 * </ul>
 *
 * <p>❗派生 getter 必须 {@code @JSONField(serialize=false, deserialize=false)}，否则会被写进
 * {@code system_setting} 的 JSON 里（{@code MailSmtpConfig} 真实踩过的坑）。</p>
 */
public class SsoProviderConfig {

	/** 停用后不出现在登录面板、入口地址直接报错（后台仍保留配置） */
	public static final String LOGOUT_MODE_SSO = "sso";
	/** 只清 MxsDoc 本地会话 */
	public static final String LOGOUT_MODE_LOCAL = "local";

	public static final String TOKEN_METHOD_GET = "GET";
	public static final String TOKEN_METHOD_POST_FORM = "POST_FORM";
	public static final String TOKEN_METHOD_POST_BASIC = "POST_BASIC";

	public static final String PROFILE_TOKEN_IN_BOTH = "BOTH";
	public static final String PROFILE_TOKEN_IN_QUERY = "QUERY";
	public static final String PROFILE_TOKEN_IN_BEARER = "BEARER";

	/** 稳定 id（入口地址 ?id= 用） */
	private String id;
	/** 登录面板按钮文案（如「学校统一身份认证」） */
	private String name;
	/** 协议：oauth2 / cas（见 {@link SsoProviderType}） */
	private String type;
	private boolean enabled = true;

	/** 首次登录时本地无此用户是否自动创建（同 LDAP） */
	private boolean autoCreateUser = true;
	/** 退出 MxsDoc 时是否同时跳转认证中心注销：sso / local */
	private String logoutMode = LOGOUT_MODE_SSO;

	/** 用户名属性名（留空 = id / 常见字段名兜底） */
	private String usernameAttr;
	/** 真实姓名属性名（留空 = XM / name 等兜底） */
	private String realNameAttr;
	/** 邮箱属性名（留空 = DZYX / email 等兜底） */
	private String emailAttr;

	/** 回调地址覆盖项（留空 = 外部访问地址 + /DocSystem/Sso/login.do?id=…） */
	private String redirectUri;

	// ---------- OAuth2.0 ----------
	private String authorizeUrl;
	private String tokenUrl;
	private String profileUrl;
	/** 认证中心注销地址（CAS 类型同样使用） */
	private String logoutUrl;
	private String clientId;
	private String clientSecret;
	/** 可选（如 ECNU-Basic），留空不传 */
	private String scope;
	/** GET / POST_FORM / POST_BASIC（留空 = GET，正方口径） */
	private String tokenMethod;
	/** BOTH / QUERY / BEARER（留空 = BOTH） */
	private String profileTokenIn;
	/** 注销地址回跳参数名（正方/CAS 为 service，OIDC 常见 post_logout_redirect_uri） */
	private String logoutRedirectParam;

	// ---------- CAS ----------
	private String casServerUrlPrefix;
	/** 留空 = casServerUrlPrefix + /login */
	private String casLoginUrl;
	/** 留空 = casServerUrlPrefix + /p3/serviceValidate */
	private String serviceValidateUrl;

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public String getType() {
		return type;
	}

	public void setType(String type) {
		this.type = type;
	}

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public boolean isAutoCreateUser() {
		return autoCreateUser;
	}

	public void setAutoCreateUser(boolean autoCreateUser) {
		this.autoCreateUser = autoCreateUser;
	}

	public String getLogoutMode() {
		return logoutMode;
	}

	public void setLogoutMode(String logoutMode) {
		this.logoutMode = logoutMode;
	}

	public String getUsernameAttr() {
		return usernameAttr;
	}

	public void setUsernameAttr(String usernameAttr) {
		this.usernameAttr = usernameAttr;
	}

	public String getRealNameAttr() {
		return realNameAttr;
	}

	public void setRealNameAttr(String realNameAttr) {
		this.realNameAttr = realNameAttr;
	}

	public String getEmailAttr() {
		return emailAttr;
	}

	public void setEmailAttr(String emailAttr) {
		this.emailAttr = emailAttr;
	}

	public String getRedirectUri() {
		return redirectUri;
	}

	public void setRedirectUri(String redirectUri) {
		this.redirectUri = redirectUri;
	}

	public String getAuthorizeUrl() {
		return authorizeUrl;
	}

	public void setAuthorizeUrl(String authorizeUrl) {
		this.authorizeUrl = authorizeUrl;
	}

	public String getTokenUrl() {
		return tokenUrl;
	}

	public void setTokenUrl(String tokenUrl) {
		this.tokenUrl = tokenUrl;
	}

	public String getProfileUrl() {
		return profileUrl;
	}

	public void setProfileUrl(String profileUrl) {
		this.profileUrl = profileUrl;
	}

	public String getLogoutUrl() {
		return logoutUrl;
	}

	public void setLogoutUrl(String logoutUrl) {
		this.logoutUrl = logoutUrl;
	}

	public String getClientId() {
		return clientId;
	}

	public void setClientId(String clientId) {
		this.clientId = clientId;
	}

	public String getClientSecret() {
		return clientSecret;
	}

	public void setClientSecret(String clientSecret) {
		this.clientSecret = clientSecret;
	}

	public String getScope() {
		return scope;
	}

	public void setScope(String scope) {
		this.scope = scope;
	}

	public String getTokenMethod() {
		return tokenMethod;
	}

	public void setTokenMethod(String tokenMethod) {
		this.tokenMethod = tokenMethod;
	}

	public String getProfileTokenIn() {
		return profileTokenIn;
	}

	public void setProfileTokenIn(String profileTokenIn) {
		this.profileTokenIn = profileTokenIn;
	}

	public String getLogoutRedirectParam() {
		return logoutRedirectParam;
	}

	public void setLogoutRedirectParam(String logoutRedirectParam) {
		this.logoutRedirectParam = logoutRedirectParam;
	}

	public String getCasServerUrlPrefix() {
		return casServerUrlPrefix;
	}

	public void setCasServerUrlPrefix(String casServerUrlPrefix) {
		this.casServerUrlPrefix = casServerUrlPrefix;
	}

	public String getCasLoginUrl() {
		return casLoginUrl;
	}

	public void setCasLoginUrl(String casLoginUrl) {
		this.casLoginUrl = casLoginUrl;
	}

	public String getServiceValidateUrl() {
		return serviceValidateUrl;
	}

	public void setServiceValidateUrl(String serviceValidateUrl) {
		this.serviceValidateUrl = serviceValidateUrl;
	}

	// ---------- 派生值（不入库） ----------

	/** 解析后的协议类型（未知 → null） */
	@JSONField(serialize = false, deserialize = false)
	public SsoProviderType getTypeEnum() {
		return SsoProviderType.fromCode(type);
	}

	/** 生效的换 token 方式（空白 → GET） */
	@JSONField(serialize = false, deserialize = false)
	public String getEffectiveTokenMethod() {
		String value = trim(tokenMethod);
		return value.isEmpty() ? TOKEN_METHOD_GET : value.toUpperCase();
	}

	/** 生效的 access_token 携带方式（空白 → BOTH） */
	@JSONField(serialize = false, deserialize = false)
	public String getEffectiveProfileTokenIn() {
		String value = trim(profileTokenIn);
		return value.isEmpty() ? PROFILE_TOKEN_IN_BOTH : value.toUpperCase();
	}

	/** 生效的注销方式（空白 → sso） */
	@JSONField(serialize = false, deserialize = false)
	public String getEffectiveLogoutMode() {
		String value = trim(logoutMode);
		return value.isEmpty() ? LOGOUT_MODE_SSO : value.toLowerCase();
	}

	/** 生效的注销回跳参数名（空白 → service） */
	@JSONField(serialize = false, deserialize = false)
	public String getEffectiveLogoutRedirectParam() {
		String value = trim(logoutRedirectParam);
		return value.isEmpty() ? "service" : value;
	}

	/** 生效的 CAS 登录地址（留空 = prefix + /login） */
	@JSONField(serialize = false, deserialize = false)
	public String getEffectiveCasLoginUrl() {
		String value = trim(casLoginUrl);
		if (!value.isEmpty()) {
			return value;
		}
		return joinUrl(casServerUrlPrefix, "/login");
	}

	/** 生效的 CAS 票据校验地址（留空 = prefix + /p3/serviceValidate，带属性的 CAS 3.0 口径） */
	@JSONField(serialize = false, deserialize = false)
	public String getEffectiveServiceValidateUrl() {
		String value = trim(serviceValidateUrl);
		if (!value.isEmpty()) {
			return value;
		}
		return joinUrl(casServerUrlPrefix, "/p3/serviceValidate");
	}

	/** 页面摘要：协议显示名 · 主要地址 */
	@JSONField(serialize = false, deserialize = false)
	public String getSummary() {
		SsoProviderType typeEnum = getTypeEnum();
		String head = (typeEnum == null) ? trim(type) : typeEnum.getDisplayName();
		String mainUrl = (typeEnum == SsoProviderType.CAS) ? trim(casServerUrlPrefix) : trim(authorizeUrl);
		return head + (mainUrl.isEmpty() ? "" : " · " + mainUrl);
	}

	private static String trim(String value) {
		return (value == null) ? "" : value.trim();
	}

	/** 拼接 base 与 path，去掉重复的斜杠（base 末尾带不带 / 都可以） */
	static String joinUrl(String base, String path) {
		String b = trim(base);
		while (b.endsWith("/")) {
			b = b.substring(0, b.length() - 1);
		}
		return b + path;
	}
}
