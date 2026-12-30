package com.DocSystem.service.sso;

import java.util.ArrayList;
import java.util.List;

import com.DocSystem.common.constants;
import com.DocSystem.commonService.sso.SsoConfig;
import com.DocSystem.commonService.sso.SsoProviderConfig;
import com.alibaba.fastjson.JSON;

/** SsoConfigStore 纯函数离线单测：validate / normalize；不连数据库。 */
public class TestSsoConfigStore {

	private static int passed;

	public static void main(String[] args) {
		testNormalize();
		testValidateEmpty();
		testValidateEdition();
		testValidateProviders();
		testValidateIds();
		System.out.println("TestSsoConfigStore: " + passed + " passed");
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
		SsoProviderConfig p = new SsoProviderConfig();
		p.setName("学校统一身份认证");
		p.setType(" OAUTH2 ");
		p.setAuthorizeUrl("https://cas.x.edu.cn/cas/oauth2.0/authorize");
		p.setTokenUrl("https://cas.x.edu.cn/cas/oauth2.0/accessToken");
		p.setProfileUrl("https://cas.x.edu.cn/cas/oauth2.0/profile");
		p.setLogoutUrl("https://cas.x.edu.cn/cas/logout");
		p.setClientId("app");
		p.setClientSecret("secret");
		return p;
	}

	private static SsoProviderConfig cas() {
		SsoProviderConfig p = new SsoProviderConfig();
		p.setName("CAS");
		p.setType("cas");
		p.setCasServerUrlPrefix("https://cas.x.edu.cn/cas/");
		p.setLogoutUrl("https://cas.x.edu.cn/cas/logout");
		return p;
	}

	private static SsoConfig config(SsoProviderConfig... providers) {
		SsoConfig c = new SsoConfig();
		List<SsoProviderConfig> list = new ArrayList<SsoProviderConfig>();
		for (SsoProviderConfig p : providers) {
			list.add(p);
		}
		c.setProviders(list);
		return c;
	}

	private static void testNormalize() {
		SsoConfig n = SsoConfigStore.normalize(null);
		check("null → default", n != null && n.getProviders().isEmpty() && n.isEnabled());

		SsoConfig raw = config(oauth(), null, cas());
		raw.setBaseUrl(" https://docs.x.edu.cn/ ");
		raw.getProviders().get(0).setId("bad id with spaces");
		raw.getProviders().get(2).setId("ok-id_1");
		SsoConfig norm = SsoConfigStore.normalize(raw);
		eq("null entry dropped", 2, norm.getProviders().size());
		eq("baseUrl trailing slash stripped", "https://docs.x.edu.cn", norm.getBaseUrl());
		eq("type lowercased", "oauth2", norm.getProviders().get(0).getType());
		check("invalid id regenerated", norm.getProviders().get(0).getId().matches("[0-9a-f]{32}"));
		eq("valid id kept", "ok-id_1", norm.getProviders().get(1).getId());
		eq("tokenMethod default materialized", "GET", norm.getProviders().get(0).getTokenMethod());
		eq("profileTokenIn default materialized", "BOTH", norm.getProviders().get(0).getProfileTokenIn());
		eq("logoutMode default materialized", "sso", norm.getProviders().get(0).getLogoutMode());
		eq("cas prefix trailing slash stripped", "https://cas.x.edu.cn/cas", norm.getProviders().get(1).getCasServerUrlPrefix());
		eq("autoCreateUser default", true, norm.getProviders().get(0).isAutoCreateUser());

		//JSON 往返后仍能 normalize 且值不变（派生 getter 不入库）
		String json = JSON.toJSONString(norm);
		SsoConfig back = SsoConfigStore.normalize(JSON.parseObject(json, SsoConfig.class));
		eq("round trip json", json, JSON.toJSONString(back));
	}

	private static void testValidateEmpty() {
		eq("null config ok", null, SsoConfigStore.validate(null, constants.DocSys_Enterprise_Edition));
		eq("empty ok", null, SsoConfigStore.validate(new SsoConfig(), constants.DocSys_Enterprise_Edition));
		eq("empty on community ok", null, SsoConfigStore.validate(new SsoConfig(), constants.DocSys_Community_Edition));
	}

	private static void testValidateEdition() {
		SsoConfig c = config(oauth());
		eq("enterprise enabled ok", null, SsoConfigStore.validate(c, constants.DocSys_Enterprise_Edition));
		String msg = SsoConfigStore.validate(c, constants.DocSys_Professional_Edition);
		check("professional rejected", msg != null && msg.startsWith("专业版不支持单点登录认证"));
		msg = SsoConfigStore.validate(c, constants.DocSys_Personal_Edition);
		check("personal rejected", msg != null && msg.startsWith("个人版不支持单点登录认证"));
		//总开关关闭时，非企业版也允许保存（配置保留、入口不生效）
		SsoConfig off = config(oauth());
		off.setEnabled(false);
		eq("professional + global off ok", null, SsoConfigStore.validate(off, constants.DocSys_Professional_Edition));
		//全部认证源停用时也允许保存（配置保留）
		SsoProviderConfig disabled = oauth();
		disabled.setEnabled(false);
		eq("all providers disabled ok on personal", null,
				SsoConfigStore.validate(config(disabled), constants.DocSys_Personal_Edition));
	}

