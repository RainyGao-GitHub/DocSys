"""Offline regressions for round-undo comparison of saved PPTX packages."""
import io
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile
import xml.etree.ElementTree as ET

from PIL import Image
from pptx import Presentation
from pptx.chart.data import CategoryChartData
from pptx.enum.chart import XL_CHART_TYPE
from pptx.opc.constants import RELATIONSHIP_TYPE as RT
from pptx.util import Inches

from office_round_checks import verify, verify_client_review
from office_round_fixtures import client_review, kickoff_process, launch_text_polish, project_schedule, qbr_rebrand, sales_review, teambuilding, training_deck, weekly_status_table
from office_round_ppt_semantics import A, C, CREATION_ID, MC, NS, P, P14, PRESENTATION, R, pptx_restoration_differences
from test_office_selection_checks import attach_generated_notes


SLIDE = 'ppt/slides/slide1.xml'
NOTES = 'ppt/notesSlides/notesSlide1.xml'
MASTER = 'ppt/notesMasters/notesMaster1.xml'
THEME = 'ppt/theme/theme1.xml'
CHART = 'ppt/charts/chart1.xml'


def picture(color):
    stream = io.BytesIO()
    Image.new('RGB', (8, 8), color).save(stream, 'PNG')
    return stream.getvalue()


def fixture(speaker_note=None):
    deck = Presentation()
    slide = deck.slides.add_slide(deck.slide_layouts[6])
    frame = slide.shapes.add_textbox(Inches(1), Inches(1), Inches(4), Inches(2)).text_frame
    paragraph = frame.paragraphs[0]
    paragraph._p.get_or_add_pPr().set('marL', '304800')
    run = paragraph.add_run()
    run.text = 'Quarterly renewals'
    run.font.name = 'Arial'
    paragraph.add_run().text = ' '  # A whitespace-only run between styled runs is still authored text.
    paragraph.add_run().text = 'report'
    slide.shapes.add_picture(io.BytesIO(picture('red')), Inches(6), Inches(1))
    chart_data = CategoryChartData()
    chart_data.categories = ['January', 'February']
    chart_data.add_series('Renewals', (7, 9))
    slide.shapes.add_chart(XL_CHART_TYPE.COLUMN_CLUSTERED, Inches(1), Inches(3), Inches(4), Inches(3), chart_data)
    if speaker_note is not None:
        slide.notes_slide.notes_text_frame.text = speaker_note
    output = io.BytesIO()
    deck.save(output)
    return output.getvalue()


def rewrite(source, *changes):
    with ZipFile(io.BytesIO(source)) as package:
        parts = {name: package.read(name) for name in package.namelist()}
    for member, change in changes:
        if isinstance(change, bytes):
            parts[member] = change
        else:
            root = ET.fromstring(parts[member])
            change(root)
            parts[member] = ET.tostring(root)
    output = io.BytesIO()
    with ZipFile(output, 'w') as package:
        for name, data in parts.items():
            package.writestr(name, data)
    return output.getvalue()


def slide_defaults(root):
    root.set('show', 'true')
    root.set('showMasterPhAnim', '0')
    first_box = root.find('p:cSld/p:spTree/p:sp/p:txBody', NS)
    paragraph = first_box.find('a:p', NS)
    paragraph.find('a:pPr', NS).set('marL', '304799')
    last_run = paragraph.findall('a:r', NS)[-1]
    last_run.insert(0, ET.Element(A + 'rPr'))
    ET.SubElement(paragraph, A + 'endParaRPr')
    group_properties = root.find('p:cSld/p:spTree/p:grpSpPr', NS)
    transform = ET.SubElement(group_properties, A + 'xfrm')
    ET.SubElement(transform, A + 'off', x='0', y='0')
    ET.SubElement(transform, A + 'ext', cx='0', cy='0')
    ET.SubElement(transform, A + 'chOff', x='0', y='0')
    ET.SubElement(transform, A + 'chExt', cx='0', cy='0')
    extension = ET.SubElement(root.find('p:cSld', NS), P + 'extLst')
    marker = ET.SubElement(extension, P + 'ext', uri=CREATION_ID)
    ET.SubElement(marker, P14 + 'creationId', val='12345')
    alternate = ET.SubElement(root, MC + 'AlternateContent')
    choice = ET.SubElement(alternate, MC + 'Choice', Requires='p159')
    ET.SubElement(choice, P + 'transition', {'advClick': '1', P14 + 'dur': '2000'})
    ET.SubElement(ET.SubElement(alternate, MC + 'Fallback'), P + 'transition', advClick='1')
    ET.SubElement(root, P + 'timing')


