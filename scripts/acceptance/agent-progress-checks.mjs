import assert from 'node:assert/strict';

export function checkSummary(content, records) {
  const lines = content.split(/\r?\n/);
  const rows = lines.filter(line => line.trim().startsWith('|')).map(line => line.split('|').map(cell => cell.trim()))
    .filter(cells => cells.some(cell => /^QH-\d{2}$/.test(cell)));
  const codes = rows.map(cells => cells.find(cell => /^QH-\d{2}$/.test(cell)));
  const total = records.reduce((sum, record) => sum + record.quantity, 0);
  const hasNumber = (line, number) => new RegExp('(^|[^0-9])' + number + '([^0-9]|$)').test(line);
  return {
    allRows: rows.length === records.length && records.every(record => rows.some(cells =>
      cells.includes(record.code) && cells.includes(record.owner) && cells.includes(String(record.quantity)))),
    order: JSON.stringify(codes) === JSON.stringify(records.map(record => record.code)),
    batchCount: lines.some(line => /总批次/.test(line) && hasNumber(line, records.length)),
    total: lines.some(line => /总.*数量/.test(line) && hasNumber(line, total)),
  };
}

if (process.argv.includes('--self-test')) {
  const records = [{ code: 'QH-01', owner: '林夏', quantity: 11 }, { code: 'QH-02', owner: '李乔', quantity: 28 }];
  const row1 = '| 1 | QH-01 | 林夏 | 11 |', row2 = '| 2 | QH-02 | 李乔 | 28 |';
  const header = '终点：QH-02\n起点：QH-01\n';
  const summary = header + row1 + '\n' + row2 + '\n总批次数：2\n总验收数量：39';
  assert.ok(Object.values(checkSummary(summary, records)).every(Boolean));
  assert.equal(checkSummary(summary.replace(row1 + '\n' + row2, row2 + '\n' + row1), records).order, false);
  assert.equal(checkSummary(summary.replace(row2, ''), records).allRows, false);
  assert.equal(checkSummary(summary.replace('李乔 | 28', '李乔 | 29'), records).allRows, false);
  assert.equal(checkSummary(summary.replace('总验收数量：39', '总验收数量：40'), records).total, false);
  assert.equal(checkSummary(summary.replace('总批次数：2', '总批次数：3'), records).batchCount, false);
  console.log('6 summary checks passed');
}
