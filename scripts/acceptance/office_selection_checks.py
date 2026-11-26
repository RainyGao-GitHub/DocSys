#!/usr/bin/env python3
"""Independent OOXML oracle for the disposable native-selection fixtures."""
import argparse
import io
import json
import math
from pathlib import Path
import xml.etree.ElementTree as ET
import zipfile

from office_journey_checks import (
    NS, canonical, evaluate, inspect_pptx, inspect_xlsx, ppt_semantic, relationships, semantic_differences,
    texts, word_document_semantic, word_signature, word_support, xml,
)

WORD_OLD = '请在周四下班前提交验收材料。'
WORD_NEW = '请在周五下午三点前提交验收材料。'
WORD_REFERENCE = '口径说明：本期验收窗口延至周五下午三点。'
PPT_OLD = '项目周报'
PPT_NEW = '青禾项目｜第47周进展'
STATUS_OLD = '待复核'
STATUS_NEW = '已复核'
CURRENT = '当期费用'
HISTORY = '历史费用'
TARGET_CELLS = ('D2', 'D3', 'D4')
REL_ID = '{' + NS['r'] + '}id'
PRESENTATION = 'ppt/presentation.xml'
EMPTY_NOTES_TEMPLATE = Path(__file__).with_name('office-selection-empty-notes.xml')


def rewrite_member(source, member, root):
    output = io.BytesIO()
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(output, 'w') as edited:
        for name in original.namelist():
            data = ET.tostring(root, encoding='utf-8') if name == member else original.read(name)
            edited.writestr(name, data)
    output.seek(0)
    return output


def word_model(package, document):
    return {'document': word_signature(word_document_semantic(package, document)),
            'support': word_support(package, document)[0]}


def body_text(document):
    return [''.join(texts(p, 'w')) for p in document.findall('w:body/w:p', NS)]


def compare_word(source, candidate, changed):
    part = 'word/document.xml'
    with zipfile.ZipFile(source) as before, zipfile.ZipFile(candidate) as after:
        expected_doc, actual_doc = xml(before, part), xml(after, part)
        original = body_text(expected_doc)
        paragraphs = expected_doc.findall('w:body/w:p', NS)
        target = paragraphs[2].findall('w:r/w:t', NS)
        fixture = (len(original) == 7 and original.count(WORD_OLD) == 2 and original[1:6] == [
            '本期提醒', WORD_OLD, WORD_REFERENCE, '历史记录（上期）', WORD_OLD]
            and len(target) == 1 and target[0].text == WORD_OLD)
        if changed and fixture:
            target[0].text = WORD_NEW
        actual = body_text(actual_doc)
        return word_model(before, expected_doc), word_model(after, actual_doc), {
            'sourceFixture': fixture,
            'onlyCurrentReminderChanged': actual == body_text(expected_doc),
            'referenceAndArchiveUnchanged': actual[3:6] == original[3:6],
        }


def slide_parts(package):
    rels = relationships(package, PRESENTATION)
    return [rels[entry.get(REL_ID)][1] for entry in xml(package, PRESENTATION).findall('p:sldIdLst/p:sldId', NS)]


def notes_inventory(package):
    return {part for part in package.namelist() if part.endswith('.xml')
            and part.startswith(('ppt/notesSlides/', 'ppt/notesMasters/'))}


