package com.DocSystem.commonService.sso.impl;

import java.io.UnsupportedEncodingException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import com.DocSystem.common.Log;
import com.DocSystem.commonService.http.HttpRequest;
import com.DocSystem.commonService.http.HttpResponse;
import com.DocSystem.commonService.http.SimpleHttpClient;
import com.DocSystem.commonService.sso.SsoAttrUtil;
import com.DocSystem.commonService.sso.SsoException;
import com.DocSystem.commonService.sso.SsoProvider;
import com.DocSystem.commonService.sso.SsoProviderConfig;
import com.DocSystem.commonService.sso.SsoProviderType;
import com.DocSystem.commonService.sso.SsoUser;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

/**
 * OAuth2.0 授权码模式适配：authorize → code → accessToken → profile。
 *
 * <p>兼容三类认证中心的差异，全部由配置驱动：</p>
 * <ul>
 * <li>{@code tokenMethod}：正方 CAS 系用 <b>GET+query</b>（文档口径）；标准实现用 POST+form
 * （RFC 6749 §2.3.1 的 body 方式）或 HTTP Basic 头。</li>
 * <li>{@code profileTokenIn}：access_token 放 query {@code access_token=}（正方）、
 * {@code Authorization: Bearer}（标准 / 华东师大等），默认两者都带。</li>
 * <li>{@code attributes} 三种形态由 {@link SsoAttrUtil} 归一化。</li>
 * </ul>
 *
 * <p>安全约定：换 token 与取 profile 都是 {@code retry=0}（code 一次性、token 只能用一次的场景不能重放）；
 * 日志只记状态码与耗时，<b>不记 clientSecret / code / access_token</b>。</p>
 */
public class OAuth2Provider implements SsoProvider {

	/** 出站请求超时：code 只有 10 秒有效期，不能等太久 */
	static final int TIMEOUT_MS = 10000;

	private static final String GRANT_TYPE = "authorization_code";

	@Override
	public SsoProviderType getType() {
		return SsoProviderType.OAUTH2;
	}

	@Override
	public String buildLoginUrl(SsoProviderConfig config, String callbackUrl, String state) {
		Map<String, String> params = new LinkedHashMap<String, String>();
		params.put("response_type", "code");
		params.put("client_id", config.getClientId());
		params.put("redirect_uri", callbackUrl);
		params.put("state", state);
		String scope = config.getScope();
		if (scope != null && !scope.trim().isEmpty()) {
			params.put("scope", scope.trim());
		}
		return SimpleHttpClient.buildUrlWithQuery(config.getAuthorizeUrl().trim(), params);
	}

	@Override
	public boolean hasCredential(Map<String, String> params) {
		return nonEmpty(params.get("code"));
	}

	@Override
	public SsoUser handleCallback(SsoProviderConfig config, Map<String, String> params, String callbackUrl,
			String state) throws SsoException {
		String code = params.get("code");
		if (!nonEmpty(code)) {
			throw new SsoException(SsoException.CODE_IDP, "认证中心未返回授权码（code）");
		}
		String accessToken = exchangeToken(config, code, callbackUrl);
		JSONObject profile = fetchProfile(config, accessToken);
		return SsoAttrUtil.buildUser(config, profile.getString("id"), profile.get("attributes"), profile);
	}

	// ===================== 换取 access_token =====================

