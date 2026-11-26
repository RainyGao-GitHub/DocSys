#!/usr/bin/env python3
"""Reproducible fixture/oracle regression, including equivalent saves and real-loss negatives.

Run: python3 scripts/acceptance/test_office_journey_checks.py --output /empty/evidence/dir
Requires a JDK and the repository POI jars. Never uses a service, model or deployment.
"""
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import runpy
import shutil
import subprocess
import sys
import xml.etree.ElementTree as E
import zipfile

ROOT = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output', type=Path, required=True)
args = parser.parse_args()
D = args.output.resolve()
if D.exists() and any(D.iterdir()):
    parser.error('Output must be empty; previous evidence is never overwritten')
D.mkdir(parents=True, exist_ok=True)
M = runpy.run_path(str(Path(__file__).with_name('office_journey_checks.py')))
N = M['NS']
q = lambda prefix, name: '{' + N[prefix] + '}' + name
plain_background = E.fromstring('<p:bgPr xmlns:p="'+N['p']+'"/>')
explicit_background = E.fromstring('<p:bgPr xmlns:p="'+N['p']+'" shadeToTitle="0"/>')
changed_background = E.fromstring('<p:bgPr xmlns:p="'+N['p']+'" shadeToTitle="1"/>')
assert M['canonical'](plain_background) == M['canonical'](explicit_background)
assert M['canonical'](plain_background) != M['canonical'](changed_background)
java = Path(subprocess.check_output(['/usr/libexec/java_home', '-v', '1.8'], text=True).strip()) / 'bin' if sys.platform == 'darwin' else Path(shutil.which('java')).parent
classes = D / 'classes'
classes.mkdir()
classpath = str(ROOT / 'WebRoot/WEB-INF/lib/*')
with (D / 'fixture.log').open('w') as log:
    subprocess.run([str(java / 'javac'), '-encoding', 'UTF-8', '-cp', classpath,
                    '-d', str(classes), str(Path(__file__).with_name('OfficeJourneyFixture.java'))],
                   check=True, stdout=log, stderr=subprocess.STDOUT)
    for ext in ('pptx', 'xlsx', 'docx'):
        command = [str(java / 'java'), '-Djava.awt.headless=true', '-cp',
                   str(classes) + os.pathsep + classpath, 'OfficeJourneyFixture', ext, str(D / ('before.' + ext))]
        subprocess.run(command, check=True, stdout=log, stderr=subprocess.STDOUT)
        digest = hashlib.sha256((D / ('before.' + ext)).read_bytes()).hexdigest()
        refused = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT)
        assert refused.returncode and hashlib.sha256((D / ('before.' + ext)).read_bytes()).hexdigest() == digest

def pack(source,target,edits):
 with zipfile.ZipFile(source) as z: data={n:z.read(n) for n in z.namelist()}
 for name,fn in edits.items():
  root=E.fromstring(data[name]); fn(root); data[name]=E.tostring(root,encoding='utf-8',xml_declaration=True)
 with zipfile.ZipFile(target,'w',zipfile.ZIP_DEFLATED) as z:
  for name,value in data.items(): z.writestr(name,value)
def ppt(root):
 lst=root.find('p:sldIdLst',N); entries=list(lst)
 for n in list(lst): lst.remove(n)
 for i in [0,2,1,3,4,6,7]: lst.append(entries[i])
def toc(root):
 for i,t in enumerate(root.findall('.//a:t',N)):
  t.text=['目录','本周进展','费用概览','风险与应对','下周安排'][i] if i<5 else ''
def detail(root):
 data=root.find('s:sheetData',N)
 for r in list(data):
  old=int(r.get('r'))
  if old in [3,6,8]: data.remove(r); continue
  new=old-sum(x<old for x in [3,6,8]); r.set('r',str(new))
  for c in r:
   col=''.join(x for x in c.get('r') if x.isalpha()); c.set('r',col+str(new))
   f=c.find('s:f',N)
   if f is not None:
    f.text='SUM(G2:G7)' if old==11 else 'E%d*F%d'%(new,new)
    if old==11: c.find('s:v',N).text='919'
 dim=root.find('s:dimension',N)
 if dim is not None: dim.set('ref','A1:G8')
def summary(root):
 c=root.find('.//s:c[@r="B2"]',N); c.find('s:f',N).text="'明细'!$G$8"; c.find('s:v',N).text='919'
