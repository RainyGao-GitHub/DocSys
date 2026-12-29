package com.DocSystem.controller;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import javax.naming.NamingException;
import javax.naming.ldap.LdapContext;

import org.redisson.Redisson;
import org.redisson.api.RLock;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.multipart.MultipartFile;
import util.DateFormat;
import util.LDAPUtil;
import util.LLMUtil;
import util.ReadProperties;
import util.ReturnAjax;
import util.Encrypt.MD5;
import com.DocSystem.entity.DocAuth;
import com.DocSystem.entity.DocLock;
import com.DocSystem.entity.GroupMember;
import com.DocSystem.entity.Repos;
import com.DocSystem.entity.Doc;
import com.DocSystem.entity.User;
import com.DocSystem.entity.ReposAuth;
import com.DocSystem.entity.ReposMember;
import com.DocSystem.entity.UserGroup;

import com.DocSystem.service.impl.ReposServiceImpl;
import com.DocSystem.service.impl.UserServiceImpl;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.DocSystem.common.BaseFunction;
import com.DocSystem.common.DataRootService;
import com.DocSystem.common.FileUtil;
import com.DocSystem.common.Log;
import com.DocSystem.common.LogFileUtil;
import com.DocSystem.common.NativeLibPruner;
import com.DocSystem.common.OS;
import com.DocSystem.common.UserListImporter;
import com.DocSystem.common.Path;
import com.DocSystem.common.constants;
import com.DocSystem.common.entity.AuthCode;
import com.DocSystem.common.entity.IPRuleConfig;
import com.DocSystem.common.entity.LLMAccessCheckResult;
import com.DocSystem.common.entity.LdapLoginCheckResult;
import com.DocSystem.common.entity.QueryResult;
import com.DocSystem.common.entity.SystemAllowedNetworkConfig;
import com.DocSystem.common.entity.SystemLog;
import com.DocSystem.common.entity.LDAPConfig;
import com.DocSystem.common.entity.SystemLDAPConfig;
import com.DocSystem.common.entity.SystemLLMConfig;
import com.DocSystem.common.entity.LongTermTask;
import com.DocSystem.common.entity.BackupTask;
import com.DocSystem.common.entity.GenericTask;
import com.DocSystem.commonService.mail.MailConfig;
import com.DocSystem.commonService.mail.MailAliyunConfig;
import com.DocSystem.commonService.mail.MailConfigForm;
import com.DocSystem.commonService.mail.MailEncryption;
import com.DocSystem.commonService.mail.MailMessage;
import com.DocSystem.commonService.mail.MailProviderType;
import com.DocSystem.commonService.mail.MailSendResult;
import com.DocSystem.commonService.mail.MailSender;
import com.DocSystem.commonService.mail.MailSmtpConfig;
import com.DocSystem.commonService.mail.MailTencentConfig;
import com.DocSystem.commonService.sms.SmsConfig;
import com.DocSystem.commonService.sms.SmsConfigForm;
import com.DocSystem.commonService.sms.SmsProviderType;
import com.DocSystem.commonService.sms.SmsScene;
import com.DocSystem.commonService.sms.SmsSendResult;
import com.DocSystem.commonService.sms.SmsSender;
import com.DocSystem.controller.BaseController;
import com.DocSystem.service.sms.SmsConfigStore;
import com.DocSystem.commonService.ldap.LdapServerConfig;
import com.DocSystem.commonService.ldap.LdapServersConfig;
import com.DocSystem.service.ldap.LdapConfigStore;
import com.DocSystem.commonService.sso.SsoConfig;
import com.DocSystem.commonService.sso.SsoProbe;
import com.DocSystem.commonService.sso.SsoProviderConfig;
import com.DocSystem.commonService.sso.SsoProviderType;
import com.DocSystem.commonService.sso.SsoUrls;
import com.DocSystem.service.sso.SsoConfigStore;

@Controller
@RequestMapping("/Manage")
public class ManageController extends BaseController{
	@Autowired
	private UserServiceImpl userService;

	@Autowired
	private SsoConfigStore ssoConfigStore;

	@Autowired
	private ReposServiceImpl reposService;

	@Autowired
	private LdapConfigStore ldapConfigStore;

	/** 发送测试短信时，回显的运营商原始响应上限（避免超大响应把页面撑爆） */
	private static final int MAX_SMS_RAW_LEN = 1000;

	/** 保存短信配置时，错误提示最多列几条（其余折叠为条数） */
	private static final int MAX_SMS_ERROR_ITEMS = 3;

	/** 发送测试邮件时，回显的 SMTP 原始响应上限 */
	private static final int MAX_MAIL_RAW_LEN = 1000;

	/** 保存邮件配置时，错误提示最多列几条（其余折叠为条数） */
	private static final int MAX_MAIL_ERROR_ITEMS = 3;

	
	/********** 系统初始化 ***************/
	@RequestMapping("/docSysInit.do")
	public void docSysInit(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** docSysInit.do ***********************");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		Log.debug("docSysInit.do docSysInit() Start docSysInitState:" + docSysIniState);
		if(docSysIniState == 1)
		{
			Log.debug("docSysInit.do 用户自定义数据库配置文件与系统数据库配置文件不一致，等待重启生效！");
			rt.setData("needRestart");
			writeJson(rt, response);
			return;
		}
				
		String ret = docSysInit(true);
		switch(ret)
		{
		case "ok":
			docSysIniState = 0;
			break;
		case "needRestart":
			docSysIniState = 1;
			break;
		default:
			docSysIniState = -2;
			docSysErrorLog(ret, rt);
			break;
		}
		
		Log.debug("docSysInit.do docSysInit() End docSysInitState:" + docSysIniState);
		
		rt.setData(ret);
		writeJson(rt, response);
	}

	/********** 获取系统初始化配置 ***************/
	@RequestMapping("/getDocSysInitConfig.do")
	public void getDocSysInitConfig(HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getDocSysInitConfig.do ***********************");
		ReturnAjax rt = new ReturnAjax();

		JSONObject config = new JSONObject();
		config.put("docSysInitState", getDocSysInitState());
		config.put("docSysInitAuthCode", getDocSysInitAuthCode());
		config.put("serverIP", getServerIP());

		rt.setData(config);
		writeJson(rt, response);
	}

	/********** 获取Office编辑器运行时配置 ***************/
	@RequestMapping("/getOfficeEditorConfig.do")
	public void getOfficeEditorConfig(HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getOfficeEditorConfig.do ***********************");
		ReturnAjax rt = new ReturnAjax();

		String officeEditorApi = getOfficeEditor(request);
		JSONObject config = new JSONObject();
		config.put("officeEditorApi", officeEditorApi);
		config.put("officeEditorType", getOfficeEditorType());

		if(officeEditorApi == null || officeEditorApi.isEmpty())
		{
			rt.setError("Office编辑器不可用");
			rt.setData(config);
			writeJson(rt, response);
			return;
		}

		rt.setData(config);
		writeJson(rt, response);
	}
	
	/********** 获取轮播图配置 ***************/
	@RequestMapping("/getBannerConfig.do")
	public void getBannerConfig(String serverIP, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getBannerConfig.do ***********************");

		Log.debug("getBannerConfig() serverIP:" + serverIP);
		collectDocSysInstallationInfo(serverIP, request);
		
		ReturnAjax rt = new ReturnAjax();

		//设置跨域访问允许
		response.setHeader("Access-Control-Allow-Origin", "*");
		response.setHeader("Access-Control-Allow-Methods", " GET,POST,OPTIONS,HEAD");
		response.setHeader("Access-Control-Allow-Headers", "Content-Type,Accept,Authorization");
		response.setHeader("Access-Control-Expose-Headers", "Set-Cookie");
		
		String BannerConfigPath = docSysIniPath;
		if(FileUtil.isFileExist(BannerConfigPath + "bannerConfig.json") == false)
		{
			BannerConfigPath = docSysWebPath + "WEB-INF/classes/";
			if(FileUtil.isFileExist(BannerConfigPath + "bannerConfig.json") == false)
			{
				docSysErrorLog("bannerConfig.json文件不存在",rt);
				writeJson(rt, response);
				return;	
			}
		}
		
		String s = FileUtil.readDocContentFromFile(BannerConfigPath, "bannerConfig.json");
		JSONObject jobj = JSON.parseObject(s);
		if(jobj == null)
		{
			docSysErrorLog("解析bannerConfig.json文件失败",rt);
			writeJson(rt, response);
			return;	
		}
		
		JSONArray list = jobj.getJSONArray("BannerConfigList");
		rt.setData(list);
		writeJson(rt, response);
	}

	/**
	 * 获取系统邮件配置（**旧接口，保留形状**）。
	 *
	 * <p>【M3 改造】数据来源由 {@code docSysConfig.properties} 改为 {@code system_setting} 表，
	 * 但响应仍是老页面认识的三字段 {@code host/email/pwd}，所以改造期间老页面照用不误。
	 * 新页面请用 {@link #getSystemMailConfig(String, HttpSession, HttpServletRequest, HttpServletResponse)}
	 * （返回结构化配置 + 供应商元数据 + 提醒项）。
	 */
	@RequestMapping("/getSystemEmailConfig.do")
	public void getSystemEmailConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemEmailConfig.do ***********************");

		Log.debug("getSystemEmailConfig()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		MailConfig config = mailConfigStore.load();
		MailSmtpConfig smtp = (config.getSmtp() == null) ? new MailSmtpConfig() : config.getSmtp();
		
		JSONObject data = new JSONObject();
		data.put("host", nullToEmpty(smtp.getHost()));
		data.put("email", nullToEmpty(config.getEffectiveFrom()));
		data.put("pwd", nullToEmpty(smtp.getPassword()));
		rt.setData(data);
		writeJson(rt, response);
	}
	
	/**
	 * 设置系统邮件配置（**旧接口，保留参数**）。
	 *
	 * <p>【M3 改造】只写 {@code system_setting} 表（不再回写 properties，方案决策 10）；
	 * 老页面只提交 {@code host/email/pwd}，按「**只改用户真的改了的字段**」合并到已保存配置，
	 * 其余（端口/加密方式/发件人显示名/超时…）保持不变。
	 */
	@RequestMapping("/setSystemEmailConfig.do")
	public void setSystemEmailConfig(String authCode,String host, String email, String pwd, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemEmailConfig.do ***********************");
		
		Log.debug("setSystemEmailConfig() host:" + host + " email:" + email + " pwd:" + pwd);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		if(host == null && email == null && pwd == null)
		{
			docSysErrorLog("没有参数改动，请重新设置！", rt);
			writeJson(rt, response);			
			return;
		}
		
		MailConfig config = mailConfigStore.load();
		if(host != null)
		{
			config.getSmtp().setHost(host.trim());
		}
		if(email != null)
		{
			config.getSmtp().setAccount(email.trim());
			config.setFrom(email.trim());
		}
		if(pwd != null)
		{
			config.getSmtp().setPassword(pwd);
		}
		
		if(mailConfigStore.save(config))
		{
			Log.info("setSystemEmailConfig() 保存成功 host:" + config.getSmtp().getHost());
			addSystemLog(request, accessUser, "setSystemEmailConfig", "setSystemEmailConfig", "修改系统邮件配置", null,
					"成功", null, null, null, "host:" + config.getSmtp().getHost() + " account:" + MailSender.maskEmail(config.getSmtp().getAccount()));
		}
		else
		{
			rt.setError("保存失败，请检查系统日志");
			addSystemLog(request, accessUser, "setSystemEmailConfig", "setSystemEmailConfig", "修改系统邮件配置", null,
					"失败", null, null, null, "host:" + config.getSmtp().getHost());
		}
		
		writeJson(rt, response);
	}

	/**
	 * 获取邮件服务配置（**新接口**，与短信 {@code getSystemSmsConfig.do} 同形状）。
	 *
	 * <p>返回 {@code {config, providerTypes, encryptionTypes, warnings, errors}}：
	 * 表格页面直接渲染，供应商下拉与必填标记都来自枚举元数据（加新供应商无需改页面）。
	 */
	@RequestMapping("/getSystemMailConfig.do")
	public void getSystemMailConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemMailConfig.do ***********************");

		Log.debug("getSystemMailConfig()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		MailConfig config = mailConfigStore.load();

		JSONObject data = new JSONObject();
		data.put("config", config);
		data.put("providerTypes", buildMailProviderTypes());
		data.put("providerDefaults", buildMailProviderDefaults());
		data.put("encryptionTypes", buildMailEncryptionTypes());
		data.put("httpParamsText", MailConfigForm.formatParamPairs(
				config.getHttp() == null ? null : config.getHttp().getParams()));
		data.put("warnings", mailConfigStore.getWarnings(config));
		data.put("errors", mailConfigStore.validate(config));
		rt.setData(data);
		writeJson(rt, response);
	}

	/**
	 * 保存邮件服务配置（**新接口**）。
	 *
	 * <p>结构化表单字段优先；只带旧三参数时按「首次迁移同款规则」解析（方案 §2.4）。
	 * 校验不过直接返回错误（保持编辑态），不写库。
	 */
	@RequestMapping("/setSystemMailConfig.do")
	public void setSystemMailConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemMailConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		MailConfig config = buildMailConfigFromRequest(request);
		if(config == null)
		{
			docSysErrorLog("没有参数改动，请重新设置！", rt);
			writeJson(rt, response);			
			return;
		}

		String error = validateMailConfig(config);
		if(error != null)
		{
			rt.setError(error);
			addSystemLog(request, accessUser, "setSystemMailConfig", "setSystemMailConfig", "修改邮件服务配置", null,
					"失败", null, null, null, "provider:" + config.getProvider() + " reason:" + error);
			writeJson(rt, response);
			return;
		}

		if(mailConfigStore.save(config))
		{
			Log.info("setSystemMailConfig() 保存成功 provider:" + config.getProvider() + " enabled:" + config.isEnabled());
			addSystemLog(request, accessUser, "setSystemMailConfig", "setSystemMailConfig", "修改邮件服务配置", null,
					"成功", null, null, null, "provider:" + config.getProvider() + " enabled:" + config.isEnabled()
					+ " host:" + config.getSmtp().getHost() + " encryption:" + config.getSmtp().getEncryption());
		}
		else
		{
			rt.setError("保存失败，请检查系统日志");
			addSystemLog(request, accessUser, "setSystemMailConfig", "setSystemMailConfig", "修改邮件服务配置", null,
					"失败", null, null, null, "provider:" + config.getProvider());
		}

