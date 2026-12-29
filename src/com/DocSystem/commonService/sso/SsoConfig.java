package com.DocSystem.commonService.sso;

import java.util.ArrayList;
import java.util.List;

import com.alibaba.fastjson.annotation.JSONField;

/**
 * 单点登录的全局配置（{@code system_setting.name='sso.config'} 的 JSON 结构）。
 *
 * <p>单轨存储：权威源只有数据库这一处，没有 properties 镜像；每次请求经
 * {@code SystemSettingService}（60s 缓存，写时失效）读取，保存即生效。</p>
 */
public class SsoConfig {

	public static final int VERSION = 1;

	private int version = VERSION;
	/** 总开关：关闭后登录面板不出 SSO 按钮、入口地址直接报错 */
	private boolean enabled = true;
	/** 系统外部访问地址（scheme://host[:port]，不带结尾 /）；用于拼回调地址；留空 = 按请求头推导 */
	private String baseUrl;
	/** 是否保留本地账号密码登录（关闭后登录面板只剩 SSO 按钮） */
	private boolean localLoginEnabled = true;
	/** 未登录访问时自动跳转到第一个启用的认证源（不弹登录框） */
	private boolean autoRedirect = false;
	/** 认证源列表（顺序即登录面板按钮顺序；id 缺省时取第一个启用的） */
	private List<SsoProviderConfig> providers = new ArrayList<SsoProviderConfig>();

	public int getVersion() {
		return version;
	}

	public void setVersion(int version) {
		this.version = version;
	}

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public String getBaseUrl() {
		return baseUrl;
	}

	public void setBaseUrl(String baseUrl) {
		this.baseUrl = baseUrl;
	}

	public boolean isLocalLoginEnabled() {
		return localLoginEnabled;
	}

	public void setLocalLoginEnabled(boolean localLoginEnabled) {
		this.localLoginEnabled = localLoginEnabled;
	}

	public boolean isAutoRedirect() {
		return autoRedirect;
	}

	public void setAutoRedirect(boolean autoRedirect) {
		this.autoRedirect = autoRedirect;
	}

	public List<SsoProviderConfig> getProviders() {
		return providers;
	}

	public void setProviders(List<SsoProviderConfig> providers) {
		this.providers = providers;
	}

	/** 启用中的认证源（保持列表顺序）；❗派生 getter 不入库 */
	@JSONField(serialize = false, deserialize = false)
	public List<SsoProviderConfig> getEnabledProviders() {
		List<SsoProviderConfig> list = new ArrayList<SsoProviderConfig>();
		if (providers != null) {
			for (SsoProviderConfig one : providers) {
				if (one != null && one.isEnabled()) {
					list.add(one);
				}
			}
		}
		return list;
	}
}
