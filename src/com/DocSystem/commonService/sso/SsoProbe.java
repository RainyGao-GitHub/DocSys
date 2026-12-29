package com.DocSystem.commonService.sso;

import com.DocSystem.commonService.http.HttpRequest;
import com.DocSystem.commonService.http.HttpResponse;
import com.DocSystem.commonService.http.SimpleHttpClient;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/**
 * 管理页「连通性测试」：逐个探测认证源配置的端点是否可达、返回是否像预期。
 *
 * <p>不发真实登录请求（需要浏览器参与），只验证「地址填对了 + 本机能连上 + 对方按预期拒绝无凭据请求」。
 * 每步只发一个不带密钥的 GET，响应里不可能出现 clientSecret，可安全回显给管理员。</p>
 */
public class SsoProbe {

	private static final int TIMEOUT_MS = 8000;

	/** 判定方式：任意响应即可 / 期望对方按 OAuth 口径返回错误 JSON */
	private static final int MODE_ANY = 0;
	private static final int MODE_OAUTH_ERROR_JSON = 1;

	private SsoProbe() {
	}

	/** 返回步骤列表 {@code [{name, ok, detail}]}；ok=false 表示该步不通 */
	public static JSONArray probe(SsoProviderConfig config) {
		JSONArray steps = new JSONArray();
		if (config == null) {
			steps.add(step("配置", false, "认证源为空"));
			return steps;
		}
		SsoProviderType type = config.getTypeEnum();
		if (type == SsoProviderType.OAUTH2) {
			steps.add(httpStep("授权地址", config.getAuthorizeUrl(), MODE_ANY));
			//不带参数调用，对方应返回错误 JSON（如 4000/4002）——证明地址、端口、协议都对
			steps.add(httpStep("换取 access_token 地址", config.getTokenUrl(), MODE_OAUTH_ERROR_JSON));
			steps.add(httpStep("用户信息地址", config.getProfileUrl(), MODE_OAUTH_ERROR_JSON));
		} else if (type == SsoProviderType.CAS) {
			steps.add(httpStep("CAS 登录地址", config.getEffectiveCasLoginUrl(), MODE_ANY));
			steps.add(casValidateStep(config));
		} else {
			steps.add(step("协议类型", false, "不支持的协议：" + config.getType()));
		}
		if (config.getLogoutUrl() != null && !config.getLogoutUrl().trim().isEmpty()) {
			steps.add(httpStep("认证中心注销地址", config.getLogoutUrl(), MODE_ANY));
		}
		return steps;
	}

	// ---------- 各步 ----------

	private static JSONObject httpStep(String name, String url, int mode) {
		if (url == null || url.trim().isEmpty()) {
			return step(name, false, "地址为空");
		}
		HttpResponse response = SimpleHttpClient.execute(new HttpRequest(url.trim(), "GET"), TIMEOUT_MS, 0);
		if (response.isNetworkError()) {
			return step(name, false, "无法连接：" + response.getErrorMessage());
		}
		String detail = "HTTP " + response.getStatus() + "，耗时 " + response.getElapsedMs() + " ms";
		if (mode == MODE_OAUTH_ERROR_JSON) {
			JSONObject json = parseJsonObject(response.getBody());
			if (json == null) {
				detail += "；响应不是 JSON，请确认这是 OAuth2.0 的 accessToken / profile 接口地址";
			} else {
				String code = firstNonEmpty(json.getString("errorcode"), json.getString("error"));
				String msg = firstNonEmpty(json.getString("errormsg"), json.getString("error_description"));
				detail += (code == null) ? "；对方返回 JSON（无错误码，也说明地址可达）"
						: "；对方返回错误码 " + code + (msg == null ? "" : "（" + msg + "）") + "——属正常（未携带参数）";
			}
		}
		return step(name, true, detail);
	}

	/** 用一个必然无效的票据调用 serviceValidate：对方应按协议返回 authenticationFailure */
	private static JSONObject casValidateStep(SsoProviderConfig config) {
		String name = "CAS 票据校验地址";
		String url = config.getEffectiveServiceValidateUrl();
		if (url == null || url.trim().isEmpty()) {
			return step(name, false, "地址为空（请填写 CAS 服务地址或票据校验地址）");
		}
		HttpRequest request = new HttpRequest(url.trim(), "GET");
		request.addFormParam("service", SsoUrls.DEFAULT_REDIRECT);	//占位，只看对方是否按协议回应
		request.addFormParam("ticket", "ST-0-invalid-probe");
		HttpResponse response = SimpleHttpClient.execute(request, TIMEOUT_MS, 0);
		if (response.isNetworkError()) {
			return step(name, false, "无法连接：" + response.getErrorMessage());
		}
		String body = response.getBody() == null ? "" : response.getBody().trim();
		String detail = "HTTP " + response.getStatus() + "，耗时 " + response.getElapsedMs() + " ms";
		if (body.contains("authenticationFailure")) {
			detail += "；对方按协议拒绝了无效票据（正确）";
		} else if (body.contains("serviceResponse")) {
			detail += "；对方返回了 serviceResponse";
		} else if (body.startsWith("{")) {
			detail += "；对方返回 JSON（CAS 5+ 形态，兼容）";
		} else {
			detail += "；响应里没有 serviceResponse / authenticationFailure，请确认地址是 CAS 的 serviceValidate";
		}
		return step(name, true, detail);
	}

	// ---------- 内部实现 ----------

	private static JSONObject step(String name, boolean ok, String detail) {
		JSONObject one = new JSONObject(true);
		one.put("name", name);
		one.put("ok", ok);
		one.put("detail", detail);
		return one;
	}

	/** 响应体 → JSON 对象（空 / 非 JSON / JSON 数组 → null） */
	static JSONObject parseJsonObject(String body) {
		if (body == null || body.trim().isEmpty()) {
			return null;
		}
		try {
			Object parsed = JSON.parse(body.trim());
			return (parsed instanceof JSONObject) ? (JSONObject) parsed : null;
		} catch (Exception e) {
			return null;
		}
	}

	private static String firstNonEmpty(String first, String second) {
		if (first != null && !first.trim().isEmpty()) {
			return first.trim();
		}
		return (second != null && !second.trim().isEmpty()) ? second.trim() : null;
	}
}