	private static void testValidateProviders() {
		SsoProviderConfig p = oauth();
		p.setName("  ");
		check("name required", SsoConfigStore.validate(config(p), 1).contains("名称不能为空"));

		p = oauth();
		p.setAuthorizeUrl("");
		check("authorizeUrl required", SsoConfigStore.validate(config(p), 1).contains("授权地址不能为空"));

		p = oauth();
		p.setClientId(null);
		check("clientId required", SsoConfigStore.validate(config(p), 1).contains("appkey"));

		p = oauth();
		p.setProfileUrl("cas.x.edu.cn/profile");
		check("profileUrl must be http(s)", SsoConfigStore.validate(config(p), 1).contains("必须以 http:// 或 https:// 开头"));

		p = oauth();
		p.setTokenMethod("PUT");
		check("tokenMethod enum", SsoConfigStore.validate(config(p), 1).contains("GET / POST_FORM / POST_BASIC"));

		p = oauth();
		p.setProfileTokenIn("HEADER");
		check("profileTokenIn enum", SsoConfigStore.validate(config(p), 1).contains("BOTH / QUERY / BEARER"));

		p = oauth();
		p.setLogoutMode("both");
		check("logoutMode enum", SsoConfigStore.validate(config(p), 1).contains("sso / local"));

		p = oauth();
		p.setLogoutUrl("");
		check("sso logout needs url", SsoConfigStore.validate(config(p), 1).contains("统一注销"));
		p.setLogoutMode("local");
		eq("local logout without url ok", null, SsoConfigStore.validate(config(p), 1));

		p = oauth();
		p.setType("saml");
		check("type supported", SsoConfigStore.validate(config(p), 1).contains("协议类型不支持"));

		SsoProviderConfig c = cas();
		c.setCasServerUrlPrefix("");
		check("cas prefix required", SsoConfigStore.validate(config(c), 1).contains("CAS 服务地址不能为空"));
		eq("cas ok", null, SsoConfigStore.validate(config(cas()), 1));

		SsoConfig cfg = config(oauth());
		cfg.setBaseUrl("docs.x.edu.cn");
		check("baseUrl http(s)", SsoConfigStore.validate(cfg, 1).contains("系统外部访问地址必须以"));

		//编号从 1 开始
		SsoConfig cfg2 = config(oauth(), cas());
		cfg2.getProviders().get(1).setName("");
		check("index in message", SsoConfigStore.validate(cfg2, 1).startsWith("第 2 个认证源"));
	}

	private static void testValidateIds() {
		SsoProviderConfig a = oauth();
		a.setId("same");
		SsoProviderConfig b = cas();
		b.setId("SAME");
		check("duplicate id", SsoConfigStore.validate(config(a, b), 1).contains("id 与其它认证源重复"));

		//手工指定 id：合法格式原样保留（地址可预期，便于提前报备给认证中心）
		SsoProviderConfig custom = oauth();
		custom.setId("sso-main_1");
		eq("custom id kept by normalize", "sso-main_1", SsoConfigStore.normalize(config(custom)).getProviders().get(0).getId());
		eq("custom id validate ok", null, SsoConfigStore.validate(config(custom), 1));
		//非法字符 → 报错而不是被静默换成随机 id
		SsoProviderConfig bad = oauth();
		bad.setId("bad id!");
		String badMsg = SsoConfigStore.validate(config(bad), 1);
		check("invalid custom id rejected", badMsg != null && badMsg.contains("id 只能包含字母、数字"));
		//留空仍走自动生成
		SsoProviderConfig auto = oauth();
		auto.setId("  ");
		check("blank id still auto-generated",
				SsoConfigStore.normalize(config(auto)).getProviders().get(0).getId().matches("[0-9a-f]{32}"));

		//超过上限
		List<SsoProviderConfig> many = new ArrayList<SsoProviderConfig>();
		for (int i = 0; i <= SsoConfigStore.MAX_PROVIDERS; i++) {
			SsoProviderConfig p = oauth();
			p.setId("p" + i);
			many.add(p);
		}
		SsoConfig c = new SsoConfig();
		c.setProviders(many);
		check("max providers", SsoConfigStore.validate(c, 1).startsWith("最多支持"));
	}
}