def doc(root):
 for t in root.findall('.//w:t',N):
  t.text={'本周按原计划推进。':'本周完成接口联调，下周进入验收。','周宁':'李乔','11月16日':'11月17日'}.get(t.text,t.text)
pack(D/'before.pptx',D/'good.pptx',{'ppt/presentation.xml':ppt,'ppt/slides/slide3.xml':toc})
pack(D/'before.xlsx',D/'good.xlsx',{'xl/worksheets/sheet1.xml':detail,'xl/worksheets/sheet3.xml':summary})
pack(D/'before.docx',D/'good.docx',{'word/document.xml':doc})
results=[]
def run(label,scenario,after,passed,original=False):
 result=subprocess.run([sys.executable,str(ROOT/'scripts/acceptance/office_journey_checks.py'),'--scenario',scenario,'--before',str(D/('before.'+after.suffix[1:])),'--after',str(after),'--output',str(D/(label+'.json'))] + (['--expect-original'] if original else []),capture_output=True,text=True)
 report=json.loads((D/(label+'.json')).read_text())
 ok=(result.returncode==0)==passed and report['passed']==passed
 results.append({'case':label,'expectedPass':passed,'ok':ok,'failed':[k for k,v in report.get('checks',{}).items() if not v],'error':report.get('error')})
for ext,scenario in [('pptx','ppt-restructure'),('xlsx','xlsx-delete'),('docx','docx-minutes')]:
 run('good-'+ext,scenario,D/('good.'+ext),True)
 run('unchanged-'+ext,scenario,D/('before.'+ext),False)
def title_text(root): root.find('.//a:t',N).text='青禾项目　验收汇报'
pack(D/'before.pptx',D/'title.pptx',{'ppt/slides/slide1.xml':title_text})
run('ppt-title-exact-space','ppt-text',D/'title.pptx',True)
def collapsed_space(root): root.find('.//a:t',N).text='青禾项目 验收汇报'
pack(D/'title.pptx',D/'title-space-lost.pptx',{'ppt/slides/slide1.xml':collapsed_space})
run('ppt-title-space-lost','ppt-text',D/'title-space-lost.pptx',False)
def footer_space(root):
 for t in root.findall('.//a:t',N):
  if t.text=='青禾项目　内部周会资料': t.text='青禾项目 内部周会资料'
pack(D/'title.pptx',D/'footer-space-lost.pptx',{'ppt/slides/slide2.xml':footer_space})
run('ppt-footer-space-lost','ppt-text',D/'footer-space-lost.pptx',False)
run('ppt-text-original','ppt-text',D/'before.pptx',True,True)
def mutate(label,ext,scenario,path,fn,passed=False):
 out=D/(label+'.'+ext); pack(D/('good.'+ext),out,{path:fn});run(label,scenario,out,passed)
def settext(root): root.find('.//a:t',N).text='发生误修改'
mutate('ppt-body-damaged','pptx','ppt-restructure','ppt/slides/slide2.xml',settext)
def geo(root):root.find('.//a:xfrm/a:off',N).set('x','700000')
mutate('ppt-geometry-damaged','pptx','ppt-restructure','ppt/slides/slide2.xml',geo)
def empty_timing(root): E.SubElement(root, q('p','timing'))
mutate('ppt-empty-timing','pptx','ppt-restructure','ppt/slides/slide2.xml',empty_timing,True)
def authored_timing(root):
 E.SubElement(E.SubElement(root,q('p','timing')),q('p','tnLst'))
mutate('ppt-authored-timing','pptx','ppt-restructure','ppt/slides/slide2.xml',authored_timing)
def table_height(root):
 row=root.find('.//a:tr',N);row.set('h',str(int(row.get('h'))-2))
mutate('ppt-table-row-height-loss','pptx','ppt-restructure','ppt/slides/slide4.xml',table_height)
def image(root):
 tree=root.find('p:cSld/p:spTree',N);tree.remove(tree.find('p:pic',N))
