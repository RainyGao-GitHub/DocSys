package com.DocSystem.commonService.sso;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

/**
 * 单点登录的 URL 工具：路径常量、外部访问地址推导、回调地址/跳转目标的安全校验。
 *
 * <p>工程里前端 API 基址是写死的 {@code /DocSystem}，这里的路径常量与之保持一致。</p>
 */
public class SsoUrls {

	public static final String LOGIN_PATH = "/DocSystem/Sso/login.do";
	public static final String LOGOUT_PATH = "/DocSystem/Sso/logout.do";
	/** 登录成功后的默认落地页（仓库列表） */
	public static final String DEFAULT_REDIRECT = "/DocSystem/web/projects.html";
	/** 统一注销后 / 业务系统退出地址 的落地页 */
	public static final String INDEX_PATH = "/DocSystem/web/index.html";
	public static final String INDEX_PATH_EN = "/DocSystem/web/index_en.html";
	/** 回调失败时的提示页（读 ?error= 展示） */
	public static final String RESULT_PATH = "/DocSystem/web/ssoResult.html";
	public static final String RESULT_PATH_EN = "/DocSystem/web/ssoResult_en.html";

	private static final String ALLOWED_REDIRECT_PREFIX = "/DocSystem/";
	private static final int MAX_REDIRECT_LEN = 2048;

	private SsoUrls() {
	}

	/**
	 * 页面语言参数归一化：只有英文站页面传入的 "en" 有效，其它一律视为中文。
	 * 前端 {@code lang/en.js} 里 {@code langExt = "_en"}，按钮上据此追加 {@code &lang=en}。
	 */
	public static String normalizeLang(String lang) {
		return (lang != null && "en".equalsIgnoreCase(lang.trim())) ? "en" : "";
	}

	/** 按语言取回调失败提示页 */
	public static String resultPathFor(String lang) {
		return "en".equals(lang) ? RESULT_PATH_EN : RESULT_PATH;
	}

	/** 按语言取统一注销后的落地页（英文站退出后回英文首页） */
	public static String indexPathFor(String lang) {
		return "en".equals(normalizeLang(lang)) ? INDEX_PATH_EN : INDEX_PATH;
	}

	public static String urlEncode(String value) {
		if (value == null) {
			return "";
		}
		try {
			return URLEncoder.encode(value, "UTF-8");
		} catch (UnsupportedEncodingException e) {
			return value;
		}
	}

	/**
	 * 回调地址 = 单点请求地址：{外部访问地址}/DocSystem/Sso/login.do?id={认证源id}
	 * （配置了 redirectUri 覆盖项时直接用它——兼容认证中心要求 redirect_uri 不能带参数的场景）。
	 */
	public static String buildCallbackUrl(SsoProviderConfig provider, String externalBaseUrl) {
		String override = trim(provider.getRedirectUri());
		if (!override.isEmpty()) {
			return override;
		}
		return trimTrailingSlash(externalBaseUrl) + LOGIN_PATH + "?id=" + urlEncode(provider.getId());
	}

	/**
	 * 登录成功后的跳转目标校验：只允许本站 {@code /DocSystem/} 下的相对路径，
	 * 拒绝 {@code //host}、反斜杠、{@code |}（state 载荷分隔符）、控制字符与超长值。不合法 → null。
	 */
	public static String sanitizeRedirect(String redirect) {
		if (redirect == null) {
			return null;
		}
		String value = redirect.trim();
		if (value.isEmpty() || value.length() > MAX_REDIRECT_LEN) {
			return null;
		}
		if (!value.startsWith(ALLOWED_REDIRECT_PREFIX)) {
			return null;
		}
		if (value.contains("//") || value.contains("\\") || value.contains("|") || value.contains("%5c")
				|| value.contains("%5C")) {
			return null;
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < 0x20 || c == 0x7f) {
				return null;
			}
		}
		return value;
	}

	/**
	 * 系统外部访问地址：优先用管理员配置的 baseUrl；留空时按请求推导
	 * （反向代理场景认 X-Forwarded-Proto / X-Forwarded-Host，否则用 Tomcat 看到的 scheme/host/port）。
	 * 结果形如 {@code https://docs.xxx.edu.cn}，不带结尾斜杠。
	 */
	public static String getExternalBaseUrl(HttpServletRequest request, String configuredBaseUrl) {
		String configured = trim(configuredBaseUrl);
		if (!configured.isEmpty()) {
			return trimTrailingSlash(configured);
		}
		if (request == null) {
			return "";
		}

		String scheme = firstHeaderValue(request.getHeader("X-Forwarded-Proto"));
		if (scheme.isEmpty()) {
			scheme = request.getScheme();
		}
		scheme = trimTrailingSlash(scheme).toLowerCase();

		String host = firstHeaderValue(request.getHeader("X-Forwarded-Host"));
		if (host.isEmpty()) {
			host = request.getServerName();
			int port = request.getServerPort();
			boolean defaultPort = ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
			if (port > 0 && !defaultPort) {
				host = host + ":" + port;
			}
		}
		return scheme + "://" + host;
	}

	/** 从回调请求里抽取本模块关心的参数（只取这些键，避免把无关参数带进协议层） */
	public static Map<String, String> extractCallbackParams(HttpServletRequest request) {
		Map<String, String> params = new LinkedHashMap<String, String>();
		String[] keys = { "code", "state", "ticket", "error", "error_description", "errorcode", "errormsg" };
		for (String key : keys) {
			String value = request.getParameter(key);
			if (value != null && !value.isEmpty()) {
				params.put(key, value);
			}
		}
		return params;
	}

	/** 认证中心通过回调参数带回的错误文案（授权被拒 / 应用未开通等） */
	public static String describeCallbackError(Map<String, String> params) {
		String code = firstNonEmpty(params.get("error"), params.get("errorcode"));
		String desc = firstNonEmpty(params.get("error_description"), params.get("errormsg"));
		if (code == null && desc == null) {
			return null;
		}
		if ("access_denied".equals(code)) {
			return "您取消了授权，未能登录";
		}
		return "认证中心返回错误" + (code == null ? "" : "（" + code + "）")
				+ (desc == null ? "" : "：" + desc);
	}

	// ===================== 内部实现 =====================

	/** 多级代理会写成 "https, http"：取第一段 */
	private static String firstHeaderValue(String header) {
		if (header == null) {
			return "";
		}
		int comma = header.indexOf(',');
		return trim(comma < 0 ? header : header.substring(0, comma));
	}

	private static String firstNonEmpty(String first, String second) {
		String a = trim(first);
		if (!a.isEmpty()) {
			return a;
		}
		String b = trim(second);
		return b.isEmpty() ? null : b;
	}

	private static String trim(String value) {
		return (value == null) ? "" : value.trim();
	}

	private static String trimTrailingSlash(String value) {
		String v = trim(value);
		while (v.endsWith("/")) {
			v = v.substring(0, v.length() - 1);
		}
		return v;
	}
}
