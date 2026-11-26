"""Equivalent expanded-name Word packages with alternate namespace spellings."""
import argparse
import json
from pathlib import Path
import zipfile
from lxml import etree as E

parser=argparse.ArgumentParser();parser.add_argument('source',type=Path);parser.add_argument('output',type=Path);parser.add_argument('--header-footer',action='store_true')
args=parser.parse_args();args.output.mkdir(parents=True,exist_ok=False)
W='http://schemas.openxmlformats.org/wordprocessingml/2006/main';R='http://schemas.openxmlformats.org/officeDocument/2006/relationships'
with zipfile.ZipFile(args.source) as z:source={n:z.read(n) for n in z.namelist()}
if args.header_footer:
    q=lambda name:'{'+W+'}'+name
    doc=E.fromstring(source['word/document.xml']);section=doc.find('.//'+q('sectPr'))
    rels=E.fromstring(source['word/_rels/document.xml.rels']);types=E.fromstring(source['[Content_Types].xml'])
    for kind,tag,text in [('header','hdr','青禾项目办公室'),('footer','ftr','内部会后纪要 · 保留原件')]:
        part=E.Element(q(tag),nsmap={'w':W});run=E.SubElement(E.SubElement(part,q('p')),q('r'));E.SubElement(run,q('t')).text=text
        source['word/'+kind+'1.xml']=E.tostring(part,encoding='UTF-8',xml_declaration=True)
        E.SubElement(rels,'{http://schemas.openxmlformats.org/package/2006/relationships}Relationship',Id='rId'+kind,Type=R+'/'+kind,Target=kind+'1.xml')
        section.insert(0,E.Element(q(kind+'Reference'),{q('type'):'default','{'+R+'}id':'rId'+kind}))
        E.SubElement(types,'{http://schemas.openxmlformats.org/package/2006/content-types}Override',PartName='/word/'+kind+'1.xml',ContentType='application/vnd.openxmlformats-officedocument.wordprocessingml.'+kind+'+xml')
    for name,node in [('word/document.xml',doc),('word/_rels/document.xml.rels',rels),('[Content_Types].xml',types)]:source[name]=E.tostring(node,encoding='UTF-8',xml_declaration=True)

def semantic(node):
    return [node.tag,sorted(node.attrib.items()),node.text,node.tail,[semantic(c) for c in node]]
manifest=[]
for variant in ['all-alias','default-word','local-rebinding']:
    data=dict(source)
    for part,value in source.items():
        if not part.startswith('word/') or not part.endswith('.xml'):continue
        original=E.fromstring(value)
        if E.QName(original).namespace!=W:continue
        mapping={key:uri for key,uri in original.nsmap.items() if uri not in (W,R)}
        mapping.update(({None:W,'wordattr':W} if variant=='default-word' else {'wordxml':W}));mapping['relation']=R
        def rebuild(node,root=False):
            localmap=mapping if root else None
            result=E.Element(node.tag,nsmap=localmap);result.text=node.text;result.tail=node.tail
            for key,val in node.attrib.items():result.set(key,val)
            for child in node:result.append(rebuild(child))
            return result
        modified=rebuild(original,True)
        assert semantic(original)==semantic(modified),part
        serialized=E.tostring(modified,xml_declaration=True,encoding='UTF-8')
        if variant=='local-rebinding' and part=='word/document.xml':
            start=serialized.index(b'<wordxml:tbl>');end=serialized.index(b'</wordxml:tbl>',start)+len(b'</wordxml:tbl>')
            block=serialized[start:end].replace(b'wordxml:',b'tableword:').replace(b'relation:',b'link:')
            block=block.replace(b'<tableword:tbl>',('<tableword:tbl xmlns:tableword="'+W+'" xmlns:link="'+R+'" xmlns:wordxml="urn:unrelated" xmlns:relation="urn:other-relationship">').encode(),1)
            serialized=serialized[:start]+block+serialized[end:]

        assert semantic(original)==semantic(E.fromstring(serialized)),part+' serialized namespace drift'
        data[part]=serialized
    file=args.output/(variant+'.docx')
    with zipfile.ZipFile(file,'w',zipfile.ZIP_DEFLATED) as z:
        for part,value in data.items():z.writestr(part,value)
    manifest.append({'id':'namespace-'+variant,'file':str(file),'format':'docx','textChange':{'before':'预算上限：12000元。','after':'预算上限：15000元。'}})
(args.output/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2));print(args.output)
