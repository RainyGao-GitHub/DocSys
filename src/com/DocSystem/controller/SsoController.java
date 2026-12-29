package com.DocSystem.controller;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import com.DocSystem.common.Log;
import com.DocSystem.commonService.sso.SsoAttrUtil;
import com.DocSystem.commonService.sso.SsoConfig;
import com.DocSystem.commonService.sso.SsoException;
import com.DocSystem.commonService.sso.SsoProvider;
import com.DocSystem.commonService.sso.SsoProviderConfig;
import com.DocSystem.commonService.sso.SsoProviders;
import com.DocSystem.commonService.sso.SsoState;
import com.DocSystem.commonService.sso.SsoUrls;
import com.DocSystem.commonService.sso.SsoUser;
import com.DocSystem.entity.User;
import com.DocSystem.service.sso.SsoConfigStore;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import util.Encrypt.MD5;
import util.ReturnAjax;

/**
 * 单点登录（SSO）对外端点。三个端点都是「未登录即可访问」的页面级跳转（已登记 MyInterceptor 白名单）：
 * <ul>
 * <li>{@code GET /Sso/login.do?id=P&redirect=R}：<b>单点请求地址 = 回调地址</b>。无 code/ticket → 302 认证中心；
 * 有 → 验 state、换用户、建会话、302 到 R。</li>
 * <li>{@code GET /Sso/logout.do?id=P}：<b>业务系统退出地址</b>（认证中心/门户反向调用），清本地会话后回首页。</li>
 * <li>{@code GET /Sso/providers.do}：登录面板用的公开接口（启用中的认证源 + 全局开关）。</li>
 * </ul>
 *
 * <p>协议细节全部在 {@link SsoProvider} 实现里；本地用户映射复刻 {@code BaseController.ldapLoginCheck}。</p>
 */
@Controller
@RequestMapping("/Sso")
public class SsoController extends BaseController {

	@Autowired
	private SsoConfigStore ssoConfigStore;

	// ===================== 入口 + 回调 =====================

	@RequestMapping("/login.do")
	public void login(String id, String redirect, String lang, HttpServletRequest request, HttpSession session,
			HttpServletResponse response) {
		Log.infoHead("************** Sso login ****************");

		User loginUser = null;
		String providerId = (id == null) ? "" : id.trim();
		//发起页语言：英文站页面会带 &lang=en，失败时跳对应语言的提示页；回调时以签名载荷里的为准
		String resultLang = SsoUrls.normalizeLang(lang);
		try {
			if (ssoConfigStore == null) {
				throw new SsoException(SsoException.CODE_CONFIG, "单点登录配置服务不可用");
			}
			if (!SsoConfigStore.isSupported(docSysType)) {
				throw new SsoException(SsoException.CODE_CONFIG, "当前版本不支持单点登录认证（需企业版）");
			}
			SsoConfig config = ssoConfigStore.load();
			SsoProviderConfig provider = ssoConfigStore.findProvider(providerId);
			if (provider == null) {
				throw new SsoException(SsoException.CODE_CONFIG, "单点登录未启用或认证源不存在，请联系管理员");
			}
			providerId = provider.getId();
			SsoProvider impl = SsoProviders.get(provider);
			if (impl == null) {
				throw new SsoException(SsoException.CODE_CONFIG, "认证源协议类型不支持：" + provider.getType());
			}

			Map<String, String> params = SsoUrls.extractCallbackParams(request);
			String externalBaseUrl = SsoUrls.getExternalBaseUrl(request, config.getBaseUrl());
			String callbackUrl = SsoUrls.buildCallbackUrl(provider, externalBaseUrl);

			if (!impl.hasCredential(params)) {
				//认证中心直接把错误带回（应用未开通、授权被拒等）
				String callbackError = SsoUrls.describeCallbackError(params);
				if (callbackError != null) {
					//回调 URL 上没有 lang 参数，提示页语言尽量取自 state
					String stateLang = langFromState(params.get("state"));
					if (stateLang != null) {
						resultLang = stateLang;
					}
					throw new SsoException(SsoException.CODE_IDP, callbackError);
				}
				//---------- 入口：跳转认证中心 ----------
				String target = SsoUrls.sanitizeRedirect(redirect);
				if (redirect != null && !redirect.trim().isEmpty() && target == null) {
					throw new SsoException(SsoException.CODE_CONFIG, "跳转地址不合法（只允许本站 /DocSystem/ 下的路径）");
				}
				if (target == null) {
					target = SsoUrls.DEFAULT_REDIRECT;
				}
				String state = SsoState.issue(ssoConfigStore.getOrCreateStateSecret(), providerId, target,
						System.currentTimeMillis(), resultLang);
				String loginUrl = impl.buildLoginUrl(provider, callbackUrl, state);
				Log.info("Sso login 跳转认证中心 provider:" + providerId + " type:" + provider.getType());
				response.sendRedirect(loginUrl);
				return;
			}

			//---------- 回调：换取用户身份 ----------
			String state = params.get("state");
			SsoState.Payload payload = SsoState.verify(ssoConfigStore.getOrCreateStateSecret(), state,
					System.currentTimeMillis());
			if (!payload.getLang().isEmpty()) {
				resultLang = payload.getLang();
			}
			if (!providerId.equals(payload.getProviderId())) {
				throw new SsoException(SsoException.CODE_STATE, "state 与认证源不匹配，请重新发起登录");
			}
			SsoUser ssoUser = impl.handleCallback(provider, params, callbackUrl, state);
			loginUser = resolveLocalUser(request, provider, ssoUser);

			setupLoginSession(request, session, loginUser);
			session.setAttribute(SESSION_ATTR_SSO_PROVIDER, providerId);

			//审计只记认证源与用户名（不记 code/token）
			addSystemLog(request, loginUser, "login", "sso", "单点登录", null, "成功", null, null, null,
					"认证源:" + provider.getName() + "(" + providerId + ")");
			Log.info("Sso login 成功 provider:" + providerId + " userName:" + loginUser.getName());

			//跳转目标来自签名载荷（签发前已校验为本站路径）
			String target = SsoUrls.sanitizeRedirect(payload.getRedirect());
			response.sendRedirect(target == null ? SsoUrls.DEFAULT_REDIRECT : target);
		} catch (SsoException e) {
			Log.warn("Sso login 失败 [" + e.getCode() + "] provider:" + providerId + " " + e.getMessage());
			logSsoFailure(request, providerId, e.getCode() + " " + e.getMessage());
			redirectWithError(response, e.getMessage(), resultLang);
		} catch (Exception e) {
			errorLog("Sso login 异常！");
			errorLog(e);
			logSsoFailure(request, providerId, "EXCEPTION " + e.getClass().getSimpleName());
			redirectWithError(response, "单点登录异常，请稍后重试或联系管理员", resultLang);
		}
	}

