package com.DocSystem.service.sso;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.DocSystem.common.Log;
import com.DocSystem.common.constants;
import com.DocSystem.commonService.sso.SsoConfig;
import com.DocSystem.commonService.sso.SsoProviderConfig;
import com.DocSystem.commonService.sso.SsoProviderType;
import com.DocSystem.service.SystemSettingService;

/**
 * 单点登录配置的持久化与校验（权威源：{@code system_setting.name='sso.config'}，JSON）。
 *
 * <p>存储策略（见 {@code devDocs/参数存储策略与参数清单.md} 硬约束）：<b>单轨</b>——只有数据库这一处，
 * 没有 properties 镜像、不进 docSys.ini；每次请求经 {@link SystemSettingService}（60s 缓存、写时失效）读取，
 * <b>保存即生效</b>，不重启。集群各节点共用库 ⇒ 天然一致。</p>
 *
 * <p>state 签名密钥单独一行 {@code sso.stateSecret}：首次使用时 {@code seedIfAbsent} 自动生成（多节点同时首跑也只有
 * 一个写入成功，另一个重读到同一值）；数据库不可用时退回本节点内存随机值并告警。</p>
 */
@Component
public class SsoConfigStore {

	/** 表内键名（权威源） */
	public static final String KEY_SSO_CONFIG = "sso.config";
	/** state 签名密钥（自动生成，请勿修改） */
	public static final String KEY_STATE_SECRET = "sso.stateSecret";

	/** 认证源数量上限 */
	public static final int MAX_PROVIDERS = 20;

	/** 认证源 id 允许的字符（会出现在入口地址 ?id= 与 state 载荷里） */
	private static final String ID_PATTERN = "[A-Za-z0-9_-]{1,64}";

	private static final String DEFAULT_REMARK = "由管理后台单点登录页维护";
	private static final String SECRET_REMARK = "单点登录 state 签名密钥（首次使用时自动生成，修改会使进行中的登录失效）";

	/** 页面字段的中文名（校验文案用） */
	private static final String[][] FIELD_LABELS = {
			{ "authorizeUrl", "授权地址" },
			{ "tokenUrl", "换取 access_token 地址" },
			{ "profileUrl", "用户信息地址" },
			{ "clientId", "appkey（client_id）" },
			{ "casServerUrlPrefix", "CAS 服务地址" },
			{ "logoutUrl", "认证中心注销地址" },
			{ "redirectUri", "回调地址" },
			{ "casLoginUrl", "CAS 登录地址" },
			{ "serviceValidateUrl", "CAS 票据校验地址" },
			{ "name", "名称" },
			{ "baseUrl", "系统外部访问地址" } };

	@Autowired
	private SystemSettingService systemSettingService;

	/** 数据库不可用时的本节点兜底密钥（仅本进程有效） */
	private volatile String fallbackSecret;

	// ===================== 读 =====================

	/** 读全局配置（含停用项）；永不返回 null，未配置 → 默认空配置 */
	public SsoConfig load() {
		SsoConfig stored = readFromStore();
		return normalize(stored);
	}

	/** 表里没有任何配置行 */
	public boolean exists() {
		if (systemSettingService == null) {
			return false;
		}
		try {
			return systemSettingService.exists(KEY_SSO_CONFIG);
		} catch (Exception e) {
			return false;
		}
	}

	/** 启用中的认证源（保持列表顺序） */
	public List<SsoProviderConfig> getEnabledProviders() {
		return load().getEnabledProviders();
	}

	/**
	 * 按 id 取认证源：id 为空 → 第一个启用的；找不到 / 已停用 → null。
	 */
	public SsoProviderConfig findProvider(String id) {
		SsoConfig config = load();
		if (!config.isEnabled()) {
			return null;
		}
		List<SsoProviderConfig> enabled = config.getEnabledProviders();
		if (enabled.isEmpty()) {
			return null;
		}
		if (id == null || id.trim().isEmpty()) {
			return enabled.get(0);
		}
		String wanted = id.trim();
		for (SsoProviderConfig one : enabled) {
			if (wanted.equals(one.getId())) {
				return one;
			}
		}
		return null;
	}