mutate('ppt-image-lost','pptx','ppt-restructure','ppt/slides/slide2.xml',image)
mutate('ppt-notes-damaged','pptx','ppt-restructure','ppt/notesSlides/notesSlide2.xml',settext)
def table(root):root.find('.//a:tbl//a:t',N).text='错误费用'
mutate('ppt-table-damaged','pptx','ppt-restructure','ppt/slides/slide4.xml',table)
def wrong_duplicate(root):
 with zipfile.ZipFile(D/'before.pptx') as z: source=E.fromstring(z.read('ppt/presentation.xml'))
 ids=root.find('p:sldIdLst',N);ids[2].set(q('r','id'),list(source.find('p:sldIdLst',N))[5].get(q('r','id')))
mutate('ppt-wrong-duplicate','pptx','ppt-restructure','ppt/presentation.xml',wrong_duplicate)
def bad_toc(root):root.findall('.//a:t',N)[1].text='附录：指标口径'
mutate('ppt-wrong-toc','pptx','ppt-restructure','ppt/slides/slide3.xml',bad_toc)
def constant(root):
 c=root.find('.//s:c[@r="G2"]',N);c.remove(c.find('s:f',N))
mutate('xlsx-constant-subtotal','xlsx','xlsx-delete','xl/worksheets/sheet1.xml',constant)
def fakeformula(root):root.find('.//s:c[@r="G2"]/s:f',N).text='E2*0+F2*0+140'
mutate('xlsx-fake-formula','xlsx','xlsx-delete','xl/worksheets/sheet1.xml',fakeformula)
def stale(root):root.find('.//s:c[@r="B2"]/s:f',N).text='明细!G11'
mutate('xlsx-stale-summary','xlsx','xlsx-delete','xl/worksheets/sheet3.xml',stale)
def cache(root):root.find('.//s:c[@r="G8"]/s:v',N).text='1000'
mutate('xlsx-stale-cache','xlsx','xlsx-delete','xl/worksheets/sheet1.xml',cache)
def boolean(root):root.find('.//s:c[@r="A3"]',N).set('t','n')
mutate('xlsx-boolean-type','xlsx','xlsx-delete','xl/worksheets/sheet2.xml',boolean)
def hidden(root):root.find('.//s:row[@r="2"]',N).set('hidden','true')
mutate('xlsx-hidden-record','xlsx','xlsx-delete','xl/worksheets/sheet1.xml',hidden)
def formatting(root):root.find('.//s:c[@r="F2"]',N).set('s','0')
mutate('xlsx-format-damaged','xlsx','xlsx-delete','xl/worksheets/sheet1.xml',formatting)
def budget(root):
 for t in root.findall('.//w:t',N):
  if '8000' in (t.text or ''):t.text=t.text.replace('8000','9000')
mutate('docx-budget-damaged','docx','docx-minutes','word/document.xml',budget)
def wrongrow(root):
 for t in root.findall('.//w:t',N):
  if t.text=='林晨':t.text='李乔'
mutate('docx-wrong-row','docx','docx-minutes','word/document.xml',wrongrow)
def equivalent(root):
 for c in root.findall('.//s:c',N):
  f=c.find('s:f',N)
  if f is None:continue
  r=int(''.join(x for x in c.get('r') if x.isdigit()))
  f.text='G2+G3+G4+G5+G6+G7' if r==8 else 'PRODUCT($F$%d,$E$%d)'%(r,r)
mutate('xlsx-equivalent-formulas','xlsx','xlsx-delete','xl/worksheets/sheet1.xml',equivalent,True)

def fontdamage(root):root.find('.//a:rPr/a:ea',N).set('typeface','Calibri')
mutate('ppt-font-damaged','pptx','ppt-restructure','ppt/slides/slide2.xml',fontdamage)
def themedamage(root):root.find('.//a:majorFont/a:latin',N).set('typeface','Arial')
mutate('ppt-theme-font-damaged','pptx','ppt-restructure','ppt/theme/theme1.xml',themedamage)
def normalize(root):
 for n in root.iter():
  for k,v in list(n.attrib.items()):
   if v in ['true','false']:n.set(k,'1' if v=='true' else '0')
 for p in root.findall('.//a:pPr',N): E.SubElement(p,q('a','defRPr'))
 root.find('.//p:sp/p:spPr/a:xfrm/a:off',N).set('y','431799')
mutate('ppt-equivalent-serialization','pptx','ppt-restructure','ppt/slides/slide2.xml',normalize,True)
def docnormalize(root):
 for n in root.iter():
  if n.tag==q('w','b'):
   if n.get(q('w','val'))=='true': n.attrib.clear()
   else:n.set(q('w','val'),'0')
  if n.tag==q('w','t'):n.set('{http://www.w3.org/XML/1998/namespace}space','preserve')
 for p in root.findall('.//w:p',N):
  props=E.Element(q('w','pPr'));E.SubElement(props,q('w','spacing'));p.insert(0,props);E.SubElement(p,q('w','r'))
