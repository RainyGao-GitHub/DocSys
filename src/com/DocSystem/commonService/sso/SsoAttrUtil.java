package com.DocSystem.commonService.sso;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

import com.alibaba.fastjson.JSON;

/**
 * 认证中心返回属性的归一化与用户字段解析（协议无关，可脱离网络单测）。
 *
 * <p>不同认证中心的 {@code attributes} 形态不一致，这里三种通吃：</p>
 * <pre>
 *   正方 CAS 系：  "attributes": [ {"CODE":"2021001"}, {"XM":"张三"} ]        ← 对象数组
 *   普通对象：    "attributes": { "XM":"张三" }                                ← 标量值
 *   标准 CAS：    "attributes": { "XM":["张三"], "credentialType":["..."] }   ← 值为数组（取首值）
 * </pre>
 * 归一化后键一律小写、值为去首尾空格的字符串，查询用 {@link #get} 做大小写不敏感匹配。
 */
public class SsoAttrUtil {

	/** 用户名兜底字段（配置未指定且认证中心无 id 时按序尝试） */
	private static final String[] USERNAME_FALLBACKS = { "username", "preferred_username", "sub", "name", "uid",
			"login", "userprincipalname", "user_name", "account" };
	/** 真实姓名兜底字段（XM = 正方系「姓名」） */
	private static final String[] REALNAME_FALLBACKS = { "xm", "name", "displayname", "display_name", "realname",
			"real_name", "nickname", "cn", "fullname", "full_name" };
	/** 邮箱兜底字段（DZYX = 正方系「电子邮箱」） */
	private static final String[] EMAIL_FALLBACKS = { "dzyx", "email", "mail", "emailaddress", "email_address" };

	/**
	 * 把任意形态的 attributes 归一化为「小写键 → 字符串值」的有序 Map。
	 * 对象数组形态里每个元素的每个键值都会收进来；数组值取首个非空元素；嵌套对象转 JSON 串。
	 */
	public static Map<String, String> normalizeAttributes(Object attributes) {
		Map<String, String> result = new LinkedHashMap<String, String>();
		if (attributes == null) {
			return result;
		}
		if (attributes instanceof Map) {
			putMap(result, (Map<?, ?>) attributes);
		} else if (attributes instanceof Collection) {
			for (Object element : (Collection<?>) attributes) {
				if (element instanceof Map) {
					putMap(result, (Map<?, ?>) element);
				}
			}
		} else if (attributes.getClass().isArray()) {
			int length = java.lang.reflect.Array.getLength(attributes);
			for (int i = 0; i < length; i++) {
				Object element = java.lang.reflect.Array.get(attributes, i);
				if (element instanceof Map) {
					putMap(result, (Map<?, ?>) element);
				}
			}
		}
		return result;
	}

	/** 大小写不敏感取值：按顺序尝试多个字段名，返回首个非空值 */
	public static String get(Map<String, String> attrs, String... names) {
		if (attrs == null || names == null) {
			return null;
		}
		for (String name : names) {
			if (name == null) {
				continue;
			}
			String key = name.trim().toLowerCase();
			if (key.isEmpty()) {
				continue;
			}
			String value = attrs.get(key);
			if (value != null && !value.isEmpty()) {
				return value;
			}
		}
		return null;
	}

	/**
	 * 组装 {@link SsoUser}：先归一化 {@code attributes}，再把 profile 顶层标量字段并入（同名键以 attributes 为准），
	 * 最后按「配置的属性名 → id → 常见字段名」解析用户名 / 姓名 / 邮箱。
	 *
	 * @param idpId     认证中心返回的原始 id（OAuth profile 的 id / CAS 的 cas:user），可为空
	 * @param attributes profile 里的 attributes 节点（任意形态）
	 * @param profile   profile 顶层对象（用于并入顶层标量字段），可为 null
	 */
	public static SsoUser buildUser(SsoProviderConfig config, String idpId, Object attributes, Map<?, ?> profile) {
		Map<String, String> attrs = normalizeAttributes(attributes);
		if (profile != null) {
			for (Map.Entry<?, ?> entry : profile.entrySet()) {
				String key = normalizeKey(entry.getKey());
				if (key.isEmpty() || "attributes".equals(key) || attrs.containsKey(key)) {
					continue;
				}
				String value = toScalar(entry.getValue());
				if (value != null) {
					attrs.put(key, value);
				}
			}
		}

		SsoUser user = new SsoUser();
		user.setIdpId(trimToNull(idpId));
		user.setAttributes(attrs);

		String configuredName = (config == null) ? null : trimToNull(config.getUsernameAttr());
		String username = null;
		if (configuredName != null) {
			username = get(attrs, configuredName);
		}
		if (username == null && user.getIdpId() != null) {
			username = user.getIdpId();
		}
		if (username == null) {
			username = get(attrs, USERNAME_FALLBACKS);
		}
		user.setUsername(username);

		String configuredRealName = (config == null) ? null : trimToNull(config.getRealNameAttr());
		String realName = (configuredRealName == null) ? null : get(attrs, configuredRealName);
		if (realName == null) {
			realName = get(attrs, REALNAME_FALLBACKS);
		}
		user.setRealName(realName);

		String configuredEmail = (config == null) ? null : trimToNull(config.getEmailAttr());
		String email = (configuredEmail == null) ? null : get(attrs, configuredEmail);
		if (email == null) {
			email = get(attrs, EMAIL_FALLBACKS);
		}
		user.setEmail(email);
		return user;
	}

	// ===================== 内部实现 =====================

	private static void putMap(Map<String, String> result, Map<?, ?> source) {
		for (Map.Entry<?, ?> entry : source.entrySet()) {
			String key = normalizeKey(entry.getKey());
			if (key.isEmpty()) {
				continue;
			}
			String value = toScalar(entry.getValue());
			if (value != null) {
				result.put(key, value);
			}
		}
	}

	/** 任意值 → 字符串：数组/集合取首个非空元素，嵌套对象转 JSON 串，null/空白 → null */
	private static String toScalar(Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof String) {
			return trimToNull((String) value);
		}
		if (value instanceof Collection) {
			for (Object element : (Collection<?>) value) {
				String scalar = toScalar(element);
				if (scalar != null) {
					return scalar;
				}
			}
			return null;
		}
		if (value.getClass().isArray()) {
			int length = java.lang.reflect.Array.getLength(value);
			for (int i = 0; i < length; i++) {
				String scalar = toScalar(java.lang.reflect.Array.get(value, i));
				if (scalar != null) {
					return scalar;
				}
			}
			return null;
		}
		if (value instanceof Map) {
			return JSON.toJSONString(value);
		}
		return String.valueOf(value);
	}

	private static String normalizeKey(Object key) {
		return (key == null) ? "" : key.toString().trim().toLowerCase();
	}

	private static String trimToNull(String value) {
		if (value == null) {
			return null;
		}
		String trimmed = value.trim();
		return trimmed.isEmpty() ? null : trimmed;
	}
}