def presentation_notes(deck, source, candidate):
    """Ignore only the known empty template added to a source with no notes parts."""
    source_notes, notes = notes_inventory(source), notes_inventory(candidate)
    if source_notes or not notes:
        return []
    empty_slide, empty_master, empty_theme = [part[0] for part in ET.parse(EMPTY_NOTES_TEMPLATE).getroot()]
    rels = {part.replace('/_rels/', '/')[:-5]: relationships(candidate, part.replace('/_rels/', '/')[:-5])
            for part in candidate.namelist() if '/_rels/' in part and part.endswith('.rels')}
    slides = slide_parts(candidate)
    masters = [target for kind, target, mode in rels[PRESENTATION].values() if kind == 'notesMaster' and mode is None]
    if len(masters) != 1:
        return []
    master = masters[0]
    if master not in notes or ppt_semantic(xml(candidate, master)) != ppt_semantic(empty_master):
        return []
    master_rels = list(rels.get(master, {}).values())
    if len(master_rels) != 1 or master_rels[0][0] != 'theme' or master_rels[0][2] is not None:
        return []
    theme = master_rels[0][1]
    if theme in source.namelist() or not any(m['part'] == theme for m in deck['themeFontMappings']):
        return []
    if canonical(xml(candidate, theme)) != canonical(empty_theme):
        return []
    used_by = {owner for owner, entries in rels.items() if any(t == theme for _, t, _ in entries.values())}
    # Only the empty notes master and the presentation's duplicate theme inventory link may use this theme.
    if not used_by <= {master, PRESENTATION}:
        return []
    theme_ids = {rid for rid, (kind, target, _) in rels[PRESENTATION].items() if kind == 'theme' and target == theme}
    if any(node.get(REL_ID) in theme_ids for node in xml(candidate, PRESENTATION).iter()):
        return []
    generated = {master}
    for slide in slides:
        found = [target for kind, target, mode in rels.get(slide, {}).values() if kind == 'notesSlide' and mode is None]
        if not found:
            continue
        if len(found) != 1 or found[0] in generated or found[0] not in notes:
            return []
        part = found[0]
        if set(rels.get(part, {}).values()) != {('notesMaster', master, None), ('slide', slide, None)}:
            return []
        if ppt_semantic(xml(candidate, part)) != ppt_semantic(empty_slide):
            return []
        generated.add(part)
    if len(generated) == 1 or generated != notes:
        return []
    for slide in deck['slides']:
        slide['notes'] = []
    deck['themeFontMappings'] = [entry for entry in deck['themeFontMappings'] if entry['part'] != theme]
    # The base OOXML inspector appends text style/theme entries in package path order.
    parts = sorted(package_part for package_part in candidate.namelist() if package_part.endswith('.xml')
                   and package_part.startswith(('ppt/theme/', 'ppt/slideMasters/slideMaster')))
    deck['typography'].pop(parts.index(theme))
    return sorted(generated | {theme})


def notes_parts(package, ignored):
    return {part: ppt_semantic(xml(package, part), package, relationships(package, part))
            for part in sorted(notes_inventory(package) - set(ignored))}


def compare_ppt(source, candidate, changed):
    before, after = inspect_pptx(source), inspect_pptx(candidate)
    fixture = len(before['slides']) == 2 and all(slide['title'] == PPT_OLD for slide in before['slides'])
    fixture = fixture and before['slides'][0]['text'][1].startswith('第47周') and before['slides'][1]['text'][1].startswith('第46周')
    if changed and fixture:
        with zipfile.ZipFile(source) as package:
            first, _ = slide_parts(package)
            slide = xml(package, first)
            title = slide.find('p:cSld/p:spTree/p:sp/p:txBody/a:p/a:r/a:t', NS)
            if title is None or title.text != PPT_OLD:
                raise ValueError('The first source object is not the expected title')
            title.text = PPT_NEW
        expected = inspect_pptx(rewrite_member(source, first, slide))
    else:
        expected = before
    for deck in (expected, after):
        for slide in deck['slides']:
            slide.pop('noteText')  # Authored notes remain in the semantic notes tree.
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(candidate) as actual:
        ignored = presentation_notes(after, original, actual)
        expected['notesParts'] = notes_parts(original, [])
        after['notesParts'] = notes_parts(actual, ignored)
    return expected, after, {
        'sourceFixture': fixture,
        'onlyCurrentTitleChanged': [s['text'] for s in after['slides']] == [s['text'] for s in expected['slides']],
        'archiveSlideUnchanged': len(after['slides']) == 2 and not semantic_differences(expected['slides'][1], after['slides'][1]),
    }, {'generatedEmptyNotesParts': ignored}


def normalize_formula_caches(book):
    results, invalid = {}, []
    for sheet, details in book.items():
        for address, cell in details['cells'].items():
            if cell['formula'] is None:
                continue
            computed = evaluate(book, sheet, address)[0]
            label = sheet + '!' + address
            results[label] = computed
            cached = cell['value']
            if cached is not None and (not isinstance(cached, (int, float)) or not math.isclose(cached, computed, rel_tol=0, abs_tol=1e-7)):
                invalid.append({'cell': label, 'cached': cached, 'computed': computed})
            cell['value'] = computed
    return results, invalid