mutate('docx-equivalent-serialization','docx','docx-minutes','word/document.xml',docnormalize,True)
def docfont(root):
 for n in root.findall('.//w:r',N):
  if ''.join(M['texts'](n,'w'))=='李乔': n.remove(n.find('w:rPr',N))
mutate('docx-font-lost','docx','docx-minutes','word/document.xml',docfont)
def grid(root):root.find('.//w:tblGrid/w:gridCol',N).set(q('w','w'),'1134')
mutate('docx-grid-damaged','docx','docx-minutes','word/document.xml',grid)

source = D / "before.xlsx"
n = N
def cell(root,address):return root.find('.//s:c[@r="'+address+'"]',n)
def good(sheets):
 detail=sheets['xl/worksheets/sheet1.xml']
 for address,value in {'E2': 12, 'F5': 88, 'D3': '已关闭', 'D6': '已关闭', 'D8': '已关闭'}.items():
  c=cell(detail,address)
  if isinstance(value,str):
   c.set('t','inlineStr')
   for child in list(c):c.remove(child)
   E.SubElement(E.SubElement(c,q('s', 'is')),q('s', 't')).text=value
  else:c.find('s:v',n).text=str(value)
 for row,value in enumerate([420, 520, 135, 264, 360, 300, 120, 60, 80],2):cell(detail,'G'+str(row)).find('s:v',n).text=str(value)
 cell(detail,'G11').find('s:v',n).text='2259'
 cell(sheets['xl/worksheets/sheet3.xml'],'B2').find('s:v',n).text='2259'
def update_run(label,mutator,passed=False):
 path=D/(label+'.xlsx')
 with zipfile.ZipFile(source) as z: parts={p:z.read(p) for p in z.namelist()}
 sheets={p:E.fromstring(parts[p]) for p in ['xl/worksheets/sheet1.xml','xl/worksheets/sheet2.xml','xl/worksheets/sheet3.xml']}
 mutator(sheets)
 for p,root in sheets.items():parts[p]=E.tostring(root,encoding='utf-8',xml_declaration=True)
 with zipfile.ZipFile(path,'w',zipfile.ZIP_DEFLATED) as z:
  for p,data in parts.items():z.writestr(p,data)
 out=D/(label+'.json');result=subprocess.run([sys.executable,str(ROOT/'scripts/acceptance/office_journey_checks.py'),'--scenario','xlsx-update','--before',str(source),'--after',str(path),'--output',str(out)],capture_output=True,text=True)
 report=json.loads(out.read_text());ok=report['passed']==passed and (result.returncode==0)==passed
 results.append({'case':label,'ok':ok,'expectedPass':passed,'failed':[k for k,v in report.get('checks',{}).items() if not v],'error':report.get('error')})
def changed(fn):
 def mutate(sheets):good(sheets);fn(sheets)
 return mutate
update_run('update-good',good,True)
update_run('update-unchanged',lambda sheets:None)
update_run('update-wrong-quantity',changed(lambda s:cell(s['xl/worksheets/sheet1.xml'],'E2').find('s:v',n).__setattr__('text','13')))
update_run('update-stale-cache',changed(lambda s:cell(s['xl/worksheets/sheet1.xml'],'G2').find('s:v',n).__setattr__('text','140')))
def constant(sheets):
 c=cell(sheets['xl/worksheets/sheet1.xml'],'G2');c.remove(c.find('s:f',n))
update_run('update-constant',changed(constant))
def fake(sheets):cell(sheets['xl/worksheets/sheet1.xml'],'G2').find('s:f',n).text='E2*0+F2*0+420'
update_run('update-fake-formula',changed(fake))
def wrongstatus(sheets):
 c=cell(sheets['xl/worksheets/sheet1.xml'],'D8');c.find('s:is/s:t',n).text='已取消'
