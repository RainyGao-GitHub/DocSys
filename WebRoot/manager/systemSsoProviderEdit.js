//单点登录：认证源「新增/编辑」对话框
//
//依赖 main.js 中的：
//  gEditingSystemSsoId / gSystemSsoProviderTypes
//  validateSystemSsoProvider(provider)       —— 前端校验（与后端 SsoConfigStore.validate 同口径）
//  applySystemSsoProviderEditResult(provider) —— 回写到内存列表并**立即落盘**
//  testSystemSsoProviderObj(provider, $result, $btn) —— Manage/testSystemSsoProvider.do

function closeSystemSsoProviderEditModal(){
	$("#systemSsoProviderEdit").modal("hide");
}

//协议切换：显示对应的地址分区
function onSystemSsoProviderTypeChange(){
	var type = $("#systemSsoProviderType").val();
	$("#systemSsoOauthBlock").toggle(type == "oauth2");
	$("#systemSsoCasBlock").toggle(type == "cas");
}

//收集表单 → 认证源对象（接口格式与后端 SsoProviderConfig 一一对应）
function collectSystemSsoProviderEdit(){
	return {
		id : $.trim($("#systemSsoProviderId").val()),	//留空：新增=后端自动生成；编辑=沿用原 id
		name : $.trim($("#systemSsoProviderName").val()),
		type : $("#systemSsoProviderType").val() || "oauth2",
		enabled : $("#systemSsoProviderEnabled").prop("checked"),
		autoCreateUser : $("#systemSsoAutoCreateUser").prop("checked"),
		logoutMode : $("#systemSsoLogoutMode").val() || "sso",
		usernameAttr : $.trim($("#systemSsoUsernameAttr").val()),
		realNameAttr : $.trim($("#systemSsoRealNameAttr").val()),
		emailAttr : $.trim($("#systemSsoEmailAttr").val()),
		redirectUri : $.trim($("#systemSsoRedirectUri").val()),
		authorizeUrl : $.trim($("#systemSsoAuthorizeUrl").val()),
		tokenUrl : $.trim($("#systemSsoTokenUrl").val()),
		profileUrl : $.trim($("#systemSsoProfileUrl").val()),
		logoutUrl : $.trim($("#systemSsoLogoutUrl").val()),
		clientId : $.trim($("#systemSsoClientId").val()),
		clientSecret : $.trim($("#systemSsoClientSecret").val()),
		scope : $.trim($("#systemSsoScope").val()),
		tokenMethod : $("#systemSsoTokenMethod").val() || "GET",
		profileTokenIn : $("#systemSsoProfileTokenIn").val() || "BOTH",
		logoutRedirectParam : $.trim($("#systemSsoLogoutRedirectParam").val()),
		casServerUrlPrefix : $.trim($("#systemSsoCasServerUrlPrefix").val()),
		casLoginUrl : $.trim($("#systemSsoCasLoginUrl").val()),
		serviceValidateUrl : $.trim($("#systemSsoServiceValidateUrl").val())
	};
}

function saveSystemSsoProviderEdit(){
	var provider = collectSystemSsoProviderEdit();
	var error = validateSystemSsoProvider(provider);
	if(error != null){
		showErrorMessage(error);
		return;
	}
	//apply 内部会立即落盘：成功才关面板，失败则保留当前表单并回显错误
	applySystemSsoProviderEditResult(provider);
}

//测试连通性：用表单里的当前值（不需要先保存；服务端只发不带密钥的 GET）
function testSystemSsoProviderEdit(){
	var provider = collectSystemSsoProviderEdit();
	if(provider.type == "oauth2"){
		if(provider.authorizeUrl == "" || provider.tokenUrl == "" || provider.profileUrl == ""){
			showErrorMessage(_Lang("请先填写授权地址、换取 access_token 地址与用户信息地址"));
			return;
		}
	}else{
		if(provider.casServerUrlPrefix == "" && provider.casLoginUrl == ""){
			showErrorMessage(_Lang("请先填写 CAS 服务地址"));
			return;
		}
	}
	testSystemSsoProviderObj(provider, $("#systemSsoProviderTestResult"), $("#btnTestSystemSsoProvider"));
}

//页面初始化
$(function(){
	console.log("systemSsoProviderEdit page init");
});
