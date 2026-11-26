/* global state, API_BASE, escapeHtml, showMessage, resolveProduct, openProduct, renderMessages, executeWithGeneration, base64_encode */
var OfficeCollaboration = (function () {
    'use strict';
    var drafts = [];
    var decisions = [];
    var decisionSession = null;
    var decisionVersion = 0;
    var decisionSaving = new Set();
    var locateKey = 'docsys.office.change';
    var composer = document.getElementById('officeSelectionChips');

    function snapshot() { return JSON.parse(JSON.stringify(drafts)); }
    function chips(items, editable) {
        return (items || []).map(function (item, index) {
            return '<div class="office-selection-chip"><div class="office-selection-head"><b>选中内容</b> '
                + escapeHtml(item.document.name) + ' · ' + escapeHtml(item.label)
                + (editable ? '<button type="button" data-office-remove="' + index + '" aria-label="移除该选区">×</button>' : '')
                + '</div><span>' + escapeHtml(item.preview) + '</span></div>';
        }).join('');
    }

    function refreshDraft() {
        composer.hidden = drafts.length === 0;
        composer.innerHTML = chips(drafts, true);
    }

    function add(item) {
        if (state.isGenerating) {
            showMessage('本次任务范围已固定；请待当前任务结束后再加入新选区。', 'info');
            return false;
        }
        if (drafts.length >= 8) { showMessage('每次任务最多加入 8 个 Office 选区。', 'info'); return false; }
        var selection = JSON.parse(JSON.stringify(item));
        if (!drafts.some(function(other) { return JSON.stringify(other) === JSON.stringify(selection); })) drafts.push(selection);
        refreshDraft();
        return true;
    }

    function consume(items) {
        drafts = drafts.filter(function (item) {
            return !items.some(function (sent) { return JSON.stringify(sent) === JSON.stringify(item); });
        });
        refreshDraft();
    }

    var ops = {
        replace_text: '替换文字', set_paragraph_text: '修改段落', set_text_format: '调整文字格式',
        set_table_cell_text: '修改表格单元格', set_paragraph_format: '调整段落格式',
        set_shape_text: '修改幻灯片文字', set_shape_text_format: '调整幻灯片文字格式',
        set_cell_value: '修改单元格内容', set_cell_formula: '修改公式', set_cell_format: '调整单元格格式',
        set_range_values: '修改区域内容', set_range_format: '调整区域格式', clear_range: '清空区域',
        delete_rows: '删除整行', delete_slide: '删除幻灯片', insert_slide: '插入幻灯片',
        insert_rows: '插入行', insert_columns: '插入列', delete_columns: '删除列', add_sheet: '新建工作表', rename_sheet: '重命名工作表',
        freeze_panes: '冻结窗格', set_autofilter: '添加筛选', remove_autofilter: '取消筛选', sort_range: '排序', merge_cells: '合并单元格',
        unmerge_cells: '取消合并', add_conditional_format: '添加条件格式', insert_chart: '插入图表'
    };

    function changesHtml(msg, index) {
        if (msg.role !== 'assistant' || !msg.officeChanges?.length || state.officeUndo?.[msg.runId]?.status === 'undone') return '';
        var html = '<section class="office-result" aria-label="文档改动"><h4>文档改动</h4>';
        msg.officeChanges.forEach(function (entry, groupIndex) {
            var doc = entry.document, group = new Map();
            html += '<div class="office-result-file">' + escapeHtml(doc.name) + '</div>';
            entry.changes.forEach(function (change, changeIndex) {
                var name = change.group || '其他改动';
                if (!group.has(name)) group.set(name, []);
                group.get(name).push({change: change, index: changeIndex});
            });
            group.forEach(function (items, name) {
                html += '<details class="office-result-group"' + (entry.changes.length <= 5 ? ' open' : '') + '><summary>'
                    + escapeHtml(name) + ' · ' + items.length + ' 处</summary>';
                items.forEach(function (item) {
                    var change = item.change, locator = [index, groupIndex, item.index].join(':');
                    var save = change.save === 'repository' ? '保存已核验 · 仓库已更新'
                        : change.save === 'snapshot' ? '保存已核验 · 协作快照' : '保存未核验';
                    html += '<div class="office-change"><div class="office-change-head"><b>' + escapeHtml(change.label || name)
                        + '</b><span>' + save + '</span>' + (change.anchor ? '<button type="button" class="office-change-locate" data-office-locate="'
                            + locator + '">定位改动</button>' : '') + '</div><div class="office-comparison">'
                        + '<div class="office-before"><small>修改前</small>' + escapeHtml(change.before === '' ? '（空白）' : change.before || '—') + '</div>'
                        + '<div class="office-after"><small>修改后</small>' + escapeHtml(change.after === '' ? '（空白）' : change.after || '—') + '</div>'
                        + '</div></div>';
                });
                html += '</details>';
            });
            if (!entry.changes.length && !entry.unfinished.length) html += '<p>没有可显示的内容变化。</p>';
            if (entry.diffUnavailable) html += '<p>编辑器未返回可核对的前后对比。</p>';
            if (entry.truncated) html += '<p>改动或未完成项目过多，此处仅列出部分记录。</p>';
            if (entry.unfinished.length) {
                html += '<div class="office-unfinished"><b>未完成或待核对</b><ul>';
                entry.unfinished.forEach(function (item) {
                    var label = item.code === 'AWAITING_BUSINESS_DECISION' ? '等待业务裁定'
                        : (item.code || '').startsWith('SCOPE_') || item.code === 'OFFICE_SELECTION_SCOPE' ? '超出选区或原选区已变化'
                            : {failed: '未执行成功', skipped: '未执行', unknown: '结果未知，请先核对文档'}[item.status] || '待核对';
                    html += '<li>' + escapeHtml((ops[item.op] || '文档编辑') + (item.location ? ' · ' + item.location : '') + '：' + label) + '</li>';
                });
                html += '</ul></div>';
            }
        });
        return html + '</section>';
    }

    async function locate(change, doc) {
        var panel = window.parent !== window && window.parent.OfficeAgentPanel;
        try {
            if (panel && panel.matches(doc)) { await panel.locate(doc, change.anchor); return; }
        } catch (error) { showMessage(error.message, 'error'); return; }
        var popup = window.open('about:blank');
        if (!popup) { showMessage('浏览器拦截了文档窗口。请允许弹出窗口后重试。', 'info'); return; }
        try {
            var found = await resolveProduct(doc);
            popup.sessionStorage.setItem(locateKey, JSON.stringify({document: doc, anchor: change.anchor}));
            popup.opener = null;
            popup.location.href = '/DocSystem/web/office.html?' + new URLSearchParams({reposId: found.vid,
                docId: found.docId || '', path: base64_encode(found.path || ''), name: base64_encode(found.name)});
        } catch (error) { popup.close(); showMessage(error.message, 'error'); }
    }

    function observeDecision(session, card) {
        if (!card || !card.decisionId || session !== state.sessionId) return;
        if (decisionSession !== session) { decisions = []; decisionSession = session; }
        var previous = decisions.findIndex(function(item) { return item.decisionId === card.decisionId; });
        if (previous < 0) decisions.push(card);
        else if (decisions[previous].status !== 'answered' || card.status === 'answered') decisions[previous] = card;
    }

    async function loadDecisions(session) {
        if (!session) return;
        var version = ++decisionVersion;
        if (decisionSession !== session) { decisionSession = session; decisions = []; }
        try {
            var response = await fetch(API_BASE + '/decisions?sessionId=' + encodeURIComponent(session), {credentials: 'same-origin'});
            if (!response.ok || session !== state.sessionId || version !== decisionVersion) return;
            var result = await response.json();
            if (session !== state.sessionId || version !== decisionVersion) return;
            (result.decisions || []).forEach(function (card) { observeDecision(session, card); });
            renderMessages();
        } catch (error) { if (session === state.sessionId) console.warn('Business decisions unavailable'); }
    }

    function decisionState() { return decisionSession === state.sessionId ? decisions : []; }

    function decisionHtml(msg) {
        if (msg.role !== 'assistant') return '';
        var cards = decisionState().filter(function(card) { return card.runId === msg.runId; });
        var html = cards.map(function (card) {
            var id = escapeHtml(card.decisionId), answered = card.status === 'answered';
            var source = (card.evidence || []).filter(function(item) { return item.type === 'read'; });
            var searches = (card.evidence || []).filter(function(item) { return item.type === 'search'; });
            return '<section class="business-decision" data-business-decision="' + id + '"><h4>'
                + (answered ? '业务问题 · 已答复' : '需要你的业务裁定') + '</h4><strong>' + escapeHtml(card.question) + '</strong>'
                + '<p>' + escapeHtml(card.impact) + '</p>'
                + (source.length ? '<div class="decision-sources"><b>' + (card.reason === 'conflict' ? '冲突来源' : '已查依据') + '</b>'
                    + source.map(function (item, index) {
                        return '<blockquote><button type="button" data-decision-source="' + id + ':' + index + '">'
                            + escapeHtml(item.source.name) + '</button><div>' + escapeHtml(item.quote) + '</div></blockquote>';
                    }).join('') + '</div>' : '')
                + (card.missing?.length ? '<p>尚缺：' + escapeHtml(card.missing.join('；')) + '</p>' : '')
                + (searches.length ? '<details class="decision-search"><summary>已查找仓库资料</summary>' + searches.map(function (item) {
                    var args = item.arguments || {};
                    var label = args.query || args.pattern || args.name || args.path || '项目资料';
                    return '<div>' + escapeHtml(label) + '</div>';
                }).join('') + '</details>' : '')
                + (answered ? '<p>你的决定：' + escapeHtml(card.answer) + '</p>' : '<form data-decision-answer="' + id + '">'
                    + (card.options || []).map(function(option) {
                        return '<button type="button" class="business-decision-option" data-decision-option>'
                            + escapeHtml(option) + '</button>';
                    }).join('') + '<label>你的决定<textarea rows="2" maxlength="2000" required></textarea></label>'
                    + '<button type="submit" class="business-decision-submit">提交答复</button></form>') + '</section>';
        }).join('');
        if (msg.runId === state.runId && !msg.isGenerating && (msg.runStatus === 'awaiting_decision'
                || (msg.pendingDecisionIds?.length && msg.runStatus === 'partial'))) {
            var ids = msg.pendingDecisionIds || [];
            var ready = ids.length && ids.every(function (id) {
                return decisionState().some(function (card) { return card.decisionId === id && card.status === 'answered'; });
            });
            html += '<div class="business-decision-progress">' + (ready ? '<button type="button" data-decision-continue="1">按答复继续任务</button>'
                : '依赖裁定的部分仍未完成，已完成的改动已保留。') + '</div>';
        }
        return html;
    }

    document.addEventListener('click', function(event) {
        var button = event.target.closest('button');
        if (!button) return;
        if (button.hasAttribute('data-office-remove')) {
            drafts.splice(Number(button.dataset.officeRemove), 1); refreshDraft(); return;
        }
        if (button.hasAttribute('data-office-locate')) {
            var indexes = button.dataset.officeLocate.split(':').map(Number);
            var entry = state.messages[indexes[0]]?.officeChanges?.[indexes[1]];
            var change = entry?.changes?.[indexes[2]];
            if (change?.anchor) void locate(change, entry.document);
        }
        if (button.hasAttribute('data-decision-option')) {
            var field = button.form.querySelector('textarea'); field.value = button.textContent; field.focus();
        }
        if (button.hasAttribute('data-decision-source')) {
            var parts = button.dataset.decisionSource.split(':');
            var card = decisionState().find(function(item) { return item.decisionId === parts[0]; });
            var source = card?.evidence.filter(function(item) { return item.type === 'read'; })[Number(parts[1])]?.source;
            if (source) void openProduct(source);
        }
        if (button.hasAttribute('data-decision-continue') && !state.isGenerating)
            void executeWithGeneration('继续', document.getElementById('messageInput'), state.runId);
    });

    document.addEventListener('submit', async function(event) {
        var form = event.target.closest('form[data-decision-answer]');
        if (!form) return;
        event.preventDefault();
        var session = state.sessionId, id = form.dataset.decisionAnswer, value = form.querySelector('textarea').value.trim();
        if (!value || !session || decisionSaving.has(id)) return;
        decisionSaving.add(id);
        try {
            var response = await fetch(API_BASE + '/decisions/answer', {method: 'POST', credentials: 'same-origin',
                headers: {'Content-Type': 'application/json'}, body: JSON.stringify({sessionId: session, decisionId: id, answer: value})});
            var body = await response.json();
            if (session !== state.sessionId) return;
            if (!response.ok || !body.decision) throw new Error(body.message || '答复未保存');
            observeDecision(session, body.decision);
            showMessage('答复已保存。待当前执行结束后，可按答复继续任务。', 'info');
            renderMessages();
        } catch(error) { if (session === state.sessionId) showMessage(error.message, 'error'); }
        finally { decisionSaving.delete(id); }
    });

    window.DocSysOfficeChat = { add: add };
    if (new URLSearchParams(location.search).get('officePanel') === '1' && window.parent !== window) {
        document.documentElement.classList.add('office-agent-embedded');
        if (window.parent.OfficeAgentPanel) window.parent.OfficeAgentPanel.connect(window);
    }
    return { snapshot: snapshot, consume: consume, chips: chips, changesHtml: changesHtml,
        observeDecision: observeDecision, loadDecisions: loadDecisions, decisionState: decisionState, decisionHtml: decisionHtml };
})();
