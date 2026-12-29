package com.DocSystem.commonService.sso;

/**
 * 单点登录流程中的可预期失败（配置缺失、认证中心返回错误、state 校验失败、用户未开通……）。
 *
 * <p>{@link #getMessage()} 是可以直接展示给用户的中文文案；{@link #getCode()} 供日志归类，
 * 二者都<b>不得</b>包含 clientSecret / code / access_token。</p>
 */
public class SsoException extends Exception {

	private static final long serialVersionUID = 1L;

	/** 流程被篡改或超时（state 不合法、认证源不匹配） */
	public static final String CODE_STATE = "SSO_STATE";
	/** 认证源未启用 / 配置不完整 */
	public static final String CODE_CONFIG = "SSO_CONFIG";
	/** 认证中心返回错误或不可达 */
	public static final String CODE_IDP = "SSO_IDP";
	/** 认证中心未返回可用的用户名 */
	public static final String CODE_NO_USER = "SSO_NO_USER";
	/** 本地用户未开通 / 不允许自动创建 / 授权人数超限 / 网络受限 */
	public static final String CODE_LOCAL = "SSO_LOCAL";

	private final String code;

	public SsoException(String code, String message) {
		super(message);
		this.code = code;
	}

	public SsoException(String code, String message, Throwable cause) {
		super(message, cause);
		this.code = code;
	}

	public String getCode() {
		return code;
	}
}
