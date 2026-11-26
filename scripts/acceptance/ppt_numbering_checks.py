"""Compare numbered-slide edits and original restoration independently of the SDK."""
import argparse
import json
import tempfile
from pathlib import Path
import zipfile
import xml.etree.ElementTree as E
from office_journey_checks import NS, check_original

parser = argparse.ArgumentParser()
parser.add_argument('--before', type=Path, required=True)
parser.add_argument('--after', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--expect-original', action='store_true')
args = parser.parse_args()
with tempfile.TemporaryDirectory() as folder:
    expected = args.before
    if not args.expect_original:
        with zipfile.ZipFile(args.before) as z:
            data = {name:z.read(name) for name in z.namelist()}
        root = E.fromstring(data['ppt/slides/slide2.xml'])
        paragraphs = root.findall('.//p:sp', NS)[1].findall('p:txBody/a:p', NS)
        assert len(paragraphs) == 3
        for p, text in zip(paragraphs, ['接口联调已复核。', '新增问题已登记。', '验收环境已就绪。']):
            nodes = p.findall('.//a:t', NS)
            assert len(nodes) == 1
            nodes[0].text = text
        data['ppt/slides/slide2.xml'] = E.tostring(root, encoding='UTF-8', xml_declaration=True)
        expected = Path(folder)/'expected.pptx'
        with zipfile.ZipFile(expected, 'w', zipfile.ZIP_DEFLATED) as z:
            for name, value in data.items(): z.writestr(name,value)
    checks, facts = check_original('ppt-text', expected, args.after)
    if not args.expect_original:
        checks = {'onlyRequestedProgressChanged': all(checks.values())}
    report = {'passed':all(checks.values()), 'checks':checks, 'facts':facts, 'expectOriginal':args.expect_original}
    args.output.write_text(json.dumps(report,ensure_ascii=False,indent=2))
    print(json.dumps({'passed':report['passed'],'output':str(args.output)}))
    raise SystemExit(0 if report['passed'] else 1)
