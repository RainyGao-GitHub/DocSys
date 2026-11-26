"""Compare saved PPTX content, allowing only explicit OOXML round-trip defaults."""
from collections import Counter
from hashlib import sha256
from io import BytesIO
import re
from zipfile import ZipFile
import xml.etree.ElementTree as ET

from office_journey_checks import NS, inspect_pptx, relationships, xml
from office_selection_checks import EMPTY_NOTES_TEMPLATE, PRESENTATION, notes_inventory, presentation_notes


A = '{' + NS['a'] + '}'
C = '{http://schemas.openxmlformats.org/drawingml/2006/chart}'
P = '{' + NS['p'] + '}'
R = '{' + NS['r'] + '}'
P14 = '{http://schemas.microsoft.com/office/powerpoint/2010/main}'
MC = '{http://schemas.openxmlformats.org/markup-compatibility/2006}'
XML_SPACE = '{http://www.w3.org/XML/1998/namespace}space'
CREATION_ID = '{BB962C8B-B14F-4D97-AF65-F5344CB8AC3E}'
DEFAULTS = {
    P + 'sld': {'show': '1'},
    P + 'sldMaster': {'preserve': '0'},
    P + 'sldLayout': {'matchingName': ''},
    P + 'cSld': {'name': ''},
    P + 'cNvPr': {'hidden': '0'},
    P + 'nvPr': {'isPhoto': '0', 'userDrawn': '0'},
    P + 'ph': {'hasCustomPrompt': '0'},
    P + 'spPr': {'bwMode': 'auto'},
    P + 'grpSpPr': {'bwMode': 'auto'},
    P + 'bgPr': {'shadeToTitle': '0'},
    A + 'spPr': {'bwMode': 'auto'},
    A + 'tblPr': dict.fromkeys(('bandCol', 'bandRow', 'firstCol', 'firstRow', 'lastCol', 'lastRow'), '0'),
}
OTHER_BOOLEANS = {
    P + 'sld': ('showMasterPhAnim',),
    P + 'sldLayout': ('showMasterPhAnim', 'preserve', 'userDrawn'),
    P + 'cNvSpPr': ('txBox',),
    P + 'hf': ('dt', 'ftr', 'hdr', 'sldNum'),
    A + 'bodyPr': ('rtlCol',),
    A + 'rPr': ('b', 'i'),
    A + 'defRPr': ('b', 'i'),
    A + 'endParaRPr': ('b', 'i'),
    A + 'spLocks': ('noGrp', 'noRot', 'noChangeAspect'),
}
DEFAULTS[A + 'xfrm'] = {'rot': '0', 'flipH': '0', 'flipV': '0'}
EMPTY_PROPERTIES = {
    (A + 'p', A + 'pPr'), (A + 'fld', A + 'pPr'),
    (A + 'p', A + 'endParaRPr'), (A + 'pPr', A + 'defRPr'),
    (A + 'r', A + 'rPr'), (A + 'fld', A + 'rPr'),
    (P + 'sld', P + 'timing'),
    (P + 'cNvCxnSpPr', A + 'cxnSpLocks'),
    (A + 'stretch', A + 'fillRect'),
    (A + 'path', A + 'fillToRect'),  # Missing or empty rectangle uses zero offsets.
    (P + 'bgPr', A + 'effectLst'),
    (P + 'spPr', A + 'effectLst'),
}
TRANSFORM_POINTS = {
    A + local: dict.fromkeys(keys, '0') for local, keys in (
        ('off', ('x', 'y')), ('ext', ('cx', 'cy')),
        ('chOff', ('x', 'y')), ('chExt', ('cx', 'cy')),
    )
}


def empty(node):
    return not (node.attrib or len(node) or (node.text or '').strip() or (node.tail or '').strip())


def children_are(node, *tags):
    return [child.tag for child in node] == list(tags)


def is_creation_id(node):
    if node.attrib or not children_are(node, P + 'ext'):
        return False
    ext = node[0]
    if ext.attrib != {'uri': CREATION_ID} or not children_are(ext, P14 + 'creationId'):
        return False
    marker = ext[0]
    return (set(marker.attrib) == {'val'} and marker.get('val').isascii()
            and marker.get('val').isdecimal() and not len(marker)
            and not any((item.text or '').strip() or (item.tail or '').strip() for item in node.iter()))


