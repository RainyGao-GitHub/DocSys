import re
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
FAIL = re.compile(r'''\bfail\(\s*(['"])([A-Z][A-Z0-9_]+)\1''')
ACTION = re.compile('请|重读|读取|重新|选择|使用|填写|检查|保留|移除|设置|等待|复制|指定|传入|增加|拆分|取消|清除|提供|改选|写入|核对|使用|解除|用目标|恢复|重开|等长|适用于|只能|须|需要|选同一|只选|只支持')
GENERIC = re.compile('^(请)?核对(目标、参数|最新读回|目标和操作参数)|^重新读取当前状态后检查操作参数')


def section(source, start, end):
    start_at = source.index(start)
    return source[start_at:source.index(end, start_at + len(start))]


def messages(block):
    result = {}
    pending = []
    for line in block.splitlines():
        cases = re.findall(r'case "([A-Z][A-Z0-9_]+)"', line)
        pending.extend(cases)
        guard = re.search(r'if \(.*?(?:equals\(code\)|contains\(code\)|code ===).*', line)
        if guard:
            pending.extend(re.findall(r"['\"]([A-Z][A-Z0-9_]+)['\"]", guard[0]))
        prop = re.search(r"\b([A-Z][A-Z0-9_]+):(?=['\"])", line)
        if prop:
            pending.append(prop[1])
        phrases = re.findall(r"['\"]([^'\"]*[\u4e00-\u9fff][^'\"]*)['\"]", line)
        if pending and phrases:
            result.update(dict.fromkeys(pending, phrases[-1]))
            pending.clear()
        if 'default:' in line or 'break;' in line:
            pending.clear()
    return result


class FailureCodeLint(unittest.TestCase):
    def test_every_plugin_failure_code_has_actionable_mapping(self):
        factory = (ROOT / 'src/com/DocSystem/agent/tool/OfficeToolFactory.java').read_text()
        common = messages(section(factory, 'private static String officeFailure', 'private static final java.util.List<String> RANGE_EDITS'))
        failures = []
        for name in ('plugin.js', 'spreadsheet.js', 'presentation.js'):
            source = (ROOT / 'WebRoot/web/static/sdkjs-plugins/docsys-ai' / name).read_text()
            if name == 'plugin.js':
                mapping = messages(section(factory, 'if (docx && "failed"', 'results.add(receipt)'))
            elif name == 'spreadsheet.js':
                mapping = messages(section(factory, 'private static String spreadsheetFailure', 'private static ToolResult editResult'))
                mapping.update(messages(section(source, 'var bandMessages', 'function rowNumber')))
                mapping['SHEET_PROTECTED'] = re.search(r'String blocked = .*?"([^"]+)"', factory)[1] + '获得授权后先解除保护。'
            else:
                block = section(source, 'function operationMessage', 'function characterRange')
                mapping = messages(block)
                mapping['CONFLICT'] = re.search(r"return '([^']*重新读取[^']*)' \+ expected", block)[1]
            mapping = {**common, **mapping}
            codes = {code for _, code in FAIL.findall(source)}
            self.assertTrue(codes)
            for code in sorted(codes):
                message = mapping.get(code, '')
                if not message or not ACTION.search(message) or GENERIC.search(message):
                    failures.append(f'{name}: {code}: {message or "missing message"}')
        self.assertFalse(failures, chr(10).join(failures))


if __name__ == '__main__':
    unittest.main()
