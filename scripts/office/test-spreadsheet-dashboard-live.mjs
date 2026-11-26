import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { live, python } from './word-handoff-live.mjs';

const output = process.argv[2];
assert.ok(output, 'Usage: node scripts/office/test-spreadsheet-dashboard-live.mjs EVIDENCE_DIR');
await fs.mkdir(output, { recursive:true });
const acceptance = fileURLToPath(new URL('../acceptance/', import.meta.url));
const lab = await live(output, 'xlsx');
const source = path.join(lab.evidence, 'source.xlsx');
function check(file, label, original = false) {
    const result = JSON.parse(python(`
import json, sys
sys.path.insert(0, sys.argv[1])
from office_round_checks import verify
print(json.dumps(verify('xlsx-ops-dashboard-tidy', sys.argv[2], sys.argv[3], sys.argv[4] == 'true'), ensure_ascii=False))
`, acceptance, source, file, String(original)));
    return lab.save(label + '-checks.json', result).then(() => assert.ok(result.passed,
        label + ': ' + JSON.stringify(Object.entries(result.checks).filter(([, passed]) => !passed))));
}

function rulesIn(file) {
    return JSON.parse(python(
        'import json, sys; sys.path.insert(0, sys.argv[1]); from office_round_checks import dashboard_objects; print(json.dumps(dashboard_objects(sys.argv[2])["rules"]))',
        acceptance, file));
}

try {
    python('import sys; from pathlib import Path; sys.path.insert(0, sys.argv[1]); from office_round_fixtures import ops_dashboard; ops_dashboard(Path(sys.argv[2]))',
        acceptance, source);
    await lab.upload(source);
    let editor = await lab.open();
    const detail = await editor.read('明细', 'A1:D6');
    const board = await editor.read('看板', 'A1:C6');
    const parameters = detail.sheets.find(sheet => sheet.name === '参数');
    const [rate, obsolete] = ['cellIs', 'containsText'].map(type =>
        detail.structure.conditionalFormats.find(rule => rule.rule.type === type));
    assert.deepEqual((await editor.read('明细', 'A1')).structure.conditionalFormats, detail.structure.conditionalFormats);
    const chart = board.structure.charts[0];
    const valueAxis = chart.axes.find(axis => axis.type === 'value');
    const rateOp = { op:'set_conditional_format', sheetId:detail.sheet.id, ruleId:rate.id, expected:rate.expected,
        range:'C3:C6', rule:{ ...rate.rule, formula1:'=0.85' }, format:{ fill:'#FFC000' } };
    const conflict = await editor.command({ action:'exec', ops:[{ ...rateOp, expected:'stale' }] });
    assert.equal(conflict.results[0].code, 'CONFLICT');

    async function apply(ops) {
        const result = await editor.command({ action:'exec', ops });
        assert.equal(result.applied, ops.length, JSON.stringify(result.results));
    }
    await apply([{ op:'set_conditional_format', sheetId:detail.sheet.id, ruleId:rate.id, expected:rate.expected, range:'C3:C5' }]);
    const narrowed = await editor.read('明细', 'A1');
    const resized = narrowed.structure.conditionalFormats.find(rule => rule.id === rate.id);
    assert.deepEqual(resized.ranges, ['C3:C5']);
    const originalRules = rulesIn(source);
    assert.deepEqual(rulesIn(await lab.snapshot('narrowed-before-delete', editor)),
        [{ ...originalRules[0], ranges:['C3:C5'] }, originalRules[1]], 'Changing one range must preserve both rules’ criteria and formatting');
    await apply([
        { op:'set_sheet_properties', sheetId:parameters.id, expected:parameters.propertiesExpected, hidden:'veryHidden' },
        { op:'set_chart', sheetId:board.sheet.id, chartId:chart.id, chartExpected:chart.chartExpected,
            seriesStyles:chart.series.map(series => ({ seriesIndex:series.seriesIndex,
                fill:series.name === '实际' ? '#1F4E79' : '#BFBFBF' })),
            axisStyles:[{ axisIndex:valueAxis.axisIndex, numberFormat:'0', min:0 }] },
        { ...rateOp, expected:resized.expected }
    ]);
    const updated = await editor.read('明细', 'B3:C6');
    assert.deepEqual(updated.structure.conditionalFormats.find(rule => rule.id === obsolete.id), obsolete);
    const rateNow = updated.structure.conditionalFormats.find(rule => rule.id === rate.id);
    assert.equal(rateNow.rule.formula1, '=0.85');
    assert.equal(rateNow.format.fill, '#FFC000');
    assert.notEqual(rateNow.expected, rate.expected);
    await apply([{ op:'delete_conditional_format', sheetId:detail.sheet.id, ruleId:obsolete.id, expected:obsolete.expected }]);

    async function assertVeryHidden() {
        const state = await editor.read('看板', 'A1');
        const param = state.sheets.find(sheet => sheet.name === '参数');
        assert.equal(param.hidden, 'veryHidden');
        const listed = await editor.editor.evaluate(index => {
            const api = window.Asc.editor;
            const unhide = api.asc_getHiddenWorksheets().some(sheet => sheet.index === index);
            api.asc_showWorksheet(index);
            return [unhide, api.fk.Qf(index).tga];
        }, param.index);
        assert.deepEqual(listed, [false, 2], 'Sheet tab unhide must exclude the very-hidden sheet');
    }
    await assertVeryHidden();
    await check(await lab.snapshot('saved', editor), 'saved');
    await editor.page.close();
    await lab.waitClosed();
    editor = await lab.open();
    await assertVeryHidden();
    await check(await lab.snapshot('reopened', editor), 'reopened');
    await editor.page.screenshot({ path:path.join(lab.evidence, 'detail.png') });
    console.log('PASS: Dashboard save, reopen');
} finally {
    await lab.close();
}