def no_effect_transition(node):
    # The converter writes these two click-only branches even when there is no effect.
    if node.attrib or not children_are(node, MC + 'Choice', MC + 'Fallback'):
        return False
    choice, fallback = node
    return (choice.attrib == {'Requires': 'p159'} and not fallback.attrib
            and all(children_are(branch, P + 'transition') and not len(branch[0]) for branch in node)
            and choice[0].attrib == {'advClick': '1', P14 + 'dur': '2000'}
            and fallback[0].attrib == {'advClick': '1'}
            and not any((item.text or '').strip() or (item.tail or '').strip() for item in node.iter()))


def remove_empty_first_run(body):
    # Preserve the empty paragraph and its typing style. An empty language-only
    # run in front of the explicit end style contributes no characters or font.
    paragraph = body.find('a:p', NS)
    if paragraph is None or not children_are(paragraph, A + 'pPr', A + 'r', A + 'endParaRPr'):
        return
    props, run, end = paragraph
    if (props.attrib == {'algn': 'l'} and not len(props) and end.get('sz') and end.get('lang')
            and not run.attrib and (run.text or '') == '' and (run.tail or '').strip() == ''
            and children_are(run, A + 'rPr', A + 't') and set(run[0].attrib) == {'lang'}
            and not len(run[0]) and not run[0].text and not (run[0].tail or '').strip()
            and not run[1].text and empty(run[1])):
        paragraph.remove(run)


def normalize(root, placeholder_animations, explicit_header_footer):
    if root.tag in (P + 'sldLayout', P + 'sldMaster'):
        for shape in root.findall('p:cSld/p:spTree/p:sp', NS):
            placeholder = shape.find('p:nvSpPr/p:nvPr/p:ph', NS)
            if placeholder is None:
                continue
            field_type = {'dt': 'datetimefigureout', 'sldNum': 'slidenum'}.get(placeholder.get('type'))
            for field in shape.findall('p:txBody/a:p/a:fld', NS):
                if field.get('type', '').lower() == field_type:
                    text = field.find('a:t', NS)
                    if text is not None and not len(text):
                        text.text = None  # Volatile placeholder cache; keep authored slide fields.
    for node in reversed(list(root.iter())):
        if len(node) and not (node.text or '').strip() and node.get(XML_SPACE) != 'preserve':
            node.text = None  # Indentation around child elements, not a text run.
        defaults = DEFAULTS.get(node.tag, {})
        for name in (*defaults, *OTHER_BOOLEANS.get(node.tag, ())):
            if node.get(name) in ('true', 'false'):
                node.set(name, {'true': '1', 'false': '0'}[node.get(name)])
        for name, value in defaults.items():
            if node.get(name) == value:
                del node.attrib[name]
        if node.tag in (A + 'rPr', A + 'defRPr', A + 'endParaRPr') and 'smtId' not in node.attrib:
            node.attrib.pop('smtClean', None)  # Smart-tag cache with no smart-tag identity.
        if node.tag == P + 'hf' and not explicit_header_footer:
            for name in OTHER_BOOLEANS[P + 'hf']:
                if node.get(name) == '1':
                    del node.attrib[name]
        if node.tag in (P + 'sld', P + 'sldLayout') and not placeholder_animations:
            if node.get('showMasterPhAnim') == '0':
                del node.attrib['showMasterPhAnim']
        if node.tag == A + 'prstGeom' and node.get('prst') == 'roundRect':
            adjustments = node.find(A + 'avLst')
            if (adjustments is not None and not adjustments.attrib and children_are(adjustments, A + 'gd')
                    and adjustments[0].attrib == {'name': 'adj', 'fmla': 'val 16667'} and not len(adjustments[0])
                    and not (adjustments[0].text or '').strip() and not (adjustments[0].tail or '').strip()):
                adjustments.remove(adjustments[0])
        if node.tag == A + 'prstGeom' and node.get('prst') == 'leftArrow':
            adjustments = node.find(A + 'avLst')
            if adjustments is not None and not adjustments.attrib and list(adjustments) and all(
                    guide.tag == A + 'gd' and not len(guide) and guide.attrib in (
                        {'name': 'adj1', 'fmla': 'val 50000'}, {'name': 'adj2', 'fmla': 'val 50000'}) for guide in adjustments):
                # DrawingML's two leftArrow defaults are materialized on export.
                del adjustments[:]
        for child in list(node):
            key = (node.tag, child.tag)
            if ((key in EMPTY_PROPERTIES and empty(child))
                    or (node is root and child.tag == P + 'hf' and not explicit_header_footer and empty(child))
                    or (key == (P + 'cSld', P + 'extLst') and is_creation_id(child))
                    or (key == (C + 'dLbls', C + 'showLeaderLines') and child.attrib == {'val': '0'}
                        and not len(child) and not (child.text or '').strip() and not (child.tail or '').strip())
                    or (key == (P + 'sld', MC + 'AlternateContent') and no_effect_transition(child))):
                node.remove(child)
        if root.tag == P + 'sld' and node.tag == P + 'sp':
            props = node.find('p:nvSpPr/p:cNvSpPr', NS)
            body = node.find('p:txBody', NS)
            if props is not None and props.get('txBox') == '1' and body is not None:
                remove_empty_first_run(body)
    # spTree is the page root, not an authored nested group.
    grp = root.find('p:cSld/p:spTree/p:grpSpPr', NS)
    transform = grp.find('a:xfrm', NS) if grp is not None else None
    if (transform is not None and not transform.attrib and children_are(transform, *TRANSFORM_POINTS)
            and all(point.attrib == TRANSFORM_POINTS[point.tag] and not len(point) for point in transform)
            and not any((node.text or '').strip() or (node.tail or '').strip() for node in transform.iter())):
        grp.remove(transform)


