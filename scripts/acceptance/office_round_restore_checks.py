"""Generate and inspect formula-free fixtures for the Office round restore journey."""
import json
from pathlib import Path
import sys
from xml.etree import ElementTree as ET
from zipfile import ZipFile

from docx import Document
from docx.enum.text import WD_ALIGN_PARAGRAPH
from openpyxl import Workbook, load_workbook
from openpyxl.styles import Font
from pptx import Presentation
from pptx.util import Pt


def generate(file):
    if file.suffix == '.docx':
        doc = Document()
        for text in ('Dispatch report: 24 orders', 'Review: dock capacity', 'South depot opens at 08:00'):
            doc.add_paragraph(text, style='Normal')
        doc.save(file)
    elif file.suffix == '.xlsx':
        book = Workbook()
        sheet = book.active
        sheet.title = 'Dispatch'
        for row in (('Depot', 'Orders', 'Review'), ('North', 24, 'Dock capacity'), ('South', 17, 'Scheduled')):
            sheet.append(row)
        sheet['A1'].font = Font(bold=True)
        book.save(file)
    else:
        deck = Presentation()
        slide = deck.slides.add_slide(deck.slide_layouts[6])
        slide.notes_slide.notes_text_frame.text = 'Bring the dispatch ledger to the meeting.'
        for i, text in enumerate(('Dispatch report: 24 orders', 'Review: dock capacity', 'South depot opens at 08:00')):
            shape = slide.shapes.add_textbox(Pt(40), Pt(55 + i * 55), Pt(580), Pt(40))
            run = shape.text_frame.paragraphs[0].add_run()
            run.text = text
            run.font.size = Pt(20)
        deck.save(file)


def read(file):
    if file.suffix == '.docx':
        doc = Document(file)
        return {'paragraphs': [[p.text, p.alignment, p.style.name] for p in doc.paragraphs], 'tables': len(doc.tables)}
    if file.suffix == '.xlsx':
        book = load_workbook(file)
        return {'sheets': book.sheetnames, 'rows': [[[c.value, c.data_type, c.font.bold, c.number_format] for c in row]
                                                    for row in book['Dispatch'].iter_rows()]}
    deck = Presentation(file)
    return {'size': [deck.slide_width, deck.slide_height], 'slides': [
        {'notes': slide.notes_slide.notes_text_frame.text, 'shapes': [
            {'box': [shape.left, shape.top, shape.width, shape.height], 'text': shape.text,
             'points': [run.font.size.pt if run.font.size else None for p in shape.text_frame.paragraphs for run in p.runs]}
            for shape in slide.shapes]} for slide in deck.slides]}


def document_parts(file):
    with ZipFile(file) as archive:
        parts = {name: archive.read(name) for name in archive.namelist()}
    core = ET.fromstring(parts['docProps/core.xml'])
    # Two exports of one live journal get different ZIP timestamps and export times.
    core.find('{http://purl.org/dc/terms/}modified').text = ''
    parts['docProps/core.xml'] = ET.tostring(core)
    return parts


mode, source, *files = sys.argv[1:]
source = Path(source)
if mode == 'generate':
    generate(source)
elif mode == 'same-live-docx':
    expected, actual = document_parts(source), document_parts(Path(files[0]))
    changed = [name for name in sorted(expected.keys() | actual.keys()) if expected.get(name) != actual.get(name)]
    assert not changed, {'changedParts': changed}
    print(json.dumps({'passed': True, 'unchangedParts': len(actual)}))
else:
    expected = read(source)
    if mode in ('owner', 'owner-ai', 'peer-during'):
        expected['paragraphs'].append(['Operations note: reserve bay three for the late truck.', None, 'Normal'])
        if mode != 'owner':
            expected['paragraphs'][0][0] = 'Dispatch report: 28 orders'
        if mode == 'peer-during':
            expected['paragraphs'][1][0] = 'Review: dock capacity confirmed by finance.'
    elif mode != 'original':
        if source.suffix == '.docx':
            expected['paragraphs'][0][0] = 'Dispatch report: 28 orders'
            expected['paragraphs'][1][1] = WD_ALIGN_PARAGRAPH.CENTER
        elif source.suffix == '.xlsx':
            expected['rows'][1][1][0] = 28
            expected['rows'][1][2][2] = True
            if mode == 'peer':
                expected['rows'][2][2][0] = 'Confirmed by finance'
        else:
            shapes = expected['slides'][0]['shapes']
            shapes[0]['text'] = 'Dispatch report: 28 orders'
            shapes[1]['points'] = [28]
    actual = read(Path(files[0]))
    assert actual == expected, {'actual': actual, 'expected': expected}
    print(json.dumps({'passed': True, 'state': actual}))