def add_empty_first_run(root, include_run):
    text_body = root.find('p:cSld/p:spTree/p:sp/p:txBody', NS)
    paragraph = ET.Element(A + 'p')
    text_body.insert(2, paragraph)
    ET.SubElement(paragraph, A + 'pPr', algn='l')
    if include_run:
        run = ET.SubElement(paragraph, A + 'r')
        ET.SubElement(run, A + 'rPr', lang='zh-CN')
        ET.SubElement(run, A + 't')
    ET.SubElement(paragraph, A + 'endParaRPr', lang='en-US', sz='1100')


def default_notes(source):
    def link_master(root):
        master_list = ET.Element(P + 'notesMasterIdLst')
        ET.SubElement(master_list, P + 'notesMasterId', {R + 'id': 'rIdNotesTestnotesMaster'})
        root.insert(1, master_list)

    return rewrite(attach_generated_notes(io.BytesIO(source)).getvalue(), (PRESENTATION, link_master))


class TrainingDeckChecks(unittest.TestCase):
    def test_undo_rejects_residual_timing_and_hidden_slide(self):
        case = 'pptx-training-deck-sections-animations'
        source = io.BytesIO()
        training_deck(source)
        source_bytes = source.getvalue()
        self.assertTrue(verify(case, io.BytesIO(source_bytes), io.BytesIO(source_bytes), True)['passed'])

        def add_timing(root):
            timing = ET.SubElement(root, P + 'timing')
            ET.SubElement(timing, P + 'tnLst')

        for part, mutate, check in (
            ('ppt/slides/slide2.xml', add_timing, 'timing'),
            ('ppt/slides/slide5.xml', lambda root: root.set('show', '0'), 'visibility'),
        ):
            with self.subTest(check=check):
                after = rewrite(source_bytes, (part, mutate))
                report = verify(case, io.BytesIO(source_bytes), io.BytesIO(after), True)
                self.assertFalse(report['passed'])
                self.assertFalse(report['checks'][check])


class SalesReviewChecks(unittest.TestCase):
    def test_undo_rejects_leftover_link_and_changed_workbook(self):
        from openpyxl import load_workbook
        source = io.BytesIO()
        sales_review(source)
        self.assertTrue(verify('pptx-sales-review-chart-links', source, source, True)['passed'])
        final = Presentation(source)
        run = final.slides[0].shapes[2].text_frame.paragraphs[0].runs[0]
        run.hyperlink.address = 'https://www.example.com'
        linked = io.BytesIO()
        final.save(linked)
        self.assertFalse(verify('pptx-sales-review-chart-links', source, linked, True)['checks']['entireDeckRestored'])
        workbook = final.slides[1].shapes[1].chart.part.chart_workbook.xlsx_part
        book = load_workbook(io.BytesIO(workbook.blob))
        book.active['C2'] = 999
        payload = io.BytesIO()
        book.save(payload)
        broken = rewrite(source.getvalue(), (str(workbook.partname).lstrip('/'), payload.getvalue()))
        self.assertFalse(verify('pptx-sales-review-chart-links', source, io.BytesIO(broken), True)['checks']['editableWorkbook'])


