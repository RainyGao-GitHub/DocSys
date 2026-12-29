package com.DocSystem.commonService.sso.impl;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.DocSystem.commonService.http.HttpResponse;
import com.DocSystem.commonService.sso.SsoException;
import com.DocSystem.commonService.sso.SsoProviderConfig;
import com.DocSystem.commonService.sso.SsoProviderType;
import com.DocSystem.commonService.sso.SsoProviders;
import com.DocSystem.commonService.sso.SsoUrls;
import com.DocSystem.commonService.sso.SsoUser;
import com.alibaba.fastjson.JSON;

/** 协议适配层离线单测：CAS XML 解析（含 XXE 拒绝）/ OAuth2 地址与错误映射；不发网络请求。 */
public class TestSsoProviders {

	private static int passed;

	public static void main(String[] args) throws Exception {
		testRegistry();
		testOAuth2BuildLoginUrl();
		testOAuth2Errors();
		testOAuth2ParseJson();
		testCasBuildLoginUrl();
		testCasXmlSuccess();
		testCasXmlFailure();
		testCasXmlSecurity();
		testCasJsonFallback();
		testCallbackErrorText();
		System.out.println("TestSsoProviders: " + passed + " passed");
	}

	private static void check(String name, boolean condition) {
		if (!condition) {
			throw new AssertionError(name);
		}
		passed++;
	}

	private static void eq(String name, Object expected, Object actual) {
		if (expected == null ? actual != null : !expected.equals(actual)) {
			throw new AssertionError(name + ": expected [" + expected + "] but was [" + actual + "]");
		}
		passed++;
	}

	private static SsoProviderConfig oauth() {
		SsoProviderConfig c = new SsoProviderConfig();
		c.setId("p1");
		c.setType("oauth2");
		c.setAuthorizeUrl("https://cas.x.edu.cn/cas/oauth2.0/authorize");
		c.setTokenUrl("https://cas.x.edu.cn/cas/oauth2.0/accessToken");
		c.setProfileUrl("https://cas.x.edu.cn/cas/oauth2.0/profile");
		c.setClientId("app key");	//故意带空格，验证会被编码
		c.setClientSecret("secret");
		return c;
	}

	private static SsoProviderConfig cas() {
		SsoProviderConfig c = new SsoProviderConfig();
		c.setId("p2");
		c.setType("cas");
		c.setCasServerUrlPrefix("https://cas.x.edu.cn/cas");
		c.setUsernameAttr("CODE");
		c.setRealNameAttr("XM");
		return c;
	}

	// ---------- 注册表 ----------

	private static void testRegistry() {
		eq("oauth2 impl", SsoProviderType.OAUTH2, SsoProviders.get(oauth()).getType());
		eq("cas impl", SsoProviderType.CAS, SsoProviders.get(cas()).getType());
		eq("null type", null, SsoProviders.get((SsoProviderType) null));
		SsoProviderConfig bad = new SsoProviderConfig();
		bad.setType("saml");
		eq("unknown type", null, SsoProviders.get(bad));
	}

	// ---------- OAuth2 ----------

	private static void testOAuth2BuildLoginUrl() {
		OAuth2Provider p = new OAuth2Provider();
		String callback = "https://docs.x.edu.cn/DocSystem/Sso/login.do?id=p1";
		String url = p.buildLoginUrl(oauth(), callback, "ST.ATE");
		eq("authorize url",
				"https://cas.x.edu.cn/cas/oauth2.0/authorize?response_type=code&client_id=app+key"
						+ "&redirect_uri=https%3A%2F%2Fdocs.x.edu.cn%2FDocSystem%2FSso%2Flogin.do%3Fid%3Dp1&state=ST.ATE",
				url);
		SsoProviderConfig withScope = oauth();
		withScope.setScope("ECNU-Basic");
		check("scope appended", p.buildLoginUrl(withScope, callback, "s").endsWith("&scope=ECNU-Basic"));
		SsoProviderConfig blankScope = oauth();
		blankScope.setScope("  ");
		check("blank scope omitted", !p.buildLoginUrl(blankScope, callback, "s").contains("scope"));

		Map<String, String> params = new HashMap<String, String>();
		check("no code → no credential", !p.hasCredential(params));
		params.put("code", " ");
		check("blank code → no credential", !p.hasCredential(params));
		params.put("code", "abc");
		check("code → credential", p.hasCredential(params));

		//缺 code 直接报错，不发请求
		try {
			p.handleCallback(oauth(), new HashMap<String, String>(), callback, "s");
			throw new AssertionError("missing code should throw");
		} catch (SsoException e) {
			eq("missing code", SsoException.CODE_IDP, e.getCode());
		}
	}

