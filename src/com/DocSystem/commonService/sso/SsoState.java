package com.DocSystem.commonService.sso;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import util.Encrypt.HMACSHA256;
import util.HexString;

/**
 * 单点登录的 state（OAuth2 {@code state} / CAS 放进 service 的 {@code state} 参数）。
 *
 * <p>无状态的签名令牌：{@code state = base64url(providerId|redirect|expiresAt|nonce[|lang]) + "." + HMAC-SHA256}。</p>
 * <ul>
 * <li>回调时校验签名 + 10 分钟有效期，防 CSRF 式的「登录固定」攻击；</li>
 * <li>登录成功后的跳转目标（redirect）只取自签名载荷、不取自回调 URL → 天然防开放重定向；</li>
 * <li>不依赖 Session、不依赖内存表：集群任意节点都能验（密钥 {@code sso.stateSecret} 存库共享）；</li>
 * <li>可选第 5 段 lang（"en"）：登录失败时按发起页的语言跳对应语言的提示页；4 段旧格式仍可验。</li>
 * </ul>
 */
public class SsoState {

	/** state 有效期（认证中心登录页停留时间上限） */
	public static final long TTL_MS = 10 * 60 * 1000L;

	private static final String SEPARATOR = "|";
	private static final SecureRandom RANDOM = new SecureRandom();

	/** 解析出的载荷 */
	public static class Payload {
		private final String providerId;
		private final String redirect;
		private final long expiresAt;
		private final String lang;

		Payload(String providerId, String redirect, long expiresAt, String lang) {
			this.providerId = providerId;
			this.redirect = redirect;
			this.expiresAt = expiresAt;
			this.lang = lang == null ? "" : lang;
		}

		public String getProviderId() {
			return providerId;
		}

		public String getRedirect() {
			return redirect;
		}

		public long getExpiresAt() {
			return expiresAt;
		}

		/** 发起登录的页面语言（"en" 或空 = 中文） */
		public String getLang() {
			return lang;
		}
	}

	private SsoState() {
	}

	/** 签发（中文页面发起） */
	public static String issue(String secret, String providerId, String redirect, long nowMillis) {
		return issue(secret, providerId, redirect, nowMillis, null);
	}

	/**
	 * 签发。
	 *
	 * @param lang 发起页语言（"en" 或 null），只允许字母数字，其它一律按中文处理
	 */
	public static String issue(String secret, String providerId, String redirect, long nowMillis, String lang) {
		String nonce = randomHex(16);
		String payload = providerId + SEPARATOR + redirect + SEPARATOR + (nowMillis + TTL_MS) + SEPARATOR + nonce;
		if (lang != null && lang.matches("[A-Za-z0-9]{1,8}")) {
			payload += SEPARATOR + lang;
		}
		String encoded = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
		return encoded + "." + HMACSHA256.hex(secret, encoded);
	}

	/**
	 * 校验并解析。
	 *
	 * @throws SsoException {@link SsoException#CODE_STATE}：格式不对 / 签名不符 / 已过期
	 */
	public static Payload verify(String secret, String state, long nowMillis) throws SsoException {
		if (state == null || state.trim().isEmpty()) {
			throw new SsoException(SsoException.CODE_STATE, "缺少 state 参数，请重新发起登录");
		}
		String trimmed = state.trim();
		int dot = trimmed.lastIndexOf('.');
		if (dot <= 0 || dot == trimmed.length() - 1) {
			throw new SsoException(SsoException.CODE_STATE, "state 格式不正确，请重新发起登录");
		}
		String encoded = trimmed.substring(0, dot);
		String signature = trimmed.substring(dot + 1);
		if (!HMACSHA256.verifyHex(secret, encoded, signature)) {
			throw new SsoException(SsoException.CODE_STATE, "state 校验失败，请重新发起登录");
		}

		String payload;
		try {
			payload = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			throw new SsoException(SsoException.CODE_STATE, "state 解码失败，请重新发起登录", e);
		}
		String[] parts = payload.split("\\" + SEPARATOR, -1);
		if ((parts.length != 4 && parts.length != 5) || parts[0].isEmpty()) {
			throw new SsoException(SsoException.CODE_STATE, "state 内容不完整，请重新发起登录");
		}
		long expiresAt;
		try {
			expiresAt = Long.parseLong(parts[2]);
		} catch (NumberFormatException e) {
			throw new SsoException(SsoException.CODE_STATE, "state 有效期字段不合法，请重新发起登录", e);
		}
		if (nowMillis > expiresAt) {
			throw new SsoException(SsoException.CODE_STATE, "登录请求已过期，请重新发起登录");
		}
		String lang = parts.length == 5 ? parts[4] : "";
		if (!lang.isEmpty() && !lang.matches("[A-Za-z0-9]{1,8}")) {
			lang = "";
		}
		return new Payload(parts[0], parts[1], expiresAt, lang);
	}

	private static String randomHex(int bytes) {
		byte[] buffer = new byte[bytes];
		RANDOM.nextBytes(buffer);
		return HexString.toHex(buffer);
	}
}