def label(tag):
    return tag.rsplit('}', 1)[-1]


def signature_text(node):
    text = node.text or ''
    if len(node) and not text.strip() and node.get(XML_SPACE) != 'preserve':
        return ''
    return text


def exact_tree(node):
    return (node.tag, node.attrib, signature_text(node), (node.tail or '').strip(), [exact_tree(c) for c in node])


def generated_notes(original, candidate, candidate_input):
    """The established empty-notes fixture must match, including its theme."""
    if notes_inventory(original) or not notes_inventory(candidate):
        return set()
    ignored = set(presentation_notes(inspect_pptx(candidate_input), original, candidate))
    if not ignored:
        return set()
    # Guard the shared fixture matcher with a whitespace- and formatting-preserving
    # comparison and require an explicit link to the same default notes master.
    master_list = xml(candidate, PRESENTATION).find('p:notesMasterIdLst', NS)
    if master_list is None or master_list.attrib or not children_are(master_list, P + 'notesMasterId'):
        return set()
    entry = master_list[0]
    if set(entry.attrib) != {R + 'id'} or len(entry) or any((n.text or '').strip() or (n.tail or '').strip()
                                                          for n in (master_list, entry)):
        return set()
    kind, target, mode = relationships(candidate, PRESENTATION).get(entry.get(R + 'id'), (None, None, None))
    if kind != 'notesMaster' or mode is not None or target not in ignored:
        return set()
    template = {}
    for part in ET.parse(EMPTY_NOTES_TEMPLATE).getroot():
        node = part[0]
        normalize(node, False, False)
        template[node.tag] = exact_tree(node)
    for path in ignored:
        node = xml(candidate, path)
        normalize(node, False, False)
        if exact_tree(node) != template.get(node.tag):
            return set()
    return ignored


def normalize_chart_axes(root):
    plot = root.find(f'{C}chart/{C}plotArea')
    if plot is None:
        return
    definitions = [axis.find(C + 'axId') for axis in plot if axis.tag in {C + t for t in ('catAx', 'dateAx', 'valAx', 'serAx')}]
    ids = [axis.get('val') for axis in definitions if axis is not None]
    references = [node for node in plot.iter() if node.tag in (C + 'axId', C + 'crossAx')]
    if len(definitions) != len(ids) or None in ids or len(set(ids)) != len(ids) or any(node.get('val') not in ids for node in references):
        return
    mapping = {val: str(index) for index, val in enumerate(ids)}
    for node in references:
        node.set('val', mapping[node.get('val')])


