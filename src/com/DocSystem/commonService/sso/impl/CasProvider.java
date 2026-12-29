package com.DocSystem.commonService.sso.impl;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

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
 * CAS 协议适配：{@code login?service=} → {@code ticket=ST-…} → {@code serviceValidate}（CAS 3.0，带属性）。
 *
 * <p>关键约束：票据校验时的 {@code service} 必须与发起登录时<b>逐字节一致</b>，所以 state 不是靠回调 URL
 * 还原，而是由控制器用同一公式（{@link #buildService}）重新拼出来传进来。</p>
 *
 * <p>安全约定：认证中心返回的是 XML，解析时关闭 DOCTYPE / 外部实体 / 外部 DTD（防 XXE）；
 * 日志不记 ticket。</p>
 */
public class CasProvider implements SsoProvider {

	static final int TIMEOUT_MS = 10000;

	@Override
	public SsoProviderType getType() {
		return SsoProviderType.CAS;
	}

	@Override
	public String buildLoginUrl(SsoProviderConfig config, String callbackUrl, String state) {
		Map<String, String> params = new LinkedHashMap<String, String>();
		params.put("service", buildService(callbackUrl, state));
		return SimpleHttpClient.buildUrlWithQuery(config.getEffectiveCasLoginUrl(), params);
	}

	@Override
	public boolean hasCredential(Map<String, String> params) {
		return nonEmpty(params.get("ticket"));
	}

	@Override
	public SsoUser handleCallback(SsoProviderConfig config, Map<String, String> params, String callbackUrl,
			String state) throws SsoException {
		String ticket = params.get("ticket");
		if (!nonEmpty(ticket)) {
			throw new SsoException(SsoException.CODE_IDP, "认证中心未返回票据（ticket）");
		}
		String service = buildService(callbackUrl, state);

		HttpRequest request = new HttpRequest(config.getEffectiveServiceValidateUrl(), "GET");
		request.addFormParam("service", service);
		request.addFormParam("ticket", ticket.trim());
		HttpResponse response = SimpleHttpClient.execute(request, TIMEOUT_MS, 0);
		Log.info("CasProvider validateTicket http:" + describeStatus(response) + " " + response.getElapsedMs() + "ms");
		if (response.isNetworkError()) {
			throw new SsoException(SsoException.CODE_IDP,
					"无法连接认证中心校验票据（" + response.getErrorMessage() + "）");
		}

		String body = response.getBody();
		if (body == null || body.trim().isEmpty()) {
			throw new SsoException(SsoException.CODE_IDP,
					"认证中心校验票据失败（HTTP " + response.getStatus() + "，响应为空）");
		}
		String trimmed = body.trim();
		if (trimmed.startsWith("<")) {
			Parsed parsed = parseXml(trimmed);
			return SsoAttrUtil.buildUser(config, parsed.user, parsed.attributes, null);
		}
		if (trimmed.startsWith("{")) {
			//CAS 5+ 在 Accept: application/json 时的形态；个别部署会强制返回 JSON
			JSONObject json = parseJson(trimmed);
			return parseJsonResponse(config, json, response.getStatus());
		}
		throw new SsoException(SsoException.CODE_IDP,
				"认证中心返回了无法识别的内容（HTTP " + response.getStatus() + "）");
	}

	/** service = 回调地址 + &state=…（发起与校验共用同一公式） */
	static String buildService(String callbackUrl, String state) {
		Map<String, String> params = new LinkedHashMap<String, String>();
		params.put("state", state);
		return SimpleHttpClient.buildUrlWithQuery(callbackUrl, params);
	}

	// ===================== XML 解析 =====================

	static class Parsed {
		String user;
		Map<String, Object> attributes = new LinkedHashMap<String, Object>();
	}

	/**
	 * 解析 {@code <cas:serviceResponse>}：成功取 {@code cas:user} + {@code cas:attributes/*}（同名多值合并为 List），
	 * 失败抛 {@link SsoException#CODE_IDP} 并带上 {@code code} 属性（如 INVALID_TICKET）。
	 */
	static Parsed parseXml(String xml) throws SsoException {
		Document document;
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			secureConfigure(factory);
			DocumentBuilder builder = factory.newDocumentBuilder();
			//默认 ErrorHandler 会把格式错误打到 stderr；这里统一收进异常，由下方 catch 组文案
			builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler() {
				@Override
				public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
					throw e;
				}

				@Override
				public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
					throw e;
				}
			});
			document = builder.parse(new InputSource(new StringReader(xml)));
		} catch (ParserConfigurationException e) {
			throw new SsoException(SsoException.CODE_IDP, "XML 解析器安全配置失败", e);
		} catch (Exception e) {
			//DOCTYPE/外部实体被拒、格式错误等都落到这里：不给攻击者区分信息
			Log.warn("CasProvider XML 解析失败: " + e.getClass().getSimpleName());
			throw new SsoException(SsoException.CODE_IDP, "认证中心返回的 XML 无法解析（或包含被禁止的 DOCTYPE/外部实体）");
		}

		Element root = document.getDocumentElement();
		if (root == null || !"serviceResponse".equals(localName(root))) {
			throw new SsoException(SsoException.CODE_IDP, "认证中心返回了无法识别的 XML（根节点不是 serviceResponse）");
		}
		Element failure = firstChild(root, "authenticationFailure");
		if (failure != null) {
			String code = failure.getAttribute("code");
			String text = text(failure);
			String hint = mapFailureCode(code);
			throw new SsoException(SsoException.CODE_IDP,
					"认证中心校验票据失败：" + (hint != null ? hint : (text.isEmpty() ? "未知原因" : text))
							+ (code.isEmpty() ? "" : " [" + code + "]"));
		}
		Element success = firstChild(root, "authenticationSuccess");
		if (success == null) {
			throw new SsoException(SsoException.CODE_IDP, "认证中心返回的 XML 里既没有成功也没有失败节点");
		}

		Parsed parsed = new Parsed();
		Element userEl = firstChild(success, "user");
		parsed.user = (userEl == null) ? null : text(userEl);
		if (!nonEmpty(parsed.user)) {
			throw new SsoException(SsoException.CODE_NO_USER, "认证中心未返回用户名（cas:user 为空）");
		}
		Element attributesEl = firstChild(success, "attributes");
		if (attributesEl != null) {
			NodeList children = attributesEl.getChildNodes();
			for (int i = 0; i < children.getLength(); i++) {
				Node node = children.item(i);
				if (node.getNodeType() != Node.ELEMENT_NODE) {
					continue;
				}
				String name = localName(node);
				if (name.isEmpty()) {
					continue;
				}
				String value = text((Element) node);
				Object existing = parsed.attributes.get(name);
				if (existing == null) {
					parsed.attributes.put(name, value);
				} else if (existing instanceof List) {
					@SuppressWarnings("unchecked")
					List<String> list = (List<String>) existing;
					list.add(value);
				} else {
					List<String> list = new ArrayList<String>();
					list.add(String.valueOf(existing));
					list.add(value);
					parsed.attributes.put(name, list);
				}
			}
		}
		return parsed;
	}

	/** CAS 规范定义的失败码 → 文案 */
	static String mapFailureCode(String code) {
		if (code == null) {
			return null;
		}
		switch (code.trim()) {
		case "INVALID_REQUEST":
			return "请求参数不合法，请核对接入地址";
		case "INVALID_TICKET":
			return "票据无效或已过期，请重新发起登录";
		case "INVALID_SERVICE":
			return "service 与发起登录时不一致，请核对回调地址配置";
		case "INVALID_PROXY_CALLBACK":
			return "代理回调地址无效";
		default:
			return null;
		}
	}

	// ===================== JSON 形态兜底 =====================

	private SsoUser parseJsonResponse(SsoProviderConfig config, JSONObject json, int httpStatus)
			throws SsoException {
		if (json == null) {
			throw new SsoException(SsoException.CODE_IDP, "认证中心返回了无法解析的内容（HTTP " + httpStatus + "）");
		}
		JSONObject failure = json.getJSONObject("authenticationFailure");
		if (failure != null) {
			String code = failure.getString("code");
			String hint = mapFailureCode(code);
			throw new SsoException(SsoException.CODE_IDP, "认证中心校验票据失败："
					+ (hint != null ? hint : nvl(failure.getString("description"))) + " [" + nvl(code) + "]");
		}
		JSONObject success = json.getJSONObject("authenticationSuccess");
		if (success == null) {
			//个别实现外面包一层 service
			JSONObject wrapper = json.getJSONObject("service");
			if (wrapper != null) {
				JSONObject inner = wrapper.getJSONObject("authenticationSuccess");
				if (inner != null) {
					success = inner;
				}
			}
		}
		if (success == null) {
			throw new SsoException(SsoException.CODE_IDP, "认证中心返回的 JSON 里没有 authenticationSuccess");
		}
		return SsoAttrUtil.buildUser(config, success.getString("user"), success.get("attributes"), null);
	}

	private static JSONObject parseJson(String text) {
		try {
			Object parsed = JSON.parse(text);
			return (parsed instanceof JSONObject) ? (JSONObject) parsed : null;
		} catch (Exception e) {
			return null;
		}
	}

	// ===================== XML 安全配置 =====================

	/**
	 * 防 XXE：禁止 DOCTYPE、外部通用/参数实体、外部 DTD，关闭 XInclude 与实体展开，开启安全处理。
	 * JDK 内置 Xerces 全部支持；任一设置失败宁可让解析失败也不降级。
	 */
	private static void secureConfigure(DocumentBuilderFactory factory) throws ParserConfigurationException {
		factory.setNamespaceAware(true);
		factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
		factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
		factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
		factory.setXIncludeAware(false);
		factory.setExpandEntityReferences(false);
	}

	// ===================== DOM 小工具 =====================

	/** 带命名空间时取 localName（cas:user → user），不带命名空间时取 nodeName */
	private static String localName(Node node) {
		String local = node.getLocalName();
		if (local != null && !local.isEmpty()) {
			return local;
		}
		String name = node.getNodeName();
		int colon = name.indexOf(':');
		return colon < 0 ? name : name.substring(colon + 1);
	}

	private static Element firstChild(Element parent, String name) {
		NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			Node node = children.item(i);
			if (node.getNodeType() == Node.ELEMENT_NODE && name.equals(localName(node))) {
				return (Element) node;
			}
		}
		return null;
	}

	private static String text(Element element) {
		String content = element.getTextContent();
		return (content == null) ? "" : content.trim();
	}

	private static String describeStatus(HttpResponse response) {
		if (response == null) {
			return "?";
		}
		return response.isNetworkError() ? "networkError" : String.valueOf(response.getStatus());
	}

	private static boolean nonEmpty(String value) {
		return value != null && !value.trim().isEmpty();
	}

	private static String nvl(String value) {
		return (value == null) ? "" : value;
	}
}