	/** 当前版本是否支持单点登录（与 LDAP 同口径：仅企业版） */
	public static boolean isSupported(int docSysType) {
		return docSysType == constants.DocSys_Enterprise_Edition;
	}

	// ===================== 写 =====================

	/**
	 * 保存（调用前应先 {@link #validate}）：规范化 → 写 JSON。保存即生效。
	 *
	 * @return false = 写入失败（调用方应报错，不要提示成功）
	 */
	public boolean save(SsoConfig config) {
		SsoConfig normalized = normalize(config);
		if (systemSettingService == null) {
			Log.info("SsoConfigStore: SystemSettingService 未注入，无法写入");
			return false;
		}
		try {
			String remark = systemSettingService.getRemark(KEY_SSO_CONFIG);
			if (remark == null || remark.trim().isEmpty()) {
				remark = DEFAULT_REMARK;
			}
			boolean ok = systemSettingService.set(KEY_SSO_CONFIG, com.alibaba.fastjson.JSON.toJSONString(normalized), remark);
			if (!ok) {
				Log.info("SsoConfigStore 写 " + KEY_SSO_CONFIG + " 返回失败");
			} else {
				Log.info("SsoConfigStore 已保存单点登录配置（认证源 " + normalized.getProviders().size() + " 个，启用 "
						+ normalized.getEnabledProviders().size() + " 个）");
			}
			return ok;
		} catch (Exception e) {
			Log.info("SsoConfigStore 写 " + KEY_SSO_CONFIG + " 异常: " + e.getMessage());
			return false;
		}
	}

	// ===================== state 密钥 =====================

	/** 取 state 签名密钥，没有则自动生成并落库（多节点并发首跑也只有一个生效） */
	public String getOrCreateStateSecret() {
		String secret = null;
		if (systemSettingService != null) {
			try {
				secret = systemSettingService.getValue(KEY_STATE_SECRET);
				if (nonEmpty(secret)) {
					return secret.trim();
				}
				String generated = randomHex(32);
				systemSettingService.seedIfAbsent(KEY_STATE_SECRET, generated, SECRET_REMARK);
				secret = systemSettingService.getValue(KEY_STATE_SECRET);
				if (nonEmpty(secret)) {
					return secret.trim();
				}
			} catch (Exception e) {
				Log.warn("SsoConfigStore 读取/生成 state 密钥异常，改用本节点临时密钥: " + e.getMessage());
			}
		}
		if (fallbackSecret == null) {
			fallbackSecret = randomHex(32);
			Log.warn("SsoConfigStore 数据库不可用，state 签名使用本节点临时密钥（重启或其它节点会失效）");
		}
		return fallbackSecret;
	}

	// ===================== 校验 / 规范化（纯函数，可单测） =====================