	private static void testOAuth2Errors() {
		eq("4001", "应用已停用或 appkey/appsecret 有误，请核对外发邮件里的参数", OAuth2Provider.mapError("4001"));
		eq("4003", "授权码无效或已过期（code 仅 10 秒有效且只能用一次），请重新发起登录", OAuth2Provider.mapError("4003"));
		check("4006 mentions OAuth2.0", OAuth2Provider.mapError("4006").contains("OAuth2.0"));
		check("4008 mentions permission", OAuth2Provider.mapError("4008").contains("权限"));
		check("4013 mentions whitelist", OAuth2Provider.mapError("4013").contains("白名单"));
		eq("invalid_grant", "授权码无效或已过期，请重新发起登录", OAuth2Provider.mapError("invalid_grant"));
		eq("unknown → null", null, OAuth2Provider.mapError("9999"));

		HttpResponse ok = response(200, "{\"errorcode\":\"4003\",\"errormsg\":\"code 无效或已过期\"}");
		eq("zf error with hint overrides raw", "授权码无效或已过期（code 仅 10 秒有效且只能用一次），请重新发起登录",
				OAuth2Provider.describeError(JSON.parseObject(ok.getBody()), ok));
		HttpResponse std = response(400, "{\"error\":\"server_error\",\"error_description\":\"boom\"}");
		eq("unknown std error keeps raw", "认证中心返回错误 server_error：boom",
				OAuth2Provider.describeError(JSON.parseObject(std.getBody()), std));
		HttpResponse network = HttpResponse.networkError("ConnectException: refused", 3);
		eq("network error", "无法连接认证中心（ConnectException: refused）",
				OAuth2Provider.describeError(null, network));
		HttpResponse html = response(502, "<html>bad gateway</html>");
		check("non-json", OAuth2Provider.describeError(null, html).contains("无法解析"));
	}

	private static void testOAuth2ParseJson() {
		check("null response", OAuth2Provider.parseJson(null) == null);
		check("network error", OAuth2Provider.parseJson(HttpResponse.networkError("x", 1)) == null);
		check("empty body", OAuth2Provider.parseJson(response(200, "")) == null);
		check("array body", OAuth2Provider.parseJson(response(200, "[1,2]")) == null);
		eq("plain object", "ACCESS_TOKEN",
				OAuth2Provider.parseJson(response(200, "{\"access_token\":\"ACCESS_TOKEN\",\"expires_in\":7200}"))
						.getString("access_token"));
		eq("jsonp wrapped", "u1", OAuth2Provider.parseJson(response(200, "callback({\"id\":\"u1\"});")).getString("id"));
	}

	// ---------- CAS ----------

	private static void testCasBuildLoginUrl() {
		CasProvider p = new CasProvider();
		String callback = "https://docs.x.edu.cn/DocSystem/Sso/login.do?id=p2";
		String state = "abc.DEF-123_xyz";
		String url = p.buildLoginUrl(cas(), callback, state);
		String service = CasProvider.buildService(callback, state);
		eq("login url", "https://cas.x.edu.cn/cas/login?service=" + SsoUrls.urlEncode(service), url);
		check("service contains state", service.contains("&state=" + state));
		check("service keeps callback", service.startsWith(callback));
		//逐字节一致：同一输入两次拼出的 service 相同
		eq("service deterministic", service, CasProvider.buildService(callback, state));

		Map<String, String> params = new HashMap<String, String>();
		params.put("ticket", "ST-123");
		check("ticket → credential", p.hasCredential(params));
		params.remove("ticket");
		check("no ticket → no credential", !p.hasCredential(params));
	}

