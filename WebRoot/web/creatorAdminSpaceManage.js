var CreatorAdminSpaceManage = (function () {
    /*全局变量*/
    var reposId;
	var entries = [];	//列表数据（用于按索引操作）

	function creatorAdminSpaceManagePageInit(_reposId)
	{
		console.log("creatorAdminSpaceManagePageInit _reposId:" + _reposId);
		reposId = _reposId;
		showCreatorAdminFlagList();
	}

	function addCreatorAdminFlag()
	{
		console.log("addCreatorAdminFlag()");
		var path = $("#creatorAdminPath").val();
		if(path == null || path.trim() == "")
		{
			showErrorMessage({
	    		id: "idAlertDialog",
	    		title: _Lang("提示"),
	    		okbtn: _Lang("确定"),
	    		msg: _Lang("请输入目录路径") + "!",
	    	});
			return;
		}
		path = path.trim();
		if(path == "/")
		{
			path = "";
		}
		else if(path.charAt(0) == "/")
		{
			path = path.substring(1);
		}
		var node = {path: path, name: ""};
		setCreatorAdminFlag(node, 1);
	}

	//开启/关闭切换
	function toggleCreatorAdminFlag(index)
	{
		console.log("toggleCreatorAdminFlag() index:" + index);
		var entry = entries[index];
		var node = {path: entry.path, name: entry.name};
		setCreatorAdminFlag(node, entry.flag == 1 ? 0 : 1);
	}

	//移除条目（恢复由祖先目录决定）
	function removeCreatorAdminFlag(index)
	{
		console.log("removeCreatorAdminFlag() index:" + index);
		var entry = entries[index];
		var node = {path: entry.path, name: entry.name};
		setCreatorAdminFlag(node, 2);
	}

	function setCreatorAdminFlag(node, flag)
	{
		console.log("setCreatorAdminFlag() path:" + node.path + " name:" + node.name + " flag:" + flag);
	    $.ajax({
	        url : "/DocSystem/Doc/setCreatorAdminFlag.do",
	        type : "post",
	        dataType : "json",
	        data : {
	            reposId : gReposId,
	        	path: node.path,
	        	name: node.name,
	        	flag: flag,
	        },
	        success : function (ret) {
	            if( "ok" == ret.status ){
					//刷新列表
					showCreatorAdminFlagList();
	            	bootstrapQ.msg({
							msg : _Lang('设置成功！'),
							type : 'success',
							time : 2000,
					    });
	            }
	            else
	            {
	            	showErrorMessage(_Lang("设置失败", ":", ret.msgInfo));
	            }
	        },
	        error : function () {
	           	showErrorMessage(_Lang('设置失败', ':', '服务器异常'));
	        }
		});
	}

	function showCreatorAdminFlagList(){
	   	console.log("showCreatorAdminFlagList() reposId:" + reposId);

	    $.ajax({
	            url : "/DocSystem/Doc/getCreatorAdminFlagList.do",
	            type : "post",
	            dataType : "json",
	            data : {
	                reposId : reposId,
	                path : "",
	                name : "",
	            },
	            success : function (ret) {
	            	console.log("getCreatorAdminFlagList ret:", ret);
	                if( "ok" == ret.status ){
	                    showList(ret.data);
	                }
	                else
	                {
	                	showErrorMessage(_Lang('获取自治空间列表失败', ":", ret.msgInfo));
	                }
	            },
	            error : function () {
	               showErrorMessage(_Lang('获取自治空间列表失败', ":", '服务器异常'));
	            }
    	});

		//绘制列表
		function showList(data){
			console.log(data);
			entries = data || [];
			var c = $("#creatorAdminFlagList").children();
			$(c).remove();
			if(entries.length==0){
				$("#creatorAdminFlagList").append("<p>" + _Lang("暂无数据") + "</p>");
			}

			for(var i=0;i<entries.length;i++){
				var d = entries[i];
				var toggleBtn = d.flag == 1
					? "<a href='javascript:void(0)' onclick='CreatorAdminSpaceManage.toggleCreatorAdminFlag(" + i + ");' class='mxs-btn mxs-btn--default'>" + _Lang("关闭") + "</a>"
					: "<a href='javascript:void(0)' onclick='CreatorAdminSpaceManage.toggleCreatorAdminFlag(" + i + ");' class='mxs-btn mxs-btn--primary'>" + _Lang("开启") + "</a>";
				var removeBtn = "<a href='javascript:void(0)' onclick='CreatorAdminSpaceManage.removeCreatorAdminFlag(" + i + ");' class='mxs-btn mxs-btn--default' style='margin-left:5px;'>" + _Lang("移除") + "</a>";
				var statusText = d.flag == 1 ? "<span style='color:#67c23a;'>" + _Lang("已开启") + "</span>" : "<span style='color:#e6a23c;'>" + _Lang("已关闭") + "</span>";
				var dispPath = "/" + d.path + d.name;

				var se = "<li value="+ i +">"
					+"	<i class='cell select w5'>"
					+"		<input id='CreatorAdminEntrySelect"+i+"' value='"+ i +"' type='checkbox'/>"
					+"	</i> "
					+"	<i class='cell path w15'>"
					+"		<span class='path'>"
					+"			<a id='CreatorAdminEntry"+i+"' href='javascript:void(0)'>" + dispPath + "</a>"
					+"		</span>"
					+"	</i>"
					+"	<i class='cell status w15'>"
					+"		<span class='status'>"
					+"			<a id='CreatorAdminEntryStatus"+i+"' href='javascript:void(0)'>" + statusText + "</a>"
					+"		</span>"
					+"	</i>"
					+"	<i class='cell operation w10'>"
					+		toggleBtn + removeBtn
					+"	</i>"
					+"</li>";
				$("#creatorAdminFlagList").append(se);
			}
		}
	}

	//开放给外部的调用接口
    return {
        init: function(_reposId){
        	creatorAdminSpaceManagePageInit(_reposId);
        },
        addCreatorAdminFlag: function(){
        	addCreatorAdminFlag();
        },
        toggleCreatorAdminFlag: function(index){
        	toggleCreatorAdminFlag(index);
        },
        removeCreatorAdminFlag: function(index){
        	removeCreatorAdminFlag(index);
        },
    };
})();
