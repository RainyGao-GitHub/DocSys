/* Trusted operations for the pinned OnlyOffice 7.0.1 build 37. */
window.docsysAI = { ready: false, pending: null };
Asc.plugin.init = function () {
    window.docsysAI.ready = true;
    window.parent.parent.OfficeAgentPanel?.pluginReady(window.frameElement);
};

var selectionQueue = Promise.resolve();
window.docsysAI.selection = function (documentType) {
    return enqueueSelection(async function () {
        try { return await window.docsysAI.command({ action:'selection', documentType:documentType }); }
        catch (error) { if (error.message === 'NO_SELECTION') return null; throw error; }
    });
};
window.docsysAI.locate = function (documentType, anchor) {
    return enqueueSelection(function () { return window.docsysAI.command({ action:'locate', documentType:documentType, anchor:anchor }); });
};
function enqueueSelection(action) {
    var result = selectionQueue.then(action);
    selectionQueue = result.catch(function () {});
    return result;
}
window.docsysAI.watchSelection = function (documentType, report) {
    var api = window.parent.g_asc_plugins.api;
    var events = documentType === 'cell' ? ['asc_onSelectionEnd', 'asc_onActiveSheetChanged']
        : ['asc_onSelectionEnd', 'asc_onFocusObject', 'asc_onCurrentPage'];
    var queued = false;
    function changed() {
        if (queued) return;
        queued = true;
        window.parent.requestAnimationFrame(function () {
            window.docsysAI.selection(documentType).then(function (value) {
                report(null, value);
            }, report);
            queued = false;
        });
    }
    events.forEach(function (event) { api.asc_registerCallback(event, changed); });
    // Native API edits bypass the public selection callbacks in 7.0.1.
    if (documentType === 'cell') api.GetActiveSheet().Hb.Qb.Td.add('updateSelection', changed);
    if (documentType === 'word') {
        var document = api.GetDocument().Document;
        var update = document.ph;
        document.ph = function () {
            var result = update.apply(this, arguments);
            changed();
            return result;
        };
    }
    changed();
};
window.addEventListener('message', function (event) {
    if (event.source !== window.parent || event.origin !== window.location.origin
            || event.data?.type !== 'docsys-ai-result' || window.docsysAI.pending?.id !== event.data.id) return;
    window.docsysAI.pending.response = event.data;
    window.docsysAI.pending.finish();
});
window.docsysAI.command = async function (request) {
    if (request.action === 'undo') {
        request.imageKeys = request.imageKeys || {};
    }
    if (request.action === 'exec' || request.action === 'undo') {
        // DocumentReady can precede co-editing authentication. Word and Slide's
        // native document vL() also delegates to this SDK editor's Rp().
        var host = window.parent;
        var editor = request.documentType === 'cell' ? host.Asc.editor : host.editor;
        // Leave time for the command itself within the caller's timeout.
        var deadline = performance.now() + 15000;
        while (!editor.Rp() || editor.pl.Nfb() !== host.AscCommon.y8b.K8a) {
            if (performance.now() >= deadline) {
                if (request.action === 'undo') throw new Error('EDITOR_NOT_READY\n编辑器尚未就绪，请等编辑器加载完成后重试。');
                var code = 'EDITOR_NOT_READY', message = '编辑器尚未就绪，请等编辑器加载完成后重试。';
                return {
                    results: request.ops.map(function (op, index) {
                        return { index: index, op: op.op, status: index === 0 ? 'failed' : 'skipped',
                            ...(index === 0 ? { code: code, message: message } : {}) };
                    }), applied: 0, complete: false, changes: [], persistence: 'live-session',
                    sideEffect: 'NONE_PRECONDITION_REJECTION'
                };
            }
            await new Promise(function (resolve) { setTimeout(resolve, 50); });
        }
    }
    if (!['cell', 'slide'].includes(request.documentType) && request.action === 'exec' && Array.isArray(request.ops)
            && request.ops.length <= 50 && request.ops.some(function (op) { return op?.font !== undefined; })) {
        var prepared = await runCommand({ ...request, action: 'prepare_fonts' });
        if (prepared.code) return {
            results: request.ops.map(function (op, index) {
                return { index: index, op: op.op, status: index === prepared.index ? 'failed' : 'skipped',
                    ...(index === prepared.index ? { code: prepared.code, font: op.font } : {}) };
            }), applied: 0, complete: false, changes: [], persistence: 'live-session',
            sideEffect: 'NONE_PRECONDITION_REJECTION'
        };
    }
    if (request.documentType === 'cell') {
        var images = request.action === 'exec' ? request.ops.filter(function (op) { return op.op === 'insert_sheet_image'; }).map(function (op) { return op.dataUrl; })
            : [];
        if (images.length) request.preparedImages = await runCommand({ documentType:'cell', action:'prepare_xlsx_images', images:[...new Set(images)] });
        if (request.imageKeys) await Promise.all(Object.entries(request.imageKeys).map(async function (entry) {
            var source = entry[0], media = entry[1], prepared = request.preparedImages?.[source];
            if (prepared) media.pixels = [prepared.width, prepared.height];
            else {
                var image = new Image();
                image.src = media.dataUrl;
                await image.decode();
                media.pixels = [image.naturalWidth, image.naturalHeight];
            }
        }));
    }
    return runCommand(request);
};
function runCommand(request) {
    if (window.docsysAI.pending) return Promise.reject(new Error('COMMAND_BUSY'));
    // The pinned SDK doubles backslashes in serialized scope before evaluating it.
    Asc.scope.request = encodeURIComponent(JSON.stringify(request));
    Asc.scope.requestId = Date.now() + ':' + Math.random();
    var targetLocked = !['cell', 'slide'].includes(request.documentType) && (
        request.action === 'undo' || request.action === 'exec' && (request.targets !== undefined || request.ops?.some(function (op) { return ['delete_image', 'replace_image', 'set_image_layout', 'insert_word_shape', 'set_word_shape', 'delete_word_shape',
            'insert_section_break', 'set_page_layout', 'set_page_numbers', 'set_watermark', 'remove_watermark', 'set_header', 'set_footer',
            'insert_table_row', 'delete_table_row', 'insert_table_column', 'delete_table_column', 'set_table_column_widths', 'merge_table_cells', 'split_table_cell', 'set_table_cell_format', 'set_table_cell_text', 'insert_paragraph_after_table', 'insert_toc', 'set_style_format', 'create_style', 'insert_content_control', 'set_content_control_value', 'delete_content_control', 'add_comment', 'reply_comment',
            'add_hyperlink', 'edit_hyperlink', 'remove_hyperlink', 'add_bookmark', 'delete_bookmark', 'insert_cross_reference', 'insert_note', 'edit_note', 'delete_note',
            'replace_matches', 'set_track_changes', 'set_text_format', 'set_paragraph_format', 'accept_revision', 'reject_revision', 'edit_comment', 'delete_comment', 'resolve_comment'].includes(op.op) || op.cellParagraphId; })));
    var noHistory = ['read', 'image_sources', 'selection', 'locate', 'prepare_fonts'].includes(request.action);
    Asc.scope.targetLocked = targetLocked;
    Asc.plugin.info.interface = targetLocked || ['cell', 'slide'].includes(request.documentType) || noHistory;
    return new Promise(function (resolve, reject) {
        var commandId = Asc.scope.requestId;
        window.docsysAI.pending = { id: commandId, resolve: resolve, reject: reject };
        window.docsysAI.pending.finish = function () {
            var pending = window.docsysAI.pending;
            if (!pending || pending.id !== commandId || !pending.acknowledged) return;
            // Cell and shape locks complete after the initial SDK command callback.
            if (!pending.response && (targetLocked || request.action === 'prepare_fonts' || ['cell', 'slide'].includes(request.documentType))) return;
            window.docsysAI.pending = null;
            if (!pending.response) pending.reject(new Error(request.action === 'read' ? 'COMMAND_NO_RESULT' : 'CONFLICT_OR_BUSY'));
            else if (pending.response.error) pending.reject(new Error(pending.response.error));
            else pending.resolve(pending.response.result);
        };
        Asc.plugin.callCommand(request.documentType === 'cell' ? window.docsysAI.spreadsheetCommand
            : request.documentType === 'slide' ? window.docsysAI.presentationCommand : function () {
            var response = { type: 'docsys-ai-result', id: Asc.scope.requestId };
            var executionBegan = false;
            try {
                var doc = Api.GetDocument();
                var request = JSON.parse(decodeURIComponent(Asc.scope.request));
                var structureChanges = [];
                var undoHints = [];
                function fail(code) { throw new Error(code); }
                function missingTarget(op, code) {
                    fail(op.expected !== undefined || op.expectedText !== undefined ? 'CONFLICT' : code);
                }
                var conflictReadFields = {
                    insert_paragraph:'段落的 text', delete_paragraph:'段落的 text', set_paragraph_text:'段落的 text',
                    replace_text:'段落的 text', set_text_format:'段落的 text', set_paragraph_format:'段落的 text',
                    set_list:'段落的 text', insert_page_break:'段落的 text', insert_section_break:'段落的 text',
                    insert_toc:'段落的 text', insert_table:'段落的 text', insert_image:'段落的 text', insert_word_shape:'段落的 text',
                    insert_content_control:'段落的 text', add_comment:'段落的 text', add_hyperlink:'段落的 text',
                    add_bookmark:'段落的 text', insert_cross_reference:'段落的 text，以及所引标题的 text 或书签名称', insert_note:'段落的 text',
                    insert_paragraph_after_table:'elements 中目标表格的 expected', delete_table:'elements 中目标表格的 expected',
                    insert_table_row:'elements 中目标表格的 expected', delete_table_row:'elements 中目标表格的 expected',
                    insert_table_column:'elements 中目标表格的 expected', delete_table_column:'elements 中目标表格的 expected',
                    set_table_column_widths:'elements 中目标表格的 expected', merge_table_cells:'elements 中目标表格的 expected',
                    split_table_cell:'elements 中目标表格的 expected', set_table_cell_format:'elements 中目标表格的 expected',
                    set_table_format:'elements 中目标表格的 index 和 formatExpected',
                    set_table_cell_text:'elements 中目标表格的 index、grid 和目标单元格的旧文字',
                    create_style:'stylesExpected，并检查该名称是否已存在', set_style_format:'styleDefinitions 中目标样式的 expected',
                    set_content_control_value:'contentControls 中目标控件的 id 和 expected', delete_content_control:'contentControls 中目标控件的 id 和 expected',
                    reply_comment:'comments 中目标批注的 text 和 expected', edit_comment:'comments 中目标批注的 text 和 expected',
                    delete_comment:'comments 中目标批注的 text 和 expected', resolve_comment:'comments 中目标批注的 text 和 expected',
                    edit_hyperlink:'hyperlinks 中目标链接的 id、text 和 expected', remove_hyperlink:'hyperlinks 中目标链接的 id、text 和 expected',
                    delete_bookmark:'bookmarks 中目标书签的 name 和 expected', edit_note:'notes 中目标脚注或尾注的 id、number 和 expected',
                    delete_note:'notes 中目标脚注或尾注的 id、number 和 expected',
                    set_track_changes:'trackChanges.expected', accept_revision:'revisions.items 中目标修订的 expected，或 revisions.allExpected',
                    reject_revision:'revisions.items 中目标修订的 expected，或 revisions.allExpected',
                    delete_image:'images 中目标图片的 imageId 和 expected', replace_image:'images 中目标图片的 imageId 和 expected',
                    set_image_layout:'images 中目标图片的 imageId 和 expected',
                    set_word_shape:'shapes 中目标形状的 id 和 expected', delete_word_shape:'shapes 中目标形状的 id 和 expected',
                    set_page_layout:'sections 中目标节的 expected', set_page_numbers:'sections 中目标节的 headerExpected 或 footerExpected',
                    set_watermark:'watermarkExpected', remove_watermark:'watermarkExpected',
                    set_header:'sections 中目标节的 headerVariants 下对应变体与段落的 text（不存在时用空字符串）',
                    set_footer:'sections 中目标节的 footerVariants 下对应变体与段落的 text（不存在时用空字符串）',
                    replace_matches:'用同一 find 条件读取 matches.expected'
                };
                var docxFailureMessages = {
                    IMAGE_SOURCE_UNAVAILABLE:'无法读取文档图片。请确认原图可访问后重新打开文档，核对本轮修改是否已生效再继续。'
                };
                function operationFailure(op, error) {
                    var code = String(error.message || error);
                    if (code === 'CONFLICT') return { code:code, message:'目标已变化或不存在。请重读 ' + conflictReadFields[op.op] + '。' };
                    return Object.hasOwn(docxFailureMessages, code) ? { code:code, message:docxFailureMessages[code] } : { code:code };
                }
                function deletion(kind, id) { return { deleted:{ kind:kind, id:String(id) } }; }
                function observedRun(run, finalText) {
                    var observed = Object.create(run);
                    observed.aa = run.aa.filter(function (item) { return !finalText || item.Fm?.() !== 1; }).map(function (item) {
                        if (Array.isArray(item.aa)) return observedRun(item, finalText);
                        if (item.ea !== AscCommonWord.bof.prototype.ea) return item;
                        var character = Object.create(item);
                        character.ea = AscCommonWord.cof.prototype.ea;
                        return character;
                    });
                    return observed;
                }
                // The pinned public readers truncate Unicode or include generated list labels.
                function text(p, finalText) {
                    var selectedAll = p.Ia.Un;
                    p.Ia.vd(true);
                    var observed = Object.create(p.Ia);
                    observed.aa = p.Ia.aa.filter(function (item) { return !finalText || item.Fm?.() !== 1; })
                        .map(function (item) { return Array.isArray(item.aa) ? observedRun(item, finalText) : item; });
                    try { return observed.tn(false, { Ze: false, cya: true, sGf: String.fromCharCode(9) })
                        .split(String.fromCharCode(13)).join(String.fromCharCode(10)); }
                    finally { p.Ia.vd(selectedAll); }
                }
                function contentText(content) {
                    var parts = [];
                    for (var i = 0; content && i < content.GetElementsCount(); i++) {
                        var element = content.GetElement(i);
                        if (element.GetClassType() === 'paragraph') parts.push(text(element));
                        else if (element.GetClassType() === 'table') parts.push(tableRows(element).map(function (row) { return row.join(String.fromCharCode(9)); }).join(String.fromCharCode(10)));
                        else fail('UNSUPPORTED_CONTENT');
                    }
                    return parts.join(String.fromCharCode(10));
                }
                function rgb(value) {
                    if (typeof value !== 'string' || !/^#[0-9a-f]{6}$/i.test(value)) fail('INVALID_COLOR');
                    return [parseInt(value.slice(1, 3), 16), parseInt(value.slice(3, 5), 16), parseInt(value.slice(5), 16)];
                }
                function hex(value) {
                    if (!value || value.gf) return null;
                    var values = [value.r, value.rb, value.b];
                    if (values.some(function (n) { return typeof n !== 'number'; })) return null;
                    return '#' + values.map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join('');
                }
                var paragraphBorderSides = { top:'Qa', bottom:'Ta', left:'Da', right:'Sa', between:'Ri' };
                // Native enum values from the pinned SDK; the command sandbox does not expose the enum objects.
                var tabAlignments = { left:8, center:1, right:7, decimal:3, clear:2, bar:0, num:5 };
                var tabLeaders = { none:4, dot:0, hyphen:2, underscore:5, heavy:1, middleDot:3 };
                var mmPerPoint = 25.4 / 72;
                function tabName(values, code) { return Object.keys(values).find(function (name) { return values[name] === code; }); }
                function paragraphDecoration(raw) {
                    var borders = {};
                    Object.keys(paragraphBorderSides).forEach(function (side) {
                        var border = raw.Ac[paragraphBorderSides[side]];
                        if (border) borders[side] = border.qa === AscCommonWord.F8f
                            ? { style:'single', width:Math.round(border.Db / mmPerPoint * 8) / 8, color:hex(border.va) } : { style:'none' };
                    });
                    return { borders:borders, fill:raw.Mb && raw.Mb.qa === window.Asc.Lka ? hex(raw.Mb.vb) : 'none',
                        tabs:(raw.Lg?.Lg || []).map(function (tab) {
                            return { position:Math.round(tab.Oa / mmPerPoint * 20),
                                alignment:tabName(tabAlignments, tab.qa),
                                leader:tabName(tabLeaders, tab.D6) };
                        }) };
                }
                function setParagraphDecoration(pr, op) {
                    if (op.fill !== undefined) {
                        var color = op.fill === 'none' ? [0, 0, 0] : rgb(op.fill);
                        pr.SetShd(op.fill === 'none' ? 'nil' : 'clear', color[0], color[1], color[2], false);
                    }
                    if (op.borders) Object.entries(op.borders).forEach(function (entry) {
                        var side = entry[0], border = entry[1], color = border.style === 'none' ? [0, 0, 0] : rgb(border.color);
                        pr['Set' + side[0].toUpperCase() + side.slice(1) + 'Border'](border.style, Math.round(border.width * 8), 0, color[0], color[1], color[2]);
                    });
                    if (op.tabs) {
                        // The Office API's SetTabs omits decimal alignment and leaders. Use its native tab collection.
                        var tabs = new AscCommonWord.p4g();
                        tabs.ee(op.tabs.map(function (tab) {
                            return { qa:tabAlignments[tab.alignment], Oa:tab.position * mmPerPoint / 20,
                                D6:tabLeaders[tab.leader || 'none'] };
                        }));
                        pr.Fb.Lg = tabs;
                        pr.Nm();
                    }
                }
                function format(raw) {
                    raw = raw || {};
                    var colorSource = null, color = raw.va;
                    var fontTheme = raw.Nb?.EF || raw.Nb?.YD || null;
                    var font = fontTheme ? doc.Document.Ni().eg.bn.hX(fontTheme) : raw.Nb?.Af?.Fa || raw.hf?.Fa || null;
                    if (raw.hb) {
                        // Resolve a copy: direct theme fills contain an uninitialized RGB cache.
                        var resolved = raw.La();
                        color = resolved.hgf(doc.Document.Ni(), doc.Document.Dl());
                        var source = resolved.hb.fill && resolved.hb.fill.color;
                        if (source && source.color instanceof AscFormat.hla) {
                            var names = ['accent1','accent2','accent3','accent4','accent5','accent6','background1','background2',
                                'dark1','dark2','followedHyperlink','hyperlink','light1','light2',null,'text1','text2'];
                            var base = source.color.RGBA;
                            colorSource = { theme:names[source.color.id] || 'unsupported',
                                base:'#' + [base.R,base.G,base.B].map(function (n) { return ('0' + n.toString(16)).slice(-2); }).join(''),
                                modifiers:(source.Be && source.Be.Be || []).map(function (m) { return { name:m.name, value:m.val }; }) };
                        }
                    }
                    return { bold: raw.gd == null ? null : raw.gd, italic: raw.Fe == null ? null : raw.Fe,
                        underline: raw.Di == null ? null : raw.Di, size: raw.Pb == null ? null : raw.Pb,
                        verticalAlign: ['baseline', 'superscript', 'subscript'][raw.ti] ?? null,
                        strikethrough: raw.Gj ? 'double' : raw.Lh ? 'single' : 'none',
                        characterSpacing: Math.round((raw.dc || 0) / mmPerPoint * 20) / 20,
                        capitalization: raw.Hn ? 'allCaps' : raw.Hl ? 'smallCaps' : 'none',
                        font: font, fontTheme:fontTheme,
                        colorSource:colorSource, color: hex(color), highlight: raw.th === AscCommonWord.Yyc ? 'none' : hex(raw.th) };
                }
                var characterFields = ['bold','italic','underline','size','font','color','highlight',
                    'strikethrough','verticalAlign','characterSpacing','capitalization'];
                function sameReadValue(field, actual, wanted) {
                    return (field === 'color' || field === 'highlight') && typeof actual === 'string' && typeof wanted === 'string'
                        ? actual.toLowerCase() === wanted.toLowerCase() : equalLayout(actual, wanted);
                }
                function characterProperties(p, op) {
                    var range = formatRange(op, text(p));
                    var state = paragraph(p), runs = state.runs.filter(function (run) {
                        return run.end > (range.start ?? 0) && run.start < (range.end ?? state.text.length);
                    });
                    var current = runs.length ? runs.map(run => run.format) : [state.defaultFormat];
                    var changed = {};
                    characterFields.forEach(function (field) {
                        if (op[field] !== undefined && !current.every(value => sameReadValue(field, value[field], op[field])))
                            changed[field] = op[field];
                    });
                    return changed;
                }
                var paragraphFields = ['style','alignment','left','right','firstLine','before','after','line',
                    'keepNext','keepLines','pageBreakBefore','borders','fill','tabs'];
                function paragraphProperties(state) {
                    var properties = {};
                    paragraphFields.forEach(function (field) {
                        if (state[field] == null) return;
                        if (field === 'line') {
                            if (state.lineRule === 'auto') properties.line = state.line / 240;
                        } else properties[field] = state[field];
                    });
                    return properties;
                }
                function paragraph(p, index) {
                    var pr = p.GetParaPr();
                    var style = pr.GetStyle();
                    var styleName = (style || doc.GetDefaultStyle('paragraph')).GetName();
                    var implicitDefault = doc.Document.gg.cf[doc.Document.gg.ob.Ia].docsysImplicitDefault === true
                        && styleName === doc.Document.gg.cf[doc.Document.gg.ob.Ia].Fa;
                    var runs = [], hyperlinks = [];
                    var offset = 0;
                    function addRuns(container) {
                      for (var i = 0; i < container.GetElementsCount(); i++) {
                        var run = container.GetElement(i);
                        if (!run) continue;
                        if (run.GetClassType() === 'hyperlink') {
                            var start = offset;
                            addRuns(run);
                            hyperlinks.push({ start:start, end:offset, target:run.MU.Js() || '', anchor:run.MU.WEa() || '' });
                            continue;
                        }
                        if (run.GetClassType() !== 'run') continue;
                        var runText = observedRun(run.qf).tn(true, false, { Ze: false, cya: true, sGf: String.fromCharCode(9) })
                            .split(String.fromCharCode(13)).join(String.fromCharCode(10));
                        runs.push({ start: offset, end: offset + runText.length, text: runText,
                            format: format(run.qf.oh()), directFormat: format(run.GetTextPr().ib) });
                        offset += runText.length;
                      }
                    }
                    addRuns(p);
                    var numbering = p.GetNumbering();
                    var list = null;
                    if (numbering) {
                        var level = numbering.Sh.Cl(numbering.GetLevelIndex());
                        var formats = {}; formats[window.Asc.tf.AA] = 'decimal'; formats[window.Asc.tf.Oe] = 'bullet';
                        formats[window.Asc.tf.QS] = 'lowerRoman'; formats[window.Asc.tf.r3] = 'upperRoman';
                        formats[window.Asc.tf.KW] = 'lowerLetter'; formats[window.Asc.tf.q3] = 'upperLetter'; formats[window.Asc.tf.FXa] = 'decimalZero';
                        var startOverride = numbering.Sh.QMb(numbering.GetLevelIndex());
                        list = { id:numbering.Sh.Ib(), level:numbering.GetLevelIndex(), format:formats[level.Dn] || 'unsupported', start:startOverride === -1 ? level.sb : startOverride,
                            suffix:level.UK === window.Asc.eX.aN ? 'tab' : level.UK === window.Asc.eX.tc ? 'space' : 'nothing',
                            text:level.fj.map(function(item) { return item.ea === 2 ? '%' + (item.qa + 1) : String(item.qa); }).join('') };
                    }
                    var observation = { index: index, type: 'paragraph', id: p.Ia.Ya, text: text(p),
                        style: styleName, heading: /^Heading [1-9]$/.test(styleName) ? Number(styleName.slice(8)) : 0, alignment: pr.GetJc(),
                        left: pr.GetIndLeft(), right: pr.GetIndRight(), firstLine: pr.GetIndFirstLine(),
                        before: pr.GetSpacingBefore(), after: pr.GetSpacingAfter(),
                        line: pr.GetSpacingLineValue(), lineRule: pr.GetSpacingLineRule(),
                        keepNext: p.Ia.ym().Fb.Bp, keepLines: p.Ia.ym().Fb.op, pageBreakBefore: p.Ia.ym().Fb.zr,
                        defaultFormat: format(p.Ia.ym().ib), runs: runs, hyperlinks:hyperlinks, implicitDefault:implicitDefault,
                        list: list, images: p.GetAllImages().length };
                    Object.assign(observation, paragraphDecoration(p.Ia.fa));
                    observation.writableFormat = paragraphProperties(observation);
                    if (observation.text === '') {
                        observation.paragraphMarkFormat = format(p.Ia.ib.qa);
                        observation.emptyEndRunDirectFormat = format(p.Ia.aa[p.Ia.aa.length - 1].fa);
                    }
                    return observation;
                }
                function sectionText(section, kind) {
                    return regionText(headerFooter(section, kind, 'default'));
                }
                function regionText(content) {
                    // Empty paragraphs surrounding a header/footer are structural placeholders.
                    return trimRegionText(contentText(content));
                }
                function trimRegionText(value) {
                    var lines = value.split(String.fromCharCode(10));
                    while (lines[0] === '') lines.shift();
                    while (lines[lines.length - 1] === '') lines.pop();
                    return lines.join(String.fromCharCode(10));
                }
                function tableRows(table) {
                    var rows = [];
                    for (var r = 0; r < table.GetRowsCount(); r++) {
                        var row = table.GetRow(r), cells = [];
                        for (var c = 0; c < row.GetCellsCount(); c++) cells.push(contentText(row.GetCell(c).GetContent()));
                        rows.push(cells);
                    }
                    return rows;
                }
                function tableContent(table) {
                    var rows = [];
                    for (var r = 0; r < table.GetRowsCount(); r++) {
                        var row = table.GetRow(r), cells = [];
                        for (var c = 0; c < row.GetCellsCount(); c++) {
                            var content = row.GetCell(c).GetContent(), elements = [];
                            for (var i = 0; i < content.GetElementsCount(); i++) elements.push(observeElement(content.GetElement(i), i));
                            var cell = row.GetCell(c).Kb;
                            cells.push({ elements:elements, ...cellFormat(cell), shading:{ direct:cellShading(cell.fa.Mb), effective:cellShading(cell.oh(false).Mb) } });
                        }
                        rows.push(cells);
                    }
                    return rows;
                }
                function cellShading(raw) {
                    if (raw == null) return null;
                    if (raw.qa === window.Asc.hk.Nil) return { pattern:'nil' };
                    var clear = raw.qa === window.Asc.hk.Clear, solid = raw.qa === window.Asc.hk.Solid;
                    if (!clear && !solid) return { pattern:'unsupported', reason:'PATTERN_SHADING' };
                    if (raw.zW || (clear ? raw.gm : raw.hb)) return { pattern:clear ? 'clear' : 'solid', supported:false, reason:'THEME_SHADING' };
                    var color = clear ? raw.vb : raw.va;
                    return { pattern:clear ? 'clear' : 'solid', color:color && color.gf ? 'auto' : hex(color) };
                }
                function observeElement(element, index) {
                    if (element.GetClassType() === 'paragraph') return paragraph(element, index);
                    if (element.GetClassType() === 'table') {
                        var style = doc.Document.gg.cf[element.Table.aA];
                        return { index:index, type:'table', id:element.Table.Ya, rows:tableRows(element), cells:tableContent(element),
                            grid:tableGrid(element), rowIds:element.Table.aa.map(function (row) { return row.Ya; }), rowHeights:tableRowHeights(element), style:style ? style.Fa : null, look:tableLook(element), formatExpected:tableFormatExpected(element), expected:tableExpected(element) };
                    }
                    return { index:index, type:element.GetClassType(), unsupported:true };
                }
                // KA constructor and ApiTable.SetTableLook use these six fields in the pinned SDK.
                function tableLook(table) {
                    var look = table.Table.WN;
                    return { firstColumn: look.vja, headerRow: look.Hba, lastColumn: look.Coa,
                        lastRow: look.wja, bandedRows: look.eua, bandedColumns: look.xAa };
                }
                function tableRowHeights(table) {
                    var heights = [];
                    for (var r = 0; r < table.GetRowsCount(); r++) {
                        var height = table.GetRow(r).Ra.fa.od;
                        heights.push(height == null ? { rule:'auto', twips:0 } : {
                            rule:height.Ln === window.Asc.LB ? 'auto' : height.Ln === window.Asc.dI ? 'atLeast' : height.Ln === window.Asc.EM ? 'exact' : 'unsupported',
                            twips:height.qa * 1440 / 25.4 });
                    }
                    return heights;
                }
                function fingerprint(value, binary) {
                    var input = binary ? value : unescape(encodeURIComponent(value)), words = [], constants = [], initial = [];
                    for (var prime = 2; constants.length < 64; prime++) {
                        var isPrime = true;
                        for (var divisor = 2; divisor * divisor <= prime; divisor++) if (prime % divisor === 0) { isPrime = false; break; }
                        if (isPrime) {
                            if (initial.length < 8) initial.push((Math.sqrt(prime) % 1 * 4294967296) | 0);
                            constants.push((Math.cbrt(prime) % 1 * 4294967296) | 0);
                        }
                    }
                    var length = input.length;
                    input += String.fromCharCode(128);
                    while (input.length % 64 !== 56) input += String.fromCharCode(0);
                    for (var i = 0; i < input.length; i++) words[i >> 2] = (words[i >> 2] || 0) | input.charCodeAt(i) << (24 - i % 4 * 8);
                    words.push(Math.floor(length / 536870912), length * 8 | 0);
                    function rotate(n, bits) { return n >>> bits | n << (32 - bits); }
                    for (var block = 0; block < words.length; block += 16) {
                        var state = initial.slice(), schedule = words.slice(block, block + 16);
                        for (var round = 0; round < 64; round++) {
                            if (round >= 16) {
                                var x = schedule[round - 15], y = schedule[round - 2];
                                schedule[round] = (schedule[round - 16] + (rotate(x, 7) ^ rotate(x, 18) ^ x >>> 3)
                                    + schedule[round - 7] + (rotate(y, 17) ^ rotate(y, 19) ^ y >>> 10)) | 0;
                            }
                            var t1 = (state[7] + (rotate(state[4], 6) ^ rotate(state[4], 11) ^ rotate(state[4], 25))
                                + (state[4] & state[5] ^ ~state[4] & state[6]) + constants[round] + schedule[round]) | 0;
                            var t2 = ((rotate(state[0], 2) ^ rotate(state[0], 13) ^ rotate(state[0], 22))
                                + (state[0] & state[1] ^ state[0] & state[2] ^ state[1] & state[2])) | 0;
                            state = [(t1 + t2) | 0, state[0], state[1], state[2], (state[3] + t1) | 0, state[4], state[5], state[6]];
                        }
                        for (var h = 0; h < 8; h++) initial[h] = initial[h] + state[h] | 0;
                    }
                    return 'sha256:' + initial.map(function (n) { return (n >>> 0).toString(16).padStart(8, '0'); }).join('');
                }
                function tableFormatExpected(table) {
                    return fingerprint(JSON.stringify([table.Table.Ya, doc.Document.gg.cf[table.Table.aA]?.Fa, tableLook(table)]));
                }
                function tableExpected(table) {
                    return fingerprint(JSON.stringify([table.Table.Ya, fragment(table).signature]));
                }
                function imageMedia(source) {
                    var media = request.imageKeys[source];
                    // New images can still be represented by inline data before upload.
                    if (!media && new RegExp('^data:image/(png|jpeg);base64,[a-z0-9+/]+=*$', 'i').test(source || '')) {
                        media = { hash: fingerprint(atob(source.slice(source.indexOf(',') + 1)), true).slice(7), dataUrl: source };
                        request.imageKeys[source] = media;
                    }
                    if (!media) fail('IMAGE_SOURCE_UNAVAILABLE');
                    return media;
                }
                function gridRow(row) {
                    var column = row.Ra.ZC().ol;
                    return row.Ra.aa.map(function (cell) {
                        var entry = { gridColumn:column, gridSpan:cell.pk(), cell:cell };
                        column += entry.gridSpan;
                        return entry;
                    });
                }
                var borderSides = { top:'Qa', right:'Sa', bottom:'Ta', left:'Da' };
                function cellFormat(cell) {
                    var borders = {};
                    Object.keys(borderSides).forEach(function (side) {
                        var border = cell.fa.qd[borderSides[side]];
                        if (border) borders[side] = border.qa === 0 ? { style:'none' } : {
                            style:'single', color:hex(border.va) || 'auto', width:Math.round(border.Db * 72 * 8 / 25.4) / 8 };
                    });
                    return { verticalAlignment:['top','center','bottom'][cell.oh(false).dz], borders:borders };
                }
                function tableGrid(table) {
                    var cells = [], rectangular = true, columns = table.Table.Ns.length;
                    for (var r = 0; r < table.GetRowsCount(); r++) {
                        var row = gridRow(table.GetRow(r));
                        if (row.length !== columns) rectangular = false;
                        cells.push(row.map(function (entry) {
                            var span = entry.gridSpan, merge = entry.cell.jm();
                            var height = merge === 2 ? 0 : table.Table.Iw(r, entry.gridColumn, span);
                            if (span !== 1 || merge === 2) rectangular = false;
                            return { id:entry.cell.Ya, gridColumn:entry.gridColumn, gridSpan:span, rowSpan:height,
                                verticalMerge:merge === 2 ? 'continue' : height > 1 ? 'restart' : 'none' };
                        }));
                    }
                    // Ns is the serialized tblGrid; Jg/Us are recalculated layout widths.
                    return { rectangular:rectangular, cells:cells, columnWidths:table.Table.Ns.map(function (width) { return width * 1440 / 25.4; }) };
                }
                function cellParagraphIn(table, id) {
                    for (var r = 0; r < table.GetRowsCount(); r++) {
                        var row = table.GetRow(r);
                        for (var c = 0; c < row.GetCellsCount(); c++) {
                            var cell = row.GetCell(c);
                            if (cell.Kb.jm() === 2) continue;
                            var content = cell.GetContent();
                            for (var i = 0; i < content.GetElementsCount(); i++) {
                                var item = content.GetElement(i);
                                if (item.Ia?.Ya === id) return { paragraph:item, table:table, cell:cell, index:i };
                                if (item.GetClassType() === 'table') {
                                    var nested = cellParagraphIn(item, id);
                                    if (nested) return Object.assign(nested, { table:table });
                                }
                            }
                        }
                    }
                }
                function cellParagraph(id, optional) {
                    for (var i = 0; i < doc.GetElementsCount(); i++) {
                        var table = doc.GetElement(i);
                        if (table.GetClassType() !== 'table') continue;
                        var found = cellParagraphIn(table, id);
                        if (found) return found;
                    }
                    if (!optional) fail('CONFLICT');
                }
                function tableCell(table, row, col) {
                    var cell = table.GetRow(row)?.GetCell(col);
                    if (!cell) fail('INVALID_TABLE_CELL');
                    if (cell.Kb.jm() === 2) fail('MERGE_CONTINUATION');
                    return cell;
                }
                function formatTableCells(table, op) {
                    var row = table.GetRow(op.row);
                    if (!row) fail('INVALID_TABLE_ROW');
                    var cells = op.col === undefined ? row.Ra.aa.filter(function (cell) { return cell.jm() !== 2; })
                        .map(function (cell) { return row.GetCell(cell.Na); }) : [tableCell(table, op.row, op.col)];
                    if (op.rowHeight) {
                        var exact = op.rowHeight.rule === 'exact', twips = op.rowHeight.mm * 1440 / 25.4;
                        row.Ra.i7((exact ? Math.round(twips) : Math.ceil(twips)) * 25.4 / 1440,
                            exact ? window.Asc.EM : window.Asc.dI);
                    }
                    cells.forEach(function (cell) {
                        if (op.fill) cell.SetShd('clear', ...rgb(op.fill), false);
                        if (op.verticalAlignment) cell.SetVerticalAlign(op.verticalAlignment);
                        if (op.alignment) {
                            var content = cell.GetContent();
                            for (var i = 0; i < content.GetElementsCount(); i++) {
                                var p = content.GetElement(i);
                                if (p.GetClassType() === 'paragraph') p.GetParaPr().SetJc(op.alignment);
                            }
                        }
                        Object.keys(op.borders || {}).forEach(function (side) {
                            var border = op.borders[side];
                            cell['SetCellBorder' + side[0].toUpperCase() + side.slice(1)](border.style, border.width * 8, 0,
                                ...(border.style === 'none' ? [0,0,0] : rgb(border.color)));
                        });
                    });
                }
                function mergeTableCells(table, op) {
                    var grid = tableGrid(table).cells, selected = [];
                    if (op.endRow < op.row || op.endCol < op.col || op.endRow >= grid.length) fail('INVALID_MERGE_RANGE');
                    for (var r = op.row; r <= op.endRow; r++) {
                        var next = op.col;
                        grid[r].forEach(function (entry, c) {
                            var end = entry.gridColumn + entry.gridSpan;
                            if (end <= op.col || entry.gridColumn > op.endCol) return;
                            if (entry.gridColumn !== next || end > op.endCol + 1 || r + entry.rowSpan > op.endRow + 1
                                    || entry.rowSpan === 0 && table.Table.E0(r, entry.gridColumn, entry.gridSpan).Ra.Na < op.row)
                                fail('INVALID_MERGE_RANGE');
                            next = end;
                            if (entry.rowSpan) selected.push(table.GetCell(r, c));
                        });
                        if (next !== op.endCol + 1) fail('INVALID_MERGE_RANGE');
                    }
                    if (selected.length < 2) fail('INVALID_MERGE_RANGE');
                    var cell = table.MergeCells(selected);
                    if (!cell) fail('MERGE_NOT_SUPPORTED');
                    return cell;
                }
                function splitTableCell(table, op) {
                    var cell = tableCell(table, op.row, op.col), old = gridRow(table.GetRow(op.row))[op.col];
                    var span = table.Table.Iw(op.row, old.gridColumn, old.gridSpan);
                    if (op.columns > 1) {
                        // Split divides the cell width evenly. A cut inside a grid column
                        // would create a table-wide column and expand spans in other rows.
                        var widths = table.Table.Us.slice(old.gridColumn, old.gridColumn + old.gridSpan);
                        var boundaries = [], width = 0;
                        widths.forEach(function (w) { width += w; boundaries.push(width); });
                        for (var cut = 1; cut < op.columns; cut++) {
                            if (!boundaries.some(function (boundary) { return Math.abs(boundary - cut * width / op.columns) < 0.001; }))
                                fail('SPLIT_REQUIRES_NEW_GRID_COLUMNS');
                        }
                    }
                    if (op.rows * op.columns <= 1 || !table.Split(cell, op.rows, op.columns)) fail('SPLIT_NOT_SUPPORTED');
                    // The SDK turns split-off rows into explicit singleton merge restarts.
                    // Clear those native properties where no continuation remains.
                    var height = Math.max(span, op.rows), right = cell.Kb.pk();
                    for (var c = 1; c < op.columns; c++) right += table.GetCell(op.row, op.col + c).Kb.pk();
                    for (var r = op.row; r < op.row + height; r++) gridRow(table.GetRow(r)).forEach(function (entry) {
                        if (entry.gridColumn < old.gridColumn || entry.gridColumn >= old.gridColumn + right || entry.cell.jm() === 2) return;
                        if (table.Table.Iw(r, entry.gridColumn, entry.gridSpan) === 1) entry.cell.UN(undefined);
                    });
                    return cell;
                }
                function bodyImages() {
                    var found = [];
                    function visit(element, location, owner) {
                        if (element.GetClassType() === 'paragraph') {
                            element.GetAllImages().forEach(function (image, index) {
                                found.push({ image: image, owner: owner, location: Object.assign({}, location,
                                    { paragraphId: element.Ia.Ya, imageIndex: index }) });
                            });
                        } else if (element.GetClassType() === 'table') {
                            for (var r = 0; r < element.GetRowsCount(); r++) {
                                var row = element.GetRow(r);
                                for (var c = 0; c < row.GetCellsCount(); c++) {
                                    var content = row.GetCell(c).GetContent();
                                    for (var p = 0; p < content.GetElementsCount(); p++) visit(content.GetElement(p),
                                        Object.assign({}, location, { table: location.element, row: r, col: c, cellElement: p }), owner);
                                }
                            }
                        }
                    }
                    for (var i = 0; i < doc.GetElementsCount(); i++) visit(doc.GetElement(i), { element: i }, doc.GetElement(i));
                    return found;
                }
                var twip = 25.4 / 1440, emu = 36000;
                var breakTypes = { nextPage:window.Asc.Xdb.Fab, continuous:window.Asc.Xdb.d_, nextColumn:window.Asc.Xdb.no,
                    evenPage:window.Asc.Xdb.g$a, oddPage:window.Asc.Xdb.Iab };
                function enumName(values, key) {
                    return Object.keys(values).find(function (name) { return values[name] === key; });
                }
                function pageState(section = doc.GetFinalSection().Bs) {
                    return { width:Math.round(section.Or.W / twip), height:Math.round(section.Or.Eb / twip),
                        orientation:section.Or.W > section.Or.Eb ? 'landscape' : 'portrait',
                        left:Math.round(section.am.Da / twip), top:Math.round(section.am.Qa / twip),
                        right:Math.round(section.am.Sa / twip), bottom:Math.round(section.am.Ta / twip),
                        breakType:enumName(breakTypes, section.ea), titlePage:section.N_,
                        columnCount:section.Pf.Sh, columnSpacing:Math.round(section.Pf.tc / twip), columnSeparator:section.Pf.h3,
                        equalColumns:section.Pf.hI };
                }
                function restorePage(section, state) {
                    section.eub(state.orientation === 'landscape' ? window.Asc.c_oAscPageOrientation.PageLandscape : window.Asc.c_oAscPageOrientation.PagePortrait, false);
                    section.FZa(state.width * twip, state.height * twip);
                    section.wya(state.left * twip, state.top * twip, state.right * twip, state.bottom * twip);
                    section.gJ(breakTypes[state.breakType]);
                    section.Fdc(state.titlePage);
                    section.mub(state.equalColumns);
                    section.Ibb(state.columnCount);
                    section.wPb(state.columnSpacing * twip);
                    section.CRc(state.columnSeparator);
                }
                function sectionEntries() {
                    var first = 0;
                    return doc.Document.wg.Ob.map(function (entry, index, all) {
                        var last = index === all.length - 1 ? doc.GetElementsCount() - 1 : entry.Na;
                        var result = { section:entry.se, first:first, last:last };
                        first = last + 1;
                        return result;
                    });
                }
                function sectionExpected(entry, region) {
                    var value = [entry.section.Ya];
                    if (!region) value.push(pageState(entry.section));
                    if (region) {
                        var wrapper = doc.GetSections().find(function (s) { return s.Bs === entry.section; });
                        var part = headerFooter(wrapper, region, 'default');
                        value.push(pageFields(part).map(({fields, literals}) => [fields,literals.join('')]));
                    }
                    return fingerprint(JSON.stringify(value));
                }
                function sectionBounds(entry) {
                    function boundary(index) {
                        var element = doc.GetElement(index), type = element.GetClassType();
                        return { index:index, type:type, ...(type === 'paragraph' ? { text:Array.from(text(element)).slice(0, 60).join('') } : {}) };
                    }
                    return { startsAt:boundary(entry.first), endsAt:boundary(entry.last) };
                }
                function sectionState(entry) {
                    var layout = pageState(entry.section);
                    return { ...sectionBounds(entry), id:entry.section.Ya, first:entry.first, last:entry.last, ...layout,
                        expected:sectionExpected(entry), headerExpected:sectionExpected(entry, 'header'), footerExpected:sectionExpected(entry, 'footer') };
                }
                var regionKeys = { header:{ default:'Ru', title:'Su', even:'ew' }, footer:{ default:'xw', title:'Cv', even:'dw' } };
                var regionSetters = { Ru:'Vga', Su:'Ala', ew:'zla', xw:'qqa', Cv:'yla', dw:'xla' };
                function headerFooter(section, kind, variant) {
                    var key = regionKeys[kind][variant];
                    return section.Bs[key] ? (kind === 'header' ? section.GetHeader(variant, false) : section.GetFooter(variant, false)) : null;
                }
                function pageFields(content) {
                    var found = [];
                    for (var i = 0; content && i < content.GetElementsCount(); i++) {
                        var p = content.GetElement(i);
                        if (p.GetClassType() !== 'paragraph') continue;
                        var fields = [], literals = [], instruction = null, depth = 0;
                        p.Ia.aa.forEach(function (run) {
                            if (!run.aa) return;
                            var label = '';
                            run.aa.forEach(function (item) {
                                if (item.ea === 69) {
                                    if (item.Mxa() && depth++ === 0) instruction = '';
                                    if (item.Oma() && --depth === 0) {
                                        var name = instruction.trim().split(' ')[0].toUpperCase();
                                        if (['PAGE','NUMPAGES'].includes(name)) fields.push(name);
                                    }
                                } else if (depth === 1 && item.ea === 70) instruction += String.fromCodePoint(item.qa);
                                else if (!depth) {
                                    if (item.ea === 23) fields.push('PAGE');
                                    else if (item.ea === 67) fields.push('NUMPAGES');
                                    else if ([1,2].includes(item.ea)) label += String.fromCodePoint(item.qa);
                                }
                            });
                            if (label) literals.push(label);
                        });
                        if (fields.length) found.push({ paragraph:i, alignment:p.GetParaPr().GetJc() === 'center' ? 'center' : null,
                            fields:fields, literals:literals });
                    }
                    return found;
                }
                function shapeState(shape) {
                    var raw = shape.tE, drawing = shape.fg;
                    return { id:raw.Ya, text:contentText(shape.GetDocContent()), kind:raw.la.Ud?.AF || 'rect',
                        ...drawingLayout(drawing) };
                }
                function headerShapes(content) {
                    var shapes = [];
                    for (var i = 0; content && i < content.GetElementsCount(); i++) {
                        var p = content.GetElement(i);
                        if (p.GetClassType() === 'paragraph') shapes.push(...p.GetAllShapes());
                    }
                    return shapes;
                }
                function watermarkState(shape) {
                    var raw = shape.tE, layout = drawingLayout(shape.fg), content = shape.GetDocContent();
                    if (!content || layout.wrap !== 'behind' || !raw.la.kb.ke) return null;
                    var p = content.GetElement(0);
                    var run = p.Ia.aa.find(function (item) { return item.aa?.length && (item.fa.Tg || item.fa.hb); });
                    if (!run) return null;
                    var fill = run.fa.Tg || run.fa.hb;
                    var color = fill.fill.color.color.RGBA || fill.gu();
                    if (!color || color.R !== color.G || color.R !== color.B) return null;
                    var value = { text:contentText(content), rotation:Math.round(raw.la.kb.ke * 180 / Math.PI),
                        color:hex({r:color.R,rb:color.G,b:color.B}), opacity:Math.round((fill.Sj ?? 255) * 100 / 255) / 100 };
                    return { ...value, id:raw.Ya, expected:fingerprint(JSON.stringify([raw.Ya, value])) };
                }
                function sectionRead() {
                    var wrappers = doc.GetSections(), effective = {};
                    return sectionEntries().map(function (entry, index) {
                        var result = sectionState(entry), wrapper = wrappers[index];
                        for (var kind of ['header','footer']) {
                            result[kind + 'Fields'] = {};
                            result[kind + 'Variants'] = {};
                            for (var variant of ['default','title','even']) {
                                var content = headerFooter(wrapper, kind, variant);
                                var key = kind + variant;
                                if (content) effective[key] = content;
                                var part = effective[key], paragraphs = [];
                                for (var i = 0; part && i < part.GetElementsCount(); i++) {
                                    var p = part.GetElement(i);
                                    if (p.GetClassType() === 'paragraph') paragraphs.push({ index:i, text:regionLiteral(p), finalText:text(p, true),
                                        bold:tokenize(p).tokens.map(token => token.run.fa.gd === true ? '1' : '0').join('') });
                                }
                                result[kind + 'Fields'][variant] = pageFields(part);
                                result[kind + 'Variants'][variant] = { text:regionText(part), paragraphs:paragraphs };
                            }
                        }
                        result.watermarks = headerShapes(effective.headerdefault).map(watermarkState).filter(Boolean);
                        result.firstPageWatermarks = headerShapes(effective.headertitle).map(watermarkState).filter(Boolean);
                        result.evenPageWatermarks = headerShapes(effective.headereven).map(watermarkState).filter(Boolean);
                        return result;
                    });
                }
                function readPosition(position, relative, align) {
                    return { relativeTo:enumName(relative, position.Se) || position.Se,
                        ...(position.jf ? { align:enumName(align, position.qa) || position.qa } : { offset:Math.round(position.qa * emu) / emu }) };
                }
                var horizontal = { page:window.Asc.R_.Dc, margin:window.Asc.R_.Oy, column:window.Asc.R_.no, character:window.Asc.R_.px,
                    leftMargin:window.Asc.R_.Aaa, rightMargin:window.Asc.R_.Gaa };
                var vertical = { page:window.Asc.v2.Dc, margin:window.Asc.v2.Oy, paragraph:window.Asc.v2.Ia, line:window.Asc.v2.wc,
                    topMargin:window.Asc.v2.Uub, bottomMargin:window.Asc.v2.wqb };
                function drawingLayout(drawing) {
                    var value = { width:Math.round(drawing.AUb() * emu) / emu, height:Math.round(drawing.BUb() * emu) / emu,
                        wrap:drawing.jY === 1 ? 'inline' : ({1:'square',2:'through',3:'tight',4:'topBottom'})[drawing.hY]
                            || (drawing.Cva ? 'behind' : 'inFront') };
                    if (value.wrap !== 'inline') {
                        var h = window.Asc.vmd, v = window.Asc.wmd;
                        value.positionH = readPosition(drawing.Yf, horizontal, {left:h.Da,center:h.hl,right:h.Sa});
                        value.positionV = readPosition(drawing.$f, vertical, {top:v.Qa,center:v.hl,bottom:v.Ta});
                    }
                    return value;
                }
                function cropState(image) {
                    var box = image.zo.Vm;
                    var rounded = n => Math.round(n * 1000) / 1000;
                    return box ? { left:rounded(box.qe), top:rounded(box.t), right:rounded(100 - box.r), bottom:rounded(100 - box.b) }
                        : { left:0, top:0, right:0, bottom:0 };
                }
                function imageState(entry) {
                    var image = entry.image, media = imageMedia(image.Image.zo.qj);
                    var layout = { ...drawingLayout(image.fg), crop:cropState(image.Image), contentHash:media.hash };
                    return { imageId:image.Image.Ya, drawingId:image.fg.Ya, location:entry.location, ...layout, unit:'mm',
                        expected:fingerprint(JSON.stringify([image.Image.Ya, layout])),
                        supported:image.Image.parent === image.fg && !!image.GetParentParagraph() };
                }
                function styleProperties(raw) {
                    var memory = new AscCommon.TM();
                    raw.yc(memory);
                    return memory.pka();
                }
                function styleState(raw) {
                    return JSON.stringify([styleProperties(raw.ib), styleProperties(raw.Fb)]);
                }
                function styleByName(name) {
                    return Object.values(doc.Document.gg.cf).find(style => style.Fa === name);
                }
                function stylesExpected() {
                    var names = Object.values(doc.Document.gg.cf).map(style => style.Fa.toLowerCase());
                    return fingerprint(JSON.stringify(Array.from(new Set(names)).sort()));
                }
                function readStyle(raw) {
                    var styles = doc.Document.gg.cf, wrapper = doc.GetStyle(raw.Fa), pr = wrapper.GetParaPr();
                    pr.xa = null;
                    var state = { name:raw.Fa, type:wrapper.GetType(), basedOn:styles[raw.vz]?.Fa, nextStyle:styles[raw.Ql]?.Fa,
                        format:format(raw.ib), ...paragraphDecoration(raw.Fb),
                        alignment:pr.GetJc(), left:pr.GetIndLeft(), right:pr.GetIndRight(), firstLine:pr.GetIndFirstLine(),
                        before:pr.GetSpacingBefore(), after:pr.GetSpacingAfter(), line:pr.GetSpacingLineValue(), lineRule:raw.Fb.dc.uj === undefined ? undefined : pr.GetSpacingLineRule(),
                        keepNext:raw.Fb.Bp, keepLines:raw.Fb.op, pageBreakBefore:raw.Fb.zr, outlineLevel:raw.Fb.zt };
                    // The converter normalizes default flags and may change the binary encoding of equivalent paragraph properties.
                    var { colorSource, ...character } = state.format;
                    if (colorSource) {
                        delete character.color;
                        character.colorSource = { theme:colorSource.theme, modifiers:colorSource.modifiers };
                    }
                    if (character.fontTheme) delete character.font;
                    return { ...state, authored:!raw.docsysImplicitDefault,
                        expected:fingerprint(JSON.stringify({ ...state, format:character })) };
                }
                function styleOperation(op) {
                    return op.op === 'create_style' || op.op === 'set_style_format';
                }
                function styleParagraphProperties(pr, op, style) {
                    var first = op.firstLine;
                    if (op.firstLineChars !== undefined) {
                        // This SDK stores indents in points. Use the style's effective em width.
                        var styles = doc.Document.gg;
                        var size = style.ib.Pb ?? styles.Pga(style.Ib(), style.ea).ib.Pb;
                        first = Math.round(op.firstLineChars * size * 20);
                    }
                    for (var [field, method, value] of [
                        ['alignment','SetJc'], ['left','SetIndLeft'], ['right','SetIndRight'], ['firstLine','SetIndFirstLine',first],
                        ['before','SetSpacingBefore'], ['after','SetSpacingAfter'], ['keepNext','SetKeepNext'],
                        ['keepLines','SetKeepLines'], ['pageBreakBefore','SetPageBreakBefore']]) {
                        value = value ?? op[field];
                        if (value !== undefined) pr[method](value);
                    }
                    if (op.line !== undefined) pr.SetSpacingLine(Math.round(op.line * 240), 'auto');
                    if (op.exactLine !== undefined) pr.SetSpacingLine(op.exactLine, 'exact');
                    if (op.outlineLevel !== undefined) { pr.Fb.jdc(op.outlineLevel); pr.Nm(); }
                    setParagraphDecoration(pr, op);
                }
                function refreshStyles() {
                    // Invalidate compiled properties so paragraphs and style previews inherit the change.
                    doc.Document.nnf();
                    doc.Document.kd();
                    doc.Document.Li();
                }
                function commentValue(data) {
                    var value = { author:data.rQ, text:data.h0, anchorText:data.qU, resolved:data.o4,
                        replies:data.WJ.map(commentValue) };
                    return value;
                }
                function readComment(comment) {
                    var value = commentValue(comment.qb);
                    return Object.assign(value, { id:comment.Te(), expected:fingerprint(JSON.stringify(commentThread(value))) });
                }
                function commentThread(comment) {
                    // The editor recomputes the quoted text from the markers on reopen.
                    function thread(value) {
                        return [value.author, value.text, value.resolved, value.replies.map(thread)];
                    }
                    return thread(comment);
                }
                function trackChanges() {
                    var enabled = doc.Document.jze() === true;
                    return { enabled:enabled, expected:fingerprint(JSON.stringify(enabled)) };
                }
                function setTracking(enabled) {
                    doc.Document.dld(enabled, true);
                }
                function revisionEntries() {
                    var manager = doc.Document.Nq, types = window.Asc.S5;
                    return Object.values(manager.$7g()).flat().filter(function (change) {
                        return change.Kn().Qm();
                    }).map(function (change) {
                        var kind = change.get_Type(), element = change.Kn(), raw = change.get_Value();
                        var type = [types.O5,types.qsa,types.sya].includes(kind) ? 'insert'
                            : [types.w8,types.ena,types.tya].includes(kind) ? 'delete'
                            : kind === types.RK ? 'move' : 'format';
                        var nativePath = element.$n(), path = nativePath.map(function (part) { return part.nd; });
                        function position(pos) {
                            return pos?.qb?.slice(0, pos.yp) ?? (Number.isInteger(pos) ? pos : null);
                        }
                        var stamp = change.get_DateTime();
                        // The image revision probe returned ["Payment ", 0, "terms"].
                        var value = { type:type, author:change.get_UserName(), date:stamp ? new Date(stamp).toISOString() : null,
                            text:Array.isArray(raw) ? raw.filter(function (part) { return typeof part === 'string'; }).join('') : '',
                            location:{ bodyIndex:nativePath[0]?.Ba === doc.Document ? path[0] : null, path:path,
                                start:position(change.ZHa()), end:position(change.Ifb()) } };
                        var id = fingerprint(JSON.stringify([element.Te(), kind, value.location.start, value.location.end, value.author, value.date]));
                        var entry = {change:change,value:value};
                        return { change:change, value:Object.assign(value, { id:id, expected:fingerprint(revisionSignature(entry)) }) };
                    });
                }
                function revisionList(entries) {
                    var items = entries.map(function (entry) { return entry.value; });
                    return { items:items, allExpected:fingerprint(JSON.stringify(items.map(function (item) { return item.expected; }).sort())) };
                }
                function revisionRange(entry) {
                    var kind = entry.change.get_Type(), types = window.Asc.S5;
                    if (kind !== types.O5 && kind !== types.w8 && kind !== types.ib) return null;
                    var { start, end } = entry.value.location, items = [], formats = [];
                    function visit(content, depth, fromStart, toEnd) {
                        var first = fromStart ? start[depth] : 0, last = toEnd ? end[depth] : content.aa.length;
                        if (content instanceof AscCommonWord.dia) {
                            var format = styleProperties(content.fa);
                            for (var i = first; i < last; i++) { items.push(content.aa[i]); formats.push(format); }
                        } else {
                            for (var i = first; i < content.aa.length && i <= last; i++) {
                                var child = content.aa[i];
                                if (Array.isArray(child.aa)) visit(child, depth + 1, fromStart && i === first, toEnd && i === last);
                            }
                        }
                    }
                    visit(entry.change.Kn(), 0, true, true);
                    return { items:items, formats:formats };
                }
                function revisionSignature(entry) {
                    var change = entry.change, kind = change.get_Type();
                    var raw = change.get_Value();
                    return JSON.stringify([kind, change.get_UserId(), entry.value.author, entry.value.date,
                        change.get_MoveType(), kind === window.Asc.S5.ib || kind === window.Asc.S5.Fb ? styleProperties(raw)
                            : Array.isArray(raw) ? raw : entry.value.text]);
                }
                function currentRevision(original, entries) {
                    var matches = entries.filter(function (entry) {
                        if (entry.change.Kn() !== original.entry.change.Kn() || original.signature !== revisionSignature(entry)) return false;
                        if (!original.range || !original.range.items.length) {
                            return equalLayout(entry.value.location.start, original.entry.value.location.start)
                                && equalLayout(entry.value.location.end, original.entry.value.location.end);
                        }
                        var range = revisionRange(entry);
                        return original.range.items.length === range.items.length
                            && original.range.items.every((item, i) => item === range.items[i] && original.range.formats[i] === range.formats[i]);
                    });
                    return matches.length === 1 ? matches[0] : null;
                }
                function revisionTargets(op) {
                    var entries = revisionEntries();
                    return op.revisionId === 'all' ? entries : entries.filter(entry => entry.value.id === op.revisionId);
                }
                function applyRevision(op, target) {
                    var entries = target.read().value, native = doc.Document, local = native.cU();
                    var accept = op.op === 'accept_revision';
                    var affected = op.revisionId === 'all' ? entries.map(entry => entry.value.id) : [op.revisionId];
                    native.ov(false);
                    try {
                        if (op.revisionId === 'all') {
                            doc.RemoveSelection();
                            if (accept) native.Sy(undefined, true); else native.az(undefined, true);
                        } else {
                            var change = entries[0].change;
                            if (change.get_Type() === window.Asc.S5.RK) {
                                var move = native.Nq.sXa(change);
                                if (!move.Lsb()) fail('CONFLICT');
                                native.Tpe(move, accept);
                            } else {
                                native.atc(change);
                                if (accept) native.Sy(change.Jc(), false); else native.az(change.Jc(), false);
                            }
                        }
                        native.Nq.IHc();
                        native.Nq.cIc();
                    } finally { native.ov(local); }
                    return { revisionIds:affected };
                }
                function comments() {
                    return Object.values(doc.Document.Oi.r9).map(readComment);
                }
                function commentData(data) {
                    var value = {};
                    ['h0','rQ','WP','JDa','KDa','v_','P$','qU','o4','M$'].forEach(function (key) { value[key] = data[key]; });
                    value.WJ = data.WJ.map(commentData);
                    return value;
                }
                function updateComment(comment, data) {
                    var native = doc.Document, api = window.editor;
                    native.zbf(comment.Te(), data);
                    api.EFc(comment.Te(), data);
                }
                function commentMarkers(comment) {
                    return [comment.yVa,comment.xOb].filter(Boolean).map(function (id) { return AscCommon.Mg.pg(id); });
                }
                function nativeCommentData(value) {
                    return Object.assign(new AscCommon.Xwa(), value, { WJ:value.WJ.map(nativeCommentData) });
                }
                function makeComment(message) {
                    var data = new window.Asc.asc_CCommentDataWord();
                    data.asc_putText(message);
                    data.asc_putUserName(window.editor.wn.i5b());
                    data.asc_putUserId(window.editor.wn.Qka());
                    data.asc_putDocumentFlag(false);
                    var now = new Date();
                    data.asc_putTime(String(now.getTime() - now.getTimezoneOffset() * 60000));
                    data.asc_putOnlyOfficeTime(String(now.getTime()));
                    return data;
                }
                function tocState(element, index) {
                    var control = element?.jk;
                    if (!control || !control.LTa() || !control.bNe()) return null;
                    var field = control.SJd();
                    if (!field || !/^TOC(?: |$)/i.test(field.X7)) return null;
                    return { type:'tableOfContents', index:index, id:control.Te(), instruction:field.X7,
                        text:contentText(element.GetContent()) };
                }
                function tableOfContents() {
                    var found = [];
                    for (var i = 0; i < doc.GetElementsCount(); i++) {
                        var entry = tocState(doc.GetElement(i), i);
                        if (entry) found.push(entry);
                    }
                    return found;
                }
                function structuredOperation(op) {
                    return ['add_comment', 'insert_toc'].includes(op.op);
                }
                function commentManagement(op) {
                    return ['edit_comment','delete_comment','resolve_comment'].includes(op.op);
                }
                function reviewOperation(op) {
                    return ['set_track_changes','accept_revision','reject_revision'].includes(op.op) || commentManagement(op);
                }
                function applyReview(op, target) {
                    if (op.op === 'set_track_changes') {
                        var before = trackChanges();
                        setTracking(op.enabled);
                        if (before.enabled !== op.enabled) addStructureChange({ group:'修订', label:'记录修订', before:before.enabled ? '开启' : '关闭', after:op.enabled ? '开启' : '关闭' });
                        return;
                    }
                    if (!commentManagement(op)) return applyRevision(op, target);
                    var comment = doc.Document.Oi.pg(op.commentId);
                    if (!comment) fail('CONFLICT');
                    var previous = readComment(comment);
                    if (op.op === 'delete_comment') {
                        doc.Document.Uga(comment.Te(), true, true);
                        addStructureChange({ group:'批注', label:'删除批注', before:preview(previous.text), after:'' });
                        return deletion('comments', previous.id);
                    }
                    var data = commentData(comment.qb);
                    if (op.op === 'edit_comment') data.h0 = op.text;
                    else data.o4 = op.resolved;
                    updateComment(comment, nativeCommentData(data));
                    var after = readComment(comment);
                    if (previous.expected !== after.expected) addStructureChange({ group:'批注', label:op.op === 'edit_comment' ? '编辑批注' : after.resolved ? '解决批注' : '重开批注',
                            before:preview(previous.text), after:preview(after.text) });
                    return { commentId:after.id };
                }
                function addStructureChange(change) {
                    structureChanges.push(change);
                }
                function applyStructure(op) {
                    var native = doc.Document, api = window.editor;
                    if (styleOperation(op)) {
                        var create = op.op === 'create_style', style = styleByName(op.style), wrapper;
                        if (create) {
                            if (Object.values(native.gg.cf).some(s => s.Fa.toLowerCase() === op.style.toLowerCase())) fail('STYLE_NAME_EXISTS');
                            var base = op.basedOn && styleByName(op.basedOn), selfNext = op.nextStyle === op.style;
                            var next = op.nextStyle && !selfNext && styleByName(op.nextStyle);
                            var type = op.styleType === 'character' ? 'run' : 'paragraph';
                            if (op.basedOn && (!base || doc.GetStyle(base.Fa).GetType() !== type)
                                    || op.nextStyle && (type !== 'paragraph' || !selfNext && (!next || doc.GetStyle(next.Fa).GetType() !== 'paragraph'))) fail('STYLE_LINK_NOT_FOUND');
                            wrapper = doc.CreateStyle(op.style, type);
                            style = wrapper.cf;
                            // The pinned DOCX converter drops the SDK creation-only gallery flags.
                            style.O3b(undefined);
                            style.XH(undefined);
                            if (base) wrapper.SetBasedOn(doc.GetStyle(base.Fa));
                            if (selfNext || next) style.XLa((selfNext ? style : next).Ib());
                        } else {
                            if (!style) fail('STYLE_NOT_FOUND');
                            wrapper = doc.GetStyle(op.style);
                        }
                        var before = create ? null : styleState(style);
                        var raw = style.ib.La();
                        if (op.font !== undefined) {
                            raw.Nb.ou(op.font);
                            raw.hf = undefined;
                        }
                        if (op.size !== undefined) raw.Pb = raw.um = op.size;
                        if (op.color !== undefined) {
                            var c = rgb(op.color);
                            raw.va = new AscCommonWord.o0(c[0], c[1], c[2], false);
                            raw.hb = raw.Tg = undefined;
                        }
                        var prior = readStyle(style);
                        if (styleProperties(raw) !== styleProperties(style.ib)) style.fDa(raw);
                        if (wrapper.GetType() === 'paragraph') styleParagraphProperties(wrapper.GetParaPr(), op, style);
                        var after = styleState(style);
                        if (after !== before) {
                            refreshStyles();
                            var current = readStyle(style);
                            delete prior.expected; delete current.expected;
                            addStructureChange({ group:'段落样式', label:style.Fa, before:create ? '' : JSON.stringify(prior), after:JSON.stringify(current) });
                        }
                        return { styleName:style.Fa, styleProof:readStyle(style) };
                    }
                    if (op.op === 'add_comment' || op.op === 'reply_comment') {
                        var comment, receipt;
                        if (op.op === 'add_comment') {
                            var p = anchor(op), value = text(p), quote = op.quote;
                            if (typeof quote !== 'string' || !quote.trim()) fail('INVALID_COMMENT_QUOTE');
                            var start = value.indexOf(quote);
                            if (start < 0) fail('TEXT_NOT_FOUND');
                            if (value.indexOf(quote, start + 1) >= 0) fail('AMBIGUOUS_COMMENT_QUOTE');
                            var range = p.GetRange(Array.from(value.slice(0,start)).length, Array.from(value.slice(0,start + quote.length)).length - 1);
                            if (range.GetText() !== quote) fail('UNSUPPORTED_RANGE_CONTENT');
                            range.Select();
                            if (!api.can_AddQuotedComment()) fail('UNSUPPORTED_RANGE_CONTENT');
                            var data = new AscCommon.Xwa();
                            data.htd(makeComment(op.text));
                            comment = native.bt(data, false);
                            if (comment) api.Pua(comment.Te(), data);
                            if (!comment) fail('CONFLICT');
                            receipt = readComment(comment);
                            addStructureChange({ group:'批注', label:'批注“' + preview(quote) + '”', before:'', after:preview(op.text) });
                            if (receipt.anchorText !== quote) fail('COMMENT_ANCHOR_MISMATCH');
                            undoHints.push({ kind:'addedComment', commentId:comment.Te() });
                        } else {
                            comment = native.Oi.pg(op.commentId);
                            if (!comment) fail('COMMENT_NOT_FOUND');
                            var existing = readComment(comment);
                            if (existing.resolved) fail('COMMENT_RESOLVED');
                            var data = new window.Asc.asc_CCommentDataWord(comment.qb);
                            data.asc_addReply(makeComment(op.text));
                            var updated = new AscCommon.Xwa();
                            updated.htd(data);
                            native.zbf(comment.Te(), updated);
                            api.EFc(comment.Te(), updated);
                            receipt = readComment(comment);
                            if (receipt.replies.length !== existing.replies.length + 1) fail('CONFLICT');
                            addStructureChange({ group:'批注', label:'回复批注“' + preview(existing.text) + '”', before:'', after:preview(op.text) });
                        }
                        return { commentId:receipt.id };
                    }
                    if (typeof native.HB !== 'function' || typeof native.lqb !== 'function' || !window.c_oAscSdtLevelType) fail('NATIVE_TOC_UNSUPPORTED');
                    if (native.fga()) fail('TOC_ALREADY_EXISTS');
                    if (!['before','after'].includes(op.position)) fail('INVALID_POSITION');
                    anchor(op);
                    var at = op.paragraph + (op.position === 'after' ? 1 : 0);
                    if (at >= doc.GetElementsCount()) fail('TOC_NEEDS_FOLLOWING_BODY');
                    if (!native.aa.some(function (element) { return element.ym && element.ym().Fb.nc >= 0 && element.ym().Fb.nc < 3 || /^Heading [1-3]$/.test(native.gg.cf[element.fa?.Jl]?.Fa || ""); })) fail('TOC_NO_HEADINGS');
                    // An empty, temporary paragraph provides a safe insertion point without splitting authored content.
                    var spacer = Api.CreateParagraph(), originalEnd = native.aa[native.aa.length - 1];
                    native.Ef(at, spacer.Ia, false);
                    native.Cc();
                    native.kI(at, 0);
                    // Use the same complex field and content control as the editor's TOC menu.
                    // The outer transaction already locks the insertion point.
                    var control = native.HB(window.c_oAscSdtLevelType.dga);
                    if (control) {
                        control.ZM();
                        var slash = String.fromCharCode(92);
                        native.lqb('TOC ' + slash + 'o "1-3" ' + slash + 'h ' + slash + 'z ' + slash + 'u');
                        control.Abb(undefined, 'Table of Contents', true);
                    }
                    var created = tocState(doc.GetElement(at), at);
                    var spacerIndex = native.aa.indexOf(spacer.Ia);
                    if (spacerIndex >= 0) native.aw(spacerIndex, 1, false);
                    // The TOC command can append a default paragraph to a body ending in a table.
                    // Remove only the newly added empty paragraph after the original last element.
                    var tail = native.aa.length - 1;
                    if (native.aa[tail - 1] === originalEnd && !originalEnd.ao() && native.aa[tail].ao()
                            && text(doc.GetElement(tail)) === '') native.aw(tail, 1, false);
                    if (!created) fail('TOC_NOT_APPLIED');
                    addStructureChange({ group:'目录', label:'插入可更新的自动目录', before:'', after:preview(created.text) });
                    return;
                }
                var referenceOperations = ['add_hyperlink', 'edit_hyperlink', 'remove_hyperlink', 'add_bookmark', 'delete_bookmark',
                    'insert_cross_reference', 'insert_note', 'edit_note', 'delete_note'];
                function referenceExpected(value, nativeIds) {
                    var { number, location, endLocation, ...content } = value;
                    return fingerprint(JSON.stringify([nativeIds, content])).slice(7, 39);
                }
                function references() {
                    var result = { hyperlinks:[], bookmarks:[], notes:[], crossReferences:[] };
                    var starts = new Map();
                    function observe(p, owner, location) {
                        location = { ...location, paragraphId:p.Ia.Ya };
                        var offset = 0, fields = [];
                        var visible = text(p);
                        function add(list, raw, value) {
                            list.push({ raw:raw, owner:owner, paragraph:p, value:{ ...value,
                                expected:referenceExpected(value, [raw.Ya || value.id]) } });
                        }
                        function walk(items) {
                            items.forEach(function (item) {
                                if (item instanceof AscCommonWord.MU) {
                                    var start = offset;
                                    walk(item.aa);
                                    add(result.hyperlinks, item, { id:item.Ya, text:visible.slice(start, offset),
                                        url:item.Js() || null, bookmarkName:item.WEa() || null, location:{ ...location, start:start, end:offset } });
                                } else if (item instanceof AscCommonWord.CParagraphBookmark) {
                                    if (item.sb) starts.set(item.H1, { raw:item, owner:owner, paragraph:p, start:offset, location:location });
                                    else if (starts.has(item.H1)) {
                                        var first = starts.get(item.H1), sameParagraph = first.paragraph.Ia === p.Ia;
                                        var value = { id:first.raw.iG, name:first.raw.iG, text:sameParagraph ? text(p).slice(first.start, offset) : null,
                                            location:{ ...first.location, start:first.start }, endLocation:{ ...location, offset:offset } };
                                        result.bookmarks.push({ ...first, endOwner:owner, value:{ ...value,
                                            expected:referenceExpected(value, [first.raw.Ya, item.Ya]) } });
                                    }
                                } else if (item instanceof AscCommonWord.dia || Array.isArray(item.aa)) {
                                    walk(item.aa);
                                } else if (item.ea === 57 || item.ea === 73) { // Native note references in the main story.
                                    var note = item.af;
                                    add(result.notes, item, { id:note.Te(), kind:item.ea === 57 ? 'footnote' : 'endnote', number:item.Number,
                                        text:noteText(note), finalText:noteText(note, true), location:{ ...location, offset:offset } });
                                } else if (item.ea === 69) { // Complex field delimiter.
                                    if (item.Mxa()) fields.push({ field:item.bJ(), start:offset });
                                    else if (item.Oma() && fields.length) {
                                        var entry = fields.pop(), instruction = entry.field.X7.trim();
                                        if (/^(REF|PAGEREF) /i.test(instruction)) add(result.crossReferences, entry.field, {
                                            id:entry.field.Gz.vt().Ya + ':' + entry.field.Gz.vt().aa.indexOf(entry.field.Gz), instruction:instruction,
                                            text:visible.slice(entry.start, offset), location:{ ...location, start:entry.start, end:offset } });
                                    }
                                } else if ([1, 2].includes(item.ea)) offset += String.fromCodePoint(item.qa).length;
                                else if ([21, 3].includes(item.ea)) offset++;
                            });
                        }
                        walk(p.Ia.aa);
                    }
                    function visit(element, owner, location) {
                        if (element.GetClassType() === 'paragraph') observe(element, owner, location);
                        else if (element.GetClassType() === 'table') {
                            for (var r = 0; r < element.GetRowsCount(); r++) {
                                var row = element.GetRow(r);
                                for (var c = 0; c < row.GetCellsCount(); c++) {
                                    var content = row.GetCell(c).GetContent();
                                    for (var i = 0; i < content.GetElementsCount(); i++) visit(content.GetElement(i), owner,
                                        { ...location, row:r, col:c, cellElement:i });
                                }
                            }
                        }
                    }
                    for (var i = 0; i < doc.GetElementsCount(); i++) {
                        var element = doc.GetElement(i);
                        visit(element, element, { element:i });
                    }
                    return result;
                }
                function wrapParagraph(raw) {
                    return new (doc.GetElement(0).GetClassType() === 'paragraph' ? doc.GetElement(0).constructor : Api.CreateParagraph().constructor)(raw);
                }
                function noteText(note, finalText) {
                    return note.aa.map(function (raw) {
                        return text(wrapParagraph(raw), finalText);
                    }).join(String.fromCharCode(10));
                }
                function referenceTarget(op) {
                    if (op.hyperlinkId) return ['hyperlinks', op.hyperlinkId];
                    if (op.noteId) return ['notes', op.noteId];
                    if (op.op === 'delete_bookmark') return ['bookmarks', op.bookmarkName];
                    return [];
                }
                function referenceRange(p, start, end, code = 'INVALID_REFERENCE_RANGE') {
                    var range = textRange(p, text(p), start, end, code);
                    doc.RemoveSelection();
                    if (range.Select() === false) fail(code);
                }
                function referencePoint(p, offset, code = 'INVALID_REFERENCE_RANGE') {
                    var value = text(p), native = doc.Document;
                    if (!textBoundary(value, offset)) fail(code);
                    doc.RemoveSelection();
                    if (!value.length) { p.Select(); p.Ia.Nh(false); native.Cc(); return; }
                    referenceRange(p, offset ? offset - Array.from(value.slice(0, offset)).pop().length : 0,
                        offset || Array.from(value)[0].length, code);
                    var pos = native.jI(false)[offset ? 'sa' : 'ta'];
                    native.Cc();
                    native.bz(pos, 0, 0);
                }
                function replaceInline(runs, before, after) {
                    var delta = textDelta(before, after), current = 0, slices = [];
                    runs.forEach(function (run) {
                        run.aa.forEach(function (item, i) {
                            if (![1,2].includes(item.ea)) return;
                            if (current >= delta.start && current < delta.end) slices.push([run,i]);
                            if (current === delta.start) slices.insertAt = [run,i];
                            current++;
                            slices.endAt = [run,i + 1];
                        });
                    });
                    var at = slices.insertAt || slices.endAt;
                    if (!at) fail('UNSUPPORTED_REFERENCE_TEXT');
                    for (var i = slices.length - 1; i >= 0; i--) slices[i][0].wk(slices[i][1], 1, true);
                    at[0].Uj(delta.after.slice(delta.start, delta.replacementEnd).join(''), at[1]);
                }
                function applyReference(op) {
                    var native = doc.Document, state = references(), target = referenceTarget(op), p, raw, after, id;
                    if (doc.IsTrackRevisions()) fail('REFERENCE_TRACKING_UNSUPPORTED');
                    if (target.length) {
                        var entry = state[target[0]].find(function (item) { return item.value.id === target[1]; });
                        if (!entry) fail('CONFLICT');
                        p = entry.paragraph; raw = entry.raw; id = entry.value.id;
                    } else p = anchor(op, op.cellParagraphId ? cellParagraph(op.cellParagraphId) : null);
                    if (op.op === 'add_hyperlink' || op.op === 'edit_hyperlink') {
                        if (op.bookmarkName && !native.vv.FX(op.bookmarkName)) fail('BOOKMARK_NOT_FOUND');
                        if (op.op === 'add_hyperlink') {
                            if (state.hyperlinks.some(function (item) { return item.paragraph.Ia === p.Ia &&
                                    item.value.location.start < op.end && item.value.location.end > op.start; })) fail('HYPERLINK_OVERLAP');
                            referenceRange(p, op.start, op.end);
                            raw = p.Ia.Fz(new window.Asc.WJa(op.url ? { qa:op.url } : { Dq:op.bookmarkName }));
                            id = raw.Ya;
                        } else {
                            if (op.text !== undefined && op.text !== entry.value.text) replaceInline(raw.aa, entry.value.text, op.text);
                            if (op.url || op.bookmarkName) {
                                raw.yC(op.url || '');
                                raw.ysa(op.bookmarkName || '');
                            }
                        }
                        target = ['hyperlinks', id];
                    } else if (op.op === 'remove_hyperlink') {
                        var parent = raw.Lk(), index = raw.cFa(parent), contents = raw.aa.slice();
                        parent.wk(index, 1);
                        contents.forEach(function (run, i) { parent.Ce(index + i, run); });
                    } else if (op.op === 'add_bookmark') {
                        if (native.vv.FX(op.bookmarkName)) fail('BOOKMARK_EXISTS');
                        referenceRange(p, op.start ?? 0, op.end ?? text(p).length);
                        native.EDb(op.bookmarkName);
                        target = ['bookmarks', op.bookmarkName];
                    } else if (op.op === 'delete_bookmark') native.kqe(op.bookmarkName);
                    else if (op.op === 'insert_cross_reference') {
                        var name = op.bookmarkName, heading;
                        if (name) {
                            if (!native.vv.FX(name)) fail('BOOKMARK_NOT_FOUND');
                        } else {
                            heading = doc.GetElement(op.headingParagraph);
                            if (heading?.GetClassType() !== 'paragraph' || text(heading) !== op.headingText || !window.editor.asc_GetAllHeadingParagraphs().includes(heading.Ia)) fail('CONFLICT');
                        }
                        referencePoint(p, op.offset);
                        if (heading) name = heading.Ia.jAd();
                        var mode = { text:window.Asc.jW.Text, page:window.Asc.jW.PageNum, above_below:window.Asc.jW.AboveBelow }[op.referenceKind];
                        native.aed(name, mode, true, false);
                        after = references().crossReferences.find(function (item) { return !state.crossReferences.some(function (old) { return old.value.id === item.value.id; }); });
                        if (!after) fail('REFERENCE_WRITE_FAILED');
                        target = ['crossReferences', after.value.id];
                    } else if (op.op === 'insert_note') {
                        referencePoint(p, op.offset);
                        if (op.noteKind === 'footnote') native.Jnb();
                        else native.EGb();
                        var note = (op.noteKind === 'footnote' ? native.Xd.lg : native.rd.hg);
                        var paragraph = note.aa[0], run = Api.CreateRun();
                        // The UI inserts a spacer for interactive typing. The supplied note text already owns its spacing.
                        paragraph.wk(1, 1);
                        run.AddText(op.text);
                        paragraph.Ce(1, run.qf);
                        target = ['notes', note.Te()];
                    } else if (op.op === 'edit_note') {
                        var paragraphs = raw.af.aa, lines = op.text.split(String.fromCharCode(10));
                        if (lines.length !== paragraphs.length) fail('UNSUPPORTED_NOTE_STRUCTURE');
                        var before = entry.value.text.split(String.fromCharCode(10));
                        paragraphs.forEach(function (para, i) {
                            if (before[i] !== lines[i]) replaceInline(para.aa, before[i], lines[i]);
                        });
                    } else raw.qf.wk(raw.qf.aa.indexOf(raw), 1, true);
                    native.kd();
                    native.ph();
                    after = references()[target[0]].find(function (item) { return item.value.id === target[1]; });
                    var deleted = ['remove_hyperlink', 'delete_bookmark', 'delete_note'].includes(op.op);
                    if (deleted === !!after) fail('REFERENCE_WRITE_FAILED');
                    if (deleted) return deletion(target[0], target[1]);
                    var proof = after.value;
                    // Match referenceId in the final document.notes for the number after layout.
                    if (target[0] === 'notes') delete proof.number;
                    return { referenceId:target[1], referenceProof:proof };
                }
                function controlState(control) {
                    var pr = control.fa;
                    var type = pr.em ? 'checkbox' : pr.Date ? 'date' : pr.HD ? 'comboBox' : pr.hP ? 'dropDown'
                        : pr.Text ? 'plainText' : pr.mN || pr.uJ || pr.mR || control.LTa?.() ? 'unsupported' : 'richText';
                    var inline = control.GX() === window.Asc.c_oAscSdtLevelType.Inline;
                    var display = inline ? observedRun(control).tn(true, false, { Ze:false, cya:true })
                        : control.aa.aa.filter(item => item.ao()).map(item => text(wrapParagraph(item))).join(String.fromCharCode(10));
                    var items = (pr.HD || pr.hP)?.PK.map(item => ({ text:item.Q7, value:item.qa }));
                    var value = pr.li ? null : type === 'checkbox' ? pr.em.fq : type === 'date' ? pr.Date.Eda : display;
                    var state = { tag:pr.IB || '', title:pr.gF || '', type:type, value:value, display:display,
                        lock:['contentLocked','bothLocked','controlLocked','unlocked'][pr.cg ?? 3],
                        placeholder:pr.li ? control.ksb() : undefined, showingPlaceholder:!!pr.li, items:items, dateFormat:pr.Date?.lca };
                    var path = control.$n();
                    return { id:control.Te(), ...state, body:path[0]?.Ba === doc.Document, path:path.map(part => part.nd), expected:fingerprint(JSON.stringify([control.Te(),state])) };
                }
                function controlTarget(op) {
                    var control = doc.Document.hv().find(item => item.Te() === op.controlId);
                    if (!control) fail('CONFLICT');
                    if (control.GX() !== window.Asc.c_oAscSdtLevelType.Inline) fail('CONTROL_SCOPE_UNSUPPORTED');
                    var owner = control.mg(), path = owner.$n();
                    if (path[0]?.Ba !== doc.Document || !owner.aa.includes(control) || path.some(part => part.Ba.GX))
                        fail('CONTROL_SCOPE_UNSUPPORTED');
                    return control;
                }
                function checkControlValue(type, value, items) {
                    if (type === 'unsupported') fail('CONTROL_TYPE_UNSUPPORTED');
                    if (type === 'checkbox' ? typeof value !== 'boolean' : typeof value !== 'string') fail('INVALID_CONTROL_VALUE');
                    if (type === 'dropDown' && !items.includes(value)) fail('INVALID_CONTROL_VALUE');
                    if (type === 'date') {
                        var date = new Date(value + 'T00:00:00Z');
                        if (!/^[0-9]{4}-[0-9]{2}-[0-9]{2}$/.test(value) || !Number.isFinite(+date) || date.toISOString().slice(0,10) !== value)
                            fail('INVALID_CONTROL_VALUE');
                    }
                }
                function setControlValue(control, state, value) {
                    if (state.type === 'checkbox') {
                        if (state.value !== value) control.ePb(value);
                    } else if (state.type === 'date') {
                        var datePr = control.fa.Date.La(); datePr.BOe(value + 'T00:00:00Z'); control.QAc(datePr);
                    } else if (state.items?.some(item => item.value === value)) control.sob(value);
                    else if (!value) control.j8(false);
                    else {
                        var run = control.Oga()?.fa?.La() || control.fa.ib.La();
                        control.d3b();
                        control.oY(false);
                        control.aa[0].py(run);
                        control.aa[0].Uj(value);
                    }
                }
                function applyControl(op, p) {
                    var native = doc.Document, control;
                    if (op.op === 'insert_content_control') {
                        if (p.Ia.hv().length) fail('CONTROL_NESTING_UNSUPPORTED');
                        if (op.value !== undefined) checkControlValue(op.controlType, op.value, op.items);
                        var at = op.offset ?? 0;
                        if (op.end !== undefined && !['plainText','richText'].includes(op.controlType)) fail('INVALID_CONTROL_RANGE');
                        if (op.end !== undefined) referenceRange(p, at, op.end, 'INVALID_CONTROL_RANGE');
                        else referencePoint(p, at, 'INVALID_CONTROL_RANGE');
                        control = p.Ia.HB(window.Asc.c_oAscSdtLevelType.Inline);
                        if (!control) fail('INVALID_CONTROL_RANGE');
                        if (op.title !== undefined) control.kia(op.title);
                        if (op.tag !== undefined) control.nia(op.tag);
                        if (op.controlType === 'plainText') control.ztd(true);
                        if (op.controlType === 'dropDown' || op.controlType === 'comboBox') {
                            var list = new AscCommon.v4g();
                            op.items.forEach(item => list.J6a(item, item));
                            if (op.controlType === 'dropDown') control.PAd(list);
                            else control.sGc(list);
                        }
                        if (op.controlType === 'date') {
                            var date = new AscCommon.w4g();
                            date.zOe(op.dateFormat);
                            control.QAc(date);
                            control.j8(false);
                        }
                        if (op.controlType === 'checkbox') control.PAc(new AscCommon.u4g());
                        if (op.placeholder !== undefined) control.vob(op.placeholder);
                    } else {
                        control = controlTarget(op);
                        var state = controlState(control);
                        if (op.op === 'delete_content_control') {
                            if (state.lock === 'bothLocked' || state.lock === 'controlLocked') fail('CONTROL_WRAPPER_LOCKED');
                            if (!op.keepContents && state.lock === 'contentLocked') fail('CONTROL_CONTENT_LOCKED');
                            if (op.keepContents) {
                                if (state.showingPlaceholder && state.lock === 'contentLocked') fail('CONTROL_CONTENT_LOCKED');
                                if (state.showingPlaceholder) control.hR();
                                control.owa();
                            } else {
                                var raw = control.mg();
                                raw.Gl(raw.aa.indexOf(control), 1);
                            }
                            native.kd(true);
                            return deletion('contentControls', op.controlId);
                        }
                        if (state.lock === 'contentLocked' || state.lock === 'bothLocked') fail('CONTROL_CONTENT_LOCKED');
                        checkControlValue(state.type, op.value, state.items?.map(item => item.value));
                    }
                    if (op.value !== undefined) setControlValue(control, state || controlState(control), op.value);
                    native.Cc(); native.kd(true);
                    var current = controlState(control);
                    return { controlId:current.id, controlExpected:current.expected };
                }
                function read(bodyRange) {
                    var body = [];
                    var count = doc.GetElementsCount();
                    var bounds = bodyRange ? bodyRange.split(':').map(Number) : [0, count];
                    for (var i = bounds[0]; i < Math.min(count, bounds[1]); i++) {
                        var element = doc.GetElement(i);
                        var state = tocState(element, i) || observeElement(element, i);
                        if (state.type === 'paragraph') {
                            var finalText = text(element, true);
                            if (finalText !== state.text) state.finalText = finalText;
                        }
                        body.push(state);
                    }
                    var section = doc.GetFinalSection();
                    var styles = { paragraph: [], table: [], run: [] }, styleDefinitions = [];
                    // GetStyle falls back to Normal; enumerate existing definitions before resolving names.
                    Object.keys(doc.Document.gg.cf).forEach(function (id) {
                        var name = doc.Document.gg.cf[id].Fa, style = doc.GetStyle(name), type = style.GetType();
                        if (styles[type] && !styles[type].includes(name)) {
                            styles[type].push(name);
                            if (type !== 'table') styleDefinitions.push(readStyle(doc.Document.gg.cf[id]));
                        }
                    });
                    var sections = sectionRead();
                    var layout = sections.length === 1 ? { ...sections[0], supported:true } : { supported:false };
                    var referenceState = references();
                    Object.keys(referenceState).forEach(function (key) { referenceState[key] = referenceState[key].map(function (entry) { return entry.value; }); });
                    var images = bodyImages().map(imageState), shapes = bodyShapes().map(readShape);
                    return { ...referenceState, elements: body, full:!bodyRange, images: images, header: sectionText(section, 'header'), footer: sectionText(section, 'footer'), pageLayout: layout, sections:sections, evenAndOddHeaders:doc.Document.docsysEvenAndOddHeaders(), watermarkExpected:watermarkExpected(), shapes:shapes, stylesExpected:stylesExpected(),
                        styles: styles, styleDefinitions: styleDefinitions, contentControls:doc.Document.hv().filter(control => !control.LTa?.()).map(controlState), comments: comments(), fonts: Object.keys(AscFonts.Xxb).sort(),
                        trackChanges:trackChanges(), revisions:revisionList(revisionEntries()),
                        coordinateUnit: 'body element index; text offsets are UTF-16; indents/spacings are twips; font size is pt',
                        formatAdapter: 'OnlyOffice 7.0.1 build 37', untrustedContent: true };
                }
                // Native clipboard fragments retain runs, drawings, fields and paragraph properties.
                function imagesIn(element) {
                    if (element.GetClassType() === 'paragraph') return element.GetAllImages();
                    var images = [];
                    if (element.GetClassType() === 'table') for (var r = 0; r < element.GetRowsCount(); r++) {
                        var row = element.GetRow(r);
                        for (var c = 0; c < row.GetCellsCount(); c++) {
                            var content = row.GetCell(c).GetContent();
                            for (var i = 0; i < content.GetElementsCount(); i++) images = images.concat(imagesIn(content.GetElement(i)));
                        }
                    }
                    return images;
                }
                function canonicalStyles(element, serialize) {
                    var styles = doc.Document.gg, changed = [], aliases = [];
                    var ids = {}, defaultCharacter = styles.ob.px;
                    Object.keys(styles.cf).forEach(function (id) {
                        var style = styles.cf[id];
                        ids[id] = 'docsys-signature:' + style.ea + ':' + style.Fa;
                    });
                    function set(object, key, value) {
                        if (!object || object[key] === value) return;
                        changed.push([object, key, object[key]]); object[key] = value;
                    }
                    function properties(value) {
                        if (!value) return;
                        // Word serializes a selected strike mode without the redundant false opposite mode.
                        if (value.Lh !== undefined && value.Gj === false) set(value, 'Gj', undefined);
                        if (value.Gj === true && value.Lh === false) set(value, 'Lh', undefined);
                        if (value.Hl !== undefined && value.Hn === false) set(value, 'Hn', undefined);
                        if (value.Hn === true && value.Hl === false) set(value, 'Hl', undefined);
                        if (value.hb && !(value.hb.fill?.color?.color instanceof AscFormat.hla)) {
                            set(value, 'va', value.hgf()); set(value, 'hb', undefined);
                        }
                        if (value.Jl != null) set(value, 'Jl', ids[value.Jl]);
                        if (value.Xm != null) set(value, 'Xm', value.Xm === defaultCharacter ? undefined : ids[value.Xm]);
                    }
                    function visit(value) {
                        if (value.GetClassType() === 'paragraph') {
                            properties(value.Ia.fa); properties(value.Ia.ib.qa);
                            var emptyRuns = [];
                            for (var i = 0; i < value.GetElementsCount(); i++) {
                                var candidate = value.GetElement(i);
                                if (candidate.GetClassType() === 'run' && candidate.qf.aa.length === 0) emptyRuns.push(candidate.qf);
                            }
                            if (emptyRuns.length) set(value.Ia, 'aa', value.Ia.aa.filter(function (item) { return !emptyRuns.includes(item); }));
                            var endRun = value.Ia.aa[value.Ia.aa.length - 1];
                            if (endRun.fa) set(endRun, 'fa', new endRun.fa.constructor());
                            function visitInline(items) {
                                items.forEach(function (item) {
                                    if (item instanceof AscCommonWord.dia) {
                                        properties(item.fa);
                                        // PAGE and NUMPAGES serialize a cache that changes with pagination.
                                        if (item.aa.some(field => field.ea === 23 || field.ea === 67)) {
                                            set(item, 'aa', item.aa.map(function (field) {
                                                if (field.ea === 23) return Object.assign(Object.create(field), { String:'1' });
                                                if (field.ea === 67) return Object.assign(Object.create(field), { iga:1 });
                                                return field;
                                            }));
                                        }
                                        item.aa.forEach(function (entry) {
                                            if (entry.ea === 57 || entry.ea === 73) entry.af.aa.forEach(function (para) { visit(wrapParagraph(para)); });
                                        });
                                    } else if (Array.isArray(item.aa)) {
                                        if (item.GX?.() === window.Asc.c_oAscSdtLevelType.Inline) {
                                            // DOCX drops empty runs inside placeholder controls on reopen.
                                            set(item, 'aa', item.aa.filter(run => !(run instanceof AscCommonWord.dia) || run.aa.length));
                                        }
                                        visitInline(item.aa);
                                    }
                                });
                            }
                            visitInline(value.Ia.aa);
                            value.GetAllShapes().forEach(function (shape) {
                                var content = shape.GetDocContent();
                                for (var i = 0; content && i < content.GetElementsCount(); i++) visit(content.GetElement(i));
                            });
                        } else if (value.GetClassType() === 'table') {
                            set(value.Table, 'aA', ids[value.Table.aA]);
                            for (var r = 0; r < value.GetRowsCount(); r++) {
                                var row = value.GetRow(r);
                                // Column edits materialize zero omitted columns that the converter drops.
                                if (row.Ra.fa.ol === 0 && !row.Ra.fa.Cs) set(row.Ra.fa, 'ol', undefined);
                                if (row.Ra.fa.ht === 0 && !row.Ra.fa.bs) set(row.Ra.fa, 'ht', undefined);
                                for (var c = 0; c < row.GetCellsCount(); c++) {
                                    var cell = row.GetCell(c);
                                    // Column edits can write an explicit span of one; DOCX omits it on reopen.
                                    if (cell.Kb.fa.Il === 1) set(cell.Kb.fa, 'Il', undefined);
                                    var content = cell.GetContent();
                                    for (var i = 0; i < content.GetElementsCount(); i++) visit(content.GetElement(i));
                                }
                            }
                        }
                    }
                    try {
                        Object.keys(ids).forEach(function (id) {
                            var style = styles.cf[id], alias = ids[id];
                            if (styles.cf[alias] && styles.cf[alias] !== style) fail('UNSUPPORTED_CONTENT');
                            styles.cf[alias] = style; aliases.push(alias);
                            ['vz', 'Ql', 'XE'].forEach(function (key) { if (style[key] != null) set(style, key, ids[style[key]]); });
                            properties(style.ib); properties(style.Fb);
                        });
                        ['Ia', 'px', 'Ze', 'Table'].forEach(function (key) { if (styles.ob[key] != null) set(styles.ob, key, ids[styles.ob[key]]); });
                        // Numbering levels can link back to paragraph styles whose runtime IDs change on reopen.
                        var numbering = doc.Document.Nr();
                        Object.keys(numbering.XV).forEach(function (id) {
                            numbering.XV[id].nc.forEach(function (level) { properties(level); properties(level.Fb); properties(level.ib); });
                        });
                        Object.keys(numbering.Sh).forEach(function (id) {
                            numbering.Sh[id].QK.forEach(function (override) {
                                var level = override && override.OFa;
                                if (level) { properties(level); properties(level.Fb); properties(level.ib); }
                            });
                        });
                        visit(element);
                        imagesIn(element).forEach(function (image) {
                            if (image.fg.mU) set(image.fg.mU, 'id', 0);
                            if (image.Image.Fw?.sY) set(image.Image.Fw.sY, 'id', 0);
                        });
                        return serialize(element);
                    } finally {
                        for (var i = changed.length - 1; i >= 0; i--) changed[i][0][changed[i][1]] = changed[i][2];
                        aliases.forEach(function (alias) { delete styles.cf[alias]; });
                    }
                }
                function fragment(element) {
                    var toc = tocState(element);
                    if (toc) return { id:toc.id, type:toc.type, signature:fingerprint(JSON.stringify([toc.instruction, toc.text])) };
                    var marks = [];
                    function serialize(value) {
                        var writer = new AscCommonWord.Vk(doc.Document);
                        writer.rFd();
                        // Comment package IDs
                        // depend on every other thread and are reassigned after reopening.
                        writer.er.nSb.Jja = null;
                        if (value.GetClassType() === 'paragraph') {
                            var raw = value.Ia, section = raw.se;
                            var drawings = value.GetAllShapes();
                            var watermarks = drawings.filter(watermarkState);
                            if (watermarks.length) {
                                marks = watermarks.map(function (shape) {
                                    var mark = watermarkState(shape);
                                    delete mark.id; delete mark.expected;
                                    var content = shape.GetDocContent().GetElement(0), geometry = drawingLayout(shape.fg);
                                    var run = content.Ia.aa.find(item => item.aa?.length && (item.fa.Tg || item.fa.hb));
                                    return { ...mark, size:Math.round(run.fa.Pb * 2) / 2, positionH:geometry.positionH, positionV:geometry.positionV };
                                });
                            }
                            var shapes = drawings.filter(shape => !watermarks.includes(shape)).map(function (shape) {
                                var drawing = shape.fg, native = shape.tE;
                                var original = { id:drawing.mU.id, geometry:native.la.kb };
                                // The converter renumbers docPr ids and rounds native transforms.
                                drawing.mU.id = 0;
                                var transform = Object.assign(Object.create(original.geometry), original.geometry);
                                transform.ab = drawing.AUb(); transform.bb = drawing.BUb();
                                native.la.kb = transform;
                                return function () { drawing.mU.id = original.id; native.la.kb = original.geometry; };
                            });
                            var runs = raw.aa;
                            if (watermarks.length) raw.aa = runs.flatMap(function (run) {
                                if (!(run instanceof AscCommonWord.dia)) return [run];
                                var items = run.aa.filter(item => !watermarks.some(shape => shape.fg === item));
                                return items.length ? [Object.assign(Object.create(run), {aa:items})] : [];
                            });
                            raw.se = undefined;
                            try { writer.nLb(raw, true); }
                            finally { raw.aa = runs; raw.se = section; shapes.forEach(function (restore) { restore(); }); }
                        }
                        else if (value.GetClassType() === 'table') {
                            var tableStyle = value.Table.aA;
                            try {
                                if (tableStyle != null && !doc.Document.gg.cf[tableStyle]) value.Table.aA = undefined;
                                writer.oLb(value.Table);
                            } finally { value.Table.aA = tableStyle; }
                        }
                        else fail('UNSUPPORTED_CONTENT');
                        // The converter can leave optional style links without a definition.
                        Object.keys(writer.er.SRa).forEach(function (id) {
                            if (!doc.Document.gg.cf[id]) delete writer.er.SRa[id];
                        });
                        writer.mFd(); return writer.eYa();
                    }
                    var images = imagesIn(element), signatureBinary;
                    if (images.length) {
                        var sources = images.map(function (image) { return image.Image.zo.qj; });
                        try {
                            images.forEach(function (image, index) {
                                image.Image.zo.qj = 'https://docsys-signature.invalid/' + imageMedia(sources[index]).hash + '.png';
                            });
                            signatureBinary = canonicalStyles(element, serialize);
                        } finally { images.forEach(function (image, index) { image.Image.zo.qj = sources[index]; }); }
                    } else {
                        signatureBinary = canonicalStyles(element, serialize);
                    }
                    var payload = signatureBinary.slice(signatureBinary.indexOf(';', signatureBinary.indexOf(';', signatureBinary.indexOf(';') + 1) + 1) + 1);
                    var bytes = atob(payload), signature = '';
                    function uint32(pos) { return (bytes.charCodeAt(pos) | bytes.charCodeAt(pos + 1) << 8
                        | bytes.charCodeAt(pos + 2) << 16 | bytes.charCodeAt(pos + 3) << 24) >>> 0; }
                    for (var i = 0; i < bytes.charCodeAt(0); i++) {
                        var type = bytes.charCodeAt(1 + i * 5), offset = uint32(2 + i * 5);
                        if (type === 3 || type === 5 || type === 6 || type === 10 || type === 11) signature += type + ':' + btoa(bytes.slice(offset, offset + 4 + uint32(offset))) + ';';
                    }
                    return { id: element.GetClassType() === 'paragraph' ? element.Ia.Ya : element.Table.Ya,
                        signature: marks.length ? signature + fingerprint(JSON.stringify(marks)) : signature };
                }
                function snapshot(content, observed) {
                    var result = [];
                    for (var i = 0; content && i < content.GetElementsCount(); i++) {
                        var element = content.GetElement(i);
                        result.push(fragment(element));
                        if (observed) observed.push(changeObservation(element, i));
                    }
                    return result;
                }
                function contentFor(kind, create) {
                    if (kind === 'body') return doc;
                    var section = doc.GetFinalSection();
                    if (!create && !(kind === 'header' ? section.Bs.Ru : section.Bs.xw)) return null;
                    return kind === 'header' ? section.GetHeader('default', create) : section.GetFooter('default', create);
                }
                function preview(value) {
                    var chars = Array.from(value);
                    return chars.length > 240 ? chars.slice(0, 240).join('') + '…（预览已截断）' : value;
                }
                function editorEpoch() {
                    return window.docsysAIWordEpoch || (window.docsysAIWordEpoch = Asc.scope.requestId);
                }
                function nativeId(element) { return element.Ia?.Ya || element.Table?.Ya; }
                function groupFor(kind) { return { body:'正文', header:'页眉', footer:'页脚', pageLayout:'页面设置' }[kind]; }
                function positionLabel(kind, type, index) {
                    return groupFor(kind) + ' · 第 ' + (index + 1) + (type === 'table' ? ' 个表格对象' : ' 个内容块（段落）');
                }
                function selectionIdentity(element) {
                    var type = element.GetClassType();
                    return type === 'paragraph' ? fingerprint(JSON.stringify([type, text(element)]))
                        : type === 'table' ? fingerprint(JSON.stringify([type, tableRows(element)])) : null;
                }
                function locationAnchor(kind, content, index, start, end) {
                    var element = content.GetElement(index);
                    var value = { type:'word-location', epoch:editorEpoch(), section:kind, object:element.GetClassType(),
                        id:nativeId(element), index:index, identity:selectionIdentity(element),
                        start:start, end:end };
                    value.context = locationContext(content, index, value.identity);
                    // Record ambiguity in the source as well as checking it when reopening.
                    value.reopen = matchingLocations(content, value).length === 1;
                    return value;
                }
                function locationContext(content, index, identity) {
                    return [index ? selectionIdentity(content.GetElement(index - 1)) : null, identity,
                        index + 1 < content.GetElementsCount() ? selectionIdentity(content.GetElement(index + 1)) : null];
                }
                function matchingLocations(content, value) {
                    var candidates = [];
                    for (var i = 0; i < content.GetElementsCount(); i++) {
                        var candidate = content.GetElement(i);
                        if (candidate.GetClassType() !== value.object || selectionIdentity(candidate) !== value.identity) continue;
                        if (JSON.stringify(locationContext(content, i, value.identity)) === JSON.stringify(value.context)) candidates.push(i);
                    }
                    return candidates;
                }
                // Cell paragraphs are located by table text, cell path and paragraph text in
                // another editor, and by paragraph ID in the editor that captured them.
                function resolveCell(value, stale) {
                    if (value.object !== 'paragraph' || !Number.isInteger(value.table) || !Number.isInteger(value.index)
                            || !Array.isArray(value.cells) || !value.cells.length || !value.id || !value.identity
                            || value.cells.some(function (step) { return !step || !Number.isInteger(step.row) || !Number.isInteger(step.col); }))
                        fail(stale);
                    var element = doc.GetElement(value.table), table = element, cell, paragraph, index = value.index;
                    if (element?.GetClassType() !== 'table') fail(stale);
                    for (var i = 0; i < value.cells.length; i++) {
                        var step = value.cells[i], row = table.GetRow(step.row);
                        cell = row?.GetCell(step.col);
                        if (!cell || cell.Kb.jm() === 2) fail(stale);
                        if (i + 1 < value.cells.length) {
                            // Every step but the last names a nested table inside its cell.
                            table = Number.isInteger(step.table) ? cell.GetContent().GetElement(step.table) : null;
                            if (table?.GetClassType() !== 'table') fail(stale);
                        }
                    }
                    if (value.epoch === editorEpoch()) {
                        var found = cellParagraph(value.id, true);
                        if (!found) fail(stale);
                        paragraph = found.paragraph;
                        index = found.index;
                    } else {
                        var identity;
                        try { identity = selectionIdentity(element); } catch (error) { fail(stale); }
                        if (!value.reopen || identity !== value.tableIdentity) fail(stale);
                        paragraph = cell.GetContent().GetElement(index);
                    }
                    if (paragraph?.GetClassType() !== 'paragraph' || selectionIdentity(paragraph) !== value.identity) fail(stale);
                    return { index:index, element:paragraph };
                }
                function resolveLocation(value, stale) {
                    if (value?.type === 'word-location' && value.section === 'table-cell') return resolveCell(value, stale);
                    if (value?.type !== 'word-location' || !['body', 'header', 'footer'].includes(value.section)
                            || !['paragraph', 'table'].includes(value.object) || !value.id || !value.identity) fail(stale);
                    var content = contentFor(value.section, false);
                    if (!content) fail(stale);
                    if (value.epoch !== editorEpoch()) {
                        if (!value.reopen) fail(stale);
                        var candidates = matchingLocations(content, value);
                        if (candidates.length !== 1 || candidates[0] !== value.index) fail(stale);
                        return { index:value.index, element:content.GetElement(value.index) };
                    }
                    for (var i = 0; i < content.GetElementsCount(); i++) {
                        var candidate = content.GetElement(i);
                        if (nativeId(candidate) !== value.id) continue;
                        if (candidate.GetClassType() !== value.object || selectionIdentity(candidate) !== value.identity) fail(stale);
                        return { index:i, element:candidate };
                    }
                    fail(stale);
                }
                // Native selection paths point to a run and an offset in its items, including spaces.
                // Only map plain runs; fields, links and drawings can share a text offset with another object.
                function plainRuns(p) {
                    var runs = [], value = '', mark = false;
                    for (var i = 0; i < p.Ia.aa.length; i++) {
                        var raw = p.Ia.aa[i];
                        if (!(raw instanceof AscCommonWord.dia)) return null;
                        var offsets = [value.length];
                        for (var j = 0; j < raw.aa.length; j++) {
                            var item = raw.aa[j];
                            if (mark) return null;
                            if (item.ea === AscCommonWord.cof.prototype.ea || item.ea === AscCommonWord.bof.prototype.ea)
                                value += String.fromCodePoint(item.qa);
                            else if (item.ea === 21) value += String.fromCharCode(9); // Native tab.
                            else if (item.ea === 4) mark = true; // Terminal paragraph mark is not text.
                            else return null;
                            if (!mark) offsets.push(value.length);
                        }
                        // The SDK anchors a selection end that passes the paragraph mark at
                        // the mark run's after-last-item index. Give that position the
                        // paragraph's text end so dragging past a line end stays capturable.
                        runs.push({ raw:raw, offsets:mark ? offsets.concat([value.length]) : offsets });
                    }
                    return value === text(p) ? { runs:runs, text:value } : null;
                }
                function textBoundary(value, at) {
                    if (!Number.isInteger(at) || at < 0 || at > value.length) return false;
                    var char = value.charCodeAt(at);
                    return !(char >= 0xDC00 && char <= 0xDFFF);
                }
                function textRange(p, value, start, end, code) {
                    if (!textBoundary(value, start) || !textBoundary(value, end) || start >= end) fail(code);
                    var range = p.GetRange(Array.from(value.slice(0, start)).length, Array.from(value.slice(0, end)).length - 1);
                    if (range.GetText() !== value.slice(start, end)) fail(code);
                    return range;
                }
                // Native selection paths point to a run and an offset in its items, including spaces.
                // A body paragraph is [Document, Paragraph, Run]; each table nesting level adds
                // [Table, Row, CellContent] between the document and the paragraph.
                function selectionPoint(path) {
                    var point = { body:path[0].nd, element:doc.GetElement(path[0].nd), path:path, level:-2 };
                    if (point.element?.GetClassType() === 'paragraph' && path.length === 3 && path[1].Ba === point.element.Ia) return point;
                    if (point.element?.GetClassType() !== 'table') fail('UNSUPPORTED_SELECTION');
                    var table = point.element, cells = [], level = 1;
                    for (;;) {
                        // The shortest path at this level is Table, Row, CellContent, Paragraph, Run.
                        if (path.length < level + 5 || path[level].Ba !== table.Table) fail('UNSUPPORTED_SELECTION');
                        var row = table.GetRow(path[level].nd), cell = row?.GetCell(path[level + 1].nd);
                        if (!cell || row.Ra !== path[level + 1].Ba || cell.GetContent().Document !== path[level + 2].Ba
                                || cell.Kb.jm() === 2) fail('UNSUPPORTED_SELECTION');
                        cells.push({ row:path[level].nd, col:path[level + 1].nd });
                        var item = cell.GetContent().GetElement(path[level + 2].nd);
                        if (path.length === level + 5) {
                            if (item?.GetClassType() !== 'paragraph' || item.Ia !== path[level + 3].Ba) fail('UNSUPPORTED_SELECTION');
                            return { body:point.body, element:point.element, table:table, cells:cells, cell:cell,
                                index:path[level + 2].nd, paragraph:item, path:path, level:level };
                        }
                        // Only a nested table continues the pattern; a block control does not.
                        if (item?.GetClassType() !== 'table') fail('UNSUPPORTED_SELECTION');
                        cells[cells.length - 1].table = path[level + 2].nd;
                        table = item;
                        level += 3;
                    }
                }
                function pathOffset(point, map) {
                    var entry = map.runs[point.path[point.level + 3].nd], run = point.path[point.level + 4];
                    if (entry?.raw !== run.Ba || entry.offsets[run.nd] === undefined) fail('UNSUPPORTED_SELECTION');
                    return entry.offsets[run.nd];
                }
                // The editor treats a cross-cell selection as the rectangle between the two cells:
                // the start cell from its anchor to the end, whole cells inside the rectangle, then
                // the end cell up to its anchor. Inside one cell it is the text between the anchors.
                function selectedTableRange(begin, finish) {
                    // GetElement returns a new wrapper on every call, so compare the native tables.
                    if (!begin.table || !finish.table || begin.table.Table !== finish.table.Table) fail('UNSUPPORTED_SELECTION');
                    var table = begin.table, depth = begin.cells.length - 1, outer = begin.cells.slice(0, depth);
                    var from = begin.cells[depth], to = finish.cells[depth], ranges = [], parts = [], cells = 0, identity;
                    try { identity = selectionIdentity(begin.element); } catch (error) { fail('UNSUPPORTED_SELECTION'); }
                    var bounds = [from, to].map(function (at) {
                        var entry = gridRow(table.GetRow(at.row))[at.col];
                        return entry && { column:entry.gridColumn, end:entry.gridColumn + entry.gridSpan - 1 };
                    });
                    if (bounds.some(function (bound) { return !bound; })) fail('UNSUPPORTED_SELECTION');
                    var left = Math.min(bounds[0].column, bounds[1].column), right = Math.max(bounds[0].end, bounds[1].end);
                    for (var r = Math.min(from.row, to.row); r <= Math.max(from.row, to.row); r++) {
                        var row = table.GetRow(r);
                        gridRow(row).forEach(function (entry, c) {
                            var starts = r === from.row && c === from.col, ends = r === to.row && c === to.col;
                            // The editor selects every cell whose grid columns meet the rectangle, so a
                            // merged cell counts as soon as one of its columns lies inside it.
                            if (entry.cell.jm() === 2 || entry.gridColumn > right || entry.gridColumn + entry.gridSpan - 1 < left) return;
                            var content = row.GetCell(c).GetContent(), count = content.GetElementsCount();
                            var low = 0, high = count - 1, first = null, last = null, opened = false;
                            if (starts && ends) { first = begin.index <= finish.index ? begin : finish; last = first === begin ? finish : begin; }
                            else if (starts) first = begin;
                            else if (ends) last = finish;
                            low = first ? first.index : low;
                            high = last ? last.index : high;
                            for (var i = low; i <= high; i++) {
                                var element = content.GetElement(i);
                                if (element?.GetClassType() !== 'paragraph') fail('UNSUPPORTED_SELECTION');
                                var map = plainRuns(element);
                                if (!map) fail('UNSUPPORTED_SELECTION');
                                var start = first && i === first.index ? pathOffset(first, map) : 0;
                                var end = last && i === last.index ? pathOffset(last, map) : map.text.length;
                                if (start > end) { var swap = start; start = end; end = swap; }
                                if (start === end) continue;
                                opened = true;
                                parts.push(map.text.slice(start, end));
                                // Another editor has different paragraph IDs: the table text, the cell
                                // path and the paragraph text together identify the same paragraph.
                                ranges.push({ type:'word-location', epoch:editorEpoch(), section:'table-cell', object:'paragraph',
                                    id:element.Ia.Ya, identity:selectionIdentity(element), start:start, end:end,
                                    table:begin.body, cells:outer.concat({ row:r, col:c }), index:i, tableIdentity:identity, reopen:true });
                                if (ranges.length > 128) fail('UNSUPPORTED_SELECTION');
                            }
                            if (opened) cells++;
                        });
                    }
                    if (!ranges.length) fail('NO_SELECTION');
                    return { label:'表格 · ' + (cells === 1 ? tablePlace(begin.element, begin.cells) + (ranges.length > 1 ? ' · ' + ranges.length + ' 段' : '')
                            : (outer.length ? tablePlace(begin.element, outer) + ' › 嵌套 ' : '') + cells + ' 格 ' + ranges.length + ' 段'),
                        preview:preview(parts.join(String.fromCharCode(10))),
                        anchor:ranges.length === 1 ? ranges[0] : { type:'word-ranges', ranges:ranges } };
                }
                // Names a cell path by row and grid column, e.g. "第 3 行第 2 格 › 嵌套 第 1 行第 1 格".
                // A merged cell counts by its grid column, which is where the user sees it.
                function tablePlace(table, cells) {
                    var place = '';
                    for (var i = 0; i < cells.length; i++) {
                        var step = cells[i], row = table.GetRow(step.row);
                        place += (i ? ' › 嵌套 ' : '') + '第 ' + (step.row + 1) + ' 行第 ' + (gridRow(row)[step.col].gridColumn + 1) + ' 格';
                        if (i + 1 < cells.length) table = row.GetCell(step.col).GetContent().GetElement(step.table);
                    }
                    return place;
                }
                function selectedRange() {
                    var native = doc.Document;
                    if (native.cc.dd.length && !native.cc.vj()) {
                        var drawings = native.cc.dd.map(function (shape) {
                            return { id:shape.Ya, type:shape.Yb() };
                        });
                        return { label:drawings.length === 1 ? '正文 · 选中对象' : '正文 · ' + drawings.length + ' 个对象',
                            preview:drawings.map(function (drawing) { return drawing.type === AscDFH.uT ? '［图片］' : '［对象］'; }).join(''),
                            anchor:{ type:'word-drawings', epoch:editorEpoch(), drawings:drawings } };
                    }
                    if (!native.FO()) fail('NO_SELECTION');
                    var state = native.jI(false), a = state.ta, b = state.sa;
                    if (native.aj !== native.$xa || state.Selection.vg !== 0 || !a.length || !b.length
                            || a[0].Ba !== native || b[0].Ba !== native) fail('UNSUPPORTED_SELECTION');
                    // Both ends of a table selection share the body index, so this swap
                    // keeps the selection's own start and end there.
                    if (a[0].nd > b[0].nd) { var first = a; a = b; b = first; }
                    var begin = selectionPoint(a), finish = selectionPoint(b);
                    if (begin.table || finish.table) return selectedTableRange(begin, finish);
                    var ranges = [], parts = [];
                    for (var index = a[0].nd; index <= b[0].nd; index++) {
                        var element = doc.GetElement(index);
                        if (element?.GetClassType() !== 'paragraph') fail('UNSUPPORTED_SELECTION');
                        var map = plainRuns(element);
                        if (!map) fail('UNSUPPORTED_SELECTION');
                        var start = index === a[0].nd ? pathOffset(begin, map) : 0;
                        var end = index === b[0].nd ? pathOffset(finish, map) : map.text.length;
                        if (start > end) { var swap = start; start = end; end = swap; }
                        if (start === end) continue;
                        parts.push(map.text.slice(start, end));
                        ranges.push(locationAnchor('body', doc, index, start, end));
                        if (ranges.length > 32) fail('UNSUPPORTED_SELECTION');
                    }
                    if (!ranges.length) fail('NO_SELECTION');
                    return { label:ranges.length === 1 ? positionLabel('body', 'paragraph', ranges[0].index)
                        : '正文 · ' + ranges.length + ' 个段落', preview:preview(parts.join(String.fromCharCode(10))),
                        anchor:ranges.length === 1 ? ranges[0] : { type:'word-ranges', ranges:ranges } };
                }
                function locate(value) {
                    if (value?.type === 'word-page-layout') {
                        if (pageLocation(pageState()).identity !== value.identity) fail('ANCHOR_EXPIRED');
                        window.editor.goToPage(0);
                    } else {
                        var element = resolveLocation(value, 'ANCHOR_EXPIRED').element;
                        if (value.start !== undefined || value.end !== undefined) {
                            if (element.GetClassType() !== 'paragraph') fail('ANCHOR_EXPIRED');
                            var map = plainRuns(element);
                            if (!map || textRange(element, map.text, value.start, value.end, 'ANCHOR_EXPIRED').Select() === false) fail('ANCHOR_EXPIRED');
                        } else if (element.Select() === false) fail('ANCHOR_EXPIRED');
                    }
                    return { located:true };
                }
                function changes(before, after, onPatch) {
                    var a = 0, b = 0;
                    function patch(endA, endB) {
                        if (onPatch) onPatch(a, endA, b, endB);
                        a = endA; b = endB;
                    }
                    while (a < before.length || b < after.length) {
                        if (a < before.length && b < after.length && before[a].id === after[b].id) {
                            if (before[a].signature !== after[b].signature) patch(a + 1, b + 1);
                            else { a++; b++; }
                        } else {
                            var nextA = before.length, nextB = after.length;
                            for (var i = a; i < before.length; i++) {
                                var found = after.findIndex(function (item, index) { return index >= b && item.id === before[i].id; });
                                if (found !== -1) { nextA = i; nextB = found; break; }
                            }
                            patch(nextA, nextB);
                        }
                    }
                }
                function pageLocation(state) {
                    return { type:'word-page-layout', identity:fingerprint(JSON.stringify([
                        state.width, state.height, state.orientation, state.left, state.top, state.right, state.bottom
                    ])) };
                }
                function pageDescription(state) {
                    function mm(value) { return Math.round(value * twip * 100) / 100; }
                    return '页面 ' + mm(state.width) + ' × ' + mm(state.height) + ' 毫米；左/上/右/下边距：'
                        + [state.left, state.top, state.right, state.bottom].map(mm).join(' / ') + ' 毫米';
                }
                function changeObservation(element, index) {
                    var toc = tocState(element);
                    if (toc) return { type:toc.type, text:toc.text, properties:{}, images:[] };
                    var type = element.GetClassType(), images = imagesIn(element).map(function (image) {
                        return { width:image.fg.AUb(), height:image.fg.BUb(), content:imageMedia(image.Image.zo.qj).hash };
                    });
                    if (type === 'paragraph') {
                        var p = paragraph(element, index), value = p.text;
                        delete p.id; delete p.index; delete p.text;
                        return { type:type, text:value, properties:p, images:images };
                    }
                    return { type:type, text:contentTextForReceipt(element), images:images, properties:{
                        style:doc.Document.gg.cf[element.Table.aA]?.Fa || null,
                        rows:element.GetRowsCount(), columns:element.GetRow(0)?.GetCellsCount(), look:tableLook(element),
                        grid:tableGrid(element), heights:tableRowHeights(element), cells:tableContent(element) } };
                }
                function contentTextForReceipt(table) {
                    return tableRows(table).map(function (row) { return row.join(' | '); }).join(String.fromCharCode(10));
                }
                function formatObservation(observation) {
                    function imageDescription(image) {
                        return Math.round(image.width * 100) / 100 + '×' + Math.round(image.height * 100) / 100 + '毫米 ' + image.content;
                    }
                    var p = observation.properties, details;
                    if (observation.type === 'table') {
                        details = { 表格样式:p.style, 行:p.rows, 列:p.columns, 表格样式选项:p.look, 网格:p.grid, 行高:p.heights,
                            单元格底纹:p.cells.map(function (row) { return row.map(function (cell) { return cell.shading; }); }) };
                    } else {
                        details = { 样式:p.style, 对齐:p.alignment, 缩进:[p.left,p.right,p.firstLine], 段落间距:[p.before,p.after,p.line,p.lineRule],
                            分页:[p.keepNext,p.keepLines,p.pageBreakBefore], 边框:p.borders, 底纹:p.fill, 制表位:p.tabs, 列表:p.list, 文字格式:p.runs.filter(function (run) { return run.text; }).map(function (run) {
                                return [run.start,run.end,run.directFormat];
                            }) };
                    }
                    details.图片 = observation.images.map(imageDescription);
                    return details;
                }
                function formatDifference(prior, current) {
                    var a = prior ? formatObservation(prior) : {}, b = current ? formatObservation(current) : {};
                    var before = {}, after = {};
                    Array.from(new Set(Object.keys(a).concat(Object.keys(b)))).forEach(function (key) {
                        if (JSON.stringify(a[key]) === JSON.stringify(b[key])) return;
                        before[key] = a[key] ?? null; after[key] = b[key] ?? null;
                    });
                    return [JSON.stringify(before), JSON.stringify(after)];
                }
                function describePatch(kind, content, old, now, a, endA, b, endB, oldFragments, newFragments) {
                    var before = old.slice(a, endA), after = now.slice(b, endB);
                    var result = [];
                    for (var i = 0; i < Math.max(before.length, after.length); i++) {
                        var prior = before[i], current = after[i], observed = current || prior;
                        var index = current ? b + i : a + i, start, end, oldText, newText;
                        if (prior && current && prior.type === 'paragraph' && current.type === 'paragraph' && prior.text !== current.text) {
                            var d = textDelta(prior.text, current.text);
                            oldText = d.before.slice(d.start, d.end).join('');
                            newText = d.after.slice(d.start, d.replacementEnd).join('');
                            if (newText && plainRuns(content.GetElement(index))) {
                                start = d.after.slice(0, d.start).join('').length;
                                end = start + newText.length;
                            }
                        } else {
                            oldText = prior?.text || ''; newText = current?.text || '';
                            if ((prior && current && oldText === newText) || (!oldText && !newText)) {
                                var formats = formatDifference(prior, current);
                                oldText = prior ? formats[0] : '';
                                newText = current ? formats[1] : '';
                                if (prior && current && oldText === newText) {
                                    oldText = '原内容格式指纹：' + fingerprint(oldFragments[a + i].signature, true);
                                    newText = '现内容格式指纹：' + fingerprint(newFragments[b + i].signature, true);
                                }
                            }
                        }
                        result.push({ group:groupFor(kind), label:positionLabel(kind, observed.type, index),
                            anchor:current ? locationAnchor(kind, content, index, start, end)
                                : { type:'word-deleted', section:kind, id:oldFragments[a + i].id, index:index },
                            before:preview(oldText), after:preview(newText) });
                    }
                    return result;
                }
                function equalLayout(a, b) {
                    if (a === b) return true;
                    if (!a || !b || typeof a !== 'object' || typeof b !== 'object') return false;
                    var keys = Object.keys(a);
                    return keys.length === Object.keys(b).length && keys.every(key => equalLayout(a[key], b[key]));
                }

                function anchor(op, cellTarget) {
                    var p = cellTarget ? cellTarget.paragraph : doc.GetElement(op.paragraph);
                    if (!p) fail('INVALID_PARAGRAPH');
                    if (p.GetClassType() !== 'paragraph') fail('TARGET_NOT_PARAGRAPH');
                    if (typeof op.expectedText !== 'string') fail('EXPECTED_TEXT_REQUIRED');
                    p.Select();
                    return p;
                }
                function setTextFormat(target, op) {
                    var changes = [];
                    if (op.strikethrough === 'double') changes.push(['SetStrikeout', false], ['SetDoubleStrikeout', true]);
                    if (op.strikethrough === 'single') changes.push(['SetStrikeout', true]);
                    if (op.strikethrough === 'none') changes.push(['SetStrikeout', false]);
                    if (op.capitalization === 'allCaps') changes.push(['SetSmallCaps', false], ['SetCaps', true]);
                    if (op.capitalization === 'smallCaps') changes.push(['SetSmallCaps', true]);
                    if (op.capitalization === 'none') changes.push(['SetSmallCaps', false]);
                    if (op.characterSpacing !== undefined) changes.push(['SetSpacing', Math.round(op.characterSpacing * 20) * mmPerPoint / 20]);
                    if (op.verticalAlign !== undefined) changes.push(['SetVertAlign', op.verticalAlign]);
                    changes.forEach(function (change) { if (target[change[0]](change[1]) === null) fail('CONFLICT'); });
                    ['bold', 'italic', 'underline'].forEach(function (key) {
                        if (op[key] !== undefined) {
                            if (typeof op[key] !== 'boolean') fail('INVALID_FORMAT');
                            var method = 'Set' + key[0].toUpperCase() + key.slice(1);
                            if (target[method](op[key]) === null) fail('CONFLICT');
                        }
                    });
                    if (op.size !== undefined) {
                        if (!(op.size >= 1 && op.size <= 400)) fail('INVALID_FONT_SIZE');
                        if (target.SetFontSize(op.size * (target.GetClassType() === 'paragraph' ? 2 : 1)) === null) fail('CONFLICT');
                    }
                    if (op.font !== undefined) {
                        if (typeof op.font !== 'string' || !op.font.trim()) fail('INVALID_FONT');
                        var applied = target.SetFontFamily(op.font);
                        if (applied === null) fail('CONFLICT');
                        if (!applied) fail('FONT_LOAD_FAILED');
                    }
                    ['color', 'highlight'].forEach(function (key) {
                        if (op[key] !== undefined) {
                            if (key === 'highlight' && op[key] === 'none') {
                                if (target.SetHighlight(0, 0, 0, true) === null) fail('CONFLICT');
                                return;
                            }
                            var color = rgb(op[key]);
                            if (target[key === 'color' ? 'SetColor' : 'SetHighlight'](color[0], color[1], color[2], false) === null) fail('CONFLICT');
                        }
                    });
                }
                function textDelta(original, value) {
                    var before = Array.from(original), after = Array.from(value), start = 0;
                    while (start < before.length && start < after.length && before[start] === after[start]) start++;
                    var end = before.length, replacementEnd = after.length;
                    while (end > start && replacementEnd > start && before[end - 1] === after[replacementEnd - 1]) {
                        end--; replacementEnd--;
                    }
                    return { start:start, end:end, replacementEnd:replacementEnd, before:before, after:after };
                }
                function writeParagraph(p, value) {
                    var delta = textDelta(text(p), value), before = delta.before, start = delta.start,
                        end = delta.end, replacementEnd = delta.replacementEnd;
                    if (start === before.length && start === replacementEnd) return;
                    var replacement = delta.after.slice(start, replacementEnd).join('');
                    if (doc.IsTrackRevisions()) {
                        editTrackedText(p, before.length, start, end, replacement);
                        return;
                    }
                    // Edit only the changed text range; rebuilding a paragraph deletes its bookmarks and links.
                    if (replacement) {
                        if (!before.length) p.AddText(replacement).SetTextPr(p.GetTextPr());
                        else {
                            var insertion = p.GetRange(start < before.length ? start : start - 1, start < before.length ? start : start - 1);
                            if (!insertion.AddText(replacement, start < before.length ? 'before' : 'after')) fail('CONFLICT');
                        }
                    }
                    if (end > start) {
                        var offset = replacementEnd - start;
                        var removal = p.GetRange(start + offset, end + offset - 1);
                        if (removal.GetText() !== before.slice(start, end).join('')) fail('UNSUPPORTED_RANGE_CONTENT');
                        if (!removal.Delete()) fail('CONFLICT');
                    }
                    p.Select();
                }
                function editTrackedText(p, length, start, end, replacement) {
                    var native = doc.Document;
                    if (end > start) p.GetRange(start, end - 1).Select();
                    else if (!length) {
                        p.Select();
                        native.Lu(false, false);
                    }
                    else {
                        var boundary = p.GetRange(start < length ? start : start - 1, start < length ? start : start - 1);
                        boundary.Select();
                        if (start < length) native.Lu(false, false); else native.kr(false, false);
                    }
                    if (replacement) native.Uj(replacement);
                    else native.Vf(1, true, false, false, false);
                }
                function wordStories() {
                    var entries = [], seen = new Set();
                    function visit(content, story, path, part) {
                        for (var i = 0; i < content.GetElementsCount(); i++) {
                            var element = content.GetElement(i), address = path.concat(i);
                            if (element.GetClassType() === 'paragraph') entries.push({ paragraph:element,
                                location:{ ...story, path:address }, part:part });
                            else if (element.GetClassType() === 'table') {
                                for (var r = 0; r < element.GetRowsCount(); r++) {
                                    var row = element.GetRow(r);
                                    for (var c = 0; c < row.GetCellsCount(); c++) {
                                        var cell = row.GetCell(c);
                                        if (cell.Kb.jm() !== 2) visit(cell.GetContent(), story, address.concat(r,c), part);
                                    }
                                }
                            } else if (element.GetClassType() === 'blockLvlSdt') visit(element.GetContent(), story, address, part);
                        }
                    }
                    visit(doc, { region:'body' }, [], null);
                    doc.GetSections().forEach(function (section, index) {
                        for (var region of ['header','footer']) for (var variant of ['default','title','even']) {
                            var content = headerFooter(section, region, variant);
                            if (!content || seen.has(content.Document)) continue;
                            seen.add(content.Document);
                            var story = { region:region, section:index, sectionId:section.Bs.Ya, variant:variant };
                            visit(content, story, [], section.Bs[regionKeys[region][variant]]);
                        }
                    });
                    references().notes.forEach(function (entry, noteIndex) {
                        var note = entry.raw.af;
                        if (seen.has(note)) return;
                        seen.add(note);
                        note.aa.forEach(function (raw, i) {
                            if (raw.ao()) entries.push({ paragraph:wrapParagraph(raw), part:note, location:{ region:entry.value.kind,
                                noteId:entry.value.id, number:entry.value.number, noteIndex:noteIndex, path:[i] } });
                        });
                    });
                    return entries;
                }
                function tokenize(paragraph) {
                    var tokens = [], fieldDepth = 0, visible = '', groups = [], group = [];
                    function split() { if (group.length) groups.push(group); group = []; }
                    function walk(items) {
                        for (var run of items) {
                            if (run instanceof AscCommonWord.dia) {
                                if (run.Fm() === 1) continue;
                                run.aa.forEach(function (item, offset) {
                                    if (item.ea === 69 && item.Mxa()) fieldDepth++;
                                    if (!fieldDepth && [1,2].includes(item.ea)) {
                                        var char = String.fromCodePoint(item.qa), token = { run:run, offset:offset, char:char, at:visible.length };
                                        tokens.push(token); group.push(token); visible += char;
                                    } else if (item.ea !== 4) { split(); visible += String.fromCharCode(0); }
                                    if (item.ea === 69 && item.Oma()) fieldDepth--;
                                });
                            } else if (run instanceof AscCommonWord.MU) {
                                split(); walk(run.aa); split();
                            } else if (Array.isArray(run.aa)) {
                                split(); visible += String.fromCharCode(0);
                            }
                        }
                    }
                    walk(paragraph.Ia.aa); split();
                    return { groups:groups, text:visible, tokens:tokens };
                }
                function findWord(query, entries) {
                    var matches = [];
                    var literal = Array.from(query.text).map(c => '^$.*+?()[]{}|'.includes(c) || c.charCodeAt(0) === 92
                        ? String.fromCharCode(92) + c : c).join('');
                    var pattern = new RegExp(literal, query.matchCase ? 'gu' : 'giu');
                    // Word boundaries use Unicode letters, marks, numbers and connector punctuation.
                    var word = new RegExp('[' + ['L','M','N','Pc'].map(category => String.fromCharCode(92) + 'p{' + category + '}').join('') + ']', 'u');
                    for (var entry of entries) {
                        var state = tokenize(entry.paragraph);
                        for (var group of state.groups) {
                            var value = group.map(t => t.char).join(''), base = group[0].at;
                            for (var hit of value.matchAll(pattern)) {
                                var start = base + hit.index, end = start + hit[0].length;
                                if (query.wholeWord && (word.test(Array.from(state.text.slice(0, start)).pop() || '')
                                        || word.test(Array.from(state.text.slice(end))[0] || ''))) continue;
                                var tokens = group.filter(t => t.at >= start && t.at < end);
                                var location = { ...entry.location, paragraphId:entry.paragraph.Ia.Ya, start:start, end:end };
                                matches.push({ entry:entry, tokens:tokens, value:{ id:location.paragraphId + ':' + start,
                                    location:location, text:hit[0], context:preview(text(entry.paragraph, true)) } });
                            }
                        }
                    }
                    var expected = fingerprint(JSON.stringify([query.text, !!query.matchCase, !!query.wholeWord,
                        matches.map(m => [m.value.id, m.value.text, m.value.context,
                            m.tokens.map(t => [t.run.Fm(), styleProperties(t.run.fa)])])]));
                    return { matches:matches, result:{ matches:matches.slice(0, 1000).map(m => m.value), expected:expected,
                        totalMatches:matches.length, truncated:matches.length > 1000, untrustedContent:true } };
                }
                function replaceWordTokens(tokens, replacement) {
                    var first = tokens[0], tracked = doc.IsTrackRevisions();
                    if (!tracked) {
                        // Insert at the first matched character to inherit its direct run formatting.
                        for (var token of tokens.slice().reverse()) token.run.wk(token.offset, 1, true);
                        first.run.Uj(replacement, first.offset);
                        return;
                    }
                    // The SDK's replace-all splits its end run before selecting and crashes with tracking on.
                    // Split the actual matched runs and mark them as native insertions/deletions instead.
                    var spans = [];
                    for (var token of tokens) {
                        var last = spans.at(-1);
                        if (last && last.run === token.run) last.end = token.offset + 1;
                        else spans.push({ run:token.run, start:token.offset, end:token.offset + 1 });
                    }
                    for (var span of spans.reverse()) {
                        var run = span.run, parent = run.Lk(), index = run.cFa(parent);
                        if (span.end < run.aa.length) run.sF(span.end, parent, index);
                        var changed = span.start ? run.sF(span.start, parent, index) : run;
                        if (span.run === first.run && replacement) {
                            var added = changed.sF(0, parent, changed.cFa(parent));
                            changed.Uj(replacement, 0);
                            changed.po(2);
                            changed = added;
                        }
                        if (changed.Fm() === 2) changed.wk(0, changed.aa.length, true);
                        else changed.po(1);
                    }
                }
                function selectedWordMatches(op) {
                    var found = findWord(op.find, wordStories());
                    var matches = op.matchIds ? found.matches.filter(m => op.matchIds.includes(m.value.id)) : found.matches;
                    if (op.matchIds && matches.length !== op.matchIds.length) fail('FIND_MATCH_NOT_FOUND');
                    if (matches.length > 1000) fail('REPLACE_TOO_LARGE');
                    return matches;
                }
                function replaceWordMatches(op) {
                    var matches = selectedWordMatches(op), edited = matches.filter(m => m.value.text !== op.replacement);
                    var regions = new Map(), affected = new Set();
                    for (var match of edited.slice().reverse()) {
                        var entry = match.entry, location = entry.location;
                        if (location.section !== undefined) {
                            if (!regions.has(entry.part)) regions.set(entry.part, []);
                            regions.get(entry.part).push(match);
                        } else replaceWordTokens(match.tokens, op.replacement);
                        affected.add(entry);
                    }
                    for (var group of regions.values()) {
                        var {section, region, variant} = group[0].entry.location;
                        changeRegion(section, region, variant, false, function () {
                            group.forEach(m => replaceWordTokens(m.tokens, op.replacement));
                        });
                    }
                    doc.Document.kd(true);
                    var wordMatches = Array.from(affected, entry => ({ location:{ ...entry.location, paragraphId:entry.paragraph.Ia.Ya }, text:text(entry.paragraph, true) }));
                    if (edited.length) structureChanges.push({ group:'全文替换', label:'替换 ' + edited.length + ' 处',
                        before:preview(op.find.text), after:preview(op.replacement) });
                    return { matchedCount:matches.length, replacedCount:edited.length, wordMatches:wordMatches };
                }
                function replacementMatches(original, find) {
                    var matches = [], from = 0, found;
                    while ((found = original.indexOf(find, from)) !== -1) {
                        matches.push(found);
                        from = found + find.length;
                    }
                    return matches;
                }
                function formatRange(op, value) {
                    if (op.find === undefined) return op;
                    var start = value.indexOf(op.find);
                    if (start === -1) fail('TEXT_NOT_FOUND');
                    if (value.indexOf(op.find, start + 1) !== -1) fail('TEXT_NOT_UNIQUE');
                    return Object.assign({}, op, { start:start, end:start + op.find.length });
                }
                function scopedBatch() {
                    if (!Array.isArray(request.targets) || !request.targets.length || request.targets.length > 8) fail('INVALID_SCOPE');
                    if (!Array.isArray(request.ops) || !request.ops.length || request.ops.length > 50) fail('INVALID_OPS');
                    var targets = request.targets.flatMap(function (value) {
                        return value?.type === 'word-ranges' && Array.isArray(value.ranges) ? value.ranges : [value];
                    }).map(function (value) {
                        if (value?.type === 'word-location' && value.section === 'table-cell') {
                            // A cell selection addresses its paragraph by table and cell, not by body index.
                            var found = resolveCell(value, 'SCOPE_TARGET_EXPIRED'), cellMap = plainRuns(found.element);
                            if (!cellMap || !textBoundary(cellMap.text, value.start) || !textBoundary(cellMap.text, value.end) || value.start >= value.end)
                                fail('SCOPE_UNSUPPORTED_TARGET');
                            return { paragraph:found.element.Ia, start:value.start, end:value.end };
                        }
                        if (value?.section !== 'body' || value.object !== 'paragraph') fail('SCOPE_UNSUPPORTED_TARGET');
                        // The HUMAN and AI participants have distinct native IDs. Cross-editor edits
                        // require unique matching content and neighbours at the original body index.
                        var info = resolveLocation(value, 'SCOPE_TARGET_EXPIRED'), map = plainRuns(info.element);
                        if (!map || !textBoundary(map.text, value.start) || !textBoundary(map.text, value.end) || value.start >= value.end)
                            fail('SCOPE_UNSUPPORTED_TARGET');
                        return { index:info.index, start:value.start, end:value.end };
                    });
                    var edited = new Set();
                    return request.ops.flatMap(function (op) {
                        // A scoped task only changes existing text, in body paragraphs or in cells.
                        if (!['set_paragraph_text', 'replace_text', 'set_text_format'].includes(op.op)) fail('SCOPE_UNSUPPORTED_OPERATION');
                        // Resolving a missing cell paragraph reports a conflict, as unscoped cell edits do.
                        var cell = op.cellParagraphId ? cellParagraph(op.cellParagraphId) : null;
                        // A cell target has no body index, so an op without either would match it by accident.
                        if (!cell && !Number.isInteger(op.paragraph)) fail('SCOPE_VIOLATION');
                        var ranges = targets.filter(function (target) {
                            return cell ? target.paragraph === cell.paragraph.Ia : target.index === op.paragraph;
                        });
                        if (!ranges.length) fail('SCOPE_VIOLATION');
                        var key = cell ? cell.paragraph.Ia : op.paragraph;
                        if (edited.has(key)) fail('SCOPE_MULTIPLE_TEXT_EDITS');
                        var p = cell ? cell.paragraph : doc.GetElement(op.paragraph), original = text(p);
                        if (original !== op.expectedText || (op.expectedId && op.expectedId !== p.Ia.Ya)) fail('SCOPE_TARGET_EXPIRED');
                        function within(start, end) {
                            if (!textBoundary(original, start) || !textBoundary(original, end) || end < start
                                    || !ranges.some(function (range) { return start >= range.start && end <= range.end; })) fail('SCOPE_VIOLATION');
                            if (end > start) textRange(p, original, start, end, 'SCOPE_UNSUPPORTED_CONTENT');
                        }
                        function plainText(value) {
                            if (typeof value !== 'string' || Array.from(value).some(function (char) {
                                var code = char.codePointAt(0);
                                return (code < 32 && code !== 9) || (code >= 0xD800 && code <= 0xDFFF);
                            })) fail('SCOPE_UNSUPPORTED_CONTENT');
                        }
                        if (op.op === 'set_text_format') {
                            var span = formatRange(op, original);
                            if (span.start === span.end) fail('SCOPE_VIOLATION');
                            within(span.start, span.end);
                        }
                        if (op.op === 'set_paragraph_text') {
                            plainText(op.text);
                            var delta = textDelta(original, op.text);
                            if (op.text !== original) within(delta.before.slice(0, delta.start).join('').length, delta.before.slice(0, delta.end).join('').length);
                            edited.add(key);
                        }
                        if (op.op === 'replace_text') {
                            plainText(op.replace);
                            if (typeof op.find !== 'string' || !op.find) fail('SCOPE_UNSUPPORTED_CONTENT');
                            var matches = replacementMatches(original, op.find);
                            if (!matches.length) fail('TEXT_NOT_FOUND');
                            matches.forEach(function (start) { within(start, start + op.find.length); });
                            edited.add(key);
                        }
                        // An edit inside a table locks the table, as an unscoped cell edit does.
                        return cell ? tableLocks(cell.table) : [p.Ia];
                    });
                }
                function writeContent(content, value) {
                    for (var i = 0; i < content.GetElementsCount(); i++)
                        if (content.GetElement(i).GetClassType() !== 'paragraph') fail('UNSUPPORTED_CONTENT');
                    // Removing the last paragraph creates a required empty paragraph.
                    for (var i = content.GetElementsCount() - 1; i > 0; i--) content.RemoveElement(i);
                    var p = content.GetElement(0);
                    if (!p || p.GetClassType() !== 'paragraph') fail('UNSUPPORTED_CONTENT');
                    writeParagraph(p, value);
                }
                function newParagraph(op) {
                    if (typeof op.text !== 'string') fail('INVALID_TEXT');
                    var style;
                    if (op.style !== undefined) {
                        style = doc.GetStyle(op.style);
                        if (style.GetName() !== op.style || style.GetType() !== 'paragraph') fail('STYLE_NOT_FOUND');
                    }
                    var paragraph = Api.CreateParagraph();
                    paragraph.AddText(op.text);
                    if (style) paragraph.GetParaPr().SetStyle(style);
                    return paragraph;
                }
                function changeRegion(target, region, variant, isolate, mutate) {
                    var sections = doc.GetSections(), key = regionKeys[region][variant], setter = regionSetters[key];
                    var wrapper = sections[target], original = wrapper.Bs[key];
                    var shared = original ? sections.map((section, i) => section.Bs[key] === original ? i : -1).filter(i => i >= 0) : [target];
                    var targets = shared;
                    if (isolate && shared.length > 1) {
                        targets = [target];
                        // Preserve the existing linked run of sections after the edited section.
                        for (var i = target + 1; shared.includes(i); i++) targets.push(i);
                        var copy = original.La();
                        targets.forEach(i => sections[i].Bs[setter](copy));
                    }
                    var part = region === 'header' ? wrapper.GetHeader(variant, true) : wrapper.GetFooter(variant, true);
                    mutate(part);
                    return part;
                }
                function regionLiteral(p) {
                    return tokenize(p).groups.map(group => group.map(token => token.char).join('')).join('');
                }
                function regionTarget(op) {
                    var sections = doc.GetSections(), target = op.sectionId === undefined ? sections.length - 1
                        : sections.findIndex(section => section.Bs.Ya === op.sectionId);
                    if (target < 0) fail('SECTION_NOT_FOUND');
                    var region = op.op.slice(4), variant = op.variant || 'default', effective = null;
                    for (var i = target; i >= 0 && !effective; i--) effective = headerFooter(sections[i], region, variant);
                    return { sections:sections, target:target, region:region, variant:variant, effective:effective };
                }
                function setRegionText(op) {
                    var { sections, target, region, variant, effective } = regionTarget(op);
                    var p = effective?.GetElement(op.regionParagraph ?? 0);
                    if (op.regionParagraph === undefined && effective && effective.GetElementsCount() !== 1) fail('REGION_PARAGRAPH_REQUIRED');
                    if (p && p.GetClassType() !== 'paragraph' || !p && op.regionParagraph > 0) fail('REGION_PARAGRAPH_REQUIRED');
                    var before = p ? regionLiteral(p) : '';
                    var delta = textDelta(before, op.text), targetTokens = p ? tokenize(p).tokens.slice(delta.start, delta.end) : [];
                    if (targetTokens.some((token, i) => i && token.at !== targetTokens[i-1].at + targetTokens[i-1].char.length)) fail('REGION_COMPLEX_TEXT');
                    var current = headerFooter(sections[target], region, variant);
                    changeRegion(target, region, variant, true, function (part) {
                        if (effective && !current) {
                            for (var i = 0; i < effective.GetElementsCount(); i++) part.AddElement(i, effective.GetElement(i).Copy());
                            part.RemoveElement(effective.GetElementsCount());
                        }
                        var paragraph = part.GetElement(op.regionParagraph ?? 0), content = tokenize(paragraph);
                        if (before !== op.text) {
                            var replacement = delta.after.slice(delta.start, delta.replacementEnd).join('');
                            if (delta.start < delta.end) replaceWordTokens(content.tokens.slice(delta.start, delta.end), replacement);
                            else if (content.tokens.length) {
                                var adjacent = content.tokens[Math.min(delta.start, content.tokens.length - 1)];
                                if (delta.start === content.tokens.length) replacement = adjacent.char + replacement;
                                else replacement += adjacent.char;
                                replaceWordTokens([adjacent], replacement);
                            } else {
                                var run = paragraph.AddText(replacement);
                                if (doc.IsTrackRevisions()) run.qf.po(2);
                            }
                        }
                        if (variant === 'title') sections[target].SetTitlePage(true);
                    });
                    if (variant === 'even' && !doc.Document.docsysEvenAndOddHeaders()) {
                        doc.SetEvenAndOddHdrFtr(true);
                    }
                    doc.Document.kd(true);
                    return { sectionId:sections[target].Bs.Ya, variant:variant, regionParagraph:op.regionParagraph ?? 0 };
                }
                var sectionOps = ['insert_section_break','set_page_layout','set_page_numbers','set_watermark','remove_watermark'];
                var drawingOps = ['set_image_layout','insert_word_shape','set_word_shape','delete_word_shape'];
                function sectionTarget(op) {
                    var entries = sectionEntries();
                    var index = op.sectionId === undefined && entries.length === 1 ? 0
                        : entries.findIndex(function (entry) { return entry.section.Ya === op.sectionId; });
                    if (index < 0) fail('SECTION_NOT_FOUND');
                    return { entry:entries[index], wrapper:doc.GetSections()[index], index:index };
                }
                function applySection(op) {
                    if (op.op === 'insert_section_break') {
                        var p = doc.GetElement(op.paragraph);
                        var previous = doc.GetElement(op.paragraph - 1);
                        if (!previous || previous.GetClassType() !== 'paragraph' || previous.Ia.se) fail('INVALID_SECTION_BOUNDARY');
                        var source = sectionEntries().find(function (entry) { return entry.last >= op.paragraph; }).section;
                        var left = doc.CreateSection(previous);
                        left.Bs.La(source);
                        // La omits the distances in the SDK's native section copy.
                        left.Bs.gub(source.am.El); left.Bs.fub(source.am.eo);
                        source.gJ(breakTypes[op.breakType]);
                        var entries = sectionEntries();
                        var leftEntry = entries.find(entry => entry.section === left.Bs);
                        var right = entries.find(entry => entry.section === source);
                        doc.Document.kd(true);
                        return { sectionId:source.Ya, paragraphId:p.Ia.Ya, breakType:op.breakType, first:right.first,
                            sections:[leftEntry, right].map(entry => ({ id:entry.section.Ya, ...sectionBounds(entry) })) };
                    }
                    if (op.op.endsWith('_watermark')) {
                        var seen = new Set();
                        doc.GetSections().forEach(function (section, index) {
                            for (var variant of ['default','title','even']) {
                                var part = headerFooter(section, 'header', variant);
                                if (part && seen.has(part.Document)) continue;
                                var marks = headerShapes(part).filter(watermarkState);
                                if (op.op === 'remove_watermark' ? !marks.length :
                                        !part && variant !== 'default' && !(variant === 'title' && section.Bs.N_)) continue;
                                if (op.op === 'set_watermark' && marks.length && marks.every(shape => watermarkState(shape).text === op.text)) {
                                    seen.add(part.Document);
                                    continue;
                                }
                                var updated = changeRegion(index, 'header', variant, false, function (header) {
                                    if (op.op === 'remove_watermark') marks.forEach(shape => shape.Delete());
                                    else if (marks.length) marks.forEach(shape => writeParagraph(shape.GetDocContent().GetElement(0), op.text));
                                    else insertNativeWatermark(header, op.text);
                                });
                                seen.add(updated.Document);
                            }
                        });
                        doc.Document.Cc();
                        doc.Document.kd(true);
                        return op.op === 'remove_watermark' ? deletion('sections.watermarks', 'document') : { watermarkText:op.text };
                    }
                    var target = sectionTarget(op), raw = target.entry.section, before = pageState(raw);
                    if (op.op === 'set_page_numbers') {
                        var kind = op.region, part = headerFooter(target.wrapper, kind, 'default');
                        var existing = pageFields(part);
                        var requested = op.numberFormat === 'pageOfTotal' ? ['PAGE','NUMPAGES'] : [op.numberFormat === 'total' ? 'NUMPAGES' : 'PAGE'];
                        if (existing.length) {
                            if (existing.length !== 1 || existing[0].alignment !== 'center' || JSON.stringify(existing[0].fields) !== JSON.stringify(requested)
                                    || (op.numberFormat === 'pageOfTotal' ? existing[0].literals.join('') !== '第  页 共  页' : existing[0].literals.length)) fail('PAGE_NUMBERS_EXIST');
                            if (op.differentFirstPage === undefined || op.differentFirstPage === raw.N_)
                                return { sectionId:raw.Ya, fields:existing, titlePage:raw.N_ };
                            target.wrapper.SetTitlePage(op.differentFirstPage);
                            doc.Document.kd(true);
                            return { sectionId:raw.Ya, fields:existing, titlePage:raw.N_ };
                        }
                        part = changeRegion(target.index, kind, 'default', true, function (content) {
                            var p = Api.CreateParagraph();
                            p.SetJc('center');
                            if (op.numberFormat === 'pageOfTotal') p.AddText('第 ');
                            if (op.numberFormat === 'total') p.AddPagesCount(); else p.AddPageNumber();
                            if (op.numberFormat === 'pageOfTotal') { p.AddText(' 页 共 '); p.AddPagesCount(); p.AddText(' 页'); }
                            content.Push(p);
                            if (op.differentFirstPage !== undefined) target.wrapper.SetTitlePage(op.differentFirstPage);
                        });
                        doc.Document.kd(true);
                        return { sectionId:raw.Ya, fields:pageFields(part), titlePage:raw.N_ };
                    }
                    var next = { ...before };
                    ['width','height','left','top','right','bottom','columnCount','columnSpacing','columnSeparator','titlePage'].forEach(function (key) {
                        if (op[key] !== undefined) next[key] = op[key];
                    });
                    if (op.orientation && op.width === undefined && op.orientation !== before.orientation)
                        [next.width, next.height] = [next.height, next.width];
                    next.orientation = op.orientation || (next.width > next.height ? 'landscape' : 'portrait');
                    if ((next.width > next.height) !== (next.orientation === 'landscape') || next.width < 720 || next.height < 148
                            || next.left + next.right + (next.columnCount - 1) * next.columnSpacing >= next.width
                            || next.top + next.bottom >= next.height) fail('INVALID_PAGE_LAYOUT');
                    if (op.columnCount !== undefined || op.columnSpacing !== undefined) next.equalColumns = true;
                    restorePage(raw, next);
                    var after = pageState(raw);
                    structureChanges.push({ group:'页面设置', label:'第 ' + (target.index + 1) + ' 节',
                        before:pageDescription(before), after:pageDescription(after) });
                    if (after.titlePage && !raw.Su) {
                        var mark = headerShapes(headerFooter(target.wrapper, 'header', 'default')).map(watermarkState).find(Boolean);
                        if (mark) changeRegion(target.index, 'header', 'title', false, header => insertNativeWatermark(header, mark.text));
                    }
                    doc.Document.kd(true);
                    return { sectionId:raw.Ya, layout:after, sections:[{ id:raw.Ya, ...sectionBounds(target.entry) }] };
                }
                function insertNativeWatermark(header, value) {
                    // Use the SDK's own watermark drawing factory and attach it to this header.
                    var nativeAsc = window.Asc;
                    var description = new nativeAsc.Nnb();
                    description.MZ(nativeAsc.rta.Text);
                    description.Oqe(true);
                    description.dLa(value);
                    description.lfd(127);
                    var font = new nativeAsc.UCd();
                    font.Mqe(-1);
                    font.Lqe(new AscCommon.Q0b({ Fa:'Arial', Na:-1 }));
                    font.pCb(AscCommon.ixa(192, 192, 192));
                    description.Vqe(font);
                    var paragraph = header.GetElement(0);
                    if (paragraph.GetClassType() !== 'paragraph') {
                        paragraph = Api.CreateParagraph();
                        header.Push(paragraph);
                    }
                    doc.Document.cc.pSe(description).J3e(paragraph.Ia);
                }
                function watermarkExpected() {
                    var marks = new Map();
                    doc.GetSections().forEach(section => ['default','title','even'].forEach(variant => {
                        headerShapes(headerFooter(section, 'header', variant)).map(watermarkState).filter(Boolean)
                            .forEach(mark => marks.set(mark.id, mark.expected));
                    }));
                    return fingerprint(JSON.stringify(Array.from(marks.values()).sort()));
                }
                function bodyShapes() {
                    var shapes = [];
                    for (var index = 0; index < doc.GetElementsCount(); index++) {
                        var owner = doc.GetElement(index);
                        if (owner.GetClassType() !== 'paragraph') continue;
                        owner.GetAllShapes().forEach(function (shape) { shapes.push({ shape:shape, owner:owner, index:index }); });
                    }
                    return shapes;
                }
                function readShape(entry) {
                    var state = shapeState(entry.shape);
                    return { ...state, paragraph:entry.index, paragraphId:entry.owner.Ia.Ya,
                        expected:fingerprint(JSON.stringify(state)) };
                }
                function setDrawing(drawing, op, preserveRatio) {
                    if (op.wrap !== undefined) drawing.SetWrappingStyle(op.wrap === 'topBottom' ? 'topAndBottom' : op.wrap);
                    for (var position of [op.positionH, op.positionV]) if (position && ((position.align === undefined) === (position.offset === undefined))) fail('INVALID_DRAWING_LAYOUT');
                    if (op.positionH) {
                        var h = op.positionH;
                        if (h.align) drawing.SetHorAlign(h.relativeTo, h.align);
                        else drawing.SetHorPosition(h.relativeTo, Math.round(h.offset * emu));
                    }
                    if (op.positionV) {
                        var v = op.positionV;
                        if (v.align) drawing.SetVerAlign(v.relativeTo, v.align);
                        else drawing.SetVerPosition(v.relativeTo, Math.round(v.offset * emu));
                    }
                    if (op.width !== undefined || op.height !== undefined) {
                        var old = drawingLayout(drawing.fg);
                        drawing.SetSize(Math.round((op.width ?? old.width * (preserveRatio ? op.height / old.height : 1)) * emu),
                            Math.round((op.height ?? old.height * (preserveRatio ? op.width / old.width : 1)) * emu));
                    }
                }
                function resolveTarget(op, field, optional) {
                    var target, code;
                    if (field === 'imageId') {
                        target = bodyImages().find(item => item.image.Image.Ya === op.imageId);
                        code = 'IMAGE_NOT_FOUND';
                    } else if (field === 'shapeId') {
                        target = bodyShapes().find(item => item.shape.tE.Ya === op.shapeId);
                        code = 'WORD_SHAPE_NOT_FOUND';
                    } else {
                        var element = doc.GetElement(op.table);
                        target = element?.GetClassType() === 'table' ? element : null;
                        code = 'INVALID_TABLE';
                    }
                    if (!target && !optional) missingTarget(op, code);
                    return target;
                }
                function applyDrawing(op) {
                    if (op.op === 'set_image_layout') {
                        var entry = resolveTarget(op, 'imageId');
                        var state = imageState(entry);
                        if (!state.supported) fail('UNSUPPORTED_IMAGE_ANCHOR');
                        var wrap = op.wrap || state.wrap;
                        if (wrap === 'inline' && (op.positionH || op.positionV)) fail('INVALID_DRAWING_LAYOUT');
                        if (op.crop) {
                            var crop = { ...state.crop, ...op.crop };
                            if (crop.left + crop.right >= 100 || crop.top + crop.bottom >= 100) fail('INVALID_DRAWING_LAYOUT');
                            var fill = entry.image.Image.zo.mb();
                            fill.Vm = Object.assign(new AscFormat.iXa(), {qe:crop.left,t:crop.top,r:100-crop.right,b:100-crop.bottom});
                            entry.image.Image.U$(fill);
                        }
                        setDrawing(entry.image, op, true);
                        doc.Document.kd(true);
                        return { imageId:op.imageId, layout:imageState(entry) };
                    }
                    if (op.op === 'insert_word_shape') {
                        var p = doc.GetElement(op.paragraph);
                        var shape = Api.CreateShape(op.wordShape === 'textBox' ? 'rect' : op.wordShape,
                            Math.round(op.width * emu), Math.round(op.height * emu), op.wordShape === 'textBox' ? Api.CreateNoFill()
                                : Api.CreateSolidFill(Api.CreateRGBColor(220,235,255)));
                        setDrawing(shape, { wrap:'square', positionH:{relativeTo:'column',offset:op.x},
                            positionV:{relativeTo:'paragraph',offset:op.y} }, false);
                        p.AddDrawing(shape);
                        shape.fg.Fya(p.Ia);
                        shape.GetDocContent().GetElement(0).AddText(op.text).SetColor(31, 41, 55);
                        doc.Document.kd(true);
                        return { shapeId:shape.tE.Ya, layout:shapeState(shape) };
                    }
                    var entry = resolveTarget(op, 'shapeId');
                    if (op.op === 'delete_word_shape') entry.shape.Delete();
                    else setDrawing(entry.shape, op, false);
                    doc.Document.kd(true);
                    return op.op === 'delete_word_shape' ? deletion('shapes', op.shapeId) : { shapeId:op.shapeId, layout:shapeState(entry.shape) };
                }
                function apply(op, target) {
                    var p, pr;
                    if (op.op === 'set_content_control_value' || op.op === 'delete_content_control') return applyControl(op);
                    if (op.op === 'replace_matches') return replaceWordMatches(op);
                    if (sectionOps.includes(op.op)) return applySection(op);
                    if (drawingOps.includes(op.op)) return applyDrawing(op);
                    if (structuredOperation(op) || op.op === 'reply_comment' || styleOperation(op)) return applyStructure(op);
                    if (reviewOperation(op)) return applyReview(op, target);
                    if (referenceOperations.includes(op.op)) return applyReference(op);
                    if (op.op === 'delete_image' || op.op === 'replace_image') {
                        if (typeof op.imageId !== 'string' || !op.imageId) fail('INVALID_IMAGE_ID');
                        var imageEntry = resolveTarget(op, 'imageId');
                        var currentImage = imageState(imageEntry);
                        if (!currentImage.supported) fail('UNSUPPORTED_IMAGE_ANCHOR');
                        var targetImage = imageEntry.image;
                        if (op.op === 'replace_image') {
                            if (!new RegExp('^data:image/(png|jpeg);base64,[a-z0-9+/]+=*$', 'i').test(op.dataUrl || '')
                                    || (op.width === undefined) !== (op.height === undefined)
                                    || (op.width !== undefined && !(Number.isFinite(op.width) && Number.isFinite(op.height)
                                        && op.width > 0 && op.width <= 400 && op.height > 0 && op.height <= 600))) fail('INVALID_IMAGE');
                            imageMedia(op.dataUrl);
                            // Replace the native blip, preserving drawing identity, anchor, wrapping and crop.
                            var fill = targetImage.Image.zo.mb();
                            fill.qj = op.dataUrl;
                            targetImage.Image.U$(fill);
                            if (op.width !== undefined) targetImage.SetSize(Math.round(op.width * 36000), Math.round(op.height * 36000));
                        } else if (!targetImage.Delete()) fail('IMAGE_DELETE_NOT_APPLIED');
                        doc.Document.kd(true);
                        if (op.op === 'delete_image') return deletion('images', currentImage.imageId);
                        return { imageId:currentImage.imageId, drawingId:currentImage.drawingId,
                            contentHash:request.imageKeys[op.dataUrl].hash,
                            width: op.width === undefined ? currentImage.width : op.width,
                            height: op.height === undefined ? currentImage.height : op.height };
                    }
                    if (['insert_paragraph_after_table', 'delete_table', 'insert_table_row', 'delete_table_row', 'insert_table_column',
                            'delete_table_column', 'set_table_column_widths', 'merge_table_cells', 'split_table_cell', 'set_table_cell_format'].includes(op.op)) {
                        var targetTable = target.element;
                        if (op.op === 'insert_paragraph_after_table') {
                            var added = newParagraph(op);
                            doc.Document.Ef(op.table + 1, added.Ia, false);
                            added.Select();
                            doc.Document.kd(true);
                            return;
                        }
                        if (op.op === 'delete_table') {
                            undoHints.push({ kind:'deletedTable', native:targetTable.Table, id:targetTable.Table.Ya });
                            if (!targetTable.Delete()) fail('CONFLICT');
                            return deletion('elements', targetTable.Table.Ya);
                        }
                        if (op.op === 'set_table_cell_format') {
                            formatTableCells(targetTable, op);
                            undoHints.push({ kind:'cellFormat', native:targetTable.Table, row:op.row, col:op.col });
                            doc.Document.kd(true);
                            return { tableId:targetTable.Table.Ya, rowId:targetTable.GetRow(op.row).Ra.Ya };
                        }
                        if (op.op === 'merge_table_cells' || op.op === 'split_table_cell') {
                            var editedCell = op.op === 'merge_table_cells' ? mergeTableCells(targetTable, op) : splitTableCell(targetTable, op);
                            doc.Document.kd(true);
                            var current = tableGrid(targetTable).cells;
                            var first = current[op.row].find(function (entry) { return entry.id === editedCell.Kb.Ya; });
                            var pieces = [first];
                            if (op.op === 'split_table_cell') {
                                pieces = [];
                                var right = current[op.row][op.col + op.columns - 1].gridColumn;
                                for (var part = 0; part < op.rows; part++)
                                    pieces = pieces.concat(current[op.row + part * first.rowSpan].filter(function (entry) {
                                        return entry.rowSpan && first.gridColumn <= entry.gridColumn && entry.gridColumn <= right;
                                    }));
                            }
                            return { tableId:targetTable.Table.Ya, tableCells:pieces.map(function (entry) {
                                return { id:entry.id, gridSpan:entry.gridSpan, rowSpan:entry.rowSpan };
                            }) };
                        }
                        var grid = tableGrid(targetTable), columns = grid.columnWidths.length;
                        if (op.op === 'set_table_column_widths') {
                            if (!grid.rectangular) fail('MERGED_TABLE_UNSUPPORTED');
                            if (!Array.isArray(op.widths) || op.widths.length !== columns
                                    || op.widths.some(function (width) { return !Number.isFinite(width) || width < 120 || width > 31680; })) fail('INVALID_COLUMN_WIDTHS');
                            // Native grid setter records history; cell preferred widths must agree with it.
                            var widths = op.widths.map(function (width) { return width * 25.4 / 1440; });
                            targetTable.Table.rwa(0);
                            targetTable.Table.ria(1, widths.reduce(function (sum, width) { return sum + width; }, 0));
                            targetTable.Table.nna(widths);
                            for (var wr = 0; wr < targetTable.GetRowsCount(); wr++) for (var wc = 0; wc < columns; wc++)
                                targetTable.GetRow(wr).GetCell(wc).SetWidth('twips', op.widths[wc]);
                            undoHints.push({ kind:'columnWidths', native:targetTable.Table });
                            doc.Document.kd(true);
                            targetTable.Select();
                            return { tableId: targetTable.Table.Ya, rowCount: targetTable.GetRowsCount(),
                                columnCount: columns, columnWidths: tableGrid(targetTable).columnWidths };
                        }
                        if (op.op === 'insert_table_column' || op.op === 'delete_table_column') {
                            if (op.col >= columns) fail('INVALID_TABLE_COLUMN');
                            var insert = op.op === 'insert_table_column', boundary = op.col + (insert && op.position === 'after' ? 1 : 0);
                            var columnCell = null;
                            grid.cells.forEach(function (row, r) {
                                if (insert) {
                                    if (row.some(function (entry) { return entry.gridColumn < boundary && boundary < entry.gridColumn + entry.gridSpan; }))
                                        fail('MERGED_COLUMN_INSERT_INSIDE');
                                } else if (row.some(function (entry) {
                                    return entry.gridSpan > 1 && entry.gridColumn <= op.col && op.col < entry.gridColumn + entry.gridSpan;
                                })) fail('MERGED_COLUMN_DELETE_UNDER');
                                row.forEach(function (entry, c) {
                                    if (!columnCell && entry.rowSpan > 0 && (insert && op.position === 'after'
                                            ? entry.gridColumn + entry.gridSpan === boundary : entry.gridColumn === boundary)) columnCell = targetTable.GetCell(r,c);
                                });
                            });
                            if (!columnCell) fail('INVALID_TABLE_COLUMN');
                            if (insert) targetTable.AddColumn(columnCell, op.position === 'before');
                            else {
                                if (columns <= 1) fail('CANNOT_DELETE_LAST_COLUMN');
                                targetTable.RemoveColumn(columnCell);
                            }
                            var wanted = columns + (insert ? 1 : -1);
                            if (targetTable.Table.Ns.length !== wanted) fail('COLUMN_EDIT_NOT_APPLIED');
                            if (insert) undoHints.push({ kind:'insertedColumn', native:targetTable.Table,
                                col:op.col + (op.position === 'after' ? 1 : 0) });
                            targetTable.Select();
                            return { tableId:targetTable.Table.Ya, rowCount:targetTable.GetRowsCount(), columnCount:wanted,
                                ...(insert ? {} : deletion('elements.grid.columnWidths', op.col)) };
                        }
                        if (op.row >= targetTable.GetRowsCount()) fail('INVALID_TABLE_ROW');
                        if (op.op === 'insert_table_row') {
                            var before = op.position === 'before', rowIndex = op.row;
                            if (op.values) {
                                if (op.values.length !== columns) fail('INVALID_ROW_VALUES');
                                function writesIndependentRow(r, insertBefore) {
                                    return grid.cells[r]?.length === columns && grid.cells[r].every(function (entry, c) {
                                        return entry.gridSpan === 1 && (insertBefore ? entry.rowSpan !== 0 : grid.cells[r + 1]?.[c]?.verticalMerge !== 'continue');
                                    });
                                }
                                if (!writesIndependentRow(rowIndex, before)) {
                                    // An insertion boundary belongs to both adjacent rows. Use the
                                    // other row's native template if the requested side is merged.
                                    rowIndex += before ? -1 : 1;
                                    before = !before;
                                    if (!writesIndependentRow(rowIndex, before)) fail('ROW_VALUES_REQUIRE_UNMERGED_CELLS');
                                }
                            }
                            var addedRow = targetTable.AddRow(targetTable.GetRow(rowIndex).GetCell(0), before);
                            if (!addedRow) fail('CONFLICT');
                            // AddRow writes explicit restart on standalone cells as well as merge anchors.
                            var addedIndex = op.row + (op.position === 'after' ? 1 : 0);
                            gridRow(addedRow).forEach(function (entry) {
                                if (entry.cell.jm() !== 2 && targetTable.Table.Iw(addedIndex, entry.gridColumn, entry.gridSpan) === 1)
                                    entry.cell.UN(undefined);
                            });
                            if (op.values) op.values.forEach(function (value, c) { writeContent(addedRow.GetCell(c).GetContent(), value); });
                            undoHints.push({ kind:'insertedRow', native:targetTable.Table, row:addedIndex });
                            targetTable.Select();
                            return { tableId:targetTable.Table.Ya, rowId:addedRow.Ra.Ya, rowCount:targetTable.GetRowsCount(), columnCount:columns };
                        } else {
                            if (targetTable.GetRowsCount() <= 1) fail('CANNOT_DELETE_LAST_ROW');
                            var countBefore = targetTable.GetRowsCount(), row = targetTable.GetRow(op.row);
                            var removedRow = row.Ra.Ya;
                            targetTable.RemoveRow(row.GetCell(0));
                            if (targetTable.GetRowsCount() !== countBefore - 1) fail('ROW_DELETE_NOT_APPLIED');
                            targetTable.Select();
                            return { tableId:targetTable.Table.Ya, rowCount:targetTable.GetRowsCount(), columnCount:columns,
                                ...deletion('elements.rowIds', removedRow) };
                        }
                    }
                    if (op.op === 'set_table_format') {
                        var formattedTable = target.element;
                        var tableStyle;
                        if (op.style !== undefined) {
                            if (typeof op.style !== 'string' || !op.style.trim()) fail('STYLE_NOT_FOUND');
                            tableStyle = doc.GetStyle(op.style);
                            if (tableStyle.GetName() !== op.style || tableStyle.GetType() !== 'table') fail('STYLE_NOT_FOUND');
                        }
                        ['headerRow', 'bandedRows'].forEach(function (key) {
                            if (op[key] !== undefined && typeof op[key] !== 'boolean') fail('INVALID_FORMAT');
                        });
                        if (!tableStyle && op.headerRow === undefined && op.bandedRows === undefined) fail('INVALID_FORMAT');
                        // SetStyle passes true to wpa: existing direct table/cell formatting is retained.
                        if (tableStyle && doc.Document.gg.cf[formattedTable.Table.aA]?.Fa !== op.style && !formattedTable.SetStyle(tableStyle)) fail('STYLE_NOT_FOUND');
                        var look = tableLook(formattedTable);
                        if ((op.headerRow ?? look.headerRow) !== look.headerRow || (op.bandedRows ?? look.bandedRows) !== look.bandedRows) {
                            formattedTable.SetTableLook(look.firstColumn, op.headerRow === undefined ? look.headerRow : op.headerRow,
                                look.lastColumn, look.lastRow, op.bandedRows === undefined ? look.bandedRows : op.bandedRows, look.bandedColumns);
                        }
                        formattedTable.Select();
                        undoHints.push({ kind:'tableFormat', native:formattedTable.Table });
                        return { tableId:formattedTable.Table.Ya };
                    }
                    if (op.op === 'set_header' || op.op === 'set_footer') return setRegionText(op);
                    if (op.op === 'set_table_cell_text') {
                        var table = target.element;
                        var cell = tableCell(table, op.row, op.col);
                        if (typeof op.expectedText !== 'string') fail('EXPECTED_TEXT_REQUIRED');
                        writeContent(cell.GetContent(), op.text);
                        return { tableId:table.Table.Ya };
                    }
                    var cellTarget = op.cellParagraphId ? cellParagraph(op.cellParagraphId) : null;
                    p = anchor(op, cellTarget);
                    switch (op.op) {
                        case 'insert_content_control': return applyControl(op, p);
                        case 'insert_paragraph':
                            if (!['before', 'after'].includes(op.position)) fail('INVALID_POSITION');
                            var inserted = newParagraph(op);
                            var offset = op.position === 'after' ? 1 : 0;
                            if (cellTarget) {
                                cellTarget.cell.AddElement(cellTarget.index + offset, inserted);
                                doc.Document.kd(true);
                            } else doc.AddElement(op.paragraph + offset, inserted);
                            inserted.Select();
                            return { paragraphId:inserted.Ia.Ya };
                        case 'delete_paragraph':
                            if ((cellTarget ? cellTarget.cell.GetContent() : doc).GetElementsCount() === 1) fail('CANNOT_DELETE_LAST_PARAGRAPH');
                            if (doc.IsTrackRevisions()) {
                                doc.Document.Vf(1, true, false, false, false);
                                return;
                            }
                            if (!p.Delete()) fail('CONFLICT');
                            if (cellTarget) doc.Document.kd(true);
                            return deletion(op.cellParagraphId ? 'elements.cells.elements' : 'elements', p.Ia.Ya);
                        case 'set_paragraph_text':
                            writeParagraph(p, op.text);
                            if (doc.IsTrackRevisions()) return { paragraphId:p.Ia.Te(), trackedText:op.text };
                            return { paragraphId:p.Ia.Te() };
                        case 'replace_text':
                            if (typeof op.find !== 'string' || !op.find) fail('INVALID_FIND');
                            var original = text(p), matches = replacementMatches(original, op.find).map(function (start) {
                                return Array.from(original.slice(0, start)).length;
                            });
                            if (!matches.length) fail('TEXT_NOT_FOUND');
                            var findLength = Array.from(op.find).length, replacementLength = Array.from(op.replace).length;
                            var tracked = doc.IsTrackRevisions(), existing = tracked ? revisionList(revisionEntries()).items : [];
                            var delta = tracked ? textDelta(op.find, op.replace) : null;
                            for (var j = matches.length - 1; j >= 0; j--) {
                                var match = p.GetRange(matches[j], matches[j] + findLength - 1);
                                if (match.GetText() !== op.find) fail('UNSUPPORTED_RANGE_CONTENT');
                                if (tracked) {
                                    if (delta.start !== delta.end || delta.start !== delta.replacementEnd)
                                        editTrackedText(p, Array.from(original).length, matches[j] + delta.start,
                                            matches[j] + delta.end, delta.after.slice(delta.start, delta.replacementEnd).join(''));
                                    continue;
                                }
                                if (op.replace && !match.AddText(op.replace, 'before')) fail('CONFLICT');
                                // AddText expands the old range to include its insertion in this SDK.
                                var removal = p.GetRange(matches[j] + replacementLength, matches[j] + replacementLength + findLength - 1);
                                if (removal.GetText() !== op.find || !removal.Delete()) fail('CONFLICT');
                            }
                            if (tracked) return { paragraphId:p.Ia.Te(), trackedText:original.split(op.find).join(op.replace),
                                revisionIds:revisionList(revisionEntries()).items.filter(function (item) {
                                    return !existing.some(function (prior) { return prior.id === item.id; });
                                }).map(function (item) { return item.id; }) };
                            return;
                        case 'set_text_format':
                            op = formatRange(op, text(p));
                            var target = p;
                            if (op.start !== undefined || op.end !== undefined) {
                                if (!Number.isInteger(op.start) || !Number.isInteger(op.end) || op.start < 0 || op.end <= op.start || op.end > text(p).length) fail('INVALID_RANGE');
                                var value = text(p);
                                if ([op.start, op.end].some(function (offset) {
                                    return offset > 0 && offset < value.length && value.charCodeAt(offset) >= 0xDC00
                                        && value.charCodeAt(offset) <= 0xDFFF && value.charCodeAt(offset - 1) >= 0xD800
                                        && value.charCodeAt(offset - 1) <= 0xDBFF;
                                })) fail('INVALID_RANGE');
                                // A whole-cell paragraph range is equivalent to a paragraph selection.
                                // The range setter otherwise leaves an extra empty unformatted run in DOCX.
                                if (!op.cellParagraphId || op.start !== 0 || op.end !== value.length) {
                                    // The pinned SDK counts Unicode code points; the tool uses UTF-16 offsets.
                                    target = p.GetRange(Array.from(value.slice(0, op.start)).length, Array.from(value.slice(0, op.end)).length - 1);
                                    if (target.GetText() !== value.slice(op.start, op.end)) fail('UNSUPPORTED_RANGE_CONTENT');
                                    target.Select();
                                }
                            }
                            setTextFormat(target, characterProperties(p, op)); return { paragraphId:p.Ia.Te() };
                        case 'set_paragraph_format':
                            if (op.line !== undefined && !(op.line > 0 && op.line <= 10)) fail('INVALID_LINE');
                            var observedProperties = paragraphProperties(paragraph(p));
                            op = { ...op };
                            paragraphFields.forEach(function (field) {
                                if (sameReadValue(field, observedProperties[field], op[field]) && !(field === 'style' && op.heading !== undefined)) delete op[field];
                            });
                            ['keepNext', 'keepLines', 'pageBreakBefore'].forEach(function (key) {
                                if (op[key] !== undefined && typeof op[key] !== 'boolean') fail('INVALID_FORMAT');
                            });
                            var paragraphStyle;
                            if (op.style !== undefined) {
                                paragraphStyle = doc.GetStyle(op.style);
                                if (paragraphStyle.GetName() !== op.style || paragraphStyle.GetType() !== 'paragraph') fail('STYLE_NOT_FOUND');
                            }
                            pr = p.GetParaPr();
                            if (op.alignment !== undefined) {
                                if (!['left', 'right', 'center', 'both'].includes(op.alignment)) fail('INVALID_ALIGNMENT');
                                pr.SetJc(op.alignment);
                            }
                            [['left', 'SetIndLeft'], ['right', 'SetIndRight'], ['firstLine', 'SetIndFirstLine'],
                                ['before', 'SetSpacingBefore'], ['after', 'SetSpacingAfter']].forEach(function (pair) {
                                if (op[pair[0]] !== undefined) {
                                    if (!Number.isFinite(op[pair[0]])) fail('INVALID_SPACING');
                                    pr[pair[1]](op[pair[0]], false);
                                }
                            });
                            if (op.line !== undefined) pr.SetSpacingLine(Math.round(op.line * 240), 'auto');
                            if (op.heading !== undefined) {
                                if (!Number.isInteger(op.heading) || op.heading < 0 || op.heading > 6) fail('INVALID_HEADING');
                                pr.SetStyle(op.heading ? doc.GetStyle('Heading ' + op.heading) : doc.GetDefaultStyle('paragraph'));
                            }
                            if (paragraphStyle) pr.SetStyle(paragraphStyle);
                            setParagraphDecoration(pr, op);
                            [['keepNext', 'SetKeepNext'], ['keepLines', 'SetKeepLines'], ['pageBreakBefore', 'SetPageBreakBefore']].forEach(function (pair) {
                                if (op[pair[0]] !== undefined) pr[pair[1]](op[pair[0]]);
                            });
                            return { paragraphId:p.Ia.Te() };
                        case 'insert_table':
                            if (!['before', 'after'].includes(op.position) || !Array.isArray(op.rows) || !op.rows.length
                                    || op.rows.length > 100 || !Array.isArray(op.rows[0]) || !op.rows[0].length || op.rows[0].length > 20) fail('INVALID_TABLE');
                            var columns = op.rows[0].length;
                            if (op.rows.some(function (row) { return !Array.isArray(row) || row.length !== columns || row.some(function (value) { return typeof value !== 'string'; }); })) fail('INVALID_TABLE');
                            var newTable = Api.CreateTable(columns, op.rows.length);
                            for (var r = 0; r < op.rows.length; r++) for (var c = 0; c < columns; c++) writeContent(newTable.GetCell(r, c).GetContent(), op.rows[r][c]);
                            doc.AddElement(op.paragraph + (op.position === 'after' ? 1 : 0), newTable);
                            undoHints.push({ kind:'insertedTable', native:newTable.Table });
                            newTable.Select(); return { tableId:newTable.Table.Ya };
                        case 'insert_image':
                            if (!new RegExp('^data:image/(png|jpeg);base64,[a-z0-9+/]+=*$', 'i').test(op.dataUrl || '') || !(op.width > 0 && op.width <= 400 && op.height > 0 && op.height <= 600)) fail('INVALID_IMAGE');
                            var drawing = Api.CreateImage(op.dataUrl, Math.round(op.width * 36000), Math.round(op.height * 36000));
                            p.AddDrawing(drawing);
                            undoHints.push({ kind:'insertedImage', paragraph:p.Ia });
                            return { imageId:drawing.Image.Ya };
                        case 'set_list':
                            if (!['bullet', 'numbered', 'none'].includes(op.type)) fail('INVALID_LIST');
                            var level = op.level || 0;
                            if (!Number.isInteger(level) || level < 0 || level > 8) fail('INVALID_LIST_LEVEL');
                            if (op.type === 'none') {
                                var listPr = p.GetParaPr();
                                listPr.Fb.Tf = undefined;
                                listPr.Nm();
                                return;
                            }
                            var numbering = doc.CreateNumbering(op.type === 'numbered' ? 'numbered' : 'bullet');
                            p.GetParaPr().SetNumPr(numbering, level); return;
                        case 'insert_page_break': p.AddPageBreak(); return;
                        default: fail('UNKNOWN_OPERATION');
                    }
                }
                // ---- AI round undo ----
                // Each exec batch appends a machine-grade undo payload next to the display diff:
                // restores (per location, from the same before/after snapshots), inverses (structural
                // duals recorded while applying) and blockers (ops with no inverse in this build).
                // Anchors are captured from the AFTER state, so replaying batches newest-first makes
                // every anchor valid exactly when its batch is undone.
                var undoBlockerLabels = {
                    insert_section_break:'插入分节符', set_page_layout:'页面设置', set_page_numbers:'页码', set_watermark:'水印', remove_watermark:'水印',
                    set_header:'页眉', set_footer:'页脚', set_track_changes:'修订开关', accept_revision:'接受修订', reject_revision:'拒绝修订',
                    edit_comment:'编辑批注', delete_comment:'删除批注', resolve_comment:'批注状态', reply_comment:'回复批注',
                    create_style:'新建样式', set_style_format:'修改样式', insert_toc:'插入目录',
                    add_hyperlink:'插入超链接', edit_hyperlink:'修改超链接', remove_hyperlink:'删除超链接', add_bookmark:'插入书签',
                    delete_bookmark:'删除书签', insert_cross_reference:'交叉引用', insert_note:'脚注尾注', edit_note:'修改脚注尾注', delete_note:'删除脚注尾注',
                    insert_content_control:'内容控件', set_content_control_value:'内容控件取值', delete_content_control:'删除内容控件',
                    delete_image:'删除图片', replace_image:'替换图片', set_image_layout:'图片版式',
                    insert_word_shape:'插入图形', set_word_shape:'修改图形', delete_word_shape:'删除图形',
                    merge_table_cells:'合并单元格', split_table_cell:'拆分单元格', set_list:'列表格式', insert_page_break:'插入分页符'
                };
                function undoRunFormat(run) {
                    var value = {};
                    characterFields.forEach(function (field) {
                        var current = run.format[field];
                        if (current !== undefined && current !== null) value[field] = current;
                    });
                    return value;
                }
                function buildWordUndo(bodyBefore, hints, ops) {
                    var undo = { kind:'word-undo-v1', restores:[], inverses:[], blockers:[] };
                    ops.forEach(function (op) {
                        var label = undoBlockerLabels[op.op];
                        if (label) undo.blockers.push({ label:label });
                    });
                    hints.forEach(function (hint) {
                        if (hint.kind === 'addedComment')
                            undo.inverses.push({ kind:'deleteComment', commentId:hint.commentId, label:'删除新增批注' });
                    });
                    if (!bodyBefore) return undo;
                    // Body snapshots keep the receipt shape (paragraph state under .properties, and a
                    // table's .properties.rows is a count); observations inside cells use the full shape.
                    var before = bodyBefore.fragments, observed = bodyBefore.observations;
                    var afterObserved = [], after = snapshot(doc, afterObserved);
                    var hintTables = new Map();
                    hints.forEach(function (hint) {
                        if (!hint.native) return;
                        var list = hintTables.get(hint.native) || [];
                        list.push(hint); hintTables.set(hint.native, list);
                    });
                    function paragraphShape(observation) {
                        return observation.properties || observation;
                    }
                    function cellText(cell) {
                        return cell.elements.map(function (element) {
                            if (element.type === 'paragraph') return element.text;
                            if (element.type === 'table') return element.cells.map(function (row) {
                                return row.map(cellText).join(String.fromCharCode(9));
                            }).join(String.fromCharCode(10));
                            return '';
                        }).join(String.fromCharCode(10));
                    }
                    function tableShape(observation) {
                        var p = observation.properties;
                        return p && p.cells ? { style:p.style, look:p.look, grid:p.grid, heights:p.heights,
                            cells:p.cells, matrix:p.cells.map(function (row) { return row.map(cellText); }) }
                            : { style:observation.style, look:observation.look, grid:observation.grid,
                                heights:observation.rowHeights, cells:observation.cells, matrix:observation.rows };
                    }
                    function observedIdentity(observation) {
                        return fingerprint(JSON.stringify(observation.type === 'table'
                            ? ['table', tableShape(observation).matrix] : ['paragraph', observation.text]));
                    }
                    function paragraphRuns(shape) {
                        return (shape.runs || []).map(function (run) {
                            return { start:run.start, end:run.end, format:undoRunFormat(run) };
                        }).filter(function (run) { return Object.keys(run.format).length; });
                    }
                    function textLimit(prior, current, label) {
                        if (prior.text.length <= 65536 && current.text.length <= 65536) return false;
                        undo.blockers.push({ label:label + '（段落过长，未记录撤销数据）' });
                        return true;
                    }
                    function bodyRecord(prior, current, index) {
                        var element = doc.GetElement(index);
                        if (element?.GetClassType() !== 'paragraph') return;
                        var label = positionLabel('body', 'paragraph', index);
                        if (textLimit(prior, current, label)) return;
                        var identity = selectionIdentity(element);
                        var record = { kind:'restore', section:'body', object:'paragraph', epoch:editorEpoch(),
                            id:after[index].id, identity:identity, index:index,
                            context:locationContext(doc, index, identity),
                            afterText:current.text, beforeText:prior.text, locationKey:'p:' + after[index].id, label:label };
                        var priorShape = paragraphShape(prior), currentShape = paragraphShape(current);
                        if (JSON.stringify(paragraphProperties(priorShape)) !== JSON.stringify(paragraphProperties(currentShape)))
                            record.beforeProperties = paragraphProperties(priorShape);
                        if (JSON.stringify(paragraphRuns(priorShape)) !== JSON.stringify(paragraphRuns(currentShape))) {
                            var runs = paragraphRuns(priorShape);
                            if (runs.length > 512) record.degraded = '段落格式片段过多，字符格式未恢复';
                            else record.beforeRuns = runs;
                        }
                        var covered = hints.some(function (hint) { return hint.kind === 'insertedImage' && hint.paragraph === element.Ia; });
                        if (prior.images.length !== current.images.length && !covered) {
                            undo.blockers.push({ label:label + '（图片变化无法撤销）' });
                            return;
                        }
                        undo.restores.push(record);
                    }
                    function cellRecord(prior, current, position, path, liveCell, label) {
                        var live = liveCell.GetContent().GetElement(position);
                        if (live?.GetClassType() !== 'paragraph') return;
                        if (textLimit(prior, current, label)) return;
                        var record = { kind:'restore', section:'table-cell', object:'paragraph', epoch:editorEpoch(),
                            id:current.id, identity:selectionIdentity(live), table:path.table, cells:path.cells.slice(),
                            index:position, tableIdentity:path.tableIdentity, reopen:true,
                            afterText:current.text, beforeText:prior.text, locationKey:'c:' + current.id, label:label };
                        if (JSON.stringify(paragraphProperties(prior)) !== JSON.stringify(paragraphProperties(current)))
                            record.beforeProperties = paragraphProperties(prior);
                        if (JSON.stringify(paragraphRuns(prior)) !== JSON.stringify(paragraphRuns(current))) {
                            var runs = paragraphRuns(prior);
                            if (runs.length > 512) record.degraded = '段落格式片段过多，字符格式未恢复';
                            else record.beforeRuns = runs;
                        }
                        undo.restores.push(record);
                    }
                    function compareTable(prior, current, path, liveTable, label) {
                        var tableHints = hintTables.get(liveTable.Table) || [];
                        var priorShape = tableShape(prior), currentShape = tableShape(current);
                        var structural = JSON.stringify(priorShape.grid.cells) !== JSON.stringify(currentShape.grid.cells);
                        var covered = tableHints.some(function (hint) {
                            return ['insertedTable', 'insertedRow', 'insertedColumn', 'deletedTable'].includes(hint.kind);
                        });
                        if (structural && !covered) undo.blockers.push({ label:label + '（表格结构修改，未撤销）' });
                        var identity = selectionIdentity(liveTable);
                        tableHints.forEach(function (hint) {
                            if (hint.kind === 'columnWidths'
                                    && JSON.stringify(priorShape.grid.columnWidths) !== JSON.stringify(currentShape.grid.columnWidths))
                                undo.inverses.push({ kind:'columnWidths', table:{ identity:identity },
                                    widths:priorShape.grid.columnWidths, label:label + '（列宽）' });
                            if (hint.kind === 'tableFormat') {
                                var op = {};
                                if (priorShape.style && priorShape.style !== currentShape.style) op.style = priorShape.style;
                                if (priorShape.look?.headerRow !== currentShape.look?.headerRow) op.headerRow = priorShape.look.headerRow;
                                if (priorShape.look?.bandedRows !== currentShape.look?.bandedRows) op.bandedRows = priorShape.look.bandedRows;
                                if (Object.keys(op).length) undo.inverses.push(Object.assign({ kind:'tableFormat', table:{ identity:identity } },
                                    op, { label:label + '（表格样式）' }));
                            }
                            if (hint.kind === 'cellFormat') {
                                // A cell-scoped op restores cell values; a row-scoped op only row height.
                                var from = priorShape.cells[hint.row]?.[hint.col], to = currentShape.cells[hint.row]?.[hint.col];
                                var op = {};
                                if (from && to) {
                                    if (from.verticalAlignment && from.verticalAlignment !== to.verticalAlignment)
                                        op.verticalAlignment = from.verticalAlignment;
                                    if (JSON.stringify(from.shading?.direct) !== JSON.stringify(to.shading?.direct)
                                            && from.shading?.direct?.pattern === 'clear' && from.shading.direct.color && from.shading.direct.color !== 'auto')
                                        op.fill = from.shading.direct.color;
                                }
                                var fromHeight = priorShape.heights[hint.row], toHeight = currentShape.heights[hint.row];
                                if (JSON.stringify(fromHeight) !== JSON.stringify(toHeight) && fromHeight.rule !== 'auto' && fromHeight.rule !== 'unsupported')
                                    op.rowHeight = { rule:fromHeight.rule, mm:fromHeight.twips * 25.4 / 1440 };
                                if (Object.keys(op).length) undo.inverses.push(Object.assign({ kind:'cellFormat', table:{ identity:identity },
                                    row:hint.row, col:hint.col }, op, { label:label + '（单元格格式）' }));
                            }
                            if (hint.kind === 'insertedRow') undo.inverses.push({ kind:'deleteRow', table:{ identity:identity },
                                row:hint.row, rowCount:currentShape.cells.length, label:label + '（新增行）' });
                            if (hint.kind === 'insertedColumn') undo.inverses.push({ kind:'deleteColumn', table:{ identity:identity },
                                col:hint.col, columnCount:currentShape.grid.columnWidths.length, label:label + '（新增列）' });
                        });
                        for (var r = 0; r < Math.min(priorShape.cells.length, currentShape.cells.length); r++) {
                            for (var c = 0; c < Math.min(priorShape.cells[r].length, currentShape.cells[r].length); c++) {
                                compareCell(priorShape.cells[r][c], currentShape.cells[r][c], r, c,
                                    { table:path.table, cells:path.cells.concat({ row:r, col:c }),
                                        tableIdentity:path.tableIdentity, top:path.top },
                                    liveTable.GetRow(r).GetCell(c), label);
                            }
                        }
                    }
                    function compareCell(prior, current, row, col, path, liveCell, label) {
                        if (!liveCell || liveCell.Kb.jm() === 2) return;
                        var place = '表格 · ' + tablePlace(path.top, path.cells);
                        var used = new Set(), paired = new Set();
                        current.elements.forEach(function (currentElement, position) {
                            var offset = prior.elements.findIndex(function (priorElement, at) {
                                return used.has(at) || priorElement.type !== currentElement.type ? false : priorElement.id === currentElement.id;
                            });
                            if (offset < 0) return;
                            used.add(offset);
                            paired.add(position);
                            var priorElement = prior.elements[offset];
                            if (currentElement.type === 'paragraph') {
                                if (currentElement.text !== priorElement.text
                                        || JSON.stringify(paragraphRuns(priorElement)) !== JSON.stringify(paragraphRuns(currentElement))
                                        || JSON.stringify(paragraphProperties(priorElement)) !== JSON.stringify(paragraphProperties(currentElement)))
                                    cellRecord(priorElement, currentElement, position, path, liveCell, place);
                            } else if (currentElement.type === 'table') {
                                var nested = liveCell.GetContent().GetElement(position);
                                if (nested?.GetClassType() === 'table') compareTable(priorElement, currentElement,
                                    { table:path.table, cells:path.cells.concat({ row:row, col:col, table:position }),
                                        tableIdentity:path.tableIdentity, top:path.top }, nested, label + ' › 嵌套');
                            } else if (JSON.stringify(priorElement) !== JSON.stringify(currentElement))
                                undo.blockers.push({ label:place + '（单元格含不支持内容的变化）' });
                        });
                        current.elements.forEach(function (currentElement, position) {
                            if (paired.has(position)) return;
                            if (currentElement.type !== 'paragraph') { undo.blockers.push({ label:place + '（新增内容无法撤销）' }); return; }
                            var live = liveCell.GetContent().GetElement(position);
                            if (live?.GetClassType() !== 'paragraph') return;
                            undo.restores.push({ kind:'deleteAdded', section:'table-cell', object:'paragraph', epoch:editorEpoch(),
                                id:currentElement.id, identity:selectionIdentity(live), table:path.table, cells:path.cells.slice(),
                                index:position, tableIdentity:path.tableIdentity, reopen:true,
                                afterText:currentElement.text, locationKey:'c:' + currentElement.id, label:place });
                        });
                        prior.elements.forEach(function (priorElement, offset) {
                            if (used.has(offset)) return;
                            if (priorElement.type !== 'paragraph') { undo.blockers.push({ label:place + '（单元格内容删除无法恢复）' }); return; }
                            var record = { kind:'cellReinsert', section:'table-cell', epoch:editorEpoch(),
                                table:path.table, cells:path.cells.slice(), tableIdentity:path.tableIdentity,
                                insertIndex:offset, text:priorElement.text,
                                properties:paragraphProperties(priorElement), locationKey:'c:' + priorElement.id, label:place };
                            var runs = paragraphRuns(priorElement);
                            if (runs.length > 512) record.degraded = '段落格式片段过多，字符格式未恢复';
                            else if (runs.length) record.beforeRuns = runs;
                            if (priorElement.images || priorElement.hyperlinks?.length || priorElement.list)
                                record.degraded = (record.degraded ? record.degraded + '；' : '') + '原段含图片/链接/列表，按纯文本恢复';
                            undo.restores.push(record);
                        });
                    }
                    // The receipt walker only opens windows where the content signature changed,
                    // which misses run-format-only edits, so walk the fragments directly.
                    function emitPair(i, j) {
                        var prior = observed[i], current = afterObserved[j];
                        if (prior.type !== current.type) return;
                        if (current.type === 'paragraph') {
                            if (current.text !== prior.text
                                    || JSON.stringify(paragraphRuns(paragraphShape(prior))) !== JSON.stringify(paragraphRuns(paragraphShape(current)))
                                    || JSON.stringify(paragraphProperties(paragraphShape(prior))) !== JSON.stringify(paragraphProperties(paragraphShape(current))))
                                bodyRecord(prior, current, j);
                        } else if (current.type === 'table') {
                            var live = doc.GetElement(j);
                            if (live?.GetClassType() === 'table') compareTable(prior, current,
                                { table:j, cells:[], tableIdentity:selectionIdentity(live), top:live },
                                live, positionLabel('body', 'table', j));
                        }
                    }
                    function windowPatch(a, endA, b, endB) {
                        {
                        var pairs = [];
                        for (var j = b; j < endB; j++) {
                            var matched = -1;
                            for (var i = a; i < endA; i++) {
                                if (matched < 0 && !pairs.some(function (pair) { return pair.before === i; })
                                        && before[i].id === after[j].id && observed[i].type === afterObserved[j].type) matched = i;
                            }
                            pairs.push({ before:matched, after:j });
                        }
                        pairs.forEach(function (pair) {
                            var current = afterObserved[pair.after], live = doc.GetElement(pair.after);
                            if (pair.before < 0) {
                                if (current.type === 'table') {
                                    if (hints.some(function (hint) { return hint.kind === 'insertedTable' && hint.native === live.Table; }))
                                        undo.inverses.push({ kind:'deleteTable', table:{ identity:selectionIdentity(live) }, label:'删除新增表格' });
                                    else undo.blockers.push({ label:positionLabel('body', 'table', pair.after) + '（新增内容无法撤销）' });
                                    return;
                                }
                                if (current.type !== 'paragraph') {
                                    undo.blockers.push({ label:positionLabel('body', current.type, pair.after) + '（新增内容无法撤销）' });
                                    return;
                                }
                                var identity = selectionIdentity(live);
                                undo.restores.push({ kind:'deleteAdded', section:'body', object:'paragraph', epoch:editorEpoch(),
                                    id:after[pair.after].id, identity:identity, index:pair.after,
                                    context:locationContext(doc, pair.after, identity),
                                    afterText:current.text, locationKey:'p:' + after[pair.after].id,
                                    label:positionLabel('body', 'paragraph', pair.after) });
                                return;
                            }
                            emitPair(pair.before, pair.after);
                        });
                        for (var i = a; i < endA; i++) {
                            if (pairs.some(function (pair) { return pair.before === i; })) continue;
                            var removed = observed[i];
                            var neighbour = null;
                            if (endB < afterObserved.length) neighbour = { identity:observedIdentity(observed[endA]), position:'before' };
                            else if (b > 0) neighbour = { identity:observedIdentity(observed[a - 1]), position:'after' };
                            if (removed.type === 'paragraph') {
                                var shape = paragraphShape(removed);
                                if (!neighbour) { undo.blockers.push({ label:'正文段落删除（无法定位插入位置）' }); continue; }
                                var record = { kind:'reinsert', section:'body', locationKey:'p:' + before[i].id,
                                    label:positionLabel('body', 'paragraph', i), text:removed.text,
                                    properties:paragraphProperties(shape), neighbour:neighbour };
                                var runs = paragraphRuns(shape);
                                if (runs.length > 512) record.degraded = '段落格式片段过多，字符格式未恢复';
                                else if (runs.length) record.beforeRuns = runs;
                                if (removed.images.length || shape.hyperlinks?.length || shape.list)
                                    record.degraded = (record.degraded ? record.degraded + '；' : '') + '原段含图片/链接/列表，按纯文本恢复';
                                undo.restores.push(record);
                            } else if (removed.type === 'table') {
                                var hint = hints.find(function (value) { return value.kind === 'deletedTable' && value.id === before[i].id; });
                                var shapeT = tableShape(removed);
                                if (!hint) { undo.blockers.push({ label:'表格删除（未记录撤销数据）' }); continue; }
                                if (!neighbour || !shapeT.grid.rectangular
                                        || shapeT.matrix.some(function (row) { return row.some(function (cell) {
                                            return cell.includes(String.fromCharCode(10)); }); })) {
                                    undo.blockers.push({ label:'表格删除（含合并或多段落单元格，无法重建）' });
                                    continue;
                                }
                                undo.inverses.push({ kind:'insertTable', rows:shapeT.matrix, neighbour:neighbour,
                                    label:'重建被删表格（按文字，格式不保留）' });
                            } else undo.blockers.push({ label:'内容删除（无法恢复）' });
                        }
                        }
                    }
                    (function walkAligned() {
                        var a = 0, b = 0;
                        while (a < before.length || b < after.length) {
                            if (a < before.length && b < after.length && before[a].id === after[b].id) {
                                emitPair(a, b);
                                a++; b++;
                                continue;
                            }
                            var nextA = before.length, nextB = after.length;
                            for (var i = a; i < before.length; i++) {
                                var found = -1;
                                for (var j = b; j < after.length; j++) if (after[j].id === before[i].id) { found = j; break; }
                                if (found !== -1) { nextA = i; nextB = found; break; }
                            }
                            windowPatch(a, nextA, b, nextB);
                            a = nextA; b = nextB;
                        }
                    })();
                    return undo;
                }
                // Resolves an undo anchor against the live document. Looser than the selection
                // machinery: identity first, context only to break ties, no index equality.
                function undoResolveParagraph(anchor) {
                    var candidates = [];
                    for (var i = 0; i < doc.GetElementsCount(); i++) {
                        var element = doc.GetElement(i);
                        if (element?.GetClassType() === 'paragraph' && selectionIdentity(element) === anchor.identity) candidates.push(i);
                    }
                    if (candidates.length > 1 && anchor.context) {
                        var narrowed = candidates.filter(function (index) {
                            return JSON.stringify(locationContext(doc, index, anchor.identity)) === JSON.stringify(anchor.context);
                        });
                        if (narrowed.length) candidates = narrowed;
                    }
                    if (candidates.length !== 1) fail('ANCHOR_EXPIRED');
                    return { element:doc.GetElement(candidates[0]), index:candidates[0] };
                }
                function undoResolveNeighbour(neighbour) {
                    for (var i = 0; i < doc.GetElementsCount(); i++) {
                        var element = doc.GetElement(i);
                        if (element?.GetClassType() === 'paragraph' && selectionIdentity(element) === neighbour.identity) return i;
                    }
                    fail('ANCHOR_EXPIRED');
                }
                function undoTableByIdentity(identity) {
                    var found = null;
                    for (var i = 0; i < doc.GetElementsCount(); i++) {
                        var element = doc.GetElement(i);
                        if (element?.GetClassType() === 'table' && selectionIdentity(element) === identity) {
                            if (found) fail('ANCHOR_EXPIRED');
                            found = element;
                        }
                    }
                    if (!found) fail('ANCHOR_EXPIRED');
                    return found;
                }
                function undoResolveCell(record, requireParagraph) {
                    var table = undoTableByIdentity(record.tableIdentity);
                    var top = table;
                    for (var step = 0; step < record.cells.length; step++) {
                        var path = record.cells[step];
                        var cell = table.GetRow(path.row)?.GetCell(path.col);
                        if (!cell || cell.Kb.jm() === 2) fail('ANCHOR_EXPIRED');
                        if (step + 1 < record.cells.length) {
                            table = cell.GetContent().GetElement(path.table);
                            if (table?.GetClassType() !== 'table') fail('ANCHOR_EXPIRED');
                        } else if (requireParagraph === false) {
                            return { cell:cell, table:top };
                        } else {
                            var paragraph = cell.GetContent().GetElement(record.index);
                            if (paragraph?.GetClassType() !== 'paragraph' || selectionIdentity(paragraph) !== record.identity) fail('ANCHOR_EXPIRED');
                            return { element:paragraph, table:top, cell:cell };
                        }
                    }
                    fail('ANCHOR_EXPIRED');
                }
                function undoResolveRecord(record, requireParagraph) {
                    return record.section === 'table-cell' ? undoResolveCell(record, requireParagraph)
                        : undoResolveParagraph(record);
                }
                function restoreParagraphFormat(element, properties) {
                    var pr = element.GetParaPr();
                    if (properties.alignment !== undefined) pr.SetJc(properties.alignment);
                    [['left', 'SetIndLeft'], ['right', 'SetIndRight'], ['firstLine', 'SetIndFirstLine'],
                        ['before', 'SetSpacingBefore'], ['after', 'SetSpacingAfter']].forEach(function (pair) {
                        if (properties[pair[0]] !== undefined) pr[pair[1]](properties[pair[0]], false);
                    });
                    if (properties.line !== undefined) pr.SetSpacingLine(Math.round(properties.line * 240), 'auto');
                    if (properties.style !== undefined) {
                        var style = doc.GetStyle(properties.style);
                        if (style && style.GetType() === 'paragraph') pr.SetStyle(style);
                    }
                    setParagraphDecoration(pr, properties);
                    [['keepNext', 'SetKeepNext'], ['keepLines', 'SetKeepLines'], ['pageBreakBefore', 'SetPageBreakBefore']].forEach(function (pair) {
                        if (properties[pair[0]] !== undefined) pr[pair[1]](properties[pair[0]]);
                    });
                }
                function restoreRuns(element, value, runs) {
                    (runs || []).forEach(function (run) {
                        if (!Object.keys(run.format).length || run.start >= run.end) return;
                        setTextFormat(textRange(element, value, run.start, run.end, 'UNSUPPORTED_RANGE_CONTENT'), run.format);
                    });
                }
                function undoReinsertParagraph(record) {
                    var index = undoResolveNeighbour(record.neighbour) + (record.neighbour.position === 'after' ? 1 : 0);
                    var paragraph = Api.CreateParagraph();
                    paragraph.AddText(record.text);
                    doc.AddElement(index, paragraph);
                    if (record.properties) restoreParagraphFormat(paragraph, record.properties);
                    restoreRuns(paragraph, record.text, record.beforeRuns);
                    doc.Document.kd(true);
                }
                function undoReinsertCellParagraph(record) {
                    var found = undoResolveRecord(record, false), content = found.cell.GetContent();
                    var paragraph = Api.CreateParagraph();
                    paragraph.AddText(record.text);
                    content.AddElement(Math.min(record.insertIndex, content.GetElementsCount()), paragraph);
                    if (record.properties) restoreParagraphFormat(paragraph, record.properties);
                    restoreRuns(paragraph, record.text, record.beforeRuns);
                    doc.Document.kd(true);
                }
                function runUndoOp(op) {
                    var target = bindOperation(op);
                    if (target.code) fail(target.code);
                    apply(target.locate(op), target);
                }
                function applyUndoInverse(inverse) {
                    var table, index;
                    if (inverse.kind === 'deleteComment') { runUndoOp({ op:'delete_comment', commentId:inverse.commentId }); return 1; }
                    if (inverse.kind === 'deleteImage') {
                        var found = undoResolveParagraph(inverse.paragraph), images = found.element.GetAllImages();
                        if (inverse.beforeCount !== 0 || images.length !== 1) fail('ANCHOR_EXPIRED');
                        if (!images[0].Delete()) fail('CONFLICT');
                        doc.Document.kd(true);
                        return 1;
                    }
                    if (inverse.kind === 'insertTable') {
                        var at = undoResolveNeighbour(inverse.neighbour) + (inverse.neighbour.position === 'after' ? 1 : 0);
                        runUndoOp({ op:'insert_table', rows:inverse.rows, paragraph:at, position:'before' });
                        return 1;
                    }
                    table = undoTableByIdentity(inverse.table.identity);
                    index = doc.Document.aa.indexOf(table.Table);
                    if (inverse.kind === 'deleteTable') { runUndoOp({ op:'delete_table', table:index }); return 1; }
                    if (inverse.kind === 'deleteRow') {
                        if (table.GetRowsCount() !== inverse.rowCount) fail('CHANGED');
                        runUndoOp({ op:'delete_table_row', table:index, row:inverse.row });
                        return 1;
                    }
                    if (inverse.kind === 'deleteColumn') {
                        if (table.Table.Ns.length !== inverse.columnCount) fail('CHANGED');
                        runUndoOp({ op:'delete_table_column', table:index, col:inverse.col });
                        return 1;
                    }
                    if (inverse.kind === 'columnWidths') { runUndoOp({ op:'set_table_column_widths', table:index, widths:inverse.widths }); return 1; }
                    if (inverse.kind === 'tableFormat') {
                        var op = { op:'set_table_format', table:index };
                        if (inverse.style !== undefined) op.style = inverse.style;
                        if (inverse.headerRow !== undefined) op.headerRow = inverse.headerRow;
                        if (inverse.bandedRows !== undefined) op.bandedRows = inverse.bandedRows;
                        runUndoOp(op);
                        return 1;
                    }
                    if (inverse.kind === 'cellFormat') {
                        var cell = { op:'set_table_cell_format', table:index, row:inverse.row, col:inverse.col };
                        if (inverse.verticalAlignment !== undefined) cell.verticalAlignment = inverse.verticalAlignment;
                        if (inverse.fill !== undefined) cell.fill = inverse.fill;
                        if (inverse.rowHeight !== undefined) cell.rowHeight = inverse.rowHeight;
                        runUndoOp(cell);
                        return 1;
                    }
                    fail('UNKNOWN_OPERATION');
                }
                function undoPrepare(batches, force) {
                    var chains = new Map(), conflicts = [], blockers = [];
                    batches.forEach(function (batch) {
                        (batch.blockers || []).forEach(function (blocker) { blockers.push(blocker); });
                        (batch.restores || []).forEach(function (record) {
                            var list = chains.get(record.locationKey) || [];
                            list.push(record); chains.set(record.locationKey, list);
                        });
                    });
                    var skipped = new Set();
                    chains.forEach(function (records) {
                        var latest = records[0];
                        // Reinsertions resolve their neighbour at apply time.
                        if (latest.kind === 'reinsert' || latest.kind === 'cellReinsert') return;
                        try {
                            var found = undoResolveRecord(latest);
                            if (text(found.element) !== latest.afterText) fail('CHANGED');
                            lockElement(latest.section === 'table-cell' ? found.table : found.element);
                        } catch (error) {
                            conflicts.push({ label:latest.label, reason:'该处在 AI 修改后又被编辑或无法再定位' });
                            skipped.add(latest.locationKey);
                        }
                    });
                    batches.forEach(function (batch) {
                        (batch.restores || []).forEach(function (record) {
                            if (record.kind !== 'reinsert' || skipped.has(record.locationKey)) return;
                            try { lockElement(doc.GetElement(undoResolveNeighbour(record.neighbour))); }
                            catch (error) { lockNative(doc.Document); }
                        });
                        (batch.inverses || []).forEach(function (inverse) {
                            try {
                                if (inverse.commentId) {
                                    var comment = doc.Document.Oi.pg(inverse.commentId);
                                    if (comment) lockNative(comment);
                                } else if (inverse.neighbour) {
                                    try { lockElement(doc.GetElement(undoResolveNeighbour(inverse.neighbour))); }
                                    catch (error) { lockNative(doc.Document); }
                                } else if (inverse.paragraph) lockElement(undoResolveParagraph(inverse.paragraph).element);
                                else if (inverse.table) lockElement(undoTableByIdentity(inverse.table.identity));
                            } catch (error) { /* Locking is best effort; applying verifies again. */ }
                        });
                    });
                    if (conflicts.length && !force)
                        fail('UNDO_CONFLICT\n以下位置在 AI 修改后又被编辑，未做任何撤销：'
                            + conflicts.map(function (conflict) { return conflict.label; }).join('；'));
                    return { chains:chains, skipped:skipped, blockers:blockers, conflicts:conflicts };
                }
                function applyWordUndo(batches, force, prepared) {
                    var plan = prepared || undoPrepare(batches, force);
                    var restored = 0;
                    var skipped = plan.conflicts.map(function (conflict) { return { label:conflict.label, reason:conflict.reason }; });
                    function failed(label, error) {
                        skipped.push({ label:label, reason:'未能恢复：' + String(error.message || error) });
                    }
                    batches.forEach(function (batch) {
                        (batch.restores || []).forEach(function (record) {
                            if (record.kind !== 'restore' || plan.skipped.has(record.locationKey)) return;
                            try {
                                var found = undoResolveRecord(record), element = found.element;
                                if (text(element) !== record.afterText) fail('CHANGED');
                                if (record.beforeText !== record.afterText) writeParagraph(element, record.beforeText);
                                restoreRuns(element, record.beforeText, record.beforeRuns);
                                if (record.beforeProperties) restoreParagraphFormat(element, record.beforeProperties);
                                if (record.section === 'table-cell') doc.Document.kd(true);
                                restored++;
                            } catch (error) { failed(record.label, error); }
                        });
                        (batch.restores || []).forEach(function (record) {
                            if (record.kind !== 'deleteAdded' || plan.skipped.has(record.locationKey)) return;
                            try {
                                var found = undoResolveRecord(record), element = found.element;
                                if (text(element) !== record.afterText) fail('CHANGED');
                                var container = record.section === 'table-cell' ? found.cell.GetContent() : doc;
                                if (container.GetElementsCount() <= 1) fail('CANNOT_DELETE_LAST_PARAGRAPH');
                                if (!element.Delete()) fail('CONFLICT');
                                if (record.section === 'table-cell') doc.Document.kd(true);
                                restored++;
                            } catch (error) { failed(record.label, error); }
                        });
                        (batch.inverses || []).forEach(function (inverse) {
                            try { restored += applyUndoInverse(inverse); }
                            catch (error) { failed(inverse.label, error); }
                        });
                        (batch.restores || []).forEach(function (record) {
                            if (record.kind === 'reinsert') {
                                if (plan.skipped.has(record.locationKey)) return;
                                try { undoReinsertParagraph(record); restored++; }
                                catch (error) { failed(record.label, error); }
                            } else if (record.kind === 'cellReinsert') {
                                if (plan.skipped.has(record.locationKey)) return;
                                try { undoReinsertCellParagraph(record); restored++; }
                                catch (error) { failed(record.label, error); }
                            }
                        });
                    });
                    return { restored:restored, skipped:skipped, blockers:plan.blockers };
                }
                // Bind native identity once, after the editor grants the locks. Readers return
                // the same signature used by office_read, independent of the current address.
                function bindOperation(op) {
                    var key, read, locate = value => value, requested = op.expected ?? op.expectedText;
                    var kind = op.op;
                    if (kind === 'create_style') {
                        if (op.expected !== undefined) { key = 'new-style:' + op.style.toLowerCase(); read = () => ({ expected:stylesExpected() }); }
                        else read = () => ({});
                    } else if (styleOperation(op)) {
                        key = 'style:' + op.style;
                        read = () => { var style = styleByName(op.style); return style && readStyle(style); };
                    } else if (kind === 'set_track_changes') {
                        key = kind; read = trackChanges;
                    } else if (kind.endsWith('_revision')) {
                        key = 'revision:' + op.revisionId;
                        if (op.revisionId === 'all') read = () => {
                            var entries = revisionEntries();
                            return { expected:revisionList(entries).allExpected, value:entries };
                        };
                        else {
                            var entry = revisionTargets(op)[0];
                            if (!entry || op.revisionText !== undefined && entry.value.text !== op.revisionText) return { code:'CONFLICT' };
                            var token = { entry:entry, range:revisionRange(entry), signature:revisionSignature(entry) };
                            read = () => {
                                var current = currentRevision(token, revisionEntries());
                                return current && { expected:current.value.expected, value:[current] };
                            };
                        }
                    } else if (op.commentId) {
                        key = 'comment:' + op.commentId;
                        var comment = doc.Document.Oi.pg(op.commentId);
                        if (!comment) return { code:'CONFLICT' };
                        var commentText = op.commentText;
                        read = () => {
                            var current = doc.Document.Oi.pg(op.commentId);
                            return current && readComment(current);
                        };
                    } else if (op.controlId) {
                        key = 'control:' + op.controlId;
                        read = () => { var control = doc.Document.hv().find(item => item.Te() === op.controlId); return control && controlState(control); };
                    } else if (op.imageId || op.shapeId) {
                        key = 'drawing:' + (op.imageId || op.shapeId);
                        var drawingField = op.imageId ? 'imageId' : 'shapeId';
                        read = optional => {
                            var entry = resolveTarget(op, drawingField, optional);
                            return entry && (drawingField === 'imageId' ? imageState(entry) : readShape(entry));
                        };
                    } else if (kind.endsWith('_watermark')) {
                        key = 'watermark'; read = () => ({expected:watermarkExpected()});
                    } else if (kind === 'set_page_layout' || kind === 'set_page_numbers') {
                        var section = sectionTarget(op).entry.section;
                        key = 'section:' + section.Ya + ':' + (op.region || 'page');
                        locate = value => ({ ...value, sectionId:section.Ya });
                        read = () => {
                            var entry = sectionEntries().find(item => item.section === section);
                            return entry && { expected:sectionExpected(entry, op.region) };
                        };
                    } else if (kind === 'set_header' || kind === 'set_footer') {
                        var region = regionTarget(op), section = region.sections[region.target].Bs;
                        var fixed = { ...op, sectionId:section.Ya };
                        key = [section.Ya,kind,region.variant,op.regionParagraph ?? 0].join(':');
                        locate = () => fixed;
                        if (op.regionParagraph === undefined) requested = trimRegionText(requested);
                        read = () => {
                            var part = regionTarget(fixed).effective;
                            var paragraph = part?.GetElement(op.regionParagraph ?? 0);
                            return { expected:paragraph ? regionLiteral(paragraph) : '' };
                        };
                    } else if (kind === 'replace_matches') {
                        key = 'find:' + JSON.stringify(op.find);
                        read = () => findWord(op.find, wordStories()).result;
                    } else if (referenceTarget(op).length) {
                        var [list,id] = referenceTarget(op);
                        key = list + ':' + id;
                        read = () => references()[list].find(item => item.value.id === id)?.value;
                    } else if (op.cellParagraphId) {
                        key = 'paragraph:' + op.cellParagraphId;
                        read = () => {
                            var paragraph = cellParagraph(op.cellParagraphId, true)?.paragraph;
                            return paragraph && { expected:text(paragraph) };
                        };
                    } else {
                        var field = Number.isInteger(op.table) ? 'table' : 'paragraph';
                        var element = field === 'table' ? resolveTarget(op, field) : doc.GetElement(op.paragraph);
                        if (element?.GetClassType() !== field) return { code:'TARGET_NOT_PARAGRAPH' };
                        var native = element.Ia || element.Table;
                        locate = value => {
                            var index = doc.Document.aa.indexOf(native);
                            if (index < 0) fail('CONFLICT');
                            return { ...value, [field]:index };
                        };
                        if (kind === 'set_table_cell_text') {
                            var cell = element.GetRow(op.row)?.GetCell(op.col)?.Kb;
                            if (!cell) missingTarget(op, 'INVALID_TABLE_CELL');
                            if (cell.jm() === 2) fail('MERGE_CONTINUATION');
                            key = 'cell:' + cell.Ya;
                            var tableLocation = locate;
                            locate = value => {
                                var row = native.aa.findIndex(row => row.aa.includes(cell));
                                if (row < 0 || cell.jm() === 2) fail('CONFLICT');
                                return { ...tableLocation(value), row:row, col:native.aa[row].aa.indexOf(cell) };
                            };
                            read = () => doc.Document.aa.includes(native) && cell.jm() !== 2 && native.aa.some(row => row.aa.includes(cell)) && { expected:contentText(tableCell(element, locate(op).row, locate(op).col).GetContent()) };
                        } else {
                            // Table geometry, row operations and cell formatting use separate
                            // property families even when their read signature starts at the table.
                            key = field + ':' + native.Ya + (field === 'table' ? ':' + kind : '');
                            read = () => doc.Document.aa.includes(native) && { expected:field === 'paragraph' ? text(element)
                                : kind === 'set_table_format' ? tableFormatExpected(element) : tableExpected(element) };
                        }
                    }
                    var before = read();
                    if (!before) return { code:'CONFLICT' };
                    return { key:key, read:read, before:before, requested:requested, locate:locate, commentText:commentText, element:element };
                }
                function execute() {
                    try {
                        if (request.action === 'image_sources') response.result = {images:doc.GetAllImages().map(function(image){
                            var source=image.Image.zo.qj; return {source:source,url:AscCommon.dH.Ryc(source)||AscCommon.dH.B2(source)||source};
                        })};
                        else if (request.action === 'read') response.result = request.find ? findWord(request.find, wordStories()).result : read(request.bodyRange);
                        else if (request.action === 'selection') response.result = selectedRange();
                        else if (request.action === 'locate') response.result = locate(request.anchor);
                        else if (request.action === 'undo') {
                            if (request.documentType !== undefined && request.documentType !== 'word') fail('UNSUPPORTED_ACTION');
                            response.result = applyWordUndo(request.batches, request.force === true, undoPrepared);
                        }
                        else if (request.action === 'exec') {
                            if (!Array.isArray(request.ops) || !request.ops.length || request.ops.length > 50) fail('INVALID_OPS');
                            var structured = request.ops.some(structuredOperation);
                            if (structured && !request.ops.every(function (op) {
                                return structuredOperation(op) || op.op === 'reply_comment' || styleOperation(op);
                            })) fail('WORD_STRUCTURE_SEPARATE_BATCH_REQUIRED');
                            var kinds = structured || request.ops.every(function (op) {
                                return sectionOps.includes(op.op) || ['set_header','set_footer','set_track_changes','reply_comment'].includes(op.op) || styleOperation(op) || commentManagement(op);
                            }) ? [] : ['body'];
                            var targets = request.ops.map(function (op) {
                                try { return bindOperation(op); }
                                catch (error) { return { code:String(error.message || error) }; }
                            });
                            var expected = new Map();
                            targets.forEach(function (target) {
                                if (target.key !== undefined && !expected.has(target.key)) expected.set(target.key, target.before);
                            });
                            var before = {}, observations = {};
                            kinds.forEach(function (kind) { before[kind] = snapshot(contentFor(kind, false), observations[kind] = []); });
                            executionBegan = true;
                            var results = [];
                            for (var i = 0; i < request.ops.length; i++) {
                                var op = request.ops[i];
                                try {
                                    var target = targets[i];
                                    if (target.code) fail(target.code);
                                    op = target.locate(op);
                                    var current = target.read(), required = expected.get(target.key);
                                    if (!current || required && (!equalLayout(required.expected, target.requested)
                                            || target.commentText !== undefined && target.commentText !== required.text)) fail('CONFLICT');
                                    var receipt = apply(op, target);
                                    var next = required && target.read(true);
                                    if (next && !equalLayout(current.expected, next.expected)) {
                                        expected.set(target.key, next);
                                        receipt = { ...receipt, nextExpected:next.expected };
                                    }
                                    if (op.cellParagraphId && !receipt?.deleted) receipt = Object.assign({ paragraphId:op.cellParagraphId }, receipt);
                                    results.push(Object.assign({ index: i, op: op.op, status: 'applied' }, receipt));
                                } catch (error) {
                                    results.push({ index:i, op:op.op, status:'failed', ...operationFailure(op, error) });
                                    for (var j = i + 1; j < request.ops.length; j++) results.push({ index: j, op: request.ops[j].op, status: 'skipped' });
                                    break;
                                }
                            }
                            response.result = { results: results, applied: results.filter(function (r) { return r.status === 'applied'; }).length,
                                complete: results.every(function (r) { return r.status === 'applied'; }), persistence: 'live-session' };
                            response.result.changes = structureChanges;
                            kinds.forEach(function (kind) {
                                var content = contentFor(kind, false), current = [], after = snapshot(content, current);
                                changes(before[kind], after, function (a, endA, b, endB) {
                                    response.result.changes = response.result.changes.concat(
                                        describePatch(kind, content, observations[kind], current, a, endA, b, endB, before[kind], after));
                                });
                            });
                            response.result.undo = buildWordUndo(kinds.includes('body')
                                ? { fragments:before.body, observations:observations.body } : null, undoHints, request.ops);
                        } else fail('UNSUPPORTED_ACTION');
                    } catch (error) { reject(error); }
                }
                function reject(error, failedIndex = 0) {
                    if (request?.action === 'exec' && !executionBegan && Array.isArray(request.ops)) {
                        response.result = { results: request.ops.map(function (op, index) { return { index: index, op: op.op,
                            ...(index === failedIndex ? { status:'failed', ...operationFailure(op, error) } : { status:'skipped' }) }; }),
                            applied: 0, complete: false, changes: [], persistence: 'live-session', sideEffect: 'NONE_PRECONDITION_REJECTION' };
                    } else response.error = String(error.message || error);
                }
                function send() {
                    try {
                        if (response.result && request.action === 'exec') response.result.document = read();
                    } catch (error) { delete response.result; response.error = String(error.message || error); }
                    var frames = window.document.querySelectorAll('iframe');
                    for (var i = 0; i < frames.length; i++) {
                        if (frames[i].src.includes('/sdkjs-plugins/docsys-ai/')) frames[i].contentWindow.postMessage(response, window.location.origin);
                    }
                }
                if (request.action === 'prepare_fonts') {
                    var fonts = [];
                    for (var index = 0; index < request.ops.length; index++) {
                        var op = request.ops[index], name = op?.font;
                        if (name === undefined) continue;
                        if (op.op === 'set_text_format') {
                            var p = op.cellParagraphId ? cellParagraph(op.cellParagraphId, true)?.paragraph : doc.GetElement(op.paragraph);
                            if (p?.GetClassType() === 'paragraph' && p && text(p) === op.expectedText
                                    && (op.find === undefined || text(p).includes(op.find) && text(p).indexOf(op.find) === text(p).lastIndexOf(op.find))
                                    && !Object.hasOwn(characterProperties(p, op), 'font')) continue;
                        }
                        var code = typeof name !== 'string' || !name.trim() ? 'INVALID_FONT'
                            : !Object.prototype.hasOwnProperty.call(AscFonts.Xxb, name) ? 'FONT_NOT_AVAILABLE' : null;
                        if (code) { response.result = { index: index, code: code }; send(); return; }
                        if (!fonts.some(function (font) { return font.name === name; })) fonts.push({ name: name, index: index });
                    }
                    var loader = AscCommon.QJ;
                    function prepared() {
                        var missing = fonts.find(function (font) { return loader.Snb([font]); });
                        response.result = missing ? { index: missing.index, code: 'FONT_LOAD_FAILED' } : {};
                        send();
                    }
                    if (loader.Snb(fonts)) {
                        if (loader.Ltg() || window.editor.Bpa !== undefined) {
                            response.result = { index: fonts[0].index, code: 'CONFLICT_OR_BUSY' }; send(); return;
                        }
                        // The SDK completes its loading action before calling Bpa.
                        window.editor.Bpa = prepared;
                        loader.nOa(fonts);
                    } else prepared();
                    return;
                }
                var lockObjects = [];
                var undoPrepared = null;
                function lockNative(raw) {
                    if (raw?.cg && !lockObjects.includes(raw)) lockObjects.push(raw);
                }
                function lockElement(element) {
                    if (!element) fail('INVALID_PARAGRAPH');
                    var raw = element.Ia || element.Table || element.jk;
                    if (raw && !lockObjects.includes(raw)) lockObjects.push(raw);
                    if (element.GetClassType() === 'paragraph') element.GetAllImages().forEach(function (image) {
                        if (!lockObjects.includes(image.fg)) lockObjects.push(image.fg);
                    });
                    if (element.GetClassType() === 'table') for (var r = 0; r < element.GetRowsCount(); r++) {
                        var row = element.GetRow(r);
                        for (var c = 0; c < row.GetCellsCount(); c++) {
                            var content = row.GetCell(c).GetContent();
                            for (var p = 0; p < content.GetElementsCount(); p++) lockElement(content.GetElement(p));
                        }
                    }
                }
                function tableLocks(table) {
                    var own = [], outer = lockObjects;
                    lockObjects = own;
                    try { lockElement(table); } finally { lockObjects = outer; }
                    return own;
                }
                if (Asc.scope.targetLocked) {
                    function lockComment(op) {
                        var comment = doc.Document.Oi.pg(op.commentId);
                        if (!comment) fail('CONFLICT');
                        lockNative(comment);
                        if (op.op === 'delete_comment') commentMarkers(comment).forEach(function (mark) { lockNative(mark.mg()); });
                    }
                    var scoped = request.action === 'exec' && request.targets !== undefined;
                    function lockOperation(op) {
                        if (sectionOps.includes(op.op)) {
                            lockNative(doc.Document);
                            if (op.op === 'insert_section_break') {
                                lockElement(doc.GetElement(op.paragraph));
                                lockElement(doc.GetElement(op.paragraph - 1));
                            }
                            if (op.op.endsWith('_watermark') || op.op === 'set_page_numbers') {
                                doc.GetSections().forEach(function (section) {
                                    section.Bs.L9b().forEach(lockNative);
                                });
                            }
                        } else if (op.op === 'set_header' || op.op === 'set_footer') {
                            lockNative(doc.Document);
                            var region = regionTarget(op);
                            region.sections.forEach(section => lockNative(section.Bs[regionKeys[region.region][region.variant]]));
                        } else if (op.op === 'replace_matches') {
                            selectedWordMatches(op).forEach(function (match) {
                                lockNative(match.entry.part); lockNative(match.entry.paragraph.Ia);
                            });
                            lockNative(doc.Document);
                        } else if (op.shapeId) {
                            var entry = resolveTarget(op, 'shapeId');
                            lockElement(entry.owner);
                            lockNative(entry.shape.fg);
                        } else if (op.controlId) {
                            var raw = controlTarget(op).mg();
                            lockElement(doc.GetElement(raw.$n()[0].nd));
                        } else if (styleOperation(op)) lockNative(doc.Document.gg);
                        else if (op.op === 'reply_comment' || commentManagement(op)) lockComment(op);
                        else if (op.op === 'set_track_changes') lockNative(doc.Document);
                        else if (op.op === 'accept_revision' || op.op === 'reject_revision') {
                            var native = doc.Document, accept = op.op === 'accept_revision';
                            var revisions = revisionTargets(op);
                            if (op.revisionId === 'all') {
                                lockNative(native);
                                native.Nq.DKd(accept).forEach(lockNative);
                            } else revisions.forEach(function (entry) {
                                var change = entry.change;
                                if (change.get_Type() === window.Asc.S5.RK) change = native.Nq.sXa(change);
                                native.Nq.sJd(change, accept).forEach(lockNative);
                            });
                        } else if (op.op === 'insert_toc') {
                            lockElement(doc.GetElement(op.paragraph));
                            var next = doc.GetElement(op.paragraph + 1);
                            if (op.position === 'after' && next) lockElement(next);
                        } else if (referenceOperations.includes(op.op)) {
                            var target = referenceTarget(op);
                            if (target.length) {
                                var entry = references()[target[0]].find(function (item) { return item.value.id === target[1]; });
                                if (!entry) fail('CONFLICT');
                                lockElement(entry.owner);
                                if (entry.endOwner) lockElement(entry.endOwner);
                                if (op.noteId) entry.raw.af.aa.forEach(lockNative);
                            } else {
                                lockElement(op.cellParagraphId ? cellParagraph(op.cellParagraphId).table : doc.GetElement(op.paragraph));
                                if (op.headingParagraph !== undefined) lockElement(doc.GetElement(op.headingParagraph));
                            }
                            if (op.bookmarkName || op.headingParagraph !== undefined) lockNative(doc.Document);
                        } else if (op.imageId) {
                            var entry = resolveTarget(op, 'imageId');
                            lockElement(entry.owner);
                            lockObjects.push(entry.image.fg);
                        } else if (op.cellParagraphId) lockElement(cellParagraph(op.cellParagraphId).table);
                        else if (Number.isInteger(op.table)) {
                            lockElement(resolveTarget(op, 'table'));
                            if (op.op === 'insert_paragraph_after_table' && doc.GetElement(op.table + 1)) lockElement(doc.GetElement(op.table + 1));
                        } else if (Number.isInteger(op.paragraph)) lockElement(doc.GetElement(op.paragraph));
                        else fail('MIXED_TARGET_LOCK_UNSUPPORTED');
                    }
                    if (scoped) {
                        // Resolve permanent objects before asking for locks; recheck after the server grants them.
                        lockObjects = Array.from(new Set(scopedBatch()));
                    } else if (request.action === 'undo') {
                        try { undoPrepared = undoPrepare(request.batches, request.force === true); }
                        catch (error) { reject(error); send(); return; }
                    } else for (var index = 0; index < request.ops.length; index++) {
                        try { lockOperation(request.ops[index]); }
                        catch (error) { reject(error, index); send(); return; }
                    }
                    if (!doc.Document.cVa(false)) fail('CONFLICT_OR_BUSY');
                    doc.Document.Gd.nbc();
                    lockObjects.forEach(function (raw) { raw.cg.Vn(raw.Ib()); });
                    doc.Document.Gd.r0b(false, function (busy) {
                        if (busy) { reject(new Error('CONFLICT_OR_BUSY')); send(); return; }
                        try {
                            if (scoped && scopedBatch().some(function (raw) { return !lockObjects.includes(raw); })) fail('SCOPE_TARGET_EXPIRED');
                            window.editor.Ea.Ua.Bf(AscDFH.Zkc);
                            window.editor.hUc();
                            execute();
                            var mediaById = {};
                            bodyImages().forEach(function (entry) { mediaById[entry.image.Image.Ya] = imageMedia(entry.image.Image.zo.qj); });
                            window.editor.fUc(function () {
                                // Native media upload changes source URLs while preserving the image identity.
                                bodyImages().forEach(function (entry) {
                                    var image = entry.image.Image;
                                    if (!request.imageKeys[image.zo.qj] && mediaById[image.Ya]) request.imageKeys[image.zo.qj] = mediaById[image.Ya];
                                });
                                send();
                            });
                        } catch (error) { reject(error); send(); }
                    });
                    return;
                }
                execute();
                if (response.result && request.action === 'exec') response.result.document = read();
            } catch (error) {
                if (request?.action === 'exec' && !executionBegan && Array.isArray(request.ops)) {
                    response.result = { results: request.ops.map(function (op, index) { return { index: index, op: op.op,
                        status: index === 0 ? 'failed' : 'skipped', ...operationFailure(op, error) }; }),
                        applied: 0, complete: false, changes: [], persistence: 'live-session', sideEffect: 'NONE_PRECONDITION_REJECTION' };
                } else response.error = String(error.message || error);
            }
            var frames = window.document.querySelectorAll('iframe');
            for (var i = 0; i < frames.length; i++) {
                if (frames[i].src.includes('/sdkjs-plugins/docsys-ai/')) frames[i].contentWindow.postMessage(response, window.location.origin);
            }
        }, false, !['cell', 'slide'].includes(request.documentType) && !targetLocked && !noHistory, function () {
            // The SDK callback also waits for recalculation and asynchronous font loading.
            if (window.docsysAI.pending?.id === commandId) {
                window.docsysAI.pending.acknowledged = true;
                window.docsysAI.pending.finish();
            }
        });
    });
}