def embedded_workbook_state(data):
    with ZipFile(BytesIO(data)) as workbook:
        parts = {part.filename: workbook.read(part) for part in workbook.infolist() if not part.is_dir()}
    tables = {name: match[1] for name in parts if (match := re.fullmatch(r'xl/tables/table([0-9]+)\.xml', name))}
    sheets = [name for name in parts if re.fullmatch(r'xl/worksheets/sheet[0-9]+\.xml', name)]
    if len(tables) == len(sheets) == 1:
        # The chart converter allocates a fresh table number when it writes the embedded workbook.
        # Keep the definition, sheet reference and content type in the comparison.
        table, = tables
        sheet, = sheets
        relative = '../tables/' + table.rsplit('/', 1)[1]
        rel_path = 'xl/worksheets/_rels/' + sheet.rsplit('/', 1)[1] + '.rels'
        rels = ET.fromstring(parts[rel_path]) if rel_path in parts else ()
        types = ET.fromstring(parts['[Content_Types].xml'])
        refs = [rel for rel in rels if rel.get('Target') in (relative, '/' + table)
                and rel.get('Type', '').endswith('/table') and rel.get('TargetMode') != 'External']
        overrides = [entry for entry in types if entry.get('PartName') == '/' + table]
        definition = ET.fromstring(parts[table])
        if len(refs) == len(overrides) == 1 and definition.get('id') == tables[table]:
            refs[0].set('Target', '../tables/table.xml')
            overrides[0].set('PartName', '/xl/tables/table.xml')
            definition.set('id', '1')
            # Content types are keyed by extension or part name. The converter can reorder the declarations.
            keys = [(entry.tag, entry.get('PartName') or entry.get('Extension')) for entry in types]
            if len(set(keys)) == len(keys):
                types[:] = [entry for _, entry in sorted(zip(keys, types), key=lambda item: item[0])]
            parts[rel_path] = ET.tostring(rels)
            parts['[Content_Types].xml'] = ET.tostring(types)
            parts['xl/tables/table.xml'] = ET.tostring(definition)
            del parts[table]
    return repr(sorted((name, sha256(content).hexdigest()) for name, content in parts.items())).encode()


def part_state(package, ignored_notes, explicit_header_footer):
    """Read package parts by path; resolve relationship IDs before comparing XML."""
    available = set(package.namelist())
    paths = {path for path in available if path.startswith('ppt/') and not path.endswith(('/', '.rels'))}
    paths -= ignored_notes
    if PRESENTATION not in paths:
        raise ValueError('Presentation part is missing')
    # View state controls the editor viewport, rather than the saved slide content.
    paths.discard('ppt/viewProps.xml')
    links_by_part = {}
    pending = set(paths)
    while pending:
        path = pending.pop()
        links = {}
        for key, (kind, target, mode) in relationships(package, path).items():
            if mode != 'External' and (target in ignored_notes or (kind, target) == ('viewProps', 'ppt/viewProps.xml')):
                continue
            links[key] = (kind, target, mode or 'Internal')
        links_by_part[path] = links
        for _, target, mode in links.values():
            if mode == 'Internal' and target not in available:
                raise ValueError(f'Missing relationship target in {path}')
            if mode == 'Internal' and target not in paths:
                paths.add(target)
                pending.add(target)
    docs = {path: xml(package, path) for path in paths if path.endswith('.xml')}
    if ignored_notes:
        root = docs[PRESENTATION]
        root.remove(root.find('p:notesMasterIdLst', NS))
    animated = any(not empty(timing) for root in docs.values() for timing in root.iter(P + 'timing'))
    table_styles = docs.get('ppt/tableStyles.xml')
    default_table_style = table_styles.get('def') if table_styles is not None else None
    for root in docs.values():
        normalize(root, animated, explicit_header_footer)
        if root.tag == C + 'chartSpace':
            normalize_chart_axes(root)
        for props in root.iter(A + 'tblPr'):
            style = props.find(A + 'tableStyleId')
            if style is not None and style.text == default_table_style and default_table_style and not len(style) and not style.attrib:
                props.remove(style)
        for body in root.findall('.//a:tc/a:txBody', NS):
            styles = body.find(A + 'lstStyle')
            if styles is not None and empty(styles):
                body.remove(styles)
    state = {}
    for path in sorted(paths):
        root = docs.get(path)
        links = links_by_part[path]
        if root is None:
            data = package.read(path)
            if path.startswith('ppt/embeddings/') and path.endswith('.xlsx'):
                # Repacking the ZIP changes timestamps and compression without changing workbook entries.
                data = embedded_workbook_state(data)
            state[path] = sha256(data).hexdigest(), sorted(links.values())
            continue
        for node in root.iter():
            for key, value in list(node.attrib.items()):
                if key.startswith(R):
                    # ElementTree attributes are strings. Use a stable tuple encoding.
                    node.set(key, repr(links[value]))
        state[path] = root, sorted(links.values())
    return state