	private static void testCasXmlSuccess() throws Exception {
		String xml = "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
				+ "<cas:authenticationSuccess><cas:user>2021001</cas:user>"
				+ "<cas:attributes><cas:CODE>2021001</cas:CODE><cas:XM>张三</cas:XM><cas:DZYX>a@b.c</cas:DZYX>"
				+ "<cas:ROLE>student</cas:ROLE><cas:ROLE>staff</cas:ROLE>"
				+ "<cas:empty/></cas:attributes><cas:proxyGrantingTicket>PGT-1</cas:proxyGrantingTicket>"
				+ "</cas:authenticationSuccess></cas:serviceResponse>";
		CasProvider.Parsed parsed = CasProvider.parseXml(xml);
		eq("user", "2021001", parsed.user);
		eq("attr CODE", "2021001", parsed.attributes.get("CODE"));
		eq("attr XM", "张三", parsed.attributes.get("XM"));
		eq("multi value → list", java.util.Arrays.asList("student", "staff"), parsed.attributes.get("ROLE"));
		eq("empty attr → empty string", "", parsed.attributes.get("empty"));
		check("pgt ignored", !parsed.attributes.containsKey("proxyGrantingTicket"));

		SsoUser user = SsoAttrUtilBridge.build(cas(), parsed);
		eq("username via CODE", "2021001", user.getUsername());
		eq("realName via XM", "张三", user.getRealName());
		eq("email via DZYX", "a@b.c", user.getEmail());

		//不带命名空间前缀 / 换一个前缀也能解析
		String noNs = "<serviceResponse><authenticationSuccess><user>u9</user>"
				+ "<attributes><CODE>u9</CODE></attributes></authenticationSuccess></serviceResponse>";
		eq("no namespace user", "u9", CasProvider.parseXml(noNs).user);
		String otherPrefix = "<s:serviceResponse xmlns:s='http://www.yale.edu/tp/cas'><s:authenticationSuccess>"
				+ "<s:user>u8</s:user></s:authenticationSuccess></s:serviceResponse>";
		eq("other prefix user", "u8", CasProvider.parseXml(otherPrefix).user);

		//user 为空 → CODE_NO_USER
		try {
			CasProvider.parseXml("<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'><cas:authenticationSuccess>"
					+ "<cas:user>  </cas:user></cas:authenticationSuccess></cas:serviceResponse>");
			throw new AssertionError("empty user should throw");
		} catch (SsoException e) {
			eq("empty user", SsoException.CODE_NO_USER, e.getCode());
		}
		//根节点不对 / 既无成功也无失败
		try {
			CasProvider.parseXml("<html><body>x</body></html>");
			throw new AssertionError("wrong root should throw");
		} catch (SsoException e) {
			eq("wrong root", SsoException.CODE_IDP, e.getCode());
		}
		try {
			CasProvider.parseXml("<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'><cas:other/></cas:serviceResponse>");
			throw new AssertionError("no success/failure should throw");
		} catch (SsoException e) {
			eq("no success/failure", SsoException.CODE_IDP, e.getCode());
		}
	}

	private static void testCasXmlFailure() throws Exception {
		String xml = "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
				+ "<cas:authenticationFailure code=\"INVALID_TICKET\">Ticket ST-123 not recognized</cas:authenticationFailure>"
				+ "</cas:serviceResponse>";
		try {
			CasProvider.parseXml(xml);
			throw new AssertionError("failure should throw");
		} catch (SsoException e) {
			eq("failure code", SsoException.CODE_IDP, e.getCode());
			check("failure hint", e.getMessage().contains("票据无效或已过期"));
			check("failure raw code", e.getMessage().contains("[INVALID_TICKET]"));
		}
		String unknown = "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'>"
				+ "<cas:authenticationFailure code=\"X_Y\">raw text</cas:authenticationFailure></cas:serviceResponse>";
		try {
			CasProvider.parseXml(unknown);
			throw new AssertionError("failure should throw");
		} catch (SsoException e) {
			check("unknown code → raw text", e.getMessage().contains("raw text"));
		}
	}

	private static void testCasXmlSecurity() {
		//DOCTYPE 必须被拒绝（不管是否引用外部实体）
		String doctype = "<!DOCTYPE foo [<!ENTITY xxe \"exploded\">]>"
				+ "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'><cas:authenticationSuccess>"
				+ "<cas:user>&xxe;</cas:user></cas:authenticationSuccess></cas:serviceResponse>";
		expectRejected("doctype + internal entity", doctype);
		String external = "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///c:/windows/win.ini\">]>"
				+ "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'><cas:authenticationSuccess>"
				+ "<cas:user>&xxe;</cas:user></cas:authenticationSuccess></cas:serviceResponse>";
		expectRejected("external entity", external);
		String dtd = "<!DOCTYPE foo SYSTEM \"http://evil.example/x.dtd\">"
				+ "<cas:serviceResponse xmlns:cas='http://www.yale.edu/tp/cas'><cas:authenticationSuccess>"
				+ "<cas:user>u</cas:user></cas:authenticationSuccess></cas:serviceResponse>";
		expectRejected("external dtd", dtd);
		expectRejected("malformed", "<cas:serviceResponse><cas:authenticationSuccess>");
		expectRejected("empty", "");
	}

