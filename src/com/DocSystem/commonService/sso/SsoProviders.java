package com.DocSystem.commonService.sso;

import com.DocSystem.commonService.sso.impl.CasProvider;
import com.DocSystem.commonService.sso.impl.OAuth2Provider;

/**
 * 协议类型 → 实现的注册表（无状态单例）。
 *
 * <p>新增协议时在这里注册一行即可。</p>
 */
public class SsoProviders {

	private static final OAuth2Provider OAUTH2 = new OAuth2Provider();
	private static final CasProvider CAS = new CasProvider();

	private SsoProviders() {
	}

	/** 未知类型 → null（调用方按配置错误处理） */
	public static SsoProvider get(SsoProviderType type) {
		if (type == null) {
			return null;
		}
		switch (type) {
		case OAUTH2:
			return OAUTH2;
		case CAS:
			return CAS;
		default:
			return null;
		}
	}

	/** 便捷重载：按配置里的 type 字符串取实现 */
	public static SsoProvider get(SsoProviderConfig config) {
		return (config == null) ? null : get(config.getTypeEnum());
	}
}
