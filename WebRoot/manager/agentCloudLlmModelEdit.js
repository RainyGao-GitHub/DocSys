//全局大模型（云端配置）：模型「新增/编辑」弹窗
//
//依赖 main.js 中的：
//  gAgentCloudConfig / gEditingAgentCloudLlmIndex / gAgentCloudLlmSettingsError
//  validateAgentCloudLlmModel(model) —— 前端校验
//  applyAgentCloudLlmModelEditResult(model) —— 回写到内存列表并重绘（不落盘，页面"保存"统一落盘）

function closeAgentCloudLlmModelEditModal(){
	$("#agentCloudLlmModelEdit").modal("hide");
}

//高级参数显隐（只有勾选「使用高级参数」才展示与写入）
function onToggleAgentCloudLlmModelAdvanced(){
	if($("#aclUseAdvanced").prop("checked"))
	{
		$("#aclAdvancedBlock").show();
	}
	else
	{
		$("#aclAdvancedBlock").hide();
	}
}

//收集表单 → 模型对象（apiKey 留空时由 main.js 的 apply 回填原值）
function collectAgentCloudLlmModelEdit(){
	return {
		name : $.trim($("#aclName").val()),
		key : $.trim($("#aclKey").val()),
		modelName : $.trim($("#aclModelName").val()),
		endpoint : $.trim($("#aclEndpoint").val()),
		apiKey : $("#aclApiKey").val(),
		rate : $("#aclRate").val(),
		supportsVision : $("#aclSupportsVision").prop("checked"),
		enabled : $("#aclEnabled").prop("checked"),
		settings : collectAclSettings()
	};
}

//高级参数：temperature / maxTokens + 「每行一个 键=值」
function collectAclSettings(){
	if(!$("#aclUseAdvanced").prop("checked"))
	{
		return {};
	}
	var settings = {};
	if($("#aclSupportsVision").prop("checked"))
	{
		settings["supportsVision"] = "true";
	}
	var temperature = $.trim($("#aclTemperature").val());
	if(temperature != ""){
		settings["temperature"] = temperature;
	}
	var maxTokens = $.trim($("#aclMaxTokens").val());
	if(maxTokens != ""){
		settings["maxTokens"] = maxTokens;
	}
	var text = $("#aclSettings").val();
	if(text != null && text != ""){
		var lines = text.split("\n");
		for(var i=0; i<lines.length; i++){
			var line = $.trim(lines[i]);
			if(line == ""){
				continue;
			}
			var pos = line.indexOf("=");
			if(pos <= 0){
				gAgentCloudLlmSettingsError = "高级参数格式错误：[" + line + "] 应为 键=值";
				return settings;
			}
			settings[$.trim(line.substring(0, pos))] = $.trim(line.substring(pos + 1));
		}
	}
	return settings;
}

function saveAgentCloudLlmModelEdit(){
	gAgentCloudLlmSettingsError = "";
	var model = collectAgentCloudLlmModelEdit();
	var error = validateAgentCloudLlmModel(model);
	if(error != null){
		showErrorMessage(error);
		return;
	}
	applyAgentCloudLlmModelEditResult(model);
	closeAgentCloudLlmModelEditModal();
}

//页面初始化
$(function(){
	console.log("agentCloudLlmModelEdit page init");
});