	// ===================== 业务系统退出地址 =====================

	/** 业务系统退出地址；英文站可在地址后加 &lang=en，退出后回英文首页 */
	@RequestMapping("/logout.do")
	public void logout(String lang, HttpServletRequest request, HttpSession session, HttpServletResponse response) {
		Log.infoHead("************** Sso logout ****************");
		User loginUser = (User) session.getAttribute("login_user");
		clearLoginSession(session, response);
		if (loginUser != null) {
			addSystemLog(request, loginUser, "logout", "sso", "退出登录", null, "成功", null, null, null, "业务系统退出地址");
			Log.info("Sso logout 成功 userName:" + loginUser.getName());
		}
		try {
			response.sendRedirect(SsoUrls.indexPathFor(lang));
		} catch (Exception e) {
			errorLog("Sso logout 跳转失败");
			errorLog(e);
		}
	}

	// ===================== 登录面板数据（公开） =====================

	@RequestMapping("/providers.do")
	public void providers(HttpServletRequest request, HttpServletResponse response) {
		Log.infoHead("************** Sso providers ****************");
		ReturnAjax rt = new ReturnAjax();

		JSONArray list = new JSONArray();
		boolean ssoActive = false;
		boolean localLoginEnabled = true;
		boolean autoRedirect = false;
		try {
			if (ssoConfigStore != null && SsoConfigStore.isSupported(docSysType)) {
				SsoConfig config = ssoConfigStore.load();
				ssoActive = config.isEnabled() && !config.getEnabledProviders().isEmpty();
				if (ssoActive) {
					for (SsoProviderConfig one : config.getEnabledProviders()) {
						JSONObject item = new JSONObject(true);
						item.put("id", one.getId());
						item.put("name", one.getName());
						item.put("type", one.getType());
						item.put("loginUrl", SsoUrls.LOGIN_PATH + "?id=" + SsoUrls.urlEncode(one.getId()));
						list.add(item);
					}
					//只有 SSO 真的可用时才允许隐藏本地登录，避免把所有人锁在门外
					localLoginEnabled = config.isLocalLoginEnabled();
					autoRedirect = config.isAutoRedirect();
				}
			}
		} catch (Exception e) {
			//读配置失败按「未启用」处理，不影响登录面板
			errorLog("Sso providers 读取配置异常");
			errorLog(e);
			list = new JSONArray();
			ssoActive = false;
			localLoginEnabled = true;
			autoRedirect = false;
		}

		JSONObject data = new JSONObject(true);
		data.put("enabled", ssoActive);
		data.put("localLoginEnabled", localLoginEnabled);
		data.put("autoRedirect", autoRedirect);
		data.put("providers", list);
		rt.setData(data);
		writeJson(rt, response);
	}

	// ===================== 本地用户映射（复刻 ldapLoginCheck） =====================