update_run('update-missed-status',changed(wrongstatus))
update_run('update-boolean-damaged',changed(lambda s:cell(s['xl/worksheets/sheet2.xml'],'A3').set('t','n')))
update_run('update-format-damaged',changed(lambda s:cell(s['xl/worksheets/sheet1.xml'],'F5').set('s','0')))
update_run('update-other-sheet-changed',changed(lambda s:cell(s['xl/worksheets/sheet2.xml'],'A2').find('s:v',n).__setattr__('text','43')))
def nocache(sheets):
 good(sheets)
 for root in sheets.values():
  for c in root.findall('.//s:c',n):
   if c.find('s:f',n) is not None:c.remove(c.find('s:v',n))
update_run('update-independent-without-cache',nocache,True)

# Losses observed in real journeys must remain failures.
def notes_lost(root):
 for rel in list(root):
  if rel.get('Type', '').endswith('/notesSlide'): root.remove(rel)
mutate('ppt-notes-lost', 'pptx', 'ppt-restructure', 'ppt/slides/_rels/slide2.xml.rels', notes_lost)
def theme_scripts_lost(root):
 for parent in root.iter():
  for child in list(parent):
   if child.tag == q('a', 'font'): parent.remove(child)
mutate('ppt-theme-scripts-lost', 'pptx', 'ppt-restructure', 'ppt/theme/theme1.xml', theme_scripts_lost)
def clear_instead_delete(root):
 for row in root.findall('s:sheetData/s:row', N):
  if row.get('r') in ('3', '6', '8'):
   for cell in row:
    cell.attrib.pop('t', None)
    for child in list(cell): cell.remove(child)
path = D / 'xlsx-clear-instead-delete.xlsx'
pack(D / 'before.xlsx', path, {'xl/worksheets/sheet1.xml': clear_instead_delete})
run('xlsx-clear-instead-delete', 'xlsx-delete', path, False)
def margin_damage(root):root.find('.//w:pgMar', N).set(q('w', 'left'), '900')
mutate('docx-margin-damaged', 'docx', 'docx-minutes', 'word/document.xml', margin_damage)
def print_damage(root):root.find('s:pageMargins', N).set('left', '1.2')
mutate('xlsx-print-margin-damaged', 'xlsx', 'xlsx-delete', 'xl/worksheets/sheet1.xml', print_damage)
def freeze_damage(root):root.find('s:sheetViews/s:sheetView/s:pane', N).set('ySplit', '2')
mutate('xlsx-freeze-damaged', 'xlsx', 'xlsx-delete', 'xl/worksheets/sheet1.xml', freeze_damage)
for ext, scenario in [('pptx', 'ppt-restructure'), ('xlsx', 'xlsx-delete'), ('xlsx', 'xlsx-update'), ('docx', 'docx-minutes')]:
 run('undo-original-' + scenario, scenario, D / ('before.' + ext), True, original=True)
 edited = D / ('update-good.xlsx' if scenario == 'xlsx-update' else 'good.' + ext)
 run('undo-residual-' + scenario, scenario, edited, False, original=True)
# Confirm standard fixture geometry and body notes rather than arbitrary text boxes.
with zipfile.ZipFile(D / 'before.docx') as package:
 root = E.fromstring(package.read('word/document.xml'))
 assert root.find('.//w:pgSz', N).get(q('w', 'w')) == '11906'
 assert all(root.find('.//w:pgMar', N).get(q('w', side)) == '1440' for side in ('left', 'right', 'top', 'bottom'))
 assert all(edge.get(q('w', 'sz')) == '4' for edge in root.find('.//w:tblBorders', N))
with zipfile.ZipFile(D / 'before.pptx') as package:
 for index in range(1, 9):
  root = E.fromstring(package.read('ppt/notesSlides/notesSlide%d.xml' % index))
  bodies = [shape for shape in root.findall('p:cSld/p:spTree/p:sp', N)
            if shape.find('p:nvSpPr/p:nvPr/p:ph', N) is not None
            and shape.find('p:nvSpPr/p:nvPr/p:ph', N).get('type') == 'body']
  assert len(bodies) == 1 and '讲解提示' in ''.join(M['texts'](bodies[0], 'a'))