	/**
	 * 校验。
	 *
	 * @return null = 通过；否则为可直接展示给管理员的错误文案
	 */
	public static String validate(SsoConfig config, int docSysType) {
		if (config == null) {
			return null;
		}
		//手工指定的 id 先按原文校验：normalize 会把非法 id 静默换成随机值，
		//而指定 id 的目的恰恰是让单点请求地址可预期（提前报备给认证中心），静默换掉会坑管理员
		if (config.getProviders() != null) {
			for (int i = 0; i < config.getProviders().size(); i++) {
				SsoProviderConfig source = config.getProviders().get(i);
				if (source == null) {
					continue;
				}
				String rawId = trim(source.getId());
				if (!rawId.isEmpty() && !rawId.matches(ID_PATTERN)) {
					return "第 " + (i + 1) + " 个认证源：id 只能包含字母、数字、下划线和横线（1-64 位），当前值 [" + rawId + "]";
				}
			}
		}
		SsoConfig normalized = normalize(config);
		List<SsoProviderConfig> providers = normalized.getProviders();
		if (providers.size() > MAX_PROVIDERS) {
			return "最多支持 " + MAX_PROVIDERS + " 个认证源";
		}

		String baseUrl = normalized.getBaseUrl();
		if (!baseUrl.isEmpty() && !isHttpUrl(baseUrl)) {
			return "系统外部访问地址必须以 http:// 或 https:// 开头（如 https://docs.xxx.edu.cn）";
		}

		int enabledCount = normalized.getEnabledProviders().size();
		if (normalized.isEnabled() && enabledCount > 0 && !isSupported(docSysType)) {
			String edition = (docSysType == constants.DocSys_Professional_Edition) ? "专业版" : "个人版";
			return edition + "不支持单点登录认证，请购买企业版！";
		}

		Set<String> ids = new HashSet<String>();
		for (int i = 0; i < providers.size(); i++) {
			SsoProviderConfig one = providers.get(i);
			String no = "第 " + (i + 1) + " 个认证源";
			if (!ids.add(one.getId().toLowerCase())) {
				return no + "：id 与其它认证源重复";
			}
			if (one.getName().isEmpty()) {
				return no + "：名称不能为空";
			}
			SsoProviderType type = one.getTypeEnum();
			if (type == null) {
				return no + "：协议类型不支持（" + one.getType() + "）";
			}
			for (String field : type.getRequiredFields()) {
				if (fieldOf(one, field).isEmpty()) {
					return no + "：" + labelOf(field) + "不能为空";
				}
			}
			String[] urlFields = { one.getAuthorizeUrl(), one.getTokenUrl(), one.getProfileUrl(), one.getLogoutUrl(),
					one.getRedirectUri(), one.getCasServerUrlPrefix(), one.getCasLoginUrl(), one.getServiceValidateUrl() };
			String[] urlNames = { "authorizeUrl", "tokenUrl", "profileUrl", "logoutUrl", "redirectUri",
					"casServerUrlPrefix", "casLoginUrl", "serviceValidateUrl" };
			for (int j = 0; j < urlFields.length; j++) {
				if (!urlFields[j].isEmpty() && !isHttpUrl(urlFields[j])) {
					return no + "：" + labelOf(urlNames[j]) + "必须以 http:// 或 https:// 开头";
				}
			}
			if (!one.getEffectiveTokenMethod().equals(SsoProviderConfig.TOKEN_METHOD_GET)
					&& !one.getEffectiveTokenMethod().equals(SsoProviderConfig.TOKEN_METHOD_POST_FORM)
					&& !one.getEffectiveTokenMethod().equals(SsoProviderConfig.TOKEN_METHOD_POST_BASIC)) {
				return no + "：换取 token 方式只支持 GET / POST_FORM / POST_BASIC";
			}
			if (!one.getEffectiveProfileTokenIn().equals(SsoProviderConfig.PROFILE_TOKEN_IN_BOTH)
					&& !one.getEffectiveProfileTokenIn().equals(SsoProviderConfig.PROFILE_TOKEN_IN_QUERY)
					&& !one.getEffectiveProfileTokenIn().equals(SsoProviderConfig.PROFILE_TOKEN_IN_BEARER)) {
				return no + "：access_token 携带方式只支持 BOTH / QUERY / BEARER";
			}
			if (!one.getEffectiveLogoutMode().equals(SsoProviderConfig.LOGOUT_MODE_SSO)
					&& !one.getEffectiveLogoutMode().equals(SsoProviderConfig.LOGOUT_MODE_LOCAL)) {
				return no + "：注销方式只支持 sso / local";
			}
			if (one.getEffectiveLogoutMode().equals(SsoProviderConfig.LOGOUT_MODE_SSO) && one.getLogoutUrl().isEmpty()) {
				return no + "：启用统一注销时必须填写认证中心注销地址";
			}
		}
		return null;
	}