		writeJson(rt, response);
	}

	/**
	 * 发送测试邮件（方案 §2.4 的试发弹窗后端）。
	 *
	 * <p>请求里带了邮件表单字段时，用**页面上的未保存值**发送（可先试后存）；
	 * 一个字段都没带时用已保存的配置。失败原因（含 SMTP 返回码/被拒地址）原样回传，
	 * 便于管理员自助定位 —— 这正是老实现最缺的一环（原来只有一句「发送系统邮件失败！」）。
	 */
	@RequestMapping("/testSystemMailConfig.do")
	public void testSystemMailConfig(String toEmail, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** testSystemMailConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		if(toEmail == null || toEmail.trim().isEmpty())
		{
			rt.setError("请填写接收测试邮件的邮箱地址");
			writeJson(rt, response);
			return;
		}

		MailConfig config = buildMailConfigFromRequest(request);
		if(config == null)
		{
			config = mailConfigStore.load();	// 未带表单字段 → 用已保存配置
		}

		String error = validateMailConfig(config);
		if(error != null)
		{
			rt.setError(error);
			writeJson(rt, response);
			return;
		}

		String subject = "MxsDoc 邮件服务测试";
		String content = "如果您收到了这封邮件，说明邮件服务配置可用。"
				+ "（发送时间：" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()) + "）";
		MailMessage message = new MailMessage();
		message.addTo(toEmail.trim());
		message.setSubject(subject);
		message.setContent(content);

		MailSendResult result = mailSender.send(config, message);
		if(result.isSuccess())
		{
			JSONObject data = new JSONObject();
			data.put("provider", result.getProvider());
			data.put("providerCode", result.getProviderCode());
			data.put("providerMsg", result.getProviderMsg());
			data.put("elapsedMs", result.getElapsedMs());
			data.put("raw", truncate(result.getRaw(), MAX_MAIL_RAW_LEN));
			rt.setData(data);

			addSystemLog(request, accessUser, "testSystemMailConfig", "testSystemMailConfig", "发送测试邮件", null,
					"成功", null, null, null, "provider:" + result.getProvider()
					+ " to:" + MailSender.maskEmail(toEmail.trim()) + " elapsedMs:" + result.getElapsedMs());
		}
		else
		{
			// 失败时也把返回码与**完整异常链**一起回传：
			// 否则只有一句 “Could not convert socket to TLS”，而真正原因（如 SSLException: Received fatal alert: internal_error）
			// 被 JavaMail 包在异常链里，管理员无从下手。
			JSONObject data = new JSONObject();
			data.put("provider", result.getProvider());
			data.put("providerCode", result.getProviderCode());
			data.put("providerMsg", result.getProviderMsg());
			data.put("elapsedMs", result.getElapsedMs());
			data.put("raw", truncate(result.getRaw(), MAX_MAIL_RAW_LEN));
			rt.setData(data);

			// SMTP 原文透传给管理员，便于自助排查（同短信策略）
			rt.setError(result.getFailureReason());
			addSystemLog(request, accessUser, "testSystemMailConfig", "testSystemMailConfig", "发送测试邮件", null,
					"失败", null, null, null, "to:" + MailSender.maskEmail(toEmail.trim())
					+ " reason:" + result.getFailureReason());
		}

		writeJson(rt, response);
	}

	/** 供应商元数据（页面用其渲染下拉与必填标记；**只列已实现**的，避免管理员选了用不了） */
	private JSONArray buildMailProviderTypes()
	{
		JSONArray types = new JSONArray();
		for(MailProviderType type : MailProviderType.values())
		{
			if(type.isImplemented() == false)
			{
				continue;
			}
			JSONObject item = new JSONObject();
			item.put("code", type.getCode());
			item.put("displayName", type.getDisplayName());
			JSONArray fields = new JSONArray();
			for(String field : type.getRequiredFields())
			{
				fields.add(field);
			}
			item.put("requiredFields", fields);
			types.add(item);
		}
		return types;
	}

	/** 各供应商的默认接入地址（页面 placeholder；不写值也能用） */
	private JSONObject buildMailProviderDefaults()
	{
		JSONObject defaults = new JSONObject();
		defaults.put(MailProviderType.ALIYUN.getCode(), MailAliyunConfig.DEFAULT_ENDPOINT);
		defaults.put(MailProviderType.TENCENT.getCode(), MailTencentConfig.DEFAULT_ENDPOINT);
		return defaults;
	}

	/** 加密方式元数据（页面下拉 + 「建议端口」提示） */
	private JSONArray buildMailEncryptionTypes()
	{
		JSONArray types = new JSONArray();
		for(MailEncryption encryption : MailEncryption.values())
		{
			JSONObject item = new JSONObject();
			item.put("code", encryption.getCode());
			item.put("displayName", encryption.getDisplayName());
			item.put("suggestedPort", encryption.getSuggestedPort());
			types.add(item);
		}
		return types;
	}

	/**
	 * 请求参数 → {@link MailConfig}：结构化表单字段优先；只带旧三参数时按「只改改了的字段」合并；
	 * 两者都没有（即请求里根本没有邮件参数）→ 返回 null 由调用方决定。
	 */
	private MailConfig buildMailConfigFromRequest(HttpServletRequest request)
	{
		Map<String, String> params = new HashMap<String, String>();
		Enumeration<?> names = request.getParameterNames();
		while(names.hasMoreElements())
		{
			String name = String.valueOf(names.nextElement());
			params.put(name, request.getParameter(name));
		}

		if(MailConfigForm.hasFormFields(params))
		{
			return MailConfigForm.bind(params);
		}

		String host = params.get("host");
		String email = params.get("email");
		String pwd = params.get("pwd");
		if(host != null || email != null || pwd != null)
		{
			Log.info("buildMailConfigFromRequest() 使用旧参数（host/email/pwd）兼容解析");
			MailConfig config = mailConfigStore.load();
			if(host != null)
			{
				config.getSmtp().setHost(host.trim());
			}
			if(email != null)
			{
				config.getSmtp().setAccount(email.trim());
				config.setFrom(email.trim());
			}
			if(pwd != null)
			{
				config.getSmtp().setPassword(pwd);
			}
			return config;
		}

		return null;
	}

	/** 校验：阻断性错误拼接成一句（最多 3 条，其余用省略号） */
	private String validateMailConfig(MailConfig config)
	{
		List<String> errors = mailConfigStore.validate(config);
		if(errors == null || errors.isEmpty())
		{
			return null;
		}

		StringBuilder sb = new StringBuilder();
		int index = 0;
		for(String error : errors)
		{
			if(index >= MAX_MAIL_ERROR_ITEMS)
			{
				sb.append("…共 ").append(errors.size()).append(" 项");
				break;
			}
			if(sb.length() > 0)
			{
				sb.append("；");
			}
			sb.append(error);
			index++;
		}
		return sb.toString();
	}

	private String nullToEmpty(String value)
	{
		return (value == null) ? "" : value;
	}

	
	private boolean checkAndAddDocSysIniDir() {
		File docSysIniDir = new File(docSysIniPath);
		if(docSysIniDir.exists() == true)
		{
			return false;
		}
		
		return docSysIniDir.mkdirs();
	}
	
	/**
	 * 获取短信服务配置。
	 *
	 * <p>【M6 改造】不再读 {@code docSysConfig.properties}（它现在只是「首次启用时的默认数据」），
	 * 而是返回 {@code system_setting} 表装配出的结构化配置 + 运营商元数据 + 提醒项，
	 * 供后台页面直接渲染（运营商下拉与必填标记都从元数据来，加新运营商无需改页面）。
	 */
	@RequestMapping("/getSystemSmsConfig.do")
	public void getSystemSmsConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemSmsConfig.do ***********************");

		Log.debug("getSystemSmsConfig()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		SmsConfig config = smsConfigStore.load();

		JSONObject data = new JSONObject();
		data.put("config", config);
		data.put("providerTypes", buildSmsProviderTypes());
		data.put("warnings", smsConfigStore.getWarnings(config));
		data.put("errors", smsConfigStore.validate(config));
		// 固定参数在页面上是「k=v 多行文本」，这里给一份服务端格式化结果，避免前后端两套格式化逻辑
		data.put("customParamsText",
				SmsConfigForm.formatParamPairs((config.getCustom() == null) ? null : config.getCustom().getParams()));

		rt.setData(data);
		writeJson(rt, response);
	}

	/**
	 * 保存短信服务配置。
	 *
	 * <p>【M6 改造】只写 {@code system_setting} 表（**不再回写 properties**，方案决策 9）；
	 * 仍兼容旧前端的 {@code server/apikey/tplid} 三参数（按首次迁移同款规则解析，方案 §4.2 #7）。
	 */
	@RequestMapping("/setSystemSmsConfig.do")
	public void setSystemSmsConfig(String authCode,String server, String apikey, String tplid, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemSmsConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		SmsConfig config = buildSmsConfigFromRequest(request);
		if(config == null)
		{
			docSysErrorLog("没有参数改动，请重新设置！", rt);
			writeJson(rt, response);			
			return;
		}

		String error = validateSmsConfig(config);
		if(error != null)
		{
			rt.setError(error);
			addSystemLog(request, accessUser, "setSystemSmsConfig", "setSystemSmsConfig", "修改短信服务配置", null,
					"失败", null, null, null, "provider:" + config.getProvider() + " reason:" + error);
			writeJson(rt, response);
			return;
		}

		if(smsConfigStore.save(config))
		{
			Log.info("setSystemSmsConfig() 保存成功 provider:" + config.getProvider() + " enabled:" + config.isEnabled());
			addSystemLog(request, accessUser, "setSystemSmsConfig", "setSystemSmsConfig", "修改短信服务配置", null,
					"成功", null, null, null, "provider:" + config.getProvider() + " enabled:" + config.isEnabled());
		}
		else
		{
			rt.setError("保存失败，请检查系统日志");
			addSystemLog(request, accessUser, "setSystemSmsConfig", "setSystemSmsConfig", "修改短信服务配置", null,
					"失败", null, null, null, "provider:" + config.getProvider());
		}

		writeJson(rt, response);
	}

	/**
	 * 发送测试短信（方案 §2.5）。
	 *
	 * <p>请求里带了短信表单字段时，用**页面上的未保存值**发送（可先试后存）；一个字段都没带
	 * 时用已保存的配置。测试使用 {@code test} 场景的模板，模板变量 {@code code} 为随机验证码，
	 * 并随响应返回，方便与收到的短信核对。
	 */
	@RequestMapping("/testSystemSmsConfig.do")
	public void testSystemSmsConfig(String phone, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** testSystemSmsConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		if(phone == null || phone.trim().isEmpty())
		{
			rt.setError("请填写接收测试短信的手机号");
			writeJson(rt, response);
			return;
		}

		SmsConfig config = buildSmsConfigFromRequest(request);
		if(config == null)
		{
			config = smsConfigStore.load();	// 未带表单字段 → 用已保存配置
		}

		String error = validateSmsConfig(config);
		if(error != null)
		{
			rt.setError(error);
			writeJson(rt, response);
			return;
		}

		String code = generateSmsTestCode();
		Map<String, String> vars = new HashMap<String, String>();
		vars.put("code", code);

		SmsSendResult result = smsSender.send(config, SmsScene.TEST, phone.trim(), vars);
		if(result.isSuccess())
		{
			JSONObject data = new JSONObject();
			data.put("provider", result.getProvider());
			data.put("providerCode", result.getProviderCode());
			data.put("providerMsg", result.getProviderMsg());
			data.put("elapsedMs", result.getElapsedMs());
			data.put("code", code);
			data.put("raw", truncate(result.getRaw(), MAX_SMS_RAW_LEN));
			rt.setData(data);

			addSystemLog(request, accessUser, "testSystemSmsConfig", "testSystemSmsConfig", "发送测试短信", null,
					"成功", null, null, null, "provider:" + result.getProvider()
					+ " phone:" + SmsSender.maskPhone(phone.trim()) + " elapsedMs:" + result.getElapsedMs());
		}
		else
		{
			// 失败时也把返回码与**运营商原始响应**一起回传：
			// 否则只剩一句 “响应不是 JSON（HTTP 400）”，而云片真正的错误（如 code 7 模板不可用）在原始响应里。
			JSONObject data = new JSONObject();
			data.put("provider", result.getProvider());
			data.put("providerCode", result.getProviderCode());
			data.put("providerMsg", result.getProviderMsg());
			data.put("elapsedMs", result.getElapsedMs());
			data.put("raw", truncate(result.getRaw(), MAX_SMS_RAW_LEN));
			rt.setData(data);

			// 运营商原文透传给管理员，便于自助排查（方案 P5）
			rt.setError(result.getFailureReason());
			addSystemLog(request, accessUser, "testSystemSmsConfig", "testSystemSmsConfig", "发送测试短信", null,
					"失败", null, null, null, "phone:" + SmsSender.maskPhone(phone.trim())
					+ " reason:" + result.getFailureReason());
		}

		writeJson(rt, response);
	}

	/** 运营商元数据（页面用其渲染下拉与必填标记；新增运营商只需加枚举项） */
	private JSONArray buildSmsProviderTypes()
	{
		JSONArray types = new JSONArray();
		for(SmsProviderType type : SmsProviderType.values())
		{
			JSONObject item = new JSONObject();
			item.put("code", type.getCode());
			item.put("displayName", type.getDisplayName());
			item.put("defaultEndpoint", type.getDefaultEndpoint());
			item.put("signNameRequired", type.isSignNameRequired());
			JSONArray fields = new JSONArray();
			for(String field : type.getRequiredFields())
			{
				fields.add(field);
			}
			item.put("requiredFields", fields);
			types.add(item);
		}
		return types;
	}

	/**
	 * 请求参数 → {@link SmsConfig}：结构化表单字段优先；只带旧三参数时按首次迁移同款规则解析；
	 * 两者都没有（即请求里根本没有短信参数）→ 返回 null 由调用方决定。
	 */
	private SmsConfig buildSmsConfigFromRequest(HttpServletRequest request)
	{
		Map<String, String> params = new HashMap<String, String>();
		Enumeration<?> names = request.getParameterNames();
		while(names.hasMoreElements())
		{
			String name = String.valueOf(names.nextElement());
			params.put(name, request.getParameter(name));
		}

		if(SmsConfigForm.hasFormFields(params))
		{
			return SmsConfigForm.bind(params);
		}

		String server = params.get("server");
		String apikey = params.get("apikey");
		String tplid = params.get("tplid");
		if(server != null || apikey != null || tplid != null)
		{
			Log.info("buildSmsConfigFromRequest() 使用旧参数（server/apikey/tplid）兼容解析");
			return smsConfigStore.assemble(SmsConfigStore.buildSeedEntries(server, apikey, tplid));
		}

		return null;
	}

	/** 校验：阻断性错误拼接成一句（最多 3 条，其余用省略号） */
	private String validateSmsConfig(SmsConfig config)
	{
		List<String> errors = smsConfigStore.validate(config);
		if(errors == null || errors.isEmpty())
		{
			return null;
		}

		StringBuilder sb = new StringBuilder();
		int index = 0;
		for(String error : errors)
		{
			if(index >= MAX_SMS_ERROR_ITEMS)
			{
				sb.append("…共 ").append(errors.size()).append(" 项");
				break;
			}
			if(sb.length() > 0)
			{
				sb.append("；");
			}
			sb.append(error);
			index++;
		}
		return sb.toString();
	}

	/** 测试短信的验证码（6 位数字，随响应返回便于核对） */
	private String generateSmsTestCode()
	{
		int code = (int)(Math.random() * 1000000);
		String text = String.valueOf(code);
		while(text.length() < 6)
		{
			text = "0" + text;
		}
		return text;
	}

	private String truncate(String value, int maxLen)
	{
		if(value == null || value.length() <= maxLen)
		{
			return value;
		}
		return value.substring(0, maxLen) + "...(" + value.length() + ")";
	}
	
	@RequestMapping("/getSystemDbConfig.do")
	public void getSystemDbConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemDbConfig.do ***********************");

		Log.debug("getSystemDbConfig()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			rt.setData("invalidAuthCode");
			writeJson(rt, response);			
			return;
		}
		
		String type = ReadProperties.read("jdbc.properties", "db.type");
		if(type == null)
		{
			type = "";
		}
		String url = ReadProperties.read("jdbc.properties", "db.url");
		if(url == null)
		{
			url = "";
		}
		String user = ReadProperties.read("jdbc.properties", "db.username");
		if(user == null)
		{
			user = "";
		}
		
		String pwd = ReadProperties.read("jdbc.properties", "db.password");
		if(pwd == null)
		{
			pwd = "";
		}
		
		JSONObject config = new JSONObject();
		config.put("type", type);
		config.put("url", url);
		config.put("user", user);
		config.put("pwd", pwd);

		rt.setData(config);
		writeJson(rt, response);
	}
	
	/********** 设置系统数据库配置 ***************/
	@RequestMapping("/setSystemDBConfig.do")
	public void setSystemDBConfig(String authCode, String type, String url, String user, String pwd, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemDBConfig.do ***********************");

		Log.debug("setSystemDBConfig() type:"  + type + " url:" + url + " user:" + user  + " pwd:" + pwd);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		if(url == null && user == null && pwd == null)
		{
			docSysErrorLog("没有参数改动，请重新设置！", rt);
			writeJson(rt, response);			
			return;
		}
		
		//checkAndAdd docSys.ini Dir
		if(checkAndAddDocSysIniDir())
		{
			docSysErrorLog("系统初始化目录创建失败！", rt);
			writeJson(rt, response);			
			return;
		}
		
		String docSystemConfigPath = docSysWebPath + "WEB-INF/classes/";
		String tmpDocSystemConfigPath = docSysIniPath;
		String configFileName = "jdbc.properties";
		if(FileUtil.copyFile(docSystemConfigPath + configFileName, tmpDocSystemConfigPath + configFileName, true) == false)
		{
			//Failed to copy 
			Log.debug("setSystemDBConfig() Failed to copy " + docSystemConfigPath + configFileName + " to " + tmpDocSystemConfigPath + configFileName);
			docSysErrorLog("创建临时配置文件失败！", rt);
			writeJson(rt, response);
			return;
		}
		
		//注意：数据库和其他配置文件不一样，为了避免setValue导致转义字符的影响，所以每次都是读取后重新写入
		boolean configChanged = false;		
		if(type != null)
		{
			configChanged = true;	
		}			
		if(url != null)
		{
			configChanged = true;	
		}
		if(user != null)
		{
			configChanged = true;
		}
		if(pwd != null)
		{
			configChanged = true;
		}
		if(configChanged == false)
		{
			Log.debug("setSystemDBConfig() 数据库配置未改动");
			docSysErrorLog("配置未改动！", rt);
			writeJson(rt, response);
			return;
		}
		
		//set Values to configFile
		if(type == null)
		{
			type = ReadProperties.getValue(tmpDocSystemConfigPath + configFileName, "db.type");
		}
		String jdbcDriver = getJdbcDriverName(type);		
		if(url == null)
		{			
			url = ReadProperties.getValue(tmpDocSystemConfigPath + configFileName, "db.url");
		}
		if(user == null)
		{
			user = ReadProperties.getValue(tmpDocSystemConfigPath + configFileName, "db.username");			
		}
		if(pwd == null)
		{
			pwd = ReadProperties.getValue(tmpDocSystemConfigPath + configFileName, "db.password");
		}
		String jdbcConfig = "";
		jdbcConfig += "db.type=" + type + "\n";
		jdbcConfig += "db.url=" + url + "\n";
		jdbcConfig += "db.username=" + user + "\n";
		jdbcConfig += "db.password=" + pwd + "\n";
		jdbcConfig += "db.driver=" + jdbcDriver;
		if(FileUtil.saveDocContentToFile(jdbcConfig, tmpDocSystemConfigPath, configFileName, "UTF-8") == false)
		{
			Log.debug("setSystemDBConfig() Failed to modify " + tmpDocSystemConfigPath + configFileName);
			docSysErrorLog("配置文件修改失败！", rt);
			writeJson(rt, response);
			return;			
		}
		
		if(FileUtil.copyFile(tmpDocSystemConfigPath + configFileName, docSystemConfigPath + configFileName, true) == false)
		{
			Log.debug("setSystemDBConfig() Failed to copy " + tmpDocSystemConfigPath + configFileName + " to " + docSystemConfigPath + configFileName);
			docSysErrorLog("配置文件拷贝失败！", rt);
			writeJson(rt, response);
			return;
		}
		
		docSysIniState = 1; //needRestart
		addDocSysInitAuthCode(systemUser);
				
		writeJson(rt, response);
		
		//创建系统重启任务
		createMonitorTrigger("restart");
	}
	
	@RequestMapping("/clusterServerLoopbackTest.do")
	public void clusterServerLoopbackTest(String authCode, String msg, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** clusterServerLoopbackTest.do ***********************");

		Log.debug("clusterServerLoopbackTest() msg:[" + msg + "] authCode:[" + authCode + "]");
		
		ReturnAjax rt = new ReturnAjax();
		AuthCode auth = checkAuthCode(authCode, "clusterServerLoopbackTest", rt);
		if(auth == null)
		{
			Log.debug("clusterServerLoopbackTest checkAuthCode return false");
			rt.setError("无效授权码或授权码已过期！");
			writeJson(rt, response);			
			return;
		}
		
		clusterServerLoopbackMsg = msg;
		
		writeJson(rt, response);
	}
	
	@RequestMapping("/clusterServerJoinApply.do")
	public void clusterServerJoinApply(String authCode, String serverUrl, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** clusterServerJoinApply.do ***********************");

		Log.debug("clusterServerJoinApply() serverUrl:[" + serverUrl + "] gived authCode:[" + authCode + "]");
		
		ReturnAjax rt = new ReturnAjax();
		
		//TODO: send msg to serverUrl with gived authCode
		String msg = "clusterServerTest-" + new Date().getTime() + " from [" + clusterServerUrl + "]";
		if(clusterServerReachTest(serverUrl, authCode, msg) == false)
		{
			docSysErrorLog("clusterServerReachTest Failed", rt);
		}
		
		writeJson(rt, response);
	}
	
	protected boolean clusterServerReachTest(String serverUrl, String authCode, String msg) {
		Log.info("clusterServerReachTest() msg [" + msg + "] authCode:[" + authCode + "]");
		
		boolean result = false;
        try {
    		String requestUrl = serverUrl + "/DocSystem/Manage/clusterServerTest.do";
    		Log.debug("clusterServerLoopbackTest() requestUrl:" + requestUrl);
    		HashMap<String, String> reqParams = new HashMap<String, String>();
    		reqParams.put("msg", msg);
    		reqParams.put("authCode", authCode);
    		JSONObject ret = postFileStreamAndJsonObj(requestUrl, null, null, reqParams, true);
    		if(ret != null)
    		{
    			String status = ret.getString("status");
        		if(status != null && status.equals("ok"))
        		{
        			result = true;
        		}
    		}
        } catch (Exception e) {
            errorLog(e);
        }        
        return result;		
	}

	@RequestMapping("/clusterServerTest.do")
	public void clusterServerTest(String authCode, String msg, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** clusterServerTest.do ***********************");

		Log.debug("clusterServerTest() msg:[" + msg + "] authCode:[" + authCode + "]");
		
		ReturnAjax rt = new ReturnAjax();
		AuthCode auth = checkAuthCode(authCode, "clusterServerTest", rt);
		if(auth == null)
		{
			Log.debug("clusterServerTest checkAuthCode return false");
			//rt.setError("无效授权码或授权码已过期！");
			writeJson(rt, response);			
			return;
		}
		
		//send msg back
		rt.setData(msg);
		
		writeJson(rt, response);
	}
	
	@RequestMapping("/testDatabase.do")
	public void testDatabase(String type, String url, String user, String pwd, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** testDatabase.do ***********************");

		Log.debug("testDatabase() type:" + type + " url:" + url + " user:" + user + " pwd:" + pwd);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		if(testDB(type, url, user, pwd) == false)	//数据库不存在
		{
			Log.debug("testDatabase() 连接数据库:" + url + " 失败");
			docSysErrorLog("连接数据库失败", rt);
		}
		writeJson(rt, response);
	}
	
	//强制复位数据库
	@RequestMapping("/deleteDatabase.do")
	public void deleteDatabase(String type, String url, String user, String pwd, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception
	{
		Log.infoHead("****************** deleteDatabase.do ***********************");

		Log.debug("deleteDatabase()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		if(testDB(type, url, user, pwd) == false)	//数据库不存在
		{
			Log.debug("deleteDatabase() 连接数据库:" + url + " 失败");
			docSysErrorLog("连接数据库失败", rt);
			writeJson(rt, response);
			return;
		}
		
		//backUpDB
		Date date = new Date();
		String backUpTime = DateFormat.dateTimeFormat2(date);
		String backUpPath = docSysIniPath + "backup/" + backUpTime + "/";
		if(backupDatabase(backUpPath, type, url, user, pwd, true) == false)
		{
			Log.debug("deleteDatabase() 数据库备份失败!");
			docSysErrorLog("备份数据库失败", rt);
			writeJson(rt, response);
			return;
		}		
		
		String dbName = getDBNameFromUrl(type, url);
		String tmpDbName = dbName.toLowerCase();
		Log.debug("deleteDatabase() dbName:" + dbName + " tmpDbName:" + tmpDbName);
		if(!tmpDbName.contains("docsystem")) //只能删除docsystem相关的数据库
		{
			Log.debug("deleteDatabase() 非法删除操作");
			docSysErrorLog("非法删除操作：" + dbName, rt);
			writeJson(rt, response);			
			return;			
		}
		
		if(deleteDB(type, dbName, url, user, pwd) == false)
		{
			Log.debug("deleteDatabase() 删除数据库失败");
			docSysErrorLog("数据库初始化失败", rt);
			writeJson(rt, response);			
			return;
		}
		writeJson(rt, response);
	}
	
	//强制复位数据库
	@RequestMapping("/resetDatabase.do")
	public void resetDatabase(String type, String url, String user, String pwd, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception
	{
		Log.infoHead("****************** resetDatabase.do ***********************");

		Log.debug("resetDatabase() type:" + type + " url:" + url + " user:" + user + " pwd:" + pwd);

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);		
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		if(testDB(type, url, user, pwd) == false)	//数据库不存在
		{
			Log.debug("resetDatabase() 连接数据库:" + url + " 失败");
			String dbName = getDBNameFromUrl(type, url);

			deleteDB(type, dbName, url, user, pwd);
			createDB(type, dbName, url, user, pwd);
			if(initDB(type, url, user, pwd) == false)
			{
				Log.debug("resetDatabase() 新建数据库失败");
				docSysErrorLog("新建数据库失败", rt);
				writeJson(rt, response);
				return;
			}
			writeJson(rt, response);
			return;
		}
		
		//backUpDB
		Date date = new Date();
		String backUpTime = DateFormat.dateTimeFormat2(date);
		String backUpPath = docSysIniPath + "backup/" + backUpTime + "/";
		if(backupDatabase(backUpPath, type, url, user, pwd, true) == false)
		{
			Log.debug("resetDatabase() 数据库备份失败!");
			docSysErrorLog("备份数据库失败", rt);
			writeJson(rt, response);
			return;
		}
		
		//重置数据库表不删除数据库（因为删除了需要重新创建数据库，需要利用其他数据库，避免不必要的麻烦）
		//String dbName = getDBNameFromUrl(type, url);
		//deleteDB(type, dbName, url, user, pwd);
		//createDB(type, dbName, url, user, pwd);
		deleteDBTabsEx(type, url, user, pwd);
		if(initDB(type, url, user, pwd) == false)
		{
			Log.debug("resetDatabase() reset database failed: initDB error");
			docSysErrorLog("数据库初始化失败", rt);
			writeJson(rt, response);
			return;
		}
		//DocSysAgent: deleteDBTabsEx 也删除了 Agent 表，initDB 只重建 DocSystem 表，
		//这里按当前 schema 重建 Agent 表，使重置后无需重启即可继续使用 Agent。
		triggerAgentTableRebuild();
		writeJson(rt, response);
	}
	
	@RequestMapping("/exportDBData.do")
	public void exportDBData(String type, String url, String user, String pwd, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception
	{
		Log.infoHead("****************** exportDBData.do ***********************");

		Log.debug("exportDBData()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		if(testDB(type, url, user, pwd) == false)	//数据库不存在
		{
			Log.debug("exportDBData() 连接数据库:" + url + " 失败");
			docSysErrorLog("连接数据库失败", rt);
			writeJson(rt, response);
			return;
		}
		
		//backUpDB
		Date date = new Date();
		String backUpTime = DateFormat.dateTimeFormat2(date);
		String backUpPath = docSysIniPath + "backup/" + backUpTime + "/";
		if(backupDatabase(backUpPath, type, url, user, pwd, true) == false)
		{
			Log.debug("exportDBData() 数据库备份失败!");
			docSysErrorLog("备份数据库失败", rt);
			writeJson(rt, response);
			return;
		}
		
		String targetPath = docSysIniPath + "backup/";
		String targetName = "docsystem_"+backUpTime+".zip";
		if(doCompressDir(docSysIniPath + "backup/", backUpTime, docSysIniPath + "backup/", targetName, rt) == false)
		{
			docSysErrorLog("压缩本地目录失败！", rt);
			writeJson(rt, response);
			return;
		}
		
		Doc downloadDoc = buildDownloadDocInfo(0, "","", targetPath, targetName, 0);
		String downloadLink = "/DocSystem/Doc/downloadDoc.do?vid=" + downloadDoc.getVid() + "&path="+ downloadDoc.getPath() + "&name="+ downloadDoc.getName() + "&targetPath=" + downloadDoc.targetPath + "&targetName="+downloadDoc.targetName;	
		rt.setData(downloadLink);
		writeJson(rt, response);
	}
	
	@RequestMapping("/importDBData.do")
	public void importDBData(MultipartFile uploadFile, String type, String url, String user, String pwd, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception
	{
		Log.infoHead("****************** importDBData.do ***********************");

		Log.debug("importDBData()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		//FileUtil.saveFile to tmpPath
		if(uploadFile == null)
		{
			Log.debug("importDBData() uploadFile is null");
			docSysErrorLog("上传文件为空", rt);
			writeJson(rt, response);
			return;
		}
		String fileName = uploadFile.getOriginalFilename();
		String suffix = FileUtil.getFileSuffix(fileName);
		String webTmpPathForImportDBData = getWebTmpPath() + "importDBData/";
		FileUtil.saveFile(uploadFile, webTmpPathForImportDBData, fileName);
		
		if(testDB(type, url, user, pwd) == false)	//数据库不存在
		{
			Log.debug("importDBData() 连接数据库:" + url + " 失败");
			docSysErrorLog("连接数据库失败", rt);
			writeJson(rt, response);
			return;
		}

		if(importDatabase(null, suffix, webTmpPathForImportDBData, fileName, type, url, user, pwd) == false)
		{
			Log.debug("importDBData() 数据库导入失败");
			docSysErrorLog("数据库导入失败", rt);
			writeJson(rt, response);
			return;			
		}
		writeJson(rt, response);
		
		//重新初始化仓库扩展配置（此时可能引入新的仓库）
		systemDisabled = 1;
		initReposExtentionConfigEx();
		systemDisabled = 0;
	}

	@RequestMapping("/getSystemInfo.do")
	public void getSystemInfo(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemInfo.do ***********************");

		Log.debug("getSystemInfo()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		String version = FileUtil.readDocContentFromFile(docSysWebPath, "version");
		if(version == null)
		{
			version = "";
		}
		
		String tomcatPath = getTomcatPath();
		String officeEditorApi = Path.getOfficeEditorApi();
		String ldapConfig = getLdapConfig();
		String allowedNetworkConfig = getAllowedNetworkConfig();
		String llmConfig = getLLMConfig();		
		Integer maxThreadCount = getMaxThreadCount();
		Integer redisEn = getRedisEn();
		String redisUrl = getRedisUrl();
		String clusterServerUrl = getClusterServerUrl();
		String clusterInfo = getClusterInfo();

		JSONObject config = getSystemInfo();
		config.put("docSysType", docSysType);
		config.put("isSalesServer", isSalesServer);
		
		config.put("version", version);
		config.put("tomcatPath", tomcatPath);
		config.put("ldapConfig", ldapConfig);
		config.put("allowedNetworkConfig", allowedNetworkConfig);
		//llmConfig 老格式串含明文 apikey，回传前端前先掩码
		config.put("llmConfig", LLMUtil.maskLLMConfigApiKeys(llmConfig));
		config.put("logLevel", Log.logLevel);
		config.put("logFile", Log.logFileConfig);
		config.put("maxThreadCount", maxThreadCount);	
		config.put("systemDisabled", systemDisabled);
		config.put("officeDisabled", officeDisabled);
		config.put("isOnlyOfficeUsed", isOnlyOfficeUsed ? 1 : 0);
		config.put("officeAutoGenerateFonts", Path.getOfficeAutoGenerateFonts() ? 1 : 0);
		config.put("officeUseSystemFonts", Path.getOfficeUseSystemFonts() ? 1 : 0);
		config.put("redisEn", redisEn);
		config.put("redisUrl", redisUrl);
		config.put("clusterServerUrl", clusterServerUrl);
		config.put("clusterInfo", clusterInfo);
		
		if(docSysType < 1)
		{
			String openOfficePath = getOpenOfficePath();
			config.put("openOfficePath", openOfficePath);
		}
		config.put("officeEditorApi", officeEditorApi);
		rt.setData(config);
		writeJson(rt, response);
	}

	@RequestMapping("/getSystemLicenses.do")
	public void getSystemLicenses(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemLicenses.do ***********************");
		
		Log.debug("getSystemLicenses()");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		JSONObject systemLicense = new JSONObject();
		systemLicense.put("type", systemLicenseInfo.type);
		systemLicense.put("usersCount", systemLicenseInfo.usersCount);
		systemLicense.put("expireTime", systemLicenseInfo.expireTime);
		systemLicense.put("hasLicense", systemLicenseInfo.hasLicense);
		systemLicense.put("customer", systemLicenseInfo.customer);
		systemLicense.put("createTime", systemLicenseInfo.createTime);
		systemLicense.put("allowedAction", systemLicenseInfo.allowedAction);
		if(systemLicenseInfo.serverSN != null)
		{
			systemLicense.put("serverSN", systemLicenseInfo.serverSN);
		}
		
		JSONObject officeLicense = new JSONObject();
		officeLicense.put("mode", officeLicenseInfo.mode);
		officeLicense.put("usersCount", officeLicenseInfo.usersCount);
		officeLicense.put("connections", officeLicenseInfo.connections);
		officeLicense.put("hasLicense", officeLicenseInfo.hasLicense);
		
		
		JSONObject licenses = new JSONObject();
		licenses.put("docSysType", docSysType);
		licenses.put("systemLicense", systemLicense);
		licenses.put("officeLicense", officeLicense);
		rt.setData(licenses);
		writeJson(rt, response);
	}
	
	/********** 清除系统所有锁定 ***************/
	@RequestMapping("/cleanSystemLocks.do")
	public void cleanSystemLocks(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** cleanSystemLocks.do ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}

		//clean all RemoteStorageLocks
		Log.info("cleanSystemLocks() cleanAllRemoteStorageLocks Start");
		cleanAllRemoteStorageLocks();
		Log.info("cleanSystemLocks() cleanAllRemoteStorageLocks End");
		
		
		//clean all reposLocks
		Log.info("cleanSystemLocks() cleanAllReposLocks Start");
		cleanAllReposLocks();
		Log.info("cleanSystemLocks() cleanAllReposLocks End");

		//TODO: docLock logic is too complicated, so need superadmin to unlock it on repos page		
					
		writeJson(rt, response);
	}
	
	private void cleanAllRemoteStorageLocks() {
		if(redisEn)
		{
			RMap<Object, Object>  redisRemoteStorageLocksMap = redisClient.getMap("remoteStorageLocksMap");
			redisRemoteStorageLocksMap.clear();
		}
		else
		{
			remoteStorageLocksMap.clear();
		}
	}
	
	private void cleanAllReposLocks() {
		if(redisEn)
		{
			RMap<Object, Object>  redisReposLocksMap = redisClient.getMap("reposLocksMap");
			redisReposLocksMap.clear();
		}
		else
		{
			reposLocksMap.clear();
			
			//TODO: 遍历docLocksMap的lockMap，并清空
			Iterator<Entry<Integer, ConcurrentHashMap<String, DocLock>>> iterator = docLocksMap.entrySet().iterator();
	        while (iterator.hasNext()) 
	        {
	        	Entry<Integer, ConcurrentHashMap<String, DocLock>> entry = iterator.next();
	            if(entry != null)
	        	{
	            	ConcurrentHashMap<String, DocLock> lockMap = entry.getValue();
	            	lockMap.clear();
	        	}
	        }
		}
	}

	/********** 禁用系统 ***************/
	@RequestMapping("/disableSystem.do")
	public void disableSystem(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** disableSystem.do ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		systemDisabled = 1;
					
		writeJson(rt, response);
	}
	
	/********** 启用系统 ***************/
	@RequestMapping("/enableSystem.do")
	public void enableSystem(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** enableSystem.do ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		systemDisabled = 0;
					
		writeJson(rt, response);
	}
	
	/********** 禁用Office ***************/
	@RequestMapping("/disableOffice.do")
	public void disableOffice(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** disableOffice.do ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		officeDisabled = 1;
					
		writeJson(rt, response);
	}
	
	/********** 启用Office ***************/
	@RequestMapping("/enableOffice.do")
	public void enableOffice(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** enableOffice.do ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		officeDisabled = 0;
					
		writeJson(rt, response);
	}
	
	/********** 禁用仓库 ***************/
	@RequestMapping("/disableRepos.do")
	public void disableSystem(Integer reposId, String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** disableRepos.do reposId:" + reposId +  " ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		setReposIsBusy(reposId, true);
					
		writeJson(rt, response);
	}
	
	/********** 启用系统 ***************/
	@RequestMapping("/enableRepos.do")
	public void enableRepos(Integer reposId, String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** enableRepos.do reposId:" + reposId +" ***********************");
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		setReposIsBusy(reposId, false);
					
		writeJson(rt, response);
	}
	
	/**************** getServerDirList ******************/
	//服务器本机目录列表 —— 供「系统设置」页 5 个存储位置的「目录树选择」使用
	//只读：只返回目录名与路径，不返回文件、不读文件内容、不做递归
	//根节点随操作系统不同：Windows = 各盘符（File.listRoots()）；Linux/macOS = 只有 "/"（没有盘符概念）
	@RequestMapping("/getServerDirList.do")
	public void getServerDirList(String authCode, String path, String showHidden, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("****************** getServerDirList.do ***********************");
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}

		int maxDirs = 500;	//单层最多返回的目录数，防止超大目录把页面卡死
		boolean isShowHidden = "1".equals(showHidden);
		boolean isWin = OS.isWinOS(OSType);

		JSONObject data = new JSONObject();
		JSONArray dirs = new JSONArray();

		String reqPath = (path == null) ? null : path.trim();
		if(reqPath == null || reqPath.isEmpty())
		{
			//未指定路径：只返回根列表（前端用 roots 渲染第一层）
			JSONArray roots = new JSONArray();
			if(isWin)
			{
				File[] rootFiles = File.listRoots();
				if(rootFiles != null)
				{
					for(File rootFile : rootFiles)
					{
						//盘符形如 "C:/"
						roots.add(Path.localDirPathFormat(rootFile.getPath(), OSType));
					}
				}
			}
			else
			{
				roots.add("/");
			}

			data.put("path", "");
			data.put("parentPath", "");
			data.put("roots", roots);
			data.put("dirs", dirs);
			data.put("total", 0);
			data.put("truncated", false);
			rt.setData(data);
			writeJson(rt, response);
			return;
		}

		String dirPath = Path.localDirPathFormat(reqPath, OSType);
		data.put("path", dirPath);

		//目录不存在 / 不是目录 / 无权限：按空列表返回（不报错），前端给出提示
		File dir = new File(dirPath);
		File[] subFiles = null;
		if(dir.exists() && dir.isDirectory())
		{
			subFiles = dir.listFiles();
		}
		else
		{
			Log.debug("getServerDirList() 目录不存在或不是目录 dirPath:" + dirPath);
		}

		//父目录：根目录（C:/、/）时为 null ⇒ 统一置空串，前端据此禁用「向上」
		String parentPath = Path.getParentPath(dirPath, 1, OSType);
		if(parentPath == null || parentPath.equals(dirPath))
		{
			parentPath = "";
		}
		data.put("parentPath", parentPath);

		ArrayList<String> dirNameList = new ArrayList<String>();
		if(subFiles != null)
		{
			for(File subFile : subFiles)
			{
				if(subFile.isDirectory() == false)
				{
					continue;	//只列目录
				}
				String subName = subFile.getName();
				if(!isShowHidden && (subName.startsWith(".") || subFile.isHidden()))
				{
					continue;	//默认隐藏 "." 开头（*nix）与带系统隐藏属性的目录
				}
				dirNameList.add(subName);
			}
		}

		//服务端排一次序（与大小写无关，保证响应稳定）；前端展示时会再用 localeCompare 按中文重排
		Collections.sort(dirNameList, new Comparator<String>(){
			public int compare(String nameA, String nameB)
			{
				return nameA.compareToIgnoreCase(nameB);
			}
		});

		boolean truncated = false;
		for(int i=0; i<dirNameList.size(); i++)
		{
			if(i >= maxDirs)
			{
				truncated = true;
				break;
			}
			String subName = dirNameList.get(i);
			JSONObject dirObj = new JSONObject();
			dirObj.put("name", subName);
			dirObj.put("path", dirPath + subName + "/");
			dirs.add(dirObj);
		}
		data.put("dirs", dirs);
		data.put("total", dirNameList.size());
		data.put("truncated", truncated);
		rt.setData(data);
		writeJson(rt, response);
	}

	/********** 设置系统数据库配置 ***************/
	@RequestMapping("/setSystemInfo.do")
	public void setSystemInfo(String authCode, 
			String openOfficePath, 
			String officeEditorApi,
			String defaultReposStorePath,
			String systemLogStorePath,
			String indexDBStorePath,
			String agentSkillStorePath,
			String salesDataStorePath,
			String ldapConfig,
			String allowedNetworkConfig,
			String llmConfig,
			Integer logLevel,
			String logFile,
			Integer maxThreadCount,
			Integer redisEn,
			String redisUrl,
			String clusterServerUrl,
			Integer isOnlyOfficeUsed,
			Integer officeAutoGenerateFonts,
			Integer officeUseSystemFonts,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemInfo.do ***********************");

		Log.debug("setSystemInfo() openOfficePath:" + openOfficePath + " officeEditorApi:" + officeEditorApi 
				+ " defaultReposStorePath:" + defaultReposStorePath 
				+ " systemLogStorePath:" + systemLogStorePath 
				+ " indexDBStorePath:" + indexDBStorePath 
				+ " salesDataStorePath:" + salesDataStorePath 
				+ " maxThreadCount:" + maxThreadCount 
				+ " ldapConfig:" + ldapConfig
				+ " allowedNetworkConfig:" + allowedNetworkConfig
				+ " llmConfig:" + llmConfig
				+ " logLevel:" + logLevel + " logFile:" + logFile
				+ " redisEn:" + redisEn + " redisUrl:" + redisUrl + " clusterServerUrl:" + clusterServerUrl
				+ " isOnlyOfficeUsed:" + isOnlyOfficeUsed
				+ " officeAutoGenerateFonts:" + officeAutoGenerateFonts
				+ " officeUseSystemFonts:" + officeUseSystemFonts);
		
		ReturnAjax rt = new ReturnAjax(new Date().getTime());
		
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		if(openOfficePath == null &&
			officeEditorApi == null &&
			defaultReposStorePath == null &&
			systemLogStorePath == null &&
			indexDBStorePath == null &&
			salesDataStorePath == null &&
			ldapConfig == null &&
			allowedNetworkConfig == null &&
			llmConfig == null &&
			logLevel == null &&
			logFile == null &&
			maxThreadCount == null &&
			redisEn == null &&
			redisUrl == null &&
			clusterServerUrl == null &&
			isOnlyOfficeUsed == null &&
			officeAutoGenerateFonts == null &&
			officeUseSystemFonts == null)	
		{
			docSysErrorLog("没有参数改动，请重新设置！", rt);
			writeJson(rt, response);			
			return;
		}
		
		//checkAndAdd docSys.ini Dir
		if(checkAndAddDocSysIniDir())
		{
			docSysErrorLog("系统初始化目录创建失败！", rt);
			writeJson(rt, response);			
			return;
		}
		
		String docSystemConfigPath = docSysWebPath + "WEB-INF/classes/";
		String tmpDocSystemConfigPath = docSysIniPath;
		String configFileName = "docSysConfig.properties";
		if(FileUtil.copyFile(docSystemConfigPath + configFileName, tmpDocSystemConfigPath + configFileName, true) == false)
		{
			//Failed to copy 
			Log.debug("setSystemDBConfig() Failed to copy " + docSystemConfigPath + configFileName + " to " + tmpDocSystemConfigPath + configFileName);
			docSysErrorLog("创建临时配置文件失败！", rt);
			writeJson(rt, response);
			return;
		}
		
		if(openOfficePath != null)
		{
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "openOfficePath", openOfficePath);
		}
		
		if(officeEditorApi != null)
		{
			officeEditorApi.replace("\\", "/");
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "officeEditorApi", officeEditorApi);
			setOfficeEditor(officeEditorApi);
			if(officeEditorApi.isEmpty())
			{	
				officeType = 0;
			}
			else
			{
				officeType = 1;				
			}
		}
		
		if(defaultReposStorePath != null)
		{
			defaultReposStorePath = Path.localDirPathFormat(defaultReposStorePath, OSType);
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "defaultReposStorePath", defaultReposStorePath);
		}
		
		if(systemLogStorePath != null)
		{
			systemLogStorePath = Path.localDirPathFormat(systemLogStorePath, OSType);
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "SystemLogStorePath", systemLogStorePath);
		}
		
		if(indexDBStorePath != null)
		{
			indexDBStorePath = Path.localDirPathFormat(indexDBStorePath, OSType);
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "DBStorePath", indexDBStorePath);
		}

		if(agentSkillStorePath != null)
		{
			//留空表示清除配置，回退默认(仓库默认存储位置/skills/)；非空则规范化后写入
			if(!agentSkillStorePath.isEmpty())
			{
				agentSkillStorePath = Path.localDirPathFormat(agentSkillStorePath, OSType);
			}
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "AgentSkillStorePath", agentSkillStorePath);
		}

		if(salesDataStorePath != null)
		{
			salesDataStorePath = Path.localDirPathFormat(salesDataStorePath, OSType);
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "SalesDataStorePath", salesDataStorePath);
		}
		
		if(ldapConfig != null)
		{
			if(!ldapConfig.isEmpty())
			{
				if(docSysType == constants.DocSys_Professional_Edition)
				{
					docSysErrorLog("专业版不支持LDAP登录认证，请购买企业版！", rt);
				}
				else if(docSysType == constants.DocSys_Personal_Edition)
				{
					docSysErrorLog("个人版不支持LDAP登录认证，请购买企业版！", rt);
				}
			}
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "ldapConfig", ldapConfig);
		}
		if(allowedNetworkConfig != null)
		{
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "allowedNetworkConfig", allowedNetworkConfig);
		}
		if(llmConfig != null)
		{
			if(!llmConfig.isEmpty())
			{
				if(docSysType == constants.DocSys_Professional_Edition)
				{
					docSysErrorLog("专业版不支持AI接入，请购买企业版！", rt);
				}
				else if(docSysType == constants.DocSys_Personal_Edition)
				{
					docSysErrorLog("个人版不支持AI接入，请购买企业版！", rt);
				}
			}
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "llmConfig", llmConfig);
		}
		
		if(maxThreadCount != null)
		{			
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "maxThreadCount", maxThreadCount+"");
		}
		
		if(logLevel != null)
		{
			Log.logLevel = logLevel;
			setLogLevelToFile(logLevel);
		}
		
		if(logFile == null)
		{
			Log.logFileConfig = null;
			setLogFileToFile(null);
		}
		else
		{
			logFile = logFile.trim();
			if(logFile.isEmpty())
			{
				logFile = null;
			}
			Log.logFileConfig = logFile;
			setLogFileToFile(logFile);
			initLogFile(logFile);
		}
		
		if(redisEn != null)
		{
			if(redisEn != 0 && channel.isAllowedAction("clusterDeploy", rt) == false)
			{
				Log.info("当前授权证书不支持集群部署，请购买相应的授权证书!");
			}
			else
			{
				ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "redisEn", redisEn+"");
			}
		}
		
		if(redisUrl != null)
		{
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "redisUrl", redisUrl);
		}
		
		if(clusterServerUrl != null)
		{
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "serverUrl", clusterServerUrl);
		}
		
		if(isOnlyOfficeUsed != null)
		{
			BaseFunction.isOnlyOfficeUsed = (isOnlyOfficeUsed == 1);
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "isOnlyOfficeUsed", isOnlyOfficeUsed+"");
		}
		
		if(officeAutoGenerateFonts != null)
		{
			//字体库缺失时是否允许前端自动生成（默认开启）；见 devDocs/Office字体库自动生成方案.md
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "OfficeAutoGenerateFonts", (officeAutoGenerateFonts == 1? "true" : "false"));
		}
		
		if(officeUseSystemFonts != null)
		{
			//字体库是否并入本机系统字体（默认关闭：全集=core-fonts，已预置全部Windows标准字体）；见 devDocs/Office字体库预生成方案.md
			ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, "OfficeUseSystemFonts", (officeUseSystemFonts == 1? "true" : "false"));
		}
				
		if(FileUtil.copyFile(tmpDocSystemConfigPath + configFileName, docSystemConfigPath + configFileName, true) == false)
		{
			docSysDebugLog("setSystemDBConfig() Failed to copy " + tmpDocSystemConfigPath + configFileName + " to " + docSystemConfigPath + configFileName, rt);
			docSysErrorLog("写入配置文件失败！", rt);
			writeJson(rt, response);
			addSystemLog(request, accessUser, "setSystemInfo", "setSystemInfo", "系统设置", null, "失败",  null, null, null, buildSystemLogDetailContent(rt));
			return;
		}
				
		writeJson(rt, response);
		addSystemLog(request, accessUser, "setSystemInfo", "setSystemInfo", "系统设置", null, "成功",  null, null, null, buildSystemLogDetailContent(rt));
		
		if(ldapConfig != null)
		{
			applySystemLdapConfig(ldapConfig);			
		}
		
		if(allowedNetworkConfig != null)
		{
			applySystemAllowedNetworkConfig(allowedNetworkConfig);						
		}
		
		if(llmConfig != null)
		{
			applySystemLLMConfig(llmConfig);			
		}
		
		if(indexDBStorePath != null)
		{
			initDocSysDataPath();
		}
		
		//initRedis() 返回true表示集群相关的参数有改动，则调用restartClusterServer
		if(initRedis())
		{
			restartClusterServer();
		}
		
	}
	
	@RequestMapping("/resetCluster.do")
	public void resetCluster(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** resetCluster.do ***********************");

		Log.debug("resetCluster() redisUrl:" + redisUrl + " clusterServerUrl:" + clusterServerUrl);
		ReturnAjax rt = new ReturnAjax();

		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		if(clusterServerUrl == null || clusterServerUrl.isEmpty())
		{
			docSysErrorLog("集群服务器地址未设置", rt);
			writeJson(rt, response);
			return;	
		}
		
		if(redisEn == false)
		{
			docSysErrorLog("集群未开启,请检查集群参数", rt);
			writeJson(rt, response);
			return;			
		}
		
		//ClusterServer自检(确认clusterServerUrl就是当前服务器)
		if(clusterServerLoopbackTest(clusterServerUrl) == false)
		{
			docSysErrorLog("集群服务器自检失败", rt);
			writeJson(rt, response);
			return;
		}
		
		//强制将自己设置为过期状态，触发重新加入集群
		RMap<String, Long> clusterServersMap = redisClient.getMap("clusterServersMap");
		clusterServersMap.put(clusterServerUrl, 0L);
		//TODO: restart接口可能触发两个集群心跳线程，如何保证其唯一性
		restartClusterServer();
				
		writeJson(rt, response);
	}

	@RequestMapping("/testCluster.do")
	public void testCluster(String redisUrl, String clusterServerUrl, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** testCluster.do ***********************");

		Log.debug("testCluster() redisUrl:" + redisUrl + " clusterServerUrl:" + clusterServerUrl);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		String testResult = "1. 配置检查<br/>";
		boolean testSuccess = true;
		if(redisUrl == null || redisUrl.isEmpty())
		{
			testResult += "Redis服务器地址为空<br/>";
			testSuccess = false;
			rt.setError(testResult);
			writeJson(rt, response);		
			return;
		}
		if(clusterServerUrl == null || clusterServerUrl.isEmpty())
		{
			testResult += "集群服务器地址为空<br/>";
			testSuccess = false;
			rt.setError(testResult);
			writeJson(rt, response);		
			return;
		}	
		testResult += "配置正常<br/><br/>";
		
		testResult += "2. Redis服务器测试<br/>";
		testResult += "2.1 连接服务器测试<br/>";

		//注册RedissonClient对象
		//TODO: redisUrl里可以支持传递高级参数(例如密码)，因此需要先解析再连接
		JSONObject redisConfig = parseRedisConfig(redisUrl);
		Config config = new Config();
		//config.useSingleServer().setAddress(redisUrl);
		SingleServerConfig singleServerConfig = config.useSingleServer();
		singleServerConfig.setAddress(redisConfig.getString("url"));
		String password = redisConfig.getString("password");
		if(password != null && password.isEmpty() == false)
		{
			singleServerConfig.setPassword(redisConfig.getString("password"));		
		}
		
		RedissonClient redissonClient = Redisson.create(config);
        testResult += "连接成功<br/><br/>";
		
        testResult += "2.2 Lock测试<br/>";
		//Get Lock
		Log.debug("testCluster() " + Thread.currentThread().getId() + " getLock(my-lock)");
		RLock lock = redissonClient.getLock("my-lock");
		Log.debug("testCluster() " + Thread.currentThread().getId() + " try to lock(my-lock)");
        lock.lock();
        testResult += "加锁成功<br/><br/>";
        
		testResult += "2.3 Map测试<br/>";
		boolean isSuccess = true;
        try {
            Log.debug("testCluster() " + Thread.currentThread().getId() + " 执行业务.... ");
            RMap<Object, Object> map = redissonClient.getMap("myFirstMap");
            JSONObject inputData = new JSONObject();
            inputData.put("key1", "Hello! I am " + Thread.currentThread().getId() + "");
            inputData.put("key2", "Hello! I am " + Thread.currentThread().getId() + "");
            map.put("product", inputData);
            
            JSONObject var = (JSONObject) map.get("product");
            Log.debug("testCluster() " + Thread.currentThread().getId() + " key1.value=" + var.getString("key1") + " key2.value=" + var.getString("key2"));            
        } catch (Exception e) {
        	isSuccess = false;
        	Log.info(e);
        } finally {
            //手动解锁
            Log.debug("testCluster() " + Thread.currentThread().getId() + " 解锁...");
            lock.unlock();
        }
        if(isSuccess)
        {
        	testResult += "Map测试成功<br/><br/>";
        }
        else
        {
        	testResult += "Map测试失败<br/><br/>";
			testSuccess = false;
        }
        
        testResult += "3. 集群服务器测试<br/>";
        if(clusterServerLoopbackTest(clusterServerUrl) == false)
        {
        	testResult += "3.1 回环测试失败<br/><br/>";
			testSuccess = false;
        }
        else
        {
        	testResult += "3.1 回环测试成功<br/><br/>";        	        	
        }
        
		//保证服务器之间能够互相访问，向已集群的服务器发送joinApply
		if(clusterServerCrossCheck(clusterServerUrl) == false)
        {
        	testResult += "3.2 互检测试失败<br/><br/>";        	
			testSuccess = false;
        }
        else
        {
        	testResult += "3.2 互检测试成功<br/><br/>";        	        	
        }
        
		if(testSuccess)
		{
			rt.setMsgInfo(testResult);			
		}
		else
		{
			rt.setError(testResult);
		}
		writeJson(rt, response);
	}
	
	@RequestMapping("/ldapTest.do")
	public void testLDAP(String ldapConfig, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** ldapTest.do ***********************");

		Log.debug("ldapTest() ldapConfig:" + ldapConfig);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}
		
		String testResult = "1. 配置解析<br/>";
		if(ldapConfig == null || ldapConfig.isEmpty())
		{
			testResult += "配置内容为空<br/>";
			rt.setError(testResult);
			writeJson(rt, response);		
			return;
		}	
		
		SystemLDAPConfig systemLdapConfig = LDAPUtil.getSystemLdapConfig(ldapConfig);
		if(systemLdapConfig == null)
		{
			testResult += "解析失败:<br/>";
			testResult += ldapConfig + "<br/>";
			
			rt.setError(testResult);
			writeJson(rt, response);			
			return;
		}
		systemLdapConfig.enabled = true;
		
		testResult += "解析成功:<br/>" ;
		testResult += JSON.toJSONString(systemLdapConfig) + "<br/><br/>";
		
		if(systemLdapConfig.ldapConfigList.isEmpty())
		{
			testResult += "配置错误<br/>";
			rt.setError(testResult);
			writeJson(rt, response);			
			return;
		}
		
		//1.5 连通性预检：把「未知错误」变成可定位的原因（仅影响测试输出，不改登录链路）
		try
		{
			LDAPConfig firstConfig = systemLdapConfig.ldapConfigList.get(0);
			LdapContext preCheckCtx = LDAPUtil.getLDAPConnection(firstConfig.userAccount, firstConfig.userPassword, firstConfig);
			if(preCheckCtx == null)
			{
				testResult += "连接测试失败：无法连接LDAP服务器或绑定账号被拒<br/>";
				testResult += "请检查：服务器地址/端口/协议（ldap 389、ldaps 636）、基础DN、鉴权账号与密码<br/>";
				rt.setError(testResult);
				writeJson(rt, response);
				return;
			}
			try {
				preCheckCtx.close();
			} catch (NamingException e) {
				Log.info(e);
			}
			testResult += "连接测试成功<br/>";
		}
		catch(Exception e)
		{
			Log.info(e);
		}

		boolean loginOk = false;
		testResult += "2. 登录测试<br/>";
		try 
		{
			String testUser = systemLdapConfig.ldapConfigList.get(0).settings.getString("testUser");
			String testUserPassword = systemLdapConfig.ldapConfigList.get(0).settings.getString("testUserPassword");
			//不把测试密码写进日志与响应（凭据不进日志）
			Log.debug("ldapTest() testUser:" + testUser);
			if(testUser == null || testUser.isEmpty())
			{
				testUser = "test";
			}
			testResult += "登录账号: " + testUser + "<br/>";
			
			if(testUserPassword == null || testUserPassword.isEmpty())
			{
				testResult += "登录密码未设置（请在上方测试账号/密码里填写）<br/>";
			}
				
			LdapLoginCheckResult checkResult = new LdapLoginCheckResult();
			User ldapLoginUser = LDAPUtil.ldapLoginCheck(testUser, testUserPassword, systemLdapConfig, checkResult);
			if(ldapLoginUser != null)
			{
				testResult += "登录测试成功<br/>";
				loginOk = true;
			}
			else
			{
				switch(checkResult.status)
				{
				case LdapLoginCheckResult.PasswordError:
					testResult += "密码错误<br/>";
					break;
				case LdapLoginCheckResult.UserNotExist:
					testResult += "用户不存在<br/>";
					break;
				case LdapLoginCheckResult.DuplicatedUser:
					testResult += "系统存在重名用户<br/>";
					break;
				case LdapLoginCheckResult.DomainNotExist:
					testResult += "域名不存在<br/>";
					break;					
				default:
					testResult += "未知错误<br/>";
					break;
				}
			}
		}
		catch(Exception e)
		{
			Log.debug(e);
			testResult += "登录测试失败<br/>";
			ByteArrayOutputStream baos = new ByteArrayOutputStream();
			e.printStackTrace(new PrintStream(baos));			
			testResult += baos.toString();
		}

		//解析/连接问题已在上面直接返回；走到这里只分「登录测试成功 / 失败」两种
		if(loginOk)
		{
			rt.setMsgInfo(testResult);
		}
		else
		{
			rt.setError(testResult);
		}
		writeJson(rt, response);
	}

	// ==================== LDAP设置（结构化配置 + 运行期镜像） ====================

	/**
	 * 读取 LDAP 服务器列表（仅管理员）。
	 * 权威源：system_setting.ldap.servers（首次会自动从运行期配置串播种）。
	 */
	@RequestMapping("/getSystemLdapConfig.do")
	public void getSystemLdapConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemLdapConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		if(ldapConfigStore == null)
		{
			rt.setError("LDAP配置服务不可用");
			writeJson(rt, response);
			return;
		}

		try {
			rt.setData(buildSystemLdapData(ldapConfigStore.load()));
		} catch (Exception e) {
			Log.info(e);
			rt.setError("读取LDAP配置失败: " + e.getMessage());
		}
		writeJson(rt, response);
	}

	/**
	 * 保存 LDAP 服务器列表（仅管理员）。
	 *
	 * <p>参数 {@code servers} = LDAP服务器数组的 JSON（前端直接提交列表结构与停用项）；
	 * 服务端校验 → 写 system_setting（权威源）→ 渲染老格式串写 docSys.ini/classes 镜像 → 立即生效。</p>
	 */
	@RequestMapping("/setSystemLdapConfig.do")
	public void setSystemLdapConfig(String authCode, String servers, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemLdapConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		LdapServersConfig config = new LdapServersConfig();
		try {
			List<LdapServerConfig> list = (servers == null || servers.trim().isEmpty())
					? new ArrayList<LdapServerConfig>() : JSON.parseArray(servers, LdapServerConfig.class);
			config.setServers(list);
		} catch (Exception e) {
			Log.info(e);
			rt.setError("参数格式错误: servers 必须是LDAP服务器数组的JSON");
			writeJson(rt, response);
			return;
		}

		//只记条数，不记内容（可能含绑定密码）
		Log.debug("setSystemLdapConfig() servers count:" + config.getServers().size());

		String error = LdapConfigStore.validate(config, docSysType);
		if(error != null)
		{
			rt.setError(error);
			writeJson(rt, response);
			return;
		}

		if(ldapConfigStore == null)
		{
			rt.setError("LDAP配置服务不可用");
			writeJson(rt, response);
			return;
		}

		try {
			if(ldapConfigStore.save(config) == false)
			{
				rt.setError("保存LDAP配置失败（配置存储不可用）");
				writeJson(rt, response);
				return;
			}
		} catch (Exception e) {
			Log.info(e);
			rt.setError("保存LDAP配置失败: " + e.getMessage());
			writeJson(rt, response);
			return;
		}

		rt.setMsgInfo("LDAP配置已保存");
		rt.setData(buildSystemLdapData(ldapConfigStore.load()));
		writeJson(rt, response);
	}

	/**
	 * 渲染单台服务器的运行期配置串（可注入测试账号），供页面把结果提交给 ldapTest.do。
	 * 渲染逻辑只在服务端保留一份（LdapConfigStore），页面不再自己拼串。
	 */
	@RequestMapping("/renderSystemLdapServer.do")
	public void renderSystemLdapServer(String authCode, String server, String testUser, String testPassword, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** renderSystemLdapServer.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		LdapServerConfig one = null;
		try {
			one = JSON.parseObject(server, LdapServerConfig.class);
		} catch (Exception e) {
			Log.info(e);
			rt.setError("参数格式错误: server 必须是LDAP服务器对象的JSON");
			writeJson(rt, response);
			return;
		}

		String ldapConfigStr = LdapConfigStore.buildTestConfigString(one, testUser, testPassword);
		if(ldapConfigStr == null || ldapConfigStr.isEmpty())
		{
			rt.setError("服务器地址不能为空");
			writeJson(rt, response);
			return;
		}

		JSONObject data = new JSONObject();
		data.put("ldapConfig", ldapConfigStr);
		rt.setData(data);
		writeJson(rt, response);
	}

	/** 页面数据：服务器列表 + 运行期镜像串 + 版本/默认值等元信息 */
	private JSONObject buildSystemLdapData(LdapServersConfig config)
	{
		List<LdapServerConfig> servers = (config == null) ? null : config.getServers();
		JSONArray list = new JSONArray();
		if(servers != null)
		{
			for(int i=0; i<servers.size(); i++)
			{
				LdapServerConfig one = servers.get(i);
				if(one == null)
				{
					continue;
				}
				list.add(JSON.toJSON(one));
			}
		}

		JSONObject data = new JSONObject();
		data.put("servers", list);
		data.put("legacy", LdapConfigStore.toLegacyString(servers));
		data.put("maxServers", LdapConfigStore.MAX_SERVERS);
		data.put("defaultPort", LdapConfigStore.DEFAULT_PORT);
		data.put("defaultSslPort", LdapConfigStore.DEFAULT_SSL_PORT);
		data.put("defaultFilter", LdapConfigStore.DEFAULT_FILTER);
		data.put("defaultLoginMode", LdapConfigStore.DEFAULT_LOGIN_MODE);
		data.put("docSysType", docSysType);
		data.put("ldapSupported", docSysType == constants.DocSys_Enterprise_Edition);

		//运行期实际生效值（保存后即可回显，不需要重启）
		boolean runtimeEnabled = (systemLdapConfig != null && systemLdapConfig.enabled);
		int runtimeCount = (systemLdapConfig == null || systemLdapConfig.ldapConfigList == null)
				? 0 : systemLdapConfig.ldapConfigList.size();
		data.put("runtimeEnabled", runtimeEnabled);
		data.put("runtimeServerCount", runtimeCount);
		return data;
	}

	// ===================== 单点登录（SSO） =====================

	/**
	 * 读取单点登录配置（仅超管）。
	 * 权威源：system_setting.sso.config（JSON，单轨，保存即生效，无 properties 镜像）。
	 */
	@RequestMapping("/getSystemSsoConfig.do")
	public void getSystemSsoConfig(String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getSystemSsoConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		if(ssoConfigStore == null)
		{
			rt.setError("单点登录配置服务不可用");
			writeJson(rt, response);
			return;
		}

		try {
			rt.setData(buildSystemSsoData(ssoConfigStore.load()));
		} catch (Exception e) {
			Log.info(e);
			rt.setError("读取单点登录配置失败: " + e.getMessage());
		}
		writeJson(rt, response);
	}

	/**
	 * 保存单点登录配置（仅超管）。
	 *
	 * <p>参数 {@code config} = SsoConfig 对象的 JSON（前端直接提交全局开关 + 认证源列表结构与停用项）；
	 * 服务端校验 → 写 system_setting（权威源）→ 立即生效（每次请求经 SystemSettingService 读取，无镜像）。</p>
	 */
	@RequestMapping("/setSystemSsoConfig.do")
	public void setSystemSsoConfig(String authCode, String config, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** setSystemSsoConfig.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		SsoConfig parsed = new SsoConfig();
		try {
			if(config != null && !config.trim().isEmpty())
			{
				parsed = JSON.parseObject(config, SsoConfig.class);
			}
		} catch (Exception e) {
			Log.info(e);
			rt.setError("参数格式错误: config 必须是单点登录配置对象的JSON");
			writeJson(rt, response);
			return;
		}

		//只记条数，不记内容（含 clientSecret）
		Log.debug("setSystemSsoConfig() providers count:" + (parsed.getProviders() == null ? 0 : parsed.getProviders().size()));

		String error = SsoConfigStore.validate(parsed, docSysType);
		if(error != null)
		{
			rt.setError(error);
			writeJson(rt, response);
			return;
		}

		if(ssoConfigStore == null)
		{
			rt.setError("单点登录配置服务不可用");
			writeJson(rt, response);
			return;
		}

		try {
			if(ssoConfigStore.save(parsed) == false)
			{
				rt.setError("保存单点登录配置失败（配置存储不可用）");
				writeJson(rt, response);
				return;
			}
		} catch (Exception e) {
			Log.info(e);
			rt.setError("保存单点登录配置失败: " + e.getMessage());
			writeJson(rt, response);
			return;
		}

		rt.setMsgInfo("单点登录配置已保存");
		try {
			rt.setData(buildSystemSsoData(ssoConfigStore.load()));
		} catch (Exception e) {
			Log.info(e);
		}
		writeJson(rt, response);
	}

	/**
	 * 连通性测试（仅超管）：对一个认证源（可未保存）逐个探测端点可达性；不发真实登录请求。
	 * data = [{name, ok, detail}]
	 */
	@RequestMapping("/testSystemSsoProvider.do")
	public void testSystemSsoProvider(String authCode, String provider, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** testSystemSsoProvider.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}

		SsoProviderConfig one = null;
		try {
			one = JSON.parseObject(provider, SsoProviderConfig.class);
		} catch (Exception e) {
			Log.info(e);
			rt.setError("参数格式错误: provider 必须是认证源对象的JSON");
			writeJson(rt, response);
			return;
		}
		if(one == null)
		{
			rt.setError("参数格式错误: provider 不能为空");
			writeJson(rt, response);
			return;
		}

		//规范化单条（补默认值，不入库）
		SsoConfig tmp = new SsoConfig();
		tmp.getProviders().add(one);
		SsoProviderConfig normalized = SsoConfigStore.normalize(tmp).getProviders().get(0);
		rt.setData(SsoProbe.probe(normalized));
		writeJson(rt, response);
	}

	/** 页面数据：配置 + 协议类型（下拉用）+ 版本/默认值等元信息 */
	private JSONObject buildSystemSsoData(SsoConfig config)
	{
		JSONObject data = new JSONObject();
		//经 toJSONString 再解析，确保派生 getter（enabledProviders/effective* 等）不回传
		data.put("config", JSON.parseObject(JSON.toJSONString(config == null ? new SsoConfig() : config)));

		JSONArray types = new JSONArray();
		for(SsoProviderType type : SsoProviderType.values())
		{
			JSONObject item = new JSONObject();
			item.put("code", type.getCode());
			item.put("displayName", type.getDisplayName());
			item.put("requiredFields", type.getRequiredFields());
			types.add(item);
		}
		data.put("providerTypes", types);
		data.put("ssoSupported", SsoConfigStore.isSupported(docSysType));
		data.put("docSysType", docSysType);
		data.put("maxProviders", SsoConfigStore.MAX_PROVIDERS);
		data.put("loginPath", SsoUrls.LOGIN_PATH);
		data.put("logoutPath", SsoUrls.LOGOUT_PATH);
		data.put("defaultRedirect", SsoUrls.DEFAULT_REDIRECT);
		return data;
	}

	@RequestMapping("/llmTest.do")
	public void llmTest(String llmConfig, String authCode, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** llmTest.do ***********************");
		
		Log.debug("llmTest() llmConfig:" + llmConfig);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}
		
		String testResult = "1. 配置解析<br/>";
		if(llmConfig == null || llmConfig.isEmpty())
		{
			testResult += "配置内容为空<br/>";
			rt.setError(testResult);
			writeJson(rt, response);		
			return;
		}	
		
		SystemLLMConfig systemllmConfig = LLMUtil.getSystemLLMConfig(llmConfig);
		if(systemllmConfig == null)
		{
			testResult += "解析失败:<br/>";
			testResult += LLMUtil.maskLLMConfigApiKeys(llmConfig) + "<br/>";
			
			rt.setError(testResult);
			writeJson(rt, response);			
			return;
		}
		systemllmConfig.enabled = true;

		//回显给前端的解析结果里 apikey 只保留掩码（重新解析一份副本，访问测试仍用原对象的真实 Key）
		SystemLLMConfig maskedForDisplay = LLMUtil.getSystemLLMConfig(llmConfig);
		if(maskedForDisplay != null)
		{
			maskedForDisplay.enabled = true;
			if(maskedForDisplay.llmConfigList != null)
			{
				for(com.DocSystem.common.entity.LLMConfig c : maskedForDisplay.llmConfigList)
				{
					c.apikey = LLMUtil.maskApikey(c.apikey);
				}
			}
		}
		testResult += "解析成功:<br/>" ;
		testResult += JSON.toJSONString(maskedForDisplay) + "<br/><br/>";
		
		if(systemllmConfig.llmConfigList.isEmpty())
		{
			testResult += "配置错误<br/>";
			rt.setError(testResult);
			writeJson(rt, response);			
			return;
		}
		
		testResult += "2. 访问测试<br/>";
		try 
		{			
			LLMAccessCheckResult checkResult = new LLMAccessCheckResult();
			boolean ret = LLMUtil.llmAccessCheck(systemllmConfig, checkResult);
			if(ret == true)
			{
				testResult += "AI大模型访问测试成功<br/>";
				testResult += checkResult.info;
			}
			else
			{
				testResult += "AI大模型访问测试失败:<br/>";
				testResult += checkResult.info + "<br/>";
			}
		}
		catch(Exception e)
		{
			Log.debug(e);
			testResult += "AI大模型访问测试失败<br/>";
			ByteArrayOutputStream baos = new ByteArrayOutputStream();
			e.printStackTrace(new PrintStream(baos));			
			testResult += baos.toString();
		}
		
		rt.setMsgInfo(testResult);				
		writeJson(rt, response);
	}

	@RequestMapping("/upgradeSystem.do")
	public void upgradeSystem(String name, Long size, String authCode, 
			HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception
	{
		Log.infoHead("****************** upgradeSystem.do ***********************");
		Log.debug("upgradeSystem() name:" + name + " size:" + size);
		
		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}

		if(name == null || !name.startsWith("DocSystem"))
		{
			docSysErrorLog("非法文件名 " + name, rt);
			writeJson(rt, response);
			return;
		}

		//升级能力门禁（deployType=setup 安装器部署判定）：安装器部署无法执行升级，直接拒绝
		String unsupportedReason = getUpgradeUnsupportedReason();
		if(unsupportedReason != null)
		{
			docSysErrorLog(unsupportedReason, rt);
			writeJson(rt, response);
			return;
		}

		//防重入（与在线升级共用同一门禁，测试矩阵 #8）：内存升级任务未结束或 upgrade.trigger 未消费；
		//"门禁检查 → 创建任务"整体加锁，避免并发请求双双通过检查创建出两个升级任务
		LongTermTask queryTask = null;
		synchronized(upgradeGateLock)
		{
			if(isSystemUpgrading())
			{
				docSysErrorLog("系统升级中，请勿重复发起", rt);
				writeJson(rt, response);
				return;
			}

			String upgradePath = docSysIniPath + "upgrade/";
			if(false == checkFileSizeAndCheckSum(upgradePath, name, size, null))
			{
				docSysErrorLog("文件校验失败", rt);
				writeJson(rt, response);
				return;
			}

			queryTask = createLongTermTask("upgradeSystem", "系统升级", rt);
		}
		if(queryTask == null)
		{
			writeJson(rt, response);
			return;
		}

		queryTask.status = 0;
		queryTask.info = "开始升级准备工作";
		Log.debug("upgradeSystem() " + queryTask.info);
		rt.setData(queryTask);
		writeJson(rt, response);

		executeWarUpgrade(name, queryTask);
	}

	//war 包已就位于 docSys.ini/upgrade/<warName> 后的升级执行流程（后台上传 war 升级与在线升级共用，
	//2026-11-22 自 upgradeSystem.do 原样抽取，行为不变）：
	//解压 → 规整为 upgrade/DocSystem → 按平台裁剪 → 删 war 包 → createMonitorTrigger("upgrade") → status=200
	//状态码语义：1 解压中、2 检查/裁剪、3 创建升级任务、200 准备完成等待 monitor、-1 失败/终止
	protected void executeWarUpgrade(String warName, LongTermTask queryTask)
	{
		String upgradePath = docSysIniPath + "upgrade/";

		//开始解压
		queryTask.status = 1;	//升级解压中
		queryTask.info = "安装包解压";
		Log.debug("executeWarUpgrade() " + queryTask.info);
		if(extractZipFile(upgradePath, warName, upgradePath + "DocSystem-tmp/") == false)
		{
			Log.debug("executeWarUpgrade() 安装包解压失败");
			//docSysErrorLog("安装包解压失败", rt);
			queryTask.status = -1;
			queryTask.info = "安装包解压失败";
			return;
		}
		queryTask.info = "安装包解压成功";
		Log.debug("executeWarUpgrade() " + queryTask.info);

		//可能已被用户取消了
		if(queryTask.stopFlag == true)
		{
			queryTask.status = -1;
			queryTask.info = "升级任务已被终止";
			return;
		}

		//检查并处理解压后的升级包
		queryTask.status = 2;
		queryTask.info = "安装包检查";
		Log.debug("executeWarUpgrade() " + queryTask.info);
		File tmpDocSystem = new File(upgradePath + "DocSystem-tmp/");
		File[] subEntrys = tmpDocSystem.listFiles();
		if(subEntrys.length == 1)
		{
			Log.debug("executeWarUpgrade() subEntryName:" + subEntrys[0].getName());
			FileUtil.moveFileOrDir(upgradePath + "DocSystem-tmp/", subEntrys[0].getName(), upgradePath, "DocSystem", false);
		}
		else
		{
			FileUtil.moveFileOrDir(upgradePath, "DocSystem-tmp", upgradePath, "DocSystem", false);
		}
		queryTask.info = "安装包检查完成";
		Log.debug("executeWarUpgrade() " + queryTask.info);

		//可能已被用户取消了
		if(queryTask.stopFlag == true)
		{
			queryTask.status = -1;
			queryTask.info = "升级任务已被终止";
			return;
		}

		//按平台裁剪升级包（与发布打包脚本 build_release.py 同源规则，2026-11-17 裁定）：
		//升级 war 是跨平台通用包，带着全部平台的原生库与 office-editor 二进制；其中
		//32 位 lwjgl-natives-windows-x86.jar 会触发 Defender Trojan:Win32/Vigorf.A 误报，
		//必须在交给 monitor 脚本替换 webapps 前剔掉本平台用不到的部分
		//（best-effort：识别不了平台或删除失败都不阻断升级）
		queryTask.status = 2;
		queryTask.info = "按平台裁剪升级包";
		Log.debug("executeWarUpgrade() " + queryTask.info);
		NativeLibPruner.pruneDocSystem(upgradePath + "DocSystem");

		//解压成功，删除升级包
		FileUtil.delFile(upgradePath + warName);	//删除压缩包

		//可能已被用户取消了
		if(queryTask.stopFlag == true)
		{
			queryTask.status = -1;
			queryTask.info = "升级任务已被终止";
			return;
		}

		//开始升级
		queryTask.status = 3;
		queryTask.info = "创建升级任务";
		Log.debug("executeWarUpgrade() " + queryTask.info);
		if(createMonitorTrigger("upgrade") == false)
		{
			queryTask.status = -1;
			queryTask.info = "升级任务创建失败";
			Log.debug("executeWarUpgrade() " + queryTask.info);
			return;
		}
		queryTask.info = "升级任务创建完成";
		Log.debug("executeWarUpgrade() " + queryTask.info);

		//monitor.sh会负责后续的升级工作
		queryTask.status = 200;	//这里用比较大的数字，是为了以后可能需要增加状态，参照网络的成功状态值
		queryTask.info = "准备工作已完成，等待升级";
		Log.debug("executeWarUpgrade() " + queryTask.info);
	}

	/**************** getSystemVersion ******************/
	@RequestMapping("/getSystemVersion.do")
	public void getSystemVersion(HttpServletResponse response)
	{
		ReturnAjax rt = new ReturnAjax();
		String version = FileUtil.readDocContentFromFile(docSysWebPath, "version");
		if(version == null)
		{
			version = "";
		}
		rt.setData(version);
		writeJson(rt, response);
	}

	// ==================== 系统在线升级（2026-11-22；检测源 Gitee 优先 + GitHub 兜底，下载固定 GitHub） ====================
	//检测源策略（2026-11-22 用户裁定）：版本检测先查 Gitee（国内可达、发版先行），Gitee 不可用再查 GitHub；
	//war 安装包只在 GitHub Releases（Gitee 无 war 资产），在线升级下载固定走 GitHub——GitHub 网络不通时
	//按键仍可显示（依据 Gitee），点击升级才报"无法访问GitHub"，避免"发了新版用户却看不到按键"的困惑

	//Gitee 检测缓存条目：_state=found|error，found 时含 version（Gitee 只有版本信息，无 war 资产）
	private static volatile JSONObject giteeReleaseCache = null;
	//GitHub war 资产缓存条目：_state=found|none|error(_rateLimited)，found 时含 version/assetName/downloadUrl/size
	private static volatile JSONObject githubWarReleaseCache = null;
	private static final long UPGRADE_CHECK_CACHE_OK_MS = 10 * 60 * 1000;	//成功（含"无可升级版本"）缓存 10 分钟
	private static final long UPGRADE_CHECK_CACHE_FAIL_MS = 2 * 60 * 1000;	//失败（网络不可达）缓存 2 分钟，防限流放大
	private static final String GITEE_RELEASES_API = "https://gitee.com/api/v5/repos/RainyGao/DocSys/releases?page=1&per_page=5&direction=desc";
	private static final String GITEE_RELEASES_PAGE = "https://gitee.com/RainyGao/DocSys/releases";
	private static final String GITHUB_RELEASES_API = "https://api.github.com/repos/RainyGao-GitHub/DocSys/releases?per_page=5";
	private static final String GITHUB_RELEASES_PAGE = "https://github.com/RainyGao-GitHub/DocSys/releases";
	//两个升级入口（upgradeSystem/onlineUpgrade）"门禁检查 → 创建任务"的互斥锁
	private static final Object upgradeGateLock = new Object();

	// ==================== 升级能力判定（安装器部署门禁，2026-11-22 用户两次裁定后定稿） ====================
	//安装器部署（Windows/Mac 安装程序）没有 monitor 看门狗：upgrade.trigger 创建后无人消费，
	//系统会永久卡在"系统升级中"并锁死后续升级，因此升级功能（首页在线升级 + 管理后台上传升级）需要禁用。
	//判定依据只有一个：docSys.ini/deployType 文件内容为 setup（新安装器安装时写入的部署标记）。
	//不依赖 monitor.pid 存活检测——包脚本/monitor 不随 war 升级更新（docsys_upgrade 只替换 webapps），
	//存量用户升级后跑的仍是老包 monitor（其是否写 pid 不可考），pid 检测一旦误判会把主流网页升级路径
	//永久锁死；标记方案零误伤：被禁的恰好就是确实不能升级的安装器部署。
	//注意：只有"确认无 monitor 的安装器变体"才应写 setup（Mac 控制台设计带 monitor 看门狗，不应写）。

	//返回 null=支持在线升级；否则返回禁用原因
	private static String getUpgradeUnsupportedReason()
	{
		String deployType = FileUtil.readDocContentFromFile(docSysIniPath, "deployType");
		if(deployType != null && "setup".equals(deployType.trim()))
		{
			return "安装包部署不支持在线升级，请下载新版安装包升级";
		}
		return null;
	}

	/**************** checkSystemUpgrade（在线升级检测，超管） ******************
	 * 检测顺序（2026-11-22 用户裁定）：Gitee 优先（国内可达、发版先行，无 war 资产仅取版本号）→
	 * Gitee 不可用时 GitHub 兜底（含 war 资产信息）。与本地 version 比较得出 hasNewVersion。
	 */
	@RequestMapping("/checkSystemUpgrade.do")
	public void checkSystemUpgrade(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** checkSystemUpgrade.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}

		//升级能力门禁（deployType=setup 安装器部署判定）：不支持时直接返回，不消耗 Gitee/GitHub 检测配额
		String unsupportedReason = getUpgradeUnsupportedReason();
		if(unsupportedReason != null)
		{
			JSONObject data = new JSONObject();
			data.put("currentVersion", getLocalSystemVersion());
			data.put("hasNewVersion", false);
			data.put("upgradeSupported", false);
			data.put("upgradeDisabledReason", unsupportedReason);
			rt.setData(data);
			writeJson(rt, response);
			return;
		}

		//主源 Gitee：成功即用（此时完全不碰 GitHub，节省其匿名 API 配额）
		JSONObject giteeRelease = getGiteeLatestRelease(false);
		boolean giteeFound = "found".equals(giteeRelease.getString("_state"));
		Integer giteeVersion = giteeFound ? encodeVersionToInt(giteeRelease.getString("version")) : null;
		if(giteeFound && giteeVersion != null)
		{
			JSONObject data = buildUpgradeCheckData("gitee", giteeRelease);
			Log.debug("checkSystemUpgrade() gitee " + data.toJSONString());
			rt.setData(data);
			writeJson(rt, response);
			return;
		}

		//兜底 GitHub：拿最新含 war 资产的 release
		JSONObject release = getGithubWarRelease(false);
		if("error".equals(release.getString("_state")))
		{
			if(release.getBooleanValue("_rateLimited"))
			{
				docSysErrorLog("Gitee 不可达，GitHub API 限流（匿名 60 次/小时），请稍后再试", rt);
			}
			else
			{
				docSysErrorLog("无法访问Gitee/GitHub（检查网络或代理）", rt);
			}
			writeJson(rt, response);
			return;
		}

		JSONObject data = null;
		if("found".equals(release.getString("_state")))
		{
			data = buildUpgradeCheckData("github", release);
		}
		else
		{
			//none：近期均无可用版本
			data = buildUpgradeCheckData(null, null);
		}
		Log.debug("checkSystemUpgrade() github " + data.toJSONString());
		rt.setData(data);
		writeJson(rt, response);
	}

	//组装 checkSystemUpgrade 返回体：targetVersion <= 本地时 hasNewVersion=false
	//（downloadSize 仅 GitHub 源可知；notes/pubDate 为 release 信息，前端按键悬停提示用）
	private static JSONObject buildUpgradeCheckData(String source, JSONObject releaseEntry)
	{
		JSONObject data = new JSONObject();
		data.put("currentVersion", getLocalSystemVersion());
		boolean hasNewVersion = false;
		String newVersion = releaseEntry != null ? releaseEntry.getString("version") : null;
		if(newVersion != null)
		{
			Integer remoteVersion = encodeVersionToInt(newVersion);
			Integer localVersion = getVersionFromFile(docSysWebPath, "version");
			if(remoteVersion != null && localVersion != null && remoteVersion > localVersion)
			{
				hasNewVersion = true;
				data.put("newVersion", newVersion);
				data.put("source", source);
				Long downloadSize = releaseEntry.getLong("size");
				if(downloadSize != null)
				{
					data.put("downloadSize", downloadSize);
				}
				String notes = releaseEntry.getString("notes");
				if(notes != null)
				{
					data.put("releaseNotes", notes);
				}
				String pubDate = releaseEntry.getString("pubDate");
				if(pubDate != null)
				{
					data.put("releaseDate", pubDate);
				}
				String releasePage = releaseEntry.getString("releasePage");
				if(releasePage != null)
				{
					data.put("releasePage", releasePage);
				}
			}
		}
		data.put("hasNewVersion", hasNewVersion);
		return data;
	}

	/**************** onlineUpgrade（在线升级执行，超管） ******************
	 * 防重入（与上传升级共用门禁）→ 创建 LongTermTask(type=onlineUpgrade) 立即返回 taskId →
	 * 后台线程流式下载 war 到 upgrade/DocSystem.war.downloading（进度写 task.info，检查 stopFlag 支持取消，
	 * 大小校验后改名 DocSystem.war）→ 调 executeWarUpgrade（与后台上传 war 升级完全相同的执行流程）
	 */
	@RequestMapping("/onlineUpgrade.do")
	public void onlineUpgrade(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** onlineUpgrade.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}

		//升级能力门禁（deployType=setup 安装器部署判定）：安装器部署无法执行升级，直接拒绝
		String unsupportedReason = getUpgradeUnsupportedReason();
		if(unsupportedReason != null)
		{
			docSysErrorLog(unsupportedReason, rt);
			writeJson(rt, response);
			return;
		}

		//防重入：内存升级任务未结束（上传或在线），或 monitor 侧还有未消费的 upgrade.trigger；
		//"门禁检查 → 版本判定 → 创建任务"整体加锁，与 upgradeSystem.do 互斥（并发双开防重入）
		final LongTermTask queryTask;
		final JSONObject releaseInfo;
		synchronized(upgradeGateLock)
		{
			if(isSystemUpgrading())
			{
				docSysErrorLog("系统升级中，请勿重复发起", rt);
				writeJson(rt, response);
				return;
			}

			//下载源固定 GitHub（war 只在 GitHub Releases，检测可能来自 Gitee 的版本号）
			JSONObject release = getGithubWarRelease(false);
			if("error".equals(release.getString("_state")))
			{
				if(release.getBooleanValue("_rateLimited"))
				{
					docSysErrorLog("GitHub API 限流（匿名 60 次/小时），请稍后再试", rt);
				}
				else
				{
					docSysErrorLog("无法访问GitHub（检查网络或代理）", rt);
				}
				writeJson(rt, response);
				return;
			}
			if("found".equals(release.getString("_state")) == false)
			{
				docSysErrorLog("未获取到可用的升级版本信息", rt);
				writeJson(rt, response);
				return;
			}
			Integer remoteVersion = encodeVersionToInt(release.getString("version"));
			Integer localVersion = getVersionFromFile(docSysWebPath, "version");
			if(remoteVersion == null || localVersion == null)
			{
				docSysErrorLog("未获取到可用的升级版本信息", rt);
				writeJson(rt, response);
				return;
			}
			if(remoteVersion <= localVersion)
			{
				//检测到的目标版本（可能来自 Gitee）比本地新，但 GitHub 的 war 还没同步到——
				//发布流程是 Gitee 先行、war 稍后才传 GitHub（1.4GB 上传耗时），该窗口内给出明确提示
				JSONObject giteeRelease = getGiteeLatestRelease(false);
				Integer giteeVersion = "found".equals(giteeRelease.getString("_state")) ? encodeVersionToInt(giteeRelease.getString("version")) : null;
				if(giteeVersion != null && giteeVersion > localVersion)
				{
					docSysErrorLog("新版本 " + giteeRelease.getString("version") + " 的安装包尚未同步到GitHub，请稍后再试", rt);
				}
				else
				{
					docSysErrorLog("当前已是最新版本", rt);
				}
				writeJson(rt, response);
				return;
			}

			queryTask = createLongTermTask("onlineUpgrade", "在线升级", rt);
			releaseInfo = release;
		}
		if(queryTask == null)
		{
			writeJson(rt, response);
			return;
		}

		queryTask.status = 0;	//下载中
		queryTask.info = "开始在线升级(" + releaseInfo.getString("version") + ")";
		Log.debug("onlineUpgrade() " + queryTask.info);
		rt.setData(queryTask);
		writeJson(rt, response);

		//后台线程执行下载与升级（升级执行段与上传 war 升级完全共用）
		final LongTermTask task = queryTask;
		new Thread(new Runnable() {
			@Override
			public void run()
			{
				try
				{
					downloadAndExecuteUpgrade(task, releaseInfo);
				}
				catch(Exception e)
				{
					Log.debug(e);
					task.status = -1;
					task.info = "在线升级异常:" + e.getMessage();
				}
			}
		}, "onlineUpgrade").start();
	}

	//在线升级后台执行：流式下载 war 到 .downloading 临时名 → 大小校验 → 改名 DocSystem.war → executeWarUpgrade
	protected void downloadAndExecuteUpgrade(LongTermTask task, JSONObject release)
	{
		String upgradePath = docSysIniPath + "upgrade/";
		String tmpName = "DocSystem.war.downloading";
		String warName = "DocSystem.war";

		if(downloadUpgradeWarFile(release.getString("downloadUrl"), upgradePath, tmpName, task) == false)
		{
			//失败/取消：清理半截文件（downloadUpgradeWarFile 已设置 status/info）
			FileUtil.delFile(upgradePath + tmpName);
			Log.info("downloadAndExecuteUpgrade() 下载失败:" + task.info);
			return;
		}

		//大小校验（与上传升级同款校验口径）通过后改名为 DocSystem.war
		Long expSize = release.getLong("size");
		if(false == checkFileSizeAndCheckSum(upgradePath, tmpName, expSize, null))
		{
			task.status = -1;
			task.info = "升级包大小校验失败";
			FileUtil.delFile(upgradePath + tmpName);
			Log.info("downloadAndExecuteUpgrade() " + task.info);
			return;
		}
		FileUtil.moveFileOrDir(upgradePath, tmpName, upgradePath, warName, true);	//强制覆盖

		//与后台上传 war 升级完全相同的执行流程（解压/裁剪/trigger/200）
		executeWarUpgrade(warName, task);
	}

	//流式下载升级 war 包，进度写 task.info（每秒刷新），下载循环内检查 stopFlag 支持 stopLongTermTask.do 取消
	protected boolean downloadUpgradeWarFile(String downloadUrl, String upgradePath, String tmpName, LongTermTask task)
	{
		HttpURLConnection conn = null;
		InputStream is = null;
		OutputStream os = null;
		try
		{
			Log.info("downloadUpgradeWarFile() url:" + downloadUrl);
			URL url = new URL(downloadUrl);
			conn = (HttpURLConnection) url.openConnection();
			conn.setConnectTimeout(30000);
			conn.setReadTimeout(60000);
			conn.setRequestProperty("User-Agent", "DocSystem-Upgrade");
			int code = conn.getResponseCode();
			if(code != 200)
			{
				task.status = -1;
				task.info = "下载升级包失败(HTTP " + code + ")";
				return false;
			}

			long totalSize = conn.getContentLengthLong();
			is = conn.getInputStream();
			os = new FileOutputStream(upgradePath + tmpName);
			byte[] buffer = new byte[64 * 1024];
			long downloaded = 0;
			long lastLogTime = 0;
			int n;
			while((n = is.read(buffer)) != -1)
			{
				//可能已被用户取消了
				if(task.stopFlag == true)
				{
					task.status = -1;
					task.info = "升级任务已被终止";
					return false;
				}
				os.write(buffer, 0, n);
				downloaded += n;
				long curTime = System.currentTimeMillis();
				if(curTime - lastLogTime > 1000)
				{
					lastLogTime = curTime;
					task.info = "正在下载升级包 " + formatUpgradeSize(downloaded) + "/" + formatUpgradeSize(totalSize);
					Log.debug("downloadUpgradeWarFile() " + task.info);
				}
			}
			os.flush();
			task.info = "升级包下载完成(" + formatUpgradeSize(downloaded) + ")";
			Log.info("downloadUpgradeWarFile() " + task.info);
			return true;
		}
		catch(Exception e)
		{
			Log.debug(e);
			task.status = -1;
			task.info = "下载升级包异常:" + e.getMessage();
			return false;
		}
		finally
		{
			try	{	if(os != null) os.close();	}catch(Exception e)	{}
			try	{	if(is != null) is.close();	}catch(Exception e)	{}
			if(conn != null) conn.disconnect();
		}
	}

	/**************** getUpgradeTask（升级中状态查询，超管） ******************
	 * 页面刷新/重开后没有 taskId，用本接口判定"系统升级中"：
	 * 1. 内存升级任务（上传/在线且未失败）→ phase=prepare（下载/解压/裁剪/创建 trigger，200 表示等待重启）；
	 * 2. upgrade.trigger 存在 → phase=monitor（monitor 替换 webapps/重启中，跨重启仍成立）
	 */
	@RequestMapping("/getUpgradeTask.do")
	public void getUpgradeTask(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getUpgradeTask.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}

		JSONObject data = new JSONObject();
		LongTermTask upgradeTask = findRunningUpgradeTask();
		if(upgradeTask != null)
		{
			data.put("upgrading", true);
			data.put("phase", "prepare");
			data.put("taskId", upgradeTask.id);
			data.put("status", upgradeTask.status);
			data.put("info", upgradeTask.info);
		}
		else if(isMonitorUpgradeTriggerExist())
		{
			data.put("upgrading", true);
			data.put("phase", "monitor");
		}
		else
		{
			data.put("upgrading", false);
		}
		Log.debug("getUpgradeTask() " + data.toJSONString());
		rt.setData(data);
		writeJson(rt, response);
	}

	//升级中判定（防重入门禁共用）：内存升级任务未结束，或 monitor 侧 upgrade.trigger 仍未消费
	protected boolean isSystemUpgrading()
	{
		if(findRunningUpgradeTask() != null)
		{
			return true;
		}
		return isMonitorUpgradeTriggerExist();
	}

	//扫描内存长任务中的升级任务（上传升级/在线升级）；status=200（trigger 已创建等待 monitor 重启）也算升级中，
	//避免 trigger 已被 monitor 消费但服务尚未重启的窗口内放行第二次升级
	protected LongTermTask findRunningUpgradeTask()
	{
		LongTermTask found = null;
		for(LongTermTask task : longTermTaskHashMap.values())
		{
			if("upgradeSystem".equals(task.event) || "onlineUpgrade".equals(task.event))
			{
				if(task.status != -1 && (found == null || task.createTime > found.createTime))
				{
					found = task;
				}
			}
		}
		return found;
	}

	protected static boolean isMonitorUpgradeTriggerExist()
	{
		return FileUtil.isFileExist(docSysIniPath + "upgrade.trigger");
	}

	private static String getLocalSystemVersion()
	{
		String version = FileUtil.readDocContentFromFile(docSysWebPath, "version");
		return version == null ? "" : version;
	}

	//与 BaseController.getVersionFromFile 同款版本编码（x.y.z 每段≤99、超过 3 段忽略），非法返回 null
	protected static Integer encodeVersionToInt(String versionStr)
	{
		if(versionStr == null || versionStr.isEmpty())
		{
			return null;
		}
		try
		{
			versionStr = versionStr.trim();
			int version = 0;
			String [] versions = versionStr.split("\\.");
			for(int i = 0; i < versions.length; i++)
			{
				if(i > 2)
				{
					break;
				}
				String tmp = versions[i];
				if(tmp.isEmpty())
				{
					return null;
				}
				int tmpVersion = Integer.parseInt(tmp);
				if(tmpVersion > 99)
				{
					return null;
				}
				if(i == 0)
				{
					tmpVersion = tmpVersion * 10000;
				}
				else if(i == 1)
				{
					tmpVersion = tmpVersion * 100;
				}
				version += tmpVersion;
			}
			return version;
		}
		catch(Exception e)
		{
			return null;
		}
	}

	//Gitee 最新版本（检测主源，带缓存；forceRefresh=true 跳过缓存），返回缓存条目（_state=found|error，found 含 version）
	private static JSONObject getGiteeLatestRelease(boolean forceRefresh)
	{
		JSONObject cache = giteeReleaseCache;
		if(cache != null && forceRefresh == false && isUpgradeCheckCacheFresh(cache))
		{
			return cache;
		}
		JSONObject result = fetchGiteeLatestRelease();
		result.put("_fetchTime", System.currentTimeMillis());
		giteeReleaseCache = result;
		return result;
	}

	//GitHub 最新含 war 资产的 release（检测兜底 + 在线升级下载源，带缓存），
	//返回缓存条目（_state=found|none|error，error 时可能含 _rateLimited；found 含 version/assetName/downloadUrl/size）
	private static JSONObject getGithubWarRelease(boolean forceRefresh)
	{
		JSONObject cache = githubWarReleaseCache;
		if(cache != null && forceRefresh == false && isUpgradeCheckCacheFresh(cache))
		{
			return cache;
		}
		JSONObject result = fetchLatestUpgradeReleaseFromGitHub();
		result.put("_fetchTime", System.currentTimeMillis());
		githubWarReleaseCache = result;
		return result;
	}

	private static boolean isUpgradeCheckCacheFresh(JSONObject cache)
	{
		long ttl = "error".equals(cache.getString("_state")) ? UPGRADE_CHECK_CACHE_FAIL_MS : UPGRADE_CHECK_CACHE_OK_MS;
		return System.currentTimeMillis() - cache.getLongValue("_fetchTime") < ttl;
	}

	//调 Gitee Releases API：取最新的非 prerelease 且 tag 可解析的 release 版本号（Gitee 无 war 资产，仅用于检测显示）
	private static JSONObject fetchGiteeLatestRelease()
	{
		JSONObject result = new JSONObject();
		result.put("_state", "error");
		Log.info("fetchGiteeLatestRelease() " + GITEE_RELEASES_API);
		HttpURLConnection conn = null;
		try
		{
			URL url = new URL(GITEE_RELEASES_API);
			conn = (HttpURLConnection) url.openConnection();
			conn.setConnectTimeout(10000);
			conn.setReadTimeout(10000);
			conn.setRequestProperty("User-Agent", "DocSystem-Upgrade");
			int code = conn.getResponseCode();
			if(code != 200)
			{
				Log.info("fetchGiteeLatestRelease() HTTP " + code);
				return result;
			}

			ByteArrayOutputStream baos = new ByteArrayOutputStream();
			InputStream is = conn.getInputStream();
			byte[] buffer = new byte[8 * 1024];
			int n;
			while((n = is.read(buffer)) != -1)
			{
				baos.write(buffer, 0, n);
			}
			is.close();

			JSONArray releases = JSON.parseArray(baos.toString("UTF-8"));
			for(int i = 0; i < releases.size(); i++)
			{
				JSONObject r = releases.getJSONObject(i);
				if(r.getBooleanValue("prerelease") || r.getBooleanValue("draft"))
				{
					continue;
				}
				String version = parseReleaseVersion(r.getString("tag_name"));
				if(version == null)
				{
					continue;	//tag 不含合法版本号的 release 不作为检测目标
				}
				//release 正文/发布时间/release 页面（前端按键悬停面板用）
				String notes = stripReleaseNotes(r.getString("body"));
				if(notes != null)
				{
					result.put("notes", notes);
				}
				String createdAt = r.getString("created_at");	//形如 2026-11-18T16:27:10+08:00
				if(createdAt != null && createdAt.length() >= 10)
				{
					result.put("pubDate", createdAt.substring(0, 10));
				}
				result.put("releasePage", GITEE_RELEASES_PAGE + "/tag/" + URLEncoder.encode(r.getString("tag_name"), "UTF-8"));
				result.put("_state", "found");
				result.put("version", version);
				Log.info("fetchGiteeLatestRelease() version:" + version);
				return result;
			}
			Log.info("fetchGiteeLatestRelease() 近期 release 中无合法版本号");
			return result;
		}
		catch(Exception e)
		{
			Log.info("fetchGiteeLatestRelease() 异常:" + e.getMessage());
			return result;
		}
		finally
		{
			if(conn != null) conn.disconnect();
		}
	}

	//从 release tag 解析版本号：剥 DocSys_ 前缀（线上 tag 实为 DocSys_V2.02.91，版本带 V 前缀，一并剥离），
	//非法（无前缀/版本号不可解析）返回 null
	private static String parseReleaseVersion(String tag)
	{
		if(tag == null || tag.startsWith("DocSys_") == false)
		{
			return null;
		}
		String version = tag.substring("DocSys_".length());
		if(version.startsWith("V") || version.startsWith("v"))
		{
			version = version.substring(1);
		}
		return encodeVersionToInt(version) != null ? version : null;
	}

	//调 GitHub Releases API：取最新的非 draft 且含 DocSystem.war 资产的 release（回退 DocSystem-C.war）
	private static JSONObject fetchLatestUpgradeReleaseFromGitHub()
	{
		JSONObject result = new JSONObject();
		result.put("_state", "error");	//默认失败（网络异常/HTTP 非 200/解析异常）
		Log.info("fetchLatestUpgradeReleaseFromGitHub() " + GITHUB_RELEASES_API);
		HttpURLConnection conn = null;
		try
		{
			URL url = new URL(GITHUB_RELEASES_API);
			conn = (HttpURLConnection) url.openConnection();
			conn.setConnectTimeout(10000);
			conn.setReadTimeout(10000);
			conn.setRequestProperty("Accept", "application/vnd.github+json");
			conn.setRequestProperty("User-Agent", "DocSystem-Upgrade");	//GitHub API 强制要求 User-Agent
			int code = conn.getResponseCode();
			if(code != 200)
			{
				Log.info("fetchLatestUpgradeReleaseFromGitHub() HTTP " + code);
				//匿名限流（60 次/h/IP）是独立失败形态，提示语与网络不通区分
				if(code == 403 || code == 429)
				{
					result.put("_rateLimited", true);
				}
				return result;
			}

			ByteArrayOutputStream baos = new ByteArrayOutputStream();
			InputStream is = conn.getInputStream();
			byte[] buffer = new byte[8 * 1024];
			int n;
			while((n = is.read(buffer)) != -1)
			{
				baos.write(buffer, 0, n);
			}
			is.close();

			JSONArray releases = JSON.parseArray(baos.toString("UTF-8"));
			for(int i = 0; i < releases.size(); i++)
			{
				JSONObject r = releases.getJSONObject(i);
				if(r.getBooleanValue("draft"))
				{
					continue;
				}
				String tag = r.getString("tag_name");
				String version = parseReleaseVersion(tag);
				if(version == null)
				{
					continue;	//版本号不合法的 release 不作为升级目标
				}
				JSONObject asset = findUpgradeWarAsset(r.getJSONArray("assets"));
				if(asset == null)
				{
					continue;	//无 war 资产（如仅源码包）的 release 不可升级，看下一个
				}
				//release 正文/发布时间/release 页面（前端按键悬停面板用）
				String notes = stripReleaseNotes(r.getString("body"));
				if(notes != null)
				{
					result.put("notes", notes);
				}
				String createdAt = r.getString("created_at");
				if(createdAt != null && createdAt.length() >= 10)
				{
					result.put("pubDate", createdAt.substring(0, 10));
				}
				result.put("releasePage", GITHUB_RELEASES_PAGE + "/tag/" + URLEncoder.encode(r.getString("tag_name"), "UTF-8"));
				result.put("_state", "found");
				result.put("version", version);
				result.put("assetName", asset.getString("name"));
				result.put("downloadUrl", asset.getString("browser_download_url"));
				result.put("size", asset.getLong("size"));
				Log.info("fetchLatestUpgradeReleaseFromGitHub() version:" + version + " size:" + asset.getLong("size"));
				return result;
			}
			//近期 release 均无可用 war 资产：视为"无可升级版本"（成功态，避免误报网络错误）
			result.put("_state", "none");
			return result;
		}
		catch(Exception e)
		{
			Log.info("fetchLatestUpgradeReleaseFromGitHub() 异常:" + e.getMessage());
			return result;
		}
		finally
		{
			if(conn != null) conn.disconnect();
		}
	}

	//release 正文转悬停提示用纯文本：截掉"软件下载"节（只留更新说明）、markdown 链接只留文字、限长 600 字
	private static String stripReleaseNotes(String body)
	{
		if(body == null || body.trim().isEmpty())
		{
			return null;
		}
		String text = body.split("\\n\\s*[一二三四五六七八九十]+、\\s*软件下载")[0].trim();
		text = text.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1");	//[微云](url) → 微云
		text = text.trim();
		if(text.isEmpty())
		{
			return null;
		}
		if(text.length() > 600)
		{
			text = text.substring(0, 600) + "...";
		}
		return text;
	}

	//在 release 资产里找 war 包：DocSystem.war（不区分大小写），回退 DocSystem-C.war
	private static JSONObject findUpgradeWarAsset(JSONArray assets)
	{
		if(assets == null)
		{
			return null;
		}
		JSONObject fallback = null;
		for(int i = 0; i < assets.size(); i++)
		{
			JSONObject asset = assets.getJSONObject(i);
			String name = asset.getString("name");
			if("DocSystem.war".equalsIgnoreCase(name))
			{
				return asset;
			}
			if("DocSystem-C.war".equalsIgnoreCase(name))
			{
				fallback = asset;
			}
		}
		return fallback;
	}

	private static String formatUpgradeSize(long bytes)
	{
		if(bytes < 0)
		{
			return "?";
		}
		return String.format("%.1fMB", bytes / 1024.0 / 1024.0);
	}

	/**************** queryLongTermTask ******************/
	@RequestMapping("/queryLongTermTask.do")
	public void queryLongTermTask(
			String taskId, 
			HttpServletResponse response,HttpServletRequest request,HttpSession session)
	{
		Log.infoHead("************** queryLongTermTask.do ****************");
		Log.info("queryLongTermTask taskId:" + taskId);
		
		ReturnAjax rt = new ReturnAjax();
		LongTermTask task = getLongTermTaskById(taskId);
		if(task == null)
		{
			//可能任务已被取消或者超时删除
			rt.setError("LongTermTask [" + taskId + "] 不存在");
			writeJson(rt, response);			
			return;
		}
		
		Log.debug("queryLongTermTask() status:" + task.status + " info:" + task.info);
		switch(task.status)
		{
		case 200:	//成功
			//延时删除下载压缩任务
			rt.setMsgInfo(task.info);
			addDelayTaskForLongTermTaskDelete(task.id, 120L);	//2分钟后删除
			break;
		case -1: 	//失败
			rt.setError(task.info);
			addDelayTaskForLongTermTaskDelete(task.id, 120L);	//2分钟后删除
			break;
		default:
			//任务未结束
			break;
		}

		rt.setData(task);
		writeJson(rt, response);			
	}
	
	/**************** stopLongTermTask ******************/
	@RequestMapping("/stopLongTermTask.do")
	public void stopLongTermTask(
			String taskId, 
			HttpServletResponse response,HttpServletRequest request,HttpSession session)
	{
		Log.infoHead("************** stopLongTermTask.do ****************");
		Log.info("stopLongTermTask taskId:" + taskId);
		
		ReturnAjax rt = new ReturnAjax();
		LongTermTask task = getLongTermTaskById(taskId);
		if(task == null)
		{
			//可能任务已被取消或者超时删除
			rt.setError("LongTermTask [" + taskId + "] 不存在");
			writeJson(rt, response);			
			return;
		}
		
		//Stop longTerm Task
		
		task.stopFlag = true;
		rt.setData(task);
		writeJson(rt, response);			
	}
	
	public void addDelayTaskForLongTermTaskDelete(String taskId, Long deleteDelayTime) {
		if(deleteDelayTime == null)
		{
			Log.info("addDelayTaskForLongTermTaskDelete() delayTime is null");			
			return;
		}
		Log.info("addDelayTaskForLongTermTaskDelete() delayTime:" + deleteDelayTime + " 秒后开始删除查询任务！" );		
		
		long curTime = new Date().getTime();
        Log.info("addDelayTaskForLongTermTaskDelete() curTime:" + curTime);        
		
		ScheduledExecutorService executor = Executors.newScheduledThreadPool(1);
        executor.schedule(
        		new Runnable() {
                    @Override
                    public void run() {
                        try {
	                        Log.info("******** LongTermTaskDeleteDelayTask *****");
	                        longTermTaskHashMap.remove(taskId);
                        } catch(Exception e) {
	                		Log.info("******** LongTermTaskDeleteDelayTask 查询任务 [" + taskId + "] 删除异常\n");		                        
                        	Log.info(e);                        	
                        }                        
                    }
                },
                deleteDelayTime,
                TimeUnit.SECONDS);
	}
	
	private LongTermTask getLongTermTaskById(String taskId) {
		return longTermTaskHashMap.get(taskId);
	}
	
	@RequestMapping("/restartServer.do")
	public void restartServer(String authCode,
			HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception
	{
		Log.infoHead("****************** restartServer.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = superAdminAccessCheck(authCode, "docSysInit", session, rt);
		if(accessUser == null)		
		{
			writeJson(rt, response);			
			return;
		}		
		
		if(createMonitorTrigger("restart") == false)
		{
			Log.debug("restartServer() 创建重启任务失败");
			docSysErrorLog("重启任务创建失败!", rt);
			writeJson(rt, response);
			return;
		}
		
		writeJson(rt, response);
	}
	/********** 获取用户列表 ***************/
	@RequestMapping("/getUserList.do")
	public void getUserList(String userName, Integer pageIndex, Integer pageSize, 
			String sortField, String sortOrder,
			HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getUserList.do ***********************");

		Log.debug("getUserList() searchWord:" + userName + " pageIndex:" + pageIndex + " pageSize:" + pageSize + " sort:" + sortField + " " + sortOrder);
		ReturnAjax rt = new ReturnAjax();
		User accessUser = adminAccessCheck(null, null, session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);			
			return;
		}
		
		User user = null;
		if(userName != null && !userName.isEmpty())
		{
			user = new User();
			user.setName(userName);
			user.setRealName(userName);
			user.setNickName(userName);
			user.setEmail(userName);
			user.setTel(userName);
		}
		
		//List <User> UserList = userService.geAllUsers();
		QueryResult queryResult = new QueryResult();
		List <User> UserList = getUserListOnPage(user, pageIndex, pageSize, sortField, sortOrder, queryResult);
		
		//TODO: 获取用户可访问网络配置
		for(User tempUser : UserList)
		{
			tempUser.networkSettings = getUserNetworkSettings(tempUser.getId());
		}
		
		rt.setData(UserList);
		rt.setDataEx(queryResult.total);
		writeJson(rt, response);
	}
	

	@RequestMapping("/getDataRootCandidates.do")
	public void getDataRootCandidates(HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getDataRootCandidates.do ***********************");
		ReturnAjax rt = new ReturnAjax();
		if(dataRootAccessCheck(session, rt) == false)
		{
			writeJson(rt, response);
			return;
		}

		JSONObject data = DataRootService.getCandidates(OSType, DataRootService.getCurrentPaths());
		rt.setData(data);
		writeJson(rt, response);
	}

	@RequestMapping("/validateDataRoot.do")
	public void validateDataRoot(String dataRoot, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** validateDataRoot.do ***********************");
		Log.info("validateDataRoot dataRoot:" + dataRoot);
		ReturnAjax rt = new ReturnAjax();
		if(dataRootAccessCheck(session, rt) == false)
		{
			writeJson(rt, response);
			return;
		}

		JSONObject result = DataRootService.validateRoot(dataRoot, OSType, docSysWebPath, true);
		rt.setData(result);
		writeJson(rt, response);
	}

	private boolean dataRootAccessCheck(HttpSession session, ReturnAjax rt)
	{
		//首次初始化时还没有超级管理员；初始化完成后只允许超管查看，避免匿名扫描目录
		if(isFirstAdminUserExists() == false)
		{
			return true;
		}
		User login = (User) session.getAttribute("login_user");
		if(login != null && login.getType() != null && login.getType() >= 2)
		{
			return true;
		}
		docSysErrorLog("系统已初始化，只有超级管理员可以查看数据目录", rt);
		return false;
	}

	//首启数据恢复互斥锁（防止并发重复触发恢复）
	private static final java.util.concurrent.atomic.AtomicBoolean systemDataRestoring = new java.util.concurrent.atomic.AtomicBoolean(false);

	/********** 首启恢复：获取可恢复的数据备份列表 ***************/
	@RequestMapping("/getRestoreCandidates.do")
	public void getRestoreCandidates(HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getRestoreCandidates.do ***********************");
		ReturnAjax rt = new ReturnAjax();
		if(dataRootAccessCheck(session, rt) == false)
		{
			writeJson(rt, response);
			return;
		}

		JSONObject data = DataRootService.getRestoreCandidates(OSType, DataRootService.getCurrentPaths());
		rt.setData(data);
		writeJson(rt, response);
	}

	/********** 首启恢复：从指定数据备份恢复系统数据 ***************/
	@RequestMapping("/restoreSystemData.do")
	public void restoreSystemData(String dataRoot, String backupDir, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** restoreSystemData.do ***********************");
		Log.info("restoreSystemData dataRoot:" + dataRoot + " backupDir:" + backupDir);
		ReturnAjax rt = new ReturnAjax();

		//系统已初始化（已有超管）后禁止恢复（防止登录用户清库），仅首启窗口内与 addFirstAdminUser 同级开放
		if(isFirstAdminUserExists() == true)
		{
			docSysErrorLog("系统管理员已存在，禁止恢复系统数据！", rt);
			writeJson(rt, response);
			return;
		}

		//集群部署共享数据库，禁止单点恢复
		if(redisEn)
		{
			docSysErrorLog("集群部署模式下禁止恢复系统数据！", rt);
			writeJson(rt, response);
			return;
		}

		if(dataRoot == null || dataRoot.trim().isEmpty() || backupDir == null || backupDir.trim().isEmpty())
		{
			docSysErrorLog("数据根目录或备份目录不能为空！", rt);
			writeJson(rt, response);
			return;
		}

		if(systemDataRestoring.compareAndSet(false, true) == false)
		{
			docSysErrorLog("系统数据恢复正在进行中，请稍候！", rt);
			writeJson(rt, response);
			return;
		}

		try
		{
			restoreSystemDataEx(dataRoot.trim(), backupDir.trim(), request, rt);
		}
		finally
		{
			systemDataRestoring.set(false);
		}
		writeJson(rt, response);
	}

	//恢复流程：校验 → 数据根目录配置写入 docSys.ini 用户配置 → 建库(如缺) → 清库重建表结构并导入 JSON 备份 → docSysInit(true) 应用配置并完成初始化
	private void restoreSystemDataEx(String dataRoot, String backupDir, HttpServletRequest request, ReturnAjax rt)
	{
		//1. 校验数据根目录与备份目录（backupDir 必须位于 dataRoot 的 DBBackup 下且 docsystem_data.json 有效）
		JSONObject validation = DataRootService.validateRoot(dataRoot, OSType, docSysWebPath, true);
		if(validation.getBooleanValue("valid") == false)
		{
			String error = validation.getString("error");
			docSysErrorLog(error == null || error.isEmpty() ? "数据根目录校验失败！" : error, rt);
			return;
		}
		String root = validation.getString("root");
		JSONObject backup = DataRootService.findRestoreBackup(root, backupDir, OSType);
		if(backup == null)
		{
			docSysErrorLog("备份不存在或不可用：" + backupDir, rt);
			return;
		}

		//二次确认：防止校验期间系统已被并发初始化
		if(isFirstAdminUserExists() == true)
		{
			docSysErrorLog("系统管理员已存在，禁止恢复系统数据！", rt);
			return;
		}

		//2. 数据库不存在则建库（覆盖 sqlite DB 文件被删的场景）
		if(testDB(DB_TYPE, DB_URL, DB_USER, DB_PASS) == false)
		{
			String dbName = getDBNameFromUrl(DB_TYPE, DB_URL);
			createDB(DB_TYPE, dbName, DB_URL, DB_USER, DB_PASS);
		}

		//3. 清库重建当前版本表结构并导入 JSON 备份（docsystem_data.json 为对象级序列化，跨数据库类型安全）
		//   此阶段不写任何配置，失败仅清库回滚，保证零副作用
		String backupPath = root + DataRootService.DIR_REPOS + "/" + DataRootService.DIR_BACKUP + "/" + backupDir + "/";
		if(restoreDatabaseFromJson(backupPath) == false || isFirstAdminUserExists() == false)
		{
			//失败回滚：清库回空表结构，保证"全新启动"选项仍可用（配置未动）
			rebuildDBSchema(DB_TYPE, DB_URL, DB_USER, DB_PASS);
			docSysErrorLog("恢复失败：备份数据导入异常或备份不完整，请更换备份重试或选择全新启动", rt);
			return;
		}

		//4. 数据已恢复成功，应用数据根目录配置：当前配置已指向该备份所在根时
		//   （典型如旧版布局 C:/DocSysReposes 直挂盘符、重装后配置仍保留原路径），不改写配置、保持原布局；
		//   否则写入 docSys.ini 用户配置副本（不直接改 WEB-INF/classes，由 docSysInit(true) 在启动初始化中统一应用）
		if(DataRootService.isCurrentDataRoot(root, OSType) == false)
		{
			if(applyDataRootToUserConfig(validation, rt) == false)
			{
				docSysErrorLog("数据已恢复，但数据根目录配置保存失败，请检查 " + docSysIniPath + " 目录权限", rt);
				return;
			}
		}
		else
		{
			Log.info("restoreSystemData() 当前配置已指向备份所在数据根，跳过配置改写 root:" + root);
		}

		//5. 走启动初始化：应用 docSys.ini 配置并完成全部初始化（数据路径/定时任务/Agent），无需重启
		String ret = docSysInit(true);
		if("ok".equals(ret) == false)
		{
			//数据已恢复成功（超管已存在），初始化异常仅提示不回滚
			docSysErrorLog("数据已恢复，但系统初始化异常：" + ret, rt);
			return;
		}
		docSysIniState = 0;

		Log.info("restoreSystemData() 系统数据恢复成功 root:" + root + " backupDir:" + backupDir);
		addSystemLog(request, systemUser, "restoreSystemData", "restoreSystemData", "恢复系统数据", null, "成功", null, null, null, "从 " + backupPath + " 恢复系统数据成功");
		rt.setMsgInfo("系统数据恢复成功！");
	}

	//清库重建当前版本表结构并导入 JSON 备份
	private boolean restoreDatabaseFromJson(String backupPath)
	{
		if(rebuildDBSchema(DB_TYPE, DB_URL, DB_USER, DB_PASS) == false)
		{
			Log.info("restoreSystemData() rebuildDBSchema failed");
			return false;
		}

		List<Integer> importTabList = new ArrayList<Integer>();
		for(int i=0; i<DBTabNameMap.length; i++)
		{
			importTabList.add(i);
		}

		try
		{
			return importDatabaseFromJsonFile(importTabList, backupPath, DataRootService.BACKUP_NAME + ".json", DB_TYPE, DB_URL, DB_USER, DB_PASS);
		}
		catch(Exception e)
		{
			Log.info("restoreSystemData() importDatabaseFromJsonFile failed: " + e.getMessage());
			Log.info(e);
			return false;
		}
	}

	//将数据根目录配置写入 docSys.ini 用户配置副本（docSysIniPath/docSysConfig.properties），
	//供 docSysInit 在启动初始化时拷贝应用；恢复流程不在会话中直接修改 WEB-INF/classes 下的配置
	private boolean applyDataRootToUserConfig(JSONObject validation, ReturnAjax rt)
	{
		String root = validation.getString("root");
		JSONObject paths = validation.getJSONObject("paths");
		if(root == null || root.isEmpty() || paths == null)
		{
			rt.setError("数据根目录信息不完整！");
			return false;
		}

		for(String key : paths.keySet())
		{
			String path = paths.getString(key);
			File dir = new File(path);
			if(dir.exists())
			{
				if(dir.isDirectory() == false)
				{
					rt.setError("数据目录不是文件夹：" + path);
					return false;
				}
			}
			else if(dir.mkdirs() == false)
			{
				rt.setError("创建数据目录失败：" + path);
				return false;
			}
		}

		if(checkAndAddDocSysIniDir())
		{
			rt.setError("系统初始化目录创建失败！");
			return false;
		}

		//以应用当前配置为底稿生成用户配置副本（docSys.ini），写入数据根目录配置
		String docSystemConfigPath = docSysWebPath + "WEB-INF/classes/";
		String userDocSystemConfigPath = docSysIniPath;
		String configFileName = "docSysConfig.properties";
		if(FileUtil.copyFile(docSystemConfigPath + configFileName, userDocSystemConfigPath + configFileName, true) == false)
		{
			rt.setError("创建用户配置文件失败！");
			return false;
		}
		if(ReadProperties.setValue(userDocSystemConfigPath + configFileName, DataRootService.KEY_DATA_ROOT, root) == false)
		{
			rt.setError("保存数据根目录失败！");
			return false;
		}
		for(String key : paths.keySet())
		{
			if(ReadProperties.setValue(userDocSystemConfigPath + configFileName, key, paths.getString(key)) == false)
			{
				rt.setError("保存数据目录配置失败：" + key);
				return false;
			}
		}
		return true;
	}

	@RequestMapping(value="addFirstAdminUser")
	public void addFirstAdminUser(User user, String dataRoot, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** addFirstAdminUser.do ***********************");

		Log.debug("addFirstAdminUser");
		ReturnAjax rt = new ReturnAjax();
		
		//查询系统中是否存在超级管理员
		if(isFirstAdminUserExists() == true)
		{
			docSysErrorLog("系统管理员已存在!", rt);
			writeJson(rt, response);	
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		String name = user.getName();
		if(name == null || "".equals(name))
		{
			docSysErrorLog("用户名不能为空！", rt);
			writeJson(rt, response);	
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		String pwd = user.getPwd();
		if(pwd == null || "".equals(pwd))
		{
			docSysErrorLog("密码不能为空！", rt);
			writeJson(rt, response);	
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		if(userCheck(user, true, true, rt) == false)
		{
			Log.debug("用户检查失败!");			
			writeJson(rt, response);
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;			
		}
		
		String dataRootToUse = dataRoot;
		if(dataRootToUse == null || dataRootToUse.trim().isEmpty())
		{
			//兼容旧缓存页面：未传 dataRoot 时由服务端自动选推荐根
			JSONObject scan = DataRootService.getCandidates(OSType, DataRootService.getCurrentPaths());
			dataRootToUse = scan.getString("recommended");
		}
		if(dataRootToUse == null || dataRootToUse.trim().isEmpty())
		{
			docSysErrorLog("无法自动选择数据根目录，请刷新页面重新选择！", rt);
			writeJson(rt, response);
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));
			return;
		}
		JSONObject dataRootCheck = DataRootService.validateRoot(dataRootToUse, OSType, docSysWebPath, true);
		if(dataRootCheck.getBooleanValue("valid") == false)
		{
			String error = dataRootCheck.getString("error");
			docSysErrorLog(error == null || error.isEmpty() ? "数据根目录校验失败！" : error, rt);
			writeJson(rt, response);
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));
			return;
		}
		if(applyDataRoot(dataRootCheck, rt) == false)
		{
			writeJson(rt, response);
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));
			return;
		}
		
		user.setCreateType(UserCreateType_FirstUser);	//用户为首次添加
		user.setType(2); //系统管理员
		//set createTime
		SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");//设置日期格式
		String createTime = df.format(new Date());// new Date()为获取当前系统时间
		user.setCreateTime(createTime);	//设置创建时间

		if(userService.addUser(user) == 0)
		{
			docSysErrorLog("Failed to add new User in DB", rt);
			writeJson(rt, response);
			addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		//insertSelective 不回填自增ID，补查新用户ID（默认仓库的 OWNER 与授权记录依赖它）
		User qUser = new User();
		qUser.setName(user.getName());
		qUser.setType(2);
		List<User> newUserList = userService.getUserListByUserInfo(qUser);
		if(newUserList != null && newUserList.size() > 0)
		{
			user.setId(newUserList.get(0).getId());
		}
		
		//首次启动：自动创建系统默认仓库（我的桌面/我的下载），失败不影响首启
		createDefaultReposForFirstUser(user, request);
		
		writeJson(rt, response);	
		addSystemLog(request, systemUser, "addFirstAdminUser", "addFirstAdminUser", "新增系统管理员", null, "成功", null, null, null, buildSystemLogDetailContent(rt));				
		return;
	}

	//首次启动时为首个超管创建系统默认仓库：
	//ID1 我的桌面 / ID2 我的下载（REAL_DOC_PATH 指向当前用户桌面/下载目录，全平台探测，探测失败跳过）
	//协同编辑服务仓库不再预建（第三方在线编辑首次使用时懒创建，消除ID1预留；已部署系统按名称识别旧仓库）
	private void createDefaultReposForFirstUser(User user, HttpServletRequest request)
	{
		//幂等防御：仅全新系统（repos 表为空）才创建，防止升级或异常场景误触发
		List<Repos> reposList = reposService.getAllReposList();
		if(reposList != null && reposList.size() > 0)
		{
			Log.info("createDefaultReposForFirstUser() 检测到已有仓库，跳过默认仓库创建");
			return;
		}

		String desktopDir = DataRootService.getUserStandardDir("Desktop", OSType);
		if(desktopDir != null)
		{
			addDefaultSystemRepos(2, "我的桌面", desktopDir, user, request);
		}
		else
		{
			logDefaultReposSkip("我的桌面", "未探测到可用的桌面目录", user, request);
		}
		
		String downloadsDir = DataRootService.getUserStandardDir("Downloads", OSType);
		if(downloadsDir != null)
		{
			addDefaultSystemRepos(3, "我的下载", downloadsDir, user, request);
		}
		else
		{
			logDefaultReposSkip("我的下载", "未探测到可用的下载目录", user, request);
		}
	}
	
	//创建系统默认仓库（显式固定ID，走内部流程复用 addRepos 的初始化步骤，不经 addRepos HTTP 接口的权限检查）
	private void addDefaultSystemRepos(int reposId, String name, String realDocPath, User user, HttpServletRequest request)
	{
		ReturnAjax rt = new ReturnAjax();
		String logInfo = "默认仓库[" + name + " ID:" + reposId + "]";
		
		Repos repos = new Repos();
		repos.setId(reposId);	//系统仓库显式固定ID（ReposMapper.add 支持指定ID插入）
		repos.setName(name);
		repos.setInfo("系统默认仓库");
		repos.setType(1);	//FSM
		repos.setPath(Path.getDefaultReposRootPath(OSType));
		repos.setRealDocPath(realDocPath);
		repos.setVerCtrl(0);	//不启用版本管理
		repos.setIsRemote(0);
		repos.setVerCtrl1(0);
		repos.setIsRemote1(0);
		repos.setOwner(user.getId());
		repos.setCreateTime(new Date().getTime());
		
		//复用 addRepos 的冲突校验（仓库存储目录/文件存储目录占用检查）
		if(checkReposInfoForAdd(repos, rt) == false)
		{
			logDefaultReposSkip(name, rt.getMsgInfo(), user, request);
			return;
		}
		
		if(reposService.addRepos(repos) == 0)
		{
			logDefaultReposSkip(name, "新增仓库记录失败", user, request);
			return;
		}
		
		//初始化仓库（沿用 addRepos 流程的关键步骤，失败则回滚删除，不影响首启）
		initReposData(repos);
		if(createReposLocalDir(repos, rt) == false)
		{
			deleteRepos(repos);
			logDefaultReposSkip(name, "创建仓库目录失败：" + rt.getMsgInfo(), user, request);
			return;
		}
		setReposHistoryFormat(repos, false);	//设置历史版本使用新格式（MxsDoc自定义格式）
		if(initVerRepos(repos, true, rt) == false || initVerRepos(repos, false, rt) == false)
		{
			deleteRepos(repos);
			logDefaultReposSkip(name, "初始化版本仓库失败：" + rt.getMsgInfo(), user, request);
			return;
		}
		
		//默认关闭全文索引（textSearch.conf 缺失时系统重启会按 enable:1 兜底开启，故必须显式写入关闭配置）
		String textSearchConfig = "{\"enable\":0}";
		FileUtil.saveDocContentToFile(textSearchConfig, Path.getReposTextSearchConfigPath(repos), "textSearch.conf", "UTF-8");
		initReposTextSearchConfig(repos, textSearchConfig);
		
		//我的桌面/我的下载默认开启回收站（回收站位于仓库数据目录，不污染真实目录）
		if(realDocPath != null && realDocPath.isEmpty() == false)
		{
			String recycleBinConfig = "{\"enable\":1}";
			FileUtil.saveDocContentToFile(recycleBinConfig, Path.getReposRecycleBinConfigPath(repos), "recycleBin.conf", "UTF-8");
			initReposRecycleBinConfig(repos, recycleBinConfig);
		}
		
		//初始化版本管理忽略配置
		initReposVersionIgnoreConfig(repos);
		
		//每个仓库都必须有备份/同步任务状态HashMap（无论是否有自动任务）
		reposLocalBackupTaskHashMap.put(repos.getId(), new ConcurrentHashMap<String, BackupTask>());
		reposRemoteBackupTaskHashMap.put(repos.getId(), new ConcurrentHashMap<String, BackupTask>());
		reposSyncupTaskHashMap.put(repos.getId(), new ConcurrentHashMap<Long, GenericTask>());
		
		//将首个超管设为仓库管理员并授予全部权限
		InitReposAuthInfo(repos, user, rt);
		
		Log.info("createDefaultReposForFirstUser() " + logInfo + " 创建成功 realDocPath:" + realDocPath);
		addSystemLog(request, user, "addFirstAdminUser", "addFirstAdminUser", "创建默认仓库", null, "成功", repos, null, null, logInfo + " 创建成功");
	}
	
	private void logDefaultReposSkip(String name, String reason, User user, HttpServletRequest request)
	{
		Log.info("createDefaultReposForFirstUser() 默认仓库[" + name + "] 跳过：" + reason);
		addSystemLog(request, user, "addFirstAdminUser", "addFirstAdminUser", "创建默认仓库", null, "跳过", null, null, null, "默认仓库[" + name + "] 跳过：" + reason);
	}

	private boolean applyDataRoot(JSONObject validation, ReturnAjax rt)
	{
		String root = validation.getString("root");
		JSONObject paths = validation.getJSONObject("paths");
		if(root == null || root.isEmpty() || paths == null)
		{
			rt.setError("数据根目录信息不完整！");
			return false;
		}

		for(String key : paths.keySet())
		{
			String path = paths.getString(key);
			File dir = new File(path);
			if(dir.exists())
			{
				if(dir.isDirectory() == false)
				{
					rt.setError("数据目录不是文件夹：" + path);
					return false;
				}
			}
			else if(dir.mkdirs() == false)
			{
				rt.setError("创建数据目录失败：" + path);
				return false;
			}
		}

		if(checkAndAddDocSysIniDir())
		{
			rt.setError("系统初始化目录创建失败！");
			return false;
		}

		String docSystemConfigPath = docSysWebPath + "WEB-INF/classes/";
		String tmpDocSystemConfigPath = docSysIniPath;
		String configFileName = "docSysConfig.properties";
		if(FileUtil.copyFile(docSystemConfigPath + configFileName, tmpDocSystemConfigPath + configFileName, true) == false)
		{
			rt.setError("创建临时配置文件失败！");
			return false;
		}
		if(ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, DataRootService.KEY_DATA_ROOT, root) == false)
		{
			rt.setError("保存数据根目录失败！");
			return false;
		}
		for(String key : paths.keySet())
		{
			if(ReadProperties.setValue(tmpDocSystemConfigPath + configFileName, key, paths.getString(key)) == false)
			{
				rt.setError("保存数据目录配置失败：" + key);
				return false;
			}
		}
		if(FileUtil.copyFile(tmpDocSystemConfigPath + configFileName, docSystemConfigPath + configFileName, true) == false)
		{
			rt.setError("保存系统配置文件失败！");
			return false;
		}

		initDocSysDataPath();
		if(docSysDataPath == null)
		{
			rt.setError("初始化数据目录失败！");
			return false;
		}
		return true;
	}

	@RequestMapping(value="addUser")
	public void addUser(User user, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** addUser.do ***********************");

		Log.debug("addUser");
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}

		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		String userName = user.getName();
		String pwd = user.getPwd();
		Integer type = user.getType();
		String tel = user.getTel();
		String email = user.getEmail();

		Log.debug("userName:"+userName + " pwd:"+pwd + " tel:" + tel + " email:" + email + "type:" + type);
		
		//检查是否越权设置
		if(type > login_user.getType())
		{
			docSysErrorLog("danger#越权操作！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		//检查用户名是否为空
		if(userName ==null||"".equals(userName))
		{
			docSysErrorLog("danger#账号不能为空！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		if(pwd == null || "".equals(pwd))
		{
			docSysErrorLog("密码不能为空！", rt);
			writeJson(rt, response);	
			addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		if(checkSystemUsersCount(rt) == false)
		{
			writeJson(rt, response);	
			addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;			
		}
		
		if(userCheck(user, true, true, rt) == false)
		{
			Log.debug("用户检查失败!");			
			writeJson(rt, response);
			addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;			
		}
				
		user.setCreateType(UserCreateType_ByAdmin);	//用户为管理员添加
		//set createTime
		SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");//设置日期格式
		String createTime = df.format(new Date());// new Date()为获取当前系统时间
		user.setCreateTime(createTime);	//设置川剧时间

		if(userService.addUser(user) == 0)
		{
			docSysErrorLog("Failed to add new User in DB", rt);
			writeJson(rt, response);

			addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}

		addSystemLog(request, login_user, "addUser", "addUser", "新增用户", null, "成功", null, null, null, buildSystemLogDetailContent(rt));				
		writeJson(rt, response);
		return;
	}

	/**
	 * 用户批量导入：解析客户名单（CSV/XLS/XLSX/WPS ET）→ 列名别名映射 → 逐行复用 addUser 的校验与创建逻辑。
	 *
	 * <p>裁定（2026-10-06，见 {@code devDocs/用户批量导入方案.md} §4）：D1 格式全支持（含 .et）；D2 不支持无表头；
	 * D3 已存在账号**跳过并报告**（不更新）；D4 有密码列用列、否则默认密码 = 账号本身；D5 角色受越权限制；
	 * D6 一步式导入；D7 文件≤5MB、行≤5000；D10 系统日志汇总记一条。</p>
	 *
	 * <p>逐行处理、逐行报告：失败/跳过的行不影响其它行（与系统参数导入语义一致）。</p>
	 */
	@RequestMapping("/importUserList.do")
	public void importUserList(MultipartFile uploadFile, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("****************** importUserList.do ***********************");

		ReturnAjax rt = new ReturnAjax();

		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);
			return;
		}
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);
			return;
		}

		String fileName = (uploadFile == null || uploadFile.getOriginalFilename() == null) ? "" : uploadFile.getOriginalFilename();
		Log.info("importUserList file:" + fileName + " size:" + ((uploadFile == null) ? 0 : uploadFile.getSize()));

		//1. 解析文件（格式/编码/表头/上限，任一不过则整份文件不导入）
		UserListImporter.Result parseResult = UserListImporter.parse(uploadFile);
		if(parseResult.ok == false)
		{
			docSysErrorLog(parseResult.error, rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "importUserList", "importUserList", "批量导入用户", null, "失败", null, null, null,
					"文件[" + fileName + "] 解析失败：" + parseResult.error);
			return;
		}

		Log.info("importUserList format:" + parseResult.table.formatName + " charset:" + parseResult.table.charsetName
				+ " rows:" + parseResult.users.size() + " columns:" + parseResult.mappedColumns);

		//2. 逐行导入
		int total = parseResult.users.size();
		int success = 0;
		int skipped = 0;
		int failed = 0;
		List<Map<String, Object>> errors = new ArrayList<Map<String, Object>>();
		List<Map<String, Object>> skippedRows = new ArrayList<Map<String, Object>>();
		Map<String, Integer> fileNames = new HashMap<String, Integer>();	//文件内重复账号检测（值 = 首次出现的行号）
		boolean licenseLimited = false;
		String limitedMsg = "";

		long startTime = new Date().getTime();

		for(int i = 0; i < parseResult.users.size(); i++)
		{
			UserListImporter.RowUser row = parseResult.users.get(i);

			//2.1 账号不能为空
			if(row.name.isEmpty())
			{
				failed++;
				addImportUserDetail(errors, row, "用户名（账号）不能为空");
				continue;
			}

			//2.2 字段长度（user 表有长度上限，超长会导致入库报错或被静默截断）
			String lenErr = UserListImporter.checkFieldLengths(row);
			if(lenErr != null)
			{
				failed++;
				addImportUserDetail(errors, row, lenErr);
				continue;
			}

			//2.3 角色
			if(row.roleInvalid())
			{
				failed++;
				addImportUserDetail(errors, row, "无法识别的角色「" + row.roleRaw + "」，请使用 普通用户/管理员/超级管理员 或 0/1/2");
				continue;
			}
			Integer userType = (row.type == null) ? UserListImporter.USER_TYPE_NORMAL : row.type;

			//2.4 越权检查（与 addUser 一致：不得创建比自己级别高的用户）
			if(userType.intValue() > login_user.getType().intValue())
			{
				failed++;
				addImportUserDetail(errors, row, "越权操作：您无权创建「" + roleLabel(userType) + "」");
				continue;
			}

			//2.5 文件内重复
			Integer firstRow = fileNames.get(row.name);
			if(firstRow != null)
			{
				failed++;
				addImportUserDetail(errors, row, "文件内账号重复（第 " + firstRow.intValue() + " 行已导入过该账号）");
				continue;
			}

			//2.6 已存在账号：跳过并报告（D3）
			if(isUserNameUsed(row.name) == true)
			{
				skipped++;
				addImportUserDetail(skippedRows, row, "账号已存在，跳过");
				continue;
			}

			//2.7 证书用户数上限（与 addUser 一致；一旦超限，余下行都会失败）
			if(licenseLimited)
			{
				failed++;
				addImportUserDetail(errors, row, limitedMsg);
				continue;
			}
			ReturnAjax licenseRt = new ReturnAjax();
			if(checkSystemUsersCount(licenseRt) == false)
			{
				licenseLimited = true;
				limitedMsg = (licenseRt.getMsgInfo() == null) ? "用户数量已达到上限，请购买商业版证书！" : licenseRt.getMsgInfo();
				failed++;
				addImportUserDetail(errors, row, limitedMsg);
				continue;
			}

			//2.8 组装用户（密码：文件有密码列就用，否则默认 = 账号本身，D4）
			User user = new User();
			user.setName(row.name);
			user.setPwd(MD5.md5(row.pwd.isEmpty() ? row.name : row.pwd));
			if(row.realName.isEmpty() == false) { user.setRealName(row.realName); }
			if(row.nickName.isEmpty() == false) { user.setNickName(row.nickName); }
			if(row.tel.isEmpty() == false) { user.setTel(row.tel); }
			if(row.email.isEmpty() == false) { user.setEmail(row.email); }
			user.setType(userType);

			//2.9 复用 addUser 的校验：手机/邮箱格式与唯一性（userCheck 内部还会再查一次账号唯一性）
			ReturnAjax checkRt = new ReturnAjax();
			if(userCheck(user, true, true, checkRt) == false)
			{
				failed++;
				addImportUserDetail(errors, row, checkRt.getMsgInfo());
				continue;
			}

			//2.10 入库
			user.setCreateType(UserCreateType_ByAdmin);	//与 addUser 一致
			SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
			user.setCreateTime(df.format(new Date()));
			if(userService.addUser(user) == 0)
			{
				failed++;
				addImportUserDetail(errors, row, "写入数据库失败");
				continue;
			}

			fileNames.put(row.name, Integer.valueOf(row.rowNumber));
			success++;
		}

		//3. 结果报告
		Map<String, Object> data = new HashMap<String, Object>();
		data.put("total", Integer.valueOf(total));
		data.put("success", Integer.valueOf(success));
		data.put("skipped", Integer.valueOf(skipped));
		data.put("failed", Integer.valueOf(failed));
		data.put("errors", errors);
		data.put("skippedRows", skippedRows);
		data.put("errorsTruncated", Boolean.valueOf(failed > errors.size()));		//明细超上限时只给了前 N 条
		data.put("skippedTruncated", Boolean.valueOf(skipped > skippedRows.size()));
		data.put("format", parseResult.table.formatName);
		data.put("charset", parseResult.table.charsetName);
		data.put("mappedColumns", parseResult.mappedColumns);
		data.put("cost", (new Date().getTime() - startTime) + "ms");
		rt.setData(data);
		writeJson(rt, response);

		//4. 系统日志汇总记一条（D10）
		String logResult = (failed == 0) ? "成功" : "失败";
		String logContent = "文件[" + fileName + "] 共" + total + "行：成功" + success + "，跳过" + skipped + "，失败" + failed
				+ "，格式[" + parseResult.table.formatName + "/" + parseResult.table.charsetName + "]"
				+ "，已识别列[" + parseResult.mappedColumns + "]"
				+ (licenseLimited ? "，因用户数上限中断" : "");
		addSystemLog(request, login_user, "importUserList", "importUserList", "批量导入用户", null, logResult, null, null, null, logContent);
		return;
	}

	/** 导入结果明细（行号/账号/原因）；超过上限只保留前面的，由调用方用 xxxTruncated 标记 */
	private void addImportUserDetail(List<Map<String, Object>> list, UserListImporter.RowUser row, String reason)
	{
		if(list.size() >= UserListImporter.MAX_DETAIL_ROWS)
		{
			return;
		}
		Map<String, Object> item = new HashMap<String, Object>();
		item.put("row", Integer.valueOf(row.rowNumber));
		item.put("name", row.name);
		item.put("reason", (reason == null) ? "" : reason);
		list.add(item);
	}

	/** 角色数字 → 展示名（报错提示用） */
	private static String roleLabel(Integer type)
	{
		if(type == null) { return "普通用户"; }
		switch(type.intValue())
		{
		case 0: return "普通用户";
		case 1: return "管理员";
		case 2: return "超级管理员";
		default: return "未知角色(" + type + ")";
		}
	}

	/** 下载用户导入模板（CSV，UTF-8 + BOM，中文列头 + 示例行，D8）；内容由 UserListImporter 统一生成，避免与别名表漂移 */
	@RequestMapping("/downloadUserImportTemplate.do")
	public void downloadUserImportTemplate(HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("****************** downloadUserImportTemplate.do ***********************");

		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null || login_user.getType() < 1)
		{
			docSysErrorLog("用户未登录或无权限！", response);
			return;
		}

		OutputStream out = null;
		try {
			byte[] bytes = UserListImporter.buildTemplateCsv().getBytes("UTF-8");

			response.reset();
			response.setContentType("text/csv;charset=UTF-8");
			response.setHeader("Content-Disposition", "attachment; filename=\"userImportTemplate.csv\"");
			response.setHeader("Cache-Control", "no-cache, must-revalidate");
			response.setContentLength(bytes.length);

			out = response.getOutputStream();
			out.write(bytes);
			out.flush();
		} catch (Exception e) {
			Log.info("downloadUserImportTemplate() 异常: " + e.getMessage());
		}
	}

	@RequestMapping(value="editUser")
	public void editUser(User user, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** editUser.do ***********************");

		Log.printObject("editUser inputUser:", user);
		
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		Log.printObject("editUser login_user:", login_user);
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		Integer userId = user.getId();
		if(userId == null)
		{
			docSysErrorLog("用户ID不能为空", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		String userName = user.getName();
		Integer type = user.getType();
		String pwd = user.getPwd();
		
		Log.debug("userId:" + userId + " userName:"+userName + "type:" + type  + " pwd:" + pwd);
		
		//检查是否越权设置
		if(login_user.getType() < type)
		{
			docSysErrorLog("越权操作：您无权设置该用户等级！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		//get userInfo
		User tempUser  = userService.getUser(userId);
		if(tempUser == null)
		{
			docSysErrorLog("用户不存在！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;	
		}
		
		//注意：两个Integer类型==是地址比较
		//但Integer把-128到127（可调）的整数都提前实例化了， 所以你不管创建多少个这个范围内的Integer都是同一个对象。
		//所以在数字大于127时用==会出现逻辑错误问题
		if(userId.equals(login_user.getId()) == false)
		{
			//不得修改同级别或高级别用户的信息
			if(login_user.getType() < tempUser.getType())
			{
				docSysErrorLog("越权操作：您无权修改高级别用户的设置！", rt);
				writeJson(rt, response);
				addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
				return;			
			}

			if(login_user.getType().equals(tempUser.getType()))
			{
				if(login_user.getId() != 0)	//系统第一个管理员用户拥有最高级权限，可以修改其他超级管理员信息
				{
					docSysErrorLog("越权操作：您无权修改同级别用户的设置！", rt);
					writeJson(rt, response);
					addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
					return;
				}
			}
		}
		
		//检查用户名是否有改动
		if(user.getName() != null)
		{
			if(tempUser.getName() != null && user.getName().equals(tempUser.getName()))
			{
				user.setName(null);
			}
		}
			
		//检查Tel是否改动
		if(user.getTel() != null)
		{
			if(tempUser.getTel() != null && user.getTel().equals(tempUser.getTel()))
			{
				user.setTel(null);
			}
		}

		//检查Email是否改动
		if(user.getEmail() != null)
		{
			if(tempUser.getEmail() != null && user.getEmail().equals(tempUser.getEmail()))
			{
				user.setEmail(null);
			}
		}
		
		if(userEditCheck(user, rt) == false)
		{
			Log.debug("用户检查失败!");			
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;			
		}
		
		if(userService.editUser(user) == 0)
		{
			docSysErrorLog("更新数据库失败", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "editUser", "editUser", "修改用户信息", null, "成功", null, null, null, buildSystemLogDetailContent(rt));				
		return;
	}
	
	@RequestMapping(value="resetPwd")
	public void resetPwd(User user, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("****************** resetPwd.do ***********************");

		Log.debug("resetPwd");
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 2)
		{
			docSysErrorLog("您无权进行此操作！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "resetPwd", "resetPwd", "重置用户密码", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;			
		}
		
		Integer userId = user.getId();
		String pwd = user.getPwd();
		
		Log.debug("userId:" +userId + " pwd:" + pwd);
	
		if(userId == null)
		{
			docSysErrorLog("用户ID不能为空", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "resetPwd", "resetPwd", "重置用户密码", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		//不得修改同级别或高级别用户的密码
		if(!userId.equals(login_user.getId()))
		{
			User tempUser  = userService.getUser(userId);
			if(tempUser.getType() > login_user.getType())
			{
				docSysErrorLog("越权操作：您无权修改高级别用户的密码！", rt);
				writeJson(rt, response);
				addSystemLog(request, login_user, "resetPwd", "resetPwd", "重置用户密码", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
				return;			
			}
			
			if(tempUser.getType().equals(login_user.getType()))
			{
				if(login_user.getId() != 0)	//系统第一个管理员用户拥有最高级权限，可以重置其他超级管理员密码
				{
					docSysErrorLog("越权操作：您无权修改同级别用户的密码！", rt);
					writeJson(rt, response);
					addSystemLog(request, login_user, "resetPwd", "resetPwd", "重置用户密码", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
					return;			
				}
			}
		}	
				
		
		if(userService.editUser(user) == 0)
		{
			docSysErrorLog("更新数据库失败", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "resetPwd", "resetPwd", "重置用户密码", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "resetPwd", "resetPwd", "重置用户密码", null, "成功", null, null, null, buildSystemLogDetailContent(rt));				
		return;
	}
	
	@RequestMapping(value="editUserNetworkSettings")
	public void editUserNetworkSettings(Integer userId, String userName, String networkSettings, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("****************** editUserNetworkSettings.do ***********************");
		
		Log.debug("editUserNetworkSettings");
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 2)
		{
			docSysErrorLog("您无权进行此操作！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUserNetworkSettings", "editUserNetworkSettings", "修改用户网络设置", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;			
		}
		
		Log.debug("userId:" + userId + " userName:"+userName + " networkSettings:" + networkSettings);
		
		if(userId == null)
		{
			docSysErrorLog("用户ID不能为空", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUserNetworkSettings", "editUserNetworkSettings", "修改用户网络设置", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;
		}		
		
		if(updateUserNetworkSettings(userId, networkSettings) == false)
		{
			docSysErrorLog("更新配置失败", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editUserNetworkSettings", "editUserNetworkSettings", "修改用户网络设置", null, "失败", null, null, null, buildSystemLogDetailContent(rt));				
			return;			
		}
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "editUserNetworkSettings", "editUserNetworkSettings", "修改用户网络设置", null, "成功", null, null, null, buildSystemLogDetailContent(rt));				
		return;
	}

	@RequestMapping(value="delUser")
	public void delUser(Integer userId, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("****************** delUser.do ***********************");

		Log.debug("delUser " + userId);
		
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(login_user.getType() < 2)
		{
			docSysErrorLog("您无权进行此操作！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;			
		}
		
		if(userId == null)
		{
			docSysErrorLog("用户ID不能为空", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(!userId.equals(login_user.getId()))
		{
			//不得删除同级别或高级别用户
			User tempUser  = userService.getUser(userId);
			if(tempUser == null)
			{
				docSysErrorLog("用户不存在！", rt);
				writeJson(rt, response);
				addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
				return;	
			}

			if(tempUser.getType() > login_user.getType())
			{
				docSysErrorLog("越权操作：您无权删除高级别用户！", rt);
				writeJson(rt, response);
				addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
				return;			
			}
	
			if(tempUser.getType().equals(login_user.getType()))
			{
				if(login_user.getId() != 0)	//系统第一个管理员用户拥有最高级权限，可以删除其他超级管理员
				{
					docSysErrorLog("越权操作：您无权删除同级别用户！", rt);
					writeJson(rt, response);
					addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
					return;			
				}
			}		
		}
		
		if(userService.delUser(userId) == 0)
		{
			docSysErrorLog("更新数据库失败", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;		
		}
		
		//Delete all related ReposAuth \ DocAuth \GroupMember Infos
		DocAuth docAuth = new DocAuth();
		docAuth.setUserId(userId);
		reposService.deleteDocAuthSelective(docAuth);
		ReposAuth reposAuth = new ReposAuth();
		reposAuth.setUserId(userId);
		reposService.deleteReposAuthSelective(reposAuth);
		GroupMember groupMember = new GroupMember();
		groupMember.setUserId(userId);
		userService.deleteGroupMemberSelective(groupMember);
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "delUser", "delUser", "删除用户", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		return;		
	}
	
	/********** 获取仓库列表 ***************/
	@RequestMapping("/getReposList.do")
	public void getReposList(HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getReposList.do ***********************");

		Log.debug("getReposList()");
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		List <Repos> list = getAllReposes();
		
		//Set isTextSearchEnabled and remoteStorageConfig which will be used for editRepos
		if(list != null)
		{
			for(int i=0; i<list.size(); i++)
			{
				Repos repos = list.get(i);
				repos = getReposEx(repos);
			}
		}
		
		rt.setData(list);
		writeJson(rt, response);
	}

	private List<Repos> getAllReposes() {
		List <Repos> list = userService.geAllReposes();
		return list;
	}
	
	/********** 获取系统所有用户 ：前台用于给repos添加访问用户，返回的结果实际上是reposMember列表***************/
	@RequestMapping("/getReposAllUsers.do")
	public void getReposAllUsers(String searchWord, Integer reposId,HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getReposAllUsers.do ***********************");
		
		Log.debug("getReposAllUsers reposId: " + reposId);
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		
		User user = null;
		if(searchWord != null && !searchWord.isEmpty())
		{
			user = new User();
			user.setName(searchWord);
			user.setRealName(searchWord);
			user.setNickName(searchWord);
			user.setEmail(searchWord);
			user.setTel(searchWord);
		}
		
		List<ReposMember> UserList = null;
		if(user == null)
		{
			UserList = userService.getReposAllUsers(reposId);
		}
		else
		{
			HashMap<String, String> param = buildQueryParamForObj(user, null, null);
			addUserSearchLikeParam(param, user);	//把关键字包装成 %关键字%，支持用户名/名字/昵称/邮箱/手机多字段模糊搜索
			param.put("reposId", reposId+"");
			UserList = userService.queryReposMemberWithParamLike(param);
		}
		Log.printObject("UserList:",UserList);
				
		rt.setData(UserList);
		writeJson(rt, response);
	}
	
	/********** 获取用户组列表 ***************/
	@RequestMapping("/getGroupList.do")
	public void getGroupList(String userName, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getGroupList.do ***********************");
		
		Log.debug("getGroupList() userName:" + userName);
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		//获取All Groups		
		List <UserGroup> GroupList = null;
		if(userName == null || userName.isEmpty())
		{
			GroupList = getAllGroups();
		}
		else
		{
			//由于groupMember里的用户名可以是空的，所以要用userId来查询
			User qUser = new User();
			qUser.setName(userName);
			List <User> UserList = userService.getUserListByUserInfo(qUser);
			if(UserList != null && UserList.size() > 0)
			{
				//根据UserId获取所有goupMember, 根据groupId来确定所在的组Ids
				HashMap<Integer, Integer> userGroups = new HashMap<Integer, Integer>();
				GroupMember groupMember = new GroupMember();
				groupMember.setUserId(UserList.get(0).getId());
				List<GroupMember> list = userService.getGroupMemberListByGroupMemberInfo(groupMember);
				if(list != null && list.size() > 0)
				{
					//构建用户所在的所有组Map
					for(GroupMember Member: list)
					{
						userGroups.put(Member.getGroupId(), Member.getGroupId());
						Log.debug("user:" + userName + " was in group:" +  Member.getGroupId());
					}
				
					//遍历allGroups，如果group在userGroups中，加入列表
					GroupList = new ArrayList<UserGroup>();
					List <UserGroup> allGroups = getAllGroups();
					for(UserGroup group : allGroups)
					{
						if(userGroups.get(group.getId()) != null)
						{
							Log.debug("add groupId:" + group.getId() + " groupName:" + group.getName() + " to list");						
							GroupList.add(group);
						}
					}
				}
			}
		}		
		rt.setData(GroupList);
		writeJson(rt, response);
	}

	private List<UserGroup> getAllGroups() {
		List <UserGroup> GroupList = userService.geAllGroups();
		return GroupList;
	}
	
	@RequestMapping(value="addGroup")
	public void addGroup(UserGroup group, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** addGroup.do ***********************");

		Log.debug("addGroup");
		String name = group.getName();
		String info = group.getInfo();
		
		Log.debug("name:"+name + " info:"+info);
		ReturnAjax rt = new ReturnAjax();
		
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "addGroup", "addGroup", "新增用户组", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		//检查用户名是否为空
		if(name ==null||"".equals(name))
		{
			docSysErrorLog("组名不能为空！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addGroup", "addGroup", "新增用户组", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(isGroupExist(name) == true)
		{
			docSysErrorLog("用户组 " + name + " 已存在！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addGroup", "addGroup", "新增用户组", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
	
		//set createTime
		SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");//设置日期格式
		String createTime = df.format(new Date());// new Date()为获取当前系统时间
		group.setCreateTime(createTime);	//设置川剧时间

		if(userService.addGroup(group) == 0)
		{
			docSysErrorLog("Failed to add new Group in DB", rt);
			writeJson(rt, response);

			addSystemLog(request, login_user, "addGroup", "addGroup", "新增用户组", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}

		addSystemLog(request, login_user, "addGroup", "addGroup", "新增用户组", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		writeJson(rt, response);
		return;
	}

	private boolean isGroupExist(String name) {
		UserGroup qGroup = new UserGroup();
		//检查用户名是否为空
		if(name==null||"".equals(name))
		{
			return true;
		}
			
		qGroup.setName(name);
		List<UserGroup> list = userService.getGroupListByGroupInfo(qGroup);
		if(list == null || list.size() == 0)
		{
			return false;
		}
		return true;
	}
	
	@RequestMapping(value="delGroup")
	public void delGroup(Integer id, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** delGroup.do ***********************");

		Log.debug("delGroup " + id);
		
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "delGroup", "delGroup", "删除用户组", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(userService.delGroup(id) == 0)
		{
			docSysErrorLog("Failed to delete Group from DB", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "delGroup", "delGroup", "删除用户组", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;		
		}
		
		//Delete all related ReposAuth \ DocAuth \GroupMember Infos
		DocAuth docAuth = new DocAuth();
		docAuth.setGroupId(id);
		reposService.deleteDocAuthSelective(docAuth);
		ReposAuth reposAuth = new ReposAuth();
		reposAuth.setGroupId(id);
		reposService.deleteReposAuthSelective(reposAuth);
		GroupMember groupMember = new GroupMember();
		groupMember.setGroupId(id);
		userService.deleteGroupMemberSelective(groupMember);
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "delGroup", "delGroup", "删除用户组", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		return;		
	}
	
	@RequestMapping(value="editGroup")
	public void editGroup(UserGroup group, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** editGroup.do ***********************");

		Log.debug("editGroup");

		Integer groupId = group.getId();
		String name = group.getName();
		String info = group.getInfo();

		Log.debug("name:"+name + " info:"+info);
	
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "editGroup", "editGroup", "修改用户组信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(groupId == null)
		{
			docSysErrorLog("用户组ID不能为空", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editGroup", "editGroup", "修改用户组信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(userService.editGroup(group) == 0)
		{
			docSysErrorLog("更新数据库失败", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "editGroup", "editGroup", "修改用户组信息", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "editGroup", "editGroup", "修改用户组信息", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		return;
	}
	
	/********** 获取系统所有用户 ：前台用于给group添加访问用户，返回的结果实际上是groupMember列表***************/
	@RequestMapping("/getGroupAllUsers.do")
	public void getGroupAllUsers(String searchWord, Integer groupId,HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** getGroupAllUsers.do ***********************");

		Log.debug("getGroupAllUsers searchWord:" + searchWord + " groupId: " + groupId);
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			return;
		}
		
		User user = null;
		if(searchWord != null && !searchWord.isEmpty())
		{
			user = new User();
			user.setName(searchWord);
			user.setRealName(searchWord);
			user.setNickName(searchWord);
			user.setEmail(searchWord);
			user.setTel(searchWord);
		}
		
		List <GroupMember> UserList = null;
		if(user == null)
		{
			UserList = userService.getGroupAllUsers(groupId);	
		}
		else
		{
			HashMap<String, String> param = buildQueryParamForObj(user, null, null);
			addUserSearchLikeParam(param, user);	//把关键字包装成 %关键字%，支持用户名/名字/昵称/邮箱/手机多字段模糊搜索
			param.put("groupId",groupId+"");
			UserList = userService.queryGroupMemberWithParamLike(param);
		}
		Log.printObject("UserList:",UserList);
		
		rt.setData(UserList);
		writeJson(rt, response);
	}
	
	@RequestMapping(value="addGroupMember")
	public void addGroupMember(Integer groupId,Integer userId, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("****************** addGroupMember.do ***********************");

		Log.debug("addGroupMember groupId:" + groupId + " userId:" + userId);
		
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "addGroupMember", "addGroupMember", "添加用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		//检查GroupId是否为空
		if(groupId == null)
		{
			docSysErrorLog("组ID不能为空！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addGroupMember", "addGroupMember", "添加用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		//检查用户ID是否为空
		if(userId == null)
		{
			docSysErrorLog("用户ID不能为空！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addGroupMember", "addGroupMember", "添加用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		GroupMember groupMember = new GroupMember();
		groupMember.setGroupId(groupId);
		groupMember.setUserId(userId);
		
		if(isGroupMemberExist(groupMember) == true)
		{
			Log.debug("addGroupMember() 用户 " + userId + " 已是该组成员！");
			docSysErrorLog("用户 " + userId + " 已是该组成员！", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addGroupMember", "addGroupMember", "添加用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
	
		if(userService.addGroupMember(groupMember) == 0)
		{
			Log.debug("addGroupMember() Failed to add groupMember");
			docSysErrorLog("Failed to add new GroupMember in DB", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "addGroupMember", "addGroupMember", "添加用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "addGroupMember", "addGroupMember", "添加用户组成员", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		return;
	}

	private boolean isGroupMemberExist(GroupMember groupMember) {
		List<GroupMember> list = userService.getGroupMemberListByGroupMemberInfo(groupMember);
		if(list == null || list.size() == 0)
		{
			return false;
		}
		return true;
	}
	
	@RequestMapping(value="delGroupMember")
	public void delGroupMember(Integer id, HttpSession session,HttpServletRequest request,HttpServletResponse response)
	{
		Log.infoHead("delGroupMember " + id);
		
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "delGroupMember", "delGroupMember", "删除用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		if(userService.delGroupMember(id) == 0)
		{
			docSysErrorLog("Failed to delete GroupMember from DB", rt);
			writeJson(rt, response);
			addSystemLog(request, login_user, "delGroupMember", "delGroupMember", "删除用户组成员", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		writeJson(rt, response);
		addSystemLog(request, login_user, "delGroupMember", "delGroupMember", "删除用户组成员", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		return;		
	}
	
	@RequestMapping(value="getSystemLog")
	public void getSystemLog(String fileName,HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception{

		Log.infoHead("****************** getSystemLog.do ***********************");

		Log.debug("getSystemLog: " + fileName);
		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			//writeJson(rt, response);			
			//return;
			throw new Exception(rt.getMsgInfo());
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			//writeJson(rt, response);			
			//return;
			throw new Exception(rt.getMsgInfo());
		}
		
		String localParentPath = Path.getSystemLogParentPath(docSysWebPath);
		if(localParentPath == null)
		{
			docSysErrorLog("获取日志路径失败！", rt);
			//writeJson(rt, response);			
			//return;
			throw new Exception(rt.getMsgInfo());
		}
		
		if(fileName == null || "".equals(fileName))
		{
			fileName = Path.getSystemLogFileName();
		}
		
		sendTargetToWebPage(localParentPath,fileName, localParentPath, rt, response, request, false, null);
		return;		
	}
	
	@RequestMapping(value="downloadLogFile")
	public void downloadLogFile(String key, HttpSession session,HttpServletRequest request,HttpServletResponse response) throws Exception{

		Log.infoHead("****************** downloadLogFile.do ***********************");

		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "downloadLogFile", "downloadLogFile", "下载调试日志", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		//key 为空 = 原来的「调试日志」；其它取值只能命中白名单，不接受任意路径
		File file = resolveLogFile(key);
		if(file == null || file.exists() == false)
		{
			docSysErrorLog("日志文件不存在！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "downloadLogFile", "downloadLogFile", "下载调试日志", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;							
		}
		
		String[] temp = new String[2]; 
		if(Path.seperatePathAndName(file.getAbsolutePath(), temp) < 0)
		{
			docSysErrorLog("日志文件路径错误:" + file.getAbsolutePath(), rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "downloadLogFile", "downloadLogFile", "下载调试日志", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;										
		}
		String path = Path.localDirPathFormat(temp[0], OSType);
		String name = temp[1];	
		
		Log.debug("downloadLogFile() path:" + path + " name:" + name);		
		//直接返回「文件流式下载」接口的地址：日志文件不在仓库里，走 Doc/downloadDoc.do 需要仓库与文档上下文，
		//这就是原来「下载」按钮 500 的根因；现改为由本控制器直接回写字节流。
		String downloadLink = "/DocSystem/Manage/streamLogFile.do?key="
				+ URLEncoder.encode(key == null ? "" : key, "UTF-8");
		rt.setData(downloadLink);
		writeJson(rt, response);			
		addSystemLog(request, login_user, "downloadLogFile", "downloadLogFile", "下载调试日志", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
		return;		
	}

	/**
	 * 调试日志/控制台日志/catalina 日志的「直接下载」：key 必须命中白名单（{@link #resolveLogFile}），
	 * 按字节流顺序回写，可下载大文件。
	 * 注意：本接口**不写调试日志**（与 getLogContent.do 同理）——它的响应内容正是这份日志，
	 * 写入的标记行会落到「本次下载到的文件」里；也因此下载内容与磁盘文件严格一致（长度/哈希可比对）。
	 */
	@RequestMapping("/streamLogFile.do")
	public void streamLogFile(String key, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null || login_user.getType() < 1)
		{
			docSysErrorLog("用户未登录或无权限！", response);
			return;
		}

		File file = resolveLogFile(key);
		if(file == null || file.isFile() == false)
		{
			docSysErrorLog("日志文件不存在！", response);
			return;
		}

		FileInputStream in = null;
		OutputStream out = null;
		try {
			response.reset();
			response.setContentType("text/plain;charset=UTF-8");
			response.setHeader("Content-Disposition", "attachment; filename=\"" + file.getName() + "\"");
			response.setHeader("Cache-Control", "no-cache, must-revalidate");	//日志必须拿到最新内容
			if(file.length() < Integer.MAX_VALUE) {
				response.setContentLength((int) file.length());
			}

			in = new FileInputStream(file);
			out = response.getOutputStream();
			byte[] buf = new byte[8192];
			int len;
			while((len = in.read(buf)) > 0) {
				out.write(buf, 0, len);
			}
			out.flush();
		} catch (Exception e) {
			//客户端中途取消下载也会走到这里，不写系统日志（已下载部分无法回收）
			Log.info("streamLogFile() 中断: " + e.getMessage());
		} finally {
			if(in != null) { try { in.close(); } catch (Exception e1) { } }
		}
	}

	/** 下载/接口出错时的文本响应（用于文件流式接口，不能回 JSON 文件） */
	protected void docSysErrorLog(String msg, HttpServletResponse response)
	{
		Log.info("docSysErrorLog() " + msg);
		try {
			response.reset();
			response.setContentType("text/plain;charset=UTF-8");
			response.getWriter().write(msg);
		} catch (Exception e) {
			Log.info(e);
		}
	}
	
	//cleanLogFile
	@RequestMapping("/cleanLogFile.do")
	public void cleanLogFile(String authCode, HttpSession session, HttpServletRequest request, HttpServletResponse response){
		Log.infoHead("*********** cleanLogFile *******************");

		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null)
		{
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);			
			return;
		}
		
		if(login_user.getType() < 1)
		{
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "cleanLogFile", "cleanLogFile", "清除调试日志", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;
		}
		
		String logFilePath = Log.logFile;
		if(logFilePath == null || logFilePath.isEmpty())
		{
			logFilePath = defaultLogFilePath;
		}
		
		File file = new File(logFilePath);
		if(file.exists() == false)
		{
			docSysErrorLog("日志文件 "  + logFilePath + " 不存在！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "cleanLogFile", "cleanLogFile", "清除调试日志", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;							
		}
		
		if(FileUtil.delFile(logFilePath) == false)
		{
			docSysErrorLog("日志清除失败，请稍候重试！", rt);
			writeJson(rt, response);			
			addSystemLog(request, login_user, "cleanLogFile", "cleanLogFile", "清除调试日志", null, "失败", null, null, null, buildSystemLogDetailContent(rt));							
			return;							
		}
		
        writeJson(rt, response);		
		addSystemLog(request, login_user, "cleanLogFile", "cleanLogFile", "清除调试日志", null, "成功", null, null, null, buildSystemLogDetailContent(rt));							
	}

	/****************  调试日志在线查看  ******************/
	private static final String LOG_KEY_DEBUG = "debug";
	private static final String LOG_KEY_CONSOLE = "console";
	private static final String LOG_KEY_CATALINA_PREFIX = "catalina:";
	private static final String CATALINA_LOG_NAME_PREFIX = "catalina.";
	private static final String CATALINA_LOG_NAME_SUFFIX = ".log";
	private static final int CATALINA_LOG_LIST_MAX = 10;

	/** 日志源条目（白名单）：前端只能按 key 取，不能传路径 */
	private static class LogSource {
		public String key;
		public String label;
		public File file;
	}

	/** Tomcat 日志目录：<catalina.base|home>/logs */
	private static File getTomcatLogDir() {
		String base = System.getProperty("catalina.base");
		if(base == null || base.isEmpty()) {
			base = System.getProperty("catalina.home");
		}
		if(base == null || base.isEmpty()) {
			return null;
		}
		File dir = new File(base, "logs");
		return dir.isDirectory() ? dir : null;
	}

	/**
	 * 允许在线查看的日志源白名单：
	 * <ul>
	 *   <li>{@code debug} —— 调试日志，路径口径与「下载」完全一致（{@code Log.logFile} 回落 {@code defaultLogFilePath}）；</li>
	 *   <li>{@code console} —— {@code <catalina.home>/logs/docsys_console.log}（启动脚本的控制台重定向）；</li>
	 *   <li>{@code catalina:yyyy-MM-dd} —— {@code <catalina.home>/logs/catalina.<日期>.log}（只列文件名严格匹配的，最多 {@value #CATALINA_LOG_LIST_MAX} 个）。</li>
	 * </ul>
	 * 因为解析只走这张表，所以不存在"前端传路径读取任意文件"的风险。
	 */
	protected List<LogSource> getLogSourceList() {
		List<LogSource> list = new ArrayList<LogSource>();

		String debugLogPath = Log.logFile;
		if(debugLogPath == null || debugLogPath.isEmpty()) {
			debugLogPath = defaultLogFilePath;
		}
		if(debugLogPath != null && !debugLogPath.isEmpty()) {
			LogSource s = new LogSource();
			s.key = LOG_KEY_DEBUG;
			s.file = new File(debugLogPath);
			s.label = s.file.getName();
			list.add(s);
		}

		File logDir = getTomcatLogDir();
		if(logDir != null) {
			LogSource console = new LogSource();
			console.key = LOG_KEY_CONSOLE;
			console.file = new File(logDir, "docsys_console.log");
			console.label = console.file.getName();
			list.add(console);

			File[] files = logDir.listFiles();
			if(files != null) {
				List<String> catalinaNames = new ArrayList<String>();
				for(File f : files) {
					String name = f.getName();
					if(name.startsWith(CATALINA_LOG_NAME_PREFIX) && name.endsWith(CATALINA_LOG_NAME_SUFFIX) && f.length() > 0) {
						catalinaNames.add(name);
					}
				}
				Collections.sort(catalinaNames);		//文件名带日期，字典序即时间序
				Collections.reverse(catalinaNames);		//最新的在前
				for(int i = 0; i < catalinaNames.size() && i < CATALINA_LOG_LIST_MAX; i++) {
					String name = catalinaNames.get(i);
					LogSource s = new LogSource();
					s.key = LOG_KEY_CATALINA_PREFIX
							+ name.substring(CATALINA_LOG_NAME_PREFIX.length(), name.length() - CATALINA_LOG_NAME_SUFFIX.length());
					s.file = new File(logDir, name);
					s.label = name;
					list.add(s);
				}
			}
		}
		return list;
	}

	/** 按 key 在白名单里找日志源；key 为空视作「调试日志」 */
	private LogSource findLogSource(String key) {
		if(key == null || key.isEmpty()) {
			key = LOG_KEY_DEBUG;
		}
		for(LogSource s : getLogSourceList()) {
			if(s.key.equals(key)) {
				return s;
			}
		}
		return null;
	}

	/** 解析日志文件：key 命中白名单用白名单文件；找不到返回 null */
	private File resolveLogFile(String key) {
		LogSource s = findLogSource(key);
		return (s == null) ? null : s.file;
	}

	//日志源列表（在线查看页面左上角下拉）
	@RequestMapping("/getLogSources.do")
	public void getLogSources(HttpSession session, HttpServletRequest request, HttpServletResponse response) {
		Log.infoHead("*********** getLogSources *******************");

		ReturnAjax rt = new ReturnAjax();
		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null) {
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);
			return;
		}
		if(login_user.getType() < 1) {
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);
			return;
		}

		List<Map<String, Object>> data = new ArrayList<Map<String, Object>>();
		for(LogSource s : getLogSourceList()) {
			boolean exists = (s.file != null && s.file.isFile());
			Map<String, Object> item = new HashMap<String, Object>();
			item.put("key", s.key);
			item.put("label", s.label);
			item.put("exists", Boolean.valueOf(exists));
			item.put("size", Long.valueOf(exists ? s.file.length() : 0));
			item.put("lastModified", Long.valueOf(exists ? s.file.lastModified() : 0));
			data.add(item);
		}
		rt.setData(data);
		writeJson(rt, response);
	}

	//日志内容（按字节窗口读取，窗口两端对齐到整行；key 必须命中白名单）
	//注意：该接口会被页面「自动刷新」每几秒调一次，因此**不写系统日志、不写调试日志**，否则会自我污染正在查看的日志
	@RequestMapping("/getLogContent.do")
	public void getLogContent(String key, Long offset, Long endOffset, Integer maxBytes, String encoding,
			HttpSession session, HttpServletRequest request, HttpServletResponse response) {
		ReturnAjax rt = new ReturnAjax();

		User login_user = (User) session.getAttribute("login_user");
		if(login_user == null) {
			docSysErrorLog("用户未登录，请先登录！", rt);
			writeJson(rt, response);
			return;
		}
		if(login_user.getType() < 1) {
			docSysErrorLog("非管理员用户，请联系统管理员！", rt);
			writeJson(rt, response);
			return;
		}

		LogSource source = findLogSource(key);
		if(source == null || source.file == null || source.file.isFile() == false) {
			docSysErrorLog("日志文件不存在或不允许查看！", rt);
			writeJson(rt, response);
			return;
		}

		try {
			long off = (offset == null) ? -1L : offset.longValue();
			LogFileUtil.LogWindow win = LogFileUtil.read(source.file, off, endOffset,
					maxBytes, LogFileUtil.charsetOf(encoding));

			Map<String, Object> data = new HashMap<String, Object>();
			data.put("key", source.key);
			data.put("filePath", source.file.getAbsolutePath());
			data.put("fileSize", Long.valueOf(source.file.length()));
			data.put("lastModified", Long.valueOf(source.file.lastModified()));
			data.put("startOffset", Long.valueOf(win.startOffset));
			data.put("endOffset", Long.valueOf(win.endOffset));
			data.put("hasMoreBefore", Boolean.valueOf(win.hasMoreBefore));
			data.put("longLine", Boolean.valueOf(win.longLine));
			data.put("content", win.content);
			rt.setData(data);
		} catch (Exception e) {
			docSysErrorLog("读取日志失败！", rt);
			errorLog("getLogContent() 异常");
			errorLog(e);
		}
		writeJson(rt, response);
	}

	//系统日志列表查询（支持时间范围、搜索、分页）
	@RequestMapping("/getSystemLogList.do")
	public void getSystemLogList(
			Long startTime, Long endTime,
			String searchWord,
			Integer pageIndex, Integer pageSize,
			String authCode,
			HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("*********** getSystemLogList *******************");
		Log.info("getSystemLogList startTime:" + startTime + " endTime:" + endTime
				+ " searchWord:" + searchWord + " pageIndex:" + pageIndex + " pageSize:" + pageSize);

		ReturnAjax rt = new ReturnAjax();

		User accessUser = userAccessCheck(authCode, null, session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}

		if(startTime == null || endTime == null)
		{
			docSysErrorLog("startTime and endTime must not be null", rt);
			writeJson(rt, response);
			return;
		}

		List<SystemLog> allLogs = querySystemLogsByTimeRange(startTime, endTime);
		Log.info("getSystemLogList total logs fetched: " + (allLogs != null ? allLogs.size() : 0));

		List<SystemLog> filteredList = filterSystemLogsBySearchWord(allLogs, searchWord);

		//分页
		int total = filteredList.size();
		int pIndex = (pageIndex != null) ? pageIndex : 0;
		int pSize = (pageSize != null && pageSize > 0) ? pageSize : 20;
		int fromIndex = pIndex * pSize;
		int toIndex = Math.min(fromIndex + pSize, total);

		List<SystemLog> pageList = new ArrayList<SystemLog>();
		if(fromIndex < total)
		{
			pageList = new ArrayList<SystemLog>(filteredList.subList(fromIndex, toIndex));
		}

		rt.setData(pageList);
		rt.setDataEx(total);
		writeJson(rt, response);
	}

	/** 按关键字过滤（与页面搜索口径一致：用户/动作/内容/事件任一包含）；列表与导出共用 */
	private List<SystemLog> filterSystemLogsBySearchWord(List<SystemLog> allLogs, String searchWord)
	{
		List<SystemLog> filteredList = new ArrayList<SystemLog>();
		if(allLogs == null)
		{
			return filteredList;
		}
		for(SystemLog log : allLogs)
		{
			if(searchWord != null && !searchWord.isEmpty())
			{
				boolean matched = false;
				if(log.userName != null && log.userName.contains(searchWord)) matched = true;
				else if(log.action != null && log.action.contains(searchWord)) matched = true;
				else if(log.content != null && log.content.contains(searchWord)) matched = true;
				else if(log.event != null && log.event.contains(searchWord)) matched = true;
				if(!matched) continue;
			}
			filteredList.add(log);
		}
		return filteredList;
	}

	/** 操作日志导出上限：超过则直接报错让用户缩小范围，不产生不完整的文件 */
	private static final int LOG_EXPORT_MAX_ROWS = 100000;

	/** CSV 列头（跟随界面语言） */
	private static final String LOG_CSV_HEADERS_CH = "时间,用户,用户ID,IP,事件,子事件,动作,结果,仓库,路径,名称,新路径,新名称,内容,queryId,提交信息,id",
			LOG_CSV_HEADERS_EN = "Time,User,User ID,IP,Event,Sub Event,Action,Result,Repository,Path,Name,New Path,New Name,Content,Query ID,Commit Info,ID";

	/**
	 * 操作日志导出（CSV，UTF-8 + BOM）。
	 *
	 * <p>与列表接口同一套筛选条件（时间范围 + 关键字），但导出的是<b>全量</b>（不是当前页），
	 * 且<b>直接流式写 CSV</b>：不构造 JSON、不拼整串，避免大数据量下的内存与传输浪费；列头跟随界面语言。</p>
	 *
	 * <p>空结果 / 超上限 / 未登录 都返回 JSON 错误（前端按 Content-Type 区分「文件」与「错误」）。</p>
	 */
	@RequestMapping("/exportSystemLogList.do")
	public void exportSystemLogList(Long startTime, Long endTime, String searchWord, String lang,
			String authCode, HttpSession session, HttpServletRequest request, HttpServletResponse response)
	{
		Log.infoHead("*********** exportSystemLogList *******************");

		ReturnAjax rt = new ReturnAjax();
		User accessUser = userAccessCheck(authCode, null, session, rt);
		if(accessUser == null)
		{
			writeJson(rt, response);
			return;
		}
		if(startTime == null || endTime == null)
		{
			docSysErrorLog("startTime and endTime must not be null", rt);
			writeJson(rt, response);
			return;
		}

		List<SystemLog> filteredList = filterSystemLogsBySearchWord(querySystemLogsByTimeRange(startTime, endTime), searchWord);

		if(filteredList.isEmpty())
		{
			docSysErrorLog("没有可导出的日志！", rt);
			writeJson(rt, response);
			return;
		}
		if(filteredList.size() > LOG_EXPORT_MAX_ROWS)
		{
			docSysErrorLog("结果共 " + filteredList.size() + " 条，超过导出上限 " + LOG_EXPORT_MAX_ROWS
					+ " 条，请缩小时间范围或增加搜索条件！", rt);
			writeJson(rt, response);
			return;
		}

		//时间倒序（与页面展示一致：最新在前）
		Collections.sort(filteredList, new Comparator<SystemLog>() {
			public int compare(SystemLog a, SystemLog b) {
				Long ta = (a == null || a.time == null) ? Long.valueOf(0L) : a.time;
				Long tb = (b == null || b.time == null) ? Long.valueOf(0L) : b.time;
				return tb.compareTo(ta);
			}
		});

		boolean en = (lang != null && lang.toLowerCase().startsWith("en"));
		SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
		SimpleDateFormat fileFormat = new SimpleDateFormat("yyyyMMddHHmmss");
		String fileName = "SystemLog_" + fileFormat.format(new Date(startTime.longValue()))
				+ "-" + fileFormat.format(new Date(endTime.longValue())) + ".csv";

		PrintWriter writer = null;
		try {
			response.reset();
			response.setContentType("text/csv;charset=UTF-8");
			response.setHeader("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
			response.setHeader("Cache-Control", "no-cache, must-revalidate");

			writer = response.getWriter();
			writer.write('\uFEFF');		//BOM：Excel 直接双击不乱码
			writer.write(en ? LOG_CSV_HEADERS_EN : LOG_CSV_HEADERS_CH);
			writer.write("\r\n");

			int count = 0;
			for(SystemLog log : filteredList)
			{
				StringBuilder sb = new StringBuilder();
				sb.append(csvField(log.time == null ? "" : timeFormat.format(new Date(log.time.longValue())))).append(',');
				sb.append(csvField(log.userName)).append(',');
				sb.append(csvField(log.userId)).append(',');
				sb.append(csvField(log.ip)).append(',');
				sb.append(csvField(log.event)).append(',');
				sb.append(csvField(log.subEvent)).append(',');
				sb.append(csvField(log.action)).append(',');
				sb.append(csvField(log.result)).append(',');
				sb.append(csvField(log.reposName)).append(',');
				sb.append(csvField(log.path)).append(',');
				sb.append(csvField(log.name)).append(',');
				sb.append(csvField(log.newPath)).append(',');
				sb.append(csvField(log.newName)).append(',');
				sb.append(csvField(log.content)).append(',');
				sb.append(csvField(log.queryId)).append(',');
				sb.append(csvField(log.commitInfo)).append(',');
				sb.append(csvField(log.id));
				sb.append("\r\n");
				writer.write(sb.toString());
				count++;
				if(count % 1000 == 0)
				{
					writer.flush();	//边写边发
				}
			}
			writer.flush();
			Log.info("exportSystemLogList() done, rows:" + count + " file:" + fileName);
		} catch (Exception e) {
			Log.info("exportSystemLogList() 异常: " + e.getMessage());
		} finally {
			if(writer != null) { try { writer.close(); } catch (Exception e1) { } }
		}
	}

	/** CSV 字段转义：含 , " \r \n 时用双引号包裹，内部 " 变 "" */
	private static String csvField(String value)
	{
		if(value == null)
		{
			return "";
		}
		if(value.indexOf(',') < 0 && value.indexOf('"') < 0 && value.indexOf('\r') < 0 && value.indexOf('\n') < 0)
		{
			return value;
		}
		return "\"" + value.replace("\"", "\"\"") + "\"";
	}

}
