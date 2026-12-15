//TODO: 个人版本地文件编辑公共逻辑：入口接口调用 + 按openDoc全类型分发（openLocalFile.html与testOpenLocalFile.html共用）
//TODO: 依赖页面先引入 jquery/common.js/base64.js/DocSys.js，并提供loading转场结构 #loadingPanel（.spinner/#loadingText/#loadingSubText/#loadingError/#btnBack）
var LocalFileCommon = (function () {

	//打开本地文件（fileLink为URLSafe Base64(UTF-8文件路径)）
	function openByLink(fileLink)
	{
		//TODO: 只读类型（图片/视频/音频/PDF/压缩包）走直读链路：不拷贝进编辑缓存仓库，查看器直接读磁盘原文件
		var name = getFileNameFromLink(fileLink);
		var suffix = getFileSuffix(name);
		if(isPicture(suffix) || isVideo(suffix) || isAudio(suffix) || isPdf(suffix) || isZip(suffix))
		{
			openLocalReadOnlyDoc(fileLink, name, suffix);
			return;
		}

		showLoading("正在打开 " + name + " ...", "首次打开较大文件时同步需要一些时间，请稍候");
		$.ajax({
			url : "/DocSystem/Doc/getDocInfoForLocalFileEdit.do",
			type : "post",
			dataType : "json",
			data : {
				fileLink: fileLink,
			},
			success : function (ret) {
				console.log("LocalFileCommon openByLink ret", ret);
				if("ok" == ret.status)
				{
					openLocalDoc(ret.data, ret.dataEx);
				}
				else
				{
					showLoadingError(ret.msgInfo);
				}
			},
			error : function () {
				showLoadingError("服务器异常");
			}
		});
	}

	//TODO: 只读文件直读分发（localFileEdit=1标记个人版直读模式，查看器页面据此改走磁盘直读接口）
	//注意：不传name参数（中文与getQueryString的unescape解码不兼容），各查看器从fileLink解析文件名
	function openLocalReadOnlyDoc(fileLink, name, suffix)
	{
		var page = "";
		if(isPicture(suffix))
		{
			page = "imageListViewer.html";	//支持同级目录图片切换（直读模式下列表来自磁盘目录）
		}
		else if(isVideo(suffix))
		{
			page = "videoViewer.html";
		}
		else if(isAudio(suffix))
		{
			page = "audio.html";
		}
		else if(isPdf(suffix))
		{
			//pdfViewer原生支持fileLink参数（直读URL为纯ASCII，encodeURIComponent后getQueryString可正确解码）
			window.location.href = "/DocSystem/web/pdfViewer.html?fileLink=" + encodeURIComponent(buildLocalDiskFileLink(fileLink));
			return;
		}
		else if(isZip(suffix))
		{
			page = "zipViewer.html";
		}

		console.log("openLocalReadOnlyDoc page:" + page + " fileLink:" + fileLink);
		window.location.href = "/DocSystem/web/" + page + "?localFileEdit=1&fileLink=" + fileLink;
	}

	//TODO: 个人版直读文件访问链接（与后端downloadLocalDiskFileForLocalFileEdit.do对应）
	function buildLocalDiskFileLink(fileLink)
	{
		return "/DocSystem/Doc/downloadLocalDiskFileForLocalFileEdit.do?fileLink=" + fileLink;
	}

	function openLocalDoc(doc, extras)
	{
		if(doc == null || extras == null)
		{
			showLoadingError("获取文件信息失败");
			return;
		}

		//TODO: 组装docInfo（编辑身份与权限由后端签发：authCode/userId/userName/editEn/downloadEn）
		var docInfo = {};
		docInfo.vid = doc.vid;
		docInfo.docId = doc.docId;
		docInfo.path = doc.path;
		docInfo.name = doc.name;
		docInfo.docType = 1;
		docInfo.fileSuffix = getFileSuffix(doc.name);
		docInfo.authCode = extras.authCode;
		docInfo.userId = extras.userId;
		docInfo.userName = extras.userName;
		docInfo.editEn = extras.editEn;
		docInfo.downloadEn = extras.downloadEn;
		document.title = doc.name;
		$("#loadingText").text("正在打开 " + doc.name + " ...");

		//TODO: 按文件类型分发到对应页面（编辑器/查看器页面打开后自行取数据加载）
		var suffix = docInfo.fileSuffix;
		var page = "";
		if(isPicture(suffix))
		{
			page = "imageListViewer.html";
		}
		else if(isVideo(suffix))
		{
			page = "videoViewer.html";
		}
		else if(isAudio(suffix))
		{
			page = "audio.html";
		}
		else if(isPdf(suffix))
		{
			page = "pdfViewer.html";
		}
		else if(isOffice(suffix))
		{
			page = "office.html";
		}
		else if(isMarkdown(suffix))
		{
			page = "stackedit.html";
		}
		else if(isText(suffix))
		{
			page = "ace.html";
		}
		else if(isZip(suffix))
		{
			page = "zipViewer.html";
		}
		else if(isBinary(suffix) || isCad(suffix))
		{
			showLoadingError("该文件类型暂不支持在浏览器中打开：" + doc.name);
			return;
		}
		else
		{
			//TODO: 未知类型默认按文本打开（与openDoc的showUnknownFile行为一致）
			page = "ace.html";
		}

		var urlParamStr = buildRequestParamStrForDoc(docInfo);
		console.log("openLocalDoc page:" + page + " urlParamStr:" + urlParamStr);

		//TODO: 当前页面内导航打开，避免浏览器弹窗拦截（入口页无需保留）
		window.location.href = "/DocSystem/web/" + page + "?" + urlParamStr;
	}

	function getFileNameFromLink(fileLink)
	{
		try
		{
			var path = base64_urlsafe_decode(fileLink);
			if(path && path != "")
			{
				return path.substring(path.replace(/\\/g, "/").lastIndexOf("/") + 1);
			}
		}
		catch(e)
		{
			console.log("getFileNameFromLink error", e);
		}
		return "文件";
	}

	//loading转场显示（表单等页面自有面板的显隐由各页面自理）
	function showLoading(text, subText)
	{
		$("#loadingPanel").show();
		$("#loadingError").text("");
		$("#btnBack").hide();
		$(".spinner").show();
		$("#loadingText").text(text);
		$("#loadingSubText").text(subText || "");
	}

	function showLoadingError(errorInfo)
	{
		$(".spinner").hide();
		$("#loadingText").text("打开失败");
		$("#loadingSubText").text("");
		$("#loadingError").text(errorInfo);
		$("#loadingError").css("color", "#e74c3c");
		$("#btnBack").show();
	}

	//开放给外部的调用接口
	return {
		openByLink: function(fileLink){
			openByLink(fileLink);
		},
		showLoading: function(text, subText){
			showLoading(text, subText);
		},
		showLoadingError: function(errorInfo){
			showLoadingError(errorInfo);
		},
		getFileNameFromLink: function(fileLink){
			return getFileNameFromLink(fileLink);
		},
	};
})();