	private static void expectRejected(String name, String xml) {
		try {
			CasProvider.Parsed parsed = CasProvider.parseXml(xml);
			throw new AssertionError(name + ": should have thrown, got user=" + parsed.user);
		} catch (SsoException e) {
			eq(name, SsoException.CODE_IDP, e.getCode());
		}
	}

	private static void testCasJsonFallback() throws Exception {
		//CAS 5+ JSON 形态（标准）
		SsoUser u1 = invokeCasJson("{\"service\":{\"@class\":\"org.jasig.cas.services.Service\",\"id\":\"1\",\"serviceId\":\"x\","
				+ "\"attributes\":{}},\"authenticationSuccess\":{\"user\":\"j1\",\"attributes\":{\"CODE\":\"j1\",\"XM\":\"JSon\"}}}");
		eq("json user", "j1", u1.getUsername());
		eq("json realName", "JSon", u1.getRealName());
		//旧形态（无 service 包装）
		SsoUser u2 = invokeCasJson("{\"authenticationSuccess\":{\"user\":\"j2\",\"attributes\":{\"XM\":\"N2\"}}}");
		eq("json user 2", "j2", u2.getUsername());
		//失败
		try {
			invokeCasJson("{\"authenticationFailure\":{\"code\":\"INVALID_SERVICE\",\"description\":\" mismatch\"}}");
			throw new AssertionError("json failure should throw");
		} catch (SsoException e) {
			check("json failure hint", e.getMessage().contains("service"));
			check("json failure code", e.getMessage().contains("[INVALID_SERVICE]"));
		}
	}

	/** 通过 handleCallback 的 JSON 分支（用本地 HttpServer 不必要：直接反射 parseJsonResponse 更重，故用反射） */
	private static SsoUser invokeCasJson(String body) throws Exception {
		java.lang.reflect.Method m = CasProvider.class.getDeclaredMethod("parseJsonResponse", SsoProviderConfig.class,
				com.alibaba.fastjson.JSONObject.class, int.class);
		m.setAccessible(true);
		try {
			return (SsoUser) m.invoke(new CasProvider(), cas(), JSON.parseObject(body), 200);
		} catch (java.lang.reflect.InvocationTargetException e) {
			if (e.getCause() instanceof SsoException) {
				throw (SsoException) e.getCause();
			}
			throw e;
		}
	}

	// ---------- 回调错误文案 ----------

	private static void testCallbackErrorText() {
		Map<String, String> params = new LinkedHashMap<String, String>();
		eq("no error", null, SsoUrls.describeCallbackError(params));
		params.put("error", "access_denied");
		eq("access denied", "您取消了授权，未能登录", SsoUrls.describeCallbackError(params));
		params.clear();
		params.put("error", "invalid_request");
		params.put("error_description", "bad redirect");
		eq("std error", "认证中心返回错误（invalid_request）：bad redirect", SsoUrls.describeCallbackError(params));
		params.clear();
		params.put("errorcode", "4008");
		params.put("errormsg", "forbidden");
		eq("zf error", "认证中心返回错误（4008）：forbidden", SsoUrls.describeCallbackError(params));
	}

	// ---------- helpers ----------

	private static HttpResponse response(int status, String body) {
		HttpResponse r = new HttpResponse();
		r.setStatus(status);
		r.setBody(body);
		return r;
	}

	/** 把 Parsed 组装成 SsoUser（与 CasProvider.handleCallback 内部一致） */
	private static class SsoAttrUtilBridge {
		static SsoUser build(SsoProviderConfig config, CasProvider.Parsed parsed) {
			return com.DocSystem.commonService.sso.SsoAttrUtil.buildUser(config, parsed.user, parsed.attributes, null);
		}
	}
}