class ClientReviewChecks(unittest.TestCase):
    def setUp(self):
        self.source = io.BytesIO()
        client_review(self.source)

    def test_edited_deck_requires_native_columns_notes_and_bounds(self):
        original = Presentation(self.source)
        final = Presentation(self.source)
        final.slide_width = 12192000
        final.slides[1].notes_slide.notes_text_frame.text = original.slides[1].notes_slide.notes_text_frame.text.replace('约 12%', '约 15%')
        last = final.slides[3]
        body = last.placeholders[1]
        body.left, body.top, body.width, body.height = body.left, body.top, body.width, body.height
        layout_relation = next(rel for rel in last.part.rels.values() if rel.reltype == RT.SLIDE_LAYOUT)
        last.part.drop_rel(layout_relation.rId)
        last.part.relate_to(final.slide_layouts[5].part, RT.SLIDE_LAYOUT)
        agenda = final.slides.add_slide(final.slide_layouts[3])
        agenda.shapes.title.text = '议程'
        agenda.placeholders[1].text = '季度业绩\n交付风险\n下季度计划'
        agenda.placeholders[2].text = '林悦\n周宁\n陈晨'
        slides = final.slides._sldIdLst
        slides.insert(1, slides[-1])
        for index in (0, 1, 3, 4):
            final.slides[index].notes_slide.notes_text_frame.text = '请提前确认本页内容。'
        result, _ = verify_client_review(original, final, False)
        self.assertTrue(all(result.values()), result)
        agenda.placeholders[1].text, agenda.placeholders[2].text = agenda.placeholders[2].text, agenda.placeholders[1].text
        final.slides[2].notes_slide.notes_text_frame.text = '续约收入同比增长约 15%。'
        body.left = final.slide_width - 1
        result, _ = verify_client_review(original, final, False)
        self.assertFalse(result['agendaPlaceholders'])
        self.assertFalse(result['resultsNotes'])
        self.assertFalse(result['allShapesWithinSlide'])

    def test_undo_detects_remaining_edits(self):
        original = Presentation(self.source)
        restored = Presentation(self.source)
        result, _ = verify_client_review(original, restored, True)
        self.assertTrue(all(result.values()), result)
        restored.slide_width = 12192000
        restored.slides[1].notes_slide.notes_text_frame.clear()
        restored.slides[3].shapes.title.text = '错误标题'
        result, _ = verify_client_review(original, restored, True)
        self.assertFalse(result['sizeRestored'])
        self.assertFalse(result['notesRestored'])
        self.assertFalse(result['slideCountAndOrder'])
        self.assertFalse(result['textRestored'])


class KickoffProcessChecks(unittest.TestCase):
    def test_undo_detects_a_missing_step_even_when_default_guides_are_equivalent(self):
        source = io.BytesIO()
        kickoff_process(source)

        def restore_with_default_guides(root):
            arrow = root.find('p:cSld/p:spTree/p:sp[5]/p:spPr/a:prstGeom/a:avLst', NS)
            for name in ('adj1', 'adj2'):
                ET.SubElement(arrow, A + 'gd', name=name, fmla='val 50000')

        def remove_step(root):
            tree = root.find('p:cSld/p:spTree', NS)
            tree.remove(tree.findall(P + 'sp')[2])

        case = 'pptx-kickoff-process-diagram'
        page = 'ppt/slides/slide2.xml'
        restored = rewrite(source.getvalue(), (page, restore_with_default_guides))
        self.assertTrue(verify(case, source, io.BytesIO(restored), True)['passed'])
        damaged = rewrite(restored, (page, remove_step))
        self.assertFalse(verify(case, source, io.BytesIO(damaged), True)['checks']['originalSlidesRestored'])


class ProjectScheduleChecks(unittest.TestCase):
    def test_restore_rejects_lost_merge_or_cell_format(self):
        source = io.BytesIO()
        project_schedule(source)
        case, page = 'pptx-project-schedule-merged-table', 'ppt/slides/slide2.xml'

        def defaults(root):
            props = root.find('.//a:tblPr', NS)
            props.set('bandCol', 'false')
            props.remove(props.find(A + 'tableStyleId'))
            for body in root.findall('.//a:tc/a:txBody', NS):
                body.remove(body.find(A + 'lstStyle'))

        equivalent = rewrite(source.getvalue(), (page, defaults))
        self.assertTrue(verify(case, source, io.BytesIO(equivalent), True)['passed'])
        for path, key in (('.//a:tc[@vMerge]', 'vMerge'), ('.//a:tc/a:txBody/a:p/a:r/a:rPr', 'b')):
            with self.subTest(key=key):
                damaged = rewrite(equivalent, (page, lambda root: root.find(path, NS).attrib.pop(key)))
                self.assertFalse(verify(case, source, io.BytesIO(damaged), True)['checks']['entireDeckRestored'])


