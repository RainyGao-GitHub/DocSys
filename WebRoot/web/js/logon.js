	function showLoginPanel(){
		console.log("showLoginPanel");
		//单点登录：管理员开启了「未登录自动跳转」时直接去认证中心，不再弹登录框
		ssoAutoRedirect(function(){
			bootstrapQ.dialog({
				id: "login",
				title: _Lang('登录'),
				url: 'login' + langExt + '.html',
				msg: _Lang("页面正在加载，请稍等") + "...",
				foot: false,
				big: false
			}, null);
		});
	}

	//当前页面语言扩展（lang/en.js 里 langExt = "_en"，lang/ch.js 里为空）：单点登录据此回跳英文页、失败时跳英文提示页
	function ssoLangExt(){
		return (typeof langExt != "undefined" && langExt == "_en") ? "_en" : "";
	}

	//读取单点登录配置：autoRedirect 且有启用的认证源 → 直接跳转（不回调）；否则回调继续弹登录框
	function ssoAutoRedirect(onContinue){
		$.ajax({
			url : "/DocSystem/Sso/providers.do",
			type : "post",
			dataType : "json",
			data : {},
			success : function (ret) {
				try{
					if(ret.status == "ok" && ret.data && ret.data.autoRedirect && ret.data.providers && ret.data.providers.length > 0){
						var target = window.location.pathname + window.location.search;
						if(window.location.pathname.indexOf("/web/index") >= 0){
							target = "/DocSystem/web/projects" + ssoLangExt() + ".html";
						}
						window.location.href = ret.data.providers[0].loginUrl + (ssoLangExt() == "_en" ? "&lang=en" : "") + "&redirect=" + encodeURIComponent(target);
						return;	//跳转中，不再弹登录框
					}
				}catch(e){
					console.log("ssoAutoRedirect error", e);
				}
				onContinue();
			},
			error : function () {
				onContinue();
			}
		});
	}
	
	function showRegisterPanel(){
		console.log("showRegisterPanel");
		bootstrapQ.dialog({
			id: "register",
			url: 'register' + langExt + '.html',
			title: _Lang('注册'),
			msg: _Lang("页面正在加载，请稍等") + "...",
			foot: false,
			big: false
		}, null);
	}
	
	function showAddFirstAdminUserPanel(){
		console.log("showAddFirstAdminUserPanel");
		bootstrapQ.dialog({
			id: "addFirstAdminUser",
			url: 'addFirstAdminUser' + langExt + '.html',
			title: _Lang('添加系统管理员'),
			msg: _Lang("页面正在加载，请稍等") + "...",
			foot: false,
			big: true
		}, null);
	}
	
	//退出登录
	function logout()
	{
		console.log("logout");
        $.ajax({
            url : "/DocSystem/User/logout.do",
            type : "post",
            dataType : "json",
            //英文站带上 lang=en：统一注销后认证中心回跳英文首页
            data : ssoLangExt() == "_en" ? {lang : "en"} : {},
            success : function (ret) {
                if( "ok" == ret.status ){
                	console.log("已退出登录");
                	//单点登录统一注销：后端返回认证中心注销地址时跳转过去，由认证中心注销后再回跳首页
                	if(ret.data && ret.data.ssoLogoutUrl){
                		window.location.href = ret.data.ssoLogoutUrl;
                		return;
                	}
                	//document.location.reload();
                	var url = window.location.href;
                	window.location.href = url;	//刷新页面
                }else {
                    alert("错误："+ret.msgInfo);
                }
            },
            error : function () {
                alert("服务器异常:退出登录失败");
            }
        });
    }
	
	//This  function
	function ShowUserInfo(user)
	{
		console.log("ShowUserInfo user:", user);
		if((typeof(user.img)=="undefined") || (user.img == ""))
		{
			//使用默认图片
			console.log("use default img");
			//$("#userImg").attr('src',"images/default/defaultHeadPic.png"); 
		}
		else	//使用用户自定义头像
		{
			var userImgUrl = getUserImgUrl(user.img);
			$("#userImg").attr('src',userImgUrl); 
		}
		$('#userImgDiv').show();
		$('#userInfoDiv > a >span:first-child').text(user.name);
		$('#userInfoDiv').show();
	}
	
	function getUserImgUrl(imgName)
	{
		return "/DocSystem/User/getUserImg.do?fileName=" + imgName;
	}
	
	function UserImgErrHandler()
	{
		console.log("UserImgErrorHandler");
		$("#userImg").attr('src',"images/default/defaultHeadPic.png"); 
	}
	