import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;

/** Independently authored financial workbooks, including the 1904 date system. */
public class FinanceWorkbookFixture {
    public static void main(String[] args) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            boolean date1904 = args[1].contains("1904");
            book.getCTWorkbook().getWorkbookPr().setDate1904(date1904);
            XSSFSheet sheet = book.createSheet("费用台账");
            XSSFSheet summary = book.createSheet("预算汇总");
            XSSFSheet notes = book.createSheet("说明");
            XSSFFont font = book.createFont(); font.setFontName("Arial"); font.setFontHeightInPoints((short)11);
            XSSFCellStyle normal = book.createCellStyle(); normal.setFont(font);
            XSSFCellStyle money = book.createCellStyle(); money.cloneStyleFrom(normal); money.setDataFormat(book.createDataFormat().getFormat("￥#,##0.00;[Red]-￥#,##0.00"));
            XSSFCellStyle date = book.createCellStyle(); date.cloneStyleFrom(normal); date.setDataFormat((short)14);
            XSSFCellStyle percent = book.createCellStyle(); percent.cloneStyleFrom(normal); percent.setDataFormat((short)10);
            XSSFCellStyle heading = book.createCellStyle(); heading.cloneStyleFrom(normal); heading.setFillForegroundColor(IndexedColors.LIGHT_CORNFLOWER_BLUE.getIndex()); heading.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            XSSFCellStyle datetime = book.createCellStyle(); datetime.cloneStyleFrom(normal); datetime.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));
            XSSFCellStyle duration = book.createCellStyle(); duration.cloneStyleFrom(normal); duration.setDataFormat(book.createDataFormat().getFormat("[h]:mm:ss"));
            for (int col=0;col<8;col++) sheet.setColumnWidth(col, (col==0?22:col==7?26:16)*256);
            for (int row=0;row<11;row++) {
                XSSFRow r=sheet.createRow(row); r.setHeightInPoints(24);
                for(int col=0;col<8;col++) r.createCell(col).setCellStyle(normal);
            }
            sheet.getRow(0).getCell(0).setCellValue("青禾项目费用台账");
            if(args[1].contains("merged")) sheet.addMergedRegion(new CellRangeAddress(0,0,0,7));
            sheet.getRow(1).getCell(0).setCellValue("2026年11月报销核对");
            String[] headers={"项目","发生日期","付款日期","数量","未税单价","税率","含税金额","备注"};
            for(int col=0;col<8;col++){sheet.getRow(2).getCell(col).setCellValue(headers[col]);sheet.getRow(2).getCell(col).setCellStyle(heading);}
            String[] names={"联调连接线","测试存储卡","会议支持"};
            double[] quantities={12,3,2}, prices={35,88,120}, taxes={0.13,0.13,0.06};
            for(int i=0;i<3;i++){
                int row=i+3; XSSFRow r=sheet.getRow(row);r.getCell(0).setCellValue(names[i]);
                r.getCell(1).setCellValue(46338+i-(date1904?1462:0));r.getCell(1).setCellStyle(date);
                r.getCell(2).setCellValue(46342+i-(date1904?1462:0));r.getCell(2).setCellStyle(date);
                r.getCell(3).setCellValue(quantities[i]);r.getCell(4).setCellValue(prices[i]);r.getCell(4).setCellStyle(money);
                r.getCell(5).setCellValue(taxes[i]);r.getCell(5).setCellStyle(percent);
                r.getCell(6).setCellFormula("ROUND(D"+(row+1)+"*E"+(row+1)+"*(1+F"+(row+1)+"),2)");r.getCell(6).setCellStyle(money);
                r.getCell(7).setCellValue(i==0?"凭证00123":i==1?"未付款":"已付款");
            }
            sheet.getRow(6).getCell(0).setCellValue("合计");sheet.getRow(6).getCell(6).setCellFormula("SUM(G4:G6)");sheet.getRow(6).getCell(6).setCellStyle(money);
            sheet.getRow(8).getCell(0).setCellValue("登记时间");sheet.getRow(8).getCell(1).setCellValue(46339.625-(date1904?1462:0));sheet.getRow(8).getCell(1).setCellStyle(datetime);
            sheet.getRow(9).getCell(0).setCellValue("累计测试时长");sheet.getRow(9).getCell(1).setCellValue(1.5);sheet.getRow(9).getCell(1).setCellStyle(duration);
            sheet.getRow(10).getCell(0).setCellValue("退款");sheet.getRow(10).getCell(6).setCellValue(-56.5);sheet.getRow(10).getCell(6).setCellStyle(money);
            sheet.createFreezePane(1,3);
            if(args[1].contains("letter")) sheet.getPrintSetup().setPaperSize(PrintSetup.LETTER_PAPERSIZE);
            if(args[1].contains("a4")) sheet.getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);
            for(int i=0;i<3;i++){XSSFRow r=summary.createRow(i);r.createCell(0).setCellValue(new String[]{"预算","费用合计","剩余预算"}[i]);r.createCell(1).setCellStyle(money);}
            summary.getRow(0).getCell(1).setCellValue(2000);summary.getRow(1).getCell(1).setCellFormula("'费用台账'!G7");summary.getRow(2).getCell(1).setCellFormula("B1-B2");
            summary.setColumnWidth(0,24*256);summary.setColumnWidth(1,20*256);
            notes.createRow(0).createCell(0).setCellValue("日期须保留，金额为含税；数量调整不得覆盖公式。");
            if(args[1].contains("precision")){sheet.getRow(3).getCell(4).setCellValue(0.1+0.2);sheet.getRow(3).getCell(5).setCellValue(0.065);}
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            try(OutputStream output=Files.newOutputStream(Paths.get(args[0]),StandardOpenOption.CREATE_NEW)){book.write(output);}
        }
    }
}
