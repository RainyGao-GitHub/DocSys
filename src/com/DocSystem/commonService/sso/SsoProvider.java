package com.DocSystem.commonService.sso;

import java.util.Map;

/**
 * 单点登录协议适配接口。
 *
 * <p>两个方法都可以脱离网络单独验证：{@link #buildLoginUrl} 只拼 URL；
 * {@link #handleCallback} 的输入是回调参数表（由控制器从 request 抽取），真正发 HTTP 的只有 impl 内部。
 * 真正的 HTTP 收发统一走 {@link com.DocSystem.commonService.http.SimpleHttpClient}。</p>
 *
 * <p><b>这是给未来协议（SAML / OIDC 等）留的扩展点</b>：新增协议 = 实现 + 注册到
 * {@link SsoProviders} + {@link SsoProviderType} 加一项；控制器、配置存储、登录面板、本地用户映射全部不动。</p>
 */
public interface SsoProvider {

	SsoProviderType getType();

	/**
	 * 构造「跳转到认证中心」的地址。
	 *
	 * @param callbackUrl 回调地址（= 单点请求地址，含 ?id=…）
	 * @param state       签名后的 state（OAuth 放 state 参数；CAS 放进 service 的查询串）
	 */
	String buildLoginUrl(SsoProviderConfig config, String callbackUrl, String state);

	/** 回调参数里是否带有本协议的凭据（OAuth2：code；CAS：ticket） */
	boolean hasCredential(Map<String, String> params);

	/**
	 * 处理回调：用凭据换取用户身份。
	 *
	 * @param params      回调参数（code / ticket / error / error_description …）
	 * @param callbackUrl 与发起时相同的回调地址
	 * @param state       已校验通过的 state（CAS 需要用它逐字节还原 service）
	 * @throws SsoException 认证中心返回错误 / 不可达 / 未返回用户名
	 */
	SsoUser handleCallback(SsoProviderConfig config, Map<String, String> params, String callbackUrl, String state)
			throws SsoException;
}
