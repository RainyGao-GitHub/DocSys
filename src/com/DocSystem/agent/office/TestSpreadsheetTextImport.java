package com.DocSystem.agent.office;

import com.DocSystem.websocket.office.common.NSCommon.nullable;

public class TestSpreadsheetTextImport {
    public static void main(String[] args) {
        String[][] cases = {{" 订单-001","订单-001"},{" 订单-001 ","订单-001"},
                {"   A","A"},{" ",""},{"\r\n A \r\n","A"},
                {"订单\t001","订单\t001"},{"订单\n001","订单\n001"},
                {" 😀001 ","😀001"}};
        for (String[] pair : cases) for (int space : new int[]{0,1}) {
            nullable<String> value = new nullable<String>(pair[0]);
            SpreadsheetImportSupport.readText(value,space);
            if (!(space == 1 ? pair[0] : pair[1]).equals(value.m_pPointer)) throw new AssertionError("Whitespace changed text: "+pair[0]);
        }
        SpreadsheetImportSupport.readText(null,0);
        nullable<String> empty = new nullable<String>();
        SpreadsheetImportSupport.readText(empty,1);
        if (!"".equals(empty.m_pPointer)) throw new AssertionError("Uninitialized text");
        System.out.println("Spreadsheet text import: 18 checks passed");
    }
}
