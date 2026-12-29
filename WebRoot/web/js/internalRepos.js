//系统内部仓库（个人版编辑服务仓库/协同编辑服务仓库）前端访问控制
//说明：仅超级管理员可见并分组显示，进入前需二次密码校验（重输登录密码，本会话内有效）
var gInternalReposNames = ["个人版编辑服务仓库", "协同编辑服务仓库"];

//是否系统内部仓库
function isInternalRepos(repos)
{
	if(!repos || !repos.name)
	{
		return false;
	}
	return gInternalReposNames.indexOf(repos.name) >= 0;
}

//是否超级管理员（type==2）
function isSuperAdminUser(user)
{
	return user && user.type == 2;
}

//本会话内是否已通过系统仓库二次校验
function isInternalReposAccessVerified()
{
	try{
		return sessionStorage.getItem("docsysInternalReposVerified") == "1";
	}catch(e){
		return false;
	}
}

//标记本会话内已通过系统仓库二次校验
function setInternalReposAccessVerified()
{
	try{
		sessionStorage.setItem("docsysInternalReposVerified", "1");
	}catch(e){
	}
}

//从仓库列表进入系统仓库（projects页面点击入口）
function openInternalRepos(reposId, reposName)
{
	console.log("openInternalRepos() vid:" + reposId + " name:" + reposName);
	var page = "project" + langExt + ".html";
	showInternalReposPwdConfirm(reposName, function(){
		setInternalReposAccessVerified();
		window.location.href = page + "?vid=" + reposId;
	}, null);
}

//进入系统仓库前的二次密码校验弹窗（重输登录密码，防止误入）
function showInternalReposPwdConfirm(reposName, okCallback, cancelCallback)
{
	//避免重复叠加弹窗
	$("#internalReposPwdDialog").remove();

	var html = ""
		+ "<div class='modal fade' id='internalReposPwdDialog' tabindex='-1' role='dialog' aria-hidden='true'>"
		+ "<div class='modal-dialog' style='width:400px;'>"
		+ "<div class='modal-content'>"
		+ "<div class='modal-header'>"
		+ "<button type='button' class='close' data-dismiss='modal' aria-hidden='true'>&times;</button>"
		+ "<h4 class='modal-title'>" + _Lang("安全校验") + "</h4>"
		+ "</div>"
		+ "<div class='modal-body'>"
		+ "<div style='margin-bottom:8px;'>" + _Lang("正在进入系统仓库") + " [" + reposName + "]<br>" + _Lang("请输入登录密码") + ":</div>"
		+ "<input type='password' class='form-control' id='internalReposPwdInput' autocomplete='new-password' style='display:block;width:100%;'>"
		+ "</div>"
		+ "<div class='modal-footer'>"
		+ "<button type='button' class='mxs-btn mxs-btn--default' data-dismiss='modal'>" + _Lang("取消") + "</button>"
		+ "<button type='button' class='mxs-btn mxs-btn--primary' id='internalReposPwdOkBtn'>" + _Lang("确定") + "</button>"
		+ "</div>"
		+ "</div></div></div>";

	$("body").append(html);

	var verified = false;
	$("#internalReposPwdDialog").modal({backdrop: "static"});
	$("#internalReposPwdInput").focus();

	//回车提交
	$("#internalReposPwdInput").keydown(function(e){
		if(e.keyCode == 13)
		{
			$("#internalReposPwdOkBtn").click();
		}
	});

	$("#internalReposPwdOkBtn").click(function(){
		var pwd = $("#internalReposPwdInput").val();
		if(!pwd)
		{
			$("#internalReposPwdInput").focus();
			return;
		}
		//调用登录接口校验密码是否正确
		$.ajax({
			url : "/DocSystem/User/login.do",
			type : "post",
			dataType : "json",
			data : {
				userName : login_user.name,
				pwd : base64_encode(pwd),
				rememberMe : 0,
			},
			success : function (ret) {
				if("ok" == ret.status)
				{
					verified = true;
					$("#internalReposPwdDialog").modal("hide");
					okCallback && okCallback();
				}
				else
				{
					$("#internalReposPwdInput").val("").focus();
					bootstrapQ.msg({ msg: _Lang("密码错误", "!", ret.msgInfo), type: "error", time: 2000 });
				}
			},
			error : function () {
				bootstrapQ.msg({ msg: _Lang("服务器异常"), type: "error", time: 2000 });
			}
		});
	});

	$("#internalReposPwdDialog").on("hidden.bs.modal", function(){
		$(this).remove();
		if(!verified)
		{
			cancelCallback && cancelCallback();
		}
	});
}
