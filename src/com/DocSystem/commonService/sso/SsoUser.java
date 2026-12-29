package com.DocSystem.commonService.sso;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 认证中心返回的用户身份（协议无关）：各 Provider 把 OAuth profile / CAS 票据校验结果统一成这个形状，
 * 交给 {@code SsoController} 做本地用户映射。
 *
 * <p>属性名一律小写归一化（见 {@link SsoAttrUtil#normalizeAttributes}），取值用
 * {@link SsoAttrUtil#get} 做大小写不敏感查询。</p>
 */
public class SsoUser {

	/** 认证中心返回的原始 id（OAuth profile 的 id / CAS 的 cas:user） */
	private String idpId;
	/** 用于匹配本地用户的用户名（已解析：配置的属性 → id → 常见字段名兜底） */
	private String username;
	private String realName;
	private String email;
	/** 归一化后的全部属性（键小写） */
	private Map<String, String> attributes = new LinkedHashMap<String, String>();

	public String getIdpId() {
		return idpId;
	}

	public void setIdpId(String idpId) {
		this.idpId = idpId;
	}

	public String getUsername() {
		return username;
	}

	public void setUsername(String username) {
		this.username = username;
	}

	public String getRealName() {
		return realName;
	}

	public void setRealName(String realName) {
		this.realName = realName;
	}

	public String getEmail() {
		return email;
	}

	public void setEmail(String email) {
		this.email = email;
	}

	public Map<String, String> getAttributes() {
		return attributes;
	}

	public void setAttributes(Map<String, String> attributes) {
		this.attributes = attributes;
	}
}