	/**
	 * 认证中心身份 → 本地用户：按用户名匹配；不存在且认证源允许则自动创建（createType=11、随机密码）；
	 * 真实姓名/邮箱以认证中心为准（仅会话内，不回写，与 LDAP 一致）。
	 */
	private User resolveLocalUser(HttpServletRequest request, SsoProviderConfig provider, SsoUser ssoUser)
			throws SsoException {
		if (checkIfClientNetworkIsSafe(request) == false) {
			throw new SsoException(SsoException.CODE_LOCAL, "请在安全网络环境下访问!");
		}

		String userName = (ssoUser.getUsername() == null) ? "" : ssoUser.getUsername().trim();
		if (userName.isEmpty()) {
			throw new SsoException(SsoException.CODE_NO_USER,
					"认证中心未返回用户名，请联系管理员核对「返回属性」与属性映射配置");
		}

		User dbUser = getUserByName(userName);
		if (dbUser == null) {
			if (!provider.isAutoCreateUser()) {
				Log.info("resolveLocalUser() 用户不存在且认证源不允许自动创建: " + userName);
				throw new SsoException(SsoException.CODE_LOCAL, "账号 [" + userName + "] 未开通，请联系管理员");
			}

			ReturnAjax rt = new ReturnAjax();
			if (checkSystemUsersCount(rt) == false) {
				throw new SsoException(SsoException.CODE_LOCAL, firstLine(rt.getMsgInfo(), "系统用户数已达授权上限"));
			}

			User newUser = new User();
			newUser.setName(userName);
			newUser.setRealName(ssoUser.getRealName());
			newUser.setNickName(ssoUser.getRealName());
			newUser.setEmail(ssoUser.getEmail());
			//随机密码：仅占位，createType=11 的用户不允许本地密码登录
			newUser.setPwd(MD5.md5(UUID.randomUUID().toString() + UUID.randomUUID().toString()));
			newUser.setCreateType(UserCreateType_SSOLogin);
			newUser.setCreateTime(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));

			//外部认证创建的用户不检查电话和邮箱
			if (userCheck(newUser, false, false, rt) == false) {
				throw new SsoException(SsoException.CODE_LOCAL, firstLine(rt.getMsgInfo(), "创建用户失败"));
			}
			if (userService.addUser(newUser) == 0) {
				throw new SsoException(SsoException.CODE_LOCAL, "创建用户失败，请稍后重试");
			}
			//重新读取user信息，因为需要userId，否则后续的逻辑会出现问题
			dbUser = getUserByName(userName);
			if (dbUser == null) {
				throw new SsoException(SsoException.CODE_LOCAL, "创建用户失败，请稍后重试");
			}
			Log.info("resolveLocalUser() 单点登录自动创建用户: " + userName);
		}

		if (checkIfClientNetworkIsSafeForUser(request, dbUser.getId()) == false) {
			Log.debug("resolveLocalUser() 用户当前处于非安全网络，禁止登录！");
			throw new SsoException(SsoException.CODE_LOCAL, "请在安全网络环境下访问!");
		}

		//登录用户的真实姓名和邮箱总是以认证中心的为准,因为认证中心上可能已经更新了（仅会话内，同 LDAP）
		if (ssoUser.getRealName() != null) {
			dbUser.setRealName(ssoUser.getRealName());
		}
		if (ssoUser.getEmail() != null) {
			dbUser.setEmail(ssoUser.getEmail());
		}
		Log.debug("resolveLocalUser() userName:" + dbUser.getName() + " attrs:" + SsoAttrUtil.get(ssoUser.getAttributes(), "yhlx", "dwmc"));
		return dbUser;
	}

	// ===================== 内部实现 =====================

	private void logSsoFailure(HttpServletRequest request, String providerId, String content) {
		try {
			User tmpUser = new User();
			tmpUser.setName("sso:" + (providerId == null || providerId.isEmpty() ? "-" : providerId));
			addSystemLog(request, tmpUser, "login", "sso", "单点登录", null, "失败", null, null, null, content);
		} catch (Exception e) {
			//审计失败不影响主流程
			Log.debug("logSsoFailure() 失败: " + e.getMessage());
		}
	}

	/** 从 state 里取发起页语言（"en"）；state 无效或为中文发起时返回 null */
	private String langFromState(String state) {
		if (ssoConfigStore == null || state == null || state.trim().isEmpty()) {
			return null;
		}
		try {
			String lang = SsoState.verify(ssoConfigStore.getOrCreateStateSecret(), state, System.currentTimeMillis()).getLang();
			return lang.isEmpty() ? null : lang;
		} catch (Exception e) {
			return null;
		}
	}

	/** 登录失败 → 提示页（按发起页语言取中/英版本） */
	private void redirectWithError(HttpServletResponse response, String message, String lang) {
		try {
			response.sendRedirect(SsoUrls.resultPathFor(lang) + "?error="
					+ SsoUrls.urlEncode(message == null ? "单点登录失败" : message));
		} catch (Exception e) {
			errorLog("redirectWithError 失败");
			errorLog(e);
		}
	}

	private static String firstLine(String text, String fallback) {
		if (text == null || text.trim().isEmpty()) {
			return fallback;
		}
		String[] lines = text.split("\n");
		for (String line : lines) {
			if (!line.trim().isEmpty()) {
				return line.trim();
			}
		}
		return fallback;
	}
}