	/** 规范化：补 id、去首尾空格、协议/枚举值归一、派生缺省落定；永不为 null */
	public static SsoConfig normalize(SsoConfig config) {
		SsoConfig result = new SsoConfig();
		if (config == null) {
			return result;
		}
		result.setVersion(SsoConfig.VERSION);
		result.setEnabled(config.isEnabled());
		result.setBaseUrl(stripTrailingSlash(trim(config.getBaseUrl())));
		result.setLocalLoginEnabled(config.isLocalLoginEnabled());
		result.setAutoRedirect(config.isAutoRedirect());

		List<SsoProviderConfig> list = new ArrayList<SsoProviderConfig>();
		if (config.getProviders() != null) {
			for (SsoProviderConfig source : config.getProviders()) {
				if (source == null) {
					continue;
				}
				SsoProviderConfig one = new SsoProviderConfig();
				String id = trim(source.getId());
				one.setId(id.matches(ID_PATTERN) ? id : newId());
				one.setName(trim(source.getName()));
				one.setType(trim(source.getType()).toLowerCase());
				one.setEnabled(source.isEnabled());
				one.setAutoCreateUser(source.isAutoCreateUser());
				one.setLogoutMode(source.getEffectiveLogoutMode());
				one.setUsernameAttr(trim(source.getUsernameAttr()));
				one.setRealNameAttr(trim(source.getRealNameAttr()));
				one.setEmailAttr(trim(source.getEmailAttr()));
				one.setRedirectUri(trim(source.getRedirectUri()));
				one.setAuthorizeUrl(trim(source.getAuthorizeUrl()));
				one.setTokenUrl(trim(source.getTokenUrl()));
				one.setProfileUrl(trim(source.getProfileUrl()));
				one.setLogoutUrl(trim(source.getLogoutUrl()));
				one.setClientId(trim(source.getClientId()));
				one.setClientSecret(trim(source.getClientSecret()));
				one.setScope(trim(source.getScope()));
				one.setTokenMethod(source.getEffectiveTokenMethod());
				one.setProfileTokenIn(source.getEffectiveProfileTokenIn());
				one.setLogoutRedirectParam(trim(source.getLogoutRedirectParam()));
				one.setCasServerUrlPrefix(stripTrailingSlash(trim(source.getCasServerUrlPrefix())));
				one.setCasLoginUrl(trim(source.getCasLoginUrl()));
				one.setServiceValidateUrl(trim(source.getServiceValidateUrl()));
				list.add(one);
			}
		}
		result.setProviders(list);
		return result;
	}

	// ===================== 内部实现 =====================

	private SsoConfig readFromStore() {
		if (systemSettingService == null) {
			Log.info("SsoConfigStore: SystemSettingService 未注入，按未配置处理");
			return null;
		}
		try {
			String json = systemSettingService.getValue(KEY_SSO_CONFIG);
			if (json == null || json.trim().isEmpty()) {
				return null;
			}
			return com.alibaba.fastjson.JSON.parseObject(json, SsoConfig.class);
		} catch (Exception e) {
			Log.info("SsoConfigStore 解析 " + KEY_SSO_CONFIG + " 失败（按未配置处理）: " + e.getMessage());
			return null;
		}
	}

	private static String fieldOf(SsoProviderConfig one, String field) {
		switch (field) {
		case "authorizeUrl":
			return one.getAuthorizeUrl();
		case "tokenUrl":
			return one.getTokenUrl();
		case "profileUrl":
			return one.getProfileUrl();
		case "clientId":
			return one.getClientId();
		case "casServerUrlPrefix":
			return one.getCasServerUrlPrefix();
		case "name":
			return one.getName();
		case "logoutUrl":
			return one.getLogoutUrl();
		default:
			return "";
		}
	}

	private static String labelOf(String field) {
		for (String[] pair : FIELD_LABELS) {
			if (pair[0].equals(field)) {
				return pair[1];
			}
		}
		return field;
	}

	private static boolean isHttpUrl(String value) {
		String v = value.toLowerCase();
		return v.startsWith("http://") || v.startsWith("https://");
	}

	private static String newId() {
		return java.util.UUID.randomUUID().toString().replace("-", "");
	}

	private static String randomHex(int bytes) {
		byte[] buffer = new byte[bytes];
		new SecureRandom().nextBytes(buffer);
		return util.HexString.toHex(buffer);
	}

	private static boolean nonEmpty(String value) {
		return value != null && !value.trim().isEmpty();
	}

	private static String trim(String value) {
		return (value == null) ? "" : value.trim();
	}

	private static String stripTrailingSlash(String value) {
		String v = trim(value);
		while (v.endsWith("/")) {
			v = v.substring(0, v.length() - 1);
		}
		return v;
	}
}