class WeeklyStatusTableChecks(unittest.TestCase):
    def test_default_table_serialization_preserves_checks_for_run_formatting(self):
        source = io.BytesIO()
        weekly_status_table(source)
        page = 'ppt/slides/slide3.xml'

        def serialize_defaults(root):
            prop = root.find('.//a:tblPr', NS)
            prop.set('bandCol', '0')
            prop.remove(prop.find(A + 'tableStyleId'))
            tx = root.find('.//a:tc/a:txBody', NS)
            tx.remove(tx.find(A + 'lstStyle'))

        case = 'pptx-weekly-status-table'
        equivalent = rewrite(source.getvalue(), (page, serialize_defaults))
        self.assertTrue(verify(case, source, io.BytesIO(equivalent), True)['passed'])

        def damage_font(root):
            root.find('.//a:tc/a:txBody/a:p/a:r/a:rPr', NS).set('sz', '2000')

        damaged = rewrite(equivalent, (page, damage_font))
        self.assertFalse(verify(case, source, io.BytesIO(damaged), True)['checks']['authoredSlidesRestored'])


class LaunchTextPolishChecks(unittest.TestCase):
    def test_empty_paragraph_end_properties_do_not_hide_authored_style(self):
        source = io.BytesIO()
        launch_text_polish(source)
        page = 'ppt/slides/slide2.xml'

        def end_properties(root, attributes):
            shape = root.findall('.//p:sp', NS)[1]
            paragraph = shape.find('p:txBody/a:p', NS)
            ET.SubElement(paragraph, A + 'endParaRPr', attributes)

        case = 'pptx-launch-text-polish'
        equivalent = rewrite(source.getvalue(), (page, lambda root: end_properties(root, {})))
        self.assertTrue(verify(case, source, io.BytesIO(equivalent), True)['passed'])
        damaged = rewrite(source.getvalue(), (page, lambda root: end_properties(root, {'sz': '2000'})))
        self.assertFalse(verify(case, source, io.BytesIO(damaged), True)['checks']['allSlidesRestored'])


class QbrRebrandChecks(unittest.TestCase):
    def test_restore_detects_local_title_override_and_missing_theme_font(self):
        with TemporaryDirectory() as directory:
            source = Path(directory) / 'source.pptx'
            actual = source.with_name('actual.pptx')
            qbr_rebrand(source)
            case = 'pptx-qbr-rebrand-master'
            self.assertTrue(verify(case, source, source, True)['passed'])

            deck = Presentation(source)
            deck.slides[3].shapes.title.text_frame.paragraphs[0].runs[0].font.bold = True
            deck.save(actual)
            self.assertFalse(verify(case, source, actual, True)['checks']['entireDeckRestored'])

            actual.write_bytes(rewrite(source.read_bytes(), (THEME, lambda root:
                root.find('.//a:majorFont/a:latin', NS).set('typeface', 'Arial'))))
            self.assertFalse(verify(case, source, actual, True)['checks']['entireDeckRestored'])


