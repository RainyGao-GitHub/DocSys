package com.DocSystem.agent.tool;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** Decimal arithmetic only; no script engine, variables, files or network. */
public final class DecimalCalculator {
    private DecimalCalculator() { }

    public static ToolDefinition tool() {
        JSONObject schema = JSON.parseObject("{type:'object',properties:{expression:{type:'string',maxLength:1024,description:'十进制数字、加减乘除(+ - * /)及括号；税率13%写0.13。保留来源中的正负号，不支持变量、函数、科学计数或货币符号'},scale:{type:'integer',minimum:0,maximum:12,description:'可选的最终小数位数，HALF_UP四舍五入；省略时不额外舍入'}},required:['expression'],additionalProperties:false}");
        return ToolDefinition.builder("calculate",
                "只读十进制计算，用于核对金额、税额、差值及预算，返回原表达式和结果。若结果要写进 Excel 并由表内数据推导，直接写可重算的公式，分组求和用 SUMIF 或 SUMIFS。加减乘法精确计算，除法最多34位有效数字，最终舍入仅在指定scale时执行。先根据来源确定正负号和业务口径。", args -> {
            try {
                if (!(args.get("expression") instanceof String)) throw new IllegalArgumentException("expression必须是字符串");
                for (String key : args.keySet()) if (!"expression".equals(key) && !"scale".equals(key))
                    throw new IllegalArgumentException("不支持的参数：" + key);
                String expression = args.getString("expression");
                BigDecimal value = new Parser(expression).parse();
                JSONObject data = new JSONObject(true);
                data.put("expression", expression);
                data.put("unroundedResult", value.stripTrailingZeros().toPlainString());
                data.put("divisionPrecision", 34);
                if (args.containsKey("scale")) {
                    Object scale = args.get("scale");
                    if (!(scale instanceof Number)) throw new IllegalArgumentException("scale必须是0到12的整数");
                    BigDecimal digits = new BigDecimal(scale.toString());
                    if (digits.signum() < 0 || digits.compareTo(BigDecimal.valueOf(12)) > 0 || digits.stripTrailingZeros().scale() > 0)
                        throw new IllegalArgumentException("scale必须是0到12的整数");
                    value = value.setScale(digits.intValueExact(), RoundingMode.HALF_UP);
                    data.put("scale", digits.intValueExact()); data.put("roundingMode", "HALF_UP");
                } else value = value.stripTrailingZeros();
                data.put("result", value.toPlainString());
                return ToolResult.ok(data.toJSONString(), data);
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                return ToolResult.error("计算失败：" + invalid.getMessage());
            }
        }).parameters(schema).build();
    }

    private static final class Parser {
        private final String text;
        private int index;
        Parser(String text) {
            if (text.isEmpty() || text.length() > 1024) throw new IllegalArgumentException("表达式长度须为1到1024字符");
            this.text = text;
        }
        BigDecimal parse() {
            BigDecimal value = sum(0);
            space();
            if (index != text.length()) throw new IllegalArgumentException("不支持的字符或缺少运算符，位置" + index);
            return value;
        }
        private void space() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
        }
        private boolean take(char token) {
            space();
            if (index < text.length() && text.charAt(index) == token) { index++; return true; }
            return false;
        }
        private BigDecimal sum(int depth) {
            BigDecimal value = product(depth);
            while (true) {
                if (take('+')) value = value.add(product(depth));
                else if (take('-')) value = value.subtract(product(depth));
                else return value;
            }
        }
        private BigDecimal product(int depth) {
            BigDecimal value = atom(depth);
            while (true) {
                if (take('*')) value = value.multiply(atom(depth));
                else if (take('/')) {
                    BigDecimal divisor = atom(depth);
                    if (divisor.signum() == 0) throw new IllegalArgumentException("除数不能为0");
                    value = value.divide(divisor, MathContext.DECIMAL128);
                } else return value;
            }
        }
        private BigDecimal atom(int depth) {
            if (depth > 32) throw new IllegalArgumentException("括号及符号嵌套最多32层");
            if (take('+')) return atom(depth + 1);
            if (take('-')) return atom(depth + 1).negate();
            if (take('(')) {
                BigDecimal value = sum(depth + 1);
                if (!take(')')) throw new IllegalArgumentException("缺少右括号");
                return value;
            }
            space(); int start = index;
            while (index < text.length() && ((text.charAt(index) >= '0' && text.charAt(index) <= '9') || text.charAt(index) == '.')) index++;
            if (index == start) throw new IllegalArgumentException("缺少数字，位置" + index);
            String literal = text.substring(start, index);
            if (!literal.matches("(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)")) throw new IllegalArgumentException("无效十进制数字");
            return new BigDecimal(literal);
        }
    }
}
