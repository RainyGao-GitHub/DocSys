package com.DocSystem.commonService.sso;

/**
 * 单点登录认证源（IdP）的协议类型。
 *
 * <p>新增一个协议 = 加一个枚举项 + 一个 {@link SsoProvider} 实现 + 管理页编辑弹窗一个分区；
 * 控制器（{@code SsoController}）、配置存储（{@code SsoConfigStore}）、登录面板、本地用户映射全部不动。
 * 管理页的协议下拉由后端按本枚举返回。</p>
 *
 * <p>配置存在 {@code system_setting} 表的 {@code sso.config} 键里（JSON），每个认证源一个元素。</p>
 */
public enum SsoProviderType {

	/** OAuth2.0 授权码模式：authorize → code → accessToken → profile（正方 CAS 系推荐方式） */
	OAUTH2("oauth2", "OAuth2.0",
			new String[] { "authorizeUrl", "tokenUrl", "profileUrl", "clientId" }),

	/** CAS 协议：login?service= → ticket → serviceValidate（XML） */
	CAS("cas", "CAS",
			new String[] { "casServerUrlPrefix" });

	private final String code;
	private final String displayName;
	private final String[] requiredFields;

	SsoProviderType(String code, String displayName, String[] requiredFields) {
		this.code = code;
		this.displayName = displayName;
		this.requiredFields = requiredFields;
	}

	public String getCode() {
		return code;
	}

	public String getDisplayName() {
		return displayName;
	}

	/** 该协议必填的配置字段名（用于校验与 UI 必填标记） */
	public String[] getRequiredFields() {
		return requiredFields;
	}

	/** code → 枚举（未知 / 空 → null，调用方需自行处理） */
	public static SsoProviderType fromCode(String code) {
		if (code == null || code.trim().isEmpty()) {
			return null;
		}
		String trimmed = code.trim();
		for (SsoProviderType type : values()) {
			if (type.code.equalsIgnoreCase(trimmed)) {
				return type;
			}
		}
		return null;
	}
}
