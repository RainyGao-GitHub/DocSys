package com.DocSystem.controller;

import javax.servlet.ServletRequest;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.handler.HandlerInterceptorAdapter;

import com.DocSystem.entity.User;

/** 
 * @ClassName: MyInterceptor 
 * @Description: 系统拦截器
 * @author zhanjp zhanjp@sunyard.com
 * @date 2015-8-12 下午3:10:55 
 * @version V1.0   
 */
public class MyInterceptor extends HandlerInterceptorAdapter{

	//被允许的url
	private String[] allowedUrl = 
	{
		//登录	
		"login",
		"logout",
		//单点登录（入口/回调是页面级跳转，不带 X-Requested-With；登录面板数据接口需未登录可读）
		"Sso/login",
		"Sso/logout",
		"Sso/providers",
		//注册
		"register",
		"sendVerifyCode",
		//意见反馈
		"feeback",
		//系统管理
		"Manage/getSystemLog",
		"Manage/importDBData",
		"Manage/docSysInit",
		"Manage/getBannerConfig",
		"Manage/clusterServerLoopbackTest",
		"Manage/clusterServerJoinApply",
		"Manage/clusterServerTest",
		"Manage/getSystemVersion",
		//文件分享
		"Doc/getDocShare",
		"Repos/getRepos",
		"Repos/getReposInitMenu",
		"Repos/getSubDocList",		
		"Doc/getDoc",
		"Doc/addDoc",
		"Doc/deleteDoc",
		"Doc/uploadDoc",
		"Doc/copyDoc",
		"Doc/moveDoc",
		"Doc/renameDoc",
		"Doc/downloadDocPrepare",
		"Doc/downloadHistoryDocPrepare",
		"Doc/extractDocPrepare",
		"Doc/compressDocPrepare",
		"Doc/queryCompressExtractTask",
		"Doc/downloadDoc",
		"Doc/downloadImg",
		"Doc/downloadVideo",
		"Doc/DocToPDF",
		"Doc/lockDoc",
		"Doc/unlockDoc",
		"Doc/checkDocInfo",
		"Doc/checkChunkUploaded",
		"Doc/getDocContent",
		//For LocalFileEdit 个人版本地文件编辑（接口自身有localhost访问校验）
		"Doc/getDocInfoForLocalFileEdit",
		"Doc/getLocalDiskFileListForLocalFileEdit",
		//For LocalFileEdit 个人版只读文件直读（图片/视频/音频/PDF/zip不拷贝缓存，直接读磁盘原文件；接口自身有localhost访问校验）
		"Doc/downloadLocalDiskFileForLocalFileEdit",
		"Doc/getZipInitMenu",
		"Doc/getZipSubDocList",
		"Doc/getZipDocFileLink",
		"Doc/updateDocContent",
		"Doc/uploadMarkdownPic",
		"Doc/tmpSaveDocContent",
		"Doc/getTmpSavedDocContent",
		"Doc/deleteTmpSavedDocContent",
		"Doc/getDocHistory",
		"Doc/getHistoryDetail",
		"Doc/revertDocHistory",
		"Doc/searchDoc",
		"Doc/refreshDoc",
		"Doc/querySystemLog",
		"web/static/office-editor",
		//For Sales
		"Sales/checkLicense",
		"Sales/applyFreeLicense",
		"Sales/manualActivateLicense",
		//For AgentCloud(全局大模型：站点注册/配置下发/积分证书领取与下载，对话流量不走云端)
		"AgentCloud/register",
		"AgentCloud/models",
		"AgentCloud/entitlements",
		"AgentCloud/claimAck",
		"AgentCloud/downloadCert",
		//For AgentCloud 充值引导页(静态页,匿名可看)
		"web/sales/agentRecharge",
		//For Office Editor
		"Bussiness/saveDoc",
		//For remote Access
		"Bussiness/getAuthCode",
		//For system migrate
		"Bussiness/getAuthCodeForSystemMigrate",
		"Bussiness/importDBDataForSystemMigrate",
		//For Payment
		"pay/queryGoods",
		"pay/initOrder",
		"pay/getOrderInfo",
		"pay/notify",
		"pay/manualNotify",
		"pay/refund",
		"pay/downloadLicense",
	};
	
	
	@Override
	public void afterCompletion(HttpServletRequest request,
			HttpServletResponse response, Object handler, Exception ex)
			throws Exception {
		super.afterCompletion(request, response, handler, ex);
	}

	@Override
	public void afterConcurrentHandlingStarted(HttpServletRequest request,
			HttpServletResponse response, Object handler) throws Exception {
		super.afterConcurrentHandlingStarted(request, response, handler);
	}

	@Override
	public void postHandle(HttpServletRequest request,
			HttpServletResponse response, Object handler,
			ModelAndView modelAndView) throws Exception {
		super.postHandle(request, response, handler, modelAndView);
	}

	/**
	 * 请求到达controller之前调用此方法
	 */
	@Override
	public boolean preHandle(HttpServletRequest request,
			HttpServletResponse response, Object handler) throws Exception {
		
		String uri = request.getRequestURI();
		//System.out.println("MyInterceptor preHandle uri:" + uri);
		
		String params = request.getQueryString();
		HttpSession session = request.getSession();
		User user = (User) session.getAttribute("login_user");
		
		if(isAjaxRequest(request)){
			return true;
		}
		if(user!=null){
			return true;
		}

		for(String s:allowedUrl){
			if(uri.contains(s)){
				return true;
			}
			if(params!=null&&params.contains(s)){
				return true;
			}
		}
		
		response.sendRedirect("tologin.do?option=reload");
		return false;
	}

	/**
	 * 判断请求是否为ajax请求
	 * @param req
	 * @return
	 */
	public boolean isAjaxRequest(ServletRequest req){
		HttpServletRequest request = (HttpServletRequest)req;
		String requestType = request.getHeader("X-Requested-With");
        if (requestType != null && requestType.equals("XMLHttpRequest")) {
            return true;
        } else {
            return false;
        }
	}

}