def has_header_footer_overrides(package):
    for path in package.namelist():
        if path.startswith(('ppt/slideLayouts/', 'ppt/slideMasters/', 'ppt/notesMasters/')) and path.endswith('.xml'):
            for flags in xml(package, path).findall('p:hf', NS):
                if any(k not in OTHER_BOOLEANS[P + 'hf'] or v not in ('1', 'true') for k, v in flags.attrib.items()):
                    return True
    return False


def emu_roundoff(tag, parent, name, before, after):
    coordinate = parent in (A + 'xfrm', P + 'xfrm') and name in TRANSFORM_POINTS.get(tag, {})
    margin = tag == A + 'pPr' and name == 'marL'
    if (coordinate or margin) and before is not None and after is not None:
        try:
            return abs(int(before) - int(after)) <= 1
        except ValueError:
            return False
    return False


def indexed_children(node):
    counters = Counter()
    children = {}
    for child in node:
        counters[child.tag] += 1
        children[(child.tag, counters[child.tag])] = child
    return children


def pptx_restoration_differences(before, after, limit=40, project=None):
    """Return saved-deck differences with paths. Empty means equivalent within scope.

    Slide, layout and notes relationships, themes, and the chart/image parts remain
    in scope. The notes-page dimensions are exact. Package metadata and the editor
    viewport are outside this comparison. Unresolved parts or defaults fail closed.
    """
    if limit < 1:
        raise ValueError('Difference limit must be positive')
    with ZipFile(before) as source, ZipFile(after) as restored:
        flags = has_header_footer_overrides(source) or has_header_footer_overrides(restored)
        left = part_state(source, set(), flags)
        right = part_state(restored, generated_notes(source, restored, after), flags)
    if project is not None:
        project(left, right)

    differences = []

    def add(path, before, after):
        if len(differences) < limit and before != after:
            differences.append({'path': path, 'before': before, 'after': after})

    def compare(a, b, path, parent=None):
        if len(differences) >= limit:
            return
        if a.tag != b.tag:
            add(path, a.tag, b.tag)
            return
        for key in sorted(set(a.attrib) | set(b.attrib)):
            x, y = a.get(key), b.get(key)
            if x != y and not emu_roundoff(a.tag, parent, key, x, y):
                add(path + '/@' + label(key), x, y)
        add(path + '/#text', signature_text(a), signature_text(b))
        add(path + '/#tail', a.tail if (a.tail or '').strip() else '', b.tail if (b.tail or '').strip() else '')
        lc, rc = indexed_children(a), indexed_children(b)
        common = lc.keys() & rc.keys()
        add(path + '/order', [key for key in lc if key in common], [key for key in rc if key in common])
        for key in dict.fromkeys((*lc, *rc)):
            tag, index = key
            child_path = f'{path}/{label(tag)}[{index}]'
            if key not in common:
                add(child_path, 'present' if key in lc else 'absent', 'present' if key in rc else 'absent')
            else:
                compare(lc[key], rc[key], child_path, a.tag)

    def part_order(path):
        # Lead with the deck-level fidelity checks before per-slide details.
        return (0 if path == 'ppt/presentation.xml' else 1 if path.startswith('ppt/theme/') else 2, path)

    for path in sorted(set(left) | set(right), key=part_order):
        if path not in left or path not in right:
            add(path, 'present' if path in left else 'absent', 'present' if path in right else 'absent')
            continue
        a, ar = left[path]
        b, br = right[path]
        add(path + '/relationships', ar, br)
        if isinstance(a, str) and isinstance(b, str):
            add(path + '/sha256', a, b)
        else:
            compare(a, b, f'{path}/{label(a.tag)}')
    return differences