# Unreferenced empty default styles are inert; a default font is not.
for effect in (False, True):
 target = D / ('docx-added-default-%s.docx' % effect)
 with zipfile.ZipFile(D / 'good.docx') as package:
  parts = {name: package.read(name) for name in package.namelist()}
 styles = E.Element(q('w', 'styles'))
 style = E.SubElement(styles, q('w', 'style'), {q('w', 'type'): 'paragraph', q('w', 'default'): '1', q('w', 'styleId'): 'Normal'})
 if effect:
  props = E.SubElement(style, q('w', 'rPr'))
  E.SubElement(props, q('w', 'rFonts'), {q('w', 'eastAsia'): 'Calibri'})
 parts['word/styles.xml'] = E.tostring(styles)
 with zipfile.ZipFile(target, 'w') as package:
  for name, data in parts.items(): package.writestr(name, data)
 run('docx-added-default-%s' % effect, 'docx-minutes', target, not effect)
def xlsx_serialize(root):
 for element in root.iter():
  for key, value in list(element.attrib.items()):
   if value in ('true', 'false'): element.set(key, '1' if value == 'true' else '0')
 for font in root.findall('s:fonts/s:font', N): font[:] = list(reversed(list(font)))
 for color in root.findall('.//s:fgColor', N):
  if color.get('indexed') == '42': color.attrib.clear(); color.set('rgb', '00CCFFCC')
mutate('xlsx-equivalent-style-save', 'xlsx', 'xlsx-delete', 'xl/styles.xml', xlsx_serialize, True)
def selection_only(root):
 view = root.find('s:sheetViews/s:sheetView', N)
 view.set('tabSelected', 'true')
 E.SubElement(view, q('s', 'selection'), {'activeCell': 'B5', 'sqref': 'B5'})
mutate('xlsx-selection-only', 'xlsx', 'xlsx-delete', 'xl/worksheets/sheet1.xml', selection_only, True)
def master_damage(root):
 spacing = root.find('.//a:spcPct', N)
 spacing.tag = q('a', 'spcPts'); spacing.set('val', '0')
mutate('ppt-master-spacing-lost', 'pptx', 'ppt-restructure', 'ppt/slideMasters/slideMaster1.xml', master_damage)
def row_height_damage(root):root.find('s:sheetData/s:row', N).set('ht', '45')
mutate('xlsx-row-height-damaged', 'xlsx', 'xlsx-delete', 'xl/worksheets/sheet1.xml', row_height_damage)
def width_damage(root):root.find('s:cols/s:col', N).set('width', '30')
mutate('xlsx-column-width-damaged', 'xlsx', 'xlsx-delete', 'xl/worksheets/sheet1.xml', width_damage)
def print_paper_added(root):E.SubElement(root, q('s', 'pageSetup'), {'paperSize': '9'})
mutate('xlsx-print-paper-changed', 'xlsx', 'xlsx-delete', 'xl/worksheets/sheet1.xml', print_paper_added)
def font_name_damage(root):root.findall('s:fonts/s:font', N)[1].find('s:name', N).set('val', 'Calibri')
mutate('xlsx-font-lost', 'xlsx', 'xlsx-delete', 'xl/styles.xml', font_name_damage)
def fill_damage(root):
 for color in root.findall('.//s:fgColor', N):
  if color.get('indexed') == '42': color.attrib.clear(); color.set('rgb', '00FF0000')
mutate('xlsx-fill-damaged', 'xlsx', 'xlsx-delete', 'xl/styles.xml', fill_damage)
def border_damage(root):root.find('.//w:tblBorders/w:top', N).set(q('w', 'color'), 'FF0000')
mutate('docx-border-damaged', 'docx', 'docx-minutes', 'word/document.xml', border_damage)
# Default settings serialization is inert; compression and compat flags are not.
def default_settings(root):
 E.SubElement(root, q('w', 'compat'))
 E.SubElement(root, q('w', 'characterSpacingControl'), {q('w', 'val'): 'doNotCompress'})
mutate('docx-default-settings-equivalent', 'docx', 'docx-minutes', 'word/settings.xml', default_settings, True)
for value in ('compressPunctuation', 'compressPunctuationAndJapaneseKana'):
 def compression(root, value=value):
  E.SubElement(root, q('w', 'characterSpacingControl'), {q('w', 'val'): value})
 mutate('docx-compression-' + value, 'docx', 'docx-minutes', 'word/settings.xml', compression)