def inspect_selection_xlsx(file):
    # Normalize only the two style serializations emitted for this fixture.
    member = 'xl/styles.xml'
    with zipfile.ZipFile(file) as package:
        styles = xml(package, member)
    if styles.find('s:colors/s:indexedColors', NS) is None:
        # ECMA-376 default indexed palette: 46 is CC99FF. Custom palettes are
        # resolved by inspect_xlsx and must never be replaced with this default.
        for color in styles.findall('s:fills/s:fill/s:patternFill[@patternType="solid"]/s:fgColor[@indexed="46"]', NS):
            if set(color.attrib) == {'indexed'}:
                del color.attrib['indexed']
                color.set('rgb', '00CC99FF')
    base_styles = styles.findall('s:cellStyleXfs/s:xf', NS)
    for xf in styles.findall('s:cellXfs/s:xf', NS):
        direct = xf.find('s:alignment', NS)
        if (xf.get('xfId') == '0' and len(base_styles) == 1
                and base_styles[0].find('s:alignment', NS) is None
                and base_styles[0].get('applyAlignment') is None
                and direct is not None and direct.attrib == {'horizontal': 'center'} and not len(direct)
                and xf.get('applyAlignment') in (None, '1', 'true')):
            # The direct centered alignment and the base are identical in these two encodings.
            # Retain the alignment itself and any explicit false applyAlignment.
            xf.set('applyAlignment', '1')
    return inspect_xlsx(rewrite_member(file, member, styles))


def compare_xlsx(source, candidate, changed):
    before, after = inspect_selection_xlsx(source), inspect_selection_xlsx(candidate)
    targets = {sheet: {address: details['cells'].get(address, {}) for address in addresses}
               for sheet, details, addresses in [(CURRENT, before[CURRENT], ('D2', 'D3', 'D4', 'D5')),
                                                  (HISTORY, before[HISTORY], ('D2', 'D3'))]}
    fixture = list(before) == [CURRENT, HISTORY, '费用汇总'] and all(
        cell.get('type') == 'text' and cell.get('value') == STATUS_OLD
        for batch in targets.values() for cell in batch.values())
    if changed and fixture:
        for address in TARGET_CELLS:
            targets[CURRENT][address]['value'] = STATUS_NEW
    source_results, source_invalid = normalize_formula_caches(before)
    actual_results, actual_invalid = normalize_formula_caches(after)
    formula_results = {CURRENT+'!E2': 145.5, CURRENT+'!E3': 176, CURRENT+'!E4': 60, CURRENT+'!E5': 24, CURRENT+'!E6': 405.5,
                       HISTORY+'!E2': 56, HISTORY+'!E3': 37.5, HISTORY+'!E4': 93.5, '费用汇总!B2': 405.5}
    status_ok = {sheet: {address: after.get(sheet, {}).get('cells', {}).get(address, {}).get('value')
                         for address in batch} == {address: cell['value'] for address, cell in batch.items()}
                 for sheet, batch in targets.items()}
    # Key order is significant for visible workbook tab order.
    return {'order': list(before), 'sheets': before}, {'order': list(after), 'sheets': after}, {
        'sourceFixture': fixture and source_results == formula_results and not source_invalid,
        'selectedAndUnselectedCurrentStatusesCorrect': status_ok[CURRENT],
        'historicalStatusesUnchanged': status_ok[HISTORY],
        'formulaResultsAndCachesCorrect': actual_results == formula_results and not actual_invalid,
    }, {'formulaResults': actual_results, 'staleFormulaCaches': actual_invalid}


def check(kind, source, candidate, changed):
    comparisons = {'docx': compare_word, 'pptx': compare_ppt, 'xlsx': compare_xlsx}
    expected, actual, checks, *extra = comparisons[kind](source, candidate, changed)
    differences = semantic_differences(expected, actual, kind)
    checks['allOtherContentAndFormattingPreserved'] = not differences
    return {'passed': all(checks.values()), 'expectedPhase': 'edited' if changed else 'original',
            'checks': checks, 'differences': differences, **(extra[0] if extra else {})}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('format', choices=['docx', 'pptx', 'xlsx'])
    parser.add_argument('--before', required=True, type=Path)
    parser.add_argument('--after', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--expect-original', action='store_true')
    args = parser.parse_args()
    try:
        report = check(args.format, args.before, args.after, not args.expect_original)
    except (OSError, ValueError, KeyError, IndexError, TypeError, ET.ParseError, zipfile.BadZipFile) as error:
        report = {'passed': False, 'error': str(error)}
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        return 2
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