class TeambuildingChecks(unittest.TestCase):
    def test_serialized_default_corner_is_equivalent_but_changed_corner_and_connection_are_detected(self):
        with TemporaryDirectory() as directory:
            source = Path(directory) / 'source.pptx'
            actual = source.with_name('actual.pptx')
            teambuilding(source)
            case = 'pptx-teambuilding-visual-polish'
            slide = 'ppt/slides/slide2.xml'

            def corners(root, value):
                adjust = root.find('.//a:prstGeom[@prst="roundRect"]/a:avLst', NS)
                ET.SubElement(adjust, A + 'gd', name='adj', fmla=f'val {value}')

            actual.write_bytes(rewrite(source.read_bytes(), (slide, lambda root: corners(root, 16667))))
            self.assertTrue(verify(case, source, actual, True)['passed'])
            actual.write_bytes(rewrite(source.read_bytes(), (slide, lambda root: corners(root, 25000))))
            self.assertFalse(verify(case, source, actual, True)['checks']['entireDeckRestored'])

            def detach(root):
                endpoints = root.find('.//p:cNvCxnSpPr', NS)
                endpoints.remove(endpoints.find('a:endCxn', NS))

            actual.write_bytes(rewrite(source.read_bytes(), (slide, detach)))
            self.assertFalse(verify(case, source, actual, True)['checks']['entireDeckRestored'])

    def test_restore_rejects_leftover_picture_shadow(self):
        with TemporaryDirectory() as directory:
            source = Path(directory) / 'source.pptx'
            actual = source.with_name('actual.pptx')
            teambuilding(source)

            def leave_shadow(root):
                props = root.find('.//p:pic/p:spPr', NS)
                effects = ET.SubElement(props, A + 'effectLst')
                shadow = ET.SubElement(effects, A + 'outerShdw', dist='50800', blurRad='50800')
                ET.SubElement(shadow, A + 'srgbClr', val='000000')

            actual.write_bytes(rewrite(source.read_bytes(), ('ppt/slides/slide3.xml', leave_shadow)))
            result = verify('pptx-teambuilding-visual-polish', source, actual, True)
            self.assertFalse(result['passed'])
            self.assertFalse(result['checks']['entireDeckRestored'])