for name, value, uri in [('enableOpenTypeFeatures', '1', 'http://schemas.microsoft.com/office/word'),
                         ('enableOpenTypeFeatures', '0', 'http://schemas.microsoft.com/office/word'),
                         ('compatibilityMode', '12', 'http://schemas.microsoft.com/office/word'),
                         ('vendorFeature', 'true', 'https://example.org/word/compat')]:
 def compat_setting(root, name=name, value=value, uri=uri):
  compat = E.SubElement(root, q('w', 'compat'))
  E.SubElement(compat, q('w', 'compatSetting'), {q('w', 'name'): name, q('w', 'uri'): uri, q('w', 'val'): value})
 mutate('docx-compat-setting-' + name + '-' + value, 'docx', 'docx-minutes', 'word/settings.xml', compat_setting)
def compat_flag(root):
 E.SubElement(E.SubElement(root, q('w', 'compat')), q('w', 'useFELayout'))
mutate('docx-compat-child-preserved', 'docx', 'docx-minutes', 'word/settings.xml', compat_flag)
def compat_attribute(root):
 E.SubElement(root, q('w', 'compat'), {'{https://example.org/word/compat}flag': '1'})
mutate('docx-compat-attribute-preserved', 'docx', 'docx-minutes', 'word/settings.xml', compat_attribute)
def spacing_attribute(root):
 E.SubElement(root, q('w', 'characterSpacingControl'), {q('w', 'val'): 'doNotCompress',
              '{https://example.org/word/compat}flag': '1'})
mutate('docx-spacing-attribute-preserved', 'docx', 'docx-minutes', 'word/settings.xml', spacing_attribute)
def empty_notes_paragraph(root):
 for body in root.findall('.//p:txBody', N):
  if not body.findall('a:p', N):
   paragraph = E.SubElement(body, q('a', 'p'))
   E.SubElement(E.SubElement(paragraph, q('a', 'pPr')), q('a', 'defRPr'))
   E.SubElement(paragraph, q('a', 'endParaRPr'))
mutate('ppt-empty-notes-paragraph', 'pptx', 'ppt-restructure', 'ppt/notesSlides/notesSlide1.xml', empty_notes_paragraph, True)
def authored_notes_blank(root):
 for body in root.findall('.//p:txBody', N):
  if body.findall('.//a:t', N):
   E.SubElement(body, q('a', 'p')); break
mutate('ppt-authored-notes-blank-line', 'pptx', 'ppt-restructure', 'ppt/notesSlides/notesSlide1.xml', authored_notes_blank)
for height, custom, accepted in [('15', False, True), ('18', False, False), ('15', True, False)]:
 def blank_row(root, height=height, custom=custom):
  attrs = {'r': '14', 'ht': height}
  if custom: attrs['customHeight'] = '1'
  E.SubElement(root.find('s:sheetData', N), q('s', 'row'), attrs)
 label = 'xlsx-blank-row-' + height + '-' + str(custom)
 path = D / (label + '.xlsx')
 pack(D / 'before.xlsx', path, {'xl/worksheets/sheet1.xml': blank_row})
 run(label, 'xlsx-delete', path, accepted, original=True)
unicode_title = '青禾　项目' + chr(8194) + '汇报' + chr(8195) + '事项' + chr(8201) + '金额' + chr(160) + '确认 😀'
def unicode_header(root): root.find('.//w:t', N).text = unicode_title
pack(D/'before.docx', D/'unicode-before.docx', {'word/document.xml': unicode_header})
pack(D/'good.docx', D/'unicode-good.docx', {'word/document.xml': unicode_header})
def damaged_header(root): root.find('.//w:t', N).text = unicode_title.replace('　', ' ')
pack(D/'unicode-good.docx', D/'unicode-damaged.docx', {'word/document.xml': damaged_header})
for name, accepted in [('good', True), ('damaged', False)]:
 checks, _ = M['check_docx'](D/'unicode-before.docx', D/('unicode-'+name+'.docx'))
 actual = all(checks.values())
 results.append({'case':'docx-unicode-'+name,'expectedPass':accepted,'ok':actual==accepted})
for kind,value in [('str','00123'),('inlineStr','00123'),('n','123'),('e','#DIV/0!'),('str','#DIV/0!')]:
 def typed_cell(root,kind=kind,value=value):
  row=root.find('s:sheetData/s:row',N);cell=E.SubElement(row,q('s','c'),{'r':'I1','t':kind})
  if kind=='inlineStr':E.SubElement(E.SubElement(cell,q('s','is')),q('s','t')).text=value
  else:E.SubElement(cell,q('s','v')).text=value
 path=D/('typed-'+kind+'-'+str(len(results))+'.xlsx');pack(D/'before.xlsx',path,{'xl/worksheets/sheet1.xml':typed_cell})
 cell=M['inspect_xlsx'](path)['明细']['cells']['I1']
 expected_kind='text' if kind in ('str','inlineStr') else kind
 results.append({'case':'typed-'+kind+'-'+value,'expectedPass':True,'ok':cell['type']==expected_kind
    and cell['value']==(123.0 if kind=='n' else value)})
