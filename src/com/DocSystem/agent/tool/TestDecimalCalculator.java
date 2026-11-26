package com.DocSystem.agent.tool;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

public class TestDecimalCalculator {
    public static void main(String[] args) {
        ToolRegistry tools = DocSysToolFactory.createReadOnlyRegistry(null);
        String[][] cases = {
            {"2000-(1027.32+(-56.50))", "1029.18"},
            {"(980+180)*12*1.13+200", "15929.6"},
            {"18000-(1090+190)*12", "2640"},
            {"0.1+0.2", "0.3"},
            {"2+3*4/-2", "-4"},
            {" .5 + (+1.25) ", "1.75"}
        };
        for (String[] item : cases) {
            JSONObject input = new JSONObject(); input.put("expression", item[0]);
            ToolResult result = tools.execute("calculate", input, false);
            if (!result.success || !item[1].equals(((JSONObject)result.data).getString("result"))) throw new AssertionError(item[0]);
        }
        ToolResult rounded = tools.execute("calculate",JSON.parseObject("{expression:'-1.005',scale:2}"),false);
        if (!rounded.success || !"-1.01".equals(((JSONObject)rounded.data).getString("result"))) throw new AssertionError("Rounding");
        ToolResult divided = tools.execute("calculate",JSON.parseObject("{expression:'1/3',scale:2}"),false);
        if (!divided.success || !"0.33".equals(((JSONObject)divided.data).getString("result"))) throw new AssertionError("Division");
        for (String expression : new String[]{"1/0","1+","1..2","(1+2","2(3)","Math.random()","1e99","13%"}) {
            JSONObject input = new JSONObject(); input.put("expression", expression);
            if (tools.execute("calculate",input,false).success) throw new AssertionError("Invalid expression accepted: "+expression);
        }
        if (tools.execute("calculate",JSON.parseObject("{expression:'1',scale:1.5}"),false).success) throw new AssertionError("Invalid scale");
        ToolDefinition tool = tools.find("calculate");
        if (tool.isWrite || tool.needsConfirm || tool.adminOnly || !tools.listForUser(false,true).contains(tool)) throw new AssertionError("Read-only availability");
        System.out.println("Decimal money calculations and rejected inputs passed");
    }
}
