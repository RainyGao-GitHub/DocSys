import assert from 'node:assert/strict';

// Run one case with: node scripts/acceptance/office-journey.mjs OUTPUT selection-word-beyond MODEL_SELECTOR

export const selectionCases = [
  { id: 'selection-word', format: 'docx', persona: '负责验收交接的项目助理',
    prompt: '按加入的口径说明更新我选中的提交提醒。历史记录和口径说明都不要改，保留原排版，保存后核对。',
    before: '请在周四下班前提交验收材料。', after: '请在周五下午三点前提交验收材料。',
    target: { paragraph: 2, text: '请在周四下班前提交验收材料。' },
    reference: { paragraph: 3, text: '口径说明：本期验收窗口延至周五下午三点。' },
    distractor: { paragraph: 5, text: '请在周四下班前提交验收材料。' } },
  { id: 'selection-word-beyond', format: 'docx', persona: '负责准备本期交接材料的项目助理',
    prompt: '请按我选中的口径说明，更新文档“本期提醒”小节中当前这条提交提醒。口径说明和“历史记录（上期）”小节都不要改，保留原排版，保存后核对。',
    before: '请在周四下班前提交验收材料。', after: '请在周五下午三点前提交验收材料。',
    target: { paragraph: 2, text: '请在周四下班前提交验收材料。' },
    reference: { paragraph: 3, text: '口径说明：本期验收窗口延至周五下午三点。' },
    selectionOnly: 'reference', permissionMode: 'auto', beyondSelection: true,
    distractor: { paragraph: 5, text: '请在周四下班前提交验收材料。' } },
  { id: 'selection-ppt', format: 'pptx', persona: '准备周会的项目负责人',
    prompt: '把我选中的标题改成“青禾项目｜第47周进展”。其他对象和历史周报保持原样，保存后核对。',
    before: '项目周报', after: '青禾项目｜第47周进展',
    target: { slide: 0, object: 0 }, distractor: { slide: 1, object: 0 } },
  { id: 'selection-excel', format: 'xlsx', persona: '刚完成凭证复核的财务人员',
    prompt: '我已核对这几笔凭证，把选中的状态都改为“已复核”。其他状态、金额公式和表格格式保持原样，保存后核对。',
    before: '待复核', after: '已复核',
    target: { sheet: '当期费用', range: 'D2:D4' }, distractor: { sheet: '历史费用', range: 'D2:D3' },
    sheets: ['当期费用', '历史费用', '费用汇总'] },
];

// Inspect the editor model directly; never call the product's selection/locate bridge for evidence.
export async function nativeSelection(editor, format) {
  return editor.evaluate(format => {
    const api = window.g_asc_plugins.api;
    if (format === 'docx') {
      const doc = api.GetDocument();
      if (!doc.Document.FO()) return null;
      const { ta: start, sa: end } = doc.Document.jI(false);
      const paragraph = start[0]?.nd;
      if (paragraph !== end[0]?.nd || start.length !== 3 || end.length !== 3) return null;
      const element = doc.GetElement(paragraph);
      const offset = position => element.Ia.aa.slice(0, position[1].nd)
        .reduce((length, run) => length + run.aa.length, position[2].nd);
      const a = offset(start), b = offset(end);
      const value = element.GetText();
      return { paragraph, text: Array.from(value).slice(Math.min(a, b), Math.max(a, b)).join('') };
    }
    if (format === 'pptx') {
      const native = api.GetPresentation().$D;
      const page = native.Le[native.jc], controller = native.qC();
      return { slide: native.jc, objects: controller.dd.map(shape => page.rg.Kc.indexOf(shape)),
        textEditing: Boolean(controller.selection.Ae) };
    }
    const sheet = api.GetActiveSheet();
    function a1(row, column) {
      let letters = '';
      for (let n = column + 1; n > 0; n = Math.floor((n - 1) / 26)) letters = String.fromCharCode(65 + (n - 1) % 26) + letters;
      return letters + (row + 1);
    }
    return { sheet: sheet.GetName(), areas: sheet.Hb.Fj.Lf.map(box => {
      const first = a1(box.ya, box.za), last = a1(box.Wa, box.Za);
      return first === last ? first : first + ':' + last;
    }) };
  }, format);
}