class OfficeRoundPptSemantics(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = fixture()

    def diffs(self, actual, before=None):
        return pptx_restoration_differences(io.BytesIO(self.source if before is None else before), io.BytesIO(actual))

    def assert_difference(self, actual, path, before=None):
        paths = [d['path'] for d in self.diffs(actual, before)]
        self.assertTrue(any(path in actual_path for actual_path in paths), (path, paths))

    def test_confirmed_save_serialization(self):
        self.assertEqual(self.diffs(rewrite(self.source, (SLIDE, slide_defaults))), [])
        with_run = rewrite(self.source, (SLIDE, lambda root: add_empty_first_run(root, True)))
        without_run = rewrite(self.source, (SLIDE, lambda root: add_empty_first_run(root, False)))
        self.assertEqual(self.diffs(without_run, before=with_run), [])
        self.assert_difference(without_run, '/p[2]', before=self.source)

    def test_real_font_whitespace_and_indentation_changes(self):
        for xpath, attr, value, marker in (
            ('.//a:rPr/a:latin', 'typeface', 'Courier New', '/latin[1]/@typeface'),
            ('.//a:p/a:pPr', 'marL', '304798', '/pPr[1]/@marL'),
            ('.//a:p/a:pPr', 'indent', '-228600', '/pPr[1]/@indent'),
        ):
            with self.subTest(marker=marker):
                edited = rewrite(self.source, (SLIDE, lambda root: root.find(xpath, NS).set(attr, value)))
                self.assert_difference(edited, marker)

        def remove_space(root):
            root.findall('.//a:r/a:t', NS)[1].text = ''

        self.assert_difference(rewrite(self.source, (SLIDE, remove_space)), '/t[1]/#text')

    def test_default_notes_only_when_template_is_unchanged(self):
        candidate = default_notes(self.source)
        self.assertEqual(self.diffs(candidate), [])

        def add_note(root, value):
            placeholder = root.find('.//p:txBody/a:p', NS)
            ET.SubElement(ET.SubElement(placeholder, A + 'r'), A + 't').text = value

        for text in ('Confirm the revised deadline.', '　'):
            with self.subTest(text=text):
                changed = rewrite(candidate, (NOTES, lambda root: add_note(root, text)))
                self.assert_difference(changed, NOTES)
        changed = rewrite(candidate, (MASTER, lambda root: root.find('.//a:off', NS).set('x', '304800')))
        self.assert_difference(changed, MASTER)

    def test_authored_note_loss(self):
        with_notes = fixture('Ask the finance team to confirm renewals.')

        def remove_note(root):
            root.find('.//a:r/a:t', NS).text = ''

        changed = rewrite(with_notes, (NOTES, remove_note))
        self.assert_difference(changed, '/t[1]/#text', before=with_notes)

    def test_notes_canvas_is_checked_even_with_default_notes(self):
        candidate = default_notes(self.source)
        changed = rewrite(candidate, (PRESENTATION, lambda root: root.find('p:notesSz', NS).set('cx', '12192000')))
        self.assert_difference(changed, '/notesSz[1]/@cx')

    def test_theme_effect_and_gradient_definitions_are_not_ignored(self):
        for xpath, element in (
            ('.//a:effectStyle[a:scene3d]', 'scene3d'),
            ('.//a:effectStyle[a:sp3d]', 'sp3d'),
            ('.//a:bgFillStyleLst/a:gradFill/a:path[a:fillToRect]', 'fillToRect'),
        ):
            with self.subTest(element=element):
                def remove_element(root):
                    owner = root.find(xpath, NS)
                    owner.remove(owner.find(A + element))

                self.assert_difference(rewrite(self.source, (THEME, remove_element)), '/' + element + '[1]')

    def test_image_and_native_chart_are_checked(self):
        self.assert_difference(rewrite(self.source, ('ppt/media/image1.png', picture('blue'))), 'image1.png/sha256')

        def remove_chart(root):
            tree = root.find('p:cSld/p:spTree', NS)
            tree.remove(tree.find('p:graphicFrame', NS))

        self.assert_difference(rewrite(self.source, (SLIDE, remove_chart)), '/graphicFrame[1]')
        chart_ns = '{http://schemas.openxmlformats.org/drawingml/2006/chart}'

        def change_chart_values(root):
            root.find('.//' + chart_ns + 'numCache/' + chart_ns + 'pt/' + chart_ns + 'v').text = '70'

        self.assert_difference(rewrite(self.source, (CHART, change_chart_values)), 'numCache[1]/pt[1]/v[1]/#text')

    def test_exported_defaults_keep_nondefault_gradient_and_leader_lines_visible(self):
        def set_rectangle(root, offsets):
            for owner in root.findall('.//a:bgFillStyleLst/a:gradFill/a:path', NS):
                rectangle = owner.find(A + 'fillToRect')
                rectangle.attrib.clear()
                rectangle.attrib.update(offsets)

        plain = rewrite(self.source, (THEME, lambda root: set_rectangle(root, {})))
        def remove_rectangles(root):
            for owner in root.findall('.//a:bgFillStyleLst/a:gradFill/a:path', NS):
                owner.remove(owner.find(A + 'fillToRect'))

        self.assertEqual(self.diffs(rewrite(plain, (THEME, remove_rectangles)), before=plain), [])
        self.assert_difference(rewrite(plain, (THEME, lambda root: set_rectangle(root, {'l':'20000'}))),
                               'fillToRect', before=plain)
        chart_ns = '{http://schemas.openxmlformats.org/drawingml/2006/chart}'

        def leader_lines(root, value):
            labels = ET.SubElement(root.find('.//' + chart_ns + 'barChart'), chart_ns + 'dLbls')
            if value is not None:
                ET.SubElement(labels, chart_ns + 'showLeaderLines', val=value)

        plain = rewrite(self.source, (CHART, lambda root: leader_lines(root, None)))
        self.assertEqual(self.diffs(rewrite(self.source, (CHART, lambda root: leader_lines(root, '0'))), before=plain), [])
        self.assert_difference(rewrite(self.source, (CHART, lambda root: leader_lines(root, '1'))), 'showLeaderLines', before=plain)

    def test_embedded_workbook_repack_preserves_data_and_detects_changed_cell(self):
        with ZipFile(io.BytesIO(self.source)) as package:
            member = next(name for name in package.namelist() if name.endswith('.xlsx'))
            workbook = package.read(member)
        rebuilt = rewrite(workbook, ('xl/worksheets/sheet1.xml', lambda root: None))
        # A no-op XML rewrite can change namespace prefixes. Repack the original entries without altering them.
        packed = io.BytesIO()
        with ZipFile(io.BytesIO(workbook)) as original, ZipFile(packed, 'w') as repacked:
            for name in reversed(original.namelist()):
                repacked.writestr(name, original.read(name))
        self.assertEqual(self.diffs(rewrite(self.source, (member, packed.getvalue()))), [])
        ns = '{http://schemas.openxmlformats.org/spreadsheetml/2006/main}'

        def change_value(root):
            root.find('.//' + ns + 'c[@r="B2"]/' + ns + 'v').text = '987'

        altered = rewrite(rebuilt, ('xl/worksheets/sheet1.xml', change_value))
        self.assert_difference(rewrite(self.source, (member, altered)), member + '/sha256',
                               before=rewrite(self.source, (member, rebuilt)))

    def test_chart_axis_renumbering_preserves_reference_graph(self):
        def renumber(root):
            for node in root.iter():
                if node.tag in (C + 'axId', C + 'crossAx'):
                    node.set('val', str(int(node.get('val')) + 1))

        shifted = rewrite(self.source, (CHART, renumber))
        self.assertEqual(self.diffs(shifted), [])

        def change_reference(root):
            plot = root.find(f'{C}chart/{C}plotArea')
            axis = plot.find(C + 'catAx')
            axis.find(C + 'crossAx').set('val', axis.find(C + 'axId').get('val'))

        self.assert_difference(rewrite(shifted, (CHART, change_reference)), '/crossAx[1]/@val')

    def test_embedded_table_renumbering_preserves_definition_and_reference(self):
        from openpyxl import Workbook
        from openpyxl.worksheet.table import Table

        workbook = Workbook()
        workbook.active.append(['Region', 'Sales'])
        workbook.active.append(['North', 120])
        workbook.active.add_table(Table(displayName='SalesData', ref='A1:B2'))
        original = io.BytesIO()
        workbook.save(original)
        with ZipFile(io.BytesIO(self.source)) as package:
            member = next(name for name in package.namelist() if name.endswith('.xlsx'))
        before = rewrite(self.source, (member, original.getvalue()))

        def renumber(rewrite_target=True, region=b'A1:B2', content_type=None):
            output = io.BytesIO()
            with ZipFile(original) as source, ZipFile(output, 'w') as saved:
                for name in source.namelist():
                    data = source.read(name)
                    if name == 'xl/tables/table1.xml':
                        data = data.replace(b'id="1"', b'id="2"', 1).replace(b'A1:B2', region)
                        name = 'xl/tables/table2.xml'
                    elif name == '[Content_Types].xml':
                        types = ET.fromstring(data)
                        table_type = next(entry for entry in types if entry.get('PartName') == '/xl/tables/table1.xml')
                        types.remove(table_type)
                        table_type.set('PartName', '/xl/tables/table2.xml')
                        if content_type is not None:
                            table_type.set('ContentType', content_type)
                        types.insert(0, table_type)
                        data = ET.tostring(types)
                    elif rewrite_target and name == 'xl/worksheets/_rels/sheet1.xml.rels':
                        data = data.replace(b'table1.xml', b'table2.xml')
                        if name.endswith('.rels'):
                            data = data.replace(b'/xl/tables/table2.xml', b'../tables/table2.xml')
                    elif name.endswith('sheet1.xml.rels'):
                        data = data.replace(b'/xl/tables/table1.xml', b'../tables/table1.xml')
                    saved.writestr(name, data)
            return rewrite(self.source, (member, output.getvalue()))

        self.assertEqual(self.diffs(renumber(), before=before), [])
        self.assert_difference(renumber(region=b'A1:B3'), member + '/sha256', before=before)
        self.assert_difference(renumber(rewrite_target=False), member + '/sha256', before=before)
        self.assert_difference(renumber(content_type='application/xml'), member + '/sha256', before=before)

    def test_group_transform_and_unknown_extension_are_not_ignored(self):
        base = rewrite(self.source, (SLIDE, slide_defaults))

        def change_root_transform(root):
            root.find('p:cSld/p:spTree/p:grpSpPr/a:xfrm/a:off', NS).set('x', '12700')

        self.assert_difference(rewrite(base, (SLIDE, change_root_transform)), '/grpSpPr[1]/xfrm[1]')

        def add_extension(root):
            ext = root.find('p:cSld/p:extLst/p:ext', NS)
            ET.SubElement(ext, P14 + 'unknownPayload', val='1')

        self.assert_difference(rewrite(base, (SLIDE, add_extension)), '/extLst[1]')


if __name__ == '__main__':
    unittest.main()