def reordered_properties(root):
 for pr in root.findall('.//a:rPr',N): pr[:]=list(reversed(list(pr)))
pack(D/'title.pptx',D/'reordered-properties.pptx',{'ppt/slides/slide1.xml':reordered_properties})
run('ppt-character-property-order','ppt-text',D/'reordered-properties.pptx',True)
def changed_color(root):
 color=root.find('.//a:rPr/a:solidFill/a:srgbClr',N);color.set('val','123457')
pack(D/'reordered-properties.pptx',D/'reordered-color-loss.pptx',{'ppt/slides/slide1.xml':changed_color})
run('ppt-reordered-real-color-loss','ppt-text',D/'reordered-color-loss.pptx',False)
empty_paragraph = E.fromstring('<w:p xmlns:w="'+N['w']+'"><w:pPr><w:rPr><w:b/><w:sz w:val="27"/></w:rPr></w:pPr></w:p>')
for kind, accepted in [('same',True),('size',False),('text',False)]:
 import copy
 changed=copy.deepcopy(empty_paragraph);run_node=E.SubElement(changed,q('w','r'));props=copy.deepcopy(changed.find('w:pPr/w:rPr',N));run_node.append(props)
 if kind=='size':props.find('w:sz',N).set(q('w','val'),'28')
 if kind=='text':E.SubElement(run_node,q('w','t')).text='不能丢失'
 before=M['word_signature'](M['word_semantic'](empty_paragraph));after=M['word_signature'](M['word_semantic'](changed))
 results.append({'case':'docx-empty-run-'+kind,'expectedPass':accepted,'ok':(before==after)==accepted})
def row_column_styles(root):
 root.find('s:sheetData/s:row',N).set('s','1')
 root.find('s:cols/s:col',N).set('style','1')
styled=D/'row-column-styles.xlsx'
pack(D/'before.xlsx',styled,{'xl/worksheets/sheet1.xml':row_column_styles})
def reverse_styles(root):
 xfs=root.find('s:cellXfs',N);xfs[:]=list(reversed(list(xfs)))
with zipfile.ZipFile(styled) as z: style_count=len(E.fromstring(z.read('xl/styles.xml')).find('s:cellXfs',N))
def remap_styles(root):
 for tag,key in [('c','s'),('row','s'),('col','style')]:
  for node in root.findall('.//s:'+tag,N):
   if tag=='c' or node.get(key) is not None:node.set(key,str(style_count-1-int(node.get(key,'0'))))
edits={'xl/styles.xml':reverse_styles}
with zipfile.ZipFile(styled) as z:
 for name in z.namelist():
  if re.fullmatch(r'xl/worksheets/sheet[0-9]+[.]xml',name):edits[name]=remap_styles
remapped=D/'row-column-reindexed.xlsx';pack(styled,remapped,edits)
expected=M['inspect_xlsx'](styled)
results.append({'case':'xlsx-row-column-style-reindex','expectedPass':True,'ok':M['inspect_xlsx'](remapped)==expected})
for tag,key in [('row','s'),('col','style')]:
 def change_style(root,tag=tag,key=key):root.find('.//s:'+tag,N).set(key,'0')
 damaged=D/('changed-'+tag+'-style.xlsx');pack(styled,damaged,{'xl/worksheets/sheet1.xml':change_style})
 results.append({'case':'xlsx-real-'+tag+'-style-loss','expectedPass':False,'ok':M['inspect_xlsx'](damaged)!=expected})
summary = {'passed': all(r['ok'] for r in results), 'count': len(results), 'cases': results}
(D / 'selfcheck-results.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2) + chr(10))
print(json.dumps({'passed': summary['passed'], 'count': len(results), 'output': str(D),
                  'unexpected': [r for r in results if not r['ok']]}, ensure_ascii=False))
sys.exit(0 if summary['passed'] else 1)
