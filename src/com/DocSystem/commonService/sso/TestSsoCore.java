package com.DocSystem.commonService.sso;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

/** 单点登录核心离线单测：属性归一化 / state 签名 / URL 校验 / 配置 JSON 往返；不起 Spring、不连数据库。 */
public class TestSsoCore {

	private static int passed;

	public static void main(String[] args) throws Exception {
		testAttributesShapes();
		testBuildUser();
		testStateRoundTrip();
		testStateRejects();
		testSanitizeRedirect();
		testCallbackUrl();
		testExternalBaseUrl();
		testConfigJsonRoundTrip();

		System.out.println("TestSsoCore: " + passed + " passed");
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

	// ---------- attributes 三形态 ----------

	private static void testAttributesShapes() {
		//正方：对象数组
		Object zf = JSON.parse("[{\"CODE\":\"2021001\"},{\"XM\":\"张三\"},{\"YHLX\":2},{\"ZJHM\":\"\"}]");
		Map<String, String> a1 = SsoAttrUtil.normalizeAttributes(zf);
		eq("zf code", "2021001", a1.get("code"));
		eq("zf xm", "张三", a1.get("xm"));
		eq("zf number → string", "2", a1.get("yhlx"));
		check("zf empty value dropped", !a1.containsKey("zjhm"));

		//普通对象：标量值
		Object plain = JSON.parse("{\"BMBM\":\"01\",\"BMMC\":\"办公室\",\"active\":true}");
		Map<String, String> a2 = SsoAttrUtil.normalizeAttributes(plain);
		eq("plain bmmc", "办公室", a2.get("bmmc"));
		eq("plain boolean", "true", a2.get("active"));
		eq("plain case-insensitive key", "01", SsoAttrUtil.get(a2, "bmbm"));

		//标准 CAS：值为数组，取首值
		Object cas = JSON.parse("{\"credentialType\":[\"UsernamePasswordCredential\",\"Other\"],\"XM\":[\"李四\"],\"empty\":[]}");
		Map<String, String> a3 = SsoAttrUtil.normalizeAttributes(cas);
		eq("cas first value", "UsernamePasswordCredential", a3.get("credentialtype"));
		eq("cas xm", "李四", a3.get("xm"));
		check("cas empty array dropped", !a3.containsKey("empty"));

		//大小写不敏感取值 + 顺序兜底
		Map<String, String> a4 = SsoAttrUtil.normalizeAttributes(JSON.parse("{\"Uid\":\"u1\"}"));
		eq("get uppercase name", "u1", SsoAttrUtil.get(a4, "UID"));
		eq("fallback skips missing", "u1", SsoAttrUtil.get(a4, "nope", "uid"));
		eq("no match → null", null, SsoAttrUtil.get(a4, "nope"));

		check("null → empty", SsoAttrUtil.normalizeAttributes(null).isEmpty());
		check("scalar → empty", SsoAttrUtil.normalizeAttributes("str").isEmpty());
	}

	// ---------- 用户字段解析链 ----------

	private static void testBuildUser() {
		SsoProviderConfig config = new SsoProviderConfig();
		config.setUsernameAttr("CODE");
		config.setRealNameAttr("XM");
		config.setEmailAttr("DZYX");

		//配置的属性 → 命中
		SsoUser u1 = SsoAttrUtil.buildUser(config, "id1",
				JSON.parse("[{\"CODE\":\"2021001\"},{\"XM\":\"张三\"},{\"DZYX\":\"a@b.c\"}]"), null);
		eq("username from CODE", "2021001", u1.getUsername());
		eq("realName from XM", "张三", u1.getRealName());
		eq("email from DZYX", "a@b.c", u1.getEmail());

		//配置的属性缺失 → id 兜底
		SsoUser u2 = SsoAttrUtil.buildUser(config, "id2", JSON.parse("[{\"XM\":\"王五\"}]"), null);
		eq("username falls back to id", "id2", u2.getUsername());

		//无配置 → id；无 id → 常见字段名兜底
		SsoProviderConfig bare = new SsoProviderConfig();
		eq("bare → id", "x", SsoAttrUtil.buildUser(bare, "x", null, null).getUsername());
		SsoUser u3 = SsoAttrUtil.buildUser(bare, null, JSON.parse("{\"email\":\"e@x\"}"),
				(JSONObject) JSON.parse("{\"preferred_username\":\"pu\",\"name\":\"N\"}"));
		eq("bare → preferred_username", "pu", u3.getUsername());
		eq("bare realName → name", "N", u3.getRealName());
		eq("bare email", "e@x", u3.getEmail());

		//都没有 → username 为 null（调用方报「未返回用户名」）
		eq("nothing → null username", null, SsoAttrUtil.buildUser(bare, null, null, null).getUsername());
	}

	// ---------- state ----------

	private static void testStateRoundTrip() throws SsoException {
		long now = System.currentTimeMillis();
		String state = SsoState.issue("secret-A", "p1", "/DocSystem/web/projects.html", now);
		SsoState.Payload payload = SsoState.verify("secret-A", state, now + 1000);
		eq("providerId", "p1", payload.getProviderId());
		eq("redirect", "/DocSystem/web/projects.html", payload.getRedirect());
		eq("expiresAt = now + ttl", now + SsoState.TTL_MS, payload.getExpiresAt());

		//含中文查询串的 redirect 也能往返
		String state2 = SsoState.issue("k", "p2", "/DocSystem/web/project.html?vid=7&n=%E4%B8%AD", now);
		eq("redirect with query", "/DocSystem/web/project.html?vid=7&n=%E4%B8%AD",
				SsoState.verify("k", state2, now).getRedirect());

		//两次签发 nonce 不同（不可猜测）
		check("nonce differs", !SsoState.issue("k", "p", "r", now).equals(SsoState.issue("k", "p", "r", now)));

		//lang：英文站页面发起 → 载荷带 lang；不合法的 lang 一律按中文处理
		eq("lang en", "en", SsoState.verify("k", SsoState.issue("k", "p3", "r", now, "en"), now).getLang());
		eq("lang null → zh", "", SsoState.verify("k", SsoState.issue("k", "p3", "r", now, null), now).getLang());
		eq("lang junk → zh", "", SsoState.verify("k", SsoState.issue("k", "p3", "r", now, "en|zh"), now).getLang());
		eq("4-arg issue → zh", "", payload.getLang());
		eq("resultPath zh", SsoUrls.RESULT_PATH, SsoUrls.resultPathFor(SsoUrls.normalizeLang(null)));
		eq("resultPath en", SsoUrls.RESULT_PATH_EN, SsoUrls.resultPathFor(SsoUrls.normalizeLang(" EN ")));
		eq("normalizeLang other", "", SsoUrls.normalizeLang("fr"));
		eq("indexPath en", SsoUrls.INDEX_PATH_EN, SsoUrls.indexPathFor(SsoUrls.normalizeLang("en")));
		eq("indexPath zh", SsoUrls.INDEX_PATH, SsoUrls.indexPathFor(SsoUrls.normalizeLang(null)));
	}

	private static void testStateRejects() {
		long now = System.currentTimeMillis();
		String state = SsoState.issue("secret", "p", "r", now);
		expectStateFail("empty", "secret", "", now);
		expectStateFail("null", "secret", null, now);
		expectStateFail("no dot", "secret", "abcdef", now);
		expectStateFail("wrong secret", "other", state, now);
		expectStateFail("expired", "secret", state, now + SsoState.TTL_MS + 1);
		//篡改载荷：把 base64 部分替换
		String[] parts = state.split("\\.");
		String forgedPayload = java.util.Base64.getUrlEncoder().withoutPadding()
				.encodeToString("evil|http://evil/|9999999999999|00".getBytes(java.nio.charset.StandardCharsets.UTF_8));
		expectStateFail("forged payload", "secret", forgedPayload + "." + parts[1], now);
		//篡改签名
		expectStateFail("forged signature", "secret", parts[0] + "." + (parts[1].startsWith("0") ? parts[1].replaceFirst("0", "1")
				: parts[1].replaceFirst("^.", "0")), now);
		//多出第 6 段（签名正确）→ 拒绝
		String six = java.util.Base64.getUrlEncoder().withoutPadding()
				.encodeToString(("p|r|" + (now + 60000) + "|nonce|en|extra").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		expectStateFail("six parts", "secret", six + "." + util.Encrypt.HMACSHA256.hex("secret", six), now);
	}

	private static void expectStateFail(String name, String secret, String state, long now) {
		try {
			SsoState.verify(secret, state, now);
			throw new AssertionError(name + ": should have thrown");
		} catch (SsoException e) {
			eq(name + " code", SsoException.CODE_STATE, e.getCode());
		}
	}

	// ---------- redirect 校验 ----------

	private static void testSanitizeRedirect() {
		eq("valid", "/DocSystem/web/projects.html", SsoUrls.sanitizeRedirect("/DocSystem/web/projects.html"));
		eq("valid with query", "/DocSystem/web/project.html?vid=7", SsoUrls.sanitizeRedirect(" /DocSystem/web/project.html?vid=7 "));
		eq("null", null, SsoUrls.sanitizeRedirect(null));
		eq("empty", null, SsoUrls.sanitizeRedirect(""));
		eq("absolute url", null, SsoUrls.sanitizeRedirect("http://evil.com/"));
		eq("protocol relative", null, SsoUrls.sanitizeRedirect("/DocSystem//evil.com"));
		eq("bare //", null, SsoUrls.sanitizeRedirect("//evil.com"));
		eq("backslash", null, SsoUrls.sanitizeRedirect("/DocSystem/web/\\evil"));
		eq("encoded backslash", null, SsoUrls.sanitizeRedirect("/DocSystem/web/%5Cevil"));
		eq("pipe (state separator)", null, SsoUrls.sanitizeRedirect("/DocSystem/web/a|b"));
		eq("control char", null, SsoUrls.sanitizeRedirect("/DocSystem/web/a\nb"));
		eq("other context", null, SsoUrls.sanitizeRedirect("/Other/web/x"));
		eq("too long", null, SsoUrls.sanitizeRedirect("/DocSystem/" + repeat('a', 2100)));
	}

	// ---------- 回调地址 ----------

	private static void testCallbackUrl() {
		SsoProviderConfig p = new SsoProviderConfig();
		p.setId("abc123");
		eq("default callback", "https://docs.x.edu.cn/DocSystem/Sso/login.do?id=abc123",
				SsoUrls.buildCallbackUrl(p, "https://docs.x.edu.cn/"));
		p.setRedirectUri("https://docs.x.edu.cn/cb");
		eq("override wins", "https://docs.x.edu.cn/cb", SsoUrls.buildCallbackUrl(p, "https://ignored"));
		p.setRedirectUri("  ");
		p.setId("a b");
		eq("id encoded", "https://h/DocSystem/Sso/login.do?id=a+b", SsoUrls.buildCallbackUrl(p, "https://h"));
	}

	// ---------- 外部访问地址推导 ----------

	private static void testExternalBaseUrl() {
		HttpServletRequest plain = request("http", "10.0.0.5", 8100, null, null);
		eq("no proxy", "http://10.0.0.5:8100", SsoUrls.getExternalBaseUrl(plain, ""));
		HttpServletRequest proxied = request("http", "127.0.0.1", 8100, "https", "docs.x.edu.cn");
		eq("proxy headers", "https://docs.x.edu.cn", SsoUrls.getExternalBaseUrl(proxied, null));
		HttpServletRequest multi = request("http", "127.0.0.1", 8100, "https, http", "a.b.c, d.e.f");
		eq("multi-hop proxy takes first", "https://a.b.c", SsoUrls.getExternalBaseUrl(multi, ""));
		eq("configured wins", "https://cfg", SsoUrls.getExternalBaseUrl(plain, "https://cfg/"));
		eq("default http port omitted", "http://h", SsoUrls.getExternalBaseUrl(request("http", "h", 80, null, null), ""));
		eq("default https port omitted", "https://h", SsoUrls.getExternalBaseUrl(request("https", "h", 443, null, null), ""));
	}

	// ---------- 配置 JSON 往返：派生 getter 不得入库 ----------

	private static void testConfigJsonRoundTrip() {
		SsoConfig config = new SsoConfig();
		config.setBaseUrl("https://docs.x.edu.cn/");
		SsoProviderConfig p = new SsoProviderConfig();
		p.setId("p1");
		p.setName("学校统一身份认证");
		p.setType("OAuth2");
		p.setAuthorizeUrl("https://cas.x.edu.cn/cas/oauth2.0/authorize");
		p.setTokenUrl("https://cas.x.edu.cn/cas/oauth2.0/accessToken");
		p.setProfileUrl("https://cas.x.edu.cn/cas/oauth2.0/profile");
		p.setLogoutUrl("https://cas.x.edu.cn/cas/logout");
		p.setClientId("app");
		p.setClientSecret("secret");
		config.getProviders().add(p);

		String json = JSON.toJSONString(config);
		check("no enabledProviders in json", !json.contains("enabledProviders"));
		check("no typeEnum in json", !json.contains("typeEnum"));
		check("no effective* in json", !json.contains("effective"));
		check("no summary in json", !json.contains("summary"));
		check("no getEnabledProviders leak", !json.contains("EnabledProviders"));

		SsoConfig back = JSON.parseObject(json, SsoConfig.class);
		eq("baseUrl", "https://docs.x.edu.cn/", back.getBaseUrl());
		eq("providers size", 1, back.getProviders().size());
		SsoProviderConfig bp = back.getProviders().get(0);
		eq("type", "OAuth2", bp.getType());
		eq("typeEnum", SsoProviderType.OAUTH2, bp.getTypeEnum());
		eq("effective token method default", "GET", bp.getEffectiveTokenMethod());
		eq("effective profile token in default", "BOTH", bp.getEffectiveProfileTokenIn());
		eq("effective logout mode default", "sso", bp.getEffectiveLogoutMode());
		eq("autoCreateUser default", true, bp.isAutoCreateUser());
		eq("localLoginEnabled default", true, back.isLocalLoginEnabled());
		eq("autoRedirect default", false, back.isAutoRedirect());
		eq("enabled providers", 1, back.getEnabledProviders().size());

		//CAS 派生地址
		SsoProviderConfig cas = new SsoProviderConfig();
		cas.setCasServerUrlPrefix("https://cas.x.edu.cn/cas/");
		eq("cas login url", "https://cas.x.edu.cn/cas/login", cas.getEffectiveCasLoginUrl());
		eq("cas validate url", "https://cas.x.edu.cn/cas/p3/serviceValidate", cas.getEffectiveServiceValidateUrl());
	}

	// ---------- helpers ----------

	private static HttpServletRequest request(final String scheme, final String serverName, final int port,
			final String forwardedProto, final String forwardedHost) {
		return (HttpServletRequest) Proxy.newProxyInstance(TestSsoCore.class.getClassLoader(),
				new Class<?>[] { HttpServletRequest.class }, (proxy, method, args) -> {
					String name = method.getName();
					if ("getScheme".equals(name)) {
						return scheme;
					}
					if ("getServerName".equals(name)) {
						return serverName;
					}
					if ("getServerPort".equals(name)) {
						return port;
					}
					if ("getHeader".equals(name)) {
						String key = String.valueOf(args[0]);
						if ("X-Forwarded-Proto".equalsIgnoreCase(key)) {
							return forwardedProto;
						}
						if ("X-Forwarded-Host".equalsIgnoreCase(key)) {
							return forwardedHost;
						}
						return null;
					}
					if ("toString".equals(name)) {
						return "MockRequest";
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}

	private static String repeat(char c, int n) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < n; i++) {
			sb.append(c);
		}
		return sb.toString();
	}
}
