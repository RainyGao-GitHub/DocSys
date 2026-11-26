"""Independent Office variants based on generated business fixtures."""
import json
import sys
import zipfile
from pathlib import Path
from lxml import etree as E

output = Path(sys.argv[1])
ns = {'a': 'http://schemas.openxmlformats.org/drawingml/2006/main',
      'p': 'http://schemas.openxmlformats.org/presentationml/2006/main',
      'w': 'http://schemas.openxmlformats.org/wordprocessingml/2006/main',
      's': 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
cases = []

def child(parent, prefix, name, **attrs):
    node = E.SubElement(parent, '{' + ns[prefix] + '}' + name)
    for key, value in attrs.items():
        node.set('{' + ns[prefix] + '}' + key if prefix == 'w' else key, str(value))
    return node

def variant(ext, name, entry, edit):
    target = output / (name + '.' + ext)
    with zipfile.ZipFile(output / ('base.' + ext)) as source, zipfile.ZipFile(target, 'w') as dest:
        for item in source.infolist():
            data = source.read(item.filename)
            if item.filename == entry:
                root = E.fromstring(data); edit(root)
                data = E.tostring(root, xml_declaration=True, encoding='UTF-8', standalone=True)
            dest.writestr(item, data)
    cases.append({'id': name, 'format': ext, 'file': str(target.resolve())})

def ppt_text(root):
    root.find('.//a:t', ns).text = '青禾　项目' + chr(8194) + '汇报' + chr(8195) + '事项' + chr(8201) + '金额' + chr(160) + '确认 😀'
variant('pptx', 'ppt-unicode', 'ppt/slides/slide1.xml', ppt_text)

def ppt_breaks(root):
    p = root.find('.//a:p', ns); p.find('a:r/a:t', ns).text = '项目进展'
    child(p, 'a', 'br'); run = child(p, 'a', 'r'); child(run, 'a', 't').text = '预算' + chr(9) + '与进度'
variant('pptx', 'ppt-breaks', 'ppt/slides/slide1.xml', ppt_breaks)

def ppt_theme(root):
    pr = root.find('.//a:rPr', ns)
    for c in list(pr):
        if E.QName(c).localname in ('solidFill', 'latin', 'ea', 'cs'): pr.remove(c)
    fill = child(pr, 'a', 'solidFill'); color = child(fill, 'a', 'schemeClr', val='accent1')
    child(color, 'a', 'lumMod', val=75000); child(color, 'a', 'lumOff', val=25000)
    child(pr, 'a', 'latin', typeface='+mj-lt'); child(pr, 'a', 'ea', typeface='+mj-ea')
variant('pptx', 'ppt-theme', 'ppt/slides/slide1.xml', ppt_theme)

def ppt_empty(root):
    body = root.find('.//p:txBody', ns); p = child(body, 'a', 'p')
    end = child(p, 'a', 'endParaRPr', sz=2150, b=1, i=1)
    child(end, 'a', 'latin', typeface='Arial'); child(child(end, 'a', 'solidFill'), 'a', 'srgbClr', val='17365D')
variant('pptx', 'ppt-empty', 'ppt/slides/slide1.xml', ppt_empty)

def ppt_rotation(root):
    root.find('.//a:xfrm', ns).set('rot', str(3375000))
variant('pptx', 'ppt-rotation', 'ppt/slides/slide1.xml', ppt_rotation)
def ppt_rotated_title(root):
    root.find('.//p:sp/p:spPr/a:xfrm', ns).set('rot', str(900000))
variant('pptx', 'ppt-rotated-title', 'ppt/slides/slide1.xml', ppt_rotated_title)

def ppt_numbered(root):
    p = root.find('.//a:p', ns); pr = p.find('a:pPr', ns)
    if pr is None: pr = E.Element('{' + ns['a'] + '}pPr'); p.insert(0, pr)
    child(pr, 'a', 'buAutoNum', type='arabicPeriod', startAt=3)
variant('pptx', 'ppt-numbered', 'ppt/slides/slide1.xml', ppt_numbered)

def ppt_table(root):
    tc = root.find('.//a:tc', ns); pr = tc.find('a:tcPr', ns)
    if pr is None: pr = child(tc, 'a', 'tcPr')
    pr.set('anchor', 'b'); child(child(pr, 'a', 'solidFill'), 'a', 'schemeClr', val='accent2')
variant('pptx', 'ppt-table-theme', 'ppt/slides/slide4.xml', ppt_table)

def word_text(root):
    root.find('.//w:t', ns).text = '青禾　项目' + chr(8194) + '汇报' + chr(8195) + '事项' + chr(8201) + '金额' + chr(160) + '确认 😀'
variant('docx', 'docx-unicode', 'word/document.xml', word_text)

def word_breaks(root):
    run = root.find('.//w:r', ns); child(run, 'w', 'tab'); child(run, 'w', 't').text = '联调'
    child(run, 'w', 'br'); child(run, 'w', 't').text = '验收'
variant('docx', 'docx-breaks', 'word/document.xml', word_breaks)

def word_format(root):
    run = root.find('.//w:r', ns); pr = run.find('w:rPr', ns)
    if pr is None: pr = E.Element('{' + ns['w'] + '}rPr'); run.insert(0, pr)
    child(pr, 'w', 'i'); child(pr, 'w', 'u', val='double'); child(pr, 'w', 'highlight', val='yellow')
variant('docx', 'docx-emphasis', 'word/document.xml', word_format)

def word_empty(root):
    p = E.Element('{' + ns['w'] + '}p'); pr = child(p, 'w', 'pPr'); rp = child(pr, 'w', 'rPr')
    child(rp, 'w', 'sz', val=27); child(rp, 'w', 'b'); child(rp, 'w', 'rFonts', ascii='Arial', hAnsi='Arial')
    root.find('w:body', ns).insert(1, p)
variant('docx', 'docx-empty', 'word/document.xml', word_empty)

def word_spacing(root):
    p = root.find('.//w:p', ns); pr = p.find('w:pPr', ns)
    if pr is None: pr = E.Element('{' + ns['w'] + '}pPr'); p.insert(0, pr)
    for c in list(pr):
        if E.QName(c).localname in ('ind','spacing','jc'): pr.remove(c)
    child(pr, 'w', 'jc', val='both'); child(pr, 'w', 'ind', left=360, hanging=180)
    child(pr, 'w', 'spacing', before=120, after=180, line=360, lineRule='exact')
variant('docx', 'docx-spacing', 'word/document.xml', word_spacing)

def word_theme(root):
    pr = root.find('.//w:rPr', ns)
    for c in list(pr):
        if E.QName(c).localname in ('color','rFonts'): pr.remove(c)
    child(pr, 'w', 'color', val='4472C4', themeColor='accent1', themeTint='80')
    child(pr, 'w', 'rFonts', asciiTheme='majorHAnsi', hAnsiTheme='majorHAnsi')
variant('docx', 'docx-theme', 'word/document.xml', word_theme)

def excel_values(root):
    row = root.find('s:sheetData/s:row', ns)
    for address, typ, value in [('I1','b','1'),('J1','n','0.30000000000000004'),('K1','str','00123'),('L1','e','#DIV/0!')]:
        cell = child(row, 's', 'c', r=address, t=typ); child(cell, 's', 'v').text=value
    cell = child(row, 's', 'c', r='M1'); child(cell, 's', 'f').text='0.1+0.2'; child(cell, 's', 'v').text='0.30000000000000004'
variant('xlsx', 'xlsx-values', 'xl/worksheets/sheet1.xml', excel_values)

def excel_colors(root):
    font = root.find('s:fonts/s:font', ns)
    for c in list(font):
        if E.QName(c).localname=='color': font.remove(c)
    child(font, 's', 'color', theme=4, tint=0.3999755851924192)
variant('xlsx', 'xlsx-theme', 'xl/styles.xml', excel_colors)

def excel_formats(root):
    formats = root.find('s:numFmts',ns)
    if formats is None: formats = E.Element('{' + ns['s'] + '}numFmts');root.insert(0,formats)
    child(formats,'s','numFmt',numFmtId=190,formatCode='[>=1000]#,##0.00;[Red]-0.00;"—"')
    formats.set('count',str(len(formats)))
    xf=root.find('s:cellXfs/s:xf',ns);xf.set('numFmtId','190');xf.set('applyNumberFormat','1')
variant('xlsx','xlsx-number-format','xl/styles.xml',excel_formats)

def excel_inherited(root):
    cols=root.find('s:cols',ns); child(cols,'s','col',min=9,max=10,width=18.125,customWidth=1,style=1)
    row=root.find('s:sheetData/s:row',ns);row.set('s','1');row.set('customFormat','1')
variant('xlsx','xlsx-inherited-style','xl/worksheets/sheet1.xml',excel_inherited)

def excel_hidden(root):
    row=root.find('s:sheetData/s:row',ns);row.set('hidden','1');row.set('ht','31.25');row.set('customHeight','1')
    root.find('s:cols/s:col',ns).set('hidden','1')
variant('xlsx','xlsx-dimensions','xl/worksheets/sheet1.xml',excel_hidden)

for ext in ['pptx','docx','xlsx']:
    cases.insert(0,{'id': 'base-'+ext,'format':ext,'file':str((output/('base.'+ext)).resolve())})
with zipfile.ZipFile(output/'base.pptx') as deck:
    theme = deck.read('ppt/theme/theme1.xml')
for ext, folder, document in [('docx','word','document.xml'),('xlsx','xl','workbook.xml')]:
    name = ext + '-theme-complete'
    with zipfile.ZipFile(output/(ext+'-theme.'+ext)) as source, zipfile.ZipFile(output/(name+'.'+ext),'w') as dest:
        for item in source.infolist():
            data=source.read(item.filename)
            if item.filename=='[Content_Types].xml':
                root=E.fromstring(data);node=E.SubElement(root,'{http://schemas.openxmlformats.org/package/2006/content-types}Override')
                node.set('PartName','/'+folder+'/theme/theme1.xml');node.set('ContentType','application/vnd.openxmlformats-officedocument.theme+xml');data=E.tostring(root)
            if item.filename==folder+'/_rels/'+document+'.rels':
                root=E.fromstring(data);node=E.SubElement(root,'{http://schemas.openxmlformats.org/package/2006/relationships}Relationship')
                node.set('Id','rIdMatrixTheme');node.set('Type','http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme');node.set('Target','theme/theme1.xml');data=E.tostring(root)
            dest.writestr(item,data)
        dest.writestr(folder+'/theme/theme1.xml',theme)
    cases.append({'id':name,'format':ext,'file':str((output/(name+'.'+ext)).resolve())})

def excel_formulas(root):
    row=root.find('s:sheetData/s:row',ns)
    for address,typ,formula,value in [('I1','str','"已核对"','已核对'),('J1','b','1=1','1'),
                                      ('K1','e','1/0','#DIV/0!'),('L1','str','IF(1=1,"","待核对")',''),
                                      ('M1','n',"'汇总'!B2",'2259')]:
        cell=child(row,'s','c',r=address,t=typ);child(cell,'s','f').text=formula;child(cell,'s','v').text=value
variant('xlsx','xlsx-formula-types','xl/worksheets/sheet1.xml',excel_formulas)

def excel_inline(root):
    row=root.find('s:sheetData/s:row',ns)
    for address,value in [('I1','00123'),('J1','#DIV/0!'),('K1','青禾　项目'),('L1','第一行'+chr(10)+'第二行')]:
        cell=child(row,'s','c',r=address,t='inlineStr');child(child(cell,'s','is'),'s','t').text=value
variant('xlsx','xlsx-inline-types','xl/worksheets/sheet1.xml',excel_inline)

def ppt_color_variant(root, name, value):
    pr=root.find('.//a:rPr',ns)
    for c in list(pr):
        if E.QName(c).localname=='solidFill':pr.remove(c)
    color=child(child(pr,'a','solidFill'),'a','srgbClr',val='4F81BD');child(color,'a',name,val=value)
for name,value in [('tint',40000),('shade',65000),('alpha',70000),('satMod',60000),('hueOff',1200000)]:
    variant('pptx','ppt-color-'+name,'ppt/slides/slide1.xml',lambda r,n=name,v=value:ppt_color_variant(r,n,v))

def ppt_minor(root):
    pr=root.find('.//a:rPr',ns)
    for c in list(pr):
        if E.QName(c).localname in ('latin','ea','cs'):pr.remove(c)
    for slot,suffix in [('latin','lt'),('ea','ea'),('cs','cs')]:child(pr,'a',slot,typeface='+mn-'+suffix)
variant('pptx','ppt-minor-theme-font','ppt/slides/slide1.xml',ppt_minor)

def word_spaces_table(root):
    root.find('.//w:tbl//w:t',ns).text='费用　事项'+chr(8194)+'说明'
variant('docx','docx-table-spaces','word/document.xml',word_spaces_table)
(output/'manifest.json').write_text(json.dumps(cases,ensure_ascii=False,indent=2))
print(json.dumps({'cases':len(cases),'manifest':str(output/'manifest.json')}))
