//cookie操作接口
function setCookie(name, value, iDay) 
{
    var oDate=new Date();
     
    oDate.setDate(oDate.getDate()+iDay);
     
    document.cookie=name+'='+encodeURIComponent(value)+';expires='+oDate;
}
 
function getCookie(name)
{
    var arr=document.cookie.split('; ');
    var i=0;
    for(i=0;i<arr.length;i++)
    {
        //arr2->['username', 'abc']
        var arr2=arr[i].split('=');
         
        if(arr2[0]==name)
        {  
            var getC = decodeURIComponent(arr2[1]);
            return getC;
        }
    }
     
    return '';
}
 
function removeCookie(name)
{
    setCookie(name, '1', -1);
}

//登录页面初始化操作
function LoginPageInit()
{
	//console.log($.cookie("dsuser"));
	//Set the event handler for keydown
	console.log("LoginPageInit() Set the event handler for keydown");
	document.onkeydown=function(event)
	{
		//浏览器兼容性处理
		var e = event || window.event || arguments.callee.caller.arguments[0];
		EnterKeyListenerForLogin(e);	
	}	

	//单点登录按钮
	SsoLoginInit();
}

//单点登录：读取启用中的认证源并渲染按钮（后端 /DocSystem/Sso/providers.do；未启用时整块不显示）
function SsoLoginInit()
{
	$.ajax({
		url : "/DocSystem/Sso/providers.do",
		type : "post",
		dataType : "json",
		data : {},
		success : function (ret) {
			if(ret.status != "ok" || !ret.data){
				return;
			}
			var data = ret.data;
			//管理员关闭了本地账号登录：登录框里只留 SSO 按钮
			if(data.localLoginEnabled === false){
				$("#ordLogin").hide();
			}
			var providers = data.providers || [];
			if(providers.length == 0){
				return;
			}
			//登录成功后回到当前页（首页直接进仓库列表；英文站回到英文页）
			var target = window.location.pathname + window.location.search;
			if(window.location.pathname.indexOf("/web/index") >= 0){
				target = "/DocSystem/web/projects" + ((typeof langExt != "undefined" && langExt == "_en") ? "_en" : "") + ".html";
			}
			//英文站带上 &lang=en：登录失败时后端跳英文提示页
			var langParam = (typeof langExt != "undefined" && langExt == "_en") ? "&lang=en" : "";
			var html = "";
			for(var i = 0; i < providers.length; i++){
				var one = providers[i];
				var name = ssoEscapeHtml(one.name);
				var url = one.loginUrl + langParam + "&redirect=" + encodeURIComponent(target);
				html += '<a class="sso-btn" href="' + url + '" title="' + name + '">' + _Lang("使用 {name} 登录").replace("{name}", name) + '</a>';
			}
			$("#ssoLoginBtnList").html(html);
			$("#ssoLoginBtns").show();
		}
	});
}

function ssoEscapeHtml(text)
{
	return String(text == null ? "" : text).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
}

function showLogin(text){
	$(".loginModal2").fadeIn("slow");
	$("#userName").focus();
}

function closeLogin(){
	$(".loginModal2").fadeOut("slow");
}

//回车键监听函数
function EnterKeyListenerForLogin(e){
	//var event=arguments.callee.caller.arguments[0]||window.event;//消除浏览器差异  
 	if (e.keyCode == 13){  
 		login();
 	}  
}

//登录按键处理函数
function login(){
	var rememberMe = $('input[name="rememberMe"]').is(':checked')? 1: 0;
	$.ajax({
        url : "/DocSystem/User/login.do",
        type : "post",
        dataType : "json",
        data : {
             userName : $('input[name="userName"]').val(),
             pwd : base64_encode($('input[name="pwd"]').val()),
             rememberMe : rememberMe,
        },
        success : function (ret) {
            if( "ok" == ret.status ){
            	console.log("登录成功");
            	login_user = $('input[name="userName"]').val();
            	//document.location.reload();
            	if(gShareId)
            	{
            		gShareId = undefined;
            		updateUrl();
            	}
            	var url = window.location.href;               	
            	window.location.href = url;	//刷新页面
            }else {
            	showErrorMessage({
            		id: "idAlertDialog",	
            		title: _Lang("提示"),
            		okbtn: _Lang("确定"),
            		msg: _Lang("登录失败", " : ", ret.msgInfo),
            	});
            	
            	if(ret.data == "needCheckDBSetting")
            	{
	            		window.location.href='/DocSystem/'
            	}
            }
        },
        error : function () {
        	showErrorMessage({
        		id: "idAlertDialog",	
        		title: _Lang("提示"),
        		okbtn: _Lang("确定"),
        		msg: _Lang("登录失败", ":", "服务器异常"),
        	});
        }
    });
}