	String exchangeToken(SsoProviderConfig config, String code, String callbackUrl) throws SsoException {
		String method = config.getEffectiveTokenMethod();
		HttpRequest request = new HttpRequest(config.getTokenUrl().trim(), "GET");
		Map<String, String> form = request.getFormParams();
		form.put("grant_type", GRANT_TYPE);
		form.put("code", code);
		form.put("redirect_uri", callbackUrl);

		if (SsoProviderConfig.TOKEN_METHOD_POST_BASIC.equals(method)) {
			//RFC 6749 §2.3.1：Basic 头里放 urlencode(client_id):urlencode(client_secret)，body 不再放二者
			request.setMethod("POST");
			request.addHeader("Authorization",
					"Basic " + Base64.getEncoder().encodeToString(
							(formEncode(config.getClientId()) + ":" + formEncode(config.getClientSecret()))
									.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		} else {
			form.put("client_id", nvl(config.getClientId()));
			form.put("client_secret", nvl(config.getClientSecret()));
			if (SsoProviderConfig.TOKEN_METHOD_POST_FORM.equals(method)) {
				request.setMethod("POST");
			}
		}

		HttpResponse response = SimpleHttpClient.execute(request, TIMEOUT_MS, 0);
		Log.info("OAuth2Provider exchangeToken method:" + method + " http:" + describeStatus(response) + " "
				+ response.getElapsedMs() + "ms");
		JSONObject json = parseJson(response);
		String token = (json == null) ? null : json.getString("access_token");
		if (!nonEmpty(token)) {
			throw new SsoException(SsoException.CODE_IDP, "换取 access_token 失败：" + describeError(json, response));
		}
		return token;
	}

	// ===================== 获取用户信息 =====================

	JSONObject fetchProfile(SsoProviderConfig config, String accessToken) throws SsoException {
		String tokenIn = config.getEffectiveProfileTokenIn();
		HttpRequest request = new HttpRequest(config.getProfileUrl().trim(), "GET");
		boolean inQuery = SsoProviderConfig.PROFILE_TOKEN_IN_BOTH.equals(tokenIn)
				|| SsoProviderConfig.PROFILE_TOKEN_IN_QUERY.equals(tokenIn);
		boolean inHeader = SsoProviderConfig.PROFILE_TOKEN_IN_BOTH.equals(tokenIn)
				|| SsoProviderConfig.PROFILE_TOKEN_IN_BEARER.equals(tokenIn);
		if (inQuery) {
			request.addFormParam("access_token", accessToken);
		}
		if (inHeader) {
			request.addHeader("Authorization", "Bearer " + accessToken);
		}

		HttpResponse response = SimpleHttpClient.execute(request, TIMEOUT_MS, 0);
		Log.info("OAuth2Provider fetchProfile tokenIn:" + tokenIn + " http:" + describeStatus(response) + " "
				+ response.getElapsedMs() + "ms");
		JSONObject json = parseJson(response);
		if (response.isNetworkError()) {
			throw new SsoException(SsoException.CODE_IDP,
					"获取用户信息失败：无法连接认证中心（" + response.getErrorMessage() + "）");
		}
		if (json == null) {
			throw new SsoException(SsoException.CODE_IDP,
					"获取用户信息失败：认证中心返回了无法解析的内容（HTTP " + response.getStatus() + "）");
		}
		//正方 {errorcode,errormsg} / 标准 {error,error_description}：两者都没有 id 才算错误
		boolean hasError = json.containsKey("errorcode") || json.containsKey("error");
		if (hasError && !json.containsKey("id")) {
			throw new SsoException(SsoException.CODE_IDP, "获取用户信息失败：" + describeError(json, response));
		}
		return json;
	}

	// ===================== 响应解析 =====================

	/** 网络错误 / 空响应 / 非 JSON → null（由调用方按场景组文案） */
	static JSONObject parseJson(HttpResponse response) {
		if (response == null || response.isNetworkError()) {
			return null;
		}
		String body = response.getBody();
		if (body == null || body.trim().isEmpty()) {
			return null;
		}
		String trimmed = body.trim();
		//个别实现以 JSONP / callback(...) 包裹，剥一层
		if (!trimmed.startsWith("{")) {
			int start = trimmed.indexOf('{');
			int end = trimmed.lastIndexOf('}');
			if (start >= 0 && end > start) {
				trimmed = trimmed.substring(start, end + 1);
			}
		}
		try {
			Object parsed = JSON.parse(trimmed);
			return (parsed instanceof JSONObject) ? (JSONObject) parsed : null;
		} catch (Exception e) {
			return null;
		}
	}

	/** 把认证中心的错误对象翻译成可展示文案（正方文档七 + 标准 OAuth 错误码） */
	static String describeError(JSONObject json, HttpResponse response) {
		if (response != null && response.isNetworkError()) {
			return "无法连接认证中心（" + response.getErrorMessage() + "）";
		}
		String status = (response == null) ? "?" : String.valueOf(response.getStatus());
		if (json == null) {
			return "认证中心返回了无法解析的内容（HTTP " + status + "）";
		}
		String code = firstNonEmpty(json.getString("errorcode"), json.getString("error"));
		String msg = firstNonEmpty(json.getString("errormsg"), json.getString("error_description"));
		if (code == null) {
			return "认证中心返回错误（HTTP " + status + (msg == null ? "" : "：" + msg) + "）";
		}
		String hint = mapError(code.trim());
		if (hint != null) {
			return hint;
		}
		return "认证中心返回错误 " + code + (msg == null ? "" : "：" + msg);
	}

	/** 正方「接口返回码说明」+ RFC 6749 标准错误码 → 管理员/用户能据以行动的提示 */
	static String mapError(String code) {
		if (code == null) {
			return null;
		}
		switch (code) {
		//正方全局返回码
		case "-1":
			return "认证中心系统繁忙，请稍后重试";
		case "4000":
			return "认证中心认为请求参数不合法，请核对回调地址与 appkey 配置";
		case "4001":
			return "应用已停用或 appkey/appsecret 有误，请核对外发邮件里的参数";
		case "4002":
			return "认证中心认为请求无效，请核对接入地址";
		case "4003":
			return "授权码无效或已过期（code 仅 10 秒有效且只能用一次），请重新发起登录";
		case "4005":
			return "access_token 无效，请重新发起登录";
		case "4006":
			return "该 appkey 未被允许使用 OAuth2.0 方式接入，请在认证中心把接入方式改为 OAuth2.0";
		case "4007":
			return "认证中心身份认证失败";
		case "4008":
			return "您没有访问本应用的权限，请联系管理员在认证中心分配权限";
		case "4010":
			return "认证中心未查到该用户的任何信息";
		case "4012":
			return "该 appkey 未被允许调用此接口";
		case "4013":
			return "本服务器的 IP 不在认证中心白名单内，请把服务器公网 IP 加入白名单";
		//RFC 6749 标准错误码
		case "invalid_client":
			return "client_id/client_secret 有误，请核对配置";
		case "invalid_grant":
			return "授权码无效或已过期，请重新发起登录";
		case "invalid_request":
			return "认证中心认为请求参数不合法，请核对回调地址配置";
		case "unauthorized_client":
			return "本应用未获认证中心授权，请联系认证中心管理员";
		case "unsupported_grant_type":
			return "认证中心不支持该授权方式";
		case "invalid_token":
			return "access_token 无效或已过期，请重新发起登录";
		case "access_denied":
			return "您取消了授权，未能登录";
		default:
			return null;
		}
	}

	// ===================== 内部实现 =====================

	private static String formEncode(String value) {
		try {
			return java.net.URLEncoder.encode(nvl(value), "UTF-8");
		} catch (UnsupportedEncodingException e) {
			return nvl(value);
		}
	}

	private static String describeStatus(HttpResponse response) {
		if (response == null) {
			return "?";
		}
		return response.isNetworkError() ? "networkError" : String.valueOf(response.getStatus());
	}

	private static String firstNonEmpty(String first, String second) {
		if (nonEmpty(first)) {
			return first.trim();
		}
		return nonEmpty(second) ? second.trim() : null;
	}

	private static boolean nonEmpty(String value) {
		return value != null && !value.trim().isEmpty();
	}

	private static String nvl(String value) {
		return (value == null) ? "" : value;
	}
}