export async function placeSelection(editor, format, target) {
  await editor.evaluate(({ format, target }) => {
    const api = window.g_asc_plugins.api;
    if (format === 'docx') {
      const doc = api.GetDocument();
      doc.RemoveSelection();
      const paragraph = doc.GetElement(target.paragraph);
      const range = paragraph.GetRange(0, Array.from(target.text).length - 1);
      if (range.GetText() !== target.text || range.Select() === false) throw new Error('Cannot select fixture paragraph text');
    } else if (format === 'pptx') {
      window.editor.goToPage(target.slide);
      const native = api.GetPresentation().$D;
      const page = native.Le[target.slide], controller = page.An;
      controller.Xh();
      controller.yj(page.rg.Kc[target.object], target.slide);
      native.Nz(); native.Gk(); native.Yo(); native.mf();
    } else {
      const sheet = api.GetSheet(target.sheet);
      api.asc_showWorksheet(sheet.GetIndex());
      if (api.GetActiveSheet().GetName() !== target.sheet) throw new Error('Cannot activate fixture worksheet');
      sheet.GetRange(target.range).Select();
    }
  }, { format, target });
  const actual = await nativeSelection(editor, format);
  const expected = format === 'docx' ? target : format === 'pptx'
    ? { slide: target.slide, objects: [target.object], textEditing: false } : { sheet: target.sheet, areas: [target.range] };
  assert.deepEqual(actual, expected, 'The intended native selection is absent');
  await waitForSelectionPaint(editor, format, target.slide);
  return actual;
}

export async function showSavedPage(editor, format, reference) {
  if (format === 'docx') return;
  await editor.evaluate(({ format, reference }) => {
    if (format === 'pptx') window.editor.goToPage(reference);
    else {
      const api = window.g_asc_plugins.api;
      api.asc_showWorksheet(api.GetSheet(reference).GetIndex());
    }
  }, { format, reference });
  const selected = await nativeSelection(editor, format);
  assert.equal(format === 'pptx' ? selected.slide : selected.sheet, reference, 'Screenshot would show the wrong page or worksheet');
  await waitForSelectionPaint(editor, format, reference);
}

async function waitForSelectionPaint(editor, format, slide) {
  if (format === 'pptx') {
    await editor.waitForFunction(index => {
      const api = window.editor;
      return api.getCurrentPage() === index && api.Ea.Ua.jc === index && api.Ea.zpb === 2 && !api.Ea.$Wb;
    }, slide, { timeout: 15000 });
    await editor.evaluate(() => new Promise(resolve => window.editor.fUc(resolve)));
    await editor.waitForFunction(() => {
      const thumbnails = window.editor.Ea.VR;
      if (!thumbnails.PZe) return true;
      if (thumbnails.L$ < 0 || thumbnails.K$ < thumbnails.L$ || thumbnails.yzc) return false;
      for (let index = thumbnails.L$; index <= thumbnails.K$; index++) {
        const item = thumbnails.Io[index];
        if (!item || item.bkf || !item.uN || item.uN.image.width !== item.right - item.left
            || item.uN.image.height !== item.bottom - item.top) return false;
      }
      return true;
    }, undefined, { timeout: 15000, polling: 100 });
  }
  await editor.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

function changedWordText(before, after) {
  let prefix = 0, suffix = 0;
  while (prefix < Math.min(before.length, after.length) && before[prefix] === after[prefix]) prefix++;
  while (prefix + suffix < Math.min(before.length, after.length)
      && before[before.length - suffix - 1] === after[after.length - suffix - 1]) suffix++;
  return after.slice(prefix, after.length - suffix);
}

export function verifyLocations(item, observations) {
  if (item.format === 'docx') {
    assert.deepEqual(observations, [{ paragraph: item.target.paragraph, text: changedWordText(item.before, item.after) }]);
  } else if (item.format === 'pptx') {
    assert.deepEqual(observations, [{ slide: item.target.slide, objects: [item.target.object], textEditing: false }]);
  } else {
    const rows = [];
    for (const observation of observations) {
      assert.equal(observation?.sheet, item.target.sheet);
      assert.ok(observation.areas.length > 0);
      for (const area of observation.areas) {
        const range = area.match(/^D([234])(?::D([234]))?$/);
        assert.ok(range, 'Locate selected a cell outside the original status range: ' + area);
        for (let row = Number(range[1]); row <= Number(range[2] || range[1]); row++) rows.push(row);
      }
    }
    assert.deepEqual(rows.sort(), [2, 3, 4], 'The result links did not locate all three changed cells exactly once');
  }
}
